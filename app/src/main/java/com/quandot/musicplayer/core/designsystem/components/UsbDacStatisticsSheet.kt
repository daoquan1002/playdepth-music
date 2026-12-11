/**
 * UsbDacStatisticsSheet — Reusable USB DAC telemetry cards and Now Playing flyout bottom sheet.
 *
 * @remarks
 * Provides a single source of truth for hardware capabilities, active signal-path telemetry, and
 * hardware capabilities, active signal-path telemetry, and
 * volume/clock-sync diagnostics shared between the full-screen statistics page in
 * [com.quandot.musicplayer.feature.settings.ui.SettingsScreen]
 * and the interactive modal flyout triggered by tapping the USB DAC status badge in
 * [com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSheet].
 *
 * @see com.quandot.musicplayer.feature.settings.ui.SettingsScreen
 * @see com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSheet
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.UsbDacStatus
import com.quandot.musicplayer.core.audio.ActiveDspStage
import com.quandot.musicplayer.core.audio.AudioOutputUiState

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo


// ═══ Constants ═══
private val SHEET_SHAPE_TABLET = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
private val SHEET_SHAPE_PHONE = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

// ═══ Modal Flyout Bottom Sheet (Now Playing) ═══
@Suppress("DestructuringDeclarationWithTooManyEntries")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsbDacStatisticsBottomSheet(
    audioOutputState: AudioOutputUiState,
    onRefresh: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    LaunchedEffect(Unit) {
        onRefresh()
    }

    val (_, screenHeightDp, _, _, _, isTabletOrExpanded) = rememberAdaptiveLayoutInfo()
    val listState = rememberLazyListState()

    AppModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetMaxWidth = if (isTabletOrExpanded) 580.dp else BottomSheetDefaults.SheetMaxWidth,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = if (isTabletOrExpanded) SHEET_SHAPE_TABLET else SHEET_SHAPE_PHONE,
    ) { navBottomPadding ->
        val maxListHeight = (screenHeightDp * 0.68f).coerceIn(160f, 640f).dp

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_usb_stats_screen_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            CircleIconButton(
                onClick = onRefresh,
                icon = Icons.Default.Refresh,
                contentDescription = stringResource(R.string.usb_stats_refresh),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        val sheetCardColor = MaterialTheme.colorScheme.surfaceContainerLow
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .sheetScrollDismissGuard(
                    canScrollBackward = {
                        (listState.firstVisibleItemIndex > 0) || (listState.firstVisibleItemScrollOffset > 0)
                    },
                ) { listState.isScrollInProgress },
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxListHeight + navBottomPadding),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 4.dp,
                    bottom = 20.dp + navBottomPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                usbDacStatisticsItems(
                    audioOutputState = audioOutputState,
                    cardColor = sheetCardColor,
                )
            }
        }
    }
}

// ═══ Shared Statistics Cards (Settings Page + Flyout) ═══
fun LazyListScope.usbDacStatisticsItems(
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
                value = formatClockSyncLabel(audioOutputState.clockSyncMode, idleText),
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
