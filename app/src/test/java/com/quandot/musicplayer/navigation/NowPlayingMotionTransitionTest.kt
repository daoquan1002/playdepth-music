/**
 * NowPlayingMotionTransitionTest — unit tests for Now Playing motion-pause and marquee gating.
 *
 * @remarks
 * Verifies that interactive sheet drag gestures never pause in-sheet animations while
 * programmatic open/close flyout springs still gate decorative background loops, that
 * marquee scrolling remains active regardless of play/pause state when visible, and that
 * marquee scroll position resets to 0 when the host screen becomes hidden.
 *
 * @see shouldPauseNowPlayingMotion
 * @see resolveNowPlayingMarqueeIterations
 * @see shouldResetMarqueePosition
 */
package com.quandot.musicplayer.navigation

// External SDK / Jetpack / third-party libraries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Internal modules
import com.quandot.musicplayer.core.designsystem.components.shouldResetMarqueePosition
import com.quandot.musicplayer.feature.nowplaying.ui.resolveNowPlayingMarqueeIterations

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
}
