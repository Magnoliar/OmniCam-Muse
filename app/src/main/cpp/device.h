#pragma once

#include <cctype>
#include <cstring>
#include <sys/system_properties.h>

namespace device {

enum class Kind { X9u, X10pm, Unknown };

inline bool startsWithI(const char *s, const char *prefix) {
    if (!s || !prefix) return false;
    while (*prefix) {
        if (std::toupper(static_cast<unsigned char>(*s)) !=
            std::toupper(static_cast<unsigned char>(*prefix))) {
            return false;
        }
        ++s;
        ++prefix;
    }
    return true;
}

inline bool equalsI(const char *a, const char *b) {
    if (!a || !b) return false;
    while (*a && *b) {
        if (std::toupper(static_cast<unsigned char>(*a)) !=
            std::toupper(static_cast<unsigned char>(*b))) {
            return false;
        }
        ++a;
        ++b;
    }
    return *a == '\0' && *b == '\0';
}

inline bool containsI(const char *haystack, const char *needle) {
    if (!haystack || !needle || !*needle) return false;
    size_t nlen = std::strlen(needle);
    for (const char *p = haystack; *p; ++p) {
        size_t i = 0;
        while (i < nlen && p[i] &&
               std::toupper(static_cast<unsigned char>(p[i])) ==
                   std::toupper(static_cast<unsigned char>(needle[i]))) {
            ++i;
        }
        if (i == nlen) return true;
    }
    return false;
}

inline Kind detect() {
    static Kind cached = Kind::Unknown;
    static bool initialized = false;
    if (initialized) return cached;
    initialized = true;
    const char *props[] = {"ro.product.model", "ro.product.device", "ro.product.name"};
    char val[PROP_VALUE_MAX + 1] = {};
    for (const char *prop : props) {
        val[0] = '\0';
        if (__system_property_get(prop, val) <= 0) continue;
        if (startsWithI(val, "PMX1") || equalsI(val, "CPH2913")) {
            cached = Kind::X10pm;
            return cached;
        }
        if (startsWithI(val, "PMA1") || containsI(val, "LIGHTHOUSE")) {
            cached = Kind::X9u;
            return cached;
        }
    }
    cached = Kind::Unknown;
    return cached;
}

inline bool isX10pm() {
    return detect() == Kind::X10pm;
}

inline bool isX9u() {
    return detect() == Kind::X9u;
}

}  // namespace device
