/** NowPlayingTabletPortrait — Portrait tablet Now Playing layout with persistent HUD and GPU-parked swap slot. */
package com.quandot.musicplayer.feature.nowplaying.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.StateFlow
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.components.PortraitCenterSlot
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.paneTopHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.feature.nowplaying.ui.components.ModernPortraitFixedCoverLayout
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingModernCover
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingSeekbar
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingTopBar
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingTransportControls
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingUtilityButtons
import com.quandot.musicplayer.feature.nowplaying.ui.components.TabletCenteredHeroInfo
import com.quandot.musicplayer.feature.nowplaying.ui.components.TabletFramedCoverCard
import com.quandot.musicplayer.feature.nowplaying.ui.components.fitFullBleedPortraitCover
import com.quandot.musicplayer.feature.nowplaying.ui.components.rememberTopBarVisualBottomInsetPx

// ═══ Constants ═══
internal const val OFFSCREEN_SLOT_TRANSLATION_PX = 100_000f
internal const val SLOT_VISIBILITY_EPSILON = 0.001f

// ═══ Tablet Portrait Layout ═══
@Composable
internal fun TabletPortraitNowPlaying(
    input: NowPlayingPlaybackInput,
    actions: NowPlayingActions,
    links: NowPlayingLinksState,
    visuals: NowPlayingVisualState,
    audioOutputStateFlow: StateFlow<AudioOutputUiState>?,
    isModernStyle: Boolean,
    isLightAmbientBg: Boolean,
    showLyrics: Boolean,
    showQueue: Boolean,
    marqueeIterations: Int,
    isSheetActive: Boolean,
    lyricsEdgeFadeTopColor: Color?,
    lyricsEdgeFadeBottomColor: Color?,
    lyricsBackState: PredictiveBackState,
    queueBackState: PredictiveBackState,
    viewModel: MusicViewModel?,
    onCoverSlotPlaced: ((LayoutCoordinates) -> Unit)? = null,
) {
    val safeInsets = systemSafeInsets()
    val prefs = links.prefs
    val song = input.song
    val palette = visuals.palette

    var hasOpenedLyrics by remember { mutableStateOf(showLyrics) }
    var hasOpenedQueue by remember { mutableStateOf(showQueue) }
    LaunchedEffect(showLyrics) { if (showLyrics) hasOpenedLyrics = true }
    LaunchedEffect(showQueue) { if (showQueue) hasOpenedQueue = true }
    LaunchedEffect(isSheetActive) {
        if (!isSheetActive) {
            hasOpenedLyrics = false
            hasOpenedQueue = false
        }
    }

    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val slotState = rememberPortraitSlotTransitionState(
        isLandscape = false,
        showLyrics = showLyrics,
        showQueueSheet = showQueue,
        animationsEnabled = animationsEnabled,
        hasOpenedLyrics = hasOpenedLyrics,
        hasOpenedQueue = hasOpenedQueue,
    )
    val activeSlot = slotState.activeSlot
    val isLyricsVisible = slotState.isPortraitLyricsVisible
    val isQueueVisible = slotState.isPortraitQueueVisible

    val density = LocalDensity.current
    val containerSize = LocalWindowInfo.current.containerSize
    val fullW = with(density) { containerSize.width.toDp() }
    val fullH = with(density) { containerSize.height.toDp() }
    val horizontalInsetDp = with(density) {
        (safeInsets.getLeft(density, LayoutDirection.Ltr) + safeInsets.getRight(density, LayoutDirection.Ltr)).toDp()
    }
    val verticalInsetDp = with(density) { (safeInsets.getTop(density) + safeInsets.getBottom(density)).toDp() }
    val usableW = if (isModernStyle) fullW else (fullW - horizontalInsetDp).coerceAtLeast(0.dp)
    val effectiveUsableH = (fullH - verticalInsetDp).coerceAtLeast(0.dp)
    val isCompactPortrait = effectiveUsableH < 760.dp
    val horizontalPad = (usableW * 0.055f).coerceIn(22.dp, 48.dp)
    val maxContentWidth = minOf((usableW - (horizontalPad * 2)).coerceAtLeast(0.dp), 580.dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (isModernStyle) Modifier else Modifier.windowInsetsPadding(safeInsets)),
    ) {
        val nominalMetaReservePx = remember(density, isCompactPortrait) {
            with(density) {
                (if (isCompactPortrait) 70.sp else 78.sp).roundToPx() +
                    (if (isCompactPortrait) 18.dp else 24.dp).roundToPx()
            }
        }
        val topBarVisualBottomInsetPx = rememberTopBarVisualBottomInsetPx(compact = isCompactPortrait)
        val metaVisualTopInsetPx = remember(density, prefs.showTrackBadges) {
            if (prefs.showTrackBadges) 0 else with(density) { (2.dp.roundToPx() + 4.sp.roundToPx()) }
        }

        ModernPortraitFixedCoverLayout(
            nominalMetaReservePx = nominalMetaReservePx,
            centerMetaBlock = !prefs.showTrackBadges,
            topBarVisualBottomInsetPx = topBarVisualBottomInsetPx,
            metaVisualTopInsetPx = metaVisualTopInsetPx,
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (isModernStyle) {
                        Modifier
                    } else {
                        Modifier
                            .padding(horizontal = horizontalPad)
                            .padding(top = 4.dp, bottom = if (isCompactPortrait) 10.dp else 18.dp)
                    },
                ),
            topBar = {
                val barHorizontalPad = (horizontalPad - 6.dp).coerceAtLeast(12.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isModernStyle) {
                                Modifier
                                    .windowInsetsPadding(paneTopHorizontalInsets())
                                    .padding(start = barHorizontalPad, end = barHorizontalPad, top = 2.dp)
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = if (isModernStyle) maxContentWidth else maxContentWidth + 12.dp)
                            .fillMaxWidth(),
                    ) {
                        NowPlayingTopBar(
                            albumTitle = localizedAlbumName(song.album),
                            marqueeIterations = marqueeIterations,
                            palette = visuals.topBarPalette,
                            onDismissRequest = actions.onDismissRequest,
                            onMoreClick = actions.onMoreClick,
                            compact = isCompactPortrait,
                            fadeOverlayColor = null,
                        )
                    }
                }
            },
            coverSlot = {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (isModernStyle) {
                                if (onCoverSlotPlaced != null) Modifier.onPlaced(onCoverSlotPlaced) else Modifier
                            } else {
                                Modifier.padding(vertical = if (isCompactPortrait) 8.dp else 16.dp)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    TabletPortraitCoverSlot(
                        song = song,
                        isPlaying = input.isPlaying,
                        isModernStyle = isModernStyle,
                        blendStyle = prefs.blendStyle,
                        isFocused = activeSlot == PortraitCenterSlot.COVER,
                        progressState = slotState.coverProgressState,
                        lyricsProgressState = slotState.lyricsProgressState,
                        queueProgressState = slotState.queueProgressState,
                        palette = palette,
                        classicMaxSide = maxContentWidth,
                        fromArtBitmap = visuals.fromArtBitmap,
                        toArtBitmap = visuals.toArtBitmap,
                        artFadeProgressState = visuals.fadeProgressState,
                        isCrossfading = visuals.isVisualCrossfading,
                        useSynchronizedArt = visuals.useSynchronizedArt,
                        modifier = if (isModernStyle) {
                            Modifier
                        } else {
                            Modifier
                                .widthIn(max = maxContentWidth)
                                .fillMaxSize()
                        },
                    )
                }
            },
            overlaySlot = {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (isModernStyle) {
                                Modifier
                                    .windowInsetsPadding(paneHorizontalInsets())
                                    .padding(horizontal = horizontalPad)
                            } else {
                                Modifier
                            },
                        )
                        .padding(vertical = if (isCompactPortrait) 6.dp else 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = maxContentWidth)
                            .fillMaxSize()
                            .clipToBounds(),
                    ) {
                        val overlayQueuePalette = if (isModernStyle) {
                            palette.copy(
                                primaryContentColor = visuals.lyricsPrimaryColor,
                                secondaryContentColor = visuals.lyricsSecondaryColor,
                                accentColor = visuals.lyricsAccentColor,
                            )
                        } else {
                            palette
                        }
                        if (hasOpenedLyrics) {
                            NowPlayingInlineLyricsSlot(
                                input = input,
                                actions = actions,
                                links = links,
                                palette = palette,
                                primaryContentColor = visuals.lyricsPrimaryColor,
                                secondaryContentColor = visuals.lyricsSecondaryColor,
                                isSheetActive = isSheetActive,
                                isVisible = isLyricsVisible,
                                isFocused = activeSlot == PortraitCenterSlot.LYRICS,
                                isCompact = isCompactPortrait,
                                isTabletExpanded = !isCompactPortrait,
                                edgeFadeTopColor = lyricsEdgeFadeTopColor,
                                edgeFadeBottomColor = lyricsEdgeFadeBottomColor,
                                onLyricsCacheUpdated = {},
                                lyricsBackState = lyricsBackState,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            ) {
                                val p = slotState.lyricsProgressState.value.coerceIn(0f, 1f)
                                if (p <= SLOT_VISIBILITY_EPSILON) {
                                    alpha = 0f
                                    translationX = -size.width
                                    translationY = OFFSCREEN_SLOT_TRANSLATION_PX
                                } else {
                                    alpha = 1f
                                    translationX = resolvePortraitOverlayTranslationX(p, size.width, isLeftSlot = true)
                                    translationY = 0f
                                }
                            }
                        }
                        if (hasOpenedQueue) {
                            NowPlayingInlineQueueSlot(
                                input = input,
                                actions = actions,
                                palette = overlayQueuePalette,
                                isSheetActive = isSheetActive,
                                isVisible = isQueueVisible,
                                isFocused = activeSlot == PortraitCenterSlot.QUEUE,
                                isModernStyle = isModernStyle,
                                isLightAmbientBg = isLightAmbientBg,
                                isCompactRows = false,
                                borderless = true,
                                bottomExtraPadding = 12.dp,
                                edgeFadeTopColor = lyricsEdgeFadeTopColor,
                                edgeFadeBottomColor = lyricsEdgeFadeBottomColor,
                                queueBackState = queueBackState,
                                viewModel = viewModel,
                            ) {
                                val p = slotState.queueProgressState.value.coerceIn(0f, 1f)
                                if (p <= SLOT_VISIBILITY_EPSILON) {
                                    alpha = 0f
                                    translationX = size.width
                                    translationY = OFFSCREEN_SLOT_TRANSLATION_PX
                                } else {
                                    alpha = 1f
                                    translationX = resolvePortraitOverlayTranslationX(p, size.width, isLeftSlot = false)
                                    translationY = 0f
                                }
                            }
                        }
                    }
                }
            },
            metaBlock = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isModernStyle) {
                                Modifier
                                    .windowInsetsPadding(paneHorizontalInsets())
                                    .padding(horizontal = horizontalPad)
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(modifier = Modifier.widthIn(max = maxContentWidth).fillMaxWidth()) {
                        TabletCenteredHeroInfo(
                            song = song,
                            audioSpecsFlow = input.audioSpecsFlow,
                            audioOutputStateFlow = audioOutputStateFlow,
                            isSheetActive = isSheetActive,
                            palette = palette,
                            marqueeIterations = marqueeIterations,
                            titleFontSp = if (isCompactPortrait) 22f else 26f,
                            artistFontSp = if (isCompactPortrait) 14.5f else 16.5f,
                            isCompactHeight = isCompactPortrait,
                            showTrackBadges = prefs.showTrackBadges,
                            onPathBadgeClick = actions.onPathBadgeClick,
                            onMetaClick = links.onOpenSongAlbum,
                        )
                    }
                }
            },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (isModernStyle) {
                            Modifier
                                .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                                .padding(start = horizontalPad, end = horizontalPad, bottom = if (isCompactPortrait) 10.dp else 18.dp)
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                TabletPortraitControlsColumn(
                    input = input,
                    actions = actions,
                    links = links,
                    isSheetActive = isSheetActive,
                    palette = palette,
                    isCompactPortrait = isCompactPortrait,
                    showLyrics = showLyrics,
                    showQueue = showQueue,
                    maxContentWidth = maxContentWidth,
                )
            }
        }
    }
}

// ═══ Cover Slot & Controls Column ═══
@Composable
internal fun TabletPortraitCoverSlot(
    song: Song,
    isPlaying: Boolean,
    isModernStyle: Boolean,
    blendStyle: NowPlayingBlendStyle,
    isFocused: Boolean,
    progressState: State<Float>,
    lyricsProgressState: State<Float>,
    queueProgressState: State<Float>,
    palette: NowPlayingPalette,
    modifier: Modifier = Modifier,
    classicMaxSide: Dp = 420.dp,
    fromArtBitmap: ImageBitmap? = null,
    toArtBitmap: ImageBitmap? = null,
    artFadeProgressState: State<Float>? = null,
    isCrossfading: Boolean = false,
    useSynchronizedArt: Boolean = false,
) {
    Box(
        modifier = modifier
            .zIndex(if (isFocused) 1f else 0f)
            .focusProperties { canFocus = isFocused }
            .semantics { if (!isFocused && (progressState.value <= SLOT_VISIBILITY_EPSILON)) hideFromAccessibility() }
            .graphicsLayer {
                val c = progressState.value.coerceIn(0f, 1f)
                val l = lyricsProgressState.value.coerceIn(0f, 1f)
                val q = queueProgressState.value.coerceIn(0f, 1f)
                if (c <= SLOT_VISIBILITY_EPSILON) {
                    alpha = 0f
                    translationX = OFFSCREEN_SLOT_TRANSLATION_PX
                } else {
                    alpha = 1f
                    translationX = resolvePortraitCoverTranslationX(l, q, size.width)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (isModernStyle) {
            NowPlayingModernCover(
                song = song,
                blendStyle = blendStyle,
                fromArtBitmap = fromArtBitmap,
                toArtBitmap = toArtBitmap,
                artFadeProgressState = artFadeProgressState,
                isCrossfading = isCrossfading,
                useSynchronizedArt = useSynchronizedArt,
                modifier = Modifier.fitFullBleedPortraitCover(),
            )
        } else {
            TabletFramedCoverCard(
                song = song,
                isPlaying = isPlaying,
                size = null,
                cornerRadius = 20.dp,
                isModernStyle = false,
                palette = palette,
                maxSide = classicMaxSide,
                fromArtBitmap = fromArtBitmap,
                toArtBitmap = toArtBitmap,
                artFadeProgressState = artFadeProgressState,
                isCrossfading = isCrossfading,
                useSynchronizedArt = useSynchronizedArt,
            )
        }
    }
}

@Composable
internal fun TabletPortraitControlsColumn(
    input: NowPlayingPlaybackInput,
    actions: NowPlayingActions,
    links: NowPlayingLinksState,
    isSheetActive: Boolean,
    palette: NowPlayingPalette,
    isCompactPortrait: Boolean,
    showLyrics: Boolean,
    showQueue: Boolean,
    maxContentWidth: Dp,
) {
    val song = input.song
    Column(
        modifier = Modifier
            .widthIn(max = maxContentWidth)
            .fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        NowPlayingSeekbar(
            songId = song.id,
            instanceId = song.instanceId,
            progressFlow = input.progressFlow,
            currentPositionMsFlow = input.currentPositionMsFlow,
            durationMs = song.duration,
            isActive = isSheetActive,
            isPlaying = input.isPlaying,
            seekbarStyle = links.prefs.seekbarStyle,
            formattedDuration = song.formattedDuration,
            palette = palette,
            onProgressChange = actions.onProgressChange,
            isCompact = isCompactPortrait,
        )

        NowPlayingTransportControls(
            isPlaying = input.isPlaying,
            isShuffle = input.isShuffle,
            repeatMode = input.repeatMode,
            palette = palette,
            onToggleShuffle = actions.onToggleShuffle,
            onPrevious = actions.onPrevious,
            onTogglePlay = actions.onTogglePlay,
            onStopAndReset = actions.onStopAndReset,
            onNext = actions.onNext,
            onToggleRepeat = actions.onToggleRepeat,
            isCompact = isCompactPortrait,
        )

        NowPlayingUtilityButtons(
            isLiked = input.isLiked,
            showLyrics = showLyrics,
            showQueueSheet = showQueue,
            sleepTimerMinutes = 0,
            sleepTimerRemainingSecFlow = input.sleepTimerRemainingSecFlow,
            isSheetActive = isSheetActive,
            palette = palette,
            onToggleLyrics = actions.onToggleLyrics,
            onToggleLike = actions.onToggleLike,
            onShowSleepTimer = actions.onShowSleepTimer,
            onShowQueue = actions.onToggleQueue,
            isCompact = isCompactPortrait,
            sleepTimerMinutesFlow = input.sleepTimerMinutesFlow,
        )
    }
}
