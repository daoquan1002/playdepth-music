/** SongActionDialogs — Track action bottom sheet and playlist, metadata, and deletion dialogs. */
package com.quandot.musicplayer.core.designsystem.components

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.common.localizedGenreName
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.isWebDav

// ═══ Constants ═══
internal const val SONG_ACTION_FAVORITE_ACCENT_HEX = 0xFFE91E63L
internal const val BYTES_PER_MIB = 1024.0 * 1024.0

internal val SHEET_SHAPE_TABLET = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
internal val SHEET_SHAPE_PHONE = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
internal val SHEET_ART_SHAPE = RoundedCornerShape(10.dp)
internal val SONG_ACTION_DIALOG_SHAPE = RoundedCornerShape(28.dp)

// ═══ Action Bottom Sheet ═══
/**
 * Modal action sheet for a track (queueing, playlist management, favorites, sharing,
 * album/artist navigation, technical metadata inspection, and scoped-storage deletion).
 */
@Suppress("DestructuringDeclarationWithTooManyEntries")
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
    showAddToQueue: Boolean = true,
    onPlayNow: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    onShowSongInfo: ((Song) -> Unit)? = null,
) {
    val context = LocalContext.current
    val resources = context.applicationContext.resources
    val lifecycleOwner = LocalLifecycleOwner.current
    val isWebDavTrack = song.isWebDav()
    val songsByIdMap by viewModel.songsByIdMap.collectAsStateWithLifecycle()
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val artists by viewModel.artists.collectAsStateWithLifecycle()
    val isTrackInLibrary = !isWebDavTrack || songsByIdMap.containsKey(song.id)
    val resolvedAlbumNav = remember(onNavigateToAlbum, song.albumId, isTrackInLibrary, albums) {
        onNavigateToAlbum?.takeIf {
            (song.albumId > 0L) &&
                isTrackInLibrary &&
                albums.any { (id) -> id == song.albumId }
        }
    }
    val targetArtist = song.artist.trim()
    val resolvedArtistNav = remember(onNavigateToArtist, targetArtist, isTrackInLibrary, artists) {
        onNavigateToArtist?.takeIf {
            targetArtist.isNotBlank() &&
                !isUnknownArtistName(targetArtist) &&
                isTrackInLibrary &&
                artists.any { (_, name) ->
                    (name == targetArtist) || (isUnknownArtistName(targetArtist) && isUnknownArtistName(name))
                }
        }
    }
    val favoriteSongIds by viewModel.favoriteSongIds.collectAsStateWithLifecycle()
    val isFavorite = favoriteSongIds.contains(song.id)

    var showAddToPlaylistDialog by remember { mutableStateOf(value = false) }
    var showSongInfoDialog by remember { mutableStateOf(value = false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(value = false) }
    var isDeleting by remember { mutableStateOf(value = false) }
    var pendingDeleteSong by remember { mutableStateOf<Song?>(null) }

    val (_, _, _, _, _, isTabletOrExpanded) = rememberAdaptiveLayoutInfo()
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val sheetController = rememberAppModalSheetController(onDismissRequest)

    val deletePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val targetSong = pendingDeleteSong ?: song
        pendingDeleteSong = null
        isDeleting = false
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.finalizeSongDeletion(targetSong)
            Toast.makeText(context, resources.getString(R.string.toast_deleted_song), Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, resources.getString(R.string.toast_delete_cancelled), Toast.LENGTH_SHORT).show()
        }
        showDeleteConfirmDialog = false
        sheetController.dismiss()
    }

    AppModalBottomSheet(
        onDismissRequest = onDismissRequest,
        controller = sheetController,
        sheetMaxWidth = if (isTabletOrExpanded) 560.dp else BottomSheetDefaults.SheetMaxWidth,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = if (isTabletOrExpanded) SHEET_SHAPE_TABLET else SHEET_SHAPE_PHONE,
    ) { navBottomPadding ->
        val actionEntries = buildList {
            if (showPlayNow) {
                add(
                    SheetActionEntry(
                        icon = Icons.Default.PlayArrow,
                        title = stringResource(R.string.song_action_play_now),
                    ) {
                        onPlayNow?.invoke() ?: viewModel.playSong(song)
                        sheetController.dismiss()
                    },
                )
            }
            if (showPlayNext) {
                add(
                    SheetActionEntry(
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        title = stringResource(R.string.song_action_play_next),
                    ) {
                        onPlayNext?.invoke() ?: viewModel.playNext(song)
                        Toast.makeText(context, resources.getString(R.string.toast_added_play_next), Toast.LENGTH_SHORT).show()
                        sheetController.dismiss()
                    },
                )
            }
            if (showAddToQueue) {
                add(
                    SheetActionEntry(
                        icon = Icons.AutoMirrored.Filled.PlaylistAddCheck,
                        title = stringResource(R.string.song_action_add_queue),
                    ) {
                        onAddToQueue?.invoke() ?: viewModel.addToQueue(song)
                        Toast.makeText(context, resources.getString(R.string.toast_added_queue), Toast.LENGTH_SHORT).show()
                        sheetController.dismiss()
                    },
                )
            }
            if (isTrackInLibrary) {
                add(
                    SheetActionEntry(
                        icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                        title = stringResource(R.string.song_action_add_playlist),
                    ) { showAddToPlaylistDialog = true },
                )
                add(
                    SheetActionEntry(
                        icon = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        iconTint = if (isFavorite) Color(SONG_ACTION_FAVORITE_ACCENT_HEX) else colorScheme.onSurface,
                        title = stringResource(if (isFavorite) R.string.song_action_fav_remove else R.string.song_action_fav_add),
                    ) {
                        viewModel.toggleLikeSong(song)
                        val msg = resources.getString(if (isFavorite) R.string.toast_fav_removed else R.string.toast_fav_added)
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        sheetController.dismiss()
                    },
                )
            }
            if (!isWebDavTrack) {
                add(
                    SheetActionEntry(
                        icon = Icons.Default.Share,
                        title = stringResource(R.string.song_action_share),
                    ) {
                        val appContext = context.applicationContext
                        fun launchShareChooser(shareUri: Uri?) {
                            if (shareUri != null) {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "audio/*"
                                    putExtra(Intent.EXTRA_STREAM, shareUri)
                                    putExtra(Intent.EXTRA_SUBJECT, song.title)
                                    clipData = ClipData.newRawUri(song.title, shareUri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                runCatching {
                                    context.startActivity(
                                        Intent.createChooser(
                                            shareIntent,
                                            resources.getString(R.string.share_chooser_title, song.title),
                                        ),
                                    )
                                }.onFailure {
                                    Toast.makeText(
                                        appContext,
                                        resources.getString(R.string.toast_share_error),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            } else {
                                Toast.makeText(
                                    appContext,
                                    resources.getString(
                                        if ((song.contentUri == Uri.EMPTY) && song.path.isBlank()) R.string.toast_share_missing
                                        else R.string.toast_share_error,
                                    ),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }

                        when {
                            (song.contentUri != Uri.EMPTY) && (song.contentUri.scheme == "content") -> {
                                launchShareChooser(song.contentUri)
                                sheetController.dismiss()
                            }
                            (song.contentUri.scheme == "file") || song.path.isNotBlank() -> {
                                val filePath = song.contentUri.path?.takeIf { song.contentUri.scheme == "file" } ?: song.path
                                sheetController.dismiss()
                                lifecycleOwner.lifecycleScope.launch {
                                    val resolvedUri = withContext(Dispatchers.IO) {
                                        val audioFile = File(filePath)
                                        if (!audioFile.exists()) return@withContext null
                                        runCatching {
                                            FileProvider.getUriForFile(
                                                appContext,
                                                "${appContext.packageName}.fileprovider",
                                                audioFile,
                                            )
                                        }.getOrNull()
                                    }
                                    launchShareChooser(resolvedUri)
                                }
                            }
                            else -> {
                                launchShareChooser(null)
                                sheetController.dismiss()
                            }
                        }
                    },
                )
            }
            if (onRemoveFromPlaylist != null) {
                add(
                    SheetActionEntry(
                        icon = Icons.Default.DeleteOutline,
                        iconTint = colorScheme.error,
                        title = removeFromPlaylistLabel ?: stringResource(R.string.song_action_remove_playlist),
                        textColor = colorScheme.error,
                    ) {
                        onRemoveFromPlaylist()
                        sheetController.dismiss()
                    },
                )
            }
            resolvedAlbumNav?.let { navigateToAlbum ->
                add(
                    SheetActionEntry(
                        icon = Icons.Default.Album,
                        title = stringResource(R.string.song_action_go_album),
                    ) {
                        sheetController.dismiss { navigateToAlbum(song.albumId) }
                    },
                )
            }
            resolvedArtistNav?.let { navigateToArtist ->
                add(
                    SheetActionEntry(
                        icon = Icons.Default.Person,
                        title = stringResource(R.string.song_action_go_artist),
                    ) {
                        sheetController.dismiss { navigateToArtist(song.artist) }
                    },
                )
            }
            add(
                SheetActionEntry(
                    icon = Icons.Default.Info,
                    title = stringResource(R.string.song_action_info),
                ) {
                    if (onShowSongInfo != null) {
                        sheetController.dismiss { onShowSongInfo(song) }
                    } else {
                        showSongInfoDialog = true
                    }
                },
            )
            if (!isWebDavTrack) {
                add(
                    SheetActionEntry(
                        icon = Icons.Default.DeleteForever,
                        iconTint = colorScheme.error,
                        title = stringResource(R.string.song_action_delete_device),
                        textColor = colorScheme.error,
                    ) { showDeleteConfirmDialog = true },
                )
            }
        }

        val scrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(bottom = 16.dp + navBottomPadding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isTabletOrExpanded) 24.dp else 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                AlbumArtImage(
                    song = song,
                    bucket = ArtResolutionBucket.THUMBNAIL,
                    shape = SHEET_ART_SHAPE,
                    modifier = Modifier.size(52.dp),
                )

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${localizedArtistName(song.artist)} • ${localizedAlbumName(song.album)}",
                        style = typography.bodyMedium,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            HorizontalDivider(
                color = colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )

            if (isTabletOrExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    actionEntries.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            pair.forEach { (icon, title, iconTint, textColor, onClick) ->
                                SongActionItem(
                                    icon = icon,
                                    title = title,
                                    iconTint = iconTint ?: colorScheme.onSurface,
                                    textColor = textColor ?: colorScheme.onSurface,
                                    compact = true,
                                    onClick = onClick,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            } else {
                actionEntries.forEach { (icon, title, iconTint, textColor, onClick) ->
                    SongActionItem(
                        icon = icon,
                        title = title,
                        iconTint = iconTint ?: colorScheme.onSurface,
                        textColor = textColor ?: colorScheme.onSurface,
                        onClick = onClick,
                    )
                }
            }
        }
    }

    if (showDeleteConfirmDialog) {
        DeleteSongConfirmDialog(
            song = song,
            isDeleting = isDeleting,
            colorScheme = colorScheme,
            onDismiss = { showDeleteConfirmDialog = false },
            onConfirm = {
                if (isDeleting) return@DeleteSongConfirmDialog
                isDeleting = true
                pendingDeleteSong = song
                viewModel.deleteSongFromDevice(
                    song = song,
                    onNeedPermission = { intentSender ->
                        val launched = runCatching {
                            deletePermissionLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
                        }.isSuccess
                        if (!launched) {
                            isDeleting = false
                            pendingDeleteSong = null
                            showDeleteConfirmDialog = false
                            Toast.makeText(context, resources.getString(R.string.toast_delete_failed), Toast.LENGTH_SHORT).show()
                        }
                    },
                ) { success ->
                    isDeleting = false
                    pendingDeleteSong = null
                    showDeleteConfirmDialog = false
                    val msg = resources.getString(if (success) R.string.toast_deleted_song else R.string.toast_delete_failed)
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    sheetController.dismiss()
                }
            },
        )
    }

    if (showAddToPlaylistDialog) {
        AddToPlaylistDialog(
            song = song,
            viewModel = viewModel,
        ) {
            showAddToPlaylistDialog = false
            sheetController.dismiss()
        }
    }

    if (showSongInfoDialog) {
        SongInfoDialog(song = song) {
            showSongInfoDialog = false
            sheetController.dismiss()
        }
    }
}

// ═══ Dialogs ═══

/** Technical track metadata dialog displaying tags, decoded audio specs, file size, and disk path. */
@Composable
fun SongInfoDialog(
    song: Song,
    onDismiss: () -> Unit,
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
                (song.contentUri != Uri.EMPTY) && (song.contentUri.scheme == "content") -> {
                    runCatching {
                        context.contentResolver.openAssetFileDescriptor(song.contentUri, "r")?.use { it.length }
                    }.getOrNull() ?: -1L
                }
                else -> song.fileSize.takeIf { it > 0L } ?: -1L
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
        shape = SONG_ACTION_DIALOG_SHAPE,
        title = {
            SyncDialogSystemBars()
            Text(
                stringResource(R.string.dialog_song_info_title),
                style = typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            val isShortLandscape = rememberAdaptiveLayoutInfo().isShortLandscape
            val infoScrollState = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (isShortLandscape) 190.dp else 440.dp),
            ) {
                val showScrollbar = rememberIsScrollable(infoScrollState)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(infoScrollState)
                        .padding(end = if (showScrollbar) 16.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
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
                Material3SystemScrollbar(
                    scrollState = infoScrollState,
                    alwaysVisible = true,
                    modifier = Modifier.matchParentSize(),
                )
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
}

@Composable
internal fun DeleteSongConfirmDialog(
    song: Song,
    isDeleting: Boolean,
    colorScheme: ColorScheme,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = SONG_ACTION_DIALOG_SHAPE,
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
                shape = APP_DIALOG_BUTTON_SHAPE,
                onClick = onConfirm,
            ) {
                Text(stringResource(R.string.action_delete), color = colorScheme.error, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isDeleting,
                shape = APP_DIALOG_BUTTON_SHAPE,
                onClick = onDismiss,
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
