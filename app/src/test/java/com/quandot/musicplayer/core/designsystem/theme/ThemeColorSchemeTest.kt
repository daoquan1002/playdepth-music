/** ThemeColorSchemeTest — Unit tests for Gold and Cobalt Material 3 color schemes and AMOLED overrides. */
package com.quandot.musicplayer.core.designsystem.theme

import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import com.quandot.musicplayer.core.designsystem.color.MonetFallbackPaletteSpec
import com.quandot.musicplayer.core.designsystem.color.contrastRatio
import com.quandot.musicplayer.core.designsystem.color.generateMonetSchemeBundle
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.feature.nowplaying.ui.buildColorSchemeNowPlayingPalette
import com.quandot.musicplayer.feature.nowplaying.ui.resolveControlsPalette
import com.quandot.musicplayer.feature.nowplaying.ui.resolveHudColors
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
}
