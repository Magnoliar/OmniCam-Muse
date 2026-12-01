#pragma once

#include <cstddef>
#include <cstdint>

namespace tiltshift {

// Exact ABI layout reverse-engineered from OCamTiltShift.cpp in X10PM libAlgoInterface.so.
struct TiltShiftParamsStruct {
    int32_t previewLong;    // +0x00
    int32_t previewShort;   // +0x04
    int32_t type;           // +0x08 (0 = circular / radial, 1 = linear strip)
    int32_t centerX;        // +0x0c
    int32_t centerY;        // +0x10
    int32_t clearDistance;  // +0x14
    int32_t shortQuarter;   // +0x18
    int32_t angle;          // +0x1c (degrees)
    int32_t blurValue;      // +0x20 (typically 0..100)
};

struct TiltShiftBokehParam {
    uint8_t *y;                      // +0x00
    uint8_t *uv;                     // +0x08 (NV21: V, U interleaved)
    int32_t width;                   // +0x10
    int32_t height;                  // +0x14
    int32_t stride;                  // +0x18
    int32_t pad;                     // +0x1c
    uint8_t *yOut;                   // +0x20
    uint8_t *uvOut;                  // +0x28
    TiltShiftParamsStruct *params;   // +0x30
};

struct TiltShiftLib {
    void *handle;                              // +0x00 (nullptr skips dlclose on uninit)
    const char *(*getVersion)();               // +0x08
    int (*tiltShiftBokeh)(TiltShiftBokehParam *);  // +0x10
};

static_assert(sizeof(TiltShiftParamsStruct) == 0x24, "TiltShiftParamsStruct ABI mismatch");
static_assert(sizeof(TiltShiftBokehParam) == 0x38, "TiltShiftBokehParam ABI mismatch");
static_assert(offsetof(TiltShiftBokehParam, params) == 0x30, "TiltShiftBokehParam::params offset mismatch");
static_assert(sizeof(TiltShiftLib) == 0x18, "TiltShiftLib ABI mismatch");
static_assert(offsetof(TiltShiftLib, tiltShiftBokeh) == 0x10, "TiltShiftLib::tiltShiftBokeh offset mismatch");

struct TiltShiftTuning {
    float bokehBoost = 1.35f;       // Highlight specular energy boost (UI 0..300% -> 0.0..3.0)
    float rimStrength = 0.35f;      // Aperture outer-ring bright-rim weight (UI 0..100% -> 0.0..1.0)
    float blurScale = 1.00f;        // Blur radius multiplier (UI 30..200% -> 0.3..2.0)
    float highlightThresh = 0.42f;  // Linear highlight excitation threshold where specular bloom engages
    float highlightPower = 1.8f;    // Specular energy curve exponent
};

// Pure C++17 entry point for both Android libjiege_native.so and host x86_64 test harnesses.
// Returns 0 on success, negative error code on invalid parameters.
int processTiltShiftBokeh(TiltShiftBokehParam *param, const TiltShiftTuning &tuning);

}  // namespace tiltshift
