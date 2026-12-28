/** UnknownIndexAndEmptyCoverTest — Unit tests for unknown entity indexing and empty-cover album palettes. */
package com.quandot.musicplayer.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.core.designsystem.color.AlbumColorExtractor
import com.quandot.musicplayer.core.designsystem.color.ArtworkEdgeColorSampler
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme

// ═══ Test Suite ═══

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
    fun emptyCoverEdgePaletteReflectsCobaltAndGoldColorThemes() {
        val cobalt = ArtworkEdgeColorSampler.fromEmptyCover(AppColorTheme.COBALT)
        val gold = ArtworkEdgeColorSampler.fromEmptyCover(AppColorTheme.GOLD)

        assertEquals(0xFF232733.toInt(), cobalt.topLeftArgb)
        assertEquals(0xFF151821.toInt(), cobalt.bottomRightArgb)
        assertEquals(0xFFDCD8CC.toInt(), gold.topLeftArgb)
        assertEquals(0xFFEAE7DE.toInt(), gold.bottomRightArgb)

        val cobaltLuma = ((cobalt.unifiedArgb ushr 16) and 0xFF)
        val goldLuma = ((gold.unifiedArgb ushr 16) and 0xFF)
        assertTrue(goldLuma > (cobaltLuma + 150))

        val cobaltAlbum = AlbumColorExtractor.fromEmptyCover(AppColorTheme.COBALT)
        val goldAlbum = AlbumColorExtractor.fromEmptyCover(AppColorTheme.GOLD)
        assertTrue(cobaltAlbum.landscapeIsDarkAmbient)
        assertFalse(goldAlbum.landscapeIsDarkAmbient)
    }
}
