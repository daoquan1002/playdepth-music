/** SubDetailScreens — Collection detail screens for Artist, Folder, Genre, Year, and Playlist. */
package com.quandot.musicplayer.feature.library.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.SongQualityBadge
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.isUnknownGenreName
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.common.localizedGenreName
import com.quandot.musicplayer.core.common.localizedPlaylistName
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.ArtistAvatarImage
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.LazyListArtPrefetchEffect
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.components.moveDraftListItem
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.components.removeSongFromDraftList
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.ThemedArtworkIcon
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.themedDrawableRes
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SongSortOption
import com.quandot.musicplayer.core.model.YearGroup
import com.quandot.musicplayer.feature.library.ui.components.SongQualityBadgePill

// ═══ Constants & Models ═══
internal const val DEFAULT_STORAGE_PATH = "/Bộ nhớ"

internal const val SUBDETAIL_SYNC_FILTER_THRESHOLD = 250

internal val DETAIL_ICON_SHAPE = RoundedCornerShape(16.dp)

internal val DETAIL_ALBUM_CARD_SHAPE = RoundedCornerShape(10.dp)

internal val DETAIL_DIALOG_SHAPE = RoundedCornerShape(28.dp)

internal val HISTORY_ACCENT_COLOR = Color(0xFF0EA5E9)

internal val ARTIST_SORT_OPTIONS = listOf(
    SongSortOption.TITLE_AZ,
    SongSortOption.TITLE_ZA,
    SongSortOption.ALBUM,
    SongSortOption.YEAR,
    SongSortOption.DATE_ADDED,
    SongSortOption.DURATION,
)

internal val GENRE_SORT_OPTIONS = listOf(
    SongSortOption.TITLE_AZ,
    SongSortOption.TITLE_ZA,
    SongSortOption.ARTIST,
    SongSortOption.ALBUM,
    SongSortOption.YEAR,
    SongSortOption.DATE_ADDED,
    SongSortOption.DURATION,
)

internal val YEAR_SORT_OPTIONS = listOf(
    SongSortOption.TITLE_AZ,
    SongSortOption.TITLE_ZA,
    SongSortOption.ARTIST,
    SongSortOption.ALBUM,
    SongSortOption.DATE_ADDED,
    SongSortOption.DURATION,
)

internal val PLAYLIST_SORT_OPTIONS = listOf(
    SongSortOption.PLAYLIST_ORDER,
    SongSortOption.TITLE_AZ,
    SongSortOption.TITLE_ZA,
    SongSortOption.ARTIST,
    SongSortOption.ALBUM,
    SongSortOption.DATE_ADDED,
    SongSortOption.DURATION,
)

internal val HISTORY_SORT_OPTIONS = listOf(
    SongSortOption.RECENTLY_PLAYED,
    SongSortOption.MOST_PLAYED,
    SongSortOption.LEAST_PLAYED,
    SongSortOption.TITLE_AZ,
    SongSortOption.TITLE_ZA,
    SongSortOption.ARTIST,
    SongSortOption.ALBUM,
    SongSortOption.DURATION,
)

@Immutable
internal data class ArtistFilterData(
    val songs: List<Song> = emptyList(),
    val albums: List<Album> = emptyList(),
    val albumQualityBadges: Map<Long, SongQualityBadge> = emptyMap(),
    val isResolved: Boolean = false,
)

@Immutable
internal data class FolderFilterData(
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
internal data class FilteredSongsData(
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

    val artistData = rememberSubDetailFilter(
        key1 = allSongs,
        key2 = allAlbums,
        key3 = artist,
        initialValue = ArtistFilterData(),
        canSync = allSongs.size <= SUBDETAIL_SYNC_FILTER_THRESHOLD && allAlbums.size <= SUBDETAIL_SYNC_FILTER_THRESHOLD,
        compute = { buildArtistFilterData(allSongs, allAlbums, artist) },
    )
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
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.artist_summary_format,
                            pluralStringResource(R.plurals.song_count, displaySongCount, displaySongCount),
                            pluralStringResource(R.plurals.album_count, displayAlbumCount, displayAlbumCount),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    val albumRowState = rememberLazyListState()
                    LazyListArtPrefetchEffect(
                        listState = albumRowState,
                        itemCount = artistAlbums.size,
                        bucket = ArtResolutionBucket.CARD,
                        aheadCount = 8,
                        behindCount = 4,
                        stepThreshold = 3,
                        requestAtIndex = { idx -> artistAlbums.getOrNull(idx)?.toAlbumArtRequest() },
                    )
                    LazyRow(
                        state = albumRowState,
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
    val folderData = rememberSubDetailFilter(
        key1 = allSongs,
        key2 = folder,
        initialValue = FolderFilterData(),
        canSync = allSongs.size <= SUBDETAIL_SYNC_FILTER_THRESHOLD,
        compute = { buildFolderFilterData(allSongs, folder) },
    )
    val displaySongCount = if (folderData.isResolved) folderData.songs.size else folder.songCount

    SubDetailScaffold(
        title = folder.name,
        onBackClick = onBackClick,
        songs = folderData.songs,
        viewModel = viewModel,
        availableSortOptions = folderData.availableSortOptions,
        defaultSortOption = folderData.defaultSortOption,
        headerContent = {
            DetailIconHeader(
                iconRes = themedDrawableRes(R.drawable.ic_folder, R.drawable.ic_folder_light, R.drawable.ic_folder_mono),
                title = folder.name,
                subtitle = folder.path,
                songCount = displaySongCount,
            )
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
    val genreData = rememberSubDetailFilter(
        key1 = allSongs,
        key2 = genre,
        initialValue = FilteredSongsData(),
        canSync = allSongs.size <= SUBDETAIL_SYNC_FILTER_THRESHOLD,
        compute = { buildGenreSongs(allSongs, genre) },
    )
    val displaySongCount = if (genreData.isResolved) genreData.songs.size else genre.songCount
    val displayGenreName = localizedGenreName(genre.name)

    SubDetailScaffold(
        title = displayGenreName,
        onBackClick = onBackClick,
        songs = genreData.songs,
        viewModel = viewModel,
        availableSortOptions = GENRE_SORT_OPTIONS,
        defaultSortOption = SongSortOption.TITLE_AZ,
        headerContent = {
            DetailIconHeader(
                iconRes = themedDrawableRes(R.drawable.ic_genre, R.drawable.ic_genre_light, R.drawable.ic_genre_mono),
                title = displayGenreName,
                songCount = displaySongCount,
                songCountAsTitleSubtitle = true,
            )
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
    val yearData = rememberSubDetailFilter(
        key1 = allSongs,
        key2 = yearGroup,
        initialValue = FilteredSongsData(),
        canSync = allSongs.size <= SUBDETAIL_SYNC_FILTER_THRESHOLD,
        compute = { buildYearSongs(allSongs, yearGroup) },
    )
    val displaySongCount = if (yearData.isResolved) yearData.songs.size else yearGroup.songCount
    val yearTitle = if (yearGroup.year > 0) {
        stringResource(R.string.year_title_format, yearGroup.year)
    } else {
        stringResource(R.string.year_unknown)
    }

    SubDetailScaffold(
        title = yearTitle,
        onBackClick = onBackClick,
        songs = yearData.songs,
        viewModel = viewModel,
        availableSortOptions = YEAR_SORT_OPTIONS,
        defaultSortOption = SongSortOption.TITLE_AZ,
        headerContent = {
            DetailIconHeader(
                iconRes = themedDrawableRes(R.drawable.ic_year, R.drawable.ic_year_light, R.drawable.ic_year_mono),
                title = yearTitle,
                songCount = displaySongCount,
                songCountAsTitleSubtitle = true,
            )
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
    val resources = LocalResources.current
    val isScreenVisible = LocalScreenVisible.current
    val allSongs by viewModel.allSongs.collectWhenActive(isScreenVisible)
    val favoriteSongIds by viewModel.favoriteSongIds.collectWhenActive(isScreenVisible)
    val isHistory = playlist.id == MusicDbHelper.HISTORY_PLAYLIST_ID
    val isFavorites = playlist.isSystem && !isHistory
    val canEditPlaylist = !playlist.isSystem
    val coroutineScope = rememberCoroutineScope()

    var playlistSongs by remember(playlist.id) { mutableStateOf<List<Song>>(emptyList()) }
    var historyPlayCounts by remember(playlist.id) { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    var isResolved by remember(playlist.id) { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var isEditing by remember(playlist.id) { mutableStateOf(false) }
    var draftSongs by remember(playlist.id) { mutableStateOf<List<Song>>(emptyList()) }
    var isSavingEdit by remember(playlist.id) { mutableStateOf(false) }
    var sortResetTrigger by remember(playlist.id) { mutableIntStateOf(0) }

    BackHandler(enabled = canEditPlaylist && isEditing) {
        if (!isSavingEdit) {
            isEditing = false
            draftSongs = emptyList()
        }
    }

    LaunchedEffect(
        playlist.id,
        if (isHistory) 0 else playlist.songCount,
        if (isFavorites) favoriteSongIds else emptySet(),
        allSongs,
        isEditing,
    ) {
        if (isEditing) return@LaunchedEffect
        playlistSongs = viewModel.getSongsForPlaylist(playlist.id)
        if (isHistory) {
            historyPlayCounts = viewModel.getHistoryPlayCounts()
        }
        isResolved = true
    }

    val displayedSongs = if (isEditing) draftSongs else playlistSongs
    val displaySongCount = when {
        isEditing -> draftSongs.size
        isResolved -> playlistSongs.size
        else -> playlist.songCount
    }
    val displayPlaylistName = localizedPlaylistName(playlist.name, playlist.isSystem, playlist.id)
    val onEffectiveBackClick: () -> Unit = {
        if (canEditPlaylist && isEditing) {
            if (!isSavingEdit) {
                isEditing = false
                draftSongs = emptyList()
            }
        } else {
            onBackClick()
        }
    }

    SubDetailScaffold(
        title = displayPlaylistName,
        onBackClick = onEffectiveBackClick,
        songs = displayedSongs,
        viewModel = viewModel,
        availableSortOptions = if (isHistory) HISTORY_SORT_OPTIONS else PLAYLIST_SORT_OPTIONS,
        defaultSortOption = if (isHistory) SongSortOption.RECENTLY_PLAYED else SongSortOption.PLAYLIST_ORDER,
        headerContent = {
            DetailIconHeader(
                iconRes = when {
                    isHistory -> themedDrawableRes(
                        R.drawable.ic_history_playlist,
                        R.drawable.ic_history_playlist_light,
                        R.drawable.ic_history_playlist_mono,
                    )
                    isFavorites -> themedDrawableRes(
                        R.drawable.ic_favorite_playlist,
                        R.drawable.ic_favorite_playlist_light,
                        R.drawable.ic_favorite_playlist_mono,
                    )
                    else -> themedDrawableRes(
                        R.drawable.ic_playlist,
                        R.drawable.ic_playlist_light,
                        R.drawable.ic_playlist_mono,
                    )
                },
                title = displayPlaylistName,
                subtitle = stringResource(
                    when {
                        isHistory -> R.string.playlist_history_desc
                        isFavorites -> R.string.playlist_fav_desc
                        else -> R.string.playlist_custom_desc
                    },
                ),
                songCount = displaySongCount,
                songCountColor = when {
                    isHistory -> HISTORY_ACCENT_COLOR
                    isFavorites -> FAVORITES_ACCENT_COLOR
                    else -> MaterialTheme.colorScheme.primary
                },
                boldCount = true,
            )
        },
        topBarActions = {
            if (canEditPlaylist) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircleIconButton(
                        onClick = {
                            if (isSavingEdit) return@CircleIconButton
                            if (!isEditing) {
                                draftSongs = playlistSongs
                                isEditing = true
                            } else {
                                val originalIds = playlistSongs.map(Song::id)
                                val editedIds = draftSongs.map(Song::id)
                                if (editedIds == originalIds) {
                                    isEditing = false
                                    draftSongs = emptyList()
                                } else {
                                    isSavingEdit = true
                                    val savedSnapshot = draftSongs
                                    coroutineScope.launch {
                                        val saved = viewModel.updatePlaylistSongs(playlist.id, editedIds)
                                        isSavingEdit = false
                                        if (saved) {
                                            playlistSongs = savedSnapshot
                                            sortResetTrigger++
                                            Toast.makeText(
                                                context,
                                                resources.getString(R.string.playlist_saved_toast),
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                        isEditing = false
                                        draftSongs = emptyList()
                                    }
                                }
                            }
                        },
                        icon = if (isEditing) Icons.Default.Check else Icons.Default.Edit,
                        contentDescription = stringResource(
                            if (isEditing) R.string.playlist_edit_done else R.string.action_edit,
                        ),
                        enabled = !isSavingEdit && (isEditing || isResolved),
                        containerColor = if (isEditing) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        contentColor = if (isEditing) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                    CircleIconButton(
                        onClick = { showDeleteConfirmDialog = true },
                        icon = Icons.Default.DeleteOutline,
                        contentDescription = stringResource(R.string.action_delete),
                        enabled = !isEditing && !isSavingEdit,
                        contentColor = MaterialTheme.colorScheme.error,
                    )
                }
            } else if (isHistory) {
                CircleIconButton(
                    onClick = { showDeleteConfirmDialog = true },
                    icon = Icons.Default.DeleteOutline,
                    contentDescription = stringResource(R.string.action_clear),
                    contentColor = MaterialTheme.colorScheme.error,
                )
            }
        },
        onRemoveSong = { songToRemove ->
            if (isHistory) {
                viewModel.removeSongFromPlaybackHistory(songToRemove.id)
                playlistSongs = playlistSongs.filterNot { it.id == songToRemove.id }
                historyPlayCounts = historyPlayCounts - songToRemove.id
                Toast.makeText(context, resources.getString(R.string.history_removed_song_toast), Toast.LENGTH_SHORT).show()
            } else {
                viewModel.removeSongFromPlaylist(playlist.id, songToRemove.id)
                playlistSongs = playlistSongs.filterNot { it.id == songToRemove.id }
                Toast.makeText(context, resources.getString(R.string.playlist_removed_song_toast), Toast.LENGTH_SHORT).show()
            }
        },
        removeSongLabel = if (isHistory) stringResource(R.string.song_action_remove_history) else null,
        playCounts = if (isHistory) historyPlayCounts else null,
        isEditing = isEditing,
        onMoveEditingSong = { fromIdx, toIdx ->
            draftSongs = moveDraftListItem(draftSongs, fromIdx, toIdx)
        },
        onRemoveEditingSong = { songToRemove ->
            draftSongs = removeSongFromDraftList(draftSongs, songToRemove.id)
        },
        sortResetTrigger = sortResetTrigger,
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
                            historyPlayCounts = emptyMap()
                            showDeleteConfirmDialog = false
                            Toast.makeText(context, resources.getString(R.string.history_cleared_toast), Toast.LENGTH_SHORT).show()
                        } else {
                            viewModel.deletePlaylist(playlist.id)
                            showDeleteConfirmDialog = false
                            onBackClick()
                        }
                    },
                    shape = APP_DIALOG_BUTTON_SHAPE,
                ) {
                    Text(
                        stringResource(if (isHistory) R.string.action_clear else R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteConfirmDialog = false },
                    shape = APP_DIALOG_BUTTON_SHAPE,
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

// ═══ Shared Sub-Components & Filter Helpers ═══
@Composable
private fun <T> rememberSubDetailFilter(
    key1: Any?,
    key2: Any?,
    key3: Any? = Unit,
    initialValue: T,
    canSync: Boolean,
    compute: () -> T,
): T {
    val syncData = remember(key1, key2, key3) {
        if (canSync) compute() else null
    }
    val asyncData by produceState(
        initialValue = initialValue,
        key1,
        key2,
        key3,
        syncData,
    ) {
        if (syncData == null) {
            value = withContext(AppDispatchers.backgroundWorker) { compute() }
        }
    }
    return syncData ?: asyncData
}

@Composable
private fun DetailIconHeader(
    @DrawableRes iconRes: Int,
    title: String,
    songCount: Int,
    subtitle: String? = null,
    songCountAsTitleSubtitle: Boolean = false,
    songCountColor: Color = MaterialTheme.colorScheme.primary,
    boldCount: Boolean = false,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        DetailHeaderIcon(iconRes)

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.height(if (songCountAsTitleSubtitle) 4.dp else 2.dp))
            Text(
                text = pluralStringResource(R.plurals.song_count, songCount, songCount),
                style = if (songCountAsTitleSubtitle) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.labelSmall,
                color = if (songCountAsTitleSubtitle) colorScheme.onSurfaceVariant else songCountColor,
                fontWeight = if (boldCount) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}

@Composable
internal fun DetailHeaderIcon(@DrawableRes iconRes: Int) {
    ThemedArtworkIcon(
        iconRes = iconRes,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .size(72.dp)
            .clip(DETAIL_ICON_SHAPE),
    )
}

internal fun buildArtistFilterData(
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

internal fun buildFolderFilterData(allSongs: List<Song>, folder: Folder): FolderFilterData {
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

internal fun matchesFolderPath(songPath: String, targetFolderPath: String): Boolean {
    val slashIdx = songPath.lastIndexOf('/')
    if (slashIdx <= 0) return targetFolderPath == DEFAULT_STORAGE_PATH
    return targetFolderPath.length == slashIdx &&
        songPath.regionMatches(0, targetFolderPath, 0, slashIdx)
}

internal fun buildGenreSongs(allSongs: List<Song>, genre: Genre): FilteredSongsData {
    val isUnknownTarget = isUnknownGenreName(genre.name)
    val songs = allSongs.filter { song ->
        if (isUnknownTarget) isUnknownGenreName(song.genre)
        else song.genre.trim().equals(genre.name, ignoreCase = true)
    }
    return FilteredSongsData(songs = songs, isResolved = true)
}

internal fun buildYearSongs(allSongs: List<Song>, yearGroup: YearGroup): FilteredSongsData = FilteredSongsData(
    songs = allSongs.filter { it.year == yearGroup.year },
    isResolved = true,
)
