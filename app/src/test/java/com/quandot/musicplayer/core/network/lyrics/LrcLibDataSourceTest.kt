package com.quandot.musicplayer.core.network.lyrics

import com.quandot.musicplayer.core.model.LyricSource
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LrcLibDataSourceTest {

    private lateinit var server: MockWebServer
    private lateinit var dataSource: LrcLibDataSource

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        dataSource = LrcLibDataSource(
            baseUrl = server.url("/"),
            versionName = "1.2.0-test"
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun fetchLyrics_exactGetSendsDurationInSecondsAndRequiredUserAgent() = runBlocking {
        val yamlPayload = """
            version: "1.0"
            lines:
              - text: "Hello world"
                start_ms: 1000
                end_ms: 3000
                words:
                  - text: "Hello "
                    start_ms: 1000
                    end_ms: 2000
                  - text: "world"
                    start_ms: 2000
                    end_ms: 3000
        """.trimIndent().replace("\"", "\\\"").replace("\n", "\\n")

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":1,"trackName":"Hello","artistName":"Artist","duration":215,"instrumental":false,"lyricsfile":"$yamlPayload","syncedLyrics":"[00:01.00]Hello world"}""")
        )

        val query = LyricsTrackQuery(
            songId = 10L,
            title = "Hello",
            artist = "Artist",
            album = "Album",
            durationMs = 215_400L
        )
        val outcome = dataSource.fetchLyrics(query)
        assertTrue(outcome is LrcLibOutcome.Found)
        val found = outcome as LrcLibOutcome.Found
        assertEquals(CachedLyricFormat.YAML, found.format)
        assertEquals(LyricSource.LRCLIB_REMOTE, found.document.source)
        assertTrue(found.document.isWordSynced)

        val recorded = server.takeRequest()
        assertEquals("PlayDepth/1.2.0-test (https://github.com/daoquan1002/playdepth-music)", recorded.getHeader("User-Agent"))
        assertEquals("/api/get", recorded.requestUrl?.encodedPath)
        assertEquals("215", recorded.requestUrl?.queryParameter("duration"))
        assertEquals("Hello", recorded.requestUrl?.queryParameter("track_name"))
        assertEquals("Artist", recorded.requestUrl?.queryParameter("artist_name"))
        assertEquals("Album", recorded.requestUrl?.queryParameter("album_name"))
    }

    @Test
    fun fetchLyrics_fallsBackToSearchFiltersDurationAndPrefersLyricsfileOverLrcAndPlain() = runBlocking {
        // 1. /api/get -> 404
        server.enqueue(MockResponse().setResponseCode(404))
        // 2. /api/search -> returns candidates: one outside +-5s, one plain, one synced LRC, one YAML
        val yaml = """
            version: "1.0"
            lines:
              - text: "Picked YAML"
                start_ms: 1000
                end_ms: 2000
                words:
                  - text: "Picked "
                    start_ms: 1000
                    end_ms: 1500
                  - text: "YAML"
                    start_ms: 1500
                    end_ms: 2000
        """.trimIndent().replace("\"", "\\\"").replace("\n", "\\n")

        val searchJson = """
            [
              {"id":1,"duration":230.0,"lyricsfile":"$yaml"},
              {"id":2,"duration":202.0,"plainLyrics":"Plain only"},
              {"id":3,"duration":201.0,"syncedLyrics":"[00:01.00]Synced LRC"},
              {"id":4,"duration":199.0,"lyricsfile":"$yaml","syncedLyrics":"[00:01.00]Fallback"}
            ]
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(searchJson))

        val query = LyricsTrackQuery(
            songId = 20L,
            title = "Track",
            artist = "Artist",
            durationMs = 200_000L
        )
        val outcome = dataSource.fetchLyrics(query)
        assertTrue(outcome is LrcLibOutcome.Found)
        val found = outcome as LrcLibOutcome.Found
        assertEquals(CachedLyricFormat.YAML, found.format)
        assertEquals("Picked YAML", found.document.lines.first().text)
    }

    @Test
    fun fetchLyrics_normalizesQueryAndHandlesPlainAndInstrumental() = runBlocking {
        // 1. /api/get -> 404
        server.enqueue(MockResponse().setResponseCode(404))
        // 2. raw /api/search -> empty
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        // 3. normalized /api/search -> returns plainLyrics only
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""[{"id":9,"duration":181.0,"plainLyrics":"Line A\nLine B"}]""")
        )

        val query = LyricsTrackQuery(
            songId = 30L,
            title = "Song Name (Remastered 2020) [FLAC]",
            artist = "Artist feat. Guest",
            durationMs = 180_000L
        )
        val outcome = dataSource.fetchLyrics(query)
        assertTrue(outcome is LrcLibOutcome.Found)
        val found = outcome as LrcLibOutcome.Found
        assertEquals(CachedLyricFormat.PLAIN, found.format)
        assertFalse(found.document.isSynced)
        assertEquals(2, found.document.lines.size)
        assertEquals(0L, found.document.lines[0].startMs)
        assertEquals(0L, found.document.lines[0].endMs)

        server.takeRequest() // /api/get
        server.takeRequest() // raw /api/search
        val normalizedReq = server.takeRequest()
        assertEquals("Song Name", normalizedReq.requestUrl?.queryParameter("track_name"))
        assertEquals("Artist", normalizedReq.requestUrl?.queryParameter("artist_name"))

        // Instrumental response check
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":10,"duration":180,"instrumental":true}""")
        )
        val instOutcome = dataSource.fetchLyrics(
            LyricsTrackQuery(songId = 31L, title = "Nocturne", artist = "Chopin", durationMs = 180_000L)
        )
        assertTrue(instOutcome is LrcLibOutcome.Instrumental)
        val instDoc = (instOutcome as LrcLibOutcome.Instrumental).document
        assertTrue(instDoc.isInstrumental)
        assertTrue(instDoc.lines.isEmpty())
        assertEquals(LyricSource.LRCLIB_REMOTE, instDoc.source)
    }

    @Test
    fun fetchLyrics_serverErrorReturnsTransientError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        val outcome = dataSource.fetchLyrics(
            LyricsTrackQuery(songId = 40L, title = "Song", artist = "Artist", durationMs = 180_000L)
        )
        assertTrue(outcome is LrcLibOutcome.TransientError)
    }
}
