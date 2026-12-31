/** LyricsSidecarMatcherTest — Unit tests for lyrics extension stripping, header metadata extraction, and ranking. */
package com.quandot.musicplayer.core.database.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// ═══ Unit Tests ═══
class LyricsSidecarMatcherTest {

    @Test
    fun stripLyricsExtension_handlesCompoundYamlSimpleExtensionsAndInvalidNames() {
        assertEquals("01. Song (v1.0)" to "lyricsfile.yaml", LyricsSidecarMatcher.stripLyricsExtension("01. Song (v1.0).lyricsfile.yaml"))
        assertEquals("Track" to "lyricsfile.yml", LyricsSidecarMatcher.stripLyricsExtension("Track.LYRICSFILE.YML"))
        assertEquals("Track" to "ttml", LyricsSidecarMatcher.stripLyricsExtension("/Music/Album/Track.TTML"))
        assertEquals("Track" to "yaml", LyricsSidecarMatcher.stripLyricsExtension("Track.yaml"))
        assertEquals("Track" to "yml", LyricsSidecarMatcher.stripLyricsExtension("Track.yml"))
        assertEquals("Track" to "lrc", LyricsSidecarMatcher.stripLyricsExtension("Track.lrc"))
        assertEquals("Track" to "txt", LyricsSidecarMatcher.stripLyricsExtension("Track.txt"))
        assertNull(LyricsSidecarMatcher.stripLyricsExtension("Track.flac"))
        assertNull(LyricsSidecarMatcher.stripLyricsExtension(".yaml"))
    }

    @Test
    fun detectExtensionFromContentOrName_prefersHintAndFallsBackToContent() {
        assertEquals("ttml", LyricsSidecarMatcher.detectExtensionFromContentOrName("plain", "song.ttml"))
        assertEquals("yml", LyricsSidecarMatcher.detectExtensionFromContentOrName("plain", "song.yml"))
        assertEquals("ttml", LyricsSidecarMatcher.detectExtensionFromContentOrName("<tt><body><p>Hi</p></body></tt>", "unknown_name"))
        assertEquals("yaml", LyricsSidecarMatcher.detectExtensionFromContentOrName("version: \"1.0\"\nlines:\n  - text: \"Hi\"", null))
        assertEquals("lrc", LyricsSidecarMatcher.detectExtensionFromContentOrName("[00:10.00]Hello", "lyrics"))
        assertEquals("txt", LyricsSidecarMatcher.detectExtensionFromContentOrName("Line one\nLine two", null))
    }

    @Test
    fun extractLightweightMetadata_readsTtmlYamlLrcHeadersAndStemFallback() {
        val ttmlHeader = """
            <tt><head><metadata>
              <amll:meta key="musicName" value="Sakura" />
              <amll:meta key="artists" value="Tester" />
            </metadata></head>
        """.trimIndent()
        assertEquals("sakura" to "tester", LyricsSidecarMatcher.extractLightweightMetadata("ttml", ttmlHeader, "random.ttml"))

        val yamlHeader = """
            version: "1.0"
            metadata:
              title: "Midnight City"
              artist: "M83"
            lines:
              - text: "Wait"
        """.trimIndent()
        assertEquals("midnight city" to "m83", LyricsSidecarMatcher.extractLightweightMetadata("yaml", yamlHeader, "track.yaml"))

        val lrcHeader = "[ar:Artist Name]\n[ti:Song Title]\n[00:01.00]Hi"
        assertEquals("song title" to "artist name", LyricsSidecarMatcher.extractLightweightMetadata("lrc", lrcHeader, "a.lrc"))

        assertEquals("song name" to "my artist", LyricsSidecarMatcher.extractLightweightMetadata("ttml", "<tt><body></body></tt>", "My Artist - Song Name.ttml"))
    }

    @Test
    fun selectBestIndexedCandidates_ranksSameDirOverLyricsSubdirOverCentralLyricsAndPreventsCollisions() {
        val sameDirTtml = record(
            lookupKey = "/music/album/01. track.ttml",
            parentDirKey = "/music/album",
            stemLower = "01. track",
            extLower = "ttml",
        )
        val sameDirYaml = record(
            lookupKey = "/music/album/01. track.yaml",
            parentDirKey = "/music/album",
            stemLower = "01. track",
            extLower = "yaml",
        )
        val subLyricsYml = record(
            lookupKey = "/music/album/lyrics/01. track.yml",
            parentDirKey = "/music/album/lyrics",
            stemLower = "01. track",
            extLower = "yml",
            inLyricsFolder = true,
        )
        val centralLyricsMeta = record(
            lookupKey = "/music/lyrics/artist a - track name.ttml",
            parentDirKey = "/music/lyrics",
            stemLower = "artist a - track name",
            extLower = "ttml",
            inLyricsFolder = true,
            titleNorm = "track name",
            artistNorm = "artist a",
        )
        val wrongArtistCollision = record(
            lookupKey = "/music/lyrics/other artist - track name.ttml",
            parentDirKey = "/music/lyrics",
            stemLower = "other artist - track name",
            extLower = "ttml",
            inLyricsFolder = true,
            titleNorm = "track name",
            artistNorm = "other artist",
        )
        val webDavRecord = record(
            lookupKey = "webdav://acc1/music/album/01. track.ttml",
            parentDirKey = "webdav://acc1/music/album",
            treeRootKey = "webdav://acc1",
            stemLower = "01. track",
            extLower = "ttml",
        )

        val ranked = LyricsSidecarMatcher.selectBestIndexedCandidates(
            trackPath = "/music/album/01. track.flac",
            trackContentUriStr = "file:///music/album/01.%20track.flac",
            trackTitle = "Track Name",
            trackArtist = "Artist A",
            records = listOf(wrongArtistCollision, webDavRecord, centralLyricsMeta, subLyricsYml, sameDirYaml, sameDirTtml),
            allowedExtensions = SIDECAR_ALL_EXTENSIONS,
        )
        assertEquals(
            listOf(sameDirTtml.lookupKey, sameDirYaml.lookupKey, subLyricsYml.lookupKey, centralLyricsMeta.lookupKey),
            ranked.map { it.lookupKey },
        )
    }

    @Test
    fun selectBestIndexedCandidates_isolatesWebDavAccounts() {
        val acc1Match = record(
            lookupKey = "webdav://acc1/music/song.yml",
            parentDirKey = "webdav://acc1/music",
            treeRootKey = "webdav://acc1",
            stemLower = "song",
            extLower = "yml",
        )
        val acc2Other = record(
            lookupKey = "webdav://acc2/music/song.ttml",
            parentDirKey = "webdav://acc2/music",
            treeRootKey = "webdav://acc2",
            stemLower = "song",
            extLower = "ttml",
        )
        val ranked = LyricsSidecarMatcher.selectBestIndexedCandidates(
            trackPath = "webdav://acc1/music/song.flac",
            trackContentUriStr = "webdav://acc1/music/song.flac",
            trackTitle = "Song",
            trackArtist = "Artist",
            records = listOf(acc2Other, acc1Match),
            allowedExtensions = SIDECAR_ALL_EXTENSIONS,
        )
        assertEquals(listOf(acc1Match.lookupKey), ranked.map { it.lookupKey })
    }

    private fun record(
        lookupKey: String,
        parentDirKey: String,
        treeRootKey: String = "content://tree",
        stemLower: String,
        extLower: String,
        inLyricsFolder: Boolean = false,
        titleNorm: String = "",
        artistNorm: String = "",
    ) = IndexedLyricsRecord(
        lookupKey = lookupKey,
        parentDirKey = parentDirKey,
        treeRootKey = treeRootKey,
        path = lookupKey,
        contentUriStr = lookupKey,
        displayName = "$stemLower.$extLower",
        stemLower = stemLower,
        extLower = extLower,
        inLyricsFolder = inLyricsFolder,
        fileSize = 128L,
        dateModifiedSec = 1000L,
        parsedTitleNorm = titleNorm,
        parsedArtistNorm = artistNorm,
        sourceTier = "SAF_DOCUMENT",
    )
}
