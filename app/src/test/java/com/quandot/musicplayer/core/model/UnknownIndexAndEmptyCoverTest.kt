package com.quandot.musicplayer.core.model

import com.quandot.musicplayer.core.designsystem.theme.ArtworkEdgeColorSampler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnknownIndexAndEmptyCoverTest {

    @Test
    fun unknownEntitiesHaveEmptyIndexLetter() {
        assertEquals("", Album(id = 1L, title = "<unknown>", artist = "A", songCount = 1).indexLetter)
        assertEquals("", Album(id = 2L, title = "Unknown Album", artist = "A", songCount = 1).indexLetter)
        assertEquals("", Artist(id = 1L, name = "<unknown>", songCount = 1, albumCount = 1).indexLetter)
        assertEquals("", Artist(id = 2L, name = "Nghệ sĩ không xác định", songCount = 1, albumCount = 1).indexLetter)
        assertEquals("", Genre(name = "Unknown genre", songCount = 1).indexLetter)
        assertEquals("", Genre(name = "Thể loại không xác định", songCount = 1).indexLetter)
    }

    @Test
    fun knownEntitiesPreserveAlphabetAndSymbolIndexLetter() {
        assertEquals("A", Album(id = 3L, title = "Abbey Road", artist = "Beatles", songCount = 17).indexLetter)
        assertEquals("#", Album(id = 4L, title = "1989", artist = "Taylor Swift", songCount = 13).indexLetter)
        assertEquals("D", Artist(id = 3L, name = "Đen Vâu", songCount = 5, albumCount = 1).indexLetter)
        assertEquals("R", Genre(name = "Rock", songCount = 10).indexLetter)
    }

    @Test
    fun emptyCoverEdgePaletteReflectsDarkAndLightTheme() {
        val dark = ArtworkEdgeColorSampler.fromEmptyCover(isDarkTheme = true)
        val light = ArtworkEdgeColorSampler.fromEmptyCover(isDarkTheme = false)

        assertEquals(0xFF232733.toInt(), dark.topLeftArgb)
        assertEquals(0xFF151821.toInt(), dark.bottomRightArgb)
        assertEquals(0xFFEAF0F8.toInt(), light.topLeftArgb)
        assertEquals(0xFFDCE4F2.toInt(), light.bottomRightArgb)

        val darkLuma = ((dark.unifiedArgb ushr 16) and 0xFF)
        val lightLuma = ((light.unifiedArgb ushr 16) and 0xFF)
        assertTrue(lightLuma > darkLuma + 150)
    }
}
