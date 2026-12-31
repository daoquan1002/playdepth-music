/** unistd — Host test stub providing sysconf and UCRT-compatible posix_memalign. */
#pragma once

// ═══ Includes ═══
#include <cstddef>
#include <cstdlib>

// ═══ Constants ═══
#define _SC_PAGESIZE 30

// ═══ Stub Functions ═══
inline long sysconf(int name) {
    if (name == _SC_PAGESIZE) {
        return 4096L;
    }
    return -1L;
}

inline int posix_memalign(void** memptr, size_t /*alignment*/, size_t size) {
    if (memptr == nullptr || size == 0u) {
        return 22;
    }
    void* raw = std::malloc(size);
    if (raw == nullptr) {
        return 12;
    }
    *memptr = raw;
    return 0;
}
