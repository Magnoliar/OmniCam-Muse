package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import local.jiege.hook.common.Log;

/**
 * Find X10 Pro Max only (switch x10_pop): POP 0.6x fisheye requires /odm/etc/camera/meishe_lut/fisheyelayer.rgba.bin
 * (exact 864x648 RGBA8888 = 2,239,488 bytes). When missing, Meishe outputs an all-zero (black) image.
 * The module ships meishe_lut_pop/fisheyelayer.rgba.bin; this guard acts as a safety net on both capture
 * (ApsProcessor.createMetaItemInfo) and preview (FilterProcessParameter.getRetroCcdFisheyeOpen) so a missing
 * or truncated mask falls back to fisheye disabled rather than black frames.
 */
public final class PopAssetGuard {
    private static final String TAG = "PopPort";
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String ODM_FISHEYE = "/odm/etc/camera/meishe_lut/fisheyelayer.rgba.bin";
    private static final long EXPECTED_BYTES = 864L * 648L * 4L;
    private static volatile boolean loggedMissingCapture = false;
    private static volatile boolean loggedMissingPreview = false;

    private PopAssetGuard() {}

    public static void installCamera(ClassLoader classLoader, String dataDir) {
        final String appFisheye = dataDir + "/files/pop_port/meishe_lut/fisheyelayer.rgba.bin";
        XposedHelpers.findAndHookMethod(SDK + "consumer.ApsProcessor", classLoader, "createMetaItemInfo",
            SDK + "common.util.CameraRequestTag", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object tag = param.args[0];
                    if (tag == null) return;
                    try {
                        if (!XposedHelpers.getBooleanField(tag, "mRetroFilterFishEyeEnable")) return;
                        if (hasValidMask(appFisheye)) return;
                        XposedHelpers.setBooleanField(tag, "mRetroFilterFishEyeEnable", false);
                        if (!loggedMissingCapture) {
                            loggedMissingCapture = true;
                            Log.i(TAG, "X10PM POP asset guard: fisheyelayer.rgba.bin missing/invalid, capture fisheye forced off");
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "POP capture asset guard failed", error);
                    }
                }
            });

        try {
            XposedHelpers.findAndHookMethod(
                SDK + "ipuapi.process.filter.entity.FilterProcessParameter",
                classLoader, "getRetroCcdFisheyeOpen", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!Boolean.TRUE.equals(param.getResult())) return;
                        if (hasValidMask(appFisheye)) return;
                        param.setResult(Boolean.FALSE);
                        if (!loggedMissingPreview) {
                            loggedMissingPreview = true;
                            Log.i(TAG, "X10PM POP asset guard: fisheyelayer.rgba.bin missing/invalid, preview fisheye forced off");
                        }
                    }
                });
        } catch (Throwable ignored) {
            // Preview IPU SDK class may live in another loader or variant; capture guard remains active.
        }
        Log.i(TAG, "X10PM POP asset guard installed (mask valid=" + hasValidMask(appFisheye) + ")");
    }

    private static boolean hasValidMask(String appFisheye) {
        return isValidFile(ODM_FISHEYE) || isValidFile(appFisheye);
    }

    private static boolean isValidFile(String path) {
        File f = new File(path);
        return f.isFile() && f.length() == EXPECTED_BYTES;
    }
}
