/**
 * LyricLineSanitizerTest — Unit tests for exact-duplicate lyric line removal and Apple Music-style
 * tie-break sorting.
 */
package com.quandot.musicplayer.core.database.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricWord

// ═══ Unit Tests ═══
class LyricLineSanitizerTest {

    @Test
    fun deduplicateAndSort_preservesShorterOverlappingVocalsOverBackingSample() {
        val fullLine = LyricLine(
            startMs = 33_303L,
            endMs = 36_811L,
            text = "Hey, hey, hey, hey, hey",
            agent = "v1",
            words = listOf(
                LyricWord(33_440L, 33_640L, "Hey, "),
                LyricWord(33_640L, 34_097L, "hey, "),
                LyricWord(34_097L, 34_768L, "hey, "),
                LyricWord(34_768L, 35_432L, "hey, "),
                LyricWord(35_432L, 36_195L, "hey"),
            ),
        )
        val overlappingHey = LyricLine(
            startMs = 33_314L,
            endMs = 35_685L,
            text = "Hey",
            agent = "v1",
            words = listOf(LyricWord(33_440L, 33_640L, "Hey")),
        )
        val earlierShort = LyricLine(
            startMs = 11_295L,
            endMs = 15_031L,
            text = "Hey, hey",
            agent = "v1",
            words = listOf(
                LyricWord(11_487L, 11_930L, "Hey, "),
                LyricWord(11_930L, 12_116L, "hey"),
            ),
        )
        val earlierFull = LyricLine(
            startMs = 11_340L,
            endMs = 14_949L,
            text = "Hey, hey, hey, hey, hey",
            agent = "v1",
            words = listOf(
                LyricWord(11_487L, 11_930L, "Hey, "),
                LyricWord(11_930L, 12_116L, "hey, "),
                LyricWord(12_116L, 12_316L, "hey, "),
                LyricWord(12_316L, 12_827L, "hey, "),
                LyricWord(12_827L, 13_467L, "hey"),
            ),
        )

        val result = LyricLineSanitizer.deduplicateAndSort(listOf(fullLine, overlappingHey, earlierShort, earlierFull))
        assertEquals(4, result.size)
        assertEquals("Hey, hey", result[0].text)
        assertEquals("Hey, hey, hey, hey, hey", result[1].text)
        assertEquals("Hey, hey, hey, hey, hey", result[2].text)
        assertEquals("Hey", result[3].text)
    }

    @Test
    fun deduplicateAndSort_preservesBackgroundVocalsDuetsAndDistinctEchoes() {
        val lead = LyricLine(
            startMs = 10_000L,
            endMs = 13_000L,
            text = "Hey, hey",
            agent = "v1",
            isBackgroundVocal = false,
            words = listOf(LyricWord(10_000L, 10_300L, "Hey, "), LyricWord(10_300L, 10_600L, "hey")),
        )
        val backing = LyricLine(
            startMs = 10_000L,
            endMs = 10_300L,
            text = "Hey",
            agent = "v1",
            isBackgroundVocal = true,
            words = listOf(LyricWord(10_000L, 10_300L, "Hey")),
        )
        val duet = LyricLine(
            startMs = 10_000L,
            endMs = 10_300L,
            text = "Hey",
            agent = "v2",
            isBackgroundVocal = false,
            words = listOf(LyricWord(10_000L, 10_300L, "Hey")),
        )
        val echo = LyricLine(
            startMs = 11_000L,
            endMs = 11_300L,
            text = "Hey",
            agent = "v1",
            isBackgroundVocal = false,
            words = listOf(LyricWord(11_000L, 11_300L, "Hey")),
        )

        val result = LyricLineSanitizer.deduplicateAndSort(listOf(backing, echo, duet, lead))
        assertEquals(4, result.size)
        assertEquals(lead, result[0])
    }

    @Test
    fun deduplicateAndSort_collapsesExactFullLineDuplicatesAndMergesEnhancements() {
        val plain = LyricLine(
            startMs = 1_000L,
            endMs = 4_000L,
            text = "Hey, hey",
            agent = "v1",
            words = listOf(LyricWord(1_100L, 1_400L, "Hey, "), LyricWord(1_400L, 1_700L, "hey")),
        )
        val annotatedDuplicate = LyricLine(
            startMs = 1_020L,
            endMs = 4_010L,
            text = "Hey, hey",
            agent = "v1",
            translation = "Này, này",
            romanization = "Hei, hei",
            words = listOf(LyricWord(1_105L, 1_405L, "Hey, "), LyricWord(1_400L, 1_705L, "hey")),
        )

        val result = LyricLineSanitizer.deduplicateAndSort(listOf(plain, annotatedDuplicate))
        assertEquals(1, result.size)
        assertEquals("Hey, hey", result[0].text)
        assertEquals("Này, này", result[0].translation)
        assertEquals("Hei, hei", result[0].romanization)
    }
}
