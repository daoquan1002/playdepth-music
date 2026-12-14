package com.quandot.musicplayer.core.database.lyrics

import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordTimingSanitizerTest {

    @Test
    fun sanitize_wholeLineCompressedBurst_expandsForwardWithinNextLineBound() {
        val raw = listOf(
            LyricWord(10_000L, 10_020L, "All "),
            LyricWord(10_020L, 10_040L, "words "),
            LyricWord(10_040L, 10_060L, "crammed "),
            LyricWord(10_060L, 10_080L, "here "),
            LyricWord(10_080L, 10_080L, "now"),
        )

        val (sanitized, lineEndMs) = WordTimingSanitizer.sanitize(
            words = raw,
            lineEndMs = 10_080L,
            nextLineStartMs = 14_000L,
        )

        assertEquals(5, sanitized.size)
        // 5 words * 180ms = 900ms base span, plus trailing word sweep floor (220ms) -> well under nextLineStartMs = 14_000
        assertEquals(10_000L, sanitized.first().startMs)
        assertTrue(sanitized.last().endMs in 10_900L..11_200L)
        assertEquals(sanitized.last().endMs, lineEndMs)
        assertTrue(sanitized.last().endMs - sanitized.last().startMs >= 160L)
        for (i in 0 until sanitized.lastIndex) {
            assertTrue("Word $i should have >= 80ms duration", sanitized[i].endMs - sanitized[i].startMs >= 80L)
            assertEquals(sanitized[i].endMs, sanitized[i + 1].startMs)
        }
    }

    @Test
    fun sanitize_wholeLineCompressedBurst_clampsToTightNextLineStart() {
        val raw = listOf(
            LyricWord(10_000L, 10_010L, "One "),
            LyricWord(10_010L, 10_020L, "two "),
            LyricWord(10_020L, 10_030L, "three "),
            LyricWord(10_030L, 10_040L, "four"),
        )

        val (sanitized, lineEndMs) = WordTimingSanitizer.sanitize(
            words = raw,
            lineEndMs = 10_040L,
            nextLineStartMs = 10_500L,
        )

        assertEquals(10_000L, sanitized.first().startMs)
        assertEquals(10_500L, sanitized.last().endMs)
        assertEquals(10_500L, lineEndMs)
    }

    @Test
    fun sanitize_leadingBurstBeforeNormalWord_expandsWithoutOverlappingNextWord() {
        val raw = listOf(
            LyricWord(10_000L, 10_020L, "Fast "),
            LyricWord(10_020L, 10_040L, "start "),
            LyricWord(10_040L, 10_060L, "here "),
            LyricWord(11_000L, 11_500L, "later"),
        )

        val (sanitized, lineEndMs) = WordTimingSanitizer.sanitize(
            words = raw,
            lineEndMs = 11_500L,
            nextLineStartMs = 13_000L,
        )

        // 3 words * 180ms = 540ms -> 10_000..10_540, strictly before word 3 at 11_000
        assertEquals(10_000L, sanitized[0].startMs)
        assertEquals(10_540L, sanitized[2].endMs)
        assertEquals(11_000L, sanitized[3].startMs)
        assertEquals(11_500L, sanitized[3].endMs)
        assertEquals(11_500L, lineEndMs)
    }

    @Test
    fun sanitize_enhancedLrcAndTtml_shareWordTimingSanitization() {
        val enhancedLrc = """
            [00:10.00]<00:10.00>Wait <00:12.00>this <00:12.02>burst <00:12.04>is <00:12.06>fast<00:12.06>
            [00:15.00]<00:15.00>Next <00:15.50>line<00:16.00>
        """.trimIndent()
        val lrcDoc = LrcLyricsParser.parseLrcOrPlain(enhancedLrc, LyricSource.SIDECAR_LRC)
        assertNotNull(lrcDoc)
        val lrcWords = lrcDoc!!.lines[0].words
        assertEquals(5, lrcWords.size)
        assertEquals(10_300L, lrcWords[0].endMs)
        assertTrue(lrcWords[1].endMs - lrcWords[1].startMs > 200L)
        assertTrue(lrcWords.last().endMs - lrcWords.last().startMs > 200L)

        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml">
              <body>
                <div>
                  <p begin="10.000s" end="10.080s">
                    <span begin="10.000s" end="10.020s">Whole </span>
                    <span begin="10.020s" end="10.040s">line </span>
                    <span begin="10.040s" end="10.060s">burst </span>
                    <span begin="10.060s" end="10.080s">here</span>
                  </p>
                  <p begin="13.000s" end="14.000s">
                    <span begin="13.000s" end="13.500s">Next </span>
                    <span begin="13.500s" end="14.000s">line</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val ttmlDoc = TtmlLyricsParser.parse(ttml, LyricSource.SIDECAR_TTML)
        assertNotNull(ttmlDoc)
        val ttmlLine = ttmlDoc!!.lines[0]
        assertEquals(4, ttmlLine.words.size)
        assertEquals(10_000L, ttmlLine.words.first().startMs)
        assertEquals(10_720L, ttmlLine.words.last().endMs)
        assertEquals(10_720L, ttmlLine.endMs)
    }
}
