/** mman — Host test stub for POSIX sys/mman.h memory advice declarations. */
#pragma once

// ═══ Includes ═══
#include <cstddef>

// ═══ Constants ═══
#define MADV_WILLNEED 3

// ═══ Stub Functions ═══
inline int madvise(void* /*addr*/, size_t /*length*/, int /*advice*/) {
    return 0;
}
