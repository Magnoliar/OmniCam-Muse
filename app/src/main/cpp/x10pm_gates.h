#pragma once
// Find X10 Pro Max feature switches for the native hooks (settings/X10Switches.java). The camera hook writes the
// enabled switch keys to files/jiege/x10pm_gates before it loads this library (X10Gates.java); load() reads them
// once in native_init, before any hook is installed, so the path hooks never read a file for a gate. On the Find
// X9 Ultra every gate is open (every feature as before).
#include <fcntl.h>
#include <unistd.h>
#include <cstring>

#include "device.h"

namespace x10gates {

enum Gate { Pop, Tilt, Gr, Unlock25mp, Filters, MasterFilter, MasterColor, MasterLut, Natural, SoftLight, Diag, Count };

inline constexpr const char *kKeys[Count] = {"x10_pop", "x10_tilt", "x10_gr", "x10_unlock25mp", "x10_filters",
                                             "x10_master_filter", "x10_master_color", "x10_master_lut", "x10_natural",
                                             "x10_soft_light", "x10_diag"};
inline constexpr char kFile[] = "/data/user/0/com.oplus.camera/files/jiege/x10pm_gates";
inline bool gGates[Count] = {};

inline void load() {
    if (!device::isX10pm()) return;
    char text[2048] = {};
    int fd = open(kFile, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return;  // no file: every gate closed
    ssize_t n = read(fd, text, sizeof(text) - 1);
    close(fd);
    if (n <= 0) return;
    for (char *line = text; line && *line;) {
        char *end = std::strchr(line, '\n');
        if (end) *end = 0;
        for (int i = 0; i < Count; ++i) {
            if (std::strcmp(line, kKeys[i]) == 0) gGates[i] = true;
        }
        line = end ? end + 1 : nullptr;
    }
}

inline bool on(Gate gate) {
    return !device::isX10pm() || gGates[gate];
}

}  // namespace x10gates
