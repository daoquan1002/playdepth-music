/** BluetoothA2dpEventMonitor — Dynamic BroadcastReceiver for A2DP codec, active device, and link events. */
package com.quandot.musicplayer.core.bluetooth.monitor

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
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

// ═══ Events ═══
sealed interface BluetoothA2dpEvent {
    data object CodecConfigChanged : BluetoothA2dpEvent
    data object ActiveDeviceChanged : BluetoothA2dpEvent
    data class ConnectionStateChanged(val state: Int) : BluetoothA2dpEvent
}

// ═══ Event Monitor ═══
class BluetoothA2dpEventMonitor(context: Context) {

    private val appContext = context.applicationContext
    private var registered = false

    private val _events = MutableSharedFlow<BluetoothA2dpEvent>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<BluetoothA2dpEvent> = _events.asSharedFlow()

    private val codecChangeWaiters = CopyOnWriteArrayList<CompletableDeferred<Boolean>>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                ACTION_CODEC_CONFIG_CHANGED -> {
                    PDLog.d(PDLog.BLUETOOTH, "A2DP_EVT_CODEC_CHANGED")
                    notifyCodecChangeWaiters()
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
            }
        }
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_CODEC_CONFIG_CHANGED)
            addAction(ACTION_ACTIVE_DEVICE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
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

    fun stop() {
        if (!registered) return
        runCatching { appContext.unregisterReceiver(receiver) }
        registered = false
        codecChangeWaiters.forEach { it.complete(false) }
        codecChangeWaiters.clear()
    }

    fun registerCodecConfigChangeWaiter(): CompletableDeferred<Boolean> =
        CompletableDeferred<Boolean>().also { codecChangeWaiters.add(it) }

    fun unregisterCodecConfigChangeWaiter(waiter: CompletableDeferred<Boolean>) {
        codecChangeWaiters.remove(waiter)
    }

    suspend fun awaitCodecConfigChanged(
        waiter: CompletableDeferred<Boolean>,
        timeoutMs: Long = 1_500L,
    ): Boolean = try {
        withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
    } finally {
        codecChangeWaiters.remove(waiter)
    }

    suspend fun awaitCodecConfigChanged(timeoutMs: Long = 1_500L): Boolean {
        val waiter = registerCodecConfigChangeWaiter()
        return awaitCodecConfigChanged(waiter, timeoutMs)
    }

    private fun notifyCodecChangeWaiters() {
        for (waiter in codecChangeWaiters) {
            waiter.complete(true)
        }
    }
}
