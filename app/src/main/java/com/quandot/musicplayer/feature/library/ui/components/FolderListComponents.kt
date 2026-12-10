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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quandot.musicplayer.R

// Internal modules
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Folder

import com.quandot.musicplayer.core.designsystem.components.noRippleClickable

// ═══ Shared Folder Shape Constants ═══
internal val FOLDER_CARD_SHAPE: RoundedCornerShape = RoundedCornerShape(16.dp)
internal val FOLDER_ICON_SHAPE: RoundedCornerShape = RoundedCornerShape(12.dp)
internal val VOLUME_CARD_SHAPE: RoundedCornerShape = RoundedCornerShape(18.dp)
internal val VOLUME_ICON_SHAPE: RoundedCornerShape = RoundedCornerShape(14.dp)
internal val FOLDER_SONG_ROW_SHAPE: RoundedCornerShape = RoundedCornerShape(12.dp)
internal val FOLDER_SONG_THUMB_SHAPE: RoundedCornerShape = RoundedCornerShape(8.dp)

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
