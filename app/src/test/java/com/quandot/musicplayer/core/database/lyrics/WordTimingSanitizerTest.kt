/** WordTimingSanitizerTest — Unit tests for minimal non-destructive word timestamp hygiene. */
package com.quandot.musicplayer.core.database.lyrics

import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class WordTimingSanitizerTest {

    @Test
    fun sanitize_duplicateStartRunWithValidEnd_splitsByCharWeight() {
        val raw = listOf(
            LyricWord(10_000L, 10_900L, "Hello "),
            LyricWord(10_000L, 10_900L, "world"),
        )

        val (sanitized, lineEndMs) = WordTimingSanitizer.sanitize(
            words = raw,
            lineEndMs = 10_900L,
            nextLineStartMs = 12_000L,
        )

        assertEquals(2, sanitized.size)
        assertEquals(10_000L, sanitized[0].startMs)
        assertEquals(10_450L, sanitized[0].endMs)
        assertEquals(10_450L, sanitized[1].startMs)
        assertEquals(10_900L, sanitized[1].endMs)
        assertEquals(10_900L, lineEndMs)
    }

    @Test
    fun sanitize_zeroDurationDuplicateTrailingRun_splitsWithinNextLineBound() {
        val raw = listOf(
            LyricWord(53_863L, 54_113L, "bực "),
            LyricWord(54_113L, 54_246L, "tức "),
            LyricWord(54_246L, 54_246L, "à "),
            LyricWord(54_246L, 54_246L, "nà"),
        )

        val (sanitized, lineEndMs) = WordTimingSanitizer.sanitize(
            words = raw,
            lineEndMs = 54_246L,
            nextLineStartMs = 54_400L,
        )

        assertEquals(4, sanitized.size)
        assertEquals(53_863L, sanitized[0].startMs)
        assertEquals(54_113L, sanitized[0].endMs)
        assertTrue(sanitized[2].endMs > sanitized[2].startMs)
        assertEquals(sanitized[2].endMs, sanitized[3].startMs)
        assertEquals(54_400L, sanitized[3].endMs)
        assertEquals(54_400L, lineEndMs)
    }

    @Test
    fun sanitize_preservesFastGenuineWordTimingsWithoutRewriting() {
        val raw = listOf(
            LyricWord(10_000L, 10_040L, "Fast "),
            LyricWord(10_040L, 10_080L, "rap "),
            LyricWord(10_080L, 10_120L, "bars "),
            LyricWord(10_120L, 10_600L, "here"),
        )

        val (sanitized, lineEndMs) = WordTimingSanitizer.sanitize(
            words = raw,
            lineEndMs = 10_600L,
            nextLineStartMs = 13_000L,
        )

        assertEquals(raw, sanitized)
        assertEquals(10_600L, lineEndMs)
    }

    @Test
    fun sanitize_clampsInvertedAndNegativeTimestamps() {
        val raw = listOf(
            LyricWord(-50L, -10L, "Intro "),
            LyricWord(2_000L, 1_500L, "backwards"),
        )

        val (sanitized, _) = WordTimingSanitizer.sanitize(
            words = raw,
            lineEndMs = 2_000L,
            nextLineStartMs = 3_000L,
        )

        assertEquals(0L, sanitized[0].startMs)
        assertEquals(0L, sanitized[0].endMs)
        assertEquals(2_000L, sanitized[1].startMs)
        assertEquals(2_000L, sanitized[1].endMs)
    }

    @Test
    fun sanitize_enhancedLrcAndTtml_preserveSourceWordTimingsAndSplitDuplicateStarts() {
        val enhancedLrc = """
            [00:10.00]<00:10.00>Hello <00:10.00>world<00:11.00>
            [00:12.00]<00:12.00>Next <00:12.50>line<00:13.00>
        """.trimIndent()
        val lrcDoc = LrcLyricsParser.parseLrcOrPlain(enhancedLrc, LyricSource.SIDECAR_LRC)
        assertNotNull(lrcDoc)
        val lrcWords = lrcDoc!!.lines[0].words
        assertEquals(2, lrcWords.size)
        assertEquals(10_000L, lrcWords[0].startMs)
        assertTrue(lrcWords[0].endMs > 10_000L)
        assertEquals(lrcWords[0].endMs, lrcWords[1].startMs)
        assertEquals(11_000L, lrcWords[1].endMs)

        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml">
              <body>
                <div>
                  <p begin="10.000s" end="11.000s">
                    <span begin="10.000s" end="10.400s">Stay </span>
                    <span begin="10.400s" end="11.000s">true</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val ttmlDoc = TtmlLyricsParser.parse(ttml, LyricSource.SIDECAR_TTML)
        assertNotNull(ttmlDoc)
        val ttmlWords = ttmlDoc!!.lines[0].words
        assertEquals(2, ttmlWords.size)
        assertEquals(10_000L, ttmlWords[0].startMs)
        assertEquals(10_400L, ttmlWords[0].endMs)
        assertEquals(10_400L, ttmlWords[1].startMs)
        assertEquals(11_000L, ttmlWords[1].endMs)
    }

    @Test
    fun downgradeCorruptedWordSync_severelyCorruptedForcedAlignment_downgradesToLineSync() {
        val lines = listOf(
            LyricLine(
                startMs = 0L,
                endMs = 1_850L,
                text = "Line one",
                words = listOf(LyricWord(539L, 1_200L, "Line "), LyricWord(1_200L, 1_850L, "one")),
            ),
            LyricLine(
                startMs = 21_680L,
                endMs = 23_560L,
                text = "Stolen tail",
                words = listOf(
                    LyricWord(21_729L, 22_011L, "Stolen "),
                    LyricWord(23_737L, 23_985L, "tail "),
                    LyricWord(23_985L, 24_183L, "here"),
                ),
            ),
            LyricLine(
                startMs = 23_560L,
                endMs = 25_320L,
                text = "Next line",
                words = listOf(
                    LyricWord(23_737L, 23_985L, "Next "),
                    LyricWord(23_985L, 24_183L, "line "),
                    LyricWord(24_563L, 25_100L, "now"),
                ),
            ),
            LyricLine(
                startMs = 45_430L,
                endMs = 47_120L,
                text = "After end line",
                words = listOf(
                    LyricWord(47_146L, 47_344L, "After "),
                    LyricWord(47_344L, 47_526L, "end "),
                    LyricWord(47_526L, 47_777L, "line"),
                ),
            ),
            LyricLine(
                startMs = 50_720L,
                endMs = 52_630L,
                text = "Five synthetic burst words end",
                words = listOf(
                    LyricWord(50_720L, 50_770L, "Five "),
                    LyricWord(50_770L, 50_820L, "synthetic "),
                    LyricWord(50_820L, 50_870L, "burst "),
                    LyricWord(50_870L, 50_920L, "words "),
                    LyricWord(50_920L, 52_630L, "end"),
                ),
            ),
        )

        val (result, downgraded) = WordTimingSanitizer.downgradeCorruptedWordSync(lines)
        assertTrue(downgraded)
        assertEquals(lines.size, result.size)
        assertTrue(result.all { it.words.isEmpty() })
        assertEquals(45_430L, result[3].startMs)
        assertEquals(47_120L, result[3].endMs)
    }

    @Test
    fun downgradeCorruptedWordSync_parallelVocalsAndDuets_remainWordSynced() {
        val lines = listOf(
            LyricLine(
                startMs = 11_295L,
                endMs = 15_031L,
                text = "Hey, hey",
                agent = "v1",
                words = listOf(LyricWord(11_487L, 11_930L, "Hey, "), LyricWord(11_930L, 12_116L, "hey")),
            ),
            LyricLine(
                startMs = 11_340L,
                endMs = 14_949L,
                text = "Hey, hey, hey, hey, hey",
                agent = "v1",
                words = listOf(
                    LyricWord(11_487L, 11_930L, "Hey, "),
                    LyricWord(11_930L, 12_116L, "hey, "),
                    LyricWord(12_116L, 12_827L, "hey, "),
                    LyricWord(12_827L, 13_467L, "hey"),
                ),
            ),
            LyricLine(
                startMs = 20_000L,
                endMs = 23_000L,
                text = "Lead duet",
                agent = "v1",
                words = listOf(LyricWord(20_100L, 21_000L, "Lead "), LyricWord(21_000L, 22_500L, "duet")),
            ),
            LyricLine(
                startMs = 20_500L,
                endMs = 23_200L,
                text = "Reply duet",
                agent = "v2",
                words = listOf(LyricWord(20_100L, 21_000L, "Reply "), LyricWord(21_000L, 22_500L, "duet")),
            ),
        )

        val (result, downgraded) = WordTimingSanitizer.downgradeCorruptedWordSync(lines)
        assertFalse(downgraded)
        assertEquals(lines, result)
    }
}
