/**
 * MainScreen — Root adaptive navigation shell, overlay coordinator, and DAC volume HUD.
 *
 * @remarks
 * Keeps Home, Library, and pre-warmed full-screen overlays (NowPlaying, Settings) alive in
 * composition and animates transitions via pure `translationX`/`translationY` transforms so
 * opaque layers avoid `saveLayerAlpha` offscreen buffer allocations and base-layer overdraw.
 * System bar tint updates wait for sheet settle state to prevent WindowManager frame drops.
 *
 * @see HomeScreen
 * @see MusicLibraryScreen
 * @see NowPlayingSheet
 * @see SettingsScreen
 * @see SystemBarsColorController
 * @see UsbDacManager
 */
package com.quandot.musicplayer.ui.screens

// External SDK / Jetpack / third-party libraries
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.SystemBarsColorController
import com.quandot.musicplayer.audio.UsbDacManager
import com.quandot.musicplayer.ui.MusicViewModel
import com.quandot.musicplayer.ui.components.MiniPlayer
import com.quandot.musicplayer.ui.components.NowPlayingSheet

// Domain models & theme tokens (last)
import com.quandot.musicplayer.model.*
import com.quandot.musicplayer.ui.theme.LocalBottomContentPadding
import com.quandot.musicplayer.ui.theme.LocalHasLeftRail
import com.quandot.musicplayer.ui.theme.LocalScreenVisible
import com.quandot.musicplayer.ui.theme.M3Motion
import com.quandot.musicplayer.ui.theme.ParallaxSlideOverSlot
import com.quandot.musicplayer.ui.theme.ParallaxSlideOverState
import com.quandot.musicplayer.ui.theme.PredictiveBackEffect
import com.quandot.musicplayer.ui.theme.parallaxUnderlay
import com.quandot.musicplayer.ui.theme.predictiveBackSheet
import com.quandot.musicplayer.ui.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.ui.theme.rememberParallaxSlideOverState
import com.quandot.musicplayer.ui.theme.rememberPredictiveBackState
import com.quandot.musicplayer.ui.theme.systemSafeInsets

// ═══ Constants ═══
private const val PREFS_NAME = "music_playback_prefs"
private const val PREF_SAVED_NAV_TAB = "saved_nav_tab"
private const val PREF_SAVED_ALBUM_ID = "saved_album_id"

private const val THEME_LIGHT = "light"
private const val THEME_DARK = "dark"

private const val NAV_TAB_HOME = 0
private const val NAV_TAB_LIBRARY = 1
private const val LIBRARY_TAB_ALBUMS = 1

private const val VOLUME_HUD_TIMEOUT_MS = 1600L

private const val NOW_PLAYING_ENTER_MS = M3Motion.FLYOUT_ENTER_MS
private const val NOW_PLAYING_EXIT_MS = M3Motion.FLYOUT_EXIT_MS
private const val VOLUME_HUD_STEP_ANIM_MS = 70
private const val NOW_PLAYING_SCRIM_MAX_ALPHA = 0.38f

private const val ACTIVE_ANIM_THRESHOLD = 0.005f
private const val OFFSCREEN_TRANSLATION_PX = 100_000f

// ═══ Root Navigation Shell ═══
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun MainScreen(
    viewModel: MusicViewModel
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    LaunchedEffect(viewModel) {
        viewModel.playbackErrorEvent.collect { event ->
            if (event != null) {
                val msg = context.getString(
                    if (event.skippedToNext) R.string.toast_playback_error_skip else R.string.toast_playback_error_stopped,
                    event.songTitle
                )
                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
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

    var selectedNavTab by rememberSaveable {
        mutableIntStateOf(prefs.getInt(PREF_SAVED_NAV_TAB, NAV_TAB_HOME))
    }
    var requestedLibraryTab by remember { mutableStateOf<Int?>(null) }
    var showNowPlayingSheet by rememberSaveable { mutableStateOf(false) }
    var showSettingsScreen by rememberSaveable { mutableStateOf(false) }

    // Separate per-tab detail stacks so switching between Home and Library preserves Library's
    // open detail screens, scroll positions, sub-tabs, folder browser, and search state intact,
    // and nested navigation (e.g. Album -> Artist -> Album) retains every preceding detail screen.
    var homeDetailStack by rememberSaveable(stateSaver = DetailStackSaver) {
        mutableStateOf(emptyList())
    }
    var libDetailStack by rememberSaveable(stateSaver = DetailStackSaver) {
        val savedId = prefs.getLong(PREF_SAVED_ALBUM_ID, -1L)
        mutableStateOf(
            if (savedId != -1L) listOf(DetailStackEntry(uid = 1, route = DetailRoute.Album(savedId)))
            else emptyList()
        )
    }
    var nextDetailUid by rememberSaveable {
        mutableIntStateOf(
            maxOf(
                1,
                (homeDetailStack.maxOfOrNull { it.uid } ?: 0) + 1,
                (libDetailStack.maxOfOrNull { it.uid } ?: 0) + 1
            )
        )
    }

    fun pushHomeDetail(route: DetailRoute) {
        if (homeDetailStack.lastOrNull()?.route == route) return
        val uid = nextDetailUid++
        homeDetailStack = homeDetailStack + DetailStackEntry(uid = uid, route = route)
    }

    fun pushLibDetail(route: DetailRoute) {
        if (libDetailStack.lastOrNull()?.route == route) return
        val uid = nextDetailUid++
        libDetailStack = libDetailStack + DetailStackEntry(uid = uid, route = route)
    }

    val lastSavedNavTabRef = remember { intArrayOf(selectedNavTab) }
    val currentSavedAlbumId = (libDetailStack.lastOrNull()?.route as? DetailRoute.Album)?.albumId ?: -1L
    val lastSavedAlbumIdRef = remember { longArrayOf(currentSavedAlbumId) }
    SideEffect {
        if (lastSavedNavTabRef[0] != selectedNavTab) {
            lastSavedNavTabRef[0] = selectedNavTab
            prefs.edit().putInt(PREF_SAVED_NAV_TAB, selectedNavTab).apply()
        }
        if (lastSavedAlbumIdRef[0] != currentSavedAlbumId) {
            lastSavedAlbumIdRef[0] = currentSavedAlbumId
            prefs.edit().putLong(PREF_SAVED_ALBUM_ID, currentSavedAlbumId).apply()
        }
    }

    val currentSong by viewModel.currentSong.collectAsStateWithLifecycle()
    val trackDirection by viewModel.trackDirection.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val keepScreenOnInPlayer by viewModel.keepScreenOnInPlayer.collectAsStateWithLifecycle()
    val openNowPlayingRequest by viewModel.openNowPlayingRequest.collectAsStateWithLifecycle()
    val view = LocalView.current

    var settledSheetOpen by remember { mutableStateOf(showNowPlayingSheet) }
    var isSheetFullyCovering by remember { mutableStateOf(showNowPlayingSheet) }
    val nowPlayingAnim = remember { Animatable(if (showNowPlayingSheet) 1f else 0f) }
    val nowPlayingDragFractionState = remember { mutableFloatStateOf(0f) }
    val nowPlayingBackState = rememberPredictiveBackState()
    LaunchedEffect(currentSong) {
        if (currentSong == null && (showNowPlayingSheet || isSheetFullyCovering || settledSheetOpen)) {
            showNowPlayingSheet = false
            isSheetFullyCovering = false
            settledSheetOpen = false
            nowPlayingDragFractionState.floatValue = 0f
            nowPlayingBackState.reset()
        }
    }
    LaunchedEffect(showNowPlayingSheet) {
        if (showNowPlayingSheet) {
            isSheetFullyCovering = false
            nowPlayingDragFractionState.floatValue = 0f
            nowPlayingBackState.reset()
            nowPlayingAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = NOW_PLAYING_ENTER_MS, easing = M3Motion.SheetDecelerate)
            )
            isSheetFullyCovering = true
            settledSheetOpen = true
        } else {
            isSheetFullyCovering = false
            nowPlayingAnim.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = NOW_PLAYING_EXIT_MS, easing = M3Motion.SheetAccelerate)
            )
            settledSheetOpen = false
            nowPlayingDragFractionState.floatValue = 0f
            nowPlayingBackState.reset()
        }
    }

    val settingsSlideState = rememberParallaxSlideOverState(initialOpen = showSettingsScreen)
    val homeDetailParallax = remember { DetailStackParallaxTracker() }
    val libDetailParallax = remember { DetailStackParallaxTracker() }

    // Use derivedStateOf so per-frame drag/animation ticks never trigger MainScreen recomposition;
    // reveal the base layer immediately when a predictive back gesture starts peeling back an overlay.
    val isBaseLayerHidden by remember {
        derivedStateOf {
            (isSheetFullyCovering &&
                nowPlayingDragFractionState.floatValue <= ACTIVE_ANIM_THRESHOLD &&
                nowPlayingBackState.progress <= ACTIVE_ANIM_THRESHOLD) ||
                (showSettingsScreen && settingsSlideState.isFullyCovering)
        }
    }

    LaunchedEffect(openNowPlayingRequest) {
        if (openNowPlayingRequest) {
            if (showSettingsScreen) {
                showSettingsScreen = false
                settingsSlideState.snapClosed()
                selectedNavTab = NAV_TAB_HOME
                homeDetailStack = emptyList()
            }
            showNowPlayingSheet = true
            viewModel.consumeOpenNowPlayingRequest()
        }
    }

    DisposableEffect(showNowPlayingSheet, keepScreenOnInPlayer) {
        view.keepScreenOn = showNowPlayingSheet && keepScreenOnInPlayer
        onDispose {
            view.keepScreenOn = false
        }
    }

    val isAnyHomeDetailOpen = homeDetailStack.isNotEmpty()
    val isAnyLibDetailOpen = libDetailStack.isNotEmpty()

    val layout = rememberAdaptiveLayoutInfo()
    val safeInsets = systemSafeInsets()
    val bottomSystemPadding = safeInsets.asPaddingValues().calculateBottomPadding()
    val bottomContentClearance = if (layout.useNavigationRail) {
        64.dp + bottomSystemPadding + 10.dp
    } else {
        64.dp + 80.dp + bottomSystemPadding + 10.dp
    }

    val onSelectHomeTab: () -> Unit = {
        if (selectedNavTab == NAV_TAB_HOME && isAnyHomeDetailOpen) {
            homeDetailStack = emptyList()
        }
        selectedNavTab = NAV_TAB_HOME
    }

    val onSelectLibraryTab: () -> Unit = {
        selectedNavTab = NAV_TAB_LIBRARY
    }

    // Sync system bar tint only after the sheet settles to prevent WindowManager jank mid-transition
    var nowPlayingStatusBarDarkOverride by remember { mutableStateOf<Boolean?>(null) }
    var nowPlayingNavBarDarkOverride by remember { mutableStateOf<Boolean?>(null) }
    SystemBarsColorController(
        statusBarColor = MaterialTheme.colorScheme.surface,
        navBarColor = if (settledSheetOpen) {
            MaterialTheme.colorScheme.surface
        } else if (layout.useNavigationRail) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        darkTheme = darkTheme,
        statusBarDarkOverride = if (settledSheetOpen) nowPlayingStatusBarDarkOverride else null,
        navBarDarkOverride = if (settledSheetOpen) nowPlayingNavBarDarkOverride else null,
        hideSystemBars = showNowPlayingSheet && !showSettingsScreen && layout.isLandscape
    )

    Box(modifier = Modifier.fillMaxSize()) {
        // Park the base layer off-screen once an opaque overlay covers the viewport to avoid GPU overdraw
        CompositionLocalProvider(
            LocalBottomContentPadding provides bottomContentClearance,
            LocalHasLeftRail provides layout.useNavigationRail
        ) {
            Row(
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
                            val p = settingsSlideState.underlayProgress
                            translationX = if (p > ACTIVE_ANIM_THRESHOLD) {
                                -size.width * 0.28f * p
                            } else {
                                0f
                            }
                        }
                    }
            ) {
                if (layout.useNavigationRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        windowInsets = safeInsets.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)
                    ) {
                        Spacer(modifier = Modifier.weight(1f))
                        NavigationRailItem(
                            selected = selectedNavTab == NAV_TAB_HOME,
                            onClick = onSelectHomeTab,
                            icon = { Icon(Icons.Default.Home, contentDescription = stringResource(R.string.nav_home)) },
                            label = if (!layout.isShortLandscape || layout.screenHeightDp >= 360) {
                                { Text(stringResource(R.string.nav_home), maxLines = 1) }
                            } else null,
                            alwaysShowLabel = true,
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                indicatorColor = MaterialTheme.colorScheme.secondaryContainer
                            )
                        )
                        Spacer(modifier = Modifier.height(if (layout.isShortLandscape) 8.dp else 16.dp))
                        NavigationRailItem(
                            selected = selectedNavTab == NAV_TAB_LIBRARY,
                            onClick = onSelectLibraryTab,
                            icon = { Icon(Icons.Default.LibraryMusic, contentDescription = stringResource(R.string.nav_library)) },
                            label = if (!layout.isShortLandscape || layout.screenHeightDp >= 360) {
                                { Text(stringResource(R.string.nav_library), maxLines = 1) }
                            } else null,
                            alwaysShowLabel = true,
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                indicatorColor = MaterialTheme.colorScheme.secondaryContainer
                            )
                        )
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clipToBounds()
                ) {
                    // Keep Home and Library (along with each tab's detail stack) composed simultaneously
                    // so switching tabs preserves scroll offsets, sub-tabs, and open detail screens.
                    Box(modifier = Modifier.fillMaxSize()) {
                        val isHomeTabVisible = !isBaseLayerHidden && selectedNavTab == NAV_TAB_HOME
                        val isLibraryTabVisible = !isBaseLayerHidden && selectedNavTab == NAV_TAB_LIBRARY

                        val isHomeSelected = selectedNavTab == NAV_TAB_HOME
                        val isLibrarySelected = selectedNavTab == NAV_TAB_LIBRARY

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .focusProperties { canFocus = isHomeSelected && !isBaseLayerHidden }
                                .semantics { if (!isHomeSelected) invisibleToUser() }
                                .graphicsLayer {
                                    alpha = if (isHomeSelected) 1f else 0f
                                    translationX = if (isHomeSelected) 0f else OFFSCREEN_TRANSLATION_PX
                                }
                        ) {
                            CompositionLocalProvider(LocalScreenVisible provides (isHomeTabVisible && !isAnyHomeDetailOpen)) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .parallaxUnderlay { homeDetailParallax.baseUnderlayProgress }
                                ) {
                                    HomeScreen(
                                        viewModel = viewModel,
                                        onSongSelected = { song -> viewModel.playSong(song) },
                                        onNavigateToLibraryAlbums = {
                                            libDetailStack = emptyList()
                                            requestedLibraryTab = LIBRARY_TAB_ALBUMS
                                            selectedNavTab = NAV_TAB_LIBRARY
                                        },
                                        onAlbumClick = { album -> pushHomeDetail(DetailRoute.Album(album.id)) },
                                        onArtistClick = { artist -> pushHomeDetail(DetailRoute.Artist(artist.name)) },
                                        onNavigateToSettings = { showSettingsScreen = true }
                                    )
                                }
                            }
                            CompositionLocalProvider(LocalScreenVisible provides isHomeTabVisible) {
                                DetailStackOverlay(
                                    viewModel = viewModel,
                                    isTabActive = selectedNavTab == NAV_TAB_HOME && !showNowPlayingSheet && !showSettingsScreen,
                                    stack = homeDetailStack,
                                    parallaxTracker = homeDetailParallax,
                                    onPushRoute = { route -> pushHomeDetail(route) },
                                    onPopEntry = { uid ->
                                        homeDetailStack = homeDetailStack.filterNot { it.uid == uid }
                                    }
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .focusProperties { canFocus = isLibrarySelected && !isBaseLayerHidden }
                                .semantics { if (!isLibrarySelected) invisibleToUser() }
                                .graphicsLayer {
                                    alpha = if (isLibrarySelected) 1f else 0f
                                    translationX = if (isLibrarySelected) 0f else OFFSCREEN_TRANSLATION_PX
                                }
                        ) {
                            CompositionLocalProvider(LocalScreenVisible provides (isLibraryTabVisible && !isAnyLibDetailOpen)) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .parallaxUnderlay { libDetailParallax.baseUnderlayProgress }
                                ) {
                                    MusicLibraryScreen(
                                        viewModel = viewModel,
                                        requestedTab = requestedLibraryTab,
                                        onRequestedTabHandled = { requestedLibraryTab = null },
                                        onSongSelected = { song -> viewModel.playSong(song) },
                                        onAlbumClick = { album -> pushLibDetail(DetailRoute.Album(album.id)) },
                                        onArtistClick = { artist -> pushLibDetail(DetailRoute.Artist(artist.name)) },
                                        onFolderClick = { folder -> pushLibDetail(DetailRoute.Folder(folder.path)) },
                                        onGenreClick = { genre -> pushLibDetail(DetailRoute.Genre(genre.name)) },
                                        onYearClick = { yg -> pushLibDetail(DetailRoute.Year(yg.year)) },
                                        onPlaylistClick = { pl -> pushLibDetail(DetailRoute.Playlist(pl.id)) },
                                        isActiveOnTop = selectedNavTab == NAV_TAB_LIBRARY &&
                                            !showNowPlayingSheet && !showSettingsScreen && !isAnyLibDetailOpen
                                    )
                                }
                            }
                            CompositionLocalProvider(LocalScreenVisible provides isLibraryTabVisible) {
                                DetailStackOverlay(
                                    viewModel = viewModel,
                                    isTabActive = selectedNavTab == NAV_TAB_LIBRARY && !showNowPlayingSheet && !showSettingsScreen,
                                    stack = libDetailStack,
                                    parallaxTracker = libDetailParallax,
                                    onPushRoute = { route -> pushLibDetail(route) },
                                    onPopEntry = { uid ->
                                        libDetailStack = libDetailStack.filterNot { it.uid == uid }
                                    }
                                )
                            }
                        }
                    }

                    // Bottom dock anchors MiniPlayer above NavigationBar on compact portrait screens
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color.Transparent)
                    ) {
                        MiniPlayer(
                            song = currentSong,
                            isPlaying = isPlaying,
                            progressFlow = viewModel.playbackProgress,
                            onTogglePlay = { viewModel.togglePlayPause() },
                            onStopAndReset = { viewModel.stopAndReset() },
                            onPrevious = { viewModel.skipPrevious() },
                            onNext = { viewModel.skipNext() },
                            onClick = { if (currentSong != null && !showNowPlayingSheet) showNowPlayingSheet = true },
                            trackDirection = trackDirection,
                            isActive = !isBaseLayerHidden,
                            showPreviousButton = layout.isTabletOrExpanded,
                            contentWindowInsets = if (layout.useNavigationRail) {
                                safeInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.End)
                            } else {
                                safeInsets.only(WindowInsetsSides.Horizontal)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (!layout.useNavigationRail) {
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                tonalElevation = 0.dp,
                                windowInsets = safeInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                            ) {
                                NavigationBarItem(
                                    selected = selectedNavTab == NAV_TAB_HOME,
                                    onClick = onSelectHomeTab,
                                    icon = { Icon(Icons.Default.Home, contentDescription = stringResource(R.string.nav_home)) },
                                    label = {
                                        Text(
                                            text = stringResource(R.string.nav_home),
                                            maxLines = 1
                                        )
                                    },
                                    alwaysShowLabel = true,
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        indicatorColor = MaterialTheme.colorScheme.secondaryContainer
                                    )
                                )

                                NavigationBarItem(
                                    selected = selectedNavTab == NAV_TAB_LIBRARY,
                                    onClick = onSelectLibraryTab,
                                    icon = { Icon(Icons.Default.LibraryMusic, contentDescription = stringResource(R.string.nav_library)) },
                                    label = {
                                        Text(
                                            text = stringResource(R.string.nav_library),
                                            maxLines = 1
                                        )
                                    },
                                    alwaysShowLabel = true,
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        indicatorColor = MaterialTheme.colorScheme.secondaryContainer
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        // Mount NowPlaying as a GPU-only slide flyout; derivedStateOf + graphicsLayer prevent per-frame recomposition
        val activeSheetSong = currentSong
        val isSheetActive by remember {
            derivedStateOf { showNowPlayingSheet || nowPlayingAnim.value > ACTIVE_ANIM_THRESHOLD }
        }
        if (isSheetActive && activeSheetSong != null) {
            PredictiveBackEffect(
                enabled = showNowPlayingSheet && !showSettingsScreen,
                state = nowPlayingBackState,
                onBack = { showNowPlayingSheet = false }
            )
            val scrimInteraction = remember { MutableInteractionSource() }
            Box(modifier = Modifier.fillMaxSize()) {
                // Static dimmed scrim modulated strictly in GPU draw phase (zero composition per frame)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = (
                                nowPlayingAnim.value *
                                    (1f - nowPlayingDragFractionState.floatValue) *
                                    (1f - nowPlayingBackState.progress)
                                ).coerceIn(0f, 1f)
                        }
                        .background(Color.Black.copy(alpha = NOW_PLAYING_SCRIM_MAX_ALPHA))
                        .clickable(
                            interactionSource = scrimInteraction,
                            indication = null,
                            onClick = { showNowPlayingSheet = false }
                        )
                )

                // Full-screen NowPlaying sliding smoothly from bottom like a flyout
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationY = (1f - nowPlayingAnim.value) * size.height
                        }
                        .predictiveBackSheet(nowPlayingBackState)
                ) {
                    NowPlayingOverlaySlot(
                        song = activeSheetSong,
                        isPlaying = isPlaying,
                        trackDirection = trackDirection,
                        isSheetActive = isSheetActive,
                        isSheetOpen = showNowPlayingSheet,
                        viewModel = viewModel,
                        onDragDismissFractionChanged = { fraction ->
                            nowPlayingDragFractionState.floatValue = fraction
                        },
                        onSystemBarsDarkOverrideChanged = { isStatusDark, isNavDark ->
                            nowPlayingStatusBarDarkOverride = isStatusDark
                            nowPlayingNavBarDarkOverride = isNavDark
                        },
                        onDismissRequest = { showNowPlayingSheet = false },
                        onNavigateToAlbum = { albumId ->
                            showNowPlayingSheet = false
                            if (selectedNavTab == NAV_TAB_HOME) {
                                pushHomeDetail(DetailRoute.Album(albumId))
                            } else {
                                pushLibDetail(DetailRoute.Album(albumId))
                            }
                        },
                        onNavigateToArtist = { artistName ->
                            showNowPlayingSheet = false
                            if (selectedNavTab == NAV_TAB_HOME) {
                                pushHomeDetail(DetailRoute.Artist(artistName))
                            } else {
                                pushLibDetail(DetailRoute.Artist(artistName))
                            }
                        }
                    )
                }
            }
        }

        // Mount Settings overlay with Parallax Slide Over and release its subtree once closed
        val isSettingsActive by remember {
            derivedStateOf { showSettingsScreen || settingsSlideState.progress > ACTIVE_ANIM_THRESHOLD }
        }
        ParallaxSlideOverSlot(
            target = if (showSettingsScreen) Unit else null,
            state = settingsSlideState,
            onBack = { showSettingsScreen = false },
            backEnabled = showSettingsScreen
        ) {
            SettingsScreen(
                viewModel = viewModel,
                onBackClick = { showSettingsScreen = false },
                isActive = isSettingsActive
            )
        }

        // Floating hardware-step HUD shown when physical volume keys control the USB DAC
        BitPerfectVolumeHud(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(top = 10.dp, start = 20.dp, end = 20.dp)
                .widthIn(max = 460.dp)
        )
    }
}

// ═══ Overlay & HUD Slots ═══
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BitPerfectVolumeHud(
    modifier: Modifier = Modifier
) {
    val usbState by UsbDacManager.state.collectAsStateWithLifecycle()
    var visible by remember { mutableStateOf(false) }
    var isSliding by remember { mutableStateOf(false) }

    LaunchedEffect(usbState.volumeHudTick, isSliding) {
        if (usbState.volumeHudTick > 0L) {
            visible = true
            if (!isSliding) {
                delay(VOLUME_HUD_TIMEOUT_MS)
                visible = false
            }
        }
    }

    val displayVolume by animateFloatAsState(
        targetValue = usbState.volumeStep.toFloat(),
        animationSpec = if (isSliding) snap() else tween(durationMillis = VOLUME_HUD_STEP_ANIM_MS, easing = M3Motion.Standard),
        label = "BitPerfectHudSlider"
    )

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = M3Motion.hudEnter(),
        exit = M3Motion.hudExit()
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.9f),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Bit-Perfect",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = "${usbState.volumeStep} / ${usbState.maxVolumeSteps}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = displayVolume,
                    onValueChange = {
                        isSliding = true
                        UsbDacManager.setVolumeStep(it.roundToInt(), showHud = true, source = "hud_slider")
                    },
                    onValueChangeFinished = {
                        isSliding = false
                    },
                    valueRange = 0f..usbState.maxVolumeSteps.toFloat(),
                    track = { sliderState ->
                        SliderDefaults.Track(
                            sliderState = sliderState,
                            drawStopIndicator = null,
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

private sealed interface DetailRoute {
    data class Album(val albumId: Long) : DetailRoute
    data class Artist(val artistName: String) : DetailRoute
    data class Folder(val folderPath: String) : DetailRoute
    data class Genre(val genreName: String) : DetailRoute
    data class Year(val year: Int) : DetailRoute
    data class Playlist(val playlistId: Long) : DetailRoute
}

@Immutable
private data class DetailStackEntry(
    val uid: Int,
    val route: DetailRoute
)

private val DetailStackSaver = listSaver<List<DetailStackEntry>, String>(
    save = { stack ->
        stack.map { entry ->
            val encodedRoute = when (val r = entry.route) {
                is DetailRoute.Album -> "album:${r.albumId}"
                is DetailRoute.Artist -> "artist:${r.artistName}"
                is DetailRoute.Folder -> "folder:${r.folderPath}"
                is DetailRoute.Genre -> "genre:${r.genreName}"
                is DetailRoute.Year -> "year:${r.year}"
                is DetailRoute.Playlist -> "playlist:${r.playlistId}"
            }
            "${entry.uid}|$encodedRoute"
        }
    },
    restore = { saved ->
        saved.mapNotNull { item ->
            val sep = item.indexOf('|')
            if (sep <= 0) return@mapNotNull null
            val uid = item.substring(0, sep).toIntOrNull() ?: return@mapNotNull null
            val rest = item.substring(sep + 1)
            val colon = rest.indexOf(':')
            if (colon <= 0) return@mapNotNull null
            val type = rest.substring(0, colon)
            val value = rest.substring(colon + 1)
            val route = when (type) {
                "album" -> value.toLongOrNull()?.let { DetailRoute.Album(it) }
                "artist" -> DetailRoute.Artist(value)
                "folder" -> DetailRoute.Folder(value)
                "genre" -> DetailRoute.Genre(value)
                "year" -> value.toIntOrNull()?.let { DetailRoute.Year(it) }
                "playlist" -> value.toLongOrNull()?.let { DetailRoute.Playlist(it) }
                else -> null
            } ?: return@mapNotNull null
            DetailStackEntry(uid = uid, route = route)
        }
    }
)

@Stable
private class DetailStackParallaxTracker {
    private val states = mutableStateMapOf<Int, ParallaxSlideOverState>()

    fun register(uid: Int, state: ParallaxSlideOverState) {
        if (states[uid] !== state) {
            states[uid] = state
        }
    }

    fun unregister(uid: Int) {
        states.remove(uid)
    }

    fun underlayProgressAbove(mountedEntries: List<DetailStackEntry>, index: Int): Float {
        var maxP = 0f
        for (j in (index + 1) until mountedEntries.size) {
            val p = states[mountedEntries[j].uid]?.underlayProgress ?: 0f
            if (p > maxP) maxP = p
        }
        return maxP
    }

    val baseUnderlayProgress: Float
        get() {
            var maxP = 0f
            for (state in states.values) {
                val p = state.underlayProgress
                if (p > maxP) maxP = p
            }
            return maxP
        }
}

@Composable
private fun DetailStackOverlay(
    viewModel: MusicViewModel,
    isTabActive: Boolean,
    stack: List<DetailStackEntry>,
    parallaxTracker: DetailStackParallaxTracker,
    onPushRoute: (DetailRoute) -> Unit,
    onPopEntry: (Int) -> Unit
) {
    val mountedEntries = remember { mutableStateListOf<DetailStackEntry>().apply { addAll(stack) } }
    val initialUids = remember { stack.map { it.uid }.toSet() }
    LaunchedEffect(stack) {
        for (entry in stack) {
            if (mountedEntries.none { it.uid == entry.uid }) {
                mountedEntries.add(entry)
            }
        }
    }

    val activeUids = remember(stack) { stack.mapTo(HashSet()) { it.uid } }
    val topUid = stack.lastOrNull()?.uid

    mountedEntries.forEachIndexed { index, entry ->
        key(entry.uid) {
            val isInStack = entry.uid in activeUids
            val slotState = rememberParallaxSlideOverState(initialOpen = entry.uid in initialUids)

            SideEffect {
                parallaxTracker.register(entry.uid, slotState)
            }
            DisposableEffect(entry.uid) {
                onDispose { parallaxTracker.unregister(entry.uid) }
            }
            LaunchedEffect(entry.uid, isInStack) {
                if (!isInStack) {
                    snapshotFlow { slotState.progress }.first { it <= 0.001f }
                    mountedEntries.removeAll { it.uid == entry.uid }
                }
            }

            val underlayModifier = Modifier
                .fillMaxSize()
                .parallaxUnderlay { parallaxTracker.underlayProgressAbove(mountedEntries, index) }

            DetailStackSlot(
                entry = entry,
                isInStack = isInStack,
                isTop = isTabActive && topUid == entry.uid,
                slotState = slotState,
                viewModel = viewModel,
                underlayModifier = underlayModifier,
                onPushRoute = onPushRoute,
                onPop = { onPopEntry(entry.uid) }
            )
        }
    }
}

@Composable
private fun AutoPopMissingDetailTarget(
    isInStack: Boolean,
    target: Any?,
    viewModel: MusicViewModel,
    onPop: () -> Unit
) {
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val allSongs by viewModel.allSongs.collectAsStateWithLifecycle()
    var hasSeenTarget by remember { mutableStateOf(target != null) }
    if (target != null && !hasSeenTarget) {
        hasSeenTarget = true
    }
    LaunchedEffect(isInStack, target == null, isScanning, allSongs.isNotEmpty(), hasSeenTarget) {
        if (!isInStack || target != null) return@LaunchedEffect
        if (hasSeenTarget) {
            onPop()
        } else if (!isScanning) {
            // Allow initial cold-start DB hydration a brief window before popping a deleted restored route
            if (allSongs.isEmpty()) {
                delay(800L)
            }
            onPop()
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
    underlayModifier: Modifier,
    onPushRoute: (DetailRoute) -> Unit,
    onPop: () -> Unit
) {
    when (val route = entry.route) {
        is DetailRoute.Album -> {
            val selectedAlbum = if (isInStack) {
                val albums by viewModel.albums.collectAsStateWithLifecycle()
                remember(albums, route.albumId) { albums.find { it.id == route.albumId } }
            } else null
            AutoPopMissingDetailTarget(isInStack, selectedAlbum, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedAlbum,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop
            ) { album ->
                Box(modifier = underlayModifier) {
                    AlbumDetailScreen(
                        album = album,
                        viewModel = viewModel,
                        onBackClick = onPop,
                        onArtistClick = { artistName ->
                            if (viewModel.artists.value.any { it.name.equals(artistName, ignoreCase = true) }) {
                                onPushRoute(DetailRoute.Artist(artistName))
                            }
                        }
                    )
                }
            }
        }
        is DetailRoute.Artist -> {
            val selectedArtist = if (isInStack) {
                val artists by viewModel.artists.collectAsStateWithLifecycle()
                remember(artists, route.artistName) {
                    artists.find { it.name.equals(route.artistName, ignoreCase = true) }
                }
            } else null
            AutoPopMissingDetailTarget(isInStack, selectedArtist, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedArtist,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop
            ) { artist ->
                Box(modifier = underlayModifier) {
                    ArtistDetailScreen(
                        artist = artist,
                        viewModel = viewModel,
                        onBackClick = onPop,
                        onNavigateToAlbum = { album -> onPushRoute(DetailRoute.Album(album.id)) }
                    )
                }
            }
        }
        is DetailRoute.Folder -> {
            val selectedFolder = if (isInStack) {
                val folders by viewModel.folders.collectAsStateWithLifecycle()
                remember(folders, route.folderPath) { folders.find { it.path == route.folderPath } }
            } else null
            AutoPopMissingDetailTarget(isInStack, selectedFolder, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedFolder,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop
            ) { folder ->
                Box(modifier = underlayModifier) {
                    FolderDetailScreen(
                        folder = folder,
                        viewModel = viewModel,
                        onBackClick = onPop
                    )
                }
            }
        }
        is DetailRoute.Genre -> {
            val selectedGenre = if (isInStack) {
                val genres by viewModel.genres.collectAsStateWithLifecycle()
                remember(genres, route.genreName) {
                    genres.find { it.name.equals(route.genreName, ignoreCase = true) }
                }
            } else null
            AutoPopMissingDetailTarget(isInStack, selectedGenre, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedGenre,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop
            ) { genre ->
                Box(modifier = underlayModifier) {
                    GenreDetailScreen(
                        genre = genre,
                        viewModel = viewModel,
                        onBackClick = onPop
                    )
                }
            }
        }
        is DetailRoute.Year -> {
            val selectedYearGroup = if (isInStack) {
                val yearGroups by viewModel.yearGroups.collectAsStateWithLifecycle()
                remember(yearGroups, route.year) { yearGroups.find { it.year == route.year } }
            } else null
            AutoPopMissingDetailTarget(isInStack, selectedYearGroup, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedYearGroup,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop
            ) { yearGroup ->
                Box(modifier = underlayModifier) {
                    YearDetailScreen(
                        yearGroup = yearGroup,
                        viewModel = viewModel,
                        onBackClick = onPop
                    )
                }
            }
        }
        is DetailRoute.Playlist -> {
            val selectedPlaylist = if (isInStack) {
                val playlists by viewModel.playlists.collectAsStateWithLifecycle()
                remember(playlists, route.playlistId) { playlists.find { it.id == route.playlistId } }
            } else null
            AutoPopMissingDetailTarget(isInStack, selectedPlaylist, viewModel, onPop)

            ParallaxSlideOverSlot(
                target = selectedPlaylist,
                state = slotState,
                onBack = onPop,
                backEnabled = isTop
            ) { playlist ->
                Box(modifier = underlayModifier) {
                    PlaylistDetailScreen(
                        playlist = playlist,
                        viewModel = viewModel,
                        onBackClick = onPop
                    )
                }
            }
        }
    }
}

@Composable
private fun NowPlayingOverlaySlot(
    song: Song,
    isPlaying: Boolean,
    trackDirection: Int,
    isSheetActive: Boolean,
    isSheetOpen: Boolean,
    viewModel: MusicViewModel,
    onDragDismissFractionChanged: (Float) -> Unit,
    onSystemBarsDarkOverrideChanged: (Boolean?, Boolean?) -> Unit,
    onDismissRequest: () -> Unit,
    onNavigateToAlbum: (Long) -> Unit,
    onNavigateToArtist: (String) -> Unit
) {
    // Freeze offscreen collection when NowPlayingSheet is hidden to avoid background recomposition
    val isLiked by remember(isSheetActive) {
        if (isSheetActive) viewModel.isLiked else MutableStateFlow(viewModel.isLiked.value)
    }.collectAsStateWithLifecycle()
    val isShuffle by remember(isSheetActive) {
        if (isSheetActive) viewModel.isShuffle else MutableStateFlow(viewModel.isShuffle.value)
    }.collectAsStateWithLifecycle()
    val repeatMode by remember(isSheetActive) {
        if (isSheetActive) viewModel.repeatMode else MutableStateFlow(viewModel.repeatMode.value)
    }.collectAsStateWithLifecycle()
    val currentQueue by remember(isSheetActive) {
        if (isSheetActive) viewModel.currentQueue else MutableStateFlow(viewModel.currentQueue.value)
    }.collectAsStateWithLifecycle()
    val queueSource by remember(isSheetActive) {
        if (isSheetActive) viewModel.queueSource else MutableStateFlow(viewModel.queueSource.value)
    }.collectAsStateWithLifecycle()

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
        song = song,
        audioSpecsFlow = viewModel.currentAudioSpecs,
        isPlaying = isPlaying,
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
        trackDirection = trackDirection,
        isSheetActive = isSheetActive,
        isSheetOpen = isSheetOpen
    )
}
