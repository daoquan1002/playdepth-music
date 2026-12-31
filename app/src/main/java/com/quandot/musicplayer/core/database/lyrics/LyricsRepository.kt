/** LyricsRepository — Unified multi-source lyrics resolver, disk cache coordinator, and sidecar exporter. */
package com.quandot.musicplayer.core.database.lyrics

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineExceptionHandler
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

import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.PDLog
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

// ═══ Constants & Ports ═══
internal const val MEMORY_CACHE_CAPACITY = 256
internal const val LYRICS_INDEX_PERSIST_DEBOUNCE_MS = 2_000L
internal const val NEGATIVE_MEMORY_TTL_MS = 10L * 60L * 1000L
internal const val MAX_LYRICS_FILE_BYTES = 512 * 1024
internal const val LYRICS_CACHE_DIR_NAME = "lyrics_cache"

internal val SIDECAR_PRIORITY_EXTENSIONS = listOf(
    "ttml",
    "lyricsfile.yaml",
    "lyricsfile.yml",
    "yaml",
    "yml",
    "lrc",
)
internal val SIDECAR_ALL_EXTENSIONS = SIDECAR_PRIORITY_EXTENSIONS + "txt"

data class LyricsFetchOptions(
    val autoDownloadOnline: Boolean = true,
    val wifiOnly: Boolean = false,
    val saveSidecar: Boolean = false,
    val preferOnline: Boolean = false,
    val providers: List<LyricsProviderConfig> = LyricsProviderConfig.defaultList(),
)

enum class NetworkStatus {
    NONE,
    METERED_OR_CELLULAR,
    WIFI_OR_UNMETERED,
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
    private val batchSidecarReader: (suspend (LyricsTrackQuery, List<String>) -> Pair<String, Pair<String, String>>?)? = null,
    private val appContext: Context? = null,
) {
    private sealed interface MemoryCacheEntry {
        data class Found(val document: LyricDocument) : MemoryCacheEntry
        data class NotFound(val onlineAttempted: Boolean, val expiresAtMs: Long) : MemoryCacheEntry
    }

    private data class InFlightKey(val songId: Long, val options: LyricsFetchOptions)

    private class InFlightLoad(
        val deferred: Deferred<LyricDocument?>,
        val waiters: AtomicInteger = AtomicInteger(1),
    )

    private val customHttpDataSource by lazy { CustomHttpLyricsDataSource(client = sharedHttpClient) }
    private val lyricsPlusDataSource by lazy { LyricsPlusDataSource(client = sharedHttpClient) }
    private val lrcLibMirrorClients = ConcurrentHashMap<String, LrcLibDataSource>()
    private val lyricsPlusMirrorClients = ConcurrentHashMap<String, LyricsPlusDataSource>()

    private val remoteCandidatesLock = Any()
    private val remoteCandidatesCache = object : LinkedHashMap<Long, List<LrcLibOutcome.Found>>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<LrcLibOutcome.Found>>?): Boolean = size > 24
    }

    private val inFlightLock = Any()
    private val inFlightScope = CoroutineScope(
        SupervisorJob() + AppDispatchers.ioWorker + CoroutineExceptionHandler { _, err ->
            PDLog.e(PDLog.SCANNER, "LYRICS_INFLIGHT_ERR", "err=${err.message}", err)
        },
    )
    private val inFlightLoads = HashMap<InFlightKey, InFlightLoad>()

    private val memoryLock = Any()
    private val memoryGeneration = AtomicInteger(0)
    private val memoryCache = object : LinkedHashMap<Long, MemoryCacheEntry>(MEMORY_CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, MemoryCacheEntry>?): Boolean =
            size > MEMORY_CACHE_CAPACITY
    }

    fun getDiskCacheSizeBytes(): Long = cacheStore.getCacheSizeBytes()

    fun peekMemoryCache(songId: Long): LyricDocument? =
        synchronized(memoryLock) { (memoryCache[songId] as? MemoryCacheEntry.Found)?.document }

    fun clearMemoryCache() {
        memoryGeneration.incrementAndGet()
        synchronized(remoteCandidatesLock) { remoteCandidatesCache.clear() }
        synchronized(inFlightLock) { inFlightLoads.clear() }
        synchronized(memoryLock) { memoryCache.clear() }
    }

    fun clearAllCache() {
        clearMemoryCache()
        cacheStore.clearAll()
    }

    fun clearNegativeNotFoundCache() {
        clearMemoryCache()
        cacheStore.clearNegativeNotFoundEntries()
    }

    suspend fun exportSidecarYaml(song: Song, document: LyricDocument): Boolean = withContext(Dispatchers.IO) {
        val contentUriStr = song.contentUri.toString()
        if (document.isEmpty || (song.path.isBlank() && contentUriStr.isBlank())) return@withContext false
        val encoded = YamlLyricsParser.encode(document, includeTimings = document.isSynced)
        writeAndroidSidecar(appContext, song.path, contentUriStr, encoded, CachedLyricFormat.YAML, overwrite = true)
    }

    suspend fun importLocalLyrics(
        song: Song,
        rawText: String,
        fileNameHint: String? = null,
    ): LyricDocument? = importLocalLyrics(song.toLyricsQuery(), rawText, fileNameHint)

    suspend fun importLocalLyrics(
        query: LyricsTrackQuery,
        rawText: String,
        fileNameHint: String? = null,
    ): LyricDocument? = withContext(Dispatchers.IO) {
        val detectedExt = LyricsSidecarMatcher.detectExtensionFromContentOrName(rawText, fileNameHint)
            ?: return@withContext null
        val (doc, parsedFormat) = when (detectedExt) {
            "ttml" -> TtmlLyricsParser.parse(rawText, LyricSource.SIDECAR_TTML, query.durationMs) to CachedLyricFormat.TTML
            "lyricsfile.yaml", "lyricsfile.yml", "yaml", "yml" ->
                YamlLyricsParser.parse(rawText, LyricSource.SIDECAR_YAML, query.durationMs) to CachedLyricFormat.YAML
            "lrc" -> LrcLyricsParser.parseLrcOrPlain(rawText, LyricSource.SIDECAR_LRC, query.durationMs) to CachedLyricFormat.LRC
            else -> LrcLyricsParser.parseLrcOrPlain(rawText, LyricSource.SIDECAR_LRC, query.durationMs) to CachedLyricFormat.PLAIN
        }
        val validDoc = doc?.takeIf { !it.isEmpty } ?: return@withContext null
        val effectiveFormat = if ((parsedFormat == CachedLyricFormat.PLAIN) && validDoc.isSynced) {
            CachedLyricFormat.LRC
        } else {
            parsedFormat
        }
        cacheStore.putFound(
            query = query,
            rawContent = rawText,
            format = effectiveFormat,
            metadata = validDoc.metadata,
            userSelected = true,
            flushImmediately = true,
        )
        synchronized(memoryLock) {
            memoryCache[query.songId] = MemoryCacheEntry.Found(validDoc)
        }
        validDoc
    }

    suspend fun loadLyrics(
        song: Song,
        options: LyricsFetchOptions = LyricsFetchOptions(),
        forceRefresh: Boolean = false,
        candidateIndex: Int = 0,
    ): LyricDocument? = loadLyrics(song.toLyricsQuery(), options, forceRefresh, candidateIndex)

    suspend fun loadLyrics(
        query: LyricsTrackQuery,
        options: LyricsFetchOptions = LyricsFetchOptions(),
        forceRefresh: Boolean = false,
        candidateIndex: Int = 0,
    ): LyricDocument? {
        if (!forceRefresh && (candidateIndex == 0)) {
            peekMemoryCache(query.songId)?.let { return it }
            val key = InFlightKey(query.songId, options)
            val active = synchronized(inFlightLock) {
                val existing = inFlightLoads[key]
                if ((existing != null) && !existing.deferred.isCancelled && !existing.deferred.isCompleted) {
                    existing.waiters.incrementAndGet()
                    existing
                } else {
                    val created = InFlightLoad(
                        deferred = inFlightScope.async(start = CoroutineStart.LAZY) {
                            loadLyricsInternal(query, options, forceRefresh = false, candidateIndex = 0)
                        },
                    )
                    inFlightLoads[key] = created
                    created.deferred.invokeOnCompletion {
                        synchronized(inFlightLock) { if (inFlightLoads[key] === created) inFlightLoads.remove(key) }
                    }
                    created.deferred.start()
                    created
                }
            }
            return try {
                active.deferred.await()
            } finally {
                synchronized(inFlightLock) {
                    if (active.waiters.decrementAndGet() <= 0) {
                        active.deferred.cancel()
                        if (inFlightLoads[key] === active) inFlightLoads.remove(key)
                    }
                }
            }
        }
        return withContext(AppDispatchers.ioWorker) { loadLyricsInternal(query, options, forceRefresh, candidateIndex) }
    }

    // ═══ Multi-Source Resolution Pipeline ═══
    private suspend fun loadLyricsInternal(
        query: LyricsTrackQuery,
        options: LyricsFetchOptions,
        forceRefresh: Boolean,
        candidateIndex: Int,
    ): LyricDocument? {
        val genBefore = memoryGeneration.get()
        if (!forceRefresh) {
            when (val cachedEntry = synchronized(memoryLock) { memoryCache[query.songId] }) {
                is MemoryCacheEntry.Found -> return cachedEntry.document
                is MemoryCacheEntry.NotFound -> if (cacheStore.currentTimeMs() < cachedEntry.expiresAtMs) {
                    val enabledProviders = options.providers.filter { it.enabled }
                    val canQueryNow = enabledProviders.isNotEmpty() && canPerformRemoteFetch(options, forceRefresh = false)
                    if (cachedEntry.onlineAttempted || !canQueryNow) return null
                }
                null -> Unit
            }
        }

        if (forceRefresh && (candidateIndex > 0)) {
            val enabledProviders = options.providers.filter { it.enabled }
            if (enabledProviders.isNotEmpty() && canPerformRemoteFetch(options, forceRefresh = true)) {
                val cachedList = synchronized(remoteCandidatesLock) { remoteCandidatesCache[query.songId] }
                val candidates = cachedList?.takeIf { it.isNotEmpty() } ?: withContext(Dispatchers.IO) {
                    fetchAllProviderCandidates(query, enabledProviders)
                }.also { fetched ->
                    if (fetched.isNotEmpty()) synchronized(remoteCandidatesLock) { remoteCandidatesCache[query.songId] = fetched }
                }
                if (candidates.isNotEmpty()) {
                    val chosen = candidates[candidateIndex % candidates.size]
                    cacheStore.putFound(query, chosen.rawContent, chosen.format, chosen.document.metadata, userSelected = true, flushImmediately = true)
                    if (options.saveSidecar) sidecarWriter.writeSidecar(query, chosen.rawContent, chosen.format)
                    storeInMemoryCache(query.songId, chosen.document, genBefore)
                    return chosen.document
                }
            }
        }

        currentCoroutineContext().ensureActive()
        if (!forceRefresh) {
            cacheStore.lookupUserSelected(query)?.let { pinned ->
                storeInMemoryCache(query.songId, pinned, genBefore)
                return pinned
            }
            if (!(options.autoDownloadOnline && options.preferOnline)) {
                resolveLocalLyrics(query, genBefore)?.let { return it }
            }
        }

        currentCoroutineContext().ensureActive()
        if (!forceRefresh) {
            when (val cached = cacheStore.lookup(query, allowNegativeCache = true)) {
                is CachedLookupResult.Hit -> {
                    storeInMemoryCache(query.songId, cached.document, genBefore)
                    return cached.document
                }
                CachedLookupResult.NegativeNotFound -> {
                    if (options.preferOnline) resolveLocalLyrics(query, genBefore)?.let { return it }
                    storeNotFoundInMemoryCache(query.songId, onlineAttempted = true, expectedGen = genBefore)
                    return null
                }
                CachedLookupResult.Miss -> Unit
            }
        }

        val enabledProviders = options.providers.filter { it.enabled }
        if (enabledProviders.isEmpty() || !canPerformRemoteFetch(options, forceRefresh)) {
            resolveFallbackLyrics(query, options, forceRefresh, genBefore)?.let { return it }
            if (!forceRefresh) storeNotFoundInMemoryCache(query.songId, onlineAttempted = false, expectedGen = genBefore)
            return null
        }

        var instrumentalFallback: LrcLibOutcome.Instrumental? = null
        var hadTransientError = false
        for (provider in enabledProviders) {
            currentCoroutineContext().ensureActive()
            when (val outcome = withContext(Dispatchers.IO) { fetchFromProvider(query, provider) }) {
                is LrcLibOutcome.Found -> {
                    cacheStore.putFound(query, outcome.rawContent, outcome.format, outcome.document.metadata, userSelected = forceRefresh, flushImmediately = true)
                    if (options.saveSidecar) sidecarWriter.writeSidecar(query, outcome.rawContent, outcome.format)
                    storeInMemoryCache(query.songId, outcome.document, genBefore)
                    return outcome.document
                }
                is LrcLibOutcome.Instrumental -> if (instrumentalFallback == null) instrumentalFallback = outcome
                LrcLibOutcome.NotFound -> Unit
                is LrcLibOutcome.TransientError -> {
                    hadTransientError = true
                    PDLog.w(PDLog.UI, "LYRICS_PROVIDER_ERR", "provider=${provider.id} songId=${query.songId} err=${outcome.reason}")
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
            if (forceRefresh || options.preferOnline) resolveLocalLyrics(query, genBefore)?.let { return it }
            storeNotFoundInMemoryCache(query.songId, onlineAttempted = true, expectedGen = genBefore)
            return null
        }
        return resolveFallbackLyrics(query, options, forceRefresh, genBefore)
    }

    private suspend fun resolveLocalLyrics(query: LyricsTrackQuery, genBefore: Int): LyricDocument? {
        var deferredTxtSidecar: Pair<String, String>? = null
        if (batchSidecarReader != null) {
            val batchHit = batchSidecarReader.invoke(query, SIDECAR_ALL_EXTENSIONS)
            if (batchHit != null) {
                if (batchHit.first == "txt") {
                    deferredTxtSidecar = batchHit.second
                } else {
                    parseSidecar(batchHit.first, batchHit.second.second, query.durationMs)?.takeIf { !it.isEmpty }?.let {
                        storeInMemoryCache(query.songId, it, genBefore)
                        return it
                    }
                }
            }
        } else {
            for (ext in SIDECAR_PRIORITY_EXTENSIONS) {
                val found = sidecarReader.findSidecar(query, ext) ?: continue
                parseSidecar(ext, found.second, query.durationMs)?.takeIf { !it.isEmpty }?.let {
                    storeInMemoryCache(query.songId, it, genBefore)
                    return it
                }
            }
        }

        currentCoroutineContext().ensureActive()
        embeddedReader.extract(query)?.takeIf { !it.isEmpty }?.let { embedded ->
            storeInMemoryCache(query.songId, embedded, genBefore)
            return embedded
        }

        val txtSidecar = deferredTxtSidecar ?: if (batchSidecarReader == null) sidecarReader.findSidecar(query, "txt") else null
        txtSidecar?.let { (_, rawTxt) ->
            LrcLyricsParser.parseLrcOrPlain(rawTxt, LyricSource.SIDECAR_LRC, query.durationMs)?.takeIf { !it.isEmpty }?.let {
                storeInMemoryCache(query.songId, it, genBefore)
                return it
            }
        }
        return null
    }

    private suspend fun resolveFallbackLyrics(
        query: LyricsTrackQuery,
        options: LyricsFetchOptions,
        forceRefresh: Boolean,
        genBefore: Int,
    ): LyricDocument? = when {
        forceRefresh && options.preferOnline -> {
            (cacheStore.lookup(query, allowNegativeCache = false) as? CachedLookupResult.Hit)?.document
                ?.also { storeInMemoryCache(query.songId, it, genBefore) }
                ?: resolveLocalLyrics(query, genBefore)
        }
        forceRefresh -> {
            resolveLocalLyrics(query, genBefore)
                ?: (cacheStore.lookup(query, allowNegativeCache = false) as? CachedLookupResult.Hit)?.document
                    ?.also { storeInMemoryCache(query.songId, it, genBefore) }
        }
        options.preferOnline -> resolveLocalLyrics(query, genBefore)
        else -> null
    }

    private fun parseSidecar(extension: String, rawText: String, trackDurationMs: Long): LyricDocument? = when (extension) {
        "ttml" -> TtmlLyricsParser.parse(rawText, LyricSource.SIDECAR_TTML, trackDurationMs)
        "lyricsfile.yaml", "lyricsfile.yml", "yaml", "yml" -> YamlLyricsParser.parse(rawText, LyricSource.SIDECAR_YAML, trackDurationMs)
        "lrc" -> LrcLyricsParser.parseLrcOrPlain(rawText, LyricSource.SIDECAR_LRC, trackDurationMs)
        else -> null
    }

    // ═══ Provider Client Dispatch & Memory Cache ═══
    private suspend fun fetchAllProviderCandidates(query: LyricsTrackQuery, providers: List<LyricsProviderConfig>): List<LrcLibOutcome.Found> {
        val all = ArrayList<LrcLibOutcome.Found>()
        val seenKeys = HashSet<String>()
        for (provider in providers) {
            val list = when (provider.type) {
                LyricsProviderType.LRCLIB_API -> resolveLrcLibSource(provider)?.fetchAllCandidates(query).orEmpty()
                LyricsProviderType.LYRICSPLUS -> (resolveLyricsPlusSource(provider)?.fetchLyrics(query) as? LrcLibOutcome.Found)?.let(::listOf).orEmpty()
                LyricsProviderType.CUSTOM_HTTP -> (customHttpDataSource.fetchLyrics(query, provider) as? LrcLibOutcome.Found)?.let(::listOf).orEmpty()
            }
            for (item in list) if (seenKeys.add("${item.format.name}:${item.rawContent.trim()}")) all.add(item)
        }
        return all
    }

    private suspend fun fetchFromProvider(query: LyricsTrackQuery, provider: LyricsProviderConfig): LrcLibOutcome =
        when (provider.type) {
            LyricsProviderType.LRCLIB_API -> resolveLrcLibSource(provider)?.fetchLyrics(query) ?: LrcLibOutcome.TransientError("Invalid LRCLIB URL")
            LyricsProviderType.LYRICSPLUS -> resolveLyricsPlusSource(provider)?.fetchLyrics(query) ?: LrcLibOutcome.TransientError("Invalid LyricsPlus URL")
            LyricsProviderType.CUSTOM_HTTP -> customHttpDataSource.fetchLyrics(query, provider)
        }

    private fun resolveLrcLibSource(provider: LyricsProviderConfig): LrcLibDataSource? {
        val trimmedUrl = provider.baseUrl.trim()
        if (provider.isDefault && (trimmedUrl == LyricsProviderConfig.DEFAULT_LRCLIB_URL)) return lrcLibDataSource
        val httpUrl = trimmedUrl.toHttpUrlOrNull() ?: return null
        return lrcLibMirrorClients.getOrPut(httpUrl.toString()) { LrcLibDataSource(baseUrl = httpUrl, client = sharedHttpClient) }
    }

    private fun resolveLyricsPlusSource(provider: LyricsProviderConfig): LyricsPlusDataSource? {
        val trimmedUrl = provider.baseUrl.trim()
        if (provider.isDefault && (trimmedUrl == LyricsProviderConfig.DEFAULT_LYRICSPLUS_URL)) return lyricsPlusDataSource
        val httpUrl = trimmedUrl.toHttpUrlOrNull() ?: return null
        val normalizedBase = httpUrl.toString().trimEnd('/')
        return lyricsPlusMirrorClients.getOrPut(normalizedBase) { LyricsPlusDataSource(client = sharedHttpClient, mirrors = listOf(normalizedBase)) }
    }

    private fun canPerformRemoteFetch(options: LyricsFetchOptions, forceRefresh: Boolean): Boolean {
        val status = networkStatusProvider()
        if (status == NetworkStatus.NONE) return false
        if (forceRefresh) return true
        if (!options.autoDownloadOnline) return false
        return !(options.wifiOnly && (status != NetworkStatus.WIFI_OR_UNMETERED))
    }

    private fun storeInMemoryCache(songId: Long, document: LyricDocument, expectedGen: Int) {
        if (memoryGeneration.get() == expectedGen) synchronized(memoryLock) { memoryCache[songId] = MemoryCacheEntry.Found(document) }
    }

    private fun storeNotFoundInMemoryCache(songId: Long, onlineAttempted: Boolean, expectedGen: Int) {
        if (memoryGeneration.get() == expectedGen) {
            val expiresAtMs = cacheStore.currentTimeMs() + NEGATIVE_MEMORY_TTL_MS
            synchronized(memoryLock) { memoryCache[songId] = MemoryCacheEntry.NotFound(onlineAttempted, expiresAtMs) }
        }
    }

    companion object {
        @Volatile
        private var instance: LyricsRepository? = null

        fun getInstance(context: Context): LyricsRepository =
            instance ?: synchronized(this) {
                instance ?: buildAndroidRepository(context.applicationContext).also { instance = it }
            }
    }
}
