/** GpuOptimizationHelpersTest — Unit tests for vertical feather curve and smooth clock gating. */
package com.quandot.musicplayer.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.core.designsystem.color.shouldCacheResolvedAlbumPalette
import com.quandot.musicplayer.core.designsystem.components.lyrics.shouldPublishSmoothClockTick

import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricWord

// ═══ Unit Tests ═══
class GpuOptimizationHelpersTest {

    @Test
    fun buildVerticalFeatherGradientColorsAndStops_producesMonotonicStopsAndTransparentEdges() {
        val spec = VerticalFeatherSpec(fadeEndFrac = 0.26f, steps = 12, useQuintic = true)
        val (colors, stops) = buildVerticalFeatherGradientColorsAndStops(
            containerHeightPx = 1080f,
            clearMarginPx = 9f,
            spec = spec,
        )
        assertEquals(colors.size, stops.size)
        assertEquals(0, colors.first())
        assertEquals(0, colors.last())
        assertEquals(0f, stops.first(), 0.0001f)
        assertEquals(1f, stops.last(), 0.0001f)
        for (i in 1 until stops.size) {
            assertTrue("stops must be non-decreasing at $i", stops[i] >= stops[i - 1])
        }
    }

    @Test
    fun shouldPublishSmoothClockTick_skipsFarGapsAndPublishesNearWords() {
        val doc = LyricDocument(
            lines = listOf(
                LyricLine(
                    startMs = 20_000L,
                    endMs = 24_000L,
                    text = "Hello world",
                    words = listOf(
                        LyricWord(20_000L, 22_000L, "Hello "),
                        LyricWord(22_000L, 24_000L, "world"),
                    ),
                ),
            ),
            source = LyricSource.SIDECAR_LRC,
            isWordSynced = true,
        )
        assertFalse(shouldPublishSmoothClockTick(targetPosMs = 5_016L, currentSmoothMs = 5_000L, lyrics = doc, hasInterludeDots = false))
        assertTrue(shouldPublishSmoothClockTick(targetPosMs = 5_260L, currentSmoothMs = 5_000L, lyrics = doc, hasInterludeDots = false))
        assertTrue(shouldPublishSmoothClockTick(targetPosMs = 5_016L, currentSmoothMs = 5_000L, lyrics = doc, hasInterludeDots = true))
        assertTrue(shouldPublishSmoothClockTick(targetPosMs = 19_000L, currentSmoothMs = 18_984L, lyrics = doc, hasInterludeDots = false))
        assertTrue(shouldPublishSmoothClockTick(targetPosMs = 21_500L, currentSmoothMs = 21_484L, lyrics = doc, hasInterludeDots = false))
        assertFalse(shouldPublishSmoothClockTick(targetPosMs = 21_500L, currentSmoothMs = 21_500L, lyrics = doc, hasInterludeDots = false))
    }

    @Test
    fun singlePassFeatheredCrossfade_preservesExactMaskAlphaAcrossAllProgressSteps() {
        val specs = listOf(
            VerticalFeatherSpec(fadeEndFrac = 0.14f, steps = 6, useQuintic = false),
            VerticalFeatherSpec(fadeEndFrac = 0.26f, steps = 12, useQuintic = true),
        )
        val progressSteps = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        val sampleYs = floatArrayOf(0f, 8f, 45f, 120f, 540f, 960f, 1035f, 1080f)
        for (spec in specs) {
            for (y in sampleYs) {
                val expectedMask = evalSinglePassVerticalFeatherMask(
                    yPx = y,
                    containerHeightPx = 1080f,
                    clearMarginPx = 9f,
                    spec = spec,
                )
                for (progress in progressSteps) {
                    val actualAlpha = evalSinglePassFeatheredCrossfadeAlpha(expectedMask, progress)
                    assertEquals(
                        "Mask alpha must remain invariant at y=$y t=$progress",
                        expectedMask,
                        actualAlpha,
                        1e-6f,
                    )
                }
            }
        }
    }

    @Test
    fun shouldHoldPreviousArtwork_preventsEmptyFlashOnlyWhileDecoding() {
        assertTrue(
            shouldHoldPreviousArtwork(
                holdPreviousWhileLoading = true,
                isKnownMissing = false,
                loadResolvedEmpty = false,
                hasSameKeyBackdrop = false,
                hasPreviousBitmap = true,
            ),
        )
        assertFalse(
            shouldHoldPreviousArtwork(
                holdPreviousWhileLoading = false,
                isKnownMissing = false,
                loadResolvedEmpty = false,
                hasSameKeyBackdrop = false,
                hasPreviousBitmap = true,
            ),
        )
        assertFalse(
            shouldHoldPreviousArtwork(
                holdPreviousWhileLoading = true,
                isKnownMissing = true,
                loadResolvedEmpty = false,
                hasSameKeyBackdrop = false,
                hasPreviousBitmap = true,
            ),
        )
        assertFalse(
            shouldHoldPreviousArtwork(
                holdPreviousWhileLoading = true,
                isKnownMissing = false,
                loadResolvedEmpty = true,
                hasSameKeyBackdrop = false,
                hasPreviousBitmap = true,
            ),
        )
        assertFalse(
            shouldHoldPreviousArtwork(
                holdPreviousWhileLoading = true,
                isKnownMissing = false,
                loadResolvedEmpty = false,
                hasSameKeyBackdrop = true,
                hasPreviousBitmap = true,
            ),
        )
    }

    @Test
    fun shouldCacheResolvedAlbumPalette_skipsTransientNullButCachesValidOrConfirmedMissing() {
        assertTrue(shouldCacheResolvedAlbumPalette(hasValidBitmap = true, isKnownMissing = false))
        assertTrue(shouldCacheResolvedAlbumPalette(hasValidBitmap = false, isKnownMissing = true))
        assertTrue(shouldCacheResolvedAlbumPalette(hasValidBitmap = true, isKnownMissing = true))
        assertFalse(shouldCacheResolvedAlbumPalette(hasValidBitmap = false, isKnownMissing = false))
    }
}
