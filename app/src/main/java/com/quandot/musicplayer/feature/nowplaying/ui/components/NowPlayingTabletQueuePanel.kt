/**
 * NowPlayingTabletQueuePanel — Inline drag-reorderable queue panel used in tablet split layouts.
 *
 * @remarks
 * Renders drag-to-reorder queue item rows, swipe-to-remove gestures, active-track auto-scroll centering,
 * and quick save-as-playlist dialog triggers.
 *
 * @see TabletLandscapeNowPlaying
 * @see TabletPortraitNowPlaying
 * @see QueueEqualizerIndicator
 */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.common.localizedQueueSource
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.core.designsystem.components.QueueEqualizerIndicator
import com.quandot.musicplayer.core.designsystem.components.rememberIsFastScrolling
import com.quandot.musicplayer.core.designsystem.components.SyncDialogSystemBars
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.feature.nowplaying.ui.TABLET_MARQUEE_INITIAL_DELAY_MS
import com.quandot.musicplayer.feature.nowplaying.ui.TABLET_MARQUEE_REPEAT_DELAY_MS
import com.quandot.musicplayer.feature.nowplaying.ui.TabletLandscapeNowPlaying
import com.quandot.musicplayer.feature.nowplaying.ui.TabletPortraitNowPlaying
import com.quandot.musicplayer.core.designsystem.components.MarqueeFadingText
import com.quandot.musicplayer.core.designsystem.components.lyrics.fadingVerticalEdges

// ═══ Layout Shapes & Panel Composable ═══
private val QUEUE_ROW_SHAPE = RoundedCornerShape(12.dp)
private val QUEUE_THUMB_SHAPE = RoundedCornerShape(8.dp)
private val QUEUE_PANEL_COMPACT_SHAPE = RoundedCornerShape(20.dp)
private val QUEUE_PANEL_REGULAR_SHAPE = RoundedCornerShape(24.dp)
private val QUEUE_COMPACT_EDGE_FADE_HEIGHT = 18.dp
private val QUEUE_REGULAR_EDGE_FADE_HEIGHT = 24.dp
private const val QUEUE_EDGE_FADE_FRACTION = 0.12f

/**
 * Inline drag-reorderable queue panel used across Landscape (framed right column) and
 * Portrait (borderless center swap slot replacing the album cover just like Lyrics).
 */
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
) {
    val currentQueueIdx = viewModel?.currentQueueIndex?.collectWhenActive(isActive)?.value ?: 0
    val isUiForeground = LocalIsUiForeground.current.value
    val motionConfigState = LocalMotionConfig.current
    val animationsEnabled = motionConfigState.value.animationsEnabled
    val currentSongIndex = remember(queue, song, currentQueueIdx) {
        if ((currentQueueIdx in queue.indices) &&
            ((queue[currentQueueIdx].id == song.id) ||
                ((song.instanceId > 0L) && (queue[currentQueueIdx].instanceId == song.instanceId)))
        ) {
            currentQueueIdx
        } else {
            var found = -1
            if (song.instanceId > 0L) {
                for (i in queue.indices) {
                    if (queue[i].instanceId == song.instanceId) {
                        found = i
                        break
                    }
                }
            } else {
                for (i in queue.indices) {
                    if (queue[i].id == song.id) {
                        found = i
                        break
                    }
                }
            }
            found
        }
    }

    val queueListState = rememberLazyListState(
        initialFirstVisibleItemIndex = currentSongIndex.coerceAtLeast(0),
    )
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val resources = context.applicationContext.resources
    var showCreatePlaylistFromQueueDialog by remember { mutableStateOf(value = false) }

    val reorderableLazyListState = rememberReorderableLazyListState(queueListState) { from, to ->
        onReorderQueue(from.index, to.index)
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    LaunchedEffect(isActive) {
        if (isActive && (currentSongIndex in queue.indices)) {
            val layoutInfo = queueListState.layoutInfo
            if (layoutInfo.visibleItemsInfo.isEmpty()) return@LaunchedEffect
            val viewportTop = layoutInfo.viewportStartOffset
            val viewportBottom = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
            val activeItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == currentSongIndex }
            val isFullyVisible = (activeItem != null) &&
                (activeItem.offset >= viewportTop) &&
                ((activeItem.offset + activeItem.size) <= viewportBottom)
            if (!isFullyVisible) {
                queueListState.scrollToItem(currentSongIndex, 0)
            }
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

        if (!trackChanged || !isActive || (currentSongIndex !in queue.indices)) return@LaunchedEffect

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

        val wasOldIndexVisible = (oldIndex in queue.indices) && visibleItems.any { it.index == oldIndex }
        val isAdjacentStep = (oldIndex >= 0) && (abs(currentSongIndex - oldIndex) == 1)

        if (wasOldIndexVisible && isAdjacentStep) {
            if (currentSongIndex > oldIndex) {
                // Stepped forward past the bottom edge: scroll smoothly just enough to reveal the row
                val scrollDelta = if (targetItem != null) {
                    ((targetItem.offset + targetItem.size) - viewportBottom).coerceAtLeast(0)
                } else {
                    val lastItem = visibleItems.last()
                    val overflowPastBottom = ((lastItem.offset + lastItem.size) - viewportBottom).coerceAtLeast(0)
                    overflowPastBottom + lastItem.size + layoutInfo.mainAxisItemSpacing
                }
                if (scrollDelta > 0) {
                    if (motionConfigState.value.animationsEnabled) {
                        queueListState.animateScrollBy(
                            value = scrollDelta.toFloat(),
                            animationSpec = M3Motion.spatialSpring(
                                stiffness = Spring.StiffnessMediumLow,
                                visibilityThreshold = 1f,
                            ),
                        )
                    } else {
                        queueListState.scrollToItem(currentSongIndex, 0)
                    }
                }
            } else {
                // Stepped backward past the top edge: reveal smoothly at top
                if (motionConfigState.value.animationsEnabled) {
                    queueListState.animateScrollToItem(currentSongIndex, 0)
                } else {
                    queueListState.scrollToItem(currentSongIndex, 0)
                }
            }
        } else {
            // User scrolled elsewhere or jumped tracks: bring the newly playing track to the top
            if (motionConfigState.value.animationsEnabled && (abs(currentSongIndex - queueListState.firstVisibleItemIndex) <= 12)) {
                queueListState.animateScrollToItem(currentSongIndex, 0)
            } else {
                queueListState.scrollToItem(currentSongIndex, 0)
            }
        }
    }

    var prevShuffleState by remember { mutableStateOf(isShuffle) }
    LaunchedEffect(isShuffle) {
        if (prevShuffleState != isShuffle) {
            prevShuffleState = isShuffle
            if (isActive && (currentSongIndex in queue.indices)) {
                queueListState.scrollToItem(currentSongIndex, 0)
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
    val currentRowBg = when {
        isModernStyle || useFramedModernSurface -> {
            palette.primaryContentColor.copy(alpha = if (isLightPanelSurface) 0.12f else 0.16f)
        }
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    }
    val draggingRowBg = when {
        isModernStyle || useFramedModernSurface -> {
            palette.primaryContentColor.copy(alpha = if (isLightPanelSurface) 0.18f else 0.24f)
        }
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    }
    val rowPrimaryInk = if (isModernStyle) palette.primaryContentColor else MaterialTheme.colorScheme.onSurface
    val rowSecondaryInk = if (isModernStyle) palette.secondaryContentColor else MaterialTheme.colorScheme.onSurfaceVariant
    val rowAccentInk = if (isModernStyle) palette.accentColor else MaterialTheme.colorScheme.primary

    val queueContent: @Composable () -> Unit = {
        Column(modifier = Modifier.fillMaxSize()) {
            // Queue Source Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = when {
                            borderless && isCompactRows -> 16.dp
                            borderless -> 18.dp
                            isCompactRows -> 14.dp
                            else -> 20.dp
                        },
                        end = when {
                            borderless && isCompactRows -> 16.dp
                            borderless -> 18.dp
                            isCompactRows -> 14.dp
                            else -> 20.dp
                        },
                        top = when {
                            borderless && isCompactRows -> 4.dp
                            borderless -> 8.dp
                            isCompactRows -> 8.dp
                            else -> 14.dp
                        },
                        bottom = when {
                            borderless && isCompactRows -> 2.dp
                            borderless -> 4.dp
                            isCompactRows -> 8.dp
                            else -> 14.dp
                        },
                    ),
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
                        text = pluralStringResource(
                            R.plurals.queue_header,
                            queue.size,
                            localizedQueueSource(queueSource),
                            queue.size,
                        ),
                        style = if (isCompactRows) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = rowPrimaryInk,
                        marqueeIterations = if (isActive && isUiForeground && isPlaying) Int.MAX_VALUE else 0,
                        repeatDelayMillis = TABLET_MARQUEE_REPEAT_DELAY_MS,
                        initialDelayMillis = TABLET_MARQUEE_INITIAL_DELAY_MS,
                        edgeFadeWidth = 12.dp,
                        fadeOverlayColor = null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if ((viewModel != null) && queue.isNotEmpty()) {
                    IconButton(
                        onClick = { showCreatePlaylistFromQueueDialog = true },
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

            if (!borderless) {
                HorizontalDivider(color = panelBorder.copy(alpha = 0.7f))
            }

            // Drag-Reorderable Inline Queue List
            val isQueueFastScrolling = rememberIsFastScrolling(queueListState)
            val thumbSize = if (isCompactRows) 38.dp else 44.dp
            val onDragHaptic = remember(haptic) {
                { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
            }
            val queueEdgeFadeHeight = if (isCompactRows) QUEUE_COMPACT_EDGE_FADE_HEIGHT else QUEUE_REGULAR_EDGE_FADE_HEIGHT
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
            CompositionLocalProvider(LocalFastScrollingState provides isQueueFastScrolling) {
                val queueItemKeys = remember(queue) {
                    val seen = HashSet<Any>(queue.size)
                    ArrayList<Any>(queue.size).apply {
                        for (idx in queue.indices) {
                            val instId = queue[idx].instanceId
                            val base: Any = if (instId > 0L) instId else "${queue[idx].id}_$idx"
                            add(if (seen.add(base)) base else "${base}_dup_$idx")
                        }
                    }
                }
                LazyColumn(
                    state = queueListState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(
                            if (fadeVerticalEdges) {
                                Modifier.fadingVerticalEdges(
                                    topOverlayColor = edgeFadeTopColor,
                                    bottomOverlayColor = edgeFadeBottomColor,
                                    maxFadeHeight = queueEdgeFadeHeight,
                                    maxFadeFraction = QUEUE_EDGE_FADE_FRACTION,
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
                        count = queue.size,
                        key = { index -> queueItemKeys[index] },
                        contentType = { "tablet_queue_song" },
                    ) { index ->
                        val queueSong = queue[index]
                        val songKey = queueItemKeys[index]
                        val isCurrent = index == currentSongIndex

                        ReorderableItem(
                            state = reorderableLazyListState,
                            key = songKey,
                        ) { isDragging ->
                            val rowBg = when {
                                isDragging -> draggingRowBg
                                isCurrent -> currentRowBg
                                else -> Color.Transparent
                            }
                            val titleColor = if (isCurrent) rowAccentInk else rowPrimaryInk
                            var hasDragged by remember { mutableStateOf(value = false) }
                            if (isDragging) hasDragged = true
                            val dragScale = if (hasDragged) {
                                remember { Animatable(1f) }.also { anim ->
                                    LaunchedEffect(isDragging) {
                                        val target = if (isDragging) 1.025f else 1f
                                        if (anim.targetValue != target) {
                                            if (animationsEnabled) {
                                                anim.animateTo(
                                                    targetValue = target,
                                                    animationSpec = M3Motion.snappySpring(visibilityThreshold = 0.001f),
                                                )
                                            } else {
                                                anim.snapTo(target)
                                            }
                                        }
                                    }
                                }.value
                            } else {
                                1f
                            }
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
                                    // Consolidate drag scale and row corner clip into one RenderNode
                                    .graphicsLayer {
                                        scaleX = dragScale
                                        scaleY = dragScale
                                        shape = QUEUE_ROW_SHAPE
                                        clip = true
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
                                            drawRect(color = rowBg)
                                        }
                                    }
                                    .clickable(onClick = onRowClick)
                                    .padding(
                                        horizontal = if (isCompactRows) 8.dp else 10.dp,
                                        vertical = if (isCompactRows) 5.dp else 8.dp,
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
                                        icon = Icons.Default.MusicNote,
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

                                Spacer(modifier = Modifier.width(4.dp))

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

                                IconButton(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .draggableHandle(
                                            onDragStarted = { onDragHaptic() },
                                        ) { onDragHaptic() },
                                    onClick = {},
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

    if (borderless) {
        Box(modifier = modifier) {
            queueContent()
        }
    } else {
        Surface(
            shape = if (isCompactRows) QUEUE_PANEL_COMPACT_SHAPE else QUEUE_PANEL_REGULAR_SHAPE,
            color = panelBg,
            border = BorderStroke(1.dp, panelBorder),
            modifier = modifier,
        ) {
            queueContent()
        }
    }

    if (showCreatePlaylistFromQueueDialog && (viewModel != null)) {
        var playlistName by remember { mutableStateOf("") }
        var isCreatingPlaylist by remember { mutableStateOf(value = false) }
        AlertDialog(
            onDismissRequest = { showCreatePlaylistFromQueueDialog = false },
            modifier = Modifier.appDialogWidth(),
            properties = APP_DIALOG_PROPERTIES,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(28.dp),
            title = {
                SyncDialogSystemBars()
                Text(
                    text = stringResource(R.string.dialog_create_playlist_title),
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                OutlinedTextField(
                    value = playlistName,
                    onValueChange = { playlistName = it },
                    label = { Text(stringResource(R.string.dialog_playlist_name_label)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = playlistName.isNotBlank() && !isCreatingPlaylist,
                    onClick = {
                        val trimmed = playlistName.trim()
                        if (trimmed.isNotEmpty() && !isCreatingPlaylist) {
                            isCreatingPlaylist = true
                            viewModel.createPlaylistWithSongs(trimmed, queue) {
                                Toast.makeText(
                                    context,
                                    resources.getString(R.string.toast_created_playlist, trimmed),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                            showCreatePlaylistFromQueueDialog = false
                        }
                    },
                ) {
                    Text(stringResource(R.string.action_create))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreatePlaylistFromQueueDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}
