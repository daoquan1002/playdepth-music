/** UsbDacManager — Lean USB Audio DAC discovery, permission workflow, lifecycle, and volume controller. */
package com.quandot.musicplayer.core.audio

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PerformanceHintManager
import android.os.Process
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace

// ═══ Constants ═══
private const val ACTION_USB_PERMISSION = "com.quandot.playdepth.music.USB_DAC_PERMISSION"
private const val USB_DAC_PREFS_NAME = "music_playback_prefs"
private const val KEY_USB_DIRECT_ENABLED = "usb_dac_direct_enabled"
private const val KEY_USB_WARMUP_MS = "usb_dac_warmup_ms"
private const val KEY_USB_IDLE_TIMEOUT_SEC = "usb_dac_idle_timeout_sec"
private const val KEY_USB_KEEP_ALIVE_AUDIO = "usb_dac_keep_alive_audio"
private const val KEY_USB_KEEP_ALIVE_USER_SET = "usb_dac_keep_alive_user_set"
private const val KEY_USB_VOLUME_STEP = "usb_dac_volume_step_val"
private const val KEY_USB_MAX_VOLUME_STEPS = "usb_dac_max_volume_steps"
private const val KEY_USB_SAFE_INIT_APPLIED = "usb_dac_first_safe_volume_applied"
private const val KEY_USB_SAFE_CHECKED_DEVICES = "usb_dac_safe_checked_devices"
private const val KEY_USB_DSD_MODE = "usb_dac_dsd_mode"
private const val KEY_USB_DSD_GAIN_DB = "usb_dac_dsd_gain_db"
private const val KEY_USB_DITHER_ENABLED = "usb_dac_dither_enabled"
private const val KEY_USB_RESAMPLER_QUALITY = "usb_dac_resampler_quality"

private const val USB_SUBCLASS_AUDIOCONTROL = 0x01
private const val USB_SUBCLASS_AUDIOSTREAMING = 0x02

private const val MAX_WARMUP_MS = 3_000
private const val MAX_IDLE_TIMEOUT_SEC = 300
private const val IDLE_TIMEOUT_OFF_GRACE_MS = 300L
private const val EXPIRE_STANDBY_DEBOUNCE_MS = 50L
private const val DEFERRED_STREAM_CLOSE_MS = 2_000L
private const val SYSTEM_USB_PROMPT_PAUSE_GRACE_MS = 1_500L

private const val DEFAULT_DSD_GAIN_DB = 6.0f
private const val MIN_DSD_GAIN_DB = -6.0f
private const val MAX_DSD_GAIN_DB = 12.0f
private const val SAFE_MAX_VOLUME_FRACTION = 0.30f

private const val VOLUME_DISPATCH_THROTTLE_MS = 25L
private const val VOLUME_PREFS_PERSIST_DELAY_MS = 150L
private const val VOLUME_LOG_COALESCE_MS = 600L
private const val POST_STREAM_VOLUME_SYNC_DELAY_MS = 120L
private const val POST_STREAM_VOLUME_SYNC_MIN_DELAY_MS = 80L

private const val STREAM_TID_POLL_STEP_MS = 10L
private const val STREAM_TID_POLL_ATTEMPTS = 8
private const val TELEMETRY_POLL_INTERVAL_MS = 1_500L

private const val PERF_HINT_DEFAULT_TARGET_NS = 4_000_000L
private const val PERF_HINT_MIN_TARGET_NS = 2_000_000L
private const val PERF_HINT_MAX_TARGET_NS = 10_000_000L
private const val PERF_HINT_REPORT_INTERVAL_MS = 50L

private const val DIRTY_DIRECT_ENABLED = 1 shl 0
private const val DIRTY_WARMUP_MS = 1 shl 1
private const val DIRTY_IDLE_TIMEOUT = 1 shl 2
private const val DIRTY_KEEP_ALIVE = 1 shl 3
private const val DIRTY_VOLUME = 1 shl 4
private const val DIRTY_DSD_MODE = 1 shl 5
private const val DIRTY_DSD_GAIN = 1 shl 6
private const val DIRTY_DITHER = 1 shl 7
private const val DIRTY_RESAMPLER = 1 shl 8

private val SUPPORTED_VOLUME_STEP_SCALES = intArrayOf(20, 40, 50, 100)

// ═══ State & Contracts ═══
enum class UsbAttachOrigin {
    STARTUP_SCAN,
    SETTINGS_TOGGLE,
    USB_ATTACH_OR_PERMISSION,
}

enum class UsbDacStatus {
    DISCONNECTED,
    PERMISSION_REQUIRED,
    READY,
    PAUSED,
    STREAMING,
    ERROR,
}

@Immutable
data class UsbDacState(
    val status: UsbDacStatus = UsbDacStatus.DISCONNECTED,
    val deviceName: String = "",
    val devicePath: String = "",
    val vendorId: Int = 0,
    val productId: Int = 0,
    val uacVersion: Int = 0,
    val supportedSampleRates: List<Int> = emptyList(),
    val supportedBitDepths: List<Int> = emptyList(),
    val maxSupportedChannels: Int = 2,
    val supportsNativeDsd: Boolean = false,
    val supportsDop: Boolean = false,
    val maxDsdRate: Int = 0,
    val hasHardwareVolume: Boolean = false,
    val hardwareVolumeMinDb256: Int = 0,
    val hardwareVolumeMaxDb256: Int = 0,
    val hardwareVolumeResDb256: Int = 256,
    val softwareVolumeBypassed: Boolean = true,
    val inputSampleRate: Int = 0,
    val inputBitDepth: Int = 0,
    val inputChannels: Int = 0,
    val inputEncoding: Int = 0,
    val activeSampleRate: Int = 0,
    val activeBitDepth: Int = 0,
    val activeChannels: Int = 0,
    val activeOutputMode: Int = UsbDacNative.OUTPUT_MODE_INACTIVE,
    val activeDspFlags: Int = UsbDacNative.DSP_FLAG_NONE,
    val clockSyncMode: Int = UsbDacNative.SYNC_MODE_NONE,
    val feedbackLocked: Boolean = false,
    val clockDriftPpmX10: Int = 0,
    val underrunCount: Long = 0L,
    val stallCount: Long = 0L,
    val maxStallMs: Long = 0L,
    val directEnabled: Boolean = true,
    val warmUpMs: Int = UsbDacManager.DEFAULT_WARMUP_MS,
    val idleTimeoutSec: Int = UsbDacManager.DEFAULT_IDLE_TIMEOUT_SEC,
    val volumeStep: Int = 50,
    val maxVolumeSteps: Int = UsbDacManager.DEFAULT_VOLUME_STEPS,
    val isMuted: Boolean = false,
    val dsdMode: Int = UsbDacNative.DSD_MODE_AUTO,
    val dsdGainCompensationDb: Float = DEFAULT_DSD_GAIN_DB,
    val ditherEnabled: Boolean = true,
    val resamplerQuality: Int = UsbDacNative.RESAMPLER_QUALITY_HIGH,
    val wakeLockHeld: Boolean = false,
    val keepAliveAudioEnabled: Boolean = false,
    val volumeHudTick: Long = 0L,
    val errorMessage: String? = null,
) {
    internal fun toDisconnected(): UsbDacState = UsbDacState(
        status = UsbDacStatus.DISCONNECTED,
        directEnabled = directEnabled,
        warmUpMs = warmUpMs,
        idleTimeoutSec = idleTimeoutSec,
        volumeStep = volumeStep,
        maxVolumeSteps = maxVolumeSteps,
        isMuted = isMuted,
        dsdMode = dsdMode,
        dsdGainCompensationDb = dsdGainCompensationDb,
        ditherEnabled = ditherEnabled,
        resamplerQuality = resamplerQuality,
        wakeLockHeld = false,
        keepAliveAudioEnabled = keepAliveAudioEnabled,
    )

    internal fun withClearedStream(
        newStatus: UsbDacStatus = status,
        clearCapabilities: Boolean = false,
        softwareVolumeBypassedOverride: Boolean = softwareVolumeBypassed,
    ): UsbDacState = copy(
        status = newStatus,
        uacVersion = if (clearCapabilities) 0 else uacVersion,
        supportedSampleRates = if (clearCapabilities) emptyList() else supportedSampleRates,
        supportedBitDepths = if (clearCapabilities) emptyList() else supportedBitDepths,
        maxSupportedChannels = if (clearCapabilities) 2 else maxSupportedChannels,
        supportsNativeDsd = if (clearCapabilities) false else supportsNativeDsd,
        supportsDop = if (clearCapabilities) false else supportsDop,
        maxDsdRate = if (clearCapabilities) 0 else maxDsdRate,
        hasHardwareVolume = if (clearCapabilities) false else hasHardwareVolume,
        hardwareVolumeMinDb256 = if (clearCapabilities) 0 else hardwareVolumeMinDb256,
        hardwareVolumeMaxDb256 = if (clearCapabilities) 0 else hardwareVolumeMaxDb256,
        hardwareVolumeResDb256 = if (clearCapabilities) 256 else hardwareVolumeResDb256,
        softwareVolumeBypassed = if (clearCapabilities) true else softwareVolumeBypassedOverride,
        inputSampleRate = 0,
        inputBitDepth = 0,
        inputChannels = 0,
        inputEncoding = 0,
        activeSampleRate = 0,
        activeBitDepth = 0,
        activeChannels = 0,
        activeOutputMode = UsbDacNative.OUTPUT_MODE_INACTIVE,
        activeDspFlags = UsbDacNative.DSP_FLAG_NONE,
        clockSyncMode = UsbDacNative.SYNC_MODE_NONE,
        feedbackLocked = false,
        clockDriftPpmX10 = 0,
        underrunCount = 0L,
        stallCount = 0L,
        maxStallMs = 0L,
        wakeLockHeld = if (clearCapabilities) false else wakeLockHeld,
        errorMessage = if (clearCapabilities) null else errorMessage,
    )

    internal fun isConnectedStatus(): Boolean =
        (status == UsbDacStatus.READY) ||
            (status == UsbDacStatus.PAUSED) ||
            (status == UsbDacStatus.STREAMING)
}

private data class NativeStreamTelemetry(
    val activeSampleRate: Int,
    val activeBitDepth: Int,
    val activeChannels: Int,
    val activeOutputMode: Int,
    val activeDspFlags: Int,
    val clockSyncMode: Int,
    val feedbackLocked: Boolean,
    val clockDriftPpmX10: Int,
    val underrunCount: Long,
    val stallCount: Long,
    val maxStallMs: Long,
    val softwareVolumeBypassed: Boolean,
)

// ═══ Pure Sanitizers & Formatters ═══
internal fun sanitizeVolumeStepScale(steps: Int): Int =
    if (steps in SUPPORTED_VOLUME_STEP_SCALES) steps else UsbDacManager.DEFAULT_VOLUME_STEPS

internal fun scaleVolumeStep(oldStep: Int, oldMax: Int, newMax: Int): Int {
    val safeOldMax = oldMax.coerceAtLeast(1)
    val safeNewMax = newMax.coerceAtLeast(1)
    val clampedOld = oldStep.coerceIn(0, safeOldMax)
    return ((clampedOld.toFloat() / safeOldMax.toFloat()) * safeNewMax.toFloat())
        .roundToInt()
        .coerceIn(0, safeNewMax)
}

internal fun safeCapStepForScale(maxSteps: Int): Int {
    val safeMax = maxSteps.coerceAtLeast(1)
    return (safeMax * SAFE_MAX_VOLUME_FRACTION).roundToInt().coerceIn(1, safeMax)
}

internal fun sanitizeDsdMode(mode: Int): Int = when (mode) {
    UsbDacNative.DSD_MODE_AUTO,
    UsbDacNative.DSD_MODE_NATIVE,
    UsbDacNative.DSD_MODE_DOP,
    UsbDacNative.DSD_MODE_PCM_DECIMATE,
    -> mode
    else -> UsbDacNative.DSD_MODE_AUTO
}

internal fun sanitizeResamplerQuality(quality: Int): Int = when (quality) {
    UsbDacNative.RESAMPLER_QUALITY_MEDIUM,
    UsbDacNative.RESAMPLER_QUALITY_HIGH,
    UsbDacNative.RESAMPLER_QUALITY_ULTRA,
    -> quality
    else -> UsbDacNative.RESAMPLER_QUALITY_HIGH
}

internal fun sanitizeDsdGainDb(gainDb: Float): Float =
    if (gainDb.isFinite()) gainDb.coerceIn(MIN_DSD_GAIN_DB, MAX_DSD_GAIN_DB) else DEFAULT_DSD_GAIN_DB

internal fun effectiveInputBitDepth(inputEncoding: Int, preferredBitDepth: Int): Int = when (inputEncoding) {
    UsbDacNative.ENCODING_PCM_16BIT -> 16
    UsbDacNative.ENCODING_PCM_24BIT -> 24
    UsbDacNative.ENCODING_PCM_32BIT,
    UsbDacNative.ENCODING_PCM_FLOAT,
    -> 32
    UsbDacNative.ENCODING_DSD_U8,
    UsbDacNative.ENCODING_DSD_U32_BE,
    UsbDacNative.ENCODING_DSD_U32_LE,
    -> 1
    else -> preferredBitDepth.coerceAtLeast(16)
}

internal fun formatUsbVidPid(vendorId: Int, productId: Int): String =
    String.format(Locale.US, "%04x:%04x", vendorId, productId)

internal fun formatUsbDeviceLabel(
    manufacturer: String?,
    product: String?,
    vendorId: Int,
    productId: Int,
): String {
    val mfg = manufacturer?.trim().orEmpty()
    val prod = product?.trim().orEmpty()
    return when {
        mfg.isNotEmpty() && prod.isNotEmpty() && !prod.startsWith(mfg, ignoreCase = true) -> "$mfg $prod"
        prod.isNotEmpty() -> prod
        mfg.isNotEmpty() -> mfg
        else -> "USB Audio DAC (${String.format(Locale.US, "%04X:%04X", vendorId, productId)})"
    }
}

internal fun usbOutputModeLabel(mode: Int): String = when (mode) {
    UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT -> "PCM_BIT_PERFECT"
    UsbDacNative.OUTPUT_MODE_PCM_DSP -> "PCM_DSP"
    UsbDacNative.OUTPUT_MODE_DOP -> "DOP"
    UsbDacNative.OUTPUT_MODE_NATIVE_DSD -> "NATIVE_DSD"
    UsbDacNative.OUTPUT_MODE_DSD_TO_PCM -> "DSD_TO_PCM"
    else -> "INACTIVE"
}

internal fun computePostStreamVolumeSyncDelayMs(warmUpMs: Int): Long =
    if (warmUpMs > 0) {
        minOf(POST_STREAM_VOLUME_SYNC_DELAY_MS, (warmUpMs / 2L).coerceAtLeast(POST_STREAM_VOLUME_SYNC_MIN_DELAY_MS))
    } else {
        POST_STREAM_VOLUME_SYNC_DELAY_MS
    }

internal fun computeAdpfTargetDurationNs(
    isHighSpeed: Boolean,
    sampleRate: Int,
    bitDepth: Int,
    outputMode: Int,
): Long {
    if (!isHighSpeed) return PERF_HINT_MAX_TARGET_NS
    val isHighRateOrDsd =
        (sampleRate > 48_000) ||
            (bitDepth >= 24) ||
            (outputMode == UsbDacNative.OUTPUT_MODE_NATIVE_DSD) ||
            (outputMode == UsbDacNative.OUTPUT_MODE_DOP) ||
            (outputMode == UsbDacNative.OUTPUT_MODE_DSD_TO_PCM)
    val raw = if (isHighRateOrDsd) PERF_HINT_MIN_TARGET_NS else PERF_HINT_DEFAULT_TARGET_NS
    return raw.coerceIn(PERF_HINT_MIN_TARGET_NS, PERF_HINT_MAX_TARGET_NS)
}

internal fun shouldTreatSystemUsbPromptAsForeground(
    activityForeground: Boolean,
    lastActivityPausedRealtimeMs: Long,
    nowRealtimeMs: Long,
): Boolean {
    if (activityForeground) return true
    if (lastActivityPausedRealtimeMs <= 0L) return false
    val elapsedSincePause = nowRealtimeMs - lastActivityPausedRealtimeMs
    return elapsedSincePause in 0L until SYSTEM_USB_PROMPT_PAUSE_GRACE_MS
}

// ═══ Device & Volume Manager ═══
object UsbDacManager {
    const val DRIVER_NAME = "PlayDepth USB DAC Driver"
    const val DRIVER_VERSION = "1.2.1-20261230"
    const val DEFAULT_VOLUME_STEPS = 100
    const val DEFAULT_WARMUP_MS = 500
    const val DEFAULT_IDLE_TIMEOUT_SEC = 15

    // ═══ State & Executors ═══
    private val _state = MutableStateFlow(UsbDacState())
    val state: StateFlow<UsbDacState> = _state.asStateFlow()

    private val routingListeners = CopyOnWriteArrayList<() -> Unit>()
    private val preDirectSwitchListeners = CopyOnWriteArrayList<() -> Unit>()
    private val permissionGrantedListeners = CopyOnWriteArrayList<() -> Unit>()
    private val mainHandler: Handler by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Handler(Looper.getMainLooper())
    }

    private val controlExecutor: ScheduledExecutorService by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(
                {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                    r.run()
                },
                "UsbDacControl",
            ).apply { isDaemon = true }
        }
    }

    private val adpfExecutor: ScheduledExecutorService by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(
                {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                    r.run()
                },
                "UsbDacAdpf",
            ).apply { isDaemon = true }
        }
    }

    private val initStarted = AtomicBoolean(false)
    private val initCompleted = AtomicBoolean(false)
    private val initCompletedLatch = CountDownLatch(1)
    private val dirtyPreInitMask = AtomicInteger(0)
    private val attachGeneration = AtomicLong(0L)
    private val pauseStandbyToken = AtomicLong(0L)
    private val deferredCloseToken = AtomicLong(0L)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    private var usbManager: UsbManager? = null
    private var audioManager: AudioManager? = null
    private var receiverRegistered = false
    private val attachProbeLock = Any()

    private var currentDevice: UsbDevice? = null

    @Volatile
    private var currentConnection: UsbDeviceConnection? = null

    private val claimedUsbInterfaces = ArrayList<UsbInterface>(4)
    private var connectedDeviceId = -1
    private var lastPromptedDeviceId = -1
    private var lastPromptWasForeground = false
    private var userDeniedDeviceId = -1

    @Volatile
    private var activityForeground = false

    @Volatile
    private var lastActivityPausedRealtimeMs = 0L

    @Volatile
    private var expireStandbyOnNextPause = false

    @Volatile
    private var lastOpenedInputSampleRate = 0

    @Volatile
    private var lastOpenedInputBitDepth = 0

    @Volatile
    private var lastOpenedPreferredBitDepth = 0

    @Volatile
    private var lastOpenedInputChannels = 0

    @Volatile
    private var lastOpenedInputEncoding = 0

    private var telemetryHeartbeat: ScheduledFuture<*>? = null
    private var postStartVolumeSyncFuture: ScheduledFuture<*>? = null
    private var pauseIdleCloseFuture: ScheduledFuture<*>? = null
    private var deferredStreamCloseFuture: ScheduledFuture<*>? = null

    private val volumeDispatchLock = Any()
    private var volumeDispatchFuture: ScheduledFuture<*>? = null
    private var lastVolumeDispatchRealtimeMs = 0L
    private var volumePrefsPersistFuture: ScheduledFuture<*>? = null

    private val volumeLogLock = Any()
    private var pendingVolLogStart: Int? = null
    private var pendingVolLogEnd = 0
    private var pendingVolLogMax = DEFAULT_VOLUME_STEPS
    private var pendingVolLogSource = "ui"
    private val flushVolumeLogRunnable = Runnable { flushCoalescedVolumeLog() }

    private data class PendingAttachRequest(
        val device: UsbDevice,
        val notifyRouting: Boolean,
        val attachOrigin: UsbAttachOrigin,
    )

    @Volatile
    private var perfHintSession: Any? = null

    @Volatile
    private var perfHintRetryFuture: ScheduledFuture<*>? = null

    private var perfHintHeartbeat: ScheduledFuture<*>? = null

    @Volatile
    private var adpfUnsupportedLogged = false

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            val device = getParcelableDevice(intent)
            when (action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> controlExecutor.execute {
                    handleUsbAttachedBroadcast(device)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> controlExecutor.execute {
                    handleUsbDetachedBroadcast(device)
                }
            }
        }
    }

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val device = getParcelableDevice(intent)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            controlExecutor.execute {
                handleUsbPermissionResult(device, granted)
            }
        }
    }

    // ═══ Initialization & Lifecycle ═══
    fun init(context: Context) {
        val ctx = context.applicationContext
        if (appContext == null) {
            synchronized(this) {
                if (appContext == null) appContext = ctx
            }
        }
        if (initCompleted.get() || !initStarted.compareAndSet(false, true)) return
        controlExecutor.execute { hydrateOnControlWorker(ctx) }
    }

    fun awaitInitialized(timeoutMs: Long = 2_000L): Boolean {
        if (initCompleted.get()) return true
        if (Looper.myLooper() == Looper.getMainLooper()) return false
        return runCatching { initCompletedLatch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    fun getWarmUpMs(): Int = _state.value.warmUpMs

    fun isKeepAliveEligible(): Boolean = isDirectReady() && _state.value.keepAliveAudioEnabled

    fun isAwaitingPermission(): Boolean = with(_state.value) {
        directEnabled && (status == UsbDacStatus.PERMISSION_REQUIRED)
    }

    fun onActivityResumed() {
        activityForeground = true
        controlExecutor.execute { scanConnectedDevices(retryBackgroundPermission = true) }
    }

    fun onActivityPaused() {
        activityForeground = false
        lastActivityPausedRealtimeMs = SystemClock.elapsedRealtime()
    }

    fun addRoutingListener(listener: () -> Unit) {
        routingListeners.addIfAbsent(listener)
    }

    fun removeRoutingListener(listener: () -> Unit) {
        routingListeners.remove(listener)
    }

    fun addPreDirectSwitchListener(listener: () -> Unit) {
        preDirectSwitchListeners.addIfAbsent(listener)
    }

    fun removePreDirectSwitchListener(listener: () -> Unit) {
        preDirectSwitchListeners.remove(listener)
    }

    fun addPermissionGrantedListener(listener: () -> Unit) {
        permissionGrantedListeners.addIfAbsent(listener)
    }

    fun removePermissionGrantedListener(listener: () -> Unit) {
        permissionGrantedListeners.remove(listener)
    }

    fun releaseToHostOnServiceDestroyAsync() {
        controlExecutor.execute {
            runCatching {
                synchronized(this) {
                    if (!activityForeground && (_state.value.status != UsbDacStatus.STREAMING)) {
                        detachCurrentDevice()
                    }
                }
            }
        }
    }

    // ═══ Configuration Setters ═══
    fun setWarmUpMs(ms: Int) {
        val clamped = ms.coerceIn(0, MAX_WARMUP_MS)
        markDirtyPreInit(DIRTY_WARMUP_MS)
        _state.update { it.copy(warmUpMs = clamped) }
        controlExecutor.execute {
            persistPrefsLocked { putInt(KEY_USB_WARMUP_MS, clamped) }
            if (UsbDacNative.isLibraryLoaded) UsbDacNative.nativeSetWarmUpMs(clamped)
        }
        PDLog.d(PDLog.USB_DAC, "CFG_WARMUP") { "ms=$clamped" }
    }

    fun setIdleTimeoutSec(sec: Int) {
        val clamped = sec.coerceIn(0, MAX_IDLE_TIMEOUT_SEC)
        markDirtyPreInit(DIRTY_IDLE_TIMEOUT)
        _state.update { it.copy(idleTimeoutSec = clamped) }
        PDLog.d(PDLog.USB_DAC, "CFG_IDLE_TIMEOUT") { "sec=$clamped" }
        controlExecutor.execute {
            persistPrefsLocked { putInt(KEY_USB_IDLE_TIMEOUT_SEC, clamped) }
            synchronized(this) {
                if (isIdleCloseEligibleState(_state.value) && isDirectReady()) {
                    schedulePauseIdleCloseLocked()
                }
            }
        }
    }

    fun setDsdMode(mode: Int) {
        val sanitized = sanitizeDsdMode(mode)
        markDirtyPreInit(DIRTY_DSD_MODE)
        _state.update { it.copy(dsdMode = sanitized) }
        controlExecutor.execute {
            persistPrefsLocked { putInt(KEY_USB_DSD_MODE, sanitized) }
            synchronized(this) {
                if (UsbDacNative.isLibraryLoaded) {
                    UsbDacNative.nativeSetDsdMode(sanitized)
                    reapplyActiveStreamDspOptionsLocked()
                }
            }
        }
        PDLog.d(PDLog.USB_DAC, "CFG_DSD_MODE") { "mode=$sanitized" }
    }

    fun setDsdGainCompensationDb(gainDb: Float) {
        val clamped = sanitizeDsdGainDb(gainDb)
        markDirtyPreInit(DIRTY_DSD_GAIN)
        _state.update { it.copy(dsdGainCompensationDb = clamped) }
        controlExecutor.execute {
            persistPrefsLocked { putFloat(KEY_USB_DSD_GAIN_DB, clamped) }
            synchronized(this) {
                if (UsbDacNative.isLibraryLoaded) {
                    UsbDacNative.nativeSetDsdGainCompensationDb(clamped)
                    reapplyActiveStreamDspOptionsLocked()
                }
            }
        }
        PDLog.d(PDLog.USB_DAC, "CFG_DSD_GAIN") { "db=$clamped" }
    }

    fun setDitherEnabled(enabled: Boolean) {
        markDirtyPreInit(DIRTY_DITHER)
        _state.update { it.copy(ditherEnabled = enabled) }
        controlExecutor.execute {
            persistPrefsLocked { putBoolean(KEY_USB_DITHER_ENABLED, enabled) }
            synchronized(this) {
                if (UsbDacNative.isLibraryLoaded) {
                    UsbDacNative.nativeSetDitherEnabled(enabled)
                    reapplyActiveStreamDspOptionsLocked()
                }
            }
        }
        PDLog.d(PDLog.USB_DAC, "CFG_DITHER") { "enabled=$enabled" }
    }

    fun setResamplerQuality(quality: Int) {
        val sanitized = sanitizeResamplerQuality(quality)
        markDirtyPreInit(DIRTY_RESAMPLER)
        _state.update { it.copy(resamplerQuality = sanitized) }
        controlExecutor.execute {
            persistPrefsLocked { putInt(KEY_USB_RESAMPLER_QUALITY, sanitized) }
            synchronized(this) {
                if (UsbDacNative.isLibraryLoaded) {
                    UsbDacNative.nativeSetResamplerQuality(sanitized)
                    reapplyActiveStreamDspOptionsLocked()
                }
            }
        }
        PDLog.d(PDLog.USB_DAC, "CFG_RESAMPLER") { "quality=$sanitized" }
    }

    fun setKeepAliveAudioEnabled(enabled: Boolean) {
        markDirtyPreInit(DIRTY_KEEP_ALIVE)
        _state.update { it.copy(keepAliveAudioEnabled = enabled) }
        controlExecutor.execute {
            persistPrefsLocked {
                putBoolean(KEY_USB_KEEP_ALIVE_AUDIO, enabled)
                putBoolean(KEY_USB_KEEP_ALIVE_USER_SET, true)
            }
        }
        PDLog.d(PDLog.USB_DAC, "CFG_KEEPALIVE") { "enabled=$enabled" }
    }

    fun setDirectEnabled(enabled: Boolean) {
        if (appContext == null) return
        markDirtyPreInit(DIRTY_DIRECT_ENABLED)
        _state.update { it.copy(directEnabled = enabled) }
        controlExecutor.execute {
            persistPrefsLocked { putBoolean(KEY_USB_DIRECT_ENABLED, enabled) }
            val pending = synchronized(this) {
                if (!_state.value.directEnabled) {
                    PDLog.i(PDLog.USB_DAC, "USB_DIRECT_MODE", "enabled=false action=release_to_hal")
                    detachCurrentDevice(keepDisconnectedState = true)
                    val req = scanConnectedDevicesLocked(attachOrigin = UsbAttachOrigin.SETTINGS_TOGGLE)
                    notifyRoutingChanged()
                    req
                } else {
                    PDLog.i(PDLog.USB_DAC, "USB_DIRECT_MODE", "enabled=true action=scan")
                    scanConnectedDevicesLocked(attachOrigin = UsbAttachOrigin.SETTINGS_TOGGLE)
                }
            }
            if (pending != null) executeAttachWithProbeLock(pending)
        }
    }

    // ═══ Discovery, Permission & Device Attachment ═══
    fun requestPermissionForCurrentDevice() {
        controlExecutor.execute {
            synchronized(this) {
                val device = currentDevice?.takeIf { isDeviceStillConnected(it) }
                    ?: findPreferredAudioDevice()
                    ?: return@execute
                userDeniedDeviceId = -1
                requestPermissionLocked(device)
            }
        }
    }

    fun onUsbDeviceAttachedIntent(device: UsbDevice?) {
        controlExecutor.execute {
            val pending = synchronized(this) {
                val mgr = usbManager ?: return@execute
                if ((device != null) && isUsbAudioDevice(device) && isDeviceStillConnected(device)) {
                    PDLog.i(
                        PDLog.USB_DAC,
                        "USB_ATTACH_INTENT",
                        "dev=${device.productName} vidPid=${formatUsbVidPid(device.vendorId, device.productId)} id=${device.deviceId}",
                    )
                    if (mgr.hasPermission(device)) {
                        userDeniedDeviceId = -1
                        lastPromptedDeviceId = -1
                        lastPromptWasForeground = false
                    }
                    onAudioDeviceFoundLocked(
                        device = device,
                        retryBackgroundPermission = false,
                        requestPermissionIfMissing = false,
                        attachOrigin = UsbAttachOrigin.USB_ATTACH_OR_PERMISSION,
                    )
                } else {
                    scanConnectedDevicesLocked(
                        requestPermissionIfMissing = false,
                        attachOrigin = UsbAttachOrigin.USB_ATTACH_OR_PERMISSION,
                    )
                }
            }
            if (pending != null) executeAttachWithProbeLock(pending)
        }
    }

    fun scanConnectedDevicesAsync(
        retryBackgroundPermission: Boolean = false,
        attachOrigin: UsbAttachOrigin = UsbAttachOrigin.USB_ATTACH_OR_PERMISSION,
    ) {
        controlExecutor.execute {
            runCatching {
                scanConnectedDevices(
                    retryBackgroundPermission = retryBackgroundPermission,
                    attachOrigin = attachOrigin,
                )
            }
        }
    }

    fun scanConnectedDevices(
        retryBackgroundPermission: Boolean = false,
        requestPermissionIfMissing: Boolean = true,
        attachOrigin: UsbAttachOrigin = UsbAttachOrigin.USB_ATTACH_OR_PERMISSION,
    ) {
        val pending = synchronized(this) {
            scanConnectedDevicesLocked(
                retryBackgroundPermission = retryBackgroundPermission,
                requestPermissionIfMissing = requestPermissionIfMissing,
                attachOrigin = attachOrigin,
            )
        }
        if (pending != null) executeAttachWithProbeLock(pending)
    }

    private fun scanConnectedDevicesLocked(
        retryBackgroundPermission: Boolean = false,
        requestPermissionIfMissing: Boolean = true,
        attachOrigin: UsbAttachOrigin = UsbAttachOrigin.USB_ATTACH_OR_PERMISSION,
    ): PendingAttachRequest? {
        usbManager ?: return null
        val device = findPreferredAudioDevice()
        if (device == null) {
            detachCurrentDevice()
            return null
        }
        return onAudioDeviceFoundLocked(device, retryBackgroundPermission, requestPermissionIfMissing, attachOrigin)
    }

    @Synchronized
    fun detachCurrentDevice(keepDisconnectedState: Boolean = false) {
        clearLastOpenedFormat()
        expireStandbyOnNextPause = false
        cancelAllTimersLocked()
        flushPendingVolumePrefsLocked()
        closePerformanceHintSession()

        val wasConnected = currentConnection != null
        if (UsbDacNative.isLibraryLoaded) {
            UsbDacNative.nativeDetach()
            AppLogManager.drainNativeLogs()
        }

        currentConnection?.let { conn ->
            releaseClaimedInterfacesLocked(conn)
            runCatching { conn.close() }
        }
        claimedUsbInterfaces.clear()
        currentConnection = null
        connectedDeviceId = -1
        attachGeneration.incrementAndGet()

        if (!keepDisconnectedState) {
            currentDevice = null
            lastPromptedDeviceId = -1
            lastPromptWasForeground = false
            userDeniedDeviceId = -1
            _state.update(UsbDacState::toDisconnected)
            if (wasConnected) notifyRoutingChanged()
        } else {
            val fallbackStatus = if (currentDevice != null && !_state.value.directEnabled) {
                UsbDacStatus.READY
            } else {
                UsbDacStatus.DISCONNECTED
            }
            _state.update { it.withClearedStream(newStatus = fallbackStatus, clearCapabilities = true) }
        }
    }

    // ═══ Volume & Mute Control ═══
    fun setMaxVolumeSteps(steps: Int) {
        val validSteps = sanitizeVolumeStepScale(steps)
        markDirtyPreInit(DIRTY_VOLUME)
        var oldMax = DEFAULT_VOLUME_STEPS
        var oldStep = 0
        var scaledStep = 0
        _state.update { cur ->
            oldMax = cur.maxVolumeSteps.coerceAtLeast(1)
            oldStep = cur.volumeStep.coerceIn(0, oldMax)
            scaledStep = scaleVolumeStep(oldStep, oldMax, validSteps)
            cur.copy(maxVolumeSteps = validSteps, volumeStep = scaledStep)
        }
        controlExecutor.execute {
            persistPrefsLocked {
                putInt(KEY_USB_MAX_VOLUME_STEPS, validSteps)
                putInt(KEY_USB_VOLUME_STEP, scaledStep)
            }
        }
        PDLog.d(PDLog.USB_DAC, "VOL_SCALE") { "oldMax=$oldMax newMax=$validSteps step=$oldStep->$scaledStep" }
        applyStoredVolumeToDac()
    }

    fun stepVolume(delta: Int, showHud: Boolean = true, source: String = "in_app") {
        setVolumeStep(_state.value.volumeStep + delta, showHud = showHud, source = source)
    }

    fun setVolumeStep(step: Int, showHud: Boolean = false, source: String = "ui") {
        markDirtyPreInit(DIRTY_VOLUME)
        var maxSteps = DEFAULT_VOLUME_STEPS
        var prev = 0
        var clamped = 0
        val newHudTick = if (showHud) System.nanoTime() else 0L
        _state.update { cur ->
            maxSteps = cur.maxVolumeSteps.coerceAtLeast(1)
            prev = cur.volumeStep
            clamped = step.coerceIn(0, maxSteps)
            val unmutedByStep = (clamped > 0) && cur.isMuted
            cur.copy(
                volumeStep = clamped,
                maxVolumeSteps = maxSteps,
                isMuted = !unmutedByStep && cur.isMuted,
                volumeHudTick = if (showHud) newHudTick else cur.volumeHudTick,
            )
        }
        scheduleVolumePrefsPersist()
        if (clamped != prev) {
            scheduleCoalescedVolumeLog(prev, clamped, maxSteps, source)
        }
        applyStoredVolumeToDac()
    }

    fun setMuted(muted: Boolean) {
        var changed = false
        _state.update { cur ->
            if (cur.isMuted == muted) {
                changed = false
                cur
            } else {
                changed = true
                cur.copy(isMuted = muted)
            }
        }
        if (!changed) return
        controlExecutor.execute {
            if (isDirectReady()) {
                val snap = _state.value
                UsbDacNative.nativeSetMuted(snap.isMuted)
                if (!snap.isMuted) {
                    UsbDacNative.nativeSetVolume(normalizedVolumeFromState(snap))
                }
                refreshVolumeAndDspTelemetry()
            }
        }
        PDLog.d(PDLog.USB_DAC, "VOL_MUTE") { "muted=$muted" }
    }

    fun applyStoredVolumeToDac() {
        if (!isDirectReady()) return
        synchronized(volumeDispatchLock) {
            if (volumeDispatchFuture != null) return
            val elapsed = SystemClock.elapsedRealtime() - lastVolumeDispatchRealtimeMs
            val delayMs = (VOLUME_DISPATCH_THROTTLE_MS - elapsed).coerceAtLeast(0L)
            volumeDispatchFuture = controlExecutor.schedule(
                { executeCoalescedVolumeDispatch() },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    // ═══ Stream Lifecycle & Hot Standby ═══
    fun isDirectReady(checkNativeDisconnect: Boolean = true): Boolean = with(_state.value) {
        directEnabled &&
            UsbDacNative.isLibraryLoaded &&
            (currentConnection != null) &&
            (!checkNativeDisconnect || !UsbDacNative.nativeIsDeviceDisconnected()) &&
            isConnectedStatus()
    }

    @Synchronized
    fun handleNativeDeviceDisconnected() {
        if (!UsbDacNative.isLibraryLoaded || !UsbDacNative.nativeIsDeviceDisconnected()) return
        val disconnectedGen = attachGeneration.get()
        markDisconnectedStateLocked("native_iso_disconnect")
        closeStreamInternal(scheduleDetachOnDisconnect = false)
        controlExecutor.execute {
            synchronized(this) {
                if ((attachGeneration.get() == disconnectedGen) &&
                    (!UsbDacNative.isLibraryLoaded ||
                        UsbDacNative.nativeIsDeviceDisconnected() ||
                        (currentConnection == null))
                ) {
                    detachCurrentDevice()
                }
            }
        }
    }

    fun expireHotStandbyNow(reason: String) {
        controlExecutor.execute {
            synchronized(this) {
                if (!isDirectReady()) return@execute
                PerfTrace.section("PD:Audio:ExpireHotStandby") {
                    val status = _state.value.status
                    if ((status != UsbDacStatus.PAUSED) && (status != UsbDacStatus.STREAMING)) return@section
                    expireStandbyOnNextPause = (status == UsbDacStatus.STREAMING)
                    scheduleStandbyExpireDebounceLocked(reason)
                }
            }
        }
    }

    fun scheduleDeferredStreamClose(delayMs: Long = DEFERRED_STREAM_CLOSE_MS) {
        synchronized(this) {
            cancelDeferredStreamCloseLocked()
            val token = deferredCloseToken.get()
            deferredStreamCloseFuture = controlExecutor.schedule(
                {
                    synchronized(this) {
                        if (deferredCloseToken.get() != token) return@synchronized
                        deferredStreamCloseFuture = null
                        val snap = _state.value
                        if (isDirectReady() &&
                            ((snap.status == UsbDacStatus.STREAMING) || isIdleCloseEligibleState(snap))
                        ) {
                            closeStream()
                        }
                    }
                },
                delayMs.coerceAtLeast(0L),
                TimeUnit.MILLISECONDS,
            )
        }
    }

    fun openStream(
        sampleRate: Int,
        channels: Int,
        preferredBitDepth: Int,
        inputEncoding: Int = UsbDacNative.ENCODING_PCM_16BIT,
    ): Boolean = PerfTrace.section("PD:Audio:OpenStream") {
        var shouldSyncVolume = false
        val ok = synchronized(this) {
            if (!isDirectReady()) return@section false
            cancelPauseIdleCloseLocked()
            cancelDeferredStreamCloseLocked()

            val prev = _state.value
            val prevGen = UsbDacNative.nativeGetStreamGeneration()

            val opened = UsbDacNative.nativeOpenStream(
                sampleRate,
                channels,
                preferredBitDepth,
                inputEncoding,
                prev.warmUpMs,
            )
            AppLogManager.drainNativeLogs()

            if (opened) {
                expireStandbyOnNextPause = false
                val activeGen = UsbDacNative.nativeGetStreamGeneration()
                val reusedNativeStream = (prevGen > 0L) && (activeGen == prevGen)
                val telemetry = readNativeStreamTelemetry()
                val effInputBits = effectiveInputBitDepth(inputEncoding, preferredBitDepth)

                lastOpenedInputSampleRate = sampleRate
                lastOpenedInputBitDepth = effInputBits
                lastOpenedPreferredBitDepth = preferredBitDepth
                lastOpenedInputChannels = channels
                lastOpenedInputEncoding = inputEncoding

                _state.update {
                    it.copy(
                        inputSampleRate = sampleRate,
                        inputBitDepth = effInputBits,
                        inputChannels = channels,
                        inputEncoding = inputEncoding,
                        activeSampleRate = telemetry.activeSampleRate,
                        activeBitDepth = telemetry.activeBitDepth,
                        activeChannels = telemetry.activeChannels,
                        activeOutputMode = telemetry.activeOutputMode,
                        activeDspFlags = telemetry.activeDspFlags,
                        clockSyncMode = telemetry.clockSyncMode,
                        feedbackLocked = telemetry.feedbackLocked,
                        clockDriftPpmX10 = telemetry.clockDriftPpmX10,
                        underrunCount = telemetry.underrunCount,
                        stallCount = telemetry.stallCount,
                        maxStallMs = telemetry.maxStallMs,
                        softwareVolumeBypassed = telemetry.softwareVolumeBypassed,
                    )
                }

                val sameActiveFormat =
                    (prev.status == UsbDacStatus.STREAMING) &&
                        (telemetry.activeSampleRate == prev.activeSampleRate) &&
                        (telemetry.activeBitDepth == prev.activeBitDepth) &&
                        (telemetry.activeOutputMode == prev.activeOutputMode)
                shouldSyncVolume = prev.status != UsbDacStatus.STREAMING
                PDLog.i(
                    PDLog.USB_DAC,
                    if (reusedNativeStream) "STREAM_REUSE" else "STREAM_OPEN",
                    "req=${sampleRate}Hz/${preferredBitDepth}b/${channels}ch/enc=$inputEncoding " +
                        "wire=${telemetry.activeSampleRate}Hz/${telemetry.activeBitDepth}b/${telemetry.activeChannels}ch " +
                        "mode=${usbOutputModeLabel(telemetry.activeOutputMode)} " +
                        "dsp=0x${telemetry.activeDspFlags.toString(16)} " +
                        "warmMs=${if (reusedNativeStream) 0 else prev.warmUpMs}",
                )

                if (prev.status == UsbDacStatus.STREAMING) {
                    if (!sameActiveFormat) {
                        PDLog.d(PDLog.USB_DAC, "STREAM_STATE") {
                            "state=STREAMING rate=${telemetry.activeSampleRate} " +
                                "bits=${telemetry.activeBitDepth} mode=${usbOutputModeLabel(telemetry.activeOutputMode)}"
                        }
                        schedulePostStreamVolumeSyncLocked()
                    }
                    startTelemetryHeartbeatLocked()
                    if (!sameActiveFormat || (perfHintSession == null)) {
                        updatePerformanceHintSession(Process.myTid())
                    }
                } else if ((prev.status == UsbDacStatus.PAUSED) || (prev.status == UsbDacStatus.READY)) {
                    schedulePauseIdleCloseLocked()
                }
            } else {
                handleOpenStreamFailureLocked(sampleRate, channels, preferredBitDepth, inputEncoding)
            }
            opened
        }
        if (ok && shouldSyncVolume) {
            dispatchVolumeAndMuteAsync()
        }
        ok
    }

    @Synchronized
    fun setStreaming(streaming: Boolean) {
        if (!streaming) {
            pauseStreamingLocked(_state.value)
            return
        }
        if (!isDirectReady()) return
        val telemetry = readNativeStreamTelemetry()
        if (telemetry.activeSampleRate <= 0) return

        expireStandbyOnNextPause = false
        cancelPauseIdleCloseLocked()
        cancelDeferredStreamCloseLocked()

        val inRate = lastOpenedInputSampleRate
        val inBits = lastOpenedInputBitDepth
        val inCh = lastOpenedInputChannels
        val inEnc = lastOpenedInputEncoding

        var stateChanged = false
        _state.update { cur ->
            val changed = (cur.status != UsbDacStatus.STREAMING) ||
                (cur.inputSampleRate != inRate) ||
                (cur.activeSampleRate != telemetry.activeSampleRate) ||
                (cur.activeBitDepth != telemetry.activeBitDepth) ||
                (cur.activeOutputMode != telemetry.activeOutputMode) ||
                (cur.activeDspFlags != telemetry.activeDspFlags)
            stateChanged = changed
            if (!changed) return@update cur
            cur.copy(
                status = UsbDacStatus.STREAMING,
                inputSampleRate = inRate,
                inputBitDepth = inBits,
                inputChannels = inCh,
                inputEncoding = inEnc,
                activeSampleRate = telemetry.activeSampleRate,
                activeBitDepth = telemetry.activeBitDepth,
                activeChannels = telemetry.activeChannels,
                activeOutputMode = telemetry.activeOutputMode,
                activeDspFlags = telemetry.activeDspFlags,
                clockSyncMode = telemetry.clockSyncMode,
                feedbackLocked = telemetry.feedbackLocked,
                clockDriftPpmX10 = telemetry.clockDriftPpmX10,
                underrunCount = telemetry.underrunCount,
                stallCount = telemetry.stallCount,
                maxStallMs = telemetry.maxStallMs,
                softwareVolumeBypassed = telemetry.softwareVolumeBypassed,
            )
        }
        if (stateChanged) {
            PDLog.i(
                PDLog.USB_DAC,
                "STREAM_STATE",
                "state=STREAMING rate=${telemetry.activeSampleRate} " +
                    "bits=${telemetry.activeBitDepth} mode=${usbOutputModeLabel(telemetry.activeOutputMode)}",
            )
            AppLogManager.drainNativeLogs()
            schedulePostStreamVolumeSyncLocked()
        }
        startTelemetryHeartbeatLocked()
        updatePerformanceHintSession(Process.myTid())
    }

    @Synchronized
    fun closeStream() {
        closeStreamInternal(scheduleDetachOnDisconnect = true)
    }

    // ═══ Telemetry, Power & ADPF Hints ═══
    fun refreshStreamTelemetry() {
        if (!isDirectReady()) return
        val gen = attachGeneration.get()
        if (UsbDacNative.nativeHasPendingLogs()) {
            AppLogManager.drainNativeLogs()
        }
        val t = readNativeStreamTelemetry()
        _state.update { cur ->
            if ((attachGeneration.get() != gen) || !cur.isConnectedStatus()) return@update cur
            val hasOpenStream = (cur.status == UsbDacStatus.STREAMING) || (cur.status == UsbDacStatus.PAUSED)
            val nextRate = if (hasOpenStream) t.activeSampleRate else cur.activeSampleRate
            val nextBits = if (hasOpenStream) t.activeBitDepth else cur.activeBitDepth
            val nextCh = if (hasOpenStream) t.activeChannels else cur.activeChannels
            val nextMode = if (hasOpenStream) t.activeOutputMode else cur.activeOutputMode
            val nextSync = if (hasOpenStream) t.clockSyncMode else cur.clockSyncMode
            val nextLocked = if (hasOpenStream) t.feedbackLocked else cur.feedbackLocked
            val nextDrift = if (hasOpenStream) t.clockDriftPpmX10 else cur.clockDriftPpmX10
            val nextUnderrun = if (hasOpenStream) t.underrunCount else cur.underrunCount
            val nextStall = if (hasOpenStream) t.stallCount else cur.stallCount
            val nextMaxStall = if (hasOpenStream) t.maxStallMs else cur.maxStallMs
            if ((cur.activeSampleRate == nextRate) &&
                (cur.activeBitDepth == nextBits) &&
                (cur.activeChannels == nextCh) &&
                (cur.activeOutputMode == nextMode) &&
                (cur.activeDspFlags == t.activeDspFlags) &&
                (cur.clockSyncMode == nextSync) &&
                (cur.feedbackLocked == nextLocked) &&
                (cur.clockDriftPpmX10 == nextDrift) &&
                (cur.underrunCount == nextUnderrun) &&
                (cur.stallCount == nextStall) &&
                (cur.maxStallMs == nextMaxStall) &&
                (cur.softwareVolumeBypassed == t.softwareVolumeBypassed)
            ) {
                return@update cur
            }
            cur.copy(
                activeSampleRate = nextRate,
                activeBitDepth = nextBits,
                activeChannels = nextCh,
                activeOutputMode = nextMode,
                activeDspFlags = t.activeDspFlags,
                clockSyncMode = nextSync,
                feedbackLocked = nextLocked,
                clockDriftPpmX10 = nextDrift,
                underrunCount = nextUnderrun,
                stallCount = nextStall,
                maxStallMs = nextMaxStall,
                softwareVolumeBypassed = t.softwareVolumeBypassed,
            )
        }
    }

    fun reportWakeLockHeld(held: Boolean) {
        _state.update { cur -> if (cur.wakeLockHeld == held) cur else cur.copy(wakeLockHeld = held) }
    }

    fun notifyUiInteractionBurst(urbHoldMs: Int = 0, adpfBoostMs: Int = 400) {
        if (!UsbDacNative.isLibraryLoaded) return
        val st = _state.value.status
        if ((st == UsbDacStatus.STREAMING) || (st == UsbDacStatus.PAUSED)) {
            UsbDacNative.nativeNotifyUiInteractionBurst(urbHoldMs, adpfBoostMs)
        }
    }

    fun drainNativeLogsAsync() {
        controlExecutor.execute { runCatching { AppLogManager.drainNativeLogs() } }
    }

    fun setHalHiResPerfHint(active: Boolean) {
        if ((Build.VERSION.SDK_INT < Build.VERSION_CODES.S) || active) return
        if ((perfHintSession == null) && (perfHintRetryFuture == null)) return
        adpfExecutor.execute {
            runCatching {
                if (_state.value.status != UsbDacStatus.STREAMING) {
                    closePerformanceHintSessionLocked()
                }
            }
        }
    }

    fun refreshPerformanceHintSession(callerTid: Int = Process.myTid()) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (_state.value.status == UsbDacStatus.STREAMING) {
            updatePerformanceHintSession(callerTid)
        }
    }

    // ═══ Private Helpers — Hydration & Preferences ═══
    private fun hydrateOnControlWorker(ctx: Context) {
        synchronized(this) {
            if (initCompleted.get()) return
            try {
                PerfTrace.section("PD:Audio:UsbDacInit") {
                    UsbDacNative.ensureLoaded()
                    usbManager = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager
                    audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

                    val prefs = ctx.getSharedPreferences(USB_DAC_PREFS_NAME, Context.MODE_PRIVATE).also {
                        cachedPrefs = it
                    }
                    val enabled = prefs.getBoolean(KEY_USB_DIRECT_ENABLED, true)
                    val warmUp = prefs.getInt(KEY_USB_WARMUP_MS, DEFAULT_WARMUP_MS).coerceIn(0, MAX_WARMUP_MS)
                    val idleTimeoutSec = prefs.getInt(KEY_USB_IDLE_TIMEOUT_SEC, DEFAULT_IDLE_TIMEOUT_SEC)
                        .coerceIn(0, MAX_IDLE_TIMEOUT_SEC)
                    val keepAlive = prefs.getBoolean(KEY_USB_KEEP_ALIVE_USER_SET, false) &&
                        prefs.getBoolean(KEY_USB_KEEP_ALIVE_AUDIO, false)
                    val maxSteps = sanitizeVolumeStepScale(prefs.getInt(KEY_USB_MAX_VOLUME_STEPS, DEFAULT_VOLUME_STEPS))
                    val safeCap = safeCapStepForScale(maxSteps)
                    val savedStep = if (prefs.contains(KEY_USB_VOLUME_STEP)) {
                        val stored = prefs.getInt(KEY_USB_VOLUME_STEP, safeCap).coerceIn(0, maxSteps)
                        if (!prefs.getBoolean(KEY_USB_SAFE_INIT_APPLIED, false) && (stored > safeCap)) {
                            safeCap
                        } else {
                            stored
                        }
                    } else {
                        readSystemStreamVolumeStep(maxSteps).coerceAtMost(safeCap)
                    }
                    val dsdMode = sanitizeDsdMode(prefs.getInt(KEY_USB_DSD_MODE, UsbDacNative.DSD_MODE_AUTO))
                    val dsdGainDb = sanitizeDsdGainDb(prefs.getFloat(KEY_USB_DSD_GAIN_DB, DEFAULT_DSD_GAIN_DB))
                    val ditherEnabled = prefs.getBoolean(KEY_USB_DITHER_ENABLED, true)
                    val resamplerQuality = sanitizeResamplerQuality(
                        prefs.getInt(KEY_USB_RESAMPLER_QUALITY, UsbDacNative.RESAMPLER_QUALITY_HIGH),
                    )
                    val dirty = dirtyPreInitMask.get()

                    _state.update { cur ->
                        cur.copy(
                            directEnabled = if ((dirty and DIRTY_DIRECT_ENABLED) != 0) cur.directEnabled else enabled,
                            warmUpMs = if ((dirty and DIRTY_WARMUP_MS) != 0) cur.warmUpMs else warmUp,
                            idleTimeoutSec = if ((dirty and DIRTY_IDLE_TIMEOUT) != 0) cur.idleTimeoutSec else idleTimeoutSec,
                            volumeStep = if ((dirty and DIRTY_VOLUME) != 0) cur.volumeStep else savedStep,
                            maxVolumeSteps = if ((dirty and DIRTY_VOLUME) != 0) cur.maxVolumeSteps else maxSteps,
                            dsdMode = if ((dirty and DIRTY_DSD_MODE) != 0) cur.dsdMode else dsdMode,
                            dsdGainCompensationDb = if ((dirty and DIRTY_DSD_GAIN) != 0) cur.dsdGainCompensationDb else dsdGainDb,
                            ditherEnabled = if ((dirty and DIRTY_DITHER) != 0) cur.ditherEnabled else ditherEnabled,
                            resamplerQuality = if ((dirty and DIRTY_RESAMPLER) != 0) cur.resamplerQuality else resamplerQuality,
                            keepAliveAudioEnabled = if ((dirty and DIRTY_KEEP_ALIVE) != 0) cur.keepAliveAudioEnabled else keepAlive,
                        )
                    }

                    AudiophileDspManager.initSync(ctx)
                    syncUsbNativeOptionsOnly()
                    registerReceiversLocked(ctx)
                }
            } finally {
                initCompleted.set(true)
                initCompletedLatch.countDown()
            }
        }
        scanConnectedDevices(attachOrigin = UsbAttachOrigin.STARTUP_SCAN)
    }

    private fun registerReceiversLocked(ctx: Context) {
        if (receiverRegistered) return
        val usbFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        val permFilter = IntentFilter(ACTION_USB_PERMISSION)
        ContextCompat.registerReceiver(ctx, usbReceiver, usbFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(ctx, usbPermissionReceiver, permFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
    }

    private fun markDirtyPreInit(flag: Int) {
        if (!initCompleted.get()) {
            dirtyPreInitMask.updateAndGet { it or flag }
        }
    }

    private fun getOrOpenPrefs(): SharedPreferences? =
        cachedPrefs ?: appContext?.getSharedPreferences(USB_DAC_PREFS_NAME, Context.MODE_PRIVATE)?.also {
            cachedPrefs = it
        }

    private fun persistPrefsLocked(block: SharedPreferences.Editor.() -> Unit) {
        getOrOpenPrefs()?.edit(action = block)
    }

    private fun scheduleVolumePrefsPersist() {
        synchronized(volumeDispatchLock) {
            runCatching { volumePrefsPersistFuture?.cancel(false) }
            volumePrefsPersistFuture = controlExecutor.schedule(
                { flushPendingVolumePrefsLocked() },
                VOLUME_PREFS_PERSIST_DELAY_MS,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun flushPendingVolumePrefsLocked() {
        synchronized(volumeDispatchLock) {
            runCatching { volumePrefsPersistFuture?.cancel(false) }
            volumePrefsPersistFuture = null
        }
        val step = _state.value.volumeStep
        persistPrefsLocked { putInt(KEY_USB_VOLUME_STEP, step) }
    }

    // ═══ Private Helpers — USB Discovery & Broadcast Handling ═══
    private fun handleUsbAttachedBroadcast(device: UsbDevice?) {
        val pending = synchronized(this) {
            if ((device != null) && isUsbAudioDevice(device)) {
                PDLog.i(
                    PDLog.USB_DAC,
                    "USB_ATTACH_BCAST",
                    "dev=${device.productName} vidPid=${formatUsbVidPid(device.vendorId, device.productId)} id=${device.deviceId}",
                )
                if (userDeniedDeviceId == device.deviceId) userDeniedDeviceId = -1
                if (hasIsoOutAudioEndpoint(device) || (findPreferredAudioDevice()?.deviceId == device.deviceId)) {
                    onAudioDeviceFoundLocked(
                        device,
                        retryBackgroundPermission = false,
                        requestPermissionIfMissing = false,
                    )
                } else {
                    scanConnectedDevicesLocked(requestPermissionIfMissing = false)
                }
            } else {
                PDLog.d(PDLog.USB_DAC, "USB_ATTACH_RESCAN") { "dev=${device?.productName}" }
                scanConnectedDevicesLocked(requestPermissionIfMissing = false)
            }
        }
        if (pending != null) executeAttachWithProbeLock(pending)
    }

    private fun handleUsbDetachedBroadcast(device: UsbDevice?) {
        val pending = synchronized(this) {
            val matchesActive = (device != null) &&
                ((currentDevice?.deviceId == device.deviceId) || (connectedDeviceId == device.deviceId))
            if ((device == null) || (!matchesActive && !isUsbAudioDevice(device))) return
            PDLog.i(
                PDLog.USB_DAC,
                "USB_DETACH_BCAST",
                "dev=${device.productName} vidPid=${formatUsbVidPid(device.vendorId, device.productId)} id=${device.deviceId}",
            )
            if (userDeniedDeviceId == device.deviceId) userDeniedDeviceId = -1
            if (lastPromptedDeviceId == device.deviceId) {
                lastPromptedDeviceId = -1
                lastPromptWasForeground = false
            }
            if (matchesActive || (findPreferredAudioDevice() == null)) {
                detachCurrentDevice()
                if (findPreferredAudioDevice() != null) {
                    scanConnectedDevicesLocked()
                } else {
                    null
                }
            } else {
                scanConnectedDevicesLocked()
            }
        }
        if (pending != null) executeAttachWithProbeLock(pending)
    }

    private fun handleUsbPermissionResult(device: UsbDevice?, granted: Boolean) {
        var checkRoutingFallback = false
        val pending = synchronized(this) {
            PDLog.i(
                PDLog.USB_DAC,
                "USB_PERM_RESULT",
                "granted=$granted dev=${device?.productName} id=${device?.deviceId}",
            )
            if (device == null) return
            if (granted && isUsbAudioDevice(device)) {
                userDeniedDeviceId = -1
                lastPromptedDeviceId = -1
                lastPromptWasForeground = false
                if (!isDeviceStillConnected(device)) {
                    return@synchronized scanConnectedDevicesLocked()
                }
                if (_state.value.directEnabled) {
                    checkRoutingFallback = true
                    return@synchronized PendingAttachRequest(
                        device = device,
                        notifyRouting = true,
                        attachOrigin = UsbAttachOrigin.USB_ATTACH_OR_PERMISSION,
                    )
                }
                return
            }

            if (!isUsbAudioDevice(device)) return
            val matchesTracked = (currentDevice?.deviceId == device.deviceId) ||
                (lastPromptedDeviceId == device.deviceId)
            if (!matchesTracked || !isDeviceStillConnected(device)) return

            userDeniedDeviceId = device.deviceId
            lastPromptedDeviceId = device.deviceId
            lastPromptWasForeground = true
            _state.update {
                it.copy(
                    status = UsbDacStatus.PERMISSION_REQUIRED,
                    deviceName = formatDeviceName(device),
                    devicePath = device.deviceName,
                    vendorId = device.vendorId,
                    productId = device.productId,
                    errorMessage = "USB permission denied",
                )
            }
            null
        }
        if (pending != null) {
            executeAttachWithProbeLock(pending)
            if (checkRoutingFallback && !isDirectReady()) notifyRoutingChanged()
        }
    }

    private fun findPreferredAudioDevice(): UsbDevice? {
        val mgr = usbManager ?: return null
        var bestPlayback: UsbDevice? = null
        var bestFallback: UsbDevice? = null
        for (device in mgr.deviceList.values) {
            if (!isUsbAudioDevice(device)) continue
            if (hasIsoOutAudioEndpoint(device)) {
                if ((bestPlayback == null) || (device.deviceId < bestPlayback.deviceId)) {
                    bestPlayback = device
                }
            } else if ((bestFallback == null) || (device.deviceId < bestFallback.deviceId)) {
                bestFallback = device
            }
        }
        return bestPlayback ?: bestFallback
    }

    private fun isDeviceStillConnected(device: UsbDevice): Boolean {
        val mgr = usbManager ?: return false
        return mgr.deviceList.values.any { it.deviceId == device.deviceId }
    }

    private fun isUsbAudioDevice(device: UsbDevice): Boolean {
        if (device.deviceClass == UsbConstants.USB_CLASS_AUDIO) return true
        for (i in 0 until device.interfaceCount) {
            if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_AUDIO) return true
        }
        return false
    }

    private fun hasIsoOutAudioEndpoint(device: UsbDevice): Boolean {
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass != UsbConstants.USB_CLASS_AUDIO) continue
            for (j in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(j)
                if ((ep.direction == UsbConstants.USB_DIR_OUT) &&
                    (ep.type == UsbConstants.USB_ENDPOINT_XFER_ISOC)
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun onAudioDeviceFoundLocked(
        device: UsbDevice,
        retryBackgroundPermission: Boolean,
        requestPermissionIfMissing: Boolean = true,
        attachOrigin: UsbAttachOrigin = UsbAttachOrigin.USB_ATTACH_OR_PERMISSION,
    ): PendingAttachRequest? {
        val mgr = usbManager ?: return null
        val alreadyAttached = isSameDeviceAttachedLocked(device)
        currentDevice = device

        if (!_state.value.directEnabled) {
            _state.update {
                it.withClearedStream(newStatus = UsbDacStatus.READY, clearCapabilities = true).copy(
                    deviceName = formatDeviceName(device),
                    devicePath = device.deviceName,
                    vendorId = device.vendorId,
                    productId = device.productId,
                )
            }
            return null
        }

        if (mgr.hasPermission(device)) {
            if (userDeniedDeviceId == device.deviceId) userDeniedDeviceId = -1
            if (!alreadyAttached) {
                return PendingAttachRequest(
                    device = device,
                    notifyRouting = true,
                    attachOrigin = attachOrigin,
                )
            }
            return null
        }

        if (currentConnection != null) {
            detachCurrentDevice(keepDisconnectedState = true)
        }
        _state.update {
            it.withClearedStream(newStatus = UsbDacStatus.PERMISSION_REQUIRED, clearCapabilities = true).copy(
                deviceName = formatDeviceName(device),
                devicePath = device.deviceName,
                vendorId = device.vendorId,
                productId = device.productId,
                errorMessage = if (device.deviceId == userDeniedDeviceId) "USB permission denied" else null,
            )
        }
        val isNewDeviceInstance = device.deviceId != lastPromptedDeviceId
        val shouldRetryInForeground = retryBackgroundPermission &&
            activityForeground &&
            !lastPromptWasForeground &&
            (device.deviceId != userDeniedDeviceId)
        if (!requestPermissionIfMissing) {
            if (isNewDeviceInstance) {
                lastPromptedDeviceId = device.deviceId
                lastPromptWasForeground = shouldTreatSystemUsbPromptAsForeground(
                    activityForeground = activityForeground,
                    lastActivityPausedRealtimeMs = lastActivityPausedRealtimeMs,
                    nowRealtimeMs = SystemClock.elapsedRealtime(),
                )
            }
            return null
        }
        if (isNewDeviceInstance || shouldRetryInForeground) {
            requestPermissionLocked(device)
        }
        return null
    }

    private fun isSameDeviceAttachedLocked(device: UsbDevice): Boolean = with(_state.value) {
        (currentConnection != null) &&
            (connectedDeviceId == device.deviceId) &&
            (vendorId == device.vendorId) &&
            (productId == device.productId) &&
            isConnectedStatus()
    }

    private fun requestPermissionLocked(device: UsbDevice) {
        val mgr = usbManager ?: return
        val ctx = appContext ?: return
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(
            ctx,
            device.deviceId,
            Intent(ACTION_USB_PERMISSION).setPackage(ctx.packageName),
            flags,
        )
        lastPromptedDeviceId = device.deviceId
        lastPromptWasForeground = activityForeground
        PDLog.i(
            PDLog.USB_DAC,
            "USB_PERM_REQ",
            "dev=${formatDeviceName(device)} id=${device.deviceId} fg=$activityForeground",
        )
        mgr.requestPermission(device, pi)
    }

    private fun executeAttachWithProbeLock(request: PendingAttachRequest) {
        val device = request.device
        UsbDacNative.ensureLoaded()
        appContext?.let { AudiophileDspManager.initSync(it) }
        val devLabel = formatDeviceName(device)
        val devicePath = device.deviceName

        var attachedOk = false
        synchronized(attachProbeLock) {
            val mgr = usbManager ?: return
            val preProbeGen = synchronized(this) {
                if (!UsbDacNative.isLibraryLoaded) {
                    PDLog.e(PDLog.USB_DAC, "DAC_ATTACH_ERR", "reason=native_lib_not_loaded dev=$devLabel")
                    publishAttachErrorLocked(device, devLabel, "Native USB DAC library not loaded")
                    return
                }
                if (!_state.value.directEnabled || !isDeviceStillConnected(device) || isSameDeviceAttachedLocked(device)) {
                    return
                }
                detachCurrentDevice(keepDisconnectedState = true)
                attachGeneration.get()
            }

            val conn = mgr.openDevice(device)
            if (conn == null) {
                PDLog.e(PDLog.USB_DAC, "DAC_ATTACH_ERR", "reason=open_device_null dev=$devLabel")
                synchronized(this) {
                    if ((attachGeneration.get() == preProbeGen) && _state.value.directEnabled) {
                        publishAttachErrorLocked(device, devLabel, "Failed to open USB device connection")
                    }
                }
                return
            }

            var committed = false
            var nativeAttached = false
            val claimedLocal = ArrayList<UsbInterface>(4)
            try {
                val rawDescriptors = conn.rawDescriptors
                if ((rawDescriptors == null) || rawDescriptors.isEmpty()) {
                    PDLog.e(PDLog.USB_DAC, "DAC_ATTACH_ERR", "reason=empty_descriptors dev=$devLabel")
                    synchronized(this) {
                        if ((attachGeneration.get() == preProbeGen) && _state.value.directEnabled) {
                            publishAttachErrorLocked(device, devLabel, "Empty USB descriptors")
                        }
                    }
                    return
                }

                claimAudioInterfacesForceLocal(device, conn, claimedLocal)
                val attached = UsbDacNative.nativeAttach(conn.fileDescriptor, devicePath, rawDescriptors)
                AppLogManager.drainNativeLogs()
                if (!attached) {
                    PDLog.e(PDLog.USB_DAC, "DAC_ATTACH_ERR", "reason=unsupported_uac descLen=${rawDescriptors.size}")
                    synchronized(this) {
                        if ((attachGeneration.get() == preProbeGen) && _state.value.directEnabled) {
                            publishAttachErrorLocked(device, devLabel, "Unsupported UAC audio descriptors")
                        }
                    }
                    return
                }

                nativeAttached = true
                syncUsbNativeOptionsOnly()

                val uacVer = UsbDacNative.nativeGetUacVersion()
                val rates = UsbDacNative.nativeGetSupportedSampleRates().toList()
                val depths = UsbDacNative.nativeGetSupportedBitDepths().toList()
                val maxChannels = UsbDacNative.nativeGetMaxSupportedChannels().coerceAtLeast(1)
                val supportsNativeDsd = UsbDacNative.nativeSupportsNativeDsd()
                val supportsDop = UsbDacNative.nativeSupportsDop()
                val maxDsdRate = UsbDacNative.nativeGetMaxDsdRate()
                val hasHwVol = UsbDacNative.nativeHasHardwareVolume()
                val volRange = UsbDacNative.nativeGetHardwareVolumeRangeDb256()
                val volMin = volRange.getOrElse(0) { 0 }
                val volMax = volRange.getOrElse(1) { 0 }
                val volRes = volRange.getOrElse(2) { 256 }
                val swVolBypass = UsbDacNative.nativeIsSoftwareVolumeBypassed()

                PDLog.i(
                    PDLog.USB_DAC,
                    "DAC_READY",
                    "dev=$devLabel vidPid=${formatUsbVidPid(device.vendorId, device.productId)} path=$devicePath " +
                        "uac=0x${uacVer.toString(16)} hwVol=$hasHwVol[$volMin..$volMax/$volRes] " +
                        "maxCh=$maxChannels nativeDsd=$supportsNativeDsd dop=$supportsDop maxDsd=$maxDsdRate " +
                        "rates=$rates depths=$depths fd=${conn.fileDescriptor}",
                )

                committed = synchronized(this) {
                    val superseded = (attachGeneration.get() != preProbeGen) ||
                        !_state.value.directEnabled ||
                        !isDeviceStillConnected(device)
                    if (superseded) {
                        false
                    } else {
                        val (safeVolumeStep, wasSafeAdjusted) = applyFirstPermissionSafeVolumeIfNeededLocked(device)
                        val adjustedTick = if (wasSafeAdjusted) System.nanoTime() else 0L
                        clearLastOpenedFormat()

                        val snap = _state.value
                        val maxSteps = snap.maxVolumeSteps.coerceAtLeast(1)
                        val safeNormalized = safeVolumeStep.toFloat() / maxSteps.toFloat()
                        UsbDacNative.nativeSetVolume(safeNormalized)
                        UsbDacNative.nativeSetMuted(snap.isMuted)

                        if (request.attachOrigin == UsbAttachOrigin.USB_ATTACH_OR_PERMISSION) {
                            preDirectSwitchListeners.forEach { it.invoke() }
                        }

                        claimedUsbInterfaces.clear()
                        claimedUsbInterfaces.addAll(claimedLocal)
                        currentDevice = device
                        currentConnection = conn
                        connectedDeviceId = device.deviceId
                        attachGeneration.incrementAndGet()

                        _state.update { prev ->
                            prev.withClearedStream(newStatus = UsbDacStatus.READY).copy(
                                deviceName = devLabel,
                                devicePath = devicePath,
                                vendorId = device.vendorId,
                                productId = device.productId,
                                uacVersion = uacVer,
                                supportedSampleRates = rates,
                                supportedBitDepths = depths,
                                maxSupportedChannels = maxChannels,
                                supportsNativeDsd = supportsNativeDsd,
                                supportsDop = supportsDop,
                                maxDsdRate = maxDsdRate,
                                hasHardwareVolume = hasHwVol,
                                hardwareVolumeMinDb256 = volMin,
                                hardwareVolumeMaxDb256 = volMax,
                                hardwareVolumeResDb256 = volRes,
                                softwareVolumeBypassed = swVolBypass,
                                volumeStep = safeVolumeStep,
                                volumeHudTick = if (wasSafeAdjusted) adjustedTick else prev.volumeHudTick,
                                errorMessage = null,
                            )
                        }
                        true
                    }
                }
                attachedOk = committed
            } catch (t: Throwable) {
                PDLog.e(PDLog.USB_DAC, "DAC_ATTACH_ERR", "reason=exception dev=$devLabel err=${t.message}", t)
                synchronized(this) {
                    if ((attachGeneration.get() == preProbeGen) && _state.value.directEnabled) {
                        publishAttachErrorLocked(device, devLabel, t.message ?: "USB DAC attach failed")
                    }
                }
                return
            } finally {
                if (!committed) {
                    if (nativeAttached && UsbDacNative.isLibraryLoaded) {
                        runCatching { UsbDacNative.nativeDetach() }
                    }
                    releaseClaimedInterfacesLocal(conn, claimedLocal)
                    runCatching { conn.close() }
                }
            }
        }

        if (!attachedOk) return
        if (request.attachOrigin == UsbAttachOrigin.USB_ATTACH_OR_PERMISSION) {
            permissionGrantedListeners.forEach { it.invoke() }
        }
        AudiophileDspManager.refreshConnectedOutputDevice(syncNativeImmediately = true)
        refreshVolumeAndDspTelemetry()
        if (request.notifyRouting) notifyRoutingChanged()
    }

    private fun publishAttachErrorLocked(device: UsbDevice, label: String, message: String) {
        _state.update {
            it.withClearedStream(newStatus = UsbDacStatus.ERROR, clearCapabilities = true).copy(
                deviceName = label,
                devicePath = device.deviceName,
                vendorId = device.vendorId,
                productId = device.productId,
                errorMessage = message,
            )
        }
    }

    private fun claimAudioInterfacesForceLocal(
        device: UsbDevice,
        conn: UsbDeviceConnection,
        outClaimed: MutableList<UsbInterface>,
    ) {
        outClaimed.clear()
        val seenIds = HashSet<Int>(4)
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass != UsbConstants.USB_CLASS_AUDIO) continue
            if ((iface.interfaceSubclass != USB_SUBCLASS_AUDIOCONTROL) &&
                (iface.interfaceSubclass != USB_SUBCLASS_AUDIOSTREAMING)
            ) {
                continue
            }
            if (!seenIds.add(iface.id)) continue

            val claimed = runCatching { conn.claimInterface(iface, true) }.getOrElse { false }
            if (claimed) {
                outClaimed.add(iface)
                PDLog.d(PDLog.USB_DAC, "USB_IFACE_CLAIM") { "id=${iface.id} sub=${iface.interfaceSubclass} force=true" }
            } else {
                PDLog.w(PDLog.USB_DAC, "USB_IFACE_CLAIM_FAIL", "id=${iface.id} sub=${iface.interfaceSubclass} force=true")
            }
        }
    }

    private fun releaseClaimedInterfacesLocal(conn: UsbDeviceConnection, ifaces: List<UsbInterface>) {
        for (i in ifaces.lastIndex downTo 0) {
            runCatching { conn.releaseInterface(ifaces[i]) }
        }
    }

    private fun releaseClaimedInterfacesLocked(conn: UsbDeviceConnection) {
        releaseClaimedInterfacesLocal(conn, claimedUsbInterfaces)
        claimedUsbInterfaces.clear()
    }

    // ═══ Private Helpers — Stream & Standby Lifecycle ═══
    private fun handleOpenStreamFailureLocked(
        sampleRate: Int,
        channels: Int,
        preferredBitDepth: Int,
        inputEncoding: Int,
    ) {
        PDLog.w(
            PDLog.USB_DAC,
            "STREAM_OPEN_FAIL",
            "req=${sampleRate}Hz/${preferredBitDepth}b/${channels}ch/enc=$inputEncoding",
        )
        val curStatus = _state.value.status
        if ((curStatus != UsbDacStatus.PAUSED) && (curStatus != UsbDacStatus.STREAMING)) return

        val nativeDisconnected = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeIsDeviceDisconnected()
        val streamStillOpen = UsbDacNative.isLibraryLoaded && (UsbDacNative.nativeGetActiveSampleRate() > 0)
        when {
            nativeDisconnected -> {
                cancelAllTimersLocked()
                closePerformanceHintSession()
                clearLastOpenedFormat()
                markDisconnectedStateLocked("open_stream_disconnected")
            }
            streamStillOpen && isDirectReady() -> {
                if (curStatus == UsbDacStatus.PAUSED) schedulePauseIdleCloseLocked()
            }
            else -> resetToReadyAfterStreamClosedLocked()
        }
    }

    private fun pauseStreamingLocked(cur: UsbDacState) {
        cancelPostStreamVolumeSyncLocked()
        stopTelemetryHeartbeatLocked()
        closePerformanceHintSession()
        flushPendingVolumePrefsLocked()

        val nativeDisconnected = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeIsDeviceDisconnected()
        if (nativeDisconnected) {
            markDisconnectedStateLocked("pause_on_disconnected")
            return
        }
        if ((currentConnection == null) || !cur.directEnabled) return

        val swVolBypass = if (UsbDacNative.isLibraryLoaded) {
            UsbDacNative.nativeIsSoftwareVolumeBypassed()
        } else {
            cur.softwareVolumeBypassed
        }
        val streamStillOpen = UsbDacNative.isLibraryLoaded && (UsbDacNative.nativeGetActiveSampleRate() > 0)
        if ((cur.status == UsbDacStatus.STREAMING) && streamStillOpen) {
            _state.update { it.copy(status = UsbDacStatus.PAUSED, softwareVolumeBypassed = swVolBypass) }
            PDLog.i(
                PDLog.USB_DAC,
                "STREAM_STATE",
                "state=PAUSED_STANDBY rate=${cur.activeSampleRate} bits=${cur.activeBitDepth} " +
                    "mode=${usbOutputModeLabel(cur.activeOutputMode)} idleSec=${cur.idleTimeoutSec}",
            )
            AppLogManager.drainNativeLogs()
            if (expireStandbyOnNextPause) {
                expireStandbyOnNextPause = false
                scheduleStandbyExpireDebounceLocked("deferred_expire")
            } else {
                schedulePauseIdleCloseLocked()
            }
        } else if (cur.status == UsbDacStatus.STREAMING) {
            resetToReadyAfterStreamClosedLocked(swVolBypassOverride = swVolBypass)
            PDLog.i(PDLog.USB_DAC, "STREAM_STATE", "state=READY")
            AppLogManager.drainNativeLogs()
        }
    }

    private fun closeStreamInternal(scheduleDetachOnDisconnect: Boolean) {
        PerfTrace.section("PD:Audio:CloseStream") {
            clearLastOpenedFormat()
            expireStandbyOnNextPause = false
            cancelAllTimersLocked()
            flushPendingVolumePrefsLocked()
            closePerformanceHintSession()

            val nativeDisconnected = UsbDacNative.isLibraryLoaded && UsbDacNative.nativeIsDeviceDisconnected()
            if (UsbDacNative.isLibraryLoaded) {
                UsbDacNative.nativeCloseStream()
                AppLogManager.drainNativeLogs()
            }
            if (nativeDisconnected) {
                val disconnectedGen = attachGeneration.get()
                markDisconnectedStateLocked("close_stream_disconnected")
                if (scheduleDetachOnDisconnect && (currentConnection != null)) {
                    controlExecutor.execute {
                        synchronized(this) {
                            if ((attachGeneration.get() == disconnectedGen) &&
                                (!UsbDacNative.isLibraryLoaded ||
                                    UsbDacNative.nativeIsDeviceDisconnected() ||
                                    (currentConnection == null))
                            ) {
                                detachCurrentDevice()
                            }
                        }
                    }
                }
            } else if ((currentConnection != null) &&
                ((_state.value.status == UsbDacStatus.STREAMING) || isIdleCloseEligibleState(_state.value))
            ) {
                _state.update { it.withClearedStream(newStatus = UsbDacStatus.READY) }
                PDLog.i(PDLog.USB_DAC, "STREAM_CLOSE", "status=READY")
            }
        }
    }

    private fun resetToReadyAfterStreamClosedLocked(
        swVolBypassOverride: Boolean = _state.value.softwareVolumeBypassed,
    ) {
        clearLastOpenedFormat()
        expireStandbyOnNextPause = false
        cancelAllTimersLocked()
        closePerformanceHintSession()
        if (currentConnection != null) {
            _state.update {
                it.withClearedStream(
                    newStatus = UsbDacStatus.READY,
                    softwareVolumeBypassedOverride = swVolBypassOverride,
                )
            }
        }
    }

    private fun reapplyActiveStreamDspOptionsLocked() {
        if (!isDirectReady()) return
        val cur = _state.value
        if ((cur.status != UsbDacStatus.STREAMING) && (cur.status != UsbDacStatus.PAUSED)) return
        val rate = lastOpenedInputSampleRate
        val ch = lastOpenedInputChannels
        val prefBits = lastOpenedPreferredBitDepth
        val enc = lastOpenedInputEncoding
        if ((rate <= 0) || (ch <= 0) || (enc == 0) || (UsbDacNative.nativeGetActiveSampleRate() <= 0)) return

        if (UsbDacNative.nativeOpenStream(rate, ch, prefBits, enc, cur.warmUpMs)) {
            AppLogManager.drainNativeLogs()
            refreshStreamTelemetry()
            if (_state.value.status == UsbDacStatus.STREAMING) {
                dispatchVolumeAndMuteAsync()
            }
        } else if (UsbDacNative.nativeIsDeviceDisconnected()) {
            handleNativeDeviceDisconnected()
        } else {
            AppLogManager.drainNativeLogs()
            if (UsbDacNative.nativeGetActiveSampleRate() <= 0) {
                resetToReadyAfterStreamClosedLocked()
            }
        }
    }

    private fun syncUsbNativeOptionsOnly() {
        if (!UsbDacNative.isLibraryLoaded) return
        with(_state.value) {
            UsbDacNative.nativeSetDsdMode(dsdMode)
            UsbDacNative.nativeSetDsdGainCompensationDb(dsdGainCompensationDb)
            UsbDacNative.nativeSetDitherEnabled(ditherEnabled)
            UsbDacNative.nativeSetResamplerQuality(resamplerQuality)
        }
    }

    private fun clearLastOpenedFormat() {
        lastOpenedInputSampleRate = 0
        lastOpenedInputBitDepth = 0
        lastOpenedPreferredBitDepth = 0
        lastOpenedInputChannels = 0
        lastOpenedInputEncoding = 0
    }

    private fun markDisconnectedStateLocked(reason: String) {
        var transitioned = false
        _state.update { prev ->
            if (prev.status == UsbDacStatus.DISCONNECTED) {
                transitioned = false
                prev
            } else {
                transitioned = true
                prev.toDisconnected()
            }
        }
        if (transitioned) {
            PDLog.w(PDLog.USB_DAC, "DAC_DISCONNECTED", "reason=$reason status=DISCONNECTED")
        }
    }

    // ═══ Private Helpers — Timers & Volume Sync ═══
    private fun cancelAllTimersLocked() {
        cancelPauseIdleCloseLocked()
        cancelDeferredStreamCloseLocked()
        cancelPostStreamVolumeSyncLocked()
        stopTelemetryHeartbeatLocked()
        synchronized(volumeDispatchLock) {
            runCatching { volumeDispatchFuture?.cancel(false) }
            volumeDispatchFuture = null
        }
    }

    private fun isIdleCloseEligibleState(cur: UsbDacState): Boolean =
        (cur.status == UsbDacStatus.PAUSED) ||
            ((cur.status == UsbDacStatus.READY) && (cur.activeSampleRate > 0))

    private fun schedulePauseIdleCloseLocked() {
        cancelPauseIdleCloseLocked()
        val token = pauseStandbyToken.get()
        val timeoutSec = _state.value.idleTimeoutSec
        val delayMs = if (timeoutSec <= 0) IDLE_TIMEOUT_OFF_GRACE_MS else timeoutSec * 1_000L
        pauseIdleCloseFuture = controlExecutor.schedule(
            {
                synchronized(this) {
                    if (pauseStandbyToken.get() != token) return@synchronized
                    if (isIdleCloseEligibleState(_state.value) && isDirectReady()) {
                        PDLog.i(
                            PDLog.USB_DAC,
                            "HOT_STANDBY_TIMEOUT",
                            "timeoutSec=$timeoutSec delayMs=$delayMs action=close_alt0",
                        )
                        closeStream()
                    }
                }
            },
            delayMs,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun scheduleStandbyExpireDebounceLocked(reason: String) {
        cancelPauseIdleCloseLocked()
        val token = pauseStandbyToken.get()
        pauseIdleCloseFuture = controlExecutor.schedule(
            {
                synchronized(this) {
                    if (pauseStandbyToken.get() != token) return@synchronized
                    if ((_state.value.status == UsbDacStatus.PAUSED) && isDirectReady()) {
                        expireStandbyOnNextPause = false
                        PDLog.i(PDLog.USB_DAC, "HOT_STANDBY_EXPIRE", "reason=$reason action=close_alt0")
                        closeStream()
                    }
                }
            },
            EXPIRE_STANDBY_DEBOUNCE_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun cancelPauseIdleCloseLocked() {
        pauseStandbyToken.incrementAndGet()
        runCatching { pauseIdleCloseFuture?.cancel(false) }
        pauseIdleCloseFuture = null
    }

    private fun cancelDeferredStreamCloseLocked() {
        deferredCloseToken.incrementAndGet()
        runCatching { deferredStreamCloseFuture?.cancel(false) }
        deferredStreamCloseFuture = null
    }

    private fun schedulePostStreamVolumeSyncLocked() {
        cancelPostStreamVolumeSyncLocked()
        val delayMs = computePostStreamVolumeSyncDelayMs(_state.value.warmUpMs)
        postStartVolumeSyncFuture = controlExecutor.schedule(
            {
                val snap = _state.value
                if ((snap.status == UsbDacStatus.STREAMING) && isDirectReady()) {
                    UsbDacNative.nativeSetVolume(normalizedVolumeFromState(snap))
                    UsbDacNative.nativeSetMuted(snap.isMuted)
                    refreshVolumeAndDspTelemetry()
                    AppLogManager.drainNativeLogs()
                }
            },
            delayMs,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun cancelPostStreamVolumeSyncLocked() {
        runCatching { postStartVolumeSyncFuture?.cancel(false) }
        postStartVolumeSyncFuture = null
    }

    private fun executeCoalescedVolumeDispatch() {
        synchronized(volumeDispatchLock) {
            volumeDispatchFuture = null
            lastVolumeDispatchRealtimeMs = SystemClock.elapsedRealtime()
        }
        if (!isDirectReady()) return
        val snap = _state.value
        runCatching {
            UsbDacNative.nativeSetVolume(normalizedVolumeFromState(snap))
            UsbDacNative.nativeSetMuted(snap.isMuted)
            refreshVolumeAndDspTelemetry()
        }.onFailure { t ->
            PDLog.w(PDLog.USB_DAC, "VOL_DISPATCH_ERR", "err=${t.message}")
        }
    }

    private fun dispatchVolumeAndMuteAsync() {
        if (!isDirectReady()) return
        synchronized(volumeDispatchLock) {
            runCatching { volumeDispatchFuture?.cancel(false) }
            volumeDispatchFuture = null
        }
        controlExecutor.execute {
            if (!isDirectReady()) return@execute
            val snap = _state.value
            UsbDacNative.nativeSetVolume(normalizedVolumeFromState(snap))
            UsbDacNative.nativeSetMuted(snap.isMuted)
            refreshVolumeAndDspTelemetry()
        }
    }

    private fun scheduleCoalescedVolumeLog(prev: Int, next: Int, maxSteps: Int, source: String) {
        synchronized(volumeLogLock) {
            if (pendingVolLogStart == null) pendingVolLogStart = prev
            pendingVolLogEnd = next
            pendingVolLogMax = maxSteps
            pendingVolLogSource = source
        }
        mainHandler.removeCallbacks(flushVolumeLogRunnable)
        mainHandler.postDelayed(flushVolumeLogRunnable, VOLUME_LOG_COALESCE_MS)
    }

    private fun flushCoalescedVolumeLog() {
        val start: Int
        val end: Int
        val maxSteps: Int
        val source: String
        synchronized(volumeLogLock) {
            start = pendingVolLogStart ?: return
            end = pendingVolLogEnd
            maxSteps = pendingVolLogMax
            source = pendingVolLogSource
            pendingVolLogStart = null
        }
        if (start != end) {
            val modeLabel = if (_state.value.hasHardwareVolume) "HW" else "SW64"
            PDLog.d(PDLog.USB_DAC, "VOL_CHANGE") { "mode=$modeLabel step=$start->$end/$maxSteps src=$source" }
        }
    }

    private fun readSystemStreamVolumeStep(maxSteps: Int): Int {
        val am = audioManager ?: return safeCapStepForScale(maxSteps)
        val maxSys = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curSys = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxSys)
        return ((curSys.toFloat() / maxSys.toFloat()) * maxSteps).toInt().coerceIn(0, maxSteps)
    }

    private fun applyFirstPermissionSafeVolumeIfNeededLocked(device: UsbDevice): Pair<Int, Boolean> {
        val cur = _state.value
        val maxSteps = cur.maxVolumeSteps.coerceAtLeast(1)
        val safeCap = safeCapStepForScale(maxSteps)
        val currentStep = cur.volumeStep.coerceIn(0, maxSteps)
        val prefs = getOrOpenPrefs() ?: return currentStep to false
        val deviceKey = formatUsbVidPid(device.vendorId, device.productId)
        val checkedSet = prefs.getStringSet(KEY_USB_SAFE_CHECKED_DEVICES, null) ?: emptySet()
        if (prefs.getBoolean(KEY_USB_SAFE_INIT_APPLIED, false) && checkedSet.contains(deviceKey)) {
            return currentStep to false
        }

        val candidateStep = if (prefs.contains(KEY_USB_VOLUME_STEP)) {
            prefs.getInt(KEY_USB_VOLUME_STEP, currentStep).coerceIn(0, maxSteps)
        } else {
            readSystemStreamVolumeStep(maxSteps)
        }
        val safeStep = candidateStep.coerceAtMost(safeCap)
        val wasAdjusted = safeStep < candidateStep
        val updatedChecked = HashSet(checkedSet).apply { add(deviceKey) }
        prefs.edit {
            putInt(KEY_USB_VOLUME_STEP, safeStep)
            putBoolean(KEY_USB_SAFE_INIT_APPLIED, true)
            putStringSet(KEY_USB_SAFE_CHECKED_DEVICES, updatedChecked)
        }

        if (wasAdjusted) {
            PDLog.i(PDLog.USB_DAC, "SAFE_VOL_CLAMP", "dev=$deviceKey from=$candidateStep/$maxSteps to=$safeStep/$maxSteps")
        } else {
            PDLog.d(PDLog.USB_DAC, "SAFE_VOL_OK") { "dev=$deviceKey step=$safeStep/$maxSteps cap=$safeCap" }
        }
        return safeStep to wasAdjusted
    }

    private fun normalizedVolumeFromState(snap: UsbDacState): Float {
        val maxSteps = snap.maxVolumeSteps.coerceAtLeast(1)
        return snap.volumeStep.coerceIn(0, maxSteps).toFloat() / maxSteps.toFloat()
    }

    // ═══ Private Helpers — Telemetry, Listeners & ADPF ═══
    private fun readNativeStreamTelemetry(): NativeStreamTelemetry = NativeStreamTelemetry(
        activeSampleRate = UsbDacNative.nativeGetActiveSampleRate(),
        activeBitDepth = UsbDacNative.nativeGetActiveBitDepth(),
        activeChannels = UsbDacNative.nativeGetActiveChannels(),
        activeOutputMode = UsbDacNative.nativeGetActiveOutputMode(),
        activeDspFlags = UsbDacNative.nativeGetActiveDspFlags(),
        clockSyncMode = UsbDacNative.nativeGetClockSyncMode(),
        feedbackLocked = UsbDacNative.nativeIsFeedbackLocked(),
        clockDriftPpmX10 = UsbDacNative.nativeGetClockDriftPpmX10(),
        underrunCount = UsbDacNative.nativeGetUnderrunCount(),
        stallCount = UsbDacNative.nativeGetStallCount(),
        maxStallMs = UsbDacNative.nativeGetMaxStallMs(),
        softwareVolumeBypassed = UsbDacNative.nativeIsSoftwareVolumeBypassed(),
    )

    private fun refreshVolumeAndDspTelemetry() {
        if (!isDirectReady()) return
        val gen = attachGeneration.get()
        val swVolBypass = UsbDacNative.nativeIsSoftwareVolumeBypassed()
        val activeDsp = UsbDacNative.nativeGetActiveDspFlags()
        val activeRate = UsbDacNative.nativeGetActiveSampleRate()
        val activeBits = UsbDacNative.nativeGetActiveBitDepth()
        val activeCh = UsbDacNative.nativeGetActiveChannels()
        val activeMode = UsbDacNative.nativeGetActiveOutputMode()
        _state.update { cur ->
            if ((attachGeneration.get() != gen) || !cur.isConnectedStatus()) return@update cur
            val hasOpenStream = (cur.status == UsbDacStatus.STREAMING) || (cur.status == UsbDacStatus.PAUSED)
            val nextRate = if (hasOpenStream) activeRate else cur.activeSampleRate
            val nextBits = if (hasOpenStream) activeBits else cur.activeBitDepth
            val nextCh = if (hasOpenStream) activeCh else cur.activeChannels
            val nextMode = if (hasOpenStream) activeMode else cur.activeOutputMode
            if ((cur.softwareVolumeBypassed == swVolBypass) &&
                (cur.activeDspFlags == activeDsp) &&
                (cur.activeSampleRate == nextRate) &&
                (cur.activeBitDepth == nextBits) &&
                (cur.activeChannels == nextCh) &&
                (cur.activeOutputMode == nextMode)
            ) {
                return@update cur
            }
            cur.copy(
                softwareVolumeBypassed = swVolBypass,
                activeDspFlags = activeDsp,
                activeSampleRate = nextRate,
                activeBitDepth = nextBits,
                activeChannels = nextCh,
                activeOutputMode = nextMode,
            )
        }
    }

    private fun startTelemetryHeartbeatLocked() {
        if (telemetryHeartbeat?.isCancelled == false) return
        telemetryHeartbeat = controlExecutor.scheduleWithFixedDelay(
            {
                runCatching {
                    if ((_state.value.status == UsbDacStatus.STREAMING) && isDirectReady()) {
                        refreshStreamTelemetry()
                    }
                }
            },
            TELEMETRY_POLL_INTERVAL_MS,
            TELEMETRY_POLL_INTERVAL_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun stopTelemetryHeartbeatLocked() {
        runCatching { telemetryHeartbeat?.cancel(false) }
        telemetryHeartbeat = null
    }

    private fun notifyRoutingChanged() {
        mainHandler.post { routingListeners.forEach { it.invoke() } }
    }

    private fun updatePerformanceHintSession(callerTid: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val ctx = appContext ?: return
        adpfExecutor.execute {
            try {
                closePerformanceHintSessionLocked()
                if (_state.value.status != UsbDacStatus.STREAMING) return@execute
                schedulePerformanceHintCreationLocked(ctx, callerTid, attempt = 0)
            } catch (t: Throwable) {
                PDLog.w(PDLog.USB_DAC, "ADPF_SESSION_ERR", "err=${t.message}")
            }
        }
    }

    private fun schedulePerformanceHintCreationLocked(ctx: Context, callerTid: Int, attempt: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if ((_state.value.status != UsbDacStatus.STREAMING) || !UsbDacNative.isLibraryLoaded) {
            closePerformanceHintSessionLocked()
            return
        }
        val usbTid = UsbDacNative.nativeGetStreamingTid()
        if (usbTid <= 0) {
            if ((attempt + 1) < STREAM_TID_POLL_ATTEMPTS) {
                runCatching { perfHintRetryFuture?.cancel(false) }
                perfHintRetryFuture = adpfExecutor.schedule(
                    { runCatching { schedulePerformanceHintCreationLocked(ctx, callerTid, attempt + 1) } },
                    STREAM_TID_POLL_STEP_MS,
                    TimeUnit.MILLISECONDS,
                )
            }
            return
        }
        perfHintRetryFuture = null
        if (_state.value.status != UsbDacStatus.STREAMING) {
            closePerformanceHintSessionLocked()
            return
        }
        val tids = if (usbTid != callerTid) intArrayOf(callerTid, usbTid) else intArrayOf(usbTid)
        closePerformanceHintSessionLocked()

        val targetNs = computeAdpfTargetDurationNs(
            isHighSpeed = UsbDacNative.nativeIsHighSpeed(),
            sampleRate = UsbDacNative.nativeGetActiveSampleRate(),
            bitDepth = UsbDacNative.nativeGetActiveBitDepth(),
            outputMode = UsbDacNative.nativeGetActiveOutputMode(),
        )
        val phm = ctx.getSystemService(PerformanceHintManager::class.java)
        val session = phm?.createHintSession(tids, targetNs)
        if ((session != null) && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)) {
            runCatching { session.setPreferPowerEfficiency(false) }
        }
        perfHintSession = session
        if (session != null) {
            perfHintHeartbeat = adpfExecutor.scheduleWithFixedDelay(
                {
                    runCatching {
                        if (_state.value.status != UsbDacStatus.STREAMING) {
                            closePerformanceHintSessionLocked()
                            return@scheduleWithFixedDelay
                        }
                        val measuredNs = UsbDacNative.nativeGetLastWorkDurationNs()
                        if (measuredNs > 0L) {
                            (perfHintSession as? PerformanceHintManager.Session)
                                ?.reportActualWorkDuration(measuredNs)
                        }
                    }
                },
                PERF_HINT_REPORT_INTERVAL_MS,
                PERF_HINT_REPORT_INTERVAL_MS,
                TimeUnit.MILLISECONDS,
            )
        } else if (!adpfUnsupportedLogged) {
            adpfUnsupportedLogged = true
            PDLog.i(PDLog.USB_DAC, "ADPF_UNAVAILABLE", "reason=create_hint_session_null")
        }
    }

    private fun closePerformanceHintSession() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if ((perfHintSession == null) && (perfHintRetryFuture == null) && (perfHintHeartbeat == null)) return
        adpfExecutor.execute { closePerformanceHintSessionLocked() }
    }

    private fun closePerformanceHintSessionLocked() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching { perfHintRetryFuture?.cancel(false) }
        perfHintRetryFuture = null
        runCatching { perfHintHeartbeat?.cancel(false) }
        perfHintHeartbeat = null
        runCatching { (perfHintSession as? PerformanceHintManager.Session)?.close() }
        perfHintSession = null
    }

    private fun formatDeviceName(device: UsbDevice): String =
        formatUsbDeviceLabel(device.manufacturerName, device.productName, device.vendorId, device.productId)

    private fun getParcelableDevice(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
}
