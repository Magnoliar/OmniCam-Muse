package local.jiege.hook.gr;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.concurrent.ConcurrentHashMap;
import local.jiege.hook.common.Log;

/**
 * Find X10 Pro Max only (switch x10_gr): a GR capture whose Meishe LUT file is missing renders an all-zero
 * (pure green) image, because the filter node keeps "lut enable: true" when the file fails to open
 * (06_P0问题分析.md P0-5). The module now ships gr.{bw,hi.bw,nega,posi}.rgba.bin; this guard only covers a
 * future missing file: a capture whose GR filter LUT (mFilterType "gr.*", ',' separated parts) exists neither in
 * /odm/etc/camera/meishe_lut nor in the camera's pop_port/meishe_lut copy goes out with the filter off.
 * When the ODM LUT directory itself is not visible to the camera the guard does nothing (no false positives).
 */
public final class GrLutGuard {
    private static final String TAG = "GrPort";
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String ODM_LUT = "/odm/etc/camera/meishe_lut/";
    private static final ConcurrentHashMap<String, Boolean> PRESENT = new ConcurrentHashMap<>();

    private GrLutGuard() {}

    public static void installCamera(ClassLoader classLoader, String dataDir) {
        final String appLut = dataDir + "/files/pop_port/meishe_lut/";
        XposedHelpers.findAndHookMethod(SDK + "consumer.ApsProcessor", classLoader, "createMetaItemInfo",
            SDK + "common.util.CameraRequestTag", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object tag = param.args[0];
                    if (tag == null) return;
                    try {
                        Object filter = XposedHelpers.getObjectField(tag, "mFilterType");
                        if (!(filter instanceof String) || !((String) filter).startsWith("gr.")) return;
                        if (!XposedHelpers.getBooleanField(tag, "mbFilterOpen")) return;
                        String missing = missing((String) filter, appLut);
                        if (missing == null) return;
                        XposedHelpers.setBooleanField(tag, "mbFilterOpen", false);
                        XposedHelpers.setObjectField(tag, "mFilterType", "default");
                        Log.i(TAG, "X10PM GR LUT guard: " + missing + " missing, capture filter " + filter + " turned off");
                    } catch (Throwable error) {
                        Log.e(TAG, "GR LUT guard failed", error);
                    }
                }
            });
        Log.i(TAG, "X10PM GR LUT guard installed");
    }

    /** The first LUT part of the filter that is not on disk, or null (all present, or nothing can be checked). */
    private static String missing(String filter, String appLut) {
        if (!new File(ODM_LUT).isDirectory()) return null;
        for (String part : filter.split(",")) {
            final String name = part.trim();
            if (name.isEmpty() || name.indexOf('/') >= 0 || !name.endsWith(".bin")) continue;
            Boolean present = PRESENT.get(name);
            if (present == null) {
                present = new File(ODM_LUT + name).isFile() || new File(appLut + name).isFile();
                if (present) PRESENT.put(name, true);  // a missing file is checked again next time
            }
            if (!present) return name;
        }
        return null;
    }
}
