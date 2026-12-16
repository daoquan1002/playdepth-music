package com.quandot.musicplayer.core.network.lyrics

import com.quandot.musicplayer.core.database.lyrics.DetectedScript
import com.quandot.musicplayer.core.database.lyrics.ScriptAnalysisResult
import com.quandot.musicplayer.core.model.ByokProviderType
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ByokOtherProviderTest {

    private lateinit var server: MockWebServer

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
    fun otherProvider_usesCustomBaseUrlAndModelOverOpenAiProtocol() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "choices": [
                        {
                          "message": {
                            "content": "{\"lines\":[{\"i\":0,\"tl\":\"Xin chào thế giới\"}]}"
                          }
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val provider = ByokAiProvider(
            providerType = ByokProviderType.OTHER,
            apiKey = "test-custom-key",
            model = "deepseek-chat",
            baseUrl = server.url("/custom/v1").toString(),
        )
        val analysis = ScriptAnalysisResult(
            primaryScript = DetectedScript.LATIN,
            supportsOfflineIcu = false,
            requiresOnlineTransliteration = false,
            skipEnhancement = false,
        )
        val result = provider.enhance(
            EnhancementRequest(
                lines = listOf("Hello world"),
                targetLang = "vi",
                needTransliteration = false,
                needTranslation = true,
                scriptAnalysis = analysis,
            ),
        )

        assertTrue(result.isSuccess)
        assertEquals("Xin chào thế giới", result.getOrThrow()[0]?.tl)
        val recorded = server.takeRequest()
        assertEquals("/custom/v1/chat/completions", recorded.path)
        assertEquals("Bearer test-custom-key", recorded.getHeader("Authorization"))
        assertTrue(recorded.body.readUtf8().contains("\"model\":\"deepseek-chat\""))
    }

    @Test
    fun otherProvider_failsWithoutBaseUrlOrModel() = runBlocking {
        val missingBase = ByokAiProvider(
            providerType = ByokProviderType.OTHER,
            apiKey = "test-key",
            model = "custom-model",
            baseUrl = "",
        )
        assertTrue(missingBase.testConnection().isFailure)

        val missingModel = ByokAiProvider(
            providerType = ByokProviderType.OTHER,
            apiKey = "test-key",
            model = "",
            baseUrl = server.url("/custom/v1").toString(),
        )
        assertTrue(missingModel.testConnection().isFailure)
        assertEquals(0, server.requestCount)
    }
}
