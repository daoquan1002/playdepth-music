/** AlbumArtManager — Unified album artwork pipeline with single-flight deduplication and L1/L2 caching. */
package com.quandot.musicplayer.core.artwork

import android.content.ComponentCallbacks2
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.DeadObjectException
import android.os.Looper
import android.os.OperationCanceledException
import android.os.Process
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.media3.common.Player
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.database.scanner.AudioMetadataParser
import com.quandot.musicplayer.core.database.scanner.extractExtensionLower
import com.quandot.musicplayer.core.network.webdav.HttpRangeByteSource
import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository
import com.quandot.musicplayer.core.network.webdav.WebDavClient
import com.quandot.musicplayer.core.network.webdav.WebDavHttpClientFactory
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.core.model.isWebDavUri

// ═══ Constants ═══
private const val DISK_CACHE_DIR_NAME = "album_art_cache"
private const val ALBUM_ART_BASE_URI = "content://media/external/audio/albumart"
private const val SYNTHETIC_ALBUM_ID_FLAG = 0x40000000_00000000L
private const val L1_HEAP_FRACTION = 0.13
internal const val L1_MIN_CACHE_KB = 8 * 1024
private const val L1_MAX_CACHE_KB = 64 * 1024
private const val L1_THUMB_SHARE_PERCENT = 30
private const val L1_CARD_SHARE_PERCENT = 40
private const val L1_HIRES_MIN_KB = 1024
private const val L1_UI_HIDDEN_THUMB_NUM = 1
private const val L1_UI_HIDDEN_THUMB_DEN = 2
private const val L1_UI_HIDDEN_CARD_NUM = 1
private const val L1_UI_HIDDEN_CARD_DEN = 4
private const val QUEUE_THUMB_PRELOAD_AHEAD = 18
private const val QUEUE_THUMB_PRELOAD_BEHIND = 6
private const val DEFAULT_MAX_REMOTE_PRELOADS = 4
private const val L2_DISK_CACHE_MAX_BYTES = 96L * 1024L * 1024L
private const val L2_DISK_CACHE_PRUNE_TARGET_BYTES = 76L * 1024L * 1024L
private const val L2_WEBP_QUALITY = 86
private const val L2_WRITE_BUFFER_BYTES = 16 * 1024
private const val L2_ATIME_TOUCH_INTERVAL_MS = 60L * 60L * 1000L
private const val L2_PRUNE_WRITE_INTERVAL = 128
private const val L2_STALE_TMP_MS = 60_000L
private const val PRIORITY_DECODE_CONCURRENCY = 2
private const val WEBDAV_ART_DECODE_CONCURRENCY = 6
private const val WEBDAV_BG_ART_CONCURRENCY = 4
private const val LARGE_EMBEDDED_ART_THRESHOLD_BYTES = 4 * 1024 * 1024
private const val LARGE_EMBEDDED_ART_DECODE_CONCURRENCY = 2
private const val WEBDAV_MAX_RANGE_BYTES = 4L * 1024L * 1024L
private const val MIN_SYSTEM_THUMB_RATIO = 0.75f
private const val MAX_NEGATIVE_CACHE_ENTRIES = 4096
private const val MAX_FOLDER_CACHE_ENTRIES = 1024
private const val MAX_KEY_EPOCH_ENTRIES = 2048
private const val FOLDER_CACHE_TTL_NS = 30_000_000_000L
private const val MAX_ALBUM_PROBE_TRACKS = 3
private const val BYTES_PER_KB = 1024
private const val HASH_HEX_LENGTH = 16

private val IO_DECODE_CONCURRENCY: Int =
    Runtime.getRuntime().availableProcessors().coerceIn(4, 6)

private val WHITESPACE_REGEX = Regex("\\s+")
private val ALBUM_ART_CONTENT_URI: Uri by lazy { ALBUM_ART_BASE_URI.toUri() }

private val GENERIC_ALBUM_OR_FOLDER_NAMES = setOf(
    "download", "downloads", "music", "audio", "songs", "song",
    "recordings", "recording", "podcasts", "ringtones", "notifications",
    "alarms", "documents", "dcim", "pictures", "movies", "media",
    "bluetooth", "telegram", "whatsapp", "whatsapp audio", "zalo",
    "0", "sdcard", "internal storage", "external", "root",
    "<unknown>", "unknown", "unknown album", "album không tên", "album không xác định",
)

private val SHA256_THREAD_LOCAL = object : ThreadLocal<MessageDigest>() {
    override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-256")
}

// ═══ Types & Contracts ═══

/**
 * Multi-tier resolution buckets matching UI display densities:
 * - [THUMBNAIL] (224px) for compact 44-52dp rows, queue rows, and MiniPlayer.
 * - [CARD] (512px) for 110-185dp cards (Albums Grid, Songs Grid, Home Carousel, Detail Headers).
 * - [HIGH_RES] (1024px) legacy compatibility tier retained for existing contracts.
 * - [ULTRA_RES] (1080px) unified tier for all Now Playing artwork (Modern & Classic) and high-res notifications.
 */
enum class ArtResolutionBucket(
    val maxSizePx: Int,
    val diskTag: String,
) {
    THUMBNAIL(maxSizePx = 224, diskTag = "thumb"),
    CARD(maxSizePx = 512, diskTag = "card"),
    HIGH_RES(maxSizePx = 1024, diskTag = "hires"),
    ULTRA_RES(maxSizePx = 1080, diskTag = "ultra"),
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
    val isTrackIsolated: Boolean = false,
)

/**
 * Memory-resident entry pairing the underlying Android [Bitmap] with its lightweight Compose
 * [ImageBitmap] wrapper so Frame 0 rendering allocates zero extra pixel buffers.
 */
data class CachedArtEntry(
    val bitmap: Bitmap,
    val imageBitmap: ImageBitmap,
    val sizeKb: Int,
)

internal enum class TrimAction {
    NONE,
    TRIM_HALF,
    TRIM_UI_HIDDEN,
    EVICT_ALL,
}

internal data class PartitionedL1Sizes(
    val thumbKb: Int,
    val cardKb: Int,
    val hiResKb: Int,
)

internal data class PartitionedUiHiddenTargets(
    val thumbKb: Int,
    val cardKb: Int,
    val hiResKb: Int,
)

private data class AlbumSourceHint(
    val albumId: Long,
    val albumArtUri: Uri?,
    val sampleSongUri: Uri?,
    val sampleSongPath: String?,
)

private class FolderCoverCacheEntry(
    val file: File?,
    val cachedAtNs: Long,
)

private sealed interface ArtFetchResult {
    class Found(
        val bitmap: Bitmap,
        val sourceBytes: ByteArray? = null,
    ) : ArtFetchResult

    data object NotFound : ArtFetchResult
    data object TransientError : ArtFetchResult
}

private sealed interface WebDavBytesResult {
    class Found(val bytes: ByteArray) : WebDavBytesResult
    data object NotFound : WebDavBytesResult
    data object TransientError : WebDavBytesResult
}

// ═══ Single-Flight & Invalidation Primitives ═══

/**
 * Deduplicates concurrent suspend operations per key with ref-counted cancellation that
 * distinguishes caller cancellation from external invalidation.
 */
internal class SingleFlightPool<K : Any, V> {
    private class Entry<V>(
        val deferred: Deferred<V>,
        val waiters: AtomicInteger = AtomicInteger(1),
    )

    private val lock = Any()
    private val entries = HashMap<K, Entry<V>>()

    suspend fun awaitOrCreate(
        key: K,
        scope: CoroutineScope,
        onExternalCancel: V,
        block: suspend () -> V,
    ): V {
        val entry = synchronized(lock) {
            val existing = entries[key]
            if (existing != null && !existing.deferred.isCancelled && !existing.deferred.isCompleted) {
                existing.waiters.incrementAndGet()
                existing
            } else {
                val deferred = scope.async(start = CoroutineStart.LAZY) { block() }
                val created = Entry(deferred)
                entries[key] = created
                deferred.invokeOnCompletion {
                    synchronized(lock) {
                        if (entries[key] === created) entries.remove(key)
                    }
                }
                created
            }
        }

        entry.deferred.start()
        return try {
            entry.deferred.await()
        } catch (ce: CancellationException) {
            if (!currentCoroutineContext().isActive) {
                val shouldCancel = synchronized(lock) {
                    if (entry.waiters.decrementAndGet() <= 0) {
                        if (entries[key] === entry) entries.remove(key)
                        true
                    } else {
                        false
                    }
                }
                if (shouldCancel) entry.deferred.cancel()
                throw ce
            }
            onExternalCancel
        }
    }

    fun cancel(key: K) {
        val removed = synchronized(lock) { entries.remove(key) }
        removed?.deferred?.cancel()
    }

    fun cancelAll() {
        val snapshot = synchronized(lock) {
            val values = entries.values.toList()
            entries.clear()
            values
        }
        for (entry in snapshot) entry.deferred.cancel()
    }
}

/**
 * Tracks monotonic global and per-key invalidation epochs so stale in-flight decodes and queued
 * L2 disk writes cannot resurrect invalidated artwork.
 */
internal class InvalidationTracker {
    private val lock = Any()
    private var nextEpoch: Long = 0L
    private var globalEpoch: Long = 0L
    private val keyEpochs = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > MAX_KEY_EPOCH_ENTRIES
    }

    fun captureToken(albumKey: String): Long = synchronized(lock) {
        maxOf(globalEpoch, keyEpochs[albumKey] ?: 0L)
    }

    fun isValid(albumKey: String, capturedToken: Long): Boolean = synchronized(lock) {
        capturedToken >= globalEpoch && capturedToken >= (keyEpochs[albumKey] ?: 0L)
    }

    fun invalidateKeys(albumKeys: Collection<String>) {
        synchronized(lock) {
            val epoch = ++nextEpoch
            for (key in albumKeys) {
                keyEpochs[key] = epoch
            }
        }
    }

    fun invalidateAll() {
        synchronized(lock) {
            globalEpoch = ++nextEpoch
            keyEpochs.clear()
        }
    }
}

// ═══ Album Key Normalization & Pure Helpers ═══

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

/** Resolves a stable per-track key for standalone tracks whose album tag is blank/generic. */
fun computeTrackArtKey(
    songId: Long,
    songPath: String? = null,
    contentUriStr: String? = null,
): String {
    if (songId != 0L) return "trk_$songId"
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
    contentUriStr: String? = null,
): String {
    if (isStandaloneTrackAlbum(albumName, songPath)) {
        return computeTrackArtKey(songId = songId, songPath = songPath, contentUriStr = contentUriStr)
    }
    return computeAlbumArtKey(
        albumId = albumId,
        albumName = albumName,
        albumArtist = albumArtist,
        fallbackUriOrPath = songPath?.takeIf { it.isNotBlank() } ?: contentUriStr,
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
    fallbackUriOrPath: String? = null,
): String {
    if (albumId > 0L) return "alb_$albumId"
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
    val validUri = contentUri.takeIf { it != Uri.EMPTY }
    val validPath = path.takeIf { it.isNotBlank() }
    if (isStandaloneTrackAlbum(album, path)) {
        return AlbumArtRequest(
            albumKey = computeTrackArtKey(
                songId = id,
                songPath = path,
                contentUriStr = validUri?.toString(),
            ),
            albumId = 0L,
            albumName = album,
            albumArtist = effectiveArtist,
            songContentUri = validUri,
            albumArtUri = null,
            songPath = validPath,
            isTrackIsolated = true,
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
        fallbackUriOrPath = path.ifBlank { contentUri.toString() },
    )
    return AlbumArtRequest(
        albumKey = key,
        albumId = albumId,
        albumName = album,
        albumArtist = effectiveArtist,
        songContentUri = validUri,
        albumArtUri = mediaStoreAlbumArtUri,
        songPath = validPath,
        isTrackIsolated = false,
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
        fallbackUriOrPath = sampleSongPath.ifBlank { sampleSongUri?.toString() },
    )
    return AlbumArtRequest(
        albumKey = key,
        albumId = if (genericAlbum) 0L else id,
        albumName = title,
        albumArtist = artist,
        songContentUri = sampleSongUri?.takeIf { it != Uri.EMPTY },
        albumArtUri = mediaStoreAlbumArtUri,
        songPath = sampleSongPath.takeIf { it.isNotBlank() },
        isTrackIsolated = genericAlbum,
    )
}

internal fun computeUiHiddenL1TargetKb(l1MaxSizeKb: Int): Int {
    if (l1MaxSizeKb <= 0) return 0
    return (l1MaxSizeKb / 4).coerceAtLeast(L1_MIN_CACHE_KB).coerceAtMost(l1MaxSizeKb)
}

internal fun computePartitionedL1SizesKb(totalL1Kb: Int): PartitionedL1Sizes {
    val safeTotal = totalL1Kb.coerceAtLeast(L1_MIN_CACHE_KB)
    val thumbKb = (safeTotal * L1_THUMB_SHARE_PERCENT) / 100
    val cardKb = (safeTotal * L1_CARD_SHARE_PERCENT) / 100
    val hiResKb = (safeTotal - thumbKb - cardKb).coerceAtLeast(L1_HIRES_MIN_KB)
    return PartitionedL1Sizes(
        thumbKb = thumbKb,
        cardKb = cardKb,
        hiResKb = hiResKb,
    )
}

internal fun computeUiHiddenPartitionTargetsKb(sizes: PartitionedL1Sizes): PartitionedUiHiddenTargets =
    PartitionedUiHiddenTargets(
        thumbKb = ((sizes.thumbKb * L1_UI_HIDDEN_THUMB_NUM) / L1_UI_HIDDEN_THUMB_DEN).coerceAtLeast(0),
        cardKb = ((sizes.cardKb * L1_UI_HIDDEN_CARD_NUM) / L1_UI_HIDDEN_CARD_DEN).coerceAtLeast(0),
        hiResKb = 0,
    )

@Suppress("DEPRECATION")
internal fun resolveTrimAction(level: Int): TrimAction = when {
    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> TrimAction.EVICT_ALL
    level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> TrimAction.TRIM_UI_HIDDEN
    level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> TrimAction.TRIM_HALF
    else -> TrimAction.NONE
}

internal fun calculateInSampleSize(srcWidth: Int, srcHeight: Int, reqSizePx: Int): Int {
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

internal fun safeDiskKey(albumKey: String): String {
    if (albumKey.isNotEmpty() && albumKey.length <= 96 && albumKey.all(::isSafeDiskChar)) {
        return albumKey
    }
    return "k_${stableShortSha256(albumKey)}"
}

private fun isSafeDiskChar(c: Char): Boolean =
    (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '_' || c == '-'

private fun normalizeMetadataToken(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    return raw.trim().lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, " ")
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

// ═══ Album Art Manager ═══

class AlbumArtManager private constructor(private val appContext: Context) {
    companion object {
        @Volatile
        private var instance: AlbumArtManager? = null

        fun init(context: Context): AlbumArtManager = getInstance(context)

        fun getInstance(context: Context): AlbumArtManager =
            instance ?: synchronized(this) {
                instance ?: AlbumArtManager(context.applicationContext).also { instance = it }
            }
    }

    // ═══ Internal State & Lazy Dispatchers ═══
    private val artExtractor: AlbumArtCache by lazy { AlbumArtCache(appContext) }
    private val diskCacheDir = File(appContext.cacheDir, DISK_CACHE_DIR_NAME)

    private val managerExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        PDLog.e(PDLog.ART_CACHE, "ART_MGR_COROUTINE_ERR", "err=${throwable.message}", throwable)
    }

    private val ioDecodeDispatcher by lazy {
        AppDispatchers.newBackgroundDispatcher(
            threads = IO_DECODE_CONCURRENCY,
            namePrefix = "PD-ArtDecode",
            priority = Process.THREAD_PRIORITY_BACKGROUND,
        )
    }

    private val priorityDecodeDispatcher by lazy {
        AppDispatchers.newBackgroundDispatcher(
            threads = PRIORITY_DECODE_CONCURRENCY,
            namePrefix = "PD-ArtPrio",
            priority = Process.THREAD_PRIORITY_BACKGROUND,
        )
    }

    private val webDavArtDispatcher by lazy {
        AppDispatchers.newBackgroundDispatcher(
            threads = WEBDAV_ART_DECODE_CONCURRENCY,
            namePrefix = "PD-WebDavArt",
            priority = Process.THREAD_PRIORITY_BACKGROUND,
        )
    }

    private val l2WriteDispatcher by lazy {
        AppDispatchers.newBackgroundDispatcher(
            threads = 1,
            namePrefix = "PD-ArtDisk",
            priority = Process.THREAD_PRIORITY_LOWEST,
        )
    }

    private val managerScope by lazy {
        CoroutineScope(SupervisorJob() + ioDecodeDispatcher + managerExceptionHandler)
    }

    private val webDavArtScope by lazy {
        CoroutineScope(SupervisorJob() + webDavArtDispatcher + managerExceptionHandler)
    }

    private val l2WriteScope by lazy {
        CoroutineScope(SupervisorJob() + l2WriteDispatcher + managerExceptionHandler)
    }

    private val webDavBgSemaphore = Semaphore(WEBDAV_BG_ART_CONCURRENCY)
    private val largeEmbeddedDecodeSemaphore = java.util.concurrent.Semaphore(LARGE_EMBEDDED_ART_DECODE_CONCURRENCY, true)
    private val webDavClient: WebDavClient get() = WebDavClient.shared

    private val l1MaxSizeKb: Int = computeL1CacheSizeKb()
    private val l1PartitionSizes: PartitionedL1Sizes = computePartitionedL1SizesKb(l1MaxSizeKb)
    private val thumbL1Cache = createBucketLruCache(l1PartitionSizes.thumbKb)
    private val cardL1Cache = createBucketLruCache(l1PartitionSizes.cardKb)
    private val hiResL1Cache = createBucketLruCache(l1PartitionSizes.hiResKb)

    private val negativeCacheLock = Any()
    private val negativeCache = object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > MAX_NEGATIVE_CACHE_ENTRIES
    }

    private val folderCoverCacheLock = Any()
    private val folderCoverCache = object : LinkedHashMap<String, FolderCoverCacheEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FolderCoverCacheEntry>?): Boolean =
            size > MAX_FOLDER_CACHE_ENTRIES
    }
    private val folderCoverScanLocks = Array(16) { Any() }

    private val inFlightDecodes = SingleFlightPool<String, CachedArtEntry?>()
    private val inFlightWebDavBytes = SingleFlightPool<String, WebDavBytesResult>()
    private val inFlightLocalBytes = SingleFlightPool<String, AlbumArtCache.EmbeddedArtResult>()
    private val invalidationTracker = InvalidationTracker()

    private val pinnedLock = Any()
    @Volatile
    private var pinnedAlbumKey: String? = null
    private val pinnedEntries = ConcurrentHashMap<ArtResolutionBucket, CachedArtEntry>()

    @Volatile
    private var albumSourceIndex: Map<String, AlbumSourceHint> = emptyMap()

    private val l2DiskLock = Any()
    private val diskWriteCounter = AtomicInteger(0)
    private val isPruningL2 = AtomicBoolean(false)

    private val versionCounter = AtomicLong(0L)
    private val _cacheVersion = MutableStateFlow(0L)
    val cacheVersion: StateFlow<Long> = _cacheVersion.asStateFlow()

    @Volatile
    private var queuePreloadJob: Job? = null

    // ═══ Public API ═══

    fun isKnownMissing(albumKey: String): Boolean = isNegativelyCached(albumKey)

    fun notifyArtworkChanged() {
        bumpCacheVersion()
    }

    fun clearAll() {
        queuePreloadJob?.cancel()
        invalidateAllForRescan()
    }

    fun clearNegativeCacheForRescan() {
        clearNegativeCache()
        clearFolderCoverCache()
        bumpCacheVersion()
    }

    fun indexLibrarySources(songs: List<Song>, albums: List<Album>) {
        val nextIndex = HashMap<String, AlbumSourceHint>(albums.size.coerceAtLeast(16))
        for (song in songs) {
            val req = song.toAlbumArtRequest()
            if (!nextIndex.containsKey(req.albumKey)) {
                nextIndex[req.albumKey] = AlbumSourceHint(
                    albumId = song.albumId,
                    albumArtUri = req.albumArtUri,
                    sampleSongUri = req.songContentUri,
                    sampleSongPath = req.songPath,
                )
            }
        }
        for (album in albums) {
            val req = album.toAlbumArtRequest()
            if (!nextIndex.containsKey(req.albumKey)) {
                nextIndex[req.albumKey] = AlbumSourceHint(
                    albumId = album.id,
                    albumArtUri = req.albumArtUri,
                    sampleSongUri = req.songContentUri,
                    sampleSongPath = req.songPath,
                )
            }
        }
        albumSourceIndex = nextIndex
    }

    fun setPinnedAlbumKey(albumKey: String?) {
        synchronized(pinnedLock) {
            if (pinnedAlbumKey == albumKey) return
            pinnedAlbumKey = albumKey
            pinnedEntries.clear()
            if (albumKey == null) return
            for (bucket in ArtResolutionBucket.entries) {
                val existing = l1CacheFor(bucket).get(compositeKey(albumKey, bucket))
                if (existing != null && !existing.bitmap.isRecycled) {
                    pinnedEntries[bucket] = existing
                }
            }
        }
    }

    fun getFromL1(albumKey: String, bucket: ArtResolutionBucket): CachedArtEntry? =
        PerfTrace.section("PD:Art:L1Lookup") {
            val compKey = compositeKey(albumKey, bucket)
            val cache = l1CacheFor(bucket)
            val entry = cache.get(compKey)
            if (entry != null) {
                if (!entry.bitmap.isRecycled) return@section entry
                cache.remove(compKey)
                return@section null
            }
            if (albumKey != pinnedAlbumKey) return@section null
            val pinned = synchronized(pinnedLock) {
                if (albumKey == pinnedAlbumKey) pinnedEntries[bucket] else null
            } ?: return@section null
            if (pinned.bitmap.isRecycled) {
                synchronized(pinnedLock) {
                    if (albumKey == pinnedAlbumKey) pinnedEntries.remove(bucket)
                }
                return@section null
            }
            cache.put(compKey, pinned)
            pinned
        }

    fun getCachedImageBitmap(albumKey: String, bucket: ArtResolutionBucket): ImageBitmap? =
        getFromL1(albumKey, bucket)?.imageBitmap

    fun hasDiskCachedArt(albumKey: String, bucket: ArtResolutionBucket): Boolean {
        if (getFromL1(albumKey, bucket) != null) return true
        return ArtResolutionBucket.entries.any { candidate ->
            candidate.maxSizePx >= bucket.maxSizePx &&
                diskCacheFile(albumKey, candidate).let { it.exists() && it.length() > 0L }
        }
    }

    suspend fun warmWebDavArtworkIfMissing(song: Song): Boolean {
        val req = song.toAlbumArtRequest()
        if (hasDiskCachedArt(req.albumKey, ArtResolutionBucket.CARD)) return false
        removeNegativeCache(req.albumKey)
        return loadEntry(req, ArtResolutionBucket.CARD, isPriority = false) != null
    }

    suspend fun loadEntry(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
        isPriority: Boolean = false,
    ): CachedArtEntry? {
        getFromL1(request.albumKey, bucket)?.let { return it }
        if (isNegativelyCached(request.albumKey)) return null

        val enriched = enrichRequest(request)
        val isWebDav = isWebDavRequest(enriched)
        val scope = if (isWebDav) webDavArtScope else managerScope
        val compKey = compositeKey(enriched.albumKey, bucket)
        return inFlightDecodes.awaitOrCreate(
            key = compKey,
            scope = scope,
            onExternalCancel = null,
        ) {
            executeFetchAndDecode(enriched, bucket, isWebDav, isPriority)
        }
    }

    suspend fun loadImageBitmap(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
        isPriority: Boolean = false,
    ): ImageBitmap? = loadEntry(request, bucket, isPriority)?.imageBitmap

    suspend fun loadImageBitmapFromL2Only(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
    ): ImageBitmap? = loadEntryFromL2Only(request, bucket)?.imageBitmap

    suspend fun loadEntryFromL2Only(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
    ): CachedArtEntry? {
        getFromL1(request.albumKey, bucket)?.let { return it }
        if (isNegativelyCached(request.albumKey)) return null
        val compKey = compositeKey(request.albumKey, bucket)
        return inFlightDecodes.awaitOrCreate(
            key = compKey,
            scope = managerScope,
            onExternalCancel = null,
        ) {
            executeL2OnlyDecode(request.albumKey, bucket)
        }
    }

    suspend fun loadBitmap(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
        isPriority: Boolean = false,
    ): Bitmap? = loadEntry(request, bucket, isPriority)?.bitmap

    fun preload(request: AlbumArtRequest, bucket: ArtResolutionBucket): Job? {
        if (getFromL1(request.albumKey, bucket) != null || isNegativelyCached(request.albumKey)) {
            return null
        }
        return managerScope.launch {
            try {
                loadEntry(request, bucket)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                PDLog.d(PDLog.ART_CACHE, "ART_PRELOAD_ERR") { "key=${request.albumKey} err=${e.message}" }
            }
        }
    }

    fun preloadWindow(
        requests: List<AlbumArtRequest>,
        bucket: ArtResolutionBucket,
        l2Only: Boolean = false,
        maxRemotePreloads: Int = DEFAULT_MAX_REMOTE_PRELOADS,
    ): Job? {
        if (requests.isEmpty()) return null
        val targets = ArrayList<AlbumArtRequest>(requests.size)
        val seenKeys = HashSet<String>(requests.size)
        for (req in requests) {
            if (!seenKeys.add(req.albumKey)) continue
            if (getFromL1(req.albumKey, bucket) != null || isNegativelyCached(req.albumKey)) continue
            targets.add(req)
        }
        if (targets.isEmpty()) return null

        return managerScope.launch {
            var remotePreloads = 0
            for (req in targets) {
                ensureActive()
                if (getFromL1(req.albumKey, bucket) != null || isNegativelyCached(req.albumKey)) continue
                if (l2Only) {
                    preloadL2OnlySafely(req, bucket)
                    continue
                }
                val enriched = enrichRequest(req)
                if (isWebDavRequest(enriched)) {
                    if (remotePreloads < maxRemotePreloads) {
                        remotePreloads++
                        preloadSafely(enriched, bucket, "ART_PRELOAD_WEBDAV_WINDOW_ERR")
                    } else {
                        preloadL2OnlySafely(enriched, bucket)
                    }
                } else {
                    preloadSafely(enriched, bucket, "ART_PRELOAD_WINDOW_ERR")
                }
            }
        }
    }

    fun preloadQueueThumbnails(
        queue: List<Song>,
        currentIndex: Int,
        repeatMode: Int = Player.REPEAT_MODE_OFF,
        ahead: Int = QUEUE_THUMB_PRELOAD_AHEAD,
        behind: Int = QUEUE_THUMB_PRELOAD_BEHIND,
    ): Job? {
        if (queue.isEmpty() || currentIndex !in queue.indices) return null
        val requests = collectQueueThumbnailRequests(
            queue = queue,
            currentIndex = currentIndex,
            repeatMode = repeatMode,
            ahead = ahead,
            behind = behind,
        )
        return preloadWindow(
            requests = requests,
            bucket = ArtResolutionBucket.THUMBNAIL,
            l2Only = false,
        )
    }

    fun preloadQueueNeighbors(
        queue: List<Song>,
        currentIndex: Int,
        repeatMode: Int = Player.REPEAT_MODE_OFF,
        bucket: ArtResolutionBucket = ArtResolutionBucket.ULTRA_RES,
        thumbnailAhead: Int = QUEUE_THUMB_PRELOAD_AHEAD,
        thumbnailBehind: Int = QUEUE_THUMB_PRELOAD_BEHIND,
    ) {
        queuePreloadJob?.cancel()
        if (queue.isEmpty() || currentIndex !in queue.indices) return

        val primaryTargets = LinkedHashMap<String, AlbumArtRequest>(2)
        val extendedCardTargets = LinkedHashMap<String, AlbumArtRequest>(3)
        if (queue.size > 1) {
            for (offset in intArrayOf(1, -1)) {
                val idx = resolveQueueOffset(queue.size, currentIndex, offset, repeatMode)
                if (idx in queue.indices && idx != currentIndex) {
                    queue[idx].toAlbumArtRequest().let { primaryTargets.putIfAbsent(it.albumKey, it) }
                }
            }
            for (offset in intArrayOf(2, 3, -2)) {
                val idx = resolveQueueOffset(queue.size, currentIndex, offset, repeatMode)
                if (idx in queue.indices && idx != currentIndex) {
                    val req = queue[idx].toAlbumArtRequest()
                    if (!primaryTargets.containsKey(req.albumKey)) {
                        extendedCardTargets.putIfAbsent(req.albumKey, req)
                    }
                }
            }
        }
        val queueThumbTargets = collectQueueThumbnailRequests(
            queue = queue,
            currentIndex = currentIndex,
            repeatMode = repeatMode,
            ahead = thumbnailAhead,
            behind = thumbnailBehind,
        )
        if (primaryTargets.isEmpty() && extendedCardTargets.isEmpty() && queueThumbTargets.isEmpty()) return

        queuePreloadJob = managerScope.launch {
            for (req in primaryTargets.values) {
                ensureActive()
                if (getFromL1(req.albumKey, bucket) == null && !isNegativelyCached(req.albumKey)) {
                    preloadSafely(req, bucket, "ART_PRELOAD_NEIGHBOR_ERR")
                }
            }
            for (req in extendedCardTargets.values) {
                ensureActive()
                if (getFromL1(req.albumKey, ArtResolutionBucket.CARD) == null &&
                    getFromL1(req.albumKey, bucket) == null &&
                    !isNegativelyCached(req.albumKey)
                ) {
                    preloadSafely(req, ArtResolutionBucket.CARD, "ART_PRELOAD_CARD_ERR")
                }
            }
            for (req in queueThumbTargets) {
                ensureActive()
                if (getFromL1(req.albumKey, ArtResolutionBucket.THUMBNAIL) == null &&
                    !isNegativelyCached(req.albumKey)
                ) {
                    preloadSafely(req, ArtResolutionBucket.THUMBNAIL, "ART_PRELOAD_QUEUE_THUMB_ERR")
                }
            }
        }
    }

    fun invalidateAlbumArt(albumKey: String) = invalidateAlbumArts(listOf(albumKey))

    fun invalidateAlbumArt(albumId: Long, albumName: String? = null, albumArtist: String? = null) {
        invalidateAlbumArt(computeAlbumArtKey(albumId, albumName, albumArtist))
    }

    fun invalidateAlbumArts(albumKeys: Collection<String>) {
        if (albumKeys.isEmpty()) return
        val snapshotKeys = albumKeys.toList()
        invalidationTracker.invalidateKeys(snapshotKeys)

        for (albumKey in snapshotKeys) {
            for (bucket in ArtResolutionBucket.entries) {
                val compKey = compositeKey(albumKey, bucket)
                inFlightDecodes.cancel(compKey)
                l1CacheFor(bucket).remove(compKey)
            }
            inFlightWebDavBytes.cancel(albumKey)
            inFlightLocalBytes.cancel(albumKey)
            synchronized(pinnedLock) {
                if (pinnedAlbumKey == albumKey) pinnedEntries.clear()
            }
            removeNegativeCache(albumKey)
        }
        clearFolderCoverCache()

        val deleteDiskAndBump = {
            synchronized(l2DiskLock) {
                for (albumKey in snapshotKeys) {
                    for (bucket in ArtResolutionBucket.entries) {
                        val file = diskCacheFile(albumKey, bucket)
                        if (file.exists()) runCatching { file.delete() }
                    }
                }
            }
            bumpCacheVersion()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            l2WriteScope.launch { deleteDiskAndBump() }
        } else {
            deleteDiskAndBump()
        }
    }

    fun invalidateAllForRescan() {
        invalidationTracker.invalidateAll()
        inFlightDecodes.cancelAll()
        inFlightWebDavBytes.cancelAll()
        inFlightLocalBytes.cancelAll()
        synchronized(pinnedLock) { pinnedEntries.clear() }
        clearNegativeCache()
        clearFolderCoverCache()
        evictAllL1()

        val purgeDiskAndBump = {
            synchronized(l2DiskLock) {
                runCatching {
                    if (diskCacheDir.exists()) {
                        diskCacheDir.listFiles()?.forEach { it.delete() }
                    }
                }
            }
            bumpCacheVersion()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            l2WriteScope.launch { purgeDiskAndBump() }
        } else {
            purgeDiskAndBump()
        }
    }

    fun onTrimMemory(level: Int) {
        when (resolveTrimAction(level)) {
            TrimAction.EVICT_ALL -> {
                evictAllL1()
                clearFolderCoverCache()
                clearNegativeCache()
                trimPinnedEntries(keepCard = false)
            }
            TrimAction.TRIM_UI_HIDDEN -> {
                val targets = computeUiHiddenPartitionTargetsKb(l1PartitionSizes)
                hiResL1Cache.trimToSize(targets.hiResKb)
                cardL1Cache.trimToSize(targets.cardKb)
                thumbL1Cache.trimToSize(targets.thumbKb)
                clearFolderCoverCache()
                trimPinnedEntries(keepCard = true)
            }
            TrimAction.TRIM_HALF -> {
                thumbL1Cache.trimToSize(l1PartitionSizes.thumbKb / 2)
                cardL1Cache.trimToSize(l1PartitionSizes.cardKb / 2)
                hiResL1Cache.trimToSize(l1PartitionSizes.hiResKb / 2)
            }
            TrimAction.NONE -> Unit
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

    // ═══ Core Fetch & Decode Pipeline ═══

    private suspend fun executeL2OnlyDecode(
        albumKey: String,
        bucket: ArtResolutionBucket,
    ): CachedArtEntry? = withContext(ioDecodeDispatcher) {
        val epochToken = invalidationTracker.captureToken(albumKey)
        getFromL1(albumKey, bucket)?.let { return@withContext it }
        if (isNegativelyCached(albumKey)) return@withContext null
        currentCoroutineContext().ensureActive()

        decodeFromL2DiskCache(albumKey, bucket)?.let { diskBitmap ->
            if (!invalidationTracker.isValid(albumKey, epochToken)) return@withContext null
            return@withContext putIntoL1(albumKey, bucket, diskBitmap)
        }

        decodeFromHigherL2DiskCache(albumKey, bucket)?.let { derivedBitmap ->
            if (!invalidationTracker.isValid(albumKey, epochToken)) return@withContext null
            val entry = putIntoL1(albumKey, bucket, derivedBitmap)
            l2WriteScope.launch {
                writeToL2DiskCache(albumKey, bucket, derivedBitmap, epochToken)
            }
            return@withContext entry
        }
        null
    }

    private suspend fun executeFetchAndDecode(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
        isWebDav: Boolean,
        isPriority: Boolean,
    ): CachedArtEntry? = withContext(
        when {
            isWebDav -> webDavArtDispatcher
            isPriority -> priorityDecodeDispatcher
            else -> ioDecodeDispatcher
        },
    ) {
        val albumKey = request.albumKey
        val epochToken = invalidationTracker.captureToken(albumKey)

        getFromL1(albumKey, bucket)?.let { return@withContext it }
        if (isNegativelyCached(albumKey)) return@withContext null
        currentCoroutineContext().ensureActive()

        decodeFromL2DiskCache(albumKey, bucket)?.let { diskBitmap ->
            if (!invalidationTracker.isValid(albumKey, epochToken)) return@withContext null
            val entry = putIntoL1(albumKey, bucket, diskBitmap)
            if (bucket == ArtResolutionBucket.ULTRA_RES || bucket == ArtResolutionBucket.HIGH_RES) {
                l2WriteScope.launch {
                    deriveLowerBuckets(albumKey, diskBitmap, epochToken, writeToL2 = false)
                }
            }
            return@withContext entry
        }

        decodeFromHigherL2DiskCache(albumKey, bucket)?.let { derivedBitmap ->
            if (!invalidationTracker.isValid(albumKey, epochToken)) return@withContext null
            val entry = putIntoL1(albumKey, bucket, derivedBitmap)
            l2WriteScope.launch {
                writeToL2DiskCache(albumKey, bucket, derivedBitmap, epochToken)
            }
            return@withContext entry
        }

        currentCoroutineContext().ensureActive()

        val highPriorityWebDav = isPriority ||
            bucket == ArtResolutionBucket.HIGH_RES ||
            bucket == ArtResolutionBucket.ULTRA_RES ||
            albumKey == pinnedAlbumKey
        val fetchResult = if (isWebDav && !highPriorityWebDav) {
            webDavBgSemaphore.withPermit { fetchFromMultiSourcePriority(request, bucket) }
        } else {
            fetchFromMultiSourcePriority(request, bucket)
        }
        currentCoroutineContext().ensureActive()
        if (!invalidationTracker.isValid(albumKey, epochToken)) return@withContext null

        val found = when (fetchResult) {
            is ArtFetchResult.Found -> fetchResult
            ArtFetchResult.NotFound -> {
                markNegativelyCached(albumKey)
                return@withContext null
            }
            ArtFetchResult.TransientError -> return@withContext null
        }

        val entry = putIntoL1(albumKey, bucket, found.bitmap)
        l2WriteScope.launch {
            if (!invalidationTracker.isValid(albumKey, epochToken)) return@launch
            if (found.sourceBytes == null) {
                deriveLowerBuckets(albumKey, found.bitmap, epochToken, writeToL2 = true)
            }
            writeToL2DiskCache(albumKey, bucket, found.bitmap, epochToken)
            if (found.sourceBytes != null) {
                writeWebDavBucketFanOutToL2(albumKey, bucket, found.sourceBytes, epochToken)
            }
        }
        entry
    }

    private suspend fun fetchFromMultiSourcePriority(
        request: AlbumArtRequest,
        bucket: ArtResolutionBucket,
    ): ArtFetchResult = PerfTrace.async("PD:Art:FetchMultiSource") {
        val targetPx = bucket.maxSizePx
        val resolvedPath = resolveSongPath(request)
        val resolvedSongUri = resolveSongUri(request)

        if (isWebDavUri(resolvedSongUri) || isWebDavPath(resolvedPath)) {
            return@async fetchWebDavArtwork(request, resolvedSongUri, resolvedPath, targetPx)
        }

        if (request.isTrackIsolated) {
            return@async fetchTrackIsolatedArtwork(request, resolvedSongUri, resolvedPath, targetPx)
        }

        fetchAlbumArtwork(request, resolvedSongUri, resolvedPath, bucket, targetPx)
    }

    private suspend fun fetchTrackIsolatedArtwork(
        request: AlbumArtRequest,
        resolvedSongUri: Uri?,
        resolvedPath: String?,
        targetPx: Int,
    ): ArtFetchResult {
        var hadTransientError = false
        currentCoroutineContext().ensureActive()

        if (resolvedSongUri != null || !resolvedPath.isNullOrBlank()) {
            when (val embeddedRes = extractEmbeddedSafely(resolvedSongUri, resolvedPath, "extract_isolated")) {
                is AlbumArtCache.EmbeddedArtResult.Found -> {
                    currentCoroutineContext().ensureActive()
                    when (val decoded = decodeByteArrayDownsampled(embeddedRes.bytes, targetPx)) {
                        is ArtFetchResult.Found -> return decoded
                        ArtFetchResult.TransientError -> hadTransientError = true
                        ArtFetchResult.NotFound -> Unit
                    }
                }
                AlbumArtCache.EmbeddedArtResult.TransientError -> hadTransientError = true
                AlbumArtCache.EmbeddedArtResult.NoArt -> Unit
            }
        }

        currentCoroutineContext().ensureActive()
        when (val sysRes = fetchSystemThumbnail(request, resolvedSongUri, targetPx, songUriOnly = true)) {
            is ArtFetchResult.Found -> return ArtFetchResult.Found(
                scaleDownIfNeeded(sysRes.bitmap, targetPx, recycleSource = true),
            )
            ArtFetchResult.TransientError -> hadTransientError = true
            ArtFetchResult.NotFound -> Unit
        }

        currentCoroutineContext().ensureActive()
        when (val folderRes = fetchFolderCover(resolvedPath, resolvedSongUri, targetPx)) {
            is ArtFetchResult.Found -> return folderRes
            ArtFetchResult.TransientError -> hadTransientError = true
            ArtFetchResult.NotFound -> Unit
        }

        return if (hadTransientError) ArtFetchResult.TransientError else ArtFetchResult.NotFound
    }

    private suspend fun fetchAlbumArtwork(
        request: AlbumArtRequest,
        resolvedSongUri: Uri?,
        resolvedPath: String?,
        bucket: ArtResolutionBucket,
        targetPx: Int,
    ): ArtFetchResult {
        var hadTransientError = false
        val minAcceptableSystemPx = (targetPx * MIN_SYSTEM_THUMB_RATIO).roundToInt()

        currentCoroutineContext().ensureActive()
        when (val folderRes = fetchFolderCover(resolvedPath, resolvedSongUri, targetPx)) {
            is ArtFetchResult.Found -> return folderRes
            ArtFetchResult.TransientError -> hadTransientError = true
            ArtFetchResult.NotFound -> Unit
        }

        currentCoroutineContext().ensureActive()
        var systemThumbFallback: Bitmap? = null
        when (val sysRes = fetchSystemThumbnail(request, resolvedSongUri, targetPx, songUriOnly = false)) {
            is ArtFetchResult.Found -> {
                val systemThumb = sysRes.bitmap
                if (bucket == ArtResolutionBucket.THUMBNAIL ||
                    max(systemThumb.width, systemThumb.height) >= minAcceptableSystemPx
                ) {
                    return ArtFetchResult.Found(scaleDownIfNeeded(systemThumb, targetPx, recycleSource = true))
                }
                systemThumbFallback = systemThumb
            }
            ArtFetchResult.TransientError -> hadTransientError = true
            ArtFetchResult.NotFound -> Unit
        }

        currentCoroutineContext().ensureActive()
        val embeddedRes = fetchLocalEmbeddedBytesSingleFlight(
            albumKey = request.albumKey,
            songUri = resolvedSongUri,
            songPath = resolvedPath,
            albumId = request.albumId,
        )
        when (embeddedRes) {
            is AlbumArtCache.EmbeddedArtResult.Found -> {
                currentCoroutineContext().ensureActive()
                when (val decoded = decodeByteArrayDownsampled(embeddedRes.bytes, targetPx)) {
                    is ArtFetchResult.Found -> {
                        if (systemThumbFallback != null && !systemThumbFallback.isRecycled) {
                            systemThumbFallback.recycle()
                        }
                        return decoded
                    }
                    ArtFetchResult.TransientError -> hadTransientError = true
                    ArtFetchResult.NotFound -> Unit
                }
            }
            AlbumArtCache.EmbeddedArtResult.TransientError -> hadTransientError = true
            AlbumArtCache.EmbeddedArtResult.NoArt -> Unit
        }

        if (systemThumbFallback != null) {
            return ArtFetchResult.Found(scaleDownIfNeeded(systemThumbFallback, targetPx, recycleSource = true))
        }
        return if (hadTransientError) ArtFetchResult.TransientError else ArtFetchResult.NotFound
    }

    private fun fetchFolderCover(resolvedPath: String?, resolvedSongUri: Uri?, targetPx: Int): ArtFetchResult {
        var hadTransientError = false
        if (!resolvedPath.isNullOrBlank()) {
            findFolderCoverCached(resolvedPath)?.let { coverFile ->
                when (val decoded = decodeFileDownsampled(coverFile, targetPx)) {
                    is ArtFetchResult.Found -> return decoded
                    ArtFetchResult.TransientError -> hadTransientError = true
                    ArtFetchResult.NotFound -> Unit
                }
            }
        }
        artExtractor.findSafFolderCoverUri(resolvedSongUri)?.let { safCoverUri ->
            when (val decoded = decodeStreamDownsampled(appContext.contentResolver, safCoverUri, targetPx)) {
                is ArtFetchResult.Found -> return decoded
                ArtFetchResult.TransientError -> hadTransientError = true
                ArtFetchResult.NotFound -> Unit
            }
        }
        return if (hadTransientError) ArtFetchResult.TransientError else ArtFetchResult.NotFound
    }

    // ═══ WebDAV Artwork Pipeline ═══

    private suspend fun fetchWebDavArtwork(
        request: AlbumArtRequest,
        songUri: Uri?,
        songPath: String?,
        targetPx: Int,
    ): ArtFetchResult {
        val rawUri = songUri?.toString()?.takeIf { isWebDavPath(it) }
            ?: songPath?.takeIf { isWebDavPath(it) }
            ?: return ArtFetchResult.NotFound

        val bytesRes = inFlightWebDavBytes.awaitOrCreate(
            key = request.albumKey,
            scope = webDavArtScope,
            onExternalCancel = WebDavBytesResult.TransientError,
        ) {
            fetchWebDavArtworkBytes(rawUri, request.isTrackIsolated)
        }

        return when (bytesRes) {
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

    private suspend fun fetchWebDavArtworkBytes(rawUri: String, isTrackIsolated: Boolean): WebDavBytesResult {
        val (accountId, remotePath) = WebDavUrlUtils.parseWebDavInternalUri(rawUri)
            ?: return WebDavBytesResult.NotFound
        val (account, password) = WebDavAccountRepository.getInstance(appContext).getCredentials(accountId)
            ?: return WebDavBytesResult.NotFound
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
            if (parentDir == "/" || isGenericAlbumOrFolderName(dirName)) return null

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
                forceRefresh = false,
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
            val byteSource = HttpRangeByteSource(
                client = client,
                url = httpUrl,
                authHeader = authHeader,
                maxTotalFetchedBytes = WEBDAV_MAX_RANGE_BYTES,
                parentJob = currentCoroutineContext()[Job],
            )
            val ext = extractExtensionLower(remotePath)
            val embeddedBytes = try {
                AudioMetadataParser.extractEmbeddedPicture(byteSource, ext)
            } catch (ce: CancellationException) {
                throw ce
            } catch (ignored: OutOfMemoryError) {
                trimL1ForOom("webdav_embedded")
                hadTransient = true
                null
            } catch (ignored: Throwable) {
                null
            }
            if (embeddedBytes != null && embeddedBytes.isNotEmpty()) return embeddedBytes
            if (byteSource.hasNetworkError) hadTransient = true
            return null
        }

        val resolved = if (isTrackIsolated) {
            tryEmbedded() ?: tryFolderCover()
        } else {
            tryFolderCover() ?: tryEmbedded()
        }
        return when {
            resolved != null -> WebDavBytesResult.Found(resolved)
            hadTransient -> WebDavBytesResult.TransientError
            else -> WebDavBytesResult.NotFound
        }
    }

    private fun writeWebDavBucketFanOutToL2(
        albumKey: String,
        alreadyDecodedBucket: ArtResolutionBucket,
        sourceBytes: ByteArray,
        epochToken: Long,
    ) {
        if (!invalidationTracker.isValid(albumKey, epochToken)) return
        val needUltra = alreadyDecodedBucket != ArtResolutionBucket.ULTRA_RES &&
            !diskCacheFile(albumKey, ArtResolutionBucket.ULTRA_RES).let { it.exists() && it.length() > 0L }
        val needCard = alreadyDecodedBucket != ArtResolutionBucket.CARD &&
            !diskCacheFile(albumKey, ArtResolutionBucket.CARD).let { it.exists() && it.length() > 0L }
        val needThumb = alreadyDecodedBucket != ArtResolutionBucket.THUMBNAIL &&
            !diskCacheFile(albumKey, ArtResolutionBucket.THUMBNAIL).let { it.exists() && it.length() > 0L }
        if (!needUltra && !needCard && !needThumb) return

        val masterTargetPx = when {
            needUltra -> ArtResolutionBucket.ULTRA_RES.maxSizePx
            needCard -> ArtResolutionBucket.CARD.maxSizePx
            else -> ArtResolutionBucket.THUMBNAIL.maxSizePx
        }
        val masterBitmap = (decodeByteArrayDownsampled(sourceBytes, masterTargetPx) as? ArtFetchResult.Found)
            ?.bitmap ?: return
        if (!invalidationTracker.isValid(albumKey, epochToken)) {
            if (!masterBitmap.isRecycled) masterBitmap.recycle()
            return
        }

        var publishedMaster = false
        try {
            if (needUltra) {
                writeToL2DiskCache(albumKey, ArtResolutionBucket.ULTRA_RES, masterBitmap, epochToken)
            }
            if (needCard) {
                val cardBitmap = scaleDownIfNeeded(masterBitmap, ArtResolutionBucket.CARD.maxSizePx, recycleSource = false)
                writeToL2DiskCache(albumKey, ArtResolutionBucket.CARD, cardBitmap, epochToken)
                if (cardBitmap !== masterBitmap && !cardBitmap.isRecycled) cardBitmap.recycle()
            }
            if (needThumb) {
                val thumbBitmap = scaleDownIfNeeded(masterBitmap, ArtResolutionBucket.THUMBNAIL.maxSizePx, recycleSource = false)
                writeToL2DiskCache(albumKey, ArtResolutionBucket.THUMBNAIL, thumbBitmap, epochToken)
                if (invalidationTracker.isValid(albumKey, epochToken) &&
                    getFromL1(albumKey, ArtResolutionBucket.THUMBNAIL) == null
                ) {
                    putIntoL1(albumKey, ArtResolutionBucket.THUMBNAIL, thumbBitmap)
                    if (thumbBitmap === masterBitmap) publishedMaster = true
                } else if (thumbBitmap !== masterBitmap && !thumbBitmap.isRecycled) {
                    thumbBitmap.recycle()
                }
            }
        } finally {
            if (!publishedMaster && !masterBitmap.isRecycled) masterBitmap.recycle()
        }
    }

    // ═══ Local Sources & Embedded Probing ═══

    private suspend fun fetchLocalEmbeddedBytesSingleFlight(
        albumKey: String,
        songUri: Uri?,
        songPath: String?,
        albumId: Long,
    ): AlbumArtCache.EmbeddedArtResult = inFlightLocalBytes.awaitOrCreate(
        key = albumKey,
        scope = managerScope,
        onExternalCancel = AlbumArtCache.EmbeddedArtResult.TransientError,
    ) {
        extractAlbumEmbeddedBytes(songUri, songPath, albumId)
    }

    private suspend fun extractAlbumEmbeddedBytes(
        songUri: Uri?,
        songPath: String?,
        albumId: Long,
    ): AlbumArtCache.EmbeddedArtResult {
        var hadTransientError = false
        if (songUri != null || !songPath.isNullOrBlank()) {
            when (val res = extractEmbeddedSafely(songUri, songPath, "extract_album")) {
                is AlbumArtCache.EmbeddedArtResult.Found -> return res
                AlbumArtCache.EmbeddedArtResult.TransientError -> hadTransientError = true
                AlbumArtCache.EmbeddedArtResult.NoArt -> Unit
            }
        }

        if (albumId != 0L && (albumId and SYNTHETIC_ALBUM_ID_FLAG) != 0L) {
            val safSiblings = runCatching {
                MusicDbHelper.getInstance(appContext).getAlbumTrackLocations(albumId, MAX_ALBUM_PROBE_TRACKS)
            }.getOrDefault(emptyList())
            for ((candPath, candUriStr) in safSiblings) {
                currentCoroutineContext().ensureActive()
                val normCandPath = candPath.ifBlank { null }
                val candUri = candUriStr.takeIf { it.isNotBlank() }?.let { runCatching { it.toUri() }.getOrNull() }
                if (isSameTrackLocation(normCandPath, candUri, songPath, songUri)) continue
                when (val res = extractEmbeddedSafely(candUri, normCandPath, "extract_saf_sibling")) {
                    is AlbumArtCache.EmbeddedArtResult.Found -> return res
                    AlbumArtCache.EmbeddedArtResult.TransientError -> hadTransientError = true
                    AlbumArtCache.EmbeddedArtResult.NoArt -> Unit
                }
            }
        } else if (albumId > 0L) {
            val candidates = queryMediaStoreAlbumCandidates(albumId)
            for ((candId, candPath) in candidates) {
                currentCoroutineContext().ensureActive()
                val candUri = if (candId > 0L) {
                    ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, candId)
                } else {
                    null
                }
                if (isSameTrackLocation(candPath, candUri, songPath, songUri)) continue
                when (val res = extractEmbeddedSafely(candUri, candPath, "extract_ms_sibling")) {
                    is AlbumArtCache.EmbeddedArtResult.Found -> return res
                    AlbumArtCache.EmbeddedArtResult.TransientError -> hadTransientError = true
                    AlbumArtCache.EmbeddedArtResult.NoArt -> Unit
                }
            }
        }

        return if (hadTransientError) {
            AlbumArtCache.EmbeddedArtResult.TransientError
        } else {
            AlbumArtCache.EmbeddedArtResult.NoArt
        }
    }

    private fun isSameTrackLocation(
        candPath: String?,
        candUri: Uri?,
        songPath: String?,
        songUri: Uri?,
    ): Boolean {
        val samePath = !candPath.isNullOrBlank() && candPath == songPath
        val sameUri = candUri != null && candUri == songUri
        return samePath || sameUri
    }

    private fun queryMediaStoreAlbumCandidates(albumId: Long): List<Pair<Long, String?>> {
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA)
        val selection = "${MediaStore.Audio.Media.ALBUM_ID} = ? AND ${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val candidates = ArrayList<Pair<Long, String?>>(MAX_ALBUM_PROBE_TRACKS)
        runCatching {
            appContext.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                arrayOf(albumId.toString()),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext() && candidates.size < MAX_ALBUM_PROBE_TRACKS) {
                    candidates.add(cursor.getLong(0) to cursor.getString(1))
                }
            }
        }
        return candidates
    }

    private fun extractEmbeddedSafely(
        songUri: Uri?,
        songPath: String?,
        oomSource: String,
    ): AlbumArtCache.EmbeddedArtResult = try {
        artExtractor.extractEmbeddedArtResult(songUri, songPath)
    } catch (ce: CancellationException) {
        throw ce
    } catch (ignored: OutOfMemoryError) {
        trimL1ForOom(oomSource)
        AlbumArtCache.EmbeddedArtResult.TransientError
    } catch (ignored: Throwable) {
        AlbumArtCache.EmbeddedArtResult.TransientError
    }

    private fun findFolderCoverCached(songPath: String): File? {
        val parentPath = File(songPath).parent ?: return null
        val nowNs = System.nanoTime()
        synchronized(folderCoverCacheLock) {
            folderCoverCache[parentPath]?.let { cached ->
                if ((nowNs - cached.cachedAtNs) < FOLDER_CACHE_TTL_NS) return cached.file
            }
        }

        val stripeLock = folderCoverScanLocks[parentPath.hashCode() and 15]
        return synchronized(stripeLock) {
            val freshNowNs = System.nanoTime()
            synchronized(folderCoverCacheLock) {
                folderCoverCache[parentPath]?.let { cached ->
                    if ((freshNowNs - cached.cachedAtNs) < FOLDER_CACHE_TTL_NS) return@synchronized cached.file
                }
            }
            val found = artExtractor.findFolderCoverFile(songPath)
            synchronized(folderCoverCacheLock) {
                folderCoverCache[parentPath] = FolderCoverCacheEntry(found, freshNowNs)
            }
            found
        }
    }

    private suspend fun fetchSystemThumbnail(
        request: AlbumArtRequest,
        resolvedSongUri: Uri?,
        targetPx: Int,
        songUriOnly: Boolean,
    ): ArtFetchResult {
        val resolver = appContext.contentResolver
        val candidateUris = ArrayList<Uri>(3)
        if (!songUriOnly) {
            request.albumArtUri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }?.let(candidateUris::add)
            if (request.albumId > 0L && (request.albumId and SYNTHETIC_ALBUM_ID_FLAG) == 0L) {
                val albumsTableUri = ContentUris.withAppendedId(
                    MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI,
                    request.albumId,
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
                } catch (ignored: OutOfMemoryError) {
                    trimL1ForOom("sys_thumb")
                    hadTransientError = true
                } catch (ignored: Exception) {
                } finally {
                    cancelHandle?.dispose()
                }
            }
        } else if (!songUriOnly) {
            val albumUri = request.albumArtUri?.takeIf {
                it.scheme == ContentResolver.SCHEME_CONTENT && it.toString().contains("albumart")
            }
            if (albumUri != null) {
                return decodeStreamDownsampled(resolver, albumUri, targetPx)
            }
        }
        return if (hadTransientError) ArtFetchResult.TransientError else ArtFetchResult.NotFound
    }

    // ═══ Bitmap Decoding & Scaling ═══

    private fun decodeStreamDownsampled(
        resolver: ContentResolver,
        uri: Uri,
        maxSizePx: Int,
    ): ArtFetchResult {
        var streamOpened = false
        return decodeDownsampled(
            maxSizePx = maxSizePx,
            oomSource = "stream",
            onNullBounds = { if (streamOpened) ArtFetchResult.NotFound else ArtFetchResult.TransientError },
            onNullBitmap = { if (streamOpened) ArtFetchResult.NotFound else ArtFetchResult.TransientError },
            decode = { opts ->
                val stream = resolver.openInputStream(uri)
                streamOpened = stream != null
                stream?.use { BitmapFactory.decodeStream(it, null, opts) }
            },
        )
    }

    private fun decodeFileDownsampled(file: File, maxSizePx: Int): ArtFetchResult {
        if (!file.exists() || !file.canRead() || file.length() <= 0L) return ArtFetchResult.NotFound
        return decodeDownsampled(
            maxSizePx = maxSizePx,
            oomSource = "file",
            onNullBounds = { ArtFetchResult.NotFound },
            onNullBitmap = { ArtFetchResult.NotFound },
            decode = { opts -> BitmapFactory.decodeFile(file.absolutePath, opts) },
        )
    }

    private fun decodeByteArrayDownsampled(bytes: ByteArray, maxSizePx: Int): ArtFetchResult {
        if (bytes.isEmpty()) return ArtFetchResult.NotFound
        val isLargePayload = bytes.size >= LARGE_EMBEDDED_ART_THRESHOLD_BYTES
        if (isLargePayload) {
            try {
                largeEmbeddedDecodeSemaphore.acquire()
            } catch (ignored: InterruptedException) {
                Thread.currentThread().interrupt()
                return ArtFetchResult.TransientError
            }
        }
        return try {
            decodeDownsampled(
                maxSizePx = maxSizePx,
                oomSource = "bytes",
                onNullBounds = { ArtFetchResult.NotFound },
                onNullBitmap = { ArtFetchResult.NotFound },
                decode = { opts -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) },
            )
        } finally {
            if (isLargePayload) largeEmbeddedDecodeSemaphore.release()
        }
    }

    private inline fun decodeDownsampled(
        maxSizePx: Int,
        oomSource: String,
        onNullBounds: () -> ArtFetchResult,
        onNullBitmap: () -> ArtFetchResult,
        decode: (BitmapFactory.Options) -> Bitmap?,
    ): ArtFetchResult = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            onNullBounds()
        } else {
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxSizePx)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = decode(decodeOpts)
            if (decoded != null && !decoded.isRecycled && decoded.width > 0 && decoded.height > 0) {
                ArtFetchResult.Found(scaleDownIfNeeded(decoded, maxSizePx, recycleSource = true))
            } else {
                onNullBitmap()
            }
        }
    } catch (ignored: OutOfMemoryError) {
        trimL1ForOom(oomSource)
        ArtFetchResult.TransientError
    } catch (t: Throwable) {
        if (t is IOException || t is SecurityException || t is IllegalStateException || t is DeadObjectException) {
            ArtFetchResult.TransientError
        } else {
            ArtFetchResult.NotFound
        }
    }

    private fun scaleDownIfNeeded(source: Bitmap, maxSizePx: Int, recycleSource: Boolean): Bitmap {
        val maxDim = max(source.width, source.height)
        if (maxDim <= maxSizePx || maxDim <= 0) return source
        val ratio = maxSizePx.toFloat() / maxDim.toFloat()
        val dstW = (source.width * ratio).roundToInt().coerceAtLeast(1)
        val dstH = (source.height * ratio).roundToInt().coerceAtLeast(1)
        return try {
            val scaled = source.scale(dstW, dstH)
            if (recycleSource && scaled !== source) source.recycle()
            scaled
        } catch (ignored: OutOfMemoryError) {
            source
        }
    }

    private fun ensureSoftwareRgb565IfOpaque(bitmap: Bitmap): Bitmap {
        val isHardware = bitmap.config == Bitmap.Config.HARDWARE
        val isOpaqueArgb8888 = bitmap.config == Bitmap.Config.ARGB_8888 && !bitmap.hasAlpha()
        if (!isHardware && !isOpaqueArgb8888) return bitmap
        val targetConfig = if (bitmap.hasAlpha()) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
        val copy = runCatching { bitmap.copy(targetConfig, false) }.getOrNull() ?: return bitmap
        bitmap.recycle()
        return copy
    }

    // ═══ L1 & L2 Cache Operations ═══

    private fun putIntoL1(albumKey: String, bucket: ArtResolutionBucket, bitmap: Bitmap): CachedArtEntry {
        val sizeKb = (bitmap.allocationByteCount / BYTES_PER_KB).coerceAtLeast(1)
        val entry = CachedArtEntry(
            bitmap = bitmap,
            imageBitmap = bitmap.asImageBitmap(),
            sizeKb = sizeKb,
        )
        l1CacheFor(bucket).put(compositeKey(albumKey, bucket), entry)
        if (albumKey == pinnedAlbumKey) {
            synchronized(pinnedLock) {
                if (albumKey == pinnedAlbumKey) pinnedEntries[bucket] = entry
            }
        }
        return entry
    }

    private fun deriveLowerBuckets(
        albumKey: String,
        sourceBitmap: Bitmap,
        epochToken: Long,
        writeToL2: Boolean,
    ) {
        if (sourceBitmap.isRecycled || !invalidationTracker.isValid(albumKey, epochToken)) return
        val maxDim = max(sourceBitmap.width, sourceBitmap.height)
        var derivedCard: Bitmap? = null
        if (maxDim > ArtResolutionBucket.CARD.maxSizePx &&
            getFromL1(albumKey, ArtResolutionBucket.CARD) == null
        ) {
            runCatching {
                val scaled = scaleDownIfNeeded(sourceBitmap, ArtResolutionBucket.CARD.maxSizePx, recycleSource = false)
                if (scaled !== sourceBitmap && invalidationTracker.isValid(albumKey, epochToken)) {
                    putIntoL1(albumKey, ArtResolutionBucket.CARD, scaled)
                    derivedCard = scaled
                }
            }
        }
        var derivedThumb: Bitmap? = null
        if (maxDim > ArtResolutionBucket.THUMBNAIL.maxSizePx &&
            getFromL1(albumKey, ArtResolutionBucket.THUMBNAIL) == null
        ) {
            runCatching {
                val thumbSource = derivedCard ?: sourceBitmap
                val scaled = scaleDownIfNeeded(thumbSource, ArtResolutionBucket.THUMBNAIL.maxSizePx, recycleSource = false)
                if (scaled !== thumbSource && invalidationTracker.isValid(albumKey, epochToken)) {
                    putIntoL1(albumKey, ArtResolutionBucket.THUMBNAIL, scaled)
                    derivedThumb = scaled
                }
            }
        }
        if (writeToL2) {
            derivedCard?.let { runCatching { writeToL2DiskCache(albumKey, ArtResolutionBucket.CARD, it, epochToken) } }
            derivedThumb?.let { runCatching { writeToL2DiskCache(albumKey, ArtResolutionBucket.THUMBNAIL, it, epochToken) } }
        }
    }

    private fun diskCacheFile(albumKey: String, bucket: ArtResolutionBucket): File =
        File(diskCacheDir, "${safeDiskKey(albumKey)}_${bucket.diskTag}.webp")

    private fun decodeFromL2DiskCache(albumKey: String, bucket: ArtResolutionBucket): Bitmap? {
        val file = diskCacheFile(albumKey, bucket)
        if (!file.exists() || file.length() <= 0L) return null
        return try {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, opts)
            if (bitmap != null && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
                val now = System.currentTimeMillis()
                if (now - file.lastModified() > L2_ATIME_TOUCH_INTERVAL_MS) {
                    runCatching { file.setLastModified(now) }
                }
                scaleDownIfNeeded(bitmap, bucket.maxSizePx, recycleSource = true)
            } else {
                runCatching { file.delete() }
                null
            }
        } catch (ignored: OutOfMemoryError) {
            trimL1ForOom("l2_disk_${bucket.diskTag}")
            null
        } catch (ignored: Throwable) {
            runCatching { file.delete() }
            null
        }
    }

    private fun decodeFromHigherL2DiskCache(albumKey: String, targetBucket: ArtResolutionBucket): Bitmap? {
        for (candidate in ArtResolutionBucket.entries) {
            if (candidate.maxSizePx <= targetBucket.maxSizePx) continue
            val higher = decodeFromL2DiskCache(albumKey, candidate) ?: continue
            return scaleDownIfNeeded(higher, targetBucket.maxSizePx, recycleSource = true)
        }
        return null
    }

    private fun writeToL2DiskCache(
        albumKey: String,
        bucket: ArtResolutionBucket,
        bitmap: Bitmap,
        epochToken: Long,
    ) {
        if (bitmap.isRecycled || !invalidationTracker.isValid(albumKey, epochToken)) return
        var tmpFile: File? = null
        try {
            if (!diskCacheDir.exists()) diskCacheDir.mkdirs()
            val targetFile = diskCacheFile(albumKey, bucket)
            tmpFile = File(diskCacheDir, "${targetFile.name}.${Process.myTid()}.${System.nanoTime()}.tmp")
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            val compressed = BufferedOutputStream(FileOutputStream(tmpFile), L2_WRITE_BUFFER_BYTES).use { out ->
                bitmap.compress(format, L2_WEBP_QUALITY, out)
            }
            if (compressed && tmpFile.length() > 0L) {
                synchronized(l2DiskLock) {
                    if (invalidationTracker.isValid(albumKey, epochToken)) {
                        if (!tmpFile.renameTo(targetFile)) runCatching { tmpFile.delete() }
                    } else {
                        runCatching { tmpFile.delete() }
                    }
                }
            } else {
                runCatching { tmpFile.delete() }
            }

            if (diskWriteCounter.incrementAndGet() % L2_PRUNE_WRITE_INTERVAL == 0) {
                pruneL2DiskCacheIfNeeded()
            }
        } catch (ignored: Exception) {
        } finally {
            if (tmpFile != null && tmpFile.exists()) runCatching { tmpFile.delete() }
        }
    }

    private fun pruneL2DiskCacheIfNeeded() {
        if (!isPruningL2.compareAndSet(false, true)) return
        try {
            runCatching {
                val nowMs = System.currentTimeMillis()
                val staleTmpCutoffMs = nowMs - L2_STALE_TMP_MS
                val allFiles = diskCacheDir.listFiles()?.filter { it.isFile } ?: return
                val cacheFiles = ArrayList<File>(allFiles.size)
                for (f in allFiles) {
                    if (f.name.endsWith(".tmp")) {
                        if (f.lastModified() < staleTmpCutoffMs) runCatching { f.delete() }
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
                    if (f.delete()) totalBytes -= len
                }
            }
        } finally {
            isPruningL2.set(false)
        }
    }

    // ═══ Private Helpers ═══

    private suspend fun preloadSafely(request: AlbumArtRequest, bucket: ArtResolutionBucket, logTag: String) {
        try {
            loadEntry(request, bucket)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            PDLog.d(PDLog.ART_CACHE, logTag) { "key=${request.albumKey} err=${e.message}" }
        }
    }

    private suspend fun preloadL2OnlySafely(request: AlbumArtRequest, bucket: ArtResolutionBucket) {
        try {
            loadEntryFromL2Only(request, bucket)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            PDLog.d(PDLog.ART_CACHE, "ART_PRELOAD_L2_ERR") { "key=${request.albumKey} err=${e.message}" }
        }
    }

    private fun resolveQueueOffset(
        queueSize: Int,
        currentIndex: Int,
        offset: Int,
        repeatMode: Int,
    ): Int {
        val raw = currentIndex + offset
        return when {
            raw in 0 until queueSize -> raw
            repeatMode == Player.REPEAT_MODE_ALL -> ((raw % queueSize) + queueSize) % queueSize
            else -> -1
        }
    }

    private fun collectQueueThumbnailRequests(
        queue: List<Song>,
        currentIndex: Int,
        repeatMode: Int,
        ahead: Int,
        behind: Int,
    ): List<AlbumArtRequest> {
        val seenKeys = HashSet<String>(ahead + behind + 1)
        val targets = ArrayList<AlbumArtRequest>(ahead + behind + 1)
        val maxSpan = max(ahead, behind)
        for (step in 0..maxSpan) {
            if (step <= ahead) {
                val fwdIdx = resolveQueueOffset(queue.size, currentIndex, step, repeatMode)
                if (fwdIdx in queue.indices) {
                    val req = queue[fwdIdx].toAlbumArtRequest()
                    if (seenKeys.add(req.albumKey) &&
                        getFromL1(req.albumKey, ArtResolutionBucket.THUMBNAIL) == null &&
                        !isNegativelyCached(req.albumKey)
                    ) {
                        targets.add(req)
                    }
                }
            }
            if (step in 1..behind) {
                val backIdx = resolveQueueOffset(queue.size, currentIndex, -step, repeatMode)
                if (backIdx in queue.indices) {
                    val req = queue[backIdx].toAlbumArtRequest()
                    if (seenKeys.add(req.albumKey) &&
                        getFromL1(req.albumKey, ArtResolutionBucket.THUMBNAIL) == null &&
                        !isNegativelyCached(req.albumKey)
                    ) {
                        targets.add(req)
                    }
                }
            }
        }
        return targets
    }

    private fun trimPinnedEntries(keepCard: Boolean) {
        synchronized(pinnedLock) {
            val keepThumb = pinnedEntries[ArtResolutionBucket.THUMBNAIL]?.takeIf { !it.bitmap.isRecycled }
            val cardEntry = pinnedEntries[ArtResolutionBucket.CARD]?.takeIf { !it.bitmap.isRecycled }
            pinnedEntries.clear()
            if (keepThumb != null) pinnedEntries[ArtResolutionBucket.THUMBNAIL] = keepThumb
            if (cardEntry != null && (keepCard || keepThumb == null)) {
                pinnedEntries[ArtResolutionBucket.CARD] = cardEntry
            }
        }
    }

    private fun trimL1ForOom(source: String) {
        PDLog.w(PDLog.ART_CACHE, "ART_OOM_TRIM", "src=$source targetKb=${l1MaxSizeKb / 2}")
        thumbL1Cache.trimToSize(l1PartitionSizes.thumbKb / 2)
        cardL1Cache.trimToSize(l1PartitionSizes.cardKb / 2)
        hiResL1Cache.trimToSize(l1PartitionSizes.hiResKb / 2)
    }

    private fun createBucketLruCache(maxSizeKb: Int): LruCache<String, CachedArtEntry> =
        object : LruCache<String, CachedArtEntry>(maxSizeKb.coerceAtLeast(1)) {
            override fun sizeOf(key: String, value: CachedArtEntry): Int = value.sizeKb
        }

    private fun l1CacheFor(bucket: ArtResolutionBucket): LruCache<String, CachedArtEntry> = when (bucket) {
        ArtResolutionBucket.THUMBNAIL -> thumbL1Cache
        ArtResolutionBucket.CARD -> cardL1Cache
        ArtResolutionBucket.HIGH_RES,
        ArtResolutionBucket.ULTRA_RES -> hiResL1Cache
    }

    private fun evictAllL1() {
        thumbL1Cache.evictAll()
        cardL1Cache.evictAll()
        hiResL1Cache.evictAll()
    }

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

    private fun clearFolderCoverCache() {
        synchronized(folderCoverCacheLock) { folderCoverCache.clear() }
    }

    private fun bumpCacheVersion() {
        _cacheVersion.value = versionCounter.incrementAndGet()
    }

    private fun isWebDavRequest(request: AlbumArtRequest): Boolean =
        isWebDavUri(request.songContentUri) ||
            isWebDavPath(request.songPath) ||
            albumSourceIndex[request.albumKey]?.let {
                isWebDavUri(it.sampleSongUri) || isWebDavPath(it.sampleSongPath)
            } == true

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
            songPath = request.songPath?.takeIf { it.isNotBlank() } ?: hint.sampleSongPath,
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
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun computeL1CacheSizeKb(): Int {
        val maxHeapKb = (Runtime.getRuntime().maxMemory() / BYTES_PER_KB).toInt()
        val targetKb = (maxHeapKb * L1_HEAP_FRACTION).toInt()
        return min(L1_MAX_CACHE_KB, max(L1_MIN_CACHE_KB, targetKb))
    }

    private fun compositeKey(albumKey: String, bucket: ArtResolutionBucket): String =
        "${albumKey}_${bucket.name}"
}
