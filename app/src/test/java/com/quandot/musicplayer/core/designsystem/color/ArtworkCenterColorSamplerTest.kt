/** ArtworkCenterColorSamplerTest — Unit tests for pure Material Score Monet seed extraction. */
package com.quandot.musicplayer.core.designsystem.color

import kotlin.math.abs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Test Suite ═══

class ArtworkCenterColorSamplerTest {

    @Test
    fun dominantVibrantColorWinsByMaterialScore() {
        val size = 64
        val vibrantBlue = 0xFF1D4ED8.toInt()
        val vibrantRed = 0xFFD91E2A.toInt()
        val pixels = IntArray(size * size) { idx ->
            if (idx < ((size * size * 3) / 4)) vibrantBlue else vibrantRed
        }

        val sample = ArtworkCenterColorSampler.sampleCenterFromPixels(pixels, size, size)
        assertFalse(sample.isMonochrome)
        val lch = FloatArray(3)
        argbToOklch(sample.seedArgb, lch)
        assertTrue("Expected blue hue (~230..285), got ${lch[2]}", lch[2] in 230f..285f)
    }

    @Test
    fun sparseCrimsonAccentsOnNeutralPaperWinOverGrayscale() {
        val size = 64
        val whitePaper = 0xFFF3F3F1.toInt()
        val graySketch = 0xFF7A7A78.toInt()
        val crimsonLine = 0xFF9E1B24.toInt()
        val pixels = IntArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            when {
                (y == 44) || ((x == 52) && (y in 12..58)) -> crimsonLine
                ((x + y) % 5) == 0 -> graySketch
                else -> whitePaper
            }
        }

        val sample = ArtworkCenterColorSampler.sampleCenterFromPixels(pixels, size, size)
        assertFalse("Salient >1% crimson accents should beat neutral background", sample.isMonochrome)
        val lch = FloatArray(3)
        argbToOklch(sample.seedArgb, lch)
        assertTrue("Expected crimson hue (~10..45 or 340..360), got ${lch[2]}", (lch[2] <= 45f) || (lch[2] >= 340f))
    }

    @Test
    fun highChromaSubjectBeatsSlightlyLargerMutedArea() {
        val size = 64
        val mutedTone = 0xFF6B706B.toInt()
        val vividPurple = 0xFF7C3AED.toInt()
        val pixels = IntArray(size * size) { idx ->
            if (idx < ((size * size * 52) / 100)) mutedTone else vividPurple
        }

        val sample = ArtworkCenterColorSampler.sampleCenterFromPixels(pixels, size, size)
        assertFalse(sample.isMonochrome)
        val lch = FloatArray(3)
        argbToOklch(sample.seedArgb, lch)
        assertTrue("Expected vivid purple hue (~275..330), got ${lch[2]}", lch[2] in 275f..330f)
    }

    @Test
    fun pureGrayscaleCoverAppliesMonochrome() {
        val size = 64
        val darkGray = 0xFF282828.toInt()
        val lightGray = 0xFFD0D0D0.toInt()
        val pixels = IntArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            if (((x + y) % 2) == 0) darkGray else lightGray
        }

        val sample = ArtworkCenterColorSampler.sampleCenterFromPixels(pixels, size, size)
        assertTrue("Expected pure grayscale cover to apply Monochrome", sample.isMonochrome)
        val r = (sample.seedArgb ushr 16) and 0xFF
        val g = (sample.seedArgb ushr 8) and 0xFF
        val b = sample.seedArgb and 0xFF
        assertTrue((abs(r - g) <= 2) && (abs(g - b) <= 2))
    }

    @Test
    fun tinyNoiseBelowOnePercentCutoffRemainsMonochrome() {
        val size = 64
        val gray = 0xFF555555.toInt()
        val speckRed = 0xFFEF4444.toInt()
        val pixels = IntArray(size * size) { gray }
        for (i in 0 until 20) {
            pixels[i] = speckRed
        }

        val sample = ArtworkCenterColorSampler.sampleCenterFromPixels(pixels, size, size)
        assertTrue("< 1% chromatic noise on gray cover should remain Monochrome", sample.isMonochrome)
    }
}
