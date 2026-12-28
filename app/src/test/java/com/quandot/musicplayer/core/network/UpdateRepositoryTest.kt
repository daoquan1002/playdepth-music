package com.quandot.musicplayer.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UpdateRepositoryTest {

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

    private fun createRepository(
        currentVersionCode: Int = 116,
        clockMs: Long = 1700000000000L
    ): UpdateRepository = UpdateRepository(
        versionJsonUrl = server.url("/version.json").toString(),
        currentVersionCode = currentVersionCode,
        clock = { clockMs },
        ioDispatcher = Dispatchers.Unconfined
    )

    @Test
    fun checkForUpdate_remoteGreaterThanLocal_returnsAvailableWithCacheBuster() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "version": "1.3.0",
                      "versionCode": 120,
                      "url": "https://github.com/daoquan1002/playdepth-music/releases/tag/v1.3.0",
                      "forceUpdate": true,
                      "changelog": "- Bit-perfect USB DAC fixes"
                    }
                    """.trimIndent()
                )
        )

        val result = createRepository(currentVersionCode = 116, clockMs = 123456789L).checkForUpdate()
        assertTrue(result is UpdateCheckResult.Available)
        val info = (result as UpdateCheckResult.Available).info
        assertEquals("1.3.0", info.versionName)
        assertEquals(120, info.versionCode)
        assertEquals("https://github.com/daoquan1002/playdepth-music/releases/tag/v1.3.0", info.downloadUrl)
        assertTrue(info.forceUpdate)
        assertEquals("- Bit-perfect USB DAC fixes", info.changelog)

        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("/version.json", recorded.requestUrl?.encodedPath)
        assertEquals("123456789", recorded.requestUrl?.queryParameter("t"))
    }

    @Test
    fun checkForUpdate_remoteEqualToLocal_returnsUpToDate() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"1.2.0","versionCode":116}""")
        )

        val result = createRepository(currentVersionCode = 116).checkForUpdate()
        assertEquals(UpdateCheckResult.UpToDate, result)
    }

    @Test
    fun checkForUpdate_remoteLessThanLocal_returnsUpToDate() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"1.1.0","versionCode":110}""")
        )

        val result = createRepository(currentVersionCode = 116).checkForUpdate()
        assertEquals(UpdateCheckResult.UpToDate, result)
    }

    @Test
    fun checkForUpdate_missingOptionalFields_usesSafeDefaults() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"1.2.1","versionCode":117}""")
        )

        val result = createRepository(currentVersionCode = 116).checkForUpdate()
        assertTrue(result is UpdateCheckResult.Available)
        val info = (result as UpdateCheckResult.Available).info
        assertEquals("1.2.1", info.versionName)
        assertEquals(117, info.versionCode)
        assertEquals(UpdateRepository.DEFAULT_RELEASE_URL, info.downloadUrl)
        assertFalse(info.forceUpdate)
        assertEquals("", info.changelog)
    }

    @Test
    fun checkForUpdate_malformedJsonOrMissingRequiredFields_returnsError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{not valid json"))
        val malformedResult = createRepository().checkForUpdate()
        assertTrue(malformedResult is UpdateCheckResult.Error)

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"version":"1.3.0"}"""))
        val missingCodeResult = createRepository().checkForUpdate()
        assertTrue(missingCodeResult is UpdateCheckResult.Error)
    }

    @Test
    fun checkForUpdate_httpError_returnsError() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("Internal Server Error"))
        val result = createRepository().checkForUpdate()
        assertTrue(result is UpdateCheckResult.Error)
    }

    @Test
    fun checkForUpdate_rejectsInsecureNonLoopbackVersionUrlAndDownloadUrl() = runBlocking {
        val insecureRepo = UpdateRepository(
            versionJsonUrl = "http://example.com/version.json",
            currentVersionCode = 116,
            ioDispatcher = Dispatchers.Unconfined,
        )
        assertTrue(insecureRepo.checkForUpdate() is UpdateCheckResult.Error)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"2.0.0","versionCode":200,"url":"http://example.com/app.apk"}"""),
        )
        val result = createRepository(currentVersionCode = 116).checkForUpdate()
        assertTrue(result is UpdateCheckResult.Error)
    }
}
