package com.quandot.musicplayer.core.database.lyrics

import com.quandot.musicplayer.core.database.CachedLyricEnhancementRow
import com.quandot.musicplayer.core.model.ByokProviderType
import com.quandot.musicplayer.core.model.EnhancementSource
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.TranslationProviderMode
import com.quandot.musicplayer.core.network.lyrics.ByokAiProvider
import com.quandot.musicplayer.core.network.lyrics.LineEnhancement
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class LyricsEnhancementCoordinatorTest {

    private lateinit var server: MockWebServer

    private class FakeLyricEnhancementStore : LyricEnhancementStore {
        private val rows = HashMap<Pair<String, String>, CachedLyricEnhancementRow>()

        override fun get(sha256: String, targetLang: String): CachedLyricEnhancementRow? =
            rows[sha256 to targetLang]

        override fun upsert(sha256: String, targetLang: String, linesJson: String, sourceType: String) {
            rows[sha256 to targetLang] = CachedLyricEnhancementRow(
                lyricSha256 = sha256,
                targetLang = targetLang,
                linesJson = linesJson,
                sourceType = sourceType,
                updatedAt = 1L,
            )
        }
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun enhance_byokPersistsToStoreAcrossAppRestartAndRetriesOverwriteCache() = runBlocking {
        val store = FakeLyricEnhancementStore()
        val baseUrl = server.url("/v1").toString().trimEnd('/')
        val config = LyricsEnhancementConfig(
            autoTransliterate = false,
            autoTranslate = true,
            targetLanguage = "vi",
            providerMode = TranslationProviderMode.BYOK,
            byokProvider = ByokProviderType.OPENAI_COMPATIBLE,
            byokModel = "gpt-4.1-mini",
            byokBaseUrl = baseUrl,
            hasByokApiKey = true,
        )
        val doc = LyricDocument(
            lines = listOf(
                LyricLine(startMs = 1_000L, endMs = 3_000L, text = "Hello world"),
                LyricLine(startMs = 3_000L, endMs = 5_000L, text = "Good night"),
            ),
            source = LyricSource.LRCLIB_REMOTE,
            isWordSynced = false,
            isInstrumental = false,
        )

        server.enqueue(
            MockResponse().setBody(
                """{"choices":[{"message":{"content":"{\"lines\":[{\"i\":0,\"tl\":\"Xin chào thế giới\"},{\"i\":1,\"tl\":\"Chúc ngủ ngon\"}]}"}}]}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"choices":[{"message":{"content":"{\"lines\":[{\"i\":0,\"tl\":\"Chào thế giới mới\"},{\"i\":1,\"tl\":\"Ngủ thật ngon\"}]}"}}]}""",
            ),
        )

        val providerFactory: (LyricsEnhancementConfig, Boolean) -> ByokAiProvider = { cfg, _ ->
            ByokAiProvider(
                providerType = cfg.byokProvider,
                apiKey = "test-key",
                model = cfg.byokModel,
                baseUrl = cfg.byokBaseUrl,
            )
        }

        // 1. Initial BYOK translation hits network once and persists to store
        val session1 = LyricsEnhancementCoordinator(store, null, null, providerFactory)
        val first = session1.enhance(doc, config, songId = 101L)
        assertEquals(EnhancementSource.BYOK, first.enhancementSource)
        assertEquals("Xin chào thế giới", first.lines[0].translation)
        assertEquals(1, server.requestCount)

        // 2. Fresh coordinator instance (simulating app restart with empty RAM) reads from store with 0 network calls
        val session2 = LyricsEnhancementCoordinator(store, null, null, providerFactory)
        val fromStore = session2.enhance(doc, config, songId = 101L)
        assertEquals(EnhancementSource.BYOK, fromStore.enhancementSource)
        assertEquals("Xin chào thế giới", fromStore.lines[0].translation)
        assertEquals(1, server.requestCount)

        // 3. Explicit AI retry (forceByokUpgrade = true) fetches a new translation and overwrites store
        val retried = session2.enhance(doc, config, songId = 101L, forceByokUpgrade = true)
        assertEquals(EnhancementSource.BYOK, retried.enhancementSource)
        assertEquals("Chào thế giới mới", retried.lines[0].translation)
        assertEquals(2, server.requestCount)

        // 4. Subsequent session reads the updated translation from store with 0 network calls
        val session3 = LyricsEnhancementCoordinator(store, null, null, providerFactory)
        val afterRetryFromStore = session3.enhance(doc, config, songId = 101L)
        assertEquals("Chào thế giới mới", afterRetryFromStore.lines[0].translation)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun applyEnhancements_overwriteExistingReplacesPreviousTranslations() {
        val store = FakeLyricEnhancementStore()
        val coordinator = LyricsEnhancementCoordinator(store, null, null, null)
        val existingDoc = LyricDocument(
            lines = listOf(
                LyricLine(
                    startMs = 0L,
                    endMs = 1_000L,
                    text = "桜",
                    romanization = "Sakura old",
                    translation = "Old free translation",
                ),
            ),
            source = LyricSource.LRCLIB_REMOTE,
            isWordSynced = false,
            isInstrumental = false,
            enhancementSource = EnhancementSource.FREE_API,
        )
        val updated = coordinator.applyEnhancements(
            document = existingDoc,
            enhancements = mapOf(0 to LineEnhancement(tr = "Sakura new", tl = "Hoa anh đào")),
            source = EnhancementSource.BYOK,
            overwriteExisting = true,
        )
        assertEquals(EnhancementSource.BYOK, updated.enhancementSource)
        assertEquals("Sakura new", updated.lines[0].romanization)
        assertEquals("Hoa anh đào", updated.lines[0].translation)
    }

    @Test
    fun onActiveSongChanged_preservesSameSongReopenAndResetsOnTrackChange() {
        val store = FakeLyricEnhancementStore()
        val coordinator = LyricsEnhancementCoordinator(store, null, null, null)

        coordinator.onActiveSongChanged(101L)
        coordinator.setDisplayMode(com.quandot.musicplayer.core.model.LyricsDisplayMode.WITH_TRANSLATION, 101L)
        assertEquals(
            com.quandot.musicplayer.core.model.LyricsDisplayMode.WITH_TRANSLATION,
            coordinator.selectedDisplayMode.value?.mode,
        )

        // Reopening Now Playing on the same song preserves the selected mode
        coordinator.onActiveSongChanged(101L)
        assertEquals(
            com.quandot.musicplayer.core.model.LyricsDisplayMode.WITH_TRANSLATION,
            coordinator.selectedDisplayMode.value?.mode,
        )

        // Switching to a different song clears the manual override
        coordinator.onActiveSongChanged(202L)
        assertEquals(null, coordinator.selectedDisplayMode.value)
    }

    @Test
    fun enhance_deeplFullModeOnJapaneseLyrics_doesNotFailWhenTranslationAlreadyCached() = runBlocking {
        val store = FakeLyricEnhancementStore()
        val coordinator = LyricsEnhancementCoordinator(store, null, null, null)
        val japaneseDoc = LyricDocument(
            lines = listOf(LyricLine(startMs = 0L, endMs = 2_000L, text = "桜舞う夜")),
            source = LyricSource.LRCLIB_REMOTE,
            isWordSynced = false,
            isInstrumental = false,
        )
        val sha = LyricsEnhancementCoordinator.computeLyricsSha256(listOf("桜舞う夜"))
        store.upsert(sha, "vi", """{"0":{"tl":"Đêm hoa anh đào rơi"}}""", EnhancementSource.BYOK.name)

        val deeplConfig = LyricsEnhancementConfig(
            autoTransliterate = true,
            autoTranslate = true,
            targetLanguage = "vi",
            providerMode = TranslationProviderMode.BYOK,
            byokProvider = ByokProviderType.DEEPL,
            hasByokApiKey = true,
        )

        var errorCalled = false
        val result = coordinator.enhance(
            document = japaneseDoc,
            config = deeplConfig,
            songId = 303L,
            onOnlineError = { errorCalled = true },
        )
        assertEquals(false, errorCalled)
        assertEquals("Đêm hoa anh đào rơi", result.lines[0].translation)
    }

    @Test
    fun peekMemoryCache_returnsNullWhenSameSongReloadsDifferentLyricsWithSameLineCount() = runBlocking {
        val store = FakeLyricEnhancementStore()
        val baseUrl = server.url("/v1").toString().trimEnd('/')
        server.enqueue(
            MockResponse().setBody(
                """{"choices":[{"message":{"content":"{\"lines\":[{\"i\":0,\"tl\":\"Dòng cũ\"}]}"}}]}""",
            ),
        )
        val coordinator = LyricsEnhancementCoordinator(store, null, null) { cfg, _ ->
            ByokAiProvider(
                providerType = cfg.byokProvider,
                apiKey = "test-key",
                model = cfg.byokModel,
                baseUrl = cfg.byokBaseUrl,
            )
        }
        val config = LyricsEnhancementConfig(
            autoTranslate = true,
            targetLanguage = "vi",
            providerMode = TranslationProviderMode.BYOK,
            byokProvider = ByokProviderType.OPENAI_COMPATIBLE,
            byokBaseUrl = baseUrl,
            hasByokApiKey = true,
        )
        val docA = LyricDocument(
            lines = listOf(LyricLine(0L, 1_000L, "Old lyric line")),
            source = LyricSource.LRCLIB_REMOTE,
            isWordSynced = false,
            isInstrumental = false,
        )
        val docB = LyricDocument(
            lines = listOf(LyricLine(0L, 1_000L, "New reloaded lyric")),
            source = LyricSource.LRCLIB_REMOTE,
            isWordSynced = false,
            isInstrumental = false,
        )

        coordinator.enhance(docA, config, songId = 404L)
        assertEquals("Dòng cũ", coordinator.peekMemoryCache(404L, config, expectedDocument = docA)?.lines?.get(0)?.translation)
        assertEquals(null, coordinator.peekMemoryCache(404L, config, expectedDocument = docB))
    }
}
