/** PlaybackMediaContract — Pure JVM-testable MediaItem mapping, queue sync, restore, SAF, and validation helpers. */
package com.quandot.musicplayer.core.audio

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.database.scanner.computeStableSyntheticSongId

import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
private val VALID_LYRICS_FONT_SIZES = setOf("small", "medium", "large", "extra_large")
private val VALID_LYRICS_ALIGNMENTS = setOf("left", "center", "right")

// ═══ Models ═══
internal data class MediaItemSnapshot(
    val mediaId: String,
    val title: String? = null,
    val artist: String? = null,
    val albumTitle: String? = null,
    val albumArtist: String? = null,
    val durationMs: Long = 0L,
    val contentUriStr: String? = null,
    val albumArtUriStr: String? = null,
    val rawArtworkUriStr: String? = null,
    val path: String = "",
    val songIdExtra: Long? = null,
    val albumId: Long = 0L,
    val gradStart: Long? = null,
    val gradEnd: Long? = null,
    val bitDepth: Int = 0,
    val codec: String = "",
    val sampleRate: Int = 0,
    val bitrate: Int = 0,
)

internal data class LiveSessionQueueResolution(
    val queue: List<Song>,
    val originalQueue: List<Song>,
    val activeSong: Song?,
)

internal data class ReconstructedTrackFields(
    val id: Long,
    val instanceId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val durationMs: Long,
    val contentUriStr: String?,
    val albumArtUriStr: String?,
    val path: String,
    val albumId: Long,
    val gradStart: Long,
    val gradEnd: Long,
    val sampleRate: Int,
    val bitDepth: Int,
    val bitrate: Int,
    val codec: String,
)

internal data class InitialRestoredProgressSnapshot(
    val positionMs: Long,
    val durationMs: Long,
    val progress: Float,
)

internal data class MediaSessionButtonIcons(
    val shuffleIconRes: Int,
    val shuffleIconConst: Int,
    val repeatIconRes: Int,
    val repeatIconConst: Int,
)

internal fun nextRepeatMode(currentMode: Int): Int = when (currentMode) {
    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
    else -> Player.REPEAT_MODE_OFF
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun resolveMediaSessionButtonIcons(
    shuffleEnabled: Boolean,
    repeatMode: Int,
): MediaSessionButtonIcons {
    val shuffleIconRes = if (shuffleEnabled) {
        R.drawable.ic_shuffle_on
    } else {
        R.drawable.ic_shuffle
    }
    val shuffleIconConst = if (shuffleEnabled) {
        CommandButton.ICON_SHUFFLE_ON
    } else {
        CommandButton.ICON_SHUFFLE_OFF
    }
    val (repeatIconRes, repeatIconConst) = when (repeatMode) {
        Player.REPEAT_MODE_ONE -> R.drawable.ic_repeat_one to CommandButton.ICON_REPEAT_ONE
        Player.REPEAT_MODE_ALL -> R.drawable.ic_repeat_all to CommandButton.ICON_REPEAT_ALL
        else -> R.drawable.ic_repeat to CommandButton.ICON_REPEAT_OFF
    }
    return MediaSessionButtonIcons(
        shuffleIconRes = shuffleIconRes,
        shuffleIconConst = shuffleIconConst,
        repeatIconRes = repeatIconRes,
        repeatIconConst = repeatIconConst,
    )
}

// ═══ MediaItem Mapping & Reconstruction ═══
internal fun shouldRestorePlaybackState(
    songsEmpty: Boolean,
    hasActiveMediaItem: Boolean,
): Boolean = !songsEmpty || hasActiveMediaItem

internal fun parseMediaIdParts(mediaId: String?): Pair<Long?, Long> {
    if (mediaId.isNullOrBlank()) return null to 0L
    val hashIdx = mediaId.indexOf('#')
    if (hashIdx < 0) return mediaId.toLongOrNull() to 0L
    val songId = mediaId.substring(0, hashIdx).toLongOrNull()
    val instId = mediaId.substring(hashIdx + 1).toLongOrNull() ?: 0L
    return songId to instId
}

internal fun stripGradientQueryParamsFromUrl(rawUrl: String): String {
    val qIdx = rawUrl.indexOf('?')
    if (qIdx < 0) return rawUrl
    val base = rawUrl.substring(0, qIdx)
    val queryAndFrag = rawUrl.substring(qIdx + 1)
    val fragIdx = queryAndFrag.indexOf('#')
    val query = if (fragIdx >= 0) queryAndFrag.substring(0, fragIdx) else queryAndFrag
    val fragment = if (fragIdx >= 0) queryAndFrag.substring(fragIdx) else ""
    val keptParams = query.split('&').filter { param ->
        if (param.isBlank()) return@filter false
        val key = param.substringBefore('=')
        (key != QUERY_GRAD_START) && (key != QUERY_GRAD_END)
    }
    return if (keptParams.isEmpty()) {
        base + fragment
    } else {
        "$base?${keptParams.joinToString("&")}$fragment"
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun buildPlaybackMediaItem(song: Song): MediaItem {
    val baseArtUri = song.albumArtUri ?: song.contentUri
    val effectiveArtUri = if (baseArtUri.scheme == ContentResolver.SCHEME_CONTENT) {
        stripGradientQueryParamsFromUrl(baseArtUri.toString()).toUri().buildUpon()
            .appendQueryParameter(QUERY_GRAD_START, song.albumGradientColorStart.toString())
            .appendQueryParameter(QUERY_GRAD_END, song.albumGradientColorEnd.toString())
            .build()
    } else {
        baseArtUri
    }
    val metadataExtras = Bundle().apply {
        putLong(EXTRA_GRAD_START, song.albumGradientColorStart)
        putLong(EXTRA_GRAD_END, song.albumGradientColorEnd)
        putLong(EXTRA_SONG_ID, song.id)
        putLong(EXTRA_ALBUM_ID, song.albumId)
        putString(EXTRA_ALBUM_ARTIST, song.albumArtist.ifBlank { song.artist })
        putString(EXTRA_SONG_PATH, song.path)
        putString(EXTRA_AUDIO_SPECS, AudioSpecsHelper.getFastFallbackSpecs(song))
        if (song.contentUri != Uri.EMPTY) putString(EXTRA_CONTENT_URI, song.contentUri.toString())
        song.albumArtUri?.takeIf { it != Uri.EMPTY }?.let { putString(EXTRA_ALBUM_ART_URI, it.toString()) }
        if (song.bitDepth > 0) putInt(EXTRA_SOURCE_BIT_DEPTH, song.bitDepth)
        if (song.codec.isNotBlank()) putString(EXTRA_SOURCE_CODEC, song.codec)
        if (song.sampleRate > 0) putInt(EXTRA_SOURCE_SAMPLE_RATE, song.sampleRate)
        if (song.bitrate > 0) putInt(EXTRA_SOURCE_BITRATE, song.bitrate)
    }

    val uniqueId = if (song.instanceId > 0L) "${song.id}#${song.instanceId}" else song.id.toString()
    val metadataBuilder = MediaMetadata.Builder()
        .setTitle(song.title)
        .setArtist(song.artist)
        .setAlbumTitle(song.album)
        .setArtworkUri(effectiveArtUri)
        .setExtras(metadataExtras)
    if (song.duration > 0L) metadataBuilder.setDurationMs(song.duration)

    val itemBuilder = MediaItem.Builder()
        .setMediaId(uniqueId)
        .setUri(song.contentUri)
        .setMediaMetadata(metadataBuilder.build())
    if (song.contentUri != Uri.EMPTY) {
        itemBuilder.setRequestMetadata(
            MediaItem.RequestMetadata.Builder().setMediaUri(song.contentUri).build(),
        )
    }
    return itemBuilder.build()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun snapshotMediaItem(item: MediaItem): MediaItemSnapshot {
    val meta = item.mediaMetadata
    val extras = meta.extras
    val rawArtUri = meta.artworkUri
    val gradStartFromQuery = runCatching { rawArtUri?.getQueryParameter(QUERY_GRAD_START)?.toLongOrNull() }.getOrNull()
    val gradEndFromQuery = runCatching { rawArtUri?.getQueryParameter(QUERY_GRAD_END)?.toLongOrNull() }.getOrNull()
    val contentUriStr = extras?.getString(EXTRA_CONTENT_URI)?.takeIf { it.isNotBlank() }
        ?: item.localConfiguration?.uri?.takeIf { it != Uri.EMPTY }?.toString()
        ?: item.requestMetadata.mediaUri?.takeIf { it != Uri.EMPTY }?.toString()
    return MediaItemSnapshot(
        mediaId = item.mediaId,
        title = meta.title?.toString(),
        artist = meta.artist?.toString(),
        albumTitle = meta.albumTitle?.toString(),
        albumArtist = extras?.getString(EXTRA_ALBUM_ARTIST),
        durationMs = meta.durationMs ?: 0L,
        contentUriStr = contentUriStr,
        albumArtUriStr = extras?.getString(EXTRA_ALBUM_ART_URI)?.takeIf { it.isNotBlank() },
        rawArtworkUriStr = rawArtUri?.takeIf { it != Uri.EMPTY }?.toString(),
        path = extras?.getString(EXTRA_SONG_PATH).orEmpty(),
        songIdExtra = extras?.takeIf { it.containsKey(EXTRA_SONG_ID) }?.getLong(EXTRA_SONG_ID),
        albumId = extras?.getLong(EXTRA_ALBUM_ID, 0L) ?: 0L,
        gradStart = extras?.takeIf { it.containsKey(EXTRA_GRAD_START) }?.getLong(EXTRA_GRAD_START)
            ?: gradStartFromQuery,
        gradEnd = extras?.takeIf { it.containsKey(EXTRA_GRAD_END) }?.getLong(EXTRA_GRAD_END)
            ?: gradEndFromQuery,
        bitDepth = extras?.getInt(EXTRA_SOURCE_BIT_DEPTH, 0) ?: 0,
        codec = extras?.getString(EXTRA_SOURCE_CODEC).orEmpty(),
        sampleRate = extras?.getInt(EXTRA_SOURCE_SAMPLE_RATE, 0) ?: 0,
        bitrate = extras?.getInt(EXTRA_SOURCE_BITRATE, 0) ?: 0,
    )
}

internal fun resolveReconstructedTrackFields(
    snapshot: MediaItemSnapshot,
    fallbackDurationMs: Long = 0L,
): ReconstructedTrackFields? {
    val (parsedId, parsedInstId) = parseMediaIdParts(snapshot.mediaId)
    val contentUriStr = snapshot.contentUriStr?.takeIf { it.isNotBlank() }
    val songId = parsedId
        ?: snapshot.songIdExtra
        ?: contentUriStr?.let { computeStableSyntheticSongId("external://$it") }
        ?: return null

    val resolvedArtStr = snapshot.albumArtUriStr?.takeIf { it.isNotBlank() }
        ?: snapshot.rawArtworkUriStr?.takeIf { it.isNotBlank() }?.let(::stripGradientQueryParamsFromUrl)
        ?: contentUriStr
    val artist = snapshot.artist?.takeIf { it.isNotBlank() } ?: UNKNOWN_ARTIST_FALLBACK
    val title = snapshot.title?.takeIf { it.isNotBlank() } ?: EXTERNAL_TRACK_FALLBACK_TITLE
    val album = snapshot.albumTitle?.takeIf { it.isNotBlank() } ?: UNKNOWN_ALBUM_FALLBACK
    val albumArtist = snapshot.albumArtist?.takeIf { it.isNotBlank() } ?: artist
    val duration = snapshot.durationMs.takeIf { it > 0L } ?: fallbackDurationMs.coerceAtLeast(0L)

    return ReconstructedTrackFields(
        id = songId,
        instanceId = parsedInstId,
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist,
        durationMs = duration,
        contentUriStr = contentUriStr,
        albumArtUriStr = resolvedArtStr,
        path = snapshot.path,
        albumId = snapshot.albumId,
        gradStart = snapshot.gradStart ?: DEFAULT_MEDIA_GRADIENT_START,
        gradEnd = snapshot.gradEnd ?: DEFAULT_MEDIA_GRADIENT_END,
        sampleRate = snapshot.sampleRate,
        bitDepth = snapshot.bitDepth,
        bitrate = snapshot.bitrate,
        codec = snapshot.codec,
    )
}

internal fun reconstructSongFromSnapshot(
    snapshot: MediaItemSnapshot,
    fallbackDurationMs: Long = 0L,
): Song? {
    val fields = resolveReconstructedTrackFields(snapshot, fallbackDurationMs) ?: return null
    return Song(
        id = fields.id,
        title = fields.title,
        artist = fields.artist,
        album = fields.album,
        duration = fields.durationMs,
        contentUri = fields.contentUriStr?.let(Uri::parse) ?: Uri.EMPTY,
        albumArtUri = fields.albumArtUriStr?.let(Uri::parse),
        albumGradientColorStart = fields.gradStart,
        albumGradientColorEnd = fields.gradEnd,
        path = fields.path,
        albumId = fields.albumId,
        instanceId = fields.instanceId,
        albumArtist = fields.albumArtist,
        sampleRate = fields.sampleRate,
        bitDepth = fields.bitDepth,
        bitrate = fields.bitrate,
        codec = fields.codec,
    )
}

internal fun reconstructSongFromMediaItem(
    item: MediaItem,
    fallbackDurationMs: Long = 0L,
): Song? = reconstructSongFromSnapshot(snapshotMediaItem(item), fallbackDurationMs)

// ═══ Live Session & Restoration Pure Logic ═══
internal fun <T> resolveGenericLiveSessionQueues(
    liveSnapshots: List<MediaItemSnapshot>,
    activeSnapshot: MediaItemSnapshot?,
    activeMediaIdx: Int,
    activeDurationMs: Long,
    songMap: Map<Long, T>,
    fallbackSongs: List<T>,
    existingOrigQueue: List<T>,
    isServiceShuffled: Boolean,
    idOf: (T) -> Long,
    instanceIdOf: (T) -> Long,
    withInstanceId: (T, Long) -> T,
    fromSnapshot: (MediaItemSnapshot, Long) -> T?,
    allocateInstanceId: (Long?) -> Long,
): Triple<List<T>, List<T>, T?> {
    val activeMediaId = activeSnapshot?.mediaId
    val resolvedBySnapshotIdx = ArrayList<Pair<Int, T>>(liveSnapshots.size)
    val liveQueue = ArrayList<T>(liveSnapshots.size)
    liveSnapshots.forEachIndexed { idx, snap ->
        val (id, parsedInst) = parseMediaIdParts(snap.mediaId)
        val instId = allocateInstanceId(parsedInst.takeIf { it > 0L })
        val fallbackDur = if (snap.mediaId == activeMediaId) activeDurationMs else 0L
        val resolved = id?.let { songMap[it]?.let { matched -> withInstanceId(matched, instId) } }
            ?: fromSnapshot(snap, fallbackDur)?.let { reconstructed ->
                if (instanceIdOf(reconstructed) > 0L) reconstructed else withInstanceId(reconstructed, instId)
            }
        if (resolved != null) {
            liveQueue.add(resolved)
            resolvedBySnapshotIdx.add(idx to resolved)
        }
    }

    val activeItem = activeSnapshot?.let { snap ->
        val (id, parsedInst) = parseMediaIdParts(snap.mediaId)
        val atSnapshotIdx = resolvedBySnapshotIdx.firstOrNull { it.first == activeMediaIdx }?.second
        val fromQueue = atSnapshotIdx?.takeIf { (id == null) || (idOf(it) == id) }
            ?: liveQueue.getOrNull(activeMediaIdx)?.takeIf { (id != null) && (idOf(it) == id) }
            ?: liveQueue.find { (parsedInst > 0L) && (instanceIdOf(it) == parsedInst) && ((id == null) || (idOf(it) == id)) }
            ?: liveQueue.find { (id != null) && (idOf(it) == id) }
        val fromLibrary = id?.let { songId ->
            val fallbackMatch = songMap[songId] ?: fallbackSongs.find { idOf(it) == songId }
            fallbackMatch?.let { item ->
                if (parsedInst > 0L) withInstanceId(item, parsedInst) else item
            }
        }
        fromQueue ?: fromLibrary ?: fromSnapshot(snap, activeDurationMs)?.let { reconstructed ->
            if (instanceIdOf(reconstructed) > 0L) reconstructed else withInstanceId(reconstructed, allocateInstanceId(null))
        }
    }

    val resolvedQueue = when {
        liveQueue.isNotEmpty() -> liveQueue
        activeItem != null -> listOf(activeItem)
        else -> emptyList()
    }

    val resolvedOrig = when {
        resolvedQueue.isEmpty() -> existingOrigQueue
        !isServiceShuffled -> resolvedQueue
        existingOrigQueue.isNotEmpty() && (activeItem != null) &&
            existingOrigQueue.any { idOf(it) == idOf(activeItem) } -> existingOrigQueue
        else -> resolvedQueue
    }

    return Triple(resolvedQueue, resolvedOrig, activeItem)
}

internal fun resolveLiveSessionQueues(
    liveSnapshots: List<MediaItemSnapshot>,
    activeSnapshot: MediaItemSnapshot?,
    activeMediaIdx: Int,
    activeDurationMs: Long,
    songMap: Map<Long, Song>,
    fallbackSongs: List<Song>,
    existingOrigQueue: List<Song>,
    isServiceShuffled: Boolean,
    allocateInstanceId: (Long?) -> Long,
): LiveSessionQueueResolution {
    val (queue, orig, activeSong) = resolveGenericLiveSessionQueues(
        liveSnapshots = liveSnapshots,
        activeSnapshot = activeSnapshot,
        activeMediaIdx = activeMediaIdx,
        activeDurationMs = activeDurationMs,
        songMap = songMap,
        fallbackSongs = fallbackSongs,
        existingOrigQueue = existingOrigQueue,
        isServiceShuffled = isServiceShuffled,
        idOf = Song::id,
        instanceIdOf = Song::instanceId,
        withInstanceId = { song, instId -> song.copy(instanceId = instId) },
        fromSnapshot = ::reconstructSongFromSnapshot,
        allocateInstanceId = allocateInstanceId,
    )
    return LiveSessionQueueResolution(queue = queue, originalQueue = orig, activeSong = activeSong)
}

internal fun computeInitialRestoredProgressSnapshot(
    savedPosMs: Long,
    savedDurationMs: Long,
): InitialRestoredProgressSnapshot {
    val safeDur = savedDurationMs.coerceAtLeast(0L)
    val safePos = resolveRestoredPositionMs(savedPosMs, safeDur)
    val progress = if (safeDur > 0L) (safePos.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f) else 0f
    return InitialRestoredProgressSnapshot(positionMs = safePos, durationMs = safeDur, progress = progress)
}

internal fun resolveRestoredPositionMs(savedPosMs: Long, durationMs: Long): Long {
    val nonNegative = savedPosMs.coerceAtLeast(0L)
    return if (durationMs > 0L) nonNegative.coerceAtMost(durationMs) else nonNegative
}

internal fun resolveLiveSessionInitialPositionMs(
    controllerPosMs: Long,
    playbackState: Int,
    savedSongId: Long,
    activeSongId: Long?,
    savedPosMs: Long,
    durationMs: Long,
): Long {
    val safeControllerPos = controllerPosMs.coerceAtLeast(0L)
    if (safeControllerPos > 0L) return resolveRestoredPositionMs(safeControllerPos, durationMs)
    val matchesSavedSong = (activeSongId != null) && (activeSongId == savedSongId)
    if (matchesSavedSong && (savedPosMs > 0L) && (playbackState != Player.STATE_READY)) {
        return resolveRestoredPositionMs(savedPosMs, durationMs)
    }
    return 0L
}

internal fun shouldHydrateRestoredController(
    activeSongId: Long?,
    restoredSongId: Long,
    hasPendingTrack: Boolean,
): Boolean = !hasPendingTrack && ((activeSongId == null) || (activeSongId == restoredSongId))

// ═══ Queue Fingerprinting, Skip & Reorder Rules ═══
/** Computes an O(N) FNV-1a content fingerprint over all song IDs in a queue source list. */
internal fun computeQueueContentFingerprint(songs: List<Song>): Long =
    computeQueueIdsFingerprint(songs.size) { songs[it].id }

internal inline fun computeQueueIdsFingerprint(size: Int, idAt: (Int) -> Long): Long {
    if (size == 0) return 0L
    var hash = -3750763034362895579L xor (size.toLong() * -7046029254386353131L)
    for (i in 0 until size) {
        hash = (hash xor idAt(i)) * 1099511628211L
    }
    return if (hash == 0L) 1L else hash
}

internal inline fun resolveSkipBaseIndex(
    queueSize: Int,
    isStaged: Boolean,
    hasPendingOptimisticSkip: Boolean,
    controllerIndex: Int,
    optimisticIndex: Int,
    currentSongId: Long?,
    currentInstanceId: Long,
    idAt: (Int) -> Long,
    instanceIdAt: (Int) -> Long,
): Int {
    if (queueSize <= 0) return 0
    if (!isStaged && !hasPendingOptimisticSkip && (controllerIndex in 0 until queueSize)) {
        return controllerIndex
    }
    if (optimisticIndex in 0 until queueSize) {
        val matchesInstance = (currentInstanceId > 0L) && (instanceIdAt(optimisticIndex) == currentInstanceId)
        val matchesId = (currentSongId != null) && (idAt(optimisticIndex) == currentSongId)
        if (matchesInstance || matchesId) return optimisticIndex
    }
    if (currentInstanceId > 0L) {
        for (i in 0 until queueSize) {
            if (instanceIdAt(i) == currentInstanceId) return i
        }
    }
    if (currentSongId != null) {
        for (i in 0 until queueSize) {
            if (idAt(i) == currentSongId) return i
        }
    }
    return optimisticIndex.coerceIn(0, queueSize - 1)
}

internal fun resolveShuffleAnchorIndex(
    queue: List<Song>,
    liveMediaId: String?,
    controllerIndex: Int,
    optimisticIndex: Int,
    currentSong: Song?,
): Int = resolveGenericShuffleAnchorIndex(
    queueSize = queue.size,
    idAt = { queue[it].id },
    instanceIdAt = { queue[it].instanceId },
    liveMediaId = liveMediaId,
    controllerIndex = controllerIndex,
    optimisticIndex = optimisticIndex,
    currentSongId = currentSong?.id,
    currentInstanceId = currentSong?.instanceId ?: 0L,
)

internal inline fun resolveGenericShuffleAnchorIndex(
    queueSize: Int,
    idAt: (Int) -> Long,
    instanceIdAt: (Int) -> Long,
    liveMediaId: String?,
    controllerIndex: Int,
    optimisticIndex: Int,
    currentSongId: Long?,
    currentInstanceId: Long,
): Int {
    if (queueSize <= 0) return -1
    if (!liveMediaId.isNullOrBlank()) {
        val liveIdx = findLiveMediaIdIndexInQueue(
            queueSize = queueSize,
            idAt = idAt,
            instanceIdAt = instanceIdAt,
            liveMediaId = liveMediaId,
            controllerIndex = controllerIndex,
        )
        if (liveIdx >= 0) return liveIdx
    }
    if (currentSongId != null) {
        if (currentInstanceId > 0L) {
            for (i in 0 until queueSize) {
                if ((idAt(i) == currentSongId) && (instanceIdAt(i) == currentInstanceId)) return i
            }
        }
        for (i in 0 until queueSize) {
            if (idAt(i) == currentSongId) return i
        }
    }
    return optimisticIndex.coerceIn(0, queueSize - 1)
}

internal inline fun findLiveMediaIdIndexInQueue(
    queueSize: Int,
    idAt: (Int) -> Long,
    instanceIdAt: (Int) -> Long,
    liveMediaId: String,
    controllerIndex: Int,
): Int {
    val (liveSongId, liveInstId) = parseMediaIdParts(liveMediaId)
    if (liveSongId == null) return -1
    if (controllerIndex in 0 until queueSize) {
        val instAtIdx = instanceIdAt(controllerIndex)
        val matchesInst = (liveInstId <= 0L) || (instAtIdx <= 0L) || (instAtIdx == liveInstId)
        if ((idAt(controllerIndex) == liveSongId) && matchesInst) return controllerIndex
    }
    if (liveInstId > 0L) {
        for (i in 0 until queueSize) {
            if ((idAt(i) == liveSongId) && (instanceIdAt(i) == liveInstId)) return i
        }
    }
    for (i in 0 until queueSize) {
        if (idAt(i) == liveSongId) return i
    }
    return -1
}

internal fun coalesceQueueMoves(moves: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
    if (moves.isEmpty()) return emptyList()
    val result = ArrayList<Pair<Int, Int>>(moves.size)
    var curFrom = -1
    var curTo = -1
    for ((from, to) in moves) {
        if ((from < 0) || (to < 0) || (from == to)) continue
        when {
            curFrom < 0 -> {
                curFrom = from
                curTo = to
            }
            from == curTo -> {
                curTo = to
                if (curFrom == curTo) {
                    curFrom = -1
                    curTo = -1
                }
            }
            else -> {
                result.add(curFrom to curTo)
                curFrom = from
                curTo = to
            }
        }
    }
    if (curFrom >= 0) result.add(curFrom to curTo)
    return result
}

internal fun clampSeekTargetMs(requestedMs: Long, durationMs: Long): Long {
    if (durationMs <= 0L) return requestedMs.coerceAtLeast(0L)
    val maxSeekableMs = if (durationMs >= SEEK_END_CLAMP_MIN_DURATION_MS) {
        (durationMs - SEEK_END_SAFETY_MARGIN_MS).coerceAtLeast(0L)
    } else {
        durationMs
    }
    return requestedMs.coerceIn(0L, maxSeekableMs)
}

// ═══ Shuffle & Controller Sync Guards ═══
internal fun shouldAcceptExternalShuffleCallback(
    currentUiShuffle: Boolean,
    incomingShuffle: Boolean,
    pendingShuffle: Boolean?,
    isQueuePreparing: Boolean,
    isControllerDesynced: Boolean,
    nowElapsedMs: Long,
    suppressionUntilElapsedMs: Long,
): Boolean {
    if (currentUiShuffle == incomingShuffle) return false
    if (isQueuePreparing || isControllerDesynced) return false
    if ((pendingShuffle != null) && (pendingShuffle != incomingShuffle)) return false
    if (nowElapsedMs < suppressionUntilElapsedMs) return false
    return true
}

internal fun shouldShortCircuitUnshuffle(
    targetShuffle: Boolean,
    wasDesynced: Boolean,
    currentQueue: List<Song>,
    originalQueue: List<Song>,
): Boolean {
    if (targetShuffle || wasDesynced) return false
    if (originalQueue.isEmpty() || (currentQueue.size != originalQueue.size)) return false
    if (currentQueue === originalQueue) return true
    for (i in currentQueue.indices) {
        val cur = currentQueue[i]
        val orig = originalQueue[i]
        if ((cur.id != orig.id) || (cur.instanceId != orig.instanceId)) return false
    }
    return true
}

internal fun matchesPendingMediaId(
    pendingMediaId: String,
    incomingMediaId: String,
): Boolean {
    if (incomingMediaId == pendingMediaId) return true
    val (pendingSongId, pendingInstanceId) = parseMediaIdParts(pendingMediaId)
    val (incomingSongId, incomingInstanceId) = parseMediaIdParts(incomingMediaId)
    if ((pendingSongId == null) || (incomingSongId != pendingSongId)) return false
    if ((pendingInstanceId > 0L) && (incomingInstanceId > 0L)) {
        return incomingInstanceId == pendingInstanceId
    }
    return true
}

internal fun shouldAcceptMediaTransition(
    pendingMediaId: String?,
    incomingMediaId: String,
    nowElapsedMs: Long,
    deadlineElapsedMs: Long,
    suppressedStaleMediaIds: Set<String> = emptySet(),
): Boolean {
    if (pendingMediaId == null) return true
    if (nowElapsedMs >= deadlineElapsedMs) return true
    if (matchesPendingMediaId(pendingMediaId, incomingMediaId)) return true
    if (suppressedStaleMediaIds.isEmpty()) return false
    return suppressedStaleMediaIds.none { stale -> matchesPendingMediaId(stale, incomingMediaId) }
}

internal fun shouldSeekDirectlyInStagedWindow(
    stagedControllerIndex: Int?,
    controllerItemCount: Int,
): Boolean = (stagedControllerIndex != null) && (stagedControllerIndex in 0 until controllerItemCount)

internal fun shouldPushLocalDesyncedQueueOnReconnect(
    localQueueMutationPending: Boolean,
    hasLocalQueue: Boolean,
): Boolean = localQueueMutationPending && hasLocalQueue

internal fun shouldExpirePendingTrack(
    matchesTarget: Boolean,
    nowElapsedMs: Long,
    deadlineElapsedMs: Long,
): Boolean = !matchesTarget && (nowElapsedMs >= deadlineElapsedMs)

private fun matchesTargetMediaId(
    candidateMediaId: String,
    targetMediaId: String,
    targetSongId: Long?,
    targetInstanceId: Long,
): Boolean {
    if (candidateMediaId == targetMediaId) return true
    val (candSongId, candInstanceId) = parseMediaIdParts(candidateMediaId)
    if ((targetSongId != null) && (candSongId != targetSongId)) return false
    return if ((targetInstanceId > 0L) && (candInstanceId > 0L)) {
        candInstanceId == targetInstanceId
    } else {
        targetSongId != null
    }
}

internal inline fun resolveVerifiedControllerIndex(
    targetMediaId: String,
    preferredIndex: Int,
    itemCount: Int,
    mediaIdAt: (Int) -> String,
): Int {
    if (itemCount <= 0) return -1
    val (targetSongId, targetInstanceId) = parseMediaIdParts(targetMediaId)
    if ((preferredIndex in 0 until itemCount) &&
        matchesTargetMediaId(mediaIdAt(preferredIndex), targetMediaId, targetSongId, targetInstanceId)
    ) {
        return preferredIndex
    }
    for (i in 0 until itemCount) {
        if (mediaIdAt(i) == targetMediaId) return i
    }
    if (targetSongId != null) {
        for (i in 0 until itemCount) {
            if (matchesTargetMediaId(mediaIdAt(i), targetMediaId, targetSongId, targetInstanceId)) return i
        }
    }
    return -1
}

internal fun <T> insertMediaIdOrderedItem(
    items: List<T>,
    anchorMediaId: String?,
    newItem: T,
    appendAtEnd: Boolean,
    mediaIdOf: (T) -> String,
): List<T> {
    if (appendAtEnd || anchorMediaId.isNullOrBlank()) return items + newItem
    val anchorSongId = anchorMediaId.substringBefore('#')
    val anchorIdx = items.indexOfFirst { mediaIdOf(it) == anchorMediaId }
        .takeIf { it >= 0 }
        ?: items.indexOfFirst { mediaIdOf(it).substringBefore('#') == anchorSongId }
    val mutable = items.toMutableList()
    if (anchorIdx >= 0) mutable.add(anchorIdx + 1, newItem) else mutable.add(newItem)
    return mutable
}

internal fun <T> appendMediaIdOrderedItems(
    items: List<T>,
    newItems: List<T>,
): List<T> = if (newItems.isEmpty()) items else items + newItems

internal data class GenericBatchQueueAppendResult<T>(
    val queue: List<T>,
    val originalQueue: List<T>,
    val currentIndex: Int,
    val currentItem: T?,
    val wasEmpty: Boolean,
)

internal fun <T> resolveGenericBatchQueueAppend(
    existingQueue: List<T>,
    existingOriginalQueue: List<T>,
    itemsToAdd: List<T>,
    currentIndex: Int,
    currentItem: T?,
    isShuffleEnabled: Boolean,
): GenericBatchQueueAppendResult<T> {
    if (itemsToAdd.isEmpty()) {
        return GenericBatchQueueAppendResult(
            queue = existingQueue,
            originalQueue = existingOriginalQueue,
            currentIndex = currentIndex,
            currentItem = currentItem,
            wasEmpty = existingQueue.isEmpty(),
        )
    }
    val wasEmpty = existingQueue.isEmpty()
    val updatedQueue = existingQueue + itemsToAdd
    val updatedOriginal = if (isShuffleEnabled) {
        existingOriginalQueue + itemsToAdd
    } else {
        updatedQueue
    }
    return GenericBatchQueueAppendResult(
        queue = updatedQueue,
        originalQueue = updatedOriginal,
        currentIndex = if (wasEmpty) 0 else currentIndex,
        currentItem = if (wasEmpty) itemsToAdd.first() else currentItem,
        wasEmpty = wasEmpty,
    )
}

internal fun <T> removeMediaIdOrderedItem(
    items: List<T>,
    targetMediaId: String,
    mediaIdOf: (T) -> String,
): List<T> {
    val exactIdx = items.indexOfFirst { mediaIdOf(it) == targetMediaId }
    if (exactIdx >= 0) return items.toMutableList().apply { removeAt(exactIdx) }
    val targetSongId = targetMediaId.substringBefore('#')
    val songIdx = items.indexOfFirst { mediaIdOf(it).substringBefore('#') == targetSongId }
    return if (songIdx >= 0) items.toMutableList().apply { removeAt(songIdx) } else items
}

internal fun resolveLinearTargetIndex(
    currentIdx: Int,
    queueSize: Int,
    forward: Boolean,
): Int {
    if (queueSize <= 0) return -1
    if (queueSize == 1) return 0
    return if (forward) {
        if (currentIdx in 0 until queueSize - 1) currentIdx + 1 else 0
    } else {
        if (currentIdx > 0) currentIdx - 1 else queueSize - 1
    }
}

internal fun shouldReuseExistingQueueOnPlaySong(
    baseSameQueue: Boolean,
    isShuffleEnabled: Boolean,
    isSameSourceInstanceAsQueue: Boolean,
): Boolean = baseSameQueue && (!isShuffleEnabled || isSameSourceInstanceAsQueue)

internal fun <T> resolvePlayTargetIndexInQueue(
    song: T,
    sourceList: List<T>,
    existingQueue: List<T>,
    isShuffleEnabled: Boolean,
    idOf: (T) -> Long,
    instanceIdOf: (T) -> Long,
): Int {
    if (existingQueue.isEmpty()) return -1
    val targetId = idOf(song)
    val targetInstId = instanceIdOf(song)
    fun matchesItem(candidate: T): Boolean {
        if (idOf(candidate) != targetId) return false
        val candInstId = instanceIdOf(candidate)
        return if ((targetInstId > 0L) && (candInstId > 0L)) candInstId == targetInstId else true
    }
    if (!isShuffleEnabled || (sourceList === existingQueue)) {
        val sourceIdx = sourceList.indexOfFirst { item ->
            if (idOf(item) != targetId) return@indexOfFirst false
            val itemInstId = instanceIdOf(item)
            if ((targetInstId > 0L) && (itemInstId > 0L)) itemInstId == targetInstId else item === song
        }.takeIf { it >= 0 } ?: sourceList.indexOfFirst { item ->
            (targetInstId == 0L) && (item == song)
        }
        if ((sourceIdx in existingQueue.indices) && matchesItem(existingQueue[sourceIdx])) {
            return sourceIdx
        }
    }
    return existingQueue.indexOfFirst(::matchesItem)
}

// ═══ SAF & Settings Validation Helpers ═══
internal fun resolveDocumentTreeToFilePath(treeUri: Uri): String? {
    if (!treeUri.authority.equals(EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY, ignoreCase = true)) return null
    val rawSegment = treeUri.lastPathSegment ?: return null
    val docId = rawSegment.substringAfter("tree/", rawSegment)
    val parts = docId.split(":", limit = 2)
    val volume = parts.getOrNull(0).orEmpty()
    val relative = parts.getOrNull(1).orEmpty().trim('/')
    return when {
        volume.equals("primary", ignoreCase = true) -> {
            if (relative.isEmpty()) "/storage/emulated/0" else "/storage/emulated/0/$relative"
        }
        volume.equals("home", ignoreCase = true) -> {
            if (relative.isEmpty()) "/storage/emulated/0/Documents" else "/storage/emulated/0/Documents/$relative"
        }
        volume.isNotBlank() -> {
            if (relative.isEmpty()) "/storage/$volume" else "/storage/$volume/$relative"
        }
        else -> null
    }
}

internal fun mergeCustomScanFolderEntries(
    customScanFolders: Set<String>,
    safScanUris: Set<String>,
): List<String> {
    val seenLower = HashSet<String>(customScanFolders.size + safScanUris.size)
    val result = ArrayList<String>(customScanFolders.size + safScanUris.size)

    for (rawPath in customScanFolders) {
        val norm = rawPath.replace('\\', '/').trimEnd('/')
        if (norm.isNotBlank() && seenLower.add(norm.lowercase(Locale.ROOT))) {
            result.add(norm)
        }
    }

    for (uriStr in safScanUris) {
        val resolved = runCatching { resolveDocumentTreeToFilePath(uriStr.toUri()) }
            .getOrNull()
            ?.replace('\\', '/')
            ?.trimEnd('/')
        if (!resolved.isNullOrBlank()) {
            if (seenLower.add(resolved.lowercase(Locale.ROOT))) result.add(resolved)
        } else if (uriStr.isNotBlank() && seenLower.add(uriStr.lowercase(Locale.ROOT))) {
            result.add(uriStr)
        }
    }

    return result.sorted()
}

internal fun normalizeBcp47LanguageTag(raw: String): String {
    val parts = raw.trim().replace('_', '-').split('-').filter { it.isNotBlank() }
    if (parts.isEmpty()) return ""
    val lang = parts[0].lowercase(Locale.ROOT).filter { it in 'a'..'z' }.take(3)
    if (lang.length < 2) return ""
    val subtags = ArrayList<String>(3).apply { add(lang) }
    var idx = 1
    if (idx < parts.size) {
        val candidate = parts[idx]
        val isScript = (candidate.length == 4) && candidate.all { it.isLetter() }
        if (isScript) {
            subtags.add(candidate.lowercase(Locale.ROOT).replaceFirstChar { it.uppercaseChar() })
            idx++
        }
    }
    if (idx < parts.size) {
        val candidate = parts[idx]
        val isAlphaRegion = (candidate.length == 2) && candidate.all { it.isLetter() }
        val isNumericRegion = (candidate.length == 3) && candidate.all { it.isDigit() }
        if (isAlphaRegion) {
            subtags.add(candidate.uppercase(Locale.ROOT))
        } else if (isNumericRegion) {
            subtags.add(candidate)
        }
    }
    return subtags.joinToString("-")
}

internal fun normalizeLyricsFontSize(raw: String): String {
    val cleaned = raw.trim().lowercase(Locale.ROOT)
    return if (cleaned in VALID_LYRICS_FONT_SIZES) cleaned else DEFAULT_LYRICS_FONT_SIZE
}

internal fun normalizeLyricsAlignment(raw: String): String {
    val cleaned = raw.trim().lowercase(Locale.ROOT)
    return if (cleaned in VALID_LYRICS_ALIGNMENTS) cleaned else DEFAULT_LYRICS_ALIGNMENT
}

internal fun Double.finiteFloatOrNull(): Float? =
    if (isFinite()) toFloat().takeIf { it.isFinite() } else null

internal fun shouldAcceptAudioSpecsUpdate(
    incomingHasExoFormat: Boolean,
    currentIsExact: Boolean,
): Boolean = incomingHasExoFormat || !currentIsExact

internal fun resolveQueueStartDispatchDelayMs(
    elapsedSinceLastCommitMs: Long,
    elapsedSinceLastInteractionMs: Long,
    hasPendingBurst: Boolean,
    burstWindowMs: Long = QUEUE_START_BURST_WINDOW_MS,
    coalesceDelayMs: Long = QUEUE_START_COALESCE_MS,
): Long {
    if (hasPendingBurst) return coalesceDelayMs
    if ((elapsedSinceLastCommitMs < burstWindowMs) || (elapsedSinceLastInteractionMs < burstWindowMs)) {
        return coalesceDelayMs
    }
    return 0L
}

internal suspend inline fun <T, R> mapListWithCancellationCheck(
    items: List<T>,
    startIndex: Int = 0,
    endIndexExclusive: Int = items.size,
    checkStride: Int = QUEUE_MAP_CANCEL_CHECK_STRIDE,
    transform: (index: Int, item: T) -> R,
): List<R> {
    val safeStart = startIndex.coerceIn(0, items.size)
    val safeEnd = endIndexExclusive.coerceIn(safeStart, items.size)
    val count = safeEnd - safeStart
    if (count == 0) return emptyList()
    val result = ArrayList<R>(count)
    val stride = checkStride.coerceAtLeast(1)
    for (offset in 0 until count) {
        if ((offset % stride) == 0) currentCoroutineContext().ensureActive()
        result.add(transform(safeStart + offset, items[safeStart + offset]))
    }
    return result
}

internal suspend fun buildPlaybackMediaItemsCancellable(
    songs: List<Song>,
    startIndex: Int = 0,
    endIndexExclusive: Int = songs.size,
    checkStride: Int = QUEUE_MAP_CANCEL_CHECK_STRIDE,
): List<MediaItem> = mapListWithCancellationCheck(
    items = songs,
    startIndex = startIndex,
    endIndexExclusive = endIndexExclusive,
    checkStride = checkStride,
) { _, song -> buildPlaybackMediaItem(song) }
