/** LazyArtPrefetch — Viewport-aware artwork prefetcher for lazy lists and grids. */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged

import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.AlbumArtRequest
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket

import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.LocalUiRenderCapabilities

// ═══ Constants ═══
internal const val DEFAULT_LIST_PREFETCH_AHEAD = 14
internal const val DEFAULT_LIST_PREFETCH_BEHIND = 5
internal const val DEFAULT_LIST_PREFETCH_STEP = 4
internal const val DEFAULT_GRID_PREFETCH_AHEAD = 18
internal const val DEFAULT_GRID_PREFETCH_BEHIND = 6
internal const val DEFAULT_GRID_PREFETCH_STEP = 6
internal const val DEFAULT_PREFETCH_MAX_REMOTE = 4

// ═══ Types & Pure Helpers ═══
internal class ViewportPrefetchState {
    var prevFirstVisible: Int = 0
    var lastDispatchedAnchor: Int = -1
    var scrollingForward: Boolean = true
    var wasFastScrolling: Boolean = false
}

internal fun computePrefetchIndices(
    firstVisibleLayoutIdx: Int,
    lastVisibleLayoutIdx: Int,
    itemIndexOffset: Int,
    itemCount: Int,
    aheadCount: Int,
    behindCount: Int,
    scrollingForward: Boolean,
): List<Int> {
    if (itemCount <= 0) return emptyList()
    val rawFirstData = firstVisibleLayoutIdx - itemIndexOffset
    val rawLastData = lastVisibleLayoutIdx - itemIndexOffset
    if (rawLastData < -aheadCount || rawFirstData >= itemCount + aheadCount) {
        return emptyList()
    }

    val firstVisibleData = rawFirstData.coerceIn(0, itemCount - 1)
    val lastVisibleData = rawLastData.coerceIn(firstVisibleData, itemCount - 1)
    val rangeStart: Int
    val rangeEnd: Int
    if (scrollingForward) {
        rangeStart = (firstVisibleData - behindCount).coerceAtLeast(0)
        rangeEnd = (lastVisibleData + aheadCount).coerceAtMost(itemCount - 1)
    } else {
        rangeStart = (firstVisibleData - aheadCount).coerceAtLeast(0)
        rangeEnd = (lastVisibleData + behindCount).coerceAtMost(itemCount - 1)
    }
    if (rangeStart > rangeEnd) return emptyList()

    val ordered = ArrayList<Int>((rangeEnd - rangeStart) + 1)
    if (scrollingForward) {
        for (i in firstVisibleData..lastVisibleData) ordered.add(i)
        for (i in (lastVisibleData + 1)..rangeEnd) ordered.add(i)
        for (i in (firstVisibleData - 1) downTo rangeStart) ordered.add(i)
    } else {
        for (i in lastVisibleData downTo firstVisibleData) ordered.add(i)
        for (i in (firstVisibleData - 1) downTo rangeStart) ordered.add(i)
        for (i in (lastVisibleData + 1)..rangeEnd) ordered.add(i)
    }
    return ordered
}

internal fun shouldDispatchPrefetchBatch(
    state: ViewportPrefetchState,
    firstVisible: Int,
    isFastScrolling: Boolean,
    stepThreshold: Int,
): Boolean {
    val prevForward = state.scrollingForward
    val nextForward = when {
        firstVisible > state.prevFirstVisible -> true
        firstVisible < state.prevFirstVisible -> false
        else -> prevForward
    }
    state.prevFirstVisible = firstVisible
    state.scrollingForward = nextForward

    val isInitial = state.lastDispatchedAnchor < 0
    val directionChanged = !isInitial && (nextForward != prevForward)
    val settledFromFling = state.wasFastScrolling && !isFastScrolling
    val movedEnough = abs(firstVisible - state.lastDispatchedAnchor) >= stepThreshold.coerceAtLeast(1)
    if (!isInitial && !directionChanged && !settledFromFling && !movedEnough) {
        state.wasFastScrolling = isFastScrolling
        return false
    }
    state.lastDispatchedAnchor = firstVisible
    state.wasFastScrolling = isFastScrolling
    return true
}

// ═══ Public Composables ═══

/**
 * Prefetches [bucket] artwork ahead of the current [LazyListState] viewport using [AlbumArtManager].
 */
@Composable
fun LazyListArtPrefetchEffect(
    listState: LazyListState,
    itemCount: Int,
    bucket: ArtResolutionBucket,
    requestAtIndex: (Int) -> AlbumArtRequest?,
    isActive: Boolean = true,
    aheadCount: Int = DEFAULT_LIST_PREFETCH_AHEAD,
    behindCount: Int = DEFAULT_LIST_PREFETCH_BEHIND,
    stepThreshold: Int = DEFAULT_LIST_PREFETCH_STEP,
    maxRemotePreloads: Int = DEFAULT_PREFETCH_MAX_REMOTE,
    itemIndexOffset: Int = 0,
) {
    val isLowRam = LocalUiRenderCapabilities.current.isLowRamDevice
    val scaledAhead = if (isLowRam) (aheadCount / 2).coerceAtLeast(4) else aheadCount
    val scaledBehind = if (isLowRam) (behindCount / 2).coerceAtLeast(2) else behindCount
    val scaledStep = if (isLowRam) (stepThreshold / 2).coerceAtLeast(2) else stepThreshold

    LazyViewportArtPrefetchHost(
        scrollKey = listState,
        itemCount = itemCount,
        bucket = bucket,
        requestAtIndex = requestAtIndex,
        isActive = isActive,
        aheadCount = scaledAhead,
        behindCount = scaledBehind,
        stepThreshold = scaledStep,
        maxRemotePreloads = maxRemotePreloads,
        itemIndexOffset = itemIndexOffset,
        visibleRangeProvider = {
            val visible = listState.layoutInfo.visibleItemsInfo
            val firstIdx = if (visible.isNotEmpty()) visible.first().index else listState.firstVisibleItemIndex
            val lastIdx = if (visible.isNotEmpty()) visible.last().index else firstIdx
            firstIdx to lastIdx
        },
    )
}

/**
 * Prefetches [bucket] artwork ahead of the current [LazyGridState] viewport using [AlbumArtManager].
 */
@Composable
fun LazyGridArtPrefetchEffect(
    gridState: LazyGridState,
    itemCount: Int,
    bucket: ArtResolutionBucket,
    requestAtIndex: (Int) -> AlbumArtRequest?,
    isActive: Boolean = true,
    aheadCount: Int = DEFAULT_GRID_PREFETCH_AHEAD,
    behindCount: Int = DEFAULT_GRID_PREFETCH_BEHIND,
    stepThreshold: Int = DEFAULT_GRID_PREFETCH_STEP,
    maxRemotePreloads: Int = DEFAULT_PREFETCH_MAX_REMOTE,
    itemIndexOffset: Int = 0,
) {
    val isLowRam = LocalUiRenderCapabilities.current.isLowRamDevice
    val scaledAhead = if (isLowRam) (aheadCount / 2).coerceAtLeast(6) else aheadCount
    val scaledBehind = if (isLowRam) (behindCount / 2).coerceAtLeast(2) else behindCount
    val scaledStep = if (isLowRam) (stepThreshold / 2).coerceAtLeast(3) else stepThreshold

    LazyViewportArtPrefetchHost(
        scrollKey = gridState,
        itemCount = itemCount,
        bucket = bucket,
        requestAtIndex = requestAtIndex,
        isActive = isActive,
        aheadCount = scaledAhead,
        behindCount = scaledBehind,
        stepThreshold = scaledStep,
        maxRemotePreloads = maxRemotePreloads,
        itemIndexOffset = itemIndexOffset,
        visibleRangeProvider = {
            val visible = gridState.layoutInfo.visibleItemsInfo
            val firstIdx = if (visible.isNotEmpty()) visible.first().index else gridState.firstVisibleItemIndex
            val lastIdx = if (visible.isNotEmpty()) visible.last().index else firstIdx
            firstIdx to lastIdx
        },
    )
}

// ═══ Private Helpers ═══
@Composable
private fun LazyViewportArtPrefetchHost(
    scrollKey: Any,
    itemCount: Int,
    bucket: ArtResolutionBucket,
    requestAtIndex: (Int) -> AlbumArtRequest?,
    isActive: Boolean,
    aheadCount: Int,
    behindCount: Int,
    stepThreshold: Int,
    maxRemotePreloads: Int,
    itemIndexOffset: Int,
    visibleRangeProvider: () -> Pair<Int, Int>,
) {
    val providedManager = LocalAlbumArtManager.current
    val artManager = providedManager ?: run {
        val context = LocalContext.current
        remember(context) { AlbumArtManager.getInstance(context) }
    }
    val cacheVersion = LocalAlbumArtCacheVersion.current?.value
        ?: artManager.cacheVersion.collectAsStateWithLifecycle().value
    val fastScrollingState = LocalFastScrollingState.current
    val isScreenVisible = LocalScreenVisible.current
    val latestRequestAtIndex by rememberUpdatedState(requestAtIndex)
    val latestVisibleRangeProvider by rememberUpdatedState(visibleRangeProvider)

    LaunchedEffect(
        scrollKey,
        itemCount,
        bucket,
        isActive,
        isScreenVisible,
        cacheVersion,
        itemIndexOffset,
    ) {
        if (!isActive || !isScreenVisible || itemCount <= 0) return@LaunchedEffect
        val tracker = ViewportPrefetchState()
        var activePreloadJob: Job? = null
        try {
            snapshotFlow {
                val (firstIdx, lastIdx) = latestVisibleRangeProvider()
                Triple(firstIdx, lastIdx, fastScrollingState.value)
            }
                .distinctUntilChanged()
                .collect { (firstVisible, lastVisible, isFastScrolling) ->
                    if (!shouldDispatchPrefetchBatch(tracker, firstVisible, isFastScrolling, stepThreshold)) {
                        return@collect
                    }
                    val orderedIndices = computePrefetchIndices(
                        firstVisibleLayoutIdx = firstVisible,
                        lastVisibleLayoutIdx = lastVisible,
                        itemIndexOffset = itemIndexOffset,
                        itemCount = itemCount,
                        aheadCount = aheadCount,
                        behindCount = behindCount,
                        scrollingForward = tracker.scrollingForward,
                    )
                    if (orderedIndices.isEmpty()) return@collect
                    val requests = ArrayList<AlbumArtRequest>(orderedIndices.size)
                    for (idx in orderedIndices) {
                        latestRequestAtIndex(idx)?.let(requests::add)
                    }
                    if (requests.isEmpty()) return@collect
                    val nextJob = artManager.preloadWindow(
                        requests = requests,
                        bucket = bucket,
                        l2Only = isFastScrolling,
                        maxRemotePreloads = maxRemotePreloads,
                    )
                    if (nextJob != null) {
                        activePreloadJob?.cancel()
                        activePreloadJob = nextJob
                    }
                }
        } finally {
            activePreloadJob?.cancel()
        }
    }
}
