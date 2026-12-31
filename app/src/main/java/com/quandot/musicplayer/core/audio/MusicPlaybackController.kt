/** MusicPlaybackController — Lean playback coordinator owning transport actions, timeline state, and cues. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import android.content.ContentUris
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import java.util.Calendar
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.common.formatUniqueMediaId
import com.quandot.musicplayer.core.common.isSameSongInstance
import com.quandot.musicplayer.core.database.MusicRepository
import com.quandot.musicplayer.core.database.scanner.computeStableSyntheticSongId

import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.AutoPlayConnectMode
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.KeepScreenOnMode
import com.quandot.musicplayer.core.model.OnQueueEndMode
import com.quandot.musicplayer.core.model.PREF_AUTO_PLAY_CONNECT_MODE
import com.quandot.musicplayer.core.model.PREF_HEADSET_CONTROLS_ENABLED
import com.quandot.musicplayer.core.model.PREF_KEEP_SCREEN_ON_MODE
import com.quandot.musicplayer.core.model.PREF_PAUSE_ON_DISCONNECT
import com.quandot.musicplayer.core.model.PREF_SESSION_RESTORE_MODE
import com.quandot.musicplayer.core.model.PREF_TRACK_TAP_ACTION
import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot
import com.quandot.musicplayer.core.model.PlaybackOptionsStore
import com.quandot.musicplayer.core.model.SessionRestoreMode
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.TrackTapAction
import com.quandot.musicplayer.core.model.resolveNextAlbumOrFolderQueue

// ═══ Pure Controller Guards & Backup Contracts ═══
internal data class BackupQueueSnapshot(
    val currentQueue: List<Song>,
    val originalQueue: List<Song>,
    val currentIndex: Int,
    val currentSong: Song?,
    val positionMs: Long,
    val durationMs: Long,
)

internal fun shouldPauseOnTogglePlayPause(
    isPlaying: Boolean,
    playWhenReady: Boolean,
    playbackState: Int,
    isFadingOut: Boolean,
): Boolean = !isFadingOut &&
    (isPlaying || (playWhenReady && (playbackState != Player.STATE_IDLE) && (playbackState != Player.STATE_ENDED)))

// ═══ Playback Controller ═══
internal class MusicPlaybackController(
    private val app: Application,
    override val scope: CoroutineScope,
    override val prefs: SharedPreferences,
    private val repository: MusicRepository,
    private val exceptionHandler: CoroutineExceptionHandler,
    private val allSongsProvider: () -> List<Song>,
    private val songsByIdProvider: () -> Map<Long, Song>,
    private val albumsProvider: () -> List<Album>,
    private val foldersProvider: () -> List<Folder>,
    private val favoriteIdsProvider: () -> Set<Long>,
    private val onRecordSongPlayed: (Long) -> Unit,
) : PlaybackBridgeHost {

    // ═══ Core State Flows ═══
    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _currentPosition = MutableStateFlow(0L)
    val currentPosition: StateFlow<Long> = _currentPosition.asStateFlow()

    private val _currentDuration = MutableStateFlow(0L)
    val currentDuration: StateFlow<Long> = _currentDuration.asStateFlow()

    private val _playbackProgress = MutableStateFlow(0f)
    val playbackProgress: StateFlow<Float> = _playbackProgress.asStateFlow()

    private val _isShuffle = MutableStateFlow(false)
    val isShuffle: StateFlow<Boolean> = _isShuffle.asStateFlow()

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private val _isLiked = MutableStateFlow(false)
    val isLiked: StateFlow<Boolean> = _isLiked.asStateFlow()

    private val _playbackOptions = MutableStateFlow(PlaybackOptionsSnapshot())
    val playbackOptions: StateFlow<PlaybackOptionsSnapshot> = _playbackOptions.asStateFlow()

    private val _playbackErrorEvent = MutableStateFlow<PlaybackErrorEvent?>(null)
    val playbackErrorEvent: StateFlow<PlaybackErrorEvent?> = _playbackErrorEvent.asStateFlow()

    private val _openNowPlayingRequest = MutableStateFlow(false)
    val openNowPlayingRequest: StateFlow<Boolean> = _openNowPlayingRequest.asStateFlow()

    private val _isNowPlayingTransitioning = MutableStateFlow(false)
    val isNowPlayingTransitioning: StateFlow<Boolean> = _isNowPlayingTransitioning.asStateFlow()

    val sleepTimerMinutes: StateFlow<Int> = PlaybackServiceGateway.sleepTimerMinutes
    val sleepTimerRemainingSec: StateFlow<Long> = PlaybackServiceGateway.sleepTimerRemainingSec
    val sleepTimerTargetEpochMs: StateFlow<Long> = PlaybackServiceGateway.sleepTimerTargetEpochMs

    // ═══ Collaborators & Transient State ═══
    private val bridge = PlaybackServiceBridge(this)
    private val mediaController: MediaController?
        get() = bridge.controller

    private val errorEventIdCounter = AtomicLong(1L)

    private var seekJob: Job? = null
    private var repeatToggleJob: Job? = null
    private var externalIntentJob: Job? = null
    private var queuePlayBurstJob: Job? = null
    private var lastQueuePlayCommitElapsedMs: Long = Long.MIN_VALUE
    private var lastQueuePlayTapElapsedMs: Long = Long.MIN_VALUE
    private val queuePlayBurstSeq = AtomicLong(0L)
    private var lastPreviousResetElapsedMs: Long = 0L
    private var lastPreviousResetSongId: Long = -1L

    @Volatile
    private var pendingExternalSong: Song? = null

    @Volatile
    private var pendingRepeatModeInternal: Int? = null

    @Volatile
    private var cleared: Boolean = false

    private val queueCoordinator: PlaybackQueueCoordinator = PlaybackQueueCoordinator(
        app = app,
        scope = scope,
        prefs = prefs,
        repository = repository,
        exceptionHandler = exceptionHandler,
        bridge = bridge,
        isNowPlayingTransitioning = isNowPlayingTransitioning,
        isPlayingFlow = _isPlaying,
        isShuffleFlow = _isShuffle,
        repeatModeFlow = _repeatMode,
        currentSongFlow = _currentSong,
        allSongsProvider = allSongsProvider,
        songsByIdProvider = songsByIdProvider,
        getMediaController = { mediaController },
        cancelRestoreJobs = { sessionRestorer.cancelJobs() },
        cancelSeekJob = {
            seekJob?.cancel()
            seekJob = null
        },
        clearFastPrimeFlag = { sessionRestorer.isFastPrimedSingleTrack = false },
        onOptimisticTrackReset = { nextSong, prevSong ->
            beginOptimisticTrackReset(nextSong, previous = prevSong)
        },
        onQueueClearedUiReset = { updatePositionAndProgress(0L, 0L) },
    )

    private val sessionRestorer: PlaybackSessionRestorer = PlaybackSessionRestorer(
        app = app,
        scope = scope,
        prefs = prefs,
        repository = repository,
        exceptionHandler = exceptionHandler,
        bridge = bridge,
        queueCoordinator = queueCoordinator,
        optionsFlow = _playbackOptions,
        currentSongFlow = _currentSong,
        isPlayingFlow = _isPlaying,
        repeatModeFlow = _repeatMode,
        isShuffleFlow = _isShuffle,
        openNowPlayingRequestFlow = _openNowPlayingRequest,
        allSongsProvider = allSongsProvider,
        songsByIdProvider = songsByIdProvider,
        getMediaController = { mediaController },
        hasPendingExternalSong = { pendingExternalSong != null },
        getCurrentPositionMs = { _currentPosition.value },
        onSyncRestoredProgress = { posMs, durMs ->
            updatePositionAndProgress(posMs, durMs)
        },
    )

    val currentQueue: StateFlow<List<Song>> get() = queueCoordinator.currentQueue
    val currentQueueIndex: StateFlow<Int> get() = queueCoordinator.currentQueueIndex
    val queueSource: StateFlow<String> get() = queueCoordinator.queueSource
    val isQueueShuffling: StateFlow<Boolean> get() = queueCoordinator.isQueueShuffling
    val queueShuffleVersion: StateFlow<Long> get() = queueCoordinator.queueShuffleVersion

    // ═══ PlaybackBridgeHost Implementation ═══
    override val application: Application get() = app
    override val isCleared: Boolean get() = cleared
    override val currentSongValue: Song? get() = _currentSong.value
    override val currentQueueValue: List<Song> get() = queueCoordinator.currentQueue.value
    override val currentPositionMs: Long get() = _currentPosition.value
    override val currentDurationMs: Long get() = _currentDuration.value
    override val repeatModeValue: Int get() = _repeatMode.value
    override val isShuffleValue: Boolean get() = _isShuffle.value
    override val favoriteSongIds: Set<Long> get() = favoriteIdsProvider()
    override val onQueueEndMode: OnQueueEndMode get() = _playbackOptions.value.onQueueEndMode
    override val pendingShuffleState: Boolean? get() = queueCoordinator.pendingShuffleState
    override val isQueuePreparing: Boolean get() = queueCoordinator.isQueuePreparing
    override val isControllerQueueDesynced: Boolean get() = queueCoordinator.controllerQueueDesynced
    override val shuffleSyncSuppressionUntilElapsedMs: Long get() = queueCoordinator.shuffleSyncSuppressionUntilMs
    override val isRepeatTogglePending: Boolean get() = repeatToggleJob?.isActive == true
    override val pendingRepeatMode: Int? get() = pendingRepeatModeInternal

    override fun hasPendingExternalSong(): Boolean = pendingExternalSong != null
    override fun consumePendingExternalSong(): Song? = pendingExternalSong.also { pendingExternalSong = null }
    override fun onPlayingChanged(playing: Boolean) {
        _isPlaying.value = playing
    }

    override fun onRepeatModeChanged(mode: Int) {
        _repeatMode.value = mode
    }

    override fun onShuffleFlagSynced(enabled: Boolean) {
        _isShuffle.value = enabled
    }

    override fun onPositionSynced(positionMs: Long, durationMs: Long) {
        val activeSong = _currentSong.value ?: return
        val resolvedDur = durationMs.takeIf { it > 0L }
            ?: activeSong.duration.takeIf { it > 0L }
            ?: _currentDuration.value
        updatePositionAndProgress(positionMs, resolvedDur)
    }

    override fun onTrackEnded(finalPositionMs: Long, durationMs: Long) {
        val activeSong = _currentSong.value ?: return
        val resolvedDur = durationMs.takeIf { it > 0L }
            ?: activeSong.duration.takeIf { it > 0L }
            ?: _currentDuration.value
        val targetPos = if (resolvedDur > 0L) resolvedDur else finalPositionMs
        updatePositionAndProgress(targetPos, resolvedDur)
    }

    override fun onQueueClearedByController() {
        bridge.clearPausedRestoreLock()
        _currentSong.value = null
        queueCoordinator.setCurrentQueueIndex(0)
        _isPlaying.value = false
        updatePositionAndProgress(0L, 0L)
    }

    override fun onTrackTransitioned(
        song: Song,
        queueIndex: Int,
        isLiked: Boolean,
        wasOptimisticMatch: Boolean,
    ) {
        _isLiked.value = isLiked
        queueCoordinator.setCurrentQueueIndex(queueIndex)
        _currentSong.value = song
        val resolvedDur = song.duration.takeIf { it > 0L } ?: _currentDuration.value
        if (wasOptimisticMatch) {
            if ((resolvedDur > 0L) && (_currentDuration.value != resolvedDur)) {
                _currentDuration.value = resolvedDur
            }
            return
        }
        updatePositionAndProgress(0L, resolvedDur)
    }

    override fun onSameTrackRepeatRewind() {
        val activeSong = _currentSong.value ?: return
        val resolvedDur = activeSong.duration.takeIf { it > 0L } ?: _currentDuration.value
        updatePositionAndProgress(0L, resolvedDur)
    }

    override fun onRestoreTransitionApplied(song: Song, queueIndex: Int, positionMs: Long?, durationMs: Long?) {
        queueCoordinator.setCurrentQueueIndex(queueIndex)
        if (song != _currentSong.value) _currentSong.value = song
        if ((positionMs != null) && (durationMs != null) && (durationMs > 0L)) {
            updatePositionAndProgress(positionMs, durationMs)
        }
    }

    override fun onPlaybackError(songTitle: String, skippedToNext: Boolean) {
        _playbackErrorEvent.value = PlaybackErrorEvent(
            id = errorEventIdCounter.getAndIncrement(),
            songTitle = songTitle,
            skippedToNext = skippedToNext,
        )
    }

    override fun onQueueEndedAdvanceRequested() {
        val nextBundle = resolveNextAlbumOrFolderQueue(
            queueSourceName = queueCoordinator.queueSource.value,
            currentQueue = queueCoordinator.currentQueue.value,
            albums = albumsProvider(),
            folders = foldersProvider(),
            allSongs = allSongsProvider(),
        ) ?: return
        playAll(
            songs = nextBundle.first,
            startIndex = 0,
            sourceName = nextBundle.second,
        )
    }

    override fun onExternalShuffleChanged(enabled: Boolean) = queueCoordinator.syncFromExternalShuffleChanged(enabled)

    override fun onExternalSongPlayRequested(song: Song) {
        playSong(song, listOf(song), sourceName = song.album)
        _openNowPlayingRequest.value = true
    }

    override fun onPostConnectRestore(controller: MediaController) {
        if (shouldPushLocalDesyncedQueueOnReconnect(
                localQueueMutationPending = queueCoordinator.localQueueMutationPending,
                hasLocalQueue = queueCoordinator.currentQueue.value.isNotEmpty(),
            )
        ) {
            queueCoordinator.resyncControllerQueue()
            return
        }
        val fastSong = _currentSong.value
        if ((controller.currentMediaItem == null) && (fastSong != null) && allSongsProvider().isEmpty()) {
            sessionRestorer.primeFastRestoredSongIfReady(fastSong, _currentPosition.value)
        } else {
            sessionRestorer.restoreIfPossible()
        }
    }

    override fun resolveSongFromMediaId(mediaId: String?, index: Int): Song? =
        queueCoordinator.resolveSongFromMediaId(mediaId, index)

    override fun recordSongPlayed(songId: Long) = onRecordSongPlayed(songId)

    // ═══ Initialization & Lifecycle ═══
    fun initialize() {
        _playbackOptions.value = PlaybackOptionsStore.loadSnapshot(prefs)
        _repeatMode.value = prefs.getInt(PREF_REPEAT_MODE, Player.REPEAT_MODE_OFF)
        _isShuffle.value = prefs.getBoolean(PREF_IS_SHUFFLE, false)
        queueCoordinator.restoreInitialPrefs()
        bridge.connect()
        sessionRestorer.hydrateOnInit()
    }

    fun onLibrarySnapshotPublished(songsById: Map<Long, Song>, allowPlaybackRestore: Boolean) {
        if (!allowPlaybackRestore && sessionRestorer.hasCompletedSessionRestore) return
        sessionRestorer.restoreIfPossible(songsById)
    }

    fun setUiVisible(visible: Boolean) = bridge.setUiVisible(visible)
    fun setNowPlayingExpanded(expanded: Boolean) = bridge.setNowPlayingExpanded(expanded)
    fun setNowPlayingTransitioning(transitioning: Boolean) {
        _isNowPlayingTransitioning.value = transitioning
    }
    fun consumeOpenNowPlayingRequest() {
        _openNowPlayingRequest.value = false
    }
    fun consumePlaybackErrorEvent() {
        _playbackErrorEvent.value = null
    }
    fun setCurrentSongLiked(liked: Boolean) {
        _isLiked.value = liked
    }

    fun updateEnrichedSongInState(enriched: Song) {
        val cur = _currentSong.value
        if (cur?.id == enriched.id) _currentSong.value = enriched.copy(instanceId = cur.instanceId)
        queueCoordinator.updateEnrichedSong(enriched)
    }

    fun applyBackupState(
        playbackOptions: PlaybackOptionsSnapshot?,
        repeatMode: Int?,
        shuffleEnabled: Boolean?,
        queueSource: String?,
        syncShuffleToService: Boolean = true,
    ) {
        playbackOptions?.let {
            _playbackOptions.value = it
            bridge.sendPlaybackOptions(it)
        }
        repeatMode?.let { mode ->
            _repeatMode.value = mode
            scope.launch(Dispatchers.Main.immediate) { mediaController?.repeatMode = mode }
        }
        shuffleEnabled?.let { enabled ->
            _isShuffle.value = enabled
            if (syncShuffleToService) {
                scope.launch(Dispatchers.Main.immediate) {
                    val curQueue = queueCoordinator.currentQueue.value
                    val origItems = if (enabled && (curQueue.size > 1)) {
                        queueCoordinator.originalQueueSnapshot.ifEmpty { curQueue }.map(::buildPlaybackMediaItem)
                    } else {
                        emptyList()
                    }
                    PlaybackServiceGateway.setPhysicalShuffleState(enabled, origItems)
                }
            }
        }
        queueSource?.let(queueCoordinator::setQueueSource)
    }

    suspend fun resolveBackupQueueSnapshot(): BackupQueueSnapshot = withContext(Dispatchers.Main.immediate) {
        val queue = queueCoordinator.currentQueue.value
        val orig = queueCoordinator.originalQueueSnapshot.ifEmpty { queue }
        val activeSong = _currentSong.value
        val resolvedIdx = if (activeSong != null) {
            queueCoordinator.findMatchingSongIndex(queue, activeSong).takeIf { it >= 0 }
                ?: queueCoordinator.currentQueueIndex.value.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
        } else {
            queueCoordinator.currentQueueIndex.value.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
        }
        val controller = mediaController
        val livePos = if ((controller != null) && (activeSong != null)) {
            bridge.resolveAccuratePositionMs(controller, expectedSongId = activeSong.id)
        } else {
            _currentPosition.value
        }
        val resolvedDur = activeSong?.duration?.takeIf { it > 0L }
            ?: controller?.duration?.takeIf { (it != C.TIME_UNSET) && (it > 0L) }
            ?: _currentDuration.value.coerceAtLeast(0L)
        val safePos = if (resolvedDur > 0L) livePos.coerceIn(0L, resolvedDur) else livePos.coerceAtLeast(0L)
        BackupQueueSnapshot(
            currentQueue = queue,
            originalQueue = orig,
            currentIndex = resolvedIdx,
            currentSong = activeSong,
            positionMs = safePos,
            durationMs = resolvedDur,
        )
    }

    suspend fun applyRestoredQueuePaused(
        queue: List<Song>,
        originalQueue: List<Song>,
        startIndex: Int,
        positionMs: Long,
        durationMs: Long,
        repeatMode: Int? = null,
        shuffleEnabled: Boolean? = null,
        queueSource: String? = null,
    ) = withContext(Dispatchers.Main.immediate) {
        if (queue.isEmpty()) return@withContext
        cancelTransientPlaybackJobs()
        bridge.clearAllGuards()
        sessionRestorer.hasCompletedSessionRestore = true
        sessionRestorer.isFastPrimedSingleTrack = false

        val assignedQueue = queueCoordinator.assignInstanceIds(queue)
        val isIdenticalOrder = (originalQueue.size == queue.size) &&
            originalQueue.indices.all { originalQueue[it].id == queue[it].id }
        val assignedOrig = if (isIdenticalOrder) {
            assignedQueue
        } else {
            queueCoordinator.alignInstanceIdsWithQueue(originalQueue, assignedQueue)
        }
        val safeIdx = startIndex.coerceIn(0, assignedQueue.lastIndex)
        val activeSong = assignedQueue[safeIdx]
        val targetRepeat = repeatMode ?: _repeatMode.value
        val targetShuffle = shuffleEnabled ?: _isShuffle.value
        val resolvedDur = activeSong.duration.takeIf { it > 0L } ?: durationMs.coerceAtLeast(0L)
        val safePos = resolveRestoredPositionMs(positionMs, resolvedDur)

        repeatMode?.let { _repeatMode.value = it }
        shuffleEnabled?.let { _isShuffle.value = it }
        queueSource?.let(queueCoordinator::setQueueSource)

        queueCoordinator.invalidateSourceCache()
        queueCoordinator.setQueueSnapshots(assignedQueue, assignedOrig, safeIdx)
        _currentSong.value = activeSong
        _isLiked.value = favoriteIdsProvider().contains(activeSong.id)
        _isPlaying.value = false
        updatePositionAndProgress(safePos, resolvedDur)
        if (safePos > 0L) {
            bridge.armPausedRestoreLock(activeSong.id, safePos)
        } else {
            bridge.clearPausedRestoreLock()
        }
        PlaybackServiceGateway.resetPersistedPosition(
            context = app,
            songId = activeSong.id,
            positionMs = safePos,
            durationMs = resolvedDur,
            commitSync = true,
        )

        val live = mediaController
        if (live != null) {
            if (live.playWhenReady || live.isPlaying) live.pause()
            queueCoordinator.launchStagedQueue(
                songs = assignedQueue,
                startIndex = safeIdx,
                startPosMs = safePos,
                targetRepeatMode = targetRepeat,
                autoPlay = false,
                shuffleEnabled = targetShuffle,
                originalSongs = if (targetShuffle) assignedOrig else emptyList(),
                armRestoreHold = safePos > 0L,
            )
        } else {
            val origItems = if (targetShuffle && (assignedOrig.size > 1)) {
                assignedOrig.map(::buildPlaybackMediaItem)
            } else {
                emptyList()
            }
            PlaybackServiceGateway.setPhysicalShuffleState(targetShuffle, origItems)
            queueCoordinator.controllerQueueDesynced = true
        }
    }

    fun release() {
        cleared = true
        queueCoordinator.release()
        sessionRestorer.cancelJobs()
        seekJob?.cancel()
        repeatToggleJob?.cancel()
        externalIntentJob?.cancel()
        bridge.releaseAndPersistPosition()
    }

    // ═══ Playback Options ═══
    private inline fun updatePlaybackOption(
        crossinline transform: (PlaybackOptionsSnapshot) -> PlaybackOptionsSnapshot,
        crossinline writePrefs: SharedPreferences.Editor.(PlaybackOptionsSnapshot) -> Unit,
    ) {
        val updated = transform(_playbackOptions.value)
        _playbackOptions.value = updated
        prefs.edit { writePrefs(updated) }
        bridge.sendPlaybackOptions(updated)
    }

    fun setSessionRestoreMode(mode: SessionRestoreMode) = updatePlaybackOption(
        transform = { it.copy(sessionRestoreMode = mode) },
        writePrefs = { putString(PREF_SESSION_RESTORE_MODE, mode.name) },
    )
    fun setTrackTapAction(action: TrackTapAction) = updatePlaybackOption(
        transform = { it.copy(trackTapAction = action) },
        writePrefs = { putString(PREF_TRACK_TAP_ACTION, action.name) },
    )
    fun setHeadsetControlsEnabled(enabled: Boolean) = updatePlaybackOption(
        transform = { it.copy(headsetControlsEnabled = enabled) },
        writePrefs = { putBoolean(PREF_HEADSET_CONTROLS_ENABLED, enabled) },
    )
    fun setAutoPlayConnectMode(mode: AutoPlayConnectMode) = updatePlaybackOption(
        transform = { it.copy(autoPlayConnectMode = mode) },
        writePrefs = {
            putString(PREF_AUTO_PLAY_CONNECT_MODE, mode.name)
            putBoolean(PREF_AUTO_PLAY_HEADSET, mode != AutoPlayConnectMode.OFF)
        },
    )
    fun setPauseOnDisconnect(enabled: Boolean) = updatePlaybackOption(
        transform = { it.copy(pauseOnDisconnect = enabled) },
        writePrefs = { putBoolean(PREF_PAUSE_ON_DISCONNECT, enabled) },
    )
    fun setKeepScreenOnMode(mode: KeepScreenOnMode) = updatePlaybackOption(
        transform = { it.copy(keepScreenOnMode = mode) },
        writePrefs = {
            putString(PREF_KEEP_SCREEN_ON_MODE, mode.name)
            putBoolean(PREF_KEEP_SCREEN_ON_PLAYER, mode != KeepScreenOnMode.OFF)
        },
    )

    // ═══ External Audio Intents ═══
    fun handleExternalAudioIntent(intent: Intent?) {
        if (intent == null) return
        if (PlaybackServiceGateway.isOpenNowPlayingIntent(intent)) {
            if (!intent.getBooleanExtra(EXTRA_HANDLED_OPEN_PLAYER, false)) {
                intent.putExtra(EXTRA_HANDLED_OPEN_PLAYER, true)
                _openNowPlayingRequest.value = true
                if ((_currentSong.value == null) && (mediaController?.currentMediaItem != null)) {
                    sessionRestorer.restoreIfPossible()
                }
            }
            return
        }
        if (intent.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        if (intent.getBooleanExtra(EXTRA_HANDLED_EXTERNAL, false)) return
        intent.putExtra(EXTRA_HANDLED_EXTERNAL, true)

        pendingExternalSong = null
        externalIntentJob?.cancel()
        externalIntentJob = scope.launch(exceptionHandler) {
            val existingSongs = allSongsProvider()
            val mediaStoreId = if ((uri.scheme == "content") && (uri.authority == "media")) {
                runCatching { ContentUris.parseId(uri) }.getOrNull()
            } else {
                null
            }
            val matched = existingSongs.find { it.contentUri == uri }
                ?: mediaStoreId?.let { id -> existingSongs.find { it.id == id } }
                ?: uri.path?.takeIf { (uri.scheme == "file") && it.isNotBlank() }?.let { path ->
                    existingSongs.find { it.path == path }
                }
            val resolvedSong = matched ?: withContext(Dispatchers.IO) { resolveExternalSongFromUri(uri) }
            ensureActive()

            if (mediaController != null) {
                playSong(resolvedSong, listOf(resolvedSong), sourceName = resolvedSong.album)
                _openNowPlayingRequest.value = true
            } else {
                val queued = queueCoordinator.assignInstanceId(resolvedSong)
                pendingExternalSong = queued
                _currentSong.value = queued
                queueCoordinator.setQueueSnapshots(listOf(queued), listOf(queued), 0)
                updatePositionAndProgress(0L, queued.duration)
                _openNowPlayingRequest.value = true
                bridge.ensureConnected()
            }
        }
    }

    // ═══ Primary Playback Actions ═══
    fun playSongFromTap(song: Song, queue: List<Song>, sourceName: String = DEFAULT_QUEUE_SOURCE) {
        when (_playbackOptions.value.trackTapAction) {
            TrackTapAction.PLAY_LIST -> playSong(song, queue, sourceName)
            TrackTapAction.INSERT_NEXT -> {
                if ((_currentSong.value != null) && queueCoordinator.currentQueue.value.isNotEmpty()) {
                    playNext(song)
                } else {
                    playSong(song, listOf(song), song.album.ifBlank { sourceName })
                }
            }
            TrackTapAction.PLAY_SINGLE -> playSong(song, listOf(song), song.album.ifBlank { sourceName })
        }
    }

    fun playSong(song: Song, queue: List<Song>, sourceName: String = DEFAULT_QUEUE_SOURCE) {
        pendingExternalSong = null
        externalIntentJob?.cancel()
        val sourceSnapshot = if (queue is MutableList<*>) queue.toList() else queue
        val shouldTurnOffShuffle = !_playbackOptions.value.keepShuffleOnTrackSelect && _isShuffle.value
        val optimisticShuffle = if (shouldTurnOffShuffle) false else null
        dispatchQueueStartAction(
            optimisticShuffle = optimisticShuffle,
            onDisconnected = { isBurst ->
                sessionRestorer.cancelJobs()
                if (!isBurst) {
                    _currentSong.value = song
                    beginOptimisticTrackReset(song)
                }
                bridge.ensureConnected(coalesceKey = PENDING_ACTION_KEY_PLAY) {
                    playSong(song, sourceSnapshot, sourceName)
                }
            },
            executeConnected = { controller ->
                executePlaySong(
                    controller = controller,
                    song = song,
                    sourceList = sourceSnapshot,
                    sourceName = sourceName,
                    forceDisableShuffle = shouldTurnOffShuffle,
                )
            },
        )
    }

    fun playSongFromQueue(song: Song) = playSongFromQueue(-1, song)

    fun playSongFromQueue(index: Int, song: Song) {
        pendingExternalSong = null
        externalIntentJob?.cancel()
        dispatchQueueStartAction(
            optimisticShuffle = null,
            onDisconnected = {
                bridge.ensureConnected(coalesceKey = PENDING_ACTION_KEY_PLAY) {
                    playSongFromQueue(index, song)
                }
            },
            executeConnected = { controller ->
                executePlaySongFromQueue(controller, index, song)
            },
        )
    }

    fun playAll(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceName: String = DEFAULT_QUEUE_SOURCE,
    ) {
        if (songs.isEmpty()) return
        pendingExternalSong = null
        externalIntentJob?.cancel()
        val sourceSnapshot = if (songs is MutableList<*>) songs.toList() else songs
        val safeStart = startIndex.coerceIn(0, sourceSnapshot.lastIndex)
        val initialSong = sourceSnapshot[safeStart]
        dispatchQueueStartAction(
            optimisticShuffle = null,
            onDisconnected = { isBurst ->
                sessionRestorer.cancelJobs()
                if (!isBurst) {
                    _currentSong.value = initialSong
                    beginOptimisticTrackReset(initialSong)
                }
                bridge.ensureConnected(coalesceKey = PENDING_ACTION_KEY_PLAY) {
                    playAll(sourceSnapshot, safeStart, sourceName)
                }
            },
            executeConnected = { controller ->
                executePlayAll(controller, sourceSnapshot, safeStart, sourceName)
            },
        )
    }

    fun shuffleAll(songs: List<Song>, sourceName: String = DEFAULT_QUEUE_SOURCE) {
        if (songs.isEmpty()) return
        pendingExternalSong = null
        externalIntentJob?.cancel()
        val sourceSnapshot = if (songs is MutableList<*>) songs.toList() else songs
        dispatchQueueStartAction(
            optimisticShuffle = true,
            onDisconnected = { isBurst ->
                sessionRestorer.cancelJobs()
                if (!isBurst) {
                    val initialSong = sourceSnapshot[Random.nextInt(sourceSnapshot.size)]
                    _currentSong.value = initialSong
                    beginOptimisticTrackReset(initialSong)
                }
                bridge.ensureConnected(coalesceKey = PENDING_ACTION_KEY_PLAY) {
                    shuffleAll(sourceSnapshot, sourceName)
                }
            },
            executeConnected = { controller ->
                executeShuffleAll(controller, sourceSnapshot, sourceName)
            },
        )
    }

    private fun elapsedSinceMarkMs(markMs: Long, nowMs: Long): Long =
        if (markMs == Long.MIN_VALUE) Long.MAX_VALUE else (nowMs - markMs).coerceAtLeast(0L)

    private fun dispatchQueueStartAction(
        optimisticShuffle: Boolean?,
        onDisconnected: (isBurst: Boolean) -> Unit,
        executeConnected: (MediaController) -> Unit,
    ) {
        val nowMs = SystemClock.elapsedRealtime()
        val delayMs = resolveQueueStartDispatchDelayMs(
            elapsedSinceLastCommitMs = elapsedSinceMarkMs(lastQueuePlayCommitElapsedMs, nowMs),
            elapsedSinceLastInteractionMs = elapsedSinceMarkMs(lastQueuePlayTapElapsedMs, nowMs),
            hasPendingBurst = (queuePlayBurstJob?.isActive == true) || queueCoordinator.isQueuePreparing,
        )
        lastQueuePlayTapElapsedMs = nowMs

        val controller = mediaController
        if (controller == null) {
            queuePlayBurstSeq.incrementAndGet()
            queuePlayBurstJob?.cancel()
            queuePlayBurstJob = null
            if (optimisticShuffle != null) _isShuffle.value = optimisticShuffle
            _isPlaying.value = true
            onDisconnected(delayMs > 0L)
            return
        }
        cancelTransientPlaybackJobs()
        val seq = queuePlayBurstSeq.incrementAndGet()
        if (delayMs <= 0L) {
            lastQueuePlayCommitElapsedMs = nowMs
            executeConnected(controller)
            return
        }
        if (optimisticShuffle != null) _isShuffle.value = optimisticShuffle
        _isPlaying.value = true
        queuePlayBurstJob = scope.launch(exceptionHandler) {
            delay(delayMs.milliseconds)
            ensureActive()
            if (queuePlayBurstSeq.get() != seq) return@launch
            val liveController = mediaController ?: run {
                onDisconnected(false)
                return@launch
            }
            lastQueuePlayCommitElapsedMs = SystemClock.elapsedRealtime()
            executeConnected(liveController)
        }
    }

    private fun executePlaySong(
        controller: MediaController,
        song: Song,
        sourceList: List<Song>,
        sourceName: String,
        forceDisableShuffle: Boolean,
    ) {
        PerfTrace.section("PD:VM:PlaySong") {
            bridge.resetPlaybackErrors()
            val turnedOffShuffle = forceDisableShuffle || (!_playbackOptions.value.keepShuffleOnTrackSelect && _isShuffle.value)
            if (turnedOffShuffle) {
                _isShuffle.value = false
                prefs.edit { putBoolean(PREF_IS_SHUFFLE, false) }
                PlaybackServiceGateway.setPhysicalShuffleState(enabled = false, originalMediaItems = emptyList())
            }
            onRecordSongPlayed(song.id)

            val resolvedSource = sourceList.ifEmpty { listOf(song) }
            val reusableIdx = if (!turnedOffShuffle) {
                queueCoordinator.canReuseQueueOnPlay(song, resolvedSource, sourceName, controller, _isShuffle.value)
            } else {
                -1
            }
            if (reusableIdx >= 0) {
                queueCoordinator.controllerQueueDesynced = false
                playFromQueueInternal(controller, queueCoordinator.currentQueue.value[reusableIdx], reusableIdx)
                return@section
            }

            queueCoordinator.controllerQueueDesynced = false
            queueCoordinator.cacheSourceRef(resolvedSource, 0L)
            queueCoordinator.setQueueSource(sourceName)
            prefs.edit { putString(PREF_QUEUE_SOURCE, sourceName) }

            val roughIndex = queueCoordinator.findMatchingSongIndex(resolvedSource, song)
            val normalizedSource = if (roughIndex >= 0) resolvedSource else listOf(song) + resolvedSource
            val targetIdx = if (roughIndex >= 0) roughIndex else 0
            val shuffleActive = _isShuffle.value && (normalizedSource.size > 1)
            startQueuePlayback(controller, normalizedSource, targetIdx, shuffleActive)
        }
    }

    private fun executePlaySongFromQueue(
        controller: MediaController,
        index: Int,
        song: Song,
    ) {
        val needsResync = queueCoordinator.isQueuePreparing || queueCoordinator.controllerQueueDesynced
        bridge.resetPlaybackErrors()

        val queue = queueCoordinator.currentQueue.value
        val targetIndex = if ((index in queue.indices) && isSameSongInstance(queue[index], song)) {
            index
        } else {
            queueCoordinator.findMatchingSongIndex(queue, song)
        }
        if (targetIndex < 0) {
            if (needsResync) {
                queueCoordinator.controllerQueueDesynced = true
                queueCoordinator.resyncControllerQueue()
            }
            return
        }
        val selectedSong = queue[targetIndex]
        val previousSong = _currentSong.value
        queueCoordinator.setCurrentQueueIndex(targetIndex)
        _currentSong.value = selectedSong
        onRecordSongPlayed(selectedSong.id)

        if (needsResync) {
            beginOptimisticTrackReset(selectedSong, previous = previousSong)
            _isPlaying.value = true
            queueCoordinator.controllerQueueDesynced = true
            queueCoordinator.resyncControllerQueue(startPosMs = 0L)
            return
        }
        playFromQueueInternal(controller, selectedSong, targetIndex)
    }

    private fun executePlayAll(
        controller: MediaController,
        songs: List<Song>,
        safeStart: Int,
        sourceName: String,
    ) {
        val initialSong = songs[safeStart]
        queueCoordinator.cacheSourceRef(songs, 0L)
        bridge.resetPlaybackErrors()
        queueCoordinator.controllerQueueDesynced = false
        queueCoordinator.setQueueSource(sourceName)
        prefs.edit { putString(PREF_QUEUE_SOURCE, sourceName) }
        onRecordSongPlayed(initialSong.id)
        startQueuePlayback(controller, songs, safeStart, _isShuffle.value && (songs.size > 1))
    }

    private fun executeShuffleAll(
        controller: MediaController,
        songs: List<Song>,
        sourceName: String,
    ) {
        queueCoordinator.cacheSourceRef(songs, 0L)
        val firstIdx = Random.nextInt(songs.size)
        val initialSong = songs[firstIdx]
        bridge.resetPlaybackErrors()
        queueCoordinator.controllerQueueDesynced = false
        queueCoordinator.setQueueSource(sourceName)
        _isShuffle.value = true
        prefs.edit {
            putString(PREF_QUEUE_SOURCE, sourceName)
            putBoolean(PREF_IS_SHUFFLE, true)
        }
        onRecordSongPlayed(initialSong.id)
        startQueuePlayback(controller, songs, firstIdx, songs.size > 1)
    }

    // ═══ Transport Controls ═══
    fun togglePlayPause() {
        val controller = mediaController ?: run {
            bridge.ensureConnected(coalesceKey = PENDING_ACTION_KEY_PLAY) { togglePlayPause() }
            return
        }
        val activeSong = _currentSong.value
        when {
            shouldPauseOnTogglePlayPause(
                isPlaying = controller.isPlaying,
                playWhenReady = controller.playWhenReady,
                playbackState = controller.playbackState,
                isFadingOut = PlaybackServiceGateway.isFadingOut(),
            ) -> {
                val dur = _currentDuration.value.takeIf { it > 0L }
                    ?: controller.duration.takeIf { it > 0L }
                    ?: 0L
                val persistedPos = bridge.persistCurrentPositionToService(controller, expectedSongId = activeSong?.id)
                if (_playbackOptions.value.fadeOnPlayPause) {
                    bridge.armPendingPauseGuard()
                } else {
                    bridge.clearPendingPauseGuard()
                }
                controller.pause()
                _isPlaying.value = false
                if (shouldAcceptControllerPositionUpdate(persistedPos, controller.playbackState, _currentPosition.value)) {
                    if (dur > 0L) {
                        updatePositionAndProgress(persistedPos, dur)
                    } else if (persistedPos >= 0L) {
                        _currentPosition.value = persistedPos
                    }
                }
                bridge.stopAnchorSync()
            }
            (controller.currentMediaItem == null) && (activeSong != null) -> {
                sessionRestorer.cancelJobs()
                bridge.clearPausedRestoreLock()
                val savedSongId = prefs.getLong(PREF_LAST_SONG_ID, -1L)
                val savedFallback = if (savedSongId == activeSong.id) prefs.getLong(PREF_LAST_POSITION_MS, 0L) else 0L
                val restoreDur = activeSong.duration.takeIf { it > 0L } ?: _currentDuration.value
                val restorePos = resolveRestoredPositionMs(
                    savedPosMs = _currentPosition.value.takeIf { it > 0L } ?: savedFallback,
                    durationMs = restoreDur,
                )
                if (restorePos > 0L) {
                    bridge.armPendingSeek(restorePos, RESTORE_SEEK_HOLD_MS, isRestore = true)
                    bridge.clearPendingPauseGuard()
                    val queueSnapshot = queueCoordinator.currentQueue.value
                    val idx = queueCoordinator.findMatchingSongIndex(queueSnapshot, activeSong)
                    if (idx >= 0) {
                        queueCoordinator.launchStagedQueue(
                            songs = queueSnapshot,
                            startIndex = idx,
                            startPosMs = restorePos,
                            targetRepeatMode = _repeatMode.value,
                            autoPlay = true,
                            shuffleEnabled = _isShuffle.value,
                            originalSongs = queueCoordinator.originalQueueSnapshot,
                            armRestoreHold = true,
                        )
                    } else {
                        sessionRestorer.isFastPrimedSingleTrack = true
                        queueCoordinator.controllerQueueDesynced = true
                        controller.setMediaItems(listOf(buildPlaybackMediaItem(activeSong)), 0, restorePos)
                        controller.repeatMode = _repeatMode.value
                        controller.prepare()
                        controller.play()
                        bridge.startAnchorSync()
                    }
                    _isPlaying.value = true
                    updatePositionAndProgress(restorePos, restoreDur)
                } else {
                    val targetQueue = queueCoordinator.currentQueue.value.ifEmpty { allSongsProvider() }
                    playSong(activeSong, targetQueue, sourceName = queueCoordinator.queueSource.value)
                }
            }
            (controller.currentMediaItem == null) && (activeSong == null) -> {
                val targetQueue = queueCoordinator.currentQueue.value.ifEmpty { allSongsProvider() }
                targetQueue.firstOrNull()?.let { firstSong ->
                    playSong(firstSong, targetQueue, sourceName = queueCoordinator.queueSource.value)
                }
            }
            else -> {
                val lockedPos = if (bridge.isPausedRestoreLockActiveFor(activeSong?.id, controller)) {
                    bridge.pausedRestoreLockPositionMs
                } else {
                    -1L
                }
                bridge.clearPausedRestoreLock()
                when (controller.playbackState) {
                    Player.STATE_IDLE -> {
                        val restorePos = (if (lockedPos > 0L) lockedPos else _currentPosition.value).coerceAtLeast(0L)
                        if (restorePos > 0L) bridge.armPendingSeek(restorePos, RESTORE_SEEK_HOLD_MS, isRestore = true)
                        controller.prepare()
                        controller.seekTo(restorePos)
                    }
                    Player.STATE_ENDED -> {
                        val firstSong = queueCoordinator.currentQueue.value.firstOrNull()
                        val prevSong = _currentSong.value
                        if ((queueCoordinator.controllerQueueDesynced || sessionRestorer.isFastPrimedSingleTrack) &&
                            (firstSong != null)
                        ) {
                            queueCoordinator.setCurrentQueueIndex(0)
                            _currentSong.value = firstSong
                            beginOptimisticTrackReset(firstSong, previous = prevSong, playing = true)
                            onRecordSongPlayed(firstSong.id)
                            _isPlaying.value = true
                            queueCoordinator.resyncControllerQueue(startPosMs = 0L, forceAutoPlay = true)
                            return
                        }
                        if (firstSong != null) {
                            queueCoordinator.setCurrentQueueIndex(0)
                            _currentSong.value = firstSong
                            beginOptimisticTrackReset(
                                target = firstSong,
                                armPendingGuard = controller.currentMediaItemIndex != 0,
                                previous = prevSong,
                                playing = true,
                            )
                            onRecordSongPlayed(firstSong.id)
                        }
                        controller.seekTo(0, 0L)
                    }
                    else -> {
                        if (lockedPos > 0L) {
                            val livePos = bridge.resolveAccuratePositionMs(controller, expectedSongId = activeSong?.id)
                            if (shouldReseekLockedRestorePositionOnResume(lockedPos, livePos)) {
                                bridge.armPendingSeek(lockedPos, RESTORE_SEEK_HOLD_MS, isRestore = true)
                                PlaybackServiceGateway.resetLivePositionClock()
                                controller.seekTo(lockedPos)
                            }
                        }
                    }
                }
                bridge.clearPendingPauseGuard()
                controller.play()
                _isPlaying.value = true
                if (activeSong != null) {
                    val resumeDur = activeSong.duration.takeIf { it > 0L } ?: _currentDuration.value
                    val resumePos = if (lockedPos > 0L) lockedPos else _currentPosition.value
                    updatePositionAndProgress(resumePos, resumeDur)
                }
                bridge.startAnchorSync()
            }
        }
    }

    fun stopAndReset() {
        cancelTransientPlaybackJobs()
        bridge.clearAllGuards()
        lastPreviousResetElapsedMs = 0L
        lastPreviousResetSongId = -1L

        mediaController?.let { controller ->
            controller.pause()
            if (controller.currentMediaItem != null) controller.seekTo(0L)
            controller.stop()
        }
        _isPlaying.value = false
        val activeSong = _currentSong.value
        val activeDur = activeSong?.duration?.takeIf { it > 0L } ?: _currentDuration.value
        updatePositionAndProgress(0L, if (activeSong != null) activeDur else 0L)
        bridge.stopAnchorSync()
        PlaybackServiceGateway.resetPersistedPosition(context = app, songId = activeSong?.id, positionMs = 0L)
    }

    fun skipNext() {
        lastPreviousResetElapsedMs = 0L
        lastPreviousResetSongId = -1L
        skipTrack(forward = true)
    }

    fun skipPrevious() {
        val controller = mediaController ?: run {
            bridge.ensureConnected(coalesceKey = PENDING_ACTION_KEY_PLAY) { skipPrevious() }
            return
        }
        val activeSong = _currentSong.value
        val activeSongId = activeSong?.id ?: -1L
        val now = SystemClock.elapsedRealtime()
        val isRapidSkipping = (seekJob?.isActive == true) || (bridge.pendingTrackMediaId != null)
        val isSecondTap = (lastPreviousResetSongId == activeSongId) &&
            ((now - lastPreviousResetElapsedMs) <= PREVIOUS_DOUBLE_TAP_WINDOW_MS)

        if (!isRapidSkipping && !isSecondTap) {
            val currentPosMs = if (bridge.isPausedRestoreLockActiveFor(activeSongId.takeIf { it > 0L }, controller)) {
                bridge.pausedRestoreLockPositionMs
            } else if (controller.playbackState == Player.STATE_IDLE) {
                _currentPosition.value
            } else {
                bridge.resolveAccuratePositionMs(controller, expectedSongId = activeSongId.takeIf { it > 0L })
            }
            if (currentPosMs > PREVIOUS_RESTART_THRESHOLD_MS) {
                seekJob?.cancel()
                seekJob = null
                bridge.clearPausedRestoreLock()
                if ((controller.playbackState == Player.STATE_IDLE) && (controller.currentMediaItem != null)) {
                    controller.prepare()
                }
                val seekSeq = PlaybackServiceGateway.beginUserSeek(activeSongId.takeIf { it > 0L }, 0L)
                bridge.armPendingSeek(0L, SEEK_OPTIMISTIC_HOLD_MS, isRestore = false, seekSeq = seekSeq)
                controller.seekTo(0L)
                if (activeSong != null) {
                    val dur = activeSong.duration.takeIf { it > 0L } ?: _currentDuration.value
                    updatePositionAndProgress(0L, dur)
                }
                PlaybackServiceGateway.resetPersistedPosition(
                    context = app,
                    songId = activeSongId.takeIf { it > 0L },
                    positionMs = 0L,
                )
                lastPreviousResetElapsedMs = now
                lastPreviousResetSongId = activeSongId
                return
            }
        }
        lastPreviousResetElapsedMs = 0L
        lastPreviousResetSongId = -1L
        skipTrack(forward = false)
    }

    fun seekToProgress(progress: Float) {
        if (!progress.isFinite()) return
        val controller = mediaController ?: run {
            bridge.ensureConnected(coalesceKey = PENDING_ACTION_KEY_SEEK) { seekToProgress(progress) }
            return
        }
        val dur = controller.duration.takeIf { it > 0L } ?: _currentDuration.value
        if (dur <= 0L) return
        seekToTargetMs(controller, (dur * progress.coerceIn(0f, 1f)).toLong(), dur)
    }

    fun seekToPositionMs(positionMs: Long) {
        val controller = mediaController ?: run {
            bridge.ensureConnected(coalesceKey = PENDING_ACTION_KEY_SEEK) { seekToPositionMs(positionMs) }
            return
        }
        val dur = controller.duration.takeIf { it > 0L } ?: _currentDuration.value
        if (dur <= 0L) return
        seekToTargetMs(controller, positionMs, dur)
    }

    fun toggleRepeat() {
        val controller = mediaController ?: run {
            bridge.ensureConnected { toggleRepeat() }
            return
        }
        val baseMode = pendingRepeatModeInternal ?: _repeatMode.value
        val nextMode = nextRepeatMode(baseMode)
        _repeatMode.value = nextMode
        pendingRepeatModeInternal = nextMode

        val dur = controller.duration.takeIf { it > 0L } ?: _currentDuration.value
        val delayMs = if (controller.isPlaying && (dur > 0L)) {
            val pos = bridge.resolveAccuratePositionMs(controller)
            ((dur - pos).coerceAtLeast(0L) - REPEAT_EOS_SAFETY_MARGIN_MS).coerceIn(0L, REPEAT_COALESCE_MS)
        } else {
            REPEAT_COALESCE_MS
        }
        repeatToggleJob?.cancel()
        repeatToggleJob = scope.launch(exceptionHandler) {
            try {
                if (delayMs > 0L) delay(delayMs.milliseconds)
                ensureActive()
                val targetMode = pendingRepeatModeInternal ?: nextMode
                pendingRepeatModeInternal = null
                val live = mediaController ?: return@launch
                if (live.repeatMode != targetMode) live.repeatMode = targetMode
            } finally {
                if (pendingRepeatModeInternal == nextMode) pendingRepeatModeInternal = null
            }
        }
    }

    // ═══ Delegated Queue & Timer APIs ═══
    fun toggleShuffle() = queueCoordinator.toggleShuffle()
    fun reorderQueue(fromIndex: Int, toIndex: Int) = queueCoordinator.reorderQueueMoves(listOf(fromIndex to toIndex))
    fun reorderQueueMoves(moves: List<Pair<Int, Int>>) = queueCoordinator.reorderQueueMoves(moves)
    fun playNext(song: Song) = queueCoordinator.playNext(song)
    fun addToQueue(song: Song) = queueCoordinator.addToQueue(song)
    fun addSongsToQueue(songs: List<Song>, sourceName: String? = null): Int =
        queueCoordinator.addSongsToQueue(songs, sourceName)
    fun removeFromQueue(song: Song) {
        val idx = queueCoordinator.findMatchingSongIndex(queueCoordinator.currentQueue.value, song)
        if (idx >= 0) queueCoordinator.removeFromQueue(idx)
    }
    fun removeFromQueue(index: Int) = queueCoordinator.removeFromQueue(index)
    fun removeAllOccurrencesFromQueue(songId: Long) = queueCoordinator.removeSongsMatching { it.id == songId }
    fun removeSongsMatching(predicate: (Song) -> Boolean) = queueCoordinator.removeSongsMatching(predicate)

    fun setSleepTimer(minutes: Int) {
        if (minutes <= 0) {
            val mode = if (minutes == SLEEP_TIMER_END_OF_TRACK) SLEEP_TIMER_END_OF_TRACK.toLong() else 0L
            bridge.sendSleepTimer(modeOrSeconds = mode, targetEpochMs = 0L)
            return
        }
        val totalSeconds = minutes * 60L
        bridge.sendSleepTimer(
            modeOrSeconds = totalSeconds.coerceAtLeast(1L),
            targetEpochMs = System.currentTimeMillis() + (totalSeconds * 1_000L),
        )
    }

    fun setSleepTimerUntil(hour: Int, minute: Int): Long {
        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (!after(now)) add(Calendar.DAY_OF_YEAR, 1)
        }
        val deltaSec = ((target.timeInMillis - now.timeInMillis + 999L) / 1_000L).coerceAtLeast(1L)
        bridge.sendSleepTimer(modeOrSeconds = deltaSec, targetEpochMs = target.timeInMillis)
        return deltaSec
    }

    // ═══ Internal Playback & Timeline Helpers ═══
    private fun startQueuePlayback(
        controller: MediaController,
        sourceList: List<Song>,
        targetIndex: Int,
        shuffleActive: Boolean,
    ) {
        if (sourceList.size > LARGE_QUEUE_ASYNC_THRESHOLD) {
            val optimistic = queueCoordinator.assignInstanceId(sourceList[targetIndex])
            _currentSong.value = optimistic
            beginOptimisticTrackReset(optimistic)
            _isPlaying.value = true
            queueCoordinator.launchQueuePlayAsync(sourceList, targetIndex, shuffleActive, optimistic)
            return
        }
        val songsToPlay = queueCoordinator.assignInstanceIds(sourceList)
        val targetSong = songsToPlay[targetIndex]
        queueCoordinator.setQueueSnapshots(songsToPlay, songsToPlay, targetIndex)
        queueCoordinator.saveQueueToPrefs()
        _currentSong.value = targetSong
        beginOptimisticTrackReset(targetSong)
        _isPlaying.value = true

        PlaybackServiceGateway.setPhysicalShuffleState(_isShuffle.value, emptyList())
        controller.setMediaItems(songsToPlay.map(::buildPlaybackMediaItem), targetIndex, 0L)
        controller.repeatMode = _repeatMode.value
        controller.prepare()
        bridge.clearPendingPauseGuard()
        controller.play()
        bridge.startAnchorSync()
    }

    private fun playFromQueueInternal(controller: MediaController, targetSong: Song, queueIndex: Int) {
        val prevSong = _currentSong.value
        queueCoordinator.setCurrentQueueIndex(queueIndex)
        _currentSong.value = targetSong
        val verifiedIdx = resolveVerifiedControllerIndex(
            targetMediaId = formatUniqueMediaId(targetSong),
            preferredIndex = queueIndex,
            itemCount = controller.mediaItemCount,
            mediaIdAt = { controller.getMediaItemAt(it).mediaId },
        )
        if (verifiedIdx < 0) {
            beginOptimisticTrackReset(targetSong, previous = prevSong)
            _isPlaying.value = true
            queueCoordinator.controllerQueueDesynced = true
            queueCoordinator.resyncControllerQueue(startPosMs = 0L)
            return
        }
        val isRestartingSameItem = verifiedIdx == controller.currentMediaItemIndex
        beginOptimisticTrackReset(targetSong, armPendingGuard = !isRestartingSameItem, previous = prevSong)
        if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
        controller.seekToDefaultPosition(verifiedIdx)
        if (!controller.isPlaying) {
            bridge.clearPendingPauseGuard()
            controller.play()
        }
        _isPlaying.value = true
        bridge.startAnchorSync()
    }

    private fun skipTrack(forward: Boolean) {
        val controller = mediaController ?: run {
            bridge.ensureConnected(coalesceKey = PENDING_ACTION_KEY_PLAY) { skipTrack(forward) }
            return
        }
        val queue = queueCoordinator.currentQueue.value
        if (queue.isEmpty()) return

        val current = _currentSong.value
        val isStaged = queueCoordinator.controllerQueueDesynced || queueCoordinator.isQueuePreparing
        val hasPending = (seekJob?.isActive == true) || (bridge.pendingTrackMediaId != null)
        val currentIdx = resolveSkipBaseIndex(
            queueSize = queue.size,
            isStaged = isStaged,
            hasPendingOptimisticSkip = hasPending,
            controllerIndex = controller.currentMediaItemIndex,
            optimisticIndex = queueCoordinator.currentQueueIndex.value,
            currentSongId = current?.id,
            currentInstanceId = current?.instanceId ?: 0L,
            idAt = { queue[it].id },
            instanceIdAt = { queue[it].instanceId },
        )
        val targetQueueIdx = resolveLinearTargetIndex(currentIdx, queue.size, forward)
        val targetSong = queue.getOrNull(targetQueueIdx)
        if (targetSong != null) {
            queueCoordinator.setCurrentQueueIndex(targetQueueIdx)
            _currentSong.value = targetSong
            beginOptimisticTrackReset(targetSong, armPendingGuard = queue.size > 1, previous = current)
        } else {
            bridge.stopAnchorSync()
        }

        seekJob?.cancel()
        seekJob = scope.launch(exceptionHandler) {
            delay(SKIP_DEBOUNCE_MS.milliseconds)
            val c = mediaController ?: run {
                bridge.clearPendingTrack()
                return@launch
            }
            try {
                val shouldContinuePlaying = c.isPlaying ||
                    (c.playWhenReady && (c.playbackState != Player.STATE_ENDED) && (c.playbackState != Player.STATE_IDLE)) ||
                    _isPlaying.value

                if (queueCoordinator.controllerQueueDesynced && (targetSong != null)) {
                    val targetMediaId = formatUniqueMediaId(targetSong)
                    val stagedIdx = (0 until c.mediaItemCount).firstOrNull { c.getMediaItemAt(it).mediaId == targetMediaId }
                    if (shouldSeekDirectlyInStagedWindow(stagedIdx, c.mediaItemCount)) {
                        c.seekToDefaultPosition(stagedIdx!!)
                    } else {
                        _isPlaying.value = shouldContinuePlaying
                        queueCoordinator.resyncControllerQueue(startPosMs = 0L, forceAutoPlay = shouldContinuePlaying)
                        return@launch
                    }
                } else {
                    val latestQueue = queueCoordinator.currentQueue.value
                    val targetIndex = targetQueueIdx.takeIf { idx ->
                        (targetSong != null) && (idx in latestQueue.indices) && (latestQueue[idx].instanceId == targetSong.instanceId)
                    } ?: targetSong?.let { queueCoordinator.findMatchingSongIndex(latestQueue, it) }
                        ?: if (forward) (currentIdx + 1).coerceAtMost(c.mediaItemCount - 1) else (currentIdx - 1).coerceAtLeast(0)

                    val verifiedIndex = if (targetSong != null) {
                        resolveVerifiedControllerIndex(
                            targetMediaId = formatUniqueMediaId(targetSong),
                            preferredIndex = targetIndex,
                            itemCount = c.mediaItemCount,
                            mediaIdAt = { c.getMediaItemAt(it).mediaId },
                        )
                    } else {
                        targetIndex.takeIf { it in 0 until c.mediaItemCount } ?: -1
                    }
                    if (verifiedIndex in 0 until c.mediaItemCount) {
                        c.seekToDefaultPosition(verifiedIndex)
                    } else if (targetSong != null) {
                        _isPlaying.value = shouldContinuePlaying
                        queueCoordinator.controllerQueueDesynced = true
                        queueCoordinator.resyncControllerQueue(startPosMs = 0L, forceAutoPlay = shouldContinuePlaying)
                        return@launch
                    } else if (forward && c.hasNextMediaItem()) {
                        c.seekToNextMediaItem()
                    } else if (!forward && c.hasPreviousMediaItem()) {
                        c.seekToPreviousMediaItem()
                    }
                }

                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                if (shouldContinuePlaying) {
                    bridge.clearPendingPauseGuard()
                    if (!c.isPlaying) {
                        c.play()
                        _isPlaying.value = true
                    }
                    bridge.startAnchorSync()
                } else {
                    if (c.playWhenReady || c.isPlaying) c.pause()
                    _isPlaying.value = false
                    bridge.stopAnchorSync()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                bridge.clearPendingTrack()
                PDLog.w(PDLog.UI, "SKIP_TRACK_ERR", "err=${e.message}", e)
            }
        }
    }

    private fun seekToTargetMs(controller: MediaController, requestedMs: Long, dur: Long) {
        seekJob?.cancel()
        seekJob = null
        bridge.clearPendingTrack()
        bridge.clearPausedRestoreLock()
        if ((controller.playbackState == Player.STATE_IDLE) && (controller.currentMediaItem != null)) {
            controller.prepare()
        }
        val targetMs = clampSeekTargetMs(requestedMs, dur)
        val activeSong = _currentSong.value
        val seekSeq = PlaybackServiceGateway.beginUserSeek(activeSong?.id, targetMs)
        bridge.armPendingSeek(targetMs, SEEK_OPTIMISTIC_HOLD_MS, isRestore = false, seekSeq = seekSeq)
        controller.seekTo(targetMs)
        updatePositionAndProgress(targetMs, dur)
    }

    private fun updatePositionAndProgress(positionMs: Long, durationMs: Long) {
        val safeDur = durationMs.coerceAtLeast(0L)
        val safePos = if (safeDur > 0L) positionMs.coerceIn(0L, safeDur) else positionMs.coerceAtLeast(0L)
        if (_currentPosition.value != safePos) _currentPosition.value = safePos
        if ((safeDur > 0L) && (_currentDuration.value != safeDur)) _currentDuration.value = safeDur
        val frac = if (safeDur > 0L) (safePos.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f) else 0f
        if (_playbackProgress.value != frac) _playbackProgress.value = frac
    }

    private fun beginOptimisticTrackReset(
        target: Song,
        armPendingGuard: Boolean = true,
        previous: Song? = _currentSong.value,
        playing: Boolean = _isPlaying.value,
    ) {
        bridge.clearPendingPauseGuard()
        bridge.clearPausedRestoreLock()
        PlaybackServiceGateway.resetLivePositionClock()
        if (armPendingGuard) {
            val prevMediaId = previous?.takeIf { !isSameSongInstance(it, target) }?.let(::formatUniqueMediaId)
            bridge.armPendingTrack(formatUniqueMediaId(target), previousMediaId = prevMediaId)
        } else {
            bridge.clearPendingTrack()
        }
        bridge.armPendingSeek(0L, OPTIMISTIC_RESET_WINDOW_MS, isRestore = false)
        _isLiked.value = favoriteIdsProvider().contains(target.id)
        if (playing != _isPlaying.value) _isPlaying.value = playing
        bridge.stopAnchorSync()
        updatePositionAndProgress(0L, target.duration)
    }

    private fun cancelTransientPlaybackJobs() {
        sessionRestorer.cancelJobs()
        seekJob?.cancel()
        seekJob = null
        queuePlayBurstSeq.incrementAndGet()
        queuePlayBurstJob?.cancel()
        queuePlayBurstJob = null
        queueCoordinator.cancelTransientPrep()
    }

    private fun resolveExternalSongFromUri(uri: Uri): Song {
        var displayName: String? = null
        if (uri.scheme == "content") {
            runCatching {
                app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val col = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (col >= 0) displayName = c.getString(col)
                    }
                }
            }
        }
        val fallbackName = (displayName ?: uri.lastPathSegment?.substringAfterLast('/'))
            ?.substringBeforeLast('.')
            ?.takeIf { it.isNotBlank() }
            ?: EXTERNAL_TRACK_FALLBACK_TITLE

        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var duration = 0L
        val mmr = MediaMetadataRetriever()
        fun readFields() {
            title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()
            artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()
            album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()
            duration = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        }
        try {
            mmr.setDataSource(app, uri)
            readFields()
        } catch (_: Exception) {
            if ((uri.scheme == "file") && !uri.path.isNullOrBlank()) {
                runCatching {
                    mmr.setDataSource(uri.path)
                    readFields()
                }
            }
        } finally {
            runCatching { mmr.release() }
        }

        val uriPath = if (uri.scheme == "file") uri.path.orEmpty() else ""
        val mimeType = runCatching { app.contentResolver.getType(uri) }.getOrNull()
        if (AiffMetadataHelper.isAiffExtensionOrMime(displayName ?: uriPath, mimeType) &&
            ((duration <= 0L) || title.isNullOrBlank() || artist.isNullOrBlank() || album.isNullOrBlank())
        ) {
            AiffMetadataHelper.readMetadataFromUri(app, uri)?.let { meta ->
                if (title.isNullOrBlank()) title = meta.title
                if (artist.isNullOrBlank()) artist = meta.artist
                if (album.isNullOrBlank()) album = meta.album
                if ((duration <= 0L) && (meta.durationMs > 0L)) duration = meta.durationMs
            }
        }
        return Song(
            id = computeStableSyntheticSongId("external://$uri"),
            title = title?.takeIf { it.isNotBlank() } ?: fallbackName,
            artist = artist?.takeIf { it.isNotBlank() } ?: UNKNOWN_ARTIST_FALLBACK,
            album = album?.takeIf { it.isNotBlank() } ?: UNKNOWN_ALBUM_FALLBACK,
            duration = duration,
            contentUri = uri,
            albumArtUri = uri,
            path = uriPath,
        )
    }
}
