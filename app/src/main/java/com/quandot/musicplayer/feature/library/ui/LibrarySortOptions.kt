/**
 * LibrarySortOptions — Tab sorting modes, localized string label extensions, and processed library state.
 *
 * @remarks
 * Defines sort mode enums for all library tabs (Albums, Artists, Genres, Years, Folders, Playlists)
 * and provides Composable localized label extensions (`.localizedLabel()`) backed by localized string resources.
 *
 * @see MusicLibraryScreen
 * @see SortOption
 */
package com.quandot.musicplayer.feature.library.ui

// External SDK / Jetpack / third-party libraries
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.SongQualityBadge

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.AlbumSortOption
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SongSortOption
import com.quandot.musicplayer.core.model.SortOption
import com.quandot.musicplayer.core.model.YearGroup
import com.quandot.musicplayer.feature.library.domain.localizedLabel

// ═══ Duration Constants ═══
private const val MS_PER_MINUTE = 60_000L
private const val MINUTES_PER_HOUR = 60L

// ═══ Tab Sort Enums ═══

internal enum class AlbumListSortMode {
    TITLE_AZ,
    TITLE_ZA,
    ARTIST,
    YEAR_DESC,
    YEAR_ASC,
    SONG_COUNT_DESC
}

internal enum class ArtistSortMode {
    NAME_AZ,
    NAME_ZA,
    SONG_COUNT_DESC,
    ALBUM_COUNT_DESC
}

internal enum class GenreSortMode {
    NAME_AZ,
    NAME_ZA,
    SONG_COUNT_DESC,
    SONG_COUNT_ASC
}

internal enum class YearSortMode {
    YEAR_DESC,
    YEAR_ASC,
    SONG_COUNT_DESC,
    SONG_COUNT_ASC
}

internal enum class FolderSortMode {
    NAME_AZ,
    NAME_ZA,
    SONG_COUNT_DESC,
    PATH_AZ
}

internal enum class PlaylistSortMode {
    DATE_CREATED_DESC,
    NAME_AZ,
    NAME_ZA,
    SONG_COUNT_DESC
}

// ═══ Processed Library Data Holder ═══

internal data class LibraryProcessedData(
    val filteredSongs: List<Song> = emptyList(),
    val sortedSongs: List<Song> = emptyList(),
    val filteredAlbums: List<Album> = emptyList(),
    val albumQualityBadges: Map<Long, SongQualityBadge> = emptyMap(),
    val filteredArtists: List<Artist> = emptyList(),
    val filteredGenres: List<Genre> = emptyList(),
    val filteredYears: List<YearGroup> = emptyList(),
    val filteredFolders: List<Folder> = emptyList(),
    val filteredPlaylists: List<Playlist> = emptyList(),
    val songsDurationMs: Long = 0L,
)

// ═══ Localized Label Extensions ═══

@Composable
internal fun localizedTotalDuration(totalDurationMs: Long): String {
    val totalMinutes = (totalDurationMs / MS_PER_MINUTE).coerceAtLeast(0L)
    val hours = totalMinutes / MINUTES_PER_HOUR
    val minutes = totalMinutes % MINUTES_PER_HOUR
    return if (hours > 0L) {
        stringResource(R.string.duration_hours_minutes, hours, minutes)
    } else {
        stringResource(R.string.duration_minutes, minutes)
    }
}

@Composable
internal fun SortOption.localizedLabel(): String = when (this) {
    SortOption.TITLE_AZ -> stringResource(R.string.sort_option_title_az)
    SortOption.TITLE_ZA -> stringResource(R.string.sort_option_title_za)
    SortOption.DATE_ADDED -> stringResource(R.string.sort_option_date_added)
    SortOption.DURATION -> stringResource(R.string.sort_option_duration)
    SortOption.ARTIST -> stringResource(R.string.sort_option_artist)
    SortOption.ALBUM -> stringResource(R.string.sort_option_album)
    SortOption.YEAR -> stringResource(R.string.sort_option_year)
}

@Composable
internal fun AlbumSortOption.localizedLabel(): String = when (this) {
    AlbumSortOption.TRACK_NUMBER -> stringResource(R.string.sort_option_track_number)
    AlbumSortOption.TITLE_AZ -> stringResource(R.string.sort_option_title_az)
    AlbumSortOption.TITLE_ZA -> stringResource(R.string.sort_option_title_za)
    AlbumSortOption.ARTIST -> stringResource(R.string.sort_option_artist)
    AlbumSortOption.DATE_ADDED -> stringResource(R.string.sort_option_date_added)
    AlbumSortOption.DURATION -> stringResource(R.string.sort_option_duration)
}

@Composable
internal fun AlbumListSortMode.localizedLabel(): String = when (this) {
    AlbumListSortMode.TITLE_AZ -> stringResource(R.string.common_sort_name_az)
    AlbumListSortMode.TITLE_ZA -> stringResource(R.string.common_sort_name_za)
    AlbumListSortMode.ARTIST -> stringResource(R.string.sort_option_artist)
    AlbumListSortMode.YEAR_DESC -> stringResource(R.string.sort_option_year_desc)
    AlbumListSortMode.YEAR_ASC -> stringResource(R.string.sort_option_year_asc)
    AlbumListSortMode.SONG_COUNT_DESC -> stringResource(R.string.common_sort_count_desc)
}

@Composable
internal fun ArtistSortMode.localizedLabel(): String = when (this) {
    ArtistSortMode.NAME_AZ -> stringResource(R.string.common_sort_name_az)
    ArtistSortMode.NAME_ZA -> stringResource(R.string.common_sort_name_za)
    ArtistSortMode.SONG_COUNT_DESC -> stringResource(R.string.common_sort_count_desc)
    ArtistSortMode.ALBUM_COUNT_DESC -> stringResource(R.string.common_sort_album_count_desc)
}

@Composable
internal fun GenreSortMode.localizedLabel(): String = when (this) {
    GenreSortMode.NAME_AZ -> stringResource(R.string.common_sort_name_az)
    GenreSortMode.NAME_ZA -> stringResource(R.string.common_sort_name_za)
    GenreSortMode.SONG_COUNT_DESC -> stringResource(R.string.common_sort_count_desc)
    GenreSortMode.SONG_COUNT_ASC -> stringResource(R.string.common_sort_count_asc)
}

@Composable
internal fun YearSortMode.localizedLabel(): String = when (this) {
    YearSortMode.YEAR_DESC -> stringResource(R.string.sort_option_year_desc)
    YearSortMode.YEAR_ASC -> stringResource(R.string.sort_option_year_asc)
    YearSortMode.SONG_COUNT_DESC -> stringResource(R.string.common_sort_count_desc)
    YearSortMode.SONG_COUNT_ASC -> stringResource(R.string.common_sort_count_asc)
}

@Composable
internal fun FolderSortMode.localizedLabel(): String = when (this) {
    FolderSortMode.NAME_AZ -> stringResource(R.string.common_sort_name_az)
    FolderSortMode.NAME_ZA -> stringResource(R.string.common_sort_name_za)
    FolderSortMode.SONG_COUNT_DESC -> stringResource(R.string.common_sort_count_desc)
    FolderSortMode.PATH_AZ -> stringResource(R.string.common_sort_path_az)
}

@Composable
internal fun PlaylistSortMode.localizedLabel(): String = when (this) {
    PlaylistSortMode.DATE_CREATED_DESC -> stringResource(R.string.sort_option_date_created)
    PlaylistSortMode.NAME_AZ -> stringResource(R.string.common_sort_name_az)
    PlaylistSortMode.NAME_ZA -> stringResource(R.string.common_sort_name_za)
    PlaylistSortMode.SONG_COUNT_DESC -> stringResource(R.string.common_sort_count_desc)
}

@Composable
internal fun SongSortOption.localizedLabel(): String = when (this) {
    SongSortOption.PLAYLIST_ORDER -> stringResource(R.string.sort_option_playlist_order)
    SongSortOption.RECENTLY_PLAYED -> stringResource(R.string.sort_option_date_added)
    SongSortOption.TRACK_NUMBER -> stringResource(R.string.sort_option_track_number)
    SongSortOption.TITLE_AZ -> stringResource(R.string.sort_option_title_az)
    SongSortOption.TITLE_ZA -> stringResource(R.string.sort_option_title_za)
    SongSortOption.FILE_NAME_AZ -> stringResource(R.string.sort_option_file_name_az)
    SongSortOption.ARTIST -> stringResource(R.string.sort_option_artist)
    SongSortOption.ALBUM -> stringResource(R.string.sort_option_album)
    SongSortOption.YEAR -> stringResource(R.string.sort_option_year)
    SongSortOption.DATE_ADDED -> stringResource(R.string.sort_option_date_added)
    SongSortOption.DURATION -> stringResource(R.string.sort_option_duration)
    SongSortOption.FILE_SIZE -> stringResource(R.string.sort_option_file_size)
}
