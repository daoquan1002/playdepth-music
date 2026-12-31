/** BluetoothAudioAutoMatchCard — Card 2 Bluetooth manual codec settings card. */
package com.quandot.musicplayer.feature.settings.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.bluetooth.hiddenapi.LdacBitrateFormatter
import com.quandot.musicplayer.core.bluetooth.matcher.LdacFormatMatcher
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_SMALL_CHIP_SHAPE
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSectionCard
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedPill
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSelectorRow
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSingleChoiceDialog

import com.quandot.musicplayer.core.bluetooth.model.BitDepthMatchPolicy
import com.quandot.musicplayer.core.bluetooth.model.BluetoothAudioUiState
import com.quandot.musicplayer.core.bluetooth.model.BtBitsPerSample
import com.quandot.musicplayer.core.bluetooth.model.BtChannelMode
import com.quandot.musicplayer.core.bluetooth.model.BtCodecType
import com.quandot.musicplayer.core.bluetooth.model.BtSampleRate
import com.quandot.musicplayer.core.bluetooth.model.CodecSwitchRequest
import com.quandot.musicplayer.core.bluetooth.model.LdacAutoMatchSettings
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion

// ═══ Constants ═══
private val BT_PERMISSION_BUTTON_SHAPE = RoundedCornerShape(14.dp)
private val BIT_DEPTH_LABELS = BtBitsPerSample.entries.map { it.displayLabel }
private val CHANNEL_MODE_LABELS = BtChannelMode.entries.map { it.displayLabel }
private val HI_RES_MANUAL_QUALITIES = listOf(
    LdacQuality.HIGH,
    LdacQuality.MID,
    LdacQuality.LOW,
    LdacQuality.BEST_EFFORT,
)

// ═══ Card 2: Bluetooth Manual Codec Settings ═══
@Composable
internal fun BluetoothCodecSettingsCard(
    uiState: BluetoothAudioUiState,
    permanentlyDenied: Boolean,
    onPermissionAction: () -> Unit,
    onRequestSwitch: (CodecSwitchRequest) -> Unit,
    onUpdateSettings: ((LdacAutoMatchSettings) -> LdacAutoMatchSettings) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val snapshot = uiState.snapshot
    val current = snapshot.currentConfig
    val caps = snapshot.selectableCapabilities
    val activeCap = current?.let { LdacFormatMatcher.pickBestCapability(caps, it.codecType, it) }
    val supportedCodecs = caps.map { it.codecType }.toSet()
    val hasInteractiveStatus = snapshot.canReadCodecStatus && current != null
    val allowCapabilityFallback = activeCap == null && caps.isEmpty()
    val controlsEnabled = !uiState.isSwitching
    val isHiResCodec = current?.codecType?.isHiResAutoMatchCodec == true
    val hasMultipleBitDepths = (activeCap?.bitsPerSample?.size ?: 0) > 1
    var showPolicyDialog by remember(hasInteractiveStatus) { mutableStateOf(false) }
    var showQualityDialog by remember(hasInteractiveStatus) { mutableStateOf(false) }

    SettingsSectionCard(
        title = stringResource(R.string.bt_settings_card_title),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        if (!hasInteractiveStatus) {
            Text(
                text = stringResource(R.string.bt_manual_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = stringResource(R.string.bt_manual_codec),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BtCodecType.entries.filter { it != BtCodecType.UNKNOWN }.forEach { codec ->
                    BtOptionChip(
                        label = codec.displayLabel,
                        selected = current.codecType == codec,
                        enabled = controlsEnabled && (supportedCodecs.isEmpty() || codec in supportedCodecs),
                        onClick = { onRequestSwitch(CodecSwitchRequest(codecType = codec)) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.bt_manual_sample_rate),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BtSampleRate.entries.forEach { rate ->
                    BtOptionChip(
                        label = rate.displayLabel,
                        selected = current.sampleRate == rate,
                        enabled = controlsEnabled && ((activeCap != null && rate in activeCap.sampleRates) || allowCapabilityFallback),
                        onClick = { onRequestSwitch(CodecSwitchRequest(sampleRate = rate)) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.bt_manual_bit_depth),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            val enabledBitDepths = BtBitsPerSample.entries.map { bits ->
                controlsEnabled && ((activeCap != null && bits in activeCap.bitsPerSample) || allowCapabilityFallback)
            }
            SettingsSegmentedPill(
                options = BIT_DEPTH_LABELS,
                selectedIndex = BtBitsPerSample.entries.indexOf(current.bitsPerSample).coerceAtLeast(0),
                enabledOptions = enabledBitDepths,
                onSelect = { idx ->
                    val bits = BtBitsPerSample.entries[idx]
                    val allowed = (activeCap != null && bits in activeCap.bitsPerSample) || allowCapabilityFallback
                    if (controlsEnabled && allowed) {
                        onRequestSwitch(CodecSwitchRequest(bitsPerSample = bits))
                    }
                },
            )

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.bt_manual_channel_mode),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            val enabledChannelModes = BtChannelMode.entries.map { ch ->
                controlsEnabled && ((activeCap != null && ch in activeCap.channelModes) || allowCapabilityFallback)
            }
            SettingsSegmentedPill(
                options = CHANNEL_MODE_LABELS,
                selectedIndex = BtChannelMode.entries.indexOf(current.channelMode).coerceAtLeast(0),
                enabledOptions = enabledChannelModes,
                onSelect = { idx ->
                    val ch = BtChannelMode.entries[idx]
                    val allowed = (activeCap != null && ch in activeCap.channelModes) || allowCapabilityFallback
                    if (controlsEnabled && allowed) {
                        onRequestSwitch(CodecSwitchRequest(channelMode = ch))
                    }
                },
            )

            if (isHiResCodec) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = stringResource(R.string.bt_manual_playback_quality),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HI_RES_MANUAL_QUALITIES.forEach { quality ->
                        BtOptionChip(
                            label = localizedQualityOptionLabel(
                                quality = quality,
                                sampleRate = current.sampleRate,
                                codecType = current.codecType,
                                extendedCodecName = current.extendedCodecName,
                                codecSpecific1 = current.codecSpecific1,
                            ),
                            selected = current.ldacQuality == quality,
                            enabled = controlsEnabled,
                            onClick = {
                                onRequestSwitch(
                                    CodecSwitchRequest(
                                        codecType = current.codecType,
                                        ldacQuality = quality,
                                    ),
                                )
                            },
                        )
                    }
                }
            }

            if (hasMultipleBitDepths) {
                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
                SettingsSelectorRow(
                    title = stringResource(R.string.bt_auto_bits_policy_title),
                    selectedLabel = bitDepthPolicyLabel(uiState.settings.bitDepthPolicy),
                    onClick = { showPolicyDialog = true },
                )
            }

            if (isHiResCodec) {
                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(
                        top = if (hasMultipleBitDepths) 4.dp else 12.dp,
                        bottom = 4.dp,
                    ),
                )
                SettingsSelectorRow(
                    title = stringResource(R.string.bt_auto_preferred_quality_title),
                    selectedLabel = localizedQualityOptionLabel(
                        quality = uiState.settings.preferredLdacQuality,
                        sampleRate = current.sampleRate,
                        codecType = current.codecType,
                        extendedCodecName = current.extendedCodecName,
                        codecSpecific1 = current.codecSpecific1,
                    ),
                    onClick = { showQualityDialog = true },
                )
            }
        }

        AnimatedVisibility(
            visible = !uiState.permissionState.isReady,
            enter = M3Motion.expandableEnter(animationsEnabled),
            exit = M3Motion.expandableExit(animationsEnabled),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .clip(BT_PERMISSION_BUTTON_SHAPE)
                    .background(colorScheme.primaryContainer)
                    .clickable(onClick = onPermissionAction)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        if (permanentlyDenied) R.string.bt_perm_open_settings_btn else R.string.bt_perm_grant_btn,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onPrimaryContainer,
                )
                Icon(
                    imageVector = Icons.Outlined.Bluetooth,
                    contentDescription = null,
                    tint = colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }

    if (showPolicyDialog && hasInteractiveStatus) {
        val policies = BitDepthMatchPolicy.entries
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.bt_auto_bits_policy_title),
            options = policies.map { bitDepthPolicyLabel(it) },
            selectedIndex = policies.indexOf(uiState.settings.bitDepthPolicy).coerceAtLeast(0),
            onSelect = { idx ->
                onUpdateSettings { it.copy(bitDepthPolicy = policies[idx]) }
                showPolicyDialog = false
            },
            onDismiss = { showPolicyDialog = false },
        )
    }

    if (showQualityDialog && current != null) {
        val qualities = listOf(LdacQuality.UNCHANGED) + HI_RES_MANUAL_QUALITIES
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.bt_auto_preferred_quality_title),
            options = qualities.map {
                localizedQualityOptionLabel(
                    quality = it,
                    sampleRate = current.sampleRate,
                    codecType = current.codecType,
                    extendedCodecName = current.extendedCodecName,
                    codecSpecific1 = current.codecSpecific1,
                )
            },
            selectedIndex = qualities.indexOf(uiState.settings.preferredLdacQuality).coerceAtLeast(0),
            onSelect = { idx ->
                onUpdateSettings { it.copy(preferredLdacQuality = qualities[idx]) }
                showQualityDialog = false
            },
            onDismiss = { showQualityDialog = false },
        )
    }
}

// ═══ Sub-components & Helpers ═══
@Composable
private fun BtOptionChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val bgColor = if (selected) {
        colorScheme.primaryContainer
    } else {
        colorScheme.surfaceVariant.copy(alpha = 0.5f)
    }
    val textColor = if (selected) {
        colorScheme.onPrimaryContainer
    } else {
        colorScheme.onSurfaceVariant
    }
    Box(
        modifier = Modifier
            .alpha(if (enabled || selected) 1f else 0.42f)
            .clip(SETTINGS_SMALL_CHIP_SHAPE)
            .background(bgColor)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = textColor,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun localizedQualityOptionLabel(
    quality: LdacQuality,
    sampleRate: BtSampleRate?,
    codecType: BtCodecType,
    extendedCodecName: String?,
    codecSpecific1: Long,
): String {
    val bitrate = LdacBitrateFormatter.formatBitrateLabel(
        quality = quality,
        sampleRate = sampleRate,
        codecType = codecType,
        extendedCodecName = extendedCodecName,
        codecSpecific1 = codecSpecific1,
    )
    return when (quality) {
        LdacQuality.HIGH -> stringResource(R.string.bt_quality_high, bitrate)
        LdacQuality.MID -> stringResource(R.string.bt_quality_mid, bitrate)
        LdacQuality.LOW -> stringResource(R.string.bt_quality_low, bitrate)
        LdacQuality.BEST_EFFORT -> stringResource(R.string.bt_quality_abr)
        LdacQuality.UNCHANGED -> stringResource(R.string.bt_quality_keep_current)
    }
}

@Composable
private fun bitDepthPolicyLabel(policy: BitDepthMatchPolicy): String = when (policy) {
    BitDepthMatchPolicy.EXACT -> stringResource(R.string.bt_policy_exact)
    BitDepthMatchPolicy.CAP_AT_24_BIT -> stringResource(R.string.bt_policy_cap_24)
    BitDepthMatchPolicy.MINIMUM_32_BIT -> stringResource(R.string.bt_policy_min_32)
}
