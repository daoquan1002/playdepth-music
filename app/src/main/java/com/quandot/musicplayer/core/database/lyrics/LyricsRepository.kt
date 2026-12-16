/**
 * LyricsRepository — Unified multi-source lyrics resolver, disk cache coordinator, and sidecar exporter.
 *
 * @remarks
 * Resolves track lyrics in strict richness-descending priority:
 * 1. Local sidecar files (`.ttml` -> `.lyricsfile.yaml` -> `.yaml` -> `.lrc`)
 * 2. Embedded audio container tags (with TTML/YAML/LRC auto-detection)
 * 3. Offline `.txt` sidecar fallback
 * 4. Persistent `filesDir/lyrics_cache/` disk cache (including negative-cache TTL checks)
 * 5. Remote LRCLIB API lookup (`LrcLibDataSource`) when enabled and network constraints allow
 *
 * Safe to call from `Dispatchers.IO`; in-memory LRU caching avoids redundant disk/network I/O on
 * rapid track switches and sheet re-openings.
 *
 * @see LyricDocument
 * @see LrcLibDataSource
 * @see LyricsCacheStore
 */
package com.quandot.musicplayer.core.database.lyrics

// External SDK / Jetpack / third-party libraries
import android.content.ContentUris
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

// Internal modules
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.core.model.LyricsProviderType
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.network.lyrics.CachedLyricFormat
import com.quandot.musicplayer.core.network.lyrics.CustomHttpLyricsDataSource
import com.quandot.musicplayer.core.network.lyrics.LrcLibDataSource
import com.quandot.musicplayer.core.network.lyrics.LrcLibOutcome
import com.quandot.musicplayer.core.network.lyrics.LyricsPlusDataSource
import com.quandot.musicplayer.core.network.lyrics.LyricsTrackQuery
import com.quandot.musicplayer.core.network.lyrics.toLyricsQuery

// ═══ Constants ═══
private const val MEMORY_CACHE_CAPACITY = 256
private const val LYRICS_INDEX_PERSIST_DEBOUNCE_MS = 2_000L
private const val NEGATIVE_MEMORY_TTL_MS = 10L * 60L * 1000L
private const val MAX_LYRICS_FILE_BYTES = 512 * 1024
private const val LYRICS_CACHE_DIR_NAME = "lyrics_cache"

private val SIDECAR_PRIORITY_EXTENSIONS = listOf(
    "ttml",
    "lyricsfile.yaml",
    "yaml",
    "lrc"
)
private val SIDECAR_ALL_EXTENSIONS = SIDECAR_PRIORITY_EXTENSIONS + "txt"

// ═══ Configuration & Ports ═══

data class LyricsFetchOptions(
    val autoDownloadOnline: Boolean = true,
    val wifiOnly: Boolean = false,
    val saveSidecar: Boolean = false,
    val preferOnline: Boolean = false,
    val providers: List<LyricsProviderConfig> = LyricsProviderConfig.defaultList()
)

enum class NetworkStatus {
    NONE,
    METERED_OR_CELLULAR,
    WIFI_OR_UNMETERED
}

fun interface SidecarLyricsReader {
    fun findSidecar(query: LyricsTrackQuery, extension: String): Pair<String, String>?
}

fun interface EmbeddedLyricsReader {
    fun extract(query: LyricsTrackQuery): LyricDocument?
}

fun interface SidecarLyricsWriter {
    fun writeSidecar(query: LyricsTrackQuery, rawContent: String, format: CachedLyricFormat): Boolean
}

// ═══ Repository ═══
class LyricsRepository(
    private val cacheStore: LyricsCacheStore,
    private val lrcLibDataSource: LrcLibDataSource,
    private val sidecarReader: SidecarLyricsReader,
    private val embeddedReader: EmbeddedLyricsReader,
    private val sidecarWriter: SidecarLyricsWriter,
    private val networkStatusProvider: () -> NetworkStatus,
    private val sharedHttpClient: OkHttpClient = LrcLibDataSource.defaultOkHttpClient(),
    private val batchSidecarReader: ((LyricsTrackQuery, List<String>) -> Pair<String, Pair<String, String>>?)? = null,
    private val appContext: Context? = null
) {
    private sealed interface MemoryCacheEntry {
        data class Found(val document: LyricDocument) : MemoryCacheEntry
        data class NotFound(
            val onlineAttempted: Boolean,
            val expiresAtMs: Long
        ) : MemoryCacheEntry
    }

    private data class InFlightKey(
        val songId: Long,
        val options: LyricsFetchOptions
    )

    private val customHttpDataSource by lazy { CustomHttpLyricsDataSource(client = sharedHttpClient) }
    private val lyricsPlusDataSource by lazy { LyricsPlusDataSource(client = sharedHttpClient) }
    private val lrcLibMirrorClients = ConcurrentHashMap<String, LrcLibDataSource>()
    private val remoteCandidatesLock = Any()
    private val remoteCandidatesCache = object : LinkedHashMap<Long, List<LrcLibOutcome.Found>>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<LrcLibOutcome.Found>>?): Boolean =
            size > 24
    }
    private class InFlightLoad(
        val deferred: Deferred<LyricDocument?>,
        val waiters: AtomicInteger = AtomicInteger(0),
    )

    private val inFlightScope = CoroutineScope(SupervisorJob() + AppDispatchers.ioWorker)
    private val inFlightLoads = ConcurrentHashMap<InFlightKey, InFlightLoad>()
    private val memoryLock = Any()
    private val memoryGeneration = AtomicInteger(0)
    private val memoryCache = object : LinkedHashMap<Long, MemoryCacheEntry>(MEMORY_CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, MemoryCacheEntry>?): Boolean =
            size > MEMORY_CACHE_CAPACITY
    }

    /**
     * Synchronously returns a positively cached in-memory [LyricDocument] with zero Binder IPC.
     */
    fun peekMemoryCache(songId: Long): LyricDocument? {
        synchronized(memoryLock) {
            return (memoryCache[songId] as? MemoryCacheEntry.Found)?.document
        }
    }

    /**
     * Clears only the volatile in-memory LRU cache (e.g. on `onTrimMemory` or permission change).
     */
    fun clearMemoryCache() {
        memoryGeneration.incrementAndGet()
        synchronized(remoteCandidatesLock) { remoteCandidatesCache.clear() }
        inFlightLoads.clear()
        synchronized(memoryLock) {
            memoryCache.clear()
        }
    }

    /**
     * Clears both in-memory cache and persistent `lyrics_cache/` disk entries.
     */
    fun clearAllCache() {
        clearMemoryCache()
        cacheStore.clearAll()
    }

    /**
     * Exports [document] (including any transliteration and translation annotations) to a
     * `.lyricsfile.yaml` sidecar alongside [song] on `Dispatchers.IO`.
     */
    suspend fun exportSidecarYaml(song: Song, document: LyricDocument): Boolean =
        withContext(Dispatchers.IO) {
            val contentUriStr = song.contentUri.toString()
            if (document.isEmpty || (song.path.isBlank() && contentUriStr.isBlank())) return@withContext false
            val encoded = YamlLyricsParser.encode(document, includeTimings = document.isSynced)
            writeAndroidSidecar(
                context = appContext,
                audioPath = song.path,
                contentUriString = contentUriStr,
                rawContent = encoded,
                format = CachedLyricFormat.YAML,
                overwrite = true,
            )
        }

    /**
     * Clears volatile RAM cache and negative `NOT_FOUND` entries so newly added/enabled providers
     * are queried immediately without losing positively cached lyrics.
     */
    fun clearNegativeNotFoundCache() {
        clearMemoryCache()
        cacheStore.clearNegativeNotFoundEntries()
    }

    fun getDiskCacheSizeBytes(): Long = cacheStore.getCacheSizeBytes()

    /**
     * Resolves lyrics for [song] following the priority pipeline. When [forceRefresh] is `true`,
     * bypasses in-memory and persistent negative/positive caches to query LRCLIB fresh if needed.
     */
    suspend fun loadLyrics(
        song: Song,
        options: LyricsFetchOptions = LyricsFetchOptions(),
        forceRefresh: Boolean = false,
        candidateIndex: Int = 0
    ): LyricDocument? = loadLyrics(song.toLyricsQuery(), options, forceRefresh, candidateIndex)

    suspend fun loadLyrics(
        query: LyricsTrackQuery,
        options: LyricsFetchOptions = LyricsFetchOptions(),
        forceRefresh: Boolean = false,
        candidateIndex: Int = 0
    ): LyricDocument? {
        if (!forceRefresh && candidateIndex == 0) {
            peekMemoryCache(query.songId)?.let { return it }

            val key = InFlightKey(query.songId, options)
            var active = inFlightLoads[key]
            if (active == null) {
                val created = InFlightLoad(
                    deferred = inFlightScope.async(start = CoroutineStart.LAZY) {
                        loadLyricsInternal(query, options, forceRefresh = false, candidateIndex = 0)
                    }
                )
                val existing = inFlightLoads.putIfAbsent(key, created)
                if (existing == null) {
                    active = created
                    created.deferred.invokeOnCompletion { inFlightLoads.remove(key, created) }
                    created.deferred.start()
                } else {
                    created.deferred.cancel()
                    active = existing
                }
            }
            active.waiters.incrementAndGet()
            return try {
                active.deferred.await()
            } finally {
                if ((active.waiters.decrementAndGet() <= 0) && inFlightLoads.remove(key, active)) {
                    active.deferred.cancel()
                }
            }
        }

        return withContext(AppDispatchers.ioWorker) {
            loadLyricsInternal(query, options, forceRefresh, candidateIndex)
        }
    }

    private suspend fun loadLyricsInternal(
        query: LyricsTrackQuery,
        options: LyricsFetchOptions,
        forceRefresh: Boolean,
        candidateIndex: Int
    ): LyricDocument? {
        val genBefore = memoryGeneration.get()
        if (!forceRefresh) {
            val cachedEntry = synchronized(memoryLock) { memoryCache[query.songId] }
            when (cachedEntry) {
                is MemoryCacheEntry.Found -> return cachedEntry.document
                is MemoryCacheEntry.NotFound -> {
                    val now = cacheStore.currentTimeMs()
                    if (now < cachedEntry.expiresAtMs) {
                        val enabledProviders = options.providers.filter { it.enabled }
                        val canQueryNetworkNow = enabledProviders.isNotEmpty() &&
                            canPerformRemoteFetch(options, forceRefresh = false)
                        if (cachedEntry.onlineAttempted || !canQueryNetworkNow) {
                            return null
                        }
                    }
                }
                null -> Unit
            }
        }

        // When user explicitly reloads to cycle to another candidate, query all variants from providers
        if (forceRefresh && candidateIndex > 0) {
            val enabledProviders = options.providers.filter { it.enabled }
            val canQueryNetwork = enabledProviders.isNotEmpty() && canPerformRemoteFetch(options, forceRefresh = true)
            if (canQueryNetwork) {
                val cachedList = synchronized(remoteCandidatesLock) { remoteCandidatesCache[query.songId] }
                val candidates = if (!cachedList.isNullOrEmpty()) {
                    cachedList
                } else {
                    val fetched = withContext(Dispatchers.IO) {
                        fetchAllProviderCandidates(query, enabledProviders)
                    }
                    if (fetched.isNotEmpty()) {
                        synchronized(remoteCandidatesLock) { remoteCandidatesCache[query.songId] = fetched }
                    }
                    fetched
                }
                if (candidates.isNotEmpty()) {
                    val chosen = candidates[candidateIndex % candidates.size]
                    cacheStore.putFound(
                        query = query,
                        rawContent = chosen.rawContent,
                        format = chosen.format,
                        metadata = chosen.document.metadata,
                        userSelected = true,
                        flushImmediately = true,
                    )
                    if (options.saveSidecar) {
                        sidecarWriter.writeSidecar(query, chosen.rawContent, chosen.format)
                    }
                    storeInMemoryCache(query.songId, chosen.document, genBefore)
                    return chosen.document
                }
            }
        }

        currentCoroutineContext().ensureActive()

        // 0. Explicit user-selected lyrics choice takes priority over embedded/sidecar across restarts
        if (!forceRefresh) {
            cacheStore.lookupUserSelected(query)?.let { pinned ->
                storeInMemoryCache(query.songId, pinned, genBefore)
                return pinned
            }
        }

        // When online lyrics are prioritized (and auto-download is enabled), bypass all local
        // sidecar files and embedded container tags so cached/remote online lyrics are resolved directly.
        if (!(options.autoDownloadOnline && options.preferOnline)) {
            // 1. Local sidecar files: .ttml -> .lyricsfile.yaml -> .yaml -> .lrc (direct candidate stat)
            var deferredTxtSidecar: Pair<String, String>? = null
            if (batchSidecarReader != null) {
                val batchHit = batchSidecarReader.invoke(query, SIDECAR_ALL_EXTENSIONS)
                if (batchHit != null) {
                    if (batchHit.first == "txt") {
                        deferredTxtSidecar = batchHit.second
                    } else {
                        val parsed = parseSidecar(batchHit.first, batchHit.second.second, query.durationMs)
                        if (parsed != null && !parsed.isEmpty) {
                            storeInMemoryCache(query.songId, parsed, genBefore)
                            return parsed
                        }
                    }
                }
            } else {
                for (ext in SIDECAR_PRIORITY_EXTENSIONS) {
                    val found = sidecarReader.findSidecar(query, ext) ?: continue
                    val parsed = parseSidecar(ext, found.second, query.durationMs)
                    if (parsed != null && !parsed.isEmpty) {
                        storeInMemoryCache(query.songId, parsed, genBefore)
                        return parsed
                    }
                }
            }

            currentCoroutineContext().ensureActive()

            // 2. Embedded container tags (FLAC/Ogg Vorbis, ID3v2 SYLT/USLT/TXXX, MP4 ©lyr)
            embeddedReader.extract(query)?.let { embedded ->
                if (!embedded.isEmpty) {
                    storeInMemoryCache(query.songId, embedded, genBefore)
                    return embedded
                }
            }

            // 3. Offline plain-text .txt sidecar fallback (reusing batch lookup result when available)
            val txtSidecar = deferredTxtSidecar ?: if (batchSidecarReader == null) {
                sidecarReader.findSidecar(query, "txt")
            } else {
                null
            }
            txtSidecar?.let { (_, rawTxt) ->
                val parsedTxt = LrcLyricsParser.parseLrcOrPlain(
                    rawText = rawTxt,
                    source = LyricSource.SIDECAR_LRC,
                    trackDurationMs = query.durationMs
                )
                if (parsedTxt != null && !parsedTxt.isEmpty) {
                    storeInMemoryCache(query.songId, parsedTxt, genBefore)
                    return parsedTxt
                }
            }
        }

        currentCoroutineContext().ensureActive()

        // 4. Persistent local disk cache (skipped on explicit user reload)
        if (!forceRefresh) {
            when (val cached = cacheStore.lookup(query, allowNegativeCache = true)) {
                is CachedLookupResult.Hit -> {
                    storeInMemoryCache(query.songId, cached.document, genBefore)
                    return cached.document
                }
                CachedLookupResult.NegativeNotFound -> {
                    storeNotFoundInMemoryCache(query.songId, onlineAttempted = true, expectedGen = genBefore)
                    return null
                }
                CachedLookupResult.Miss -> Unit
            }
        }

        // 5. Remote online providers lookup (runs HTTP I/O on Dispatchers.IO so backgroundWorker stays free)
        val enabledProviders = options.providers.filter { it.enabled }
        val canQueryNetwork = enabledProviders.isNotEmpty() && canPerformRemoteFetch(options, forceRefresh)
        if (!canQueryNetwork) {
            // If user forced reload while offline, still fall back to positive disk cache if present
            if (forceRefresh) {
                val fallback = cacheStore.lookup(query, allowNegativeCache = false)
                if (fallback is CachedLookupResult.Hit) {
                    storeInMemoryCache(query.songId, fallback.document, genBefore)
                    return fallback.document
                }
            } else {
                storeNotFoundInMemoryCache(query.songId, onlineAttempted = false, expectedGen = genBefore)
            }
            return null
        }

        var instrumentalFallback: LrcLibOutcome.Instrumental? = null
        var hadTransientError = false

        for (provider in enabledProviders) {
            currentCoroutineContext().ensureActive()
            when (val outcome = withContext(Dispatchers.IO) { fetchFromProvider(query, provider) }) {
                is LrcLibOutcome.Found -> {
                    cacheStore.putFound(
                        query = query,
                        rawContent = outcome.rawContent,
                        format = outcome.format,
                        metadata = outcome.document.metadata,
                        userSelected = forceRefresh,
                        flushImmediately = true,
                    )
                    if (options.saveSidecar) {
                        sidecarWriter.writeSidecar(query, outcome.rawContent, outcome.format)
                    }
                    storeInMemoryCache(query.songId, outcome.document, genBefore)
                    return outcome.document
                }
                is LrcLibOutcome.Instrumental -> {
                    if (instrumentalFallback == null) instrumentalFallback = outcome
                }
                LrcLibOutcome.NotFound -> Unit
                is LrcLibOutcome.TransientError -> {
                    hadTransientError = true
                    PDLog.w(
                        PDLog.UI,
                        "LYRICS_PROVIDER_ERR",
                        "provider=${provider.id} songId=${query.songId} err=${outcome.reason}"
                    )
                }
            }
        }

        if (instrumentalFallback != null) {
            cacheStore.putInstrumental(query)
            storeInMemoryCache(query.songId, instrumentalFallback.document, genBefore)
            return instrumentalFallback.document
        }

        if (!hadTransientError) {
            cacheStore.putNotFound(query)
            storeNotFoundInMemoryCache(query.songId, onlineAttempted = true, expectedGen = genBefore)
        } else if (forceRefresh) {
            val fallback = cacheStore.lookup(query, allowNegativeCache = false)
            if (fallback is CachedLookupResult.Hit) {
                storeInMemoryCache(query.songId, fallback.document, genBefore)
                return fallback.document
            }
        }
        return null
    }

    // ═══ Private Helpers ═══

    private suspend fun fetchAllProviderCandidates(
        query: LyricsTrackQuery,
        providers: List<LyricsProviderConfig>
    ): List<LrcLibOutcome.Found> {
        val all = ArrayList<LrcLibOutcome.Found>()
        val seenKeys = HashSet<String>()
        for (provider in providers) {
            val list = when (provider.type) {
                LyricsProviderType.LRCLIB_API -> {
                    val trimmedUrl = provider.baseUrl.trim()
                    if (provider.isDefault && trimmedUrl == LyricsProviderConfig.DEFAULT_LRCLIB_URL) {
                        lrcLibDataSource.fetchAllCandidates(query)
                    } else {
                        val httpUrl = trimmedUrl.toHttpUrlOrNull()
                        if (httpUrl != null) {
                            val mirror = lrcLibMirrorClients.getOrPut(httpUrl.toString()) {
                                LrcLibDataSource(baseUrl = httpUrl, client = sharedHttpClient)
                            }
                            mirror.fetchAllCandidates(query)
                        } else {
                            emptyList()
                        }
                    }
                }
                LyricsProviderType.LYRICSPLUS -> {
                    when (val outcome = lyricsPlusDataSource.fetchLyrics(query)) {
                        is LrcLibOutcome.Found -> listOf(outcome)
                        else -> emptyList()
                    }
                }
                LyricsProviderType.CUSTOM_HTTP -> {
                    when (val outcome = customHttpDataSource.fetchLyrics(query, provider)) {
                        is LrcLibOutcome.Found -> listOf(outcome)
                        else -> emptyList()
                    }
                }
            }
            for (item in list) {
                val key = "${item.format.name}:${item.rawContent.trim()}"
                if (seenKeys.add(key)) {
                    all.add(item)
                }
            }
        }
        return all
    }

    private suspend fun fetchFromProvider(
        query: LyricsTrackQuery,
        provider: LyricsProviderConfig
    ): LrcLibOutcome {
        return when (provider.type) {
            LyricsProviderType.LRCLIB_API -> {
                val trimmedUrl = provider.baseUrl.trim()
                if (provider.isDefault && trimmedUrl == LyricsProviderConfig.DEFAULT_LRCLIB_URL) {
                    lrcLibDataSource.fetchLyrics(query)
                } else {
                    val httpUrl = trimmedUrl.toHttpUrlOrNull()
                        ?: return LrcLibOutcome.TransientError("Invalid LRCLIB URL")
                    val mirror = lrcLibMirrorClients.getOrPut(httpUrl.toString()) {
                        LrcLibDataSource(baseUrl = httpUrl, client = sharedHttpClient)
                    }
                    mirror.fetchLyrics(query)
                }
            }
            LyricsProviderType.LYRICSPLUS -> {
                lyricsPlusDataSource.fetchLyrics(query)
            }
            LyricsProviderType.CUSTOM_HTTP -> {
                customHttpDataSource.fetchLyrics(query, provider)
            }
        }
    }

    private fun canPerformRemoteFetch(options: LyricsFetchOptions, forceRefresh: Boolean): Boolean {
        val status = networkStatusProvider()
        if (status == NetworkStatus.NONE) return false
        if (forceRefresh) return true
        if (!options.autoDownloadOnline) return false
        if (options.wifiOnly && status != NetworkStatus.WIFI_OR_UNMETERED) return false
        return true
    }

    private fun storeInMemoryCache(songId: Long, document: LyricDocument, expectedGen: Int) {
        if (memoryGeneration.get() == expectedGen) {
            synchronized(memoryLock) {
                memoryCache[songId] = MemoryCacheEntry.Found(document)
            }
        }
    }

    private fun storeNotFoundInMemoryCache(
        songId: Long,
        onlineAttempted: Boolean,
        expectedGen: Int
    ) {
        if (memoryGeneration.get() == expectedGen) {
            val expiresAtMs = cacheStore.currentTimeMs() + NEGATIVE_MEMORY_TTL_MS
            synchronized(memoryLock) {
                memoryCache[songId] = MemoryCacheEntry.NotFound(
                    onlineAttempted = onlineAttempted,
                    expiresAtMs = expiresAtMs
                )
            }
        }
    }

    private fun parseSidecar(
        extension: String,
        rawText: String,
        trackDurationMs: Long
    ): LyricDocument? {
        return when (extension) {
            "ttml" -> TtmlLyricsParser.parse(rawText, LyricSource.SIDECAR_TTML, trackDurationMs)
            "lyricsfile.yaml", "yaml" -> YamlLyricsParser.parse(rawText, LyricSource.SIDECAR_YAML, trackDurationMs)
            "lrc" -> LrcLyricsParser.parseLrcOrPlain(rawText, LyricSource.SIDECAR_LRC, trackDurationMs)
            else -> null
        }
    }

    // ═══ Android Runtime Factory & Filesystem Helpers ═══
    companion object {
        @Volatile
        private var instance: LyricsRepository? = null

        fun getInstance(context: Context): LyricsRepository {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: buildAndroidRepository(context.applicationContext).also { instance = it }
            }
        }

        private fun buildAndroidRepository(appContext: Context): LyricsRepository {
            val cacheDir = File(appContext.filesDir, LYRICS_CACHE_DIR_NAME)
            val sharedClient = LrcLibDataSource.defaultOkHttpClient()
            return LyricsRepository(
                cacheStore = LyricsCacheStore(
                    cacheDir = cacheDir,
                    persistDebounceMs = LYRICS_INDEX_PERSIST_DEBOUNCE_MS,
                ),
                lrcLibDataSource = LrcLibDataSource(client = sharedClient),
                sidecarReader = SidecarLyricsReader { query, ext ->
                    findAndroidExternalSidecar(appContext, query.path, query.contentUriString, ext)
                },
                embeddedReader = EmbeddedLyricsReader { query ->
                    // Caller via loadLyrics(Song) or query-based fallback
                    extractFromAndroidQuery(appContext, query)
                },
                sidecarWriter = SidecarLyricsWriter { query, rawContent, format ->
                    writeAndroidSidecar(appContext, query.path, query.contentUriString, rawContent, format)
                },
                networkStatusProvider = { evaluateNetworkStatus(appContext) },
                sharedHttpClient = sharedClient,
                batchSidecarReader = { query, exts ->
                    findAndroidExternalSidecarBatch(appContext, query.path, query.contentUriString, exts)
                },
                appContext = appContext
            )
        }

        private fun evaluateNetworkStatus(context: Context): NetworkStatus {
            return runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return NetworkStatus.NONE
                val activeNetwork = cm.activeNetwork ?: return NetworkStatus.NONE
                val caps = cm.getNetworkCapabilities(activeNetwork) ?: return NetworkStatus.NONE
                val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (!hasInternet) return NetworkStatus.NONE
                val isUnmetered = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                if (isUnmetered) NetworkStatus.WIFI_OR_UNMETERED else NetworkStatus.METERED_OR_CELLULAR
            }.getOrDefault(NetworkStatus.NONE)
        }

        private fun findAndroidExternalSidecarBatch(
            context: Context,
            audioPath: String,
            contentUriString: String,
            extensions: List<String>
        ): Pair<String, Pair<String, String>>? {
            if (extensions.isEmpty()) return null

            // Prefer SAF tree document lookup when the track originates from a user-selected SAF folder
            if (contentUriString.isNotBlank()) {
                findSafSidecarBatch(context, contentUriString, audioPath, extensions)?.let { return it }
            }

            if (audioPath.isBlank()) return null
            val audioFile = File(audioPath)
            val parentDir = audioFile.parentFile
            val baseName = audioFile.nameWithoutExtension
            if (baseName.isBlank()) return null

            if (parentDir != null && parentDir.isDirectory && parentDir.canRead()) {
                // Direct candidate stat() avoids enumerating 1,000+ unrelated audio files via FUSE listFiles()
                val lyricsSubDir = File(parentDir, "lyrics").takeIf { it.isDirectory }
                for (ext in extensions) {
                    val candidateName = "$baseName.$ext"
                    val match = File(parentDir, candidateName).takeIf { it.isFile }
                        ?: lyricsSubDir?.let { File(it, candidateName).takeIf { f -> f.isFile } }
                    if (match != null) {
                        val text = readSmallTextFile(match)
                        if (!text.isNullOrBlank()) {
                            return ext to (match.name to text)
                        }
                    }
                }
                return null
            }

            return querySidecarBatchViaMediaStore(context, audioPath, baseName, extensions)
        }

        private fun querySidecarBatchViaMediaStore(
            context: Context,
            audioPath: String,
            baseName: String,
            extensions: List<String>
        ): Pair<String, Pair<String, String>>? {
            return runCatching {
                val parentPath = File(audioPath).parent?.trimEnd('/') ?: return null
                val targetNames = extensions.map { "$baseName.$it" }
                val placeholders = targetNames.joinToString(",") { "?" }
                val uri = MediaStore.Files.getContentUri("external")
                val projection = arrayOf(
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.DATA
                )
                val selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} IN ($placeholders) COLLATE NOCASE"
                val selectionArgs = targetNames.toTypedArray()

                val matchesByExt = HashMap<String, Pair<Long, String>>()
                context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                    val nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                    while (cursor.moveToNext()) {
                        val id = if (idCol >= 0) cursor.getLong(idCol) else continue
                        val name = if (nameCol >= 0) cursor.getString(nameCol) ?: continue else continue
                        val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                        val sameFolder = dataPath != null && File(dataPath).parent?.trimEnd('/') == parentPath
                        if (sameFolder) {
                            val lowerName = name.lowercase(Locale.ROOT)
                            val matchedExt = extensions.firstOrNull { ext ->
                                lowerName.endsWith(".${ext.lowercase(Locale.ROOT)}")
                            }
                            if (matchedExt != null && !matchesByExt.containsKey(matchedExt)) {
                                matchesByExt[matchedExt] = id to name
                            }
                        }
                    }
                }
                for (ext in extensions) {
                    val found = matchesByExt[ext] ?: continue
                    val contentUri = ContentUris.withAppendedId(uri, found.first)
                    val text = readStreamText(context, contentUri)
                    if (!text.isNullOrBlank()) {
                        return ext to (found.second to text)
                    }
                }
                null
            }.getOrNull()
        }

        private fun findAndroidExternalSidecar(
            context: Context,
            audioPath: String,
            contentUriString: String,
            extension: String
        ): Pair<String, String>? {
            if (contentUriString.isNotBlank()) {
                findSafSidecarBatch(context, contentUriString, audioPath, listOf(extension))?.let {
                    return it.second
                }
            }
            if (audioPath.isBlank()) return null
            val audioFile = File(audioPath)
            val parentDir = audioFile.parentFile
            val baseName = audioFile.nameWithoutExtension
            if (baseName.isBlank()) return null

            if (parentDir != null) {
                val dirEntries = runCatching { parentDir.listFiles() }.getOrNull()
                if (dirEntries != null) {
                    val targetName = "$baseName.$extension"
                    val matched = dirEntries.firstOrNull { f ->
                        f.isFile && f.name.equals(targetName, ignoreCase = true)
                    }
                    if (matched != null) {
                        val text = readSmallTextFile(matched)
                        if (!text.isNullOrBlank()) {
                            return matched.name to text
                        }
                    }
                    val lyricsDir = dirEntries.firstOrNull {
                        it.isDirectory && it.name.equals("lyrics", ignoreCase = true)
                    }
                    if (lyricsDir != null) {
                        val subMatch = runCatching { lyricsDir.listFiles() }.getOrNull()
                            ?.firstOrNull { f -> f.isFile && f.name.equals(targetName, ignoreCase = true) }
                        if (subMatch != null) {
                            val text = readSmallTextFile(subMatch)
                            if (!text.isNullOrBlank()) {
                                return subMatch.name to text
                            }
                        }
                    }
                    return null
                }
            }

            return querySidecarViaMediaStore(context, audioPath, baseName, extension)
        }

        private fun resolveSafParentTreeAndDocId(audioUri: Uri): Pair<Uri, String>? {
            val authority = audioUri.authority ?: return null
            val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(audioUri) }.getOrNull() ?: return null
            val docId = runCatching { DocumentsContract.getDocumentId(audioUri) }.getOrNull() ?: return null
            val treeUri = DocumentsContract.buildTreeDocumentUri(authority, treeDocId)
            val parentDocId = when {
                docId.contains('/') -> docId.substringBeforeLast('/')
                docId.contains(':') -> docId.substringBefore(':') + ":"
                else -> treeDocId
            }
            return treeUri to parentDocId
        }

        private fun resolveAudioBaseName(audioPath: String, audioUri: Uri): String {
            if (audioPath.isNotBlank()) {
                val fromPath = File(audioPath).nameWithoutExtension
                if (fromPath.isNotBlank()) return fromPath
            }
            val docId = runCatching { DocumentsContract.getDocumentId(audioUri) }.getOrNull().orEmpty()
            val fileName = docId.substringAfterLast('/').substringAfterLast(':')
            return fileName.substringBeforeLast('.', fileName)
        }

        private fun findSafSidecarBatch(
            context: Context,
            contentUriString: String,
            audioPath: String,
            extensions: List<String>
        ): Pair<String, Pair<String, String>>? {
            if (!contentUriString.contains("/tree/")) return null
            val audioUri = runCatching { contentUriString.toUri() }.getOrNull() ?: return null
            val (treeUri, parentDocId) = resolveSafParentTreeAndDocId(audioUri) ?: return null
            val baseName = resolveAudioBaseName(audioPath, audioUri)
            if (baseName.isBlank()) return null

            val targetMap = extensions.associateBy { "$baseName.$it".lowercase(Locale.ROOT) }
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )

            fun scanDir(dirDocId: String): Pair<Map<String, Pair<String, String>>, String?> {
                val found = HashMap<String, Pair<String, String>>()
                var lyricsSubDirId: String? = null
                val childrenUri = runCatching {
                    DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
                }.getOrNull() ?: return found to null

                runCatching {
                    context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                        val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                        val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                        val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                        if (idCol < 0 || nameCol < 0) return@use
                        while (cursor.moveToNext()) {
                            val id = cursor.getString(idCol) ?: continue
                            val name = cursor.getString(nameCol) ?: continue
                            val mime = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""
                            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (name.equals("lyrics", ignoreCase = true)) {
                                    lyricsSubDirId = id
                                }
                                continue
                            }
                            val matchedExt = targetMap[name.lowercase(Locale.ROOT)]
                            if (matchedExt != null && !found.containsKey(matchedExt)) {
                                found[matchedExt] = id to name
                            }
                        }
                    }
                }
                return found to lyricsSubDirId
            }

            val (directMatches, lyricsSubDirId) = scanDir(parentDocId)
            val subMatches = if (directMatches.size < extensions.size && !lyricsSubDirId.isNullOrBlank()) {
                scanDir(lyricsSubDirId).first
            } else {
                emptyMap()
            }

            for (ext in extensions) {
                val match = directMatches[ext] ?: subMatches[ext] ?: continue
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, match.first)
                val text = readStreamText(context, docUri)
                if (!text.isNullOrBlank()) {
                    return ext to (match.second to text)
                }
            }
            return null
        }

        private fun readSmallTextFile(file: File): String? {
            return runCatching {
                if (!file.exists() || !file.isFile || !file.canRead()) return null
                val len = file.length()
                if (len <= 0L || len > MAX_LYRICS_FILE_BYTES) return null
                EmbeddedLyricsExtractor.decodeTextBytes(file.readBytes())
            }.getOrNull()
        }

        private fun querySidecarViaMediaStore(
            context: Context,
            audioPath: String,
            baseName: String,
            extension: String
        ): Pair<String, String>? {
            return runCatching {
                val targetName = "$baseName.$extension"
                val parentPath = File(audioPath).parent?.trimEnd('/') ?: return null
                val uri = MediaStore.Files.getContentUri("external")
                val projection = arrayOf(
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.DATA
                )
                val selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} = ? COLLATE NOCASE"
                val selectionArgs = arrayOf(targetName)
                context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                    val nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                    while (cursor.moveToNext()) {
                        val id = if (idCol >= 0) cursor.getLong(idCol) else continue
                        val name = if (nameCol >= 0) cursor.getString(nameCol) ?: targetName else targetName
                        val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                        val sameFolder = dataPath != null && File(dataPath).parent?.trimEnd('/') == parentPath
                        if (sameFolder) {
                            val contentUri = ContentUris.withAppendedId(uri, id)
                            val text = readStreamText(context, contentUri)
                            if (!text.isNullOrBlank()) return name to text
                        }
                    }
                }
                null
            }.getOrNull()
        }

        private fun readStreamText(context: Context, uri: Uri): String? {
            return runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (total < MAX_LYRICS_FILE_BYTES) {
                        val n = stream.read(buf, 0, minOf(buf.size, MAX_LYRICS_FILE_BYTES - total))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    EmbeddedLyricsExtractor.decodeTextBytes(out.toByteArray())
                }
            }.getOrNull()
        }

        private fun extractFromAndroidQuery(context: Context, query: LyricsTrackQuery): LyricDocument? {
            val trackUri = when {
                query.contentUriString.isNotBlank() -> query.contentUriString.toUri()
                query.songId > 0L -> ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, query.songId)
                else -> Uri.EMPTY
            }
            return EmbeddedLyricsExtractor.extract(
                context,
                Song(
                    id = query.songId,
                    title = query.title,
                    artist = query.artist,
                    album = query.album,
                    duration = query.durationMs,
                    contentUri = trackUri,
                    path = query.path
                )
            )
        }

        private fun writeAndroidSidecar(
            context: Context?,
            audioPath: String,
            contentUriString: String,
            rawContent: String,
            format: CachedLyricFormat,
            overwrite: Boolean = false,
        ): Boolean {
            if (rawContent.isBlank()) return false
            val ext = when (format) {
                CachedLyricFormat.TTML -> "ttml"
                CachedLyricFormat.YAML -> "lyricsfile.yaml"
                CachedLyricFormat.LRC -> "lrc"
                CachedLyricFormat.PLAIN -> "txt"
            }

            if (context != null && contentUriString.contains("/tree/")) {
                val wroteSaf = runCatching {
                    val audioUri = contentUriString.toUri()
                    val (treeUri, parentDocId) = resolveSafParentTreeAndDocId(audioUri) ?: return@runCatching false
                    val baseName = resolveAudioBaseName(audioPath, audioUri)
                    if (baseName.isBlank()) return@runCatching false
                    val targetName = "$baseName.$ext"
                    val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
                    val createdUri = DocumentsContract.createDocument(
                        context.contentResolver,
                        parentDocUri,
                        "text/plain",
                        targetName
                    ) ?: return@runCatching false
                    context.contentResolver.openOutputStream(createdUri, "wt")?.use { out ->
                        out.write(rawContent.toByteArray(Charsets.UTF_8))
                    } ?: return@runCatching false
                    true
                }.getOrDefault(false)
                if (wroteSaf) return true
            }

            if (audioPath.isBlank()) return false
            return runCatching {
                val audioFile = File(audioPath)
                val parentDir = audioFile.parentFile ?: return false
                val baseName = audioFile.nameWithoutExtension
                if (baseName.isBlank() || !parentDir.exists() || !parentDir.canWrite()) return false

                val targetFile = File(parentDir, "$baseName.$ext")
                if (!overwrite && targetFile.exists()) return false
                targetFile.writeText(rawContent, Charsets.UTF_8)
                true
            }.onFailure { err ->
                PDLog.w(PDLog.UI, "SIDECAR_WRITE_ERR", "path=$audioPath err=${err.message}")
            }.getOrDefault(false)
        }
    }
}
