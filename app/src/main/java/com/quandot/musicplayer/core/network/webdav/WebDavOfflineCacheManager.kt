/**
 * WebDavOfflineCacheManager — Automatic streaming audio cache & LRU auto-clean manager for WebDAV.
 *
 * @remarks
 * Wraps [WebDavDataSource] with Media3 [SimpleCache] + [CacheDataSource] inside `filesDir/webdav_audio_cache`
 * so streamed Hi-Res WebDAV byte spans are cached transparently on first playback and served from
 * disk on seeks/replays without manual download workflows. Supports user-configurable automatic
 * LRU cache eviction (toggle + size cap) and one-tap cache cleanup.
 *
 * @see WebDavDataSource
 */
package com.quandot.musicplayer.core.network.webdav

// External SDK / Jetpack / third-party libraries
import android.content.Context
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.WEBDAV_URI_SCHEME

// ═══ Constants ═══
private const val AUDIO_CACHE_DIR = "webdav_audio_cache"
private const val LEGACY_OFFLINE_CACHE_DIR = "webdav_offline"
private const val CACHE_PREFS_NAME = "playdepth_webdav_cache_prefs"
private const val KEY_AUTO_CLEAN_ENABLED = "auto_clean_enabled"
private const val KEY_MAX_CACHE_SIZE_MB = "max_cache_size_mb"

private const val DEFAULT_AUTO_CLEAN_ENABLED = true
private const val DEFAULT_MAX_CACHE_SIZE_MB = 1024
private const val MIN_CACHE_SIZE_MB = 64
private const val BYTES_PER_MIB = 1024L * 1024L
private val SIZE_REFRESH_DEBOUNCE = 250.milliseconds

val WEBDAV_CACHE_LIMIT_OPTIONS_MB: List<Int> = listOf(512, 1024, 2048, 5120)

// ═══ Cache Limit & LRU Evictor ═══
internal fun resolveWebDavCacheMaxBytes(autoCleanEnabled: Boolean, maxSizeMb: Int): Long =
    if (!autoCleanEnabled) {
        Long.MAX_VALUE
    } else {
        maxSizeMb.coerceAtLeast(MIN_CACHE_SIZE_MB).toLong() * BYTES_PER_MIB
    }

@OptIn(UnstableApi::class)
internal class DynamicLruWebDavCacheEvictor(
    initialMaxBytes: Long,
    private val onCacheMutated: () -> Unit = {},
) : CacheEvictor {
    private val maxBytesRef = AtomicLong(initialMaxBytes)
    private val stateLock = Any()
    private val leastRecentlyUsed = TreeSet(::compareSpans)
    private var currentSize: Long = 0L

    fun updateMaxBytes(cache: Cache?, newMaxBytes: Long) {
        maxBytesRef.set(newMaxBytes)
        if (cache != null) {
            evictCache(cache, requiredSpace = 0L)
            onCacheMutated()
        }
    }

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) {
            evictCache(cache, length)
        }
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        synchronized(stateLock) {
            leastRecentlyUsed.add(span)
            currentSize += span.length
        }
        evictCache(cache, 0L)
        onCacheMutated()
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        synchronized(stateLock) {
            if (leastRecentlyUsed.remove(span)) {
                currentSize = (currentSize - span.length).coerceAtLeast(0L)
            }
        }
        onCacheMutated()
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        synchronized(stateLock) {
            if (leastRecentlyUsed.remove(oldSpan)) {
                currentSize = (currentSize - oldSpan.length).coerceAtLeast(0L)
            }
            leastRecentlyUsed.add(newSpan)
            currentSize += newSpan.length
        }
        evictCache(cache, 0L)
    }

    private fun evictCache(cache: Cache, requiredSpace: Long) {
        val attempted = HashSet<CacheSpan>()
        while (true) {
            val candidate = synchronized(stateLock) {
                val limit = maxBytesRef.get()
                if (limit == Long.MAX_VALUE || currentSize + requiredSpace <= limit) {
                    null
                } else {
                    leastRecentlyUsed.firstOrNull { it !in attempted }
                }
            } ?: break
            attempted.add(candidate)
            runCatching { cache.removeSpan(candidate) }
        }
    }

    private companion object {
        fun compareSpans(lhs: CacheSpan, rhs: CacheSpan): Int {
            val diff = lhs.lastTouchTimestamp - rhs.lastTouchTimestamp
            if (diff != 0L) return if (diff < 0L) -1 else 1
            return lhs.compareTo(rhs)
        }
    }
}

// ═══ Offline Cache Manager ═══
@OptIn(UnstableApi::class)
class WebDavOfflineCacheManager private constructor(
    private val appContext: Context,
) {
    companion object {
        @Volatile
        private var instance: WebDavOfflineCacheManager? = null

        fun getInstance(context: Context): WebDavOfflineCacheManager {
            return instance ?: synchronized(this) {
                instance ?: WebDavOfflineCacheManager(
                    appContext = context.applicationContext,
                ).also { instance = it }
            }
        }
    }

    private val prefs = appContext.getSharedPreferences(CACHE_PREFS_NAME, Context.MODE_PRIVATE)
    private val cacheDir = File(appContext.filesDir, AUDIO_CACHE_DIR)
    private val legacyOfflineDir = File(appContext.filesDir, LEGACY_OFFLINE_CACHE_DIR)
    private val cacheLock = Any()
    private val sizeRefreshPending = AtomicBoolean(false)

    @Volatile
    private var databaseProvider: DatabaseProvider? = null

    @Volatile
    private var simpleCache: SimpleCache? = null

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            PDLog.e(PDLog.SCANNER, "WEBDAV_CACHE_ERR", "err=${t.message}", t)
        },
    )

    private val _autoCleanEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_AUTO_CLEAN_ENABLED, DEFAULT_AUTO_CLEAN_ENABLED),
    )
    val autoCleanEnabled: StateFlow<Boolean> = _autoCleanEnabled.asStateFlow()

    private val _maxCacheSizeMb = MutableStateFlow(
        normalizeCacheLimitMb(prefs.getInt(KEY_MAX_CACHE_SIZE_MB, DEFAULT_MAX_CACHE_SIZE_MB)),
    )
    val maxCacheSizeMb: StateFlow<Int> = _maxCacheSizeMb.asStateFlow()

    private val _cacheSizeBytes = MutableStateFlow(0L)
    val cacheSizeBytes: StateFlow<Long> = _cacheSizeBytes.asStateFlow()

    private val evictor = DynamicLruWebDavCacheEvictor(
        initialMaxBytes = resolveWebDavCacheMaxBytes(
            autoCleanEnabled = _autoCleanEnabled.value,
            maxSizeMb = _maxCacheSizeMb.value,
        ),
        onCacheMutated = ::scheduleSizeRefresh,
    )

    init {
        scope.launch {
            cleanupLegacyOfflineDirectory()
            refreshCacheSize()
        }
    }

    /**
     * Wraps an upstream [WebDavDataSource.Factory] with Media3 [CacheDataSource] so streamed audio
     * bytes are cached automatically and initialized off the main thread on first playback.
     */
    fun wrapDataSourceFactory(upstreamFactory: DataSource.Factory): DataSource.Factory {
        val delegateFactory by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            CacheDataSource.Factory()
                .setCache(getOrCreateCache())
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setCacheKeyFactory { dataSpec -> dataSpec.key ?: dataSpec.uri.toString() }
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }
        return DataSource.Factory { delegateFactory.createDataSource() }
    }

    fun setAutoCleanEnabled(enabled: Boolean) {
        if (_autoCleanEnabled.value == enabled) return
        _autoCleanEnabled.value = enabled
        prefs.edit { putBoolean(KEY_AUTO_CLEAN_ENABLED, enabled) }
        applyEvictorLimitAsync()
    }

    fun setMaxCacheSizeMb(limitMb: Int) {
        val normalized = normalizeCacheLimitMb(limitMb)
        if (_maxCacheSizeMb.value == normalized) return
        _maxCacheSizeMb.value = normalized
        prefs.edit { putInt(KEY_MAX_CACHE_SIZE_MB, normalized) }
        applyEvictorLimitAsync()
    }

    suspend fun refreshCacheSize() = withContext(AppDispatchers.backgroundWorker) {
        _cacheSizeBytes.value = getOrCreateCache().cacheSpace
    }

    suspend fun getTotalCacheBytes(): Long = withContext(AppDispatchers.backgroundWorker) {
        getOrCreateCache().cacheSpace.also { _cacheSizeBytes.value = it }
    }

    suspend fun deleteSongCache(webDavUri: String): Boolean = withContext(Dispatchers.IO) {
        val cache = getOrCreateCache()
        runCatching { cache.removeResource(webDavUri) }
        _cacheSizeBytes.value = cache.cacheSpace
        true
    }

    suspend fun deleteAccountCache(accountId: String) = withContext(Dispatchers.IO) {
        val prefix = "$WEBDAV_URI_SCHEME://$accountId/"
        val cache = getOrCreateCache()
        cache.keys.toList()
            .filter { it.startsWith(prefix, ignoreCase = true) }
            .forEach { key -> runCatching { cache.removeResource(key) } }
        _cacheSizeBytes.value = cache.cacheSpace
    }

    suspend fun clearAllCache() = withContext(Dispatchers.IO) {
        val cache = getOrCreateCache()
        cache.keys.toList().forEach { key ->
            runCatching { cache.removeResource(key) }
        }
        _cacheSizeBytes.value = cache.cacheSpace
    }

    private fun getOrCreateCache(): SimpleCache {
        simpleCache?.let { return it }
        return synchronized(cacheLock) {
            simpleCache ?: run {
                cacheDir.mkdirs()
                val db = databaseProvider ?: StandaloneDatabaseProvider(appContext).also {
                    databaseProvider = it
                }
                SimpleCache(cacheDir, evictor, db).also { created ->
                    simpleCache = created
                    _cacheSizeBytes.value = created.cacheSpace
                }
            }
        }
    }

    private fun applyEvictorLimitAsync() {
        val limitBytes = resolveWebDavCacheMaxBytes(
            autoCleanEnabled = _autoCleanEnabled.value,
            maxSizeMb = _maxCacheSizeMb.value,
        )
        scope.launch {
            val cache = getOrCreateCache()
            evictor.updateMaxBytes(cache, limitBytes)
            _cacheSizeBytes.value = cache.cacheSpace
        }
    }

    private fun scheduleSizeRefresh() {
        if (!sizeRefreshPending.compareAndSet(false, true)) return
        scope.launch {
            delay(SIZE_REFRESH_DEBOUNCE)
            sizeRefreshPending.set(false)
            simpleCache?.let { _cacheSizeBytes.value = it.cacheSpace }
        }
    }

    private fun cleanupLegacyOfflineDirectory() {
        if (legacyOfflineDir.exists()) {
            runCatching { legacyOfflineDir.deleteRecursively() }
        }
    }

    private fun normalizeCacheLimitMb(rawMb: Int): Int =
        if (rawMb in WEBDAV_CACHE_LIMIT_OPTIONS_MB) rawMb else DEFAULT_MAX_CACHE_SIZE_MB
}
