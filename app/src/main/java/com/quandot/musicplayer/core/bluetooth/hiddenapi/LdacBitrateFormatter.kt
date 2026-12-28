/** LdacBitrateFormatter — Sample-rate-family-accurate LDAC/LHDC bitrate labels and codec summaries. */
package com.quandot.musicplayer.core.bluetooth.hiddenapi

import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BtCodecType
import com.quandot.musicplayer.core.bluetooth.model.BtSampleRate
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality

// ═══ Constants ═══
private const val LABEL_ABR = "Adaptive (ABR)"
private const val LABEL_UNCHANGED = "Unchanged"
private const val LHDC_QUALITY_INDEX_MASK = 0xFFL
private const val LHDC_QUALITY_IDX_HIGH = 7L
private const val LHDC_QUALITY_IDX_HIGH1 = 8L
private const val LHDC_VERSION_5 = 5

// ═══ Formatter ═══
object LdacBitrateFormatter {

    fun formatBitrateLabel(
        quality: LdacQuality,
        sampleRate: BtSampleRate?,
        codecType: BtCodecType = BtCodecType.LDAC,
        extendedCodecName: String? = null,
        codecSpecific1: Long = 0L,
        abrLabel: String = LABEL_ABR,
    ): String {
        if (codecType == BtCodecType.LHDC) {
            return formatLhdcBitrateLabel(quality, extendedCodecName, codecSpecific1, abrLabel)
        }
        return when (quality) {
            LdacQuality.BEST_EFFORT -> abrLabel
            LdacQuality.UNCHANGED -> LABEL_UNCHANGED
            LdacQuality.HIGH -> when (sampleRate?.is441Family) {
                true -> "909 kbps"
                false -> "990 kbps"
                null -> "990/909 kbps"
            }
            LdacQuality.MID -> when (sampleRate?.is441Family) {
                true -> "606 kbps"
                false -> "660 kbps"
                null -> "660/606 kbps"
            }
            LdacQuality.LOW -> when (sampleRate?.is441Family) {
                true -> "303 kbps"
                false -> "330 kbps"
                null -> "330/303 kbps"
            }
        }
    }

    fun formatQualityOptionLabel(
        quality: LdacQuality,
        sampleRate: BtSampleRate?,
        codecType: BtCodecType = BtCodecType.LDAC,
        extendedCodecName: String? = null,
        codecSpecific1: Long = 0L,
    ): String {
        val bitrate = formatBitrateLabel(quality, sampleRate, codecType, extendedCodecName, codecSpecific1)
        return when (quality) {
            LdacQuality.HIGH -> "High ($bitrate)"
            LdacQuality.MID -> "Balanced ($bitrate)"
            LdacQuality.LOW -> "Connection ($bitrate)"
            LdacQuality.BEST_EFFORT -> LABEL_ABR
            LdacQuality.UNCHANGED -> "Keep current"
        }
    }

    fun formatConnectedCodecLine(
        config: BluetoothCodecConfigSnapshot?,
        abrLabel: String = LABEL_ABR,
    ): String? {
        if (config == null) return null
        val codecLabel = config.extendedCodecName?.takeIf { it.isNotBlank() } ?: config.codecType.displayLabel
        val bitRatePart = when {
            config.bitsPerSample != null && config.sampleRate != null ->
                "${config.bitsPerSample.displayLabel}/${config.sampleRate.displayLabel}"
            config.bitsPerSample != null -> config.bitsPerSample.displayLabel
            config.sampleRate != null -> config.sampleRate.displayLabel
            else -> null
        }
        val parts = buildList {
            if (codecLabel != BtCodecType.UNKNOWN.displayLabel || bitRatePart != null) {
                add(codecLabel)
            }
            bitRatePart?.let { add(it) }
            config.channelMode?.let { add(it.displayLabel) }
            if (config.codecType.isHiResAutoMatchCodec && config.ldacQuality != LdacQuality.UNCHANGED) {
                add(
                    formatBitrateLabel(
                        quality = config.ldacQuality,
                        sampleRate = config.sampleRate,
                        codecType = config.codecType,
                        extendedCodecName = config.extendedCodecName,
                        codecSpecific1 = config.codecSpecific1,
                        abrLabel = abrLabel,
                    ),
                )
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun formatSummary(config: BluetoothCodecConfigSnapshot?): String {
        if (config == null) return "—"
        return buildList {
            add(config.extendedCodecName?.takeIf { it.isNotBlank() } ?: config.codecType.displayLabel)
            config.sampleRate?.let { add(it.displayLabel) }
            config.bitsPerSample?.let { add(it.displayLabel) }
            config.channelMode?.let { add(it.displayLabel) }
            if (config.codecType.isHiResAutoMatchCodec && config.ldacQuality != LdacQuality.UNCHANGED) {
                add(
                    formatBitrateLabel(
                        quality = config.ldacQuality,
                        sampleRate = config.sampleRate,
                        codecType = config.codecType,
                        extendedCodecName = config.extendedCodecName,
                        codecSpecific1 = config.codecSpecific1,
                    ),
                )
            }
        }.joinToString(" • ")
    }

    // ═══ Private Helpers ═══

    private fun formatLhdcBitrateLabel(
        quality: LdacQuality,
        extendedCodecName: String?,
        codecSpecific1: Long,
        abrLabel: String = LABEL_ABR,
    ): String = when (quality) {
        LdacQuality.BEST_EFFORT -> abrLabel
        LdacQuality.UNCHANGED -> LABEL_UNCHANGED
        LdacQuality.HIGH -> {
            val rawIdx = codecSpecific1 and LHDC_QUALITY_INDEX_MASK
            val version = BluetoothHiddenApiBridge.inferLhdcVersion(extendedCodecName)
            when {
                rawIdx == LHDC_QUALITY_IDX_HIGH1 || version >= LHDC_VERSION_5 -> "1000 kbps"
                rawIdx == LHDC_QUALITY_IDX_HIGH || version in 1 until LHDC_VERSION_5 -> "900 kbps"
                else -> "900/1000 kbps"
            }
        }
        LdacQuality.MID -> "500 kbps"
        LdacQuality.LOW -> "400 kbps"
    }
}
