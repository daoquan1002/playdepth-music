package com.quandot.musicplayer.core.designsystem.components.lyrics

import com.quandot.musicplayer.core.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Test

class NowPlayingLyricsStateTest {

    @Test
    fun resolveActiveLyricState_lineSyncedOverlappingVocals_highlightsBothAndKeepsLongerLineActive() {
        val lines = listOf(
            LyricLine(startMs = 347L, endMs = 3694L, text = "Hey, hey, hey, hey, hey", agent = "v1"),
            LyricLine(startMs = 420L, endMs = 2260L, text = "Hey", agent = "v1"),
            LyricLine(startMs = 4017L, endMs = 6337L, text = "Hey", agent = "v1"),
            LyricLine(startMs = 4017L, endMs = 7436L, text = "Hey, hey, hey, hey, hey", agent = "v1"),
        )

        // Before overlap starts (350ms): only line 0 is active
        val s1 = resolveActiveLyricState(lines, positionMs = 350L, isWordSynced = false)
        assertEquals(setOf(0), s1.activeIndices)

        // During overlap (1000ms): both main line (0) and sustained "Hey" (1) are active
        val s2 = resolveActiveLyricState(lines, positionMs = 1000L, isWordSynced = false)
        assertEquals(setOf(0, 1), s2.activeIndices)

        // After "Hey" ends at 2260ms (2600ms): line 1 dims while line 0 stays active until 3694ms
        val s3 = resolveActiveLyricState(lines, positionMs = 2600L, isWordSynced = false)
        assertEquals(setOf(0), s3.activeIndices)

        // Next overlapping pair with identical startMs (4017ms): both active at 5000ms, then only line 3 at 6800ms
        val s4 = resolveActiveLyricState(lines, positionMs = 5000L, isWordSynced = false)
        assertEquals(setOf(2, 3), s4.activeIndices)

        val s5 = resolveActiveLyricState(lines, positionMs = 6800L, isWordSynced = false)
        assertEquals(setOf(3), s5.activeIndices)
    }

    @Test
    fun resolveActiveLyricState_standardNonOverlappingLrc_highlightsSingleLineOnly() {
        val lines = listOf(
            LyricLine(startMs = 1000L, endMs = 5000L, text = "Line 1"),
            LyricLine(startMs = 5000L, endMs = 9000L, text = "Line 2"),
        )

        val state = resolveActiveLyricState(lines, positionMs = 5200L, isWordSynced = false)
        assertEquals(setOf(1), state.activeIndices)
    }
}
