/** MainScreenComponents — Detail stack routing, MiniPlayer & NowPlaying slots, USB DAC volume HUD, and leaf effects. */
package com.quandot.musicplayer.navigation

import android.content.res.Resources
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.audio.BackupOperationEvent
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.UsbDacManager
import com.quandot.musicplayer.core.audio.UsbDacState
import com.quandot.musicplayer.core.audio.buildAudioOutputUiState
import com.quandot.musicplayer.core.common.BackupErrorKind
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.designsystem.color.AlbumColorPaletteCache
import com.quandot.musicplayer.core.designsystem.color.MonetFallbackPaletteSpec
import com.quandot.musicplayer.core.designsystem.color.buildAlbumColorKey
import com.quandot.musicplayer.core.designsystem.color.resolveAndCacheAlbumColorPalette
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtCacheVersion
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtManager
import com.quandot.musicplayer.core.designsystem.components.MiniPlayer
import com.quandot.musicplayer.core.designsystem.components.PortraitBackdropBitmapCache
import com.quandot.musicplayer.core.designsystem.components.PortraitBackdropKey
import com.quandot.musicplayer.core.designsystem.components.getOrBakePortraitBackdropBitmap
import com.quandot.musicplayer.feature.library.ui.AlbumDetailScreen
import com.quandot.musicplayer.feature.library.ui.ArtistDetailScreen
import com.quandot.musicplayer.feature.library.ui.FolderDetailScreen
import com.quandot.musicplayer.feature.library.ui.GenreDetailScreen
import com.quandot.musicplayer.feature.library.ui.PlaylistDetailScreen
import com.quandot.musicplayer.feature.library.ui.YearDetailScreen
import com.quandot.musicplayer.feature.nowplaying.ui.DEFAULT_COVER_BOTTOM_FRACTION
import com.quandot.musicplayer.feature.nowplaying.ui.DEFAULT_COVER_TOP_FRACTION
import com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSharedColorBridge
import com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSheet
import com.quandot.musicplayer.feature.nowplaying.ui.rememberSharedNowPlayingMiniColors

import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalAppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalIsDarkTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverSlot
import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverState
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.parallaxUnderlay
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberParallaxSlideOverState
import com.quandot.musicplayer.core.designsystem.theme.resolveDynamicColorSchemes
import com.quandot.musicplayer.core.model.KeepScreenOnMode
import com.quandot.musicplayer.core.model.NowPlayingStyle
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.resolveKeepScreenOn

// ═══ Detail Stack Routing ═══

@Composable
internal fun DetailStackOverlay(
    viewModel: MusicViewModel,
    isTabActive: Boolean,
    stack: List<DetailStackEntry>,
    parallaxTracker: DetailStackParallaxTracker,
    onPushRoute: (DetailRoute) -> Unit,
    onPopEntry: (Int) -> Unit,
) {
    val mountedEntries = remember { mutableStateListOf<DetailStackEntry>().apply { addAll(stack) } }
    val initialUids = remember { stack.mapTo(HashSet(stack.size)) { it.uid } }

    LaunchedEffect(stack) {
        for (entry in stack) {
            if (mountedEntries.none { it.uid == entry.uid }) {
                mountedEntries.add(entry)
            }
        }
    }

    val displayEntries = reconcileDetailDisplayEntries(
        mountedEntries = mountedEntries.toList(),
        activeStack = stack,
    )
    val activeUids = remember(stack) { stack.mapTo(HashSet(stack.size)) { it.uid } }
    val topUid = stack.lastOrNull()?.uid
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    displayEntries.forEachIndexed { index, entry ->
        key(entry.uid) {
            val isInStack = entry.uid in activeUids
            val slotState = rememberParallaxSlideOverState(
                initialOpen = (entry.uid in initialUids) || entry.skipEnterAnimation,
            )

            SideEffect { parallaxTracker.register(entry.uid, slotState) }
            DisposableEffect(entry.uid) {
                onDispose { parallaxTracker.unregister(entry.uid) }
            }
            LaunchedEffect(entry.uid, isInStack) {
                if (!isInStack) {
                    snapshotFlow { slotState.progress }.first { it <= BASE_LAYER_HIDE_EPSILON }
                    mountedEntries.removeAll { it.uid == entry.uid }
                }
            }

            val underlayModifier = Modifier
                .fillMaxSize()
                .parallaxUnderlay(isRtl = isRtl) { parallaxTracker.underlayProgressAbove(displayEntries, index) }

            DetailStackSlot(
                entry = entry,
                isInStack = isInStack,
                isTop = isTabActive && (topUid == entry.uid),
                slotState = slotState,
                viewModel = viewModel,
                modifier = underlayModifier,
                onPushRoute = onPushRoute,
                onPop = { onPopEntry(entry.uid) },
            )
        }
    }
}

@Composable
private fun DetailStackSlot(
    entry: DetailStackEntry,
    isInStack: Boolean,
    isTop: Boolean,
    slotState: ParallaxSlideOverState,
    viewModel: MusicViewModel,
    onPushRoute: (DetailRoute) -> Unit,
    onPop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDetailVisibleOnTop = LocalScreenVisible.current && isTop
    CompositionLocalProvider(LocalScreenVisible provides isDetailVisibleOnTop) {
        when (val route = entry.route) {
            is DetailRoute.Album -> DetailRouteSlot(
                routeKey = route.albumId,
                isInStack = isInStack,
                isTop = isTop,
                slotState = slotState,
                viewModel = viewModel,
                flow = viewModel.albums,
                selector = { albums -> albums.find { it.id == route.albumId } },
                modifier = modifier,
                onPop = onPop,
            ) { album ->
                AlbumDetailScreen(
                    album = album,
                    viewModel = viewModel,
                    onBackClick = onPop,
                    animateEntryFade = !entry.skipEnterAnimation,
                ) { artistName ->
                    val target = artistName.trim()
                    val hasArtist = viewModel.artists.value.any { (_, name) ->
                        (name == target) || (isUnknownArtistName(target) && isUnknownArtistName(name))
                    }
                    if (hasArtist) {
                        onPushRoute(DetailRoute.Artist(target))
                    }
                }
            }

            is DetailRoute.Artist -> DetailRouteSlot(
                routeKey = route.artistName,
                isInStack = isInStack,
                isTop = isTop,
                slotState = slotState,
                viewModel = viewModel,
                flow = viewModel.artists,
                selector = { artists ->
                    val target = route.artistName.trim()
                    artists.find { it.name == target }
                        ?: if (isUnknownArtistName(target)) artists.find { isUnknownArtistName(it.name) } else null
                },
                modifier = modifier,
                onPop = onPop,
            ) { artist ->
                ArtistDetailScreen(
                    artist = artist,
                    viewModel = viewModel,
                    onBackClick = onPop,
                    onNavigateToAlbum = { album -> onPushRoute(DetailRoute.Album(album.id)) },
                )
            }

            is DetailRoute.Folder -> DetailRouteSlot(
                routeKey = route.folderPath,
                isInStack = isInStack,
                isTop = isTop,
                slotState = slotState,
                viewModel = viewModel,
                flow = viewModel.folders,
                selector = { folders -> folders.find { it.path == route.folderPath } },
                modifier = modifier,
                onPop = onPop,
            ) { folder ->
                FolderDetailScreen(
                    folder = folder,
                    viewModel = viewModel,
                    onBackClick = onPop,
                )
            }

            is DetailRoute.Genre -> DetailRouteSlot(
                routeKey = route.genreName,
                isInStack = isInStack,
                isTop = isTop,
                slotState = slotState,
                viewModel = viewModel,
                flow = viewModel.genres,
                selector = { genres -> genres.find { it.name.equals(route.genreName, ignoreCase = true) } },
                modifier = modifier,
                onPop = onPop,
            ) { genre ->
                GenreDetailScreen(
                    genre = genre,
                    viewModel = viewModel,
                    onBackClick = onPop,
                )
            }

            is DetailRoute.Year -> DetailRouteSlot(
                routeKey = route.year,
                isInStack = isInStack,
                isTop = isTop,
                slotState = slotState,
                viewModel = viewModel,
                flow = viewModel.yearGroups,
                selector = { years -> years.find { it.year == route.year } },
                modifier = modifier,
                onPop = onPop,
            ) { yearGroup ->
                YearDetailScreen(
                    yearGroup = yearGroup,
                    viewModel = viewModel,
                    onBackClick = onPop,
                )
            }

            is DetailRoute.Playlist -> DetailRouteSlot(
                routeKey = route.playlistId,
                isInStack = isInStack,
                isTop = isTop,
                slotState = slotState,
                viewModel = viewModel,
                flow = viewModel.playlists,
                selector = { playlists -> playlists.find { it.id == route.playlistId } },
                modifier = modifier,
                onPop = onPop,
            ) { playlist ->
                PlaylistDetailScreen(
                    playlist = playlist,
                    viewModel = viewModel,
                    onBackClick = onPop,
                )
            }
        }
    }
}

@Composable
private fun <T : Any> DetailRouteSlot(
    routeKey: Any,
    isInStack: Boolean,
    isTop: Boolean,
    slotState: ParallaxSlideOverState,
    viewModel: MusicViewModel,
    flow: StateFlow<List<T>>,
    selector: (List<T>) -> T?,
    modifier: Modifier,
    onPop: () -> Unit,
    content: @Composable (T) -> Unit,
) {
    val hasResolvedOnceRef = remember { booleanArrayOf(false) }
    val collectActive = isInStack && (isTop || !hasResolvedOnceRef[0])
    val selectedTarget = if (isInStack) {
        val items by flow.collectWhenActive(collectActive)
        remember(items, routeKey) { selector(items) }
    } else {
        null
    }
    if (selectedTarget != null && !hasResolvedOnceRef[0]) {
        SideEffect { hasResolvedOnceRef[0] = true }
    }

    AutoPopMissingDetailTarget(
        isInStack = isInStack,
        target = selectedTarget,
        slotState = slotState,
        viewModel = viewModel,
        onPop = onPop,
    )

    ParallaxSlideOverSlot(
        target = selectedTarget,
        state = slotState,
        onBack = onPop,
        backEnabled = isTop,
    ) { resolved ->
        Box(modifier = modifier) {
            content(resolved)
        }
    }
}

@Composable
private fun AutoPopMissingDetailTarget(
    isInStack: Boolean,
    target: Any?,
    slotState: ParallaxSlideOverState,
    viewModel: MusicViewModel,
    onPop: () -> Unit,
) {
    val hasSeenTargetRef = remember { booleanArrayOf(target != null) }
    if (target != null) {
        if (!hasSeenTargetRef[0]) {
            SideEffect { hasSeenTargetRef[0] = true }
        }
        return
    }
    if (!isInStack) return

    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val hasSongs by remember(viewModel) {
        viewModel.allSongs.map { it.isNotEmpty() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = remember(viewModel) { viewModel.allSongs.value.isNotEmpty() })

    LaunchedEffect(isScanning, hasSongs) {
        if (hasSeenTargetRef[0]) {
            onPop()
            return@LaunchedEffect
        }
        if (!isScanning && !hasSongs) {
            delay(MISSING_DETAIL_GRACE_MS.milliseconds)
        }
        if (!isScanning || hasSongs) {
            slotState.snapClosed()
            onPop()
        }
    }
}

// ═══ MiniPlayer & NowPlaying Slots ═══

@Composable
internal fun MiniPlayerHost(
    viewModel: MusicViewModel,
    onClick: () -> Unit,
    isActive: Boolean,
    isPrewarmAllowed: Boolean,
    showPreviousButton: Boolean,
    contentWindowInsets: WindowInsets,
    modifier: Modifier = Modifier,
    sharedColorBridge: NowPlayingSharedColorBridge? = null,
) {
    val song by viewModel.currentSong.collectWhenActive(isActive)
    val isPlaying by viewModel.isPlaying.collectWhenActive(isActive)
    val nowPlayingStyle by viewModel.nowPlayingStyle.collectWhenActive(isActive)
    val audioReactiveBg by viewModel.nowPlayingAudioReactiveBg.collectWhenActive(isActive)
    val isLandscape = rememberAdaptiveLayoutInfo().isLandscape
    val sharedMiniColors = rememberSharedNowPlayingMiniColors(
        song = song,
        isActive = isActive,
        isModernStyle = nowPlayingStyle == NowPlayingStyle.MODERN,
        isAudioReactiveBg = audioReactiveBg,
        isLandscape = isLandscape,
        sharedBridge = sharedColorBridge,
    )

    if (isPrewarmAllowed && (song != null)) {
        NowPlayingArtworkPrewarmEffect(
            viewModel = viewModel,
            song = song,
        )
    }

    val onTogglePlay = remember(viewModel) { { viewModel.togglePlayPause() } }
    val onStopAndReset = remember(viewModel) { { viewModel.stopAndReset() } }
    val onPrevious = remember(viewModel) { { viewModel.skipPrevious() } }
    val onNext = remember(viewModel) { { viewModel.skipNext() } }

    MiniPlayer(
        song = song,
        isPlaying = isPlaying,
        progressFlow = viewModel.playbackProgress,
        durationFlow = viewModel.currentDuration,
        onTogglePlay = onTogglePlay,
        onStopAndReset = onStopAndReset,
        onPrevious = onPrevious,
        onNext = onNext,
        onClick = onClick,
        isActive = isActive,
        showPreviousButton = showPreviousButton,
        contentWindowInsets = contentWindowInsets,
        colorPalette = sharedMiniColors,
        modifier = modifier,
    )
}

@Composable
private fun NowPlayingArtworkPrewarmEffect(
    viewModel: MusicViewModel,
    song: Song?,
) {
    val artManager = LocalAlbumArtManager.current ?: return
    val artCacheVersion = LocalAlbumArtCacheVersion.current?.value ?: 0L
    val colorTheme = LocalAppColorTheme.current
    val isDarkTheme = LocalIsDarkTheme.current
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val monetFallback = remember(colorTheme, context, configuration, isDarkTheme) {
        if (colorTheme != AppColorTheme.MONET) {
            null
        } else {
            resolveDynamicColorSchemes(context)?.let { (darkScheme, lightScheme) ->
                MonetFallbackPaletteSpec(darkScheme, lightScheme, isDarkTheme)
            }
        }
    }
    val monetSignature = monetFallback?.signature ?: 0
    val latestSong by rememberUpdatedState(song)

    LaunchedEffect(song?.id, song?.albumId, colorTheme, monetSignature, artCacheVersion, artManager) {
        val currentSong = latestSong ?: return@LaunchedEffect
        delay(MINI_PLAYER_PREWARM_DELAY_MS.milliseconds)
        val isModernStyle = viewModel.nowPlayingStyle.value == NowPlayingStyle.MODERN
        val request = currentSong.toAlbumArtRequest()
        if (artManager.getFromL1(request.albumKey, ArtResolutionBucket.ULTRA_RES) == null) {
            artManager.loadEntry(request, ArtResolutionBucket.ULTRA_RES, isPriority = false)
        }
        if (!isModernStyle) return@LaunchedEffect
        val colorKey = buildAlbumColorKey(artCacheVersion, request.albumKey, colorTheme, monetSignature)
        val palette = AlbumColorPaletteCache.get(colorKey)
            ?: resolveAndCacheAlbumColorPalette(artManager, currentSong, artCacheVersion, colorTheme, monetFallback)
        if (!viewModel.nowPlayingAudioReactiveBg.value) {
            val backdropKey = PortraitBackdropKey(
                edgePalette = palette.edges,
                coverTopFraction = DEFAULT_COVER_TOP_FRACTION,
                coverBottomFraction = DEFAULT_COVER_BOTTOM_FRACTION,
            )
            if (PortraitBackdropBitmapCache.get(backdropKey) == null) {
                getOrBakePortraitBackdropBitmap(backdropKey)
            }
        }
    }
}

@Composable
internal fun NowPlayingOverlaySlot(
    isSheetActive: Boolean,
    isSheetOpen: Boolean,
    isSheetSettled: Boolean,
    backEnabled: Boolean,
    viewModel: MusicViewModel,
    onDragDismissFractionChanged: (Float) -> Unit,
    onDragDismissHandoff: (Float, Float) -> Unit = { _, _ -> },
    onSystemBarsDarkOverrideChanged: (Boolean?, Boolean?) -> Unit,
    onDismissRequest: () -> Unit,
    onNavigateToAlbum: (Long) -> Unit,
    onNavigateToArtist: (String) -> Unit,
    onNavigateToUsbDacStats: () -> Unit,
    sharedColorBridge: NowPlayingSharedColorBridge? = null,
) {
    val song by viewModel.currentSong.collectWhenActive(isSheetActive)
    val isPlaying by viewModel.isPlaying.collectWhenActive(isSheetActive)
    val current = song ?: return
    val frozenSongRef = remember { arrayOf(current) }
    val frozenPlayingRef = remember { booleanArrayOf(isPlaying) }
    val activeSong = if (isSheetActive) current else frozenSongRef[0]
    val activeIsPlaying = if (isSheetActive) isPlaying else frozenPlayingRef[0]
    if (isSheetActive) {
        SideEffect {
            frozenSongRef[0] = current
            frozenPlayingRef[0] = isPlaying
        }
    }

    val isLiked by viewModel.isLiked.collectWhenActive(isSheetActive)
    val isShuffle by viewModel.isShuffle.collectWhenActive(isSheetActive)
    val repeatMode by viewModel.repeatMode.collectWhenActive(isSheetActive)
    val currentQueue by viewModel.currentQueue.collectWhenActive(isSheetSettled)
    val queueSource by viewModel.queueSource.collectWhenActive(isSheetActive)

    val onProgressChange = remember(viewModel) { { progress: Float -> viewModel.seekToProgress(progress) } }
    val onTogglePlay = remember(viewModel) { { viewModel.togglePlayPause() } }
    val onStopAndReset = remember(viewModel) { { viewModel.stopAndReset() } }
    val onPrevious = remember(viewModel) { { viewModel.skipPrevious() } }
    val onNext = remember(viewModel) { { viewModel.skipNext() } }
    val onToggleLike = remember(viewModel) { { viewModel.toggleLike() } }
    val onToggleShuffle = remember(viewModel) { { viewModel.toggleShuffle() } }
    val onToggleRepeat = remember(viewModel) { { viewModel.toggleRepeat() } }
    val onSelectFromQueue = remember(viewModel) { { selected: Song -> viewModel.playSongFromQueue(selected) } }
    val onReorderQueue = remember(viewModel) { { from: Int, to: Int -> viewModel.reorderQueue(from, to) } }
    val onRemoveFromQueue = remember(viewModel) { { removed: Song -> viewModel.removeFromQueue(removed) } }

    NowPlayingSheet(
        song = activeSong,
        audioSpecsFlow = viewModel.currentAudioSpecs,
        isPlaying = activeIsPlaying,
        progressFlow = viewModel.playbackProgress,
        currentPositionMsFlow = viewModel.currentPosition,
        isLiked = isLiked,
        isShuffle = isShuffle,
        repeatMode = repeatMode,
        queue = currentQueue,
        queueSource = queueSource,
        onProgressChange = onProgressChange,
        onTogglePlay = onTogglePlay,
        onStopAndReset = onStopAndReset,
        onPrevious = onPrevious,
        onNext = onNext,
        onToggleLike = onToggleLike,
        onToggleShuffle = onToggleShuffle,
        onToggleRepeat = onToggleRepeat,
        onSelectSongFromQueue = onSelectFromQueue,
        onReorderQueue = onReorderQueue,
        onRemoveFromQueue = onRemoveFromQueue,
        onDismissRequest = onDismissRequest,
        onDragDismissFractionChanged = onDragDismissFractionChanged,
        onDragDismissHandoff = onDragDismissHandoff,
        onSystemBarsDarkOverrideChanged = onSystemBarsDarkOverrideChanged,
        viewModel = viewModel,
        onNavigateToAlbum = onNavigateToAlbum,
        onNavigateToArtist = onNavigateToArtist,
        onNavigateToUsbDacStats = onNavigateToUsbDacStats,
        isSheetActive = isSheetActive,
        isSheetOpen = isSheetOpen,
        isSheetSettled = isSheetSettled,
        backEnabled = backEnabled,
        sharedColorBridge = sharedColorBridge,
    )
}

// ═══ USB DAC Volume HUD ═══

@Immutable
internal data class VolumeHudSnapshot(
    val volumeHudTick: Long,
    val volumeStep: Int,
    val maxVolumeSteps: Int,
    val isMuted: Boolean,
    val routeLabel: String,
    val isDacReady: Boolean,
)

@Immutable
private data class VolumeHudTrigger(
    val volumeHudTick: Long,
    val isDacReady: Boolean,
)

internal fun UsbDacState.toVolumeHudSnapshot(): VolumeHudSnapshot = VolumeHudSnapshot(
    volumeHudTick = volumeHudTick,
    volumeStep = volumeStep,
    maxVolumeSteps = maxVolumeSteps,
    isMuted = isMuted || (volumeStep <= 0),
    routeLabel = buildAudioOutputUiState(sourceSpecs = "", dac = this).audioPathBadge,
    isDacReady = isUsbDacStatusReady(status),
)

@Composable
internal fun BitPerfectVolumeHud(
    modifier: Modifier = Modifier,
) {
    val initialTrigger = remember {
        val current = UsbDacManager.state.value
        VolumeHudTrigger(
            volumeHudTick = current.volumeHudTick,
            isDacReady = isUsbDacStatusReady(current.status),
        )
    }
    val trigger by remember {
        UsbDacManager.state
            .map { VolumeHudTrigger(it.volumeHudTick, isUsbDacStatusReady(it.status)) }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = initialTrigger)

    var visible by remember { mutableStateOf(value = false) }
    var isSliding by remember { mutableStateOf(value = false) }
    var consumedHudTick by rememberSaveable { mutableLongStateOf(initialTrigger.volumeHudTick) }

    LaunchedEffect(trigger.volumeHudTick, trigger.isDacReady) {
        if (!trigger.isDacReady) {
            visible = false
            isSliding = false
            consumedHudTick = trigger.volumeHudTick
            return@LaunchedEffect
        }
        if ((trigger.volumeHudTick > 0L) && (trigger.volumeHudTick != consumedHudTick)) {
            consumedHudTick = trigger.volumeHudTick
            visible = true
        }
    }

    LaunchedEffect(visible, trigger.volumeHudTick, isSliding) {
        if (visible && !isSliding) {
            delay(VOLUME_HUD_TIMEOUT_MS.milliseconds)
            visible = false
        }
    }

    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = M3Motion.hudEnter(animationsEnabled),
        exit = M3Motion.hudExit(animationsEnabled),
    ) {
        BitPerfectVolumeHudCard(
            isSliding = isSliding,
            animationsEnabled = animationsEnabled,
            onSlidingChanged = { sliding -> isSliding = sliding },
        )
    }
}

@Composable
private fun BitPerfectVolumeHudCard(
    isSliding: Boolean,
    animationsEnabled: Boolean,
    onSlidingChanged: (Boolean) -> Unit,
) {
    val initialSnapshot = remember { UsbDacManager.state.value.toVolumeHudSnapshot() }
    val snapshot by remember {
        UsbDacManager.state
            .map { it.toVolumeHudSnapshot() }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = initialSnapshot)

    DisposableEffect(Unit) {
        onDispose { onSlidingChanged(false) }
    }

    var lastDispatchedStep by remember { mutableIntStateOf(snapshot.volumeStep) }
    if (!isSliding && (lastDispatchedStep != snapshot.volumeStep)) {
        SideEffect { lastDispatchedStep = snapshot.volumeStep }
    }

    val displayVolumeState = animateFloatAsState(
        targetValue = snapshot.volumeStep.toFloat(),
        animationSpec = M3Motion.effectTween(
            durationMillis = VOLUME_HUD_STEP_ANIM_MS,
            easing = M3Motion.Standard,
            enabled = animationsEnabled && !isSliding,
        ),
        label = "BitPerfectHudSlider",
    )
    val hudTitle = when {
        snapshot.isMuted -> stringResource(R.string.usb_stats_muted_suffix)
        snapshot.routeLabel.isNotEmpty() -> snapshot.routeLabel
        else -> stringResource(R.string.usb_dac_hud_direct)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(0.9f),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = hudTitle,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = "${snapshot.volumeStep} / ${snapshot.maxVolumeSteps}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            BitPerfectHudVolumeSlider(
                volumeState = displayVolumeState,
                maxVolumeSteps = snapshot.maxVolumeSteps,
                onValueChange = { rawValue ->
                    onSlidingChanged(true)
                    val targetStep = rawValue.roundToInt().coerceIn(0, snapshot.maxVolumeSteps)
                    if (targetStep != lastDispatchedStep) {
                        lastDispatchedStep = targetStep
                        UsbDacManager.setVolumeStep(targetStep, showHud = true, source = "hud_slider")
                    }
                },
                onDraggingChanged = onSlidingChanged,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private const val HUD_SLIDER_SETTLE_WINDOW_MS = 250L

internal fun shouldSyncHudVolumeSlider(
    isDragged: Boolean,
    sliderValue: Float,
    incomingVolume: Float,
    pendingSettleTarget: Float?,
    nowElapsedMs: Long,
    pendingSettleDeadlineMs: Long,
): Boolean {
    if (isDragged || (sliderValue == incomingVolume)) return false
    if ((pendingSettleTarget != null) && (nowElapsedMs < pendingSettleDeadlineMs)) {
        return abs(incomingVolume - pendingSettleTarget) < 0.5f
    }
    return true
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BitPerfectHudVolumeSlider(
    volumeState: State<Float>,
    maxVolumeSteps: Int,
    onValueChange: (Float) -> Unit,
    onDraggingChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val maxStepsFloat = maxVolumeSteps.toFloat().coerceAtLeast(1f)
    val interactionSource = remember { MutableInteractionSource() }
    val isDragged by interactionSource.collectIsDraggedAsState()
    var sliderValue by remember(maxVolumeSteps) {
        mutableFloatStateOf(Snapshot.withoutReadObservation { volumeState.value.coerceIn(0f, maxStepsFloat) })
    }
    var pendingSettleTarget by remember(maxVolumeSteps) { mutableStateOf<Float?>(null) }
    var pendingSettleDeadlineMs by remember(maxVolumeSteps) { mutableLongStateOf(0L) }
    val latestOnDraggingChanged by rememberUpdatedState(onDraggingChanged)
    val latestIsDragged by rememberUpdatedState(isDragged)

    LaunchedEffect(isDragged) {
        latestOnDraggingChanged(isDragged)
    }

    LaunchedEffect(pendingSettleDeadlineMs) {
        val deadline = pendingSettleDeadlineMs
        if (deadline <= 0L) return@LaunchedEffect
        val remainingMs = deadline - SystemClock.elapsedRealtime()
        if (remainingMs > 0L) delay(remainingMs.milliseconds)
        if (pendingSettleDeadlineMs != deadline) return@LaunchedEffect
        pendingSettleTarget = null
        pendingSettleDeadlineMs = 0L
        val settledTarget = volumeState.value.coerceIn(0f, maxStepsFloat)
        if (!latestIsDragged && (sliderValue != settledTarget)) {
            sliderValue = settledTarget
        }
    }

    LaunchedEffect(volumeState, maxStepsFloat) {
        snapshotFlow { volumeState.value.coerceIn(0f, maxStepsFloat) }
            .collect { target ->
                val settleTarget = pendingSettleTarget
                val deadline = pendingSettleDeadlineMs
                val nowMs = SystemClock.elapsedRealtime()
                if (shouldSyncHudVolumeSlider(
                        isDragged = latestIsDragged,
                        sliderValue = sliderValue,
                        incomingVolume = target,
                        pendingSettleTarget = settleTarget,
                        nowElapsedMs = nowMs,
                        pendingSettleDeadlineMs = deadline,
                    )
                ) {
                    if ((settleTarget != null) && (abs(target - settleTarget) < 0.5f)) {
                        pendingSettleTarget = null
                        pendingSettleDeadlineMs = 0L
                    }
                    sliderValue = target
                }
            }
    }

    val sliderColors = SliderDefaults.colors(
        thumbColor = MaterialTheme.colorScheme.primary,
        activeTrackColor = MaterialTheme.colorScheme.primary,
        inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
    )
    Slider(
        value = sliderValue,
        onValueChange = { rawValue ->
            val clamped = rawValue.coerceIn(0f, maxStepsFloat)
            sliderValue = clamped
            pendingSettleTarget = clamped.roundToInt().toFloat()
            pendingSettleDeadlineMs = SystemClock.elapsedRealtime() + HUD_SLIDER_SETTLE_WINDOW_MS
            onValueChange(rawValue)
        },
        onValueChangeFinished = {
            if (pendingSettleTarget != null) {
                pendingSettleDeadlineMs = SystemClock.elapsedRealtime() + HUD_SLIDER_SETTLE_WINDOW_MS
            }
            latestOnDraggingChanged(false)
        },
        valueRange = 0f..maxStepsFloat,
        interactionSource = interactionSource,
        track = { trackState ->
            SliderDefaults.Track(
                sliderState = trackState,
                drawStopIndicator = null,
                colors = sliderColors,
            )
        },
        modifier = modifier,
    )
}

// ═══ Event Toasts & Keep Screen On ═══

@Composable
internal fun MainScreenEventToasts(
    viewModel: MusicViewModel,
) {
    val context = LocalContext.current
    val latestContext by rememberUpdatedState(context)
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var activeToast: Toast? = null
            fun showToast(message: String, duration: Int) {
                activeToast?.cancel()
                val appContext = latestContext.applicationContext
                activeToast = Toast.makeText(appContext, message, duration).also { it.show() }
            }

            try {
                launch {
                    viewModel.playbackErrorEvent.collect { event ->
                        if (event == null) return@collect
                        val res = latestContext.resources
                        val msg = res.getString(
                            if (event.skippedToNext) R.string.toast_playback_error_skip else R.string.toast_playback_error_stopped,
                            event.songTitle,
                        )
                        showToast(msg, Toast.LENGTH_SHORT)
                        viewModel.consumePlaybackErrorEvent()
                    }
                }
                launch {
                    viewModel.backupOperationEvent.collect { event ->
                        if (event == null) return@collect
                        val (msg, duration) = resolveBackupToastMessage(
                            resources = latestContext.resources,
                            event = event,
                        )
                        showToast(msg, duration)
                        viewModel.consumeBackupOperationEvent(event.id)
                    }
                }
            } finally {
                activeToast?.cancel()
            }
        }
    }
}

private fun resolveBackupToastMessage(
    resources: Resources,
    event: BackupOperationEvent,
): Pair<String, Int> = when (event) {
    is BackupOperationEvent.ExportSuccess -> {
        resources.getString(R.string.toast_backup_saved) to Toast.LENGTH_SHORT
    }
    is BackupOperationEvent.RestoreSuccess -> {
        resources.getString(R.string.toast_backup_restored_summary) to Toast.LENGTH_SHORT
    }
    is BackupOperationEvent.FormatError -> {
        val resId = when (event.kind) {
            BackupErrorKind.EMPTY_FILE -> R.string.toast_backup_error_empty
            BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED -> R.string.toast_backup_error_corrupt
            BackupErrorKind.INVALID_FORMAT,
            BackupErrorKind.UNSUPPORTED_VERSION,
            -> R.string.toast_backup_error_invalid
        }
        resources.getString(resId) to Toast.LENGTH_LONG
    }
    is BackupOperationEvent.Failure -> {
        resources.getString(R.string.toast_backup_error, event.message) to Toast.LENGTH_LONG
    }
}

@Composable
internal fun KeepScreenOnEffect(
    viewModel: MusicViewModel,
    isNowPlayingOpen: Boolean,
) {
    val view = LocalView.current
    val keepScreenOnMode by remember(viewModel) {
        viewModel.playbackOptions.map { it.keepScreenOnMode }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = remember(viewModel) { viewModel.playbackOptions.value.keepScreenOnMode },
    )
    val isPlaying = if (keepScreenOnMode == KeepScreenOnMode.WHILE_PLAYING) {
        viewModel.isPlaying.collectAsStateWithLifecycle().value
    } else {
        false
    }
    val shouldKeepOn = resolveKeepScreenOn(
        mode = keepScreenOnMode,
        isPlaying = isPlaying,
        isNowPlayingOpen = isNowPlayingOpen,
    )
    DisposableEffect(view, shouldKeepOn) {
        if (shouldKeepOn) {
            view.keepScreenOn = true
        }
        onDispose {
            if (shouldKeepOn) {
                view.keepScreenOn = false
            }
        }
    }
}
