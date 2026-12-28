/** NowPlayingTabletLayoutPanes — Split right pane (lyrics/queue) and floating HUD overlays for landscape tablets. */
package com.quandot.musicplayer.feature.nowplaying.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.designsystem.components.MarqueeFadingText
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.theme.LocalAmoledMode
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.feature.nowplaying.ui.components.LandscapeHeroStageBlock
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingSeekbar
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingTransportControls
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingUtilityButtons
import com.quandot.musicplayer.feature.nowplaying.ui.components.TabletFloatingControlsRow

// ═══ Split Stage (Right Pane + Hero) ═══
@Composable
internal fun BoxScope.TabletLandscapeSplitStage(
    input: NowPlayingPlaybackInput,
    actions: NowPlayingActions,
    links: NowPlayingLinksState,
    visuals: NowPlayingVisualState,
    audioOutputStateFlow: StateFlow<AudioOutputUiState>?,
    stageMode: TabletStageMode,
    isSheetActive: Boolean,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    isLightAmbientBg: Boolean,
    isPhoneLandscape: Boolean,
    metrics: TabletLandscapeMetrics,
    hasMountedLyrics: Boolean,
    hasMountedQueue: Boolean,
    isLyricsPaneVisible: Boolean,
    isQueuePaneVisible: Boolean,
    lyricsPaneAlphaAnim: Animatable<Float, AnimationVector1D>,
    queuePaneAlphaAnim: Animatable<Float, AnimationVector1D>,
    splitProgressProvider: () -> Float,
    heroLiftPxProvider: () -> Float,
    splitShiftXPx: Float,
    splitScale: Float,
    paneRevealSlidePx: Float,
    rightPaneWidth: Dp,
    heroBaseWidth: Dp,
    baseSyncBottomPad: Dp,
    syncButtonOffsetYPxProvider: () -> Float,
    marqueeIterations: Int,
    lyricsBackState: PredictiveBackState,
    queueBackState: PredictiveBackState,
    viewModel: MusicViewModel?,
) {
    val palette = visuals.palette
    val heroInk = visuals.landscapeHeroInk

    Box(
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .width(rightPaneWidth)
            .fillMaxHeight(),
    ) {
        if (hasMountedLyrics) {
            val wallpaperState = LocalAppWallpaperState.current.value
            val hasWallpaper = wallpaperState.enabled && wallpaperState.hasWallpaper
            val amoledMode = LocalAmoledMode.current
            val classicSurface = if (amoledMode) {
                MaterialTheme.colorScheme.surface
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            }
            val landscapeFadeColor = if (!isModernStyle && !isAudioFluidActive && !hasWallpaper) classicSurface else null
            NowPlayingInlineLyricsSlot(
                input = input,
                actions = actions,
                links = links,
                palette = palette,
                primaryContentColor = visuals.lyricsPrimaryColor,
                secondaryContentColor = visuals.lyricsSecondaryColor,
                isSheetActive = isSheetActive,
                isVisible = isLyricsPaneVisible,
                isFocused = stageMode == TabletStageMode.LYRICS,
                isCompact = metrics.isCompactLandscape,
                isTabletExpanded = !metrics.isCompactLandscape,
                hideAccessibilityWhenNotFocused = true,
                syncButtonBottomPadding = baseSyncBottomPad,
                syncButtonOffsetYPxProvider = syncButtonOffsetYPxProvider,
                edgeFadeTopColor = landscapeFadeColor,
                edgeFadeBottomColor = landscapeFadeColor,
                onLyricsCacheUpdated = null,
                lyricsBackState = lyricsBackState,
            ) {
                val a = lyricsPaneAlphaAnim.value
                alpha = a
                translationX = if ((stageMode == TabletStageMode.LYRICS) || (a > 0.01f)) {
                    (1f - a) * paneRevealSlidePx
                } else {
                    LANDSCAPE_OFFSCREEN_TRANSLATION_PX
                }
            }
        }

        if (hasMountedQueue) {
            NowPlayingInlineQueueSlot(
                input = input,
                actions = actions,
                palette = palette,
                isSheetActive = isSheetActive,
                isVisible = isQueuePaneVisible,
                isFocused = stageMode == TabletStageMode.QUEUE,
                isModernStyle = isModernStyle,
                isLightAmbientBg = isLightAmbientBg,
                isCompactRows = metrics.isPhoneShort,
                borderless = false,
                bottomExtraPadding = if (!isPhoneLandscape) 124.dp else 12.dp,
                hideAccessibilityWhenNotFocused = true,
                queueBackState = queueBackState,
                viewModel = viewModel,
            ) {
                val a = queuePaneAlphaAnim.value
                alpha = a
                translationX = if ((stageMode == TabletStageMode.QUEUE) || (a > 0.01f)) {
                    0f
                } else {
                    LANDSCAPE_OFFSCREEN_TRANSLATION_PX
                }
            }
        }
    }

    val heroPalette = remember(palette, heroInk) {
        if ((palette.primaryContentColor == heroInk.focusPrimary) &&
            (palette.secondaryContentColor == heroInk.focusSecondary)
        ) {
            palette
        } else {
            palette.copy(
                primaryContentColor = heroInk.focusPrimary,
                secondaryContentColor = heroInk.focusSecondary,
            )
        }
    }

    LandscapeHeroStageBlock(
        song = input.song,
        isPlaying = input.isPlaying,
        audioSpecsFlow = input.audioSpecsFlow,
        audioOutputStateFlow = audioOutputStateFlow,
        isSheetActive = isSheetActive,
        isModernStyle = isModernStyle,
        showTrackBadges = links.prefs.showTrackBadges,
        marqueeIterations = marqueeIterations,
        heroPalette = heroPalette,
        heroBaseWidth = heroBaseWidth,
        focusCoverSize = metrics.focusCoverSize,
        coverCorner = metrics.coverCorner,
        splitScale = splitScale,
        splitShiftXPx = splitShiftXPx,
        spacing = when {
            metrics.isVeryShortPhone -> 6.dp
            metrics.isPhoneShort -> 9.dp
            metrics.isCompactLandscape -> 12.dp
            else -> 18.dp
        },
        titleFontSp = when {
            metrics.isVeryShortPhone -> 18f
            metrics.isPhoneShort -> 20.5f
            metrics.isCompactLandscape -> 26f
            else -> 30f
        },
        artistFontSp = when {
            metrics.isVeryShortPhone -> 12.5f
            metrics.isPhoneShort -> 14f
            metrics.isCompactLandscape -> 15.5f
            else -> 17.5f
        },
        isCompactHeight = metrics.isCompactLandscape,
        splitProgressProvider = splitProgressProvider,
        heroLiftPxProvider = heroLiftPxProvider,
        onPathBadgeClick = actions.onPathBadgeClick,
        fromArtBitmap = visuals.fromArtBitmap,
        toArtBitmap = visuals.toArtBitmap,
        artFadeProgressState = visuals.fadeProgressState,
        isCrossfading = visuals.isVisualCrossfading,
        useSynchronizedArt = visuals.useSynchronizedArt,
        modifier = Modifier.align(Alignment.Center),
    )
}

// ═══ Floating Top HUD ═══
@Composable
internal fun BoxScope.TabletLandscapeTopHud(
    song: Song,
    isPhoneShort: Boolean,
    topBtnSize: Dp,
    topHudSlidePx: Float,
    usableW: Dp,
    hudVisibilityState: State<Float>,
    hudColors: LandscapeHudColors,
    isHudRendering: Boolean,
    marqueeIterations: Int,
    onDismissRequest: () -> Unit,
    onOpenSongAlbum: (() -> Unit)?,
    hudMoreClick: (() -> Unit)?,
) {
    if (!isHudRendering) return
    val hudContainerColor = hudColors.containerColor
    val hudBorderColor = hudColors.borderColor
    val hudPalette = hudColors.palette

    Box(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .padding(
                horizontal = if (isPhoneShort) 14.dp else 20.dp,
                vertical = if (isPhoneShort) 6.dp else 12.dp,
            )
            .focusProperties { canFocus = isHudRendering }
            .semantics { if (!isHudRendering) hideFromAccessibility() }
            .graphicsLayer {
                val p = hudVisibilityState.value.coerceIn(0f, 1f)
                alpha = p
                translationY = if (p <= 0.001f) -LANDSCAPE_OFFSCREEN_TRANSLATION_PX else -topHudSlidePx * (1f - p)
            },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = hudContainerColor,
                border = BorderStroke(1.dp, hudBorderColor),
                shadowElevation = 0.dp,
            ) {
                IconButton(onClick = onDismissRequest, modifier = Modifier.size(topBtnSize)) {
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = stringResource(R.string.cd_collapse),
                        tint = hudPalette.primaryContentColor,
                        modifier = Modifier.size(if (isPhoneShort) 22.dp else 26.dp),
                    )
                }
            }

            Surface(
                shape = CircleShape,
                color = hudContainerColor,
                border = BorderStroke(1.dp, hudBorderColor),
                shadowElevation = 0.dp,
                modifier = Modifier
                    .padding(horizontal = 10.dp)
                    .widthIn(max = minOf(usableW * 0.54f, 420.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .then(if (onOpenSongAlbum != null) Modifier.noRippleClickable(onClick = onOpenSongAlbum) else Modifier)
                        .padding(
                            horizontal = if (isPhoneShort) 14.dp else 20.dp,
                            vertical = if (isPhoneShort) 6.dp else 10.dp,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    MarqueeFadingText(
                        text = localizedAlbumName(song.album),
                        style = if (isPhoneShort) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = hudPalette.primaryContentColor,
                        marqueeIterations = if (isHudRendering) marqueeIterations else 0,
                        repeatDelayMillis = TABLET_MARQUEE_REPEAT_DELAY_MS,
                        initialDelayMillis = TABLET_MARQUEE_INITIAL_DELAY_MS,
                        centered = true,
                        edgeFadeWidth = 18.dp,
                        fadeOverlayColor = null,
                        resetKey = song.instanceId,
                    )
                }
            }

            if (hudMoreClick != null) {
                Surface(
                    shape = CircleShape,
                    color = hudContainerColor,
                    border = BorderStroke(1.dp, hudBorderColor),
                    shadowElevation = 0.dp,
                ) {
                    IconButton(onClick = hudMoreClick, modifier = Modifier.size(topBtnSize)) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.action_more),
                            tint = hudPalette.secondaryContentColor,
                            modifier = Modifier.size(if (isPhoneShort) 19.dp else 22.dp),
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.size(topBtnSize))
            }
        }
    }
}

// ═══ Floating Bottom HUD Card ═══
@Composable
internal fun BoxScope.TabletLandscapeBottomHud(
    input: NowPlayingPlaybackInput,
    actions: NowPlayingActions,
    seekbarStyle: NowPlayingSeekbarStyle,
    isPhoneLandscape: Boolean,
    isCompactLandscape: Boolean,
    bottomHudSlidePx: Float,
    usableW: Dp,
    hudVisibilityState: State<Float>,
    hudColors: LandscapeHudColors,
    isSheetActive: Boolean,
    isHudRendering: Boolean,
    showLyrics: Boolean,
    showQueue: Boolean,
    hudSeekingChanged: (Boolean) -> Unit,
    bumpHudTimer: () -> Unit,
) {
    if (!isHudRendering) return
    val song = input.song
    val hudContainerColor = hudColors.containerColor
    val hudBorderColor = hudColors.borderColor
    val hudPalette = hudColors.palette

    val hudProgressChange = remember(actions.onProgressChange, bumpHudTimer) {
        { progress: Float ->
            actions.onProgressChange(progress)
            bumpHudTimer()
        }
    }
    val wrapHud: (() -> Unit) -> (() -> Unit) = { action -> { action(); bumpHudTimer() } }

    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(
                horizontal = if (isPhoneLandscape) 16.dp else 20.dp,
                vertical = if (isPhoneLandscape) 10.dp else if (isCompactLandscape) 12.dp else 18.dp,
            )
            .focusProperties { canFocus = isHudRendering }
            .semantics { if (!isHudRendering) hideFromAccessibility() }
            .graphicsLayer {
                val p = hudVisibilityState.value.coerceIn(0f, 1f)
                alpha = p
                translationY = if (p <= 0.001f) LANDSCAPE_OFFSCREEN_TRANSLATION_PX else bottomHudSlidePx * (1f - p)
            },
    ) {
        val cardWidth = if (isPhoneLandscape) {
            minOf((usableW - 36.dp).coerceAtLeast(0.dp), 420.dp)
        } else {
            minOf((usableW - 40.dp).coerceAtLeast(0.dp), 740.dp)
        }
        Surface(
            shape = if (isPhoneLandscape) PHONE_LANDSCAPE_HUD_SHAPE else TABLET_LANDSCAPE_HUD_SHAPE,
            color = hudContainerColor,
            border = BorderStroke(1.dp, hudBorderColor),
            shadowElevation = 0.dp,
            modifier = Modifier
                .width(cardWidth)
                .pointerInput(bumpHudTimer) { detectTapGestures { bumpHudTimer() } },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (isPhoneLandscape) 18.dp else if (isCompactLandscape) 16.dp else 22.dp,
                        vertical = if (isPhoneLandscape) 6.dp else if (isCompactLandscape) 8.dp else 12.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(if (isPhoneLandscape) 0.dp else if (isCompactLandscape) 2.dp else 6.dp),
            ) {
                NowPlayingSeekbar(
                    songId = song.id,
                    instanceId = song.instanceId,
                    progressFlow = input.progressFlow,
                    currentPositionMsFlow = input.currentPositionMsFlow,
                    durationMs = song.duration,
                    isActive = isSheetActive && isHudRendering,
                    isPlaying = input.isPlaying,
                    seekbarStyle = seekbarStyle,
                    formattedDuration = song.formattedDuration,
                    palette = hudPalette,
                    onProgressChange = hudProgressChange,
                    isCompact = isPhoneLandscape,
                    inlineTimestamps = !isPhoneLandscape,
                    slimVertical = isPhoneLandscape,
                    onSeekingChanged = hudSeekingChanged,
                )

                if (isPhoneLandscape) {
                    NowPlayingTransportControls(
                        isPlaying = input.isPlaying,
                        isShuffle = input.isShuffle,
                        repeatMode = input.repeatMode,
                        palette = hudPalette,
                        onToggleShuffle = wrapHud(actions.onToggleShuffle),
                        onPrevious = wrapHud(actions.onPrevious),
                        onTogglePlay = wrapHud(actions.onTogglePlay),
                        onStopAndReset = wrapHud(actions.onStopAndReset),
                        onNext = wrapHud(actions.onNext),
                        onToggleRepeat = wrapHud(actions.onToggleRepeat),
                        isCompact = true,
                    )

                    NowPlayingUtilityButtons(
                        isLiked = input.isLiked,
                        showLyrics = showLyrics,
                        showQueueSheet = showQueue,
                        sleepTimerMinutes = 0,
                        sleepTimerRemainingSecFlow = input.sleepTimerRemainingSecFlow,
                        isSheetActive = isSheetActive && isHudRendering,
                        palette = hudPalette,
                        onToggleLyrics = wrapHud(actions.onToggleLyrics),
                        onToggleLike = wrapHud(actions.onToggleLike),
                        onShowSleepTimer = actions.onShowSleepTimer?.let(wrapHud),
                        onShowQueue = wrapHud(actions.onToggleQueue),
                        isCompact = true,
                        sleepTimerMinutesFlow = input.sleepTimerMinutesFlow,
                    )
                } else {
                    TabletFloatingControlsRow(
                        isPlaying = input.isPlaying,
                        isShuffle = input.isShuffle,
                        repeatMode = input.repeatMode,
                        isLiked = input.isLiked,
                        showLyrics = showLyrics,
                        showQueue = showQueue,
                        sleepTimerMinutes = 0,
                        sleepTimerMinutesFlow = input.sleepTimerMinutesFlow,
                        sleepTimerRemainingSecFlow = input.sleepTimerRemainingSecFlow,
                        isActive = isSheetActive && isHudRendering,
                        palette = hudPalette,
                        isCompact = isCompactLandscape,
                        showPillTextLabels = cardWidth >= 520.dp,
                        onToggleLyrics = wrapHud(actions.onToggleLyrics),
                        onToggleLike = wrapHud(actions.onToggleLike),
                        onToggleShuffle = wrapHud(actions.onToggleShuffle),
                        onPrevious = wrapHud(actions.onPrevious),
                        onTogglePlay = wrapHud(actions.onTogglePlay),
                        onStopAndReset = wrapHud(actions.onStopAndReset),
                        onNext = wrapHud(actions.onNext),
                        onToggleRepeat = wrapHud(actions.onToggleRepeat),
                        onShowSleepTimer = actions.onShowSleepTimer?.let(wrapHud),
                        onToggleQueue = wrapHud(actions.onToggleQueue),
                    )
                }
            }
        }
    }
}
