/** AudiophileDspManager — Process-wide state, preset storage, and conflated native sync for PlayDepth DSP. */
package com.quandot.musicplayer.core.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.Process
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

import com.quandot.musicplayer.core.common.PDLog

import com.quandot.musicplayer.core.model.AUDIOPHILE_MAX_PEQ_BANDS
import com.quandot.musicplayer.core.model.AudiophileDspCodec
import com.quandot.musicplayer.core.model.AudiophileDspConfig
import com.quandot.musicplayer.core.model.AutoEqParser
import com.quandot.musicplayer.core.model.BiquadFrequencyResponse
import com.quandot.musicplayer.core.model.COMP_DEFAULT_ATTACK_MS
import com.quandot.musicplayer.core.model.COMP_DEFAULT_FREQ_HZ
import com.quandot.musicplayer.core.model.COMP_DEFAULT_GAIN_DB
import com.quandot.musicplayer.core.model.COMP_DEFAULT_RATIO
import com.quandot.musicplayer.core.model.COMP_DEFAULT_RELEASE_MS
import com.quandot.musicplayer.core.model.COMP_DEFAULT_THRESHOLD_DB
import com.quandot.musicplayer.core.model.CrossfeedPreset
import com.quandot.musicplayer.core.model.DspDeviceProfiles
import com.quandot.musicplayer.core.model.DspOutputDevice
import com.quandot.musicplayer.core.model.DspPreset
import com.quandot.musicplayer.core.model.EqMode
import com.quandot.musicplayer.core.model.GRAPHIC_EQ_FREQS_HZ
import com.quandot.musicplayer.core.model.GRAPHIC_EQ_MAX_GAIN_DB
import com.quandot.musicplayer.core.model.GRAPHIC_EQ_MIN_GAIN_DB
import com.quandot.musicplayer.core.model.GRAPHIC_EQ_Q
import com.quandot.musicplayer.core.model.PRESET_ID_FLAT
import com.quandot.musicplayer.core.model.PRESET_ID_PEQ_FLAT
import com.quandot.musicplayer.core.model.PeqBand
import com.quandot.musicplayer.core.model.PeqFilterType
import com.quandot.musicplayer.core.model.SURROUND_DEFAULT_WIDTH
import com.quandot.musicplayer.core.model.SurroundPreset
import com.quandot.musicplayer.core.model.defaultFlatPeqBands
import com.quandot.musicplayer.core.model.sanitizeGraphicBands

// ═══ Constants ═══
internal const val DSP_PREFS_NAME = "music_playback_prefs"
internal const val KEY_AUDIOPHILE_DSP_CONFIG = "audiophile_dsp_config_json"
internal const val KEY_AUDIOPHILE_DSP_PROFILES = "audiophile_dsp_device_profiles_json"
internal const val KEY_AUDIOPHILE_DSP_PRESETS = "audiophile_dsp_custom_presets_json"
internal const val DSP_PERSIST_DEBOUNCE_MS = 220L

/**
 * Pure route classifier mapping connected Android sink [AudioDeviceInfo] types and USB Direct
 * readiness into the 4 independent Equalizer device profiles (USB DAC > Bluetooth > Wired > Speaker).
 */
internal fun classifyDspOutputDevice(
    sinkDeviceTypes: Collection<Int>,
    isUsbDirectReady: Boolean,
): DspOutputDevice {
    if (isUsbDirectReady) return DspOutputDevice.USB_DAC
    val hasUsb = sinkDeviceTypes.any { t ->
        (t == AudioDeviceInfo.TYPE_USB_HEADSET) || (t == AudioDeviceInfo.TYPE_USB_DEVICE)
    }
    if (hasUsb) return DspOutputDevice.USB_DAC

    val hasBluetooth = sinkDeviceTypes.any { t ->
        (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) ||
            (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) ||
            ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) &&
                ((t == AudioDeviceInfo.TYPE_BLE_HEADSET) || (t == AudioDeviceInfo.TYPE_BLE_SPEAKER))) ||
            ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) &&
                (t == AudioDeviceInfo.TYPE_BLE_BROADCAST))
    }
    if (hasBluetooth) return DspOutputDevice.BLUETOOTH

    val hasWired = sinkDeviceTypes.any { t ->
        (t == AudioDeviceInfo.TYPE_WIRED_HEADSET) ||
            (t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) ||
            (t == AudioDeviceInfo.TYPE_LINE_ANALOG) ||
            (t == AudioDeviceInfo.TYPE_LINE_DIGITAL) ||
            (t == AudioDeviceInfo.TYPE_AUX_LINE)
    }
    if (hasWired) return DspOutputDevice.WIRED_HEADPHONES

    return DspOutputDevice.SPEAKER
}

// ═══ Backup Restore Stats ═══
data class DspBackupRestoreStats(
    val profilesRestored: Boolean = false,
    val customPresetsCount: Int = 0,
)

// ═══ DSP Manager Singleton ═══
object AudiophileDspManager {
    internal val _deviceProfiles = MutableStateFlow(DspDeviceProfiles())
    val deviceProfiles: StateFlow<DspDeviceProfiles> = _deviceProfiles.asStateFlow()

    internal val _connectedOutputDevice = MutableStateFlow(DspOutputDevice.SPEAKER)
    val connectedOutputDevice: StateFlow<DspOutputDevice> = _connectedOutputDevice.asStateFlow()

    internal val _selectedOutputDevice = MutableStateFlow(DspOutputDevice.SPEAKER)
    val selectedOutputDevice: StateFlow<DspOutputDevice> = _selectedOutputDevice.asStateFlow()

    /** Reflects the profile of [selectedOutputDevice] for the Equalizer UI screens. */
    internal val _config = MutableStateFlow(AudiophileDspConfig())
    val config: StateFlow<AudiophileDspConfig> = _config.asStateFlow()

    internal val _customPresets = MutableStateFlow<List<DspPreset>>(emptyList())
    val customPresets: StateFlow<List<DspPreset>> = _customPresets.asStateFlow()

    internal val _isProcessingActive = MutableStateFlow(false)
    val isProcessingActiveState: StateFlow<Boolean> = _isProcessingActive.asStateFlow()

    internal val transitionListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private val dspExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                r.run()
            },
            "AudiophileDspCtrl",
        ).apply { isDaemon = true }
    }
    internal val scope = CoroutineScope(
        SupervisorJob() + dspExecutor.asCoroutineDispatcher() + CoroutineExceptionHandler { _, t ->
            PDLog.e(PDLog.PLAYBACK, "DSP_COROUTINE_ERR", "err=${t.message}", t)
        },
    )
    internal val nativeSyncChannel = Channel<AudiophileDspConfig>(Channel.CONFLATED)
    internal val persistChannel = Channel<Pair<DspDeviceProfiles, DspOutputDevice>>(Channel.CONFLATED)
    internal val pipelinesStarted = AtomicBoolean(false)
    internal var outputDeviceCallback: AudioDeviceCallback? = null
    internal var volumeReceiver: BroadcastReceiver? = null

    internal val stateLock = Any()
    internal val nativePushLock = Any()

    @Volatile
    internal var currentMediaVolumeNormalized: Float = 1.0f

    @Volatile
    internal var appContext: Context? = null

    internal val lastActiveProcessing = AtomicBoolean(false)

    private val initStarted = AtomicBoolean(false)
    private val initCompleted = AtomicBoolean(false)
    private val initCompletedLatch = CountDownLatch(1)
    private val hydrationLock = Any()

    // ═══ Lifecycle & Sync ═══
    /**
     * Captures application context and schedules DSP preference hydration + native sync on
     * [dspExecutor] so main-thread cold start never blocks on JSON parsing or JNI/Binder calls.
     */
    fun init(context: Context) {
        val ctx = context.applicationContext
        if (appContext == null) {
            appContext = ctx
        }
        if (initCompleted.get()) return
        if (initStarted.compareAndSet(false, true)) {
            dspExecutor.execute {
                hydrateSync(ctx)
            }
        }
    }

    /**
     * Synchronously hydrates DSP state on worker/IO callers and releases [initCompletedLatch].
     */
    fun initSync(context: Context) {
        val ctx = context.applicationContext
        if (appContext == null) {
            appContext = ctx
        }
        if (initCompleted.get()) return
        initStarted.set(true)
        hydrateSync(ctx)
    }

    /**
     * Awaits background DSP initialization from worker or playback threads. Never call on Main.
     */
    fun awaitInitialized(timeoutMs: Long = 2_000L): Boolean {
        if (initCompleted.get()) return true
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return false
        return runCatching { initCompletedLatch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    private fun hydrateSync(ctx: Context) {
        synchronized(hydrationLock) {
            if (initCompleted.get()) return
            try {
                UsbDacNative.ensureLoaded()
                val prefs = ctx.getSharedPreferences(DSP_PREFS_NAME, Context.MODE_PRIVATE)

                val detectedDevice = detectConnectedOutputDevice(ctx)
                val legacyConfig = AudiophileDspCodec.decodeConfigString(
                    prefs.getString(KEY_AUDIOPHILE_DSP_CONFIG, null),
                )
                val loadedProfiles = AudiophileDspCodec.decodeDeviceProfilesString(
                    raw = prefs.getString(KEY_AUDIOPHILE_DSP_PROFILES, null),
                    legacyFallbackConfig = legacyConfig,
                    legacySeedDevice = detectedDevice,
                )
                val loadedPresets = AudiophileDspCodec.decodePresetsString(
                    prefs.getString(KEY_AUDIOPHILE_DSP_PRESETS, null),
                )

                val activeCfg: AudiophileDspConfig
                val activeNow: Boolean
                val flipped: Boolean
                synchronized(stateLock) {
                    _connectedOutputDevice.value = detectedDevice
                    _selectedOutputDevice.value = detectedDevice
                    _deviceProfiles.value = loadedProfiles
                    _customPresets.value = loadedPresets
                    activeCfg = sanitizeForDevice(detectedDevice, loadedProfiles.configFor(detectedDevice))
                    _config.value = activeCfg

                    activeNow = activeCfg.hasActiveProcessing()
                    flipped = lastActiveProcessing.getAndSet(activeNow) != activeNow
                    _isProcessingActive.value = activeNow
                }

                registerOutputDeviceCallback(ctx)
                registerMediaVolumeReceiver(ctx)
                currentMediaVolumeNormalized = readMediaVolumeNormalized(ctx)
                ensurePipelines()
                pushConfigToNativeSync(activeCfg)
                if (flipped) {
                    transitionListeners.forEach { it(activeNow) }
                }
            } finally {
                initCompleted.set(true)
                initCompletedLatch.countDown()
            }
        }
    }

    /**
     * Switches which device profile is being viewed/edited in the Equalizer UI without affecting
     * the currently playing [connectedOutputDevice] audio path.
     */
    fun selectOutputDevice(device: DspOutputDevice) {
        synchronized(stateLock) {
            if (_selectedOutputDevice.value == device) return
            _selectedOutputDevice.value = device
            _config.value = sanitizeForDevice(device, _deviceProfiles.value.configFor(device))
        }
    }

    /**
     * Re-evaluates the connected physical audio route and switches the active native DSP profile
     * (and UI selection) if the physical output device changed.
     */
    fun refreshConnectedOutputDevice(syncNativeImmediately: Boolean = false) {
        val ctx = appContext ?: return
        val detected = detectConnectedOutputDevice(ctx)
        val prevConnected: DspOutputDevice
        val activeCfg: AudiophileDspConfig
        val persistSnapshot: Pair<DspDeviceProfiles, DspOutputDevice>?
        val changed: Boolean
        synchronized(stateLock) {
            prevConnected = _connectedOutputDevice.value
            changed = detected != prevConnected
            if (!changed && !syncNativeImmediately) return

            val storedCfg = _deviceProfiles.value.configFor(detected)
            activeCfg = sanitizeForDevice(detected, storedCfg)
            if (changed) {
                _connectedOutputDevice.value = detected
                _selectedOutputDevice.value = detected
                _config.value = activeCfg
                persistSnapshot = if (
                    detected == DspOutputDevice.SPEAKER &&
                    (storedCfg.crossfeedEnabled || storedCfg.surroundEnabled || storedCfg.compressorEnabled)
                ) {
                    val updatedProfiles = _deviceProfiles.value.withConfig(detected, activeCfg)
                    _deviceProfiles.value = updatedProfiles
                    updatedProfiles to detected
                } else {
                    null
                }
            } else {
                persistSnapshot = null
            }
        }
        if (persistSnapshot != null) {
            persistChannel.trySend(persistSnapshot)
        }
        if (changed) {
            val activeNow = activeCfg.hasActiveProcessing()
            val flipped = (lastActiveProcessing.getAndSet(activeNow) != activeNow)
            _isProcessingActive.value = activeNow
            if (syncNativeImmediately) {
                pushConfigToNativeSync(activeCfg)
            } else {
                ensurePipelines()
                nativeSyncChannel.trySend(activeCfg)
            }
            if (flipped) {
                PDLog.i(PDLog.USB_DAC, "AUDIOPHILE_DSP_STATE", "device=$detected active=$activeNow")
                transitionListeners.forEach { it(activeNow) }
            }
            PDLog.i(PDLog.USB_DAC, "DSP_OUTPUT_ROUTE", "from=$prevConnected to=$detected active=$activeNow")
        } else {
            pushConfigToNativeSync(activeCfg)
        }
    }

    fun isProcessingActive(): Boolean = _isProcessingActive.value

    fun isProcessingActiveForChannels(channels: Int): Boolean {
        if (!_isProcessingActive.value) return false
        return synchronized(stateLock) {
            val connected = _connectedOutputDevice.value
            val connectedCfg = sanitizeForDevice(connected, _deviceProfiles.value.configFor(connected))
            connectedCfg.hasActiveProcessing(channels, connected)
        }
    }

    fun addProcessingTransitionListener(listener: (Boolean) -> Unit) {
        transitionListeners.addIfAbsent(listener)
    }

    fun removeProcessingTransitionListener(listener: (Boolean) -> Unit) {
        transitionListeners.remove(listener)
    }

    fun syncToNativeNow() {
        synchronized(nativePushLock) {
            val (connectedDevice, connectedCfg) = synchronized(stateLock) {
                val dev = _connectedOutputDevice.value
                dev to _deviceProfiles.value.configFor(dev)
            }
            pushConfigToNativeLocked(connectedDevice, connectedCfg)
        }
    }

    // ═══ Configuration Mutators ═══
    fun setMasterEnabled(enabled: Boolean) {
        updateConfig { it.copy(masterEnabled = enabled) }
    }

    fun setPeqEnabled(enabled: Boolean) {
        updateConfig { it.copy(peqEnabled = enabled) }
    }

    fun setActiveEqMode(mode: EqMode) {
        updateConfig { cur ->
            cur.copy(activeEqMode = mode)
        }
    }

    fun setEqModeEnabled(mode: EqMode, enabled: Boolean) {
        updateConfig { cur ->
            if (enabled) {
                cur.copy(
                    masterEnabled = true,
                    peqEnabled = true,
                    activeEqMode = mode,
                )
            } else if (cur.activeEqMode == mode) {
                cur.copy(peqEnabled = false)
            } else {
                cur
            }
        }
    }

    // ─── Graphic EQ Mutators (independent state) ───
    fun setGraphicPreampDb(preampDb: Float) {
        val clamped = if (preampDb.isFinite()) {
            preampDb.coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB)
        } else {
            0f
        }
        updateConfig { cur ->
            cur.copy(
                graphicPreampDb = clamped,
                activeGraphicPresetId = null,
            )
        }
    }

    fun setGraphicBandGain(index: Int, gainDb: Float) {
        if (index !in 0 until AUDIOPHILE_MAX_PEQ_BANDS) return
        val clampedGain = if (gainDb.isFinite()) {
            gainDb.coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB)
        } else {
            0f
        }
        updateConfig { cur ->
            val currentGraphic = sanitizeGraphicBands(cur.graphicBands).toMutableList()
            currentGraphic[index] = PeqBand(
                enabled = true,
                type = PeqFilterType.PEAKING,
                freqHz = GRAPHIC_EQ_FREQS_HZ[index],
                gainDb = clampedGain,
                q = GRAPHIC_EQ_Q,
            )
            cur.copy(
                graphicBands = currentGraphic,
                activeGraphicPresetId = null,
            )
        }
    }

    fun applyGraphicAutoPreamp() {
        updateConfig { cur ->
            val autoPreamp = BiquadFrequencyResponse.computeAutoPreampDb(cur.graphicBands)
                .coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, 0f)
            cur.copy(
                graphicPreampDb = autoPreamp,
                activeGraphicPresetId = null,
            )
        }
    }

    fun resetGraphicEqToFlat() {
        updateConfig { cur ->
            cur.copy(
                graphicPreampDb = 0f,
                graphicBands = defaultFlatPeqBands(),
                activeGraphicPresetId = PRESET_ID_FLAT,
            )
        }
    }

    // ─── Parametric EQ Mutators (independent state) ───
    fun setParametricPreampDb(preampDb: Float) {
        updateConfig { cur ->
            cur.copy(
                parametricPreampDb = preampDb,
                activeParametricPresetId = null,
            )
        }
    }

    fun applyParametricAutoPreamp() {
        updateConfig { cur ->
            val autoPreamp = BiquadFrequencyResponse.computeAutoPreampDb(cur.parametricBands)
            cur.copy(
                parametricPreampDb = autoPreamp,
                activeParametricPresetId = null,
            )
        }
    }

    fun updateParametricBand(index: Int, transform: (PeqBand) -> PeqBand) {
        if (index !in 0 until AUDIOPHILE_MAX_PEQ_BANDS) return
        updateConfig { cur ->
            val updated = cur.parametricBands.toMutableList()
            updated[index] = transform(updated[index]).sanitized()
            cur.copy(
                parametricBands = updated,
                activeParametricPresetId = null,
            )
        }
    }

    fun resetParametricBand(index: Int) {
        if (index !in 0 until AUDIOPHILE_MAX_PEQ_BANDS) return
        val defaults = defaultFlatPeqBands()
        updateConfig { cur ->
            val updated = cur.parametricBands.toMutableList()
            updated[index] = defaults[index]
            cur.copy(
                parametricBands = updated,
                activeParametricPresetId = null,
            )
        }
    }

    fun resetParametricEqToFlat() {
        updateConfig { cur ->
            cur.copy(
                parametricPreampDb = 0f,
                parametricBands = defaultFlatPeqBands(),
                activeParametricPresetId = PRESET_ID_PEQ_FLAT,
            )
        }
    }

    // ─── Legacy Active-Mode Delegates ───
    fun setPreampDb(preampDb: Float) {
        if (_config.value.activeEqMode == EqMode.GRAPHIC) {
            setGraphicPreampDb(preampDb)
        } else {
            setParametricPreampDb(preampDb)
        }
    }

    fun applyAutoPreamp() {
        if (_config.value.activeEqMode == EqMode.GRAPHIC) {
            applyGraphicAutoPreamp()
        } else {
            applyParametricAutoPreamp()
        }
    }

    fun updateBand(index: Int, transform: (PeqBand) -> PeqBand) {
        updateParametricBand(index, transform)
    }

    fun resetBand(index: Int) {
        resetParametricBand(index)
    }

    fun resetPeqToFlat() {
        if (_config.value.activeEqMode == EqMode.GRAPHIC) {
            resetGraphicEqToFlat()
        } else {
            resetParametricEqToFlat()
        }
    }

    fun resetCrossfeed() {
        updateConfig {
            it.copy(
                crossfeedCutoffHz = CrossfeedPreset.DEFAULT.cutoffHz,
                crossfeedFeedDb = CrossfeedPreset.DEFAULT.feedDb,
            )
        }
    }

    fun resetStereoTools() {
        updateConfig {
            it.copy(
                balanceDb = 0f,
                monoFoldDown = false,
                swapChannels = false,
                invertPhase = false,
                limiterEnabled = true,
            )
        }
    }

    fun setCrossfeedEnabled(enabled: Boolean) {
        updateConfig {
            val safeEnabled = enabled && (_selectedOutputDevice.value != DspOutputDevice.SPEAKER)
            it.copy(crossfeedEnabled = safeEnabled)
        }
    }

    fun setCrossfeedPreset(preset: CrossfeedPreset) {
        if (preset == CrossfeedPreset.CUSTOM) return
        updateConfig {
            val safeEnabled = _selectedOutputDevice.value != DspOutputDevice.SPEAKER
            it.copy(
                crossfeedEnabled = safeEnabled,
                crossfeedCutoffHz = preset.cutoffHz,
                crossfeedFeedDb = preset.feedDb,
            )
        }
    }

    internal fun sanitizeForDevice(device: DspOutputDevice, cfg: AudiophileDspConfig): AudiophileDspConfig =
        if (device == DspOutputDevice.SPEAKER) {
            cfg.copy(
                crossfeedEnabled = false,
                surroundEnabled = false,
                compressorEnabled = false,
            )
        } else {
            cfg
        }

    fun setCrossfeedParams(cutoffHz: Float, feedDb: Float) {
        updateConfig {
            it.copy(
                crossfeedCutoffHz = cutoffHz,
                crossfeedFeedDb = feedDb,
            )
        }
    }

    fun setBalanceDb(balanceDb: Float) {
        updateConfig { it.copy(balanceDb = balanceDb) }
    }

    fun setMonoFoldDown(enabled: Boolean) {
        updateConfig { it.copy(monoFoldDown = enabled) }
    }

    fun setSwapChannels(enabled: Boolean) {
        updateConfig { it.copy(swapChannels = enabled) }
    }

    fun setInvertPhase(enabled: Boolean) {
        updateConfig { it.copy(invertPhase = enabled) }
    }

    fun setLimiterEnabled(enabled: Boolean) {
        updateConfig { it.copy(limiterEnabled = enabled) }
    }

    // ─── Compressor Mutators ───
    fun setCompressorEnabled(enabled: Boolean) {
        updateConfig {
            val safeEnabled = enabled && (_selectedOutputDevice.value != DspOutputDevice.SPEAKER)
            it.copy(compressorEnabled = safeEnabled)
        }
    }

    fun setCompressorAttackMs(attackMs: Float) {
        updateConfig { it.copy(compressorAttackMs = attackMs) }
    }

    fun setCompressorReleaseMs(releaseMs: Float) {
        updateConfig { it.copy(compressorReleaseMs = releaseMs) }
    }

    fun setCompressorRatio(ratio: Float) {
        updateConfig { it.copy(compressorRatio = ratio) }
    }

    fun setCompressorFreqHz(freqHz: Float) {
        updateConfig { it.copy(compressorFreqHz = freqHz) }
    }

    fun setCompressorThresholdDb(thresholdDb: Float) {
        updateConfig { it.copy(compressorThresholdDb = thresholdDb) }
    }

    fun setCompressorGainDb(gainDb: Float) {
        updateConfig { it.copy(compressorGainDb = gainDb) }
    }

    fun resetCompressor() {
        updateConfig {
            it.copy(
                compressorAttackMs = COMP_DEFAULT_ATTACK_MS,
                compressorReleaseMs = COMP_DEFAULT_RELEASE_MS,
                compressorRatio = COMP_DEFAULT_RATIO,
                compressorFreqHz = COMP_DEFAULT_FREQ_HZ,
                compressorThresholdDb = COMP_DEFAULT_THRESHOLD_DB,
                compressorGainDb = COMP_DEFAULT_GAIN_DB,
            )
        }
    }

    // ─── Surround Virtualizer (Headphones / BT / USB DAC Only) Mutators ───
    fun setSurroundEnabled(enabled: Boolean) {
        updateConfig {
            val safeEnabled = enabled && (_selectedOutputDevice.value != DspOutputDevice.SPEAKER)
            it.copy(surroundEnabled = safeEnabled)
        }
    }

    fun setSurroundPreset(preset: SurroundPreset) {
        updateConfig { it.copy(surroundPreset = preset) }
    }

    fun setSurroundWidth(width: Float) {
        updateConfig { it.copy(surroundWidth = width.coerceIn(0f, 1f)) }
    }

    fun resetSurround() {
        updateConfig {
            it.copy(
                surroundPreset = SurroundPreset.MUSIC,
                surroundWidth = SURROUND_DEFAULT_WIDTH,
            )
        }
    }


    // ═══ Presets & AutoEq Import / Export (delegated) ═══
    fun applyPreset(preset: DspPreset) = applyPresetImpl(preset)
    fun applyGraphicPreset(preset: DspPreset) = applyGraphicPresetImpl(preset)
    fun applyParametricPreset(preset: DspPreset) = applyParametricPresetImpl(preset)
    fun selectCustomPresetSlot(mode: EqMode) = selectCustomPresetSlotImpl(mode)
    fun saveCustomPreset(name: String, mode: EqMode = _config.value.activeEqMode): DspPreset? = saveCustomPresetImpl(name, mode)
    fun deleteCustomPreset(presetId: String) = deleteCustomPresetImpl(presetId)
    fun importGraphicEqText(rawText: String, presetName: String? = null): AutoEqParser.GraphicSnapResult? = importGraphicEqTextImpl(rawText, presetName)
    fun importAutoEqText(rawText: String, presetName: String? = null): AutoEqParser.ParseResult? = importAutoEqTextImpl(rawText, presetName)
    fun exportGraphicEqText(): String = exportGraphicEqTextImpl()
    fun exportParametricEqText(): String = exportParametricEqTextImpl()
    fun exportAutoEqText(): String = exportAutoEqTextImpl()
    fun allPresets(): List<DspPreset> = allPresetsImpl()
    fun allPresetsForMode(mode: EqMode): List<DspPreset> = allPresetsForModeImpl(mode)

    // ═══ Backup / Restore Hooks (delegated) ═══
    fun restoreFromBackup(
        configObj: JSONObject?,
        customPresetsArr: JSONArray?,
        profilesObj: JSONObject? = null,
    ): DspBackupRestoreStats = restoreFromBackupImpl(configObj, customPresetsArr, profilesObj)
    fun applyRestoredProfiles(restored: DspDeviceProfiles) = applyRestoredProfilesImpl(restored)
    fun applyRestoredConfig(restored: AudiophileDspConfig) = applyRestoredConfigImpl(restored)
}
