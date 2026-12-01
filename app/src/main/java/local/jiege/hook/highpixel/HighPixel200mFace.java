package local.jiege.hook.highpixel;

import java.io.File;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.MarkerSwitch;
import local.jiege.settings.ModuleSettings;

/**
 * 哈苏超清 200MP without the big-face gate. The native side (face200m.cpp) serves the decision copy
 * staged by service.sh while the marker is there; applies after the camera process restarts.
 */
public final class HighPixel200mFace {
    private HighPixel200mFace() {}

    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege/face200m");

    public static void installCamera(ClassLoader classLoader) {
        MarkerSwitch.install("HighPixel200mFace", ModuleSettings.HIGH_PIXEL_200M_NO_FACE, ROOT);
    }

    /**
     * Find X10 Pro Max: not ported (the module ships no X10PM decision copy and the native side forces the gate
     * on), so the switch is hidden in the settings app and a marker left from an earlier install is removed.
     */
    public static void installX10pm() {
        File marker = new File(ROOT, "enabled");
        if (marker.exists() && !marker.delete()) Log.i("HighPixel200mFace", "X10PM: stale marker not removed");
        Log.i("HighPixel200mFace", "X10PM: not supported, off");
    }
}
