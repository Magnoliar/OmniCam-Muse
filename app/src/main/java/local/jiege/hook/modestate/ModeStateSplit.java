package local.jiege.hook.modestate;

import android.text.TextUtils;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import local.jiege.hook.common.DataStore;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Reflection;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/**
 * Keeps flash, live photo, and GR RAW states per mode instead of leaking across photo modes.
 *
 * The camera switches modes through ModeSwitch.switch(fromMode, toMode, caller). Stock uses it to
 * keep POP's live photo state apart. On X10PM, GR shares pref_raw_control_key / pref_super_raw_control_key
 * with professional mode: entering GR while Pro has RAW enabled otherwise turns GR into DNG-only output.
 * Whenever isolateGrRaw is enabled, leaving or entering "gr" saves the outgoing mode's RAW keys under
 * per-mode keys and initializes "gr" to "off" on first visit so GR saves JPG + Ultra HDR by default.
 */
public final class ModeStateSplit {
    private static final String TAG = "ModeStateSplit";
    private static final String RETRO_CAMERA = "retroCamera";
    private static final String GR_MODE = "gr";
    private static boolean installed = false;
    private static boolean isolateGrRaw = false;

    private ModeStateSplit() {}

    /** One shared camera setting kept per mode. */
    private static final class State {
        final String name;
        final String setting;
        final String preference;
        Object sharedKey;
        final String factory;
        final String prefix;
        final boolean stockRetroSwap;
        final boolean grRawOnly;
        final String firstVisitDefault;
        final Map<String, Object> modeKeys = new HashMap<>();

        State(String name, String setting, String preference, String factory, String prefix,
              boolean stockRetroSwap, boolean grRawOnly, String firstVisitDefault) {
            this.name = name;
            this.setting = setting;
            this.preference = preference;
            this.factory = factory;
            this.prefix = prefix;
            this.stockRetroSwap = stockRetroSwap;
            this.grRawOnly = grRawOnly;
            this.firstVisitDefault = firstVisitDefault;
        }
    }

    public static void installCamera(ClassLoader classLoader) {
        installCamera(classLoader, false);
    }

    public static synchronized void installCamera(ClassLoader classLoader, boolean isolateGrRawFlag) {
        if (isolateGrRawFlag) isolateGrRaw = true;
        if (installed) return;
        try {
            install(classLoader);
            installed = true;
        } catch (Throwable error) {
            Log.e(TAG, "mode state split unavailable", error);
        }
    }

    private static void install(final ClassLoader classLoader) {
        final Symbols symbols = Symbols.get();
        final State[] states = {
            // DataKeys.cameraPrefs: per-camera-id file, like the flash / RAW keys themselves.
            new State("flash", ModuleSettings.FLASH_PER_MODE, "pref_camera_flashmode_key",
                "DataKeys.cameraPrefs", "pref_camera_flashmode_key_jiege_", false, false, null),
            new State("live", ModuleSettings.LIVE_PHOTO_PER_MODE, "pref_live_photo_key",
                "DataKeys.prefs", "pref_live_photo_key_jiege_", true, false, null),
            new State("raw", null, "pref_raw_control_key",
                "DataKeys.cameraPrefs", "pref_raw_control_key_jiege_", false, true, "off"),
            new State("super_raw", null, "pref_super_raw_control_key",
                "DataKeys.cameraPrefs", "pref_super_raw_control_key_jiege_", false, true, "off"),
        };
        symbols.method("DataKeys.cameraPrefs");
        symbols.method("DataKeys.prefs");

        XposedBridge.hookMethod(symbols.method("ModeSwitch.switch"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                String from = (String) param.args[0];
                String to = (String) param.args[1];
                if (TextUtils.isEmpty(from) || TextUtils.isEmpty(to) || from.equals(to)) return;
                boolean involvesGr = GR_MODE.equals(from) || GR_MODE.equals(to);
                for (State state : states) {
                    if (state.grRawOnly) {
                        if (!isolateGrRaw || !involvesGr) continue;
                    } else {
                        if (!Settings.get(state.setting)) continue;
                    }
                    if (state.stockRetroSwap && (RETRO_CAMERA.equals(from) || RETRO_CAMERA.equals(to))) continue;
                    try {
                        if (state.sharedKey == null) state.sharedKey = sharedKey(symbols, state);
                        // DataManager.getOr(key, default) dereferences the default; "" marks "not stored".
                        Object current = DataStore.get(symbols, classLoader, state.sharedKey, "");
                        if (!"".equals(current)) {
                            DataStore.put(symbols, classLoader, modeKey(symbols, state, from), current);
                        }
                        Object saved = DataStore.get(symbols, classLoader, modeKey(symbols, state, to), "");
                        boolean restore = !"".equals(saved);
                        if (restore) {
                            DataStore.put(symbols, classLoader, state.sharedKey, saved);
                        } else if (state.firstVisitDefault != null && GR_MODE.equals(to)) {
                            DataStore.put(symbols, classLoader, state.sharedKey, state.firstVisitDefault);
                            DataStore.put(symbols, classLoader, modeKey(symbols, state, to), state.firstVisitDefault);
                        }
                        Log.i(TAG, state.name + " " + from + "=" + current + " -> " + to + "="
                            + (restore ? saved : (state.firstVisitDefault != null && GR_MODE.equals(to) ? state.firstVisitDefault + " (gr init)" : current + " (first visit)")));
                    } catch (Throwable error) {
                        Log.e(TAG, state.name + " swap failed " + from + " -> " + to, error);
                    }
                }
            }
        });
        Log.i(TAG, "installed (isolateGrRaw=" + isolateGrRaw + ")");
    }

    /** Flash/RAW: from their defining holder (Keys.flash / Keys.cameraMode). Live photo: ModeSwitch.keys. */
    private static Object sharedKey(Symbols symbols, State state) throws Throwable {
        if ("flash".equals(state.name)) return DataStore.key(symbols, "Keys.flash", state.preference);
        if (state.grRawOnly) return DataStore.key(symbols, "Keys.cameraMode", state.preference);
        for (Field field : symbols.<Field>all("ModeSwitch.keys")) {
            Object key = field.get(null);
            if (key != null && Reflection.hasStringField(key, state.preference)) return key;
        }
        throw new IllegalStateException("DataKey not found: " + state.preference);
    }

    private static Object modeKey(Symbols symbols, State state, String mode) throws Throwable {
        synchronized (state.modeKeys) {
            Object key = state.modeKeys.get(mode);
            if (key == null) {
                key = symbols.call(state.factory, null, String.class, state.prefix + mode);
                state.modeKeys.put(mode, key);
            }
            return key;
        }
    }
}
