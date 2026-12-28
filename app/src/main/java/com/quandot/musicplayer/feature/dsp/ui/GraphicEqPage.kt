/** GraphicEqPage — Material 3 10-band ISO Graphic Equalizer page (31 Hz – 16 kHz + pinned Amp). */
package com.quandot.musicplayer.feature.dsp.ui

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.BUILT_IN_DSP_PRESETS
import com.quandot.musicplayer.core.model.EqMode
import com.quandot.musicplayer.core.model.GRAPHIC_EQ_MAX_GAIN_DB
import com.quandot.musicplayer.core.model.GRAPHIC_EQ_MIN_GAIN_DB
import com.quandot.musicplayer.core.model.GRAPHIC_EQ_SHORT_LABELS
import com.quandot.musicplayer.core.model.PRESET_ID_FLAT
import com.quandot.musicplayer.core.model.PeqBand
import com.quandot.musicplayer.core.model.RESPONSE_REF_SAMPLE_RATE
import com.quandot.musicplayer.feature.dsp.ui.components.EqActionPillRow
import com.quandot.musicplayer.feature.dsp.ui.components.EqDisableableContent
import com.quandot.musicplayer.feature.dsp.ui.components.EqExactNumberDialog
import com.quandot.musicplayer.feature.dsp.ui.components.EqImportDialog
import com.quandot.musicplayer.feature.dsp.ui.components.EqPresetPickerDialog
import com.quandot.musicplayer.feature.dsp.ui.components.EqSavePresetDialog
import com.quandot.musicplayer.feature.dsp.ui.components.EqShareDialog
import com.quandot.musicplayer.feature.dsp.ui.components.GraphicEqResponsePreview
import com.quandot.musicplayer.feature.dsp.ui.components.dspPresetDisplayName
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSubPageScaffold

// ═══ Constants & Dialog State ═══
internal const val FADER_STEP_DB = 0.5f
internal const val GEQ_BANDS_PER_PAGE = 5
internal const val GEQ_PAGE_COUNT = 2
internal val WIDE_BREAKPOINT_DP = 600.dp
internal val READOUT_CHIP_SHAPE = RoundedCornerShape(8.dp)
internal val NUDGE_BUTTON_SHAPE = RoundedCornerShape(10.dp)
internal const val THUMB_HIT_SLOP_DP = 28f

private val VERTICAL_FADER_DASH_EFFECT = PathEffect.dashPathEffect(floatArrayOf(2.5f, 9f), 0f)

internal sealed interface GeqDialogState {
    data object None : GeqDialogState
    data object PresetPicker : GeqDialogState
    data object SavePreset : GeqDialogState
    data object ImportProfile : GeqDialogState
    data object ShareProfile : GeqDialogState
    data class ExactGain(val targetIndex: Int) : GeqDialogState
}

// ═══ Public Composable ═══
@Composable
internal fun GraphicEqPage(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val dspConfig by viewModel.audiophileDspConfig.collectAsStateWithLifecycle()
    val audioOutputState by viewModel.audioOutputState.collectAsStateWithLifecycle()
    val customPresets by viewModel.customDspPresets.collectAsStateWithLifecycle()
    val activeSampleRateHz = audioOutputState.wireSampleRate
        .takeIf { it > 0 }
        ?.toDouble()
        ?: RESPONSE_REF_SAMPLE_RATE
    val graphicPresets = remember(customPresets) {
        BUILT_IN_DSP_PRESETS + customPresets.filter { it.mode == EqMode.GRAPHIC }
    }
    val activePreset = remember(graphicPresets, dspConfig.activeGraphicPresetId) {
        graphicPresets.firstOrNull { it.id == dspConfig.activeGraphicPresetId }
    }
    val isGeqActive = dspConfig.isEqModeActive(EqMode.GRAPHIC)
    val hasModified = dspConfig.hasGraphicEqModified()
    var dialogState by remember { mutableStateOf<GeqDialogState>(GeqDialogState.None) }

    val customLabel = stringResource(R.string.dsp_preset_custom)
    val activePresetLabel = activePreset?.let { dspPresetDisplayName(it) } ?: customLabel
    val importInvalidMsg = stringResource(R.string.dsp_autoeq_import_invalid)

    ProvideNoRipple {
        SettingsSubPageScaffold(
            title = stringResource(R.string.dsp_geq_title),
            safeInsets = safeInsets,
            safeStart = safeStart,
            safeEnd = safeEnd,
            onBackClick = onBackClick,
            actions = {
                CircleIconButton(
                    onClick = { viewModel.resetDspGraphicEqToFlat() },
                    icon = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.dsp_cd_reset_eq),
                    enabled = isGeqActive && hasModified,
                    size = 38.dp,
                    iconSize = 19.dp,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = isGeqActive,
                    onCheckedChange = { viewModel.setDspEqModeEnabled(EqMode.GRAPHIC, it) },
                    modifier = Modifier.padding(end = 12.dp),
                )
            },
        ) { contentModifier, _ ->
            EqDisableableContent(enabled = isGeqActive, modifier = contentModifier) {
                val layout = rememberAdaptiveLayoutInfo()
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    val isShortLandscape = layout.isLandscape && (layout.screenHeightDp < 460)
                    Column(
                        modifier = Modifier
                            .widthIn(max = 1120.dp)
                            .fillMaxSize()
                            .padding(start = safeStart, end = safeEnd, bottom = if (isShortLandscape) 6.dp else 12.dp),
                        verticalArrangement = Arrangement.spacedBy(if (isShortLandscape) 6.dp else 10.dp),
                    ) {
                        EqActionPillRow(
                            activePresetLabel = activePresetLabel,
                            hasActivePreset = (activePreset != null) && (activePreset.id != PRESET_ID_FLAT),
                            enabled = isGeqActive,
                            onPresetClick = { dialogState = GeqDialogState.PresetPicker },
                            onSaveClick = { dialogState = GeqDialogState.SavePreset },
                            onImportClick = { dialogState = GeqDialogState.ImportProfile },
                            onShareClick = { dialogState = GeqDialogState.ShareProfile },
                        )

                        GraphicEqResponsePreview(
                            bands = dspConfig.graphicBands,
                            preampDb = dspConfig.graphicPreampDb,
                            isEnabled = isGeqActive,
                            sampleRateHz = activeSampleRateHz,
                            graphHeight = if (isShortLandscape) 54.dp else 82.dp,
                        )

                        GraphicEqFaderDeck(
                            preampDb = dspConfig.graphicPreampDb,
                            bands = dspConfig.graphicBands,
                            isActive = isGeqActive,
                            onPreampChange = { viewModel.setDspGraphicPreampDb(it) },
                            onBandGainChange = { idx, gain -> viewModel.setDspGraphicBandGain(idx, gain) },
                            onValueTap = { targetIdx -> dialogState = GeqDialogState.ExactGain(targetIdx) },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }

    when (val dlg = dialogState) {
        GeqDialogState.None -> Unit
        GeqDialogState.PresetPicker -> EqPresetPickerDialog(
            title = stringResource(R.string.dsp_presets_dialog_title),
            presets = graphicPresets,
            selectedPresetId = dspConfig.activeGraphicPresetId,
            onSelect = { viewModel.applyDspPreset(it) },
            onSelectCustom = { viewModel.selectDspCustomPresetSlot(EqMode.GRAPHIC) },
            onDeleteCustom = { viewModel.deleteCustomDspPreset(it) },
            onDismiss = { dialogState = GeqDialogState.None },
        )
        GeqDialogState.SavePreset -> EqSavePresetDialog(
            onSave = { name -> viewModel.saveCustomDspPreset(name, EqMode.GRAPHIC) },
            onDismiss = { dialogState = GeqDialogState.None },
        )
        GeqDialogState.ImportProfile -> EqImportDialog(
            title = stringResource(R.string.dsp_geq_import_title),
            hintText = stringResource(R.string.dsp_geq_import_hint),
            onImportText = { raw, presetName ->
                val result = viewModel.importGraphicEqText(raw, presetName)
                if (result == null) {
                    importInvalidMsg
                } else {
                    val msgRes = if (result.hasWarnings) R.string.dsp_geq_import_snapped_warn else R.string.dsp_geq_import_success
                    Toast.makeText(context, resources.getString(msgRes, result.appliedFilterCount), Toast.LENGTH_LONG).show()
                    null
                }
            },
            onDismiss = { dialogState = GeqDialogState.None },
        )
        GeqDialogState.ShareProfile -> EqShareDialog(
            title = stringResource(R.string.dsp_geq_export_title),
            exportText = viewModel.exportGraphicEqText(),
            onDismiss = { dialogState = GeqDialogState.None },
        )
        is GeqDialogState.ExactGain -> {
            val isAmp = dlg.targetIndex < 0
            val title = if (isAmp) {
                stringResource(R.string.dsp_geq_exact_amp_title)
            } else {
                stringResource(R.string.dsp_geq_exact_band_title, GRAPHIC_EQ_SHORT_LABELS.getOrElse(dlg.targetIndex) { "" })
            }
            val currentVal = if (isAmp) dspConfig.graphicPreampDb else dspConfig.graphicBands.getOrNull(dlg.targetIndex)?.gainDb ?: 0f
            EqExactNumberDialog(
                title = title,
                initialValue = currentVal,
                minValue = GRAPHIC_EQ_MIN_GAIN_DB,
                maxValue = GRAPHIC_EQ_MAX_GAIN_DB,
                unitSuffix = "dB",
                decimals = 1,
                onConfirm = { newVal ->
                    if (isAmp) viewModel.setDspGraphicPreampDb(newVal) else viewModel.setDspGraphicBandGain(dlg.targetIndex, newVal)
                },
                onDismiss = { dialogState = GeqDialogState.None },
            )
        }
    }
}

// ═══ Responsive Fader Deck (Pinned Amp + 2-Page Pager / Full Tablet Row) ═══
@Composable
internal fun GraphicEqFaderDeck(
    preampDb: Float,
    bands: List<PeqBand>,
    isActive: Boolean,
    onPreampChange: (Float) -> Unit,
    onBandGainChange: (Int, Float) -> Unit,
    onValueTap: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val layout = rememberAdaptiveLayoutInfo()
    Box(modifier = modifier) {
        val isWide = layout.screenWidthDp >= 600
        val pagerState = rememberPagerState(pageCount = { GEQ_PAGE_COUNT })
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(modifier = Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                    VerticalEqFader(
                        label = stringResource(R.string.dsp_geq_amp_label),
                        gainDb = preampDb,
                        isAccent = true,
                        isActive = isActive,
                        onGainChange = onPreampChange,
                        onValueClick = { onValueTap(-1) },
                        modifier = Modifier
                            .width(54.dp)
                            .fillMaxHeight(),
                    )
                    DbScaleLegend(
                        modifier = Modifier
                            .width(34.dp)
                            .fillMaxHeight(),
                    )
                }

                VerticalDivider(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(vertical = 26.dp, horizontal = 2.dp),
                    color = colorScheme.outlineVariant.copy(alpha = 0.45f),
                )

                if (isWide) {
                    Row(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        bands.forEachIndexed { idx, band ->
                            VerticalEqFader(
                                label = GRAPHIC_EQ_SHORT_LABELS[idx],
                                gainDb = band.gainDb,
                                isAccent = false,
                                isActive = isActive,
                                onGainChange = { onBandGainChange(idx, it) },
                                onValueClick = { onValueTap(idx) },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                    }
                } else {
                    HorizontalPager(state = pagerState, modifier = Modifier.weight(1f).fillMaxHeight()) { page ->
                        val startIdx = page * GEQ_BANDS_PER_PAGE
                        val endIdx = (startIdx + GEQ_BANDS_PER_PAGE).coerceAtMost(bands.size)
                        Row(modifier = Modifier.fillMaxSize()) {
                            for (idx in startIdx until endIdx) {
                                VerticalEqFader(
                                    label = GRAPHIC_EQ_SHORT_LABELS[idx],
                                    gainDb = bands[idx].gainDb,
                                    isAccent = false,
                                    isActive = isActive,
                                    onGainChange = { onBandGainChange(idx, it) },
                                    onValueClick = { onValueTap(idx) },
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            }
                        }
                    }
                }
            }

            if (!isWide) {
                val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
                Spacer(modifier = Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(modifier = Modifier.width(93.dp))
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        repeat(GEQ_PAGE_COUNT) { idx ->
                            val selected = pagerState.currentPage == idx
                            val dotColor by animateColorAsState(
                                targetValue = if (selected) colorScheme.primary else colorScheme.outlineVariant,
                                animationSpec = M3Motion.effectTween(180, enabled = animationsEnabled),
                                label = "GeqPagerDot",
                            )
                            val dotWidth by animateDpAsState(
                                targetValue = if (selected) 16.dp else 6.dp,
                                animationSpec = M3Motion.spatialSpring(
                                    visibilityThreshold = 0.5.dp,
                                    enabled = animationsEnabled,
                                ),
                                label = "GeqPagerDotWidth",
                            )
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .size(width = dotWidth, height = 6.dp)
                                    .graphicsLayer { alpha = if (selected) 1f else 0.72f }
                                    .background(dotColor, CircleShape),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DbScaleLegend(modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp)
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = modifier.padding(top = 56.dp, bottom = 56.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = "+12", style = style, color = color, maxLines = 1)
        Text(text = "0", style = style, color = color, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(text = "-12", style = style, color = color, maxLines = 1)
    }
}

// ═══ Single Vertical Fader Column ═══
@Composable
internal fun VerticalEqFader(
    label: String,
    gainDb: Float,
    isAccent: Boolean,
    isActive: Boolean,
    onGainChange: (Float) -> Unit,
    onValueClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    val latestGain by rememberUpdatedState(gainDb)
    val latestOnChange by rememberUpdatedState(onGainChange)
    var lastTapMs by remember { mutableLongStateOf(0L) }
    var lastTapY by remember { mutableFloatStateOf(0f) }

    val isNonZero = abs(gainDb) >= 0.05f
    val activeTrackColor = when {
        !isActive -> colorScheme.outline.copy(alpha = 0.55f)
        isAccent -> colorScheme.primary
        else -> colorScheme.primary.copy(alpha = 0.85f)
    }
    val thumbColor = when {
        !isActive -> colorScheme.surfaceContainerHighest
        isAccent || isNonZero -> colorScheme.primary
        else -> colorScheme.outline
    }
    val thumbGlyphColor = if (isActive && (isAccent || isNonZero)) colorScheme.onPrimary else colorScheme.surface
    val dotTrackColor = colorScheme.outlineVariant.copy(alpha = 0.72f)
    val zeroTickColor = colorScheme.onSurfaceVariant.copy(alpha = 0.50f)
    val thumbHitSlopPx = with(density) { THUMB_HIT_SLOP_DP.dp.toPx() }
    val nudgeColor = if (isActive) colorScheme.primary else colorScheme.onSurfaceVariant

    val formattedVal = remember(gainDb) {
        String.format(Locale.US, "%+.1f", if (abs(gainDb) < 0.05f) 0f else gainDb)
    }

    fun nudgeGain(deltaDb: Float) {
        val next = (latestGain + deltaDb).coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB)
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        latestOnChange(roundTenths(next))
    }

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = formattedVal,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = if (isAccent || isNonZero) FontWeight.Bold else FontWeight.Medium,
            ),
            color = if (isAccent) colorScheme.primary else colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            modifier = Modifier
                .clip(READOUT_CHIP_SHAPE)
                .noRippleClickable(onClick = onValueClick)
                .padding(horizontal = 3.dp, vertical = 4.dp),
        )

        FaderNudgeButton(symbol = "+", color = nudgeColor) { nudgeGain(FADER_STEP_DB) }

        Canvas(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(thumbHitSlopPx) {
                    val dashOffsetPad = 14.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val usableH = (size.height.toFloat() - (dashOffsetPad * 2f)).coerceAtLeast(1f)
                        val dbRange = GRAPHIC_EQ_MAX_GAIN_DB - GRAPHIC_EQ_MIN_GAIN_DB

                        fun yToDb(y: Float): Float {
                            val norm = ((y - dashOffsetPad) / usableH).coerceIn(0f, 1f)
                            return roundTenths((GRAPHIC_EQ_MAX_GAIN_DB - (norm * dbRange)).coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB))
                        }

                        fun dbToY(db: Float): Float =
                            dashOffsetPad + (((GRAPHIC_EQ_MAX_GAIN_DB - db) / dbRange) * usableH)

                        val dragStart = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ ->
                            change.consume()
                            latestOnChange(yToDb(change.position.y))
                        }

                        if (dragStart != null) {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == dragStart.id } ?: break
                                if (!change.pressed) break
                                change.consume()
                                latestOnChange(yToDb(change.position.y))
                            }
                            return@awaitEachGesture
                        }

                        val upEvent = currentEvent.changes.firstOrNull { it.id == down.id }
                        if ((upEvent != null) && !upEvent.isConsumed && !upEvent.pressed) {
                            val now = System.currentTimeMillis()
                            val nearThumb = abs(down.position.y - dbToY(latestGain)) <= thumbHitSlopPx
                            val isDoubleTap = ((now - lastTapMs) <= viewConfiguration.doubleTapTimeoutMillis) &&
                                (abs(down.position.y - lastTapY) <= thumbHitSlopPx)
                            if (isDoubleTap && nearThumb) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                latestOnChange(0f)
                                lastTapMs = 0L
                            } else {
                                lastTapMs = now
                                lastTapY = down.position.y
                            }
                        }
                    }
                },
        ) {
            val padY = 14.dp.toPx()
            val trackH = (size.height - (padY * 2f)).coerceAtLeast(1f)
            val cx = size.width * 0.5f

            fun dbToY(db: Float): Float {
                val clamped = db.coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB)
                return padY + (((GRAPHIC_EQ_MAX_GAIN_DB - clamped) / (GRAPHIC_EQ_MAX_GAIN_DB - GRAPHIC_EQ_MIN_GAIN_DB)) * trackH)
            }

            val zeroY = dbToY(0f)
            val thumbY = dbToY(gainDb)

            drawLine(
                color = zeroTickColor,
                start = Offset(4.dp.toPx(), zeroY),
                end = Offset(size.width - 4.dp.toPx(), zeroY),
                strokeWidth = 1.dp.toPx(),
            )
            drawLine(
                color = dotTrackColor,
                start = Offset(cx, padY),
                end = Offset(cx, padY + trackH),
                strokeWidth = 1.8.dp.toPx(),
                pathEffect = VERTICAL_FADER_DASH_EFFECT,
                cap = StrokeCap.Round,
            )
            if (isNonZero) {
                drawLine(
                    color = activeTrackColor,
                    start = Offset(cx, zeroY),
                    end = Offset(cx, thumbY),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            val thumbW = 30.dp.toPx().coerceAtMost(size.width - 6.dp.toPx())
            val thumbH = 16.dp.toPx()
            drawRoundRect(
                color = thumbColor,
                topLeft = Offset(cx - (thumbW * 0.5f), thumbY - (thumbH * 0.5f)),
                size = Size(thumbW, thumbH),
                cornerRadius = CornerRadius(thumbH * 0.5f, thumbH * 0.5f),
            )
            val notchHalfW = 4.dp.toPx()
            drawLine(
                color = thumbGlyphColor,
                start = Offset(cx - notchHalfW, thumbY),
                end = Offset(cx + notchHalfW, thumbY),
                strokeWidth = 1.8.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }

        FaderNudgeButton(symbol = "−", color = nudgeColor) { nudgeGain(-FADER_STEP_DB) }

        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (isAccent) FontWeight.Bold else FontWeight.Medium,
            ),
            color = if (isAccent) colorScheme.primary else colorScheme.onSurface,
            maxLines = 1,
            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
        )
    }
}

@Composable
private fun FaderNudgeButton(
    symbol: String,
    color: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(width = 32.dp, height = 28.dp)
            .clip(NUDGE_BUTTON_SHAPE)
            .noRippleClickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = symbol, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = color)
    }
}

// ═══ Private Helpers ═══
internal fun roundTenths(value: Float): Float = (value * 10f).roundToInt() / 10f
