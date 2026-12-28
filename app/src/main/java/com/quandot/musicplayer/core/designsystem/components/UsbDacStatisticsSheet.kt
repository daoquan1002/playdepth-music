/** UsbDacStatisticsSheet — Reusable USB DAC hardware & signal-path telemetry cards. */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.ActiveDspStage
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.audio.UsbDacStatus

import com.quandot.musicplayer.core.model.EqMode

// ═══ Shared Statistics Cards ═══
fun LazyListScope.usbDacStatisticsItems(
    audioOutputState: AudioOutputUiState,
    cardColor: Color? = null,
) {
    usbDacStatisticsPrimaryItems(audioOutputState = audioOutputState, cardColor = cardColor)
    usbDacStatisticsSecondaryItems(audioOutputState = audioOutputState, cardColor = cardColor)
}

fun LazyListScope.usbDacStatisticsPrimaryItems(
    audioOutputState: AudioOutputUiState,
    cardColor: Color? = null,
) {
    item(key = "usb_stats_hardware", contentType = "usb_stats_card") {
        val noneText = stringResource(R.string.usb_stats_none)
        val supportedText = stringResource(R.string.usb_stats_supported)
        val unsupportedText = stringResource(R.string.usb_stats_unsupported)
        val isConnected = (audioOutputState.dacStatus == UsbDacStatus.READY) ||
            (audioOutputState.dacStatus == UsbDacStatus.PAUSED) ||
            (audioOutputState.dacStatus == UsbDacStatus.STREAMING)
        val statusText = when (audioOutputState.dacStatus) {
            UsbDacStatus.STREAMING -> stringResource(R.string.usb_stats_status_streaming)
            UsbDacStatus.PAUSED -> stringResource(R.string.usb_stats_status_paused)
            UsbDacStatus.READY -> stringResource(R.string.usb_stats_status_ready)
            UsbDacStatus.PERMISSION_REQUIRED -> stringResource(R.string.usb_stats_status_permission)
            UsbDacStatus.ERROR -> stringResource(R.string.usb_stats_status_error)
            UsbDacStatus.DISCONNECTED -> stringResource(R.string.usb_stats_status_disconnected)
        }
        val badgeContainer = when (audioOutputState.dacStatus) {
            UsbDacStatus.STREAMING, UsbDacStatus.PAUSED, UsbDacStatus.READY -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            UsbDacStatus.ERROR -> MaterialTheme.colorScheme.errorContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHighest
        }
        val badgeContent = when (audioOutputState.dacStatus) {
            UsbDacStatus.STREAMING, UsbDacStatus.PAUSED, UsbDacStatus.READY -> MaterialTheme.colorScheme.primary
            UsbDacStatus.ERROR -> MaterialTheme.colorScheme.onErrorContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }

        UsbStatsSectionCard(
            title = stringResource(R.string.usb_stats_section_hardware),
            badgeText = statusText,
            badgeContainerColor = badgeContainer,
            badgeContentColor = badgeContent,
            containerColor = cardColor ?: MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Spacer(modifier = Modifier.height(10.dp))
            val deviceLabel = if (audioOutputState.deviceName.isNotBlank()) {
                val vidPid = if ((audioOutputState.vendorId != 0) || (audioOutputState.productId != 0)) {
                    String.format(Locale.US, " (%04X:%04X)", audioOutputState.vendorId, audioOutputState.productId)
                } else ""
                audioOutputState.deviceName + vidPid
            } else {
                noneText
            }
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_device),
                value = deviceLabel,
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_protocol),
                value = audioOutputState.uacVersionLabel.ifBlank { noneText },
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_native_dsd),
                value = if (isConnected) {
                    if (audioOutputState.supportsNativeDsd) supportedText else unsupportedText
                } else noneText,
                highlight = isConnected && audioOutputState.supportsNativeDsd,
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_dop),
                value = if (isConnected) {
                    if (audioOutputState.supportsDop) supportedText else unsupportedText
                } else noneText,
                highlight = isConnected && audioOutputState.supportsDop,
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_max_dsd),
                value = if (isConnected && (audioOutputState.maxDsdRate > 0)) {
                    "DSD${audioOutputState.maxDsdRate}"
                } else noneText,
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_supported_rates),
                value = if (audioOutputState.supportedSampleRates.isNotEmpty()) {
                    formatSampleRateList(audioOutputState.supportedSampleRates)
                } else noneText,
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_supported_bits),
                value = if (audioOutputState.supportedBitDepths.isNotEmpty()) {
                    audioOutputState.supportedBitDepths.joinToString(", ") { "$it-bit" }
                } else noneText,
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_max_channels),
                value = if (isConnected) "${audioOutputState.maxSupportedChannels} ch" else noneText,
            )
        }
    }

    item(key = "usb_stats_pipeline", contentType = "usb_stats_card") {
        val idleText = stringResource(R.string.usb_stats_idle)
        val routeBadge = audioOutputState.audioPathBadge.ifBlank { idleText }
        val isBitExact = audioOutputState.isDirectStreaming && audioOutputState.isBitExactRoute

        UsbStatsSectionCard(
            title = stringResource(R.string.usb_stats_section_stream),
            badgeText = routeBadge,
            badgeContainerColor = if (isBitExact) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            } else if (audioOutputState.isDirectStreaming) {
                MaterialTheme.colorScheme.tertiaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest
            },
            badgeContentColor = if (isBitExact) {
                MaterialTheme.colorScheme.primary
            } else if (audioOutputState.isDirectStreaming) {
                MaterialTheme.colorScheme.onTertiaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            containerColor = cardColor ?: MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Spacer(modifier = Modifier.height(10.dp))
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_source_format),
                value = audioOutputState.sourceSpecs.ifBlank { idleText },
            )
            UsbStatDivider()
            val dacOutputText = if (audioOutputState.isDirectStreaming && audioOutputState.wireFormatLabel.isNotBlank()) {
                val chSuffix = if (audioOutputState.wireChannels > 0) " • ${audioOutputState.wireChannels} ch" else ""
                "${audioOutputState.wireFormatLabel}$chSuffix"
            } else {
                idleText
            }
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_dac_output),
                value = dacOutputText,
                highlight = audioOutputState.isDirectStreaming,
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_transport_mode),
                value = routeBadge,
            )
            UsbStatDivider()
            val dspStagesText = if (!audioOutputState.isDirectStreaming) {
                idleText
            } else {
                val stageNames = audioOutputState.activeDspStages.map { stage ->
                    when (stage) {
                        ActiveDspStage.DSD_TO_PCM -> "DSD to PCM"
                        ActiveDspStage.RESAMPLED -> "Resampled"
                        ActiveDspStage.DOWNMIXED -> "Downmixed"
                        ActiveDspStage.MONO_TO_STEREO -> "Mono to Stereo"
                        ActiveDspStage.DITHERED -> "Dithered (TPDF)"
                        ActiveDspStage.SW_VOLUME -> "SW Volume (64-bit)"
                        ActiveDspStage.ZERO_PADDED -> "Zero-Padded"
                        ActiveDspStage.FLOAT_TO_PCM -> "Float32 to PCM"
                        ActiveDspStage.PEQ -> if (audioOutputState.activeEqMode == EqMode.PARAMETRIC) {
                            "Parametric EQ (64-bit)"
                        } else {
                            "Graphic EQ (64-bit)"
                        }
                        ActiveDspStage.CROSSFEED -> "Crossfeed (BS2B)"
                        ActiveDspStage.STEREO_TOOLS -> "Balance / Stereo"
                        ActiveDspStage.COMPRESSOR -> "Compressor (64-bit)"
                        ActiveDspStage.SURROUND -> "Surround (64-bit)"
                        ActiveDspStage.LIMITER -> "Soft-Limiter"
                    }
                }
                if (stageNames.isEmpty()) {
                    stringResource(R.string.usb_stats_dsp_none_bypass)
                } else {
                    stageNames.joinToString(", ")
                }
            }
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_dsp_stages),
                value = dspStagesText,
            )
        }
    }
}

fun LazyListScope.usbDacStatisticsSecondaryItems(
    audioOutputState: AudioOutputUiState,
    cardColor: Color? = null,
) {
    item(key = "usb_stats_volume_clock", contentType = "usb_stats_card") {
        val noneText = stringResource(R.string.usb_stats_none)
        val idleText = stringResource(R.string.usb_stats_idle)
        val isConnected = (audioOutputState.dacStatus == UsbDacStatus.READY) ||
            (audioOutputState.dacStatus == UsbDacStatus.PAUSED) ||
            (audioOutputState.dacStatus == UsbDacStatus.STREAMING)

        UsbStatsSectionCard(
            title = stringResource(R.string.usb_stats_section_volume_clock),
            containerColor = cardColor ?: MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Spacer(modifier = Modifier.height(10.dp))
            val hwVolValue = if (!isConnected) {
                noneText
            } else if (audioOutputState.hasHardwareVolume) {
                val rangeStr = String.format(
                    Locale.US,
                    "%.1f..%.1f dB",
                    audioOutputState.hardwareVolumeMinDb256 / 256.0,
                    audioOutputState.hardwareVolumeMaxDb256 / 256.0,
                )
                stringResource(R.string.usb_stats_hw_vol_supported, rangeStr)
            } else {
                stringResource(R.string.usb_stats_hw_vol_sw_fallback)
            }
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_hw_volume),
                value = hwVolValue,
                highlight = isConnected && audioOutputState.hasHardwareVolume,
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_sw_vol_bypass),
                value = if (!isConnected) {
                    noneText
                } else if (audioOutputState.softwareVolumeBypassed) {
                    stringResource(R.string.usb_stats_bypass_active)
                } else {
                    stringResource(R.string.usb_stats_bypass_inactive)
                },
            )
            UsbStatDivider()
            val volLevelText = if (!isConnected) {
                noneText
            } else if (audioOutputState.isMuted) {
                "${audioOutputState.volumeStep} / ${audioOutputState.maxVolumeSteps} (${stringResource(R.string.usb_stats_muted_suffix)})"
            } else {
                "${audioOutputState.volumeStep} / ${audioOutputState.maxVolumeSteps}"
            }
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_volume_level),
                value = volLevelText,
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_clock_sync),
                value = if (audioOutputState.isDirectStreaming) {
                    formatClockSyncLabel(audioOutputState.clockSyncMode, idleText)
                } else {
                    idleText
                },
            )
            UsbStatDivider()
            val fbLockValue = if (!audioOutputState.isDirectStreaming) {
                idleText
            } else if (audioOutputState.feedbackLocked) {
                stringResource(R.string.usb_stats_locked)
            } else {
                stringResource(R.string.usb_stats_unlocked)
            }
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_fb_lock),
                value = fbLockValue,
                highlight = audioOutputState.isDirectStreaming && audioOutputState.feedbackLocked,
            )
            UsbStatDivider()
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_fb_drift),
                value = if (audioOutputState.isDirectStreaming) {
                    String.format(Locale.US, "%+.1f ppm", audioOutputState.clockDriftPpmX10 / 10.0)
                } else idleText,
            )
            UsbStatDivider()
            val healthValue = if (audioOutputState.isDirectStreaming) {
                if (audioOutputState.stallCount > 0L) {
                    "${audioOutputState.underrunCount} / ${audioOutputState.stallCount} (max ${audioOutputState.maxStallMs} ms)"
                } else {
                    "${audioOutputState.underrunCount} / ${audioOutputState.stallCount}"
                }
            } else {
                idleText
            }
            UsbStatRow(
                label = stringResource(R.string.usb_stats_label_rt_health),
                value = healthValue,
            )
        }
    }
}
