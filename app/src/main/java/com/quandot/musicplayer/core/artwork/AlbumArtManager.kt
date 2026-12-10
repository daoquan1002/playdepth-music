/**
 * AlbumArtManager — Unified album-level artwork pipeline with single-flight deduplication,
 * multi-source priority fetching, dual-resolution downsampling, and L1 RAM + L2 WebP disk caching.
 *
 * @remarks
 * Every artwork request is keyed by canonical album identity (`albumId` when valid, or a fixed
 * SHA-256 hash of `normalizedAlbumName + normalizedAlbumArtist`) paired with one of two resolution
 * buckets (`THUMBNAIL` at 224px for lists/grids/MiniPlayer, `HIGH_RES` at 960px for Now Playing).
 * Ref-counted in-flight deduplication ensures multiple visible songs from the same album trigger
 * exactly one disk/IPC decode, while scrolling all waiters off-screen cancels the shared job and
 * its `CancellationSignal` immediately. All I/O, downsampling, and WebP serialization execute
 * strictly on background-priority worker threads (`THREAD_PRIORITY_BACKGROUND` /
 * `THREAD_PRIORITY_LOWEST`) so UI and `RenderThread` never suffer CPU contention.
 *
 * @see AlbumArtCache
 * @see AudioCoverFetcher
 * @see com.quandot.musicplayer.ui.components.AlbumArtImage
 */
package com.quandot.musicplayer.core.artwork

// External SDK / Jetpack / third-party libraries
import android.content.ComponentCallbacks2
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import android.os.OperationCanceledException
import android.os.Process
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.media3.common.Player
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.core.database.scanner.AudioMetadataParser
import com.quandot.musicplayer.core.database.scanner.extractExtensionLower
import com.quandot.musicplayer.core.network.webdav.HttpRangeByteSource
import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository
import com.quandot.musicplayer.core.network.webdav.WebDavClient
import com.quandot.musicplayer.core.network.webdav.WebDavHttpClientFactory
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.core.model.isWebDavUri

// ═══ Constants ═══
private const val DISK_CACHE_DIR_NAME = "album_art_cache"
private const val ALBUM_ART_BASE_URI = "content://media/external/audio/albumart"
private const val SYNTHETIC_ALBUM_ID_FLAG = 0x40000000_00000000L

private const val L1_HEAP_FRACTION = 0.13 // 13% of max available heap (within 12-15% target)
private const val L1_MIN_CACHE_KB = 8 * 1024 // 8 MB floor for low-RAM devices
private const val L1_MAX_CACHE_KB = 64 * 1024 // 64 MB ceiling to protect audio DSP & UI heap

private const val L2_DISK_CACHE_MAX_BYTES = 96L * 1024L * 1024L // 96 MB WebP disk cache cap (3 buckets)
private const val L2_DISK_CACHE_PRUNE_TARGET_BYTES = 76L * 1024L * 1024L
private const val L2_WEBP_QUALITY = 86
private const val L2_ATIME_TOUCH_INTERVAL_MS = 60L * 60L * 1000L
private const val L2_PRUNE_WRITE_INTERVAL = 24

private const val IO_DECODE_CONCURRENCY = 2
private const val WEBDAV_ART_DECODE_CONCURRENCY = 6
private const val WEBDAV_BG_ART_CONCURRENCY = 4
private const val WEBDAV_MAX_RANGE_BYTES = 4L * 1024L * 1024L
private const val MIN_SYSTEM_THUMB_RATIO = 0.75f
private const val MAX_FOLDER_CACHE_ENTRIES = 1024
private const val MAX_ALBUM_PROBE_TRACKS = 3
private const val BYTES_PER_KB = 1024
private const val HASH_HEX_LENGTH = 16

private val WHITESPACE_REGEX = Regex("\\s+")
private val ALBUM_ART_CONTENT_URI: Uri by lazy { Uri.parse(ALBUM_ART_BASE_URI) }

private val GENERIC_ALBUM_OR_FOLDER_NAMES = setOf(
    "download", "downloads", "music", "audio", "songs", "song",
    "recordings", "recording", "podcasts", "ringtones", "notifications",
    "alarms", "documents", "dcim", "pictures", "movies", "media",
    "bluetooth", "telegram", "whatsapp", "whatsapp audio", "zalo",
    "0", "sdcard", "internal storage", "external", "root",
    "<unknown>", "unknown", "unknown album", "album không tên", "album không xác định"
)

// ═══ Types & Contracts ═══

/**
 * Three-tier resolution buckets matching UI display densities:
 * - [THUMBNAIL] (224px) for compact 44-52dp rows, queue rows, and MiniPlayer.
 * - [CARD] (512px) for 110-185dp cards (Albums Grid, Songs Grid, Home Carousel, Detail Headers).
 * - [HIGH_RES] (1024px) for full-screen Now Playing artwork and Media3 notifications.
 */
enum class ArtResolutionBucket(
    val maxSizePx: Int,
    val diskTag: String
) {
    /** 224px (within 160-240px target) for compact song rows, queue rows, and MiniPlayer. */
    THUMBNAIL(maxSizePx = 224, diskTag = "thumb"),

    /** 512px for large cards (Albums Grid, Songs Grid, Home Album Carousel, Detail Headers). */
    CARD(maxSizePx = 512, diskTag = "card"),

    /** 1024px (within 800-1080px target) for Classic Now Playing artwork and Media3 notifications. */
    HIGH_RES(maxSizePx = 1024, diskTag = "hires"),

    /** 1080px crisp artwork matching 1080p full-bleed Modern Now Playing cover width. */
    ULTRA_RES(maxSizePx = 1080, diskTag = "ultra")
}

/**
 * Immutable artwork request carrying the canonical deduplication key alongside local file and
 * MediaStore source hints. Tracks with an empty or generic album tag set [isTrackIsolated] so each
 * single resolves its own embedded art instead of sharing a synthetic folder-level album key.
 */
@Immutable
data class AlbumArtRequest(
    val albumKey: String,
    val albumId: Long = 0L,
    val albumName: String = "",
    val albumArtist: String = "",
    val songContentUri: Uri? = null,
    val albumArtUri: Uri? = null,
    val songPath: String? = null,
    val isTrackIsolated: Boolean = false
)

/**
 * Memory-resident entry pairing the underlying Android [Bitmap] with its lightweight Compose
 * [ImageBitmap] wrapper so Frame 0 rendering allocates zero extra pixel buffers.
 */
data class CachedArtEntry(
    val bitmap: Bitmap,
    val imageBitmap: ImageBitmap,
    val sizeKb: Int
)

private data class AlbumSourceHint(
    val albumId: Long,
    val albumArtUri: Uri?,
    val sampleSongUri: Uri?,
    val sampleSongPath: String?
)

private class InFlightDecode(
    val deferred: Deferred<CachedArtEntry?>,
    val waiters: AtomicInteger = AtomicInteger(1)
)

private sealed interface WebDavBytesResult {
    class Found(val bytes: ByteArray) : WebDavBytesResult
    data object NotFound : WebDavBytesResult
    data object TransientError : WebDavBytesResult
}

private class InFlightWebDavBytes(
    val deferred: Deferred<WebDavBytesResult>,
    val waiters: AtomicInteger = AtomicInteger(1)
)

// ═══ Album Key Normalization & Model Extensions ═══

/**
 * Returns `true` when [name] is blank, a placeholder (`<unknown>`, `Album không tên`), or a
 * shared/generic media directory name (`Download`, `Music`, `Zalo`, etc.).
 */
fun isGenericAlbumOrFolderName(name: String?): Boolean {
    val normalized = name?.trim()?.lowercase(Locale.ROOT) ?: return true
    return normalized.isEmpty() || normalized in GENERIC_ALBUM_OR_FOLDER_NAMES
}

/**
 * Returns `true` when a track lacks a real album tag and must be keyed per track (`trk_*`) rather
 * than sharing an album-level cache slot with unrelated tracks in the same folder.
 */
fun isStandaloneTrackAlbum(albumName: String?, songPath: String? = null): Boolean {
    if (isGenericAlbumOrFolderName(albumName)) return true
    if (!songPath.isNullOrBlank()) {
        val lastSlash = songPath.lastIndexOf('/')
        val parentName = if (lastSlash > 0) {
            val prevSlash = songPath.lastIndexOf('/', lastSlash - 1)
            songPath.substring(prevSlash + 1, lastSlash).trim()
        } else {
            ""
        }
        if (parentName.isNotEmpty() &&
            isGenericAlbumOrFolderName(parentName) &&
            albumName.equals(parentName, ignoreCase = true)
        ) {
            return true
        }
    }
    return false
}

/**
 * Resolves a stable per-track key for standalone tracks whose album tag is blank/generic.
 */
fun computeTrackArtKey(
    songId: Long,
    songPath: String? = null,
    contentUriStr: String? = null
): String {
    if (songId != 0L) {
        return "trk_$songId"
    }
    val seed = normalizeMetadataToken(songPath?.takeIf { it.isNotBlank() } ?: contentUriStr)
        .ifEmpty { "unknown_track" }
    return "trk_h_${stableShortSha256(seed)}"
}

/**
 * Resolves the canonical artwork cache key for a song: isolated `trk_*` when its album tag is
 * blank/generic, or deduplicated `alb_*` for tracks belonging to a real album.
 */
fun computeSongArtworkKey(
    songId: Long,
    albumId: Long,
    albumName: String?,
    albumArtist: String?,
    songPath: String? = null,
    contentUriStr: String? = null
): String {
    if (isStandaloneTrackAlbum(albumName, songPath)) {
        return computeTrackArtKey(songId = songId, songPath = songPath, contentUriStr = contentUriStr)
    }
    return computeAlbumArtKey(
        albumId = albumId,
        albumName = albumName,
        albumArtist = albumArtist,
        fallbackUriOrPath = songPath?.takeIf { it.isNotBlank() } ?: contentUriStr
    )
}

/**
 * Resolves a stable album-level deduplication key from [albumId], falling back to a deterministic
 * SHA-256 hash of `normalizedAlbumName + normalizedAlbumArtist` when [albumId] is missing or invalid.
 */
fun computeAlbumArtKey(
    albumId: Long,
    albumName: String?,
    albumArtist: String?,
    fallbackUriOrPath: String? = null
): String {
    if (albumId > 0L) {
        return "alb_$albumId"
    }
    val normAlbum = normalizeMetadataToken(albumName)
    val normArtist = normalizeMetadataToken(albumArtist)
    val seed = if (normAlbum.isNotEmpty() || normArtist.isNotEmpty()) {
        "$normAlbum|$normArtist"
    } else {
        normalizeMetadataToken(fallbackUriOrPath).ifEmpty { "unknown_album" }
    }
    return "alb_h_${stableShortSha256(seed)}"
}

fun Song.toAlbumArtRequest(): AlbumArtRequest {
    val effectiveArtist = albumArtist.ifBlank { artist }
    val isolated = isStandaloneTrackAlbum(album, path)
    if (isolated) {
        val trackKey = computeTrackArtKey(
            songId = id,
            songPath = path,
            contentUriStr = contentUri.takeIf { it != Uri.EMPTY }?.toString()
        )
        return AlbumArtRequest(
            albumKey = trackKey,
            albumId = 0L,
            albumName = album,
            albumArtist = effectiveArtist,
            songContentUri = contentUri.takeIf { it != Uri.EMPTY },
            albumArtUri = null,
            songPath = path.takeIf { it.isNotBlank() },
            isTrackIsolated = true
        )
    }

    val validMediaStoreAlbumId = albumId > 0L && (albumId and SYNTHETIC_ALBUM_ID_FLAG) == 0L
    val mediaStoreAlbumArtUri = if (validMediaStoreAlbumId) {
        ContentUris.withAppendedId(ALBUM_ART_CONTENT_URI, albumId)
    } else {
        albumArtUri
    }
    val key = computeAlbumArtKey(
        albumId = albumId,
        albumName = album,
        albumArtist = effectiveArtist,
        fallbackUriOrPath = path.ifBlank { contentUri.toString() }
    )
    return AlbumArtRequest(
        albumKey = key,
        albumId = albumId,
        albumName = album,
        albumArtist = effectiveArtist,
        songContentUri = contentUri.takeIf { it != Uri.EMPTY },
        albumArtUri = mediaStoreAlbumArtUri,
        songPath = path.takeIf { it.isNotBlank() },
        isTrackIsolated = false
    )
}

fun Album.toAlbumArtRequest(): AlbumArtRequest {
    val genericAlbum = isGenericAlbumOrFolderName(title)
    val validMediaStoreAlbumId = !genericAlbum && id > 0L && (id and SYNTHETIC_ALBUM_ID_FLAG) == 0L
    val mediaStoreAlbumArtUri = if (genericAlbum) {
        null
    } else {
        albumArtUri ?: if (validMediaStoreAlbumId) {
            ContentUris.withAppendedId(ALBUM_ART_CONTENT_URI, id)
        } else {
            null
        }
    }
    val key = computeAlbumArtKey(
        albumId = id,
        albumName = title,
        albumArtist = artist,
        fallbackUriOrPath = sampleSongPath.ifBlank { sampleSongUri?.toString() }
    )
    return AlbumArtRequest(
        albumKey = key,
        albumId = if (genericAlbum) 0L else id,
        albumName = title,
        albumArtist = artist,
        songContentUri = sampleSongUri?.takeIf { it != Uri.EMPTY },
        albumArtUri = mediaStoreAlbumArtUri,
        songPath = sampleSongPath.takeIf { it.isNotBlank() },
        isTrackIsolated = genericAlbum
    )
}

// ═══ Album Art Manager ═══

class AlbumArtManager private constructor(private val appContext: Context) {

    companion object {
        @Volatile
        private var instance: AlbumArtManager? = null

        fun init(context: Context): AlbumArtManager {
            return getInstance(context)
        }

        fun getInstance(context: Context): AlbumArtManager {
            return instance ?: synchronized(this) {
                instance ?: AlbumArtManager(context.applicationContext).also { instance = it }
            }
        }
    }

    // ═══ Internal State & Caches ═══
    private val artExtractor = AlbumArtCache(appContext)
    private val diskCacheDir = File(appContext.cacheDir, DISK_CACHE_DIR_NAME)

    private sealed interface ArtFetchResult {
        class Found(
            val bitmap: Bitmap,
            val sourceBytes: ByteArray? = null
        ) : ArtFetchResult
        data object NotFound : ArtFetchResult
        data object TransientError : ArtFetchResult
    }

    private val ioDecodeDispatcher = AppDispatchers.newBackgroundDispatcher(
        threads = IO_DECODE_CONCURRENCY,
        namePrefix = "PD-ArtDecode",
        priority = Process.THREAD_PRIORITY_BACKGROUND
    )
    private val webDavArtDispatcher = AppDispatchers.newBackgroundDispatcher(
        threads = WEBDAV_ART_DECODE_CONCURRENCY,
        namePrefix = "PD-WebDavArt",
        priority = Process.THREAD_PRIORITY_BACKGROUND
    )
    private val l2WriteDispatcher = AppDispatchers.newBackgroundDispatcher(
        threads = 1,
        namePrefix = "PD-ArtDisk",
        priority = Process.THREAD_PRIORITY_LOWEST
    )
    private val managerExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        PDLog.e(PDLog.ART_CACHE, "ART_MGR_COROUTINE_ERR", "err=${throwable.message}", throwable)
    }
    private val managerScope = CoroutineScope(SupervisorJob() + ioDecodeDispatcher + managerExceptionHandler)
    private val webDavArtScope = CoroutineScope(SupervisorJob() + webDavArtDispatcher + managerExceptionHandler)
    private val l2WriteScope = CoroutineScope(SupervisorJob() + l2WriteDispatcher + managerExceptionHandler)
    private val webDavBgSemaphore = Semaphore(WEBDAV_BG_ART_CONCURRENCY)

    private val l1MaxSizeKb: Int = computeL1CacheSizeKb()
    private val l1Cache = object : LruCache<String, CachedArtEntry>(l1MaxSizeKb) {
        override fun sizeOf(key: String, value: CachedArtEntry): Int = value.sizeKb
    }

    // Bounded LRU negative cache of albumKeys confirmed to have no artwork across all priority sources
    private val negativeCacheLock = Any()
    private val negativeCache = object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > 4096
    }

    // Per-directory folder-cover lookup cache to avoid repeated filesystem probes during scrolling
    private val folderCoverCache = ConcurrentHashMap<String, Optional<File>>()
    private val webDavClient: WebDavClient get() = WebDavClient.shared

    // O(1) in-memory map from albumKey -> representative song URI/path hydrated from library snapshots
    @Volatile
    private var albumSourceIndex: Map<String, AlbumSourceHint> = emptyMap()

    @Volatile
    private var webDavRequestIndex: Map<String, AlbumArtRequest> = emptyMap()

    // Single-flight deduplication table keyed by "${albumKey}_${bucket.name}"
    private val inFlightDecodes = ConcurrentHashMap<String, InFlightDecode>()
    private val inFlightLock = Any()

    // Single-flight WebDAV download deduplication keyed by albumKey across all resolution buckets
    private val inFlightWebDavBytes = ConcurrentHashMap<String, InFlightWebDavBytes>()
    private val webDavFetchLock = Any()

    // Pinned entries for the currently playing track so closing & reopening NowPlayingSheet
    // (after library scrolling or background TRIM_MEMORY_UI_HIDDEN) always hits L1 on Frame 0
    private val pinnedLock = Any()
    @Volatile
    private var pinnedAlbumKey: String? = null
    private val pinnedEntries = ConcurrentHashMap<ArtResolutionBucket, CachedArtEntry>()

    private val diskWriteCounter = AtomicInteger(0)
    private val isPruningL2 = AtomicBoolean(false)
    private val versionCounter = AtomicLong(0L)
    private val _cacheVersion = MutableStateFlow(0L)
    val cacheVersion: StateFlow<Long> = _cacheVersion.asStateFlow()

    @Volatile
    private var queuePreloadJob: Job? = null

    private fun isNegativelyCached(albumKey: String): Boolean =
        synchronized(negativeCacheLock) { negativeCache.containsKey(albumKey) }

    private fun markNegativelyCached(albumKey: String) {
        synchronized(negativeCacheLock) { negativeCache[albumKey] = true }
    }

    private fun removeNegativeCache(albumKey: String) {
        synchronized(negativeCacheLock) { negativeCache.remove(albumKey) }
    }

    private fun clearNegativeCache() {
        synchronized(negativeCacheLock) { negativeCache.clear() }
    }

    // ═══ Library Source Indexing ═══

    /**
     * Populates O(1) representative track hints per album so album-grid cards resolve local folder
     * artwork (Priority 1) without issuing MediaStore queries while scrolling.
     */
    fun indexLibrarySources(songs: List<Song>, albums: List<Album>) {
        val nextIndex = HashMap<String, AlbumSourceHint>(albums.size.coerceAtLeast(16))
        val nextWebDavIndex = HashMap<String, AlbumArtRequest>()
        for (song in songs) {
            val req = song.toAlbumArtRequest()
            if (!nextIndex.containsKey(req.albumKey)) {
                nextIndex[req.albumKey] = AlbumSourceHint(
                    albumId = song.albumId,
                    albumArtUri = req.albumArtUri,
                    sampleSongUri = req.songContentUri,
                    sampleSongPath = req.songPath
                )
            }
            if (isWebDavUri(req.songContentUri) || isWebDavPath(req.songPath)) {
                req.songPath?.let { nextWebDavIndex.putIfAbsent(it, req) }
                req.songContentUri?.toString()?.let { nextWebDavIndex.putIfAbsent(it, req) }
            }
        }
        for (album in albums) {
            val req = album.toAlbumArtRequest()
            if (!nextIndex.containsKey(req.albumKey)) {
                nextIndex[req.albumKey] = AlbumSourceHint(
                    albumId = album.id,
                    albumArtUri = req.albumArtUri,
                    sampleSongUri = req.songContentUri,
                    sampleSongPath = req.songPath
                )
            }
        }
        albumSourceIndex = nextIndex
        webDavRequestIndex = nextWebDavIndex
    }

    // ═══ Synchronous L1 Reads (Safe for Main Thread Frame 0) ═══

    /**
     * Pins cached artwork buckets for the currently playing [albumKey] so LRU eviction while
     * browsing the library or `TRIM_MEMORY_UI_HIDDEN` never causes Now Playing to flash its
     * fallback gradient when reopened.
     */
    fun setPinnedAlbumKey(albumKey: String?) {
        synchronized(pinnedLock) {
            if (pinnedAlbumKey == albumKey) return
            pinnedAlbumKey = albumKey
            pinnedEntries.clear()
            if (albumKey != null) {
                for (bucket in ArtResolutionBucket.entries) {
                    val existing = l1Cache.get(compositeKey(albumKey, bucket))
                    if (existing != null && !existing.bitmap.isRecycled) {
                        pinnedEntries[bucket] = existing
                    }
                }
            }
        }
    }

    fun getFromL1(albumKey: String, bucket: ArtResolutionBucket): CachedArtEntry? =
        PerfTrace.section("PD:Art:L1Lookup") {
            val compKey = compositeKey(albumKey, bucket)
            val entry = l1Cache.get(compKey)
            if (entry != null) {
                if (entry.bitmap.isRecycled) {
                    l1Cache.remove(compKey)
                    return@section null
                }
                return@section entry
            }
            if (albumKey == pinnedAlbumKey) {
                val pinned = synchronized(pinnedLock) {
                    if (albumKey == pinnedAlbumKey) pinnedEntries[bucket] else null
                }
                if (pinned != null) {
                    if (pinned.bitmap.isRecycled) {
                        synchronized(pinnedLock) {
                            if (albumKey == pinnedAlbumKey) pinnedEntries.remove(bucket)
                        }
                        return@section null
                    }
                    l1Cache.put(compKey, pinned)
                    return@section pinned
                }
            }
            null
        }

    fun getCachedImageBitmap(albumKey: String, bucket: ArtResolutionBucket): ImageBitmap? {
        return getFromL1(albumKey, bucket)?.imageBitmap
    }

    fun isKnownMissing(albumKey: String): Boolean = isNegativelyCached(albumKey)

    fun hasDiskCachedArt(albumKey: String, bucket: ArtResolutionBucket): Boolean {
        if (getFromL1(albumKey, bucket) != null) return true
        return ArtResolutionBucket.entries.any { candidate ->
            candidate.maxSizePx >= bucket.maxSizePx &&
                diskCacheFile(albumKey, candidate).let { it.exists() && it.length() > 0L }
        }
    }

    /**
     * Warms WebDAV artwork into L1 RAM + L2 WebP disk cache if missing, deduplicating with any
     * concurrent UI artwork request for the same album.
     */
    suspend fun warmWebDavArtworkIfMissing(song: Song): Boolean {
        val req = song.toAlbumArtRequest()
        if (hasDiskCachedArt(req.albumKey, ArtResolutionBucket.CARD)) return false
        removeNegativeCache(req.albumKey)
        return loadEntry(req, ArtResolutionBucket.CARD, isPriority = false) != null
    }

    fun notifyArtworkChanged() {
        bumpCacheVersion()
    }

    // ═══ Asynchronous Deduplicated Load Pipeline ═══

    /**
     * Loads and caches album artwork for [request] at [bucket] resolution.
     *
     * Concurrent requests sharing `(request.albumKey, bucket)` attach to a single in-flight job.
     * Cancelling the caller decrements the waiter count and cancels the underlying I/O job once
     * no active callers remain.
     */
    suspend fun loadEntry(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
        isPriority: Boolean = false
    ): CachedArtEntry? {
        val compKey = compositeKey(request.albumKey, bucket)

        // 1. L1 RAM fast path
        getFromL1(request.albumKey, bucket)?.let { return it }

        // 2. Negative cache fast path
        if (isNegativelyCached(request.albumKey)) {
            return null
        }

        // 3. Single-flight in-flight deduplication with ref-counted cancellation
        val enriched = enrichRequest(request)
        val inFlight = acquireOrCreateInFlight(compKey, enriched, bucket, isPriority)

        return try {
            inFlight.deferred.await()
        } catch (ce: CancellationException) {
            releaseInFlightOnCancel(compKey, inFlight)
            throw ce
        }
    }

    suspend fun loadImageBitmap(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
        isPriority: Boolean = false
    ): ImageBitmap? = loadEntry(request, bucket, isPriority)?.imageBitmap

    suspend fun loadBitmap(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
        isPriority: Boolean = false
    ): Bitmap? = loadEntry(request, bucket, isPriority)?.bitmap

    /**
     * Resolves a raw `Uri` (e.g., from Coil or Media3 notifications) through the unified pipeline.
     */
    suspend fun loadBitmapForUri(
        uri: Uri,
        bucket: ArtResolutionBucket,
        albumIdHint: Long = 0L,
        albumNameHint: String = "",
        albumArtistHint: String = "",
        songPathHint: String? = null
    ): Bitmap? = withContext(ioDecodeDispatcher) {
        val request = buildRequestFromUri(
            uri = uri,
            albumIdHint = albumIdHint,
            albumNameHint = albumNameHint,
            albumArtistHint = albumArtistHint,
            songPathHint = songPathHint
        )
        loadBitmap(request, bucket)
    }

    // ═══ Preloading & Ambient Color Reuse ═══

    /**
     * Fire-and-forget background preload into L1 + L2 cache on `Dispatchers.IO`.
     */
    fun preload(request: AlbumArtRequest, bucket: ArtResolutionBucket): Job? {
        if (getFromL1(request.albumKey, bucket) != null || isNegativelyCached(request.albumKey)) {
            return null
        }
        return managerScope.launch {
            try {
                loadEntry(request, bucket)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Proactively preloads `HIGH_RES` artwork for immediate `nextTrack` and `previousTrack` in
     * [queue] into L1 RAM so track skips and swipes in Now Playing render at 0 ms.
     */
    fun preloadQueueNeighbors(
        queue: List<Song>,
        currentIndex: Int,
        repeatMode: Int = Player.REPEAT_MODE_OFF,
        bucket: ArtResolutionBucket = ArtResolutionBucket.HIGH_RES
    ) {
        queuePreloadJob?.cancel()
        if (queue.size <= 1 || currentIndex !in queue.indices) return

        val nextIdx = when {
            currentIndex + 1 < queue.size -> currentIndex + 1
            repeatMode == Player.REPEAT_MODE_ALL -> 0
            else -> -1
        }
        val prevIdx = when {
            currentIndex - 1 >= 0 -> currentIndex - 1
            repeatMode == Player.REPEAT_MODE_ALL -> queue.lastIndex
            else -> -1
        }

        val targets = LinkedHashMap<String, AlbumArtRequest>(2)
        queue.getOrNull(nextIdx)?.toAlbumArtRequest()?.let { targets[it.albumKey] = it }
        queue.getOrNull(prevIdx)?.toAlbumArtRequest()?.let { targets.putIfAbsent(it.albumKey, it) }
        if (targets.isEmpty()) return

        queuePreloadJob = managerScope.launch {
            for (req in targets.values) {
                ensureActive()
                if (getFromL1(req.albumKey, bucket) == null &&
                    !isNegativelyCached(req.albumKey)
                ) {
                    try {
                        loadEntry(req, bucket)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    // ═══ Cache Invalidation & Lifecycle Management ═══

    /**
     * Actively invalidates a single album's L1 RAM entries, L2 WebP disk files, negative-cache
     * marker, and ambient color entry (e.g., after editing tags or deleting/updating a track).
     */
    fun invalidateAlbumArt(albumKey: String) {
        invalidateAlbumArts(listOf(albumKey))
    }

    fun invalidateAlbumArts(albumKeys: Collection<String>) {
        if (albumKeys.isEmpty()) return
        for (albumKey in albumKeys) {
            synchronized(inFlightLock) {
                for (bucket in ArtResolutionBucket.entries) {
                    val compKey = compositeKey(albumKey, bucket)
                    inFlightDecodes.remove(compKey)?.deferred?.cancel()
                }
            }
            synchronized(webDavFetchLock) {
                inFlightWebDavBytes.remove(albumKey)?.deferred?.cancel()
            }
            for (bucket in ArtResolutionBucket.entries) {
                l1Cache.remove(compositeKey(albumKey, bucket))
            }
            synchronized(pinnedLock) {
                if (pinnedAlbumKey == albumKey) {
                    pinnedEntries.clear()
                }
            }
            removeNegativeCache(albumKey)
        }
        folderCoverCache.clear()

        val snapshotKeys = albumKeys.toList()
        val deleteDiskAndBump = {
            for (albumKey in snapshotKeys) {
                for (bucket in ArtResolutionBucket.entries) {
                    val file = diskCacheFile(albumKey, bucket)
                    if (file.exists()) {
                        runCatching { file.delete() }
                    }
                }
            }
            bumpCacheVersion()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            managerScope.launch { deleteDiskAndBump() }
        } else {
            deleteDiskAndBump()
        }
    }

    fun invalidateAlbumArt(
        albumId: Long,
        albumName: String? = null,
        albumArtist: String? = null
    ) {
        invalidateAlbumArt(computeAlbumArtKey(albumId, albumName, albumArtist))
    }

    /**
     * Refreshes album art caches when the user triggers a library rescan so updated embedded tags
     * or newly added folder covers appear immediately.
     */
    fun invalidateAllForRescan() {
        synchronized(inFlightLock) {
            inFlightDecodes.values.forEach { it.deferred.cancel() }
            inFlightDecodes.clear()
        }
        synchronized(webDavFetchLock) {
            inFlightWebDavBytes.values.forEach { it.deferred.cancel() }
            inFlightWebDavBytes.clear()
        }
        synchronized(pinnedLock) {
            pinnedEntries.clear()
        }
        clearNegativeCache()
        folderCoverCache.clear()
        l1Cache.evictAll()

        val purgeDiskAndBump = {
            runCatching {
                if (diskCacheDir.exists()) {
                    diskCacheDir.listFiles()?.forEach { it.delete() }
                }
            }
            bumpCacheVersion()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            managerScope.launch { purgeDiskAndBump() }
        } else {
            purgeDiskAndBump()
        }
    }

    fun clearAll() {
        queuePreloadJob?.cancel()
        invalidateAllForRescan()
    }

    @Suppress("DEPRECATION")
    fun onTrimMemory(level: Int) {
        // Note: TRIM_MEMORY_UI_HIDDEN (20) > TRIM_MEMORY_RUNNING_CRITICAL (15), so handle
        // UI_HIDDEN explicitly instead of wiping L1 every time the app goes to background.
        when {
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
                l1Cache.evictAll()
                folderCoverCache.clear()
                clearNegativeCache()
                // Under severe memory pressure, release large pinned buckets while keeping the
                // lightweight THUMBNAIL (or CARD fallback) so reopening Now Playing still has a Frame 0 backdrop.
                synchronized(pinnedLock) {
                    val keepThumb = pinnedEntries[ArtResolutionBucket.THUMBNAIL]
                        ?.takeIf { !it.bitmap.isRecycled }
                    val keepCard = if (keepThumb == null) {
                        pinnedEntries[ArtResolutionBucket.CARD]?.takeIf { !it.bitmap.isRecycled }
                    } else null
                    pinnedEntries.clear()
                    if (keepThumb != null) {
                        pinnedEntries[ArtResolutionBucket.THUMBNAIL] = keepThumb
                    } else if (keepCard != null) {
                        pinnedEntries[ArtResolutionBucket.CARD] = keepCard
                    }
                }
            }
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                l1Cache.trimToSize(l1MaxSizeKb / 2)
            }
        }
    }

    fun getDiskCacheSizeBytes(): Long {
        if (!diskCacheDir.exists()) return 0L
        var total = 0L
        runCatching {
            diskCacheDir.listFiles()?.forEach { file ->
                if (file.isFile) total += file.length()
            }
        }
        return total
    }

    // ═══ Core Fetch & Decode Pipeline (Dispatchers.IO) ═══

    private fun isWebDavRequest(request: AlbumArtRequest): Boolean {
        return isWebDavUri(request.songContentUri) ||
            isWebDavPath(request.songPath) ||
            albumSourceIndex[request.albumKey]?.let {
                isWebDavUri(it.sampleSongUri) || isWebDavPath(it.sampleSongPath)
            } == true
    }

    private fun acquireOrCreateInFlight(
        compKey: String,
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
        isPriority: Boolean
    ): InFlightDecode {
        val isWebDav = isWebDavRequest(request)
        synchronized(inFlightLock) {
            val existing = inFlightDecodes[compKey]
            if (existing != null && !existing.deferred.isCancelled && !existing.deferred.isCompleted) {
                existing.waiters.incrementAndGet()
                return existing
            }
            val scope = if (isWebDav) webDavArtScope else managerScope
            val deferred = scope.async {
                executeFetchAndDecode(request, bucket, isWebDav, isPriority)
            }
            val created = InFlightDecode(deferred)
            inFlightDecodes[compKey] = created
            deferred.invokeOnCompletion {
                synchronized(inFlightLock) {
                    if (inFlightDecodes[compKey] === created) {
                        inFlightDecodes.remove(compKey)
                    }
                }
            }
            return created
        }
    }

    private fun releaseInFlightOnCancel(compKey: String, inFlight: InFlightDecode) {
        synchronized(inFlightLock) {
            if (inFlight.waiters.decrementAndGet() <= 0) {
                inFlight.deferred.cancel()
                if (inFlightDecodes[compKey] === inFlight) {
                    inFlightDecodes.remove(compKey)
                }
            }
        }
    }

    private suspend fun executeFetchAndDecode(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
        isWebDav: Boolean,
        isPriority: Boolean
    ): CachedArtEntry? = withContext(if (isWebDav) webDavArtDispatcher else ioDecodeDispatcher) {
        // Double-check L1 after acquiring slot
        getFromL1(request.albumKey, bucket)?.let { return@withContext it }
        if (isNegativelyCached(request.albumKey)) return@withContext null

        currentCoroutineContext().ensureActive()

        // 1. Exact L2 Disk Cache (<5ms pre-downsampled WebP read, no source file open required)
        decodeFromL2DiskCache(request.albumKey, bucket)?.let { diskBitmap ->
            return@withContext putIntoL1(request.albumKey, bucket, diskBitmap)
        }

        // 2. Higher-resolution L2 Disk Cache fallback -> local downsample (<5ms, 0 network)
        decodeFromHigherL2DiskCache(request.albumKey, bucket)?.let { derivedBitmap ->
            val entry = putIntoL1(request.albumKey, bucket, derivedBitmap)
            l2WriteScope.launch {
                writeToL2DiskCache(request.albumKey, bucket, derivedBitmap)
            }
            return@withContext entry
        }

        currentCoroutineContext().ensureActive()

        // 3. Multi-Source Priority Fetcher (background WebDAV loads yield priority to NowPlaying/MiniPlayer)
        val highPriorityWebDav = isPriority ||
            bucket == ArtResolutionBucket.HIGH_RES ||
            bucket == ArtResolutionBucket.ULTRA_RES ||
            request.albumKey == pinnedAlbumKey
        val fetchResult = if (isWebDav && !highPriorityWebDav) {
            webDavBgSemaphore.withPermit {
                fetchFromMultiSourcePriority(request, bucket)
            }
        } else {
            fetchFromMultiSourcePriority(request, bucket)
        }
        currentCoroutineContext().ensureActive()

        val decodedBitmap: Bitmap
        val rawSourceBytes: ByteArray?
        when (fetchResult) {
            is ArtFetchResult.Found -> {
                decodedBitmap = fetchResult.bitmap
                rawSourceBytes = fetchResult.sourceBytes
            }
            ArtFetchResult.NotFound -> {
                markNegativelyCached(request.albumKey)
                return@withContext null
            }
            ArtFetchResult.TransientError -> {
                // Transient OOM/IO/network error must never poison the negative cache for this album
                return@withContext null
            }
        }

        // Populate L1 immediately, then persist compressed WebP & sibling buckets asynchronously
        // so decode workers never stall on WebP encoding or L2 pruning.
        val entry = putIntoL1(request.albumKey, bucket, decodedBitmap)
        l2WriteScope.launch {
            writeToL2DiskCache(request.albumKey, bucket, decodedBitmap)
            if (rawSourceBytes != null) {
                writeWebDavBucketFanOutToL2(request.albumKey, bucket, rawSourceBytes)
            } else if (bucket != ArtResolutionBucket.THUMBNAIL &&
                getFromL1(request.albumKey, ArtResolutionBucket.THUMBNAIL) == null
            ) {
                runCatching {
                    val derivedThumb = scaleDownIfNeeded(
                        decodedBitmap,
                        ArtResolutionBucket.THUMBNAIL.maxSizePx,
                        recycleSource = false
                    )
                    if (derivedThumb !== decodedBitmap) {
                        putIntoL1(request.albumKey, ArtResolutionBucket.THUMBNAIL, derivedThumb)
                        writeToL2DiskCache(request.albumKey, ArtResolutionBucket.THUMBNAIL, derivedThumb)
                    }
                }
            }
        }

        entry
    }

    /**
     * Multi-source priority fetcher executed on background/WebDAV decode pools:
     * - For normal albums: Folder Art -> System Thumbnail (when >= 75% of bucket target) -> Embedded Picture.
     * - For standalone/empty-album tracks ([AlbumArtRequest.isTrackIsolated]): Embedded Picture from
     *   this exact file -> Song-URI-only System Thumbnail -> Standard Folder Art (never MediaStore
     *   folder-level `albumart/{albumId}` or sibling tracks).
     */
    private suspend fun fetchFromMultiSourcePriority(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket
    ): ArtFetchResult = PerfTrace.async("PD:Art:FetchMultiSource") {
        val targetPx = bucket.maxSizePx
        val minAcceptableSystemPx = (targetPx * MIN_SYSTEM_THUMB_RATIO).roundToInt()
        val resolvedPath = resolveSongPath(request)
        val resolvedSongUri = resolveSongUri(request)
        var hadTransientError = false

        if (isWebDavUri(resolvedSongUri) || isWebDavPath(resolvedPath)) {
            return@async fetchWebDavArtwork(request, resolvedSongUri, resolvedPath, targetPx)
        }

        if (request.isTrackIsolated) {
            // ── Isolated Track Priority 1: Embedded Picture strictly from this file ──
            currentCoroutineContext().ensureActive()
            if (resolvedSongUri != null || !resolvedPath.isNullOrBlank()) {
                val embeddedBytes = try {
                    artExtractor.extractEmbeddedBytes(resolvedSongUri, resolvedPath)
                } catch (_: OutOfMemoryError) {
                    PDLog.w(PDLog.ART_CACHE, "ART_OOM_TRIM", "src=extract_isolated targetKb=${l1MaxSizeKb / 2}")
                    l1Cache.trimToSize(l1MaxSizeKb / 2)
                    hadTransientError = true
                    null
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (embeddedBytes != null && embeddedBytes.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    when (val decoded = decodeByteArrayDownsampled(embeddedBytes, targetPx)) {
                        is ArtFetchResult.Found -> return@async decoded
                        ArtFetchResult.TransientError -> hadTransientError = true
                        ArtFetchResult.NotFound -> Unit
                    }
                }
            }

            // ── Isolated Track Priority 2: System Thumbnail for this song URI only ──
            currentCoroutineContext().ensureActive()
            when (val sysRes = fetchSystemThumbnail(request, resolvedSongUri, targetPx, songUriOnly = true)) {
                is ArtFetchResult.Found -> return@async ArtFetchResult.Found(
                    scaleDownIfNeeded(sysRes.bitmap, targetPx, recycleSource = true)
                )
                ArtFetchResult.TransientError -> hadTransientError = true
                ArtFetchResult.NotFound -> Unit
            }

            // ── Isolated Track Priority 3: Standard cover.* in non-generic parent folder ──
            currentCoroutineContext().ensureActive()
            if (!resolvedPath.isNullOrBlank()) {
                findFolderCoverCached(resolvedPath)?.let { coverFile ->
                    when (val decoded = decodeFileDownsampled(coverFile, targetPx)) {
                        is ArtFetchResult.Found -> return@async decoded
                        ArtFetchResult.TransientError -> hadTransientError = true
                        ArtFetchResult.NotFound -> Unit
                    }
                }
            }
            return@async if (hadTransientError) ArtFetchResult.TransientError else ArtFetchResult.NotFound
        }

        // ── Priority 1: Folder Art ──
        currentCoroutineContext().ensureActive()
        if (!resolvedPath.isNullOrBlank()) {
            findFolderCoverCached(resolvedPath)?.let { coverFile ->
                when (val decoded = decodeFileDownsampled(coverFile, targetPx)) {
                    is ArtFetchResult.Found -> return@async decoded
                    ArtFetchResult.TransientError -> hadTransientError = true
                    ArtFetchResult.NotFound -> Unit
                }
            }
        }

        // ── Priority 2: System Thumbnail (ContentResolver.loadThumbnail on API 29+) ──
        currentCoroutineContext().ensureActive()
        var systemThumbFallback: Bitmap? = null
        when (val sysRes = fetchSystemThumbnail(request, resolvedSongUri, targetPx, songUriOnly = false)) {
            is ArtFetchResult.Found -> {
                val systemThumb = sysRes.bitmap
                if (bucket == ArtResolutionBucket.THUMBNAIL ||
                    max(systemThumb.width, systemThumb.height) >= minAcceptableSystemPx
                ) {
                    return@async ArtFetchResult.Found(scaleDownIfNeeded(systemThumb, targetPx, recycleSource = true))
                }
                // Many OEM MediaStore providers cap loadThumbnail at 256-384px; prefer crisp embedded
                // art for CARD (512px) and HIGH_RES (1024px) before falling back to this thumbnail.
                systemThumbFallback = systemThumb
            }
            ArtFetchResult.TransientError -> hadTransientError = true
            ArtFetchResult.NotFound -> Unit
        }

        // ── Priority 3: Embedded Picture (MediaMetadataRetriever + safe container fallback) ──
        currentCoroutineContext().ensureActive()
        val embeddedBytes = try {
            extractEmbeddedBytesSafely(resolvedSongUri, resolvedPath, request.albumId)
        } catch (_: OutOfMemoryError) {
            PDLog.w(PDLog.ART_CACHE, "ART_OOM_TRIM", "src=extract_album targetKb=${l1MaxSizeKb / 2}")
            l1Cache.trimToSize(l1MaxSizeKb / 2)
            hadTransientError = true
            null
        }
        if (embeddedBytes != null && embeddedBytes.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            when (val decoded = decodeByteArrayDownsampled(embeddedBytes, targetPx)) {
                is ArtFetchResult.Found -> {
                    if (systemThumbFallback != null && !systemThumbFallback.isRecycled) {
                        systemThumbFallback.recycle()
                    }
                    return@async decoded
                }
                ArtFetchResult.TransientError -> hadTransientError = true
                ArtFetchResult.NotFound -> Unit
            }
        }

        // Fall back to the smaller system thumbnail if embedded extraction yielded nothing
        if (systemThumbFallback != null) {
            return@async ArtFetchResult.Found(scaleDownIfNeeded(systemThumbFallback, targetPx, recycleSource = true))
        }
        if (hadTransientError) ArtFetchResult.TransientError else ArtFetchResult.NotFound
    }

    // ═══ WebDAV Artwork Fetcher (Single-Flight + Folder Cover Priority + Range Fallback) ═══
    private suspend fun fetchWebDavArtwork(
        request: AlbumArtRequest,
        songUri: Uri?,
        songPath: String?,
        targetPx: Int
    ): ArtFetchResult {
        val rawUri = songUri?.toString()?.takeIf { isWebDavPath(it) }
            ?: songPath?.takeIf { isWebDavPath(it) }
            ?: return ArtFetchResult.NotFound

        return when (val bytesRes = acquireOrFetchWebDavBytes(request, rawUri)) {
            is WebDavBytesResult.Found -> {
                currentCoroutineContext().ensureActive()
                when (val decoded = decodeByteArrayDownsampled(bytesRes.bytes, targetPx)) {
                    is ArtFetchResult.Found -> ArtFetchResult.Found(decoded.bitmap, sourceBytes = bytesRes.bytes)
                    ArtFetchResult.TransientError -> ArtFetchResult.TransientError
                    ArtFetchResult.NotFound -> ArtFetchResult.NotFound
                }
            }
            WebDavBytesResult.TransientError -> ArtFetchResult.TransientError
            WebDavBytesResult.NotFound -> ArtFetchResult.NotFound
        }
    }

    private suspend fun acquireOrFetchWebDavBytes(
        request: AlbumArtRequest,
        rawUri: String
    ): WebDavBytesResult {
        val inFlight = synchronized(webDavFetchLock) {
            val existing = inFlightWebDavBytes[request.albumKey]
            if (existing != null && !existing.deferred.isCancelled && !existing.deferred.isCompleted) {
                existing.waiters.incrementAndGet()
                existing
            } else {
                val deferred = webDavArtScope.async {
                    fetchWebDavArtworkBytes(rawUri, request.isTrackIsolated)
                }
                val created = InFlightWebDavBytes(deferred)
                inFlightWebDavBytes[request.albumKey] = created
                deferred.invokeOnCompletion {
                    synchronized(webDavFetchLock) {
                        if (inFlightWebDavBytes[request.albumKey] === created) {
                            inFlightWebDavBytes.remove(request.albumKey)
                        }
                    }
                }
                created
            }
        }
        return try {
            inFlight.deferred.await()
        } catch (ce: CancellationException) {
            synchronized(webDavFetchLock) {
                if (inFlight.waiters.decrementAndGet() <= 0) {
                    inFlight.deferred.cancel()
                    if (inFlightWebDavBytes[request.albumKey] === inFlight) {
                        inFlightWebDavBytes.remove(request.albumKey)
                    }
                }
            }
            throw ce
        }
    }

    private suspend fun fetchWebDavArtworkBytes(
        rawUri: String,
        isTrackIsolated: Boolean
    ): WebDavBytesResult {
        val (accountId, remotePath) = WebDavUrlUtils.parseWebDavInternalUri(rawUri)
            ?: return WebDavBytesResult.NotFound
        val creds = WebDavAccountRepository.getInstance(appContext).getCredentials(accountId)
            ?: return WebDavBytesResult.NotFound
        val (account, password) = creds
        val httpFactory = WebDavHttpClientFactory.getInstance()
        val client = httpFactory.getClient(account)
        val authHeader = httpFactory.buildBasicAuthHeader(account.username, password)
        val httpUrl = WebDavUrlUtils.buildHttpUrl(account, remotePath)
        if (httpUrl.isBlank()) return WebDavBytesResult.NotFound

        var hadTransient = false

        suspend fun tryFolderCover(): ByteArray? {
            currentCoroutineContext().ensureActive()
            val parentDir = WebDavUrlUtils.parentRemotePath(remotePath) ?: "/"
            val dirName = parentDir.trimEnd('/').substringAfterLast('/', "")
            if (parentDir == "/" || isGenericAlbumOrFolderName(dirName)) {
                return null
            }
            val cachedCoverPath = webDavClient.getCachedFolderCoverPath(account.id, parentDir)
            if (cachedCoverPath != null) {
                if (cachedCoverPath.isEmpty()) return null
                val bytes = webDavClient.fetchBytesBlocking(account, password, cachedCoverPath)
                if (bytes == null) hadTransient = true
                return bytes?.takeIf { it.isNotEmpty() }
            }
            val dirResult = webDavClient.listDirectory(
                account = account,
                password = password,
                remotePath = parentDir,
                forceRefresh = false
            )
            if (dirResult.isFailure) {
                hadTransient = true
                return null
            }
            val coverEntry = WebDavUrlUtils.selectBestCoverEntry(dirResult.getOrNull()?.first.orEmpty())
                ?: return null
            currentCoroutineContext().ensureActive()
            val bytes = webDavClient.fetchBytesBlocking(account, password, coverEntry.remotePath)
            if (bytes == null) hadTransient = true
            return bytes?.takeIf { it.isNotEmpty() }
        }

        suspend fun tryEmbedded(): ByteArray? {
            currentCoroutineContext().ensureActive()
            val job = currentCoroutineContext()[Job]
            val byteSource = HttpRangeByteSource(
                client = client,
                url = httpUrl,
                authHeader = authHeader,
                maxTotalFetchedBytes = WEBDAV_MAX_RANGE_BYTES,
                parentJob = job
            )
            val ext = extractExtensionLower(remotePath)
            val embeddedBytes = runCatching {
                AudioMetadataParser.extractEmbeddedPicture(byteSource, ext)
            }.getOrNull()
            if (embeddedBytes != null && embeddedBytes.isNotEmpty()) {
                return embeddedBytes
            }
            if (byteSource.hasNetworkError) {
                hadTransient = true
            }
            return null
        }

        val resolvedBytes = if (isTrackIsolated) {
            tryEmbedded() ?: tryFolderCover()
        } else {
            tryFolderCover() ?: tryEmbedded()
        }

        if (resolvedBytes != null) {
            return WebDavBytesResult.Found(resolvedBytes)
        }
        return if (hadTransient) WebDavBytesResult.TransientError else WebDavBytesResult.NotFound
    }

    private fun decodeFromHigherL2DiskCache(
        albumKey: String,
        targetBucket: ArtResolutionBucket
    ): Bitmap? {
        val candidates = ArtResolutionBucket.entries
            .filter { it.maxSizePx > targetBucket.maxSizePx }
            .sortedBy { it.maxSizePx }
        for (candidate in candidates) {
            val higher = decodeFromL2DiskCache(albumKey, candidate) ?: continue
            return scaleDownIfNeeded(higher, targetBucket.maxSizePx, recycleSource = true)
        }
        return null
    }

    private fun writeWebDavBucketFanOutToL2(
        albumKey: String,
        alreadyDecodedBucket: ArtResolutionBucket,
        sourceBytes: ByteArray
    ) {
        val needHiRes = alreadyDecodedBucket != ArtResolutionBucket.HIGH_RES &&
            alreadyDecodedBucket != ArtResolutionBucket.ULTRA_RES &&
            !diskCacheFile(albumKey, ArtResolutionBucket.HIGH_RES).let { it.exists() && it.length() > 0L }
        val needCard = alreadyDecodedBucket != ArtResolutionBucket.CARD &&
            !diskCacheFile(albumKey, ArtResolutionBucket.CARD).let { it.exists() && it.length() > 0L }
        val needThumb = alreadyDecodedBucket != ArtResolutionBucket.THUMBNAIL &&
            !diskCacheFile(albumKey, ArtResolutionBucket.THUMBNAIL).let { it.exists() && it.length() > 0L }
        if (!needHiRes && !needCard && !needThumb) return

        val masterTargetPx = when {
            needHiRes -> ArtResolutionBucket.HIGH_RES.maxSizePx
            needCard -> ArtResolutionBucket.CARD.maxSizePx
            else -> ArtResolutionBucket.THUMBNAIL.maxSizePx
        }
        val masterResult = decodeByteArrayDownsampled(sourceBytes, masterTargetPx)
        val masterBitmap = (masterResult as? ArtFetchResult.Found)?.bitmap ?: return
        var masterOwnedByL1 = false
        try {
            if (needHiRes) {
                writeToL2DiskCache(albumKey, ArtResolutionBucket.HIGH_RES, masterBitmap)
            }
            if (needCard) {
                val cardBitmap = scaleDownIfNeeded(masterBitmap, ArtResolutionBucket.CARD.maxSizePx, recycleSource = false)
                writeToL2DiskCache(albumKey, ArtResolutionBucket.CARD, cardBitmap)
                if (cardBitmap !== masterBitmap && !cardBitmap.isRecycled) {
                    cardBitmap.recycle()
                }
            }
            if (needThumb) {
                val thumbBitmap = scaleDownIfNeeded(masterBitmap, ArtResolutionBucket.THUMBNAIL.maxSizePx, recycleSource = false)
                if (thumbBitmap === masterBitmap) {
                    masterOwnedByL1 = true
                }
                if (getFromL1(albumKey, ArtResolutionBucket.THUMBNAIL) == null) {
                    putIntoL1(albumKey, ArtResolutionBucket.THUMBNAIL, thumbBitmap)
                }
                writeToL2DiskCache(albumKey, ArtResolutionBucket.THUMBNAIL, thumbBitmap)
            }
        } finally {
            if (!masterOwnedByL1 && !masterBitmap.isRecycled) {
                masterBitmap.recycle()
            }
        }
    }

    // ═══ Priority Source Helpers ═══

    private fun findFolderCoverCached(songPath: String): File? {
        val parentPath = File(songPath).parent ?: return null
        folderCoverCache[parentPath]?.let { cached ->
            val file = cached.orElse(null)
            if (file == null || (file.exists() && file.length() > 0L)) {
                return file
            }
            folderCoverCache.remove(parentPath)
        }
        val found = artExtractor.findFolderCoverFile(songPath)
        if (folderCoverCache.size >= MAX_FOLDER_CACHE_ENTRIES) {
            folderCoverCache.clear()
        }
        folderCoverCache[parentPath] = Optional.ofNullable(found)
        return found
    }

    private suspend fun fetchSystemThumbnail(
        request: AlbumArtRequest,
        resolvedSongUri: Uri?,
        targetPx: Int,
        songUriOnly: Boolean
    ): ArtFetchResult {
        val resolver = appContext.contentResolver
        val candidateUris = ArrayList<Uri>(3)
        if (!songUriOnly) {
            request.albumArtUri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }?.let { candidateUris.add(it) }
            if (request.albumId > 0L && (request.albumId and SYNTHETIC_ALBUM_ID_FLAG) == 0L) {
                val albumsTableUri = ContentUris.withAppendedId(
                    MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI,
                    request.albumId
                )
                if (albumsTableUri !in candidateUris) candidateUris.add(albumsTableUri)
            }
        }
        resolvedSongUri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }?.let {
            if (it !in candidateUris) candidateUris.add(it)
        }

        var hadTransientError = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val job = currentCoroutineContext()[Job]
            for (uri in candidateUris) {
                currentCoroutineContext().ensureActive()
                val signal = CancellationSignal()
                val cancelHandle = job?.invokeOnCompletion { signal.cancel() }
                try {
                    val bmp = resolver.loadThumbnail(uri, Size(targetPx, targetPx), signal)
                    if (!bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                        return ArtFetchResult.Found(ensureSoftwareRgb565IfOpaque(bmp))
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (oce: OperationCanceledException) {
                    currentCoroutineContext().ensureActive()
                    throw CancellationException("Thumbnail load cancelled", oce)
                } catch (_: OutOfMemoryError) {
                    PDLog.w(PDLog.ART_CACHE, "ART_OOM_TRIM", "src=sys_thumb targetKb=${l1MaxSizeKb / 2}")
                    l1Cache.trimToSize(l1MaxSizeKb / 2)
                    hadTransientError = true
                } catch (_: Throwable) {
                    // Missing thumbnail or unsupported provider; continue fallback chain
                } finally {
                    cancelHandle?.dispose()
                }
            }
        } else if (!songUriOnly) {
            // API 26-28 fallback: stream MediaStore albumart with two-pass inJustDecodeBounds (no unbounded readBytes)
            val albumUri = request.albumArtUri?.takeIf {
                it.scheme == ContentResolver.SCHEME_CONTENT && it.toString().contains("albumart")
            }
            if (albumUri != null) {
                return decodeStreamDownsampled(resolver, albumUri, targetPx)
            }
        }
        return if (hadTransientError) ArtFetchResult.TransientError else ArtFetchResult.NotFound
    }

    private suspend fun extractEmbeddedBytesSafely(
        songUri: Uri?,
        songPath: String?,
        albumId: Long
    ): ByteArray? {
        if (songUri != null || !songPath.isNullOrBlank()) {
            runCatching { artExtractor.extractEmbeddedBytes(songUri, songPath) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?.let { return it }
        }

        // Last-resort probe of representative tracks for an album when the initial track had no art
        if (albumId > 0L && (albumId and SYNTHETIC_ALBUM_ID_FLAG) == 0L) {
            val resolver = appContext.contentResolver
            val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA)
            val selection = "${MediaStore.Audio.Media.ALBUM_ID} = ? AND ${MediaStore.Audio.Media.IS_MUSIC} != 0"
            val selectionArgs = arrayOf(albumId.toString())
            val candidates = ArrayList<Pair<Long, String?>>(MAX_ALBUM_PROBE_TRACKS)
            runCatching {
                resolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    null
                )?.use { cursor ->
                    while (cursor.moveToNext() && candidates.size < MAX_ALBUM_PROBE_TRACKS) {
                        candidates.add(cursor.getLong(0) to cursor.getString(1))
                    }
                }
            }
            for ((candId, candPath) in candidates) {
                currentCoroutineContext().ensureActive()
                if (candPath == songPath) continue
                val candUri = if (candId > 0L) {
                    ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, candId)
                } else null
                runCatching { artExtractor.extractEmbeddedBytes(candUri, candPath) }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { return it }
            }
        }
        return null
    }

    // ═══ Smart Downsampling (inJustDecodeBounds + inSampleSize) ═══

    private fun decodeStreamDownsampled(resolver: ContentResolver, uri: Uri, maxSizePx: Int): ArtFetchResult {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            } ?: return ArtFetchResult.NotFound
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ArtFetchResult.NotFound

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxSizePx)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return ArtFetchResult.NotFound
            ArtFetchResult.Found(scaleDownIfNeeded(decoded, maxSizePx, recycleSource = true))
        } catch (_: OutOfMemoryError) {
            PDLog.w(PDLog.ART_CACHE, "ART_OOM_TRIM", "src=stream targetKb=${l1MaxSizeKb / 2}")
            l1Cache.trimToSize(l1MaxSizeKb / 2)
            ArtFetchResult.TransientError
        } catch (_: Throwable) {
            ArtFetchResult.NotFound
        }
    }

    private fun decodeFileDownsampled(file: File, maxSizePx: Int): ArtFetchResult {
        if (!file.exists() || !file.canRead() || file.length() <= 0L) return ArtFetchResult.NotFound
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ArtFetchResult.NotFound

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxSizePx)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return ArtFetchResult.NotFound
            ArtFetchResult.Found(scaleDownIfNeeded(decoded, maxSizePx, recycleSource = true))
        } catch (_: OutOfMemoryError) {
            PDLog.w(PDLog.ART_CACHE, "ART_OOM_TRIM", "src=file targetKb=${l1MaxSizeKb / 2}")
            l1Cache.trimToSize(l1MaxSizeKb / 2)
            ArtFetchResult.TransientError
        } catch (_: Throwable) {
            ArtFetchResult.NotFound
        }
    }

    private fun decodeByteArrayDownsampled(bytes: ByteArray, maxSizePx: Int): ArtFetchResult {
        if (bytes.isEmpty()) return ArtFetchResult.NotFound
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ArtFetchResult.NotFound

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxSizePx)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return ArtFetchResult.NotFound
            ArtFetchResult.Found(scaleDownIfNeeded(decoded, maxSizePx, recycleSource = true))
        } catch (_: OutOfMemoryError) {
            PDLog.w(PDLog.ART_CACHE, "ART_OOM_TRIM", "src=bytes len=${bytes.size} targetKb=${l1MaxSizeKb / 2}")
            l1Cache.trimToSize(l1MaxSizeKb / 2)
            ArtFetchResult.TransientError
        } catch (_: Throwable) {
            ArtFetchResult.NotFound
        }
    }

    private fun calculateInSampleSize(srcWidth: Int, srcHeight: Int, reqSizePx: Int): Int {
        var inSampleSize = 1
        val maxDim = max(srcWidth, srcHeight)
        if (maxDim > reqSizePx && reqSizePx > 0) {
            val halfMaxDim = maxDim / 2
            while ((halfMaxDim / inSampleSize) >= reqSizePx) {
                inSampleSize *= 2
            }
            while ((maxDim / inSampleSize) > reqSizePx * 2) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private fun scaleDownIfNeeded(
        source: Bitmap,
        maxSizePx: Int,
        recycleSource: Boolean
    ): Bitmap {
        val maxDim = max(source.width, source.height)
        if (maxDim <= maxSizePx || maxDim <= 0) return source
        val ratio = maxSizePx.toFloat() / maxDim.toFloat()
        val dstW = (source.width * ratio).roundToInt().coerceAtLeast(1)
        val dstH = (source.height * ratio).roundToInt().coerceAtLeast(1)
        return try {
            val scaled = Bitmap.createScaledBitmap(source, dstW, dstH, true)
            if (recycleSource && scaled !== source) {
                source.recycle()
            }
            scaled
        } catch (_: OutOfMemoryError) {
            source
        }
    }

    private fun ensureSoftwareRgb565IfOpaque(bitmap: Bitmap): Bitmap {
        val isHardware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE
        val isOpaqueSoftwareArgb8888 = bitmap.config == Bitmap.Config.ARGB_8888 && !bitmap.hasAlpha()
        if (isHardware || isOpaqueSoftwareArgb8888) {
            val targetConfig = if (bitmap.hasAlpha()) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
            val copy = runCatching { bitmap.copy(targetConfig, false) }.getOrNull()
            if (copy != null) {
                bitmap.recycle()
                return copy
            }
            return bitmap
        }
        return bitmap
    }

    // ═══ L1 & L2 WebP Disk Cache Helpers ═══

    private fun putIntoL1(albumKey: String, bucket: ArtResolutionBucket, bitmap: Bitmap): CachedArtEntry {
        val sizeKb = (bitmap.allocationByteCount / BYTES_PER_KB).coerceAtLeast(1)
        val entry = CachedArtEntry(
            bitmap = bitmap,
            imageBitmap = bitmap.asImageBitmap(),
            sizeKb = sizeKb
        )
        l1Cache.put(compositeKey(albumKey, bucket), entry)
        if (albumKey == pinnedAlbumKey) {
            synchronized(pinnedLock) {
                if (albumKey == pinnedAlbumKey) {
                    pinnedEntries[bucket] = entry
                }
            }
        }
        return entry
    }

    private fun diskCacheFile(albumKey: String, bucket: ArtResolutionBucket): File {
        return File(diskCacheDir, "${albumKey}_${bucket.diskTag}.webp")
    }

    private fun decodeFromL2DiskCache(albumKey: String, bucket: ArtResolutionBucket): Bitmap? {
        val file = diskCacheFile(albumKey, bucket)
        if (!file.exists() || file.length() <= 0L) return null
        return try {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, opts)
            if (bitmap != null && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
                val now = System.currentTimeMillis()
                if (now - file.lastModified() > L2_ATIME_TOUCH_INTERVAL_MS) {
                    runCatching { file.setLastModified(now) }
                }
                scaleDownIfNeeded(bitmap, bucket.maxSizePx, recycleSource = true)
            } else {
                // Evict corrupt partial cache entry
                runCatching { file.delete() }
                null
            }
        } catch (_: OutOfMemoryError) {
            PDLog.w(PDLog.ART_CACHE, "ART_OOM_TRIM", "src=l2_disk bucket=${bucket.diskTag} targetKb=${l1MaxSizeKb / 2}")
            l1Cache.trimToSize(l1MaxSizeKb / 2)
            null
        } catch (_: Throwable) {
            runCatching { file.delete() }
            null
        }
    }

    private fun writeToL2DiskCache(albumKey: String, bucket: ArtResolutionBucket, bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        var tmpFile: File? = null
        try {
            if (!diskCacheDir.exists()) {
                diskCacheDir.mkdirs()
            }
            val targetFile = diskCacheFile(albumKey, bucket)
            tmpFile = File(diskCacheDir, "${targetFile.name}.${Process.myTid()}.${System.nanoTime()}.tmp")
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            val compressed = FileOutputStream(tmpFile).use { out ->
                bitmap.compress(format, L2_WEBP_QUALITY, out)
            }
            if (compressed && tmpFile.length() > 0L) {
                // Atomic POSIX rename within the same directory (never delete targetFile beforehand)
                if (!tmpFile.renameTo(targetFile)) {
                    runCatching { tmpFile.delete() }
                }
            } else {
                runCatching { tmpFile.delete() }
            }

            if (diskWriteCounter.incrementAndGet() % L2_PRUNE_WRITE_INTERVAL == 0) {
                pruneL2DiskCacheIfNeeded()
            }
        } catch (_: Throwable) {
            // Disk cache write is best-effort; never fail UI artwork rendering on low storage
        } finally {
            if (tmpFile != null && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun pruneL2DiskCacheIfNeeded() {
        if (!isPruningL2.compareAndSet(false, true)) return
        try {
            runCatching {
                val nowMs = System.currentTimeMillis()
                val staleTmpCutoffMs = nowMs - 60_000L
                val allFiles = diskCacheDir.listFiles()?.filter { it.isFile } ?: return
                val cacheFiles = ArrayList<File>(allFiles.size)
                for (f in allFiles) {
                    if (f.name.endsWith(".tmp")) {
                        if (f.lastModified() < staleTmpCutoffMs) {
                            runCatching { f.delete() }
                        }
                        continue
                    }
                    cacheFiles.add(f)
                }
                var totalBytes = 0L
                for (f in cacheFiles) totalBytes += f.length()
                if (totalBytes <= L2_DISK_CACHE_MAX_BYTES) return

                val sortedByOldest = cacheFiles.sortedBy { it.lastModified() }
                for (f in sortedByOldest) {
                    if (totalBytes <= L2_DISK_CACHE_PRUNE_TARGET_BYTES) break
                    val len = f.length()
                    if (f.delete()) {
                        totalBytes -= len
                    }
                }
            }
        } finally {
            isPruningL2.set(false)
        }
    }

    // ═══ Request Enrichment & Resolution Helpers ═══

    private fun enrichRequest(request: AlbumArtRequest): AlbumArtRequest {
        val hint = albumSourceIndex[request.albumKey] ?: return request
        if (!request.songPath.isNullOrBlank() &&
            request.songContentUri != null &&
            (request.isTrackIsolated || request.albumArtUri != null)
        ) {
            return request
        }
        return request.copy(
            albumId = if (request.isTrackIsolated) 0L else if (request.albumId > 0L) request.albumId else hint.albumId,
            albumArtUri = if (request.isTrackIsolated) null else (request.albumArtUri ?: hint.albumArtUri),
            songContentUri = request.songContentUri ?: hint.sampleSongUri,
            songPath = request.songPath?.takeIf { it.isNotBlank() } ?: hint.sampleSongPath
        )
    }

    private fun resolveSongPath(request: AlbumArtRequest): String? {
        if (!request.songPath.isNullOrBlank()) return request.songPath
        albumSourceIndex[request.albumKey]?.sampleSongPath?.takeIf { it.isNotBlank() }?.let { return it }
        val songUri = request.songContentUri ?: return null
        if (songUri.scheme == ContentResolver.SCHEME_FILE) return songUri.path
        return querySongPathFromMediaStore(songUri)
    }

    private fun resolveSongUri(request: AlbumArtRequest): Uri? {
        if (request.songContentUri != null && request.songContentUri != Uri.EMPTY) {
            return request.songContentUri
        }
        return albumSourceIndex[request.albumKey]?.sampleSongUri
    }

    private fun buildRequestFromUri(
        uri: Uri,
        albumIdHint: Long,
        albumNameHint: String,
        albumArtistHint: String,
        songPathHint: String?
    ): AlbumArtRequest {
        val cleanUri = if (!uri.query.isNullOrEmpty()) uri.buildUpon().clearQuery().build() else uri
        val uriStr = cleanUri.toString()
        if (isWebDavUri(cleanUri)) {
            webDavRequestIndex[uriStr]?.let { return it }
            val standaloneWebDav = isStandaloneTrackAlbum(albumNameHint, uriStr)
            val webDavKey = if (standaloneWebDav) {
                computeTrackArtKey(0L, uriStr, uriStr)
            } else {
                computeAlbumArtKey(0L, albumNameHint, albumArtistHint, uriStr)
            }
            return enrichRequest(
                AlbumArtRequest(
                    albumKey = webDavKey,
                    albumId = 0L,
                    albumName = albumNameHint,
                    albumArtist = albumArtistHint,
                    songContentUri = cleanUri,
                    albumArtUri = null,
                    songPath = uriStr,
                    isTrackIsolated = standaloneWebDav
                )
            )
        }
        val isSongMediaUri = uriStr.contains("/audio/media/") || cleanUri.scheme == ContentResolver.SCHEME_FILE
        val resolvedHintPath = songPathHint ?: if (cleanUri.scheme == ContentResolver.SCHEME_FILE) cleanUri.path else null

        // Isolate tracks with empty/generic album metadata so notifications/Coil never bleed
        // MediaStore's folder-level albumart across unrelated singles.
        if (isSongMediaUri && albumNameHint.isNotBlank() && isStandaloneTrackAlbum(albumNameHint, resolvedHintPath)) {
            val parsedSongId = if (uriStr.contains("/audio/media/")) {
                runCatching { ContentUris.parseId(cleanUri) }.getOrDefault(0L)
            } else 0L
            val trackKey = computeTrackArtKey(parsedSongId, resolvedHintPath, uriStr)
            return enrichRequest(
                AlbumArtRequest(
                    albumKey = trackKey,
                    albumId = 0L,
                    albumName = albumNameHint,
                    albumArtist = albumArtistHint,
                    songContentUri = cleanUri,
                    albumArtUri = null,
                    songPath = resolvedHintPath,
                    isTrackIsolated = true
                )
            )
        }

        if (albumIdHint > 0L) {
            val isSynthetic = (albumIdHint and SYNTHETIC_ALBUM_ID_FLAG) != 0L
            val key = computeAlbumArtKey(albumIdHint, albumNameHint, albumArtistHint, uriStr)
            val resolvedAlbumArtUri = when {
                uriStr.contains("albumart") -> cleanUri
                !isSynthetic -> ContentUris.withAppendedId(ALBUM_ART_CONTENT_URI, albumIdHint)
                else -> null
            }
            return enrichRequest(
                AlbumArtRequest(
                    albumKey = key,
                    albumId = albumIdHint,
                    albumName = albumNameHint,
                    albumArtist = albumArtistHint,
                    songContentUri = if (isSongMediaUri) cleanUri else null,
                    albumArtUri = resolvedAlbumArtUri,
                    songPath = resolvedHintPath
                )
            )
        }

        if (uriStr.contains("albumart")) {
            val parsedAlbumId = runCatching { ContentUris.parseId(cleanUri) }.getOrDefault(0L)
            val key = computeAlbumArtKey(parsedAlbumId, albumNameHint, albumArtistHint, uriStr)
            return enrichRequest(
                AlbumArtRequest(
                    albumKey = key,
                    albumId = parsedAlbumId,
                    albumName = albumNameHint,
                    albumArtist = albumArtistHint,
                    albumArtUri = cleanUri,
                    songPath = resolvedHintPath
                )
            )
        }

        // Resolve MediaStore song URI -> albumId for strict album-level deduplication (unless standalone)
        if (cleanUri.scheme == ContentResolver.SCHEME_CONTENT && uriStr.contains("/audio/media/")) {
            val meta = querySongMetaFromMediaStore(cleanUri)
            if (meta != null) {
                val effectivePath = resolvedHintPath ?: meta.path
                val effectiveAlbum = albumNameHint.ifBlank { meta.albumName.orEmpty() }
                if (isStandaloneTrackAlbum(effectiveAlbum, effectivePath)) {
                    val parsedSongId = runCatching { ContentUris.parseId(cleanUri) }.getOrDefault(0L)
                    val trackKey = computeTrackArtKey(parsedSongId, effectivePath, uriStr)
                    return enrichRequest(
                        AlbumArtRequest(
                            albumKey = trackKey,
                            albumId = 0L,
                            albumName = effectiveAlbum,
                            albumArtist = albumArtistHint.ifBlank { meta.artist.orEmpty() },
                            songContentUri = cleanUri,
                            albumArtUri = null,
                            songPath = effectivePath,
                            isTrackIsolated = true
                        )
                    )
                }
                val key = computeAlbumArtKey(meta.albumId, effectiveAlbum, meta.artist, uriStr)
                val albumArtUri = if (meta.albumId > 0L) {
                    ContentUris.withAppendedId(ALBUM_ART_CONTENT_URI, meta.albumId)
                } else null
                return enrichRequest(
                    AlbumArtRequest(
                        albumKey = key,
                        albumId = meta.albumId,
                        albumName = effectiveAlbum,
                        albumArtist = albumArtistHint.ifBlank { meta.artist.orEmpty() },
                        songContentUri = cleanUri,
                        albumArtUri = albumArtUri,
                        songPath = effectivePath
                    )
                )
            }
        }

        val standaloneFallback = isSongMediaUri && isStandaloneTrackAlbum(albumNameHint, resolvedHintPath)
        val key = if (standaloneFallback) {
            computeTrackArtKey(0L, resolvedHintPath, uriStr)
        } else {
            computeAlbumArtKey(0L, albumNameHint, albumArtistHint, uriStr)
        }
        return AlbumArtRequest(
            albumKey = key,
            albumId = 0L,
            albumName = albumNameHint,
            albumArtist = albumArtistHint,
            songContentUri = cleanUri,
            albumArtUri = if (standaloneFallback) null else cleanUri,
            songPath = resolvedHintPath,
            isTrackIsolated = standaloneFallback
        )
    }

    private data class QueriedSongMeta(
        val albumId: Long,
        val albumName: String?,
        val artist: String?,
        val path: String?
    )

    private fun querySongMetaFromMediaStore(songUri: Uri): QueriedSongMeta? {
        val projection = arrayOf(
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DATA
        )
        return runCatching {
            appContext.contentResolver.query(songUri, projection, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    QueriedSongMeta(
                        albumId = c.getLong(0),
                        albumName = c.getString(1),
                        artist = c.getString(2),
                        path = c.getString(3)
                    )
                } else null
            }
        }.getOrNull()
    }

    private fun querySongPathFromMediaStore(songUri: Uri): String? {
        if (songUri.scheme != ContentResolver.SCHEME_CONTENT ||
            !songUri.toString().contains("/audio/media/")
        ) {
            return null
        }
        return runCatching {
            appContext.contentResolver.query(
                songUri,
                arrayOf(MediaStore.Audio.Media.DATA),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun computeL1CacheSizeKb(): Int {
        val maxHeapKb = (Runtime.getRuntime().maxMemory() / BYTES_PER_KB).toInt()
        val targetKb = (maxHeapKb * L1_HEAP_FRACTION).toInt()
        return min(L1_MAX_CACHE_KB, max(L1_MIN_CACHE_KB, targetKb))
    }

    private fun compositeKey(albumKey: String, bucket: ArtResolutionBucket): String {
        return "${albumKey}_${bucket.name}"
    }

    private fun bumpCacheVersion() {
        _cacheVersion.value = versionCounter.incrementAndGet()
    }
}

// ═══ Key Normalization Utilities ═══

private fun normalizeMetadataToken(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    return raw.trim().lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, " ")
}

private val SHA256_THREAD_LOCAL = object : ThreadLocal<MessageDigest>() {
    override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-256")
}

private fun stableShortSha256(input: String): String {
    val md = SHA256_THREAD_LOCAL.get() ?: MessageDigest.getInstance("SHA-256")
    md.reset()
    val digest = md.digest(input.toByteArray(Charsets.UTF_8))
    val chars = CharArray(HASH_HEX_LENGTH)
    val hex = "0123456789abcdef"
    for (i in 0 until HASH_HEX_LENGTH / 2) {
        val b = digest[i].toInt() and 0xFF
        chars[i * 2] = hex[b ushr 4]
        chars[i * 2 + 1] = hex[b and 0x0F]
    }
    return String(chars)
}
