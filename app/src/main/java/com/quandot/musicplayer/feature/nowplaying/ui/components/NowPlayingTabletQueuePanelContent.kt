/** NowPlayingTabletQueuePanelContent — Header and reorderable LazyColumn extracted from [TabletInlineQueuePanel]. */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.IdentityHashMap
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableLazyListState
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.LazyListArtPrefetchEffect
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.core.designsystem.components.QueueEqualizerIndicator
import com.quandot.musicplayer.core.designsystem.components.rememberIsFastScrolling
import com.quandot.musicplayer.core.designsystem.components.lyrics.fadingVerticalEdges

// ═══ Queue Handle Drag Detector ═══
private const val QUEUE_HANDLE_DRAG_SLOP_DP = 3f
internal const val PENDING_COMMIT_TIMEOUT_MS = 400L

private val QUEUE_HANDLE_DRAG_DETECTOR = object : DragGestureDetector {
    override suspend fun PointerInputScope.detect(
        onDragStart: (Offset) -> Unit,
        onDragEnd: () -> Unit,
        onDragCancel: () -> Unit,
        onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit,
    ) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            down.consume()
            val slopPx = with(this) { QUEUE_HANDLE_DRAG_SLOP_DP.dp.toPx() }
            var activePointerId = down.id
            var dragStarted = false
            var dragCompleted = false
            var accumulatedDelta = Offset.Zero
            try {
                while (true) {
                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == activePointerId }
                    if (change == null) {
                        val fallbackPointer = event.changes.firstOrNull { it.pressed }
                        if (fallbackPointer != null) {
                            activePointerId = fallbackPointer.id
                            continue
                        }
                        if (dragStarted) dragCompleted = true
                        break
                    }
                    if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                        val otherDown = event.changes.firstOrNull { it.id != activePointerId && it.pressed }
                        if (otherDown != null) {
                            activePointerId = otherDown.id
                            continue
                        }
                        if (dragStarted) {
                            change.consume()
                            dragCompleted = true
                        }
                        break
                    }
                    val delta = change.positionChangeIgnoreConsumed()
                    change.consume()
                    if (delta == Offset.Zero) continue
                    if (!dragStarted) {
                        accumulatedDelta += delta
                        if (accumulatedDelta.getDistance() < slopPx) continue
                        dragStarted = true
                        onDragStart(down.position)
                        onDrag(change, accumulatedDelta)
                    } else {
                        onDrag(change, delta)
                    }
                }
            } finally {
                if (dragStarted) {
                    if (dragCompleted) onDragEnd() else onDragCancel()
                }
            }
        }
    }
}

// ═══ Queue Panel Content ═══
@Composable
internal fun TabletQueuePanelContentBody(
    displayedQueue: List<Song>,
    currentSongIndex: Int,
    queueSource: String,
    borderless: Boolean,
    isCompactRows: Boolean,
    isActive: Boolean,
    isPlaying: Boolean,
    isQueueDragging: Boolean,
    animationsEnabled: Boolean,
    isUiForeground: Boolean,
    fadeVerticalEdges: Boolean,
    listTopPadding: Dp,
    listBottomPadding: Dp,
    rowPrimaryInk: Color,
    rowSecondaryInk: Color,
    rowAccentInk: Color,
    currentRowBg: Color,
    draggingRowBg: Color,
    panelBorder: Color,
    edgeFadeTopColor: Color?,
    edgeFadeBottomColor: Color?,
    queueListState: LazyListState,
    reorderableLazyListState: ReorderableLazyListState,
    listRefreshAlpha: Animatable<Float, AnimationVector1D>,
    haptic: HapticFeedback,
    viewModel: MusicViewModel?,
    onShowCreatePlaylistDialog: () -> Unit,
    onSetDraggingActive: (Boolean) -> Unit,
    commitPendingDrag: () -> Unit,
    onSelectSongFromQueue: (Song) -> Unit,
    onRemoveFromQueue: (Song) -> Unit,
) {
        Column(modifier = Modifier.fillMaxSize()) {
            TabletQueueSourceHeader(
                queueSource = queueSource,
                currentSongIndex = currentSongIndex,
                displayedQueueSize = displayedQueue.size,
                borderless = borderless,
                isCompactRows = isCompactRows,
                isActive = isActive,
                isUiForeground = isUiForeground,
                rowPrimaryInk = rowPrimaryInk,
                rowSecondaryInk = rowSecondaryInk,
                showAddPlaylistButton = (viewModel != null) && displayedQueue.isNotEmpty(),
                onShowCreatePlaylistDialog = onShowCreatePlaylistDialog,
            )
            if (!borderless) {
                HorizontalDivider(color = panelBorder.copy(alpha = 0.7f))
            }

            val isQueueFastScrolling = rememberIsFastScrolling(queueListState)
            val thumbSize = if (isCompactRows) 38.dp else 44.dp
            val onDragHaptic = remember(haptic) {
                { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
            }
            val queueEdgeFadeHeight = if (isCompactRows) QUEUE_COMPACT_EDGE_FADE_HEIGHT else QUEUE_REGULAR_EDGE_FADE_HEIGHT
            val fallbackKeyCache = remember { IdentityHashMap<Song, String>() }
            val stableKeys = remember(displayedQueue) {
                val seenKeys = HashSet<Any>(displayedQueue.size)
                val seenCounts = HashMap<Long, Int>(displayedQueue.size)
                val retainedSongs = IdentityHashMap<Song, String>(displayedQueue.size)
                val keys = List<Any>(displayedQueue.size) { index ->
                    val s = displayedQueue[index]
                    if ((s.instanceId > 0L) && seenKeys.add(s.instanceId)) {
                        s.instanceId
                    } else {
                        val existing = fallbackKeyCache[s]
                        if ((existing != null) && seenKeys.add(existing)) {
                            retainedSongs[s] = existing
                            existing
                        } else {
                            var occ = seenCounts[s.id] ?: 0
                            var candidate = "${s.id}_occ$occ"
                            while (!seenKeys.add(candidate)) {
                                occ++
                                candidate = "${s.id}_occ$occ"
                            }
                            seenCounts[s.id] = occ + 1
                            retainedSongs[s] = candidate
                            candidate
                        }
                    }
                }
                fallbackKeyCache.clear()
                fallbackKeyCache.putAll(retainedSongs)
                keys
            }
            CompositionLocalProvider(LocalFastScrollingState provides isQueueFastScrolling) {
                LazyListArtPrefetchEffect(
                    listState = queueListState,
                    itemCount = displayedQueue.size,
                    bucket = ArtResolutionBucket.THUMBNAIL,
                    isActive = isActive && !isQueueDragging,
                    aheadCount = 14,
                    behindCount = 6,
                    stepThreshold = 4,
                    requestAtIndex = { idx -> displayedQueue.getOrNull(idx)?.toAlbumArtRequest() },
                )
                LazyColumn(
                    state = queueListState,
                    userScrollEnabled = !isQueueDragging,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .graphicsLayer { alpha = listRefreshAlpha.value }
                        .then(
                            if (fadeVerticalEdges) {
                                Modifier.fadingVerticalEdges(
                                    topOverlayColor = edgeFadeTopColor,
                                    bottomOverlayColor = edgeFadeBottomColor,
                                    maxFadeHeight = queueEdgeFadeHeight,
                                    maxFadeFraction = QUEUE_EDGE_FADE_FRACTION,
                                    showTopFadeProvider = { queueListState.canScrollBackward },
                                    showBottomFadeProvider = { queueListState.canScrollForward },
                                )
                            } else {
                                Modifier
                            },
                        ),
                    contentPadding = PaddingValues(
                        start = if (borderless) 8.dp else if (isCompactRows) 8.dp else 12.dp,
                        end = if (borderless) 8.dp else if (isCompactRows) 8.dp else 12.dp,
                        top = listTopPadding,
                        bottom = listBottomPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(if (isCompactRows) 3.dp else 5.dp),
                ) {
                    items(
                        count = displayedQueue.size,
                        key = { index -> stableKeys[index] },
                        contentType = { "tablet_queue_song" },
                    ) { index ->
                        val queueSong = displayedQueue[index]
                        val songKey: Any = stableKeys[index]
                        val isCurrent = index == currentSongIndex

                        ReorderableItem(
                            state = reorderableLazyListState,
                            key = songKey,
                            animateItemModifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                        ) { isDragging ->
                            val rowBg = when {
                                isDragging -> draggingRowBg
                                isCurrent -> currentRowBg
                                else -> Color.Transparent
                            }
                            val titleColor = if (isCurrent) rowAccentInk else rowPrimaryInk
                            val dragScaleState = animateFloatAsState(
                                targetValue = if (isDragging) 1.025f else 1f,
                                animationSpec = M3Motion.snappySpring(
                                    visibilityThreshold = 0.001f,
                                    enabled = animationsEnabled,
                                ),
                                label = "QueueDragScale",
                            )
                            val onRowClick = remember(onSelectSongFromQueue, queueSong) {
                                { onSelectSongFromQueue(queueSong) }
                            }
                            val onRemoveClick = remember(onRemoveFromQueue, queueSong) {
                                { onRemoveFromQueue(queueSong) }
                            }
                            val artistDisplay = localizedArtistName(queueSong.artist)
                            val subtitleText = remember(artistDisplay, queueSong.formattedDuration) {
                                "$artistDisplay • ${queueSong.formattedDuration}"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        val scale = dragScaleState.value
                                        scaleX = scale
                                        scaleY = scale
                                        shape = QUEUE_ROW_SHAPE
                                        clip = isDragging
                                    }
                                    .then(
                                        if (isDragging) {
                                            Modifier.border(
                                                width = 1.5.dp,
                                                color = rowAccentInk,
                                                shape = QUEUE_ROW_SHAPE,
                                            )
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .drawBehind {
                                        if (rowBg.alpha > 0f) {
                                            val r = 12.dp.toPx()
                                            drawRoundRect(
                                                color = rowBg,
                                                cornerRadius = CornerRadius(r, r),
                                            )
                                        }
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable(onClick = onRowClick)
                                        .padding(
                                            start = if (isCompactRows) 8.dp else 10.dp,
                                            top = if (isCompactRows) 5.dp else 8.dp,
                                            bottom = if (isCompactRows) 5.dp else 8.dp,
                                            end = 4.dp,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(thumbSize)
                                            .clip(QUEUE_THUMB_SHAPE),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        AlbumArtImage(
                                            song = queueSong,
                                            bucket = ArtResolutionBucket.THUMBNAIL,
                                            shape = RectangleShape,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                        if (isCurrent) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(Color.Black.copy(alpha = 0.44f)),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                QueueEqualizerIndicator(
                                                    isPlaying = isPlaying && isActive,
                                                    barColor = Color.White,
                                                    modifier = Modifier.size(if (isCompactRows) 16.dp else 18.dp),
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = queueSong.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                            color = titleColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = subtitleText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = rowSecondaryInk,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = onRemoveClick,
                                    modifier = Modifier.size(34.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = stringResource(R.string.cd_remove_from_queue),
                                        tint = rowSecondaryInk.copy(alpha = 0.85f),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .size(width = 48.dp, height = if (isCompactRows) 48.dp else 60.dp)
                                        .draggableHandle(
                                            dragGestureDetector = QUEUE_HANDLE_DRAG_DETECTOR,
                                            onDragStarted = {
                                                onSetDraggingActive(true)
                                                onDragHaptic()
                                            },
                                            onDragStopped = {
                                                onSetDraggingActive(false)
                                                commitPendingDrag()
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DragHandle,
                                        contentDescription = stringResource(R.string.cd_drag_reorder),
                                        tint = if (isDragging || isCurrent) rowAccentInk else rowSecondaryInk.copy(alpha = 0.85f),
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

}
