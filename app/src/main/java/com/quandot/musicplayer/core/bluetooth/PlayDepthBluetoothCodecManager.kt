/**
 * PlayDepthBluetoothCodecManager — Facade orchestrating A2DP codec reads, switches, warm-up
 * auto-match triggers, and Keep Config.
 */
package com.quandot.musicplayer.core.bluetooth

import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

import com.quandot.musicplayer.core.bluetooth.backend.CodecControlBackend
import com.quandot.musicplayer.core.bluetooth.backend.DirectA2dpHiddenApiBackend
import com.quandot.musicplayer.core.bluetooth.matcher.LdacFormatMatcher
import com.quandot.musicplayer.core.bluetooth.monitor.BluetoothA2dpEvent
import com.quandot.musicplayer.core.bluetooth.monitor.BluetoothA2dpEventMonitor
import com.quandot.musicplayer.core.bluetooth.permission.BluetoothPermissionHelper
import com.quandot.musicplayer.core.common.PDLog

import com.quandot.musicplayer.core.bluetooth.model.BT_PREFS_NAME
import com.quandot.musicplayer.core.bluetooth.model.BT_WARMUP_OPTIONS_MS
import com.quandot.musicplayer.core.bluetooth.model.BitDepthMatchPolicy
import com.quandot.musicplayer.core.bluetooth.model.BluetoothAudioSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BluetoothAudioUiState
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BluetoothDiagnosticState
import com.quandot.musicplayer.core.bluetooth.model.BluetoothPermissionState
import com.quandot.musicplayer.core.bluetooth.model.BtSourceAudioFormat
import com.quandot.musicplayer.core.bluetooth.model.CodecSwitchRequest
import com.quandot.musicplayer.core.bluetooth.model.CodecSwitchResult
import com.quandot.musicplayer.core.bluetooth.model.DEFAULT_BT_FAILURE_COOLDOWN_MS
import com.quandot.musicplayer.core.bluetooth.model.DEFAULT_BT_KEEP_CONFIG_COOLDOWN_MS
import com.quandot.musicplayer.core.bluetooth.model.DEFAULT_BT_KEEP_CONFIG_MAX_RETRIES
import com.quandot.musicplayer.core.bluetooth.model.DEFAULT_BT_WARMUP_MS
import com.quandot.musicplayer.core.bluetooth.model.LdacAutoMatchSettings
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality

// ═══ Preference Keys ═══
private const val KEY_AUTO_MATCH_ENABLED = "bt_ldac_auto_match_enabled"
private const val KEY_MATCH_SAMPLE_RATE = "bt_ldac_match_sample_rate"
private const val KEY_MATCH_BIT_DEPTH = "bt_ldac_match_bit_depth"
private const val KEY_BIT_DEPTH_POLICY = "bt_ldac_bit_depth_policy"
private const val KEY_PREFERRED_LDAC_QUALITY = "bt_ldac_preferred_quality"
private const val KEY_FORCE_STEREO = "bt_ldac_force_stereo"
private const val KEY_BT_WARMUP_MS = "bt_ldac_warmup_ms"
private const val KEY_KEEP_CONFIG_ENABLED = "bt_keep_config_enabled"
private const val KEY_AUTO_SWITCH_TO_LDAC = "bt_auto_switch_to_ldac"

// ═══ Testable Controller ═══
class BluetoothCodecController(
    private val backend: CodecControlBackend,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val failureCooldownMs: Long = DEFAULT_BT_FAILURE_COOLDOWN_MS,
    private val keepConfigCooldownMs: Long = DEFAULT_BT_KEEP_CONFIG_COOLDOWN_MS,
    private val keepConfigMaxRetries: Int = DEFAULT_BT_KEEP_CONFIG_MAX_RETRIES,
    initialSettings: LdacAutoMatchSettings = LdacAutoMatchSettings(),
    private val onSettingsChanged: (LdacAutoMatchSettings) -> Unit = {},
) {
    private val controllerJob = SupervisorJob()
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        PDLog.e(PDLog.BLUETOOTH, "BT_COROUTINE_ERR", "err=${throwable.message}", throwable)
    }
    private val scope = CoroutineScope(controllerJob + dispatcher + exceptionHandler)
    private val mutex = Mutex()

    private val _uiState = MutableStateFlow(BluetoothAudioUiState(settings = initialSettings))
    val uiState: StateFlow<BluetoothAudioUiState> = _uiState.asStateFlow()

    private val autoMatchJob = AtomicReference<Job?>(null)
    private val switchGeneration = AtomicLong(0L)
    private val failureCooldownByKey = ConcurrentHashMap<String, Long>()

    @Volatile
    private var lastDesiredTarget: BluetoothCodecConfigSnapshot? = null

    @Volatile
    private var lastKeepConfigAttemptMs: Long = 0L

    private val keepConfigRetriesUsed = AtomicInteger(0)

    @Volatile
    private var isApplyingInternalSwitch: Boolean = false

    fun updatePermissionState(permState: BluetoothPermissionState) {
        _uiState.update { it.copy(permissionState = permState) }
    }

    fun updateSettings(transform: (LdacAutoMatchSettings) -> LdacAutoMatchSettings) {
        val next = transform(_uiState.value.settings)
        _uiState.update { it.copy(settings = next) }
        onSettingsChanged(next)
    }

    suspend fun refreshSnapshot(): BluetoothAudioSnapshot = mutex.withLock {
        val snap = backend.readSnapshot()
        publishSnapshot(snap)
        snap
    }

    fun requestManualSwitch(request: CodecSwitchRequest) {
        scope.launch {
            applyRequest(request, isUserInitiated = true, isKeepConfigRetry = false)
        }
    }

    /**
     * Pure in-memory check safe to call on the ExoPlayer Playback Thread without I/O or IPC.
     */
    fun checkSwitchNeededImmediate(
        source: BtSourceAudioFormat,
        isBluetoothA2dpRoute: Boolean,
        isUsbDirectActive: Boolean,
    ): CodecSwitchRequest? {
        if (isUsbDirectActive || !isBluetoothA2dpRoute) return null
        val state = _uiState.value
        if (!state.settings.autoMatchEnabled) return null
        val snap = state.snapshot
        if (snap.currentConfig == null || snap.selectableCapabilities.isEmpty()) return null
        val request = LdacFormatMatcher.computeTargetRequest(
            source = source,
            current = snap.currentConfig,
            capabilities = snap.selectableCapabilities,
            settings = state.settings,
        ) ?: return null
        val cooldownKey = "${snap.device?.address.orEmpty()}|${request.signatureKey(snap.currentConfig)}"
        val blockedUntil = failureCooldownByKey[cooldownKey] ?: 0L
        return request.takeIf { nowMs() >= blockedUntil }
    }

    /**
     * Starts an asynchronous codec switch for [BtCodecWarmUpEngine], cancelling any superseded
     * switch and invoking [onCompleted] in `finally` so warm-up never deadlocks on failure.
     */
    fun triggerAutoMatchSwitch(
        source: BtSourceAudioFormat,
        isBluetoothA2dpRoute: Boolean,
        isUsbDirectActive: Boolean,
        onBeforeLaunch: (generation: Long) -> Unit = {},
        onCompleted: (generation: Long) -> Unit,
    ): Long? {
        _uiState.update { it.copy(activeSourceFormat = source) }
        val request = checkSwitchNeededImmediate(source, isBluetoothA2dpRoute, isUsbDirectActive)
            ?: return null
        val gen = switchGeneration.incrementAndGet()
        onBeforeLaunch(gen)
        val launched = scope.launch {
            try {
                applyRequest(
                    request = request,
                    isUserInitiated = false,
                    isKeepConfigRetry = false,
                    expectedGeneration = gen,
                )
            } finally {
                onCompleted(gen)
            }
        }
        autoMatchJob.getAndSet(launched)?.cancel()
        return gen
    }

    fun onA2dpEvent(event: BluetoothA2dpEvent) {
        when (event) {
            is BluetoothA2dpEvent.ConnectionStateChanged -> {
                if (event.state == BluetoothProfile.STATE_DISCONNECTED ||
                    event.state == BluetoothProfile.STATE_CONNECTED
                ) {
                    keepConfigRetriesUsed.set(0)
                    failureCooldownByKey.clear()
                    if (event.state == BluetoothProfile.STATE_CONNECTED) {
                        backend.resetWriteCapability()
                    }
                }
                scope.launch { refreshSnapshot() }
            }
            BluetoothA2dpEvent.ActiveDeviceChanged -> {
                keepConfigRetriesUsed.set(0)
                failureCooldownByKey.clear()
                backend.resetWriteCapability()
                scope.launch { refreshSnapshot() }
            }
            BluetoothA2dpEvent.CodecConfigChanged -> {
                if (isApplyingInternalSwitch) return
                scope.launch { handleCodecConfigDriftIfNeeded() }
            }
        }
    }

    fun clearSession() {
        switchGeneration.incrementAndGet()
        autoMatchJob.getAndSet(null)?.cancel()
        failureCooldownByKey.clear()
        lastDesiredTarget = null
        keepConfigRetriesUsed.set(0)
    }

    fun close() {
        clearSession()
        controllerJob.cancel()
    }

    suspend fun applyRequest(
        request: CodecSwitchRequest,
        isUserInitiated: Boolean,
        isKeepConfigRetry: Boolean,
        expectedGeneration: Long? = null,
    ): CodecSwitchResult? = mutex.withLock {
        if (expectedGeneration != null && switchGeneration.get() != expectedGeneration) {
            return@withLock null
        }

        val snap = backend.readSnapshot()
        publishSnapshot(snap)
        val deviceAddress = snap.device?.address.orEmpty()
        val targetConfig = LdacFormatMatcher.buildTargetConfig(
            current = snap.currentConfig,
            request = request,
            capabilities = snap.selectableCapabilities,
        )

        if (LdacFormatMatcher.isAlreadyMatched(snap.currentConfig, request)) {
            return@withLock CodecSwitchResult.Applied(snap.currentConfig ?: targetConfig)
        }

        val cooldownKey = "$deviceAddress|${request.signatureKey(snap.currentConfig)}"
        val now = nowMs()
        if (!isUserInitiated && !isKeepConfigRetry) {
            val blockedUntil = failureCooldownByKey[cooldownKey] ?: 0L
            if (now < blockedUntil) {
                PDLog.d(PDLog.BLUETOOTH, "BT_SWITCH_COOLDOWN") { "key=$cooldownKey" }
                return@withLock null
            }
        }

        if (isUserInitiated) {
            failureCooldownByKey.remove(cooldownKey)
            keepConfigRetriesUsed.set(0)
        }

        _uiState.update { it.copy(isSwitching = true) }
        isApplyingInternalSwitch = true
        var publishedFinal = false
        try {
            val result = try {
                backend.applyCodecConfig(targetConfig)
            } finally {
                isApplyingInternalSwitch = false
            }

            when (result) {
                is CodecSwitchResult.Applied -> {
                    lastDesiredTarget = result.actualConfig
                    failureCooldownByKey.remove(cooldownKey)
                }
                is CodecSwitchResult.PartiallyAppliedOrReverted,
                is CodecSwitchResult.RestrictedBySystem,
                is CodecSwitchResult.Failed,
                -> {
                    if (!isUserInitiated) {
                        failureCooldownByKey[cooldownKey] = nowMs() + failureCooldownMs
                    }
                }
            }

            val refreshed = backend.readSnapshot()
            val reason = when (result) {
                is CodecSwitchResult.Applied -> "Applied"
                is CodecSwitchResult.PartiallyAppliedOrReverted -> result.reason
                is CodecSwitchResult.RestrictedBySystem -> result.reason
                is CodecSwitchResult.Failed -> result.reason
            }
            _uiState.update { state ->
                state.copy(
                    isSwitching = false,
                    snapshot = refreshed,
                    diagnostics = BluetoothDiagnosticState(
                        readSource = refreshed.readSource,
                        canRead = refreshed.canReadCodecStatus,
                        canWrite = refreshed.canWriteCodecConfig && result !is CodecSwitchResult.RestrictedBySystem,
                        lastStatusReason = reason,
                        lastResult = result,
                        lastUpdatedMs = nowMs(),
                    ),
                )
            }
            publishedFinal = true
            result
        } finally {
            if (!publishedFinal) {
                _uiState.update { it.copy(isSwitching = false) }
            }
        }
    }

    private suspend fun handleCodecConfigDriftIfNeeded() {
        val snap = refreshSnapshot()
        val settings = _uiState.value.settings
        val desired = lastDesiredTarget ?: return
        if (!settings.keepConfigEnabled) return
        if (keepConfigRetriesUsed.get() >= keepConfigMaxRetries) return

        val current = snap.currentConfig ?: return
        val request = CodecSwitchRequest(
            codecType = desired.codecType,
            sampleRate = desired.sampleRate,
            bitsPerSample = desired.bitsPerSample,
            channelMode = desired.channelMode,
            ldacQuality = desired.ldacQuality,
        )
        if (LdacFormatMatcher.isAlreadyMatched(current, request)) {
            keepConfigRetriesUsed.set(0)
            return
        }

        val now = nowMs()
        if ((now - lastKeepConfigAttemptMs) < keepConfigCooldownMs) return
        lastKeepConfigAttemptMs = now
        val attempt = keepConfigRetriesUsed.incrementAndGet()
        PDLog.i(PDLog.BLUETOOTH, "BT_KEEP_CONFIG_RETRY", "attempt=$attempt sig=${desired.signatureKey()}")
        applyRequest(request, isUserInitiated = false, isKeepConfigRetry = true)
    }

    private fun publishSnapshot(snap: BluetoothAudioSnapshot) {
        _uiState.update { state ->
            state.copy(
                snapshot = snap,
                diagnostics = state.diagnostics.copy(
                    readSource = snap.readSource,
                    canRead = snap.canReadCodecStatus,
                    canWrite = snap.canWriteCodecConfig,
                    lastStatusReason = snap.lastReadError ?: state.diagnostics.lastStatusReason,
                    lastUpdatedMs = snap.timestampMs,
                ),
            )
        }
    }
}

// ═══ Singleton Manager ═══
object PlayDepthBluetoothCodecManager {

    @Volatile
    private var initialized = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var eventMonitor: BluetoothA2dpEventMonitor? = null

    @Volatile
    private var backend: DirectA2dpHiddenApiBackend? = null

    @Volatile
    private var controller: BluetoothCodecController? = null

    @Volatile
    private var strictA2dpActive: Boolean = false

    private var eventCollectJob: Job? = null
    private var stateBridgeJob: Job? = null
    private val managerExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        PDLog.e(PDLog.BLUETOOTH, "BT_MANAGER_ERR", "err=${throwable.message}", throwable)
    }
    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + managerExceptionHandler)

    private val _uiState = MutableStateFlow(BluetoothAudioUiState())
    val uiState: StateFlow<BluetoothAudioUiState> = _uiState.asStateFlow()

    val isStrictA2dpOutputActive: Boolean
        get() = strictA2dpActive

    fun setStrictA2dpOutputActive(active: Boolean) {
        strictA2dpActive = active
    }

    fun getWarmUpMs(): Int = _uiState.value.settings.warmUpMs

    fun init(context: Context) {
        val ctx = context.applicationContext
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = ctx
            val prefs = ctx.getSharedPreferences(BT_PREFS_NAME, Context.MODE_PRIVATE)
            val monitor = BluetoothA2dpEventMonitor(ctx)
            val directBackend = DirectA2dpHiddenApiBackend(ctx, monitor)
            val ctrl = BluetoothCodecController(
                backend = directBackend,
                initialSettings = loadSettings(prefs),
                onSettingsChanged = { saveSettings(prefs, it) },
            )
            eventMonitor = monitor
            backend = directBackend
            controller = ctrl
            _uiState.value = ctrl.uiState.value
            stateBridgeJob?.cancel()
            stateBridgeJob = managerScope.launch {
                ctrl.uiState.collect { _uiState.value = it }
            }
            monitor.start()
            eventCollectJob = managerScope.launch {
                monitor.events.collect { event ->
                    ctrl.onA2dpEvent(event)
                }
            }
            initialized = true
            refreshPermissionState(ctx)
        }
    }

    fun refreshPermissionState(context: Context? = appContext) {
        val ctx = context?.applicationContext ?: return
        init(ctx)
        val permState = BluetoothPermissionHelper.evaluate(ctx)
        val ctrl = controller ?: return
        ctrl.updatePermissionState(permState)
        if (permState.isReady) {
            managerScope.launch { ctrl.refreshSnapshot() }
        }
    }

    fun refreshAsync() {
        val ctrl = controller ?: return
        managerScope.launch { ctrl.refreshSnapshot() }
    }

    fun requestManualSwitch(request: CodecSwitchRequest) {
        controller?.requestManualSwitch(request)
    }

    fun updateSettings(transform: (LdacAutoMatchSettings) -> LdacAutoMatchSettings) {
        controller?.updateSettings(transform)
    }

    fun triggerAutoMatchSwitch(
        source: BtSourceAudioFormat,
        isBluetoothA2dpRoute: Boolean,
        isUsbDirectActive: Boolean,
        onBeforeLaunch: (generation: Long) -> Unit = {},
        onCompleted: (generation: Long) -> Unit,
    ): Long? = controller?.triggerAutoMatchSwitch(
        source = source,
        isBluetoothA2dpRoute = isBluetoothA2dpRoute,
        isUsbDirectActive = isUsbDirectActive,
        onBeforeLaunch = onBeforeLaunch,
        onCompleted = onCompleted,
    )

    fun onServiceDestroy() {
        strictA2dpActive = false
        controller?.clearSession()
    }

    fun release() {
        synchronized(this) {
            strictA2dpActive = false
            eventCollectJob?.cancel()
            eventCollectJob = null
            stateBridgeJob?.cancel()
            stateBridgeJob = null
            controller?.close()
            eventMonitor?.stop()
            backend?.release()
            eventMonitor = null
            backend = null
            controller = null
            _uiState.value = BluetoothAudioUiState()
            initialized = false
        }
    }

    private fun loadSettings(prefs: SharedPreferences): LdacAutoMatchSettings {
        val rawPolicy = prefs.getString(KEY_BIT_DEPTH_POLICY, BitDepthMatchPolicy.CAP_AT_24_BIT.name)
        val policy = when (rawPolicy) {
            "MINIMUM_24_BIT" -> BitDepthMatchPolicy.MINIMUM_32_BIT
            else -> BitDepthMatchPolicy.entries.firstOrNull { it.name == rawPolicy }
                ?: BitDepthMatchPolicy.CAP_AT_24_BIT
        }
        val quality = LdacQuality.entries.firstOrNull {
            it.name == prefs.getString(KEY_PREFERRED_LDAC_QUALITY, LdacQuality.UNCHANGED.name)
        } ?: LdacQuality.UNCHANGED
        val rawWarmUp = prefs.getInt(KEY_BT_WARMUP_MS, DEFAULT_BT_WARMUP_MS)
        val warmUpMs = BT_WARMUP_OPTIONS_MS.firstOrNull { it == rawWarmUp } ?: DEFAULT_BT_WARMUP_MS
        return LdacAutoMatchSettings(
            autoMatchEnabled = prefs.getBoolean(KEY_AUTO_MATCH_ENABLED, false),
            matchSampleRate = prefs.getBoolean(KEY_MATCH_SAMPLE_RATE, true),
            matchBitDepth = prefs.getBoolean(KEY_MATCH_BIT_DEPTH, true),
            bitDepthPolicy = policy,
            preferredLdacQuality = quality,
            forceStereo = prefs.getBoolean(KEY_FORCE_STEREO, true),
            warmUpMs = warmUpMs,
            keepConfigEnabled = prefs.getBoolean(KEY_KEEP_CONFIG_ENABLED, false),
            autoSwitchToLdac = prefs.getBoolean(KEY_AUTO_SWITCH_TO_LDAC, false),
        )
    }

    private fun saveSettings(prefs: SharedPreferences, settings: LdacAutoMatchSettings) {
        prefs.edit {
            putBoolean(KEY_AUTO_MATCH_ENABLED, settings.autoMatchEnabled)
            putBoolean(KEY_MATCH_SAMPLE_RATE, settings.matchSampleRate)
            putBoolean(KEY_MATCH_BIT_DEPTH, settings.matchBitDepth)
            putString(KEY_BIT_DEPTH_POLICY, settings.bitDepthPolicy.name)
            putString(KEY_PREFERRED_LDAC_QUALITY, settings.preferredLdacQuality.name)
            putBoolean(KEY_FORCE_STEREO, settings.forceStereo)
            putInt(KEY_BT_WARMUP_MS, settings.warmUpMs)
            putBoolean(KEY_KEEP_CONFIG_ENABLED, settings.keepConfigEnabled)
            putBoolean(KEY_AUTO_SWITCH_TO_LDAC, settings.autoSwitchToLdac)
        }
    }
}
