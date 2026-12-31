/** BluetoothA2dpEventMonitor — Dynamic BroadcastReceiver for A2DP codec, active device, and link events. */
package com.quandot.musicplayer.core.bluetooth.monitor

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeoutOrNull

import com.quandot.musicplayer.core.common.PDLog

// ═══ Constants ═══
private const val ACTION_CODEC_CONFIG_CHANGED =
    "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
private const val ACTION_ACTIVE_DEVICE_CHANGED =
    "android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED"
private const val ACTION_BATTERY_LEVEL_CHANGED =
    "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"

// ═══ Events ═══
sealed interface BluetoothA2dpEvent {
    data object CodecConfigChanged : BluetoothA2dpEvent
    data object ActiveDeviceChanged : BluetoothA2dpEvent
    data class ConnectionStateChanged(val state: Int) : BluetoothA2dpEvent
    data class AdapterStateChanged(val state: Int) : BluetoothA2dpEvent
    data object BatteryLevelChanged : BluetoothA2dpEvent
}

private class CodecChangeWaiter(
    val expectedDeviceAddress: String?,
    val deferred: CompletableDeferred<Boolean>,
)

// ═══ Event Monitor ═══
class BluetoothA2dpEventMonitor(context: Context) {

    private val appContext = context.applicationContext
    private val registerLock = Any()

    @Volatile
    private var registered = false

    private val _events = MutableSharedFlow<BluetoothA2dpEvent>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<BluetoothA2dpEvent> = _events.asSharedFlow()

    private val codecChangeWaiters = CopyOnWriteArrayList<CodecChangeWaiter>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                ACTION_CODEC_CONFIG_CHANGED -> {
                    val deviceAddress = extractDeviceAddress(intent)
                    PDLog.d(PDLog.BLUETOOTH, "A2DP_EVT_CODEC_CHANGED")
                    notifyCodecChangeWaiters(deviceAddress)
                    _events.tryEmit(BluetoothA2dpEvent.CodecConfigChanged)
                }
                ACTION_ACTIVE_DEVICE_CHANGED -> {
                    PDLog.d(PDLog.BLUETOOTH, "A2DP_EVT_ACTIVE_DEVICE")
                    _events.tryEmit(BluetoothA2dpEvent.ActiveDeviceChanged)
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothProfile.EXTRA_STATE,
                        BluetoothProfile.STATE_DISCONNECTED,
                    )
                    PDLog.d(PDLog.BLUETOOTH, "A2DP_EVT_CONN_STATE") { "state=$state" }
                    _events.tryEmit(BluetoothA2dpEvent.ConnectionStateChanged(state))
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR,
                    )
                    PDLog.d(PDLog.BLUETOOTH, "A2DP_EVT_ADAPTER_STATE") { "state=$state" }
                    _events.tryEmit(BluetoothA2dpEvent.AdapterStateChanged(state))
                }
                ACTION_BATTERY_LEVEL_CHANGED -> {
                    PDLog.d(PDLog.BLUETOOTH, "A2DP_EVT_BATTERY_CHANGED")
                    _events.tryEmit(BluetoothA2dpEvent.BatteryLevelChanged)
                }
            }
        }
    }

    fun start() {
        synchronized(registerLock) {
            if (registered) return
            val filter = IntentFilter().apply {
                addAction(ACTION_CODEC_CONFIG_CHANGED)
                addAction(ACTION_ACTIVE_DEVICE_CHANGED)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(ACTION_BATTERY_LEVEL_CHANGED)
            }
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED,
                )
                registered = true
            }.onFailure { err ->
                PDLog.w(PDLog.BLUETOOTH, "A2DP_MONITOR_REG_FAIL", "err=${err.message}")
            }
        }
    }

    fun stop() {
        synchronized(registerLock) {
            if (!registered) return
            runCatching { appContext.unregisterReceiver(receiver) }
            registered = false
            codecChangeWaiters.forEach { it.deferred.complete(false) }
            codecChangeWaiters.clear()
        }
    }

    fun registerCodecConfigChangeWaiter(
        expectedDeviceAddress: String? = null,
    ): CompletableDeferred<Boolean> {
        val deferred = CompletableDeferred<Boolean>()
        codecChangeWaiters.add(CodecChangeWaiter(expectedDeviceAddress, deferred))
        return deferred
    }

    fun unregisterCodecConfigChangeWaiter(waiter: CompletableDeferred<Boolean>) {
        codecChangeWaiters.removeAll { it.deferred === waiter }
    }

    suspend fun awaitCodecConfigChanged(
        waiter: CompletableDeferred<Boolean>,
        timeoutMs: Long = 1_500L,
    ): Boolean = try {
        withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
    } finally {
        unregisterCodecConfigChangeWaiter(waiter)
    }

    suspend fun awaitCodecConfigChanged(timeoutMs: Long = 1_500L): Boolean {
        val waiter = registerCodecConfigChangeWaiter()
        return awaitCodecConfigChanged(waiter, timeoutMs)
    }

    private fun notifyCodecChangeWaiters(eventAddress: String?) {
        for (entry in codecChangeWaiters) {
            val expected = entry.expectedDeviceAddress
            val matches = expected.isNullOrEmpty() ||
                eventAddress.isNullOrEmpty() ||
                expected.equals(eventAddress, ignoreCase = true)
            if (matches) {
                entry.deferred.complete(true)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun extractDeviceAddress(intent: Intent): String? = runCatching {
        IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.address
    }.getOrNull()
}
