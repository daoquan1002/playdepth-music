/** NowPlayingVisualSyncTest — Unit tests for portrait slot math, atomic visual sync, and spam-skip fade gating. */
package com.quandot.musicplayer.feature.nowplaying.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══

class NowPlayingVisualSyncTest {

    @Test
    fun `resolveNextRapidSkipState enters spam within window and resets after cooldown`() {
        assertFalse(resolveNextRapidSkipState(elapsedSinceLastChangeMs = -1L, wasRapidSkip = false))
        assertFalse(resolveNextRapidSkipState(elapsedSinceLastChangeMs = 900L, wasRapidSkip = false))
        assertTrue(resolveNextRapidSkipState(elapsedSinceLastChangeMs = 450L, wasRapidSkip = false))
        assertTrue(resolveNextRapidSkipState(elapsedSinceLastChangeMs = 120L, wasRapidSkip = false))
        assertTrue(resolveNextRapidSkipState(elapsedSinceLastChangeMs = 550L, wasRapidSkip = true))
        assertFalse(resolveNextRapidSkipState(elapsedSinceLastChangeMs = 550L, wasRapidSkip = false))
        assertFalse(resolveNextRapidSkipState(elapsedSinceLastChangeMs = 601L, wasRapidSkip = true))
    }

    @Test
    fun `shouldBypassFadeForTrackChange enables fade only for normal distinct-album switches`() {
        assertFalse(
            shouldBypassFadeForTrackChange(
                prevAlbumKey = "album_a",
                nextAlbumKey = "album_b",
                isRapidSkip = false,
                animationsEnabled = true,
                isScreenVisible = true,
                isMotionTransitioning = false,
            ),
        )
        assertTrue(
            shouldBypassFadeForTrackChange(
                prevAlbumKey = "album_a",
                nextAlbumKey = "album_b",
                isRapidSkip = true,
                animationsEnabled = true,
                isScreenVisible = true,
                isMotionTransitioning = false,
            ),
        )
        assertTrue(
            shouldBypassFadeForTrackChange(
                prevAlbumKey = "album_a",
                nextAlbumKey = "album_a",
                isRapidSkip = false,
                animationsEnabled = true,
                isScreenVisible = true,
                isMotionTransitioning = false,
            ),
        )
        assertTrue(
            shouldBypassFadeForTrackChange(
                prevAlbumKey = null,
                nextAlbumKey = "album_a",
                isRapidSkip = false,
                animationsEnabled = true,
                isScreenVisible = true,
                isMotionTransitioning = false,
            ),
        )
        assertTrue(
            shouldBypassFadeForTrackChange(
                prevAlbumKey = "album_a",
                nextAlbumKey = "album_b",
                isRapidSkip = false,
                animationsEnabled = false,
                isScreenVisible = true,
                isMotionTransitioning = false,
            ),
        )
        assertTrue(
            shouldBypassFadeForTrackChange(
                prevAlbumKey = "album_a",
                nextAlbumKey = "album_b",
                isRapidSkip = false,
                animationsEnabled = true,
                isScreenVisible = false,
                isMotionTransitioning = false,
            ),
        )
        assertTrue(
            shouldBypassFadeForTrackChange(
                prevAlbumKey = "album_a",
                nextAlbumKey = "album_b",
                isRapidSkip = false,
                animationsEnabled = true,
                isScreenVisible = true,
                isMotionTransitioning = true,
            ),
        )
    }

    @Test
    fun `canCommitSynchronizedVisualsSync requires matching art palette and portrait backdrop`() {
        assertFalse(
            canCommitSynchronizedVisualsSync(
                hasArtBitmap = false,
                isModernStyle = true,
                hasPalette = true,
                needsPortraitBake = true,
                hasBakedPortraitBackdrop = true,
            ),
        )
        assertFalse(
            canCommitSynchronizedVisualsSync(
                hasArtBitmap = true,
                isModernStyle = true,
                hasPalette = false,
                needsPortraitBake = true,
                hasBakedPortraitBackdrop = true,
            ),
        )
        assertFalse(
            canCommitSynchronizedVisualsSync(
                hasArtBitmap = true,
                isModernStyle = true,
                hasPalette = true,
                needsPortraitBake = true,
                hasBakedPortraitBackdrop = false,
            ),
        )
        assertTrue(
            canCommitSynchronizedVisualsSync(
                hasArtBitmap = true,
                isModernStyle = true,
                hasPalette = true,
                needsPortraitBake = true,
                hasBakedPortraitBackdrop = true,
            ),
        )
        assertTrue(
            canCommitSynchronizedVisualsSync(
                hasArtBitmap = true,
                isModernStyle = true,
                hasPalette = true,
                needsPortraitBake = false,
                hasBakedPortraitBackdrop = false,
            ),
        )
        assertFalse(
            canCommitSynchronizedVisualsSync(
                hasArtBitmap = true,
                isModernStyle = false,
                hasPalette = false,
                needsPortraitBake = false,
                hasBakedPortraitBackdrop = false,
            ),
        )
        assertTrue(
            canCommitSynchronizedVisualsSync(
                hasArtBitmap = true,
                isModernStyle = false,
                hasPalette = true,
                needsPortraitBake = false,
                hasBakedPortraitBackdrop = false,
            ),
        )
    }

    @Test
    fun `computeLyricsBackdropProgress stays zero in landscape and continuous across lyrics queue swaps`() {
        assertEquals(0f, computeLyricsBackdropProgress(isLandscape = true, lyricsProgress = 1f, queueProgress = 0f), 0.0001f)
        assertEquals(0f, computeLyricsBackdropProgress(isLandscape = false, lyricsProgress = 0f, queueProgress = 0f), 0.0001f)
        assertEquals(0.45f, computeLyricsBackdropProgress(isLandscape = false, lyricsProgress = 0.45f, queueProgress = 0f), 0.0001f)
        assertEquals(1f, computeLyricsBackdropProgress(isLandscape = false, lyricsProgress = 1f, queueProgress = 0f), 0.0001f)
        assertEquals(1f, computeLyricsBackdropProgress(isLandscape = false, lyricsProgress = 0.5f, queueProgress = 0.5f), 0.0001f)
        assertEquals(1f, computeLyricsBackdropProgress(isLandscape = false, lyricsProgress = 0f, queueProgress = 1f), 0.0001f)
    }

    @Test
    fun `portrait slot translations stay edge-to-edge aligned during cover transitions`() {
        val widthPx = 1080f
        val lyricsProgress = 0.35f
        val coverXForLyrics = resolvePortraitCoverTranslationX(lyricsProgress = lyricsProgress, queueProgress = 0f, widthPx = widthPx)
        val lyricsX = resolvePortraitOverlayTranslationX(progress = lyricsProgress, widthPx = widthPx, isLeftSlot = true)
        assertEquals(widthPx, coverXForLyrics - lyricsX, 0.01f)

        val queueProgress = 0.65f
        val coverXForQueue = resolvePortraitCoverTranslationX(lyricsProgress = 0f, queueProgress = queueProgress, widthPx = widthPx)
        val queueX = resolvePortraitOverlayTranslationX(progress = queueProgress, widthPx = widthPx, isLeftSlot = false)
        assertEquals(widthPx, queueX - coverXForQueue, 0.01f)
    }
}
