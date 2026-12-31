/** MusicLibraryController — Cohesive owner of music catalog, scanning, folders, playlists, favorites, history, and deletion. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import android.content.Intent
import android.content.IntentSender
import android.content.SharedPreferences
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import androidx.core.content.edit
import androidx.core.net.toUri
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.AlbumArtRequest
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.LibraryScanMode
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.common.PermissionHelper
import com.quandot.musicplayer.core.common.runSuspendCatching
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.database.MusicRepository
import com.quandot.musicplayer.core.database.scanner.LibraryScanConfig
import com.quandot.musicplayer.core.database.scanner.ScanDeltaResult
import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository

import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.LibraryScanState
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SortOption
import com.quandot.musicplayer.core.model.YearGroup
import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.core.model.isWebDavUri

// ═══ Library Controller ═══
internal class MusicLibraryController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val prefs: SharedPreferences,
    private val repository: MusicRepository,
    private val webDavAccountRepo: WebDavAccountRepository,
    private val exceptionHandler: CoroutineExceptionHandler,
    private val onLibrarySnapshotPublished: (Map<Long, Song>, Boolean) -> Unit,
    private val onSongDeletedFromLibrary: (Long) -> Unit,
    private val currentSongIdProvider: () -> Long?,
    private val onCurrentSongLikedChanged: (Boolean) -> Unit,
    private val onCancelWebDavAccountSync: suspend (String) -> Unit,
    private val onMarkWebDavSync: (String, Boolean) -> Unit,
    private val onLocalLyricsUpdated: () -> Unit = {},
) {

    // ═══ State Flows ═══
    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    val scanState: StateFlow<LibraryScanState> = repository.scanState

    private val _allSongs = MutableStateFlow<List<Song>>(emptyList())
    val allSongs: StateFlow<List<Song>> = _allSongs.asStateFlow()

    private val _songsByIdMap = MutableStateFlow<Map<Long, Song>>(emptyMap())
    val songsByIdMap: StateFlow<Map<Long, Song>> = _songsByIdMap.asStateFlow()

    private val _albums = MutableStateFlow<List<Album>>(emptyList())
    val albums: StateFlow<List<Album>> = _albums.asStateFlow()

    private val _artists = MutableStateFlow<List<Artist>>(emptyList())
    val artists: StateFlow<List<Artist>> = _artists.asStateFlow()

    private val _folders = MutableStateFlow<List<Folder>>(emptyList())
    val folders: StateFlow<List<Folder>> = _folders.asStateFlow()

    private val _genres = MutableStateFlow<List<Genre>>(emptyList())
    val genres: StateFlow<List<Genre>> = _genres.asStateFlow()

    private val _yearGroups = MutableStateFlow<List<YearGroup>>(emptyList())
    val yearGroups: StateFlow<List<YearGroup>> = _yearGroups.asStateFlow()

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val playlists: StateFlow<List<Playlist>> = _playlists.asStateFlow()

    private val _favoriteSongIds = MutableStateFlow<Set<Long>>(emptySet())
    val favoriteSongIds: StateFlow<Set<Long>> = _favoriteSongIds.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _sortOption = MutableStateFlow(SortOption.TITLE_AZ)
    val sortOption: StateFlow<SortOption> = _sortOption.asStateFlow()

    private val _minAudioDurationSec = MutableStateFlow(DEFAULT_MIN_DURATION_SEC)
    val minAudioDurationSec: StateFlow<Int> = _minAudioDurationSec.asStateFlow()

    private val _libraryScanMode = MutableStateFlow(LibraryScanMode.DEFAULT_MEDIASTORE)
    val libraryScanMode: StateFlow<LibraryScanMode> = _libraryScanMode.asStateFlow()

    private val _customScanFolders = MutableStateFlow<Set<String>>(emptySet())
    val customScanFolders: StateFlow<Set<String>> = _customScanFolders.asStateFlow()

    private val _safScanUris = MutableStateFlow<Set<String>>(emptySet())
    val safScanUris: StateFlow<Set<String>> = _safScanUris.asStateFlow()

    // ═══ Internal Jobs, Locks & Dispatchers ═══
    private val preloadArtDispatcher = AppDispatchers.newBackgroundDispatcher(
        threads = PRELOAD_ART_CONCURRENCY,
        namePrefix = "PD-ArtPreload",
        priority = Process.THREAD_PRIORITY_BACKGROUND,
    )
    private val preloadArtScope = CoroutineScope(SupervisorJob() + preloadArtDispatcher + exceptionHandler)

    private val libraryStateMutex = Mutex()
    private val playlistMutex = Mutex()
    private val knownHistorySongIdsLock = Any()
    private val scanGeneration = AtomicLong(0L)
    private val recordPlayGeneration = AtomicLong(0L)

    private var preloadArtJob: Job? = null
    private var libraryScanJob: Job? = null
    private var recordPlayJob: Job? = null
    private var knownHistorySongIds: MutableSet<Long>? = null

    @Volatile
    private var hasCompletedInitialSync: Boolean = false

    @Volatile
    private var pendingRecordPlaySongId: Long = -1L

    @Volatile
    private var lastRecordedPlaySongId: Long = -1L

    @Volatile
    private var lastRecordedPlayElapsedMs: Long = 0L

    // ═══ Initialization & Lifecycle ═══
    fun initialize() {
        val defaultMinSec = if (prefs.getBoolean(PREF_FILTER_SHORT_AUDIO, true)) DEFAULT_MIN_DURATION_SEC else 0
        _minAudioDurationSec.value = prefs.getInt(PREF_MIN_AUDIO_DURATION_SEC, defaultMinSec).coerceAtLeast(0)
        _libraryScanMode.value = PermissionHelper.getScanMode(app)
        _customScanFolders.value = (prefs.getStringSet(PREF_CUSTOM_SCAN_FOLDERS, emptySet()) ?: emptySet())
            .asSequence()
            .map { it.replace('\\', '/').trimEnd('/') }
            .filter { it.isNotBlank() }
            .toSet()
        _safScanUris.value = (prefs.getStringSet(PREF_SAF_SCAN_URIS, emptySet()) ?: emptySet())
            .asSequence()
            .filter { it.isNotBlank() }
            .toSet()
        val savedSort = prefs.getString(PREF_SORT_OPTION, SortOption.TITLE_AZ.name) ?: SortOption.TITLE_AZ.name
        _sortOption.value = runCatching { SortOption.valueOf(savedSort) }.getOrDefault(SortOption.TITLE_AZ)
        refreshPlaylists()
    }

    fun release() {
        libraryScanJob?.cancel()
        recordPlayJob?.cancel()
        preloadArtJob?.cancel()
        preloadArtScope.coroutineContext[Job]?.invokeOnCompletion {
            runCatching { preloadArtDispatcher.close() }
        }
        preloadArtScope.cancel()
    }

    // ═══ Search, Sort & Scan Settings ═══
    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun updateSortOption(option: SortOption) {
        _sortOption.value = option
        prefs.edit { putString(PREF_SORT_OPTION, option.name) }
    }

    fun setMinAudioDurationSec(seconds: Int) {
        val clamped = seconds.coerceAtLeast(0)
        _minAudioDurationSec.value = clamped
        prefs.edit {
            putInt(PREF_MIN_AUDIO_DURATION_SEC, clamped)
            putBoolean(PREF_FILTER_SHORT_AUDIO, clamped > 0)
        }
        loadMusic(forceRescan = true)
    }

    fun setLibraryScanMode(mode: LibraryScanMode) {
        if (_libraryScanMode.value == mode) return
        _libraryScanMode.value = mode
        PermissionHelper.setScanMode(app, mode)
        loadMusic(forceRescan = true)
    }

    fun addCustomScanFolder(folderPath: String?, safTreeUri: Uri?) {
        var changed = false
        val normPath = folderPath?.replace('\\', '/')?.trimEnd('/').orEmpty()
        if (normPath.isNotBlank() && _customScanFolders.value.none { it.equals(normPath, ignoreCase = true) }) {
            val updatedPaths = _customScanFolders.value + normPath
            _customScanFolders.value = updatedPaths
            prefs.edit { putStringSet(PREF_CUSTOM_SCAN_FOLDERS, HashSet(updatedPaths)) }
            changed = true
        }
        val uriStr = safTreeUri?.toString().orEmpty()
        if (uriStr.isNotBlank() && _safScanUris.value.none { it.equals(uriStr, ignoreCase = true) }) {
            val updatedUris = _safScanUris.value + uriStr
            _safScanUris.value = updatedUris
            prefs.edit { putStringSet(PREF_SAF_SCAN_URIS, HashSet(updatedUris)) }
            changed = true
        }
        if (changed) loadMusic(forceRescan = true)
    }

    fun removeCustomScanFolder(folderPath: String) {
        val norm = folderPath.replace('\\', '/').trimEnd('/')
        val resolvedFromUri = if (folderPath.startsWith("content://", ignoreCase = true)) {
            runCatching { resolveDocumentTreeToFilePath(folderPath.toUri()) }.getOrNull()
                ?.replace('\\', '/')?.trimEnd('/')
        } else {
            null
        }
        val updatedPaths = _customScanFolders.value.asSequence().filterNot { path ->
            path.equals(norm, ignoreCase = true) ||
                (!resolvedFromUri.isNullOrBlank() && path.equals(resolvedFromUri, ignoreCase = true))
        }.toSet()
        val removedUris = ArrayList<String>()
        val updatedUris = _safScanUris.value.asSequence().filterNot { uriStr ->
            val shouldRemove = uriStr.equals(folderPath, ignoreCase = true) || runCatching {
                val resolved = resolveDocumentTreeToFilePath(uriStr.toUri())
                    ?.replace('\\', '/')
                    ?.trimEnd('/')
                if (!resolved.isNullOrBlank()) {
                    resolved.equals(norm, ignoreCase = true) ||
                        (!resolvedFromUri.isNullOrBlank() && resolved.equals(resolvedFromUri, ignoreCase = true))
                } else {
                    val suffix = norm.substringAfterLast('/')
                    suffix.isNotBlank() && Uri.decode(uriStr).replace('\\', '/').trimEnd('/')
                        .endsWith("/$suffix", ignoreCase = true)
                }
            }.getOrDefault(false)
            if (shouldRemove) removedUris.add(uriStr)
            shouldRemove
        }.toSet()

        if ((updatedPaths != _customScanFolders.value) || (updatedUris != _safScanUris.value)) {
            _customScanFolders.value = updatedPaths
            _safScanUris.value = updatedUris
            prefs.edit {
                putStringSet(PREF_CUSTOM_SCAN_FOLDERS, HashSet(updatedPaths))
                putStringSet(PREF_SAF_SCAN_URIS, HashSet(updatedUris))
            }
            removedUris.forEach { uriStr ->
                runCatching {
                    app.contentResolver.releasePersistableUriPermission(
                        uriStr.toUri(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            loadMusic(forceRescan = true)
        }
    }

    fun applyBackupScanSettings(
        minDurationSec: Int?,
        customFolders: Set<String>?,
        safUris: Set<String>?,
        sortOption: SortOption?,
    ) {
        minDurationSec?.let { _minAudioDurationSec.value = it.coerceAtLeast(0) }
        customFolders?.let { _customScanFolders.value = it }
        safUris?.let { _safScanUris.value = it }
        sortOption?.let { _sortOption.value = it }
    }

    fun updateEnrichedSongInCatalog(enriched: Song) {
        val currentMap = _songsByIdMap.value
        if (currentMap[enriched.id] == null) return
        _songsByIdMap.update { it + (enriched.id to enriched) }
        _allSongs.update { list -> list.map { if (it.id == enriched.id) enriched else it } }
    }

    // ═══ Scanning & Hydration ═══
    fun onPermissionGranted(allowAutoScan: Boolean = false) = loadMusic(autoScan = allowAutoScan)

    fun cancelLibraryScan() {
        scanGeneration.incrementAndGet()
        libraryScanJob?.cancel()
        libraryScanJob = null
        _isScanning.value = false
        repository.resetLibraryScanState()
    }

    fun loadMusic(
        forceRescan: Boolean = false,
        clearArtCache: Boolean = false,
        silent: Boolean = false,
        fullMetadataRefresh: Boolean = false,
        autoScan: Boolean = false,
    ) {
        val explicitTrigger = forceRescan || clearArtCache || fullMetadataRefresh
        if (!explicitTrigger && (hasCompletedInitialSync || (libraryScanJob?.isActive == true))) return
        if (silent && (libraryScanJob?.isActive == true)) return

        val myGeneration = scanGeneration.incrementAndGet()
        libraryScanJob?.cancel()
        libraryScanJob = scope.launch(exceptionHandler) {
            if (_allSongs.value.isEmpty() && !clearArtCache) {
                hydrateCatalogFromDbCache()
            }

            var initialScanDone = prefs.getBoolean(PREF_INITIAL_LIBRARY_SCAN_COMPLETED, false)
            if (!initialScanDone && _allSongs.value.isNotEmpty() && PermissionHelper.isWelcomeCompleted(app)) {
                initialScanDone = true
                prefs.edit { putBoolean(PREF_INITIAL_LIBRARY_SCAN_COMPLETED, true) }
            }
            if (!explicitTrigger && !autoScan && initialScanDone) {
                hasCompletedInitialSync = true
                return@launch
            }

            _isScanning.value = true
            val scanStartMs = SystemClock.elapsedRealtime()
            try {
                val artManager = AlbumArtManager.getInstance(app)
                val needsParserMigration =
                    prefs.getInt(PREF_METADATA_PARSER_VERSION, 0) < CURRENT_METADATA_PARSER_VERSION
                val forceFullRefresh = clearArtCache || needsParserMigration || fullMetadataRefresh
                val shouldInvalidateAllArt = clearArtCache || needsParserMigration

                if (shouldInvalidateAllArt) {
                    withContext(Dispatchers.IO) { artManager.invalidateAllForRescan() }
                }

                val cloudAccountsToSync = if (!silent) {
                    webDavAccountRepo.accounts.value.filter { it.enabled && it.scanFolders.isNotEmpty() }
                } else {
                    emptyList()
                }
                val config = LibraryScanConfig(
                    scanMode = _libraryScanMode.value,
                    minDurationMs = _minAudioDurationSec.value * 1_000L,
                    customScanFolders = _customScanFolders.value,
                    safTreeUris = _safScanUris.value,
                    forceFullMetadataRefresh = forceFullRefresh,
                    clearArtCache = shouldInvalidateAllArt,
                )

                val result = repository.runIncrementalScan(
                    config = config,
                    emitCompleted = cloudAccountsToSync.isEmpty(),
                )
                if (scanGeneration.get() != myGeneration) return@launch

                prefs.edit { putInt(PREF_METADATA_PARSER_VERSION, CURRENT_METADATA_PARSER_VERSION) }

                val hasLibraryDelta = (result.addedCount > 0) || (result.updatedCount > 0) || (result.removedCount > 0)
                if (hasLibraryDelta || _allSongs.value.isEmpty() || shouldInvalidateAllArt) {
                    if (!shouldInvalidateAllArt && result.affectedAlbumKeys.isNotEmpty()) {
                        withContext(Dispatchers.IO) { artManager.invalidateAlbumArts(result.affectedAlbumKeys) }
                    }
                    val projections = repository.extractLibraryProjections(
                        songs = result.songs,
                        preloadedAlbums = result.albums,
                    )
                    publishLibrarySnapshot(
                        songs = result.songs,
                        albums = projections.albums,
                        artists = projections.artists,
                        folders = projections.folders,
                        genres = projections.genres,
                        yearGroups = projections.yearGroups,
                        targetPreloadAlbumKeys = if (!shouldInvalidateAllArt && _allSongs.value.isNotEmpty()) {
                            result.newlyAddedOrUpdatedAlbumKeys
                        } else {
                            null
                        },
                    )
                } else if (result.playlistsChanged) {
                    refreshPlaylists()
                }

                if (cloudAccountsToSync.isNotEmpty()) {
                    syncCloudAccountsDuringScan(
                        accounts = cloudAccountsToSync,
                        localResult = result,
                        minDurationMs = config.minDurationMs,
                        shouldInvalidateAllArt = shouldInvalidateAllArt,
                        myGeneration = myGeneration,
                        scanStartMs = scanStartMs,
                    )
                } else if (result.lyricsChanged) {
                    onLocalLyricsUpdated()
                }

                if (scanGeneration.get() != myGeneration) return@launch
                hasCompletedInitialSync = true
                prefs.edit { putBoolean(PREF_INITIAL_LIBRARY_SCAN_COMPLETED, true) }

                PDLog.i(
                    PDLog.SCANNER,
                    "SCAN_DONE",
                    "ms=${SystemClock.elapsedRealtime() - scanStartMs} total=${result.songs.size} " +
                        "albums=${result.albums.size} added=${result.addedCount} updated=${result.updatedCount} " +
                        "removed=${result.removedCount} unchanged=${result.unchangedCount}",
                )
            } catch (ce: CancellationException) {
                repository.resetLibraryScanState()
                throw ce
            } catch (t: Throwable) {
                repository.resetLibraryScanState()
                PDLog.e(PDLog.SCANNER, "SCAN_ERR", "err=${t.message}", t)
            } finally {
                if (scanGeneration.get() == myGeneration) _isScanning.value = false
            }
        }
    }

    suspend fun refreshLibraryFromDbCache(
        useDbAlbums: Boolean = true,
        preloadArtwork: Boolean = true,
        allowPlaybackRestore: Boolean = true,
    ) {
        val songs = repository.getCachedSongs()
        val cachedAlbums = if (useDbAlbums) repository.getCachedAlbums().takeIf { it.isNotEmpty() } else null
        val projections = repository.extractLibraryProjections(songs = songs, preloadedAlbums = cachedAlbums)
        publishLibrarySnapshot(
            songs = songs,
            albums = projections.albums,
            artists = projections.artists,
            folders = projections.folders,
            genres = projections.genres,
            yearGroups = projections.yearGroups,
            runArtworkPreload = preloadArtwork,
            allowPlaybackRestore = allowPlaybackRestore,
        )
    }

    // ═══ Playlists, Favorites & History ═══
    fun refreshPlaylists() {
        scope.launch(exceptionHandler) {
            playlistMutex.withLock {
                val nextPlaylists = repository.getAllPlaylists()
                val nextFavorites = repository.getAllFavoriteSongIds()
                _playlists.value = nextPlaylists
                _favoriteSongIds.value = nextFavorites
                currentSongIdProvider()?.let { songId ->
                    onCurrentSongLikedChanged(nextFavorites.contains(songId))
                }
            }
        }
    }

    fun toggleLike() {
        val activeSongId = currentSongIdProvider() ?: return
        val song = _songsByIdMap.value[activeSongId] ?: _allSongs.value.firstOrNull { it.id == activeSongId }
        if (song != null) {
            toggleLikeSong(song)
        } else {
            toggleLikeById(activeSongId)
        }
    }

    fun toggleLikeSong(song: Song) = toggleLikeById(song.id)

    fun createPlaylist(name: String, onCreated: ((Long) -> Unit)? = null) {
        scope.launch(exceptionHandler) {
            val newId = playlistMutex.withLock {
                val createdId = repository.createPlaylist(name)
                if (createdId > 0L) _playlists.value = repository.getAllPlaylists()
                createdId
            }
            if (newId > 0L) onCreated?.invoke(newId)
        }
    }

    fun createPlaylistWithSongs(name: String, songs: List<Song>, onCreated: ((Long) -> Unit)? = null) {
        scope.launch(exceptionHandler) {
            val newId = playlistMutex.withLock {
                val createdId = repository.createPlaylist(name)
                if (createdId > 0L) {
                    val distinctIds = songs.asSequence().map { it.id }.distinct().toList()
                    if (distinctIds.isNotEmpty()) repository.addSongsToPlaylist(createdId, distinctIds)
                    _playlists.value = repository.getAllPlaylists()
                }
                createdId
            }
            if (newId > 0L) onCreated?.invoke(newId)
        }
    }

    fun deletePlaylist(playlistId: Long) {
        if ((playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) || (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID)) return
        scope.launch(exceptionHandler) {
            playlistMutex.withLock {
                if (repository.deletePlaylist(playlistId)) _playlists.value = repository.getAllPlaylists()
            }
        }
    }

    fun renamePlaylist(playlistId: Long, newName: String) {
        if ((playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) || (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID)) return
        scope.launch(exceptionHandler) {
            playlistMutex.withLock {
                if (repository.renamePlaylist(playlistId, newName)) _playlists.value = repository.getAllPlaylists()
            }
        }
    }

    fun addSongToPlaylist(playlistId: Long, songId: Long) {
        if (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) return
        scope.launch(exceptionHandler) {
            playlistMutex.withLock {
                if (!repository.addSongToPlaylist(playlistId, songId)) return@withLock
                _playlists.value = repository.getAllPlaylists()
                if (playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) {
                    _favoriteSongIds.value = repository.getAllFavoriteSongIds()
                    if (currentSongIdProvider() == songId) onCurrentSongLikedChanged(true)
                }
            }
        }
    }

    fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        scope.launch(exceptionHandler) {
            playlistMutex.withLock {
                if (!repository.removeSongFromPlaylist(playlistId, songId)) return@withLock
                if (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) {
                    synchronized(knownHistorySongIdsLock) { knownHistorySongIds?.remove(songId) }
                } else if (playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) {
                    _favoriteSongIds.value = repository.getAllFavoriteSongIds()
                    if (currentSongIdProvider() == songId) onCurrentSongLikedChanged(false)
                }
                _playlists.value = repository.getAllPlaylists()
            }
        }
    }

    suspend fun updatePlaylistSongs(playlistId: Long, orderedSongIds: List<Long>): Boolean {
        if ((playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) || (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID)) {
            return false
        }
        return withContext(NonCancellable) {
            playlistMutex.withLock {
                val updated = repository.replacePlaylistSongs(playlistId, orderedSongIds)
                if (updated) _playlists.value = repository.getAllPlaylists()
                updated
            }
        }
    }

    fun clearPlaybackHistory() {
        scope.launch(exceptionHandler) {
            playlistMutex.withLock {
                if (!repository.clearPlaybackHistory()) return@withLock
                synchronized(knownHistorySongIdsLock) { knownHistorySongIds?.clear() }
                _playlists.value = repository.getAllPlaylists()
            }
        }
    }

    fun removeSongFromPlaybackHistory(songId: Long) {
        scope.launch(exceptionHandler) {
            playlistMutex.withLock {
                if (!repository.removeSongFromPlaybackHistory(songId)) return@withLock
                synchronized(knownHistorySongIdsLock) { knownHistorySongIds?.remove(songId) }
                _playlists.value = repository.getAllPlaylists()
            }
        }
    }

    suspend fun getSongsForPlaylist(playlistId: Long): List<Song> {
        val ids = repository.getPlaylistSongIds(playlistId)
        val songMap = _songsByIdMap.value
        return withContext(AppDispatchers.backgroundWorker) {
            val resolvedMap = songMap.ifEmpty { _allSongs.value.associateBy { it.id } }
            ids.mapNotNull(resolvedMap::get)
        }
    }

    suspend fun getHistoryPlayCounts(): Map<Long, Int> = repository.getHistoryPlayCounts()

    fun recordSongPlayed(songId: Long) {
        val now = SystemClock.elapsedRealtime()
        if ((songId == lastRecordedPlaySongId) && ((now - lastRecordedPlayElapsedMs) < RECORD_PLAY_DEDUPE_WINDOW_MS)) {
            return
        }
        if ((songId == pendingRecordPlaySongId) && (recordPlayJob?.isActive == true)) return

        val token = recordPlayGeneration.incrementAndGet()
        pendingRecordPlaySongId = songId
        recordPlayJob?.cancel()
        recordPlayJob = scope.launch(Dispatchers.IO + exceptionHandler) {
            try {
                delay(RECORD_PLAY_DEBOUNCE_MS.milliseconds)
                ensureActive()
                lastRecordedPlaySongId = songId
                lastRecordedPlayElapsedMs = SystemClock.elapsedRealtime()

                val isNewHistorySong = synchronized(knownHistorySongIdsLock) {
                    knownHistorySongIds?.add(songId)
                } ?: run {
                    val existing = repository.getPlaylistSongIds(MusicDbHelper.HISTORY_PLAYLIST_ID).toMutableSet()
                    val added = existing.add(songId)
                    synchronized(knownHistorySongIdsLock) { knownHistorySongIds = existing }
                    added
                }
                repository.recordPlay(songId)

                if (_playlists.value.isEmpty()) {
                    val updatedPlaylists = repository.getAllPlaylists()
                    if (updatedPlaylists.isNotEmpty()) {
                        _playlists.update { cur -> if (cur.isEmpty()) updatedPlaylists else cur }
                    }
                } else if (isNewHistorySong) {
                    val nextHistoryCount = repository.getHistorySongCount()
                    _playlists.update { cur ->
                        cur.map { pl ->
                            if ((pl.id == MusicDbHelper.HISTORY_PLAYLIST_ID) && (pl.songCount != nextHistoryCount)) {
                                pl.copy(songCount = nextHistoryCount)
                            } else {
                                pl
                            }
                        }
                    }
                }
            } finally {
                if (recordPlayGeneration.get() == token) pendingRecordPlaySongId = -1L
            }
        }
    }

    // ═══ Song Deletion ═══
    fun deleteSongFromDevice(
        song: Song,
        onNeedPermission: (IntentSender) -> Unit,
        onCompleted: (Boolean) -> Unit,
    ) {
        scope.launch(exceptionHandler) {
            try {
                val pendingSender = repository.deleteSongFromDevice(song)
                if (pendingSender != null) {
                    onNeedPermission(pendingSender)
                } else {
                    finalizeSongDeletionInternal(song, removeFromDb = false)
                    onCompleted(true)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                PDLog.e(PDLog.UI, "SONG_DELETE_ERR", "songId=${song.id} err=${e.message}", e)
                onCompleted(false)
            }
        }
    }

    fun finalizeSongDeletion(song: Song) {
        scope.launch(exceptionHandler) {
            finalizeSongDeletionInternal(song, removeFromDb = true)
        }
    }

    // ═══ Private Helpers ═══
    private fun toggleLikeById(songId: Long) {
        scope.launch(exceptionHandler) {
            playlistMutex.withLock {
                val isNowFavorite = repository.toggleFavorite(songId)
                val nextFavorites = repository.getAllFavoriteSongIds()
                val nextPlaylists = repository.getAllPlaylists()
                _favoriteSongIds.value = nextFavorites
                _playlists.value = nextPlaylists
                if (currentSongIdProvider() == songId) {
                    onCurrentSongLikedChanged(isNowFavorite)
                }
            }
        }
    }

    private suspend fun hydrateCatalogFromDbCache() {
        try {
            val cachedSongs = repository.getCachedSongs()
            if (cachedSongs.isEmpty()) return
            val cachedAlbums = repository.getCachedAlbums().takeIf { it.isNotEmpty() }
            val projections = repository.extractLibraryProjections(
                songs = cachedSongs,
                preloadedAlbums = cachedAlbums,
            )
            publishLibrarySnapshot(
                songs = cachedSongs,
                albums = projections.albums,
                artists = projections.artists,
                folders = projections.folders,
                genres = projections.genres,
                yearGroups = projections.yearGroups,
                targetPreloadAlbumKeys = null,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PDLog.e(PDLog.SCANNER, "CACHE_HYDRATE_ERR", "err=${t.message}", t)
        }
    }

    private suspend fun syncCloudAccountsDuringScan(
        accounts: List<com.quandot.musicplayer.core.model.WebDavAccount>,
        localResult: ScanDeltaResult,
        minDurationMs: Long,
        shouldInvalidateAllArt: Boolean,
        myGeneration: Long,
        scanStartMs: Long,
    ) {
        var cloudAdded = 0
        var cloudUpdated = 0
        var cloudRemoved = 0
        var cloudLyricsChanged = false
        val cloudAffectedAlbumKeys = HashSet<String>()
        val cloudWarmedAlbumKeys = HashSet<String>()
        val localBaseCount = localResult.songs.size
        val lastProgressiveRefreshMs = AtomicLong(0L)

        for (account in accounts) {
            currentCoroutineContext().ensureActive()
            if (scanGeneration.get() != myGeneration) return
            onCancelWebDavAccountSync(account.id)
            repository.updateLibraryScanProgress(localBaseCount, localBaseCount, account.alias)

            onMarkWebDavSync(account.id, true)
            val cloudResult = try {
                repository.syncWebDavAccount(
                    accountId = account.id,
                    minDurationMs = minDurationMs,
                    onProgress = { scanned, total, _ ->
                        if (scanGeneration.get() == myGeneration) {
                            repository.updateLibraryScanProgress(
                                localBaseCount + scanned,
                                localBaseCount + total,
                                account.alias,
                            )
                        }
                    },
                    onBatchCommitted = {
                        val nowMs = SystemClock.elapsedRealtime()
                        val prevMs = lastProgressiveRefreshMs.get()
                        if ((scanGeneration.get() == myGeneration) &&
                            ((nowMs - prevMs) >= WEBDAV_PROGRESSIVE_REFRESH_INTERVAL_MS) &&
                            lastProgressiveRefreshMs.compareAndSet(prevMs, nowMs)
                        ) {
                            refreshLibraryFromDbCache(
                                useDbAlbums = false,
                                preloadArtwork = false,
                                allowPlaybackRestore = false,
                            )
                        }
                    },
                )
            } finally {
                onMarkWebDavSync(account.id, false)
            }

            cloudAdded += cloudResult.addedCount
            cloudUpdated += cloudResult.updatedCount
            cloudRemoved += cloudResult.removedCount
            if (cloudResult.lyricsChanged) cloudLyricsChanged = true
            cloudAffectedAlbumKeys.addAll(cloudResult.affectedAlbumKeys)
            cloudWarmedAlbumKeys.addAll(cloudResult.warmedAlbumKeys)
        }

        if (scanGeneration.get() != myGeneration) return
        if (localResult.lyricsChanged || cloudLyricsChanged) {
            onLocalLyricsUpdated()
        }
        if ((cloudAdded > 0) || (cloudUpdated > 0) || (cloudRemoved > 0)) {
            val keysToInvalidate = cloudAffectedAlbumKeys - cloudWarmedAlbumKeys
            if (!shouldInvalidateAllArt && keysToInvalidate.isNotEmpty()) {
                val artManager = AlbumArtManager.getInstance(app)
                withContext(Dispatchers.IO) { artManager.invalidateAlbumArts(keysToInvalidate) }
            }
            refreshLibraryFromDbCache(allowPlaybackRestore = true)
        }
        repository.completeLibraryScanState(
            added = localResult.addedCount + cloudAdded,
            updated = localResult.updatedCount + cloudUpdated,
            removed = localResult.removedCount + cloudRemoved,
            durationMs = (SystemClock.elapsedRealtime() - scanStartMs).coerceAtLeast(localResult.durationMs),
        )
    }

    private suspend fun publishLibrarySnapshot(
        songs: List<Song>,
        albums: List<Album>,
        artists: List<Artist>,
        folders: List<Folder>,
        genres: List<Genre>,
        yearGroups: List<YearGroup>,
        targetPreloadAlbumKeys: Set<String>? = null,
        runArtworkPreload: Boolean = true,
        allowPlaybackRestore: Boolean = true,
    ) {
        libraryStateMutex.withLock {
            val byId = withContext(AppDispatchers.backgroundWorker) {
                PerfTrace.section("PD:VM:IndexAlbumArtSources") {
                    AlbumArtManager.getInstance(app).indexLibrarySources(songs, albums)
                    songs.associateBy { it.id }
                }
            }
            withContext(Dispatchers.Main.immediate) {
                PerfTrace.section("PD:VM:PublishSnapshot") {
                    _songsByIdMap.value = byId
                    _allSongs.value = songs
                    _albums.value = albums
                    _artists.value = artists
                    _folders.value = folders
                    _genres.value = genres
                    _yearGroups.value = yearGroups
                    refreshPlaylists()
                    if (runArtworkPreload) preloadAlbumArtIntoRam(songs, albums, targetPreloadAlbumKeys)
                    onLibrarySnapshotPublished(byId, allowPlaybackRestore)
                }
            }
        }
    }

    private suspend fun finalizeSongDeletionInternal(song: Song, removeFromDb: Boolean) {
        if (removeFromDb) repository.removeSongFromLocalDb(song.id)
        withContext(Dispatchers.IO) {
            AlbumArtManager.getInstance(app).invalidateAlbumArt(
                albumId = song.albumId,
                albumName = song.album,
                albumArtist = song.albumArtist.ifBlank { song.artist },
            )
        }
        libraryStateMutex.withLock {
            val updatedSongs = _allSongs.value.filterNot { it.id == song.id }
            val projections = repository.extractLibraryProjections(updatedSongs)
            val byId = withContext(AppDispatchers.backgroundWorker) {
                AlbumArtManager.getInstance(app).indexLibrarySources(updatedSongs, projections.albums)
                updatedSongs.associateBy { it.id }
            }
            withContext(Dispatchers.Main.immediate) {
                _songsByIdMap.value = byId
                _allSongs.value = updatedSongs
                _albums.value = projections.albums
                _artists.value = projections.artists
                _folders.value = projections.folders
                _genres.value = projections.genres
                _yearGroups.value = projections.yearGroups
            }
        }
        withContext(Dispatchers.Main.immediate) {
            onSongDeletedFromLibrary(song.id)
        }
        refreshPlaylists()
    }

    private fun preloadAlbumArtIntoRam(
        songs: List<Song>,
        albums: List<Album>,
        targetAlbumKeys: Set<String>? = null,
    ) {
        preloadArtJob?.cancel()
        if ((targetAlbumKeys != null) && targetAlbumKeys.isEmpty()) return
        if (songs.isEmpty() && albums.isEmpty()) return

        preloadArtJob = preloadArtScope.launch {
            val cardTargets = LinkedHashMap<String, AlbumArtRequest>(PRELOAD_MAX_ALBUM_THUMBS)
            val thumbTargets = LinkedHashMap<String, AlbumArtRequest>(PRELOAD_MAX_SONG_THUMBS)
            if (targetAlbumKeys != null) {
                for (album in albums) {
                    val req = album.toAlbumArtRequest()
                    if (req.albumKey in targetAlbumKeys) {
                        cardTargets.putIfAbsent(req.albumKey, req)
                        if (cardTargets.size >= PRELOAD_MAX_ALBUM_THUMBS) break
                    }
                }
                for (song in songs) {
                    val req = song.toAlbumArtRequest()
                    if ((req.albumKey in targetAlbumKeys) && (req.albumKey !in cardTargets)) {
                        thumbTargets.putIfAbsent(req.albumKey, req)
                        if (thumbTargets.size >= PRELOAD_MAX_SONG_THUMBS) break
                    }
                }
            } else {
                for (album in albums.take(PRELOAD_MAX_ALBUM_THUMBS)) {
                    val req = album.toAlbumArtRequest()
                    cardTargets.putIfAbsent(req.albumKey, req)
                }
                for (song in songs.take(PRELOAD_MAX_SONG_THUMBS)) {
                    val req = song.toAlbumArtRequest()
                    if (req.albumKey !in cardTargets) thumbTargets.putIfAbsent(req.albumKey, req)
                }
            }
            if (cardTargets.isEmpty() && thumbTargets.isEmpty()) return@launch

            val artManager = AlbumArtManager.getInstance(app)
            val runtime = Runtime.getRuntime()
            fun hasMemoryHeadroom(): Boolean {
                val used = runtime.totalMemory() - runtime.freeMemory()
                return (used.toFloat() / runtime.maxMemory().toFloat()) < PRELOAD_MEMORY_HEADROOM_RATIO
            }
            fun shouldPreload(req: AlbumArtRequest, bucket: ArtResolutionBucket): Boolean {
                val isCloud = isWebDavUri(req.songContentUri) || isWebDavPath(req.songPath)
                return !isCloud || artManager.hasDiskCachedArt(req.albumKey, bucket)
            }

            val preloadSemaphore = Semaphore(permits = 4)
            coroutineScope {
                for (req in cardTargets.values) {
                    if (!isActive || !hasMemoryHeadroom()) break
                    if (!shouldPreload(req, ArtResolutionBucket.CARD)) continue
                    launch {
                        preloadSemaphore.withPermit {
                            if (!isActive || !hasMemoryHeadroom()) return@withPermit
                            runSuspendCatching { artManager.loadEntry(req, ArtResolutionBucket.CARD) }
                        }
                    }
                }
                for (req in thumbTargets.values) {
                    if (!isActive || !hasMemoryHeadroom()) break
                    if (!shouldPreload(req, ArtResolutionBucket.THUMBNAIL)) continue
                    launch {
                        preloadSemaphore.withPermit {
                            if (!isActive || !hasMemoryHeadroom()) return@withPermit
                            runSuspendCatching { artManager.loadEntry(req, ArtResolutionBucket.THUMBNAIL) }
                        }
                    }
                }
            }
        }
    }
}
