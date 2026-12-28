/** SettingsUsbDacPages — Audio output device menu and USB DAC driver/DSP settings pages. */
package com.quandot.musicplayer.feature.settings.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.UsbDacNative
import com.quandot.musicplayer.core.audio.UsbDacStatus
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.feature.settings.ui.components.SettingsActionRow
import com.quandot.musicplayer.feature.settings.ui.components.SettingsCategoryButton
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSectionCard
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSubPageScaffold
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSwitchRow
import com.quandot.musicplayer.feature.settings.ui.components.rememberIsTabletSettingsViewport

// ═══ Constants & Shapes ═══
internal const val DEFAULT_USB_WARMUP_MS = 500

internal const val DEFAULT_USB_IDLE_TIMEOUT_SEC = 15

internal const val DEFAULT_USB_MAX_VOLUME_STEPS = 100

internal val USB_WARMUP_OPTIONS_MS = listOf(0, 300, 500, 1000, 2000)

internal val USB_WARMUP_LABELS = listOf("0s", "0.3s", "0.5s", "1s", "2s")

internal val USB_IDLE_TIMEOUT_OPTIONS_SEC = listOf(0, 5, 15, 30, 60)

internal val USB_IDLE_TIMEOUT_LABELS = listOf("0s", "5s", "15s", "30s", "60s")

internal val USB_VOLUME_STEP_OPTIONS = listOf(20, 40, 50, 100)

internal val USB_VOLUME_STEP_LABELS = listOf("20", "40", "50", "100")

internal val USB_DSD_MODE_OPTIONS = listOf(
    UsbDacNative.DSD_MODE_AUTO,
    UsbDacNative.DSD_MODE_NATIVE,
    UsbDacNative.DSD_MODE_DOP,
    UsbDacNative.DSD_MODE_PCM_DECIMATE,
)

internal val USB_DSD_GAIN_OPTIONS_DB = listOf(0.0f, 3.0f, 6.0f)

internal val USB_DSD_GAIN_LABELS = listOf("0 dB", "+3 dB", "+6 dB")

internal val USB_RESAMPLER_QUALITY_OPTIONS = listOf(
    UsbDacNative.RESAMPLER_QUALITY_MEDIUM,
    UsbDacNative.RESAMPLER_QUALITY_HIGH,
    UsbDacNative.RESAMPLER_QUALITY_ULTRA,
)

internal val USB_PERMISSION_BUTTON_SHAPE = RoundedCornerShape(16.dp)

// ═══ Audio & USB DAC Pages ═══
@Composable
internal fun AudioSubPageContent(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    onOpenBluetooth: () -> Unit,
    onOpenUsbDac: () -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "audio_menu_speaker", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
            SettingsCategoryButton(
                icon = Icons.AutoMirrored.Outlined.VolumeUp,
                title = stringResource(R.string.dsp_device_speaker),
                enabled = false,
                onClick = {},
            )
        }
        item(key = "audio_menu_headphones", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
            SettingsCategoryButton(
                icon = Icons.Outlined.Headphones,
                title = stringResource(R.string.dsp_device_wired),
                enabled = false,
                onClick = {},
            )
        }
        item(key = "audio_menu_bluetooth", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
            SettingsCategoryButton(
                icon = Icons.Outlined.Bluetooth,
                title = stringResource(R.string.dsp_device_bluetooth),
                onClick = onOpenBluetooth,
            )
        }
        item(key = "audio_menu_usb_dac", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
            SettingsCategoryButton(
                icon = Icons.Default.Usb,
                title = stringResource(R.string.dsp_device_usb_dac),
                onClick = onOpenUsbDac,
            )
        }
    }
}

@Composable
internal fun AudioUsbDacSettingsPage(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onOpenUsbDacStats: () -> Unit,
    onBackClick: () -> Unit,
) {
    val audioOutputState by viewModel.audioOutputState.collectAsStateWithLifecycle()
    val layout = rememberAdaptiveLayoutInfo()
    val isTabletViewport = rememberIsTabletSettingsViewport()
    val listState = rememberLazyListState()

    SettingsSubPageScaffold(
        title = stringResource(R.string.dsp_device_usb_dac),
        safeInsets = safeInsets,
        safeStart = safeStart,
        safeEnd = safeEnd,
        onBackClick = onBackClick,
    ) { contentModifier, contentPadding ->
        Box(modifier = contentModifier) {
            val useTwoPane = isTabletViewport && (layout.screenWidthDp >= 600)
            if (useTwoPane) {
                val layoutDir = LocalLayoutDirection.current
                val startPad = contentPadding.calculateStartPadding(layoutDir)
                val endPad = contentPadding.calculateEndPadding(layoutDir)
                val topPad = contentPadding.calculateTopPadding()
                val bottomPad = contentPadding.calculateBottomPadding()
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentPadding = PaddingValues(start = startPad, top = topPad, bottom = bottomPad),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        item(key = "usb_dac_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
                            UsbDacControlCard(
                                viewModel = viewModel,
                                audioOutputState = audioOutputState,
                                onOpenUsbDacStats = onOpenUsbDacStats,
                            )
                        }
                    }
                    if (audioOutputState.directEnabled) {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            contentPadding = PaddingValues(end = endPad, top = topPad, bottom = bottomPad),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            item(key = "usb_dsp_dsd_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
                                UsbDacDspCard(viewModel = viewModel, audioOutputState = audioOutputState)
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = contentPadding,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    item(key = "usb_dac_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
                        UsbDacControlCard(
                            viewModel = viewModel,
                            audioOutputState = audioOutputState,
                            onOpenUsbDacStats = onOpenUsbDacStats,
                        )
                    }
                    if (audioOutputState.directEnabled) {
                        item(key = "usb_dsp_dsd_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
                            UsbDacDspCard(viewModel = viewModel, audioOutputState = audioOutputState)
                        }
                    }
                }
            }
        }
    }
}

// ═══ USB DAC Cards & Helpers ═══
@Composable
internal fun UsbDacControlCard(
    viewModel: MusicViewModel,
    audioOutputState: AudioOutputUiState,
    onOpenUsbDacStats: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)
    val dacAnimationsEnabled = LocalMotionConfig.current.value.animationsEnabled

    SettingsSectionCard(title = stringResource(R.string.settings_usb_dac_section_title)) {
        Spacer(modifier = Modifier.height(6.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_usb_dac_title),
            subtitle = buildUsbDacSubtitle(audioOutputState),
            checked = audioOutputState.directEnabled,
            onCheckedChange = { viewModel.setUsbDirectEnabled(it) },
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 4.dp))

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_usb_stats_btn_title),
            subtitle = null,
            trailingContent = {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
            onClick = onOpenUsbDacStats,
        )

        AnimatedVisibility(
            visible = audioOutputState.directEnabled,
            enter = M3Motion.expandableEnter(dacAnimationsEnabled),
            exit = M3Motion.expandableExit(dacAnimationsEnabled),
        ) {
            Column {
                HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 4.dp))
                SettingsSwitchRow(
                    icon = null,
                    title = stringResource(R.string.settings_usb_keep_alive_title),
                    subtitle = stringResource(R.string.settings_usb_keep_alive_desc),
                    checked = audioOutputState.keepAliveAudioEnabled,
                    onCheckedChange = { viewModel.setUsbKeepAliveAudioEnabled(it) },
                )

                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )

                val selectedWarmUpIdx = USB_WARMUP_OPTIONS_MS.indexOf(audioOutputState.warmUpMs)
                    .takeIf { it >= 0 }
                    ?: USB_WARMUP_OPTIONS_MS.indices.minByOrNull { abs(USB_WARMUP_OPTIONS_MS[it] - audioOutputState.warmUpMs) }
                    ?: 2
                SettingsLabeledSegmentedGroup(
                    title = stringResource(R.string.settings_usb_warmup_title),
                    description = stringResource(R.string.settings_usb_warmup_desc),
                    options = USB_WARMUP_LABELS,
                    selectedIndex = selectedWarmUpIdx,
                    onSelect = { idx ->
                        viewModel.setUsbWarmUpMs(USB_WARMUP_OPTIONS_MS.getOrElse(idx) { DEFAULT_USB_WARMUP_MS })
                    },
                )

                Spacer(modifier = Modifier.height(14.dp))

                val selectedIdleIdx = USB_IDLE_TIMEOUT_OPTIONS_SEC.indexOf(audioOutputState.idleTimeoutSec)
                    .takeIf { it >= 0 }
                    ?: USB_IDLE_TIMEOUT_OPTIONS_SEC.indices.minByOrNull {
                        abs(USB_IDLE_TIMEOUT_OPTIONS_SEC[it] - audioOutputState.idleTimeoutSec)
                    } ?: 2
                SettingsLabeledSegmentedGroup(
                    title = stringResource(R.string.settings_usb_idle_timeout_title),
                    description = stringResource(R.string.settings_usb_idle_timeout_desc),
                    options = USB_IDLE_TIMEOUT_LABELS,
                    selectedIndex = selectedIdleIdx,
                    onSelect = { idx ->
                        viewModel.setUsbIdleTimeoutSec(
                            USB_IDLE_TIMEOUT_OPTIONS_SEC.getOrElse(idx) { DEFAULT_USB_IDLE_TIMEOUT_SEC },
                        )
                    },
                )

                Spacer(modifier = Modifier.height(14.dp))

                val selectedStepIdx = USB_VOLUME_STEP_OPTIONS.indexOf(audioOutputState.maxVolumeSteps).takeIf { it >= 0 } ?: 3
                SettingsLabeledSegmentedGroup(
                    title = stringResource(R.string.settings_usb_vol_steps_title),
                    options = USB_VOLUME_STEP_LABELS,
                    selectedIndex = selectedStepIdx,
                    onSelect = { idx ->
                        viewModel.setUsbMaxVolumeSteps(
                            USB_VOLUME_STEP_OPTIONS.getOrElse(idx) { DEFAULT_USB_MAX_VOLUME_STEPS },
                        )
                    },
                )
            }
        }

        AnimatedVisibility(
            visible = (audioOutputState.dacStatus == UsbDacStatus.PERMISSION_REQUIRED) && audioOutputState.directEnabled,
            enter = M3Motion.expandableEnter(dacAnimationsEnabled),
            exit = M3Motion.expandableExit(dacAnimationsEnabled),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clip(USB_PERMISSION_BUTTON_SHAPE)
                    .background(colorScheme.primaryContainer)
                    .clickable { viewModel.requestUsbDacPermission() }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.settings_usb_dac_grant_permission),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onPrimaryContainer,
                )
                Icon(
                    imageVector = Icons.Default.Usb,
                    contentDescription = null,
                    tint = colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun UsbDacDspCard(
    viewModel: MusicViewModel,
    audioOutputState: AudioOutputUiState,
) {
    SettingsSectionCard(title = stringResource(R.string.settings_usb_dsp_section_title)) {
        Spacer(modifier = Modifier.height(10.dp))

        SettingsLabeledSegmentedGroup(
            title = stringResource(R.string.settings_usb_dsd_mode_title),
            description = stringResource(R.string.settings_usb_dsd_mode_desc),
            options = listOf(
                stringResource(R.string.settings_usb_dsd_mode_auto),
                stringResource(R.string.settings_usb_dsd_mode_native),
                stringResource(R.string.settings_usb_dsd_mode_dop),
                stringResource(R.string.settings_usb_dsd_mode_pcm),
            ),
            selectedIndex = USB_DSD_MODE_OPTIONS.indexOf(audioOutputState.dsdMode).takeIf { it >= 0 } ?: 0,
            onSelect = { idx ->
                viewModel.setUsbDsdMode(USB_DSD_MODE_OPTIONS.getOrElse(idx) { UsbDacNative.DSD_MODE_AUTO })
            },
        )

        Spacer(modifier = Modifier.height(14.dp))

        SettingsLabeledSegmentedGroup(
            title = stringResource(R.string.settings_usb_dsd_gain_title),
            description = stringResource(R.string.settings_usb_dsd_gain_desc),
            options = USB_DSD_GAIN_LABELS,
            selectedIndex = USB_DSD_GAIN_OPTIONS_DB.indices.minByOrNull { idx ->
                abs(USB_DSD_GAIN_OPTIONS_DB[idx] - audioOutputState.dsdGainCompensationDb)
            } ?: 2,
            onSelect = { idx ->
                viewModel.setUsbDsdGainCompensationDb(USB_DSD_GAIN_OPTIONS_DB.getOrElse(idx) { 6.0f })
            },
        )

        Spacer(modifier = Modifier.height(14.dp))

        SettingsLabeledSegmentedGroup(
            title = stringResource(R.string.settings_usb_resampler_title),
            description = stringResource(R.string.settings_usb_resampler_desc),
            options = listOf(
                stringResource(R.string.settings_usb_resampler_medium),
                stringResource(R.string.settings_usb_resampler_high),
                stringResource(R.string.settings_usb_resampler_ultra),
            ),
            selectedIndex = USB_RESAMPLER_QUALITY_OPTIONS.indexOf(audioOutputState.resamplerQuality).takeIf { it >= 0 } ?: 1,
            onSelect = { idx ->
                viewModel.setUsbResamplerQuality(
                    USB_RESAMPLER_QUALITY_OPTIONS.getOrElse(idx) { UsbDacNative.RESAMPLER_QUALITY_HIGH },
                )
            },
        )

        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f),
            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_usb_dither_title),
            subtitle = stringResource(R.string.settings_usb_dither_desc),
            checked = audioOutputState.ditherEnabled,
            onCheckedChange = { viewModel.setUsbDitherEnabled(it) },
        )
    }
}

@Composable
internal fun buildUsbDacSubtitle(audioOutputState: AudioOutputUiState): String {
    if (!audioOutputState.directEnabled) {
        return stringResource(R.string.settings_usb_dac_desc_disconnected)
    }
    return when (audioOutputState.dacStatus) {
        UsbDacStatus.STREAMING, UsbDacStatus.PAUSED -> {
            val modeText = audioOutputState.audioPathBadge.ifBlank {
                stringResource(
                    if (audioOutputState.dacStatus == UsbDacStatus.PAUSED) R.string.usb_stats_status_paused
                    else R.string.usb_stats_status_streaming,
                )
            }
            val wireText = audioOutputState.wireFormatLabel.ifBlank {
                val rateLabel = AudioSpecsHelper.formatKhz(audioOutputState.wireSampleRate)
                    .ifBlank { "${audioOutputState.wireSampleRate} Hz" }
                "$rateLabel / ${audioOutputState.wireBitDepth}-bit"
            }
            stringResource(
                R.string.settings_usb_dac_desc_streaming_mode,
                audioOutputState.deviceName,
                modeText,
                wireText,
            )
        }
        UsbDacStatus.READY -> stringResource(
            R.string.settings_usb_dac_desc_ready,
            audioOutputState.deviceName,
            audioOutputState.uacVersionLabel.ifBlank { "USB" },
        )
        UsbDacStatus.PERMISSION_REQUIRED -> stringResource(
            R.string.settings_usb_dac_desc_permission,
            audioOutputState.deviceName,
        )
        UsbDacStatus.ERROR -> {
            val errorDesc = audioOutputState.errorMessage ?: stringResource(R.string.usb_stats_status_error)
            "${audioOutputState.deviceName}: $errorDesc"
        }
        UsbDacStatus.DISCONNECTED -> stringResource(R.string.settings_usb_dac_desc_disconnected)
    }
}
