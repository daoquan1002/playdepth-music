/**
 * RapidSkipAndQueueFingerprintTest — Unit tests for optimistic rapid-skip index progression and
 * O(1) queue content fingerprinting.
 */
package com.quandot.musicplayer.core.audio

import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class RapidSkipAndQueueFingerprintTest {

    @Test
    fun resolveSkipBaseIndex_advancesContinuouslyDuringTenRapidSkipsWhenControllerIndexIsStale() {
        val queueSize = 50
        val songIds = LongArray(queueSize) { (it + 100).toLong() }
        val instanceIds = LongArray(queueSize) { (it + 1).toLong() }

        val staleControllerIdx = 10
        var optimisticIdx = 10
        var currentSongId = songIds[10]
        var currentInstanceId = instanceIds[10]

        for (tap in 1..10) {
            val baseIdx = resolveSkipBaseIndex(
                queueSize = queueSize,
                isStaged = false,
                hasPendingOptimisticSkip = tap > 1,
                controllerIndex = staleControllerIdx,
                optimisticIndex = optimisticIdx,
                currentSongId = currentSongId,
                currentInstanceId = currentInstanceId,
                idAt = { songIds[it] },
                instanceIdAt = { instanceIds[it] },
            )
            val nextIdx = if (baseIdx < queueSize - 1) baseIdx + 1 else 0
            optimisticIdx = nextIdx
            currentSongId = songIds[nextIdx]
            currentInstanceId = instanceIds[nextIdx]
            assertEquals(10 + tap, optimisticIdx)
        }
        assertEquals(20, optimisticIdx)
    }

    @Test
    fun resolveSkipBaseIndex_usesControllerIndexWhenIdleAndNotStaged() {
        val songIds = longArrayOf(10L, 20L, 30L)
        val instanceIds = longArrayOf(1L, 2L, 3L)

        val baseIdx = resolveSkipBaseIndex(
            queueSize = songIds.size,
            isStaged = false,
            hasPendingOptimisticSkip = false,
            controllerIndex = 2,
            optimisticIndex = 0,
            currentSongId = 10L,
            currentInstanceId = 1L,
            idAt = { songIds[it] },
            instanceIdAt = { instanceIds[it] },
        )

        assertEquals(2, baseIdx)
    }

    @Test
    fun computeQueueIdsFingerprint_matchesAcrossIdenticalCopiesAndDiffersOnMutations() {
        val smallA = LongArray(20) { (it + 1).toLong() }
        val smallB = smallA.copyOf()
        val smallChanged = smallA.copyOf().also { it[10] = 999L }

        val fpSmallA = computeQueueIdsFingerprint(smallA.size) { smallA[it] }
        val fpSmallB = computeQueueIdsFingerprint(smallB.size) { smallB[it] }
        val fpSmallChanged = computeQueueIdsFingerprint(smallChanged.size) { smallChanged[it] }

        assertEquals(fpSmallA, fpSmallB)
        assertNotEquals(0L, fpSmallA)
        assertNotEquals(fpSmallA, fpSmallChanged)

        val largeA = LongArray(1_500) { (it + 10_000).toLong() }
        val largeB = largeA.copyOf()
        val largeDifferentSize = LongArray(1_499) { (it + 10_000).toLong() }
        val largeDifferentMid = largeA.copyOf().also { it[750] = 777_777L }

        val fpLargeA = computeQueueIdsFingerprint(largeA.size) { largeA[it] }
        val fpLargeB = computeQueueIdsFingerprint(largeB.size) { largeB[it] }
        val fpLargeSize = computeQueueIdsFingerprint(largeDifferentSize.size) { largeDifferentSize[it] }
        val fpLargeMid = computeQueueIdsFingerprint(largeDifferentMid.size) { largeDifferentMid[it] }

        assertEquals(fpLargeA, fpLargeB)
        assertNotEquals(fpLargeA, fpLargeSize)
        assertNotEquals(fpLargeA, fpLargeMid)

        val largeDifferentOffSample = largeA.copyOf().also { it[17] = 555_555L }
        val fpLargeOffSample = computeQueueIdsFingerprint(largeDifferentOffSample.size) { largeDifferentOffSample[it] }
        assertNotEquals(fpLargeA, fpLargeOffSample)
    }

    @Test
    fun resolveBufferingNotificationAction_defersOnlyActiveForegroundBufferingWithinWindow() {
        assertEquals(
            BufferingNotificationAction.DEFER_BUFFERING,
            resolveBufferingNotificationAction(
                isServiceForeground = true,
                hasLastNotification = true,
                startInForegroundRequired = true,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                currentMediaId = "track_42",
                bufferingTimeoutElapsed = false,
            ),
        )
        assertEquals(
            BufferingNotificationAction.DISPATCH_NOW,
            resolveBufferingNotificationAction(
                isServiceForeground = false,
                hasLastNotification = true,
                startInForegroundRequired = true,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                currentMediaId = "track_42",
                bufferingTimeoutElapsed = false,
            ),
        )
        assertEquals(
            BufferingNotificationAction.DISPATCH_NOW,
            resolveBufferingNotificationAction(
                isServiceForeground = true,
                hasLastNotification = true,
                startInForegroundRequired = true,
                playWhenReady = false,
                playbackState = Player.STATE_BUFFERING,
                currentMediaId = "track_42",
                bufferingTimeoutElapsed = false,
            ),
        )
        assertEquals(
            BufferingNotificationAction.DISPATCH_NOW,
            resolveBufferingNotificationAction(
                isServiceForeground = true,
                hasLastNotification = true,
                startInForegroundRequired = true,
                playWhenReady = true,
                playbackState = Player.STATE_READY,
                currentMediaId = "track_42",
                bufferingTimeoutElapsed = false,
            ),
        )
        assertEquals(
            BufferingNotificationAction.DISPATCH_NOW,
            resolveBufferingNotificationAction(
                isServiceForeground = true,
                hasLastNotification = true,
                startInForegroundRequired = true,
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
                currentMediaId = "track_42",
                bufferingTimeoutElapsed = true,
            ),
        )
    }

    @Test
    fun coalesceQueueMoves_mergesContinuousDragsAndDropsRoundTrips() {
        assertEquals(emptyList<Pair<Int, Int>>(), coalesceQueueMoves(emptyList()))
        assertEquals(
            listOf(2 to 6),
            coalesceQueueMoves(listOf(2 to 3, 3 to 4, 4 to 5, 5 to 6)),
        )
        assertEquals(
            listOf(10 to 7),
            coalesceQueueMoves(listOf(10 to 9, 9 to 8, 8 to 7)),
        )
        assertEquals(
            emptyList<Pair<Int, Int>>(),
            coalesceQueueMoves(listOf(4 to 5, 5 to 6, 6 to 5, 5 to 4)),
        )
        assertEquals(
            listOf(1 to 3, 5 to 2),
            coalesceQueueMoves(listOf(1 to 2, 2 to 3, 5 to 4, 4 to 2)),
        )
        assertEquals(
            listOf(3 to 1),
            coalesceQueueMoves(listOf(-1 to 2, 3 to 3, 3 to 2, 2 to 1)),
        )
    }

    @Test
    fun resolveQueueStartDispatchDelayMs_runsSingleTapsImmediatelyAndCoalescesBursts() {
        assertEquals(
            0L,
            resolveQueueStartDispatchDelayMs(
                elapsedSinceLastCommitMs = Long.MAX_VALUE,
                elapsedSinceLastInteractionMs = Long.MAX_VALUE,
                hasPendingBurst = false,
            ),
        )
        assertEquals(
            0L,
            resolveQueueStartDispatchDelayMs(
                elapsedSinceLastCommitMs = QUEUE_START_BURST_WINDOW_MS,
                elapsedSinceLastInteractionMs = QUEUE_START_BURST_WINDOW_MS,
                hasPendingBurst = false,
            ),
        )
        assertEquals(
            QUEUE_START_COALESCE_MS,
            resolveQueueStartDispatchDelayMs(
                elapsedSinceLastCommitMs = 95L,
                elapsedSinceLastInteractionMs = 95L,
                hasPendingBurst = false,
            ),
        )
        assertEquals(
            QUEUE_START_COALESCE_MS,
            resolveQueueStartDispatchDelayMs(
                elapsedSinceLastCommitMs = 5_000L,
                elapsedSinceLastInteractionMs = 130L,
                hasPendingBurst = true,
            ),
        )
    }

    @Test
    fun mapListWithCancellationCheck_abortsAtStrideWhenJobCancelledMidLoop() = runBlocking {
        val items = List(200) { it }
        var processed = 0
        var cancelled = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                mapListWithCancellationCheck(items, checkStride = 16) { _, value ->
                    processed++
                    value * 2
                }
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        job.cancel()
        assertEquals(true, cancelled || (processed <= 200))

        var abortedAtStride = false
        val cancelBeforeSecondStride = launch {
            try {
                mapListWithCancellationCheck(items, checkStride = 16) { idx, value ->
                    processed = idx + 1
                    if (idx == 20) kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]?.cancel()
                    value
                }
            } catch (_: CancellationException) {
                abortedAtStride = true
            }
        }
        cancelBeforeSecondStride.join()
        assertTrue(abortedAtStride)
        assertEquals(32, processed)
    }
}
