/** CompressorPage — Material 3 6-parameter Dynamics Compressor page using horizontal faders. */
package com.quandot.musicplayer.feature.dsp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.feature.dsp.ui.components.EqDisableableContent
import com.quandot.musicplayer.feature.dsp.ui.components.EqExactNumberDialog
import com.quandot.musicplayer.feature.dsp.ui.components.HorizontalEqFader
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSubPageScaffold

import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.AudiophileDspConfig
import com.quandot.musicplayer.core.model.CompressorParam
import com.quandot.musicplayer.core.model.formatCompressorValue
import com.quandot.musicplayer.core.model.stepCompressorValue

// ═══ Constants ═══
private const val COMPRESSOR_TABLET_BREAKPOINT_DP = 600
private val COMPRESSOR_ORDERED_PARAMS = listOf(
    CompressorParam.ATTACK,
    CompressorParam.RELEASE,
    CompressorParam.RATIO,
    CompressorParam.FREQUENCY,
    CompressorParam.THRESHOLD,
    CompressorParam.GAIN,
)

// ═══ Public Composable ═══
@Composable
internal fun CompressorPage(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val dspConfig by viewModel.audiophileDspConfig.collectAsStateWithLifecycle()
    var exactEntryParam by remember { mutableStateOf<CompressorParam?>(null) }

    val isCompressorEnabled = dspConfig.compressorEnabled
    val isCompressorEffective = dspConfig.isCompressorActive()
    val hasModified = dspConfig.hasCompressorModified()
    val layout = rememberAdaptiveLayoutInfo()
    val listState = rememberLazyListState()

    fun readParam(param: CompressorParam, cfg: AudiophileDspConfig): Float = when (param) {
        CompressorParam.ATTACK -> cfg.compressorAttackMs
        CompressorParam.RELEASE -> cfg.compressorReleaseMs
        CompressorParam.RATIO -> cfg.compressorRatio
        CompressorParam.FREQUENCY -> cfg.compressorFreqHz
        CompressorParam.THRESHOLD -> cfg.compressorThresholdDb
        CompressorParam.GAIN -> cfg.compressorGainDb
    }

    fun writeParam(param: CompressorParam, value: Float) {
        when (param) {
            CompressorParam.ATTACK -> viewModel.setDspCompressorAttackMs(value)
            CompressorParam.RELEASE -> viewModel.setDspCompressorReleaseMs(value)
            CompressorParam.RATIO -> viewModel.setDspCompressorRatio(value)
            CompressorParam.FREQUENCY -> viewModel.setDspCompressorFreqHz(value)
            CompressorParam.THRESHOLD -> viewModel.setDspCompressorThresholdDb(value)
            CompressorParam.GAIN -> viewModel.setDspCompressorGainDb(value)
        }
    }

    ProvideNoRipple {
        SettingsSubPageScaffold(
            title = stringResource(R.string.dsp_compressor_title),
            safeInsets = safeInsets,
            safeStart = safeStart,
            safeEnd = safeEnd,
            onBackClick = onBackClick,
            actions = {
                CircleIconButton(
                    onClick = { viewModel.resetDspCompressor() },
                    icon = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.dsp_cd_reset_compressor),
                    enabled = isCompressorEnabled && hasModified,
                    size = 38.dp,
                    iconSize = 19.dp,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = isCompressorEnabled,
                    onCheckedChange = { viewModel.setDspCompressorEnabled(it) },
                    modifier = Modifier.padding(end = 12.dp),
                )
            },
        ) { contentModifier, contentPadding ->
            EqDisableableContent(
                enabled = isCompressorEffective,
                modifier = contentModifier,
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val isTablet = layout.screenWidthDp >= COMPRESSOR_TABLET_BREAKPOINT_DP

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .widthIn(max = 1040.dp)
                            .fillMaxSize(),
                        contentPadding = contentPadding,
                        verticalArrangement = Arrangement.spacedBy(if (isTablet) 22.dp else 18.dp),
                    ) {
                        if (isTablet) {
                            items(
                                items = COMPRESSOR_ORDERED_PARAMS.chunked(2),
                                key = { pair -> pair.joinToString("_") { it.name } },
                                contentType = { "compressor_param_row" },
                            ) { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                                ) {
                                    pair.forEach { param ->
                                        CompressorParamCard(
                                            param = param,
                                            value = readParam(param, dspConfig),
                                            isActive = isCompressorEffective,
                                            onValueChange = { writeParam(param, it) },
                                            onValueClick = { exactEntryParam = param },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (pair.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        } else {
                            items(
                                items = COMPRESSOR_ORDERED_PARAMS,
                                key = { it.name },
                                contentType = { "compressor_param" },
                            ) { param ->
                                CompressorParamCard(
                                    param = param,
                                    value = readParam(param, dspConfig),
                                    isActive = isCompressorEffective,
                                    onValueChange = { writeParam(param, it) },
                                    onValueClick = { exactEntryParam = param },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    exactEntryParam?.let { param ->
        val label = compressorParamLabel(param)
        val dialogTitle = "$label (${param.unitSuffix})"
        EqExactNumberDialog(
            title = dialogTitle,
            initialValue = readParam(param, dspConfig),
            minValue = param.minValue,
            maxValue = param.maxValue,
            unitSuffix = param.unitSuffix,
            decimals = param.decimals,
            onConfirm = { newVal -> writeParam(param, newVal) },
            onDismiss = { exactEntryParam = null },
        )
    }
}

// ═══ Sub-components ═══
@Composable
private fun CompressorParamCard(
    param: CompressorParam,
    value: Float,
    isActive: Boolean,
    onValueChange: (Float) -> Unit,
    onValueClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        HorizontalEqFader(
            label = compressorParamLabel(param),
            valueText = formatCompressorValue(param, value),
            value = value,
            defaultValue = param.defaultValue,
            isActive = isActive,
            valueToFraction = param::valueToFraction,
            fractionToValue = param::fractionToValue,
            onValueChange = onValueChange,
            onStepMinus = { onValueChange(stepCompressorValue(param, value, -1)) },
            onStepPlus = { onValueChange(stepCompressorValue(param, value, 1)) },
            onValueClick = onValueClick,
        )
    }
}

@Composable
private fun compressorParamLabel(param: CompressorParam): String = when (param) {
    CompressorParam.ATTACK -> stringResource(R.string.dsp_compressor_attack_label)
    CompressorParam.RELEASE -> stringResource(R.string.dsp_compressor_release_label)
    CompressorParam.RATIO -> stringResource(R.string.dsp_compressor_ratio_label)
    CompressorParam.FREQUENCY -> stringResource(R.string.dsp_compressor_freq_label)
    CompressorParam.THRESHOLD -> stringResource(R.string.dsp_compressor_threshold_label)
    CompressorParam.GAIN -> stringResource(R.string.dsp_compressor_gain_label)
}
