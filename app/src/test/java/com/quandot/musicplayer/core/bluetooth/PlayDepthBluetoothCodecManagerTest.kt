package com.quandot.musicplayer.core.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothProfile
import com.quandot.musicplayer.core.bluetooth.backend.CodecControlBackend
import com.quandot.musicplayer.core.bluetooth.hiddenapi.BluetoothHiddenApiBridge
import com.quandot.musicplayer.core.common.AppLogManager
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
        var deviceAddress: String = "AA:BB:CC:DD:EE:FF"
        var deviceName: String = "FiiO BTR11"
        var applyCount: Int = 0
        var resetWriteCount: Int = 0
        var adapterDisabledCount: Int = 0
        var nextResult: (suspend (BluetoothCodecConfigSnapshot) -> CodecSwitchResult)? = null

        private val ldacCap = BluetoothCodecCapability(
            codecType = BtCodecType.LDAC,
            sampleRates = setOf(BtSampleRate.HZ_44100, BtSampleRate.HZ_48000, BtSampleRate.HZ_88200, BtSampleRate.HZ_96000),
            bitsPerSample = setOf(BtBitsPerSample.BITS_16, BtBitsPerSample.BITS_24),
            channelModes = setOf(BtChannelMode.MONO, BtChannelMode.STEREO),
        )

        override suspend fun readSnapshot(): BluetoothAudioSnapshot = BluetoothAudioSnapshot(
            device = ConnectedA2dpDeviceSnapshot(name = deviceName, address = deviceAddress),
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

        override fun onAdapterDisabled() {
            adapterDisabledCount += 1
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

    @Test
    fun `keep config clears stale target on disconnect, device change, adapter off, and reverted switch`() = runBlocking {
        var fakeTime = 10_000L
        val backend = FakeBackend(ldac441())
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
            nowMs = { fakeTime },
            keepConfigCooldownMs = 1_000L,
            postInternalSwitchGuardMs = 500L,
            initialSettings = LdacAutoMatchSettings(keepConfigEnabled = true),
        )
        val req96 = CodecSwitchRequest(
            codecType = BtCodecType.LDAC,
            sampleRate = BtSampleRate.HZ_96000,
            bitsPerSample = BtBitsPerSample.BITS_24,
            channelMode = BtChannelMode.STEREO,
            ldacQuality = LdacQuality.HIGH,
        )

        assertTrue(controller.applyRequest(req96, isUserInitiated = true, isKeepConfigRetry = false) is CodecSwitchResult.Applied)
        assertEquals(1, backend.applyCount)

        fakeTime += 200L
        backend.currentConfig = ldac441()
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(1, backend.applyCount)

        fakeTime += 2_000L
        controller.onA2dpEvent(BluetoothA2dpEvent.ConnectionStateChanged(BluetoothProfile.STATE_DISCONNECTED))
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(1, backend.applyCount)

        assertTrue(controller.applyRequest(req96, isUserInitiated = true, isKeepConfigRetry = false) is CodecSwitchResult.Applied)
        assertEquals(2, backend.applyCount)
        fakeTime += 2_000L
        controller.onA2dpEvent(BluetoothA2dpEvent.ActiveDeviceChanged)
        backend.currentConfig = ldac441()
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(2, backend.applyCount)

        assertTrue(controller.applyRequest(req96, isUserInitiated = true, isKeepConfigRetry = false) is CodecSwitchResult.Applied)
        assertEquals(3, backend.applyCount)
        fakeTime += 2_000L
        controller.onA2dpEvent(BluetoothA2dpEvent.AdapterStateChanged(BluetoothAdapter.STATE_OFF))
        assertEquals(1, backend.adapterDisabledCount)
        backend.currentConfig = ldac441()
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(3, backend.applyCount)

        assertTrue(controller.applyRequest(req96, isUserInitiated = true, isKeepConfigRetry = false) is CodecSwitchResult.Applied)
        assertEquals(4, backend.applyCount)
        backend.nextResult = { target ->
            CodecSwitchResult.PartiallyAppliedOrReverted(target, ldac441(), "Reverted")
        }
        val reverted = controller.applyRequest(
            CodecSwitchRequest(codecType = BtCodecType.LDAC, sampleRate = BtSampleRate.HZ_48000),
            isUserInitiated = false,
            isKeepConfigRetry = false,
        )
        assertTrue(reverted is CodecSwitchResult.PartiallyAppliedOrReverted)
        assertEquals(5, backend.applyCount)
        fakeTime += 2_000L
        backend.nextResult = null
        backend.currentConfig = ldac441()
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(5, backend.applyCount)
        controller.close()
    }

    @Test
    fun `keep config aborts retries on RestrictedBySystem`() = runBlocking {
        var fakeTime = 10_000L
        val backend = FakeBackend(ldac441())
        val controller = BluetoothCodecController(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
            nowMs = { fakeTime },
            keepConfigCooldownMs = 1_000L,
            keepConfigMaxRetries = 3,
            postInternalSwitchGuardMs = 500L,
            initialSettings = LdacAutoMatchSettings(keepConfigEnabled = true),
        )
        val req96 = CodecSwitchRequest(codecType = BtCodecType.LDAC, sampleRate = BtSampleRate.HZ_96000)
        assertTrue(controller.applyRequest(req96, isUserInitiated = true, isKeepConfigRetry = false) is CodecSwitchResult.Applied)

        backend.nextResult = { target -> CodecSwitchResult.RestrictedBySystem(target, "Restricted") }
        backend.currentConfig = ldac441()
        fakeTime += 2_000L
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(2, backend.applyCount)

        fakeTime += 2_000L
        controller.onA2dpEvent(BluetoothA2dpEvent.CodecConfigChanged)
        assertEquals(2, backend.applyCount)
        controller.close()
    }

    @Test
    fun `rapid manual switches coalesce to final request`() = runBlocking {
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
        )

        controller.requestManualSwitch(CodecSwitchRequest(codecType = BtCodecType.LDAC, sampleRate = BtSampleRate.HZ_96000))
        delay(20L)
        controller.requestManualSwitch(CodecSwitchRequest(codecType = BtCodecType.LDAC, sampleRate = BtSampleRate.HZ_88200))
        controller.requestManualSwitch(CodecSwitchRequest(codecType = BtCodecType.LDAC, sampleRate = BtSampleRate.HZ_48000))
        deferredFirst.complete(CodecSwitchResult.Applied(ldac441().copy(sampleRate = BtSampleRate.HZ_96000)))
        delay(120L)

        assertEquals(BtSampleRate.HZ_48000, backend.currentConfig.sampleRate)
        assertFalse(controller.uiState.value.isSwitching)
        controller.close()
    }

    @Test
    fun `classifyCodecType prioritizes extName and LHDC discovery over LC3 or OPUS raw ids`() {
        val baseTable = mapOf(
            BtCodecType.SBC to 0,
            BtCodecType.AAC to 1,
            BtCodecType.APTX to 2,
            BtCodecType.APTX_HD to 3,
            BtCodecType.LDAC to 4,
        )
        assertEquals(
            BtCodecType.LHDC,
            BluetoothHiddenApiBridge.classifyCodecType(
                rawType = 5,
                extId = null,
                extName = "LHDC V3",
                codecTypeToRaw = baseTable,
            ),
        )
        assertEquals(
            BtCodecType.LHDC,
            BluetoothHiddenApiBridge.classifyCodecType(
                rawType = 6,
                extId = null,
                extName = null,
                codecTypeToRaw = baseTable,
                lhdcRawTypes = setOf(6),
            ),
        )
        assertEquals(
            BtCodecType.APTX,
            BluetoothHiddenApiBridge.classifyCodecType(
                rawType = 5,
                extId = 1005L,
                extName = "aptX Adaptive",
                codecTypeToRaw = baseTable + (BtCodecType.LC3 to 5),
            ),
        )
        assertEquals(
            BtCodecType.LC3,
            BluetoothHiddenApiBridge.classifyCodecType(
                rawType = 5,
                extId = null,
                extName = null,
                codecTypeToRaw = baseTable + (BtCodecType.LC3 to 5),
            ),
        )
    }

    @Test
    fun `maskBluetoothAddress redacts middle octets for diagnostics`() {
        assertEquals("AA:BB:**:**:EE:FF", AppLogManager.maskBluetoothAddress("AA:BB:CC:DD:EE:FF"))
        assertEquals("none", AppLogManager.maskBluetoothAddress(" "))
        assertEquals("12****78", AppLogManager.maskBluetoothAddress("12345678"))
    }
}
