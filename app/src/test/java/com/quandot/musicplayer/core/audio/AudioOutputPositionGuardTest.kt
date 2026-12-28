/** AudioOutputPositionGuardTest — Unit tests for Media3 AudioOutput hardware clock jump detection and clamping. */
package com.quandot.musicplayer.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class AudioOutputPositionGuardTest {

    @Test
    fun normalPlayback_andLongOffloadSleep_passWithoutFalseAnomalies() {
        val guard = AudioOutputPositionGuard()
        var nowUs = 1_000_000L
        guard.onPlay(nowUs)

        nowUs += 250_000L
        val first = guard.filterPositionUs(rawPosUs = 250_000L, nowRealtimeUs = nowUs)
        assertEquals(250_000L, first.positionUs)
        assertFalse(first.anomalyDetected)

        nowUs += 30_000_000L
        val afterOffloadSleep = guard.filterPositionUs(rawPosUs = 30_250_000L, nowRealtimeUs = nowUs)
        assertEquals(30_250_000L, afterOffloadSleep.positionUs)
        assertFalse(afterOffloadSleep.anomalyDetected)
    }

    @Test
    fun startupStallAtZero_followedByInitialTimestampSnap_doesNotFalseTrigger() {
        val guard = AudioOutputPositionGuard()
        var nowUs = 5_000_000L
        guard.onPlay(nowUs)

        repeat(30) {
            nowUs += 20_000L
            val stalled = guard.filterPositionUs(rawPosUs = 0L, nowRealtimeUs = nowUs)
            assertEquals(0L, stalled.positionUs)
            assertFalse(stalled.anomalyDetected)
        }

        nowUs += 10_000L
        val snapped = guard.filterPositionUs(rawPosUs = 610_000L, nowRealtimeUs = nowUs)
        assertEquals(610_000L, snapped.positionUs)
        assertFalse(snapped.anomalyDetected)
    }

    @Test
    fun pausedState_blocksForwardDriftAndFlagsLargeJumpOnce() {
        val guard = AudioOutputPositionGuard()
        var nowUs = 10_000_000L
        guard.onPlay(nowUs)
        nowUs += 60_000_000L
        assertEquals(60_000_000L, guard.filterPositionUs(60_000_000L, nowUs).positionUs)

        guard.onPause(nowUs)
        nowUs += 1_000_000L
        val minorDrift = guard.filterPositionUs(rawPosUs = 60_200_000L, nowRealtimeUs = nowUs)
        assertEquals(60_000_000L, minorDrift.positionUs)
        assertFalse(minorDrift.anomalyDetected)

        nowUs += 1_000_000L
        val majorJump = guard.filterPositionUs(rawPosUs = 85_000_000L, nowRealtimeUs = nowUs)
        assertEquals(60_000_000L, majorJump.positionUs)
        assertTrue(majorJump.anomalyDetected)
        assertEquals(25_000_000L, majorJump.rawJumpDeltaUs)

        val repeatedJump = guard.filterPositionUs(rawPosUs = 85_000_000L, nowRealtimeUs = nowUs + 50_000L)
        assertEquals(60_000_000L, repeatedJump.positionUs)
        assertFalse(repeatedJump.anomalyDetected)
    }

    @Test
    fun resumeAfterLongPause_catchesImmediateWrapAroundOrOffloadJump() {
        val guard = AudioOutputPositionGuard()
        var nowUs = 1_000_000L
        guard.onPlay(nowUs)
        nowUs += 60_000_000L
        guard.filterPositionUs(rawPosUs = 60_000_000L, nowRealtimeUs = nowUs)
        guard.onPause(nowUs)

        nowUs += 600_000_000L
        guard.onPlay(nowUs)
        nowUs += 20_000L

        val jumped = guard.filterPositionUs(rawPosUs = 85_000_000L, nowRealtimeUs = nowUs)
        assertEquals(60_020_000L, jumped.positionUs)
        assertTrue(jumped.anomalyDetected)
    }

    @Test
    fun liveRouteSwitchJump_clampsReportsOnceAndRecoversAfterReset() {
        val guard = AudioOutputPositionGuard()
        var nowUs = 2_000_000L
        guard.onPlay(nowUs)
        nowUs += 60_000_000L
        guard.filterPositionUs(rawPosUs = 60_000_000L, nowRealtimeUs = nowUs)

        nowUs += 20_000L
        val firstJump = guard.filterPositionUs(rawPosUs = 60_600_000L, nowRealtimeUs = nowUs)
        assertEquals(60_020_000L, firstJump.positionUs)
        assertTrue(firstJump.anomalyDetected)

        nowUs += 20_000L
        val secondJump = guard.filterPositionUs(rawPosUs = 61_000_000L, nowRealtimeUs = nowUs)
        assertEquals(60_040_000L, secondJump.positionUs)
        assertFalse(secondJump.anomalyDetected)

        guard.reset()
        guard.onPlay(nowUs)
        nowUs += 100_000L
        val fresh = guard.filterPositionUs(rawPosUs = 100_000L, nowRealtimeUs = nowUs)
        assertEquals(100_000L, fresh.positionUs)
        assertFalse(fresh.anomalyDetected)
    }

    @Test
    fun recoverableWriteError_freezesClockUntilReset() {
        val guard = AudioOutputPositionGuard()
        var nowUs = 1_000_000L
        guard.onPlay(nowUs)
        nowUs += 15_000_000L
        guard.filterPositionUs(rawPosUs = 15_000_000L, nowRealtimeUs = nowUs)

        guard.onRecoverableError()
        nowUs += 50_000L
        val frozen = guard.filterPositionUs(rawPosUs = 45_000_000L, nowRealtimeUs = nowUs)
        assertEquals(15_000_000L, frozen.positionUs)
        assertFalse(frozen.anomalyDetected)

        guard.reset()
        guard.onPlay(nowUs)
        nowUs += 50_000L
        val afterReset = guard.filterPositionUs(rawPosUs = 50_000L, nowRealtimeUs = nowUs)
        assertEquals(50_000L, afterReset.positionUs)
        assertFalse(afterReset.anomalyDetected)
    }
}
