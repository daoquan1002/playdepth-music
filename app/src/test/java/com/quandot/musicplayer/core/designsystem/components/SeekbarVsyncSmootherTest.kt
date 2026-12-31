/** SeekbarVsyncSmootherTest — Unit tests for UI-only VSync seekbar interpolation and anti-jitter guards. */
package com.quandot.musicplayer.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class SeekbarVsyncSmootherTest {

    @Test
    fun resolveValidatedLiveAnchorFraction_rejectsPendingSeekAndLargeDrift() {
        assertNull(
            resolveValidatedLiveAnchorFraction(
                livePosMs = null,
                durationMs = 100_000L,
                flowFraction = 0.2f,
                hasPendingUserSeek = false,
            ),
        )
        assertNull(
            resolveValidatedLiveAnchorFraction(
                livePosMs = 50_000L,
                durationMs = 100_000L,
                flowFraction = 0.5f,
                hasPendingUserSeek = true,
            ),
        )
        assertNull(
            resolveValidatedLiveAnchorFraction(
                livePosMs = 95_000L,
                durationMs = 100_000L,
                flowFraction = 0.01f,
                hasPendingUserSeek = false,
            ),
        )
        assertEquals(
            0.52f,
            resolveValidatedLiveAnchorFraction(
                livePosMs = 52_000L,
                durationMs = 100_000L,
                flowFraction = 0.50f,
                hasPendingUserSeek = false,
            ) ?: -1f,
            1e-6f,
        )
    }

    @Test
    fun resolveValidatedLiveAnchorFraction_rejectsBufferingZeroWhenFlowHasProgressed() {
        assertNull(
            resolveValidatedLiveAnchorFraction(
                livePosMs = 0L,
                durationMs = 100_000L,
                flowFraction = 0.04f,
                hasPendingUserSeek = false,
                isLiveAnchorBuffering = true,
            ),
        )
        assertEquals(
            0f,
            resolveValidatedLiveAnchorFraction(
                livePosMs = 0L,
                durationMs = 100_000L,
                flowFraction = 0.0f,
                hasPendingUserSeek = false,
                isLiveAnchorBuffering = true,
            ) ?: -1f,
            1e-6f,
        )
        assertEquals(
            0f,
            resolveValidatedLiveAnchorFraction(
                livePosMs = 0L,
                durationMs = 100_000L,
                flowFraction = 0.04f,
                hasPendingUserSeek = false,
                isLiveAnchorBuffering = false,
            ) ?: -1f,
            1e-6f,
        )
        assertEquals(
            0.04f,
            resolveValidatedLiveAnchorFraction(
                livePosMs = 4_000L,
                durationMs = 100_000L,
                flowFraction = 0.04f,
                hasPendingUserSeek = false,
                isLiveAnchorBuffering = true,
            ) ?: -1f,
            1e-6f,
        )
    }

    @Test
    fun computeNextVsyncSeekbarFraction_snapsOnLargeJumpAndGuardsWarmup() {
        assertEquals(
            0.40f,
            computeNextVsyncSeekbarFraction(
                currentSmooth = 0.42f,
                flowFraction = 0.40f,
                liveFraction = 0.425f,
                dtSec = 0.016f,
                durationMs = 100_000L,
                playbackSpeed = 1f,
                maxExtrapolationMs = 180f,
                isWarmingUp = true,
            ),
            1e-6f,
        )

        assertEquals(
            0.75f,
            computeNextVsyncSeekbarFraction(
                currentSmooth = 0.20f,
                flowFraction = 0.75f,
                liveFraction = 0.75f,
                dtSec = 0.016f,
                durationMs = 100_000L,
                playbackSpeed = 1f,
                maxExtrapolationMs = 180f,
                isWarmingUp = false,
            ),
            1e-6f,
        )
    }

    @Test
    fun computeNextVsyncSeekbarFraction_holdsTinyBackwardJitterAndCapsFallbackExtrapolation() {
        assertEquals(
            0.5010f,
            computeNextVsyncSeekbarFraction(
                currentSmooth = 0.5010f,
                flowFraction = 0.5005f,
                liveFraction = 0.5005f,
                dtSec = 0.016f,
                durationMs = 200_000L,
                playbackSpeed = 1f,
                maxExtrapolationMs = 180f,
                isWarmingUp = false,
            ),
            1e-6f,
        )

        val backwardSeek = computeNextVsyncSeekbarFraction(
            currentSmooth = 0.5000f,
            flowFraction = 0.4950f,
            liveFraction = 0.4950f,
            dtSec = 0.016f,
            durationMs = 200_000L,
            playbackSpeed = 1f,
            maxExtrapolationMs = 180f,
            isWarmingUp = false,
        )
        assertEquals(0.4950f, backwardSeek, 1e-6f)

        val fallback = computeNextVsyncSeekbarFraction(
            currentSmooth = 0.2500f,
            flowFraction = 0.2500f,
            liveFraction = null,
            dtSec = 0.016f,
            durationMs = 100_000L,
            playbackSpeed = 1.5f,
            maxExtrapolationMs = 180f,
            isWarmingUp = false,
        )
        assertTrue(fallback > 0.2500f)
        assertEquals(0.25024f, fallback, 1e-5f)

        val capped = computeNextVsyncSeekbarFraction(
            currentSmooth = 0.2530f,
            flowFraction = 0.2500f,
            liveFraction = null,
            dtSec = 0.050f,
            durationMs = 100_000L,
            playbackSpeed = 1f,
            maxExtrapolationMs = 450f,
            isWarmingUp = false,
        )
        assertEquals(0.2535f, capped, 1e-5f)

        val cappedAtCeiling = computeNextVsyncSeekbarFraction(
            currentSmooth = 0.2544f,
            flowFraction = 0.2500f,
            liveFraction = null,
            dtSec = 0.050f,
            durationMs = 100_000L,
            playbackSpeed = 1f,
            maxExtrapolationMs = 450f,
            isWarmingUp = false,
        )
        assertEquals(0.2545f, cappedAtCeiling, 1e-5f)
    }
}
