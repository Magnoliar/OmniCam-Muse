package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * Find X10 Pro Max only (switch x10_pop): POP (RetroCameraMode) crashes camerahalserver in configureStreams
 * (libocamera_feature.so CustMvgOzTuning::format2Configuration4Sensor+172, null tuning entry) when the HAL is told
 * com.oplus.camera.mode = retro_camera_mode: the X10PM HAL has no MVG OZ tuning for that mode
 * (/workspace/work/re/06_P0问题分析.md, P0-1).
 *
 * The only place the SDK sends the mode name to the HAL is BaseMode.updateStageParameterBuilder
 * (builder.set(UConfigureKeys.KEY_CAMERA_MODE, getModeName()), configure stage only); stock SuperTextMode
 * rewrites the same key. This after-hook rewrites that one key to photo_mode for RetroCameraMode. getModeName()
 * is left alone: the APS side (retroCamera BasicTone / decision / HDR lists, apsRequestTag.mModeName) keeps
 * the POP mode.
 */
public final class PopHalModeName {
    private static final String TAG = "PopPort";
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String RETRO = "retro_camera_mode";
    private static final String HAL_MODE = "photo_mode";

    private PopHalModeName() {}

    public static void installCamera(ClassLoader classLoader) {
        final Class<?> retro = XposedHelpers.findClass(SDK + "producer.mode.RetroCameraMode", classLoader);
        final Class<?> requestKey = XposedHelpers.findClass(SDK + "metadata.RequestKey", classLoader);
        final Object cameraModeKey = XposedHelpers.getStaticObjectField(
            XposedHelpers.findClass(SDK + "metadata.UConfigureKeys", classLoader), "KEY_CAMERA_MODE");
        XposedHelpers.findAndHookMethod(SDK + "producer.mode.BaseMode", classLoader, "updateStageParameterBuilder",
            SDK + "metadata.parameter.PreviewParameter$Builder", String.class, String.class,
            SDK + "common.util.CameraRequestTag", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || !retro.isInstance(param.thisObject)) return;
                    Object builder = param.args[0];
                    if (builder == null) return;
                    try {
                        // Only where the SDK itself set the key (configure stage); never add it elsewhere.
                        Object has = XposedHelpers.callMethod(builder, "containCustomKey",
                            new Class<?>[] {requestKey}, cameraModeKey);
                        if (!Boolean.TRUE.equals(has)) return;
                        Object old = XposedHelpers.callMethod(builder, "get", new Class<?>[] {requestKey}, cameraModeKey);
                        if (HAL_MODE.equals(old)) return;
                        XposedHelpers.callMethod(builder, "set", new Class<?>[] {requestKey, Object.class},
                            cameraModeKey, HAL_MODE);
                        Log.i(TAG, "X10PM POP: HAL com.oplus.camera.mode " + old + " -> " + HAL_MODE
                            + " (stage " + param.args[1] + "/" + param.args[2] + "; app/APS mode stays " + RETRO + ")");
                    } catch (Throwable error) {
                        Log.e(TAG, "X10PM POP HAL mode rewrite failed", error);
                    }
                }
            });
        Log.i(TAG, "X10PM POP: HAL mode-name rewrite installed (RetroCameraMode -> " + HAL_MODE + ")");
    }
}
