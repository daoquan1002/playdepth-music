/** UsbDacAudioSink — Lean Media3 AudioSink router for direct USB DAC PCM/DSD playback and HAL fallback. */
@file:androidx.annotation.OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import android.media.AudioDeviceInfo
import android.os.Build
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.roundToLong

import com.quandot.musicplayer.core.bluetooth.BtCodecWarmUpEngine
import com.quandot.musicplayer.core.bluetooth.BtWarmUpAction
import com.quandot.musicplayer.core.bluetooth.PlayDepthBluetoothCodecManager
import com.quandot.musicplayer.core.bluetooth.model.BtSourceAudioFormat
import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.PDLog

// ═══ Constants ═══
private const val MICROS_PER_SECOND = 1_000_000L
private const val MILLIS_PER_SECOND = 1_000L
private const val HAL_HIRES_SAMPLE_RATE_THRESHOLD_HZ = 48_000
private const val HS_ISO_PIPELINE_LATENCY_US = 24_000L
private const val FS_ISO_PIPELINE_LATENCY_US = 80_000L
private const val UNDERRUN_REPORT_COOLDOWN_MS = 500L
private const val FALLBACK_REANCHOR_TIMEOUT_MS = 1_500L

private const val PCM_16_SCALE = 32_768.0f
private const val PCM_16_MIN = -32_768
private const val PCM_16_MAX = 32_767
private const val PCM_24_SCALE = 8_388_608.0f
private const val PCM_24_MIN = -8_388_608
private const val PCM_24_MAX = 8_388_607
private const val PCM_32_SCALE = 2_147_483_648.0
private const val PCM_32_MIN = Int.MIN_VALUE.toLong()
private const val PCM_32_MAX = Int.MAX_VALUE.toLong()
private const val INITIAL_FLOAT_CONVERT_BUFFER_BYTES = 16_384
private const val CONVERT_BUFFER_ALIGN_BYTES = 4_096

internal const val MIME_AUDIO_X_DSD = "audio/x-dsd"
internal const val MIME_AUDIO_DSF = "audio/dsf"
internal const val MIME_AUDIO_DFF = "audio/dff"
internal const val MIME_AUDIO_DSD_U8 = "audio/dsd-u8"
internal const val MIME_AUDIO_DSD_U32_BE = "audio/dsd-u32be"
internal const val MIME_AUDIO_X_DSD_U32_BE = "audio/x-dsd-u32be"
internal const val MIME_AUDIO_DSD_U32_LE = "audio/dsd-u32le"
internal const val MIME_AUDIO_X_DSD_U32_LE = "audio/x-dsd-u32le"

private const val FALLBACK_DSD_MAX_OUT_FRAMES = 2_048
private const val FALLBACK_DSD_STAGING_BYTES = 131_072
private const val TARGET_BUFFER_DURATION_MS = 2_500L
private const val MIN_BUFFER_DURATION_MS = 2_000L
private const val MAX_BUFFER_DURATION_MS = 3_000L
private val FALLBACK_DSD_PREFERRED_RATES = intArrayOf(88_200, 96_000, 44_100, 48_000, 176_400, 192_000)

// ═══ State & Contracts ═══
internal data class SourceFormatHint(
    val mediaId: String? = null,
    val sourceBitsPerSample: Int = 0,
    val isSourceLossless: Boolean = false,
    val isSourceFloat: Boolean = false,
)

internal data class InBandSourceFormat(
    val sampleRate: Int,
    val channelCount: Int,
    val hint: SourceFormatHint,
    val sourceLabel: String,
)

internal class SinkConfigureParams(
    val format: Format,
    val specifiedBufferSize: Int = 0,
    val outputChannels: IntArray? = null,
)

internal data class PendingUsbDirectConfig(
    val sinkConfig: SinkConfigureParams,
    val rawEncoding: Int,
    val targetEncoding: Int,
    val preferredBits: Int,
    val shouldRestoreFloat: Boolean,
    val encLabel: String,
    val fromInBandHint: Boolean = false,
) {
    val inputFormat: Format get() = sinkConfig.format
}

internal data class FallbackDsdPlan(
    val nativeDsdEncoding: Int,
    val pcmFormat: Format,
)

private data class CachedFallbackDsdPlan(
    val dsdRate: Int,
    val inputChannels: Int,
    val nativeEncoding: Int,
    val plan: FallbackDsdPlan?,
)

// ═══ Pure Format, Conversion & Clock Helpers ═══
internal fun parseFlacBitsPerSample(initData: List<ByteArray>): Int {
    for (csd in initData) {
        val offset = when {
            (csd.size >= 42) &&
                (csd[0] == 'f'.code.toByte()) &&
                (csd[1] == 'L'.code.toByte()) &&
                (csd[2] == 'a'.code.toByte()) &&
                (csd[3] == 'C'.code.toByte()) -> 8
            csd.size >= 34 -> 0
            else -> -1
        }
        if (offset < 0) continue
        val b12 = csd[offset + 12].toInt() and 0xFF
        val b13 = csd[offset + 13].toInt() and 0xFF
        val bps = (((b12 and 0x01) shl 4) or ((b13 ushr 4) and 0x0F)) + 1
        if (bps in 8..32) return bps
    }
    return 0
}

internal fun parseAlacBitsPerSample(initData: List<ByteArray>): Int {
    for (csd in initData) {
        if ((csd.size >= 28) &&
            (csd[0].toInt() == 0) && (csd[1].toInt() == 0) &&
            (csd[2].toInt() == 0) && (csd[3].toInt() == 0)
        ) {
            val bps = csd[9].toInt() and 0xFF
            if (bps in 8..32) return bps
        }
        if (csd.size >= 24) {
            val bps = csd[5].toInt() and 0xFF
            if (bps in 8..32) return bps
        }
    }
    return 0
}

internal fun bitsPerSampleFromPcmEncoding(pcmEncoding: Int): Int = when (pcmEncoding) {
    C.ENCODING_PCM_8BIT -> 8
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
    else -> 0
}

internal fun resolveFloatRestorationTarget(source: SourceFormatHint): Pair<Int, Int> {
    if (source.isSourceFloat) return UsbDacNative.ENCODING_PCM_FLOAT to 32
    if (!source.isSourceLossless) return UsbDacNative.ENCODING_PCM_FLOAT to 32
    return when {
        source.sourceBitsPerSample in 1..16 -> UsbDacNative.ENCODING_PCM_16BIT to 16
        source.sourceBitsPerSample in 17..24 -> UsbDacNative.ENCODING_PCM_24BIT to 24
        source.sourceBitsPerSample >= 32 -> UsbDacNative.ENCODING_PCM_32BIT to 32
        else -> UsbDacNative.ENCODING_PCM_FLOAT to 32
    }
}

internal fun bytesPerSampleForNativeEncoding(nativeEncoding: Int): Int = when (nativeEncoding) {
    UsbDacNative.ENCODING_PCM_16BIT -> 2
    UsbDacNative.ENCODING_PCM_24BIT -> 3
    UsbDacNative.ENCODING_PCM_32BIT, UsbDacNative.ENCODING_PCM_FLOAT -> 4
    UsbDacNative.ENCODING_DSD_U8 -> 1
    UsbDacNative.ENCODING_DSD_U32_BE, UsbDacNative.ENCODING_DSD_U32_LE -> 4
    else -> 2
}

internal fun mapPcmEncodingToNative(pcmEncoding: Int): Int = when (pcmEncoding) {
    C.ENCODING_PCM_16BIT -> UsbDacNative.ENCODING_PCM_16BIT
    C.ENCODING_PCM_24BIT -> UsbDacNative.ENCODING_PCM_24BIT
    C.ENCODING_PCM_32BIT -> UsbDacNative.ENCODING_PCM_32BIT
    C.ENCODING_PCM_FLOAT -> UsbDacNative.ENCODING_PCM_FLOAT
    else -> 0
}

internal fun mapDsdMimeToNative(mimeType: String?, codecs: String?): Int {
    val mime = mimeType?.lowercase() ?: return 0
    return when (mime) {
        MIME_AUDIO_DSD_U32_BE, MIME_AUDIO_X_DSD_U32_BE -> UsbDacNative.ENCODING_DSD_U32_BE
        MIME_AUDIO_DSD_U32_LE, MIME_AUDIO_X_DSD_U32_LE -> UsbDacNative.ENCODING_DSD_U32_LE
        MIME_AUDIO_DSD, MIME_AUDIO_X_DSD, MIME_AUDIO_DSF, MIME_AUDIO_DFF, MIME_AUDIO_DSD_U8 -> {
            val hint = codecs?.lowercase().orEmpty()
            when {
                hint.contains("u32be") -> UsbDacNative.ENCODING_DSD_U32_BE
                hint.contains("u32le") -> UsbDacNative.ENCODING_DSD_U32_LE
                else -> UsbDacNative.ENCODING_DSD_U8
            }
        }
        else -> 0
    }
}

internal fun isNativeDsdEncoding(nativeEncoding: Int): Boolean =
    (nativeEncoding == UsbDacNative.ENCODING_DSD_U8) ||
        (nativeEncoding == UsbDacNative.ENCODING_DSD_U32_BE) ||
        (nativeEncoding == UsbDacNative.ENCODING_DSD_U32_LE)

/**
 * Converts little-endian IEEE-754 float samples from [src] at [srcOffset] into little-endian integer
 * PCM in [dst], regardless of [src]'s ByteOrder flag (ExoPlayer PCM bytes are always LE).
 */
internal fun convertFloatLeToPcmKotlin(
    src: ByteBuffer,
    srcOffset: Int,
    sampleCount: Int,
    targetEncoding: Int,
    dst: ByteBuffer,
) {
    dst.clear()
    val isLittleEndian = src.order() == ByteOrder.LITTLE_ENDIAN
    var readPos = srcOffset
    when (targetEncoding) {
        UsbDacNative.ENCODING_PCM_16BIT -> repeat(sampleCount) {
            val c = clampFiniteUnitFloat(readFloatLittleEndian(src, readPos, isLittleEndian))
            readPos += 4
            dst.putShort((c * PCM_16_SCALE).roundToInt().coerceIn(PCM_16_MIN, PCM_16_MAX).toShort())
        }
        UsbDacNative.ENCODING_PCM_24BIT -> repeat(sampleCount) {
            val c = clampFiniteUnitFloat(readFloatLittleEndian(src, readPos, isLittleEndian))
            readPos += 4
            val s24 = (c * PCM_24_SCALE).roundToInt().coerceIn(PCM_24_MIN, PCM_24_MAX)
            dst.put((s24 and 0xFF).toByte())
            dst.put(((s24 ushr 8) and 0xFF).toByte())
            dst.put(((s24 ushr 16) and 0xFF).toByte())
        }
        UsbDacNative.ENCODING_PCM_32BIT -> repeat(sampleCount) {
            val c = clampFiniteUnitFloat(readFloatLittleEndian(src, readPos, isLittleEndian))
            readPos += 4
            val s32 = (c.toDouble() * PCM_32_SCALE).roundToLong().coerceIn(PCM_32_MIN, PCM_32_MAX).toInt()
            dst.putInt(s32)
        }
    }
    dst.flip()
}

internal fun computeAsyncReopenAnchorPtsUs(
    lastReportedPositionUs: Long,
    estimatedPipelineLatencyUs: Long,
): Long = (lastReportedPositionUs + estimatedPipelineLatencyUs.coerceAtLeast(0L)).coerceAtLeast(0L)

internal fun computeUsbDirectPositionUs(
    startPresentationTimeUs: Long,
    baseFramesWritten: Long,
    framesWrittenNow: Long,
    wireSampleRate: Int,
    estimatedPipelineLatencyUs: Long,
    drainRemainingMs: Long?,
    sourceEndedAndDrained: Boolean,
    lastReportedPositionUs: Long,
): Long {
    if ((startPresentationTimeUs == C.TIME_UNSET) || (wireSampleRate <= 0)) {
        return AudioSink.CURRENT_POSITION_NOT_SET
    }
    val signedWireFrames = framesWrittenNow - baseFramesWritten
    val submittedUs = (signedWireFrames * MICROS_PER_SECOND) / wireSampleRate
    val effectiveLatencyUs = when {
        sourceEndedAndDrained -> 0L
        drainRemainingMs != null ->
            (drainRemainingMs.coerceAtLeast(0L) * MILLIS_PER_SECOND).coerceAtMost(estimatedPipelineLatencyUs)
        else -> estimatedPipelineLatencyUs
    }
    val candidateUs = (startPresentationTimeUs + (submittedUs - effectiveLatencyUs)).coerceAtLeast(0L)
    return if (lastReportedPositionUs != C.TIME_UNSET) {
        maxOf(lastReportedPositionUs, candidateUs)
    } else {
        candidateUs
    }
}

internal fun computeTargetBufferBytes(
    sampleRate: Int,
    channels: Int,
    isDsd: Boolean,
    pcmEncoding: Int,
    targetDurationMs: Long = TARGET_BUFFER_DURATION_MS,
): Int {
    val clampedMs = targetDurationMs.coerceIn(MIN_BUFFER_DURATION_MS, MAX_BUFFER_DURATION_MS)
    val safeCh = channels.coerceAtLeast(1)
    val safeRate = sampleRate.coerceAtLeast(1)
    if (isDsd) {
        val dsdByteRate = (safeRate.toLong() * safeCh.toLong()) / 8L
        val rawBytes = (dsdByteRate * clampedMs) / MILLIS_PER_SECOND
        val align = (safeCh * 4).toLong()
        val aligned = (((rawBytes + align) - 1L) / align) * align
        return aligned.coerceIn(align, Int.MAX_VALUE.toLong()).toInt()
    }
    val bytesPerSample = when (pcmEncoding) {
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
        else -> 2
    }
    val frameBytes = (safeCh * bytesPerSample).toLong()
    val rawBytes = ((safeRate.toLong() * frameBytes) * clampedMs) / MILLIS_PER_SECOND
    val aligned = (((rawBytes + frameBytes) - 1L) / frameBytes) * frameBytes
    return aligned.coerceIn(frameBytes, Int.MAX_VALUE.toLong()).toInt()
}

internal fun formatDirectModeHeader(outputMode: Int): String = when (outputMode) {
    UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT -> "USB_DAC_DIRECT (Bit-Perfect)"
    UsbDacNative.OUTPUT_MODE_PCM_DSP -> "USB_DAC_DIRECT (DSP)"
    UsbDacNative.OUTPUT_MODE_DOP -> "USB_DAC_DIRECT (DoP)"
    UsbDacNative.OUTPUT_MODE_NATIVE_DSD -> "USB_DAC_DIRECT (Native DSD)"
    UsbDacNative.OUTPUT_MODE_DSD_TO_PCM -> "USB_DAC_DIRECT (DSD->PCM FIR)"
    else -> "USB_DAC_DIRECT"
}

internal fun formatDspFlagsDetail(flags: Int): String {
    if (flags == UsbDacNative.DSP_FLAG_NONE) return ""
    val parts = ArrayList<String>(6)
    if ((flags and UsbDacNative.DSP_FLAG_DSD_TO_PCM) != 0) parts.add("DSD->PCM")
    if ((flags and UsbDacNative.DSP_FLAG_DOP_PACKING) != 0) parts.add("DoP")
    if ((flags and UsbDacNative.DSP_FLAG_RESAMPLER) != 0) parts.add("SRC64")
    if ((flags and UsbDacNative.DSP_FLAG_CHANNEL_DOWNMIX) != 0) parts.add("Downmix")
    if ((flags and UsbDacNative.DSP_FLAG_CHANNEL_MONO_TO_STEREO) != 0) parts.add("Mono->2.0")
    if ((flags and UsbDacNative.DSP_FLAG_SW_VOLUME) != 0) parts.add("SWVol64")
    if ((flags and UsbDacNative.DSP_FLAG_DITHER_TPDF) != 0) parts.add("TPDF")
    if ((flags and UsbDacNative.DSP_FLAG_ZERO_PADDING) != 0) parts.add("ZeroPad")
    if ((flags and UsbDacNative.DSP_FLAG_FLOAT_TO_PCM) != 0) parts.add("Float->PCM")
    if ((flags and UsbDacNative.DSP_FLAG_PEQ) != 0) parts.add("PEQ")
    if ((flags and UsbDacNative.DSP_FLAG_CROSSFEED) != 0) parts.add("Crossfeed")
    if ((flags and UsbDacNative.DSP_FLAG_STEREO_TOOLS) != 0) parts.add("StereoTools")
    if ((flags and UsbDacNative.DSP_FLAG_LIMITER) != 0) parts.add("Limiter")
    if ((flags and UsbDacNative.DSP_FLAG_COMPRESSOR) != 0) parts.add("Compressor")
    if ((flags and UsbDacNative.DSP_FLAG_SURROUND) != 0) parts.add("Surround")
    return if (parts.isEmpty()) "" else ", dsp=${parts.joinToString("+")}"
}

private fun readFloatLittleEndian(src: ByteBuffer, offset: Int, isLittleEndian: Boolean): Float {
    if (isLittleEndian) return src.getFloat(offset)
    val bits = (src[offset].toInt() and 0xFF) or
        ((src[offset + 1].toInt() and 0xFF) shl 8) or
        ((src[offset + 2].toInt() and 0xFF) shl 16) or
        ((src[offset + 3].toInt() and 0xFF) shl 24)
    return Float.fromBits(bits)
}

private fun clampFiniteUnitFloat(sample: Float): Float = when {
    sample >= 1.0f -> 1.0f
    sample <= -1.0f -> -1.0f
    sample.isNaN() -> 0.0f
    else -> sample
}

private fun pcmEncodingName(pcmEncoding: Int): String = when (pcmEncoding) {
    C.ENCODING_PCM_16BIT -> "PCM_16BIT"
    C.ENCODING_PCM_24BIT -> "PCM_24BIT"
    C.ENCODING_PCM_32BIT -> "PCM_32BIT"
    C.ENCODING_PCM_FLOAT -> "PCM_FLOAT"
    else -> "ENC($pcmEncoding)"
}

private fun inputEncodingName(format: Format, nativeEncoding: Int): String = when (nativeEncoding) {
    UsbDacNative.ENCODING_PCM_16BIT -> "PCM_16BIT"
    UsbDacNative.ENCODING_PCM_24BIT -> "PCM_24BIT"
    UsbDacNative.ENCODING_PCM_32BIT -> "PCM_32BIT"
    UsbDacNative.ENCODING_PCM_FLOAT -> "PCM_FLOAT"
    UsbDacNative.ENCODING_DSD_U8 -> "DSD_U8"
    UsbDacNative.ENCODING_DSD_U32_BE -> "DSD_U32_BE"
    UsbDacNative.ENCODING_DSD_U32_LE -> "DSD_U32_LE"
    else -> pcmEncodingName(format.pcmEncoding)
}

private fun preferredBitDepthForFormat(format: Format, nativeEncoding: Int): Int = when (nativeEncoding) {
    UsbDacNative.ENCODING_PCM_16BIT -> 16
    UsbDacNative.ENCODING_PCM_24BIT -> 24
    UsbDacNative.ENCODING_PCM_32BIT,
    UsbDacNative.ENCODING_PCM_FLOAT,
    UsbDacNative.ENCODING_DSD_U8,
    UsbDacNative.ENCODING_DSD_U32_BE,
    UsbDacNative.ENCODING_DSD_U32_LE,
    -> 32
    else -> when (format.pcmEncoding) {
        C.ENCODING_PCM_16BIT -> 16
        C.ENCODING_PCM_24BIT -> 24
        else -> 32
    }
}

// ═══ AudioSink Router ═══
@UnstableApi
class UsbDacAudioSink(
    internal val fallbackSink: AudioSink,
) : AudioSink {

    // ═══ Callbacks & Shared Flags ═══
    @Volatile
    private var listener: AudioSink.Listener? = null

    @Volatile
    var onWarmUpCompleted: (() -> Unit)? = null

    @Volatile
    var onUsbDacUnpluggedDuringPlayback: (() -> Unit)? = null

    @Volatile
    var onStreamBufferDiscarded: ((anchorPosMs: Long?, reason: String) -> Unit)? = null

    @Volatile
    var pauseOnUsbUnplug: Boolean = true

    @Volatile
    internal var suppressFallbackUntilNextPlay: Boolean = false

    @Volatile
    internal var suppressDirectSwitchForSafetyPause: Boolean = false

    @Volatile
    internal var unplugEventGeneration: Long = 0L

    internal val btWarmUp = BtCodecWarmUpEngine()

    // ═══ Routing & USB Direct State ═══
    @Volatile
    private var usingUsbDirect = false

    @Volatile
    private var playing = false

    @Volatile
    private var fallbackConfigured = false

    @Volatile
    private var pendingUsbDirectReset = false

    @Volatile
    private var pendingFallbackReanchor = false

    @Volatile
    private var frozenFallbackReanchorPosUs = C.TIME_UNSET

    private var pendingFallbackReanchorDeadlineMs = 0L

    @Volatile
    private var sourceFormatHint = SourceFormatHint()

    @Volatile
    private var nextSourceFormatHint: SourceFormatHint? = null

    @Volatile
    private var inBandSourceFormat: InBandSourceFormat? = null

    @Volatile
    private var configuredFromInBandHint = false

    @Volatile
    private var pendingSourceReconfigure = false

    @Volatile
    private var lastConfiguredFormat: Format? = null

    @Volatile
    private var lastAudioSinkConfig: SinkConfigureParams? = null

    @Volatile
    private var activeNativeEncoding = UsbDacNative.ENCODING_PCM_16BIT

    @Volatile
    private var activePreferredBitDepth = 16

    @Volatile
    private var outputStreamOffsetUs = C.TIME_UNSET

    private var activeWireSampleRate = 0
    private var activeWireBitDepth = 0
    private var activeWireSubslotSize = 0
    private var activeWireChannels = 2
    private var activeOutputMode = UsbDacNative.OUTPUT_MODE_INACTIVE
    private var activeStreamGeneration = 0L
    private var activeInputSampleRate = 0
    private var activeInputChannels = 2
    private var activeInputPcmFrameSize = 0
    private var activeOutputPcmFrameSize = 0
    private var restoringFromFloat = false
    private var estimatedPipelineLatencyUs = HS_ISO_PIPELINE_LATENCY_US

    private var startPresentationTimeUs = C.TIME_UNSET
    private var lastReportedPositionUs = C.TIME_UNSET
    private var baseFramesWritten = 0L
    private var pendingDiscontinuitySync = false
    private var pendingUsbConfig: PendingUsbDirectConfig? = null
    private var pendingDrainCompleteRealtimeMs = 0L
    private var eosDrainCompleteRealtimeMs = 0L
    private var wasWarmingUp = false
    private var handledEndOfStream = false
    private var loggedEndOfStream = false
    private var lastFeedRealtimeMs = 0L
    private var lastUnderrunReportMs = 0L
    private var lastObservedUnderrunCount = 0L

    // ═══ Fallback, DSP & Staging Buffers ═══
    private var playbackParameters = PlaybackParameters.DEFAULT
    private var audioAttributes = AudioAttributes.DEFAULT
    private var skipSilenceEnabled = false
    private var lastVolume = 1.0f

    private var directStagingBuffer: ByteBuffer? = null
    private var floatConvertBuffer: ByteBuffer? = null
    private var floatConvertPendingOffset = 0
    private var floatConvertPendingBytes = 0

    @Volatile
    private var fallbackDsdActive = false

    @Volatile
    private var cachedFallbackDsdPlan: CachedFallbackDsdPlan? = null

    private var fallbackDsdInputEncoding = 0
    private var fallbackDsdOutputSampleRate = 0
    private var fallbackDsdOutputFrameBytes = 0
    private var fallbackDsdOutputFormat: Format? = null
    private var fallbackDsdStagingBuffer: ByteBuffer? = null
    private var fallbackDsdOutBuffer: ByteBuffer? = null
    private var fallbackDsdOutPtsUs = C.TIME_UNSET
    private var lastFallbackDsdInputPtsUs = C.TIME_UNSET
    private var fallbackDsdNextPtsUs = C.TIME_UNSET

    private var halDspConfiguredRate = 0
    private var halDspConfiguredChannels = 0
    private var halDspSrcStagingBuffer: ByteBuffer? = null
    private var halDspOutBuffer: ByteBuffer? = null
    private var halDspOutPtsUs = C.TIME_UNSET
    internal var fallbackSinkHeldBuffer: ByteBuffer? = null

    private var btWarmUpSilenceBuffer: ByteBuffer? = null
    private var btWarmUpActiveSourceKey = ""
    private var btWarmUpSilencePtsUs = 0L
    private var btWarmUpRouteExitReported = false
    private var btWarmUpRouteExitDeadlineMs = 0L

    private val routingListener: () -> Unit = {
        cachedFallbackDsdPlan = null
        listener?.onAudioCapabilitiesChanged()
    }

    init {
        UsbDacManager.addRoutingListener(routingListener)
    }

    // ═══ Source Format & Control Hooks ═══
    fun onDecoderInputFormat(format: Format) {
        val parsed = parseDecoderInputFormat(format)
        inBandSourceFormat = parsed
        if (parsed == null) {
            configuredFromInBandHint = false
            return
        }
        PDLog.d(PDLog.USB_DAC, "SINK_INBAND_FMT") {
            "src=${parsed.sourceLabel} rate=${parsed.sampleRate} ch=${parsed.channelCount} " +
                "bits=${parsed.hint.sourceBitsPerSample} lossless=${parsed.hint.isSourceLossless} " +
                "float=${parsed.hint.isSourceFloat}"
        }
    }

    fun setSourceAudioFormat(
        sourceBitsPerSample: Int,
        isSourceLossless: Boolean,
        isSourceFloat: Boolean,
        mediaId: String? = null,
    ) {
        val next = SourceFormatHint(
            mediaId = mediaId,
            sourceBitsPerSample = sourceBitsPerSample,
            isSourceLossless = isSourceLossless,
            isSourceFloat = isSourceFloat,
        )
        sourceFormatHint = next
        if ((mediaId != null) && (nextSourceFormatHint?.mediaId == mediaId)) {
            nextSourceFormatHint = null
        }
        if (configuredFromInBandHint && (inBandSourceFormat != null)) return
        val fmt = lastConfiguredFormat
        if (usingUsbDirect && (fmt != null) && (mapToNativeEncoding(fmt) == UsbDacNative.ENCODING_PCM_FLOAT)) {
            val (desiredEnc, desiredBits) = resolveFloatRestorationTarget(next)
            if ((desiredEnc != activeNativeEncoding) || (desiredBits != activePreferredBitDepth)) {
                pendingSourceReconfigure = true
            }
        }
    }

    fun setNextSourceAudioFormat(
        mediaId: String?,
        sourceBitsPerSample: Int,
        isSourceLossless: Boolean,
        isSourceFloat: Boolean,
    ) {
        nextSourceFormatHint = SourceFormatHint(
            mediaId = mediaId,
            sourceBitsPerSample = sourceBitsPerSample,
            isSourceLossless = isSourceLossless,
            isSourceFloat = isSourceFloat,
        )
    }

    fun clearNextSourceAudioFormat() {
        nextSourceFormatHint = null
    }

    fun resetSourceAudioFormat() {
        sourceFormatHint = SourceFormatHint()
        nextSourceFormatHint = null
        inBandSourceFormat = null
        configuredFromInBandHint = false
        pendingSourceReconfigure = false
    }

    /**
     * Releases the hot-unplug speaker suppression latch as soon as playback is explicitly resumed,
     * preventing a deadlock when ExoPlayer sits in `STATE_BUFFERING`.
     */
    fun releaseUnplugSuppression() {
        unplugEventGeneration += 1L
        suppressFallbackUntilNextPlay = false
    }

    fun armDirectAttachSafetyPause() {
        suppressDirectSwitchForSafetyPause = true
    }

    fun clearDirectAttachSafetyPause() {
        suppressDirectSwitchForSafetyPause = false
    }

    fun triggerSinkCapabilitiesRefresh() {
        cachedFallbackDsdPlan = null
        listener?.onAudioCapabilitiesChanged()
    }

    internal fun abortBtWarmUpOnRouteExit() {
        if (!btWarmUp.isWarmingUp) return
        PDLog.i(PDLog.BLUETOOTH, "BT_WARMUP_ABORT_ROUTE_EXIT")
        resetBtWarmUpState()
        resetHalDspBuffers(clearPendingBuffers = true)
        fallbackSink.flush()
    }

    fun isBitPerfectOrDsdActive(): Boolean =
        usingUsbDirect || fallbackDsdActive || UsbDacManager.isDirectReady()

    fun resetForUsbDirectSwitch() {
        PDLog.i(PDLog.USB_DAC, "SINK_RESET_DIRECT_SWITCH", "wasUsbDirect=$usingUsbDirect")
        suppressDirectSwitchForSafetyPause = false
        pendingUsbDirectReset = true
    }

    fun getBufferSizeInBytes(format: Format, targetDurationMs: Long = TARGET_BUFFER_DURATION_MS): Int {
        if (usingUsbDirect && (activeWireSampleRate > 0) && (activeWireChannels > 0)) {
            val clampedMs = targetDurationMs.coerceIn(MIN_BUFFER_DURATION_MS, MAX_BUFFER_DURATION_MS)
            val wireSubslot = activeWireSubslotSize.takeIf { it > 0 }
                ?: ((activeWireBitDepth.coerceAtLeast(16) + 7) / 8)
            val frameBytes = (activeWireChannels * wireSubslot).toLong()
            val rawBytes = ((activeWireSampleRate.toLong() * frameBytes) * clampedMs) / MILLIS_PER_SECOND
            val aligned = (((rawBytes + frameBytes) - 1L) / frameBytes) * frameBytes
            return aligned.coerceIn(frameBytes, Int.MAX_VALUE.toLong()).toInt()
        }
        return computeTargetBufferBytes(
            sampleRate = format.sampleRate,
            channels = format.channelCount,
            isDsd = !isRawPcmFormat(format) && isDsdFormat(format),
            pcmEncoding = format.pcmEncoding,
            targetDurationMs = targetDurationMs,
        )
    }

    // ═══ AudioSink Capability & Configuration ═══
    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
        fallbackSink.setListener(listener)
    }

    override fun setPlayerId(playerId: PlayerId?) {
        fallbackSink.setPlayerId(playerId)
    }

    override fun setClock(clock: Clock) {
        fallbackSink.setClock(clock)
    }

    override fun setAudioSessionId(audioSessionId: Int) {
        fallbackSink.setAudioSessionId(audioSessionId)
    }

    override fun enableTunnelingV21() {
        if (!usingUsbDirect) fallbackSink.enableTunnelingV21()
    }

    override fun disableTunneling() {
        fallbackSink.disableTunneling()
    }

    override fun supportsFormat(format: Format): Boolean {
        UsbDacManager.awaitInitialized()
        if (isRawPcmFormat(format)) {
            return canHandleUsbDirectPcm(format) || fallbackSink.supportsFormat(format)
        }
        return canHandleUsbDirectDsd(format) || canHandleFallbackDsd(format) || fallbackSink.supportsFormat(format)
    }

    override fun getFormatSupport(format: Format): Int {
        UsbDacManager.awaitInitialized()
        if (isRawPcmFormat(format)) {
            return if (canHandleUsbDirectPcm(format)) {
                AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            } else {
                fallbackSink.getFormatSupport(format)
            }
        }
        return if (canHandleUsbDirectDsd(format) || canHandleFallbackDsd(format)) {
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        } else {
            fallbackSink.getFormatSupport(format)
        }
    }

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport {
        UsbDacManager.awaitInitialized()
        AudiophileDspManager.awaitInitialized()
        if (UsbDacManager.isDirectReady() || AudiophileDspManager.isProcessingActive()) {
            return AudioOffloadSupport.DEFAULT_UNSUPPORTED
        }
        if (!isRawPcmFormat(format) && isDsdFormat(format)) {
            return AudioOffloadSupport.DEFAULT_UNSUPPORTED
        }
        return fallbackSink.getFormatOffloadSupport(format)
    }

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        UsbDacManager.awaitInitialized()
        AudiophileDspManager.awaitInitialized()
        val config = SinkConfigureParams(inputFormat, specifiedBufferSize, outputChannels)
        loggedEndOfStream = false
        lastConfiguredFormat = inputFormat
        lastAudioSinkConfig = config

        if (canHandleUsbDirect(inputFormat)) {
            suppressFallbackUntilNextPlay = false
            val directConfig = buildPendingUsbDirectConfig(config)
            val wireFrameBytes = (activeWireChannels * activeWireSubslotSize).coerceAtLeast(1)
            val pendingRingBytes = if (usingUsbDirect) UsbDacNative.nativeGetRingBufferAvailableBytes() else 0
            val sameStream = usingUsbDirect &&
                (inputFormat.sampleRate == activeInputSampleRate) &&
                (inputFormat.channelCount == activeInputChannels) &&
                (directConfig.preferredBits == activePreferredBitDepth) &&
                (directConfig.targetEncoding == activeNativeEncoding)

            if (usingUsbDirect && playing && !sameStream && (pendingRingBytes >= wireFrameBytes)) {
                pendingUsbConfig = directConfig
                pendingDrainCompleteRealtimeMs = 0L
                UsbDacNative.nativeSetEndOfStream(eos = true)
                PDLog.i(
                    PDLog.USB_DAC,
                    "SINK_DEFER_SWITCH",
                    "tailB=$pendingRingBytes nextMime=${inputFormat.sampleMimeType} " +
                        "rate=${inputFormat.sampleRate} ch=${inputFormat.channelCount} " +
                        "enc=${directConfig.encLabel} prefBits=${directConfig.preferredBits}",
                )
                return
            }

            pendingUsbConfig = null
            pendingDrainCompleteRealtimeMs = 0L
            eosDrainCompleteRealtimeMs = 0L
            if (applyUsbDirectConfig(directConfig)) return
        }

        pendingUsbConfig = null
        pendingDrainCompleteRealtimeMs = 0L
        eosDrainCompleteRealtimeMs = 0L
        pendingDiscontinuitySync = false
        wasWarmingUp = false

        val wasUsingUsbDirect = usingUsbDirect
        val savedUsbPosUs = if (wasUsingUsbDirect) lastReportedPositionUs else C.TIME_UNSET
        val isHotUnplug = wasUsingUsbDirect &&
            UsbDacManager.state.value.directEnabled &&
            !UsbDacManager.isDirectReady()
        if (wasUsingUsbDirect) {
            UsbDacManager.closeStream()
            clearUsbDirectState(clearPerfHint = false, resetClock = true)
        }

        if (isHotUnplug && pauseOnUsbUnplug) {
            handleUsbUnplugPause(savedUsbPosUs, phase = "configure", sourceTag = "usb_host", discardReason = "usb_unplug_configure")
            UsbDacManager.setHalHiResPerfHint(active = false)
            return
        }
        if (wasUsingUsbDirect && (savedUsbPosUs != C.TIME_UNSET)) {
            val reason = if (isHotUnplug) "usb_unplug_continue_configure" else "usb_fallback_configure"
            armFallbackReanchor(savedUsbPosUs, reason)
        }
        if (suppressFallbackUntilNextPlay && !playing) {
            fallbackConfigured = false
            UsbDacManager.setHalHiResPerfHint(active = false)
            return
        }
        if (wasUsingUsbDirect) resetFallbackForRouteSwitch()

        val fallbackConfig = if (wasUsingUsbDirect) stripBufferSizeOverride(config) else config
        configureFallbackSink(fallbackConfig, describeFallbackReason(inputFormat))
        val effectiveRate = if (fallbackDsdActive) fallbackDsdOutputSampleRate else inputFormat.sampleRate
        if (effectiveRate <= HAL_HIRES_SAMPLE_RATE_THRESHOLD_HZ) {
            UsbDacManager.setHalHiResPerfHint(active = false)
        }
    }

    // ═══ Transport & Audio Buffer Handling ═══
    override fun play() {
        val resumingFromUnplug = suppressFallbackUntilNextPlay
        playing = true
        suppressFallbackUntilNextPlay = false
        suppressDirectSwitchForSafetyPause = false
        if (resumingFromUnplug) unplugEventGeneration += 1L

        var clearedStaleUsbDirect = false
        if (usingUsbDirect &&
            (!UsbDacManager.isDirectReady() || (UsbDacNative.nativeGetActiveSampleRate() <= 0))
        ) {
            val savedUsbPosUs = lastReportedPositionUs
            clearUsbDirectState(clearPerfHint = true, resetClock = true)
            resetFallbackForRouteSwitch()
            clearedStaleUsbDirect = true
            if (savedUsbPosUs != C.TIME_UNSET) {
                val reason = if (UsbDacManager.isDirectReady()) "usb_standby_expired" else "usb_stale_play"
                armFallbackReanchor(savedUsbPosUs, reason)
            }
        }

        val startedBySwitch = switchToUsbDirectIfNeeded()
        if (usingUsbDirect) {
            if (!startedBySwitch) {
                UsbDacManager.setHalHiResPerfHint(active = false)
                applyPlaybackThreadHighPerf(enabled = true)
                UsbDacNative.nativeSetWarmUpMs(UsbDacManager.getWarmUpMs())
                UsbDacNative.nativeSetPaused(paused = false)
                wasWarmingUp = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeIsWarmingUp()
                UsbDacManager.setStreaming(streaming = true)
                lastFeedRealtimeMs = SystemClock.elapsedRealtime()
            }
            AudioReactiveAnalyzer.updatePlaybackState(isPlaying = true, isUsbDirect = true)
            return
        }

        if ((lastConfiguredFormat == null) && UsbDacManager.isDirectReady()) {
            AudioReactiveAnalyzer.updatePlaybackState(isPlaying = false, isUsbDirect = false)
            return
        }
        applyPlaybackThreadHighPerf(enabled = false)
        val resetBufferOverride = resumingFromUnplug || clearedStaleUsbDirect || !fallbackConfigured
        ensureFallbackConfigured(resetBufferSizeOverride = resetBufferOverride)
        UsbDacManager.setHalHiResPerfHint(active = false)
        fallbackSink.play()
        AudioReactiveAnalyzer.updatePlaybackState(isPlaying = true, isUsbDirect = false)
    }

    override fun pause() {
        playing = false
        UsbDacManager.setHalHiResPerfHint(active = false)
        if (usingUsbDirect) {
            wasWarmingUp = false
            UsbDacNative.nativeSetWarmUpMs(UsbDacManager.getWarmUpMs())
            UsbDacNative.nativeSetPaused(paused = true)
            UsbDacManager.setStreaming(streaming = false)
            applyPlaybackThreadHighPerf(enabled = false)
        } else {
            fallbackSink.pause()
        }
        AudioReactiveAnalyzer.updatePlaybackState(isPlaying = false, isUsbDirect = usingUsbDirect)
    }

    override fun handleDiscontinuity() {
        if (usingUsbDirect) {
            pendingDiscontinuitySync = true
        } else {
            resetFallbackDsdBuffers()
            resetHalDspBuffers(clearPendingBuffers = true)
            fallbackSink.handleDiscontinuity()
        }
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        if (pendingFallbackReanchor) {
            if (SystemClock.elapsedRealtime() < pendingFallbackReanchorDeadlineMs) return false
            clearFallbackReanchor()
        }

        switchToUsbDirectIfNeeded()
        if (!usingUsbDirect) {
            return handleFallbackBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }

        val nativeDisconnected = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeIsDeviceDisconnected()
        if (nativeDisconnected ||
            !UsbDacManager.isDirectReady(checkNativeDisconnect = false) ||
            (UsbDacNative.nativeGetActiveSampleRate() <= 0)
        ) {
            return handleUsbDirectRouteLostInBuffer(
                nativeDisconnected = nativeDisconnected,
                buffer = buffer,
                presentationTimeUs = presentationTimeUs,
                encodedAccessUnitCount = encodedAccessUnitCount,
            )
        }

        syncIfStreamReopenedAsync()

        val deferred = pendingUsbConfig
        if (deferred != null) {
            val ready = advanceDeferredUsbConfig(deferred, buffer, presentationTimeUs, encodedAccessUnitCount)
            if (ready != null) return ready
        }

        if (pendingSourceReconfigure) {
            pendingSourceReconfigure = false
            val fmt = lastConfiguredFormat
            if ((fmt != null) && canHandleUsbDirect(fmt)) {
                val savedLastPosUs = lastReportedPositionUs
                val wasPlaying = playing
                val savedConfig = lastAudioSinkConfig ?: SinkConfigureParams(fmt)
                configure(savedConfig.format, savedConfig.specifiedBufferSize, savedConfig.outputChannels)
                if (pendingUsbConfig != null) return false
                if (!usingUsbDirect) {
                    if (pendingFallbackReanchor) return false
                    return handleFallbackBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
                }
                lastReportedPositionUs = savedLastPosUs
                if (wasPlaying) {
                    UsbDacNative.nativeSetPaused(paused = false)
                    wasWarmingUp = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeIsWarmingUp()
                    UsbDacManager.setStreaming(streaming = true)
                }
            }
        }

        anchorUsbDirectClockIfNeeded(presentationTimeUs)
        maybeReportUnderrun()
        return writeBufferToUsbDirect(buffer)
    }

    override fun playToEndOfStream() {
        if (usingUsbDirect) {
            if (!handledEndOfStream) {
                PDLog.d(PDLog.USB_DAC, "SINK_EOS_START") {
                    "frames=${UsbDacNative.nativeGetFramesWritten()} ringAvailB=${UsbDacNative.nativeGetRingBufferAvailableBytes()}"
                }
            }
            handledEndOfStream = true
            UsbDacNative.nativeSetEndOfStream(eos = true)
        } else {
            fallbackSink.playToEndOfStream()
        }
    }

    override fun isEnded(): Boolean {
        if (usingUsbDirect) {
            val ended = handledEndOfStream && !hasPendingData()
            if (ended && !loggedEndOfStream) {
                loggedEndOfStream = true
                PDLog.d(PDLog.USB_DAC, "SINK_EOS_DONE") {
                    "frames=${UsbDacNative.nativeGetFramesWritten()} posUs=${getCurrentPositionUs(sourceEnded = true)}"
                }
            }
            return ended
        }
        return fallbackConfigured &&
            !btWarmUp.isWarmingUp &&
            (fallbackSinkHeldBuffer?.hasRemaining() != true) &&
            (fallbackDsdOutBuffer?.hasRemaining() != true) &&
            (halDspOutBuffer?.hasRemaining() != true) &&
            fallbackSink.isEnded
    }

    override fun hasPendingData(): Boolean {
        if (usingUsbDirect) {
            if (restoringFromFloat && (floatConvertPendingBytes > 0)) return true
            val wireFrameBytes = (activeWireChannels * activeWireSubslotSize).coerceAtLeast(1)
            if (UsbDacNative.nativeGetRingBufferAvailableBytes() >= wireFrameBytes) {
                eosDrainCompleteRealtimeMs = 0L
                return true
            }
            if (pendingUsbConfig != null) {
                if ((pendingDrainCompleteRealtimeMs > 0L) &&
                    (SystemClock.elapsedRealtime() < pendingDrainCompleteRealtimeMs)
                ) {
                    return true
                }
                if (handledEndOfStream) {
                    pendingUsbConfig = null
                    pendingDrainCompleteRealtimeMs = 0L
                }
            }
            if (handledEndOfStream && playing) {
                val nowMs = SystemClock.elapsedRealtime()
                if (eosDrainCompleteRealtimeMs == 0L) {
                    refreshPipelineLatencyUs()
                    val pipeMs = (estimatedPipelineLatencyUs / MILLIS_PER_SECOND).coerceIn(20L, 100L)
                    eosDrainCompleteRealtimeMs = nowMs + pipeMs
                    return true
                }
                if (nowMs < eosDrainCompleteRealtimeMs) return true
            }
            return false
        }
        return fallbackConfigured &&
            (btWarmUp.isWarmingUp ||
                (fallbackSinkHeldBuffer?.hasRemaining() == true) ||
                (fallbackDsdOutBuffer?.hasRemaining() == true) ||
                (halDspOutBuffer?.hasRemaining() == true) ||
                fallbackSink.hasPendingData())
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (pendingFallbackReanchor && (frozenFallbackReanchorPosUs != C.TIME_UNSET)) {
            return frozenFallbackReanchorPosUs
        }
        if (!usingUsbDirect) {
            if (!fallbackConfigured) return AudioSink.CURRENT_POSITION_NOT_SET
            if (btWarmUp.isWarmingUp) return btWarmUp.anchorPtsUs
            val rawHalPosUs = fallbackSink.getCurrentPositionUs(sourceEnded)
            val halPosUs = if (rawHalPosUs == AudioSink.CURRENT_POSITION_NOT_SET) {
                rawHalPosUs
            } else {
                btWarmUp.adjustPositionUs(rawHalPosUs)
            }
            if ((halPosUs != AudioSink.CURRENT_POSITION_NOT_SET) && AudioReactiveAnalyzer.isHalTapActive()) {
                AudioReactiveAnalyzer.updateHalPlaybackPosition(halPosUs)
            }
            return halPosUs
        }

        syncIfStreamReopenedAsync()
        refreshPipelineLatencyUs()
        val activeDrainDeadlineMs = when {
            pendingDrainCompleteRealtimeMs > 0L -> pendingDrainCompleteRealtimeMs
            eosDrainCompleteRealtimeMs > 0L -> eosDrainCompleteRealtimeMs
            else -> 0L
        }
        val drainRemainingMs = if (activeDrainDeadlineMs > 0L) {
            (activeDrainDeadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        } else {
            null
        }
        val posUs = computeUsbDirectPositionUs(
            startPresentationTimeUs = startPresentationTimeUs,
            baseFramesWritten = baseFramesWritten,
            framesWrittenNow = UsbDacNative.nativeGetFramesWritten(),
            wireSampleRate = activeWireSampleRate,
            estimatedPipelineLatencyUs = estimatedPipelineLatencyUs,
            drainRemainingMs = drainRemainingMs,
            sourceEndedAndDrained = sourceEnded && !hasPendingData(),
            lastReportedPositionUs = lastReportedPositionUs,
        )
        if (posUs == AudioSink.CURRENT_POSITION_NOT_SET) return posUs
        lastReportedPositionUs = posUs

        val warmingNow = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeIsWarmingUp()
        if (wasWarmingUp && !warmingNow) {
            wasWarmingUp = false
            listener?.onPositionAdvancing(System.currentTimeMillis())
            onWarmUpCompleted?.invoke()
        } else if (warmingNow) {
            wasWarmingUp = true
        }
        return posUs
    }

    override fun getAudioTrackBufferSizeUs(): Long =
        if (usingUsbDirect) UsbDacNative.nativeGetPipelineLatencyUs().coerceAtLeast(0L) else fallbackSink.audioTrackBufferSizeUs

    // ═══ Playback Parameters, Attributes & Volume ═══
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        this.playbackParameters = playbackParameters
        if (!usingUsbDirect) fallbackSink.playbackParameters = playbackParameters
    }

    override fun getPlaybackParameters(): PlaybackParameters =
        if (usingUsbDirect) PlaybackParameters.DEFAULT else fallbackSink.playbackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        this.skipSilenceEnabled = skipSilenceEnabled
        fallbackSink.skipSilenceEnabled = skipSilenceEnabled && !fallbackDsdActive
    }

    override fun getSkipSilenceEnabled(): Boolean =
        !usingUsbDirect && !fallbackDsdActive && fallbackSink.skipSilenceEnabled

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        this.audioAttributes = audioAttributes
        fallbackSink.setAudioAttributes(audioAttributes)
    }

    override fun getAudioAttributes(): AudioAttributes = fallbackSink.audioAttributes ?: audioAttributes

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {
        fallbackSink.setAuxEffectInfo(auxEffectInfo)
    }

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        PDLog.d(PDLog.USB_DAC, "SINK_PREF_DEV") {
            audioDeviceInfo?.let {
                "type=${AppLogManager.audioDeviceTypeName(it.type)} id=${it.id} name=${it.productName}"
            } ?: "dev=auto"
        }
        fallbackSink.setPreferredDevice(audioDeviceInfo)
    }

    override fun setVirtualDeviceId(virtualDeviceId: Int) {
        fallbackSink.setVirtualDeviceId(virtualDeviceId)
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        this.outputStreamOffsetUs = outputStreamOffsetUs
        fallbackSink.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun setOffloadMode(offloadMode: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) fallbackSink.setOffloadMode(offloadMode)
    }

    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            fallbackSink.setOffloadDelayPadding(delayInFrames, paddingInFrames)
        }
    }

    override fun setAudioOutputProvider(audioOutputProvider: AudioOutputProvider) {
        fallbackSink.setAudioOutputProvider(audioOutputProvider)
    }

    override fun setVolume(volume: Float) {
        lastVolume = volume
        if (!usingUsbDirect) fallbackSink.setVolume(volume)
    }

    // ═══ Flush, Reset & Release ═══
    override fun flush() {
        clearFallbackReanchor()
        if (pendingUsbDirectReset) {
            pendingUsbDirectReset = false
            if (!usingUsbDirect) {
                val wasPlaying = playing
                resetInternal(clearConfiguredFormat = false)
                playing = wasPlaying
                if (wasPlaying) switchToUsbDirectIfNeeded()
                return
            }
        }
        if (usingUsbDirect) {
            val ringAvail = UsbDacNative.nativeGetRingBufferAvailableBytes()
            val alreadyFlushedIdle = !playing &&
                (ringAvail == 0) &&
                (floatConvertPendingBytes == 0) &&
                (startPresentationTimeUs == C.TIME_UNSET) &&
                !handledEndOfStream &&
                (pendingUsbConfig == null)
            if (alreadyFlushedIdle) return

            PDLog.d(PDLog.USB_DAC, "SINK_FLUSH") { "ringAvailB=$ringAvail warmMs=0" }
            UsbDacNative.nativeFlush(0)
            floatConvertPendingOffset = 0
            floatConvertPendingBytes = 0
            startPresentationTimeUs = C.TIME_UNSET
            lastReportedPositionUs = C.TIME_UNSET
            pendingDiscontinuitySync = false
            pendingUsbConfig = null
            pendingDrainCompleteRealtimeMs = 0L
            eosDrainCompleteRealtimeMs = 0L
            baseFramesWritten = UsbDacNative.nativeGetFramesWritten()
            handledEndOfStream = false
            loggedEndOfStream = false
            wasWarmingUp = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeIsWarmingUp()
            lastFeedRealtimeMs = 0L
            lastUnderrunReportMs = 0L
        } else {
            resetFallbackDsdBuffers()
            resetHalDspBuffers(clearPendingBuffers = true)
            resetBtWarmUpState()
            AudioReactiveAnalyzer.resetHalBuffer()
            fallbackSink.flush()
        }
    }

    override fun reset() {
        resetInternal(clearConfiguredFormat = true, deferUsbStreamClose = true)
    }

    override fun release() {
        playing = false
        applyPlaybackThreadHighPerf(enabled = false)
        UsbDacManager.setHalHiResPerfHint(active = false)
        UsbDacManager.removeRoutingListener(routingListener)
        AudioReactiveAnalyzer.updatePlaybackState(isPlaying = false, isUsbDirect = false)
        AudioReactiveAnalyzer.resetHalBuffer()
        if (usingUsbDirect) {
            UsbDacManager.closeStream()
            clearUsbDirectState(clearPerfHint = false, resetClock = true)
        }
        outputStreamOffsetUs = C.TIME_UNSET
        lastConfiguredFormat = null
        lastAudioSinkConfig = null
        suppressFallbackUntilNextPlay = false
        suppressDirectSwitchForSafetyPause = false
        onWarmUpCompleted = null
        onUsbDacUnpluggedDuringPlayback = null
        onStreamBufferDiscarded = null
        clearFallbackReanchor()
        resetSourceAudioFormat()
        resetBtWarmUpState()
        btWarmUpSilenceBuffer = null
        clearFallbackDsdState()
        clearHalDspState()
        cachedFallbackDsdPlan = null
        fallbackConfigured = false
        directStagingBuffer = null
        floatConvertBuffer = null
        fallbackSink.release()
    }

    // ═══ Private Helpers — USB Direct Configuration & I/O ═══
    private fun buildPendingUsbDirectConfig(sinkConfig: SinkConfigureParams): PendingUsbDirectConfig {
        val inputFormat = sinkConfig.format
        val rawEncoding = mapToNativeEncoding(inputFormat)
        val isDirectRawFloat = (rawEncoding == UsbDacNative.ENCODING_PCM_FLOAT) &&
            (inputFormat.customData === RawPcmFloatFormatMarker)
        val matchedInBand = if ((rawEncoding == UsbDacNative.ENCODING_PCM_FLOAT) && !isDirectRawFloat) {
            inBandSourceFormat?.takeIf { (sampleRate, channelCount) ->
                ((sampleRate <= 0) || (sampleRate == inputFormat.sampleRate)) &&
                    ((channelCount <= 0) || (channelCount == inputFormat.channelCount))
            }
        } else {
            null
        }
        val (targetEncoding, preferredBits) = when {
            isDirectRawFloat -> UsbDacNative.ENCODING_PCM_FLOAT to 32
            matchedInBand != null -> resolveFloatRestorationTarget(matchedInBand.hint)
            rawEncoding == UsbDacNative.ENCODING_PCM_FLOAT -> {
                val pendingNext = nextSourceFormatHint
                val gaplessWhileDraining = usingUsbDirect && playing &&
                    (UsbDacNative.nativeGetRingBufferAvailableBytes() > 0)
                if ((handledEndOfStream || gaplessWhileDraining) &&
                    (pendingNext != null) &&
                    (pendingNext.mediaId != sourceFormatHint.mediaId)
                ) {
                    sourceFormatHint = pendingNext
                    nextSourceFormatHint = null
                }
                resolveFloatRestorationTarget(sourceFormatHint)
            }
            else -> rawEncoding to preferredBitDepthForFormat(inputFormat, rawEncoding)
        }
        val shouldRestoreFloat = (rawEncoding == UsbDacNative.ENCODING_PCM_FLOAT) &&
            (targetEncoding != UsbDacNative.ENCODING_PCM_FLOAT)
        val encLabel = if (shouldRestoreFloat) {
            "PCM_FLOAT->${inputEncodingName(inputFormat, targetEncoding)}"
        } else {
            inputEncodingName(inputFormat, targetEncoding)
        }
        return PendingUsbDirectConfig(
            sinkConfig = sinkConfig,
            rawEncoding = rawEncoding,
            targetEncoding = targetEncoding,
            preferredBits = preferredBits,
            shouldRestoreFloat = shouldRestoreFloat,
            encLabel = encLabel,
            fromInBandHint = isDirectRawFloat || (matchedInBand != null),
        )
    }

    private fun applyUsbDirectConfig(config: PendingUsbDirectConfig): Boolean {
        val inputFormat = config.inputFormat
        PDLog.d(PDLog.USB_DAC, "SINK_CFG_DIRECT") {
            "mime=${inputFormat.sampleMimeType} rate=${inputFormat.sampleRate} ch=${inputFormat.channelCount} " +
                "enc=${config.encLabel} prefBits=${config.preferredBits} " +
                "src=${if (config.fromInBandHint) "in_band" else "hint"}"
        }
        val wasUsingUsbDirect = usingUsbDirect
        val prevWireSampleRate = activeWireSampleRate
        val prevStartPtsUs = startPresentationTimeUs
        val prevLastPosUs = lastReportedPositionUs
        val prevBaseFrames = baseFramesWritten
        val preOpenGen = if (UsbDacNative.isLibraryLoaded) UsbDacNative.nativeGetStreamGeneration() else 0L

        if ((config.targetEncoding == 0) ||
            !UsbDacManager.openStream(
                inputFormat.sampleRate,
                inputFormat.channelCount,
                config.preferredBits,
                config.targetEncoding,
            )
        ) {
            PDLog.w(PDLog.USB_DAC, "SINK_OPEN_FAIL", "action=fallback_hal")
            return false
        }

        fallbackSink.reset()
        fallbackConfigured = false
        clearFallbackDsdState()
        usingUsbDirect = true
        configuredFromInBandHint = config.fromInBandHint
        pendingSourceReconfigure = false
        activeNativeEncoding = config.targetEncoding
        activePreferredBitDepth = config.preferredBits
        activeInputSampleRate = inputFormat.sampleRate
        activeInputChannels = inputFormat.channelCount.coerceAtLeast(1)
        restoringFromFloat = config.shouldRestoreFloat
        activeInputPcmFrameSize = activeInputChannels * bytesPerSampleForNativeEncoding(config.rawEncoding)
        activeOutputPcmFrameSize = activeInputChannels * bytesPerSampleForNativeEncoding(config.targetEncoding)
        if (restoringFromFloat) ensureFloatConvertBuffer(INITIAL_FLOAT_CONVERT_BUFFER_BYTES)

        activeWireSampleRate = UsbDacNative.nativeGetActiveSampleRate().takeIf { it > 0 } ?: inputFormat.sampleRate
        activeWireBitDepth = UsbDacNative.nativeGetActiveBitDepth()
        activeWireSubslotSize = UsbDacNative.nativeGetActiveSubslotSize()
            .takeIf { it > 0 } ?: ((activeWireBitDepth.coerceAtLeast(16) + 7) / 8)
        activeWireChannels = UsbDacNative.nativeGetActiveChannels().takeIf { it > 0 } ?: inputFormat.channelCount
        activeOutputMode = UsbDacNative.nativeGetActiveOutputMode()
        activeStreamGeneration = UsbDacNative.nativeGetStreamGeneration()
        val reusedNativeStream = (preOpenGen > 0L) && (activeStreamGeneration == preOpenGen)
        val activeDspFlags = UsbDacNative.nativeGetActiveDspFlags()
        refreshPipelineLatencyUs()

        val pendingRingBytes = UsbDacNative.nativeGetRingBufferAvailableBytes()
        val gaplessReuse = wasUsingUsbDirect &&
            (pendingRingBytes > 0) &&
            (prevWireSampleRate > 0) &&
            (prevWireSampleRate == activeWireSampleRate) &&
            (prevStartPtsUs != C.TIME_UNSET)
        if (gaplessReuse) {
            startPresentationTimeUs = prevStartPtsUs
            lastReportedPositionUs = prevLastPosUs
            baseFramesWritten = prevBaseFrames
            pendingDiscontinuitySync = true
        } else {
            startPresentationTimeUs = C.TIME_UNSET
            lastReportedPositionUs = C.TIME_UNSET
            baseFramesWritten = captureCurrentPlaybackBaseFrames()
            pendingDiscontinuitySync = false
        }
        handledEndOfStream = false
        eosDrainCompleteRealtimeMs = 0L
        floatConvertPendingOffset = 0
        floatConvertPendingBytes = 0
        lastObservedUnderrunCount = UsbDacNative.nativeGetUnderrunCount()
        lastFeedRealtimeMs = if (playing && !gaplessReuse) {
            UsbDacManager.setHalHiResPerfHint(active = false)
            applyPlaybackThreadHighPerf(enabled = true)
            if (!reusedNativeStream) UsbDacNative.nativeSetWarmUpMs(UsbDacManager.getWarmUpMs())
            UsbDacNative.nativeSetPaused(paused = false)
            UsbDacManager.setStreaming(streaming = true)
            SystemClock.elapsedRealtime()
        } else {
            0L
        }
        wasWarmingUp = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeIsWarmingUp()
        lastUnderrunReportMs = 0L

        AppLogManager.updateSinkState(
            mode = formatDirectModeHeader(activeOutputMode),
            directDetail = "${activeWireSampleRate}Hz / $activeWireBitDepth-bit / ${activeWireChannels}ch " +
                "(in=${inputFormat.sampleRate}Hz ${config.encLabel}${formatDspFlagsDetail(activeDspFlags)})",
        )
        AudioReactiveAnalyzer.updatePlaybackState(isPlaying = playing, isUsbDirect = true)
        return true
    }

    private fun advanceDeferredUsbConfig(
        deferred: PendingUsbDirectConfig,
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean? {
        if (restoringFromFloat && !drainPendingFloatConvertBuffer()) return false
        val wireFrameBytes = (activeWireChannels * activeWireSubslotSize).coerceAtLeast(1)
        if (UsbDacNative.nativeGetRingBufferAvailableBytes() >= wireFrameBytes) {
            pendingDrainCompleteRealtimeMs = 0L
            return false
        }
        val nowMs = SystemClock.elapsedRealtime()
        if ((pendingDrainCompleteRealtimeMs == 0L) && playing) {
            refreshPipelineLatencyUs()
            val pipeMs = (estimatedPipelineLatencyUs / MILLIS_PER_SECOND).coerceIn(20L, 100L)
            pendingDrainCompleteRealtimeMs = nowMs + pipeMs
            return false
        }
        if ((pendingDrainCompleteRealtimeMs > 0L) && (nowMs < pendingDrainCompleteRealtimeMs)) {
            return false
        }
        pendingUsbConfig = null
        pendingDrainCompleteRealtimeMs = 0L
        if (applyUsbDirectConfig(deferred)) return null

        UsbDacManager.closeStream()
        clearUsbDirectState()
        configureFallbackSink(deferred.sinkConfig, describeFallbackReason(deferred.inputFormat))
        if (playing) fallbackSink.play()
        AudioReactiveAnalyzer.updatePlaybackState(isPlaying = playing, isUsbDirect = false)
        return if (fallbackDsdActive) {
            handleFallbackDsdBuffer(buffer, presentationTimeUs)
        } else {
            forwardToFallbackSink(buffer, presentationTimeUs, encodedAccessUnitCount, deferred.inputFormat)
        }
    }

    private fun handleUsbDirectRouteLostInBuffer(
        nativeDisconnected: Boolean,
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        val savedUsbPosUs = lastReportedPositionUs
        val isHotUnplug = nativeDisconnected || UsbDacManager.state.value.directEnabled
        if (nativeDisconnected) {
            UsbDacManager.handleNativeDeviceDisconnected()
        } else {
            UsbDacManager.closeStream()
        }
        clearUsbDirectState(clearPerfHint = true, resetClock = true)
        resetFallbackForRouteSwitch()

        if (isHotUnplug && pauseOnUsbUnplug) {
            handleUsbUnplugPause(
                savedUsbPosUs = savedUsbPosUs,
                phase = "handle_buffer",
                sourceTag = if (nativeDisconnected) "native_iso" else "usb_host",
                discardReason = "usb_unplug_buffer",
            )
            AudioReactiveAnalyzer.updatePlaybackState(isPlaying = false, isUsbDirect = false)
            return false
        }
        if (savedUsbPosUs != C.TIME_UNSET) {
            val discardReason = if (isHotUnplug) "usb_unplug_continue_buffer" else "usb_disabled_buffer"
            val anchorMs = armFallbackReanchor(savedUsbPosUs, discardReason)
            PDLog.i(PDLog.USB_DAC, "SINK_ROUTE_FALLBACK_HOLD", "reason=$discardReason anchorMs=${anchorMs ?: -1L}")
            AudioReactiveAnalyzer.updatePlaybackState(isPlaying = false, isUsbDirect = false)
            return false
        }

        val reason = if (isHotUnplug) "usb_unplug_continue" else "usb_direct_disabled"
        PDLog.i(PDLog.USB_DAC, "SINK_ROUTE_FALLBACK", "reason=$reason")
        if (!ensureFallbackConfigured(fallbackReason = reason, resetBufferSizeOverride = true)) return false
        if (playing) fallbackSink.play()
        AudioReactiveAnalyzer.updatePlaybackState(isPlaying = playing, isUsbDirect = false)
        return if (fallbackDsdActive) {
            handleFallbackDsdBuffer(buffer, presentationTimeUs)
        } else {
            forwardToFallbackSink(buffer, presentationTimeUs, encodedAccessUnitCount, lastConfiguredFormat)
        }
    }

    private fun handleUsbUnplugPause(
        savedUsbPosUs: Long,
        phase: String,
        sourceTag: String,
        discardReason: String,
    ) {
        val wasPlaying = playing
        unplugEventGeneration += 1L
        suppressFallbackUntilNextPlay = true
        resetFallbackForRouteSwitch()
        if (wasPlaying) {
            playing = false
            PDLog.w(PDLog.USB_DAC, "SINK_UNPLUG_PAUSE", "phase=$phase src=$sourceTag action=suppress_fallback")
        } else {
            PDLog.d(PDLog.USB_DAC, "SINK_UNPLUG_PAUSED") { "phase=$phase action=skip_fallback" }
        }
        onUsbDacUnpluggedDuringPlayback?.invoke()
        if (savedUsbPosUs != C.TIME_UNSET) {
            val anchorMs = resolveMediaPositionMsFromRendererUs(savedUsbPosUs, outputStreamOffsetUs)
            onStreamBufferDiscarded?.invoke(anchorMs, discardReason)
        }
    }

    private fun armFallbackReanchor(savedUsbPosUs: Long, reason: String): Long? {
        val anchorMs = resolveMediaPositionMsFromRendererUs(savedUsbPosUs, outputStreamOffsetUs)
        pendingFallbackReanchor = true
        frozenFallbackReanchorPosUs = savedUsbPosUs
        pendingFallbackReanchorDeadlineMs = SystemClock.elapsedRealtime() + FALLBACK_REANCHOR_TIMEOUT_MS
        onStreamBufferDiscarded?.invoke(anchorMs, reason)
        return anchorMs
    }

    private fun clearFallbackReanchor() {
        pendingFallbackReanchor = false
        frozenFallbackReanchorPosUs = C.TIME_UNSET
        pendingFallbackReanchorDeadlineMs = 0L
    }

    private fun anchorUsbDirectClockIfNeeded(presentationTimeUs: Long) {
        if ((startPresentationTimeUs != C.TIME_UNSET) && !pendingDiscontinuitySync) return
        val writtenNow = UsbDacNative.nativeGetFramesWritten()
        val anchoredBaseFrames = captureCurrentPlaybackBaseFrames()
        val hasQueuedPriorTail = anchoredBaseFrames > writtenNow
        startPresentationTimeUs = presentationTimeUs
        baseFramesWritten = anchoredBaseFrames
        pendingDiscontinuitySync = false
        if (!hasQueuedPriorTail) {
            lastReportedPositionUs = presentationTimeUs
        } else if ((lastReportedPositionUs == C.TIME_UNSET) && (activeWireSampleRate > 0)) {
            val signedDeltaUs = ((writtenNow - anchoredBaseFrames) * MICROS_PER_SECOND) / activeWireSampleRate
            lastReportedPositionUs = (presentationTimeUs + signedDeltaUs).coerceAtLeast(0L)
        }
    }

    private fun writeBufferToUsbDirect(buffer: ByteBuffer): Boolean {
        if (restoringFromFloat) {
            return writeFloatRestoredToUsbDirect(buffer)
        }
        val remaining = buffer.remaining()
        if (remaining == 0) return true

        val written = when {
            buffer.isDirect -> UsbDacNative.nativeWritePcm(buffer, buffer.position(), remaining, activeNativeEncoding)
            buffer.hasArray() -> UsbDacNative.nativeWritePcmArray(
                buffer.array(),
                buffer.arrayOffset() + buffer.position(),
                remaining,
                activeNativeEncoding,
            )
            else -> {
                val staging = copyIntoDirectStaging(buffer, remaining, directStagingBuffer) { directStagingBuffer = it }
                UsbDacNative.nativeWritePcm(staging, 0, remaining, activeNativeEncoding)
            }
        }
        if (written > 0) {
            buffer.position(buffer.position() + written)
            lastFeedRealtimeMs = SystemClock.elapsedRealtime()
        }
        return !buffer.hasRemaining()
    }

    private fun writeFloatRestoredToUsbDirect(buffer: ByteBuffer): Boolean {
        val inFrameSize = activeInputPcmFrameSize
        val outFrameSize = activeOutputPcmFrameSize
        if ((inFrameSize <= 0) || (outFrameSize <= 0)) return true
        if (!drainPendingFloatConvertBuffer()) return false

        val remaining = buffer.remaining()
        if (remaining == 0) return true

        if (buffer.isDirect &&
            (buffer.order() == ByteOrder.LITTLE_ENDIAN) &&
            (activeWireSubslotSize == 4) &&
            (activeOutputMode == UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT) &&
            !AudiophileDspManager.isProcessingActive() &&
            UsbDacNative.isLibraryLoaded
        ) {
            val fusedConsumed = UsbDacNative.nativeWriteFloatRestoredPcm(
                buffer,
                buffer.position(),
                remaining,
                activeNativeEncoding,
            )
            if (fusedConsumed >= 0) {
                if (fusedConsumed > 0) {
                    buffer.position(buffer.position() + fusedConsumed)
                    lastFeedRealtimeMs = SystemClock.elapsedRealtime()
                }
                return !buffer.hasRemaining()
            }
            activeOutputMode = UsbDacNative.nativeGetActiveOutputMode()
        }

        val availFrames = remaining / inFrameSize
        if (availFrames == 0) return true

        val totalSamples = availFrames * activeInputChannels
        val outBytes = availFrames * outFrameSize
        val convBuf = ensureFloatConvertBuffer(outBytes)
        convertFloatBufferToIntegerPcm(buffer, buffer.position(), totalSamples, activeNativeEncoding, convBuf)
        buffer.position(buffer.position() + (availFrames * inFrameSize))

        val writtenOutBytes = UsbDacNative.nativeWritePcm(convBuf, 0, outBytes, activeNativeEncoding)
        if (writtenOutBytes > 0) lastFeedRealtimeMs = SystemClock.elapsedRealtime()
        if (writtenOutBytes < outBytes) {
            floatConvertPendingOffset = writtenOutBytes
            floatConvertPendingBytes = outBytes - writtenOutBytes
            return false
        }
        return !buffer.hasRemaining()
    }

    private fun drainPendingFloatConvertBuffer(): Boolean {
        if (floatConvertPendingBytes <= 0) return true
        val convBuf = floatConvertBuffer
        if (convBuf != null) {
            val drained = UsbDacNative.nativeWritePcm(
                convBuf,
                floatConvertPendingOffset,
                floatConvertPendingBytes,
                activeNativeEncoding,
            )
            if (drained > 0) {
                floatConvertPendingOffset += drained
                floatConvertPendingBytes -= drained
                lastFeedRealtimeMs = SystemClock.elapsedRealtime()
            }
            if (floatConvertPendingBytes > 0) return false
        }
        floatConvertPendingOffset = 0
        floatConvertPendingBytes = 0
        return true
    }

    private fun convertFloatBufferToIntegerPcm(
        src: ByteBuffer,
        srcOffset: Int,
        sampleCount: Int,
        targetEncoding: Int,
        dst: ByteBuffer,
    ) {
        dst.clear()
        val isLittleEndian = src.order() == ByteOrder.LITTLE_ENDIAN
        if (src.isDirect && dst.isDirect && isLittleEndian && UsbDacNative.isLibraryLoaded) {
            val producedBytes = UsbDacNative.nativeConvertFloatToPcm(
                srcDirectBuffer = src,
                srcOffset = srcOffset,
                sampleCount = sampleCount,
                targetEncoding = targetEncoding,
                dstDirectBuffer = dst,
            )
            if (producedBytes > 0) {
                dst.position(0)
                dst.limit(producedBytes)
                return
            }
        }
        convertFloatLeToPcmKotlin(src, srcOffset, sampleCount, targetEncoding, dst)
    }

    private fun ensureFloatConvertBuffer(minBytes: Int): ByteBuffer {
        val existing = floatConvertBuffer
        if ((existing != null) && (existing.capacity() >= minBytes)) return existing
        val alignedCap = maxOf(
            INITIAL_FLOAT_CONVERT_BUFFER_BYTES,
            (((minBytes + CONVERT_BUFFER_ALIGN_BYTES) - 1) / CONVERT_BUFFER_ALIGN_BYTES) * CONVERT_BUFFER_ALIGN_BYTES,
        )
        return ByteBuffer.allocateDirect(alignedCap).order(ByteOrder.LITTLE_ENDIAN).also { floatConvertBuffer = it }
    }

    private fun syncIfStreamReopenedAsync() {
        if (!usingUsbDirect || !UsbDacNative.isLibraryLoaded) return
        val currentGen = UsbDacNative.nativeGetStreamGeneration()
        if ((currentGen <= 0L) || (currentGen == activeStreamGeneration)) return

        activeStreamGeneration = currentGen
        UsbDacNative.nativeGetActiveSampleRate().takeIf { it > 0 }?.let { activeWireSampleRate = it }
        activeWireBitDepth = UsbDacNative.nativeGetActiveBitDepth()
        activeWireSubslotSize = UsbDacNative.nativeGetActiveSubslotSize()
            .takeIf { it > 0 } ?: ((activeWireBitDepth.coerceAtLeast(16) + 7) / 8)
        activeWireChannels = UsbDacNative.nativeGetActiveChannels().takeIf { it > 0 } ?: activeInputChannels
        activeOutputMode = UsbDacNative.nativeGetActiveOutputMode()
        refreshPipelineLatencyUs()
        lastObservedUnderrunCount = UsbDacNative.nativeGetUnderrunCount()

        val writtenNow = UsbDacNative.nativeGetFramesWritten()
        if (lastReportedPositionUs != C.TIME_UNSET) {
            startPresentationTimeUs = computeAsyncReopenAnchorPtsUs(lastReportedPositionUs, estimatedPipelineLatencyUs)
            baseFramesWritten = writtenNow
            pendingDiscontinuitySync = false
        } else if (startPresentationTimeUs != C.TIME_UNSET) {
            baseFramesWritten = writtenNow
        }

        val activeDspFlags = UsbDacNative.nativeGetActiveDspFlags()
        UsbDacManager.refreshPerformanceHintSession(Process.myTid())
        PDLog.i(
            PDLog.USB_DAC,
            "SINK_GEN_REANCHOR",
            "gen=$currentGen wire=${activeWireSampleRate}Hz/${activeWireBitDepth}b/${activeWireChannels}ch " +
                "mode=${formatDirectModeHeader(activeOutputMode)} dsp=0x${activeDspFlags.toString(16)}",
        )
    }

    private fun captureCurrentPlaybackBaseFrames(): Long {
        val writtenNow = UsbDacNative.nativeGetFramesWritten()
        val wireFrameBytes = activeWireChannels * activeWireSubslotSize
        if (wireFrameBytes <= 0) return writtenNow
        val pendingRingFrames =
            UsbDacNative.nativeGetRingBufferAvailableBytes().toLong().coerceAtLeast(0L) / wireFrameBytes.toLong()
        return writtenNow + pendingRingFrames
    }

    private fun maybeReportUnderrun() {
        if (!playing || handledEndOfStream || (activeWireSampleRate <= 0)) return
        if ((UsbDacNative.nativeGetFramesWritten() - baseFramesWritten) <= 0L) return

        val nativeUnderruns = UsbDacNative.nativeGetUnderrunCount()
        if (nativeUnderruns > lastObservedUnderrunCount) {
            lastObservedUnderrunCount = nativeUnderruns
            UsbDacManager.drainNativeLogsAsync()
        } else if (UsbDacNative.nativeGetRingBufferAvailableBytes() > 0) {
            return
        }

        val nowMs = SystemClock.elapsedRealtime()
        if ((lastFeedRealtimeMs <= 0L) || ((nowMs - lastUnderrunReportMs) < UNDERRUN_REPORT_COOLDOWN_MS)) return
        lastUnderrunReportMs = nowMs

        val elapsedSinceFeedMs = (nowMs - lastFeedRealtimeMs).coerceAtLeast(1L)
        val bytesPerSec = computeActiveWireByteRate()
        val ringCapacityBytes = (UsbDacNative.nativeGetRingBufferAvailableBytes() +
            UsbDacNative.nativeGetRingBufferFreeBytes()).coerceAtLeast(1)
        val bufferSizeMs = if (bytesPerSec > 0L) (ringCapacityBytes * MILLIS_PER_SECOND) / bytesPerSec else 0L
        listener?.onUnderrun(ringCapacityBytes, bufferSizeMs, elapsedSinceFeedMs)
    }

    private fun computeActiveWireByteRate(): Long {
        val subslotBytes = activeWireSubslotSize.takeIf { it > 0 } ?: ((activeWireBitDepth.coerceAtLeast(16) + 7) / 8)
        if (activeOutputMode == UsbDacNative.OUTPUT_MODE_NATIVE_DSD) {
            val fmt = lastConfiguredFormat
            if ((fmt != null) && !isRawPcmFormat(fmt) && isDsdFormat(fmt) && (fmt.sampleRate > 0) && (fmt.channelCount > 0)) {
                return (fmt.sampleRate.toLong() * fmt.channelCount.toLong()) / 8L
            }
        }
        return activeWireSampleRate.toLong() * activeWireChannels.toLong() * subslotBytes.toLong()
    }

    private fun refreshPipelineLatencyUs() {
        if (!UsbDacNative.isLibraryLoaded) return
        val liveLatencyUs = UsbDacNative.nativeGetPipelineLatencyUs()
        if (liveLatencyUs > 0L) {
            estimatedPipelineLatencyUs = liveLatencyUs
        } else if (estimatedPipelineLatencyUs <= 0L) {
            estimatedPipelineLatencyUs = if (UsbDacNative.nativeIsHighSpeed()) {
                HS_ISO_PIPELINE_LATENCY_US
            } else {
                FS_ISO_PIPELINE_LATENCY_US
            }
        }
    }

    // ═══ Private Helpers — Fallback HAL, DSD-to-PCM, HAL DSP & BT Warm-Up ═══
    private fun handleFallbackBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        if ((suppressFallbackUntilNextPlay && !playing) || (suppressDirectSwitchForSafetyPause && playing)) {
            return false
        }
        val wasConfigured = fallbackConfigured
        if (!ensureFallbackConfigured(resetBufferSizeOverride = !wasConfigured)) return false
        if (!wasConfigured && playing) fallbackSink.play()
        return if (fallbackDsdActive) {
            handleFallbackDsdBuffer(buffer, presentationTimeUs)
        } else {
            forwardToFallbackSink(buffer, presentationTimeUs, encodedAccessUnitCount, lastConfiguredFormat)
        }
    }

    private fun ensureFallbackConfigured(
        fallbackReason: String? = null,
        resetBufferSizeOverride: Boolean = false,
    ): Boolean {
        if (fallbackConfigured) return true
        val baseConfig = lastAudioSinkConfig
            ?: lastConfiguredFormat?.let { SinkConfigureParams(it) }
            ?: return false
        val effectiveConfig = if (resetBufferSizeOverride) stripBufferSizeOverride(baseConfig) else baseConfig
        configureFallbackSink(effectiveConfig, fallbackReason ?: describeFallbackReason(effectiveConfig.format))
        return true
    }

    private fun configureFallbackSink(sinkConfig: SinkConfigureParams, fallbackReason: String) {
        val inputFormat = sinkConfig.format
        if (isDsdFormat(inputFormat)) {
            val (nativeDsdEncoding, pcmFormat) = resolveFallbackDsdPlan(inputFormat)
                ?: throw AudioSink.ConfigurationException(
                    "Unsupported DSD fallback format: rate=${inputFormat.sampleRate}Hz ch=${inputFormat.channelCount}",
                    inputFormat,
                )
            ensureNativeLoadedIfOffMain()
            val outputFloat = pcmFormat.pcmEncoding == C.ENCODING_PCM_FLOAT
            val configured = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeFallbackDsdConfigure(
                dsdBitRate = inputFormat.sampleRate,
                targetPcmRate = pcmFormat.sampleRate,
                inputChannels = inputFormat.channelCount,
                outputChannels = pcmFormat.channelCount,
                outputFloat = outputFloat,
                gainDb = UsbDacManager.state.value.dsdGainCompensationDb,
            )
            if (!configured) {
                throw AudioSink.ConfigurationException(
                    "Failed to initialize native DSD-to-PCM FIR fallback: rate=${inputFormat.sampleRate}Hz ch=${inputFormat.channelCount}",
                    inputFormat,
                )
            }
            val outFrameBytes = pcmFormat.channelCount * (if (outputFloat) 4 else 2)
            fallbackDsdInputEncoding = nativeDsdEncoding
            fallbackDsdOutputSampleRate = pcmFormat.sampleRate
            fallbackDsdOutputFrameBytes = outFrameBytes
            fallbackDsdOutputFormat = pcmFormat
            fallbackDsdOutBuffer = ByteBuffer.allocateDirect(FALLBACK_DSD_MAX_OUT_FRAMES * outFrameBytes)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply { limit(0) }
            fallbackDsdOutPtsUs = C.TIME_UNSET
            lastFallbackDsdInputPtsUs = C.TIME_UNSET
            fallbackDsdNextPtsUs = C.TIME_UNSET
            fallbackDsdActive = true

            val dsdSourceBufBytes = getBufferSizeInBytes(inputFormat)
            val decFactor = inputFormat.sampleRate / pcmFormat.sampleRate
            PDLog.i(
                PDLog.USB_DAC,
                "SINK_FALLBACK_DSD_PCM",
                "reason=$fallbackReason in=${inputFormat.sampleRate}Hz/${inputFormat.channelCount}ch " +
                    "out=${pcmFormat.sampleRate}Hz/${pcmFormat.channelCount}ch/" +
                    "${pcmEncodingName(pcmFormat.pcmEncoding)} dec=$decFactor:1 dsdBufB=$dsdSourceBufBytes",
            )
            AppLogManager.updateSinkState(
                mode = "ANDROID_FALLBACK (Native DSD->PCM FIR / $fallbackReason)",
                directDetail = "${pcmFormat.sampleRate}Hz / ${pcmEncodingName(pcmFormat.pcmEncoding)} " +
                    "(in=${inputFormat.sampleRate}Hz DSD)",
            )
            fallbackSink.configure(
                pcmFormat,
                0,
                if (pcmFormat.channelCount == inputFormat.channelCount) sinkConfig.outputChannels else null,
            )
            applyFallbackSinkState()
            ensureHalDspConfigured(pcmFormat)
            fallbackConfigured = true
            return
        }

        clearFallbackDsdState()
        PDLog.i(
            PDLog.USB_DAC,
            "SINK_FALLBACK_HAL",
            "reason=$fallbackReason mime=${inputFormat.sampleMimeType} rate=${inputFormat.sampleRate} " +
                "ch=${inputFormat.channelCount} enc=${pcmEncodingName(inputFormat.pcmEncoding)}",
        )
        AppLogManager.updateSinkState(
            mode = "ANDROID_FALLBACK ($fallbackReason)",
            directDetail = "Inactive (${inputFormat.sampleRate}Hz / ${pcmEncodingName(inputFormat.pcmEncoding)})",
        )
        fallbackSink.configure(
            sinkConfig.format,
            sinkConfig.specifiedBufferSize,
            sinkConfig.outputChannels,
        )
        applyFallbackSinkState()
        ensureHalDspConfigured(inputFormat)
        fallbackConfigured = true
    }

    private fun applyFallbackSinkState() {
        fallbackSink.playbackParameters = playbackParameters
        fallbackSink.skipSilenceEnabled = skipSilenceEnabled && !fallbackDsdActive
        fallbackSink.setVolume(lastVolume)
    }

    private fun handleFallbackDsdBuffer(buffer: ByteBuffer, presentationTimeUs: Long): Boolean {
        val outBuf = fallbackDsdOutBuffer ?: return false
        val frameBytes = fallbackDsdOutputFrameBytes
        if (!UsbDacNative.isLibraryLoaded || (frameBytes <= 0)) return false

        if (outBuf.hasRemaining() || (fallbackSinkHeldBuffer != null)) {
            val drained = forwardToFallbackSink(outBuf, fallbackDsdOutPtsUs, 1, fallbackDsdOutputFormat)
            if (!drained || outBuf.hasRemaining() || (fallbackSinkHeldBuffer != null)) return false
        }
        if (!buffer.hasRemaining()) return true

        if (presentationTimeUs != lastFallbackDsdInputPtsUs) {
            lastFallbackDsdInputPtsUs = presentationTimeUs
            fallbackDsdNextPtsUs = presentationTimeUs
        }

        while (buffer.hasRemaining()) {
            val chunkPtsUs = fallbackDsdNextPtsUs
            val avail = buffer.remaining()
            val packedResult = if (buffer.isDirect) {
                UsbDacNative.nativeFallbackDsdDecimate(
                    srcBuffer = buffer,
                    srcOffset = buffer.position(),
                    srcBytes = avail,
                    inputEncoding = fallbackDsdInputEncoding,
                    dstBuffer = outBuf,
                    dstCapacityBytes = outBuf.capacity(),
                )
            } else {
                val copyLen = minOf(avail, FALLBACK_DSD_STAGING_BYTES)
                val staging = copyIntoDirectStaging(buffer, copyLen, fallbackDsdStagingBuffer) {
                    fallbackDsdStagingBuffer = it
                }
                UsbDacNative.nativeFallbackDsdDecimate(
                    srcBuffer = staging,
                    srcOffset = 0,
                    srcBytes = copyLen,
                    inputEncoding = fallbackDsdInputEncoding,
                    dstBuffer = outBuf,
                    dstCapacityBytes = outBuf.capacity(),
                )
            }

            val consumedSrc = (packedResult ushr 32).toInt()
            val producedDst = (packedResult and 0xFFFFFFFFL).toInt()
            if (consumedSrc > 0) buffer.position(buffer.position() + consumedSrc)
            if (producedDst <= 0) break

            outBuf.position(0)
            outBuf.limit(producedDst)
            val producedFrames = producedDst / frameBytes
            fallbackDsdOutPtsUs = chunkPtsUs
            if (fallbackDsdOutputSampleRate > 0) {
                fallbackDsdNextPtsUs =
                    chunkPtsUs + ((producedFrames.toLong() * MICROS_PER_SECOND) / fallbackDsdOutputSampleRate)
            }
            val handled = forwardToFallbackSink(outBuf, fallbackDsdOutPtsUs, 1, fallbackDsdOutputFormat)
            if (!handled || outBuf.hasRemaining()) return false
        }
        return !buffer.hasRemaining() && !outBuf.hasRemaining()
    }

    private fun forwardToFallbackSink(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
        pcmFormat: Format?,
    ): Boolean {
        val adjustedPtsUs = if ((pcmFormat != null) && (encodedAccessUnitCount <= 1) && isRawPcmFormat(pcmFormat)) {
            val gateResult = handleBtWarmUpIfNeeded(presentationTimeUs, pcmFormat)
            if (gateResult < 0L) return false
            gateResult
        } else {
            presentationTimeUs
        }

        val held = fallbackSinkHeldBuffer
        if (held != null) {
            val ptsToUse = if (held === halDspOutBuffer) halDspOutPtsUs else adjustedPtsUs
            val drained = forwardProcessedToFallback(held, ptsToUse, encodedAccessUnitCount, pcmFormat)
            if (!drained || ((held === halDspOutBuffer) && held.hasRemaining())) return false
            fallbackSinkHeldBuffer = null
            if ((held === buffer) || !buffer.hasRemaining()) return true
        }

        val remaining = buffer.remaining()
        if ((remaining > 0) &&
            (pcmFormat != null) &&
            AudiophileDspManager.isProcessingActiveForChannels(pcmFormat.channelCount) &&
            UsbDacNative.isLibraryLoaded
        ) {
            val nativeEnc = mapPcmEncodingToNative(pcmFormat.pcmEncoding)
            if ((nativeEnc != 0) && ensureHalDspConfigured(pcmFormat)) {
                val frameBytes = pcmFormat.channelCount.coerceAtLeast(1) * bytesPerSampleForNativeEncoding(nativeEnc)
                val alignedBytes = remaining - (remaining % frameBytes)
                if (alignedBytes > 0) {
                    val srcBuf: ByteBuffer
                    val srcOffset: Int
                    if (buffer.isDirect) {
                        srcBuf = buffer
                        srcOffset = buffer.position()
                    } else {
                        srcBuf = copyIntoDirectStaging(buffer, alignedBytes, halDspSrcStagingBuffer) {
                            halDspSrcStagingBuffer = it
                        }
                        srcOffset = 0
                    }
                    val outBuf = ensureDirectBuffer(alignedBytes, FALLBACK_DSD_STAGING_BYTES, halDspOutBuffer) {
                        halDspOutBuffer = it
                    }
                    outBuf.clear()
                    val produced = UsbDacNative.nativeHalDspProcess(
                        srcBuffer = srcBuf,
                        srcOffset = srcOffset,
                        srcBytes = alignedBytes,
                        pcmEncoding = nativeEnc,
                        dstBuffer = outBuf,
                        dstOffset = 0,
                        dstCapacityBytes = outBuf.capacity(),
                        ditherEnabled = UsbDacManager.state.value.ditherEnabled,
                    )
                    if (produced > 0) {
                        buffer.position(buffer.position() + alignedBytes)
                        outBuf.position(0)
                        outBuf.limit(produced)
                        halDspOutPtsUs = adjustedPtsUs
                        val handled = forwardProcessedToFallback(outBuf, halDspOutPtsUs, encodedAccessUnitCount, pcmFormat)
                        val fullyDrained = handled && !outBuf.hasRemaining()
                        fallbackSinkHeldBuffer = if (fullyDrained) null else outBuf
                        return fullyDrained && !buffer.hasRemaining()
                    }
                }
            }
        }

        val handled = forwardProcessedToFallback(buffer, adjustedPtsUs, encodedAccessUnitCount, pcmFormat)
        fallbackSinkHeldBuffer = if (handled) null else buffer
        return handled
    }

    private fun handleBtWarmUpIfNeeded(realPtsUs: Long, pcmFormat: Format): Long {
        if (usingUsbDirect || !PlayDepthBluetoothCodecManager.isStrictA2dpOutputActive) {
            if (usingUsbDirect) {
                if (btWarmUp.isWarmingUp || btWarmUp.isShifted) resetBtWarmUpState()
                return realPtsUs
            }
            if (btWarmUp.isWarmingUp) {
                val nowMs = SystemClock.elapsedRealtime()
                if (!btWarmUpRouteExitReported) {
                    btWarmUpRouteExitReported = true
                    btWarmUpRouteExitDeadlineMs = nowMs + FALLBACK_REANCHOR_TIMEOUT_MS
                    val anchorMs = resolveMediaPositionMsFromRendererUs(btWarmUp.anchorPtsUs, outputStreamOffsetUs)
                    onStreamBufferDiscarded?.invoke(anchorMs, "bt_warmup_route_exit")
                    return -1L
                }
                if (nowMs < btWarmUpRouteExitDeadlineMs) return -1L
                resetBtWarmUpState()
                return realPtsUs
            }
            return if (btWarmUp.isShifted) btWarmUp.adjustInputPtsUs(realPtsUs) else realPtsUs
        }

        if (!btWarmUp.isWarmingUp && (fallbackSinkHeldBuffer == null)) {
            maybeTriggerBtWarmUp(realPtsUs, pcmFormat)
        }

        val action = btWarmUp.nextAction(SystemClock.elapsedRealtime())
        return when (action) {
            BtWarmUpAction.PASS_REAL -> realPtsUs
            BtWarmUpAction.PASS_REAL_SHIFTED -> btWarmUp.adjustInputPtsUs(realPtsUs)
            BtWarmUpAction.COMPLETE_AND_PASS_REAL -> {
                val shifted = btWarmUp.adjustInputPtsUs(realPtsUs)
                PDLog.i(PDLog.BLUETOOTH, "BT_WARMUP_DONE", "ptsShiftUs=${btWarmUp.ptsShiftUs}")
                listener?.onPositionAdvancing(System.currentTimeMillis())
                onWarmUpCompleted?.invoke()
                shifted
            }
            BtWarmUpAction.DRAIN_HELD_SILENCE,
            BtWarmUpAction.FEED_NEW_SILENCE,
            -> {
                val chunkBytes = btWarmUp.computeSilenceChunkBytes()
                val silenceBuf = ensureDirectBuffer(chunkBytes, chunkBytes, btWarmUpSilenceBuffer) {
                    btWarmUpSilenceBuffer = it
                }
                if (action == BtWarmUpAction.FEED_NEW_SILENCE) {
                    silenceBuf.position(0)
                    silenceBuf.limit(chunkBytes.coerceAtMost(silenceBuf.capacity()))
                    btWarmUpSilencePtsUs = btWarmUp.currentSilencePtsUs()
                }
                val posBefore = silenceBuf.position()
                val handled = fallbackSink.handleBuffer(silenceBuf, btWarmUpSilencePtsUs, 1)
                val consumed = (silenceBuf.position() - posBefore).coerceAtLeast(0)
                btWarmUp.onSilenceConsumed(consumedBytes = consumed, fullyDrained = handled && !silenceBuf.hasRemaining())
                -1L
            }
        }
    }

    private fun maybeTriggerBtWarmUp(realPtsUs: Long, pcmFormat: Format) {
        val sampleRate = pcmFormat.sampleRate
        if (sampleRate <= 0) return
        val channels = pcmFormat.channelCount.coerceAtLeast(1)
        val mediaId = sourceFormatHint.mediaId.orEmpty()
        val sourceKey = "$mediaId|$sampleRate|$channels"
        if (sourceKey == btWarmUpActiveSourceKey) return
        btWarmUpActiveSourceKey = sourceKey

        val bitDepth = if (fallbackDsdActive) {
            resolvePcmEncodingBits(pcmFormat.pcmEncoding)
        } else {
            val inBandBits = inBandSourceFormat?.hint?.sourceBitsPerSample ?: 0
            val hintBits = sourceFormatHint.sourceBitsPerSample
            when {
                inBandBits > 0 -> inBandBits
                hintBits > 0 -> hintBits
                else -> resolvePcmEncodingBits(pcmFormat.pcmEncoding)
            }
        }

        val source = BtSourceAudioFormat(
            sampleRateHz = sampleRate,
            bitDepth = bitDepth,
            channelCount = channels,
            isLossless = fallbackDsdActive ||
                (inBandSourceFormat?.hint?.isSourceLossless ?: sourceFormatHint.isSourceLossless),
            mediaId = mediaId.ifEmpty { null },
        )
        val warmUpMs = PlayDepthBluetoothCodecManager.getWarmUpMs()
        val nativeEnc = mapPcmEncodingToNative(pcmFormat.pcmEncoding)
        val frameBytes = (channels * bytesPerSampleForNativeEncoding(nativeEnc)).coerceAtLeast(2)
        PlayDepthBluetoothCodecManager.triggerAutoMatchSwitch(
            source = source,
            isBluetoothA2dpRoute = true,
            isUsbDirectActive = false,
            onBeforeLaunch = { gen ->
                btWarmUp.beginWarmUp(
                    anchorPtsUs = realPtsUs,
                    sampleRateHz = sampleRate,
                    frameBytes = frameBytes,
                    warmUpMs = warmUpMs,
                    generation = gen,
                    nowMs = SystemClock.elapsedRealtime(),
                )
                PDLog.i(
                    PDLog.BLUETOOTH,
                    "BT_WARMUP_START",
                    "rate=${sampleRate}Hz bits=$bitDepth warmMs=$warmUpMs gen=$gen anchorUs=$realPtsUs",
                )
            },
            onCompleted = { completedGen -> btWarmUp.markSwitchCompleted(completedGen) },
        )
    }

    private fun resolvePcmEncodingBits(pcmEncoding: Int): Int = when (pcmEncoding) {
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 32
        else -> 16
    }

    private fun forwardProcessedToFallback(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
        pcmFormat: Format?,
    ): Boolean {
        val shouldTap = AudioReactiveAnalyzer.isHalTapActive() && (pcmFormat != null)
        val tapPos = if (shouldTap) buffer.position() else 0
        val tapRemaining = if (shouldTap) buffer.remaining() else 0
        val handled = fallbackSink.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (shouldTap && (tapRemaining > 0)) {
            val consumedBytes = if (handled) tapRemaining else (buffer.position() - tapPos)
            if (consumedBytes > 0) {
                AudioReactiveAnalyzer.offerHalPcmWindow(
                    buffer = buffer,
                    offset = tapPos,
                    byteCount = consumedBytes,
                    pcmEncoding = pcmFormat.pcmEncoding,
                    sampleRate = pcmFormat.sampleRate,
                    channelCount = pcmFormat.channelCount,
                    presentationTimeUs = presentationTimeUs,
                )
            }
        }
        return handled
    }

    // ═══ Private Helpers — State Cleanup & Route Switching ═══
    private fun clearUsbDirectState(clearPerfHint: Boolean = true, resetClock: Boolean = false) {
        applyPlaybackThreadHighPerf(enabled = false)
        if (clearPerfHint) UsbDacManager.setHalHiResPerfHint(active = false)
        usingUsbDirect = false
        restoringFromFloat = false
        floatConvertPendingOffset = 0
        floatConvertPendingBytes = 0
        activeInputSampleRate = 0
        activeInputPcmFrameSize = 0
        activeOutputPcmFrameSize = 0
        activeStreamGeneration = 0L
        configuredFromInBandHint = false
        pendingSourceReconfigure = false
        pendingUsbDirectReset = false
        pendingUsbConfig = null
        pendingDrainCompleteRealtimeMs = 0L
        eosDrainCompleteRealtimeMs = 0L
        pendingDiscontinuitySync = false
        wasWarmingUp = false
        if (resetClock) {
            activeInputChannels = 2
            activeWireChannels = 2
            activeWireSampleRate = 0
            activeWireBitDepth = 0
            activeWireSubslotSize = 0
            activeOutputMode = UsbDacNative.OUTPUT_MODE_INACTIVE
            startPresentationTimeUs = C.TIME_UNSET
            lastReportedPositionUs = C.TIME_UNSET
            handledEndOfStream = false
            loggedEndOfStream = false
            lastFeedRealtimeMs = 0L
            lastUnderrunReportMs = 0L
            lastObservedUnderrunCount = 0L
        }
    }

    private fun resetFallbackForRouteSwitch() {
        fallbackSinkHeldBuffer = null
        resetBtWarmUpState()
        clearFallbackDsdState()
        clearHalDspState()
        AudioReactiveAnalyzer.resetHalBuffer()
        fallbackSink.reset()
        fallbackConfigured = false
    }

    private fun resetBtWarmUpState() {
        btWarmUp.reset()
        btWarmUpActiveSourceKey = ""
        btWarmUpSilencePtsUs = 0L
        btWarmUpRouteExitReported = false
        btWarmUpRouteExitDeadlineMs = 0L
    }

    private fun resetInternal(clearConfiguredFormat: Boolean, deferUsbStreamClose: Boolean = false) {
        playing = false
        pendingUsbDirectReset = false
        clearFallbackReanchor()
        AudioReactiveAnalyzer.updatePlaybackState(isPlaying = false, isUsbDirect = false)
        AudioReactiveAnalyzer.resetHalBuffer()
        UsbDacManager.setHalHiResPerfHint(active = false)
        if (usingUsbDirect) {
            val nativeDisconnected = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeIsDeviceDisconnected()
            UsbDacManager.setStreaming(streaming = false)
            if (deferUsbStreamClose &&
                !nativeDisconnected &&
                UsbDacManager.isDirectReady(checkNativeDisconnect = false)
            ) {
                UsbDacNative.nativeSetPaused(paused = true)
                UsbDacNative.nativeFlush(0)
                UsbDacManager.scheduleDeferredStreamClose()
            } else {
                UsbDacManager.closeStream()
            }
            clearUsbDirectState(clearPerfHint = false, resetClock = true)
        }
        floatConvertPendingOffset = 0
        floatConvertPendingBytes = 0
        if (clearConfiguredFormat) {
            lastConfiguredFormat = null
            lastAudioSinkConfig = null
            inBandSourceFormat = null
            configuredFromInBandHint = false
            suppressFallbackUntilNextPlay = false
            suppressDirectSwitchForSafetyPause = false
            cachedFallbackDsdPlan = null
        }
        resetBtWarmUpState()
        clearFallbackDsdState()
        clearHalDspState()
        fallbackSink.reset()
        fallbackConfigured = false
    }

    private fun switchToUsbDirectIfNeeded(): Boolean {
        if (suppressDirectSwitchForSafetyPause) return false
        val wasPlaying = playing
        if (pendingUsbDirectReset) {
            pendingUsbDirectReset = false
            resetInternal(clearConfiguredFormat = false)
            playing = wasPlaying
        }
        if (usingUsbDirect) return false
        val fmt = lastConfiguredFormat ?: return false
        if (!canHandleUsbDirect(fmt)) return false
        val savedConfig = lastAudioSinkConfig ?: SinkConfigureParams(fmt)
        configure(savedConfig.format, savedConfig.specifiedBufferSize, savedConfig.outputChannels)
        return usingUsbDirect && playing
    }

    private fun ensureHalDspConfigured(format: Format): Boolean {
        if (!UsbDacNative.isLibraryLoaded) return false
        val rate = format.sampleRate
        val ch = format.channelCount
        if ((rate <= 0) || (ch <= 0)) return false
        if ((halDspConfiguredRate == rate) && (halDspConfiguredChannels == ch)) return true
        val ok = UsbDacNative.nativeHalDspConfigure(rate, ch)
        if (ok) {
            halDspConfiguredRate = rate
            halDspConfiguredChannels = ch
            halDspOutBuffer?.let {
                it.clear()
                it.limit(0)
            }
            halDspOutPtsUs = C.TIME_UNSET
        }
        return ok
    }

    private fun resetHalDspBuffers(clearPendingBuffers: Boolean) {
        if (UsbDacNative.isLibraryLoaded && (halDspConfiguredRate > 0)) {
            UsbDacNative.nativeHalDspReset()
        }
        if (clearPendingBuffers) {
            fallbackSinkHeldBuffer = null
            halDspOutBuffer?.let {
                it.clear()
                it.limit(0)
            }
            halDspOutPtsUs = C.TIME_UNSET
        }
    }

    private fun clearHalDspState() {
        halDspConfiguredRate = 0
        halDspConfiguredChannels = 0
        halDspOutPtsUs = C.TIME_UNSET
        fallbackSinkHeldBuffer = null
        if (UsbDacNative.isLibraryLoaded) UsbDacNative.nativeHalDspRelease()
        halDspSrcStagingBuffer = null
        halDspOutBuffer = null
    }

    private fun resetFallbackDsdBuffers() {
        if (UsbDacNative.isLibraryLoaded) UsbDacNative.nativeFallbackDsdReset()
        fallbackDsdOutBuffer?.let {
            it.clear()
            it.limit(0)
        }
        fallbackDsdOutPtsUs = C.TIME_UNSET
        lastFallbackDsdInputPtsUs = C.TIME_UNSET
        fallbackDsdNextPtsUs = C.TIME_UNSET
    }

    private fun clearFallbackDsdState() {
        fallbackDsdActive = false
        fallbackDsdInputEncoding = 0
        fallbackDsdOutputSampleRate = 0
        fallbackDsdOutputFrameBytes = 0
        fallbackDsdOutputFormat = null
        fallbackDsdOutPtsUs = C.TIME_UNSET
        lastFallbackDsdInputPtsUs = C.TIME_UNSET
        fallbackDsdNextPtsUs = C.TIME_UNSET
        if (UsbDacNative.isLibraryLoaded) UsbDacNative.nativeFallbackDsdRelease()
        fallbackDsdStagingBuffer = null
        fallbackDsdOutBuffer = null
    }

    // ═══ Private Helpers — Format Probing & Direct Staging ═══
    private fun isRawPcmFormat(format: Format): Boolean =
        format.sampleMimeType.equals(MimeTypes.AUDIO_RAW, ignoreCase = true)

    private fun isDsdFormat(format: Format): Boolean =
        !isRawPcmFormat(format) && isNativeDsdEncoding(mapDsdMimeToNative(format.sampleMimeType, format.codecs))

    private fun canHandleUsbDirect(format: Format): Boolean =
        if (isRawPcmFormat(format)) canHandleUsbDirectPcm(format) else canHandleUsbDirectDsd(format)

    private fun canHandleUsbDirectPcm(format: Format): Boolean =
        UsbDacManager.isDirectReady() &&
            (format.sampleRate > 0) &&
            (format.channelCount > 0) &&
            (mapPcmEncodingToNative(format.pcmEncoding) != 0)

    private fun canHandleUsbDirectDsd(format: Format): Boolean =
        UsbDacManager.isDirectReady() &&
            (format.sampleRate > 0) &&
            (format.channelCount > 0) &&
            (mapDsdMimeToNative(format.sampleMimeType, format.codecs) != 0)

    private fun canHandleFallbackDsd(format: Format): Boolean {
        if (isRawPcmFormat(format) || !isDsdFormat(format)) return false
        ensureNativeLoadedIfOffMain()
        return UsbDacNative.isLibraryLoaded && (resolveFallbackDsdPlan(format) != null)
    }

    private fun ensureNativeLoadedIfOffMain() {
        if (!UsbDacNative.isLibraryLoaded && (Looper.myLooper() != Looper.getMainLooper())) {
            UsbDacNative.ensureLoaded()
        }
    }

    private fun mapToNativeEncoding(format: Format): Int =
        if (isRawPcmFormat(format)) {
            mapPcmEncodingToNative(format.pcmEncoding)
        } else {
            mapDsdMimeToNative(format.sampleMimeType, format.codecs)
        }

    private fun resolveFallbackDsdPlan(format: Format): FallbackDsdPlan? {
        if (isRawPcmFormat(format)) return null
        val nativeEnc = mapDsdMimeToNative(format.sampleMimeType, format.codecs)
        if (!isNativeDsdEncoding(nativeEnc)) return null
        val dsdRate = format.sampleRate
        val inChannels = format.channelCount
        if ((dsdRate <= 0) || (inChannels !in 1..8)) return null

        val cached = cachedFallbackDsdPlan
        if ((cached != null) &&
            (cached.dsdRate == dsdRate) &&
            (cached.inputChannels == inChannels) &&
            (cached.nativeEncoding == nativeEnc)
        ) {
            return cached.plan
        }

        val channelCandidates = if (inChannels <= 2) intArrayOf(inChannels) else intArrayOf(inChannels, 2)
        val encodingCandidates = intArrayOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
        var resolved: FallbackDsdPlan? = null
        outer@ for (targetRate in FALLBACK_DSD_PREFERRED_RATES) {
            if ((dsdRate % targetRate) != 0) continue
            val decimation = dsdRate / targetRate
            if ((decimation < 8) || ((decimation and (decimation - 1)) != 0)) continue
            for (outCh in channelCandidates) {
                for (pcmEnc in encodingCandidates) {
                    val candidate = Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_RAW)
                        .setSampleRate(targetRate)
                        .setChannelCount(outCh)
                        .setPcmEncoding(pcmEnc)
                        .build()
                    if (fallbackSink.supportsFormat(candidate)) {
                        resolved = FallbackDsdPlan(nativeDsdEncoding = nativeEnc, pcmFormat = candidate)
                        break@outer
                    }
                }
            }
        }
        cachedFallbackDsdPlan = CachedFallbackDsdPlan(dsdRate, inChannels, nativeEnc, resolved)
        return resolved
    }

    private fun parseDecoderInputFormat(format: Format): InBandSourceFormat? {
        val mime = format.sampleMimeType?.lowercase() ?: return null
        val rate = format.sampleRate
        val ch = format.channelCount
        return when {
            mime == MimeTypes.AUDIO_RAW -> {
                val hint = when (format.pcmEncoding) {
                    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN ->
                        SourceFormatHint(sourceBitsPerSample = 16, isSourceLossless = true)
                    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN ->
                        SourceFormatHint(sourceBitsPerSample = 24, isSourceLossless = true)
                    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN ->
                        SourceFormatHint(sourceBitsPerSample = 32, isSourceLossless = true)
                    C.ENCODING_PCM_FLOAT ->
                        SourceFormatHint(sourceBitsPerSample = 32, isSourceLossless = true, isSourceFloat = true)
                    else -> return null
                }
                InBandSourceFormat(rate, ch, hint, "raw/${pcmEncodingName(format.pcmEncoding)}")
            }
            mime == MimeTypes.AUDIO_FLAC -> {
                val bits = bitsPerSampleFromPcmEncoding(format.pcmEncoding).takeIf { it > 0 }
                    ?: parseFlacBitsPerSample(format.initializationData)
                if (bits !in 8..32) return null
                InBandSourceFormat(rate, ch, SourceFormatHint(sourceBitsPerSample = bits, isSourceLossless = true), "flac/${bits}bit")
            }
            mime == MimeTypes.AUDIO_ALAC -> {
                val bits = bitsPerSampleFromPcmEncoding(format.pcmEncoding).takeIf { it > 0 }
                    ?: parseAlacBitsPerSample(format.initializationData)
                if (bits !in 8..32) return null
                InBandSourceFormat(rate, ch, SourceFormatHint(sourceBitsPerSample = bits, isSourceLossless = true), "alac/${bits}bit")
            }
            isDsdFormat(format) -> InBandSourceFormat(
                rate,
                ch,
                SourceFormatHint(sourceBitsPerSample = 1, isSourceLossless = true),
                "dsd",
            )
            isKnownLossyMime(mime) -> InBandSourceFormat(
                rate,
                ch,
                SourceFormatHint(sourceBitsPerSample = 0, isSourceLossless = false),
                "lossy/$mime",
            )
            else -> null
        }
    }

    private fun isKnownLossyMime(mime: String): Boolean = when (mime) {
        MimeTypes.AUDIO_MPEG,
        MimeTypes.AUDIO_MPEG_L1,
        MimeTypes.AUDIO_MPEG_L2,
        MimeTypes.AUDIO_AAC,
        MimeTypes.AUDIO_OPUS,
        MimeTypes.AUDIO_VORBIS,
        MimeTypes.AUDIO_AC3,
        MimeTypes.AUDIO_E_AC3,
        MimeTypes.AUDIO_E_AC3_JOC,
        MimeTypes.AUDIO_AC4,
        MimeTypes.AUDIO_DTS,
        MimeTypes.AUDIO_DTS_HD,
        MimeTypes.AUDIO_AMR_NB,
        MimeTypes.AUDIO_AMR_WB,
        -> true
        else -> false
    }

    private fun describeFallbackReason(format: Format): String = with(UsbDacManager.state.value) {
        when {
            !directEnabled -> "usb_direct_disabled"
            !UsbDacManager.isDirectReady() -> "usb_status_$status"
            mapToNativeEncoding(format) == 0 -> "unsupported_mime_${format.sampleMimeType ?: "null"}_enc_${format.pcmEncoding}"
            format.sampleRate <= 0 -> "invalid_rate_${format.sampleRate}"
            format.channelCount <= 0 -> "invalid_ch_${format.channelCount}"
            else -> "open_stream_rejected"
        }
    }

    private fun stripBufferSizeOverride(config: SinkConfigureParams): SinkConfigureParams =
        SinkConfigureParams(
            format = config.format,
            specifiedBufferSize = 0,
            outputChannels = config.outputChannels,
        )

    private inline fun ensureDirectBuffer(
        minBytes: Int,
        minAllocationBytes: Int,
        existing: ByteBuffer?,
        store: (ByteBuffer) -> Unit,
    ): ByteBuffer {
        if ((existing != null) && (existing.capacity() >= minBytes)) return existing
        val cap = maxOf(minBytes, minAllocationBytes)
        return ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN).also(store)
    }

    private inline fun copyIntoDirectStaging(
        src: ByteBuffer,
        length: Int,
        existing: ByteBuffer?,
        store: (ByteBuffer) -> Unit,
    ): ByteBuffer {
        val staging = ensureDirectBuffer(length, FALLBACK_DSD_STAGING_BYTES, existing, store)
        staging.clear()
        val savedPos = src.position()
        val savedLim = src.limit()
        src.limit(savedPos + length)
        staging.put(src)
        src.limit(savedLim)
        src.position(savedPos)
        staging.flip()
        return staging
    }

    private fun applyPlaybackThreadHighPerf(enabled: Boolean) {
        runCatching {
            Process.setThreadPriority(
                if (enabled) Process.THREAD_PRIORITY_URGENT_AUDIO else Process.THREAD_PRIORITY_AUDIO,
            )
        }
        if (UsbDacNative.isLibraryLoaded) {
            runCatching { UsbDacNative.nativeSetPlaybackThreadHighPerf(enabled) }
        }
    }
}
