/** PlaybackServiceBridgeTest — Unit tests for the FIFO pending controller action queue and bridge helpers. */
package com.quandot.musicplayer.core.audio

import androidx.media3.common.Player
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot

// ═══ Unit Tests ═══
class PlaybackServiceBridgeTest {

    @Test
    fun pendingControllerActionQueue_drainsInFifoOrderAndClears() {
        val queue = PendingControllerActionQueue<MutableList<String>>(maxCapacity = 4)
        assertTrue(queue.isEmpty)

        queue.enqueue { it.add("first") }
        queue.enqueue { it.add("second") }
        queue.enqueue { it.add("third") }
        assertFalse(queue.isEmpty)

        val log = mutableListOf<String>()
        queue.drainTo(log)

        assertEquals(listOf("first", "second", "third"), log)
        assertTrue(queue.isEmpty)
    }

    @Test
    fun pendingControllerActionQueue_evictsOldestWhenCapacityExceeded() {
        val queue = PendingControllerActionQueue<MutableList<Int>>(maxCapacity = 2)
        queue.enqueue { it.add(1) }
        queue.enqueue { it.add(2) }
        queue.enqueue { it.add(3) }

        val log = mutableListOf<Int>()
        queue.drainTo(log)

        assertEquals(listOf(2, 3), log)
    }

    @Test
    fun pendingControllerActionQueue_clearDropsAllPendingActions() {
        val queue = PendingControllerActionQueue<MutableList<Int>>(maxCapacity = 4)
        queue.enqueue { it.add(10) }
        queue.enqueue { it.add(20) }
        queue.clear()
        assertTrue(queue.isEmpty)

        val log = mutableListOf<Int>()
        queue.drainTo(log)
        assertTrue(log.isEmpty())
    }

    @Test
    fun filteredPlayerListener_explicitlyOverridesEveryActivePlayerListenerMethod() {
        val cls = PlaybackSessionPlayer.FilteredPlayerListener::class.java
        val declaredNames = cls.declaredMethods.map { it.name }.toSet()
        for (method in Player.Listener::class.java.declaredMethods) {
            if (method.isSynthetic || method.isAnnotationPresent(java.lang.Deprecated::class.java)) continue
            assertTrue("Missing explicit override for ${method.name}", method.name in declaredNames)
        }
    }

    @Test
    fun filterForwardedEventFlags_stripsOnlyShuffleEventFlag() {
        val shuffleOnly = intArrayOf(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
        assertEquals(0, filterForwardedEventFlags(shuffleOnly).size)

        val mixed = intArrayOf(
            Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
            Player.EVENT_IS_PLAYING_CHANGED,
            Player.EVENT_MEDIA_ITEM_TRANSITION,
        )
        assertArrayEquals(
            intArrayOf(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION),
            filterForwardedEventFlags(mixed),
        )

        val unrelated = intArrayOf(Player.EVENT_PLAYBACK_STATE_CHANGED)
        assertArrayEquals(unrelated, filterForwardedEventFlags(unrelated))
    }

    @Test
    fun pendingServiceBridgeState_buffersOptionsAndShuffleUntilConsumed() {
        val state = PendingServiceBridgeState()
        val opts = PlaybackOptionsSnapshot(fadeOnPlayPause = true, pauseOnDisconnect = false)
        state.recordOptions(opts)
        state.recordPhysicalShuffle(enabled = true, originalMediaItems = emptyList())

        assertEquals(opts, state.consumeOptions())
        assertNull(state.consumeOptions())

        val shuffle = state.consumePhysicalShuffle()
        assertNotNull(shuffle)
        assertTrue(shuffle!!.enabled)
        assertNull(state.consumePhysicalShuffle())
    }

    @Test
    fun shouldReleasePendingSeek_waitsForServiceConfirmationAndReadyState() {
        assertFalse(
            shouldReleasePendingSeek(
                seekSeq = 1L,
                playbackState = Player.STATE_READY,
                nowElapsedMs = 1_050L,
                deadlineElapsedMs = 2_200L,
                isRestore = false,
                candidatePosMs = 90_000L,
                targetMs = 90_000L,
                isSeekConfirmed = false,
            ),
        )
        assertFalse(
            shouldReleasePendingSeek(
                seekSeq = 1L,
                playbackState = Player.STATE_BUFFERING,
                nowElapsedMs = 1_050L,
                deadlineElapsedMs = 2_200L,
                isRestore = false,
                candidatePosMs = 90_000L,
                targetMs = 90_000L,
                isSeekConfirmed = true,
            ),
        )
        assertTrue(
            shouldReleasePendingSeek(
                seekSeq = 1L,
                playbackState = Player.STATE_READY,
                nowElapsedMs = 1_050L,
                deadlineElapsedMs = 2_200L,
                isRestore = false,
                candidatePosMs = 90_000L,
                targetMs = 90_000L,
                isSeekConfirmed = true,
            ),
        )
        assertTrue(
            shouldReleasePendingSeek(
                seekSeq = 1L,
                playbackState = Player.STATE_BUFFERING,
                nowElapsedMs = 2_200L,
                deadlineElapsedMs = 2_200L,
                isRestore = false,
                candidatePosMs = 20_000L,
                targetMs = 90_000L,
                isSeekConfirmed = false,
            ),
        )
    }

    @Test
    fun hybridFfmpegAudioRenderer_explicitlyOverridesRendererDefaultMethods() {
        val cls = HybridFfmpegAudioRenderer::class.java
        val declaredNames = cls.declaredMethods.map { it.name }.toSet()
        for (required in listOf(
            "getDurationToProgressUs",
            "supportsResetPositionWithoutKeyFrameReset",
            "setPlaybackSpeed",
            "enableMayRenderStartOfStream",
            "release",
            "supportsFormat",
        )) {
            assertTrue("Missing explicit override for $required", required in declaredNames)
        }
    }

    @Test
    fun playbackServicePlayerSnapshot_evaluatesActiveAndFgsEligibilityWithoutPlayerAccess() {
        val idle = PlaybackServicePlayerSnapshot()
        assertFalse(idle.isActivePlayback)
        assertFalse(idle.isEligibleForForegroundService)

        val buffering = PlaybackServicePlayerSnapshot(
            mediaId = "1#1",
            playbackState = Player.STATE_BUFFERING,
            playWhenReady = true,
            isPlaying = false,
            mediaItemCount = 3,
        )
        assertTrue(buffering.isActivePlayback)
        assertTrue(buffering.isEligibleForForegroundService)

        val ended = buffering.copy(playbackState = Player.STATE_ENDED)
        assertFalse(ended.isActivePlayback)
        assertFalse(ended.isEligibleForForegroundService)
    }

    @Test
    fun awaitTransitionIdle_returnsImmediatelyWhenIdleAndResumesWhenClearedOrTimedOut() = runBlocking {
        val gate = MutableStateFlow(false)
        gate.awaitTransitionIdle(timeoutMs = 50L)

        gate.value = true
        val waiter = async { gate.awaitTransitionIdle(timeoutMs = 500L) }
        delay(20L)
        assertFalse(waiter.isCompleted)
        gate.value = false
        waiter.await()
        assertTrue(waiter.isCompleted)

        gate.value = true
        gate.awaitTransitionIdle(timeoutMs = 25L)
        assertTrue(gate.value)
    }

    @Test
    fun shouldReleasePendingSeek_handlesRestoreZeroGuardAndFallbackExpiry() {
        assertFalse(
            shouldReleasePendingSeek(
                seekSeq = 0L,
                playbackState = Player.STATE_READY,
                nowElapsedMs = 1_050L,
                deadlineElapsedMs = 2_200L,
                isRestore = true,
                candidatePosMs = 0L,
                targetMs = 90_000L,
                isSeekConfirmed = true,
            ),
        )
        assertTrue(
            shouldReleasePendingSeek(
                seekSeq = 0L,
                playbackState = Player.STATE_READY,
                nowElapsedMs = 1_050L,
                deadlineElapsedMs = 2_200L,
                isRestore = true,
                candidatePosMs = 89_500L,
                targetMs = 90_000L,
                isSeekConfirmed = false,
            ),
        )
        assertTrue(
            shouldReleasePendingSeek(
                seekSeq = 0L,
                playbackState = Player.STATE_READY,
                nowElapsedMs = 1_050L,
                deadlineElapsedMs = 2_200L,
                isRestore = true,
                candidatePosMs = 0L,
                targetMs = 0L,
                isSeekConfirmed = false,
            ),
        )
    }

    @Test
    fun evaluateLivePositionAnchorMs_extrapolatesFreshReadyAnchorAndRejectsStaleOrWrongSong() {
        val baseNanos = 10_000L * 1_000_000L
        val anchor = PlaybackClockAnchor(
            mediaId = "42#1",
            songId = 42L,
            positionMs = 60_000L,
            durationMs = 180_000L,
            playbackState = Player.STATE_READY,
            isPlaying = true,
            playbackSpeed = 1f,
            isWarmingUp = false,
            capturedRealtimeNanos = baseNanos,
            confirmedSeekSeq = 3L,
        )
        assertEquals(
            60_150L,
            evaluateLivePositionAnchorMs(
                anchor = anchor,
                expectedSongId = 42L,
                nowRealtimeNanos = baseNanos + (150L * 1_000_000L),
                liveWarmingUp = false,
            ),
        )
        assertEquals(
            60_350L,
            evaluateLivePositionAnchorMs(
                anchor = anchor,
                expectedSongId = 42L,
                nowRealtimeNanos = baseNanos + (900L * 1_000_000L),
                liveWarmingUp = false,
            ),
        )
        assertEquals(
            60_000L,
            evaluateLivePositionAnchorMs(
                anchor = anchor.copy(isPlaying = false),
                expectedSongId = 42L,
                nowRealtimeNanos = baseNanos + (150L * 1_000_000L),
                liveWarmingUp = false,
            ),
        )
        assertEquals(
            60_000L,
            evaluateLivePositionAnchorMs(
                anchor = anchor.copy(isFadingOut = true),
                expectedSongId = 42L,
                nowRealtimeNanos = baseNanos + (150L * 1_000_000L),
                liveWarmingUp = false,
            ),
        )
        assertNull(
            evaluateLivePositionAnchorMs(
                anchor = anchor,
                expectedSongId = 99L,
                nowRealtimeNanos = baseNanos + (150L * 1_000_000L),
                liveWarmingUp = false,
            ),
        )
        assertNull(
            evaluateLivePositionAnchorMs(
                anchor = anchor,
                expectedSongId = 42L,
                nowRealtimeNanos = baseNanos + (2_000L * 1_000_000L),
                liveWarmingUp = false,
            ),
        )
    }

    @Test
    fun resolveTaskRemovedAction_selectsSafeShutdownOrBackgroundContinuation() {
        assertEquals(
            TaskRemovedAction.STOP_CLEAR_AND_STOP_SELF,
            resolveTaskRemovedAction(isActivePlayback = false, isPlaybackOngoing = false),
        )
        assertEquals(
            TaskRemovedAction.STOP_CLEAR_AND_STOP_SELF,
            resolveTaskRemovedAction(isActivePlayback = false, isPlaybackOngoing = true),
        )
        assertEquals(
            TaskRemovedAction.PAUSE_AND_STOP_SELF,
            resolveTaskRemovedAction(isActivePlayback = true, isPlaybackOngoing = false),
        )
        assertEquals(
            TaskRemovedAction.KEEP_PLAYING_IN_BACKGROUND,
            resolveTaskRemovedAction(isActivePlayback = true, isPlaybackOngoing = true),
        )
    }

    @Test
    fun liveAnchorObserverGuards_cancelInBackgroundWithoutSeekAndSkipSteadyPositionTicks() {
        assertFalse(shouldObserveLiveAnchorUpdates(isUiVisible = false, pendingSeekDeadlineMs = 0L))
        assertTrue(shouldObserveLiveAnchorUpdates(isUiVisible = false, pendingSeekDeadlineMs = 1_500L))
        assertTrue(shouldObserveLiveAnchorUpdates(isUiVisible = true, pendingSeekDeadlineMs = 0L))

        assertFalse(
            shouldForwardAnchorUpdateToBridge(
                hasPendingSeek = false,
                previousMediaId = "42#1",
                previousIsPlaying = true,
                previousDurationMs = 180_000L,
                isPreviousAnchorStale = false,
                anchorMediaId = "42#1",
                anchorIsPlaying = true,
                anchorDurationMs = 180_000L,
            ),
        )
        assertTrue(
            shouldForwardAnchorUpdateToBridge(
                hasPendingSeek = true,
                previousMediaId = "42#1",
                previousIsPlaying = false,
                previousDurationMs = 180_000L,
                isPreviousAnchorStale = false,
                anchorMediaId = "42#1",
                anchorIsPlaying = false,
                anchorDurationMs = 180_000L,
            ),
        )
        assertTrue(
            shouldForwardAnchorUpdateToBridge(
                hasPendingSeek = false,
                previousMediaId = "42#1",
                previousIsPlaying = true,
                previousDurationMs = 0L,
                isPreviousAnchorStale = false,
                anchorMediaId = "42#1",
                anchorIsPlaying = true,
                anchorDurationMs = 180_000L,
            ),
        )
        assertTrue(
            shouldForwardAnchorUpdateToBridge(
                hasPendingSeek = false,
                previousMediaId = "42#1",
                previousIsPlaying = true,
                previousDurationMs = 180_000L,
                isPreviousAnchorStale = true,
                anchorMediaId = "42#1",
                anchorIsPlaying = true,
                anchorDurationMs = 180_000L,
            ),
        )
    }

    @Test
    fun postConnectRestorePolicy_preservesRestoreForColdSeekAndOrdersDrain() {
        assertEquals(PendingControllerActionKind.PLAYBACK_OVERRIDE, classifyPendingControllerAction(PENDING_ACTION_KEY_PLAY))
        assertEquals(PendingControllerActionKind.COLD_SEEK, classifyPendingControllerAction(PENDING_ACTION_KEY_SEEK))
        assertEquals(PendingControllerActionKind.STATE_SYNC, classifyPendingControllerAction(null))

        assertTrue(shouldPreserveSessionRestoreBeforeDrain(listOf(PENDING_ACTION_KEY_SEEK, null)))
        assertFalse(shouldPreserveSessionRestoreBeforeDrain(listOf(PENDING_ACTION_KEY_PLAY, PENDING_ACTION_KEY_SEEK)))

        val queue = PendingControllerActionQueue<MutableList<String>>(maxCapacity = 8)
        queue.enqueueCoalesced(PENDING_ACTION_KEY_SEEK) { it.add("seek") }
        queue.enqueue { it.add("repeat") }

        val log = mutableListOf<String>()
        queue.drainMatching(log) { classifyPendingControllerAction(it) == PendingControllerActionKind.STATE_SYNC }
        log.add("restore")
        queue.drainTo(log)

        assertEquals(listOf("repeat", "restore", "seek"), log)
        assertTrue(queue.isEmpty)
    }

    @Test
    fun resolveControllerEffectivePlaying_andTogglePauseGuard_handleBufferingAndPausedTransitions() {
        assertFalse(
            resolveControllerEffectivePlaying(
                isPlaying = false,
                playWhenReady = false,
                playbackState = Player.STATE_BUFFERING,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                isFadingOut = false,
                hasPendingPauseGuard = false,
            ),
        )
        assertTrue(
            resolveControllerEffectivePlaying(
                isPlaying = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                isFadingOut = false,
                hasPendingPauseGuard = false,
            ),
        )
        assertFalse(
            resolveControllerEffectivePlaying(
                isPlaying = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
                isFadingOut = false,
                hasPendingPauseGuard = false,
            ),
        )
        assertFalse(
            resolveControllerEffectivePlaying(
                isPlaying = true,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                isFadingOut = true,
                hasPendingPauseGuard = false,
            ),
        )
        assertFalse(
            resolveControllerEffectivePlaying(
                isPlaying = true,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                isFadingOut = false,
                hasPendingPauseGuard = true,
            ),
        )
        assertFalse(
            resolveControllerEffectivePlaying(
                isPlaying = true,
                playWhenReady = false,
                playbackState = Player.STATE_READY,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                isFadingOut = false,
                hasPendingPauseGuard = false,
            ),
        )

        assertTrue(
            shouldPauseOnTogglePlayPause(
                isPlaying = true,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                isFadingOut = false,
            ),
        )
        assertTrue(
            shouldPauseOnTogglePlayPause(
                isPlaying = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                isFadingOut = false,
            ),
        )
        assertFalse(
            shouldPauseOnTogglePlayPause(
                isPlaying = false,
                playWhenReady = true,
                playbackState = Player.STATE_IDLE,
                isFadingOut = false,
            ),
        )
        assertFalse(
            shouldPauseOnTogglePlayPause(
                isPlaying = false,
                playWhenReady = true,
                playbackState = Player.STATE_ENDED,
                isFadingOut = false,
            ),
        )
        assertFalse(
            shouldPauseOnTogglePlayPause(
                isPlaying = true,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                isFadingOut = true,
            ),
        )
    }

    @Test
    fun shouldAcceptAutoSameTrackRepeatRewind_acceptsRealRepeatAndBlocksStaleShuffleReplays() {
        assertTrue(
            shouldAcceptAutoSameTrackRepeatRewind(
                reason = Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                oldMediaItemIndex = 0,
                newMediaItemIndex = 0,
                oldPositionMs = 180_000L,
                newPositionMs = 0L,
                nowElapsedMs = 1_000L,
                lastHandledElapsedMs = 0L,
                serviceAutoTransitionSeq = 1L,
                lastHandledAutoTransitionSeq = 0L,
                actualPositionMs = 20L,
                hasPendingPlaylistSync = false,
            ),
        )

        assertFalse(
            shouldAcceptAutoSameTrackRepeatRewind(
                reason = Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                oldMediaItemIndex = 0,
                newMediaItemIndex = 0,
                oldPositionMs = 180_000L,
                newPositionMs = 0L,
                nowElapsedMs = 1_450L,
                lastHandledElapsedMs = 1_000L,
                serviceAutoTransitionSeq = 1L,
                lastHandledAutoTransitionSeq = 1L,
                actualPositionMs = 450L,
                hasPendingPlaylistSync = true,
            ),
        )
        assertFalse(
            shouldAcceptAutoSameTrackRepeatRewind(
                reason = Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                oldMediaItemIndex = 0,
                newMediaItemIndex = 0,
                oldPositionMs = 180_000L,
                newPositionMs = 0L,
                nowElapsedMs = 16_000L,
                lastHandledElapsedMs = 1_000L,
                serviceAutoTransitionSeq = 1L,
                lastHandledAutoTransitionSeq = 1L,
                actualPositionMs = 15_000L,
                hasPendingPlaylistSync = false,
            ),
        )
        assertFalse(
            shouldAcceptAutoSameTrackRepeatRewind(
                reason = Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                oldMediaItemIndex = 0,
                newMediaItemIndex = 0,
                oldPositionMs = 180_000L,
                newPositionMs = 0L,
                nowElapsedMs = 10_000L,
                lastHandledElapsedMs = 0L,
                serviceAutoTransitionSeq = 1L,
                lastHandledAutoTransitionSeq = 0L,
                actualPositionMs = 8_000L,
                hasPendingPlaylistSync = false,
            ),
        )
        assertFalse(
            shouldAcceptAutoSameTrackRepeatRewind(
                reason = Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                oldMediaItemIndex = 0,
                newMediaItemIndex = 0,
                oldPositionMs = 180_000L,
                newPositionMs = 0L,
                nowElapsedMs = 2_000L,
                lastHandledElapsedMs = 0L,
                serviceAutoTransitionSeq = 2L,
                lastHandledAutoTransitionSeq = 1L,
                actualPositionMs = 700L,
                hasPendingPlaylistSync = true,
            ),
        )
        assertTrue(
            shouldAcceptAutoSameTrackRepeatRewind(
                reason = Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                oldMediaItemIndex = 0,
                newMediaItemIndex = 0,
                oldPositionMs = 180_000L,
                newPositionMs = 0L,
                nowElapsedMs = 2_000L,
                lastHandledElapsedMs = 0L,
                serviceAutoTransitionSeq = 2L,
                lastHandledAutoTransitionSeq = 1L,
                actualPositionMs = 50L,
                hasPendingPlaylistSync = true,
            ),
        )
        assertFalse(
            shouldAcceptAutoSameTrackRepeatRewind(
                reason = Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                oldMediaItemIndex = 2,
                newMediaItemIndex = 0,
                oldPositionMs = 180_000L,
                newPositionMs = 0L,
                nowElapsedMs = 3_000L,
                lastHandledElapsedMs = 0L,
                serviceAutoTransitionSeq = 3L,
                lastHandledAutoTransitionSeq = 2L,
                actualPositionMs = 10L,
                hasPendingPlaylistSync = false,
            ),
        )
        assertFalse(
            shouldAcceptAutoSameTrackRepeatRewind(
                reason = Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                oldMediaItemIndex = 0,
                newMediaItemIndex = 0,
                oldPositionMs = 180_000L,
                newPositionMs = 0L,
                nowElapsedMs = 1_200L,
                lastHandledElapsedMs = 1_000L,
                serviceAutoTransitionSeq = 0L,
                lastHandledAutoTransitionSeq = 0L,
                actualPositionMs = 200L,
                hasPendingPlaylistSync = false,
            ),
        )
        assertTrue(
            shouldAcceptAutoSameTrackRepeatRewind(
                reason = Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
                oldMediaItemIndex = 0,
                newMediaItemIndex = 0,
                oldPositionMs = 180_000L,
                newPositionMs = 0L,
                nowElapsedMs = 2_000L,
                lastHandledElapsedMs = 1_000L,
                serviceAutoTransitionSeq = 0L,
                lastHandledAutoTransitionSeq = 0L,
                actualPositionMs = 200L,
                hasPendingPlaylistSync = false,
            ),
        )
    }

    @Test
    fun shouldSkipAnchorSyncForMismatchedTrack_blocksZeroSentinelOnlyOnConfirmedMismatch() {
        assertTrue(shouldSkipAnchorSyncForMismatchedTrack(expectedSongId = 42L, controllerSongId = 99L))
        assertFalse(shouldSkipAnchorSyncForMismatchedTrack(expectedSongId = 42L, controllerSongId = 42L))
        assertFalse(shouldSkipAnchorSyncForMismatchedTrack(expectedSongId = null, controllerSongId = 99L))
        assertFalse(shouldSkipAnchorSyncForMismatchedTrack(expectedSongId = 42L, controllerSongId = null))
    }
}
