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

        val (clearingStart, clearingEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 418f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertEquals(1f, clearingStart, 0.001f)
        assertEquals(0.5f, clearingEnd, 0.001f)

        val (gapStart, gapEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 450f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertEquals(1f, gapStart, 0.001f)
        assertEquals(0f, gapEnd, 0.001f)

        val (wrapStart, wrapEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 600f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertTrue(wrapStart >= 0.99f)
        assertTrue(wrapEnd >= 0.99f)

        val (exitingStart, exitingEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 1182f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertEquals(1f, exitingStart, 0.001f)
        assertEquals(1f, exitingEnd, 0.001f)

        val (clearedStart, clearedEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 1200f,
            fadeWidthPx = fadePx,
            containerWidthPx = containerW,
            textWidthPx = textW,
            gapPx = gapPx,
        )
        assertEquals(0f, clearedStart, 0.001f)
        assertEquals(1f, clearedEnd, 0.001f)

        val (afterGapStart, afterGapEnd) = computeMarqueeEdgeFadeFactors(
            isOverflowing = true,
            scrollOffsetPx = 1272f,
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

        assertTrue(counter.acquire(hostA))
        assertFalse(counter.acquire(hostA))
        assertTrue(counter.acquire(hostB))

        assertFalse(counter.release(hostA))
        assertTrue(counter.release(hostA))

        assertFalse(counter.release(hostA))
        assertTrue(counter.release(hostB))

        assertTrue(counter.acquire(hostA))
    }
}
