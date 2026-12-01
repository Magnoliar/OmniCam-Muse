#include "hook_guard.h"

#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <unordered_map>

namespace hookguard {
namespace {

constexpr char kTag[] = "MuseHookGuard";

std::mutex cacheMutex;
std::unordered_map<std::string, bool> verdicts;

}  // namespace

uintptr_t biasOf(const void *address) {
    Dl_info info{};
    if (!address || !dladdr(address, &info) || !info.dli_fbase) return 0;
    // dli_fbase is the mapped ELF header; the bias is it minus the first PT_LOAD's vaddr (normally 0).
    auto base = reinterpret_cast<uintptr_t>(info.dli_fbase);
    const auto *eh = reinterpret_cast<const Elf64_Ehdr *>(base);
    if (std::memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 || eh->e_ident[EI_CLASS] != ELFCLASS64) return 0;
    const auto *ph = reinterpret_cast<const Elf64_Phdr *>(base + eh->e_phoff);
    for (int i = 0; i < eh->e_phnum; i++)
        if (ph[i].p_type == PT_LOAD) return base - (ph[i].p_vaddr & ~uint64_t(ph[i].p_align ? ph[i].p_align - 1 : 0));
    return 0;
}

bool buildId(uintptr_t bias, char *out, size_t outSize) {
    if (!bias || outSize < 3) return false;
    const auto *eh = reinterpret_cast<const Elf64_Ehdr *>(bias);
    if (std::memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0) return false;
    const auto *ph = reinterpret_cast<const Elf64_Phdr *>(bias + eh->e_phoff);
    for (int i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type != PT_NOTE) continue;
        const auto *p = reinterpret_cast<const uint8_t *>(bias + ph[i].p_vaddr);
        const uint8_t *end = p + ph[i].p_memsz;
        while (p + sizeof(Elf64_Nhdr) <= end) {
            const auto *n = reinterpret_cast<const Elf64_Nhdr *>(p);
            const uint8_t *name = p + sizeof(Elf64_Nhdr);
            const uint8_t *desc = name + ((n->n_namesz + 3) & ~3u);
            const uint8_t *next = desc + ((n->n_descsz + 3) & ~3u);
            if (next > end) break;
            if (n->n_type == NT_GNU_BUILD_ID && n->n_namesz == 4 && std::memcmp(name, "GNU", 4) == 0) {
                if (outSize < 2 * n->n_descsz + 1) return false;
                for (uint32_t k = 0; k < n->n_descsz; k++) std::snprintf(out + 2 * k, 3, "%02x", desc[k]);
                return true;
            }
            p = next;
        }
    }
    return false;
}

bool verify(const char *what, uintptr_t bias, const char *expectedBuildId, const Check *checks, size_t count) {
    if (!bias || !expectedBuildId) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "%s: no library or no offset table for this device, off", what);
        return false;
    }
    std::string key = std::string(what) + "@" + std::to_string(bias);
    {
        std::lock_guard<std::mutex> lock(cacheMutex);
        auto found = verdicts.find(key);
        if (found != verdicts.end()) return found->second;
    }
    char id[129] = {};
    bool ok = buildId(bias, id, sizeof(id));
    if (!ok || std::strcmp(id, expectedBuildId) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "%s: build-id %s, expected %s, off", what, ok ? id : "(none)",
                            expectedBuildId);
        ok = false;
    }
    for (size_t i = 0; ok && i < count; i++) {
        uint32_t word;
        std::memcpy(&word, reinterpret_cast<const void *>(bias + checks[i].offset), sizeof(word));
        if (word != checks[i].word) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "%s: +0x%x is %08x, expected %08x, off", what,
                                checks[i].offset, word, checks[i].word);
            ok = false;
        }
    }
    if (ok) __android_log_print(ANDROID_LOG_INFO, kTag, "%s: build-id %s and %zu instruction words verified", what, id, count);
    std::lock_guard<std::mutex> lock(cacheMutex);
    verdicts[key] = ok;
    return ok;
}

bool verifyHandle(const char *what, void *handle, const char *anchorSymbol, const char *expectedBuildId,
                  const Check *checks, size_t count, uintptr_t *biasOut) {
    uintptr_t bias = handle && anchorSymbol ? biasOf(dlsym(handle, anchorSymbol)) : 0;
    if (biasOut) *biasOut = bias;
    return verify(what, bias, expectedBuildId, checks, count);
}

}  // namespace hookguard
