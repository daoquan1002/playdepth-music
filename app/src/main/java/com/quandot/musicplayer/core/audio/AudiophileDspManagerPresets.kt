/** AudiophileDspManagerPresets — Preset CRUD, AutoEq import/export, backup hooks, and native sync helpers. */
package com.quandot.musicplayer.core.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

import com.quandot.musicplayer.core.common.PDLog

import com.quandot.musicplayer.core.model.AUDIOPHILE_MAX_PEQ_BANDS
import com.quandot.musicplayer.core.model.AudiophileDspCodec
import com.quandot.musicplayer.core.model.AudiophileDspConfig
import com.quandot.musicplayer.core.model.AutoEqParser
import com.quandot.musicplayer.core.model.BUILT_IN_DSP_PRESETS
import com.quandot.musicplayer.core.model.BUILT_IN_PEQ_PRESETS
import com.quandot.musicplayer.core.model.DspDeviceProfiles
import com.quandot.musicplayer.core.model.DspOutputDevice
import com.quandot.musicplayer.core.model.DspPreset
import com.quandot.musicplayer.core.model.EqMode
import com.quandot.musicplayer.core.model.GRAPHIC_EQ_MAX_GAIN_DB
import com.quandot.musicplayer.core.model.GRAPHIC_EQ_MIN_GAIN_DB
import com.quandot.musicplayer.core.model.RESPONSE_REF_SAMPLE_RATE
import com.quandot.musicplayer.core.model.sanitizeGraphicBands

// ═══ Presets & AutoEq Import / Export ═══
internal fun AudiophileDspManager.applyPresetImpl(preset: DspPreset) {
    if (preset.mode == EqMode.GRAPHIC) {
        applyGraphicPreset(preset)
    } else {
        applyParametricPreset(preset)
    }
}

internal fun AudiophileDspManager.applyGraphicPresetImpl(preset: DspPreset) {
    val gPreamp = preset.config.graphicPreampDb.coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB)
    val gBands = sanitizeGraphicBands(preset.config.graphicBands)
    updateConfig { cur ->
        cur.copy(
            graphicPreampDb = gPreamp,
            graphicBands = gBands,
            activeGraphicPresetId = preset.id,
        )
    }
}

internal fun AudiophileDspManager.applyParametricPresetImpl(preset: DspPreset) {
    updateConfig { cur ->
        cur.copy(
            parametricPreampDb = preset.config.parametricPreampDb,
            parametricBands = preset.config.parametricBands,
            activeParametricPresetId = preset.id,
        )
    }
}

internal fun AudiophileDspManager.selectCustomPresetSlotImpl(mode: EqMode) {
    updateConfig { cur ->
        if (mode == EqMode.GRAPHIC) {
            cur.copy(activeGraphicPresetId = null)
        } else {
            cur.copy(activeParametricPresetId = null)
        }
    }
}

internal fun AudiophileDspManager.saveCustomPresetImpl(name: String, mode: EqMode = _config.value.activeEqMode): DspPreset? {
    val cleanName = name.trim()
    if (cleanName.isEmpty()) return null
    val id = "user_${UUID.randomUUID()}"
    val preset: DspPreset
    val updatedProfiles: DspDeviceProfiles
    val connectedDevice: DspOutputDevice
    synchronized(stateLock) {
        val current = _config.value
        val snapshot = if (mode == EqMode.GRAPHIC) {
            current.copy(
                activeEqMode = EqMode.GRAPHIC,
                activeGraphicPresetId = id,
                activePresetId = id,
            ).sanitized()
        } else {
            current.copy(
                activeEqMode = EqMode.PARAMETRIC,
                activeParametricPresetId = id,
                activePresetId = id,
            ).sanitized()
        }
        preset = DspPreset(
            id = id,
            name = cleanName,
            isBuiltIn = false,
            mode = mode,
            config = snapshot,
        )
        val targetDevice = _selectedOutputDevice.value
        val updatedActive = if (mode == EqMode.GRAPHIC) {
            current.copy(activeGraphicPresetId = id)
        } else {
            current.copy(activeParametricPresetId = id)
        }.sanitized()
        updatedProfiles = _deviceProfiles.value.withConfig(targetDevice, updatedActive)
        _deviceProfiles.value = updatedProfiles
        _config.value = updatedActive
        connectedDevice = _connectedOutputDevice.value
    }
    _customPresets.update { it + preset }
    persistPresetsToDisk(_customPresets.value)
    persistProfilesImmediate(updatedProfiles, connectedDevice)
    return preset
}

internal fun AudiophileDspManager.deleteCustomPresetImpl(presetId: String) {
    _customPresets.update { list -> list.filterNot { it.id == presetId } }
    persistPresetsToDisk(_customPresets.value)
    val persistSnapshot = synchronized(stateLock) {
        val prevProfiles = _deviceProfiles.value
        var changed = false
        val cleanedProfiles = DspDeviceProfiles(
            DspOutputDevice.entries.associateWith { device ->
                val cfg = prevProfiles.configFor(device)
                if ((cfg.activeGraphicPresetId == presetId) || (cfg.activeParametricPresetId == presetId)) {
                    changed = true
                    cfg.copy(
                        activeGraphicPresetId = if (cfg.activeGraphicPresetId == presetId) null else cfg.activeGraphicPresetId,
                        activeParametricPresetId = if (cfg.activeParametricPresetId == presetId) null else cfg.activeParametricPresetId,
                    ).sanitized()
                } else {
                    cfg
                }
            },
        )
        if (changed) {
            _deviceProfiles.value = cleanedProfiles
            _config.value = cleanedProfiles.configFor(_selectedOutputDevice.value)
            cleanedProfiles to _connectedOutputDevice.value
        } else {
            null
        }
    }
    if (persistSnapshot != null) {
        persistChannel.trySend(persistSnapshot)
    }
}

internal fun AudiophileDspManager.importGraphicEqTextImpl(rawText: String, presetName: String? = null): AutoEqParser.GraphicSnapResult? {
    val parsed = AutoEqParser.parse(rawText) ?: return null
    val snapped = AutoEqParser.snapToGraphicEq(parsed)
    val cleanName = presetName?.trim()?.takeIf { it.isNotEmpty() }
    val newPresetId = if (cleanName != null) "user_${UUID.randomUUID()}" else null
    updateConfig { cur ->
        cur.copy(
            graphicPreampDb = snapped.preampDb,
            graphicBands = snapped.bands,
            activeGraphicPresetId = newPresetId,
        )
    }
    if ((cleanName != null) && (newPresetId != null)) {
        val preset = DspPreset(
            id = newPresetId,
            name = cleanName,
            isBuiltIn = false,
            mode = EqMode.GRAPHIC,
            config = _config.value.copy(
                activeEqMode = EqMode.GRAPHIC,
                activeGraphicPresetId = newPresetId,
                activePresetId = newPresetId,
            ).sanitized(),
        )
        _customPresets.update { it + preset }
        persistPresetsToDisk(_customPresets.value)
    }
    return snapped
}

internal fun AudiophileDspManager.importAutoEqTextImpl(rawText: String, presetName: String? = null): AutoEqParser.ParseResult? {
    val parsed = AutoEqParser.parse(rawText) ?: return null
    val cleanName = presetName?.trim()?.takeIf { it.isNotEmpty() }
    val newPresetId = if (cleanName != null) "user_${UUID.randomUUID()}" else null
    updateConfig { cur ->
        cur.copy(
            parametricPreampDb = parsed.preampDb,
            parametricBands = parsed.bands,
            activeParametricPresetId = newPresetId,
        )
    }
    if ((cleanName != null) && (newPresetId != null)) {
        val preset = DspPreset(
            id = newPresetId,
            name = cleanName,
            isBuiltIn = false,
            mode = EqMode.PARAMETRIC,
            config = _config.value.copy(
                activeEqMode = EqMode.PARAMETRIC,
                activeParametricPresetId = newPresetId,
                activePresetId = newPresetId,
            ).sanitized(),
        )
        _customPresets.update { it + preset }
        persistPresetsToDisk(_customPresets.value)
    }
    return parsed
}

internal fun AudiophileDspManager.exportGraphicEqTextImpl(): String {
    val cfg = _config.value
    return AutoEqParser.export(cfg.graphicPreampDb, cfg.graphicBands)
}

internal fun AudiophileDspManager.exportParametricEqTextImpl(): String {
    val cfg = _config.value
    return AutoEqParser.export(cfg.parametricPreampDb, cfg.parametricBands)
}

internal fun AudiophileDspManager.exportAutoEqTextImpl(): String = AutoEqParser.export(_config.value)

internal fun AudiophileDspManager.allPresetsImpl(): List<DspPreset> = BUILT_IN_DSP_PRESETS + BUILT_IN_PEQ_PRESETS + _customPresets.value

internal fun AudiophileDspManager.allPresetsForModeImpl(mode: EqMode): List<DspPreset> {
    val builtIn = if (mode == EqMode.GRAPHIC) BUILT_IN_DSP_PRESETS else BUILT_IN_PEQ_PRESETS
    return builtIn + _customPresets.value.filter { it.mode == mode }
}

// ═══ Backup / Restore Hooks ═══
internal fun AudiophileDspManager.restoreFromBackupImpl(
    configObj: JSONObject?,
    customPresetsArr: JSONArray?,
    profilesObj: JSONObject? = null,
): DspBackupRestoreStats {
    var presetsCount = 0
    if (customPresetsArr != null) {
        val restoredPresets = AudiophileDspCodec.presetsFromJson(customPresetsArr)
        _customPresets.value = restoredPresets
        persistPresetsToDisk(restoredPresets)
        presetsCount = restoredPresets.size
    }
    var profilesRestored = false
    if (profilesObj != null) {
        val restoredProfiles = AudiophileDspCodec.profilesFromJson(
            obj = profilesObj,
            legacyFallbackObj = configObj,
            legacySeedDevice = _connectedOutputDevice.value,
        )
        applyRestoredProfiles(restoredProfiles)
        profilesRestored = true
    } else if (configObj != null) {
        val restoredCfg = AudiophileDspCodec.configFromJson(configObj)
        applyRestoredConfig(restoredCfg)
        profilesRestored = true
    }
    return DspBackupRestoreStats(
        profilesRestored = profilesRestored,
        customPresetsCount = presetsCount,
    )
}

internal fun AudiophileDspManager.applyRestoredProfilesImpl(restored: DspDeviceProfiles) {
    val sanitizedMap = DspOutputDevice.entries.associateWith { device ->
        sanitizeForDevice(device, restored.configFor(device))
    }
    val clean = DspDeviceProfiles(sanitizedMap).sanitized()
    val connected: DspOutputDevice
    val connectedCfg: AudiophileDspConfig
    synchronized(stateLock) {
        connected = _connectedOutputDevice.value
        val selected = _selectedOutputDevice.value
        _deviceProfiles.value = clean
        _config.value = clean.configFor(selected)
        connectedCfg = clean.configFor(connected)
    }
    applyNativeProcessingState(connectedCfg)
    persistProfilesImmediate(clean, connected)
}

internal fun AudiophileDspManager.applyRestoredConfigImpl(restored: AudiophileDspConfig) {
    val targetDevice: DspOutputDevice
    val clean: AudiophileDspConfig
    val updatedProfiles: DspDeviceProfiles
    synchronized(stateLock) {
        targetDevice = _connectedOutputDevice.value
        clean = sanitizeForDevice(targetDevice, restored.sanitized())
        updatedProfiles = _deviceProfiles.value.withConfig(targetDevice, clean)
        _deviceProfiles.value = updatedProfiles
        if (_selectedOutputDevice.value == targetDevice) {
            _config.value = clean
        }
    }
    applyNativeProcessingState(clean)
    persistProfilesImmediate(updatedProfiles, targetDevice)
}

// ═══ Private Helpers ═══
internal fun AudiophileDspManager.updateConfig(transform: (AudiophileDspConfig) -> AudiophileDspConfig) {
    val selectedDevice: DspOutputDevice
    val connectedDevice: DspOutputDevice
    val next: AudiophileDspConfig
    val updatedProfiles: DspDeviceProfiles
    synchronized(stateLock) {
        selectedDevice = _selectedOutputDevice.value
        connectedDevice = _connectedOutputDevice.value
        val current = _deviceProfiles.value.configFor(selectedDevice)
        next = transform(current).sanitized()
        if (next == current) return

        updatedProfiles = _deviceProfiles.value.withConfig(selectedDevice, next)
        _deviceProfiles.value = updatedProfiles
        _config.value = next
    }

    ensurePipelines()
    persistChannel.trySend(updatedProfiles to connectedDevice)
    if (selectedDevice == connectedDevice) {
        applyNativeProcessingState(next)
    }
}

internal fun AudiophileDspManager.applyNativeProcessingState(connectedConfig: AudiophileDspConfig) {
    val activeNow = connectedConfig.hasActiveProcessing()
    val flipped = (lastActiveProcessing.getAndSet(activeNow) != activeNow)
    _isProcessingActive.value = activeNow

    ensurePipelines()
    nativeSyncChannel.trySend(connectedConfig)

    if (flipped) {
        PDLog.i(PDLog.USB_DAC, "AUDIOPHILE_DSP_STATE", "device=${_connectedOutputDevice.value} active=$activeNow")
        transitionListeners.forEach { it(activeNow) }
    }
}

internal fun AudiophileDspManager.ensurePipelines() {
    if (!pipelinesStarted.compareAndSet(false, true)) return
    scope.launch {
        val iterator = nativeSyncChannel.iterator()
        while (iterator.hasNext()) {
            iterator.next()
            synchronized(nativePushLock) {
                val (connectedDevice, connectedCfg) = synchronized(stateLock) {
                    val dev = _connectedOutputDevice.value
                    dev to _deviceProfiles.value.configFor(dev)
                }
                pushConfigToNativeLocked(connectedDevice, connectedCfg)
            }
        }
    }
    scope.launch {
        for (snapshot in persistChannel) {
            delay(DSP_PERSIST_DEBOUNCE_MS)
            var latest = snapshot
            while (true) {
                latest = persistChannel.tryReceive().getOrNull() ?: break
            }
            persistProfilesImmediate(latest.first, latest.second)
        }
    }
    scope.launch {
        UsbDacManager.state
            .map { it.status == UsbDacStatus.STREAMING || it.status == UsbDacStatus.PAUSED || it.status == UsbDacStatus.READY }
            .distinctUntilChanged()
            .collect {
                refreshConnectedOutputDevice()
            }
    }
    scope.launch {
        UsbDacManager.state
            .map { it.activeSampleRate }
            .distinctUntilChanged()
            .collect { rate ->
                if (rate <= 0) return@collect
                val connectedCfg = _deviceProfiles.value.configFor(_connectedOutputDevice.value)
                if ((connectedCfg.activeEqMode == EqMode.GRAPHIC) && connectedCfg.hasPeqActive()) {
                    nativeSyncChannel.trySend(connectedCfg)
                }
            }
    }
}

internal fun AudiophileDspManager.readMediaVolumeNormalized(ctx: Context): Float {
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 1.0f
    val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVol)
    return curVol.toFloat() / maxVol.toFloat()
}

internal fun AudiophileDspManager.registerMediaVolumeReceiver(ctx: Context) {
    if (volumeReceiver != null) return
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != "android.media.VOLUME_CHANGED_ACTION") return
            val streamType = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
            if (streamType != AudioManager.STREAM_MUSIC) return
            val nextVol = readMediaVolumeNormalized(ctx)
            if (kotlin.math.abs(nextVol - currentMediaVolumeNormalized) < 0.005f) return
            currentMediaVolumeNormalized = nextVol
        }
    }
    runCatching {
        ContextCompat.registerReceiver(
            ctx,
            receiver,
            IntentFilter("android.media.VOLUME_CHANGED_ACTION"),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }.onSuccess {
        volumeReceiver = receiver
    }.onFailure { err ->
        PDLog.w(PDLog.PLAYBACK, "VOL_RECEIVER_REG_ERR", "err=${err.message}")
    }
}

internal fun AudiophileDspManager.unregisterMediaVolumeReceiver(ctx: Context) {
    val receiver = volumeReceiver ?: return
    volumeReceiver = null
    runCatching { ctx.unregisterReceiver(receiver) }
}

internal fun AudiophileDspManager.registerOutputDeviceCallback(ctx: Context) {
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
    if (outputDeviceCallback != null) return
    val cb = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshConnectedOutputDevice()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshConnectedOutputDevice()
        }
    }
    outputDeviceCallback = cb
    runCatching {
        am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
    }
}

internal fun AudiophileDspManager.detectConnectedOutputDevice(ctx: Context): DspOutputDevice {
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    val sinkTypes = runCatching {
        am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.asSequence()
            ?.filter { it.isSink }
            ?.map { it.type }
            ?.toList()
            .orEmpty()
    }.getOrDefault(emptyList())
    return classifyDspOutputDevice(
        sinkDeviceTypes = sinkTypes,
        isUsbDirectReady = UsbDacManager.isDirectReady(checkNativeDisconnect = false),
    )
}

internal fun AudiophileDspManager.pushConfigToNativeSync(cfg: AudiophileDspConfig) {
    synchronized(nativePushLock) {
        val connectedDevice = synchronized(stateLock) { _connectedOutputDevice.value }
        pushConfigToNativeLocked(connectedDevice, cfg)
    }
}

internal fun AudiophileDspManager.pushConfigToNativeLocked(
    connectedDevice: DspOutputDevice,
    cfg: AudiophileDspConfig,
) {
    if (!UsbDacNative.isLibraryLoaded) return
    val c = cfg.sanitized()
    val activeSampleRateHz = UsbDacManager.state.value.activeSampleRate
        .takeIf { it > 0 }
        ?.toDouble()
        ?: RESPONSE_REF_SAMPLE_RATE
    val (effectivePreampDb, effectiveBands) = if (c.activeEqMode == EqMode.GRAPHIC) {
        val resolved = c.resolveEffectiveGraphicEq(activeSampleRateHz)
        resolved.preampDb to resolved.bands
    } else {
        c.parametricPreampDb to c.parametricBands
    }
    val en = BooleanArray(AUDIOPHILE_MAX_PEQ_BANDS) { i -> effectiveBands[i].enabled }
    val types = IntArray(AUDIOPHILE_MAX_PEQ_BANDS) { i -> effectiveBands[i].type.nativeCode }
    val freqs = FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { i -> effectiveBands[i].freqHz }
    val gains = FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { i -> effectiveBands[i].gainDb }
    val qs = FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { i -> effectiveBands[i].q }

    val isSpeakerRoute = connectedDevice == DspOutputDevice.SPEAKER
    val safeCrossfeed = c.crossfeedEnabled && !isSpeakerRoute
    val safeCompressor = c.compressorEnabled && !isSpeakerRoute
    val safeSurround = c.surroundEnabled && !isSpeakerRoute

    UsbDacNative.nativeSetUserDspConfig(
        masterEnabled = c.masterEnabled,
        peqEnabled = c.peqEnabled,
        preampDb = effectivePreampDb,
        bandEnabled = en,
        bandTypes = types,
        bandFreqs = freqs,
        bandGains = gains,
        bandQs = qs,
        crossfeedEnabled = safeCrossfeed,
        crossfeedCutoffHz = c.crossfeedCutoffHz,
        crossfeedFeedDb = c.crossfeedFeedDb,
        balanceDb = c.balanceDb,
        monoFoldDown = c.monoFoldDown,
        swapChannels = c.swapChannels,
        invertPhase = c.invertPhase,
        limiterEnabled = c.limiterEnabled,
        compressorEnabled = safeCompressor,
        compressorAttackMs = c.compressorAttackMs,
        compressorReleaseMs = c.compressorReleaseMs,
        compressorRatio = c.compressorRatio,
        compressorFreqHz = c.compressorFreqHz,
        compressorThresholdDb = c.compressorThresholdDb,
        compressorGainDb = c.compressorGainDb,
        outputDeviceCode = connectedDevice.nativeCode,
        mediaVolumeNormalized = if (currentMediaVolumeNormalized.isFinite()) {
            currentMediaVolumeNormalized.coerceIn(0f, 1f)
        } else {
            1.0f
        },
        surroundEnabled = safeSurround,
        surroundPreset = c.surroundPreset.nativeCode,
        surroundWidth = c.surroundWidth,
    )
    if (UsbDacManager.isDirectReady()) {
        UsbDacManager.refreshStreamTelemetry()
    }
}

internal fun AudiophileDspManager.persistProfilesImmediate(
    profiles: DspDeviceProfiles,
    connectedDevice: DspOutputDevice,
) {
    val ctx = appContext ?: return
    val profilesJson = AudiophileDspCodec.encodeDeviceProfilesString(profiles)
    val connectedConfigJson = AudiophileDspCodec.encodeConfigString(profiles.configFor(connectedDevice))
    ctx.getSharedPreferences(DSP_PREFS_NAME, Context.MODE_PRIVATE).edit {
        putString(KEY_AUDIOPHILE_DSP_PROFILES, profilesJson)
        putString(KEY_AUDIOPHILE_DSP_CONFIG, connectedConfigJson)
    }
}

internal fun AudiophileDspManager.persistPresetsToDisk(presets: List<DspPreset>) {
    val ctx = appContext ?: return
    val json = AudiophileDspCodec.encodePresetsString(presets)
    ctx.getSharedPreferences(DSP_PREFS_NAME, Context.MODE_PRIVATE).edit {
        putString(KEY_AUDIOPHILE_DSP_PRESETS, json)
    }
}
