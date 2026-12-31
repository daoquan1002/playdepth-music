/** MiniPlayer — Compact docked playback bar with 50% tinted background progress fill and spring rewind. */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.common.localizedArtistName

import com.quandot.musicplayer.core.designsystem.theme.LocalIsDarkTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
private const val DISABLED_ICON_ALPHA = 0.4f
private const val PLACEHOLDER_ICON_ALPHA = 0.6f
private const val MINI_MARQUEE_REPEAT_DELAY_MS = 2000
private const val MINI_MARQUEE_INITIAL_DELAY_MS = 1200
private const val MINI_COLOR_TRANSITION_MS = 320
private const val MINI_PROGRESS_VISIBILITY_FADE_MS = 220
private const val MINI_PROGRESS_FILL_ALPHA = 0.50f
private const val MINI_PROGRESS_MIN_DRAW_FRAC = 0.0005f
private const val MINI_PROGRESS_MIN_DRAW_ALPHA = 0.002f
private const val MINI_PROGRESS_FULL_ALPHA = 0.998f
private const val MINI_REWIND_END_THRESHOLD_FRAC = 0.80f
private const val MINI_REWIND_TARGET_MAX_FRAC = 0.08f
private const val MINI_REWIND_INTERRUPT_MIN_FRAC = 0.12f
private const val MINI_VSYNC_EXTRAPOLATION_CAP_MS = 450f

private val MINI_CARD_CORNER_DP = 12.dp
private val MINI_CARD_SHAPE = RoundedCornerShape(MINI_CARD_CORNER_DP)
private val MINI_ART_SHAPE = RoundedCornerShape(8.dp)
private val MINI_CARD_SHADOW_DP = 6.dp
private val MINI_CARD_BORDER_DP = 1.dp
private val MINI_EXPAND_THRESHOLD_DP = 16.dp

// ═══ Progress & Freeze State Holders ═══

/** Resolves the MiniPlayer background seekbar visibility alpha (`1f` while playing or rewinding). */
internal fun resolveMiniPlayerProgressAlphaTarget(
    hasSong: Boolean,
    isPlaying: Boolean,
    isRewinding: Boolean = false,
): Float = if (hasSong && (isPlaying || isRewinding)) 1f else 0f

@Stable
private class MiniPlayerFrozenSlot(
    initialSong: Song?,
    initialPlaying: Boolean,
) {
    var song: Song? = initialSong
    var isPlaying: Boolean = initialPlaying
}

@Immutable
data class MiniPlayerColorPalette(
    val cardBgColor: Color,
    val borderColor: Color,
    val progressFillColor: Color,
    val primaryInkColor: Color,
    val secondaryInkColor: Color,
    val placeholderBgColor: Color,
    val placeholderInkColor: Color,
)

internal fun defaultMiniPlayerColorPalette(
    colorScheme: ColorScheme,
    isDarkTheme: Boolean,
): MiniPlayerColorPalette = MiniPlayerColorPalette(
    cardBgColor = colorScheme.surfaceContainerHigh,
    borderColor = colorScheme.outlineVariant.copy(alpha = 0.45f),
    progressFillColor = (if (isDarkTheme) colorScheme.primaryContainer else colorScheme.primaryFixedDim)
        .copy(alpha = MINI_PROGRESS_FILL_ALPHA),
    primaryInkColor = colorScheme.onSurface,
    secondaryInkColor = colorScheme.onSurfaceVariant,
    placeholderBgColor = colorScheme.surfaceContainerHighest,
    placeholderInkColor = colorScheme.onSurfaceVariant.copy(alpha = PLACEHOLDER_ICON_ALPHA),
)

// ═══ Docked MiniPlayer Composable ═══

/**
 * Docked mini player bar displaying album art, marquee metadata, transport controls,
 * swipe-up expansion, and draw-phase 50% tinted progress fill backed by [progressFlow].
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
    durationFlow: StateFlow<Long>? = null,
    onStopAndReset: () -> Unit = {},
    onPrevious: (() -> Unit)? = null,
    isActive: Boolean = true,
    showPreviousButton: Boolean = false,
    contentWindowInsets: WindowInsets = WindowInsets(0, 0, 0, 0),
    colorPalette: MiniPlayerColorPalette? = null,
) {
    val frozenSlot = remember { MiniPlayerFrozenSlot(song, isPlaying) }
    val activeSong = if (isActive) song else frozenSlot.song
    val activePlaying = if (isActive) isPlaying else frozenSlot.isPlaying
    val hasSong = activeSong != null

    val isUiForeground = LocalIsUiForeground.current.value
    val isScreenVisible = LocalScreenVisible.current
    val motionConfigState = LocalMotionConfig.current
    val animationsEnabled = motionConfigState.value.animationsEnabled
    val isProgressActive = isActive && isUiForeground && isScreenVisible && hasSong

    SideEffect {
        if (isActive) {
            frozenSlot.song = song
            frozenSlot.isPlaying = isPlaying
        }
    }

    val progressState = progressFlow.collectWhenActive(isProgressActive)
    val durationState = durationFlow?.collectWhenActive(isProgressActive)
    val resolvedDurationMs = activeSong?.duration?.takeIf { it > 0L } ?: (durationState?.value ?: 0L)
    val rewindAnim = remember { Animatable(0f) }
    val rewindScope = rememberCoroutineScope()
    var rewindJob by remember { mutableStateOf<Job?>(null) }
    val rewindTokenRef = remember { longArrayOf(0L) }
    val isRewindingState = remember { mutableStateOf(value = false) }
    val hasSnappedRewindState = remember { mutableStateOf(value = false) }
    val rewindAnchorProgressState = remember { mutableFloatStateOf(0f) }

    val trackKey = activeSong?.let { it.id to it.instanceId }
    LaunchedEffect(isProgressActive, trackKey) {
        if (!isProgressActive) {
            rewindTokenRef[0]++
            rewindJob?.cancel()
            rewindJob = null
            isRewindingState.value = false
            hasSnappedRewindState.value = false
            return@LaunchedEffect
        }
        var prev = progressState.value
        snapshotFlow { progressState.value }.collect { curr ->
            if (isRewindingState.value) {
                if (curr > MINI_REWIND_INTERRUPT_MIN_FRAC) {
                    rewindTokenRef[0]++
                    rewindJob?.cancel()
                    rewindJob = null
                    isRewindingState.value = false
                    hasSnappedRewindState.value = false
                }
            } else if (
                motionConfigState.value.animationsEnabled &&
                (prev >= MINI_REWIND_END_THRESHOLD_FRAC) &&
                (curr <= MINI_REWIND_TARGET_MAX_FRAC)
            ) {
                val startFrom = prev.coerceIn(0f, 1f)
                rewindJob?.cancel()
                val myToken = ++rewindTokenRef[0]
                rewindAnchorProgressState.floatValue = startFrom
                hasSnappedRewindState.value = false
                isRewindingState.value = true
                rewindJob = rewindScope.launch {
                    try {
                        rewindAnim.snapTo(startFrom)
                        hasSnappedRewindState.value = true
                        if (motionConfigState.value.animationsEnabled) {
                            rewindAnim.animateTo(
                                targetValue = 0f,
                                animationSpec = M3Motion.spatialSpring(
                                    stiffness = Spring.StiffnessMediumLow,
                                    visibilityThreshold = 0.001f,
                                ),
                            )
                        } else {
                            rewindAnim.snapTo(0f)
                        }
                    } finally {
                        if (rewindTokenRef[0] == myToken) {
                            isRewindingState.value = false
                            hasSnappedRewindState.value = false
                        }
                    }
                }
            }
            prev = curr
        }
    }

    val smoothProgressState = rememberVsyncSmoothProgress(
        songId = activeSong?.id ?: -1L,
        instanceId = activeSong?.instanceId ?: -1L,
        durationMs = resolvedDurationMs,
        progressState = progressState,
        isActive = isProgressActive,
        isPlaying = activePlaying,
        isUserSeeking = false,
        isRewinding = isRewindingState.value,
        maxExtrapolationMs = MINI_VSYNC_EXTRAPOLATION_CAP_MS,
    )

    val colorScheme = MaterialTheme.colorScheme
    val isDarkTheme = LocalIsDarkTheme.current
    val targetPalette = colorPalette ?: defaultMiniPlayerColorPalette(colorScheme, isDarkTheme)
    val animateColors = isActive && animationsEnabled
    val colorAnimSpec: AnimationSpec<Color> = remember(animateColors) {
        if (animateColors) {
            tween(durationMillis = MINI_COLOR_TRANSITION_MS, easing = M3Motion.Standard)
        } else {
            snap()
        }
    }
    val cardBgColorState = animateColorAsState(targetPalette.cardBgColor, colorAnimSpec, "MiniCardBg")
    val borderColorState = animateColorAsState(targetPalette.borderColor, colorAnimSpec, "MiniBorder")
    val progressFillColorState = animateColorAsState(targetPalette.progressFillColor, colorAnimSpec, "MiniProgressFill")
    val progressVisibilityAlphaState = animateFloatAsState(
        targetValue = resolveMiniPlayerProgressAlphaTarget(
            hasSong = hasSong,
            isPlaying = activePlaying,
            isRewinding = isRewindingState.value,
        ),
        animationSpec = M3Motion.effectTween(
            durationMillis = MINI_PROGRESS_VISIBILITY_FADE_MS,
            easing = M3Motion.Standard,
            enabled = animateColors,
        ),
        label = "MiniProgressVisibility",
    )
    val primaryInkColorState = animateColorAsState(targetPalette.primaryInkColor, colorAnimSpec, "MiniPrimaryInk")
    val secondaryInkColorState = animateColorAsState(targetPalette.secondaryInkColor, colorAnimSpec, "MiniSecondaryInk")
    val primaryInkColor = primaryInkColorState.value
    val secondaryInkColor = secondaryInkColorState.value
    val placeholderBgColor by animateColorAsState(targetPalette.placeholderBgColor, colorAnimSpec, "MiniPlaceholderBg")
    val placeholderInkColor by animateColorAsState(targetPalette.placeholderInkColor, colorAnimSpec, "MiniPlaceholderInk")
    val latestTargetPalette = rememberUpdatedState(targetPalette)
    val isProgressVisibilityFading by remember(progressVisibilityAlphaState) {
        derivedStateOf {
            val alpha = progressVisibilityAlphaState.value
            (alpha > MINI_PROGRESS_MIN_DRAW_ALPHA) && (alpha < MINI_PROGRESS_FULL_ALPHA)
        }
    }
    val isColorFading by remember(
        cardBgColorState,
        borderColorState,
        progressFillColorState,
        primaryInkColorState,
        secondaryInkColorState,
        latestTargetPalette,
    ) {
        derivedStateOf {
            val target = latestTargetPalette.value
            (cardBgColorState.value != target.cardBgColor) ||
                (borderColorState.value != target.borderColor) ||
                (progressFillColorState.value != target.progressFillColor) ||
                (primaryInkColorState.value != target.primaryInkColor) ||
                (secondaryInkColorState.value != target.secondaryInkColor)
        }
    }
    val shouldRunHighFrameRate = isActive && isUiForeground && isScreenVisible && (
        (hasSong && (smoothProgressState.isSmoothingEnabled || isRewindingState.value || isProgressVisibilityFading)) ||
            isColorFading
    )

    val density = LocalDensity.current
    val expandThresholdPx = remember(density) { with(density) { MINI_EXPAND_THRESHOLD_DP.toPx() } }
    val cardShadowPx = remember(density) { with(density) { MINI_CARD_SHADOW_DP.toPx() } }
    val latestIsActive by rememberUpdatedState(isActive)
    val latestHasSong by rememberUpdatedState(hasSong)
    val latestOnClick by rememberUpdatedState(onClick)
    val horizontalPad = if (showPreviousButton) 20.dp else 12.dp

    ProvideNoRipple {
        Row(
            modifier = modifier
                .windowInsetsPadding(contentWindowInsets)
                .fillMaxWidth()
                .height(64.dp)
                .graphicsLayer {
                    shadowElevation = cardShadowPx
                    shape = MINI_CARD_SHAPE
                    clip = true
                }
                .preferredFrameRate(
                    if (shouldRunHighFrameRate) FrameRateCategory.High else FrameRateCategory.Default,
                )
                .drawWithCache {
                    val cornerRadiusPx = MINI_CARD_CORNER_DP.toPx()
                    val cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx)
                    val borderStrokeWidth = MINI_CARD_BORDER_DP.toPx()
                    val borderStroke = Stroke(width = borderStrokeWidth)
                    val halfBorder = borderStrokeWidth * 0.5f
                    val borderTopLeft = Offset(halfBorder, halfBorder)
                    val borderSize = Size(
                        width = (size.width - borderStrokeWidth).coerceAtLeast(0f),
                        height = (size.height - borderStrokeWidth).coerceAtLeast(0f),
                    )
                    onDrawWithContent {
                        drawRect(color = cardBgColorState.value)
                        val visibilityAlpha = progressVisibilityAlphaState.value
                        if (hasSong && (visibilityAlpha > MINI_PROGRESS_MIN_DRAW_ALPHA)) {
                            val raw = if (isRewindingState.value) {
                                if (hasSnappedRewindState.value) rewindAnim.value else rewindAnchorProgressState.floatValue
                            } else {
                                smoothProgressState.readFraction()
                            }
                            val progress = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
                            if (progress > MINI_PROGRESS_MIN_DRAW_FRAC) {
                                val fillWidth = size.width * progress
                                val left = if (layoutDirection == LayoutDirection.Rtl) size.width - fillWidth else 0f
                                val baseFillColor = progressFillColorState.value
                                drawRect(
                                    color = baseFillColor.copy(alpha = baseFillColor.alpha * visibilityAlpha),
                                    topLeft = Offset(left, 0f),
                                    size = Size(fillWidth, size.height),
                                )
                            }
                        }
                        drawContent()
                        drawRoundRect(
                            color = borderColorState.value,
                            topLeft = borderTopLeft,
                            size = borderSize,
                            cornerRadius = cornerRadius,
                            style = borderStroke,
                        )
                    }
                }
                .pointerInput(expandThresholdPx) {
                    var opened = false
                    var totalDragY = 0f
                    detectVerticalDragGestures(
                        onDragStart = {
                            opened = false
                            totalDragY = 0f
                        },
                    ) { change, dragAmount ->
                        if (!latestIsActive || !latestHasSong) return@detectVerticalDragGestures
                        totalDragY += dragAmount
                        if (!opened && (totalDragY <= -expandThresholdPx)) {
                            opened = true
                            change.consume()
                            latestOnClick()
                        }
                    }
                }
                .clickable(enabled = isActive && hasSong, onClick = onClick)
                .padding(horizontal = horizontalPad),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            MiniPlayerArtwork(
                song = activeSong,
                placeholderBgColor = placeholderBgColor,
                placeholderInkColor = placeholderInkColor,
            )

            if (activeSong != null) {
                MiniPlayerMetadata(
                    song = activeSong,
                    isMarqueeActive = isActive && isUiForeground,
                    primaryInkColor = primaryInkColor,
                    secondaryInkColor = secondaryInkColor,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }

            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                MiniPlayerTransportControls(
                    hasSong = hasSong,
                    isPlaying = activePlaying,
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
    }
}

// ═══ Sub-components ═══

@Composable
private fun MiniPlayerArtwork(
    song: Song?,
    placeholderBgColor: Color,
    placeholderInkColor: Color,
) {
    if (song != null) {
        AlbumArtImage(
            song = song,
            bucket = ArtResolutionBucket.THUMBNAIL,
            shape = MINI_ART_SHAPE,
            enableCrossfade = false,
            isPriority = true,
            modifier = Modifier.size(48.dp),
        )
        return
    }
    Surface(
        modifier = Modifier.size(48.dp),
        shape = MINI_ART_SHAPE,
        color = placeholderBgColor,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                tint = placeholderInkColor,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun MiniPlayerMetadata(
    song: Song,
    isMarqueeActive: Boolean,
    primaryInkColor: Color,
    secondaryInkColor: Color,
    modifier: Modifier = Modifier,
) {
    val typography = MaterialTheme.typography
    val artistStyle = remember(typography) { typography.bodySmall.copy(fontSize = 12.sp) }
    val iterations = if (isMarqueeActive) Int.MAX_VALUE else 0
    Column(modifier = modifier) {
        MarqueeFadingText(
            text = song.title,
            style = typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = primaryInkColor,
            marqueeIterations = iterations,
            repeatDelayMillis = MINI_MARQUEE_REPEAT_DELAY_MS,
            initialDelayMillis = MINI_MARQUEE_INITIAL_DELAY_MS,
            edgeFadeWidth = 18.dp,
            fadeOverlayColor = null,
            resetKey = song.instanceId,
            modifier = Modifier.fillMaxWidth(),
        )
        MarqueeFadingText(
            text = localizedArtistName(song.artist),
            style = artistStyle,
            color = secondaryInkColor,
            marqueeIterations = iterations,
            repeatDelayMillis = MINI_MARQUEE_REPEAT_DELAY_MS,
            initialDelayMillis = MINI_MARQUEE_INITIAL_DELAY_MS,
            edgeFadeWidth = 18.dp,
            fadeOverlayColor = null,
            resetKey = song.instanceId,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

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
