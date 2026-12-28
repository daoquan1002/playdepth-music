/** NowPlayingCoverCard — Album artwork hero cards, modern blend styles, and vertical feather masks. */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.CrossfadeFeatheredSlot
import com.quandot.musicplayer.core.designsystem.components.EmptyCoverFallback
import com.quandot.musicplayer.core.designsystem.components.VerticalFeatherSpec

import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.designsystem.theme.LocalIsMotionTransitioning
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.LocalUiRenderCapabilities
import com.quandot.musicplayer.core.designsystem.theme.M3Motion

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
    val side = minOf(maxW, maxH, capPx)
        .let { if (it == Int.MAX_VALUE) 0 else it }
        .coerceAtLeast(0)
    val placeable = measurable.measure(Constraints.fixed(side, side))
    val layoutW = constraints.constrainWidth(side)
    val layoutH = constraints.constrainHeight(side)
    layout(layoutW, layoutH) {
        placeable.placeRelative((layoutW - side) / 2, (layoutH - side) / 2)
    }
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
    fromArtBitmap: ImageBitmap? = null,
    toArtBitmap: ImageBitmap? = null,
    artFadeProgressState: State<Float>? = null,
    isCrossfading: Boolean = false,
    useSynchronizedArt: Boolean = false,
) {
    val featherSpec = remember(blendStyle) {
        val isLinear = blendStyle == NowPlayingBlendStyle.LINEAR
        VerticalFeatherSpec(
            fadeEndFrac = if (isLinear) LINEAR_FEATHER_END_FRAC else QUINTIC_FEATHER_END_FRAC,
            steps = if (isLinear) LINEAR_FEATHER_STEPS else QUINTIC_FEATHER_STEPS,
            useQuintic = !isLinear,
            clearMarginDp = 3.dp,
        )
    }
    if (useSynchronizedArt) {
        CrossfadeFeatheredSlot(
            fromBitmap = fromArtBitmap,
            toBitmap = toArtBitmap,
            spec = featherSpec,
            progressProvider = { artFadeProgressState?.value ?: 1f },
            isTransitioning = isCrossfading,
            modifier = modifier,
        )
        return
    }
    val isScreenVisible = LocalScreenVisible.current
    val isMotionTransitioning = LocalIsMotionTransitioning.current.value
    Box(modifier = modifier) {
        AlbumArtImage(
            song = song,
            verticalFeather = featherSpec,
            bucket = ArtResolutionBucket.ULTRA_RES,
            shape = RectangleShape,
            enableCrossfade = isScreenVisible && !isMotionTransitioning,
            holdPreviousWhileLoading = isScreenVisible,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * Shared synchronized framed artwork renderer for Classic and Tablet cover cards, using GPU-layer
 * crossfading when [isCrossfading] is active and falling back cleanly on un-synchronized paths.
 */
@Composable
internal fun SynchronizedCoverArtwork(
    song: Song,
    fromArtBitmap: ImageBitmap?,
    toArtBitmap: ImageBitmap?,
    artFadeProgressState: State<Float>?,
    isCrossfading: Boolean,
    useSynchronizedArt: Boolean,
    isScreenVisible: Boolean,
    isMotionTransitioning: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!useSynchronizedArt) {
        AlbumArtImage(
            song = song,
            bucket = ArtResolutionBucket.ULTRA_RES,
            shape = RectangleShape,
            enableCrossfade = isScreenVisible && !isMotionTransitioning,
            holdPreviousWhileLoading = isScreenVisible,
            modifier = modifier,
        )
        return
    }
    val activeCrossfade = isCrossfading &&
        (fromArtBitmap != null) &&
        (toArtBitmap != null) &&
        (fromArtBitmap !== toArtBitmap)
    if (activeCrossfade) {
        Box(modifier = modifier) {
            Image(
                bitmap = fromArtBitmap!!,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Image(
                bitmap = toArtBitmap!!,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        alpha = (artFadeProgressState?.value ?: 1f).coerceIn(0f, 1f)
                    },
            )
        }
    } else if (toArtBitmap != null) {
        Image(
            bitmap = toArtBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Box(modifier = modifier) {
            EmptyCoverFallback()
        }
    }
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
    fromArtBitmap: ImageBitmap? = null,
    toArtBitmap: ImageBitmap? = null,
    artFadeProgressState: State<Float>? = null,
    isCrossfading: Boolean = false,
    useSynchronizedArt: Boolean = false,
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
            Modifier.fitSquare(widthFraction = 1f)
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
            val isScreenVisible = LocalScreenVisible.current
            val isMotionTransitioning = LocalIsMotionTransitioning.current.value
            SynchronizedCoverArtwork(
                song = song,
                fromArtBitmap = fromArtBitmap,
                toArtBitmap = toArtBitmap,
                artFadeProgressState = artFadeProgressState,
                isCrossfading = isCrossfading,
                useSynchronizedArt = useSynchronizedArt,
                isScreenVisible = isScreenVisible,
                isMotionTransitioning = isMotionTransitioning,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
