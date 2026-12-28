/**
 * ShuffleAndSessionSyncTest — Unit tests for shuffle/session transition guards, verified
 * controller index lookup, and incremental original-queue snapshot updates.
 */
package com.quandot.musicplayer.core.audio

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class ShuffleAndSessionSyncTest {

    @Test
    fun shouldAcceptMediaTransition_handlesPendingMatchAndDeadlineExpiry() {
        assertTrue(shouldAcceptMediaTransition(null, "42#7", nowElapsedMs = 100L, deadlineElapsedMs = 0L))
        assertTrue(shouldAcceptMediaTransition("42#7", "42#7", nowElapsedMs = 100L, deadlineElapsedMs = 500L))
        assertFalse(shouldAcceptMediaTransition("42#7", "42#9", nowElapsedMs = 100L, deadlineElapsedMs = 500L))
        assertTrue(shouldAcceptMediaTransition("42", "42#9", nowElapsedMs = 100L, deadlineElapsedMs = 500L))
        assertTrue(shouldAcceptMediaTransition("42#7", "42", nowElapsedMs = 100L, deadlineElapsedMs = 500L))

        assertFalse(shouldAcceptMediaTransition("42#7", "99#3", nowElapsedMs = 200L, deadlineElapsedMs = 500L))

        assertTrue(shouldAcceptMediaTransition("42#7", "99#3", nowElapsedMs = 500L, deadlineElapsedMs = 500L))
        assertTrue(shouldAcceptMediaTransition("42#7", "99#3", nowElapsedMs = 900L, deadlineElapsedMs = 500L))
    }

    @Test
    fun matchesPendingMediaId_requiresExactInstanceWhenBothPresent() {
        assertTrue(matchesPendingMediaId("42#7", "42#7"))
        assertFalse(matchesPendingMediaId("42#7", "42#9"))
        assertFalse(matchesPendingMediaId("42#7", "99#7"))
        assertTrue(matchesPendingMediaId("42", "42#9"))
        assertTrue(matchesPendingMediaId("42#7", "42"))
        assertFalse(matchesPendingMediaId("invalid", "invalid#1"))
    }

    @Test
    fun shouldExpirePendingTrack_onlyExpiresUnmatchedAfterDeadline() {
        assertFalse(shouldExpirePendingTrack(matchesTarget = true, nowElapsedMs = 1000L, deadlineElapsedMs = 500L))
        assertFalse(shouldExpirePendingTrack(matchesTarget = false, nowElapsedMs = 400L, deadlineElapsedMs = 500L))
        assertTrue(shouldExpirePendingTrack(matchesTarget = false, nowElapsedMs = 500L, deadlineElapsedMs = 500L))
        assertTrue(shouldExpirePendingTrack(matchesTarget = false, nowElapsedMs = 800L, deadlineElapsedMs = 500L))
    }

    @Test
    fun resolveVerifiedControllerIndex_returnsPreferredWhenMatchingOrScansOnMismatch() {
        val unshuffledTimeline = listOf("10#1", "20#2", "30#3", "40#4")

        assertEquals(
            2,
            resolveVerifiedControllerIndex("30#3", preferredIndex = 2, itemCount = unshuffledTimeline.size) {
                unshuffledTimeline[it]
            },
        )

        assertEquals(
            3,
            resolveVerifiedControllerIndex("40#4", preferredIndex = 1, itemCount = unshuffledTimeline.size) {
                unshuffledTimeline[it]
            },
        )

        assertEquals(
            -1,
            resolveVerifiedControllerIndex("99#9", preferredIndex = 1, itemCount = unshuffledTimeline.size) {
                unshuffledTimeline[it]
            },
        )

        assertEquals(-1, resolveVerifiedControllerIndex("10#1", preferredIndex = 0, itemCount = 0) { "" })
    }

    @Test
    fun resolveVerifiedControllerIndex_matchesSongIdWhenInstanceIdsAbsent() {
        val timeline = listOf("10", "20", "30")
        assertEquals(
            1,
            resolveVerifiedControllerIndex("20", preferredIndex = 0, itemCount = timeline.size) { timeline[it] },
        )
    }

    @Test
    fun insertMediaIdOrderedItem_insertsAfterAnchorOrAppendsAtEnd() {
        val original = listOf("10#1", "20#2", "30#3")

        assertEquals(
            listOf("10#1", "20#2", "99#4", "30#3"),
            insertMediaIdOrderedItem(original, anchorMediaId = "20#2", newItem = "99#4", appendAtEnd = false) { it },
        )
        assertEquals(
            listOf("10#1", "20#2", "30#3", "99#4"),
            insertMediaIdOrderedItem(original, anchorMediaId = "20#2", newItem = "99#4", appendAtEnd = true) { it },
        )
        assertEquals(
            listOf("10#1", "20#2", "30#3", "99#4"),
            insertMediaIdOrderedItem(original, anchorMediaId = "77#7", newItem = "99#4", appendAtEnd = false) { it },
        )
    }

    @Test
    fun removeMediaIdOrderedItem_prefersExactInstanceAndFallsBackToSongId() {
        val duplicateTracks = listOf("10#1", "20#2", "10#3")

        assertEquals(
            listOf("10#1", "20#2"),
            removeMediaIdOrderedItem(duplicateTracks, targetMediaId = "10#3") { it },
        )
        assertEquals(
            listOf("20#2", "10#3"),
            removeMediaIdOrderedItem(duplicateTracks, targetMediaId = "10#99") { it },
        )
        assertEquals(
            duplicateTracks,
            removeMediaIdOrderedItem(duplicateTracks, targetMediaId = "88#1") { it },
        )
    }

    @Test
    fun resolveLinearTargetIndex_stepsSequentiallyAndWrapsInBothDirections() {
        assertEquals(1, resolveLinearTargetIndex(currentIdx = 0, queueSize = 4, forward = true))
        assertEquals(2, resolveLinearTargetIndex(currentIdx = 1, queueSize = 4, forward = true))
        assertEquals(0, resolveLinearTargetIndex(currentIdx = 3, queueSize = 4, forward = true))

        assertEquals(3, resolveLinearTargetIndex(currentIdx = 0, queueSize = 4, forward = false))
        assertEquals(1, resolveLinearTargetIndex(currentIdx = 2, queueSize = 4, forward = false))

        assertEquals(0, resolveLinearTargetIndex(currentIdx = 0, queueSize = 1, forward = true))
        assertEquals(0, resolveLinearTargetIndex(currentIdx = 0, queueSize = 1, forward = false))
        assertEquals(-1, resolveLinearTargetIndex(currentIdx = 0, queueSize = 0, forward = true))
    }

    @Test
    fun shouldReuseExistingQueueOnPlaySong_rebuildsFreshShuffleForAnyLibraryTap() {
        assertFalse(
            shouldReuseExistingQueueOnPlaySong(
                baseSameQueue = false,
                isShuffleEnabled = false,
                isSameSourceInstanceAsQueue = false,
            ),
        )
        assertTrue(
            shouldReuseExistingQueueOnPlaySong(
                baseSameQueue = true,
                isShuffleEnabled = false,
                isSameSourceInstanceAsQueue = false,
            ),
        )
        assertFalse(
            shouldReuseExistingQueueOnPlaySong(
                baseSameQueue = true,
                isShuffleEnabled = true,
                isSameSourceInstanceAsQueue = false,
            ),
        )
        assertTrue(
            shouldReuseExistingQueueOnPlaySong(
                baseSameQueue = true,
                isShuffleEnabled = true,
                isSameSourceInstanceAsQueue = true,
            ),
        )
    }

    @Test
    fun resolvePlayTargetIndexInQueue_guardsAgainstReorderedOrMismatchedQueues() {
        data class Entry(val id: Long, val instanceId: Long = 0L)

        val libA = Entry(10L)
        val libB = Entry(20L)
        val libC = Entry(30L)
        val libraryList = listOf(libA, libB, libC)

        val alignedQueue = listOf(
            libA.copy(instanceId = 1L),
            libB.copy(instanceId = 2L),
            libC.copy(instanceId = 3L),
        )
        assertEquals(
            0,
            resolvePlayTargetIndexInQueue(libA, libraryList, alignedQueue, false, Entry::id, Entry::instanceId),
        )
        assertEquals(
            2,
            resolvePlayTargetIndexInQueue(libC, libraryList, alignedQueue, false, Entry::id, Entry::instanceId),
        )

        val reorderedQueue = listOf(
            libC.copy(instanceId = 3L),
            libB.copy(instanceId = 2L),
            libA.copy(instanceId = 1L),
        )
        assertEquals(
            2,
            resolvePlayTargetIndexInQueue(libA, libraryList, reorderedQueue, false, Entry::id, Entry::instanceId),
        )
        assertEquals(
            0,
            resolvePlayTargetIndexInQueue(libC, libraryList, reorderedQueue, false, Entry::id, Entry::instanceId),
        )

        val missingSong = Entry(99L)
        assertEquals(
            -1,
            resolvePlayTargetIndexInQueue(
                missingSong,
                libraryList + missingSong,
                reorderedQueue,
                false,
                Entry::id,
                Entry::instanceId,
            ),
        )

        val dupA1 = Entry(10L, instanceId = 10L)
        val dupA2 = Entry(10L, instanceId = 20L)
        val dupList = listOf(dupA1, libB.copy(instanceId = 15L), dupA2)
        assertEquals(
            2,
            resolvePlayTargetIndexInQueue(dupA2, dupList, dupList, false, Entry::id, Entry::instanceId),
        )
        assertEquals(
            0,
            resolvePlayTargetIndexInQueue(dupA1, dupList, dupList, false, Entry::id, Entry::instanceId),
        )

        assertEquals(
            2,
            resolvePlayTargetIndexInQueue(dupA2, dupList, dupList, true, Entry::id, Entry::instanceId),
        )

        assertEquals(
            2,
            resolvePlayTargetIndexInQueue(libA, libraryList, reorderedQueue, true, Entry::id, Entry::instanceId),
        )
    }

    @Test
    fun coldStartRestoreHelpers_preserveSavedPositionAndPreventIdleOverwrite() {
        assertEquals(95_000L, resolveRestoredPositionMs(95_000L, durationMs = 0L))
        assertEquals(95_000L, resolveRestoredPositionMs(95_000L, durationMs = 180_000L))
        assertEquals(180_000L, resolveRestoredPositionMs(250_000L, durationMs = 180_000L))
        assertEquals(0L, resolveRestoredPositionMs(-5_000L, durationMs = 180_000L))

        assertTrue(shouldHydrateRestoredController(activeSongId = null, restoredSongId = 42L, hasPendingTrack = false))
        assertTrue(shouldHydrateRestoredController(activeSongId = 42L, restoredSongId = 42L, hasPendingTrack = false))
        assertFalse(shouldHydrateRestoredController(activeSongId = 99L, restoredSongId = 42L, hasPendingTrack = false))
        assertFalse(shouldHydrateRestoredController(activeSongId = 42L, restoredSongId = 42L, hasPendingTrack = true))

        assertFalse(shouldSyncUiPositionFromController(hasCurrentMediaItem = false, playbackState = Player.STATE_READY))
        assertFalse(shouldSyncUiPositionFromController(hasCurrentMediaItem = true, playbackState = Player.STATE_IDLE))
        assertTrue(shouldSyncUiPositionFromController(hasCurrentMediaItem = true, playbackState = Player.STATE_BUFFERING))
        assertTrue(shouldSyncUiPositionFromController(hasCurrentMediaItem = true, playbackState = Player.STATE_READY))
    }

    @Test
    fun shouldAcceptExternalShuffleCallback_blocksSelfEchoAndMidChunkReads() {
        assertFalse(
            shouldAcceptExternalShuffleCallback(
                currentUiShuffle = true,
                incomingShuffle = true,
                pendingShuffle = null,
                isQueuePreparing = false,
                isControllerDesynced = false,
                nowElapsedMs = 5_000L,
                suppressionUntilElapsedMs = 0L,
            ),
        )
        assertFalse(
            shouldAcceptExternalShuffleCallback(
                currentUiShuffle = false,
                incomingShuffle = true,
                pendingShuffle = false,
                isQueuePreparing = false,
                isControllerDesynced = false,
                nowElapsedMs = 5_000L,
                suppressionUntilElapsedMs = 0L,
            ),
        )
        assertFalse(
            shouldAcceptExternalShuffleCallback(
                currentUiShuffle = false,
                incomingShuffle = true,
                pendingShuffle = null,
                isQueuePreparing = true,
                isControllerDesynced = false,
                nowElapsedMs = 5_000L,
                suppressionUntilElapsedMs = 0L,
            ),
        )
        assertFalse(
            shouldAcceptExternalShuffleCallback(
                currentUiShuffle = false,
                incomingShuffle = true,
                pendingShuffle = null,
                isQueuePreparing = false,
                isControllerDesynced = true,
                nowElapsedMs = 5_000L,
                suppressionUntilElapsedMs = 0L,
            ),
        )
        assertFalse(
            shouldAcceptExternalShuffleCallback(
                currentUiShuffle = false,
                incomingShuffle = true,
                pendingShuffle = null,
                isQueuePreparing = false,
                isControllerDesynced = false,
                nowElapsedMs = 4_000L,
                suppressionUntilElapsedMs = 5_000L,
            ),
        )
        assertTrue(
            shouldAcceptExternalShuffleCallback(
                currentUiShuffle = false,
                incomingShuffle = true,
                pendingShuffle = null,
                isQueuePreparing = false,
                isControllerDesynced = false,
                nowElapsedMs = 5_000L,
                suppressionUntilElapsedMs = 5_000L,
            ),
        )
    }

    @Test
    fun shouldAcceptMediaTransition_blocksStaleEchoesOnlyAndAllowsExternalJump() {
        val suppressed = setOf("10#1", "20#2")
        assertFalse(
            shouldAcceptMediaTransition(
                pendingMediaId = "30#3",
                incomingMediaId = "10#1",
                nowElapsedMs = 200L,
                deadlineElapsedMs = 1_000L,
                suppressedStaleMediaIds = suppressed,
            ),
        )
        assertFalse(
            shouldAcceptMediaTransition(
                pendingMediaId = "30#3",
                incomingMediaId = "20#2",
                nowElapsedMs = 200L,
                deadlineElapsedMs = 1_000L,
                suppressedStaleMediaIds = suppressed,
            ),
        )
        assertTrue(
            shouldAcceptMediaTransition(
                pendingMediaId = "30#3",
                incomingMediaId = "30#3",
                nowElapsedMs = 200L,
                deadlineElapsedMs = 1_000L,
                suppressedStaleMediaIds = suppressed,
            ),
        )
        assertTrue(
            shouldAcceptMediaTransition(
                pendingMediaId = "30#3",
                incomingMediaId = "99#9",
                nowElapsedMs = 200L,
                deadlineElapsedMs = 1_000L,
                suppressedStaleMediaIds = suppressed,
            ),
        )
    }

    @Test
    fun queueSyncDecisionHelpers_coverStagedWindowSeekAndReconnectPush() {
        assertTrue(shouldSeekDirectlyInStagedWindow(stagedControllerIndex = 2, controllerItemCount = 7))
        assertFalse(shouldSeekDirectlyInStagedWindow(stagedControllerIndex = null, controllerItemCount = 7))
        assertFalse(shouldSeekDirectlyInStagedWindow(stagedControllerIndex = 7, controllerItemCount = 7))

        assertTrue(shouldPushLocalDesyncedQueueOnReconnect(localQueueMutationPending = true, hasLocalQueue = true))
        assertFalse(shouldPushLocalDesyncedQueueOnReconnect(localQueueMutationPending = false, hasLocalQueue = true))
        assertFalse(shouldPushLocalDesyncedQueueOnReconnect(localQueueMutationPending = true, hasLocalQueue = false))
    }
}
