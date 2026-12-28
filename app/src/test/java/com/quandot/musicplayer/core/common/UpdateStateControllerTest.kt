package com.quandot.musicplayer.core.common

import com.quandot.musicplayer.core.network.UpdateRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeUpdatePreferencesStore(
    initialSkippedVersion: Int = SharedPrefsUpdatePreferencesStore.NO_SKIPPED_VERSION
) : UpdatePreferencesStore {
    var skippedVersion: Int = initialSkippedVersion
        private set

    override fun getSkippedVersionCode(): Int = skippedVersion

    override fun setSkippedVersionCode(versionCode: Int) {
        skippedVersion = versionCode
    }
}

class UpdateStateControllerTest {

    private lateinit var server: MockWebServer
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun createRepo(currentVersionCode: Int = 116): UpdateRepository = UpdateRepository(
        versionJsonUrl = server.url("/version.json").toString(),
        currentVersionCode = currentVersionCode,
        ioDispatcher = Dispatchers.Unconfined
    )

    private suspend fun awaitScopeChildren() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.toList()?.forEach { it.join() }
    }

    @Test
    fun startupCheck_runsOnceAndRespectsSkippedVersion() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"1.3.0","versionCode":120,"forceUpdate":false}""")
        )
        val prefs = FakeUpdatePreferencesStore(initialSkippedVersion = 120)
        val controller = UpdateStateController(createRepo(), prefs, scope)

        controller.checkAutomaticallyOnStartup()
        controller.checkAutomaticallyOnStartup()
        awaitScopeChildren()

        assertEquals(1, server.requestCount)
        assertNull(controller.uiState.value.pendingUpdate)
        assertNull(controller.uiState.value.manualStatus)
    }

    @Test
    fun startupCheck_forceUpdateOverridesSkippedVersion() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"1.3.0","versionCode":120,"forceUpdate":true}""")
        )
        val prefs = FakeUpdatePreferencesStore(initialSkippedVersion = 120)
        val controller = UpdateStateController(createRepo(), prefs, scope)

        controller.checkAutomaticallyOnStartup()
        awaitScopeChildren()

        assertNotNull(controller.uiState.value.pendingUpdate)
        assertTrue(controller.uiState.value.pendingUpdate!!.forceUpdate)
    }

    @Test
    fun startupCheck_silentOnErrorAndUpToDate() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        val controller = UpdateStateController(createRepo(), FakeUpdatePreferencesStore(), scope)

        controller.checkAutomaticallyOnStartup()
        awaitScopeChildren()

        assertNull(controller.uiState.value.pendingUpdate)
        assertNull(controller.uiState.value.manualStatus)
        assertFalse(controller.uiState.value.isCheckingManual)
    }

    @Test
    fun manualCheck_ignoresSkippedVersionAndUpdatesStatus() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"1.3.0","versionCode":120,"forceUpdate":false}""")
        )
        val prefs = FakeUpdatePreferencesStore(initialSkippedVersion = 120)
        val controller = UpdateStateController(createRepo(), prefs, scope)

        controller.checkManuallyFromAbout()
        awaitScopeChildren()

        assertFalse(controller.uiState.value.isCheckingManual)
        assertNotNull(controller.uiState.value.pendingUpdate)
        assertEquals(ManualUpdateStatus.Available("1.3.0"), controller.uiState.value.manualStatus)
    }

    @Test
    fun manualCheck_setsUpToDateAndErrorStatuses() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"1.2.0","versionCode":116}""")
        )
        val controller = UpdateStateController(createRepo(), FakeUpdatePreferencesStore(), scope)

        controller.checkManuallyFromAbout()
        awaitScopeChildren()
        assertEquals(ManualUpdateStatus.UpToDate, controller.uiState.value.manualStatus)

        server.enqueue(MockResponse().setResponseCode(404))
        controller.checkManuallyFromAbout()
        awaitScopeChildren()
        assertEquals(ManualUpdateStatus.Error, controller.uiState.value.manualStatus)
    }

    @Test
    fun dismissUpdateDialog_persistsSkippedVersionUnlessForced() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"1.3.0","versionCode":120,"forceUpdate":false}""")
        )
        val prefs = FakeUpdatePreferencesStore()
        val controller = UpdateStateController(createRepo(), prefs, scope)

        controller.checkManuallyFromAbout()
        awaitScopeChildren()
        assertNotNull(controller.uiState.value.pendingUpdate)

        controller.dismissUpdateDialog(skipVersion = true)
        assertNull(controller.uiState.value.pendingUpdate)
        assertEquals(120, prefs.getSkippedVersionCode())

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"1.4.0","versionCode":125,"forceUpdate":true}""")
        )
        controller.checkManuallyFromAbout()
        awaitScopeChildren()
        controller.dismissUpdateDialog(skipVersion = true)
        assertNotNull(controller.uiState.value.pendingUpdate)
        assertEquals(120, prefs.getSkippedVersionCode())
    }

    @Test
    fun manualCheck_ignoresDuplicateClickWhileChecking() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val controlledScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val slowRepo = UpdateRepository(
            versionJsonUrl = server.url("/version.json").toString(),
            currentVersionCode = 116,
            ioDispatcher = Dispatchers.Default
        )
        val controller = UpdateStateController(slowRepo, FakeUpdatePreferencesStore(), controlledScope)

        controller.checkManuallyFromAbout()
        assertTrue(controller.uiState.value.isCheckingManual)
        controller.checkManuallyFromAbout()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"version":"1.2.0","versionCode":116}""")
        )
        val deadline = System.currentTimeMillis() + 3000L
        while (controller.uiState.value.isCheckingManual && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertFalse(controller.uiState.value.isCheckingManual)
        assertEquals(1, server.requestCount)
        gate.complete(Unit)
        controlledScope.cancel()
    }
}
