/** MiniPlayerPositionRestoreTest — Unit tests for mini player seekbar restore, seek-hold, and persistence guards. */
package com.quandot.musicplayer.core.audio

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class MiniPlayerPositionRestoreTest {

    @Test
    fun shouldPersistPlaybackPosition_skipsIdleAndBufferingAtZero() {
        assertFalse(shouldPersistPlaybackPosition(Player.STATE_IDLE, 105_000L))
        assertFalse(shouldPersistPlaybackPosition(Player.STATE_IDLE, 0L))
        assertFalse(shouldPersistPlaybackPosition(Player.STATE_BUFFERING, 0L))
        assertTrue(shouldPersistPlaybackPosition(Player.STATE_BUFFERING, 105_000L))
        assertTrue(shouldPersistPlaybackPosition(Player.STATE_READY, 0L))
        assertTrue(shouldPersistPlaybackPosition(Player.STATE_READY, 105_000L))
        assertTrue(shouldPersistPlaybackPosition(Player.STATE_ENDED, 240_000L))
    }

    @Test
    fun resolveTransitionPositionMsToPersist_skipsBufferingZeroOnSeek() {
        assertNull(
            resolveTransitionPositionMsToPersist(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                previousSongId = 42L,
                newSongId = 42L,
                currentPositionMs = 0L,
                isBuffering = true,
            ),
        )
        assertEquals(
            0L,
            resolveTransitionPositionMsToPersist(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                previousSongId = 42L,
                newSongId = 42L,
                currentPositionMs = 0L,
                isBuffering = false,
            ),
        )
        assertEquals(
            92_000L,
            resolveTransitionPositionMsToPersist(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                previousSongId = 42L,
                newSongId = 42L,
                currentPositionMs = 92_000L,
                isBuffering = true,
            ),
        )
    }

    @Test
    fun shouldAcceptControllerPositionUpdate_blocksBufferingZeroOnlyWhenUiHasPosition() {
        assertFalse(shouldAcceptControllerPositionUpdate(0L, Player.STATE_BUFFERING, 105_000L))
        assertTrue(shouldAcceptControllerPositionUpdate(0L, Player.STATE_BUFFERING, 0L))
        assertTrue(shouldAcceptControllerPositionUpdate(0L, Player.STATE_READY, 105_000L))
        assertTrue(shouldAcceptControllerPositionUpdate(105_000L, Player.STATE_BUFFERING, 105_000L))
    }

    @Test
    fun shouldReleasePendingSeek_handlesRestoreAndUserSeekAndExpiry() {
        assertTrue(
            shouldReleasePendingSeek(
                seekSeq = 1L,
                playbackState = Player.STATE_READY,
                nowElapsedMs = 1_500L,
                deadlineElapsedMs = 3_500L,
                isRestore = true,
                candidatePosMs = 117_000L,
                targetMs = 120_000L,
                isSeekConfirmed = false,
            ),
        )
        assertFalse(
            shouldReleasePendingSeek(
                seekSeq = 1L,
                playbackState = Player.STATE_BUFFERING,
                nowElapsedMs = 1_500L,
                deadlineElapsedMs = 3_500L,
                isRestore = true,
                candidatePosMs = 0L,
                targetMs = 120_000L,
                isSeekConfirmed = true,
            ),
        )
        assertFalse(
            shouldReleasePendingSeek(
                seekSeq = 1L,
                playbackState = Player.STATE_READY,
                nowElapsedMs = 1_500L,
                deadlineElapsedMs = 3_500L,
                isRestore = true,
                candidatePosMs = 0L,
                targetMs = 120_000L,
                isSeekConfirmed = true,
            ),
        )
        assertTrue(
            shouldReleasePendingSeek(
                seekSeq = 2L,
                playbackState = Player.STATE_READY,
                nowElapsedMs = 1_500L,
                deadlineElapsedMs = 2_200L,
                isRestore = false,
                candidatePosMs = 120L,
                targetMs = 0L,
                isSeekConfirmed = true,
            ),
        )
        assertTrue(
            shouldReleasePendingSeek(
                seekSeq = 1L,
                playbackState = Player.STATE_BUFFERING,
                nowElapsedMs = 3_500L,
                deadlineElapsedMs = 3_500L,
                isRestore = true,
                candidatePosMs = 0L,
                targetMs = 120_000L,
                isSeekConfirmed = false,
            ),
        )
    }

    @Test
    fun resolveLiveSessionInitialPositionMs_fallsBackToSavedPosWhenIdleOrBuffering() {
        assertEquals(
            105_000L,
            resolveLiveSessionInitialPositionMs(
                controllerPosMs = 0L,
                playbackState = Player.STATE_IDLE,
                savedSongId = 42L,
                activeSongId = 42L,
                savedPosMs = 105_000L,
                durationMs = 240_000L,
            ),
        )
        assertEquals(
            105_000L,
            resolveLiveSessionInitialPositionMs(
                controllerPosMs = 0L,
                playbackState = Player.STATE_BUFFERING,
                savedSongId = 42L,
                activeSongId = 42L,
                savedPosMs = 105_000L,
                durationMs = 240_000L,
            ),
        )
        assertEquals(
            0L,
            resolveLiveSessionInitialPositionMs(
                controllerPosMs = 0L,
                playbackState = Player.STATE_READY,
                savedSongId = 42L,
                activeSongId = 42L,
                savedPosMs = 105_000L,
                durationMs = 240_000L,
            ),
        )
        assertEquals(
            110_000L,
            resolveLiveSessionInitialPositionMs(
                controllerPosMs = 110_000L,
                playbackState = Player.STATE_READY,
                savedSongId = 42L,
                activeSongId = 42L,
                savedPosMs = 105_000L,
                durationMs = 240_000L,
            ),
        )
    }

    @Test
    fun shouldPreservePositionOnRestoreTransition_onlyGuardsPlaylistChanged() {
        assertTrue(
            shouldPreservePositionOnRestoreTransition(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                isSameSongInstance = true,
                hasCurrentSong = true,
            ),
        )
        assertTrue(
            shouldPreservePositionOnRestoreTransition(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                isSameSongInstance = false,
                hasCurrentSong = false,
            ),
        )
        assertFalse(
            shouldPreservePositionOnRestoreTransition(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                isSameSongInstance = true,
                hasCurrentSong = true,
            ),
        )
        assertFalse(
            shouldPreservePositionOnRestoreTransition(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                isSameSongInstance = false,
                hasCurrentSong = true,
            ),
        )
        assertFalse(
            shouldPreservePositionOnRestoreTransition(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                isSameSongInstance = true,
                hasCurrentSong = true,
            ),
        )
        assertTrue(
            shouldPreservePositionOnRestoreTransition(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                isSameSongInstance = false,
                hasCurrentSong = true,
                isSameSongId = true,
                isRestoreHoldActive = true,
            ),
        )
        assertFalse(
            shouldPreservePositionOnRestoreTransition(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                isSameSongInstance = false,
                hasCurrentSong = true,
                isSameSongId = true,
                isRestoreHoldActive = false,
            ),
        )
        assertFalse(
            shouldPreservePositionOnRestoreTransition(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                isSameSongInstance = false,
                hasCurrentSong = true,
                isSameSongId = false,
                isRestoreHoldActive = true,
            ),
        )
    }

    @Test
    fun resolvePreservedTransitionPositionMs_prefersLiveThenCurrentThenSaved() {
        assertEquals(
            90_000L,
            resolvePreservedTransitionPositionMs(
                controllerPosMs = 90_000L,
                currentPosMs = 80_000L,
                savedPosMs = 60_000L,
            ),
        )
        assertEquals(
            80_000L,
            resolvePreservedTransitionPositionMs(
                controllerPosMs = 0L,
                currentPosMs = 80_000L,
                savedPosMs = 60_000L,
            ),
        )
        assertEquals(
            60_000L,
            resolvePreservedTransitionPositionMs(
                controllerPosMs = 0L,
                currentPosMs = 0L,
                savedPosMs = 60_000L,
            ),
        )
    }

    @Test
    fun shouldKeepOptimisticPlayingDuringBuffering_preservesPlayingOnlyWhenBufferingToPlay() {
        assertTrue(
            shouldKeepOptimisticPlayingDuringBuffering(
                playing = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
            ),
        )
        assertFalse(
            shouldKeepOptimisticPlayingDuringBuffering(
                playing = false,
                playWhenReady = false,
                playbackState = Player.STATE_BUFFERING,
            ),
        )
        assertFalse(
            shouldKeepOptimisticPlayingDuringBuffering(
                playing = false,
                playWhenReady = true,
                playbackState = Player.STATE_IDLE,
            ),
        )
        assertFalse(
            shouldKeepOptimisticPlayingDuringBuffering(
                playing = false,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
            ),
        )
        assertFalse(
            shouldKeepOptimisticPlayingDuringBuffering(
                playing = true,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
            ),
        )
        assertFalse(
            shouldKeepOptimisticPlayingDuringBuffering(
                playing = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS,
            ),
        )
        assertFalse(
            shouldKeepOptimisticPlayingDuringBuffering(
                playing = false,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT,
            ),
        )
    }

    @Test
    fun coldStartRestoreAndResumptionGuards_protectPausedPositionAndDetectResumeDrift() {
        assertTrue(
            shouldBlockPositionOverwriteWhilePausedRestoreLocked(
                lockSongId = 10L,
                lockPosMs = 64_000L,
                activeSongId = 10L,
                isPlaying = false,
                playWhenReady = false,
            ),
        )
        assertFalse(
            shouldBlockPositionOverwriteWhilePausedRestoreLocked(
                lockSongId = 10L,
                lockPosMs = 64_000L,
                activeSongId = 10L,
                isPlaying = true,
                playWhenReady = true,
            ),
        )
        assertFalse(
            shouldBlockPositionOverwriteWhilePausedRestoreLocked(
                lockSongId = 10L,
                lockPosMs = 64_000L,
                activeSongId = 99L,
                isPlaying = false,
                playWhenReady = false,
            ),
        )

        assertTrue(shouldReseekLockedRestorePositionOnResume(lockedPosMs = 64_000L, livePlayerPosMs = 0L))
        assertFalse(shouldReseekLockedRestorePositionOnResume(lockedPosMs = 64_000L, livePlayerPosMs = 63_200L))

        assertTrue(shouldFallbackToResumptionQueueOnSetMediaItems(isEmpty = false, allItemsHaveResolvableUri = false))
        assertFalse(shouldFallbackToResumptionQueueOnSetMediaItems(isEmpty = true, allItemsHaveResolvableUri = false))
        assertFalse(shouldFallbackToResumptionQueueOnSetMediaItems(isEmpty = false, allItemsHaveResolvableUri = true))
    }
}
