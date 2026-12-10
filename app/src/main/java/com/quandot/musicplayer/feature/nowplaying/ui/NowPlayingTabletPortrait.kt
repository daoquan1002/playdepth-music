/**
 * NowPlayingTabletPortrait — Portrait tablet Now Playing layout with persistent HUD and GPU-parked swap slot.
 *
 * @remarks
 * Keeps the framed album cover continuously mounted and parks Lyrics/Queue offscreen via
 * `graphicsLayer` once opened so toggling Cover ↔ Lyrics ↔ Queue never destroys `LazyColumn`
 * state, `ReorderableLazyListState`, or embedded artwork textures in Classic or Modern mode.
 *
 * @see NowPlayingSheet
 * @see TabletLandscapeNowPlaying
 */
package com.quandot.musicplayer.feature.nowplaying.ui

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.StateFlow

// Internal modules
import com.quandot.musicplayer.core.database.lyrics.LyricsFetchOptions
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.predictiveBackInline
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.designsystem.components.lyrics.LyricsDelayConfig
import com.quandot.musicplayer.core.designsystem.components.lyrics.NowPlayingLyricsPanel
import com.quandot.musicplayer.feature.nowplaying.ui.components.ModernPortraitFixedCoverLayout
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingSeekbar
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingTopBar
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingTransportControls
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingUtilityButtons
import com.quandot.musicplayer.feature.nowplaying.ui.components.TabletCenteredHeroInfo
import com.quandot.musicplayer.feature.nowplaying.ui.components.TabletFramedCoverCard
import com.quandot.musicplayer.feature.nowplaying.ui.components.TabletInlineQueuePanel
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette

// ═══ Constants ═══
private const val OFFSCREEN_SLOT_TRANSLATION_PX = 100_000f
private const val SLOT_VISIBILITY_EPSILON = 0.001f

// ═══ Tablet Portrait (Full Persistent HUD + Inline Cover / Lyrics / Queue Swap Slot) ═══
@Composable
internal fun TabletPortraitNowPlaying(
    song: Song,
    isPlaying: Boolean,
    progressFlow: StateFlow<Float>,
    currentPositionMsFlow: StateFlow<Long>,
    isLiked: Boolean,
    isShuffle: Boolean,
    repeatMode: Int,
    queue: List<Song>,
    queueSource: String,
    audioSpecsFlow: StateFlow<String>?,
    audioOutputStateFlow: StateFlow<AudioOutputUiState>?,
    isModernStyle: Boolean,
    isLightAmbientBg: Boolean,
    nowPlayingSeekbarStyle: NowPlayingSeekbarStyle,
    showTrackBadges: Boolean = true,
    showLyrics: Boolean,
    showQueue: Boolean,
    sleepTimerMinutesFlow: StateFlow<Int>?,
    sleepTimerRemainingSecFlow: StateFlow<Long>?,
    lyricsFontSize: String,
    lyricsAlignment: String,
    lyricsAutoScroll: Boolean,
    lyricsDelayConfig: LyricsDelayConfig?,
    songLyricsDelayMs: Int = 0,
    lyricsFetchOptions: LyricsFetchOptions,
    lyricsCacheVersion: Int,
    marqueeIterations: Int,
    isSheetActive: Boolean,
    palette: NowPlayingPalette,
    topBarPalette: NowPlayingPalette,
    lyricsPrimaryColor: Color,
    lyricsSecondaryColor: Color,
    lyricsEdgeFadeTopColor: Color? = null,
    lyricsEdgeFadeBottomColor: Color? = null,
    lyricsBackState: PredictiveBackState,
    queueBackState: PredictiveBackState,
    viewModel: MusicViewModel?,
    onProgressChange: (Float) -> Unit,
    onSeekToMs: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    onStopAndReset: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleRepeat: () -> Unit,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onSelectSongFromQueue: (Song) -> Unit,
    onReorderQueue: (Int, Int) -> Unit,
    onRemoveFromQueue: (Song) -> Unit,
    onShowSleepTimer: (() -> Unit)?,
    onPathBadgeClick: () -> Unit,
    onOpenSongAlbum: (() -> Unit)?,
    onSongLyricsDelayChange: ((Int) -> Unit)? = null,
    onMoreClick: (() -> Unit)?,
    onDismissRequest: () -> Unit,
) {
    val safeInsets = systemSafeInsets()
    val activeSlot = when {
        showLyrics -> TabletStageMode.LYRICS
        showQueue -> TabletStageMode.QUEUE
        else -> TabletStageMode.FOCUS
    }

    var hasOpenedLyrics by remember { mutableStateOf(showLyrics) }
    var hasOpenedQueue by remember { mutableStateOf(showQueue) }
    LaunchedEffect(showLyrics) {
        if (showLyrics) hasOpenedLyrics = true
    }
    LaunchedEffect(showQueue) {
        if (showQueue) hasOpenedQueue = true
    }

    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val slotTransition = updateTransition(
        targetState = activeSlot,
        label = "TabletPortraitSlotTransition"
    )
    val coverProgressState = slotTransition.animateFloat(
        transitionSpec = {
            if (!animationsEnabled) {
                snap()
            } else if (targetState == TabletStageMode.FOCUS) {
                tween(durationMillis = 210, easing = M3Motion.EmphasizedDecelerate)
            } else {
                tween(durationMillis = 140, easing = M3Motion.EmphasizedAccelerate)
            }
        },
        label = "TabletPortraitCoverProgress"
    ) { slot ->
        if (slot == TabletStageMode.FOCUS) 1f else 0f
    }
    val lyricsProgressState = slotTransition.animateFloat(
        transitionSpec = {
            if (!animationsEnabled) {
                snap()
            } else if (targetState == TabletStageMode.LYRICS) {
                tween(durationMillis = 210, easing = M3Motion.EmphasizedDecelerate)
            } else {
                tween(durationMillis = 140, easing = M3Motion.EmphasizedAccelerate)
            }
        },
        label = "TabletPortraitLyricsProgress"
    ) { slot ->
        if (slot == TabletStageMode.LYRICS) 1f else 0f
    }
    val queueProgressState = slotTransition.animateFloat(
        transitionSpec = {
            if (!animationsEnabled) {
                snap()
            } else if (targetState == TabletStageMode.QUEUE) {
                tween(durationMillis = 210, easing = M3Motion.EmphasizedDecelerate)
            } else {
                tween(durationMillis = 140, easing = M3Motion.EmphasizedAccelerate)
            }
        },
        label = "TabletPortraitQueueProgress"
    ) { slot ->
        if (slot == TabletStageMode.QUEUE) 1f else 0f
    }

    val isLyricsVisible by remember(showLyrics, lyricsProgressState) {
        derivedStateOf { showLyrics || (lyricsProgressState.value > SLOT_VISIBILITY_EPSILON) }
    }
    val isQueueVisible by remember(showQueue, queueProgressState) {
        derivedStateOf { showQueue || queueProgressState.value > SLOT_VISIBILITY_EPSILON }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(safeInsets)
    ) {
        val usableW = this.maxWidth
        val usableH = this.maxHeight
        val isCompactPortrait = usableH < 760.dp
        val horizontalPad = (usableW * 0.055f).coerceIn(22.dp, 48.dp)
        val maxContentWidth = minOf((usableW - horizontalPad * 2).coerceAtLeast(0.dp), 580.dp)
        val onLyricsCacheUpdated = remember(viewModel) {
            {
                viewModel?.refreshLyricsCacheSize()
                Unit
            }
        }
        val portraitQueuePalette = remember(isModernStyle, palette, lyricsPrimaryColor, lyricsSecondaryColor) {
            if (isModernStyle) {
                palette.copy(
                    primaryContentColor = lyricsPrimaryColor,
                    secondaryContentColor = lyricsSecondaryColor
                )
            } else {
                palette
            }
        }

        if (isModernStyle) {
            val density = LocalDensity.current
            val nominalMetaReservePx = remember(density, isCompactPortrait) {
                with(density) {
                    (if (isCompactPortrait) 70.sp else 78.sp).roundToPx() +
                        (if (isCompactPortrait) 18.dp else 24.dp).roundToPx()
                }
            }
            ModernPortraitFixedCoverLayout(
                nominalMetaReservePx = nominalMetaReservePx,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = horizontalPad)
                    .padding(top = 4.dp, bottom = if (isCompactPortrait) 10.dp else 18.dp),
                topBar = {
                    NowPlayingTopBar(
                        albumTitle = localizedAlbumName(song.album),
                        marqueeIterations = marqueeIterations,
                        palette = topBarPalette,
                        onDismissRequest = onDismissRequest,
                        onMoreClick = onMoreClick,
                        compact = isCompactPortrait
                    )
                },
                coverSlot = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = if (isCompactPortrait) 8.dp else 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        TabletPortraitCoverSlot(
                            song = song,
                            isPlaying = isPlaying,
                            isModernStyle = true,
                            isFocused = activeSlot == TabletStageMode.FOCUS,
                            progressState = coverProgressState,
                            palette = palette,
                            modifier = Modifier
                                .widthIn(max = maxContentWidth)
                                .fillMaxSize()
                        )
                    }
                },
                overlaySlot = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(vertical = if (isCompactPortrait) 8.dp else 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = maxContentWidth)
                                .fillMaxSize()
                        ) {
                            TabletPortraitOverlayPanels(
                                song = song,
                                currentPositionMsFlow = currentPositionMsFlow,
                                isPlaying = isPlaying,
                                queue = queue,
                                queueSource = queueSource,
                                isShuffle = isShuffle,
                                isModernStyle = true,
                                isLightAmbientBg = isLightAmbientBg,
                                isCompactPortrait = isCompactPortrait,
                                isSheetActive = isSheetActive,
                                activeSlot = activeSlot,
                                hasOpenedLyrics = hasOpenedLyrics,
                                hasOpenedQueue = hasOpenedQueue,
                                isLyricsVisible = isLyricsVisible,
                                isQueueVisible = isQueueVisible,
                                lyricsProgressState = lyricsProgressState,
                                queueProgressState = queueProgressState,
                                lyricsFontSize = lyricsFontSize,
                                lyricsAlignment = lyricsAlignment,
                                lyricsAutoScroll = lyricsAutoScroll,
                                lyricsDelayConfig = lyricsDelayConfig,
                                songLyricsDelayMs = songLyricsDelayMs,
                                lyricsFetchOptions = lyricsFetchOptions,
                                lyricsCacheVersion = lyricsCacheVersion,
                                palette = palette,
                                queuePalette = portraitQueuePalette,
                                lyricsPrimaryColor = lyricsPrimaryColor,
                                lyricsSecondaryColor = lyricsSecondaryColor,
                                lyricsEdgeFadeTopColor = lyricsEdgeFadeTopColor,
                                lyricsEdgeFadeBottomColor = lyricsEdgeFadeBottomColor,
                                lyricsBackState = lyricsBackState,
                                queueBackState = queueBackState,
                                viewModel = viewModel,
                                onSeekToMs = onSeekToMs,
                                onLyricsCacheUpdated = onLyricsCacheUpdated,
                                onSongLyricsDelayChange = onSongLyricsDelayChange,
                                onSelectSongFromQueue = onSelectSongFromQueue,
                                onReorderQueue = onReorderQueue,
                                onRemoveFromQueue = onRemoveFromQueue,
                            )
                        }
                    }
                },
                metaBlock = {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = maxContentWidth)
                                .fillMaxWidth()
                        ) {
                            TabletCenteredHeroInfo(
                                song = song,
                                audioSpecsFlow = audioSpecsFlow,
                                audioOutputStateFlow = audioOutputStateFlow,
                                isSheetActive = isSheetActive,
                                palette = palette,
                                marqueeIterations = marqueeIterations,
                                titleFontSp = if (isCompactPortrait) 22f else 26f,
                                artistFontSp = if (isCompactPortrait) 14.5f else 16.5f,
                                isCompactHeight = isCompactPortrait,
                                showTrackBadges = showTrackBadges,
                                onPathBadgeClick = onPathBadgeClick,
                                onMetaClick = onOpenSongAlbum
                            )
                        }
                    }
                },
                lowerControls = {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            modifier = Modifier
                                .widthIn(max = maxContentWidth)
                                .fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            NowPlayingSeekbar(
                                songId = song.id,
                                instanceId = song.instanceId,
                                progressFlow = progressFlow,
                                currentPositionMsFlow = currentPositionMsFlow,
                                durationMs = song.duration,
                                isActive = isSheetActive,
                                isPlaying = isPlaying,
                                seekbarStyle = nowPlayingSeekbarStyle,
                                formattedDuration = song.formattedDuration,
                                palette = palette,
                                onProgressChange = onProgressChange,
                                isCompact = isCompactPortrait
                            )

                            NowPlayingTransportControls(
                                isPlaying = isPlaying,
                                isShuffle = isShuffle,
                                repeatMode = repeatMode,
                                palette = palette,
                                onToggleShuffle = onToggleShuffle,
                                onPrevious = onPrevious,
                                onTogglePlay = onTogglePlay,
                                onStopAndReset = onStopAndReset,
                                onNext = onNext,
                                onToggleRepeat = onToggleRepeat,
                                isCompact = isCompactPortrait
                            )

                            NowPlayingUtilityButtons(
                                isLiked = isLiked,
                                showLyrics = showLyrics,
                                showQueueSheet = showQueue,
                                sleepTimerMinutes = 0,
                                sleepTimerRemainingSecFlow = sleepTimerRemainingSecFlow,
                                isSheetActive = isSheetActive,
                                palette = palette,
                                onToggleLyrics = onToggleLyrics,
                                onToggleLike = onToggleLike,
                                onShowSleepTimer = onShowSleepTimer,
                                onShowQueue = onToggleQueue,
                                isCompact = isCompactPortrait,
                                showModeLabels = true,
                                sleepTimerMinutesFlow = sleepTimerMinutesFlow,
                            )
                        }
                    }
                }
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = horizontalPad)
                    .padding(top = 4.dp, bottom = if (isCompactPortrait) 10.dp else 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Persistent Top Bar
                NowPlayingTopBar(
                    albumTitle = localizedAlbumName(song.album),
                    marqueeIterations = marqueeIterations,
                    palette = topBarPalette,
                    onDismissRequest = onDismissRequest,
                    onMoreClick = onMoreClick,
                    compact = isCompactPortrait
                )

                // Shared Center Swap Slot: Framed Rounded Cover ↔ Synced Lyrics ↔ Inline Queue
                Box(
                    modifier = Modifier
                        .widthIn(max = maxContentWidth)
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(vertical = if (isCompactPortrait) 8.dp else 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    TabletPortraitCoverSlot(
                        song = song,
                        isPlaying = isPlaying,
                        isModernStyle = false,
                        isFocused = activeSlot == TabletStageMode.FOCUS,
                        progressState = coverProgressState,
                        palette = palette,
                        modifier = Modifier.fillMaxSize()
                    )

                    TabletPortraitOverlayPanels(
                        song = song,
                        currentPositionMsFlow = currentPositionMsFlow,
                        isPlaying = isPlaying,
                        queue = queue,
                        queueSource = queueSource,
                        isShuffle = isShuffle,
                        isModernStyle = false,
                        isLightAmbientBg = isLightAmbientBg,
                        isCompactPortrait = isCompactPortrait,
                        isSheetActive = isSheetActive,
                        activeSlot = activeSlot,
                        hasOpenedLyrics = hasOpenedLyrics,
                        hasOpenedQueue = hasOpenedQueue,
                        isLyricsVisible = isLyricsVisible,
                        isQueueVisible = isQueueVisible,
                        lyricsProgressState = lyricsProgressState,
                        queueProgressState = queueProgressState,
                        lyricsFontSize = lyricsFontSize,
                        lyricsAlignment = lyricsAlignment,
                        lyricsAutoScroll = lyricsAutoScroll,
                        lyricsDelayConfig = lyricsDelayConfig,
                        songLyricsDelayMs = songLyricsDelayMs,
                        lyricsFetchOptions = lyricsFetchOptions,
                        lyricsCacheVersion = lyricsCacheVersion,
                        palette = palette,
                        queuePalette = portraitQueuePalette,
                        lyricsPrimaryColor = lyricsPrimaryColor,
                        lyricsSecondaryColor = lyricsSecondaryColor,
                        lyricsEdgeFadeTopColor = lyricsEdgeFadeTopColor,
                        lyricsEdgeFadeBottomColor = lyricsEdgeFadeBottomColor,
                        lyricsBackState = lyricsBackState,
                        queueBackState = queueBackState,
                        viewModel = viewModel,
                        onSeekToMs = onSeekToMs,
                        onLyricsCacheUpdated = onLyricsCacheUpdated,
                        onSongLyricsDelayChange = onSongLyricsDelayChange,
                        onSelectSongFromQueue = onSelectSongFromQueue,
                        onReorderQueue = onReorderQueue,
                        onRemoveFromQueue = onRemoveFromQueue,
                    )
                }

                // Full Persistent Bottom Control HUD
                Column(
                    modifier = Modifier
                        .widthIn(max = maxContentWidth)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    TabletCenteredHeroInfo(
                        song = song,
                        audioSpecsFlow = audioSpecsFlow,
                        audioOutputStateFlow = audioOutputStateFlow,
                        isSheetActive = isSheetActive,
                        palette = palette,
                        marqueeIterations = marqueeIterations,
                        titleFontSp = if (isCompactPortrait) 22f else 26f,
                        artistFontSp = if (isCompactPortrait) 14.5f else 16.5f,
                        isCompactHeight = isCompactPortrait,
                        showTrackBadges = showTrackBadges,
                        onPathBadgeClick = onPathBadgeClick,
                        onMetaClick = onOpenSongAlbum
                    )

                    NowPlayingSeekbar(
                        songId = song.id,
                        instanceId = song.instanceId,
                        progressFlow = progressFlow,
                        currentPositionMsFlow = currentPositionMsFlow,
                        durationMs = song.duration,
                        isActive = isSheetActive,
                        isPlaying = isPlaying,
                        seekbarStyle = nowPlayingSeekbarStyle,
                        formattedDuration = song.formattedDuration,
                        palette = palette,
                        onProgressChange = onProgressChange,
                        isCompact = isCompactPortrait
                    )

                    NowPlayingTransportControls(
                        isPlaying = isPlaying,
                        isShuffle = isShuffle,
                        repeatMode = repeatMode,
                        palette = palette,
                        onToggleShuffle = onToggleShuffle,
                        onPrevious = onPrevious,
                        onTogglePlay = onTogglePlay,
                        onStopAndReset = onStopAndReset,
                        onNext = onNext,
                        onToggleRepeat = onToggleRepeat,
                        isCompact = isCompactPortrait
                    )

                    NowPlayingUtilityButtons(
                        isLiked = isLiked,
                        showLyrics = showLyrics,
                        showQueueSheet = showQueue,
                        sleepTimerMinutes = 0,
                        sleepTimerRemainingSecFlow = sleepTimerRemainingSecFlow,
                        isSheetActive = isSheetActive,
                        palette = palette,
                        onToggleLyrics = onToggleLyrics,
                        onToggleLike = onToggleLike,
                        onShowSleepTimer = onShowSleepTimer,
                        onShowQueue = onToggleQueue,
                        isCompact = isCompactPortrait,
                        showModeLabels = true,
                        sleepTimerMinutesFlow = sleepTimerMinutesFlow,
                    )
                }
            }
        }
    }
}

// ═══ GPU Keep-Alive Center Slot Helpers ═══

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TabletPortraitCoverSlot(
    song: Song,
    isPlaying: Boolean,
    isModernStyle: Boolean,
    isFocused: Boolean,
    progressState: State<Float>,
    palette: NowPlayingPalette,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .zIndex(if (isFocused) 1f else 0f)
            .focusProperties { canFocus = isFocused }
            .semantics { if (!isFocused && progressState.value <= SLOT_VISIBILITY_EPSILON) invisibleToUser() }
            .graphicsLayer {
                val p = progressState.value.coerceIn(0f, 1f)
                alpha = p
                translationX = if (p <= SLOT_VISIBILITY_EPSILON) OFFSCREEN_SLOT_TRANSLATION_PX else 0f
            },
        contentAlignment = Alignment.Center
    ) {
        TabletFramedCoverCard(
            song = song,
            isPlaying = isPlaying,
            size = null,
            cornerRadius = 20.dp,
            isModernStyle = isModernStyle,
            palette = palette
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TabletPortraitOverlayPanels(
    song: Song,
    currentPositionMsFlow: StateFlow<Long>,
    isPlaying: Boolean,
    queue: List<Song>,
    queueSource: String,
    isShuffle: Boolean,
    isModernStyle: Boolean,
    isLightAmbientBg: Boolean,
    isCompactPortrait: Boolean,
    isSheetActive: Boolean,
    activeSlot: TabletStageMode,
    hasOpenedLyrics: Boolean,
    hasOpenedQueue: Boolean,
    isLyricsVisible: Boolean,
    isQueueVisible: Boolean,
    lyricsProgressState: State<Float>,
    queueProgressState: State<Float>,
    lyricsFontSize: String,
    lyricsAlignment: String,
    lyricsAutoScroll: Boolean,
    lyricsDelayConfig: LyricsDelayConfig?,
    songLyricsDelayMs: Int,
    lyricsFetchOptions: LyricsFetchOptions,
    lyricsCacheVersion: Int,
    palette: NowPlayingPalette,
    queuePalette: NowPlayingPalette,
    lyricsPrimaryColor: Color,
    lyricsSecondaryColor: Color,
    lyricsEdgeFadeTopColor: Color?,
    lyricsEdgeFadeBottomColor: Color?,
    lyricsBackState: PredictiveBackState,
    queueBackState: PredictiveBackState,
    viewModel: MusicViewModel?,
    onSeekToMs: (Long) -> Unit,
    onLyricsCacheUpdated: () -> Unit,
    onSongLyricsDelayChange: ((Int) -> Unit)?,
    onSelectSongFromQueue: (Song) -> Unit,
    onReorderQueue: (Int, Int) -> Unit,
    onRemoveFromQueue: (Song) -> Unit,
) {
    if (hasOpenedLyrics) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(if (activeSlot == TabletStageMode.LYRICS) 1f else 0f)
                .focusProperties { canFocus = activeSlot == TabletStageMode.LYRICS }
                .semantics { if (!isLyricsVisible) invisibleToUser() }
                .graphicsLayer {
                    val p = lyricsProgressState.value.coerceIn(0f, 1f)
                    alpha = p
                    translationY = if (p <= SLOT_VISIBILITY_EPSILON) OFFSCREEN_SLOT_TRANSLATION_PX else 0f
                }
        ) {
            NowPlayingLyricsPanel(
                song = song,
                currentPositionMsFlow = currentPositionMsFlow,
                isActive = isSheetActive && isLyricsVisible,
                isPlaying = isPlaying,
                isCompact = isCompactPortrait,
                isTabletExpanded = !isCompactPortrait,
                onSeekToMs = onSeekToMs,
                fontSizeMode = lyricsFontSize,
                alignmentMode = lyricsAlignment,
                autoScrollEnabled = lyricsAutoScroll,
                delayConfig = lyricsDelayConfig,
                songSyncDelayMs = songLyricsDelayMs,
                onSongSyncDelayChange = onSongLyricsDelayChange,
                fetchOptions = lyricsFetchOptions,
                lyricsCacheVersion = lyricsCacheVersion,
                onLyricsCacheUpdated = onLyricsCacheUpdated,
                primaryContentColor = lyricsPrimaryColor,
                secondaryContentColor = lyricsSecondaryColor,
                accentColor = palette.accentColor,
                chipContainerColor = palette.chipContainerColor,
                chipContentColor = palette.chipContentColor,
                edgeFadeTopColor = lyricsEdgeFadeTopColor,
                edgeFadeBottomColor = lyricsEdgeFadeBottomColor,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp)
                    .predictiveBackInline(lyricsBackState)
            )
        }
    }

    if (hasOpenedQueue) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(if (activeSlot == TabletStageMode.QUEUE) 1f else 0f)
                .focusProperties { canFocus = activeSlot == TabletStageMode.QUEUE }
                .semantics { if (!isQueueVisible) invisibleToUser() }
                .graphicsLayer {
                    val p = queueProgressState.value.coerceIn(0f, 1f)
                    alpha = p
                    translationY = if (p <= SLOT_VISIBILITY_EPSILON) OFFSCREEN_SLOT_TRANSLATION_PX else 0f
                }
        ) {
            TabletInlineQueuePanel(
                song = song,
                isPlaying = isPlaying,
                queue = queue,
                queueSource = queueSource,
                isActive = isSheetActive && isQueueVisible,
                isShuffle = isShuffle,
                isModernStyle = isModernStyle,
                isLightAmbientBg = isLightAmbientBg,
                palette = queuePalette,
                viewModel = viewModel,
                bottomExtraPadding = 12.dp,
                onSelectSongFromQueue = onSelectSongFromQueue,
                onReorderQueue = onReorderQueue,
                onRemoveFromQueue = onRemoveFromQueue,
                borderless = true,
                modifier = Modifier
                    .fillMaxSize()
                    .predictiveBackInline(queueBackState)
            )
        }
    }
}
