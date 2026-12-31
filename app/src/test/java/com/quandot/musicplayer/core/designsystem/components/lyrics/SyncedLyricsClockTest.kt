/** SyncedLyricsClockTest — Unit tests for monotonic synced-lyrics clock smoothing and speed scaling. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.quandot.musicplayer.core.database.lyrics.DetectedScript
import com.quandot.musicplayer.core.database.lyrics.ScriptAnalysisResult
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricsDisplayMode
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig

// ═══ Unit Tests ═══
class SyncedLyricsClockTest {

    @Test
    fun computeNextClockPositionMs_prefersLiveHardwarePositionOverStaleAnchor() {
        val next = computeNextClockPositionMs(
            livePosMs = 10_087L,
            anchorPosMs = 10_000L,
            elapsedNanos = 50_000_000L,
            playbackSpeed = 1f,
            currentSmoothMs = 10_060L,
            isPlaying = true,
            hasClockAdvanced = true,
            animationsEnabled = true,
        )
        assertEquals(10_087L, next)
    }

    @Test
    fun computeNextClockPositionMs_scalesFallbackInterpolationByPlaybackSpeed() {
        val fast = computeNextClockPositionMs(
            livePosMs = null,
            anchorPosMs = 5_000L,
            elapsedNanos = 100_000_000L,
            playbackSpeed = 1.5f,
            currentSmoothMs = 5_000L,
            isPlaying = true,
            hasClockAdvanced = true,
            animationsEnabled = true,
        )
        assertEquals(5_150L, fast)

        val slow = computeNextClockPositionMs(
            livePosMs = null,
            anchorPosMs = 5_000L,
            elapsedNanos = 100_000_000L,
            playbackSpeed = 0.5f,
            currentSmoothMs = 5_000L,
            isPlaying = true,
            hasClockAdvanced = true,
            animationsEnabled = true,
        )
        assertEquals(5_050L, slow)
    }

    @Test
    fun computeNextClockPositionMs_absorbsTinyBackwardJitterAndSnapsLargeBackwardSeek() {
        val held = computeNextClockPositionMs(
            livePosMs = 10_000L,
            anchorPosMs = 10_020L,
            elapsedNanos = 10_000_000L,
            playbackSpeed = 1f,
            currentSmoothMs = 10_025L,
            isPlaying = true,
            hasClockAdvanced = true,
            animationsEnabled = true,
        )
        assertEquals(10_025L, held)

        val snapped = computeNextClockPositionMs(
            livePosMs = 2_000L,
            anchorPosMs = 2_000L,
            elapsedNanos = 0L,
            playbackSpeed = 1f,
            currentSmoothMs = 10_025L,
            isPlaying = true,
            hasClockAdvanced = true,
            animationsEnabled = true,
        )
        assertEquals(2_000L, snapped)
    }

    @Test
    fun shouldAcceptLivePositionMs_guardsAgainstStaleLivePosImmediatelyAfterSeek() {
        assertFalse(
            shouldAcceptLivePositionMs(
                livePosMs = 30_000L,
                anchorPosMs = 10_000L,
                elapsedSinceAnchorNs = 40_000_000L,
            ),
        )
        assertTrue(
            shouldAcceptLivePositionMs(
                livePosMs = 10_080L,
                anchorPosMs = 10_000L,
                elapsedSinceAnchorNs = 40_000_000L,
            ),
        )
        assertTrue(
            shouldAcceptLivePositionMs(
                livePosMs = 30_000L,
                anchorPosMs = 10_000L,
                elapsedSinceAnchorNs = WORD_SYNC_LIVE_SEEK_SETTLE_NS,
            ),
        )
    }

    @Test
    fun lyricsPlaybackClock_staysMonotonicWithDisplayLeadAndSnapsOnSeekOrWarmup() {
        val clock = LyricsPlaybackClock()
        val ms = 1_000_000L
        clock.reset(initialPosMs = 10_000L, nowNanos = 0L)

        val t1 = clock.advanceFrame(
            livePosMs = 10_016L,
            nowNanos = 16L * ms,
            playbackSpeed = 1f,
            displayLeadMs = 24L,
            isPlaying = true,
            isWarmingUp = false,
        )
        assertEquals(10_040L, t1)

        val tJitter = clock.advanceFrame(
            livePosMs = 10_005L,
            nowNanos = 32L * ms,
            playbackSpeed = 1f,
            displayLeadMs = 24L,
            isPlaying = true,
            isWarmingUp = false,
        )
        assertEquals(10_040L, tJitter)

        val tWarmup = clock.advanceFrame(
            livePosMs = 10_100L,
            nowNanos = 64L * ms,
            playbackSpeed = 1f,
            displayLeadMs = 24L,
            isPlaying = true,
            isWarmingUp = true,
        )
        assertEquals(10_040L, tWarmup)

        val tSeekBack = clock.advanceFrame(
            livePosMs = 4_000L,
            nowNanos = 80L * ms,
            playbackSpeed = 1f,
            displayLeadMs = 24L,
            isPlaying = true,
            isWarmingUp = false,
        )
        assertEquals(4_024L, tSeekBack)

        val tFallback = clock.advanceFrame(
            livePosMs = null,
            nowNanos = 180L * ms,
            playbackSpeed = 1.5f,
            displayLeadMs = 0L,
            isPlaying = true,
            isWarmingUp = false,
        )
        assertEquals(4_150L, tFallback)
    }

    @Test
    fun scaleDisplayLeadMs_scalesWithSpeedAndClampsToMax() {
        assertEquals(0L, scaleDisplayLeadMs(0L, 1f))
        assertEquals(30L, scaleDisplayLeadMs(20L, 1.5f))
        assertEquals(MAX_DISPLAY_PRESENTATION_LEAD_MS, scaleDisplayLeadMs(60L, 2.0f))
    }

    @Test
    fun liveSeekGuardAndLineWakeupHelpers_handleSlowSeekCeilingOffsetSpeedAndPanelToggle() {
        assertFalse(
            shouldAcceptLivePositionMs(
                livePosMs = 5_000L,
                anchorPosMs = 40_000L,
                elapsedSinceAnchorNs = 500_000_000L,
                isSeekPending = true,
            ),
        )
        assertTrue(
            shouldAcceptLivePositionMs(
                livePosMs = 39_900L,
                anchorPosMs = 40_000L,
                elapsedSinceAnchorNs = 50_000_000L,
                isSeekPending = true,
            ),
        )
        assertTrue(
            shouldAcceptLivePositionMs(
                livePosMs = 5_000L,
                anchorPosMs = 40_000L,
                elapsedSinceAnchorNs = 1_500_000_000L,
                isSeekPending = true,
            ),
        )

        assertEquals(null, computeLineSyncWakeupDelayMs(effectivePosMs = 1_000L, nextBoundaryMs = Long.MAX_VALUE, playbackSpeed = 1f))
        assertEquals(200L, computeLineSyncWakeupDelayMs(effectivePosMs = 1_000L, nextBoundaryMs = 1_300L, playbackSpeed = 1.5f))
        assertEquals(2_000L, computeLineSyncWakeupDelayMs(effectivePosMs = 1_000L, nextBoundaryMs = 8_000L, playbackSpeed = 1f))

        assertFalse(shouldResetLyricsBrowseState(wasPanelOpen = true, isPanelOpen = true))
        assertFalse(shouldResetLyricsBrowseState(wasPanelOpen = true, isPanelOpen = false))
        assertTrue(shouldResetLyricsBrowseState(wasPanelOpen = false, isPanelOpen = true))
    }

    @Test
    fun stepLyricsScrollSpring_convergesWithoutOvershootAndPreservesVelocityOnTargetShift() {
        var remaining = 140f
        var velocity = 0f
        var maxMoved = 0f
        var steps = 0
        while (steps < 120) {
            val step = stepLyricsScrollSpring(remainingPx = remaining, velocityPxPerSec = velocity, dtSec = 0.0083f)
            remaining -= step.displacementPx
            velocity = step.velocityPxPerSec
            maxMoved += step.displacementPx
            assertTrue("Scroll spring must not overshoot target: remaining=$remaining", remaining >= -0.01f)
            if (steps == 10) {
                assertTrue("Velocity must build smoothly mid-scroll", velocity > 0f)
                val interrupted = stepLyricsScrollSpring(
                    remainingPx = remaining + 120f,
                    velocityPxPerSec = velocity,
                    dtSec = 0.0083f,
                )
                assertTrue("Velocity must be preserved across line changes", interrupted.velocityPxPerSec > velocity * 0.8f)
            }
            if (step.settled) break
            steps++
        }
        assertEquals(0f, remaining, 0.01f)
        assertTrue("Expected spring to settle within 1s at 120Hz", steps < 120)
        assertEquals(140f, maxMoved, 0.05f)
    }

    @Test
    fun toolbarVisibilityGuards_suppressPreLayoutAndPreSnapFlicker() {
        assertFalse(
            isLyricsListNonScrollable(
                totalItemsCount = 0,
                hasVisibleItems = false,
                canScrollForward = false,
                canScrollBackward = false,
                viewportReady = true,
            ),
        )
        assertFalse(
            isLyricsListNonScrollable(
                totalItemsCount = 12,
                hasVisibleItems = true,
                canScrollForward = false,
                canScrollBackward = false,
                viewportReady = false,
            ),
        )
        assertTrue(
            isLyricsListNonScrollable(
                totalItemsCount = 3,
                hasVisibleItems = true,
                canScrollForward = false,
                canScrollBackward = false,
                viewportReady = true,
            ),
        )
        assertFalse(
            isLyricsListNonScrollable(
                totalItemsCount = 24,
                hasVisibleItems = true,
                canScrollForward = true,
                canScrollBackward = false,
                viewportReady = true,
            ),
        )

        assertFalse(
            shouldShowOffscreenSyncButton(
                autoScrollEnabled = false,
                isManualBrowsing = false,
                isPanelActive = true,
                hasInitialSnapped = false,
                viewportReady = true,
                hasVisibleItems = true,
                targetIndex = 10,
                isTargetVisible = false,
            ),
        )
        assertFalse(
            shouldShowOffscreenSyncButton(
                autoScrollEnabled = false,
                isManualBrowsing = false,
                isPanelActive = true,
                hasInitialSnapped = true,
                viewportReady = false,
                hasVisibleItems = false,
                targetIndex = 10,
                isTargetVisible = false,
            ),
        )
        assertTrue(
            shouldShowOffscreenSyncButton(
                autoScrollEnabled = false,
                isManualBrowsing = false,
                isPanelActive = true,
                hasInitialSnapped = true,
                viewportReady = true,
                hasVisibleItems = true,
                targetIndex = 10,
                isTargetVisible = false,
            ),
        )
        assertFalse(
            shouldShowOffscreenSyncButton(
                autoScrollEnabled = true,
                isManualBrowsing = false,
                isPanelActive = true,
                hasInitialSnapped = true,
                viewportReady = true,
                hasVisibleItems = true,
                targetIndex = 10,
                isTargetVisible = false,
            ),
        )

        val baseDoc = LyricDocument(
            lines = listOf(LyricLine(startMs = 0L, endMs = 2_000L, text = "こんにちは")),
            source = LyricSource.LRCLIB_REMOTE,
            isWordSynced = false,
        )
        val jaScript = ScriptAnalysisResult(
            primaryScript = DetectedScript.JAPANESE_MIXED,
            supportsOfflineIcu = false,
            requiresOnlineTransliteration = true,
            skipEnhancement = false,
        )
        assertTrue(
            shouldPrestartLyricsEnhancement(
                resolvedBase = baseDoc,
                resolvedEnhanced = baseDoc,
                detectedScript = jaScript,
                preferredMode = LyricsDisplayMode.ORIGINAL_ONLY,
                enhancementConfig = LyricsEnhancementConfig(autoTranslate = true),
            ),
        )
        assertFalse(
            shouldPrestartLyricsEnhancement(
                resolvedBase = baseDoc,
                resolvedEnhanced = baseDoc.copy(lines = listOf(baseDoc.lines.first().copy(translation = "Xin chao"))),
                detectedScript = jaScript,
                preferredMode = LyricsDisplayMode.WITH_TRANSLATION,
                enhancementConfig = LyricsEnhancementConfig(autoTranslate = true),
            ),
        )
    }

    @Test
    fun syncFlowGuards_ignoreStaleLaggingPollAndCrossSongInitialPosition() {
        assertEquals(
            0L,
            resolveInitialSyncedClockPosMs(
                livePosMs = null,
                anchorSongId = 101L,
                expectedSongId = 202L,
                flowPosMs = 185_000L,
            ),
        )
        assertEquals(
            92_000L,
            resolveInitialSyncedClockPosMs(
                livePosMs = null,
                anchorSongId = null,
                expectedSongId = 202L,
                flowPosMs = 92_000L,
            ),
        )
        assertFalse(
            shouldSnapLiveClockFromPositionFlow(
                flowPosMs = 185_000L,
                previousFlowPosMs = Long.MIN_VALUE,
                elapsedFlowNs = 0L,
                playbackSpeed = 1f,
                clockAnchorPosMs = 30L,
                isSeekPending = false,
            ),
        )
        assertFalse(
            shouldSnapLiveClockFromPositionFlow(
                flowPosMs = 11_000L,
                previousFlowPosMs = 10_000L,
                elapsedFlowNs = 1_000_000_000L,
                playbackSpeed = 1f,
                clockAnchorPosMs = 11_400L,
                isSeekPending = false,
            ),
        )
        assertTrue(
            shouldSnapLiveClockFromPositionFlow(
                flowPosMs = 42_000L,
                previousFlowPosMs = 10_000L,
                elapsedFlowNs = 500_000_000L,
                playbackSpeed = 1f,
                clockAnchorPosMs = 11_400L,
                isSeekPending = false,
            ),
        )
        assertTrue(
            shouldSnapLiveClockFromPositionFlow(
                flowPosMs = 2_000L,
                previousFlowPosMs = 45_000L,
                elapsedFlowNs = 500_000_000L,
                playbackSpeed = 1f,
                clockAnchorPosMs = 45_200L,
                isSeekPending = false,
            ),
        )
        assertEquals(
            30_050L,
            resolveNonVsyncFlowPositionMs(
                flowPosMs = 29_980L,
                previousFlowPosMs = 29_500L,
                livePosMs = 30_050L,
                currentSmoothPosMs = 30_020L,
                isSeekPending = false,
                isPlaying = true,
            ),
        )
        assertEquals(
            12_000L,
            resolveNonVsyncFlowPositionMs(
                flowPosMs = 12_000L,
                previousFlowPosMs = 30_000L,
                livePosMs = 30_050L,
                currentSmoothPosMs = 30_020L,
                isSeekPending = true,
                isPlaying = true,
            ),
        )
        assertTrue(isScrollStepStalledAtEdge(displacementPx = 0.12f, consumedPx = 0f))
        assertFalse(isScrollStepStalledAtEdge(displacementPx = 0.12f, consumedPx = 0.12f))
        assertFalse(isScrollStepStalledAtEdge(displacementPx = 0.02f, consumedPx = 0f))
    }
}
