/**
 * MusicLibraryScreen — Main library shell, search bar, sort menus, and tab pager host.
 *
 * @see MainScreen
 * @see LibraryActionBar
 */
package com.quandot.musicplayer.feature.library.ui

// External SDK / Jetpack / third-party libraries
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.quandot.musicplayer.core.designsystem.components.AsyncResourceImage
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.audio.SongQualityBadge
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.CreatePlaylistDialog
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.core.designsystem.components.SongActionBottomSheet
import com.quandot.musicplayer.core.designsystem.components.SongInfoDialog
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.isUnknownGenreName

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.*
import com.quandot.musicplayer.core.designsystem.theme.FreezeMaterialThemeWhenInactive
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.paneTopInsets
import com.quandot.musicplayer.core.designsystem.theme.predictiveBackInline
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberPredictiveBackState
import com.quandot.musicplayer.feature.library.domain.localizedLabel
import com.quandot.musicplayer.feature.library.ui.components.LibraryActionBar
import com.quandot.musicplayer.feature.library.ui.components.LibraryHeaderIconButton
import com.quandot.musicplayer.feature.library.ui.components.LibraryTabsRow
import com.quandot.musicplayer.feature.library.ui.components.MusicFoldersListView
import com.quandot.musicplayer.feature.library.ui.components.SortMenuItems



// ═══ Constants ═══
private const val TAB_SONGS = 0
private const val TAB_ALBUMS = 1
private const val TAB_ARTISTS = 2
private const val TAB_GENRES = 3
private const val TAB_YEARS = 4
private const val TAB_FOLDERS = 5
private const val TAB_FILES = 6
private const val TAB_PLAYLISTS = 7

private const val DEFAULT_QUEUE_SOURCE = "Mặc định"
internal const val DEFAULT_INDEX_BUBBLE = "#"

private const val SEARCH_IME_FOCUS_DELAY_MS = 160L
private const val SEARCH_DEBOUNCE_MS = 80L
private const val SONGS_CROSSFADE_DURATION_MS = 100

/**
 * Keeps a tab's Compose subtree alive in memory so switching tabs is instantaneous and preserves
 * lazy list states and fast-scroller index caches, while skipping measurement, placement, and
 * drawing completely via `Modifier.layout` when hidden so off-screen tabs cost 0ms in
 * `measureAndLayout`.
 */
@OptIn(ExperimentalComposeUiApi::class)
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
            .semantics { if (!visible) invisibleToUser() }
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
            .fillMaxSize()
    ) {
        val isSlotActive = parentVisible && visible
        CompositionLocalProvider(LocalScreenVisible provides isSlotActive) {
            FreezeMaterialThemeWhenInactive(active = isSlotActive) {
                content()
            }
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
    onAlbumClick: (Album) -> Unit = {},
    onArtistClick: (Artist) -> Unit = {},
    onFolderClick: (Folder) -> Unit = {},
    onGenreClick: (Genre) -> Unit = {},
    onYearClick: (YearGroup) -> Unit = {},
    onPlaylistClick: (Playlist) -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onNavigateToCloudSettings: () -> Unit = onNavigateToSettings,
    isActiveOnTop: Boolean = true,
    modifier: Modifier = Modifier
) {
    ProvideNoRipple {
    var selectedTabIndex by rememberSaveable {
        mutableIntStateOf(TAB_SONGS)
    }
    // Bitmask of lazily-mounted library tabs so cold launch only composes the active tab
    var visitedTabMask by rememberSaveable { mutableIntStateOf(1 shl selectedTabIndex) }
    val selectTab = remember {
        { tab: Int ->
            selectedTabIndex = tab
            visitedTabMask = visitedTabMask or (1 shl tab)
        }
    }
    val isGridView by viewModel.isLibraryGridView.collectWhenActive(isActiveOnTop)
    val isScanning by viewModel.isScanning.collectWhenActive(isActiveOnTop)
    val scanState by viewModel.scanState.collectWhenActive(isActiveOnTop)
    var isSearchActive by rememberSaveable { mutableStateOf(false) }
    var selectedSongForAction by remember { mutableStateOf<Song?>(null) }
    var infoDialogSong by remember { mutableStateOf<Song?>(null) }

    var albumSortMode by rememberSaveable { mutableStateOf(AlbumListSortMode.TITLE_AZ) }
    var artistSortMode by rememberSaveable { mutableStateOf(ArtistSortMode.NAME_AZ) }
    var genreSortMode by rememberSaveable { mutableStateOf(GenreSortMode.NAME_AZ) }
    var yearSortMode by rememberSaveable { mutableStateOf(YearSortMode.YEAR_DESC) }
    var folderSortMode by rememberSaveable { mutableStateOf(FolderSortMode.NAME_AZ) }
    var playlistSortMode by rememberSaveable { mutableStateOf(PlaylistSortMode.DATE_CREATED_DESC) }

    // Hoist scroll states so switching tabs preserves scroll offsets
    val tabsRowListState = rememberSaveable(saver = LazyListState.Saver) {
        LazyListState()
    }
    // Separate list state for landscape inline header tabs so AnimatedContent's 80ms search morph
    // never attaches two LazyRows to the same LazyListState concurrently.
    val landscapeInlineTabsRowState = remember {
        LazyListState(
            firstVisibleItemIndex = tabsRowListState.firstVisibleItemIndex,
            firstVisibleItemScrollOffset = tabsRowListState.firstVisibleItemScrollOffset
        )
    }
    LaunchedEffect(isSearchActive) {
        if (isSearchActive) {
            tabsRowListState.scrollToItem(
                landscapeInlineTabsRowState.firstVisibleItemIndex,
                landscapeInlineTabsRowState.firstVisibleItemScrollOffset
            )
        } else {
            landscapeInlineTabsRowState.scrollToItem(
                tabsRowListState.firstVisibleItemIndex,
                tabsRowListState.firstVisibleItemScrollOffset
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
    val playlists by viewModel.playlists.collectWhenActive(isActiveOnTop)
    val webDavAccounts by viewModel.webDavAccounts.collectWhenActive(isActiveOnTop)
    val searchQuery by viewModel.searchQuery.collectWhenActive(isActiveOnTop)
    val sortOption by viewModel.sortOption.collectWhenActive(isActiveOnTop)
    val currentSongState = viewModel.currentSong.collectWhenActive(isActiveOnTop)
    val isPlayingState = viewModel.isPlaying.collectWhenActive(isActiveOnTop)

    val unknownAlbumLabel = stringResource(R.string.unknown_album)
    val unknownArtistLabel = stringResource(R.string.unknown_artist)
    val unknownGenreLabel = stringResource(R.string.unknown_genre)
    val unknownYearLabel = stringResource(R.string.year_unknown)
    val favoritesPlaylistLabel = stringResource(R.string.favorites_playlist_name)
    val historyPlaylistLabel = stringResource(R.string.history_playlist_name)

    // Debounce non-empty search input and run unified filtering + sorting on backgroundWorker
    var debouncedSearchQuery by remember { mutableStateOf(searchQuery) }
    LaunchedEffect(searchQuery) {
        if (searchQuery.isBlank()) {
            debouncedSearchQuery = ""
        } else {
            delay(SEARCH_DEBOUNCE_MS)
            debouncedSearchQuery = searchQuery
        }
    }

    val filterCache = remember { LibraryFilterCache() }
    var processedData by remember {
        mutableStateOf(
            if (searchQuery.isBlank()) {
                LibraryProcessedData(
                    filteredSongs = allSongs,
                    sortedSongs = if (sortOption == SortOption.TITLE_AZ) allSongs else emptyList(),
                    filteredAlbums = albums,
                    filteredArtists = artists,
                    filteredGenres = genres,
                    filteredYears = yearGroups,
                    filteredFolders = folders,
                    filteredPlaylists = playlists,
                    songsDurationMs = 0L
                )
            } else {
                LibraryProcessedData()
            }
        )
    }

    val isPlaylistsTabSelected = selectedTabIndex == TAB_PLAYLISTS
    LaunchedEffect(
        isActiveOnTop,
        isPlaylistsTabSelected,
        allSongs,
        albums,
        artists,
        genres,
        yearGroups,
        folders,
        playlists,
        debouncedSearchQuery,
        sortOption,
        albumSortMode,
        artistSortMode,
        genreSortMode,
        yearSortMode,
        folderSortMode,
        playlistSortMode,
        unknownAlbumLabel,
        unknownArtistLabel,
        unknownGenreLabel,
        unknownYearLabel,
        favoritesPlaylistLabel,
        historyPlaylistLabel
    ) {
        if (!isActiveOnTop) return@LaunchedEffect
        val query = debouncedSearchQuery
        val isBlankQuery = query.isBlank()

        val songsDirty = filterCache.needsSongs(allSongs, query, sortOption)
        val albumsDirty = filterCache.needsAlbums(albums, query, albumSortMode, unknownAlbumLabel, unknownArtistLabel)
        val albumBadgesDirty = filterCache.needsAlbumQualityBadges(allSongs)
        val artistsDirty = filterCache.needsArtists(artists, query, artistSortMode, unknownArtistLabel)
        val genresDirty = filterCache.needsGenres(genres, query, genreSortMode, unknownGenreLabel)
        val yearsDirty = filterCache.needsYears(yearGroups, query, yearSortMode, unknownYearLabel)
        val foldersDirty = filterCache.needsFolders(folders, query, folderSortMode)
        val playlistsDirty = filterCache.needsPlaylists(
            playlists, query, playlistSortMode, favoritesPlaylistLabel, historyPlaylistLabel
        )

        val anyNonPlaylistDirty = songsDirty || albumsDirty || albumBadgesDirty || artistsDirty ||
            genresDirty || yearsDirty || foldersDirty
        // Defer playlist-only count updates (e.g., History increment 300ms after track switch) while viewing other tabs
        if (!anyNonPlaylistDirty && (!playlistsDirty || (!isPlaylistsTabSelected && isBlankQuery))) {
            return@LaunchedEffect
        }

        val updated = withContext(AppDispatchers.backgroundWorker) {
            PerfTrace.section("PD:UI:FilterSortLibrary") {
                coroutineScope {
                    val songsDeferred = if (songsDirty) {
                        async { computeSongsProjection(allSongs, query, isBlankQuery, sortOption) }
                    } else null

                    val albumsDeferred = if (albumsDirty) {
                        async {
                            computeAlbumsProjection(
                                albums, query, isBlankQuery, albumSortMode, unknownAlbumLabel, unknownArtistLabel
                            )
                        }
                    } else null

                    val albumBadgesDeferred = if (albumBadgesDirty) {
                        async { AudioSpecsHelper.resolveUniformAlbumQualityBadges(allSongs) }
                    } else null

                    val collectionsDeferred = if (artistsDirty || genresDirty || yearsDirty || foldersDirty || playlistsDirty) {
                        async {
                            val nextArtists = if (artistsDirty) {
                                computeArtistsProjection(artists, query, isBlankQuery, artistSortMode, unknownArtistLabel)
                            } else filterCache.lastArtistsResult

                            val nextGenres = if (genresDirty) {
                                computeGenresProjection(genres, query, isBlankQuery, genreSortMode, unknownGenreLabel)
                            } else filterCache.lastGenresResult

                            val nextYears = if (yearsDirty) {
                                computeYearsProjection(yearGroups, query, isBlankQuery, yearSortMode, unknownYearLabel)
                            } else filterCache.lastYearsResult

                            val nextFolders = if (foldersDirty) {
                                computeFoldersProjection(folders, query, isBlankQuery, folderSortMode)
                            } else filterCache.lastFoldersResult

                            val nextPlaylists = if (playlistsDirty) {
                                computePlaylistsProjection(
                                    playlists,
                                    query,
                                    isBlankQuery,
                                    playlistSortMode,
                                    favoritesPlaylistLabel,
                                    historyPlaylistLabel,
                                )
                            } else filterCache.lastPlaylistsResult

                            listOf(nextArtists, nextGenres, nextYears, nextFolders, nextPlaylists)
                        }
                    } else null

                    val songRes = songsDeferred?.await()
                    val albumRes = albumsDeferred?.await()
                    val albumBadgesRes = albumBadgesDeferred?.await()
                    val collRes = collectionsDeferred?.await()

                    val finalFilteredSongs = songRes?.first ?: filterCache.lastFilteredSongsResult
                    val finalSortedSongs = songRes?.second ?: filterCache.lastSortedSongsResult
                    val finalDurationMs = songRes?.third ?: filterCache.lastDurationMs
                    val finalAlbums = albumRes ?: filterCache.lastAlbumsResult
                    val finalAlbumQualityBadges = albumBadgesRes ?: filterCache.lastAlbumQualityBadgesResult
                    @Suppress("UNCHECKED_CAST")
                    val finalArtists = (collRes?.get(0) as? List<Artist>) ?: filterCache.lastArtistsResult
                    @Suppress("UNCHECKED_CAST")
                    val finalGenres = (collRes?.get(1) as? List<Genre>) ?: filterCache.lastGenresResult
                    @Suppress("UNCHECKED_CAST")
                    val finalYears = (collRes?.get(2) as? List<YearGroup>) ?: filterCache.lastYearsResult
                    @Suppress("UNCHECKED_CAST")
                    val finalFolders = (collRes?.get(3) as? List<Folder>) ?: filterCache.lastFoldersResult
                    @Suppress("UNCHECKED_CAST")
                    val finalPlaylists = (collRes?.get(4) as? List<Playlist>) ?: filterCache.lastPlaylistsResult

                    LibraryProcessedData(
                        filteredSongs = finalFilteredSongs,
                        sortedSongs = finalSortedSongs,
                        filteredAlbums = finalAlbums,
                        albumQualityBadges = finalAlbumQualityBadges,
                        filteredArtists = finalArtists,
                        filteredGenres = finalGenres,
                        filteredYears = finalYears,
                        filteredFolders = finalFolders,
                        filteredPlaylists = finalPlaylists,
                        songsDurationMs = finalDurationMs
                    )
                }
            }
        }

        filterCache.commitSongs(allSongs, query, sortOption, updated.filteredSongs, updated.sortedSongs, updated.songsDurationMs)
        filterCache.commitAlbums(albums, query, albumSortMode, unknownAlbumLabel, unknownArtistLabel, updated.filteredAlbums)
        filterCache.commitAlbumQualityBadges(allSongs, updated.albumQualityBadges)
        filterCache.commitArtists(artists, query, artistSortMode, unknownArtistLabel, updated.filteredArtists)
        filterCache.commitGenres(genres, query, genreSortMode, unknownGenreLabel, updated.filteredGenres)
        filterCache.commitYears(yearGroups, query, yearSortMode, unknownYearLabel, updated.filteredYears)
        filterCache.commitFolders(folders, query, folderSortMode, updated.filteredFolders)
        filterCache.commitPlaylists(
            playlists, query, playlistSortMode, favoritesPlaylistLabel, historyPlaylistLabel, updated.filteredPlaylists
        )
        processedData = updated
    }

    val sortedSongs = processedData.sortedSongs
    val songsDurationMs = processedData.songsDurationMs
    val filteredAlbums = processedData.filteredAlbums
    val albumQualityBadges = processedData.albumQualityBadges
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
    val tab7 = stringResource(R.string.tab_playlists_count, filteredPlaylists.size)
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
        }
    )
    LaunchedEffect(isSearchActive) {
        if (isSearchActive) {
            searchBackState.reset()
            // Defer IME focus slightly so the pill morph completes on GPU before keyboard resize begins
            delay(SEARCH_IME_FOCUS_DELAY_MS)
            try {
                searchFocusRequester.requestFocus()
            } catch (_: Throwable) {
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
            .windowInsetsPadding(paneTopInsets())
    ) {
        // Fixed-height header/search morph prevents vertical list relayout jitter
        Spacer(modifier = Modifier.height(if (layout.isLandscape) 4.dp else 8.dp))
        AnimatedContent(
            targetState = isSearchActive,
            transitionSpec = { M3Motion.searchHeaderTransform(animationsEnabled) },
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(paneHorizontalInsets())
                .heightIn(min = headerHeight),
            label = "LibrarySearchBarMorph"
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
                            end = layout.horizontalPadding
                        ),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = iconWidth, height = iconHeight)
                            .clipToBounds(),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncResourceImage(
                            resId = R.mipmap.ic_launcher_monochrome,
                            contentDescription = stringResource(R.string.app_name),
                            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.requiredSize(rawIconSize)
                        )
                    }

                    if (layout.isLandscape) {
                        LibraryTabsRow(
                            tabs = tabs,
                            selectedTabIndex = selectedTabIndex,
                            onSelectTab = selectTab,
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            listState = landscapeInlineTabsRowState,
                            showFadingEdges = true,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 14.dp, end = 8.dp)
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LibraryHeaderIconButton(
                            onClick = { viewModel.loadMusic(forceRescan = true) },
                            enabled = !isScanning,
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.home_rescan)
                        )

                        if (selectedTabIndex == TAB_SONGS) {
                            LibraryHeaderIconButton(
                                onClick = { viewModel.setLibraryGridView(!isGridView) },
                                containerColor = if (isGridView) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = if (isGridView) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                                imageVector = if (isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                                contentDescription = stringResource(R.string.library_toggle_layout)
                            )
                        }

                        LibraryHeaderIconButton(
                            onClick = { isSearchActive = true },
                            imageVector = Icons.Default.Search,
                            contentDescription = stringResource(R.string.action_search)
                        )

                        LibraryHeaderIconButton(
                            onClick = onNavigateToSettings,
                            imageVector = Icons.Default.Settings,
                            contentDescription = stringResource(R.string.home_settings)
                        )
                    }
                }

            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = layout.horizontalPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .then(
                                if (layout.isTabletOrExpanded) Modifier.widthIn(max = layout.maxListContentWidth)
                                else Modifier
                            )
                            .fillMaxWidth()
                            .heightIn(min = if (layout.isLandscape) 46.dp else 50.dp)
                            .predictiveBackInline(searchBackState)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircleBackButton(
                                onClick = {
                                    isSearchActive = false
                                    viewModel.updateSearchQuery("")
                                },
                                size = 38.dp,
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.padding(start = 2.dp)
                            )

                            Spacer(modifier = Modifier.width(8.dp))

                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.library_search_hint),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { viewModel.updateSearchQuery(it) },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                                        color = MaterialTheme.colorScheme.onSurface
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(searchFocusRequester)
                                )
                            }

                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { viewModel.updateSearchQuery("") }) {
                                    Icon(
                                        imageVector = Icons.Default.Clear,
                                        contentDescription = stringResource(R.string.action_clear),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!layout.isLandscape || isSearchActive) {
            Spacer(modifier = Modifier.height(sectionGap))

            LibraryTabsRow(
                tabs = tabs,
                selectedTabIndex = selectedTabIndex,
                onSelectTab = selectTab,
                contentPadding = paneContentPadding(
                    baseHorizontal = layout.horizontalPadding
                ),
                listState = tabsRowListState
            )
        }

        Spacer(modifier = Modifier.height(sectionGap))

        AnimatedVisibility(
            visible = isScanning,
            enter = if (animationsEnabled) {
                M3Motion.simpleFadeIn(140) + expandVertically(M3Motion.snappySpring())
            } else {
                EnterTransition.None
            },
            exit = if (animationsEnabled) {
                M3Motion.simpleFadeOut(100) + shrinkVertically(M3Motion.snappySpring())
            } else {
                ExitTransition.None
            }
        ) {
            val scanningLabel = when (val state = scanState) {
                is LibraryScanState.Scanning -> when {
                    state.totalCount > 0 && state.currentFolder.isNotBlank() -> stringResource(
                        R.string.settings_rescan_progress_folder,
                        state.scannedCount,
                        state.totalCount,
                        state.currentFolder
                    )
                    state.totalCount > 0 -> pluralStringResource(
                        R.plurals.settings_rescan_progress,
                        state.totalCount,
                        state.scannedCount,
                        state.totalCount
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
                horizontalArrangement = Arrangement.Center
            ) {
                ExpressiveLoadingIndicator(modifier = Modifier.size(26.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = scanningLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Add conditional IME clearance while searching so bottom results remain scrollable above the keyboard
        val baseBottomPadding = LocalBottomContentPadding.current
        val effectiveBottomPadding = baseBottomPadding

        // Lazily mount each tab on first visit and keep visited tabs alive for zero-latency switching
        CompositionLocalProvider(LocalBottomContentPadding provides effectiveBottomPadding) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isSearchActive) Modifier.imePadding() else Modifier)
                .graphicsLayer { clip = true }
        ) {
            if ((visitedTabMask and (1 shl TAB_SONGS)) != 0 || selectedTabIndex == TAB_SONGS) {
            KeepAliveSlot(visible = selectedTabIndex == TAB_SONGS) {
                val songsBubbleProvider: ((Int) -> String)? = remember(sortOption, sortedSongs) {
                    when (sortOption) {
                        SortOption.TITLE_AZ, SortOption.TITLE_ZA -> {
                            { idx -> sortedSongs.getOrNull(idx)?.indexLetter ?: DEFAULT_INDEX_BUBBLE }
                        }
                        SortOption.ARTIST -> {
                            { idx ->
                                sortedSongs.getOrNull(idx)?.artist
                                    ?.takeUnless(::isUnknownArtistName)
                                    ?.let(::computeIndexLetter)
                                    .orEmpty()
                            }
                        }
                        SortOption.ALBUM -> {
                            { idx ->
                                sortedSongs.getOrNull(idx)?.album
                                    ?.takeUnless(::isUnknownAlbumName)
                                    ?.let(::computeIndexLetter)
                                    .orEmpty()
                            }
                        }
                        SortOption.YEAR -> {
                            { idx ->
                                sortedSongs.getOrNull(idx)?.year?.takeIf { it > 0 }?.toString().orEmpty()
                            }
                        }
                        SortOption.DATE_ADDED, SortOption.DURATION -> null
                    }
                }
                val currentSortedSongs by rememberUpdatedState(sortedSongs)
                val onPlayAllSongs = remember(viewModel) {
                    { viewModel.playAll(currentSortedSongs, sourceName = DEFAULT_QUEUE_SOURCE) }
                }
                val onShuffleAllSongs = remember(viewModel) {
                    { viewModel.shuffleAll(currentSortedSongs, sourceName = DEFAULT_QUEUE_SOURCE) }
                }
                val onSongClick = remember(viewModel) {
                    { song: Song -> viewModel.playSong(song, currentSortedSongs, sourceName = DEFAULT_QUEUE_SOURCE) }
                }
                val onSongMoreClick = remember { { song: Song -> selectedSongForAction = song } }

                Column(modifier = Modifier.fillMaxSize()) {
                    LibraryActionBar(
                        onPlayAll = onPlayAllSongs,
                        onShuffleAll = onShuffleAllSongs,
                        isPlayEnabled = sortedSongs.isNotEmpty(),
                        isSortActive = sortOption != SortOption.TITLE_AZ,
                        summaryText = localizedTotalDuration(songsDurationMs),
                        verticalPadding = 0.dp,
                        sortMenuContent = { closeMenu ->
                            SortMenuItems(
                                headerTitle = stringResource(R.string.sort_songs_header),
                                options = SortOption.entries,
                                currentOption = sortOption,
                                labelFor = { it.localizedLabel() },
                                onSelectOption = {
                                    viewModel.updateSortOption(it)
                                    closeMenu()
                                }
                            )
                        }
                    )

                    val gridAlphaState = animateFloatAsState(
                        targetValue = if (isGridView) 1f else 0f,
                        animationSpec = M3Motion.effectTween(
                            durationMillis = SONGS_CROSSFADE_DURATION_MS,
                            easing = M3Motion.Standard,
                            enabled = animationsEnabled
                        ),
                        label = "SongsGridAlpha"
                    )
                    val showList by remember(isGridView, gridAlphaState) {
                        derivedStateOf { !isGridView || (1f - gridAlphaState.value) > 0.001f }
                    }
                    val showGrid by remember(isGridView, gridAlphaState) {
                        derivedStateOf { isGridView || gridAlphaState.value > 0.001f }
                    }
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (showList) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .zIndex(if (!isGridView) 1f else 0f)
                                    .graphicsLayer { alpha = 1f - gridAlphaState.value }
                            ) {
                                Spacer(modifier = Modifier.height(listActionBuffer))
                                SongsListView(
                                    songs = sortedSongs,
                                    onSongClick = onSongClick,
                                    onSongMoreClick = onSongMoreClick,
                                    currentSongState = currentSongState,
                                    isPlayingState = isPlayingState,
                                    listState = songsListState,
                                    getBubbleText = songsBubbleProvider
                                )
                            }
                        }
                        if (showGrid) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .zIndex(if (isGridView) 1f else 0f)
                                    .graphicsLayer { alpha = gridAlphaState.value }
                            ) {
                                Spacer(modifier = Modifier.height(sectionGap))
                                SongsGridView(
                                    songs = sortedSongs,
                                    onSongClick = onSongClick,
                                    onSongMoreClick = onSongMoreClick,
                                    currentSongState = currentSongState,
                                    isPlayingState = isPlayingState,
                                    gridState = songsGridState,
                                    getBubbleText = songsBubbleProvider
                                )
                            }
                        }
                    }
                }
            }
            }

            if ((visitedTabMask and (1 shl TAB_ALBUMS)) != 0 || selectedTabIndex == TAB_ALBUMS) {
            KeepAliveSlot(visible = selectedTabIndex == TAB_ALBUMS) {
                val albumsBubbleProvider: ((Int) -> String)? = remember(albumSortMode, filteredAlbums) {
                    when (albumSortMode) {
                        AlbumListSortMode.TITLE_AZ, AlbumListSortMode.TITLE_ZA -> {
                            { idx -> filteredAlbums.getOrNull(idx)?.indexLetter.orEmpty() }
                        }
                        AlbumListSortMode.ARTIST -> {
                            { idx ->
                                filteredAlbums.getOrNull(idx)?.artist
                                    ?.takeUnless(::isUnknownArtistName)
                                    ?.let(::computeIndexLetter)
                                    .orEmpty()
                            }
                        }
                        AlbumListSortMode.YEAR_DESC, AlbumListSortMode.YEAR_ASC -> {
                            { idx ->
                                filteredAlbums.getOrNull(idx)?.year?.takeIf { it > 0 }?.toString().orEmpty()
                            }
                        }
                        AlbumListSortMode.SONG_COUNT_DESC -> null
                    }
                }
                Column(modifier = Modifier.fillMaxSize()) {
                    val headerTitle = stringResource(R.string.sort_albums_header)
                    LibraryActionBar(
                        onPlayAll = {},
                        onShuffleAll = {},
                        showPlaybackActions = false,
                        isSortActive = albumSortMode != AlbumListSortMode.TITLE_AZ,
                        summaryText = "",
                        verticalPadding = 0.dp,
                        sortMenuContent = { closeMenu ->
                            SortMenuItems(
                                headerTitle = headerTitle,
                                options = AlbumListSortMode.entries,
                                currentOption = albumSortMode,
                                labelFor = { it.localizedLabel() },
                                onSelectOption = {
                                    albumSortMode = it
                                    closeMenu()
                                }
                            )
                        }
                    )
                    Spacer(modifier = Modifier.height(sectionGap))
                    AlbumsGridView(
                        albums = filteredAlbums,
                        onAlbumClick = onAlbumClick,
                        albumQualityBadges = albumQualityBadges,
                        gridState = albumsGridState,
                        getBubbleText = albumsBubbleProvider
                    )
                }
            }
            }

            if ((visitedTabMask and (1 shl TAB_ARTISTS)) != 0 || selectedTabIndex == TAB_ARTISTS) {
            KeepAliveSlot(visible = selectedTabIndex == TAB_ARTISTS) {
                val artistsBubbleProvider: ((Int) -> String)? = remember(artistSortMode, filteredArtists) {
                    when (artistSortMode) {
                        ArtistSortMode.NAME_AZ, ArtistSortMode.NAME_ZA -> {
                            { idx -> filteredArtists.getOrNull(idx)?.indexLetter.orEmpty() }
                        }
                        ArtistSortMode.SONG_COUNT_DESC, ArtistSortMode.ALBUM_COUNT_DESC -> null
                    }
                }
                Column(modifier = Modifier.fillMaxSize()) {
                    val headerTitle = stringResource(R.string.sort_artists_header)
                    LibraryActionBar(
                        onPlayAll = {},
                        onShuffleAll = {},
                        showPlaybackActions = false,
                        isSortActive = artistSortMode != ArtistSortMode.NAME_AZ,
                        summaryText = "",
                        verticalPadding = 0.dp,
                        sortMenuContent = { closeMenu ->
                            SortMenuItems(
                                headerTitle = headerTitle,
                                options = ArtistSortMode.entries,
                                currentOption = artistSortMode,
                                labelFor = { it.localizedLabel() },
                                onSelectOption = {
                                    artistSortMode = it
                                    closeMenu()
                                }
                            )
                        }
                    )
                    Spacer(modifier = Modifier.height(listActionBuffer))
                    ArtistsListView(
                        artists = filteredArtists,
                        onArtistClick = onArtistClick,
                        listState = artistsListState,
                        getBubbleText = artistsBubbleProvider
                    )
                }
            }
            }

            if ((visitedTabMask and (1 shl TAB_GENRES)) != 0 || selectedTabIndex == TAB_GENRES) {
            KeepAliveSlot(visible = selectedTabIndex == TAB_GENRES) {
                val genresBubbleProvider: ((Int) -> String)? = remember(genreSortMode, filteredGenres) {
                    when (genreSortMode) {
                        GenreSortMode.NAME_AZ, GenreSortMode.NAME_ZA -> {
                            { idx -> filteredGenres.getOrNull(idx)?.indexLetter.orEmpty() }
                        }
                        GenreSortMode.SONG_COUNT_DESC, GenreSortMode.SONG_COUNT_ASC -> null
                    }
                }
                Column(modifier = Modifier.fillMaxSize()) {
                    val headerTitle = stringResource(R.string.sort_genres_header)
                    LibraryActionBar(
                        onPlayAll = {},
                        onShuffleAll = {},
                        showPlaybackActions = false,
                        isSortActive = genreSortMode != GenreSortMode.NAME_AZ,
                        summaryText = "",
                        verticalPadding = 0.dp,
                        sortMenuContent = { closeMenu ->
                            SortMenuItems(
                                headerTitle = headerTitle,
                                options = GenreSortMode.entries,
                                currentOption = genreSortMode,
                                labelFor = { it.localizedLabel() },
                                onSelectOption = {
                                    genreSortMode = it
                                    closeMenu()
                                }
                            )
                        }
                    )
                    Spacer(modifier = Modifier.height(sectionGap))
                    GenresGridView(
                        genres = filteredGenres,
                        onGenreClick = onGenreClick,
                        gridState = genresGridState,
                        getBubbleText = genresBubbleProvider
                    )
                }
            }
            }

            if ((visitedTabMask and (1 shl TAB_YEARS)) != 0 || selectedTabIndex == TAB_YEARS) {
            KeepAliveSlot(visible = selectedTabIndex == TAB_YEARS) {
                val yearsBubbleProvider: ((Int) -> String)? = remember(yearSortMode, filteredYears) {
                    when (yearSortMode) {
                        YearSortMode.YEAR_DESC, YearSortMode.YEAR_ASC -> {
                            { idx ->
                                filteredYears.getOrNull(idx)?.year?.takeIf { it > 0 }?.toString().orEmpty()
                            }
                        }
                        YearSortMode.SONG_COUNT_DESC, YearSortMode.SONG_COUNT_ASC -> null
                    }
                }
                Column(modifier = Modifier.fillMaxSize()) {
                    val headerTitle = stringResource(R.string.sort_years_header)
                    LibraryActionBar(
                        onPlayAll = {},
                        onShuffleAll = {},
                        showPlaybackActions = false,
                        isSortActive = yearSortMode != YearSortMode.YEAR_DESC,
                        summaryText = "",
                        verticalPadding = 0.dp,
                        sortMenuContent = { closeMenu ->
                            SortMenuItems(
                                headerTitle = headerTitle,
                                options = YearSortMode.entries,
                                currentOption = yearSortMode,
                                labelFor = { it.localizedLabel() },
                                onSelectOption = {
                                    yearSortMode = it
                                    closeMenu()
                                }
                            )
                        }
                    )
                    Spacer(modifier = Modifier.height(sectionGap))
                    YearsGridView(
                        years = filteredYears,
                        onYearClick = onYearClick,
                        gridState = yearsGridState,
                        getBubbleText = yearsBubbleProvider
                    )
                }
            }
            }

            if ((visitedTabMask and (1 shl TAB_FOLDERS)) != 0 || selectedTabIndex == TAB_FOLDERS) {
            KeepAliveSlot(visible = selectedTabIndex == TAB_FOLDERS) {
                val foldersBubbleProvider: ((Int) -> String)? = remember(folderSortMode, filteredFolders) {
                    when (folderSortMode) {
                        FolderSortMode.NAME_AZ, FolderSortMode.NAME_ZA -> {
                            { idx -> filteredFolders.getOrNull(idx)?.indexLetter ?: DEFAULT_INDEX_BUBBLE }
                        }
                        FolderSortMode.SONG_COUNT_DESC, FolderSortMode.PATH_AZ -> null
                    }
                }
                Column(modifier = Modifier.fillMaxSize()) {
                    val headerTitle = stringResource(R.string.sort_folders_header)
                    LibraryActionBar(
                        onPlayAll = {},
                        onShuffleAll = {},
                        showPlaybackActions = false,
                        isSortActive = folderSortMode != FolderSortMode.NAME_AZ,
                        summaryText = "",
                        verticalPadding = 0.dp,
                        sortMenuContent = { closeMenu ->
                            SortMenuItems(
                                headerTitle = headerTitle,
                                options = FolderSortMode.entries,
                                currentOption = folderSortMode,
                                labelFor = { it.localizedLabel() },
                                onSelectOption = {
                                    folderSortMode = it
                                    closeMenu()
                                }
                            )
                        }
                    )
                    Spacer(modifier = Modifier.height(sectionGap))
                    MusicFoldersListView(
                        folders = filteredFolders,
                        onFolderClick = onFolderClick,
                        listState = foldersListState,
                        getBubbleText = foldersBubbleProvider
                    )
                }
            }
            }

            if ((visitedTabMask and (1 shl TAB_FILES)) != 0 || selectedTabIndex == TAB_FILES) {
            KeepAliveSlot(visible = selectedTabIndex == TAB_FILES) {
                FoldersListView(
                    folders = folders,
                    songs = allSongs,
                    searchQuery = debouncedSearchQuery,
                    viewModel = viewModel,
                    onFolderClick = onFolderClick,
                    onSongClick = { song, folderSongs, folderName ->
                        viewModel.playSong(song, folderSongs, sourceName = folderName)
                    },
                    onSongMoreClick = { selectedSongForAction = it },
                    onNavigateToAlbum = { albumId ->
                        albums.find { it.id == albumId }?.let(onAlbumClick)
                    },
                    onNavigateToArtist = { artistName ->
                        val target = artistName.trim()
                        val matched = artists.find { it.name == target }
                            ?: if (isUnknownArtistName(target)) artists.find { isUnknownArtistName(it.name) } else null
                        matched?.let(onArtistClick)
                    },
                    onOpenCloudSettings = onNavigateToCloudSettings,
                    currentSongState = currentSongState,
                    isPlayingState = isPlayingState,
                    isActiveOnTop = isActiveOnTop && selectedTabIndex == TAB_FILES,
                    preloadedStorageVolumes = storageVolumesState,
                )
            }
            }

            if ((visitedTabMask and (1 shl TAB_PLAYLISTS)) != 0 || selectedTabIndex == TAB_PLAYLISTS) {
            KeepAliveSlot(visible = selectedTabIndex == TAB_PLAYLISTS) {
                var showCreatePlaylistDialog by remember { mutableStateOf(false) }
                Column(modifier = Modifier.fillMaxSize()) {
                    val headerTitle = stringResource(R.string.sort_playlists_header)
                    LibraryActionBar(
                        onPlayAll = {},
                        onShuffleAll = {},
                        showPlaybackActions = false,
                        isSortActive = playlistSortMode != PlaylistSortMode.DATE_CREATED_DESC,
                        summaryText = "",
                        onAddClick = { showCreatePlaylistDialog = true },
                        addContentDescription = stringResource(R.string.playlist_create_new),
                        verticalPadding = 0.dp,
                        sortMenuContent = { closeMenu ->
                            SortMenuItems(
                                headerTitle = headerTitle,
                                options = PlaylistSortMode.entries,
                                currentOption = playlistSortMode,
                                labelFor = { it.localizedLabel() },
                                onSelectOption = {
                                    playlistSortMode = it
                                    closeMenu()
                                }
                            )
                        }
                    )
                    Spacer(modifier = Modifier.height(sectionGap))
                    PlaylistsListView(
                        playlists = filteredPlaylists,
                        onPlaylistClick = onPlaylistClick,
                        viewModel = viewModel,
                        listState = playlistsListState
                    )
                }
                if (showCreatePlaylistDialog) {
                    CreatePlaylistDialog(
                        viewModel = viewModel,
                        onDismiss = { showCreatePlaylistDialog = false }
                    )
                }
            }
            }
        }
        }
    }

    selectedSongForAction?.let { actionSong ->
        SongActionBottomSheet(
            song = actionSong,
            viewModel = viewModel,
            onDismissRequest = { selectedSongForAction = null },
            onNavigateToAlbum = { albumId ->
                albums.find { it.id == albumId }?.let { onAlbumClick(it) }
            },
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
        SongInfoDialog(song = targetSong) {
            infoDialogSong = null
        }
    }
    }
}

// ═══ Filter & Sort Helpers ═══
private class LibraryFilterCache {
    private var songsSource: List<Song>? = null
    private var songsQuery: String = ""
    private var songsSort: SortOption? = null
    var lastFilteredSongsResult: List<Song> = emptyList()
    var lastSortedSongsResult: List<Song> = emptyList()
    var lastDurationMs: Long = 0L

    private var albumsSource: List<Album>? = null
    private var albumsQuery: String = ""
    private var albumsSort: AlbumListSortMode? = null
    private var albumsUnknownLabel: String = ""
    private var albumsUnknownArtistLabel: String = ""
    var lastAlbumsResult: List<Album> = emptyList()

    private var albumQualitySongsSource: List<Song>? = null
    var lastAlbumQualityBadgesResult: Map<Long, SongQualityBadge> = emptyMap()

    private var artistsSource: List<Artist>? = null
    private var artistsQuery: String = ""
    private var artistsSort: ArtistSortMode? = null
    private var artistsUnknownLabel: String = ""
    var lastArtistsResult: List<Artist> = emptyList()

    private var genresSource: List<Genre>? = null
    private var genresQuery: String = ""
    private var genresSort: GenreSortMode? = null
    private var genresUnknownLabel: String = ""
    var lastGenresResult: List<Genre> = emptyList()

    private var yearsSource: List<YearGroup>? = null
    private var yearsQuery: String = ""
    private var yearsSort: YearSortMode? = null
    private var yearsUnknownLabel: String = ""
    var lastYearsResult: List<YearGroup> = emptyList()

    private var foldersSource: List<Folder>? = null
    private var foldersQuery: String = ""
    private var foldersSort: FolderSortMode? = null
    var lastFoldersResult: List<Folder> = emptyList()

    private var playlistsSource: List<Playlist>? = null
    private var playlistsQuery: String = ""
    private var playlistsSort: PlaylistSortMode? = null
    private var playlistsFavLabel: String = ""
    private var playlistsHistoryLabel: String = ""
    var lastPlaylistsResult: List<Playlist> = emptyList()

    fun needsSongs(songs: List<Song>, query: String, sort: SortOption) =
        songsSource !== songs || songsQuery != query || songsSort != sort

    fun commitSongs(
        songs: List<Song>,
        query: String,
        sort: SortOption,
        filtered: List<Song>,
        sorted: List<Song>,
        durationMs: Long
    ) {
        songsSource = songs
        songsQuery = query
        songsSort = sort
        lastFilteredSongsResult = filtered
        lastSortedSongsResult = sorted
        lastDurationMs = durationMs
    }

    fun needsAlbums(
        albums: List<Album>,
        query: String,
        sort: AlbumListSortMode,
        unknownAlbumLabel: String,
        unknownArtistLabel: String
    ) = albumsSource !== albums || albumsQuery != query || albumsSort != sort ||
        albumsUnknownLabel != unknownAlbumLabel || albumsUnknownArtistLabel != unknownArtistLabel

    fun commitAlbums(
        albums: List<Album>,
        query: String,
        sort: AlbumListSortMode,
        unknownAlbumLabel: String,
        unknownArtistLabel: String,
        result: List<Album>
    ) {
        albumsSource = albums
        albumsQuery = query
        albumsSort = sort
        albumsUnknownLabel = unknownAlbumLabel
        albumsUnknownArtistLabel = unknownArtistLabel
        lastAlbumsResult = result
    }

    fun needsAlbumQualityBadges(songs: List<Song>) = albumQualitySongsSource !== songs

    fun commitAlbumQualityBadges(songs: List<Song>, result: Map<Long, SongQualityBadge>) {
        albumQualitySongsSource = songs
        lastAlbumQualityBadgesResult = result
    }

    fun needsArtists(artists: List<Artist>, query: String, sort: ArtistSortMode, unknownArtistLabel: String) =
        artistsSource !== artists || artistsQuery != query || artistsSort != sort ||
            artistsUnknownLabel != unknownArtistLabel

    fun commitArtists(
        artists: List<Artist>,
        query: String,
        sort: ArtistSortMode,
        unknownArtistLabel: String,
        result: List<Artist>
    ) {
        artistsSource = artists
        artistsQuery = query
        artistsSort = sort
        artistsUnknownLabel = unknownArtistLabel
        lastArtistsResult = result
    }

    fun needsGenres(genres: List<Genre>, query: String, sort: GenreSortMode, unknownGenreLabel: String) =
        genresSource !== genres || genresQuery != query || genresSort != sort ||
            genresUnknownLabel != unknownGenreLabel

    fun commitGenres(
        genres: List<Genre>,
        query: String,
        sort: GenreSortMode,
        unknownGenreLabel: String,
        result: List<Genre>
    ) {
        genresSource = genres
        genresQuery = query
        genresSort = sort
        genresUnknownLabel = unknownGenreLabel
        lastGenresResult = result
    }

    fun needsYears(years: List<YearGroup>, query: String, sort: YearSortMode, unknownYearLabel: String) =
        yearsSource !== years || yearsQuery != query || yearsSort != sort ||
            yearsUnknownLabel != unknownYearLabel

    fun commitYears(
        years: List<YearGroup>,
        query: String,
        sort: YearSortMode,
        unknownYearLabel: String,
        result: List<YearGroup>
    ) {
        yearsSource = years
        yearsQuery = query
        yearsSort = sort
        yearsUnknownLabel = unknownYearLabel
        lastYearsResult = result
    }

    fun needsFolders(folders: List<Folder>, query: String, sort: FolderSortMode) =
        foldersSource !== folders || foldersQuery != query || foldersSort != sort

    fun commitFolders(folders: List<Folder>, query: String, sort: FolderSortMode, result: List<Folder>) {
        foldersSource = folders
        foldersQuery = query
        foldersSort = sort
        lastFoldersResult = result
    }

    fun needsPlaylists(
        playlists: List<Playlist>,
        query: String,
        sort: PlaylistSortMode,
        favLabel: String,
        historyLabel: String,
    ) = playlistsSource !== playlists || playlistsQuery != query || playlistsSort != sort ||
        playlistsFavLabel != favLabel || playlistsHistoryLabel != historyLabel

    fun commitPlaylists(
        playlists: List<Playlist>,
        query: String,
        sort: PlaylistSortMode,
        favLabel: String,
        historyLabel: String,
        result: List<Playlist>
    ) {
        playlistsSource = playlists
        playlistsQuery = query
        playlistsSort = sort
        playlistsFavLabel = favLabel
        playlistsHistoryLabel = historyLabel
        lastPlaylistsResult = result
    }
}

private fun computeSongsProjection(
    allSongs: List<Song>,
    query: String,
    isBlankQuery: Boolean,
    sortOption: SortOption
): Triple<List<Song>, List<Song>, Long> {
    val filtered = if (isBlankQuery) allSongs else allSongs.filter {
        it.title.contains(query, ignoreCase = true) ||
            it.artist.contains(query, ignoreCase = true) ||
            it.album.contains(query, ignoreCase = true)
    }
    var totalDuration = 0L
    for (s in filtered) {
        totalDuration += s.duration
    }
    // Repository snapshots arrive pre-sorted by TITLE_AZ; skip O(N log N) re-sort on cold launch
    val sorted = if (isBlankQuery && sortOption == SortOption.TITLE_AZ) {
        filtered
    } else {
        when (sortOption) {
            SortOption.TITLE_AZ -> filtered.sortedWith(compareBy(NATURAL_TEXT_COMPARATOR) { it.title })
            SortOption.TITLE_ZA -> filtered.sortedWith(
                compareByDescending<Song, String>(NATURAL_TEXT_COMPARATOR) { it.title }
            )
            SortOption.DATE_ADDED -> filtered.sortedWith(
                compareByDescending<Song> { it.dateAdded }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.title }
            )
            SortOption.DURATION -> filtered.sortedWith(
                compareByDescending<Song> { it.duration }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.title }
            )
            SortOption.ARTIST -> filtered.sortedWith(
                compareBy<Song> { if (isUnknownArtistName(it.artist)) 1 else 0 }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.artist }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.album }
                    .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                    .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.title }
            )
            SortOption.ALBUM -> filtered.sortedWith(
                compareBy<Song> { if (isUnknownAlbumName(it.album)) 1 else 0 }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.album }
                    .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                    .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.title }
            )
            SortOption.YEAR -> filtered.sortedWith(
                compareBy<Song> { if (it.year > 0) 0 else 1 }
                    .thenByDescending { it.year }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.album }
                    .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                    .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.title }
            )
        }
    }
    return Triple(filtered, sorted, totalDuration)
}

private fun computeAlbumsProjection(
    albums: List<Album>,
    query: String,
    isBlankQuery: Boolean,
    albumSortMode: AlbumListSortMode,
    unknownAlbumLabel: String,
    unknownArtistLabel: String
): List<Album> {
    val albumList = if (isBlankQuery) albums else albums.filter {
        val titleLabel = if (isUnknownAlbumName(it.title)) unknownAlbumLabel else it.title
        val artistLabel = if (isUnknownArtistName(it.artist)) unknownArtistLabel else it.artist
        titleLabel.contains(query, ignoreCase = true) ||
            artistLabel.contains(query, ignoreCase = true)
    }
    return when (albumSortMode) {
        AlbumListSortMode.TITLE_AZ -> albumList.sortedWith(
            compareBy<Album> { if (isUnknownAlbumName(it.title)) 1 else 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title }
        )
        AlbumListSortMode.TITLE_ZA -> albumList.sortedWith(
            compareBy<Album> { if (isUnknownAlbumName(it.title)) 1 else 0 }
                .thenByDescending(NATURAL_TEXT_COMPARATOR) { it.title }
        )
        AlbumListSortMode.ARTIST -> albumList.sortedWith(
            compareBy<Album> { if (isUnknownArtistName(it.artist)) 1 else 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.artist }
                .thenByDescending { it.year }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title }
        )
        AlbumListSortMode.YEAR_DESC -> albumList.sortedWith(
            compareBy<Album> { if (it.year > 0) 0 else 1 }
                .thenByDescending { it.year }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title }
        )
        AlbumListSortMode.YEAR_ASC -> albumList.sortedWith(
            compareBy<Album> { if (it.year > 0) 0 else 1 }
                .thenBy { it.year }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title }
        )
        AlbumListSortMode.SONG_COUNT_DESC -> albumList.sortedWith(
            compareBy<Album> { if (isUnknownAlbumName(it.title)) 1 else 0 }
                .thenByDescending { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title }
        )
    }
}

private fun computeArtistsProjection(
    artists: List<Artist>,
    query: String,
    isBlankQuery: Boolean,
    artistSortMode: ArtistSortMode,
    unknownArtistLabel: String
): List<Artist> {
    if (isBlankQuery && artistSortMode == ArtistSortMode.NAME_AZ) return artists
    val artistList = if (isBlankQuery) artists else artists.filter {
        val artistLabel = if (isUnknownArtistName(it.name)) unknownArtistLabel else it.name
        artistLabel.contains(query, ignoreCase = true)
    }
    return when (artistSortMode) {
        ArtistSortMode.NAME_AZ -> artistList.sortedWith(
            compareBy<Artist> { if (isUnknownArtistName(it.name)) 1 else 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        ArtistSortMode.NAME_ZA -> artistList.sortedWith(
            compareBy<Artist> { if (isUnknownArtistName(it.name)) 1 else 0 }
                .thenByDescending(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        ArtistSortMode.SONG_COUNT_DESC -> artistList.sortedWith(
            compareBy<Artist> { if (isUnknownArtistName(it.name)) 1 else 0 }
                .thenByDescending { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        ArtistSortMode.ALBUM_COUNT_DESC -> artistList.sortedWith(
            compareBy<Artist> { if (isUnknownArtistName(it.name)) 1 else 0 }
                .thenByDescending { it.albumCount }
                .thenByDescending { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
    }
}

private fun computeGenresProjection(
    genres: List<Genre>,
    query: String,
    isBlankQuery: Boolean,
    genreSortMode: GenreSortMode,
    unknownGenreLabel: String
): List<Genre> {
    if (isBlankQuery && genreSortMode == GenreSortMode.NAME_AZ) return genres
    val genreList = if (isBlankQuery) genres else genres.filter {
        val genreLabel = if (isUnknownGenreName(it.name)) unknownGenreLabel else it.name
        genreLabel.contains(query, ignoreCase = true)
    }
    return when (genreSortMode) {
        GenreSortMode.NAME_AZ -> genreList.sortedWith(
            compareBy<Genre> { if (isUnknownGenreName(it.name)) 1 else 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        GenreSortMode.NAME_ZA -> genreList.sortedWith(
            compareBy<Genre> { if (isUnknownGenreName(it.name)) 1 else 0 }
                .thenByDescending(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        GenreSortMode.SONG_COUNT_DESC -> genreList.sortedWith(
            compareBy<Genre> { if (isUnknownGenreName(it.name)) 1 else 0 }
                .thenByDescending { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        GenreSortMode.SONG_COUNT_ASC -> genreList.sortedWith(
            compareBy<Genre> { if (isUnknownGenreName(it.name)) 1 else 0 }
                .thenBy { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
    }
}

private fun computeYearsProjection(
    yearGroups: List<YearGroup>,
    query: String,
    isBlankQuery: Boolean,
    yearSortMode: YearSortMode,
    unknownYearLabel: String
): List<YearGroup> {
    if (isBlankQuery && yearSortMode == YearSortMode.YEAR_DESC) return yearGroups
    val yearList = if (isBlankQuery) yearGroups else yearGroups.filter {
        val yStr = if (it.year > 0) it.year.toString() else unknownYearLabel
        yStr.contains(query, ignoreCase = true)
    }
    return when (yearSortMode) {
        YearSortMode.YEAR_DESC -> yearList.sortedWith(
            compareBy<YearGroup> { if (it.year <= 0) 1 else 0 }
                .thenByDescending { it.year }
        )
        YearSortMode.YEAR_ASC -> yearList.sortedWith(
            compareBy<YearGroup> { if (it.year <= 0) 1 else 0 }
                .thenBy { it.year }
        )
        YearSortMode.SONG_COUNT_DESC -> yearList.sortedWith(
            compareBy<YearGroup> { if (it.year <= 0) 1 else 0 }
                .thenByDescending { it.songCount }
                .thenByDescending { it.year }
        )
        YearSortMode.SONG_COUNT_ASC -> yearList.sortedWith(
            compareBy<YearGroup> { if (it.year <= 0) 1 else 0 }
                .thenBy { it.songCount }
                .thenByDescending { it.year }
        )
    }
}

private fun computeFoldersProjection(
    folders: List<Folder>,
    query: String,
    isBlankQuery: Boolean,
    folderSortMode: FolderSortMode
): List<Folder> {
    if (isBlankQuery && folderSortMode == FolderSortMode.NAME_AZ) return folders
    val folderList = if (isBlankQuery) folders else folders.filter {
        it.name.contains(query, ignoreCase = true) ||
            it.path.contains(query, ignoreCase = true)
    }
    return when (folderSortMode) {
        FolderSortMode.NAME_AZ -> folderList.sortedWith(
            compareBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        FolderSortMode.NAME_ZA -> folderList.sortedWith(
            compareByDescending<Folder, String>(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        FolderSortMode.SONG_COUNT_DESC -> folderList.sortedWith(
            compareByDescending<Folder> { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        FolderSortMode.PATH_AZ -> folderList.sortedWith(
            compareBy(NATURAL_TEXT_COMPARATOR) { it.path }
        )
    }
}

private fun playlistSystemRank(playlist: Playlist): Int = when {
    playlist.id == MusicDbHelper.FAVORITES_PLAYLIST_ID -> 0
    playlist.id == MusicDbHelper.HISTORY_PLAYLIST_ID -> 1
    playlist.isSystem -> 2
    else -> 3
}

private fun computePlaylistsProjection(
    playlists: List<Playlist>,
    query: String,
    isBlankQuery: Boolean,
    playlistSortMode: PlaylistSortMode,
    favoritesPlaylistLabel: String,
    historyPlaylistLabel: String,
): List<Playlist> {
    val playlistList = if (isBlankQuery) playlists else playlists.filter {
        val localizedSystemMatch = when {
            it.id == MusicDbHelper.HISTORY_PLAYLIST_ID -> historyPlaylistLabel.contains(query, ignoreCase = true)
            it.isSystem -> favoritesPlaylistLabel.contains(query, ignoreCase = true)
            else -> false
        }
        it.name.contains(query, ignoreCase = true) || localizedSystemMatch
    }
    return when (playlistSortMode) {
        PlaylistSortMode.DATE_CREATED_DESC -> playlistList.sortedWith(
            compareBy<Playlist>(::playlistSystemRank)
                .thenByDescending { it.createdAt }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        PlaylistSortMode.NAME_AZ -> playlistList.sortedWith(
            compareBy<Playlist>(::playlistSystemRank)
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        PlaylistSortMode.NAME_ZA -> playlistList.sortedWith(
            compareBy<Playlist>(::playlistSystemRank)
                .thenByDescending(NATURAL_TEXT_COMPARATOR) { it.name }
        )
        PlaylistSortMode.SONG_COUNT_DESC -> playlistList.sortedWith(
            compareBy<Playlist>(::playlistSystemRank)
                .thenByDescending { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
        )
    }
}
