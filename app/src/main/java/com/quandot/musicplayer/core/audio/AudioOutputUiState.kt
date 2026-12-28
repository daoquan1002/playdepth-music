/** AudioOutputUiState — Immutable UI state definitions and resolution utilities for PlayDepth audio routes. */
package com.quandot.musicplayer.core.audio

import androidx.compose.runtime.Immutable
import java.util.Locale

import com.quandot.musicplayer.core.model.EqMode

// ═══ Constants & Badges ═══
private const val DSD64_THRESHOLD_HZ: Int = 2_822_400
private const val BADGE_NATIVE_DSD: String = "Native DSD"
private const val BADGE_DOP: String = "DoP"
private const val BADGE_BIT_PERFECT: String = "Bit-Perfect"
private const val BADGE_DSD_TO_PCM: String = "DSD to PCM"
private const val BADGE_HI_FI_DSP: String = "DSP"
private const val BADGE_RESAMPLED: String = "Resampled"
private const val BADGE_DOWNMIX: String = "Downmix"
private const val BADGE_DITHERED: String = "Dithered"
private const val BADGE_DIRECT_PCM: String = "Direct PCM"
private const val USER_DSP_ACTIVE_MASK: Int =
    UsbDacNative.DSP_FLAG_PEQ or
        UsbDacNative.DSP_FLAG_CROSSFEED or
        UsbDacNative.DSP_FLAG_STEREO_TOOLS or
        UsbDacNative.DSP_FLAG_COMPRESSOR or
        UsbDacNative.DSP_FLAG_SURROUND or
        UsbDacNative.DSP_FLAG_LIMITER

// ═══ Route & DSP Models ═══

/**
 * High-level classification of the active audio output transport route.
 */
enum class AudioOutputRouteMode {
    ANDROID_DEFAULT,
    PCM_BIT_PERFECT,
    NATIVE_DSD,
    DOP,
    PCM_DSP_FALLBACK,
    DSD_TO_PCM_FALLBACK
}

/**
 * Individual DSP processing stages active in the native USB DAC signal pipeline.
 */
enum class ActiveDspStage {
    DSD_TO_PCM,
    RESAMPLED,
    DOWNMIXED,
    MONO_TO_STEREO,
    DITHERED,
    SW_VOLUME,
    ZERO_PADDED,
    FLOAT_TO_PCM,
    PEQ,
    CROSSFEED,
    STEREO_TOOLS,
    COMPRESSOR,
    SURROUND,
    LIMITER,
}

/**
 * Complete immutable representation of the USB DAC / audio output engine state exposed to Compose UI.
 */
@Immutable
data class AudioOutputUiState(
    val sourceSpecs: String = "",
    val dacStatus: UsbDacStatus = UsbDacStatus.DISCONNECTED,
    val directEnabled: Boolean = true,
    val isDirectStreaming: Boolean = false,
    val deviceName: String = "",
    val vendorId: Int = 0,
    val productId: Int = 0,
    val uacVersionLabel: String = "",
    val supportedSampleRates: List<Int> = emptyList(),
    val supportedBitDepths: List<Int> = emptyList(),
    val maxSupportedChannels: Int = 2,
    val supportsNativeDsd: Boolean = false,
    val supportsDop: Boolean = false,
    val maxDsdRate: Int = 0,
    val wireSampleRate: Int = 0,
    val wireBitDepth: Int = 0,
    val wireChannels: Int = 0,
    val wireFormatLabel: String = "",
    val audioPathBadge: String = "",
    val activeDspStages: List<ActiveDspStage> = emptyList(),
    val activeEqMode: EqMode = EqMode.GRAPHIC,
    val isBitExactRoute: Boolean = false,
    val hasHardwareVolume: Boolean = false,
    val hardwareVolumeMinDb256: Int = 0,
    val hardwareVolumeMaxDb256: Int = 0,
    val softwareVolumeBypassed: Boolean = true,
    val volumeStep: Int = 50,
    val maxVolumeSteps: Int = UsbDacManager.DEFAULT_VOLUME_STEPS,
    val isMuted: Boolean = false,
    val clockSyncMode: Int = UsbDacNative.SYNC_MODE_NONE,
    val feedbackLocked: Boolean = false,
    val clockDriftPpmX10: Int = 0,
    val underrunCount: Long = 0L,
    val stallCount: Long = 0L,
    val maxStallMs: Long = 0L,
    val dsdMode: Int = UsbDacNative.DSD_MODE_AUTO,
    val dsdGainCompensationDb: Float = 6.0f,
    val ditherEnabled: Boolean = true,
    val resamplerQuality: Int = UsbDacNative.RESAMPLER_QUALITY_HIGH,
    val warmUpMs: Int = UsbDacManager.DEFAULT_WARMUP_MS,
    val idleTimeoutSec: Int = UsbDacManager.DEFAULT_IDLE_TIMEOUT_SEC,
    val keepAliveAudioEnabled: Boolean = false,
    val errorMessage: String? = null,
)

// ═══ State Builder & Formatters ═══

/** Constructs an [AudioOutputUiState] projection from raw USB DAC engine state and source track specs. */
fun buildAudioOutputUiState(
    sourceSpecs: String,
    dac: UsbDacState,
    activeEqMode: EqMode = EqMode.GRAPHIC,
): AudioOutputUiState {
    val isDirectStreaming = dac.directEnabled &&
        ((dac.status == UsbDacStatus.STREAMING) || (dac.status == UsbDacStatus.PAUSED)) &&
        (dac.activeOutputMode != UsbDacNative.OUTPUT_MODE_INACTIVE)
    val flags = if (isDirectStreaming) dac.activeDspFlags else UsbDacNative.DSP_FLAG_NONE
    val swVolActive = (flags and UsbDacNative.DSP_FLAG_SW_VOLUME) != 0
    val swVolBypassed = dac.softwareVolumeBypassed && !swVolActive

    val userDspActive = (flags and USER_DSP_ACTIVE_MASK) != 0

    val routeMode = if (!isDirectStreaming) {
        AudioOutputRouteMode.ANDROID_DEFAULT
    } else {
        when (dac.activeOutputMode) {
            UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT -> {
                if (swVolBypassed && !userDspActive) AudioOutputRouteMode.PCM_BIT_PERFECT else AudioOutputRouteMode.PCM_DSP_FALLBACK
            }
            UsbDacNative.OUTPUT_MODE_NATIVE_DSD -> AudioOutputRouteMode.NATIVE_DSD
            UsbDacNative.OUTPUT_MODE_DOP -> AudioOutputRouteMode.DOP
            UsbDacNative.OUTPUT_MODE_PCM_DSP -> AudioOutputRouteMode.PCM_DSP_FALLBACK
            UsbDacNative.OUTPUT_MODE_DSD_TO_PCM -> AudioOutputRouteMode.DSD_TO_PCM_FALLBACK
            else -> AudioOutputRouteMode.ANDROID_DEFAULT
        }
    }

    val audioPathBadge = resolveAudioPathBadge(
        isDirectStreaming = isDirectStreaming,
        outputMode = dac.activeOutputMode,
        dspFlags = flags,
        swVolBypassed = swVolBypassed,
    )

    val activeStages = buildList {
        if (isDirectStreaming) {
            if (((flags and UsbDacNative.DSP_FLAG_DSD_TO_PCM) != 0) || (routeMode == AudioOutputRouteMode.DSD_TO_PCM_FALLBACK)) {
                add(ActiveDspStage.DSD_TO_PCM)
            }
            if ((flags and UsbDacNative.DSP_FLAG_RESAMPLER) != 0) add(ActiveDspStage.RESAMPLED)
            if ((flags and UsbDacNative.DSP_FLAG_CHANNEL_DOWNMIX) != 0) add(ActiveDspStage.DOWNMIXED)
            if ((flags and UsbDacNative.DSP_FLAG_CHANNEL_MONO_TO_STEREO) != 0) add(ActiveDspStage.MONO_TO_STEREO)
            if ((flags and UsbDacNative.DSP_FLAG_DITHER_TPDF) != 0) add(ActiveDspStage.DITHERED)
            if (swVolActive) add(ActiveDspStage.SW_VOLUME)
            if ((flags and UsbDacNative.DSP_FLAG_ZERO_PADDING) != 0) add(ActiveDspStage.ZERO_PADDED)
            if ((flags and UsbDacNative.DSP_FLAG_FLOAT_TO_PCM) != 0) add(ActiveDspStage.FLOAT_TO_PCM)
            if ((flags and UsbDacNative.DSP_FLAG_PEQ) != 0) add(ActiveDspStage.PEQ)
            if ((flags and UsbDacNative.DSP_FLAG_CROSSFEED) != 0) add(ActiveDspStage.CROSSFEED)
            if ((flags and UsbDacNative.DSP_FLAG_STEREO_TOOLS) != 0) add(ActiveDspStage.STEREO_TOOLS)
            if ((flags and UsbDacNative.DSP_FLAG_COMPRESSOR) != 0) add(ActiveDspStage.COMPRESSOR)
            if ((flags and UsbDacNative.DSP_FLAG_SURROUND) != 0) add(ActiveDspStage.SURROUND)
            if ((flags and UsbDacNative.DSP_FLAG_LIMITER) != 0) add(ActiveDspStage.LIMITER)
        }
    }

    val effectiveDsdClockHz = when (routeMode) {
        AudioOutputRouteMode.NATIVE_DSD -> when {
            dac.inputSampleRate >= DSD64_THRESHOLD_HZ -> dac.inputSampleRate
            (dac.activeSampleRate > 0) && (dac.activeBitDepth > 0) -> dac.activeSampleRate * dac.activeBitDepth
            else -> 0
        }
        AudioOutputRouteMode.DOP -> when {
            dac.inputSampleRate >= DSD64_THRESHOLD_HZ -> dac.inputSampleRate
            dac.activeSampleRate > 0 -> dac.activeSampleRate * 16
            else -> 0
        }
        else -> 0
    }

    val wireFormatLabel = if (!isDirectStreaming || (dac.activeSampleRate <= 0)) {
        ""
    } else {
        when (routeMode) {
            AudioOutputRouteMode.NATIVE_DSD -> {
                val mhzLabel = if (effectiveDsdClockHz > 0) formatMhzCompact(effectiveDsdClockHz) else formatKhzCompact(dac.activeSampleRate)
                "1-bit/$mhzLabel"
            }
            else -> {
                val rateStr = formatKhzCompact(dac.activeSampleRate)
                if (dac.activeBitDepth > 0) "${dac.activeBitDepth}-bit/$rateStr" else rateStr
            }
        }
    }

    val isBitExactRoute = (routeMode == AudioOutputRouteMode.PCM_BIT_PERFECT) ||
        (routeMode == AudioOutputRouteMode.NATIVE_DSD) ||
        (routeMode == AudioOutputRouteMode.DOP)

    return AudioOutputUiState(
        sourceSpecs = sourceSpecs,
        dacStatus = dac.status,
        directEnabled = dac.directEnabled,
        isDirectStreaming = isDirectStreaming,
        deviceName = dac.deviceName,
        vendorId = dac.vendorId,
        productId = dac.productId,
        uacVersionLabel = formatUacProtocolLabel(dac.uacVersion),
        supportedSampleRates = dac.supportedSampleRates,
        supportedBitDepths = dac.supportedBitDepths,
        maxSupportedChannels = dac.maxSupportedChannels,
        supportsNativeDsd = dac.supportsNativeDsd,
        supportsDop = dac.supportsDop,
        maxDsdRate = dac.maxDsdRate,
        wireSampleRate = dac.activeSampleRate,
        wireBitDepth = dac.activeBitDepth,
        wireChannels = dac.activeChannels,
        wireFormatLabel = wireFormatLabel,
        audioPathBadge = audioPathBadge,
        activeDspStages = activeStages,
        activeEqMode = activeEqMode,
        isBitExactRoute = isBitExactRoute,
        hasHardwareVolume = dac.hasHardwareVolume,
        hardwareVolumeMinDb256 = dac.hardwareVolumeMinDb256,
        hardwareVolumeMaxDb256 = dac.hardwareVolumeMaxDb256,
        softwareVolumeBypassed = swVolBypassed,
        volumeStep = dac.volumeStep,
        maxVolumeSteps = dac.maxVolumeSteps,
        isMuted = dac.isMuted,
        clockSyncMode = dac.clockSyncMode,
        feedbackLocked = dac.feedbackLocked,
        clockDriftPpmX10 = dac.clockDriftPpmX10,
        underrunCount = dac.underrunCount,
        stallCount = dac.stallCount,
        maxStallMs = dac.maxStallMs,
        dsdMode = dac.dsdMode,
        dsdGainCompensationDb = dac.dsdGainCompensationDb,
        ditherEnabled = dac.ditherEnabled,
        resamplerQuality = dac.resamplerQuality,
        warmUpMs = dac.warmUpMs,
        idleTimeoutSec = dac.idleTimeoutSec,
        keepAliveAudioEnabled = dac.keepAliveAudioEnabled,
        errorMessage = dac.errorMessage,
    )
}

/** Resolves the single strict-priority audio path badge for an active USB DAC stream. */
private fun resolveAudioPathBadge(
    isDirectStreaming: Boolean,
    outputMode: Int,
    dspFlags: Int,
    swVolBypassed: Boolean,
): String = when {
    !isDirectStreaming -> ""
    outputMode == UsbDacNative.OUTPUT_MODE_NATIVE_DSD -> BADGE_NATIVE_DSD
    outputMode == UsbDacNative.OUTPUT_MODE_DOP -> BADGE_DOP
    (outputMode == UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT) && swVolBypassed && ((dspFlags and USER_DSP_ACTIVE_MASK) == 0) -> BADGE_BIT_PERFECT
    ((dspFlags and UsbDacNative.DSP_FLAG_DSD_TO_PCM) != 0) || (outputMode == UsbDacNative.OUTPUT_MODE_DSD_TO_PCM) -> BADGE_DSD_TO_PCM
    (dspFlags and USER_DSP_ACTIVE_MASK) != 0 -> BADGE_HI_FI_DSP
    (dspFlags and UsbDacNative.DSP_FLAG_RESAMPLER) != 0 -> BADGE_RESAMPLED
    (dspFlags and UsbDacNative.DSP_FLAG_CHANNEL_DOWNMIX) != 0 -> BADGE_DOWNMIX
    (dspFlags and UsbDacNative.DSP_FLAG_DITHER_TPDF) != 0 -> BADGE_DITHERED
    else -> BADGE_DIRECT_PCM
}

private fun formatUacProtocolLabel(uacVersion: Int): String = when {
    uacVersion >= UsbDacNative.UAC_VERSION_3_0 -> "UAC 3.0"
    uacVersion >= UsbDacNative.UAC_VERSION_2_0 -> "UAC 2.0"
    uacVersion >= UsbDacNative.UAC_VERSION_1_0 -> "UAC 1.0"
    uacVersion > 0 -> String.format(Locale.US, "UAC 0x%04X", uacVersion)
    else -> ""
}

private fun formatKhzCompact(sampleRateHz: Int): String =
    AudioSpecsHelper.formatKhz(sampleRateHz)

private fun formatMhzCompact(sampleRateHz: Int): String =
    AudioSpecsHelper.formatMhz(sampleRateHz)
