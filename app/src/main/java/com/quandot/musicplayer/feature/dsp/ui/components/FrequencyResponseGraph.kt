/** FrequencyResponseGraph — Material 3 RBJ frequency-response canvases for Graphic & Parametric EQ. */
package com.quandot.musicplayer.feature.dsp.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import com.quandot.musicplayer.core.model.BiquadFrequencyResponse
import com.quandot.musicplayer.core.model.PEQ_MAX_FREQ_HZ
import com.quandot.musicplayer.core.model.PEQ_MAX_GAIN_DB
import com.quandot.musicplayer.core.model.PEQ_MIN_FREQ_HZ
import com.quandot.musicplayer.core.model.PEQ_MIN_GAIN_DB
import com.quandot.musicplayer.core.model.PeqBand
import com.quandot.musicplayer.core.model.PeqFilterType
import com.quandot.musicplayer.core.model.RESPONSE_REF_SAMPLE_RATE
import com.quandot.musicplayer.core.model.resolveEffectiveGraphicEq

// ═══ Constants ═══
internal val GRAPH_SHAPE = RoundedCornerShape(18.dp)

internal val PREVIEW_GRAPH_SHAPE = RoundedCornerShape(14.dp)

internal val MINOR_GRID_FREQS = floatArrayOf(
    30f, 40f, 50f, 60f, 70f, 80f, 90f,
    200f, 300f, 400f, 500f, 600f, 700f, 800f, 900f,
    2000f, 3000f, 4000f, 5000f, 6000f, 7000f, 8000f, 9000f,
    20000f,
)

internal val MAJOR_GRID_FREQS = floatArrayOf(100f, 1000f, 10000f)

internal val LABELED_FREQS = listOf(100f to "100", 1000f to "1k", 10000f to "10k")

internal val TICKS_18_DB = listOf(18f, 12f, 6f, 0f, -6f, -12f, -18f)

internal const val CURVE_SAMPLES = 156

internal const val DEFAULT_GRAPH_MAX_DB = 12f

internal const val EXPANDED_GRAPH_MAX_DB = 18f

internal const val HANDLE_HIT_RADIUS_DP = 32f

internal val LOG_MIN_FREQ = ln(PEQ_MIN_FREQ_HZ.toDouble())

internal val LOG_MAX_FREQ = ln(PEQ_MAX_FREQ_HZ.toDouble())

internal val LOG_FREQ_RANGE = LOG_MAX_FREQ - LOG_MIN_FREQ

internal val PREAMP_DASH_EFFECT = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)

// ═══ Interactive Parametric EQ Graph ═══
@Composable
fun FrequencyResponseGraph(
    bands: List<PeqBand>,
    preampDb: Float,
    selectedBandIndex: Int,
    peqEnabled: Boolean,
    modifier: Modifier = Modifier,
    onSelectBand: (Int) -> Unit = {},
    onBandDrag: (index: Int, freqHz: Float, gainDb: Float) -> Unit = { _, _, _ -> },
    showControlNodes: Boolean = true,
    graphHeight: Dp = 216.dp,
) {
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val curveSamples = remember(bands, preampDb, peqEnabled) {
        sampleCombinedCurve(bands, preampDb, peqEnabled)
    }
    val selectedBand = bands.getOrNull(selectedBandIndex)
    val selectedBandSamples = remember(selectedBand, showControlNodes) {
        if (showControlNodes && (selectedBand != null) && selectedBand.hasEffect()) {
            FloatArray(CURVE_SAMPLES) { i ->
                val t = i.toDouble() / (CURVE_SAMPLES - 1).toDouble()
                val f = exp(LOG_MIN_FREQ + (t * LOG_FREQ_RANGE))
                BiquadFrequencyResponse.evaluateBandDb(selectedBand, f).toFloat()
            }
        } else {
            null
        }
    }
    val displayMaxDb = EXPANDED_GRAPH_MAX_DB
    val displayMinDb = -displayMaxDb

    val latestBands by rememberUpdatedState(bands)
    val latestSelectedIdx by rememberUpdatedState(selectedBandIndex)
    val latestPeqEnabled by rememberUpdatedState(peqEnabled)
    val latestMaxDb by rememberUpdatedState(displayMaxDb)
    val latestOnSelectBand by rememberUpdatedState(onSelectBand)
    val latestOnBandDrag by rememberUpdatedState(onBandDrag)

    val axisStyle = remember(colorScheme.onSurfaceVariant) {
        TextStyle(
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurfaceVariant.copy(alpha = 0.80f),
        )
    }
    val nodeTextStyle = remember(colorScheme.onPrimary) {
        TextStyle(
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            color = colorScheme.onPrimary,
        )
    }
    val inactiveNodeTextStyle = remember(nodeTextStyle, colorScheme.onSurfaceVariant) {
        nodeTextStyle.copy(color = colorScheme.onSurfaceVariant)
    }
    val dbTickLayouts = remember(textMeasurer, axisStyle) {
        TICKS_18_DB.map { db ->
            val label = if (db > 0f) "+${db.toInt()}" else db.toInt().toString()
            db to textMeasurer.measure(label, style = axisStyle)
        }
    }
    val freqLabelLayouts = remember(textMeasurer, axisStyle) {
        LABELED_FREQS.map { (freq, label) ->
            freq to textMeasurer.measure(label, style = axisStyle)
        }
    }
    val bandNumberLayouts = remember(textMeasurer, nodeTextStyle, inactiveNodeTextStyle, bands.size) {
        Array(bands.size) { idx ->
            val text = (idx + 1).toString()
            textMeasurer.measure(text, style = nodeTextStyle) to
                textMeasurer.measure(text, style = inactiveNodeTextStyle)
        }
    }
    val bandFillPath = remember { Path() }
    val curvePath = remember { Path() }
    val fillPath = remember { Path() }

    val hitRadiusPx = with(density) { HANDLE_HIT_RADIUS_DP.dp.toPx() }
    val padLeftPx = with(density) { 30.dp.toPx() }
    val padRightPx = with(density) { 10.dp.toPx() }
    val padTopPx = with(density) { 12.dp.toPx() }
    val padBottomPx = with(density) { 22.dp.toPx() }

    val primaryColor = colorScheme.primary
    val tertiaryColor = colorScheme.tertiary
    val errorColor = colorScheme.error
    val minorGridColor = colorScheme.outlineVariant.copy(alpha = 0.28f)
    val majorGridColor = colorScheme.primary.copy(alpha = 0.28f)
    val zeroLineColor = colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
    val plotTint = colorScheme.primaryContainer.copy(alpha = 0.22f)
    val cardBg = colorScheme.surfaceContainerLow

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(graphHeight)
            .background(cardBg, GRAPH_SHAPE)
            .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.36f), GRAPH_SHAPE)
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        val canvasModifier = if (showControlNodes) {
            Modifier
                .fillMaxSize()
                .pointerInput(hitRadiusPx, padLeftPx, padRightPx, padTopPx, padBottomPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val plotW = (size.width.toFloat() - padLeftPx - padRightPx).coerceAtLeast(1f)
                        val plotH = (size.height.toFloat() - padTopPx - padBottomPx).coerceAtLeast(1f)

                        fun freqToX(freqHz: Float): Float = padLeftPx + (freqLogNorm(freqHz) * plotW)

                        fun dbToY(db: Float): Float {
                            val maxDb = latestMaxDb
                            val clamped = db.coerceIn(-maxDb, maxDb)
                            return padTopPx + (((maxDb - clamped) / (maxDb * 2f)) * plotH)
                        }

                        fun xToFreq(x: Float): Float {
                            val norm = ((x - padLeftPx) / plotW).coerceIn(0f, 1f).toDouble()
                            return exp(LOG_MIN_FREQ + (norm * LOG_FREQ_RANGE)).toFloat()
                                .coerceIn(PEQ_MIN_FREQ_HZ, PEQ_MAX_FREQ_HZ)
                        }

                        fun yToDb(y: Float): Float {
                            val maxDb = latestMaxDb
                            val norm = ((y - padTopPx) / plotH).coerceIn(0f, 1f)
                            val raw = maxDb - (norm * (maxDb * 2f))
                            return ((raw * 10f).roundToInt() / 10f).coerceIn(PEQ_MIN_GAIN_DB, PEQ_MAX_GAIN_DB)
                        }

                        val curBands = latestBands
                        var bestIdx = -1
                        var bestDist = Float.MAX_VALUE
                        for (idx in curBands.indices) {
                            val b = curBands[idx]
                            val nx = freqToX(b.freqHz)
                            val ny = dbToY(if (b.type.supportsGain()) b.gainDb else 0f)
                            val dist = hypot(down.position.x - nx, down.position.y - ny)
                            if (dist < bestDist) {
                                bestDist = dist
                                bestIdx = idx
                            }
                        }

                        val targetIdx = if ((bestIdx >= 0) && (bestDist <= hitRadiusPx)) {
                            bestIdx
                        } else {
                            latestSelectedIdx.coerceIn(0, (curBands.size - 1).coerceAtLeast(0))
                        }
                        if ((bestIdx >= 0) && (bestDist <= hitRadiusPx)) {
                            latestOnSelectBand(targetIdx)
                        }

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val delta = change.positionChange()
                            if (delta != Offset.Zero) {
                                change.consume()
                                latestOnBandDrag(targetIdx, xToFreq(change.position.x), yToDb(change.position.y))
                            }
                        }
                    }
                }
        } else {
            Modifier.fillMaxSize()
        }

        Box(
            modifier = canvasModifier.drawWithCache {
                val plotW = (size.width - padLeftPx - padRightPx).coerceAtLeast(1f)
                val plotH = (size.height - padTopPx - padBottomPx).coerceAtLeast(1f)
                val curveStroke = Stroke(
                    width = 2.4.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val selectedNodeStroke = Stroke(width = 1.6.dp.toPx())
                val normalNodeStroke = Stroke(width = 1.2.dp.toPx())
                val minorStrokeW = 0.8.dp.toPx()
                val majorStrokeW = 1.1.dp.toPx()
                val zeroStrokeW = 1.3.dp.toPx()
                val dbTickStrokeW = 0.9.dp.toPx()
                val preampStrokeW = 1.2.dp.toPx()
                val selectedRadius = 11.dp.toPx()
                val normalRadius = 8.dp.toPx()
                val haloRadius = 17.dp.toPx()
                val activeFillBrush = Brush.verticalGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = 0.24f),
                        primaryColor.copy(alpha = 0.04f),
                    ),
                    startY = padTopPx,
                    endY = padTopPx + plotH,
                )
                val clipFillBrush = Brush.verticalGradient(
                    colors = listOf(
                        errorColor.copy(alpha = 0.22f),
                        errorColor.copy(alpha = 0.036f),
                    ),
                    startY = padTopPx,
                    endY = padTopPx + plotH,
                )
                val minorGridXs = FloatArray(MINOR_GRID_FREQS.size) { i ->
                    padLeftPx + (freqLogNorm(MINOR_GRID_FREQS[i]) * plotW)
                }
                val majorGridXs = FloatArray(MAJOR_GRID_FREQS.size) { i ->
                    padLeftPx + (freqLogNorm(MAJOR_GRID_FREQS[i]) * plotW)
                }

                onDrawBehind {
                    fun freqToX(freqHz: Float): Float = padLeftPx + (freqLogNorm(freqHz) * plotW)

                    fun dbToY(db: Float): Float {
                        val clamped = db.coerceIn(displayMinDb, displayMaxDb)
                        return padTopPx + (((displayMaxDb - clamped) / (displayMaxDb - displayMinDb)) * plotH)
                    }

                    drawRect(
                        color = plotTint,
                        topLeft = Offset(padLeftPx, padTopPx),
                        size = Size(plotW, plotH),
                    )

                    for (x in minorGridXs) {
                        drawLine(
                            color = minorGridColor,
                            start = Offset(x, padTopPx),
                            end = Offset(x, padTopPx + plotH),
                            strokeWidth = minorStrokeW,
                        )
                    }
                    for (x in majorGridXs) {
                        drawLine(
                            color = majorGridColor,
                            start = Offset(x, padTopPx),
                            end = Offset(x, padTopPx + plotH),
                            strokeWidth = majorStrokeW,
                        )
                    }

                    for ((db, measured) in dbTickLayouts) {
                        val y = dbToY(db)
                        drawLine(
                            color = if (db == 0f) zeroLineColor else majorGridColor.copy(alpha = 0.45f),
                            start = Offset(padLeftPx, y),
                            end = Offset(padLeftPx + plotW, y),
                            strokeWidth = if (db == 0f) zeroStrokeW else dbTickStrokeW,
                        )
                        val labelX = (padLeftPx - measured.size.width - 5.dp.toPx()).coerceAtLeast(0f)
                        val labelY = (y - (measured.size.height * 0.5f)).coerceIn(0f, size.height - measured.size.height)
                        drawText(
                            textLayoutResult = measured,
                            topLeft = Offset(labelX, labelY),
                        )
                    }

                    for ((f, measured) in freqLabelLayouts) {
                        val x = (freqToX(f) - (measured.size.width * 0.5f))
                            .coerceIn(padLeftPx, (padLeftPx + plotW) - measured.size.width)
                        drawText(
                            textLayoutResult = measured,
                            topLeft = Offset(x, padTopPx + plotH + 4.dp.toPx()),
                        )
                    }

                    if ((abs(preampDb) >= 0.05f) && latestPeqEnabled) {
                        val py = dbToY(preampDb)
                        drawLine(
                            color = tertiaryColor.copy(alpha = 0.72f),
                            start = Offset(padLeftPx, py),
                            end = Offset(padLeftPx + plotW, py),
                            strokeWidth = preampStrokeW,
                            pathEffect = PREAMP_DASH_EFFECT,
                        )
                    }

                    val zeroY = dbToY(0f)
                    val activeAlpha = if (latestPeqEnabled) 1f else 0.42f

                    if (selectedBandSamples != null) {
                        buildResponsePaths(
                            samples = selectedBandSamples,
                            startX = padLeftPx,
                            width = plotW,
                            zeroY = zeroY,
                            dbToY = ::dbToY,
                            curvePath = null,
                            fillPath = bandFillPath,
                        )
                        drawPath(
                            path = bandFillPath,
                            color = tertiaryColor.copy(alpha = 0.16f * activeAlpha),
                        )
                    }

                    val maxCombinedDb = buildResponsePaths(
                        samples = curveSamples,
                        startX = padLeftPx,
                        width = plotW,
                        zeroY = zeroY,
                        dbToY = ::dbToY,
                        curvePath = curvePath,
                        fillPath = fillPath,
                    )

                    val isClipping = latestPeqEnabled && (maxCombinedDb > 0.25f)
                    val curveColor = if (isClipping) {
                        errorColor.copy(alpha = 0.92f)
                    } else {
                        primaryColor.copy(alpha = activeAlpha)
                    }
                    drawPath(
                        path = fillPath,
                        brush = if (isClipping) clipFillBrush else activeFillBrush,
                    )
                    drawPath(
                        path = curvePath,
                        color = curveColor,
                        style = curveStroke,
                    )

                    if (!showControlNodes) return@onDrawBehind
                    val currentBands = latestBands
                    for (idx in currentBands.indices) {
                        val band = currentBands[idx]
                        val isSelected = idx == latestSelectedIdx
                        val cx = freqToX(band.freqHz)
                        val cy = dbToY(if (band.type.supportsGain()) band.gainDb else 0f)
                        val enabledBand = band.enabled && (band.type != PeqFilterType.BYPASS) && latestPeqEnabled
                        val nodeRadius = if (isSelected) selectedRadius else normalRadius

                        if (isSelected) {
                            drawCircle(
                                color = primaryColor.copy(alpha = 0.24f),
                                radius = haloRadius,
                                center = Offset(cx, cy),
                            )
                        }
                        val fill = when {
                            isSelected -> primaryColor
                            enabledBand -> primaryColor.copy(alpha = 0.80f)
                            else -> Color.Transparent
                        }
                        if (fill != Color.Transparent) {
                            drawCircle(
                                color = fill,
                                radius = nodeRadius,
                                center = Offset(cx, cy),
                            )
                        }
                        drawCircle(
                            color = if (isSelected) colorScheme.onPrimary else primaryColor.copy(alpha = 0.88f),
                            radius = nodeRadius,
                            center = Offset(cx, cy),
                            style = if (isSelected) selectedNodeStroke else normalNodeStroke,
                        )

                        val layoutPair = bandNumberLayouts.getOrNull(idx) ?: continue
                        val numLayout = if (fill != Color.Transparent) layoutPair.first else layoutPair.second
                        drawText(
                            textLayoutResult = numLayout,
                            topLeft = Offset(
                                cx - (numLayout.size.width * 0.5f),
                                cy - (numLayout.size.height * 0.5f),
                            ),
                        )
                    }
                }
            },
        )
    }
}

// ═══ Minimal Graphic EQ Preview Strip ═══
@Composable
fun GraphicEqResponsePreview(
    bands: List<PeqBand>,
    preampDb: Float,
    isEnabled: Boolean,
    modifier: Modifier = Modifier,
    sampleRateHz: Double = RESPONSE_REF_SAMPLE_RATE,
    graphHeight: Dp = 84.dp,
) {
    val colorScheme = MaterialTheme.colorScheme
    val effectiveEq = remember(bands, preampDb, sampleRateHz) {
        resolveEffectiveGraphicEq(
            graphicPreampDb = preampDb,
            graphicBands = bands,
            sampleRateHz = sampleRateHz,
        )
    }
    val curveSamples = remember(effectiveEq, isEnabled, sampleRateHz) {
        sampleCombinedCurve(
            bands = effectiveEq.bands,
            preampDb = effectiveEq.preampDb,
            peqEnabled = isEnabled,
            sampleRateHz = sampleRateHz,
        )
    }
    val curvePath = remember { Path() }
    val fillPath = remember { Path() }
    val primaryColor = colorScheme.primary
    val errorColor = colorScheme.error
    val gridColor = colorScheme.outlineVariant.copy(alpha = 0.26f)
    val zeroColor = colorScheme.onSurfaceVariant.copy(alpha = 0.65f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(graphHeight)
            .clip(PREVIEW_GRAPH_SHAPE)
            .background(colorScheme.surfaceContainerLow.copy(alpha = 0.55f), PREVIEW_GRAPH_SHAPE)
            .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.25f), PREVIEW_GRAPH_SHAPE)
            .drawWithCache {
                val plotH = size.height.coerceAtLeast(1f)
                val gridStrokeW = 0.9.dp.toPx()
                val zeroStrokeW = 1.1.dp.toPx()
                val curveStroke = Stroke(width = 2.1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val gridXs = FloatArray(MAJOR_GRID_FREQS.size) { i ->
                    freqLogNorm(MAJOR_GRID_FREQS[i]) * size.width
                }
                val primaryFillBrush = Brush.verticalGradient(
                    colors = listOf(primaryColor.copy(alpha = 0.22f), primaryColor.copy(alpha = 0.03f)),
                    startY = 0f,
                    endY = plotH,
                )
                val errorFillBrush = Brush.verticalGradient(
                    colors = listOf(errorColor.copy(alpha = 0.198f), errorColor.copy(alpha = 0.027f)),
                    startY = 0f,
                    endY = plotH,
                )
                val disabledFillBrush = Brush.verticalGradient(
                    colors = listOf(primaryColor.copy(alpha = 0.09f), primaryColor.copy(alpha = 0.012f)),
                    startY = 0f,
                    endY = plotH,
                )

                onDrawBehind {
                    fun dbToY(db: Float): Float {
                        val clamped = db.coerceIn(-DEFAULT_GRAPH_MAX_DB, DEFAULT_GRAPH_MAX_DB)
                        return ((DEFAULT_GRAPH_MAX_DB - clamped) / (DEFAULT_GRAPH_MAX_DB * 2f)) * plotH
                    }

                    for (x in gridXs) {
                        drawLine(
                            color = gridColor,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = gridStrokeW,
                        )
                    }

                    val zeroY = dbToY(0f)
                    drawLine(
                        color = zeroColor,
                        start = Offset(0f, zeroY),
                        end = Offset(size.width, zeroY),
                        strokeWidth = zeroStrokeW,
                    )

                    val maxDb = buildResponsePaths(
                        samples = curveSamples,
                        startX = 0f,
                        width = size.width,
                        zeroY = zeroY,
                        dbToY = ::dbToY,
                        curvePath = curvePath,
                        fillPath = fillPath,
                    )

                    val isClipping = isEnabled && (maxDb > 0.25f)
                    val curveColor = when {
                        !isEnabled -> primaryColor.copy(alpha = 0.42f)
                        isClipping -> errorColor.copy(alpha = 0.90f)
                        else -> primaryColor
                    }
                    drawPath(
                        path = fillPath,
                        brush = when {
                            !isEnabled -> disabledFillBrush
                            isClipping -> errorFillBrush
                            else -> primaryFillBrush
                        },
                    )
                    drawPath(
                        path = curvePath,
                        color = curveColor,
                        style = curveStroke,
                    )
                }
            },
    )
}

// ═══ Private Helpers ═══
private fun freqLogNorm(freqHz: Float): Float {
    val clamped = freqHz.coerceIn(PEQ_MIN_FREQ_HZ, PEQ_MAX_FREQ_HZ).toDouble()
    return ((ln(clamped) - LOG_MIN_FREQ) / LOG_FREQ_RANGE).toFloat()
}

private inline fun buildResponsePaths(
    samples: FloatArray,
    startX: Float,
    width: Float,
    zeroY: Float,
    dbToY: (Float) -> Float,
    curvePath: Path?,
    fillPath: Path,
): Float {
    curvePath?.rewind()
    fillPath.rewind()
    var maxDb = Float.NEGATIVE_INFINITY
    val lastIdx = (samples.size - 1).coerceAtLeast(1).toFloat()
    for (i in samples.indices) {
        val db = samples[i]
        if (db > maxDb) maxDb = db
        val px = startX + ((i.toFloat() / lastIdx) * width)
        val py = dbToY(db)
        if (i == 0) {
            curvePath?.moveTo(px, py)
            fillPath.moveTo(px, zeroY)
            fillPath.lineTo(px, py)
        } else {
            curvePath?.lineTo(px, py)
            fillPath.lineTo(px, py)
        }
    }
    fillPath.lineTo(startX + width, zeroY)
    fillPath.close()
    return maxDb
}

internal fun sampleCombinedCurve(
    bands: List<PeqBand>,
    preampDb: Float,
    peqEnabled: Boolean,
    sampleRateHz: Double = RESPONSE_REF_SAMPLE_RATE,
): FloatArray {
    return FloatArray(CURVE_SAMPLES) { i ->
        if (!peqEnabled) {
            0f
        } else {
            val t = i.toDouble() / (CURVE_SAMPLES - 1).toDouble()
            val f = exp(LOG_MIN_FREQ + (t * LOG_FREQ_RANGE))
            BiquadFrequencyResponse.evaluateDb(
                bands = bands,
                freqHz = f,
                preampDb = preampDb.toDouble(),
                sampleRateHz = sampleRateHz,
            ).toFloat()
        }
    }
}
