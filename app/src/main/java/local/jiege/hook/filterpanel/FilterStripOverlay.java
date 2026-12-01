package local.jiege.hook.filterpanel;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.hook.filters.FilterCatalog;
import local.jiege.hook.filters.FilterEntry;
import local.jiege.hook.filters.FilterScope;
import local.jiege.settings.ModuleSettings;

/**
 * 实时滤镜条上方一体式毛玻璃分组底座与调色盘/调参入口控制器。
 * 采用与 ColorOS 相机返回键、右下角功能入口同源的硬件背景模糊引擎，统一字体字重与极细玻璃边缘。
 */
final class FilterStripOverlay {
    private static final String TAG = "FilterStripOverlay";
    private static final String TAG_STRIP_BAR = "omnicam_filter_strip_bar";

    interface StripCallbacks {
        void onJumpToPage(int page);
        void onOpenTuning();
    }

    static final class CategorySection {
        final String label;
        final int startIndex;

        CategorySection(String label, int startIndex) {
            this.label = label;
            this.startIndex = startIndex;
        }
    }

    static final class CategoryMap {
        final List<CategorySection> sections;
        final String[] categoryByPage;

        CategoryMap(List<CategorySection> sections, String[] categoryByPage) {
            this.sections = sections;
            this.categoryByPage = categoryByPage;
        }
    }

    private static final class BarHolder {
        final LinearLayout root;
        final FrameLayout categoryDock;
        final HorizontalScrollView scroll;
        final LinearLayout pillsRow;
        final LinearLayout tuningButton;
        final ImageView tuningIcon;
        final TextView tuningLabel;
        final List<TextView> categoryTabs = new ArrayList<>();
        final List<CategorySection> sections = new ArrayList<>();
        String[] categoryByPage = new String[0];
        String activeCategory;
        WeakReference<View> containerRef = new WeakReference<>(null);
        WeakReference<View> hintRef = new WeakReference<>(null);
        View.OnLayoutChangeListener containerListener;
        View.OnLayoutChangeListener hintListener;
        StripCallbacks callbacks;

        BarHolder(LinearLayout root, FrameLayout categoryDock, HorizontalScrollView scroll,
                  LinearLayout pillsRow, LinearLayout tuningButton, ImageView tuningIcon, TextView tuningLabel) {
            this.root = root;
            this.categoryDock = categoryDock;
            this.scroll = scroll;
            this.pillsRow = pillsRow;
            this.tuningButton = tuningButton;
            this.tuningIcon = tuningIcon;
            this.tuningLabel = tuningLabel;
        }
    }

    private static final int ICON_PALETTE = 1;
    private static final int ICON_SLIDERS = 2;

    private static final Map<Activity, BarHolder> stripBars = Collections.synchronizedMap(new WeakHashMap<>());
    private static Typeface mediumFont;

    private FilterStripOverlay() {}

    /** 按逻辑页序（RTL 反转前）构建非空分组锚点。 */
    static CategoryMap buildCategories(List<?> logicalPages, boolean master, int customCount) {
        if (logicalPages == null || logicalPages.isEmpty()) {
            return new CategoryMap(Collections.emptyList(), new String[0]);
        }
        FilterCatalog catalog = FilterCatalog.get(master ? FilterScope.MASTER : FilterScope.NORMAL);
        int count = logicalPages.size();
        String[] byPage = new String[count];
        Map<String, Integer> anchors = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            String label;
            if (master && i < customCount) {
                label = "自定义";
            } else {
                String type = null;
                try {
                    type = (String) XposedHelpers.getObjectField(logicalPages.get(i), "mType");
                } catch (Throwable ignored) {
                }
                FilterEntry entry = type == null ? null : catalog.find(type);
                label = labelOf(entry);
            }
            byPage[i] = label;
            if (!anchors.containsKey(label)) {
                anchors.put(label, i);
            }
        }
        List<CategorySection> sections = new ArrayList<>(anchors.size());
        for (Map.Entry<String, Integer> entry : anchors.entrySet()) {
            sections.add(new CategorySection(entry.getKey(), entry.getValue()));
        }
        return new CategoryMap(sections, byPage);
    }

    private static String labelOf(FilterEntry entry) {
        if (entry == null || entry.category == null) return "预置";
        switch (entry.category) {
            case CLASSIC: return "经典";
            case FUJI: return "富士";
            case LEICA: return "徕卡";
            case RICOH: return "理光";
            case FILM: return "胶片";
            case IMPORTED: return "导入";
            case PRESET:
            default:
                return "预置";
        }
    }

    /** 在实时滤镜条上方展示一体式分组底座与调色盘/调参入口。 */
    static void showStripBar(Activity activity, View container, CategoryMap map, int currentPage,
                             boolean master, StripCallbacks callbacks) {
        if (activity == null || container == null) return;
        try {
            FrameLayout content = activity.findViewById(android.R.id.content);
            if (content == null) return;
            BarHolder holder = ensureStripBar(activity, content);
            holder.callbacks = callbacks;
            holder.tuningIcon.setImageDrawable(new ActionIconDrawable(activity, master ? ICON_SLIDERS : ICON_PALETTE));
            holder.tuningLabel.setText(master ? "调参" : "调色盘");
            rebuildTabs(activity, holder, map, currentPage);
            bindContainerPosition(holder, content, container);
            holder.root.bringToFront();
            holder.root.animate().cancel();
            if (holder.root.getVisibility() != View.VISIBLE) {
                holder.root.setAlpha(0f);
                holder.root.setVisibility(View.VISIBLE);
            }
            holder.root.animate().alpha(1f).setDuration(160L).start();
            holder.root.post(() -> refreshGlassIfReady(holder.categoryDock));
            holder.root.post(() -> refreshGlassIfReady(holder.tuningButton));
        } catch (Throwable error) {
            Log.e(TAG, "showStripBar failed", error);
        }
    }

    /** 异步列表加载完成后刷新当前可见工具栏分组。 */
    static void updateCategories(Activity activity, CategoryMap map, int currentPage) {
        if (activity == null || map == null) return;
        BarHolder holder = stripBars.get(activity);
        if (holder == null || holder.root.getVisibility() != View.VISIBLE) return;
        rebuildTabs(activity, holder, map, currentPage);
        holder.root.post(() -> refreshGlassIfReady(holder.categoryDock));
    }

    /** 实时更新当前居中滤镜对应的分组高亮。 */
    static void highlightPage(Activity activity, int page) {
        if (activity == null) return;
        BarHolder holder = stripBars.get(activity);
        if (holder == null || holder.root.getVisibility() != View.VISIBLE) return;
        if (page < 0 || page >= holder.categoryByPage.length) return;
        String category = holder.categoryByPage[page];
        if (category == null || category.equals(holder.activeCategory)) return;
        applyActiveCategory(holder, category, true);
    }

    /** 隐藏滤镜条上方悬浮栏。 */
    static void hideStripBar(Activity activity) {
        if (activity == null) return;
        BarHolder holder = stripBars.get(activity);
        if (holder == null) return;
        unbindContainerListener(holder);
        holder.root.animate().cancel();
        if (holder.root.getVisibility() == View.VISIBLE) {
            holder.root.animate()
                .alpha(0f)
                .setDuration(110L)
                .withEndAction(() -> holder.root.setVisibility(View.GONE))
                .start();
        }
    }

    private static BarHolder ensureStripBar(Activity activity, FrameLayout content) {
        BarHolder existing = stripBars.get(activity);
        if (existing != null && existing.root.getParent() == content) {
            return existing;
        }
        View stale = content.findViewWithTag(TAG_STRIP_BAR);
        if (stale != null) content.removeView(stale);

        LinearLayout root = new LinearLayout(activity);
        root.setTag(TAG_STRIP_BAR);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        root.setClipToPadding(false);
        root.setClipChildren(false);
        int padH = dp(activity, 16);
        root.setPadding(padH, 0, padH, 0);
        root.setElevation(dp(activity, 6));
        root.setVisibility(View.GONE);

        // 左侧占位容器用 weight=1 并靠左收紧包裹，使分组玻璃底座仅匹配实际文本宽度，不拉长留空
        LinearLayout leftSlot = new LinearLayout(activity);
        leftSlot.setOrientation(LinearLayout.HORIZONTAL);
        leftSlot.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams leftSlotLp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        root.addView(leftSlot, leftSlotLp);

        int dockH = dp(activity, 30);
        FrameLayout categoryDock = new FrameLayout(activity);
        int padDock = dp(activity, 2);
        categoryDock.setPadding(padDock, padDock, padDock, padDock);
        installGlassBinder(categoryDock, dockH / 2f);
        leftSlot.addView(categoryDock, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dockH));

        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setHorizontalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(activity, 12));
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        categoryDock.addView(scroll, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout pillsRow = new LinearLayout(activity);
        pillsRow.setOrientation(LinearLayout.HORIZONTAL);
        pillsRow.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(pillsRow, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout tuningButton = buildActionPill(activity, ICON_PALETTE, "调色盘", dockH);
        LinearLayout.LayoutParams tuningLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dockH);
        tuningLp.setMarginStart(dp(activity, 8));
        root.addView(tuningButton, tuningLp);

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.TOP | Gravity.START;
        content.addView(root, barLp);

        ImageView tuningIcon = (ImageView) tuningButton.getChildAt(0);
        TextView tuningLabel = (TextView) tuningButton.getChildAt(1);
        BarHolder holder = new BarHolder(root, categoryDock, scroll, pillsRow, tuningButton, tuningIcon, tuningLabel);
        tuningButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (holder.callbacks != null) holder.callbacks.onOpenTuning();
        });
        stripBars.put(activity, holder);
        return holder;
    }

    private static LinearLayout buildActionPill(Context ctx, int iconType, String label, int heightPx) {
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(ctx, 10), 0, dp(ctx, 11), 0);
        installGlassBinder(pill, heightPx / 2f);

        ImageView icon = new ImageView(ctx);
        int iconSize = dp(ctx, 13);
        icon.setImageDrawable(new ActionIconDrawable(ctx, iconType));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
        iconLp.setMarginEnd(dp(ctx, 4));
        pill.addView(icon, iconLp);

        TextView text = new TextView(ctx);
        text.setText(label);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        text.setTypeface(mediumTypeface());
        text.setTextColor(0xF5FFFFFF);
        text.setSingleLine(true);
        text.setIncludeFontPadding(false);
        text.setGravity(Gravity.CENTER_VERTICAL);
        pill.addView(text, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return pill;
    }

    private static void rebuildTabs(Context ctx, BarHolder holder, CategoryMap map, int currentPage) {
        holder.pillsRow.removeAllViews();
        holder.categoryTabs.clear();
        holder.sections.clear();
        holder.categoryByPage = map != null ? map.categoryByPage : new String[0];
        holder.activeCategory = null;

        boolean showCategories = Settings.get(ModuleSettings.FILTER_STRIP_CATEGORIES)
            && map != null && map.sections.size() > 1;
        holder.categoryDock.setVisibility(showCategories ? View.VISIBLE : View.GONE);
        if (!showCategories) return;

        holder.sections.addAll(map.sections);
        int gap = dp(ctx, 1);
        for (int i = 0; i < holder.sections.size(); i++) {
            final CategorySection section = holder.sections.get(i);
            TextView tab = new TextView(ctx);
            tab.setText(section.label);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tab.setSingleLine(true);
            tab.setIncludeFontPadding(false);
            tab.setGravity(Gravity.CENTER);
            int padH = dp(ctx, 8);
            tab.setPadding(padH, 0, padH, 0);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
            if (i > 0) lp.setMarginStart(gap);
            tab.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                applyActiveCategory(holder, section.label, true);
                if (holder.callbacks != null) holder.callbacks.onJumpToPage(section.startIndex);
            });
            holder.pillsRow.addView(tab, lp);
            holder.categoryTabs.add(tab);
        }

        String currentCat = (currentPage >= 0 && currentPage < holder.categoryByPage.length)
            ? holder.categoryByPage[currentPage]
            : holder.sections.get(0).label;
        applyActiveCategory(holder, currentCat, false);
    }

    private static void applyActiveCategory(BarHolder holder, String category, boolean smooth) {
        holder.activeCategory = category;
        Context ctx = holder.root.getContext();
        for (int i = 0; i < holder.sections.size() && i < holder.categoryTabs.size(); i++) {
            boolean active = category.equals(holder.sections.get(i).label);
            TextView tab = holder.categoryTabs.get(i);
            if (active) {
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(ctx, 13));
                bg.setColor(0x3BFFFFFF);
                tab.setBackground(bg);
                tab.setTextColor(0xFFFFFFFF);
                tab.setTypeface(mediumTypeface());
                holder.scroll.post(() -> {
                    int scrollW = holder.scroll.getWidth();
                    if (scrollW <= 0) return;
                    int targetX = tab.getLeft() - (scrollW - tab.getWidth()) / 2;
                    int clamped = Math.max(0, targetX);
                    if (smooth) holder.scroll.smoothScrollTo(clamped, 0);
                    else holder.scroll.scrollTo(clamped, 0);
                });
            } else {
                tab.setBackground(null);
                tab.setTextColor(0xADFFFFFF);
                tab.setTypeface(mediumTypeface());
            }
        }
    }

    /** 保持原厂「风格」文字不可见且保留其高度占位。 */
    static void suppressEffectHint(View container) {
        View hint = findEffectHint(container);
        if (hint == null) return;
        hint.animate().cancel();
        hint.setAlpha(0f);
        hint.setVisibility(View.INVISIBLE);
    }

    private static View findEffectHint(View container) {
        if (container == null) return null;
        int id = container.getResources().getIdentifier("effect_menu_hint", "id", "com.oplus.camera");
        return id == 0 ? null : container.findViewById(id);
    }

    private static void bindContainerPosition(BarHolder holder, FrameLayout content, View container) {
        unbindContainerListener(holder);
        holder.containerRef = new WeakReference<>(container);
        holder.containerListener = (v, l, t, r, b, ol, ot, or, ob) -> updateBarPosition(holder, content, v);
        container.addOnLayoutChangeListener(holder.containerListener);
        View hint = findEffectHint(container);
        if (hint != null) {
            holder.hintRef = new WeakReference<>(hint);
            holder.hintListener = (v, l, t, r, b, ol, ot, or, ob) -> updateBarPosition(holder, content, container);
            hint.addOnLayoutChangeListener(holder.hintListener);
        }
        holder.root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            View c = holder.containerRef.get();
            if (c != null) updateBarPosition(holder, content, c);
        });
        container.post(() -> updateBarPosition(holder, content, container));
        container.postDelayed(() -> updateBarPosition(holder, content, container), 220L);
    }

    private static void unbindContainerListener(BarHolder holder) {
        View prev = holder.containerRef.get();
        if (prev != null && holder.containerListener != null) {
            prev.removeOnLayoutChangeListener(holder.containerListener);
        }
        View prevHint = holder.hintRef.get();
        if (prevHint != null && holder.hintListener != null) {
            prevHint.removeOnLayoutChangeListener(holder.hintListener);
        }
        holder.containerListener = null;
        holder.hintListener = null;
        holder.containerRef = new WeakReference<>(null);
        holder.hintRef = new WeakReference<>(null);
    }

    private static void updateBarPosition(BarHolder holder, FrameLayout content, View container) {
        if (!container.isAttachedToWindow() || !content.isAttachedToWindow()) return;
        Context ctx = content.getContext();
        int[] locRoot = new int[2];
        content.getLocationInWindow(locRoot);
        int barH = holder.root.getHeight() > 0 ? holder.root.getHeight() : dp(ctx, 30);

        View hint = holder.hintRef.get();
        if (hint == null) hint = findEffectHint(container);
        if (hint != null) {
            hint.setAlpha(0f);
            hint.setVisibility(View.INVISIBLE);
        }

        int topMargin;
        if (hint != null && hint.isAttachedToWindow() && hint.getHeight() > 0) {
            int[] locHint = new int[2];
            hint.getLocationInWindow(locHint);
            int hintCenterY = (locHint[1] - locRoot[1]) + hint.getHeight() / 2;
            topMargin = Math.max(dp(ctx, 52), hintCenterY - barH / 2 - dp(ctx, 4));
        } else {
            int[] locC = new int[2];
            container.getLocationInWindow(locC);
            topMargin = Math.max(dp(ctx, 52), (locC[1] - locRoot[1]) - dp(ctx, 5));
        }

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) holder.root.getLayoutParams();
        if (lp != null && lp.topMargin != topMargin) {
            lp.topMargin = topMargin;
            holder.root.setLayoutParams(lp);
        }
    }

    // --- ColorOS 原厂硬件实时模糊玻璃引擎接入 ------------------------------------------------

    private static final class GlassTag {
        float cornerRadius;
        int lastW = -1;
        int lastH = -1;
        boolean listenerAttached;

        GlassTag(float cornerRadius) {
            this.cornerRadius = cornerRadius;
        }
    }

    private static void installGlassBinder(View view, float cornerRadiusPx) {
        GlassTag tag = view.getTag() instanceof GlassTag ? (GlassTag) view.getTag() : null;
        if (tag == null) {
            tag = new GlassTag(cornerRadiusPx);
            view.setTag(tag);
        } else {
            tag.cornerRadius = cornerRadiusPx;
            tag.lastW = -1;
        }
        view.setBackground(fallbackGlass(view.getContext(), cornerRadiusPx));
        if (!tag.listenerAttached) {
            tag.listenerAttached = true;
            view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> refreshGlassIfReady(v));
        }
        refreshGlassIfReady(view);
    }

    private static void refreshGlassIfReady(View view) {
        if (view == null || !(view.getTag() instanceof GlassTag)) return;
        GlassTag tag = (GlassTag) view.getTag();
        int w = view.getWidth();
        int h = view.getHeight();
        if (w <= 0 || h <= 0 || !view.isAttachedToWindow() || view.getVisibility() != View.VISIBLE) return;
        if (tag.lastW == w && tag.lastH == h) return;

        Drawable blur = createNativeBlurDrawable(view, tag.cornerRadius);
        if (blur == null) return;
        tag.lastW = w;
        tag.lastH = h;
        Drawable rim = glassRim(view.getContext(), tag.cornerRadius);
        view.setBackground(new LayerDrawable(new Drawable[]{blur, rim}));
    }

    private static Drawable createNativeBlurDrawable(View view, float cornerRadiusPx) {
        try {
            Symbols symbols = Symbols.get();
            if (!symbols.has("BgManager.instance", "BgManager.defaultParam", "BgManager.createDrawable")) {
                return null;
            }
            Object manager = symbols.call("BgManager.instance", null);
            Object param = symbols.call("BgManager.defaultParam", null);
            if (manager == null || param == null) return null;

            int blurRadius = dp(view.getContext(), 22);
            for (Field field : param.getClass().getDeclaredFields()) {
                field.setAccessible(true);
                Class<?> t = field.getType();
                if (t == boolean.class) {
                    if (Boolean.TRUE.equals(field.get(param))) field.setBoolean(param, false);
                } else if (t == float.class) {
                    if (field.getFloat(param) > 2.0f) field.setFloat(param, cornerRadiusPx);
                } else if (t == int.class) {
                    if (field.getInt(param) > 10) field.setInt(param, blurRadius);
                }
            }
            return (Drawable) symbols.call("BgManager.createDrawable", manager, view, param);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Drawable fallbackGlass(Context ctx, float cornerRadiusPx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(cornerRadiusPx);
        bg.setColor(0x7A161616);
        bg.setStroke(hairlinePx(ctx), 0x24FFFFFF);
        return bg;
    }

    private static Drawable glassRim(Context ctx, float cornerRadiusPx) {
        GradientDrawable rim = new GradientDrawable();
        rim.setCornerRadius(cornerRadiusPx);
        rim.setColor(0x00000000);
        rim.setStroke(hairlinePx(ctx), 0x24FFFFFF);
        return rim;
    }

    private static int hairlinePx(Context ctx) {
        return Math.max(1, Math.round(0.75f * ctx.getResources().getDisplayMetrics().density));
    }

    private static Typeface mediumTypeface() {
        if (mediumFont == null) {
            mediumFont = Typeface.create(Typeface.DEFAULT, 500, false);
        }
        return mediumFont;
    }

    private static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    /** 极简抗锯齿单色矢量图标，匹配相机顶栏与功能胶囊线宽比例。 */
    private static final class ActionIconDrawable extends Drawable {
        private final int type;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float strokeWidth;

        ActionIconDrawable(Context ctx, int type) {
            this.type = type;
            float d = ctx.getResources().getDisplayMetrics().density;
            this.strokeWidth = Math.max(1.2f, 1.35f * d);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(0xF5FFFFFF);
            stroke.setStrokeWidth(strokeWidth);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);

            fill.setStyle(Paint.Style.FILL);
            fill.setColor(0xF5FFFFFF);
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float cx = b.centerX();
            float cy = b.centerY();

            if (type == ICON_PALETTE) {
                float r = s * 0.40f;
                canvas.drawCircle(cx, cy, r, stroke);
                canvas.drawCircle(cx - r * 0.36f, cy - r * 0.24f, s * 0.085f, fill);
                canvas.drawCircle(cx + r * 0.34f, cy - r * 0.16f, s * 0.075f, fill);
                canvas.drawCircle(cx - r * 0.12f, cy + r * 0.34f, s * 0.075f, fill);
            } else {
                float left = cx - s * 0.38f;
                float right = cx + s * 0.38f;
                float y1 = cy - s * 0.20f;
                float y2 = cy + s * 0.20f;
                float k1 = cx + s * 0.12f;
                float k2 = cx - s * 0.12f;
                float kr = s * 0.095f;
                canvas.drawLine(left, y1, k1 - kr, y1, stroke);
                canvas.drawLine(k1 + kr, y1, right, y1, stroke);
                canvas.drawCircle(k1, y1, kr, stroke);
                canvas.drawLine(left, y2, k2 - kr, y2, stroke);
                canvas.drawLine(k2 + kr, y2, right, y2, stroke);
                canvas.drawCircle(k2, y2, kr, stroke);
            }
        }

        @Override public void setAlpha(int alpha) {
            stroke.setAlpha(alpha);
            fill.setAlpha(alpha);
        }

        @Override public void setColorFilter(ColorFilter colorFilter) {
            stroke.setColorFilter(colorFilter);
            fill.setColorFilter(colorFilter);
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
