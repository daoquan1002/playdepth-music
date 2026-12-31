/** PlaybackQueueCoordinator — Unified queue building, windowed Media3 loading, physical shuffle, and DB persistence. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.MusicApplication
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.common.calculateReorderedCurrentIndex
import com.quandot.musicplayer.core.common.formatUniqueMediaId
import com.quandot.musicplayer.core.common.isSameSongInstance
import com.quandot.musicplayer.core.common.parseUniqueMediaId
import com.quandot.musicplayer.core.database.MusicRepository

import com.quandot.musicplayer.core.model.Song

// ═══ Queue Coordinator ═══
internal class PlaybackQueueCoordinator(
    private val app: Application,
    private val scope: CoroutineScope,
    private val prefs: SharedPreferences,
    private val repository: MusicRepository,
    private val exceptionHandler: CoroutineExceptionHandler,
    private val bridge: PlaybackServiceBridge,
    private val isNowPlayingTransitioning: StateFlow<Boolean>,
    private val isPlayingFlow: MutableStateFlow<Boolean>,
    private val isShuffleFlow: MutableStateFlow<Boolean>,
    private val repeatModeFlow: MutableStateFlow<Int>,
    private val currentSongFlow: MutableStateFlow<Song?>,
    private val allSongsProvider: () -> List<Song>,
    private val songsByIdProvider: () -> Map<Long, Song>,
    private val getMediaController: () -> MediaController?,
    private val cancelRestoreJobs: () -> Unit,
    private val cancelSeekJob: () -> Unit,
    private val clearFastPrimeFlag: () -> Unit,
    private val onOptimisticTrackReset: (Song, Song?) -> Unit,
    private val onQueueClearedUiReset: () -> Unit,
) {
    private val _currentQueue = MutableStateFlow<List<Song>>(emptyList())
    val currentQueue: StateFlow<List<Song>> = _currentQueue.asStateFlow()

    private val _originalQueue = MutableStateFlow<List<Song>>(emptyList())
    val originalQueueSnapshot: List<Song>
        get() = _originalQueue.value

    private val _currentQueueIndex = MutableStateFlow(0)
    val currentQueueIndex: StateFlow<Int> = _currentQueueIndex.asStateFlow()

    private val _queueSource = MutableStateFlow(DEFAULT_QUEUE_SOURCE)
    val queueSource: StateFlow<String> = _queueSource.asStateFlow()

    private val _isQueueShuffling = MutableStateFlow(false)
    val isQueueShuffling: StateFlow<Boolean> = _isQueueShuffling.asStateFlow()

    private val _queueShuffleVersion = MutableStateFlow(0L)
    val queueShuffleVersion: StateFlow<Long> = _queueShuffleVersion.asStateFlow()

    private val nextInstanceId = AtomicLong(1L)
    private val queueSaveGeneration = AtomicLong(0L)
    private val queuePrepareGeneration = AtomicLong(0L)
    private val queueSyncEpoch = AtomicLong(0L)
    private val queueSaveMutex = Mutex()

    private var saveQueueJob: Job? = null
    private var queuePrepareJob: Job? = null
    private var lastQueueSourceListRef: WeakReference<List<Song>>? = null
    private var lastQueueContentFingerprint: Long = 0L

    @Volatile
    var controllerQueueDesynced: Boolean = false

    @Volatile
    var localQueueMutationPending: Boolean = false

    @Volatile
    var pendingShuffleState: Boolean? = null

    @Volatile
    var shuffleSyncSuppressionUntilMs: Long = 0L

    @Volatile
    private var hasPendingQueueSave: Boolean = false

    val isQueuePreparing: Boolean
        get() = queuePrepareJob?.isActive == true

    // ═══ State Sync & Helpers ═══
    fun restoreInitialPrefs() {
        _queueSource.value = prefs.getString(PREF_QUEUE_SOURCE, DEFAULT_QUEUE_SOURCE) ?: DEFAULT_QUEUE_SOURCE
    }

    fun setQueueSource(sourceName: String) {
        _queueSource.value = sourceName
    }

    fun setQueueSnapshots(queue: List<Song>, original: List<Song>, index: Int? = null) {
        _currentQueue.value = queue
        _originalQueue.value = original
        if (index != null) _currentQueueIndex.value = index
    }

    fun setCurrentQueueIndex(index: Int) {
        _currentQueueIndex.value = index
    }

    fun incrementShuffleVersion() {
        _queueShuffleVersion.update { it + 1L }
    }

    fun invalidateSourceCache() {
        lastQueueSourceListRef = null
        lastQueueContentFingerprint = 0L
    }

    fun cacheSourceRef(sourceList: List<Song>, fingerprint: Long) {
        lastQueueSourceListRef = WeakReference(sourceList)
        lastQueueContentFingerprint = fingerprint
    }

    fun canReuseQueueOnPlay(
        song: Song,
        sourceList: List<Song>,
        sourceName: String,
        controller: MediaController,
        isShuffleEnabled: Boolean,
    ): Int {
        val hadPendingPrep = isQueuePreparing || controllerQueueDesynced
        val existingQueue = _currentQueue.value
        val sameSourceRef = (lastQueueSourceListRef?.get() === sourceList) || (sourceList === existingQueue)
        val canPotentiallyReuse = !hadPendingPrep &&
            existingQueue.isNotEmpty() &&
            (_queueSource.value == sourceName) &&
            (controller.mediaItemCount == existingQueue.size) &&
            (sourceList.size == existingQueue.size)
        if (!canPotentiallyReuse) return -1
        val computedFp = if (!sameSourceRef && (lastQueueContentFingerprint != 0L)) {
            computeQueueContentFingerprint(sourceList)
        } else {
            0L
        }
        val matchesSource = sameSourceRef ||
            ((computedFp != 0L) && (lastQueueContentFingerprint == computedFp)) ||
            ((sourceList.size <= 64) && sourceList.indices.all { sourceList[it].id == existingQueue[it].id })
        val isSameQueue = shouldReuseExistingQueueOnPlaySong(
            baseSameQueue = matchesSource,
            isShuffleEnabled = isShuffleEnabled,
            isSameSourceInstanceAsQueue = sourceList === existingQueue,
        )
        if (!isSameQueue) return -1
        return resolvePlayTargetIndexInQueue(
            song = song,
            sourceList = sourceList,
            existingQueue = existingQueue,
            isShuffleEnabled = isShuffleEnabled,
            idOf = Song::id,
            instanceIdOf = Song::instanceId,
        )
    }

    fun cancelTransientPrep() {
        queuePrepareGeneration.incrementAndGet()
        queuePrepareJob?.cancel()
        queuePrepareJob = null
        pendingShuffleState = null
        _isQueueShuffling.value = false
    }

    private suspend fun assignInstanceIdsCancellable(
        source: List<Song>,
        targetIndex: Int = -1,
        optimisticSong: Song? = null,
    ): List<Song> = mapListWithCancellationCheck(source) { idx, item ->
        if ((idx == targetIndex) && (optimisticSong != null) && (item.id == optimisticSong.id)) {
            optimisticSong
        } else {
            assignInstanceId(item)
        }
    }

    fun release() {
        flushPendingQueueSave()
        cancelTransientPrep()
    }

    fun assignInstanceId(song: Song): Song = song.copy(instanceId = nextInstanceId.getAndIncrement())

    fun assignInstanceIds(songs: List<Song>): List<Song> =
        songs.map { it.copy(instanceId = nextInstanceId.getAndIncrement()) }

    fun allocateInstanceId(parsedInstId: Long?): Long =
        parsedInstId?.also { existing ->
            nextInstanceId.updateAndGet { cur -> maxOf(cur, existing + 1L) }
        } ?: nextInstanceId.getAndIncrement()

    fun alignInstanceIdsWithQueue(targetSongs: List<Song>, referenceQueue: List<Song>): List<Song> {
        val buckets = HashMap<Long, ArrayDeque<Long>>(referenceQueue.size)
        for (s in referenceQueue) {
            if (s.instanceId > 0L) buckets.getOrPut(s.id) { ArrayDeque() }.addLast(s.instanceId)
        }
        return targetSongs.map { song ->
            val matched = buckets[song.id]?.removeFirstOrNull()
            if (matched != null) song.copy(instanceId = matched) else assignInstanceId(song)
        }
    }

    fun findMatchingSongIndex(list: List<Song>, target: Song): Int {
        if (target.instanceId > 0L) {
            val byInst = list.indexOfFirst { (it.id == target.id) && (it.instanceId == target.instanceId) }
            if (byInst >= 0) return byInst
        }
        val byRef = list.indexOfFirst { it === target }
        if (byRef >= 0) return byRef
        return list.indexOfFirst { it.id == target.id }
    }

    fun resolveSongFromMediaId(
        mediaId: String?,
        index: Int,
        fallbackSongs: List<Song> = allSongsProvider(),
        requireIndexSongIdMatch: Boolean = true,
    ): Song? {
        val queue = _currentQueue.value
        val (songId, instanceId) = parseMediaIdParts(mediaId)
        val atIndex = if (index in queue.indices) {
            queue[index].let { candidate ->
                if (requireIndexSongIdMatch) candidate.takeIf { it.id == songId } else candidate
            }
        } else {
            null
        }
        return atIndex
            ?: (if (instanceId > 0L) queue.find { (it.instanceId == instanceId) && ((songId == null) || (it.id == songId)) } else null)
            ?: queue.find { it.id == songId }
            ?: fallbackSongs.find { it.id == songId }
    }

    fun updateEnrichedSong(enriched: Song) {
        if (_currentQueue.value.any { it.id == enriched.id }) {
            _currentQueue.value = _currentQueue.value.map { item ->
                if (item.id == enriched.id) enriched.copy(instanceId = item.instanceId) else item
            }
        }
        if (_originalQueue.value.any { it.id == enriched.id }) {
            _originalQueue.value = _originalQueue.value.map { item ->
                if (item.id == enriched.id) enriched.copy(instanceId = item.instanceId) else item
            }
        }
    }

    // ═══ Unified Windowed Queue Application ═══
    fun launchQueuePlayAsync(
        sourceList: List<Song>,
        targetIndex: Int,
        shuffleActive: Boolean,
        optimisticSong: Song,
    ) {
        val targetRepeat = repeatModeFlow.value
        val snapshotSource = if (sourceList is MutableList<*>) sourceList.toList() else sourceList
        val myPrepGen = queuePrepareGeneration.incrementAndGet()
        queuePrepareJob = scope.launch(exceptionHandler) {
            val batch = withContext(Dispatchers.Default) {
                PerfTrace.section("PD:VM:PrepareQueue") {
                    val songsToPlay = assignInstanceIdsCancellable(snapshotSource, targetIndex, optimisticSong)
                    val pinned = songsToPlay[targetIndex]
                    val active = if (shuffleActive) {
                        val rest = ArrayList<Song>(songsToPlay.size)
                        for (i in songsToPlay.indices) {
                            if ((i % QUEUE_MAP_CANCEL_CHECK_STRIDE) == 0) currentCoroutineContext().ensureActive()
                            val candidate = songsToPlay[i]
                            if (candidate.instanceId != pinned.instanceId) rest.add(candidate)
                        }
                        rest.shuffle()
                        currentCoroutineContext().ensureActive()
                        ArrayList<Song>(songsToPlay.size).apply {
                            add(pinned)
                            addAll(rest)
                        }
                    } else {
                        songsToPlay
                    }
                    val start = if (shuffleActive) 0 else targetIndex
                    PreparedBatch(songsToPlay, active, start, pinned, computeQueueContentFingerprint(snapshotSource))
                }
            }
            ensureActive()
            if (queuePrepareGeneration.get() != myPrepGen) return@launch
            if (lastQueueSourceListRef?.get() === sourceList) lastQueueContentFingerprint = batch.fingerprint
            _originalQueue.value = batch.songsToPlay
            _currentQueue.value = batch.activeQueue
            _currentQueueIndex.value = batch.startIndex
            if (shuffleActive) incrementShuffleVersion()
            if (currentSongFlow.value?.instanceId != batch.targetSong.instanceId) {
                currentSongFlow.value = batch.targetSong
            }
            saveQueueToPrefs()

            val live = getMediaController() ?: run {
                isPlayingFlow.value = false
                bridge.clearPendingTrack()
                return@launch
            }
            applyQueueWindowed(
                controller = live,
                songs = batch.activeQueue,
                startIndex = batch.startIndex,
                startPosMs = 0L,
                targetRepeatMode = targetRepeat,
                autoPlay = true,
                shuffleEnabled = shuffleActive,
                originalSongs = if (shuffleActive) batch.songsToPlay else emptyList(),
            )
        }
    }

    fun launchStagedQueue(
        songs: List<Song>,
        startIndex: Int,
        startPosMs: Long,
        targetRepeatMode: Int,
        autoPlay: Boolean,
        shuffleEnabled: Boolean,
        originalSongs: List<Song>,
        armRestoreHold: Boolean = false,
        expandAroundCurrent: Boolean = false,
    ) {
        queuePrepareJob?.cancel()
        queuePrepareJob = scope.launch(exceptionHandler) {
            val c = getMediaController() ?: return@launch
            applyQueueWindowed(
                controller = c,
                songs = songs,
                startIndex = startIndex,
                startPosMs = startPosMs,
                targetRepeatMode = targetRepeatMode,
                autoPlay = autoPlay,
                shuffleEnabled = shuffleEnabled,
                originalSongs = originalSongs,
                armRestoreHold = armRestoreHold,
                expandAroundCurrent = expandAroundCurrent,
            )
        }
    }

    suspend fun applyQueueWindowed(
        controller: MediaController,
        songs: List<Song>,
        startIndex: Int,
        startPosMs: Long,
        targetRepeatMode: Int,
        autoPlay: Boolean,
        shuffleEnabled: Boolean = false,
        originalSongs: List<Song> = emptyList(),
        armRestoreHold: Boolean = false,
        expandAroundCurrent: Boolean = false,
    ) {
        val myEpoch = queueSyncEpoch.incrementAndGet()
        if (songs.isEmpty()) {
            controller.stop()
            controller.clearMediaItems()
            clearFastPrimeFlag()
            controllerQueueDesynced = false
            localQueueMutationPending = false
            return
        }
        val safeStart = startIndex.coerceIn(0, songs.lastIndex)
        if (expandAroundCurrent && (controller.mediaItemCount == 1)) {
            val activeSong = songs[safeStart]
            val liveId = controller.getMediaItemAt(0).mediaId.substringBefore('#').toLongOrNull()
            if (liveId == activeSong.id) {
                expandSingleItemQueue(controller, songs, safeStart, shuffleEnabled, originalSongs, myEpoch)
                clearFastPrimeFlag()
                return
            }
        }
        clearFastPrimeFlag()
        if (armRestoreHold && (startPosMs > 0L)) {
            bridge.armPendingSeek(startPosMs, RESTORE_SEEK_HOLD_MS, isRestore = true)
        }
        val useSingleBatch = songs.size <= LARGE_QUEUE_STAGED_MIN_SIZE
        val winStart = if (useSingleBatch) 0 else (safeStart - LARGE_QUEUE_IPC_WINDOW_BEFORE).coerceAtLeast(0)
        val winEnd = if (useSingleBatch) songs.size else (safeStart + LARGE_QUEUE_IPC_WINDOW_AFTER).coerceAtMost(songs.size)
        val localStart = safeStart - winStart

        val (initialItems, initialOrigItems) = withContext(Dispatchers.Default) {
            val win = buildPlaybackMediaItemsCancellable(songs, winStart, winEnd)
            val orig = if (shuffleEnabled && originalSongs.isNotEmpty()) {
                buildPlaybackMediaItemsCancellable(originalSongs)
            } else {
                emptyList()
            }
            win to orig
        }
        currentCoroutineContext().ensureActive()
        if ((queueSyncEpoch.get() != myEpoch) || !isControllerStillActive(controller)) return

        if (!useSingleBatch) controllerQueueDesynced = true
        PlaybackServiceGateway.setPhysicalShuffleState(
            enabled = shuffleEnabled || isShuffleFlow.value,
            originalMediaItems = initialOrigItems,
        )
        controller.setMediaItems(initialItems, localStart, startPosMs)
        controller.repeatMode = targetRepeatMode
        controller.prepare()
        if (autoPlay) {
            bridge.clearPendingPauseGuard()
            bridge.clearPausedRestoreLock()
            controller.play()
            isPlayingFlow.value = true
            bridge.startAnchorSync()
        } else if (controller.playWhenReady || controller.isPlaying) {
            controller.pause()
        }
        if (useSingleBatch) {
            if (queueSyncEpoch.get() == myEpoch) {
                controllerQueueDesynced = false
                localQueueMutationPending = false
            }
            return
        }
        streamSurroundingQueueSlices(controller, songs, winStart, winEnd, myEpoch, gateMotion = true)
    }

    private suspend fun expandSingleItemQueue(
        controller: MediaController,
        songs: List<Song>,
        activeIndex: Int,
        shuffleEnabled: Boolean,
        originalSongs: List<Song>,
        myEpoch: Long,
    ) {
        controllerQueueDesynced = true
        if (shuffleEnabled && originalSongs.isNotEmpty()) {
            val origItems = withContext(Dispatchers.Default) { buildPlaybackMediaItemsCancellable(originalSongs) }
            currentCoroutineContext().ensureActive()
            if ((queueSyncEpoch.get() != myEpoch) || !isControllerStillActive(controller)) return
            PlaybackServiceGateway.setPhysicalShuffleState(true, origItems)
        } else {
            PlaybackServiceGateway.setPhysicalShuffleState(false, emptyList())
        }
        streamSurroundingQueueSlices(
            controller = controller,
            songs = songs,
            winStart = activeIndex,
            winEnd = activeIndex + 1,
            myEpoch = myEpoch,
            gateMotion = false,
        )
    }

    private suspend fun streamSurroundingQueueSlices(
        controller: MediaController,
        songs: List<Song>,
        winStart: Int,
        winEnd: Int,
        myEpoch: Long,
        gateMotion: Boolean,
    ) {
        var hasSettledInitial = false
        var tailIdx = winEnd
        while (tailIdx < songs.size) {
            val delayMs = if (!gateMotion) {
                if (hasSettledInitial) LARGE_QUEUE_IPC_CHUNK_PACING_MS else 0L
            } else if (hasSettledInitial) {
                LARGE_QUEUE_IPC_CHUNK_PACING_MS
            } else {
                LARGE_QUEUE_IPC_INITIAL_SETTLE_MS
            }
            if (delayMs > 0L) delay(delayMs.milliseconds)
            hasSettledInitial = true
            if (gateMotion) isNowPlayingTransitioning.awaitTransitionIdle()
            currentCoroutineContext().ensureActive()
            if ((queueSyncEpoch.get() != myEpoch) || !isControllerStillActive(controller)) return
            val nextEnd = (tailIdx + LARGE_QUEUE_IPC_CHUNK_SIZE).coerceAtMost(songs.size)
            val chunk = withContext(Dispatchers.Default) {
                buildPlaybackMediaItemsCancellable(songs, tailIdx, nextEnd)
            }
            if (gateMotion) isNowPlayingTransitioning.awaitTransitionIdle()
            currentCoroutineContext().ensureActive()
            if ((queueSyncEpoch.get() != myEpoch) || !isControllerStillActive(controller)) return
            controller.addMediaItems(chunk)
            tailIdx = nextEnd
        }

        var headInserted = 0
        while (headInserted < winStart) {
            val delayMs = if (!gateMotion) {
                if (hasSettledInitial) LARGE_QUEUE_IPC_CHUNK_PACING_MS else 0L
            } else if (hasSettledInitial) {
                LARGE_QUEUE_IPC_CHUNK_PACING_MS
            } else {
                LARGE_QUEUE_IPC_INITIAL_SETTLE_MS
            }
            if (delayMs > 0L) delay(delayMs.milliseconds)
            hasSettledInitial = true
            if (gateMotion) isNowPlayingTransitioning.awaitTransitionIdle()
            currentCoroutineContext().ensureActive()
            if ((queueSyncEpoch.get() != myEpoch) || !isControllerStillActive(controller)) return
            val nextEnd = (headInserted + LARGE_QUEUE_IPC_CHUNK_SIZE).coerceAtMost(winStart)
            val chunk = withContext(Dispatchers.Default) {
                buildPlaybackMediaItemsCancellable(songs, headInserted, nextEnd)
            }
            if (gateMotion) isNowPlayingTransitioning.awaitTransitionIdle()
            currentCoroutineContext().ensureActive()
            if ((queueSyncEpoch.get() != myEpoch) || !isControllerStillActive(controller)) return
            controller.addMediaItems(headInserted, chunk)
            headInserted = nextEnd
        }

        if (queueSyncEpoch.get() == myEpoch) {
            controllerQueueDesynced = false
            localQueueMutationPending = false
        }
    }

    fun resyncControllerQueue(startPosMs: Long? = null, forceAutoPlay: Boolean? = null) {
        val queueSnapshot = _currentQueue.value
        val origSnapshot = _originalQueue.value
        val targetIndex = _currentQueueIndex.value.coerceIn(0, (queueSnapshot.size - 1).coerceAtLeast(0))
        val targetRepeatMode = repeatModeFlow.value
        val shuffleEnabled = isShuffleFlow.value
        queuePrepareJob?.cancel()
        queuePrepareJob = scope.launch(exceptionHandler) {
            val c = getMediaController() ?: return@launch
            val wasPlaying = forceAutoPlay ?: (c.isPlaying || isPlayingFlow.value)
            val targetSong = queueSnapshot.getOrNull(targetIndex)
            val targetMediaId = targetSong?.let(::formatUniqueMediaId)
            val preservePos = startPosMs?.coerceAtLeast(0L) ?: run {
                val liveMediaId = c.currentMediaItem?.mediaId
                val matches = (liveMediaId != null) && (bridge.pendingTrackMediaId == null) && (
                    (liveMediaId == targetMediaId) ||
                        ((targetSong != null) && (liveMediaId.substringBefore('#').toLongOrNull() == targetSong.id))
                    )
                if (matches) bridge.resolveAccuratePositionMs(c, expectedSongId = targetSong.id) else 0L
            }
            if (queueSnapshot.isEmpty()) {
                c.stop()
                c.clearMediaItems()
                clearFastPrimeFlag()
                controllerQueueDesynced = false
                PlaybackServiceGateway.setPhysicalShuffleState(false, emptyList())
            } else {
                applyQueueWindowed(
                    controller = c,
                    songs = queueSnapshot,
                    startIndex = targetIndex,
                    startPosMs = preservePos,
                    targetRepeatMode = targetRepeatMode,
                    autoPlay = wasPlaying,
                    shuffleEnabled = shuffleEnabled,
                    originalSongs = if (shuffleEnabled) origSnapshot else emptyList(),
                    armRestoreHold = (preservePos > 0L) && (bridge.pendingTrackMediaId == null),
                )
            }
        }
    }

    // ═══ Queue Mutations ═══
    fun reorderQueueMoves(moves: List<Pair<Int, Int>>) {
        cancelRestoreJobs()
        cancelSeekJob()
        val cancelledPrep = queuePrepareJob?.isActive == true
        cancelTransientPrep()

        val coalesced = coalesceQueueMoves(moves)
        val list = _currentQueue.value.toMutableList()
        var cur = _currentQueueIndex.value
        var changed = false
        for ((fromIndex, toIndex) in coalesced) {
            if ((fromIndex !in list.indices) || (toIndex !in list.indices) || (fromIndex == toIndex)) continue
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            cur = calculateReorderedCurrentIndex(fromIndex, toIndex, cur)
            changed = true
        }
        if (!changed) {
            if (cancelledPrep) {
                controllerQueueDesynced = true
                resyncControllerQueue()
            }
            return
        }

        val updatedList = list.toList()
        invalidateSourceCache()
        _currentQueue.value = updatedList
        if (!isShuffleFlow.value) _originalQueue.value = updatedList
        _currentQueueIndex.value = cur
        saveQueueToPrefs()

        val live = getMediaController()
        if (cancelledPrep || controllerQueueDesynced || (live == null) || (live.mediaItemCount != updatedList.size)) {
            controllerQueueDesynced = true
            localQueueMutationPending = true
            if (live != null) resyncControllerQueue()
            return
        }
        try {
            for ((fromIndex, toIndex) in coalesced) live.moveMediaItem(fromIndex, toIndex)
        } catch (e: Exception) {
            PDLog.e(PDLog.UI, "QUEUE_MOVE_ERR", "moves=$coalesced", e)
            controllerQueueDesynced = true
            localQueueMutationPending = true
            resyncControllerQueue()
        }
    }

    fun playNext(song: Song) = insertSongIntoQueue(song, insertAfterCurrent = true)

    fun addToQueue(song: Song) = insertSongIntoQueue(song, insertAfterCurrent = false)

    fun addSongsToQueue(songs: List<Song>, sourceName: String? = null): Int {
        if (songs.isEmpty()) return 0
        invalidateSourceCache()
        cancelRestoreJobs()
        val cancelledPrep = queuePrepareJob?.isActive == true
        cancelTransientPrep()

        val songsToAdd = assignInstanceIds(songs)
        val resolved = resolveGenericBatchQueueAppend(
            existingQueue = _currentQueue.value,
            existingOriginalQueue = _originalQueue.value,
            itemsToAdd = songsToAdd,
            currentIndex = _currentQueueIndex.value,
            currentItem = currentSongFlow.value,
            isShuffleEnabled = isShuffleFlow.value,
        )
        val wasEmpty = resolved.wasEmpty
        _currentQueue.value = resolved.queue
        _originalQueue.value = resolved.originalQueue
        if (wasEmpty) {
            _currentQueueIndex.value = resolved.currentIndex
            currentSongFlow.value = resolved.currentItem
            if (!sourceName.isNullOrBlank()) {
                setQueueSource(sourceName)
                prefs.edit { putString(PREF_QUEUE_SOURCE, sourceName) }
            }
        }
        saveQueueToPrefs()

        val live = getMediaController()
        if (live == null) {
            controllerQueueDesynced = true
            localQueueMutationPending = true
            bridge.ensureConnected()
            return songsToAdd.size
        }
        if (cancelledPrep || controllerQueueDesynced || (live.mediaItemCount == 0)) {
            controllerQueueDesynced = true
            localQueueMutationPending = true
            resyncControllerQueue(startPosMs = if (wasEmpty) 0L else null)
            return songsToAdd.size
        }

        if (songsToAdd.size <= LARGE_QUEUE_STAGED_MIN_SIZE) {
            val items = songsToAdd.map(::buildPlaybackMediaItem)
            if (isShuffleFlow.value) {
                PlaybackServiceGateway.appendToOriginalQueueSnapshot(items)
            }
            try {
                live.addMediaItems(items)
            } catch (e: Exception) {
                PDLog.w(PDLog.UI, "QUEUE_APPEND_ERR", "count=${songsToAdd.size} err=${e.message}", e)
                controllerQueueDesynced = true
                localQueueMutationPending = true
                resyncControllerQueue()
            }
            return songsToAdd.size
        }

        val myEpoch = queueSyncEpoch.incrementAndGet()
        controllerQueueDesynced = true
        localQueueMutationPending = true
        queuePrepareJob = scope.launch(exceptionHandler) {
            val items = withContext(Dispatchers.Default) {
                songsToAdd.map(::buildPlaybackMediaItem)
            }
            currentCoroutineContext().ensureActive()
            val activeController = getMediaController() ?: return@launch
            if ((queueSyncEpoch.get() != myEpoch) || !isControllerStillActive(activeController)) return@launch
            if (isShuffleFlow.value) {
                PlaybackServiceGateway.appendToOriginalQueueSnapshot(items)
            }
            try {
                addMediaItemsChunked(
                    controller = activeController,
                    items = items,
                    insertAtHead = false,
                    insertIndex = -1,
                    expectedEpoch = myEpoch,
                )
                if (queueSyncEpoch.get() == myEpoch) {
                    controllerQueueDesynced = false
                    localQueueMutationPending = false
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                PDLog.w(PDLog.UI, "QUEUE_APPEND_CHUNK_ERR", "count=${songsToAdd.size} err=${e.message}", e)
                if (queueSyncEpoch.get() == myEpoch) {
                    controllerQueueDesynced = true
                    localQueueMutationPending = true
                    resyncControllerQueue()
                }
            }
        }
        return songsToAdd.size
    }

    private fun insertSongIntoQueue(song: Song, insertAfterCurrent: Boolean) {
        invalidateSourceCache()
        cancelRestoreJobs()
        val cancelledPrep = queuePrepareJob?.isActive == true
        cancelTransientPrep()

        val list = _currentQueue.value.toMutableList()
        val current = currentSongFlow.value
        val controller = getMediaController()
        val insertIndex = if (insertAfterCurrent) {
            val curIdx = if (!cancelledPrep && !controllerQueueDesynced) {
                controller?.currentMediaItemIndex?.takeIf { it in list.indices }
            } else {
                null
            } ?: current?.let { findMatchingSongIndex(list, it) }
                ?: _currentQueueIndex.value.takeIf { it in list.indices }
                ?: -1
            if (curIdx >= 0) curIdx + 1 else list.size
        } else {
            list.size
        }

        val songToAdd = assignInstanceId(song)
        list.add(insertIndex, songToAdd)
        _currentQueue.value = list
        if (list.size == 1) {
            _currentQueueIndex.value = 0
            currentSongFlow.value = songToAdd
        }

        if (!isShuffleFlow.value) {
            _originalQueue.value = list
        } else if (insertAfterCurrent) {
            val origList = _originalQueue.value.toMutableList()
            val origCurIdx = current?.let { findMatchingSongIndex(origList, it) } ?: -1
            origList.add(if (origCurIdx >= 0) origCurIdx + 1 else origList.size, songToAdd)
            _originalQueue.value = origList
            PlaybackServiceGateway.insertIntoOriginalQueueSnapshot(
                anchorMediaId = current?.let(::formatUniqueMediaId),
                item = buildPlaybackMediaItem(songToAdd),
                appendAtEnd = false,
            )
        } else {
            _originalQueue.value += songToAdd
            PlaybackServiceGateway.insertIntoOriginalQueueSnapshot(
                anchorMediaId = null,
                item = buildPlaybackMediaItem(songToAdd),
                appendAtEnd = true,
            )
        }
        saveQueueToPrefs()

        if (cancelledPrep || controllerQueueDesynced) {
            controllerQueueDesynced = true
            localQueueMutationPending = true
            resyncControllerQueue()
            return
        }
        val live = controller ?: run {
            controllerQueueDesynced = true
            localQueueMutationPending = true
            bridge.ensureConnected()
            return
        }
        try {
            if (live.mediaItemCount == 0) {
                controllerQueueDesynced = true
                localQueueMutationPending = true
                resyncControllerQueue(startPosMs = 0L)
            } else if (insertAfterCurrent) {
                live.addMediaItem(insertIndex.coerceIn(0, live.mediaItemCount), buildPlaybackMediaItem(songToAdd))
            } else {
                live.addMediaItem(buildPlaybackMediaItem(songToAdd))
            }
        } catch (e: Exception) {
            PDLog.w(PDLog.UI, "QUEUE_INSERT_ERR", "songId=${song.id} err=${e.message}", e)
            controllerQueueDesynced = true
            localQueueMutationPending = true
            resyncControllerQueue()
        }
    }

    fun removeFromQueue(index: Int) {
        cancelRestoreJobs()
        cancelSeekJob()
        val cancelledPrep = queuePrepareJob?.isActive == true
        cancelTransientPrep()

        val list = _currentQueue.value.toMutableList()
        if (index !in list.indices) {
            if (cancelledPrep) {
                controllerQueueDesynced = true
                resyncControllerQueue()
            }
            return
        }
        val cur = _currentQueueIndex.value
        val wasRemovingCurrent = index == cur
        val wasPlaying = isPlayingFlow.value || (getMediaController()?.isPlaying == true)
        val removedSong = list.removeAt(index)
        invalidateSourceCache()
        _currentQueue.value = list
        _originalQueue.value = removeSingleMatch(_originalQueue.value, removedSong)
        if (isShuffleFlow.value && list.isNotEmpty()) {
            PlaybackServiceGateway.removeFromOriginalQueueSnapshot(formatUniqueMediaId(removedSong))
        }
        if (list.isEmpty()) {
            clearPlaybackQueueState()
            return
        }
        saveQueueToPrefs()
        if (wasRemovingCurrent) {
            val nextIndex = index.coerceAtMost(list.lastIndex)
            val nextSong = list[nextIndex]
            _currentQueueIndex.value = nextIndex
            currentSongFlow.value = nextSong
            onOptimisticTrackReset(nextSong, removedSong)
        } else if (index < cur) {
            _currentQueueIndex.value = (cur - 1).coerceAtLeast(0)
        }

        val live = getMediaController()
        if (cancelledPrep || controllerQueueDesynced || (live == null) || (index !in 0 until live.mediaItemCount)) {
            controllerQueueDesynced = true
            localQueueMutationPending = true
            if (live != null) resyncControllerQueue(startPosMs = if (wasRemovingCurrent) 0L else null)
            return
        }
        try {
            live.removeMediaItem(index)
            if (wasRemovingCurrent) {
                val nextIndex = index.coerceAtMost(list.lastIndex)
                if ((nextIndex in 0 until live.mediaItemCount) && (live.currentMediaItemIndex != nextIndex)) {
                    live.seekToDefaultPosition(nextIndex)
                }
                if (wasPlaying) {
                    if (live.playbackState == Player.STATE_IDLE) live.prepare()
                    if (!live.isPlaying) live.play()
                    isPlayingFlow.value = true
                    bridge.startAnchorSync()
                }
            }
        } catch (e: Exception) {
            PDLog.e(PDLog.UI, "QUEUE_REMOVE_ERR", "idx=$index", e)
            controllerQueueDesynced = true
            localQueueMutationPending = true
            resyncControllerQueue(startPosMs = if (wasRemovingCurrent) 0L else null)
        }
    }

    fun removeSongsMatching(predicate: (Song) -> Boolean) {
        cancelRestoreJobs()
        cancelSeekJob()
        val cancelledPrep = queuePrepareJob?.isActive == true
        cancelTransientPrep()

        val oldQueue = _currentQueue.value
        val indicesToRemove = oldQueue.indices.filter { predicate(oldQueue[it]) }
        if (indicesToRemove.isEmpty()) {
            val filteredOrig = _originalQueue.value.filterNot(predicate)
            if (filteredOrig.size != _originalQueue.value.size) {
                _originalQueue.value = filteredOrig
                saveQueueToPrefs()
                if (isShuffleFlow.value) {
                    PlaybackServiceGateway.setPhysicalShuffleState(true, filteredOrig.map(::buildPlaybackMediaItem))
                }
            }
            if (cancelledPrep) {
                controllerQueueDesynced = true
                resyncControllerQueue()
            }
            return
        }
        if ((indicesToRemove.size == 1) && !cancelledPrep && !controllerQueueDesynced) {
            removeFromQueue(indicesToRemove[0])
            return
        }

        val cur = _currentQueueIndex.value
        val wasPlaying = isPlayingFlow.value || (getMediaController()?.isPlaying == true)
        val wasRemovingCurrent = cur in indicesToRemove
        val removedBeforeCur = indicesToRemove.count { it < cur }
        val newQueue = oldQueue.filterNot(predicate)
        invalidateSourceCache()
        _currentQueue.value = newQueue
        _originalQueue.value = _originalQueue.value.filterNot(predicate)
        if (newQueue.isEmpty()) {
            clearPlaybackQueueState()
            return
        }
        saveQueueToPrefs()
        if (wasRemovingCurrent) {
            val previousSong = currentSongFlow.value
            val nextIndex = (cur - removedBeforeCur).coerceIn(0, newQueue.lastIndex)
            val nextSong = newQueue[nextIndex]
            _currentQueueIndex.value = nextIndex
            currentSongFlow.value = nextSong
            onOptimisticTrackReset(nextSong, previousSong)
            isPlayingFlow.value = wasPlaying
        } else {
            _currentQueueIndex.value = (cur - removedBeforeCur).coerceIn(0, newQueue.lastIndex)
        }
        controllerQueueDesynced = true
        localQueueMutationPending = true
        resyncControllerQueue(startPosMs = if (wasRemovingCurrent) 0L else null)
    }

    // ═══ Physical Shuffle ═══
    fun toggleShuffle() {
        if (getMediaController() == null) {
            bridge.ensureConnected { toggleShuffle() }
            return
        }
        cancelSeekJob()
        val wasDesynced = controllerQueueDesynced
        queuePrepareJob?.cancel()
        queuePrepareJob = null

        val newShuffle = !isShuffleFlow.value
        val curQueue = _currentQueue.value
        if (curQueue.size <= 1) {
            isShuffleFlow.value = newShuffle
            _isQueueShuffling.value = false
            pendingShuffleState = null
            shuffleSyncSuppressionUntilMs = SystemClock.elapsedRealtime() + SHUFFLE_ECHO_SUPPRESSION_MS
            prefs.edit { putBoolean(PREF_IS_SHUFFLE, newShuffle) }
            PlaybackServiceGateway.setPhysicalShuffleState(newShuffle)
            return
        }
        if (newShuffle && _originalQueue.value.isEmpty()) _originalQueue.value = curQueue
        isShuffleFlow.value = newShuffle
        _isQueueShuffling.value = true
        pendingShuffleState = newShuffle
        shuffleSyncSuppressionUntilMs = SystemClock.elapsedRealtime() + SHUFFLE_ECHO_SUPPRESSION_MS
        prefs.edit { putBoolean(PREF_IS_SHUFFLE, newShuffle) }

        queuePrepareJob = scope.launch(exceptionHandler) {
            try {
                delay(SHUFFLE_COALESCE_MS.milliseconds)
                ensureActive()
                executeShuffleToggle(newShuffle, wasDesynced)
            } finally {
                _isQueueShuffling.value = false
                if (pendingShuffleState == newShuffle) pendingShuffleState = null
            }
        }
    }

    private suspend fun executeShuffleToggle(newShuffle: Boolean, wasDesynced: Boolean) {
        val liveQueue = _currentQueue.value
        if (liveQueue.size <= 1) return
        val origSnapshot = _originalQueue.value.ifEmpty { liveQueue }
        if (shouldShortCircuitUnshuffle(newShuffle, wasDesynced, liveQueue, origSnapshot)) {
            shuffleSyncSuppressionUntilMs = SystemClock.elapsedRealtime() + SHUFFLE_ECHO_SUPPRESSION_MS
            PlaybackServiceGateway.setPhysicalShuffleState(enabled = false, originalMediaItems = emptyList())
            return
        }
        val cBeforeCompute = getMediaController() ?: return
        var activeSongIdx = resolveShuffleAnchorIndex(
            queue = liveQueue,
            liveMediaId = cBeforeCompute.currentMediaItem?.mediaId?.takeIf { bridge.pendingTrackMediaId == null },
            controllerIndex = if (!wasDesynced) cBeforeCompute.currentMediaItemIndex else -1,
            optimisticIndex = _currentQueueIndex.value,
            currentSong = currentSongFlow.value,
        )
        var activeSong = liveQueue[activeSongIdx]

        if (newShuffle) {
            var computed = computeShuffleBatch(liveQueue, activeSongIdx, activeSong, origSnapshot)
            currentCoroutineContext().ensureActive()
            val c = getMediaController() ?: return
            resolveUpdatedShuffleAnchorIndexIfShifted(c, liveQueue, wasDesynced, activeSongIdx, activeSong)?.let { shifted ->
                activeSongIdx = shifted
                activeSong = liveQueue[shifted]
                currentSongFlow.value = activeSong
                computed = computeShuffleBatch(liveQueue, activeSongIdx, activeSong, origSnapshot)
                currentCoroutineContext().ensureActive()
            }
            val (shuffledQueue, otherMediaItems, origMediaItems) = computed
            controllerQueueDesynced = true
            _currentQueue.value = shuffledQueue
            _currentQueueIndex.value = 0
            incrementShuffleVersion()
            _isQueueShuffling.value = false
            saveQueueToPrefs()

            val currentLiveIdx = reconcileLiveControllerForShuffle(c, activeSong, true, origMediaItems) ?: return
            val myEpoch = queueSyncEpoch.incrementAndGet()
            PlaybackServiceGateway.setPhysicalShuffleState(enabled = true, originalMediaItems = origMediaItems)
            if (currentLiveIdx > 0) c.moveMediaItem(currentLiveIdx, 0)
            if (c.mediaItemCount > 1) c.removeMediaItems(1, c.mediaItemCount)
            addMediaItemsChunked(c, otherMediaItems, insertAtHead = false, insertIndex = 1, expectedEpoch = myEpoch)
            if (queueSyncEpoch.get() == myEpoch) {
                shuffleSyncSuppressionUntilMs = SystemClock.elapsedRealtime() + SHUFFLE_ECHO_SUPPRESSION_MS
                controllerQueueDesynced = false
                localQueueMutationPending = false
            }
        } else {
            var computed = computeUnshuffleBatch(origSnapshot, activeSong)
            currentCoroutineContext().ensureActive()
            val c = getMediaController() ?: return
            resolveUpdatedShuffleAnchorIndexIfShifted(c, liveQueue, wasDesynced, activeSongIdx, activeSong)?.let { shifted ->
                activeSongIdx = shifted
                activeSong = liveQueue[shifted]
                currentSongFlow.value = activeSong
                computed = computeUnshuffleBatch(origSnapshot, activeSong)
                currentCoroutineContext().ensureActive()
            }
            val (restoredQueue, origIdx, itemLists) = computed
            val (beforeItems, afterItems) = itemLists
            controllerQueueDesynced = true
            _currentQueue.value = restoredQueue
            _originalQueue.value = restoredQueue
            _currentQueueIndex.value = origIdx
            incrementShuffleVersion()
            _isQueueShuffling.value = false
            saveQueueToPrefs()

            val currentLiveIdx = reconcileLiveControllerForShuffle(c, activeSong, false, emptyList()) ?: return
            val myEpoch = queueSyncEpoch.incrementAndGet()
            PlaybackServiceGateway.setPhysicalShuffleState(enabled = false, originalMediaItems = emptyList())
            if ((currentLiveIdx + 1) < c.mediaItemCount) c.removeMediaItems(currentLiveIdx + 1, c.mediaItemCount)
            if (currentLiveIdx > 0) c.removeMediaItems(0, currentLiveIdx)
            addMediaItemsChunked(c, afterItems, insertAtHead = false, insertIndex = -1, expectedEpoch = myEpoch)
            addMediaItemsChunked(c, beforeItems, insertAtHead = true, insertIndex = 0, expectedEpoch = myEpoch)
            if (queueSyncEpoch.get() == myEpoch) {
                shuffleSyncSuppressionUntilMs = SystemClock.elapsedRealtime() + SHUFFLE_ECHO_SUPPRESSION_MS
                controllerQueueDesynced = false
                localQueueMutationPending = false
            }
        }
    }

    private suspend fun computeShuffleBatch(
        liveQueue: List<Song>,
        activeSongIdx: Int,
        activeSong: Song,
        origSnapshot: List<Song>,
    ): Triple<List<Song>, List<MediaItem>, List<MediaItem>> = withContext(Dispatchers.Default) {
        val others = liveQueue.filterIndexed { index, _ -> index != activeSongIdx }.shuffled()
        Triple(listOf(activeSong) + others, others.map(::buildPlaybackMediaItem), origSnapshot.map(::buildPlaybackMediaItem))
    }

    private suspend fun computeUnshuffleBatch(
        origSnapshot: List<Song>,
        activeSong: Song,
    ): Triple<List<Song>, Int, Pair<List<MediaItem>, List<MediaItem>>> = withContext(Dispatchers.Default) {
        val foundIdx = findMatchingSongIndex(origSnapshot, activeSong)
        val restoredMutable = origSnapshot.toMutableList()
        val resolvedIdx = if (foundIdx >= 0) {
            restoredMutable[foundIdx] = activeSong
            foundIdx
        } else {
            restoredMutable.add(0, activeSong)
            0
        }
        val finalList = restoredMutable.toList()
        Triple(
            finalList,
            resolvedIdx,
            finalList.subList(0, resolvedIdx).map(::buildPlaybackMediaItem) to
                finalList.subList(resolvedIdx + 1, finalList.size).map(::buildPlaybackMediaItem),
        )
    }

    private fun resolveUpdatedShuffleAnchorIndexIfShifted(
        controller: MediaController,
        liveQueue: List<Song>,
        wasDesynced: Boolean,
        previousIdx: Int,
        previousSong: Song,
    ): Int? {
        if (bridge.pendingTrackMediaId != null) return null
        val liveAfterId = controller.currentMediaItem?.mediaId ?: return null
        if (matchesPendingMediaId(formatUniqueMediaId(previousSong), liveAfterId)) return null
        val refreshedIdx = resolveShuffleAnchorIndex(
            queue = liveQueue,
            liveMediaId = liveAfterId,
            controllerIndex = if (!wasDesynced) controller.currentMediaItemIndex else -1,
            optimisticIndex = previousIdx,
            currentSong = currentSongFlow.value,
        )
        return refreshedIdx.takeIf { it != previousIdx }
    }

    fun syncFromExternalShuffleChanged(enabled: Boolean) {
        if (controllerQueueDesynced || (queuePrepareJob?.isActive == true)) return
        cancelSeekJob()
        invalidateSourceCache()
        isShuffleFlow.value = enabled
        _isQueueShuffling.value = false
        pendingShuffleState = null
        prefs.edit { putBoolean(PREF_IS_SHUFFLE, enabled) }

        val c = getMediaController() ?: return
        if (c.mediaItemCount <= 0) return
        val existingOrig = _originalQueue.value
        val existingQueue = _currentQueue.value
        if ((maxOf(existingOrig.size, existingQueue.size) > 1) && (c.mediaItemCount < maxOf(existingOrig.size, existingQueue.size))) {
            controllerQueueDesynced = true
            resyncControllerQueue()
            return
        }
        val liveMediaItems = List(c.mediaItemCount) { idx -> c.getMediaItemAt(idx) }
        val activeIdx = c.currentMediaItemIndex.coerceIn(0, liveMediaItems.lastIndex)
        val activeItem = liveMediaItems.getOrNull(activeIdx)
        val activeDurationMs = c.duration.takeIf { it > 0L } ?: 0L
        val songsSnapshot = allSongsProvider()
        val songMapSnapshot = songsByIdProvider()

        queuePrepareJob?.cancel()
        queuePrepareJob = scope.launch(exceptionHandler) {
            val resolution = withContext(Dispatchers.Default) {
                resolveLiveSessionQueues(
                    liveSnapshots = liveMediaItems.map(::snapshotMediaItem),
                    activeSnapshot = activeItem?.let(::snapshotMediaItem),
                    activeMediaIdx = activeIdx,
                    activeDurationMs = activeDurationMs,
                    songMap = songMapSnapshot.ifEmpty { songsSnapshot.associateBy { it.id } },
                    fallbackSongs = songsSnapshot,
                    existingOrigQueue = existingOrig,
                    isServiceShuffled = enabled,
                    allocateInstanceId = ::allocateInstanceId,
                )
            }
            ensureActive()
            controllerQueueDesynced = false
            _currentQueue.value = resolution.queue
            _originalQueue.value = resolution.originalQueue
            resolution.activeSong?.let { activeSong ->
                val resolvedIdx = findMatchingSongIndex(resolution.queue, activeSong)
                    .takeIf { it >= 0 } ?: activeIdx.coerceIn(0, (resolution.queue.size - 1).coerceAtLeast(0))
                _currentQueueIndex.value = resolvedIdx
                currentSongFlow.value = activeSong
            }
            incrementShuffleVersion()
            saveQueueToPrefs()
        }
    }

    private fun reconcileLiveControllerForShuffle(
        controller: MediaController,
        activeSong: Song,
        targetShuffle: Boolean,
        origMediaItems: List<MediaItem>,
    ): Int? {
        val currentLiveIdx = controller.currentMediaItemIndex
        val liveParts = if ((controller.mediaItemCount > 0) && (currentLiveIdx in 0 until controller.mediaItemCount)) {
            parseUniqueMediaId(controller.getMediaItemAt(currentLiveIdx).mediaId)
        } else {
            null
        }
        val liveInstanceId = liveParts?.second
        val liveMatchesActive = (liveParts != null) && (
            if ((activeSong.instanceId > 0L) && (liveInstanceId != null) && (liveInstanceId > 0L)) {
                (liveParts.first == activeSong.id) && (liveInstanceId == activeSong.instanceId)
            } else {
                liveParts.first == activeSong.id
            }
            )
        shuffleSyncSuppressionUntilMs = SystemClock.elapsedRealtime() + SHUFFLE_ECHO_SUPPRESSION_MS
        if (liveMatchesActive) return currentLiveIdx

        val activeList = _currentQueue.value
        val liveQueueIdx = if (liveParts != null) {
            activeList.indexOfFirst { item ->
                if ((item.instanceId > 0L) && (liveInstanceId != null) && (liveInstanceId > 0L)) {
                    (item.id == liveParts.first) && (item.instanceId == liveInstanceId)
                } else {
                    item.id == liveParts.first
                }
            }
        } else {
            -1
        }
        if (liveQueueIdx >= 0) {
            val liveSong = activeList[liveQueueIdx]
            if (targetShuffle) {
                _currentQueue.value = listOf(liveSong) + activeList.filterIndexed { i, _ -> i != liveQueueIdx }
                _currentQueueIndex.value = 0
            } else {
                _currentQueueIndex.value = liveQueueIdx
            }
            currentSongFlow.value = liveSong
            saveQueueToPrefs()
        }
        PlaybackServiceGateway.setPhysicalShuffleState(enabled = targetShuffle, originalMediaItems = origMediaItems)
        controllerQueueDesynced = true
        pendingShuffleState = null
        resyncControllerQueue()
        return null
    }

    private suspend fun addMediaItemsChunked(
        controller: MediaController,
        items: List<MediaItem>,
        insertAtHead: Boolean,
        insertIndex: Int,
        expectedEpoch: Long,
    ) {
        if (items.isEmpty()) return
        if (items.size <= LARGE_QUEUE_IPC_CHUNK_SIZE) {
            if ((queueSyncEpoch.get() != expectedEpoch) || !isControllerStillActive(controller)) return
            when {
                insertAtHead -> controller.addMediaItems(0, items)
                insertIndex >= 0 -> controller.addMediaItems(insertIndex, items)
                else -> controller.addMediaItems(items)
            }
            return
        }
        var idx = 0
        while (idx < items.size) {
            currentCoroutineContext().ensureActive()
            if ((queueSyncEpoch.get() != expectedEpoch) || !isControllerStillActive(controller)) return
            val nextEnd = (idx + LARGE_QUEUE_IPC_CHUNK_SIZE).coerceAtMost(items.size)
            val slice = items.subList(idx, nextEnd)
            if (insertAtHead) controller.addMediaItems(idx, slice) else controller.addMediaItems(slice)
            idx = nextEnd
            if (idx < items.size) delay(LARGE_QUEUE_IPC_CHUNK_PACING_MS.milliseconds)
        }
    }

    // ═══ Persistence & Cleanup ═══
    fun saveQueueToPrefs() {
        val queueSnapshot = _currentQueue.value
        val origSnapshot = _originalQueue.value
        val generation = queueSaveGeneration.incrementAndGet()
        hasPendingQueueSave = true
        saveQueueJob?.cancel()
        saveQueueJob = scope.launch(AppDispatchers.ioWorker + exceptionHandler) {
            delay(QUEUE_SAVE_DEBOUNCE_MS.milliseconds)
            isNowPlayingTransitioning.awaitTransitionIdle()
            queueSaveMutex.withLock { persistQueueSnapshots(queueSnapshot, origSnapshot) }
            if (queueSaveGeneration.get() == generation) hasPendingQueueSave = false
        }
    }

    private suspend fun persistQueueSnapshots(queueSnapshot: List<Song>, origSnapshot: List<Song>) {
        val currentIds = LongArray(queueSnapshot.size) { queueSnapshot[it].id }
        val originalIds = LongArray(origSnapshot.size) { origSnapshot[it].id }
        repository.savePlaybackQueues(currentIds, originalIds)
        if (prefs.contains(PREF_SAVED_QUEUE_IDS) || prefs.contains(PREF_SAVED_ORIGINAL_QUEUE_IDS)) {
            prefs.edit {
                remove(PREF_SAVED_QUEUE_IDS)
                remove(PREF_SAVED_ORIGINAL_QUEUE_IDS)
            }
        }
    }

    private fun flushPendingQueueSave() {
        if (!hasPendingQueueSave) return
        saveQueueJob?.cancel()
        saveQueueJob = null
        queueSaveGeneration.incrementAndGet()
        hasPendingQueueSave = false
        val queueSnapshot = _currentQueue.value
        val origSnapshot = _originalQueue.value
        MusicApplication.persistenceScope.launch {
            try {
                queueSaveMutex.withLock { persistQueueSnapshots(queueSnapshot, origSnapshot) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PDLog.e(PDLog.PLAYBACK, "QUEUE_FLUSH_ERR", "err=${t.message}", t)
            }
        }
    }

    fun clearPlaybackQueueState() {
        cancelRestoreJobs()
        cancelSeekJob()
        cancelTransientPrep()
        saveQueueJob?.cancel()
        saveQueueJob = null
        queueSaveGeneration.incrementAndGet()
        hasPendingQueueSave = false
        controllerQueueDesynced = false
        localQueueMutationPending = false
        invalidateSourceCache()
        bridge.clearAllGuards()

        _currentQueue.value = emptyList()
        _originalQueue.value = emptyList()
        PlaybackServiceGateway.setPhysicalShuffleState(false, emptyList())
        prefs.edit {
            remove(PREF_SAVED_QUEUE_IDS)
            remove(PREF_SAVED_ORIGINAL_QUEUE_IDS)
        }
        PlaybackServiceGateway.resetPersistedPosition(
            context = app,
            songId = null,
            positionMs = 0L,
            clearSong = true,
        )
        MusicApplication.persistenceScope.launch {
            runCatching { queueSaveMutex.withLock { persistQueueSnapshots(emptyList(), emptyList()) } }
                .onFailure { err -> PDLog.e(PDLog.PLAYBACK, "QUEUE_CLEAR_DB_ERR", "err=${err.message}", err) }
        }
        runCatching {
            getMediaController()?.stop()
            getMediaController()?.clearMediaItems()
        }.onFailure { err -> PDLog.w(PDLog.UI, "QUEUE_CLEAR_ERR", "err=${err.message}", err) }
        _currentQueueIndex.value = 0
        currentSongFlow.value = null
        isPlayingFlow.value = false
        onQueueClearedUiReset()
        bridge.stopAnchorSync()
    }

    private fun removeSingleMatch(list: List<Song>, removed: Song): List<Song> {
        val idx = if (removed.instanceId > 0L) {
            list.indexOfFirst { (it.id == removed.id) && (it.instanceId == removed.instanceId) }
        } else {
            -1
        }.takeIf { it >= 0 } ?: list.indexOfFirst { it.id == removed.id }
        if (idx < 0) return list
        return list.toMutableList().apply { removeAt(idx) }
    }

    private fun isControllerStillActive(controller: MediaController): Boolean =
        (getMediaController() === controller) && controller.isConnected

    private data class PreparedBatch(
        val songsToPlay: List<Song>,
        val activeQueue: List<Song>,
        val startIndex: Int,
        val targetSong: Song,
        val fingerprint: Long,
    )
}
