/** MusicLibraryScreenTabs — Unified 8-tab slots and sort bars for [MusicLibraryScreen]. */
package com.quandot.musicplayer.feature.library.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.SongQualityBadge
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.designsystem.components.CreatePlaylistDialog
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SortOption
import com.quandot.musicplayer.core.model.YearGroup
import com.quandot.musicplayer.core.model.computeIndexLetter
import com.quandot.musicplayer.feature.library.domain.localizedLabel
import com.quandot.musicplayer.feature.library.ui.components.LibraryActionBar
import com.quandot.musicplayer.feature.library.ui.components.MusicFoldersListView
import com.quandot.musicplayer.feature.library.ui.components.SortMenuItems

// ═══ Primary Tabs (Songs / Albums / Artists) ═══
@Composable
internal fun LibraryPrimaryTabsContent(
    visitedTabMask: Int,
    selectedTabIndex: Int,
    sectionGap: Dp,
    listActionBuffer: Dp,
    animationsEnabled: Boolean,
    viewModel: MusicViewModel,
    isGridView: Boolean,
    sortOption: SortOption,
    sortedSongs: List<Song>,
    songsDurationMs: Long,
    songQualityBadges: Map<Long, SongQualityBadge> = emptyMap(),
    currentSongState: State<Song?>,
    isPlayingState: State<Boolean>,
    songsListState: LazyListState,
    songsGridState: LazyGridState,
    onSongMoreClick: (Song) -> Unit,
    albumSortMode: AlbumListSortMode,
    onAlbumSortModeChange: (AlbumListSortMode) -> Unit,
    filteredAlbums: List<Album>,
    albumQualityBadges: Map<Long, SongQualityBadge>,
    albumsGridState: LazyGridState,
    onAlbumClick: (Album) -> Unit,
    artistSortMode: ArtistSortMode,
    onArtistSortModeChange: (ArtistSortMode) -> Unit,
    filteredArtists: List<Artist>,
    artistsListState: LazyListState,
    onArtistClick: (Artist) -> Unit,
) {
    if (isTabInitialized(visitedTabMask, selectedTabIndex, TAB_SONGS)) {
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
                        { idx -> sortedSongs.getOrNull(idx)?.year?.takeIf { it > 0 }?.toString().orEmpty() }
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
                { song: Song -> viewModel.playSongFromTap(song, currentSortedSongs, sourceName = DEFAULT_QUEUE_SOURCE) }
            }
            val onSongMore = remember(onSongMoreClick) { { song: Song -> onSongMoreClick(song) } }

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
                            },
                        )
                    },
                )

                val gridAlphaState = animateFloatAsState(
                    targetValue = if (isGridView) 1f else 0f,
                    animationSpec = M3Motion.effectTween(
                        durationMillis = SONGS_CROSSFADE_DURATION_MS,
                        easing = M3Motion.Standard,
                        enabled = animationsEnabled,
                    ),
                    label = "SongsGridAlpha",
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
                                .graphicsLayer { alpha = 1f - gridAlphaState.value },
                        ) {
                            Spacer(modifier = Modifier.height(listActionBuffer))
                            SongsListView(
                                songs = sortedSongs,
                                onSongClick = onSongClick,
                                onSongMoreClick = onSongMore,
                                currentSongState = currentSongState,
                                isPlayingState = isPlayingState,
                                listState = songsListState,
                                getBubbleText = songsBubbleProvider,
                            )
                        }
                    }
                    if (showGrid) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(if (isGridView) 1f else 0f)
                                .graphicsLayer { alpha = gridAlphaState.value },
                        ) {
                            Spacer(modifier = Modifier.height(sectionGap))
                            SongsGridView(
                                songs = sortedSongs,
                                onSongClick = onSongClick,
                                onSongMoreClick = onSongMore,
                                songQualityBadges = songQualityBadges,
                                currentSongState = currentSongState,
                                isPlayingState = isPlayingState,
                                gridState = songsGridState,
                                getBubbleText = songsBubbleProvider,
                            )
                        }
                    }
                }
            }
        }
    }

    LibrarySortTabSlot(
        visitedTabMask = visitedTabMask,
        selectedTabIndex = selectedTabIndex,
        tabIndex = TAB_ALBUMS,
        headerTitle = stringResource(R.string.sort_albums_header),
        options = AlbumListSortMode.entries,
        currentOption = albumSortMode,
        defaultOption = AlbumListSortMode.TITLE_AZ,
        labelFor = { it.localizedLabel() },
        onSelectOption = onAlbumSortModeChange,
        spacerHeight = sectionGap,
    ) {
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
                    { idx -> filteredAlbums.getOrNull(idx)?.year?.takeIf { it > 0 }?.toString().orEmpty() }
                }
                AlbumListSortMode.SONG_COUNT_DESC -> null
            }
        }
        AlbumsGridView(
            albums = filteredAlbums,
            onAlbumClick = onAlbumClick,
            albumQualityBadges = albumQualityBadges,
            gridState = albumsGridState,
            getBubbleText = albumsBubbleProvider,
        )
    }

    LibrarySortTabSlot(
        visitedTabMask = visitedTabMask,
        selectedTabIndex = selectedTabIndex,
        tabIndex = TAB_ARTISTS,
        headerTitle = stringResource(R.string.sort_artists_header),
        options = ArtistSortMode.entries,
        currentOption = artistSortMode,
        defaultOption = ArtistSortMode.NAME_AZ,
        labelFor = { it.localizedLabel() },
        onSelectOption = onArtistSortModeChange,
        spacerHeight = listActionBuffer,
    ) {
        val artistsBubbleProvider: ((Int) -> String)? = remember(artistSortMode, filteredArtists) {
            when (artistSortMode) {
                ArtistSortMode.NAME_AZ, ArtistSortMode.NAME_ZA -> {
                    { idx -> filteredArtists.getOrNull(idx)?.indexLetter.orEmpty() }
                }
                ArtistSortMode.SONG_COUNT_DESC, ArtistSortMode.ALBUM_COUNT_DESC -> null
            }
        }
        ArtistsListView(
            artists = filteredArtists,
            onArtistClick = onArtistClick,
            listState = artistsListState,
            getBubbleText = artistsBubbleProvider,
        )
    }
}

// ═══ Secondary Tabs (Genres / Years / Folders / Files / Playlists) ═══
@Composable
internal fun LibrarySecondaryTabsContent(
    visitedTabMask: Int,
    selectedTabIndex: Int,
    sectionGap: Dp,
    isActiveOnTop: Boolean,
    debouncedSearchQuery: String,
    viewModel: MusicViewModel,
    allSongs: List<Song>,
    albums: List<Album>,
    artists: List<Artist>,
    folders: List<Folder>,
    currentSongState: State<Song?>,
    isPlayingState: State<Boolean>,
    storageVolumesState: StorageVolumesUiState,
    genreSortMode: GenreSortMode,
    onGenreSortModeChange: (GenreSortMode) -> Unit,
    filteredGenres: List<Genre>,
    genresGridState: LazyGridState,
    onGenreClick: (Genre) -> Unit,
    yearSortMode: YearSortMode,
    onYearSortModeChange: (YearSortMode) -> Unit,
    filteredYears: List<YearGroup>,
    yearsGridState: LazyGridState,
    onYearClick: (YearGroup) -> Unit,
    folderSortMode: FolderSortMode,
    onFolderSortModeChange: (FolderSortMode) -> Unit,
    filteredFolders: List<Folder>,
    foldersListState: LazyListState,
    onFolderClick: (Folder) -> Unit,
    onAlbumClick: (Album) -> Unit,
    onArtistClick: (Artist) -> Unit,
    onSongMoreClick: (Song) -> Unit,
    onNavigateToCloudSettings: () -> Unit,
    playlistSortMode: PlaylistSortMode,
    onPlaylistSortModeChange: (PlaylistSortMode) -> Unit,
    filteredPlaylists: List<Playlist>,
    playlistsListState: LazyListState,
    onPlaylistClick: (Playlist) -> Unit,
) {
    LibrarySortTabSlot(
        visitedTabMask = visitedTabMask,
        selectedTabIndex = selectedTabIndex,
        tabIndex = TAB_GENRES,
        headerTitle = stringResource(R.string.sort_genres_header),
        options = GenreSortMode.entries,
        currentOption = genreSortMode,
        defaultOption = GenreSortMode.NAME_AZ,
        labelFor = { it.localizedLabel() },
        onSelectOption = onGenreSortModeChange,
        spacerHeight = sectionGap,
    ) {
        val genresBubbleProvider: ((Int) -> String)? = remember(genreSortMode, filteredGenres) {
            when (genreSortMode) {
                GenreSortMode.NAME_AZ, GenreSortMode.NAME_ZA -> {
                    { idx -> filteredGenres.getOrNull(idx)?.indexLetter.orEmpty() }
                }
                GenreSortMode.SONG_COUNT_DESC, GenreSortMode.SONG_COUNT_ASC -> null
            }
        }
        GenresGridView(
            genres = filteredGenres,
            onGenreClick = onGenreClick,
            gridState = genresGridState,
            getBubbleText = genresBubbleProvider,
        )
    }

    LibrarySortTabSlot(
        visitedTabMask = visitedTabMask,
        selectedTabIndex = selectedTabIndex,
        tabIndex = TAB_YEARS,
        headerTitle = stringResource(R.string.sort_years_header),
        options = YearSortMode.entries,
        currentOption = yearSortMode,
        defaultOption = YearSortMode.YEAR_DESC,
        labelFor = { it.localizedLabel() },
        onSelectOption = onYearSortModeChange,
        spacerHeight = sectionGap,
    ) {
        val yearsBubbleProvider: ((Int) -> String)? = remember(yearSortMode, filteredYears) {
            when (yearSortMode) {
                YearSortMode.YEAR_DESC, YearSortMode.YEAR_ASC -> {
                    { idx -> filteredYears.getOrNull(idx)?.year?.takeIf { it > 0 }?.toString().orEmpty() }
                }
                YearSortMode.SONG_COUNT_DESC, YearSortMode.SONG_COUNT_ASC -> null
            }
        }
        YearsGridView(
            years = filteredYears,
            onYearClick = onYearClick,
            gridState = yearsGridState,
            getBubbleText = yearsBubbleProvider,
        )
    }

    LibrarySortTabSlot(
        visitedTabMask = visitedTabMask,
        selectedTabIndex = selectedTabIndex,
        tabIndex = TAB_FOLDERS,
        headerTitle = stringResource(R.string.sort_folders_header),
        options = FolderSortMode.entries,
        currentOption = folderSortMode,
        defaultOption = FolderSortMode.NAME_AZ,
        labelFor = { it.localizedLabel() },
        onSelectOption = onFolderSortModeChange,
        spacerHeight = sectionGap,
    ) {
        val foldersBubbleProvider: ((Int) -> String)? = remember(folderSortMode, filteredFolders) {
            when (folderSortMode) {
                FolderSortMode.NAME_AZ, FolderSortMode.NAME_ZA -> {
                    { idx -> filteredFolders.getOrNull(idx)?.indexLetter ?: DEFAULT_INDEX_BUBBLE }
                }
                FolderSortMode.SONG_COUNT_DESC, FolderSortMode.PATH_AZ -> null
            }
        }
        MusicFoldersListView(
            folders = filteredFolders,
            onFolderClick = onFolderClick,
            listState = foldersListState,
            getBubbleText = foldersBubbleProvider,
        )
    }

    if (isTabInitialized(visitedTabMask, selectedTabIndex, TAB_FILES)) {
        KeepAliveSlot(visible = selectedTabIndex == TAB_FILES) {
            val onFolderSongClick = remember(viewModel) {
                { song: Song, folderSongs: List<Song>, folderName: String ->
                    viewModel.playSongFromTap(song, folderSongs, sourceName = folderName)
                }
            }
            FoldersListView(
                folders = folders,
                songs = allSongs,
                searchQuery = debouncedSearchQuery,
                viewModel = viewModel,
                onFolderClick = onFolderClick,
                onSongClick = onFolderSongClick,
                onSongMoreClick = onSongMoreClick,
                onNavigateToAlbum = { albumId -> albums.find { it.id == albumId }?.let(onAlbumClick) },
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

    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    LibrarySortTabSlot(
        visitedTabMask = visitedTabMask,
        selectedTabIndex = selectedTabIndex,
        tabIndex = TAB_PLAYLISTS,
        headerTitle = stringResource(R.string.sort_playlists_header),
        options = PlaylistSortMode.entries,
        currentOption = playlistSortMode,
        defaultOption = PlaylistSortMode.DATE_CREATED_DESC,
        labelFor = { it.localizedLabel() },
        onSelectOption = onPlaylistSortModeChange,
        spacerHeight = sectionGap,
        onAddClick = { showCreatePlaylistDialog = true },
        addContentDescription = stringResource(R.string.playlist_create_new),
    ) {
        PlaylistsListView(
            playlists = filteredPlaylists,
            onPlaylistClick = onPlaylistClick,
            viewModel = viewModel,
            listState = playlistsListState,
        )
        if (showCreatePlaylistDialog) {
            CreatePlaylistDialog(
                viewModel = viewModel,
                onDismiss = { showCreatePlaylistDialog = false },
            )
        }
    }
}

// ═══ Shared Sort Tab Container ═══
private fun isTabInitialized(visitedTabMask: Int, selectedTabIndex: Int, tabIndex: Int): Boolean =
    (visitedTabMask and (1 shl tabIndex)) != 0 || selectedTabIndex == tabIndex

@Composable
private fun <T : Enum<T>> LibrarySortTabSlot(
    visitedTabMask: Int,
    selectedTabIndex: Int,
    tabIndex: Int,
    headerTitle: String,
    options: List<T>,
    currentOption: T,
    defaultOption: T,
    labelFor: @Composable (T) -> String,
    onSelectOption: (T) -> Unit,
    spacerHeight: Dp,
    onAddClick: (() -> Unit)? = null,
    addContentDescription: String? = null,
    content: @Composable () -> Unit,
) {
    if (!isTabInitialized(visitedTabMask, selectedTabIndex, tabIndex)) return
    KeepAliveSlot(visible = selectedTabIndex == tabIndex) {
        Column(modifier = Modifier.fillMaxSize()) {
            LibraryActionBar(
                onPlayAll = {},
                onShuffleAll = {},
                showPlaybackActions = false,
                isSortActive = currentOption != defaultOption,
                summaryText = "",
                onAddClick = onAddClick,
                addContentDescription = addContentDescription,
                verticalPadding = 0.dp,
                sortMenuContent = { closeMenu ->
                    SortMenuItems(
                        headerTitle = headerTitle,
                        options = options,
                        currentOption = currentOption,
                        labelFor = labelFor,
                        onSelectOption = {
                            onSelectOption(it)
                            closeMenu()
                        },
                    )
                },
            )
            Spacer(modifier = Modifier.height(spacerHeight))
            content()
        }
    }
}
