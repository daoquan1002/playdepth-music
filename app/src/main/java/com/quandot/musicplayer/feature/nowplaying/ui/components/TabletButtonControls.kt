/**
 * TabletButtonControls — Morphing play/pause buttons and pill toggle buttons for tablet landscape layouts.
 *
 * @remarks
 * Renders smooth corner-morphing Play/Pause button shapes ([TabletPlayMorphButton]) and mode pill buttons ([TabletModePillButton])
 * tailored for tablet landscape player control bars.
 *
 * @see TabletFloatingControlsRow
 * @see com.quandot.musicplayer.feature.nowplaying.ui.TabletLandscapeNowPlaying
 */
package com.quandot.musicplayer.feature.nowplaying.ui.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.quandot.musicplayer.R

// Internal modules
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette

// ═══ Shape Constants ═══
internal val TABLET_PILL_SHAPE: RoundedCornerShape = RoundedCornerShape(50)

// ═══ Morph Play Button ═══

/**
 * Morphing Play/Pause button with dynamic corner radius smoothing.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TabletPlayMorphButton(
    isPlaying: Boolean,
    isCompact: Boolean,
    width: Dp,
    height: Dp,
    palette: NowPlayingPalette,
    onTogglePlay: () -> Unit,
    onStopAndReset: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val playInteraction = remember { MutableInteractionSource() }
    val density = LocalDensity.current
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val targetRadiusDp = if (isPlaying) 18.dp else 28.dp
    val playRadiusPxState = animateFloatAsState(
        targetValue = with(density) { targetRadiusDp.toPx() },
        animationSpec = M3Motion.snappySpring(
            visibilityThreshold = 0.5f,
            enabled = animationsEnabled,
        ),
        label = "TabletPlayMorphRadius",
    )
    val morphShape = remember(playRadiusPxState) {
        object : Shape {
            override fun createOutline(
                size: Size,
                layoutDirection: LayoutDirection,
                density: Density,
            ): Outline {
                val maxRadius = minOf(size.width, size.height) * 0.5f
                val r = playRadiusPxState.value.coerceIn(0f, maxRadius)
                return Outline.Rounded(RoundRect(size.toRect(), CornerRadius(r, r)))
            }
        }
    }
    Surface(
        shape = morphShape,
        color = palette.accentColor,
        contentColor = palette.onAccentColor,
        modifier = Modifier
            .width(width)
            .height(height),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .combinedClickable(
                    interactionSource = playInteraction,
                    indication = ripple(),
                    onClick = onTogglePlay,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onStopAndReset()
                    },
                ),
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = stringResource(if (isPlaying) R.string.cd_pause else R.string.cd_play),
                modifier = Modifier.size(if (isCompact) 28.dp else 32.dp),
            )
        }
    }
}

// ═══ Mode Pill Button ═══

/**
 * Mode toggle pill button displaying an optional label text.
 */
@Composable
internal fun TabletModePillButton(
    icon: ImageVector,
    label: String?,
    contentDescription: String,
    selected: Boolean,
    palette: NowPlayingPalette,
    height: Dp,
    onClick: () -> Unit,
) {
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val activeFractionState = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = M3Motion.effectTween(
            durationMillis = 200,
            easing = M3Motion.Standard,
            enabled = animationsEnabled,
        ),
        label = "TabletPillActive",
    )
    val contentColor = if (selected) palette.accentColor else palette.secondaryContentColor

    Box(
        modifier = Modifier
            .height(height)
            .clip(TABLET_PILL_SHAPE)
            .drawBehind {
                val frac = activeFractionState.value
                if (frac > 0.001f) {
                    drawRect(color = lerp(Color.Transparent, palette.activePillContainerColor, frac))
                }
            }
            .clickable(onClick = onClick)
            .padding(horizontal = if (label != null) 12.dp else 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = contentColor,
                modifier = Modifier.size(21.dp),
            )
            label?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = contentColor,
                    maxLines = 1,
                )
            }
        }
    }
}
