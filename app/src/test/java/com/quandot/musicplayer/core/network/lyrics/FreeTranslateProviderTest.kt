package com.quandot.musicplayer.core.network.lyrics

import com.quandot.musicplayer.core.database.lyrics.DetectedScript
import com.quandot.musicplayer.core.database.lyrics.ScriptAnalysisResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

    @Test
    fun parseIndexedBatchResponse_acceptsFullwidthBrackets() {
        val raw = "【0】 Xin chào\n【 1 】 Tạm biệt"
        val parsed = FreeTranslateProvider.parseIndexedBatchResponse(raw)
        assertEquals(2, parsed.size)
        assertEquals("Xin chào", parsed[0])
        assertEquals("Tạm biệt", parsed[1])
    }

    @Test
    fun googleTranslate_fallsBackToDictChromeExOn429() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(429).setBody("Too Many Requests"))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""[[["⟦0⟧ Xin chào","⟦0⟧ Hello",null,null,10]],null,"en"]""")
        )
        server.start()
        try {
            val provider = FreeTranslateProvider(
                googleTranslateUrl = server.url("/translate_a/single").toString(),
            )
            val result = provider.enhance(
                EnhancementRequest(
                    lines = listOf("Hello"),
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
            assertEquals(2, server.requestCount)
            val firstReq = server.takeRequest()
            val secondReq = server.takeRequest()
            assertTrue(firstReq.path!!.contains("client=gtx"))
            assertTrue(secondReq.path!!.contains("client=dict-chrome-ex"))
            assertEquals("Xin chào", result.getOrThrow()[0]?.tl)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun parseGoogleTranslateJson_dropsTransliterationForPureLatinLinesInJapaneseSong() {
        val sampleJson = """
            [
              [
                ["⟦0⟧ Hoa anh đào rơi\n", "⟦0⟧ 桜が舞う\n", null, null, 10],
                ["⟦1⟧ Anh yêu em mãi mãi\n", "⟦1⟧ I love you forever\n", null, null, 10],
                ["⟦2⟧ Gọi tên em", "⟦2⟧ 君の My love", null, null, 10],
                [null, null, null, "⟦0⟧ Sakura ga mau\n⟦1⟧ I love you forever\n⟦2⟧ Kimi no My love"]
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
            sourceLinesByIdx = mapOf(
                0 to "桜が舞う",
                1 to "I love you forever",
                2 to "君の My love",
            ),
        )

        assertEquals("Sakura ga mau", parsed[0]?.tr)
        assertEquals("Hoa anh đào rơi", parsed[0]?.tl)
        assertNull(parsed[1]?.tr)
        assertEquals("Anh yêu em mãi mãi", parsed[1]?.tl)
        assertEquals("Kimi no My love", parsed[2]?.tr)
        assertEquals("Gọi tên em", parsed[2]?.tl)
    }

    @Test
    fun googleTranslate_rethrowsCancellationWithoutFallbackRequest() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(5, java.util.concurrent.TimeUnit.SECONDS)
                .setBody("""[[["⟦0⟧ Xin chào","⟦0⟧ Hello",null,null,10]],null,"en"]"""),
        )
        server.start()
        try {
            val provider = FreeTranslateProvider(
                googleTranslateUrl = server.url("/translate_a/single").toString(),
            )
            var cancelled = false
            val job = launch {
                try {
                    provider.enhance(
                        EnhancementRequest(
                            lines = listOf("Hello"),
                            targetLang = "vi",
                            needTransliteration = false,
                            needTranslation = true,
                            scriptAnalysis = ScriptAnalysisResult(
                                primaryScript = DetectedScript.LATIN,
                                supportsOfflineIcu = false,
                                requiresOnlineTransliteration = false,
                                skipEnhancement = false,
                            ),
                        ),
                    )
                } catch (_: CancellationException) {
                    cancelled = true
                }
            }
            delay(150)
            job.cancel()
            job.join()
            assertTrue(cancelled)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun googleTranslate_onIoDispatcherAndTestConnection_rethrowCancellation() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(5, java.util.concurrent.TimeUnit.SECONDS)
                .setBody("""[[["⟦0⟧ Xin chào","⟦0⟧ Hello",null,null,10]],null,"en"]"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(5, java.util.concurrent.TimeUnit.SECONDS)
                .setBody("""[[["⟦0⟧ Xin chào","⟦0⟧ Hello",null,null,10]],null,"en"]"""),
        )
        server.start()
        try {
            val provider = FreeTranslateProvider(
                googleTranslateUrl = server.url("/translate_a/single").toString(),
            )
            var enhanceCancelled = false
            val enhanceJob = launch(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    provider.enhance(
                        EnhancementRequest(
                            lines = listOf("Hello"),
                            targetLang = "vi",
                            needTransliteration = false,
                            needTranslation = true,
                            scriptAnalysis = ScriptAnalysisResult(
                                primaryScript = DetectedScript.LATIN,
                                supportsOfflineIcu = false,
                                requiresOnlineTransliteration = false,
                                skipEnhancement = false,
                            ),
                        ),
                    )
                } catch (_: CancellationException) {
                    enhanceCancelled = true
                }
            }
            delay(150)
            enhanceJob.cancel()
            enhanceJob.join()
            assertTrue(enhanceCancelled)

            var testCancelled = false
            val testJob = launch(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    provider.testConnection()
                } catch (_: CancellationException) {
                    testCancelled = true
                }
            }
            delay(150)
            testJob.cancel()
            testJob.join()
            assertTrue(testCancelled)
        } finally {
            server.shutdown()
        }
    }
}
