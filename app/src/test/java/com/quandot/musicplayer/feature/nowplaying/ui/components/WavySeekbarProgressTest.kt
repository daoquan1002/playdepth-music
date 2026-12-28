/** WavySeekbarProgressTest — Pure JVM regression tests for NowPlayingSeekbar timing and rewind helpers. */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Seekbar Progress Regression Tests ═══
class WavySeekbarProgressTest {

    @Test
    fun computeClampedWavyDtSec_clampsFrameIntervalsAndHandlesFirstFrame() {
        assertEquals(0f, computeClampedWavyDtSec(lastCommittedNanos = 0L, nowNanos = 16_000_000L), 1e-6f)
        assertEquals(0.016f, computeClampedWavyDtSec(lastCommittedNanos = 1_000_000L, nowNanos = 17_000_000L), 1e-6f)
        assertEquals(0.08f, computeClampedWavyDtSec(lastCommittedNanos = 1_000_000L, nowNanos = 500_000_000L), 1e-6f)
    }

    @Test
    fun shouldStartTrackEndSpringRewind_triggersOnlyOnWrapWhenAnimatedAndOutsideCooldown() {
        assertTrue(
            shouldStartTrackEndSpringRewind(
                prevFraction = 0.92f,
                currFraction = 0.01f,
                animationsEnabled = true,
                msSinceUserSeekEnd = 700L,
            ),
        )
        assertFalse(
            shouldStartTrackEndSpringRewind(
                prevFraction = 0.92f,
                currFraction = 0.01f,
                animationsEnabled = false,
                msSinceUserSeekEnd = 700L,
            ),
        )
        assertFalse(
            shouldStartTrackEndSpringRewind(
                prevFraction = 0.50f,
                currFraction = 0.01f,
                animationsEnabled = true,
                msSinceUserSeekEnd = 700L,
            ),
        )
        assertFalse(
            shouldStartTrackEndSpringRewind(
                prevFraction = 0.92f,
                currFraction = 0.01f,
                animationsEnabled = true,
                msSinceUserSeekEnd = 250L,
            ),
        )
    }
}
