/**
 * FolderListComponents — Top-level folder card list view and shared folder shape constants.
 *
 * @remarks
 * Renders the primary list view of media folders in the Music Library Folders tab with index fast-scroller
 * bubbles and empty state feedback.
 *
 * @see MusicFoldersListView
 * @see Folder
 */
package com.quandot.musicplayer.feature.library.ui.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.NoRippleSurface
import com.quandot.musicplayer.core.designsystem.components.QueueEqualizerIndicator
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Song

// ═══ Shared Folder Shape Constants ═══
internal val FOLDER_CARD_SHAPE: RoundedCornerShape = RoundedCornerShape(16.dp)
internal val FOLDER_ICON_SHAPE: RoundedCornerShape = RoundedCornerShape(12.dp)
internal val VOLUME_CARD_SHAPE: RoundedCornerShape = RoundedCornerShape(18.dp)
internal val VOLUME_ICON_SHAPE: RoundedCornerShape = RoundedCornerShape(14.dp)
internal val FOLDER_SONG_ROW_SHAPE: RoundedCornerShape = RoundedCornerShape(12.dp)
internal val FOLDER_SONG_THUMB_SHAPE: RoundedCornerShape = RoundedCornerShape(8.dp)
internal val FOLDER_CRUMB_SHAPE: RoundedCornerShape = RoundedCornerShape(10.dp)
internal val FOLDER_ACTION_BTN_SHAPE: RoundedCornerShape = RoundedCornerShape(12.dp)
internal val FOLDER_SORT_MENU_SHAPE: RoundedCornerShape = RoundedCornerShape(20.dp)

private const val FOLDER_INDEX_BUBBLE_FALLBACK = "#"

// ═══ Folder List Composable ═══

/**
 * Renders the top-level list of audio folders in the Music Library.
 */
@Composable
fun MusicFoldersListView(
    folders: List<Folder>,
    onFolderClick: (Folder) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    getBubbleText: ((Int) -> String)? = { idx -> folders.getOrNull(idx)?.indexLetter ?: FOLDER_INDEX_BUBBLE_FALLBACK },
) {
    if (folders.isEmpty()) {
        EmptyLibraryMessage(stringResource(R.string.empty_no_folders))
        return
    }

    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val typography = MaterialTheme.typography
    val colorScheme = MaterialTheme.colorScheme
    val folderTitleStyle = remember(typography) {
        typography.bodyLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
    val folderPathStyle = typography.labelSmall
    val folderCountStyle = remember(typography) {
        typography.bodySmall.copy(fontWeight = FontWeight.Medium)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = paneContentPadding(
                baseHorizontal = layout.horizontalPadding,
                bottom = bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            items(
                items = folders,
                key = { it.path },
                contentType = { "music_folder" },
            ) { folder ->
                val onFolderItemClick = remember(folder.path, onFolderClick) {
                    { onFolderClick(folder) }
                }
                Row(
                    modifier = Modifier
                        .then(
                            if (layout.isTabletOrExpanded) Modifier.widthIn(max = layout.maxListContentWidth)
                            else Modifier,
                        )
                        .fillMaxWidth()
                        .clip(FOLDER_CARD_SHAPE)
                        .background(colorScheme.surfaceContainer)
                        .noRippleClickable(onClick = onFolderItemClick)
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(FOLDER_ICON_SHAPE)
                            .background(colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Folder,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = folder.name,
                            style = folderTitleStyle,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = folder.path,
                            style = folderPathStyle,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = pluralStringResource(R.plurals.song_count, folder.songCount, folder.songCount),
                            style = folderCountStyle,
                            color = colorScheme.primary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        LibraryListTopFade(listState = listState)

        LibraryFastScroller(
            listState = listState,
            modifier = Modifier.align(Alignment.TopEnd),
            getBubbleText = getBubbleText,
        )
    }
}

// ═══ Shared Folder Browser Row & Crumb Components ═══

/**
 * Shared breadcrumb pill chip used in both local and WebDAV folder browsers.
 */
@Composable
internal fun FolderBreadcrumbChip(
    label: String,
    isActive: Boolean,
    onClick: () -> Unit,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    NoRippleSurface(
        onClick = onClick,
        shape = FOLDER_CRUMB_SHAPE,
        color = if (isActive) colorScheme.primaryContainer else colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            leadingIcon?.invoke()
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                color = if (isActive) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/**
 * Unified directory card used for both on-device folders and remote WebDAV directories.
 */
@Composable
internal fun FolderDirectoryCard(
    name: String,
    subtitle: String?,
    maxRowWidth: Dp?,
    titleStyle: TextStyle,
    onClick: () -> Unit,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
            .fillMaxWidth()
            .clip(FOLDER_CARD_SHAPE)
            .background(colorScheme.surfaceContainer)
            .noRippleClickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(FOLDER_ICON_SHAPE)
                .background(colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Folder,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = name,
                style = titleStyle,
                color = colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * Unified borderless song row used in both local and WebDAV folder views.
 */
@Composable
internal fun FolderSongItemRow(
    song: Song,
    displayTitle: String,
    subtitle: String,
    isCurrent: Boolean,
    isCurrentPlaying: Boolean,
    maxRowWidth: Dp?,
    titleStyle: TextStyle,
    titleCurrentStyle: TextStyle,
    subtitleStyle: TextStyle,
    moreContentDescription: String,
    onClick: () -> Unit,
    onMoreClick: () -> Unit,
    trailingFallbackText: String? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Row(
        modifier = Modifier
            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
            .fillMaxWidth()
            .then(
                if (isCurrent) Modifier.background(colorScheme.primary.copy(alpha = 0.12f), FOLDER_SONG_ROW_SHAPE)
                else Modifier
            )
            .noRippleClickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(FOLDER_SONG_THUMB_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            AlbumArtImage(
                song = song,
                icon = Icons.Default.MusicNote,
                bucket = ArtResolutionBucket.THUMBNAIL,
                shape = RectangleShape,
                modifier = Modifier.fillMaxSize(),
            )
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) {
                    QueueEqualizerIndicator(
                        isPlaying = isCurrentPlaying,
                        barColor = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = displayTitle,
                style = if (isCurrent) titleCurrentStyle else titleStyle,
                color = if (isCurrent) colorScheme.primary else colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = subtitleStyle,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val durationColor = if (isCurrent) {
            colorScheme.primary
        } else {
            colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
        }
        if (song.duration > 0L) {
            SongDurationColumn(
                song = song,
                durationStyle = typography.bodySmall,
                durationColor = durationColor,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        } else if (!trailingFallbackText.isNullOrBlank()) {
            Text(
                text = trailingFallbackText,
                style = typography.bodySmall,
                color = durationColor,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }

        IconButton(onClick = onMoreClick) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = moreContentDescription,
                tint = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant,
            )
        }
    }
}
