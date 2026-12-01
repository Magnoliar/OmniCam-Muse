// LSPosed native module entry; hooks only camera processes (listed in assets/native_init).
#include <android/log.h>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <fcntl.h>
#include <unistd.h>

#include "native_hooks.h"
#include "capture_dump.h"
#include "device.h"
#include "x10pm_gates.h"

namespace {

struct NativeApiEntries {
    uint32_t version;
    HookFunction hook;
    int (*unhook)(void *);
};

using LibraryLoadedCallback = void (*)(const char *name, void *handle);

HookFunction installHook;

// Vendor libraries are matched by file name, so the device's own paths need no table here: X9U loads
// libBasicTonePhotoX9.so and libCombineLut.so from /odm or /vendor, X10PM libBasicTonePhoto.so from /odm/lib64 and
// libCombineLut.so from /product/lib64 (the preview LUT merge, hooked by master_lut_slots.cpp). Every offset-based
// hook re-checks the loaded library itself (hook_guard.cpp).
void onLibraryLoaded(const char *name, void *handle) {
    if (!name) return;  // dlopen(NULL) hands back the main program
    // Find X10 Pro Max: each part only with its switch (x10pm_gates.h); X9U: every gate open.
    if (x10gates::on(x10gates::Diag)) onLibraryLoadedForCaptureDump(installHook, name, handle);
    if (x10gates::on(x10gates::Natural)) onLibraryLoadedForNatural(name);
    // The GR hooks also carry the master colour capture LMT (master frames).
    if (x10gates::on(x10gates::Gr) || x10gates::on(x10gates::MasterColor)) onLibraryLoadedForGr(installHook, name, handle);
    if (x10gates::on(x10gates::SoftLight)) onLibraryLoadedForSoftLight(installHook, name, handle);
    if (x10gates::on(x10gates::MasterLut)) onLibraryLoadedForLutSlots(installHook, name, handle);
    if (x10gates::on(x10gates::Tilt)) onLibraryLoadedForTiltShift(installHook, name, handle);
}

// The library is also loaded in system_server and the gallery (release license check). Patching libc
// there races threads already inside it, so the hooks are installed only in camera processes.
bool inCameraProcess() {
    char name[128] = {};
    int fd = open("/proc/self/cmdline", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t n = read(fd, name, sizeof(name) - 1);
    close(fd);
    if (n <= 0) return false;
    static constexpr char kCamera[] = "com.oplus.camera";
    size_t len = sizeof(kCamera) - 1;
    return std::strncmp(name, kCamera, len) == 0 && (name[len] == '\0' || name[len] == ':');
}

}  // namespace

void hookExport(HookFunction hook, void *handle, const char *symbol, void *replacement,
                void **backup, const char *tag) {
    void *address = dlsym(handle, symbol);
    if (!address || !hook || hook(address, replacement, backup) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, tag, "native hook failed: %s", symbol);
    }
}

extern "C" __attribute__((visibility("default"), used))
LibraryLoadedCallback native_init(const NativeApiEntries *entries) {
    if (!inCameraProcess()) return nullptr;
    // Offsets exist for X9U and X10PM only; anything else gets no native hooks at all.
    if (device::detect() == device::Kind::Unknown) {
        __android_log_print(ANDROID_LOG_ERROR, "MuseHookGuard", "unknown device, native hooks off");
        return nullptr;
    }
    __android_log_print(ANDROID_LOG_INFO, "MuseHookGuard", "native hooks for %s", device::isX10pm() ? "X10PM" : "X9U");
    installHook = entries->hook;
    x10gates::load();
    if (device::isX10pm()) {
        __android_log_print(ANDROID_LOG_INFO, "MuseHookGuard", "X10PM gates pop=%d tilt=%d gr=%d 25mp=%d filters=%d masterFilter=%d "
                            "masterColor=%d masterLut=%d natural=%d softLight=%d diag=%d",
                            x10gates::gGates[x10gates::Pop], x10gates::gGates[x10gates::Tilt], x10gates::gGates[x10gates::Gr],
                            x10gates::gGates[x10gates::Unlock25mp], x10gates::gGates[x10gates::Filters],
                            x10gates::gGates[x10gates::MasterFilter], x10gates::gGates[x10gates::MasterColor],
                            x10gates::gGates[x10gates::MasterLut], x10gates::gGates[x10gates::Natural],
                            x10gates::gGates[x10gates::SoftLight], x10gates::gGates[x10gates::Diag]);
    }
    // The libc path hooks serve the staged / remapped files of these switches only.
    if (x10gates::on(x10gates::Pop) || x10gates::on(x10gates::Gr) || x10gates::on(x10gates::Unlock25mp)
        || x10gates::on(x10gates::Filters) || x10gates::on(x10gates::MasterFilter) || x10gates::on(x10gates::MasterColor)
        || x10gates::on(x10gates::Natural)) {
        installPopPathRemap(installHook);
    }
    return onLibraryLoaded;
}
