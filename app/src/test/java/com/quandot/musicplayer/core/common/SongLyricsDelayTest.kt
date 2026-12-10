package com.quandot.musicplayer.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongLyricsDelayTest {

    @Test
    fun updateAndDecodeSongLyricsDelayMap_isolatesOffsetsPerSongAndPrunesZero() {
        val keyA = songLyricsDelayKey(songId = 101L, path = "/storage/emulated/0/Music/track_a.flac", contentUri = null)
        val keyB = songLyricsDelayKey(songId = 202L, path = "/storage/emulated/0/Music/track_b.mp3", contentUri = null)
        val keyUriOnly = songLyricsDelayKey(songId = 303L, path = "", contentUri = "content://media/external/audio/media/303")
        val keyIdOnly = songLyricsDelayKey(songId = 404L, path = "", contentUri = "")

        assertEquals("/storage/emulated/0/Music/track_a.flac", keyA)
        assertEquals("content://media/external/audio/media/303", keyUriOnly)
        assertEquals("id:404", keyIdOnly)

        var map = emptyMap<String, Int>()
        map = updateSongLyricsDelayMapByKey(map, keyA, 350)
        map = updateSongLyricsDelayMapByKey(map, keyB, -500)
        map = updateSongLyricsDelayMapByKey(map, keyUriOnly, 2500) // clamped to +2000
        map = updateSongLyricsDelayMapByKey(map, keyIdOnly, -150)

        assertEquals(350, map[keyA])
        assertEquals(-500, map[keyB])
        assertEquals(2000, map[keyUriOnly])
        assertEquals(-150, map[keyIdOnly])

        val encoded = encodeSongLyricsDelays(map)
        val decoded = decodeSongLyricsDelays(encoded)
        assertEquals(map, decoded)

        // Resetting song A removes only song A's entry while leaving song B intact
        val afterResetA = updateSongLyricsDelayMapByKey(decoded, keyA, 0)
        assertFalse(keyA in afterResetA)
        assertEquals(-500, afterResetA[keyB])
        assertTrue(keyUriOnly in afterResetA)
        assertEquals(-150, afterResetA[keyIdOnly])
    }

    @Test
    fun decodeSongLyricsDelays_ignoresMalformedJsonAndFiltersZeroes() {
        assertTrue(decodeSongLyricsDelays("not valid json").isEmpty())
        val decoded = decodeSongLyricsDelays("""{"songA": 150, "songZero": 0, "songHigh": -9000}""")
        assertEquals(mapOf("songA" to 150, "songHigh" to -2000), decoded)
    }
}
