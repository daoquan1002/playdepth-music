/** NowPlayingAdaptiveHost — Tablet/landscape host wiring, shared inline slots, and lyrics warmup. */
package com.quandot.musicplayer.feature.nowplaying.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.NowPlayingPreferences
import com.quandot.musicplayer.core.database.lyrics.LyricsFetchOptions
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.designsystem.color.relativeLuminance
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.components.PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD
import com.quandot.musicplayer.core.designsystem.components.lyrics.LyricsDelayConfig
import com.quandot.musicplayer.core.designsystem.components.lyrics.NowPlayingLyricsPanel
import com.quandot.musicplayer.core.designsystem.theme.LocalAmoledMode
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.predictiveBackInline
import com.quandot.musicplayer.core.designsystem.theme.skipLayoutWhenHidden
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.isWebDav
import com.quandot.musicplayer.feature.nowplaying.ui.components.TabletInlineQueuePanel

// ═══ Constants & Freeze Holders ═══
private const val LYRICS_WARMUP_DELAY_MS = 180L
private val LIGHT_INK_SENTINEL = Color(0xFF141416)

private class FrozenInlineLyricsSnapshot(
    var song: Song,
    var isPlaying: Boolean,
)

private class FrozenInlineQueueSnapshot(
    var song: Song,
    var queue: List<Song>,
    var isPlaying: Boolean,
)

// ═══ Preferences & Library Links State ═══
internal data class NowPlayingLinksState(
    val prefs: NowPlayingPreferences,
    val lyricsFetchOptions: LyricsFetchOptions,
    val lyricsDelayConfig: LyricsDelayConfig,
    val songLyricsDelayMs: Int,
    val onSongLyricsDelayChange: ((Int) -> Unit)?,
    val onOpenSongAlbum: (() -> Unit)?,
)

@Composable
internal fun rememberNowPlayingLinksState(
    song: Song,
    isSheetActive: Boolean,
    isSheetSettled: Boolean,
    viewModel: MusicViewModel?,
    onNavigateToAlbum: ((Long) -> Unit)?,
): NowPlayingLinksState {
    val prefs = viewModel?.nowPlayingPreferences?.collectWhenActive(isSheetActive)?.value
        ?: remember { NowPlayingPreferences() }
    val lyricsFetchOptions = remember(
        prefs.lyricsAutoDownload,
        prefs.lyricsPreferOnline,
        prefs.lyricsWifiOnly,
        prefs.lyricsProviders,
    ) {
        LyricsFetchOptions(
            autoDownloadOnline = prefs.lyricsAutoDownload,
            wifiOnly = prefs.lyricsWifiOnly,
            saveSidecar = false,
            preferOnline = prefs.lyricsAutoDownload && prefs.lyricsPreferOnline,
            providers = prefs.lyricsProviders,
        )
    }
    val lyricsDelayConfig = remember(
        prefs.lyricsDelayNormalMs,
        prefs.lyricsDelayBluetoothMs,
        prefs.lyricsDelayBitPerfectMs,
        viewModel,
    ) {
        LyricsDelayConfig(
            normalMs = prefs.lyricsDelayNormalMs,
            bluetoothMs = prefs.lyricsDelayBluetoothMs,
            bitPerfectMs = prefs.lyricsDelayBitPerfectMs,
            audioOutputStateFlow = viewModel?.audioOutputState,
        )
    }
    val songLyricsDelayMs = remember(song.id, song.path, song.contentUri, prefs.songLyricsDelays) {
        viewModel?.getSongLyricsDelayMs(song, prefs.songLyricsDelays) ?: 0
    }
    val onSongLyricsDelayChange: ((Int) -> Unit)? = remember(viewModel, song.id, song.path, song.contentUri) {
        viewModel?.let { vm -> { delayMs: Int -> vm.setSongLyricsDelayMs(song, delayMs) } }
    }

    val canResolveAlbumLink = (onNavigateToAlbum != null) && (song.albumId > 0L)
    val isWebDavSong = song.isWebDav()
    val hasAlbumInLibraryFlow = remember(viewModel, song.albumId, canResolveAlbumLink) {
        if ((viewModel == null) || !canResolveAlbumLink) {
            null
        } else {
            viewModel.albums.map { list -> list.any { it.id == song.albumId } }.distinctUntilChanged()
        }
    }
    val hasAlbumInLibrary = if (isSheetSettled && (hasAlbumInLibraryFlow != null)) {
        hasAlbumInLibraryFlow.collectAsStateWithLifecycle(
            initialValue = remember(viewModel, song.albumId) {
                viewModel?.albums?.value?.any { it.id == song.albumId } == true
            },
        ).value
    } else {
        viewModel == null
    }

    val isTrackInLibraryFlow = remember(viewModel, song.id, isWebDavSong, canResolveAlbumLink) {
        if ((viewModel == null) || !isWebDavSong || !canResolveAlbumLink) {
            null
        } else {
            viewModel.songsByIdMap.map { map -> map.containsKey(song.id) }.distinctUntilChanged()
        }
    }
    val isTrackInLibrary = if (isSheetSettled && (isTrackInLibraryFlow != null)) {
        isTrackInLibraryFlow.collectAsStateWithLifecycle(
            initialValue = remember(viewModel, song.id) {
                viewModel?.songsByIdMap?.value?.containsKey(song.id) == true
            },
        ).value
    } else {
        (viewModel == null) || !isWebDavSong
    }

    val resolvedAlbumNav = onNavigateToAlbum?.takeIf { canResolveAlbumLink && isTrackInLibrary && hasAlbumInLibrary }
    val onOpenSongAlbum: (() -> Unit)? = remember(resolvedAlbumNav, song.albumId) {
        resolvedAlbumNav?.let { navigate -> { navigate(song.albumId) } }
    }
    return remember(
        prefs,
        lyricsFetchOptions,
        lyricsDelayConfig,
        songLyricsDelayMs,
        onSongLyricsDelayChange,
        onOpenSongAlbum,
    ) {
        NowPlayingLinksState(
            prefs = prefs,
            lyricsFetchOptions = lyricsFetchOptions,
            lyricsDelayConfig = lyricsDelayConfig,
            songLyricsDelayMs = songLyricsDelayMs,
            onSongLyricsDelayChange = onSongLyricsDelayChange,
            onOpenSongAlbum = onOpenSongAlbum,
        )
    }
}

// ═══ Shared Inline Keep-Alive Slots ═══
@Composable
internal fun NowPlayingInlineLyricsSlot(
    input: NowPlayingPlaybackInput,
    actions: NowPlayingActions,
    links: NowPlayingLinksState,
    palette: NowPlayingPalette,
    primaryContentColor: Color,
    secondaryContentColor: Color,
    isSheetActive: Boolean,
    isVisible: Boolean,
    isFocused: Boolean,
    isCompact: Boolean,
    isTabletExpanded: Boolean,
    hideAccessibilityWhenNotFocused: Boolean = false,
    syncButtonBottomPadding: Dp = 10.dp,
    syncButtonOffsetYPxProvider: (() -> Float)? = null,
    edgeFadeTopColor: Color?,
    edgeFadeBottomColor: Color?,
    onLyricsCacheUpdated: (() -> Unit)? = null,
    lyricsBackState: PredictiveBackState,
    panelModifier: Modifier = Modifier,
    graphicsLayerBlock: GraphicsLayerScope.() -> Unit,
) {
    val isSlotActive = isSheetActive && isVisible
    val frozen = remember { FrozenInlineLyricsSnapshot(input.song, input.isPlaying) }
    val activeSong = if (isSlotActive) input.song else frozen.song
    val activePlaying = if (isSlotActive) input.isPlaying else frozen.isPlaying
    SideEffect {
        if (isSlotActive) {
            frozen.song = input.song
            frozen.isPlaying = input.isPlaying
        }
    }
    val prefs = links.prefs
    Box(
        modifier = Modifier
            .fillMaxSize()
            .skipLayoutWhenHidden(isVisible)
            .zIndex(if (isFocused) 1f else 0f)
            .focusProperties { canFocus = isFocused }
            .then(
                if (hideAccessibilityWhenNotFocused && !isFocused) {
                    Modifier.semantics { hideFromAccessibility() }
                } else if (!hideAccessibilityWhenNotFocused && !isVisible) {
                    Modifier.semantics { hideFromAccessibility() }
                } else {
                    Modifier
                },
            )
            .graphicsLayer(graphicsLayerBlock),
    ) {
        CompositionLocalProvider(LocalScreenVisible provides isSlotActive) {
            NowPlayingLyricsPanel(
                song = activeSong,
                currentPositionMsFlow = input.currentPositionMsFlow,
                isActive = isSlotActive,
                isPanelOpen = isVisible,
                isPlaying = activePlaying,
                isCompact = isCompact,
                isTabletExpanded = isTabletExpanded,
                syncButtonBottomPadding = syncButtonBottomPadding,
                syncButtonOffsetYPxProvider = syncButtonOffsetYPxProvider,
                onSeekToMs = actions.onSeekToMs,
                fontSizeMode = prefs.lyricsFontSize,
                alignmentMode = prefs.lyricsAlignment,
                autoScrollEnabled = prefs.lyricsAutoScroll,
                delayConfig = links.lyricsDelayConfig,
                songSyncDelayMs = links.songLyricsDelayMs,
                onSongSyncDelayChange = links.onSongLyricsDelayChange,
                fetchOptions = links.lyricsFetchOptions,
                enhancementConfig = prefs.lyricsEnhancementConfig,
                lyricsCacheVersion = prefs.lyricsCacheVersion,
                onLyricsCacheUpdated = onLyricsCacheUpdated,
                primaryContentColor = primaryContentColor,
                secondaryContentColor = secondaryContentColor,
                accentColor = palette.accentColor,
                chipContainerColor = palette.chipContainerColor,
                chipContentColor = palette.chipContentColor,
                edgeFadeTopColor = edgeFadeTopColor,
                edgeFadeBottomColor = edgeFadeBottomColor,
                modifier = panelModifier
                    .fillMaxSize()
                    .predictiveBackInline(lyricsBackState),
            )
        }
    }
}

@Composable
internal fun NowPlayingInlineQueueSlot(
    input: NowPlayingPlaybackInput,
    actions: NowPlayingActions,
    palette: NowPlayingPalette,
    isSheetActive: Boolean,
    isVisible: Boolean,
    isFocused: Boolean,
    isModernStyle: Boolean,
    isLightAmbientBg: Boolean,
    isCompactRows: Boolean,
    borderless: Boolean,
    bottomExtraPadding: Dp,
    hideAccessibilityWhenNotFocused: Boolean = false,
    edgeFadeTopColor: Color? = null,
    edgeFadeBottomColor: Color? = null,
    queueBackState: PredictiveBackState,
    viewModel: MusicViewModel?,
    panelModifier: Modifier = Modifier,
    graphicsLayerBlock: GraphicsLayerScope.() -> Unit,
) {
    val isSlotActive = isSheetActive && isVisible
    val frozen = remember { FrozenInlineQueueSnapshot(input.song, input.queue, input.isPlaying) }
    val activeSong = if (isSlotActive) input.song else frozen.song
    val activeQueue = if (isSlotActive) input.queue else frozen.queue
    val activePlaying = if (isSlotActive) input.isPlaying else frozen.isPlaying
    SideEffect {
        if (isSlotActive) {
            frozen.song = input.song
            frozen.queue = input.queue
            frozen.isPlaying = input.isPlaying
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .skipLayoutWhenHidden(isVisible)
            .zIndex(if (isFocused) 1f else 0f)
            .focusProperties { canFocus = isFocused }
            .then(
                if (hideAccessibilityWhenNotFocused && !isFocused) {
                    Modifier.semantics { hideFromAccessibility() }
                } else if (!hideAccessibilityWhenNotFocused && !isVisible) {
                    Modifier.semantics { hideFromAccessibility() }
                } else {
                    Modifier
                },
            )
            .graphicsLayer(graphicsLayerBlock),
    ) {
        CompositionLocalProvider(LocalScreenVisible provides isSlotActive) {
            TabletInlineQueuePanel(
                song = activeSong,
                isPlaying = activePlaying,
                queue = activeQueue,
                queueSource = input.queueSource,
                isActive = isSlotActive,
                isShuffle = input.isShuffle,
                isModernStyle = isModernStyle,
                isLightAmbientBg = isLightAmbientBg,
                isCompactRows = isCompactRows,
                borderless = borderless,
                palette = palette,
                viewModel = viewModel,
                bottomExtraPadding = bottomExtraPadding,
                edgeFadeTopColor = edgeFadeTopColor,
                edgeFadeBottomColor = edgeFadeBottomColor,
                onSelectSongFromQueue = actions.onSelectSongFromQueue,
                onReorderQueue = actions.onReorderQueue,
                onRemoveFromQueue = actions.onRemoveFromQueue,
                onDraggingChanged = actions.onQueueDraggingChanged,
                modifier = panelModifier
                    .fillMaxSize()
                    .predictiveBackInline(queueBackState),
            )
        }
    }
}

// ═══ Lyrics Auto-Open & Warmup Effect ═══
@Composable
internal fun NowPlayingLyricsWarmupEffect(
    isSheetActive: Boolean,
    isSheetOpen: Boolean,
    isSheetSettled: Boolean,
    isLandscape: Boolean,
    lyricsAutoOpenLandscape: Boolean,
    song: Song,
    lyricsFetchOptions: LyricsFetchOptions,
    lyricsCacheVersion: Int,
    userOverrodeLandscapeLyrics: Boolean,
    showQueueSheet: Boolean,
    showLyrics: Boolean,
    appContext: Context,
    onSetShowLyrics: (Boolean) -> Unit,
) {
    val latestUserOverrode by rememberUpdatedState(userOverrodeLandscapeLyrics)
    val latestShowQueue by rememberUpdatedState(showQueueSheet)
    val latestShowLyrics by rememberUpdatedState(showLyrics)
    val latestOnSetShowLyrics by rememberUpdatedState(onSetShowLyrics)

    LaunchedEffect(
        isSheetActive,
        isSheetOpen,
        isSheetSettled,
        isLandscape,
        lyricsAutoOpenLandscape,
        song.id,
        song.path,
        lyricsFetchOptions,
        lyricsCacheVersion,
    ) {
        if (!isSheetActive || !isSheetSettled) return@LaunchedEffect
        val shouldAutoOpen = isSheetOpen && isLandscape && lyricsAutoOpenLandscape &&
            !latestUserOverrode && !latestShowQueue
        if (!latestShowLyrics && !shouldAutoOpen) return@LaunchedEffect
        val repo = LyricsRepository.getInstance(appContext)
        val cached = repo.peekMemoryCache(song.id)
        val resolved = cached ?: run {
            delay(LYRICS_WARMUP_DELAY_MS.milliseconds)
            repo.loadLyrics(song = song, options = lyricsFetchOptions)
        }
        if (isSheetOpen && isLandscape && lyricsAutoOpenLandscape && !latestUserOverrode && !latestShowQueue) {
            val hasUsableLyrics = (resolved != null) && !resolved.isEmpty && !resolved.isInstrumental
            if (latestShowLyrics != hasUsableLyrics) {
                latestOnSetShowLyrics(hasUsableLyrics)
            }
        }
    }
}

// ═══ Tablet & Landscape Host ═══
@Composable
internal fun NowPlayingAdaptiveHost(
    isLandscape: Boolean,
    isTabletMode: Boolean,
    input: NowPlayingPlaybackInput,
    actions: NowPlayingActions,
    links: NowPlayingLinksState,
    visuals: NowPlayingVisualState,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    showLyrics: Boolean,
    showQueueSheet: Boolean,
    marqueeIterations: Int,
    isSheetActive: Boolean,
    isSheetOpen: Boolean = isSheetActive,
    colorScheme: ColorScheme,
    coverBoundsTracker: CoverBoundsTracker,
    lyricsBackState: PredictiveBackState,
    queueBackState: PredictiveBackState,
    viewModel: MusicViewModel?,
) {
    val palette = visuals.palette
    val isLightAmbientBg = if (isLandscape) {
        (isModernStyle || isAudioFluidActive) && (palette.primaryContentColor == LIGHT_INK_SENTINEL)
    } else {
        isModernStyle && (visuals.lyricsBgArgb != null) &&
            (relativeLuminance(visuals.lyricsBgArgb) > PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD)
    }

    if (isLandscape) {
        TabletLandscapeNowPlaying(
            input = input,
            actions = actions,
            links = links,
            visuals = visuals,
            audioOutputStateFlow = viewModel?.audioOutputState,
            isModernStyle = isModernStyle,
            isAudioFluidActive = isAudioFluidActive,
            isLightAmbientBg = isLightAmbientBg,
            isPhoneLandscape = !isTabletMode,
            showLyrics = showLyrics,
            showQueue = showQueueSheet,
            marqueeIterations = marqueeIterations,
            isSheetActive = isSheetActive,
            isSheetOpen = isSheetOpen,
            lyricsBackState = lyricsBackState,
            queueBackState = queueBackState,
            viewModel = viewModel,
        )
        return
    }

    val classicWallpaper = LocalAppWallpaperState.current.value
    val classicHasWallpaper = classicWallpaper.enabled && classicWallpaper.hasWallpaper
    val amoledMode = LocalAmoledMode.current
    val classicSurfaceColor = if (amoledMode) colorScheme.surface else colorScheme.secondaryContainer
    val tabletFadeColor = if (!isModernStyle && !classicHasWallpaper) classicSurfaceColor else null
    val onCoverSlotPlaced: ((LayoutCoordinates) -> Unit)? = remember(isModernStyle, coverBoundsTracker) {
        if (isModernStyle) {
            { coords -> coverBoundsTracker.onCoverSlotPlaced(coords) }
        } else {
            null
        }
    }

    TabletPortraitNowPlaying(
        input = input,
        actions = actions,
        links = links,
        visuals = visuals,
        audioOutputStateFlow = viewModel?.audioOutputState,
        isModernStyle = isModernStyle,
        isLightAmbientBg = isLightAmbientBg,
        showLyrics = showLyrics,
        showQueue = showQueueSheet,
        marqueeIterations = marqueeIterations,
        isSheetActive = isSheetActive,
        lyricsEdgeFadeTopColor = tabletFadeColor,
        lyricsEdgeFadeBottomColor = tabletFadeColor,
        lyricsBackState = lyricsBackState,
        queueBackState = queueBackState,
        viewModel = viewModel,
        onCoverSlotPlaced = onCoverSlotPlaced,
    )
}
