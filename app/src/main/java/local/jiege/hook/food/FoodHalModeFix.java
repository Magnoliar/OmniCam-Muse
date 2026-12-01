package local.jiege.hook.food;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * Find X10 Pro Max only (switch x10_food): FineFoodMode sends KEY_CAMERA_MODE = "fine_food_mode" and
 * KEY_FINEFOOD_CAPTURE_ENABLE = true (com.oplus.finefood.capture.enable) to the MTK HAL and sets
 * CameraRequestTag.mbFineFoodEnable = true for APS. The X10PM MTK HAL lacks FineFood tuning and returns
 * malformed YUV frames (missing hdr.transform.data and green-block bottom regions on captures).
 *
 * This hook preserves FineFoodMode's camera UI and gourmet filter group while rewriting the HAL mode name
 * to "photo_mode" and neutralizing KEY_FINEFOOD_CAPTURE_ENABLE / mbFineFoodEnable before HAL / APS execution.
 */
public final class FoodHalModeFix {
    private static final String TAG = "FoodPort";
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String HAL_MODE = "photo_mode";
    private static volatile boolean loggedConfigure = false;
    private static volatile boolean loggedAps = false;

    private FoodHalModeFix() {}

    public static void installCamera(ClassLoader classLoader) {
        final Class<?> fineFood = XposedHelpers.findClass(SDK + "producer.mode.FineFoodMode", classLoader);
        final Class<?> requestKey = XposedHelpers.findClass(SDK + "metadata.RequestKey", classLoader);
        final Class<?> uConfigKeys = XposedHelpers.findClass(SDK + "metadata.UConfigureKeys", classLoader);
        final Object cameraModeKey = XposedHelpers.getStaticObjectField(uConfigKeys, "KEY_CAMERA_MODE");
        Object fineFoodEnableKeyTmp = null;
        try {
            fineFoodEnableKeyTmp = XposedHelpers.getStaticObjectField(uConfigKeys, "KEY_FINEFOOD_CAPTURE_ENABLE");
        } catch (Throwable ignored) {
            // Optional on builds where the field name differs; APS hook still neutralizes mbFineFoodEnable.
        }
        final Object fineFoodEnableKey = fineFoodEnableKeyTmp;

        XposedHelpers.findAndHookMethod(fineFood, "updateStageParameterBuilder",
            SDK + "metadata.parameter.PreviewParameter$Builder", String.class, String.class,
            SDK + "common.util.CameraRequestTag", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable()) return;
                    Object builder = param.args[0];
                    Object tag = param.args[3];
                    try {
                        if (builder != null) {
                            Object hasMode = XposedHelpers.callMethod(builder, "containCustomKey",
                                new Class<?>[] {requestKey}, cameraModeKey);
                            if (Boolean.TRUE.equals(hasMode)) {
                                Object oldMode = XposedHelpers.callMethod(builder, "get",
                                    new Class<?>[] {requestKey}, cameraModeKey);
                                if (!HAL_MODE.equals(oldMode)) {
                                    XposedHelpers.callMethod(builder, "set",
                                        new Class<?>[] {requestKey, Object.class}, cameraModeKey, HAL_MODE);
                                    if (!loggedConfigure) {
                                        loggedConfigure = true;
                                        Log.i(TAG, "X10PM FineFood: HAL mode " + oldMode + " -> " + HAL_MODE);
                                    }
                                }
                            }
                            if (fineFoodEnableKey != null) {
                                Object hasFlag = XposedHelpers.callMethod(builder, "containCustomKey",
                                    new Class<?>[] {requestKey}, fineFoodEnableKey);
                                if (Boolean.TRUE.equals(hasFlag)) {
                                    XposedHelpers.callMethod(builder, "set",
                                        new Class<?>[] {requestKey, Object.class}, fineFoodEnableKey, Boolean.FALSE);
                                }
                            }
                        }
                        if (tag != null) {
                            try {
                                if (XposedHelpers.getBooleanField(tag, "mbFineFoodEnable")) {
                                    XposedHelpers.setBooleanField(tag, "mbFineFoodEnable", false);
                                }
                            } catch (Throwable ignored) {}
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "X10PM FineFood HAL fix failed", error);
                    }
                }
            });

        XposedHelpers.findAndHookMethod(SDK + "consumer.ApsProcessor", classLoader, "createMetaItemInfo",
            SDK + "common.util.CameraRequestTag", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object tag = param.args[0];
                    if (tag == null) return;
                    try {
                        if (XposedHelpers.getBooleanField(tag, "mbFineFoodEnable")) {
                            XposedHelpers.setBooleanField(tag, "mbFineFoodEnable", false);
                            if (!loggedAps) {
                                loggedAps = true;
                                Log.i(TAG, "X10PM FineFood: cleared mbFineFoodEnable on APS capture tag");
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });

        Log.i(TAG, "X10PM FineFood HAL mode fix installed");
    }
}
