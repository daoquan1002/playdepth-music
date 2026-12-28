/** PlaybackServiceResumptionTest — JVM unit tests for pure Media Resumption and library-tree helpers. */
package com.quandot.musicplayer.core.audio

import androidx.media3.session.MediaConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class PlaybackServiceResumptionTest {
    @Test
    fun isTrustedResumptionClient_allowsSystemUiAndTrustedFlagsOnly() {
        assertTrue(isTrustedResumptionClient(isOwnApp = true, isNotificationController = false, isTrusted = false, packageName = "x"))
        assertTrue(isTrustedResumptionClient(isOwnApp = false, isNotificationController = true, isTrusted = false, packageName = "x"))
        assertTrue(isTrustedResumptionClient(isOwnApp = false, isNotificationController = false, isTrusted = true, packageName = "x"))
        assertTrue(isTrustedResumptionClient(isOwnApp = false, isNotificationController = false, isTrusted = false, packageName = SYSTEM_UI_PACKAGE))
        assertFalse(isTrustedResumptionClient(isOwnApp = false, isNotificationController = false, isTrusted = false, packageName = "com.evil.app"))
    }

    @Test
    fun resolveLibraryRootId_routesRecentAndUntrustedCorrectly() {
        assertEquals(MEDIA_LIBRARY_RECENT_ROOT_ID, resolveLibraryRootId(isTrustedClient = true, isRecentRequest = true))
        assertEquals(MEDIA_LIBRARY_ROOT_ID, resolveLibraryRootId(isTrustedClient = true, isRecentRequest = false))
        assertEquals(MEDIA_LIBRARY_EMPTY_ROOT_ID, resolveLibraryRootId(isTrustedClient = false, isRecentRequest = true))
        assertEquals(MEDIA_LIBRARY_EMPTY_ROOT_ID, resolveLibraryRootId(isTrustedClient = false, isRecentRequest = false))
    }

    @Test
    fun resolveResumptionStart_restoresMatchedTrackAndClampsPosition() {
        val ids = listOf(10L, 20L, 30L)
        val durations = listOf(100_000L, 200_000L, 150_000L)

        assertEquals(ResumptionStart(1, 45_000L), resolveResumptionStart(ids, durations, 20L, 45_000L))
        assertEquals(ResumptionStart(1, 200_000L), resolveResumptionStart(ids, durations, 20L, 999_000L))
        assertEquals(ResumptionStart(0, 0L), resolveResumptionStart(ids, durations, 999L, 45_000L))
        assertEquals(ResumptionStart(0, 0L), resolveResumptionStart(emptyList(), emptyList(), 20L, 10_000L))
    }

    @Test
    fun computeResumptionCompletion_mapsStatusAndRatio() {
        val notPlayed = computeResumptionCompletion(positionMs = 0L, durationMs = 200_000L)
        assertEquals(MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED, notPlayed.status)
        assertEquals(0.0, notPlayed.percentage, 0.0001)

        val partial = computeResumptionCompletion(positionMs = 50_000L, durationMs = 200_000L)
        assertEquals(MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED, partial.status)
        assertEquals(0.25, partial.percentage, 0.0001)

        val finished = computeResumptionCompletion(positionMs = 199_500L, durationMs = 200_000L)
        assertEquals(MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED, finished.status)
        assertEquals(0.9975, finished.percentage, 0.0001)
    }
}
