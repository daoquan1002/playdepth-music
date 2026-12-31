/** DirectA2dpHiddenApiBackend — Direct HiddenApiBypass A2DP profile reader/writer with readback. */
package com.quandot.musicplayer.core.bluetooth.backend

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

import com.quandot.musicplayer.core.bluetooth.hiddenapi.BluetoothHiddenApiBridge
import com.quandot.musicplayer.core.bluetooth.hiddenapi.BridgeCodecStatusResult
import com.quandot.musicplayer.core.bluetooth.monitor.BluetoothA2dpEventMonitor
import com.quandot.musicplayer.core.bluetooth.permission.BluetoothPermissionHelper
import com.quandot.musicplayer.core.common.PDLog

import com.quandot.musicplayer.core.bluetooth.model.BluetoothAudioSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BtCodecType
import com.quandot.musicplayer.core.bluetooth.model.BtSampleRate
import com.quandot.musicplayer.core.bluetooth.model.CodecSwitchResult
import com.quandot.musicplayer.core.bluetooth.model.ConnectedA2dpDeviceSnapshot
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality
import com.quandot.musicplayer.core.bluetooth.model.ReadSource

// ═══ Constants ═══
private const val PROFILE_BIND_TIMEOUT_MS = 2_000L
private const val CODEC_CHANGED_WAIT_TIMEOUT_MS = 1_500L
private const val CODEC_READBACK_SETTLE_MS = 400L

// ═══ Backend Implementation ═══
class DirectA2dpHiddenApiBackend(
    context: Context,
    private val eventMonitor: BluetoothA2dpEventMonitor,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : CodecControlBackend {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val bluetoothAdapter: BluetoothAdapter?
        get() = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    @Volatile
    private var a2dpProxy: BluetoothA2dp? = null

    @Volatile
    private var canWriteCodecConfig: Boolean = true

    @Volatile
    private var released: Boolean = false

    @Volatile
    private var lastConnectedDeviceAddress: String? = null

    private var proxyBindingDeferred: CompletableDeferred<BluetoothA2dp?>? = null
    private val proxyLock = Any()

    override fun resetWriteCapability() {
        canWriteCodecConfig = true
    }

    @SuppressLint("MissingPermission")
    override suspend fun readSnapshot(): BluetoothAudioSnapshot {
        val ts = nowMs()
        if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
            return BluetoothAudioSnapshot(
                readSource = ReadSource.UNAVAILABLE,
                canReadCodecStatus = false,
                canWriteCodecConfig = false,
                lastReadError = "Missing BLUETOOTH_CONNECT permission",
                timestampMs = ts,
            )
        }

        val proxy = getOrBindA2dpProxy()
        if (proxy == null) {
            return readAudioDeviceInfoFallback(
                ts = ts,
                reason = "A2DP profile proxy unavailable",
            )
        }

        val activeDevice = BluetoothHiddenApiBridge.getActiveDevice(proxy)
        if (activeDevice == null) {
            lastConnectedDeviceAddress = null
            return readAudioDeviceInfoFallback(
                ts = ts,
                reason = "No active A2DP device connected",
            )
        }

        val deviceName = runCatching { activeDevice.name }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "Bluetooth"
        val deviceAddress = runCatching { activeDevice.address }.getOrNull().orEmpty()
        if (deviceAddress.isNotEmpty() && (deviceAddress != lastConnectedDeviceAddress)) {
            lastConnectedDeviceAddress = deviceAddress
            canWriteCodecConfig = true
        }
        val battery = BluetoothHiddenApiBridge.getBatteryLevel(activeDevice)
        val volume = runCatching { audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0 }.getOrElse { 0 }
        val maxVolume = runCatching { audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0 }.getOrElse { 0 }
        val deviceSnapshot = ConnectedA2dpDeviceSnapshot(
            name = deviceName,
            address = deviceAddress,
            batteryLevel = battery,
            mediaVolume = volume,
            mediaMaxVolume = maxVolume,
        )

        return when (val status = BluetoothHiddenApiBridge.getCodecStatus(proxy, activeDevice)) {
            is BridgeCodecStatusResult.Success -> {
                if ((status.currentConfig == null) && status.selectableCapabilities.isEmpty()) {
                    val fallbackRate = readFallbackA2dpSampleRate()
                    BluetoothAudioSnapshot(
                        device = deviceSnapshot,
                        currentConfig = fallbackRate?.let {
                            BluetoothCodecConfigSnapshot(sampleRate = it)
                        },
                        readSource = if (fallbackRate != null) {
                            ReadSource.AUDIO_DEVICE_INFO_ONLY
                        } else {
                            ReadSource.UNAVAILABLE
                        },
                        canReadCodecStatus = false,
                        canWriteCodecConfig = canWriteCodecConfig,
                        lastReadError = "Empty codec status from A2DP",
                        timestampMs = ts,
                    )
                } else {
                    BluetoothAudioSnapshot(
                        device = deviceSnapshot,
                        currentConfig = status.currentConfig,
                        selectableCapabilities = status.selectableCapabilities,
                        readSource = ReadSource.A2DP_HIDDEN_API,
                        canReadCodecStatus = status.currentConfig != null,
                        canWriteCodecConfig = canWriteCodecConfig,
                        lastReadError = null,
                        timestampMs = ts,
                    )
                }
            }

            is BridgeCodecStatusResult.Failure -> {
                if (status.isSecurityRestriction) {
                    canWriteCodecConfig = false
                }
                val fallbackRate = readFallbackA2dpSampleRate()
                PDLog.w(
                    PDLog.BLUETOOTH,
                    "A2DP_READ_FALLBACK",
                    "restricted=${status.isSecurityRestriction} err=${status.cause.message}",
                )
                BluetoothAudioSnapshot(
                    device = deviceSnapshot,
                    currentConfig = fallbackRate?.let {
                        BluetoothCodecConfigSnapshot(sampleRate = it)
                    },
                    readSource = if (fallbackRate != null) {
                        ReadSource.AUDIO_DEVICE_INFO_ONLY
                    } else {
                        ReadSource.UNAVAILABLE
                    },
                    canReadCodecStatus = false,
                    canWriteCodecConfig = !status.isSecurityRestriction && canWriteCodecConfig,
                    lastReadError = status.cause.message ?: status.cause.javaClass.simpleName,
                    timestampMs = ts,
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun applyCodecConfig(target: BluetoothCodecConfigSnapshot): CodecSwitchResult {
        if (!BluetoothPermissionHelper.hasConnectPermission(appContext)) {
            return CodecSwitchResult.Failed("Missing BLUETOOTH_CONNECT permission")
        }

        val proxy = getOrBindA2dpProxy()
            ?: return CodecSwitchResult.Failed("A2DP profile proxy unavailable")
        val device = BluetoothHiddenApiBridge.getActiveDevice(proxy)
            ?: return CodecSwitchResult.Failed("No active A2DP device connected")

        val normalizedTarget = normalizeTargetCodecSpecific(proxy, device, target)
        val deviceAddress = runCatching { device.address }.getOrNull()
        val changeWaiter = eventMonitor.registerCodecConfigChangeWaiter(deviceAddress)
        val changed = try {
            val writeError = BluetoothHiddenApiBridge.setCodecConfigPreference(proxy, device, normalizedTarget)
            if (writeError != null) {
                return classifyWriteError(normalizedTarget, writeError)
            }
            eventMonitor.awaitCodecConfigChanged(changeWaiter, CODEC_CHANGED_WAIT_TIMEOUT_MS)
        } finally {
            eventMonitor.unregisterCodecConfigChangeWaiter(changeWaiter)
        }
        if (!changed) {
            delay(CODEC_READBACK_SETTLE_MS)
        } else {
            delay(150L)
        }

        return verifyReadback(proxy, device, normalizedTarget)
    }

    override fun onAdapterDisabled() {
        closeA2dpProxyInternal(markReleased = false, clearDeviceTracking = true)
    }

    override fun release() {
        closeA2dpProxyInternal(markReleased = true, clearDeviceTracking = true)
    }

    // ═══ Private Helpers ═══

    private fun closeA2dpProxyInternal(markReleased: Boolean, clearDeviceTracking: Boolean) {
        val adapter = bluetoothAdapter
        val proxyToClose: BluetoothA2dp?
        synchronized(proxyLock) {
            if (markReleased) released = true
            proxyToClose = a2dpProxy
            a2dpProxy = null
            proxyBindingDeferred?.complete(null)
            proxyBindingDeferred = null
            if (clearDeviceTracking) {
                lastConnectedDeviceAddress = null
            }
        }
        if ((adapter != null) && (proxyToClose != null)) {
            runCatching { adapter.closeProfileProxy(BluetoothProfile.A2DP, proxyToClose) }
        }
    }

    private suspend fun getOrBindA2dpProxy(): BluetoothA2dp? {
        if (released) return null
        val adapter = bluetoothAdapter ?: return null
        if (!runCatching { adapter.isEnabled }.getOrElse { false }) {
            closeA2dpProxyInternal(markReleased = false, clearDeviceTracking = true)
            return null
        }
        a2dpProxy?.let { return it }

        val deferred = synchronized(proxyLock) {
            if (released) return null
            a2dpProxy?.let { return it }
            proxyBindingDeferred ?: CompletableDeferred<BluetoothA2dp?>().also { created ->
                proxyBindingDeferred = created
                val listener = object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                        if (profile != BluetoothProfile.A2DP) return
                        val a2dp = proxy as? BluetoothA2dp
                        var proxyToClose: BluetoothA2dp? = null
                        var extraPendingToComplete: CompletableDeferred<BluetoothA2dp?>? = null
                        synchronized(proxyLock) {
                            val adapterOff = !runCatching { adapter.isEnabled }.getOrElse { false }
                            if (released || adapterOff || (a2dpProxy != null)) {
                                proxyToClose = a2dp
                                if (proxyBindingDeferred === created) {
                                    proxyBindingDeferred = null
                                }
                            } else {
                                a2dpProxy = a2dp
                                canWriteCodecConfig = true
                                val currentPending = proxyBindingDeferred
                                proxyBindingDeferred = null
                                if ((currentPending != null) && (currentPending !== created)) {
                                    extraPendingToComplete = currentPending
                                }
                            }
                        }
                        val resolved = if (proxyToClose == null) a2dp else null
                        created.complete(resolved)
                        extraPendingToComplete?.complete(resolved)
                        if (proxyToClose != null) {
                            runCatching { adapter.closeProfileProxy(BluetoothProfile.A2DP, proxyToClose) }
                        }
                    }

                    override fun onServiceDisconnected(profile: Int) {
                        if (profile != BluetoothProfile.A2DP) return
                        synchronized(proxyLock) {
                            a2dpProxy = null
                            if (proxyBindingDeferred === created) {
                                proxyBindingDeferred = null
                            }
                        }
                        created.complete(null)
                    }
                }
                val started = runCatching {
                    adapter.getProfileProxy(appContext, listener, BluetoothProfile.A2DP)
                }.getOrElse { false }
                if (!started) {
                    created.complete(null)
                    proxyBindingDeferred = null
                }
            }
        }

        val bound = withTimeoutOrNull(PROFILE_BIND_TIMEOUT_MS) { deferred.await() }
        if (bound == null) {
            synchronized(proxyLock) {
                if (proxyBindingDeferred === deferred) {
                    proxyBindingDeferred = null
                }
            }
        }
        return bound
    }

    private fun normalizeTargetCodecSpecific(
        proxy: BluetoothA2dp,
        device: android.bluetooth.BluetoothDevice,
        target: BluetoothCodecConfigSnapshot,
    ): BluetoothCodecConfigSnapshot {
        if (!target.codecType.isHiResAutoMatchCodec) return target
        if (target.codecType == BtCodecType.LDAC) {
            if (target.ldacQuality != LdacQuality.UNCHANGED) {
                val sp1 = target.ldacQuality.codecSpecific1 ?: target.codecSpecific1
                return target.copy(codecSpecific1 = sp1)
            }
            val current = (BluetoothHiddenApiBridge.getCodecStatus(proxy, device) as? BridgeCodecStatusResult.Success)
                ?.currentConfig
                ?: return target
            return target.copy(
                codecSpecific1 = current.codecSpecific1,
                ldacQuality = if (current.codecType == BtCodecType.LDAC) current.ldacQuality else LdacQuality.UNCHANGED,
            )
        }
        val current = (BluetoothHiddenApiBridge.getCodecStatus(proxy, device) as? BridgeCodecStatusResult.Success)
            ?.currentConfig
        val sameLhdc = current?.codecType == BtCodecType.LHDC
        val preservedSp2 = if (target.codecSpecific2 != 0L || !sameLhdc) target.codecSpecific2 else current.codecSpecific2
        val preservedSp3 = if (target.codecSpecific3 != 0L || !sameLhdc) target.codecSpecific3 else current.codecSpecific3
        val preservedSp4 = if (target.codecSpecific4 != 0L || !sameLhdc) target.codecSpecific4 else current.codecSpecific4
        val baseSp1 = when {
            target.codecSpecific1 != 0L -> target.codecSpecific1
            sameLhdc -> current.codecSpecific1
            else -> 0L
        }
        if (target.ldacQuality != LdacQuality.UNCHANGED) {
            val version = BluetoothHiddenApiBridge.inferLhdcVersion(target.extendedCodecName ?: current?.extendedCodecName)
            val encodedSp1 = BluetoothHiddenApiBridge.encodeLhdcQuality(target.ldacQuality, baseSp1, version)
            return target.copy(
                codecSpecific1 = encodedSp1,
                codecSpecific2 = preservedSp2,
                codecSpecific3 = preservedSp3,
                codecSpecific4 = preservedSp4,
            )
        }
        return target.copy(
            codecSpecific1 = baseSp1,
            codecSpecific2 = preservedSp2,
            codecSpecific3 = preservedSp3,
            codecSpecific4 = preservedSp4,
            ldacQuality = if (sameLhdc) current.ldacQuality else LdacQuality.UNCHANGED,
        )
    }

    private fun classifyWriteError(
        target: BluetoothCodecConfigSnapshot,
        error: Throwable,
    ): CodecSwitchResult {
        val reason = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        return if (BluetoothHiddenApiBridge.isSystemRestrictionError(error)) {
            canWriteCodecConfig = false
            PDLog.w(PDLog.BLUETOOTH, "A2DP_WRITE_RESTRICTED", "reason=$reason")
            CodecSwitchResult.RestrictedBySystem(targetConfig = target, reason = reason)
        } else {
            PDLog.w(PDLog.BLUETOOTH, "A2DP_WRITE_FAIL", "reason=$reason", error)
            CodecSwitchResult.Failed(reason = reason, cause = error)
        }
    }

    private fun verifyReadback(
        proxy: BluetoothA2dp,
        device: android.bluetooth.BluetoothDevice,
        requested: BluetoothCodecConfigSnapshot,
    ): CodecSwitchResult {
        val status = BluetoothHiddenApiBridge.getCodecStatus(proxy, device)
        val actual = (status as? BridgeCodecStatusResult.Success)?.currentConfig
        if (actual == null) {
            val err = (status as? BridgeCodecStatusResult.Failure)?.cause
            val msg = err?.message ?: "Unable to verify codec status after write"
            return if (BluetoothHiddenApiBridge.isSystemRestrictionError(err)) {
                CodecSwitchResult.RestrictedBySystem(requested, msg)
            } else {
                CodecSwitchResult.Failed(msg, err)
            }
        }

        val mismatchReasons = buildMismatchReasons(requested, actual)
        if (mismatchReasons.isEmpty()) {
            canWriteCodecConfig = true
            PDLog.i(PDLog.BLUETOOTH, "A2DP_WRITE_APPLIED", "sig=${actual.signatureKey()}")
            return CodecSwitchResult.Applied(actual)
        }

        val reason = "Mismatch: ${mismatchReasons.joinToString(", ")}"
        PDLog.w(PDLog.BLUETOOTH, "A2DP_WRITE_MISMATCH", "req=${requested.signatureKey()} act=${actual.signatureKey()}")
        return CodecSwitchResult.PartiallyAppliedOrReverted(
            requested = requested,
            actual = actual,
            reason = reason,
        )
    }

    private fun buildMismatchReasons(
        requested: BluetoothCodecConfigSnapshot,
        actual: BluetoothCodecConfigSnapshot,
    ): List<String> = buildList {
        if (requested.codecType != actual.codecType) {
            add("codec ${requested.codecType} -> ${actual.codecType}")
        }
        if (requested.sampleRate != null && requested.sampleRate != actual.sampleRate) {
            add("rate ${requested.sampleRate.displayLabel} -> ${actual.sampleRate?.displayLabel ?: "?"}")
        }
        if (requested.bitsPerSample != null && requested.bitsPerSample != actual.bitsPerSample) {
            add("bits ${requested.bitsPerSample.displayLabel} -> ${actual.bitsPerSample?.displayLabel ?: "?"}")
        }
        if (requested.channelMode != null && requested.channelMode != actual.channelMode) {
            add("ch ${requested.channelMode.displayLabel} -> ${actual.channelMode?.displayLabel ?: "?"}")
        }
        if (requested.codecType.isHiResAutoMatchCodec &&
            requested.ldacQuality != LdacQuality.UNCHANGED &&
            requested.ldacQuality != actual.ldacQuality
        ) {
            add("quality ${requested.ldacQuality} -> ${actual.ldacQuality}")
        }
    }

    private fun readAudioDeviceInfoFallback(ts: Long, reason: String): BluetoothAudioSnapshot {
        val btDev = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.firstOrNull { it.isSink && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            ?: return BluetoothAudioSnapshot(
                readSource = ReadSource.UNAVAILABLE,
                canReadCodecStatus = false,
                canWriteCodecConfig = false,
                lastReadError = reason,
                timestampMs = ts,
            )
        val rate = btDev.sampleRates.maxOrNull()?.let(BtSampleRate::fromRateHz)
        val volume = runCatching { audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0 }.getOrElse { 0 }
        val maxVolume = runCatching { audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0 }.getOrElse { 0 }
        return BluetoothAudioSnapshot(
            device = ConnectedA2dpDeviceSnapshot(
                name = btDev.productName?.toString().orEmpty().ifBlank { "Bluetooth" },
                address = "",
                batteryLevel = null,
                mediaVolume = volume,
                mediaMaxVolume = maxVolume,
            ),
            currentConfig = rate?.let { BluetoothCodecConfigSnapshot(sampleRate = it) },
            readSource = ReadSource.AUDIO_DEVICE_INFO_ONLY,
            canReadCodecStatus = false,
            canWriteCodecConfig = false,
            lastReadError = reason,
            timestampMs = ts,
        )
    }

    private fun readFallbackA2dpSampleRate(): BtSampleRate? =
        audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.firstOrNull { it.isSink && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            ?.sampleRates
            ?.maxOrNull()
            ?.let(BtSampleRate::fromRateHz)
}
