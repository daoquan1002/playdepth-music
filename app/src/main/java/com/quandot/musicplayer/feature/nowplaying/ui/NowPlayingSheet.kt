/**
 * NowPlayingSheet — Full-screen playback controller, adaptive portrait/landscape layout, and queue overlay.
 *
 * @remarks
 * Queue composition is deferred past the sheet's slide-in transition and animated solely via GPU
 * translations (`translationY`/`translationX`) rather than `alpha` fades so opening the player
 * never drops frames or allocates `saveLayerAlpha` render targets. When hidden or fully covered by
 * the queue overlay, background layers shift offscreen and freeze flow collection to prevent
 * wasted marquee ticks and seekbar recompositions.
 *
 * @see MiniPlayer
 * @see TabletLandscapeNowPlaying
 * @see TabletPortraitNowPlaying
 */
package com.quandot.musicplayer.feature.nowplaying.ui

// External SDK / Jetpack / third-party libraries
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.graphics.ColorUtils
import androidx.media3.common.Player
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

// Internal modules
import com.quandot.musicplayer.core.audio.UsbDacManager
import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.database.lyrics.LyricsFetchOptions
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.NowPlayingPreferences
import com.quandot.musicplayer.core.audio.buildAudioOutputUiState
import com.quandot.musicplayer.core.common.localizedAlbumName

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.NowPlayingStyle
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperBackdrop
import com.quandot.musicplayer.core.designsystem.theme.ArtworkEdgeColorSampler
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalUiRenderCapabilities
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.MaterialYouColorEngine
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.paneTopHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.predictiveBackInline
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberPredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtCacheVersion
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtManager
import com.quandot.musicplayer.core.designsystem.components.lyrics.LyricsDelayConfig
import com.quandot.musicplayer.core.designsystem.components.lyrics.NowPlayingLyricsPanel
import com.quandot.musicplayer.core.designsystem.components.MiniPlayer
import com.quandot.musicplayer.core.designsystem.components.NowPlayingAudioBadgesSlot
import com.quandot.musicplayer.core.designsystem.components.SongActionBottomSheet
import com.quandot.musicplayer.core.designsystem.components.UsbDacStatisticsBottomSheet
import com.quandot.musicplayer.feature.nowplaying.ui.components.fitFullBleedPortraitCover
import com.quandot.musicplayer.feature.nowplaying.ui.components.ModernPortraitFixedCoverLayout
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingCoverCard
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingMetadataBlock
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingModernCover
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingSeekbar
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingTopBar
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingTransportControls
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingUtilityButtons
import com.quandot.musicplayer.feature.nowplaying.ui.components.SleepTimerClockDialog
import com.quandot.musicplayer.feature.nowplaying.ui.components.TabletInlineQueuePanel
import com.quandot.musicplayer.core.designsystem.components.AMBIENT_LUMINANCE_THRESHOLD
import com.quandot.musicplayer.core.designsystem.components.LANDSCAPE_VERT_BOTTOM_STOP
import com.quandot.musicplayer.core.designsystem.components.LANDSCAPE_VERT_TOP_STOP
import com.quandot.musicplayer.core.designsystem.components.LANDSCAPE_VERT_WASH_ALPHA
import com.quandot.musicplayer.core.designsystem.components.buildModernColorKey
import com.quandot.musicplayer.core.designsystem.components.getOrBakePortraitBackdropBitmap
import com.quandot.musicplayer.core.designsystem.components.isLandscapeAmbientDark
import com.quandot.musicplayer.core.designsystem.components.ModernArtworkColorCache
import com.quandot.musicplayer.core.designsystem.components.ModernArtworkColors
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.components.PortraitBackdropBitmapCache
import com.quandot.musicplayer.core.designsystem.components.PortraitBackdropKey
import com.quandot.musicplayer.core.designsystem.components.PortraitCenterSlot
import com.quandot.musicplayer.core.designsystem.components.resolveAndCacheModernColors
import com.quandot.musicplayer.core.designsystem.components.resolveLandscapeSafeAccent
import com.quandot.musicplayer.core.designsystem.components.resolveUnifiedMonochromeInk
import com.quandot.musicplayer.core.designsystem.components.sampleLandscapeBackdropArgb
import com.quandot.musicplayer.core.designsystem.components.stabilizeEdgePaletteForLandscape

// ═══ Constants ═══
private const val ART_PREFETCH_DELAY_MS = 80L
private const val ART_PREFETCH_AFTER_OPEN_MS = 320L
private const val DISMISS_THRESHOLD_DP = 110
private const val COVER_FRACTION_QUANTIZE_STEPS = 200f
private const val DEFAULT_COVER_TOP_FRACTION = 0.13f
private const val DEFAULT_COVER_BOTTOM_FRACTION = 0.58f

@Immutable
private data class PortraitCoverBounds(
    val topFraction: Float,
    val bottomFraction: Float,
)

// ═══ Public Composable ═══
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
    onRemoveFromQueue: (Song) -> Unit = {},
    onDragDismissFractionChanged: (Float) -> Unit = {},
    queueSource: String = "Mặc định",
    audioSpecsFlow: StateFlow<String>? = null,
    viewModel: MusicViewModel? = null,
    onNavigateToAlbum: ((Long) -> Unit)? = null,
    onNavigateToArtist: ((String) -> Unit)? = null,
    onSystemBarsDarkOverrideChanged: (Boolean?, Boolean?) -> Unit = { _, _ -> },
    isSheetActive: Boolean = true,
    isSheetOpen: Boolean = isSheetActive,
    isSheetSettled: Boolean = isSheetActive,
) {
    val layout = rememberAdaptiveLayoutInfo()
    val isTabletMode = layout.isTabletOrExpanded
    val isCompactHeight = layout.isCompactHeight

    var showQueueSheet by remember { mutableStateOf(value = false) }
    var showLyrics by remember { mutableStateOf(false) }
    var hasOpenedLyrics by remember { mutableStateOf(false) }
    var hasOpenedQueue by remember { mutableStateOf(false) }
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    var actionSheetSong by remember { mutableStateOf<Song?>(null) }
    var showUsbDacStatsSheet by remember { mutableStateOf(false) }
    val lyricsBackState = rememberPredictiveBackState()
    val queueBackState = rememberPredictiveBackState()

    // Vertical swipe-to-dismiss gesture with live float state during drag (zero per-event coroutine alloc)
    // and Animatable spring snap-back below threshold
    val dragOffsetY = remember { Animatable(0f) }
    val liveDragOffsetState = remember { mutableFloatStateOf(Float.NaN) }
    val dragScope = rememberCoroutineScope()
    var snapBackJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(isSheetOpen) {
        if (isSheetOpen && (liveDragOffsetState.floatValue.isFinite() || dragOffsetY.value > 0f)) {
            snapBackJob?.cancel()
            snapBackJob = null
            liveDragOffsetState.floatValue = Float.NaN
            dragOffsetY.snapTo(0f)
            onDragDismissFractionChanged(0f)
        }
    }
    LaunchedEffect(isSheetActive) {
        if (!isSheetActive) {
            snapBackJob?.cancel()
            snapBackJob = null
            showQueueSheet = false
            showLyrics = false
            showSleepTimerDialog = false
            actionSheetSong = null
            showUsbDacStatsSheet = false
            lyricsBackState.reset()
            queueBackState.reset()
            liveDragOffsetState.floatValue = Float.NaN
            dragOffsetY.snapTo(0f)
            onDragDismissFractionChanged(0f)
        }
    }
    LaunchedEffect(showLyrics) {
        if (showLyrics) {
            hasOpenedLyrics = true
            lyricsBackState.reset()
        } else {
            delay(240L.milliseconds)
            lyricsBackState.reset()
        }
    }
    LaunchedEffect(showQueueSheet) {
        if (showQueueSheet) {
            hasOpenedQueue = true
            queueBackState.reset()
        } else {
            delay(240L.milliseconds)
            queueBackState.reset()
        }
    }

    // Consolidate 18 preferences into a single StateFlow snapshot to minimize lifecycle collector churn
    val playerPrefs = viewModel?.nowPlayingPreferences?.collectWhenActive(isSheetActive)?.value
        ?: remember { NowPlayingPreferences() }
    val nowPlayingStyle = playerPrefs.style
    val nowPlayingBlendStyle = playerPrefs.blendStyle
    val nowPlayingSeekbarStyle = playerPrefs.seekbarStyle
    val nowPlayingShowTrackBadges = playerPrefs.showTrackBadges
    val isModernStyle = nowPlayingStyle == NowPlayingStyle.MODERN
    val appContext = LocalContext.current.applicationContext
    val artManager = LocalAlbumArtManager.current ?: remember(appContext) { AlbumArtManager.getInstance(appContext) }
    val hoistedArtCacheVersion = LocalAlbumArtCacheVersion.current
    val artCacheVersion = hoistedArtCacheVersion?.value
        ?: artManager.cacheVersion.collectWhenActive(isSheetActive).value

    val lyricsFontSize = playerPrefs.lyricsFontSize
    val lyricsAlignment = playerPrefs.lyricsAlignment
    val lyricsAutoScroll = playerPrefs.lyricsAutoScroll
    val lyricsAutoOpenLandscape = playerPrefs.lyricsAutoOpenLandscape
    val lyricsAutoDownload = playerPrefs.lyricsAutoDownload
    val lyricsWifiOnly = playerPrefs.lyricsWifiOnly
    val lyricsProviders = playerPrefs.lyricsProviders
    val lyricsCacheVersion = playerPrefs.lyricsCacheVersion
    val lyricsFetchOptions = remember(lyricsAutoDownload, lyricsWifiOnly, lyricsProviders) {
        LyricsFetchOptions(
            autoDownloadOnline = lyricsAutoDownload,
            wifiOnly = lyricsWifiOnly,
            saveSidecar = false,
            providers = lyricsProviders,
        )
    }

    var userOverrodeLandscapeLyrics by remember(song.id, layout.isLandscape, lyricsAutoOpenLandscape, isSheetOpen) {
        mutableStateOf(false)
    }

    // Warm the current track's lyrics cache after sheet open settles, and auto-open lyrics in landscape if enabled and found
    LaunchedEffect(
        isSheetActive,
        isSheetOpen,
        isSheetSettled,
        layout.isLandscape,
        lyricsAutoOpenLandscape,
        song.id,
        song.path,
        lyricsFetchOptions,
        lyricsCacheVersion
    ) {
        if (!isSheetActive || !isSheetSettled) return@LaunchedEffect
        val repo = LyricsRepository.getInstance(appContext)
        val cached = repo.peekMemoryCache(song.id)
        val resolved = if (cached != null) {
            cached
        } else {
            delay(180.milliseconds)
            val loaded = repo.loadLyrics(song = song, options = lyricsFetchOptions)
            if (loaded?.source == LyricSource.LRCLIB_REMOTE) {
                viewModel?.refreshLyricsCacheSize()
            }
            loaded
        }

        if (isSheetOpen && layout.isLandscape && lyricsAutoOpenLandscape && !userOverrodeLandscapeLyrics && !showQueueSheet) {
            val hasUsableLyrics = resolved != null && !resolved.isEmpty && !resolved.isInstrumental
            if (showLyrics != hasUsableLyrics) {
                showLyrics = hasUsableLyrics
            }
        }
    }

    val motionConfigState = LocalMotionConfig.current
    val animationsEnabled = motionConfigState.value.animationsEnabled
    val renderCaps = LocalUiRenderCapabilities.current
    val activePortraitSlot = when {
        showLyrics -> PortraitCenterSlot.LYRICS
        showQueueSheet -> PortraitCenterSlot.QUEUE
        else -> PortraitCenterSlot.COVER
    }
    val portraitSlotTransition = updateTransition(
        targetState = activePortraitSlot,
        label = "PortraitCenterSlotTransition"
    )
    val lyricsBackdropProgressState = portraitSlotTransition.animateFloat(
        transitionSpec = {
            if (!animationsEnabled) {
                snap()
            } else if (targetState != PortraitCenterSlot.COVER) {
                tween(durationMillis = 210, easing = M3Motion.EmphasizedDecelerate)
            } else {
                tween(durationMillis = 180, easing = M3Motion.EmphasizedAccelerate)
            }
        },
        label = "LyricsBackdropProgress"
    ) { slot ->
        if (!layout.isLandscape && slot != PortraitCenterSlot.COVER) 1f else 0f
    }
    val coverProgressState = portraitSlotTransition.animateFloat(
        transitionSpec = {
            if (!animationsEnabled) {
                snap()
            } else if (targetState == PortraitCenterSlot.COVER) {
                tween(durationMillis = 210, easing = M3Motion.EmphasizedDecelerate)
            } else {
                tween(durationMillis = 140, easing = M3Motion.EmphasizedAccelerate)
            }
        },
        label = "PortraitCoverProgress"
    ) { slot ->
        if (slot == PortraitCenterSlot.COVER) 1f else 0f
    }
    val lyricsProgressState = portraitSlotTransition.animateFloat(
        transitionSpec = {
            if (!animationsEnabled) {
                snap()
            } else if (targetState == PortraitCenterSlot.LYRICS) {
                tween(durationMillis = 210, easing = M3Motion.EmphasizedDecelerate)
            } else {
                tween(durationMillis = 140, easing = M3Motion.EmphasizedAccelerate)
            }
        },
        label = "PortraitLyricsProgress"
    ) { slot ->
        if (slot == PortraitCenterSlot.LYRICS) 1f else 0f
    }
    val queueProgressState = portraitSlotTransition.animateFloat(
        transitionSpec = {
            if (!animationsEnabled) {
                snap()
            } else if (targetState == PortraitCenterSlot.QUEUE) {
                tween(durationMillis = 210, easing = M3Motion.EmphasizedDecelerate)
            } else {
                tween(durationMillis = 140, easing = M3Motion.EmphasizedAccelerate)
            }
        },
        label = "PortraitQueueProgress"
    ) { slot ->
        if (slot == PortraitCenterSlot.QUEUE) 1f else 0f
    }

    val isPortraitLyricsVisible by remember(showLyrics, lyricsProgressState) {
        derivedStateOf { showLyrics || lyricsProgressState.value > 0.001f }
    }
    val isPortraitQueueVisible by remember(showQueueSheet, queueProgressState) {
        derivedStateOf { showQueueSheet || queueProgressState.value > 0.001f }
    }

    val wasSheetActiveForPrefetch = remember { booleanArrayOf(false) }
    LaunchedEffect(isSheetActive, isModernStyle, song.id, song.instanceId, queue, repeatMode, artCacheVersion) {
        val wasActive = wasSheetActiveForPrefetch[0]
        wasSheetActiveForPrefetch[0] = isSheetActive
        if (isSheetActive && queue.isNotEmpty()) {
            val prefetchDelayMs = if (!wasActive || dragOffsetY.isRunning || liveDragOffsetState.floatValue.isFinite()) {
                ART_PREFETCH_AFTER_OPEN_MS
            } else {
                ART_PREFETCH_DELAY_MS
            }
            delay(prefetchDelayMs.milliseconds)
            val idx = if (song.instanceId > 0L) {
                queue.indexOfFirst { it.instanceId == song.instanceId }
            } else {
                queue.indexOfFirst { it.id == song.id }
            }.takeIf { it >= 0 } ?: queue.indexOfFirst { it.id == song.id }
            if (idx >= 0) {
                artManager.preloadQueueNeighbors(
                    queue = queue,
                    currentIndex = idx,
                    repeatMode = repeatMode,
                    bucket = if (isModernStyle) ArtResolutionBucket.ULTRA_RES else ArtResolutionBucket.HIGH_RES
                )
                if (isModernStyle && queue.size > 1) {
                    val offsets = intArrayOf(1, -1, 2, -2)
                    val neighborSongs = LinkedHashMap<String, Song>(4)
                    for (offset in offsets) {
                        val rawIdx = idx + offset
                        val targetIdx = when {
                            rawIdx in queue.indices -> rawIdx
                            repeatMode == Player.REPEAT_MODE_ALL -> ((rawIdx % queue.size) + queue.size) % queue.size
                            else -> -1
                        }
                        if (targetIdx in queue.indices && targetIdx != idx) {
                            val neighbor = queue[targetIdx]
                            val req = neighbor.toAlbumArtRequest()
                            val nKey = buildModernColorKey(artCacheVersion, req.albumKey)
                            if (ModernArtworkColorCache.get(nKey) == null) {
                                neighborSongs.putIfAbsent(nKey, neighbor)
                            }
                        }
                    }
                    for (neighbor in neighborSongs.values) {
                        resolveAndCacheModernColors(artManager, neighbor, artCacheVersion)
                    }
                }
            }
        }
    }
    val density = LocalDensity.current
    val dismissThresholdPx = remember(density) { with(density) { DISMISS_THRESHOLD_DP.dp.toPx() } }

    val isUiForeground = LocalIsUiForeground.current.value
    val marqueeIterations = if (isSheetActive && isUiForeground && isPlaying) Int.MAX_VALUE else 0
    val lyricsDelayConfig = remember(
        playerPrefs.lyricsDelayNormalMs,
        playerPrefs.lyricsDelayBluetoothMs,
        playerPrefs.lyricsDelayBitPerfectMs,
        viewModel
    ) {
        LyricsDelayConfig(
            normalMs = playerPrefs.lyricsDelayNormalMs,
            bluetoothMs = playerPrefs.lyricsDelayBluetoothMs,
            bitPerfectMs = playerPrefs.lyricsDelayBitPerfectMs,
            audioOutputStateFlow = viewModel?.audioOutputState,
        )
    }
    val songLyricsDelayMs = remember(song.id, song.path, song.contentUri, playerPrefs.songLyricsDelays) {
        viewModel?.getSongLyricsDelayMs(song, playerPrefs.songLyricsDelays) ?: 0
    }
    val onSongLyricsDelayChange: ((Int) -> Unit)? = remember(
        viewModel,
        song.id,
        song.path,
        song.contentUri
    ) {
        viewModel?.let { vm ->
            { delayMs: Int -> vm.setSongLyricsDelayMs(song, delayMs) }
        }
    }
    val sleepTimerMinutesFlow = viewModel?.sleepTimerMinutes
    val sleepTimerRemainingSecFlow = viewModel?.sleepTimerRemainingSec
    val onOpenSongAlbum: (() -> Unit)? = if (onNavigateToAlbum != null && song.albumId > 0L) {
        {
            onDismissRequest()
            onNavigateToAlbum.invoke(song.albumId)
        }
    } else {
        null
    }

    val onSeekToMs: (Long) -> Unit = { targetMs ->
        if (viewModel != null) {
            viewModel.seekToPositionMs(targetMs)
        } else if (song.duration > 0L) {
            onProgressChange((targetMs.toFloat() / song.duration.toFloat()).coerceIn(0f, 1f))
        }
    }
    val verticalDismissDragModifier = Modifier.pointerInput(dismissThresholdPx) {
        val snapBackSpec = M3Motion.snappySpring(visibilityThreshold = 0.5f)
        var liveDragY = 0f
        fun snapBack() {
            val fromY = liveDragOffsetState.floatValue.takeIf { it.isFinite() } ?: dragOffsetY.value
            liveDragOffsetState.floatValue = Float.NaN
            snapBackJob?.cancel()
            snapBackJob = dragScope.launch {
                dragOffsetY.snapTo(fromY)
                if (motionConfigState.value.animationsEnabled) {
                    dragOffsetY.animateTo(targetValue = 0f, animationSpec = snapBackSpec)
                } else {
                    dragOffsetY.snapTo(0f)
                }
                onDragDismissFractionChanged(0f)
            }
        }
        detectVerticalDragGestures(
            onDragStart = {
                snapBackJob?.cancel()
                snapBackJob = null
                liveDragY = liveDragOffsetState.floatValue.takeIf { it.isFinite() } ?: dragOffsetY.value
                liveDragOffsetState.floatValue = liveDragY
            },
            onDragEnd = {
                if (liveDragY > dismissThresholdPx) {
                    onDismissRequest()
                } else {
                    snapBack()
                }
            },
            onDragCancel = { snapBack() },
        ) { change, dragAmount ->
            if (!change.isConsumed && (dragAmount > 0f || liveDragY > 0f)) {
                change.consume()
                val next = (liveDragY + dragAmount * 0.9f).coerceAtLeast(0f)
                liveDragY = next
                liveDragOffsetState.floatValue = next
                onDragDismissFractionChanged((next / (dismissThresholdPx * 2.5f)).coerceIn(0f, 1f))
            }
        }
    }

    val dynamicColor = playerPrefs.dynamicColor
    val songDynamicColor = playerPrefs.songDynamicColor
    val songArtRequest = remember(
        isModernStyle,
        song.id,
        song.albumId,
        song.album,
        song.albumArtist,
        song.artist,
        song.contentUri,
        song.albumArtUri,
        song.path
    ) {
        if (isModernStyle) song.toAlbumArtRequest() else null
    }
    val songColorKey = if (isModernStyle && songArtRequest != null) {
        buildModernColorKey(artCacheVersion, songArtRequest.albumKey)
    } else {
        ""
    }
    val syncCachedColors = remember(isModernStyle, songColorKey, songArtRequest) {
        if (!isModernStyle || songArtRequest == null) {
            null
        } else {
            ModernArtworkColorCache.get(songColorKey) ?: if (artManager.isKnownMissing(songArtRequest.albumKey)) {
                ModernArtworkColors(
                    edges = ArtworkEdgeColorSampler.fromEmptyCover(),
                    seedArgb = MaterialYouColorEngine.extractEmptyCoverSeedArgb()
                ).also { ModernArtworkColorCache.put(songColorKey, it) }
            } else {
                null
            }
        }
    }
    var asyncModernColors by remember { mutableStateOf<Pair<String, ModernArtworkColors>?>(null) }
    var lastValidModernColors by remember { mutableStateOf<ModernArtworkColors?>(null) }

    val extractedModernColors = if (isModernStyle) {
        syncCachedColors
            ?: asyncModernColors?.takeIf { it.first == songColorKey }?.second
            ?: lastValidModernColors
    } else {
        null
    }

    SideEffect {
        if (isModernStyle && syncCachedColors != null && lastValidModernColors !== syncCachedColors) {
            lastValidModernColors = syncCachedColors
        }
    }

    LaunchedEffect(isModernStyle, isSheetActive, songColorKey) {
        if (!isModernStyle || !isSheetActive || songColorKey.isEmpty()) return@LaunchedEffect
        val cached = ModernArtworkColorCache.get(songColorKey)
        if (cached != null) {
            asyncModernColors = songColorKey to cached
            lastValidModernColors = cached
            return@LaunchedEffect
        }
        val extracted = resolveAndCacheModernColors(artManager, song, artCacheVersion)
        asyncModernColors = songColorKey to extracted
        lastValidModernColors = extracted
    }

    val viewModelSongSeedArgb = if (
        isModernStyle && songDynamicColor && extractedModernColors?.seedArgb == null
    ) {
        viewModel?.songSeedColorArgb?.collectWhenActive(isSheetActive)?.value
    } else {
        null
    }

    val colorScheme = MaterialTheme.colorScheme
    val rawEdgePalette = extractedModernColors?.edges
    val landscapeIsDarkAmbient = remember(layout.isLandscape, rawEdgePalette) {
        if (layout.isLandscape && rawEdgePalette != null) {
            isLandscapeAmbientDark(rawEdgePalette)
        } else {
            null
        }
    }
    val edgePalette = remember(layout.isLandscape, rawEdgePalette, landscapeIsDarkAmbient) {
        if (layout.isLandscape && rawEdgePalette != null && landscapeIsDarkAmbient != null) {
            stabilizeEdgePaletteForLandscape(rawEdgePalette, landscapeIsDarkAmbient)
        } else {
            rawEdgePalette
        }
    }
    val hasAmbientColor = isModernStyle && edgePalette != null

    val topEdgeArgb = edgePalette?.topArgb
    val bottomEdgeArgb = edgePalette?.bottomArgb
    val controlsBgArgb = when {
        edgePalette == null -> null
        layout.isLandscape -> sampleLandscapeBackdropArgb(edgePalette, xFraction = 0.72f, yFraction = 0.50f)
        else -> edgePalette.bottomArgb
    }
    val lyricsBgArgb = edgePalette?.unifiedArgb

    val isTopStatusBarDark = remember(hasAmbientColor, topEdgeArgb, landscapeIsDarkAmbient) {
        if (!hasAmbientColor || topEdgeArgb == null) null
        else landscapeIsDarkAmbient ?: (ColorUtils.calculateLuminance(topEdgeArgb) <= AMBIENT_LUMINANCE_THRESHOLD)
    }
    val isBottomNavBarDark = remember(hasAmbientColor, bottomEdgeArgb, landscapeIsDarkAmbient) {
        if (!hasAmbientColor || bottomEdgeArgb == null) null
        else landscapeIsDarkAmbient ?: (ColorUtils.calculateLuminance(bottomEdgeArgb) <= AMBIENT_LUMINANCE_THRESHOLD)
    }
    val lastSysBarOverrideRef = remember { arrayOfNulls<Any>(5) }
    SideEffect {
        val activeTopOverride = if (isSheetActive && isModernStyle && isTopStatusBarDark != null) isTopStatusBarDark else null
        val activeBottomOverride = if (isSheetActive && isModernStyle && isBottomNavBarDark != null) isBottomNavBarDark else null
        val initialized = lastSysBarOverrideRef[0] == true
        if (!initialized ||
            lastSysBarOverrideRef[1] != activeTopOverride ||
            lastSysBarOverrideRef[2] != activeBottomOverride
        ) {
            lastSysBarOverrideRef[0] = true
            lastSysBarOverrideRef[1] = activeTopOverride
            lastSysBarOverrideRef[2] = activeBottomOverride
            onSystemBarsDarkOverrideChanged(activeTopOverride, activeBottomOverride)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            onSystemBarsDarkOverrideChanged(null, null)
        }
    }

    val fallbackColorScheme = if (!isModernStyle || edgePalette == null || controlsBgArgb == null) colorScheme else null
    val effectiveModernSeedArgb = if (isModernStyle && edgePalette != null && songDynamicColor) {
        extractedModernColors?.seedArgb ?: viewModelSongSeedArgb
    } else {
        null
    }

    val palette = remember(
        isModernStyle,
        hasAmbientColor,
        controlsBgArgb,
        edgePalette,
        landscapeIsDarkAmbient,
        layout.isLandscape,
        effectiveModernSeedArgb,
        dynamicColor,
        fallbackColorScheme,
        appContext
    ) {
        if (!isModernStyle || edgePalette == null || controlsBgArgb == null) {
            val scheme = fallbackColorScheme ?: colorScheme
            NowPlayingPalette(
                primaryContentColor = scheme.onSurface,
                secondaryContentColor = scheme.onSurfaceVariant,
                accentColor = scheme.primary,
                onAccentColor = scheme.onPrimary,
                inactiveTrackColor = scheme.surfaceVariant,
                chipContainerColor = scheme.secondaryContainer.copy(alpha = 0.7f),
                chipContentColor = scheme.onSecondaryContainer,
                activePillContainerColor = scheme.primaryContainer.copy(alpha = 0.55f)
            )
        } else {
            val controlScheme = MaterialYouColorEngine.buildModernControlColorScheme(
                seedColorArgb = effectiveModernSeedArgb,
                backgroundArgb = controlsBgArgb,
                useWallpaperDynamic = dynamicColor,
                context = appContext
            )
            val (primaryInk, secondaryInk, isLightBg) = if (layout.isLandscape && landscapeIsDarkAmbient != null) {
                val (p, s) = resolveUnifiedMonochromeInk(landscapeIsDarkAmbient)
                Triple(p, s, !landscapeIsDarkAmbient)
            } else {
                val light = ColorUtils.calculateLuminance(controlsBgArgb) > AMBIENT_LUMINANCE_THRESHOLD
                val p = if (light) Color(0xFF141416) else Color.White
                Triple(p, p.copy(alpha = if (light) 0.70f else 0.74f), light)
            }
            val safeAccent = if (layout.isLandscape) {
                resolveLandscapeSafeAccent(
                    rawAccent = controlScheme.primary,
                    primaryInk = primaryInk,
                    isDarkAmbient = !isLightBg,
                    controlsBgArgb = controlsBgArgb
                )
            } else {
                controlScheme.primary
            }
            val safeOnAccent = if (layout.isLandscape && safeAccent == primaryInk) {
                if (isLightBg) Color.White else Color(0xFF141416)
            } else {
                controlScheme.onPrimary
            }
            NowPlayingPalette(
                primaryContentColor = primaryInk,
                secondaryContentColor = secondaryInk,
                accentColor = safeAccent,
                onAccentColor = safeOnAccent,
                inactiveTrackColor = primaryInk.copy(alpha = if (isLightBg) 0.18f else 0.24f),
                chipContainerColor = controlScheme.secondaryContainer.copy(alpha = 0.72f),
                chipContentColor = controlScheme.onSecondaryContainer,
                activePillContainerColor = safeAccent.copy(alpha = if (isLightBg) 0.14f else 0.22f)
            )
        }
    }
    val topBarPalette = remember(palette, isModernStyle, hasAmbientColor, topEdgeArgb) {
        if (!isModernStyle || !hasAmbientColor || topEdgeArgb == null) {
            palette
        } else {
            val isTopLight = ColorUtils.calculateLuminance(topEdgeArgb) > AMBIENT_LUMINANCE_THRESHOLD
            val topPrimaryInk = if (isTopLight) Color(0xFF141416) else Color.White
            palette.copy(
                primaryContentColor = topPrimaryInk,
                secondaryContentColor = topPrimaryInk.copy(alpha = if (isTopLight) 0.70f else 0.74f)
            )
        }
    }
    val landscapeHudColors = remember(
        layout.isLandscape,
        isModernStyle,
        hasAmbientColor,
        controlsBgArgb,
        effectiveModernSeedArgb,
        dynamicColor,
        fallbackColorScheme,
        palette,
        appContext
    ) {
        if (!layout.isLandscape || !isModernStyle || !hasAmbientColor || controlsBgArgb == null) {
            val scheme = fallbackColorScheme ?: colorScheme
            LandscapeHudColors(
                containerColor = scheme.surfaceContainerHigh,
                borderColor = scheme.outlineVariant,
                palette = palette
            )
        } else {
            val isLightHud = ColorUtils.calculateLuminance(controlsBgArgb) > AMBIENT_LUMINANCE_THRESHOLD
            val refBgArgb = if (isLightHud) 0xFFF5F3F7.toInt() else 0xFF1A1720.toInt()
            val hudScheme = MaterialYouColorEngine.buildModernControlColorScheme(
                seedColorArgb = effectiveModernSeedArgb,
                backgroundArgb = refBgArgb,
                useWallpaperDynamic = dynamicColor,
                context = appContext
            )
            val hudOpaqueBase = if (isLightHud) hudScheme.surfaceContainerLow else hudScheme.surfaceContainer
            val hudOpaqueArgb = hudOpaqueBase.toArgb() or (0xFF shl 24)
            val hudPrimaryInk = if (isLightHud) Color(0xFF141416) else Color.White
            val hudSecondaryInk = hudPrimaryInk.copy(alpha = if (isLightHud) 0.72f else 0.78f)
            val rawAccent = hudScheme.primary
            val accentContrast = ColorUtils.calculateContrast(rawAccent.toArgb(), hudOpaqueArgb)
            val safeAccent = if (accentContrast >= 4.5) rawAccent else hudPrimaryInk
            val safeOnAccent = if (accentContrast >= 4.5) hudScheme.onPrimary else hudOpaqueBase
            LandscapeHudColors(
                containerColor = renderCaps.translucentSurfaceColor(
                    baseSurface = hudOpaqueBase,
                    lightAlpha = 0.92f,
                    darkAlpha = 0.88f,
                    isLightSurface = isLightHud
                ),
                borderColor = hudPrimaryInk.copy(alpha = if (isLightHud) 0.14f else 0.16f),
                palette = NowPlayingPalette(
                    primaryContentColor = hudPrimaryInk,
                    secondaryContentColor = hudSecondaryInk,
                    accentColor = safeAccent,
                    onAccentColor = safeOnAccent,
                    inactiveTrackColor = hudPrimaryInk.copy(alpha = if (isLightHud) 0.20f else 0.28f),
                    chipContainerColor = hudScheme.secondaryContainer.copy(alpha = 0.85f),
                    chipContentColor = hudScheme.onSecondaryContainer,
                    activePillContainerColor = safeAccent.copy(alpha = if (isLightHud) 0.16f else 0.24f)
                )
            )
        }
    }
    val landscapeHeroInk = remember(palette, isModernStyle, edgePalette, landscapeIsDarkAmbient) {
        if (!isModernStyle || edgePalette == null || landscapeIsDarkAmbient == null) {
            LandscapeHeroInk(
                focusPrimary = palette.primaryContentColor,
                focusSecondary = palette.secondaryContentColor
            )
        } else {
            val (unifiedPrimary, unifiedSecondary) = resolveUnifiedMonochromeInk(landscapeIsDarkAmbient)
            LandscapeHeroInk(
                focusPrimary = unifiedPrimary,
                focusSecondary = unifiedSecondary
            )
        }
    }
    val (lyricsPrimaryColor, lyricsSecondaryColor) = remember(
        palette,
        isModernStyle,
        lyricsBgArgb,
        edgePalette,
        landscapeIsDarkAmbient,
        layout.isLandscape
    ) {
        if (!isModernStyle || edgePalette == null || lyricsBgArgb == null) {
            palette.primaryContentColor to palette.secondaryContentColor
        } else if (layout.isLandscape && landscapeIsDarkAmbient != null) {
            resolveUnifiedMonochromeInk(landscapeIsDarkAmbient)
        } else {
            val isLyricsLight = ColorUtils.calculateLuminance(lyricsBgArgb) > AMBIENT_LUMINANCE_THRESHOLD
            val primary = if (isLyricsLight) Color(0xFF141416) else Color.White
            primary to primary.copy(alpha = if (isLyricsLight) 0.70f else 0.74f)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .then(verticalDismissDragModifier)
            .graphicsLayer {
                val liveY = liveDragOffsetState.floatValue
                translationY = if (liveY.isFinite()) liveY else dragOffsetY.value
            },
        color = if (isModernStyle) Color.Transparent else colorScheme.surface
    ) {
        val safeInsets = systemSafeInsets()
        val rootCoordsRef = remember { arrayOfNulls<LayoutCoordinates>(1) }
        val coverSlotCoordsRef = remember { arrayOfNulls<LayoutCoordinates>(1) }
        // Read strictly inside snapshotFlow + onDrawBehind so onPlaced updates never cause a
        // Layout -> Composition backwards write on frame 1.
        val measuredCoverBoundsState = remember { mutableStateOf<PortraitCoverBounds?>(null) }
        val updateCoverFractions: () -> Unit = {
            val rootCoords = rootCoordsRef[0]
            val slotCoords = coverSlotCoordsRef[0]
            if (rootCoords != null && slotCoords != null && rootCoords.isAttached && slotCoords.isAttached) {
                val rootHeight = rootCoords.size.height.toFloat()
                if (rootHeight > 1f) {
                    val slotBounds = rootCoords.localBoundingBoxOf(slotCoords, clipBounds = false)
                    val coverSide = minOf(slotBounds.width, slotBounds.height)
                    val coverTop = slotBounds.top + (slotBounds.height - coverSide) * 0.5f
                    val coverBottom = coverTop + coverSide
                    val nextTop = (coverTop / rootHeight).coerceIn(0.05f, 0.35f)
                    val nextBottom = (coverBottom / rootHeight).coerceIn(nextTop + 0.18f, 0.88f)
                    val qTop = (nextTop * COVER_FRACTION_QUANTIZE_STEPS).roundToInt() / COVER_FRACTION_QUANTIZE_STEPS
                    val qBottom = (nextBottom * COVER_FRACTION_QUANTIZE_STEPS).roundToInt() / COVER_FRACTION_QUANTIZE_STEPS
                    val prev = measuredCoverBoundsState.value
                    if (prev == null || abs(qTop - prev.topFraction) > 0.002f || abs(qBottom - prev.bottomFraction) > 0.002f) {
                        measuredCoverBoundsState.value = PortraitCoverBounds(qTop, qBottom)
                    }
                }
            }
        }

        val needsPhoneCoverMeasurement = !layout.isLandscape && !isTabletMode
        // State is read strictly inside onDrawBehind so async bake completion invalidates Draw only
        val bakedBackdropState = remember {
            mutableStateOf<Pair<PortraitBackdropKey, ImageBitmap>?>(null)
        }
        LaunchedEffect(
            isModernStyle,
            isSheetActive,
            layout.isLandscape,
            needsPhoneCoverMeasurement,
            edgePalette
        ) {
            if (!isModernStyle || !isSheetActive || layout.isLandscape || edgePalette == null) return@LaunchedEffect
            snapshotFlow {
                val bounds = measuredCoverBoundsState.value
                if (needsPhoneCoverMeasurement && bounds == null) {
                    null
                } else {
                    PortraitBackdropKey(
                        edgePalette = edgePalette,
                        coverTopFraction = bounds?.topFraction ?: DEFAULT_COVER_TOP_FRACTION,
                        coverBottomFraction = bounds?.bottomFraction ?: DEFAULT_COVER_BOTTOM_FRACTION
                    )
                }
            }
                .distinctUntilChanged()
                .collectLatest { key ->
                    if (key == null) return@collectLatest
                    val cached = PortraitBackdropBitmapCache.get(key)
                    if (cached != null) {
                        if (bakedBackdropState.value?.first != key) {
                            bakedBackdropState.value = key to cached
                        }
                        return@collectLatest
                    }
                    val baked = getOrBakePortraitBackdropBitmap(key)
                    bakedBackdropState.value = key to baked
                }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onPlaced { coords ->
                    rootCoordsRef[0] = coords
                    if (needsPhoneCoverMeasurement) {
                        updateCoverFractions()
                    }
                }
                .then(
                    if (isModernStyle) {
                        if (edgePalette != null) {
                            val topColor = Color(edgePalette.topArgb)
                            val bottomColor = Color(edgePalette.bottomArgb)
                            val leftColor = Color(edgePalette.leftArgb)
                            val rightColor = Color(edgePalette.rightArgb)
                            val unifiedColor = Color(edgePalette.unifiedArgb)
                            val midWashColor = Color(edgePalette.horizontalMidArgb)
                            Modifier.drawWithCache {
                                if (layout.isLandscape) {
                                    // 4-edge 2D blend tailored for landscape: left cover pane -> right controls pane
                                    val horizBrush = Brush.horizontalGradient(
                                        0.0f to leftColor,
                                        0.42f to unifiedColor,
                                        0.72f to rightColor,
                                        1.0f to rightColor
                                    )
                                    val vertBrush = Brush.verticalGradient(
                                        0.0f to topColor.copy(alpha = LANDSCAPE_VERT_WASH_ALPHA),
                                        LANDSCAPE_VERT_TOP_STOP to Color.Transparent,
                                        LANDSCAPE_VERT_BOTTOM_STOP to Color.Transparent,
                                        1.0f to bottomColor.copy(alpha = LANDSCAPE_VERT_WASH_ALPHA)
                                    )
                                    onDrawBehind {
                                        drawRect(brush = horizBrush)
                                        drawRect(brush = vertBrush)
                                    }
                                } else {
                                    val lyricsBrush = Brush.verticalGradient(
                                        0.0f to topColor,
                                        0.18f to unifiedColor,
                                        0.62f to unifiedColor,
                                        0.78f to bottomColor,
                                        1.0f to bottomColor
                                    )
                                    val dstSize = IntSize(
                                        width = size.width.roundToInt().coerceAtLeast(1),
                                        height = size.height.roundToInt().coerceAtLeast(1)
                                    )
                                    var lastBounds: PortraitCoverBounds? = null
                                    var activeKey = PortraitBackdropKey(
                                        edgePalette = edgePalette,
                                        coverTopFraction = DEFAULT_COVER_TOP_FRACTION,
                                        coverBottomFraction = DEFAULT_COVER_BOTTOM_FRACTION
                                    )
                                    var cachedFallbackBrush: Brush? = null
                                    onDrawBehind {
                                        val lyricsBlend = lyricsBackdropProgressState.value.coerceIn(0f, 1f)
                                        if (lyricsBlend < 0.999f) {
                                            val bounds = measuredCoverBoundsState.value
                                            if (bounds != null && bounds !== lastBounds) {
                                                lastBounds = bounds
                                                activeKey = PortraitBackdropKey(
                                                    edgePalette = edgePalette,
                                                    coverTopFraction = bounds.topFraction,
                                                    coverBottomFraction = bounds.bottomFraction
                                                )
                                                cachedFallbackBrush = null
                                            }
                                            val currentBaked = bakedBackdropState.value
                                            val backdropImage = when {
                                                currentBaked != null && currentBaked.first == activeKey -> currentBaked.second
                                                else -> PortraitBackdropBitmapCache.get(activeKey)
                                            }
                                            if (backdropImage != null) {
                                                drawImage(
                                                    image = backdropImage,
                                                    dstSize = dstSize,
                                                    filterQuality = FilterQuality.Low
                                                )
                                            } else {
                                                val fallbackBrush = cachedFallbackBrush ?: run {
                                                    val cTop = activeKey.coverTopFraction.coerceIn(0.05f, 0.35f)
                                                    val cBot = activeKey.coverBottomFraction.coerceIn(cTop + 0.18f, 0.85f)
                                                    val cSpan = cBot - cTop
                                                    val topHoldStop = (cTop + (cSpan * 0.16f)).coerceIn(0.06f, 0.45f)
                                                    val midStop = (cTop + (cSpan * 0.50f)).coerceIn(topHoldStop + 0.05f, 0.75f)
                                                    val bottomHoldStop = (cBot - (cSpan * 0.16f)).coerceIn(midStop + 0.05f, 0.92f)
                                                    Brush.verticalGradient(
                                                        0.0f to topColor,
                                                        topHoldStop to topColor,
                                                        midStop to midWashColor,
                                                        bottomHoldStop to bottomColor,
                                                        1.0f to bottomColor
                                                    ).also { cachedFallbackBrush = it }
                                                }
                                                drawRect(brush = fallbackBrush)
                                            }
                                        }
                                        if (lyricsBlend > 0.001f) {
                                            drawRect(brush = lyricsBrush, alpha = lyricsBlend)
                                        }
                                    }
                                }
                            }
                        } else {
                            Modifier.background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        colorScheme.surfaceContainerHigh,
                                        colorScheme.surface
                                    )
                                )
                            )
                        }
                    } else {
                        Modifier
                    }
                )
        ) {
        if (!isModernStyle) {
            AppWallpaperBackdrop(modifier = Modifier.fillMaxSize())
        }
        if (layout.isLandscape || isTabletMode) {
            val isLightAmbientBg = isModernStyle && palette.primaryContentColor == Color(0xFF141416)
            val onToggleInlineLyrics: () -> Unit = {
                val next = !showLyrics
                showLyrics = next
                if (layout.isLandscape) userOverrodeLandscapeLyrics = true
                if (next) showQueueSheet = false
            }
            val onToggleInlineQueue: () -> Unit = {
                val next = !showQueueSheet
                showQueueSheet = next
                if (layout.isLandscape && next) userOverrodeLandscapeLyrics = true
                if (next) showLyrics = false
            }
            val onInlineMoreClick: (() -> Unit)? = if (viewModel != null) {
                { actionSheetSong = song }
            } else {
                null
            }
            val onInlineSleepTimer: (() -> Unit)? = if (viewModel != null) {
                { showSleepTimerDialog = true }
            } else {
                null
            }

            if (layout.isLandscape) {
                TabletLandscapeNowPlaying(
                    song = song,
                    isPlaying = isPlaying,
                    progressFlow = progressFlow,
                    currentPositionMsFlow = currentPositionMsFlow,
                    isLiked = isLiked,
                    isShuffle = isShuffle,
                    repeatMode = repeatMode,
                    queue = queue,
                    queueSource = queueSource,
                    audioSpecsFlow = audioSpecsFlow,
                    audioOutputStateFlow = viewModel?.audioOutputState,
                    isModernStyle = isModernStyle,
                    isLightAmbientBg = isLightAmbientBg,
                    isPhoneLandscape = !isTabletMode,
                    nowPlayingSeekbarStyle = nowPlayingSeekbarStyle,
                    showTrackBadges = nowPlayingShowTrackBadges,
                    showLyrics = showLyrics,
                    showQueue = showQueueSheet,
                    sleepTimerMinutesFlow = sleepTimerMinutesFlow,
                    sleepTimerRemainingSecFlow = sleepTimerRemainingSecFlow,
                    lyricsFontSize = lyricsFontSize,
                    lyricsAlignment = lyricsAlignment,
                    lyricsAutoScroll = lyricsAutoScroll,
                    lyricsDelayConfig = lyricsDelayConfig,
                    songLyricsDelayMs = songLyricsDelayMs,
                    lyricsFetchOptions = lyricsFetchOptions,
                    lyricsCacheVersion = lyricsCacheVersion,
                    marqueeIterations = marqueeIterations,
                    isSheetActive = isSheetActive,
                    palette = palette,
                    heroInk = landscapeHeroInk,
                    hudColors = landscapeHudColors,
                    lyricsPrimaryColor = lyricsPrimaryColor,
                    lyricsSecondaryColor = lyricsSecondaryColor,
                    lyricsBackState = lyricsBackState,
                    queueBackState = queueBackState,
                    viewModel = viewModel,
                    onProgressChange = onProgressChange,
                    onSeekToMs = onSeekToMs,
                    onTogglePlay = onTogglePlay,
                    onStopAndReset = onStopAndReset,
                    onPrevious = onPrevious,
                    onNext = onNext,
                    onToggleLike = onToggleLike,
                    onToggleShuffle = onToggleShuffle,
                    onToggleRepeat = onToggleRepeat,
                    onToggleLyrics = onToggleInlineLyrics,
                    onToggleQueue = onToggleInlineQueue,
                    onSelectSongFromQueue = onSelectSongFromQueue,
                    onReorderQueue = onReorderQueue,
                    onRemoveFromQueue = onRemoveFromQueue,
                    onShowSleepTimer = onInlineSleepTimer,
                    onPathBadgeClick = { showUsbDacStatsSheet = true },
                    onOpenSongAlbum = onOpenSongAlbum,
                    onSongLyricsDelayChange = onSongLyricsDelayChange,
                    onMoreClick = onInlineMoreClick,
                    onDismissRequest = onDismissRequest
                )
            } else {
                val classicWallpaper = LocalAppWallpaperState.current.value
                val classicHasWallpaper = classicWallpaper.enabled && classicWallpaper.hasWallpaper
                val classicTabletFadeSurface = if (!isModernStyle && !classicHasWallpaper) colorScheme.surface else null
                TabletPortraitNowPlaying(
                    song = song,
                    isPlaying = isPlaying,
                    progressFlow = progressFlow,
                    currentPositionMsFlow = currentPositionMsFlow,
                    isLiked = isLiked,
                    isShuffle = isShuffle,
                    repeatMode = repeatMode,
                    queue = queue,
                    queueSource = queueSource,
                    audioSpecsFlow = audioSpecsFlow,
                    audioOutputStateFlow = viewModel?.audioOutputState,
                    isModernStyle = isModernStyle,
                    isLightAmbientBg = isLightAmbientBg,
                    nowPlayingSeekbarStyle = nowPlayingSeekbarStyle,
                    showTrackBadges = nowPlayingShowTrackBadges,
                    showLyrics = showLyrics,
                    showQueue = showQueueSheet,
                    sleepTimerMinutesFlow = sleepTimerMinutesFlow,
                    sleepTimerRemainingSecFlow = sleepTimerRemainingSecFlow,
                    lyricsFontSize = lyricsFontSize,
                    lyricsAlignment = lyricsAlignment,
                    lyricsAutoScroll = lyricsAutoScroll,
                    lyricsDelayConfig = lyricsDelayConfig,
                    songLyricsDelayMs = songLyricsDelayMs,
                    lyricsFetchOptions = lyricsFetchOptions,
                    lyricsCacheVersion = lyricsCacheVersion,
                    marqueeIterations = marqueeIterations,
                    isSheetActive = isSheetActive,
                    palette = palette,
                    topBarPalette = topBarPalette,
                    lyricsPrimaryColor = lyricsPrimaryColor,
                    lyricsSecondaryColor = lyricsSecondaryColor,
                    lyricsEdgeFadeTopColor = classicTabletFadeSurface,
                    lyricsEdgeFadeBottomColor = classicTabletFadeSurface,
                    lyricsBackState = lyricsBackState,
                    queueBackState = queueBackState,
                    viewModel = viewModel,
                    onProgressChange = onProgressChange,
                    onSeekToMs = onSeekToMs,
                    onTogglePlay = onTogglePlay,
                    onStopAndReset = onStopAndReset,
                    onPrevious = onPrevious,
                    onNext = onNext,
                    onToggleLike = onToggleLike,
                    onToggleShuffle = onToggleShuffle,
                    onToggleRepeat = onToggleRepeat,
                    onToggleLyrics = onToggleInlineLyrics,
                    onToggleQueue = onToggleInlineQueue,
                    onSelectSongFromQueue = onSelectSongFromQueue,
                    onReorderQueue = onReorderQueue,
                    onRemoveFromQueue = onRemoveFromQueue,
                    onShowSleepTimer = onInlineSleepTimer,
                    onPathBadgeClick = { showUsbDacStatsSheet = true },
                    onOpenSongAlbum = onOpenSongAlbum,
                    onSongLyricsDelayChange = onSongLyricsDelayChange,
                    onMoreClick = onInlineMoreClick,
                    onDismissRequest = onDismissRequest
                )
            }
        } else {
            val horizontalPad = if (isCompactHeight) 20.dp else 24.dp
            val portraitQueueOuterPad = (horizontalPad - if (isCompactHeight) 16.dp else 18.dp).coerceAtLeast(4.dp)
            val isLightLyricsBg = isModernStyle && lyricsBgArgb != null &&
                ColorUtils.calculateLuminance(lyricsBgArgb) > AMBIENT_LUMINANCE_THRESHOLD
            val portraitQueuePalette = if (isModernStyle) {
                palette.copy(
                    primaryContentColor = lyricsPrimaryColor,
                    secondaryContentColor = lyricsSecondaryColor
                )
            } else {
                palette
            }
            val portraitMetadataPalette = if (
                (showLyrics || showQueueSheet) &&
                isModernStyle &&
                edgePalette != null &&
                lyricsBgArgb != null
            ) {
                palette.copy(
                    primaryContentColor = lyricsPrimaryColor,
                    secondaryContentColor = lyricsSecondaryColor
                )
            } else {
                palette
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (isModernStyle) {
                            Modifier
                        } else {
                            Modifier.windowInsetsPadding(safeInsets)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isModernStyle) {
                    val density = LocalDensity.current
                    val nominalMetaReservePx = with(density) {
                        (if (isCompactHeight) 75.sp else 80.sp).roundToPx() +
                            (if (isCompactHeight) 10.dp else 15.dp).roundToPx()
                    }
                    ModernPortraitFixedCoverLayout(
                        nominalMetaReservePx = nominalMetaReservePx,
                        centerMetaBlock = !nowPlayingShowTrackBadges,
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .fillMaxSize()
                            .padding(bottom = if (isCompactHeight) 8.dp else 12.dp),
                        topBar = {
                            NowPlayingTopBar(
                                albumTitle = localizedAlbumName(song.album),
                                marqueeIterations = marqueeIterations,
                                palette = topBarPalette,
                                onDismissRequest = onDismissRequest,
                                onMoreClick = if (viewModel != null) { { actionSheetSong = song } } else null,
                                compact = false,
                                modifier = Modifier
                                    .windowInsetsPadding(paneTopHorizontalInsets())
                                    .padding(start = horizontalPad, end = horizontalPad, top = 2.dp)
                            )
                        },
                        coverSlot = {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .onPlaced { coords ->
                                        coverSlotCoordsRef[0] = coords
                                        if (needsPhoneCoverMeasurement) {
                                            updateCoverFractions()
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .zIndex(if (activePortraitSlot == PortraitCenterSlot.COVER) 1f else 0f)
                                        .focusProperties { canFocus = activePortraitSlot == PortraitCenterSlot.COVER }
                                        .graphicsLayer {
                                            val p = coverProgressState.value.coerceIn(0f, 1f)
                                            alpha = p
                                            translationX = if (p <= 0.001f) 100_000f else 0f
                                        }
                                ) {
                                    NowPlayingModernCover(
                                        song = song,
                                        blendStyle = nowPlayingBlendStyle,
                                        modifier = Modifier.fitFullBleedPortraitCover()
                                    )
                                }
                            }
                        },
                        overlaySlot = {
                            Box(modifier = Modifier.fillMaxSize()) {
                                if (hasOpenedLyrics) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .zIndex(if (activePortraitSlot == PortraitCenterSlot.LYRICS) 1f else 0f)
                                            .focusProperties { canFocus = activePortraitSlot == PortraitCenterSlot.LYRICS }
                                            .graphicsLayer {
                                                val p = lyricsProgressState.value.coerceIn(0f, 1f)
                                                alpha = p
                                                translationY = if (p <= 0.001f) 100_000f else 0f
                                            }
                                    ) {
                                        NowPlayingLyricsPanel(
                                            song = song,
                                            currentPositionMsFlow = currentPositionMsFlow,
                                            isActive = isSheetActive && isPortraitLyricsVisible,
                                            isPlaying = isPlaying,
                                            isCompact = isCompactHeight,
                                            onSeekToMs = onSeekToMs,
                                            fontSizeMode = lyricsFontSize,
                                            alignmentMode = lyricsAlignment,
                                            autoScrollEnabled = lyricsAutoScroll,
                                            delayConfig = lyricsDelayConfig,
                                            songSyncDelayMs = songLyricsDelayMs,
                                            onSongSyncDelayChange = onSongLyricsDelayChange,
                                            fetchOptions = lyricsFetchOptions,
                                            lyricsCacheVersion = lyricsCacheVersion,
                                            onLyricsCacheUpdated = { viewModel?.refreshLyricsCacheSize() },
                                            primaryContentColor = lyricsPrimaryColor,
                                            secondaryContentColor = lyricsSecondaryColor,
                                            accentColor = palette.accentColor,
                                            chipContainerColor = palette.chipContainerColor,
                                            chipContentColor = palette.chipContentColor,
                                            edgeFadeTopColor = null,
                                            edgeFadeBottomColor = null,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(horizontal = horizontalPad)
                                                .predictiveBackInline(lyricsBackState)
                                        )
                                    }
                                }
                                if (hasOpenedQueue) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .zIndex(if (activePortraitSlot == PortraitCenterSlot.QUEUE) 1f else 0f)
                                            .focusProperties { canFocus = activePortraitSlot == PortraitCenterSlot.QUEUE }
                                            .graphicsLayer {
                                                val p = queueProgressState.value.coerceIn(0f, 1f)
                                                alpha = p
                                                translationY = if (p <= 0.001f) 100_000f else 0f
                                            }
                                    ) {
                                        TabletInlineQueuePanel(
                                            song = song,
                                            isPlaying = isPlaying,
                                            queue = queue,
                                            queueSource = queueSource,
                                            isActive = isSheetActive && isPortraitQueueVisible,
                                            isShuffle = isShuffle,
                                            isModernStyle = true,
                                            isLightAmbientBg = isLightLyricsBg,
                                            palette = portraitQueuePalette,
                                            viewModel = viewModel,
                                            bottomExtraPadding = 8.dp,
                                            onSelectSongFromQueue = onSelectSongFromQueue,
                                            onReorderQueue = onReorderQueue,
                                            onRemoveFromQueue = onRemoveFromQueue,
                                            isCompactRows = isCompactHeight,
                                            borderless = true,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(
                                                    horizontal = portraitQueueOuterPad,
                                                    vertical = if (isCompactHeight) 4.dp else 12.dp
                                                )
                                                .predictiveBackInline(queueBackState)
                                        )
                                    }
                                }
                            }
                        },
                        metaBlock = {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = horizontalPad)
                            ) {
                                if (nowPlayingShowTrackBadges) {
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        NowPlayingAudioBadgesSlot(
                                            song = song,
                                            audioSpecsFlow = audioSpecsFlow,
                                            audioOutputStateFlow = viewModel?.audioOutputState,
                                            isActive = isSheetActive,
                                            isCompactHeight = isCompactHeight,
                                            palette = palette,
                                            onPathBadgeClick = { showUsbDacStatsSheet = true }
                                        )
                                    }
                                }

                                NowPlayingMetadataBlock(
                                    song = song,
                                    marqueeIterations = marqueeIterations,
                                    isCompact = isCompactHeight,
                                    palette = portraitMetadataPalette,
                                    onClick = onOpenSongAlbum
                                )
                            }
                        },
                        lowerControls = {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = horizontalPad)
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
                                    isCompact = isCompactHeight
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
                                    isCompact = isCompactHeight
                                )

                                NowPlayingUtilityButtons(
                                    isLiked = isLiked,
                                    showLyrics = showLyrics,
                                    showQueueSheet = showQueueSheet,
                                    sleepTimerMinutes = 0,
                                    sleepTimerRemainingSecFlow = sleepTimerRemainingSecFlow,
                                    isSheetActive = isSheetActive,
                                    palette = palette,
                                    onToggleLyrics = {
                                        val next = !showLyrics
                                        showLyrics = next
                                        if (next) showQueueSheet = false
                                    },
                                    onToggleLike = onToggleLike,
                                    onShowSleepTimer = if (viewModel != null) { { showSleepTimerDialog = true } } else null,
                                    onShowQueue = {
                                        val next = !showQueueSheet
                                        showQueueSheet = next
                                        if (next) showLyrics = false
                                    },
                                    isCompact = isCompactHeight,
                                    sleepTimerMinutesFlow = sleepTimerMinutesFlow,
                                    modifier = Modifier.windowInsetsPadding(
                                        safeInsets.only(WindowInsetsSides.Bottom)
                                    )
                                )
                            }
                        }
                    )
                } else {
                    val classicWallpaper = LocalAppWallpaperState.current.value
                    val classicHasWallpaper = classicWallpaper.enabled && classicWallpaper.hasWallpaper
                    val classicFadeSurface = if (!classicHasWallpaper) colorScheme.surface else null
                    Column(
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .fillMaxSize()
                            .padding(top = 2.dp, bottom = if (isCompactHeight) 8.dp else 12.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        NowPlayingTopBar(
                            albumTitle = localizedAlbumName(song.album),
                            marqueeIterations = marqueeIterations,
                            palette = palette,
                            onDismissRequest = onDismissRequest,
                            onMoreClick = if (viewModel != null) { { actionSheetSong = song } } else null,
                            compact = false,
                            fadeOverlayColor = classicFadeSurface,
                            modifier = Modifier.padding(horizontal = horizontalPad)
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(vertical = if (isCompactHeight) 4.dp else 12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .zIndex(if (activePortraitSlot == PortraitCenterSlot.COVER) 1f else 0f)
                                    .focusProperties { canFocus = activePortraitSlot == PortraitCenterSlot.COVER }
                                    .graphicsLayer {
                                        val p = coverProgressState.value.coerceIn(0f, 1f)
                                        alpha = p
                                        translationX = if (p <= 0.001f) 100_000f else 0f
                                    }
                            ) {
                                NowPlayingCoverCard(
                                    song = song,
                                    isPlaying = isPlaying,
                                    isCompact = isCompactHeight,
                                    isLandscape = false,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = horizontalPad)
                                )
                            }
                            if (hasOpenedLyrics) {
                                val wallpaperState = LocalAppWallpaperState.current.value
                                val hasWallpaper = wallpaperState.enabled && wallpaperState.hasWallpaper
                                val classicSurface = if (!hasWallpaper) colorScheme.surface else null
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(if (activePortraitSlot == PortraitCenterSlot.LYRICS) 1f else 0f)
                                        .focusProperties { canFocus = activePortraitSlot == PortraitCenterSlot.LYRICS }
                                        .graphicsLayer {
                                            val p = lyricsProgressState.value.coerceIn(0f, 1f)
                                            alpha = p
                                            translationY = if (p <= 0.001f) 100_000f else 0f
                                        }
                                ) {
                                    NowPlayingLyricsPanel(
                                        song = song,
                                        currentPositionMsFlow = currentPositionMsFlow,
                                        isActive = isSheetActive && isPortraitLyricsVisible,
                                        isPlaying = isPlaying,
                                        isCompact = isCompactHeight,
                                        onSeekToMs = onSeekToMs,
                                        fontSizeMode = lyricsFontSize,
                                        alignmentMode = lyricsAlignment,
                                        autoScrollEnabled = lyricsAutoScroll,
                                        delayConfig = lyricsDelayConfig,
                                        songSyncDelayMs = songLyricsDelayMs,
                                        onSongSyncDelayChange = onSongLyricsDelayChange,
                                        fetchOptions = lyricsFetchOptions,
                                        lyricsCacheVersion = lyricsCacheVersion,
                                        onLyricsCacheUpdated = { viewModel?.refreshLyricsCacheSize() },
                                        primaryContentColor = palette.primaryContentColor,
                                        secondaryContentColor = palette.secondaryContentColor,
                                        accentColor = palette.accentColor,
                                        chipContainerColor = palette.chipContainerColor,
                                        chipContentColor = palette.chipContentColor,
                                        edgeFadeTopColor = classicSurface,
                                        edgeFadeBottomColor = classicSurface,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = horizontalPad)
                                            .predictiveBackInline(lyricsBackState)
                                    )
                                }
                            }
                            if (hasOpenedQueue) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(if (activePortraitSlot == PortraitCenterSlot.QUEUE) 1f else 0f)
                                        .focusProperties { canFocus = activePortraitSlot == PortraitCenterSlot.QUEUE }
                                        .graphicsLayer {
                                            val p = queueProgressState.value.coerceIn(0f, 1f)
                                            alpha = p
                                            translationY = if (p <= 0.001f) 100_000f else 0f
                                        }
                                ) {
                                    TabletInlineQueuePanel(
                                        song = song,
                                        isPlaying = isPlaying,
                                        queue = queue,
                                        queueSource = queueSource,
                                        isActive = isSheetActive && isPortraitQueueVisible,
                                        isShuffle = isShuffle,
                                        isModernStyle = false,
                                        isLightAmbientBg = false,
                                        palette = palette,
                                        viewModel = viewModel,
                                        bottomExtraPadding = 8.dp,
                                        onSelectSongFromQueue = onSelectSongFromQueue,
                                        onReorderQueue = onReorderQueue,
                                        onRemoveFromQueue = onRemoveFromQueue,
                                        isCompactRows = isCompactHeight,
                                        borderless = true,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = portraitQueueOuterPad)
                                            .predictiveBackInline(queueBackState)
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = horizontalPad)
                        ) {
                            if (nowPlayingShowTrackBadges) {
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    NowPlayingAudioBadgesSlot(
                                        song = song,
                                        audioSpecsFlow = audioSpecsFlow,
                                        audioOutputStateFlow = viewModel?.audioOutputState,
                                        isActive = isSheetActive,
                                        isCompactHeight = isCompactHeight,
                                        palette = palette,
                                        onPathBadgeClick = { showUsbDacStatsSheet = true }
                                    )
                                }
                            }

                            NowPlayingMetadataBlock(
                                song = song,
                                marqueeIterations = marqueeIterations,
                                isCompact = isCompactHeight,
                                palette = portraitMetadataPalette,
                                onClick = onOpenSongAlbum,
                                fadeOverlayColor = classicFadeSurface,
                                modifier = if (!nowPlayingShowTrackBadges) {
                                    Modifier.padding(vertical = if (isCompactHeight) 6.dp else 10.dp)
                                } else {
                                    Modifier
                                }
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
                                isCompact = isCompactHeight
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
                                isCompact = isCompactHeight
                            )

                            NowPlayingUtilityButtons(
                                isLiked = isLiked,
                                showLyrics = showLyrics,
                                showQueueSheet = showQueueSheet,
                                sleepTimerMinutes = 0,
                                sleepTimerRemainingSecFlow = sleepTimerRemainingSecFlow,
                                isSheetActive = isSheetActive,
                                palette = palette,
                                onToggleLyrics = {
                                    val next = !showLyrics
                                    showLyrics = next
                                    if (next) showQueueSheet = false
                                },
                                onToggleLike = onToggleLike,
                                onShowSleepTimer = if (viewModel != null) { { showSleepTimerDialog = true } } else null,
                                onShowQueue = {
                                    val next = !showQueueSheet
                                    showQueueSheet = next
                                    if (next) showLyrics = false
                                },
                                isCompact = isCompactHeight,
                                sleepTimerMinutesFlow = sleepTimerMinutesFlow,
                            )
                        }
                    }
                }
            }
        }
        }
    }

    PredictiveBackEffect(
        enabled = isSheetActive && showLyrics && !showQueueSheet,
        state = lyricsBackState,
        onBack = {
            showLyrics = false
            if (layout.isLandscape) userOverrodeLandscapeLyrics = true
        }
    )

    // Inline queue intercepts Back before dismissing NowPlayingSheet
    PredictiveBackEffect(
        enabled = isSheetActive && showQueueSheet,
        state = queueBackState,
        onBack = { showQueueSheet = false }
    )

    if (showSleepTimerDialog && viewModel != null) {
        SleepTimerClockDialog(
            viewModel = viewModel,
            onDismissRequest = { showSleepTimerDialog = false }
        )
    }

    if (showUsbDacStatsSheet) {
        val liveDiagnosticsState = viewModel?.audioOutputDiagnosticsState?.collectWhenActive(true)?.value
            ?: remember(song.id) {
                buildAudioOutputUiState(
                    AudioSpecsHelper.getFastFallbackSpecs(song),
                    UsbDacManager.state.value
                )
            }
        UsbDacStatisticsBottomSheet(
            audioOutputState = liveDiagnosticsState,
            onRefresh = {
                viewModel?.refreshUsbDacTelemetry() ?: UsbDacManager.refreshStreamTelemetry()
            },
            onDismissRequest = { showUsbDacStatsSheet = false }
        )
    }

    val pinnedActionSong = actionSheetSong
    if (pinnedActionSong != null && viewModel != null) {
        SongActionBottomSheet(
            song = pinnedActionSong,
            viewModel = viewModel,
            onDismissRequest = { actionSheetSong = null },
            onNavigateToAlbum = { albumId ->
                actionSheetSong = null
                onDismissRequest()
                onNavigateToAlbum?.invoke(albumId)
            },
            onNavigateToArtist = { artistName ->
                actionSheetSong = null
                onDismissRequest()
                onNavigateToArtist?.invoke(artistName)
            },
            showPlayNow = false,
            showPlayNext = false,
            showAddToQueue = false
        )
    }
    }
}
