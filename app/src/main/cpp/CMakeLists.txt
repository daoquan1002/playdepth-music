cmake_minimum_required(VERSION 3.22.1)
project(playdepth_usbdac LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(
    playdepth_usbdac
    SHARED
    uac_descriptor.cpp
    usb_transport.cpp
    clock_sync.cpp
    audio_dsp_pipeline.cpp
    audiophile_dsp.cpp
    usb_audio_driver.cpp
    usb_audio_jni.cpp
)

target_include_directories(playdepth_usbdac PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
)

# Common flags across all translation units:
# Zero exceptions/RTTI in this driver -> eliminates .eh_frame/.gcc_except_table bloat and improves L1 I-cache.
target_compile_options(playdepth_usbdac PRIVATE
    -Wall
    -Wextra
    -Wno-unused-parameter
    -fno-exceptions
    -fno-rtti
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -ffunction-sections
    -fdata-sections
    $<$<NOT:$<CONFIG:Debug>>:-DNDEBUG>
    $<$<NOT:$<CONFIG:Debug>>:-fomit-frame-pointer>
    $<$<NOT:$<CONFIG:Debug>>:-fno-unwind-tables>
    $<$<NOT:$<CONFIG:Debug>>:-fno-asynchronous-unwind-tables>
    $<$<NOT:$<CONFIG:Debug>>:-flto=full>
)

# Hot real-time ISO, clock sync, DSP, and JNI audio-buffer translation units:
# -O3 + vectorization + FMA contraction in Release (IEEE-754 safe; integer Bit-Perfect/DoP/DSD paths are untouched);
# -Og in Debug to keep native debugging accurate without audio underruns.
set_source_files_properties(
    audio_dsp_pipeline.cpp
    audiophile_dsp.cpp
    clock_sync.cpp
    usb_transport.cpp
    usb_audio_driver.cpp
    usb_audio_jni.cpp
    PROPERTIES
    COMPILE_OPTIONS "$<$<CONFIG:Debug>:-Og>;$<$<NOT:$<CONFIG:Debug>>:-O3>;$<$<NOT:$<CONFIG:Debug>>:-fno-math-errno>;$<$<NOT:$<CONFIG:Debug>>:-fno-trapping-math>;$<$<NOT:$<CONFIG:Debug>>:-ffp-contract=fast>;$<$<NOT:$<CONFIG:Debug>>:-ftree-vectorize>"
)

# Cold descriptor parsing unit: optimize for compact I-cache footprint on low-end CPUs.
set_source_files_properties(
    uac_descriptor.cpp
    PROPERTIES
    COMPILE_OPTIONS "$<$<NOT:$<CONFIG:Debug>>:-O2>"
)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(playdepth_usbdac PRIVATE -march=armv8-a+simd)
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    target_compile_options(playdepth_usbdac PRIVATE -mfpu=neon)
    # Full 32-bit ARM ISA improves register allocation & NEON/VFP throughput in tight DSP FIR/resampler loops
    set_property(SOURCE audio_dsp_pipeline.cpp audiophile_dsp.cpp APPEND PROPERTY COMPILE_OPTIONS "-marm")
endif()

target_link_options(playdepth_usbdac PRIVATE
    -Wl,--gc-sections
    -Wl,--exclude-libs,ALL
    -Wl,--hash-style=gnu
    -Wl,-z,max-page-size=16384
    $<$<NOT:$<CONFIG:Debug>>:-flto=full>
    $<$<NOT:$<CONFIG:Debug>>:-Wl,--icf=safe>
    $<$<NOT:$<CONFIG:Debug>>:-Wl,-O2>
)

find_library(log-lib log)
find_library(android-lib android)

target_link_libraries(
    playdepth_usbdac
    ${log-lib}
    ${android-lib}
)
