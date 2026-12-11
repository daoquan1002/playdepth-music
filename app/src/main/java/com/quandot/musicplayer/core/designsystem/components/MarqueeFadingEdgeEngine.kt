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

// ═══ Edge Fade Factor Calculations ═══

/**
 * Computes normalized `(startFadeFactor, endFadeFactor)` in `0f..1f` packed as a [Long] for overflowing marquee text.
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
    val copy1UnderPx = if (scrollOffsetPx <= 0.5f) {
        0f
    } else {
        minOf(scrollOffsetPx, copy1End).coerceAtLeast(0f)
    }
    val copy2UnderPx = if (copy2Start < -0.5f) {
        minOf(-copy2Start, copy2Start + textWidthPx).coerceAtLeast(0f)
    } else {
        0f
    }
    val startFactor = (maxOf(copy1UnderPx, copy2UnderPx) / rampPx).coerceIn(0f, 1f)
    val copy1OverPx = (copy1End - containerWidthPx).coerceAtLeast(0f)
    val copy2OverPx = if (copy2Start < containerWidthPx) {
        ((copy2Start + textWidthPx) - containerWidthPx).coerceAtLeast(0f)
    } else {
        0f
    }
    val endOverPx = maxOf(copy1OverPx, copy2OverPx)
    val endFactor = (endOverPx / rampPx).coerceIn(0f, 1f)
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
    startEdgeWidth: Dp = 14.dp,
    endEdgeWidth: Dp = 16.dp,
    fadeOverlayColor: Color? = null,
    isFadeActiveProvider: (() -> Boolean)? = null,
    fadeFactorsProvider: () -> Pair<Float, Float> = { 1f to 1f },
    fadeFactorsPackedProvider: (() -> Long)? = null,
): Modifier {
    if (!enabled || ((startEdgeWidth <= 0.dp) && (endEdgeWidth <= 0.dp))) return this
    // Only allocate an Offscreen FBO layer when DstIn masking is active and at least one edge fades.
    val baseModifier = if (fadeOverlayColor != null) {
        this
    } else {
        this.graphicsLayer {
            val active = isFadeActiveProvider?.invoke() ?: true
            val needsOffscreen = active && if (fadeFactorsPackedProvider != null) {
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
        val maxHalf = size.width * 0.35f
        val startPx = minOf(startEdgeWidth.toPx(), maxHalf).coerceAtLeast(0f)
        val endPx = minOf(endEdgeWidth.toPx(), maxHalf).coerceAtLeast(0f)
        val startSolid = fadeOverlayColor ?: Color.Black
        val leftColors = if (fadeOverlayColor != null) {
            listOf(startSolid, Color.Transparent)
        } else {
            listOf(Color.Transparent, Color.Black)
        }
        val rightColors = if (fadeOverlayColor != null) {
            listOf(Color.Transparent, startSolid)
        } else {
            listOf(Color.Black, Color.Transparent)
        }
        val startLeftBrush = if (startPx > 0.5f) {
            Brush.horizontalGradient(
                colors = leftColors,
                startX = 0f,
                endX = startPx,
                tileMode = TileMode.Clamp,
            )
        } else {
            null
        }
        val endLeftBrush = when {
            kotlin.math.abs(endPx - startPx) <= 0.5f -> startLeftBrush
            endPx > 0.5f -> Brush.horizontalGradient(
                colors = leftColors,
                startX = 0f,
                endX = endPx,
                tileMode = TileMode.Clamp,
            )
            else -> null
        }
        val endRightBrush = if (endPx > 0.5f) {
            Brush.horizontalGradient(
                colors = rightColors,
                startX = size.width - endPx,
                endX = size.width,
                tileMode = TileMode.Clamp,
            )
        } else {
            null
        }
        val startRightBrush = when {
            kotlin.math.abs(startPx - endPx) <= 0.5f -> endRightBrush
            startPx > 0.5f -> Brush.horizontalGradient(
                colors = rightColors,
                startX = size.width - startPx,
                endX = size.width,
                tileMode = TileMode.Clamp,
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

            if ((leftPx > 0.5f) && (leftFactor > 0.001f) && (leftBrush != null)) {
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
            if ((rightPx > 0.5f) && (rightFactor > 0.001f) && (rightBrush != null)) {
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
