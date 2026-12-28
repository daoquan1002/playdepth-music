/** BluetoothAudioSettingsCards — Connected Device card and LDAC/LHDC Auto-Match card. */
package com.quandot.musicplayer.feature.settings.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.bluetooth.hiddenapi.LdacBitrateFormatter
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSectionCard
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedPill
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSwitchRow

import com.quandot.musicplayer.core.bluetooth.model.BT_WARMUP_OPTIONS_MS
import com.quandot.musicplayer.core.bluetooth.model.BluetoothAudioUiState
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.ConnectedA2dpDeviceSnapshot
import com.quandot.musicplayer.core.bluetooth.model.DEFAULT_BT_WARMUP_MS
import com.quandot.musicplayer.core.bluetooth.model.LdacAutoMatchSettings
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion

// ═══ Constants ═══
private val BT_WARMUP_LABELS = listOf("1s", "1.5s", "2s")

// ═══ Card 1: Connected Device ═══
@Composable
internal fun BluetoothConnectedDeviceCard(
    device: ConnectedA2dpDeviceSnapshot,
    currentConfig: BluetoothCodecConfigSnapshot?,
) {
    val colorScheme = MaterialTheme.colorScheme
    val abrLabel = stringResource(R.string.bt_quality_abr)
    val codecLine = LdacBitrateFormatter.formatConnectedCodecLine(currentConfig, abrLabel = abrLabel)

    SettingsSectionCard(
        title = stringResource(R.string.bt_connected_device_title),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = device.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
            )

            if (device.address.isNotBlank()) {
                Text(
                    text = device.address,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }

            if (!codecLine.isNullOrBlank()) {
                Text(
                    text = codecLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }

            device.batteryLevel?.let { lvl ->
                Text(
                    text = stringResource(R.string.bt_device_battery, lvl),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ═══ Card 3: Auto-Match (LDAC / LHDC) ═══
@Composable
internal fun BluetoothAutoMatchCard(
    uiState: BluetoothAudioUiState,
    onUpdateSettings: ((LdacAutoMatchSettings) -> LdacAutoMatchSettings) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val settings = uiState.settings

    SettingsSectionCard(
        title = stringResource(R.string.bt_auto_card_title),
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.bt_auto_enable_title),
            subtitle = stringResource(R.string.bt_auto_enable_desc),
            checked = settings.autoMatchEnabled,
            onCheckedChange = { enabled ->
                onUpdateSettings { it.copy(autoMatchEnabled = enabled) }
            },
        )

        AnimatedVisibility(
            visible = settings.autoMatchEnabled,
            enter = M3Motion.expandableEnter(animationsEnabled),
            exit = M3Motion.expandableExit(animationsEnabled),
        ) {
            Column {
                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                SettingsSwitchRow(
                    icon = null,
                    title = stringResource(R.string.bt_auto_match_rate_title),
                    subtitle = stringResource(R.string.bt_auto_match_rate_desc),
                    checked = settings.matchSampleRate,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(matchSampleRate = checked) }
                    },
                )

                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                SettingsSwitchRow(
                    icon = null,
                    title = stringResource(R.string.bt_auto_match_bits_title),
                    subtitle = stringResource(R.string.bt_auto_match_bits_desc),
                    checked = settings.matchBitDepth,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(matchBitDepth = checked) }
                    },
                )

                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                SettingsSwitchRow(
                    icon = null,
                    title = stringResource(R.string.bt_auto_force_stereo_title),
                    subtitle = stringResource(R.string.bt_auto_force_stereo_desc),
                    checked = settings.forceStereo,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(forceStereo = checked) }
                    },
                )

                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                SettingsSwitchRow(
                    icon = null,
                    title = stringResource(R.string.bt_auto_switch_ldac_title),
                    subtitle = stringResource(R.string.bt_auto_switch_ldac_desc),
                    checked = settings.autoSwitchToLdac,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(autoSwitchToLdac = checked) }
                    },
                )

                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )

                val selectedWarmUpIdx = BT_WARMUP_OPTIONS_MS.indexOf(settings.warmUpMs)
                    .takeIf { it >= 0 } ?: 0
                Text(
                    text = stringResource(R.string.bt_auto_warmup_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.bt_auto_warmup_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
                )
                SettingsSegmentedPill(
                    options = BT_WARMUP_LABELS,
                    selectedIndex = selectedWarmUpIdx,
                    onSelect = { idx ->
                        val ms = BT_WARMUP_OPTIONS_MS.getOrElse(idx) { DEFAULT_BT_WARMUP_MS }
                        onUpdateSettings { it.copy(warmUpMs = ms) }
                    },
                )
            }
        }

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.bt_auto_keep_config_title),
            subtitle = stringResource(R.string.bt_auto_keep_config_desc),
            checked = settings.keepConfigEnabled,
            onCheckedChange = { checked ->
                onUpdateSettings { it.copy(keepConfigEnabled = checked) }
            },
        )
    }
}
