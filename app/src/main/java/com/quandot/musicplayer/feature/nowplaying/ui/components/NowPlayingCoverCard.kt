/**
 * NowPlayingCoverCard — Album artwork hero cards, modern blend styles, and vertical feather masks.
 *
 * @remarks
 * Renders modern artwork covers with clean `Offscreen` + `BlendMode.DstIn` vertical alpha feathering
 * ([NowPlayingModernCover]) so edges melt seamlessly into any animated backdrop without seam lines
 * or color mismatches, and standard rounded clipped artwork cards ([NowPlayingCoverCard]) optimized
 * for low-RAM devices.
 *
 * @see NowPlayingTopBar
 * @see NowPlayingPalette
 * @see AlbumArtImage
 */
package com.quandot.musicplayer.feature.nowplaying.ui.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// Internal modules
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalUiRenderCapabilities
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette

// ═══ Constants ═══
private const val LINEAR_FEATHER_END_FRAC = 0.14f
private const val QUINTIC_FEATHER_END_FRAC = 0.26f
private const val LINEAR_FEATHER_STEPS = 6
private const val QUINTIC_FEATHER_STEPS = 12
private const val COVER_PLAYING_SCALE = 1f
private const val COVER_PAUSED_SCALE = 0.94f

// ═══ Layout Helpers ═══

/**
 * Constrains content to a 1:1 square that fits cleanly inside bounded width/height without
 * stretching or overflowing on compact or split-screen aspect ratios.
 */
internal fun Modifier.fitSquare(
    widthFraction: Float = 1f,
    heightFraction: Float = 1f,
    maxSide: Dp = Dp.Unspecified,
): Modifier = layout { measurable, constraints ->
    val maxW = if (constraints.hasBoundedWidth) (constraints.maxWidth * widthFraction).roundToInt() else Int.MAX_VALUE
    val maxH = if (constraints.hasBoundedHeight) (constraints.maxHeight * heightFraction).roundToInt() else Int.MAX_VALUE
    val capPx = if (maxSide != Dp.Unspecified) maxSide.roundToPx() else Int.MAX_VALUE
    val side = minOf(maxW, maxH, capPx).coerceAtLeast(0)
    val placeable = measurable.measure(Constraints.fixed(side, side))
    layout(side, side) { placeable.placeRelative(0, 0) }
}

/**
 * Fills the full available width (up to 1:1 square height) so edge-to-edge Modern artwork stays
 * flush against left/right screen edges on shorter 9:16 portrait viewports instead of shrinking
 * inward with side gaps.
 */
internal fun Modifier.fitFullBleedPortraitCover(): Modifier = layout { measurable, constraints ->
    val width = if (constraints.hasBoundedWidth) constraints.maxWidth.coerceAtLeast(0) else 0
    val height = if (constraints.hasBoundedHeight) minOf(width, constraints.maxHeight.coerceAtLeast(0)) else width
    val placeable = measurable.measure(Constraints.fixed(width, height))
    layout(width, height) { placeable.placeRelative(0, 0) }
}

// ═══ Modern Artwork Cover ═══

/**
 * Modern artwork cover container blending top and bottom edges cleanly via `DstIn` alpha
 * feathering so edges melt smoothly into any animated backdrop without seam bands.
 */
@Composable
internal fun NowPlayingModernCover(
    song: Song,
    blendStyle: NowPlayingBlendStyle,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithCache {
                val isLinear = blendStyle == NowPlayingBlendStyle.LINEAR
                val fadeEndFrac = if (isLinear) LINEAR_FEATHER_END_FRAC else QUINTIC_FEATHER_END_FRAC
                val steps = if (isLinear) LINEAR_FEATHER_STEPS else QUINTIC_FEATHER_STEPS
                val useQuintic = !isLinear
                val stripH = (size.height * fadeEndFrac)
                    .coerceAtMost(size.height * 0.5f)
                    .coerceAtLeast(1f)
                val clearStop = (3.dp.toPx() / stripH).coerceIn(0.02f, 0.25f)
                val span = (1f - clearStop).coerceAtLeast(0.01f)

                val topStops = buildList(steps + 2) {
                    add(0f to Color.Transparent)
                    add(clearStop to Color.Transparent)
                    for (i in 1 until steps) {
                        val t = i.toFloat() / steps
                        add((clearStop + (span * t)) to Color.Black.copy(alpha = evalFeatherCurve(t, useQuintic)))
                    }
                    add(1f to Color.Black)
                }.toTypedArray()

                val bottomStops = buildList(steps + 2) {
                    add(0f to Color.Black)
                    for (i in 1 until steps) {
                        val t = i.toFloat() / steps
                        add((span * t) to Color.Black.copy(alpha = evalFeatherCurve(1f - t, useQuintic)))
                    }
                    add(span to Color.Transparent)
                    add(1f to Color.Transparent)
                }.toTypedArray()

                val topMaskBrush = Brush.verticalGradient(
                    colorStops = topStops,
                    startY = 0f,
                    endY = stripH,
                )
                val bottomTopY = (size.height - stripH).coerceAtLeast(0f)
                val bottomMaskBrush = Brush.verticalGradient(
                    colorStops = bottomStops,
                    startY = bottomTopY,
                    endY = size.height,
                )
                val stripSize = Size(size.width, stripH)
                val bottomTopLeft = Offset(0f, bottomTopY)

                onDrawWithContent {
                    drawContent()
                    drawRect(
                        brush = topMaskBrush,
                        topLeft = Offset.Zero,
                        size = stripSize,
                        blendMode = BlendMode.DstIn,
                    )
                    drawRect(
                        brush = bottomMaskBrush,
                        topLeft = bottomTopLeft,
                        size = stripSize,
                        blendMode = BlendMode.DstIn,
                    )
                }
            },
    ) {
        AlbumArtImage(
            song = song,
            icon = Icons.Default.Album,
            bucket = ArtResolutionBucket.ULTRA_RES,
            shape = RectangleShape,
            enableCrossfade = true,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private fun evalFeatherCurve(t: Float, useQuintic: Boolean): Float = if (useQuintic) {
    (t * t * t) * ((t * ((t * 6f) - 15f)) + 10f)
} else {
    (t * t) * (3f - (2f * t))
}

// ═══ Shared Cover Animation ═══

/**
 * Shared GPU play/pause scale spring used across mobile Classic and tablet artwork cards so
 * playback state transitions feel identical on every form factor without triggering relayout.
 */
@Composable
internal fun rememberCoverPlayScale(isPlaying: Boolean): State<Float> = animateFloatAsState(
    targetValue = if (isPlaying) COVER_PLAYING_SCALE else COVER_PAUSED_SCALE,
    animationSpec = M3Motion.spatialSpring(
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = 0.001f,
        enabled = LocalMotionConfig.current.value.animationsEnabled,
    ),
    label = "CoverPlayScale",
)

// ═══ Standard Cover Card ═══

/**
 * Clipped artwork card with GPU play/pause scale animation and shadow elevation optimized for low-RAM devices.
 */
@Composable
internal fun NowPlayingCoverCard(
    song: Song,
    isPlaying: Boolean,
    isCompact: Boolean,
    isLandscape: Boolean,
    modifier: Modifier = Modifier,
) {
    val coverShape = remember { RoundedCornerShape(16.dp) }
    val coverScaleState = rememberCoverPlayScale(isPlaying)

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        val sizeMod = if (isLandscape) {
            Modifier.fitSquare(
                heightFraction = if (isCompact) 0.94f else 0.86f,
                maxSide = 420.dp,
            )
        } else {
            Modifier.fitSquare(
                widthFraction = if (isCompact) 0.76f else 0.82f,
            )
        }

        val isLowRamDevice = LocalUiRenderCapabilities.current.isLowRamDevice
        Surface(
            modifier = sizeMod.graphicsLayer {
                val s = coverScaleState.value
                scaleX = s
                scaleY = s
            },
            shape = coverShape,
            shadowElevation = if (isLowRamDevice) 0.dp else 4.dp,
            border = if (isLowRamDevice) {
                BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            } else {
                null
            },
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            AlbumArtImage(
                song = song,
                icon = Icons.Default.Album,
                bucket = ArtResolutionBucket.HIGH_RES,
                shape = RectangleShape,
                enableCrossfade = true,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
