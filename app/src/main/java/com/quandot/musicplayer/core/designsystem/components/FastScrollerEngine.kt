/**
 * FastScrollerEngine — Scroll fraction calculations and list/grid jump math for FastScrollers.
 *
 * @remarks
 * Calculates passive scroll fractions ([computePassiveFraction]) across LazyList and LazyGrid views.
 * Estimates median item sizes and header block offsets to perform accurate scroll-to-fraction jumps ([scrollToFraction]).
 *
 * @see LibraryFastScroller
 * @see AppScrollbars
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.MutableFloatState
import kotlin.math.roundToInt

// ═══ Scroll Math Constants ═══
internal const val HEADER_SAMPLE_LIMIT: Int = 6
internal const val MEDIAN_SAMPLE_CAPACITY: Int = 64
internal const val EDGE_START_THRESHOLD: Float = 0.002f
internal const val EDGE_END_THRESHOLD: Float = 0.998f

// ═══ Scroll Fraction Calculation ═══

/**
 * Computes the passive scroll fraction [0f..1f] for [listState] or [gridState].
 */
internal fun computePassiveFraction(
    listState: LazyListState?,
    gridState: LazyGridState?,
): Float {
    if (listState != null) {
        if (!listState.canScrollBackward) return 0f
        if (!listState.canScrollForward) return 1f
        val info = listState.layoutInfo
        val visible = info.visibleItemsInfo
        if (visible.isEmpty() || info.totalItemsCount <= 1) return 0f

        val spacing = info.mainAxisItemSpacing
        val first = visible.first()
        val last = visible.last()
        val firstSpan = (first.size + spacing).coerceAtLeast(1).toFloat()
        val lastSpan = (last.size + spacing).coerceAtLeast(1).toFloat()

        val itemsAbove = first.index + ((-first.offset).toFloat() / firstSpan).coerceIn(0f, 1f)
        val contentBottomEdge = info.viewportEndOffset - info.afterContentPadding
        val lastOverflow = ((last.offset + last.size) - contentBottomEdge).toFloat().coerceAtLeast(0f)
        val itemsBelow = (info.totalItemsCount - 1 - last.index).coerceAtLeast(0) +
            (lastOverflow / lastSpan).coerceAtLeast(0f)

        val totalScrollable = (itemsAbove + itemsBelow).coerceAtLeast(0.001f)
        return (itemsAbove / totalScrollable).coerceIn(0f, 1f)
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

// ═══ Scroll To Fraction Engine ═══

/**
 * Scrolls [listState] or [gridState] to the specified scroll [fraction] [0f..1f].
 */
internal suspend fun scrollToFraction(
    fraction: Float,
    listState: LazyListState?,
    gridState: LazyGridState?,
    observedHeaderSizes: HashMap<Int, Int>,
    cachedRegularItemSpan: MutableFloatState,
    sampleScratch: IntArray = IntArray(MEDIAN_SAMPLE_CAPACITY),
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

        val visible = info.visibleItemsInfo
        for (i in visible.indices) {
            val item = visible[i]
            if (item.index < HEADER_SAMPLE_LIMIT && item.size > 0) {
                observedHeaderSizes[item.index] = item.size
            }
        }

        val medianItemSize = computeMedianVisibleSize(visible, totalItems, sampleScratch)
            ?: cachedRegularItemSpan.floatValue.takeIf { it > 0f }
            ?: 1f
        if (medianItemSize > 0f) {
            cachedRegularItemSpan.floatValue = medianItemSize
        }

        val spacing = info.mainAxisItemSpacing
        val regularSpan = (medianItemSize + spacing).coerceAtLeast(1f)
        val headerCount = minOf(HEADER_SAMPLE_LIMIT, totalItems)
        var headerBlockPx = 0f
        for (i in 0 until headerCount) {
            val h = observedHeaderSizes[i]?.toFloat() ?: medianItemSize
            headerBlockPx += h + spacing
        }
        val remainingItems = (totalItems - headerCount).coerceAtLeast(0)
        val totalContentPx = headerBlockPx + remainingItems * regularSpan - spacing +
            info.beforeContentPadding + info.afterContentPadding
        val viewportHeightPx = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1).toFloat()
        val maxScrollPx = (totalContentPx - viewportHeightPx).coerceAtLeast(1f)
        var targetPx = clamped * maxScrollPx

        var targetIndex = 0
        var offsetPx = 0
        var matchedHeader = false
        for (i in 0 until headerCount) {
            val itemSpan = (observedHeaderSizes[i]?.toFloat() ?: medianItemSize) + spacing
            if (targetPx < itemSpan) {
                targetIndex = i
                offsetPx = targetPx.roundToInt().coerceAtLeast(0)
                matchedHeader = true
                break
            }
            targetPx -= itemSpan
        }
        if (!matchedHeader) {
            val extraIdx = (targetPx / regularSpan).toInt()
            targetIndex = (headerCount + extraIdx).coerceIn(0, totalItems - 1)
            offsetPx = (targetPx - extraIdx * regularSpan).roundToInt().coerceAtLeast(0)
        }
        listState.scrollToItem(targetIndex, offsetPx)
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
            ?: cachedRegularItemSpan.floatValue.takeIf { it > 0f }
            ?: 1f
        if (rowHeight > 0f) {
            cachedRegularItemSpan.floatValue = rowHeight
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

// ═══ Private Helpers ═══

/**
 * Zero-allocation median item size estimator over visible list items using insertion sort on [sampleScratch].
 */
private fun computeMedianVisibleSize(
    visible: List<LazyListItemInfo>,
    totalItems: Int,
    sampleScratch: IntArray,
): Float? {
    val cap = sampleScratch.size
    if (cap == 0) return null

    var count = 0
    val filterHeaders = totalItems > HEADER_SAMPLE_LIMIT
    for (i in visible.indices) {
        val item = visible[i]
        if (item.size > 0 && (!filterHeaders || item.index >= 4)) {
            sampleScratch[count++] = item.size
            if (count == cap) break
        }
    }
    if (count == 0) {
        for (i in visible.indices) {
            val item = visible[i]
            if (item.size > 0) {
                sampleScratch[count++] = item.size
                if (count == cap) break
            }
        }
    }
    if (count == 0) return null

    // In-place insertion sort over <= 64 visible items avoids boxing List<Int> per scrub tick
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
