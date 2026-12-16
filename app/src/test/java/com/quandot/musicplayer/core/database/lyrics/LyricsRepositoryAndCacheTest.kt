package com.quandot.musicplayer.core.database.lyrics

import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.core.model.LyricsProviderType
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.quandot.musicplayer.core.network.lyrics.CachedLyricFormat
import com.quandot.musicplayer.core.network.lyrics.LrcLibDataSource
import com.quandot.musicplayer.core.network.lyrics.LyricsTrackQuery

class LyricsRepositoryAndCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var cacheDir: File
    private val lrcLibOnlyOptions = LyricsFetchOptions(
        providers = listOf(LyricsProviderConfig.defaultLrcLib())
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cacheDir = tempFolder.newFolder("lyrics_cache")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun loadLyrics_prioritizesTtmlOverYamlOverLrcOverEmbeddedOverCacheOverRemote() = runBlocking {
        val sidecars = mutableMapOf(
            "ttml" to """<tt><body><div><p begin="1s" end="2s">From TTML</p></div></body></tt>""",
            "lyricsfile.yaml" to "version: \"1.0\"\nlines:\n  - text: \"From Lyricsfile\"\n    start_ms: 1000\n    end_ms: 2000",
            "yaml" to "version: \"1.0\"\nlines:\n  - text: \"From YAML\"\n    start_ms: 1000\n    end_ms: 2000",
            "lrc" to "[00:01.00]From LRC"
        )
        var embeddedAvailable = true
        var networkState = NetworkStatus.WIFI_OR_UNMETERED

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":1,"duration":100,"syncedLyrics":"[00:01.00]From LRCLIB"}""")
        )

        val repo = LyricsRepository(
            cacheStore = LyricsCacheStore(cacheDir),
            lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
            sidecarReader = { _, ext -> sidecars[ext]?.let { "track.$ext" to it } },
            embeddedReader = {
                if (embeddedAvailable) {
                    LrcLyricsParser.parseLrcOrPlain("[00:01.00]From Embedded", LyricSource.EMBEDDED, 10_000L)
                } else null
            },
            sidecarWriter = { _, _, _ -> false },
            networkStatusProvider = { networkState }
        )

        val q1 = LyricsTrackQuery(1L, "Title", "Artist", "Album", 100_000L)
        assertEquals(LyricSource.SIDECAR_TTML, repo.loadLyrics(q1, lrcLibOnlyOptions)?.source)

        sidecars.remove("ttml")
        repo.clearMemoryCache()
        assertEquals("From Lyricsfile", repo.loadLyrics(q1, lrcLibOnlyOptions)?.lines?.first()?.text)
        assertEquals(LyricSource.SIDECAR_YAML, repo.loadLyrics(q1, lrcLibOnlyOptions)?.source)

        sidecars.remove("lyricsfile.yaml")
        repo.clearMemoryCache()
        assertEquals("From YAML", repo.loadLyrics(q1, lrcLibOnlyOptions)?.lines?.first()?.text)

        sidecars.remove("yaml")
        repo.clearMemoryCache()
        assertEquals(LyricSource.SIDECAR_LRC, repo.loadLyrics(q1, lrcLibOnlyOptions)?.source)

        sidecars.remove("lrc")
        repo.clearMemoryCache()
        assertEquals(LyricSource.EMBEDDED, repo.loadLyrics(q1, lrcLibOnlyOptions)?.source)

        embeddedAvailable = false
        repo.clearMemoryCache()
        assertEquals(LyricSource.LRCLIB_REMOTE, repo.loadLyrics(q1, lrcLibOnlyOptions)?.source)
        assertEquals(1, server.requestCount)

        // Now offline: must resolve from LOCAL_CACHE without hitting network
        networkState = NetworkStatus.NONE
        repo.clearMemoryCache()
        val cachedDoc = repo.loadLyrics(q1, lrcLibOnlyOptions)
        assertNotNull(cachedDoc)
        assertEquals(LyricSource.LOCAL_CACHE, cachedDoc!!.source)
        assertEquals("From LRCLIB", cachedDoc.lines.first().text)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun negativeCache_suppressesRepeatApiCallsWithinTtlAndRespectsForceRefresh() = runBlocking {
        var nowMs = 1_000_000L
        val cacheStore = LyricsCacheStore(cacheDir, clockMs = { nowMs })
        val repo = LyricsRepository(
            cacheStore = cacheStore,
            lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
            sidecarReader = { _, _ -> null },
            embeddedReader = { null },
            sidecarWriter = { _, _, _ -> false },
            networkStatusProvider = { NetworkStatus.WIFI_OR_UNMETERED }
        )

        // /api/get 404 + /api/search empty -> NotFound (negative cached)
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))

        val query = LyricsTrackQuery(99L, "Obscure", "Artist", durationMs = 180_000L)
        assertNull(repo.loadLyrics(query, lrcLibOnlyOptions))
        assertEquals(2, server.requestCount)

        // Subsequent call within 14 days must hit negative cache -> 0 new requests
        repo.clearMemoryCache()
        assertNull(repo.loadLyrics(query, lrcLibOnlyOptions))
        assertEquals(2, server.requestCount)

        // Manual forceRefresh bypasses negative cache and succeeds when lyrics become available
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":55,"duration":180,"syncedLyrics":"[00:05.00]Newly uploaded"}""")
        )
        val refreshed = repo.loadLyrics(query, lrcLibOnlyOptions, forceRefresh = true)
        assertNotNull(refreshed)
        assertEquals("Newly uploaded", refreshed!!.lines.first().text)
        assertEquals(3, server.requestCount)

        // Test TTL expiry after 15 days on a second track
        val query2 = LyricsTrackQuery(100L, "Missing", "Artist", durationMs = 150_000L)
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        assertNull(repo.loadLyrics(query2, lrcLibOnlyOptions))
        val countAfterFirstMiss = server.requestCount

        nowMs += 15L * 24L * 60L * 60L * 1000L
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":56,"duration":150,"syncedLyrics":"[00:01.00]After TTL"}""")
        )
        val afterTtl = repo.loadLyrics(query2, lrcLibOnlyOptions)
        assertNotNull(afterTtl)
        assertTrue(server.requestCount > countAfterFirstMiss)
    }

    @Test
    fun wifiOnlyAndSidecarExportBehavior() = runBlocking {
        var exportedExt: CachedLyricFormat? = null
        var networkState = NetworkStatus.METERED_OR_CELLULAR
        val repo = LyricsRepository(
            cacheStore = LyricsCacheStore(cacheDir),
            lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
            sidecarReader = { _, _ -> null },
            embeddedReader = { null },
            sidecarWriter = { _, _, format ->
                exportedExt = format
                true
            },
            networkStatusProvider = { networkState }
        )

        val query = LyricsTrackQuery(77L, "Cellular Song", "Artist", durationMs = 200_000L)
        val wifiOptions = LyricsFetchOptions(
            autoDownloadOnline = true,
            wifiOnly = true,
            saveSidecar = true,
            providers = listOf(LyricsProviderConfig.defaultLrcLib())
        )
        // Cellular + wifiOnly=true -> must NOT call LRCLIB
        assertNull(repo.loadLyrics(query, wifiOptions))
        assertEquals(0, server.requestCount)

        // Switch to Wi-Fi -> downloads, caches, and exports sidecar
        networkState = NetworkStatus.WIFI_OR_UNMETERED
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":77,"duration":200,"syncedLyrics":"[00:02.00]WiFi lyrics"}""")
        )
        val loaded = repo.loadLyrics(query, wifiOptions)
        assertNotNull(loaded)
        assertEquals(CachedLyricFormat.LRC, exportedExt)
        assertTrue(repo.getDiskCacheSizeBytes() > 0L)

        repo.clearAllCache()
        assertEquals(0L, repo.getDiskCacheSizeBytes())
    }

    @Test
    fun multiProvider_fallsBackFromDisabledDefaultToCustomHttpAndRespectsPriorityOrder() = runBlocking {
        val customServer = MockWebServer()
        customServer.start()
        try {
            // Custom HTTP provider returns TTML XML and checks Authorization header
            val ttmlBody = """
                <tt xmlns="http://www.w3.org/ns/ttml">
                  <body><div><p begin="2.0s" end="5.0s"><span begin="2.0s" end="3.5s">Custom </span><span begin="3.5s" end="5.0s">TTML</span></p></div></body>
                </tt>
            """.trimIndent()
            customServer.enqueue(MockResponse().setResponseCode(200).setBody(ttmlBody))

            val customProvider = LyricsProviderConfig(
                id = "custom_1",
                name = "My TTML API",
                type = LyricsProviderType.CUSTOM_HTTP,
                baseUrl = customServer.url("/lyrics?title={title}&artist={artist}&duration={duration}").toString(),
                enabled = true,
                isDefault = false,
                authHeader = "Bearer test-token"
            )
            val disabledDefault = LyricsProviderConfig.defaultLrcLib(enabled = false)

            val repo = LyricsRepository(
                cacheStore = LyricsCacheStore(cacheDir),
                lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
                sidecarReader = { _, _ -> null },
                embeddedReader = { null },
                sidecarWriter = { _, _, _ -> false },
                networkStatusProvider = { NetworkStatus.WIFI_OR_UNMETERED }
            )

            val query = LyricsTrackQuery(88L, "Hello World", "Some Artist", durationMs = 180_000L)
            val options = LyricsFetchOptions(
                autoDownloadOnline = true,
                wifiOnly = false,
                saveSidecar = false,
                providers = listOf(disabledDefault, customProvider)
            )

            val doc = repo.loadLyrics(query, options)
            assertNotNull(doc)
            assertEquals(LyricSource.LRCLIB_REMOTE, doc!!.source)
            assertTrue(doc.isWordSynced)
            assertEquals("Custom TTML", doc.lines.first().text)

            // Default LRCLIB was disabled -> 0 requests to default server
            assertEquals(0, server.requestCount)
            val req = customServer.takeRequest()
            assertEquals("Bearer test-token", req.getHeader("Authorization"))
            assertEquals("Hello World", req.requestUrl?.queryParameter("title"))
            assertEquals("Some Artist", req.requestUrl?.queryParameter("artist"))
            assertEquals("180", req.requestUrl?.queryParameter("duration"))

            // Subsequent offline load resolves cached TTML from LOCAL_CACHE
            repo.clearMemoryCache()
            val offlineRepo = LyricsRepository(
                cacheStore = LyricsCacheStore(cacheDir),
                lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
                sidecarReader = { _, _ -> null },
                embeddedReader = { null },
                sidecarWriter = { _, _, _ -> false },
                networkStatusProvider = { NetworkStatus.NONE }
            )
            val cached = offlineRepo.loadLyrics(query, options)
            assertNotNull(cached)
            assertEquals(LyricSource.LOCAL_CACHE, cached!!.source)
            assertTrue(cached.isWordSynced)
            assertEquals("Custom TTML", cached.lines.first().text)
        } finally {
            customServer.shutdown()
        }
    }

    @Test
    fun cacheStore_convertsUniformTimedYamlToStaticTxtAndPreservesLyricsPlusCredit() {
        val store = LyricsCacheStore(cacheDir)
        val query = LyricsTrackQuery(501L, "overdone", "Limonène", "Bitter Sweet Idealism", 222_606L)
        val exampleStaticYaml = """
            version: "1.0"
            metadata:
              title: "overdone"
              artist: "Limonène"
              album: "Bitter Sweet Idealism"
              provider_name: "LyricsPlus"
              provider_url: "https://github.com/ibratabian17/LyricsPlus"
            lines:
              - text: "眠い目蓋を抉じ開けてる某日(Someday)"
                start_ms: 0
                end_ms: 222606
              - text: "先延ばしの怠惰を合算"
                start_ms: 0
                end_ms: 222606
              - text: "長い時間温めた割に短く甘くて大袈裟な文字をいま背中に隠し持ってる"
                start_ms: 0
                end_ms: 222606
        """.trimIndent()

        store.putFound(query, exampleStaticYaml, CachedLyricFormat.YAML)

        val key = store.computeCacheKey(query)
        val txtFile = File(cacheDir, "$key.txt")
        val yamlFile = File(cacheDir, "$key.yaml")
        assertTrue(txtFile.exists())
        assertTrue(!yamlFile.exists())
        val storedText = txtFile.readText(Charsets.UTF_8)
        assertTrue(!storedText.contains("start_ms:"))
        assertTrue(storedText.contains("眠い目蓋を抉じ開けてる某日(Someday)"))

        val hit = store.lookup(query) as? CachedLookupResult.Hit
        assertNotNull(hit)
        val doc = hit!!.document
        assertTrue(!doc.isSynced)
        assertTrue(!doc.isWordSynced)
        assertEquals(3, doc.lines.size)
        assertTrue(doc.lines.all { it.startMs == 0L && it.endMs == 0L })
        assertEquals("LyricsPlus", doc.metadata?.providerName)
        assertEquals("https://github.com/ibratabian17/LyricsPlus", doc.metadata?.providerUrl)
        assertEquals("overdone", doc.metadata?.title)
    }

    @Test
    fun cacheStore_migratesLegacyUniformTimedYamlOnLookupAndPreservesLyricsPlusCredit() {
        val store = LyricsCacheStore(cacheDir)
        val query = LyricsTrackQuery(502L, "overdone", "Limonène", "Bitter Sweet Idealism", 222_606L)
        val key = store.computeCacheKey(query)
        val legacyYaml = """
            version: "1.0"
            metadata:
              title: "overdone"
              artist: "Limonène"
              album: "Bitter Sweet Idealism"
              provider_name: "LyricsPlus"
              provider_url: "https://github.com/ibratabian17/LyricsPlus"
            lines:
              - text: "Line A"
                start_ms: 0
                end_ms: 222606
              - text: "Line B"
                start_ms: 0
                end_ms: 222606
        """.trimIndent()

        File(cacheDir, "$key.yaml").writeText(legacyYaml, Charsets.UTF_8)
        File(cacheDir, "lyrics_cache_index.json").writeText(
            """{"entries":{"$key":{"key":"$key","status":"FOUND","format":"YAML","fileName":"$key.yaml","fetchedAtMs":1000}}}""",
            Charsets.UTF_8
        )

        val firstHit = store.lookup(query) as? CachedLookupResult.Hit
        assertNotNull(firstHit)
        assertTrue(!firstHit!!.document.isSynced)
        assertEquals("LyricsPlus", firstHit.document.metadata?.providerName)
        assertEquals("https://github.com/ibratabian17/LyricsPlus", firstHit.document.metadata?.providerUrl)

        // Legacy .yaml file should be migrated on disk to .txt
        assertTrue(File(cacheDir, "$key.txt").exists())
        assertTrue(!File(cacheDir, "$key.yaml").exists())

        // Re-opening fresh store after migration must still expose LyricsPlus credit
        val reopenedStore = LyricsCacheStore(cacheDir)
        val secondHit = reopenedStore.lookup(query) as? CachedLookupResult.Hit
        assertNotNull(secondHit)
        assertTrue(!secondHit!!.document.isSynced)
        assertEquals("LyricsPlus", secondHit.document.metadata?.providerName)
        assertEquals("https://github.com/ibratabian17/LyricsPlus", secondHit.document.metadata?.providerUrl)
    }

    @Test
    fun cacheStore_staticYamlWithTranslations_stripsTimingsAndKeepsCredit() {
        val store = LyricsCacheStore(cacheDir)
        val query = LyricsTrackQuery(503L, "Bilingual Static", "Artist", durationMs = 180_000L)
        val yaml = """
            version: "1.0"
            metadata:
              provider_name: "LyricsPlus"
              provider_url: "https://github.com/ibratabian17/LyricsPlus"
            lines:
              - text: "Original 1"
                start_ms: 0
                end_ms: 180000
                translation: "Translated 1"
              - text: "Original 2"
                start_ms: 0
                end_ms: 180000
                translation: "Translated 2"
        """.trimIndent()

        store.putFound(query, yaml, CachedLyricFormat.YAML)

        val key = store.computeCacheKey(query)
        val yamlFile = File(cacheDir, "$key.yaml")
        assertTrue(yamlFile.exists())
        val content = yamlFile.readText(Charsets.UTF_8)
        assertTrue(!content.contains("start_ms:"))
        assertTrue(!content.contains("end_ms:"))
        assertTrue(content.contains("translation: \"Translated 1\""))

        val hit = store.lookup(query) as? CachedLookupResult.Hit
        assertNotNull(hit)
        assertTrue(!hit!!.document.isSynced)
        assertEquals("Translated 1", hit.document.lines[0].translation)
        assertEquals("LyricsPlus", hit.document.metadata?.providerName)
    }

    @Test
    fun loadLyrics_preferOnline_ignoresAllLocalSidecarsAndEmbeddedLyrics() = runBlocking {
        var sidecarReadCount = 0
        var embeddedReadCount = 0
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":99,"duration":100,"syncedLyrics":"[00:01.00]From Online LRCLIB"}""")
        )

        val repo = LyricsRepository(
            cacheStore = LyricsCacheStore(cacheDir),
            lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
            sidecarReader = { _, ext ->
                sidecarReadCount++
                if (ext == "lrc") "track.lrc" to "[00:01.00]From Local LRC" else null
            },
            embeddedReader = {
                embeddedReadCount++
                LrcLyricsParser.parseLrcOrPlain("[00:01.00]From Embedded", LyricSource.EMBEDDED, 100_000L)
            },
            sidecarWriter = { _, _, _ -> false },
            networkStatusProvider = { NetworkStatus.WIFI_OR_UNMETERED }
        )

        val query = LyricsTrackQuery(99L, "Song", "Artist", "Album", 100_000L)
        val preferOnlineOptions = lrcLibOnlyOptions.copy(autoDownloadOnline = true, preferOnline = true)

        val onlineDoc = repo.loadLyrics(query, preferOnlineOptions)
        assertNotNull(onlineDoc)
        assertEquals(LyricSource.LRCLIB_REMOTE, onlineDoc?.source)
        assertEquals("From Online LRCLIB", onlineDoc?.lines?.first()?.text)
        assertEquals(0, sidecarReadCount)
        assertEquals(0, embeddedReadCount)

        // When autoDownloadOnline is false, preferOnline must not bypass local lyrics
        repo.clearMemoryCache()
        val offlineFallbackDoc = repo.loadLyrics(
            query,
            lrcLibOnlyOptions.copy(autoDownloadOnline = false, preferOnline = true),
        )
        assertNotNull(offlineFallbackDoc)
        assertEquals(LyricSource.SIDECAR_LRC, offlineFallbackDoc?.source)
        assertTrue(sidecarReadCount > 0)
    }
}
