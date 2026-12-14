package com.quandot.musicplayer.core.database.lyrics

import com.quandot.musicplayer.core.model.LyricSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlLyricsParserTest {

    @Test
    fun parse_lyricsfileWithWords_preservesSpacesAndIgnoresUnknownKeys() {
        val yaml = """
            version: "1.0"
            extra_root_field: "ignored"
            metadata:
              title: "Midnight City"
              artist: "M83"
              album: "Hurry Up"
              bpm: 105
            lines:
              - text: "Waiting in a car"
                start_ms: 12000
                end_ms: 15000
                agent: "v1"
                translation: "Đợi trong xe"
                unknown_line_tag: true
                words:
                  - text: "Waiting "
                    start_ms: 12000
                    end_ms: 12800
                    confidence: 0.99
                  - text: "in "
                    start_ms: 12800
                    end_ms: 13300
                  - text: "a "
                    start_ms: 13300
                    end_ms: 13700
                  - text: "car"
                    start_ms: 13700
                    end_ms: 15000
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.SIDECAR_YAML)
        assertNotNull(doc)
        doc!!
        assertEquals(LyricSource.SIDECAR_YAML, doc.source)
        assertTrue(doc.isWordSynced)
        assertEquals("Midnight City", doc.metadata?.title)
        assertEquals("M83", doc.metadata?.artist)
        assertEquals("Hurry Up", doc.metadata?.album)
        assertEquals(1, doc.lines.size)

        val line = doc.lines[0]
        assertEquals(12_000L, line.startMs)
        assertEquals(15_000L, line.endMs)
        assertEquals("Waiting in a car", line.text)
        assertEquals("Đợi trong xe", line.translation)
        assertEquals("v1", line.agent)
        assertEquals(4, line.words.size)
        assertEquals("Waiting ", line.words[0].text)
        assertEquals("Waiting in a car", line.words.joinToString("") { it.text })
    }

    @Test
    fun parse_lyricsfileWithoutWords_backfillsMissingEndMs() {
        val yaml = """
            version: 1.0
            lines:
              - text: "First line"
                start_ms: 1000
              - text: "Second line"
                start_ms: 4500
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.LOCAL_CACHE, trackDurationMs = 9000L)
        assertNotNull(doc)
        doc!!
        assertFalse(doc.isWordSynced)
        assertTrue(doc.isSynced)
        assertEquals(2, doc.lines.size)
        assertEquals(1000L, doc.lines[0].startMs)
        assertEquals(4500L, doc.lines[0].endMs)
        assertEquals(4500L, doc.lines[1].startMs)
        assertEquals(9000L, doc.lines[1].endMs)
    }

    @Test
    fun parse_lyricsfileWithZeroWordTimings_disablesWordSync() {
        val yaml = """
            version: 1.0
            lines:
              - text: "Zero word timing line"
                start_ms: 1000
                end_ms: 5000
                words:
                  - text: "Zero "
                    start_ms: 0
                    end_ms: 0
                  - text: "word"
                    start_ms: 0
                    end_ms: 0
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.SIDECAR_YAML)
        assertNotNull(doc)
        doc!!
        assertFalse(doc.isWordSynced)
        assertTrue(doc.isSynced)
    }

    @Test
    fun parse_lyricsfileWithIdenticalLineTimings_fallsBackToStaticLyrics() {
        val yaml = """
            version: "1.0"
            metadata:
              title: "overdone"
              artist: "Limonène"
              album: "Bitter Sweet Idealism"
              provider_name: "LyricsPlus"
              provider_url: "https://github.com/ibratabian17/LyricsPlus"
            lines:
              - text: "Line 1"
                start_ms: 0
                end_ms: 222606
              - text: "Line 2"
                start_ms: 0
                end_ms: 222606
              - text: "Line 3"
                start_ms: 0
                end_ms: 222606
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.SIDECAR_YAML)
        assertNotNull(doc)
        doc!!
        assertFalse(doc.isWordSynced)
        assertFalse(doc.isSynced)
        assertEquals(3, doc.lines.size)
        assertTrue(doc.lines.all { it.startMs == 0L && it.endMs == 0L && it.words.isEmpty() })
        assertEquals("LyricsPlus", doc.metadata?.providerName)
        assertEquals("https://github.com/ibratabian17/LyricsPlus", doc.metadata?.providerUrl)
    }

    @Test
    fun parse_singleLineAtZeroWithTrackEnd_fallsBackToStaticLyrics() {
        val yaml = """
            version: "1.0"
            lines:
              - text: "Only line"
                start_ms: 0
                end_ms: 222606
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.LOCAL_CACHE, trackDurationMs = 222606L)
        assertNotNull(doc)
        doc!!
        assertFalse(doc.isWordSynced)
        assertFalse(doc.isSynced)
        assertEquals(0L, doc.lines[0].startMs)
        assertEquals(0L, doc.lines[0].endMs)
    }

    @Test
    fun parse_lyricsfileRecordsEmptyLinesAsBlankBreaks() {
        val yaml = """
            version: "1.0"
            lines:
              - text: "First line"
                start_ms: 10000
                end_ms: 13000
              - text: ""
                start_ms: 15000
              - text: "Second line"
                start_ms: 20000
                end_ms: 24000
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.SIDECAR_YAML)
        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.lines.size)
        assertEquals(listOf(15_000L), doc.blankTimestampsMs)
    }

    @Test
    fun encodeAndParse_preservesTransliterationTranslationAndEmbeddedSource() {
        val yaml = """
            version: "1.0"
            lines:
              - text: "桜舞う"
                start_ms: 1000
                end_ms: 4000
                transliteration: "Sakura mau"
                translation: "Hoa anh đào bay"
        """.trimIndent()

        val parsed = YamlLyricsParser.parse(yaml, LyricSource.SIDECAR_YAML)
        assertNotNull(parsed)
        parsed!!
        assertEquals(com.quandot.musicplayer.core.model.EnhancementSource.EMBEDDED, parsed.enhancementSource)
        assertEquals("Sakura mau", parsed.lines[0].transliteration)
        assertEquals("Hoa anh đào bay", parsed.lines[0].translation)

        val reEncoded = YamlLyricsParser.encode(parsed, includeTimings = true)
        assertTrue(reEncoded.contains("transliteration: \"Sakura mau\""))
        assertTrue(reEncoded.contains("translation: \"Hoa anh đào bay\""))

        val roundTripped = YamlLyricsParser.parse(reEncoded, LyricSource.SIDECAR_YAML)
        assertNotNull(roundTripped)
        assertEquals("Sakura mau", roundTripped!!.lines[0].transliteration)
        assertEquals("Hoa anh đào bay", roundTripped.lines[0].translation)
    }

    @Test
    fun parse_sanitizesCompressedWordBurstAndZeroDurationTrailingWords() {
        val yaml = """
            version: '1.0'
            lines:
              - text: "bực tức à nà"
                start_ms: 53863
                end_ms: 54246
                words:
                  - text: "bực "
                    start_ms: 53863
                  - text: "tức "
                    start_ms: 54113
                  - text: "à "
                    start_ms: 54246
                  - text: "nà"
                    start_ms: 54246
              - text: "nên em không bận tâm tìm nơi để qua niềng"
                start_ms: 96971
                end_ms: 99259
                words:
                  - text: "nên "
                    start_ms: 96971
                  - text: "em "
                    start_ms: 97338
                  - text: "không "
                    start_ms: 99007
                  - text: "bận "
                    start_ms: 99037
                  - text: "tâm "
                    start_ms: 99085
                  - text: "tìm "
                    start_ms: 99124
                  - text: "nơi "
                    start_ms: 99161
                  - text: "để "
                    start_ms: 99200
                  - text: "qua "
                    start_ms: 99224
                  - text: "niềng"
                    start_ms: 99244
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.SIDECAR_YAML)
        assertNotNull(doc)
        doc!!

        // Line 0: duplicate 54246 words split sequentially and extended smoothly without overlapping line 1
        val line0Words = doc.lines[0].words
        assertTrue(line0Words[2].endMs > line0Words[2].startMs)
        assertTrue(line0Words[3].startMs >= line0Words[2].endMs)
        assertTrue(line0Words[3].endMs > line0Words[3].startMs)
        assertTrue(line0Words[3].endMs <= doc.lines[1].startMs)

        // Line 1: stalled "em " trimmed to ~300ms and 8 compressed words redistributed smoothly
        val line1Words = doc.lines[1].words
        assertEquals(300L, line1Words[1].endMs - line1Words[1].startMs)
        for (k in 2 until line1Words.size) {
            val dur = line1Words[k].endMs - line1Words[k].startMs
            assertTrue("Expected word $k duration >= 100ms, got $dur", dur >= 100L)
        }
    }
}
