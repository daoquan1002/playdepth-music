/** NowPlayingTabletLayout — Adaptive tablet landscape player, geometry metrics, stage transitions, and HUD state. */
package com.quandot.musicplayer.feature.nowplaying.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState

// ═══ Constants & Shapes ═══
internal const val TABLET_HUD_AUTO_HIDE_MS: Long = 5_000L
internal const val TABLET_MARQUEE_REPEAT_DELAY_MS: Int = 2000
internal const val TABLET_MARQUEE_INITIAL_DELAY_MS: Int = 1200
internal const val LANDSCAPE_OFFSCREEN_TRANSLATION_PX: Float = 100_000f
internal const val LANDSCAPE_GLIDE_EPSILON: Float = 0.001f

internal val PHONE_LANDSCAPE_HUD_SHAPE = RoundedCornerShape(24.dp)
internal val TABLET_LANDSCAPE_HUD_SHAPE = RoundedCornerShape(28.dp)

// ═══ Stage Mode, Color & Metrics Models ═══
/** Display modes for the right-hand panel in tablet landscape player layouts. */
internal enum class TabletStageMode {
    FOCUS,
    LYRICS,
    QUEUE,
}

/** Primary and secondary text ink colors calculated for the tablet landscape hero artwork card. */
@Immutable
internal data class LandscapeHeroInk(
    val focusPrimary: Color,
    val focusSecondary: Color,
)

/** Container and border colors for the floating tablet landscape HUD bar. */
internal data class LandscapeHudColors(
    val containerColor: Color,
    val borderColor: Color,
    val palette: NowPlayingPalette,
)

internal data class TabletLandscapeMetrics(
    val usableW: Dp,
    val usableH: Dp,
    val isPhoneShort: Boolean,
    val isCompactLandscape: Boolean,
    val isVeryShortPhone: Boolean,
    val isSquareish: Boolean,
    val isUltraWide: Boolean,
    val stageHorizontalPad: Dp,
    val stageVerticalPad: Dp,
    val columnGap: Dp,
    val focusCoverSize: Dp,
    val splitCoverSize: Dp,
    val coverCorner: Dp,
)

internal fun computeTabletLandscapeMetrics(
    usableW: Dp,
    usableH: Dp,
    isPhoneLandscape: Boolean,
): TabletLandscapeMetrics {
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
    val coverCorner = when {
        isPhoneShort -> 14.dp
        isCompactLandscape -> 16.dp
        else -> 20.dp
    }
    return TabletLandscapeMetrics(
        usableW = usableW,
        usableH = usableH,
        isPhoneShort = isPhoneShort,
        isCompactLandscape = isCompactLandscape,
        isVeryShortPhone = isVeryShortPhone,
        isSquareish = isSquareish,
        isUltraWide = isUltraWide,
        stageHorizontalPad = stageHorizontalPad,
        stageVerticalPad = stageVerticalPad,
        columnGap = columnGap,
        focusCoverSize = focusCoverSize,
        splitCoverSize = splitCoverSize,
        coverCorner = coverCorner,
    )
}

// ═══ Stage Transition Choreographer ═══
internal suspend fun runTabletStageTransition(
    stageMode: TabletStageMode,
    animEnabled: Boolean,
    splitProgressAnim: Animatable<Float, AnimationVector1D>,
    lyricsPaneAlphaAnim: Animatable<Float, AnimationVector1D>,
    queuePaneAlphaAnim: Animatable<Float, AnimationVector1D>,
    hasMountedLyrics: () -> Boolean,
    onMountLyrics: () -> Unit,
    hasMountedQueue: () -> Boolean,
    onMountQueue: () -> Unit,
) = coroutineScope {
    val targetSplit = if (stageMode != TabletStageMode.FOCUS) 1f else 0f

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

    suspend fun hidePane(alphaAnim: Animatable<Float, AnimationVector1D>) {
        if (animEnabled && (alphaAnim.value > LANDSCAPE_GLIDE_EPSILON)) {
            alphaAnim.animateTo(
                targetValue = 0f,
                animationSpec = M3Motion.spatialSpring(
                    stiffness = Spring.StiffnessMediumLow,
                    visibilityThreshold = LANDSCAPE_GLIDE_EPSILON,
                ),
            )
        } else {
            alphaAnim.snapTo(0f)
        }
    }

    suspend fun revealPane(
        alphaAnim: Animatable<Float, AnimationVector1D>,
        hasMounted: () -> Boolean,
        onMount: () -> Unit,
    ) {
        if (!hasMounted()) {
            heroJob.join()
            onMount()
            if (animEnabled) withFrameNanos { }
        } else if (animEnabled && (splitProgressAnim.value < 0.35f)) {
            delay(40L.milliseconds)
        }
        if (animEnabled) {
            alphaAnim.animateTo(
                targetValue = 1f,
                animationSpec = M3Motion.spatialSpring(
                    stiffness = Spring.StiffnessMediumLow,
                    visibilityThreshold = LANDSCAPE_GLIDE_EPSILON,
                ),
            )
        } else {
            alphaAnim.snapTo(1f)
        }
    }

    if (stageMode != TabletStageMode.LYRICS) launch { hidePane(lyricsPaneAlphaAnim) }
    if (stageMode != TabletStageMode.QUEUE) launch { hidePane(queuePaneAlphaAnim) }

    when (stageMode) {
        TabletStageMode.LYRICS -> revealPane(lyricsPaneAlphaAnim, hasMountedLyrics, onMountLyrics)
        TabletStageMode.QUEUE -> revealPane(queuePaneAlphaAnim, hasMountedQueue, onMountQueue)
        TabletStageMode.FOCUS -> Unit
    }

    heroJob.join()
}

/** Returns true when tablet HUD and split pane mounts should reset after sheet close finishes. */
internal fun shouldResetTabletHudAndMounts(
    isSheetOpen: Boolean,
    isSheetActive: Boolean,
): Boolean = !isSheetOpen && !isSheetActive

// ═══ Landscape TV-Style Player ═══
@Composable
internal fun TabletLandscapeNowPlaying(
    input: NowPlayingPlaybackInput,
    actions: NowPlayingActions,
    links: NowPlayingLinksState,
    visuals: NowPlayingVisualState,
    audioOutputStateFlow: StateFlow<AudioOutputUiState>?,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean = false,
    isLightAmbientBg: Boolean,
    isPhoneLandscape: Boolean,
    showLyrics: Boolean,
    showQueue: Boolean,
    marqueeIterations: Int,
    isSheetActive: Boolean,
    isSheetOpen: Boolean = isSheetActive,
    lyricsBackState: PredictiveBackState,
    queueBackState: PredictiveBackState,
    viewModel: MusicViewModel?,
) {
    val stageMode = when {
        showLyrics -> TabletStageMode.LYRICS
        showQueue -> TabletStageMode.QUEUE
        else -> TabletStageMode.FOCUS
    }
    val isSplit = stageMode != TabletStageMode.FOCUS

    var isHudVisible by rememberSaveable { mutableStateOf(value = false) }
    var hudInteractionNonce by remember { mutableIntStateOf(0) }
    var isUserSeekingHud by remember { mutableStateOf(value = false) }

    val motionConfigState = LocalMotionConfig.current
    val animationsEnabled = motionConfigState.value.animationsEnabled
    val splitProgressAnim = remember { Animatable(if (isSplit) 1f else 0f) }
    val lyricsPaneAlphaAnim = remember { Animatable(if (stageMode == TabletStageMode.LYRICS) 1f else 0f) }
    val queuePaneAlphaAnim = remember { Animatable(if (stageMode == TabletStageMode.QUEUE) 1f else 0f) }
    var hasMountedLyrics by remember { mutableStateOf(stageMode == TabletStageMode.LYRICS) }
    var hasMountedQueue by remember { mutableStateOf(stageMode == TabletStageMode.QUEUE) }

    LaunchedEffect(isSheetOpen, isSheetActive) {
        if (shouldResetTabletHudAndMounts(isSheetOpen = isSheetOpen, isSheetActive = isSheetActive)) {
            isHudVisible = false
            isUserSeekingHud = false
            hasMountedLyrics = false
            hasMountedQueue = false
            splitProgressAnim.snapTo(0f)
            lyricsPaneAlphaAnim.snapTo(0f)
            queuePaneAlphaAnim.snapTo(0f)
        } else if (!isSheetActive) {
            isUserSeekingHud = false
        }
    }

    LaunchedEffect(stageMode, isSheetActive) {
        if (!isSheetActive) return@LaunchedEffect
        runTabletStageTransition(
            stageMode = stageMode,
            animEnabled = motionConfigState.value.animationsEnabled,
            splitProgressAnim = splitProgressAnim,
            lyricsPaneAlphaAnim = lyricsPaneAlphaAnim,
            queuePaneAlphaAnim = queuePaneAlphaAnim,
            hasMountedLyrics = { hasMountedLyrics },
            onMountLyrics = { hasMountedLyrics = true },
            hasMountedQueue = { hasMountedQueue },
            onMountQueue = { hasMountedQueue = true },
        )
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
    val hudSeekingChanged = remember {
        { seeking: Boolean ->
            isUserSeekingHud = seeking
            if (!seeking) bumpHudTimer()
        }
    }

    val density = LocalDensity.current
    val hudTransition = updateTransition(targetState = isHudVisible, label = "LandscapeHudTransition")
    val hudVisibilityState = hudTransition.animateFloat(
        transitionSpec = {
            M3Motion.spatialSpring(
                stiffness = Spring.StiffnessMediumLow,
                dampingRatio = Spring.DampingRatioNoBouncy,
                visibilityThreshold = LANDSCAPE_GLIDE_EPSILON,
                enabled = animationsEnabled,
            )
        },
        label = "LandscapeHudVisibility",
    ) { visible -> if (visible) 1f else 0f }

    val isHudRendering by remember(isHudVisible, hudVisibilityState) {
        derivedStateOf { isHudVisible || (hudVisibilityState.value > LANDSCAPE_GLIDE_EPSILON) }
    }
    val isLyricsPaneVisible by remember(showLyrics, lyricsPaneAlphaAnim) {
        derivedStateOf { showLyrics || (lyricsPaneAlphaAnim.value > LANDSCAPE_GLIDE_EPSILON) }
    }
    val isQueuePaneVisible by remember(showQueue, queuePaneAlphaAnim) {
        derivedStateOf { showQueue || (queuePaneAlphaAnim.value > LANDSCAPE_GLIDE_EPSILON) }
    }

    val layoutDirection = LocalLayoutDirection.current
    val windowSize = LocalWindowInfo.current.containerSize
    val maxWidth = with(density) { windowSize.width.toDp() }
    val maxHeight = with(density) { windowSize.height.toDp() }
    val cutoutPadding = WindowInsets.displayCutout.asPaddingValues()
    val symmetricCutoutPad = maxOf(
        cutoutPadding.calculateStartPadding(layoutDirection),
        cutoutPadding.calculateEndPadding(layoutDirection),
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures {
                    isHudVisible = !isHudVisible
                    if (isHudVisible) hudInteractionNonce++
                }
            },
    ) {
        val cutoutSafeUsableW = (maxWidth - (symmetricCutoutPad * 2)).coerceAtLeast(0.dp)
        val metrics = computeTabletLandscapeMetrics(cutoutSafeUsableW, maxHeight, isPhoneLandscape)
        val usableW = metrics.usableW

        val activeHeroLiftPx = remember(density, isPhoneLandscape, metrics.isCompactLandscape) {
            with(density) {
                when {
                    isPhoneLandscape -> 0.dp
                    metrics.isCompactLandscape -> (-24).dp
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
        ) { visible -> if (visible) activeHeroLiftPx else 0f }

        val baseSyncBottomPad = if (metrics.isPhoneShort) 8.dp else 14.dp
        val activeSyncBottomPad = when {
            isPhoneLandscape -> 16.dp
            metrics.isCompactLandscape -> 118.dp
            else -> 136.dp
        }
        val activeSyncOffsetYPx = remember(density, baseSyncBottomPad, activeSyncBottomPad) {
            with(density) { (baseSyncBottomPad - activeSyncBottomPad).toPx() }
        }
        val animatedSyncOffsetYPxState = hudTransition.animateFloat(
            transitionSpec = {
                M3Motion.snappySpring(visibilityThreshold = 0.5f, enabled = animationsEnabled)
            },
            label = "TabletLyricsSyncClearance",
        ) { visible -> if (visible) activeSyncOffsetYPx else 0f }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = symmetricCutoutPad),
        ) {
            val stageW = (usableW - (metrics.stageHorizontalPad * 2)).coerceAtLeast(120.dp)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = metrics.stageHorizontalPad, vertical = metrics.stageVerticalPad),
            ) {
                val leftWeight = when {
                    metrics.isPhoneShort && metrics.isUltraWide -> 0.37f
                    metrics.isPhoneShort -> 0.41f
                    metrics.isSquareish -> 0.43f
                    else -> 0.40f
                }
                val availColsW = (stageW - metrics.columnGap).coerceAtLeast(0.dp)
                val splitLeftWidth = if (availColsW < 296.dp) {
                    availColsW * leftWeight
                } else {
                    (availColsW * leftWeight).coerceAtLeast(136.dp).coerceAtMost(availColsW - 160.dp)
                }
                val rightPaneWidth = (availColsW - splitLeftWidth).coerceAtLeast(0.dp)
                val splitScale = (metrics.splitCoverSize / metrics.focusCoverSize).coerceIn(0.74f, 0.94f)
                val heroBaseWidth = minOf(splitLeftWidth / splitScale, stageW * 0.76f, 560.dp)
                    .coerceAtLeast(metrics.focusCoverSize)
                val splitShiftXPx = remember(density, splitLeftWidth, stageW) {
                    with(density) { ((splitLeftWidth / 2f) - (stageW / 2f)).toPx() }
                }
                val paneRevealSlidePx = remember(density) { with(density) { 18.dp.toPx() } }

                TabletLandscapeSplitStage(
                    input = input,
                    actions = actions,
                    links = links,
                    visuals = visuals,
                    audioOutputStateFlow = audioOutputStateFlow,
                    stageMode = stageMode,
                    isSheetActive = isSheetActive,
                    isModernStyle = isModernStyle,
                    isAudioFluidActive = isAudioFluidActive,
                    isLightAmbientBg = isLightAmbientBg,
                    isPhoneLandscape = isPhoneLandscape,
                    metrics = metrics,
                    hasMountedLyrics = hasMountedLyrics,
                    hasMountedQueue = hasMountedQueue,
                    isLyricsPaneVisible = isLyricsPaneVisible,
                    isQueuePaneVisible = isQueuePaneVisible,
                    lyricsPaneAlphaAnim = lyricsPaneAlphaAnim,
                    queuePaneAlphaAnim = queuePaneAlphaAnim,
                    splitProgressProvider = remember(splitProgressAnim) { { splitProgressAnim.value } },
                    heroLiftPxProvider = remember(animatedHeroLiftState) { { animatedHeroLiftState.value } },
                    splitShiftXPx = splitShiftXPx,
                    splitScale = splitScale,
                    paneRevealSlidePx = paneRevealSlidePx,
                    rightPaneWidth = rightPaneWidth,
                    heroBaseWidth = heroBaseWidth,
                    baseSyncBottomPad = baseSyncBottomPad,
                    syncButtonOffsetYPxProvider = remember(animatedSyncOffsetYPxState) { { animatedSyncOffsetYPxState.value } },
                    marqueeIterations = marqueeIterations,
                    lyricsBackState = lyricsBackState,
                    queueBackState = queueBackState,
                    viewModel = viewModel,
                )
            }

            val topHudSlidePx = remember(density, metrics.isPhoneShort) {
                with(density) { (if (metrics.isPhoneShort) 28.dp else 36.dp).toPx() }
            }
            val bottomHudSlidePx = remember(density, isPhoneLandscape) {
                with(density) { (if (isPhoneLandscape) 48.dp else 40.dp).toPx() }
            }

            TabletLandscapeTopHud(
                song = input.song,
                isPhoneShort = metrics.isPhoneShort,
                topBtnSize = if (metrics.isPhoneShort) 36.dp else 44.dp,
                topHudSlidePx = topHudSlidePx,
                usableW = usableW,
                hudVisibilityState = hudVisibilityState,
                hudColors = visuals.landscapeHudColors,
                isHudRendering = isHudRendering,
                marqueeIterations = marqueeIterations,
                onDismissRequest = actions.onDismissRequest,
                onOpenSongAlbum = links.onOpenSongAlbum,
                hudMoreClick = remember(actions.onMoreClick) { actions.onMoreClick?.let { cb -> { bumpHudTimer(); cb() } } },
            )

            TabletLandscapeBottomHud(
                input = input,
                actions = actions,
                seekbarStyle = links.prefs.seekbarStyle,
                isPhoneLandscape = isPhoneLandscape,
                isCompactLandscape = metrics.isCompactLandscape,
                bottomHudSlidePx = bottomHudSlidePx,
                usableW = usableW,
                hudVisibilityState = hudVisibilityState,
                hudColors = visuals.landscapeHudColors,
                isSheetActive = isSheetActive,
                isHudRendering = isHudRendering,
                showLyrics = showLyrics,
                showQueue = showQueue,
                hudSeekingChanged = hudSeekingChanged,
                bumpHudTimer = bumpHudTimer,
            )
        }
    }
}
