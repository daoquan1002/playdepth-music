package com.quandot.musicplayer.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarqueeFadingEdgeTest {

    @Test
    fun computeMarqueeEdgeFadeFactors_nonOverflowingDisablesBothEdges() {
        val (start, end) = computeMarqueeEdgeFadeFactors(
            isOverflowing = false,
            scrollOffsetPx = 0f,
            fadeWidthPx = 36f,
            containerWidthPx = 800f,
            textWidthPx = 500f,
            gapPx = 144f
        )
        assertEquals(0f, start, 0.001f)
        assertEquals(0f, end, 0.001f)
    }

    @Test
    fun computeMarqueeEdgeFadeFactors_keepsLeftEdgeSharpWhileStationaryAndFadesOnceScrolling() {
        val fadePx = 36f
        val containerW = 800f
        val textW = 1200f
        val gapPx = 144f

        // Stationary at rest: left edge MUST NOT fade (0f), right edge shows overflow fade
        val (restStart, restEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 0f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx
        )
        assertEquals(0f, restStart, 0.001f)
        assertEquals(1f, restEnd, 0.001f)

        // Just started moving left: left edge smoothly ramps in (0 < start < 1)
        val (earlyStart, earlyEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 18f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx
        )
        assertEquals(0.5f, earlyStart, 0.001f)
        assertEquals(1f, earlyEnd, 0.001f)

        // Mid-scroll past fade width: left edge reaches full fade
        val (midStart, midEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 120f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx
        )
        assertEquals(1f, midStart, 0.001f)
        assertEquals(1f, midEnd, 0.001f)

        // Tail of primary copy inside viewport while wrap copy is still in trailing gap: right fade clears
        val (gapStart, gapEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 450f, // copy1End = 750 < 800, copy2Start = 894 > 800
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx
        )
        assertEquals(1f, gapStart, 0.001f)
        assertEquals(0f, gapEnd, 0.001f)

        // Wrap copy entering from the right boundary re-enables right fade
        val (wrapStart, wrapEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 600f, // copy2Start = 744 < 800, copy2End = 1944 > 800
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx
        )
        assertTrue(wrapStart >= 0.99f)
        assertTrue(wrapEnd >= 0.99f)

        // Tail of primary copy about to exit the left boundary smoothly ramps left fade down
        val (exitingStart, exitingEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 1182f, // copy1End = 18 < 36, copy2Start = 162
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx
        )
        assertEquals(0.5f, exitingStart, 0.001f)
        assertEquals(1f, exitingEnd, 0.001f)

        // Primary copy completely exited past the left edge: left fade MUST clear (0f)
        val (clearedStart, clearedEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 1200f, // copy1End = 0, copy2Start = 144
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx
        )
        assertEquals(0f, clearedStart, 0.001f)
        assertEquals(1f, clearedEnd, 0.001f)

        // Mid-gap after primary copy exited: left fade stays cleared (0f)
        val (afterGapStart, afterGapEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 1272f, // copy1End = -72, copy2Start = 72
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx
        )
        assertEquals(0f, afterGapStart, 0.001f)
        assertEquals(1f, afterGapEnd, 0.001f)
    }
}
