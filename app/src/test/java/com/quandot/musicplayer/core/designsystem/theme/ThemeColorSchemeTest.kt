/** ThemeColorSchemeTest — Unit tests for Gold and Cobalt Material 3 color schemes and AMOLED overrides. */
package com.quandot.musicplayer.core.designsystem.theme

import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import com.quandot.musicplayer.core.designsystem.color.AlbumColorExtractor
import com.quandot.musicplayer.core.designsystem.color.MONET_MIN_ACCENT_CONTRAST
import com.quandot.musicplayer.core.designsystem.color.MONET_MIN_CHIP_DARK_CONTRAST
import com.quandot.musicplayer.core.designsystem.color.MONET_MIN_CHIP_LIGHT_CONTRAST
import com.quandot.musicplayer.core.designsystem.color.MONET_MIN_TEXT_CONTRAST
import com.quandot.musicplayer.core.designsystem.color.MonetFallbackPaletteSpec
import com.quandot.musicplayer.core.designsystem.color.blendArgbOver
import com.quandot.musicplayer.core.designsystem.color.contrastRatio
import com.quandot.musicplayer.core.designsystem.color.generateMonetSchemeBundle
import com.quandot.musicplayer.core.designsystem.color.relativeLuminance
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.components.defaultMiniPlayerColorPalette
import com.quandot.musicplayer.core.designsystem.components.sampleLandscapeBackdropArgb
import com.quandot.musicplayer.feature.library.ui.resolveAlbumDetailClassicTheme
import com.quandot.musicplayer.feature.library.ui.resolveAlbumDetailInitialSurfaceColor
import com.quandot.musicplayer.feature.library.ui.shouldUseImmediateAlbumEntryReveal
import com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSharedColorBridge
import com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSharedMiniThemeSnapshot
import com.quandot.musicplayer.feature.nowplaying.ui.buildColorSchemeNowPlayingPalette
import com.quandot.musicplayer.feature.nowplaying.ui.buildNowPlayingMiniThemeKey
import com.quandot.musicplayer.feature.nowplaying.ui.resolveControlsPalette
import com.quandot.musicplayer.feature.nowplaying.ui.resolveHudColors
import com.quandot.musicplayer.feature.nowplaying.ui.resolveLyricsAccentColor
import com.quandot.musicplayer.feature.nowplaying.ui.resolveMiniPlayerColorPalette
import com.quandot.musicplayer.feature.nowplaying.ui.resolveModernAccentScheme

// ═══ Test Suite ═══

class ThemeColorSchemeTest {

    @Test
    fun goldSchemesUseDefaultYellowPaletteAndExpectedContrast() {
        assertEquals(AppColorTheme.GOLD, AppColorTheme.DEFAULT)
        assertEquals(AppColorTheme.GOLD, AppColorTheme.fromPrefValue("gold"))
        assertEquals(AppColorTheme.COBALT, AppColorTheme.fromPrefValue("cobalt"))
        assertEquals(AppColorTheme.MONET, AppColorTheme.fromPrefValue("monet", sdkInt = Build.VERSION_CODES.S))
        assertEquals(AppColorTheme.GOLD, AppColorTheme.fromPrefValue("monet", sdkInt = Build.VERSION_CODES.R))
        assertEquals(AppColorTheme.GOLD, AppColorTheme.fromPrefValue("unknown"))
        assertEquals(AppColorTheme.GOLD, AppColorTheme.fromPrefValue(null))

        assertEquals(listOf(AppColorTheme.GOLD, AppColorTheme.COBALT), AppColorTheme.availableEntries(Build.VERSION_CODES.R))
        assertEquals(
            listOf(AppColorTheme.GOLD, AppColorTheme.COBALT, AppColorTheme.MONET),
            AppColorTheme.availableEntries(Build.VERSION_CODES.S),
        )
        assertFalse(AppColorTheme.MONET.isAvailable(Build.VERSION_CODES.R))
        assertTrue(AppColorTheme.MONET.isAvailable(Build.VERSION_CODES.S))

        assertEquals(0xFFEAC16C.toInt(), GOLD_DARK_COLOR_SCHEME.primary.toArgb())
        assertEquals(0xFF17130B.toInt(), GOLD_DARK_COLOR_SCHEME.surface.toArgb())
        assertEquals(0xFF17130B.toInt(), GOLD_DARK_COLOR_SCHEME.background.toArgb())
        assertTrue(GOLD_DARK_COLOR_SCHEME.primary.luminance() > GOLD_DARK_COLOR_SCHEME.onPrimary.luminance())
        assertTrue(GOLD_DARK_COLOR_SCHEME.onSurface.luminance() > GOLD_DARK_COLOR_SCHEME.surface.luminance())

        assertEquals(0xFF785A0B.toInt(), GOLD_LIGHT_COLOR_SCHEME.primary.toArgb())
        assertEquals(0xFFFFF8F2.toInt(), GOLD_LIGHT_COLOR_SCHEME.surface.toArgb())
        assertEquals(0xFFFFF8F2.toInt(), GOLD_LIGHT_COLOR_SCHEME.background.toArgb())
        assertTrue(GOLD_LIGHT_COLOR_SCHEME.onPrimary.luminance() > GOLD_LIGHT_COLOR_SCHEME.primary.luminance())
        assertTrue(GOLD_LIGHT_COLOR_SCHEME.surface.luminance() > GOLD_LIGHT_COLOR_SCHEME.onSurface.luminance())
    }

    @Test
    fun cobaltSchemesUseOceanBluePaletteAndExpectedContrast() {
        assertEquals(0xFFA5C8FF.toInt(), COBALT_DARK_COLOR_SCHEME.primary.toArgb())
        assertEquals(0xFF101418.toInt(), COBALT_DARK_COLOR_SCHEME.surface.toArgb())
        assertEquals(0xFF101418.toInt(), COBALT_DARK_COLOR_SCHEME.background.toArgb())
        assertTrue(COBALT_DARK_COLOR_SCHEME.primary.blue > COBALT_DARK_COLOR_SCHEME.primary.red)
        assertTrue(COBALT_DARK_COLOR_SCHEME.primary.luminance() > COBALT_DARK_COLOR_SCHEME.onPrimary.luminance())
        assertTrue(COBALT_DARK_COLOR_SCHEME.onSurface.luminance() > COBALT_DARK_COLOR_SCHEME.surface.luminance())

        assertEquals(0xFF1F5DA8.toInt(), COBALT_LIGHT_COLOR_SCHEME.primary.toArgb())
        assertEquals(0xFFF8F9FF.toInt(), COBALT_LIGHT_COLOR_SCHEME.surface.toArgb())
        assertEquals(0xFFF8F9FF.toInt(), COBALT_LIGHT_COLOR_SCHEME.background.toArgb())
        assertTrue(COBALT_LIGHT_COLOR_SCHEME.primary.blue > COBALT_LIGHT_COLOR_SCHEME.primary.red)
        assertTrue(COBALT_LIGHT_COLOR_SCHEME.onPrimary.luminance() > COBALT_LIGHT_COLOR_SCHEME.primary.luminance())
        assertTrue(COBALT_LIGHT_COLOR_SCHEME.surface.luminance() > COBALT_LIGHT_COLOR_SCHEME.onSurface.luminance())
    }

    @Test
    fun resolveBaseColorSchemeMapsAllColorThemeAndModeCombinations() {
        assertSame(GOLD_DARK_COLOR_SCHEME, resolveBaseColorScheme(AppColorTheme.GOLD, darkTheme = true))
        assertSame(GOLD_LIGHT_COLOR_SCHEME, resolveBaseColorScheme(AppColorTheme.GOLD, darkTheme = false))
        assertSame(COBALT_DARK_COLOR_SCHEME, resolveBaseColorScheme(AppColorTheme.COBALT, darkTheme = true))
        assertSame(COBALT_LIGHT_COLOR_SCHEME, resolveBaseColorScheme(AppColorTheme.COBALT, darkTheme = false))
    }

    @Test
    fun applyAmoledOverridesDisabledReturnsOriginalReference() {
        assertSame(GOLD_DARK_COLOR_SCHEME, applyAmoledOverrides(GOLD_DARK_COLOR_SCHEME, darkTheme = true, amoledMode = false))
        assertSame(GOLD_LIGHT_COLOR_SCHEME, applyAmoledOverrides(GOLD_LIGHT_COLOR_SCHEME, darkTheme = false, amoledMode = false))
        assertSame(COBALT_DARK_COLOR_SCHEME, applyAmoledOverrides(COBALT_DARK_COLOR_SCHEME, darkTheme = true, amoledMode = false))
        assertSame(COBALT_LIGHT_COLOR_SCHEME, applyAmoledOverrides(COBALT_LIGHT_COLOR_SCHEME, darkTheme = false, amoledMode = false))
    }

    @Test
    fun applyAmoledOverridesPreservesThemeAccentsWithPureBlackAndWhiteSurfaces() {
        val amoledGoldDark = applyAmoledOverrides(GOLD_DARK_COLOR_SCHEME, darkTheme = true, amoledMode = true)
        assertEquals(Color.Black, amoledGoldDark.background)
        assertEquals(Color.Black, amoledGoldDark.surface)
        assertEquals(Color.White, amoledGoldDark.onBackground)
        assertEquals(Color.White, amoledGoldDark.onSurface)
        assertEquals(GOLD_DARK_COLOR_SCHEME.primary, amoledGoldDark.primary)
        assertEquals(GOLD_DARK_COLOR_SCHEME.secondary, amoledGoldDark.secondary)
        assertEquals(GOLD_DARK_COLOR_SCHEME.tertiary, amoledGoldDark.tertiary)

        val amoledGoldLight = applyAmoledOverrides(GOLD_LIGHT_COLOR_SCHEME, darkTheme = false, amoledMode = true)
        assertEquals(Color.White, amoledGoldLight.background)
        assertEquals(Color.White, amoledGoldLight.surface)
        assertEquals(Color.Black, amoledGoldLight.onBackground)
        assertEquals(Color.Black, amoledGoldLight.onSurface)
        assertEquals(GOLD_LIGHT_COLOR_SCHEME.primary, amoledGoldLight.primary)
        assertEquals(GOLD_LIGHT_COLOR_SCHEME.secondary, amoledGoldLight.secondary)
        assertEquals(GOLD_LIGHT_COLOR_SCHEME.tertiary, amoledGoldLight.tertiary)

        val amoledCobaltDark = applyAmoledOverrides(COBALT_DARK_COLOR_SCHEME, darkTheme = true, amoledMode = true)
        assertEquals(Color.Black, amoledCobaltDark.background)
        assertEquals(COBALT_DARK_COLOR_SCHEME.primary, amoledCobaltDark.primary)
        assertEquals(COBALT_DARK_COLOR_SCHEME.secondary, amoledCobaltDark.secondary)

        val amoledCobaltLight = applyAmoledOverrides(COBALT_LIGHT_COLOR_SCHEME, darkTheme = false, amoledMode = true)
        assertEquals(Color.White, amoledCobaltLight.background)
        assertEquals(COBALT_LIGHT_COLOR_SCHEME.primary, amoledCobaltLight.primary)
        assertEquals(COBALT_LIGHT_COLOR_SCHEME.secondary, amoledCobaltLight.secondary)
    }

    @Test
    fun modernAccentFollowsMonochromeInkPolarityAndActiveColorTheme() {
        assertSame(GOLD_DARK_COLOR_SCHEME, resolveModernAccentScheme(Color.White, AppColorTheme.GOLD))
        assertSame(GOLD_LIGHT_COLOR_SCHEME, resolveModernAccentScheme(Color(0xFF141416), AppColorTheme.GOLD))
        assertSame(COBALT_DARK_COLOR_SCHEME, resolveModernAccentScheme(Color.White, AppColorTheme.COBALT))
        val purpleMonet = generateMonetSchemeBundle(0xFF7C3AED.toInt())
        val monetFallback = MonetFallbackPaletteSpec(
            darkScheme = purpleMonet.darkScheme,
            lightScheme = purpleMonet.lightScheme,
            isDarkTheme = true,
        )
        assertSame(
            purpleMonet.darkScheme,
            resolveModernAccentScheme(Color.White, AppColorTheme.MONET, monetFallback),
        )
        assertSame(
            purpleMonet.lightScheme,
            resolveModernAccentScheme(Color(0xFF141416), AppColorTheme.MONET, monetFallback),
        )
        val amoledMonetDark = applyAmoledOverrides(purpleMonet.darkScheme, darkTheme = true, amoledMode = true)
        assertEquals(Color.Black, amoledMonetDark.background)
        assertEquals(purpleMonet.darkScheme.primary, amoledMonetDark.primary)
        assertEquals(purpleMonet.darkScheme.primaryContainer, amoledMonetDark.primaryContainer)
    }

    @Test
    fun modernControlsAndHudUseAlbumMonetAndMonochromeOverDefaultTheme() {
        val classicPalette = buildColorSchemeNowPlayingPalette(GOLD_DARK_COLOR_SCHEME)
        val greenMonet = generateMonetSchemeBundle(0xFF16A34A.toInt())

        val controlsPalette = resolveControlsPalette(
            classicPalette = classicPalette,
            colorTheme = AppColorTheme.GOLD,
            monet = greenMonet,
            isModernStyle = true,
            hasAmbientColor = true,
            controlsBgArgb = 0xFF102015.toInt(),
            landscapeIsDarkAmbient = null,
            isLandscape = false,
        )
        assertTrue(controlsPalette.playButtonContainerColor.green > controlsPalette.playButtonContainerColor.red)
        assertTrue(
            controlsPalette.playButtonContainerColor != GOLD_DARK_COLOR_SCHEME.primary,
        )

        val monoBundle = generateMonetSchemeBundle(0xFF888888.toInt())
        val darkMonoPalette = resolveControlsPalette(
            classicPalette = classicPalette,
            colorTheme = AppColorTheme.GOLD,
            monet = monoBundle,
            isModernStyle = true,
            hasAmbientColor = true,
            controlsBgArgb = 0xFF181818.toInt(),
            landscapeIsDarkAmbient = null,
            isLandscape = false,
        )
        assertEquals(Color.White, darkMonoPalette.playButtonContainerColor)
        assertTrue(
            contrastRatio(
                darkMonoPalette.accentColor.toArgb(),
                darkMonoPalette.activePillContainerColor.copy(alpha = 1f).toArgb(),
            ) >= 4.5,
        )

        val hudColors = resolveHudColors(
            isLandscape = true,
            isModernStyle = true,
            hasAmbientColor = true,
            isDarkTheme = true,
            fallbackScheme = GOLD_DARK_COLOR_SCHEME,
            classicPalette = classicPalette,
            monetScheme = greenMonet.darkScheme,
            isMonochromeMonet = false,
            renderCaps = UiRenderCapabilities(),
        )
        assertEquals(greenMonet.darkScheme.primary, hudColors.palette.playButtonContainerColor)
        assertEquals(greenMonet.darkScheme.outlineVariant, hudColors.borderColor)

        val classicHudColors = resolveHudColors(
            isLandscape = true,
            isModernStyle = false,
            hasAmbientColor = false,
            isDarkTheme = true,
            fallbackScheme = GOLD_DARK_COLOR_SCHEME,
            classicPalette = classicPalette,
            monetScheme = greenMonet.darkScheme,
            isMonochromeMonet = false,
            renderCaps = UiRenderCapabilities(),
        )
        assertEquals(greenMonet.darkScheme.primary, classicHudColors.palette.playButtonContainerColor)

        val lightClassicPalette = buildColorSchemeNowPlayingPalette(
            colorScheme = greenMonet.lightScheme,
            isDarkTheme = false,
            useSecondarySurface = true,
        )
        val classicFluidPalette = resolveControlsPalette(
            classicPalette = lightClassicPalette,
            colorTheme = AppColorTheme.GOLD,
            monet = greenMonet,
            isModernStyle = false,
            isAudioFluidActive = true,
            hasAmbientColor = true,
            controlsBgArgb = 0xFF101815.toInt(),
            landscapeIsDarkAmbient = true,
            isLandscape = true,
        )
        assertEquals(Color.White, classicFluidPalette.primaryContentColor)

        val classicFluidHud = resolveHudColors(
            isLandscape = true,
            isModernStyle = false,
            isAudioFluidActive = true,
            hasAmbientColor = true,
            isDarkTheme = false,
            fallbackScheme = GOLD_LIGHT_COLOR_SCHEME,
            classicPalette = lightClassicPalette,
            monetScheme = greenMonet.lightScheme,
            isMonochromeMonet = false,
            renderCaps = UiRenderCapabilities(),
        )
        assertTrue(classicFluidHud.containerColor.alpha < 1f)
        assertTrue(
            "Landscape HUD surface must always stay dark even in light theme",
            relativeLuminance(classicFluidHud.containerColor.copy(alpha = 1f).toArgb()) < 0.15,
        )
        assertTrue(
            contrastRatio(
                classicFluidHud.palette.primaryContentColor.toArgb(),
                classicFluidHud.containerColor.copy(alpha = 1f).toArgb(),
            ) >= MONET_MIN_TEXT_CONTRAST,
        )

        val lightThemeClassicHud = resolveHudColors(
            isLandscape = true,
            isModernStyle = false,
            hasAmbientColor = false,
            isDarkTheme = false,
            fallbackScheme = GOLD_LIGHT_COLOR_SCHEME,
            classicPalette = lightClassicPalette,
            monetScheme = null,
            isMonochromeMonet = false,
            renderCaps = UiRenderCapabilities(),
        )
        assertTrue(relativeLuminance(lightThemeClassicHud.containerColor.toArgb()) < 0.15)
        assertTrue(
            contrastRatio(
                lightThemeClassicHud.palette.primaryContentColor.toArgb(),
                lightThemeClassicHud.containerColor.toArgb(),
            ) >= MONET_MIN_TEXT_CONTRAST,
        )
    }

    @Test
    fun classicSecondarySurfacePaletteUsesMonetWithHighContrastAndDistinctChips() {
        val blueMonet = generateMonetSchemeBundle(0xFF1D4ED8.toInt())
        for ((scheme, isDark) in listOf(blueMonet.darkScheme to true, blueMonet.lightScheme to false)) {
            val classicPalette = buildColorSchemeNowPlayingPalette(
                colorScheme = scheme,
                isDarkTheme = isDark,
                useSecondarySurface = true,
            )
            assertEquals(scheme.onSecondaryContainer, classicPalette.primaryContentColor)
            assertTrue(classicPalette.chipContainerColor != scheme.secondaryContainer)
            assertTrue(classicPalette.inactiveTrackColor != scheme.secondaryContainer)
            assertEquals(classicPalette.chipContainerColor, classicPalette.topBarButtonContainerColor)
            assertEquals(scheme.onSecondaryContainer, classicPalette.topBarButtonContentColor)
            assertTrue(
                contrastRatio(
                    classicPalette.primaryContentColor.toArgb(),
                    scheme.secondaryContainer.toArgb(),
                ) >= 4.5,
            )
            assertTrue(
                contrastRatio(
                    classicPalette.playButtonContainerColor.toArgb(),
                    scheme.secondaryContainer.toArgb(),
                ) >= 4.5,
            )
        }
    }

    @Test
    fun modernControlsPalettePreventsSinkingOnLightSilverDarkTealAndOceanBlueBackdrops() {
        val classicPalette = buildColorSchemeNowPlayingPalette(GOLD_DARK_COLOR_SCHEME)
        val lightAndDarkScenarios = listOf(
            Triple(0xFFDCE0EB.toInt(), generateMonetSchemeBundle(0xFFDCE0EB.toInt(), forceMonochrome = true), false),
            Triple(0xFF172328.toInt(), generateMonetSchemeBundle(0xFF287D96.toInt()), true),
            Triple(0xFFFDE047.toInt(), generateMonetSchemeBundle(0xFFFACC15.toInt()), false),
        )
        for ((bgArgb, bundle, expectDarkBg) in lightAndDarkScenarios) {
            val palette = resolveControlsPalette(
                classicPalette = classicPalette,
                colorTheme = AppColorTheme.GOLD,
                monet = bundle,
                isModernStyle = true,
                hasAmbientColor = true,
                controlsBgArgb = bgArgb,
                landscapeIsDarkAmbient = null,
                isLandscape = false,
            )
            assertTrue(contrastRatio(palette.primaryContentColor.toArgb(), bgArgb) >= MONET_MIN_TEXT_CONTRAST)
            assertTrue(contrastRatio(palette.playButtonContainerColor.toArgb(), bgArgb) >= MONET_MIN_ACCENT_CONTRAST)
            assertTrue(
                contrastRatio(
                    palette.playButtonContentColor.toArgb(),
                    palette.playButtonContainerColor.toArgb(),
                ) >= MONET_MIN_TEXT_CONTRAST,
            )
            assertTrue(contrastRatio(palette.accentColor.toArgb(), bgArgb) >= MONET_MIN_ACCENT_CONTRAST)

            val compositedChip = blendArgbOver(palette.chipContainerColor.toArgb(), bgArgb)
            val minChipRatio = if (expectDarkBg) MONET_MIN_CHIP_DARK_CONTRAST else MONET_MIN_CHIP_LIGHT_CONTRAST
            assertTrue(
                "Expected chip contrast >= $minChipRatio on 0x${bgArgb.toUInt().toString(16)}, got ${contrastRatio(compositedChip, bgArgb)}",
                contrastRatio(compositedChip, bgArgb) >= minChipRatio,
            )
            assertTrue(contrastRatio(palette.chipContentColor.toArgb(), compositedChip) >= MONET_MIN_TEXT_CONTRAST)

            val compositedTop = blendArgbOver(palette.topBarButtonContainerColor.toArgb(), bgArgb)
            assertTrue(contrastRatio(compositedTop, bgArgb) >= minChipRatio)
            assertTrue(contrastRatio(palette.topBarButtonContentColor.toArgb(), compositedTop) >= MONET_MIN_TEXT_CONTRAST)

            assertTrue(
                contrastRatio(
                    palette.accentColor.toArgb(),
                    palette.activePillContainerColor.copy(alpha = 1f).toArgb(),
                ) >= MONET_MIN_TEXT_CONTRAST,
            )
            val bgLum = relativeLuminance(bgArgb)
            assertTrue(if (expectDarkBg) bgLum <= 0.46 else bgLum > 0.46)
        }

        val oceanBlueScenarios = listOf(
            0xFF5890E8.toInt() to generateMonetSchemeBundle(0xFF1D6CE0.toInt()),
            0xFF5C93B9.toInt() to generateMonetSchemeBundle(0xFF2873A3.toInt()),
        )
        for ((bgArgb, bundle) in oceanBlueScenarios) {
            val palette = resolveControlsPalette(
                classicPalette = classicPalette,
                colorTheme = AppColorTheme.GOLD,
                monet = bundle,
                isModernStyle = true,
                hasAmbientColor = true,
                controlsBgArgb = bgArgb,
                landscapeIsDarkAmbient = null,
                isLandscape = false,
            )
            assertEquals(Color.White, palette.primaryContentColor)
            assertTrue(contrastRatio(palette.playButtonContainerColor.toArgb(), bgArgb) >= 3.0)
            assertTrue(
                contrastRatio(
                    palette.playButtonContentColor.toArgb(),
                    palette.playButtonContainerColor.toArgb(),
                ) >= MONET_MIN_TEXT_CONTRAST,
            )
            val compositedChip = blendArgbOver(palette.chipContainerColor.toArgb(), bgArgb)
            assertTrue(contrastRatio(compositedChip, bgArgb) >= MONET_MIN_CHIP_DARK_CONTRAST)
            assertTrue(contrastRatio(palette.chipContentColor.toArgb(), compositedChip) >= MONET_MIN_TEXT_CONTRAST)
            assertTrue(relativeLuminance(palette.chipContentColor.toArgb()) > 0.5)
        }

        val roseMonet = generateMonetSchemeBundle(0xFFD96A72.toInt())
        val mediumDarkSlateBg = 0xFF535154.toInt()
        val mediumDarkPalette = resolveControlsPalette(
            classicPalette = classicPalette,
            colorTheme = AppColorTheme.GOLD,
            monet = roseMonet,
            isModernStyle = true,
            hasAmbientColor = true,
            controlsBgArgb = mediumDarkSlateBg,
            landscapeIsDarkAmbient = null,
            isLandscape = false,
        )
        val compositedMediumDarkChip = blendArgbOver(mediumDarkPalette.chipContainerColor.toArgb(), mediumDarkSlateBg)
        assertEquals(Color.White, mediumDarkPalette.primaryContentColor)
        assertTrue(contrastRatio(compositedMediumDarkChip, mediumDarkSlateBg) >= MONET_MIN_CHIP_DARK_CONTRAST)
        assertTrue(relativeLuminance(compositedMediumDarkChip) < relativeLuminance(mediumDarkSlateBg))
        assertTrue(contrastRatio(mediumDarkPalette.chipContentColor.toArgb(), compositedMediumDarkChip) >= MONET_MIN_TEXT_CONTRAST)
        assertTrue(relativeLuminance(mediumDarkPalette.chipContentColor.toArgb()) > 0.65)
    }

    @Test
    fun albumDetailClassicThemeMatchesClassicNowPlayingAndPreservesContrast() {
        val chromaticMonet = generateMonetSchemeBundle(0xFF1D4ED8.toInt())
        val monochromeMonet = generateMonetSchemeBundle(0xFF444444.toInt())

        for (monet in listOf(chromaticMonet, monochromeMonet)) {
            val cases = listOf(
                Triple(monet.darkScheme, true, GOLD_DARK_COLOR_SCHEME),
                Triple(monet.lightScheme, false, GOLD_LIGHT_COLOR_SCHEME),
            )
            for ((expectedScheme, isDark, fallback) in cases) {
                val standardTheme = resolveAlbumDetailClassicTheme(
                    monet = monet,
                    fallbackColorScheme = fallback,
                    isDarkTheme = isDark,
                    amoledMode = false,
                )
                assertEquals(expectedScheme, standardTheme.colorScheme)
                assertEquals(expectedScheme.secondaryContainer, standardTheme.surfaceColor)
                assertTrue(standardTheme.chipContainerColor != standardTheme.surfaceColor)
                assertTrue(standardTheme.dividerColor != standardTheme.surfaceColor)
                assertEquals(expectedScheme.primary, standardTheme.currentBadgeContainerColor)

                val surfaceArgb = standardTheme.surfaceColor.toArgb()
                val compositedChip = blendArgbOver(standardTheme.chipContainerColor.toArgb(), surfaceArgb)
                assertTrue(contrastRatio(standardTheme.primaryInk.toArgb(), surfaceArgb) >= MONET_MIN_TEXT_CONTRAST)
                assertTrue(contrastRatio(standardTheme.chipContentColor.toArgb(), compositedChip) >= MONET_MIN_TEXT_CONTRAST)
                assertTrue(
                    contrastRatio(
                        standardTheme.currentBadgeContentColor.toArgb(),
                        standardTheme.currentBadgeContainerColor.toArgb(),
                    ) >= MONET_MIN_TEXT_CONTRAST,
                )

                val amoledTheme = resolveAlbumDetailClassicTheme(
                    monet = monet,
                    fallbackColorScheme = fallback,
                    isDarkTheme = isDark,
                    amoledMode = true,
                )
                assertEquals(if (isDark) Color.Black else Color.White, amoledTheme.surfaceColor)
                assertEquals(amoledTheme.colorScheme.surfaceContainerHigh, amoledTheme.chipContainerColor)
                assertEquals(amoledTheme.colorScheme.primaryContainer, amoledTheme.currentBadgeContainerColor)
                val amoledSurfaceArgb = amoledTheme.surfaceColor.toArgb()
                val amoledChipArgb = blendArgbOver(amoledTheme.chipContainerColor.toArgb(), amoledSurfaceArgb)
                assertTrue(contrastRatio(amoledTheme.primaryInk.toArgb(), amoledSurfaceArgb) >= MONET_MIN_TEXT_CONTRAST)
                assertTrue(contrastRatio(amoledTheme.chipContentColor.toArgb(), amoledChipArgb) >= MONET_MIN_TEXT_CONTRAST)
            }
        }

        for ((fallback, isDark) in listOf(GOLD_DARK_COLOR_SCHEME to true, GOLD_LIGHT_COLOR_SCHEME to false)) {
            val fallbackTheme = resolveAlbumDetailClassicTheme(
                monet = null,
                fallbackColorScheme = fallback,
                isDarkTheme = isDark,
                amoledMode = false,
            )
            assertEquals(fallback, fallbackTheme.colorScheme)
            assertEquals(fallback.secondaryContainer, fallbackTheme.surfaceColor)
            assertEquals(fallback.primary, fallbackTheme.currentBadgeContainerColor)
            assertTrue(
                contrastRatio(fallbackTheme.primaryInk.toArgb(), fallbackTheme.surfaceColor.toArgb()) >= MONET_MIN_TEXT_CONTRAST,
            )
        }
    }

    @Test
    fun miniPlayerSharedColorsMatchNowPlayingStylesAndPreserveContrast() {
        val samplePixels = listOf(
            0xFF14282E.toInt() to true,
            0xFF3A76E2.toInt() to true,
            0xFFDCE1EB.toInt() to false,
            0xFF555555.toInt() to true,
        )

        for ((argb, expectWhiteInkOnModern) in samplePixels) {
            val albumPalette = AlbumColorExtractor.extractFromPixels(IntArray(64) { argb })
            val portraitModern = resolveMiniPlayerColorPalette(
                albumPalette = albumPalette,
                isModernStyle = true,
                isAudioFluidActive = false,
                isLandscape = false,
                isDarkTheme = true,
                amoledMode = false,
                colorTheme = AppColorTheme.GOLD,
                monetFallback = null,
                hostColorScheme = GOLD_DARK_COLOR_SCHEME,
            )
            assertEquals(albumPalette.edges.bottomArgb, portraitModern.cardBgColor.toArgb())
            if (expectWhiteInkOnModern) {
                assertEquals(Color.White, portraitModern.primaryInkColor)
            } else {
                assertTrue(portraitModern.primaryInkColor != Color.White)
            }
            val modernBgArgb = portraitModern.cardBgColor.toArgb()
            val modernFillArgb = blendArgbOver(portraitModern.progressFillColor.toArgb(), modernBgArgb)
            assertTrue(contrastRatio(modernFillArgb, modernBgArgb) >= 1.20)
            assertTrue(contrastRatio(portraitModern.primaryInkColor.toArgb(), modernFillArgb) >= MONET_MIN_TEXT_CONTRAST)

            val landscapeModern = resolveMiniPlayerColorPalette(
                albumPalette = albumPalette,
                isModernStyle = true,
                isAudioFluidActive = false,
                isLandscape = true,
                isDarkTheme = false,
                amoledMode = false,
                colorTheme = AppColorTheme.GOLD,
                monetFallback = null,
                hostColorScheme = GOLD_LIGHT_COLOR_SCHEME,
            )
            assertEquals(
                sampleLandscapeBackdropArgb(albumPalette.landscapeEdges, xFraction = 0.72f, yFraction = 0.50f),
                landscapeModern.cardBgColor.toArgb(),
            )
            val landBgArgb = landscapeModern.cardBgColor.toArgb()
            val landFillArgb = blendArgbOver(landscapeModern.progressFillColor.toArgb(), landBgArgb)
            assertTrue(contrastRatio(landFillArgb, landBgArgb) >= 1.20)
            assertTrue(contrastRatio(landscapeModern.primaryInkColor.toArgb(), landFillArgb) >= MONET_MIN_TEXT_CONTRAST)

            val fluidLandscape = resolveMiniPlayerColorPalette(
                albumPalette = albumPalette,
                isModernStyle = true,
                isAudioFluidActive = true,
                isLandscape = true,
                isDarkTheme = true,
                amoledMode = true,
                colorTheme = AppColorTheme.GOLD,
                monetFallback = null,
                hostColorScheme = GOLD_DARK_COLOR_SCHEME,
            )
            assertEquals(albumPalette.fluid.bgArgb, fluidLandscape.cardBgColor.toArgb())
            val fluidBgArgb = fluidLandscape.cardBgColor.toArgb()
            val fluidFillArgb = blendArgbOver(fluidLandscape.progressFillColor.toArgb(), fluidBgArgb)
            assertTrue(contrastRatio(fluidFillArgb, fluidBgArgb) >= 1.20)
            assertTrue(contrastRatio(fluidLandscape.primaryInkColor.toArgb(), fluidFillArgb) >= MONET_MIN_TEXT_CONTRAST)

            for ((isDark, fallbackScheme) in listOf(true to GOLD_DARK_COLOR_SCHEME, false to GOLD_LIGHT_COLOR_SCHEME)) {
                val expectedClassicScheme = if (isDark) albumPalette.monet.darkScheme else albumPalette.monet.lightScheme
                val classicStandard = resolveMiniPlayerColorPalette(
                    albumPalette = albumPalette,
                    isModernStyle = false,
                    isAudioFluidActive = false,
                    isLandscape = false,
                    isDarkTheme = isDark,
                    amoledMode = false,
                    colorTheme = AppColorTheme.GOLD,
                    monetFallback = null,
                    hostColorScheme = fallbackScheme,
                )
                assertEquals(expectedClassicScheme.secondaryContainer, classicStandard.cardBgColor)
                val classicBgArgb = classicStandard.cardBgColor.toArgb()
                val classicFillArgb = blendArgbOver(classicStandard.progressFillColor.toArgb(), classicBgArgb)
                assertTrue(contrastRatio(classicStandard.primaryInkColor.toArgb(), classicBgArgb) >= MONET_MIN_TEXT_CONTRAST)
                assertTrue(contrastRatio(classicFillArgb, classicBgArgb) >= 1.20)
                assertTrue(contrastRatio(classicStandard.primaryInkColor.toArgb(), classicFillArgb) >= MONET_MIN_TEXT_CONTRAST)

                val classicAmoled = resolveMiniPlayerColorPalette(
                    albumPalette = albumPalette,
                    isModernStyle = false,
                    isAudioFluidActive = false,
                    isLandscape = false,
                    isDarkTheme = isDark,
                    amoledMode = true,
                    colorTheme = AppColorTheme.GOLD,
                    monetFallback = null,
                    hostColorScheme = fallbackScheme,
                )
                assertTrue(classicAmoled.cardBgColor != (if (isDark) Color.Black else Color.White))
                val amoledBgArgb = classicAmoled.cardBgColor.toArgb()
                val amoledFillArgb = blendArgbOver(classicAmoled.progressFillColor.toArgb(), amoledBgArgb)
                assertTrue(contrastRatio(classicAmoled.primaryInkColor.toArgb(), amoledBgArgb) >= MONET_MIN_TEXT_CONTRAST)
                assertTrue(contrastRatio(amoledFillArgb, amoledBgArgb) >= 1.20)
                assertTrue(contrastRatio(classicAmoled.primaryInkColor.toArgb(), amoledFillArgb) >= MONET_MIN_TEXT_CONTRAST)
            }
        }

        assertEquals(
            defaultMiniPlayerColorPalette(GOLD_DARK_COLOR_SCHEME, isDarkTheme = true),
            resolveMiniPlayerColorPalette(
                albumPalette = null,
                isModernStyle = true,
                isAudioFluidActive = false,
                isLandscape = false,
                isDarkTheme = true,
                amoledMode = false,
                colorTheme = AppColorTheme.GOLD,
                monetFallback = null,
                hostColorScheme = GOLD_DARK_COLOR_SCHEME,
            ),
        )
    }

    @Test
    fun nowPlayingSharedColorBridgeAndMiniThemeKeyDistinguishConfigurations() {
        val baseKey = buildNowPlayingMiniThemeKey(
            songColorKey = "1_alb1_GOLD_0",
            isModernStyle = true,
            isAudioFluidActive = false,
            isLandscape = false,
            isDarkTheme = true,
            amoledMode = false,
        )
        assertTrue(
            baseKey != buildNowPlayingMiniThemeKey(
                songColorKey = "1_alb1_GOLD_0",
                isModernStyle = false,
                isAudioFluidActive = false,
                isLandscape = false,
                isDarkTheme = true,
                amoledMode = false,
            ),
        )
        assertTrue(
            baseKey != buildNowPlayingMiniThemeKey(
                songColorKey = "1_alb1_GOLD_0",
                isModernStyle = true,
                isAudioFluidActive = true,
                isLandscape = true,
                isDarkTheme = true,
                amoledMode = false,
            ),
        )
        assertTrue(
            baseKey != buildNowPlayingMiniThemeKey(
                songColorKey = "1_alb1_GOLD_0",
                isModernStyle = true,
                isAudioFluidActive = false,
                isLandscape = false,
                isDarkTheme = false,
                amoledMode = true,
            ),
        )

        val bridge = NowPlayingSharedColorBridge()
        assertNull(bridge.snapshot)
        val initialPalette = defaultMiniPlayerColorPalette(GOLD_DARK_COLOR_SCHEME, isDarkTheme = true)
        val firstSnapshot = NowPlayingSharedMiniThemeSnapshot(configKey = baseKey, miniColors = initialPalette)
        bridge.publishIfChanged(firstSnapshot)
        assertEquals(firstSnapshot, bridge.snapshot)

        val secondPalette = defaultMiniPlayerColorPalette(GOLD_LIGHT_COLOR_SCHEME, isDarkTheme = false)
        val secondSnapshot = NowPlayingSharedMiniThemeSnapshot(configKey = "1_alb2_GOLD_0|0|0|0|0|0", miniColors = secondPalette)
        bridge.publishIfChanged(secondSnapshot)
        assertEquals(secondSnapshot, bridge.snapshot)
    }

    @Test
    fun portraitQueueAccentColorAdaptsWhenCenterBackdropPolarityDiffersFromBottom() {
        val monoBundle = generateMonetSchemeBundle(0xFF202020.toInt(), forceMonochrome = true)
        val darkBottomAccent = Color.White
        val lightCenterBg = 0xFFF7F7F7.toInt()
        val adaptedAccent = resolveLyricsAccentColor(
            fallback = darkBottomAccent,
            colorTheme = AppColorTheme.GOLD,
            monet = monoBundle,
            monetFallback = null,
            isModernStyle = true,
            isAudioFluidActive = false,
            hasAmbientColor = true,
            lyricsBgArgb = lightCenterBg,
            isLandscape = false,
        )
        assertTrue(adaptedAccent != Color.White)
        assertTrue(contrastRatio(adaptedAccent.toArgb(), lightCenterBg) >= MONET_MIN_ACCENT_CONTRAST)

        val landscapeAccent = resolveLyricsAccentColor(
            fallback = darkBottomAccent,
            colorTheme = AppColorTheme.GOLD,
            monet = monoBundle,
            monetFallback = null,
            isModernStyle = true,
            isAudioFluidActive = false,
            hasAmbientColor = true,
            lyricsBgArgb = lightCenterBg,
            isLandscape = true,
        )
        assertEquals(darkBottomAccent, landscapeAccent)
    }

    @Test
    fun albumDetailEntryFadeUsesHostSurfaceInitiallyAndRevealsImmediatelyOnlyWhenExpected() {
        val hostSurface = Color(0xFF141310)
        val albumSurface = Color(0xFF2C3E50)

        assertEquals(
            hostSurface,
            resolveAlbumDetailInitialSurfaceColor(
                hasCompletedEntryFade = false,
                resolvedSurfaceColor = albumSurface,
                hostSurfaceColor = hostSurface,
            ),
        )
        assertEquals(
            albumSurface,
            resolveAlbumDetailInitialSurfaceColor(
                hasCompletedEntryFade = true,
                resolvedSurfaceColor = albumSurface,
                hostSurfaceColor = hostSurface,
            ),
        )

        assertFalse(
            shouldUseImmediateAlbumEntryReveal(
                animateEntryFade = true,
                animationsEnabled = true,
                hasResolvedPalette = false,
            ),
        )
        assertTrue(
            shouldUseImmediateAlbumEntryReveal(
                animateEntryFade = true,
                animationsEnabled = true,
                hasResolvedPalette = true,
            ),
        )
        assertTrue(
            shouldUseImmediateAlbumEntryReveal(
                animateEntryFade = false,
                animationsEnabled = true,
                hasResolvedPalette = false,
            ),
        )
        assertTrue(
            shouldUseImmediateAlbumEntryReveal(
                animateEntryFade = true,
                animationsEnabled = false,
                hasResolvedPalette = false,
            ),
        )
    }
}
