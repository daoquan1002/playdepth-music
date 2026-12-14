/**
 * NowPlayingTabletLayout — Adaptive tablet Now Playing presentations for all tablet aspect ratios.
 *
 * @remarks
 * Implements dual-interface parity (Modern ambient backdrop & Classic Material 3 surfaces) across
 * both tablet orientations:
 * - **Landscape (Apple Music TV style):** Framed rounded cover with centered badges/title/artist.
 *   Focus mode centers the hero; opening Lyrics or Queue splits cleanly into a 2-column stage.
 *   All playback controls live in an auto-hiding floating HUD (top album/action pills + bottom
 *   floating control card) revealed on tap and auto-hidden after 5 seconds when enabled.
 * - **Portrait (Full HUD + Inline Swap Slot):** Persistent top bar and full bottom control deck
 *   with a shared center slot that swaps smoothly between the framed rounded album cover, synced
 *   lyrics, and the drag-reorderable inline queue.
 *
 * All dimensions derive dynamically from [BoxWithConstraints] bounds so 16:10, 16:9, 4:3, 3:2,
 * unfolded foldables, and compact 8" tablets stay balanced without clipping or overlap.
 *
 * @see NowPlayingSheet
 */
package com.quandot.musicplayer.feature.nowplaying.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.database.lyrics.LyricsFetchOptions
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.predictiveBackInline
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.designsystem.components.lyrics.LyricsDelayConfig
import com.quandot.musicplayer.core.designsystem.components.lyrics.NowPlayingLyricsPanel
import com.quandot.musicplayer.feature.nowplaying.ui.components.LandscapeHeroStageBlock
import com.quandot.musicplayer.core.designsystem.components.MarqueeFadingText
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingSeekbar
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingTransportControls
import com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingUtilityButtons
import com.quandot.musicplayer.feature.nowplaying.ui.components.TabletFloatingControlsRow
import com.quandot.musicplayer.feature.nowplaying.ui.components.TabletInlineQueuePanel
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette

// ═══ Constants ═══
private val PHONE_LANDSCAPE_HUD_SHAPE = RoundedCornerShape(24.dp)
private val TABLET_LANDSCAPE_HUD_SHAPE = RoundedCornerShape(28.dp)

// ═══ Landscape TV-Style Player (Tablet Landscape + Phone Landscape with Auto-Hiding Floating HUD) ═══
@Composable
internal fun TabletLandscapeNowPlaying(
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
    isPhoneLandscape: Boolean,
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
    lyricsEnhancementConfig: LyricsEnhancementConfig = LyricsEnhancementConfig(),
    lyricsCacheVersion: Int,
    marqueeIterations: Int,
    isSheetActive: Boolean,
    palette: NowPlayingPalette,
    heroInk: LandscapeHeroInk,
    hudColors: LandscapeHudColors,
    lyricsPrimaryColor: Color,
    lyricsSecondaryColor: Color,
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
    val stageMode = when {
        showLyrics -> TabletStageMode.LYRICS
        showQueue -> TabletStageMode.QUEUE
        else -> TabletStageMode.FOCUS
    }
    val isSplit = stageMode != TabletStageMode.FOCUS

    var isHudVisible by remember { mutableStateOf(value = false) }
    var hudInteractionNonce by remember { mutableIntStateOf(0) }
    var isUserSeekingHud by remember { mutableStateOf(value = false) }

    val motionConfigState = LocalMotionConfig.current
    val animationsEnabled = motionConfigState.value.animationsEnabled
    val splitProgressAnim = remember { Animatable(if (isSplit) 1f else 0f) }
    val lyricsPaneAlphaAnim = remember { Animatable(if (stageMode == TabletStageMode.LYRICS) 1f else 0f) }
    val queuePaneAlphaAnim = remember { Animatable(if (stageMode == TabletStageMode.QUEUE) 1f else 0f) }
    var hasMountedLyrics by remember { mutableStateOf(stageMode == TabletStageMode.LYRICS) }
    var hasMountedQueue by remember { mutableStateOf(stageMode == TabletStageMode.QUEUE) }

    LaunchedEffect(isSheetActive) {
        if (!isSheetActive) {
            isHudVisible = false
            isUserSeekingHud = false
            splitProgressAnim.snapTo(0f)
            lyricsPaneAlphaAnim.snapTo(0f)
            queuePaneAlphaAnim.snapTo(0f)
        }
    }

    LaunchedEffect(stageMode, isSheetActive) {
        if (!isSheetActive) return@LaunchedEffect
        val animEnabled = motionConfigState.value.animationsEnabled
        val targetSplit = if (stageMode != TabletStageMode.FOCUS) 1f else 0f

        // 1. Launch the Hero left/right glide immediately on Frame 0 before any right-pane composition
        val heroJob = launch {
            if (animEnabled) {
                splitProgressAnim.animateTo(
                    targetValue = targetSplit,
                    animationSpec = M3Motion.spatialSpring(
                        stiffness = Spring.StiffnessMediumLow,
                        visibilityThreshold = LANDSCAPE_GLIDE_EPSILON,
                    ),
                )
            } else {
                splitProgressAnim.snapTo(targetSplit)
            }
        }

        // 2. Fade inactive right pane purely on GPU without tearing down its LazyColumn mid-glide
        if (stageMode != TabletStageMode.LYRICS) {
            launch {
                if (animEnabled && (lyricsPaneAlphaAnim.value > LANDSCAPE_GLIDE_EPSILON)) {
                    lyricsPaneAlphaAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = 120, easing = M3Motion.EmphasizedAccelerate),
                    )
                } else {
                    lyricsPaneAlphaAnim.snapTo(0f)
                }
            }
        }
        if (stageMode != TabletStageMode.QUEUE) {
            launch {
                if (animEnabled && (queuePaneAlphaAnim.value > LANDSCAPE_GLIDE_EPSILON)) {
                    queuePaneAlphaAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = 120, easing = M3Motion.EmphasizedAccelerate),
                    )
                } else {
                    queuePaneAlphaAnim.snapTo(0f)
                }
            }
        }

        // 3. Stagger first-time right-pane inflation until Hero clears 90% of its glide, then
        //    yield one frame so initial composition/layout never eats the first fade-in frames.
        when (stageMode) {
            TabletStageMode.LYRICS -> {
                if (!hasMountedLyrics) {
                    heroJob.join()
                    hasMountedLyrics = true
                    if (animEnabled) {
                        withFrameNanos { }
                    }
                } else if (animEnabled && (splitProgressAnim.value < 0.35f)) {
                    delay(40L.milliseconds)
                }
                if (animEnabled) {
                    lyricsPaneAlphaAnim.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = 220, easing = M3Motion.EmphasizedDecelerate),
                    )
                } else {
                    lyricsPaneAlphaAnim.snapTo(1f)
                }
            }
            TabletStageMode.QUEUE -> {
                if (!hasMountedQueue) {
                    heroJob.join()
                    hasMountedQueue = true
                    if (animEnabled) {
                        withFrameNanos { }
                    }
                } else if (animEnabled && (splitProgressAnim.value < 0.35f)) {
                    delay(40L.milliseconds)
                }
                if (animEnabled) {
                    queuePaneAlphaAnim.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = 190, easing = M3Motion.EmphasizedDecelerate),
                    )
                } else {
                    queuePaneAlphaAnim.snapTo(1f)
                }
            }
            TabletStageMode.FOCUS -> Unit
        }

        heroJob.join()
    }

    LaunchedEffect(isHudVisible, hudInteractionNonce, isUserSeekingHud, isSheetActive) {
        if (isSheetActive && isHudVisible && !isUserSeekingHud) {
            delay(TABLET_HUD_AUTO_HIDE_MS.milliseconds)
            isHudVisible = false
        }
    }

    val bumpHudTimer: () -> Unit = remember {
        {
            isHudVisible = true
            hudInteractionNonce++
        }
    }
    val hudProgressChange = remember(onProgressChange) {
        { progress: Float ->
            onProgressChange(progress)
            bumpHudTimer()
        }
    }
    val hudSeekingChanged = remember {
        { seeking: Boolean ->
            isUserSeekingHud = seeking
            if (!seeking) bumpHudTimer()
        }
    }
    val hudTogglePlay = remember(onTogglePlay) { { onTogglePlay(); bumpHudTimer() } }
    val hudStopAndReset = remember(onStopAndReset) { { onStopAndReset(); bumpHudTimer() } }
    val hudPrevious = remember(onPrevious) { { onPrevious(); bumpHudTimer() } }
    val hudNext = remember(onNext) { { onNext(); bumpHudTimer() } }
    val hudToggleShuffle = remember(onToggleShuffle) { { onToggleShuffle(); bumpHudTimer() } }
    val hudToggleRepeat = remember(onToggleRepeat) { { onToggleRepeat(); bumpHudTimer() } }
    val hudToggleLyrics = remember(onToggleLyrics) { { onToggleLyrics(); bumpHudTimer() } }
    val hudToggleLike = remember(onToggleLike) { { onToggleLike(); bumpHudTimer() } }
    val hudToggleQueue = remember(onToggleQueue) { { onToggleQueue(); bumpHudTimer() } }
    val hudShowSleepTimer = remember(onShowSleepTimer) {
        onShowSleepTimer?.let { cb ->
            {
                cb()
                bumpHudTimer()
            }
        }
    }
    val hudMoreClick = remember(onMoreClick) {
        onMoreClick?.let { cb ->
            {
                bumpHudTimer()
                cb()
            }
        }
    }

    val hudCardContainerColor = hudColors.containerColor
    val hudCardBorderColor = hudColors.borderColor
    val hudPalette = hudColors.palette

    val density = LocalDensity.current

    val hudTransition = updateTransition(
        targetState = isHudVisible,
        label = "LandscapeHudTransition",
    )
    val hudVisibilityState = hudTransition.animateFloat(
        transitionSpec = {
            M3Motion.spatialSpring(
                stiffness = Spring.StiffnessMediumLow,
                dampingRatio = Spring.DampingRatioNoBouncy,
                visibilityThreshold = 0.001f,
                enabled = animationsEnabled,
            )
        },
        label = "LandscapeHudVisibility",
    ) { visible ->
        if (visible) 1f else 0f
    }
    val isHudRendering by remember(isHudVisible, hudVisibilityState) {
        derivedStateOf { isHudVisible || (hudVisibilityState.value > 0.001f) }
    }
    val isLyricsPaneVisible by remember(showLyrics, lyricsPaneAlphaAnim) {
        derivedStateOf { showLyrics || (lyricsPaneAlphaAnim.value > 0.001f) }
    }
    val isQueuePaneVisible by remember(showQueue, queuePaneAlphaAnim) {
        derivedStateOf { showQueue || (queuePaneAlphaAnim.value > 0.001f) }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            // Fullscreen immersive landscape bypasses system bars and display cutout edge-to-edge
            .pointerInput(Unit) {
                detectTapGestures {
                    isHudVisible = !isHudVisible
                    if (isHudVisible) hudInteractionNonce++
                }
            },
    ) {
        val usableW = this.maxWidth
        val usableH = this.maxHeight
        val isPhoneShort = isPhoneLandscape || (usableH < 450.dp)
        val isCompactLandscape = isPhoneShort || (usableH < 560.dp)
        val isVeryShortPhone = usableH < 365.dp
        val isSquareish = usableW < (usableH * 1.25f)
        val isUltraWide = usableW >= (usableH * 1.80f)

        val stageHorizontalPad = if (isPhoneShort) {
            (usableW * 0.028f).coerceIn(14.dp, 28.dp)
        } else {
            (usableW * 0.036f).coerceIn(18.dp, 48.dp)
        }
        val stageVerticalPad = if (isPhoneShort) {
            (usableH * 0.025f).coerceIn(4.dp, 12.dp)
        } else {
            (usableH * 0.035f).coerceIn(10.dp, 28.dp)
        }
        val columnGap = if (isPhoneShort) {
            (usableW * 0.03f).coerceIn(14.dp, 28.dp)
        } else {
            (usableW * 0.036f).coerceIn(18.dp, 46.dp)
        }

        val focusCoverSize = if (isPhoneShort) {
            minOf(usableH * 0.54f, usableW * 0.34f, 220.dp).coerceAtLeast(124.dp)
        } else {
            minOf(usableH * 0.54f, usableW * 0.44f, 380.dp).coerceAtLeast(156.dp)
        }
        val splitCoverSize = if (isPhoneShort) {
            minOf(usableH * 0.50f, usableW * 0.25f, 192.dp).coerceAtLeast(108.dp)
        } else {
            minOf(usableH * 0.48f, usableW * 0.34f, 324.dp).coerceAtLeast(136.dp)
        }
        val coverCorner = if (isPhoneShort) 14.dp else if (isCompactLandscape) 16.dp else 20.dp

        val activeHeroLiftPx = remember(density, isPhoneLandscape, isCompactLandscape) {
            with(density) {
                when {
                    isPhoneLandscape -> 0.dp
                    isCompactLandscape -> (-24).dp
                    else -> (-32).dp
                }.toPx()
            }
        }
        val animatedHeroLiftState = hudTransition.animateFloat(
            transitionSpec = {
                M3Motion.spatialSpring(
                    stiffness = Spring.StiffnessMediumLow,
                    visibilityThreshold = 0.5f,
                    enabled = animationsEnabled,
                )
            },
            label = "TabletHeroHudLift",
        ) { visible ->
            if (visible) activeHeroLiftPx else 0f
        }
        val baseSyncBottomPad = if (isPhoneShort) 8.dp else 14.dp
        val activeSyncBottomPad = when {
            isPhoneLandscape -> 16.dp
            isCompactLandscape -> 118.dp
            else -> 136.dp
        }
        val activeSyncOffsetYPx = remember(density, baseSyncBottomPad, activeSyncBottomPad) {
            with(density) { (baseSyncBottomPad - activeSyncBottomPad).toPx() }
        }
        val animatedSyncOffsetYPxState = hudTransition.animateFloat(
            transitionSpec = {
                M3Motion.snappySpring(
                    visibilityThreshold = 0.5f,
                    enabled = animationsEnabled,
                )
            },
            label = "TabletLyricsSyncClearance",
        ) { visible ->
            if (visible) activeSyncOffsetYPx else 0f
        }

        // ── Main Content Stage: Persistent Hero glides smoothly center <-> left; Lyrics/Queue fades cleanly ──
        val stageW = (usableW - (stageHorizontalPad * 2)).coerceAtLeast(160.dp)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = stageHorizontalPad, vertical = stageVerticalPad),
        ) {
            val leftWeight = when {
                isPhoneShort && isUltraWide -> 0.37f
                isPhoneShort -> 0.41f
                isSquareish -> 0.43f
                else -> 0.40f
            }
            val splitLeftWidth = ((stageW - columnGap) * leftWeight).coerceAtLeast(136.dp)
            val rightPaneWidth = (stageW - splitLeftWidth - columnGap).coerceAtLeast(160.dp)
            val splitScale = (splitCoverSize / focusCoverSize).coerceIn(0.74f, 0.94f)
            val heroBaseWidth = minOf(
                splitLeftWidth / splitScale,
                stageW * 0.76f,
                560.dp,
            ).coerceAtLeast(focusCoverSize)
            val splitShiftXPx = remember(density, splitLeftWidth, stageW) {
                with(density) { ((splitLeftWidth / 2f) - (stageW / 2f)).toPx() }
            }
            val paneRevealSlidePx = remember(density) { with(density) { 18.dp.toPx() } }
            val splitProgressProvider = remember(splitProgressAnim) { { splitProgressAnim.value } }
            val heroLiftPxProvider = remember(animatedHeroLiftState) { { animatedHeroLiftState.value } }
            val syncButtonOffsetYPxProvider = remember(animatedSyncOffsetYPxState) {
                { animatedSyncOffsetYPxState.value }
            }

            // Right Pane (Lyrics / Queue): staggered first-mount + GPU keep-alive parking while sheet stays open
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(rightPaneWidth)
                    .fillMaxHeight(),
            ) {
                if (hasMountedLyrics) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(if (stageMode == TabletStageMode.LYRICS) 1f else 0f)
                            .focusProperties { canFocus = stageMode == TabletStageMode.LYRICS }
                            .graphicsLayer {
                                val a = lyricsPaneAlphaAnim.value
                                alpha = a
                                translationX = if ((stageMode == TabletStageMode.LYRICS) || (a > 0.01f)) {
                                    (1f - a) * paneRevealSlidePx
                                } else {
                                    LANDSCAPE_OFFSCREEN_TRANSLATION_PX
                                }
                            },
                    ) {
                        val wallpaperState = LocalAppWallpaperState.current.value
                        val hasWallpaper = wallpaperState.enabled && wallpaperState.hasWallpaper
                        val classicSurface = MaterialTheme.colorScheme.surface
                        NowPlayingLyricsPanel(
                            song = song,
                            currentPositionMsFlow = currentPositionMsFlow,
                            isActive = isSheetActive && isLyricsPaneVisible,
                            isPlaying = isPlaying,
                            isCompact = isCompactLandscape,
                            isTabletExpanded = !isCompactLandscape,
                            syncButtonBottomPadding = baseSyncBottomPad,
                            syncButtonOffsetYPxProvider = syncButtonOffsetYPxProvider,
                            onSeekToMs = onSeekToMs,
                            fontSizeMode = lyricsFontSize,
                            alignmentMode = lyricsAlignment,
                            autoScrollEnabled = lyricsAutoScroll,
                            delayConfig = lyricsDelayConfig,
                            songSyncDelayMs = songLyricsDelayMs,
                            onSongSyncDelayChange = onSongLyricsDelayChange,
                            fetchOptions = lyricsFetchOptions,
                            enhancementConfig = lyricsEnhancementConfig,
                            lyricsCacheVersion = lyricsCacheVersion,
                            onLyricsCacheUpdated = null,
                            primaryContentColor = lyricsPrimaryColor,
                            secondaryContentColor = lyricsSecondaryColor,
                            accentColor = palette.accentColor,
                            chipContainerColor = palette.chipContainerColor,
                            chipContentColor = palette.chipContentColor,
                            edgeFadeTopColor = if (!isModernStyle && !hasWallpaper) classicSurface else null,
                            edgeFadeBottomColor = if (!isModernStyle && !hasWallpaper) classicSurface else null,
                            modifier = Modifier
                                .fillMaxSize()
                                .predictiveBackInline(lyricsBackState),
                        )
                    }
                }

                if (hasMountedQueue) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(if (stageMode == TabletStageMode.QUEUE) 1f else 0f)
                            .focusProperties { canFocus = stageMode == TabletStageMode.QUEUE }
                            .graphicsLayer {
                                val a = queuePaneAlphaAnim.value
                                alpha = a
                                translationX = if ((stageMode == TabletStageMode.QUEUE) || (a > 0.01f)) {
                                    0f
                                } else {
                                    LANDSCAPE_OFFSCREEN_TRANSLATION_PX
                                }
                            },
                    ) {
                        TabletInlineQueuePanel(
                            song = song,
                            isPlaying = isPlaying,
                            queue = queue,
                            queueSource = queueSource,
                            isActive = isSheetActive && isQueuePaneVisible,
                            isShuffle = isShuffle,
                            isModernStyle = isModernStyle,
                            isLightAmbientBg = isLightAmbientBg,
                            isCompactRows = isPhoneShort,
                            borderless = false,
                            palette = palette,
                            viewModel = viewModel,
                            bottomExtraPadding = if (!isPhoneLandscape) 124.dp else 12.dp,
                            onSelectSongFromQueue = onSelectSongFromQueue,
                            onReorderQueue = onReorderQueue,
                            onRemoveFromQueue = onRemoveFromQueue,
                            modifier = Modifier
                                .fillMaxSize()
                                .predictiveBackInline(queueBackState),
                        )
                    }
                }
            }

            // Isolated skippable Hero Block: skips recomposition on split/HUD toggles and caches into
            // a single HWUI GPU texture during active glide to eliminate per-frame glyph & shadow re-rasterization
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
                song = song,
                isPlaying = isPlaying,
                audioSpecsFlow = audioSpecsFlow,
                audioOutputStateFlow = audioOutputStateFlow,
                isSheetActive = isSheetActive,
                isModernStyle = isModernStyle,
                showTrackBadges = showTrackBadges,
                marqueeIterations = marqueeIterations,
                heroPalette = heroPalette,
                heroBaseWidth = heroBaseWidth,
                focusCoverSize = focusCoverSize,
                coverCorner = coverCorner,
                splitScale = splitScale,
                splitShiftXPx = splitShiftXPx,
                spacing = when {
                    isVeryShortPhone -> 6.dp
                    isPhoneShort -> 9.dp
                    isCompactLandscape -> 12.dp
                    else -> 18.dp
                },
                titleFontSp = when {
                    isVeryShortPhone -> 18f
                    isPhoneShort -> 20.5f
                    isCompactLandscape -> 26f
                    else -> 30f
                },
                artistFontSp = when {
                    isVeryShortPhone -> 12.5f
                    isPhoneShort -> 14f
                    isCompactLandscape -> 15.5f
                    else -> 17.5f
                },
                isCompactHeight = isCompactLandscape,
                splitProgressProvider = splitProgressProvider,
                heroLiftPxProvider = heroLiftPxProvider,
                onPathBadgeClick = onPathBadgeClick,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // ── Floating Top HUD Pills (Collapse | Album Title Only | More) ──
        // Kept pre-warmed and animated purely in GPU graphicsLayer to avoid mount/layout stutter on toggle
        val topHudSlidePx = remember(density, isPhoneShort) {
            with(density) { (if (isPhoneShort) 28.dp else 36.dp).toPx() }
        }
        val bottomHudSlidePx = remember(density, isPhoneLandscape) {
            with(density) { (if (isPhoneLandscape) 48.dp else 40.dp).toPx() }
        }

        val topBtnSize = if (isPhoneShort) 36.dp else 44.dp
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(
                    horizontal = if (isPhoneShort) 14.dp else 20.dp,
                    vertical = if (isPhoneShort) 6.dp else 12.dp,
                )
                .graphicsLayer {
                    val p = hudVisibilityState.value.coerceIn(0f, 1f)
                    alpha = p
                    translationY = if (p <= 0.001f) -100_000f else -topHudSlidePx * (1f - p)
                },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = hudCardContainerColor,
                    border = BorderStroke(1.dp, hudCardBorderColor),
                    shadowElevation = 0.dp,
                ) {
                    IconButton(
                        onClick = onDismissRequest,
                        modifier = Modifier.size(topBtnSize),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ExpandMore,
                            contentDescription = stringResource(R.string.cd_collapse),
                            tint = hudPalette.primaryContentColor,
                            modifier = Modifier.size(if (isPhoneShort) 22.dp else 26.dp),
                        )
                    }
                }

                // Album title only (no DAC name) — tap to open the current song's album
                Surface(
                    shape = CircleShape,
                    color = hudCardContainerColor,
                    border = BorderStroke(1.dp, hudCardBorderColor),
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .padding(horizontal = 10.dp)
                        .widthIn(max = minOf(usableW * 0.54f, 420.dp)),
                ) {
                    Box(
                        modifier = Modifier
                            .then(
                                if (onOpenSongAlbum != null) {
                                    Modifier.noRippleClickable(onClick = onOpenSongAlbum)
                                } else {
                                    Modifier
                                },
                            )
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
                        color = hudCardContainerColor,
                        border = BorderStroke(1.dp, hudCardBorderColor),
                        shadowElevation = 0.dp,
                    ) {
                        IconButton(
                            onClick = hudMoreClick,
                            modifier = Modifier.size(topBtnSize),
                        ) {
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

        // ── Floating Bottom Control Card ──
        // Phone Landscape: larger 3-row floating card matching Phone Portrait HUD layout (Seekbar -> Transport -> Utility)
        // Tablet Landscape: sleek 2-row wide horizontal floating card (Inline Seekbar -> 3-zone Controls)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    horizontal = if (isPhoneLandscape) 16.dp else 20.dp,
                    vertical = if (isPhoneLandscape) 10.dp else if (isCompactLandscape) 12.dp else 18.dp,
                )
                .graphicsLayer {
                    val p = hudVisibilityState.value.coerceIn(0f, 1f)
                    alpha = p
                    translationY = if (p <= 0.001f) 100_000f else bottomHudSlidePx * (1f - p)
                },
        ) {
            if (isPhoneLandscape) {
                val phoneCardWidth = minOf((usableW - 36.dp).coerceAtLeast(0.dp), 420.dp)

                Surface(
                    shape = PHONE_LANDSCAPE_HUD_SHAPE,
                    color = hudCardContainerColor,
                    border = BorderStroke(1.dp, hudCardBorderColor),
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .width(phoneCardWidth)
                        .pointerInput(Unit) {
                            detectTapGestures { bumpHudTimer() }
                        },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        // Row 1: Compact Portrait-style Seekbar + timestamps underneath
                        NowPlayingSeekbar(
                            songId = song.id,
                            instanceId = song.instanceId,
                            progressFlow = progressFlow,
                            currentPositionMsFlow = currentPositionMsFlow,
                            durationMs = song.duration,
                            isActive = isSheetActive && isHudRendering,
                            isPlaying = isPlaying,
                            seekbarStyle = nowPlayingSeekbarStyle,
                            formattedDuration = song.formattedDuration,
                            palette = hudPalette,
                            onProgressChange = hudProgressChange,
                            isCompact = true,
                            inlineTimestamps = false,
                            slimVertical = true,
                            onSeekingChanged = hudSeekingChanged,
                        )

                        // Row 2: Portrait-style Transport Controls (compact height for sleek card)
                        NowPlayingTransportControls(
                            isPlaying = isPlaying,
                            isShuffle = isShuffle,
                            repeatMode = repeatMode,
                            palette = hudPalette,
                            onToggleShuffle = hudToggleShuffle,
                            onPrevious = hudPrevious,
                            onTogglePlay = hudTogglePlay,
                            onStopAndReset = hudStopAndReset,
                            onNext = hudNext,
                            onToggleRepeat = hudToggleRepeat,
                            isCompact = true,
                        )

                        // Row 3: Portrait-style 4-icon Utility Row (Lyrics, Favorite, Sleep Timer, Queue)
                        NowPlayingUtilityButtons(
                            isLiked = isLiked,
                            showLyrics = showLyrics,
                            showQueueSheet = showQueue,
                            sleepTimerMinutes = 0,
                            sleepTimerRemainingSecFlow = sleepTimerRemainingSecFlow,
                            isSheetActive = isSheetActive && isHudRendering,
                            palette = hudPalette,
                            onToggleLyrics = hudToggleLyrics,
                            onToggleLike = hudToggleLike,
                            onShowSleepTimer = hudShowSleepTimer,
                            onShowQueue = hudToggleQueue,
                            isCompact = true,
                            sleepTimerMinutesFlow = sleepTimerMinutesFlow,
                        )
                    }
                }
            } else {
                val cardWidth = minOf((usableW - 40.dp).coerceAtLeast(0.dp), 740.dp)
                val showPillTextLabels = cardWidth >= 520.dp

                Surface(
                    shape = TABLET_LANDSCAPE_HUD_SHAPE,
                    color = hudCardContainerColor,
                    border = BorderStroke(1.dp, hudCardBorderColor),
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .width(cardWidth)
                        .pointerInput(Unit) {
                            // Consume taps inside the card so tapping empty card space resets the 5s timer instead of hiding HUD
                            detectTapGestures { bumpHudTimer() }
                        },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = if (isCompactLandscape) 16.dp else 22.dp,
                                vertical = if (isCompactLandscape) 8.dp else 12.dp,
                            ),
                        verticalArrangement = Arrangement.spacedBy(if (isCompactLandscape) 2.dp else 6.dp),
                    ) {
                        // Row 1: Inline Elapsed • M3 Expressive Seekbar (Wavy/Slider) • Total
                        NowPlayingSeekbar(
                            songId = song.id,
                            instanceId = song.instanceId,
                            progressFlow = progressFlow,
                            currentPositionMsFlow = currentPositionMsFlow,
                            durationMs = song.duration,
                            isActive = isSheetActive && isHudRendering,
                            isPlaying = isPlaying,
                            seekbarStyle = nowPlayingSeekbarStyle,
                            formattedDuration = song.formattedDuration,
                            palette = hudPalette,
                            onProgressChange = hudProgressChange,
                            isCompact = false,
                            inlineTimestamps = true,
                            onSeekingChanged = hudSeekingChanged,
                        )

                        // Row 2: Left Utilities • Center Transport • Right Utilities
                        TabletFloatingControlsRow(
                            isPlaying = isPlaying,
                            isShuffle = isShuffle,
                            repeatMode = repeatMode,
                            isLiked = isLiked,
                            showLyrics = showLyrics,
                            showQueue = showQueue,
                            sleepTimerMinutes = 0,
                            sleepTimerMinutesFlow = sleepTimerMinutesFlow,
                            sleepTimerRemainingSecFlow = sleepTimerRemainingSecFlow,
                            isActive = isSheetActive && isHudRendering,
                            palette = hudPalette,
                            isCompact = isCompactLandscape,
                            showPillTextLabels = showPillTextLabels,
                            onToggleLyrics = hudToggleLyrics,
                            onToggleLike = hudToggleLike,
                            onToggleShuffle = hudToggleShuffle,
                            onPrevious = hudPrevious,
                            onTogglePlay = hudTogglePlay,
                            onStopAndReset = hudStopAndReset,
                            onNext = hudNext,
                            onToggleRepeat = hudToggleRepeat,
                            onShowSleepTimer = hudShowSleepTimer,
                            onToggleQueue = hudToggleQueue,
                        )
                    }
                }
            }
        }
    }
}

