#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstring>
#include <dlfcn.h>

#include "../hook_guard.h"
#include "../native_hooks.h"
#include "../offsets.h"
#include "tiltshift_params.h"

namespace {

constexpr char kTag[] = "MuseTiltShift";

std::atomic<float> gBokehBoost{1.35f};
std::atomic<float> gRimStrength{0.35f};
std::atomic<float> gBlurScale{1.00f};
std::atomic<bool> gHookInstalled{false};
std::atomic<bool> gLibInjected{false};

uintptr_t gAlgoBias = 0;
const offsets::TiltShift *gOffsets = nullptr;
int (*origTiltSiftLoadLib)() = nullptr;
tiltshift::TiltShiftLib gFallbackLib{};

const char *ourGetVersion() {
    return "OmniCam-OpticalBokeh-v1.0";
}

int ourTiltShiftBokeh(tiltshift::TiltShiftBokehParam *param) {
    if (!param || !param->y || !param->uv || !param->yOut || !param->uvOut) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "invalid TiltShiftBokehParam (%p)", param);
        return -1;
    }

    tiltshift::TiltShiftTuning tuning;
    tuning.bokehBoost = gBokehBoost.load(std::memory_order_relaxed);
    tuning.rimStrength = gRimStrength.load(std::memory_order_relaxed);
    tuning.blurScale = gBlurScale.load(std::memory_order_relaxed);

    auto t0 = std::chrono::steady_clock::now();
    int ret = tiltshift::processTiltShiftBokeh(param, tuning);
    auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                  std::chrono::steady_clock::now() - t0)
                  .count();

    const auto *p = param->params;
    __android_log_print(
        ANDROID_LOG_INFO, kTag,
        "bokeh ret=%d %dx%d stride=%d ms=%lld boost=%.2f rim=%.2f scale=%.2f "
        "params[long=%d short=%d type=%d center=(%d,%d) clear=%d trans=%d angle=%d blur=%d]",
        ret, param->width, param->height, param->stride, static_cast<long long>(ms),
        tuning.bokehBoost, tuning.rimStrength, tuning.blurScale,
        p ? p->previewLong : -1, p ? p->previewShort : -1, p ? p->type : -1,
        p ? p->centerX : -1, p ? p->centerY : -1, p ? p->clearDistance : -1,
        p ? p->shortQuarter : -1, p ? p->angle : -1, p ? p->blurValue : -1);
    return ret;
}

int hookedTiltSiftLoadLib() {
    if (origTiltSiftLoadLib) {
        int orig = origTiltSiftLoadLib();
        if (orig == 0) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "stock libCaptureBokeh loaded, keeping stock");
            return 0;
        }
    }
    if (!gOffsets || gAlgoBias == 0) return -1;

    auto **globalSlot = reinterpret_cast<tiltshift::TiltShiftLib **>(gAlgoBias + gOffsets->globalLib);
    tiltshift::TiltShiftLib *lib = *globalSlot;
    if (!lib) {
        lib = &gFallbackLib;
        *globalSlot = lib;
    }
    lib->handle = nullptr;  // OCamTiltShift::tiltShiftUnregister skips dlclose when handle == nullptr
    lib->getVersion = &ourGetVersion;
    lib->tiltShiftBokeh = &ourTiltShiftBokeh;
    gLibInjected.store(true, std::memory_order_relaxed);
    __android_log_print(ANDROID_LOG_INFO, kTag, "injected optical bokeh engine (%s) at slot %p",
                        ourGetVersion(), static_cast<void *>(lib));
    return 0;
}

}  // namespace

void onLibraryLoadedForTiltShift(HookFunction hook, const char *name, void *handle) {
    if (!name || !handle || gHookInstalled.load(std::memory_order_relaxed)) return;
    if (!std::strstr(name, "libAlgoInterface.so")) return;

    const offsets::TiltShift *ts = offsets::tiltShift();
    if (!ts) return;

    uintptr_t bias = 0;
    if (!hookguard::verifyHandle("tiltshift/libAlgoInterface.so", handle, "_ZN7android15tiltSiftLoadLibEv",
                                 ts->buildId, ts->checks, ts->checkCount, &bias)) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "hookguard mismatch on libAlgoInterface.so, tiltshift engine off");
        return;
    }

    void *target = reinterpret_cast<void *>(bias + ts->loadLib);
    gOffsets = ts;
    gAlgoBias = bias;
    if (!hook || hook(target, reinterpret_cast<void *>(&hookedTiltSiftLoadLib),
                      reinterpret_cast<void **>(&origTiltSiftLoadLib)) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "failed to hook tiltSiftLoadLib at %p", target);
        return;
    }

    gHookInstalled.store(true, std::memory_order_relaxed);
    __android_log_print(ANDROID_LOG_INFO, kTag, "hooked tiltSiftLoadLib at %p (bias=0x%zx)",
                        target, static_cast<size_t>(bias));
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_tilt_TiltShiftNative_nativeSetTuning(JNIEnv *, jclass, jfloat bokehBoost,
                                                           jfloat rimStrength, jfloat blurScale) {
    gBokehBoost.store(std::clamp(bokehBoost, 0.0f, 3.0f), std::memory_order_relaxed);
    gRimStrength.store(std::clamp(rimStrength, 0.0f, 1.0f), std::memory_order_relaxed);
    gBlurScale.store(std::clamp(blurScale, 0.3f, 2.0f), std::memory_order_relaxed);
    __android_log_print(ANDROID_LOG_INFO, kTag, "tuning updated boost=%.2f rim=%.2f scale=%.2f",
                        gBokehBoost.load(), gRimStrength.load(), gBlurScale.load());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_local_jiege_hook_tilt_TiltShiftNative_nativeIsActive(JNIEnv *, jclass) {
    return gHookInstalled.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}
