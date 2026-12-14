/**
 * SubDetailScreens — Collection detail screens for Artist, Folder, Genre, Year, and Playlist.
 *
 * @remarks
 * All five destinations delegate layout, sorting, fast scrolling, and track action sheets to
 * [SubDetailScaffold] so portrait and landscape split-pane behaviors stay uniform across the
 * library without duplicating scaffold and scrollbar plumbing.
 *
 * @see AlbumDetailScreen
 * @see MusicLibraryScreen
 * @see LibraryActionBar
 * @see SongActionBottomSheet
 */
package com.quandot.musicplayer.feature.library.ui

// External SDK / Jetpack / third-party libraries
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.audio.SongQualityBadge
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.ArtistAvatarImage
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.isUnknownGenreName
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.common.localizedGenreName
import com.quandot.musicplayer.core.common.localizedPlaylistName

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SongSortOption
import com.quandot.musicplayer.core.model.YearGroup
import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.feature.library.ui.components.LibraryActionBar
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.feature.library.ui.components.SongQualityBadgePill


// ═══ Constants & Shapes ═══
private const val DEFAULT_STORAGE_PATH = "/Bộ nhớ"
private const val SUBDETAIL_SYNC_FILTER_THRESHOLD = 250

private val DETAIL_ICON_SHAPE = RoundedCornerShape(16.dp)
private val DETAIL_ALBUM_CARD_SHAPE = RoundedCornerShape(10.dp)
private val DETAIL_DIALOG_SHAPE = RoundedCornerShape(28.dp)
private val DETAIL_FAVORITES_BRUSH = Brush.linearGradient(listOf(Color(0xFFFF512F), Color(0xFFDD2476)))
private val DETAIL_HISTORY_BRUSH = Brush.linearGradient(listOf(Color(0xFF4F46E5), Color(0xFF0EA5E9)))
private val HISTORY_ACCENT_COLOR = Color(0xFF0EA5E9)

private val ARTIST_SORT_OPTIONS = listOf(
    SongSortOption.TITLE_AZ,
    SongSortOption.TITLE_ZA,
    SongSortOption.ALBUM,
    SongSortOption.YEAR,
    SongSortOption.DATE_ADDED,
    SongSortOption.DURATION,
)
private val GENRE_SORT_OPTIONS = listOf(
    SongSortOption.TITLE_AZ,
    SongSortOption.TITLE_ZA,
    SongSortOption.ARTIST,
    SongSortOption.ALBUM,
    SongSortOption.YEAR,
    SongSortOption.DATE_ADDED,
    SongSortOption.DURATION,
)
private val YEAR_SORT_OPTIONS = listOf(
    SongSortOption.TITLE_AZ,
    SongSortOption.TITLE_ZA,
    SongSortOption.ARTIST,
    SongSortOption.ALBUM,
    SongSortOption.DATE_ADDED,
    SongSortOption.DURATION,
)
private val PLAYLIST_SORT_OPTIONS = listOf(
    SongSortOption.PLAYLIST_ORDER,
    SongSortOption.TITLE_AZ,
    SongSortOption.TITLE_ZA,
    SongSortOption.ARTIST,
    SongSortOption.ALBUM,
    SongSortOption.DATE_ADDED,
    SongSortOption.DURATION,
)
private val HISTORY_SORT_OPTIONS = listOf(
    SongSortOption.RECENTLY_PLAYED,
    SongSortOption.TITLE_AZ,
    SongSortOption.TITLE_ZA,
    SongSortOption.ARTIST,
    SongSortOption.ALBUM,
    SongSortOption.DATE_ADDED,
    SongSortOption.DURATION,
)

@Immutable
private data class ArtistFilterData(
    val songs: List<Song> = emptyList(),
    val albums: List<Album> = emptyList(),
    val albumQualityBadges: Map<Long, SongQualityBadge> = emptyMap(),
    val isResolved: Boolean = false,
)

@Immutable
private data class FolderFilterData(
    val songs: List<Song> = emptyList(),
    val availableSortOptions: List<SongSortOption> = listOf(
        SongSortOption.TITLE_AZ,
        SongSortOption.TITLE_ZA,
        SongSortOption.FILE_NAME_AZ,
        SongSortOption.DATE_ADDED,
        SongSortOption.DURATION,
        SongSortOption.FILE_SIZE,
    ),
    val defaultSortOption: SongSortOption = SongSortOption.TITLE_AZ,
    val isResolved: Boolean = false,
)

@Immutable
private data class FilteredSongsData(
    val songs: List<Song> = emptyList(),
    val isResolved: Boolean = false,
)

// ═══ Collection Detail Screens ═══
/**
 * Artist detail screen showing an initial avatar, summary counts, horizontal album
 * strip, and all matching tracks.
 */
@Composable
fun ArtistDetailScreen(
    artist: Artist,
    viewModel: MusicViewModel,
    onBackClick: () -> Unit,
    onNavigateToAlbum: (Album) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isScreenVisible = LocalScreenVisible.current
    val allSongs by viewModel.allSongs.collectWhenActive(isScreenVisible)
    val allAlbums by viewModel.albums.collectWhenActive(isScreenVisible)

    val syncData = remember(allSongs, allAlbums, artist) {
        if (allSongs.size <= SUBDETAIL_SYNC_FILTER_THRESHOLD && allAlbums.size <= SUBDETAIL_SYNC_FILTER_THRESHOLD) {
            buildArtistFilterData(allSongs, allAlbums, artist)
        } else {
            null
        }
    }
    val asyncData by produceState(
        initialValue = ArtistFilterData(),
        allSongs,
        allAlbums,
        artist,
        syncData,
    ) {
        if (syncData == null) {
            value = withContext(AppDispatchers.backgroundWorker) {
                buildArtistFilterData(allSongs, allAlbums, artist)
            }
        }
    }
    val artistData = syncData ?: asyncData
    val artistSongs = artistData.songs
    val artistAlbums = artistData.albums
    val displaySongCount = if (artistData.isResolved) artistSongs.size else artist.songCount
    val displayAlbumCount = if (artistData.isResolved) artistAlbums.size else artist.albumCount
    val displayArtistName = localizedArtistName(artist.name)

    SubDetailScaffold(
        title = displayArtistName,
        onBackClick = onBackClick,
        songs = artistSongs,
        viewModel = viewModel,
        availableSortOptions = ARTIST_SORT_OPTIONS,
        defaultSortOption = SongSortOption.TITLE_AZ,
        headerContent = {
            val colorScheme = MaterialTheme.colorScheme
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ArtistAvatarImage(modifier = Modifier.size(84.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayArtistName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.artist_summary_format,
                            pluralStringResource(R.plurals.song_count, displaySongCount, displaySongCount),
                            pluralStringResource(R.plurals.album_count, displayAlbumCount, displayAlbumCount),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        extraContentAboveSongs = if (artistAlbums.isNotEmpty()) {
            {
                Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    Text(
                        text = stringResource(R.string.artist_albums_count_format, artistAlbums.size),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp),
                    ) {
                        items(
                            items = artistAlbums,
                            key = { it.id },
                            contentType = { "artist_album" },
                        ) { album ->
                            val onAlbumItemClick = remember(album.id, onNavigateToAlbum) {
                                { onNavigateToAlbum(album) }
                            }
                            Column(
                                modifier = Modifier
                                    .width(110.dp)
                                    .noRippleClickable(onClick = onAlbumItemClick),
                            ) {
                                Box(modifier = Modifier.size(110.dp)) {
                                    AlbumArtImage(
                                        album = album,
                                        icon = Icons.Default.Album,
                                        bucket = ArtResolutionBucket.CARD,
                                        shape = DETAIL_ALBUM_CARD_SHAPE,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    artistData.albumQualityBadges[album.id]?.let { badge ->
                                        SongQualityBadgePill(
                                            badge = badge,
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(5.dp),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = localizedAlbumName(album.title),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = pluralStringResource(R.plurals.song_count, album.songCount, album.songCount),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            null
        },
        modifier = modifier,
    )
}

/** Folder detail screen listing all tracks contained in the selected filesystem directory. */
@Composable
fun FolderDetailScreen(
    folder: Folder,
    viewModel: MusicViewModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isScreenVisible = LocalScreenVisible.current
    val allSongs by viewModel.allSongs.collectWhenActive(isScreenVisible)

    val syncData = remember(allSongs, folder) {
        if (allSongs.size <= SUBDETAIL_SYNC_FILTER_THRESHOLD) buildFolderFilterData(allSongs, folder) else null
    }
    val asyncData by produceState(
        initialValue = FolderFilterData(),
        allSongs,
        folder,
        syncData,
    ) {
        if (syncData == null) {
            value = withContext(AppDispatchers.backgroundWorker) {
                buildFolderFilterData(allSongs, folder)
            }
        }
    }
    val folderData = syncData ?: asyncData
    val folderSongs = folderData.songs
    val displaySongCount = if (folderData.isResolved) folderSongs.size else folder.songCount

    SubDetailScaffold(
        title = folder.name,
        onBackClick = onBackClick,
        songs = folderSongs,
        viewModel = viewModel,
        availableSortOptions = folderData.availableSortOptions,
        defaultSortOption = folderData.defaultSortOption,
        headerContent = {
            val colorScheme = MaterialTheme.colorScheme
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(colorScheme.secondaryContainer, DETAIL_ICON_SHAPE),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isWebDavPath(folder.path)) Icons.Outlined.Cloud else Icons.Default.Folder,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(34.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = folder.name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = folder.path,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = pluralStringResource(R.plurals.song_count, displaySongCount, displaySongCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.primary,
                    )
                }
            }
        },
        modifier = modifier,
    )
}

/** Genre detail screen grouping tracks by normalized genre metadata. */
@Composable
fun GenreDetailScreen(
    genre: Genre,
    viewModel: MusicViewModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isScreenVisible = LocalScreenVisible.current
    val allSongs by viewModel.allSongs.collectWhenActive(isScreenVisible)

    val syncData = remember(allSongs, genre) {
        if (allSongs.size <= SUBDETAIL_SYNC_FILTER_THRESHOLD) buildGenreSongs(allSongs, genre) else null
    }
    val asyncData by produceState(
        initialValue = FilteredSongsData(),
        allSongs,
        genre,
        syncData,
    ) {
        if (syncData == null) {
            value = withContext(AppDispatchers.backgroundWorker) {
                buildGenreSongs(allSongs, genre)
            }
        }
    }
    val genreData = syncData ?: asyncData
    val genreSongs = genreData.songs
    val displaySongCount = if (genreData.isResolved) genreSongs.size else genre.songCount
    val displayGenreName = localizedGenreName(genre.name)

    SubDetailScaffold(
        title = displayGenreName,
        onBackClick = onBackClick,
        songs = genreSongs,
        viewModel = viewModel,
        availableSortOptions = GENRE_SORT_OPTIONS,
        defaultSortOption = SongSortOption.TITLE_AZ,
        headerContent = {
            val colorScheme = MaterialTheme.colorScheme
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(colorScheme.primaryContainer, DETAIL_ICON_SHAPE),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(34.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayGenreName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = pluralStringResource(R.plurals.song_count, displaySongCount, displaySongCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        modifier = modifier,
    )
}

/** Release-year detail screen listing tracks matching the selected year bucket. */
@Composable
fun YearDetailScreen(
    yearGroup: YearGroup,
    viewModel: MusicViewModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isScreenVisible = LocalScreenVisible.current
    val allSongs by viewModel.allSongs.collectWhenActive(isScreenVisible)

    val syncData = remember(allSongs, yearGroup) {
        if (allSongs.size <= SUBDETAIL_SYNC_FILTER_THRESHOLD) buildYearSongs(allSongs, yearGroup) else null
    }
    val asyncData by produceState(
        initialValue = FilteredSongsData(),
        allSongs,
        yearGroup,
        syncData,
    ) {
        if (syncData == null) {
            value = withContext(AppDispatchers.backgroundWorker) {
                buildYearSongs(allSongs, yearGroup)
            }
        }
    }
    val yearData = syncData ?: asyncData
    val yearSongs = yearData.songs
    val displaySongCount = if (yearData.isResolved) yearSongs.size else yearGroup.songCount
    val yearTitle = if (yearGroup.year > 0) {
        stringResource(R.string.year_title_format, yearGroup.year)
    } else {
        stringResource(R.string.year_unknown)
    }

    SubDetailScaffold(
        title = yearTitle,
        onBackClick = onBackClick,
        songs = yearSongs,
        viewModel = viewModel,
        availableSortOptions = YEAR_SORT_OPTIONS,
        defaultSortOption = SongSortOption.TITLE_AZ,
        headerContent = {
            val colorScheme = MaterialTheme.colorScheme
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(colorScheme.secondaryContainer, DETAIL_ICON_SHAPE),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.CalendarToday,
                        contentDescription = null,
                        tint = colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(32.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = yearTitle,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = pluralStringResource(R.plurals.song_count, displaySongCount, displaySongCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        modifier = modifier,
    )
}

/**
 * Playlist detail screen supporting track removal and, for user-created playlists,
 * playlist deletion.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    playlist: Playlist,
    viewModel: MusicViewModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isScreenVisible = LocalScreenVisible.current
    val allSongs by viewModel.allSongs.collectWhenActive(isScreenVisible)
    val favoriteSongIds by viewModel.favoriteSongIds.collectWhenActive(isScreenVisible)
    val isHistory = playlist.id == MusicDbHelper.HISTORY_PLAYLIST_ID
    val isFavorites = playlist.isSystem && !isHistory

    var playlistSongs by remember(playlist.id) { mutableStateOf<List<Song>>(emptyList()) }
    var isResolved by remember(playlist.id) { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }

    // Keep History track order stable while viewing so tapping tracks does not jump rows 300ms later
    LaunchedEffect(
        playlist.id,
        if (isHistory) 0 else playlist.songCount,
        if (isFavorites) favoriteSongIds else emptySet(),
        allSongs,
    ) {
        playlistSongs = viewModel.getSongsForPlaylist(playlist.id)
        isResolved = true
    }

    val displaySongCount = if (isResolved) playlistSongs.size else playlist.songCount
    val displayPlaylistName = localizedPlaylistName(playlist.name, playlist.isSystem, playlist.id)

    SubDetailScaffold(
        title = displayPlaylistName,
        onBackClick = onBackClick,
        songs = playlistSongs,
        viewModel = viewModel,
        availableSortOptions = if (isHistory) HISTORY_SORT_OPTIONS else PLAYLIST_SORT_OPTIONS,
        defaultSortOption = if (isHistory) SongSortOption.RECENTLY_PLAYED else SongSortOption.PLAYLIST_ORDER,
        headerContent = {
            val colorScheme = MaterialTheme.colorScheme
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when {
                    isHistory -> Box(
                        modifier = Modifier
                            .size(72.dp)
                            .background(DETAIL_HISTORY_BRUSH, DETAIL_ICON_SHAPE),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    isFavorites -> Box(
                        modifier = Modifier
                            .size(72.dp)
                            .background(DETAIL_FAVORITES_BRUSH, DETAIL_ICON_SHAPE),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Favorite,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    else -> Box(
                        modifier = Modifier
                            .size(72.dp)
                            .background(colorScheme.primaryContainer, DETAIL_ICON_SHAPE),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = null,
                            tint = colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayPlaylistName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            when {
                                isHistory -> R.string.playlist_history_desc
                                isFavorites -> R.string.playlist_fav_desc
                                else -> R.string.playlist_custom_desc
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = pluralStringResource(R.plurals.song_count, displaySongCount, displaySongCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            isHistory -> HISTORY_ACCENT_COLOR
                            isFavorites -> FAVORITES_ACCENT_COLOR
                            else -> colorScheme.primary
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
        topBarActions = {
            if (!playlist.isSystem || isHistory) {
                CircleIconButton(
                    onClick = { showDeleteConfirmDialog = true },
                    icon = Icons.Default.DeleteOutline,
                    contentDescription = stringResource(if (isHistory) R.string.action_clear else R.string.action_delete),
                    contentColor = MaterialTheme.colorScheme.error,
                )
            }
        },
        onRemoveSong = { songToRemove ->
            if (isHistory) {
                viewModel.removeSongFromPlaybackHistory(songToRemove.id)
                playlistSongs = playlistSongs.filterNot { it.id == songToRemove.id }
                Toast.makeText(context, context.getString(R.string.history_removed_song_toast), Toast.LENGTH_SHORT).show()
            } else {
                viewModel.removeSongFromPlaylist(playlist.id, songToRemove.id)
                playlistSongs = playlistSongs.filterNot { it.id == songToRemove.id }
                Toast.makeText(context, context.getString(R.string.playlist_removed_song_toast), Toast.LENGTH_SHORT).show()
            }
        },
        removeSongLabel = if (isHistory) stringResource(R.string.song_action_remove_history) else null,
        modifier = modifier,
    )

    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            modifier = Modifier.appDialogWidth(),
            properties = APP_DIALOG_PROPERTIES,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = DETAIL_DIALOG_SHAPE,
            title = {
                Text(
                    stringResource(if (isHistory) R.string.history_clear_title else R.string.playlist_delete_title),
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    if (isHistory) {
                        stringResource(R.string.history_clear_msg)
                    } else {
                        stringResource(R.string.playlist_delete_msg, playlist.name)
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (isHistory) {
                            viewModel.clearPlaybackHistory()
                            playlistSongs = emptyList()
                            showDeleteConfirmDialog = false
                            Toast.makeText(context, context.getString(R.string.history_cleared_toast), Toast.LENGTH_SHORT).show()
                        } else {
                            viewModel.deletePlaylist(playlist.id)
                            showDeleteConfirmDialog = false
                            onBackClick()
                        }
                    },
                ) {
                    Text(
                        stringResource(if (isHistory) R.string.action_clear else R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

// ═══ Private Filter Helpers ═══

private fun buildArtistFilterData(
    allSongs: List<Song>,
    allAlbums: List<Album>,
    artist: Artist,
): ArtistFilterData {
    val targetArtist = artist.name.trim()
    val isUnknownTarget = isUnknownArtistName(targetArtist)
    val songs = allSongs.filter { song ->
        if (isUnknownTarget) isUnknownArtistName(song.artist) else song.artist.trim() == targetArtist
    }
    val albumIdsFromSongs = HashSet<Long>(songs.size)
    for (i in songs.indices) {
        albumIdsFromSongs.add(songs[i].albumId)
    }
    val albums = allAlbums.filter { album ->
        album.id in albumIdsFromSongs ||
            if (isUnknownTarget) isUnknownArtistName(album.artist) else album.artist.trim() == targetArtist
    }
    val targetAlbumIds = HashSet<Long>(albums.size)
    for (i in albums.indices) {
        targetAlbumIds.add(albums[i].id)
    }
    val albumQualityBadges = AudioSpecsHelper.resolveUniformAlbumQualityBadges(allSongs, targetAlbumIds)
    return ArtistFilterData(
        songs = songs,
        albums = albums,
        albumQualityBadges = albumQualityBadges,
        isResolved = true,
    )
}

private fun buildFolderFilterData(allSongs: List<Song>, folder: Folder): FolderFilterData {
    val songs = allSongs.filter { matchesFolderPath(it.path, folder.path) }
    var hasAnyTrackNumber = false
    var firstArtist: String? = null
    var hasMultipleArtists = false
    for (i in songs.indices) {
        val song = songs[i]
        if (song.trackNumber > 0) hasAnyTrackNumber = true
        if (!hasMultipleArtists) {
            val trimmed = song.artist.trim()
            if (trimmed.isNotEmpty()) {
                if (firstArtist == null) {
                    firstArtist = trimmed
                } else if (firstArtist != trimmed) {
                    hasMultipleArtists = true
                }
            }
        }
    }
    val defaultSortOption = if (hasAnyTrackNumber) SongSortOption.TRACK_NUMBER else SongSortOption.TITLE_AZ
    val availableSortOptions = buildList {
        if (hasAnyTrackNumber) add(SongSortOption.TRACK_NUMBER)
        add(SongSortOption.TITLE_AZ)
        add(SongSortOption.TITLE_ZA)
        add(SongSortOption.FILE_NAME_AZ)
        if (hasMultipleArtists) add(SongSortOption.ARTIST)
        add(SongSortOption.DATE_ADDED)
        add(SongSortOption.DURATION)
        add(SongSortOption.FILE_SIZE)
    }
    return FolderFilterData(
        songs = songs,
        availableSortOptions = availableSortOptions,
        defaultSortOption = defaultSortOption,
        isResolved = true,
    )
}

private fun matchesFolderPath(songPath: String, targetFolderPath: String): Boolean {
    val slashIdx = songPath.lastIndexOf('/')
    if (slashIdx <= 0) return targetFolderPath == DEFAULT_STORAGE_PATH
    return targetFolderPath.length == slashIdx &&
        songPath.regionMatches(0, targetFolderPath, 0, slashIdx)
}

private fun buildGenreSongs(allSongs: List<Song>, genre: Genre): FilteredSongsData {
    val isUnknownTarget = isUnknownGenreName(genre.name)
    val songs = allSongs.filter { song ->
        if (isUnknownTarget) isUnknownGenreName(song.genre)
        else song.genre.trim().equals(genre.name, ignoreCase = true)
    }
    return FilteredSongsData(songs = songs, isResolved = true)
}

private fun buildYearSongs(allSongs: List<Song>, yearGroup: YearGroup): FilteredSongsData = FilteredSongsData(
    songs = allSongs.filter { it.year == yearGroup.year },
    isResolved = true,
)
