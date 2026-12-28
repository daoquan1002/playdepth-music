/** PlaybackResumeAnchorTest — Unit tests for focus/route position anchoring and force-flush seek planning. */
package com.quandot.musicplayer.core.audio

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class PlaybackResumeAnchorTest {

    @Test
    fun captureAndConsume_reanchorsToExactAnchorWhenCurrentPositionJumpedForward() {
        val tracker = PlaybackResumeAnchorTracker()
        assertTrue(tracker.capture(mediaId = "101#1", positionMs = 60_000L, reason = "focus_transient"))

        val plan = tracker.consumeForResume(
            currentMediaId = "101#1",
            currentPosMs = 85_400L,
            playbackState = Player.STATE_READY,
        )

        assertNotNull(plan)
        assertEquals(60_000L, plan!!.anchorPosMs)
        assertEquals(60_000L, plan.seekTargetMs)
        assertFalse(plan.forceSinkReconfigureAtZero)
        assertEquals("focus_transient", plan.reason)
        assertNull(tracker.activeAnchor)
    }

    @Test
    fun captureAndConsume_forcesFlushSeekWhenCurrentPositionMatchesAnchor() {
        val tracker = PlaybackResumeAnchorTracker()
        tracker.capture(mediaId = "101#1", positionMs = 60_000L, reason = "usb_standby_expired")

        val plan = tracker.consumeForResume(
            currentMediaId = "101#1",
            currentPosMs = 60_000L,
            playbackState = Player.STATE_READY,
        )

        assertNotNull(plan)
        assertEquals(60_000L, plan!!.anchorPosMs)
        assertEquals(59_999L, plan.seekTargetMs)
        assertFalse(plan.forceSinkReconfigureAtZero)
    }

    @Test
    fun captureAndConsume_flagsZeroForceRefreshWhenBothAnchorAndCurrentAreZero() {
        val tracker = PlaybackResumeAnchorTracker()
        tracker.capture(mediaId = "101#1", positionMs = 0L, reason = "becoming_noisy")

        val plan = tracker.consumeForResume(
            currentMediaId = "101#1",
            currentPosMs = 0L,
            playbackState = Player.STATE_READY,
        )

        assertNotNull(plan)
        assertEquals(0L, plan!!.anchorPosMs)
        assertEquals(0L, plan.seekTargetMs)
        assertTrue(plan.forceSinkReconfigureAtZero)
    }

    @Test
    fun capture_preservesEarlierSmallerAnchorAcrossChainedInterruptions() {
        val tracker = PlaybackResumeAnchorTracker()
        assertTrue(tracker.capture(mediaId = "42#1", positionMs = 60_000L, reason = "focus_permanent"))
        assertFalse(tracker.capture(mediaId = "42#1", positionMs = 62_500L, reason = "device_removed_paused"))
        assertEquals(60_000L, tracker.activeAnchor?.positionMs)
        assertEquals("focus_permanent", tracker.activeAnchor?.reason)

        assertTrue(tracker.capture(mediaId = "42#1", positionMs = 59_800L, reason = "usb_unplug_buffer"))
        assertEquals(59_800L, tracker.activeAnchor?.positionMs)
        assertEquals("usb_unplug_buffer", tracker.activeAnchor?.reason)
    }

    @Test
    fun clearAndMediaChange_preventStaleAnchorFromOverridingUserSeekOrTrackSwitch() {
        val tracker = PlaybackResumeAnchorTracker()
        tracker.capture(mediaId = "10#1", positionMs = 45_000L, reason = "focus_transient")
        tracker.clear()
        assertNull(
            tracker.consumeForResume(
                currentMediaId = "10#1",
                currentPosMs = 90_000L,
                playbackState = Player.STATE_READY,
            ),
        )

        tracker.capture(mediaId = "10#1", positionMs = 45_000L, reason = "focus_transient")
        tracker.clearIfMediaChanged("11#2")
        assertNull(tracker.activeAnchor)
    }

    @Test
    fun consumeForResume_ignoresIdleAndEndedStates() {
        val tracker = PlaybackResumeAnchorTracker()
        tracker.capture(mediaId = "77#1", positionMs = 12_000L, reason = "becoming_noisy")
        assertNull(
            tracker.consumeForResume(
                currentMediaId = "77#1",
                currentPosMs = 12_000L,
                playbackState = Player.STATE_IDLE,
            ),
        )

        tracker.capture(mediaId = "77#1", positionMs = 12_000L, reason = "becoming_noisy")
        assertNull(
            tracker.consumeForResume(
                currentMediaId = "77#1",
                currentPosMs = 180_000L,
                playbackState = Player.STATE_ENDED,
            ),
        )
    }

    @Test
    fun computeForceFlushSeekPositionMs_handlesBoundaryInputs() {
        assertEquals(0L, computeForceFlushSeekPositionMs(anchorPosMs = -50L, currentPosMs = 0L))
        assertEquals(0L, computeForceFlushSeekPositionMs(anchorPosMs = 0L, currentPosMs = 2_500L))
        assertEquals(0L, computeForceFlushSeekPositionMs(anchorPosMs = 1L, currentPosMs = 1L))
        assertEquals(49_999L, computeForceFlushSeekPositionMs(anchorPosMs = 50_000L, currentPosMs = 50_000L))
        assertEquals(50_000L, computeForceFlushSeekPositionMs(anchorPosMs = 50_000L, currentPosMs = 52_500L))
    }

    @Test
    fun resolveMediaPositionMsFromRendererUs_subtractsStreamOffsetAndRejectsInvalidOffsets() {
        val initialOffsetUs = 1_000_000_000_000L
        assertEquals(
            90_000L,
            resolveMediaPositionMsFromRendererUs(
                rendererPosUs = initialOffsetUs + 90_000_000L,
                streamOffsetUs = initialOffsetUs,
            ),
        )
        assertEquals(
            30_000L,
            resolveMediaPositionMsFromRendererUs(
                rendererPosUs = initialOffsetUs + 230_000_000L,
                streamOffsetUs = initialOffsetUs + 200_000_000L,
            ),
        )
        assertNull(
            resolveMediaPositionMsFromRendererUs(
                rendererPosUs = initialOffsetUs + 90_000_000L,
                streamOffsetUs = androidx.media3.common.C.TIME_UNSET,
            ),
        )
        assertNull(
            resolveMediaPositionMsFromRendererUs(
                rendererPosUs = initialOffsetUs + 199_000_000L,
                streamOffsetUs = initialOffsetUs + 200_000_000L,
            ),
        )
    }
}
