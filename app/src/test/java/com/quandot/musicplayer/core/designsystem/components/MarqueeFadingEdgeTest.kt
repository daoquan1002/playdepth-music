package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            gapPx = 144f,
        )
        assertEquals(0f, start, 0.001f)
        assertEquals(0f, end, 0.001f)
    }

    @Test
    fun computeMarqueeEdgeFadeFactors_smallOverflowFadesEndFullyWithoutHardClip() {
        // Even a small 10px overflow (< fadeWidth) must fade completely to 0 alpha at the right edge
        val (start, end) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 0f,
            fadeWidthPx = 60f,
            containerWidthPx = 800f,
            textWidthPx = 810f,
            gapPx = 144f,
        )
        assertEquals(0f, start, 0.001f)
        assertEquals(1f, end, 0.001f)
    }

    @Test
    fun computeMarqueeEdgeFadeFactors_keepsLeftEdgeSharpAtRestAndPreventsExitBrightFlash() {
        val fadePx = 36f
        val containerW = 800f
        val textW = 1200f
        val gapPx = 144f

        // Stationary at rest: left edge stays crisp (0f), right edge shows full overflow fade
        val (restStart, restEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 0f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertEquals(0f, restStart, 0.001f)
        assertEquals(1f, restEnd, 0.001f)

        // Just started scrolling left: left edge ramps smoothly in (0 < start < 1)
        val (earlyStart, earlyEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 18f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertEquals(0.5f, earlyStart, 0.001f)
        assertEquals(1f, earlyEnd, 0.001f)

        // Mid-scroll past fade width: both edges fully active
        val (midStart, midEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 120f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertEquals(1f, midStart, 0.001f)
        assertEquals(1f, midEnd, 0.001f)

        // Tail of primary copy enters viewport smoothly ramps right fade down before gap
        val (clearingStart, clearingEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 418f, // copy1End = 782 (18px inside 800f), copy2Start = 926
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertEquals(1f, clearingStart, 0.001f)
        assertEquals(0.5f, clearingEnd, 0.001f)

        // Tail of primary copy cleared inside viewport while wrap copy is still in gap: right fade clears
        val (gapStart, gapEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 450f, // copy1End = 750 < 764, copy2Start = 894 > 800
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertEquals(1f, gapStart, 0.001f)
        assertEquals(0f, gapEnd, 0.001f)

        // Wrap copy entering from right boundary re-enables full right fade immediately
        val (wrapStart, wrapEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 600f, // copy2Start = 744 < 800, copy2End = 1944 > 800
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertTrue(wrapStart >= 0.99f)
        assertTrue(wrapEnd >= 0.99f)

        // Tail of primary copy still crossing left edge must stay faded (1f) to prevent bright exit pop
        val (exitingStart, exitingEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 1182f, // copy1End = 18 > 0.5, copy2Start = 162
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertEquals(1f, exitingStart, 0.001f)
        assertEquals(1f, exitingEnd, 0.001f)

        // Primary copy completely exited past left edge: left fade clears (0f) in gap
        val (clearedStart, clearedEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 1200f, // copy1End = 0, copy2Start = 144
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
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
            gapPx = gapPx,
        )
        assertEquals(0f, afterGapStart, 0.001f)
        assertEquals(1f, afterGapEnd, 0.001f)
    }

    @Test
    fun shouldUseOffscreenMarqueeTexture_respectsOverflowAndMaxTextureWidth() {
        assertFalse(shouldUseOffscreenMarqueeTexture(containerWidthPx = 0, textWidthPx = 1000))
        assertFalse(shouldUseOffscreenMarqueeTexture(containerWidthPx = 800, textWidthPx = 800))
        assertFalse(shouldUseOffscreenMarqueeTexture(containerWidthPx = 800, textWidthPx = 500))
        assertTrue(shouldUseOffscreenMarqueeTexture(containerWidthPx = 800, textWidthPx = 1200))
        assertTrue(shouldUseOffscreenMarqueeTexture(containerWidthPx = 800, textWidthPx = MAX_OFFSCREEN_MARQUEE_TEXTURE_PX))
        assertFalse(shouldUseOffscreenMarqueeTexture(containerWidthPx = 800, textWidthPx = MAX_OFFSCREEN_MARQUEE_TEXTURE_PX + 1))
    }

    @Test
    fun marqueeLayerCacheState_invalidatesOnlyWhenVisualInputsChange() {
        val cache = MarqueeLayerCacheState()
        val style = TextStyle.Default

        assertFalse(
            cache.isValidFor(
                text = "Track Title",
                style = style,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                widthPx = 1200,
                heightPx = 64,
                density = 3f,
                fontScale = 1f,
                useOffscreenTexture = true,
            ),
        )

        cache.markValid(
            text = "Track Title",
            style = style,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            widthPx = 1200,
            heightPx = 64,
            density = 3f,
            fontScale = 1f,
            useOffscreenTexture = true,
        )

        assertTrue(
            cache.isValidFor(
                text = "Track Title",
                style = style,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                widthPx = 1200,
                heightPx = 64,
                density = 3f,
                fontScale = 1f,
                useOffscreenTexture = true,
            ),
        )

        // Changing color, text, size, or offscreen flag must trigger re-record
        assertFalse(
            cache.isValidFor(
                text = "Track Title",
                style = style,
                fontWeight = FontWeight.Bold,
                color = Color.Black,
                widthPx = 1200,
                heightPx = 64,
                density = 3f,
                fontScale = 1f,
                useOffscreenTexture = true,
            ),
        )
        assertFalse(
            cache.isValidFor(
                text = "Track Title",
                style = style,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                widthPx = 1200,
                heightPx = 64,
                density = 3f,
                fontScale = 1f,
                useOffscreenTexture = false,
            ),
        )
    }

    @Test
    fun marqueeRefreshVoteCounter_balancesOverlappingAcquiresAndReleases() {
        val counter = MarqueeRefreshVoteCounter<Any>()
        val hostA = Any()
        val hostB = Any()

        // First marquee (e.g. Title) activates HIGH vote; second (e.g. Artist) shares it
        assertTrue(counter.acquire(hostA))
        assertFalse(counter.acquire(hostA))
        assertTrue(counter.acquire(hostB))

        // First marquee stops: hostA must stay HIGH until second marquee also stops
        assertFalse(counter.release(hostA))
        assertTrue(counter.release(hostA))

        // Extra release is a safe no-op and never underflows
        assertFalse(counter.release(hostA))
        assertTrue(counter.release(hostB))

        // Re-acquiring after full release transitions 0 -> 1 cleanly
        assertTrue(counter.acquire(hostA))
    }
}
