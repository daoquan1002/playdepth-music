/**
 * MarqueeFadingEdgeEngine — Allocation-free marquee edge fade calculations and custom Canvas fade shader modifier.
 *
 * @remarks
 * Calculates bit-packed edge fade ramp factors ([computeMarqueeEdgeFadeFactorsPacked]) and applies horizontal
 * linear gradient fading edges ([horizontalFadingEdge]) on overflowing scrolling text without creating per-frame FBOs.
 *

 * @see MarqueeFadingText
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.packFloats
import androidx.compose.ui.util.unpackFloat1
import androidx.compose.ui.util.unpackFloat2


// ═══ Layout & Velocity Constants ═══
internal const val MARQUEE_GAP_DP: Float = 48f
internal const val MARQUEE_VELOCITY_DP_PER_SEC: Float = 30f

private const val MAX_EDGE_WIDTH_FRACTION = 0.22f
private const val FADE_STOP_EARLY = 0.28f
private const val FADE_STOP_MID = 0.65f
private const val FADE_ALPHA_EARLY = 0.22f
private const val FADE_ALPHA_MID = 0.72f
private const val STATIONARY_EPSILON_PX = 0.5f

// ═══ Edge Fade Factor Calculations ═══

/**
 * Computes normalized `(startFadeFactor, endFadeFactor)` in `0f..1f` packed as a [Long] for overflowing marquee text.
 *
 * @remarks
 * Keeps the end edge at full fade (`1f`) whenever any text extends past `containerWidthPx` so slight
 * overflows never hard-clip mid-glyph, and keeps the start edge at full fade (`1f`) while the exiting
 * tail crosses `0f` to avoid a bright opacity pop right before wrapping into the inter-copy gap.
 */
internal fun computeMarqueeEdgeFadeFactorsPacked(
    isOverflowing: Boolean,
    scrollOffsetPx: Float,
    fadeWidthPx: Float,
    containerWidthPx: Float,
    textWidthPx: Float,
    gapPx: Float,
): Long {
    if (!isOverflowing || (containerWidthPx <= 0f) || (textWidthPx <= containerWidthPx)) {
        return packFloats(0f, 0f)
    }
    val rampPx = fadeWidthPx.coerceAtLeast(1f)
    val copy1End = textWidthPx - scrollOffsetPx
    val copy2Start = (textWidthPx + gapPx) - scrollOffsetPx
    val copy2End = copy2Start + textWidthPx

    val startFactor = when {
        scrollOffsetPx <= STATIONARY_EPSILON_PX -> 0f
        copy1End > STATIONARY_EPSILON_PX -> (scrollOffsetPx / rampPx).coerceIn(0f, 1f)
        copy2Start < -STATIONARY_EPSILON_PX -> ((-copy2Start) / rampPx).coerceIn(0f, 1f)
        else -> 0f
    }

    val endFactor = when {
        (copy1End > containerWidthPx) || ((copy2Start < containerWidthPx) && (copy2End > containerWidthPx)) -> 1f
        copy1End > (containerWidthPx - rampPx) -> ((copy1End - (containerWidthPx - rampPx)) / rampPx).coerceIn(0f, 1f)
        else -> 0f
    }
    return packFloats(startFactor, endFactor)
}

/**
 * Computes unpacked `(startFadeFactor, endFadeFactor)` pair in `0f..1f` for overflowing marquee text.
 */
internal fun computeMarqueeEdgeFadeFactors(
    isOverflowing: Boolean,
    scrollOffsetPx: Float,
    fadeWidthPx: Float,
    containerWidthPx: Float,
    textWidthPx: Float,
    gapPx: Float,
): Pair<Float, Float> {
    val packed = computeMarqueeEdgeFadeFactorsPacked(
        isOverflowing = isOverflowing,
        scrollOffsetPx = scrollOffsetPx,
        fadeWidthPx = fadeWidthPx,
        containerWidthPx = containerWidthPx,
        textWidthPx = textWidthPx,
        gapPx = gapPx,
    )
    return unpackFloat1(packed) to unpackFloat2(packed)
}

// ═══ Fading Edge Modifier ═══

/**
 * Draws horizontal fading edges inside container bounds without per-frame shader allocations.
 */
internal fun Modifier.horizontalFadingEdge(
    enabled: Boolean = true,
    startEdgeWidth: Dp = 18.dp,
    endEdgeWidth: Dp = 20.dp,
    fadeOverlayColor: Color? = null,
    isFadeActiveProvider: (() -> Boolean)? = null,
    fadeFactorsProvider: () -> Pair<Float, Float> = { 1f to 1f },
    fadeFactorsPackedProvider: (() -> Long)? = null,
): Modifier {
    if (!enabled || ((startEdgeWidth <= 0.dp) && (endEdgeWidth <= 0.dp))) return this
    // Only allocate an Offscreen FBO layer when DstIn masking is active. When isFadeActiveProvider
    // is supplied (e.g. MarqueeFadingText), depend solely on overflow state so scroll offset ticks
    // never invalidate this graphicsLayer or thrash the offscreen FBO mid-scroll.
    val baseModifier = if (fadeOverlayColor != null) {
        this
    } else {
        this.graphicsLayer {
            val needsOffscreen = if (isFadeActiveProvider != null) {
                isFadeActiveProvider()
            } else if (fadeFactorsPackedProvider != null) {
                val packed = fadeFactorsPackedProvider()
                (unpackFloat1(packed) > 0.001f) || (unpackFloat2(packed) > 0.001f)
            } else {
                val (startFade, endFade) = fadeFactorsProvider()
                (startFade > 0.001f) || (endFade > 0.001f)
            }
            compositingStrategy = if (needsOffscreen) {
                CompositingStrategy.Offscreen
            } else {
                CompositingStrategy.Auto
            }
        }
    }
    val edgeBlendMode = if (fadeOverlayColor != null) BlendMode.SrcOver else BlendMode.DstIn
    return baseModifier.drawWithCache {
        val maxEdgePx = size.width * MAX_EDGE_WIDTH_FRACTION
        val startPx = minOf(startEdgeWidth.toPx(), maxEdgePx).coerceAtLeast(0f)
        val endPx = minOf(endEdgeWidth.toPx(), maxEdgePx).coerceAtLeast(0f)

        val startLeftBrush = if (startPx > STATIONARY_EPSILON_PX) {
            buildEdgeGradientBrush(
                fadeOverlayColor = fadeOverlayColor,
                startX = 0f,
                endX = startPx,
                isLeftEdge = true,
            )
        } else {
            null
        }
        val endLeftBrush = when {
            kotlin.math.abs(endPx - startPx) <= STATIONARY_EPSILON_PX -> startLeftBrush
            endPx > STATIONARY_EPSILON_PX -> buildEdgeGradientBrush(
                fadeOverlayColor = fadeOverlayColor,
                startX = 0f,
                endX = endPx,
                isLeftEdge = true,
            )
            else -> null
        }
        val endRightBrush = if (endPx > STATIONARY_EPSILON_PX) {
            buildEdgeGradientBrush(
                fadeOverlayColor = fadeOverlayColor,
                startX = size.width - endPx,
                endX = size.width,
                isLeftEdge = false,
            )
        } else {
            null
        }
        val startRightBrush = when {
            kotlin.math.abs(startPx - endPx) <= STATIONARY_EPSILON_PX -> endRightBrush
            startPx > STATIONARY_EPSILON_PX -> buildEdgeGradientBrush(
                fadeOverlayColor = fadeOverlayColor,
                startX = size.width - startPx,
                endX = size.width,
                isLeftEdge = false,
            )
            else -> null
        }
        onDrawWithContent {
            drawContent()
            if ((isFadeActiveProvider != null) && !isFadeActiveProvider()) {
                return@onDrawWithContent
            }
            val rawStartFactor: Float
            val rawEndFactor: Float
            if (fadeFactorsPackedProvider != null) {
                val packed = fadeFactorsPackedProvider()
                rawStartFactor = unpackFloat1(packed)
                rawEndFactor = unpackFloat2(packed)
            } else {
                val (startFactor, endFactor) = fadeFactorsProvider()
                rawStartFactor = startFactor
                rawEndFactor = endFactor
            }
            val isRtl = layoutDirection == LayoutDirection.Rtl
            val leftFactor = (if (isRtl) rawEndFactor else rawStartFactor).coerceIn(0f, 1f)
            val rightFactor = (if (isRtl) rawStartFactor else rawEndFactor).coerceIn(0f, 1f)
            val leftPx = if (isRtl) endPx else startPx
            val rightPx = if (isRtl) startPx else endPx
            val leftBrush = if (isRtl) endLeftBrush else startLeftBrush
            val rightBrush = if (isRtl) startRightBrush else endRightBrush

            if ((leftPx > STATIONARY_EPSILON_PX) && (leftFactor > 0.001f) && (leftBrush != null)) {
                if (leftFactor >= 0.999f) {
                    drawRect(
                        brush = leftBrush,
                        topLeft = Offset.Zero,
                        size = Size(leftPx, size.height),
                        blendMode = edgeBlendMode,
                    )
                } else {
                    clipRect(0f, 0f, leftPx, size.height) {
                        translate(left = -(1f - leftFactor) * leftPx) {
                            drawRect(
                                brush = leftBrush,
                                topLeft = Offset.Zero,
                                size = Size(leftPx * 2f, size.height),
                                blendMode = edgeBlendMode,
                            )
                        }
                    }
                }
            }
            if ((rightPx > STATIONARY_EPSILON_PX) && (rightFactor > 0.001f) && (rightBrush != null)) {
                if (rightFactor >= 0.999f) {
                    drawRect(
                        brush = rightBrush,
                        topLeft = Offset(size.width - rightPx, 0f),
                        size = Size(rightPx, size.height),
                        blendMode = edgeBlendMode,
                    )
                } else {
                    clipRect(size.width - rightPx, 0f, size.width, size.height) {
                        translate(left = (1f - rightFactor) * rightPx) {
                            drawRect(
                                brush = rightBrush,
                                topLeft = Offset(size.width - (rightPx * 2f), 0f),
                                size = Size(rightPx * 2f, size.height),
                                blendMode = edgeBlendMode,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ═══ Private Helpers ═══

private fun buildEdgeGradientBrush(
    fadeOverlayColor: Color?,
    startX: Float,
    endX: Float,
    isLeftEdge: Boolean,
): Brush {
    if (fadeOverlayColor != null) {
        val a = fadeOverlayColor.alpha
        return if (isLeftEdge) {
            Brush.horizontalGradient(
                0f to fadeOverlayColor,
                FADE_STOP_EARLY to fadeOverlayColor.copy(alpha = a * (1f - FADE_ALPHA_EARLY)),
                FADE_STOP_MID to fadeOverlayColor.copy(alpha = a * (1f - FADE_ALPHA_MID)),
                1f to Color.Transparent,
                startX = startX,
                endX = endX,
                tileMode = TileMode.Clamp,
            )
        } else {
            Brush.horizontalGradient(
                0f to Color.Transparent,
                (1f - FADE_STOP_MID) to fadeOverlayColor.copy(alpha = a * (1f - FADE_ALPHA_MID)),
                (1f - FADE_STOP_EARLY) to fadeOverlayColor.copy(alpha = a * (1f - FADE_ALPHA_EARLY)),
                1f to fadeOverlayColor,
                startX = startX,
                endX = endX,
                tileMode = TileMode.Clamp,
            )
        }
    }
    return if (isLeftEdge) {
        Brush.horizontalGradient(
            0f to Color.Transparent,
            FADE_STOP_EARLY to Color.Black.copy(alpha = FADE_ALPHA_EARLY),
            FADE_STOP_MID to Color.Black.copy(alpha = FADE_ALPHA_MID),
            1f to Color.Black,
            startX = startX,
            endX = endX,
            tileMode = TileMode.Clamp,
        )
    } else {
        Brush.horizontalGradient(
            0f to Color.Black,
            (1f - FADE_STOP_MID) to Color.Black.copy(alpha = FADE_ALPHA_MID),
            (1f - FADE_STOP_EARLY) to Color.Black.copy(alpha = FADE_ALPHA_EARLY),
            1f to Color.Transparent,
            startX = startX,
            endX = endX,
            tileMode = TileMode.Clamp,
        )
    }
}
