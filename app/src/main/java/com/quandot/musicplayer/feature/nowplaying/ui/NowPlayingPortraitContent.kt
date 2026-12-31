/** NowPlayingPortraitContent — Phone portrait layout and inline Cover/Lyrics/Queue slot transitions. */
package com.quandot.musicplayer.feature.nowplaying.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.designsystem.color.relativeLuminance
import com.quandot.musicplayer.core.designsystem.components.NowPlayingAudioBadgesSlot
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.components.PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD
import com.quandot.musicplayer.core.designsystem.components.PortraitCenterSlot
import com.quandot.musicplayer.feature.nowplaying.ui.components.ModernPortraitFixedCoverLayout
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingCoverCard
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingMetadataBlock
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingModernCover
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingSeekbar
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingTopBar
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingTransportControls
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingUtilityButtons
import com.quandot.musicplayer.feature.nowplaying.ui.components.fitFullBleedPortraitCover
import com.quandot.musicplayer.feature.nowplaying.ui.components.rememberTopBarVisualBottomInsetPx

import com.quandot.musicplayer.core.designsystem.theme.LocalAmoledMode
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.paneTopHorizontalInsets
import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
private const val SLOT_VISIBLE_EPSILON = 0.001f
private const val OFFSCREEN_SLOT_PX = 100_000f
private const val METADATA_PALETTE_SWITCH_THRESHOLD = 0.5f

private val PORTRAIT_SLOT_SPRING: FiniteAnimationSpec<Float> = M3Motion.spatialSpring(
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = SLOT_VISIBLE_EPSILON,
)

// ═══ Slot Transition & Freeze Holders ═══

@Stable
internal data class PortraitSlotTransitionState(
    val activeSlot: PortraitCenterSlot,
    val lyricsBackdropProgressState: State<Float>,
    val coverProgressState: State<Float>,
    val lyricsProgressState: State<Float>,
    val queueProgressState: State<Float>,
    val isPortraitLyricsVisible: Boolean,
    val isPortraitQueueVisible: Boolean,
)

internal fun computeLyricsBackdropProgress(
    isLandscape: Boolean,
    lyricsProgress: Float,
    queueProgress: Float,
): Float = if (isLandscape) 0f else (lyricsProgress + queueProgress).coerceIn(0f, 1f)

internal fun resolvePortraitCoverTranslationX(
    lyricsProgress: Float,
    queueProgress: Float,
    widthPx: Float,
): Float = (lyricsProgress.coerceIn(0f, 1f) - queueProgress.coerceIn(0f, 1f)) * widthPx

internal fun resolvePortraitOverlayTranslationX(
    progress: Float,
    widthPx: Float,
    isLeftSlot: Boolean,
): Float {
    val clamped = progress.coerceIn(0f, 1f)
    return if (isLeftSlot) -(1f - clamped) * widthPx else (1f - clamped) * widthPx
}

@Composable
internal fun rememberPortraitSlotTransitionState(
    isLandscape: Boolean,
    showLyrics: Boolean,
    showQueueSheet: Boolean,
    animationsEnabled: Boolean,
    hasOpenedLyrics: Boolean = showLyrics,
    hasOpenedQueue: Boolean = showQueueSheet,
): PortraitSlotTransitionState {
    val activeSlot = when {
        showLyrics -> PortraitCenterSlot.LYRICS
        showQueueSheet -> PortraitCenterSlot.QUEUE
        else -> PortraitCenterSlot.COVER
    }
    val coverAnim = remember { Animatable(if (activeSlot == PortraitCenterSlot.COVER) 1f else 0f) }
    val lyricsAnim = remember { Animatable(if (activeSlot == PortraitCenterSlot.LYRICS) 1f else 0f) }
    val queueAnim = remember { Animatable(if (activeSlot == PortraitCenterSlot.QUEUE) 1f else 0f) }

    var hasMountedLyricsOnce by remember { mutableStateOf(hasOpenedLyrics) }
    var hasMountedQueueOnce by remember { mutableStateOf(hasOpenedQueue) }
    SideEffect {
        if (!hasOpenedLyrics && hasMountedLyricsOnce) hasMountedLyricsOnce = false
        if (!hasOpenedQueue && hasMountedQueueOnce) hasMountedQueueOnce = false
    }

    LaunchedEffect(isLandscape, activeSlot, animationsEnabled) {
        val targetCover = if (activeSlot == PortraitCenterSlot.COVER) 1f else 0f
        val targetLyrics = if (activeSlot == PortraitCenterSlot.LYRICS) 1f else 0f
        val targetQueue = if (activeSlot == PortraitCenterSlot.QUEUE) 1f else 0f

        if (isLandscape || !animationsEnabled) {
            coverAnim.snapTo(targetCover)
            lyricsAnim.snapTo(targetLyrics)
            queueAnim.snapTo(targetQueue)
            return@LaunchedEffect
        }

        val shouldYieldLyrics = (activeSlot == PortraitCenterSlot.LYRICS) && !hasMountedLyricsOnce
        val shouldYieldQueue = (activeSlot == PortraitCenterSlot.QUEUE) && !hasMountedQueueOnce
        if (shouldYieldLyrics) hasMountedLyricsOnce = true
        if (shouldYieldQueue) hasMountedQueueOnce = true
        if (shouldYieldLyrics || shouldYieldQueue) {
            withFrameNanos { }
        }

        coroutineScope {
            if (abs(coverAnim.value - targetCover) > SLOT_VISIBLE_EPSILON) {
                launch { coverAnim.animateTo(targetCover, PORTRAIT_SLOT_SPRING) }
            } else if (coverAnim.value != targetCover) {
                coverAnim.snapTo(targetCover)
            }
            if (abs(lyricsAnim.value - targetLyrics) > SLOT_VISIBLE_EPSILON) {
                launch { lyricsAnim.animateTo(targetLyrics, PORTRAIT_SLOT_SPRING) }
            } else if (lyricsAnim.value != targetLyrics) {
                lyricsAnim.snapTo(targetLyrics)
            }
            if (abs(queueAnim.value - targetQueue) > SLOT_VISIBLE_EPSILON) {
                launch { queueAnim.animateTo(targetQueue, PORTRAIT_SLOT_SPRING) }
            } else if (queueAnim.value != targetQueue) {
                queueAnim.snapTo(targetQueue)
            }
        }
    }

    val coverProgressState = remember(coverAnim) { coverAnim.asState() }
    val lyricsProgressState = remember(lyricsAnim) { lyricsAnim.asState() }
    val queueProgressState = remember(queueAnim) { queueAnim.asState() }
    val lyricsBackdropProgressState = remember(isLandscape, lyricsAnim, queueAnim) {
        derivedStateOf {
            computeLyricsBackdropProgress(
                isLandscape = isLandscape,
                lyricsProgress = lyricsAnim.value,
                queueProgress = queueAnim.value,
            )
        }
    }

    val isPortraitLyricsVisible by remember(showLyrics, lyricsAnim) {
        derivedStateOf { showLyrics || (lyricsAnim.value > SLOT_VISIBLE_EPSILON) }
    }
    val isPortraitQueueVisible by remember(showQueueSheet, queueAnim) {
        derivedStateOf { showQueueSheet || (queueAnim.value > SLOT_VISIBLE_EPSILON) }
    }

    return PortraitSlotTransitionState(
        activeSlot = activeSlot,
        lyricsBackdropProgressState = lyricsBackdropProgressState,
        coverProgressState = coverProgressState,
        lyricsProgressState = lyricsProgressState,
        queueProgressState = queueProgressState,
        isPortraitLyricsVisible = isPortraitLyricsVisible,
        isPortraitQueueVisible = isPortraitQueueVisible,
    )
}

// ═══ Phone Portrait Player Layout ═══

@Composable
internal fun NowPlayingPortraitContent(
    input: NowPlayingPlaybackInput,
    actions: NowPlayingActions,
    links: NowPlayingLinksState,
    visuals: NowPlayingVisualState,
    slotState: PortraitSlotTransitionState,
    isCompactHeight: Boolean,
    isModernStyle: Boolean,
    isSheetActive: Boolean,
    showLyrics: Boolean,
    showQueueSheet: Boolean,
    hasOpenedLyrics: Boolean,
    hasOpenedQueue: Boolean,
    needsPortraitCoverMeasurement: Boolean,
    coverBoundsTracker: CoverBoundsTracker,
    safeInsets: WindowInsets,
    colorScheme: ColorScheme,
    marqueeIterations: Int,
    lyricsBackState: PredictiveBackState,
    queueBackState: PredictiveBackState,
    viewModel: MusicViewModel?,
) {
    val song = input.song
    val prefs = links.prefs
    val palette = visuals.palette
    val topBarPalette = visuals.topBarPalette
    val edgePalette = visuals.edgePalette
    val lyricsBgArgb = visuals.lyricsBgArgb
    val lyricsPrimaryColor = visuals.lyricsPrimaryColor
    val lyricsSecondaryColor = visuals.lyricsSecondaryColor
    val lyricsAccentColor = visuals.lyricsAccentColor

    val horizontalPad = if (isCompactHeight) 20.dp else 24.dp
    val portraitQueueOuterPad = (horizontalPad - if (isCompactHeight) 16.dp else 18.dp).coerceAtLeast(4.dp)
    val isLightLyricsBg = isModernStyle && (lyricsBgArgb != null) &&
        (relativeLuminance(lyricsBgArgb) > PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD)

    val density = LocalDensity.current
    val nominalMetaReservePx = with(density) {
        (if (isCompactHeight) 75.sp else 80.sp).roundToPx() +
            (if (isCompactHeight) 10.dp else 15.dp).roundToPx()
    }
    val topBarVisualBottomInsetPx = rememberTopBarVisualBottomInsetPx(compact = false)
    val metaVisualTopInsetPx = remember(density, prefs.showTrackBadges, isCompactHeight) {
        if (prefs.showTrackBadges) {
            0
        } else {
            with(density) { (if (isCompactHeight) 4.sp else 5.sp).roundToPx() }
        }
    }
    val classicWallpaper = LocalAppWallpaperState.current.value
    val hasClassicWallpaper = classicWallpaper.enabled && classicWallpaper.hasWallpaper
    val amoledMode = LocalAmoledMode.current
    val classicSurfaceColor = if (amoledMode) colorScheme.surface else colorScheme.secondaryContainer
    val overlayFadeColor = if (!isModernStyle && !hasClassicWallpaper) classicSurfaceColor else null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (isModernStyle) Modifier else Modifier.windowInsetsPadding(safeInsets)),
        contentAlignment = Alignment.Center,
    ) {
        ModernPortraitFixedCoverLayout(
            nominalMetaReservePx = nominalMetaReservePx,
            centerMetaBlock = !prefs.showTrackBadges,
            topBarVisualBottomInsetPx = topBarVisualBottomInsetPx,
            metaVisualTopInsetPx = metaVisualTopInsetPx,
            matchOverlayToSquareCover = true,
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = if (isCompactHeight) 8.dp else 12.dp),
            topBar = {
                val barHorizontalPad = (horizontalPad - 6.dp).coerceAtLeast(12.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isModernStyle) Modifier.windowInsetsPadding(paneTopHorizontalInsets()) else Modifier)
                        .padding(start = barHorizontalPad, end = barHorizontalPad, top = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    NowPlayingTopBar(
                        albumTitle = localizedAlbumName(song.album),
                        marqueeIterations = marqueeIterations,
                        palette = topBarPalette,
                        onDismissRequest = actions.onDismissRequest,
                        onMoreClick = actions.onMoreClick,
                        compact = false,
                        fadeOverlayColor = null,
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .fillMaxWidth(),
                    )
                }
            },
            coverSlot = {
                val isCoverActive = slotState.activeSlot == PortraitCenterSlot.COVER
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (needsPortraitCoverMeasurement) {
                                Modifier.onPlaced { coords -> coverBoundsTracker.onCoverSlotPlaced(coords) }
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .zIndex(if (isCoverActive) 1f else 0f)
                            .focusProperties { canFocus = isCoverActive }
                            .semantics { if (!isCoverActive) hideFromAccessibility() }
                            .graphicsLayer {
                                val c = slotState.coverProgressState.value.coerceIn(0f, 1f)
                                val l = slotState.lyricsProgressState.value.coerceIn(0f, 1f)
                                val q = slotState.queueProgressState.value.coerceIn(0f, 1f)
                                if (c <= SLOT_VISIBLE_EPSILON) {
                                    alpha = 0f
                                    translationX = OFFSCREEN_SLOT_PX
                                } else {
                                    alpha = 1f
                                    translationX = resolvePortraitCoverTranslationX(l, q, size.width)
                                }
                            },
                    ) {
                        if (isModernStyle) {
                            NowPlayingModernCover(
                                song = song,
                                blendStyle = prefs.blendStyle,
                                fromArtBitmap = visuals.fromArtBitmap,
                                toArtBitmap = visuals.toArtBitmap,
                                artFadeProgressState = visuals.fadeProgressState,
                                isCrossfading = visuals.isVisualCrossfading,
                                useSynchronizedArt = visuals.useSynchronizedArt,
                                modifier = Modifier.fitFullBleedPortraitCover(),
                            )
                        } else {
                            NowPlayingCoverCard(
                                song = song,
                                isPlaying = input.isPlaying,
                                isCompact = isCompactHeight,
                                isLandscape = false,
                                fromArtBitmap = visuals.fromArtBitmap,
                                toArtBitmap = visuals.toArtBitmap,
                                artFadeProgressState = visuals.fadeProgressState,
                                isCrossfading = visuals.isVisualCrossfading,
                                useSynchronizedArt = visuals.useSynchronizedArt,
                                modifier = Modifier
                                    .widthIn(max = 560.dp)
                                    .fillMaxSize()
                                    .padding(horizontal = horizontalPad),
                            )
                        }
                    }
                }
            },
            overlaySlot = {
                val overlayQueuePalette = if (isModernStyle) {
                    palette.copy(
                        primaryContentColor = lyricsPrimaryColor,
                        secondaryContentColor = lyricsSecondaryColor,
                        accentColor = lyricsAccentColor,
                    )
                } else {
                    palette
                }
                PortraitOverlaySlots(
                    input = input,
                    actions = actions,
                    links = links,
                    isCompactHeight = isCompactHeight,
                    isModernStyle = isModernStyle,
                    isSheetActive = isSheetActive,
                    isLightLyricsBg = isLightLyricsBg,
                    hasOpenedLyrics = hasOpenedLyrics,
                    hasOpenedQueue = hasOpenedQueue,
                    slotState = slotState,
                    palette = palette,
                    portraitQueuePalette = overlayQueuePalette,
                    lyricsPrimaryColor = lyricsPrimaryColor,
                    lyricsSecondaryColor = lyricsSecondaryColor,
                    edgeFadeColor = overlayFadeColor,
                    horizontalPad = horizontalPad,
                    portraitQueueOuterPad = portraitQueueOuterPad,
                    lyricsBackState = lyricsBackState,
                    queueBackState = queueBackState,
                    viewModel = viewModel,
                )
            },
            metaBlock = {
                val isOverlayMetaActive by remember(slotState.lyricsBackdropProgressState) {
                    derivedStateOf {
                        slotState.lyricsBackdropProgressState.value >= METADATA_PALETTE_SWITCH_THRESHOLD
                    }
                }
                val liveMetadataPalette = if (
                    isOverlayMetaActive &&
                    isModernStyle &&
                    (edgePalette != null) &&
                    (lyricsBgArgb != null)
                ) {
                    palette.copy(
                        primaryContentColor = lyricsPrimaryColor,
                        secondaryContentColor = lyricsSecondaryColor,
                    )
                } else {
                    palette
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isModernStyle) Modifier.windowInsetsPadding(paneHorizontalInsets()) else Modifier)
                        .padding(horizontal = horizontalPad),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .fillMaxWidth(),
                    ) {
                        if (prefs.showTrackBadges) {
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                NowPlayingAudioBadgesSlot(
                                    song = song,
                                    audioSpecsFlow = input.audioSpecsFlow,
                                    audioOutputStateFlow = viewModel?.audioOutputState,
                                    isActive = isSheetActive,
                                    isCompactHeight = isCompactHeight,
                                    palette = liveMetadataPalette,
                                    onPathBadgeClick = actions.onPathBadgeClick,
                                )
                            }
                        }

                        NowPlayingMetadataBlock(
                            song = song,
                            marqueeIterations = marqueeIterations,
                            isCompact = isCompactHeight,
                            palette = liveMetadataPalette,
                            onClick = links.onOpenSongAlbum,
                            fadeOverlayColor = null,
                        )
                    }
                }
            },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (isModernStyle) Modifier.windowInsetsPadding(paneHorizontalInsets()) else Modifier)
                    .padding(horizontal = horizontalPad),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .fillMaxWidth(),
                ) {
                    NowPlayingSeekbar(
                        songId = song.id,
                        instanceId = song.instanceId,
                        progressFlow = input.progressFlow,
                        currentPositionMsFlow = input.currentPositionMsFlow,
                        durationMs = song.duration,
                        isActive = isSheetActive,
                        isPlaying = input.isPlaying,
                        seekbarStyle = prefs.seekbarStyle,
                        formattedDuration = song.formattedDuration,
                        palette = palette,
                        onProgressChange = actions.onProgressChange,
                        isCompact = isCompactHeight,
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
                        isCompact = isCompactHeight,
                    )

                    NowPlayingUtilityButtons(
                        isLiked = input.isLiked,
                        showLyrics = showLyrics,
                        showQueueSheet = showQueueSheet,
                        sleepTimerMinutes = 0,
                        sleepTimerRemainingSecFlow = input.sleepTimerRemainingSecFlow,
                        isSheetActive = isSheetActive,
                        palette = palette,
                        onToggleLyrics = actions.onToggleLyrics,
                        onToggleLike = actions.onToggleLike,
                        onShowSleepTimer = actions.onShowSleepTimer,
                        onShowQueue = actions.onToggleQueue,
                        isCompact = isCompactHeight,
                        sleepTimerMinutesFlow = input.sleepTimerMinutesFlow,
                        modifier = if (isModernStyle) {
                            Modifier.windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom))
                        } else {
                            Modifier
                        },
                    )
                }
            }
        }
    }
}

// ═══ Inline Lyrics & Queue Overlays ═══

@Composable
private fun PortraitOverlaySlots(
    input: NowPlayingPlaybackInput,
    actions: NowPlayingActions,
    links: NowPlayingLinksState,
    isCompactHeight: Boolean,
    isModernStyle: Boolean,
    isSheetActive: Boolean,
    isLightLyricsBg: Boolean,
    hasOpenedLyrics: Boolean,
    hasOpenedQueue: Boolean,
    slotState: PortraitSlotTransitionState,
    palette: NowPlayingPalette,
    portraitQueuePalette: NowPlayingPalette,
    lyricsPrimaryColor: Color,
    lyricsSecondaryColor: Color,
    edgeFadeColor: Color?,
    horizontalPad: Dp,
    portraitQueueOuterPad: Dp,
    lyricsBackState: PredictiveBackState,
    queueBackState: PredictiveBackState,
    viewModel: MusicViewModel?,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
                .clipToBounds(),
        ) {
        if (hasOpenedLyrics) {
            NowPlayingInlineLyricsSlot(
                input = input,
                actions = actions,
                links = links,
                palette = palette,
                primaryContentColor = if (isModernStyle) lyricsPrimaryColor else palette.primaryContentColor,
                secondaryContentColor = if (isModernStyle) lyricsSecondaryColor else palette.secondaryContentColor,
                isSheetActive = isSheetActive,
                isVisible = slotState.isPortraitLyricsVisible,
                isFocused = slotState.activeSlot == PortraitCenterSlot.LYRICS,
                isCompact = isCompactHeight,
                isTabletExpanded = false,
                hideAccessibilityWhenNotFocused = true,
                edgeFadeTopColor = edgeFadeColor,
                edgeFadeBottomColor = edgeFadeColor,
                lyricsBackState = lyricsBackState,
                modifier = Modifier
                    .then(if (isModernStyle) Modifier.windowInsetsPadding(paneHorizontalInsets()) else Modifier)
                    .padding(horizontal = horizontalPad),
            ) {
                val p = slotState.lyricsProgressState.value.coerceIn(0f, 1f)
                if (p <= SLOT_VISIBLE_EPSILON) {
                    alpha = 0f
                    translationX = -size.width
                    translationY = OFFSCREEN_SLOT_PX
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
                palette = portraitQueuePalette,
                isSheetActive = isSheetActive,
                isVisible = slotState.isPortraitQueueVisible,
                isFocused = slotState.activeSlot == PortraitCenterSlot.QUEUE,
                isModernStyle = isModernStyle,
                isLightAmbientBg = isLightLyricsBg,
                isCompactRows = isCompactHeight,
                borderless = true,
                bottomExtraPadding = 8.dp,
                hideAccessibilityWhenNotFocused = true,
                edgeFadeTopColor = edgeFadeColor,
                edgeFadeBottomColor = edgeFadeColor,
                queueBackState = queueBackState,
                viewModel = viewModel,
                modifier = Modifier
                    .then(if (isModernStyle) Modifier.windowInsetsPadding(paneHorizontalInsets()) else Modifier)
                    .padding(horizontal = portraitQueueOuterPad),
            ) {
                val p = slotState.queueProgressState.value.coerceIn(0f, 1f)
                if (p <= SLOT_VISIBLE_EPSILON) {
                    alpha = 0f
                    translationX = size.width
                    translationY = OFFSCREEN_SLOT_PX
                } else {
                    alpha = 1f
                    translationX = resolvePortraitOverlayTranslationX(p, size.width, isLeftSlot = false)
                    translationY = 0f
                }
            }
        }
        }
    }
}
