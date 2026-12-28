/** CrossfeedPage — Material 3 Headphone Crossfeed (BS2B) page with preset dialog and horizontal faders. */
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
import java.util.Locale
import kotlin.math.abs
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
import com.quandot.musicplayer.core.model.CROSSFEED_MAX_CUTOFF_HZ
import com.quandot.musicplayer.core.model.CROSSFEED_MAX_FEED_DB
import com.quandot.musicplayer.core.model.CROSSFEED_MIN_CUTOFF_HZ
import com.quandot.musicplayer.core.model.CROSSFEED_MIN_FEED_DB
import com.quandot.musicplayer.core.model.CrossfeedPreset

// ═══ Constants ═══
private const val CROSSFEED_CUTOFF_STEP_HZ = 10f
private const val CROSSFEED_FEED_STEP_DB = 0.5f
private val CROSSFEED_PRESET_PILL_HEIGHT = 40.dp
private val CROSSFEED_PRESET_ORDER = listOf(
    CrossfeedPreset.DEFAULT,
    CrossfeedPreset.CUSTOM,
    CrossfeedPreset.SUBTLE,
    CrossfeedPreset.CHU_MOY,
    CrossfeedPreset.STUDIO_NEARFIELD,
    CrossfeedPreset.JAN_MEIER,
)

private enum class CrossfeedEntryTarget {
    CUTOFF,
    FEED,
}

// ═══ Public Composable ═══
@Composable
internal fun CrossfeedPage(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val dspConfig by viewModel.audiophileDspConfig.collectAsStateWithLifecycle()
    var exactTarget by remember { mutableStateOf<CrossfeedEntryTarget?>(null) }
    var showPresetDialog by remember { mutableStateOf(false) }
    var customSelectedOverride by remember { mutableStateOf(false) }

    val isEnabled = dspConfig.crossfeedEnabled
    val isEffective = dspConfig.masterEnabled && dspConfig.crossfeedEnabled
    val matchedPreset = CrossfeedPreset.match(dspConfig.crossfeedCutoffHz, dspConfig.crossfeedFeedDb)
    val displayedPreset = if (customSelectedOverride) CrossfeedPreset.CUSTOM else matchedPreset
    val hasModifiedParams =
        (abs(dspConfig.crossfeedCutoffHz - CrossfeedPreset.DEFAULT.cutoffHz) >= 1f) ||
            (abs(dspConfig.crossfeedFeedDb - CrossfeedPreset.DEFAULT.feedDb) >= 0.05f)
    val layout = rememberAdaptiveLayoutInfo()
    val scrollState = rememberScrollState()

    ProvideNoRipple {
        SettingsSubPageScaffold(
            title = stringResource(R.string.dsp_crossfeed_title),
            safeInsets = safeInsets,
            safeStart = safeStart,
            safeEnd = safeEnd,
            onBackClick = onBackClick,
            actions = {
                CircleIconButton(
                    onClick = {
                        customSelectedOverride = false
                        viewModel.resetDspCrossfeed()
                    },
                    icon = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.dsp_cd_reset_crossfeed),
                    enabled = isEffective && (hasModifiedParams || customSelectedOverride),
                    size = 38.dp,
                    iconSize = 19.dp,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = isEnabled,
                    onCheckedChange = { viewModel.setDspCrossfeedEnabled(it) },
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
                    val cutoff = dspConfig.crossfeedCutoffHz.coerceIn(CROSSFEED_MIN_CUTOFF_HZ, CROSSFEED_MAX_CUTOFF_HZ)
                    val feed = dspConfig.crossfeedFeedDb.coerceIn(CROSSFEED_MIN_FEED_DB, CROSSFEED_MAX_FEED_DB)

                    val cutoffFader: @Composable (Modifier) -> Unit = { faderMod ->
                        HorizontalEqFader(
                            label = stringResource(R.string.dsp_crossfeed_cutoff_label),
                            valueText = String.format(Locale.US, "%.0f Hz", cutoff),
                            value = cutoff,
                            defaultValue = CrossfeedPreset.DEFAULT.cutoffHz,
                            isActive = isEffective,
                            valueToFraction = { v ->
                                ((v.coerceIn(CROSSFEED_MIN_CUTOFF_HZ, CROSSFEED_MAX_CUTOFF_HZ) - CROSSFEED_MIN_CUTOFF_HZ) /
                                    (CROSSFEED_MAX_CUTOFF_HZ - CROSSFEED_MIN_CUTOFF_HZ)).coerceIn(0f, 1f)
                            },
                            fractionToValue = { f ->
                                val raw = CROSSFEED_MIN_CUTOFF_HZ + f.coerceIn(0f, 1f) * (CROSSFEED_MAX_CUTOFF_HZ - CROSSFEED_MIN_CUTOFF_HZ)
                                (raw / CROSSFEED_CUTOFF_STEP_HZ).roundToInt() * CROSSFEED_CUTOFF_STEP_HZ
                            },
                            onValueChange = { next ->
                                customSelectedOverride = false
                                viewModel.setDspCrossfeedParams(
                                    cutoffHz = next.coerceIn(CROSSFEED_MIN_CUTOFF_HZ, CROSSFEED_MAX_CUTOFF_HZ),
                                    feedDb = dspConfig.crossfeedFeedDb,
                                )
                            },
                            onStepMinus = {
                                customSelectedOverride = false
                                val next = (cutoff - CROSSFEED_CUTOFF_STEP_HZ).coerceIn(CROSSFEED_MIN_CUTOFF_HZ, CROSSFEED_MAX_CUTOFF_HZ)
                                viewModel.setDspCrossfeedParams(next, dspConfig.crossfeedFeedDb)
                            },
                            onStepPlus = {
                                customSelectedOverride = false
                                val next = (cutoff + CROSSFEED_CUTOFF_STEP_HZ).coerceIn(CROSSFEED_MIN_CUTOFF_HZ, CROSSFEED_MAX_CUTOFF_HZ)
                                viewModel.setDspCrossfeedParams(next, dspConfig.crossfeedFeedDb)
                            },
                            onValueClick = { exactTarget = CrossfeedEntryTarget.CUTOFF },
                            modifier = faderMod,
                        )
                    }

                    val feedFader: @Composable (Modifier) -> Unit = { faderMod ->
                        HorizontalEqFader(
                            label = stringResource(R.string.dsp_crossfeed_feed_label),
                            valueText = String.format(Locale.US, "%.1f dB", feed),
                            value = feed,
                            defaultValue = CrossfeedPreset.DEFAULT.feedDb,
                            isActive = isEffective,
                            valueToFraction = { v ->
                                ((v.coerceIn(CROSSFEED_MIN_FEED_DB, CROSSFEED_MAX_FEED_DB) - CROSSFEED_MIN_FEED_DB) /
                                    (CROSSFEED_MAX_FEED_DB - CROSSFEED_MIN_FEED_DB)).coerceIn(0f, 1f)
                            },
                            fractionToValue = { f ->
                                val raw = CROSSFEED_MIN_FEED_DB + f.coerceIn(0f, 1f) * (CROSSFEED_MAX_FEED_DB - CROSSFEED_MIN_FEED_DB)
                                (raw * 10f).roundToInt() / 10f
                            },
                            onValueChange = { next ->
                                customSelectedOverride = false
                                viewModel.setDspCrossfeedParams(
                                    cutoffHz = dspConfig.crossfeedCutoffHz,
                                    feedDb = next.coerceIn(CROSSFEED_MIN_FEED_DB, CROSSFEED_MAX_FEED_DB),
                                )
                            },
                            onStepMinus = {
                                customSelectedOverride = false
                                val next = (feed - CROSSFEED_FEED_STEP_DB).coerceIn(CROSSFEED_MIN_FEED_DB, CROSSFEED_MAX_FEED_DB)
                                viewModel.setDspCrossfeedParams(dspConfig.crossfeedCutoffHz, next)
                            },
                            onStepPlus = {
                                customSelectedOverride = false
                                val next = (feed + CROSSFEED_FEED_STEP_DB).coerceIn(CROSSFEED_MIN_FEED_DB, CROSSFEED_MAX_FEED_DB)
                                viewModel.setDspCrossfeedParams(dspConfig.crossfeedCutoffHz, next)
                            },
                            onValueClick = { exactTarget = CrossfeedEntryTarget.FEED },
                            modifier = faderMod,
                        )
                    }

                    Column(
                        modifier = Modifier
                            .widthIn(max = 1040.dp)
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(contentPadding),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        CrossfeedPresetDropdownPill(
                            label = crossfeedPresetLabel(displayedPreset),
                            highlighted = (displayedPreset != CrossfeedPreset.DEFAULT) && isEffective,
                            enabled = isEffective,
                            onClick = { showPresetDialog = true },
                            modifier = if (isWide) Modifier.widthIn(max = 420.dp) else Modifier.fillMaxWidth(),
                        )

                        if (isWide) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(28.dp),
                            ) {
                                cutoffFader(Modifier.weight(1f))
                                feedFader(Modifier.weight(1f))
                            }
                        } else {
                            cutoffFader(Modifier.fillMaxWidth())
                            feedFader(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }

    if (showPresetDialog) {
        CrossfeedPresetDialog(
            selectedPreset = displayedPreset,
            onSelect = { preset ->
                if (preset == CrossfeedPreset.CUSTOM) {
                    customSelectedOverride = true
                } else {
                    customSelectedOverride = false
                    viewModel.setDspCrossfeedPreset(preset)
                }
            },
            onDismiss = { showPresetDialog = false },
        )
    }

    when (exactTarget) {
        null -> Unit
        CrossfeedEntryTarget.CUTOFF -> EqExactNumberDialog(
            title = "${stringResource(R.string.dsp_crossfeed_cutoff_label)} (Hz)",
            initialValue = dspConfig.crossfeedCutoffHz,
            minValue = CROSSFEED_MIN_CUTOFF_HZ,
            maxValue = CROSSFEED_MAX_CUTOFF_HZ,
            unitSuffix = "Hz",
            decimals = 0,
            onConfirm = {
                customSelectedOverride = false
                viewModel.setDspCrossfeedParams(it, dspConfig.crossfeedFeedDb)
            },
            onDismiss = { exactTarget = null },
        )
        CrossfeedEntryTarget.FEED -> EqExactNumberDialog(
            title = "${stringResource(R.string.dsp_crossfeed_feed_label)} (dB)",
            initialValue = dspConfig.crossfeedFeedDb,
            minValue = CROSSFEED_MIN_FEED_DB,
            maxValue = CROSSFEED_MAX_FEED_DB,
            unitSuffix = "dB",
            decimals = 1,
            onConfirm = {
                customSelectedOverride = false
                viewModel.setDspCrossfeedParams(dspConfig.crossfeedCutoffHz, it)
            },
            onDismiss = { exactTarget = null },
        )
    }
}

// ═══ Sub-components ═══
@Composable
private fun CrossfeedPresetDropdownPill(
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
            .height(CROSSFEED_PRESET_PILL_HEIGHT)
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
private fun CrossfeedPresetDialog(
    selectedPreset: CrossfeedPreset,
    onSelect: (CrossfeedPreset) -> Unit,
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
                CROSSFEED_PRESET_ORDER.forEach { preset ->
                    EqPresetRow(
                        label = crossfeedPresetLabel(preset),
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
internal fun crossfeedPresetLabel(preset: CrossfeedPreset): String = when (preset) {
    CrossfeedPreset.DEFAULT -> stringResource(R.string.dsp_crossfeed_preset_default)
    CrossfeedPreset.SUBTLE -> stringResource(R.string.dsp_crossfeed_preset_subtle)
    CrossfeedPreset.CHU_MOY -> stringResource(R.string.dsp_crossfeed_preset_chumoy)
    CrossfeedPreset.STUDIO_NEARFIELD -> stringResource(R.string.dsp_crossfeed_preset_nearfield)
    CrossfeedPreset.JAN_MEIER -> stringResource(R.string.dsp_crossfeed_preset_meier)
    CrossfeedPreset.CUSTOM -> stringResource(R.string.dsp_crossfeed_preset_custom)
}
