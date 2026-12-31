/** CodecControlBackend — Contract for reading and switching Bluetooth A2DP codec configurations. */
package com.quandot.musicplayer.core.bluetooth.backend

import com.quandot.musicplayer.core.bluetooth.model.BluetoothAudioSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.CodecSwitchResult

// ═══ Backend Contract ═══
interface CodecControlBackend {
    suspend fun readSnapshot(): BluetoothAudioSnapshot
    suspend fun applyCodecConfig(target: BluetoothCodecConfigSnapshot): CodecSwitchResult
    fun resetWriteCapability() {}
    fun onAdapterDisabled() {}
    fun release()
}
