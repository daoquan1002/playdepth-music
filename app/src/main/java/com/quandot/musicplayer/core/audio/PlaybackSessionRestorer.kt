/** PlaybackSessionRestorer — Unified single-path cold-start and live-session restoration engine. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.database.MusicRepository

import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot
import com.quandot.musicplayer.core.model.SessionRestoreMode
import com.quandot.musicplayer.core.model.Song

// ═══ Models ═══
private data class PersistedQueueSources(
    val dbQueueIds: List<Long> = emptyList(),
    val dbOrigIds: List<Long> = emptyList(),
    val legacyQueueStr: String? = null,
    val legacyOrigStr: String? = null,
)

private data class RestoredPlaybackSnapshot(
    val modeLiveSession: Boolean,
    val queue: List<Song>,
    val originalQueue: List<Song>,
    val activeSong: Song?,
    val startIndex: Int,
    val safePos: Long,
    val origMediaItems: List<MediaItem>,
    val hasExplicitOriginalQueue: Boolean,
)

// ═══ Unified Session Restorer ═══
internal class PlaybackSessionRestorer(
    private val app: Application,
    private val scope: CoroutineScope,
    private val prefs: SharedPreferences,
    private val repository: MusicRepository,
    private val exceptionHandler: CoroutineExceptionHandler,
    private val bridge: PlaybackServiceBridge,
    private val queueCoordinator: PlaybackQueueCoordinator,
    private val optionsFlow: MutableStateFlow<PlaybackOptionsSnapshot>,
    private val currentSongFlow: MutableStateFlow<Song?>,
    private val isPlayingFlow: MutableStateFlow<Boolean>,
    private val repeatModeFlow: MutableStateFlow<Int>,
    private val isShuffleFlow: MutableStateFlow<Boolean>,
    private val openNowPlayingRequestFlow: MutableStateFlow<Boolean>,
    private val allSongsProvider: () -> List<Song>,
    private val songsByIdProvider: () -> Map<Long, Song>,
    private val getMediaController: () -> MediaController?,
    private val hasPendingExternalSong: () -> Boolean,
    private val getCurrentPositionMs: () -> Long,
    private val onSyncRestoredProgress: (posMs: Long, durationMs: Long) -> Unit,
) {
    private var restoreJob: Job? = null

    @Volatile
    var isFastPrimedSingleTrack: Boolean = false

    @Volatile
    var hasCompletedSessionRestore: Boolean = false

    // ═══ Public API ═══
    fun hydrateOnInit() {
        if (optionsFlow.value.sessionRestoreMode == SessionRestoreMode.OFF) return
        val savedSongId = prefs.getLong(PREF_LAST_SONG_ID, -1L)
        if (savedSongId == -1L) return
        val savedPosMs = prefs.getLong(PREF_LAST_POSITION_MS, 0L).coerceAtLeast(0L)
        val savedDurMs = prefs.getLong(PREF_LAST_DURATION_MS, 0L).coerceAtLeast(0L)

        restoreJob?.cancel()
        restoreJob = scope.launch(exceptionHandler) {
            val song = withContext(Dispatchers.IO) {
                MusicDbHelper.getInstance(app).getSongById(savedSongId)
            } ?: return@launch
            ensureActive()
            if (hasPendingExternalSong() || (currentSongFlow.value != null)) return@launch
            if (getMediaController()?.currentMediaItem != null) return@launch

            val hydrated = queueCoordinator.assignInstanceId(song)
            val dur = hydrated.duration.takeIf { it > 0L } ?: savedDurMs
            val safePos = resolveRestoredPositionMs(savedPosMs, dur)
            val willAutoPlay = shouldAutoPlayOnRestore()
            val lockedPos = if (!willAutoPlay && (safePos > 0L)) safePos else null
            if (lockedPos != null) {
                bridge.armPausedRestoreLock(hydrated.id, lockedPos)
            }
            currentSongFlow.value = hydrated
            onSyncRestoredProgress(safePos, dur)
            primeFastRestoredSongIfReady(hydrated, safePos)
        }
    }

    fun primeFastRestoredSongIfReady(song: Song, startPosMs: Long) {
        val c = getMediaController() ?: return
        if (c.currentMediaItem != null) return
        if (hasPendingExternalSong() || (bridge.pendingTrackMediaId != null)) return
        if (optionsFlow.value.sessionRestoreMode == SessionRestoreMode.OFF) return
        if (currentSongFlow.value?.id != song.id) return

        val safePos = resolveRestoredPositionMs(startPosMs, song.duration)
        if (safePos > 0L) bridge.armPendingSeek(safePos, RESTORE_SEEK_HOLD_MS, isRestore = true)
        val shouldAutoPlay = shouldAutoPlayOnRestore()
        if (shouldAutoPlay) {
            bridge.clearPausedRestoreLock()
        } else if (safePos > 0L) {
            bridge.armPausedRestoreLock(song.id, safePos)
        }
        isFastPrimedSingleTrack = true
        queueCoordinator.controllerQueueDesynced = true
        PDLog.d(PDLog.UI, "RESTORE_FAST_PRIME") {
            "songId=${song.id} targetPos=$safePos dur=${song.duration} autoPlay=$shouldAutoPlay"
        }
        c.setMediaItems(listOf(buildPlaybackMediaItem(song)), 0, safePos)
        c.repeatMode = repeatModeFlow.value
        c.prepare()
        if (shouldAutoPlay) {
            bridge.clearPendingPauseGuard()
            c.play()
            isPlayingFlow.value = true
            onSyncRestoredProgress(safePos, song.duration)
            bridge.startAnchorSync()
        }
    }

    fun restoreIfPossible(songsById: Map<Long, Song> = songsByIdProvider()) {
        if (hasPendingExternalSong()) return
        val songs = allSongsProvider()
        val controller = getMediaController()
        val existingQueue = queueCoordinator.currentQueue.value
        val existingOrig = queueCoordinator.originalQueueSnapshot
        val activeMediaItem = controller?.currentMediaItem
        val hasActiveMediaItem = activeMediaItem != null
        val isSingleFastPrimed = isFastPrimedSingleTrack &&
            (controller != null) &&
            (controller.mediaItemCount == 1) &&
            hasActiveMediaItem
        val useLiveSessionMode = hasActiveMediaItem && !isSingleFastPrimed
        val fastPrimedSong = if (!useLiveSessionMode) currentSongFlow.value else null

        if (!useLiveSessionMode && (optionsFlow.value.sessionRestoreMode == SessionRestoreMode.OFF)) {
            if (isFastPrimedSingleTrack) {
                isFastPrimedSingleTrack = false
                queueCoordinator.controllerQueueDesynced = false
            }
            return
        }
        if (!shouldRestorePlaybackState(songs.isEmpty(), useLiveSessionMode)) return

        val liveMediaItems: List<MediaItem> = if (useLiveSessionMode && (controller.mediaItemCount > 0)) {
            List(controller.mediaItemCount) { idx -> controller.getMediaItemAt(idx) }
        } else {
            emptyList()
        }
        val activeMediaIdStr = activeMediaItem?.mediaId
        val activeMediaIdx = if (useLiveSessionMode) controller.currentMediaItemIndex else 0
        val activeDurationMs = if (useLiveSessionMode) controller.duration.takeIf { it > 0L } ?: 0L else 0L
        val savedSongId = prefs.getLong(PREF_LAST_SONG_ID, -1L)
        val savedPos = prefs.getLong(PREF_LAST_POSITION_MS, 0L)
        val serviceShuffleSnapshot = PlaybackServiceGateway.isPhysicalShuffleEnabled.value

        restoreJob?.cancel()
        restoreJob = scope.launch(exceptionHandler) {
            val sources = withContext(Dispatchers.IO) {
                if (existingQueue.isNotEmpty() && existingOrig.isNotEmpty()) {
                    PersistedQueueSources()
                } else {
                    val (dbQ, dbO) = repository.loadPlaybackQueues()
                    val legQ = if (dbQ.isEmpty()) prefs.getString(PREF_SAVED_QUEUE_IDS, null) else null
                    val legO = if (dbO.isEmpty()) prefs.getString(PREF_SAVED_ORIGINAL_QUEUE_IDS, null) else null
                    PersistedQueueSources(dbQ, dbO, legQ, legO)
                }
            }
            val computed = withContext(Dispatchers.Default) {
                computeRestoredSnapshot(
                    songs = songs,
                    songsById = songsById,
                    existingQueueSnapshot = existingQueue,
                    existingOrigSnapshot = existingOrig,
                    sources = sources,
                    useLiveSessionMode = useLiveSessionMode,
                    liveMediaItems = liveMediaItems,
                    activeMediaItem = activeMediaItem,
                    activeMediaIdStr = activeMediaIdStr,
                    activeMediaIdx = activeMediaIdx,
                    activeDurationMs = activeDurationMs,
                    savedSongId = savedSongId,
                    savedPos = savedPos,
                    serviceShuffleSnapshot = serviceShuffleSnapshot,
                    fastPrimedSongSnapshot = fastPrimedSong,
                )
            }
            ensureActive()
            if (hasPendingExternalSong()) return@launch
            applyRestoredSnapshot(computed, activeMediaIdStr, activeMediaIdx, savedSongId, savedPos)
        }
    }

    fun cancelJobs() {
        restoreJob?.cancel()
        restoreJob = null
        isFastPrimedSingleTrack = false
    }

    // ═══ Private Restore Resolution ═══
    private fun shouldAutoPlayOnRestore(): Boolean =
        (optionsFlow.value.sessionRestoreMode == SessionRestoreMode.RESTORE_AND_PLAY) &&
            !(UsbDacManager.state.value.directEnabled && UsbDacManager.isAwaitingPermission())

    private fun computeRestoredSnapshot(
        songs: List<Song>,
        songsById: Map<Long, Song>,
        existingQueueSnapshot: List<Song>,
        existingOrigSnapshot: List<Song>,
        sources: PersistedQueueSources,
        useLiveSessionMode: Boolean,
        liveMediaItems: List<MediaItem>,
        activeMediaItem: MediaItem?,
        activeMediaIdStr: String?,
        activeMediaIdx: Int,
        activeDurationMs: Long,
        savedSongId: Long,
        savedPos: Long,
        serviceShuffleSnapshot: Boolean,
        fastPrimedSongSnapshot: Song?,
    ): RestoredPlaybackSnapshot {
        val songMap = songsById.ifEmpty { songs.associateBy { it.id } }

        var resolvedQueue = existingQueueSnapshot
        if (resolvedQueue.isEmpty() && songs.isNotEmpty()) {
            resolvedQueue = when {
                sources.dbQueueIds.isNotEmpty() -> {
                    queueCoordinator.assignInstanceIds(sources.dbQueueIds.mapNotNull(songMap::get).ifEmpty { songs })
                }
                sources.legacyQueueStr != null -> {
                    val ids = sources.legacyQueueStr.split(",").mapNotNull { it.trim().toLongOrNull() }
                    queueCoordinator.assignInstanceIds(ids.mapNotNull(songMap::get).ifEmpty { songs })
                }
                else -> queueCoordinator.assignInstanceIds(songs)
            }
        }

        var hasExplicitOrig = existingOrigSnapshot.isNotEmpty()
        var resolvedOrig = existingOrigSnapshot
        if (resolvedOrig.isEmpty() && resolvedQueue.isNotEmpty()) {
            val origIds = when {
                sources.dbOrigIds.isNotEmpty() -> sources.dbOrigIds
                sources.legacyOrigStr != null -> sources.legacyOrigStr.split(",").mapNotNull { it.trim().toLongOrNull() }
                else -> emptyList()
            }
            if (origIds.isNotEmpty()) {
                val restoredOrig = origIds.mapNotNull(songMap::get)
                if (restoredOrig.isNotEmpty()) {
                    resolvedOrig = queueCoordinator.alignInstanceIdsWithQueue(restoredOrig, resolvedQueue)
                    hasExplicitOrig = true
                }
            }
            if (resolvedOrig.isEmpty()) resolvedOrig = resolvedQueue
        }

        if (useLiveSessionMode) {
            val liveResolution = resolveLiveSessionQueues(
                liveSnapshots = liveMediaItems.map(::snapshotMediaItem),
                activeSnapshot = activeMediaItem?.let(::snapshotMediaItem),
                activeMediaIdx = activeMediaIdx,
                activeDurationMs = activeDurationMs,
                songMap = songMap,
                fallbackSongs = songs,
                existingOrigQueue = if (hasExplicitOrig) resolvedOrig else emptyList(),
                isServiceShuffled = serviceShuffleSnapshot,
                allocateInstanceId = queueCoordinator::allocateInstanceId,
            )
            val finalQueue = liveResolution.queue.ifEmpty { resolvedQueue }
            val finalOrig = liveResolution.originalQueue.ifEmpty { finalQueue }
            val activeSong = liveResolution.activeSong ?: queueCoordinator.resolveSongFromMediaId(
                mediaId = activeMediaIdStr,
                index = activeMediaIdx,
                fallbackSongs = songs,
                requireIndexSongIdMatch = true,
            )
            val origMediaItems = if (serviceShuffleSnapshot && hasExplicitOrig && finalOrig.isNotEmpty()) {
                finalOrig.map(::buildPlaybackMediaItem)
            } else {
                emptyList()
            }
            return RestoredPlaybackSnapshot(
                modeLiveSession = true,
                queue = finalQueue,
                originalQueue = finalOrig,
                activeSong = activeSong,
                startIndex = activeMediaIdx,
                safePos = 0L,
                origMediaItems = origMediaItems,
                hasExplicitOriginalQueue = hasExplicitOrig,
            )
        }

        val initialSong = if (savedSongId != -1L) resolvedQueue.find { it.id == savedSongId } ?: songMap[savedSongId] else null
        if (initialSong == null) {
            return RestoredPlaybackSnapshot(
                modeLiveSession = false,
                queue = resolvedQueue,
                originalQueue = resolvedOrig,
                activeSong = null,
                startIndex = 0,
                safePos = 0L,
                origMediaItems = emptyList(),
                hasExplicitOriginalQueue = hasExplicitOrig,
            )
        }

        val startIndex = resolvedQueue.indexOfFirst { it.id == initialSong.id }.coerceAtLeast(0)
        val preservedInst = fastPrimedSongSnapshot?.takeIf { (it.id == initialSong.id) && (it.instanceId > 0L) }?.instanceId
        val alignedQueue = if ((preservedInst != null) && (startIndex in resolvedQueue.indices)) {
            resolvedQueue.toMutableList().also { it[startIndex] = it[startIndex].copy(instanceId = preservedInst) }
        } else {
            resolvedQueue
        }
        val alignedOrig = if (preservedInst != null) {
            queueCoordinator.alignInstanceIdsWithQueue(resolvedOrig, alignedQueue)
        } else {
            resolvedOrig
        }
        val alignedInitial = alignedQueue.getOrNull(startIndex) ?: initialSong
        val safePos = if (alignedInitial.id == savedSongId) resolveRestoredPositionMs(savedPos, alignedInitial.duration) else 0L
        return RestoredPlaybackSnapshot(
            modeLiveSession = false,
            queue = alignedQueue,
            originalQueue = alignedOrig,
            activeSong = alignedInitial,
            startIndex = startIndex,
            safePos = safePos,
            origMediaItems = emptyList(),
            hasExplicitOriginalQueue = hasExplicitOrig,
        )
    }

    private fun applyRestoredSnapshot(
        computed: RestoredPlaybackSnapshot,
        activeMediaIdStr: String?,
        activeMediaIdx: Int,
        savedSongId: Long,
        savedPos: Long,
    ) {
        if (computed.modeLiveSession) {
            val c = getMediaController() ?: return
            val liveItem = c.currentMediaItem ?: return
            if ((activeMediaIdStr != null) && (liveItem.mediaId != activeMediaIdStr)) {
                restoreIfPossible()
                return
            }
            hasCompletedSessionRestore = true
            isFastPrimedSingleTrack = false
            queueCoordinator.controllerQueueDesynced = false
            queueCoordinator.invalidateSourceCache()
            val activeSong = computed.activeSong
            val resolvedIdx = if (activeSong != null) {
                val liveSongId = activeMediaIdStr?.substringBefore('#')?.toLongOrNull() ?: activeSong.id
                if ((activeMediaIdx in computed.queue.indices) && (computed.queue[activeMediaIdx].id == liveSongId)) {
                    activeMediaIdx
                } else {
                    queueCoordinator.findMatchingSongIndex(computed.queue, activeSong).coerceAtLeast(0)
                }
            } else {
                0
            }
            queueCoordinator.setQueueSnapshots(computed.queue, computed.originalQueue, resolvedIdx)
            if (PlaybackServiceGateway.isPhysicalShuffleEnabled.value &&
                computed.hasExplicitOriginalQueue &&
                computed.origMediaItems.isNotEmpty()
            ) {
                PlaybackServiceGateway.setPhysicalShuffleState(true, computed.origMediaItems)
            }
            if (activeSong != null) currentSongFlow.value = activeSong
            val effectivePlaying = c.isPlaying && !PlaybackServiceGateway.isFadingOut()
            isPlayingFlow.value = effectivePlaying
            val dur = c.duration.takeIf { (it != C.TIME_UNSET) && (it > 0L) }
                ?: activeSong?.duration?.takeIf { it > 0L }
                ?: 0L
            val controllerPos = bridge.resolveAccuratePositionMs(c, expectedSongId = activeSong?.id)
            val lockedRestorePos = if (bridge.isPausedRestoreLockActiveFor(activeSong?.id, c)) {
                bridge.pausedRestoreLockPositionMs
            } else {
                -1L
            }
            val pos = if (lockedRestorePos > 0L) {
                resolveRestoredPositionMs(lockedRestorePos, dur)
            } else {
                resolveLiveSessionInitialPositionMs(
                    controllerPosMs = controllerPos,
                    playbackState = c.playbackState,
                    savedSongId = savedSongId,
                    activeSongId = activeSong?.id,
                    savedPosMs = savedPos,
                    durationMs = dur,
                )
            }
            if (activeSong != null) {
                if (!c.isPlaying && !c.playWhenReady && (pos > 0L)) {
                    bridge.armPausedRestoreLock(activeSong.id, pos)
                }
                onSyncRestoredProgress(pos, dur)
            }
            repeatModeFlow.value = c.repeatMode
            isShuffleFlow.value = PlaybackServiceGateway.isPhysicalShuffleEnabled.value
            if (effectivePlaying) bridge.startAnchorSync()
            return
        }

        if (queueCoordinator.currentQueue.value.isEmpty() && computed.queue.isNotEmpty()) {
            queueCoordinator.setQueueSnapshots(
                computed.queue,
                if (queueCoordinator.originalQueueSnapshot.isEmpty()) computed.originalQueue else queueCoordinator.originalQueueSnapshot,
            )
        }
        val initialSong = computed.activeSong
        if (initialSong == null) {
            if (isFastPrimedSingleTrack) {
                isFastPrimedSingleTrack = false
                queueCoordinator.controllerQueueDesynced = false
            }
            if ((getMediaController() != null) && (currentSongFlow.value == null) && openNowPlayingRequestFlow.value) {
                openNowPlayingRequestFlow.value = false
            }
            return
        }

        val activeSongBeforeRestore = currentSongFlow.value
        val shouldHydrateUi = activeSongBeforeRestore == null
        val matchesRestoredSong = shouldHydrateRestoredController(
            activeSongId = activeSongBeforeRestore?.id,
            restoredSongId = initialSong.id,
            hasPendingTrack = bridge.pendingTrackMediaId != null,
        )
        if (!shouldHydrateUi && !matchesRestoredSong) return

        val willAutoPlay = shouldAutoPlayOnRestore()
        val currentPos = getCurrentPositionMs()
        val targetPosMs = if (shouldHydrateUi) {
            queueCoordinator.setCurrentQueueIndex(computed.startIndex)
            currentSongFlow.value = initialSong
            if (!willAutoPlay && (computed.safePos > 0L)) {
                bridge.armPausedRestoreLock(initialSong.id, computed.safePos)
            }
            onSyncRestoredProgress(computed.safePos, initialSong.duration)
            computed.safePos
        } else {
            val resolvedTarget = resolveRestoredPositionMs(
                savedPosMs = if (currentPos > 0L) currentPos else computed.safePos,
                durationMs = initialSong.duration,
            )
            if (!willAutoPlay && (resolvedTarget > 0L) && !isPlayingFlow.value) {
                bridge.armPausedRestoreLock(initialSong.id, resolvedTarget)
            }
            if ((resolvedTarget > 0L) && (currentPos <= 0L)) {
                onSyncRestoredProgress(resolvedTarget, initialSong.duration)
            }
            resolvedTarget
        }

        val c = getMediaController() ?: return
        val isFastPrimedNow = isFastPrimedSingleTrack && (c.mediaItemCount == 1)
        if (computed.queue.isEmpty()) return

        if (isFastPrimedNow) {
            hasCompletedSessionRestore = true
            queueCoordinator.setQueueSnapshots(computed.queue, computed.originalQueue, computed.startIndex)
            currentSongFlow.value = initialSong
            queueCoordinator.launchStagedQueue(
                songs = computed.queue,
                startIndex = computed.startIndex,
                startPosMs = 0L,
                targetRepeatMode = repeatModeFlow.value,
                autoPlay = false,
                shuffleEnabled = isShuffleFlow.value,
                originalSongs = computed.originalQueue,
                expandAroundCurrent = true,
            )
        } else if (c.currentMediaItem == null) {
            hasCompletedSessionRestore = true
            queueCoordinator.setQueueSnapshots(computed.queue, computed.originalQueue, computed.startIndex)
            queueCoordinator.launchStagedQueue(
                songs = computed.queue,
                startIndex = computed.startIndex,
                startPosMs = targetPosMs,
                targetRepeatMode = repeatModeFlow.value,
                autoPlay = willAutoPlay,
                shuffleEnabled = isShuffleFlow.value,
                originalSongs = if (isShuffleFlow.value) computed.originalQueue else emptyList(),
                armRestoreHold = targetPosMs > 0L,
            )
        }
    }
}
