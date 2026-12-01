package local.jiege.hook.common;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import local.jiege.settings.DeviceProfile;
import local.jiege.settings.X10Switches;

/**
 * Find X10 Pro Max feature switches inside the hooked apps (settings/X10Switches). On the Find X9 Ultra every gate
 * is open (every feature as before).
 */
public final class X10Gates {
    /** Read by libjiege_native (native_entry.cpp, x10pm_gates.h): one enabled switch key per line. */
    public static final String NATIVE_FILE = "files/jiege/x10pm_gates";

    private X10Gates() {}

    public static boolean on(String key) {
        return !DeviceProfile.isX10pm() || Settings.get(key);
    }

    public static List<String> enabled() {
        List<String> keys = new ArrayList<>();
        for (X10Switches.Switch s : X10Switches.ALL) {
            if (Settings.get(s.key)) keys.add(s.key);
        }
        return keys;
    }

    /** Writes the gate file the native hooks read when the library loads (camera process, its own data dir). */
    public static void writeNativeGates(String dataDir, List<String> keys) {
        File file = new File(dataDir, NATIVE_FILE);
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            StringBuilder text = new StringBuilder();
            for (String key : keys) text.append(key).append('\n');
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(file)) throw new java.io.IOException("rename " + tmp);
        } catch (Exception error) {
            Log.e("X10Gates", "native gate file", error);
        }
    }
}
