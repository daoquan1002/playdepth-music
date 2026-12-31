/** PlaybackOutputController — Unified coordinator for audio output devices, Hybrid offload, re-anchoring, and power locks. */
@file:androidx.annotation.OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.audiofx.AudioEffect
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaNotification
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

import com.quandot.musicplayer.core.bluetooth.PlayDepthBluetoothCodecManager
import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace

import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot
import com.quandot.musicplayer.core.model.isBluetoothOutputType
import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.core.model.isWebDavUri
import com.quandot.musicplayer.core.model.isWiredOrUsbOutputType
import com.quandot.musicplayer.core.model.shouldAutoPlayForConnectedDeviceTypes

// ═══ Constants ═══
private const val STARTUP_PLUG_SUPPRESSION_WINDOW_MS = 2_500L
private const val USB_SAFETY_AUTOPLAY_SUPPRESS_MS = 3_000L
private const val MIXER_ATTR_CONFIG_DEBOUNCE_MS = 120L
private const val ROUTE_REANCHOR_DEBOUNCE_MS = 180L
private const val WAKE_LOCK_TIMEOUT_MS = 12 * 60 * 60 * 1000L
private const val WAKE_LOCK_TAG = "PlayDepth:UsbDacWakeLock"
private const val WIFI_LOCK_TAG = "PlayDepth:WebDavWifiLock"

// ═══ Pure Routing Policy Guards ═══
internal data class BluetoothRouteStatus(
    val isBluetoothOutputActive: Boolean,
    val isStrictA2dpActive: Boolean,
)

internal fun resolveBluetoothRouteStatus(
    outputDeviceTypes: Collection<Int>,
    routedDeviceTypes: Collection<Int>?,
    isUsbDirectReady: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): BluetoothRouteStatus {
    if (isUsbDirectReady) {
        return BluetoothRouteStatus(isBluetoothOutputActive = false, isStrictA2dpActive = false)
    }
    val useRouted = (sdkInt >= Build.VERSION_CODES.TIRAMISU) && !routedDeviceTypes.isNullOrEmpty()
    val candidates = if (useRouted) routedDeviceTypes!! else outputDeviceTypes
    val hasBluetooth = candidates.any { isBluetoothOutputType(it, sdkInt) }
    val hasA2dp = candidates.any { it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
    val hasWiredOrUsb = candidates.any { isWiredOrUsbOutputType(it) }
    return if (useRouted) {
        BluetoothRouteStatus(
            isBluetoothOutputActive = hasBluetooth,
            isStrictA2dpActive = hasA2dp,
        )
    } else {
        BluetoothRouteStatus(
            isBluetoothOutputActive = hasBluetooth && !hasWiredOrUsb,
            isStrictA2dpActive = hasA2dp && !hasWiredOrUsb,
        )
    }
}

internal fun shouldPauseOnUsbDirectExit(
    exitedUsbDirect: Boolean,
    directEnabled: Boolean,
    pauseOnDisconnect: Boolean,
): Boolean = exitedUsbDirect && directEnabled && pauseOnDisconnect

internal fun shouldSuppressAutoPlayOnUsbConnect(
    isUsbAdded: Boolean,
    directEnabled: Boolean,
    nowElapsedMs: Long,
    lastSafetyPauseElapsedMs: Long,
    safetyPauseCooldownMs: Long = USB_SAFETY_AUTOPLAY_SUPPRESS_MS,
): Boolean {
    if (isUsbAdded && directEnabled) return true
    return (lastSafetyPauseElapsedMs > 0L) &&
        ((nowElapsedMs - lastSafetyPauseElapsedMs) in 0L until safetyPauseCooldownMs)
}

// ═══ State Tracking ═══
private data class UsbStateTracker(
    val prevReady: Boolean,
    val prevMax: Int,
    val prevStep: Int,
    val prevMuted: Boolean,
    val prevStatus: UsbDacStatus,
    val prevDirectEnabled: Boolean,
    val prevKeepAlive: Boolean,
)

// ═══ Output Device Coordinator ═══
internal class PlaybackOutputController(
    private val service: PlaybackService,
    private val serviceScope: CoroutineScope,
    private val playbackHandler: Handler,
    private val playbackDispatcher: CoroutineDispatcher,
    private val getOptions: () -> PlaybackOptionsSnapshot,
    private val getPlayer: () -> ExoPlayer?,
    private val getPlayerSnapshot: () -> PlaybackServicePlayerSnapshot,
    private val getSessionPlayer: () -> PlaybackSessionPlayer?,
    private val isPausedByTransientFocus: () -> Boolean,
    private val cancelPlayPauseFade: (restoreVolume: Boolean) -> Unit,
    private val syncSignalBypassEffects: () -> Unit,
    private val getLastNotification: () -> MediaNotification?,
    private val isServiceForeground: () -> Boolean,
    private val isServiceDestroyed: () -> Boolean,
) {
    private val audioManager = service.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mediaRoutingAttributes: PlatformAudioAttributes by lazy {
        PlatformAudioAttributes.Builder()
            .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
            .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }
    private val serviceStartElapsedMs = SystemClock.elapsedRealtime()
    private val resumeAnchorTracker = PlaybackResumeAnchorTracker()

    @Volatile
    private var engine: PlaybackEngineBundle? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var activeBluetoothA2dpDeviceId = -1
    private val btManagerInitialized = AtomicBoolean(false)

    private var silentAudioKeepAlive: SilentAudioKeepAlive? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var preDirectSwitchListener: (() -> Unit)? = null
    private var usbPermissionListener: (() -> Unit)? = null
    private var dspTransitionListener: ((Boolean) -> Unit)? = null
    private var pendingRouteReanchorRunnable: Runnable? = null
    private var isApplyingInternalReanchor = false

    @Volatile
    private var lastUsbDirectSafetyPauseElapsedMs: Long = 0L

    private var usbStateJob: Job? = null
    private var btPolicyJob: Job? = null
    private var mixerAttrConfigJob: Job? = null
    private var currentSourceResolveJob: Job? = null
    private var nextSourcePrefetchJob: Job? = null

    @Volatile
    private var lastAppliedMixerSampleRate = -1

    @Volatile
    private var lastDetachedDspSessionId = C.AUDIO_SESSION_ID_UNSET

    @Volatile
    private var lastResolvedSourceMediaId: String? = null

    @Volatile
    private var lastPrefetchedNextMediaId: String? = null

    @Volatile
    private var lastSyncedFgsType: Int? = null

    @Volatile
    private var connectedDeviceFgsDenied = false

    @Volatile
    var routingContext: DecoderRoutingContext = DecoderRoutingContext()
        private set

    val isWakeLockHeld: Boolean
        get() = cpuWakeLock?.isHeld == true

    // ═══ Lifecycle & Attachment ═══
    fun startEarlyHardwareObservers() {
        UsbDacManager.init(service)
        AudiophileDspManager.init(service)
        registerAudioDeviceObserver()

        val preListener: () -> Unit = {
            engine?.usbDacAudioSink?.armDirectAttachSafetyPause()
        }
        preDirectSwitchListener = preListener
        UsbDacManager.addPreDirectSwitchListener(preListener)

        val permListener: () -> Unit = {
            playbackHandler.post { if (!isServiceDestroyed()) handleUsbPermissionGranted() }
        }
        usbPermissionListener = permListener
        UsbDacManager.addPermissionGrantedListener(permListener)

        val dspListener: (Boolean) -> Unit = {
            playbackHandler.post { syncDecoderAndOffloadPolicy() }
        }
        dspTransitionListener = dspListener
        AudiophileDspManager.addProcessingTransitionListener(dspListener)
    }

    fun attachEngine(bundle: PlaybackEngineBundle, sessionPlayer: PlaybackSessionPlayer) {
        engine = bundle
        syncDecoderAndOffloadPolicy(notifyRenderer = false)
        configureBitPerfectMixerAttributes()
        observeUsbDacState(sessionPlayer)
        observeBluetoothAutoMatchSetting()
    }

    fun release() {
        cancelPendingRouteReanchor()
        clearResumeAnchor()
        preDirectSwitchListener?.let { UsbDacManager.removePreDirectSwitchListener(it) }
        preDirectSwitchListener = null
        usbPermissionListener?.let { UsbDacManager.removePermissionGrantedListener(it) }
        usbPermissionListener = null
        dspTransitionListener?.let { AudiophileDspManager.removeProcessingTransitionListener(it) }
        dspTransitionListener = null

        usbStateJob?.cancel()
        btPolicyJob?.cancel()
        mixerAttrConfigJob?.cancel()
        currentSourceResolveJob?.cancel()
        nextSourcePrefetchJob?.cancel()

        audioDeviceCallback?.let { audioManager?.unregisterAudioDeviceCallback(it) }
        audioDeviceCallback = null
        activeBluetoothA2dpDeviceId = -1

        releaseSilentKeepAlive()
        releaseWifiLock()
        releaseCpuWakeLock()
        engine?.uriIndex?.clear()
        engine = null
        lastSyncedFgsType = null
        lastDetachedDspSessionId = C.AUDIO_SESSION_ID_UNSET

        UsbDacManager.releaseToHostOnServiceDestroyAsync()
        PlayDepthBluetoothCodecManager.onServiceDestroy()
    }

    // ═══ Hybrid Decoder & Offload Policy ═══
    fun syncDecoderAndOffloadPolicy(notifyRenderer: Boolean = true) {
        val opts = getOptions()
        val btAutoMatch = PlayDepthBluetoothCodecManager.isStrictA2dpOutputActive &&
            PlayDepthBluetoothCodecManager.uiState.value.settings.autoMatchEnabled
        val nextContext = DecoderRoutingContext(
            isUsbDirectReady = UsbDacManager.isDirectReady(),
            isDspActive = AudiophileDspManager.isProcessingActive(),
            isReactiveTapNeeded = PlaybackService.audioReactiveBackgroundEnabled &&
                PlaybackService.reactiveConsumerActive,
            isBluetoothA2dpAutoMatchActive = btAutoMatch,
            gaplessPlaybackEnabled = opts.gaplessPlaybackEnabled,
        )
        val prevOffloadAllowed = AudioDecoderRoutingPolicy.shouldEnableOffload(routingContext)
        val nextOffloadAllowed = AudioDecoderRoutingPolicy.shouldEnableOffload(nextContext)
        val gaplessChanged = routingContext.gaplessPlaybackEnabled != nextContext.gaplessPlaybackEnabled
        routingContext = nextContext

        val player = getPlayer() ?: return
        val offloadPrefs = if (!nextOffloadAllowed) {
            TrackSelectionParameters.AudioOffloadPreferences.Builder()
                .setAudioOffloadMode(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
                .build()
        } else {
            TrackSelectionParameters.AudioOffloadPreferences.Builder()
                .setAudioOffloadMode(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                .setIsGaplessSupportRequired(nextContext.gaplessPlaybackEnabled)
                .setIsSpeedChangeSupportRequired(false)
                .build()
        }
        val currentParams = player.trackSelectionParameters
        if (currentParams.audioOffloadPreferences != offloadPrefs) {
            player.trackSelectionParameters = currentParams.buildUpon()
                .setAudioOffloadPreferences(offloadPrefs)
                .build()
        }
        if (notifyRenderer && ((prevOffloadAllowed != nextOffloadAllowed) || gaplessChanged)) {
            engine?.hybridFfmpegRenderer?.notifyRoutingPolicyChanged()
        }
    }

    // ═══ Source Format Tracking & Direct URI Indexing ═══
    fun indexActiveQueuePaths() {
        val p = getPlayer() ?: return
        engine?.uriIndex?.indexActiveWindow(p)
    }

    fun clearDirectUriIndex() {
        engine?.uriIndex?.clear()
    }

    fun updateUsbSinkSourceFormat(mediaItem: MediaItem?, mimeHint: String? = null) {
        val sink = engine?.usbDacAudioSink ?: return
        currentSourceResolveJob?.cancel()
        currentSourceResolveJob = null
        if (mediaItem == null) {
            lastResolvedSourceMediaId = null
            nextSourcePrefetchJob?.cancel()
            nextSourcePrefetchJob = null
            sink.resetSourceAudioFormat()
            return
        }

        engine?.uriIndex?.register(mediaItem, getPlayer())
        val mediaId = mediaItem.mediaId
        val uri = mediaItem.localConfiguration?.uri
        val extras = mediaItem.mediaMetadata.extras
        val path = extras?.getString(EXTRA_SONG_PATH)
        val persistedBits = extras?.getInt(EXTRA_SOURCE_BIT_DEPTH, 0) ?: 0
        val persistedCodec = extras?.getString(EXTRA_SOURCE_CODEC).orEmpty()
        val (fastFormat, isExact) = AudioSpecsHelper.inferFastSourceAudioFormat(
            uri = uri,
            path = path,
            persistedBitDepth = persistedBits,
            persistedCodec = persistedCodec,
            mimeHint = mimeHint,
        )
        lastResolvedSourceMediaId = mediaId
        sink.setSourceAudioFormat(
            sourceBitsPerSample = fastFormat.sourceBitsPerSample,
            isSourceLossless = fastFormat.isSourceLossless,
            isSourceFloat = fastFormat.isSourceFloat,
            mediaId = mediaId,
        )
        if (!isExact) {
            currentSourceResolveJob = serviceScope.launch {
                val resolved = try {
                    AudioSpecsHelper.resolveSourceAudioFormat(
                        context = service.applicationContext,
                        uri = uri,
                        path = path,
                        mimeHint = mimeHint,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    PDLog.w(PDLog.PLAYBACK, "SOURCE_FMT_RESOLVE_ERR", "mediaId=$mediaId err=${t.message}")
                    return@launch
                }
                if ((lastResolvedSourceMediaId == mediaId) && (resolved != fastFormat)) {
                    sink.setSourceAudioFormat(
                        sourceBitsPerSample = resolved.sourceBitsPerSample,
                        isSourceLossless = resolved.isSourceLossless,
                        isSourceFloat = resolved.isSourceFloat,
                        mediaId = mediaId,
                    )
                }
            }
        }
        prefetchNextUsbSinkSourceFormat()
    }

    fun maybeResolveSourceFormatFromInput(mediaItem: MediaItem?, mimeHint: String?) {
        if ((mediaItem != null) && (lastResolvedSourceMediaId != mediaItem.mediaId)) {
            updateUsbSinkSourceFormat(mediaItem, mimeHint)
        }
    }

    fun prefetchNextUsbSinkSourceFormat() {
        val p = getPlayer() ?: return
        val sink = engine?.usbDacAudioSink ?: return
        if (!UsbDacManager.isDirectReady() || (p.repeatMode == Player.REPEAT_MODE_ONE)) {
            lastPrefetchedNextMediaId = null
            nextSourcePrefetchJob?.cancel()
            nextSourcePrefetchJob = null
            if (p.repeatMode == Player.REPEAT_MODE_ONE) sink.clearNextSourceAudioFormat()
            return
        }
        val nextIndex = p.nextMediaItemIndex
        if ((nextIndex == C.INDEX_UNSET) || (nextIndex !in 0 until p.mediaItemCount)) {
            lastPrefetchedNextMediaId = null
            nextSourcePrefetchJob?.cancel()
            nextSourcePrefetchJob = null
            sink.clearNextSourceAudioFormat()
            return
        }
        val nextItem = p.getMediaItemAt(nextIndex)
        engine?.uriIndex?.register(nextItem, p)
        val nextMediaId = nextItem.mediaId
        val nextUri = nextItem.localConfiguration?.uri
        val nextPath = nextItem.mediaMetadata.extras?.getString(EXTRA_SONG_PATH)
        lastPrefetchedNextMediaId = nextMediaId
        nextSourcePrefetchJob?.cancel()
        nextSourcePrefetchJob = serviceScope.launch {
            val (bits, lossless, isFloat) = try {
                AudioSpecsHelper.resolveSourceAudioFormat(
                    context = service.applicationContext,
                    uri = nextUri,
                    path = nextPath,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PDLog.w(PDLog.PLAYBACK, "NEXT_FMT_PREFETCH_ERR", "mediaId=$nextMediaId err=${t.message}")
                return@launch
            }
            ensureActive()
            if (lastPrefetchedNextMediaId != nextMediaId) return@launch
            sink.setNextSourceAudioFormat(nextMediaId, bits, lossless, isFloat)
        }
    }

    // ═══ Resume Anchor & Live Route Recovery ═══
    fun captureResumeAnchor(reason: String, explicitPosMs: Long? = null) {
        val p = getPlayer() ?: return
        if ((p.playbackState == Player.STATE_IDLE) || (p.playbackState == Player.STATE_ENDED)) return
        val mediaId = p.currentMediaItem?.mediaId ?: return
        val durationMs = p.duration.takeIf { (it != C.TIME_UNSET) && (it > 0L) } ?: 0L
        val sanitized = explicitPosMs?.takeIf { (it >= 0L) && ((durationMs <= 0L) || (it <= durationMs)) }
        val rawPosMs = (sanitized ?: PlaybackService.getLivePlayerPositionMs() ?: p.currentPosition).coerceAtLeast(0L)
        val posMs = if (durationMs > 0L) rawPosMs.coerceAtMost(durationMs) else rawPosMs
        if (resumeAnchorTracker.capture(mediaId = mediaId, positionMs = posMs, reason = reason)) {
            PDLog.d(PDLog.PLAYBACK, "RESUME_ANCHOR_CAPTURE") { "reason=$reason mediaId=$mediaId posMs=$posMs" }
        }
    }

    fun clearResumeAnchor() {
        cancelPendingRouteReanchor()
        resumeAnchorTracker.clear()
    }

    fun peekResumeAnchorPositionMs(mediaId: String?): Long? =
        resumeAnchorTracker.peekForMedia(mediaId)?.positionMs

    fun onMediaItemChanged(mediaId: String?) {
        if (resumeAnchorTracker.peekForMedia(mediaId) == null) {
            cancelPendingRouteReanchor()
        }
        resumeAnchorTracker.clearIfMediaChanged(mediaId)
    }

    fun onPositionDiscontinuity(reason: Int) {
        if (!isApplyingInternalReanchor &&
            ((reason == Player.DISCONTINUITY_REASON_SEEK) ||
                (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) ||
                (reason == Player.DISCONTINUITY_REASON_SKIP) ||
                (reason == Player.DISCONTINUITY_REASON_REMOVE))
        ) {
            clearResumeAnchor()
        }
    }

    fun reanchorIfPendingBeforePlay(targetPlayer: ExoPlayer): Boolean {
        cancelPendingRouteReanchor()
        val currentPosMs = (PlaybackService.getLivePlayerPositionMs() ?: targetPlayer.currentPosition).coerceAtLeast(0L)
        val plan = resumeAnchorTracker.consumeForResume(
            currentMediaId = targetPlayer.currentMediaItem?.mediaId,
            currentPosMs = currentPosMs,
            playbackState = targetPlayer.playbackState,
        ) ?: return false
        applyInternalReanchorSeek(
            targetPlayer = targetPlayer,
            targetPosMs = plan.seekTargetMs,
            forceAtZero = plan.forceSinkReconfigureAtZero,
            reason = plan.reason,
        )
        return true
    }

    fun handleLiveOutputRouteChanged(oldDeviceId: Int, newDeviceId: Int, isOffload: Boolean) {
        if (isServiceDestroyed() || UsbDacManager.isDirectReady()) return
        val p = getPlayer() ?: return
        if ((p.playbackState == Player.STATE_IDLE) || (p.playbackState == Player.STATE_ENDED)) return
        val reason = "route_${oldDeviceId}_to_${newDeviceId}_offload_$isOffload"
        captureResumeAnchor(reason)
        PDLog.i(PDLog.PLAYBACK, "OUTPUT_ROUTE_SWITCH", "oldId=$oldDeviceId newId=$newDeviceId offload=$isOffload")
        if (p.isPlaying || p.playWhenReady) {
            scheduleLiveRouteReanchor()
        }
    }

    fun handleOutputClockAnomaly(reason: String, isOffload: Boolean) {
        if (isServiceDestroyed() || UsbDacManager.isDirectReady()) return
        val p = getPlayer() ?: return
        if ((p.playbackState == Player.STATE_IDLE) || (p.playbackState == Player.STATE_ENDED)) return
        val fullReason = "${reason}_offload_$isOffload"
        captureResumeAnchor(fullReason)
        PDLog.w(PDLog.PLAYBACK, "OUTPUT_CLOCK_ANOMALY", "reason=$fullReason posMs=${p.currentPosition}")
        if (p.isPlaying || p.playWhenReady) {
            scheduleLiveRouteReanchor()
        }
    }

    fun handleSinkBufferDiscarded(anchorPosMs: Long?, reason: String) {
        if (isServiceDestroyed()) return
        val p = getPlayer() ?: return
        if ((p.playbackState == Player.STATE_IDLE) || (p.playbackState == Player.STATE_ENDED)) return
        captureResumeAnchor(reason = reason, explicitPosMs = anchorPosMs)
        PDLog.i(PDLog.PLAYBACK, "SINK_BUFFER_DISCARDED", "reason=$reason anchorMs=${anchorPosMs ?: -1L}")
        val suppressUnplugReanchor = (engine?.usbDacAudioSink?.suppressFallbackUntilNextPlay == true) ||
            (reason.startsWith("usb_unplug_") && getOptions().pauseOnDisconnect)
        if (!suppressUnplugReanchor && (p.isPlaying || p.playWhenReady)) {
            reanchorIfPendingBeforePlay(p)
        }
    }

    fun handleUsbUnplugDuringPlayback(sink: UsbDacAudioSink) {
        val capturedGen = sink.unplugEventGeneration
        playbackHandler.post {
            if (!getOptions().pauseOnDisconnect) return@post
            if ((sink.unplugEventGeneration != capturedGen) || !sink.suppressFallbackUntilNextPlay) return@post
            val p = getPlayer()
            if ((p != null) && (p.isPlaying || p.playWhenReady)) {
                pausePlaybackForUsbDisconnect(p, hook = "early")
            } else {
                sink.releaseUnplugSuppression()
            }
        }
    }

    // ═══ HAL Bit-Perfect Mixer (API 34+) & External DSP ═══
    fun configureBitPerfectMixerAttributes(force: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            AppLogManager.updateBitPerfectMixerStatus("N/A (Android SDK ${Build.VERSION.SDK_INT} < 34)")
            return
        }
        if (UsbDacManager.isDirectReady()) {
            lastAppliedMixerSampleRate = -1
            AppLogManager.updateBitPerfectMixerStatus("Bypassed (USB Direct active)")
            return
        }
        val am = audioManager ?: return
        val targetRate = getPlayer()?.audioFormat?.sampleRate ?: 0
        if (!force && (targetRate > 0) && (targetRate == lastAppliedMixerSampleRate)) return
        mixerAttrConfigJob?.cancel()
        mixerAttrConfigJob = serviceScope.launch(Dispatchers.IO) {
            delay(MIXER_ATTR_CONFIG_DEBOUNCE_MS)
            ensureActive()
            lastAppliedMixerSampleRate = targetRate
            try {
                val attrs = android.media.AudioAttributes.Builder()
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setAllowedCapturePolicy(android.media.AudioAttributes.ALLOW_CAPTURE_BY_NONE)
                    .build()
                var found = false
                for (device in am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                    ensureActive()
                    val bitPerfectList = am.getSupportedMixerAttributes(device).filter {
                        it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
                    }
                    if (bitPerfectList.isEmpty()) continue
                    found = true
                    val bestAttr = (if (targetRate > 0) {
                        bitPerfectList.find { it.format.sampleRate == targetRate }
                    } else null) ?: bitPerfectList.maxByOrNull { it.format.sampleRate } ?: continue
                    val applied = am.setPreferredMixerAttributes(attrs, device, bestAttr)
                    val devName = AppLogManager.audioDeviceTypeName(device.type)
                    AppLogManager.updateBitPerfectMixerStatus(
                        "HAL Bit-Perfect on $devName('${device.productName}'): " +
                            "${bestAttr.format.sampleRate}Hz enc=${bestAttr.format.encoding} applied=$applied",
                    )
                    PDLog.i(
                        PDLog.PLAYBACK,
                        "HAL_MIXER_BITPERFECT",
                        "dev=$devName rate=${bestAttr.format.sampleRate} enc=${bestAttr.format.encoding} applied=$applied",
                    )
                }
                if (!found) {
                    AppLogManager.updateBitPerfectMixerStatus(
                        "No HAL MIXER_BEHAVIOR_BIT_PERFECT reported by outputs (SDK ${Build.VERSION.SDK_INT})",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                AppLogManager.updateBitPerfectMixerStatus("Error: ${e.message}")
                PDLog.w(PDLog.PLAYBACK, "HAL_MIXER_ERR", "err=${e.message}")
            }
        }
    }

    fun maybeRefreshMixerForCurrentRate() {
        val currentRate = getPlayer()?.audioFormat?.sampleRate ?: 0
        if ((currentRate > 0) && (currentRate != lastAppliedMixerSampleRate)) {
            configureBitPerfectMixerAttributes()
        }
    }

    fun detachExternalDsp() {
        val sessionId = getPlayer()?.audioSessionId ?: return
        if ((sessionId == C.AUDIO_SESSION_ID_UNSET) || (sessionId == lastDetachedDspSessionId)) return
        try {
            service.sendBroadcast(
                Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, service.packageName)
                },
            )
            lastDetachedDspSessionId = sessionId
        } catch (e: Exception) {
            PDLog.w(PDLog.PLAYBACK, "EXT_DSP_DETACH_ERR", "sessionId=$sessionId err=${e.message}")
        }
    }

    // ═══ Power Locks, Lazy Keep-Alive & FGS Type ═══
    fun onPlaybackActivated() {
        updateCpuWakeLock()
        updateWifiLock()
        configureBitPerfectMixerAttributes()
        detachExternalDsp()
    }

    fun updateSilentKeepAlive() {
        val eligible = UsbDacManager.isKeepAliveEligible()
        if (!eligible) {
            releaseSilentKeepAlive()
            return
        }
        val p = getPlayer()
        val suppressedTransient = isPausedByTransientFocus() ||
            (p?.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
        val playbackActive = (p != null) &&
            (p.playWhenReady || isPausedByTransientFocus()) &&
            (p.playbackState != Player.STATE_IDLE) &&
            (p.playbackState != Player.STATE_ENDED) &&
            ((p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) || suppressedTransient)
        if (playbackActive) {
            val keepAlive = silentAudioKeepAlive ?: SilentAudioKeepAlive(service).also {
                silentAudioKeepAlive = it
            }
            keepAlive.setActive(true)
        } else {
            silentAudioKeepAlive?.setActive(false)
        }
    }

    fun updateCpuWakeLock() {
        if (UsbDacManager.state.value.status == UsbDacStatus.STREAMING) {
            acquireCpuWakeLock()
        } else {
            releaseCpuWakeLock()
        }
    }

    fun updateWifiLock() {
        val p = getPlayer()
        val playbackActive = (p != null) &&
            p.playWhenReady &&
            (p.playbackState != Player.STATE_IDLE) &&
            (p.playbackState != Player.STATE_ENDED) &&
            (p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE)
        if (playbackActive && isWebDavItem(p.currentMediaItem)) {
            acquireWifiLock()
        } else {
            releaseWifiLock()
        }
    }

    fun releasePowerLocksOnFgsBlocked() {
        lastSyncedFgsType = null
        releaseCpuWakeLock()
        releaseWifiLock()
        updateSilentKeepAlive()
    }

    fun resetSyncedFgsType() {
        lastSyncedFgsType = null
    }

    fun syncForegroundServiceType(forceAfterMedia3Update: Boolean = false) {
        if ((Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) || !isServiceForeground()) return
        if (!getPlayerSnapshot().isEligibleForForegroundService) return
        val notif = getLastNotification() ?: return
        val fgsType = if (UsbDacManager.isDirectReady() && !connectedDeviceFgsDenied) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        }
        if (forceAfterMedia3Update && (fgsType == ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)) {
            lastSyncedFgsType = fgsType
            return
        }
        if (!forceAfterMedia3Update && (fgsType == lastSyncedFgsType)) return
        try {
            ServiceCompat.startForeground(service, notif.notificationId, notif.notification, fgsType)
            lastSyncedFgsType = fgsType
        } catch (se: SecurityException) {
            connectedDeviceFgsDenied = true
            lastSyncedFgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            PDLog.w(PDLog.PLAYBACK, "FGS_CONNECTED_DEV_DENIED", "err=${se.message}")
            runCatching {
                ServiceCompat.startForeground(
                    service,
                    notif.notificationId,
                    notif.notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            }
        } catch (t: Throwable) {
            PDLog.w(PDLog.PLAYBACK, "FGS_SYNC_ERR", "err=${t.message}")
        }
    }

    // ═══ Private Helpers ═══
    private fun observeUsbDacState(sessionPlayer: PlaybackSessionPlayer) {
        usbStateJob?.cancel()
        usbStateJob = serviceScope.launch(playbackDispatcher) {
            val init = UsbDacManager.state.value
            var tracker = UsbStateTracker(
                prevReady = UsbDacManager.isDirectReady(),
                prevMax = init.maxVolumeSteps,
                prevStep = init.volumeStep,
                prevMuted = init.isMuted,
                prevStatus = init.status,
                prevDirectEnabled = init.directEnabled,
                prevKeepAlive = init.keepAliveAudioEnabled,
            )
            UsbDacManager.state.collect { st ->
                tracker = handleUsbDacStateUpdate(st, tracker, sessionPlayer)
            }
        }
    }

    private fun observeBluetoothAutoMatchSetting() {
        btPolicyJob?.cancel()
        btPolicyJob = serviceScope.launch(playbackDispatcher) {
            PlayDepthBluetoothCodecManager.uiState
                .map { it.settings.autoMatchEnabled }
                .distinctUntilChanged()
                .collect { syncDecoderAndOffloadPolicy() }
        }
    }

    private fun handleUsbDacStateUpdate(
        st: UsbDacState,
        prev: UsbStateTracker,
        sessionPlayer: PlaybackSessionPlayer,
    ): UsbStateTracker {
        var next = prev
        val ready = UsbDacManager.isDirectReady()
        if ((st.status != next.prevStatus) ||
            (st.directEnabled != next.prevDirectEnabled) ||
            (st.keepAliveAudioEnabled != next.prevKeepAlive)
        ) {
            val statusChanged = st.status != next.prevStatus
            next = next.copy(
                prevStatus = st.status,
                prevDirectEnabled = st.directEnabled,
                prevKeepAlive = st.keepAliveAudioEnabled,
            )
            updateSilentKeepAlive()
            if (statusChanged) updateCpuWakeLock()
        }
        if ((ready != next.prevReady) || (st.maxVolumeSteps != next.prevMax)) {
            val exitedUsbDirect = next.prevReady && !ready
            val pauseOnPhysicalExit = shouldPauseOnUsbDirectExit(
                exitedUsbDirect = exitedUsbDirect,
                directEnabled = st.directEnabled,
                pauseOnDisconnect = getOptions().pauseOnDisconnect,
            )
            if (exitedUsbDirect && !pauseOnPhysicalExit) {
                captureResumeAnchor(if (st.directEnabled) "usb_unplug_continue" else "usb_direct_disabled")
            }
            if (ready && !next.prevReady) connectedDeviceFgsDenied = false
            next = next.copy(
                prevReady = ready,
                prevMax = st.maxVolumeSteps,
                prevStep = st.volumeStep,
                prevMuted = st.isMuted,
            )
            val awaitingAttachSafetySwitch = ready &&
                (engine?.usbDacAudioSink?.suppressDirectSwitchForSafetyPause == true)
            if (!awaitingAttachSafetySwitch) {
                refreshBluetoothOutputState()
                syncDecoderAndOffloadPolicy()
                syncSignalBypassEffects()
                syncForegroundServiceType()
                sessionPlayer.notifyDeviceVolumeConfigChanged()
            } else {
                syncForegroundServiceType()
            }
            val p = getPlayer()
            if (pauseOnPhysicalExit && (p != null) && (p.isPlaying || p.playWhenReady)) {
                pausePlaybackForUsbDisconnect(p, hook = "state_exit")
            } else if (exitedUsbDirect && !pauseOnPhysicalExit && (p != null) && (p.isPlaying || p.playWhenReady)) {
                reanchorIfPendingBeforePlay(p)
            }
        } else if ((st.volumeStep != next.prevStep) || (st.isMuted != next.prevMuted)) {
            next = next.copy(prevStep = st.volumeStep, prevMuted = st.isMuted)
            sessionPlayer.notifyDeviceVolumeChanged()
        }
        return next
    }

    private fun pausePlaybackForUsbDisconnect(targetPlayer: ExoPlayer, hook: String) {
        PDLog.w(PDLog.USB_DAC, "USB_UNPLUG_PAUSE", "hook=$hook action=pause")
        captureResumeAnchor("usb_unplug_pause")
        cancelPlayPauseFade(true)
        targetPlayer.pause()
    }

    private fun handleUsbPermissionGranted() {
        connectedDeviceFgsDenied = false
        val p = getPlayer() ?: return
        val sink = engine?.usbDacAudioSink
        val wasPlaying = p.isPlaying || p.playWhenReady
        val hasLoadedItem = (p.mediaItemCount > 0) && (p.playbackState != Player.STATE_IDLE)
        val resumePos = if (wasPlaying || hasLoadedItem) {
            (PlaybackService.getLivePlayerPositionMs() ?: p.currentPosition).coerceAtLeast(0L)
        } else {
            0L
        }
        PDLog.i(PDLog.USB_DAC, "USB_PERM_SWITCH", "playing=$wasPlaying posMs=$resumePos")
        clearResumeAnchor()
        if (wasPlaying) {
            lastUsbDirectSafetyPauseElapsedMs = SystemClock.elapsedRealtime()
            cancelPlayPauseFade(true)
            p.pause()
        }
        sink?.releaseUnplugSuppression()
        sink?.resetForUsbDirectSwitch()
        if (wasPlaying || hasLoadedItem) {
            val seekTarget = computeForceFlushSeekPositionMs(resumePos, p.currentPosition)
            applyInternalReanchorSeek(
                targetPlayer = p,
                targetPosMs = seekTarget,
                forceAtZero = (resumePos == 0L) && (p.currentPosition <= 0L),
                reason = if (wasPlaying) "usb_perm_switch_playing" else "usb_perm_switch_idle",
            )
        }
        syncDecoderAndOffloadPolicy()
        syncSignalBypassEffects()
        configureBitPerfectMixerAttributes()
        getSessionPlayer()?.notifyDeviceVolumeConfigChanged()
    }

    private fun registerAudioDeviceObserver() {
        val am = audioManager ?: return
        val knownIds = Collections.synchronizedSet(HashSet<Int>())
        serviceScope.launch(Dispatchers.IO) {
            val initial = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
            updateBluetoothOutputState(initial)
            activeBluetoothA2dpDeviceId = initial.firstOrNull {
                it.isSink && (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            }?.id ?: -1
            initial.forEach { knownIds.add(it.id) }
            PDLog.i(PDLog.PLAYBACK, "OUTPUT_INIT", "count=${initial.size} devs=${describeDevices(initial)}")
        }

        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                PerfTrace.section("PD:Svc:AudioDevicesAdded") {
                    val desc = describeDevices(addedDevices)
                    if (desc.isNotEmpty()) PDLog.i(PDLog.PLAYBACK, "OUTPUT_ADDED", "devs=$desc")
                    val currentOutputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    updateBluetoothOutputState(currentOutputs)
                    configureBitPerfectMixerAttributes(force = true)

                    val addedA2dp = addedDevices?.firstOrNull {
                        it.isSink && (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
                    }
                    if (addedA2dp != null) {
                        val prevId = activeBluetoothA2dpDeviceId
                        activeBluetoothA2dpDeviceId = addedA2dp.id
                        if ((prevId != -1) &&
                            (prevId != addedA2dp.id) &&
                            !UsbDacManager.isDirectReady() &&
                            (getPlayer()?.isPlaying == true)
                        ) {
                            handleLiveOutputRouteChanged(prevId, addedA2dp.id, isOffload = false)
                        }
                    }
                    if ((addedDevices?.any { it.isSink } == true) &&
                        !UsbDacManager.isDirectReady() &&
                        (getPlayer()?.isPlaying != true)
                    ) {
                        captureResumeAnchor("device_added_paused")
                    }
                    val newlyConnected = addedDevices?.filter { knownIds.add(it.id) }.orEmpty()
                    if (newlyConnected.isEmpty()) return@section
                    if ((SystemClock.elapsedRealtime() - serviceStartElapsedMs) <= STARTUP_PLUG_SUPPRESSION_WINDOW_MS) {
                        return@section
                    }
                    handleAutoPlayOnConnect(newlyConnected)
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                PerfTrace.section("PD:Svc:AudioDevicesRemoved") {
                    val desc = describeDevices(removedDevices)
                    if (desc.isNotEmpty()) PDLog.i(PDLog.PLAYBACK, "OUTPUT_REMOVED", "devs=$desc")
                    removedDevices?.forEach { knownIds.remove(it.id) }
                    val usbRemoved = removedDevices?.any {
                        it.isSink &&
                            ((it.type == AudioDeviceInfo.TYPE_USB_HEADSET) ||
                                (it.type == AudioDeviceInfo.TYPE_USB_DEVICE))
                    } == true
                    if (usbRemoved) UsbDacManager.scanConnectedDevicesAsync()

                    val currentOutputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    val remainingA2dp = currentOutputs.firstOrNull {
                        it.isSink && (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
                    }
                    if (remainingA2dp == null) {
                        val a2dpRemoved = removedDevices?.any {
                            it.isSink && (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
                        } == true
                        if (a2dpRemoved) {
                            activeBluetoothA2dpDeviceId = -1
                            if (getPlayer()?.isPlaying != true) {
                                cancelPendingRouteReanchor()
                            }
                        }
                    }
                    if ((removedDevices?.any { it.isSink } == true) &&
                        !UsbDacManager.isDirectReady() &&
                        (getPlayer()?.isPlaying != true)
                    ) {
                        captureResumeAnchor("device_removed_paused")
                    }
                    updateBluetoothOutputState(currentOutputs)
                    configureBitPerfectMixerAttributes(force = true)
                }
            }
        }
        audioDeviceCallback = cb
        am.registerAudioDeviceCallback(cb, playbackHandler)
    }

    private fun handleAutoPlayOnConnect(newlyConnected: List<AudioDeviceInfo>) {
        val hasWiredOrUsb = newlyConnected.any { it.isSink && isWiredOrUsbOutputType(it.type) }
        val hasBluetooth = newlyConnected.any { it.isSink && isBluetoothOutputType(it.type) }
        if (!hasWiredOrUsb && !hasBluetooth) return

        val isUsbAdded = newlyConnected.any {
            it.isSink &&
                ((it.type == AudioDeviceInfo.TYPE_USB_HEADSET) ||
                    (it.type == AudioDeviceInfo.TYPE_USB_DEVICE))
        }
        val directEnabled = UsbDacManager.state.value.directEnabled
        if (isUsbAdded && directEnabled && !UsbDacManager.isDirectReady()) {
            UsbDacManager.scanConnectedDevicesAsync()
        }
        val suppressedByUsbDirect = shouldSuppressAutoPlayOnUsbConnect(
            isUsbAdded = isUsbAdded,
            directEnabled = directEnabled,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            lastSafetyPauseElapsedMs = lastUsbDirectSafetyPauseElapsedMs,
        )
        val autoPlay = shouldAutoPlayForConnectedDeviceTypes(
            mode = getOptions().autoPlayConnectMode,
            hasWiredOrUsbDevice = hasWiredOrUsb,
            hasBluetoothDevice = hasBluetooth,
        )
        val p = getPlayer()
        val bgBlocked = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) && !isAppInForeground()
        if (autoPlay &&
            !suppressedByUsbDirect &&
            !bgBlocked &&
            (p != null) &&
            (p.mediaItemCount > 0) &&
            !p.isPlaying &&
            !p.playWhenReady
        ) {
            getSessionPlayer()?.play() ?: p.play()
        }
    }

    private fun refreshBluetoothOutputState() {
        val am = audioManager ?: return
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return
        updateBluetoothOutputState(outputs)
    }

    private fun updateBluetoothOutputState(devices: Array<out AudioDeviceInfo>?) {
        val outputTypes = devices?.asSequence()
            ?.filter { it.isSink }
            ?.map { it.type }
            ?.toList()
            .orEmpty()
        val hasAnyA2dp = outputTypes.any { it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        if (hasAnyA2dp && btManagerInitialized.compareAndSet(false, true)) {
            serviceScope.launch(Dispatchers.IO) {
                PlayDepthBluetoothCodecManager.init(service.applicationContext)
                playbackHandler.post { syncDecoderAndOffloadPolicy() }
            }
        }
        val routedTypes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                audioManager?.getAudioDevicesForAttributes(mediaRoutingAttributes)
                    ?.asSequence()
                    ?.filter { it.isSink }
                    ?.map { it.type }
                    ?.toList()
                    ?.takeIf { it.isNotEmpty() }
            }.getOrNull()
        } else {
            null
        }
        val routeStatus = resolveBluetoothRouteStatus(
            outputDeviceTypes = outputTypes,
            routedDeviceTypes = routedTypes,
            isUsbDirectReady = UsbDacManager.isDirectReady(),
        )
        PlayDepthBluetoothCodecManager.setStrictA2dpOutputActive(routeStatus.isStrictA2dpActive)
        PlaybackService._isBluetoothOutputActive.value = routeStatus.isBluetoothOutputActive
        AudiophileDspManager.refreshConnectedOutputDevice()
        playbackHandler.post { syncDecoderAndOffloadPolicy() }
    }

    private fun applyInternalReanchorSeek(
        targetPlayer: ExoPlayer,
        targetPosMs: Long,
        forceAtZero: Boolean,
        reason: String,
    ) {
        isApplyingInternalReanchor = true
        try {
            if (forceAtZero) {
                if (reason == "bt_warmup_route_exit") {
                    engine?.usbDacAudioSink?.abortBtWarmUpOnRouteExit()
                }
                engine?.usbDacAudioSink?.triggerSinkCapabilitiesRefresh()
            } else {
                targetPlayer.seekTo(targetPosMs)
            }
        } finally {
            isApplyingInternalReanchor = false
        }
        PDLog.i(PDLog.PLAYBACK, "RESUME_REANCHOR", "reason=$reason targetMs=$targetPosMs forceAtZero=$forceAtZero")
    }

    private fun scheduleLiveRouteReanchor() {
        cancelPendingRouteReanchor()
        val runnable = Runnable {
            pendingRouteReanchorRunnable = null
            if (isServiceDestroyed()) return@Runnable
            val p = getPlayer() ?: return@Runnable
            if (!p.isPlaying && !p.playWhenReady) return@Runnable
            if ((p.playbackState != Player.STATE_READY) && (p.playbackState != Player.STATE_BUFFERING)) return@Runnable
            reanchorIfPendingBeforePlay(p)
        }
        pendingRouteReanchorRunnable = runnable
        playbackHandler.postDelayed(runnable, ROUTE_REANCHOR_DEBOUNCE_MS)
    }

    private fun cancelPendingRouteReanchor() {
        pendingRouteReanchorRunnable?.let { playbackHandler.removeCallbacks(it) }
        pendingRouteReanchorRunnable = null
    }

    private fun releaseSilentKeepAlive() {
        silentAudioKeepAlive?.release()
        silentAudioKeepAlive = null
    }

    private fun acquireCpuWakeLock() {
        try {
            if (cpuWakeLock == null) {
                val pm = (service.getSystemService(Context.POWER_SERVICE) as? PowerManager) ?: return
                cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                    setReferenceCounted(false)
                }
            }
            if (cpuWakeLock?.isHeld == false) cpuWakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
            UsbDacManager.reportWakeLockHeld(cpuWakeLock?.isHeld == true)
        } catch (e: Exception) {
            PDLog.w(PDLog.PLAYBACK, "WAKELOCK_ACQUIRE_ERR", "err=${e.message}")
        }
    }

    private fun releaseCpuWakeLock() {
        try {
            if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release()
            UsbDacManager.reportWakeLockHeld(cpuWakeLock?.isHeld == true)
        } catch (e: Exception) {
            PDLog.w(PDLog.PLAYBACK, "WAKELOCK_RELEASE_ERR", "err=${e.message}")
        }
    }

    private fun acquireWifiLock() {
        try {
            if (wifiLock == null) {
                val wm = (service.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager) ?: return
                val mode = @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, WIFI_LOCK_TAG).apply { setReferenceCounted(false) }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
                PDLog.d(PDLog.PLAYBACK, "WIFILOCK_ACQUIRE")
            }
        } catch (t: Throwable) {
            PDLog.w(PDLog.PLAYBACK, "WIFILOCK_ERR", "err=${t.message}")
        }
    }

    private fun releaseWifiLock() {
        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
                PDLog.d(PDLog.PLAYBACK, "WIFILOCK_RELEASE")
            }
        } catch (e: Exception) {
            PDLog.w(PDLog.PLAYBACK, "WIFILOCK_RELEASE_ERR", "err=${e.message}")
        }
    }

    private fun isWebDavItem(item: MediaItem?): Boolean =
        (item != null) &&
            (isWebDavUri(item.localConfiguration?.uri) ||
                isWebDavPath(item.mediaMetadata.extras?.getString(EXTRA_SONG_PATH)))

    private fun isAppInForeground(): Boolean = runCatching {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }.getOrElse { false }

    private fun describeDevices(devices: Array<out AudioDeviceInfo>?): String =
        devices?.asSequence()?.filter { it.isSink }?.joinToString("; ") {
            "${AppLogManager.audioDeviceTypeName(it.type)}(id=${it.id}, '${it.productName}')"
        }.orEmpty()
}
