/** PlaybackSessionLibrary — MediaLibrarySession callback, headset media buttons, and SystemUI Media Resumption. */
@file:androidx.annotation.OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.view.KeyEvent
import android.view.ViewConfiguration
import androidx.core.graphics.scale
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.database.MusicDbHelper

import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot
import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
internal const val MEDIA_LIBRARY_ROOT_ID = "playdepth_root"
internal const val MEDIA_LIBRARY_RECENT_ROOT_ID = "playdepth_recent"
internal const val MEDIA_LIBRARY_EMPTY_ROOT_ID = "playdepth_empty"
internal const val SYSTEM_UI_PACKAGE = "com.android.systemui"
private const val RESUMPTION_ART_JPEG_QUALITY = 88
private const val RESUMPTION_ART_MAX_DIM_PX = 512

// ═══ Pure Resumption Models & Helpers ═══
internal data class ResumptionSingleTrack(
    val song: Song,
    val startPositionMs: Long,
)

internal fun shouldFallbackToResumptionQueueOnSetMediaItems(
    isEmpty: Boolean,
    allItemsHaveResolvableUri: Boolean,
): Boolean = !isEmpty && !allItemsHaveResolvableUri

internal data class ResumptionStart(
    val startIndex: Int,
    val startPositionMs: Long,
)

internal data class ResumptionCompletion(
    val status: Int,
    val percentage: Double,
)

internal data class ResumptionQueueData(
    val songs: List<Song>,
    val mediaItems: List<MediaItem>,
    val startIndex: Int,
    val startPositionMs: Long,
    val repeatMode: Int,
    val shuffleEnabled: Boolean,
    val originalMediaItems: List<MediaItem> = emptyList(),
)

internal fun isTrustedResumptionClient(
    isOwnApp: Boolean,
    isNotificationController: Boolean,
    isTrusted: Boolean,
    packageName: String,
): Boolean = isOwnApp || isNotificationController || isTrusted || (packageName == SYSTEM_UI_PACKAGE)

internal fun resolveLibraryRootId(
    isTrustedClient: Boolean,
    isRecentRequest: Boolean,
): String = when {
    !isTrustedClient -> MEDIA_LIBRARY_EMPTY_ROOT_ID
    isRecentRequest -> MEDIA_LIBRARY_RECENT_ROOT_ID
    else -> MEDIA_LIBRARY_ROOT_ID
}

internal fun resolveResumptionStart(
    songIds: List<Long>,
    durationsMs: List<Long>,
    savedSongId: Long,
    savedPositionMs: Long,
): ResumptionStart {
    if (songIds.isEmpty()) return ResumptionStart(startIndex = 0, startPositionMs = 0L)
    val startIndex = if (savedSongId != -1L) {
        songIds.indexOfFirst { it == savedSongId }.coerceAtLeast(0)
    } else {
        0
    }
    val safeSavedPos = savedPositionMs.coerceAtLeast(0L)
    val startPositionMs = if (savedSongId == songIds[startIndex]) {
        val duration = durationsMs.getOrElse(startIndex) { 0L }
        if (duration > 0L) safeSavedPos.coerceAtMost(duration) else safeSavedPos
    } else {
        0L
    }
    return ResumptionStart(startIndex = startIndex, startPositionMs = startPositionMs)
}

internal fun computeResumptionCompletion(
    positionMs: Long,
    durationMs: Long,
): ResumptionCompletion {
    if ((durationMs <= 0L) || (positionMs <= 0L)) {
        return ResumptionCompletion(
            status = MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED,
            percentage = 0.0,
        )
    }
    val ratio = (positionMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
    val status = if (ratio >= 0.99) {
        MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
    } else {
        MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
    }
    return ResumptionCompletion(status = status, percentage = ratio)
}

// ═══ MediaLibrarySession Callback & Resumption Engine ═══
internal class PlaybackSessionLibrary(
    private val context: Context,
    private val serviceScope: CoroutineScope,
    private val playbackHandler: Handler,
    private val notificationManager: PlaybackNotificationManager,
    private val getOptions: () -> PlaybackOptionsSnapshot,
    private val getPlayer: () -> ExoPlayer?,
    private val getSessionPlayer: () -> PlaybackSessionPlayer?,
    private val applySleepTimer: (modeOrSeconds: Long, targetEpochMs: Long) -> Unit,
    private val reloadPlaybackOptions: () -> Unit,
    private val onResumptionStateApplied: (
        repeatMode: Int,
        shuffleEnabled: Boolean,
        originalMediaItems: List<MediaItem>,
    ) -> Unit = { _, _, _ -> },
    private val isServiceDestroyed: () -> Boolean,
) : MediaLibraryService.MediaLibrarySession.Callback {

    private val headsetTapDetector = HeadsetButtonTapDetector(
        scheduleCommit = { delayMs, commit ->
            Runnable { commit() }.also { playbackHandler.postDelayed(it, delayMs) }
        },
        cancelScheduled = { token ->
            (token as? Runnable)?.let { playbackHandler.removeCallbacks(it) }
        },
        onAction = { action ->
            val sp = getSessionPlayer() ?: return@HeadsetButtonTapDetector
            when (action) {
                HeadsetTapAction.SINGLE_TAP_PLAY_PAUSE -> {
                    if (sp.isPlaying || sp.playWhenReady) sp.pause() else sp.play()
                }
                HeadsetTapAction.DOUBLE_TAP_NEXT -> {
                    if (sp.hasNextMediaItem()) sp.seekToNextMediaItem()
                }
                HeadsetTapAction.TRIPLE_TAP_PREVIOUS -> sp.seekToPrevious()
            }
        },
    )

    fun reset() {
        headsetTapDetector.reset()
    }

    // ═══ Connection & Commands ═══
    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult {
        val isOwnApp = controller.packageName == context.packageName
        val isTrusted = isTrustedController(session, controller)
        val sessionCommands = when {
            isOwnApp -> MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(SessionCommand(PlaybackService.ACTION_SET_SLEEP_TIMER, Bundle.EMPTY))
                .add(SessionCommand(PlaybackService.ACTION_SYNC_PLAYBACK_OPTIONS, Bundle.EMPTY))
                .add(SessionCommand(PlaybackService.ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(PlaybackService.ACTION_TOGGLE_REPEAT, Bundle.EMPTY))
                .build()
            isTrusted -> MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(SessionCommand(PlaybackService.ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(PlaybackService.ACTION_TOGGLE_REPEAT, Bundle.EMPTY))
                .build()
            else -> SessionCommands.EMPTY
        }
        val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(sessionCommands)
        if (!isOwnApp && !isTrusted) {
            builder.setAvailablePlayerCommands(
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                    .remove(Player.COMMAND_SET_MEDIA_ITEM)
                    .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                    .build(),
            )
        }
        return builder.build()
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle,
    ): ListenableFuture<SessionResult> {
        getPlayer() ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_SESSION_DISCONNECTED))
        return when (customCommand.customAction) {
            PlaybackService.ACTION_SET_SLEEP_TIMER -> {
                val payload = if (!args.isEmpty) args else customCommand.customExtras
                applySleepTimer(
                    payload.getLong(PlaybackService.EXTRA_SLEEP_TIMER_MODE, 0L),
                    payload.getLong(PlaybackService.EXTRA_SLEEP_TIMER_TARGET_EPOCH_MS, 0L),
                )
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            PlaybackService.ACTION_SYNC_PLAYBACK_OPTIONS -> {
                reloadPlaybackOptions()
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            PlaybackService.ACTION_TOGGLE_SHUFFLE -> {
                val sp = getSessionPlayer()
                    ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_SESSION_DISCONNECTED))
                sp.shuffleModeEnabled = !sp.shuffleModeEnabled
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            PlaybackService.ACTION_TOGGLE_REPEAT -> {
                val sp = getSessionPlayer()
                    ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_SESSION_DISCONNECTED))
                sp.repeatMode = nextRepeatMode(sp.repeatMode)
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            else -> Futures.immediateFuture(SessionResult(SessionError.ERROR_UNKNOWN))
        }
    }

    override fun onMediaButtonEvent(
        session: MediaSession,
        controllerInfo: MediaSession.ControllerInfo,
        intent: Intent,
    ): Boolean {
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) {
            return super.onMediaButtonEvent(session, controllerInfo, intent)
        }
        val keyEvent = extractMediaKeyEvent(intent)
            ?: return super.onMediaButtonEvent(session, controllerInfo, intent)
        if (!getOptions().headsetControlsEnabled && isHeadsetOrMediaKeyCode(keyEvent.keyCode)) {
            PDLog.d(PDLog.PLAYBACK, "MEDIA_BTN_BLOCKED") { "code=${keyEvent.keyCode}" }
            return true
        }
        if ((keyEvent.keyCode == KeyEvent.KEYCODE_HEADSETHOOK) &&
            (keyEvent.repeatCount == 0) &&
            !keyEvent.isLongPress
        ) {
            when (keyEvent.action) {
                KeyEvent.ACTION_DOWN -> return true
                KeyEvent.ACTION_UP -> {
                    if (!keyEvent.isCanceled &&
                        ((keyEvent.eventTime - keyEvent.downTime) < ViewConfiguration.getLongPressTimeout())
                    ) {
                        headsetTapDetector.onTap()
                    }
                    return true
                }
            }
        }
        return super.onMediaButtonEvent(session, controllerInfo, intent)
    }

    // ═══ MediaLibrary Browsing & Resumption ═══
    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val isTrusted = isTrustedController(session, browser)
        val isRecent = params?.isRecent == true
        val rootId = resolveLibraryRootId(isTrustedClient = isTrusted, isRecentRequest = isRecent)
        val rootParams = if (isTrusted && isRecent) {
            MediaLibraryService.LibraryParams.Builder().setRecent(true).build()
        } else {
            params
        }
        return Futures.immediateFuture(LibraryResult.ofItem(buildLibraryRootItem(rootId), rootParams))
    }

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val isTrusted = isTrustedController(session, browser)
        if (!isTrusted ||
            (page > 0) ||
            (pageSize <= 0) ||
            ((parentId != MEDIA_LIBRARY_RECENT_ROOT_ID) && (parentId != MEDIA_LIBRARY_ROOT_ID))
        ) {
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), params))
        }
        return launchIoFuture(onErrorFallback = { LibraryResult.ofItemList(ImmutableList.of(), params) }) {
            val track = loadResumptionSingleTrack()
            val items = if (track == null) {
                ImmutableList.of()
            } else {
                ImmutableList.of(
                    buildResumptionMediaItem(track.song, track.startPositionMs, loadResumptionArtworkBytes(track.song)),
                )
            }
            LibraryResult.ofItemList(items, params)
        }
    }

    override fun onGetItem(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> {
        if (!isTrustedController(session, browser)) {
            return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
        }
        if ((mediaId == MEDIA_LIBRARY_ROOT_ID) || (mediaId == MEDIA_LIBRARY_RECENT_ROOT_ID)) {
            return Futures.immediateFuture(LibraryResult.ofItem(buildLibraryRootItem(mediaId), null))
        }
        return launchIoFuture(onErrorFallback = { LibraryResult.ofError(SessionError.ERROR_UNKNOWN) }) {
            val songId = parseMediaIdParts(mediaId).first
            val song = songId?.let { MusicDbHelper.getInstance(context.applicationContext).getSongById(it)?.copy(instanceId = 1L) }
                ?: return@launchIoFuture LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            val prefs = context.getSharedPreferences(PS_PREFS_NAME, Context.MODE_PRIVATE)
            val savedPos = if (prefs.getLong(PS_PREF_LAST_SONG_ID, -1L) == song.id) {
                prefs.getLong(PS_PREF_LAST_POSITION_MS, 0L)
            } else {
                0L
            }
            LibraryResult.ofItem(buildResumptionMediaItem(song, savedPos, loadResumptionArtworkBytes(song)), null)
        }
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> {
        val restored = mediaItems.map(::restoreMediaItemLocalUriIfPresent)
        if (restored.all { it.localConfiguration != null }) {
            return Futures.immediateFuture(restored.toMutableList())
        }
        return launchIoFuture {
            val ids = restored.filter { it.localConfiguration == null }.mapNotNull { parseMediaIdParts(it.mediaId).first }
            val songsById = if (ids.isEmpty()) emptyMap() else MusicDbHelper.getInstance(context.applicationContext).getSongsByIds(ids)
            restored.map { item ->
                if (item.localConfiguration != null) return@map item
                val (songId, parsedInstId) = parseMediaIdParts(item.mediaId)
                if (songId == null) return@map item
                val preservedInstId = if (parsedInstId > 0L) parsedInstId else 1L
                songsById[songId]?.copy(instanceId = preservedInstId)?.let(::buildPlaybackMediaItem) ?: item
            }.toMutableList()
        }
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        if (mediaItems.isEmpty()) {
            return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        }
        val restored = mediaItems.map(::restoreMediaItemLocalUriIfPresent)
        val allHaveUri = restored.all { it.localConfiguration != null }
        if (!shouldFallbackToResumptionQueueOnSetMediaItems(isEmpty = false, allItemsHaveResolvableUri = allHaveUri)) {
            val safeStart = if (startIndex == C.INDEX_UNSET) 0 else startIndex.coerceIn(0, restored.lastIndex)
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(restored, safeStart, startPositionMs),
            )
        }
        val targetIdx = startIndex.coerceIn(0, mediaItems.lastIndex)
        val targetMediaId = mediaItems[targetIdx].mediaId
        val targetSongId = parseMediaIdParts(targetMediaId).first
            ?: return Futures.immediateFailedFuture(IllegalArgumentException("Unparseable mediaId: $targetMediaId"))
        return launchResumptionQueueFuture(preferredSongId = targetSongId, overrideStartPosMs = startPositionMs)
    }

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        PDLog.i(PDLog.PLAYBACK, "RESUMPTION_REQ", "pkg=${controller.packageName} forPlayback=$isForPlayback")
        if (!isForPlayback) {
            return launchIoFuture {
                val track = loadResumptionSingleTrack()
                    ?: throw UnsupportedOperationException("No saved playback track")
                val item = buildResumptionMediaItem(track.song, track.startPositionMs, loadResumptionArtworkBytes(track.song))
                MediaSession.MediaItemsWithStartPosition(listOf(item), 0, track.startPositionMs)
            }
        }
        return launchResumptionQueueFuture(preferredSongId = null, overrideStartPosMs = C.TIME_UNSET)
    }

    // ═══ Resumption Storage Loaders ═══
    private fun loadResumptionSingleTrack(preferredSongId: Long? = null): ResumptionSingleTrack? {
        val prefs = context.getSharedPreferences(PS_PREFS_NAME, Context.MODE_PRIVATE)
        val savedSongId = prefs.getLong(PS_PREF_LAST_SONG_ID, -1L)
        val savedPosMs = prefs.getLong(PS_PREF_LAST_POSITION_MS, 0L).coerceAtLeast(0L)
        val legacyQueueStr = prefs.getString(PS_PREF_SAVED_QUEUE_IDS, null)
        val targetSongId = preferredSongId ?: savedSongId
        val song = MusicDbHelper.getInstance(context.applicationContext).let { db ->
            (if (targetSongId != -1L) db.getSongById(targetSongId) else null)
                ?: db.loadPlaybackQueues().first.firstOrNull()?.let(db::getSongById)
                ?: legacyQueueStr?.split(",")?.firstOrNull { it.trim().toLongOrNull() != null }
                    ?.trim()?.toLongOrNull()?.let(db::getSongById)
                ?: db.getFirstSong()
        } ?: return null
        val startPosMs = if (song.id == savedSongId) {
            if (song.duration > 0L) savedPosMs.coerceAtMost(song.duration) else savedPosMs
        } else {
            0L
        }
        return ResumptionSingleTrack(song = song.copy(instanceId = 1L), startPositionMs = startPosMs)
    }

    private fun loadResumptionQueueData(preferredSongId: Long? = null): ResumptionQueueData? {
        val prefs = context.getSharedPreferences(PS_PREFS_NAME, Context.MODE_PRIVATE)
        val savedSongId = prefs.getLong(PS_PREF_LAST_SONG_ID, -1L)
        val savedPosMs = prefs.getLong(PS_PREF_LAST_POSITION_MS, 0L).coerceAtLeast(0L)
        val legacyStr = prefs.getString(PS_PREF_SAVED_QUEUE_IDS, null)
        val savedRepeat = prefs.getInt(PS_PREF_REPEAT_MODE, Player.REPEAT_MODE_OFF)
        val savedShuffle = prefs.getBoolean(PS_PREF_IS_SHUFFLE, false)

        val db = MusicDbHelper.getInstance(context.applicationContext)
        val (dbIds, dbOrigIds) = db.loadPlaybackQueues()
        val candidateIds = if (dbIds.isNotEmpty()) {
            dbIds
        } else {
            legacyStr?.split(",")?.mapNotNull { it.trim().toLongOrNull() }.orEmpty()
        }
        val candidateOrigIds = if (savedShuffle) {
            dbOrigIds.ifEmpty {
                prefs.getString(PREF_SAVED_ORIGINAL_QUEUE_IDS, null)
                    ?.split(",")
                    ?.mapNotNull { it.trim().toLongOrNull() }
                    .orEmpty()
            }
        } else {
            emptyList()
        }
        val requested = buildList {
            addAll(candidateIds)
            if (candidateOrigIds.isNotEmpty()) addAll(candidateOrigIds)
            if (preferredSongId != null) add(preferredSongId)
        }.distinct()
        val loaded = if (requested.isNotEmpty()) db.getSongsByIds(requested) else emptyMap()
        val (orderedIds, songById, fallbackAll) = if (candidateIds.any { loaded.containsKey(it) }) {
            Triple(candidateIds, loaded, emptyList())
        } else {
            val all = db.getAllSongs()
            Triple(candidateIds, all.associateBy { it.id }, all)
        }
        if (songById.isEmpty()) return null
        val resolved = if (orderedIds.isNotEmpty()) orderedIds.mapNotNull { songById[it] }.ifEmpty { fallbackAll } else fallbackAll
        if (resolved.isEmpty()) return null

        val queue = resolved.mapIndexed { idx, s -> s.copy(instanceId = idx + 1L) }.let { base ->
            if ((preferredSongId != null) && base.none { it.id == preferredSongId }) {
                songById[preferredSongId]?.let { listOf(it.copy(instanceId = 1L)) } ?: base
            } else {
                base
            }
        }
        val instBuckets = HashMap<Long, ArrayDeque<Long>>(queue.size)
        for (item in queue) {
            if (item.instanceId > 0L) instBuckets.getOrPut(item.id) { ArrayDeque() }.addLast(item.instanceId)
        }
        val originalMediaItems = if (savedShuffle && candidateOrigIds.isNotEmpty()) {
            var fallbackInst = (queue.size + 1).toLong()
            candidateOrigIds.mapNotNull { id ->
                songById[id]?.let { s ->
                    val inst = instBuckets[s.id]?.removeFirstOrNull() ?: fallbackInst++
                    buildPlaybackMediaItem(s.copy(instanceId = inst))
                }
            }
        } else {
            emptyList()
        }
        val targetId = preferredSongId ?: savedSongId
        val start = resolveResumptionStart(
            songIds = queue.map { it.id },
            durationsMs = queue.map { it.duration },
            savedSongId = targetId,
            savedPositionMs = if (targetId == savedSongId) savedPosMs else 0L,
        )
        return ResumptionQueueData(
            songs = queue,
            mediaItems = queue.map(::buildPlaybackMediaItem),
            startIndex = start.startIndex,
            startPositionMs = start.startPositionMs,
            repeatMode = savedRepeat,
            shuffleEnabled = savedShuffle,
            originalMediaItems = originalMediaItems,
        )
    }

    private fun buildResumptionMediaItem(
        song: Song,
        savedPositionMs: Long,
        artworkData: ByteArray?,
    ): MediaItem {
        val rawArtUri = song.albumArtUri ?: song.contentUri
        val cleanArtUri = rawArtUri.takeIf { it != Uri.EMPTY }?.let(notificationManager::stripQuery)
        val completion = computeResumptionCompletion(savedPositionMs, song.duration)
        val extras = Bundle().apply {
            putLong(EXTRA_SONG_ID, song.id)
            putLong(EXTRA_ALBUM_ID, song.albumId)
            putString(EXTRA_ALBUM_ARTIST, song.albumArtist.ifBlank { song.artist })
            putString(EXTRA_SONG_PATH, song.path)
            putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, completion.status)
            putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, completion.percentage)
            if (song.contentUri != Uri.EMPTY) putString(EXTRA_CONTENT_URI, song.contentUri.toString())
            cleanArtUri?.let { putString(EXTRA_ALBUM_ART_URI, it.toString()) }
        }
        val uniqueId = if (song.instanceId > 0L) "${song.id}#${song.instanceId}" else song.id.toString()
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title.ifBlank { song.path.substringAfterLast('/') })
            .setArtist(song.artist)
            .setAlbumTitle(song.album)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setArtworkUri(cleanArtUri)
            .apply {
                if (song.duration > 0L) setDurationMs(song.duration)
                if ((artworkData != null) && artworkData.isNotEmpty()) {
                    setArtworkData(artworkData, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
            }
            .setExtras(extras)
            .build()
        val builder = MediaItem.Builder().setMediaId(uniqueId).setMediaMetadata(metadata)
        if (song.contentUri != Uri.EMPTY) {
            builder.setUri(song.contentUri)
            builder.setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(song.contentUri).build())
        }
        return builder.build()
    }

    private fun buildLibraryRootItem(rootId: String): MediaItem = MediaItem.Builder()
        .setMediaId(rootId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(rootId)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .build(),
        )
        .build()

    private suspend fun loadResumptionArtworkBytes(song: Song): ByteArray? = try {
        val bitmap = notificationManager.loadBitmapForSongBlocking(buildPlaybackMediaItem(song))
        if ((bitmap == null) || bitmap.isRecycled) {
            null
        } else {
            val maxDim = maxOf(bitmap.width, bitmap.height)
            val scaled = if (maxDim > RESUMPTION_ART_MAX_DIM_PX) {
                val factor = RESUMPTION_ART_MAX_DIM_PX.toFloat() / maxDim.toFloat()
                bitmap.scale(
                    (bitmap.width * factor).toInt().coerceAtLeast(1),
                    (bitmap.height * factor).toInt().coerceAtLeast(1),
                )
            } else {
                null
            }
            try {
                ByteArrayOutputStream().use { out ->
                    if ((scaled ?: bitmap).compress(Bitmap.CompressFormat.JPEG, RESUMPTION_ART_JPEG_QUALITY, out)) {
                        out.toByteArray()
                    } else {
                        null
                    }
                }
            } finally {
                if ((scaled != null) && (scaled !== bitmap) && !scaled.isRecycled) scaled.recycle()
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (err: Throwable) {
        PDLog.w(PDLog.PLAYBACK, "RESUMPTION_ART_ERR", "songId=${song.id} err=${err.message}")
        null
    }

    // ═══ Private Helpers ═══
    private fun restoreMediaItemLocalUriIfPresent(item: MediaItem): MediaItem {
        if (item.localConfiguration != null) return item
        val uri = item.requestMetadata.mediaUri?.takeIf { it != Uri.EMPTY }
            ?: item.mediaMetadata.extras?.getString(EXTRA_CONTENT_URI)
                ?.takeIf { it.isNotBlank() }
                ?.let(Uri::parse)
            ?: return item
        return item.buildUpon().setUri(uri).build()
    }

    private fun isTrustedController(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
        isTrustedResumptionClient(
            isOwnApp = controller.packageName == context.packageName,
            isNotificationController = session.isMediaNotificationController(controller),
            isTrusted = controller.isTrusted,
            packageName = controller.packageName,
        )

    private fun launchResumptionQueueFuture(
        preferredSongId: Long?,
        overrideStartPosMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        if (isServiceDestroyed() || !serviceScope.isActive) {
            future.setException(IllegalStateException("PlaybackService destroyed"))
            return future
        }
        val job = serviceScope.launch(AppDispatchers.ioWorker) {
            try {
                val queueData = loadResumptionQueueData(preferredSongId)
                if (queueData == null) {
                    future.setException(UnsupportedOperationException("No saved playback queue"))
                    return@launch
                }
                playbackHandler.post {
                    if (isServiceDestroyed()) {
                        future.setException(IllegalStateException("PlaybackService destroyed"))
                        return@post
                    }
                    onResumptionStateApplied(
                        queueData.repeatMode,
                        queueData.shuffleEnabled,
                        queueData.originalMediaItems,
                    )
                    val startPos = if (overrideStartPosMs != C.TIME_UNSET) {
                        overrideStartPosMs.coerceAtLeast(0L)
                    } else {
                        queueData.startPositionMs
                    }
                    PDLog.i(PDLog.PLAYBACK, "RESUMPTION_OK", "count=${queueData.mediaItems.size} idx=${queueData.startIndex} posMs=$startPos")
                    future.set(MediaSession.MediaItemsWithStartPosition(queueData.mediaItems, queueData.startIndex, startPos))
                }
            } catch (ce: CancellationException) {
                future.cancel(false)
                throw ce
            } catch (err: Throwable) {
                PDLog.w(PDLog.PLAYBACK, "RESUMPTION_FAIL", "err=${err.message}")
                future.setException(err)
            }
        }
        job.invokeOnCompletion { cause -> if ((cause != null) && !future.isDone) future.cancel(false) }
        return future
    }

    private fun <T> launchIoFuture(
        onErrorFallback: (() -> T)? = null,
        block: suspend () -> T,
    ): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        if (isServiceDestroyed() || !serviceScope.isActive) {
            if (onErrorFallback != null) future.set(onErrorFallback()) else future.cancel(false)
            return future
        }
        val job = serviceScope.launch(AppDispatchers.ioWorker) {
            try {
                future.set(block())
            } catch (ce: CancellationException) {
                future.cancel(false)
                throw ce
            } catch (err: Throwable) {
                if (onErrorFallback != null) future.set(onErrorFallback()) else future.setException(err)
            }
        }
        job.invokeOnCompletion { cause -> if ((cause != null) && !future.isDone) future.cancel(false) }
        return future
    }

    private fun extractMediaKeyEvent(intent: Intent): KeyEvent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }

    private fun isHeadsetOrMediaKeyCode(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_HEADSETHOOK,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_STOP,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
        KeyEvent.KEYCODE_MEDIA_REWIND,
        -> true
        else -> false
    }
}
