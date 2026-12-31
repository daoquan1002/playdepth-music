/** usb_audio_jni — JNI bridge binding UsbDacNative entrypoints to the singleton UsbAudioDriver. */

// ═══ Includes ═══
#include "pd_log.h"
#include "usb_audio_driver.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <jni.h>
#include <limits>
#include <mutex>
#include <string>
#include <vector>

// ═══ Native State & Validation Helpers ═══
namespace {

UsbAudioDriver gDriver;
jclass gStringClass = nullptr;
jstring gEmptyString = nullptr;
jintArray gEmptyIntArray = nullptr;
jobjectArray gEmptyStringArray = nullptr;

struct FallbackDsdBridge {
    std::mutex mutex;
    bool active = false;
    int inputChannels = 2;
    int outputChannels = 2;
    bool outputFloat = true;
    DsdToPcmDecimator decimator;
    ChannelMatrixProcessor channelMatrix;
    std::vector<uint8_t> residualBuf;
    size_t residualCount = 0;
    std::vector<uint8_t> rawScratch;
    std::vector<uint8_t> u8Scratch;
    std::vector<double> pcmBufA;
    std::vector<double> pcmBufB;
};

FallbackDsdBridge gFallbackDsd;
constexpr size_t FALLBACK_DSD_MAX_OUT_FRAMES = 2048;
constexpr size_t FALLBACK_DSD_MAX_RAW_BYTES = 131072;

struct HalDspBridge {
    std::mutex mutex;
    bool configured = false;
    UserDspConfig latestConfig{};
    AudiophileDspEngine engine;
};

HalDspBridge gHalDsp;

float sanitizeFinite(float v, float lo, float hi, float fallback) noexcept {
    return std::isfinite(v) ? std::clamp(v, lo, hi) : fallback;
}

std::string sanitizeUtf8ForJni(const std::string& raw) {
    bool needsSanitize = false;
    const auto* bytes = reinterpret_cast<const unsigned char*>(raw.data());
    const size_t len = raw.size();
    for (size_t i = 0; i < len; ++i) {
        if (bytes[i] == 0u || bytes[i] >= 0x80u) {
            needsSanitize = true;
            break;
        }
    }
    if (!needsSanitize) return raw;

    std::string out;
    out.reserve(len);
    size_t i = 0;
    while (i < len) {
        const unsigned char b0 = bytes[i];
        if (b0 > 0u && b0 < 0x80u) {
            out.push_back(static_cast<char>(b0));
            ++i;
        } else if ((b0 & 0xE0u) == 0xC0u && b0 >= 0xC2u && (i + 1u) < len && (bytes[i + 1u] & 0xC0u) == 0x80u) {
            out.push_back(static_cast<char>(b0));
            out.push_back(static_cast<char>(bytes[i + 1u]));
            i += 2u;
        } else if ((b0 & 0xF0u) == 0xE0u && (i + 2u) < len &&
                   (bytes[i + 1u] & 0xC0u) == 0x80u && (bytes[i + 2u] & 0xC0u) == 0x80u) {
            const unsigned char b1 = bytes[i + 1u];
            const bool overlong = (b0 == 0xE0u && b1 < 0xA0u);
            const bool surrogate = (b0 == 0xEDu && b1 >= 0xA0u);
            if (!overlong && !surrogate) {
                out.push_back(static_cast<char>(b0));
                out.push_back(static_cast<char>(b1));
                out.push_back(static_cast<char>(bytes[i + 2u]));
            } else {
                out.push_back('?');
            }
            i += 3u;
        } else {
            out.push_back('?');
            ++i;
        }
    }
    return out;
}

bool clearJniExceptionIfAny(JNIEnv* env) noexcept {
    if (!env->ExceptionCheck()) return false;
    env->ExceptionClear();
    return true;
}

jstring makeSafeNewStringUtf(JNIEnv* env, const std::string& raw) {
    const std::string safe = sanitizeUtf8ForJni(raw);
    jstring s = env->NewStringUTF(safe.c_str());
    if (clearJniExceptionIfAny(env) || !s) {
        return nullptr;
    }
    return s;
}

PeqFilterType sanitizePeqFilterType(jint raw) {
    switch (static_cast<PeqFilterType>(raw)) {
        case PeqFilterType::BYPASS:
        case PeqFilterType::PEAKING:
        case PeqFilterType::LOW_SHELF:
        case PeqFilterType::HIGH_SHELF:
        case PeqFilterType::LOW_PASS:
        case PeqFilterType::HIGH_PASS:
        case PeqFilterType::BAND_PASS:
            return static_cast<PeqFilterType>(raw);
        default:
            return PeqFilterType::PEAKING;
    }
}

bool isValidHalPcmEncoding(jint raw) {
    switch (static_cast<AudioInputEncoding>(raw)) {
        case AudioInputEncoding::PCM_16BIT:
        case AudioInputEncoding::PCM_24BIT:
        case AudioInputEncoding::PCM_32BIT:
        case AudioInputEncoding::PCM_FLOAT:
            return true;
        default:
            return false;
    }
}

UserDspConfig buildUserDspConfigFromJni(
    JNIEnv* env,
    jboolean masterEnabled,
    jboolean peqEnabled,
    jfloat preampDb,
    jbooleanArray bandEnabled,
    jintArray bandTypes,
    jfloatArray bandFreqs,
    jfloatArray bandGains,
    jfloatArray bandQs,
    jboolean crossfeedEnabled,
    jfloat crossfeedCutoffHz,
    jfloat crossfeedFeedDb,
    jfloat balanceDb,
    jboolean monoFoldDown,
    jboolean swapChannels,
    jboolean invertPhase,
    jboolean limiterEnabled,
    jboolean compressorEnabled,
    jfloat compressorAttackMs,
    jfloat compressorReleaseMs,
    jfloat compressorRatio,
    jfloat compressorFreqHz,
    jfloat compressorThresholdDb,
    jfloat compressorGainDb,
    jint outputDeviceCode,
    jfloat mediaVolumeNormalized,
    jboolean surroundEnabled,
    jint surroundPreset,
    jfloat surroundWidth
) {
    UserDspConfig cfg{};
    cfg.masterEnabled = (masterEnabled == JNI_TRUE);
    cfg.peqEnabled = (peqEnabled == JNI_TRUE);
    cfg.preampDb = sanitizeFinite(static_cast<float>(preampDb), -24.0f, 12.0f, 0.0f);
    cfg.crossfeedEnabled = (crossfeedEnabled == JNI_TRUE);
    cfg.crossfeedCutoffHz = sanitizeFinite(static_cast<float>(crossfeedCutoffHz), 500.0f, 1200.0f, 700.0f);
    cfg.crossfeedFeedDb = sanitizeFinite(static_cast<float>(crossfeedFeedDb), 1.0f, 15.0f, 4.5f);
    cfg.balanceDb = sanitizeFinite(static_cast<float>(balanceDb), -12.0f, 12.0f, 0.0f);
    cfg.monoFoldDown = (monoFoldDown == JNI_TRUE);
    cfg.swapChannels = (swapChannels == JNI_TRUE);
    cfg.invertPhase = (invertPhase == JNI_TRUE);
    cfg.limiterEnabled = (limiterEnabled == JNI_TRUE);
    cfg.compressorEnabled = (compressorEnabled == JNI_TRUE);
    cfg.compressorAttackMs = sanitizeFinite(static_cast<float>(compressorAttackMs), 0.5f, 200.0f, 10.0f);
    cfg.compressorReleaseMs = sanitizeFinite(static_cast<float>(compressorReleaseMs), 10.0f, 2000.0f, 120.0f);
    cfg.compressorRatio = sanitizeFinite(static_cast<float>(compressorRatio), 1.0f, 20.0f, 2.0f);
    cfg.compressorFreqHz = sanitizeFinite(static_cast<float>(compressorFreqHz), 20.0f, 20000.0f, 20000.0f);
    cfg.compressorThresholdDb = sanitizeFinite(static_cast<float>(compressorThresholdDb), -60.0f, 0.0f, -18.0f);
    cfg.compressorGainDb = sanitizeFinite(static_cast<float>(compressorGainDb), 0.0f, 24.0f, 0.0f);
    cfg.outputDeviceCode = static_cast<int>(outputDeviceCode);
    cfg.mediaVolumeNormalized = sanitizeFinite(static_cast<float>(mediaVolumeNormalized), 0.0f, 1.0f, 1.0f);
    cfg.surroundEnabled = (surroundEnabled == JNI_TRUE);
    cfg.surroundPreset = static_cast<int>(surroundPreset);
    cfg.surroundWidth = sanitizeFinite(static_cast<float>(surroundWidth), 0.0f, 1.0f, 0.55f);

    if (bandEnabled && bandTypes && bandFreqs && bandGains && bandQs) {
        const jsize n = std::min({
            static_cast<jsize>(AUDIOPHILE_MAX_PEQ_BANDS),
            env->GetArrayLength(bandEnabled),
            env->GetArrayLength(bandTypes),
            env->GetArrayLength(bandFreqs),
            env->GetArrayLength(bandGains),
            env->GetArrayLength(bandQs),
        });
        if (n > 0) {
            jboolean enBuf[AUDIOPHILE_MAX_PEQ_BANDS]{};
            jint typeBuf[AUDIOPHILE_MAX_PEQ_BANDS]{};
            jfloat freqBuf[AUDIOPHILE_MAX_PEQ_BANDS]{};
            jfloat gainBuf[AUDIOPHILE_MAX_PEQ_BANDS]{};
            jfloat qBuf[AUDIOPHILE_MAX_PEQ_BANDS]{};
            bool regionOk = true;
            auto checkCopy = [&]() -> bool {
                regionOk = !clearJniExceptionIfAny(env);
                return regionOk;
            };
            env->GetBooleanArrayRegion(bandEnabled, 0, n, enBuf);
            if (checkCopy()) env->GetIntArrayRegion(bandTypes, 0, n, typeBuf);
            if (regionOk && checkCopy()) env->GetFloatArrayRegion(bandFreqs, 0, n, freqBuf);
            if (regionOk && checkCopy()) env->GetFloatArrayRegion(bandGains, 0, n, gainBuf);
            if (regionOk && checkCopy()) env->GetFloatArrayRegion(bandQs, 0, n, qBuf);

            if (regionOk && checkCopy()) {
                for (jsize i = 0; i < n; ++i) {
                    auto& b = cfg.bands[static_cast<size_t>(i)];
                    b.enabled = (enBuf[i] == JNI_TRUE);
                    b.type = sanitizePeqFilterType(typeBuf[i]);
                    b.freqHz = sanitizeFinite(static_cast<float>(freqBuf[i]), 10.0f, 384000.0f, 1000.0f);
                    b.gainDb = sanitizeFinite(static_cast<float>(gainBuf[i]), -18.0f, 18.0f, 0.0f);
                    b.q = sanitizeFinite(static_cast<float>(qBuf[i]), 0.10f, 18.0f, 1.41f);
                }
            }
        }
    }
    return cfg;
}

bool isValidInputEncoding(jint raw) {
    switch (static_cast<AudioInputEncoding>(raw)) {
        case AudioInputEncoding::PCM_16BIT:
        case AudioInputEncoding::PCM_24BIT:
        case AudioInputEncoding::PCM_32BIT:
        case AudioInputEncoding::PCM_FLOAT:
        case AudioInputEncoding::DSD_U8:
        case AudioInputEncoding::DSD_U32_BE:
        case AudioInputEncoding::DSD_U32_LE:
            return true;
        default:
            return false;
    }
}

DsdPlaybackMode sanitizeDsdMode(jint raw) {
    switch (static_cast<DsdPlaybackMode>(raw)) {
        case DsdPlaybackMode::AUTO:
        case DsdPlaybackMode::NATIVE:
        case DsdPlaybackMode::DOP:
        case DsdPlaybackMode::PCM_DECIMATE:
            return static_cast<DsdPlaybackMode>(raw);
        default:
            return DsdPlaybackMode::AUTO;
    }
}

ResamplerQuality sanitizeResamplerQuality(jint raw) {
    switch (static_cast<ResamplerQuality>(raw)) {
        case ResamplerQuality::MEDIUM:
        case ResamplerQuality::HIGH:
        case ResamplerQuality::ULTRA:
            return static_cast<ResamplerQuality>(raw);
        default:
            return ResamplerQuality::HIGH;
    }
}

jintArray makeIntArray(JNIEnv* env, const int* values, size_t count) {
    jintArray arr = env->NewIntArray(static_cast<jsize>(count));
    if (!arr || env->ExceptionCheck()) {
        if (gEmptyIntArray) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return gEmptyIntArray;
        }
        if (clearJniExceptionIfAny(env)) {
            return nullptr;
        }
        jintArray empty = env->NewIntArray(0);
        if (clearJniExceptionIfAny(env) || !empty) {
            return nullptr;
        }
        return empty;
    }
    if (count > 0 && values != nullptr) {
        env->SetIntArrayRegion(arr, 0, static_cast<jsize>(count), reinterpret_cast<const jint*>(values));
        clearJniExceptionIfAny(env);
    }
    return arr;
}

}

// ═══ JNI Entrypoints ═══
extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /* reserved */) {
    JNIEnv* env = nullptr;
    if (!vm || vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || !env) {
        return JNI_ERR;
    }
    jclass strCls = env->FindClass("java/lang/String");
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        strCls = nullptr;
    }
    if (strCls) {
        auto globalRef = reinterpret_cast<jclass>(env->NewGlobalRef(strCls));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            globalRef = nullptr;
        }
        gStringClass = globalRef;
        env->DeleteLocalRef(strCls);
    }

    jstring emptyStr = env->NewStringUTF("");
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        emptyStr = nullptr;
    }
    if (emptyStr) {
        auto globalStr = reinterpret_cast<jstring>(env->NewGlobalRef(emptyStr));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            globalStr = nullptr;
        }
        gEmptyString = globalStr;
        env->DeleteLocalRef(emptyStr);
    }

    jintArray emptyInt = env->NewIntArray(0);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        emptyInt = nullptr;
    }
    if (emptyInt) {
        auto globalInt = reinterpret_cast<jintArray>(env->NewGlobalRef(emptyInt));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            globalInt = nullptr;
        }
        gEmptyIntArray = globalInt;
        env->DeleteLocalRef(emptyInt);
    }

    if (gStringClass) {
        jobjectArray emptyStrArr = env->NewObjectArray(0, gStringClass, nullptr);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            emptyStrArr = nullptr;
        }
        if (emptyStrArr) {
            auto globalArr = reinterpret_cast<jobjectArray>(env->NewGlobalRef(emptyStrArr));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                globalArr = nullptr;
            }
            gEmptyStringArray = globalArr;
            env->DeleteLocalRef(emptyStrArr);
        }
    }
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM* vm, void* /* reserved */) {
    JNIEnv* env = nullptr;
    if (vm && vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK && env) {
        if (gEmptyStringArray) {
            env->DeleteGlobalRef(gEmptyStringArray);
            gEmptyStringArray = nullptr;
        }
        if (gEmptyIntArray) {
            env->DeleteGlobalRef(gEmptyIntArray);
            gEmptyIntArray = nullptr;
        }
        if (gEmptyString) {
            env->DeleteGlobalRef(gEmptyString);
            gEmptyString = nullptr;
        }
        if (gStringClass) {
            env->DeleteGlobalRef(gStringClass);
            gStringClass = nullptr;
        }
    }
}

// ─── Device Lifecycle & UAC Capability Queries ───
JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeAttach(
        JNIEnv* env, jobject /* thiz */, jint fd, jstring devicePath, jbyteArray rawDescriptors) {
    PdScopedTrace trace("PD:JNI:NativeAttach");
    if (fd < 0 || !rawDescriptors) {
        PD_LOGE(PD_TAG_JNI_BRIDGE, "JNI_ATTACH_REJECT | reason=invalid_args fd=%d hasDesc=%d", fd, rawDescriptors ? 1 : 0);
        return JNI_FALSE;
    }

    constexpr jsize MAX_RAW_DESCRIPTOR_BYTES = 65536;
    const jsize len = env->GetArrayLength(rawDescriptors);
    if (len <= 0 || len > MAX_RAW_DESCRIPTOR_BYTES) {
        PD_LOGE(PD_TAG_JNI_BRIDGE, "JNI_ATTACH_REJECT | reason=invalid_desc_len fd=%d len=%d", fd, static_cast<int>(len));
        return JNI_FALSE;
    }

    std::string pathStr;
    if (devicePath != nullptr) {
        const char* chars = env->GetStringUTFChars(devicePath, nullptr);
        if (chars == nullptr) {
            clearJniExceptionIfAny(env);
            PD_LOGE(PD_TAG_JNI_BRIDGE, "JNI_ATTACH_REJECT | reason=path_utf_fail fd=%d", fd);
            return JNI_FALSE;
        }
        pathStr.assign(chars);
        env->ReleaseStringUTFChars(devicePath, chars);
    }

    std::vector<uint8_t> rawBuf(static_cast<size_t>(len));
    env->GetByteArrayRegion(rawDescriptors, 0, len, reinterpret_cast<jbyte*>(rawBuf.data()));
    if (clearJniExceptionIfAny(env)) {
        PD_LOGE(PD_TAG_JNI_BRIDGE, "JNI_ATTACH_REJECT | reason=array_region_fail fd=%d len=%d", fd, static_cast<int>(len));
        return JNI_FALSE;
    }

    const bool ok = gDriver.attachDevice(
        static_cast<int>(fd),
        pathStr,
        rawBuf.data(),
        rawBuf.size()
    );
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeDetach(JNIEnv* /* env */, jobject /* thiz */) {
    PdScopedTrace trace("PD:JNI:NativeDetach");
    gDriver.detachDevice();
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetUacVersion(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getDescriptorInfo().uacVersion);
}

JNIEXPORT jintArray JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetSupportedSampleRates(JNIEnv* env, jobject /* thiz */) {
    const auto info = gDriver.getDescriptorInfo();
    return makeIntArray(env, info.supportedSampleRates.data(), info.supportedSampleRates.size());
}

JNIEXPORT jintArray JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetSupportedBitDepths(JNIEnv* env, jobject /* thiz */) {
    const auto info = gDriver.getDescriptorInfo();
    std::vector<int> depths;
    for (const auto& alt : info.streamAltSettings) {
        if (alt.isPcm && std::find(depths.begin(), depths.end(), alt.bitResolution) == depths.end()) {
            depths.push_back(alt.bitResolution);
        }
    }
    std::sort(depths.begin(), depths.end());
    return makeIntArray(env, depths.data(), depths.size());
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetMaxSupportedChannels(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getDescriptorInfo().maxSupportedChannels);
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSupportsNativeDsd(JNIEnv* /* env */, jobject /* thiz */) {
    return gDriver.getDescriptorInfo().supportsNativeDsd ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSupportsDop(JNIEnv* /* env */, jobject /* thiz */) {
    return gDriver.getDescriptorInfo().supportsDop ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetMaxDsdRate(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getDescriptorInfo().maxDsdRate);
}

// ─── Stream Configuration & Audio I/O ───
JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeOpenStream(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jint sampleRate,
        jint channels,
        jint preferredBitDepth,
        jint inputEncoding,
        jint warmUpMs) {
    PdScopedTrace trace("PD:JNI:NativeOpenStream");
    if (sampleRate <= 0 || channels <= 0 || !isValidInputEncoding(inputEncoding)) {
        PD_LOGE(PD_TAG_JNI_BRIDGE, "JNI_OPEN_REJECT | rate=%d ch=%d enc=%d prefBits=%d",
                static_cast<int>(sampleRate), static_cast<int>(channels),
                static_cast<int>(inputEncoding), static_cast<int>(preferredBitDepth));
        return JNI_FALSE;
    }
    const bool ok = gDriver.openStream(
        static_cast<int>(sampleRate),
        static_cast<int>(channels),
        static_cast<int>(preferredBitDepth),
        static_cast<AudioInputEncoding>(inputEncoding),
        static_cast<int>(warmUpMs)
    );
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeCloseStream(JNIEnv* /* env */, jobject /* thiz */) {
    PdScopedTrace trace("PD:JNI:NativeCloseStream");
    gDriver.closeStream();
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeWritePcm(
        JNIEnv* env, jobject /* thiz */, jobject directBuffer, jint offset, jint size, jint encoding) {
    if (!directBuffer || offset < 0 || size <= 0 || !isValidInputEncoding(encoding)) return 0;
    const jlong capacity = env->GetDirectBufferCapacity(directBuffer);
    if (capacity < 0 || static_cast<jlong>(offset) + static_cast<jlong>(size) > capacity) return 0;

    auto* base = static_cast<const uint8_t*>(env->GetDirectBufferAddress(directBuffer));
    if (!base) return 0;

    return static_cast<jint>(gDriver.writeAudio(
        base + offset,
        static_cast<int>(size),
        static_cast<AudioInputEncoding>(encoding)
    ));
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeWriteFloatRestoredPcm(
        JNIEnv* env, jobject /* thiz */, jobject directBuffer, jint offset, jint size, jint targetEncoding) {
    if (!directBuffer || offset < 0 || size <= 0 || !isValidInputEncoding(targetEncoding)) return -1;
    const jlong capacity = env->GetDirectBufferCapacity(directBuffer);
    if (capacity < 0 || static_cast<jlong>(offset) + static_cast<jlong>(size) > capacity) return -1;

    auto* base = static_cast<const uint8_t*>(env->GetDirectBufferAddress(directBuffer));
    if (!base) return -1;

    return static_cast<jint>(gDriver.writeFloatRestoredToWire32(
        base + offset,
        static_cast<int>(size),
        static_cast<AudioInputEncoding>(targetEncoding)
    ));
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeWritePcmArray(
        JNIEnv* env, jobject /* thiz */, jbyteArray byteArray, jint offset, jint size, jint encoding) {
    if (!byteArray || offset < 0 || size <= 0 || !isValidInputEncoding(encoding)) return 0;
    const jsize arrLen = env->GetArrayLength(byteArray);
    if (static_cast<jlong>(offset) + static_cast<jlong>(size) > static_cast<jlong>(arrLen)) return 0;

    constexpr jint PCM_ARRAY_CHUNK_BYTES = 15360;
    uint8_t scratch[PCM_ARRAY_CHUNK_BYTES];
    const auto enc = static_cast<AudioInputEncoding>(encoding);
    jint curOffset = offset;
    jint remaining = size;
    jint totalWritten = 0;

    while (remaining > 0) {
        const jint chunk = std::min(remaining, PCM_ARRAY_CHUNK_BYTES);
        env->GetByteArrayRegion(byteArray, curOffset, chunk, reinterpret_cast<jbyte*>(scratch));
        if (clearJniExceptionIfAny(env)) break;

        const int written = gDriver.writeAudio(scratch, static_cast<int>(chunk), enc);
        if (written <= 0) break;

        totalWritten += static_cast<jint>(written);
        if (written < static_cast<int>(chunk)) break;
        curOffset += static_cast<jint>(written);
        remaining -= static_cast<jint>(written);
    }
    return totalWritten;
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeConvertFloatToPcm(
        JNIEnv* env,
        jobject /* thiz */,
        jobject srcDirectBuffer,
        jint srcOffset,
        jint sampleCount,
        jint targetEncoding,
        jobject dstDirectBuffer) {
    constexpr jint MAX_FLOAT_CONVERT_SAMPLES = std::numeric_limits<jint>::max() / 4;
    if (!srcDirectBuffer || !dstDirectBuffer || srcOffset < 0 ||
        sampleCount <= 0 || sampleCount > MAX_FLOAT_CONVERT_SAMPLES) {
        return 0;
    }
    const auto enc = static_cast<AudioInputEncoding>(targetEncoding);
    int outBytesPerSample = 0;
    switch (enc) {
        case AudioInputEncoding::PCM_16BIT: outBytesPerSample = 2; break;
        case AudioInputEncoding::PCM_24BIT: outBytesPerSample = 3; break;
        case AudioInputEncoding::PCM_32BIT: outBytesPerSample = 4; break;
        default: return 0;
    }

    const jlong srcCap = env->GetDirectBufferCapacity(srcDirectBuffer);
    const jlong dstCap = env->GetDirectBufferCapacity(dstDirectBuffer);
    const jlong srcNeed = static_cast<jlong>(srcOffset) + static_cast<jlong>(sampleCount) * 4LL;
    const jlong dstNeed = static_cast<jlong>(sampleCount) * static_cast<jlong>(outBytesPerSample);
    if (srcCap < 0 || dstCap < 0 || srcNeed > srcCap || dstNeed > dstCap) return 0;

    const auto* srcBase = static_cast<const uint8_t*>(env->GetDirectBufferAddress(srcDirectBuffer));
    auto* dstBase = static_cast<uint8_t*>(env->GetDirectBufferAddress(dstDirectBuffer));
    if (!srcBase || !dstBase) return 0;

    const uint8_t* src = srcBase + srcOffset;
    uint8_t* dst = dstBase;
    const auto n = static_cast<size_t>(sampleCount);

    if (enc == AudioInputEncoding::PCM_16BIT) {
        for (size_t i = 0; i < n; ++i) {
            float f = 0.0f;
            std::memcpy(&f, src + i * 4u, sizeof(float));
            const float c = std::isfinite(f) ? std::clamp(f, -1.0f, 1.0f) : 0.0f;
            const int32_t s16 = std::clamp<int32_t>(
                static_cast<int32_t>(std::lrintf(c * 32768.0f)),
                -32768,
                32767
            );
            dst[0] = static_cast<uint8_t>(s16 & 0xFF);
            dst[1] = static_cast<uint8_t>((s16 >> 8) & 0xFF);
            dst += 2;
        }
    } else if (enc == AudioInputEncoding::PCM_24BIT) {
        for (size_t i = 0; i < n; ++i) {
            float f = 0.0f;
            std::memcpy(&f, src + i * 4u, sizeof(float));
            const float c = std::isfinite(f) ? std::clamp(f, -1.0f, 1.0f) : 0.0f;
            const int32_t s24 = std::clamp<int32_t>(
                static_cast<int32_t>(std::lrintf(c * 8388608.0f)),
                -8388608,
                8388607
            );
            const auto u = static_cast<uint32_t>(s24);
            dst[0] = static_cast<uint8_t>(u & 0xFFu);
            dst[1] = static_cast<uint8_t>((u >> 8) & 0xFFu);
            dst[2] = static_cast<uint8_t>((u >> 16) & 0xFFu);
            dst += 3;
        }
    } else {
        for (size_t i = 0; i < n; ++i) {
            float f = 0.0f;
            std::memcpy(&f, src + i * 4u, sizeof(float));
            const double c = std::isfinite(f) ? std::clamp(static_cast<double>(f), -1.0, 1.0) : 0.0;
            const int64_t s64 = std::clamp<int64_t>(
                static_cast<int64_t>(std::llround(c * 2147483648.0)),
                -2147483648LL,
                2147483647LL
            );
            const auto u = static_cast<uint32_t>(static_cast<int32_t>(s64));
            dst[0] = static_cast<uint8_t>(u & 0xFFu);
            dst[1] = static_cast<uint8_t>((u >> 8) & 0xFFu);
            dst[2] = static_cast<uint8_t>((u >> 16) & 0xFFu);
            dst[3] = static_cast<uint8_t>((u >> 24) & 0xFFu);
            dst += 4;
        }
    }
    return static_cast<jint>(dstNeed);
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeFlush(JNIEnv* /* env */, jobject /* thiz */, jint warmUpMs) {
    gDriver.flush(static_cast<int>(warmUpMs));
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetWarmUpMs(JNIEnv* /* env */, jobject /* thiz */, jint warmUpMs) {
    gDriver.setWarmUpMs(static_cast<int>(warmUpMs));
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetPaused(JNIEnv* /* env */, jobject /* thiz */, jboolean paused) {
    gDriver.setPaused(paused == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetEndOfStream(JNIEnv* /* env */, jobject /* thiz */, jboolean eos) {
    gDriver.setEndOfStream(eos == JNI_TRUE);
}

// ─── DSD & Fallback DSP Configuration ───
JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetDsdMode(JNIEnv* /* env */, jobject /* thiz */, jint dsdMode) {
    gDriver.setDsdMode(sanitizeDsdMode(dsdMode));
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetDsdGainCompensationDb(
        JNIEnv* /* env */, jobject /* thiz */, jfloat gainDb) {
    gDriver.setDsdGainCompensationDb(static_cast<float>(gainDb));
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetDitherEnabled(
        JNIEnv* /* env */, jobject /* thiz */, jboolean enabled) {
    gDriver.setDitherEnabled(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetResamplerQuality(
        JNIEnv* /* env */, jobject /* thiz */, jint quality) {
    gDriver.setResamplerQuality(sanitizeResamplerQuality(quality));
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetUserDspConfig(
        JNIEnv* env,
        jobject /* thiz */,
        jboolean masterEnabled,
        jboolean peqEnabled,
        jfloat preampDb,
        jbooleanArray bandEnabled,
        jintArray bandTypes,
        jfloatArray bandFreqs,
        jfloatArray bandGains,
        jfloatArray bandQs,
        jboolean crossfeedEnabled,
        jfloat crossfeedCutoffHz,
        jfloat crossfeedFeedDb,
        jfloat balanceDb,
        jboolean monoFoldDown,
        jboolean swapChannels,
        jboolean invertPhase,
        jboolean limiterEnabled,
        jboolean compressorEnabled,
        jfloat compressorAttackMs,
        jfloat compressorReleaseMs,
        jfloat compressorRatio,
        jfloat compressorFreqHz,
        jfloat compressorThresholdDb,
        jfloat compressorGainDb,
        jint outputDeviceCode,
        jfloat mediaVolumeNormalized,
        jboolean surroundEnabled,
        jint surroundPreset,
        jfloat surroundWidth) {
    const UserDspConfig cfg = buildUserDspConfigFromJni(
        env,
        masterEnabled,
        peqEnabled,
        preampDb,
        bandEnabled,
        bandTypes,
        bandFreqs,
        bandGains,
        bandQs,
        crossfeedEnabled,
        crossfeedCutoffHz,
        crossfeedFeedDb,
        balanceDb,
        monoFoldDown,
        swapChannels,
        invertPhase,
        limiterEnabled,
        compressorEnabled,
        compressorAttackMs,
        compressorReleaseMs,
        compressorRatio,
        compressorFreqHz,
        compressorThresholdDb,
        compressorGainDb,
        outputDeviceCode,
        mediaVolumeNormalized,
        surroundEnabled,
        surroundPreset,
        surroundWidth
    );
    {
        std::lock_guard<std::mutex> lock(gHalDsp.mutex);
        gHalDsp.latestConfig = cfg;
        if (gHalDsp.configured) {
            gHalDsp.engine.updateConfigLive(cfg);
        }
    }
    gDriver.setUserDspConfig(cfg);
}

// ─── Hardware & 64-bit Software Volume Control ───
JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetVolume(
        JNIEnv* /* env */, jobject /* thiz */, jfloat normalized01) {
    gDriver.setVolume(static_cast<float>(normalized01));
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetMuted(
        JNIEnv* /* env */, jobject /* thiz */, jboolean muted) {
    gDriver.setMuted(muted == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeHasHardwareVolume(JNIEnv* /* env */, jobject /* thiz */) {
    return gDriver.hasHardwareVolume() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetHardwareVolumeRangeDb256(JNIEnv* env, jobject /* thiz */) {
    int range[3]{0, 0, 256};
    gDriver.getHardwareVolumeRangeDb256(range[0], range[1], range[2]);
    return makeIntArray(env, range, 3);
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeIsSoftwareVolumeBypassed(JNIEnv* /* env */, jobject /* thiz */) {
    return gDriver.isSoftwareVolumeBypassed() ? JNI_TRUE : JNI_FALSE;
}

// ─── Active Format, Clock Sync & Diagnostics Telemetry ───
JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetActiveSampleRate(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getActiveSampleRate());
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetActiveBitDepth(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getActiveBitDepth());
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetActiveSubslotSize(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getActiveSubslotSize());
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetActiveChannels(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getActiveChannels());
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeIsHighSpeed(JNIEnv* /* env */, jobject /* thiz */) {
    return gDriver.isHighSpeed() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeIsDeviceDisconnected(JNIEnv* /* env */, jobject /* thiz */) {
    return gDriver.isDeviceDisconnected() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeIsWarmingUp(JNIEnv* /* env */, jobject /* thiz */) {
    return gDriver.isWarmingUp() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetPlaybackThreadHighPerf(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jboolean enabled
) {
    return UsbAudioDriver::setCallingThreadHighPerf(enabled == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetScreenInteractive(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jboolean interactive
) {
    gDriver.setInteractive(interactive == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeNotifyUiInteractionBurst(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint urbHoldMs,
    jint adpfBoostMs
) {
    gDriver.notifyUiInteractionBurst(static_cast<int>(urbHoldMs), static_cast<int>(adpfBoostMs));
}

JNIEXPORT jlong JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetPipelineLatencyUs(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jlong>(gDriver.getPipelineLatencyUs());
}

JNIEXPORT jlong JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetLastWorkDurationNs(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jlong>(gDriver.getLastWorkDurationNs());
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetActiveOutputMode(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getActiveOutputMode());
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetActiveDspFlags(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getActiveDspFlags());
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetClockSyncMode(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getClockSyncMode());
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeIsFeedbackLocked(JNIEnv* /* env */, jobject /* thiz */) {
    return gDriver.isFeedbackLocked() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetClockDriftPpmX10(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getClockDriftPpmX10());
}

JNIEXPORT jlong JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetFramesWritten(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jlong>(gDriver.getFramesWritten());
}

JNIEXPORT jlong JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetStreamGeneration(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jlong>(gDriver.getStreamGeneration());
}

JNIEXPORT jlong JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetUnderrunCount(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jlong>(gDriver.getUnderrunCount());
}

JNIEXPORT jlong JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetStallCount(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jlong>(gDriver.getStallCount());
}

JNIEXPORT jlong JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetMaxStallMs(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jlong>(gDriver.getMaxStallMs());
}

JNIEXPORT jlong JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetJitterCount(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jlong>(gDriver.getJitterCount());
}

JNIEXPORT jlong JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetMaxUrbGapMs(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jlong>(gDriver.getMaxUrbGapMs());
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetStreamingTid(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getStreamingTid());
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetRingBufferFreeBytes(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getRingBufferFreeBytes());
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeSetReactiveTapEnabled(
        JNIEnv* /* env */, jobject /* thiz */, jboolean enabled) {
    gDriver.setReactiveTapEnabled(enabled == JNI_TRUE);
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeReadReactiveSnapshot(
        JNIEnv* env, jobject /* thiz */, jfloatArray outData) {
    if (!outData) return REACTIVE_SNAPSHOT_NONE;
    const jsize len = env->GetArrayLength(outData);
    if (len < static_cast<jsize>(REACTIVE_PCM_TAP_WINDOW + 1u)) return REACTIVE_SNAPSHOT_NONE;

    float scratch[REACTIVE_PCM_TAP_WINDOW + 1u]{};
    int effectiveRate = 0;
    const int kind = gDriver.readReactiveSnapshot(scratch, REACTIVE_PCM_TAP_WINDOW, effectiveRate);
    if (kind == REACTIVE_SNAPSHOT_PCM) {
        scratch[REACTIVE_PCM_TAP_WINDOW] = static_cast<float>(effectiveRate);
        env->SetFloatArrayRegion(outData, 0, static_cast<jsize>(REACTIVE_PCM_TAP_WINDOW + 1u), scratch);
        if (clearJniExceptionIfAny(env)) return REACTIVE_SNAPSHOT_NONE;
    } else if (kind == REACTIVE_SNAPSHOT_DSD) {
        env->SetFloatArrayRegion(outData, 0, 3, scratch);
        if (clearJniExceptionIfAny(env)) return REACTIVE_SNAPSHOT_NONE;
    }
    return static_cast<jint>(kind);
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetRingBufferAvailableBytes(JNIEnv* /* env */, jobject /* thiz */) {
    return static_cast<jint>(gDriver.getRingBufferAvailableBytes());
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeHasPendingLogs(JNIEnv* /* env */, jobject /* thiz */) {
    return gDriver.hasPendingLogs() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jobjectArray JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeDrainLogs(JNIEnv* env, jobject /* thiz */) {
    const auto logs = gDriver.drainNativeLogs();
    jclass localStrCls = nullptr;
    jclass strCls = gStringClass;
    if (!strCls) {
        localStrCls = env->FindClass("java/lang/String");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            localStrCls = nullptr;
        }
        strCls = localStrCls;
    }
    if (!strCls) {
        if (gEmptyStringArray) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return gEmptyStringArray;
        }
        return nullptr;
    }

    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(logs.size()), strCls, gEmptyString);
    if (clearJniExceptionIfAny(env) || !arr) {
        if (arr) env->DeleteLocalRef(arr);
        if (gEmptyStringArray) {
            if (localStrCls) env->DeleteLocalRef(localStrCls);
            return gEmptyStringArray;
        }
        jobjectArray empty = env->NewObjectArray(0, strCls, nullptr);
        if (localStrCls) env->DeleteLocalRef(localStrCls);
        if (clearJniExceptionIfAny(env) || !empty) {
            if (empty) env->DeleteLocalRef(empty);
            return nullptr;
        }
        return empty;
    }
    if (localStrCls) {
        env->DeleteLocalRef(localStrCls);
    }

    for (size_t i = 0; i < logs.size(); ++i) {
        jstring s = makeSafeNewStringUtf(env, logs[i]);
        if (s) {
            env->SetObjectArrayElement(arr, static_cast<jsize>(i), s);
            clearJniExceptionIfAny(env);
            env->DeleteLocalRef(s);
        } else if (!gEmptyString) {
            jstring empty = env->NewStringUTF("");
            if (clearJniExceptionIfAny(env) || !empty) {
                if (empty) env->DeleteLocalRef(empty);
                env->DeleteLocalRef(arr);
                return gEmptyStringArray;
            }
            env->SetObjectArrayElement(arr, static_cast<jsize>(i), empty);
            clearJniExceptionIfAny(env);
            env->DeleteLocalRef(empty);
        }
    }
    return arr;
}

JNIEXPORT jstring JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeGetDiagnosticsSummary(JNIEnv* env, jobject /* thiz */) {
    const std::string summary = gDriver.getDiagnosticsSummary();
    jstring result = makeSafeNewStringUtf(env, summary);
    if (result) return result;
    if (gEmptyString) return gEmptyString;
    jstring empty = env->NewStringUTF("");
    if (clearJniExceptionIfAny(env) || !empty) {
        if (empty) env->DeleteLocalRef(empty);
        return nullptr;
    }
    return empty;
}

// ─── Fallback DSD-to-PCM C++ FIR Bridge ───
JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeFallbackDsdConfigure(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jint dsdBitRate,
        jint targetPcmRate,
        jint inputChannels,
        jint outputChannels,
        jboolean outputFloat,
        jfloat gainDb) {
    std::lock_guard<std::mutex> lock(gFallbackDsd.mutex);
    gFallbackDsd.active = false;
    gFallbackDsd.residualCount = 0;

    if (dsdBitRate <= 0 || targetPcmRate <= 0 ||
        inputChannels <= 0 || inputChannels > 8 ||
        outputChannels <= 0 || outputChannels > 8) {
        PD_LOGE(PD_TAG_JNI_BRIDGE, "FALLBACK_DSD_CFG_REJECT | dsdRate=%d pcmRate=%d inCh=%d outCh=%d",
                static_cast<int>(dsdBitRate), static_cast<int>(targetPcmRate),
                static_cast<int>(inputChannels), static_cast<int>(outputChannels));
        return JNI_FALSE;
    }

    if (!gFallbackDsd.decimator.configure(
            static_cast<int>(dsdBitRate),
            static_cast<int>(targetPcmRate),
            static_cast<int>(inputChannels),
            static_cast<float>(gainDb))) {
        PD_LOGE(PD_TAG_JNI_BRIDGE, "FALLBACK_DSD_CFG_ERR | dsdRate=%d pcmRate=%d inCh=%d gainDb=%.1f",
                static_cast<int>(dsdBitRate), static_cast<int>(targetPcmRate),
                static_cast<int>(inputChannels), static_cast<float>(gainDb));
        return JNI_FALSE;
    }

    gFallbackDsd.inputChannels = static_cast<int>(inputChannels);
    gFallbackDsd.outputChannels = static_cast<int>(outputChannels);
    gFallbackDsd.outputFloat = (outputFloat == JNI_TRUE);
    gFallbackDsd.channelMatrix.configure(gFallbackDsd.inputChannels, gFallbackDsd.outputChannels);

    const auto dsdBytesPerOutFrame = static_cast<size_t>(
        std::max(1, gFallbackDsd.decimator.dsdBytesPerOutputFramePerChannel())
    );
    const size_t maxUnitBytes = std::max<size_t>(4u, dsdBytesPerOutFrame) *
                                static_cast<size_t>(gFallbackDsd.inputChannels) * 4u;
    gFallbackDsd.residualBuf.assign(maxUnitBytes, 0x69u);
    gFallbackDsd.rawScratch.assign(FALLBACK_DSD_MAX_RAW_BYTES, 0x69u);
    gFallbackDsd.u8Scratch.assign(FALLBACK_DSD_MAX_RAW_BYTES, 0x69u);

    const auto maxCh = static_cast<size_t>(std::max(gFallbackDsd.inputChannels, gFallbackDsd.outputChannels));
    gFallbackDsd.pcmBufA.assign(FALLBACK_DSD_MAX_OUT_FRAMES * maxCh, 0.0);
    gFallbackDsd.pcmBufB.assign(FALLBACK_DSD_MAX_OUT_FRAMES * maxCh, 0.0);
    gFallbackDsd.active = true;
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeFallbackDsdReset(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(gFallbackDsd.mutex);
    gFallbackDsd.residualCount = 0;
    gFallbackDsd.decimator.reset();
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeFallbackDsdRelease(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(gFallbackDsd.mutex);
    gFallbackDsd.active = false;
    gFallbackDsd.residualCount = 0;
    gFallbackDsd.residualBuf.clear();
    gFallbackDsd.rawScratch.clear();
    gFallbackDsd.u8Scratch.clear();
    gFallbackDsd.pcmBufA.clear();
    gFallbackDsd.pcmBufB.clear();
}

JNIEXPORT jlong JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeFallbackDsdDecimate(
        JNIEnv* env,
        jobject /* thiz */,
        jobject srcBuffer,
        jint srcOffset,
        jint srcBytes,
        jint inputEncoding,
        jobject dstBuffer,
        jint dstCapacityBytes) {
    if (!srcBuffer || !dstBuffer || srcOffset < 0 || srcBytes <= 0 || dstCapacityBytes <= 0) {
        return 0;
    }
    if (!isValidInputEncoding(inputEncoding)) return 0;
    const auto enc = static_cast<AudioInputEncoding>(inputEncoding);
    if (!AudioDspPipeline::isDsdEncoding(enc)) return 0;

    const jlong srcCap = env->GetDirectBufferCapacity(srcBuffer);
    const jlong dstCap = env->GetDirectBufferCapacity(dstBuffer);
    if (srcCap < 0 || dstCap < 0 ||
        static_cast<jlong>(srcOffset) + static_cast<jlong>(srcBytes) > srcCap ||
        static_cast<jlong>(dstCapacityBytes) > dstCap) {
        return 0;
    }

    const auto* srcBase = static_cast<const uint8_t*>(env->GetDirectBufferAddress(srcBuffer));
    auto* dstBase = static_cast<uint8_t*>(env->GetDirectBufferAddress(dstBuffer));
    if (!srcBase || !dstBase) return 0;

    std::lock_guard<std::mutex> lock(gFallbackDsd.mutex);
    if (!gFallbackDsd.active) return 0;

    const uint8_t* srcPtr = srcBase + srcOffset;
    const auto availSrc = static_cast<size_t>(srcBytes);
    const auto inCh = static_cast<size_t>(gFallbackDsd.inputChannels);
    const auto outCh = static_cast<size_t>(gFallbackDsd.outputChannels);
    const size_t outSampleBytes = gFallbackDsd.outputFloat ? 4u : 2u;
    const size_t outFrameBytes = outCh * outSampleBytes;
    const size_t maxDstFrames = std::min(
        static_cast<size_t>(dstCapacityBytes) / outFrameBytes,
        FALLBACK_DSD_MAX_OUT_FRAMES
    );
    if (maxDstFrames == 0) return 0;

    const auto dsdBytesPerOutFrame = static_cast<size_t>(
        std::max(1, gFallbackDsd.decimator.dsdBytesPerOutputFramePerChannel())
    );
    const size_t u8BytesPerUnitPerCh = (enc == AudioInputEncoding::DSD_U8)
        ? dsdBytesPerOutFrame
        : (((dsdBytesPerOutFrame + 3u) / 4u) * 4u);
    const size_t unitBytes = u8BytesPerUnitPerCh * inCh;
    if (unitBytes == 0 || unitBytes > gFallbackDsd.rawScratch.size()) return 0;

    const size_t outFramesPerUnit = (enc == AudioInputEncoding::DSD_U8)
        ? 1u
        : std::max<size_t>(1u, u8BytesPerUnitPerCh / dsdBytesPerOutFrame);
    if (maxDstFrames < outFramesPerUnit) return 0;

    const size_t totalAvail = gFallbackDsd.residualCount + availSrc;
    if (totalAvail < unitBytes) {
        if (gFallbackDsd.residualCount + availSrc <= gFallbackDsd.residualBuf.size()) {
            std::memcpy(gFallbackDsd.residualBuf.data() + gFallbackDsd.residualCount, srcPtr, availSrc);
            gFallbackDsd.residualCount += availSrc;
            return static_cast<jlong>(static_cast<uint64_t>(availSrc) << 32);
        }
        return 0;
    }

    const size_t maxUnitsByRaw = gFallbackDsd.rawScratch.size() / unitBytes;
    const size_t maxUnitsByDst = maxDstFrames / outFramesPerUnit;
    const size_t unitsToProcess = std::min({ totalAvail / unitBytes, maxUnitsByRaw, maxUnitsByDst });
    const size_t bytesToProcess = unitsToProcess * unitBytes;
    if (bytesToProcess == 0 || bytesToProcess > gFallbackDsd.rawScratch.size()) return 0;

    const size_t fromResidual = std::min(gFallbackDsd.residualCount, bytesToProcess);
    if (fromResidual > 0) {
        std::memcpy(gFallbackDsd.rawScratch.data(), gFallbackDsd.residualBuf.data(), fromResidual);
        const size_t leftover = gFallbackDsd.residualCount - fromResidual;
        if (leftover > 0) {
            std::memmove(gFallbackDsd.residualBuf.data(), gFallbackDsd.residualBuf.data() + fromResidual, leftover);
        }
        gFallbackDsd.residualCount = leftover;
    }
    const size_t fromInput = bytesToProcess - fromResidual;
    if (fromInput > 0) {
        std::memcpy(gFallbackDsd.rawScratch.data() + fromResidual, srcPtr, fromInput);
    }

    const uint8_t* u8Ptr = gFallbackDsd.rawScratch.data();
    size_t u8Frames = bytesToProcess / inCh;
    if (enc != AudioInputEncoding::DSD_U8) {
        const bool isLe = (enc == AudioInputEncoding::DSD_U32_LE);
        const size_t blockBytes = 4u * inCh;
        const size_t blocks = bytesToProcess / blockBytes;
        for (size_t b = 0; b < blocks; ++b) {
            const uint8_t* blkPtr = gFallbackDsd.rawScratch.data() + b * blockBytes;
            for (size_t sub = 0; sub < 4u; ++sub) {
                const size_t byteOff = isLe ? (3u - sub) : sub;
                uint8_t* outRow = gFallbackDsd.u8Scratch.data() + (b * 4u + sub) * inCh;
                for (size_t c = 0; c < inCh; ++c) {
                    outRow[c] = blkPtr[c * 4u + byteOff];
                }
            }
        }
        u8Ptr = gFallbackDsd.u8Scratch.data();
        u8Frames = blocks * 4u;
    }

    const size_t pcmFrames = gFallbackDsd.decimator.processDsdU8(
        u8Ptr,
        u8Frames,
        gFallbackDsd.pcmBufA.data(),
        maxDstFrames
    );

    const double* activePcm = gFallbackDsd.pcmBufA.data();
    if (pcmFrames > 0 && gFallbackDsd.channelMatrix.isActive()) {
        gFallbackDsd.channelMatrix.process(activePcm, gFallbackDsd.pcmBufB.data(), pcmFrames);
        activePcm = gFallbackDsd.pcmBufB.data();
    }

    const size_t totalSamples = pcmFrames * outCh;
    if (gFallbackDsd.outputFloat) {
        uint8_t* dst = dstBase;
        for (size_t i = 0; i < totalSamples; ++i) {
            const double d = activePcm[i];
            const float f = std::isfinite(d) ? static_cast<float>(std::clamp(d, -1.0, 1.0)) : 0.0f;
            std::memcpy(dst, &f, sizeof(float));
            dst += sizeof(float);
        }
    } else {
        uint8_t* dst = dstBase;
        for (size_t i = 0; i < totalSamples; ++i) {
            const double d = activePcm[i];
            const double clamped = std::isfinite(d) ? std::clamp(d, -1.0, 1.0) : 0.0;
            const int32_t i16 = std::clamp<int32_t>(
                static_cast<int32_t>(std::llround(clamped * 32767.0)),
                -32768,
                32767
            );
            dst[0] = static_cast<uint8_t>(i16 & 0xFF);
            dst[1] = static_cast<uint8_t>((i16 >> 8) & 0xFF);
            dst += 2;
        }
    }

    const size_t producedBytes = pcmFrames * outFrameBytes;
    const uint64_t packed = (static_cast<uint64_t>(fromInput) << 32) |
                            (static_cast<uint64_t>(producedBytes) & 0xFFFFFFFFULL);
    return static_cast<jlong>(packed);
}

// ─── HAL Fallback Audiophile DSP Bridge (Speaker / Bluetooth / 3.5mm) ───
JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeHalDspConfigure(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jint sampleRate,
        jint channels) {
    if (sampleRate <= 0 || channels <= 0 || channels > AUDIOPHILE_MAX_CHANNELS) {
        return JNI_FALSE;
    }
    std::lock_guard<std::mutex> lock(gHalDsp.mutex);
    gHalDsp.engine.configure(static_cast<int>(sampleRate), static_cast<int>(channels), gHalDsp.latestConfig);
    gHalDsp.configured = true;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeHalDspIsActive(
        JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(gHalDsp.mutex);
    return (gHalDsp.configured && gHalDsp.engine.isActive()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeHalDspReset(
        JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(gHalDsp.mutex);
    gHalDsp.engine.resetState();
}

JNIEXPORT void JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeHalDspRelease(
        JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(gHalDsp.mutex);
    gHalDsp.configured = false;
    gHalDsp.engine.resetState(/* unconfigure = */ true);
}

JNIEXPORT jint JNICALL
Java_com_quandot_musicplayer_core_audio_UsbDacNative_nativeHalDspProcess(
        JNIEnv* env,
        jobject /* thiz */,
        jobject srcBuffer,
        jint srcOffset,
        jint srcBytes,
        jint pcmEncoding,
        jobject dstBuffer,
        jint dstOffset,
        jint dstCapacityBytes,
        jboolean ditherEnabled) {
    if (!srcBuffer || !dstBuffer || srcOffset < 0 || srcBytes <= 0 || dstOffset < 0 || dstCapacityBytes < srcBytes) {
        return 0;
    }
    if (!isValidHalPcmEncoding(pcmEncoding)) return 0;

    const jlong srcCap = env->GetDirectBufferCapacity(srcBuffer);
    const jlong dstCap = env->GetDirectBufferCapacity(dstBuffer);
    if (srcCap < 0 || dstCap < 0 ||
        static_cast<jlong>(srcOffset) + static_cast<jlong>(srcBytes) > srcCap ||
        static_cast<jlong>(dstOffset) + static_cast<jlong>(dstCapacityBytes) > dstCap) {
        return 0;
    }

    const auto* srcBase = static_cast<const uint8_t*>(env->GetDirectBufferAddress(srcBuffer));
    auto* dstBase = static_cast<uint8_t*>(env->GetDirectBufferAddress(dstBuffer));
    if (!srcBase || !dstBase) return 0;

    std::lock_guard<std::mutex> lock(gHalDsp.mutex);
    if (!gHalDsp.configured || !gHalDsp.engine.isActive()) {
        return 0;
    }

    const auto enc = static_cast<AudioInputEncoding>(pcmEncoding);
    const int sampleBytes = AudioDspPipeline::inputBytesPerSampleOrBlock(enc);
    const int ch = gHalDsp.engine.channels();
    if (sampleBytes <= 0 || ch <= 0) return 0;
    const size_t frameBytes = static_cast<size_t>(sampleBytes) * static_cast<size_t>(ch);
    const size_t frames = static_cast<size_t>(srcBytes) / frameBytes;
    if (frames == 0u) return 0;

    const size_t produced = gHalDsp.engine.processHalPcm(
        srcBase + srcOffset,
        dstBase + dstOffset,
        frames,
        static_cast<int>(pcmEncoding),
        ditherEnabled == JNI_TRUE
    );
    return static_cast<jint>(produced);
}

}