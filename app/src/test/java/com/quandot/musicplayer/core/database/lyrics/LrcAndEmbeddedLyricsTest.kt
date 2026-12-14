package com.quandot.musicplayer.core.database.lyrics

import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricWord
import com.quandot.musicplayer.core.designsystem.components.lyrics.ActiveLyricState
import com.quandot.musicplayer.core.designsystem.components.lyrics.resolveActiveLyricState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcAndEmbeddedLyricsTest {

    @Test
    fun parseLrcOrPlain_standardLrcAssignsEndTimesAndMergesBilingualLines() {
        val lrc = """
            [ti:Sample Track]
            [ar:Test Artist]
            [al:Test Album]
            [offset:500]
            [00:10.50]First line
            [00:10.50]Dòng đầu tiên
            [00:15.00]Second line
        """.trimIndent()

        val doc = LrcLyricsParser.parseLrcOrPlain(lrc, LyricSource.SIDECAR_LRC, trackDurationMs = 20_000L)
        assertNotNull(doc)
        doc!!
        assertEquals(LyricSource.SIDECAR_LRC, doc.source)
        assertFalse(doc.isWordSynced)
        assertTrue(doc.isSynced)
        assertEquals("Sample Track", doc.metadata?.title)
        assertEquals("Test Artist", doc.metadata?.artist)
        assertEquals("Test Album", doc.metadata?.album)
        assertEquals(2, doc.lines.size)

        // Offset +500 subtracts 500ms: 10500 - 500 = 10000, 15000 - 500 = 14500
        assertEquals(10_000L, doc.lines[0].startMs)
        assertEquals(14_500L, doc.lines[0].endMs)
        assertEquals("First line", doc.lines[0].text)
        assertEquals("Dòng đầu tiên", doc.lines[0].translation)

        assertEquals(14_500L, doc.lines[1].startMs)
        assertEquals(20_000L, doc.lines[1].endMs)
    }

    @Test
    fun parseLrcOrPlain_enhancedLrcExtractsWordTimingsWithSpaces() {
        val enhanced = """
            [00:12.00]<00:12.00>Hello <00:12.50>world <00:13.20>today<00:14.00>
            [00:15.00]Normal line
        """.trimIndent()

        val doc = LrcLyricsParser.parseLrcOrPlain(enhanced, LyricSource.SIDECAR_LRC)
        assertNotNull(doc)
        doc!!
        assertTrue(doc.isWordSynced)
        assertEquals(2, doc.lines.size)

        val line1 = doc.lines[0]
        assertEquals("Hello world today", line1.text)
        assertEquals(3, line1.words.size)
        assertEquals("Hello ", line1.words[0].text)
        assertEquals(12_000L, line1.words[0].startMs)
        assertEquals(12_500L, line1.words[0].endMs)
        assertEquals("world ", line1.words[1].text)
        assertEquals(12_500L, line1.words[1].startMs)
        assertEquals(13_200L, line1.words[1].endMs)
        assertEquals("today", line1.words[2].text)
        assertEquals(13_200L, line1.words[2].startMs)
        assertEquals(14_000L, line1.words[2].endMs)
    }

    @Test
    fun parseLrcOrPlain_plainTextCreatesZeroTimestampLines() {
        val plain = "Line one\n\nLine two"
        val doc = LrcLyricsParser.parseLrcOrPlain(plain, LyricSource.EMBEDDED)
        assertNotNull(doc)
        doc!!
        assertFalse(doc.isSynced)
        assertFalse(doc.isWordSynced)
        assertEquals(3, doc.lines.size)
        assertTrue(doc.lines.all { it.startMs == 0L && it.endMs == 0L })
    }

    @Test
    fun embeddedPayloadDetector_routesTtmlYamlAndLrcAutomatically() {
        val ttmlPayload = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml">
              <body><div><p begin="1.0s" end="3.0s"><span begin="1.0s" end="2.0s">One </span><span begin="2.0s" end="3.0s">two</span></p></div></body>
            </tt>
        """.trimIndent()
        val ttmlDoc = EmbeddedLyricsExtractor.parseDetectedPayload(ttmlPayload, LyricSource.EMBEDDED, 10_000L)
        assertNotNull(ttmlDoc)
        assertEquals(LyricSource.EMBEDDED, ttmlDoc!!.source)
        assertTrue(ttmlDoc.isWordSynced)
        assertEquals("One two", ttmlDoc.lines[0].text)

        val yamlPayload = """
            version: "1.0"
            lines:
              - text: "Embedded YAML"
                start_ms: 2000
                end_ms: 4000
                words:
                  - text: "Embedded "
                    start_ms: 2000
                    end_ms: 3000
                  - text: "YAML"
                    start_ms: 3000
                    end_ms: 4000
        """.trimIndent()
        val yamlDoc = EmbeddedLyricsExtractor.parseDetectedPayload(yamlPayload, LyricSource.EMBEDDED, 10_000L)
        assertNotNull(yamlDoc)
        assertEquals(LyricSource.EMBEDDED, yamlDoc!!.source)
        assertTrue(yamlDoc.isWordSynced)
        assertEquals("Embedded YAML", yamlDoc.lines[0].text)

        val lrcPayload = "[00:05.00]Embedded LRC"
        val lrcDoc = EmbeddedLyricsExtractor.parseDetectedPayload(lrcPayload, LyricSource.EMBEDDED, 10_000L)
        assertNotNull(lrcDoc)
        assertEquals(LyricSource.EMBEDDED, lrcDoc!!.source)
        assertEquals(5_000L, lrcDoc.lines[0].startMs)
        assertEquals(10_000L, lrcDoc.lines[0].endMs)
    }

    @Test
    fun parseLrc_emptyTimestampLinesClearHighlightWhileNonBlankGapsRetainHighlight() {
        val lrc = """
            [00:10.00]First vocal line
            [00:15.00]
            [00:25.00]Second vocal line
            [00:30.00]   
        """.trimIndent()

        val doc = LrcLyricsParser.parseLrcOrPlain(lrc, LyricSource.SIDECAR_LRC, trackDurationMs = 40_000L)
        assertNotNull(doc)
        doc!!
        assertEquals(listOf(15_000L, 30_000L), doc.blankTimestampsMs)
        assertEquals(2, doc.lines.size)
        assertEquals(10_000L, doc.lines[0].startMs)
        assertEquals(15_000L, doc.lines[0].endMs)
        assertEquals(25_000L, doc.lines[1].startMs)
        assertEquals(30_000L, doc.lines[1].endMs)

        // Blank lines clear highlight while preserving scroll anchor
        assertEquals(
            ActiveLyricState(-1, -1),
            resolveActiveLyricState(doc.lines, 5_000L, blankTimestampsMs = doc.blankTimestampsMs)
        )
        assertEquals(
            ActiveLyricState(0, 0, setOf(0)),
            resolveActiveLyricState(doc.lines, 12_000L, blankTimestampsMs = doc.blankTimestampsMs)
        )
        assertEquals(
            ActiveLyricState(-1, 0),
            resolveActiveLyricState(doc.lines, 18_000L, blankTimestampsMs = doc.blankTimestampsMs)
        )
        assertEquals(
            ActiveLyricState(1, 1, setOf(1)),
            resolveActiveLyricState(doc.lines, 27_000L, blankTimestampsMs = doc.blankTimestampsMs)
        )
        assertEquals(
            ActiveLyricState(-1, 1),
            resolveActiveLyricState(doc.lines, 35_000L, blankTimestampsMs = doc.blankTimestampsMs)
        )

        // Short wait after line endMs keeps highlight, then auto-clears after 3s past line end
        val noBlankLrc = """
            [00:10.00]First vocal line
            [00:25.00]Second vocal line
        """.trimIndent()
        val noBlankDoc = LrcLyricsParser.parseLrcOrPlain(noBlankLrc, LyricSource.SIDECAR_LRC, trackDurationMs = 0L)!!
        assertTrue(noBlankDoc.blankTimestampsMs.isEmpty())
        assertEquals(
            ActiveLyricState(1, 1, setOf(1)),
            resolveActiveLyricState(noBlankDoc.lines, 31_000L, blankTimestampsMs = noBlankDoc.blankTimestampsMs)
        )
        assertEquals(
            ActiveLyricState(-1, 1),
            resolveActiveLyricState(noBlankDoc.lines, 40_000L, blankTimestampsMs = noBlankDoc.blankTimestampsMs)
        )

        // Overlapping lead + shorter background line: lead stays highlighted briefly after ending, then clears after 3s
        val overlapping = listOf(
            LyricLine(startMs = 10_000L, endMs = 16_000L, text = "Lead line"),
            LyricLine(startMs = 12_000L, endMs = 14_000L, text = "(bg)", isBackgroundVocal = true)
        )
        assertEquals(ActiveLyricState(0, 1, setOf(0)), resolveActiveLyricState(overlapping, 15_000L))
        assertEquals(ActiveLyricState(0, 1, setOf(0)), resolveActiveLyricState(overlapping, 17_000L))
        assertEquals(ActiveLyricState(-1, 1), resolveActiveLyricState(overlapping, 19_000L))
    }

    @Test
    fun resolveActiveLyricState_lineSynced_neverKeepsPreviousLineHighlightedOnTransition() {
        val lines = listOf(
            LyricLine(startMs = 10_000L, endMs = 16_000L, text = "Line 1"),
            LyricLine(startMs = 15_000L, endMs = 20_000L, text = "Line 2"),
            LyricLine(startMs = 20_000L, endMs = 25_000L, text = "Line 3"),
        )
        // Anticipation window (14_900 + 160 >= 15_000) switches cleanly to Line 2 only
        assertEquals(
            ActiveLyricState(1, 1, setOf(1)),
            resolveActiveLyricState(lines, 14_900L, anticipationMs = 160L, isWordSynced = false)
        )
        // Overlapping endMs (Line 1 ends at 16s, Line 2 started at 15s) keeps only Line 2 lit
        assertEquals(
            ActiveLyricState(1, 1, setOf(1)),
            resolveActiveLyricState(lines, 15_500L, anticipationMs = 160L, isWordSynced = false)
        )
        // Exact boundary switches cleanly to Line 3 only
        assertEquals(
            ActiveLyricState(2, 2, setOf(2)),
            resolveActiveLyricState(lines, 20_000L, anticipationMs = 160L, isWordSynced = false)
        )
    }

    @Test
    fun resolveActiveLyricState_lineSynced_clearsHighlightAfter3sOnlyWhenGapExceeds8s() {
        val lrc = """
            [00:10.00]Normal line
            [00:16.00]Line before long solo
            [00:32.00]Line after solo
            [00:36.00]Một câu hát chậm ngân dài suốt chín giây đồng hồ
            [00:45.50]Câu tiếp theo
        """.trimIndent()
        val doc = LrcLyricsParser.parseLrcOrPlain(lrc, LyricSource.SIDECAR_LRC, trackDurationMs = 50_000L)!!

        // Line 0 -> Line 1 gap is 6s (<= 8s): stays lit up to transition
        assertEquals(
            ActiveLyricState(0, 0, setOf(0)),
            resolveActiveLyricState(doc.lines, 15_500L, isWordSynced = false)
        )

        // Line 1 (21 chars -> est 3_780ms vocal) -> Line 2 gap after vocal is 12.22s (> 8s):
        // stays lit while singing and for 3s after (up to 22_779ms), clears at 22_780ms
        assertEquals(
            ActiveLyricState(1, 1, setOf(1)),
            resolveActiveLyricState(doc.lines, 22_779L, isWordSynced = false)
        )
        assertEquals(
            ActiveLyricState(-1, 1),
            resolveActiveLyricState(doc.lines, 22_780L, isWordSynced = false)
        )
        assertEquals(
            ActiveLyricState(2, 2, setOf(2)),
            resolveActiveLyricState(doc.lines, 32_000L, isWordSynced = false)
        )

        // Slow ballad Line 3 (48 chars -> est 8_640ms vocal) -> Line 4 at 45.5s (9.5s total):
        // must remain highlighted throughout the slow line instead of clearing at startMs + 3s
        assertEquals(
            ActiveLyricState(3, 3, setOf(3)),
            resolveActiveLyricState(doc.lines, 41_000L, isWordSynced = false)
        )
        assertEquals(
            ActiveLyricState(3, 3, setOf(3)),
            resolveActiveLyricState(doc.lines, 45_499L, isWordSynced = false)
        )
    }

    @Test
    fun resolveActiveLyricState_wordSynced_clearsHighlight3sAfterVocalEndWhenGapExceeds8s() {
        val lines = listOf(
            LyricLine(
                startMs = 10_000L,
                endMs = 15_000L,
                text = "Singing five seconds",
                words = listOf(
                    LyricWord(10_000L, 12_000L, "Singing "),
                    LyricWord(12_000L, 15_000L, "five seconds"),
                )
            ),
            LyricLine(
                startMs = 26_000L,
                endMs = 30_000L,
                text = "After 11s gap",
                words = listOf(LyricWord(26_000L, 30_000L, "After 11s gap"))
            ),
            LyricLine(
                startMs = 34_000L,
                endMs = 37_000L,
                text = "After 4s gap",
                words = listOf(LyricWord(34_000L, 37_000L, "After 4s gap"))
            ),
        )
        // Must NOT clear at startMs + 3s (13s) while word sweep is still running up to 15s
        assertEquals(
            ActiveLyricState(0, 0, setOf(0)),
            resolveActiveLyricState(lines, 14_000L, isWordSynced = true)
        )
        // Gap after Line 0 is 26s - 15s = 11s (> 8s): holds until 17_999ms, clears at 18_000ms (15s + 3s)
        assertEquals(
            ActiveLyricState(0, 0, setOf(0)),
            resolveActiveLyricState(lines, 17_999L, isWordSynced = true)
        )
        assertEquals(
            ActiveLyricState(-1, 0),
            resolveActiveLyricState(lines, 18_000L, isWordSynced = true)
        )
        // Gap after Line 1 is 34s - 30s = 4s (<= 8s): stays lit at 33_500ms (> 3s after end)
        assertEquals(
            ActiveLyricState(1, 1, setOf(1)),
            resolveActiveLyricState(lines, 33_500L, isWordSynced = true)
        )
    }

    @Test
    fun resolveActiveLyricState_enhancedLrcWithoutTrailingEndTag_keepsSlowFinalWordHighlighted() {
        val lrc = """
            [00:10.00]<00:10.00>Slow <00:12.00>last <00:14.00>word
            [00:28.00]<00:28.00>Next verse
        """.trimIndent()
        val doc = LrcLyricsParser.parseLrcOrPlain(lrc, LyricSource.SIDECAR_LRC, trackDurationMs = 40_000L)!!
        assertTrue(doc.isWordSynced)

        // Last word "word" starts at 14s and gets min 2_500ms vocal hold (to 16_500ms) + 3s clear delay = 19_500ms
        assertEquals(
            ActiveLyricState(0, 0, setOf(0)),
            resolveActiveLyricState(doc.lines, 17_500L, isWordSynced = true)
        )
        assertEquals(
            ActiveLyricState(0, 0, setOf(0)),
            resolveActiveLyricState(doc.lines, 19_499L, isWordSynced = true)
        )
        assertEquals(
            ActiveLyricState(-1, 0),
            resolveActiveLyricState(doc.lines, 19_500L, isWordSynced = true)
        )
    }

    @Test
    fun enhancedLrc_keepsWordSyncAndBlankBreakTimestamps() {
        val lrc = """
            [00:10.00]<00:10.00>Hello <00:10.50>world
            [00:12.00]
        """.trimIndent()

        val doc = LrcLyricsParser.parseLrcOrPlain(lrc, LyricSource.SIDECAR_LRC, trackDurationMs = 20_000L)
        assertNotNull(doc)
        assertTrue(doc!!.isWordSynced)
        assertEquals(listOf(12_000L), doc.blankTimestampsMs)
    }

    @Test
    fun parseLrc_enhancedLrcWithZeroWordTimings_disablesWordSync() {
        val lrc = """
            [00:10.00]<00:00.00>Hello <00:00.00>world
            [00:12.00]
        """.trimIndent()

        val doc = LrcLyricsParser.parseLrcOrPlain(lrc, LyricSource.SIDECAR_LRC, trackDurationMs = 20_000L)
        assertNotNull(doc)
        assertFalse(doc!!.isWordSynced)
        assertTrue(doc.isSynced)
    }

    @Test
    fun parseLrc_allSameTimestampLines_preserveAllLinesAsStatic() {
        val lrc = """
            [00:00.00]Line one
            [00:00.00]Line two
            [00:00.00]Line three
            [00:00.00]Line four
            [00:00.00]Line five
        """.trimIndent()

        val doc = LrcLyricsParser.parseLrcOrPlain(lrc, LyricSource.SIDECAR_LRC, trackDurationMs = 222_606L)
        assertNotNull(doc)
        doc!!
        assertFalse(doc.isSynced)
        assertFalse(doc.isWordSynced)
        assertEquals(5, doc.lines.size)
        assertEquals(listOf("Line one", "Line two", "Line three", "Line four", "Line five"), doc.lines.map { it.text })
        assertTrue(doc.lines.all { it.startMs == 0L && it.endMs == 0L })
    }
}
