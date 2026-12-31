/** NowPlayingBackdrop — Unified ambient gradient, baked portrait backdrop, and audio-reactive fluid canvas. */
package com.quandot.musicplayer.feature.nowplaying.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

import com.quandot.musicplayer.core.designsystem.color.ArtworkEdgePalette
import com.quandot.musicplayer.core.designsystem.color.FluidColorSet
import com.quandot.musicplayer.core.designsystem.components.LANDSCAPE_VERT_BOTTOM_STOP
import com.quandot.musicplayer.core.designsystem.components.LANDSCAPE_VERT_TOP_STOP
import com.quandot.musicplayer.core.designsystem.components.LANDSCAPE_VERT_WASH_ALPHA
import com.quandot.musicplayer.feature.nowplaying.ui.components.AudioFluidBackground

import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperBackdrop

// ═══ Constants ═══
private const val BLEND_OPAQUE_THRESHOLD = 0.999f
private const val BLEND_VISIBLE_THRESHOLD = 0.001f

private class HeldBackdropRef {
    var bitmap: ImageBitmap? = null
}

// ═══ Backdrop Container ═══

/**
 * Renders the active Now Playing background layer: Modern fluid canvas, Modern landscape gradient,
 * Modern portrait baked backdrop with draw-phase lyrics wash, or Classic wallpaper.
 */
@Composable
internal fun NowPlayingBackdrop(
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    isLandscape: Boolean,
    isSheetActive: Boolean,
    retainBackdrop: Boolean = isSheetActive,
    isSheetSettled: Boolean,
    isMotionTransitioning: Boolean,
    isPlaying: Boolean,
    animationsEnabled: Boolean,
    needsPortraitCoverMeasurement: Boolean,
    edgePalette: ArtworkEdgePalette?,
    extractedFluidPalette: FluidColorSet?,
    colorScheme: ColorScheme,
    coverBoundsTracker: CoverBoundsTracker,
    bakedPortraitBackdrop: ImageBitmap?,
    lyricsBackdropProgressState: State<Float>,
    fromEdgePalette: ArtworkEdgePalette? = null,
    fromBakedPortraitBackdrop: ImageBitmap? = null,
    transitionProgressState: State<Float>? = null,
    isCrossfading: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val heldBackdropRef = remember { HeldBackdropRef() }
    val latestBakedBackdrop by rememberUpdatedState(bakedPortraitBackdrop)
    val latestFromBakedBackdrop by rememberUpdatedState(fromBakedPortraitBackdrop)
    SideEffect {
        if (!retainBackdrop) {
            heldBackdropRef.bitmap = null
        } else if (bakedPortraitBackdrop != null) {
            heldBackdropRef.bitmap = bakedPortraitBackdrop
        }
    }

    val placementModifier = if (needsPortraitCoverMeasurement) {
        Modifier.onPlaced { coords -> coverBoundsTracker.onRootPlaced(coords) }
    } else {
        Modifier
    }

    val staticBackdropModifier = when {
        !isModernStyle || isAudioFluidActive -> Modifier
        edgePalette == null -> Modifier.background(
            Brush.verticalGradient(
                colors = listOf(colorScheme.surfaceContainerHigh, colorScheme.surface),
            ),
        )
        isLandscape -> Modifier.landscapeAmbientBackground(
            edgePalette = edgePalette,
            fromEdgePalette = fromEdgePalette,
            transitionProgressState = transitionProgressState,
            isCrossfading = isCrossfading,
        )
        else -> Modifier.portraitAmbientBackground(
            edgePalette = edgePalette,
            fromEdgePalette = fromEdgePalette,
            latestBackdropProvider = { latestBakedBackdrop },
            latestFromBackdropProvider = { latestFromBakedBackdrop },
            heldBackdropRef = heldBackdropRef,
            lyricsBackdropProgressState = lyricsBackdropProgressState,
            transitionProgressState = transitionProgressState,
            isCrossfading = isCrossfading,
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(placementModifier)
            .then(staticBackdropModifier),
    ) {
        if (isAudioFluidActive && (extractedFluidPalette != null)) {
            AudioFluidBackground(
                targetPalette = extractedFluidPalette,
                isActive = isSheetActive && isSheetSettled && !isMotionTransitioning,
                isPlaying = isPlaying,
                animationsEnabled = animationsEnabled,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (!isModernStyle) {
            AppWallpaperBackdrop(modifier = Modifier.fillMaxSize())
        }
        content()
    }
}

// ═══ Private Helpers ═══

private fun Modifier.landscapeAmbientBackground(
    edgePalette: ArtworkEdgePalette,
    fromEdgePalette: ArtworkEdgePalette?,
    transitionProgressState: State<Float>?,
    isCrossfading: Boolean,
): Modifier = this.drawWithCache {
    val (horizBrush, vertBrush) = buildLandscapeBrushes(edgePalette)
    val fromBrushes = if (isCrossfading && (fromEdgePalette != null) && (fromEdgePalette != edgePalette)) {
        buildLandscapeBrushes(fromEdgePalette)
    } else {
        null
    }
    onDrawBehind {
        val fadeProgress = if (isCrossfading) {
            (transitionProgressState?.value ?: 1f).coerceIn(0f, 1f)
        } else {
            1f
        }
        if ((fromBrushes != null) && (fadeProgress < BLEND_OPAQUE_THRESHOLD)) {
            drawRect(brush = fromBrushes.first)
            drawRect(brush = fromBrushes.second)
            if (fadeProgress > BLEND_VISIBLE_THRESHOLD) {
                drawRect(brush = horizBrush, alpha = fadeProgress)
                drawRect(brush = vertBrush, alpha = fadeProgress)
            }
        } else {
            drawRect(brush = horizBrush)
            drawRect(brush = vertBrush)
        }
    }
}

private fun buildLandscapeBrushes(edgePalette: ArtworkEdgePalette): Pair<Brush, Brush> {
    val topColor = Color(edgePalette.topArgb)
    val bottomColor = Color(edgePalette.bottomArgb)
    val leftColor = Color(edgePalette.leftArgb)
    val rightColor = Color(edgePalette.rightArgb)
    val unifiedColor = Color(edgePalette.unifiedArgb)
    val horizBrush = Brush.horizontalGradient(
        0.0f to leftColor,
        0.42f to unifiedColor,
        0.72f to rightColor,
        1.0f to rightColor,
    )
    val vertBrush = Brush.verticalGradient(
        0.0f to topColor.copy(alpha = LANDSCAPE_VERT_WASH_ALPHA),
        LANDSCAPE_VERT_TOP_STOP to Color.Transparent,
        LANDSCAPE_VERT_BOTTOM_STOP to Color.Transparent,
        1.0f to bottomColor.copy(alpha = LANDSCAPE_VERT_WASH_ALPHA),
    )
    return horizBrush to vertBrush
}

private fun Modifier.portraitAmbientBackground(
    edgePalette: ArtworkEdgePalette,
    fromEdgePalette: ArtworkEdgePalette?,
    latestBackdropProvider: () -> ImageBitmap?,
    latestFromBackdropProvider: () -> ImageBitmap?,
    heldBackdropRef: HeldBackdropRef,
    lyricsBackdropProgressState: State<Float>,
    transitionProgressState: State<Float>?,
    isCrossfading: Boolean,
): Modifier = this.drawWithCache {
    val topColor = Color(edgePalette.topArgb)
    val bottomColor = Color(edgePalette.bottomArgb)
    val midWashColor = Color(edgePalette.horizontalMidArgb)
    val lyricsBrush = buildLyricsGradientBrush(edgePalette)
    val fallbackBrush = buildFallbackPortraitBrush(topColor, midWashColor, bottomColor)
    val canCrossfadeEdges = isCrossfading && (fromEdgePalette != null) && (fromEdgePalette != edgePalette)
    val fromLyricsBrush = if (canCrossfadeEdges) buildLyricsGradientBrush(fromEdgePalette!!) else null
    val fromFallbackBrush = if (canCrossfadeEdges) {
        buildFallbackPortraitBrush(
            Color(fromEdgePalette!!.topArgb),
            Color(fromEdgePalette.horizontalMidArgb),
            Color(fromEdgePalette.bottomArgb),
        )
    } else {
        null
    }
    val dstSize = IntSize(
        width = size.width.roundToInt().coerceAtLeast(1),
        height = size.height.roundToInt().coerceAtLeast(1),
    )
    onDrawBehind {
        val lyricsBlend = lyricsBackdropProgressState.value.coerceIn(0f, 1f)
        val fadeProgress = if (isCrossfading) {
            (transitionProgressState?.value ?: 1f).coerceIn(0f, 1f)
        } else {
            1f
        }
        val showActiveFade = isCrossfading && (fadeProgress < BLEND_OPAQUE_THRESHOLD)
        if (lyricsBlend < BLEND_OPAQUE_THRESHOLD) {
            val activeImg = latestBackdropProvider()
            val fromImg = if (showActiveFade) latestFromBackdropProvider() else null
            if (showActiveFade && (fromImg != null) && (activeImg != null) && (fromImg !== activeImg)) {
                drawImage(image = fromImg, dstSize = dstSize, filterQuality = FilterQuality.Low)
                if (fadeProgress > BLEND_VISIBLE_THRESHOLD) {
                    drawImage(
                        image = activeImg,
                        dstSize = dstSize,
                        alpha = fadeProgress,
                        filterQuality = FilterQuality.Low,
                    )
                }
            } else if (showActiveFade && (fromFallbackBrush != null) && (activeImg == null)) {
                drawRect(brush = fromFallbackBrush)
                if (fadeProgress > BLEND_VISIBLE_THRESHOLD) {
                    drawRect(brush = fallbackBrush, alpha = fadeProgress)
                }
            } else if (activeImg != null) {
                heldBackdropRef.bitmap = activeImg
                drawImage(
                    image = activeImg,
                    dstSize = dstSize,
                    filterQuality = FilterQuality.Low,
                )
            } else {
                val held = heldBackdropRef.bitmap
                if (held != null) {
                    drawImage(image = held, dstSize = dstSize, filterQuality = FilterQuality.Low)
                } else {
                    drawRect(brush = fallbackBrush)
                }
            }
        }
        if (lyricsBlend > BLEND_VISIBLE_THRESHOLD) {
            if (showActiveFade && (fromLyricsBrush != null)) {
                drawRect(brush = fromLyricsBrush, alpha = lyricsBlend)
                if (fadeProgress > BLEND_VISIBLE_THRESHOLD) {
                    drawRect(brush = lyricsBrush, alpha = lyricsBlend * fadeProgress)
                }
            } else {
                drawRect(brush = lyricsBrush, alpha = lyricsBlend)
            }
        }
    }
}

private fun buildLyricsGradientBrush(edges: ArtworkEdgePalette): Brush {
    val topColor = Color(edges.topArgb)
    val unifiedColor = Color(edges.unifiedArgb)
    val bottomColor = Color(edges.bottomArgb)
    return Brush.verticalGradient(
        0.0f to topColor,
        0.18f to unifiedColor,
        0.62f to unifiedColor,
        0.78f to bottomColor,
        1.0f to bottomColor,
    )
}

private fun buildFallbackPortraitBrush(
    topColor: Color,
    midWashColor: Color,
    bottomColor: Color,
): Brush {
    val span = DEFAULT_COVER_BOTTOM_FRACTION - DEFAULT_COVER_TOP_FRACTION
    val topHoldStop = (DEFAULT_COVER_TOP_FRACTION + (span * 0.16f)).coerceIn(0.06f, 0.45f)
    val midStop = (DEFAULT_COVER_TOP_FRACTION + (span * 0.50f)).coerceIn(topHoldStop + 0.05f, 0.75f)
    val bottomHoldStop = (DEFAULT_COVER_BOTTOM_FRACTION - (span * 0.16f)).coerceIn(midStop + 0.05f, 0.92f)
    return Brush.verticalGradient(
        0.0f to topColor,
        topHoldStop to topColor,
        midStop to midWashColor,
        bottomHoldStop to bottomColor,
        1.0f to bottomColor,
    )
}
