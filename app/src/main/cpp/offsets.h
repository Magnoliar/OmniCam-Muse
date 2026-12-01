#pragma once
// Per-device offset tables for the native hooks (nat1). The numbers come from the generated
// offsets_x9u.h / offsets_x10pm.h (tools/x10pm/native_offsets.py); every user must still pass
// hookguard::verify on the loaded library before touching an offset. Unknown device = nullptr = off.
#include <cstddef>
#include <cstdint>

#include "device.h"
#include "hook_guard.h"
#include "offsets_x10pm.h"
#include "offsets_x9u.h"

namespace offsets {

struct Algo {
    const char *buildId;
    uint32_t getSettingInt;          // int getSettingInt(settings, const libc++ string &key, int fallback)
    const hookguard::Check *checks;
    size_t checkCount;
};

struct BasicTone {
    const char *library;             // file name the camera loads
    const char *altLibrary;          // X9U: the stock name when the X10 router is not installed (router lacks the symbols)
    const char *buildId;
    const char *loadLutSymbol;
    bool loadLutTakesSettingDir;     // X10: loadLut(CamMode, const char *settingDir, bool)
    size_t lmtPath, lmtPathSize;     // LMT directory buffer
    size_t cacheKey;                 // CamMode of the loaded tables (-1 forces a reload)
    size_t loadedFlag;
    size_t lmtTable, odtTable, scCwcmTable, mergeDest;
    const hookguard::Check *checks;
    size_t checkCount;
};

struct Hdrt {
    const char *buildId;
    uint32_t epsFunction, epsMov, epsMovk;
    const hookguard::Check *checks;
    size_t checkCount;
};

struct CombineLut {
    const char *path;
    const char *buildId;
    const hookguard::Check *checks;
    size_t checkCount;
};

struct TiltShift {
    const char *buildId;
    uint32_t loadLib;
    uint32_t globalLib;
    uint32_t process;
    const hookguard::Check *checks;
    size_t checkCount;
};

inline const Algo *algo() {
    static const Algo x9u{x9u::kAlgoBuildId, x9u::kGetSettingInt, x9u::kAlgoChecks, std::size(x9u::kAlgoChecks)};
    static const Algo x10{x10pm::kAlgoBuildId, x10pm::kGetSettingInt, x10pm::kAlgoChecks, std::size(x10pm::kAlgoChecks)};
    return device::isX9u() ? &x9u : device::isX10pm() ? &x10 : nullptr;
}

inline const BasicTone *basicTone() {
    static const BasicTone x9u{"libBasicTonePhotoX9.so", "libBasicTonePhoto.so", x9u::kBasicToneBuildId, "_ZN13BasicTone_OGL7loadLutE7CamMode",
                               false, 0x8, 256, 0xeb0, 0xea8, 0xd48, 0xd50, 0xd58, 0xed8,
                               x9u::kBasicToneChecks, std::size(x9u::kBasicToneChecks)};
    static const BasicTone x10{"libBasicTonePhoto.so", nullptr, x10pm::kBasicToneBuildId, "_ZN13BasicTone_OGL7loadLutE7CamModePKcb",
                               true, 0x8, 512, 0x10b8, 0x10b0, 0xf50, 0xf58, 0xf60, 0x10e8,
                               x10pm::kBasicToneChecks, std::size(x10pm::kBasicToneChecks)};
    return device::isX9u() ? &x9u : device::isX10pm() ? &x10 : nullptr;
}

// X9U keeps its pattern search without a build-id (no X9U HDRT dump here); X10PM is pinned.
inline const Hdrt *hdrt() {
    static const Hdrt x10{x10pm::kHdrtBuildId, x10pm::kEpsFunction, x10pm::kEpsMov, x10pm::kEpsMovk,
                          x10pm::kHdrtChecks, std::size(x10pm::kHdrtChecks)};
    return device::isX10pm() ? &x10 : nullptr;
}

inline const CombineLut *combineLut() {
    static const CombineLut x10{"/product/lib64/libCombineLut.so", x10pm::kCombineLutBuildId, x10pm::kCombineLutChecks,
                                std::size(x10pm::kCombineLutChecks)};
    return device::isX10pm() ? &x10 : nullptr;
}

inline const TiltShift *tiltShift() {
    static const TiltShift x10{x10pm::kAlgoBuildId, x10pm::kTiltSiftLoadLib, x10pm::kGTiltShiftLib,
                               x10pm::kTiltShiftProcess, x10pm::kTiltShiftChecks, std::size(x10pm::kTiltShiftChecks)};
    return device::isX10pm() ? &x10 : nullptr;
}

}  // namespace offsets
