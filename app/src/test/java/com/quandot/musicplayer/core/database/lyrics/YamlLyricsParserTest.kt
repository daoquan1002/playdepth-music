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

        val line0Words = doc.lines[0].words
        assertTrue(line0Words[2].endMs > line0Words[2].startMs)
        assertTrue(line0Words[3].startMs >= line0Words[2].endMs)
        assertTrue(line0Words[3].endMs > line0Words[3].startMs)
        assertTrue(line0Words[3].endMs <= doc.lines[1].startMs)

        val line1Words = doc.lines[1].words
        assertEquals(10, line1Words.size)
        assertEquals(96_971L, line1Words[0].startMs)
        assertEquals(97_338L, line1Words[1].startMs)
        assertEquals(99_007L, line1Words[2].startMs)
        assertEquals(99_259L, line1Words.last().endMs)
    }

    @Test
    fun parse_preservesOverlappingShortVocalsAlongsideLongerBackingSample() {
        val yaml = """
            version: "1.0"
            lines:
              - text: "Hey, hey, hey, hey, hey"
                start_ms: 33303
                end_ms: 36811
                agent: "v1"
                words:
                  - text: "Hey, "
                    start_ms: 33440
                    end_ms: 33640
                  - text: "hey, "
                    start_ms: 33640
                    end_ms: 34097
                  - text: "hey, "
                    start_ms: 34097
                    end_ms: 34768
                  - text: "hey, "
                    start_ms: 34768
                    end_ms: 35432
                  - text: "hey"
                    start_ms: 35432
                    end_ms: 36195
              - text: "Hey"
                start_ms: 33314
                end_ms: 35685
                agent: "v1"
                words:
                  - text: "Hey"
                    start_ms: 33440
                    end_ms: 33640
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.LOCAL_CACHE)
        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.lines.size)
        assertEquals("Hey, hey, hey, hey, hey", doc.lines[0].text)
        assertEquals("Hey", doc.lines[1].text)
    }

    @Test
    fun parse_montagemMiau_removesWordAnchoredDuplicatesAndRepairsCorruptedWords() {
        val yaml = """
            version: "1.0"
            normalized: true
            metadata:
              title: "Montagem Miau"
              artist: "Lenar"
              provider_name: "LyricsPlus"
            lines:
              - text: "Pobre mi gatito, alguien le ha pegado"
                start_ms: 0
                end_ms: 1850
                words:
                  - text: "Pobre "
                    start_ms: 539
                    end_ms: 721
                  - text: "mi "
                    start_ms: 721
                    end_ms: 904
                  - text: "gatito, "
                    start_ms: 904
                    end_ms: 1054
                  - text: "alguien "
                    start_ms: 1254
                    end_ms: 1470
                  - text: "le "
                    start_ms: 1470
                    end_ms: 1667
                  - text: "ha "
                    start_ms: 1667
                    end_ms: 1866
                  - text: "pegado"
                    start_ms: 1866
                    end_ms: 2066
              - text: "Ay, mi gatito, miau, miau"
                start_ms: 7270
                end_ms: 9070
                words:
                  - text: "Ay, "
                    start_ms: 8455
                    end_ms: 8837
                  - text: "mi "
                    start_ms: 8837
                    end_ms: 9283
                  - text: "gatito, "
                    start_ms: 9283
                    end_ms: 9499
                  - text: "miau, "
                    start_ms: 9499
                    end_ms: 9815
                  - text: "miau"
                    start_ms: 9815
                    end_ms: 9865
              - text: "Ay, mi gatito, miau, miau"
                start_ms: 8455
                end_ms: 10940
                words:
                  - text: "Ay, "
                    start_ms: 8455
                    end_ms: 8837
                  - text: "mi "
                    start_ms: 8837
                    end_ms: 9283
                  - text: "gatito, "
                    start_ms: 9283
                    end_ms: 9499
                  - text: "miau, "
                    start_ms: 9499
                    end_ms: 9815
                  - text: "miau"
                    start_ms: 9815
                    end_ms: 10148
              - text: "Ay, mi gatito, miau, miau"
                start_ms: 10348
                end_ms: 12670
                words:
                  - text: "Ay, "
                    start_ms: 10348
                    end_ms: 10678
                  - text: "mi "
                    start_ms: 10678
                    end_ms: 10910
                  - text: "gatito, "
                    start_ms: 10910
                    end_ms: 11258
                  - text: "miau, "
                    start_ms: 11258
                    end_ms: 11623
                  - text: "miau"
                    start_ms: 11623
                    end_ms: 12004
              - text: "Ay, mi gatito, ay, mi gatito"
                start_ms: 21680
                end_ms: 23560
                words:
                  - text: "Ay, "
                    start_ms: 21729
                    end_ms: 22011
                  - text: "mi "
                    start_ms: 22011
                    end_ms: 22257
                  - text: "gatito, "
                    start_ms: 22257
                    end_ms: 22456
                  - text: "ay, "
                    start_ms: 23737
                    end_ms: 23985
                  - text: "mi "
                    start_ms: 23985
                    end_ms: 24183
                  - text: "gatito"
                    start_ms: 24183
                    end_ms: 24381
              - text: "Ay, mi gatito, miau, miau"
                start_ms: 23560
                end_ms: 25320
                words:
                  - text: "Ay, "
                    start_ms: 23737
                    end_ms: 23985
                  - text: "mi "
                    start_ms: 23985
                    end_ms: 24183
                  - text: "gatito, "
                    start_ms: 24183
                    end_ms: 24381
                  - text: "miau, "
                    start_ms: 24563
                    end_ms: 24830
                  - text: "miau"
                    start_ms: 25395
                    end_ms: 25610
              - text: "Se comió todito, nada me ha dejado"
                start_ms: 45430
                end_ms: 47120
                words:
                  - text: "Se "
                    start_ms: 47146
                    end_ms: 47344
                  - text: "comió "
                    start_ms: 47344
                    end_ms: 47777
                  - text: "todito, "
                    start_ms: 47777
                    end_ms: 47827
                  - text: "nada "
                    start_ms: 47827
                    end_ms: 47877
                  - text: "me "
                    start_ms: 47877
                    end_ms: 47927
                  - text: "ha "
                    start_ms: 47927
                    end_ms: 47977
                  - text: "dejado"
                    start_ms: 47977
                    end_ms: 48027
              - text: "Se comió la carne, se comió el pescado"
                start_ms: 47120
                end_ms: 49070
                words:
                  - text: "Se "
                    start_ms: 47146
                    end_ms: 47344
                  - text: "comió "
                    start_ms: 47344
                    end_ms: 47777
                  - text: "la "
                    start_ms: 47777
                    end_ms: 48173
                  - text: "carne, "
                    start_ms: 48173
                    end_ms: 48323
                  - text: "se "
                    start_ms: 48523
                    end_ms: 48689
                  - text: "comió "
                    start_ms: 48689
                    end_ms: 49019
                  - text: "el "
                    start_ms: 49019
                    end_ms: 49186
                  - text: "pescado"
                    start_ms: 49186
                    end_ms: 49286
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.LOCAL_CACHE)
        assertNotNull(doc)
        doc!!

        assertTrue(doc.isSynced)
        assertFalse(doc.isWordSynced)
        assertEquals(8, doc.lines.size)
        assertTrue(doc.lines.all { it.words.isEmpty() })
        assertEquals(0L, doc.lines[0].startMs)
        assertEquals(1850L, doc.lines[0].endMs)
        assertEquals(7270L, doc.lines[1].startMs)
        assertEquals(8455L, doc.lines[2].startMs)
        assertEquals(45430L, doc.lines[6].startMs)
        assertEquals(47120L, doc.lines[6].endMs)
    }

    @Test
    fun parse_changingSeasonsParallelSubsetLines_preservesFullTimingWithoutCrushing() {
        val yaml = """
            version: "1.0"
            lines:
              - text: "Hey, hey"
                start_ms: 11295
                end_ms: 15031
                agent: "v1"
                words:
                  - text: "Hey, "
                    start_ms: 11487
                    end_ms: 11930
                  - text: "hey"
                    start_ms: 11930
                    end_ms: 12116
              - text: "Hey, hey, hey, hey, hey"
                start_ms: 11340
                end_ms: 14949
                agent: "v1"
                words:
                  - text: "Hey, "
                    start_ms: 11487
                    end_ms: 11930
                  - text: "hey, "
                    start_ms: 11930
                    end_ms: 12116
                  - text: "hey, "
                    start_ms: 12116
                    end_ms: 12316
                  - text: "hey, "
                    start_ms: 12316
                    end_ms: 12827
                  - text: "hey"
                    start_ms: 12827
                    end_ms: 13467
              - text: "Hey, hey, hey, hey, hey"
                start_ms: 113913
                end_ms: 117806
                agent: "v1"
                words:
                  - text: "Hey, "
                    start_ms: 114060
                    end_ms: 114300
                  - text: "hey, "
                    start_ms: 114300
                    end_ms: 114499
                  - text: "hey, "
                    start_ms: 114499
                    end_ms: 114831
                  - text: "hey, "
                    start_ms: 114831
                    end_ms: 115348
                  - text: "hey"
                    start_ms: 115348
                    end_ms: 116112
              - text: "Hey, hey"
                start_ms: 113916
                end_ms: 117580
                agent: "v1"
                words:
                  - text: "Hey, "
                    start_ms: 114060
                    end_ms: 114300
                  - text: "hey"
                    start_ms: 114300
                    end_ms: 114499
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.LOCAL_CACHE)
        assertNotNull(doc)
        doc!!
        assertTrue(doc.isWordSynced)
        assertEquals(4, doc.lines.size)
        assertEquals(11_487L, doc.lines[0].words.first().startMs)
        assertEquals(12_116L, doc.lines[0].words.last().endMs)
        assertEquals(11_487L, doc.lines[1].words.first().startMs)
        assertEquals(13_467L, doc.lines[1].words.last().endMs)
        assertEquals(114_060L, doc.lines[2].words.first().startMs)
        assertEquals(116_112L, doc.lines[2].words.last().endMs)
        assertEquals(114_060L, doc.lines[3].words.first().startMs)
        assertEquals(114_499L, doc.lines[3].words.last().endMs)
    }

    @Test
    fun parse_montagemMiauBurstAndLateTail_producesSmoothMonotonicWords() {
        val yaml = """
            version: "1.0"
            lines:
              - text: "Por comeloncito ahora está llorando"
                start_ms: 5450
                end_ms: 7270
                words:
                  - text: "Por "
                    start_ms: 5700
                    end_ms: 6083
                  - text: "comeloncito "
                    start_ms: 6083
                    end_ms: 6231
                  - text: "ahora "
                    start_ms: 6297
                    end_ms: 6579
                  - text: "est"
                    start_ms: 6579
                    end_ms: 6845
                  - text: "á "
                    start_ms: 6845
                    end_ms: 7295
                  - text: "llorando"
                    start_ms: 7295
                    end_ms: 8255
              - text: "Pobre mi gatito, alguien le ha pegado"
                start_ms: 50720
                end_ms: 52630
                words:
                  - text: "Pobre "
                    start_ms: 50720
                    end_ms: 50770
                  - text: "mi "
                    start_ms: 50770
                    end_ms: 50820
                  - text: "gatito, "
                    start_ms: 50820
                    end_ms: 50870
                  - text: "alguien "
                    start_ms: 50870
                    end_ms: 50920
                  - text: "le "
                    start_ms: 50920
                    end_ms: 50970
                  - text: "ha "
                    start_ms: 50970
                    end_ms: 51136
                  - text: "pegado"
                    start_ms: 51136
                    end_ms: 52871
              - text: "Por comeloncito ahora está llorando"
                start_ms: 52630
                end_ms: 54440
                words:
                  - text: "Por "
                    start_ms: 52630
                    end_ms: 52800
                  - text: "comeloncito "
                    start_ms: 52800
                    end_ms: 53422
                  - text: "ahora "
                    start_ms: 53422
                    end_ms: 53705
                  - text: "está "
                    start_ms: 53705
                    end_ms: 53988
                  - text: "llorando"
                    start_ms: 53988
                    end_ms: 54441
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.LOCAL_CACHE)
        assertNotNull(doc)
        doc!!

        val lateTailLine = doc.lines[0]
        assertEquals(5_700L, lateTailLine.words.first().startMs)
        assertEquals(8_255L, lateTailLine.words.last().endMs)

        val burstLine = doc.lines[1]
        assertEquals(50_720L, burstLine.words.first().startMs)
        assertEquals(52_871L, burstLine.words.last().endMs)
        for (i in 1 until burstLine.words.size) {
            assertTrue(burstLine.words[i].startMs >= burstLine.words[i - 1].endMs)
        }
    }

    @Test
    fun parse_handlesNullListsAndFloatingPointOrClockTimestamps() {
        val yaml = """
            version: "1.0"
            metadata:
              title: "Flexible"
              song_parts: null
            lines:
              - text: "Float timing line"
                start_ms: 12000.0
                end_ms: 15500.6
                words: null
                is_background_vocal: null
              - text: "Clock timing line"
                start_ms: "00:16.50"
                end_ms: "00:20.00"
        """.trimIndent()

        val doc = YamlLyricsParser.parse(yaml, LyricSource.SIDECAR_YAML)
        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.lines.size)
        assertEquals(12_000L, doc.lines[0].startMs)
        assertEquals(15_501L, doc.lines[0].endMs)
        assertEquals(16_500L, doc.lines[1].startMs)
        assertEquals(20_000L, doc.lines[1].endMs)
    }
}
