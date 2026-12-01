#pragma once
// nat2 runtime verification (soft light, capture dumps, path remaps).
//
// Every nat2 hook that depends on a library's layout checks the loaded code first:
//   - an exported function's bytes and size (FNV-1a 64 fingerprint) when the hook replaces its whole behaviour,
//   - an instruction pattern (the struct field loads the hook relies on) when it only reads the arguments.
// On the X10 Pro Max (and any unknown device) a mismatch keeps the hook off. On the X9 Ultra a mismatch is only
// logged, so its behaviour stays exactly as before the port.
//
// The pure part (fingerprint, pattern matching and the checks themselves) builds on the host too:
// tools/nat2/verify_hooks.cpp runs the same checks against the stock libraries' files.
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace nat2 {

struct Span {
    const uint8_t *data = nullptr;
    size_t size = 0;
    size_t insns() const { return size / 4; }
    uint32_t insn(size_t i) const {
        uint32_t v;
        std::memcpy(&v, data + 4 * i, 4);
        return v;
    }
};

inline uint64_t fnv1a64(const uint8_t *data, size_t size) {
    uint64_t h = 0xcbf29ce484222325ull;
    for (size_t i = 0; i < size; i++) {
        h ^= data[i];
        h *= 0x100000001b3ull;
    }
    return h;
}

// One AArch64 instruction with don't-care bits (registers the compiler may renumber).
struct Insn {
    uint32_t value, mask;
};

// Index of the first instruction of `pattern` matched in order (gaps allowed), or -1.
inline long findOrdered(const Span &fn, const Insn *pattern, size_t count) {
    long first = -1;
    size_t k = 0;
    for (size_t i = 0; i < fn.insns() && k < count; i++) {
        if ((fn.insn(i) & pattern[k].mask) == pattern[k].value) {
            if (k == 0) first = long(i);
            k++;
        }
    }
    return k == count ? first : -1;
}

inline bool containsAll(const Span &fn, const Insn *pattern, size_t count) {
    for (size_t k = 0; k < count; k++) {
        bool found = false;
        for (size_t i = 0; i < fn.insns() && !found; i++) found = (fn.insn(i) & pattern[k].mask) == pattern[k].value;
        if (!found) return false;
    }
    return true;
}

// Encoders for the loads the checks look for (unsigned immediate offset forms).
constexpr uint32_t reg(int r) { return uint32_t(r) & 31; }
// ldr Xt, [Xn, #imm] (any Xt; Xn fixed when n >= 0)
constexpr Insn ldrX(int n, uint32_t imm) {
    return n < 0 ? Insn{0xf9400000u | ((imm / 8) << 10), 0xfffffc00u}
                 : Insn{0xf9400000u | ((imm / 8) << 10) | (reg(n) << 5), 0xffffffe0u};
}
// ldr Wt, [Xn, #imm]
constexpr Insn ldrW(int n, uint32_t imm) { return Insn{0xb9400000u | ((imm / 4) << 10) | (reg(n) << 5), 0xffffffe0u}; }
// ldrb Wt, [Xn, #imm]
constexpr Insn ldrb(int n, uint32_t imm) { return Insn{0x39400000u | (imm << 10) | (reg(n) << 5), 0xffffffe0u}; }
// ldp Wt, Wt2, [Xn, #imm] (signed offset)
constexpr Insn ldpW(int n, int imm) { return Insn{0x29400000u | ((uint32_t(imm / 4) & 0x7f) << 15) | (reg(n) << 5), 0xffff83e0u}; }
// mov Xd, Xm (orr Xd, xzr, Xm)
constexpr Insn movX(int d, int m) { return Insn{0xaa0003e0u | (reg(m) << 16) | reg(d), 0xffffffffu}; }

// ---- the checks -------------------------------------------------------------------------------

// libmsnativefilter MsConvertEffectParam(const SMsEffectParam &, ...): the param is kept in x21 and the
// ProMist switch / type are read at +0x48 / +0x4c (soft_light.cpp kSoftEnable / kSoftType).
// X9U 0x75e1ec / 0x75e354 / 0x75e37c, X10PM 0x79fec4 / 0x7a0034 / 0x7a0054.
constexpr const char *kMsConvertEffectParam = "_Z20MsConvertEffectParamRK14SMsEffectParamPK15CMsRenderEffectb";
inline bool checkMsConvertEffectParam(const Span &fn) {
    static constexpr Insn p[] = {movX(21, 0), ldrb(21, 0x48), ldrW(21, 0x4c)};
    return findOrdered(fn, p, 3) >= 0;
}

// HDRTransform TmcDownTransEF::odtFusionPro, X10PM 5-buffer form (Camera and Quick libraries, 0x2e3b50).
struct Fingerprint {
    const char *symbol;
    size_t size;
    uint64_t fnv;
};
constexpr Fingerprint kOdtFusionPro5 = {"_ZN14TmcDownTransEF12odtFusionProERN9framework3ocl8CLBufferES3_S3_S3_S3_bb", 7100,
                                        0x212f436857efe877ull};
// X9U 3-buffer form (no reference copy on this box: X9U checks are log-only).
constexpr const char *kOdtFusionPro3 = "_ZN14TmcDownTransEF12odtFusionProERN9framework3ocl8CLBufferES3_S3_bb";
constexpr const char *kClBufferCopyTo = "_ZNK9framework3ocl8CLBuffer6copyToERS1_RKb";

inline bool checkFingerprint(const Span &fn, const Fingerprint &f) {
    return fn.data && fn.size == f.size && fnv1a64(fn.data, fn.size) == f.fnv;
}

// HDRTransformImpl::processMasterV2 / processMasterQuick(this, in, out, param, bufs):
// x22 = out (+0x20 w/h, +0x28 stride/slice), x19 = param (+0x130 input handle), x20 = bufs (+0x28 output handle).
constexpr const char *kProcessMasterV2 = "_ZN16HDRTransformImpl15processMasterV2EP10InputImageP5ImagePvS4_";
constexpr const char *kProcessMasterQuick = "_ZN16HDRTransformImpl18processMasterQuickEP10InputImageP5ImagePvS4_";
inline bool checkHdrtMaster(const Span &fn) {
    static constexpr Insn p[] = {movX(20, 4), movX(19, 3), movX(22, 2), ldrX(19, 0x130), ldrX(20, 0x28), ldpW(22, 0x20),
                                 ldpW(22, 0x28)};
    return containsAll(fn, p, sizeof p / sizeof *p);
}

// HybridRaw OpenCL dispatch: CLApi wrappers load the CLApiWrapper_t table from this+0x8 and jump through
// one slot. ccm_dump.cpp / raw_dump.cpp call the same slots directly.
struct ClSlot {
    const char *symbol;
    uint32_t slot;
};
constexpr ClSlot kClSlots[] = {
    {"_ZN9framework3ocl5CLApi19getCommandQueueInfoEP17_cl_command_queuejmPvPm", 0x58},
    {"_ZN9framework3ocl5CLApi12createBufferEP11_cl_contextmmPvPi", 0x60},
    {"_ZN9framework3ocl5CLApi16releaseMemObjectEP7_cl_mem", 0x70},
    {"_ZN9framework3ocl5CLApi16getMemObjectInfoEP7_cl_memjmPvPm", 0x80},
    {"_ZN9framework3ocl5CLApi23createProgramWithSourceEP11_cl_contextjPPKcPKmPi", 0xa8},
    {"_ZN9framework3ocl5CLApi14releaseProgramEP11_cl_program", 0xc0},
    {"_ZN9framework3ocl5CLApi12buildProgramEP11_cl_programjPKP13_cl_device_idPKcPFvS3_PvESA_", 0xc8},
    {"_ZN9framework3ocl5CLApi19getProgramBuildInfoEP11_cl_programP13_cl_device_idjmPvPm", 0xd8},
    {"_ZN9framework3ocl5CLApi12createKernelEP11_cl_programPKcPi", 0xe0},
    {"_ZN9framework3ocl5CLApi13releaseKernelEP10_cl_kernel", 0xf8},
    {"_ZN9framework3ocl5CLApi12setKernelArgEP10_cl_kerneljmPKv", 0x100},
    {"_ZN9framework3ocl5CLApi6finishEP17_cl_command_queue", 0x148},
    {"_ZN9framework3ocl5CLApi17enqueueReadBufferEP17_cl_command_queueP7_cl_memjmmPvjPKP9_cl_eventPS8_", 0x150},
    {"_ZN9framework3ocl5CLApi20enqueueNDRangeKernelEP17_cl_command_queueP10_cl_kerneljPKmS7_S7_jPKP9_cl_eventPS9_", 0x1a8},
};
inline bool checkClWrapper(const Span &fn, uint32_t slot) {
    Insn p[] = {ldrX(0, 0x8), ldrX(-1, slot)};
    return fn.insns() <= 32 && findOrdered(fn, p, 2) == 0;
}
// CLEngine::finish: queue at this+0x50, CLApi* at this+0x38, its table at +0x8, clFinish at slot 0x148.
constexpr const char *kClEngineFinish = "_ZN9framework3ocl8CLEngine6finishEv";
inline bool checkClEngineFinish(const Span &fn) {
    static constexpr Insn p[] = {ldrX(0, 0x50), ldrX(-1, 0x38), ldrX(-1, 0x8), ldrX(-1, 0x148)};
    return findOrdered(fn, p, 4) >= 0;
}
constexpr const char *kClEngineRunKernel =
    "_ZN9framework3ocl8CLEngine9runKernelEPKcRKNSt6__ndk112basic_stringIcNS4_11char_traitsIcEENS4_9allocatorIcEEEERNS0_"
    "19CLKernelArgsBuilderEjPKmSG_SG_b";

}  // namespace nat2

#if defined(__ANDROID__) || defined(NAT2_HOST_DL)
// Loaded-library lookup (also built on the host by tools/nat2/verify_hooks.cpp with -DNAT2_HOST_DL).
#include <dlfcn.h>
#include <elf.h>
#include <link.h>

namespace nat2 {

// Bytes and size of an exported function of a loaded library, from its dynamic symbol table.
inline bool exportSpan(void *handle, const char *symbol, Span &out) {
    void *addr = handle ? dlsym(handle, symbol) : nullptr;
    if (!addr) return false;
    struct Query {
        uintptr_t addr;
        const char *name;
        size_t size;
        bool found;
    } q{reinterpret_cast<uintptr_t>(addr), symbol, 0, false};
    dl_iterate_phdr(
        [](dl_phdr_info *info, size_t, void *data) -> int {
            auto *q = static_cast<Query *>(data);
            const ElfW(Phdr) *dyn = nullptr;
            bool inside = false;
            for (int i = 0; i < info->dlpi_phnum; i++) {
                const ElfW(Phdr) &ph = info->dlpi_phdr[i];
                if (ph.p_type == PT_DYNAMIC) dyn = &ph;
                if (ph.p_type == PT_LOAD && q->addr >= info->dlpi_addr + ph.p_vaddr &&
                    q->addr < info->dlpi_addr + ph.p_vaddr + ph.p_memsz)
                    inside = true;
            }
            if (!inside || !dyn) return 0;
            auto fix = [&](uintptr_t p) { return p < info->dlpi_addr ? p + info->dlpi_addr : p; };
            const ElfW(Sym) *symtab = nullptr;
            const char *strtab = nullptr;
            const uint32_t *gnu = nullptr, *sysv = nullptr;
            for (auto *d = reinterpret_cast<const ElfW(Dyn) *>(info->dlpi_addr + dyn->p_vaddr); d->d_tag != DT_NULL; d++) {
                if (d->d_tag == DT_SYMTAB) symtab = reinterpret_cast<const ElfW(Sym) *>(fix(d->d_un.d_ptr));
                if (d->d_tag == DT_STRTAB) strtab = reinterpret_cast<const char *>(fix(d->d_un.d_ptr));
                if (d->d_tag == DT_GNU_HASH) gnu = reinterpret_cast<const uint32_t *>(fix(d->d_un.d_ptr));
                if (d->d_tag == DT_HASH) sysv = reinterpret_cast<const uint32_t *>(fix(d->d_un.d_ptr));
            }
            if (!symtab || !strtab) return 1;
            auto match = [&](uint32_t idx) {
                const ElfW(Sym) &s = symtab[idx];
                if (std::strcmp(strtab + s.st_name, q->name) != 0) return false;
                if (info->dlpi_addr + s.st_value != q->addr) return false;
                q->size = s.st_size;
                q->found = true;
                return true;
            };
            if (gnu) {
                uint32_t nbuckets = gnu[0], symoffset = gnu[1], bloomSize = gnu[2];
                auto *buckets = reinterpret_cast<const uint32_t *>(reinterpret_cast<const uint8_t *>(gnu + 4) + bloomSize * sizeof(ElfW(Addr)));
                const uint32_t *chain = buckets + nbuckets;
                uint32_t h = 5381;
                for (const char *c = q->name; *c; c++) h = h * 33 + uint8_t(*c);
                uint32_t idx = buckets[h % nbuckets];
                if (idx < symoffset) return 1;
                for (;; idx++) {
                    uint32_t h2 = chain[idx - symoffset];
                    if ((h | 1) == (h2 | 1) && match(idx)) return 1;
                    if (h2 & 1) break;
                }
            } else if (sysv) {
                uint32_t nbucket = sysv[0];
                const uint32_t *bucket = sysv + 2, *chain = bucket + nbucket;
                uint32_t h = 0;
                for (const char *c = q->name; *c; c++) {
                    h = (h << 4) + uint8_t(*c);
                    uint32_t g = h & 0xf0000000u;
                    if (g) h ^= g >> 24;
                    h &= ~g;
                }
                for (uint32_t idx = bucket[h % nbucket]; idx; idx = chain[idx])
                    if (match(idx)) return 1;
            }
            return 1;
        },
        &q);
    if (!q.found || q.size == 0 || q.size > (1u << 20)) return false;
    out.data = static_cast<const uint8_t *>(addr);
    out.size = q.size;
    return true;
}

}  // namespace nat2
#endif

#ifdef __ANDROID__
#include <android/log.h>

#include "device.h"

namespace nat2 {

// Whether a hook may be installed after its check: always when verified; on a mismatch only on the X9U.
inline bool allow(const char *tag, const char *what, bool verified) {
    if (verified) {
        __android_log_print(ANDROID_LOG_INFO, tag, "verified: %s", what);
        return true;
    }
    if (device::isX9u()) {
        __android_log_print(ANDROID_LOG_WARN, tag, "check failed (X9U, log only, hook stays on): %s", what);
        return true;
    }
    __android_log_print(ANDROID_LOG_ERROR, tag, "check failed, hook off: %s", what);
    return false;
}

// Exported function of `handle` checked with `check`.
template <typename Check>
inline bool verifyExport(void *handle, const char *symbol, Check check) {
    Span fn;
    return exportSpan(handle, symbol, fn) && check(fn);
}

// The HybridRaw OpenCL layout ccm_dump / raw_dump call through (every slot wrapper and CLEngine::finish).
inline bool verifyClApi(void *handle) {
    for (const ClSlot &s : kClSlots) {
        uint32_t slot = s.slot;
        if (!verifyExport(handle, s.symbol, [slot](const Span &fn) { return checkClWrapper(fn, slot); })) return false;
    }
    return verifyExport(handle, kClEngineFinish, checkClEngineFinish) && dlsym(handle, kClEngineRunKernel) != nullptr;
}

}  // namespace nat2
#endif
