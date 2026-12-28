package com.quandot.musicplayer.core.bluetooth

import android.bluetooth.BluetoothProfile
import com.quandot.musicplayer.core.bluetooth.backend.CodecControlBackend
import com.quandot.musicplayer.core.bluetooth.hiddenapi.BluetoothHiddenApiBridge
import com.quandot.musicplayer.core.bluetooth.model.BT_WARMUP_OPTIONS_MS
import com.quandot.musicplayer.core.bluetooth.model.BluetoothAudioSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecCapability
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BtBitsPerSample
import com.quandot.musicplayer.core.bluetooth.model.BtChannelMode
import com.quandot.musicplayer.core.bluetooth.model.BtCodecType
import com.quandot.musicplayer.core.bluetooth.model.BtSampleRate
import com.quandot.musicplayer.core.bluetooth.model.BtSourceAudioFormat
import com.quandot.musicplayer.core.bluetooth.model.CodecSwitchRequest
import com.quandot.musicplayer.core.bluetooth.model.CodecSwitchResult
import com.quandot.musicplayer.core.bluetooth.model.ConnectedA2dpDeviceSnapshot
import com.quandot.musicplayer.core.bluetooth.model.DEFAULT_BT_WARMUP_MS
import com.quandot.musicplayer.core.bluetooth.model.LdacAutoMatchSettings
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality
import com.quandot.musicplayer.core.bluetooth.model.ReadSource
import com.quandot.musicplayer.core.bluetooth.monitor.BluetoothA2dpEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayDepthBluetoothCodecManagerTest {

    private class FakeBackend(
        initialConfig: BluetoothCodecConfigSnapshot,
    ) : CodecControlBackend {
        var currentConfig: BluetoothCodecConfigSnapshot = initialConfig
        var applyCount: Int = 0
        var resetWriteCount: Int = 0
        var nextResult: (suspend (BluetoothCodecConfigSnapshot) -> CodecSwitchResult)? = null

        private val ldacCap = BluetoothCodecCapability(
            codecType = BtCodecType.LDAC,
            sampleRates = setOf(BtSampleRate.HZ_44100, BtSampleRate.HZ_48000, BtSampleRate.HZ_88200, BtSampleRate.HZ_96000),
            bitsPerSample = setOf(BtBitsPerSample.BITS_16, BtBitsPerSample.BITS_24),
            channelModes = setOf(BtChannelMode.MONO, BtChannelMode.STEREO),
        )

        override suspend fun readSnapshot(): BluetoothAudioSnapshot = BluetoothAudioSnapshot(
            device = ConnectedA2dpDeviceSnapshot(name = "FiiO BTR11", address = "AA:BB:CC:DD:EE:FF"),
            currentConfig = currentConfig,
            selectableCapabilities = listOf(ldacCap),
            readSource = ReadSource.A2DP_HIDDEN_API,
            canReadCodecStatus = true,
            canWriteCodecConfig = true,
            timestampMs = 1L,
        )

        override suspend fun applyCodecConfig(target: BluetoothCodecConfigSnapshot): CodecSwitchResult {
            applyCount += 1
            val override = nextResult
            if (override != null) return override(target)
            currentConfig = target
            return CodecSwitchResult.Applied(target)
        }

        override fun resetWriteCapability() {
            resetWriteCount += 1
        }

        override fun release() = Unit
    }

    private fun ldac441(): BluetoothCodecConfigSnapshot = BluetoothCodecConfigSnapshot(
        codecType = BtCodecType.LDAC,
        sampleRate = BtSampleRate.HZ_44100,
        bitsPerSample = BtBitsPerSample.BITS_16,
        channelMode = BtChannelMode.STEREO,
        ldacQuality = LdacQuality.HIGH,
    )

    @Test
    fun `default warm-up is 1000ms and options are 1s 1_5s 2s`() {
        assertEquals(1000, DEFAULT_BT_WARMUP_MS)
        assertEquals(listOf(1000, 1500, 2000), BT_WARMUP_OPTIONS_MS)
        assertEquals(1000, LdacAutoMatchSettings().warmUpMs)
    }

    @Test
    fun `LHDC quality encoding and decoding preserve tags and flags`() {
        assertEquals(LdacQuality.HIGH, BluetoothHiddenApiBridge.decodeLhdcQuality(0x8008L))
        assertEquals(LdacQuality.HIGH, BluetoothHiddenApiBridge.decodeLhdcQuality(0xC007L))
        assertEquals(LdacQuality.MID, BluetoothHiddenApiBridge.decodeLhdcQuality(0x8006L))
        assertEquals(LdacQuality.LOW, BluetoothHiddenApiBridge.decodeLhdcQuality(0x8005L))
        assertEquals(LdacQuality.BEST_EFFORT, BluetoothHiddenApiBridge.decodeLhdcQuality(0x8009L))
        assertEquals(LdacQuality.UNCHANGED, BluetoothHiddenApiBridge.decodeLhdcQuality(0L))

        assertEquals(0x8008L, BluetoothHiddenApiBridge.encodeLhdcQuality(LdacQuality.HIGH, 0L, 5))
        assertEquals(0x8007L, BluetoothHiddenApiBridge.encodeLhdcQuality(LdacQuality.HIGH, 0L, 3))
        assertEquals(0x0003_C009L, BluetoothHiddenApiBridge.encodeLhdcQuality(LdacQuality.BEST_EFFORT, 0x0003_C006L, 5))
    }

    @Test
    fun `already matched request does not invoke backend write`() = runBlocking {
        val backend = FakeBackend(ldac441())
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
        )
        val result = controller.applyRequest(
            CodecSwitchRequest(
                codecType = BtCodecType.LDAC,
                sampleRate = BtSampleRate.HZ_44100,
                bitsPerSample = BtBitsPerSample.BITS_16,
                channelMode = BtChannelMode.STEREO,
            ),
            isUserInitiated = false,
            isKeepConfigRetry = false,
        )
        assertTrue(result is CodecSwitchResult.Applied)
        assertEquals(0, backend.applyCount)
    }

    @Test
    fun `failed auto-switch enters cooldown and skips immediate retry`() = runBlocking {
        var fakeTime = 1_000L
        val backend = FakeBackend(ldac441()).apply {
            nextResult = { target ->
                CodecSwitchResult.PartiallyAppliedOrReverted(target, currentConfig, "Reverted by ROM")
            }
        }
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
            nowMs = { fakeTime },
            failureCooldownMs = 30_000L,
        )
        val req = CodecSwitchRequest(codecType = BtCodecType.LDAC, sampleRate = BtSampleRate.HZ_96000)

        val first = controller.applyRequest(req, isUserInitiated = false, isKeepConfigRetry = false)
        assertTrue(first is CodecSwitchResult.PartiallyAppliedOrReverted)
        assertEquals(1, backend.applyCount)

        fakeTime += 5_000L
        val skipped = controller.applyRequest(req, isUserInitiated = false, isKeepConfigRetry = false)
        assertNull(skipped)
        assertEquals(1, backend.applyCount)

        fakeTime += 30_000L
        val retried = controller.applyRequest(req, isUserInitiated = false, isKeepConfigRetry = false)
        assertTrue(retried is CodecSwitchResult.PartiallyAppliedOrReverted)
        assertEquals(2, backend.applyCount)
    }

    @Test
    fun `usb direct active or non-a2dp route never triggers auto-match`() = runBlocking {
        val backend = FakeBackend(ldac441())
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
            initialSettings = LdacAutoMatchSettings(autoMatchEnabled = true),
        )
        controller.refreshSnapshot()
        val hiRes = BtSourceAudioFormat(sampleRateHz = 96_000, bitDepth = 24, channelCount = 2)

        assertNull(controller.triggerAutoMatchSwitch(hiRes, isBluetoothA2dpRoute = true, isUsbDirectActive = true) {})
        assertNull(controller.triggerAutoMatchSwitch(hiRes, isBluetoothA2dpRoute = false, isUsbDirectActive = false) {})
        assertEquals(0, backend.applyCount)
    }

    @Test
    fun `triggerAutoMatchSwitch notifies completion generation even on failure`() = runBlocking {
        val completed = mutableListOf<Long>()
        val backend = FakeBackend(ldac441()).apply {
            nextResult = { target ->
                CodecSwitchResult.RestrictedBySystem(target, "BLUETOOTH_PRIVILEGED")
            }
        }
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
            initialSettings = LdacAutoMatchSettings(autoMatchEnabled = true),
        )
        controller.refreshSnapshot()

        val hiRes = BtSourceAudioFormat(sampleRateHz = 96_000, bitDepth = 24, channelCount = 2)
        val gen = controller.triggerAutoMatchSwitch(hiRes, isBluetoothA2dpRoute = true, isUsbDirectActive = false) {
            completed.add(it)
        }
        assertNotNull(gen)
        assertEquals(listOf(gen), completed)
    }

    @Test
    fun `rapid manual track skips apply final generation cleanly`() = runBlocking {
        val doneGens = mutableListOf<Long>()
        val deferredFirst = CompletableDeferred<CodecSwitchResult>()
        val backend = FakeBackend(ldac441()).apply {
            nextResult = { target ->
                if (target.sampleRate == BtSampleRate.HZ_96000) {
                    deferredFirst.await()
                } else {
                    currentConfig = target
                    CodecSwitchResult.Applied(target)
                }
            }
        }
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Default,
            initialSettings = LdacAutoMatchSettings(autoMatchEnabled = true),
        )
        controller.refreshSnapshot()

        val src96 = BtSourceAudioFormat(sampleRateHz = 96_000, bitDepth = 24, channelCount = 2, mediaId = "1")
        val src48 = BtSourceAudioFormat(sampleRateHz = 48_000, bitDepth = 24, channelCount = 2, mediaId = "2")
        val gen1 = controller.triggerAutoMatchSwitch(src96, true, false) { doneGens.add(it) }!!
        delay(20L)
        val gen2 = controller.triggerAutoMatchSwitch(src48, true, false) { doneGens.add(it) }!!
        deferredFirst.complete(CodecSwitchResult.Applied(ldac441().copy(sampleRate = BtSampleRate.HZ_96000)))
        delay(120L)

        assertTrue(gen2 > gen1)
        assertTrue(gen2 in doneGens)
        assertEquals(BtSampleRate.HZ_48000, backend.currentConfig.sampleRate)
    }

    @Test
    fun `keep config retries are capped by maxRetries and cooldown`() = runBlocking {
        var fakeTime = 10_000L
        val backend = FakeBackend(ldac441())
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
            nowMs = { fakeTime },
            keepConfigCooldownMs = 5_000L,
            keepConfigMaxRetries = 2,
            initialSettings = LdacAutoMatchSettings(keepConfigEnabled = true),
        )

        val targetReq = CodecSwitchRequest(
            codecType = BtCodecType.LDAC,
            sampleRate = BtSampleRate.HZ_96000,
            bitsPerSample = BtBitsPerSample.BITS_24,
            channelMode = BtChannelMode.STEREO,
            ldacQuality = LdacQuality.HIGH,
        )
        assertTrue(controller.applyRequest(targetReq, isUserInitiated = true, isKeepConfigRetry = false) is CodecSwitchResult.Applied)
        assertEquals(1, backend.applyCount)

        backend.currentConfig = ldac441()
        fakeTime += 6_000L
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(2, backend.applyCount)

        backend.currentConfig = ldac441()
        fakeTime += 1_000L
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(2, backend.applyCount)

        fakeTime += 5_000L
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(3, backend.applyCount)

        backend.currentConfig = ldac441()
        fakeTime += 10_000L
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(3, backend.applyCount)
    }

    @Test
    fun `triggerAutoMatchSwitch calls onBeforeLaunch before apply and onCompleted`() = runBlocking {
        val events = mutableListOf<String>()
        val backend = FakeBackend(ldac441()).apply {
            nextResult = { target ->
                events.add("apply")
                CodecSwitchResult.Applied(target)
            }
        }
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
            initialSettings = LdacAutoMatchSettings(autoMatchEnabled = true),
        )
        controller.refreshSnapshot()

        val hiRes = BtSourceAudioFormat(sampleRateHz = 96_000, bitDepth = 24, channelCount = 2)
        val gen = controller.triggerAutoMatchSwitch(
            source = hiRes,
            isBluetoothA2dpRoute = true,
            isUsbDirectActive = false,
            onBeforeLaunch = { events.add("before:$it") },
            onCompleted = { events.add("done:$it") },
        )
        assertNotNull(gen)
        assertEquals(listOf("before:$gen", "apply", "done:$gen"), events)
    }

    @Test
    fun `cancelling applyRequest mid-switch resets isSwitching to false`() = runBlocking {
        val gate = CompletableDeferred<CodecSwitchResult>()
        val started = CompletableDeferred<Unit>()
        val backend = FakeBackend(ldac441()).apply {
            nextResult = {
                started.complete(Unit)
                gate.await()
            }
        }
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Default,
        )
        val req = CodecSwitchRequest(codecType = BtCodecType.LDAC, sampleRate = BtSampleRate.HZ_96000)
        val job = launch {
            controller.applyRequest(req, isUserInitiated = true, isKeepConfigRetry = false)
        }
        started.await()
        assertTrue(controller.uiState.value.isSwitching)

        job.cancel()
        job.join()
        assertFalse(controller.uiState.value.isSwitching)
        controller.close()
    }

    @Test
    fun `device change and connected events reset write capability`() = runBlocking {
        val backend = FakeBackend(ldac441())
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
        )
        controller.onA2dpEvent(BluetoothA2dpEvent.ActiveDeviceChanged)
        assertEquals(1, backend.resetWriteCount)

        controller.onA2dpEvent(BluetoothA2dpEvent.ConnectionStateChanged(BluetoothProfile.STATE_CONNECTED))
        assertEquals(2, backend.resetWriteCount)

        controller.onA2dpEvent(BluetoothA2dpEvent.ConnectionStateChanged(BluetoothProfile.STATE_DISCONNECTED))
        assertEquals(2, backend.resetWriteCount)
        controller.close()
    }
}
