/** MusicLibraryFoldersTabContent — Volume, directory, WebDAV, and track list items for [FoldersListView]. */
package com.quandot.musicplayer.feature.library.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.designsystem.components.LazyListArtPrefetchEffect
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.theme.AdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalAppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.ThemedArtworkIcon
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.themedDrawableRes
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.feature.library.domain.DirectoryLevelContent
import com.quandot.musicplayer.feature.library.domain.StorageVolumeNode
import com.quandot.musicplayer.feature.library.domain.StorageVolumeType
import com.quandot.musicplayer.feature.library.ui.components.FolderDirectoryCard
import com.quandot.musicplayer.feature.library.ui.components.FolderSongItemRow
import com.quandot.musicplayer.feature.library.ui.components.VOLUME_CARD_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.VOLUME_ICON_SHAPE

// ═══ Folders & Volumes List ═══
@Composable
internal fun FoldersVolumeLazyList(
    activeListState: LazyListState,
    activeVolume: StorageVolumeNode?,
    currentDirLevel: DirectoryLevelContent?,
    currentBrowsePath: String,
    storageVolumes: List<StorageVolumeNode>,
    webDavAccounts: List<WebDavAccount>,
    songs: List<Song>,
    viewModel: MusicViewModel?,
    currentSongState: State<Song?>,
    isPlayingState: State<Boolean>,
    layout: AdaptiveLayoutInfo,
    bottomPadding: Dp,
    maxRowWidth: Dp?,
    moreDesc: String,
    colorScheme: ColorScheme,
    typography: Typography,
    volumeTitleStyle: TextStyle,
    volumeCountStyle: TextStyle,
    folderTitleStyle: TextStyle,
    songTitleStyle: TextStyle,
    songTitleCurrentStyle: TextStyle,
    songSubtitleStyle: TextStyle,
    onBrowsePath: (String) -> Unit,
    onOpenWebDavAccount: (String) -> Unit,
    onOpenCloudSettings: () -> Unit,
    onFolderClick: (Folder) -> Unit,
    onSongClick: (Song, List<Song>, String) -> Unit,
    onSongMoreClick: (Song) -> Unit,
) {
    val currentDirectSongs by rememberUpdatedState(currentDirLevel?.directSongs.orEmpty())
    if (activeVolume != null && currentDirLevel != null && currentDirLevel.directSongs.isNotEmpty()) {
        LazyListArtPrefetchEffect(
            listState = activeListState,
            itemCount = currentDirLevel.directSongs.size,
            bucket = ArtResolutionBucket.THUMBNAIL,
            itemIndexOffset = currentDirLevel.subDirectories.size,
            requestAtIndex = { idx -> currentDirectSongs.getOrNull(idx)?.toAlbumArtRequest() },
        )
    }
    LazyColumn(
        state = activeListState,
        contentPadding = paneContentPadding(
            baseHorizontal = layout.horizontalPadding,
            bottom = bottomPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize(),
    ) {
        if (activeVolume == null || currentBrowsePath.isBlank()) {
            if (storageVolumes.isNotEmpty()) {
                item(key = "local_storage_root_header", contentType = "section_header") {
                    Row(
                        modifier = Modifier
                            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.files_section_on_device),
                            style = typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.primary,
                        )
                    }
                }
            }
            items(
                items = storageVolumes,
                key = { "vol_${it.rootPath}" },
                contentType = { "storage_volume" },
            ) { volume ->
                val onVolumeClick = remember(volume.rootPath) { { onBrowsePath(volume.rootPath) } }
                StorageVolumeRow(
                    volume = volume,
                    maxRowWidth = maxRowWidth,
                    volumeTitleStyle = volumeTitleStyle,
                    volumeCountStyle = volumeCountStyle,
                    onClick = onVolumeClick,
                )
            }

            if (viewModel != null) {
                item(key = "webdav_root_header", contentType = "section_header") {
                    Row(
                        modifier = Modifier
                            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.webdav_title),
                            style = typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.primary,
                        )
                        Box(
                            modifier = Modifier
                                .clip(CLOUD_MANAGE_SHAPE)
                                .noRippleClickable(role = Role.Button, onClick = onOpenCloudSettings)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.webdav_manage_action),
                                style = typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = colorScheme.primary,
                            )
                        }
                    }
                }

                if (webDavAccounts.isEmpty()) {
                    item(key = "webdav_root_empty", contentType = "storage_volume") {
                        WebDavAccountEmptyRow(
                            maxRowWidth = maxRowWidth,
                            volumeTitleStyle = volumeTitleStyle,
                            onClick = onOpenCloudSettings,
                        )
                    }
                } else {
                    items(
                        items = webDavAccounts,
                        key = { "webdav_vol_${it.id}" },
                        contentType = { "storage_volume" },
                    ) { account ->
                        val onAccountClick = remember(account.id) { { onOpenWebDavAccount(account.id) } }
                        WebDavAccountRow(
                            account = account,
                            maxRowWidth = maxRowWidth,
                            volumeTitleStyle = volumeTitleStyle,
                            onClick = onAccountClick,
                        )
                    }
                }
            }
        } else if (currentDirLevel != null) {
            items(
                items = currentDirLevel.subDirectories,
                key = { "dir_${it.path}" },
                contentType = { "folder_node" },
            ) { dirNode ->
                val hasEmptySongs = songs.isEmpty()
                val onDirClick = remember(dirNode, hasEmptySongs, onFolderClick) {
                    {
                        if (dirNode.subFolderCount == 0 && dirNode.directSongCount > 0 && hasEmptySongs) {
                            onFolderClick(Folder(name = dirNode.name, path = dirNode.path, songCount = dirNode.totalSongCount))
                        } else {
                            onBrowsePath(dirNode.path)
                        }
                    }
                }
                val subSummary = when {
                    dirNode.subFolderCount > 0 && dirNode.totalSongCount > 0 -> stringResource(
                        R.string.folder_tree_summary_both,
                        pluralStringResource(R.plurals.folder_count, dirNode.subFolderCount, dirNode.subFolderCount),
                        pluralStringResource(R.plurals.song_count, dirNode.totalSongCount, dirNode.totalSongCount),
                    )
                    dirNode.subFolderCount > 0 -> pluralStringResource(
                        R.plurals.folder_count,
                        dirNode.subFolderCount,
                        dirNode.subFolderCount,
                    )
                    else -> pluralStringResource(R.plurals.song_count, dirNode.totalSongCount, dirNode.totalSongCount)
                }
                FolderDirectoryCard(
                    name = dirNode.name,
                    subtitle = subSummary,
                    maxRowWidth = maxRowWidth,
                    titleStyle = folderTitleStyle,
                    onClick = onDirClick,
                )
            }

            if (currentDirLevel.directSongs.isNotEmpty()) {
                val currentFolderDisplayName = currentBrowsePath.substringAfterLast('/').ifBlank { activeVolume.displayName }
                itemsIndexed(
                    items = currentDirLevel.directSongs,
                    key = { _, song -> "file_${song.id}" },
                    contentType = { _, _ -> "folder_song" },
                ) { _, song ->
                    val rowFlags by remember(song.id, currentSongState, isPlayingState) {
                        derivedStateOf {
                            computeRowPlaybackFlags(song.id, currentSongState.value?.id, isPlayingState.value)
                        }
                    }
                    val onRowClick = remember(song.id, currentFolderDisplayName, onSongClick) {
                        { onSongClick(song, currentDirectSongs, currentFolderDisplayName) }
                    }
                    val onMoreClick = remember(song.id, onSongMoreClick) { { onSongMoreClick(song) } }
                    val artistLabel = localizedArtistName(song.artist)
                    val albumLabel = localizedAlbumName(song.album)
                    val subtitle = remember(artistLabel, albumLabel) { "$artistLabel • $albumLabel" }
                    FolderSongItemRow(
                        song = song,
                        displayTitle = song.title,
                        subtitle = subtitle,
                        isCurrent = (rowFlags and ROW_FLAG_CURRENT) != 0,
                        isCurrentPlaying = (rowFlags and ROW_FLAG_PLAYING) != 0,
                        maxRowWidth = maxRowWidth,
                        titleStyle = songTitleStyle,
                        titleCurrentStyle = songTitleCurrentStyle,
                        subtitleStyle = songSubtitleStyle,
                        moreContentDescription = moreDesc,
                        onClick = onRowClick,
                        onMoreClick = onMoreClick,
                    )
                }
            }
        }
    }
}

// ═══ Storage & Cloud Cards ═══
@Composable
internal fun StorageVolumeRow(
    volume: StorageVolumeNode,
    maxRowWidth: Dp?,
    volumeTitleStyle: TextStyle,
    volumeCountStyle: TextStyle,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    StorageCardShell(
        maxRowWidth = maxRowWidth,
        iconRes = volume.type.cardIconRes(LocalAppColorTheme.current),
        onClick = onClick,
    ) {
        Text(
            text = volume.displayName,
            style = volumeTitleStyle,
            color = colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = stringResource(
                R.string.folder_tree_summary_both,
                pluralStringResource(R.plurals.folder_count, volume.folderCount, volume.folderCount),
                pluralStringResource(R.plurals.song_count, volume.songCount, volume.songCount),
            ),
            style = volumeCountStyle,
            color = colorScheme.primary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = volume.rootPath,
            style = MaterialTheme.typography.labelSmall,
            color = colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun WebDavAccountEmptyRow(
    maxRowWidth: Dp?,
    volumeTitleStyle: TextStyle,
    onClick: () -> Unit,
) {
    StorageCardShell(
        maxRowWidth = maxRowWidth,
        iconRes = themedDrawableRes(
            R.drawable.ic_cloud_storage,
            R.drawable.ic_cloud_storage_light,
            R.drawable.ic_cloud_storage_mono,
        ),
        onClick = onClick,
    ) {
        Text(
            text = stringResource(R.string.webdav_add_server),
            style = volumeTitleStyle,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun WebDavAccountRow(
    account: WebDavAccount,
    maxRowWidth: Dp?,
    volumeTitleStyle: TextStyle,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    StorageCardShell(
        maxRowWidth = maxRowWidth,
        iconRes = themedDrawableRes(
            R.drawable.ic_cloud_storage,
            R.drawable.ic_cloud_storage_light,
            R.drawable.ic_cloud_storage_mono,
        ),
        onClick = onClick,
    ) {
        Text(
            text = account.alias,
            style = volumeTitleStyle,
            color = colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = account.serverUrl,
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.primary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun StorageCardShell(
    maxRowWidth: Dp?,
    @DrawableRes iconRes: Int,
    onClick: () -> Unit,
    textColumn: @Composable ColumnScope.() -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
            .fillMaxWidth()
            .clip(VOLUME_CARD_SHAPE)
            .background(colorScheme.surfaceContainer)
            .noRippleClickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ThemedArtworkIcon(
            iconRes = iconRes,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(48.dp)
                .clip(VOLUME_ICON_SHAPE),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = textColumn,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@DrawableRes
internal fun StorageVolumeType.cardIconRes(colorTheme: AppColorTheme): Int = when (this) {
    StorageVolumeType.INTERNAL -> when (colorTheme) {
        AppColorTheme.COBALT -> R.drawable.ic_internal_storage
        AppColorTheme.GOLD -> R.drawable.ic_internal_storage_light
        AppColorTheme.MONET -> R.drawable.ic_internal_storage_mono
    }
    StorageVolumeType.SD_CARD,
    StorageVolumeType.EXTERNAL_USB -> when (colorTheme) {
        AppColorTheme.COBALT -> R.drawable.ic_external_storage
        AppColorTheme.GOLD -> R.drawable.ic_external_storage_light
        AppColorTheme.MONET -> R.drawable.ic_external_storage_mono
    }
}

internal fun StorageVolumeType.icon(): ImageVector = when (this) {
    StorageVolumeType.INTERNAL -> Icons.Default.PhoneAndroid
    StorageVolumeType.SD_CARD -> Icons.Default.SdStorage
    StorageVolumeType.EXTERNAL_USB -> Icons.Default.Usb
}
