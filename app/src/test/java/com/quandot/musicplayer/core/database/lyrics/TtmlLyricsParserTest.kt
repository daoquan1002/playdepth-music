package com.quandot.musicplayer.core.database.lyrics

import com.quandot.musicplayer.core.model.LyricSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtmlLyricsParserTest {

    @Test
    fun parseSmilTimeToMs_handlesAllClockAndOffsetFormats() {
        assertEquals(83_456L, TtmlLyricsParser.parseSmilTimeToMs("00:01:23.456"))
        assertEquals(3_723_450L, TtmlLyricsParser.parseSmilTimeToMs("1:02:03.45"))
        assertEquals(83_456L, TtmlLyricsParser.parseSmilTimeToMs("01:23.456"))
        assertEquals(83_500L, TtmlLyricsParser.parseSmilTimeToMs("01:23.5"))
        assertEquals(83_000L, TtmlLyricsParser.parseSmilTimeToMs("01:23"))
        assertEquals(12_450L, TtmlLyricsParser.parseSmilTimeToMs("12.45s"))
        assertEquals(12_450L, TtmlLyricsParser.parseSmilTimeToMs("12450ms"))
        assertEquals(12_340L, TtmlLyricsParser.parseSmilTimeToMs("12.34"))
        assertEquals(90_000L, TtmlLyricsParser.parseSmilTimeToMs("1.5m"))
        assertEquals(3_600_000L, TtmlLyricsParser.parseSmilTimeToMs("1h"))
        assertNull(TtmlLyricsParser.parseSmilTimeToMs("   "))
        assertNull(TtmlLyricsParser.parseSmilTimeToMs("invalid"))
    }

    @Test
    fun parse_preservesSpacesBetweenAndInsideSpansAndSyllables() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal"
                itunes:timing="Word">
              <body>
                <div itunes:song-part="Verse">
                  <p begin="00:01.000" end="00:04.500" ttm:agent="v1">
                    <span begin="00:01.000" end="00:01.500">Hel</span><span begin="00:01.500" end="00:02.000">lo</span> <span begin="00:02.000" end="00:03.000">world</span> <span begin="00:03.000" end="00:04.000">today</span>
                  </p>
                  <p begin="00:05.000" end="00:07.000" ttm:agent="v2">
                    <span begin="00:05.000" end="00:06.000">Good </span><span begin="00:06.000" end="00:07.000">night</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val doc = TtmlLyricsParser.parse(xml, LyricSource.SIDECAR_TTML)
        assertNotNull(doc)
        doc!!
        assertEquals(LyricSource.SIDECAR_TTML, doc.source)
        assertTrue(doc.isWordSynced)
        assertEquals(listOf("Verse"), doc.metadata?.songParts)
        assertEquals(2, doc.lines.size)

        val line1 = doc.lines[0]
        assertEquals("Hello world today", line1.text)
        assertEquals("v1", line1.agent)
        assertEquals(4, line1.words.size)
        assertEquals("Hel", line1.words[0].text)
        assertEquals("lo ", line1.words[1].text)
        assertEquals("world ", line1.words[2].text)
        assertEquals("today", line1.words[3].text)
        assertEquals("Hello world today", line1.words.joinToString("") { it.text })

        val line2 = doc.lines[1]
        assertEquals("Good night", line2.text)
        assertEquals("v2", line2.agent)
        assertEquals("Good ", line2.words[0].text)
        assertEquals("night", line2.words[1].text)
    }

    @Test
    fun parse_supportsAmllTranslationRomanizationAndBackgroundVocals() {
        val xml = """
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal"
                xmlns:amll="http://www.example.com/amll">
              <head>
                <metadata>
                  <amll:meta key="musicName" value="Sakura" />
                  <amll:meta key="artists" value="Tester" />
                </metadata>
              </head>
              <body>
                <div itunes:song-part="Chorus">
                  <p begin="10.0s" end="15.0s" ttm:agent="v1">
                    <span begin="10.0s" end="12.0s">桜</span><span begin="12.0s" end="14.0s">舞う</span>
                    <span ttm:role="x-roman">Sakura mau</span>
                    <span ttm:role="x-translation">Hoa anh đào bay</span>
                    <span ttm:role="x-bg" begin="13.0s" end="15.0s">
                      <span begin="13.0s" end="14.0s">(oh </span><span begin="14.0s" end="15.0s">yeah)</span>
                      <span ttm:role="x-translation">(ồ yeah)</span>
                    </span>
                  </p>
                  <p begin="16.0s" end="19.0s" ttm:role="x-bg">
                    Echoes fading
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val doc = TtmlLyricsParser.parse(xml, LyricSource.SIDECAR_TTML)
        assertNotNull(doc)
        doc!!
        assertEquals("Sakura", doc.metadata?.title)
        assertEquals("Tester", doc.metadata?.artist)
        assertEquals(listOf("Chorus"), doc.metadata?.songParts)
        assertEquals(3, doc.lines.size)

        val main = doc.lines[0]
        assertFalse(main.isBackgroundVocal)
        assertEquals("桜舞う", main.text)
        assertEquals("Sakura mau", main.romanization)
        assertEquals("Hoa anh đào bay", main.translation)
        assertEquals(2, main.words.size)

        val nestedBg = doc.lines[1]
        assertTrue(nestedBg.isBackgroundVocal)
        assertEquals(13_000L, nestedBg.startMs)
        assertEquals(15_000L, nestedBg.endMs)
        assertEquals("(oh yeah)", nestedBg.text)
        assertEquals("(ồ yeah)", nestedBg.translation)
        assertEquals(2, nestedBg.words.size)

        val standaloneBg = doc.lines[2]
        assertTrue(standaloneBg.isBackgroundVocal)
        assertEquals("Echoes fading", standaloneBg.text)
        assertTrue(standaloneBg.words.isEmpty())
    }

    @Test
    fun parse_ttmlWithZeroWordTimings_disablesWordSync() {
        val xml = """
            <tt xmlns="http://www.w3.org/ns/ttml">
              <body>
                <div>
                  <p begin="00:01.000" end="00:05.000">
                    <span begin="00:00.000" end="00:00.000">Hello </span>
                    <span begin="00:00.000" end="00:00.000">world</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val doc = TtmlLyricsParser.parse(xml, LyricSource.SIDECAR_TTML)
        assertNotNull(doc)
        doc!!
        assertFalse(doc.isWordSynced)
        assertTrue(doc.isSynced)
    }

    @Test
    fun parse_ttmlRecordsEmptyParagraphsAsBlankBreaks() {
        val xml = """
            <tt xmlns="http://www.w3.org/ns/ttml">
              <body>
                <div>
                  <p begin="00:10.000" end="00:13.000">First line</p>
                  <p begin="00:15.000" />
                  <p begin="00:20.000" end="00:23.000">Second line</p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val doc = TtmlLyricsParser.parse(xml, LyricSource.SIDECAR_TTML)
        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.lines.size)
        assertEquals(listOf(15_000L), doc.blankTimestampsMs)
    }

    @Test
    fun parse_ttmlBackgroundVocalWithoutBeginAttr_usesFirstWordStartMs() {
        val xml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body>
                <div>
                  <p begin="10.0s" end="15.0s">
                    <span begin="10.0s" end="13.0s">Lead vocal</span>
                    <span ttm:role="x-bg">
                      <span begin="9.5s" end="11.0s">(early bg)</span>
                    </span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val doc = TtmlLyricsParser.parse(xml, LyricSource.SIDECAR_TTML)
        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.lines.size)
        val bg = doc.lines.first { it.isBackgroundVocal }
        assertEquals(9_500L, bg.startMs)
        assertEquals(11_000L, bg.endMs)
    }

    @Test
    fun parse_supportsItunesMetadataHeadTranslationsTransliterationsAndLineBreaks() {
        val xml = """
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal">
              <head>
                <metadata>
                  <iTunesMetadata xmlns="http://music.apple.com/lyric-ttml-internal">
                    <translations>
                      <translation xml:lang="vi">
                        <text for="L1">Xin chào<br/>thế giới <span ttm:role="x-bg">(nền)</span></text>
                      </translation>
                    </translations>
                    <transliterations>
                      <transliteration xml:lang="ja-Latn">
                        <text for="L1"><span begin="00:01.000" end="00:02.000">Kon </span><span begin="00:02.000" end="00:03.000">nichiwa</span></text>
                      </transliteration>
                    </transliterations>
                  </iTunesMetadata>
                </metadata>
              </head>
              <body>
                <div>
                  <p begin="00:01.000" end="00:04.000" itunes:key="L1">
                    <span begin="00:01.000" end="00:02.000">こん</span><span begin="00:02.000" end="00:03.000">にちは</span>
                    <span ttm:role="x-bg" begin="00:03.000" end="00:04.000">(hey)</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val doc = TtmlLyricsParser.parse(xml, LyricSource.SIDECAR_TTML)
        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.lines.size)
        val main = doc.lines[0]
        assertEquals("こんにちは", main.text)
        assertEquals("Xin chào thế giới", main.translation)
        assertEquals("Kon nichiwa", main.romanization)
        val bg = doc.lines[1]
        assertTrue(bg.isBackgroundVocal)
        assertEquals("(nền)", bg.translation)
    }
}
