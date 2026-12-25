package local.jiege.hook.masterfilter;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * The master mode's effect preset list (EffectData.presets): the user's custom presets (keys
 * custom_<n>) first, then one built-in preset per filter in filter list order. A preset's key,
 * name and filter type are read from its toString() ("mPresetKey=…, mPresetName='…',
 * mFilterType=…, mFilterNameResEntry=…"), not from obfuscated fields.
 */
public final class MasterPresets {
    private static final String TAG = "MasterFilter";
    private static volatile WeakReference<Object> manager = new WeakReference<>(null);
    private static volatile Runnable onRebuiltListener;
    /** 同步重建期间抑制向外部重复广播，避免 reloadStrip 递归。 */
    private static final ThreadLocal<Boolean> syncing = new ThreadLocal<>();

    private MasterPresets() {}

    /** 记录相机读取预设所用的 EffectData 管理器，便于构造期和列表重建前追踪。 */
    public static void track(Object effectData) {
        if (effectData != null && manager.get() != effectData) manager = new WeakReference<>(effectData);
    }

    /** 注册大师预设异步重建完成监听。 */
    public static void setOnRebuiltListener(Runnable listener) {
        onRebuiltListener = listener;
    }

    /** 当前线程是否正在执行由本类发起的同步重建。 */
    static boolean isSyncing() {
        return syncing.get() != null;
    }

    /** 通知监听方大师预设列表刚完成异步重建。 */
    static void notifyRebuilt() {
        Runnable listener = onRebuiltListener;
        if (listener != null) listener.run();
    }

    /** A copy of the current preset list, or an empty list before the camera built it. */
    @SuppressWarnings("unchecked")
    public static List<Object> list() {
        Object effectData = manager.get();
        if (effectData == null) return new ArrayList<>();
        try {
            List<Object> presets = (List<Object>) Symbols.get().get("EffectData.presets", effectData);
            return presets == null ? new ArrayList<>() : new ArrayList<>(presets);
        } catch (Throwable error) {
            return new ArrayList<>();
        }
    }

    /** 返回当前已追踪 EffectData 中自定义预设的数量。 */
    @SuppressWarnings("unchecked")
    public static int customCountCurrent() {
        Object effectData = manager.get();
        if (effectData == null) return 0;
        try {
            List<Object> presets = (List<Object>) Symbols.get().get("EffectData.presets", effectData);
            return presets == null ? 0 : customCount(presets);
        } catch (Throwable error) {
            return 0;
        }
    }

    /**
     * 读取当前大师预设列表，若内置段长度或顺序与 expectedTypes 不一致，则就地静默补齐后再返回副本。
     */
    @SuppressWarnings("unchecked")
    public static List<Object> ensureSyncedAndList(Symbols symbols, List<String> expectedTypes) {
        Object effectData = manager.get();
        if (effectData == null || symbols == null) return new ArrayList<>();
        try {
            LinkedList<Object> presets = (LinkedList<Object>) symbols.get("EffectData.presets", effectData);
            if (presets == null) return new ArrayList<>();
            synchronized (presets) {
                if (expectedTypes != null && !expectedTypes.isEmpty()) {
                    int custom = customCount(presets);
                    if (needsRebuild(presets, custom, expectedTypes)) {
                        syncing.set(Boolean.TRUE);
                        try {
                            while (presets.size() > custom) presets.removeLast();
                            symbols.call("EffectData.rebuild", effectData, expectedTypes, presets);
                            Log.i(TAG, "master preset list synced on strip open: " + presets.size()
                                + " (custom=" + custom + ", types=" + expectedTypes.size() + ")");
                        } finally {
                            syncing.remove();
                        }
                    }
                }
                return new ArrayList<>(presets);
            }
        } catch (Throwable error) {
            Log.e(TAG, "ensureSyncedAndList failed", error);
            return list();
        }
    }

    private static boolean needsRebuild(List<Object> presets, int customCount, List<String> expectedTypes) {
        int builtinCount = presets.size() - customCount;
        if (builtinCount != expectedTypes.size()) return true;
        for (int i = 0; i < expectedTypes.size(); i++) {
            String expected = expectedTypes.get(i);
            String actual = filterType(presets.get(customCount + i));
            if (expected == null ? actual != null : !expected.equals(actual)) return true;
        }
        return false;
    }

    /**
     * Number of custom presets at the head of the list. Counted from the list itself: the
     * repository's custom list is filled only when the camera loads storage and misses presets
     * imported or saved since.
     */
    public static int customCount(List<Object> presets) {
        int count = 0;
        for (Object preset : presets) {
            String key = key(preset);
            if (key == null || !key.startsWith("custom_")) break;
            count++;
        }
        return count;
    }

    public static String key(Object preset) {
        return value(text(preset, "{mPresetKey=", ", mPresetName='"));
    }

    public static String name(Object preset) {
        return value(text(preset, ", mPresetName='", "', mFilterType="));
    }

    public static String filterType(Object preset) {
        return value(text(preset, "', mFilterType=", ", mFilterNameResEntry="));
    }

    private static String value(String text) {
        return text == null || "null".equals(text) ? null : text;
    }

    /** Text between two labels of a preset's toString(), or null. */
    private static String text(Object preset, String label, String next) {
        String text = String.valueOf(preset);
        int start = text.indexOf(label);
        if (start < 0) return null;
        start += label.length();
        int end = text.indexOf(next, start);
        return end < 0 ? null : text.substring(start, end);
    }
}
