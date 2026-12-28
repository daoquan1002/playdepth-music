/** PlaylistActionDialogs — Add to playlist picker dialog and create playlist input dialog. */
package com.quandot.musicplayer.core.designsystem.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.common.localizedPlaylistName

import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
private const val FAVORITE_ACCENT_HEX = 0xFFE91E63L
private val DIALOG_SHAPE = RoundedCornerShape(28.dp)
private val PLAYLIST_PICKER_ROW_SHAPE = RoundedCornerShape(12.dp)

// ═══ Add To Playlist Dialog ═══

/**
 * Playlist picker dialog allowing the user to append [song] to an existing or newly created playlist.
 */
@Composable
fun AddToPlaylistDialog(
    song: Song,
    viewModel: MusicViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val selectablePlaylists = remember(playlists) {
        playlists.filterNot { it.id == MusicDbHelper.HISTORY_PLAYLIST_ID }
    }
    var showCreateDialog by remember { mutableStateOf(false) }
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = DIALOG_SHAPE,
        title = {
            SyncDialogSystemBars()
            Text(
                stringResource(R.string.dialog_add_playlist_title),
                style = typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            val layout = rememberAdaptiveLayoutInfo()
            val listState = rememberLazyListState()
            val showScrollbar = rememberIsScrollable(listState)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (layout.isShortLandscape) 140.dp else 280.dp),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = if (showScrollbar) 16.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        items = selectablePlaylists,
                        key = { it.id },
                        contentType = { "playlist_picker_item" },
                    ) { pl ->
                        val onSelectPlaylist = remember(pl.id, pl.name, pl.isSystem, song.id, viewModel, context, resources, onDismiss) {
                            {
                                viewModel.addSongToPlaylist(pl.id, song.id)
                                val displayPlaylistName = if (pl.isSystem) {
                                    resources.getString(R.string.favorites_playlist_name)
                                } else {
                                    pl.name
                                }
                                Toast.makeText(
                                    context,
                                    resources.getString(R.string.toast_added_to_playlist, displayPlaylistName),
                                    Toast.LENGTH_SHORT,
                                ).show()
                                onDismiss()
                            }
                        }
                        PlaylistPickerRow(
                            playlist = pl,
                            onClick = onSelectPlaylist,
                        )
                    }
                }
                Material3SystemScrollbar(
                    listState = listState,
                    alwaysVisible = true,
                    modifier = Modifier.matchParentSize(),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = { showCreateDialog = true },
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text("+ ${stringResource(R.string.playlist_create_new)}")
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.action_close))
            }
        },
    )

    if (showCreateDialog) {
        CreatePlaylistDialog(
            viewModel = viewModel,
            onDismiss = { showCreateDialog = false },
            onCreated = { newId: Long ->
                viewModel.addSongToPlaylist(newId, song.id)
                Toast.makeText(context, resources.getString(R.string.toast_added_to_new_playlist), Toast.LENGTH_SHORT).show()
                showCreateDialog = false
                onDismiss()
            },
        )
    }
}

// ═══ Create Playlist Dialog ═══

/**
 * Dialog for creating a new user playlist.
 */
@Composable
fun CreatePlaylistDialog(
    viewModel: MusicViewModel,
    onDismiss: () -> Unit,
    onCreated: ((Long) -> Unit)? = null,
) {
    var name by remember { mutableStateOf("") }
    var isCreating by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val resources = LocalResources.current
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = DIALOG_SHAPE,
        title = {
            SyncDialogSystemBars()
            Text(
                stringResource(R.string.dialog_create_playlist_title),
                style = typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.dialog_playlist_name_label)) },
                singleLine = true,
                shape = APP_DIALOG_FIELD_SHAPE,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty() && !isCreating) {
                        isCreating = true
                        viewModel.createPlaylist(trimmed) { id ->
                            Toast.makeText(context, resources.getString(R.string.toast_created_playlist, trimmed), Toast.LENGTH_SHORT).show()
                            onCreated?.invoke(id)
                        }
                        if (onCreated == null) onDismiss()
                    }
                },
                enabled = name.isNotBlank() && !isCreating,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.action_create))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

// ═══ Row Components ═══

@Composable
private fun PlaylistPickerRow(
    playlist: Playlist,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PLAYLIST_PICKER_ROW_SHAPE)
            .background(colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp, horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = if (playlist.isSystem) Icons.Default.Favorite else Icons.AutoMirrored.Filled.QueueMusic,
            contentDescription = null,
            tint = if (playlist.isSystem) Color(FAVORITE_ACCENT_HEX) else colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = localizedPlaylistName(playlist.name, playlist.isSystem, playlist.id),
            style = typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = pluralStringResource(R.plurals.song_count, playlist.songCount, playlist.songCount),
            style = typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
        )
    }
}
