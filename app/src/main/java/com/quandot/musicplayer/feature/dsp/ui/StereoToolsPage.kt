/** StereoToolsPage — Material 3 Balance, Stereo & Protection page with horizontal fader and switches. */
package com.quandot.musicplayer.feature.dsp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.feature.dsp.ui.components.EqDisableableContent
import com.quandot.musicplayer.feature.dsp.ui.components.EqExactNumberDialog
import com.quandot.musicplayer.feature.dsp.ui.components.HorizontalEqFader
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_SECTION_CARD_SHAPE
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSubPageScaffold

import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.BALANCE_MAX_DB
import com.quandot.musicplayer.core.model.BALANCE_MIN_DB

// ═══ Constants ═══
private const val BALANCE_STEP_DB = 0.5f

// ═══ Public Composable ═══
@Composable
internal fun StereoToolsPage(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val dspConfig by viewModel.audiophileDspConfig.collectAsStateWithLifecycle()
    var showExactBalance by remember { mutableStateOf(false) }

    val masterEnabled = dspConfig.masterEnabled
    val hasModified = dspConfig.hasModifiedStereoTools()
    val balanceDb = dspConfig.balanceDb.coerceIn(BALANCE_MIN_DB, BALANCE_MAX_DB)
    val balanceCenterLabel = stringResource(R.string.dsp_balance_center)
    val balanceValueText = when {
        abs(balanceDb) < 0.05f -> balanceCenterLabel
        balanceDb < 0f -> String.format(Locale.US, "L %.1f dB", abs(balanceDb))
        else -> String.format(Locale.US, "R %.1f dB", balanceDb)
    }
    val layout = rememberAdaptiveLayoutInfo()
    val scrollState = rememberScrollState()

    ProvideNoRipple {
        SettingsSubPageScaffold(
            title = stringResource(R.string.dsp_stereo_tools_title),
            safeInsets = safeInsets,
            safeStart = safeStart,
            safeEnd = safeEnd,
            onBackClick = onBackClick,
            actions = {
                CircleIconButton(
                    onClick = { viewModel.resetDspStereoTools() },
                    icon = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.dsp_cd_reset_stereo),
                    enabled = masterEnabled && hasModified,
                    size = 38.dp,
                    iconSize = 19.dp,
                    modifier = Modifier.padding(end = 12.dp),
                )
            },
        ) { contentModifier, contentPadding ->
            EqDisableableContent(
                enabled = masterEnabled,
                modifier = contentModifier,
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val useTwoColumns = (layout.screenWidthDp >= 840) || (layout.screenWidthDp >= 600 && layout.isShortLandscape)
                    val balanceFader: @Composable () -> Unit = {
                        HorizontalEqFader(
                            label = stringResource(R.string.dsp_balance_title),
                            valueText = balanceValueText,
                            value = balanceDb,
                            defaultValue = 0f,
                            isActive = masterEnabled,
                            valueToFraction = { v ->
                                ((v.coerceIn(BALANCE_MIN_DB, BALANCE_MAX_DB) - BALANCE_MIN_DB) /
                                    (BALANCE_MAX_DB - BALANCE_MIN_DB)).coerceIn(0f, 1f)
                            },
                            fractionToValue = { f ->
                                val raw = BALANCE_MIN_DB + f.coerceIn(0f, 1f) * (BALANCE_MAX_DB - BALANCE_MIN_DB)
                                (raw * 10f).roundToInt() / 10f
                            },
                            onValueChange = { viewModel.setDspBalanceDb(it) },
                            onStepMinus = {
                                viewModel.setDspBalanceDb((balanceDb - BALANCE_STEP_DB).coerceIn(BALANCE_MIN_DB, BALANCE_MAX_DB))
                            },
                            onStepPlus = {
                                viewModel.setDspBalanceDb((balanceDb + BALANCE_STEP_DB).coerceIn(BALANCE_MIN_DB, BALANCE_MAX_DB))
                            },
                            onValueClick = { showExactBalance = true },
                        )
                    }
                    val togglesCard: @Composable () -> Unit = {
                        val colorScheme = MaterialTheme.colorScheme
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SETTINGS_SECTION_CARD_SHAPE)
                                .background(colorScheme.surfaceContainerLow, SETTINGS_SECTION_CARD_SHAPE)
                                .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.28f), SETTINGS_SECTION_CARD_SHAPE),
                        ) {
                            StereoToggleRow(
                                title = stringResource(R.string.dsp_mono_title),
                                description = stringResource(R.string.dsp_mono_desc),
                                checked = dspConfig.monoFoldDown,
                                enabled = masterEnabled,
                                onCheckedChange = { viewModel.setDspMonoFoldDown(it) },
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 18.dp),
                                color = colorScheme.outlineVariant.copy(alpha = 0.25f),
                            )
                            StereoToggleRow(
                                title = stringResource(R.string.dsp_swap_lr_title),
                                description = stringResource(R.string.dsp_swap_lr_desc),
                                checked = dspConfig.swapChannels,
                                enabled = masterEnabled,
                                onCheckedChange = { viewModel.setDspSwapChannels(it) },
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 18.dp),
                                color = colorScheme.outlineVariant.copy(alpha = 0.25f),
                            )
                            StereoToggleRow(
                                title = stringResource(R.string.dsp_invert_phase_title),
                                description = stringResource(R.string.dsp_invert_phase_desc),
                                checked = dspConfig.invertPhase,
                                enabled = masterEnabled,
                                onCheckedChange = { viewModel.setDspInvertPhase(it) },
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 18.dp),
                                color = colorScheme.outlineVariant.copy(alpha = 0.25f),
                            )
                            StereoToggleRow(
                                title = stringResource(R.string.dsp_limiter_title),
                                description = stringResource(R.string.dsp_limiter_desc),
                                checked = dspConfig.limiterEnabled,
                                enabled = masterEnabled,
                                onCheckedChange = { viewModel.setDspLimiterEnabled(it) },
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .widthIn(max = 1040.dp)
                            .fillMaxSize()
                            .verticalScroll(scrollState)
                            .padding(contentPadding),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        if (useTwoColumns) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(24.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Column(modifier = Modifier.weight(0.95f)) { balanceFader() }
                                Column(modifier = Modifier.weight(1.05f)) { togglesCard() }
                            }
                        } else {
                            balanceFader()
                            togglesCard()
                        }
                    }
                }
            }
        }
    }

    if (showExactBalance) {
        EqExactNumberDialog(
            title = "${stringResource(R.string.dsp_balance_title)} (dB)",
            initialValue = balanceDb,
            minValue = BALANCE_MIN_DB,
            maxValue = BALANCE_MAX_DB,
            unitSuffix = "dB",
            decimals = 1,
            onConfirm = { viewModel.setDspBalanceDb(it) },
            onDismiss = { showExactBalance = false },
        )
    }
}

// ═══ Sub-components ═══
@Composable
private fun StereoToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .noRippleClickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}
