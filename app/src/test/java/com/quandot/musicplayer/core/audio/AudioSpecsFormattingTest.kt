package com.quandot.musicplayer.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AudioSpecsFormattingTest {

    @Test
    fun formatKhz_stripsTrailingZeroForEvenRatesAndUsesDotForOddRatesAcrossLocales() {
        val previous = Locale.getDefault()
        try {
            for (locale in listOf(Locale.US, Locale.GERMANY, Locale.forLanguageTag("vi-VN"))) {
                Locale.setDefault(locale)

                assertEquals("48 kHz", AudioSpecsHelper.formatKhz(48_000))
                assertEquals("96 kHz", AudioSpecsHelper.formatKhz(96_000))
                assertEquals("192 kHz", AudioSpecsHelper.formatKhz(192_000))
                assertEquals("384 kHz", AudioSpecsHelper.formatKhz(384_000))

                assertEquals("44.1 kHz", AudioSpecsHelper.formatKhz(44_100))
                assertEquals("88.2 kHz", AudioSpecsHelper.formatKhz(88_200))
                assertEquals("176.4 kHz", AudioSpecsHelper.formatKhz(176_400))
                assertEquals("352.8 kHz", AudioSpecsHelper.formatKhz(352_800))

                assertEquals("", AudioSpecsHelper.formatKhz(0))
            }
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun formatMhz_usesDotDecimalAcrossLocales() {
        val previous = Locale.getDefault()
        try {
            for (locale in listOf(Locale.US, Locale.GERMANY, Locale.forLanguageTag("vi-VN"))) {
                Locale.setDefault(locale)

                assertEquals("2.8 MHz", AudioSpecsHelper.formatMhz(2_822_400))
                assertEquals("5.6 MHz", AudioSpecsHelper.formatMhz(5_644_800))
                assertEquals("11.3 MHz", AudioSpecsHelper.formatMhz(11_289_600))
                assertEquals("22.6 MHz", AudioSpecsHelper.formatMhz(22_579_200))
                assertEquals("", AudioSpecsHelper.formatMhz(0))
            }
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun isHiRes_recognizesIntegerAndDecimalKhzFormats() {
        assertTrue(AudioSpecsHelper.isHiRes("FLAC • 24-bit/96 kHz"))
        assertTrue(AudioSpecsHelper.isHiRes("FLAC • 16-bit/192 kHz"))
        assertTrue(AudioSpecsHelper.isHiRes("WAV • 24-bit/44.1 kHz"))
        assertTrue(AudioSpecsHelper.isHiRes("WAV • 32-bit float/48 kHz"))
        assertTrue(AudioSpecsHelper.isHiRes("DSD64 • 1-bit/2.8 MHz"))
        assertFalse(AudioSpecsHelper.isHiRes("FLAC • 16-bit/44.1 kHz"))
    }

    @Test
    fun resolveSongQualityBadge_separatesDsdAndHiResAndCdHqAndLossyTracks() {
        assertEquals(
            SongQualityBadge.DSD,
            AudioSpecsHelper.resolveSongQualityBadge("DSD64", 2_822_400, 1, "/music/track.dsf"),
        )
        assertEquals(
            SongQualityBadge.DSD,
            AudioSpecsHelper.resolveSongQualityBadge("", 0, 0, "/music/track.dff"),
        )
        assertEquals(
            SongQualityBadge.HI_RES,
            AudioSpecsHelper.resolveSongQualityBadge("FLAC", 44_100, 24, "/music/24bit.flac"),
        )
        assertEquals(
            SongQualityBadge.HI_RES,
            AudioSpecsHelper.resolveSongQualityBadge("FLAC", 96_000, 16, "/music/96k.flac"),
        )
        assertEquals(
            SongQualityBadge.HQ,
            AudioSpecsHelper.resolveSongQualityBadge("FLAC", 44_100, 16, "/music/cd.flac"),
        )
        assertEquals(
            SongQualityBadge.HQ,
            AudioSpecsHelper.resolveSongQualityBadge("FLAC", 48_000, 16, "/music/48k.flac"),
        )
        assertEquals(
            SongQualityBadge.HQ,
            AudioSpecsHelper.resolveSongQualityBadge("ALAC", 44_100, 16, "/music/cd.m4a"),
        )
        assertEquals(
            SongQualityBadge.HQ,
            AudioSpecsHelper.resolveSongQualityBadge("", 0, 0, "/music/cd.wav", "WAV • 16-bit/44.1 kHz"),
        )
        assertEquals(
            SongQualityBadge.HQ,
            AudioSpecsHelper.resolveSongQualityBadge("", 0, 0, "/music/48k.wav", "WAV • 16-bit/48 kHz"),
        )
        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge("FLAC", 32_000, 16, "/music/32k.flac"),
        )
        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge("AAC", 44_100, 16, "/music/aac.m4a"),
        )
        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge("AAC", 48_000, 16, "/music/aac48.m4a"),
        )
        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge("", 44_100, 16, "/music/unknown.m4a"),
        )
        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge("MP3", 48_000, 24, "/music/song.mp3"),
        )
        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge("AAC", 96_000, 16, "/music/aac96.m4a"),
        )
        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge("OPUS", 96_000, 16, "/music/opus96.opus"),
        )
        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge("MP3", 96_000, 24, "/music/mp3_96.mp3", "MP3 • 24-bit/96 kHz"),
        )
        assertEquals(
            SongQualityBadge.HI_RES,
            AudioSpecsHelper.resolveSongQualityBadge("", 0, 0, "/music/song.wav", "WAV • 24-bit/48 kHz"),
        )
    }

    @Test
    fun resolveUniformAlbumQualityBadges_requiresAllTracksToMatchSingleQualityBadge() {
        val result = AudioSpecsHelper.resolveUniformAlbumQualityBadgesFromEntries(
            listOf(
                1L to SongQualityBadge.HI_RES,
                1L to SongQualityBadge.HI_RES,
                2L to SongQualityBadge.DSD,
                2L to SongQualityBadge.DSD,
                3L to SongQualityBadge.HQ,
                3L to SongQualityBadge.HQ,
                4L to SongQualityBadge.HI_RES,
                4L to null,
                5L to SongQualityBadge.HQ,
                5L to SongQualityBadge.HI_RES,
                6L to null,
                6L to null,
            ),
        )
        assertEquals(SongQualityBadge.HI_RES, result[1L])
        assertEquals(SongQualityBadge.DSD, result[2L])
        assertEquals(SongQualityBadge.HQ, result[3L])
        assertNull(result[4L])
        assertNull(result[5L])
        assertNull(result[6L])
        assertEquals(3, result.size)
    }
}
