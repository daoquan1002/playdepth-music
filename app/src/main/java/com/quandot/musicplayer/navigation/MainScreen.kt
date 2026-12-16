/**
 * MainScreen — Root adaptive shell, overlay coordinator, and DAC volume HUD.
 *
 * @remarks
 * Keeps Library and pre-warmed full-screen overlays (NowPlaying, Settings) alive in
 * composition and animates transitions via pure `translationX`/`translationY` transforms so
 * opaque layers avoid `saveLayerAlpha` offscreen buffer allocations and base-layer overdraw.
 * System bar tint updates wait for sheet settle state to prevent WindowManager frame drops.
 *
 * @see MusicLibraryScreen
 * @see NowPlayingSheet
 * @see SettingsScreen
 * @see SystemBarsColorController
 * @see UsbDacManager
 */
package com.quandot.musicplayer.navigation

// External SDK / Jetpack / third-party libraries
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.SystemBarsColorController
import com.quandot.musicplayer.core.audio.UsbDacManager
import com.quandot.musicplayer.core.audio.UsbDacState
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.buildAudioOutputUiState
import com.quandot.musicplayer.core.designsystem.components.FastDropdownOverlayHost
import com.quandot.musicplayer.core.designsystem.components.MiniPlayer
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSheet
import com.quandot.musicplayer.core.common.isUnknownArtistName

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.*
import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperBackdrop
import com.quandot.musicplayer.core.designsystem.theme.FreezeMaterialThemeWhenInactive
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.LocalHasLeftRail
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverSlot
import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverState
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.applyPredictiveBackSheetTransform
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.parallaxUnderlay
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberParallaxSlideOverState
import com.quandot.musicplayer.core.designsystem.theme.rememberPredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.feature.library.ui.AlbumDetailScreen
import com.quandot.musicplayer.feature.library.ui.ArtistDetailScreen
import com.quandot.musicplayer.feature.library.ui.FolderDetailScreen
import com.quandot.musicplayer.feature.library.ui.GenreDetailScreen
import com.quandot.musicplayer.feature.library.ui.MusicLibraryScreen
import com.quandot.musicplayer.feature.library.ui.PlaylistDetailScreen
import com.quandot.musicplayer.feature.library.ui.YearDetailScreen

import com.quandot.musicplayer.feature.settings.ui.SettingsScreen
import com.quandot.musicplayer.feature.settings.ui.WebDavManagementScreen

// ═══ Constants ═══
private const val THEME_LIGHT = "light"
private const val THEME_DARK = "dark"

private const val VOLUME_HUD_TIMEOUT_MS = 1600L

private const val VOLUME_HUD_STEP_ANIM_MS = 70
private const val NOW_PLAYING_SCRIM_MAX_ALPHA = 0.38f

private const val ACTIVE_ANIM_THRESHOLD = 0.005f
private const val OFFSCREEN_TRANSLATION_PX = 100_000f

// ═══ Root Navigation Shell ═══
@Suppress("DestructuringDeclarationWithTooManyEntries")
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MainScreen(
    viewModel: MusicViewModel,
) {
    val resources = viewModel.getApplication<android.app.Application>().resources
    LaunchedEffect(viewModel) {
        viewModel.playbackErrorEvent.collect { event ->
            if (event != null) {
                val msg = resources.getString(
                    if (event.skippedToNext) R.string.toast_playback_error_skip else R.string.toast_playback_error_stopped,
                    event.songTitle,
                )
                android.widget.Toast.makeText(viewModel.getApplication(), msg, android.widget.Toast.LENGTH_SHORT).show()
                viewModel.consumePlaybackErrorEvent()
            }
        }
    }
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val isSystemDark = isSystemInDarkTheme()
    val darkTheme = when (themeMode) {
        THEME_LIGHT -> false
        THEME_DARK -> true
        else -> isSystemDark
    }

    var showNowPlayingSheet by rememberSaveable { mutableStateOf(value = false) }
    var showSettingsScreen by rememberSaveable { mutableStateOf(value = false) }
    var showWebDavManagementScreen by rememberSaveable { mutableStateOf(value = false) }

    // Nested navigation (e.g. Album -> Artist -> Album) retains every preceding detail screen
    // in memory for the current session without persisting across cold launches.
    var detailStack by rememberSaveable(stateSaver = DetailStackSaver) {
        mutableStateOf(emptyList())
    }
    var nextDetailUid by rememberSaveable {
        mutableIntStateOf(
            maxOf(
                1,
                (detailStack.maxOfOrNull { (uid) -> uid } ?: 0) + 1,
            ),
        )
    }

    val pushDetail = remember {
        { route: DetailRoute, skipEnterAnimation: Boolean ->
            if (detailStack.lastOrNull()?.route != route) {
                val uid = nextDetailUid++
                detailStack += DetailStackEntry(
                    uid = uid,
                    route = route,
                    skipEnterAnimation = skipEnterAnimation,
                )
            }
        }
    }

    var pendingSheetDismissAfterDetail by remember { mutableStateOf(value = false) }
    val hasCurrentSong by remember(viewModel) {
        viewModel.currentSong.map { it != null }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = remember(viewModel) { viewModel.currentSong.value != null })
    val keepScreenOnInPlayer by viewModel.keepScreenOnInPlayer.collectAsStateWithLifecycle()
    val openNowPlayingRequest by viewModel.openNowPlayingRequest.collectAsStateWithLifecycle()
    val view = LocalView.current

    val initialSheetVisible = showNowPlayingSheet && hasCurrentSong
    var settledSheetOpen by remember { mutableStateOf(initialSheetVisible) }
    var isSheetFullyCovering by remember { mutableStateOf(initialSheetVisible) }
    val nowPlayingAnim = remember { Animatable(if (initialSheetVisible) 1f else 0f) }
    val nowPlayingDragFractionState = remember { mutableFloatStateOf(0f) }
    val nowPlayingBackState = rememberPredictiveBackState()
    val motionConfigState = LocalMotionConfig.current
    LaunchedEffect(hasCurrentSong, showNowPlayingSheet) {
        if (!hasCurrentSong && (showNowPlayingSheet || isSheetFullyCovering || settledSheetOpen)) {
            showNowPlayingSheet = false
            isSheetFullyCovering = false
            settledSheetOpen = false
            nowPlayingDragFractionState.floatValue = 0f
            nowPlayingBackState.reset()
            nowPlayingAnim.snapTo(0f)
        }
    }
    LaunchedEffect(pendingSheetDismissAfterDetail) {
        if (!pendingSheetDismissAfterDetail) return@LaunchedEffect
        // Let the newly pushed detail screen complete 1 layout frame behind the opaque sheet
        withFrameNanos { }
        pendingSheetDismissAfterDetail = false
        showNowPlayingSheet = false
    }

    LaunchedEffect(showNowPlayingSheet) {
        viewModel.setNowPlayingExpanded(showNowPlayingSheet)
        val animationsEnabled = motionConfigState.value.animationsEnabled
        if (showNowPlayingSheet) {
            isSheetFullyCovering = false
            nowPlayingDragFractionState.floatValue = 0f
            nowPlayingBackState.reset()
            if (animationsEnabled) {
                nowPlayingAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = M3Motion.spatialSpring(
                        stiffness = Spring.StiffnessMediumLow,
                        visibilityThreshold = 0.001f,
                    ),
                )
            } else {
                nowPlayingAnim.snapTo(1f)
            }
            isSheetFullyCovering = true
            settledSheetOpen = true
        } else {
            isSheetFullyCovering = false
            if (animationsEnabled) {
                nowPlayingAnim.animateTo(
                    targetValue = 0f,
                    animationSpec = M3Motion.spatialSpring(
                        stiffness = Spring.StiffnessMediumLow,
                        visibilityThreshold = 0.001f,
                    ),
                )
            } else {
                nowPlayingAnim.snapTo(0f)
            }
            settledSheetOpen = false
            nowPlayingDragFractionState.floatValue = 0f
            nowPlayingBackState.reset()
        }
    }

    val settingsSlideState = rememberParallaxSlideOverState(initialOpen = showSettingsScreen)
    val webDavSlideState = rememberParallaxSlideOverState(initialOpen = showWebDavManagementScreen)
    val detailParallax = remember { DetailStackParallaxTracker() }

    // Use derivedStateOf so per-frame drag/animation ticks never trigger MainScreen recomposition;
    // cull the underlying library once NowPlayingSheet covers >= 85% of the viewport height.
    val isBaseLayerHidden by remember {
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
            nowPlayingCovers ||
                (showSettingsScreen && settingsSlideState.isFullyCovering) ||
                (showWebDavManagementScreen && webDavSlideState.isFullyCovering)
        }
    }

    val isNowPlayingTransitioningState = remember {
        derivedStateOf {
            shouldPauseNowPlayingMotion(isSheetAnimRunning = nowPlayingAnim.isRunning)
        }
    }

    // Wait for currentSong to hydrate (e.g. cold-start MediaController reconnect on notification tap)
    // before setting showNowPlayingSheet = true so the base layer never gets hidden under a null sheet.
    LaunchedEffect(openNowPlayingRequest, hasCurrentSong) {
        if (openNowPlayingRequest && hasCurrentSong) {
            if (showSettingsScreen) {
                showSettingsScreen = false
                settingsSlideState.snapClosed()
            }
            if (showWebDavManagementScreen) {
                showWebDavManagementScreen = false
                webDavSlideState.snapClosed()
            }
            showNowPlayingSheet = true
            viewModel.consumeOpenNowPlayingRequest()
        }
    }

    DisposableEffect(settledSheetOpen, keepScreenOnInPlayer) {
        view.keepScreenOn = settledSheetOpen && keepScreenOnInPlayer
        onDispose {
            view.keepScreenOn = false
        }
    }

    val isAnyDetailOpen = detailStack.isNotEmpty()

    val (_, _, isLandscape, _, _, isTabletOrExpanded, _, _, _, horizontalPadding) = rememberAdaptiveLayoutInfo()
    val safeInsets = systemSafeInsets()
    val bottomSystemPadding = safeInsets.asPaddingValues().calculateBottomPadding()
    val bottomContentClearance = 64.dp + 8.dp + bottomSystemPadding + 10.dp

    // Sync system bar tint only after the sheet settles to prevent WindowManager jank mid-transition
    var nowPlayingStatusBarDarkOverride by remember { mutableStateOf<Boolean?>(null) }
    var nowPlayingNavBarDarkOverride by remember { mutableStateOf<Boolean?>(null) }
    SystemBarsColorController(
        statusBarColor = MaterialTheme.colorScheme.surface,
        navBarColor = MaterialTheme.colorScheme.surface,
        darkTheme = darkTheme,
        statusBarDarkOverride = if (settledSheetOpen) nowPlayingStatusBarDarkOverride else null,
        navBarDarkOverride = if (settledSheetOpen) nowPlayingNavBarDarkOverride else null,
        hideSystemBars = settledSheetOpen && !showSettingsScreen && !showWebDavManagementScreen && isLandscape,
    )

    FastDropdownOverlayHost {
    Box(modifier = Modifier.fillMaxSize()) {
        // Park the base layer off-screen once an opaque overlay covers the viewport to avoid GPU overdraw
        CompositionLocalProvider(
            LocalBottomContentPadding provides bottomContentClearance,
            LocalHasLeftRail provides false,
        ) {
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .focusProperties { canFocus = !isBaseLayerHidden }
                    .semantics { if (isBaseLayerHidden) invisibleToUser() }
                    .graphicsLayer {
                        if (isBaseLayerHidden) {
                            alpha = 0f
                            translationX = OFFSCREEN_TRANSLATION_PX
                        } else {
                            alpha = 1f
                            val p = maxOf(settingsSlideState.underlayProgress, webDavSlideState.underlayProgress)
                            translationX = if (p > ACTIVE_ANIM_THRESHOLD) {
                                val dir = if (isRtl) 1f else -1f
                                dir * size.width * 0.28f * p
                            } else {
                                0f
                            }
                        }
                    },
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    AppWallpaperBackdrop(modifier = Modifier.fillMaxSize())

                    val isLibraryVisible = !isBaseLayerHidden

                    val onAlbumClick = remember { { (id): Album -> pushDetail(DetailRoute.Album(id), false) } }
                    val onArtistClick = remember { { (_, name): Artist -> pushDetail(DetailRoute.Artist(name), false) } }
                    val onFolderClick = remember { { (_, path): Folder -> pushDetail(DetailRoute.Folder(path), false) } }
                    val onGenreClick = remember { { (name): Genre -> pushDetail(DetailRoute.Genre(name), false) } }
                    val onYearClick = remember { { (year): YearGroup -> pushDetail(DetailRoute.Year(year), false) } }
                    val onPlaylistClick = remember { { (id): Playlist -> pushDetail(DetailRoute.Playlist(id), false) } }
                    val onNavigateToSettings = remember { { showSettingsScreen = true } }
                    val onNavigateToCloudSettings = remember { { showWebDavManagementScreen = true } }
                    val onPushDetailRoute = remember { { route: DetailRoute -> pushDetail(route, false) } }
                    val onPopDetailEntry = remember {
                        { targetUid: Int -> detailStack = detailStack.filterNot { (uid) -> uid == targetUid } }
                    }

                    val isLibraryOnTop = isLibraryVisible && !isAnyDetailOpen
                    CompositionLocalProvider(LocalScreenVisible provides isLibraryOnTop) {
                        FreezeMaterialThemeWhenInactive(active = isLibraryOnTop) {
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
                                    isActiveOnTop = !showNowPlayingSheet && !showSettingsScreen && !showWebDavManagementScreen && !isAnyDetailOpen,
                                )
                            }
                        }
                    }
                    CompositionLocalProvider(LocalScreenVisible provides isLibraryVisible) {
                        ProvideNoRipple {
                            DetailStackOverlay(
                                viewModel = viewModel,
                                isTabActive = !showNowPlayingSheet && !showSettingsScreen && !showWebDavManagementScreen,
                                stack = detailStack,
                                parallaxTracker = detailParallax,
                                onPushRoute = onPushDetailRoute,
                                onPopEntry = onPopDetailEntry,
                            )
                        }
                    }
                }

                // Translucent gradient backdrop behind the floating MiniPlayer and system navigation bar
                if (bottomSystemPadding > 0.dp) {
                    val surfaceColor = MaterialTheme.colorScheme.surface
                    val navBarFadeBrush = remember(surfaceColor) {
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.35f to surfaceColor.copy(alpha = 0.55f),
                            0.72f to surfaceColor.copy(alpha = 0.82f),
                            1.0f to surfaceColor.copy(alpha = 0.92f),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(bottomSystemPadding + 40.dp)
                            .background(navBarFadeBrush),
                    )
                }

                val onMiniClick = remember {
                    { if (hasCurrentSong && !showNowPlayingSheet) showNowPlayingSheet = true }
                }

                // Floating MiniPlayer card anchored above the system navigation bar
                MiniPlayerHost(
                    viewModel = viewModel,
                    onClick = onMiniClick,
                    isActive = !isBaseLayerHidden,
                    showPreviousButton = isTabletOrExpanded,
                    contentWindowInsets = safeInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                )
            }
        }

        // Lazy-mount NowPlaying once and keep it alive offscreen so subsequent opens skip tree composition;
        // derivedStateOf + graphicsLayer prevent per-frame recomposition. Also pre-warm after startup idle.
        val isSheetActive by remember {
            derivedStateOf { showNowPlayingSheet || (nowPlayingAnim.value > ACTIVE_ANIM_THRESHOLD) }
        }
        var hasMountedNowPlaying by remember { mutableStateOf(showNowPlayingSheet) }
        if (isSheetActive && hasCurrentSong) {
            hasMountedNowPlaying = true
        } else if (!hasCurrentSong) {
            hasMountedNowPlaying = false
        }
        LaunchedEffect(hasCurrentSong) {
            if (!hasCurrentSong || hasMountedNowPlaying) return@LaunchedEffect
            delay(1_200L.milliseconds)
            if ((viewModel.currentSong.value != null) && !hasMountedNowPlaying) {
                hasMountedNowPlaying = true
            }
        }
        if (hasMountedNowPlaying && hasCurrentSong) {
            if (isSheetActive) {
                PredictiveBackEffect(
                    enabled = showNowPlayingSheet && !showSettingsScreen && !showWebDavManagementScreen,
                    state = nowPlayingBackState,
                ) { showNowPlayingSheet = false }
            }
            Box(modifier = Modifier.fillMaxSize()) {
                if (isSheetActive) {
                    val scrimInteraction = remember { MutableInteractionSource() }
                    // Static dimmed scrim drawn directly in GPU draw phase (zero extra graphicsLayer or saveLayer)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                val p = nowPlayingAnim.value
                                val drag = nowPlayingDragFractionState.floatValue
                                val back = nowPlayingBackState.progress
                                // Skip full-screen scrim overdraw once opaque NowPlayingSheet covers the viewport
                                if ((p >= (1f - ACTIVE_ANIM_THRESHOLD)) &&
                                    (drag <= ACTIVE_ANIM_THRESHOLD) &&
                                    (back <= ACTIVE_ANIM_THRESHOLD)
                                ) {
                                    return@drawBehind
                                }
                                val scrimAlpha = (
                                    p * (1f - drag) * (1f - back)
                                    ).coerceIn(0f, 1f) * NOW_PLAYING_SCRIM_MAX_ALPHA
                                if (scrimAlpha > 0.001f) {
                                    drawRect(color = Color.Black, alpha = scrimAlpha)
                                }
                            }
                            .clickable(
                                interactionSource = scrimInteraction,
                                indication = null,
                            ) { showNowPlayingSheet = false },
                    )
                }

                // Full-screen NowPlaying combining vertical flyout + predictive back in a single GPU RenderNode
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(if (isSheetActive) 1f else -1f)
                        .focusProperties { canFocus = isSheetActive }
                        .semantics { if (!isSheetActive) invisibleToUser() }
                        .graphicsLayer {
                            if (!isSheetActive) {
                                alpha = 0f
                                translationY = OFFSCREEN_TRANSLATION_PX
                            } else {
                                alpha = 1f
                                translationY = (1f - nowPlayingAnim.value) * size.height
                                applyPredictiveBackSheetTransform(nowPlayingBackState)
                            }
                        },
                ) {
                    val onDragDismissFractionChanged = remember(nowPlayingDragFractionState) {
                        { fraction: Float -> nowPlayingDragFractionState.floatValue = fraction }
                    }
                    val onSystemBarsDarkOverrideChanged = remember {
                        { isStatusDark: Boolean?, isNavDark: Boolean? ->
                            nowPlayingStatusBarDarkOverride = isStatusDark
                            nowPlayingNavBarDarkOverride = isNavDark
                        }
                    }
                    val onDismissSheetRequest = remember { { showNowPlayingSheet = false } }
                    val onNavigateToAlbum = remember(viewModel) {
                        { albumId: Long ->
                            if (viewModel.albums.value.any { (id) -> id == albumId }) {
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
                    CompositionLocalProvider(
                        LocalScreenVisible provides isSheetActive,
                        com.quandot.musicplayer.core.designsystem.theme.LocalIsMotionTransitioning provides isNowPlayingTransitioningState,
                    ) {
                        FreezeMaterialThemeWhenInactive(active = isSheetActive) {
                            NowPlayingOverlaySlot(
                                isSheetActive = isSheetActive,
                                isSheetOpen = showNowPlayingSheet,
                                isSheetSettled = settledSheetOpen,
                                viewModel = viewModel,
                                onDragDismissFractionChanged = onDragDismissFractionChanged,
                                onSystemBarsDarkOverrideChanged = onSystemBarsDarkOverrideChanged,
                                onDismissRequest = onDismissSheetRequest,
                                onNavigateToAlbum = onNavigateToAlbum,
                                onNavigateToArtist = onNavigateToArtist,
                            )
                        }
                    }
                }
            }
        }

        // Mount Settings overlay with Parallax Slide Over and release its subtree once closed
        val isSettingsActive by remember {
            derivedStateOf { showSettingsScreen || (settingsSlideState.progress > ACTIVE_ANIM_THRESHOLD) }
        }
        val onDismissSettings = remember { { showSettingsScreen = false } }
        ParallaxSlideOverSlot(
            target = if (showSettingsScreen) Unit else null,
            state = settingsSlideState,
            onBack = onDismissSettings,
            backEnabled = showSettingsScreen,
        ) {
            CompositionLocalProvider(LocalScreenVisible provides !showWebDavManagementScreen) {
                SettingsScreen(
                    viewModel = viewModel,
                    onBackClick = onDismissSettings,
                    isActive = isSettingsActive,
                )
            }
        }

        val onDismissWebDav = remember { { showWebDavManagementScreen = false } }
        ParallaxSlideOverSlot(
            target = if (showWebDavManagementScreen) Unit else null,
            state = webDavSlideState,
            onBack = onDismissWebDav,
            backEnabled = showWebDavManagementScreen,
        ) {
            val layoutDir = LocalLayoutDirection.current
            val horizontalSafePad = safeInsets.only(WindowInsetsSides.Horizontal).asPaddingValues()
            WebDavManagementScreen(
                viewModel = viewModel,
                safeInsets = safeInsets,
                safeStart = horizontalSafePad.calculateStartPadding(layoutDir) + horizontalPadding,
                safeEnd = horizontalSafePad.calculateEndPadding(layoutDir) + horizontalPadding,
                onBackClick = onDismissWebDav,
            )
        }

        // Floating hardware-step HUD shown when physical volume keys control the USB DAC
        BitPerfectVolumeHud(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(top = 10.dp, start = 20.dp, end = 20.dp)
                .widthIn(max = 460.dp),
        )
    }
    }
}

// ═══ Overlay & HUD Slots ═══
@Immutable
private data class VolumeHudSnapshot(
    val volumeHudTick: Long,
    val volumeStep: Int,
    val maxVolumeSteps: Int,
    val isMuted: Boolean,
    val routeLabel: String,
)

private fun UsbDacState.toVolumeHudSnapshot(): VolumeHudSnapshot = VolumeHudSnapshot(
    volumeHudTick = volumeHudTick,
    volumeStep = volumeStep,
    maxVolumeSteps = maxVolumeSteps,
    isMuted = isMuted || (volumeStep <= 0),
    routeLabel = buildAudioOutputUiState(sourceSpecs = "", dac = this).audioPathBadge,
)

@Suppress("DestructuringDeclarationWithTooManyEntries")
@Composable
private fun BitPerfectVolumeHud(
    modifier: Modifier = Modifier,
) {
    val initialHud = remember { UsbDacManager.state.value.toVolumeHudSnapshot() }
    val (volumeHudTick, volumeStep, maxVolumeSteps, isMuted, routeLabel) = remember {
        UsbDacManager.state
            .map { it.toVolumeHudSnapshot() }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = initialHud).value
    var visible by remember { mutableStateOf(value = false) }
    var isSliding by remember { mutableStateOf(value = false) }

    LaunchedEffect(volumeHudTick, isSliding) {
        if (volumeHudTick > 0L) {
            visible = true
            if (!isSliding) {
                delay(VOLUME_HUD_TIMEOUT_MS.milliseconds)
                visible = false
            }
        }
    }

    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val displayVolumeState = animateFloatAsState(
        targetValue = volumeStep.toFloat(),
        animationSpec = M3Motion.effectTween(
            durationMillis = VOLUME_HUD_STEP_ANIM_MS,
            easing = M3Motion.Standard,
            enabled = animationsEnabled && !isSliding,
        ),
        label = "BitPerfectHudSlider",
    )
    val hudTitle = when {
        isMuted -> stringResource(R.string.usb_stats_muted_suffix)
        routeLabel.isNotEmpty() -> routeLabel
        else -> stringResource(R.string.usb_dac_hud_direct)
    }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = M3Motion.hudEnter(animationsEnabled),
        exit = M3Motion.hudExit(animationsEnabled),
    ) {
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
                        text = "$volumeStep / $maxVolumeSteps",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                BitPerfectHudVolumeSlider(
                    volumeState = displayVolumeState,
                    maxVolumeSteps = maxVolumeSteps,
                    onValueChange = {
                        isSliding = true
                        UsbDacManager.setVolumeStep(it.roundToInt(), showHud = true, source = "hud_slider")
                    },
                    onValueChangeFinished = {
                        isSliding = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Isolates animated slider value reads from the HUD card/header tree during volume transitions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BitPerfectHudVolumeSlider(
    volumeState: State<Float>,
    maxVolumeSteps: Int,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sliderColors = SliderDefaults.colors(
        thumbColor = MaterialTheme.colorScheme.primary,
        activeTrackColor = MaterialTheme.colorScheme.primary,
        inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
    )
    Slider(
        value = volumeState.value,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = 0f..maxVolumeSteps.toFloat(),
        track = { sliderState ->
            SliderDefaults.Track(
                sliderState = sliderState,
                drawStopIndicator = null,
                colors = sliderColors,
            )
        },
        modifier = modifier,
    )
}

// ═══ Detail Stack Routing ═══

/**
 * DetailStackOverlay — Manages nested detail screen slide-over layers in memory.
 *
 * @remarks
 * Keeps pre-warmed detail routes alive in composition during parallax push/pop gestures
 * to prevent recomposition churn and layout rebuilds during navigation.
 */
@Composable
private fun DetailStackOverlay(
    viewModel: MusicViewModel,
    isTabActive: Boolean,
    stack: List<DetailStackEntry>,
    parallaxTracker: DetailStackParallaxTracker,
    onPushRoute: (DetailRoute) -> Unit,
    onPopEntry: (Int) -> Unit,
) {
    val mountedEntries = remember { mutableStateListOf<DetailStackEntry>().apply { addAll(stack) } }
    val initialUids = remember { stack.asSequence().map { (uid) -> uid }.toSet() }
    for (entry in stack) {
        if (mountedEntries.none { (uid) -> uid == entry.uid }) {
            mountedEntries.add(entry)
        }
    }

    val activeUids = remember(stack) { stack.mapTo(HashSet()) { (uid) -> uid } }
    val topUid = stack.lastOrNull()?.uid

    mountedEntries.forEachIndexed { index, entry ->
        key(entry.uid) {
            val isInStack = entry.uid in activeUids
            val slotState = rememberParallaxSlideOverState(
                initialOpen = (entry.uid in initialUids) || entry.skipEnterAnimation,
            )

            SideEffect {
                parallaxTracker.register(entry.uid, slotState)
            }
            DisposableEffect(entry.uid) {
                onDispose { parallaxTracker.unregister(entry.uid) }
            }
            LaunchedEffect(entry.uid, isInStack) {
                if (!isInStack) {
                    snapshotFlow { slotState.progress }.first { it <= 0.001f }
                    mountedEntries.removeAll { (uid) -> uid == entry.uid }
                }
            }

            val underlayModifier = Modifier
                .fillMaxSize()
                .parallaxUnderlay { parallaxTracker.underlayProgressAbove(mountedEntries, index) }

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
private fun AutoPopMissingDetailTarget(
    isInStack: Boolean,
    target: Any?,
    slotState: ParallaxSlideOverState,
    viewModel: MusicViewModel,
    onPop: () -> Unit,
) {
    val hasSeenTargetRef = remember { booleanArrayOf(target != null) }
    if (target != null) {
        SideEffect { hasSeenTargetRef[0] = true }
        return
    }
    if (!isInStack) return

    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val allSongs by viewModel.allSongs.collectAsStateWithLifecycle()
    LaunchedEffect(isScanning, allSongs.isNotEmpty()) {
        if (hasSeenTargetRef[0]) {
            onPop()
        } else {
            if (!isScanning && allSongs.isEmpty()) {
                // Allow initial cold-start DB hydration a brief window before popping a deleted restored route
                delay(800.milliseconds)
            }
            if (!isScanning || allSongs.isNotEmpty()) {
                slotState.snapClosed()
                onPop()
            }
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
    val hasResolvedOnceRef = remember { booleanArrayOf(false) }
    val collectActive = isInStack && (isTop || !hasResolvedOnceRef[0])
    val isDetailVisibleOnTop = LocalScreenVisible.current && isTop

    CompositionLocalProvider(LocalScreenVisible provides isDetailVisibleOnTop) {
    FreezeMaterialThemeWhenInactive(active = isDetailVisibleOnTop) {
    when (val route = entry.route) {
        is DetailRoute.Album -> {
            val selectedAlbum = if (isInStack) {
                val albums by viewModel.albums.collectWhenActive(collectActive)
                remember(albums, route.albumId) { albums.find { (id) -> id == route.albumId } }
            } else null
            if (selectedAlbum != null) hasResolvedOnceRef[0] = true
            AutoPopMissingDetailTarget(isInStack, selectedAlbum, slotState, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedAlbum,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop,
            ) { album ->
                Box(modifier = modifier) {
                    AlbumDetailScreen(
                        album = album,
                        viewModel = viewModel,
                        onBackClick = onPop,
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
            }
        }
        is DetailRoute.Artist -> {
            val selectedArtist = if (isInStack) {
                val artists by viewModel.artists.collectWhenActive(collectActive)
                remember(artists, route.artistName) {
                    val target = route.artistName.trim()
                    artists.find { (_, name) -> name == target }
                        ?: if (isUnknownArtistName(target)) artists.find { (_, name) -> isUnknownArtistName(name) } else null
                }
            } else null
            if (selectedArtist != null) hasResolvedOnceRef[0] = true
            AutoPopMissingDetailTarget(isInStack, selectedArtist, slotState, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedArtist,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop,
            ) { artist ->
                Box(modifier = modifier) {
                    ArtistDetailScreen(
                        artist = artist,
                        viewModel = viewModel,
                        onBackClick = onPop,
                        onNavigateToAlbum = { (id) -> onPushRoute(DetailRoute.Album(id)) },
                    )
                }
            }
        }
        is DetailRoute.Folder -> {
            val selectedFolder = if (isInStack) {
                val folders by viewModel.folders.collectWhenActive(collectActive)
                remember(folders, route.folderPath) { folders.find { (_, path) -> path == route.folderPath } }
            } else null
            if (selectedFolder != null) hasResolvedOnceRef[0] = true
            AutoPopMissingDetailTarget(isInStack, selectedFolder, slotState, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedFolder,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop,
            ) { folder ->
                Box(modifier = modifier) {
                    FolderDetailScreen(
                        folder = folder,
                        viewModel = viewModel,
                        onBackClick = onPop,
                    )
                }
            }
        }
        is DetailRoute.Genre -> {
            val selectedGenre = if (isInStack) {
                val genres by viewModel.genres.collectWhenActive(collectActive)
                remember(genres, route.genreName) {
                    genres.find { (name) -> name.equals(route.genreName, ignoreCase = true) }
                }
            } else null
            if (selectedGenre != null) hasResolvedOnceRef[0] = true
            AutoPopMissingDetailTarget(isInStack, selectedGenre, slotState, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedGenre,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop,
            ) { genre ->
                Box(modifier = modifier) {
                    GenreDetailScreen(
                        genre = genre,
                        viewModel = viewModel,
                        onBackClick = onPop,
                    )
                }
            }
        }
        is DetailRoute.Year -> {
            val selectedYearGroup = if (isInStack) {
                val yearGroups by viewModel.yearGroups.collectWhenActive(collectActive)
                remember(yearGroups, route.year) { yearGroups.find { (year) -> year == route.year } }
            } else null
            if (selectedYearGroup != null) hasResolvedOnceRef[0] = true
            AutoPopMissingDetailTarget(isInStack, selectedYearGroup, slotState, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedYearGroup,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop,
            ) { yearGroup ->
                Box(modifier = modifier) {
                    YearDetailScreen(
                        yearGroup = yearGroup,
                        viewModel = viewModel,
                        onBackClick = onPop,
                    )
                }
            }
        }
        is DetailRoute.Playlist -> {
            val selectedPlaylist = if (isInStack) {
                val playlists by viewModel.playlists.collectWhenActive(collectActive)
                remember(playlists, route.playlistId) { playlists.find { (id) -> id == route.playlistId } }
            } else null
            if (selectedPlaylist != null) hasResolvedOnceRef[0] = true
            AutoPopMissingDetailTarget(isInStack, selectedPlaylist, slotState, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedPlaylist,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop,
            ) { playlist ->
                Box(modifier = modifier) {
                    PlaylistDetailScreen(
                        playlist = playlist,
                        viewModel = viewModel,
                        onBackClick = onPop,
                    )
                }
            }
        }
    }
    }
    }
}

@Composable
private fun MiniPlayerHost(
    viewModel: MusicViewModel,
    onClick: () -> Unit,
    isActive: Boolean,
    showPreviousButton: Boolean,
    contentWindowInsets: WindowInsets,
    modifier: Modifier = Modifier,
) {
    val song by viewModel.currentSong.collectWhenActive(isActive)
    val isPlaying by viewModel.isPlaying.collectWhenActive(isActive)
    val onTogglePlay = remember(viewModel) { { viewModel.togglePlayPause() } }
    val onStopAndReset = remember(viewModel) { { viewModel.stopAndReset() } }
    val onPrevious = remember(viewModel) { { viewModel.skipPrevious() } }
    val onNext = remember(viewModel) { { viewModel.skipNext() } }

    MiniPlayer(
        song = song,
        isPlaying = isPlaying,
        progressFlow = viewModel.playbackProgress,
        onTogglePlay = onTogglePlay,
        onStopAndReset = onStopAndReset,
        onPrevious = onPrevious,
        onNext = onNext,
        onClick = onClick,
        isActive = isActive,
        showPreviousButton = showPreviousButton,
        contentWindowInsets = contentWindowInsets,
        modifier = modifier,
    )
}

@Composable
private fun NowPlayingOverlaySlot(
    isSheetActive: Boolean,
    isSheetOpen: Boolean,
    isSheetSettled: Boolean,
    viewModel: MusicViewModel,
    onDragDismissFractionChanged: (Float) -> Unit,
    onSystemBarsDarkOverrideChanged: (Boolean?, Boolean?) -> Unit,
    onDismissRequest: () -> Unit,
    onNavigateToAlbum: (Long) -> Unit,
    onNavigateToArtist: (String) -> Unit,
) {
    // Freeze offscreen snapshot and collection while NowPlayingSheet is hidden so MiniPlayer skips
    // or notification toggles never trigger offscreen palette/cover recompositions.
    val song by viewModel.currentSong.collectWhenActive(isSheetActive)
    val isPlaying by viewModel.isPlaying.collectWhenActive(isSheetActive)
    val current = song ?: return
    val frozenSongRef = remember { arrayOf(current) }
    val frozenPlayingRef = remember { booleanArrayOf(isPlaying) }
    val activeSong = if (isSheetActive) current else frozenSongRef[0]
    val activeIsPlaying = if (isSheetActive) isPlaying else frozenPlayingRef[0]
    SideEffect {
        if (isSheetActive) {
            frozenSongRef[0] = current
            frozenPlayingRef[0] = isPlaying
        }
    }

    val isLiked by viewModel.isLiked.collectWhenActive(isSheetActive)
    val isShuffle by viewModel.isShuffle.collectWhenActive(isSheetActive)
    val repeatMode by viewModel.repeatMode.collectWhenActive(isSheetActive)
    val currentQueue by viewModel.currentQueue.collectWhenActive(isSheetActive)
    val queueSource by viewModel.queueSource.collectWhenActive(isSheetActive)

    val onProgressChange = remember(viewModel) { { progress: Float -> viewModel.seekToProgress(progress) } }
    val onTogglePlay = remember(viewModel) { { viewModel.togglePlayPause() } }
    val onStopAndReset = remember(viewModel) { { viewModel.stopAndReset() } }
    val onPrevious = remember(viewModel) { { viewModel.skipPrevious() } }
    val onNext = remember(viewModel) { { viewModel.skipNext() } }
    val onToggleLike = remember(viewModel) { { viewModel.toggleLike() } }
    val onToggleShuffle = remember(viewModel) { { viewModel.toggleShuffle() } }
    val onToggleRepeat = remember(viewModel) { { viewModel.toggleRepeat() } }
    val onSelectFromQueue = remember(viewModel) { { s: Song -> viewModel.playSongFromQueue(s) } }
    val onReorderQueue = remember(viewModel) { { from: Int, to: Int -> viewModel.reorderQueue(from, to) } }
    val onRemoveFromQueue = remember(viewModel) { { s: Song -> viewModel.removeFromQueue(s) } }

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
        onSystemBarsDarkOverrideChanged = onSystemBarsDarkOverrideChanged,
        viewModel = viewModel,
        onNavigateToAlbum = onNavigateToAlbum,
        onNavigateToArtist = onNavigateToArtist,
        isSheetActive = isSheetActive,
        isSheetOpen = isSheetOpen,
        isSheetSettled = isSheetSettled,
    )
}

internal fun shouldHideBaseLayerForNowPlaying(
    hasCurrentSong: Boolean,
    isSheetFullyCovering: Boolean,
    dragFraction: Float,
    backProgress: Float,
    nowPlayingCoverage: Float,
): Boolean = hasCurrentSong && (
    (isSheetFullyCovering &&
        (dragFraction <= ACTIVE_ANIM_THRESHOLD) &&
        (backProgress <= ACTIVE_ANIM_THRESHOLD)) ||
        (nowPlayingCoverage >= 0.85f)
    )

internal fun shouldPauseNowPlayingMotion(isSheetAnimRunning: Boolean): Boolean = isSheetAnimRunning

