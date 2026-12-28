/** SurroundVirtualizerPage — Material 3 configuration screen for headphone Surround Virtualizer. */
package com.quandot.musicplayer.feature.dsp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.core.designsystem.components.SyncDialogSystemBars
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.feature.dsp.ui.components.EQ_DIALOG_SHAPE
import com.quandot.musicplayer.feature.dsp.ui.components.EqDisableableContent
import com.quandot.musicplayer.feature.dsp.ui.components.EqExactNumberDialog
import com.quandot.musicplayer.feature.dsp.ui.components.EqPresetRow
import com.quandot.musicplayer.feature.dsp.ui.components.HorizontalEqFader
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_PILL_SHAPE
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSubPageScaffold

import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.SURROUND_DEFAULT_WIDTH
import com.quandot.musicplayer.core.model.SurroundPreset

// ═══ Constants ═══
private const val WIDTH_STEP_PERCENT = 5f
private val SURROUND_PRESET_PILL_HEIGHT = 40.dp

// ═══ Public Composable ═══
@Composable
internal fun SurroundVirtualizerPage(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val dspConfig by viewModel.audiophileDspConfig.collectAsStateWithLifecycle()
    var showExactWidthDialog by remember { mutableStateOf(false) }
    var showPresetDialog by remember { mutableStateOf(false) }

    val isEnabled = dspConfig.surroundEnabled
    val isEffective = dspConfig.masterEnabled && isEnabled
    val widthPct = (dspConfig.surroundWidth.coerceIn(0f, 1f) * 100f).roundToInt().toFloat()
    val defaultWidthPct = (SURROUND_DEFAULT_WIDTH * 100f).roundToInt().toFloat()
    val layout = rememberAdaptiveLayoutInfo()
    val scrollState = rememberScrollState()

    ProvideNoRipple {
        SettingsSubPageScaffold(
            title = stringResource(R.string.dsp_surround_title),
            safeInsets = safeInsets,
            safeStart = safeStart,
            safeEnd = safeEnd,
            onBackClick = onBackClick,
            actions = {
                CircleIconButton(
                    onClick = { viewModel.resetDspSurround() },
                    icon = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.dsp_cd_reset_surround),
                    enabled = isEffective && dspConfig.hasSurroundModified(),
                    size = 38.dp,
                    iconSize = 19.dp,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = isEnabled,
                    onCheckedChange = { viewModel.setDspSurroundEnabled(it) },
                    modifier = Modifier.padding(end = 12.dp),
                )
            },
        ) { contentModifier, contentPadding ->
            EqDisableableContent(
                enabled = isEffective,
                modifier = contentModifier,
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val isWide = layout.screenWidthDp >= 600

                    Column(
                        modifier = Modifier
                            .widthIn(max = 1040.dp)
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(contentPadding),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        SurroundPresetDropdownPill(
                            label = surroundPresetLabel(dspConfig.surroundPreset),
                            highlighted = (dspConfig.surroundPreset != SurroundPreset.MUSIC) && isEffective,
                            enabled = isEffective,
                            onClick = { showPresetDialog = true },
                            modifier = if (isWide) Modifier.widthIn(max = 420.dp) else Modifier.fillMaxWidth(),
                        )

                        HorizontalEqFader(
                            label = stringResource(R.string.dsp_surround_width),
                            valueText = "${widthPct.roundToInt()}%",
                            value = widthPct,
                            defaultValue = defaultWidthPct,
                            isActive = isEffective,
                            valueToFraction = { (it / 100f).coerceIn(0f, 1f) },
                            fractionToValue = { (it.coerceIn(0f, 1f) * 100f).roundToInt().toFloat() },
                            onValueChange = { viewModel.setDspSurroundWidth(it / 100f) },
                            onStepMinus = {
                                viewModel.setDspSurroundWidth(((widthPct - WIDTH_STEP_PERCENT) / 100f).coerceIn(0f, 1f))
                            },
                            onStepPlus = {
                                viewModel.setDspSurroundWidth(((widthPct + WIDTH_STEP_PERCENT) / 100f).coerceIn(0f, 1f))
                            },
                            onValueClick = { showExactWidthDialog = true },
                        )
                    }
                }
            }
        }
    }

    if (showPresetDialog) {
        SurroundPresetDialog(
            selectedPreset = dspConfig.surroundPreset,
            onSelect = { viewModel.setDspSurroundPreset(it) },
            onDismiss = { showPresetDialog = false },
        )
    }

    if (showExactWidthDialog) {
        EqExactNumberDialog(
            title = "${stringResource(R.string.dsp_surround_width)} (%)",
            initialValue = widthPct,
            minValue = 0f,
            maxValue = 100f,
            unitSuffix = "%",
            decimals = 0,
            onConfirm = { viewModel.setDspSurroundWidth((it / 100f).coerceIn(0f, 1f)) },
            onDismiss = { showExactWidthDialog = false },
        )
    }
}

// ═══ Sub-components ═══
@Composable
private fun SurroundPresetDropdownPill(
    label: String,
    highlighted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val bg = if (highlighted) colorScheme.secondaryContainer else colorScheme.surfaceContainerLow
    val border = if (highlighted) {
        colorScheme.primary.copy(alpha = 0.35f)
    } else {
        colorScheme.outlineVariant.copy(alpha = 0.45f)
    }
    val fg = if (highlighted) colorScheme.onSecondaryContainer else colorScheme.onSurface

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(SURROUND_PRESET_PILL_HEIGHT)
            .clip(SETTINGS_PILL_SHAPE)
            .background(bg, SETTINGS_PILL_SHAPE)
            .border(1.dp, border, SETTINGS_PILL_SHAPE)
            .noRippleClickable(enabled = enabled, onClick = onClick)
            .padding(start = 16.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = fg.copy(alpha = 0.78f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SurroundPresetDialog(
    selectedPreset: SurroundPreset,
    onSelect: (SurroundPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = EQ_DIALOG_SHAPE,
        title = {
            SyncDialogSystemBars()
            Text(
                text = stringResource(R.string.dsp_presets_dialog_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SurroundPreset.entries.forEach { preset ->
                    EqPresetRow(
                        label = surroundPresetLabel(preset),
                        selected = preset == selectedPreset,
                        canDelete = false,
                        onClick = {
                            onSelect(preset)
                            onDismiss()
                        },
                        onDelete = {},
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = APP_DIALOG_BUTTON_SHAPE) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}

@Composable
internal fun surroundPresetLabel(preset: SurroundPreset): String = when (preset) {
    SurroundPreset.NATURAL -> stringResource(R.string.dsp_surround_preset_natural)
    SurroundPreset.MUSIC -> stringResource(R.string.dsp_surround_preset_music)
    SurroundPreset.CINEMA -> stringResource(R.string.dsp_surround_preset_cinema)
}
