/**
 * MusicRepository — Unified library repository coordinating SQLite persistence, two-tier
 * incremental scanning, reactive MediaStore observation, playlists, history, and file deletion.
 *
 * @remarks
 * Delegates two-tier audio discovery, RAM fingerprint diffing, bounded-concurrency byte-level
 * metadata extraction, and transactional batch writes to [HybridLibraryScanner], while exposing a
 * debounced `ContentObserver` stream via [MediaStoreChangeObserver] so background file changes
 * synchronize without full rescans or artwork cache wipes. Device deletion handles Android 11+
 * Scoped Storage `createDeleteRequest` and API 29 `RecoverableSecurityException` flows seamlessly.
 *
 * @see HybridLibraryScanner
 * @see MediaStoreChangeObserver
 * @see MusicDbHelper
 * @see AlbumArtManager
 */
package com.quandot.musicplayer.core.database

// External SDK / Jetpack / third-party libraries
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

// Internal modules
import com.quandot.musicplayer.core.database.scanner.HybridLibraryScanner
import com.quandot.musicplayer.core.database.scanner.LibraryScanConfig
import com.quandot.musicplayer.core.database.scanner.MediaStoreChangeObserver
import com.quandot.musicplayer.core.database.scanner.ScanDeltaResult
import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository
import com.quandot.musicplayer.core.network.webdav.WebDavClient
import com.quandot.musicplayer.core.network.webdav.WebDavLibraryScanner
import com.quandot.musicplayer.core.network.webdav.WebDavOfflineCacheManager
import com.quandot.musicplayer.core.network.webdav.WebDavSyncResult
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.isUnknownGenreName

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.LibraryScanState
import com.quandot.musicplayer.core.model.NATURAL_TEXT_COMPARATOR
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.YearGroup
import com.quandot.musicplayer.core.model.isWebDav
import com.quandot.musicplayer.core.artwork.AlbumArtCache
import com.quandot.musicplayer.core.artwork.AlbumArtManager

// ═══ Music Repository ═══
class MusicRepository(private val context: Context) {

    // ═══ Dependencies ═══
    private val db = MusicDbHelper(context)
    private val scanner = HybridLibraryScanner(context, db)
    private val changeObserver = MediaStoreChangeObserver(context)
    private val webDavAccountRepo = WebDavAccountRepository.getInstance(context)
    private val webDavClient = WebDavClient.shared
    private val webDavScanner = WebDavLibraryScanner(
        db = db,
        accountRepo = webDavAccountRepo,
        webDavClient = webDavClient,
        artManager = AlbumArtManager.getInstance(context),
    )
    val artCache = AlbumArtCache(context)

    val scanState: StateFlow<LibraryScanState> = scanner.scanState

    // ═══ Library Cache & Hybrid Incremental Scanning ═══

    /**
     * Reads all cached songs from the local SQLite snapshot for instant cold-start rendering.
     */
    suspend fun getCachedSongs(): List<Song> = withContext(Dispatchers.IO) {
        db.getAllSongs()
    }

    /**
     * Reads all cached albums from the local SQLite snapshot.
     */
    suspend fun getCachedAlbums(): List<Album> = withContext(Dispatchers.IO) {
        db.getAllAlbums()
    }

    /**
     * Runs the two-tier incremental library scanner, skipping unchanged files with zero per-file
     * I/O and returning the synchronized library snapshot plus affected album keys.
     */
    suspend fun runIncrementalScan(
        config: LibraryScanConfig,
        emitCompleted: Boolean = true,
        onProgress: ((scannedCount: Int, totalCount: Int, currentFolder: String) -> Unit)? = null
    ): ScanDeltaResult {
        if (config.clearArtCache) {
            withContext(Dispatchers.IO) { artCache.clearCache() }
        }
        return scanner.scan(config = config, emitCompleted = emitCompleted, onProgress = onProgress)
    }

    fun updateLibraryScanProgress(scannedCount: Int, totalCount: Int, currentFolder: String) {
        scanner.publishExternalScanProgress(scannedCount, totalCount, currentFolder)
    }

    fun completeLibraryScanState(added: Int, updated: Int, removed: Int, durationMs: Long) {
        scanner.publishExternalScanCompleted(added, updated, removed, durationMs)
    }

    fun resetLibraryScanState() {
        scanner.resetExternalScanStateToIdle()
    }

    /**
     * Returns a debounced flow emitting whenever `MediaStore.Audio` changes or removable storage
     * volumes mount/unmount.
     */
    fun observeLibraryChanges(): Flow<Unit> = changeObserver.observeChanges()

    // ═══ Library Aggregations ═══
    data class LibraryProjections(
        val albums: List<Album>,
        val artists: List<Artist>,
        val folders: List<Folder>,
        val genres: List<Genre>,
        val yearGroups: List<YearGroup>
    )

    private class ArtistAccumulator(val albums: HashSet<String> = HashSet(4)) {
        var songCount: Int = 0
    }

    /**
     * Derives all library tab projections in a single pass over [songs] on [AppDispatchers.backgroundWorker],
     * avoiding redundant per-tab scans and temporary bucket list allocations during cold start.
     */
    suspend fun extractLibraryProjections(
        songs: List<Song>,
        preloadedAlbums: List<Album>? = null
    ): LibraryProjections = withContext(AppDispatchers.backgroundWorker) {
        coroutineScope {
            val albumsDeferred = if (preloadedAlbums == null) async { extractAlbums(songs) } else null

            val artistMap = HashMap<String, ArtistAccumulator>(128)
            val folderCounts = HashMap<String, Int>(64)
            val genreCounts = HashMap<String, Int>(32)
            val yearCounts = HashMap<Int, Int>(32)

            for (song in songs) {
                val artistKey = if (isUnknownArtistName(song.artist)) {
                    "Nghệ sĩ không xác định"
                } else {
                    song.artist.trim()
                }
                val acc = artistMap.getOrPut(artistKey) { ArtistAccumulator() }
                acc.songCount++
                acc.albums.add(song.album)

                val folderPath = if (song.isWebDav()) {
                    val raw = song.path.ifBlank { song.contentUri.toString() }
                    val idx = raw.lastIndexOf('/')
                    if (idx > 0) raw.substring(0, idx) else raw
                } else {
                    val p = song.path
                    val idx = p.lastIndexOf('/')
                    when {
                        idx > 0 -> p.substring(0, idx)
                        idx == 0 -> "/"
                        else -> "/Bộ nhớ"
                    }
                }
                folderCounts[folderPath] = (folderCounts[folderPath] ?: 0) + 1

                val genreKey = if (isUnknownGenreName(song.genre)) {
                    "Thể loại không xác định"
                } else {
                    song.genre.trim()
                }
                genreCounts[genreKey] = (genreCounts[genreKey] ?: 0) + 1

                val yearKey = if (song.year <= 0) 0 else song.year
                yearCounts[yearKey] = (yearCounts[yearKey] ?: 0) + 1
            }

            val artists = artistMap.entries.map { (artistName, acc) ->
                Artist(
                    id = computeStableArtistId(artistName),
                    name = artistName,
                    songCount = acc.songCount,
                    albumCount = acc.albums.size
                )
            }.sortedWith(
                compareBy<Artist> { if (isUnknownArtistName(it.name)) 1 else 0 }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
            )

            val folders = folderCounts.entries.map { (folderPath, count) ->
                val folderName = if (folderPath.startsWith("webdav://", ignoreCase = true)) {
                    folderPath.substringAfterLast('/', "").ifBlank { "Cloud" }
                } else {
                    folderPath.substringAfterLast('/', "").ifBlank { "Nhạc" }
                }
                Folder(
                    name = folderName,
                    path = folderPath,
                    songCount = count
                )
            }.sortedWith(compareBy(NATURAL_TEXT_COMPARATOR) { it.name })

            val genres = genreCounts.entries.map { (genreName, count) ->
                Genre(name = genreName, songCount = count)
            }.sortedWith(
                compareBy<Genre> { if (isUnknownGenreName(it.name)) 1 else 0 }
                    .thenBy(NATURAL_TEXT_COMPARATOR) { it.name }
            )

            val yearGroups = yearCounts.entries.map { (year, count) ->
                YearGroup(year = year, songCount = count)
            }.sortedWith(
                compareBy<YearGroup> { if (it.year <= 0) 1 else 0 }
                    .thenByDescending { it.year }
            )

            LibraryProjections(
                albums = preloadedAlbums ?: albumsDeferred!!.await(),
                artists = artists,
                folders = folders,
                genres = genres,
                yearGroups = yearGroups
            )
        }
    }

    fun extractAlbums(songs: List<Song>): List<Album> = scanner.extractAlbums(songs)

    private fun computeStableArtistId(artistName: String): Long {
        var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
        for (ch in artistName) {
            hash = hash xor ch.code.toLong()
            hash *= 1099511628211L
        }
        return (hash and 0x7FFF_FFFF_FFFF_FFFFL).coerceAtLeast(1L)
    }

    suspend fun syncWebDavAccount(
        accountId: String,
        minDurationMs: Long = 0L,
        onProgress: ((scanned: Int, total: Int, folder: String) -> Unit)? = null,
        onBatchCommitted: (suspend () -> Unit)? = null,
    ): WebDavSyncResult = withContext(Dispatchers.IO) {
        val result = webDavScanner.syncAccount(accountId, minDurationMs, onProgress, onBatchCommitted)
        if (result.addedCount > 0 || result.updatedCount > 0 || result.removedCount > 0) {
            val allSongs = db.getAllSongs()
            db.syncAlbumsFromSongs(extractAlbums(allSongs))
        }
        result
    }

    suspend fun removeWebDavAccountSongs(accountId: String) = withContext(Dispatchers.IO) {
        val removed = webDavScanner.removeAccountSongs(accountId)
        if (removed > 0) {
            val allSongs = db.getAllSongs()
            db.syncAlbumsFromSongs(extractAlbums(allSongs))
        }
    }

    // ═══ Playback History ═══
    suspend fun recordPlay(songId: Long) = withContext(Dispatchers.IO) {
        db.recordSongPlay(songId)
    }

    suspend fun getHistorySongCount(): Int = withContext(Dispatchers.IO) {
        db.getHistorySongCount()
    }

    suspend fun clearPlaybackHistory(): Boolean = withContext(Dispatchers.IO) {
        db.clearPlaybackHistory()
    }

    suspend fun removeSongFromPlaybackHistory(songId: Long): Boolean = withContext(Dispatchers.IO) {
        db.removeSongFromPlaybackHistory(songId)
    }

    // ═══ Playlists & Favorites ═══
    suspend fun getAllPlaylists(): List<Playlist> = withContext(Dispatchers.IO) {
        db.getAllPlaylists()
    }

    suspend fun createPlaylist(name: String): Long = withContext(Dispatchers.IO) {
        db.createPlaylist(name)
    }

    suspend fun deletePlaylist(playlistId: Long): Boolean = withContext(Dispatchers.IO) {
        db.deletePlaylist(playlistId)
    }

    suspend fun renamePlaylist(playlistId: Long, newName: String): Boolean = withContext(Dispatchers.IO) {
        db.renamePlaylist(playlistId, newName)
    }

    suspend fun getPlaylistSongIds(playlistId: Long): List<Long> = withContext(Dispatchers.IO) {
        db.getPlaylistSongIds(playlistId)
    }

    suspend fun addSongToPlaylist(playlistId: Long, songId: Long): Boolean = withContext(Dispatchers.IO) {
        db.addSongToPlaylist(playlistId, songId)
    }

    suspend fun addSongsToPlaylist(playlistId: Long, songIds: List<Long>): Boolean = withContext(Dispatchers.IO) {
        db.addSongsToPlaylist(playlistId, songIds)
    }

    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long): Boolean = withContext(Dispatchers.IO) {
        db.removeSongFromPlaylist(playlistId, songId)
    }

    suspend fun getAllFavoriteSongIds(): Set<Long> = withContext(Dispatchers.IO) {
        db.getAllFavoriteSongIds()
    }

    suspend fun toggleFavorite(songId: Long): Boolean = withContext(Dispatchers.IO) {
        db.toggleFavorite(songId)
    }

    suspend fun removeSongFromLocalDb(songId: Long) = withContext(Dispatchers.IO) {
        db.deleteSongById(songId)
    }

    // ═══ Backup & Restore ═══
    suspend fun exportUserDataJson(): JSONObject = withContext(Dispatchers.IO) {
        db.exportUserDataJson()
    }

    suspend fun importUserDataJson(data: JSONObject): Pair<Int, Int> = withContext(Dispatchers.IO) {
        db.importUserDataJson(data)
    }

    suspend fun importUserDataJsonWithStats(
        data: JSONObject,
        webDavAccountIdRemap: Map<String, String> = emptyMap(),
        validRestoredWebDavAccountIds: Set<String> = emptySet(),
    ): BackupLibraryImportResult = withContext(Dispatchers.IO) {
        db.importUserDataJsonWithStats(
            data = data,
            webDavAccountIdRemap = webDavAccountIdRemap,
            validRestoredWebDavAccountIds = validRestoredWebDavAccountIds,
        )
    }

    // ═══ File Deletion ═══

    /**
     * Permanently removes a track from device storage and SQLite, returning `null` if deleted
     * immediately or an `IntentSender` when Android Scoped Storage requires user confirmation.
     */
    suspend fun deleteSongFromDevice(song: Song): IntentSender? = withContext(Dispatchers.IO) {
        if (song.isWebDav()) {
            WebDavOfflineCacheManager.getInstance(context).deleteSongCache(song.contentUri.toString())
            db.deleteSongById(song.id)
            return@withContext null
        }
        val resolver = context.contentResolver
        val uri = song.contentUri
        val file = if (song.path.isNotBlank()) File(song.path) else null
        val isSafUri = uri != Uri.EMPTY && DocumentsContract.isDocumentUri(context, uri)
        val isMediaStoreUri = uri != Uri.EMPTY &&
            uri.scheme.equals("content", ignoreCase = true) &&
            uri.authority == MediaStore.AUTHORITY
        val isFileOnly = uri == Uri.EMPTY || uri.scheme.equals("file", ignoreCase = true)

        // 1. Direct file:// or path-only tracks (never route to MediaStore/ContentResolver)
        if (isFileOnly) {
            if (file != null && (!file.exists() || file.delete())) {
                db.deleteSongById(song.id)
                return@withContext null
            }
            throw IllegalStateException("Cannot delete file from device storage")
        }

        // 2. Storage Access Framework (SAF) document URIs
        if (isSafUri) {
            val deleted = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false) ||
                (file != null && file.exists() && runCatching { file.delete() }.getOrDefault(false))
            if (deleted) {
                db.deleteSongById(song.id)
                return@withContext null
            }
            throw IllegalStateException("Cannot delete SAF document from storage")
        }

        // 3. MediaStore content:// URIs
        if (isMediaStoreUri) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    if (file != null && file.exists() && file.delete()) {
                        runCatching { resolver.delete(uri, null, null) }
                        db.deleteSongById(song.id)
                        return@withContext null
                    }
                    val deletedRows = resolver.delete(uri, null, null)
                    if (deletedRows > 0) {
                        if (file != null && file.exists()) runCatching { file.delete() }
                        db.deleteSongById(song.id)
                        return@withContext null
                    }
                    // Verify whether the MediaStore row is genuinely gone before pruning local DB
                    val stillExists = runCatching {
                        resolver.openFileDescriptor(uri, "r")?.use { true } ?: false
                    }.getOrDefault(false)
                    if (!stillExists) {
                        db.deleteSongById(song.id)
                        return@withContext null
                    }
                } catch (_: SecurityException) {
                    // Scoped Storage requires explicit user confirmation via createDeleteRequest
                }
                val pendingIntent = MediaStore.createDeleteRequest(resolver, listOf(uri))
                return@withContext pendingIntent.intentSender
            } else {
                try {
                    var deleted = resolver.delete(uri, null, null) > 0
                    if (file != null && file.exists() && file.delete()) {
                        deleted = true
                    }
                    if (!deleted) {
                        val stillExists = runCatching {
                            resolver.openFileDescriptor(uri, "r")?.use { true } ?: false
                        }.getOrDefault(false)
                        if (!stillExists && (file == null || !file.exists())) {
                            deleted = true
                        }
                    }
                    if (deleted) {
                        db.deleteSongById(song.id)
                        return@withContext null
                    }
                    throw IllegalStateException("Cannot delete track from device")
                } catch (sec: SecurityException) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException) {
                        return@withContext sec.userAction.actionIntent.intentSender
                    }
                    throw sec
                }
            }
        }

        // 4. Other content:// providers (best-effort delete without calling MediaStore.createDeleteRequest)
        val deleted = runCatching { resolver.delete(uri, null, null) > 0 }.getOrDefault(false) ||
            (file != null && file.exists() && runCatching { file.delete() }.getOrDefault(false))
        if (deleted) {
            db.deleteSongById(song.id)
            return@withContext null
        }
        throw IllegalStateException("Cannot delete track from content provider")
    }

    suspend fun savePlaybackQueues(currentIds: LongArray, originalIds: LongArray) =
        withContext(Dispatchers.IO) {
            db.savePlaybackQueues(currentIds, originalIds)
        }

    suspend fun loadPlaybackQueues(): Pair<List<Long>, List<Long>> =
        withContext(Dispatchers.IO) {
            db.loadPlaybackQueues()
        }
}
