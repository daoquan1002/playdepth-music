/**
 * MusicLibraryPlaylistsTab — Playlists list view including system Favorites, user custom playlists, and creation/rename dialogs.
 *
 * @remarks
 * Renders system Favorites with a pink/purple linear gradient and user-created playlists with track counts,
 * rename dialogs, and deletion confirmation dialogs.
 *
 * @see MusicLibraryScreen
 * @see PlaylistsListView
 */
package com.quandot.musicplayer.feature.library.ui

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.common.localizedPlaylistName

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.feature.library.ui.components.EmptyLibraryMessage
import com.quandot.musicplayer.feature.library.ui.components.LibraryListTopFade
import com.quandot.musicplayer.core.designsystem.components.NoRippleSurface


// ═══ Constants & Shapes ═══
private val FAVORITES_GRADIENT_START = Color(0xFFFF512F)
private val FAVORITES_GRADIENT_END = Color(0xFFDD2476)
private val FAVORITES_ICON_BRUSH = Brush.linearGradient(listOf(FAVORITES_GRADIENT_START, FAVORITES_GRADIENT_END))
private val HISTORY_GRADIENT_START = Color(0xFF4F46E5)
private val HISTORY_GRADIENT_END = Color(0xFF0EA5E9)
private val HISTORY_ICON_BRUSH = Brush.linearGradient(listOf(HISTORY_GRADIENT_START, HISTORY_GRADIENT_END))

private val PLAYLIST_CARD_SHAPE = RoundedCornerShape(16.dp)
private val PLAYLIST_ICON_SHAPE = RoundedCornerShape(12.dp)
private val PLAYLIST_BADGE_SHAPE = RoundedCornerShape(50)
private val PLAYLIST_MENU_SHAPE = RoundedCornerShape(20.dp)
private val PLAYLIST_DIALOG_SHAPE = RoundedCornerShape(28.dp)
private val PLAYLIST_FIELD_SHAPE = RoundedCornerShape(12.dp)

// ═══ Playlists List View Composable ═══

/**
 * Vertical list view for system Favorites and custom user playlists.
 */
@Composable
fun PlaylistsListView(
    playlists: List<Playlist>,
    onPlaylistClick: (Playlist) -> Unit,
    viewModel: MusicViewModel,
    listState: LazyListState = rememberLazyListState(),
) {
    if (playlists.isEmpty()) {
        EmptyLibraryMessage(
            message = stringResource(R.string.empty_no_playlists),
            icon = Icons.AutoMirrored.Filled.QueueMusic,
        )
        return
    }

    var playlistToRename by remember { mutableStateOf<Playlist?>(null) }
    var playlistToDelete by remember { mutableStateOf<Playlist?>(null) }

    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val moreDesc = stringResource(R.string.action_more)
    val rowWidthModifier = if (layout.isTabletOrExpanded) {
        Modifier.widthIn(max = layout.maxListContentWidth).fillMaxWidth()
    } else {
        Modifier.fillMaxWidth()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = paneContentPadding(
                baseHorizontal = layout.horizontalPadding,
                top = 0.dp,
                bottom = bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            items(playlists, key = { it.id }, contentType = { "playlist" }) { pl ->
                var showMenu by remember { mutableStateOf(false) }
                val onPlaylistItemClick = remember(pl.id, onPlaylistClick) { { onPlaylistClick(pl) } }
                val isHistory = pl.id == MusicDbHelper.HISTORY_PLAYLIST_ID

                NoRippleSurface(
                    onClick = onPlaylistItemClick,
                    shape = PLAYLIST_CARD_SHAPE,
                    color = colorScheme.surfaceContainer,
                    modifier = rowWidthModifier,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        when {
                            isHistory -> Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .background(HISTORY_ICON_BRUSH, PLAYLIST_ICON_SHAPE),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.History,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            pl.isSystem -> Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .background(FAVORITES_ICON_BRUSH, PLAYLIST_ICON_SHAPE),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Favorite,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            else -> Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .background(colorScheme.primaryContainer, PLAYLIST_ICON_SHAPE),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                    contentDescription = null,
                                    tint = colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = localizedPlaylistName(pl.name, pl.isSystem, pl.id),
                                    style = typography.bodyLarge,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (pl.isSystem) {
                                    Box(
                                        modifier = Modifier
                                            .background(colorScheme.secondaryContainer, PLAYLIST_BADGE_SHAPE)
                                            .padding(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.badge_system),
                                            style = typography.labelSmall,
                                            color = colorScheme.onSecondaryContainer,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = pluralStringResource(R.plurals.song_count, pl.songCount, pl.songCount),
                                style = typography.bodySmall,
                                color = colorScheme.onSurfaceVariant,
                            )
                        }

                        if (pl.isSystem) {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.size(20.dp),
                            )
                        } else {
                            Box {
                                IconButton(onClick = { showMenu = true }) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        contentDescription = moreDesc,
                                        tint = colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (showMenu) {
                                    FastDropdownMenu(
                                        expanded = showMenu,
                                        onDismissRequest = { showMenu = false },
                                        shape = PLAYLIST_MENU_SHAPE,
                                    ) {
                                    FastDropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_rename)) },
                                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                        onClick = {
                                            showMenu = false
                                            playlistToRename = pl
                                        },
                                    )
                                    FastDropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_delete), color = colorScheme.error) },
                                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = colorScheme.error) },
                                        onClick = {
                                            showMenu = false
                                            playlistToDelete = pl
                                        },
                                    )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        LibraryListTopFade(listState = listState)

        LibraryFastScroller(
            listState = listState,
            modifier = Modifier.align(Alignment.TopEnd),
            getBubbleText = null,
        )
    }

    playlistToRename?.let { targetPlaylist ->
        var newName by remember(targetPlaylist.id) { mutableStateOf(targetPlaylist.name) }
        AlertDialog(
            onDismissRequest = { playlistToRename = null },
            modifier = Modifier.appDialogWidth(),
            properties = APP_DIALOG_PROPERTIES,
            containerColor = colorScheme.surfaceContainerHigh,
            shape = PLAYLIST_DIALOG_SHAPE,
            title = { Text(stringResource(R.string.playlist_rename_title), fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    shape = PLAYLIST_FIELD_SHAPE,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = newName.trim()
                        if (trimmed.isNotEmpty()) {
                            viewModel.renamePlaylist(targetPlaylist.id, trimmed)
                            playlistToRename = null
                        }
                    },
                    enabled = newName.isNotBlank(),
                ) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistToRename = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    playlistToDelete?.let { targetPlaylist ->
        AlertDialog(
            onDismissRequest = { playlistToDelete = null },
            modifier = Modifier.appDialogWidth(),
            properties = APP_DIALOG_PROPERTIES,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
            title = { Text(stringResource(R.string.playlist_delete_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.playlist_delete_msg, targetPlaylist.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deletePlaylist(targetPlaylist.id)
                        playlistToDelete = null
                    },
                ) {
                    Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistToDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}
