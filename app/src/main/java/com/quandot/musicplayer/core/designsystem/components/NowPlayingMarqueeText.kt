/**
 * NowPlayingMarqueeText — Horizontal edge-fading marquee text and fade math helpers.
 *
 * @remarks
 * Extracted from [NowPlayingSheet] while preserving `internal` visibility on
 * [computeMarqueeEdgeFadeFactors] for unit tests and draw-phase GPU optimization.
 */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

// Internal modules
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.components.computeMarqueeEdgeFadeFactors
import com.quandot.musicplayer.core.designsystem.components.computeMarqueeEdgeFadeFactorsPacked
import com.quandot.musicplayer.core.designsystem.components.horizontalFadingEdge
import com.quandot.musicplayer.core.designsystem.components.MARQUEE_GAP_DP
import com.quandot.musicplayer.core.designsystem.components.MARQUEE_VELOCITY_DP_PER_SEC


internal const val MARQUEE_REPEAT_DELAY_MS = 2000
internal const val MARQUEE_INITIAL_DELAY_MS = 1200

/**
 * Single-line marquee text constrained strictly within its frame bounds (`clipToBounds`),
 * remaining crisp at rest and fading the left edge only while actively scrolling.
 *
 * @remarks
 * Renders the wrapped marquee copy via a cached [rememberGraphicsLayer] recording in the Draw
 * phase rather than conditionally composing a second `Text`, eliminating frame-1 Layout ->
 * Composition backwards writes.
 */
@Composable
internal fun MarqueeFadingText(
    text: String,
    style: TextStyle,
    color: Color,
    marqueeIterations: Int,
    repeatDelayMillis: Int,
    initialDelayMillis: Int,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    centered: Boolean = false,
    edgeFadeWidth: Dp = 14.dp,
    fadeOverlayColor: Color? = null
) {
    val density = LocalDensity.current
    val gapPx = remember(density) { with(density) { MARQUEE_GAP_DP.dp.toPx() } }
    val velocityPxPerSec = remember(density) { with(density) { MARQUEE_VELOCITY_DP_PER_SEC.dp.toPx() } }
    val edgeFadePx = remember(density, edgeFadeWidth) { with(density) { edgeFadeWidth.toPx() } }

    // Written in Layout/onSizeChanged/onTextLayout and read strictly in LaunchedEffect & Draw phase
    val containerWidthPxState = remember { mutableIntStateOf(0) }
    val textWidthPxState = remember { mutableIntStateOf(0) }
    val placedYRef = remember { intArrayOf(0) }
    val copy2BaseXRef = remember { floatArrayOf(0f) }
    val scrollAnim = remember(text) { Animatable(0f) }
    val textLayer = rememberGraphicsLayer()

    val isUiForeground = LocalIsUiForeground.current.value
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    LaunchedEffect(
        text,
        marqueeIterations,
        repeatDelayMillis,
        initialDelayMillis,
        isUiForeground,
        animationsEnabled,
    ) {
        snapshotFlow {
            val containerW = containerWidthPxState.intValue
            val textW = textWidthPxState.intValue
            if (containerW > 0 && textW > containerW) textW else 0
        }
            .distinctUntilChanged()
            .collectLatest { overflowTextW ->
                if (overflowTextW <= 0 || marqueeIterations <= 0 || !isUiForeground || !animationsEnabled) {
                    if (scrollAnim.value != 0f) {
                        scrollAnim.snapTo(0f)
                    }
                    return@collectLatest
                }
                val cyclePx = overflowTextW.toFloat() + gapPx
                val totalDurationMs = ((cyclePx / velocityPxPerSec) * 1000f).roundToInt().coerceAtLeast(1000)
                var remaining = marqueeIterations
                if (scrollAnim.value <= 0.5f) {
                    scrollAnim.snapTo(0f)
                    delay(initialDelayMillis.toLong().coerceAtLeast(0L))
                }
                while (remaining > 0) {
                    val startVal = scrollAnim.value.coerceIn(0f, cyclePx)
                    val remainingPx = (cyclePx - startVal).coerceAtLeast(0f)
                    val remainingMs = ((remainingPx / cyclePx) * totalDurationMs).roundToInt().coerceAtLeast(1)
                    if (remainingPx > 0.5f) {
                        scrollAnim.animateTo(
                            targetValue = cyclePx,
                            animationSpec = tween(durationMillis = remainingMs, easing = LinearEasing)
                        )
                    }
                    scrollAnim.snapTo(0f)
                    if (remaining != Int.MAX_VALUE) remaining--
                    if (remaining > 0) {
                        delay(repeatDelayMillis.toLong().coerceAtLeast(0L))
                    }
                }
            }
    }

    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Layout(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged { containerWidthPxState.intValue = it.width }
            .horizontalFadingEdge(
                enabled = true,
                startEdgeWidth = edgeFadeWidth,
                endEdgeWidth = edgeFadeWidth,
                fadeOverlayColor = fadeOverlayColor,
                isFadeActiveProvider = {
                    val cw = containerWidthPxState.intValue
                    val tw = textWidthPxState.intValue
                    cw > 0 && tw > cw
                },
                fadeFactorsPackedProvider = {
                    val cw = containerWidthPxState.intValue
                    val tw = textWidthPxState.intValue
                    computeMarqueeEdgeFadeFactorsPacked(
                        isOverflowing = cw > 0 && tw > cw,
                        scrollOffsetPx = scrollAnim.value,
                        fadeWidthPx = edgeFadePx,
                        containerWidthPx = cw.toFloat(),
                        textWidthPx = tw.toFloat(),
                        gapPx = gapPx
                    )
                }
            )
            .drawWithContent {
                drawContent()
                val offset = scrollAnim.value
                val cw = containerWidthPxState.intValue
                val tw = textWidthPxState.intValue
                if (offset > 0.01f && cw > 0 && tw > cw) {
                    val tx = if (isRtl) offset else -offset
                    translate(
                        left = copy2BaseXRef[0] + tx,
                        top = placedYRef[0].toFloat()
                    ) {
                        drawLayer(textLayer)
                    }
                }
            },
        content = {
            Text(
                text = text,
                style = style,
                fontWeight = fontWeight,
                color = color,
                textAlign = TextAlign.Start,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                onTextLayout = { result ->
                    if (textWidthPxState.intValue != result.size.width) {
                        textWidthPxState.intValue = result.size.width
                    }
                },
                modifier = Modifier
                    .graphicsLayer {
                        val offset = scrollAnim.value
                        if (offset != 0f) {
                            translationX = if (isRtl) offset else -offset
                        }
                    }
                    .drawWithContent {
                        if (size.width >= 1f && size.height >= 1f) {
                            textLayer.record { this@drawWithContent.drawContent() }
                            drawLayer(textLayer)
                        } else {
                            drawContent()
                        }
                    }
            )
        }
    ) { measurables, constraints ->
        val unbounded = constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity)
        val primary = measurables[0].measure(unbounded)
        val layoutW = constraints.constrainWidth(primary.width)
        val layoutH = constraints.constrainHeight(primary.height)
        val overflows = layoutW > 0 && primary.width > layoutW
        val yPos = ((layoutH - primary.height) / 2).coerceAtLeast(0)
        placedYRef[0] = yPos
        copy2BaseXRef[0] = if (isRtl) {
            (layoutW - primary.width) - (primary.width + gapPx)
        } else {
            primary.width + gapPx
        }
        layout(layoutW, layoutH) {
            if (!overflows) {
                val xPos = if (centered) ((layoutW - primary.width) / 2).coerceAtLeast(0) else 0
                primary.placeRelative(xPos, yPos)
            } else {
                primary.placeRelative(0, yPos)
            }
        }
    }
}
