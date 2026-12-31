/** MaterialYouMonetEngineTest — Unit tests for pure Kotlin CAM16/HCT solver, Tonal Spot, and Monochrome Monet schemes. */
package com.quandot.musicplayer.core.designsystem.color

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Test Suite ═══

class MaterialYouMonetEngineTest {

    @Test
    fun hctRoundTripPreservesToneAndHueAcrossPrimaryColors() {
        val seeds = intArrayOf(
            0xFFD91E2A.toInt(),
            0xFFF59E0B.toInt(),
            0xFF22C55E.toInt(),
            0xFF06B6D4.toInt(),
            0xFF1D4ED8.toInt(),
            0xFF7C3AED.toInt(),
            0xFFEC4899.toInt(),
        )
        for (seed in seeds) {
            val sourceHct = hctFromArgb(seed)
            for (targetTone in intArrayOf(10, 20, 30, 40, 80, 90)) {
                val solvedArgb = solveHctToArgb(sourceHct.hue, sourceHct.chroma, targetTone.toDouble())
                val roundTrip = hctFromArgb(solvedArgb)
                assertTrue(
                    "Tone mismatch for seed=0x${seed.toUInt().toString(16)} target=$targetTone got=${roundTrip.tone}",
                    abs(roundTrip.tone - targetTone) <= 1.2,
                )
                if (roundTrip.chroma >= 8.0) {
                    val hueDiff = circularHueDistanceDeg(sourceHct.hue.toFloat(), roundTrip.hue.toFloat())
                    assertTrue(
                        "Hue mismatch for seed=0x${seed.toUInt().toString(16)} tone=$targetTone diff=$hueDiff",
                        hueDiff <= 4.0f,
                    )
                }
            }
        }
    }

    @Test
    fun tonalSpotGeneratesDistinctHueMatchedSchemesWithWcagContrast() {
        val blueBundle = generateMonetSchemeBundle(0xFF1D4ED8.toInt())
        val redBundle = generateMonetSchemeBundle(0xFFD91E2A.toInt())

        assertFalse(blueBundle.isMonochrome)
        assertFalse(redBundle.isMonochrome)

        val blueDark = blueBundle.darkScheme
        val blueLight = blueBundle.lightScheme
        assertTrue(blueDark.primary.blue > blueDark.primary.red)
        assertTrue(blueLight.primary.blue > blueLight.primary.red)

        val redDark = redBundle.darkScheme
        assertTrue(redDark.primary.red > redDark.primary.blue)

        for (scheme in listOf(blueDark, blueLight, redBundle.darkScheme, redBundle.lightScheme)) {
            assertTrue(contrastRatio(scheme.onPrimary.toArgb(), scheme.primary.toArgb()) >= 4.5)
            assertTrue(contrastRatio(scheme.onPrimaryContainer.toArgb(), scheme.primaryContainer.toArgb()) >= 4.5)
            assertTrue(contrastRatio(scheme.onSecondaryContainer.toArgb(), scheme.secondaryContainer.toArgb()) >= 4.5)
            assertTrue(contrastRatio(scheme.onSurface.toArgb(), scheme.surface.toArgb()) >= 7.0)
        }
    }

    @Test
    fun monochromeTriggeredForNeutralSeedsProducesPureAchromaticPalettes() {
        val neutralSeeds = intArrayOf(
            0xFF808080.toInt(),
            0xFF141414.toInt(),
            0xFFEBEBEB.toInt(),
        )
        for (seed in neutralSeeds) {
            val bundle = generateMonetSchemeBundle(seed)
            assertTrue("Expected Monochrome for neutral seed 0x${seed.toUInt().toString(16)}", bundle.isMonochrome)
            assertEquals(Color.White, bundle.darkScheme.primary)
            assertEquals(Color.Black, bundle.lightScheme.primary)
            assertEquals(Color.White, bundle.lightScheme.onPrimary)

            for (scheme in listOf(bundle.darkScheme, bundle.lightScheme)) {
                assertPureGray(scheme.primary.toArgb())
                assertPureGray(scheme.onPrimary.toArgb())
                assertPureGray(scheme.primaryContainer.toArgb())
                assertPureGray(scheme.secondary.toArgb())
                assertPureGray(scheme.tertiary.toArgb())
                assertPureGray(scheme.surface.toArgb())
                assertPureGray(scheme.surfaceContainerHigh.toArgb())
                assertTrue(contrastRatio(scheme.onPrimary.toArgb(), scheme.primary.toArgb()) >= 7.0)
                assertTrue(contrastRatio(scheme.onPrimaryContainer.toArgb(), scheme.primaryContainer.toArgb()) >= 7.0)
                assertTrue(contrastRatio(scheme.onSurface.toArgb(), scheme.surface.toArgb()) >= 7.0)
            }
        }
    }

    @Test
    fun resolveContrastSafeAccentMaintainsLegibilityOnMidToneBackdrop() {
        val bundle = generateMonetSchemeBundle(0xFF2563EB.toInt())
        val midDarkBlueBg = 0xFF3E63A8.toInt()
        val safeAccent = resolveContrastSafeAccent(
            primaryPalette = bundle.primaryPalette,
            isDarkPolarity = true,
            isMonochrome = bundle.isMonochrome,
            bgArgb = midDarkBlueBg,
        )
        assertTrue(contrastRatio(safeAccent.toArgb(), midDarkBlueBg) >= MONET_MIN_ACCENT_CONTRAST)
    }

    @Test
    fun resolveContrastSafeAccentAndOnAccentPreservePolarityOnOceanBlueBackdrop() {
        val bundle = generateMonetSchemeBundle(0xFF1D6CE0.toInt())
        val oceanBlueBg = 0xFF5890E8.toInt()
        val safeAccent = resolveContrastSafeAccent(
            primaryPalette = bundle.primaryPalette,
            isDarkPolarity = true,
            isMonochrome = bundle.isMonochrome,
            bgArgb = oceanBlueBg,
        )
        val safeOnAccent = resolveContrastSafeOnAccent(
            palette = bundle.primaryPalette,
            containerColor = safeAccent,
            preferredOnContainer = bundle.darkScheme.onPrimary,
        )
        assertTrue(hctFromArgb(safeAccent.toArgb()).tone >= 80.0)
        assertTrue(contrastRatio(safeAccent.toArgb(), oceanBlueBg) >= 3.0)
        assertTrue(contrastRatio(safeOnAccent.toArgb(), safeAccent.toArgb()) >= MONET_MIN_TEXT_CONTRAST)
    }

    @Test
    fun resolveContrastSafeChipColorsSeparateFromMatchingLightAndDarkBackdrops() {
        val lightSilverBg = 0xFFDCE0EB.toInt()
        val lightBlueBundle = generateMonetSchemeBundle(0xFF455E8F.toInt())
        val (lightChip, lightChipContent) = resolveContrastSafeChipColors(
            containerPalette = lightBlueBundle.secondaryPalette,
            bgArgb = lightSilverBg,
            isDarkPolarity = false,
            preferredContainer = lightBlueBundle.lightScheme.secondaryContainer,
            preferredContent = lightBlueBundle.lightScheme.onSecondaryContainer,
            preferredAlpha = 0.72f,
        )
        val lightComposited = blendArgbOver(lightChip.toArgb(), lightSilverBg)
        assertTrue(contrastRatio(lightComposited, lightSilverBg) >= MONET_MIN_CHIP_LIGHT_CONTRAST)
        assertTrue(abs(hctFromArgb(lightComposited).tone - hctFromArgb(lightSilverBg).tone) >= MONET_CHIP_MIN_TONE_DELTA)
        assertTrue(contrastRatio(lightChipContent.toArgb(), lightComposited) >= MONET_MIN_TEXT_CONTRAST)

        val darkTealBg = 0xFF172328.toInt()
        val darkTealBundle = generateMonetSchemeBundle(0xFF287D96.toInt())
        val (darkChip, darkChipContent) = resolveContrastSafeChipColors(
            containerPalette = darkTealBundle.secondaryPalette,
            bgArgb = darkTealBg,
            isDarkPolarity = true,
            preferredContainer = darkTealBundle.darkScheme.secondaryContainer,
            preferredContent = darkTealBundle.darkScheme.onSecondaryContainer,
            preferredAlpha = 0.72f,
        )
        val darkComposited = blendArgbOver(darkChip.toArgb(), darkTealBg)
        assertTrue(contrastRatio(darkComposited, darkTealBg) >= MONET_MIN_CHIP_DARK_CONTRAST)
        assertTrue(abs(hctFromArgb(darkComposited).tone - hctFromArgb(darkTealBg).tone) >= MONET_CHIP_MIN_TONE_DELTA)
        assertTrue(contrastRatio(darkChipContent.toArgb(), darkComposited) >= MONET_MIN_TEXT_CONTRAST)
        assertTrue(hctFromArgb(darkChipContent.toArgb()).tone >= 85.0)
    }

    @Test
    fun resolveContrastSafeChipColorsKeepDarkContainerAndLightIconOnMediumDarkBackdrops() {
        val nearBlackBackdrops = intArrayOf(
            0xFF2B3238.toInt(),
            0xFF3E3B3E.toInt(),
        )
        val mediumDarkBackdrops = intArrayOf(
            0xFF434043.toInt(),
            0xFF474447.toInt(),
            0xFF535154.toInt(),
            0xFF5C595D.toInt(),
        )
        val bundles = listOf(
            generateMonetSchemeBundle(0xFFD96A72.toInt()),
            generateMonetSchemeBundle(0xFF1D4ED8.toInt()),
            generateMonetSchemeBundle(0xFF808080.toInt()),
        )
        for (bundle in bundles) {
            for (bgArgb in nearBlackBackdrops + mediumDarkBackdrops) {
                val (chip, chipContent) = resolveContrastSafeChipColors(
                    containerPalette = bundle.secondaryPalette,
                    bgArgb = bgArgb,
                    isDarkPolarity = true,
                    preferredContainer = bundle.darkScheme.secondaryContainer,
                    preferredContent = bundle.darkScheme.onSecondaryContainer,
                    preferredAlpha = 0.72f,
                )
                val composited = blendArgbOver(chip.toArgb(), bgArgb)
                val bgTone = hctFromArgb(bgArgb).tone
                val chipTone = hctFromArgb(composited).tone
                val contentTone = hctFromArgb(chipContent.toArgb()).tone
                assertTrue(contrastRatio(composited, bgArgb) >= MONET_MIN_CHIP_DARK_CONTRAST)
                assertTrue(abs(chipTone - bgTone) >= MONET_CHIP_MIN_TONE_DELTA)
                if (bgArgb in mediumDarkBackdrops) {
                    assertTrue(
                        "Expected dark chip below bgTone=$bgTone on 0x${bgArgb.toUInt().toString(16)}, got chipTone=$chipTone",
                        chipTone < bgTone,
                    )
                }
                assertTrue(contrastRatio(chipContent.toArgb(), composited) >= MONET_MIN_TEXT_CONTRAST)
                assertTrue(
                    "Expected light icon on dark backdrop 0x${bgArgb.toUInt().toString(16)}, got contentTone=$contentTone",
                    contentTone >= 85.0,
                )
            }
        }
    }

    // ═══ Private Helpers ═══

    private fun assertPureGray(argb: Int) {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        assertTrue("Expected pure gray, got RGB($r, $g, $b)", (abs(r - g) <= 1) && (abs(g - b) <= 1))
    }
}
