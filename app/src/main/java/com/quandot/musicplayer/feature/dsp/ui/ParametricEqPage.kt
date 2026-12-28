/** ParametricEqPage — Material 3 10-band RBJ Parametric Equalizer page (`Band 1..Band 10`). */
package com.quandot.musicplayer.feature.dsp.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.AppDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.core.designsystem.components.horizontalFadingEdge
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.BUILT_IN_PEQ_PRESETS
import com.quandot.musicplayer.core.model.EqMode
import com.quandot.musicplayer.core.model.PEQ_MAX_FREQ_HZ
import com.quandot.musicplayer.core.model.PEQ_MAX_GAIN_DB
import com.quandot.musicplayer.core.model.PEQ_MAX_Q
import com.quandot.musicplayer.core.model.PEQ_MIN_FREQ_HZ
import com.quandot.musicplayer.core.model.PEQ_MIN_GAIN_DB
import com.quandot.musicplayer.core.model.PEQ_MIN_Q
import com.quandot.musicplayer.core.model.PREAMP_MAX_DB
import com.quandot.musicplayer.core.model.PREAMP_MIN_DB
import com.quandot.musicplayer.core.model.PRESET_ID_PEQ_FLAT
import com.quandot.musicplayer.core.model.PeqBand
import com.quandot.musicplayer.core.model.PeqFilterType
import com.quandot.musicplayer.feature.dsp.ui.components.EqActionPillRow
import com.quandot.musicplayer.feature.dsp.ui.components.EqDisableableContent
import com.quandot.musicplayer.feature.dsp.ui.components.EqExactNumberDialog
import com.quandot.musicplayer.feature.dsp.ui.components.EqImportDialog
import com.quandot.musicplayer.feature.dsp.ui.components.EqPresetPickerDialog
import com.quandot.musicplayer.feature.dsp.ui.components.EqSavePresetDialog
import com.quandot.musicplayer.feature.dsp.ui.components.EqShareDialog
import com.quandot.musicplayer.feature.dsp.ui.components.FrequencyResponseGraph
import com.quandot.musicplayer.feature.dsp.ui.components.dspPresetDisplayName
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_PILL_SHAPE
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSubPageScaffold

// ═══ Constants ═══
internal val PEQ_WIDE_BREAKPOINT_DP = 840.dp

internal val PEQ_BAND_TAB_SHAPE = RoundedCornerShape(14.dp)

internal val PEQ_CONTROL_CARD_SHAPE = RoundedCornerShape(22.dp)

internal val PEQ_VALUE_CHIP_SHAPE = RoundedCornerShape(8.dp)

internal val LOG_FREQ_MIN = ln(PEQ_MIN_FREQ_HZ.toDouble())

internal val LOG_FREQ_MAX = ln(PEQ_MAX_FREQ_HZ.toDouble())

internal val LOG_Q_MIN = ln(PEQ_MIN_Q.toDouble())

internal val LOG_Q_MAX = ln(PEQ_MAX_Q.toDouble())

// ═══ Types / Dialog State ═══
internal sealed interface PeqDialogState {
    data object None : PeqDialogState
    data object PresetPicker : PeqDialogState
    data object SavePreset : PeqDialogState
    data object ImportProfile : PeqDialogState
    data object ShareProfile : PeqDialogState
    data object ExactPreamp : PeqDialogState
    data class ExactFreq(val bandIndex: Int) : PeqDialogState
    data class ExactQ(val bandIndex: Int) : PeqDialogState
    data class ExactGain(val bandIndex: Int) : PeqDialogState
}

// ═══ Public Composable ═══
@Composable
internal fun ParametricEqPage(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val dspConfig by viewModel.audiophileDspConfig.collectAsStateWithLifecycle()
    val customPresets by viewModel.customDspPresets.collectAsStateWithLifecycle()
    val parametricPresets = remember(customPresets) {
        BUILT_IN_PEQ_PRESETS + customPresets.filter { it.mode == EqMode.PARAMETRIC }
    }
    val activePreset = remember(parametricPresets, dspConfig.activeParametricPresetId) {
        parametricPresets.firstOrNull { it.id == dspConfig.activeParametricPresetId }
    }
    val isPeqActive = dspConfig.isEqModeActive(EqMode.PARAMETRIC)
    val hasModified = dspConfig.hasParametricEqModified()
    var selectedBandIndex by remember { mutableIntStateOf(0) }
    var dialogState by remember { mutableStateOf<PeqDialogState>(PeqDialogState.None) }

    val safeBandIdx = selectedBandIndex.coerceIn(0, (dspConfig.parametricBands.size - 1).coerceAtLeast(0))
    val selectedBand = dspConfig.parametricBands.getOrElse(safeBandIdx) { PeqBand() }

    val customLabel = stringResource(R.string.dsp_preset_custom)
    val activePresetLabel = activePreset?.let { dspPresetDisplayName(it) } ?: customLabel
    val importInvalidMsg = stringResource(R.string.dsp_autoeq_import_invalid)

    val onBandDrag: (Int, Float, Float) -> Unit = { idx, freqHz, gainDb ->
        selectedBandIndex = idx
        viewModel.updateDspParametricBand(idx) { cur ->
            cur.copy(
                freqHz = freqHz,
                gainDb = if (cur.type.supportsGain()) gainDb else cur.gainDb,
            )
        }
    }

    val preampCard: @Composable () -> Unit = {
        PeqPreampCard(
            preampDb = dspConfig.parametricPreampDb,
            onPreampChange = { viewModel.setDspParametricPreampDb(it) },
            onValueClick = { dialogState = PeqDialogState.ExactPreamp },
        )
    }

    val bandTabs: @Composable () -> Unit = {
        BandTabStrip(
            bands = dspConfig.parametricBands,
            selectedIndex = safeBandIdx,
            onSelect = { selectedBandIndex = it },
        )
    }

    val bandControls: @Composable () -> Unit = {
        SelectedBandControlCards(
            bandIndex = safeBandIdx,
            band = selectedBand,
            onUpdateBand = { transform -> viewModel.updateDspParametricBand(safeBandIdx, transform) },
            onResetBand = { viewModel.resetDspParametricBand(safeBandIdx) },
            onFreqTap = { dialogState = PeqDialogState.ExactFreq(safeBandIdx) },
            onQTap = { dialogState = PeqDialogState.ExactQ(safeBandIdx) },
            onGainTap = { dialogState = PeqDialogState.ExactGain(safeBandIdx) },
        )
    }

    ProvideNoRipple {
        SettingsSubPageScaffold(
            title = stringResource(R.string.dsp_peq_page_title),
            safeInsets = safeInsets,
            safeStart = safeStart,
            safeEnd = safeEnd,
            onBackClick = onBackClick,
            actions = {
                CircleIconButton(
                    onClick = { viewModel.resetDspParametricEqToFlat() },
                    icon = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.dsp_cd_reset_peq),
                    enabled = isPeqActive && hasModified,
                    size = 38.dp,
                    iconSize = 19.dp,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = isPeqActive,
                    onCheckedChange = { viewModel.setDspEqModeEnabled(EqMode.PARAMETRIC, it) },
                    modifier = Modifier.padding(end = 12.dp),
                )
            },
        ) { contentModifier, _ ->
            EqDisableableContent(
                enabled = isPeqActive,
                modifier = contentModifier,
            ) {
                val layout = rememberAdaptiveLayoutInfo()
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = safeStart, end = safeEnd),
                ) {
                    val isShortLandscape = (layout.screenWidthDp >= 600) && (layout.screenHeightDp < 500)
                    val isWide = (layout.screenWidthDp >= 840) || isShortLandscape
                    val wideGraphHeight = if (isShortLandscape) 160.dp else 260.dp
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        EqActionPillRow(
                            activePresetLabel = activePresetLabel,
                            hasActivePreset = (activePreset != null) && (activePreset.id != PRESET_ID_PEQ_FLAT),
                            enabled = isPeqActive,
                            onPresetClick = { dialogState = PeqDialogState.PresetPicker },
                            onSaveClick = { dialogState = PeqDialogState.SavePreset },
                            onImportClick = { dialogState = PeqDialogState.ImportProfile },
                            onShareClick = { dialogState = PeqDialogState.ShareProfile },
                        )

                        if (isWide) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1.05f)
                                        .fillMaxHeight(),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    FrequencyResponseGraph(
                                        bands = dspConfig.parametricBands,
                                        preampDb = dspConfig.parametricPreampDb,
                                        selectedBandIndex = safeBandIdx,
                                        peqEnabled = isPeqActive,
                                        onSelectBand = { selectedBandIndex = it },
                                        onBandDrag = onBandDrag,
                                        graphHeight = wideGraphHeight,
                                    )
                                    preampCard()
                                }

                                LazyColumn(
                                    modifier = Modifier
                                        .weight(0.95f)
                                        .fillMaxHeight(),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    contentPadding = PaddingValues(bottom = 16.dp),
                                ) {
                                    item(key = "band_tabs", contentType = "band_tabs") { bandTabs() }
                                    item(key = "band_controls", contentType = "band_controls") { bandControls() }
                                }
                            }
                        } else {
                            FrequencyResponseGraph(
                                bands = dspConfig.parametricBands,
                                preampDb = dspConfig.parametricPreampDb,
                                selectedBandIndex = safeBandIdx,
                                peqEnabled = isPeqActive,
                                onSelectBand = { selectedBandIndex = it },
                                onBandDrag = onBandDrag,
                                graphHeight = 208.dp,
                            )

                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(bottom = 20.dp),
                            ) {
                                item(key = "preamp_card", contentType = "preamp_card") { preampCard() }
                                item(key = "band_tabs", contentType = "band_tabs") { bandTabs() }
                                item(key = "band_controls", contentType = "band_controls") { bandControls() }
                            }
                        }
                    }
                }
            }
        }
    }

    // ═══ Modal Dialogs ═══
    when (val dlg = dialogState) {
        PeqDialogState.None -> Unit
        PeqDialogState.PresetPicker -> EqPresetPickerDialog(
            title = stringResource(R.string.dsp_presets_dialog_title),
            presets = parametricPresets,
            selectedPresetId = dspConfig.activeParametricPresetId,
            onSelect = { viewModel.applyDspPreset(it) },
            onSelectCustom = { viewModel.selectDspCustomPresetSlot(EqMode.PARAMETRIC) },
            onDeleteCustom = { viewModel.deleteCustomDspPreset(it) },
            onDismiss = { dialogState = PeqDialogState.None },
        )
        PeqDialogState.SavePreset -> EqSavePresetDialog(
            onSave = { name -> viewModel.saveCustomDspPreset(name, EqMode.PARAMETRIC) },
            onDismiss = { dialogState = PeqDialogState.None },
        )
        PeqDialogState.ImportProfile -> EqImportDialog(
            title = stringResource(R.string.dsp_autoeq_import_title),
            onImportText = { raw, presetName ->
                val result = viewModel.importAutoEqText(raw, presetName)
                if (result == null) {
                    importInvalidMsg
                } else {
                    val toastText = if (result.truncatedBands > 0) {
                        resources.getString(R.string.dsp_peq_import_truncated, result.parsedFilterCount, result.truncatedBands)
                    } else {
                        resources.getString(R.string.dsp_autoeq_import_success, result.parsedFilterCount)
                    }
                    Toast.makeText(context, toastText, Toast.LENGTH_LONG).show()
                    null
                }
            },
            onDismiss = { dialogState = PeqDialogState.None },
        )
        PeqDialogState.ShareProfile -> EqShareDialog(
            title = stringResource(R.string.dsp_autoeq_export_title),
            exportText = viewModel.exportParametricEqText(),
            onDismiss = { dialogState = PeqDialogState.None },
        )
        PeqDialogState.ExactPreamp -> EqExactNumberDialog(
            title = stringResource(R.string.dsp_peq_preamp_label),
            initialValue = dspConfig.parametricPreampDb,
            minValue = PREAMP_MIN_DB,
            maxValue = PREAMP_MAX_DB,
            unitSuffix = "dB",
            decimals = 2,
            onConfirm = { viewModel.setDspParametricPreampDb(it) },
            onDismiss = { dialogState = PeqDialogState.None },
        )
        is PeqDialogState.ExactFreq -> EqExactNumberDialog(
            title = stringResource(R.string.dsp_exact_freq_title, dlg.bandIndex + 1),
            initialValue = dspConfig.parametricBands.getOrNull(dlg.bandIndex)?.freqHz ?: 1000f,
            minValue = PEQ_MIN_FREQ_HZ,
            maxValue = PEQ_MAX_FREQ_HZ,
            unitSuffix = "Hz",
            decimals = 1,
            onConfirm = { freq ->
                viewModel.updateDspParametricBand(dlg.bandIndex) { it.copy(freqHz = freq) }
            },
            onDismiss = { dialogState = PeqDialogState.None },
        )
        is PeqDialogState.ExactQ -> EqExactNumberDialog(
            title = stringResource(R.string.dsp_exact_q_title, dlg.bandIndex + 1),
            initialValue = dspConfig.parametricBands.getOrNull(dlg.bandIndex)?.q ?: 1.41f,
            minValue = PEQ_MIN_Q,
            maxValue = PEQ_MAX_Q,
            unitSuffix = "",
            decimals = 2,
            onConfirm = { q ->
                viewModel.updateDspParametricBand(dlg.bandIndex) { it.copy(q = q) }
            },
            onDismiss = { dialogState = PeqDialogState.None },
        )
        is PeqDialogState.ExactGain -> EqExactNumberDialog(
            title = stringResource(R.string.dsp_exact_gain_title, dlg.bandIndex + 1),
            initialValue = dspConfig.parametricBands.getOrNull(dlg.bandIndex)?.gainDb ?: 0f,
            minValue = PEQ_MIN_GAIN_DB,
            maxValue = PEQ_MAX_GAIN_DB,
            unitSuffix = "dB",
            decimals = 2,
            onConfirm = { gain ->
                viewModel.updateDspParametricBand(dlg.bandIndex) { it.copy(gainDb = gain) }
            },
            onDismiss = { dialogState = PeqDialogState.None },
        )
    }
}

// ═══ Sub-components ═══
@Composable
internal fun PeqPreampCard(
    preampDb: Float,
    onPreampChange: (Float) -> Unit,
    onValueClick: () -> Unit,
) {
    val valueText = remember(preampDb) { formatSignedDb(preampDb) }
    PeqSliderCard(
        label = stringResource(R.string.dsp_peq_preamp_label),
        valueText = valueText,
        value = preampDb.coerceIn(PREAMP_MIN_DB, PREAMP_MAX_DB),
        valueRange = PREAMP_MIN_DB..PREAMP_MAX_DB,
        enabled = true,
        verticalPadding = 12.dp,
        onValueChange = { raw -> onPreampChange(roundHundredths(raw)) },
        onValueClick = onValueClick,
    )
}

@Composable
internal fun BandTabStrip(
    bands: List<PeqBand>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val tabListState = rememberLazyListState()
    val canScrollBack by remember(tabListState) { derivedStateOf { tabListState.canScrollBackward } }
    val canScrollFwd by remember(tabListState) { derivedStateOf { tabListState.canScrollForward } }
    LazyRow(
        state = tabListState,
        modifier = Modifier
            .fillMaxWidth()
            .horizontalFadingEdge(
                enabled = canScrollBack || canScrollFwd,
                startEdgeWidth = 14.dp,
                endEdgeWidth = 18.dp,
                fadeOverlayColor = colorScheme.surface,
                fadeFactorsProvider = {
                    (if (canScrollBack) 1f else 0f) to (if (canScrollFwd) 1f else 0f)
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(
            items = bands,
            key = { idx, _ -> idx },
            contentType = { _, _ -> "peq_band_tab" },
        ) { idx, band ->
            val selected = idx == selectedIndex
            val hasEffect = band.hasEffect()
            val bg = if (selected) colorScheme.secondaryContainer else colorScheme.surfaceContainerLow
            val border = if (selected) {
                colorScheme.primary.copy(alpha = 0.35f)
            } else {
                colorScheme.outlineVariant.copy(alpha = 0.25f)
            }
            val fg = when {
                selected -> colorScheme.onSecondaryContainer
                band.enabled && (band.type != PeqFilterType.BYPASS) -> colorScheme.onSurface
                else -> colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            }

            Row(
                modifier = Modifier
                    .clip(PEQ_BAND_TAB_SHAPE)
                    .background(bg, PEQ_BAND_TAB_SHAPE)
                    .border(1.dp, border, PEQ_BAND_TAB_SHAPE)
                    .noRippleClickable { onSelect(idx) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = stringResource(R.string.dsp_band_label, idx + 1),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                )
                if (hasEffect) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(colorScheme.primary, CircleShape),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SelectedBandControlCards(
    bandIndex: Int,
    band: PeqBand,
    onUpdateBand: ((PeqBand) -> PeqBand) -> Unit,
    onResetBand: () -> Unit,
    onFreqTap: () -> Unit,
    onQTap: () -> Unit,
    onGainTap: () -> Unit,
) {
    val supportsGain = band.type.supportsGain()
    val freqNorm = freqToLogNorm(band.freqHz)
    val qNorm = qToLogNorm(band.q)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PeqSliderCard(
            label = stringResource(R.string.dsp_peq_frequency_label),
            valueText = String.format(Locale.US, "%.1f Hz", band.freqHz),
            value = freqNorm,
            valueRange = 0f..1f,
            enabled = band.type != PeqFilterType.BYPASS,
            onValueChange = { norm -> onUpdateBand { it.copy(freqHz = logNormToFreq(norm)) } },
            onValueClick = onFreqTap,
        )

        PeqSliderCard(
            label = stringResource(R.string.dsp_peq_q_label),
            valueText = String.format(Locale.US, "%.2f", band.q),
            value = qNorm,
            valueRange = 0f..1f,
            enabled = band.type != PeqFilterType.BYPASS,
            onValueChange = { norm -> onUpdateBand { it.copy(q = logNormToQ(norm)) } },
            onValueClick = onQTap,
        )

        PeqSliderCard(
            label = stringResource(R.string.dsp_peq_gain_label),
            valueText = formatSignedDb(band.gainDb),
            value = band.gainDb.coerceIn(PEQ_MIN_GAIN_DB, PEQ_MAX_GAIN_DB),
            valueRange = PEQ_MIN_GAIN_DB..PEQ_MAX_GAIN_DB,
            enabled = supportsGain,
            onValueChange = { raw -> onUpdateBand { it.copy(gainDb = roundHundredths(raw)) } },
            onValueClick = onGainTap,
        )

        FilterTypeCard(
            bandIndex = bandIndex,
            band = band,
            onTypeSelected = { newType -> onUpdateBand { it.copy(type = newType) } },
            onToggleEnabled = { en -> onUpdateBand { it.copy(enabled = en) } },
            onResetBand = onResetBand,
        )
    }
}

@Composable
internal fun PeqSliderCard(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueClick: () -> Unit,
    verticalPadding: Dp = 10.dp,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (enabled) 1f else 0.52f }
            .background(colorScheme.surfaceContainerLow, PEQ_CONTROL_CARD_SHAPE)
            .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.28f), PEQ_CONTROL_CARD_SHAPE)
            .padding(horizontal = 16.dp, vertical = verticalPadding),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colorScheme.primary,
                modifier = Modifier
                    .clip(PEQ_VALUE_CHIP_SHAPE)
                    .noRippleClickable(enabled = enabled, onClick = onValueClick)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        val paramTarget = value.coerceIn(valueRange.start, valueRange.endInclusive)
        val interactionSource = remember { MutableInteractionSource() }
        val isDragged by interactionSource.collectIsDraggedAsState()
        var sliderValue by remember(valueRange) { mutableFloatStateOf(paramTarget) }
        LaunchedEffect(paramTarget, isDragged) {
            if (!isDragged && (sliderValue != paramTarget)) {
                sliderValue = paramTarget
            }
        }
        Slider(
            value = sliderValue,
            onValueChange = { raw ->
                val clamped = raw.coerceIn(valueRange.start, valueRange.endInclusive)
                sliderValue = clamped
                onValueChange(clamped)
            },
            enabled = enabled,
            valueRange = valueRange,
            interactionSource = interactionSource,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun FilterTypeCard(
    bandIndex: Int,
    band: PeqBand,
    onTypeSelected: (PeqFilterType) -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onResetBand: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }
    val selectedTypeLabel = filterTypeDisplayName(band.type)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colorScheme.surfaceContainerLow, PEQ_CONTROL_CARD_SHAPE)
            .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.28f), PEQ_CONTROL_CARD_SHAPE)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.dsp_peq_type_label),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
            )
            Box {
                Row(
                    modifier = Modifier
                        .clip(SETTINGS_PILL_SHAPE)
                        .background(colorScheme.secondaryContainer, SETTINGS_PILL_SHAPE)
                        .noRippleClickable { menuExpanded = true }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = selectedTypeLabel,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                }

                AppDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    PeqFilterType.entries.forEach { filterType ->
                        val isSelected = filterType == band.type
                        FastDropdownMenuItem(
                            text = {
                                Text(
                                    text = filterTypeDisplayName(filterType),
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) colorScheme.primary else colorScheme.onSurface,
                                )
                            },
                            trailingIcon = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        tint = colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                menuExpanded = false
                                onTypeSelected(filterType)
                            },
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.dsp_peq_band_enable_label, bandIndex + 1),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
                Switch(
                    checked = band.enabled && (band.type != PeqFilterType.BYPASS),
                    onCheckedChange = onToggleEnabled,
                )
            }
            Row(
                modifier = Modifier
                    .clip(SETTINGS_PILL_SHAPE)
                    .background(colorScheme.surfaceContainerHigh, SETTINGS_PILL_SHAPE)
                    .noRippleClickable(onClick = onResetBand)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = stringResource(R.string.dsp_peq_reset_band),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun filterTypeDisplayName(type: PeqFilterType): String = when (type) {
    PeqFilterType.PEAKING -> stringResource(R.string.dsp_filter_peaking)
    PeqFilterType.LOW_SHELF -> stringResource(R.string.dsp_filter_low_shelf)
    PeqFilterType.HIGH_SHELF -> stringResource(R.string.dsp_filter_high_shelf)
    PeqFilterType.LOW_PASS -> stringResource(R.string.dsp_filter_low_pass)
    PeqFilterType.HIGH_PASS -> stringResource(R.string.dsp_filter_high_pass)
    PeqFilterType.BAND_PASS -> stringResource(R.string.dsp_filter_band_pass)
    PeqFilterType.BYPASS -> stringResource(R.string.dsp_filter_bypass)
}

// ═══ Private Math Helpers ═══
private fun formatSignedDb(db: Float): String =
    String.format(Locale.US, "%+.2f dB", if (abs(db) < 0.005f) 0f else db)

internal fun freqToLogNorm(freqHz: Float): Float {
    val clamped = freqHz.coerceIn(PEQ_MIN_FREQ_HZ, PEQ_MAX_FREQ_HZ).toDouble()
    return ((ln(clamped) - LOG_FREQ_MIN) / (LOG_FREQ_MAX - LOG_FREQ_MIN)).toFloat().coerceIn(0f, 1f)
}

internal fun logNormToFreq(norm: Float): Float {
    val t = norm.coerceIn(0f, 1f).toDouble()
    val raw = exp(LOG_FREQ_MIN + (t * (LOG_FREQ_MAX - LOG_FREQ_MIN))).toFloat()
    return ((raw * 10f).roundToInt() / 10f).coerceIn(PEQ_MIN_FREQ_HZ, PEQ_MAX_FREQ_HZ)
}

internal fun qToLogNorm(q: Float): Float {
    val clamped = q.coerceIn(PEQ_MIN_Q, PEQ_MAX_Q).toDouble()
    return ((ln(clamped) - LOG_Q_MIN) / (LOG_Q_MAX - LOG_Q_MIN)).toFloat().coerceIn(0f, 1f)
}

internal fun logNormToQ(norm: Float): Float {
    val t = norm.coerceIn(0f, 1f).toDouble()
    val raw = exp(LOG_Q_MIN + (t * (LOG_Q_MAX - LOG_Q_MIN))).toFloat()
    return roundHundredths(raw).coerceIn(PEQ_MIN_Q, PEQ_MAX_Q)
}

internal fun roundHundredths(value: Float): Float = (value * 100f).roundToInt() / 100f
