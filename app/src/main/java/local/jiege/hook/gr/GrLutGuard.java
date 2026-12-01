package local.jiege.hook.gr;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileInputStream;
import java.util.concurrent.ConcurrentHashMap;
import local.jiege.hook.common.Log;

/**
 * Find X10 Pro Max only (switch x10_gr): a GR capture whose Meishe LUT file is missing or corrupt renders an
 * all-zero (pure green) image, because the filter node keeps "lut enable: true" when the file fails to open.
 * The module ships v3 HDR gr.{bw,hi.bw,nega,posi}.rgba.bin; this guard verifies both existence and valid .MS-LUT
 * header (>= 116 bytes) across /odm/etc/camera/meishe_lut and pop_port/meishe_lut, and turns off broken filters.
 */
public final class GrLutGuard {
    private static final String TAG = "GrPort";
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String ODM_LUT = "/odm/etc/camera/meishe_lut/";
    private static final byte[] MAGIC = {'.', 'M', 'S', '-', 'L', 'U', 'T', ' '};
    private static final long MIN_LUT_BYTES = 116L;
    private static final ConcurrentHashMap<String, Boolean> VALID = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Boolean> LOGGED_OK = new ConcurrentHashMap<>();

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
                        String bad = invalidPart((String) filter, appLut);
                        if (bad != null) {
                            XposedHelpers.setBooleanField(tag, "mbFilterOpen", false);
                            XposedHelpers.setObjectField(tag, "mFilterType", "default");
                            Log.i(TAG, "X10PM GR LUT guard: " + bad + " missing/invalid, capture filter " + filter + " turned off");
                            return;
                        }
                        if (LOGGED_OK.putIfAbsent((String) filter, Boolean.TRUE) == null) {
                            Log.i(TAG, "X10PM GR LUT verified for capture: " + filter);
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "GR LUT guard failed", error);
                    }
                }
            });
        Log.i(TAG, "X10PM GR LUT guard installed");
    }

    /** First LUT file component that is missing or fails .MS-LUT header check, or null when valid / ODM absent. */
    private static String invalidPart(String filter, String appLut) {
        if (!new File(ODM_LUT).isDirectory()) return null;
        for (String part : filter.split(",")) {
            final String name = part.trim();
            if (name.isEmpty() || name.indexOf('/') >= 0 || !name.endsWith(".bin")) continue;
            Boolean ok = VALID.get(name);
            if (ok == null) {
                ok = isValidMsLut(ODM_LUT + name) || isValidMsLut(appLut + name);
                if (ok) VALID.put(name, Boolean.TRUE);
            }
            if (!ok) return name;
        }
        return null;
    }

    private static boolean isValidMsLut(String path) {
        File f = new File(path);
        if (!f.isFile() || f.length() < MIN_LUT_BYTES) return false;
        byte[] head = new byte[MAGIC.length];
        try (FileInputStream in = new FileInputStream(f)) {
            if (in.read(head) != MAGIC.length) return false;
        } catch (Throwable ignored) {
            return false;
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (head[i] != MAGIC[i]) return false;
        }
        return true;
    }
}
