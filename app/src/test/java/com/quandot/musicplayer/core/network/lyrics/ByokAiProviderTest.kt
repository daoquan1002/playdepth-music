package com.quandot.musicplayer.core.network.lyrics

import com.quandot.musicplayer.core.database.lyrics.DetectedScript
import com.quandot.musicplayer.core.database.lyrics.ScriptAnalysisResult
import com.quandot.musicplayer.core.model.ByokProviderType
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ByokAiProviderTest {

    private val jpAnalysis = ScriptAnalysisResult(
        primaryScript = DetectedScript.JAPANESE_MIXED,
        supportsOfflineIcu = false,
        requiresOnlineTransliteration = true,
        skipEnhancement = false,
    )

    @Test
    fun parseLlmJsonEnvelope_handlesMarkdownCodeFenceAndNullFields() {
        val fenced = """
            ```json
            {
              "lines": [
                {"i": 0, "tr": "Yoru ni kakeru", "tl": "Chạy vào màn đêm"},
                {"i": 2, "tr": null, "tl": "Mãi bên nhau"}
              ]
            }
            ```
        """.trimIndent()

        val provider = ByokAiProvider(ByokProviderType.OPENAI_COMPATIBLE, apiKey = "test-key")
        val parsed = provider.parseLlmJsonEnvelope(
            rawContent = fenced,
            includeTransliteration = true,
            includeTranslation = true,
        )

        assertEquals(2, parsed.size)
        assertEquals("Yoru ni kakeru", parsed[0]?.tr)
        assertEquals("Chạy vào màn đêm", parsed[0]?.tl)
        assertNull(parsed[2]?.tr)
        assertEquals("Mãi bên nhau", parsed[2]?.tl)
    }

    @Test
    fun geminiProvider_sendsSingleBatchedRequestAndParsesStructuredJson() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "candidates": [
                        {
                          "content": {
                            "parts": [
                              {
                                "text": "{\"lines\":[{\"i\":0,\"tr\":\"Sakura mau\",\"tl\":\"Hoa anh đào bay\"}]}"
                              }
                            ]
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            assertEquals("", ByokProviderType.GEMINI.defaultModel)
            val provider = ByokAiProvider(
                providerType = ByokProviderType.GEMINI,
                apiKey = "fake-gemini-key",
                model = "gemini-2.5-flash",
                baseUrl = server.url("").toString().trimEnd('/'),
            )
            val result = provider.enhance(
                EnhancementRequest(
                    lines = listOf("桜舞う"),
                    targetLang = "vi",
                    needTransliteration = true,
                    needTranslation = true,
                    scriptAnalysis = jpAnalysis,
                )
            )
            assertTrue(result.isSuccess)
            assertEquals(1, server.requestCount)
            val recorded = server.takeRequest()
            assertNull(recorded.requestUrl?.queryParameter("key"))
            assertEquals("fake-gemini-key", recorded.getHeader("x-goog-api-key"))
            val map = result.getOrThrow()
            assertEquals("Sakura mau", map[0]?.tr)
            assertEquals("Hoa anh đào bay", map[0]?.tl)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deepLProvider_mapsTranslationsByOriginalLineIndex() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "translations": [
                        {"text": "Chào buổi sáng"},
                        {"text": "Chúc ngủ ngon"}
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val provider = ByokAiProvider(
                providerType = ByokProviderType.DEEPL,
                apiKey = "fake-deepl:fx",
                baseUrl = server.url("").toString().trimEnd('/'),
            )
            val result = provider.enhance(
                EnhancementRequest(
                    lines = listOf("Good morning", "", "Good night"),
                    targetLang = "vi",
                    needTransliteration = false,
                    needTranslation = true,
                    scriptAnalysis = jpAnalysis,
                )
            )
            assertTrue(result.isSuccess)
            assertEquals(1, server.requestCount)
            val map = result.getOrThrow()
            assertEquals("Chào buổi sáng", map[0]?.tl)
            assertNull(map[1])
            assertEquals("Chúc ngủ ngon", map[2]?.tl)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun publicCleartextBaseUrl_isRejectedBeforeSendingApiKey() = runBlocking {
        val provider = ByokAiProvider(
            providerType = ByokProviderType.OPENAI_COMPATIBLE,
            apiKey = "secret-key",
            baseUrl = "http://api.example.com/v1",
        )
        val result = provider.enhance(
            EnhancementRequest(
                lines = listOf("Hello"),
                targetLang = "vi",
                needTransliteration = false,
                needTranslation = true,
                scriptAnalysis = jpAnalysis,
            ),
        )
        assertTrue(result.isFailure)
    }
}
