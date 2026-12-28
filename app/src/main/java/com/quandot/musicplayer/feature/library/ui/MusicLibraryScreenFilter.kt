/** MusicLibraryScreenFilter — Debounced background filter/sort pipeline, cache, and collection projections. */
package com.quandot.musicplayer.feature.library.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.audio.SongQualityBadge
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.isUnknownGenreName
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.NATURAL_TEXT_COMPARATOR
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SortOption
import com.quandot.musicplayer.core.model.YearGroup

private data class LibraryCollectionsProjection(
    val artists: List<Artist>,
    val genres: List<Genre>,
    val years: List<YearGroup>,
    val folders: List<Folder>,
    val playlists: List<Playlist>,
)

// ═══ Filter / Sort State Holder ═══
internal data class ProcessedLibraryState(
    val data: LibraryProcessedData,
    val debouncedSearchQuery: String,
)

@Composable
internal fun rememberProcessedLibraryData(
    isActiveOnTop: Boolean,
    isPlaylistsTabSelected: Boolean,
    allSongs: List<Song>,
    albums: List<Album>,
    artists: List<Artist>,
    genres: List<Genre>,
    yearGroups: List<YearGroup>,
    folders: List<Folder>,
    playlists: List<Playlist>,
    searchQuery: String,
    sortOption: SortOption,
    albumSortMode: AlbumListSortMode,
    artistSortMode: ArtistSortMode,
    genreSortMode: GenreSortMode,
    yearSortMode: YearSortMode,
    folderSortMode: FolderSortMode,
    playlistSortMode: PlaylistSortMode,
): ProcessedLibraryState {
    val unknownAlbumLabel = stringResource(R.string.unknown_album)
    val unknownArtistLabel = stringResource(R.string.unknown_artist)
    val unknownGenreLabel = stringResource(R.string.unknown_genre)
    val unknownYearLabel = stringResource(R.string.year_unknown)
    val favoritesPlaylistLabel = stringResource(R.string.favorites_playlist_name)
    val historyPlaylistLabel = stringResource(R.string.history_playlist_name)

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
                    songsDurationMs = 0L,
                )
            } else {
                LibraryProcessedData()
            },
        )
    }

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
        historyPlaylistLabel,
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
            playlists, query, playlistSortMode, favoritesPlaylistLabel, historyPlaylistLabel,
        )

        val anyNonPlaylistDirty = songsDirty || albumsDirty || albumBadgesDirty || artistsDirty ||
            genresDirty || yearsDirty || foldersDirty
        if (!anyNonPlaylistDirty && (!playlistsDirty || (!isPlaylistsTabSelected && isBlankQuery))) {
            return@LaunchedEffect
        }

        val cacheSnapshot = filterCache.snapshot()
        val updated = withContext(AppDispatchers.backgroundWorker) {
            PerfTrace.section("PD:UI:FilterSortLibrary") {
                coroutineScope {
                    val songsDeferred = if (songsDirty) {
                        async { computeSongsProjection(allSongs, query, isBlankQuery, sortOption) }
                    } else null

                    val albumsDeferred = if (albumsDirty) {
                        async {
                            computeAlbumsProjection(
                                albums, query, isBlankQuery, albumSortMode, unknownAlbumLabel, unknownArtistLabel,
                            )
                        }
                    } else null

                    val albumBadgesDeferred = if (albumBadgesDirty) {
                        async { AudioSpecsHelper.resolveSongAndAlbumQualityBadges(allSongs) }
                    } else null

                    val collectionsDeferred = if (artistsDirty || genresDirty || yearsDirty || foldersDirty || playlistsDirty) {
                        async {
                            val nextArtists = if (artistsDirty) {
                                computeArtistsProjection(artists, query, isBlankQuery, artistSortMode, unknownArtistLabel)
                            } else cacheSnapshot.lastArtistsResult

                            val nextGenres = if (genresDirty) {
                                computeGenresProjection(genres, query, isBlankQuery, genreSortMode, unknownGenreLabel)
                            } else cacheSnapshot.lastGenresResult

                            val nextYears = if (yearsDirty) {
                                computeYearsProjection(yearGroups, query, isBlankQuery, yearSortMode, unknownYearLabel)
                            } else cacheSnapshot.lastYearsResult

                            val nextFolders = if (foldersDirty) {
                                computeFoldersProjection(folders, query, isBlankQuery, folderSortMode)
                            } else cacheSnapshot.lastFoldersResult

                            val nextPlaylists = if (playlistsDirty) {
                                computePlaylistsProjection(
                                    playlists,
                                    query,
                                    isBlankQuery,
                                    playlistSortMode,
                                    favoritesPlaylistLabel,
                                    historyPlaylistLabel,
                                )
                            } else cacheSnapshot.lastPlaylistsResult

                            LibraryCollectionsProjection(
                                artists = nextArtists,
                                genres = nextGenres,
                                years = nextYears,
                                folders = nextFolders,
                                playlists = nextPlaylists,
                            )
                        }
                    } else null

                    val songRes = songsDeferred?.await()
                    val albumRes = albumsDeferred?.await()
                    val albumBadgesRes = albumBadgesDeferred?.await()
                    val collRes = collectionsDeferred?.await()

                    LibraryProcessedData(
                        filteredSongs = songRes?.first ?: cacheSnapshot.lastFilteredSongsResult,
                        sortedSongs = songRes?.second ?: cacheSnapshot.lastSortedSongsResult,
                        filteredAlbums = albumRes ?: cacheSnapshot.lastAlbumsResult,
                        albumQualityBadges = albumBadgesRes?.second ?: cacheSnapshot.lastAlbumQualityBadgesResult,
                        songQualityBadges = albumBadgesRes?.first ?: cacheSnapshot.lastSongQualityBadgesResult,
                        filteredArtists = collRes?.artists ?: cacheSnapshot.lastArtistsResult,
                        filteredGenres = collRes?.genres ?: cacheSnapshot.lastGenresResult,
                        filteredYears = collRes?.years ?: cacheSnapshot.lastYearsResult,
                        filteredFolders = collRes?.folders ?: cacheSnapshot.lastFoldersResult,
                        filteredPlaylists = collRes?.playlists ?: cacheSnapshot.lastPlaylistsResult,
                        songsDurationMs = songRes?.third ?: cacheSnapshot.lastDurationMs,
                    )
                }
            }
        }

        filterCache.commitSongs(allSongs, query, sortOption, updated.filteredSongs, updated.sortedSongs, updated.songsDurationMs)
        filterCache.commitAlbums(albums, query, albumSortMode, unknownAlbumLabel, unknownArtistLabel, updated.filteredAlbums)
        filterCache.commitAlbumQualityBadges(allSongs, updated.albumQualityBadges, updated.songQualityBadges)
        filterCache.commitArtists(artists, query, artistSortMode, unknownArtistLabel, updated.filteredArtists)
        filterCache.commitGenres(genres, query, genreSortMode, unknownGenreLabel, updated.filteredGenres)
        filterCache.commitYears(yearGroups, query, yearSortMode, unknownYearLabel, updated.filteredYears)
        filterCache.commitFolders(folders, query, folderSortMode, updated.filteredFolders)
        filterCache.commitPlaylists(
            playlists, query, playlistSortMode, favoritesPlaylistLabel, historyPlaylistLabel, updated.filteredPlaylists,
        )
        processedData = updated
    }

    return ProcessedLibraryState(
        data = processedData,
        debouncedSearchQuery = debouncedSearchQuery,
    )
}

// ═══ Filter & Sort Cache ═══
internal data class LibraryFilterCacheSnapshot(
    val lastFilteredSongsResult: List<Song>,
    val lastSortedSongsResult: List<Song>,
    val lastDurationMs: Long,
    val lastAlbumsResult: List<Album>,
    val lastAlbumQualityBadgesResult: Map<Long, SongQualityBadge>,
    val lastSongQualityBadgesResult: Map<Long, SongQualityBadge>,
    val lastArtistsResult: List<Artist>,
    val lastGenresResult: List<Genre>,
    val lastYearsResult: List<YearGroup>,
    val lastFoldersResult: List<Folder>,
    val lastPlaylistsResult: List<Playlist>,
)

internal class LibraryFilterCache {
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
    var lastSongQualityBadgesResult: Map<Long, SongQualityBadge> = emptyMap()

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

    fun snapshot(): LibraryFilterCacheSnapshot = LibraryFilterCacheSnapshot(
        lastFilteredSongsResult = lastFilteredSongsResult,
        lastSortedSongsResult = lastSortedSongsResult,
        lastDurationMs = lastDurationMs,
        lastAlbumsResult = lastAlbumsResult,
        lastAlbumQualityBadgesResult = lastAlbumQualityBadgesResult,
        lastSongQualityBadgesResult = lastSongQualityBadgesResult,
        lastArtistsResult = lastArtistsResult,
        lastGenresResult = lastGenresResult,
        lastYearsResult = lastYearsResult,
        lastFoldersResult = lastFoldersResult,
        lastPlaylistsResult = lastPlaylistsResult,
    )

    fun needsSongs(songs: List<Song>, query: String, sort: SortOption) =
        songsSource !== songs || songsQuery != query || songsSort != sort

    fun commitSongs(
        songs: List<Song>,
        query: String,
        sort: SortOption,
        filtered: List<Song>,
        sorted: List<Song>,
        durationMs: Long,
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
        unknownArtistLabel: String,
    ) = albumsSource !== albums || albumsQuery != query || albumsSort != sort ||
        albumsUnknownLabel != unknownAlbumLabel || albumsUnknownArtistLabel != unknownArtistLabel

    fun commitAlbums(
        albums: List<Album>,
        query: String,
        sort: AlbumListSortMode,
        unknownAlbumLabel: String,
        unknownArtistLabel: String,
        result: List<Album>,
    ) {
        albumsSource = albums
        albumsQuery = query
        albumsSort = sort
        albumsUnknownLabel = unknownAlbumLabel
        albumsUnknownArtistLabel = unknownArtistLabel
        lastAlbumsResult = result
    }

    fun needsAlbumQualityBadges(songs: List<Song>) = albumQualitySongsSource !== songs

    fun commitAlbumQualityBadges(
        songs: List<Song>,
        albumBadges: Map<Long, SongQualityBadge>,
        songBadges: Map<Long, SongQualityBadge>,
    ) {
        albumQualitySongsSource = songs
        lastAlbumQualityBadgesResult = albumBadges
        lastSongQualityBadgesResult = songBadges
    }

    fun needsArtists(artists: List<Artist>, query: String, sort: ArtistSortMode, unknownArtistLabel: String) =
        artistsSource !== artists || artistsQuery != query || artistsSort != sort ||
            artistsUnknownLabel != unknownArtistLabel

    fun commitArtists(
        artists: List<Artist>,
        query: String,
        sort: ArtistSortMode,
        unknownArtistLabel: String,
        result: List<Artist>,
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
        result: List<Genre>,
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
        result: List<YearGroup>,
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
        result: List<Playlist>,
    ) {
        playlistsSource = playlists
        playlistsQuery = query
        playlistsSort = sort
        playlistsFavLabel = favLabel
        playlistsHistoryLabel = historyLabel
        lastPlaylistsResult = result
    }
}

// ═══ Collection Projections ═══
internal fun computeSongsProjection(
    allSongs: List<Song>,
    query: String,
    isBlankQuery: Boolean,
    sortOption: SortOption,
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
    val sorted = if (isBlankQuery && sortOption == SortOption.TITLE_AZ) {
        filtered
    } else {
        when (sortOption) {
            SortOption.TITLE_AZ -> filtered.sortedWith(compareBy(NATURAL_TEXT_COMPARATOR) { it.title })
            SortOption.TITLE_ZA -> filtered.sortedWith(
                compareByDescending<Song, String>(NATURAL_TEXT_COMPARATOR) { it.title },
            )
            SortOption.DATE_ADDED -> filtered.sortedWith(
                compareByDescending<Song> { it.dateAdded }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
            )
            SortOption.DURATION -> filtered.sortedWith(
                compareByDescending<Song> { it.duration }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
            )
            SortOption.ARTIST -> filtered.sortedWith(
                compareBy<Song> { if (isUnknownArtistName(it.artist)) 1 else 0 }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.artist }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.album }
                    .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                    .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
            )
            SortOption.ALBUM -> filtered.sortedWith(
                compareBy<Song> { if (isUnknownAlbumName(it.album)) 1 else 0 }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.album }
                    .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                    .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
            )
            SortOption.YEAR -> filtered.sortedWith(
                compareBy<Song> { if (it.year > 0) 0 else 1 }
                    .thenByDescending { it.year }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.album }
                    .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                    .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
            )
        }
    }
    return Triple(filtered, sorted, totalDuration)
}

internal fun computeAlbumsProjection(
    albums: List<Album>,
    query: String,
    isBlankQuery: Boolean,
    albumSortMode: AlbumListSortMode,
    unknownAlbumLabel: String,
    unknownArtistLabel: String,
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
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        AlbumListSortMode.TITLE_ZA -> albumList.sortedWith(
            compareBy<Album> { if (isUnknownAlbumName(it.title)) 1 else 0 }
                .thenByDescending(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        AlbumListSortMode.ARTIST -> albumList.sortedWith(
            compareBy<Album> { if (isUnknownArtistName(it.artist)) 1 else 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.artist }
                .thenByDescending { it.year }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        AlbumListSortMode.YEAR_DESC -> albumList.sortedWith(
            compareBy<Album> { if (it.year > 0) 0 else 1 }
                .thenByDescending { it.year }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        AlbumListSortMode.YEAR_ASC -> albumList.sortedWith(
            compareBy<Album> { if (it.year > 0) 0 else 1 }
                .thenBy { it.year }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        AlbumListSortMode.SONG_COUNT_DESC -> albumList.sortedWith(
            compareBy<Album> { if (isUnknownAlbumName(it.title)) 1 else 0 }
                .thenByDescending { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
    }
}

internal fun computeArtistsProjection(
    artists: List<Artist>,
    query: String,
    isBlankQuery: Boolean,
    artistSortMode: ArtistSortMode,
    unknownArtistLabel: String,
): List<Artist> {
    if (isBlankQuery && artistSortMode == ArtistSortMode.NAME_AZ) return artists
    val artistList = if (isBlankQuery) artists else artists.filter {
        val artistLabel = if (isUnknownArtistName(it.name)) unknownArtistLabel else it.name
        artistLabel.contains(query, ignoreCase = true)
    }
    return when (artistSortMode) {
        ArtistSortMode.NAME_AZ -> artistList.sortedWith(
            compareBy<Artist> { if (isUnknownArtistName(it.name)) 1 else 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        ArtistSortMode.NAME_ZA -> artistList.sortedWith(
            compareBy<Artist> { if (isUnknownArtistName(it.name)) 1 else 0 }
                .thenByDescending(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        ArtistSortMode.SONG_COUNT_DESC -> artistList.sortedWith(
            compareBy<Artist> { if (isUnknownArtistName(it.name)) 1 else 0 }
                .thenByDescending { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        ArtistSortMode.ALBUM_COUNT_DESC -> artistList.sortedWith(
            compareBy<Artist> { if (isUnknownArtistName(it.name)) 1 else 0 }
                .thenByDescending { it.albumCount }
                .thenByDescending { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
    }
}

internal fun computeGenresProjection(
    genres: List<Genre>,
    query: String,
    isBlankQuery: Boolean,
    genreSortMode: GenreSortMode,
    unknownGenreLabel: String,
): List<Genre> {
    if (isBlankQuery && genreSortMode == GenreSortMode.NAME_AZ) return genres
    val genreList = if (isBlankQuery) genres else genres.filter {
        val genreLabel = if (isUnknownGenreName(it.name)) unknownGenreLabel else it.name
        genreLabel.contains(query, ignoreCase = true)
    }
    return when (genreSortMode) {
        GenreSortMode.NAME_AZ -> genreList.sortedWith(
            compareBy<Genre> { if (isUnknownGenreName(it.name)) 1 else 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        GenreSortMode.NAME_ZA -> genreList.sortedWith(
            compareBy<Genre> { if (isUnknownGenreName(it.name)) 1 else 0 }
                .thenByDescending(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        GenreSortMode.SONG_COUNT_DESC -> genreList.sortedWith(
            compareBy<Genre> { if (isUnknownGenreName(it.name)) 1 else 0 }
                .thenByDescending { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        GenreSortMode.SONG_COUNT_ASC -> genreList.sortedWith(
            compareBy<Genre> { if (isUnknownGenreName(it.name)) 1 else 0 }
                .thenBy { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
    }
}

internal fun computeYearsProjection(
    yearGroups: List<YearGroup>,
    query: String,
    isBlankQuery: Boolean,
    yearSortMode: YearSortMode,
    unknownYearLabel: String,
): List<YearGroup> {
    if (isBlankQuery && yearSortMode == YearSortMode.YEAR_DESC) return yearGroups
    val yearList = if (isBlankQuery) yearGroups else yearGroups.filter {
        val yStr = if (it.year > 0) it.year.toString() else unknownYearLabel
        yStr.contains(query, ignoreCase = true)
    }
    return when (yearSortMode) {
        YearSortMode.YEAR_DESC -> yearList.sortedWith(
            compareBy<YearGroup> { if (it.year <= 0) 1 else 0 }
                .thenByDescending { it.year },
        )
        YearSortMode.YEAR_ASC -> yearList.sortedWith(
            compareBy<YearGroup> { if (it.year <= 0) 1 else 0 }
                .thenBy { it.year },
        )
        YearSortMode.SONG_COUNT_DESC -> yearList.sortedWith(
            compareBy<YearGroup> { if (it.year <= 0) 1 else 0 }
                .thenByDescending { it.songCount }
                .thenByDescending { it.year },
        )
        YearSortMode.SONG_COUNT_ASC -> yearList.sortedWith(
            compareBy<YearGroup> { if (it.year <= 0) 1 else 0 }
                .thenBy { it.songCount }
                .thenByDescending { it.year },
        )
    }
}

internal fun computeFoldersProjection(
    folders: List<Folder>,
    query: String,
    isBlankQuery: Boolean,
    folderSortMode: FolderSortMode,
): List<Folder> {
    if (isBlankQuery && folderSortMode == FolderSortMode.NAME_AZ) return folders
    val folderList = if (isBlankQuery) folders else folders.filter {
        it.name.contains(query, ignoreCase = true) ||
            it.path.contains(query, ignoreCase = true)
    }
    return when (folderSortMode) {
        FolderSortMode.NAME_AZ -> folderList.sortedWith(
            compareBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        FolderSortMode.NAME_ZA -> folderList.sortedWith(
            compareByDescending<Folder, String>(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        FolderSortMode.SONG_COUNT_DESC -> folderList.sortedWith(
            compareByDescending<Folder> { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        FolderSortMode.PATH_AZ -> folderList.sortedWith(
            compareBy(NATURAL_TEXT_COMPARATOR) { it.path },
        )
    }
}

internal fun playlistSystemRank(playlist: Playlist): Int = when {
    playlist.id == MusicDbHelper.FAVORITES_PLAYLIST_ID -> 0
    playlist.id == MusicDbHelper.HISTORY_PLAYLIST_ID -> 1
    playlist.isSystem -> 2
    else -> 3
}

internal fun computePlaylistsProjection(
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
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        PlaylistSortMode.NAME_AZ -> playlistList.sortedWith(
            compareBy<Playlist>(::playlistSystemRank)
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        PlaylistSortMode.NAME_ZA -> playlistList.sortedWith(
            compareBy<Playlist>(::playlistSystemRank)
                .thenByDescending(NATURAL_TEXT_COMPARATOR) { it.name },
        )
        PlaylistSortMode.SONG_COUNT_DESC -> playlistList.sortedWith(
            compareBy<Playlist>(::playlistSystemRank)
                .thenByDescending { it.songCount }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.name },
        )
    }
}
