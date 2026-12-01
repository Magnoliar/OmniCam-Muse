// GR port, native half.
//
// The GR mode reuses the professional (master) capture pipeline. GR frames are recognised by the
// gr_effect_size APS setting (63) and get:
//   * BasicTone: the GR LMT/SC/CWCM tree (staged by service.sh) instead of the host ODM tree;
//   * no artistic vignette from the V1 vignette parameters;
//   * the Meishe V1 filter node (clarity, vignette, grain), run with the GR capture mode.
// Master frames (capture mode 33) get the live master-colour LMT instead (master_color.cpp), unless
// files/jiege/mastercolor/off exists.
// Offsets come from offsets.h (X9U: PMA110 Camera 7.006.77, libAlgoInterface.so / libBasicTonePhotoX9.so;
// X10PM: PMX110 17.0.1.204, libAlgoInterface.so / libBasicTonePhoto.so) and are used only after hook_guard
// verified the loaded library's build-id and instruction words. On X10PM loadLut takes the setting directory
// as a new argument (loadLut(CamMode, const char *, bool)) and the CPU route
// (process_CPU -> processCore_CPU -> loadContext_CPU -> loadLut) is hooked as well.
#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <string>
#include <unordered_map>

#include "device.h"
#include "native_hooks.h"
#include "offsets.h"

namespace {

constexpr char kTag[] = "RicohGrPort";
constexpr char kGrLmtPath[] = "/data/user/0/com.oplus.camera/files/ricoh_gr/lmt";
constexpr char kHostLmtPath[] = "/odm/etc/camera/basictone/lmt";
constexpr uint32_t kGrCaptureMode = 37;
constexpr uint32_t kMasterCaptureMode = 33;

// APS setting keys use libc++'s 24-byte short-string layout on this firmware.
struct alignas(8) SettingKey {
    uint8_t length;
    char text[23];
};
const SettingKey kGrSizeKey = {28, "gr_effect_size"};

int (*getSettingInt)(void *settings, const void *key, int fallback);
void (*originalGetLmtParams)(void *, void *, int);
void (*originalGetVigParams)(void *, void *, void *);
int (*originalFilterProcessV2)(void *, int);
int (*filterProcessV1)(void *, int);
int (*filterRegisterV1)(void *, int);
int (*filterUnregisterV1)(void *, int);
uintptr_t (*originalProcessCore)(void *, void *, void *, void *, void *);
uintptr_t (*originalProcessCoreCpu)(void *, void *, void *, void *, void *);
uintptr_t (*originalLoadLut)(void *, int);                        // X9U
uintptr_t (*originalLoadLutDir)(void *, int, const char *, bool);  // X10PM
const offsets::BasicTone *bt;  // verified table of the hooked BasicTone library

// getLmtParamsV1 runs per frame before BasicTone; remember which LUT tree belongs to each parameter
// block so processCore/loadLut (which no longer see the frame) can pick it.
enum Profile { kUnknown = -1, kHost = 0, kGr = 1, kMaster = 2 };
struct FrameProfile {
    Profile profile = kHost;
    bool master = false;  // a master capture, whatever LUT tree it uses
    MasterColorCapture capture;
};
std::mutex profileMutex;
std::unordered_map<void *, FrameProfile> frameProfiles;
thread_local int activeProfile = kUnknown;
thread_local bool activeMaster = false;
thread_local std::string activeMasterDir;

bool isGrFrame(void *frame) {
    if (!getSettingInt) return false;  // offset not verified on this library: GR detection off
    void *settings = *reinterpret_cast<void **>(static_cast<char *>(frame) + 0x8110);
    return getSettingInt(settings, &kGrSizeKey, 0) == 63;
}

void getLmtParams(void *parameters, void *frame, int stage) {
    bool gr = isGrFrame(frame);
    originalGetLmtParams(parameters, frame, stage);
    FrameProfile profile;
    profile.profile = gr ? kGr : kHost;
    uint32_t mode = *reinterpret_cast<uint32_t *>(static_cast<char *>(frame) + 0x18);
    profile.master = !gr && mode == kMasterCaptureMode;
    std::string look;
    float exposureEv = 0, toneWeight = 1, colourWeight = 1;
    std::array<float, 4> param{NAN, NAN, NAN, NAN};
    std::array<float, 3> density{1, 1, 1};
    if (!gr && mode == kMasterCaptureMode && masterColorLook(look, exposureEv, toneWeight, colourWeight, density, param)) {
        // ProcessParam +0x3c is the frame CCT filled by getLmtParamsV1.
        int cct = *reinterpret_cast<int32_t *>(static_cast<char *>(parameters) + 0x3c);
        if (masterColorCaptureInfo(frame, cct, profile.capture)) {
            profile.capture.look = look;
            profile.capture.exposureEv = exposureEv;
            profile.capture.toneWeight = toneWeight;
            profile.capture.colourWeight = colourWeight;
            profile.capture.density = density;
            profile.capture.param = param;
            profile.profile = kMaster;
        }
    }
    std::lock_guard<std::mutex> lock(profileMutex);
    frameProfiles[parameters] = profile;
}

void getVigParams(void *parameters, void *frame, void *planes) {
    originalGetVigParams(parameters, frame, planes);
    if (isGrFrame(frame)) static_cast<uint8_t *>(parameters)[0x1a] = 0;
}

int withGrCaptureMode(int (*operation)(void *, int), void *frame, int stage) {
    auto *mode = reinterpret_cast<uint32_t *>(static_cast<char *>(frame) + 0x18);
    uint32_t previous = *mode;
    *mode = kGrCaptureMode;
    int result = operation(frame, stage);
    *mode = previous;
    return result;
}

int filterProcessV2(void *frame, int stage) {
    if (!isGrFrame(frame)) return originalFilterProcessV2(frame, stage);
    if (device::isX10pm()) {
        // X10PM 10-bit P010 hardware-buffer captures require V2 (MsRenderHardwareBuffer);
        // legacy V1 ignores capture_buffer_msb and outputs all-zero (pure green) YUV.
        static std::atomic<bool> logged{false};
        if (!logged.exchange(true, std::memory_order_relaxed)) {
            __android_log_print(ANDROID_LOG_INFO, kTag,
                                "X10PM GR capture stays on native V2 MsRenderHardwareBuffer pipeline");
        }
        return originalFilterProcessV2(frame, stage);
    }
    // X9U only: Registration happens before gr_effect_size is attached, so the V1 node's whole lifecycle
    // is scoped to this call, where the frame is known to be GR. The per-image object is
    // consumed after capture; session and request modes are untouched.
    int registration = withGrCaptureMode(filterRegisterV1, frame, stage);
    if (registration != 0) return registration;
    int result = withGrCaptureMode(filterProcessV1, frame, stage);
    withGrCaptureMode(filterUnregisterV1, frame, stage);
    return result;
}

uintptr_t runProcessCore(uintptr_t (*original)(void *, void *, void *, void *, void *), void *object, void *input,
                         void *output, void *parameters, void *metadata) {
    int previous = activeProfile;
    bool previousMaster = activeMaster;
    std::string previousDir = activeMasterDir;
    activeProfile = kUnknown;
    activeMaster = false;
    FrameProfile profile;
    bool known = false;
    {
        std::lock_guard<std::mutex> lock(profileMutex);
        auto found = frameProfiles.find(parameters);
        if (found != frameProfiles.end()) {
            profile = found->second;
            known = true;
            frameProfiles.erase(found);
        }
    }
    if (known) {
        activeProfile = profile.profile;
        activeMaster = profile.master;
        if (profile.profile == kMaster) {
            // BasicTone_OGL::processCore logs Image +0 / +4 as the width and height.
            int width = *static_cast<int32_t *>(input), height = static_cast<int32_t *>(input)[1];
            activeMasterDir = masterColorCaptureDir(profile.capture, width, height);
            if (activeMasterDir.empty()) activeProfile = kHost;
        }
    }
    uintptr_t result = original(object, input, output, parameters, metadata);
    activeProfile = previous;
    activeMaster = previousMaster;
    activeMasterDir = previousDir;
    return result;
}

uintptr_t processCore(void *object, void *input, void *output, void *parameters, void *metadata) {
    return runProcessCore(originalProcessCore, object, input, output, parameters, metadata);
}

uintptr_t processCoreCpu(void *object, void *input, void *output, void *parameters, void *metadata) {
    return runProcessCore(originalProcessCoreCpu, object, input, output, parameters, metadata);
}

void selectLmtTree(void *object) {
    // Intermediate ODT passes carry no profile; they keep the object's current LUTs.
    if (activeProfile != kUnknown && bt) {
        char *lmtPath = static_cast<char *>(object) + bt->lmtPath;  // 256-byte (X9U) / 512-byte (X10PM) buffer
        const char *desired = activeProfile == kGr ? kGrLmtPath
                            : activeProfile == kMaster ? activeMasterDir.c_str() : kHostLmtPath;
        if (std::strlen(desired) < bt->lmtPathSize - 16 && std::strcmp(lmtPath, desired) != 0) {
            std::strcpy(lmtPath, desired);
            // The path is not part of the vendor cache key, so a profile switch forces a reload.
            *reinterpret_cast<int *>(static_cast<char *>(object) + bt->cacheKey) = -1;
            __android_log_print(ANDROID_LOG_INFO, kTag, "BasicTone profile=%s path=%s",
                                activeProfile == kGr ? "GR" : activeProfile == kMaster ? "master-colour" : "host", desired);
        }
    }
}

uintptr_t loadLut(void *object, int mode) {
    selectLmtTree(object);
    return originalLoadLut(object, mode);
}

// X10PM: settingDir is the setting/ini directory (ProcessParam +0x60, kept at obj +0xa08), not the LMT one.
uintptr_t loadLutDir(void *object, int mode, const char *settingDir, bool flag) {
    selectLmtTree(object);
    return originalLoadLutDir(object, mode, settingDir, flag);
}

void hookAlgoInterface(HookFunction hook, void *handle) {
    if (!gAlgoInterfaceHandle) gAlgoInterfaceHandle = handle;
    if (originalGetLmtParams) return;
    const char *lmtSymbol = "_ZN7android14getLmtParamsV1ER12ProcessParamPNS_15AlgoProcessDataEi";
    Dl_info info{};
    void *lmtAddress = dlsym(handle, lmtSymbol);
    if (!lmtAddress || !dladdr(lmtAddress, &info)) return;
    // Same setting accessor that getLmtParamsV1 calls (X9U 0x2035b78 -> 0x150cdd0, X10PM 0xfeb5dc -> 0x50aa88);
    // only used when the library's build-id and the accessor's instruction words are verified.
    const offsets::Algo *table = offsets::algo();
    uintptr_t bias = hookguard::biasOf(lmtAddress);
    if (table && hookguard::verify("GR getSettingInt (libAlgoInterface)", bias, table->buildId, table->checks, table->checkCount)) {
        getSettingInt = reinterpret_cast<decltype(getSettingInt)>(bias + table->getSettingInt);
    } else {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "getSettingInt not verified: GR frames are not recognised");
    }
    hookExport(hook, handle, lmtSymbol, reinterpret_cast<void *>(getLmtParams),
               reinterpret_cast<void **>(&originalGetLmtParams), kTag);
    filterProcessV1 = reinterpret_cast<decltype(filterProcessV1)>(
        dlsym(handle, "_ZN7android15doFilterProcessEPNS_15AlgoProcessDataEi"));
    filterRegisterV1 = reinterpret_cast<decltype(filterRegisterV1)>(
        dlsym(handle, "_ZN7android16doFilterRegisterEPNS_15AlgoProcessDataEi"));
    filterUnregisterV1 = reinterpret_cast<decltype(filterUnregisterV1)>(
        dlsym(handle, "_ZN7android18doFilterUnregisterEPNS_15AlgoProcessDataEi"));
    hookExport(hook, handle, "_ZN7android17doFilterProcessV2EPNS_15AlgoProcessDataEi",
               reinterpret_cast<void *>(filterProcessV2),
               reinterpret_cast<void **>(&originalFilterProcessV2), kTag);
    hookExport(hook, handle,
               "_ZN7android14getVigParamsV1ER12ProcessParamPNS_15AlgoProcessDataERK15ApsBufferPlanes",
               reinterpret_cast<void *>(getVigParams),
               reinterpret_cast<void **>(&originalGetVigParams), kTag);
}

void hookBasicTone(HookFunction hook, void *handle, const offsets::BasicTone *table) {
    if (originalProcessCore) return;
    // The X10 router (X9U libBasicTonePhoto.so) exports getAlgoAPI only; the backend keeps these BasicTone_OGL entries.
    const char *coreSymbol = "_ZN13BasicTone_OGL11processCoreEP5ImageS1_PvS2_";
    if (!dlsym(handle, coreSymbol) || !dlsym(handle, table->loadLutSymbol)) return;
    if (!hookguard::verifyHandle("GR/master LUT tree (BasicTone)", handle, coreSymbol, table->buildId, table->checks,
                                 table->checkCount)) {
        return;  // field offsets unverified: GR and master-colour LUT trees stay off, the stock LMT is used
    }
    bt = table;
    hookExport(hook, handle, coreSymbol, reinterpret_cast<void *>(processCore),
               reinterpret_cast<void **>(&originalProcessCore), kTag);
    if (table->loadLutTakesSettingDir) {
        hookExport(hook, handle, "_ZN13BasicTone_OGL15processCore_CPUEP5ImageS1_PvS2_",
                   reinterpret_cast<void *>(processCoreCpu), reinterpret_cast<void **>(&originalProcessCoreCpu), kTag);
        hookExport(hook, handle, table->loadLutSymbol, reinterpret_cast<void *>(loadLutDir),
                   reinterpret_cast<void **>(&originalLoadLutDir), kTag);
    } else {
        hookExport(hook, handle, table->loadLutSymbol, reinterpret_cast<void *>(loadLut),
                   reinterpret_cast<void **>(&originalLoadLut), kTag);
    }
}

}  // namespace

bool basicToneMasterFrame() {
    return activeMaster;
}

void onLibraryLoadedForGr(HookFunction hook, const char *name, void *handle) {
    if (std::strstr(name, "libAlgoInterface.so")) {
        hookAlgoInterface(hook, handle);
    } else if (const offsets::BasicTone *table = offsets::basicTone(); table && (std::strstr(name, table->library) || (table->altLibrary && std::strstr(name, table->altLibrary)))) {
        hookBasicTone(hook, handle, table);
    }
}
