/** PlaybackServiceBridge — Unified, low-RAM communication bridge between playback controller and PlaybackService. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.common.isSameSongInstance

import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.model.OnQueueEndMode
import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot
import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
private const val MAX_PENDING_CONTROLLER_ACTIONS = 16
private const val MAX_SUPPRESSED_STALE_MEDIA_IDS = 8
private const val POST_TRANSITION_ZERO_HOLD_MS = 900L
private const val POST_TRANSITION_ZERO_TOLERANCE_MS = 500L
private const val SAME_TRACK_REPEAT_MIN_OLD_POS_MS = 1_000L
private const val SAME_TRACK_REPEAT_MAX_ACTUAL_POS_MS = 1_500L
private const val REPEAT_REWIND_DEDUP_MS = 350L
private const val PENDING_PAUSE_GUARD_MS = 400L

// ═══ Pure Bridge Guards ═══
internal fun shouldKeepOptimisticPlayingDuringBuffering(
    playing: Boolean,
    playWhenReady: Boolean,
    playbackState: Int,
    playbackSuppressionReason: Int = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
): Boolean = !playing &&
    playWhenReady &&
    (playbackState == Player.STATE_BUFFERING) &&
    (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE)

internal fun resolveControllerEffectivePlaying(
    isPlaying: Boolean,
    playWhenReady: Boolean,
    playbackState: Int,
    playbackSuppressionReason: Int,
    isFadingOut: Boolean,
    hasPendingPauseGuard: Boolean,
): Boolean {
    if (isFadingOut || hasPendingPauseGuard || !playWhenReady) return false
    if (isPlaying) return true
    return shouldKeepOptimisticPlayingDuringBuffering(
        playing = false,
        playWhenReady = true,
        playbackState = playbackState,
        playbackSuppressionReason = playbackSuppressionReason,
    )
}

internal fun shouldPreservePositionOnRestoreTransition(
    reason: Int,
    isSameSongInstance: Boolean,
    hasCurrentSong: Boolean,
    isSameSongId: Boolean = isSameSongInstance,
    isRestoreHoldActive: Boolean = false,
): Boolean = (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) &&
    (isSameSongInstance || !hasCurrentSong || (isSameSongId && isRestoreHoldActive))

internal fun resolvePreservedTransitionPositionMs(
    controllerPosMs: Long,
    currentPosMs: Long,
    savedPosMs: Long,
): Long = when {
    controllerPosMs > 0L -> controllerPosMs
    currentPosMs > 0L -> currentPosMs
    else -> savedPosMs.coerceAtLeast(0L)
}

internal fun shouldAcceptControllerPositionUpdate(
    controllerPosMs: Long,
    playbackState: Int,
    currentUiPosMs: Long,
): Boolean = !((controllerPosMs <= 0L) && (playbackState == Player.STATE_BUFFERING) && (currentUiPosMs > 0L))

internal fun shouldAcceptAutoSameTrackRepeatRewind(
    reason: Int,
    oldMediaItemIndex: Int,
    newMediaItemIndex: Int,
    oldPositionMs: Long,
    newPositionMs: Long,
    nowElapsedMs: Long,
    lastHandledElapsedMs: Long,
    serviceAutoTransitionSeq: Long,
    lastHandledAutoTransitionSeq: Long,
    actualPositionMs: Long,
    hasPendingPlaylistSync: Boolean = false,
): Boolean {
    if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION) return false
    if (oldMediaItemIndex != newMediaItemIndex) return false
    if ((oldPositionMs < SAME_TRACK_REPEAT_MIN_OLD_POS_MS) ||
        (newPositionMs > POST_TRANSITION_ZERO_TOLERANCE_MS)
    ) {
        return false
    }
    if (serviceAutoTransitionSeq > 0L) {
        if (serviceAutoTransitionSeq == lastHandledAutoTransitionSeq) return false
    } else if ((nowElapsedMs - lastHandledElapsedMs) <= REPEAT_REWIND_DEDUP_MS) {
        return false
    }
    if (hasPendingPlaylistSync && (actualPositionMs > POST_TRANSITION_ZERO_TOLERANCE_MS)) {
        return false
    }
    return actualPositionMs <= SAME_TRACK_REPEAT_MAX_ACTUAL_POS_MS
}

internal fun shouldSkipAnchorSyncForMismatchedTrack(
    expectedSongId: Long?,
    controllerSongId: Long?,
): Boolean = (expectedSongId != null) && (controllerSongId != null) && (controllerSongId != expectedSongId)

internal fun shouldReleasePendingSeek(
    seekSeq: Long,
    playbackState: Int,
    nowElapsedMs: Long,
    deadlineElapsedMs: Long,
    isRestore: Boolean,
    candidatePosMs: Long,
    targetMs: Long,
    isSeekConfirmed: Boolean,
): Boolean {
    if (nowElapsedMs >= deadlineElapsedMs) return true
    if (isRestore) {
        if (playbackState != Player.STATE_READY) return false
        return if (targetMs <= 0L) candidatePosMs >= 0L else candidatePosMs > 0L
    }
    if (!isSeekConfirmed || (playbackState == Player.STATE_BUFFERING)) return false
    return if (seekSeq > 0L) true else candidatePosMs >= 0L
}

internal fun shouldSyncUiPositionFromController(
    hasCurrentMediaItem: Boolean,
    playbackState: Int,
): Boolean = hasCurrentMediaItem && (playbackState != Player.STATE_IDLE)

internal fun shouldObserveLiveAnchorUpdates(
    isUiVisible: Boolean,
    pendingSeekDeadlineMs: Long,
): Boolean = isUiVisible || (pendingSeekDeadlineMs > 0L)

internal fun shouldForwardAnchorUpdateToBridge(
    hasPendingSeek: Boolean,
    previousMediaId: String?,
    previousIsPlaying: Boolean?,
    previousDurationMs: Long?,
    isPreviousAnchorStale: Boolean,
    anchorMediaId: String?,
    anchorIsPlaying: Boolean,
    anchorDurationMs: Long,
): Boolean = hasPendingSeek ||
    isPreviousAnchorStale ||
    (previousMediaId != anchorMediaId) ||
    (previousIsPlaying != anchorIsPlaying) ||
    (previousDurationMs != anchorDurationMs)

internal fun shouldBlockPositionOverwriteWhilePausedRestoreLocked(
    lockSongId: Long,
    lockPosMs: Long,
    activeSongId: Long?,
    isPlaying: Boolean,
    playWhenReady: Boolean,
): Boolean {
    if ((lockSongId <= 0L) || (lockPosMs <= 0L)) return false
    if (isPlaying || playWhenReady) return false
    return (activeSongId == null) || (activeSongId == lockSongId)
}

internal fun shouldReseekLockedRestorePositionOnResume(
    lockedPosMs: Long,
    livePlayerPosMs: Long,
    driftThresholdMs: Long = 2_000L,
): Boolean = (lockedPosMs > 0L) && (abs(livePlayerPosMs - lockedPosMs) > driftThresholdMs)

internal fun isFreshLiveClockAnchor(
    capturedRealtimeNanos: Long,
    nowRealtimeNanos: Long,
    maxAgeNs: Long,
): Boolean {
    if ((capturedRealtimeNanos <= 0L) || (maxAgeNs < 0L)) return false
    val ageNs = nowRealtimeNanos - capturedRealtimeNanos
    return (ageNs >= 0L) && (ageNs <= maxAgeNs)
}

// ═══ Pending Action Queue ═══
internal enum class PendingControllerActionKind {
    PLAYBACK_OVERRIDE,
    COLD_SEEK,
    STATE_SYNC,
}

internal fun classifyPendingControllerAction(key: String?): PendingControllerActionKind = when (key) {
    PENDING_ACTION_KEY_PLAY -> PendingControllerActionKind.PLAYBACK_OVERRIDE
    PENDING_ACTION_KEY_SEEK -> PendingControllerActionKind.COLD_SEEK
    else -> PendingControllerActionKind.STATE_SYNC
}

internal fun shouldPreserveSessionRestoreBeforeDrain(actionKeys: List<String?>): Boolean =
    actionKeys.none { classifyPendingControllerAction(it) == PendingControllerActionKind.PLAYBACK_OVERRIDE }

internal class PendingControllerActionQueue<T>(
    private val maxCapacity: Int = MAX_PENDING_CONTROLLER_ACTIONS,
) {
    private data class Entry<T>(val key: String?, val action: (T) -> Unit)

    private val queue = ArrayDeque<Entry<T>>(4)

    val isEmpty: Boolean
        get() = queue.isEmpty()

    fun enqueue(action: (T) -> Unit) {
        if (queue.size >= maxCapacity) queue.removeFirst()
        queue.addLast(Entry(key = null, action = action))
    }

    fun enqueueCoalesced(key: String, action: (T) -> Unit) {
        queue.removeAll { it.key == key }
        if (queue.size >= maxCapacity) queue.removeFirst()
        queue.addLast(Entry(key = key, action = action))
    }

    fun snapshotKeys(): List<String?> = queue.map { it.key }

    fun drainMatching(target: T, predicate: (String?) -> Boolean) {
        if (queue.isEmpty()) return
        val remaining = ArrayList<Entry<T>>(queue.size)
        val matched = ArrayList<Entry<T>>(queue.size)
        while (queue.isNotEmpty()) {
            val entry = queue.removeFirst()
            if (predicate(entry.key)) matched.add(entry) else remaining.add(entry)
        }
        queue.addAll(remaining)
        for (i in matched.indices) matched[i].action.invoke(target)
    }

    fun drainTo(target: T) {
        while (queue.isNotEmpty()) queue.removeFirst().action.invoke(target)
    }

    fun clear() = queue.clear()
}

// ═══ PlaybackService Static Gateway ═══
/** Single gateway decoupling Compose UI and ViewModel layers from [PlaybackService] internals. */
object PlaybackServiceGateway {
    val currentAudioFormat: StateFlow<ExoAudioFormatSnapshot?>
        get() = PlaybackService.currentAudioFormat

    val isPhysicalShuffleEnabled: StateFlow<Boolean>
        get() = PlaybackService.isPhysicalShuffleEnabled

    val isBluetoothOutputActive: StateFlow<Boolean>
        get() = PlaybackService.isBluetoothOutputActive

    val sleepTimerMinutes: StateFlow<Int>
        get() = PlaybackService.sleepTimerMinutes

    val sleepTimerRemainingSec: StateFlow<Long>
        get() = PlaybackService.sleepTimerRemainingSec

    val sleepTimerTargetEpochMs: StateFlow<Long>
        get() = PlaybackService.sleepTimerTargetEpochMs

    internal val liveClockAnchorFlow: StateFlow<PlaybackClockAnchor?>
        get() = PlaybackService.liveClockAnchorFlow

    internal fun peekLiveClockAnchor(): PlaybackClockAnchor? = PlaybackService.peekLiveClockAnchor()

    internal fun requestLivePositionAnchorRefreshIfStale() =
        PlaybackService.requestLivePositionAnchorRefreshIfStale()

    internal fun getLiveClockAnchor(): PlaybackClockAnchor? = PlaybackService.getLiveClockAnchor()

    fun getLivePlayerPositionMs(): Long? = PlaybackService.getLivePlayerPositionMs()

    fun getLivePlayerPositionMsForSong(expectedSongId: Long): Long? =
        PlaybackService.getLivePlayerPositionMsForSong(expectedSongId)

    fun getLivePlaybackSpeed(): Float = PlaybackService.getLivePlaybackSpeed()

    fun isHardwareOutputWarmingUp(): Boolean = PlaybackService.isHardwareOutputWarmingUp()

    fun isFadingOut(): Boolean = PlaybackService.isFadingOut()

    fun wasRecentlyStoppedBySleepTimer(windowMs: Long = 2_500L): Boolean =
        PlaybackService.wasRecentlyStoppedBySleepTimer(windowMs)

    fun notifyPlaybackOptionsChanged(snapshot: PlaybackOptionsSnapshot) =
        PlaybackService.notifyPlaybackOptionsChanged(snapshot)

    fun resetLivePositionClock() = PlaybackService.resetLivePositionClock()

    internal fun currentAutoTransitionDiscontinuitySeq(): Long =
        PlaybackService.currentAutoTransitionDiscontinuitySeq()

    fun beginUserSeek(expectedSongId: Long?, targetMs: Long): Long =
        PlaybackService.beginUserSeek(expectedSongId, targetMs)

    fun isUserSeekConfirmed(seekSeq: Long): Boolean =
        PlaybackService.isUserSeekConfirmed(seekSeq)

    fun hasPendingUserSeekForSong(expectedSongId: Long): Boolean =
        PlaybackService.hasPendingUserSeekForSong(expectedSongId)

    fun persistPositionNow(
        explicitPositionMs: Long? = null,
        expectedSongId: Long? = null,
        commitSync: Boolean = false,
    ) = PlaybackService.requestPersistPosition(
        explicitPositionMs = explicitPositionMs,
        expectedSongId = expectedSongId,
        commitSync = commitSync,
    )

    fun resetPersistedPosition(
        context: Context,
        songId: Long?,
        positionMs: Long = 0L,
        durationMs: Long? = null,
        clearSong: Boolean = false,
        commitSync: Boolean = false,
    ) = PlaybackService.requestExplicitPositionReset(
        context = context,
        songId = songId,
        positionMs = positionMs,
        durationMs = durationMs,
        clearSong = clearSong,
        commitSync = commitSync,
    )

    fun prepareForUsbDirectDisable() = PlaybackService.prepareForUsbDirectDisable()

    fun onColorThemeChanged(colorTheme: AppColorTheme? = null) =
        PlaybackService.onColorThemeChanged(colorTheme)

    fun setAudioReactiveBackgroundEnabled(enabled: Boolean) =
        PlaybackService.setAudioReactiveBackgroundEnabled(enabled)

    fun setReactiveConsumerActive(active: Boolean) =
        PlaybackService.setReactiveConsumerActive(active)

    fun setSleepTimerDirect(modeOrSeconds: Long, targetEpochMs: Long) =
        PlaybackService.setSleepTimerDirect(modeOrSeconds, targetEpochMs)

    fun setPhysicalShuffleState(enabled: Boolean, originalMediaItems: List<MediaItem>? = null) =
        PlaybackService.setPhysicalShuffleState(enabled, originalMediaItems)

    fun insertIntoOriginalQueueSnapshot(anchorMediaId: String?, item: MediaItem, appendAtEnd: Boolean) =
        PlaybackService.insertIntoOriginalQueueSnapshot(anchorMediaId, item, appendAtEnd)

    fun appendToOriginalQueueSnapshot(items: List<MediaItem>) =
        PlaybackService.appendToOriginalQueueSnapshot(items)

    fun removeFromOriginalQueueSnapshot(mediaId: String) =
        PlaybackService.removeFromOriginalQueueSnapshot(mediaId)

    fun isOpenNowPlayingIntent(intent: Intent): Boolean =
        (intent.action == PlaybackService.ACTION_OPEN_NOW_PLAYING) ||
            intent.getBooleanExtra(PlaybackService.EXTRA_OPEN_NOW_PLAYING, false)

    fun isServiceRunning(): Boolean = PlaybackService.isServiceRunning()
}

// ═══ Bridge Host Contract ═══
internal interface PlaybackBridgeHost {
    val application: Application
    val scope: CoroutineScope
    val prefs: SharedPreferences
    val isCleared: Boolean
    val currentSongValue: Song?
    val currentQueueValue: List<Song>
    val currentPositionMs: Long
    val currentDurationMs: Long
    val repeatModeValue: Int
    val isShuffleValue: Boolean
    val favoriteSongIds: Set<Long>
    val onQueueEndMode: OnQueueEndMode
    val pendingShuffleState: Boolean?
    val isQueuePreparing: Boolean
    val isControllerQueueDesynced: Boolean
    val shuffleSyncSuppressionUntilElapsedMs: Long
    val isRepeatTogglePending: Boolean
    val pendingRepeatMode: Int?

    fun hasPendingExternalSong(): Boolean
    fun consumePendingExternalSong(): Song?
    fun onPlayingChanged(playing: Boolean)
    fun onRepeatModeChanged(mode: Int)
    fun onShuffleFlagSynced(enabled: Boolean)
    fun onPositionSynced(positionMs: Long, durationMs: Long)
    fun onTrackEnded(finalPositionMs: Long, durationMs: Long)
    fun onQueueClearedByController()
    fun onTrackTransitioned(
        song: Song,
        queueIndex: Int,
        isLiked: Boolean,
        wasOptimisticMatch: Boolean,
    )
    fun onSameTrackRepeatRewind()
    fun onRestoreTransitionApplied(song: Song, queueIndex: Int, positionMs: Long?, durationMs: Long?)
    fun onPlaybackError(songTitle: String, skippedToNext: Boolean)
    fun onQueueEndedAdvanceRequested()
    fun onExternalShuffleChanged(enabled: Boolean)
    fun onExternalSongPlayRequested(song: Song)
    fun onPostConnectRestore(controller: MediaController)
    fun resolveSongFromMediaId(mediaId: String?, index: Int): Song?
    fun recordSongPlayed(songId: Long)
}

// ═══ ViewModel <-> MediaController Bridge ═══
internal class PlaybackServiceBridge(
    private val host: PlaybackBridgeHost,
) {
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var syncJob: Job? = null
    private var liveAnchorObserverJob: Job? = null
    private val pendingActions = PendingControllerActionQueue<MediaController>()
    private val suppressedStaleMediaIds = LinkedHashSet<String>(MAX_SUPPRESSED_STALE_MEDIA_IDS)
    private var lastObservedAnchorMediaId: String? = null
    private var lastObservedAnchorIsPlaying: Boolean? = null
    private var lastObservedAnchorDurationMs: Long? = null
    private var lastObservedAnchorStale: Boolean = true

    var controller: MediaController? = null
        private set

    @Volatile
    var isUiVisible: Boolean = true
        private set

    @Volatile
    var isNowPlayingExpanded: Boolean = false
        private set

    @Volatile
    var pendingTrackMediaId: String? = null
        private set

    @Volatile
    private var pendingResetDeadlineMs: Long = 0L

    @Volatile
    var pendingSeekTargetMs: Long = -1L
        private set

    @Volatile
    private var pendingSeekDeadlineMs: Long = 0L

    @Volatile
    private var pendingSeekSeq: Long = 0L

    @Volatile
    private var isRestoreSeekHold: Boolean = false

    @Volatile
    private var pendingPauseGuardUntilMs: Long = 0L

    @Volatile
    var pausedRestoreLockSongId: Long = -1L
        private set

    @Volatile
    var pausedRestoreLockPositionMs: Long = -1L
        private set

    private var wasAtNaturalEnd: Boolean = false
    private var lastRepeatRewindElapsedMs: Long = 0L
    private var lastHandledAutoTransitionSeq: Long = 0L

    @Volatile
    var consecutivePlaybackErrors: Int = 0
        private set

    // ═══ Optimistic Guard Controls ═══
    fun armPendingTrack(
        mediaId: String,
        previousMediaId: String? = null,
        windowMs: Long = OPTIMISTIC_RESET_WINDOW_MS,
    ) {
        val priorPending = pendingTrackMediaId
        if (!previousMediaId.isNullOrBlank() && (previousMediaId != mediaId)) {
            recordSuppressedStaleMediaId(previousMediaId)
        }
        if (!priorPending.isNullOrBlank() && (priorPending != mediaId)) {
            recordSuppressedStaleMediaId(priorPending)
        }
        suppressedStaleMediaIds.remove(mediaId)
        pendingTrackMediaId = mediaId
        pendingResetDeadlineMs = SystemClock.elapsedRealtime() + windowMs
        wasAtNaturalEnd = false
    }

    fun clearPendingTrack() {
        pendingTrackMediaId = null
        pendingResetDeadlineMs = 0L
        suppressedStaleMediaIds.clear()
    }

    fun armPendingSeek(
        targetMs: Long,
        durationMs: Long,
        isRestore: Boolean,
        seekSeq: Long = 0L,
    ) {
        pendingSeekTargetMs = targetMs
        pendingSeekDeadlineMs = SystemClock.elapsedRealtime() + durationMs
        pendingSeekSeq = seekSeq
        isRestoreSeekHold = isRestore
        wasAtNaturalEnd = false
        syncLiveAnchorObserverState()
    }

    fun clearPendingSeek() {
        pendingSeekDeadlineMs = 0L
        pendingSeekTargetMs = -1L
        pendingSeekSeq = 0L
        isRestoreSeekHold = false
        syncLiveAnchorObserverState()
    }

    fun armPendingPauseGuard() {
        pendingPauseGuardUntilMs = SystemClock.elapsedRealtime() + PENDING_PAUSE_GUARD_MS
    }

    fun clearPendingPauseGuard() {
        pendingPauseGuardUntilMs = 0L
    }

    fun armPausedRestoreLock(songId: Long, positionMs: Long) {
        if ((songId <= 0L) || (positionMs <= 0L)) {
            clearPausedRestoreLock()
            return
        }
        pausedRestoreLockSongId = songId
        pausedRestoreLockPositionMs = positionMs
    }

    fun clearPausedRestoreLock() {
        pausedRestoreLockSongId = -1L
        pausedRestoreLockPositionMs = -1L
    }

    fun isPausedRestoreLockActiveFor(songId: Long?, liveController: MediaController? = controller): Boolean {
        return shouldBlockPositionOverwriteWhilePausedRestoreLocked(
            lockSongId = pausedRestoreLockSongId,
            lockPosMs = pausedRestoreLockPositionMs,
            activeSongId = songId,
            isPlaying = liveController?.isPlaying == true,
            playWhenReady = liveController?.playWhenReady == true,
        )
    }

    fun clearAllGuards() {
        clearPendingTrack()
        clearPendingSeek()
        clearPendingPauseGuard()
        clearPausedRestoreLock()
        wasAtNaturalEnd = false
        lastHandledAutoTransitionSeq = 0L
        lastObservedAnchorStale = true
    }

    fun resetPlaybackErrors() {
        consecutivePlaybackErrors = 0
    }

    private fun recordSuppressedStaleMediaId(mediaId: String) {
        if (suppressedStaleMediaIds.size >= MAX_SUPPRESSED_STALE_MEDIA_IDS) {
            suppressedStaleMediaIds.firstOrNull()?.let(suppressedStaleMediaIds::remove)
        }
        suppressedStaleMediaIds.add(mediaId)
    }

    // ═══ Connection Lifecycle ═══
    fun ensureConnected(
        coalesceKey: String? = null,
        onConnected: ((MediaController) -> Unit)? = null,
    ) {
        if (host.isCleared) return
        controller?.let { live ->
            onConnected?.invoke(live)
            return
        }
        if (onConnected != null) {
            if (coalesceKey != null) {
                pendingActions.enqueueCoalesced(coalesceKey, onConnected)
            } else {
                pendingActions.enqueue(onConnected)
            }
        }
        if (controllerFuture == null) connect()
    }

    fun connect() {
        if (host.isCleared || (controllerFuture != null)) return
        val app = host.application
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        lateinit var builtFuture: ListenableFuture<MediaController>
        builtFuture = MediaController.Builder(app, token)
            .setListener(
                object : MediaController.Listener {
                    override fun onDisconnected(disconnected: MediaController) {
                        if (controller === disconnected) {
                            controller = null
                            clearAllGuards()
                            host.onPlayingChanged(false)
                            stopAnchorSync()
                            syncLiveAnchorObserverState()
                        }
                        if (controllerFuture === builtFuture) {
                            controllerFuture = null
                            MediaController.releaseFuture(builtFuture)
                        }
                    }
                },
            )
            .buildAsync()
        controllerFuture = builtFuture
        builtFuture.addListener(
            { onControllerFutureCompleted(builtFuture) },
            ContextCompat.getMainExecutor(app),
        )
    }

    fun releaseAndPersistPosition() {
        pendingActions.clear()
        stopAnchorSync()
        liveAnchorObserverJob?.cancel()
        liveAnchorObserverJob = null
        controller?.let { live ->
            if (live.currentMediaItem != null) {
                val songId = live.currentMediaItem?.mediaId?.substringBefore('#')?.toLongOrNull()
                persistCurrentPositionToService(live, expectedSongId = songId, commitSync = true)
            }
        }
        clearAllGuards()
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    // ═══ Commands & Anchor Resolution ═══
    fun sendPlaybackOptions(snapshot: PlaybackOptionsSnapshot) {
        val live = controller
        if ((live != null) && live.isConnected) {
            val cmd = SessionCommand(PlaybackService.ACTION_SYNC_PLAYBACK_OPTIONS, Bundle.EMPTY)
            runCatching { live.sendCustomCommand(cmd, Bundle.EMPTY) }.onFailure {
                PlaybackServiceGateway.notifyPlaybackOptionsChanged(snapshot)
            }
        } else {
            PlaybackServiceGateway.notifyPlaybackOptionsChanged(snapshot)
        }
    }

    fun persistCurrentPositionToService(
        liveController: MediaController,
        expectedSongId: Long? = host.currentSongValue?.id,
        commitSync: Boolean = false,
    ): Long {
        val activeSeekTarget = pendingSeekTargetMs.takeIf {
            (pendingSeekDeadlineMs > 0L) && (it >= 0L) && (SystemClock.elapsedRealtime() < pendingSeekDeadlineMs)
        }
        val resolvedPos = activeSeekTarget ?: resolveAccuratePositionMs(liveController, expectedSongId = expectedSongId)
        if (shouldPersistPlaybackPosition(liveController.playbackState, resolvedPos)) {
            PlaybackServiceGateway.persistPositionNow(
                explicitPositionMs = resolvedPos,
                expectedSongId = expectedSongId,
                commitSync = commitSync,
            )
        }
        return resolvedPos
    }

    fun sendSleepTimer(modeOrSeconds: Long, targetEpochMs: Long) {
        val live = controller
        if ((live != null) && live.isConnected) {
            val args = Bundle().apply {
                putLong(PlaybackService.EXTRA_SLEEP_TIMER_MODE, modeOrSeconds)
                putLong(PlaybackService.EXTRA_SLEEP_TIMER_TARGET_EPOCH_MS, targetEpochMs)
            }
            val cmd = SessionCommand(PlaybackService.ACTION_SET_SLEEP_TIMER, Bundle.EMPTY)
            runCatching { live.sendCustomCommand(cmd, args) }.onFailure {
                PlaybackServiceGateway.setSleepTimerDirect(modeOrSeconds, targetEpochMs)
            }
        } else {
            PlaybackServiceGateway.setSleepTimerDirect(modeOrSeconds, targetEpochMs)
        }
    }

    fun resolveAccuratePositionMs(
        liveController: MediaController,
        expectedSongId: Long? = host.currentSongValue?.id,
    ): Long {
        val livePos = if (expectedSongId != null) {
            PlaybackServiceGateway.getLivePlayerPositionMsForSong(expectedSongId)
        } else {
            PlaybackServiceGateway.getLivePlayerPositionMs()
        }
        if (livePos != null) return livePos
        if (expectedSongId != null) {
            val ctrlSongId = liveController.currentMediaItem?.mediaId?.substringBefore('#')?.toLongOrNull()
            if ((ctrlSongId != null) && (ctrlSongId != expectedSongId)) return 0L
        }
        return liveController.currentPosition.coerceAtLeast(0L)
    }

    // ═══ UI Visibility & Anchor Sync ═══
    fun setUiVisible(visible: Boolean) {
        val unchanged = isUiVisible == visible
        isUiVisible = visible
        syncLiveAnchorObserverState()
        if (visible) {
            val live = controller ?: run {
                ensureConnected()
                return
            }
            val nowMs = SystemClock.elapsedRealtime()
            val effectivePlaying = resolveControllerEffectivePlaying(
                isPlaying = live.isPlaying,
                playWhenReady = live.playWhenReady,
                playbackState = live.playbackState,
                playbackSuppressionReason = live.playbackSuppressionReason,
                isFadingOut = PlaybackServiceGateway.isFadingOut(),
                hasPendingPauseGuard = (pendingPauseGuardUntilMs > 0L) && (nowMs < pendingPauseGuardUntilMs),
            )
            if (pendingTrackMediaId == null) {
                host.onPlayingChanged(effectivePlaying)
            }
            if (unchanged && (!effectivePlaying || (syncJob?.isActive == true))) return
            if (shouldSyncUiPositionFromController(live.currentMediaItem != null, live.playbackState)) {
                syncAnchorFromControllerIfReady(live)
            }
            if (effectivePlaying && !PlaybackServiceGateway.isFadingOut()) startAnchorSync() else stopAnchorSync()
        } else {
            if (unchanged) return
            controller?.let { live -> if (live.isPlaying) persistCurrentPositionToService(live) }
            stopAnchorSync()
        }
    }

    fun setNowPlayingExpanded(expanded: Boolean) {
        if (isNowPlayingExpanded == expanded) return
        isNowPlayingExpanded = expanded
        if (!expanded || !isUiVisible) return
        val live = controller ?: return
        if (!shouldSyncUiPositionFromController(live.currentMediaItem != null, live.playbackState)) return
        syncAnchorFromControllerIfReady(live)
        if (live.isPlaying && !PlaybackServiceGateway.isFadingOut()) startAnchorSync()
    }

    fun startAnchorSync() {
        if (!isUiVisible || (syncJob?.isActive == true)) return
        syncJob = host.scope.launch {
            while (isActive) {
                val live = controller
                if ((live == null) ||
                    !live.playWhenReady ||
                    (live.playbackState == Player.STATE_IDLE) ||
                    (live.playbackState == Player.STATE_ENDED) ||
                    ((live.playbackState == Player.STATE_READY) &&
                        !live.isPlaying &&
                        !PlaybackServiceGateway.isFadingOut())
                ) {
                    if ((live == null) ||
                        (!live.isPlaying && (!live.playWhenReady || (live.playbackState != Player.STATE_BUFFERING)))
                    ) {
                        host.onPlayingChanged(false)
                    }
                    break
                }
                if (live.isPlaying && !PlaybackServiceGateway.isFadingOut()) {
                    PerfTrace.section("PD:VM:AnchorSync") {
                        advanceAnchorSyncTick(live)
                    }
                }
                val nextDelayMs = when {
                    !live.isPlaying || PlaybackServiceGateway.isFadingOut() -> PROGRESS_MINI_POLL_INTERVAL_MS
                    (pendingTrackMediaId != null) ||
                        (pendingSeekDeadlineMs > 0L) ||
                        PlaybackServiceGateway.isHardwareOutputWarmingUp() -> PROGRESS_PENDING_POLL_INTERVAL_MS
                    isNowPlayingExpanded -> PROGRESS_POLL_INTERVAL_MS
                    else -> PROGRESS_MINI_POLL_INTERVAL_MS
                }
                delay(nextDelayMs.milliseconds)
            }
        }
    }

    fun stopAnchorSync() {
        syncJob?.cancel()
        syncJob = null
    }

    private fun syncLiveAnchorObserverState() {
        if (host.isCleared || !shouldObserveLiveAnchorUpdates(isUiVisible, pendingSeekDeadlineMs)) {
            liveAnchorObserverJob?.cancel()
            liveAnchorObserverJob = null
            return
        }
        if (liveAnchorObserverJob?.isActive == true) return
        liveAnchorObserverJob = host.scope.launch {
            PlaybackServiceGateway.liveClockAnchorFlow.collect { anchor ->
                if (!shouldObserveLiveAnchorUpdates(isUiVisible, pendingSeekDeadlineMs)) {
                    liveAnchorObserverJob = null
                    return@collect
                }
                if (anchor == null) return@collect
                val live = controller ?: return@collect
                if ((pendingTrackMediaId == null) &&
                    !live.isPlaying &&
                    !live.playWhenReady &&
                    !anchor.effectiveIsPlaying
                ) {
                    host.onPlayingChanged(false)
                    stopAnchorSync()
                }
                val shouldForward = shouldForwardAnchorUpdateToBridge(
                    hasPendingSeek = pendingSeekDeadlineMs > 0L,
                    previousMediaId = lastObservedAnchorMediaId,
                    previousIsPlaying = lastObservedAnchorIsPlaying,
                    previousDurationMs = lastObservedAnchorDurationMs,
                    isPreviousAnchorStale = lastObservedAnchorStale,
                    anchorMediaId = anchor.mediaId,
                    anchorIsPlaying = anchor.effectiveIsPlaying,
                    anchorDurationMs = anchor.durationMs,
                )
                if (shouldForward) {
                    syncAnchorFromControllerIfReady(live)
                }
            }
        }
    }

    // ═══ Connection & Player.Listener Callbacks ═══
    private fun onControllerFutureCompleted(future: ListenableFuture<MediaController>) {
        if (host.isCleared || (controllerFuture !== future)) return
        try {
            val resolved = future.get()
            if (host.isCleared || (controllerFuture !== future)) {
                resolved?.release()
                return
            }
            controller = resolved?.apply {
                val savedRepeat = host.prefs.getInt(PREF_REPEAT_MODE, Player.REPEAT_MODE_OFF)
                if (!isPlaying && (currentMediaItem == null)) repeatMode = savedRepeat

                val hasPendingStart = !pendingActions.isEmpty || host.hasPendingExternalSong()
                val effectivePlaying = isPlaying && !PlaybackServiceGateway.isFadingOut()
                if (!hasPendingStart) host.onPlayingChanged(effectivePlaying)
                host.onRepeatModeChanged(repeatMode)
                host.onShuffleFlagSynced(PlaybackServiceGateway.isPhysicalShuffleEnabled.value)
                if (effectivePlaying) startAnchorSync()

                addListener(createControllerListener(this))
            }
            syncLiveAnchorObserverState()
            dispatchPostConnectRestore(resolved)
        } catch (ignored: CancellationException) {
            if (controllerFuture === future) {
                controllerFuture = null
                pendingActions.clear()
            }
        } catch (e: Exception) {
            if (controllerFuture === future) {
                controllerFuture = null
                pendingActions.clear()
            }
            PDLog.e(PDLog.UI, "MEDIA_CTRL_INIT_ERR", "err=${e.message}", e)
        }
    }

    private fun dispatchPostConnectRestore(resolved: MediaController?) {
        val externalPending = host.consumePendingExternalSong()
        if (externalPending != null) {
            pendingActions.clear()
            host.onExternalSongPlayRequested(externalPending)
            return
        }
        if (resolved == null) {
            pendingActions.clear()
            return
        }
        if (pendingActions.isEmpty) {
            host.onPostConnectRestore(resolved)
            return
        }
        if (shouldPreserveSessionRestoreBeforeDrain(pendingActions.snapshotKeys())) {
            pendingActions.drainMatching(resolved) {
                classifyPendingControllerAction(it) == PendingControllerActionKind.STATE_SYNC
            }
            host.onPostConnectRestore(resolved)
            pendingActions.drainTo(resolved)
            return
        }
        pendingActions.drainTo(resolved)
    }

    private fun createControllerListener(live: MediaController): Player.Listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                clearPendingPauseGuard()
                clearPausedRestoreLock()
                return
            }
            clearPendingPauseGuard()
            if (!live.isPlaying || PlaybackServiceGateway.isFadingOut()) {
                host.onPlayingChanged(false)
                stopAnchorSync()
                if (shouldSyncUiPositionFromController(live.currentMediaItem != null, live.playbackState)) {
                    syncAnchorFromControllerIfReady(live)
                }
            }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            val nowMs = SystemClock.elapsedRealtime()
            val pauseGuarded = playing && (
                PlaybackServiceGateway.isFadingOut() ||
                    ((pendingPauseGuardUntilMs > 0L) && (nowMs < pendingPauseGuardUntilMs))
                )
            if (pauseGuarded) return
            if (playing) {
                clearPendingPauseGuard()
                clearPausedRestoreLock()
            } else {
                clearPendingPauseGuard()
                if (shouldKeepOptimisticPlayingDuringBuffering(
                        playing = false,
                        playWhenReady = live.playWhenReady,
                        playbackState = live.playbackState,
                        playbackSuppressionReason = live.playbackSuppressionReason,
                    )
                ) {
                    return
                }
            }
            host.onPlayingChanged(playing)
            if (playing) {
                resetPlaybackErrors()
                syncAnchorFromControllerIfReady(live)
                startAnchorSync()
            } else {
                stopAnchorSync()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_IDLE -> {
                    clearPendingTrack()
                    clearPendingSeek()
                    clearPendingPauseGuard()
                    wasAtNaturalEnd = false
                    host.onPlayingChanged(false)
                    stopAnchorSync()
                }
                Player.STATE_BUFFERING -> {
                    if (!live.isPlaying &&
                        !shouldKeepOptimisticPlayingDuringBuffering(
                            playing = false,
                            playWhenReady = live.playWhenReady,
                            playbackState = playbackState,
                            playbackSuppressionReason = live.playbackSuppressionReason,
                        )
                    ) {
                        clearPendingPauseGuard()
                        host.onPlayingChanged(false)
                        stopAnchorSync()
                    }
                }
                Player.STATE_READY -> handleReadyState(live)
                Player.STATE_ENDED -> handleEndedState(live)
                else -> Unit
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            if ((playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) && !live.isPlaying) {
                clearPendingPauseGuard()
                host.onPlayingChanged(false)
                stopAnchorSync()
            }
        }

        override fun onPlayerError(error: PlaybackException) = handlePlayerError(live, error)

        override fun onMediaItemTransition(item: MediaItem?, reason: Int) =
            handleMediaItemTransition(live, item, reason)

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = handlePositionDiscontinuity(live, oldPosition, newPosition, reason)

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (shouldAcceptExternalShuffleCallback(
                    currentUiShuffle = host.isShuffleValue,
                    incomingShuffle = shuffleModeEnabled,
                    pendingShuffle = host.pendingShuffleState,
                    isQueuePreparing = host.isQueuePreparing,
                    isControllerDesynced = host.isControllerQueueDesynced,
                    nowElapsedMs = SystemClock.elapsedRealtime(),
                    suppressionUntilElapsedMs = host.shuffleSyncSuppressionUntilElapsedMs,
                )
            ) {
                host.onExternalShuffleChanged(shuffleModeEnabled)
            }
        }

        override fun onRepeatModeChanged(newRepeatMode: Int) {
            if (host.isRepeatTogglePending &&
                (host.pendingRepeatMode != null) &&
                (newRepeatMode != host.pendingRepeatMode)
            ) {
                return
            }
            host.onRepeatModeChanged(newRepeatMode)
        }
    }

    private fun handleReadyState(live: MediaController) {
        resetPlaybackErrors()
        pendingTrackMediaId?.let { pendingKey ->
            val activeId = live.currentMediaItem?.mediaId
            if ((activeId != null) && matchesPendingMediaId(pendingKey, activeId)) clearPendingTrack()
        }
        val effectivePlaying = live.isPlaying &&
            !PlaybackServiceGateway.isFadingOut() &&
            (SystemClock.elapsedRealtime() >= pendingPauseGuardUntilMs)
        if (!effectivePlaying && (SystemClock.elapsedRealtime() >= pendingPauseGuardUntilMs)) {
            clearPendingPauseGuard()
        }
        if (effectivePlaying || !PlaybackServiceGateway.isFadingOut()) {
            host.onPlayingChanged(effectivePlaying)
            if (effectivePlaying) startAnchorSync() else stopAnchorSync()
        }
        syncAnchorFromControllerIfReady(live)
    }

    private fun handleEndedState(live: MediaController) {
        clearPausedRestoreLock()
        clearPendingPauseGuard()
        host.onPlayingChanged(false)
        val stoppedBySleepTimer = PlaybackServiceGateway.wasRecentlyStoppedBySleepTimer()
        wasAtNaturalEnd = (host.repeatModeValue == Player.REPEAT_MODE_OFF) && !stoppedBySleepTimer
        val finalDur = live.duration.takeIf { it > 0L } ?: host.currentDurationMs
        val finalPos = if (finalDur > 0L) finalDur else host.currentPositionMs
        host.onTrackEnded(finalPos, finalDur)
        if ((host.repeatModeValue == Player.REPEAT_MODE_OFF) &&
            (host.onQueueEndMode == OnQueueEndMode.NEXT_ALBUM_OR_FOLDER) &&
            !stoppedBySleepTimer
        ) {
            host.onQueueEndedAdvanceRequested()
        }
    }

    private fun handlePositionDiscontinuity(
        live: MediaController,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        val now = SystemClock.elapsedRealtime()
        val expectedSongId = host.currentSongValue?.id
        val actualPosMs = resolveAccuratePositionMs(live, expectedSongId = expectedSongId)
        val serviceAutoSeq = PlaybackServiceGateway.currentAutoTransitionDiscontinuitySeq()
        val isSingleTrackQueueLoop = (reason == Player.DISCONTINUITY_REASON_SEEK) &&
            (pendingSeekSeq <= 0L) &&
            (pendingTrackMediaId == null) &&
            wasAtNaturalEnd &&
            (host.onQueueEndMode == OnQueueEndMode.REPEAT_QUEUE) &&
            (newPosition.positionMs <= POST_TRANSITION_ZERO_TOLERANCE_MS) &&
            (actualPosMs <= SAME_TRACK_REPEAT_MAX_ACTUAL_POS_MS) &&
            live.playWhenReady
        if (isSingleTrackQueueLoop) {
            wasAtNaturalEnd = false
            lastRepeatRewindElapsedMs = now
            PlaybackServiceGateway.resetLivePositionClock()
            armPendingSeek(0L, POST_TRANSITION_ZERO_HOLD_MS, isRestore = false)
            host.onSameTrackRepeatRewind()
            return
        }
        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
            val hasPendingPlaylistSync = host.isQueuePreparing || host.isControllerQueueDesynced
            if (shouldAcceptAutoSameTrackRepeatRewind(
                    reason = reason,
                    oldMediaItemIndex = oldPosition.mediaItemIndex,
                    newMediaItemIndex = newPosition.mediaItemIndex,
                    oldPositionMs = oldPosition.positionMs,
                    newPositionMs = newPosition.positionMs,
                    nowElapsedMs = now,
                    lastHandledElapsedMs = lastRepeatRewindElapsedMs,
                    serviceAutoTransitionSeq = serviceAutoSeq,
                    lastHandledAutoTransitionSeq = lastHandledAutoTransitionSeq,
                    actualPositionMs = actualPosMs,
                    hasPendingPlaylistSync = hasPendingPlaylistSync,
                )
            ) {
                wasAtNaturalEnd = false
                lastRepeatRewindElapsedMs = now
                if (serviceAutoSeq > 0L) lastHandledAutoTransitionSeq = serviceAutoSeq
                PlaybackServiceGateway.resetLivePositionClock()
                armPendingSeek(0L, POST_TRANSITION_ZERO_HOLD_MS, isRestore = false)
                host.onSameTrackRepeatRewind()
            } else if ((serviceAutoSeq > 0L) && (actualPosMs > SAME_TRACK_REPEAT_MAX_ACTUAL_POS_MS)) {
                lastHandledAutoTransitionSeq = serviceAutoSeq
            }
            return
        }
        if ((reason == Player.DISCONTINUITY_REASON_SEEK) ||
            (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) ||
            (reason == Player.DISCONTINUITY_REASON_INTERNAL)
        ) {
            syncAnchorFromControllerIfReady(live)
        }
    }

    private fun handlePlayerError(live: MediaController, error: PlaybackException) {
        clearAllGuards()
        host.onPlayingChanged(false)
        stopAnchorSync()

        val failedTitle = host.currentSongValue?.title
            ?: live.currentMediaItem?.mediaMetadata?.title?.toString()
            ?: EXTERNAL_TRACK_FALLBACK_TITLE
        val maxSkips = minOf(MAX_CONSECUTIVE_AUTO_SKIPS, (live.mediaItemCount - 1).coerceAtLeast(0))
        val shouldAutoSkip = (consecutivePlaybackErrors < maxSkips) && live.hasNextMediaItem()
        PDLog.w(
            PDLog.UI,
            "VM_PLAYER_ERR",
            "code=${error.errorCodeName} title='$failedTitle' skips=$consecutivePlaybackErrors/$maxSkips autoSkip=$shouldAutoSkip",
        )
        host.onPlaybackError(failedTitle, shouldAutoSkip)
        if (shouldAutoSkip) {
            consecutivePlaybackErrors++
            runCatching {
                live.seekToNextMediaItem()
                live.prepare()
                live.play()
            }
        }
    }

    private fun handleMediaItemTransition(live: MediaController, item: MediaItem?, reason: Int) {
        val mediaItem = item ?: run {
            wasAtNaturalEnd = false
            stopAnchorSync()
            host.onQueueClearedByController()
            return
        }
        val mediaIdStr = mediaItem.mediaId
        val queue = host.currentQueueValue
        val currentIdx = live.currentMediaItemIndex
        val fallbackDur = live.duration.takeIf { it > 0L } ?: 0L
        val found = host.resolveSongFromMediaId(mediaIdStr, currentIdx)
            ?: reconstructSongFromMediaItem(mediaItem, fallbackDurationMs = fallbackDur)
            ?: return

        val current = host.currentSongValue
        val isSameInst = isSameSongInstance(found, current)
        val isSameSongId = (current != null) && (found.id == current.id)
        val restoreHoldActive = isPausedRestoreLockActiveFor(found.id, live) || (
            isRestoreSeekHold &&
                (pendingSeekDeadlineMs > 0L) &&
                (SystemClock.elapsedRealtime() < pendingSeekDeadlineMs)
            )
        val matchesIdx = (currentIdx in queue.indices) && isSameSongInstance(queue[currentIdx], found)
        val resolvedIdx = if (!host.isControllerQueueDesynced && matchesIdx) {
            currentIdx
        } else {
            queue.indexOfFirst { isSameSongInstance(it, found) }.takeIf { it >= 0 } ?: currentIdx.coerceAtLeast(0)
        }
        if (shouldPreservePositionOnRestoreTransition(
                reason = reason,
                isSameSongInstance = isSameInst,
                hasCurrentSong = current != null,
                isSameSongId = isSameSongId,
                isRestoreHoldActive = restoreHoldActive,
            )
        ) {
            applyRestoreTransition(live, found, queue, resolvedIdx, isSameInst, isSameSongId)
            return
        }

        val expectedKey = pendingTrackMediaId
        var wasOptimisticMatch = false
        if (expectedKey != null) {
            if (!shouldAcceptMediaTransition(
                    pendingMediaId = expectedKey,
                    incomingMediaId = mediaIdStr,
                    nowElapsedMs = SystemClock.elapsedRealtime(),
                    deadlineElapsedMs = pendingResetDeadlineMs,
                    suppressedStaleMediaIds = suppressedStaleMediaIds,
                )
            ) {
                return
            }
            wasOptimisticMatch = true
            clearPendingTrack()
        }

        clearPausedRestoreLock()
        val nowMs = SystemClock.elapsedRealtime()
        val isQueueEndAutoLoop = !wasOptimisticMatch &&
            wasAtNaturalEnd &&
            (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) &&
            (host.onQueueEndMode == OnQueueEndMode.REPEAT_QUEUE)
        wasAtNaturalEnd = false
        if ((reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) || isQueueEndAutoLoop) {
            lastRepeatRewindElapsedMs = nowMs
        }
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
            PlaybackServiceGateway.currentAutoTransitionDiscontinuitySeq()
                .takeIf { it > 0L }
                ?.let { lastHandledAutoTransitionSeq = it }
        }
        host.recordSongPlayed(found.id)
        if (!wasOptimisticMatch) {
            PlaybackServiceGateway.resetLivePositionClock()
            armPendingSeek(0L, POST_TRANSITION_ZERO_HOLD_MS, isRestore = false)
        }
        host.onTrackTransitioned(
            song = found,
            queueIndex = resolvedIdx,
            isLiked = host.favoriteSongIds.contains(found.id),
            wasOptimisticMatch = wasOptimisticMatch,
        )
        if (live.isPlaying && !PlaybackServiceGateway.isFadingOut()) startAnchorSync()
    }

    private fun applyRestoreTransition(
        live: MediaController,
        found: Song,
        queue: List<Song>,
        resolvedIdx: Int,
        isSameInst: Boolean,
        isSameSongId: Boolean,
    ) {
        val savedSongId = host.prefs.getLong(PREF_LAST_SONG_ID, -1L)
        val savedPosMs = host.prefs.getLong(PREF_LAST_POSITION_MS, 0L).coerceAtLeast(0L)
        val resolvedDur = found.duration.takeIf { it > 0L }
            ?: live.duration.takeIf { it > 0L }
            ?: host.currentDurationMs.takeIf { it > 0L }
            ?: 0L
        val controllerPos = resolveAccuratePositionMs(live, expectedSongId = found.id)
        val isPausedLocked = isPausedRestoreLockActiveFor(found.id, live)
        val hasExplicitPendingHold = isRestoreSeekHold || (pendingSeekSeq > 0L) || (pendingSeekTargetMs > 0L)
        val holdActive = !isPausedLocked &&
            hasExplicitPendingHold &&
            (pendingSeekDeadlineMs > 0L) &&
            !shouldReleasePendingSeek(
                seekSeq = pendingSeekSeq,
                playbackState = live.playbackState,
                nowElapsedMs = SystemClock.elapsedRealtime(),
                deadlineElapsedMs = pendingSeekDeadlineMs,
                isRestore = isRestoreSeekHold,
                candidatePosMs = controllerPos,
                targetMs = pendingSeekTargetMs,
                isSeekConfirmed = PlaybackServiceGateway.isUserSeekConfirmed(pendingSeekSeq),
            )
        val preservedPos = when {
            isPausedLocked -> pausedRestoreLockPositionMs
            holdActive && (pendingSeekTargetMs >= 0L) -> pendingSeekTargetMs
            else -> resolvePreservedTransitionPositionMs(
                controllerPosMs = controllerPos,
                currentPosMs = if (isSameInst || isSameSongId) host.currentPositionMs else 0L,
                savedPosMs = if (found.id == savedSongId) savedPosMs else 0L,
            )
        }
        val alignedSong = queue.getOrNull(resolvedIdx) ?: found
        val updatePos = if ((resolvedDur > 0L) && ((preservedPos > 0L) || !isSameInst)) {
            preservedPos.coerceIn(0L, resolvedDur)
        } else {
            null
        }
        host.onRestoreTransitionApplied(
            song = alignedSong,
            queueIndex = resolvedIdx,
            positionMs = updatePos,
            durationMs = if (updatePos != null) resolvedDur else null,
        )
        if (live.isPlaying && !PlaybackServiceGateway.isFadingOut()) startAnchorSync()
    }

    private fun syncAnchorFromControllerIfReady(live: MediaController) {
        if (pendingTrackMediaId != null) return
        if (isPausedRestoreLockActiveFor(host.currentSongValue?.id, live)) return
        val expectedSongId = host.currentSongValue?.id
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val peekedAnchor = PlaybackServiceGateway.peekLiveClockAnchor()
        val freshAnchor = peekedAnchor?.takeIf {
            ((expectedSongId == null) || (it.songId == expectedSongId)) &&
                isFreshLiveClockAnchor(it.capturedRealtimeNanos, nowNanos, LIVE_ANCHOR_MAX_AGE_NS)
        }
        if (freshAnchor == null) {
            val ctrlSongId = live.currentMediaItem?.mediaId?.substringBefore('#')?.toLongOrNull()
            if (shouldSkipAnchorSyncForMismatchedTrack(expectedSongId, ctrlSongId)) return
            lastObservedAnchorStale = true
            PlaybackServiceGateway.requestLivePositionAnchorRefreshIfStale()
        } else {
            lastObservedAnchorMediaId = freshAnchor.mediaId
            lastObservedAnchorIsPlaying = freshAnchor.effectiveIsPlaying
            lastObservedAnchorDurationMs = freshAnchor.durationMs
            lastObservedAnchorStale = false
            if (freshAnchor.effectiveIsPlaying &&
                !isFreshLiveClockAnchor(freshAnchor.capturedRealtimeNanos, nowNanos, LIVE_ANCHOR_REFRESH_AGE_NS)
            ) {
                PlaybackServiceGateway.requestLivePositionAnchorRefreshIfStale()
            }
        }
        val rawPos = freshAnchor?.positionMs ?: resolveAccuratePositionMs(live, expectedSongId = expectedSongId)
        if (pendingSeekDeadlineMs > 0L) {
            val release = shouldReleasePendingSeek(
                seekSeq = pendingSeekSeq,
                playbackState = live.playbackState,
                nowElapsedMs = SystemClock.elapsedRealtime(),
                deadlineElapsedMs = pendingSeekDeadlineMs,
                isRestore = isRestoreSeekHold,
                candidatePosMs = rawPos,
                targetMs = pendingSeekTargetMs,
                isSeekConfirmed = PlaybackServiceGateway.isUserSeekConfirmed(pendingSeekSeq),
            )
            if (!release) return
            clearPendingSeek()
        }
        if (!shouldAcceptControllerPositionUpdate(rawPos, live.playbackState, host.currentPositionMs)) return
        val dur = live.duration.takeIf { (it != C.TIME_UNSET) && (it > 0L) }
            ?: host.currentDurationMs.coerceAtLeast(1L)
        val clamped = rawPos.coerceIn(0L, dur)
        host.onPositionSynced(positionMs = clamped, durationMs = dur)
    }

    private fun advanceAnchorSyncTick(live: MediaController) {
        val pendingKey = pendingTrackMediaId
        if (pendingKey != null) {
            val activeItem = live.currentMediaItem
            val activeId = activeItem?.mediaId
            val matches = (activeId != null) && matchesPendingMediaId(pendingKey, activeId)
            val nowMs = SystemClock.elapsedRealtime()
            val posNow = resolveAccuratePositionMs(live)
            if (shouldExpirePendingTrack(matches, nowMs, pendingResetDeadlineMs)) {
                clearPendingTrack()
                if (activeItem != null) {
                    val hostMediaId = host.currentSongValue?.let {
                        if (it.instanceId > 0L) "${it.id}#${it.instanceId}" else it.id.toString()
                    }
                    if ((hostMediaId == null) || !matchesPendingMediaId(hostMediaId, activeItem.mediaId)) {
                        handleMediaItemTransition(live, activeItem, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
                    }
                }
            } else if (!matches || ((nowMs < pendingResetDeadlineMs) && (posNow > STALE_POSITION_THRESHOLD_MS))) {
                return
            } else {
                clearPendingTrack()
            }
        }
        syncAnchorFromControllerIfReady(live)
    }
}
