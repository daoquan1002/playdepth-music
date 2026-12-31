/** PlaybackService — Lean Media3 1.9.0 MediaLibraryService coordinating Hybrid FFmpeg, USB DAC, Bluetooth, and HAL output. */
@file:androidx.annotation.OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

import com.quandot.musicplayer.MainActivity
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.LocaleUtils
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.database.SettingsPreferencesRepository

import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.model.OnQueueEndMode
import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot
import com.quandot.musicplayer.core.model.PlaybackOptionsStore

// ═══ Constants ═══
private const val REPEAT_SIDE_EFFECT_DEBOUNCE_MS = 120L
private const val PLAYLIST_PREFETCH_DEBOUNCE_MS = 180L
private const val TRANSITION_ART_PREFETCH_DELAY_MS = 120L
private const val PLAYBACK_THREAD_NAME = "PlayDepthPlayback"
private const val PLAYBACK_THREAD_INIT_TIMEOUT_MS = 4_000L
private const val PLAYBACK_THREAD_TASK_REMOVED_TIMEOUT_MS = 600L
private const val PLAYBACK_THREAD_SHUTDOWN_TIMEOUT_MS = 1_500L
private const val SEEK_DISPATCH_MATCH_TOLERANCE_MS = 100L
private const val SEEK_SETTLE_CONFIRM_TOLERANCE_MS = 1_500L
private const val LIVE_ANCHOR_MAX_AGE_MS = 1_200L
private const val LIVE_ANCHOR_EXTRAPOLATION_CAP_MS = 350L
internal const val LIVE_ANCHOR_MAX_AGE_NS = LIVE_ANCHOR_MAX_AGE_MS * 1_000_000L
internal const val LIVE_ANCHOR_REFRESH_AGE_NS = 120_000_000L
private const val LIVE_ANCHOR_NANOS_PER_MS = 1_000_000.0

// ═══ Thread-Safe Player State Snapshot ═══
internal data class PendingUserSeek(
    val seq: Long,
    val songId: Long?,
    val targetMs: Long,
)

internal data class PlaybackClockAnchor(
    val mediaId: String? = null,
    val songId: Long? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackState: Int = Player.STATE_IDLE,
    val isPlaying: Boolean = false,
    val playbackSpeed: Float = 1f,
    val isWarmingUp: Boolean = false,
    val capturedRealtimeNanos: Long = 0L,
    val confirmedSeekSeq: Long = 0L,
    val isFadingOut: Boolean = false,
) {
    val effectiveIsPlaying: Boolean
        get() = isPlaying && !isFadingOut
}

internal typealias LivePositionAnchor = PlaybackClockAnchor

internal fun evaluateLivePositionAnchorMs(
    anchor: PlaybackClockAnchor?,
    expectedSongId: Long?,
    nowRealtimeNanos: Long,
    liveWarmingUp: Boolean,
    maxAgeMs: Long = LIVE_ANCHOR_MAX_AGE_MS,
): Long? {
    if ((anchor == null) || (anchor.playbackState == Player.STATE_IDLE)) return null
    if ((expectedSongId != null) && (anchor.songId != expectedSongId)) return null
    val ageNs = nowRealtimeNanos - anchor.capturedRealtimeNanos
    if ((ageNs < 0L) || (ageNs > (maxAgeMs * 1_000_000L))) return null
    val dur = anchor.durationMs.coerceAtLeast(0L)
    val base = if (dur > 0L) anchor.positionMs.coerceIn(0L, dur) else anchor.positionMs.coerceAtLeast(0L)
    if (!anchor.effectiveIsPlaying || liveWarmingUp || anchor.isWarmingUp || (anchor.playbackState != Player.STATE_READY)) {
        return base
    }
    val speed = if ((anchor.playbackSpeed > 0f) && anchor.playbackSpeed.isFinite()) {
        anchor.playbackSpeed.toDouble()
    } else {
        1.0
    }
    val extraMs = ((ageNs.toDouble() / LIVE_ANCHOR_NANOS_PER_MS) * speed)
        .coerceIn(0.0, LIVE_ANCHOR_EXTRAPOLATION_CAP_MS.toDouble())
        .toLong()
    val predicted = base + extraMs
    return if (dur > 0L) predicted.coerceIn(0L, dur) else predicted.coerceAtLeast(0L)
}
internal data class PlaybackServicePlayerSnapshot(
    val mediaId: String? = null,
    val mediaMetadata: MediaMetadata? = null,
    val playbackState: Int = Player.STATE_IDLE,
    val playWhenReady: Boolean = false,
    val isPlaying: Boolean = false,
    val mediaItemCount: Int = 0,
    val playbackSpeed: Float = 1f,
    val isFadingOut: Boolean = false,
) {
    val effectiveIsPlaying: Boolean
        get() = isPlaying && !isFadingOut

    val isActivePlayback: Boolean
        get() = playWhenReady &&
            (mediaItemCount > 0) &&
            (playbackState != Player.STATE_IDLE) &&
            (playbackState != Player.STATE_ENDED)

    val isEligibleForForegroundService: Boolean
        get() = (playbackState != Player.STATE_IDLE) && (playbackState != Player.STATE_ENDED)
}

internal enum class TaskRemovedAction {
    KEEP_PLAYING_IN_BACKGROUND,
    PAUSE_AND_STOP_SELF,
    STOP_CLEAR_AND_STOP_SELF,
}

internal fun resolveTaskRemovedAction(
    isActivePlayback: Boolean,
    isPlaybackOngoing: Boolean,
): TaskRemovedAction = when {
    !isActivePlayback -> TaskRemovedAction.STOP_CLEAR_AND_STOP_SELF
    !isPlaybackOngoing -> TaskRemovedAction.PAUSE_AND_STOP_SELF
    else -> TaskRemovedAction.KEEP_PLAYING_IN_BACKGROUND
}

// ═══ Pending Service Bridge Buffer ═══
internal data class PendingShuffleUpdate(
    val enabled: Boolean,
    val originalMediaItems: List<MediaItem>?,
)

/**
 * Buffers in-process gateway updates received while [PlaybackService] is not yet attached so
 * `onCreate` flushes them cleanly instead of dropping shuffle snapshots or options.
 */
internal class PendingServiceBridgeState {
    private val lock = Any()
    private var pendingOptions: PlaybackOptionsSnapshot? = null
    private var pendingShuffle: PendingShuffleUpdate? = null

    fun recordOptions(snapshot: PlaybackOptionsSnapshot) {
        synchronized(lock) { pendingOptions = snapshot }
    }

    fun recordPhysicalShuffle(enabled: Boolean, originalMediaItems: List<MediaItem>?) {
        synchronized(lock) { pendingShuffle = PendingShuffleUpdate(enabled, originalMediaItems) }
    }

    fun consumeOptions(): PlaybackOptionsSnapshot? = synchronized(lock) {
        pendingOptions.also { pendingOptions = null }
    }

    fun consumePhysicalShuffle(): PendingShuffleUpdate? = synchronized(lock) {
        pendingShuffle.also { pendingShuffle = null }
    }

    fun clear() {
        synchronized(lock) {
            pendingOptions = null
            pendingShuffle = null
        }
    }
}

// ═══ Media3 Playback Service ═══
class PlaybackService : MediaLibraryService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var playbackThread: HandlerThread? = null
    private lateinit var playbackHandler: Handler
    private lateinit var playbackDispatcher: CoroutineDispatcher
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(
        serviceJob + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            PDLog.e(PDLog.PLAYBACK, "SVC_COROUTINE_ERR", "err=${t.message}", t)
        },
    )

    private var engine: PlaybackEngineBundle? = null
    private var sessionPlayer: PlaybackSessionPlayer? = null
    private var mediaSession: MediaLibrarySession? = null
    private var outputController: PlaybackOutputController? = null
    private var controlManager: PlaybackControlManager? = null
    private var notificationManager: PlaybackNotificationManager? = null
    private var sessionLibrary: PlaybackSessionLibrary? = null

    private var timelinePrefetchJob: Job? = null
    private var repeatSideEffectJob: Job? = null
    private var lastTimelinePrefetchKey: String? = null

    @Volatile
    internal var playerSnapshot = PlaybackServicePlayerSnapshot()
        private set

    @Volatile
    private var playbackOptions = PlaybackOptionsSnapshot()

    @Volatile
    private var activeDecoderLabel = ""

    @Volatile
    private var serviceDestroyed = false

    @Volatile
    private var serviceStopping = false

    private var lastMediaButtonState: Triple<Boolean, Int, String>? = null

    companion object {
        const val ACTION_SET_SLEEP_TIMER = "com.quandot.playdepth.music.ACTION_SET_SLEEP_TIMER"
        const val ACTION_SYNC_PLAYBACK_OPTIONS = "com.quandot.playdepth.music.ACTION_SYNC_PLAYBACK_OPTIONS"
        const val ACTION_TOGGLE_SHUFFLE = "com.quandot.playdepth.music.ACTION_TOGGLE_SHUFFLE"
        const val ACTION_TOGGLE_REPEAT = "com.quandot.playdepth.music.ACTION_TOGGLE_REPEAT"
        const val EXTRA_SLEEP_TIMER_MODE = "sleep_timer_mode"
        const val EXTRA_SLEEP_TIMER_TARGET_EPOCH_MS = "sleep_timer_target_epoch_ms"
        const val SLEEP_TIMER_END_OF_TRACK = -1
        const val ACTION_OPEN_NOW_PLAYING = "com.quandot.playdepth.music.ACTION_OPEN_NOW_PLAYING"
        const val EXTRA_OPEN_NOW_PLAYING = "com.quandot.playdepth.music.EXTRA_OPEN_NOW_PLAYING"
        private const val REQUEST_CODE_OPEN_NOW_PLAYING = 1001

        internal val _currentAudioFormat = MutableStateFlow<ExoAudioFormatSnapshot?>(null)
        val currentAudioFormat: StateFlow<ExoAudioFormatSnapshot?> = _currentAudioFormat.asStateFlow()

        internal val _physicalShuffleEnabled = MutableStateFlow(false)
        val isPhysicalShuffleEnabled: StateFlow<Boolean> = _physicalShuffleEnabled.asStateFlow()

        internal val _isBluetoothOutputActive = MutableStateFlow(false)
        val isBluetoothOutputActive: StateFlow<Boolean> = _isBluetoothOutputActive.asStateFlow()

        internal val _sleepTimerMinutes = MutableStateFlow(0)
        val sleepTimerMinutes: StateFlow<Int> = _sleepTimerMinutes.asStateFlow()

        internal val _sleepTimerRemainingSec = MutableStateFlow(0L)
        val sleepTimerRemainingSec: StateFlow<Long> = _sleepTimerRemainingSec.asStateFlow()

        internal val _sleepTimerTargetEpochMs = MutableStateFlow(0L)
        val sleepTimerTargetEpochMs: StateFlow<Long> = _sleepTimerTargetEpochMs.asStateFlow()

        @Volatile
        internal var audioReactiveBackgroundEnabled: Boolean = true

        @Volatile
        internal var reactiveConsumerActive: Boolean = false

        @Volatile
        internal var lastSleepTimerStopElapsedMs: Long = 0L

        @Volatile
        private var activeInstance: PlaybackService? = null

        private val pendingBridgeState = PendingServiceBridgeState()
        private val userSeekSeqGenerator = AtomicLong(0L)
        private val autoTransitionDiscontinuitySeq = AtomicLong(0L)
        private val liveAnchorRefreshPending = AtomicBoolean(false)
        private val lastAnchorRefreshRequestNanos = AtomicLong(0L)
        private val _liveClockAnchorFlow = MutableStateFlow<PlaybackClockAnchor?>(null)
        internal val liveClockAnchorFlow: StateFlow<PlaybackClockAnchor?> = _liveClockAnchorFlow.asStateFlow()

        @Volatile
        private var pendingUserSeek: PendingUserSeek? = null

        @Volatile
        private var dispatchedUserSeekSeq: Long = 0L

        @Volatile
        private var confirmedUserSeekSeq: Long = 0L

        @Volatile
        private var livePositionAnchor: PlaybackClockAnchor? = null

        internal fun currentAutoTransitionDiscontinuitySeq(): Long = autoTransitionDiscontinuitySeq.get()

        internal fun isServiceRunning(): Boolean =
            activeInstance?.let { !it.serviceDestroyed && !it.serviceStopping } == true

        fun resetLivePositionClock() {
            livePositionAnchor = null
            lastAnchorRefreshRequestNanos.set(0L)
            _liveClockAnchorFlow.value = null
        }

        fun beginUserSeek(expectedSongId: Long?, targetMs: Long): Long {
            if (activeInstance == null) return 0L
            val seq = userSeekSeqGenerator.incrementAndGet()
            pendingUserSeek = PendingUserSeek(
                seq = seq,
                songId = expectedSongId,
                targetMs = targetMs.coerceAtLeast(0L),
            )
            return seq
        }

        fun isUserSeekConfirmed(seekSeq: Long): Boolean {
            if ((seekSeq <= 0L) || (activeInstance == null)) return true
            return confirmedUserSeekSeq >= seekSeq
        }

        fun hasPendingUserSeekForSong(expectedSongId: Long): Boolean {
            if (activeInstance == null) return false
            val req = pendingUserSeek ?: return false
            return (req.songId == null) || (req.songId == expectedSongId)
        }

        fun isFadingOut(): Boolean {
            val svc = activeInstance ?: return false
            return (svc.controlManager?.isFadingOut == true) || svc.playerSnapshot.isFadingOut
        }

        internal fun onPlaybackThreadSeekDispatched(mediaId: String?, positionMs: Long) {
            val req = pendingUserSeek
            val activeSongId = mediaId?.substringBefore('#')?.toLongOrNull()
            val matchesSong = (req?.songId == null) || (activeSongId == null) || (req.songId == activeSongId)
            if ((req != null) &&
                matchesSong &&
                (abs(positionMs.coerceAtLeast(0L) - req.targetMs) <= SEEK_DISPATCH_MATCH_TOLERANCE_MS)
            ) {
                dispatchedUserSeekSeq = maxOf(dispatchedUserSeekSeq, req.seq)
            }
        }

        internal fun onPlaybackThreadSeekSettled(p: ExoPlayer, settledPositionMs: Long? = null) {
            if (dispatchedUserSeekSeq > confirmedUserSeekSeq) {
                val req = pendingUserSeek
                val pos = settledPositionMs ?: p.currentPosition.coerceAtLeast(0L)
                val targetMatches = (req == null) || (abs(pos - req.targetMs) <= SEEK_SETTLE_CONFIRM_TOLERANCE_MS)
                if (targetMatches && ((settledPositionMs != null) || (p.playbackState == Player.STATE_READY))) {
                    confirmedUserSeekSeq = dispatchedUserSeekSeq
                    if (req?.seq == confirmedUserSeekSeq) {
                        pendingUserSeek = null
                    }
                }
            }
            if (p.playbackState != Player.STATE_IDLE) {
                sampleLivePlayerPositionMs(p, overridePosMs = settledPositionMs)
            }
        }

        fun setAudioReactiveBackgroundEnabled(enabled: Boolean) {
            if (audioReactiveBackgroundEnabled == enabled) return
            audioReactiveBackgroundEnabled = enabled
            activeInstance?.postOnPlayback { outputController?.syncDecoderAndOffloadPolicy() }
        }

        fun setReactiveConsumerActive(active: Boolean) {
            if (reactiveConsumerActive == active) return
            reactiveConsumerActive = active
            activeInstance?.postOnPlayback { outputController?.syncDecoderAndOffloadPolicy() }
        }

        fun wasRecentlyStoppedBySleepTimer(windowMs: Long = 2_500L): Boolean {
            val last = lastSleepTimerStopElapsedMs
            return (last > 0L) && ((SystemClock.elapsedRealtime() - last) <= windowMs)
        }

        fun notifyPlaybackOptionsChanged(snapshot: PlaybackOptionsSnapshot) {
            val svc = activeInstance
            if (svc != null) {
                pendingBridgeState.consumeOptions()
                svc.playbackOptions = snapshot
                svc.postOnPlayback { applyPlaybackOptionsLive() }
            } else {
                pendingBridgeState.recordOptions(snapshot)
            }
        }

        fun requestPersistPosition(
            explicitPositionMs: Long? = null,
            expectedSongId: Long? = null,
            commitSync: Boolean = false,
        ) {
            val svc = activeInstance ?: return
            svc.postOnPlaybackIfNeeded {
                controlManager?.persistCurrentPosition(
                    commitSync = commitSync,
                    explicitPositionMs = explicitPositionMs,
                    expectedSongId = expectedSongId,
                )
            }
        }

        fun requestExplicitPositionReset(
            context: Context,
            songId: Long?,
            positionMs: Long = 0L,
            durationMs: Long? = null,
            clearSong: Boolean = false,
            commitSync: Boolean = false,
        ) {
            val svc = activeInstance
            if (svc != null) {
                svc.postOnPlaybackIfNeeded {
                    controlManager?.persistExplicitPosition(
                        songId = songId,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        clearSong = clearSong,
                        commitSync = commitSync,
                    )
                }
            } else {
                val prefs = context.applicationContext.getSharedPreferences(PS_PREFS_NAME, Context.MODE_PRIVATE)
                persistExplicitPositionToPrefs(
                    prefs = prefs,
                    songId = songId,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    clearSong = clearSong,
                    commitSync = commitSync,
                )
            }
        }

        fun prepareForUsbDirectDisable() {
            activeInstance?.postOnPlaybackIfNeeded {
                outputController?.captureResumeAnchor("usb_direct_disable_pre")
            }
        }

        fun onColorThemeChanged(colorTheme: AppColorTheme? = null) {
            activeInstance?.postOnPlayback {
                notificationManager?.refreshEmptyCoverIfColorThemeChanged(colorTheme)
            }
        }

        fun onLocaleChanged() {
            val svc = activeInstance ?: return
            svc.mainHandler.post {
                if (!svc.serviceDestroyed) {
                    svc.refreshNotificationLocale()
                }
            }
        }

        fun setSleepTimerDirect(modeOrSeconds: Long, targetEpochMs: Long) {
            val svc = activeInstance
            if (svc != null) {
                svc.postOnPlayback { controlManager?.applySleepTimer(modeOrSeconds, targetEpochMs) }
            } else {
                when {
                    modeOrSeconds == 0L -> {
                        _sleepTimerMinutes.value = 0
                        _sleepTimerRemainingSec.value = 0L
                        _sleepTimerTargetEpochMs.value = 0L
                    }
                    modeOrSeconds == SLEEP_TIMER_END_OF_TRACK.toLong() -> {
                        _sleepTimerMinutes.value = SLEEP_TIMER_END_OF_TRACK
                        _sleepTimerRemainingSec.value = 0L
                        _sleepTimerTargetEpochMs.value = 0L
                    }
                    modeOrSeconds > 0L -> {
                        _sleepTimerMinutes.value = ((modeOrSeconds + 59L) / 60L).toInt().coerceAtLeast(1)
                        _sleepTimerRemainingSec.value = modeOrSeconds
                        _sleepTimerTargetEpochMs.value = targetEpochMs
                    }
                }
            }
        }

        internal fun peekLiveClockAnchor(): PlaybackClockAnchor? =
            if (activeInstance != null) livePositionAnchor else null

        internal fun requestLivePositionAnchorRefreshIfStale(minIntervalNs: Long = LIVE_ANCHOR_REFRESH_AGE_NS) {
            val svc = activeInstance ?: return
            val p = svc.engine?.player ?: return
            if (Looper.myLooper() == p.applicationLooper) {
                if (p.playbackState == Player.STATE_IDLE) {
                    resetLivePositionClock()
                } else {
                    sampleLivePlayerPositionMs(p)
                }
                return
            }
            val cur = livePositionAnchor
            val nowNanos = SystemClock.elapsedRealtimeNanos()
            val ageNs = if (cur != null) nowNanos - cur.capturedRealtimeNanos else Long.MAX_VALUE
            val needsRefresh = (cur == null) ||
                (ageNs < 0L) ||
                (ageNs > LIVE_ANCHOR_MAX_AGE_NS) ||
                (cur.effectiveIsPlaying && (ageNs >= minIntervalNs))
            if (!needsRefresh) return
            val lastReq = lastAnchorRefreshRequestNanos.get()
            if ((lastReq > 0L) && ((nowNanos - lastReq) in 0L until minIntervalNs)) return
            if (!lastAnchorRefreshRequestNanos.compareAndSet(lastReq, nowNanos)) return
            requestLivePositionAnchorRefresh(svc)
        }

        internal fun getLiveClockAnchor(): PlaybackClockAnchor? {
            val svc = activeInstance ?: return null
            val p = svc.engine?.player ?: return null
            if (Looper.myLooper() != p.applicationLooper) {
                requestLivePositionAnchorRefreshIfStale()
                return livePositionAnchor
            }
            if (p.playbackState == Player.STATE_IDLE) {
                resetLivePositionClock()
                return null
            }
            sampleLivePlayerPositionMs(p)
            return livePositionAnchor
        }

        fun getLivePlayerPositionMs(): Long? {
            val anchor = getLiveClockAnchor() ?: return null
            return evaluateLivePositionAnchorMs(
                anchor = anchor,
                expectedSongId = null,
                nowRealtimeNanos = SystemClock.elapsedRealtimeNanos(),
                liveWarmingUp = isHardwareOutputWarmingUp(),
            )
        }

        fun getLivePlayerPositionMsForSong(expectedSongId: Long): Long? {
            val anchor = getLiveClockAnchor() ?: return null
            return evaluateLivePositionAnchorMs(
                anchor = anchor,
                expectedSongId = expectedSongId,
                nowRealtimeNanos = SystemClock.elapsedRealtimeNanos(),
                liveWarmingUp = isHardwareOutputWarmingUp(),
            )
        }

        fun isHardwareOutputWarmingUp(): Boolean {
            val usbWarming = UsbDacManager.isDirectReady() &&
                UsbDacNative.isLibraryLoaded &&
                UsbDacNative.nativeIsWarmingUp()
            return usbWarming || (activeInstance?.engine?.usbDacAudioSink?.btWarmUp?.isWarmingUp == true)
        }

        fun getLivePlaybackSpeed(): Float {
            val speed = activeInstance?.playerSnapshot?.playbackSpeed ?: 1f
            return if ((speed > 0f) && speed.isFinite()) speed else 1f
        }

        fun setPhysicalShuffleState(
            enabled: Boolean,
            originalMediaItems: List<MediaItem>? = null,
        ) {
            val changed = _physicalShuffleEnabled.value != enabled
            _physicalShuffleEnabled.value = enabled
            val svc = activeInstance
            if (svc != null) {
                pendingBridgeState.consumePhysicalShuffle()
                svc.postOnPlaybackIfNeeded {
                    controlManager?.syncExternalShuffleState(enabled, originalMediaItems)
                    if (changed) sessionPlayer?.notifyShuffleModeEnabledChanged(enabled)
                    syncMediaButtonPreferences()
                }
            } else {
                pendingBridgeState.recordPhysicalShuffle(enabled, originalMediaItems)
            }
        }

        fun insertIntoOriginalQueueSnapshot(
            anchorMediaId: String?,
            item: MediaItem,
            appendAtEnd: Boolean,
        ) {
            activeInstance?.postOnPlaybackIfNeeded {
                controlManager?.insertIntoOriginalQueueSnapshot(anchorMediaId, item, appendAtEnd)
            }
        }

        fun appendToOriginalQueueSnapshot(items: List<MediaItem>) {
            if (items.isEmpty()) return
            activeInstance?.postOnPlaybackIfNeeded {
                controlManager?.appendToOriginalQueueSnapshot(items)
            }
        }

        fun removeFromOriginalQueueSnapshot(mediaId: String) {
            activeInstance?.postOnPlaybackIfNeeded {
                controlManager?.removeFromOriginalQueueSnapshot(mediaId)
            }
        }

        private fun requestLivePositionAnchorRefresh(svc: PlaybackService) {
            if (!liveAnchorRefreshPending.compareAndSet(false, true)) return
            svc.postOnPlayback {
                liveAnchorRefreshPending.set(false)
                val player = engine?.player ?: return@postOnPlayback
                if (player.playbackState == Player.STATE_IDLE) {
                    resetLivePositionClock()
                } else {
                    sampleLivePlayerPositionMs(player)
                }
            }
        }

        private fun sampleLivePlayerPositionMs(p: ExoPlayer, overridePosMs: Long? = null): Long {
            val rawDur = p.duration
            val durMs = if ((rawDur != C.TIME_UNSET) && (rawDur > 0L)) rawDur else 0L
            val nowNanos = SystemClock.elapsedRealtimeNanos()
            val mediaId = p.currentMediaItem?.mediaId
            val speed = p.playbackParameters.speed
            val warmingUp = isHardwareOutputWarmingUp()
            val fadingOut = activeInstance?.controlManager?.isFadingOut == true
            val basePos = (overridePosMs ?: p.currentPosition).coerceAtLeast(0L)
            val rawPosMs = if (durMs > 0L) basePos.coerceAtMost(durMs) else basePos
            val nextAnchor = PlaybackClockAnchor(
                mediaId = mediaId,
                songId = mediaId?.substringBefore('#')?.toLongOrNull(),
                positionMs = rawPosMs,
                durationMs = durMs,
                playbackState = p.playbackState,
                isPlaying = p.isPlaying,
                playbackSpeed = speed,
                isWarmingUp = warmingUp,
                capturedRealtimeNanos = nowNanos,
                confirmedSeekSeq = confirmedUserSeekSeq,
                isFadingOut = fadingOut,
            )
            livePositionAnchor = nextAnchor
            _liveClockAnchorFlow.value = nextAnchor
            return rawPosMs
        }
    }

    // ═══ Service Lifecycle ═══
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleUtils.getLocalizedContext(newBase))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshNotificationLocale()
    }

    override fun onCreate() {
        super.onCreate()
        PerfTrace.section("PD:Svc:OnCreate") {
            val thread = HandlerThread(PLAYBACK_THREAD_NAME, Process.THREAD_PRIORITY_AUDIO).apply { start() }
            playbackThread = thread
            playbackHandler = Handler(thread.looper)
            playbackDispatcher = playbackHandler.asCoroutineDispatcher(PLAYBACK_THREAD_NAME)

            val prefs = getSharedPreferences(PS_PREFS_NAME, Context.MODE_PRIVATE)
            playbackOptions = pendingBridgeState.consumeOptions() ?: PlaybackOptionsStore.loadSnapshot(prefs)
            val pendingShuffle = pendingBridgeState.consumePhysicalShuffle()
            val initialShuffle = pendingShuffle?.enabled ?: prefs.getBoolean(PS_PREF_IS_SHUFFLE, false)
            val initialRepeat = prefs.getInt(PS_PREF_REPEAT_MODE, Player.REPEAT_MODE_OFF)
            serviceDestroyed = false
            serviceStopping = false
            activeInstance = this
            _physicalShuffleEnabled.value = initialShuffle

            AppLogManager.init(this)
            PDLog.i(PDLog.PLAYBACK, "SVC_CREATE", "shuffle=$initialShuffle repeat=$initialRepeat")

            val notifMgr = PlaybackNotificationManager(
                context = this,
                serviceScope = serviceScope,
                mainHandler = mainHandler,
                playbackDispatcher = playbackDispatcher,
                getPlayer = { engine?.player },
                getPlayerSnapshot = { playerSnapshot },
                getSession = { mediaSession },
                triggerNotificationUpdate = { triggerNotificationUpdateOnMain() },
                isServiceDestroyed = { serviceDestroyed },
            ).also { notificationManager = it }
            setMediaNotificationProvider(notifMgr.createNotificationProvider())

            setListener(
                object : MediaSessionService.Listener {
                    override fun onForegroundServiceStartNotAllowedException() {
                        PDLog.w(PDLog.PLAYBACK, "FGS_START_BLOCKED", "action=pause")
                        notifMgr.isForeground = false
                        postOnPlayback {
                            engine?.player?.pause()
                            outputController?.releasePowerLocksOnFgsBlocked()
                        }
                    }
                },
            )

            lateinit var ctrlMgr: PlaybackControlManager
            val outCtrl = PlaybackOutputController(
                service = this,
                serviceScope = serviceScope,
                playbackHandler = playbackHandler,
                playbackDispatcher = playbackDispatcher,
                getOptions = { playbackOptions },
                getPlayer = { engine?.player },
                getPlayerSnapshot = { playerSnapshot },
                getSessionPlayer = { sessionPlayer },
                isPausedByTransientFocus = { ctrlMgr.pausedByTransientFocus },
                cancelPlayPauseFade = { restore -> ctrlMgr.cancelFade(restore) },
                syncSignalBypassEffects = { ctrlMgr.syncSignalBypassEffects() },
                getLastNotification = { notifMgr.lastNotification },
                isServiceForeground = { notifMgr.isForeground },
                isServiceDestroyed = { serviceDestroyed },
            ).also { outputController = it }

            ctrlMgr = PlaybackControlManager(
                service = this,
                prefs = prefs,
                serviceScope = serviceScope,
                playbackHandler = playbackHandler,
                playbackDispatcher = playbackDispatcher,
                getOptions = { playbackOptions },
                getPlayer = { engine?.player },
                getSessionPlayer = { sessionPlayer },
                getUsbSink = { engine?.usbDacAudioSink },
                captureResumeAnchor = { reason -> outCtrl.captureResumeAnchor(reason) },
                peekResumeAnchorPosMs = { mediaId -> outCtrl.peekResumeAnchorPositionMs(mediaId) },
                reanchorIfPendingBeforePlay = { p -> outCtrl.reanchorIfPendingBeforePlay(p) },
                getWakeLockHeld = { outCtrl.isWakeLockHeld },
                getActiveDecoderLabel = { activeDecoderLabel },
                onFadeOutStateChanged = {
                    engine?.player?.let { p ->
                        refreshPlayerSnapshot(p)
                        if (p.playbackState != Player.STATE_IDLE) sampleLivePlayerPositionMs(p)
                    }
                },
            ).also { controlManager = it }

            runOnPlaybackBlocking(PLAYBACK_THREAD_INIT_TIMEOUT_MS) {
                if (pendingShuffle != null) {
                    ctrlMgr.syncExternalShuffleState(pendingShuffle.enabled, pendingShuffle.originalMediaItems)
                }

                outCtrl.startEarlyHardwareObservers()
                ctrlMgr.start()

                val bundle = PlaybackEngineFactory.create(
                    context = this,
                    playbackLooper = thread.looper,
                    initialRepeatMode = initialRepeat,
                    pauseOnDisconnect = playbackOptions.pauseOnDisconnect,
                    skipSilenceEnabled = playbackOptions.skipSilenceEnabled && !ctrlMgr.isSignalTransformBypassed(),
                    routingContextProvider = { outCtrl.routingContext },
                    onLiveRouteChanged = { oldId, newId, offload ->
                        playbackHandler.post { outCtrl.handleLiveOutputRouteChanged(oldId, newId, offload) }
                    },
                    onClockAnomaly = { reason, offload ->
                        playbackHandler.post { outCtrl.handleOutputClockAnomaly(reason, offload) }
                    },
                    onWarmUpCompleted = { sessionPlayer?.notifyPositionClockSynced() },
                    onStreamBufferDiscarded = { anchorMs, reason ->
                        playbackHandler.post { outCtrl.handleSinkBufferDiscarded(anchorMs, reason) }
                    },
                    onUsbDacUnplugged = { sink -> outCtrl.handleUsbUnplugDuringPlayback(sink) },
                ).also { engine = it }

                bundle.player.addListener(createPlayerListener(prefs, outCtrl, ctrlMgr, notifMgr))
                bundle.player.addAnalyticsListener(createAnalyticsListener(outCtrl))
                refreshPlayerSnapshot(bundle.player)

                val wrappedSessionPlayer = PlaybackSessionPlayer(
                    wrappedExo = bundle.player,
                    controlManager = ctrlMgr,
                    outputController = outCtrl,
                    usbSink = bundle.usbDacAudioSink,
                    sourceFormatRenderers = bundle.sourceFormatRenderers,
                    onShuffleModeChangedInSession = { syncMediaButtonPreferences() },
                ).also { sessionPlayer = it }

                outCtrl.attachEngine(bundle, wrappedSessionPlayer)

                val libCallback = PlaybackSessionLibrary(
                    context = this,
                    serviceScope = serviceScope,
                    playbackHandler = playbackHandler,
                    notificationManager = notifMgr,
                    getOptions = { playbackOptions },
                    getPlayer = { engine?.player },
                    getSessionPlayer = { sessionPlayer },
                    applySleepTimer = { mode, epoch -> ctrlMgr.applySleepTimer(mode, epoch) },
                    reloadPlaybackOptions = {
                        playbackOptions = PlaybackOptionsStore.loadSnapshot(prefs)
                        applyPlaybackOptionsLive()
                    },
                    onResumptionStateApplied = { repeatMode, shuffleEnabled, originalItems ->
                        bundle.player.repeatMode = repeatMode
                        _physicalShuffleEnabled.value = shuffleEnabled
                        ctrlMgr.syncExternalShuffleState(shuffleEnabled, originalItems.ifEmpty { null })
                        syncMediaButtonPreferences()
                    },
                    isServiceDestroyed = { serviceDestroyed },
                ).also { sessionLibrary = it }

                val initialButtons = buildMediaButtonPreferences(initialShuffle, initialRepeat)
                mediaSession = MediaLibrarySession.Builder(this, wrappedSessionPlayer, libCallback)
                    .setSessionActivity(createSessionActivityPendingIntent())
                    .setBitmapLoader(notifMgr.createBitmapLoader())
                    .setMediaButtonPreferences(initialButtons)
                    .build()

                ctrlMgr.restorePendingSleepTimerIfNeeded()
            }

            serviceScope.launch {
                SettingsPreferencesRepository(this@PlaybackService)
                    .nowPlayingAudioReactiveBg
                    .distinctUntilChanged()
                    .collect { setAudioReactiveBackgroundEnabled(it) }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    override fun onUpdateNotification(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ) {
        val notifMgr = notificationManager
        if ((notifMgr == null) || !notifMgr.shouldDispatchNotificationNow(startInForegroundRequired)) {
            return
        }
        super.onUpdateNotification(session, startInForegroundRequired)
        if (serviceDestroyed) return
        val snapshot = playerSnapshot
        if (startInForegroundRequired) {
            notifMgr.isForeground = true
            outputController?.syncForegroundServiceType(forceAfterMedia3Update = true)
        } else if (!snapshot.isPlaying && !snapshot.playWhenReady) {
            notifMgr.isForeground = false
            outputController?.resetSyncedFgsType()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val snapshot = playerSnapshot
        val isActivePlayback = snapshot.isActivePlayback
        val playbackOngoing = isPlaybackOngoing()
        val action = resolveTaskRemovedAction(
            isActivePlayback = isActivePlayback,
            isPlaybackOngoing = playbackOngoing,
        )
        PDLog.i(
            PDLog.PLAYBACK,
            "SVC_TASK_REMOVED",
            "active=$isActivePlayback ongoing=$playbackOngoing action=$action items=${snapshot.mediaItemCount}",
        )
        when (action) {
            TaskRemovedAction.STOP_CLEAR_AND_STOP_SELF -> stopServiceOnTaskRemoved(clearQueue = true)
            TaskRemovedAction.PAUSE_AND_STOP_SELF -> stopServiceOnTaskRemoved(clearQueue = false)
            TaskRemovedAction.KEEP_PLAYING_IN_BACKGROUND -> {
                runOnPlaybackBlocking(PLAYBACK_THREAD_TASK_REMOVED_TIMEOUT_MS) {
                    runCatching { controlManager?.persistCurrentPosition(commitSync = true) }
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        notificationManager?.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            outputController?.clearDirectUriIndex()
        }
    }

    override fun onDestroy() {
        PDLog.i(PDLog.PLAYBACK, "SVC_DESTROY")
        serviceDestroyed = true
        clearListener()
        timelinePrefetchJob?.cancel()
        repeatSideEffectJob?.cancel()
        removeNotificationOnly()
        runOnPlaybackBlocking(PLAYBACK_THREAD_SHUTDOWN_TIMEOUT_MS) {
            sessionLibrary?.reset()
            controlManager?.release()
            outputController?.release()
            notificationManager?.release()
            sessionPlayer?.markReleased()
            mediaSession?.let { s ->
                runCatching { s.release() }
                mediaSession = null
            }
            engine?.player?.let { p -> runCatching { p.release() } }
            engine = null
            sessionPlayer = null
        }
        serviceScope.cancel()
        playbackThread?.quitSafely()
        playbackThread = null
        outputController = null
        controlManager = null
        notificationManager = null
        sessionLibrary = null
        activeDecoderLabel = ""
        playerSnapshot = PlaybackServicePlayerSnapshot()
        _currentAudioFormat.value = null
        _isBluetoothOutputActive.value = false
        pendingUserSeek = null
        autoTransitionDiscontinuitySeq.set(0L)
        liveAnchorRefreshPending.set(false)
        resetLivePositionClock()
        pendingBridgeState.clear()
        if (activeInstance === this) activeInstance = null
        super.onDestroy()
    }

    // ═══ Player & Analytics Listeners ═══
    private fun createPlayerListener(
        prefs: SharedPreferences,
        outCtrl: PlaybackOutputController,
        ctrlMgr: PlaybackControlManager,
        notifMgr: PlaybackNotificationManager,
    ): Player.Listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            PerfTrace.section("PD:Svc:OnPlaybackState") {
                engine?.player?.let { p ->
                    refreshPlayerSnapshot(p)
                    if (playbackState == Player.STATE_IDLE) {
                        resetLivePositionClock()
                    } else {
                        onPlaybackThreadSeekSettled(p)
                    }
                }
                if (playbackState == Player.STATE_IDLE) {
                    outCtrl.clearResumeAnchor()
                    outCtrl.clearDirectUriIndex()
                    UsbDacManager.expireHotStandbyNow("player_idle")
                } else if (playbackState == Player.STATE_ENDED) {
                    outCtrl.clearResumeAnchor()
                    UsbDacManager.expireHotStandbyNow("player_ended")
                    val sleepEndFired = ctrlMgr.fireEndOfTrackSleepTimerIfArmed("ended", pausePlayer = false) ||
                        ctrlMgr.endOfTrackTimerConsumed
                    ctrlMgr.endOfTrackTimerConsumed = false
                    val p = engine?.player
                    if (!sleepEndFired &&
                        (p != null) &&
                        (p.repeatMode == Player.REPEAT_MODE_OFF) &&
                        (playbackOptions.onQueueEndMode == OnQueueEndMode.REPEAT_QUEUE) &&
                        (p.mediaItemCount > 0)
                    ) {
                        p.seekTo(0, 0L)
                        p.play()
                    }
                }
                outCtrl.updateSilentKeepAlive()
                outCtrl.updateCpuWakeLock()
                outCtrl.updateWifiLock()
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                autoTransitionDiscontinuitySeq.incrementAndGet()
            }
            if ((reason == Player.DISCONTINUITY_REASON_SEEK) ||
                (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) ||
                (reason == Player.DISCONTINUITY_REASON_SKIP) ||
                (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
            ) {
                resetLivePositionClock()
            }
            engine?.player?.let { p ->
                if ((reason == Player.DISCONTINUITY_REASON_SEEK) ||
                    (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)
                ) {
                    onPlaybackThreadSeekSettled(p, settledPositionMs = newPosition.positionMs.coerceAtLeast(0L))
                } else if (p.playbackState != Player.STATE_IDLE) {
                    sampleLivePlayerPositionMs(p)
                }
            }
            outCtrl.onPositionDiscontinuity(reason)
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                ctrlMgr.fireEndOfTrackSleepTimerIfArmed("auto_discontinuity", pausePlayer = true)
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            engine?.player?.let { p ->
                refreshPlayerSnapshot(p)
                if (p.playbackState != Player.STATE_IDLE) sampleLivePlayerPositionMs(p)
            }
            outCtrl.updateSilentKeepAlive()
            if (playWhenReady) {
                if (!ctrlMgr.requestAudioFocus()) {
                    engine?.player?.pause()
                    return
                }
                engine?.player?.let(outCtrl::reanchorIfPendingBeforePlay)
                engine?.usbDacAudioSink?.releaseUnplugSuppression()
                outCtrl.onPlaybackActivated()
            } else {
                if (!ctrlMgr.pausedByTransientFocus) {
                    ctrlMgr.persistCurrentPosition()
                    ctrlMgr.abandonAudioFocus()
                }
                outCtrl.updateCpuWakeLock()
                outCtrl.updateWifiLock()
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            engine?.player?.let { p ->
                refreshPlayerSnapshot(p)
                if (p.playbackState != Player.STATE_IDLE) sampleLivePlayerPositionMs(p)
            }
            if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                PDLog.w(PDLog.PLAYBACK, "PLAYBACK_SUPPRESSED", "reason=$playbackSuppressionReason")
            }
            outCtrl.updateSilentKeepAlive()
            outCtrl.updateCpuWakeLock()
            outCtrl.updateWifiLock()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            engine?.player?.let { p ->
                refreshPlayerSnapshot(p)
                if (p.playbackState != Player.STATE_IDLE) sampleLivePlayerPositionMs(p)
            }
            outCtrl.updateSilentKeepAlive()
            if (isPlaying) {
                ctrlMgr.startPeriodicPositionSave()
            } else {
                ctrlMgr.stopPeriodicPositionSave()
                ctrlMgr.persistCurrentPosition()
            }
            outCtrl.updateCpuWakeLock()
            outCtrl.updateWifiLock()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            engine?.player?.let { p ->
                refreshPlayerSnapshot(p)
                resetLivePositionClock()
                if (p.playbackState != Player.STATE_IDLE) sampleLivePlayerPositionMs(p)
            }
            outCtrl.onMediaItemChanged(mediaItem?.mediaId)
            val isAutoOrRepeat = (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) ||
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
            val sleepFired = isAutoOrRepeat &&
                ctrlMgr.fireEndOfTrackSleepTimerIfArmed("transition($reason)", pausePlayer = true)
            if (!sleepFired && !playbackOptions.gaplessPlaybackEnabled && (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)) {
                engine?.player?.let { p ->
                    val idx = p.currentMediaItemIndex
                    if (idx in 0 until p.mediaItemCount) sessionPlayer?.seekTo(idx, 0L) ?: p.seekTo(idx, 0L)
                }
            }
            _currentAudioFormat.value = null
            outCtrl.updateUsbSinkSourceFormat(mediaItem)
            ctrlMgr.syncSignalBypassEffects()
            ctrlMgr.persistPositionOnTransition(mediaItem, reason)
            lastTimelinePrefetchKey = buildTimelinePrefetchKey(engine?.player)
            notifMgr.preloadNextTrackArtwork(delayMs = TRANSITION_ART_PREFETCH_DELAY_MS)
            outCtrl.maybeRefreshMixerForCurrentRate()
            outCtrl.detachExternalDsp()
            outCtrl.updateWifiLock()
        }

        override fun onTracksChanged(tracks: Tracks) {
            extractSelectedAudioFormat(tracks)?.let { publishExoAudioFormat(it, engine?.player?.currentMediaItem) }
            outCtrl.configureBitPerfectMixerAttributes()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            outCtrl.detachExternalDsp()
        }

        override fun onPlayerError(error: PlaybackException) {
            AppLogManager.updateLastPlayerError("${error.errorCodeName} (${error.errorCode}): ${error.message}")
            PDLog.e(PDLog.PLAYBACK, "PLAYER_ERR", "code=${error.errorCodeName}(${error.errorCode}) msg=${error.message}", error)
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (shuffleModeEnabled) {
                engine?.player?.let { p ->
                    p.shuffleModeEnabled = false
                    if (ctrlMgr.setPhysicalShuffleInService(p, enabled = true)) {
                        syncMediaButtonPreferences()
                    }
                }
            }
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            engine?.player?.let(::refreshPlayerSnapshot)
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            engine?.player?.let(::refreshPlayerSnapshot)
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            engine?.player?.let(::refreshPlayerSnapshot)
            outCtrl.indexActiveQueuePaths()
            val key = buildTimelinePrefetchKey(engine?.player) ?: return
            if (key == lastTimelinePrefetchKey) return
            timelinePrefetchJob?.cancel()
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                timelinePrefetchJob = serviceScope.launch(playbackDispatcher) {
                    delay(PLAYLIST_PREFETCH_DEBOUNCE_MS.milliseconds)
                    ensureActive()
                    lastTimelinePrefetchKey = key
                    outCtrl.prefetchNextUsbSinkSourceFormat()
                    notifMgr.preloadNextTrackArtwork()
                }
            } else {
                lastTimelinePrefetchKey = key
                outCtrl.prefetchNextUsbSinkSourceFormat()
                notifMgr.preloadNextTrackArtwork()
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            prefs.edit { putInt(PS_PREF_REPEAT_MODE, repeatMode) }
            syncMediaButtonPreferences()
            repeatSideEffectJob?.cancel()
            repeatSideEffectJob = serviceScope.launch(playbackDispatcher) {
                delay(REPEAT_SIDE_EFFECT_DEBOUNCE_MS.milliseconds)
                ensureActive()
                outCtrl.prefetchNextUsbSinkSourceFormat()
                notifMgr.preloadNextTrackArtwork()
            }
        }
    }

    private fun createAnalyticsListener(outCtrl: PlaybackOutputController): AnalyticsListener =
        object : AnalyticsListener {
            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                activeDecoderLabel = decoderName
                PDLog.i(PDLog.PLAYBACK, "DECODER_INIT", "name=$decoderName initMs=$initializationDurationMs")
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                val p = engine?.player
                if ((p != null) && (eventTime.windowIndex == p.currentMediaItemIndex)) {
                    val curItem = p.currentMediaItem
                    outCtrl.maybeResolveSourceFormatFromInput(curItem, format.sampleMimeType)
                    publishExoAudioFormat(format, curItem)
                }
            }

            override fun onAudioTrackInitialized(
                eventTime: AnalyticsListener.EventTime,
                audioTrackConfig: AudioSink.AudioTrackConfig,
            ) {
                val cfg = "rate=${audioTrackConfig.sampleRate}Hz enc=${audioTrackConfig.encoding} " +
                    "chCfg=0x${audioTrackConfig.channelConfig.toString(16)} " +
                    "offload=${audioTrackConfig.offload} tunneling=${audioTrackConfig.tunneling} " +
                    "bufSize=${audioTrackConfig.bufferSize}"
                AppLogManager.updateAudioTrackInfo(cfg)
                PDLog.i(PDLog.PLAYBACK, "AUDIOTRACK_INIT", cfg)
            }

            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) {
                PDLog.w(
                    PDLog.PLAYBACK,
                    "AUDIOTRACK_UNDERRUN",
                    "bufB=$bufferSize bufMs=$bufferSizeMs elapsedMs=$elapsedSinceLastFeedMs",
                )
            }

            override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
                AppLogManager.updateLastPlayerError("AudioSinkError: ${audioSinkError.message}")
                PDLog.e(PDLog.PLAYBACK, "AUDIOSINK_ERR", "msg=${audioSinkError.message}", audioSinkError)
            }

            override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) {
                AppLogManager.updateLastPlayerError("AudioCodecError: ${audioCodecError.message}")
                PDLog.e(PDLog.PLAYBACK, "AUDIOCODEC_ERR", "msg=${audioCodecError.message}", audioCodecError)
            }

            override fun onPlaybackParametersChanged(
                eventTime: AnalyticsListener.EventTime,
                playbackParameters: PlaybackParameters,
            ) {
                if ((playbackParameters.speed != 1.0f) || (playbackParameters.pitch != 1.0f)) {
                    PDLog.w(PDLog.PLAYBACK, "PLAYBACK_PARAMS_CHANGED", "speed=${playbackParameters.speed}")
                }
            }
        }

    // ═══ Private Helpers ═══
    private fun refreshPlayerSnapshot(p: ExoPlayer) {
        val item = p.currentMediaItem
        val speed = p.playbackParameters.speed.takeIf { (it > 0f) && it.isFinite() } ?: 1f
        playerSnapshot = PlaybackServicePlayerSnapshot(
            mediaId = item?.mediaId,
            mediaMetadata = item?.mediaMetadata,
            playbackState = p.playbackState,
            playWhenReady = p.playWhenReady,
            isPlaying = p.isPlaying,
            mediaItemCount = p.mediaItemCount,
            playbackSpeed = speed,
            isFadingOut = controlManager?.isFadingOut == true,
        )
    }

    private fun postOnPlayback(block: PlaybackService.() -> Unit) {
        if (serviceDestroyed || !::playbackHandler.isInitialized) return
        playbackHandler.post { if (!serviceDestroyed) block() }
    }

    private fun postOnPlaybackIfNeeded(block: PlaybackService.() -> Unit) {
        if (serviceDestroyed || !::playbackHandler.isInitialized) return
        if (Looper.myLooper() == playbackHandler.looper) {
            if (!serviceDestroyed) block()
        } else {
            playbackHandler.post { if (!serviceDestroyed) block() }
        }
    }

    private fun runOnPlaybackBlocking(timeoutMs: Long, block: () -> Unit) {
        if (!::playbackHandler.isInitialized) return
        if (Looper.myLooper() == playbackHandler.looper) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        var failure: Throwable? = null
        val posted = playbackHandler.post {
            try {
                block()
            } catch (t: Throwable) {
                failure = t
            } finally {
                latch.countDown()
            }
        }
        if (!posted) return
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            PDLog.w(PDLog.PLAYBACK, "PLAYBACK_LOOPER_TIMEOUT", "timeoutMs=$timeoutMs")
        }
        failure?.let { throw it }
    }

    private fun triggerNotificationUpdateOnMain() {
        if (serviceDestroyed) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            triggerNotificationUpdate()
        } else {
            mainHandler.post { if (!serviceDestroyed) triggerNotificationUpdate() }
        }
    }

    private fun refreshNotificationLocale() {
        if (serviceDestroyed) return
        PlaybackNotificationChannelSync.sync(this, forceChannelLookup = true)
        val notifMgr = notificationManager ?: return
        setMediaNotificationProvider(notifMgr.createNotificationProvider())
        postOnPlayback { syncMediaButtonPreferences(force = true) }
        if (notifMgr.isForeground || playerSnapshot.isEligibleForForegroundService) {
            triggerNotificationUpdateOnMain()
        }
    }

    private fun buildMediaButtonPreferences(
        shuffleEnabled: Boolean,
        repeatMode: Int,
    ): List<CommandButton> {
        val localizedContext = LocaleUtils.getLocalizedContext(this)
        val icons = resolveMediaSessionButtonIcons(shuffleEnabled, repeatMode)
        val localeTag = LocaleUtils.getResolvedLocale(this).toLanguageTag()
        lastMediaButtonState = Triple(shuffleEnabled, repeatMode, localeTag)
        val shuffleButton = CommandButton.Builder(icons.shuffleIconConst)
            .setSessionCommand(SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY))
            .setCustomIconResId(icons.shuffleIconRes)
            .setDisplayName(localizedContext.getString(R.string.cd_shuffle))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .setEnabled(true)
            .build()
        val repeatButton = CommandButton.Builder(icons.repeatIconConst)
            .setSessionCommand(SessionCommand(ACTION_TOGGLE_REPEAT, Bundle.EMPTY))
            .setCustomIconResId(icons.repeatIconRes)
            .setDisplayName(localizedContext.getString(R.string.cd_repeat))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .setEnabled(true)
            .build()
        return listOf(shuffleButton, repeatButton)
    }

    private fun syncMediaButtonPreferences(force: Boolean = false) {
        if (serviceDestroyed) return
        val session = mediaSession ?: return
        val shuffleEnabled = _physicalShuffleEnabled.value
        val repeatMode = engine?.player?.repeatMode ?: Player.REPEAT_MODE_OFF
        val localeTag = LocaleUtils.getResolvedLocale(this).toLanguageTag()
        val nextState = Triple(shuffleEnabled, repeatMode, localeTag)
        if (!force && (lastMediaButtonState == nextState)) return
        session.setMediaButtonPreferences(buildMediaButtonPreferences(shuffleEnabled, repeatMode))
    }

    private fun applyPlaybackOptionsLive() {
        engine?.usbDacAudioSink?.pauseOnUsbUnplug = playbackOptions.pauseOnDisconnect
        outputController?.syncDecoderAndOffloadPolicy()
        controlManager?.syncSignalBypassEffects()
        controlManager?.refreshAudioFocusIfActive()
    }

    private fun createSessionActivityPendingIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        REQUEST_CODE_OPEN_NOW_PLAYING,
        Intent(this, MainActivity::class.java).apply {
            action = ACTION_OPEN_NOW_PLAYING
            putExtra(EXTRA_OPEN_NOW_PLAYING, true)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun stopServiceOnTaskRemoved(clearQueue: Boolean) {
        serviceStopping = true
        removeNotificationOnly()
        runOnPlaybackBlocking(PLAYBACK_THREAD_TASK_REMOVED_TIMEOUT_MS) {
            val p = engine?.player
            if ((p != null) && (p.playbackState != Player.STATE_IDLE)) {
                runCatching { controlManager?.persistCurrentPosition(commitSync = true) }
            }
            controlManager?.pausedByTransientFocus = false
            controlManager?.cancelFade(restoreVolume = true)
            runCatching { p?.playWhenReady = false }
            if (clearQueue) {
                runCatching { p?.stop() }
                runCatching { p?.clearMediaItems() }
                controlManager?.clearOriginalQueueSnapshot()
                outputController?.clearResumeAnchor()
                outputController?.clearDirectUriIndex()
            }
            controlManager?.abandonAudioFocus()
            p?.let(::refreshPlayerSnapshot)
        }
        stopSelf()
    }

    private fun removeNotificationOnly() {
        notificationManager?.cancelPendingBufferingNotification()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        notificationManager?.lastNotification?.notificationId?.let { id ->
            runCatching { NotificationManagerCompat.from(this).cancel(id) }
        }
        notificationManager?.clearNotificationState()
        outputController?.resetSyncedFgsType()
    }

    private fun extractSelectedAudioFormat(tracks: Tracks): Format? {
        for (group in tracks.groups) {
            if ((group.type == C.TRACK_TYPE_AUDIO) && group.isSelected && (group.length > 0)) {
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) return group.getTrackFormat(i)
                }
                return group.getTrackFormat(0)
            }
        }
        return null
    }

    private fun publishExoAudioFormat(format: Format?, mediaItem: MediaItem?) {
        if ((format == null) || (format.sampleRate <= 0)) return
        val songId = mediaItem?.mediaId?.substringBefore('#')?.toLongOrNull() ?: return
        _currentAudioFormat.value = ExoAudioFormatSnapshot(
            songId = songId,
            mimeType = format.sampleMimeType,
            sampleRate = format.sampleRate,
            pcmEncoding = format.pcmEncoding,
            bitrate = format.bitrate,
        )
    }

    private fun buildTimelinePrefetchKey(p: ExoPlayer?): String? {
        p ?: return null
        val nextIdx = p.nextMediaItemIndex
        val nextId = if ((nextIdx != C.INDEX_UNSET) && (nextIdx in 0 until p.mediaItemCount)) {
            p.getMediaItemAt(nextIdx).mediaId
        } else {
            null
        }
        return "${p.currentMediaItem?.mediaId}|$nextId|${p.repeatMode}"
    }
}
