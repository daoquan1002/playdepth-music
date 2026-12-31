/** FastScrollerEngineTest — Unit tests for pixel-proportional passive and scrubbing fast-scroller math. */
package com.quandot.musicplayer.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══

class FastScrollerEngineTest {

    @Test
    fun computeListPassiveFraction_isLinearAcrossHeroHeaderAndSongList() {
        val heroHeight = 1200
        val songHeight = 160
        val songCount = 20
        val spacing = 10
        val beforePad = 12
        val afterPad = 120
        val viewportHeight = 1600

        val itemSizes = IntArray(1 + songCount) { idx -> if (idx == 0) heroHeight else songHeight }
        val observedHeaders = mapOf(0 to heroHeight, 1 to songHeight, 2 to songHeight)

        val fractions = simulatePassiveScrollSweep(
            itemSizes = itemSizes,
            spacing = spacing,
            beforePad = beforePad,
            afterPad = afterPad,
            viewportHeight = viewportHeight,
            regularItemSize = songHeight.toFloat(),
            observedHeaders = observedHeaders,
            sampleCount = 40,
        )

        fractions.forEachIndexed { idx, (expectedFraction, actualFraction) ->
            assertEquals(
                "Mismatch at step $idx (expected=$expectedFraction, actual=$actualFraction)",
                expectedFraction,
                actualFraction,
                0.0015f,
            )
        }
    }

    @Test
    fun computeListPassiveFraction_handlesShortAlbumWhereHeaderNeverLeavesTop() {
        val heroHeight = 1100
        val songHeight = 160
        val songCount = 5
        val spacing = 10
        val beforePad = 12
        val afterPad = 100
        val viewportHeight = 1600

        val itemSizes = IntArray(1 + songCount) { idx -> if (idx == 0) heroHeight else songHeight }
        val observedHeaders = (itemSizes.indices).associateWith { itemSizes[it] }

        val fractions = simulatePassiveScrollSweep(
            itemSizes = itemSizes,
            spacing = spacing,
            beforePad = beforePad,
            afterPad = afterPad,
            viewportHeight = viewportHeight,
            regularItemSize = songHeight.toFloat(),
            observedHeaders = observedHeaders,
            sampleCount = 20,
        )

        fractions.forEachIndexed { idx, (expectedFraction, actualFraction) ->
            assertEquals("Mismatch at step $idx", expectedFraction, actualFraction, 0.002f)
        }
    }

    @Test
    fun computeListTargetPosition_roundTripsWithComputeListPassiveFraction() {
        val heroHeight = 1240
        val songHeight = 164
        val songCount = 30
        val spacing = 10
        val beforePad = 12
        val afterPad = 120
        val viewportHeight = 1700

        val itemSizes = IntArray(1 + songCount) { idx -> if (idx == 0) heroHeight else songHeight }
        val observedHeaders = mapOf(0 to heroHeight)
        val starts = computeItemStarts(itemSizes, spacing)
        val viewportStartOffset = -beforePad
        val viewportEndOffset = viewportHeight - beforePad

        val testFractions = listOf(0.05f, 0.20f, 0.38f, 0.55f, 0.78f, 0.94f)
        for (targetFraction in testFractions) {
            val target = computeListTargetPosition(
                fraction = targetFraction,
                totalItemsCount = itemSizes.size,
                mainAxisItemSpacing = spacing,
                beforeContentPadding = beforePad,
                afterContentPadding = afterPad,
                viewportHeightPx = viewportHeight.toFloat(),
                regularItemSize = songHeight.toFloat(),
                observedHeaderSizes = observedHeaders,
            )
            val scrollY = starts[target.index] + target.offsetPx
            val bounds = findVisibleBounds(
                itemSizes = itemSizes,
                itemStarts = starts,
                scrollY = scrollY,
                viewportStartOffset = viewportStartOffset,
                viewportEndOffset = viewportEndOffset,
            )
            val passive = computeListPassiveFraction(
                firstIndex = bounds.firstIndex,
                firstOffset = bounds.firstOffset,
                lastIndex = bounds.lastIndex,
                lastOffset = bounds.lastOffset,
                lastSize = itemSizes[bounds.lastIndex],
                totalItemsCount = itemSizes.size,
                mainAxisItemSpacing = spacing,
                afterContentPadding = afterPad,
                viewportEndOffset = viewportEndOffset,
                regularItemSize = songHeight.toFloat(),
                observedHeaderSizes = observedHeaders,
            )
            assertTrue(
                "Target $targetFraction drifted to passive=$passive",
                kotlin.math.abs(targetFraction - passive) < 0.005f,
            )
        }
    }

    @Test
    fun computeThumbTouchWindow_clampsWithinTrackAndCentersThumb() {
        val topWindow = computeThumbTouchWindow(
            fraction = 0f,
            trackHeightPx = 1000f,
            thumbHeightPx = 156f,
            grabSlopPx = 48f,
        )
        assertEquals(0, topWindow.topPx)
        assertEquals(252, topWindow.heightPx)

        val midWindow = computeThumbTouchWindow(
            fraction = 0.5f,
            trackHeightPx = 1000f,
            thumbHeightPx = 156f,
            grabSlopPx = 48f,
        )
        assertEquals(374, midWindow.topPx)
        assertEquals(252, midWindow.heightPx)

        val bottomWindow = computeThumbTouchWindow(
            fraction = 1f,
            trackHeightPx = 1000f,
            thumbHeightPx = 156f,
            grabSlopPx = 48f,
        )
        assertEquals(748, bottomWindow.topPx)
        assertEquals(252, bottomWindow.heightPx)

        val shortTrackWindow = computeThumbTouchWindow(
            fraction = 0.5f,
            trackHeightPx = 180f,
            thumbHeightPx = 156f,
            grabSlopPx = 48f,
        )
        assertEquals(0, shortTrackWindow.topPx)
        assertEquals(180, shortTrackWindow.heightPx)
    }

    // ═══ Test Helpers ═══

    private fun computeItemStarts(itemSizes: IntArray, spacing: Int): IntArray {
        val starts = IntArray(itemSizes.size)
        var cursor = 0
        for (i in itemSizes.indices) {
            starts[i] = cursor
            cursor += itemSizes[i] + spacing
        }
        return starts
    }

    private data class VisibleBounds(
        val firstIndex: Int,
        val firstOffset: Int,
        val lastIndex: Int,
        val lastOffset: Int,
    )

    private fun findVisibleBounds(
        itemSizes: IntArray,
        itemStarts: IntArray,
        scrollY: Int,
        viewportStartOffset: Int,
        viewportEndOffset: Int,
    ): VisibleBounds {
        var firstIdx = -1
        var lastIdx = -1
        for (i in itemSizes.indices) {
            val offset = itemStarts[i] - scrollY
            val end = offset + itemSizes[i]
            if (end > viewportStartOffset && offset < viewportEndOffset) {
                if (firstIdx == -1) firstIdx = i
                lastIdx = i
            }
        }
        return VisibleBounds(
            firstIndex = firstIdx,
            firstOffset = itemStarts[firstIdx] - scrollY,
            lastIndex = lastIdx,
            lastOffset = itemStarts[lastIdx] - scrollY,
        )
    }

    private fun simulatePassiveScrollSweep(
        itemSizes: IntArray,
        spacing: Int,
        beforePad: Int,
        afterPad: Int,
        viewportHeight: Int,
        regularItemSize: Float,
        observedHeaders: Map<Int, Int>,
        sampleCount: Int,
    ): List<Pair<Float, Float>> {
        val starts = computeItemStarts(itemSizes, spacing)
        val totalContentPx = starts.last() + itemSizes.last() + beforePad + afterPad
        val maxScrollPx = totalContentPx - viewportHeight
        val viewportStartOffset = -beforePad
        val viewportEndOffset = viewportHeight - beforePad

        return (1 until sampleCount).map { step ->
            val expectedFraction = step.toFloat() / sampleCount.toFloat()
            val scrollY = (expectedFraction * maxScrollPx).toInt()
            val bounds = findVisibleBounds(
                itemSizes = itemSizes,
                itemStarts = starts,
                scrollY = scrollY,
                viewportStartOffset = viewportStartOffset,
                viewportEndOffset = viewportEndOffset,
            )
            val actualFraction = computeListPassiveFraction(
                firstIndex = bounds.firstIndex,
                firstOffset = bounds.firstOffset,
                lastIndex = bounds.lastIndex,
                lastOffset = bounds.lastOffset,
                lastSize = itemSizes[bounds.lastIndex],
                totalItemsCount = itemSizes.size,
                mainAxisItemSpacing = spacing,
                afterContentPadding = afterPad,
                viewportEndOffset = viewportEndOffset,
                regularItemSize = regularItemSize,
                observedHeaderSizes = observedHeaders,
            )
            expectedFraction to actualFraction
        }
    }
}
