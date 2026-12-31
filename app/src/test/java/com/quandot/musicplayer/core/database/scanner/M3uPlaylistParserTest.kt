/** M3uPlaylistParserTest — JVM unit tests for M3U/M3U8 parsing, track matching, and rescan protection. */
package com.quandot.musicplayer.core.database.scanner

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.core.database.M3uPlaylistSyncRecord

// ═══ Unit Tests ═══
class M3uPlaylistParserTest {

    @Test
    fun isSupportedM3uName_acceptsM3uAndM3u8CaseInsensitive() {
        assertTrue(isSupportedM3uName("favorites.m3u"))
        assertTrue(isSupportedM3uName("chill_mix.M3U8"))
        assertTrue(isSupportedM3uName("/storage/emulated/0/Music/Top Hits.M3u"))
        assertFalse(isSupportedM3uName("album.flac"))
        assertFalse(isSupportedM3uName("playlist.pls"))
        assertFalse(isSupportedM3uName(""))
        assertFalse(isSupportedM3uName(null))
    }

    @Test
    fun parseM3uBytes_handlesUtf8BomPlaylistDirectiveAndFiltersStreams() {
        val raw = buildString {
            append('\uFEFF')
            appendLine("#EXTM3U")
            appendLine("#PLAYLIST:Nhạc Việt Lossless")
            appendLine("#EXTINF:245,Nghệ Sĩ - Bài Hát Một")
            appendLine("01 - Bài Hát Một.flac")
            appendLine("")
            appendLine("# Simple comment")
            appendLine("https://stream.example.com/live.m3u8")
            appendLine("\"../Albums/02 - Track Two.mp3\"")
            appendLine("file:///storage/emulated/0/Music/Rock%2BPop/03%20Song.dsf")
        }.toByteArray(Charsets.UTF_8)

        val parsed = parseM3uBytes(raw, fileDisplayName = "ignored_name.m3u8")
        assertEquals("Nhạc Việt Lossless", parsed.title)
        assertEquals(
            listOf(
                "01 - Bài Hát Một.flac",
                "../Albums/02 - Track Two.mp3",
                "file:///storage/emulated/0/Music/Rock%2BPop/03%20Song.dsf",
            ),
            parsed.entries,
        )
        assertTrue(parsed.contentHash.isNotEmpty())
    }

    @Test
    fun parseM3uBytes_fallsBackToFilenameAndLegacyWindows1252WhenNotUtf8() {
        val win1252 = Charset.forName("windows-1252")
        val content = "#EXTM3U\nCafé Music\\01 - Chanson d'été.mp3\n"
        val parsed = parseM3uBytes(
            rawBytes = content.toByteArray(win1252),
            fileDisplayName = "Evening Mix.m3u",
            preferUtf8 = true,
        )
        assertEquals("Evening Mix", parsed.title)
        assertEquals(listOf("Café Music\\01 - Chanson d'été.mp3"), parsed.entries)
    }

    @Test
    fun resolveM3uEntryPath_resolvesRelativeParentSegmentsAndFileUris() {
        val parent = "/storage/emulated/0/Music/Playlists"
        assertEquals(
            "/storage/emulated/0/Music/Playlists/01.flac",
            resolveM3uEntryPath("./01.flac", parent),
        )
        assertEquals(
            "/storage/emulated/0/Music/Albums/Rock/02.mp3",
            resolveM3uEntryPath("..\\Albums\\Rock\\02.mp3", parent),
        )
        assertEquals(
            "/storage/emulated/0/Music/Rock+Roll/Track 03.wav",
            resolveM3uEntryPath("file:///storage/emulated/0/Music/Rock%2BRoll/Track%2003.wav", parent),
        )
    }

    @Test
    fun m3uSongMatcher_resolvesExactRelativeSuffixAndUniqueFilenameWithoutFalsePositives() {
        val tracks = listOf(
            M3uTrackRef(10L, "/storage/emulated/0/Music/Playlists/Local.flac"),
            M3uTrackRef(20L, "/storage/emulated/0/Music/Pink Floyd/Dark Side/01.flac"),
            M3uTrackRef(30L, "/storage/emulated/0/Music/Daft Punk/Discovery/01.flac"),
            M3uTrackRef(40L, "/storage/emulated/0/Music/Unique/Rare Master.dsf"),
            M3uTrackRef(50L, "", contentUriStr = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2Fsaf.wv"),
        )
        val matcher = M3uSongMatcher(tracks)
        val matched = matcher.matchEntries(
            entries = listOf(
                "Local.flac",
                "D:\\Users\\Desktop\\Music\\Pink Floyd\\Dark Side\\01.flac",
                "01.flac",
                "/Volumes/Archive/Other/Rare Master.dsf",
                "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2Fsaf.wv",
                "Local.flac",
            ),
            playlistFilePath = "/storage/emulated/0/Music/Playlists/My Mix.m3u",
        )
        assertEquals(listOf(10L, 20L, 40L, 50L), matched)
    }

    @Test
    fun decideM3uSyncAction_preservesUserModifiedAndDeletedUntilDiskContentChanges() {
        val unchangedModified = M3uPlaylistSyncRecord(
            id = 5L,
            name = "My Mix",
            sourceKey = "/music/mix.m3u",
            sourceModifiedSec = 100L,
            sourceSize = 256L,
            sourceHash = "hash_v1",
            userModified = true,
            userDeleted = false,
            songCount = 3,
        )
        assertTrue(canSkipReadingM3uCandidate(unchangedModified, fileSize = 256L, dateModifiedSec = 100L, audioLibraryDelta = true))
        assertEquals(
            M3uSyncAction.NO_OP,
            decideM3uSyncAction(unchangedModified, "My Mix", "hash_v1", listOf(1L, 2L), listOf(2L, 1L)),
        )
        assertEquals(
            M3uSyncAction.UPDATE,
            decideM3uSyncAction(unchangedModified, "My Mix", "hash_v2", listOf(1L, 2L, 3L)),
        )

        val deletedRecord = unchangedModified.copy(userModified = false, userDeleted = true)
        assertTrue(canSkipReadingM3uCandidate(deletedRecord, fileSize = 256L, dateModifiedSec = 100L, audioLibraryDelta = true))
        assertEquals(
            M3uSyncAction.NO_OP,
            decideM3uSyncAction(deletedRecord, "My Mix", "hash_v1", listOf(1L, 2L)),
        )
        assertEquals(
            M3uSyncAction.UPDATE,
            decideM3uSyncAction(deletedRecord, "My Mix", "hash_v2", listOf(1L, 2L)),
        )
    }

    @Test
    fun decideM3uSyncAction_skipsEmptyNewPlaylistsAndPrunesEmptiedUnmodifiedPlaylists() {
        assertEquals(
            M3uSyncAction.NO_OP,
            decideM3uSyncAction(existing = null, parsedTitle = "Broken", contentHash = "h1", matchedSongIds = emptyList()),
        )
        assertEquals(
            M3uSyncAction.CREATE,
            decideM3uSyncAction(existing = null, parsedTitle = "Valid", contentHash = "h1", matchedSongIds = listOf(10L, 20L)),
        )

        val unmodified = M3uPlaylistSyncRecord(
            id = 8L,
            name = "Valid",
            sourceKey = "/music/valid.m3u",
            sourceModifiedSec = 100L,
            sourceSize = 120L,
            sourceHash = "h1",
            userModified = false,
            userDeleted = false,
            songCount = 2,
        )
        assertEquals(
            M3uSyncAction.NO_OP,
            decideM3uSyncAction(unmodified, "Valid", "h1", listOf(10L, 20L), listOf(10L, 20L)),
        )
        assertEquals(
            M3uSyncAction.UPDATE,
            decideM3uSyncAction(unmodified, "Valid", "h1", listOf(20L, 10L), listOf(10L, 20L)),
        )
        assertEquals(
            M3uSyncAction.DELETE,
            decideM3uSyncAction(unmodified, "Valid", "h2", emptyList(), listOf(10L, 20L)),
        )
    }
}
