// Normal-mode 25MP unlock, native half (switch and marker: Unlock25mp.java).
//
// The unlock is six ODM config files (per device: X9U lighthouse*, X10PM mars*) with relaxed gates (lux / ISO thresholds, thermal tables and the
// decision tree). service.sh stages the relaxed copies under files/jiege/unlock25mp; while the marker
// file "enabled" is there, reads of the stock paths are served from the staged copies.
//
// Only this process is redirected, so nothing on /odm changes and switching off restores stock behaviour.
// The files are read when the camera algorithms initialise, so a change applies after the camera
// process restarts.
//
// Runs inside the path hooks: no libc stat/access/open here (the hooks would call back in), only
// raw syscalls.
#include <cstddef>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <sys/syscall.h>
#include <unistd.h>

#include "device.h"
#include "native_hooks.h"

namespace {

constexpr char kOdmConfig[] = "/odm/etc/camera/config/";
constexpr char kRoot[] = "/data/user/0/com.oplus.camera/files/jiege/unlock25mp/";
constexpr char kMarker[] = "/data/user/0/com.oplus.camera/files/jiege/unlock25mp/enabled";
// Per device: the sensor configs of the 25MP-capable rear cameras, then the decision tree and APS config.
constexpr const char *kNamesX9u[] = {
    "lighthousemain",
    "lighthousewide",
    "lighthousetele",
    "lighthouseultratele",
    "oplus_camera_preview_decision_config.json",
    "oplus_camera_aps_config",
    nullptr,
};
// X10PM (/odm/etc/camera/config): main, ultra wide, tele, tele + extender (marsfront is the front camera).
constexpr const char *kNamesX10pm[] = {
    "marsmain",
    "marsuwide",
    "marstele",
    "marstele2",
    "oplus_camera_preview_decision_config.json",
    "oplus_camera_aps_config",
    nullptr,
};

bool readable(const char *path) {
    return syscall(SYS_faccessat, AT_FDCWD, path, R_OK, 0) == 0;
}

}  // namespace

const char *unlock25mpRemapPath(const char *path, char *buf, size_t n) {
    constexpr size_t prefix = sizeof(kOdmConfig) - 1;
    if (std::strncmp(path, kOdmConfig, prefix) != 0) return nullptr;
    const char *name = path + prefix;
    bool known = false;
    // Device properties are read from the mapped property area: no file access inside the path hooks.
    for (const char *const *candidate = device::isX10pm() ? kNamesX10pm : kNamesX9u; *candidate; ++candidate) {
        if (std::strcmp(name, *candidate) == 0) {
            known = true;
            break;
        }
    }
    if (!known || !readable(kMarker)) return nullptr;
    std::snprintf(buf, n, "%s%s", kRoot, name);
    return readable(buf) ? buf : nullptr;
}
