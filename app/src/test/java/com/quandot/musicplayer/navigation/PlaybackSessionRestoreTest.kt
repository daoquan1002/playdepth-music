/**
 * PlaybackSessionRestoreTest — Unit tests for live external MediaItem reconstruction,
 * session restoration gating, and NowPlaying base-layer visibility guards.
 *
 * @remarks
 * Verifies that external `content://` tracks survive `MainActivity` closure + `MediaController`
 * reconnection even when the library list is empty or lacks the synthetic song ID, and ensures
 * `MainScreen` never hides the base UI while `currentSong` is `null`.
 *
 * @see MusicViewModel
 */
package com.quandot.musicplayer.navigation

// External SDK / Jetpack / third-party libraries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Internal modules

import com.quandot.musicplayer.core.audio.MediaItemSnapshot
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.parseMediaIdParts
import com.quandot.musicplayer.core.audio.ReconstructedTrackFields
import com.quandot.musicplayer.core.audio.resolveReconstructedTrackFields
import com.quandot.musicplayer.core.audio.shouldRestorePlaybackState
import com.quandot.musicplayer.core.audio.stripGradientQueryParamsFromUrl
import com.quandot.musicplayer.core.audio.resolveGenericLiveSessionQueues

// ═══ Unit Tests ═══
class PlaybackSessionRestoreTest {

    @Test
    fun shouldRestorePlaybackState_allowsLiveSessionWhenLibraryIsEmpty() {
        assertFalse(shouldRestorePlaybackState(songsEmpty = true, hasActiveMediaItem = false))
        assertTrue(shouldRestorePlaybackState(songsEmpty = true, hasActiveMediaItem = true))
        assertTrue(shouldRestorePlaybackState(songsEmpty = false, hasActiveMediaItem = false))
        assertTrue(shouldRestorePlaybackState(songsEmpty = false, hasActiveMediaItem = true))
    }

    @Test
    fun parseMediaIdParts_extractsSongAndInstanceIdsIncludingNegativeSyntheticIds() {
        assertEquals(42L to 0L, parseMediaIdParts("42"))
        assertEquals(42L to 7L, parseMediaIdParts("42#7"))
        assertEquals(-4611686018427387900L to 3L, parseMediaIdParts("-4611686018427387900#3"))
        assertEquals(null to 0L, parseMediaIdParts("invalid"))
        assertEquals(null to 0L, parseMediaIdParts(null))
    }

    @Test
    fun stripGradientQueryParamsFromUrl_removesGradientParamsWhilePreservingOthers() {
        assertEquals(
            "content://com.android.externalstorage/document/track.flac",
            stripGradientQueryParamsFromUrl(
                "content://com.android.externalstorage/document/track.flac?gradStart=123&gradEnd=456"
            )
        )
        assertEquals(
            "https://cloud.example.com/song.flac?token=abc&size=99#frag",
            stripGradientQueryParamsFromUrl(
                "https://cloud.example.com/song.flac?gradStart=1&token=abc&gradEnd=2&size=99#frag"
            )
        )
    }

    @Test
    fun resolveReconstructedTrackFields_restoresExternalTrackMetadataAndFallbackDuration() {
        val syntheticId = -4611686018427387001L
        val snapshot = MediaItemSnapshot(
            mediaId = "$syntheticId#5",
            title = "External Hi-Res Track",
            artist = "Test Artist",
            albumTitle = "Test Album",
            albumArtist = "Album Artist",
            durationMs = 0L,
            contentUriStr = "content://com.filemanager.provider/audio/123",
            albumArtUriStr = null,
            rawArtworkUriStr = "content://com.filemanager.provider/audio/123?gradStart=111&gradEnd=222",
            path = "",
            songIdExtra = syntheticId,
            albumId = 99L,
            gradStart = 0xFF112233L,
            gradEnd = 0xFF445566L,
            bitDepth = 24,
            codec = "FLAC",
            sampleRate = 96000,
            bitrate = 2304,
        )

        val restored = resolveReconstructedTrackFields(
            snapshot = snapshot,
            fallbackDurationMs = 215_000L,
        )

        assertNotNull(restored)
        restored!!
        assertEquals(syntheticId, restored.id)
        assertEquals(5L, restored.instanceId)
        assertEquals("External Hi-Res Track", restored.title)
        assertEquals("Test Artist", restored.artist)
        assertEquals("Test Album", restored.album)
        assertEquals("Album Artist", restored.albumArtist)
        assertEquals(215_000L, restored.durationMs)
        assertEquals("content://com.filemanager.provider/audio/123", restored.contentUriStr)
        assertEquals("content://com.filemanager.provider/audio/123", restored.albumArtUriStr)
        assertEquals(24, restored.bitDepth)
        assertEquals("FLAC", restored.codec)
        assertEquals(96000, restored.sampleRate)
        assertEquals(2304, restored.bitrate)
        assertEquals(0xFF112233L, restored.gradStart)
        assertEquals(0xFF445566L, restored.gradEnd)
    }

    @Test
    fun resolveGenericLiveSessionQueues_reconstructsExternalContentTrackEvenWithLibraryLoaded() {
        val libraryTrack = ReconstructedTrackFields(
            id = 100L,
            instanceId = 1L,
            title = "Library Song",
            artist = "Lib Artist",
            album = "Lib Album",
            albumArtist = "Lib Artist",
            durationMs = 180_000L,
            contentUriStr = "content://media/external/audio/media/100",
            albumArtUriStr = null,
            path = "/storage/emulated/0/Music/lib.flac",
            albumId = 10L,
            gradStart = 0L,
            gradEnd = 0L,
            sampleRate = 44100,
            bitDepth = 16,
            bitrate = 900,
            codec = "FLAC",
        )
        val externalId = -4611686018427387123L
        val externalSnap = MediaItemSnapshot(
            mediaId = "$externalId#2",
            title = "Opened Content Song",
            artist = "External Artist",
            albumTitle = "External Album",
            durationMs = 240_000L,
            contentUriStr = "content://media/external/file/999",
            codec = "WAV",
            bitDepth = 24,
        )

        var nextAllocated = 10L
        val (queue, originalQueue, activeTrack) = resolveGenericLiveSessionQueues(
            liveSnapshots = listOf(externalSnap),
            activeSnapshot = externalSnap,
            activeMediaIdx = 0,
            activeDurationMs = 240_000L,
            songMap = mapOf(libraryTrack.id to libraryTrack),
            fallbackSongs = listOf(libraryTrack),
            existingOrigQueue = listOf(libraryTrack),
            isServiceShuffled = false,
            idOf = ReconstructedTrackFields::id,
            instanceIdOf = ReconstructedTrackFields::instanceId,
            withInstanceId = { track, instId -> track.copy(instanceId = instId) },
            fromSnapshot = ::resolveReconstructedTrackFields,
            allocateInstanceId = { parsed -> parsed ?: nextAllocated++ },
        )

        assertEquals(1, queue.size)
        assertEquals(externalId, queue.first().id)
        assertEquals(2L, queue.first().instanceId)
        assertEquals("Opened Content Song", activeTrack?.title)
        assertEquals("content://media/external/file/999", activeTrack?.contentUriStr)
        assertEquals(1, originalQueue.size)
        assertEquals(externalId, originalQueue.first().id)
    }

    @Test
    fun shouldHideBaseLayerForNowPlaying_neverHidesWhenCurrentSongIsNull() {
        assertFalse(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = false,
                isSheetFullyCovering = true,
                dragFraction = 0f,
                backProgress = 0f,
                nowPlayingCoverage = 1f,
            )
        )
        assertTrue(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = true,
                isSheetFullyCovering = true,
                dragFraction = 0f,
                backProgress = 0f,
                nowPlayingCoverage = 1f,
            )
        )
        assertFalse(
            shouldHideBaseLayerForNowPlaying(
                hasCurrentSong = true,
                isSheetFullyCovering = false,
                dragFraction = 0f,
                backProgress = 0f,
                nowPlayingCoverage = 0.5f,
            )
        )
    }
}
