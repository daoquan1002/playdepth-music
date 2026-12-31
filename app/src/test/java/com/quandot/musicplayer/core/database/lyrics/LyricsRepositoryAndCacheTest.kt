package com.quandot.musicplayer.core.database.lyrics

import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.core.model.LyricsProviderType
import com.quandot.musicplayer.core.model.WebDavAccount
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
import com.quandot.musicplayer.core.network.webdav.WebDavClient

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

        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))

        val query = LyricsTrackQuery(99L, "Obscure", "Artist", durationMs = 180_000L)
        assertNull(repo.loadLyrics(query, lrcLibOnlyOptions))
        assertEquals(2, server.requestCount)

        repo.clearMemoryCache()
        assertNull(repo.loadLyrics(query, lrcLibOnlyOptions))
        assertEquals(2, server.requestCount)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":55,"duration":180,"syncedLyrics":"[00:05.00]Newly uploaded"}""")
        )
        val refreshed = repo.loadLyrics(query, lrcLibOnlyOptions, forceRefresh = true)
        assertNotNull(refreshed)
        assertEquals("Newly uploaded", refreshed!!.lines.first().text)
        assertEquals(3, server.requestCount)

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
        assertNull(repo.loadLyrics(query, wifiOptions))
        assertEquals(0, server.requestCount)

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

            assertEquals(0, server.requestCount)
            val req = customServer.takeRequest()
            assertEquals("Bearer test-token", req.getHeader("Authorization"))
            assertEquals("Hello World", req.requestUrl?.queryParameter("title"))
            assertEquals("Some Artist", req.requestUrl?.queryParameter("artist"))
            assertEquals("180", req.requestUrl?.queryParameter("duration"))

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

        assertTrue(File(cacheDir, "$key.txt").exists())
        assertTrue(!File(cacheDir, "$key.yaml").exists())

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

        repo.clearMemoryCache()
        val offlineFallbackDoc = repo.loadLyrics(
            query,
            lrcLibOnlyOptions.copy(autoDownloadOnline = false, preferOnline = true),
        )
        assertNotNull(offlineFallbackDoc)
        assertEquals(LyricSource.SIDECAR_LRC, offlineFallbackDoc?.source)
        assertTrue(sidecarReadCount > 0)
    }

    @Test
    fun loadLyrics_forceRefreshNotFound_fallsBackToSidecarAndEmbeddedEvenWhenPreferOnline() = runBlocking {
        var hasSidecar = true
        val repo = LyricsRepository(
            cacheStore = LyricsCacheStore(cacheDir),
            lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
            sidecarReader = { _, ext ->
                if (hasSidecar && ext == "lrc") "track.lrc" to "[00:01.00]From Sidecar" else null
            },
            embeddedReader = {
                LrcLyricsParser.parseLrcOrPlain("[00:01.00]From Embedded", LyricSource.EMBEDDED, 100_000L)
            },
            sidecarWriter = { _, _, _ -> false },
            networkStatusProvider = { NetworkStatus.WIFI_OR_UNMETERED }
        )

        val query = LyricsTrackQuery(101L, "Local Song", "Artist", "Album", 100_000L)

        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        val sidecarFallback = repo.loadLyrics(query, lrcLibOnlyOptions, forceRefresh = true)
        assertNotNull(sidecarFallback)
        assertEquals(LyricSource.SIDECAR_LRC, sidecarFallback?.source)
        assertEquals("From Sidecar", sidecarFallback?.lines?.first()?.text)

        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        val preferOnlineOptions = lrcLibOnlyOptions.copy(autoDownloadOnline = true, preferOnline = true)
        val sidecarFallbackPreferOnline = repo.loadLyrics(query, preferOnlineOptions, forceRefresh = true)
        assertNotNull(sidecarFallbackPreferOnline)
        assertEquals(LyricSource.SIDECAR_LRC, sidecarFallbackPreferOnline?.source)

        hasSidecar = false
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        val embeddedFallback = repo.loadLyrics(query, preferOnlineOptions, forceRefresh = true)
        assertNotNull(embeddedFallback)
        assertEquals(LyricSource.EMBEDDED, embeddedFallback?.source)
        assertEquals("From Embedded", embeddedFallback?.lines?.first()?.text)
    }

    @Test
    fun loadLyrics_forceRefreshOffline_fallsBackToLocalLyrics() = runBlocking {
        val repo = LyricsRepository(
            cacheStore = LyricsCacheStore(cacheDir),
            lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
            sidecarReader = { _, _ -> null },
            embeddedReader = {
                LrcLyricsParser.parseLrcOrPlain("[00:01.00]From Embedded", LyricSource.EMBEDDED, 100_000L)
            },
            sidecarWriter = { _, _, _ -> false },
            networkStatusProvider = { NetworkStatus.NONE }
        )

        val query = LyricsTrackQuery(102L, "Offline Song", "Artist", "Album", 100_000L)
        val preferOnlineOptions = lrcLibOnlyOptions.copy(autoDownloadOnline = true, preferOnline = true)
        val doc = repo.loadLyrics(query, preferOnlineOptions, forceRefresh = true)
        assertNotNull(doc)
        assertEquals(LyricSource.EMBEDDED, doc?.source)
        assertEquals("From Embedded", doc?.lines?.first()?.text)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun loadLyrics_forceRefreshTransientError_fallsBackToLocalLyrics() = runBlocking {
        val repo = LyricsRepository(
            cacheStore = LyricsCacheStore(cacheDir),
            lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
            sidecarReader = { _, _ -> null },
            embeddedReader = {
                LrcLyricsParser.parseLrcOrPlain("[00:01.00]From Embedded", LyricSource.EMBEDDED, 100_000L)
            },
            sidecarWriter = { _, _, _ -> false },
            networkStatusProvider = { NetworkStatus.WIFI_OR_UNMETERED }
        )

        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))

        val query = LyricsTrackQuery(103L, "Server Error Song", "Artist", "Album", 100_000L)
        val preferOnlineOptions = lrcLibOnlyOptions.copy(autoDownloadOnline = true, preferOnline = true)
        val doc = repo.loadLyrics(query, preferOnlineOptions, forceRefresh = true)
        assertNotNull(doc)
        assertEquals(LyricSource.EMBEDDED, doc?.source)
        assertEquals("From Embedded", doc?.lines?.first()?.text)
    }

    @Test
    fun loadLyrics_preferOnlineNotFoundAndNegativeCache_fallsBackToLocalLyrics() = runBlocking {
        val repo = LyricsRepository(
            cacheStore = LyricsCacheStore(cacheDir),
            lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
            sidecarReader = { _, _ -> null },
            embeddedReader = {
                LrcLyricsParser.parseLrcOrPlain("[00:01.00]From Embedded", LyricSource.EMBEDDED, 100_000L)
            },
            sidecarWriter = { _, _, _ -> false },
            networkStatusProvider = { NetworkStatus.WIFI_OR_UNMETERED }
        )

        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))

        val query = LyricsTrackQuery(104L, "Prefer Online Miss", "Artist", "Album", 100_000L)
        val preferOnlineOptions = lrcLibOnlyOptions.copy(autoDownloadOnline = true, preferOnline = true)

        val firstLoad = repo.loadLyrics(query, preferOnlineOptions)
        assertNotNull(firstLoad)
        assertEquals(LyricSource.EMBEDDED, firstLoad?.source)
        val requestsAfterFirst = server.requestCount
        assertTrue(requestsAfterFirst > 0)

        repo.clearMemoryCache()
        val secondLoad = repo.loadLyrics(query, preferOnlineOptions)
        assertNotNull(secondLoad)
        assertEquals(LyricSource.EMBEDDED, secondLoad?.source)
        assertEquals(requestsAfterFirst, server.requestCount)
    }

    @Test
    fun lyricsPlus_customBaseUrl_queriesConfiguredMirrorOnly() = runBlocking {
        val customLpServer = MockWebServer()
        customLpServer.start()
        try {
            customLpServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                          "type": "Line",
                          "lyrics": [
                            {"time": 1000, "duration": 2000, "text": "From Custom LyricsPlus"}
                          ]
                        }
                        """.trimIndent(),
                    ),
            )
            val customLpProvider = LyricsProviderConfig(
                id = "custom_lp",
                name = "Custom LyricsPlus",
                type = LyricsProviderType.LYRICSPLUS,
                baseUrl = customLpServer.url("/").toString().trimEnd('/'),
                enabled = true,
                isDefault = false,
            )
            val repo = LyricsRepository(
                cacheStore = LyricsCacheStore(cacheDir),
                lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
                sidecarReader = { _, _ -> null },
                embeddedReader = { null },
                sidecarWriter = { _, _, _ -> false },
                networkStatusProvider = { NetworkStatus.WIFI_OR_UNMETERED },
            )
            val query = LyricsTrackQuery(105L, "Mirror Song", "Artist", durationMs = 120_000L)
            val doc = repo.loadLyrics(query, LyricsFetchOptions(providers = listOf(customLpProvider)))
            assertNotNull(doc)
            assertEquals("From Custom LyricsPlus", doc?.lines?.first()?.text)
            assertEquals(1, customLpServer.requestCount)
            assertEquals(0, server.requestCount)
        } finally {
            customLpServer.shutdown()
        }
    }

    @Test
    fun importLocalLyrics_pinsTtmlYamlAndYmlAcrossCacheClearAndPreferOnline() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":200,"duration":180,"syncedLyrics":"[00:01.00]From Remote"}"""),
        )
        val repo = LyricsRepository(
            cacheStore = LyricsCacheStore(cacheDir),
            lrcLibDataSource = LrcLibDataSource(baseUrl = server.url("/")),
            sidecarReader = { _, _ -> null },
            embeddedReader = { null },
            sidecarWriter = { _, _, _ -> false },
            networkStatusProvider = { NetworkStatus.WIFI_OR_UNMETERED },
        )
        val query = LyricsTrackQuery(
            songId = 200L,
            title = "Imported Song",
            artist = "Artist",
            album = "Album",
            durationMs = 180_000L,
        )
        val ttml = """<tt><body><div><p begin="1.0s" end="4.0s">Imported TTML Line</p></div></body></tt>"""
        val imported = repo.importLocalLyrics(query, ttml, "custom_track.ttml")
        assertNotNull(imported)
        assertEquals(LyricSource.SIDECAR_TTML, imported!!.source)

        repo.clearMemoryCache()
        val preferOnline = lrcLibOnlyOptions.copy(autoDownloadOnline = true, preferOnline = true)
        val reloaded = repo.loadLyrics(query, preferOnline)
        assertNotNull(reloaded)
        assertEquals("Imported TTML Line", reloaded!!.lines.first().text)
        assertEquals(0, server.requestCount)

        val yml = "version: \"1.0\"\nlines:\n  - text: \"Imported YML Line\"\n    start_ms: 2000\n    end_ms: 5000"
        val importedYml = repo.importLocalLyrics(query, yml, "track.yml")
        assertNotNull(importedYml)
        assertEquals(LyricSource.SIDECAR_YAML, importedYml!!.source)
        repo.clearMemoryCache()
        val reloadedYml = repo.loadLyrics(query, preferOnline)
        assertEquals("Imported YML Line", reloadedYml?.lines?.first()?.text)
    }

    @Test
    fun findWebDavSidecar_discoversLyricsInParentAndSubfolderByPriority() = runBlocking {
        val davServer = MockWebServer()
        davServer.start()
        try {
            val propfindXml = """
                <?xml version="1.0" encoding="utf-8"?>
                <D:multistatus xmlns:D="DAV:">
                  <D:response>
                    <D:href>/Music/Album/</D:href>
                    <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/Music/Album/01.%20Track.flac</D:href>
                    <D:propstat><D:prop><D:resourcetype/><D:getcontentlength>1024</D:getcontentlength></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/Music/Album/01.%20Track.lrc</D:href>
                    <D:propstat><D:prop><D:resourcetype/><D:getcontentlength>100</D:getcontentlength></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>
                  </D:response>
                  <D:response>
                    <D:href>/Music/Album/01.%20Track.ttml</D:href>
                    <D:propstat><D:prop><D:resourcetype/><D:getcontentlength>150</D:getcontentlength></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>
                  </D:response>
                </D:multistatus>
            """.trimIndent()
            davServer.enqueue(MockResponse().setResponseCode(207).setBody(propfindXml))
            davServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""<tt><body><div><p begin="1.0s" end="3.0s">WebDAV TTML</p></div></body></tt>"""),
            )

            val account = WebDavAccount(
                id = "dav1",
                alias = "NAS",
                serverUrl = davServer.url("/").toString().trimEnd('/'),
                basePath = "/Music",
                username = "alice",
            )
            val client = WebDavClient()
            val query = LyricsTrackQuery(
                songId = 301L,
                title = "Track",
                artist = "Artist",
                durationMs = 120_000L,
                path = "webdav://dav1/Music/Album/01. Track.flac",
                contentUriString = "webdav://dav1/Music/Album/01.%20Track.flac",
            )
            val hit = findWebDavSidecar(
                account = account,
                password = "secret",
                remotePath = "/Music/Album/01. Track.flac",
                query = query,
                extensions = SIDECAR_ALL_EXTENSIONS,
                webDavClient = client,
            )
            assertNotNull(hit)
            assertEquals("ttml", hit!!.first)
            assertEquals("01. Track.ttml", hit.second.first)
            assertTrue(hit.second.second.contains("WebDAV TTML"))
        } finally {
            davServer.shutdown()
        }
    }
}
