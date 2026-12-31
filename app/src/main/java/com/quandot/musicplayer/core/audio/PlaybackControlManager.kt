/** PlaybackControlManager — Audio focus, soft fade, physical shuffle, sleep timer, position persistence, and diagnostics. */
@file:androidx.annotation.OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PlaybackDiagnosticsSnapshot

import com.quandot.musicplayer.core.model.AudioFocusDecision
import com.quandot.musicplayer.core.model.AudioFocusMode
import com.quandot.musicplayer.core.model.PLAYBACK_PREFS_NAME
import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot
import com.quandot.musicplayer.core.model.resolveAudioFocusDecision
import com.quandot.musicplayer.core.model.shouldBypassSignalEffects

// ═══ Shared Preference & Extra Keys ═══
internal const val PS_PREFS_NAME = PLAYBACK_PREFS_NAME
internal const val PS_PREF_IS_SHUFFLE = "is_shuffle"
internal const val PS_PREF_REPEAT_MODE = "repeat_mode"
internal const val PS_PREF_LAST_SONG_ID = "last_song_id"
internal const val PS_PREF_LAST_POSITION_MS = "last_position_ms"
internal const val PS_PREF_LAST_DURATION_MS = "last_duration_ms"
internal const val PS_PREF_SAVED_QUEUE_IDS = "saved_queue_ids"
internal const val PS_PREF_APP_COLOR_THEME = "app_color_theme"
internal const val PS_EXTRA_AUDIO_SPECS = "audio_specs"

private const val FADE_IN_DURATION_MS = 200L
private const val FADE_OUT_DURATION_MS = 180L
private const val FADE_STEPS = 12
private const val DUCK_VOLUME_SCALE = 0.2f
private const val PERIODIC_POSITION_SAVE_INTERVAL_MS = 5_000L
private const val PERIODIC_POSITION_MIN_DELTA_MS = 3_000L
private const val MAIN_LOOPER_SNAPSHOT_TIMEOUT_MS = 500L

// ═══ Pure Position Persistence Guards ═══
internal fun shouldPersistPlaybackPosition(
    playbackState: Int,
    positionMs: Long,
): Boolean {
    if (playbackState == Player.STATE_IDLE) return false
    if ((playbackState == Player.STATE_BUFFERING) && (positionMs <= 0L)) return false
    return true
}

internal fun resolveTransitionPositionMsToPersist(
    reason: Int,
    previousSongId: Long,
    newSongId: Long,
    currentPositionMs: Long,
    isBuffering: Boolean = false,
): Long? {
    if (newSongId != previousSongId) return 0L
    val safePos = currentPositionMs.coerceAtLeast(0L)
    return when (reason) {
        Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
        Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
        -> 0L
        Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> safePos.takeIf { it > 0L }
        Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> if (isBuffering && (safePos <= 0L)) null else safePos
        else -> safePos.takeIf { it > 0L }
    }
}

internal fun resolvePositionMsToPersist(
    resumeAnchorPosMs: Long?,
    explicitPosMs: Long?,
    liveClockPosMs: Long?,
    playerPosMs: Long,
): Long {
    val chosen = resumeAnchorPosMs?.takeIf { it >= 0L }
        ?: explicitPosMs?.takeIf { it >= 0L }
        ?: liveClockPosMs?.takeIf { it >= 0L }
        ?: playerPosMs
    return chosen.coerceAtLeast(0L)
}

internal fun persistExplicitPositionToPrefs(
    prefs: SharedPreferences,
    songId: Long?,
    positionMs: Long,
    durationMs: Long? = null,
    clearSong: Boolean = false,
    commitSync: Boolean = false,
) {
    prefs.edit(commit = commitSync) {
        if (clearSong) {
            putLong(PS_PREF_LAST_SONG_ID, -1L)
        } else if (songId != null) {
            putLong(PS_PREF_LAST_SONG_ID, songId)
        }
        putLong(PS_PREF_LAST_POSITION_MS, positionMs.coerceAtLeast(0L))
        if ((durationMs != null) && (durationMs > 0L)) {
            putLong(PS_PREF_LAST_DURATION_MS, durationMs)
        }
    }
}

// ═══ Playback Control Manager ═══
internal class PlaybackControlManager(
    private val service: PlaybackService,
    private val prefs: SharedPreferences,
    private val serviceScope: CoroutineScope,
    private val playbackHandler: Handler,
    private val playbackDispatcher: CoroutineDispatcher,
    private val getOptions: () -> PlaybackOptionsSnapshot,
    private val getPlayer: () -> ExoPlayer?,
    private val getSessionPlayer: () -> PlaybackSessionPlayer?,
    private val getUsbSink: () -> UsbDacAudioSink?,
    private val captureResumeAnchor: (reason: String) -> Unit,
    private val peekResumeAnchorPosMs: (mediaId: String?) -> Long?,
    private val reanchorIfPendingBeforePlay: (ExoPlayer) -> Boolean,
    private val getWakeLockHeld: () -> Boolean,
    private val getActiveDecoderLabel: () -> String,
    private val onFadeOutStateChanged: (Boolean) -> Unit = {},
) {
    private val audioManager = service.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val platformAudioAttributes: android.media.AudioAttributes = android.media.AudioAttributes.Builder()
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
        .apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setAllowedCapturePolicy(android.media.AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            }
        }
        .build()

    private var activeAudioFocusRequest: AudioFocusRequest? = null
    private var appliedWillPauseWhenDucked: Boolean? = null
    private var hasAudioFocus = false
    private var isFocusDucked = false
    private var becomingNoisyRegistered = false

    private var fadeJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var periodicSaveJob: Job? = null
    private var originalMediaItems: List<MediaItem> = emptyList()

    @Volatile
    var isFadingOut: Boolean = false
        private set

    @Volatile
    var pausedByTransientFocus: Boolean = false

    @Volatile
    var endOfTrackTimerConsumed: Boolean = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        handleAudioFocusChange(change)
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if ((intent.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) || !getOptions().pauseOnDisconnect) {
                return
            }
            val p = getPlayer() ?: return
            if (p.isPlaying || p.playWhenReady) {
                PDLog.i(PDLog.PLAYBACK, "BECOMING_NOISY_PAUSE", "action=pause")
                captureResumeAnchor("becoming_noisy")
                cancelFade(restoreVolume = true)
                p.pause()
            }
        }
    }

    // ═══ Lifecycle ═══
    fun start() {
        registerBecomingNoisyReceiver()
        registerDiagnosticsProvider()
    }

    fun release() {
        AppLogManager.serviceSnapshotProvider = null
        unregisterBecomingNoisyReceiver()
        cancelFade(restoreVolume = false)
        abandonAudioFocus()
        clearSleepTimerState()
        stopPeriodicPositionSave()
        persistCurrentPosition(commitSync = true)
        originalMediaItems = emptyList()
    }

    // ═══ Audio Focus & Becoming Noisy ═══
    fun requestAudioFocus(forceRebuild: Boolean = false): Boolean {
        val am = audioManager ?: return false
        val wantWillPause = getOptions().audioFocusMode == AudioFocusMode.PAUSE_ALWAYS
        if (hasAudioFocus && !forceRebuild && (appliedWillPauseWhenDucked == wantWillPause)) {
            return true
        }
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(platformAudioAttributes)
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(wantWillPause)
            .setOnAudioFocusChangeListener(audioFocusListener, playbackHandler)
            .build()
        return when (am.requestAudioFocus(req)) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                activeAudioFocusRequest = req
                appliedWillPauseWhenDucked = wantWillPause
                hasAudioFocus = true
                pausedByTransientFocus = false
                isFocusDucked = false
                true
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                activeAudioFocusRequest = req
                appliedWillPauseWhenDucked = wantWillPause
                hasAudioFocus = false
                pausedByTransientFocus = true
                isFocusDucked = false
                false
            }
            else -> {
                activeAudioFocusRequest = null
                appliedWillPauseWhenDucked = null
                hasAudioFocus = false
                pausedByTransientFocus = false
                isFocusDucked = false
                false
            }
        }
    }

    fun refreshAudioFocusIfActive() {
        val wantWillPause = getOptions().audioFocusMode == AudioFocusMode.PAUSE_ALWAYS
        if ((activeAudioFocusRequest != null) && (appliedWillPauseWhenDucked != wantWillPause)) {
            if (hasAudioFocus || (getPlayer()?.let { it.isPlaying || it.playWhenReady } == true)) {
                requestAudioFocus(forceRebuild = true)
            }
        }
        if (isFocusDucked && (getOptions().audioFocusMode == AudioFocusMode.IGNORE_SHORT_NOTIFICATIONS)) {
            isFocusDucked = false
            restoreTargetVolumeIfNotFading()
        }
    }

    fun abandonAudioFocus() {
        val am = audioManager ?: return
        activeAudioFocusRequest?.let { req -> runCatching { am.abandonAudioFocusRequest(req) } }
        activeAudioFocusRequest = null
        appliedWillPauseWhenDucked = null
        hasAudioFocus = false
        pausedByTransientFocus = false
        isFocusDucked = false
    }

    private fun handleAudioFocusChange(focusChange: Int) {
        val p = getPlayer() ?: return
        val decision = resolveAudioFocusDecision(
            focusChange = focusChange,
            mode = getOptions().audioFocusMode,
            isVoiceCallActive = isVoiceCallActive(),
            isBitPerfectOrDsd = isSignalTransformBypassed(),
        )
        when (decision) {
            AudioFocusDecision.RESUME_GAIN -> {
                hasAudioFocus = true
                isFocusDucked = false
                if (pausedByTransientFocus) {
                    pausedByTransientFocus = false
                    p.volume = activeTargetVolumeScale()
                    reanchorIfPendingBeforePlay(p)
                    p.play()
                } else {
                    restoreTargetVolumeIfNotFading()
                }
            }
            AudioFocusDecision.DUCK -> {
                isFocusDucked = true
                if (fadeJob?.isActive != true) p.volume = DUCK_VOLUME_SCALE
            }
            AudioFocusDecision.PAUSE_TRANSIENT -> {
                isFocusDucked = false
                if (p.isPlaying || p.playWhenReady) {
                    pausedByTransientFocus = true
                    captureResumeAnchor("focus_transient")
                    cancelFade(restoreVolume = true)
                    p.pause()
                }
            }
            AudioFocusDecision.PAUSE_PERMANENT -> {
                hasAudioFocus = false
                pausedByTransientFocus = false
                isFocusDucked = false
                cancelFade(restoreVolume = true)
                if (p.isPlaying || p.playWhenReady) {
                    captureResumeAnchor("focus_permanent")
                    p.pause()
                }
                PDLog.i(PDLog.PLAYBACK, "AUDIO_FOCUS_LOSS", "permanent=true action=expire_standby")
                UsbDacManager.expireHotStandbyNow("permanent_audio_focus_loss")
                abandonAudioFocus()
            }
            AudioFocusDecision.NO_ACTION -> Unit
        }
    }

    private fun isVoiceCallActive(): Boolean {
        val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        return (mode == AudioManager.MODE_RINGTONE) ||
            (mode == AudioManager.MODE_IN_CALL) ||
            (mode == AudioManager.MODE_IN_COMMUNICATION)
    }

    // ═══ Signal Bypass & Play/Pause Fade ═══
    fun isSignalTransformBypassed(): Boolean = shouldBypassSignalEffects(
        isUsbDirectReady = UsbDacManager.isDirectReady(),
        isDsdOrDopActive = getUsbSink()?.isBitPerfectOrDsdActive() == true,
    )

    fun syncSignalBypassEffects() {
        val p = getPlayer() ?: return
        val bypassed = isSignalTransformBypassed()
        p.skipSilenceEnabled = getOptions().skipSilenceEnabled && !bypassed
        if (bypassed) {
            cancelFade(restoreVolume = false)
            p.volume = 1.0f
        } else if (fadeJob?.isActive != true) {
            p.volume = activeTargetVolumeScale()
        }
    }

    fun cancelFade(restoreVolume: Boolean) {
        fadeJob?.cancel()
        fadeJob = null
        updateFadingOut(false)
        if (restoreVolume) getPlayer()?.volume = activeTargetVolumeScale()
    }

    fun performFadeInPlay(player: ExoPlayer) {
        cancelFade(restoreVolume = false)
        if (!getOptions().fadeOnPlayPause || isSignalTransformBypassed()) {
            player.volume = activeTargetVolumeScale()
            player.play()
            return
        }
        val targetVol = activeTargetVolumeScale()
        player.volume = 0f
        player.play()
        fadeJob = serviceScope.launch(playbackDispatcher) {
            val stepDelay = (FADE_IN_DURATION_MS / FADE_STEPS).coerceAtLeast(10L)
            for (step in 1..FADE_STEPS) {
                delay(stepDelay.milliseconds)
                ensureActive()
                if (isSignalTransformBypassed()) {
                    player.volume = 1.0f
                    return@launch
                }
                player.volume = targetVol * (step.toFloat() / FADE_STEPS.toFloat())
            }
            player.volume = activeTargetVolumeScale()
        }
    }

    fun performFadeOutPause(player: ExoPlayer) {
        if (isFadingOut && (fadeJob?.isActive == true)) {
            cancelFade(restoreVolume = false)
            player.pause()
            player.volume = activeTargetVolumeScale()
            return
        }
        cancelFade(restoreVolume = false)
        if (!getOptions().fadeOnPlayPause || isSignalTransformBypassed() || !player.isPlaying) {
            player.pause()
            player.volume = activeTargetVolumeScale()
            return
        }
        val startVol = player.volume.coerceIn(0f, 1f)
        if (startVol <= 0.01f) {
            player.pause()
            player.volume = activeTargetVolumeScale()
            return
        }
        updateFadingOut(true)
        fadeJob = serviceScope.launch(playbackDispatcher) {
            try {
                val stepDelay = (FADE_OUT_DURATION_MS / FADE_STEPS).coerceAtLeast(10L)
                for (step in 1..FADE_STEPS) {
                    delay(stepDelay.milliseconds)
                    ensureActive()
                    if (isSignalTransformBypassed()) {
                        player.pause()
                        player.volume = 1.0f
                        return@launch
                    }
                    player.volume = (startVol * (1f - (step.toFloat() / FADE_STEPS.toFloat()))).coerceAtLeast(0f)
                }
                player.pause()
                player.volume = activeTargetVolumeScale()
            } finally {
                updateFadingOut(false)
            }
        }
    }

    private fun updateFadingOut(fading: Boolean) {
        if (isFadingOut == fading) return
        isFadingOut = fading
        onFadeOutStateChanged(fading)
    }

    // ═══ Physical Queue Shuffle ═══
    fun setPhysicalShuffleInService(player: ExoPlayer, enabled: Boolean): Boolean {
        if (enabled == PlaybackService._physicalShuffleEnabled.value) return false
        val count = player.mediaItemCount
        player.shuffleModeEnabled = false
        if (count > 1) {
            val curIdx = player.currentMediaItemIndex.coerceIn(0, count - 1)
            val liveItems = ArrayList<MediaItem>(count)
            for (i in 0 until count) liveItems.add(player.getMediaItemAt(i))
            val activeItem = liveItems[curIdx]

            if (enabled) {
                originalMediaItems = liveItems
                val shuffledOthers = ArrayList<MediaItem>(count - 1)
                for (i in 0 until count) if (i != curIdx) shuffledOthers.add(liveItems[i])
                shuffledOthers.shuffle()
                if (curIdx > 0) player.moveMediaItem(curIdx, 0)
                if (player.mediaItemCount > 1) {
                    player.replaceMediaItems(1, player.mediaItemCount, shuffledOthers)
                } else if (shuffledOthers.isNotEmpty()) {
                    player.addMediaItems(1, shuffledOthers)
                }
            } else if (originalMediaItems.isNotEmpty()) {
                val origIdx = originalMediaItems.indexOfFirst { it.mediaId == activeItem.mediaId }
                    .takeIf { it >= 0 }
                    ?: originalMediaItems.indexOfFirst {
                        it.mediaId.substringBefore('#') == activeItem.mediaId.substringBefore('#')
                    }
                if (origIdx >= 0) {
                    val before = originalMediaItems.subList(0, origIdx)
                    val after = originalMediaItems.subList(origIdx + 1, originalMediaItems.size)
                    if ((curIdx + 1) < player.mediaItemCount) {
                        if (after.isEmpty()) player.removeMediaItems(curIdx + 1, player.mediaItemCount)
                        else player.replaceMediaItems(curIdx + 1, player.mediaItemCount, after)
                    } else if (after.isNotEmpty()) {
                        player.addMediaItems(curIdx + 1, after)
                    }
                    if (curIdx > 0) {
                        if (before.isEmpty()) player.removeMediaItems(0, curIdx)
                        else player.replaceMediaItems(0, curIdx, before)
                    } else if (before.isNotEmpty()) {
                        player.addMediaItems(0, before)
                    }
                }
                originalMediaItems = emptyList()
            }
        } else if (!enabled) {
            originalMediaItems = emptyList()
        }
        PlaybackService._physicalShuffleEnabled.value = enabled
        prefs.edit { putBoolean(PS_PREF_IS_SHUFFLE, enabled) }
        PDLog.d(PDLog.PLAYBACK, "PHYSICAL_SHUFFLE") { "enabled=$enabled" }
        return true
    }

    fun syncExternalShuffleState(enabled: Boolean, items: List<MediaItem>?) {
        if (items != null) {
            originalMediaItems = items
        } else if (!enabled) {
            originalMediaItems = emptyList()
        }
        prefs.edit { putBoolean(PS_PREF_IS_SHUFFLE, enabled) }
    }

    fun insertIntoOriginalQueueSnapshot(anchorMediaId: String?, item: MediaItem, appendAtEnd: Boolean) {
        if (!PlaybackService._physicalShuffleEnabled.value || originalMediaItems.isEmpty()) return
        originalMediaItems = insertMediaIdOrderedItem(
            items = originalMediaItems,
            anchorMediaId = anchorMediaId,
            newItem = item,
            appendAtEnd = appendAtEnd,
            mediaIdOf = { it.mediaId },
        )
    }

    fun appendToOriginalQueueSnapshot(items: List<MediaItem>) {
        if (items.isEmpty() || !PlaybackService._physicalShuffleEnabled.value || originalMediaItems.isEmpty()) return
        originalMediaItems = appendMediaIdOrderedItems(originalMediaItems, items)
    }

    fun removeFromOriginalQueueSnapshot(mediaId: String) {
        if (originalMediaItems.isEmpty()) return
        originalMediaItems = removeMediaIdOrderedItem(
            items = originalMediaItems,
            targetMediaId = mediaId,
            mediaIdOf = { it.mediaId },
        )
    }

    fun clearOriginalQueueSnapshot() {
        originalMediaItems = emptyList()
    }

    // ═══ Sleep Timer ═══
    fun restorePendingSleepTimerIfNeeded() {
        val pendingMinutes = PlaybackService._sleepTimerMinutes.value
        val pendingTargetMs = PlaybackService._sleepTimerTargetEpochMs.value
        if ((pendingMinutes <= 0) || (pendingTargetMs <= 0L)) return
        val remainingMs = pendingTargetMs - System.currentTimeMillis()
        if (remainingMs <= 0L) {
            clearSleepTimerState()
        } else {
            val remainingSec = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
            applySleepTimer(remainingSec, pendingTargetMs)
        }
    }

    fun applySleepTimer(modeOrSeconds: Long, targetEpochMs: Long) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        endOfTrackTimerConsumed = false
        when {
            modeOrSeconds == 0L -> {
                PlaybackService._sleepTimerMinutes.value = 0
                PlaybackService._sleepTimerRemainingSec.value = 0L
                PlaybackService._sleepTimerTargetEpochMs.value = 0L
                PDLog.i(PDLog.PLAYBACK, "SLEEP_TIMER_SET", "mode=off")
            }
            modeOrSeconds == PlaybackService.SLEEP_TIMER_END_OF_TRACK.toLong() -> {
                PlaybackService._sleepTimerMinutes.value = PlaybackService.SLEEP_TIMER_END_OF_TRACK
                PlaybackService._sleepTimerRemainingSec.value = 0L
                PlaybackService._sleepTimerTargetEpochMs.value = 0L
                PDLog.i(PDLog.PLAYBACK, "SLEEP_TIMER_SET", "mode=end_of_track")
            }
            modeOrSeconds > 0L -> {
                val safeSec = modeOrSeconds.coerceAtLeast(1L)
                val resolvedTarget = if (targetEpochMs > 0L) targetEpochMs else System.currentTimeMillis() + (safeSec * 1000L)
                PlaybackService._sleepTimerMinutes.value = ((safeSec + 59L) / 60L).toInt().coerceAtLeast(1)
                PlaybackService._sleepTimerRemainingSec.value = safeSec
                PlaybackService._sleepTimerTargetEpochMs.value = resolvedTarget
                val deadlineMs = SystemClock.elapsedRealtime() + (safeSec * 1000L)
                PDLog.i(PDLog.PLAYBACK, "SLEEP_TIMER_SET", "mode=countdown sec=$safeSec")
                sleepTimerJob = serviceScope.launch(playbackDispatcher) {
                    while (isActive) {
                        val remainingMs = deadlineMs - SystemClock.elapsedRealtime()
                        if (remainingMs <= 0L) break
                        PlaybackService._sleepTimerRemainingSec.value = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
                        delay(minOf(1000L, remainingMs).milliseconds)
                    }
                    if (isActive) {
                        PDLog.i(PDLog.PLAYBACK, "SLEEP_TIMER_FIRED", "mode=countdown")
                        PlaybackService.lastSleepTimerStopElapsedMs = SystemClock.elapsedRealtime()
                        cancelFade(restoreVolume = false)
                        getPlayer()?.pause()
                        clearSleepTimerState()
                    }
                }
            }
        }
    }

    fun clearSleepTimerState() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        PlaybackService._sleepTimerMinutes.value = 0
        PlaybackService._sleepTimerRemainingSec.value = 0L
        PlaybackService._sleepTimerTargetEpochMs.value = 0L
        restoreTargetVolumeIfNotFading()
    }

    fun fireEndOfTrackSleepTimerIfArmed(trigger: String, pausePlayer: Boolean): Boolean {
        if (PlaybackService._sleepTimerMinutes.value != PlaybackService.SLEEP_TIMER_END_OF_TRACK) {
            return false
        }
        PDLog.i(PDLog.PLAYBACK, "SLEEP_TIMER_FIRED", "mode=end_of_track trigger=$trigger")
        endOfTrackTimerConsumed = true
        PlaybackService.lastSleepTimerStopElapsedMs = SystemClock.elapsedRealtime()
        if (pausePlayer) {
            cancelFade(restoreVolume = false)
            getPlayer()?.pause()
        }
        clearSleepTimerState()
        return true
    }

    // ═══ Position Persistence ═══
    fun startPeriodicPositionSave() {
        periodicSaveJob?.cancel()
        periodicSaveJob = serviceScope.launch(playbackDispatcher) {
            var lastSongId = -1L
            var lastPosMs = -1L
            while (isActive) {
                delay(PERIODIC_POSITION_SAVE_INTERVAL_MS.milliseconds)
                ensureActive()
                val p = getPlayer() ?: break
                if (!p.isPlaying) break
                val mediaItem = p.currentMediaItem
                val mediaId = mediaItem?.mediaId
                val songId = mediaId?.substringBefore('#')?.toLongOrNull() ?: continue
                val posMs = resolvePositionMsToPersist(
                    resumeAnchorPosMs = peekResumeAnchorPosMs(mediaId),
                    explicitPosMs = null,
                    liveClockPosMs = PlaybackService.getLivePlayerPositionMsForSong(songId),
                    playerPosMs = p.currentPosition.coerceAtLeast(0L),
                )
                if ((songId == lastSongId) && (abs(posMs - lastPosMs) < PERIODIC_POSITION_MIN_DELTA_MS)) {
                    continue
                }
                lastSongId = songId
                lastPosMs = posMs
                val durMs = resolveDurationMs(p, mediaItem)
                persistExplicitPositionToPrefs(
                    prefs = prefs,
                    songId = songId,
                    positionMs = posMs,
                    durationMs = durMs,
                    commitSync = false,
                )
            }
        }
    }

    fun stopPeriodicPositionSave() {
        periodicSaveJob?.cancel()
        periodicSaveJob = null
    }

    fun persistCurrentPosition(
        commitSync: Boolean = false,
        explicitPositionMs: Long? = null,
        expectedSongId: Long? = null,
    ) {
        val p = getPlayer() ?: return
        val mediaItem = p.currentMediaItem ?: return
        val mediaId = mediaItem.mediaId
        val songId = mediaId.substringBefore('#').toLongOrNull() ?: return
        if ((expectedSongId != null) && (expectedSongId != songId)) return
        val posMs = resolvePositionMsToPersist(
            resumeAnchorPosMs = peekResumeAnchorPosMs(mediaId),
            explicitPosMs = explicitPositionMs,
            liveClockPosMs = PlaybackService.getLivePlayerPositionMsForSong(songId),
            playerPosMs = p.currentPosition.coerceAtLeast(0L),
        )
        if (!shouldPersistPlaybackPosition(p.playbackState, posMs)) return
        val durMs = resolveDurationMs(p, mediaItem)
        persistExplicitPositionToPrefs(
            prefs = prefs,
            songId = songId,
            positionMs = posMs,
            durationMs = durMs,
            commitSync = commitSync,
        )
    }

    fun persistExplicitPosition(
        songId: Long?,
        positionMs: Long,
        durationMs: Long? = null,
        clearSong: Boolean = false,
        commitSync: Boolean = false,
    ) {
        persistExplicitPositionToPrefs(
            prefs = prefs,
            songId = songId,
            positionMs = positionMs,
            durationMs = durationMs,
            clearSong = clearSong,
            commitSync = commitSync,
        )
    }

    fun persistPositionOnTransition(mediaItem: MediaItem?, reason: Int) {
        val songId = mediaItem?.mediaId?.substringBefore('#')?.toLongOrNull() ?: return
        val p = getPlayer()
        val previousSongId = prefs.getLong(PS_PREF_LAST_SONG_ID, -1L)
        val currentPosMs = p?.takeIf { it.playbackState != Player.STATE_IDLE }
            ?.currentPosition
            ?.coerceAtLeast(0L)
            ?: 0L
        val posToPersist = resolveTransitionPositionMsToPersist(
            reason = reason,
            previousSongId = previousSongId,
            newSongId = songId,
            currentPositionMs = currentPosMs,
            isBuffering = p?.playbackState == Player.STATE_BUFFERING,
        )
        val durMs = resolveDurationMs(p, mediaItem)
        prefs.edit {
            putLong(PS_PREF_LAST_SONG_ID, songId)
            if (posToPersist != null) putLong(PS_PREF_LAST_POSITION_MS, posToPersist)
            if (durMs > 0L) putLong(PS_PREF_LAST_DURATION_MS, durMs)
        }
    }

    // ═══ Diagnostics Snapshot ═══
    private fun registerDiagnosticsProvider() {
        AppLogManager.serviceSnapshotProvider = {
            if (Looper.myLooper() == playbackHandler.looper) {
                captureDiagnosticsSnapshot()
            } else {
                val latch = CountDownLatch(1)
                var snap: PlaybackDiagnosticsSnapshot? = null
                playbackHandler.post {
                    snap = try {
                        captureDiagnosticsSnapshot()
                    } finally {
                        latch.countDown()
                    }
                }
                latch.await(MAIN_LOOPER_SNAPSHOT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                snap ?: PlaybackDiagnosticsSnapshot(playbackStateLabel = "TIMEOUT_PLAYBACK_LOOPER")
            }
        }
    }

    private fun captureDiagnosticsSnapshot(): PlaybackDiagnosticsSnapshot {
        val p = getPlayer()
        val sp = getSessionPlayer()
        val (sinkMode, directDetail) = AppLogManager.getCurrentSinkSummary()
        val curMd = p?.currentMediaItem?.mediaMetadata
        val remoteVolStr = if (sp != null) {
            val info = sp.deviceInfo
            val kind = if (info.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) "REMOTE" else "LOCAL"
            "playbackType=$kind, vol=${sp.deviceVolume}/${info.maxVolume}, muted=${sp.isDeviceMuted}"
        } else {
            "N/A"
        }
        val decLabel = getActiveDecoderLabel()
        val baseFmt = formatAudioSummary(p?.audioFormat)
        val fmtWithDecoder = if (decLabel.isNotEmpty()) "$baseFmt [dec=$decLabel]" else baseFmt
        return PlaybackDiagnosticsSnapshot(
            playbackStateLabel = playbackStateLabel(p?.playbackState ?: Player.STATE_IDLE),
            playWhenReady = p?.playWhenReady == true,
            isPlaying = p?.isPlaying == true,
            shuffleEnabled = PlaybackService._physicalShuffleEnabled.value,
            repeatMode = p?.repeatMode ?: 0,
            playbackSpeed = p?.playbackParameters?.speed ?: 1.0f,
            playbackPitch = p?.playbackParameters?.pitch ?: 1.0f,
            currentTitle = curMd?.title?.toString().orEmpty(),
            currentArtist = curMd?.artist?.toString().orEmpty(),
            sourceSpecs = curMd?.extras?.getString(PS_EXTRA_AUDIO_SPECS).orEmpty(),
            exoAudioFormat = fmtWithDecoder,
            audioSessionId = p?.audioSessionId ?: 0,
            wakeLockHeld = getWakeLockHeld(),
            mediaSessionVolume = remoteVolStr,
            activeAudioSinkMode = sinkMode,
            activeUsbDirectDetail = directDetail,
            lastAudioTrackConfig = AppLogManager.getLastAudioTrackSummary(),
            bitPerfectMixerStatus = AppLogManager.getLastMixerAttrSummary(),
            lastPlayerError = AppLogManager.getLastPlayerErrorSummary(),
        )
    }

    // ═══ Private Helpers ═══
    private fun activeTargetVolumeScale(): Float =
        if (isFocusDucked && !isSignalTransformBypassed()) DUCK_VOLUME_SCALE else 1.0f

    private fun restoreTargetVolumeIfNotFading() {
        if (fadeJob?.isActive != true) getPlayer()?.volume = activeTargetVolumeScale()
    }

    private fun registerBecomingNoisyReceiver() {
        if (becomingNoisyRegistered) return
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            service.registerReceiver(becomingNoisyReceiver, filter, null, playbackHandler, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            service.registerReceiver(becomingNoisyReceiver, filter, null, playbackHandler)
        }
        becomingNoisyRegistered = true
    }

    private fun unregisterBecomingNoisyReceiver() {
        if (!becomingNoisyRegistered) return
        runCatching { service.unregisterReceiver(becomingNoisyReceiver) }
        becomingNoisyRegistered = false
    }

    private fun resolveDurationMs(player: ExoPlayer?, item: MediaItem?): Long =
        player?.duration?.takeIf { (it != C.TIME_UNSET) && (it > 0L) }
            ?: item?.mediaMetadata?.durationMs?.takeIf { it > 0L }
            ?: 0L
}

// ═══ Formatting Helpers ═══
internal fun playbackStateLabel(state: Int): String = when (state) {
    Player.STATE_IDLE -> "STATE_IDLE"
    Player.STATE_BUFFERING -> "STATE_BUFFERING"
    Player.STATE_READY -> "STATE_READY"
    Player.STATE_ENDED -> "STATE_ENDED"
    else -> "STATE($state)"
}

internal fun formatAudioSummary(fmt: Format?): String = if (fmt == null) {
    "none"
} else {
    "mime=${fmt.sampleMimeType}, rate=${fmt.sampleRate}Hz, ch=${fmt.channelCount}, " +
        "pcmEnc=${fmt.pcmEncoding}, bitrate=${fmt.bitrate}, codecs=${fmt.codecs}"
}
