package local.jiege.hook.filterpanel;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.SensorManager;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.OrientationEventListener;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.filters.FilterCatalog;
import local.jiege.hook.filters.FilterEntry;
import local.jiege.hook.filters.FilterScope;
import local.jiege.settings.ModuleSettings;

/**
 * 实时滤镜条全图标化毛玻璃分组底座与调色盘/调参圆形入口控制器。
 * 采用未变换的布局坐标链路锁定定位，无论横竖屏 UI 位置均保持固定不动，仅随设备方向原地旋转各图标。
 */
final class FilterStripOverlay {
    private static final String TAG = "FilterStripOverlay";
    private static final String TAG_STRIP_BAR = "omnicam_filter_strip_bar";

    private static final int ICON_PALETTE = 1;
    private static final int ICON_SLIDERS = 2;
    private static final int ICON_CUSTOM = 10;
    private static final int ICON_PRESET = 11;
    private static final int ICON_CLASSIC = 12;
    private static final int ICON_FUJI = 13;
    private static final int ICON_LEICA = 14;
    private static final int ICON_RICOH = 15;
    private static final int ICON_FILM = 16;
    private static final int ICON_IMPORTED = 17;

    interface StripCallbacks {
        void onJumpToPage(int page);
        void onOpenTuning();
        void onBarBoundsChanged(ViewGroup host, int barTop, int barHeight, boolean visible);
    }

    static final class CategorySection {
        final String label;
        final int iconType;
        final int startIndex;

        CategorySection(String label, int iconType, int startIndex) {
            this.label = label;
            this.iconType = iconType;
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
        final FrameLayout tuningButton;
        final ImageView tuningIcon;
        final List<FrameLayout> categorySlots = new ArrayList<>();
        final List<ImageView> categoryIcons = new ArrayList<>();
        final List<CategorySection> sections = new ArrayList<>();
        String[] categoryByPage = new String[0];
        String activeCategory;
        WeakReference<ViewGroup> hostRef = new WeakReference<>(null);
        WeakReference<View> containerRef = new WeakReference<>(null);
        WeakReference<View> hintRef = new WeakReference<>(null);
        View.OnLayoutChangeListener hostListener;
        View.OnLayoutChangeListener containerListener;
        View.OnLayoutChangeListener hintListener;
        StripCallbacks callbacks;
        OrientationEventListener orientationListener;
        int snappedDegrees = 0;
        float iconRotation = 0f;
        int lastHostW = -1;
        int lastHostH = -1;

        BarHolder(LinearLayout root, FrameLayout categoryDock, HorizontalScrollView scroll,
                  LinearLayout pillsRow, FrameLayout tuningButton, ImageView tuningIcon) {
            this.root = root;
            this.categoryDock = categoryDock;
            this.scroll = scroll;
            this.pillsRow = pillsRow;
            this.tuningButton = tuningButton;
            this.tuningIcon = tuningIcon;
        }
    }

    private static final Map<Activity, BarHolder> stripBars = Collections.synchronizedMap(new WeakHashMap<>());

    private FilterStripOverlay() {}

    /** 按逻辑页序构建非空分组锚点与图标映射。 */
    static CategoryMap buildCategories(List<?> logicalPages, boolean master, int customCount) {
        if (logicalPages == null || logicalPages.isEmpty()) {
            return new CategoryMap(Collections.emptyList(), new String[0]);
        }
        FilterCatalog catalog = FilterCatalog.get(master ? FilterScope.MASTER : FilterScope.NORMAL);
        int count = logicalPages.size();
        String[] byPage = new String[count];
        Map<String, CategorySection> anchors = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            String label;
            int iconType;
            if (master && i < customCount) {
                label = "自定义";
                iconType = ICON_CUSTOM;
            } else {
                String type = null;
                try {
                    type = (String) XposedHelpers.getObjectField(logicalPages.get(i), "mType");
                } catch (Throwable ignored) {
                }
                FilterEntry entry = type == null ? null : catalog.find(type);
                label = labelOf(entry);
                iconType = iconOf(entry);
            }
            byPage[i] = label;
            if (!anchors.containsKey(label)) {
                anchors.put(label, new CategorySection(label, iconType, i));
            }
        }
        return new CategoryMap(new ArrayList<>(anchors.values()), byPage);
    }

    /** 按过滤类型列表预构建分组锚点（用于在 preset 尚未同步前首帧展示分类胶囊）。 */
    static CategoryMap buildCategoriesFromTypes(List<String> types, boolean master) {
        if (types == null || types.isEmpty()) {
            return new CategoryMap(Collections.emptyList(), new String[0]);
        }
        FilterCatalog catalog = FilterCatalog.get(master ? FilterScope.MASTER : FilterScope.NORMAL);
        int count = types.size();
        String[] byPage = new String[count];
        Map<String, CategorySection> anchors = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            String type = types.get(i);
            FilterEntry entry = type == null ? null : catalog.find(type);
            String label = labelOf(entry);
            int iconType = iconOf(entry);
            byPage[i] = label;
            if (!anchors.containsKey(label)) {
                anchors.put(label, new CategorySection(label, iconType, i));
            }
        }
        return new CategoryMap(new ArrayList<>(anchors.values()), byPage);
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

    private static int iconOf(FilterEntry entry) {
        if (entry == null || entry.category == null) return ICON_PRESET;
        switch (entry.category) {
            case CLASSIC: return ICON_CLASSIC;
            case FUJI: return ICON_FUJI;
            case LEICA: return ICON_LEICA;
            case RICOH: return ICON_RICOH;
            case FILM: return ICON_FILM;
            case IMPORTED: return ICON_IMPORTED;
            case PRESET:
            default:
                return ICON_PRESET;
        }
    }

    /** 在实时滤镜条黑带槽位展示全图标化分组底座与调色盘/调参圆形按钮。 */
    static void showStripBar(Activity activity, View container, CategoryMap map, int currentPage,
                             boolean master, StripCallbacks callbacks) {
        if (activity == null || container == null) return;
        try {
            ViewGroup host = container.getParent() instanceof ViewGroup
                ? (ViewGroup) container.getParent()
                : activity.findViewById(android.R.id.content);
            if (host == null) return;
            BarHolder holder = ensureStripBar(activity, host);
            holder.callbacks = callbacks;
            holder.lastHostW = -1;
            holder.lastHostH = -1;
            Drawable tuningDrawable = loadNativeTuningDrawable(activity, master);
            int iconPx = dp(activity, tuningDrawable != null ? 20 : 16);
            FrameLayout.LayoutParams iconLp = (FrameLayout.LayoutParams) holder.tuningIcon.getLayoutParams();
            if (iconLp != null && (iconLp.width != iconPx || iconLp.height != iconPx)) {
                iconLp.width = iconPx;
                iconLp.height = iconPx;
                holder.tuningIcon.setLayoutParams(iconLp);
            }
            holder.tuningIcon.setImageDrawable(tuningDrawable != null
                ? tuningDrawable
                : new ActionIconDrawable(activity, master ? ICON_SLIDERS : ICON_PALETTE));
            holder.tuningButton.setContentDescription(master ? "调参" : "调色盘");
            rebuildTabs(activity, holder, map, currentPage);
            bindContainerPosition(holder, host, container);
            startOrientationTracking(activity, holder);
            applyIconRotationInstant(holder);
            holder.root.bringToFront();
            holder.root.animate().cancel();
            if (holder.root.getVisibility() != View.VISIBLE) {
                holder.root.setAlpha(0f);
                holder.root.setVisibility(View.VISIBLE);
            }
            holder.root.animate().alpha(1f).setDuration(160L).start();
        } catch (Throwable error) {
            Log.e(TAG, "showStripBar failed", error);
        }
    }

    /** 异步列表加载完成后刷新当前可见分组图标。 */
    static void updateCategories(Activity activity, CategoryMap map, int currentPage) {
        if (activity == null || map == null) return;
        BarHolder holder = stripBars.get(activity);
        if (holder == null || holder.root.getVisibility() != View.VISIBLE) return;
        rebuildTabs(activity, holder, map, currentPage);
        applyIconRotationInstant(holder);
        ViewGroup host = holder.hostRef.get();
        View container = holder.containerRef.get();
        if (host != null && container != null) {
            updateBarPosition(holder, host, container);
        }
    }

    /** 实时更新当前居中滤镜对应的分组图标高亮。 */
    static void highlightPage(Activity activity, int page) {
        if (activity == null) return;
        BarHolder holder = stripBars.get(activity);
        if (holder == null || holder.root.getVisibility() != View.VISIBLE) return;
        if (page < 0 || page >= holder.categoryByPage.length) return;
        String category = holder.categoryByPage[page];
        if (category == null || category.equals(holder.activeCategory)) return;
        applyActiveCategory(holder, category, true);
    }

    /** 隐藏悬浮栏并停止方向传感监听。 */
    static void hideStripBar(Activity activity) {
        if (activity == null) return;
        BarHolder holder = stripBars.get(activity);
        if (holder == null) return;
        stopOrientationTracking(holder);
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

    /** 保持原厂「风格」文字不可见且保留其高度占位。 */
    static void suppressEffectHint(View container) {
        View hint = findEffectHint(container);
        if (hint == null) return;
        hint.animate().cancel();
        hint.setAlpha(0f);
        hint.setVisibility(View.INVISIBLE);
    }

    private static BarHolder ensureStripBar(Activity activity, ViewGroup host) {
        BarHolder existing = stripBars.get(activity);
        if (existing != null) {
            if (existing.root.getParent() == host) return existing;
            if (existing.root.getParent() instanceof ViewGroup) {
                ((ViewGroup) existing.root.getParent()).removeView(existing.root);
            }
            host.addView(existing.root, createHostLayoutParams(host));
            return existing;
        }
        View stale = host.findViewWithTag(TAG_STRIP_BAR);
        if (stale != null) host.removeView(stale);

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

        LinearLayout leftSlot = new LinearLayout(activity);
        leftSlot.setOrientation(LinearLayout.HORIZONTAL);
        leftSlot.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams leftSlotLp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        root.addView(leftSlot, leftSlotLp);

        int barH = dp(activity, 34);
        FrameLayout categoryDock = new FrameLayout(activity);
        int padDock = dp(activity, 3);
        categoryDock.setPadding(padDock, padDock, padDock, padDock);
        categoryDock.setBackground(darkGlassSurface(activity, barH / 2f));
        leftSlot.addView(categoryDock, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, barH));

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

        FrameLayout tuningButton = new FrameLayout(activity);
        tuningButton.setBackground(darkGlassSurface(activity, barH / 2f));
        ImageView tuningIcon = new ImageView(activity);
        int iconSize = dp(activity, 16);
        tuningIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(iconSize, iconSize);
        iconLp.gravity = Gravity.CENTER;
        tuningButton.addView(tuningIcon, iconLp);

        LinearLayout.LayoutParams tuningLp = new LinearLayout.LayoutParams(barH, barH);
        tuningLp.setMarginStart(dp(activity, 8));
        root.addView(tuningButton, tuningLp);

        host.addView(root, createHostLayoutParams(host));

        BarHolder holder = new BarHolder(root, categoryDock, scroll, pillsRow, tuningButton, tuningIcon);
        tuningButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (holder.callbacks != null) holder.callbacks.onOpenTuning();
        });
        stripBars.put(activity, holder);
        return holder;
    }

    private static ViewGroup.MarginLayoutParams createHostLayoutParams(ViewGroup host) {
        if (host instanceof RelativeLayout) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
            lp.addRule(RelativeLayout.ALIGN_PARENT_LEFT);
            return lp;
        }
        if (host instanceof FrameLayout) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            return lp;
        }
        return new ViewGroup.MarginLayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static void rebuildTabs(Context ctx, BarHolder holder, CategoryMap map, int currentPage) {
        holder.pillsRow.removeAllViews();
        holder.categorySlots.clear();
        holder.categoryIcons.clear();
        holder.sections.clear();
        holder.categoryByPage = map != null ? map.categoryByPage : new String[0];
        holder.activeCategory = null;

        boolean showCategories = Settings.get(ModuleSettings.FILTER_STRIP_CATEGORIES)
            && map != null && map.sections.size() > 1;
        holder.categoryDock.setVisibility(showCategories ? View.VISIBLE : View.GONE);
        if (!showCategories) return;

        holder.sections.addAll(map.sections);
        int slotSize = dp(ctx, 28);
        int iconSize = dp(ctx, 16);
        int gap = dp(ctx, 4);
        for (int i = 0; i < holder.sections.size(); i++) {
            final CategorySection section = holder.sections.get(i);
            FrameLayout slot = new FrameLayout(ctx);
            slot.setContentDescription(section.label);

            ImageView icon = new ImageView(ctx);
            icon.setImageDrawable(new ActionIconDrawable(ctx, section.iconType));
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(iconSize, iconSize);
            iconLp.gravity = Gravity.CENTER;
            slot.addView(icon, iconLp);

            LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(slotSize, slotSize);
            if (i > 0) slotLp.setMarginStart(gap);
            slot.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                applyActiveCategory(holder, section.label, true);
                if (holder.callbacks != null) holder.callbacks.onJumpToPage(section.startIndex);
            });
            holder.pillsRow.addView(slot, slotLp);
            holder.categorySlots.add(slot);
            holder.categoryIcons.add(icon);
        }

        String currentCat = (currentPage >= 0 && currentPage < holder.categoryByPage.length)
            ? holder.categoryByPage[currentPage]
            : holder.sections.get(0).label;
        applyActiveCategory(holder, currentCat, false);
    }

    private static void applyActiveCategory(BarHolder holder, String category, boolean smooth) {
        holder.activeCategory = category;
        for (int i = 0; i < holder.sections.size() && i < holder.categorySlots.size(); i++) {
            boolean active = category.equals(holder.sections.get(i).label);
            FrameLayout slot = holder.categorySlots.get(i);
            ImageView icon = holder.categoryIcons.get(i);
            if (active) {
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                bg.setColor(0x3DFFFFFF);
                slot.setBackground(bg);
                icon.setAlpha(1.0f);
                holder.scroll.post(() -> {
                    int scrollW = holder.scroll.getWidth();
                    if (scrollW <= 0) return;
                    int targetX = slot.getLeft() - (scrollW - slot.getWidth()) / 2;
                    int clamped = Math.max(0, targetX);
                    if (smooth) holder.scroll.smoothScrollTo(clamped, 0);
                    else holder.scroll.scrollTo(clamped, 0);
                });
            } else {
                slot.setBackground(null);
                icon.setAlpha(0.68f);
            }
        }
    }

    // --- 挂载在 ScreenRelativeLayout 同级，与 BottomEffectContainer 共享反向旋转物理坐标系 ---

    private static View findEffectHint(View container) {
        if (container == null) return null;
        int id = container.getResources().getIdentifier("effect_menu_hint", "id", "com.oplus.camera");
        return id == 0 ? null : container.findViewById(id);
    }

    private static void bindContainerPosition(BarHolder holder, ViewGroup host, View container) {
        unbindContainerListener(holder);
        holder.hostRef = new WeakReference<>(host);
        holder.containerRef = new WeakReference<>(container);
        holder.hostListener = (v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                updateBarPosition(holder, host, container);
                host.postDelayed(() -> updateBarPosition(holder, host, container), 180L);
            }
        };
        host.addOnLayoutChangeListener(holder.hostListener);
        holder.containerListener = (v, l, t, r, b, ol, ot, or, ob) -> updateBarPosition(holder, host, v);
        container.addOnLayoutChangeListener(holder.containerListener);
        View hint = findEffectHint(container);
        if (hint != null) {
            holder.hintRef = new WeakReference<>(hint);
            holder.hintListener = (v, l, t, r, b, ol, ot, or, ob) -> updateBarPosition(holder, host, container);
            hint.addOnLayoutChangeListener(holder.hintListener);
        }
        holder.root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            View c = holder.containerRef.get();
            if (c != null) updateBarPosition(holder, host, c);
        });
        container.post(() -> updateBarPosition(holder, host, container));
        container.postDelayed(() -> updateBarPosition(holder, host, container), 220L);
    }

    private static void unbindContainerListener(BarHolder holder) {
        ViewGroup prevHost = holder.hostRef.get();
        if (prevHost != null && holder.hostListener != null) {
            prevHost.removeOnLayoutChangeListener(holder.hostListener);
        }
        View prev = holder.containerRef.get();
        if (prev != null && holder.containerListener != null) {
            prev.removeOnLayoutChangeListener(holder.containerListener);
        }
        View prevHint = holder.hintRef.get();
        if (prevHint != null && holder.hintListener != null) {
            prevHint.removeOnLayoutChangeListener(holder.hintListener);
        }
        holder.hostListener = null;
        holder.containerListener = null;
        holder.hintListener = null;
        holder.hostRef = new WeakReference<>(null);
        holder.containerRef = new WeakReference<>(null);
        holder.hintRef = new WeakReference<>(null);
    }

    private static void updateBarPosition(BarHolder holder, ViewGroup host, View container) {
        if (!container.isAttachedToWindow() || !host.isAttachedToWindow()) return;
        int hostW = host.getWidth();
        int hostH = host.getHeight();
        if (hostW <= 0 || hostH <= 0) return;

        Context ctx = host.getContext();
        View hint = holder.hintRef.get();
        if (hint == null) hint = findEffectHint(container);
        if (hint != null) {
            hint.setAlpha(0f);
            hint.setVisibility(View.INVISIBLE);
        }

        int containerLeft = container.getLeft();
        int containerTop = container.getTop();
        int containerW = container.getWidth();

        int barH = holder.root.getHeight() > 0 ? holder.root.getHeight() : dp(ctx, 34);
        int topMargin = -1;
        if (hint != null && hint.isAttachedToWindow() && hint.getHeight() > 0) {
            int hintTopInContainer = untransformedOffsetInAncestor(hint, container, false);
            if (hintTopInContainer >= 0) {
                int hintCenterY = containerTop + hintTopInContainer + hint.getHeight() / 2;
                topMargin = hintCenterY - barH / 2 - dp(ctx, 4);
            }
        }
        if (topMargin < 0) {
            topMargin = containerTop - dp(ctx, 5);
        }
        topMargin = Math.max(dp(ctx, 12), Math.min(hostH - barH - dp(ctx, 12), topMargin));

        int barW = containerW > 0 ? Math.min(containerW, hostW) : hostW;
        int leftMargin = containerW > 0 ? Math.max(0, Math.min(hostW - barW, containerLeft)) : 0;

        ViewGroup.LayoutParams rawLp = holder.root.getLayoutParams();
        if (rawLp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) rawLp;
            if (lp.width != barW || lp.leftMargin != leftMargin || lp.topMargin != topMargin) {
                lp.width = barW;
                lp.leftMargin = leftMargin;
                lp.topMargin = topMargin;
                holder.root.setLayoutParams(lp);
            }
        }
        holder.root.bringToFront();
        if (holder.callbacks != null && holder.root.getVisibility() == View.VISIBLE) {
            holder.callbacks.onBarBoundsChanged(host, topMargin, barH, true);
        }

        if (hostW != holder.lastHostW || hostH != holder.lastHostH) {
            holder.lastHostW = hostW;
            holder.lastHostH = hostH;
            Log.i(TAG, "bar host=" + hostW + "x" + hostH + " -> left=" + leftMargin
                + " top=" + topMargin + " w=" + barW);
        }
    }

    /** 沿父视图链累加原始 getLeft()/getTop()，彻底忽略临时旋转与动画偏移。 */
    static int untransformedOffsetInAncestor(View target, View ancestor, boolean horizontal) {
        int offset = 0;
        View cur = target;
        while (cur != null && cur != ancestor) {
            offset += horizontal ? cur.getLeft() : cur.getTop();
            ViewParent p = cur.getParent();
            if (!(p instanceof View)) return -1;
            cur = (View) p;
        }
        return cur == ancestor ? offset : -1;
    }

    // --- 方向感知：仅在滤镜条开启期间原地旋转图标 ------------------------------------------

    private static void startOrientationTracking(Activity activity, final BarHolder holder) {
        if (holder.orientationListener == null) {
            holder.orientationListener = new OrientationEventListener(activity.getApplicationContext(), SensorManager.SENSOR_DELAY_UI) {
                @Override public void onOrientationChanged(int orientation) {
                    if (orientation == OrientationEventListener.ORIENTATION_UNKNOWN) return;
                    if (holder.root.getVisibility() != View.VISIBLE) return;
                    int next = quantizeOrientation(orientation, holder.snappedDegrees);
                    if (next == holder.snappedDegrees) return;
                    holder.snappedDegrees = next;
                    animateAllIconsRotation(holder, targetIconDegrees(holder));
                }
            };
        }
        if (holder.orientationListener.canDetectOrientation()) {
            holder.orientationListener.enable();
        }
    }

    private static void stopOrientationTracking(BarHolder holder) {
        if (holder.orientationListener != null) {
            holder.orientationListener.disable();
        }
    }

    private static float targetIconDegrees(BarHolder holder) {
        return (360 - holder.snappedDegrees) % 360;
    }

    /** 30 度滞回量化至 0 / 90 / 180 / 270，防止临界角抖动。 */
    private static int quantizeOrientation(int orientation, int current) {
        int hyst = 15;
        if (current == 0 && (orientation >= 360 - 45 - hyst || orientation <= 45 + hyst)) return 0;
        if (current == 90 && Math.abs(orientation - 90) <= 45 + hyst) return 90;
        if (current == 180 && Math.abs(orientation - 180) <= 45 + hyst) return 180;
        if (current == 270 && Math.abs(orientation - 270) <= 45 + hyst) return 270;
        return ((orientation + 45) / 90 * 90) % 360;
    }

    private static void animateAllIconsRotation(BarHolder holder, float targetDeg) {
        float nextRot = nearestRotation(holder.iconRotation, targetDeg);
        holder.iconRotation = nextRot;
        holder.root.bringToFront();
        rotateView(holder.tuningIcon, nextRot, true, holder);
        for (ImageView icon : holder.categoryIcons) {
            rotateView(icon, nextRot, true, null);
        }
    }

    private static void applyIconRotationInstant(BarHolder holder) {
        float nextRot = nearestRotation(holder.iconRotation, targetIconDegrees(holder));
        holder.iconRotation = nextRot;
        rotateView(holder.tuningIcon, nextRot, false, null);
        for (ImageView icon : holder.categoryIcons) {
            rotateView(icon, nextRot, false, null);
        }
    }

    private static float nearestRotation(float current, float targetDeg) {
        float delta = ((targetDeg - current) % 360f + 540f) % 360f - 180f;
        return current + delta;
    }

    private static void rotateView(View v, float rotation, boolean animate, final BarHolder finishHolder) {
        if (v == null) return;
        v.animate().cancel();
        if (animate) {
            if (finishHolder != null) {
                v.animate().rotation(rotation).setDuration(220L).withEndAction(() -> {
                    finishHolder.root.setAlpha(1f);
                    finishHolder.categoryDock.invalidate();
                    finishHolder.tuningButton.invalidate();
                }).start();
            } else {
                v.animate().rotation(rotation).setDuration(220L).start();
            }
        } else {
            v.setRotation(rotation);
        }
    }

    // --- 稳态深色毛玻璃胶囊与原厂调色盘/大师图标复用 ------------------------------------------

    private static Drawable loadNativeTuningDrawable(Context ctx, boolean master) {
        if (master) {
            Drawable d = loadCameraDrawable(ctx, "master_effect_menu_icon");
            return d != null ? d : loadCameraDrawable(ctx, "effect_style_entry_icon");
        }
        return loadCameraDrawable(ctx, "filter_palette");
    }

    private static Drawable loadCameraDrawable(Context ctx, String name) {
        try {
            int id = ctx.getResources().getIdentifier(name, "drawable", "com.oplus.camera");
            if (id != 0) {
                Drawable d = ctx.getDrawable(id);
                if (d != null) return d.mutate();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Drawable darkGlassSurface(Context ctx, float cornerRadiusPx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(cornerRadiusPx);
        bg.setColor(0xD91E1E1E);
        bg.setStroke(hairlinePx(ctx), 0x28FFFFFF);
        return bg;
    }

    private static int hairlinePx(Context ctx) {
        return Math.max(1, Math.round(0.75f * ctx.getResources().getDisplayMetrics().density));
    }

    private static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    /** 高辨识度极简矢量图标绘制器（零文字，匹配 ColorOS 相机线宽比例，仅徕卡居中点带品牌标识红）。 */
    private static final class ActionIconDrawable extends Drawable {
        private final int type;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thinStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint leicaRed = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        ActionIconDrawable(Context ctx, int type) {
            this.type = type;
            float d = ctx.getResources().getDisplayMetrics().density;
            float sw = Math.max(1.25f, 1.4f * d);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(0xF5FFFFFF);
            stroke.setStrokeWidth(sw);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);

            thinStroke.setStyle(Paint.Style.STROKE);
            thinStroke.setColor(0xF5FFFFFF);
            thinStroke.setStrokeWidth(Math.max(1.0f, 1.15f * d));
            thinStroke.setStrokeCap(Paint.Cap.ROUND);
            thinStroke.setStrokeJoin(Paint.Join.ROUND);

            fill.setStyle(Paint.Style.FILL);
            fill.setColor(0xF5FFFFFF);

            leicaRed.setStyle(Paint.Style.FILL);
            leicaRed.setColor(0xFFE53935);
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0 || h <= 0) return;
            float s = Math.min(w, h);
            float cx = b.centerX();
            float cy = b.centerY();

            switch (type) {
                case ICON_PALETTE: {
                    float r = s * 0.39f;
                    canvas.drawCircle(cx, cy, r, stroke);
                    canvas.drawCircle(cx - r * 0.36f, cy - r * 0.24f, s * 0.085f, fill);
                    canvas.drawCircle(cx + r * 0.34f, cy - r * 0.16f, s * 0.075f, fill);
                    canvas.drawCircle(cx - r * 0.12f, cy + r * 0.34f, s * 0.075f, fill);
                    break;
                }
                case ICON_SLIDERS: {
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
                    break;
                }
                case ICON_CUSTOM: {
                    // 五角星（自定义预设）
                    path.reset();
                    float outerR = s * 0.42f;
                    float innerR = s * 0.18f;
                    for (int i = 0; i < 10; i++) {
                        double angle = Math.toRadians(-90 + i * 36.0);
                        float r = (i % 2 == 0) ? outerR : innerR;
                        float x = cx + (float) (r * Math.cos(angle));
                        float y = cy + (float) (r * Math.sin(angle));
                        if (i == 0) path.moveTo(x, y);
                        else path.lineTo(x, y);
                    }
                    path.close();
                    canvas.drawPath(path, stroke);
                    break;
                }
                case ICON_PRESET: {
                    // 2x2 圆角方格（预置滤镜）
                    float cell = s * 0.30f;
                    float gap = s * 0.12f;
                    float cr = s * 0.07f;
                    float left = cx - gap / 2f - cell;
                    float right = cx + gap / 2f;
                    float top = cy - gap / 2f - cell;
                    float bottom = cy + gap / 2f;
                    canvas.drawRoundRect(new RectF(left, top, left + cell, top + cell), cr, cr, thinStroke);
                    canvas.drawRoundRect(new RectF(right, top, right + cell, top + cell), cr, cr, thinStroke);
                    canvas.drawRoundRect(new RectF(left, bottom, left + cell, bottom + cell), cr, cr, thinStroke);
                    canvas.drawRoundRect(new RectF(right, bottom, right + cell, bottom + cell), cr, cr, thinStroke);
                    break;
                }
                case ICON_CLASSIC: {
                    // 极简复古旁轴相机轮廓（旧版经典）
                    float bw = s * 0.78f;
                    float bh = s * 0.56f;
                    RectF body = new RectF(cx - bw / 2f, cy - bh / 2f + s * 0.05f, cx + bw / 2f, cy + bh / 2f + s * 0.05f);
                    canvas.drawRoundRect(body, s * 0.09f, s * 0.09f, thinStroke);
                    canvas.drawCircle(cx, body.centerY(), s * 0.145f, thinStroke);
                    // 顶部小取景隆起
                    canvas.drawLine(cx - s * 0.14f, body.top, cx - s * 0.09f, body.top - s * 0.11f, thinStroke);
                    canvas.drawLine(cx - s * 0.09f, body.top - s * 0.11f, cx + s * 0.09f, body.top - s * 0.11f, thinStroke);
                    canvas.drawLine(cx + s * 0.09f, body.top - s * 0.11f, cx + s * 0.14f, body.top, thinStroke);
                    break;
                }
                case ICON_FUJI: {
                    // 富士山双折雪线剪影（富士）
                    path.reset();
                    float base = cy + s * 0.28f;
                    float top = cy - s * 0.24f;
                    path.moveTo(cx - s * 0.42f, base);
                    path.lineTo(cx - s * 0.12f, top);
                    path.lineTo(cx + s * 0.12f, top);
                    path.lineTo(cx + s * 0.42f, base);
                    path.close();
                    canvas.drawPath(path, stroke);
                    // 锯齿雪线
                    path.reset();
                    path.moveTo(cx - s * 0.20f, cy - s * 0.04f);
                    path.lineTo(cx - s * 0.08f, cy + s * 0.03f);
                    path.lineTo(cx, cy - s * 0.04f);
                    path.lineTo(cx + s * 0.08f, cy + s * 0.03f);
                    path.lineTo(cx + s * 0.20f, cy - s * 0.04f);
                    canvas.drawPath(path, thinStroke);
                    break;
                }
                case ICON_LEICA: {
                    // 徕卡标志外圈与正中红标圆点
                    canvas.drawCircle(cx, cy, s * 0.37f, stroke);
                    canvas.drawCircle(cx, cy, s * 0.17f, leicaRed);
                    break;
                }
                case ICON_RICOH: {
                    // 理光 GR 四角街拍取景框与中心对焦点
                    float e = s * 0.36f;
                    float leg = s * 0.19f;
                    // 左上
                    canvas.drawLine(cx - e, cy - e + leg, cx - e, cy - e, stroke);
                    canvas.drawLine(cx - e, cy - e, cx - e + leg, cy - e, stroke);
                    // 右上
                    canvas.drawLine(cx + e - leg, cy - e, cx + e, cy - e, stroke);
                    canvas.drawLine(cx + e, cy - e, cx + e, cy - e + leg, stroke);
                    // 左下
                    canvas.drawLine(cx - e, cy + e - leg, cx - e, cy + e, stroke);
                    canvas.drawLine(cx - e, cy + e, cx - e + leg, cy + e, stroke);
                    // 右下
                    canvas.drawLine(cx + e - leg, cy + e, cx + e, cy + e, stroke);
                    canvas.drawLine(cx + e, cy + e, cx + e, cy + e - leg, stroke);
                    canvas.drawCircle(cx, cy, s * 0.075f, fill);
                    break;
                }
                case ICON_FILM: {
                    // 35mm 胶片齿孔画幅（胶片模拟）
                    RectF frame = new RectF(cx - s * 0.39f, cy - s * 0.29f, cx + s * 0.39f, cy + s * 0.29f);
                    canvas.drawRoundRect(frame, s * 0.06f, s * 0.06f, thinStroke);
                    float topY = frame.top + s * 0.10f;
                    float botY = frame.bottom - s * 0.10f;
                    canvas.drawLine(frame.left, topY, frame.right, topY, thinStroke);
                    canvas.drawLine(frame.left, botY, frame.right, botY, thinStroke);
                    for (int k = -1; k <= 1; k++) {
                        float x = cx + k * s * 0.21f;
                        canvas.drawLine(x, frame.top, x, topY, thinStroke);
                        canvas.drawLine(x, botY, x, frame.bottom, thinStroke);
                    }
                    break;
                }
                case ICON_IMPORTED:
                default: {
                    // 导入箭头托盘
                    canvas.drawLine(cx, cy - s * 0.34f, cx, cy + s * 0.16f, stroke);
                    canvas.drawLine(cx - s * 0.16f, cy + s * 0.01f, cx, cy + s * 0.18f, stroke);
                    canvas.drawLine(cx + s * 0.16f, cy + s * 0.01f, cx, cy + s * 0.18f, stroke);
                    canvas.drawLine(cx - s * 0.33f, cy + s * 0.26f, cx - s * 0.33f, cy + s * 0.35f, stroke);
                    canvas.drawLine(cx - s * 0.33f, cy + s * 0.35f, cx + s * 0.33f, cy + s * 0.35f, stroke);
                    canvas.drawLine(cx + s * 0.33f, cy + s * 0.35f, cx + s * 0.33f, cy + s * 0.26f, stroke);
                    break;
                }
            }
        }

        @Override public void setAlpha(int alpha) {
            stroke.setAlpha(alpha);
            thinStroke.setAlpha(alpha);
            fill.setAlpha(alpha);
            leicaRed.setAlpha(alpha);
        }

        @Override public void setColorFilter(ColorFilter colorFilter) {
            stroke.setColorFilter(colorFilter);
            thinStroke.setColorFilter(colorFilter);
            fill.setColorFilter(colorFilter);
            leicaRed.setColorFilter(colorFilter);
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
