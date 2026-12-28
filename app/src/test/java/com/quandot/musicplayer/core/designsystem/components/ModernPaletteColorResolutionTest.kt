/** ModernPaletteColorResolutionTest — Unit tests for dedicated full-spectrum album backdrop and fluid extraction. */
package com.quandot.musicplayer.core.designsystem.components

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.core.designsystem.color.AlbumColorExtractor
import com.quandot.musicplayer.core.designsystem.color.FLUID_ACCENT_MAX_L
import com.quandot.musicplayer.core.designsystem.color.FLUID_BG_MAX_L
import com.quandot.musicplayer.core.designsystem.color.MonetFallbackPaletteSpec
import com.quandot.musicplayer.core.designsystem.color.argbToOklch
import com.quandot.musicplayer.core.designsystem.color.circularHueDistanceDeg
import com.quandot.musicplayer.core.designsystem.color.contrastRatio
import com.quandot.musicplayer.core.designsystem.color.generateMonetSchemeBundle
import com.quandot.musicplayer.core.designsystem.color.okLabToArgb
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import androidx.compose.ui.graphics.toArgb

// ═══ Test Suite ═══

class ModernPaletteColorResolutionTest {

    @Test
    fun extractsDistinctPrimarySecondaryAndTertiaryFromMultiColorCover() {
        val pixels = buildWeightedPixels(
            0xFFD91E2A.toInt() to 550,
            0xFFF2C94C.toInt() to 280,
            0xFF1D4ED8.toInt() to 170,
        )
        val albumPalette = AlbumColorExtractor.extractFromPixels(pixels)
        assertFalse(albumPalette.isAchromatic)
        assertNotNull(albumPalette.secondaryColorArgb)
        assertNotNull(albumPalette.tertiaryColorArgb)

        val primaryLch = FloatArray(3)
        val secondaryLch = FloatArray(3)
        argbToOklch(albumPalette.primaryColorArgb, primaryLch)
        argbToOklch(albumPalette.secondaryColorArgb!!, secondaryLch)
        val hueSep = circularHueDistanceDeg(primaryLch[2], secondaryLch[2])
        assertTrue("Expected >= 28 deg separation, got $hueSep", hueSep >= 28f)
    }

    @Test
    fun extractsYellowPrimaryAndBlueSecondaryFromContrastingCover() {
        val pixels = buildWeightedPixels(
            0xFFFACC15.toInt() to 650,
            0xFF1D4ED8.toInt() to 350,
        )
        val albumPalette = AlbumColorExtractor.extractFromPixels(pixels)
        assertNotNull(albumPalette.secondaryColorArgb)

        val primaryLch = FloatArray(3)
        val secondaryLch = FloatArray(3)
        argbToOklch(albumPalette.primaryColorArgb, primaryLch)
        argbToOklch(albumPalette.secondaryColorArgb!!, secondaryLch)
        val hueSep = circularHueDistanceDeg(primaryLch[2], secondaryLch[2])
        assertTrue("Expected wide hue separation, got $hueSep", hueSep > 100f)
    }

    @Test
    fun returnsNullSecondaryForSingleColorCover() {
        val pixels = buildWeightedPixels(0xFFD91E2A.toInt() to 1000)
        val albumPalette = AlbumColorExtractor.extractFromPixels(pixels)
        assertNull(albumPalette.secondaryColorArgb)
        assertNull(albumPalette.tertiaryColorArgb)
    }

    @Test
    fun ignoresTinyNoiseSpecksWhenSelectingSecondaryColor() {
        val pixels = buildWeightedPixels(
            0xFF1E3A8A.toInt() to 990,
            0xFF22C55E.toInt() to 10,
        )
        val albumPalette = AlbumColorExtractor.extractFromPixels(pixels)
        assertNull(albumPalette.secondaryColorArgb)
    }

    @Test
    fun grayscaleCoverStaysPureNeutralWithoutFakeBlueTint() {
        val pixels = buildWeightedPixels(
            0xFF181818.toInt() to 500,
            0xFFD8D8D8.toInt() to 500,
        )
        val albumPalette = AlbumColorExtractor.extractFromPixels(pixels)
        assertTrue(albumPalette.isAchromatic)
        assertTrue(abs(albumPalette.fluid.bg.a) < 0.005f)
        assertTrue(abs(albumPalette.fluid.bg.b) < 0.005f)
        assertTrue(abs(albumPalette.fluid.primary.a) < 0.005f)
        assertTrue(abs(albumPalette.fluid.primary.b) < 0.005f)
        assertTrue(abs(albumPalette.fluid.accent.a) < 0.005f)
        assertTrue(abs(albumPalette.fluid.accent.b) < 0.005f)
    }

    @Test
    fun whiteBorderCoverUsesSubjectColorsForFluidWhileKeepingLightEdges() {
        val whiteWithRedBlue = buildWeightedPixels(
            0xFFFFFFFF.toInt() to 750,
            0xFFD91E2A.toInt() to 150,
            0xFF1D4ED8.toInt() to 100,
        )
        val albumPalette = AlbumColorExtractor.extractFromPixels(whiteWithRedBlue)
        assertFalse("Static Modern edges should remain light ambient for white cover", albumPalette.landscapeIsDarkAmbient)
        assertTrue(
            "Fluid backdrop should use deep velvet stage <= $FLUID_BG_MAX_L, got ${albumPalette.fluid.bg.l}",
            albumPalette.fluid.bg.l <= FLUID_BG_MAX_L + 1e-3f,
        )
        val primaryChroma = hypot(albumPalette.fluid.primary.a.toDouble(), albumPalette.fluid.primary.b.toDouble())
        assertTrue("Fluid stream should carry real chromatic subject colors, got chroma=$primaryChroma", primaryChroma > 0.08)
    }

    @Test
    fun fluidExtractsTopThreeProminentChromaticColorsFromMultiToneCover() {
        val pixels = buildWeightedPixels(
            0xFFD91E2A.toInt() to 450,
            0xFF0284C7.toInt() to 320,
            0xFFF59E0B.toInt() to 230,
        )
        val fluid = AlbumColorExtractor.extractFromPixels(pixels).fluid
        val dPrimarySecondary = hypot(
            (fluid.primary.a - fluid.secondary.a).toDouble(),
            (fluid.primary.b - fluid.secondary.b).toDouble(),
        )
        val dPrimaryAccent = hypot(
            (fluid.primary.a - fluid.accent.a).toDouble(),
            (fluid.primary.b - fluid.accent.b).toDouble(),
        )
        val dSecondaryAccent = hypot(
            (fluid.secondary.a - fluid.accent.a).toDouble(),
            (fluid.secondary.b - fluid.accent.b).toDouble(),
        )
        assertTrue("primary and secondary should differ, dist=$dPrimarySecondary", dPrimarySecondary > 0.05)
        assertTrue("primary and accent should differ, dist=$dPrimaryAccent", dPrimaryAccent > 0.05)
        assertTrue("secondary and accent should differ, dist=$dSecondaryAccent", dSecondaryAccent > 0.05)
    }

    @Test
    fun fluidEmptyCoverReflectsCobaltAndGoldColorThemes() {
        val cobalt = AlbumColorExtractor.fromEmptyCover(AppColorTheme.COBALT).fluid
        val gold = AlbumColorExtractor.fromEmptyCover(AppColorTheme.GOLD).fluid

        assertTrue(cobalt.bg.l <= FLUID_BG_MAX_L + 1e-3f)
        assertTrue(gold.bg.l <= FLUID_BG_MAX_L + 1e-3f)
        assertTrue(cobalt.accent.l <= FLUID_ACCENT_MAX_L + 1e-3f)
        assertTrue(gold.accent.l <= FLUID_ACCENT_MAX_L + 1e-3f)
        assertTrue(
            "GOLD and COBALT empty covers should produce distinct fluid palettes",
            cobalt.primary != gold.primary && cobalt.accent != gold.accent,
        )
        assertTrue("GOLD fluid primary should remain warm (+b), got b=${gold.primary.b}", gold.primary.b > 0f)
        assertTrue("COBALT fluid primary should remain cool (-b), got b=${cobalt.primary.b}", cobalt.primary.b < 0f)

        val emeraldMonet = generateMonetSchemeBundle(0xFF10B981.toInt())
        val monetFallback = MonetFallbackPaletteSpec(
            darkScheme = emeraldMonet.darkScheme,
            lightScheme = emeraldMonet.lightScheme,
            isDarkTheme = true,
        )
        val monetEmpty = AlbumColorExtractor.fromEmptyCover(AppColorTheme.MONET, monetFallback)
        assertTrue(monetEmpty.fluid.bg.l <= FLUID_BG_MAX_L + 1e-3f)
        assertTrue(monetEmpty.fluid.accent.l <= FLUID_ACCENT_MAX_L + 1e-3f)
        assertTrue(monetEmpty.edges.unifiedArgb == monetFallback.emptyBgArgb)
        assertTrue(monetEmpty.monet.darkScheme.primary == emeraldMonet.darkScheme.primary)
    }

    @Test
    fun fluidExtractsPurpleAndOceanBlueFromWhiteDominatedCover() {
        val pixels = buildWeightedPixels(
            0xFFFFFFFF.toInt() to 820,
            0xFF7C3AED.toInt() to 90,
            0xFF4C1D95.toInt() to 50,
            0xFF0284C7.toInt() to 40,
        )
        val fluid = AlbumColorExtractor.extractFromPixels(pixels).fluid
        val primaryLch = FloatArray(3)
        val secondaryLch = FloatArray(3)
        argbToOklch(okLabToArgb(fluid.primary), primaryLch)
        argbToOklch(okLabToArgb(fluid.secondary), secondaryLch)

        assertTrue("Primary should stay purple (+a, hue ~300), got a=${fluid.primary.a}, h=${primaryLch[2]}", fluid.primary.a > 0.04f)
        assertTrue(
            "Secondary should recover ocean blue (hue 200..265) instead of collapsing into white or dark purple, got h=${secondaryLch[2]}, C=${secondaryLch[1]}",
            (secondaryLch[1] > 0.06f) && (secondaryLch[2] in 200f..265f),
        )
    }

    @Test
    fun fluidExtractsSkyBlueAlongsidePurpleEvenOnNearWhiteCover() {
        val pixels = buildWeightedPixels(
            0xFFFFFFFF.toInt() to 820,
            0xFF7C3AED.toInt() to 125,
            0xFF7DD3FC.toInt() to 55,
        )
        val fluid = AlbumColorExtractor.extractFromPixels(pixels).fluid
        val secondaryLch = FloatArray(3)
        argbToOklch(okLabToArgb(fluid.secondary), secondaryLch)

        assertTrue("Primary should stay purple (+a), got a=${fluid.primary.a}", fluid.primary.a > 0.04f)
        assertTrue(
            "Secondary should capture sky blue (hue 195..255), got h=${secondaryLch[2]}, C=${secondaryLch[1]}",
            (secondaryLch[1] > 0.05f) && (secondaryLch[2] in 195f..255f),
        )
    }

    @Test
    fun albumExtractorProducesCenterSeededMonetAndMonochromeForGrayscaleCover() {
        val size = 64
        val colorfulCenterPixels = IntArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            if ((x in 18 until 46) && (y in 18 until 46)) 0xFF16A34A.toInt() else 0xFF121212.toInt()
        }
        val greenPalette = AlbumColorExtractor.extractFromPixels(colorfulCenterPixels, size, size)
        assertFalse(greenPalette.monet.isMonochrome)
        assertTrue(greenPalette.monet.darkScheme.primary.green > greenPalette.monet.darkScheme.primary.red)
        assertTrue(
            contrastRatio(
                greenPalette.monet.darkScheme.onPrimary.toArgb(),
                greenPalette.monet.darkScheme.primary.toArgb(),
            ) >= 4.5,
        )

        val monoPixels = IntArray(size * size) { idx ->
            if ((idx % 2) == 0) 0xFF202020.toInt() else 0xFFD0D0D0.toInt()
        }
        val monoPalette = AlbumColorExtractor.extractFromPixels(monoPixels, size, size)
        assertTrue(monoPalette.monet.isMonochrome)
    }

    // ═══ Private Helpers ═══

    private fun buildWeightedPixels(vararg entries: Pair<Int, Int>): IntArray {
        val total = entries.sumOf { it.second }
        val out = IntArray(total)
        var offset = 0
        for ((argb, count) in entries) {
            out.fill(argb, offset, offset + count)
            offset += count
        }
        return out
    }
}
