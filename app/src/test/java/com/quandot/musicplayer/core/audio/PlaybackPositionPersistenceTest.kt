/** PlaybackPositionPersistenceTest — Unit tests for transition position persistence rules. */
package com.quandot.musicplayer.core.audio

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class PlaybackPositionPersistenceTest {
    @Test
    fun playlistReloadOfSameSongAtZero_preservesSavedPosition() {
        val result = resolveTransitionPositionMsToPersist(
            reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            previousSongId = 42L,
            newSongId = 42L,
            currentPositionMs = 0L,
        )
        assertNull(result)
    }

    @Test
    fun playlistReloadOfSameSongWithLivePosition_updatesPosition() {
        val result = resolveTransitionPositionMsToPersist(
            reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            previousSongId = 42L,
            newSongId = 42L,
            currentPositionMs = 83_000L,
        )
        assertEquals(83_000L, result)
    }

    @Test
    fun trackChangeOrRepeat_resetsPositionToZero() {
        assertEquals(
            0L,
            resolveTransitionPositionMsToPersist(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                previousSongId = 42L,
                newSongId = 99L,
                currentPositionMs = 83_000L,
            ),
        )
        assertEquals(
            0L,
            resolveTransitionPositionMsToPersist(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                previousSongId = 42L,
                newSongId = 42L,
                currentPositionMs = 0L,
            ),
        )
        assertEquals(
            0L,
            resolveTransitionPositionMsToPersist(
                reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                previousSongId = 42L,
                newSongId = 42L,
                currentPositionMs = 0L,
            ),
        )
    }

    @Test
    fun resolvePositionMsToPersist_prioritizesResumeAnchorThenExplicitThenLiveClock() {
        assertEquals(
            91_000L,
            resolvePositionMsToPersist(
                resumeAnchorPosMs = 91_000L,
                explicitPosMs = 50_000L,
                liveClockPosMs = 12_000L,
                playerPosMs = 0L,
            ),
        )
        assertEquals(
            50_000L,
            resolvePositionMsToPersist(
                resumeAnchorPosMs = null,
                explicitPosMs = 50_000L,
                liveClockPosMs = 12_000L,
                playerPosMs = 0L,
            ),
        )
        assertEquals(
            12_000L,
            resolvePositionMsToPersist(
                resumeAnchorPosMs = null,
                explicitPosMs = null,
                liveClockPosMs = 12_000L,
                playerPosMs = 8_000L,
            ),
        )
        assertEquals(
            8_000L,
            resolvePositionMsToPersist(
                resumeAnchorPosMs = null,
                explicitPosMs = null,
                liveClockPosMs = null,
                playerPosMs = 8_000L,
            ),
        )
    }

    @Test
    fun shouldPersistPlaybackPosition_rejectsIdleAndZeroBuffering() {
        assertFalse(shouldPersistPlaybackPosition(Player.STATE_IDLE, 45_000L))
        assertFalse(shouldPersistPlaybackPosition(Player.STATE_BUFFERING, 0L))
        assertTrue(shouldPersistPlaybackPosition(Player.STATE_BUFFERING, 12_000L))
        assertTrue(shouldPersistPlaybackPosition(Player.STATE_READY, 0L))
    }
}
