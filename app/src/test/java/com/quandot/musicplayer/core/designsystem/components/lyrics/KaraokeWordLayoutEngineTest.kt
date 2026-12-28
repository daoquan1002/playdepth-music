/** KaraokeWordLayoutEngineTest — Unit tests for 1D row sweep timelines, spring smoothing, and word bounds. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class KaraokeWordLayoutEngineTest {

    @Test
    fun trimVisibleWordEndIndex_trimsMultipleDisplaySpacesBeyondWordTextLength() {
        val displayText = "Hello   world"
        assertEquals(5, trimVisibleWordEndIndex(displayText, startChar = 0, endChar = 8))
        assertEquals(13, trimVisibleWordEndIndex(displayText, startChar = 8, endChar = 13))
    }

    @Test
    fun trimVisibleWordEndIndex_clampsOutOfBoundsEndAndKeepsAtLeastOneChar() {
        assertEquals(3, trimVisibleWordEndIndex("Hi   ", startChar = 2, endChar = 99))
    }

    @Test
    fun buildRowSweepTimeline_linearChainsSpacesAndClampsOverlapsMonotonically() {
        val segments = listOf(
            RowSweepSegment(startMs = 1_000L, endMs = 1_600L, xStart = 0f, xEnd = 100f),
            RowSweepSegment(startMs = 1_400L, endMs = 2_000L, xStart = 112f, xEnd = 240f),
        )
        val timeline = buildRowSweepTimeline(
            segments = segments,
            isRtl = false,
            lineStartX = 0f,
            lineEndX = 240f,
            smoothSpring = false,
        )

        var prevX = -1f
        var t = 900L
        while (t <= 2_100L) {
            val x = timeline.sampleFrontierX(t, 0f, 240f)
            assertTrue("Expected monotonic LTR sweep at t=$t: $x >= $prevX", x >= prevX - 0.001f)
            assertTrue("Expected $x within [0, 240]", (x >= 0f) && (x <= 240f))
            prevX = x
            t += 20L
        }
        assertEquals(0f, timeline.sampleFrontierX(1_000L, 0f, 240f), 0.01f)
        assertEquals(240f, timeline.sampleFrontierX(2_000L, 0f, 240f), 0.01f)
    }

    @Test
    fun buildRowSweepTimeline_criticallyDampedSpringIsMonotonicAndNeverOvershoots() {
        val segments = listOf(
            RowSweepSegment(startMs = 1_000L, endMs = 1_060L, xStart = 0f, xEnd = 80f),
            RowSweepSegment(startMs = 1_260L, endMs = 1_800L, xStart = 90f, xEnd = 200f),
            RowSweepSegment(startMs = 1_800L, endMs = 2_200L, xStart = 210f, xEnd = 320f),
        )
        val timeline = buildRowSweepTimeline(
            segments = segments,
            isRtl = false,
            lineStartX = 0f,
            lineEndX = 320f,
            smoothSpring = true,
        )

        var prevX = 0f
        var t = 1_000L
        while (t <= timeline.endMs + 40L) {
            val x = timeline.sampleFrontierX(t, 0f, 320f)
            assertTrue("Spring regressed at t=$t: $x < $prevX", x >= prevX - 0.001f)
            assertTrue("Spring overshot lineEndX at t=$t: $x > 320", x <= 320.001f)
            prevX = x
            t += 8L
        }
        assertEquals(320f, timeline.sampleFrontierX(timeline.endMs, 0f, 320f), 0.01f)
    }

    @Test
    fun buildRowSweepTimeline_rtlSweepsRightToLeftMonotonically() {
        val segments = listOf(
            RowSweepSegment(startMs = 2_000L, endMs = 2_500L, xStart = 300f, xEnd = 160f),
            RowSweepSegment(startMs = 2_500L, endMs = 3_000L, xStart = 150f, xEnd = 20f),
        )
        val timeline = buildRowSweepTimeline(
            segments = segments,
            isRtl = true,
            lineStartX = 300f,
            lineEndX = 20f,
            smoothSpring = true,
        )

        var prevX = 300f
        var t = 2_000L
        while (t <= timeline.endMs) {
            val x = timeline.sampleFrontierX(t, 300f, 20f)
            assertTrue("Expected RTL sweep moving left at t=$t: $x <= $prevX", x <= prevX + 0.001f)
            assertTrue("Expected RTL $x in [20, 300]", (x >= 20f) && (x <= 300f))
            prevX = x
            t += 16L
        }
        assertEquals(20f, timeline.sampleFrontierX(timeline.endMs, 300f, 20f), 0.01f)
    }
}
