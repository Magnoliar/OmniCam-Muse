package local.jiege.hook.filterpanel;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Reflection;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.hook.filters.FilterCatalog;
import local.jiege.hook.filters.FilterEntry;
import local.jiege.hook.filters.FilterScope;
import local.jiege.hook.masterfilter.MasterPresets;
import local.jiege.settings.ModuleSettings;

/**
 * 实时多缩略图滤镜条与原厂调色盘/大师调参页的双向协同控制器：
 * 1. 支持单击滤镜入口直接拉起与长曝光同源的 GPU 实时多缩略图滤镜条（长按可直达原厂调色盘/大师调参），
 *    同时完整兼容原有上滑、长按或关闭等手势模式。
 * 2. 滤镜条上方挂载动态分组快跳胶囊与「调色盘/调参」入口，零重建平滑滚动，并随滑动实时高亮所属分类。
 * 3. 在实时滤镜条中再次点击已选中的居中缩略图，可直达当前滤镜的调色盘或大师调参页。
 * 4. 在原厂调色盘与大师调参页返回按钮旁挂载「滤镜条」入口，支持无损双向切回并保留参数。
 */
public final class LegacyFilterPanel {
    private static final String TAG = "LegacyFilterPanel";
    private static final String MASTER = "professional";
    private static final String CAPTURE_PARAMS = "com.oplus.camera.feature.capture_params";
    private static final String EFFECT_STYLE = "com.oplus.feature.effect.style.support";
    private static final String FILTER_BEAN = "com.oplus.camera.filter.FilterBean";
    private static final String CAMERA = "com.oplus.camera";
    private static final String CONTAINER = "com.oplus.camera.common.view.BottomEffectContainer";
    private static final String CAPTURE_PARAM_VIEW = "com.oplus.camera.feature.captureparam.view.CaptureParamView";
    private static final String SCROLL_ANIM_LISTENER = "com.oplus.camera.filter.GLProducerRender$ScrollAnimListener";
    /** Animation of the controls coming back, as CameraControlUI.Wg hides them. */
    private static final int CONTROLS_ANIMATION = 150;
    private static final long TRANSITION_DEBOUNCE_MS = 260L;

    private static final Map<Object, WeakReference<Object>> presenters = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, WeakReference<Object>> beautyUis = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, WeakReference<Object>> effectPanels = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, WeakReference<Object>> controlUis = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, WeakReference<Object>> captureParamViews = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Activity, WeakReference<View>> rightButtons = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<View, View.OnClickListener> rawClickListeners = Collections.synchronizedMap(new WeakHashMap<>());
    /** Controls hidden for the master strip, and what was visible before (null: none hidden). */
    private static HiddenControls hiddenControls;
    /** The effect panel UI told that the filter menu is expanded (master mode path), or null. */
    private static WeakReference<Object> expandedPanel = new WeakReference<>(null);
    private static final String FILTER_MENU = "pref_filter_menu";
    /** The presenter whose strip is open, or null. */
    private static Object open;
    private static WeakReference<Activity> openActivity = new WeakReference<>(null);
    private static boolean openMaster;
    private static boolean savedPaletteList;
    /** True while opening the filter strip. */
    private static boolean opening;
    /** True while FilterPresenter.showMenu runs for the strip. */
    private static boolean stripOnly;
    private static boolean shown;
    /** True while forwarding directly into OPPO's native Palette / Master tuning panel. */
    private static boolean bypassTapToStrip;
    private static long lastTransitionMs;
    /** Logical category metadata captured when building the current strip. */
    private static FilterStripOverlay.CategoryMap currentCategories;
    private static FilterStripOverlay.CategoryMap lastNormalCategories;
    private static FilterStripOverlay.CategoryMap lastMasterCategories;
    private static int currentTotal;
    private static boolean currentReversed;
    /** Custom preset items of the current strip, named by their preset names. */
    private static final Set<Object> ownItems = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static int pendingPage = -1;

    private LegacyFilterPanel() {}

    public static void installCamera(ClassLoader classLoader) {
        final Symbols symbols = Symbols.get();
        Log.guard(TAG, "instances", () -> trackInstances(symbols, classLoader));
        Log.guard(TAG, "entry button", () -> hookButton(classLoader));
        Log.guard(TAG, "strip only", () -> hookStripOnly(symbols, classLoader));
        Log.guard(TAG, "strip items", () -> hookItems(symbols, classLoader));
        Log.guard(TAG, "strip callbacks", () -> hookStrip(symbols));
        Log.guard(TAG, "strip center tap", () -> hookCenterTap(symbols));
        Log.guard(TAG, "hide effect hint", () -> hookEffectHint(symbols));
        Log.guard(TAG, "menu hide", () -> hookHide(symbols, classLoader));
        Log.guard(TAG, "preview tap", () -> hookPreviewTap(symbols));
        Log.guard(TAG, "strip input tone", () -> hookStripTone(classLoader));
        Log.guard(TAG, "strip draw window", () -> hookDrawWindow(symbols, classLoader));
    }

    /** FilterPresenter, the beauty menu UI, the effect panel, the control UI, and Master CaptureParamView per activity. */
    private static void trackInstances(Symbols symbols, ClassLoader classLoader) {
        trackByActivity(symbols.cls("FilterPresenter"), presenters);
        trackByActivity(symbols.cls("BeautyUi"), beautyUis);
        trackByActivity(symbols.cls("EffectPanelUi"), effectPanels);
        trackByActivity(symbols.cls("ControlUi"), controlUis);
        Class<?> captureParamClass = XposedHelpers.findClassIfExists(CAPTURE_PARAM_VIEW, classLoader);
        if (captureParamClass != null) {
            trackByActivity(captureParamClass, captureParamViews);
        }
    }

    private static void trackByActivity(Class<?> type, final Map<Object, WeakReference<Object>> instances) {
        XposedBridge.hookAllConstructors(type, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                for (Object arg : param.args) {
                    Activity activity = arg instanceof Context ? activityOf((Context) arg) : null;
                    if (activity == null && arg != null && !(arg instanceof Context)) {
                        try {
                            activity = (Activity) Reflection.findFieldByType(arg, "android.app.Activity");
                        } catch (Throwable ignored) {
                            // not a presenter
                        }
                    }
                    if (activity != null) {
                        instances.put(activity, new WeakReference<>(param.thisObject));
                        return;
                    }
                }
            }
        });
    }

    private static Object of(Map<Object, WeakReference<Object>> instances, Activity activity) {
        WeakReference<Object> reference = activity == null ? null : instances.get(activity);
        return reference == null ? null : reference.get();
    }

    private static View buttonOf(Activity activity) {
        WeakReference<View> reference = activity == null ? null : rightButtons.get(activity);
        return reference == null ? null : reference.get();
    }

    private static final class MenuTapWrapper implements View.OnClickListener {
        private final View.OnClickListener wrapped;

        MenuTapWrapper(View.OnClickListener wrapped) {
            this.wrapped = wrapped;
        }

        @Override public void onClick(View view) {
            if (!bypassTapToStrip && trigger() == ModuleSettings.FILTER_PANEL_TAP_STRIP && open(view)) {
                return;
            }
            wrapped.onClick(view);
        }
    }

    private static boolean isRightEnterButton(View view) {
        if (view.getId() <= 0) return false;
        try {
            return "camera_menu_right_enter_button".equals(view.getResources().getResourceEntryName(view.getId()));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void hookButton(ClassLoader classLoader) {
        final Class<?> menuButtonClass = XposedHelpers.findClass("com.oplus.camera.ui.effectcontainer.MenuRightButton", classLoader);
        XposedHelpers.findAndHookMethod(View.class, "setOnClickListener", View.OnClickListener.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!menuButtonClass.isInstance(param.thisObject)) return;
                View button = (View) param.thisObject;
                if (!isRightEnterButton(button)) return;
                View.OnClickListener listener = (View.OnClickListener) param.args[0];
                if (listener != null && !(listener instanceof MenuTapWrapper)) {
                    rawClickListeners.put(button, listener);
                    param.args[0] = new MenuTapWrapper(listener);
                }
            }
        });
        XposedHelpers.findAndHookMethod(menuButtonClass, "onAttachedToWindow", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                View button = (View) param.thisObject;
                if (!isRightEnterButton(button)) return;
                Activity activity = activityOf(button.getContext());
                if (activity != null) rightButtons.put(activity, new WeakReference<>(button));
                wrapExistingClickListener(button);
                button.setOnLongClickListener(view -> {
                    int mode = trigger();
                    if (mode == ModuleSettings.FILTER_PANEL_LONG_PRESS) {
                        if (!open(view)) return false;
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        return true;
                    }
                    if (mode == ModuleSettings.FILTER_PANEL_TAP_STRIP && canOfferStrip(activityOf(view.getContext()))) {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        invokeRawClick(view);
                        return true;
                    }
                    return false;
                });
                button.setOnTouchListener(new SwipeUp());
            }
        });
    }

    /** 若相机在 hook 安装前就绑定过 OnClickListener，补充包装并保存原始点击监听器。 */
    private static void wrapExistingClickListener(View button) {
        try {
            Object listenerInfo = XposedHelpers.callMethod(button, "getListenerInfo");
            if (listenerInfo == null) return;
            View.OnClickListener existing = (View.OnClickListener) XposedHelpers.getObjectField(listenerInfo, "mOnClickListener");
            if (existing != null && !(existing instanceof MenuTapWrapper)) {
                rawClickListeners.put(button, existing);
                XposedHelpers.setObjectField(listenerInfo, "mOnClickListener", new MenuTapWrapper(existing));
            }
        } catch (Throwable ignored) {
        }
    }

    /** How the strip is opened (ModuleSettings.FILTER_PANEL_TRIGGER). */
    private static int trigger() {
        return Settings.getInt(ModuleSettings.FILTER_PANEL_TRIGGER);
    }

    /** Swipe distance that opens the strip, in dp. */
    private static final float SWIPE_UP_DP = 24f;

    /**
     * A swipe toward the top of the phone along its long side, whatever way the screen is turned,
     * opens the strip. The button then gets a cancel, so neither its tap nor its long press
     * follows; touches that do not swipe that way reach the button unchanged.
     */
    private static final class SwipeUp implements View.OnTouchListener {
        private float downX, downY;
        private boolean opened;

        @Override public boolean onTouch(View button, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    opened = false;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (opened) return true;
                    if (towardTop(button, event.getRawX() - downX, event.getRawY() - downY) < SWIPE_UP_DP * button.getResources().getDisplayMetrics().density) return false;
                    if (trigger() != ModuleSettings.FILTER_PANEL_SWIPE_UP || !open(button)) return false;
                    opened = true;
                    button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    button.onTouchEvent(cancel);
                    cancel.recycle();
                    return true;
                default:
                    return opened;
            }
        }

        /** The movement toward the phone's top edge (its natural orientation), from a screen movement. */
        private static float towardTop(View button, float dx, float dy) {
            android.view.Display display = button.getDisplay();
            switch (display == null ? android.view.Surface.ROTATION_0 : display.getRotation()) {
                case android.view.Surface.ROTATION_90: return -dx;
                case android.view.Surface.ROTATION_180: return dy;
                case android.view.Surface.ROTATION_270: return dx;
                default: return -dy;
            }
        }
    }

    private static boolean canOfferStrip(Activity activity) {
        if (activity == null || trigger() == ModuleSettings.FILTER_PANEL_NONE) return false;
        Object presenter = of(presenters, activity);
        if (presenter == null) return false;
        try {
            Symbols symbols = Symbols.get();
            boolean master = MASTER.equals(symbols.get("FeaturePresenter.modeName", presenter));
            if (master ? of(effectPanels, activity) == null : of(beautyUis, activity) == null) return false;
            if (!master && !Boolean.TRUE.equals(symbols.call("FilterPresenter.palette", presenter))) return false;
            return Boolean.TRUE.equals(symbols.call("FilterPresenter.styleMode", presenter));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean open(View button) {
        try {
            Activity activity = activityOf(button.getContext());
            if (activity != null) rightButtons.put(activity, new WeakReference<>(button));
            Object presenter = of(presenters, activity);
            Object beautyUi = of(beautyUis, activity);
            Object effectPanel = of(effectPanels, activity);
            if (presenter == null) return false;
            Symbols symbols = Symbols.get();
            boolean master = MASTER.equals(symbols.get("FeaturePresenter.modeName", presenter));
            // The beauty menu object of an earlier mode may outlive that mode: the path follows the mode.
            if (master) beautyUi = null;
            if (master ? effectPanel == null : beautyUi == null) {
                Log.i(TAG, "strip ignored: " + (master ? "effect panel" : "beauty menu") + " unknown");
                return false;
            }
            if (!master && !Boolean.TRUE.equals(symbols.call("FilterPresenter.palette", presenter))) return false;
            if (!Boolean.TRUE.equals(symbols.call("FilterPresenter.styleMode", presenter))) return false;
            if (!show(symbols, activity, presenter, beautyUi, effectPanel, master)) return false;
            button.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            return true;
        } catch (Throwable error) {
            Log.e(TAG, "open strip failed", error);
            return false;
        }
    }

    private static boolean show(Symbols symbols, Activity activity, Object presenter, Object beautyUi, Object effectPanel, boolean master) throws Throwable {
        if (open == null) savedPaletteList = (Boolean) symbols.get("FilterPresenter.paletteList", presenter);
        open = presenter;
        openActivity = new WeakReference<>(activity);
        openMaster = master;
        symbols.set("FilterPresenter.paletteList", presenter, Boolean.TRUE);
        shown = false;
        opening = true;
        try {
            if (!master) {
                // the filter entry's tap past its beauty checks: menu type 3, animated
                symbols.call("BeautyUi.openMenu", beautyUi, 3, Boolean.TRUE, Boolean.TRUE, Boolean.FALSE);
            } else {
                // master mode has no beauty menu: the strip, then the effect panel's own expand
                Object menu = menuOf(symbols, presenter);
                XposedHelpers.callMethod(menu, "setPaletteMode", Boolean.FALSE);
                symbols.call("FilterMenu.show", menu, "common", Boolean.TRUE);
                symbols.call("FilterPresenter.reloadStrip", presenter);
                symbols.call("EffectPanelUi.expand", effectPanel, FILTER_MENU);
                expandedPanel = new WeakReference<>(effectPanel);
                hideControls(symbols, activity);
                shown = true;
            }
        } finally {
            opening = false;
        }
        if (!shown) {
            close(menuOf(symbols, presenter), true);
            Log.i(TAG, "strip not opened, the filter entry refused");
            return false;
        }
        int page = currentPage(symbols, presenter);
        Object menu = menuOf(symbols, presenter);
        View container = (View) Reflection.findFieldByType(menu, CONTAINER);
        if (container != null) {
            FilterStripOverlay.suppressEffectHint(container);
            FilterStripOverlay.CategoryMap map = currentCategories != null
                ? currentCategories
                : (master ? lastMasterCategories : lastNormalCategories);
            FilterStripOverlay.showStripBar(activity, container, map, page, master,
                new FilterStripOverlay.StripCallbacks() {
                    @Override public void onJumpToPage(int targetPage) {
                        jumpToPage(targetPage);
                    }

                    @Override public void onOpenTuning() {
                        switchStripToTuning(activity);
                    }
                });
        }
        Log.i(TAG, "strip opened (" + (master ? "master presets" : "palette filters") + ", "
            + symbols.call("FilterPresenter.styleCount", presenter) + " pages, current " + page + ")");
        return true;
    }

    /** 绕过按钮点击屏蔽与拦截，直接回调相机原厂绑定在入口按钮上的点击监听器。 */
    private static void invokeRawClick(View button) {
        if (button == null) return;
        View.OnClickListener raw = rawClickListeners.get(button);
        bypassTapToStrip = true;
        try {
            if (raw != null) {
                raw.onClick(button);
            } else {
                button.performClick();
            }
        } finally {
            bypassTapToStrip = false;
        }
    }

    /** 从实时滤镜条无缝切换到当前滤镜的原厂调色盘或大师调参页。 */
    private static void switchStripToTuning(Activity activity) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastTransitionMs < TRANSITION_DEBOUNCE_MS) return;
        lastTransitionMs = now;
        final Object presenter = open;
        final boolean wasMaster = openMaster;
        final View button = buttonOf(activity);
        if (presenter == null) return;
        try {
            if (pendingPage >= 0) {
                int page = pendingPage;
                pendingPage = -1;
                selectPage(Symbols.get(), presenter, page);
            }
            Symbols symbols = Symbols.get();
            Object menu = menuOf(symbols, presenter);
            FilterStripOverlay.hideStripBar(activity);
            symbols.call("FilterMenu.hideAnimated", menu, Boolean.FALSE);
            close(menu, false);
            if (!wasMaster) {
                // 美颜底座本身已展开（控件已隐藏），直接由 FilterPresenter.showMenu(true) 切入调色盘视图
                main.post(() -> {
                    try {
                        Symbols.get().call("FilterPresenter.showMenu", presenter, Boolean.TRUE);
                    } catch (Throwable error) {
                        Log.e(TAG, "open palette from strip failed", error);
                    }
                });
            } else if (button != null) {
                // 大师模式无美颜底座，已还原大师控制条与折叠态，下一帧直接触发原厂大师效果入口
                main.postDelayed(() -> invokeRawClick(button), 70L);
            }
        } catch (Throwable error) {
            Log.e(TAG, "switchStripToTuning failed", error);
        }
    }

    /** 分组胶囊平滑锚点跳页，不重建底层列表，也不触发中间经过滤镜的切换。 */
    private static void jumpToPage(int logicalPage) {
        Object presenter = open;
        if (presenter == null) return;
        try {
            Symbols symbols = Symbols.get();
            int total = (Integer) symbols.call("FilterPresenter.styleCount", presenter);
            if (total <= 0) return;
            int clamped = Math.max(0, Math.min(total - 1, logicalPage));
            int stripIdx = currentReversed ? (total - 1 - clamped) : clamped;
            Object strip = symbols.get("FilterMenu.strip", menuOf(symbols, presenter));
            float targetPos = (Float) symbols.call("FilterStrip.positionOf", strip, stripIdx);
            pendingPage = -1;
            symbols.call("FilterStrip.selectIndex", strip, stripIdx, Boolean.FALSE);

            ClassLoader cl = strip.getClass().getClassLoader();
            Class<?> listenerIfc = XposedHelpers.findClass(SCROLL_ANIM_LISTENER, cl);
            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[]{listenerIfc}, new InvocationHandler() {
                @Override public Object invoke(Object o, Method method, Object[] args) {
                    if ("onAnimationEnd".equals(method.getName())) {
                        ((View) strip).post(() -> {
                            try {
                                symbols.call("FilterStrip.cancelScroll", strip, Boolean.TRUE);
                            } catch (Throwable ignored) {
                            }
                        });
                    }
                    return null;
                }
            });
            Interpolator interp = new DecelerateInterpolator(2.0f);
            symbols.call("FilterStrip.animateTo", strip, targetPos, 20, interp, proxy);
            FilterStripOverlay.highlightPage(openActivity.get(), clamped);
        } catch (Throwable error) {
            Log.e(TAG, "jumpToPage failed", error);
        }
    }

    /** 在实时滤镜条中再次点击已选中的居中缩略图时，直接进入调色盘或大师调参页。 */
    private static void hookCenterTap(final Symbols symbols) {
        XposedBridge.hookMethod(symbols.method("FilterStrip.clickToScroll"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Object presenter = open;
                if (presenter == null || opening || !Settings.get(ModuleSettings.FILTER_STRIP_TAP_CENTER_TUNE)) return;
                try {
                    View strip = (View) param.thisObject;
                    MotionEvent ev = (MotionEvent) param.args[0];
                    float currPos = (Float) XposedHelpers.callMethod(strip, "getCurrPosition");
                    float centerX = strip.getWidth() / 2.0f;
                    float tapPos = currPos - (centerX - ev.getX());
                    int tappedIdx = (Integer) symbols.call("FilterStrip.indexAt", strip, tapPos);
                    float itemPos = (Float) symbols.call("FilterStrip.positionOf", strip, tappedIdx);
                    float elemW = (Float) XposedHelpers.callMethod(strip, "getElementWidth");
                    float halfW = elemW / 2.0f;
                    if (Math.abs(ev.getX() - centerX) > halfW || ev.getY() > elemW * 1.15f) return;
                    if (Math.abs(tapPos - itemPos) > halfW || Math.abs(currPos - itemPos) > halfW * 0.45f) return;
                    int logicalTapped = currentReversed && currentTotal > 0 ? (currentTotal - 1 - tappedIdx) : tappedIdx;
                    if (logicalTapped != currentPage(symbols, presenter)) return;
                    param.setResult(null);
                    strip.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    switchStripToTuning(activityOf(strip.getContext()));
                } catch (Throwable error) {
                    Log.e(TAG, "center tap tune failed", error);
                }
            }
        });
    }

    /** 打开实时滤镜条期间抑制原厂「风格」文字提示，仅保留透明占位高度给快跳栏。 */
    private static void hookEffectHint(final Symbols symbols) {
        XposedBridge.hookMethod(symbols.method("FilterMenu.showEffectHint"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (open == null) return;
                param.setResult(null);
                try {
                    View container = (View) Reflection.findFieldByType(param.thisObject, CONTAINER);
                    if (container != null) FilterStripOverlay.suppressEffectHint(container);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** Inside showMenu for the strip, neither the palette nor the master cards take the menu. */
    private static void hookStripOnly(Symbols symbols, ClassLoader classLoader) {
        XposedBridge.hookMethod(symbols.method("FilterPresenter.showMenu"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (opening && param.thisObject == open) stripOnly = true;
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!stripOnly) return;
                stripOnly = false;
                shown = !param.hasThrowable();
            }
        });
        XposedBridge.hookMethod(symbols.method("FilterPresenter.palette"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (stripOnly) param.setResult(Boolean.FALSE);
            }
        });
        XposedHelpers.findAndHookMethod("com.oplus.camera.configure.CameraConfig", classLoader, "getConfigBooleanValue", String.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (stripOnly && EFFECT_STYLE.equals(param.args[0])) param.setResult(Boolean.FALSE);
            }
        });
    }

    /** 大师模式隐藏的通用控件与 CaptureParamView 参数条子视图集合，收起滤镜条时原样恢复。 */
    private static final class HiddenControls {
        final WeakReference<Object> control;
        final boolean mainShutter, thumbnail, switchCamera, sideShutter, sideShutterEnabled;
        final List<View> hiddenMasterViews = new ArrayList<>();

        HiddenControls(Object control, Activity activity, View side, Object captureParamView) {
            this.control = new WeakReference<>(control);
            mainShutter = visible(activity, "shutter_button");
            thumbnail = visible(activity, "thumbnail");
            switchCamera = visible(activity, "switch_camera_button");
            sideShutter = side != null && side.getVisibility() == View.VISIBLE;
            sideShutterEnabled = side == null || side.isEnabled();
            collectAndHideMasterViews(captureParamView);
        }

        private void collectAndHideMasterViews(Object captureParamView) {
            if (captureParamView == null) return;
            Set<View> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Field field : captureParamView.getClass().getDeclaredFields()) {
                if (!View.class.isAssignableFrom(field.getType())) continue;
                try {
                    field.setAccessible(true);
                    View v = (View) field.get(captureParamView);
                    if (v != null && v.isAttachedToWindow() && v.getVisibility() == View.VISIBLE && seen.add(v)) {
                        hiddenMasterViews.add(v);
                        v.animate().cancel();
                        v.setVisibility(View.INVISIBLE);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (captureParamView instanceof View) {
                View self = (View) captureParamView;
                if (self.isAttachedToWindow() && self.getVisibility() == View.VISIBLE && seen.add(self)) {
                    hiddenMasterViews.add(self);
                    self.animate().cancel();
                    self.setVisibility(View.INVISIBLE);
                }
            }
        }

        private static boolean visible(Activity activity, String name) {
            int id = activity.getResources().getIdentifier(name, "id", CAMERA);
            View view = id == 0 ? null : activity.findViewById(id);
            return view != null && view.getVisibility() == View.VISIBLE;
        }
    }

    private static void hideControls(Symbols symbols, Activity activity) throws Throwable {
        Object control = of(controlUis, activity);
        if (control == null) {
            Log.i(TAG, "control UI unknown, controls stay");
            return;
        }
        Object captureParamView = of(captureParamViews, activity);
        hiddenControls = new HiddenControls(control, activity, (View) symbols.get("ControlUi.sideShutterView", control), captureParamView);
        symbols.call("ControlUi.hideControls", control, Boolean.TRUE);
    }

    private static void restoreControls(Symbols symbols, boolean animate) throws Throwable {
        HiddenControls hidden = hiddenControls;
        hiddenControls = null;
        if (hidden == null) return;
        for (View v : hidden.hiddenMasterViews) {
            if (!v.isAttachedToWindow()) continue;
            v.animate().cancel();
            if (animate) {
                v.setAlpha(0f);
                v.setVisibility(View.VISIBLE);
                v.animate().alpha(1f).setDuration(CONTROLS_ANIMATION).start();
            } else {
                v.setAlpha(1f);
                v.setVisibility(View.VISIBLE);
            }
        }
        Object control = hidden.control.get();
        if (control == null) return;
        int anim = animate ? CONTROLS_ANIMATION : 0;
        if (hidden.mainShutter) symbols.call("ControlUi.mainShutter", control, View.VISIBLE, anim);
        if (hidden.thumbnail) symbols.call("ControlUi.thumbnail", control, View.VISIBLE, anim);
        if (hidden.switchCamera) symbols.call("ControlUi.switchCamera", control, View.VISIBLE, anim);
        if (hidden.sideShutter) symbols.call("ControlUi.sideShutter", control, View.VISIBLE);
        symbols.call("ControlUi.sideShutterEnabled", control, hidden.sideShutterEnabled);
    }

    /** The strip's items are drawn from the preview stream; ask for basic tone conversion in master mode. */
    private static void hookStripTone(ClassLoader classLoader) {
        XposedBridge.hookAllConstructors(XposedHelpers.findClass("com.oplus.camera.filter.GLModelParam", classLoader), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (open != null && openMaster) XposedHelpers.callMethod(param.thisObject, "setNeedBasicToneConvert", Boolean.TRUE);
            }
        });
    }

    /** Items drawn on each side of the centre item while the strip is open. */
    private static final int DRAWN_AROUND_CENTRE = 4;

    private static void hookDrawWindow(final Symbols symbols, ClassLoader classLoader) {
        final int[] window = new int[2];
        final ThreadLocal<int[]> pending = new ThreadLocal<>();
        XposedBridge.hookAllMethods(XposedHelpers.findClass("com.oplus.ocs.camera.ipusdk.processunit.filter.vendorsdk.meicam.MeisheFilterSdk", classLoader),
            "drawFiltersFrame", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object presenter = open;
                    if (presenter == null || param.args.length < 5 || !(param.args[0] instanceof List) || !(param.args[4] instanceof Float)) return;
                    try {
                        int size = ((List<?>) param.args[0]).size();
                        if (size <= 2 * DRAWN_AROUND_CENTRE + 1) return;
                        Object strip = symbols.get("FilterMenu.strip", menuOf(symbols, presenter));
                        int centre = Math.max(0, Math.min(size - 1, (Integer) symbols.call("FilterStrip.indexAt", strip, param.args[4])));
                        window[0] = Math.max(0, centre - DRAWN_AROUND_CENTRE);
                        window[1] = Math.min(size - 1, centre + DRAWN_AROUND_CENTRE);
                        pending.set(window);
                    } catch (Throwable error) {
                        Log.e(TAG, "strip draw window failed", error);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    pending.remove();
                }
            });
        for (Method method : XposedHelpers.findClass("com.meicam.effect.oppo.MeisheRender", classLoader).getDeclaredMethods()) {
            Class<?>[] types = method.getParameterTypes();
            if (!"drawFiltersFrame".equals(method.getName()) || types.length != 9) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    int[] range = pending.get();
                    if (range == null) return;
                    param.args[6] = range[0];
                    param.args[7] = range[1];
                }
            });
        }
    }

    /** While the master strip is open its effect panel counts as expanded, so a tap on the preview revokes it. */
    private static void hookPreviewTap(final Symbols symbols) {
        Class<?> base = symbols.cls("EffectPanelBase");
        XposedHelpers.findAndHookMethod(base, "isExpanded", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (open != null && param.thisObject == expandedPanel.get()) param.setResult(Boolean.TRUE);
            }
        });
        XposedBridge.hookMethod(symbols.method("EffectPanelBase.revoke"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Object presenter = open;
                if (presenter == null || param.thisObject != expandedPanel.get()) return;
                try {
                    symbols.call("FilterMenu.hideAnimated", menuOf(symbols, presenter), Boolean.TRUE);
                } catch (Throwable error) {
                    Log.e(TAG, "strip revoke failed", error);
                }
            }
        });
    }

    private static Object menuOf(Symbols symbols, Object presenter) throws Throwable {
        return symbols.call("FilterMenuHolder.menu", symbols.get("FilterPresenter.menus", presenter));
    }

    /** Ends with the strip's container fading out. */
    private static void hookHide(Symbols symbols, ClassLoader classLoader) {
        XposedHelpers.findAndHookMethod(CONTAINER, classLoader, "setVisibilityState", XposedHelpers.findClass(CONTAINER + "$VisibilityState", classLoader), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object presenter = open;
                if (presenter == null || opening) return;
                String state = String.valueOf(param.args[0]);
                if (!"FADING_OUT".equals(state) && !"HIDDEN".equals(state)) return;
                try {
                    Object menu = menuOf(Symbols.get(), presenter);
                    if (Reflection.findFieldByType(menu, CONTAINER) == param.thisObject) close(menu, true);
                } catch (Throwable error) {
                    Log.e(TAG, "strip close check failed", error);
                }
            }
        });
        XposedBridge.hookMethod(symbols.method("FilterMenu.show"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!opening) close(param.thisObject, true);
            }
        });
    }

    private static void close(Object menu, boolean animateControls) {
        Object presenter = open;
        if (presenter == null) return;
        try {
            if (menuOf(Symbols.get(), presenter) != menu) return;
            Symbols.get().set("FilterPresenter.paletteList", presenter, savedPaletteList);
        } catch (Throwable error) {
            Log.e(TAG, "strip close failed", error);
        }
        Activity activity = openActivity.get();
        FilterStripOverlay.hideStripBar(activity);
        open = null;
        openActivity = new WeakReference<>(null);
        currentCategories = null;
        currentTotal = 0;
        currentReversed = false;
        pendingPage = -1;
        Object panel = expandedPanel.get();
        expandedPanel = new WeakReference<>(null);
        if (panel != null) {
            try {
                restoreControls(Symbols.get(), animateControls);
                Symbols.get().call("EffectPanelUi.collapse", panel, FILTER_MENU, Boolean.valueOf(animateControls), Boolean.valueOf(animateControls));
            } catch (Throwable error) {
                Log.e(TAG, "effect panel collapse failed", error);
            }
        }
        Log.i(TAG, "strip closed");
    }

    /** The strip's renderer redraws its name texture only when the current item changes. */
    private static void forgetNames(Symbols symbols, Object presenter) throws Throwable {
        Object strip = symbols.get("FilterMenu.strip", menuOf(symbols, presenter));
        Object renderer = Reflection.findFieldByType(strip, "com.oplus.camera.filter.GLProducerRender2DHorizontal");
        Object marquee = renderer == null ? null : XposedHelpers.getObjectField(renderer, "mFilterNameMarquee");
        if (marquee != null) XposedHelpers.setIntField(marquee, "mCurFilterIndex", -1);
    }

    /** The strip items: one per page, plus logical category metadata for quick-jump bar. */
    private static void hookItems(final Symbols symbols, ClassLoader classLoader) {
        XposedBridge.hookAllMethods(XposedHelpers.findClass("com.oplus.camera.filter.FilterHelper", classLoader), "setImageResourceHorizontal", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Object presenter = open;
                if (presenter == null) return;
                try {
                    forgetNames(symbols, presenter);
                    int listArg = -1;
                    for (int i = 0; i < param.args.length; i++) {
                        if (param.args[i] instanceof List) { listArg = i; break; }
                    }
                    if (listArg < 0 || !(param.args[2] instanceof Integer)) return;
                    List<?> items = (List<?>) param.args[listArg];
                    ArrayList<Object> pages;
                    int customCount = 0;
                    if (openMaster) {
                        List<Object> presets = MasterPresets.list();
                        customCount = MasterPresets.customCount(presets);
                        pages = presetItems(symbols, presenter, items, presets, classLoader);
                    } else {
                        pages = new ArrayList<>(items);
                    }
                    cardNames(pages, openMaster ? FilterScope.MASTER : FilterScope.NORMAL, (android.content.res.Resources) param.args[0], classLoader);
                    currentCategories = FilterStripOverlay.buildCategories(pages, openMaster, customCount);
                    if (openMaster) lastMasterCategories = currentCategories;
                    else lastNormalCategories = currentCategories;
                    currentTotal = pages.size();
                    boolean reversed = listArg > 0 && Boolean.TRUE.equals(param.args[listArg - 1]);
                    currentReversed = reversed;
                    if (openMaster && reversed) Collections.reverse(pages);
                    param.args[listArg] = pages;
                    int page = currentPage(symbols, presenter);
                    param.args[2] = page;
                    final FilterStripOverlay.CategoryMap refreshed = currentCategories;
                    main.post(() -> {
                        if (open == presenter) {
                            FilterStripOverlay.updateCategories(openActivity.get(), refreshed, page);
                        }
                    });
                } catch (Throwable error) {
                    Log.e(TAG, "strip items failed", error);
                }
            }
        });
    }

    /** One item per preset page: custom presets by preset name, built-in ones as the filter's strip item. */
    private static ArrayList<Object> presetItems(Symbols symbols, Object presenter, List<?> filterItems, List<Object> presets, ClassLoader classLoader) throws Throwable {
        ownItems.clear();
        int custom = MasterPresets.customCount(presets);
        int total = (Integer) symbols.call("FilterPresenter.styleCount", presenter);
        Map<String, Object> byType = new HashMap<>();
        for (Object item : filterItems) byType.put((String) XposedHelpers.getObjectField(item, "mType"), item);
        ArrayList<Object> pages = new ArrayList<>(total);
        for (int page = 0; page < total && page < presets.size(); page++) {
            Object preset = presets.get(page);
            String type = MasterPresets.filterType(preset);
            Object item = byType.get(type);
            String name = page < custom ? MasterPresets.name(preset) : null;
            if (name != null) {
                item = item(classLoader, type, name);
                ownItems.add(item);
            } else if (item == null) {
                item = item(classLoader, type, type);
            }
            pages.add(item);
        }
        return pages;
    }

    /** The names the cards show: a catalog filter's title, 标准 for 无. */
    private static void cardNames(List<Object> items, FilterScope scope, android.content.res.Resources resources, ClassLoader classLoader) throws Throwable {
        int none = resources.getIdentifier("camera_filter_none", "string", CAMERA);
        int standard = resources.getIdentifier("effect_style_standard", "string", CAMERA);
        String noneName = none == 0 ? null : resources.getString(none);
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            if (ownItems.contains(item)) continue;
            String type = (String) XposedHelpers.getObjectField(item, "mType");
            FilterEntry entry = type == null ? null : FilterCatalog.get(scope).find(type);
            String name = entry != null && entry.title != null ? entry.title
                : standard != 0 && noneName != null && noneName.equals(XposedHelpers.getObjectField(item, "mName")) ? resources.getString(standard) : null;
            if (name != null) items.set(i, item(classLoader, type, name));
        }
    }

    private static Object item(ClassLoader classLoader, String type, Object name) throws Throwable {
        Object item = XposedHelpers.findClass(FILTER_BEAN, classLoader).getDeclaredConstructor().newInstance();
        XposedHelpers.setObjectField(item, "mType", type);
        XposedHelpers.setObjectField(item, "mName", name);
        return item;
    }

    private static void hookStrip(final Symbols symbols) {
        XposedBridge.hookMethod(symbols.method("FilterStripHost.current"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                Object presenter = open;
                if (presenter != null) param.setResult(pendingPage >= 0 ? pendingPage : currentPage(symbols, presenter));
            }
        });
        XposedBridge.hookMethod(symbols.method("FilterStripHost.inRange"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                Object presenter = open;
                if (presenter == null) return;
                int page = (Integer) param.args[0];
                param.setResult(page >= 0 && page < (Integer) symbols.call("FilterPresenter.styleCount", presenter));
            }
        });
        XposedBridge.hookMethod(symbols.method("FilterStripHost.select"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                final Object presenter = open;
                if (presenter == null) return;
                param.setResult(null);
                final int incoming = (Integer) param.args[0];
                FilterStripOverlay.highlightPage(openActivity.get(), incoming);
                boolean posted = pendingPage >= 0;
                pendingPage = incoming;
                if (posted) return;
                main.post(() -> {
                    int page = pendingPage;
                    pendingPage = -1;
                    if (page < 0 || open != presenter) return;
                    try {
                        selectPage(symbols, presenter, page);
                    } catch (Throwable error) {
                        Log.e(TAG, "page selection failed", error);
                    }
                });
            }
        });
    }

    /** The current page; read with the palette answering as it is (styleCurrent asks it). */
    private static int currentPage(Symbols symbols, Object presenter) throws Throwable {
        boolean forced = stripOnly;
        stripOnly = false;
        try {
            return (Integer) symbols.call("FilterPresenter.styleCurrent", presenter);
        } finally {
            stripOnly = forced;
        }
    }

    /** The page indicator's selection (EffectStylePageIndicator, message 3), for one page. */
    private static void selectPage(Symbols symbols, Object presenter, int page) throws Throwable {
        if (!Boolean.TRUE.equals(symbols.call("FilterPresenter.styleMode", presenter))) return;
        if (Boolean.TRUE.equals(query(symbols, presenter, "isEffectMenuSeekBarOpen", Boolean.FALSE))) {
            Log.i(TAG, "page " + page + " not selected, adjustment bar open");
            return;
        }
        int total = (Integer) symbols.call("FilterPresenter.styleCount", presenter);
        if (!Boolean.TRUE.equals(symbols.call("FilterPresenter.clampStyle", presenter, page, total))) return;
        Object request = symbols.call("FilterPresenter.previewRequest", presenter);
        XposedHelpers.callMethod(request, "beginPresetSwitch");
        int target = (Integer) symbols.get("FilterPresenter.styleTarget", presenter);
        symbols.call("FilterPresenter.storeStyle", presenter, target);
        symbols.call("FilterPresenter.applyFilter", presenter, symbols.call("FilterPresenter.styleFilter", presenter));
        symbols.call("FilterPresenter.syncPalette", presenter);
        query(symbols, presenter, "onFilterScrolling", Boolean.FALSE);
        XposedHelpers.callMethod(request, "markPresetSwitchReady");
        symbols.call("StylePager.sync", symbols.get("FilterPresenter.pager", presenter), 1, target, total, Boolean.TRUE);
        FilterStripOverlay.highlightPage(openActivity.get(), target);
    }

    private static final Map<String, Object> keys = new HashMap<>();

    /** FeaturePresenter.feature on the capture parameter feature with the key of that name. */
    private static Object query(Symbols symbols, Object presenter, String keyName, Object fallback) throws Throwable {
        return symbols.call("FeaturePresenter.feature", presenter, CAPTURE_PARAMS, key(symbols, keyName), fallback);
    }

    private static Object key(Symbols symbols, String name) throws Throwable {
        synchronized (keys) {
            Object key = keys.get(name);
            if (key == null) {
                key = Reflection.findFeatureKey(symbols.cls("FeatureKeys"), symbols.cls("FeatureKey"), name);
                keys.put(name, key);
            }
            return key;
        }
    }

    static Activity activityOf(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }
}
