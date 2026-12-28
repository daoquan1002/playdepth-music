/** LdacFormatMatcher — Pure Kotlin LDAC/LHDC sample-rate family, bit-depth, and channel matcher. */
package com.quandot.musicplayer.core.bluetooth.matcher

import com.quandot.musicplayer.core.bluetooth.hiddenapi.BluetoothHiddenApiBridge
import com.quandot.musicplayer.core.bluetooth.model.BitDepthMatchPolicy
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecCapability
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BtBitsPerSample
import com.quandot.musicplayer.core.bluetooth.model.BtChannelMode
import com.quandot.musicplayer.core.bluetooth.model.BtCodecType
import com.quandot.musicplayer.core.bluetooth.model.BtSampleRate
import com.quandot.musicplayer.core.bluetooth.model.BtSourceAudioFormat
import com.quandot.musicplayer.core.bluetooth.model.CodecSwitchRequest
import com.quandot.musicplayer.core.bluetooth.model.LdacAutoMatchSettings
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality

// ═══ Constants ═══
private val ORDER_44_1 = listOf(
    BtSampleRate.HZ_44100,
    BtSampleRate.HZ_88200,
    BtSampleRate.HZ_176400,
    BtSampleRate.HZ_48000,
    BtSampleRate.HZ_96000,
    BtSampleRate.HZ_192000,
)
private val ORDER_88_2 = listOf(
    BtSampleRate.HZ_88200,
    BtSampleRate.HZ_44100,
    BtSampleRate.HZ_176400,
    BtSampleRate.HZ_96000,
    BtSampleRate.HZ_48000,
    BtSampleRate.HZ_192000,
)
private val ORDER_176_4 = listOf(
    BtSampleRate.HZ_176400,
    BtSampleRate.HZ_88200,
    BtSampleRate.HZ_44100,
    BtSampleRate.HZ_192000,
    BtSampleRate.HZ_96000,
    BtSampleRate.HZ_48000,
)
private val ORDER_48 = listOf(
    BtSampleRate.HZ_48000,
    BtSampleRate.HZ_96000,
    BtSampleRate.HZ_192000,
    BtSampleRate.HZ_44100,
    BtSampleRate.HZ_88200,
    BtSampleRate.HZ_176400,
)
private val ORDER_96 = listOf(
    BtSampleRate.HZ_96000,
    BtSampleRate.HZ_48000,
    BtSampleRate.HZ_192000,
    BtSampleRate.HZ_88200,
    BtSampleRate.HZ_44100,
    BtSampleRate.HZ_176400,
)
private val ORDER_192 = listOf(
    BtSampleRate.HZ_192000,
    BtSampleRate.HZ_96000,
    BtSampleRate.HZ_48000,
    BtSampleRate.HZ_176400,
    BtSampleRate.HZ_88200,
    BtSampleRate.HZ_44100,
)

// ═══ Format Matcher ═══
object LdacFormatMatcher {

    fun matchSampleRate(
        sourceRateHz: Int,
        supportedRates: Set<BtSampleRate>,
    ): BtSampleRate? {
        if (supportedRates.isEmpty() || sourceRateHz <= 0) return null
        val preferenceOrder = when (sourceRateHz) {
            44_100, 22_050, 11_025 -> ORDER_44_1
            88_200 -> ORDER_88_2
            176_400, 352_800 -> ORDER_176_4
            48_000, 24_000, 12_000 -> ORDER_48
            96_000 -> ORDER_96
            192_000, 384_000 -> ORDER_192
            else -> if (sourceRateHz % 44_100 == 0) ORDER_88_2 else ORDER_48
        }
        return preferenceOrder.firstOrNull { it in supportedRates }
            ?: supportedRates.minByOrNull { kotlin.math.abs(it.rateHz - sourceRateHz) }
    }

    fun matchBitDepth(
        sourceBits: Int,
        policy: BitDepthMatchPolicy,
        supportedBits: Set<BtBitsPerSample>,
    ): BtBitsPerSample? {
        if (supportedBits.isEmpty()) return null
        val effectiveSource = when {
            sourceBits >= 32 -> 32
            sourceBits >= 24 -> 24
            else -> 16
        }
        val desiredBits = when (policy) {
            BitDepthMatchPolicy.EXACT -> effectiveSource
            BitDepthMatchPolicy.CAP_AT_24_BIT -> effectiveSource.coerceAtMost(24)
            BitDepthMatchPolicy.MINIMUM_32_BIT -> effectiveSource.coerceAtLeast(32)
        }
        return supportedBits
            .filter { it.bits <= desiredBits }
            .maxByOrNull { it.bits }
            ?: supportedBits.minByOrNull { it.bits }
    }

    fun matchChannelMode(
        sourceChannels: Int,
        forceStereo: Boolean,
        supportedChannels: Set<BtChannelMode>,
    ): BtChannelMode? {
        if (supportedChannels.isEmpty()) return null
        val desired = if (forceStereo || sourceChannels >= 2) BtChannelMode.STEREO else BtChannelMode.MONO
        return desired.takeIf { it in supportedChannels } ?: supportedChannels.firstOrNull()
    }

    fun computeTargetRequest(
        source: BtSourceAudioFormat,
        current: BluetoothCodecConfigSnapshot?,
        capabilities: List<BluetoothCodecCapability>,
        settings: LdacAutoMatchSettings,
    ): CodecSwitchRequest? {
        if (!settings.autoMatchEnabled) return null
        val targetCap = resolveAutoMatchCapability(current, capabilities, settings.autoSwitchToLdac)
            ?: return null

        val targetRate = if (settings.matchSampleRate) {
            matchSampleRate(source.sampleRateHz, targetCap.sampleRates)
        } else {
            current?.sampleRate?.takeIf { it in targetCap.sampleRates }
        }
        val targetBits = if (settings.matchBitDepth) {
            matchBitDepth(source.bitDepth, settings.bitDepthPolicy, targetCap.bitsPerSample)
        } else {
            current?.bitsPerSample?.takeIf { it in targetCap.bitsPerSample }
        }
        val targetChannel = matchChannelMode(source.channelCount, settings.forceStereo, targetCap.channelModes)
        val targetQuality = settings.preferredLdacQuality

        val candidate = CodecSwitchRequest(
            codecType = targetCap.codecType,
            sampleRate = targetRate,
            bitsPerSample = targetBits,
            channelMode = targetChannel,
            ldacQuality = targetQuality,
        )
        return candidate.takeUnless { isAlreadyMatched(current, it) }
    }

    fun isAlreadyMatched(
        current: BluetoothCodecConfigSnapshot?,
        target: CodecSwitchRequest,
    ): Boolean {
        if (current == null) return false
        val codecMatch = target.codecType == null || current.codecType == target.codecType
        val rateMatch = target.sampleRate == null || current.sampleRate == target.sampleRate
        val bitsMatch = target.bitsPerSample == null || current.bitsPerSample == target.bitsPerSample
        val channelMatch = target.channelMode == null || current.channelMode == target.channelMode
        val qualityMatch = target.ldacQuality == null ||
            target.ldacQuality == LdacQuality.UNCHANGED ||
            current.ldacQuality == target.ldacQuality
        return codecMatch && rateMatch && bitsMatch && channelMatch && qualityMatch
    }

    fun pickBestCapability(
        capabilities: List<BluetoothCodecCapability>,
        codecType: BtCodecType,
        current: BluetoothCodecConfigSnapshot? = null,
    ): BluetoothCodecCapability? {
        val matching = capabilities.filter { it.codecType == codecType }
        if (matching.isEmpty()) return null
        if (matching.size == 1) return matching.first()
        if (current?.codecType == codecType) {
            matching.firstOrNull {
                (current.rawCodecType >= 0 && it.rawCodecType == current.rawCodecType) ||
                    (current.extendedCodecId != null && it.extendedCodecId == current.extendedCodecId)
            }?.let { return it }
        }
        return matching.maxWithOrNull(
            compareBy<BluetoothCodecCapability> { BluetoothHiddenApiBridge.inferLhdcVersion(it.extendedCodecName) }
                .thenBy { it.sampleRates.maxOfOrNull { rate -> rate.rateHz } ?: 0 }
                .thenBy { it.bitsPerSample.maxOfOrNull { bits -> bits.bits } ?: 0 },
        )
    }

    fun buildTargetConfig(
        current: BluetoothCodecConfigSnapshot?,
        request: CodecSwitchRequest,
        capabilities: List<BluetoothCodecCapability>,
    ): BluetoothCodecConfigSnapshot {
        val targetCodec = request.codecType ?: current?.codecType ?: BtCodecType.LDAC
        val cap = pickBestCapability(capabilities, targetCodec, current)
        val sameCodec = current?.codecType == targetCodec
        val rate = request.sampleRate
            ?: current?.sampleRate?.takeIf { cap == null || cap.sampleRates.isEmpty() || it in cap.sampleRates }
            ?: cap?.sampleRates?.firstOrNull()
        val bits = request.bitsPerSample
            ?: current?.bitsPerSample?.takeIf { cap == null || cap.bitsPerSample.isEmpty() || it in cap.bitsPerSample }
            ?: cap?.bitsPerSample?.firstOrNull()
        val channel = request.channelMode
            ?: current?.channelMode?.takeIf { cap == null || cap.channelModes.isEmpty() || it in cap.channelModes }
            ?: cap?.channelModes?.firstOrNull()
        val quality = when {
            !targetCodec.isHiResAutoMatchCodec -> LdacQuality.UNCHANGED
            request.ldacQuality == null || request.ldacQuality == LdacQuality.UNCHANGED ->
                if (sameCodec) current.ldacQuality else LdacQuality.UNCHANGED
            else -> request.ldacQuality
        }
        val resolvedExtName = cap?.extendedCodecName ?: current?.takeIf { sameCodec }?.extendedCodecName
        val sp1 = resolveTargetSpecific1(targetCodec, quality, sameCodec, current, resolvedExtName)
        return BluetoothCodecConfigSnapshot(
            codecType = targetCodec,
            sampleRate = rate,
            bitsPerSample = bits,
            channelMode = channel,
            ldacQuality = quality,
            codecSpecific1 = sp1,
            codecSpecific2 = if (sameCodec) current.codecSpecific2 else 0L,
            codecSpecific3 = if (sameCodec) current.codecSpecific3 else 0L,
            codecSpecific4 = if (sameCodec) current.codecSpecific4 else 0L,
            rawCodecType = cap?.rawCodecType ?: current?.takeIf { sameCodec }?.rawCodecType ?: -1,
            extendedCodecName = resolvedExtName,
            extendedCodecId = cap?.extendedCodecId ?: current?.takeIf { sameCodec }?.extendedCodecId,
        )
    }

    // ═══ Private Helpers ═══

    private fun resolveAutoMatchCapability(
        current: BluetoothCodecConfigSnapshot?,
        capabilities: List<BluetoothCodecCapability>,
        autoSwitchToHiRes: Boolean,
    ): BluetoothCodecCapability? {
        val currentType = current?.codecType
        if (currentType != null && currentType.isHiResAutoMatchCodec) {
            return pickBestCapability(capabilities, currentType, current)
        }
        if (!autoSwitchToHiRes) return null
        return pickBestCapability(capabilities, BtCodecType.LDAC, current)
            ?: pickBestCapability(capabilities, BtCodecType.LHDC, current)
    }

    private fun resolveTargetSpecific1(
        targetCodec: BtCodecType,
        quality: LdacQuality,
        sameCodec: Boolean,
        current: BluetoothCodecConfigSnapshot?,
        extendedCodecName: String?,
    ): Long {
        if (!targetCodec.isHiResAutoMatchCodec) return 0L
        if (quality == LdacQuality.UNCHANGED) {
            return if (sameCodec) current?.codecSpecific1 ?: 0L else 0L
        }
        if (targetCodec == BtCodecType.LDAC) {
            return quality.codecSpecific1 ?: 0L
        }
        val baseSp1 = if (sameCodec) current?.codecSpecific1 ?: 0L else 0L
        val version = BluetoothHiddenApiBridge.inferLhdcVersion(extendedCodecName)
        return BluetoothHiddenApiBridge.encodeLhdcQuality(quality, baseSp1, version)
    }
}
