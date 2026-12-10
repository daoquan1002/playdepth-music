/**
 * SheetScrollDismissGuardTest — Unit tests for bottom-sheet scroll-to-dismiss isolation rules.
 *
 * @remarks
 * Verifies that downward scroll deltas and fling velocities only propagate to `ModalBottomSheet`
 * when a fresh touch gesture begins while the inner scroll container is resting at its top edge.
 *
 * @see SheetScrollDismissGuard
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import org.junit.Assert.assertEquals
import org.junit.Test

// ═══ Unit Tests ═══

class SheetScrollDismissGuardTest {

    @Test
    fun freshDragAtRestTop_allowsSheetPullDownAndFling() {
        val guard = SheetScrollDismissGuard()

        guard.onPointerDown(canScrollBackward = false, isScrollInProgress = false)
        val consumedDrag = guard.onPostScroll(
            consumedY = 0f,
            availableY = 32f,
            canScrollBackward = false,
            isFling = false,
        )
        val consumedFling = guard.onPostFling(
            availableVelocityY = 900f,
            canScrollBackward = false,
        )

        assertEquals(0f, consumedDrag, 0.001f)
        assertEquals(0f, consumedFling, 0.001f)
    }

    @Test
    fun dragStartedScrolledDown_blocksLeftoverTopDeltaAndFling() {
        val guard = SheetScrollDismissGuard()

        guard.onPointerDown(canScrollBackward = true, isScrollInProgress = false)
        // List scrolls back to top (consumedY > 0) and leaves leftover downward drag (availableY > 0)
        val consumedLeftover = guard.onPostScroll(
            consumedY = 48f,
            availableY = 24f,
            canScrollBackward = false,
            isFling = false,
        )
        val consumedFling = guard.onPostFling(
            availableVelocityY = 1200f,
            canScrollBackward = false,
        )

        assertEquals(24f, consumedLeftover, 0.001f)
        assertEquals(1200f, consumedFling, 0.001f)
    }

    @Test
    fun dragStartedAtTop_scrollsDownThenReversesUp_blocksSheetPullDownUntilNextTouch() {
        val guard = SheetScrollDismissGuard()

        guard.onPointerDown(canScrollBackward = false, isScrollInProgress = false)
        // User scrolls into the list (consumedY < 0), then immediately reverses downward
        guard.onPostScroll(
            consumedY = -40f,
            availableY = 0f,
            canScrollBackward = true,
            isFling = false,
        )
        val consumedOnReturnToTop = guard.onPostScroll(
            consumedY = 40f,
            availableY = 18f,
            canScrollBackward = false,
            isFling = false,
        )
        assertEquals(18f, consumedOnReturnToTop, 0.001f)

        // Lifting finger and starting a brand-new touch at idle top re-enables pull-to-dismiss
        guard.onPointerDown(canScrollBackward = false, isScrollInProgress = false)
        val consumedFreshPull = guard.onPostScroll(
            consumedY = 0f,
            availableY = 20f,
            canScrollBackward = false,
            isFling = false,
        )
        assertEquals(0f, consumedFreshPull, 0.001f)
    }

    @Test
    fun flingHittingTop_alwaysBlockedEvenIfStartedAtTop() {
        val guard = SheetScrollDismissGuard()

        guard.onPointerDown(canScrollBackward = false, isScrollInProgress = true)
        val consumedFlingDelta = guard.onPostScroll(
            consumedY = 0f,
            availableY = 15f,
            canScrollBackward = false,
            isFling = true,
        )
        val consumedFlingVelocity = guard.onPostFling(
            availableVelocityY = 750f,
            canScrollBackward = false,
        )

        assertEquals(15f, consumedFlingDelta, 0.001f)
        assertEquals(750f, consumedFlingVelocity, 0.001f)
    }

    @Test
    fun sheetBounceWithoutListScroll_preservesPullToDismiss() {
        val guard = SheetScrollDismissGuard()

        guard.onPointerDown(canScrollBackward = false, isScrollInProgress = false)
        // User pulls sheet down slightly, lifts sheet back up slightly (consumed by ModalBottomSheet, not list),
        // then drags down again without lifting finger.
        assertEquals(0f, guard.onPostScroll(consumedY = 0f, availableY = 20f, canScrollBackward = false, isFling = false), 0.001f)
        assertEquals(0f, guard.onPostScroll(consumedY = 0f, availableY = -10f, canScrollBackward = false, isFling = false), 0.001f)
        assertEquals(0f, guard.onPostScroll(consumedY = 0f, availableY = 25f, canScrollBackward = false, isFling = false), 0.001f)
    }
}
