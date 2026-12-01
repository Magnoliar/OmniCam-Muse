package local.jiege.hook.common;

import de.robv.android.xposed.XposedHelpers;

/**
 * Keys of the camera unit SDK's APS parameters (ApsParameters.Key). Camera 7.006 (X9U) declares
 * them all in common.util.ParameterKeys; the 7.013 SDK (X10PM) moved KEY_CAPTURE_ALGO_LIST to
 * consumer.apsAdapter.adapter.ApsParameters (the other keys the module uses stayed). A key is looked
 * up in ParameterKeys first, then in ApsParameters.
 */
public final class ApsKeys {
    private static final String[] HOLDERS = {
        "com.oplus.ocs.camera.common.util.ParameterKeys",
        "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ApsParameters",
    };

    private ApsKeys() {}

    public static Object get(ClassLoader classLoader, String name) {
        Throwable last = null;
        for (String holder : HOLDERS) {
            try {
                Object key = XposedHelpers.getStaticObjectField(XposedHelpers.findClass(holder, classLoader), name);
                if (key != null) return key;
            } catch (Throwable error) {
                last = error;
            }
        }
        throw new IllegalStateException("APS key " + name + " not found", last);
    }

    /** The capture algorithm list (String[]) of a request's MetaItemInfo. */
    public static Object captureAlgoList(ClassLoader classLoader) {
        return get(classLoader, "KEY_CAPTURE_ALGO_LIST");
    }
}
