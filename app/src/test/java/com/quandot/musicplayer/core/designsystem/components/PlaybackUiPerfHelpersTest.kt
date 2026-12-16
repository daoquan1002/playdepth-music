/**
 * PlaybackUiPerfHelpersTest — Unit tests for pure UI rendering & cache performance helpers.
 *
 * @remarks
 * Verifies empty-cover fallback resource selection, 512px raster bounds, and equalizer waveform
 * phase oscillation bounds.
 *
 * @see EmptyCoverRasterCache
 * @see QueueEqualizerIndicator
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

// Internal modules
import com.quandot.musicplayer.R

// ═══ Unit Tests ═══
class PlaybackUiPerfHelpersTest {

    @Test
    fun emptyCoverFallbackHelpers_matchDarkAndLightDrawablesAndPlaceholders() {
        assertEquals(R.drawable.ic_cover_empty, resolveEmptyCoverDrawableRes(isDarkTheme = true))
        assertEquals(R.drawable.ic_cover_empty_light, resolveEmptyCoverDrawableRes(isDarkTheme = false))

        val darkPlaceholder = resolveEmptyCoverPlaceholderColor(isDarkTheme = true)
        val lightPlaceholder = resolveEmptyCoverPlaceholderColor(isDarkTheme = false)
        assertNotEquals(darkPlaceholder, lightPlaceholder)
        assertEquals(1f, darkPlaceholder.alpha, 0.001f)
        assertEquals(1f, lightPlaceholder.alpha, 0.001f)
        assertEquals(512, EMPTY_COVER_RASTER_SIZE_PX)
    }

    @Test
    fun computeEqualizerBarFraction_oscillatesSmoothlyBetweenBounds() {
        val atZero = computeEqualizerBarFraction(elapsedSec = 0f, halfPeriodSec = 0.5f, from = 0.2f, to = 0.9f)
        val atMid = computeEqualizerBarFraction(elapsedSec = 0.25f, halfPeriodSec = 0.5f, from = 0.2f, to = 0.9f)
        val atPeak = computeEqualizerBarFraction(elapsedSec = 0.5f, halfPeriodSec = 0.5f, from = 0.2f, to = 0.9f)
        val atReturn = computeEqualizerBarFraction(elapsedSec = 1.0f, halfPeriodSec = 0.5f, from = 0.2f, to = 0.9f)

        assertEquals(0.2f, atZero, 0.001f)
        assertEquals(0.55f, atMid, 0.01f)
        assertEquals(0.9f, atPeak, 0.001f)
        assertEquals(0.2f, atReturn, 0.001f)
    }
}
