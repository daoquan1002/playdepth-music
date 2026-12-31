/** WebDavLibraryScanner — Incremental WebDAV folder scanner & Range-based Hi-Res metadata extractor. */
package com.quandot.musicplayer.core.network.webdav

import androidx.core.net.toUri
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.computeSongArtworkKey
import com.quandot.musicplayer.core.artwork.isGenericAlbumOrFolderName
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.runSuspendCatching
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.database.lyrics.IndexedLyricsRecord
import com.quandot.musicplayer.core.database.lyrics.LyricsSidecarMatcher
import com.quandot.musicplayer.core.database.scanner.AudioMetadataParser
import com.quandot.musicplayer.core.database.scanner.ExtractedAudioMetadata
import com.quandot.musicplayer.core.database.scanner.MAX_LYRICS_SCAN_FILE_BYTES
import com.quandot.musicplayer.core.database.scanner.ScanSourceTier
import com.quandot.musicplayer.core.database.scanner.SongFingerprint
import com.quandot.musicplayer.core.database.scanner.SongUpsertEntry
import com.quandot.musicplayer.core.database.scanner.computeSyntheticAlbumId
import com.quandot.musicplayer.core.database.scanner.extractExtensionLower
import com.quandot.musicplayer.core.database.scanner.isSupportedLyricsName
import com.quandot.musicplayer.core.database.scanner.normalizePathKey
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.WEBDAV_URI_SCHEME
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.computeStableWebDavSongId

// ═══ Constants & Sync Result ═══
private const val WEBDAV_MAX_SCAN_DEPTH = 12
private const val WEBDAV_PROPFIND_CONCURRENCY = 4
private const val WEBDAV_EXTRACT_CONCURRENCY = 8
private const val WEBDAV_STREAM_UPSERT_BATCH_SIZE = 24
private const val WEBDAV_ART_WARM_CONCURRENCY = 4
private const val WEBDAV_MAX_SYNC_WARM_ALBUMS = 48
private const val PROGRESS_THROTTLE_MS = 120L

private const val UNKNOWN_TITLE_FALLBACK = "Không tên"
private const val UNKNOWN_ARTIST_FALLBACK = "Nghệ sĩ không xác định"
private const val UNKNOWN_ALBUM_FALLBACK = "Album không xác định"

private val WEBDAV_GRADIENT_PAIRS = listOf(
    0xFFF093FB to 0xFFF5576C,
    0xFF4FACFE to 0xFF00F2FE,
    0xFFB12A5B to 0xFFFF8008,
    0xFF667EEA to 0xFF764BA2,
    0xFFFA709A to 0xFFFEE140,
    0xFF11998E to 0xFF38EF7D,
    0xFFFC466B to 0xFF3F5EFB,
    0xFF0BA360 to 0xFF3CBA92,
    0xFFFF512F to 0xFFDD2476,
    0xFF8E2DE2 to 0xFF4A00E0,
)

data class WebDavSyncResult(
    val accountId: String,
    val addedCount: Int = 0,
    val updatedCount: Int = 0,
    val removedCount: Int = 0,
    val unchangedCount: Int = 0,
    val affectedAlbumKeys: Set<String> = emptySet(),
    val warmedAlbumKeys: Set<String> = emptySet(),
    val lyricsChanged: Boolean = false,
    val error: String? = null,
)

// ═══ Scanner Implementation ═══
class WebDavLibraryScanner(
    private val db: MusicDbHelper,
    private val accountRepo: WebDavAccountRepository,
    private val webDavClient: WebDavClient,
    private val httpClientFactory: WebDavHttpClientFactory = WebDavHttpClientFactory.getInstance(),
    private val artManager: AlbumArtManager? = null,
) {
    private val propfindSemaphore = Semaphore(permits = WEBDAV_PROPFIND_CONCURRENCY)
    private val extractSemaphore = Semaphore(permits = WEBDAV_EXTRACT_CONCURRENCY)
    private val warmSemaphore = Semaphore(permits = WEBDAV_ART_WARM_CONCURRENCY)
    private val accountSyncLocks = ConcurrentHashMap<String, Mutex>()

    // ═══ Public Sync & Removal ═══
    suspend fun syncAccount(
        accountId: String,
        minDurationMs: Long = 0L,
        onProgress: ((scanned: Int, total: Int, folder: String) -> Unit)? = null,
        onBatchCommitted: (suspend () -> Unit)? = null,
    ): WebDavSyncResult = withContext(Dispatchers.IO) {
        accountSyncLocks.computeIfAbsent(accountId) { Mutex() }.withLock {
            syncAccountLocked(accountId, minDurationMs, onProgress, onBatchCommitted)
        }
    }

    suspend fun removeAccountSongs(accountId: String): Int = withContext(Dispatchers.IO) {
        val accountTreeRoot = "$WEBDAV_URI_SCHEME://$accountId"
        val lyricKeys = db.getLocalLyricsRecords(uriPrefixFilter = accountTreeRoot).keys.toList()
        if (lyricKeys.isNotEmpty()) db.applyLocalLyricsSync(emptyList(), lyricKeys)
        db.deleteSongsByUriPrefix("$accountTreeRoot/")
    }

    private suspend fun syncAccountLocked(
        accountId: String,
        minDurationMs: Long,
        onProgress: ((scanned: Int, total: Int, folder: String) -> Unit)?,
        onBatchCommitted: (suspend () -> Unit)?,
    ): WebDavSyncResult {
        val (account, password) = accountRepo.getCredentials(accountId)
            ?: return WebDavSyncResult(accountId = accountId, error = "Account not found")
        val scanRoots = account.scanFolders.map { WebDavUrlUtils.normalizeRemotePath(it) }.distinct()
        val accountPrefix = "$WEBDAV_URI_SCHEME://${account.id}/"
        val existingAccountFingerprints = db.getSongFingerprints().filterValues { fp ->
            fp.contentUriStr.startsWith(accountPrefix, ignoreCase = true) ||
                fp.path.startsWith(accountPrefix, ignoreCase = true)
        }

        if (scanRoots.isEmpty()) {
            if (existingAccountFingerprints.isNotEmpty()) {
                val delIds = existingAccountFingerprints.values.map { it.id }
                db.deleteSongsBatch(delIds)
                return WebDavSyncResult(accountId = accountId, removedCount = delIds.size)
            }
            return WebDavSyncResult(accountId = accountId)
        }

        val discovered = ConcurrentHashMap<String, WebDavEntry>()
        val discoveredLyrics = ConcurrentHashMap<String, WebDavEntry>()
        val visitedDirs = ConcurrentHashMap.newKeySet<String>()
        val firstError = AtomicReference<String?>(null)
        val rootResults = coroutineScope {
            scanRoots.map { root ->
                async(Dispatchers.IO) {
                    walkDirectoryRecursive(account, password, root, 0, visitedDirs, discovered, discoveredLyrics) { err ->
                        firstError.compareAndSet(null, err)
                    }
                }
            }.awaitAll()
        }
        val anyFolderFailed = rootResults.any { !it }
        if (discovered.isEmpty() && anyFolderFailed && existingAccountFingerprints.isNotEmpty()) {
            return WebDavSyncResult(accountId = accountId, error = firstError.get() ?: "Network error")
        }

        val existingByLookup = existingAccountFingerprints.values.associateBy {
            normalizePathKey(it.path.ifBlank { it.contentUriStr })
        }
        val toProcess = ArrayList<Pair<WebDavEntry, SongFingerprint?>>()
        var unchangedCount = 0
        for ((displayPath, entry) in discovered) {
            val existing = existingByLookup[normalizePathKey(displayPath)]
            val meetsMinDur = (minDurationMs <= 0L) || (existing == null) ||
                (existing.durationMs <= 0L) || (existing.durationMs >= minDurationMs)
            val unchanged = (existing != null) &&
                (existing.fileSize == entry.sizeBytes) &&
                (existing.dateModifiedSec == entry.lastModifiedSec) &&
                existing.codec.isNotBlank() &&
                (existing.sampleRate > 0) &&
                meetsMinDur
            if (unchanged) unchangedCount++ else toProcess.add(entry to existing)
        }

        val affectedAlbumKeys = HashSet<String>()
        val updatedAlbumKeysToInvalidate = HashSet<String>()
        val warmTargetByAlbumKey = LinkedHashMap<String, Pair<Song, Boolean>>()
        val filteredOutIds = ArrayList<Long>()
        var addedCount = 0
        var updatedCount = 0

        if (toProcess.isNotEmpty()) {
            val client = httpClientFactory.getClient(account)
            val authHeader = httpClientFactory.buildBasicAuthHeader(account.username, password)
            val totalToProcess = toProcess.size
            val processedSoFar = AtomicInteger(0)
            val lastProgressReportMs = AtomicLong(0L)

            for (batch in toProcess.chunked(WEBDAV_STREAM_UPSERT_BATCH_SIZE)) {
                currentCoroutineContext().ensureActive()
                val batchResults = coroutineScope {
                    batch.map { (entry, existingFp) ->
                        async(Dispatchers.IO) {
                            extractSemaphore.withPermit {
                                val job = currentCoroutineContext()[Job]
                                currentCoroutineContext().ensureActive()
                                val extracted = probeRemoteMetadata(account, entry, client, authHeader, job)
                                val song = buildSongFromWebDavEntry(account, entry, extracted)
                                val done = processedSoFar.incrementAndGet()
                                if (onProgress != null) {
                                    val now = System.nanoTime() / 1_000_000L
                                    val prev = lastProgressReportMs.get()
                                    if ((done == totalToProcess) ||
                                        (((now - prev) >= PROGRESS_THROTTLE_MS) && lastProgressReportMs.compareAndSet(prev, now))
                                    ) {
                                        onProgress(done, totalToProcess, entry.remotePath.substringBeforeLast('/'))
                                    }
                                }
                                val upsert = if ((minDurationMs > 0L) && (song.duration in 1L until minDurationMs)) {
                                    null
                                } else {
                                    SongUpsertEntry(
                                        song = song,
                                        isUpdate = existingFp != null,
                                        remapFromSongId = existingFp?.id?.takeIf { it != song.id },
                                    )
                                }
                                Triple(entry, upsert, existingFp)
                            }
                        }
                    }.awaitAll()
                }

                val upserts = ArrayList<SongUpsertEntry>(batchResults.size)
                for ((entry, upsert, existingFp) in batchResults) {
                    if (upsert != null) {
                        upserts.add(upsert)
                        if (existingFp == null) addedCount++ else updatedCount++
                        val albumKey = songAlbumArtKey(upsert.song)
                        affectedAlbumKeys.add(albumKey)
                        if (upsert.isUpdate) updatedAlbumKeysToInvalidate.add(albumKey)
                        if (!warmTargetByAlbumKey.containsKey(albumKey)) {
                            val parentDir = WebDavUrlUtils.parentRemotePath(entry.remotePath)
                            val hasFolderCover = (parentDir != null) &&
                                !webDavClient.getCachedFolderCoverPath(account.id, parentDir).isNullOrEmpty()
                            warmTargetByAlbumKey[albumKey] = upsert.song to hasFolderCover
                        }
                    } else if (existingFp != null) {
                        filteredOutIds.add(existingFp.id)
                        affectedAlbumKeys.add(fingerprintAlbumArtKey(existingFp))
                    }
                }
                if (upserts.isNotEmpty()) {
                    db.upsertSongsBatch(upserts)
                    onBatchCommitted?.invoke()
                }
            }
        }

        val deletedIds = ArrayList<Long>(filteredOutIds)
        if (!anyFolderFailed) {
            val activeKeys = discovered.keys.mapTo(HashSet()) { normalizePathKey(it) }
            for ((key, fp) in existingByLookup) {
                if ((key !in activeKeys) && (fp.id !in deletedIds)) {
                    deletedIds.add(fp.id)
                    affectedAlbumKeys.add(fingerprintAlbumArtKey(fp))
                }
            }
        }
        if (deletedIds.isNotEmpty()) db.deleteSongsBatch(deletedIds)

        val lyricsChanged = syncWebDavLyricsIndex(account.id, discoveredLyrics, canPruneMissing = !anyFolderFailed)
        val warmedAlbumKeys = warmNewAlbumArtwork(updatedAlbumKeysToInvalidate, warmTargetByAlbumKey)
        accountRepo.updateLastSyncedAt(accountId, System.currentTimeMillis())
        return WebDavSyncResult(
            accountId = accountId,
            addedCount = addedCount,
            updatedCount = updatedCount,
            removedCount = deletedIds.size,
            unchangedCount = unchangedCount,
            affectedAlbumKeys = affectedAlbumKeys,
            warmedAlbumKeys = warmedAlbumKeys,
            lyricsChanged = lyricsChanged,
            error = if (anyFolderFailed) firstError.get() else null,
        )
    }

    private fun syncWebDavLyricsIndex(
        accountId: String,
        discoveredLyrics: Map<String, WebDavEntry>,
        canPruneMissing: Boolean,
    ): Boolean {
        val treeRootKey = "$WEBDAV_URI_SCHEME://$accountId"
        val existing = db.getLocalLyricsRecords(uriPrefixFilter = treeRootKey)
        if (discoveredLyrics.isEmpty() && existing.isEmpty()) return false

        val upserts = ArrayList<IndexedLyricsRecord>()
        val activeKeys = HashSet<String>(discoveredLyrics.size)
        for ((displayPath, entry) in discoveredLyrics) {
            val normLookup = normalizePathKey(displayPath).lowercase(Locale.ROOT)
            activeKeys.add(normLookup)
            val split = LyricsSidecarMatcher.stripLyricsExtension(entry.name) ?: continue
            val parentRemote = WebDavUrlUtils.parentRemotePath(entry.remotePath) ?: "/"
            val parentDirKey = WebDavUrlUtils.buildWebDavDisplayPath(accountId, parentRemote).lowercase(Locale.ROOT)
            val prev = existing[normLookup]
            val unchanged = (prev != null) &&
                (prev.fileSize == entry.sizeBytes) &&
                (prev.dateModifiedSec == entry.lastModifiedSec) &&
                (prev.parentDirKey == parentDirKey)
            if (unchanged) continue

            val inLyricsFolder = parentRemote.split('/').any { it.equals("lyrics", ignoreCase = true) }
            val (titleNorm, artistNorm) = LyricsSidecarMatcher.extractLightweightMetadata(split.second, "", entry.name)
            upserts.add(
                IndexedLyricsRecord(
                    lookupKey = normLookup,
                    parentDirKey = parentDirKey,
                    treeRootKey = treeRootKey,
                    path = displayPath,
                    contentUriStr = WebDavUrlUtils.buildWebDavInternalUri(accountId, entry.remotePath),
                    displayName = entry.name,
                    stemLower = split.first.lowercase(Locale.ROOT),
                    extLower = split.second,
                    inLyricsFolder = inLyricsFolder,
                    fileSize = entry.sizeBytes,
                    dateModifiedSec = entry.lastModifiedSec,
                    parsedTitleNorm = titleNorm,
                    parsedArtistNorm = artistNorm,
                    sourceTier = ScanSourceTier.SAF_DOCUMENT.name,
                ),
            )
        }
        val deleteKeys = if (canPruneMissing) existing.keys.filter { it !in activeKeys } else emptyList()
        return db.applyLocalLyricsSync(upserts, deleteKeys)
    }

    // ═══ Remote Directory Walk & Art Warming ═══
    private suspend fun warmNewAlbumArtwork(
        updatedAlbumKeysToInvalidate: Set<String>,
        warmTargetByAlbumKey: Map<String, Pair<Song, Boolean>>,
    ): Set<String> {
        val manager = artManager
        if ((manager == null) || warmTargetByAlbumKey.isEmpty()) return emptySet()
        if (updatedAlbumKeysToInvalidate.isNotEmpty()) manager.invalidateAlbumArts(updatedAlbumKeysToInvalidate)

        val prioritizedSongs = warmTargetByAlbumKey.entries.sortedByDescending { it.value.second }.take(WEBDAV_MAX_SYNC_WARM_ALBUMS)
        val warmedKeys = ConcurrentHashMap.newKeySet<String>()
        coroutineScope {
            prioritizedSongs.map { (albumKey, songAndCover) ->
                async(Dispatchers.IO) {
                    warmSemaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        runSuspendCatching { manager.warmWebDavArtworkIfMissing(songAndCover.first) }
                        if (manager.hasDiskCachedArt(albumKey, ArtResolutionBucket.CARD)) warmedKeys.add(albumKey)
                    }
                }
            }.awaitAll()
        }
        if (warmedKeys.isNotEmpty()) manager.notifyArtworkChanged()
        return warmedKeys
    }

    private suspend fun walkDirectoryRecursive(
        account: WebDavAccount,
        password: String,
        remoteDir: String,
        depth: Int,
        visitedDirs: MutableSet<String>,
        discovered: MutableMap<String, WebDavEntry>,
        discoveredLyrics: MutableMap<String, WebDavEntry>,
        onError: (String) -> Unit,
    ): Boolean {
        if (depth > WEBDAV_MAX_SCAN_DEPTH) return true
        val normDir = WebDavUrlUtils.normalizeRemotePath(remoteDir)
        if (!visitedDirs.add(normDir)) return true

        val entries = propfindSemaphore.withPermit {
            currentCoroutineContext().ensureActive()
            webDavClient.listDirectory(account, password, normDir, forceRefresh = true)
        }.getOrElse { err ->
            PDLog.w(PDLog.SCANNER, "WEBDAV_SCAN_DIR_ERR", "dir=$normDir err=${err.message}")
            onError(err.message ?: "Error")
            return false
        }.first

        val subDirs = ArrayList<String>()
        for (entry in entries) {
            if (entry.isDirectory) {
                subDirs.add(entry.remotePath)
            } else if (entry.isAudio) {
                discovered[WebDavUrlUtils.buildWebDavDisplayPath(account.id, entry.remotePath)] = entry
            } else if (isSupportedLyricsName(entry.name) && (entry.sizeBytes in 1L..MAX_LYRICS_SCAN_FILE_BYTES)) {
                discoveredLyrics[WebDavUrlUtils.buildWebDavDisplayPath(account.id, entry.remotePath)] = entry
            }
        }
        if (subDirs.isEmpty()) return true
        return coroutineScope {
            subDirs.map { subDir ->
                async(Dispatchers.IO) {
                    walkDirectoryRecursive(account, password, subDir, depth + 1, visitedDirs, discovered, discoveredLyrics, onError)
                }
            }.awaitAll().all { it }
        }
    }

    private fun songAlbumArtKey(song: Song): String = computeSongArtworkKey(
        songId = song.id,
        albumId = song.albumId,
        albumName = song.album,
        albumArtist = song.albumArtist.ifBlank { song.artist },
        songPath = song.path,
        contentUriStr = song.contentUri.toString(),
    )

    private fun fingerprintAlbumArtKey(fp: SongFingerprint): String = computeSongArtworkKey(
        songId = fp.id,
        albumId = fp.albumId,
        albumName = fp.album,
        albumArtist = fp.albumArtist.ifBlank { fp.artist },
        songPath = fp.path,
        contentUriStr = fp.contentUriStr,
    )

    // ═══ Remote Metadata Probing ═══
    companion object {
        private const val MAX_PROBE_CACHE_ENTRIES = 512
        private val probeCacheLock = Any()
        private val probeCache = object : LinkedHashMap<Long, ExtractedAudioMetadata>(MAX_PROBE_CACHE_ENTRIES + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ExtractedAudioMetadata>?): Boolean =
                size > MAX_PROBE_CACHE_ENTRIES
        }

        fun clearProbeCache() {
            synchronized(probeCacheLock) { probeCache.clear() }
        }

        fun probeRemoteMetadata(
            account: WebDavAccount,
            entry: WebDavEntry,
            client: okhttp3.OkHttpClient,
            authHeader: String?,
            parentJob: Job? = null,
        ): ExtractedAudioMetadata? {
            val url = WebDavUrlUtils.buildHttpUrl(account, entry.remotePath)
            if (url.isBlank()) return null
            val byteSource = HttpRangeByteSource(client, url, authHeader, entry.sizeBytes, parentJob = parentJob)
            return runCatching { AudioMetadataParser.parseByteSource(byteSource, extractExtensionLower(entry.name)) }
                .getOrNull()
                ?.also { meta ->
                    val songId = computeStableWebDavSongId(WebDavUrlUtils.buildWebDavInternalUri(account.id, entry.remotePath))
                    synchronized(probeCacheLock) { probeCache[songId] = meta }
                }
        }

        fun buildSongFromWebDavEntry(
            account: WebDavAccount,
            entry: WebDavEntry,
            extracted: ExtractedAudioMetadata? = null,
        ): Song {
            val internalUri = WebDavUrlUtils.buildWebDavInternalUri(account.id, entry.remotePath)
            val displayPath = WebDavUrlUtils.buildWebDavDisplayPath(account.id, entry.remotePath)
            val songId = computeStableWebDavSongId(internalUri)
            val meta = extracted ?: synchronized(probeCacheLock) { probeCache[songId] }

            val ext = extractExtensionLower(entry.name)
            val fallbackTitle = entry.name.substringBeforeLast('.').trim().ifBlank { UNKNOWN_TITLE_FALLBACK }
            val parentFolderName = entry.remotePath.substringBeforeLast('/', "").substringAfterLast('/', "").trim()

            val title = meta?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle
            val artist = meta?.artist?.takeIf { it.isNotBlank() } ?: UNKNOWN_ARTIST_FALLBACK
            val album = meta?.album?.takeIf { it.isNotBlank() }
                ?: parentFolderName.takeIf { it.isNotBlank() && !isGenericAlbumOrFolderName(it) }
                ?: UNKNOWN_ALBUM_FALLBACK
            val albumArtist = meta?.albumArtist?.takeIf { it.isNotBlank() }.orEmpty()
            val effectiveAlbumId = if (isGenericAlbumOrFolderName(album)) 0L else computeSyntheticAlbumId(album, albumArtist.ifBlank { artist })
            val (gradStart, gradEnd) = WEBDAV_GRADIENT_PAIRS[abs((songId xor effectiveAlbumId).hashCode()) % WEBDAV_GRADIENT_PAIRS.size]
            val resolvedCodec = meta?.codec?.takeIf { it.isNotBlank() } ?: ext.uppercase(Locale.ROOT)
            val uri = internalUri.toUri()

            return Song(
                id = songId,
                title = title,
                artist = artist,
                album = album,
                duration = meta?.durationMs?.coerceAtLeast(0L) ?: 0L,
                contentUri = uri,
                albumArtUri = uri,
                albumGradientColorStart = gradStart,
                albumGradientColorEnd = gradEnd,
                path = displayPath,
                dateAdded = entry.lastModifiedSec.takeIf { it > 0L } ?: (System.currentTimeMillis() / 1000L),
                albumId = effectiveAlbumId,
                trackNumber = meta?.trackNumber ?: 0,
                year = meta?.year ?: 0,
                genre = meta?.genre.orEmpty(),
                albumArtist = albumArtist,
                discNumber = meta?.discNumber ?: 0,
                fileSize = entry.sizeBytes,
                dateModified = entry.lastModifiedSec,
                generationModified = 0L,
                sampleRate = meta?.sampleRate ?: 0,
                bitDepth = meta?.bitDepth ?: 0,
                bitrate = meta?.bitrate ?: 0,
                codec = resolvedCodec,
            )
        }
    }
}
