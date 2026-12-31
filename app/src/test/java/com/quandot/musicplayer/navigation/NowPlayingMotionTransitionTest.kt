/** NowPlayingMotionTransitionTest — unit tests for Now Playing motion-pause and marquee gating. */
package com.quandot.musicplayer.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.core.designsystem.components.shouldResetMarqueePosition
import com.quandot.musicplayer.feature.nowplaying.ui.PortraitCoverBounds
import com.quandot.musicplayer.feature.nowplaying.ui.computeDragDismissFraction
import com.quandot.musicplayer.feature.nowplaying.ui.computeDragHandoffProgress
import com.quandot.musicplayer.feature.nowplaying.ui.computeDragHandoffVelocity
import com.quandot.musicplayer.feature.nowplaying.ui.quantizeCoverBounds
import com.quandot.musicplayer.feature.nowplaying.ui.resolveNowPlayingMarqueeIterations
import com.quandot.musicplayer.feature.nowplaying.ui.resolveQueueIndexById
import com.quandot.musicplayer.feature.nowplaying.ui.shouldResetSheetUiState
import com.quandot.musicplayer.feature.nowplaying.ui.shouldResetTabletHudAndMounts
import com.quandot.musicplayer.feature.nowplaying.ui.shouldRetainSheetState

// ═══ Tests ═══

class NowPlayingMotionTransitionTest {

    @Test
    fun `idle or dragging sheet without flyout animation keeps motion active`() {
        assertFalse(shouldPauseNowPlayingMotion(isSheetAnimRunning = false))
    }

    @Test
    fun `programmatic open or close flyout animation pauses decorative motion`() {
        assertTrue(shouldPauseNowPlayingMotion(isSheetAnimRunning = true))
    }

    @Test
    fun `marquee stays infinite when active foregrounded and not transitioning`() {
        assertEquals(
            Int.MAX_VALUE,
            resolveNowPlayingMarqueeIterations(
                isActive = true,
                isUiForeground = true,
                isMotionTransitioning = false,
            ),
        )
    }

    @Test
    fun `marquee stops when inactive backgrounded or transitioning`() {
        assertEquals(0, resolveNowPlayingMarqueeIterations(isActive = false, isUiForeground = true, isMotionTransitioning = false))
        assertEquals(0, resolveNowPlayingMarqueeIterations(isActive = true, isUiForeground = false, isMotionTransitioning = false))
        assertEquals(0, resolveNowPlayingMarqueeIterations(isActive = true, isUiForeground = true, isMotionTransitioning = true))
    }

    @Test
    fun `marquee resets when screen becomes hidden or overflow disappears or animations disabled`() {
        assertTrue(shouldResetMarqueePosition(overflowTextW = 240, animationsEnabled = true, isScreenVisible = false))
        assertTrue(shouldResetMarqueePosition(overflowTextW = 0, animationsEnabled = true, isScreenVisible = true))
        assertTrue(shouldResetMarqueePosition(overflowTextW = 240, animationsEnabled = false, isScreenVisible = true))
        assertFalse(shouldResetMarqueePosition(overflowTextW = 240, animationsEnabled = true, isScreenVisible = true))
    }

    @Test
    fun `base layer stays hidden only when Now Playing fully covers viewport`() {
        assertTrue(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = true,
                isSheetFullyCovering = true,
                dragFraction = 0f,
                backProgress = 0f,
                nowPlayingCoverage = 1f,
            ),
        )
        assertTrue(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = true,
                isSheetFullyCovering = true,
                dragFraction = BASE_LAYER_DRAG_HIDE_EPSILON,
                backProgress = 0f,
                nowPlayingCoverage = 1f - BASE_LAYER_HIDE_EPSILON,
            ),
        )
        assertFalse(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = true,
                isSheetFullyCovering = true,
                dragFraction = 0.0005f,
                backProgress = 0f,
                nowPlayingCoverage = 1f,
            ),
        )
        assertFalse(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = false,
                isSheetFullyCovering = true,
                dragFraction = 0f,
                backProgress = 0f,
                nowPlayingCoverage = 1f,
            ),
        )
    }

    @Test
    fun `base layer becomes visible immediately on small drag back gesture or flyout`() {
        assertFalse(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = true,
                isSheetFullyCovering = true,
                dragFraction = 0.01f,
                backProgress = 0f,
                nowPlayingCoverage = 0.99f,
            ),
        )
        assertFalse(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = true,
                isSheetFullyCovering = true,
                dragFraction = 0.15f,
                backProgress = 0f,
                nowPlayingCoverage = 0.85f,
            ),
        )
        assertFalse(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = true,
                isSheetFullyCovering = true,
                dragFraction = 0f,
                backProgress = 0.02f,
                nowPlayingCoverage = 0.98f,
            ),
        )
        assertFalse(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = true,
                isSheetFullyCovering = false,
                dragFraction = 0f,
                backProgress = 0f,
                nowPlayingCoverage = 0.95f,
            ),
        )
    }

    @Test
    fun `scrim alpha skips only when sheet fully covers viewport and interpolates smoothly`() {
        assertEquals(0f, resolveNowPlayingScrimAlpha(animProgress = 1f, dragFraction = 0f, backProgress = 0f), 0f)
        assertEquals(
            NOW_PLAYING_SCRIM_MAX_ALPHA * 0.99f,
            resolveNowPlayingScrimAlpha(animProgress = 1f, dragFraction = 0.01f, backProgress = 0f),
            0.0001f,
        )
        assertEquals(
            NOW_PLAYING_SCRIM_MAX_ALPHA * 0.9995f,
            resolveNowPlayingScrimAlpha(animProgress = 1f, dragFraction = 0.0005f, backProgress = 0f),
            0.0001f,
        )
        assertEquals(
            NOW_PLAYING_SCRIM_MAX_ALPHA * 0.5f,
            resolveNowPlayingScrimAlpha(animProgress = 0.5f, dragFraction = 0f, backProgress = 0f),
            0.0001f,
        )
    }

    @Test
    fun `resolveQueueIndexById prefers instanceId for duplicate songs and falls back to song id`() {
        val ids = longArrayOf(10L, 10L, 20L)
        val instanceIds = longArrayOf(101L, 202L, 303L)

        assertEquals(1, resolveQueueIndexById(ids.size, { ids[it] }, { instanceIds[it] }, songId = 10L, songInstanceId = 202L))
        assertEquals(0, resolveQueueIndexById(ids.size, { ids[it] }, { instanceIds[it] }, songId = 10L, songInstanceId = 0L))
        assertEquals(-1, resolveQueueIndexById(ids.size, { ids[it] }, { instanceIds[it] }, songId = 99L, songInstanceId = 999L))
    }

    @Test
    fun `computeDragDismissFraction normalizes against viewport height and clamps bounds`() {
        assertEquals(0f, computeDragDismissFraction(offsetPx = -10f, viewportHeightPx = 2_000f, dismissThresholdPx = 300f), 0f)
        assertEquals(0f, computeDragDismissFraction(offsetPx = Float.NaN, viewportHeightPx = 2_000f, dismissThresholdPx = 300f), 0f)
        assertEquals(0.5f, computeDragDismissFraction(offsetPx = 650f, viewportHeightPx = 2_000f, dismissThresholdPx = 300f), 0.001f)
        assertEquals(1f, computeDragDismissFraction(offsetPx = 5_000f, viewportHeightPx = 2_000f, dismissThresholdPx = 300f), 0f)
        assertEquals(0.4f, computeDragDismissFraction(offsetPx = 300f, viewportHeightPx = 0f, dismissThresholdPx = 300f), 0.001f)
    }

    @Test
    fun `quantizeCoverBounds quantizes ratios and suppresses sub-epsilon jitter`() {
        val first = quantizeCoverBounds(
            slotTop = 200f,
            slotWidth = 800f,
            slotHeight = 800f,
            rootHeight = 2_000f,
            previous = null,
        )
        assertEquals(PortraitCoverBounds(topFraction = 0.10f, bottomFraction = 0.50f), first)
        val jitter = quantizeCoverBounds(
            slotTop = 201f,
            slotWidth = 800f,
            slotHeight = 800f,
            rootHeight = 2_000f,
            previous = first,
        )
        assertEquals(null, jitter)
    }

    @Test
    fun `shouldYieldFrameBeforeNowPlayingOpen yields on cold mount or wake from hidden`() {
        assertTrue(shouldYieldFrameBeforeNowPlayingOpen(animValue = 0f, wasMounted = false))
        assertTrue(shouldYieldFrameBeforeNowPlayingOpen(animValue = 0f, wasMounted = true))
        assertTrue(shouldYieldFrameBeforeNowPlayingOpen(animValue = ACTIVE_ANIM_THRESHOLD, wasMounted = true))
        assertFalse(shouldYieldFrameBeforeNowPlayingOpen(animValue = 0.25f, wasMounted = true))
    }

    @Test
    fun `overlay cover and closing animation retain sheet panels and visuals until fully hidden`() {
        assertFalse(shouldResetSheetUiState(isSheetOpen = true, isSheetActive = true))
        assertFalse(shouldResetSheetUiState(isSheetOpen = true, isSheetActive = false))
        assertFalse(shouldResetSheetUiState(isSheetOpen = false, isSheetActive = true))
        assertTrue(shouldResetSheetUiState(isSheetOpen = false, isSheetActive = false))

        assertTrue(shouldRetainSheetState(isSheetOpen = true, isSheetActive = true))
        assertTrue(shouldRetainSheetState(isSheetOpen = true, isSheetActive = false))
        assertTrue(shouldRetainSheetState(isSheetOpen = false, isSheetActive = true))
        assertFalse(shouldRetainSheetState(isSheetOpen = false, isSheetActive = false))

        assertFalse(shouldResetTabletHudAndMounts(isSheetOpen = true, isSheetActive = true))
        assertFalse(shouldResetTabletHudAndMounts(isSheetOpen = true, isSheetActive = false))
        assertFalse(shouldResetTabletHudAndMounts(isSheetOpen = false, isSheetActive = true))
        assertTrue(shouldResetTabletHudAndMounts(isSheetOpen = false, isSheetActive = false))
    }

    @Test
    fun `drag handoff helpers preserve visual position and downward fling velocity`() {
        assertEquals(0.75f, computeDragHandoffProgress(dragOffsetPx = 500f, viewportHeightPx = 2000f), 0.0001f)
        assertEquals(1f, computeDragHandoffProgress(dragOffsetPx = -10f, viewportHeightPx = 2000f), 0.0001f)
        assertEquals(0f, computeDragHandoffProgress(dragOffsetPx = 2500f, viewportHeightPx = 2000f), 0.0001f)

        assertEquals(-1.25f, computeDragHandoffVelocity(velocityYPx = 2500f, viewportHeightPx = 2000f), 0.0001f)
        assertEquals(0f, computeDragHandoffVelocity(velocityYPx = -400f, viewportHeightPx = 2000f), 0.0001f)
        assertEquals(0f, computeDragHandoffVelocity(velocityYPx = 2500f, viewportHeightPx = 0f), 0.0001f)
    }

    @Test
    fun `drag handoff scrim scale keeps background scrim continuous on finger release`() {
        val height = 2000f
        val dragOffset = 500f
        val dragFraction = computeDragDismissFraction(offsetPx = dragOffset, viewportHeightPx = height, dismissThresholdPx = 300f)
        val beforeReleaseAlpha = resolveNowPlayingScrimAlpha(animProgress = 1f, dragFraction = dragFraction, backProgress = 0f)

        val remainingProgress = computeDragHandoffProgress(dragOffsetPx = dragOffset, viewportHeightPx = height)
        val scrimScale = computeDragHandoffScrimScale(remainingProgress = remainingProgress, currentDragFraction = dragFraction)
        val atReleaseAlpha = resolveNowPlayingScrimAlpha(
            animProgress = remainingProgress,
            dragFraction = 0f,
            backProgress = 0f,
            scrimScale = scrimScale,
        )
        assertEquals(beforeReleaseAlpha, atReleaseAlpha, 0.0001f)

        val fullyDraggedScale = computeDragHandoffScrimScale(remainingProgress = 0.30f, currentDragFraction = 1f)
        assertEquals(0f, fullyDraggedScale, 0.0001f)
    }

    @Test
    fun `sheet active gate transitions off once reopened sheet finishes closing`() {
        assertTrue(shouldKeepNowPlayingSheetActive(effectiveOpen = true, animValue = 1f))
        assertTrue(shouldKeepNowPlayingSheetActive(effectiveOpen = false, animValue = 0.25f))
        assertFalse(shouldKeepNowPlayingSheetActive(effectiveOpen = false, animValue = ACTIVE_ANIM_THRESHOLD))
        assertFalse(shouldKeepNowPlayingSheetActive(effectiveOpen = false, animValue = 0f))
    }
}
