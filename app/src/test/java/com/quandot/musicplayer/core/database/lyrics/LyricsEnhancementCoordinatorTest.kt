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

        val session1 = LyricsEnhancementCoordinator(store, null, null, providerFactory)
        val first = session1.enhance(doc, config, songId = 101L)
        assertEquals(EnhancementSource.BYOK, first.enhancementSource)
        assertEquals("Xin chào thế giới", first.lines[0].translation)
        assertEquals(1, server.requestCount)

        val session2 = LyricsEnhancementCoordinator(store, null, null, providerFactory)
        val fromStore = session2.enhance(doc, config, songId = 101L)
        assertEquals(EnhancementSource.BYOK, fromStore.enhancementSource)
        assertEquals("Xin chào thế giới", fromStore.lines[0].translation)
        assertEquals(1, server.requestCount)

        val retried = session2.enhance(doc, config, songId = 101L, forceByokUpgrade = true)
        assertEquals(EnhancementSource.BYOK, retried.enhancementSource)
        assertEquals("Chào thế giới mới", retried.lines[0].translation)
        assertEquals(2, server.requestCount)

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

        coordinator.onActiveSongChanged(101L)
        assertEquals(
            com.quandot.musicplayer.core.model.LyricsDisplayMode.WITH_TRANSLATION,
            coordinator.selectedDisplayMode.value?.mode,
        )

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

    @Test
    fun enhance_transliterateOnlyOnNonDeepL_prefetchesBothTrAndTlInSingleRequest() = runBlocking {
        val store = FakeLyricEnhancementStore()
        val baseUrl = server.url("/v1").toString().trimEnd('/')
        server.enqueue(
            MockResponse().setBody(
                """{"choices":[{"message":{"content":"{\"lines\":[{\"i\":0,\"tr\":\"Sakura mau yoru\",\"tl\":\"Đêm hoa anh đào rơi\"}]}"}}]}""",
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
        val trOnlyConfig = LyricsEnhancementConfig(
            autoTransliterate = true,
            autoTranslate = false,
            targetLanguage = "vi",
            providerMode = TranslationProviderMode.BYOK,
            byokProvider = ByokProviderType.OPENAI_COMPATIBLE,
            byokBaseUrl = baseUrl,
            hasByokApiKey = true,
        )
        val japaneseDoc = LyricDocument(
            lines = listOf(LyricLine(0L, 2_000L, "桜舞う夜")),
            source = LyricSource.LRCLIB_REMOTE,
            isWordSynced = false,
            isInstrumental = false,
        )

        val first = coordinator.enhance(japaneseDoc, trOnlyConfig, songId = 505L)
        assertEquals(1, server.requestCount)
        assertEquals("Sakura mau yoru", first.lines[0].romanization)
        assertEquals("Đêm hoa anh đào rơi", first.lines[0].translation)

        val tlOnlyConfig = trOnlyConfig.copy(autoTransliterate = false, autoTranslate = true)
        val second = coordinator.enhance(japaneseDoc, tlOnlyConfig, songId = 505L)
        assertEquals(1, server.requestCount)
        assertEquals("Sakura mau yoru", second.lines[0].romanization)
        assertEquals("Đêm hoa anh đào rơi", second.lines[0].translation)
    }

    @Test
    fun applyEnhancements_dropsCachedLatinRomanizationInJapaneseLyrics() {
        val store = FakeLyricEnhancementStore()
        val coordinator = LyricsEnhancementCoordinator(store, null, null, null)
        val doc = LyricDocument(
            lines = listOf(
                LyricLine(0L, 1_000L, "桜が舞う"),
                LyricLine(1_000L, 2_000L, "I love you"),
            ),
            source = LyricSource.LRCLIB_REMOTE,
            isWordSynced = false,
            isInstrumental = false,
        )

        val merged = coordinator.applyEnhancements(
            document = doc,
            enhancements = mapOf(
                0 to LineEnhancement(tr = "Sakura ga mau", tl = "Hoa anh đào rơi"),
                1 to LineEnhancement(tr = "I love you", tl = "Anh yêu em"),
            ),
            source = EnhancementSource.FREE_API,
        )

        assertEquals("Sakura ga mau", merged.lines[0].romanization)
        assertEquals("Hoa anh đào rơi", merged.lines[0].translation)
        assertEquals(null, merged.lines[1].romanization)
        assertEquals("Anh yêu em", merged.lines[1].translation)
    }
}
