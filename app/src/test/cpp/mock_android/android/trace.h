/** trace — Host test stub for Android NDK ATrace primitives. */
#pragma once

// ═══ Stub Functions ═══
inline bool ATrace_isEnabled() {
    return false;
}

inline void ATrace_beginSection(const char* /*sectionName*/) {
}

inline void ATrace_endSection() {
}
