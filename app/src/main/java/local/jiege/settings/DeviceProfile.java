package local.jiege.settings;

import android.os.Build;
import java.util.Locale;

/** Device detection for X9U (PMA1* / lighthouse) vs Find X10 Pro Max (PMX1* / CPH2913). */
public final class DeviceProfile {
    public enum Kind { X9U, X10PM, UNSUPPORTED }

    private static volatile Kind cached;

    private DeviceProfile() {}

    public static Kind detect() {
        Kind current = cached;
        if (current != null) return current;
        Kind found = Kind.UNSUPPORTED;
        String[] fields = {Build.MODEL, Build.DEVICE, Build.PRODUCT};
        for (String value : fields) {
            if (value == null) continue;
            String upper = value.toUpperCase(Locale.ROOT);
            if (upper.startsWith("PMX1") || "CPH2913".equals(upper)) {
                found = Kind.X10PM;
                break;
            }
            if (upper.startsWith("PMA1") || upper.contains("LIGHTHOUSE")) {
                found = Kind.X9U;
                break;
            }
        }
        cached = found;
        return found;
    }

    public static boolean isX10pm() {
        return detect() == Kind.X10PM;
    }

    public static boolean isX9u() {
        return detect() == Kind.X9U;
    }

    public static boolean isSupported() {
        return detect() != Kind.UNSUPPORTED;
    }
}
