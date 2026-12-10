/**
 * MiniPlayer — Compact bottom playback bar docked above navigation chrome.
 *
 * @remarks
 * When `isActive` is false (covered by `NowPlayingSheet` or Settings), track/play state slots and
 * `progressFlow` collection freeze so background track switches never trigger offscreen
 * `AnimatedContent` transitions, bitmap decodes, or 60Hz progress recompositions.
 *
 * @see NowPlayingSheet
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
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
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.StateFlow

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.common.localizedArtistName

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Song



// ═══ Layout & Icon Constants ═══
private const val DISABLED_ICON_ALPHA = 0.4f
private const val PLACEHOLDER_ICON_ALPHA = 0.6f
private const val MINI_MARQUEE_REPEAT_DELAY_MS = 2000
private const val MINI_MARQUEE_INITIAL_DELAY_MS = 1200

private val MINI_PLAYER_CARD_SHAPE = RoundedCornerShape(18.dp)
private val MINI_PLAYER_ART_SHAPE = RoundedCornerShape(8.dp)

// ═══ Docked MiniPlayer Composable ═══

/**
 * Docked mini player card displaying track artwork, title, playhead progress, and skip controls.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MiniPlayer(
    song: Song?,
    isPlaying: Boolean,
    progressFlow: StateFlow<Float>,
    onTogglePlay: () -> Unit,
    onStopAndReset: () -> Unit = {},
    onPrevious: (() -> Unit)? = null,
    onNext: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
    showPreviousButton: Boolean = false,
    contentWindowInsets: WindowInsets = WindowInsets(0, 0, 0, 0),
) {
    // Freeze MiniPlayer track updates while fully covered so skipping tracks in NowPlaying
    // never triggers offscreen AnimatedContent or bitmap work here.
    val frozenSongRef = remember { arrayOfNulls<Song>(1) }
    val frozenPlayingRef = remember { booleanArrayOf(isPlaying) }
    val activeSongSlot = if (isActive) song else frozenSongRef[0]
    val activePlayingSlot = if (isActive) isPlaying else frozenPlayingRef[0]
    SideEffect {
        if (isActive) {
            frozenSongRef[0] = song
            frozenPlayingRef[0] = isPlaying
        }
    }

    Box(
        modifier = modifier.windowInsetsPadding(contentWindowInsets),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(isActive, onClick) {
                    if (!isActive) return@pointerInput
                    var opened = false
                    detectVerticalDragGestures(
                        onDragStart = { opened = false },
                        onVerticalDrag = { change, dragAmount ->
                            if (!opened && dragAmount < -6f) {
                                opened = true
                                change.consume()
                                onClick()
                            }
                        },
                    )
                },
            shape = MINI_PLAYER_CARD_SHAPE,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clickable(onClick = onClick),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = if (showPreviousButton) 20.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // Direct cover swap without transition animation avoids decode jitter on rapid skips
                    if (activeSongSlot != null) {
                        AlbumArtImage(
                            song = activeSongSlot,
                            icon = Icons.Default.MusicNote,
                            bucket = ArtResolutionBucket.THUMBNAIL,
                            shape = MINI_PLAYER_ART_SHAPE,
                            enableCrossfade = false,
                            isPriority = true,
                            modifier = Modifier.size(48.dp),
                        )
                    } else {
                        Surface(
                            modifier = Modifier.size(48.dp),
                            shape = MINI_PLAYER_ART_SHAPE,
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = PLACEHOLDER_ICON_ALPHA),
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                    }

                    // Direct metadata swap without crossfade prevents layout churn during rapid skips
                    if (activeSongSlot != null) {
                        val isUiForeground = LocalIsUiForeground.current.value
                        val marqueeIterations = if (isActive && isUiForeground && activePlayingSlot) Int.MAX_VALUE else 0
                        val cardBgColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        Column(modifier = Modifier.weight(1f)) {
                            MarqueeFadingText(
                                text = activeSongSlot.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                marqueeIterations = marqueeIterations,
                                repeatDelayMillis = MINI_MARQUEE_REPEAT_DELAY_MS,
                                initialDelayMillis = MINI_MARQUEE_INITIAL_DELAY_MS,
                                edgeFadeWidth = 10.dp,
                                fadeOverlayColor = cardBgColor,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            MarqueeFadingText(
                                text = localizedArtistName(activeSongSlot.artist),
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                marqueeIterations = marqueeIterations,
                                repeatDelayMillis = MINI_MARQUEE_REPEAT_DELAY_MS,
                                initialDelayMillis = MINI_MARQUEE_INITIAL_DELAY_MS,
                                edgeFadeWidth = 10.dp,
                                fadeOverlayColor = cardBgColor,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (showPreviousButton && onPrevious != null) {
                                IconButton(
                                    onClick = onPrevious,
                                    modifier = Modifier.size(44.dp),
                                    enabled = activeSongSlot != null,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.SkipPrevious,
                                        contentDescription = stringResource(R.string.cd_previous),
                                        tint = if (activeSongSlot != null) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ICON_ALPHA)
                                        },
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }

                            val toggleInteraction = remember { MutableInteractionSource() }
                            val haptic = LocalHapticFeedback.current
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .combinedClickable(
                                        enabled = activeSongSlot != null,
                                        interactionSource = toggleInteraction,
                                        indication = ripple(bounded = false, radius = 22.dp),
                                        onClick = onTogglePlay,
                                        onLongClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onStopAndReset()
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (activePlayingSlot) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = stringResource(if (activePlayingSlot) R.string.cd_pause else R.string.cd_play),
                                    tint = if (activeSongSlot != null) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ICON_ALPHA)
                                    },
                                    modifier = Modifier.size(26.dp),
                                )
                            }

                            IconButton(
                                onClick = onNext,
                                modifier = Modifier.size(44.dp),
                                enabled = activeSongSlot != null,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SkipNext,
                                    contentDescription = stringResource(R.string.cd_next),
                                    tint = if (activeSongSlot != null) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ICON_ALPHA)
                                    },
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                    }
                }

                // Isolated in a child composable so periodic progress emissions never recompose the row
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    MiniPlayerProgressIndicator(
                        progressFlow = progressFlow,
                        isActive = isActive && activeSongSlot != null,
                        hasActiveSong = activeSongSlot != null,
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

// ═══ Progress Indicator ═══

@Composable
private fun MiniPlayerProgressIndicator(
    progressFlow: StateFlow<Float>,
    isActive: Boolean,
    hasActiveSong: Boolean,
    modifier: Modifier = Modifier,
) {
    val progress by progressFlow.collectWhenActive(isActive)
    val safeProgress = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    LinearProgressIndicator(
        progress = { if (hasActiveSong) safeProgress else 0f },
        modifier = modifier,
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceVariant,
        drawStopIndicator = {},
    )
}
