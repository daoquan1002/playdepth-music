/** NowPlayingTabletQueuePanel — Inline drag-reorderable queue panel, header, and playlist dialog. */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import sh.calvin.reorderable.rememberReorderableLazyListState
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.coalesceQueueMoves
import com.quandot.musicplayer.core.common.localizedQueueSource
import com.quandot.musicplayer.core.common.resolveQueueDisplayPosition
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_FIELD_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.MarqueeFadingText
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.components.SyncDialogSystemBars
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.theme.LocalIsMotionTransitioning
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.feature.nowplaying.ui.TABLET_MARQUEE_INITIAL_DELAY_MS
import com.quandot.musicplayer.feature.nowplaying.ui.TABLET_MARQUEE_REPEAT_DELAY_MS
import com.quandot.musicplayer.feature.nowplaying.ui.resolveNowPlayingMarqueeIterations

// ═══ Layout Shapes & Constants ═══
internal val QUEUE_ROW_SHAPE = RoundedCornerShape(12.dp)
internal val QUEUE_THUMB_SHAPE = RoundedCornerShape(8.dp)
internal val QUEUE_PANEL_COMPACT_SHAPE = RoundedCornerShape(20.dp)
internal val QUEUE_PANEL_REGULAR_SHAPE = RoundedCornerShape(24.dp)
internal val QUEUE_COMPACT_EDGE_FADE_HEIGHT = 18.dp
internal val QUEUE_REGULAR_EDGE_FADE_HEIGHT = 24.dp
internal const val QUEUE_EDGE_FADE_FRACTION = 0.12f

// ═══ Inline Queue Panel ═══
/** Inline drag-reorderable queue panel used in Landscape right column and Portrait swap slot. */
@Composable
internal fun TabletInlineQueuePanel(
    song: Song,
    isPlaying: Boolean,
    queue: List<Song>,
    queueSource: String,
    isActive: Boolean,
    isShuffle: Boolean,
    isModernStyle: Boolean,
    isLightAmbientBg: Boolean,
    palette: NowPlayingPalette,
    viewModel: MusicViewModel?,
    bottomExtraPadding: Dp,
    onSelectSongFromQueue: (Song) -> Unit,
    onReorderQueue: (Int, Int) -> Unit,
    onRemoveFromQueue: (Song) -> Unit,
    modifier: Modifier = Modifier,
    isCompactRows: Boolean = false,
    borderless: Boolean = false,
    fadeVerticalEdges: Boolean = borderless,
    edgeFadeTopColor: Color? = null,
    edgeFadeBottomColor: Color? = null,
    onDraggingChanged: ((Boolean) -> Unit)? = null,
) {
    val currentQueueIdx = viewModel?.currentQueueIndex?.collectWhenActive(isActive)?.value ?: 0
    val isQueueShuffling = viewModel?.isQueueShuffling?.collectWhenActive(isActive)?.value ?: false
    val queueShuffleVersion = viewModel?.queueShuffleVersion?.collectWhenActive(isActive)?.value
        ?: if (isShuffle) 1L else 0L
    val isUiForeground = LocalIsUiForeground.current.value
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    var localDragQueue by remember { mutableStateOf<List<Song>?>(null) }
    var pendingCommittedQueue by remember { mutableStateOf<List<Song>?>(null) }
    var pendingCommitSourceQueue by remember { mutableStateOf<List<Song>?>(null) }
    val pendingDragMoves = remember { mutableListOf<Pair<Int, Int>>() }
    var isHandleDragActive by remember { mutableStateOf(value = false) }
    var lastSyncedShuffleVersion by remember { mutableLongStateOf(queueShuffleVersion) }
    var lastSyncedQueueSize by remember { mutableIntStateOf(queue.size) }

    val latestQueueState = rememberUpdatedState(queue)
    val latestViewModel = rememberUpdatedState(viewModel)
    val latestOnReorderQueue = rememberUpdatedState(onReorderQueue)
    val latestOnDraggingChanged = rememberUpdatedState(onDraggingChanged)

    val dragQueue = localDragQueue
    val committedQueue = pendingCommittedQueue
    val displayedQueue = when {
        dragQueue != null -> dragQueue
        (committedQueue != null) && (queue === pendingCommitSourceQueue) -> committedQueue
        else -> queue
    }
    val hasPendingLocalOrder = (localDragQueue != null) ||
        ((pendingCommittedQueue != null) && (queue === pendingCommitSourceQueue))

    val currentSongIndex = remember(displayedQueue, song, currentQueueIdx, hasPendingLocalOrder) {
        if (!hasPendingLocalOrder &&
            (currentQueueIdx in displayedQueue.indices) &&
            ((displayedQueue[currentQueueIdx].id == song.id) ||
                ((song.instanceId > 0L) && (displayedQueue[currentQueueIdx].instanceId == song.instanceId)))
        ) {
            currentQueueIdx
        } else if (song.instanceId > 0L) {
            displayedQueue.indexOfFirst { it.instanceId == song.instanceId }
        } else {
            displayedQueue.indexOfFirst { it.id == song.id }
        }
    }

    val queueListState = rememberLazyListState(
        initialFirstVisibleItemIndex = currentSongIndex.coerceAtLeast(0),
    )
    val haptic = LocalHapticFeedback.current
    var showCreatePlaylistFromQueueDialog by remember { mutableStateOf(value = false) }

    val commitPendingDrag: () -> Unit = remember {
        {
            val movesSnapshot = if (pendingDragMoves.isNotEmpty()) pendingDragMoves.toList() else emptyList()
            val draggedSnapshot = localDragQueue
            pendingDragMoves.clear()
            localDragQueue = null
            val coalesced = if (movesSnapshot.isNotEmpty()) coalesceQueueMoves(movesSnapshot) else emptyList()
            if (coalesced.isNotEmpty()) {
                if (draggedSnapshot != null) {
                    pendingCommitSourceQueue = latestQueueState.value
                    pendingCommittedQueue = draggedSnapshot
                }
                val vm = latestViewModel.value
                if (vm != null) {
                    vm.reorderQueueMoves(coalesced)
                } else {
                    val reorderCallback = latestOnReorderQueue.value
                    for ((fromIdx, toIdx) in coalesced) reorderCallback(fromIdx, toIdx)
                }
            }
        }
    }

    val listTopPadding = when {
        fadeVerticalEdges -> if (isCompactRows) 12.dp else 16.dp
        borderless || isCompactRows -> 6.dp
        else -> 8.dp
    }
    val listBottomPadding = if (fadeVerticalEdges) {
        maxOf(bottomExtraPadding, if (isCompactRows) 14.dp else 18.dp)
    } else {
        bottomExtraPadding
    }
    val scrollThresholdPadding = remember(listTopPadding, listBottomPadding) {
        PaddingValues(top = listTopPadding, bottom = listBottomPadding)
    }

    val reorderableLazyListState = rememberReorderableLazyListState(
        lazyListState = queueListState,
        scrollThresholdPadding = scrollThresholdPadding,
    ) { from, to ->
        val baseQueue = localDragQueue
            ?: pendingCommittedQueue?.takeIf { latestQueueState.value === pendingCommitSourceQueue }
            ?: latestQueueState.value
        if ((from.index in baseQueue.indices) && (to.index in baseQueue.indices) && (from.index != to.index)) {
            localDragQueue = baseQueue.toMutableList().apply { add(to.index, removeAt(from.index)) }
            pendingDragMoves.add(from.index to to.index)
            pendingCommittedQueue = null
            pendingCommitSourceQueue = null
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    LaunchedEffect(queue, queueShuffleVersion) {
        val shuffleChanged = queueShuffleVersion != lastSyncedShuffleVersion
        val sizeChanged = queue.size != lastSyncedQueueSize
        lastSyncedShuffleVersion = queueShuffleVersion
        lastSyncedQueueSize = queue.size
        if ((shuffleChanged || sizeChanged) && ((localDragQueue != null) || pendingDragMoves.isNotEmpty())) {
            localDragQueue = null
            pendingDragMoves.clear()
            pendingCommittedQueue = null
            pendingCommitSourceQueue = null
            return@LaunchedEffect
        }
        val srcQueue = pendingCommitSourceQueue
        if ((pendingCommittedQueue != null) && (srcQueue != null) && (queue !== srcQueue)) {
            pendingCommittedQueue = null
            pendingCommitSourceQueue = null
        }
    }

    LaunchedEffect(pendingCommittedQueue) {
        if (pendingCommittedQueue == null) return@LaunchedEffect
        delay(PENDING_COMMIT_TIMEOUT_MS.milliseconds)
        pendingCommittedQueue = null
        pendingCommitSourceQueue = null
    }

    val isQueueDragging = isActive && (isHandleDragActive || reorderableLazyListState.isAnyItemDragging)
    LaunchedEffect(isQueueDragging) { latestOnDraggingChanged.value?.invoke(isQueueDragging) }
    LaunchedEffect(isActive) { if (!isActive) isHandleDragActive = false }

    DisposableEffect(Unit) {
        onDispose {
            isHandleDragActive = false
            latestOnDraggingChanged.value?.invoke(false)
            if (pendingDragMoves.isNotEmpty() || (localDragQueue != null)) commitPendingDrag()
        }
    }

    LaunchedEffect(isActive) {
        if (isActive && (currentSongIndex in displayedQueue.indices)) {
            val layoutInfo = queueListState.layoutInfo
            if (layoutInfo.visibleItemsInfo.isEmpty()) return@LaunchedEffect
            val viewportTop = layoutInfo.viewportStartOffset
            val viewportBottom = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
            val activeItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == currentSongIndex }
            val isFullyVisible = (activeItem != null) &&
                (activeItem.offset >= viewportTop) &&
                ((activeItem.offset + activeItem.size) <= viewportBottom)
            if (!isFullyVisible) queueListState.scrollToItem(currentSongIndex, 0)
        }
    }

    var prevTrackKey by remember { mutableStateOf(song.id to song.instanceId) }
    var prevSongIndex by remember { mutableIntStateOf(currentSongIndex) }
    LaunchedEffect(song.id, song.instanceId, currentSongIndex, isActive) {
        val currentTrackKey = song.id to song.instanceId
        val trackChanged = currentTrackKey != prevTrackKey
        val oldIndex = prevSongIndex
        prevTrackKey = currentTrackKey
        prevSongIndex = currentSongIndex

        if (!trackChanged || !isActive || (currentSongIndex !in displayedQueue.indices)) return@LaunchedEffect
        if (reorderableLazyListState.isAnyItemDragging || queueListState.isScrollInProgress) return@LaunchedEffect

        val layoutInfo = queueListState.layoutInfo
        val visibleItems = layoutInfo.visibleItemsInfo
        if (visibleItems.isEmpty()) {
            queueListState.scrollToItem(currentSongIndex, 0)
            return@LaunchedEffect
        }

        val viewportTop = layoutInfo.viewportStartOffset
        val viewportBottom = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
        val targetItem = visibleItems.firstOrNull { it.index == currentSongIndex }
        val isTargetFullyVisible = (targetItem != null) &&
            (targetItem.offset >= viewportTop) &&
            ((targetItem.offset + targetItem.size) <= viewportBottom)
        if (isTargetFullyVisible) return@LaunchedEffect

        val wasOldIndexVisible = (oldIndex in displayedQueue.indices) && visibleItems.any { it.index == oldIndex }
        val isAdjacentForward = (oldIndex >= 0) && ((currentSongIndex - oldIndex) == 1)

        when {
            (targetItem != null) && ((targetItem.offset + targetItem.size) > viewportBottom) -> {
                val scrollDelta = ((targetItem.offset + targetItem.size) - viewportBottom).coerceAtLeast(0)
                if (scrollDelta > 0) queueListState.scrollBy(scrollDelta.toFloat())
            }
            wasOldIndexVisible && isAdjacentForward -> {
                val lastItem = visibleItems.last()
                val overflowPastBottom = ((lastItem.offset + lastItem.size) - viewportBottom).coerceAtLeast(0)
                val scrollDelta = overflowPastBottom + lastItem.size + layoutInfo.mainAxisItemSpacing
                if (scrollDelta > 0) {
                    queueListState.scrollBy(scrollDelta.toFloat())
                } else {
                    queueListState.scrollToItem(currentSongIndex, 0)
                }
            }
            wasOldIndexVisible -> queueListState.scrollToItem(currentSongIndex, 0)
        }
    }

    val listRefreshAlpha = remember { Animatable(1f) }
    var lastHandledShuffleVersion by remember { mutableLongStateOf(queueShuffleVersion) }
    var wasActiveOnShuffleCheck by remember { mutableStateOf(isActive) }
    LaunchedEffect(isActive, isQueueShuffling, queueShuffleVersion) {
        if (!isActive) {
            wasActiveOnShuffleCheck = false
            if (listRefreshAlpha.value != 1f) {
                listRefreshAlpha.stop()
                listRefreshAlpha.snapTo(1f)
            }
            return@LaunchedEffect
        }
        val wasAlreadyActive = wasActiveOnShuffleCheck
        wasActiveOnShuffleCheck = true
        if (isQueueShuffling) {
            if (wasAlreadyActive && animationsEnabled) {
                listRefreshAlpha.animateTo(0f, tween(durationMillis = 120, easing = M3Motion.StandardAccelerate))
            } else {
                listRefreshAlpha.snapTo(0f)
            }
            return@LaunchedEffect
        }
        val shouldPinOnShuffle = queueShuffleVersion != lastHandledShuffleVersion
        if (shouldPinOnShuffle) {
            lastHandledShuffleVersion = queueShuffleVersion
            if (wasAlreadyActive && animationsEnabled && (listRefreshAlpha.value > 0.5f)) {
                listRefreshAlpha.animateTo(0f, tween(durationMillis = 90, easing = M3Motion.StandardAccelerate))
            }
            if (currentSongIndex in displayedQueue.indices) queueListState.scrollToItem(currentSongIndex, 0)
        }
        if (listRefreshAlpha.value < 0.999f) {
            if (wasAlreadyActive && animationsEnabled) {
                listRefreshAlpha.animateTo(1f, tween(durationMillis = 180, easing = M3Motion.StandardDecelerate))
            } else {
                listRefreshAlpha.snapTo(1f)
            }
        }
    }

    val primaryInkLuminance = palette.primaryContentColor.let {
        (it.red * 0.2126f) + (it.green * 0.7152f) + (it.blue * 0.0722f)
    }
    val isLightPanelSurface = if (isModernStyle) isLightAmbientBg else primaryInkLuminance < 0.5f
    val useFramedModernSurface = !borderless
    val panelBg = if (useFramedModernSurface) {
        palette.primaryContentColor.copy(alpha = if (isLightPanelSurface) 0.06f else 0.09f)
    } else {
        Color.Transparent
    }
    val panelBorder = palette.primaryContentColor.copy(alpha = if (isLightPanelSurface) 0.13f else 0.15f)
    val currentRowBg = palette.primaryContentColor.copy(alpha = if (isLightPanelSurface) 0.12f else 0.16f)
    val draggingRowBg = palette.primaryContentColor.copy(alpha = if (isLightPanelSurface) 0.18f else 0.24f)
    val rowPrimaryInk = palette.primaryContentColor
    val rowSecondaryInk = palette.secondaryContentColor
    val rowAccentInk = palette.accentColor

    val queueContent: @Composable () -> Unit = {
        TabletQueuePanelContentBody(
            displayedQueue = displayedQueue,
            currentSongIndex = currentSongIndex,
            queueSource = queueSource,
            borderless = borderless,
            isCompactRows = isCompactRows,
            isActive = isActive,
            isPlaying = isPlaying,
            isQueueDragging = isQueueDragging,
            animationsEnabled = animationsEnabled,
            isUiForeground = isUiForeground,
            fadeVerticalEdges = fadeVerticalEdges,
            listTopPadding = listTopPadding,
            listBottomPadding = listBottomPadding,
            rowPrimaryInk = rowPrimaryInk,
            rowSecondaryInk = rowSecondaryInk,
            rowAccentInk = rowAccentInk,
            currentRowBg = currentRowBg,
            draggingRowBg = draggingRowBg,
            panelBorder = panelBorder,
            edgeFadeTopColor = edgeFadeTopColor,
            edgeFadeBottomColor = edgeFadeBottomColor,
            queueListState = queueListState,
            reorderableLazyListState = reorderableLazyListState,
            listRefreshAlpha = listRefreshAlpha,
            haptic = haptic,
            viewModel = viewModel,
            onShowCreatePlaylistDialog = { showCreatePlaylistFromQueueDialog = true },
            onSetDraggingActive = { active ->
                isHandleDragActive = active
                latestOnDraggingChanged.value?.invoke(isActive && (active || reorderableLazyListState.isAnyItemDragging))
            },
            commitPendingDrag = commitPendingDrag,
            onSelectSongFromQueue = onSelectSongFromQueue,
            onRemoveFromQueue = onRemoveFromQueue,
        )
    }

    if (borderless) {
        Box(modifier = modifier) { queueContent() }
    } else {
        Surface(
            shape = if (isCompactRows) QUEUE_PANEL_COMPACT_SHAPE else QUEUE_PANEL_REGULAR_SHAPE,
            color = panelBg,
            border = BorderStroke(1.dp, panelBorder),
            modifier = modifier,
        ) { queueContent() }
    }

    if (showCreatePlaylistFromQueueDialog && (viewModel != null)) {
        CreatePlaylistFromQueueDialog(
            viewModel = viewModel,
            displayedQueue = displayedQueue,
            onDismiss = { showCreatePlaylistFromQueueDialog = false },
        )
    }
}

// ═══ Queue Source Header & Create Playlist Dialog ═══
@Composable
internal fun TabletQueueSourceHeader(
    queueSource: String,
    currentSongIndex: Int,
    displayedQueueSize: Int,
    borderless: Boolean,
    isCompactRows: Boolean,
    isActive: Boolean,
    isUiForeground: Boolean,
    rowPrimaryInk: Color,
    rowSecondaryInk: Color,
    showAddPlaylistButton: Boolean,
    onShowCreatePlaylistDialog: () -> Unit,
) {
    val horizontalPad = when {
        borderless && isCompactRows -> 16.dp
        borderless -> 18.dp
        isCompactRows -> 14.dp
        else -> 20.dp
    }
    val topPad = when {
        borderless && isCompactRows -> 4.dp
        borderless -> 8.dp
        isCompactRows -> 8.dp
        else -> 14.dp
    }
    val bottomPad = when {
        borderless && isCompactRows -> 2.dp
        borderless -> 4.dp
        isCompactRows -> 8.dp
        else -> 14.dp
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = horizontalPad, end = horizontalPad, top = topPad, bottom = bottomPad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.queue_playing_from),
                style = MaterialTheme.typography.labelSmall,
                color = rowSecondaryInk,
            )
            Spacer(modifier = Modifier.height(if (isCompactRows) 0.dp else 2.dp))
            MarqueeFadingText(
                text = stringResource(
                    R.string.queue_header,
                    localizedQueueSource(queueSource),
                    resolveQueueDisplayPosition(currentSongIndex, displayedQueueSize),
                    displayedQueueSize,
                ),
                style = if (isCompactRows) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = rowPrimaryInk,
                marqueeIterations = resolveNowPlayingMarqueeIterations(
                    isActive = isActive,
                    isUiForeground = isUiForeground,
                    isMotionTransitioning = LocalIsMotionTransitioning.current.value,
                ),
                repeatDelayMillis = TABLET_MARQUEE_REPEAT_DELAY_MS,
                initialDelayMillis = TABLET_MARQUEE_INITIAL_DELAY_MS,
                edgeFadeWidth = 18.dp,
                fadeOverlayColor = null,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (showAddPlaylistButton) {
            IconButton(
                onClick = onShowCreatePlaylistDialog,
                modifier = Modifier.size(if (isCompactRows) 34.dp else 38.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                    contentDescription = stringResource(R.string.dialog_create_playlist_title),
                    tint = rowSecondaryInk,
                    modifier = Modifier.size(if (isCompactRows) 20.dp else 22.dp),
                )
            }
        }
    }
}

@Composable
internal fun CreatePlaylistFromQueueDialog(
    viewModel: MusicViewModel,
    displayedQueue: List<Song>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = context.applicationContext.resources
    var playlistName by remember { mutableStateOf("") }
    var isCreatingPlaylist by remember { mutableStateOf(value = false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
        title = {
            SyncDialogSystemBars()
            Text(text = stringResource(R.string.dialog_create_playlist_title), fontWeight = FontWeight.Bold)
        },
        text = {
            OutlinedTextField(
                value = playlistName,
                onValueChange = { playlistName = it },
                label = { Text(stringResource(R.string.dialog_playlist_name_label)) },
                singleLine = true,
                shape = APP_DIALOG_FIELD_SHAPE,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                enabled = playlistName.isNotBlank() && !isCreatingPlaylist,
                shape = APP_DIALOG_BUTTON_SHAPE,
                onClick = {
                    val trimmed = playlistName.trim()
                    if (trimmed.isNotEmpty() && !isCreatingPlaylist) {
                        isCreatingPlaylist = true
                        val appContext = context.applicationContext
                        viewModel.createPlaylistWithSongs(trimmed, displayedQueue) {
                            Toast.makeText(
                                appContext,
                                resources.getString(R.string.toast_created_playlist, trimmed),
                                Toast.LENGTH_SHORT,
                            ).show()
                            onDismiss()
                        }
                    }
                },
            ) {
                Text(stringResource(R.string.action_create))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = APP_DIALOG_BUTTON_SHAPE) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
