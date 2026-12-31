/** NowPlayingSheet — Full-screen playback controller, vertical dismiss gesture, and adaptive layout coordinator. */
package com.quandot.musicplayer.feature.nowplaying.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtCacheVersion
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtManager
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.core.designsystem.components.SongActionBottomSheet
import com.quandot.musicplayer.core.designsystem.components.SongInfoDialog
import com.quandot.musicplayer.feature.nowplaying.ui.components.SleepTimerClockDialog

import com.quandot.musicplayer.core.designsystem.theme.LocalAmoledMode
import com.quandot.musicplayer.core.designsystem.theme.LocalAppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalIsDarkTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalIsMotionTransitioning
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.LocalUiRenderCapabilities
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.MotionConfig
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberDeviceCornerShape
import com.quandot.musicplayer.core.designsystem.theme.rememberPredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.core.model.NowPlayingStyle
import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
internal const val DISMISS_THRESHOLD_DP = 110

private const val DRAG_DAMPING_FACTOR = 0.9f
private const val DRAG_SETTLE_EPSILON_PX = 0.5f
private const val BACK_STATE_RESET_DELAY_MS = 240L
private const val FLING_VELOCITY_THRESHOLD_DP = 1100
private const val MIN_FLING_DISTANCE_DP = 36

internal val NO_OP_SONG_ACTION: (Song) -> Unit = { _ -> }

// ═══ State & Action Bundles ═══

internal data class NowPlayingPlaybackInput(
    val song: Song,
    val isPlaying: Boolean,
    val isLiked: Boolean,
    val isShuffle: Boolean,
    val repeatMode: Int,
    val queue: List<Song>,
    val queueSource: String,
    val progressFlow: StateFlow<Float>,
    val currentPositionMsFlow: StateFlow<Long>,
    val audioSpecsFlow: StateFlow<String>?,
    val sleepTimerMinutesFlow: StateFlow<Int>?,
    val sleepTimerRemainingSecFlow: StateFlow<Long>?,
)

@Stable
internal data class NowPlayingActions(
    val onProgressChange: (Float) -> Unit,
    val onSeekToMs: (Long) -> Unit,
    val onTogglePlay: () -> Unit,
    val onStopAndReset: () -> Unit,
    val onPrevious: () -> Unit,
    val onNext: () -> Unit,
    val onToggleLike: () -> Unit,
    val onToggleShuffle: () -> Unit,
    val onToggleRepeat: () -> Unit,
    val onSelectSongFromQueue: (Song) -> Unit,
    val onReorderQueue: (Int, Int) -> Unit,
    val onRemoveFromQueue: (Song) -> Unit,
    val onToggleLyrics: () -> Unit,
    val onToggleQueue: () -> Unit,
    val onQueueDraggingChanged: (Boolean) -> Unit,
    val onShowSleepTimer: (() -> Unit)?,
    val onMoreClick: (() -> Unit)?,
    val onPathBadgeClick: () -> Unit,
    val onDismissRequest: () -> Unit,
)

@Stable
private class VerticalDismissState {
    val dragOffsetY = Animatable(0f)
    val liveOffsetY = mutableFloatStateOf(Float.NaN)
    var snapBackJob: Job? = null
    var isQueueReordering: Boolean = false

    val isDraggingOrSettling: Boolean
        get() = dragOffsetY.isRunning || liveOffsetY.floatValue.isFinite()

    fun currentOffsetPx(): Float {
        val live = liveOffsetY.floatValue
        return if (live.isFinite()) live else dragOffsetY.value
    }

    fun cancelSnapBack() {
        snapBackJob?.cancel()
        snapBackJob = null
    }

    suspend fun resetImmediately(onFractionChanged: (Float) -> Unit) {
        cancelSnapBack()
        liveOffsetY.floatValue = Float.NaN
        if (dragOffsetY.value != 0f) {
            dragOffsetY.snapTo(0f)
        }
        onFractionChanged(0f)
    }
}

// ═══ Pure Helpers ═══

/** Returns true only when [isSheetOpen] and [isSheetActive] are both false so closing animations and overlays keep UI state intact. */
internal fun shouldResetSheetUiState(
    isSheetOpen: Boolean,
    isSheetActive: Boolean,
): Boolean = !isSheetOpen && !isSheetActive

/** Returns true while the sheet is logically open or still animating closed. */
internal fun shouldRetainSheetState(
    isSheetOpen: Boolean,
    isSheetActive: Boolean,
): Boolean = isSheetOpen || isSheetActive

/**
 * Resolves the active track index in [queue], preferring [Song.instanceId] for duplicate tracks
 * and falling back to [Song.id].
 */
internal inline fun resolveQueueIndexById(
    size: Int,
    idAt: (Int) -> Long,
    instanceIdAt: (Int) -> Long,
    songId: Long,
    songInstanceId: Long,
): Int {
    if (songInstanceId > 0L) {
        for (index in 0 until size) {
            if (instanceIdAt(index) == songInstanceId) return index
        }
    }
    for (index in 0 until size) {
        if (idAt(index) == songId) return index
    }
    return -1
}

internal fun resolveQueueIndex(queue: List<Song>, song: Song): Int = resolveQueueIndexById(
    size = queue.size,
    idAt = { queue[it].id },
    instanceIdAt = { queue[it].instanceId },
    songId = song.id,
    songInstanceId = song.instanceId,
)

/**
 * Enables infinite marquee scrolling only when the sheet is active, foregrounded, and not mid-flyout.
 */
internal fun resolveNowPlayingMarqueeIterations(
    isActive: Boolean,
    isUiForeground: Boolean,
    isMotionTransitioning: Boolean,
): Int = if (isActive && isUiForeground && !isMotionTransitioning) Int.MAX_VALUE else 0

/**
 * Normalizes vertical drag offset into `[0f, 1f]` dismiss progress against the real viewport height,
 * falling back cleanly to `dismissThresholdPx * 2.5f` when layout height is not yet bounded.
 */
internal fun computeDragDismissFraction(
    offsetPx: Float,
    viewportHeightPx: Float,
    dismissThresholdPx: Float,
): Float {
    if (!offsetPx.isFinite() || (offsetPx <= 0f)) return 0f
    val span = if (viewportHeightPx.isFinite() && (viewportHeightPx > 1f)) {
        viewportHeightPx * 0.65f
    } else {
        dismissThresholdPx * 2.5f
    }
    if (span <= 1f) return 0f
    return (offsetPx / span).coerceIn(0f, 1f)
}

internal fun computeDragHandoffProgress(
    dragOffsetPx: Float,
    viewportHeightPx: Float,
): Float {
    if (!dragOffsetPx.isFinite() || (dragOffsetPx <= 0f) || !viewportHeightPx.isFinite() || (viewportHeightPx <= 1f)) {
        return 1f
    }
    return (1f - (dragOffsetPx / viewportHeightPx)).coerceIn(0f, 1f)
}

internal fun computeDragHandoffVelocity(
    velocityYPx: Float,
    viewportHeightPx: Float,
): Float {
    if (!velocityYPx.isFinite() || !viewportHeightPx.isFinite() || (viewportHeightPx <= 1f) || (velocityYPx <= 0f)) {
        return 0f
    }
    return -(velocityYPx / viewportHeightPx)
}

// ═══ Public Composable ═══

@Suppress("DestructuringDeclarationWithTooManyEntries")
@Composable
fun NowPlayingSheet(
    song: Song,
    isPlaying: Boolean,
    progressFlow: StateFlow<Float>,
    currentPositionMsFlow: StateFlow<Long>,
    isLiked: Boolean,
    isShuffle: Boolean,
    repeatMode: Int,
    queue: List<Song>,
    onProgressChange: (Float) -> Unit,
    onTogglePlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleRepeat: () -> Unit,
    onSelectSongFromQueue: (Song) -> Unit,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    onStopAndReset: () -> Unit = {},
    onReorderQueue: (Int, Int) -> Unit = { _, _ -> },
    onRemoveFromQueue: (Song) -> Unit = NO_OP_SONG_ACTION,
    onDragDismissFractionChanged: (Float) -> Unit = {},
    onDragDismissHandoff: (Float, Float) -> Unit = { _, _ -> },
    queueSource: String = "",
    audioSpecsFlow: StateFlow<String>? = null,
    viewModel: MusicViewModel? = null,
    onNavigateToAlbum: ((Long) -> Unit)? = null,
    onNavigateToArtist: ((String) -> Unit)? = null,
    onNavigateToUsbDacStats: (() -> Unit)? = null,
    onSystemBarsDarkOverrideChanged: (Boolean?, Boolean?) -> Unit = { _, _ -> },
    isSheetActive: Boolean = true,
    isSheetOpen: Boolean = isSheetActive,
    isSheetSettled: Boolean = isSheetActive,
    backEnabled: Boolean = isSheetOpen,
    sharedColorBridge: NowPlayingSharedColorBridge? = null,
) {
    ProvideNoRipple {
        val resolvedQueueSource = queueSource.ifBlank { stringResource(R.string.queue_source_default) }
        val (_, _, isLandscape, _, isCompactHeight, isTabletMode) = rememberAdaptiveLayoutInfo()

        var showQueueSheet by rememberSaveable { mutableStateOf(false) }
        var showLyrics by rememberSaveable { mutableStateOf(false) }
        var hasOpenedLyrics by remember { mutableStateOf(showLyrics) }
        var hasOpenedQueue by remember { mutableStateOf(showQueueSheet) }
        var showSleepTimerDialog by rememberSaveable { mutableStateOf(false) }
        var actionSheetSongId by rememberSaveable { mutableStateOf<Long?>(null) }
        var infoDialogSongId by rememberSaveable { mutableStateOf<Long?>(null) }

        val actionSheetSong = remember(actionSheetSongId, song, queue, viewModel) {
            resolveSongById(actionSheetSongId, song, queue, viewModel)
        }
        val infoDialogSong = remember(infoDialogSongId, song, queue, viewModel) {
            resolveSongById(infoDialogSongId, song, queue, viewModel)
        }

        val lyricsBackState = rememberPredictiveBackState()
        val queueBackState = rememberPredictiveBackState()
        val dismissState = remember { VerticalDismissState() }
        val coverBoundsTracker = remember { CoverBoundsTracker() }
        val dragScope = rememberCoroutineScope()

        val links = rememberNowPlayingLinksState(
            song = song,
            isSheetActive = isSheetActive,
            isSheetSettled = isSheetSettled,
            viewModel = viewModel,
            onNavigateToAlbum = onNavigateToAlbum,
        )
        val prefs = links.prefs
        val isModernStyle = prefs.style == NowPlayingStyle.MODERN
        val isAudioFluidActive = isLandscape && prefs.audioReactiveBackground

        val retainSheetState = shouldRetainSheetState(
            isSheetOpen = isSheetOpen,
            isSheetActive = isSheetActive,
        )
        var userOverrodeLandscapeLyrics by rememberSaveable(song.id, prefs.lyricsAutoOpenLandscape, retainSheetState) {
            mutableStateOf(false)
        }

        val latestOnDragFractionChanged by rememberUpdatedState(onDragDismissFractionChanged)
        LaunchedEffect(isSheetOpen, isSheetActive) {
            if (shouldResetSheetUiState(isSheetOpen = isSheetOpen, isSheetActive = isSheetActive)) {
                dismissState.isQueueReordering = false
                dismissState.resetImmediately(latestOnDragFractionChanged)
                showQueueSheet = false
                showLyrics = false
                hasOpenedLyrics = false
                hasOpenedQueue = false
                showSleepTimerDialog = false
                actionSheetSongId = null
                infoDialogSongId = null
                lyricsBackState.reset()
                queueBackState.reset()
            } else if (!isSheetActive) {
                dismissState.isQueueReordering = false
                dismissState.resetImmediately(latestOnDragFractionChanged)
            } else if (!isSheetOpen) {
                dismissState.cancelSnapBack()
            } else if (dismissState.currentOffsetPx() > 0f) {
                dismissState.resetImmediately(latestOnDragFractionChanged)
            }
        }

        LaunchedEffect(showLyrics) {
            if (showLyrics) {
                hasOpenedLyrics = true
                lyricsBackState.reset()
            } else {
                delay(BACK_STATE_RESET_DELAY_MS.milliseconds)
                lyricsBackState.reset()
            }
        }

        LaunchedEffect(showQueueSheet) {
            if (showQueueSheet) {
                hasOpenedQueue = true
                queueBackState.reset()
            } else {
                dismissState.isQueueReordering = false
                delay(BACK_STATE_RESET_DELAY_MS.milliseconds)
                queueBackState.reset()
            }
        }

        val appContext = LocalContext.current.applicationContext
        val artManager = LocalAlbumArtManager.current ?: remember(appContext) { AlbumArtManager.getInstance(appContext) }
        val hoistedArtCacheVersion = LocalAlbumArtCacheVersion.current
        val artCacheVersion = hoistedArtCacheVersion?.value
            ?: artManager.cacheVersion.collectWhenActive(isSheetActive).value

        NowPlayingLyricsWarmupEffect(
            isSheetActive = isSheetActive,
            isSheetOpen = isSheetOpen,
            isSheetSettled = isSheetSettled,
            isLandscape = isLandscape,
            lyricsAutoOpenLandscape = prefs.lyricsAutoOpenLandscape,
            song = song,
            lyricsFetchOptions = links.lyricsFetchOptions,
            lyricsCacheVersion = prefs.lyricsCacheVersion,
            userOverrodeLandscapeLyrics = userOverrodeLandscapeLyrics,
            showQueueSheet = showQueueSheet,
            showLyrics = showLyrics,
            appContext = appContext,
            onSetShowLyrics = { open ->
                if (open) hasOpenedLyrics = true
                showLyrics = open
            },
        )

        val motionConfigState = LocalMotionConfig.current
        val animationsEnabled = motionConfigState.value.animationsEnabled
        val renderCaps = LocalUiRenderCapabilities.current
        val isDarkTheme = LocalIsDarkTheme.current
        val amoledMode = LocalAmoledMode.current
        val colorTheme = LocalAppColorTheme.current
        val isUiForeground = LocalIsUiForeground.current.value
        val isMotionTransitioning = LocalIsMotionTransitioning.current.value
        val marqueeIterations = resolveNowPlayingMarqueeIterations(
            isActive = isSheetActive,
            isUiForeground = isUiForeground,
            isMotionTransitioning = isMotionTransitioning,
        )

        val slotState = rememberPortraitSlotTransitionState(
            isLandscape = isLandscape,
            showLyrics = showLyrics,
            showQueueSheet = showQueueSheet,
            animationsEnabled = animationsEnabled,
            hasOpenedLyrics = hasOpenedLyrics,
            hasOpenedQueue = hasOpenedQueue,
        )

        val colorScheme = MaterialTheme.colorScheme
        val isScreenVisible = LocalScreenVisible.current
        val visuals = rememberNowPlayingVisualState(
            song = song,
            isSheetActive = isSheetActive,
            retainVisualState = retainSheetState,
            isModernStyle = isModernStyle,
            isAudioFluidActive = isAudioFluidActive,
            isLandscape = isLandscape,
            isDarkTheme = isDarkTheme,
            amoledMode = amoledMode,
            animationsEnabled = animationsEnabled,
            isScreenVisible = isScreenVisible,
            isMotionTransitioning = isMotionTransitioning,
            colorTheme = colorTheme,
            artCacheVersion = artCacheVersion,
            artManager = artManager,
            coverBoundsTracker = coverBoundsTracker,
            colorScheme = colorScheme,
            renderCaps = renderCaps,
            onSystemBarsDarkOverrideChanged = onSystemBarsDarkOverrideChanged,
        )

        LaunchedEffect(isSheetActive, visuals.miniThemeKey, visuals.miniPlayerColors, sharedColorBridge) {
            val miniColors = visuals.miniPlayerColors ?: return@LaunchedEffect
            if (!isSheetActive || visuals.miniThemeKey.isEmpty()) return@LaunchedEffect
            sharedColorBridge?.publishIfChanged(
                NowPlayingSharedMiniThemeSnapshot(
                    configKey = visuals.miniThemeKey,
                    miniColors = miniColors,
                ),
            )
        }

        NowPlayingNeighborPrefetchEffect(
            isSheetActive = isSheetActive,
            isSheetSettled = isSheetSettled,
            isModernStyle = isModernStyle,
            isAudioFluidActive = isAudioFluidActive,
            isLandscape = isLandscape,
            isLowRamDevice = renderCaps.isLowRamDevice,
            colorTheme = colorTheme,
            song = song,
            isShuffle = isShuffle,
            queue = queue,
            repeatMode = repeatMode,
            artCacheVersion = artCacheVersion,
            artManager = artManager,
            coverBoundsTracker = coverBoundsTracker,
            isDraggingOrSettling = { dismissState.isDraggingOrSettling },
        )

        val density = LocalDensity.current
        val dismissThresholdPx = remember(density) { with(density) { DISMISS_THRESHOLD_DP.dp.toPx() } }
        val screenCornerShape = rememberDeviceCornerShape()

        val playbackInput = remember(
            song,
            isPlaying,
            isLiked,
            isShuffle,
            repeatMode,
            queue,
            resolvedQueueSource,
            progressFlow,
            currentPositionMsFlow,
            audioSpecsFlow,
            viewModel,
        ) {
            NowPlayingPlaybackInput(
                song = song,
                isPlaying = isPlaying,
                isLiked = isLiked,
                isShuffle = isShuffle,
                repeatMode = repeatMode,
                queue = queue,
                queueSource = resolvedQueueSource,
                progressFlow = progressFlow,
                currentPositionMsFlow = currentPositionMsFlow,
                audioSpecsFlow = audioSpecsFlow,
                sleepTimerMinutesFlow = viewModel?.sleepTimerMinutes,
                sleepTimerRemainingSecFlow = viewModel?.sleepTimerRemainingSec,
            )
        }

        val latestSong by rememberUpdatedState(song)
        val latestOnProgressChange by rememberUpdatedState(onProgressChange)
        val onSeekToMs = remember(viewModel) {
            { targetMs: Long ->
                if (viewModel != null) {
                    viewModel.seekToPositionMs(targetMs)
                } else {
                    val dur = latestSong.duration
                    if (dur > 0L) {
                        latestOnProgressChange((targetMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f))
                    }
                }
            }
        }
        val onToggleLyrics = remember(isLandscape) {
            {
                val next = !showLyrics
                if (next) {
                    hasOpenedLyrics = true
                    showQueueSheet = false
                }
                showLyrics = next
                if (isLandscape) userOverrodeLandscapeLyrics = true
            }
        }
        val onToggleQueue = remember(isLandscape) {
            {
                val next = !showQueueSheet
                if (next) {
                    hasOpenedQueue = true
                    showLyrics = false
                    if (isLandscape) userOverrodeLandscapeLyrics = true
                }
                showQueueSheet = next
            }
        }
        val onQueueDraggingChanged = remember(dismissState) {
            { dragging: Boolean -> dismissState.isQueueReordering = dragging }
        }
        val onShowSleepTimer: (() -> Unit)? = remember(viewModel) {
            viewModel?.let { { showSleepTimerDialog = true } }
        }
        val onMoreClick: (() -> Unit)? = remember(viewModel, song.id) {
            viewModel?.let { { actionSheetSongId = song.id } }
        }
        val onPathBadgeClick = remember(onNavigateToUsbDacStats) {
            { onNavigateToUsbDacStats?.invoke() ?: Unit }
        }

        val actions = NowPlayingActions(
            onProgressChange = onProgressChange,
            onSeekToMs = onSeekToMs,
            onTogglePlay = onTogglePlay,
            onStopAndReset = onStopAndReset,
            onPrevious = onPrevious,
            onNext = onNext,
            onToggleLike = onToggleLike,
            onToggleShuffle = onToggleShuffle,
            onToggleRepeat = onToggleRepeat,
            onSelectSongFromQueue = onSelectSongFromQueue,
            onReorderQueue = onReorderQueue,
            onRemoveFromQueue = onRemoveFromQueue,
            onToggleLyrics = onToggleLyrics,
            onToggleQueue = onToggleQueue,
            onQueueDraggingChanged = onQueueDraggingChanged,
            onShowSleepTimer = onShowSleepTimer,
            onMoreClick = onMoreClick,
            onPathBadgeClick = onPathBadgeClick,
            onDismissRequest = onDismissRequest,
        )

        val safeInsets = systemSafeInsets()
        val needsPortraitCoverMeasurement = !isLandscape && isModernStyle
        val activeSheetColorScheme = visuals.modalColorScheme ?: colorScheme
        val classicSurfaceColor = if (amoledMode) {
            activeSheetColorScheme.surface
        } else {
            activeSheetColorScheme.secondaryContainer
        }

        MaterialTheme(
            colorScheme = activeSheetColorScheme,
            typography = MaterialTheme.typography,
            shapes = MaterialTheme.shapes,
        ) {
            Box(modifier = modifier.fillMaxSize()) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .nowPlayingVerticalDismiss(
                            dismissThresholdPx = dismissThresholdPx,
                            dismissState = dismissState,
                            dragScope = dragScope,
                            motionConfigState = motionConfigState,
                            isDragLocked = { showQueueSheet && dismissState.isQueueReordering },
                            onDragDismissFractionChanged = onDragDismissFractionChanged,
                            onDragDismissHandoff = onDragDismissHandoff,
                            onDismissRequest = onDismissRequest,
                        )
                        .graphicsLayer {
                            val resolvedY = dismissState.currentOffsetPx()
                            translationY = resolvedY
                            if (resolvedY > DRAG_SETTLE_EPSILON_PX) {
                                shape = screenCornerShape
                                clip = true
                            } else {
                                clip = false
                            }
                        },
                    color = when {
                        isAudioFluidActive -> visuals.extractedFluidPalette?.let { Color(it.bgArgb) }
                            ?: activeSheetColorScheme.surface
                        isModernStyle -> visuals.edgePalette?.let { Color(it.unifiedArgb) }
                            ?: activeSheetColorScheme.surface
                        else -> classicSurfaceColor
                    },
                ) {
                    NowPlayingBackdrop(
                        isModernStyle = isModernStyle,
                        isAudioFluidActive = isAudioFluidActive,
                        isLandscape = isLandscape,
                        isSheetActive = isSheetActive,
                        retainBackdrop = retainSheetState,
                        isSheetSettled = isSheetSettled,
                        isMotionTransitioning = isMotionTransitioning,
                        isPlaying = isPlaying,
                        animationsEnabled = animationsEnabled,
                        needsPortraitCoverMeasurement = needsPortraitCoverMeasurement,
                        edgePalette = visuals.edgePalette,
                        extractedFluidPalette = visuals.extractedFluidPalette,
                        colorScheme = activeSheetColorScheme,
                        coverBoundsTracker = coverBoundsTracker,
                        bakedPortraitBackdrop = visuals.bakedPortraitBackdrop,
                        lyricsBackdropProgressState = slotState.lyricsBackdropProgressState,
                        fromEdgePalette = visuals.fromEdgePalette,
                        fromBakedPortraitBackdrop = visuals.fromBakedPortraitBackdrop,
                        transitionProgressState = visuals.fadeProgressState,
                        isCrossfading = visuals.isVisualCrossfading,
                    ) {
                        if (isLandscape || isTabletMode) {
                            NowPlayingAdaptiveHost(
                                isLandscape = isLandscape,
                                isTabletMode = isTabletMode,
                                input = playbackInput,
                                actions = actions,
                                links = links,
                                visuals = visuals,
                                isModernStyle = isModernStyle,
                                isAudioFluidActive = isAudioFluidActive,
                                isSheetOpen = isSheetOpen,
                                showLyrics = showLyrics,
                                showQueueSheet = showQueueSheet,
                                marqueeIterations = marqueeIterations,
                                isSheetActive = isSheetActive,
                                colorScheme = activeSheetColorScheme,
                                coverBoundsTracker = coverBoundsTracker,
                                lyricsBackState = lyricsBackState,
                                queueBackState = queueBackState,
                                viewModel = viewModel,
                            )
                        } else {
                            NowPlayingPortraitContent(
                                input = playbackInput,
                                actions = actions,
                                links = links,
                                visuals = visuals,
                                slotState = slotState,
                                isCompactHeight = isCompactHeight,
                                isModernStyle = isModernStyle,
                                isSheetActive = isSheetActive,
                                showLyrics = showLyrics,
                                showQueueSheet = showQueueSheet,
                                hasOpenedLyrics = hasOpenedLyrics,
                                hasOpenedQueue = hasOpenedQueue,
                                needsPortraitCoverMeasurement = needsPortraitCoverMeasurement,
                                coverBoundsTracker = coverBoundsTracker,
                                safeInsets = safeInsets,
                                colorScheme = activeSheetColorScheme,
                                marqueeIterations = marqueeIterations,
                                lyricsBackState = lyricsBackState,
                                queueBackState = queueBackState,
                                viewModel = viewModel,
                            )
                        }
                    }
                }

                NowPlayingBackAndModals(
                    isSheetOpen = isSheetOpen,
                    backEnabled = backEnabled,
                    showLyrics = showLyrics,
                    showQueueSheet = showQueueSheet,
                    showSleepTimerDialog = showSleepTimerDialog,
                    actionSheetSong = actionSheetSong,
                    infoDialogSong = infoDialogSong,
                    lyricsBackState = lyricsBackState,
                    queueBackState = queueBackState,
                    viewModel = viewModel,
                    onCloseLyrics = {
                        showLyrics = false
                        if (isLandscape) userOverrodeLandscapeLyrics = true
                    },
                    onCloseQueue = { showQueueSheet = false },
                    onDismissSleepTimer = { showSleepTimerDialog = false },
                    onDismissActionSheet = { actionSheetSongId = null },
                    onShowSongInfo = { infoDialogSongId = it.id },
                    onDismissSongInfo = { infoDialogSongId = null },
                    onDismissRequest = onDismissRequest,
                    onNavigateToAlbum = onNavigateToAlbum,
                    onNavigateToArtist = onNavigateToArtist,
                )
            }
        }
    }
}

// ═══ Sub-components & Gestures ═══

@Composable
private fun Modifier.nowPlayingVerticalDismiss(
    dismissThresholdPx: Float,
    dismissState: VerticalDismissState,
    dragScope: CoroutineScope,
    motionConfigState: State<MotionConfig>,
    isDragLocked: () -> Boolean,
    onDragDismissFractionChanged: (Float) -> Unit,
    onDragDismissHandoff: (Float, Float) -> Unit,
    onDismissRequest: () -> Unit,
): Modifier {
    val latestOnFraction by rememberUpdatedState(onDragDismissFractionChanged)
    val latestOnHandoff by rememberUpdatedState(onDragDismissHandoff)
    val latestOnDismiss by rememberUpdatedState(onDismissRequest)
    val latestIsLocked by rememberUpdatedState(isDragLocked)

    return pointerInput(dismissThresholdPx, dismissState) {
        val snapBackSpec = M3Motion.snappySpring(visibilityThreshold = DRAG_SETTLE_EPSILON_PX)
        val flingVelocityThresholdPx = FLING_VELOCITY_THRESHOLD_DP.dp.toPx()
        val minFlingDistancePx = MIN_FLING_DISTANCE_DP.dp.toPx()
        val velocityTracker = VelocityTracker()
        var liveDragY = 0f
        var dragAccepted = false

        fun launchSnapBack() {
            val viewportH = size.height.toFloat()
            val fromY = dismissState.currentOffsetPx()
            dismissState.cancelSnapBack()
            if (fromY <= DRAG_SETTLE_EPSILON_PX) {
                dismissState.liveOffsetY.floatValue = Float.NaN
                latestOnFraction(0f)
                return
            }
            dismissState.snapBackJob = dragScope.launch {
                dismissState.dragOffsetY.snapTo(fromY)
                dismissState.liveOffsetY.floatValue = Float.NaN
                if (motionConfigState.value.animationsEnabled) {
                    dismissState.dragOffsetY.animateTo(targetValue = 0f, animationSpec = snapBackSpec) {
                        latestOnFraction(computeDragDismissFraction(value, viewportH, dismissThresholdPx))
                    }
                } else {
                    dismissState.dragOffsetY.snapTo(0f)
                }
                latestOnFraction(0f)
            }
        }

        detectVerticalDragGestures(
            onDragStart = {
                if (latestIsLocked()) {
                    dragAccepted = false
                    return@detectVerticalDragGestures
                }
                dragAccepted = true
                dismissState.cancelSnapBack()
                velocityTracker.resetTracking()
                liveDragY = dismissState.currentOffsetPx()
                dismissState.liveOffsetY.floatValue = liveDragY
            },
            onDragEnd = {
                if (!dragAccepted) return@detectVerticalDragGestures
                dragAccepted = false
                val velocityY = velocityTracker.calculateVelocity().y
                val shouldDismiss = (liveDragY > dismissThresholdPx) ||
                    ((liveDragY > minFlingDistancePx) && (velocityY > flingVelocityThresholdPx))
                if (shouldDismiss) {
                    val viewportH = size.height.toFloat()
                    val remainingProgress = computeDragHandoffProgress(liveDragY, viewportH)
                    val handoffVelocity = computeDragHandoffVelocity(velocityY, viewportH)
                    dismissState.liveOffsetY.floatValue = Float.NaN
                    dragScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        dismissState.dragOffsetY.snapTo(0f)
                    }
                    latestOnHandoff(remainingProgress, handoffVelocity)
                    latestOnDismiss()
                } else {
                    launchSnapBack()
                }
            },
            onDragCancel = {
                if (!dragAccepted) return@detectVerticalDragGestures
                dragAccepted = false
                launchSnapBack()
            },
        ) { change, dragAmount ->
            if (!dragAccepted) return@detectVerticalDragGestures
            if (latestIsLocked()) {
                dragAccepted = false
                launchSnapBack()
                return@detectVerticalDragGestures
            }
            if (!change.isConsumed && ((dragAmount > 0f) || (liveDragY > 0f))) {
                change.consume()
                velocityTracker.addPosition(change.uptimeMillis, change.position)
                val next = (liveDragY + (dragAmount * DRAG_DAMPING_FACTOR)).coerceAtLeast(0f)
                liveDragY = next
                dismissState.liveOffsetY.floatValue = next
                latestOnFraction(computeDragDismissFraction(next, size.height.toFloat(), dismissThresholdPx))
            }
        }
    }
}

@Composable
private fun NowPlayingBackAndModals(
    isSheetOpen: Boolean,
    backEnabled: Boolean,
    showLyrics: Boolean,
    showQueueSheet: Boolean,
    showSleepTimerDialog: Boolean,
    actionSheetSong: Song?,
    infoDialogSong: Song?,
    lyricsBackState: PredictiveBackState,
    queueBackState: PredictiveBackState,
    viewModel: MusicViewModel?,
    onCloseLyrics: () -> Unit,
    onCloseQueue: () -> Unit,
    onDismissSleepTimer: () -> Unit,
    onDismissActionSheet: () -> Unit,
    onShowSongInfo: (Song) -> Unit,
    onDismissSongInfo: () -> Unit,
    onDismissRequest: () -> Unit,
    onNavigateToAlbum: ((Long) -> Unit)?,
    onNavigateToArtist: ((String) -> Unit)?,
) {
    PredictiveBackEffect(
        enabled = isSheetOpen && backEnabled && showLyrics && !showQueueSheet,
        state = lyricsBackState,
        onBack = onCloseLyrics,
    )

    PredictiveBackEffect(
        enabled = isSheetOpen && backEnabled && showQueueSheet,
        state = queueBackState,
        onBack = onCloseQueue,
    )

    if (showSleepTimerDialog && (viewModel != null)) {
        SleepTimerClockDialog(
            viewModel = viewModel,
            onDismissRequest = onDismissSleepTimer,
        )
    }

    if ((actionSheetSong != null) && (viewModel != null)) {
        SongActionBottomSheet(
            song = actionSheetSong,
            viewModel = viewModel,
            onDismissRequest = onDismissActionSheet,
            onNavigateToAlbum = { albumId ->
                onDismissActionSheet()
                if (onNavigateToAlbum != null) onNavigateToAlbum(albumId) else onDismissRequest()
            },
            onNavigateToArtist = { artistName ->
                onDismissActionSheet()
                if (onNavigateToArtist != null) onNavigateToArtist(artistName) else onDismissRequest()
            },
            showPlayNow = false,
            showPlayNext = false,
            showAddToQueue = false,
            onShowSongInfo = onShowSongInfo,
        )
    }

    infoDialogSong?.let { targetSong ->
        SongInfoDialog(song = targetSong, onDismiss = onDismissSongInfo)
    }
}

// ═══ Private Helpers ═══

private fun resolveSongById(
    songId: Long?,
    currentSong: Song,
    queue: List<Song>,
    viewModel: MusicViewModel?,
): Song? {
    val id = songId ?: return null
    if (currentSong.id == id) return currentSong
    return queue.firstOrNull { it.id == id } ?: viewModel?.songsByIdMap?.value?.get(id)
}
