package local.jiege.hook.tilt;

import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * JNI bridge for X10PM self-developed optical tilt-shift bokeh & specular highlight engine
 * (tiltshift/tiltshift_hook.cpp in libjiege_native.so).
 */
public final class TiltShiftNative {
    private static final String TAG = "TiltShift";

    private TiltShiftNative() {}

    public static void syncFromPrefs() {
        int boost = Settings.getInt(ModuleSettings.TILT_BOKEH_BOOST);
        int rim = Settings.getInt(ModuleSettings.TILT_RIM_STRENGTH);
        int blur = Settings.getInt(ModuleSettings.TILT_BLUR_SCALE);
        try {
            nativeSetTuning(boost / 100.0f, rim / 100.0f, blur / 100.0f);
            Log.i(TAG, "X10PM optical tilt-shift tuning synced: boost=" + boost + "%, rim=" + rim + "%, scale=" + blur + "% (hookActive=" + nativeIsActive() + ")");
        } catch (Throwable error) {
            Log.e(TAG, "TiltShiftNative JNI sync failed", error);
        }
    }

    private static native void nativeSetTuning(float bokehBoost, float rimStrength, float blurScale);

    private static native boolean nativeIsActive();
}
