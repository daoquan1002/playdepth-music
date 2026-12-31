package com.quandot.musicplayer.core.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BtCodecWarmUpEngineTest {

    @Test
    fun `holds real audio at anchorPtsUs until both switch completes and warmUpMs elapses`() {
        val engine = BtCodecWarmUpEngine(safetyTimeoutMs = 3_000L)
        engine.beginWarmUp(
            anchorPtsUs = 0L,
            sampleRateHz = 96_000,
            frameBytes = 8,
            warmUpMs = 1_000,
            generation = 7L,
            nowMs = 10_000L,
        )
        assertTrue(engine.isWarmingUp)
        assertEquals(0L, engine.adjustPositionUs(500_000L))

        assertEquals(BtWarmUpAction.FEED_NEW_SILENCE, engine.nextAction(10_000L))
        val chunkBytes = engine.computeSilenceChunkBytes()
        assertEquals(1920 * 8, chunkBytes)
        engine.onSilenceConsumed(consumedBytes = chunkBytes, fullyDrained = true)
        assertEquals(20_000L, engine.currentSilencePtsUs())

        engine.markSwitchCompleted(generation = 7L)
        assertEquals(BtWarmUpAction.FEED_NEW_SILENCE, engine.nextAction(10_300L))
        engine.onSilenceConsumed(consumedBytes = chunkBytes, fullyDrained = true)

        assertEquals(BtWarmUpAction.COMPLETE_AND_PASS_REAL, engine.nextAction(11_000L))
        assertFalse(engine.isWarmingUp)
        assertTrue(engine.isShifted)
        assertEquals(40_000L, engine.ptsShiftUs)
        assertEquals(40_000L, engine.adjustInputPtsUs(0L))
        assertEquals(90_000L, engine.adjustInputPtsUs(50_000L))
        assertEquals(0L, engine.adjustPositionUs(40_000L))
        assertEquals(120_000L, engine.adjustPositionUs(160_000L))
    }

    @Test
    fun `safety timeout exits warm-up even if codec switch never reports back`() {
        val engine = BtCodecWarmUpEngine(safetyTimeoutMs = 3_000L)
        engine.beginWarmUp(
            anchorPtsUs = 0L,
            sampleRateHz = 48_000,
            frameBytes = 4,
            warmUpMs = 1_000,
            generation = 1L,
            nowMs = 0L,
        )
        assertEquals(BtWarmUpAction.FEED_NEW_SILENCE, engine.nextAction(2_999L))
        assertEquals(BtWarmUpAction.COMPLETE_AND_PASS_REAL, engine.nextAction(3_000L))
        assertFalse(engine.isWarmingUp)
    }

    @Test
    fun `backpressure keeps draining same silence buffer instance before exiting`() {
        val engine = BtCodecWarmUpEngine(safetyTimeoutMs = 3_000L)
        engine.beginWarmUp(
            anchorPtsUs = 0L,
            sampleRateHz = 48_000,
            frameBytes = 4,
            warmUpMs = 1_000,
            generation = 3L,
            nowMs = 0L,
        )
        assertEquals(BtWarmUpAction.FEED_NEW_SILENCE, engine.nextAction(0L))
        val chunkBytes = engine.computeSilenceChunkBytes()
        engine.onSilenceConsumed(consumedBytes = chunkBytes / 2, fullyDrained = false)
        engine.markSwitchCompleted(generation = 3L)

        assertEquals(BtWarmUpAction.DRAIN_HELD_SILENCE, engine.nextAction(1_500L))
        engine.onSilenceConsumed(consumedBytes = chunkBytes / 2, fullyDrained = true)
        assertEquals(BtWarmUpAction.COMPLETE_AND_PASS_REAL, engine.nextAction(1_500L))
    }

    @Test
    fun `stale generation markSwitchCompleted is ignored`() {
        val engine = BtCodecWarmUpEngine()
        engine.beginWarmUp(
            anchorPtsUs = 0L,
            sampleRateHz = 96_000,
            frameBytes = 8,
            warmUpMs = 1_000,
            generation = 5L,
            nowMs = 0L,
        )
        engine.markSwitchCompleted(generation = 4L)
        assertEquals(BtWarmUpAction.FEED_NEW_SILENCE, engine.nextAction(1_200L))
    }

    @Test
    fun `reset clears warm-up and pts shift cleanly`() {
        val engine = BtCodecWarmUpEngine()
        engine.beginWarmUp(
            anchorPtsUs = 10_000L,
            sampleRateHz = 48_000,
            frameBytes = 4,
            warmUpMs = 1_000,
            generation = 1L,
            nowMs = 0L,
        )
        engine.onSilenceConsumed(consumedBytes = 3840, fullyDrained = true)
        engine.markSwitchCompleted(generation = 1L)
        engine.nextAction(1_000L)
        assertTrue(engine.isShifted)

        engine.reset()
        assertEquals(BtWarmUpPhase.IDLE, engine.phase)
        assertEquals(0L, engine.ptsShiftUs)
        assertEquals(50_000L, engine.adjustPositionUs(50_000L))
    }

    @Test
    fun `early markSwitchCompleted before beginWarmUp still exits at warmUpMs`() {
        val engine = BtCodecWarmUpEngine(safetyTimeoutMs = 3_000L)
        engine.markSwitchCompleted(generation = 9L)
        engine.beginWarmUp(
            anchorPtsUs = 0L,
            sampleRateHz = 96_000,
            frameBytes = 8,
            warmUpMs = 1_000,
            generation = 9L,
            nowMs = 5_000L,
        )
        assertEquals(BtWarmUpAction.FEED_NEW_SILENCE, engine.nextAction(5_999L))
        assertEquals(BtWarmUpAction.COMPLETE_AND_PASS_REAL, engine.nextAction(6_000L))
        assertFalse(engine.isWarmingUp)
    }

    @Test
    fun `gapless transition from ACTIVE_SHIFTED preserves monotonic wire PTS and accumulates shift`() {
        val engine = BtCodecWarmUpEngine(safetyTimeoutMs = 3_000L)
        engine.beginWarmUp(
            anchorPtsUs = 0L,
            sampleRateHz = 44_100,
            frameBytes = 4,
            warmUpMs = 20,
            generation = 1L,
            nowMs = 1_000L,
        )
        val chunk1 = engine.computeSilenceChunkBytes()
        engine.onSilenceConsumed(consumedBytes = chunk1, fullyDrained = true)
        val shift1 = engine.currentSilencePtsUs()
        assertTrue(shift1 > 0L)
        engine.markSwitchCompleted(generation = 1L)
        assertEquals(BtWarmUpAction.COMPLETE_AND_PASS_REAL, engine.nextAction(1_020L))
        assertEquals(shift1, engine.ptsShiftUs)

        val track2AnchorUs = 180_000_000L
        engine.beginWarmUp(
            anchorPtsUs = track2AnchorUs,
            sampleRateHz = 96_000,
            frameBytes = 8,
            warmUpMs = 20,
            generation = 2L,
            nowMs = 2_000L,
        )
        assertEquals(track2AnchorUs + shift1, engine.currentSilencePtsUs())
        assertEquals(179_980_000L, engine.adjustPositionUs(179_980_000L + shift1))
        assertEquals(track2AnchorUs, engine.adjustPositionUs(track2AnchorUs + shift1 + 5_000L))

        val chunk2 = engine.computeSilenceChunkBytes()
        engine.onSilenceConsumed(consumedBytes = chunk2, fullyDrained = true)
        assertEquals(track2AnchorUs + shift1 + 20_000L, engine.currentSilencePtsUs())
        engine.markSwitchCompleted(generation = 2L)
        assertEquals(BtWarmUpAction.COMPLETE_AND_PASS_REAL, engine.nextAction(2_020L))

        val expectedTotalShift = shift1 + 20_000L
        assertEquals(expectedTotalShift, engine.ptsShiftUs)
        assertEquals(track2AnchorUs + expectedTotalShift, engine.adjustInputPtsUs(track2AnchorUs))
        assertEquals(track2AnchorUs + 50_000L, engine.adjustPositionUs(track2AnchorUs + expectedTotalShift + 50_000L))
    }
}
