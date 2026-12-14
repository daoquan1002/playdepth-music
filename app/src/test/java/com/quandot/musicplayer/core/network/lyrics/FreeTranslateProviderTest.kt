package com.quandot.musicplayer.core.network.lyrics

import com.quandot.musicplayer.core.database.lyrics.DetectedScript
import com.quandot.musicplayer.core.database.lyrics.ScriptAnalysisResult
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeTranslateProviderTest {

    @Test
    fun parseIndexedBatchResponse_preservesExactIndicesAcrossInsertedNewlines() {
        val raw = """
            ⟦0⟧ Hoa anh đào rơi
            trong gió xuân
            ⟦ 2 ⟧ Gọi tên em giữa màn đêm
            ⟦5⟧ Đừng quên nhau nhé
        """.trimIndent()

        val parsed = FreeTranslateProvider.parseIndexedBatchResponse(raw)
        assertEquals(3, parsed.size)
        assertEquals("Hoa anh đào rơi trong gió xuân", parsed[0])
        assertNull(parsed[1])
        assertEquals("Gọi tên em giữa màn đêm", parsed[2])
        assertEquals("Đừng quên nhau nhé", parsed[5])
    }

    @Test
    fun parseGoogleTranslateJson_extractsBothTranslationAndRomanization() {
        val sampleJson = """
            [
              [
                ["⟦0⟧ Hoa anh đào rơi\n", "⟦0⟧ 桜が舞う\n", null, null, 10],
                ["⟦1⟧ Gọi tên em", "⟦1⟧ 君の名を呼ぶ", null, null, 10],
                [null, null, null, "⟦0⟧ Sakura ga mau\n⟦1⟧ Kimi no na o yobu"]
              ],
              null,
              "ja"
            ]
        """.trimIndent()

        val provider = FreeTranslateProvider()
        val parsed = provider.parseGoogleTranslateJson(
            rawJson = sampleJson,
            includeTransliteration = true,
            includeTranslation = true,
        )

        assertEquals(2, parsed.size)
        assertEquals("Sakura ga mau", parsed[0]?.tr)
        assertEquals("Hoa anh đào rơi", parsed[0]?.tl)
        assertEquals("Kimi no na o yobu", parsed[1]?.tr)
        assertEquals("Gọi tên em", parsed[1]?.tl)
    }

    @Test
    fun libreTranslateCustomEndpoint_batchesInSingleRequest() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"translatedText":"⟦0⟧ Xin chào\n⟦2⟧ Tạm biệt"}""")
        )
        server.start()
        try {
            val provider = FreeTranslateProvider(customEndpoint = server.url("/translate").toString())
            val result = provider.enhance(
                EnhancementRequest(
                    lines = listOf("Hello", "", "Goodbye"),
                    targetLang = "vi",
                    needTransliteration = false,
                    needTranslation = true,
                    scriptAnalysis = ScriptAnalysisResult(
                        primaryScript = DetectedScript.LATIN,
                        supportsOfflineIcu = false,
                        requiresOnlineTransliteration = false,
                        skipEnhancement = false,
                    ),
                )
            )
            assertTrue(result.isSuccess)
            assertEquals(1, server.requestCount)
            val map = result.getOrThrow()
            assertEquals("Xin chào", map[0]?.tl)
            assertNull(map[1])
            assertEquals("Tạm biệt", map[2]?.tl)
        } finally {
            server.shutdown()
        }
    }
}
