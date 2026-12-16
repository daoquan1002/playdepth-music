/**
 * MiniPlayer — Compact bottom playback bar docked above navigation chrome.
 *
 * @remarks
 * When `isActive` is false (covered by `NowPlayingSheet` or Settings), track/play state slots and
 * `progressFlow` collection freeze so background track switches never trigger offscreen
 * `AnimatedContent` transitions, bitmap decodes, or 60Hz progress recompositions.
 *
 * @see com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSheet
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.StateFlow

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.common.localizedArtistName

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.model.Song

// ═══ Layout & Icon Constants ═══
private const val DISABLED_ICON_ALPHA = 0.4f
private const val PLACEHOLDER_ICON_ALPHA = 0.6f
private const val MINI_MARQUEE_REPEAT_DELAY_MS = 2000
private const val MINI_MARQUEE_INITIAL_DELAY_MS = 1200
private const val MINI_PLAYER_COLOR_TRANSITION_MS = 280

private val MINI_PLAYER_CARD_SHAPE = RoundedCornerShape(18.dp)
private val MINI_PLAYER_ART_SHAPE = RoundedCornerShape(8.dp)

// ═══ Docked MiniPlayer Composable ═══

/**
 * Docked mini player card displaying track artwork, title, playhead progress, and skip controls.
 */
@Composable
fun MiniPlayer(
    song: Song?,
    isPlaying: Boolean,
    progressFlow: StateFlow<Float>,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onStopAndReset: () -> Unit = {},
    onPrevious: (() -> Unit)? = null,
    isActive: Boolean = true,
    showPreviousButton: Boolean = false,
    contentWindowInsets: WindowInsets = WindowInsets(0, 0, 0, 0),
) {
    // Freeze MiniPlayer track updates while fully covered so skipping tracks in NowPlaying
    // never triggers offscreen AnimatedContent or bitmap work here.
    val frozenSongRef = remember { arrayOf(song) }
    val frozenPlayingRef = remember { booleanArrayOf(isPlaying) }
    val activeSongSlot = if (isActive) song else frozenSongRef[0]
    val activePlayingSlot = if (isActive) isPlaying else frozenPlayingRef[0]
    SideEffect {
        if (isActive) {
            frozenSongRef[0] = song
            frozenPlayingRef[0] = isPlaying
        }
    }

    val colorScheme = MaterialTheme.colorScheme
    val animateColors = isActive && LocalMotionConfig.current.value.animationsEnabled
    val cardBgColor = animateMiniPlayerColor(colorScheme.surfaceContainerHigh, animateColors, "MiniPlayerCardBg")
    val borderColor = animateMiniPlayerColor(colorScheme.outlineVariant.copy(alpha = 0.45f), animateColors, "MiniPlayerBorder")
    val primaryInkColor = animateMiniPlayerColor(colorScheme.onSurface, animateColors, "MiniPlayerPrimaryInk")
    val secondaryInkColor = animateMiniPlayerColor(colorScheme.onSurfaceVariant, animateColors, "MiniPlayerSecondaryInk")
    val hasSong = activeSongSlot != null

    Box(
        modifier = modifier.windowInsetsPadding(contentWindowInsets),
    ) {
        ProvideNoRipple {
            Surface(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(isActive, hasSong, onClick) {
                    if (!isActive || !hasSong) return@pointerInput
                    var opened = false
                    detectVerticalDragGestures(
                        onDragStart = { opened = false },
                    ) { change, dragAmount ->
                        if (!opened && (dragAmount < -6f)) {
                            opened = true
                            change.consume()
                            onClick()
                        }
                    }
                },
            shape = MINI_PLAYER_CARD_SHAPE,
            color = cardBgColor,
            tonalElevation = 0.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, borderColor),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clickable(enabled = hasSong, onClick = onClick),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = if (showPreviousButton) 20.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    MiniPlayerArtwork(song = activeSongSlot)

                    // Direct metadata swap without crossfade prevents layout churn during rapid skips
                    if (activeSongSlot != null) {
                        MiniPlayerMetadata(
                            song = activeSongSlot,
                            isMarqueeActive = isActive && LocalIsUiForeground.current.value,
                            primaryInkColor = primaryInkColor,
                            secondaryInkColor = secondaryInkColor,
                            cardBgColor = cardBgColor,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        MiniPlayerTransportControls(
                            hasSong = hasSong,
                            isPlaying = activePlayingSlot,
                            showPreviousButton = showPreviousButton,
                            primaryInkColor = primaryInkColor,
                            secondaryInkColor = secondaryInkColor,
                            onPrevious = onPrevious,
                            onTogglePlay = onTogglePlay,
                            onStopAndReset = onStopAndReset,
                            onNext = onNext,
                        )
                    }
                }

                // Isolated in a child composable so periodic progress emissions never recompose the row
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    MiniPlayerProgressIndicator(
                        progressFlow = progressFlow,
                        isActive = isActive && hasSong,
                        hasActiveSong = hasSong,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                            .height(2.dp)
                            .align(Alignment.BottomCenter),
                    )
                }
            }
        }
        }
    }
}

// ═══ Private Sub-Components ═══

@Composable
private fun MiniPlayerArtwork(song: Song?) {
    // Direct cover swap without transition animation avoids decode jitter on rapid skips
    if (song != null) {
        AlbumArtImage(
            song = song,
            icon = Icons.Default.MusicNote,
            bucket = ArtResolutionBucket.THUMBNAIL,
            shape = MINI_PLAYER_ART_SHAPE,
            enableCrossfade = false,
            isPriority = true,
            modifier = Modifier.size(48.dp),
        )
        return
    }

    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.size(48.dp),
        shape = MINI_PLAYER_ART_SHAPE,
        color = colorScheme.surfaceContainerHighest,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant.copy(alpha = PLACEHOLDER_ICON_ALPHA),
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun animateMiniPlayerColor(
    targetValue: Color,
    animateColors: Boolean,
    label: String,
): Color = animateColorAsState(
    targetValue = targetValue,
    animationSpec = remember(animateColors) {
        if (animateColors) {
            tween(durationMillis = MINI_PLAYER_COLOR_TRANSITION_MS, easing = M3Motion.Standard)
        } else {
            snap()
        }
    },
    label = label,
).value

@Composable
private fun MiniPlayerMetadata(
    song: Song,
    isMarqueeActive: Boolean,
    primaryInkColor: Color,
    secondaryInkColor: Color,
    cardBgColor: Color,
    modifier: Modifier = Modifier,
) {
    val typography = MaterialTheme.typography
    val marqueeIterations = if (isMarqueeActive) Int.MAX_VALUE else 0
    Column(modifier = modifier) {
        MarqueeFadingText(
            text = song.title,
            style = typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = primaryInkColor,
            marqueeIterations = marqueeIterations,
            repeatDelayMillis = MINI_MARQUEE_REPEAT_DELAY_MS,
            initialDelayMillis = MINI_MARQUEE_INITIAL_DELAY_MS,
            edgeFadeWidth = 18.dp,
            fadeOverlayColor = cardBgColor,
            resetKey = song.instanceId,
            modifier = Modifier.fillMaxWidth(),
        )
        MarqueeFadingText(
            text = localizedArtistName(song.artist),
            style = typography.bodySmall.copy(fontSize = 12.sp),
            color = secondaryInkColor,
            marqueeIterations = marqueeIterations,
            repeatDelayMillis = MINI_MARQUEE_REPEAT_DELAY_MS,
            initialDelayMillis = MINI_MARQUEE_INITIAL_DELAY_MS,
            edgeFadeWidth = 18.dp,
            fadeOverlayColor = cardBgColor,
            resetKey = song.instanceId,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MiniPlayerTransportControls(
    hasSong: Boolean,
    isPlaying: Boolean,
    showPreviousButton: Boolean,
    primaryInkColor: Color,
    secondaryInkColor: Color,
    onPrevious: (() -> Unit)?,
    onTogglePlay: () -> Unit,
    onStopAndReset: () -> Unit,
    onNext: () -> Unit,
) {
    val disabledTint = secondaryInkColor.copy(alpha = DISABLED_ICON_ALPHA)
    val toggleInteraction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (showPreviousButton && (onPrevious != null)) {
            IconButton(
                onClick = onPrevious,
                modifier = Modifier.size(44.dp),
                enabled = hasSong,
            ) {
                Icon(
                    imageVector = Icons.Default.SkipPrevious,
                    contentDescription = stringResource(R.string.cd_previous),
                    tint = if (hasSong) secondaryInkColor else disabledTint,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .combinedClickable(
                    enabled = hasSong,
                    role = Role.Button,
                    interactionSource = toggleInteraction,
                    indication = null,
                    onClick = onTogglePlay,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onStopAndReset()
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = stringResource(if (isPlaying) R.string.cd_pause else R.string.cd_play),
                tint = if (hasSong) primaryInkColor else disabledTint,
                modifier = Modifier.size(26.dp),
            )
        }

        IconButton(
            onClick = onNext,
            modifier = Modifier.size(44.dp),
            enabled = hasSong,
        ) {
            Icon(
                imageVector = Icons.Default.SkipNext,
                contentDescription = stringResource(R.string.cd_next),
                tint = if (hasSong) primaryInkColor else disabledTint,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun MiniPlayerProgressIndicator(
    progressFlow: StateFlow<Float>,
    isActive: Boolean,
    hasActiveSong: Boolean,
    modifier: Modifier = Modifier,
) {
    val progressState = progressFlow.collectWhenActive(isActive)
    val colorScheme = MaterialTheme.colorScheme
    val animateColors = isActive && LocalMotionConfig.current.value.animationsEnabled
    val barColor = animateMiniPlayerColor(colorScheme.primary, animateColors, "MiniPlayerProgressBar")
    val trackColor = animateMiniPlayerColor(colorScheme.surfaceVariant, animateColors, "MiniPlayerProgressTrack")
    LinearProgressIndicator(
        progress = {
            if (!hasActiveSong) {
                0f
            } else {
                val raw = progressState.value
                if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
            }
        },
        modifier = modifier,
        color = barColor,
        trackColor = trackColor,
    ) { /* Suppress Material 3 stop-indicator dot on the compact bottom bar */ }
}
