// Host harness for app/src/main/cpp/nat2_hooks.h: runs the nat2 runtime checks against library files.
//
//   clang++ -std=c++17 -O1 -DNAT2_HOST_DL -I app/src/main/cpp tools/nat2/verify_hooks.cpp -o /tmp/verify_hooks
//   /tmp/verify_hooks <X9U lib dir> <X10PM odm/lib64 dir> [<X10PM odm/etc/camera dir>] [ccm_dump_source_x10pm.h]
//
// The X9U directory needs libmsnativefilter.so (the module ships it); the X10PM directory the stock
// libmsnativefilter, libOPAlgoCamHDRTransform{Camera,Quick} and libOPAlgoCamHybridRaw. Exit status 0 = all pass.
#include <elf.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iterator>
#include <map>
#include <regex>
#include <string>
#include <vector>

#include "nat2_hooks.h"

namespace {

struct Elf {
    std::vector<uint8_t> bytes;
    std::map<std::string, std::pair<uint64_t, uint64_t>> dynsym;  // name -> (value, size)
    std::vector<Elf64_Phdr> loads;

    bool open(const std::string &path) {
        std::ifstream f(path, std::ios::binary);
        if (!f) return false;
        bytes.assign(std::istreambuf_iterator<char>(f), {});
        if (bytes.size() < sizeof(Elf64_Ehdr)) return false;
        auto *eh = reinterpret_cast<const Elf64_Ehdr *>(bytes.data());
        auto *ph = reinterpret_cast<const Elf64_Phdr *>(bytes.data() + eh->e_phoff);
        for (int i = 0; i < eh->e_phnum; i++)
            if (ph[i].p_type == PT_LOAD) loads.push_back(ph[i]);
        auto *sh = reinterpret_cast<const Elf64_Shdr *>(bytes.data() + eh->e_shoff);
        for (int i = 0; i < eh->e_shnum; i++) {
            if (sh[i].sh_type != SHT_DYNSYM) continue;
            const char *str = reinterpret_cast<const char *>(bytes.data() + sh[sh[i].sh_link].sh_offset);
            auto *sym = reinterpret_cast<const Elf64_Sym *>(bytes.data() + sh[i].sh_offset);
            for (size_t k = 0; k < sh[i].sh_size / sizeof(Elf64_Sym); k++)
                if (sym[k].st_shndx != SHN_UNDEF) dynsym[str + sym[k].st_name] = {sym[k].st_value, sym[k].st_size};
        }
        return true;
    }
    const uint8_t *at(uint64_t vaddr, uint64_t size) const {
        for (auto &l : loads)
            if (vaddr >= l.p_vaddr && vaddr + size <= l.p_vaddr + l.p_filesz) return bytes.data() + l.p_offset + (vaddr - l.p_vaddr);
        return nullptr;
    }
    bool span(const char *symbol, nat2::Span &out) const {
        auto it = dynsym.find(symbol);
        if (it == dynsym.end()) return false;
        out.data = at(it->second.first, it->second.second);
        out.size = it->second.second;
        return out.data != nullptr;
    }
    bool has(const char *symbol) const { return dynsym.count(symbol) != 0; }
};

int failures = 0, passes = 0;
void expect(bool ok, const std::string &what) {
    std::printf("%s  %s\n", ok ? "PASS" : "FAIL", what.c_str());
    (ok ? passes : failures)++;
}

template <typename Check>
bool run(const Elf &lib, const char *symbol, Check check) {
    nat2::Span fn;
    return lib.span(symbol, fn) && check(fn);
}

std::string readText(const std::string &path) {
    std::ifstream f(path, std::ios::binary);
    return std::string(std::istreambuf_iterator<char>(f), {});
}

// Parameters of `__kernel void name(...)` in an OpenCL source.
int kernelParams(const std::string &src, const std::string &name) {
    size_t at = src.find("__kernel void " + name + "(");
    if (at == std::string::npos) return -1;
    size_t open = src.find('(', at), close = src.find(')', open);
    std::string sig = src.substr(open + 1, close - open - 1);
    return int(std::count(sig.begin(), sig.end(), ',')) + 1;
}

}  // namespace

int main(int argc, char **argv) {
    if (argc < 3) {
        std::fprintf(stderr, "usage: %s <x9u lib dir> <x10pm odm/lib64> [x10pm odm/etc/camera] [ccm_dump_source_x10pm.h]\n", argv[0]);
        return 2;
    }
    std::string x9 = argv[1], x10 = argv[2];
    auto load = [](const std::string &path, Elf &e) {
        bool ok = e.open(path);
        expect(ok, "open " + path);
        return ok;
    };

    // Self-test of the encoders against instructions seen in the disassembly.
    expect(nat2::movX(21, 0).value == 0xaa0003f5u, "encode mov x21, x0");
    expect((0x394122a9u & nat2::ldrb(21, 0x48).mask) == nat2::ldrb(21, 0x48).value, "encode ldrb w9, [x21, #0x48]");
    expect((0xb9404eaau & nat2::ldrW(21, 0x4c).mask) == nat2::ldrW(21, 0x4c).value, "encode ldr w10, [x21, #0x4c]");
    expect((0xf9409a79u & nat2::ldrX(19, 0x130).mask) == nat2::ldrX(19, 0x130).value, "encode ldr x25, [x19, #0x130]");
    expect((0x294412c3u & nat2::ldpW(22, 0x20).mask) == nat2::ldpW(22, 0x20).value, "encode ldp w3, w4, [x22, #0x20]");
    expect((0xf9403902u & nat2::ldrX(-1, 0x70).mask) == nat2::ldrX(-1, 0x70).value, "encode ldr x2, [x8, #0x70]");

    // Soft light: libmsnativefilter on both devices.
    Elf ms9, ms10;
    if (load(x9 + "/libmsnativefilter.so", ms9)) {
        expect(run(ms9, nat2::kMsConvertEffectParam, nat2::checkMsConvertEffectParam), "X9U MsConvertEffectParam +0x48/+0x4c");
        expect(ms9.has("MsRenderHDRTexture") && ms9.has("MsRenderHardwareBuffer"), "X9U MsRender* exported");
        expect(!run(ms9, "MsRenderHDRTexture", nat2::checkMsConvertEffectParam), "negative: pattern absent from MsRenderHDRTexture");
    }
    if (load(x10 + "/libmsnativefilter.so", ms10)) {
        expect(run(ms10, nat2::kMsConvertEffectParam, nat2::checkMsConvertEffectParam), "X10PM MsConvertEffectParam +0x48/+0x4c");
        expect(ms10.has("MsRenderHDRTexture") && ms10.has("MsRenderHardwareBuffer"), "X10PM MsRender* exported");
    }

    // HDRTransform: odtFusionPro (5 buffers) fingerprint, copyTo, processMaster layout.
    for (const char *name : {"libOPAlgoCamHDRTransformCamera.so", "libOPAlgoCamHDRTransformQuick.so"}) {
        Elf h;
        if (!load(x10 + "/" + name, h)) continue;
        std::string n = name;
        expect(run(h, nat2::kOdtFusionPro5.symbol, [](const nat2::Span &fn) { return nat2::checkFingerprint(fn, nat2::kOdtFusionPro5); }),
               n + " odtFusionPro(5) size 7100 fnv 0x212f436857efe877");
        expect(!h.has(nat2::kOdtFusionPro3), n + " has no 3-buffer odtFusionPro");
        expect(h.has(nat2::kClBufferCopyTo), n + " exports CLBuffer::copyTo");
        expect(!run(h, nat2::kProcessMasterV2, [](const nat2::Span &fn) { return nat2::checkFingerprint(fn, nat2::kOdtFusionPro5); }),
               n + " negative: fingerprint rejects another function");
        expect(run(h, nat2::kProcessMasterV2, nat2::checkHdrtMaster), n + " processMasterV2 param+0x130 bufs+0x28 out+0x20/+0x28");
        expect(run(h, nat2::kProcessMasterQuick, nat2::checkHdrtMaster), n + " processMasterQuick param+0x130 bufs+0x28 out+0x20/+0x28");
    }

    // HybridRaw: OpenCL dispatch slots, CLEngine::finish, runKernel, ProProc kernel and build options.
    Elf hr;
    if (load(x10 + "/libOPAlgoCamHybridRaw.so", hr)) {
        for (const nat2::ClSlot &s : nat2::kClSlots) {
            char what[256];
            std::snprintf(what, sizeof what, "CLApi slot 0x%x %s", s.slot, s.symbol);
            uint32_t slot = s.slot;
            expect(run(hr, s.symbol, [slot](const nat2::Span &fn) { return nat2::checkClWrapper(fn, slot); }), what);
        }
        expect(!run(hr, nat2::kClSlots[0].symbol, [](const nat2::Span &fn) { return nat2::checkClWrapper(fn, 0x60); }),
               "negative: wrong slot rejected");
        expect(run(hr, nat2::kClEngineFinish, nat2::checkClEngineFinish), "CLEngine::finish queue+0x50 api+0x38 table+0x8 slot 0x148");
        expect(hr.has(nat2::kClEngineRunKernel), "CLEngine::runKernel (args builder) exported");
        std::string strings(hr.bytes.begin(), hr.bytes.end());
        std::replace(strings.begin(), strings.end(), '\0', '\n');
        expect(kernelParams(strings, "proproc3F_rgb_p010_u16_c1_buf") == 41, "stock proproc3F_rgb_p010_u16_c1_buf has 41 parameters");
        expect(kernelParams(strings, "proproc_rgb_p010_u16_c1_buf") == -1, "stock 2F proproc_rgb_p010_u16_c1_buf absent");
        expect(kernelParams(strings, "pickframe_rawtorgb_com") == 20, "pickframe_rawtorgb_com has 20 parameters");
        expect(strings.find("-DCL_KHR_FP16_ENABLE=1 -DCL_PLATFORM_MTK") != std::string::npos, "MTK build options present");
        if (argc > 4) {
            std::string src = readText(argv[4]);
            expect(kernelParams(src, "capture_linear3f_rgb") == 41, "X10PM capture_linear3f_rgb has 41 parameters");
            expect(kernelParams(src, "proproc3F_rgb_p010_u16_c1_buf") == 41, "X10PM dump source carries the stock 41-arg kernel");
        }
    }

    // Path remaps: the X10PM file names unlock25mp / face200m expect.
    if (argc > 3) {
        std::string cam = argv[3];
        for (const char *f : {"config/marsmain", "config/marsuwide", "config/marstele", "config/marstele2",
                              "config/oplus_camera_preview_decision_config.json", "config/oplus_camera_aps_config",
                              "conf_tuning_params.json"}) {
            std::ifstream in(cam + "/" + f);
            expect(bool(in), std::string("X10PM /odm/etc/camera/") + f);
        }
    }

    // exportSpan (the on-device lookup) against a host library: size from the loaded image's GNU hash
    // table must equal the file's dynsym size, and the bytes must be the file's.
    {
        void *libm = dlopen("libm.so.6", RTLD_NOW);
        Dl_info info{};
        nat2::Span loaded;
        bool ok = libm && nat2::exportSpan(libm, "cos", loaded) && dladdr(loaded.data, &info);
        Elf file;
        nat2::Span onDisk;
        ok = ok && file.open(info.dli_fname) && file.span("cos", onDisk) && onDisk.size == loaded.size &&
             std::memcmp(onDisk.data, loaded.data, loaded.size) == 0;
        expect(ok, "exportSpan: loaded libm cos matches its file");
        nat2::Span none;
        expect(libm && !nat2::exportSpan(libm, "no_such_symbol_nat2", none), "exportSpan: missing symbol rejected");
    }

    std::printf("\n%d passed, %d failed\n", passes, failures);
    return failures ? 1 : 0;
}
