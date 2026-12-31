/**
 * HybridLibraryScanner — Two-tier incremental audio library scanner with bounded concurrency,
 * byte-level metadata extraction, and transactional SQLite batch persistence.
 */
package com.quandot.musicplayer.core.database.scanner

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.artwork.computeSongArtworkKey
import com.quandot.musicplayer.core.artwork.isGenericAlbumOrFolderName
import com.quandot.musicplayer.core.common.LibraryScanMode
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.database.M3uSyncDbOp
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.database.lyrics.EmbeddedLyricsExtractor
import com.quandot.musicplayer.core.database.lyrics.IndexedLyricsRecord
import com.quandot.musicplayer.core.database.lyrics.LyricsSidecarMatcher
import com.quandot.musicplayer.core.database.lyrics.MAX_LYRICS_HEADER_PEEK_BYTES
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.LibraryScanState
import com.quandot.musicplayer.core.model.NATURAL_TEXT_COMPARATOR
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.isWebDavPath

// ═══ Constants ═══
private const val ALBUM_ART_BASE_URI = "content://media/external/audio/albumart"
private val ALBUM_ART_CONTENT_URI: Uri by lazy { ALBUM_ART_BASE_URI.toUri() }
private const val METADATA_EXTRACT_CONCURRENCY = 4
private const val PROGRESS_EMIT_INTERVAL_MS = 120L
private const val UNKNOWN_TITLE_FALLBACK = "Không tên"
private const val UNKNOWN_ARTIST_FALLBACK = "Nghệ sĩ không xác định"
private const val UNKNOWN_ALBUM_FALLBACK = "Album không xác định"
private const val VARIOUS_ARTISTS_LABEL = "Nhiều nghệ sĩ"

private val GRADIENT_PAIRS = listOf(
    0xFFF093FB to 0xFFF5576C, 0xFF4FACFE to 0xFF00F2FE, 0xFFB12A5B to 0xFFFF8008,
    0xFF667EEA to 0xFF764BA2, 0xFFFA709A to 0xFFFEE140, 0xFF11998E to 0xFF38EF7D,
    0xFFFC466B to 0xFF3F5EFB, 0xFF0BA360 to 0xFF3CBA92, 0xFFFF512F to 0xFFDD2476,
    0xFF8E2DE2 to 0xFF4A00E0,
)

// ═══ Pure Delta Diff Contracts (JVM-Testable) ═══
internal data class DeltaClassification(
    val unchangedKeys: List<String>,
    val toProcess: List<Pair<ScannedFileCandidate, SongFingerprint?>>,
    val deleted: List<SongFingerprint>,
)

/** Merges Tier 1 (MediaStore) and Tier 2 (Direct File / SAF) candidates by normalized lookup key. */
internal fun mergeTwoTierCandidates(
    tier1: List<ScannedFileCandidate>,
    tier2: List<ScannedFileCandidate>,
): LinkedHashMap<String, ScannedFileCandidate> {
    val merged = LinkedHashMap<String, ScannedFileCandidate>(tier1.size + tier2.size)
    for (candidate in tier1) if (candidate.lookupKey.isNotBlank()) merged[candidate.lookupKey] = candidate
    for (candidate in tier2) {
        if (candidate.lookupKey.isBlank()) continue
        val existing = merged[candidate.lookupKey]
        if (existing == null) {
            merged[candidate.lookupKey] = candidate
        } else {
            val betterSize = if (existing.fileSize > 0L) existing.fileSize else candidate.fileSize
            val betterMod = if (existing.dateModifiedSec > 0L) existing.dateModifiedSec else candidate.dateModifiedSec
            if ((betterSize != existing.fileSize) || (betterMod != existing.dateModifiedSec)) {
                merged[candidate.lookupKey] = existing.copy(fileSize = betterSize, dateModifiedSec = betterMod)
            }
        }
    }
    return merged
}

/** Classifies merged file candidates into unchanged, to-process, and deleted sets against SQLite fingerprints. */
internal fun classifyScanDelta(
    mergedCandidates: Map<String, ScannedFileCandidate>,
    existingFingerprints: Map<String, SongFingerprint>,
    minDurationMs: Long,
    forceFullMetadataRefresh: Boolean,
): DeltaClassification {
    val unchanged = ArrayList<String>(mergedCandidates.size)
    val toProcess = ArrayList<Pair<ScannedFileCandidate, SongFingerprint?>>()
    for ((key, candidate) in mergedCandidates) {
        val existing = existingFingerprints[key]
        val isUnchanged = (existing != null) && !forceFullMetadataRefresh &&
            (existing.fileSize > 0L) && (candidate.fileSize > 0L) && (existing.fileSize == candidate.fileSize) &&
            (existing.dateModifiedSec > 0L) && (candidate.dateModifiedSec > 0L) && (existing.dateModifiedSec == candidate.dateModifiedSec) &&
            ((candidate.generationModified == 0L) || (existing.generationModified == 0L) || (existing.generationModified == candidate.generationModified)) &&
            (existing.durationMs >= minDurationMs) && ((candidate.mediaStoreId == null) || (candidate.mediaStoreId == existing.id))
        if (isUnchanged) unchanged.add(key) else toProcess.add(candidate to existing)
    }
    val deleted = existingFingerprints.entries.filter { !mergedCandidates.containsKey(it.key) }.map { it.value }
    return DeltaClassification(unchangedKeys = unchanged, toProcess = toProcess, deleted = deleted)
}

// ═══ Scanner Engine ═══
class HybridLibraryScanner(
    private val context: Context,
    private val db: MusicDbHelper,
    private val mediaStoreSource: MediaStoreAudioDataSource = MediaStoreAudioDataSource(context),
    private val directFileSource: DirectFileAudioDataSource = DirectFileAudioDataSource(context),
) {
    private val _scanState = MutableStateFlow<LibraryScanState>(LibraryScanState.Idle)
    val scanState: StateFlow<LibraryScanState> = _scanState.asStateFlow()

    private val extractSemaphore = Semaphore(permits = METADATA_EXTRACT_CONCURRENCY)
    private val activeScanToken = AtomicLong(0L)

    internal fun resetExternalScanStateToIdle() {
        _scanState.value = LibraryScanState.Idle
    }

    fun publishExternalScanProgress(scannedCount: Int, totalCount: Int, currentFolder: String) {
        _scanState.value = LibraryScanState.Scanning(scannedCount, totalCount, currentFolder)
    }

    fun publishExternalScanCompleted(added: Int, updated: Int, removed: Int, durationMs: Long) {
        _scanState.value = LibraryScanState.Completed(added, updated, removed, durationMs)
    }

    suspend fun scan(
        config: LibraryScanConfig,
        emitCompleted: Boolean = true,
        onProgress: ((scannedCount: Int, totalCount: Int, currentFolder: String) -> Unit)? = null,
    ): ScanDeltaResult = withContext(Dispatchers.IO) {
        PerfTrace.async("PD:Data:HybridScan") {
            val myToken = activeScanToken.incrementAndGet()
            val startMs = SystemClock.elapsedRealtime()
            _scanState.value = LibraryScanState.Scanning(0, 0, "")
            try {
                currentCoroutineContext().ensureActive()
                val normalizedCustomScan = config.customScanFolders.map(::normalizePathKey).filter { it.isNotBlank() }
                val existingFingerprints = db.getSongFingerprints().filterValues { !isWebDavPath(it.path) && !isWebDavPath(it.contentUriStr) }
                currentCoroutineContext().ensureActive()

                val tier1Result: MediaStoreQueryResult
                val tier2Candidates: List<ScannedFileCandidate>
                val tier2PlaylistCandidates: List<ScannedPlaylistCandidate>
                val tier2LyricsCandidates: List<ScannedLyricsCandidate>
                val discoverySucceeded: Boolean
                val playlistDiscoverySucceeded: Boolean
                val lyricsDiscoverySucceeded: Boolean
                when (config.scanMode) {
                    LibraryScanMode.FOLDER_SAF -> {
                        val safResult = directFileSource.traverseSafTrees(config.safTreeUris)
                        tier1Result = MediaStoreQueryResult(emptyList(), safResult.anyTreeAccessible, safResult.allTreesFullyAccessible, safResult.failedRoots)
                        tier2Candidates = safResult.candidates
                        tier2PlaylistCandidates = safResult.playlistCandidates
                        tier2LyricsCandidates = safResult.lyricsCandidates
                        discoverySucceeded = safResult.anyTreeAccessible
                        playlistDiscoverySucceeded = safResult.anyTreeAccessible && safResult.allTreesFullyAccessible
                        lyricsDiscoverySucceeded = safResult.anyTreeAccessible && safResult.allTreesFullyAccessible
                    }
                    LibraryScanMode.DEFAULT_MEDIASTORE -> {
                        tier1Result = mediaStoreSource.queryAllVolumes(config.minDurationMs, normalizedCustomScan)
                        tier2Candidates = emptyList()
                        tier2PlaylistCandidates = emptyList()
                        tier2LyricsCandidates = emptyList()
                        discoverySucceeded = tier1Result.querySucceeded
                        playlistDiscoverySucceeded = tier1Result.playlistQuerySucceeded
                        lyricsDiscoverySucceeded = tier1Result.lyricsQuerySucceeded
                    }
                }
                currentCoroutineContext().ensureActive()

                if (!discoverySucceeded && tier1Result.candidates.isEmpty() && tier2Candidates.isEmpty() && existingFingerprints.isNotEmpty()) {
                    val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
                    PDLog.w(PDLog.SCANNER, "SCAN_GUARD_PRESERVE", "reason=tier1_fail_tier2_empty preserved=${existingFingerprints.size}")
                    val preservedSongs = db.getAllSongs()
                    val preservedAlbums = db.getAllAlbums().ifEmpty { extractAlbums(preservedSongs) }
                    if (activeScanToken.get() == myToken) _scanState.value = LibraryScanState.Completed(0, 0, 0, elapsedMs)
                    return@async ScanDeltaResult(preservedSongs, preservedAlbums, 0, 0, 0, preservedSongs.size, emptySet(), emptySet(), elapsedMs)
                }

                val merged = mergeTwoTierCandidates(tier1Result.candidates, tier2Candidates)
                val delta = classifyScanDelta(merged, existingFingerprints, config.minDurationMs, config.forceFullMetadataRefresh)
                PDLog.i(
                    PDLog.SCANNER,
                    "SCAN_DELTA",
                    "t1=${tier1Result.candidates.size} t1Ok=${tier1Result.querySucceeded} t2=${tier2Candidates.size} " +
                        "merged=${merged.size} unchanged=${delta.unchangedKeys.size} toProcess=${delta.toProcess.size} deleted=${delta.deleted.size}",
                )

                val totalToProcess = delta.toProcess.size
                val totalLibraryEstimate = delta.unchangedKeys.size + totalToProcess
                val scannedCounter = AtomicInteger(delta.unchangedKeys.size)
                val lastEmitMs = AtomicLong(0L)
                if (totalLibraryEstimate > 0) emitProgress(scannedCounter.get(), totalLibraryEstimate, "", true, myToken, lastEmitMs, onProgress)

                val affectedAlbumKeys = HashSet<String>()
                val addedOrUpdatedAlbumKeys = HashSet<String>()
                val extraIdsToDelete = ArrayList<Long>()
                var addedCount = 0
                var updatedCount = 0

                if (delta.toProcess.isNotEmpty()) {
                    val legacyGenreMap = if ((Build.VERSION.SDK_INT < Build.VERSION_CODES.R) && delta.toProcess.any { it.first.sourceTier == ScanSourceTier.MEDIA_STORE }) {
                        mediaStoreSource.loadLegacyGenreMap()
                    } else {
                        emptyMap()
                    }
                    for (batch in delta.toProcess.chunked(MusicDbHelper.DB_BATCH_SIZE)) {
                        currentCoroutineContext().ensureActive()
                        val processedBatch = coroutineScope {
                            batch.map { (candidate, existingFp) ->
                                async(Dispatchers.IO) {
                                    extractSemaphore.withPermit {
                                        currentCoroutineContext().ensureActive()
                                        val result = buildUpsertOrReject(candidate, existingFp, config.minDurationMs, legacyGenreMap)
                                        val doneCount = scannedCounter.incrementAndGet()
                                        val folderLabel = candidate.path.takeIf { it.isNotBlank() }?.let { File(it).parentFile?.name.orEmpty() }.orEmpty()
                                        emitProgress(doneCount, totalLibraryEstimate, folderLabel, false, myToken, lastEmitMs, onProgress)
                                        result to existingFp
                                    }
                                }
                            }.awaitAll()
                        }
                        currentCoroutineContext().ensureActive()
                        val batchUpserts = ArrayList<SongUpsertEntry>(processedBatch.size)
                        for ((entry, existingFp) in processedBatch) {
                            if (entry != null) {
                                batchUpserts.add(entry)
                                if (existingFp == null) {
                                    addedCount++
                                } else {
                                    updatedCount++
                                    affectedAlbumKeys.add(fingerprintArtworkKey(existingFp))
                                }
                                val newKey = songArtworkKey(entry.song)
                                affectedAlbumKeys.add(newKey)
                                addedOrUpdatedAlbumKeys.add(newKey)
                            } else if (existingFp != null) {
                                extraIdsToDelete.add(existingFp.id)
                                affectedAlbumKeys.add(fingerprintArtworkKey(existingFp))
                            }
                        }
                        if (batchUpserts.isNotEmpty()) db.upsertSongsBatch(batchUpserts)
                    }
                }

                val deleteIds = collectDeletedIds(delta.deleted, tier1Result, extraIdsToDelete, affectedAlbumKeys)
                if (deleteIds.isNotEmpty()) db.deleteSongsBatch(deleteIds)

                currentCoroutineContext().ensureActive()
                val finalSongs = db.getAllSongs()
                val finalAlbums = extractAlbums(finalSongs)
                val audioDelta = (addedCount > 0) || (updatedCount > 0) || deleteIds.isNotEmpty()
                if (audioDelta || !db.hasCachedAlbums()) db.syncAlbumsFromSongs(finalAlbums)

                val playlistsChanged = syncM3uPlaylists(
                    tier1Playlists = tier1Result.playlistCandidates,
                    tier2Playlists = tier2PlaylistCandidates,
                    finalSongs = finalSongs,
                    audioDelta = audioDelta,
                    canPruneMissing = playlistDiscoverySucceeded,
                )
                val lyricsChanged = syncLocalLyricsIndex(
                    tier1Lyrics = tier1Result.lyricsCandidates,
                    tier2Lyrics = tier2LyricsCandidates,
                    canPruneMissing = lyricsDiscoverySucceeded,
                )

                val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
                if (emitCompleted && (activeScanToken.get() == myToken)) _scanState.value = LibraryScanState.Completed(addedCount, updatedCount, deleteIds.size, elapsedMs)
                ScanDeltaResult(finalSongs, finalAlbums, addedCount, updatedCount, deleteIds.size, delta.unchangedKeys.size, affectedAlbumKeys, addedOrUpdatedAlbumKeys, elapsedMs, playlistsChanged, lyricsChanged)
            } catch (ce: CancellationException) {
                if (activeScanToken.get() == myToken) _scanState.value = LibraryScanState.Idle
                throw ce
            } catch (t: Throwable) {
                if (activeScanToken.get() == myToken) _scanState.value = LibraryScanState.Idle
                throw t
            }
        }
    }

    fun extractAlbums(songs: List<Song>): List<Album> {
        val unknownAlbumSyntheticId = computeSyntheticAlbumId(UNKNOWN_ALBUM_FALLBACK, "")
        return songs.groupBy { song -> if (isUnknownAlbumName(song.album)) unknownAlbumSyntheticId else song.albumId }
            .map { (albumId, songList) ->
                val first = songList.first()
                val isUnknownAlbum = (albumId == unknownAlbumSyntheticId) || isUnknownAlbumName(first.album)
                val albumArt = if ((albumId and SYNTHETIC_ALBUM_ID_FLAG) != 0L) {
                    songList.firstOrNull { it.albumArtUri != null }?.albumArtUri
                } else {
                    ContentUris.withAppendedId(ALBUM_ART_CONTENT_URI, albumId)
                }
                val (gradStart, gradEnd) = GRADIENT_PAIRS[(albumId.hashCode() and 0x7FFFFFFF) % GRADIENT_PAIRS.size]
                val distinctArtists = songList.map { it.albumArtist.ifBlank { it.artist } }.distinct()
                val artistName = if (distinctArtists.size > 1) VARIOUS_ARTISTS_LABEL else distinctArtists.first()
                val representativeSong = songList.firstOrNull { it.path.isNotBlank() } ?: first
                Album(
                    id = albumId,
                    title = if (isUnknownAlbum) UNKNOWN_ALBUM_FALLBACK else first.album,
                    artist = artistName,
                    songCount = songList.size,
                    albumArtUri = albumArt,
                    colorStart = gradStart,
                    colorEnd = gradEnd,
                    year = songList.filter { it.year > 0 }.maxOfOrNull { it.year } ?: 0,
                    sampleSongUri = representativeSong.contentUri.takeIf { it != Uri.EMPTY },
                    sampleSongPath = representativeSong.path,
                )
            }
            .sortedWith(compareBy<Album> { if (isUnknownAlbumName(it.title)) 1 else 0 }.thenBy(NATURAL_TEXT_COMPARATOR) { it.title })
    }

    // ═══ Upsert, Delta Deletion & Progress Helpers ═══
    private fun collectDeletedIds(
        deletedFps: List<SongFingerprint>,
        tier1Result: MediaStoreQueryResult,
        extraIdsToDelete: List<Long>,
        affectedAlbumKeys: MutableSet<String>,
    ): List<Long> {
        val deleteIds = ArrayList<Long>(deletedFps.size + extraIdsToDelete.size)
        val failedVolumeRootsList = tier1Result.failedVolumeRoots.toList()
        val canPruneMissing = tier1Result.querySucceeded && (tier1Result.allVolumesSucceeded || failedVolumeRootsList.isNotEmpty())
        if (canPruneMissing) {
            val failedSafUris = failedVolumeRootsList.filter { it.startsWith("saf://") }.map { it.removePrefix("saf://") }
            val failedFileRoots = failedVolumeRootsList.filterNot { it.startsWith("saf://") }
            for (fp in deletedFps) {
                val inFailedFileRoot = failedFileRoots.isNotEmpty() && (fp.path.isBlank() || isPathWithinFolders(fp.path, failedFileRoots))
                val inFailedSafUri = failedSafUris.any { fp.contentUriStr.startsWith(it) }
                if (!tier1Result.allVolumesSucceeded && (inFailedFileRoot || inFailedSafUri || failedVolumeRootsList.isEmpty())) continue
                deleteIds.add(fp.id)
                affectedAlbumKeys.add(fingerprintArtworkKey(fp))
            }
        } else if (deletedFps.isNotEmpty()) {
            PDLog.w(PDLog.SCANNER, "SCAN_SKIP_PRUNE", "t1Ok=${tier1Result.querySucceeded} allVolOk=${tier1Result.allVolumesSucceeded} skipped=${deletedFps.size}")
        }
        deleteIds.addAll(extraIdsToDelete)
        return deleteIds
    }

    private fun buildUpsertOrReject(
        candidate: ScannedFileCandidate,
        existing: SongFingerprint?,
        minDurationMs: Long,
        legacyGenreMap: Map<Long, String>,
    ): SongUpsertEntry? = runCatching {
        val extracted = AudioMetadataParser.extract(context, candidate)
        val resolvedDuration = when {
            (extracted.durationMs > 0L) && (!extracted.durationEstimated || (candidate.durationMs <= 0L)) -> extracted.durationMs
            candidate.durationMs > 0L -> candidate.durationMs
            extracted.durationMs > 0L -> extracted.durationMs
            else -> 0L
        }
        if ((minDurationMs > 0L) && (resolvedDuration < minDurationMs)) return null

        val fallbackTitle = candidate.displayName.substringBeforeLast('.').trim().ifBlank { UNKNOWN_TITLE_FALLBACK }
        val parentFolderName = candidate.path.takeIf { it.isNotBlank() }?.let { File(it).parentFile?.name?.trim() }.orEmpty()
        val title = cleanTag(extracted.title) ?: cleanTag(candidate.title) ?: fallbackTitle
        val artist = cleanTag(extracted.artist) ?: cleanTag(candidate.artist) ?: UNKNOWN_ARTIST_FALLBACK
        val extractedAlbumClean = cleanTag(extracted.album)
        val candidateAlbumClean = cleanTag(candidate.album)
        val isFolderPlaceholder = (candidateAlbumClean == null) || isGenericAlbumOrFolderName(candidateAlbumClean) ||
            (parentFolderName.isNotBlank() && candidateAlbumClean.equals(parentFolderName, ignoreCase = true))
        val album = extractedAlbumClean ?: candidateAlbumClean?.takeUnless { isFolderPlaceholder } ?: UNKNOWN_ALBUM_FALLBACK
        val albumArtist = cleanTag(extracted.albumArtist) ?: cleanTag(candidate.albumArtist) ?: ""
        val genre = cleanTag(extracted.genre) ?: candidate.mediaStoreId?.let { legacyGenreMap[it] }?.takeIf { it.isNotBlank() } ?: cleanTag(candidate.genre) ?: ""

        val targetSongId: Long
        val remapFromId: Long?
        when {
            (candidate.mediaStoreId != null) && (candidate.mediaStoreId > 0L) -> {
                targetSongId = candidate.mediaStoreId
                remapFromId = if ((existing != null) && (existing.id != targetSongId)) existing.id else null
            }
            existing != null -> {
                targetSongId = existing.id
                remapFromId = null
            }
            else -> {
                targetSongId = computeStableSyntheticSongId(candidate.lookupKey)
                remapFromId = null
            }
        }

        val albumId = when {
            album == UNKNOWN_ALBUM_FALLBACK -> computeSyntheticAlbumId(UNKNOWN_ALBUM_FALLBACK, "")
            (candidate.albumId != null) && (candidate.albumId > 0L) && ((extractedAlbumClean == null) || extractedAlbumClean.equals(candidateAlbumClean, ignoreCase = true)) -> candidate.albumId
            else -> computeSyntheticAlbumId(album, albumArtist)
        }
        val effectiveSize = if (candidate.fileSize > 0L) candidate.fileSize else candidate.path.takeIf { it.isNotBlank() }?.let { runCatching { File(it).length() }.getOrDefault(0L) } ?: 0L
        val effectiveMod = if (candidate.dateModifiedSec > 0L) candidate.dateModifiedSec else candidate.path.takeIf { it.isNotBlank() }?.let { runCatching { File(it).lastModified() / 1_000L }.getOrDefault(0L) } ?: 0L
        val (gradStart, gradEnd) = GRADIENT_PAIRS[(targetSongId.hashCode() and 0x7FFFFFFF) % GRADIENT_PAIRS.size]
        val resolvedUri = candidate.contentUri ?: Uri.EMPTY
        val song = Song(
            id = targetSongId, title = title, artist = artist, album = album, duration = resolvedDuration,
            contentUri = resolvedUri, albumArtUri = resolvedUri, albumGradientColorStart = gradStart, albumGradientColorEnd = gradEnd,
            path = candidate.path, dateAdded = if (candidate.dateAddedSec > 0L) candidate.dateAddedSec else effectiveMod, albumId = albumId,
            trackNumber = extracted.trackNumber.takeIf { it > 0 } ?: candidate.trackNumber.coerceAtLeast(0),
            year = extracted.year.takeIf { it > 0 } ?: candidate.year.coerceAtLeast(0),
            genre = genre, albumArtist = albumArtist,
            discNumber = extracted.discNumber.takeIf { it > 0 } ?: candidate.discNumber.coerceAtLeast(0),
            fileSize = effectiveSize, dateModified = effectiveMod, generationModified = candidate.generationModified,
            sampleRate = extracted.sampleRate, bitDepth = extracted.bitDepth, bitrate = extracted.bitrate,
            codec = extracted.codec.ifBlank { extractExtensionLower(candidate.path.ifBlank { candidate.displayName }).uppercase(Locale.ROOT) },
        )
        SongUpsertEntry(song = song, isUpdate = existing != null, remapFromSongId = remapFromId)
    }.getOrNull()

    private fun emitProgress(
        scanned: Int,
        total: Int,
        folder: String,
        force: Boolean,
        myToken: Long,
        lastEmitMs: AtomicLong,
        onProgress: ((scannedCount: Int, totalCount: Int, currentFolder: String) -> Unit)?,
    ) {
        if (activeScanToken.get() != myToken) return
        val now = SystemClock.elapsedRealtime()
        val prev = lastEmitMs.get()
        if ((force || ((now - prev) >= PROGRESS_EMIT_INTERVAL_MS) || (scanned >= total)) &&
            (force || lastEmitMs.compareAndSet(prev, now)) &&
            (activeScanToken.get() == myToken)
        ) {
            _scanState.value = LibraryScanState.Scanning(scanned, total, folder)
            onProgress?.invoke(scanned, total, folder)
        }
    }

    private fun cleanTag(value: String?): String? =
        value?.takeIf { it.isNotBlank() && !it.equals("<unknown>", ignoreCase = true) }

    private fun fingerprintArtworkKey(fp: SongFingerprint): String = computeSongArtworkKey(
        songId = fp.id, albumId = fp.albumId, albumName = fp.album,
        albumArtist = fp.albumArtist.ifBlank { fp.artist }, songPath = fp.path, contentUriStr = fp.contentUriStr,
    )

    private fun songArtworkKey(song: Song): String = computeSongArtworkKey(
        songId = song.id, albumId = song.albumId, albumName = song.album,
        albumArtist = song.albumArtist.ifBlank { song.artist }, songPath = song.path, contentUriStr = song.contentUri.toString(),
    )

    // ═══ M3U Playlist Discovery Sync ═══
    private suspend fun syncM3uPlaylists(
        tier1Playlists: List<ScannedPlaylistCandidate>,
        tier2Playlists: List<ScannedPlaylistCandidate>,
        finalSongs: List<Song>,
        audioDelta: Boolean,
        canPruneMissing: Boolean,
    ): Boolean {
        val mergedByKey = LinkedHashMap<String, ScannedPlaylistCandidate>(tier1Playlists.size + tier2Playlists.size)
        for (c in tier1Playlists) if (c.lookupKey.isNotBlank()) mergedByKey[c.lookupKey.lowercase(Locale.ROOT)] = c
        for (c in tier2Playlists) if (c.lookupKey.isNotBlank()) mergedByKey.putIfAbsent(c.lookupKey.lowercase(Locale.ROOT), c)

        val existingRecords = db.getM3uPlaylistSyncRecords()
        if (mergedByKey.isEmpty() && existingRecords.isEmpty()) return false

        val existingByKey = existingRecords.associateBy { it.sourceKey.lowercase(Locale.ROOT) }
        val matcher by lazy(LazyThreadSafetyMode.NONE) { M3uSongMatcher.fromSongs(finalSongs) }
        val operations = ArrayList<M3uSyncDbOp>()

        for ((normKey, candidate) in mergedByKey) {
            currentCoroutineContext().ensureActive()
            val existing = existingByKey[normKey]
            if (canSkipReadingM3uCandidate(existing, candidate.fileSize, candidate.dateModifiedSec, audioDelta)) {
                continue
            }
            val rawBytes = readM3uCandidateBytes(candidate) ?: continue
            val parsed = parseM3uBytes(
                rawBytes = rawBytes,
                fileDisplayName = candidate.displayName.ifBlank { File(candidate.path).name },
                preferUtf8 = true,
            )
            val matchedSongIds = matcher.matchEntries(parsed.entries, candidate.path)
            val existingSongIds = if ((existing != null) && !existing.userModified && !existing.userDeleted) {
                db.getPlaylistSongIds(existing.id)
            } else {
                emptyList()
            }
            when (decideM3uSyncAction(existing, parsed.title, parsed.contentHash, matchedSongIds, existingSongIds)) {
                M3uSyncAction.CREATE -> operations.add(
                    M3uSyncDbOp.Create(
                        name = parsed.title,
                        sourceKey = candidate.lookupKey,
                        sourceModifiedSec = candidate.dateModifiedSec,
                        sourceSize = candidate.fileSize,
                        sourceHash = parsed.contentHash,
                        songIds = matchedSongIds,
                    ),
                )
                M3uSyncAction.UPDATE -> if (existing != null) {
                    operations.add(
                        M3uSyncDbOp.Update(
                            playlistId = existing.id,
                            name = parsed.title,
                            sourceModifiedSec = candidate.dateModifiedSec,
                            sourceSize = candidate.fileSize,
                            sourceHash = parsed.contentHash,
                            songIds = matchedSongIds,
                        ),
                    )
                }
                M3uSyncAction.DELETE -> if (existing != null) {
                    operations.add(M3uSyncDbOp.Delete(existing.id))
                }
                M3uSyncAction.NO_OP -> Unit
            }
        }

        val missingRecords = existingRecords.filter { !mergedByKey.containsKey(it.sourceKey.lowercase(Locale.ROOT)) }
        return db.applyM3uPlaylistSync(operations, missingRecords, canPruneMissing)
    }

    // ═══ Local Lyrics Sidecar Index Sync ═══
    private suspend fun syncLocalLyricsIndex(
        tier1Lyrics: List<ScannedLyricsCandidate>,
        tier2Lyrics: List<ScannedLyricsCandidate>,
        canPruneMissing: Boolean,
    ): Boolean {
        val mergedByKey = LinkedHashMap<String, ScannedLyricsCandidate>(tier1Lyrics.size + tier2Lyrics.size)
        for (c in tier1Lyrics) if (c.lookupKey.isNotBlank()) mergedByKey[c.lookupKey.lowercase(Locale.ROOT)] = c
        for (c in tier2Lyrics) if (c.lookupKey.isNotBlank()) mergedByKey.putIfAbsent(c.lookupKey.lowercase(Locale.ROOT), c)

        val existingRecords = db.getLocalLyricsRecords(excludeWebDav = true)
        if (mergedByKey.isEmpty() && existingRecords.isEmpty()) return false

        val toInspect = ArrayList<ScannedLyricsCandidate>()
        for ((normKey, candidate) in mergedByKey) {
            val existing = existingRecords[normKey]
            val unchanged = (existing != null) &&
                (candidate.fileSize > 0L) && (existing.fileSize == candidate.fileSize) &&
                (candidate.dateModifiedSec > 0L) && (existing.dateModifiedSec == candidate.dateModifiedSec) &&
                (existing.parentDirKey == candidate.parentDirKey) &&
                (existing.treeRootKey == candidate.treeRootKey)
            if (!unchanged) toInspect.add(candidate)
        }

        val upserts = if (toInspect.isEmpty()) {
            emptyList()
        } else {
            coroutineScope {
                toInspect.map { candidate ->
                    async(Dispatchers.IO) {
                        extractSemaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            val headerText = readLyricsHeaderText(candidate)
                            val (titleNorm, artistNorm) = LyricsSidecarMatcher.extractLightweightMetadata(
                                extLower = candidate.extensionLower,
                                headerText = headerText,
                                fileName = candidate.displayName,
                            )
                            IndexedLyricsRecord(
                                lookupKey = candidate.lookupKey.lowercase(Locale.ROOT),
                                parentDirKey = candidate.parentDirKey,
                                treeRootKey = candidate.treeRootKey,
                                path = candidate.path,
                                contentUriStr = candidate.contentUri?.toString().orEmpty(),
                                displayName = candidate.displayName,
                                stemLower = candidate.stemLower,
                                extLower = candidate.extensionLower,
                                inLyricsFolder = candidate.inLyricsFolder,
                                fileSize = candidate.fileSize,
                                dateModifiedSec = candidate.dateModifiedSec,
                                parsedTitleNorm = titleNorm,
                                parsedArtistNorm = artistNorm,
                                sourceTier = candidate.sourceTier.name,
                            )
                        }
                    }
                }.awaitAll()
            }
        }

        val deleteKeys = if (canPruneMissing) {
            existingRecords.keys.filter { !mergedByKey.containsKey(it) }
        } else {
            emptyList()
        }
        return db.applyLocalLyricsSync(upserts, deleteKeys)
    }

    private fun readLyricsHeaderText(candidate: ScannedLyricsCandidate): String {
        candidate.contentUri?.let { uri ->
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    readBoundedTextPrefix(stream)
                }
            }.getOrNull()
            if (!text.isNullOrBlank()) return text
        }
        val path = candidate.path.takeIf { it.isNotBlank() } ?: return ""
        return runCatching {
            val file = File(path)
            if (!file.isFile || !file.canRead()) return@runCatching ""
            file.inputStream().use { stream -> readBoundedTextPrefix(stream) }
        }.getOrDefault("")
    }

    private fun readBoundedTextPrefix(stream: java.io.InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(2_048)
        var total = 0
        while (total < MAX_LYRICS_HEADER_PEEK_BYTES) {
            val read = stream.read(buf, 0, minOf(buf.size, MAX_LYRICS_HEADER_PEEK_BYTES - total))
            if (read <= 0) break
            out.write(buf, 0, read)
            total += read
        }
        return EmbeddedLyricsExtractor.decodeTextBytes(out.toByteArray())
    }

    private fun readM3uCandidateBytes(candidate: ScannedPlaylistCandidate): ByteArray? {
        candidate.contentUri?.let { uri ->
            val streamBytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8_192)
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_M3U_FILE_BYTES) return null
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                }
            }.getOrNull()
            if (streamBytes != null) return streamBytes
        }
        val path = candidate.path.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            val file = File(path)
            if (file.isFile && file.canRead() && (file.length() <= MAX_M3U_FILE_BYTES)) file.readBytes() else null
        }.getOrNull()
    }
}
