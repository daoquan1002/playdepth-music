/** FastScrollerEngine — Pixel-proportional scroll fraction and jump math for FastScrollers. */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import kotlin.math.roundToInt

// ═══ Scroll Math Constants ═══
internal const val HEADER_SAMPLE_LIMIT: Int = 6
internal const val MEDIAN_SAMPLE_CAPACITY: Int = 64
internal const val EDGE_START_THRESHOLD: Float = 0.002f
internal const val EDGE_END_THRESHOLD: Float = 0.998f

// ═══ Types & Metrics Cache ═══

/**
 * Plain non-snapshot cache shared between passive scroll fraction reads and scrub jumps
 * so `derivedStateOf` / `graphicsLayer` can update metrics without triggering Compose writes.
 */
internal class FastScrollerMetricsCache {
    val observedHeaderSizes: HashMap<Int, Int> = HashMap(HEADER_SAMPLE_LIMIT)
    var regularItemSize: Float = 0f
    val sampleScratch: IntArray = IntArray(MEDIAN_SAMPLE_CAPACITY)
}

internal data class ScrollTargetPosition(
    val index: Int,
    val offsetPx: Int,
)

internal data class FastScrollerTouchWindow(
    val topPx: Int,
    val heightPx: Int,
)

// ═══ Scroll Fraction Calculation ═══

/**
 * Computes the passive scroll fraction [0f..1f] for [listState] or [gridState].
 */
internal fun computePassiveFraction(
    listState: LazyListState?,
    gridState: LazyGridState?,
    metricsCache: FastScrollerMetricsCache = FastScrollerMetricsCache(),
): Float {
    if (listState != null) {
        val info = listState.layoutInfo
        val visible = info.visibleItemsInfo
        val totalItems = info.totalItemsCount
        val regularItemSize = recordListMetrics(visible, totalItems, metricsCache)

        if (!listState.canScrollBackward) return 0f
        if (!listState.canScrollForward) return 1f
        if (visible.isEmpty() || totalItems <= 1) return 0f

        val first = visible.first()
        val last = visible.last()
        return computeListPassiveFraction(
            firstIndex = first.index,
            firstOffset = first.offset,
            lastIndex = last.index,
            lastOffset = last.offset,
            lastSize = last.size,
            totalItemsCount = totalItems,
            mainAxisItemSpacing = info.mainAxisItemSpacing,
            afterContentPadding = info.afterContentPadding,
            viewportEndOffset = info.viewportEndOffset,
            regularItemSize = regularItemSize,
            observedHeaderSizes = metricsCache.observedHeaderSizes,
        )
    }

    if (gridState != null) {
        if (!gridState.canScrollBackward) return 0f
        if (!gridState.canScrollForward) return 1f
        val info = gridState.layoutInfo
        val visible = info.visibleItemsInfo
        if (visible.isEmpty() || info.totalItemsCount <= 1) return 0f

        val spacing = info.mainAxisItemSpacing
        val columns = ((visible.maxOfOrNull { it.column } ?: 0) + 1).coerceAtLeast(1)
        val totalRows = ((info.totalItemsCount + columns - 1) / columns).coerceAtLeast(1)

        val first = visible.first()
        val last = visible.last()
        val firstRow = if (first.row >= 0) first.row else first.index / columns
        val lastRow = if (last.row >= 0) last.row else last.index / columns
        val firstSpan = (first.size.height + spacing).coerceAtLeast(1).toFloat()
        val lastSpan = (last.size.height + spacing).coerceAtLeast(1).toFloat()

        val rowsAbove = firstRow + ((-first.offset.y).toFloat() / firstSpan).coerceIn(0f, 1f)
        val contentBottomEdge = info.viewportEndOffset - info.afterContentPadding
        val lastOverflow = ((last.offset.y + last.size.height) - contentBottomEdge).toFloat().coerceAtLeast(0f)
        val rowsBelow = (totalRows - 1 - lastRow).coerceAtLeast(0) +
            (lastOverflow / lastSpan).coerceAtLeast(0f)

        val totalScrollable = (rowsAbove + rowsBelow).coerceAtLeast(0.001f)
        return (rowsAbove / totalScrollable).coerceIn(0f, 1f)
    }

    return 0f
}

internal fun computeListPassiveFraction(
    firstIndex: Int,
    firstOffset: Int,
    lastIndex: Int,
    lastOffset: Int,
    lastSize: Int,
    totalItemsCount: Int,
    mainAxisItemSpacing: Int,
    afterContentPadding: Int,
    viewportEndOffset: Int,
    regularItemSize: Float,
    observedHeaderSizes: Map<Int, Int>,
): Float {
    if (totalItemsCount <= 1) return 0f
    val regularSpan = (regularItemSize + mainAxisItemSpacing).coerceAtLeast(1f)
    val firstStartPx = estimateOffsetForIndex(
        index = firstIndex,
        spacing = mainAxisItemSpacing,
        regularItemSize = regularItemSize,
        regularSpan = regularSpan,
        observedHeaderSizes = observedHeaderSizes,
    )
    val scrolledPx = (firstStartPx - firstOffset.toFloat()).coerceAtLeast(0f)

    val contentBottomEdge = viewportEndOffset - afterContentPadding
    val rawLastOverflow = ((lastOffset + lastSize) - contentBottomEdge).toFloat()
    val lastOverflowPx = if (lastIndex >= totalItemsCount - 1) rawLastOverflow.coerceAtLeast(0f) else rawLastOverflow
    val itemsAfterLastPx = estimateRemainingAfterIndex(
        lastIndex = lastIndex,
        totalItems = totalItemsCount,
        spacing = mainAxisItemSpacing,
        regularItemSize = regularItemSize,
        regularSpan = regularSpan,
        observedHeaderSizes = observedHeaderSizes,
    )
    val remainingPx = (lastOverflowPx + itemsAfterLastPx).coerceAtLeast(0f)
    val totalScrollablePx = (scrolledPx + remainingPx).coerceAtLeast(1f)
    return (scrolledPx / totalScrollablePx).coerceIn(0f, 1f)
}

// ═══ Scroll To Fraction Engine ═══

/**
 * Scrolls [listState] or [gridState] to the specified scroll [fraction] [0f..1f].
 */
internal suspend fun scrollToFraction(
    fraction: Float,
    listState: LazyListState?,
    gridState: LazyGridState?,
    metricsCache: FastScrollerMetricsCache = FastScrollerMetricsCache(),
) {
    val clamped = fraction.coerceIn(0f, 1f)

    if (listState != null) {
        val info = listState.layoutInfo
        val totalItems = info.totalItemsCount
        if (totalItems <= 0) return

        if (clamped <= EDGE_START_THRESHOLD) {
            listState.scrollToItem(0, 0)
            return
        }
        if (clamped >= EDGE_END_THRESHOLD) {
            listState.scrollToItem(totalItems - 1, 0)
            val pushPx = (info.viewportSize.height.coerceAtLeast(1) + info.afterContentPadding).toFloat() * 2f
            listState.scrollBy(pushPx)
            return
        }

        val regularItemSize = recordListMetrics(info.visibleItemsInfo, totalItems, metricsCache)
        val viewportHeightPx = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1).toFloat()
        val target = computeListTargetPosition(
            fraction = clamped,
            totalItemsCount = totalItems,
            mainAxisItemSpacing = info.mainAxisItemSpacing,
            beforeContentPadding = info.beforeContentPadding,
            afterContentPadding = info.afterContentPadding,
            viewportHeightPx = viewportHeightPx,
            regularItemSize = regularItemSize,
            observedHeaderSizes = metricsCache.observedHeaderSizes,
        )
        listState.scrollToItem(target.index, target.offsetPx)
        return
    }

    if (gridState != null) {
        val info = gridState.layoutInfo
        val totalItems = info.totalItemsCount
        if (totalItems <= 0) return

        if (clamped <= EDGE_START_THRESHOLD) {
            gridState.scrollToItem(0, 0)
            return
        }
        if (clamped >= EDGE_END_THRESHOLD) {
            gridState.scrollToItem(totalItems - 1, 0)
            val pushPx = (info.viewportSize.height.coerceAtLeast(1) + info.afterContentPadding).toFloat() * 2f
            gridState.scrollBy(pushPx)
            return
        }

        val visible = info.visibleItemsInfo
        val columns = ((visible.maxOfOrNull { it.column } ?: 0) + 1).coerceAtLeast(1)
        val totalRows = ((totalItems + columns - 1) / columns).coerceAtLeast(1)
        val spacing = info.mainAxisItemSpacing
        val rowHeight = visible.firstOrNull { it.size.height > 0 }?.size?.height?.toFloat()
            ?: metricsCache.regularItemSize.takeIf { it > 0f }
            ?: 1f
        if (rowHeight > 0f) {
            metricsCache.regularItemSize = rowHeight
        }

        val rowSpan = (rowHeight + spacing).coerceAtLeast(1f)
        val totalContentPx = totalRows * rowSpan - spacing +
            info.beforeContentPadding + info.afterContentPadding
        val viewportHeightPx = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1).toFloat()
        val maxScrollPx = (totalContentPx - viewportHeightPx).coerceAtLeast(1f)
        val targetPx = clamped * maxScrollPx

        val targetRow = (targetPx / rowSpan).toInt().coerceIn(0, totalRows - 1)
        val offsetPx = (targetPx - targetRow * rowSpan).roundToInt().coerceAtLeast(0)
        val targetItemIndex = (targetRow * columns).coerceIn(0, totalItems - 1)
        gridState.scrollToItem(targetItemIndex, offsetPx)
    }
}

internal fun computeListTargetPosition(
    fraction: Float,
    totalItemsCount: Int,
    mainAxisItemSpacing: Int,
    beforeContentPadding: Int,
    afterContentPadding: Int,
    viewportHeightPx: Float,
    regularItemSize: Float,
    observedHeaderSizes: Map<Int, Int>,
): ScrollTargetPosition {
    if (totalItemsCount <= 0) return ScrollTargetPosition(0, 0)
    val clamped = fraction.coerceIn(0f, 1f)
    val regularSpan = (regularItemSize + mainAxisItemSpacing).coerceAtLeast(1f)
    val headerCount = minOf(HEADER_SAMPLE_LIMIT, totalItemsCount)
    var headerBlockPx = 0f
    for (i in 0 until headerCount) {
        val h = observedHeaderSizes[i]?.toFloat() ?: regularItemSize
        headerBlockPx += h + mainAxisItemSpacing
    }
    val remainingItems = (totalItemsCount - headerCount).coerceAtLeast(0)
    val totalContentPx = headerBlockPx + remainingItems * regularSpan - mainAxisItemSpacing +
        beforeContentPadding + afterContentPadding
    val maxScrollPx = (totalContentPx - viewportHeightPx).coerceAtLeast(1f)
    var targetPx = clamped * maxScrollPx

    for (i in 0 until headerCount) {
        val itemSpan = (observedHeaderSizes[i]?.toFloat() ?: regularItemSize) + mainAxisItemSpacing
        if (targetPx < itemSpan) {
            return ScrollTargetPosition(index = i, offsetPx = targetPx.roundToInt().coerceAtLeast(0))
        }
        targetPx -= itemSpan
    }

    val extraIdx = (targetPx / regularSpan).toInt()
    val targetIndex = (headerCount + extraIdx).coerceIn(0, totalItemsCount - 1)
    val offsetPx = (targetPx - extraIdx * regularSpan).roundToInt().coerceAtLeast(0)
    return ScrollTargetPosition(index = targetIndex, offsetPx = offsetPx)
}

/**
 * Computes the thumb-centered touch hit window inside a track of height [trackHeightPx].
 */
internal fun computeThumbTouchWindow(
    fraction: Float,
    trackHeightPx: Float,
    thumbHeightPx: Float,
    grabSlopPx: Float,
): FastScrollerTouchWindow {
    val safeTrackPx = trackHeightPx.coerceAtLeast(1f)
    val usableTrackPx = (safeTrackPx - thumbHeightPx).coerceAtLeast(0f)
    val clampedFraction = fraction.coerceIn(0f, 1f)
    val thumbTopPx = clampedFraction * usableTrackPx
    val desiredHeightPx = (thumbHeightPx + (grabSlopPx * 2f)).coerceAtMost(safeTrackPx)
    val maxTopPx = (safeTrackPx - desiredHeightPx).coerceAtLeast(0f)
    val topPx = (thumbTopPx - grabSlopPx).roundToInt().coerceIn(0, maxTopPx.roundToInt())
    return FastScrollerTouchWindow(
        topPx = topPx,
        heightPx = desiredHeightPx.roundToInt().coerceAtLeast(1),
    )
}

// ═══ Private Helpers ═══

private fun recordListMetrics(
    visible: List<LazyListItemInfo>,
    totalItems: Int,
    cache: FastScrollerMetricsCache,
): Float {
    for (i in visible.indices) {
        val item = visible[i]
        if (item.index in 0 until HEADER_SAMPLE_LIMIT && item.size > 0) {
            cache.observedHeaderSizes[item.index] = item.size
        }
    }

    val sampledRegularSize = computeMedianVisibleSize(visible, totalItems, cache.sampleScratch)
    if (sampledRegularSize != null && sampledRegularSize > 0f) {
        cache.regularItemSize = sampledRegularSize
        return sampledRegularSize
    }
    if (cache.regularItemSize > 0f) return cache.regularItemSize

    return visible.firstOrNull { it.size > 0 }?.size?.toFloat() ?: 1f
}

private fun estimateOffsetForIndex(
    index: Int,
    spacing: Int,
    regularItemSize: Float,
    regularSpan: Float,
    observedHeaderSizes: Map<Int, Int>,
): Float {
    if (index <= 0) return 0f
    val headerCount = minOf(index, HEADER_SAMPLE_LIMIT)
    var offsetPx = 0f
    for (i in 0 until headerCount) {
        offsetPx += (observedHeaderSizes[i]?.toFloat() ?: regularItemSize) + spacing
    }
    val extraItems = (index - HEADER_SAMPLE_LIMIT).coerceAtLeast(0)
    return offsetPx + extraItems * regularSpan
}

private fun estimateRemainingAfterIndex(
    lastIndex: Int,
    totalItems: Int,
    spacing: Int,
    regularItemSize: Float,
    regularSpan: Float,
    observedHeaderSizes: Map<Int, Int>,
): Float {
    val startIdx = lastIndex + 1
    if (startIdx >= totalItems) return 0f
    val headerEnd = minOf(totalItems, HEADER_SAMPLE_LIMIT)
    var remainingPx = 0f
    for (i in startIdx until headerEnd) {
        remainingPx += (observedHeaderSizes[i]?.toFloat() ?: regularItemSize) + spacing
    }
    val regularStart = maxOf(startIdx, HEADER_SAMPLE_LIMIT)
    val regularCount = (totalItems - regularStart).coerceAtLeast(0)
    return remainingPx + regularCount * regularSpan
}

/** Zero-allocation median regular-row height estimator over visible list items using insertion sort on [sampleScratch]. */
private fun computeMedianVisibleSize(
    visible: List<LazyListItemInfo>,
    totalItems: Int,
    sampleScratch: IntArray,
): Float? {
    val cap = sampleScratch.size
    if (cap == 0 || visible.isEmpty()) return null

    var count = 0
    if (totalItems > HEADER_SAMPLE_LIMIT) {
        count = collectVisibleSizes(visible, minIndex = HEADER_SAMPLE_LIMIT, sampleScratch = sampleScratch)
    }
    if (count == 0 && totalItems > 2) {
        count = collectVisibleSizes(visible, minIndex = 2, sampleScratch = sampleScratch)
    }
    if (count == 0 && totalItems > 1) {
        count = collectVisibleSizes(visible, minIndex = 1, sampleScratch = sampleScratch)
    }
    if (count == 0 && totalItems <= 1) {
        count = collectVisibleSizes(visible, minIndex = 0, sampleScratch = sampleScratch)
    }
    if (count == 0) return null

    for (i in 1 until count) {
        val key = sampleScratch[i]
        var j = i - 1
        while (j >= 0 && sampleScratch[j] > key) {
            sampleScratch[j + 1] = sampleScratch[j]
            j--
        }
        sampleScratch[j + 1] = key
    }
    return sampleScratch[count / 2].toFloat()
}

private fun collectVisibleSizes(
    visible: List<LazyListItemInfo>,
    minIndex: Int,
    sampleScratch: IntArray,
): Int {
    val cap = sampleScratch.size
    var count = 0
    for (i in visible.indices) {
        val item = visible[i]
        if (item.size > 0 && item.index >= minIndex) {
            sampleScratch[count++] = item.size
            if (count == cap) break
        }
    }
    return count
}
