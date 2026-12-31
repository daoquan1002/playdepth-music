/** MusicWebDavController — Cohesive owner of WebDAV accounts, synchronized sync/delete lifecycles, browse/play, and offline cache. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.mapWebDavAudioEntriesToSongs
import com.quandot.musicplayer.core.common.resolveWebDavSongForBrowse
import com.quandot.musicplayer.core.common.runSuspendCatching
import com.quandot.musicplayer.core.database.MusicRepository
import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository
import com.quandot.musicplayer.core.network.webdav.WebDavClient
import com.quandot.musicplayer.core.network.webdav.WebDavHttpClientFactory
import com.quandot.musicplayer.core.network.webdav.WebDavLibraryScanner
import com.quandot.musicplayer.core.network.webdav.WebDavOfflineCacheManager
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavConnectionResult
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.computeStableWebDavSongId

// ═══ Atomic Sync Reference Counter ═══
internal class WebDavSyncRefCounter {
    private val lock = Any()
    private val counts = HashMap<String, Int>()
    private val _activeIds = MutableStateFlow<Set<String>>(emptySet())
    val activeIds: StateFlow<Set<String>> = _activeIds.asStateFlow()

    fun markStarted(accountId: String) {
        synchronized(lock) {
            val next = (counts[accountId] ?: 0) + 1
            counts[accountId] = next
            if (next == 1) _activeIds.value = counts.keys.toSet()
        }
    }

    fun markEnded(accountId: String) {
        synchronized(lock) {
            val prev = counts[accountId] ?: return
            if (prev <= 1) {
                counts.remove(accountId)
                _activeIds.value = counts.keys.toSet()
            } else {
                counts[accountId] = prev - 1
            }
        }
    }

    fun clearAccount(accountId: String) {
        synchronized(lock) {
            if (counts.remove(accountId) != null) {
                _activeIds.value = counts.keys.toSet()
            }
        }
    }
}

// ═══ WebDAV Controller ═══
internal class MusicWebDavController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val repository: MusicRepository,
    private val webDavAccountRepo: WebDavAccountRepository,
    private val webDavClient: WebDavClient,
    private val webDavOfflineCache: WebDavOfflineCacheManager,
    private val exceptionHandler: CoroutineExceptionHandler,
    private val songsByIdProvider: () -> Map<Long, Song>,
    private val minAudioDurationSecProvider: () -> Int,
    private val currentSongProvider: () -> Song?,
    private val onRefreshLibraryFromDbCache: suspend (Boolean, Boolean, Boolean) -> Unit,
    private val onPlaySong: (Song, List<Song>, String) -> Unit,
    private val onPlayAll: (List<Song>, Int, String) -> Unit,
    private val onShuffleAll: (List<Song>, String) -> Unit,
    private val onPlayNext: (Song) -> Unit,
    private val onAddToQueue: (Song) -> Unit,
    private val onAddSongsToQueue: (List<Song>, String?) -> Int,
    private val onSongEnriched: (Song) -> Unit,
    private val onPurgeDeletedAccountFromQueue: (String) -> Unit,
    private val onLocalLyricsUpdated: () -> Unit = {},
) {

    // ═══ State Flows ═══
    val webDavAccounts: StateFlow<List<WebDavAccount>> = webDavAccountRepo.accounts
    val webDavCacheSizeBytes: StateFlow<Long> = webDavOfflineCache.cacheSizeBytes
    val webDavCacheAutoCleanEnabled: StateFlow<Boolean> = webDavOfflineCache.autoCleanEnabled
    val webDavCacheMaxSizeMb: StateFlow<Int> = webDavOfflineCache.maxCacheSizeMb

    private val syncRefCounter = WebDavSyncRefCounter()
    val webDavSyncingAccountIds: StateFlow<Set<String>> = syncRefCounter.activeIds

    // ═══ Concurrency & Job Tracking ═══
    private val saveAccountMutex = Mutex()
    private val accountMutexes = ConcurrentHashMap<String, Mutex>()
    private val syncJobs = ConcurrentHashMap<String, Job>()
    private val probeJobs = ConcurrentHashMap<Long, Job>()
    private var deferredPlayProbeJob: Job? = null

    private fun accountMutex(accountId: String): Mutex =
        accountMutexes.computeIfAbsent(accountId) { Mutex() }

    // ═══ Sync Coordination Hooks ═══
    fun markSyncState(accountId: String, started: Boolean) {
        if (started) syncRefCounter.markStarted(accountId) else syncRefCounter.markEnded(accountId)
    }

    suspend fun cancelAndAwaitAccountSync(accountId: String) {
        syncJobs.remove(accountId)?.cancelAndJoin()
    }

    fun release() {
        syncJobs.values.forEach { it.cancel() }
        syncJobs.clear()
        deferredPlayProbeJob?.cancel()
        deferredPlayProbeJob = null
        probeJobs.values.forEach { it.cancel() }
        probeJobs.clear()
    }

    // ═══ Account Management ═══
    suspend fun getWebDavAccountPassword(accountId: String): String =
        withContext(Dispatchers.IO) {
            webDavAccountRepo.getCredentials(accountId)?.second.orEmpty()
        }

    fun saveWebDavAccount(
        account: WebDavAccount,
        password: String?,
        onError: ((Throwable) -> Unit)? = null,
        onSaved: ((WebDavAccount) -> Unit)? = null,
    ) {
        scope.launch(exceptionHandler) {
            runSuspendCatching {
                saveAccountMutex.withLock {
                    withContext(Dispatchers.IO) {
                        val upserted = webDavAccountRepo.upsertAccount(account, password)
                        WebDavHttpClientFactory.getInstance().invalidateAccount(upserted.id)
                        webDavClient.invalidateDirectoryCache(upserted.id)
                        upserted
                    }
                }
            }.onSuccess { saved ->
                onSaved?.invoke(saved)
            }.onFailure { err ->
                PDLog.e(PDLog.SCANNER, "WEBDAV_SAVE_ERR", "err=${err.message}", err)
                onError?.invoke(err)
            }
        }
    }

    fun deleteWebDavAccount(accountId: String) {
        scope.launch(exceptionHandler) {
            syncJobs.remove(accountId)?.cancelAndJoin()
            accountMutex(accountId).withLock {
                withContext(Dispatchers.IO) {
                    webDavAccountRepo.deleteAccount(accountId)
                    WebDavHttpClientFactory.getInstance().invalidateAccount(accountId)
                    webDavClient.invalidateDirectoryCache(accountId)
                    webDavOfflineCache.deleteAccountCache(accountId)
                    repository.removeWebDavAccountSongs(accountId)
                }
            }
            syncRefCounter.clearAccount(accountId)
            accountMutexes.remove(accountId)
            withContext(Dispatchers.Main.immediate) {
                onPurgeDeletedAccountFromQueue(accountId)
            }
            onRefreshLibraryFromDbCache(true, true, false)
        }
    }

    suspend fun testWebDavConnection(
        account: WebDavAccount,
        password: String,
        allowStoredFallback: Boolean = true,
    ): WebDavConnectionResult {
        val resolvedPass = if (!allowStoredFallback || password.isNotEmpty() || account.id.isBlank()) {
            password
        } else {
            withContext(Dispatchers.IO) { webDavAccountRepo.getCredentials(account.id)?.second.orEmpty() }
        }
        return webDavClient.testConnection(account, resolvedPass)
    }

    suspend fun listWebDavDirectory(
        accountId: String,
        remotePath: String,
        forceRefresh: Boolean = false,
    ): Result<Pair<List<WebDavEntry>, Boolean>> {
        val creds = withContext(Dispatchers.IO) { webDavAccountRepo.getCredentials(accountId) }
            ?: return Result.failure(IllegalStateException("Account not found"))
        return webDavClient.listDirectory(creds.first, creds.second, remotePath, forceRefresh)
    }

    fun toggleWebDavScanFolder(
        accountId: String,
        remotePath: String,
        onToggled: ((Boolean) -> Unit)? = null,
    ) {
        scope.launch(exceptionHandler) {
            val added = withContext(Dispatchers.IO) {
                webDavAccountRepo.toggleScanFolder(accountId, remotePath)
            }
            onToggled?.invoke(added)
            val account = webDavAccountRepo.accounts.value.firstOrNull { it.id == accountId }
            if (account?.enabled == true) {
                syncWebDavAccount(accountId)
            }
        }
    }

    fun syncWebDavAccount(accountId: String) {
        lateinit var launchedJob: Job
        launchedJob = scope.launch(exceptionHandler, start = CoroutineStart.LAZY) {
            val previous = syncJobs.replace(accountId, launchedJob)
            if ((previous != null) && (previous !== launchedJob)) {
                previous.cancelAndJoin()
            }
            accountMutex(accountId).withLock {
                if (webDavAccountRepo.accounts.value.none { it.id == accountId }) return@withLock
                syncRefCounter.markStarted(accountId)
                val lastProgressiveRefreshMs = AtomicLong(0L)
                try {
                    val minDurMs = minAudioDurationSecProvider() * 1_000L
                    val result = repository.syncWebDavAccount(
                        accountId = accountId,
                        minDurationMs = minDurMs,
                        onBatchCommitted = {
                            val nowMs = SystemClock.elapsedRealtime()
                            val prevMs = lastProgressiveRefreshMs.get()
                            if (((nowMs - prevMs) >= WEBDAV_PROGRESSIVE_REFRESH_INTERVAL_MS) &&
                                lastProgressiveRefreshMs.compareAndSet(prevMs, nowMs)
                            ) {
                                onRefreshLibraryFromDbCache(false, false, false)
                            }
                        },
                    )
                    val keysToInvalidate = result.affectedAlbumKeys - result.warmedAlbumKeys
                    if (keysToInvalidate.isNotEmpty()) {
                        val artManager = AlbumArtManager.getInstance(app)
                        withContext(Dispatchers.IO) { artManager.invalidateAlbumArts(keysToInvalidate) }
                    }
                    if (result.lyricsChanged) onLocalLyricsUpdated()
                    onRefreshLibraryFromDbCache(true, true, true)
                } finally {
                    syncRefCounter.markEnded(accountId)
                    syncJobs.remove(accountId, launchedJob)
                }
            }
        }
        val existing = syncJobs.putIfAbsent(accountId, launchedJob)
        if ((existing != null) && (existing !== launchedJob)) {
            existing.cancel()
            syncJobs[accountId] = launchedJob
        }
        if (!launchedJob.start()) {
            syncJobs.remove(accountId, launchedJob)
        }
    }

    // ═══ Browse, Play & Metadata Probing ═══
    fun buildWebDavSongForBrowse(account: WebDavAccount, entry: WebDavEntry): Song =
        resolveWebDavSongForBrowse(
            account = account,
            entry = entry,
            existingSongsById = songsByIdProvider(),
        )

    fun playWebDavTrack(
        account: WebDavAccount,
        entry: WebDavEntry,
        folderEntries: List<WebDavEntry>,
        folderDisplayName: String,
    ) {
        deferredPlayProbeJob?.cancel()
        val songs = mapWebDavAudioEntriesToSongs(account, folderEntries, songsByIdProvider())
        val targetId = computeStableWebDavSongId(
            WebDavUrlUtils.buildWebDavInternalUri(account.id, entry.remotePath),
        )
        val matched = songs.firstOrNull { it.id == targetId }
        val (targetSong, queue) = if (matched != null) {
            matched to songs
        } else {
            val single = buildWebDavSongForBrowse(account, entry)
            single to (if (songs.isEmpty()) listOf(single) else listOf(single) + songs)
        }
        onPlaySong(targetSong, queue, folderDisplayName)
        scheduleSettledPlayProbe(account, listOf(entry), listOf(targetSong))
    }

    fun playWebDavEntryNext(account: WebDavAccount, entry: WebDavEntry) {
        val song = buildWebDavSongForBrowse(account, entry)
        onPlayNext(song)
        probeWebDavTrackInBackground(account, entry, song)
    }

    fun addWebDavEntryToQueue(account: WebDavAccount, entry: WebDavEntry) {
        val song = buildWebDavSongForBrowse(account, entry)
        onAddToQueue(song)
        probeWebDavTrackInBackground(account, entry, song)
    }

    fun playAllWebDavEntries(
        account: WebDavAccount,
        folderEntries: List<WebDavEntry>,
        folderDisplayName: String,
    ) {
        deferredPlayProbeJob?.cancel()
        val audioEntries = folderEntries.filter { it.isAudio }
        if (audioEntries.isEmpty()) return
        val songs = mapWebDavAudioEntriesToSongs(account, audioEntries, songsByIdProvider())
        if (songs.isEmpty()) return
        onPlayAll(songs, 0, folderDisplayName)
        scheduleSettledPlayProbe(account, audioEntries, songs)
    }

    fun shuffleWebDavEntries(
        account: WebDavAccount,
        folderEntries: List<WebDavEntry>,
        folderDisplayName: String,
    ) {
        deferredPlayProbeJob?.cancel()
        val audioEntries = folderEntries.filter { it.isAudio }
        if (audioEntries.isEmpty()) return
        val songs = mapWebDavAudioEntriesToSongs(account, audioEntries, songsByIdProvider())
        if (songs.isEmpty()) return
        onShuffleAll(songs, folderDisplayName)
        scheduleSettledPlayProbe(account, audioEntries, songs)
    }

    private fun scheduleSettledPlayProbe(
        account: WebDavAccount,
        audioEntries: List<WebDavEntry>,
        songs: List<Song>,
    ) {
        deferredPlayProbeJob?.cancel()
        deferredPlayProbeJob = scope.launch(exceptionHandler) {
            delay((QUEUE_START_COALESCE_MS + 40L).milliseconds)
            ensureActive()
            val settledId = currentSongProvider()?.id
            val idx = settledId?.let { id -> songs.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: 0
            probeWebDavTrackInBackground(account, audioEntries[idx], songs[idx])
        }
    }

    fun addWebDavEntriesToQueue(
        account: WebDavAccount,
        folderEntries: List<WebDavEntry>,
        folderDisplayName: String,
    ): Int {
        val songs = mapWebDavAudioEntriesToSongs(account, folderEntries, songsByIdProvider())
        if (songs.isEmpty()) return 0
        return onAddSongsToQueue(songs, folderDisplayName)
    }

    // ═══ Offline Cache Management ═══
    fun setWebDavCacheAutoCleanEnabled(enabled: Boolean) = webDavOfflineCache.setAutoCleanEnabled(enabled)

    fun setWebDavCacheMaxSizeMb(limitMb: Int) = webDavOfflineCache.setMaxCacheSizeMb(limitMb)

    fun refreshWebDavOfflineCacheSize() {
        scope.launch(exceptionHandler) { webDavOfflineCache.refreshCacheSize() }
    }

    fun clearWebDavOfflineCache() {
        scope.launch(exceptionHandler) { webDavOfflineCache.clearAllCache() }
    }

    // ═══ Private Helpers ═══
    private fun probeWebDavTrackInBackground(account: WebDavAccount, entry: WebDavEntry, baseSong: Song) {
        if ((baseSong.sampleRate > 0) && (baseSong.duration > 0L)) return
        probeJobs.remove(baseSong.id)?.cancel()
        lateinit var job: Job
        job = scope.launch(Dispatchers.IO + exceptionHandler) {
            try {
                val creds = webDavAccountRepo.getCredentials(account.id) ?: return@launch
                val httpFactory = WebDavHttpClientFactory.getInstance()
                val meta = WebDavLibraryScanner.probeRemoteMetadata(
                    account = creds.first,
                    entry = entry,
                    client = httpFactory.getClient(creds.first),
                    authHeader = httpFactory.buildBasicAuthHeader(creds.first.username, creds.second),
                ) ?: return@launch
                val enriched = WebDavLibraryScanner.buildSongFromWebDavEntry(creds.first, entry, meta)
                withContext(Dispatchers.Main.immediate) {
                    onSongEnriched(enriched)
                }
            } finally {
                probeJobs.remove(baseSong.id, job)
            }
        }
        probeJobs[baseSong.id] = job
    }
}
