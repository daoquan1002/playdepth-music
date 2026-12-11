/**
 * MusicLibraryFolderSearchAndLyricsCjkTest — JVM unit tests for Files tab search and static CJK lyrics weighting.
 *
 * @remarks
 * Verifies directory-scoped searching across nested folders and filename/metadata predicates
 * while excluding WebDAV entries, and validates Han/Kana/Hangul/Bopomofo detection for static lyrics.
 *
 * @see searchDirectoryLevel
 * @see matchesFileBrowserTrackFields
 * @see containsCjkIdeographOrSyllable
 */
package com.quandot.musicplayer.feature.library.domain

// External SDK / Jetpack / third-party libraries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Internal modules
import com.quandot.musicplayer.core.designsystem.components.lyrics.containsCjkIdeographOrSyllable

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.Folder

// ═══ Unit Tests ═══
class MusicLibraryFolderSearchAndLyricsCjkTest {

    @Test
    fun searchDirectoryLevel_excludesSubfoldersDuringSearchAndRestoresOnBlankQuery() {
        val folders = listOf(
            Folder("Lossless", "/storage/emulated/0/Music/Lossless", 1),
            Folder("Live", "/storage/emulated/0/Music/Jazz/Live", 1),
        )

        val scopedSearch = searchDirectoryLevel(
            currentPath = "/storage/emulated/0/Music",
            songs = emptyList(),
            folders = folders,
            query = "Live",
        )
        assertTrue(scopedSearch.subDirectories.isEmpty())
        assertTrue(scopedSearch.directSongs.isEmpty())

        val emptyFallback = searchDirectoryLevel(
            currentPath = "/storage/emulated/0/Music",
            songs = emptyList(),
            folders = folders,
            query = "   ",
        )
        assertEquals(listOf("Jazz", "Lossless"), emptyFallback.subDirectories.map { it.name })
    }

    @Test
    fun isDirectFileInDirectory_matchesOnlyImmediateDirectoryAndSkipsWebDav() {
        assertTrue(
            isDirectFileInDirectory(
                filePath = "/storage/emulated/0/Music/01_sakura.flac",
                directoryPath = "/storage/emulated/0/Music/",
            ),
        )
        assertFalse(
            isDirectFileInDirectory(
                filePath = "/storage/emulated/0/Music/Lossless/02_sakura_live.flac",
                directoryPath = "/storage/emulated/0/Music",
            ),
        )
        assertFalse(
            isDirectFileInDirectory(
                filePath = "/storage/emulated/0/Downloads/03_sakura.flac",
                directoryPath = "/storage/emulated/0/Music",
            ),
        )
        assertFalse(
            isDirectFileInDirectory(
                filePath = "webdav://acc1/Music/04_sakura.flac",
                directoryPath = "/storage/emulated/0/Music",
            ),
        )
    }

    @Test
    fun matchesFileBrowserTrackFields_matchesFileNameAndMetadataCaseInsensitively() {
        assertTrue(
            matchesFileBrowserTrackFields(
                title = "Track 01",
                artist = "Unknown",
                album = "Live Collection",
                fileName = "01_sakura_master_24bit.flac",
                query = "sakura_master",
            ),
        )
        assertTrue(
            matchesFileBrowserTrackFields(
                title = "Night Wind",
                artist = "Utada Hikaru",
                album = "First Love",
                fileName = "track02.m4a",
                query = "utada",
            ),
        )
        assertFalse(
            matchesFileBrowserTrackFields(
                title = "Track 01",
                artist = "Artist",
                album = "Album",
                fileName = "01_song.flac",
                query = "nonexistent",
            ),
        )
    }

    @Test
    fun containsCjkIdeographOrSyllable_detectsJapaneseKoreanChineseAndExcludesLatin() {
        assertTrue(containsCjkIdeographOrSyllable("さくら (Hiragana)"))
        assertTrue(containsCjkIdeographOrSyllable("カタカナ"))
        assertTrue(containsCjkIdeographOrSyllable("夜に駆ける"))
        assertTrue(containsCjkIdeographOrSyllable("사랑해요"))
        assertTrue(containsCjkIdeographOrSyllable("ㄅㄆㄇㄈ"))

        assertFalse(containsCjkIdeographOrSyllable("Tiếng Việt có dấu & English 123"))
        assertFalse(containsCjkIdeographOrSyllable("   "))
    }
}
