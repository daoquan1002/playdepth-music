/** MainScreen — Root adaptive navigation shell, overlay coordinator, and pure visibility policies. */
package com.quandot.musicplayer.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

import com.quandot.musicplayer.SystemBarsColorController
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.PlaybackServiceGateway
import com.quandot.musicplayer.core.audio.UsbDacManager
import com.quandot.musicplayer.core.audio.UsbDacStatus
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.designsystem.components.FastDropdownOverlayHost
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.feature.dsp.ui.AudiophileDspPage
import com.quandot.musicplayer.feature.library.ui.MusicLibraryScreen
import com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSharedColorBridge
import com.quandot.musicplayer.feature.settings.ui.BluetoothAudioSettingsPage
import com.quandot.musicplayer.feature.settings.ui.SettingsScreen
import com.quandot.musicplayer.feature.settings.ui.UsbDacStatisticsPage
import com.quandot.musicplayer.feature.settings.ui.WebDavManagementScreen
import com.quandot.musicplayer.isColorDark

import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperBackdrop
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.LocalHasLeftRail
import com.quandot.musicplayer.core.designsystem.theme.LocalIsDarkTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalIsMotionTransitioning
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.PARALLAX_UNDERLAY_SHIFT_FRACTION
import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverSlot
import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverState
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.applyPredictiveBackSheetTransform
import com.quandot.musicplayer.core.designsystem.theme.parallaxUnderlay
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberDeviceCornerShape
import com.quandot.musicplayer.core.designsystem.theme.rememberParallaxSlideOverState
import com.quandot.musicplayer.core.designsystem.theme.rememberPredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.skipLayoutWhenHidden
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.YearGroup

// ═══ Constants ═══
internal const val VOLUME_HUD_TIMEOUT_MS = 1_600L
internal const val VOLUME_HUD_STEP_ANIM_MS = 70
internal const val NOW_PLAYING_SCRIM_MAX_ALPHA = 0.38f
internal const val ACTIVE_ANIM_THRESHOLD = 0.005f
internal const val BASE_LAYER_HIDE_EPSILON = 0.001f
internal const val BASE_LAYER_DRAG_HIDE_EPSILON = 0.0001f
internal const val OFFSCREEN_TRANSLATION_PX = 100_000f
internal const val NOW_PLAYING_RESTORE_GRACE_MS = 1_200L
internal const val NOW_PLAYING_PREWARM_DELAY_MS = 900L
internal const val MINI_PLAYER_PREWARM_DELAY_MS = 450L
internal const val MISSING_DETAIL_GRACE_MS = 800L
internal const val MAX_DETAIL_STACK_DEPTH = 16

internal const val Z_INDEX_HIDDEN_PREWARM = -1f
internal const val Z_INDEX_BASE_LAYER = 0f
internal const val Z_INDEX_NOW_PLAYING_SCRIM = 1f
internal const val Z_INDEX_NOW_PLAYING_SHEET = 2f
internal const val Z_INDEX_SECONDARY_OVERLAY = 3f
internal const val Z_INDEX_VOLUME_HUD = 4f

private val MINI_PLAYER_CLEARANCE_DP = 82.dp
private val NAV_SCRIM_EXTRA_HEIGHT_DP = 72.dp
private val VOLUME_HUD_MAX_WIDTH_DP = 460.dp

// ═══ Pure Policy Contracts ═══

internal fun resolveEffectiveNowPlayingOpen(
    showNowPlayingSheet: Boolean,
    hasCurrentSong: Boolean,
): Boolean = showNowPlayingSheet && hasCurrentSong

internal fun shouldDelayMissingSongCollapse(
    showNowPlayingSheet: Boolean,
    hasEverSeenSong: Boolean,
): Boolean = showNowPlayingSheet && !hasEverSeenSong

internal fun shouldHideBaseLayerForNowPlaying(
    hasCurrentSong: Boolean,
    isSheetFullyCovering: Boolean,
    dragFraction: Float,
    backProgress: Float,
    nowPlayingCoverage: Float,
): Boolean = hasCurrentSong &&
    isSheetFullyCovering &&
    (dragFraction <= BASE_LAYER_DRAG_HIDE_EPSILON) &&
    (backProgress <= BASE_LAYER_HIDE_EPSILON) &&
    (nowPlayingCoverage >= (1f - BASE_LAYER_HIDE_EPSILON))

internal fun shouldHideBaseLayer(
    nowPlayingCovers: Boolean,
    hasActiveSecondaryOverlay: Boolean,
    secondaryFullyCovering: Boolean,
): Boolean = nowPlayingCovers || (hasActiveSecondaryOverlay && secondaryFullyCovering)

internal fun resolveNowPlayingScrimAlpha(
    animProgress: Float,
    dragFraction: Float,
    backProgress: Float,
    scrimScale: Float = 1f,
): Float {
    if ((animProgress >= (1f - BASE_LAYER_HIDE_EPSILON)) &&
        (dragFraction <= BASE_LAYER_DRAG_HIDE_EPSILON) &&
        (backProgress <= BASE_LAYER_HIDE_EPSILON)
    ) {
        return 0f
    }
    val safeScale = if (scrimScale.isFinite()) scrimScale.coerceAtLeast(0f) else 1f
    return (animProgress * (1f - dragFraction) * (1f - backProgress) * safeScale)
        .coerceIn(0f, 1f) * NOW_PLAYING_SCRIM_MAX_ALPHA
}

internal fun computeDragHandoffScrimScale(
    remainingProgress: Float,
    currentDragFraction: Float,
): Float {
    val safeProgress = if (remainingProgress.isFinite()) remainingProgress.coerceIn(0f, 1f) else 1f
    if (safeProgress <= BASE_LAYER_HIDE_EPSILON) return 0f
    val safeDrag = if (currentDragFraction.isFinite()) currentDragFraction.coerceIn(0f, 1f) else 0f
    return ((1f - safeDrag) / safeProgress).coerceAtLeast(0f)
}

internal fun shouldPauseNowPlayingMotion(isSheetAnimRunning: Boolean): Boolean = isSheetAnimRunning

internal fun shouldKeepNowPlayingSheetActive(
    effectiveOpen: Boolean,
    animValue: Float,
): Boolean = effectiveOpen || (animValue > ACTIVE_ANIM_THRESHOLD)

private class NowPlayingCloseHandoffState {
    var pendingVelocityPerSec: Float = 0f
    val scrimScaleState = mutableFloatStateOf(1f)
}

internal fun shouldYieldFrameBeforeNowPlayingOpen(
    animValue: Float,
    wasMounted: Boolean,
): Boolean = !wasMounted || (animValue <= ACTIVE_ANIM_THRESHOLD)

internal fun resolveAudioRouteOverlay(
    isUsbDacDirectReady: Boolean,
    isBluetoothOutputActive: Boolean,
): SecondaryOverlay? = when {
    isUsbDacDirectReady -> SecondaryOverlay.USB_DAC_STATS
    isBluetoothOutputActive -> SecondaryOverlay.BLUETOOTH_AUDIO
    else -> null
}

internal fun isUsbDacStatusReady(status: UsbDacStatus): Boolean =
    status == UsbDacStatus.READY ||
        status == UsbDacStatus.PAUSED ||
        status == UsbDacStatus.STREAMING

internal fun pushDetailStackEntry(
    stack: List<DetailStackEntry>,
    route: DetailRoute,
    uid: Int,
    skipEnterAnimation: Boolean,
    maxDepth: Int = MAX_DETAIL_STACK_DEPTH,
): List<DetailStackEntry> {
    if (stack.lastOrNull()?.route == route) return stack
    val deduped = stack.filterNot { it.route == route }
    val appended = deduped + DetailStackEntry(
        uid = uid,
        route = route,
        skipEnterAnimation = skipEnterAnimation,
    )
    if (appended.size <= maxDepth) return appended
    return appended.subList(appended.size - maxDepth, appended.size)
}

internal fun reconcileDetailDisplayEntries(
    mountedEntries: List<DetailStackEntry>,
    activeStack: List<DetailStackEntry>,
): List<DetailStackEntry> {
    if (mountedEntries.isEmpty()) return activeStack
    if (activeStack.isEmpty()) return mountedEntries
    val result = ArrayList<DetailStackEntry>(mountedEntries.size + activeStack.size)
    val seenUids = HashSet<Int>(mountedEntries.size + activeStack.size)
    for (entry in mountedEntries) {
        if (seenUids.add(entry.uid)) {
            result.add(entry)
        }
    }
    for (entry in activeStack) {
        if (seenUids.add(entry.uid)) {
            result.add(entry)
        }
    }
    return result
}

// ═══ Root Navigation Shell ═══

@Composable
fun MainScreen(
    viewModel: MusicViewModel,
) {
    MainScreenEventToasts(viewModel = viewModel)

    var showNowPlayingSheet by rememberSaveable { mutableStateOf(value = false) }
    var activeSecondaryOverlay by rememberSaveable { mutableStateOf<SecondaryOverlay?>(null) }
    var detailStack by rememberSaveable(stateSaver = DetailStackSaver) {
        mutableStateOf(emptyList())
    }
    var nextDetailUid by rememberSaveable {
        mutableIntStateOf(maxOf(1, (detailStack.maxOfOrNull { it.uid } ?: 0) + 1))
    }

    val pushDetail = remember {
        { route: DetailRoute, skipEnterAnimation: Boolean ->
            val current = detailStack
            if (current.lastOrNull()?.route != route) {
                val uid = nextDetailUid++
                detailStack = pushDetailStackEntry(
                    stack = current,
                    route = route,
                    uid = uid,
                    skipEnterAnimation = skipEnterAnimation,
                )
            }
        }
    }
    val popDetailEntry = remember {
        { targetUid: Int ->
            detailStack = detailStack.filterNot { it.uid == targetUid }
        }
    }

    var pendingSheetDismissAfterDetail by remember { mutableStateOf(value = false) }
    val hasCurrentSong by remember(viewModel) {
        viewModel.currentSong.map { it != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = remember(viewModel) { viewModel.currentSong.value != null })
    val openNowPlayingRequest by viewModel.openNowPlayingRequest.collectAsStateWithLifecycle()

    val hasEverSeenSongRef = remember { booleanArrayOf(hasCurrentSong) }
    if (hasCurrentSong && !hasEverSeenSongRef[0]) {
        SideEffect { hasEverSeenSongRef[0] = true }
    }

    val effectiveNowPlayingOpen = resolveEffectiveNowPlayingOpen(
        showNowPlayingSheet = showNowPlayingSheet,
        hasCurrentSong = hasCurrentSong,
    )
    var settledSheetOpen by remember { mutableStateOf(effectiveNowPlayingOpen) }
    var isSheetFullyCovering by remember { mutableStateOf(effectiveNowPlayingOpen) }
    val nowPlayingAnim = remember { Animatable(if (effectiveNowPlayingOpen) 1f else 0f) }
    val nowPlayingDragFractionState = remember { mutableFloatStateOf(0f) }
    val nowPlayingBackState = rememberPredictiveBackState()
    val nowPlayingCloseHandoff = remember { NowPlayingCloseHandoffState() }
    val sharedColorBridge = remember { NowPlayingSharedColorBridge() }
    val handoffScope = rememberCoroutineScope()
    val wasNowPlayingMountedRef = remember { booleanArrayOf(effectiveNowPlayingOpen) }
    var nowPlayingStatusBarDarkOverride by remember { mutableStateOf<Boolean?>(null) }
    var nowPlayingNavBarDarkOverride by remember { mutableStateOf<Boolean?>(null) }
    val motionConfigState = LocalMotionConfig.current

    LaunchedEffect(hasCurrentSong, showNowPlayingSheet) {
        if (hasCurrentSong) return@LaunchedEffect
        nowPlayingStatusBarDarkOverride = null
        nowPlayingNavBarDarkOverride = null
        pendingSheetDismissAfterDetail = false
        if (!showNowPlayingSheet && !isSheetFullyCovering && !settledSheetOpen) return@LaunchedEffect
        if (shouldDelayMissingSongCollapse(showNowPlayingSheet, hasEverSeenSongRef[0])) {
            delay(NOW_PLAYING_RESTORE_GRACE_MS.milliseconds)
            if (viewModel.currentSong.value != null) return@LaunchedEffect
        }
        showNowPlayingSheet = false
        isSheetFullyCovering = false
        settledSheetOpen = false
        nowPlayingDragFractionState.floatValue = 0f
        nowPlayingBackState.reset()
        nowPlayingAnim.snapTo(0f)
    }

    LaunchedEffect(pendingSheetDismissAfterDetail) {
        if (!pendingSheetDismissAfterDetail) return@LaunchedEffect
        withFrameNanos { }
        pendingSheetDismissAfterDetail = false
        showNowPlayingSheet = false
    }

    LaunchedEffect(effectiveNowPlayingOpen) {
        viewModel.setNowPlayingExpanded(effectiveNowPlayingOpen)
        val animationsEnabled = motionConfigState.value.animationsEnabled
        if (effectiveNowPlayingOpen) {
            nowPlayingCloseHandoff.pendingVelocityPerSec = 0f
            nowPlayingCloseHandoff.scrimScaleState.floatValue = 1f
            if (nowPlayingAnim.value < 1f) {
                isSheetFullyCovering = false
                nowPlayingDragFractionState.floatValue = 0f
                nowPlayingBackState.reset()
                if (animationsEnabled) {
                    viewModel.setNowPlayingTransitioning(true)
                    try {
                        if (shouldYieldFrameBeforeNowPlayingOpen(nowPlayingAnim.value, wasNowPlayingMountedRef[0])) {
                            withFrameNanos { }
                        }
                        nowPlayingAnim.animateTo(
                            targetValue = 1f,
                            animationSpec = M3Motion.spatialSpring(
                                stiffness = Spring.StiffnessMediumLow,
                                visibilityThreshold = 0.001f,
                            ),
                        )
                    } finally {
                        viewModel.setNowPlayingTransitioning(false)
                    }
                } else {
                    nowPlayingAnim.snapTo(1f)
                }
            }
            isSheetFullyCovering = true
            settledSheetOpen = true
        } else {
            isSheetFullyCovering = false
            val initialCloseVelocity = nowPlayingCloseHandoff.pendingVelocityPerSec
            nowPlayingCloseHandoff.pendingVelocityPerSec = 0f
            if (nowPlayingAnim.value > 0f) {
                if (animationsEnabled) {
                    viewModel.setNowPlayingTransitioning(true)
                    try {
                        nowPlayingAnim.animateTo(
                            targetValue = 0f,
                            initialVelocity = initialCloseVelocity,
                            animationSpec = M3Motion.spatialSpring(
                                stiffness = Spring.StiffnessMediumLow,
                                visibilityThreshold = 0.001f,
                            ),
                        )
                    } finally {
                        viewModel.setNowPlayingTransitioning(false)
                    }
                } else {
                    nowPlayingAnim.snapTo(0f)
                }
            }
            settledSheetOpen = false
            nowPlayingDragFractionState.floatValue = 0f
            nowPlayingCloseHandoff.scrimScaleState.floatValue = 1f
            nowPlayingBackState.reset()
        }
    }

    val secondarySlideState = rememberParallaxSlideOverState(initialOpen = activeSecondaryOverlay != null)
    val detailParallax = remember { DetailStackParallaxTracker() }

    val isCoveredBySecondaryOverlay by remember(secondarySlideState) {
        derivedStateOf { activeSecondaryOverlay != null && secondarySlideState.isFullyCovering }
    }
    val isBaseLayerHidden by remember(secondarySlideState) {
        derivedStateOf {
            val nowPlayingCoverage = nowPlayingAnim.value *
                (1f - nowPlayingDragFractionState.floatValue) *
                (1f - nowPlayingBackState.progress)
            val nowPlayingCovers = shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = hasCurrentSong,
                isSheetFullyCovering = isSheetFullyCovering,
                dragFraction = nowPlayingDragFractionState.floatValue,
                backProgress = nowPlayingBackState.progress,
                nowPlayingCoverage = nowPlayingCoverage,
            )
            shouldHideBaseLayer(
                nowPlayingCovers = nowPlayingCovers,
                hasActiveSecondaryOverlay = activeSecondaryOverlay != null,
                secondaryFullyCovering = secondarySlideState.isFullyCovering,
            )
        }
    }
    val isNowPlayingTransitioningState = remember(nowPlayingAnim) {
        derivedStateOf { shouldPauseNowPlayingMotion(isSheetAnimRunning = nowPlayingAnim.isRunning) }
    }

    LaunchedEffect(openNowPlayingRequest, hasCurrentSong) {
        if (!openNowPlayingRequest || !hasCurrentSong) return@LaunchedEffect
        if (activeSecondaryOverlay != null) {
            activeSecondaryOverlay = null
            secondarySlideState.snapClosed()
        }
        showNowPlayingSheet = true
        viewModel.consumeOpenNowPlayingRequest()
    }

    val effectiveSettledNowPlaying = settledSheetOpen && hasCurrentSong
    KeepScreenOnEffect(
        viewModel = viewModel,
        isNowPlayingOpen = effectiveSettledNowPlaying,
    )

    val layoutInfo = rememberAdaptiveLayoutInfo()
    val safeInsets = systemSafeInsets()
    val density = LocalDensity.current
    val bottomSystemPadding = with(density) { safeInsets.getBottom(density).toDp() }
    val bottomContentClearance = MINI_PLAYER_CLEARANCE_DP + bottomSystemPadding
    val hasNoSecondaryOverlay = activeSecondaryOverlay == null

    SystemBarsColorController(
        statusBarColor = MaterialTheme.colorScheme.surface,
        navBarColor = MaterialTheme.colorScheme.surface,
        darkTheme = LocalIsDarkTheme.current,
        statusBarDarkOverride = if (effectiveSettledNowPlaying && hasNoSecondaryOverlay) nowPlayingStatusBarDarkOverride else null,
        navBarDarkOverride = if (effectiveSettledNowPlaying && hasNoSecondaryOverlay) nowPlayingNavBarDarkOverride else null,
        hideSystemBars = effectiveSettledNowPlaying && hasNoSecondaryOverlay && layoutInfo.isLandscape,
    )

    val onShowNowPlaying = remember { { showNowPlayingSheet = true } }
    val onOpenSecondaryOverlay = remember { { overlay: SecondaryOverlay -> activeSecondaryOverlay = overlay } }
    val onDismissSecondaryOverlay = remember { { activeSecondaryOverlay = null } }

    val isSheetActive by remember(nowPlayingAnim) {
        derivedStateOf {
            shouldKeepNowPlayingSheetActive(
                effectiveOpen = resolveEffectiveNowPlayingOpen(
                    showNowPlayingSheet = showNowPlayingSheet,
                    hasCurrentSong = hasCurrentSong,
                ),
                animValue = nowPlayingAnim.value,
            )
        }
    }

    FastDropdownOverlayHost {
        Box(modifier = Modifier.fillMaxSize()) {
                CompositionLocalProvider(
                    LocalBottomContentPadding provides bottomContentClearance,
                    LocalHasLeftRail provides false,
                ) {
                    BaseLibraryLayer(
                        viewModel = viewModel,
                        isBaseLayerHidden = isBaseLayerHidden,
                        isBaseInteractive = !effectiveNowPlayingOpen && hasNoSecondaryOverlay,
                        isTabletOrExpanded = layoutInfo.isTabletOrExpanded,
                        hasCurrentSong = hasCurrentSong,
                        effectiveNowPlayingOpen = effectiveNowPlayingOpen,
                        safeInsets = safeInsets,
                        bottomSystemPadding = bottomSystemPadding,
                        detailStack = detailStack,
                        detailParallax = detailParallax,
                        secondarySlideState = secondarySlideState,
                        onPushDetail = pushDetail,
                        onPopDetailEntry = popDetailEntry,
                        onShowNowPlaying = onShowNowPlaying,
                        onOpenSecondaryOverlay = onOpenSecondaryOverlay,
                        sharedColorBridge = sharedColorBridge,
                    )
                }

                var isPrewarmedNowPlaying by remember { mutableStateOf(value = false) }
            LaunchedEffect(hasCurrentSong) {
                if (!hasCurrentSong) {
                    isPrewarmedNowPlaying = false
                    wasNowPlayingMountedRef[0] = false
                    return@LaunchedEffect
                }
                if (isPrewarmedNowPlaying) return@LaunchedEffect
                delay(NOW_PLAYING_PREWARM_DELAY_MS.milliseconds)
                if (viewModel.currentSong.value != null) {
                    isPrewarmedNowPlaying = true
                }
            }

            if (hasCurrentSong && (isSheetActive || isPrewarmedNowPlaying)) {
                SideEffect { wasNowPlayingMountedRef[0] = true }
                val onDismissSheet = remember { { showNowPlayingSheet = false } }
                val onSystemBarsDarkOverrideChanged = remember {
                    { isStatusDark: Boolean?, isNavDark: Boolean? ->
                        nowPlayingStatusBarDarkOverride = isStatusDark
                        nowPlayingNavBarDarkOverride = isNavDark
                    }
                }
                val onNavigateToAlbum = remember(viewModel) {
                    { albumId: Long ->
                        if (viewModel.albums.value.any { it.id == albumId }) {
                            pushDetail(DetailRoute.Album(albumId), true)
                            pendingSheetDismissAfterDetail = true
                        }
                    }
                }
                val onNavigateToArtist = remember(viewModel) {
                    { artistName: String ->
                        val target = artistName.trim()
                        val hasArtist = viewModel.artists.value.any { (_, name) ->
                            (name == target) || (isUnknownArtistName(target) && isUnknownArtistName(name))
                        }
                        if (hasArtist) {
                            pushDetail(DetailRoute.Artist(target), true)
                            pendingSheetDismissAfterDetail = true
                        }
                    }
                }
                val onNavigateToAudioRoute = remember {
                    {
                        resolveAudioRouteOverlay(
                            isUsbDacDirectReady = UsbDacManager.isDirectReady(),
                            isBluetoothOutputActive = PlaybackServiceGateway.isBluetoothOutputActive.value,
                        )?.let { overlay -> activeSecondaryOverlay = overlay }
                        Unit
                    }
                }

                NowPlayingOverlayLayer(
                    viewModel = viewModel,
                    isSheetActive = isSheetActive && !isCoveredBySecondaryOverlay,
                    showNowPlayingSheet = effectiveNowPlayingOpen,
                    settledSheetOpen = effectiveSettledNowPlaying && !isCoveredBySecondaryOverlay,
                    backEnabled = effectiveNowPlayingOpen && hasNoSecondaryOverlay,
                    nowPlayingAnim = nowPlayingAnim,
                    nowPlayingDragFractionState = nowPlayingDragFractionState,
                    nowPlayingCloseScrimScaleState = nowPlayingCloseHandoff.scrimScaleState,
                    nowPlayingBackState = nowPlayingBackState,
                    secondarySlideState = secondarySlideState,
                    isNowPlayingTransitioningState = isNowPlayingTransitioningState,
                    onDismissSheet = onDismissSheet,
                    onDragDismissHandoff = remember(nowPlayingAnim, nowPlayingDragFractionState, nowPlayingCloseHandoff, handoffScope) {
                        { remainingProgress: Float, velocityPerSec: Float ->
                            val currentDrag = nowPlayingDragFractionState.floatValue
                            nowPlayingCloseHandoff.pendingVelocityPerSec = velocityPerSec
                            nowPlayingCloseHandoff.scrimScaleState.floatValue = computeDragHandoffScrimScale(
                                remainingProgress = remainingProgress,
                                currentDragFraction = currentDrag,
                            )
                            nowPlayingDragFractionState.floatValue = 0f
                            handoffScope.launch(start = CoroutineStart.UNDISPATCHED) {
                                nowPlayingAnim.snapTo(remainingProgress)
                            }
                        }
                    },
                    onSystemBarsDarkOverrideChanged = onSystemBarsDarkOverrideChanged,
                    onNavigateToAlbum = onNavigateToAlbum,
                    onNavigateToArtist = onNavigateToArtist,
                    onNavigateToUsbDacStats = onNavigateToAudioRoute,
                    sharedColorBridge = sharedColorBridge,
                )
            }

            SecondaryOverlayHost(
                viewModel = viewModel,
                activeOverlay = activeSecondaryOverlay,
                slideState = secondarySlideState,
                safeInsets = safeInsets,
                horizontalPadding = layoutInfo.horizontalPadding,
                onDismiss = onDismissSecondaryOverlay,
            )

                BitPerfectVolumeHud(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .zIndex(Z_INDEX_VOLUME_HUD)
                        .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(top = 10.dp, start = 20.dp, end = 20.dp)
                        .widthIn(max = VOLUME_HUD_MAX_WIDTH_DP),
                )
            }
        }
    }

// ═══ Base Library Layer ═══

@Composable
private fun BaseLibraryLayer(
    viewModel: MusicViewModel,
    isBaseLayerHidden: Boolean,
    isBaseInteractive: Boolean,
    isTabletOrExpanded: Boolean,
    hasCurrentSong: Boolean,
    effectiveNowPlayingOpen: Boolean,
    safeInsets: WindowInsets,
    bottomSystemPadding: Dp,
    detailStack: List<DetailStackEntry>,
    detailParallax: DetailStackParallaxTracker,
    secondarySlideState: ParallaxSlideOverState,
    onPushDetail: (DetailRoute, Boolean) -> Unit,
    onPopDetailEntry: (Int) -> Unit,
    onShowNowPlaying: () -> Unit,
    onOpenSecondaryOverlay: (SecondaryOverlay) -> Unit,
    sharedColorBridge: NowPlayingSharedColorBridge? = null,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val isLibraryVisible = !isBaseLayerHidden
    val isAnyDetailOpen = detailStack.isNotEmpty()

    val onAlbumClick = remember(onPushDetail) { { album: Album -> onPushDetail(DetailRoute.Album(album.id), false) } }
    val onArtistClick = remember(onPushDetail) { { artist: Artist -> onPushDetail(DetailRoute.Artist(artist.name), false) } }
    val onFolderClick = remember(onPushDetail) { { folder: Folder -> onPushDetail(DetailRoute.Folder(folder.path), false) } }
    val onGenreClick = remember(onPushDetail) { { genre: Genre -> onPushDetail(DetailRoute.Genre(genre.name), false) } }
    val onYearClick = remember(onPushDetail) { { year: YearGroup -> onPushDetail(DetailRoute.Year(year.year), false) } }
    val onPlaylistClick = remember(onPushDetail) { { playlist: Playlist -> onPushDetail(DetailRoute.Playlist(playlist.id), false) } }
    val onPushDetailRoute = remember(onPushDetail) { { route: DetailRoute -> onPushDetail(route, false) } }
    val onNavigateToSettings = remember(onOpenSecondaryOverlay) { { onOpenSecondaryOverlay(SecondaryOverlay.SETTINGS) } }
    val onNavigateToCloudSettings = remember(onOpenSecondaryOverlay) { { onOpenSecondaryOverlay(SecondaryOverlay.WEBDAV) } }
    val onNavigateToAudioDsp = remember(onOpenSecondaryOverlay) { { onOpenSecondaryOverlay(SecondaryOverlay.AUDIO_DSP) } }
    val onMiniClick = remember(hasCurrentSong, effectiveNowPlayingOpen, onShowNowPlaying) {
        { if (hasCurrentSong && !effectiveNowPlayingOpen) onShowNowPlaying() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(Z_INDEX_BASE_LAYER)
            .focusProperties { canFocus = isLibraryVisible }
            .semantics { if (isBaseLayerHidden) hideFromAccessibility() }
            .graphicsLayer {
                if (isBaseLayerHidden) {
                    alpha = 0f
                    translationX = 0f
                } else {
                    alpha = 1f
                    val progress = secondarySlideState.underlayProgress
                    translationX = if (progress > BASE_LAYER_HIDE_EPSILON) {
                        val dir = if (isRtl) 1f else -1f
                        dir * size.width * PARALLAX_UNDERLAY_SHIFT_FRACTION * progress
                    } else {
                        0f
                    }
                }
            },
    ) {
        AppWallpaperBackdrop(modifier = Modifier.fillMaxSize())

        CompositionLocalProvider(LocalScreenVisible provides (isLibraryVisible && !isAnyDetailOpen)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .parallaxUnderlay(isRtl = isRtl) { detailParallax.baseUnderlayProgress },
            ) {
                MusicLibraryScreen(
                    viewModel = viewModel,
                    onAlbumClick = onAlbumClick,
                    onArtistClick = onArtistClick,
                    onFolderClick = onFolderClick,
                    onGenreClick = onGenreClick,
                    onYearClick = onYearClick,
                    onPlaylistClick = onPlaylistClick,
                    onNavigateToSettings = onNavigateToSettings,
                    onNavigateToCloudSettings = onNavigateToCloudSettings,
                    onNavigateToAudioDsp = onNavigateToAudioDsp,
                    isActiveOnTop = isBaseInteractive && !isAnyDetailOpen,
                )
            }
        }

        CompositionLocalProvider(LocalScreenVisible provides isLibraryVisible) {
            ProvideNoRipple {
                DetailStackOverlay(
                    viewModel = viewModel,
                    isTabActive = isBaseInteractive,
                    stack = detailStack,
                    parallaxTracker = detailParallax,
                    onPushRoute = onPushDetailRoute,
                    onPopEntry = onPopDetailEntry,
                )
            }
        }

        if (bottomSystemPadding > 0.dp) {
            BottomNavBarScrim(
                height = bottomSystemPadding + NAV_SCRIM_EXTRA_HEIGHT_DP,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        MiniPlayerHost(
            viewModel = viewModel,
            onClick = onMiniClick,
            isActive = isLibraryVisible,
            isPrewarmAllowed = isLibraryVisible && !effectiveNowPlayingOpen,
            showPreviousButton = isTabletOrExpanded,
            contentWindowInsets = safeInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            sharedColorBridge = sharedColorBridge,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun BottomNavBarScrim(
    height: Dp,
    modifier: Modifier = Modifier,
) {
    val surfaceColor = MaterialTheme.colorScheme.surface
    val isDarkSurface = isColorDark(surfaceColor)
    val navBarFadeBrush = remember(surfaceColor, isDarkSurface) {
        if (isDarkSurface) {
            Brush.verticalGradient(
                0.0f to Color.Transparent,
                0.30f to surfaceColor.copy(alpha = 0.55f),
                0.68f to surfaceColor.copy(alpha = 0.85f),
                1.0f to surfaceColor.copy(alpha = 0.96f),
            )
        } else {
            Brush.verticalGradient(
                0.0f to Color.Transparent,
                0.30f to surfaceColor.copy(alpha = 0.45f),
                0.68f to surfaceColor.copy(alpha = 0.80f),
                1.0f to surfaceColor.copy(alpha = 0.95f),
            )
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(navBarFadeBrush),
    )
}

// ═══ Full-Screen NowPlaying Overlay ═══

@Composable
private fun BoxScope.NowPlayingOverlayLayer(
    viewModel: MusicViewModel,
    isSheetActive: Boolean,
    showNowPlayingSheet: Boolean,
    settledSheetOpen: Boolean,
    backEnabled: Boolean,
    nowPlayingAnim: Animatable<Float, AnimationVector1D>,
    nowPlayingDragFractionState: MutableFloatState,
    nowPlayingCloseScrimScaleState: MutableFloatState,
    nowPlayingBackState: PredictiveBackState,
    secondarySlideState: ParallaxSlideOverState,
    isNowPlayingTransitioningState: State<Boolean>,
    onDismissSheet: () -> Unit,
    onDragDismissHandoff: (Float, Float) -> Unit,
    onSystemBarsDarkOverrideChanged: (Boolean?, Boolean?) -> Unit,
    onNavigateToAlbum: (Long) -> Unit,
    onNavigateToArtist: (String) -> Unit,
    onNavigateToUsbDacStats: () -> Unit,
    sharedColorBridge: NowPlayingSharedColorBridge? = null,
) {
    if (isSheetActive) {
        PredictiveBackEffect(
            enabled = backEnabled,
            state = nowPlayingBackState,
            onBack = onDismissSheet,
        )
        ProvideNoRipple {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(Z_INDEX_NOW_PLAYING_SCRIM)
                    .drawBehind {
                        val scrimAlpha = resolveNowPlayingScrimAlpha(
                            animProgress = nowPlayingAnim.value,
                            dragFraction = nowPlayingDragFractionState.floatValue,
                            backProgress = nowPlayingBackState.progress,
                            scrimScale = nowPlayingCloseScrimScaleState.floatValue,
                        )
                        if (scrimAlpha > BASE_LAYER_HIDE_EPSILON) {
                            drawRect(color = Color.Black, alpha = scrimAlpha)
                        }
                    }
                    .clickable(
                        enabled = showNowPlayingSheet && backEnabled,
                        onClick = onDismissSheet,
                    ),
            )
        }
    }

    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val screenCornerShape = rememberDeviceCornerShape()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .skipLayoutWhenHidden(isSheetActive)
            .zIndex(if (isSheetActive) Z_INDEX_NOW_PLAYING_SHEET else Z_INDEX_HIDDEN_PREWARM)
            .focusProperties { canFocus = isSheetActive }
            .semantics { if (!isSheetActive) hideFromAccessibility() }
            .graphicsLayer {
                if (!isSheetActive) {
                    alpha = 0f
                    translationX = 0f
                    translationY = OFFSCREEN_TRANSLATION_PX
                    clip = false
                } else {
                    val animProgress = nowPlayingAnim.value
                    val secondaryUnderlay = secondarySlideState.underlayProgress
                    val isAnimating = animProgress < (1f - BASE_LAYER_HIDE_EPSILON)
                    val isBacking = nowPlayingBackState.progress > BASE_LAYER_HIDE_EPSILON
                    alpha = 1f
                    translationY = (1f - animProgress) * size.height
                    translationX = if (secondaryUnderlay > ACTIVE_ANIM_THRESHOLD) {
                        val dir = if (isRtl) 1f else -1f
                        dir * size.width * PARALLAX_UNDERLAY_SHIFT_FRACTION * secondaryUnderlay
                    } else {
                        0f
                    }
                    if (isAnimating || isBacking) {
                        shape = screenCornerShape
                        clip = true
                    } else {
                        clip = false
                    }
                    applyPredictiveBackSheetTransform(
                        state = nowPlayingBackState,
                        cornerShape = screenCornerShape,
                    )
                }
            },
    ) {
        val onDragDismissFractionChanged = remember(nowPlayingDragFractionState) {
            { fraction: Float -> nowPlayingDragFractionState.floatValue = fraction }
        }
        CompositionLocalProvider(
            LocalScreenVisible provides isSheetActive,
            LocalIsMotionTransitioning provides isNowPlayingTransitioningState,
        ) {
            NowPlayingOverlaySlot(
                isSheetActive = isSheetActive,
                isSheetOpen = showNowPlayingSheet,
                isSheetSettled = settledSheetOpen,
                backEnabled = backEnabled,
                viewModel = viewModel,
                onDragDismissFractionChanged = onDragDismissFractionChanged,
                onDragDismissHandoff = onDragDismissHandoff,
                onSystemBarsDarkOverrideChanged = onSystemBarsDarkOverrideChanged,
                onDismissRequest = onDismissSheet,
                onNavigateToAlbum = onNavigateToAlbum,
                onNavigateToArtist = onNavigateToArtist,
                onNavigateToUsbDacStats = onNavigateToUsbDacStats,
                sharedColorBridge = sharedColorBridge,
            )
        }
    }
}

// ═══ Unified Secondary Overlay Host ═══

@Composable
private fun SecondaryOverlayHost(
    viewModel: MusicViewModel,
    activeOverlay: SecondaryOverlay?,
    slideState: ParallaxSlideOverState,
    safeInsets: WindowInsets,
    horizontalPadding: Dp,
    onDismiss: () -> Unit,
) {
    val isOverlayActive by remember(activeOverlay, slideState) {
        derivedStateOf { activeOverlay != null || (slideState.progress > ACTIVE_ANIM_THRESHOLD) }
    }
    ParallaxSlideOverSlot(
        target = activeOverlay,
        modifier = Modifier.zIndex(Z_INDEX_SECONDARY_OVERLAY),
        state = slideState,
        onBack = onDismiss,
        backEnabled = activeOverlay != null,
    ) { overlay ->
        if (overlay == SecondaryOverlay.SETTINGS) {
            CompositionLocalProvider(LocalScreenVisible provides true) {
                SettingsScreen(
                    viewModel = viewModel,
                    onBackClick = onDismiss,
                    isActive = isOverlayActive,
                )
            }
            return@ParallaxSlideOverSlot
        }

        val layoutDir = LocalLayoutDirection.current
        val density = LocalDensity.current
        val safeStart = with(density) {
            val px = if (layoutDir == LayoutDirection.Rtl) {
                safeInsets.getRight(density, layoutDir)
            } else {
                safeInsets.getLeft(density, layoutDir)
            }
            px.toDp() + horizontalPadding
        }
        val safeEnd = with(density) {
            val px = if (layoutDir == LayoutDirection.Rtl) {
                safeInsets.getLeft(density, layoutDir)
            } else {
                safeInsets.getRight(density, layoutDir)
            }
            px.toDp() + horizontalPadding
        }

        when (overlay) {
            SecondaryOverlay.WEBDAV -> WebDavManagementScreen(
                viewModel = viewModel,
                safeInsets = safeInsets,
                safeStart = safeStart,
                safeEnd = safeEnd,
                onBackClick = onDismiss,
            )
            SecondaryOverlay.AUDIO_DSP -> AudiophileDspPage(
                viewModel = viewModel,
                safeInsets = safeInsets,
                safeStart = safeStart,
                safeEnd = safeEnd,
                onBackClick = onDismiss,
            )
            SecondaryOverlay.USB_DAC_STATS -> {
                val liveDiagnosticsState by viewModel.audioOutputDiagnosticsState.collectAsStateWithLifecycle()
                val onRefresh = remember(viewModel) { { viewModel.refreshUsbDacTelemetry() } }
                UsbDacStatisticsPage(
                    audioOutputState = liveDiagnosticsState,
                    safeInsets = safeInsets,
                    safeStart = safeStart,
                    safeEnd = safeEnd,
                    onRefresh = onRefresh,
                    onBackClick = onDismiss,
                )
            }
            SecondaryOverlay.BLUETOOTH_AUDIO -> BluetoothAudioSettingsPage(
                safeInsets = safeInsets,
                safeStart = safeStart,
                safeEnd = safeEnd,
                onBackClick = onDismiss,
            )
            SecondaryOverlay.SETTINGS -> Unit
        }
    }
}
