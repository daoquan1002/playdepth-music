package com.quandot.musicplayer.core.network.lyrics

import com.quandot.musicplayer.core.database.lyrics.CachedLookupResult
import com.quandot.musicplayer.core.database.lyrics.LyricsCacheStore
import com.quandot.musicplayer.core.model.LyricSource
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LyricsPlusDataSourceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var dataSource: LyricsPlusDataSource

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        dataSource = LyricsPlusDataSource(
            versionName = "1.3.1-test",
            mirrors = listOf(server.url("/").toString().trimEnd('/'))
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun fetchLyrics_staticUniformTimings_returnsPlainStaticDocumentWithLyricsPlusCredit() = runBlocking {
        val body = """
            {
              "type": "Static",
              "lyrics": [
                {"time": 0, "duration": 0, "text": "眠い目蓋を抉じ開けてる某日(Someday)"},
                {"time": 0, "duration": 0, "text": "先延ばしの怠惰を合算"},
                {"time": 0, "duration": 0, "text": "時計は正確"}
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val query = LyricsTrackQuery(
            songId = 9001L,
            title = "overdone",
            artist = "Limonène",
            album = "Bitter Sweet Idealism",
            durationMs = 222_606L
        )
        val outcome = dataSource.fetchLyrics(query)
        assertTrue(outcome is LrcLibOutcome.Found)
        val found = outcome as LrcLibOutcome.Found

        assertEquals(CachedLyricFormat.PLAIN, found.format)
        assertFalse(found.document.isSynced)
        assertFalse(found.document.isWordSynced)
        assertEquals(3, found.document.lines.size)
        assertTrue(found.document.lines.all { it.startMs == 0L && it.endMs == 0L })
        assertEquals("LyricsPlus", found.document.metadata?.providerName)
        assertEquals("https://github.com/ibratabian17/LyricsPlus", found.document.metadata?.providerUrl)
        assertFalse(found.rawContent.contains("start_ms:"))

        val cacheDir = tempFolder.newFolder("lp_cache")
        val cacheStore = LyricsCacheStore(cacheDir)
        cacheStore.putFound(query, found.rawContent, found.format, found.document.metadata)

        val key = cacheStore.computeCacheKey(query)
        assertTrue(File(cacheDir, "$key.txt").exists())
        assertFalse(File(cacheDir, "$key.yaml").exists())

        val cachedHit = cacheStore.lookup(query) as? CachedLookupResult.Hit
        assertNotNull(cachedHit)
        assertFalse(cachedHit!!.document.isSynced)
        assertEquals(LyricSource.LOCAL_CACHE, cachedHit.document.source)
        assertEquals("LyricsPlus", cachedHit.document.metadata?.providerName)
        assertEquals("https://github.com/ibratabian17/LyricsPlus", cachedHit.document.metadata?.providerUrl)
    }

    @Test
    fun fetchLyrics_identicalDurationAndSyllabus_fallsBackToStaticWithoutWordSync() = runBlocking {
        val body = """
            {
              "type": "Line",
              "lyrics": [
                {
                  "time": 0,
                  "duration": 222606,
                  "text": "Line one",
                  "syllabus": [
                    {"time": 0, "duration": 222606, "text": "Line "},
                    {"time": 0, "duration": 222606, "text": "one"}
                  ]
                },
                {
                  "time": 0,
                  "duration": 222606,
                  "text": "Line two",
                  "syllabus": [
                    {"time": 0, "duration": 222606, "text": "Line "},
                    {"time": 0, "duration": 222606, "text": "two"}
                  ]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val query = LyricsTrackQuery(9002L, "Static Song", "Artist", durationMs = 222_606L)
        val outcome = dataSource.fetchLyrics(query)
        assertTrue(outcome is LrcLibOutcome.Found)
        val found = outcome as LrcLibOutcome.Found

        assertEquals(CachedLyricFormat.PLAIN, found.format)
        assertFalse(found.document.isSynced)
        assertFalse(found.document.isWordSynced)
        assertEquals("LyricsPlus", found.document.metadata?.providerName)
        assertEquals("https://github.com/ibratabian17/LyricsPlus", found.document.metadata?.providerUrl)
    }

    @Test
    fun fetchLyrics_backgroundSyllables_splitsIntoSeparateBackgroundVocalLineWithoutOverlap() = runBlocking {
        val body = """
            {
              "type": "Word",
              "lyrics": [
                {
                  "time": 10000,
                  "duration": 5000,
                  "text": "Main line (ooh)",
                  "syllabus": [
                    {"time": 10000, "duration": 1000, "text": "Main "},
                    {"time": 11000, "duration": 2000, "text": "line"},
                    {"time": 11500, "duration": 1500, "text": "(ooh)", "isBackground": true}
                  ]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val query = LyricsTrackQuery(9003L, "Duet Song", "Artist", durationMs = 200_000L)
        val outcome = dataSource.fetchLyrics(query)
        assertTrue(outcome is LrcLibOutcome.Found)
        val doc = (outcome as LrcLibOutcome.Found).document

        assertTrue(doc.isWordSynced)
        assertEquals(2, doc.lines.size)
        val main = doc.lines[0]
        assertFalse(main.isBackgroundVocal)
        assertEquals("Main line", main.text)
        assertEquals(2, main.words.size)

        val bg = doc.lines[1]
        assertTrue(bg.isBackgroundVocal)
        assertEquals("(ooh)", bg.text)
        assertEquals(11_500L, bg.startMs)
        assertEquals(13_000L, bg.endMs)
        assertEquals(1, bg.words.size)
    }

    @Test
    fun fetchLyrics_cloudflare1042Error404_returnsTransientErrorInsteadOfNotFound() = runBlocking {
        val cfBody = """{"type":"https://developers.cloudflare.com/support/troubleshooting/http-status-codes/cloudflare-1xxx-errors/","title":"Error 1042: Cloudflare Error","status":404}"""
        server.enqueue(MockResponse().setResponseCode(404).setBody(cfBody))

        val query = LyricsTrackQuery(9004L, "Track", "Artist", durationMs = 200_000L)
        val outcome = dataSource.fetchLyrics(query)
        assertTrue(outcome is LrcLibOutcome.TransientError)
    }

    @Test
    fun fetchLyrics_valid404ThenBrokenMirror_returnsNotFoundInsteadOfTransientError() = runBlocking {
        val brokenServer = MockWebServer()
        brokenServer.start()
        try {
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"not found"}"""))
            brokenServer.enqueue(MockResponse().setResponseCode(502).setBody("Bad Gateway"))

            val multiMirrorDs = LyricsPlusDataSource(
                versionName = "1.3.1-test",
                mirrors = listOf(
                    server.url("/").toString().trimEnd('/'),
                    brokenServer.url("/").toString().trimEnd('/'),
                ),
            )
            val query = LyricsTrackQuery(9005L, "Missing Track", "Artist", durationMs = 180_000L)
            val outcome = multiMirrorDs.fetchLyrics(query)
            assertTrue(outcome is LrcLibOutcome.NotFound)
        } finally {
            brokenServer.shutdown()
        }
    }

    @Test
    fun fetchLyrics_sanitizesDuplicateAndZeroDurationWordTimings() = runBlocking {
        val body = """
            {
              "type": "Word",
              "lyrics": [
                {
                  "time": 1000,
                  "duration": 900,
                  "text": "Hello world",
                  "syllabus": [
                    {"time": 1000, "duration": 0, "text": "Hello "},
                    {"time": 1000, "duration": 0, "text": "world"}
                  ]
                },
                {
                  "time": 5000,
                  "duration": 1000,
                  "text": "Next",
                  "syllabus": [
                    {"time": 5000, "duration": 1000, "text": "Next"}
                  ]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val query = LyricsTrackQuery(9006L, "Sanitize Song", "Artist", durationMs = 180_000L)
        val outcome = dataSource.fetchLyrics(query)
        assertTrue(outcome is LrcLibOutcome.Found)
        val firstLine = (outcome as LrcLibOutcome.Found).document.lines.first()
        assertEquals(2, firstLine.words.size)
        assertTrue(firstLine.words[1].startMs > firstLine.words[0].startMs)
        assertTrue(firstLine.words[0].endMs > firstLine.words[0].startMs)
    }

    @Test
    fun fetchLyrics_deduplicatesSameStartDuplicateBeforeSanitizingWordBounds() = runBlocking {
        val body = """
            {
              "type": "Word",
              "lyrics": [
                {
                  "time": 1000,
                  "duration": 0,
                  "text": "Hello world",
                  "syllabus": [
                    {"time": 1000, "duration": 20, "text": "Hello "},
                    {"time": 1020, "duration": 20, "text": "my "},
                    {"time": 1040, "duration": 20, "text": "world"}
                  ]
                },
                {
                  "time": 1000,
                  "duration": 0,
                  "text": "Hello world",
                  "syllabus": [
                    {"time": 1000, "duration": 20, "text": "Hello "},
                    {"time": 1020, "duration": 20, "text": "my "},
                    {"time": 1040, "duration": 20, "text": "world"}
                  ]
                },
                {
                  "time": 2500,
                  "duration": 1000,
                  "text": "Next line",
                  "syllabus": [
                    {"time": 2500, "duration": 500, "text": "Next "},
                    {"time": 3000, "duration": 500, "text": "line"}
                  ]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val query = LyricsTrackQuery(9007L, "Burst Dedup Song", "Artist", durationMs = 180_000L)
        val outcome = dataSource.fetchLyrics(query)
        assertTrue(outcome is LrcLibOutcome.Found)
        val doc = (outcome as LrcLibOutcome.Found).document
        assertEquals(2, doc.lines.size)
        val firstLine = doc.lines[0]
        assertEquals(1_000L, firstLine.words.first().startMs)
        assertEquals(1_060L, firstLine.words.last().endMs)
        assertEquals(2_500L, doc.lines[1].startMs)
    }
}
