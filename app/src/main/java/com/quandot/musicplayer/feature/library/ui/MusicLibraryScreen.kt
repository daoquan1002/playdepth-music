/** MusicLibraryScreen — Main library shell, morphing search header, scanning banner, and tab container. */
package com.quandot.musicplayer.feature.library.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.designsystem.components.AsyncResourceImage
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.core.designsystem.components.SongActionBottomSheet
import com.quandot.musicplayer.core.designsystem.components.SongInfoDialog
import com.quandot.musicplayer.core.designsystem.components.enumStateSaver
import com.quandot.musicplayer.core.designsystem.theme.AdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.paneTopInsets
import com.quandot.musicplayer.core.designsystem.theme.predictiveBackInline
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberPredictiveBackState
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.LibraryScanState
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.YearGroup
import com.quandot.musicplayer.feature.library.ui.components.LibraryHeaderIconButton
import com.quandot.musicplayer.feature.library.ui.components.LibraryTabsRow

// ═══ Constants & Keep-Alive Slot ═══
internal const val TAB_SONGS = 0

internal const val TAB_ALBUMS = 1

internal const val TAB_ARTISTS = 2

internal const val TAB_GENRES = 3

internal const val TAB_YEARS = 4

internal const val TAB_FOLDERS = 5

internal const val TAB_FILES = 6

internal const val TAB_PLAYLISTS = 7

internal const val DEFAULT_QUEUE_SOURCE = "Mặc định"

internal const val DEFAULT_INDEX_BUBBLE = "#"

internal const val SEARCH_IME_FOCUS_DELAY_MS = 160L

internal const val SEARCH_DEBOUNCE_MS = 80L

internal const val SONGS_CROSSFADE_DURATION_MS = 100

private val SEARCH_IME_BOTTOM_PADDING = 12.dp

/**
 * Keeps a tab's Compose subtree alive in memory so switching tabs is instantaneous and preserves
 * lazy list states and fast-scroller index caches, while skipping measurement, placement, and
 * drawing completely via `Modifier.layout` when hidden so off-screen tabs cost 0ms in
 * `measureAndLayout`.
 */
@Composable
internal fun KeepAliveSlot(
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    val parentVisible = LocalScreenVisible.current
    val isVisible by rememberUpdatedState(visible)
    Box(
        modifier = Modifier
            .zIndex(if (visible) 1f else 0f)
            .focusProperties { canFocus = visible }
            .semantics { if (!visible) hideFromAccessibility() }
            .layout { measurable, constraints ->
                if (!isVisible) {
                    layout(0, 0) {}
                } else {
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) {
                        placeable.place(0, 0)
                    }
                }
            }
            .fillMaxSize(),
    ) {
        val isSlotActive = parentVisible && visible
        CompositionLocalProvider(LocalScreenVisible provides isSlotActive) {
            content()
        }
    }
}

// ═══ Music Library Screen ═══
/**
 * Main library browser hosting eight tabs (Songs, Albums, Artists, Genres, Years,
 * Folders, Files, Playlists), unified search filtering, and per-tab action bars.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicLibraryScreen(
    viewModel: MusicViewModel,
    modifier: Modifier = Modifier,
    onAlbumClick: (Album) -> Unit = {},
    onArtistClick: (Artist) -> Unit = {},
    onFolderClick: (Folder) -> Unit = {},
    onGenreClick: (Genre) -> Unit = {},
    onYearClick: (YearGroup) -> Unit = {},
    onPlaylistClick: (Playlist) -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onNavigateToCloudSettings: () -> Unit = onNavigateToSettings,
    onNavigateToAudioDsp: () -> Unit = {},
    isActiveOnTop: Boolean = true,
) {
    ProvideNoRipple {
        var selectedTabIndex by rememberSaveable { mutableIntStateOf(TAB_SONGS) }
        var visitedTabMask by rememberSaveable { mutableIntStateOf(1 shl selectedTabIndex) }
        val selectTab = remember {
            { tab: Int ->
                selectedTabIndex = tab
                visitedTabMask = visitedTabMask or (1 shl tab)
            }
        }
        val isGridView by viewModel.isLibraryGridView.collectWhenActive(isActiveOnTop)
        val isDspActive by viewModel.isAudiophileDspActive.collectWhenActive(isActiveOnTop)
        val isScanning by viewModel.isScanning.collectWhenActive(isActiveOnTop)
        val scanState by viewModel.scanState.collectWhenActive(isActiveOnTop)
        var isSearchActive by rememberSaveable { mutableStateOf(false) }
        var selectedSongForAction by remember { mutableStateOf<Song?>(null) }
        var infoDialogSong by remember { mutableStateOf<Song?>(null) }

        var albumSortMode by rememberSaveable(stateSaver = enumStateSaver(AlbumListSortMode.TITLE_AZ)) {
            mutableStateOf(AlbumListSortMode.TITLE_AZ)
        }
        var artistSortMode by rememberSaveable(stateSaver = enumStateSaver(ArtistSortMode.NAME_AZ)) {
            mutableStateOf(ArtistSortMode.NAME_AZ)
        }
        var genreSortMode by rememberSaveable(stateSaver = enumStateSaver(GenreSortMode.NAME_AZ)) {
            mutableStateOf(GenreSortMode.NAME_AZ)
        }
        var yearSortMode by rememberSaveable(stateSaver = enumStateSaver(YearSortMode.YEAR_DESC)) {
            mutableStateOf(YearSortMode.YEAR_DESC)
        }
        var folderSortMode by rememberSaveable(stateSaver = enumStateSaver(FolderSortMode.NAME_AZ)) {
            mutableStateOf(FolderSortMode.NAME_AZ)
        }
        var playlistSortMode by rememberSaveable(stateSaver = enumStateSaver(PlaylistSortMode.DATE_CREATED_DESC)) {
            mutableStateOf(PlaylistSortMode.DATE_CREATED_DESC)
        }

        val tabsRowListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
        val landscapeInlineTabsRowState = remember {
            LazyListState(
                firstVisibleItemIndex = tabsRowListState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = tabsRowListState.firstVisibleItemScrollOffset,
            )
        }
        LaunchedEffect(isSearchActive) {
            if (isSearchActive) {
                tabsRowListState.scrollToItem(
                    landscapeInlineTabsRowState.firstVisibleItemIndex,
                    landscapeInlineTabsRowState.firstVisibleItemScrollOffset,
                )
            } else {
                landscapeInlineTabsRowState.scrollToItem(
                    tabsRowListState.firstVisibleItemIndex,
                    tabsRowListState.firstVisibleItemScrollOffset,
                )
            }
        }
        val songsListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
        val songsGridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }
        val albumsGridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }
        val artistsListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
        val genresGridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }
        val yearsGridState = rememberSaveable(saver = LazyGridState.Saver) { LazyGridState() }
        val foldersListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
        val playlistsListState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }

        val allSongs by viewModel.allSongs.collectWhenActive(isActiveOnTop)
        val albums by viewModel.albums.collectWhenActive(isActiveOnTop)
        val artists by viewModel.artists.collectWhenActive(isActiveOnTop)
        val genres by viewModel.genres.collectWhenActive(isActiveOnTop)
        val yearGroups by viewModel.yearGroups.collectWhenActive(isActiveOnTop)
        val folders by viewModel.folders.collectWhenActive(isActiveOnTop)
        val shouldCollectPlaylists = isActiveOnTop && ((selectedTabIndex == TAB_PLAYLISTS) || isSearchActive)
        val playlists by viewModel.playlists.collectWhenActive(shouldCollectPlaylists)
        val playlistsCount by remember(viewModel) {
            viewModel.playlists.map { it.size }.distinctUntilChanged()
        }.collectWhenActive(
            active = isActiveOnTop,
            initialValue = remember(viewModel) { viewModel.playlists.value.size },
        )
        val webDavAccounts by viewModel.webDavAccounts.collectWhenActive(isActiveOnTop)
        val searchQuery by viewModel.searchQuery.collectWhenActive(isActiveOnTop)
        val sortOption by viewModel.sortOption.collectWhenActive(isActiveOnTop)
        val currentSongState = viewModel.currentSong.collectWhenActive(isActiveOnTop)
        val isPlayingState = viewModel.isPlaying.collectWhenActive(isActiveOnTop)

        val processedState = rememberProcessedLibraryData(
            isActiveOnTop = isActiveOnTop,
            isPlaylistsTabSelected = selectedTabIndex == TAB_PLAYLISTS,
            allSongs = allSongs,
            albums = albums,
            artists = artists,
            genres = genres,
            yearGroups = yearGroups,
            folders = folders,
            playlists = playlists,
            searchQuery = searchQuery,
            sortOption = sortOption,
            albumSortMode = albumSortMode,
            artistSortMode = artistSortMode,
            genreSortMode = genreSortMode,
            yearSortMode = yearSortMode,
            folderSortMode = folderSortMode,
            playlistSortMode = playlistSortMode,
        )
        val processedData = processedState.data
        val debouncedSearchQuery = processedState.debouncedSearchQuery

        var lastScrollResetQuery by rememberSaveable { mutableStateOf(debouncedSearchQuery) }
        LaunchedEffect(debouncedSearchQuery) {
            if (debouncedSearchQuery == lastScrollResetQuery) return@LaunchedEffect
            lastScrollResetQuery = debouncedSearchQuery
            songsListState.scrollToItem(0)
            songsGridState.scrollToItem(0)
            albumsGridState.scrollToItem(0)
            artistsListState.scrollToItem(0)
            genresGridState.scrollToItem(0)
            yearsGridState.scrollToItem(0)
            foldersListState.scrollToItem(0)
            playlistsListState.scrollToItem(0)
        }

        val sortedSongs = processedData.sortedSongs
        val filteredAlbums = processedData.filteredAlbums
        val filteredArtists = processedData.filteredArtists
        val filteredGenres = processedData.filteredGenres
        val filteredYears = processedData.filteredYears
        val filteredFolders = processedData.filteredFolders
        val filteredPlaylists = processedData.filteredPlaylists

        val storageVolumesState = rememberStorageVolumesState(
            songs = allSongs,
            folders = folders,
            isActiveOnTop = isActiveOnTop,
        )
        val filesCount = storageVolumesState.volumes.size + webDavAccounts.size

        val tab0 = stringResource(R.string.tab_songs_count, sortedSongs.size)
        val tab1 = stringResource(R.string.tab_albums_count, filteredAlbums.size)
        val tab2 = stringResource(R.string.tab_artists_count, filteredArtists.size)
        val tab3 = stringResource(R.string.tab_genres_count, filteredGenres.size)
        val tab4 = stringResource(R.string.tab_years_count, filteredYears.size)
        val tab5 = stringResource(R.string.tab_folders_count, filteredFolders.size)
        val tab6 = if (storageVolumesState.hasLoaded) {
            stringResource(R.string.tab_files_count, filesCount)
        } else {
            stringResource(R.string.tab_files)
        }
        val tab7 = stringResource(
            R.string.tab_playlists_count,
            if (isSearchActive) filteredPlaylists.size else playlistsCount,
        )
        val tabs = remember(tab0, tab1, tab2, tab3, tab4, tab5, tab6, tab7) {
            listOf(tab0, tab1, tab2, tab3, tab4, tab5, tab6, tab7)
        }

        val searchFocusRequester = remember { FocusRequester() }
        val searchBackState = rememberPredictiveBackState()
        PredictiveBackEffect(
            enabled = isSearchActive && isActiveOnTop,
            state = searchBackState,
            onBack = {
                isSearchActive = false
                viewModel.updateSearchQuery("")
            },
        )
        LaunchedEffect(isSearchActive) {
            if (isSearchActive) {
                searchBackState.reset()
                delay(SEARCH_IME_FOCUS_DELAY_MS)
                try {
                    searchFocusRequester.requestFocus()
                } catch (e: Exception) {
                    PDLog.d(PDLog.UI, "SEARCH_FOCUS_ERR") { "err=${e.message}" }
                }
            } else {
                delay(120L)
                searchBackState.reset()
            }
        }

        val layout = rememberAdaptiveLayoutInfo()
        val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
        val sectionGap = if (layout.isLandscape) 10.dp else 14.dp
        val listActionBuffer = if (layout.isLandscape) 4.dp else 8.dp
        val headerHeight = if (layout.isLandscape) 48.dp else 54.dp

        Column(
            modifier = modifier
                .fillMaxSize()
                .windowInsetsPadding(paneTopInsets()),
        ) {
            Spacer(modifier = Modifier.height(if (layout.isLandscape) 4.dp else 8.dp))
            LibrarySearchHeaderMorph(
                layout = layout,
                headerHeight = headerHeight,
                animationsEnabled = animationsEnabled,
                isSearchActive = isSearchActive,
                searchQuery = searchQuery,
                searchFocusRequester = searchFocusRequester,
                searchBackState = searchBackState,
                tabs = tabs,
                selectedTabIndex = selectedTabIndex,
                onSelectTab = selectTab,
                landscapeInlineTabsRowState = landscapeInlineTabsRowState,
                isScanning = isScanning,
                isDspActive = isDspActive,
                isGridView = isGridView,
                onRescan = { viewModel.loadMusic(forceRescan = true) },
                onNavigateToAudioDsp = onNavigateToAudioDsp,
                onToggleGridView = { viewModel.setLibraryGridView(!isGridView) },
                onStartSearch = { isSearchActive = true },
                onCloseSearch = {
                    isSearchActive = false
                    viewModel.updateSearchQuery("")
                },
                onSearchQueryChange = { viewModel.updateSearchQuery(it) },
                onNavigateToSettings = onNavigateToSettings,
            )

            if (!layout.isLandscape || isSearchActive) {
                Spacer(modifier = Modifier.height(sectionGap))
                LibraryTabsRow(
                    tabs = tabs,
                    selectedTabIndex = selectedTabIndex,
                    onSelectTab = selectTab,
                    contentPadding = paneContentPadding(baseHorizontal = layout.horizontalPadding),
                    listState = tabsRowListState,
                )
            }

            Spacer(modifier = Modifier.height(sectionGap))

            LibraryScanningBanner(
                isScanning = isScanning,
                scanState = scanState,
                animationsEnabled = animationsEnabled,
                layout = layout,
                sectionGap = sectionGap,
            )

            val baseBottomPadding = LocalBottomContentPadding.current
            val imeInsets = WindowInsets.ime
            val searchImeInsets = remember(imeInsets, baseBottomPadding) {
                imeInsets.exclude(
                    WindowInsets(bottom = (baseBottomPadding - SEARCH_IME_BOTTOM_PADDING).coerceAtLeast(0.dp)),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (isSearchActive) Modifier.windowInsetsPadding(searchImeInsets) else Modifier)
                    .graphicsLayer { clip = true },
            ) {
                LibraryPrimaryTabsContent(
                    visitedTabMask = visitedTabMask,
                    selectedTabIndex = selectedTabIndex,
                    sectionGap = sectionGap,
                    listActionBuffer = listActionBuffer,
                    animationsEnabled = animationsEnabled,
                    viewModel = viewModel,
                    isGridView = isGridView,
                    sortOption = sortOption,
                    sortedSongs = sortedSongs,
                    songsDurationMs = processedData.songsDurationMs,
                    songQualityBadges = processedData.songQualityBadges,
                    currentSongState = currentSongState,
                    isPlayingState = isPlayingState,
                    songsListState = songsListState,
                    songsGridState = songsGridState,
                    onSongMoreClick = { selectedSongForAction = it },
                    albumSortMode = albumSortMode,
                    onAlbumSortModeChange = { albumSortMode = it },
                    filteredAlbums = filteredAlbums,
                    albumQualityBadges = processedData.albumQualityBadges,
                    albumsGridState = albumsGridState,
                    onAlbumClick = onAlbumClick,
                    artistSortMode = artistSortMode,
                    onArtistSortModeChange = { artistSortMode = it },
                    filteredArtists = filteredArtists,
                    artistsListState = artistsListState,
                    onArtistClick = onArtistClick,
                )

                LibrarySecondaryTabsContent(
                    visitedTabMask = visitedTabMask,
                    selectedTabIndex = selectedTabIndex,
                    sectionGap = sectionGap,
                    isActiveOnTop = isActiveOnTop,
                    debouncedSearchQuery = debouncedSearchQuery,
                    viewModel = viewModel,
                    allSongs = allSongs,
                    albums = albums,
                    artists = artists,
                    folders = folders,
                    currentSongState = currentSongState,
                    isPlayingState = isPlayingState,
                    storageVolumesState = storageVolumesState,
                    genreSortMode = genreSortMode,
                    onGenreSortModeChange = { genreSortMode = it },
                    filteredGenres = filteredGenres,
                    genresGridState = genresGridState,
                    onGenreClick = onGenreClick,
                    yearSortMode = yearSortMode,
                    onYearSortModeChange = { yearSortMode = it },
                    filteredYears = filteredYears,
                    yearsGridState = yearsGridState,
                    onYearClick = onYearClick,
                    folderSortMode = folderSortMode,
                    onFolderSortModeChange = { folderSortMode = it },
                    filteredFolders = filteredFolders,
                    foldersListState = foldersListState,
                    onFolderClick = onFolderClick,
                    onAlbumClick = onAlbumClick,
                    onArtistClick = onArtistClick,
                    onSongMoreClick = { selectedSongForAction = it },
                    onNavigateToCloudSettings = onNavigateToCloudSettings,
                    playlistSortMode = playlistSortMode,
                    onPlaylistSortModeChange = { playlistSortMode = it },
                    filteredPlaylists = filteredPlaylists,
                    playlistsListState = playlistsListState,
                    onPlaylistClick = onPlaylistClick,
                )
            }
        }

        selectedSongForAction?.let { actionSong ->
            SongActionBottomSheet(
                song = actionSong,
                viewModel = viewModel,
                onDismissRequest = { selectedSongForAction = null },
                onNavigateToAlbum = { albumId -> albums.find { it.id == albumId }?.let { onAlbumClick(it) } },
                onNavigateToArtist = { artistName ->
                    val target = artistName.trim()
                    val matched = artists.find { it.name == target }
                        ?: if (isUnknownArtistName(target)) artists.find { isUnknownArtistName(it.name) } else null
                    matched?.let { onArtistClick(it) }
                },
                onShowSongInfo = { infoDialogSong = it },
            )
        }

        infoDialogSong?.let { targetSong ->
            SongInfoDialog(song = targetSong) { infoDialogSong = null }
        }
    }
}

// ═══ Header, Search Morph & Scanning Banner ═══
@Composable
internal fun LibrarySearchHeaderMorph(
    layout: AdaptiveLayoutInfo,
    headerHeight: Dp,
    animationsEnabled: Boolean,
    isSearchActive: Boolean,
    searchQuery: String,
    searchFocusRequester: FocusRequester,
    searchBackState: PredictiveBackState,
    tabs: List<String>,
    selectedTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    landscapeInlineTabsRowState: LazyListState,
    isScanning: Boolean,
    isDspActive: Boolean,
    isGridView: Boolean,
    onRescan: () -> Unit,
    onNavigateToAudioDsp: () -> Unit,
    onToggleGridView: () -> Unit,
    onStartSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onNavigateToSettings: () -> Unit,
) {
    AnimatedContent(
        targetState = isSearchActive,
        transitionSpec = { M3Motion.searchHeaderTransform(animationsEnabled) },
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(paneHorizontalInsets())
            .heightIn(min = headerHeight),
        label = "LibrarySearchBarMorph",
    ) { searching ->
        if (!searching) {
            val iconWidth = if (layout.isLandscape) 22.dp else 24.dp
            val iconHeight = if (layout.isLandscape) 18.dp else 20.dp
            val rawIconSize = if (layout.isLandscape) 61.dp else 68.dp

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = layout.horizontalPadding + 10.dp,
                        end = layout.horizontalPadding,
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = iconWidth, height = iconHeight)
                        .clipToBounds(),
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncResourceImage(
                        resId = R.mipmap.ic_launcher_monochrome,
                        contentDescription = stringResource(R.string.app_name),
                        colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary),
                        contentScale = ContentScale.Fit,
                        maxSizeDp = rawIconSize,
                        modifier = Modifier.requiredSize(rawIconSize),
                    )
                }

                if (layout.isLandscape) {
                    LibraryTabsRow(
                        tabs = tabs,
                        selectedTabIndex = selectedTabIndex,
                        onSelectTab = onSelectTab,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        listState = landscapeInlineTabsRowState,
                        showFadingEdges = true,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 14.dp, end = 8.dp),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LibraryHeaderIconButton(
                        onClick = onRescan,
                        enabled = !isScanning,
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.home_rescan),
                    )

                    LibraryHeaderIconButton(
                        onClick = onNavigateToAudioDsp,
                        containerColor = if (isDspActive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = if (isDspActive) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = stringResource(R.string.dsp_screen_title),
                    )

                    if (selectedTabIndex == TAB_SONGS) {
                        LibraryHeaderIconButton(
                            onClick = onToggleGridView,
                            containerColor = if (isGridView) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            contentColor = if (isGridView) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                            imageVector = if (isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                            contentDescription = stringResource(R.string.library_toggle_layout),
                        )
                    }

                    LibraryHeaderIconButton(
                        onClick = onStartSearch,
                        imageVector = Icons.Default.Search,
                        contentDescription = stringResource(R.string.action_search),
                    )

                    LibraryHeaderIconButton(
                        onClick = onNavigateToSettings,
                        imageVector = Icons.Default.Settings,
                        contentDescription = stringResource(R.string.home_settings),
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = layout.horizontalPadding),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .then(if (layout.isTabletOrExpanded) Modifier.widthIn(max = layout.maxListContentWidth) else Modifier)
                        .fillMaxWidth()
                        .heightIn(min = if (layout.isLandscape) 46.dp else 50.dp)
                        .predictiveBackInline(searchBackState),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircleBackButton(
                            onClick = onCloseSearch,
                            size = 38.dp,
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.padding(start = 2.dp),
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.library_search_hint),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val currentSearchQuery by rememberUpdatedState(searchQuery)
                            val currentOnSearchQueryChange by rememberUpdatedState(onSearchQueryChange)
                            val searchFieldState = rememberTextFieldState(initialText = searchQuery)
                            LaunchedEffect(searchQuery) {
                                if (searchFieldState.text.toString() != searchQuery) {
                                    searchFieldState.setTextAndPlaceCursorAtEnd(searchQuery)
                                }
                            }
                            LaunchedEffect(searchFieldState) {
                                snapshotFlow { searchFieldState.text.toString() }
                                    .collect { value ->
                                        if (value != currentSearchQuery) {
                                            currentOnSearchQueryChange(value)
                                        }
                                    }
                            }
                            BasicTextField(
                                state = searchFieldState,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(searchFocusRequester),
                            )
                        }

                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchQueryChange("") }) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = stringResource(R.string.action_clear),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryScanningBanner(
    isScanning: Boolean,
    scanState: LibraryScanState,
    animationsEnabled: Boolean,
    layout: AdaptiveLayoutInfo,
    sectionGap: Dp,
) {
    AnimatedVisibility(
        visible = isScanning,
        enter = M3Motion.expandableEnter(animationsEnabled),
        exit = M3Motion.expandableExit(animationsEnabled),
    ) {
        val scanningLabel = when (val state = scanState) {
            is LibraryScanState.Scanning -> when {
                state.totalCount > 0 && state.currentFolder.isNotBlank() -> stringResource(
                    R.string.settings_rescan_progress_folder,
                    state.scannedCount,
                    state.totalCount,
                    state.currentFolder,
                )
                state.totalCount > 0 -> pluralStringResource(
                    R.plurals.settings_rescan_progress,
                    state.totalCount,
                    state.scannedCount,
                    state.totalCount,
                )
                else -> stringResource(R.string.home_scanning)
            }
            else -> stringResource(R.string.home_scanning)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(paneHorizontalInsets())
                .padding(horizontal = layout.horizontalPadding)
                .padding(bottom = sectionGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            ExpressiveLoadingIndicator(modifier = Modifier.size(26.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = scanningLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
