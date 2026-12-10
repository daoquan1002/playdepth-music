/**
 * SongActionDialogs — Track action bottom sheet and playlist, metadata, and deletion dialogs.
 *
 * @remarks
 * `ModalBottomSheet` and `AlertDialog` create standalone Android `Window` instances that default
 * to system light/dark styling rather than the user's in-app theme override; `SyncDialogSystemBars`
 * derives bar glyph contrast from actual Compose surface luminance and re-applies after window
 * attachment. Device deletion routes through `StartIntentSenderForResult` to honor Android 11+
 * scoped-storage `MediaStore.createDeleteRequest` confirmation prompts.
 *
 * @see MusicViewModel
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.util.Locale
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.common.localizedGenreName

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.isWebDav
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo

// ═══ Constants ═══
private const val FAVORITE_ACCENT_HEX = 0xFFE91E63L
private const val BYTES_PER_MIB = 1024.0 * 1024.0
private val SHEET_SHAPE_TABLET = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
private val SHEET_SHAPE_PHONE = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
private val SHEET_ART_SHAPE = RoundedCornerShape(10.dp)
private val DIALOG_SHAPE = RoundedCornerShape(28.dp)

// ═══ Action Bottom Sheet ═══
/**
 * Modal action sheet for a track (queueing, playlist management, favorites, sharing,
 * album/artist navigation, technical metadata inspection, and scoped-storage deletion).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongActionBottomSheet(
    song: Song,
    viewModel: MusicViewModel,
    onDismissRequest: () -> Unit,
    onNavigateToAlbum: ((Long) -> Unit)? = null,
    onNavigateToArtist: ((String) -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    removeFromPlaylistLabel: String? = null,
    showPlayNow: Boolean = true,
    showPlayNext: Boolean = true,
    showAddToQueue: Boolean = true
) {
    val context = LocalContext.current
    val isWebDavTrack = song.isWebDav()
    val favoriteSongIds by viewModel.favoriteSongIds.collectAsStateWithLifecycle()
    val isFavorite = favoriteSongIds.contains(song.id)

    var showAddToPlaylistDialog by remember { mutableStateOf(false) }
    var showSongInfoDialog by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    var pendingDeleteSong by remember { mutableStateOf<Song?>(null) }

    val layout = rememberAdaptiveLayoutInfo()
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val sheetController = rememberAppModalSheetController(onDismissRequest)

    val deletePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val targetSong = pendingDeleteSong ?: song
        pendingDeleteSong = null
        isDeleting = false
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.finalizeSongDeletion(targetSong)
            Toast.makeText(context, context.getString(R.string.toast_deleted_song), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, context.getString(R.string.toast_delete_cancelled), Toast.LENGTH_SHORT).show()
        }
        showDeleteConfirmDialog = false
        sheetController.dismiss()
    }

    AppModalBottomSheet(
        onDismissRequest = onDismissRequest,
        controller = sheetController,
        sheetMaxWidth = if (layout.isTabletOrExpanded) 560.dp else BottomSheetDefaults.SheetMaxWidth,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = if (layout.isTabletOrExpanded) SHEET_SHAPE_TABLET else SHEET_SHAPE_PHONE,
    ) { navBottomPadding ->
        val actionEntries = buildList {
            if (showPlayNow) {
                add(
                    SheetActionEntry(
                        icon = Icons.Default.PlayArrow,
                        title = stringResource(R.string.song_action_play_now),
                        onClick = {
                            viewModel.playSong(song)
                            sheetController.dismiss()
                        }
                    )
                )
            }
            if (showPlayNext) {
                add(
                    SheetActionEntry(
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        title = stringResource(R.string.song_action_play_next),
                        onClick = {
                            viewModel.playNext(song)
                            Toast.makeText(context, context.getString(R.string.toast_added_play_next), Toast.LENGTH_SHORT).show()
                            sheetController.dismiss()
                        }
                    )
                )
            }
            if (showAddToQueue) {
                add(
                    SheetActionEntry(
                        icon = Icons.AutoMirrored.Filled.PlaylistAddCheck,
                        title = stringResource(R.string.song_action_add_queue),
                        onClick = {
                            viewModel.addToQueue(song)
                            Toast.makeText(context, context.getString(R.string.toast_added_queue), Toast.LENGTH_SHORT).show()
                            sheetController.dismiss()
                        }
                    )
                )
            }
            add(
                SheetActionEntry(
                    icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                    title = stringResource(R.string.song_action_add_playlist),
                    onClick = { showAddToPlaylistDialog = true }
                )
            )
            add(
                SheetActionEntry(
                    icon = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    iconTint = if (isFavorite) Color(FAVORITE_ACCENT_HEX) else colorScheme.onSurface,
                    title = stringResource(if (isFavorite) R.string.song_action_fav_remove else R.string.song_action_fav_add),
                    onClick = {
                        viewModel.toggleLikeSong(song)
                        val msg = context.getString(if (isFavorite) R.string.toast_fav_removed else R.string.toast_fav_added)
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        sheetController.dismiss()
                    }
                )
            )
            add(
                SheetActionEntry(
                    icon = Icons.Default.Share,
                    title = stringResource(R.string.song_action_share),
                    onClick = {
                        val shareUri: Uri? = when {
                            song.contentUri != Uri.EMPTY && song.contentUri.scheme == "content" -> song.contentUri
                            song.contentUri.scheme == "file" || song.path.isNotBlank() -> {
                                val filePath = song.contentUri.path?.takeIf { song.contentUri.scheme == "file" } ?: song.path
                                val audioFile = File(filePath)
                                if (audioFile.exists()) {
                                    runCatching {
                                        FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            audioFile
                                        )
                                    }.getOrNull()
                                } else null
                            }
                            else -> null
                        }
                        if (shareUri != null) {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "audio/*"
                                putExtra(Intent.EXTRA_STREAM, shareUri)
                                putExtra(Intent.EXTRA_SUBJECT, song.title)
                                clipData = ClipData.newRawUri(song.title, shareUri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.share_chooser_title, song.title)))
                            }.onFailure {
                                Toast.makeText(context, context.getString(R.string.toast_share_error), Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            Toast.makeText(
                                context,
                                context.getString(
                                    if (song.contentUri == Uri.EMPTY && song.path.isBlank()) R.string.toast_share_missing
                                    else R.string.toast_share_error
                                ),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        sheetController.dismiss()
                    }
                )
            )
            if (onRemoveFromPlaylist != null) {
                add(
                    SheetActionEntry(
                        icon = Icons.Default.DeleteOutline,
                        iconTint = colorScheme.error,
                        title = removeFromPlaylistLabel ?: stringResource(R.string.song_action_remove_playlist),
                        textColor = colorScheme.error,
                        onClick = {
                            onRemoveFromPlaylist()
                            sheetController.dismiss()
                        }
                    )
                )
            }
            if (onNavigateToAlbum != null && song.albumId > 0) {
                add(
                    SheetActionEntry(
                        icon = Icons.Default.Album,
                        title = stringResource(R.string.song_action_go_album),
                        onClick = {
                            sheetController.dismiss { onNavigateToAlbum(song.albumId) }
                        }
                    )
                )
            }
            if (onNavigateToArtist != null && song.artist.isNotBlank() && !isUnknownArtistName(song.artist)) {
                add(
                    SheetActionEntry(
                        icon = Icons.Default.Person,
                        title = stringResource(R.string.song_action_go_artist),
                        onClick = {
                            sheetController.dismiss { onNavigateToArtist(song.artist) }
                        }
                    )
                )
            }
            add(
                SheetActionEntry(
                    icon = Icons.Default.Info,
                    title = stringResource(R.string.song_action_info),
                    onClick = { showSongInfoDialog = true }
                )
            )
            if (!isWebDavTrack) {
                add(
                    SheetActionEntry(
                        icon = Icons.Default.DeleteForever,
                        iconTint = colorScheme.error,
                        title = stringResource(R.string.song_action_delete_device),
                        textColor = colorScheme.error,
                        onClick = { showDeleteConfirmDialog = true }
                    )
                )
            }
        }

        val scrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .sheetScrollDismissGuard(
                    canScrollBackward = { scrollState.value > 0 },
                    isScrollInProgress = { scrollState.isScrollInProgress }
                )
                .verticalScroll(scrollState)
                .padding(bottom = 16.dp + navBottomPadding)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (layout.isTabletOrExpanded) 24.dp else 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                AlbumArtImage(
                    song = song,
                    icon = Icons.Default.MusicNote,
                    bucket = ArtResolutionBucket.THUMBNAIL,
                    shape = SHEET_ART_SHAPE,
                    modifier = Modifier.size(52.dp)
                )

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${localizedArtistName(song.artist)} • ${localizedAlbumName(song.album)}",
                        style = typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            HorizontalDivider(
                color = colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )

            if (layout.isTabletOrExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    actionEntries.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            pair.forEach { entry ->
                                SongActionItem(
                                    icon = entry.icon,
                                    title = entry.title,
                                    iconTint = entry.iconTint ?: colorScheme.onSurface,
                                    textColor = entry.textColor ?: colorScheme.onSurface,
                                    compact = true,
                                    onClick = entry.onClick,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            } else {
                actionEntries.forEach { entry ->
                    SongActionItem(
                        icon = entry.icon,
                        title = entry.title,
                        iconTint = entry.iconTint ?: colorScheme.onSurface,
                        textColor = entry.textColor ?: colorScheme.onSurface,
                        onClick = entry.onClick
                    )
                }
            }
        }
    }

    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = {
                showDeleteConfirmDialog = false
            },
            modifier = Modifier.appDialogWidth(),
            properties = APP_DIALOG_PROPERTIES,
            containerColor = colorScheme.surfaceContainerHigh,
            shape = DIALOG_SHAPE,
            title = {
                SyncDialogSystemBars()
                Text(stringResource(R.string.dialog_delete_song_title), fontWeight = FontWeight.Bold)
            },
            text = {
                Text(stringResource(R.string.dialog_delete_song_msg, song.title))
            },
            confirmButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = {
                        if (isDeleting) return@TextButton
                        isDeleting = true
                        pendingDeleteSong = song
                        viewModel.deleteSongFromDevice(
                            song = song,
                            onNeedPermission = { intentSender ->
                                val launched = runCatching {
                                    deletePermissionLauncher.launch(
                                        IntentSenderRequest.Builder(intentSender).build()
                                    )
                                }.isSuccess
                                if (!launched) {
                                    isDeleting = false
                                    pendingDeleteSong = null
                                    showDeleteConfirmDialog = false
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.toast_delete_failed),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onCompleted = { success ->
                                isDeleting = false
                                pendingDeleteSong = null
                                showDeleteConfirmDialog = false
                                val msg = context.getString(if (success) R.string.toast_deleted_song else R.string.toast_delete_failed)
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                sheetController.dismiss()
                            }
                        )
                    }
                ) {
                    Text(stringResource(R.string.action_delete), color = colorScheme.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = { showDeleteConfirmDialog = false }
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showAddToPlaylistDialog) {
        AddToPlaylistDialog(
            song = song,
            viewModel = viewModel,
            onDismiss = {
                showAddToPlaylistDialog = false
                sheetController.dismiss()
            }
        )
    }

    if (showSongInfoDialog) {
        SongInfoDialog(
            song = song,
            onDismiss = {
                showSongInfoDialog = false
                sheetController.dismiss()
            }
        )
    }
}

// ═══ Dialogs ═══

/**
 * Technical track metadata dialog displaying tags, decoded audio specs, file size, and disk path.
 */
@Composable
fun SongInfoDialog(
    song: Song,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var fullSpecs by remember(song.id) { mutableStateOf("") }
    var fileSizeFormatted by remember(song.id) { mutableStateOf("") }

    LaunchedEffect(song.id, song.contentUri, song.path) {
        val (specs, formattedSize) = withContext(AppDispatchers.backgroundWorker) {
            val resolvedSpecs = AudioSpecsHelper.getAudioSpecs(context, song)
            val file = File(song.path)
            val sizeBytes = when {
                file.exists() -> file.length()
                song.contentUri != Uri.EMPTY && song.contentUri.scheme == "content" -> {
                    runCatching {
                        context.contentResolver.openAssetFileDescriptor(song.contentUri, "r")?.use { it.length }
                    }.getOrNull() ?: -1L
                }
                else -> -1L
            }
            val sizeText = if (sizeBytes > 0L) {
                String.format(Locale.US, "%.2f MB", sizeBytes.toDouble() / BYTES_PER_MIB)
            } else {
                ""
            }
            resolvedSpecs to sizeText
        }
        fullSpecs = specs
        fileSizeFormatted = formattedSize
    }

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
                stringResource(R.string.dialog_song_info_title),
                style = typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            val layout = rememberAdaptiveLayoutInfo()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (layout.isShortLandscape) 190.dp else 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                InfoRow(stringResource(R.string.info_title), song.title)
                InfoRow(stringResource(R.string.info_artist), localizedArtistName(song.artist))
                InfoRow(stringResource(R.string.info_album), localizedAlbumName(song.album))
                if (song.genre.isNotBlank()) {
                    InfoRow(stringResource(R.string.info_genre), localizedGenreName(song.genre))
                }
                if (song.year > 0) {
                    InfoRow(stringResource(R.string.info_year), song.year.toString())
                }
                InfoRow(stringResource(R.string.info_duration), song.formattedDuration)
                if (fullSpecs.isNotBlank()) {
                    InfoRow(stringResource(R.string.info_format), fullSpecs)
                }
                if (fileSizeFormatted.isNotBlank()) {
                    InfoRow(stringResource(R.string.info_size), fileSizeFormatted)
                }
                InfoRow(stringResource(R.string.info_path), song.path)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}
