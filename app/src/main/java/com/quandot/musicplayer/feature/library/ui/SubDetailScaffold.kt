/** SubDetailScaffold — Shared adaptive scaffold layout and song list sorting for sub-detail screens. */
package com.quandot.musicplayer.feature.library.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withContext
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.LazyListArtPrefetchEffect
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.core.designsystem.components.QueueEqualizerIndicator
import com.quandot.musicplayer.core.designsystem.components.ReorderableHandleDragDetector
import com.quandot.musicplayer.core.designsystem.components.SongActionBottomSheet
import com.quandot.musicplayer.core.designsystem.components.SongInfoDialog
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.components.rememberIsFastScrolling
import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperSurface
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.paneTopHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.paneTopInsets
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.NATURAL_TEXT_COMPARATOR
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SongSortOption
import com.quandot.musicplayer.core.model.extractSongFileName
import com.quandot.musicplayer.feature.library.domain.localizedLabel
import com.quandot.musicplayer.feature.library.ui.components.LibraryActionBar
import com.quandot.musicplayer.feature.library.ui.components.showAddedSongsToQueueToast
import com.quandot.musicplayer.feature.library.ui.components.SONG_ROW_DURATION_END_OFFSET
import com.quandot.musicplayer.feature.library.ui.components.SONG_ROW_ITEM_GAP
import com.quandot.musicplayer.feature.library.ui.components.SongDurationColumn
import com.quandot.musicplayer.feature.library.ui.components.SongRowMoreButton

// ═══ Layout Constants ═══
internal const val LANDSCAPE_HEADER_WEIGHT_COMPACT: Float = 0.42f

internal const val LANDSCAPE_LIST_WEIGHT_COMPACT: Float = 0.58f

internal const val SUBDETAIL_ASYNC_SORT_THRESHOLD: Int = 200

internal val FAVORITES_ACCENT_COLOR: Color = Color(0xFFE91E63)

internal val SUBDETAIL_SONG_ROW_SHAPE: RoundedCornerShape = RoundedCornerShape(12.dp)

internal val SUBDETAIL_SONG_THUMB_SHAPE: RoundedCornerShape = RoundedCornerShape(8.dp)

// ═══ Sub-Detail Scaffold ═══
/**
 * Shared adaptive scaffold providing Material 3 top-bar navigation, split-pane landscape
 * support, sort controls, system scrollbar, and per-track action sheets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubDetailScaffold(
    title: String,
    onBackClick: () -> Unit,
    songs: List<Song>,
    viewModel: MusicViewModel,
    availableSortOptions: List<SongSortOption>,
    defaultSortOption: SongSortOption,
    headerContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    extraContentAboveSongs: (@Composable () -> Unit)? = null,
    topBarActions: (@Composable RowScope.() -> Unit)? = null,
    onRemoveSong: ((Song) -> Unit)? = null,
    removeSongLabel: String? = null,
    playCounts: Map<Long, Int>? = null,
    isEditing: Boolean = false,
    onMoveEditingSong: ((Int, Int) -> Unit)? = null,
    onRemoveEditingSong: ((Song) -> Unit)? = null,
    sortResetTrigger: Int = 0,
) {
    val isScreenVisible = LocalScreenVisible.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val currentSongState = viewModel.currentSong.collectWhenActive(isScreenVisible)
    val isPlayingState = viewModel.isPlaying.collectWhenActive(isScreenVisible)
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val haptic = LocalHapticFeedback.current

    var userSortOption by rememberSaveable(title, sortResetTrigger) { mutableStateOf<SongSortOption?>(null) }
    val sortOption = if (isEditing) {
        defaultSortOption
    } else {
        userSortOption?.takeIf { it in availableSortOptions } ?: defaultSortOption
    }
    var showSortMenu by remember { mutableStateOf(false) }
    var selectedSongForAction by remember { mutableStateOf<Song?>(null) }
    var infoDialogSong by remember { mutableStateOf<Song?>(null) }

    val syncSortedSongs = remember(songs, sortOption, playCounts) {
        if (
            sortOption == SongSortOption.PLAYLIST_ORDER ||
            sortOption == SongSortOption.RECENTLY_PLAYED ||
            songs.size < SUBDETAIL_ASYNC_SORT_THRESHOLD
        ) {
            sortSubDetailSongs(songs, sortOption, playCounts)
        } else {
            null
        }
    }
    val asyncSortedSongs by produceState(
        initialValue = emptyList(),
        songs,
        sortOption,
        playCounts,
        syncSortedSongs,
    ) {
        if (syncSortedSongs == null) {
            value = withContext(AppDispatchers.backgroundWorker) {
                sortSubDetailSongs(songs, sortOption, playCounts)
            }
        }
    }
    val sortedSongs = syncSortedSongs ?: asyncSortedSongs

    val totalDurationMs = remember(songs) { songs.sumOf { it.duration } }
    val formattedTotalDuration = localizedTotalDuration(totalDurationMs)

    val listState = rememberLazyListState()
    val isFastScrolling = rememberIsFastScrolling(listState)
    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val songItemIndexOffset = when {
        layout.useDetailSplitPane -> if (extraContentAboveSongs != null) 1 else 0
        layout.isTabletOrExpanded -> 1
        else -> if (extraContentAboveSongs != null) 4 else 3
    }
    val latestSortedSongs = rememberUpdatedState(sortedSongs)
    val latestOnMoveEditingSong = rememberUpdatedState(onMoveEditingSong)
    val latestSongItemIndexOffset = rememberUpdatedState(songItemIndexOffset)
    val scrollThresholdPadding = remember(bottomPadding) {
        PaddingValues(top = 8.dp, bottom = bottomPadding)
    }
    val reorderableLazyListState = rememberReorderableLazyListState(
        lazyListState = listState,
        scrollThresholdPadding = scrollThresholdPadding,
    ) { from, to ->
        val offset = latestSongItemIndexOffset.value
        val fromSongIdx = from.index - offset
        val toSongIdx = to.index - offset
        val currentList = latestSortedSongs.value
        if ((fromSongIdx in currentList.indices) && (toSongIdx in currentList.indices) && (fromSongIdx != toSongIdx)) {
            latestOnMoveEditingSong.value?.invoke(fromSongIdx, toSongIdx)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    var isHandleDragActive by remember { mutableStateOf(false) }
    val isListDragging = isEditing && (isHandleDragActive || reorderableLazyListState.isAnyItemDragging)
    DisposableEffect(isEditing) {
        onDispose { isHandleDragActive = false }
    }

    val moreDesc = stringResource(R.string.action_more)
    val removeEditDesc = removeSongLabel ?: stringResource(R.string.song_action_remove_playlist)
    val dragReorderDesc = stringResource(R.string.cd_drag_reorder)
    val onDragHaptic = remember(haptic) {
        { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
    }
    val onSetDraggingActive = remember { { active: Boolean -> isHandleDragActive = active } }
    val typography = MaterialTheme.typography
    val songTitleStyle = remember(typography) {
        typography.bodyLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
    val songTitleCurrentStyle = remember(typography) {
        typography.bodyLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
    val songSubtitleStyle = remember(typography) {
        typography.bodySmall.copy(fontSize = 12.sp)
    }

    val subDetailActionBar: @Composable () -> Unit = {
        LibraryActionBar(
            onPlayAll = {
                if (!isEditing && sortedSongs.isNotEmpty()) {
                    viewModel.playAll(sortedSongs, sourceName = title)
                }
            },
            onShuffleAll = {
                if (!isEditing && sortedSongs.isNotEmpty()) {
                    viewModel.shuffleAll(sortedSongs, sourceName = title)
                }
            },
            onAddAllToQueue = {
                if (!isEditing && sortedSongs.isNotEmpty()) {
                    val addedCount = viewModel.addSongsToQueue(sortedSongs, sourceName = title)
                    showAddedSongsToQueueToast(context, resources, addedCount)
                }
            },
            isPlayEnabled = !isEditing && sortedSongs.isNotEmpty(),
            showSort = !isEditing,
            isSortActive = sortOption != defaultSortOption,
            summaryText = formattedTotalDuration,
            sortMenuExpanded = showSortMenu,
            onSortMenuExpandedChange = { showSortMenu = it },
            horizontalPadding = 0.dp,
            sortMenuContent = {
                Text(
                    stringResource(R.string.sort_by_header),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                availableSortOptions.forEach { option ->
                    FastDropdownMenuItem(
                        text = {
                            Text(
                                option.localizedLabel(),
                                fontWeight = if (sortOption == option) FontWeight.Bold else FontWeight.Normal,
                                color = if (sortOption == option) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        onClick = {
                            userSortOption = option
                            showSortMenu = false
                        },
                        leadingIcon = {
                            if (sortOption == option) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Spacer(modifier = Modifier.size(18.dp))
                            }
                        },
                    )
                }
            },
        )
    }

    val onPlayTrack = remember(viewModel, sortedSongs, title) {
        { song: Song -> viewModel.playSongFromTap(song, sortedSongs, sourceName = title) }
    }
    val onShowMoreAction = remember {
        { song: Song -> selectedSongForAction = song }
    }
    val latestOnRemoveEditingSong = rememberUpdatedState(onRemoveEditingSong)
    val onRemoveEditTrack = remember {
        { song: Song -> latestOnRemoveEditingSong.value?.invoke(song) ?: Unit }
    }
    val rowWidthModifier = if (layout.isTabletOrExpanded) {
        Modifier.widthIn(max = layout.maxListContentWidth).fillMaxWidth()
    } else {
        Modifier.fillMaxWidth()
    }

    val renderSongItems: LazyListScope.() -> Unit = {
        itemsIndexed(
            items = sortedSongs,
            key = { _, song -> song.id },
            contentType = { _, _ -> if (isEditing) "subdetail_edit_song_item" else "subdetail_song_item" },
        ) { _, song ->
            val isCurrent by remember(song.id, currentSongState) {
                derivedStateOf { currentSongState.value?.id == song.id }
            }
            val isCurrentPlaying by remember(song.id, currentSongState, isPlayingState) {
                derivedStateOf { (currentSongState.value?.id == song.id) && isPlayingState.value }
            }
            if (isEditing) {
                ReorderableItem(
                    state = reorderableLazyListState,
                    key = song.id,
                    animateItemModifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                ) { isDragging ->
                    SubDetailEditableSongRow(
                        song = song,
                        isCurrent = isCurrent,
                        isCurrentPlaying = isCurrentPlaying,
                        isDragging = isDragging,
                        animationsEnabled = animationsEnabled,
                        removeDesc = removeEditDesc,
                        dragReorderDesc = dragReorderDesc,
                        dragHandleModifier = Modifier.draggableHandle(
                            dragGestureDetector = ReorderableHandleDragDetector,
                            onDragStarted = {
                                onSetDraggingActive(true)
                                onDragHaptic()
                            },
                            onDragStopped = {
                                onSetDraggingActive(false)
                            },
                        ),
                        onSongClick = onPlayTrack,
                        onRemoveClick = onRemoveEditTrack,
                        modifier = rowWidthModifier,
                    )
                }
            } else {
                SubDetailSongRow(
                    song = song,
                    isCurrent = isCurrent,
                    isCurrentPlaying = isCurrentPlaying,
                    moreDesc = moreDesc,
                    songTitleStyle = songTitleStyle,
                    songTitleCurrentStyle = songTitleCurrentStyle,
                    songSubtitleStyle = songSubtitleStyle,
                    playCount = playCounts?.get(song.id),
                    onSongClick = onPlayTrack,
                    onMoreClick = onShowMoreAction,
                    modifier = rowWidthModifier,
                )
            }
        }
    }

    CompositionLocalProvider(LocalFastScrollingState provides isFastScrolling) {
        LazyListArtPrefetchEffect(
            listState = listState,
            itemCount = sortedSongs.size,
            bucket = ArtResolutionBucket.THUMBNAIL,
            isActive = !isListDragging,
            itemIndexOffset = songItemIndexOffset,
            requestAtIndex = { idx -> sortedSongs.getOrNull(idx)?.toAlbumArtRequest() },
        )
        when {
            layout.useDetailSplitPane -> SubDetailSplitPaneScaffold(
                listState = listState,
                horizontalPadding = layout.horizontalPadding,
                bottomPadding = bottomPadding,
                isTablet = layout.isTabletOrExpanded,
                isEditMode = isEditing,
                isListDragging = isListDragging,
                modifier = modifier,
                onBackClick = onBackClick,
                topBarActions = topBarActions,
                headerContent = headerContent,
                extraContentAboveSongs = extraContentAboveSongs,
                subDetailActionBar = subDetailActionBar,
                renderSongItems = renderSongItems,
            )
            layout.isTabletOrExpanded -> SubDetailTabletScaffold(
                listState = listState,
                horizontalPadding = layout.horizontalPadding,
                bottomPadding = bottomPadding,
                maxListContentWidth = layout.maxListContentWidth,
                isEditMode = isEditing,
                isListDragging = isListDragging,
                modifier = modifier,
                onBackClick = onBackClick,
                topBarActions = topBarActions,
                headerContent = headerContent,
                extraContentAboveSongs = extraContentAboveSongs,
                subDetailActionBar = subDetailActionBar,
                renderSongItems = renderSongItems,
            )
            else -> SubDetailPhoneScaffold(
                listState = listState,
                horizontalPadding = layout.horizontalPadding,
                bottomPadding = bottomPadding,
                isEditMode = isEditing,
                isListDragging = isListDragging,
                modifier = modifier,
                onBackClick = onBackClick,
                topBarActions = topBarActions,
                headerContent = headerContent,
                extraContentAboveSongs = extraContentAboveSongs,
                subDetailActionBar = subDetailActionBar,
                renderSongItems = renderSongItems,
            )
        }
    }

    selectedSongForAction?.let { actionSong ->
        SongActionBottomSheet(
            song = actionSong,
            viewModel = viewModel,
            onDismissRequest = { selectedSongForAction = null },
            onRemoveFromPlaylist = if (onRemoveSong != null) {
                { onRemoveSong(actionSong) }
            } else {
                null
            },
            removeFromPlaylistLabel = removeSongLabel,
            onShowSongInfo = { infoDialogSong = it },
        )
    }

    infoDialogSong?.let { targetSong ->
        SongInfoDialog(song = targetSong) {
            infoDialogSong = null
        }
    }
}

// ═══ Adaptive Layout Panes ═══
@Composable
private fun SubDetailSplitPaneScaffold(
    listState: LazyListState,
    horizontalPadding: Dp,
    bottomPadding: Dp,
    isTablet: Boolean,
    isEditMode: Boolean,
    isListDragging: Boolean,
    modifier: Modifier,
    onBackClick: () -> Unit,
    topBarActions: (@Composable RowScope.() -> Unit)?,
    headerContent: @Composable () -> Unit,
    extraContentAboveSongs: (@Composable () -> Unit)?,
    subDetailActionBar: @Composable () -> Unit,
    renderSongItems: LazyListScope.() -> Unit,
) {
    val layoutDir = LocalLayoutDirection.current
    val horizontalSafePadding = paneHorizontalInsets().asPaddingValues()
    val leftSafeStart = horizontalSafePadding.calculateStartPadding(layoutDir)
    val rightSafeEnd = horizontalSafePadding.calculateEndPadding(layoutDir)
    AppWallpaperSurface(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(paneTopInsets()),
        ) {
            Column(
                modifier = Modifier
                    .weight(LANDSCAPE_HEADER_WEIGHT_COMPACT)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = leftSafeStart + horizontalPadding,
                        end = horizontalPadding,
                        top = if (isTablet) 10.dp else 4.dp,
                        bottom = bottomPadding,
                    ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircleBackButton(onClick = onBackClick)
                    if (topBarActions != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            content = topBarActions,
                        )
                    }
                }

                headerContent()
                Spacer(modifier = Modifier.height(6.dp))
                subDetailActionBar()
            }

            Box(
                modifier = Modifier
                    .weight(LANDSCAPE_LIST_WEIGHT_COMPACT)
                    .fillMaxHeight(),
            ) {
                LazyColumn(
                    state = listState,
                    userScrollEnabled = !isListDragging,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = rightSafeEnd + horizontalPadding,
                        top = 8.dp,
                        bottom = bottomPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (extraContentAboveSongs != null) {
                        item(key = "subdetail_landscape_extra", contentType = "subdetail_extra") {
                            extraContentAboveSongs()
                        }
                    }
                    renderSongItems()
                }

                LibraryFastScroller(
                    listState = listState,
                    bottomPadding = bottomPadding,
                    enabled = !isListDragging,
                    thumbOnlyTouchTarget = isEditMode,
                    modifier = Modifier.align(Alignment.TopEnd),
                    getBubbleText = null,
                )
            }
        }
    }
}

@Composable
private fun SubDetailTabletScaffold(
    listState: LazyListState,
    horizontalPadding: Dp,
    bottomPadding: Dp,
    maxListContentWidth: Dp,
    isEditMode: Boolean,
    isListDragging: Boolean,
    modifier: Modifier,
    onBackClick: () -> Unit,
    topBarActions: (@Composable RowScope.() -> Unit)?,
    headerContent: @Composable () -> Unit,
    extraContentAboveSongs: (@Composable () -> Unit)?,
    subDetailActionBar: @Composable () -> Unit,
    renderSongItems: LazyListScope.() -> Unit,
) {
    AppWallpaperSurface(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(paneTopInsets()),
        ) {
            LazyColumn(
                state = listState,
                userScrollEnabled = !isListDragging,
                modifier = Modifier.fillMaxSize(),
                contentPadding = paneContentPadding(
                    baseHorizontal = horizontalPadding,
                    top = 10.dp,
                    bottom = bottomPadding,
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item(key = "subdetail_tablet_header", contentType = "subdetail_header") {
                    Column(
                        modifier = Modifier
                            .widthIn(max = maxListContentWidth)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircleBackButton(onClick = onBackClick)
                            if (topBarActions != null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    content = topBarActions,
                                )
                            }
                        }

                        headerContent()
                        if (extraContentAboveSongs != null) {
                            extraContentAboveSongs()
                        }
                        subDetailActionBar()
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }
                renderSongItems()
            }

            LibraryFastScroller(
                listState = listState,
                bottomPadding = bottomPadding,
                enabled = !isListDragging,
                thumbOnlyTouchTarget = isEditMode,
                modifier = Modifier.align(Alignment.TopEnd),
                getBubbleText = null,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SubDetailPhoneScaffold(
    listState: LazyListState,
    horizontalPadding: Dp,
    bottomPadding: Dp,
    isEditMode: Boolean,
    isListDragging: Boolean,
    modifier: Modifier,
    onBackClick: () -> Unit,
    topBarActions: (@Composable RowScope.() -> Unit)?,
    headerContent: @Composable () -> Unit,
    extraContentAboveSongs: (@Composable () -> Unit)?,
    subDetailActionBar: @Composable () -> Unit,
    renderSongItems: LazyListScope.() -> Unit,
) {
    AppWallpaperSurface(modifier = modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { },
                    navigationIcon = {
                        CircleBackButton(
                            onClick = onBackClick,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    },
                    actions = {
                        if (topBarActions != null) {
                            Row(
                                modifier = Modifier.padding(end = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                content = topBarActions,
                            )
                        }
                    },
                    windowInsets = paneTopHorizontalInsets(),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                )
            },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = Color.Transparent,
            modifier = Modifier.fillMaxSize(),
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                LazyColumn(
                    state = listState,
                    userScrollEnabled = !isListDragging,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = paneContentPadding(
                        baseHorizontal = horizontalPadding,
                        top = 4.dp,
                        bottom = bottomPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item(key = "subdetail_phone_header", contentType = "subdetail_header") { headerContent() }
                    if (extraContentAboveSongs != null) {
                        item(key = "subdetail_phone_extra", contentType = "subdetail_extra") { extraContentAboveSongs() }
                    }
                    item(key = "subdetail_phone_actions", contentType = "subdetail_actions") { subDetailActionBar() }
                    item(key = "subdetail_phone_divider", contentType = "subdetail_divider") {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                    renderSongItems()
                }

                LibraryFastScroller(
                    listState = listState,
                    bottomPadding = bottomPadding,
                    enabled = !isListDragging,
                    thumbOnlyTouchTarget = isEditMode,
                    modifier = Modifier.align(Alignment.TopEnd),
                    getBubbleText = null,
                )
            }
        }
    }
}

// ═══ Sub-components & Track Sorting ═══
@Composable
internal fun SubDetailSongRow(
    song: Song,
    isCurrent: Boolean,
    isCurrentPlaying: Boolean,
    moreDesc: String,
    songTitleStyle: TextStyle,
    songTitleCurrentStyle: TextStyle,
    songSubtitleStyle: TextStyle,
    onSongClick: (Song) -> Unit,
    onMoreClick: (Song) -> Unit,
    modifier: Modifier = Modifier,
    playCount: Int? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val onClickItem = remember(song.id, onSongClick) { { onSongClick(song) } }
    val onMoreItem = remember(song.id, onMoreClick) { { onMoreClick(song) } }
    val artistLabel = localizedArtistName(song.artist)
    val albumLabel = localizedAlbumName(song.album)
    val subtitleText = remember(artistLabel, albumLabel) { "$artistLabel • $albumLabel" }

    Row(
        modifier = modifier
            .then(
                if (isCurrent) {
                    Modifier.background(
                        color = colorScheme.primary.copy(alpha = 0.12f),
                        shape = SUBDETAIL_SONG_ROW_SHAPE,
                    )
                } else {
                    Modifier
                },
            )
            .noRippleClickable(onClick = onClickItem)
            .padding(vertical = 7.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(SUBDETAIL_SONG_THUMB_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            AlbumArtImage(
                song = song,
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

        Spacer(modifier = Modifier.width(SONG_ROW_ITEM_GAP))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (playCount != null) {
                Text(
                    text = pluralStringResource(R.plurals.history_play_count, playCount, playCount),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colorScheme.primary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = song.title,
                style = if (isCurrent) songTitleCurrentStyle else songTitleStyle,
                color = if (isCurrent) colorScheme.primary else colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitleText,
                style = songSubtitleStyle,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }

        SongDurationColumn(
            song = song,
            durationStyle = songSubtitleStyle,
            durationColor = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier
                .padding(start = (SONG_ROW_ITEM_GAP - SONG_ROW_DURATION_END_OFFSET).coerceAtLeast(0.dp))
                .offset(x = SONG_ROW_DURATION_END_OFFSET),
        )

        SongRowMoreButton(
            contentDescription = moreDesc,
            tint = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant,
            onClick = onMoreItem,
        )
    }
}

internal fun sortSubDetailSongs(
    songs: List<Song>,
    sortOption: SongSortOption,
    playCounts: Map<Long, Int>? = null,
): List<Song> {
    return when (sortOption) {
        SongSortOption.PLAYLIST_ORDER, SongSortOption.RECENTLY_PLAYED -> songs
        SongSortOption.MOST_PLAYED -> songs.sortedWith(
            compareByDescending<Song> { playCounts?.get(it.id) ?: 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        SongSortOption.LEAST_PLAYED -> songs.sortedWith(
            compareBy<Song> { playCounts?.get(it.id) ?: 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        SongSortOption.TRACK_NUMBER -> songs.sortedWith(
            compareBy<Song> { if (it.trackNumber > 0) 0 else 1 }
                .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        SongSortOption.TITLE_AZ -> songs.sortedWith(compareBy(NATURAL_TEXT_COMPARATOR) { it.title })
        SongSortOption.TITLE_ZA -> songs.sortedWith(
            compareByDescending<Song, String>(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        SongSortOption.FILE_NAME_AZ -> songs.sortedWith(
            compareBy(NATURAL_TEXT_COMPARATOR, ::extractSongFileName),
        )
        SongSortOption.ARTIST -> songs.sortedWith(
            compareBy<Song> { if (isUnknownArtistName(it.artist)) 1 else 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.artist }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.album }
                .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        SongSortOption.ALBUM -> songs.sortedWith(
            compareBy<Song> { if (isUnknownAlbumName(it.album)) 1 else 0 }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.album }
                .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        SongSortOption.YEAR -> songs.sortedWith(
            compareBy<Song> { if (it.year > 0) 0 else 1 }
                .thenByDescending { it.year }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.album }
                .thenBy { if (it.discNumber > 0) it.discNumber else 0 }
                .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        SongSortOption.DATE_ADDED -> songs.sortedWith(
            compareByDescending<Song> { it.dateAdded }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        SongSortOption.DURATION -> songs.sortedWith(
            compareByDescending<Song> { it.duration }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
        SongSortOption.FILE_SIZE -> songs.sortedWith(
            compareByDescending<Song> { it.fileSize }
                .thenBy(NATURAL_TEXT_COMPARATOR) { it.title },
        )
    }
}
