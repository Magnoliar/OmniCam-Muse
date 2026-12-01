#pragma once
// Runtime guard for offset-based hooks and field accesses (NOTES.md safety rule): before a feature uses an
// offset inside a vendor library, the loaded library's GNU build-id (read from its PT_NOTE in memory) must match
// the one the offset table was generated for, and every recorded instruction word must still be there.
// On any mismatch the feature stays off. Log tag: MuseHookGuard.
#include <cstddef>
#include <cstdint>

namespace hookguard {

struct Check {
    uint32_t offset;  // load-bias relative virtual address
    uint32_t word;    // expected instruction word
};

// Load bias of the library that contains `address` (any symbol of it), or 0.
uintptr_t biasOf(const void *address);

// Hex build-id of the ELF image loaded at `bias`; false when it has no GNU build-id note.
bool buildId(uintptr_t bias, char *out, size_t outSize);

// True when the image at `bias` has build-id `expected` and every check matches. Logs the verdict once per
// (what, bias). `what` names the feature and library in the log.
bool verify(const char *what, uintptr_t bias, const char *expectedBuildId, const Check *checks, size_t count);

template <size_t N>
inline bool verify(const char *what, uintptr_t bias, const char *expectedBuildId, const Check (&checks)[N]) {
    return verify(what, bias, expectedBuildId, checks, N);
}

// Convenience: verify the library of `handle`, located through one of its exported symbols.
bool verifyHandle(const char *what, void *handle, const char *anchorSymbol, const char *expectedBuildId,
                  const Check *checks, size_t count, uintptr_t *biasOut = nullptr);

}  // namespace hookguard
