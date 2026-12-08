/**
 * LyricsCacheStore — Persistent disk cache and negative-cache index for fetched lyrics.
 *
 * @remarks
 * Stores raw `.yaml`, `.lrc`, and `.txt` payloads under `filesDir/lyrics_cache/` keyed by a
 * SHA-256 digest of normalized `(artist, title, album, durationSec)` so offline playback resolves
 * lyrics immediately without bloating SQLite or RAM. Maintains an atomic JSON index tracking
 * positive entries and TTL-bounded negative cache states (`NOT_FOUND`, `INSTRUMENTAL`) to prevent
 * repeated API hits for instrumental or unlisted tracks.
 *
 * @see LrcLibDataSource
 * @see LyricsRepository
 */
package com.quandot.musicplayer.data.lyrics

// External SDK / Jetpack / third-party libraries
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Locale

// Internal modules
import com.quandot.musicplayer.util.isUnknownAlbumName
import com.quandot.musicplayer.util.isUnknownArtistName

// Domain models & theme tokens
import com.quandot.musicplayer.model.LyricDocument
import com.quandot.musicplayer.model.LyricSource

// ═══ Constants ═══
private const val CACHE_INDEX_FILE_NAME = "lyrics_cache_index.json"
private const val CACHE_INDEX_TMP_NAME = "lyrics_cache_index.json.tmp"
private const val NEGATIVE_TTL_NOT_FOUND_MS = 14L * 24L * 60L * 60L * 1000L
private const val NEGATIVE_TTL_INSTRUMENTAL_MS = 30L * 24L * 60L * 60L * 1000L
private val MULTI_SPACE_REGEX = Regex("""\s+""")

// ═══ Cache Models ═══

internal enum class CacheRecordStatus {
    FOUND,
    INSTRUMENTAL,
    NOT_FOUND
}

@Serializable
internal data class LyricsCacheIndexEntry(
    val key: String,
    val status: String,
    val format: String? = null,
    val fileName: String? = null,
    val fetchedAtMs: Long
)

@Serializable
internal data class LyricsCacheIndexPayload(
    val entries: Map<String, LyricsCacheIndexEntry> = emptyMap()
)

sealed interface CachedLookupResult {
    data class Hit(val document: LyricDocument) : CachedLookupResult
    data object NegativeNotFound : CachedLookupResult
    data object Miss : CachedLookupResult
}

// ═══ Persistent Disk Cache ═══
class LyricsCacheStore(
    private val cacheDir: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    private val lock = Any()
    private val persistLock = Any()
    private var loaded = false
    private var indexRevision = 0L
    private val entries = HashMap<String, LyricsCacheIndexEntry>()

    internal fun currentTimeMs(): Long = clockMs()

    /**
     * Computes a stable SHA-256 hex cache key from normalized track metadata and whole-second duration.
     */
    fun computeCacheKey(query: LyricsTrackQuery): String {
        val normArtist = if (isUnknownArtistName(query.artist)) "" else normalizeToken(query.artist)
        val normTitle = normalizeToken(query.title)
        val normAlbum = if (isUnknownAlbumName(query.album)) "" else normalizeToken(query.album)
        val durationSec = (query.durationMs / 1000L).coerceAtLeast(0L)
        val composite = "$normArtist|$normTitle|$normAlbum|$durationSec"
        val digest = MessageDigest.getInstance("SHA-256").digest(composite.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append(HEX_CHARS[v ushr 4])
                append(HEX_CHARS[v and 0x0F])
            }
        }
    }

    /**
     * Looks up a cached lyric document or active negative-cache state for [query].
     */
    fun lookup(query: LyricsTrackQuery, allowNegativeCache: Boolean = true): CachedLookupResult {
        val key = computeCacheKey(query)
        val now = clockMs()
        val entry: LyricsCacheIndexEntry?
        synchronized(lock) {
            ensureLoadedLocked()
            entry = entries[key]
        }

        if (entry == null) return CachedLookupResult.Miss

        return when (entry.status) {
            CacheRecordStatus.FOUND.name -> {
                val fileName = entry.fileName
                val format = entry.format?.let { runCatching { CachedLyricFormat.valueOf(it) }.getOrNull() }
                val file = if (!fileName.isNullOrBlank()) File(cacheDir, fileName) else null
                if (file == null || !file.exists() || !file.isFile || format == null) {
                    removeEntry(key)
                    return CachedLookupResult.Miss
                }
                val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
                if (raw.isNullOrBlank()) {
                    removeEntry(key)
                    return CachedLookupResult.Miss
                }
                val doc = parseCachedContent(raw, format, query.durationMs)
                if (doc != null && !doc.isEmpty) {
                    CachedLookupResult.Hit(doc)
                } else {
                    removeEntry(key)
                    CachedLookupResult.Miss
                }
            }
            CacheRecordStatus.INSTRUMENTAL.name -> {
                if (!allowNegativeCache) return CachedLookupResult.Miss
                if (now - entry.fetchedAtMs > NEGATIVE_TTL_INSTRUMENTAL_MS) {
                    removeEntry(key)
                    CachedLookupResult.Miss
                } else {
                    CachedLookupResult.Hit(
                        LyricDocument(
                            lines = emptyList(),
                            source = LyricSource.LOCAL_CACHE,
                            isWordSynced = false,
                            isInstrumental = true
                        )
                    )
                }
            }
            CacheRecordStatus.NOT_FOUND.name -> {
                if (!allowNegativeCache) return CachedLookupResult.Miss
                if (now - entry.fetchedAtMs > NEGATIVE_TTL_NOT_FOUND_MS) {
                    removeEntry(key)
                    CachedLookupResult.Miss
                } else {
                    CachedLookupResult.NegativeNotFound
                }
            }
            else -> {
                removeEntry(key)
                CachedLookupResult.Miss
            }
        }
    }

    /**
     * Persists a fetched lyric payload under `lyrics_cache/<hash>.<ext>` and updates the index.
     */
    fun putFound(query: LyricsTrackQuery, rawContent: String, format: CachedLyricFormat) {
        if (rawContent.isBlank()) return
        val key = computeCacheKey(query)
        val fileName = "$key.${format.extension}"
        val (snapshot, revision) = synchronized(lock) {
            ensureLoadedLocked()
            if (!cacheDir.exists()) cacheDir.mkdirs()

            // Remove any prior cached file with a different extension for this key
            val oldFileName = entries[key]?.fileName
            if (!oldFileName.isNullOrBlank() && oldFileName != fileName) {
                runCatching { File(cacheDir, oldFileName).delete() }
            }

            val target = File(cacheDir, fileName)
            val tmp = File(cacheDir, "$fileName.tmp")
            runCatching {
                tmp.writeText(rawContent, Charsets.UTF_8)
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    target.writeText(rawContent, Charsets.UTF_8)
                    tmp.delete()
                }
            }

            entries[key] = LyricsCacheIndexEntry(
                key = key,
                status = CacheRecordStatus.FOUND.name,
                format = format.name,
                fileName = fileName,
                fetchedAtMs = clockMs()
            )
            entries.toMap() to ++indexRevision
        }
        persistIndexSnapshot(snapshot, revision)
    }

    /**
     * Records a negative cache entry (`INSTRUMENTAL` or `NOT_FOUND`) with TTL tracking.
     */
    fun putInstrumental(query: LyricsTrackQuery) {
        putNegativeStatus(query, CacheRecordStatus.INSTRUMENTAL)
    }

    fun putNotFound(query: LyricsTrackQuery) {
        putNegativeStatus(query, CacheRecordStatus.NOT_FOUND)
    }

    private fun putNegativeStatus(query: LyricsTrackQuery, status: CacheRecordStatus) {
        val key = computeCacheKey(query)
        val (snapshot, revision) = synchronized(lock) {
            ensureLoadedLocked()
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val oldFileName = entries[key]?.fileName
            if (!oldFileName.isNullOrBlank()) {
                runCatching { File(cacheDir, oldFileName).delete() }
            }
            entries[key] = LyricsCacheIndexEntry(
                key = key,
                status = status.name,
                format = null,
                fileName = null,
                fetchedAtMs = clockMs()
            )
            entries.toMap() to ++indexRevision
        }
        persistIndexSnapshot(snapshot, revision)
    }

    /**
     * Computes total disk bytes occupied by cached lyric files and index metadata.
     */
    fun getCacheSizeBytes(): Long {
        if (!cacheDir.exists() || !cacheDir.isDirectory) return 0L
        var total = 0L
        val files = cacheDir.listFiles() ?: return 0L
        for (f in files) {
            if (f.isFile) total += f.length()
        }
        return total
    }

    /**
     * Removes only negative `NOT_FOUND` entries so newly added/enabled providers can be queried
     * without wiping already cached lyrics.
     */
    fun clearNegativeNotFoundEntries() {
        val pendingPersist = synchronized(lock) {
            ensureLoadedLocked()
            val toRemove = entries.values
                .filter { it.status == CacheRecordStatus.NOT_FOUND.name }
                .map { it.key }
            if (toRemove.isNotEmpty()) {
                for (k in toRemove) entries.remove(k)
                entries.toMap() to ++indexRevision
            } else {
                null
            }
        }
        if (pendingPersist != null) {
            persistIndexSnapshot(pendingPersist.first, pendingPersist.second)
        }
    }

    /**
     * Deletes all cached lyric files and clears the persistent index.
     */
    fun clearAll() {
        synchronized(lock) {
            entries.clear()
            loaded = true
            indexRevision++
            if (cacheDir.exists() && cacheDir.isDirectory) {
                cacheDir.listFiles()?.forEach { file ->
                    runCatching { file.delete() }
                }
            }
        }
    }

    // ═══ Private Helpers ═══

    private fun parseCachedContent(
        raw: String,
        format: CachedLyricFormat,
        trackDurationMs: Long
    ): LyricDocument? {
        return when (format) {
            CachedLyricFormat.TTML -> TtmlLyricsParser.parse(raw, LyricSource.LOCAL_CACHE, trackDurationMs)
            CachedLyricFormat.YAML -> YamlLyricsParser.parse(raw, LyricSource.LOCAL_CACHE, trackDurationMs)
            CachedLyricFormat.LRC -> LrcLyricsParser.parseLrcOrPlain(raw, LyricSource.LOCAL_CACHE, trackDurationMs)
            CachedLyricFormat.PLAIN -> LrcLyricsParser.parsePlainText(raw, LyricSource.LOCAL_CACHE)
        }
    }

    private fun removeEntry(key: String) {
        val (snapshot, revision) = synchronized(lock) {
            ensureLoadedLocked()
            val removed = entries.remove(key)
            if (removed?.fileName != null) {
                runCatching { File(cacheDir, removed.fileName).delete() }
            }
            entries.toMap() to ++indexRevision
        }
        persistIndexSnapshot(snapshot, revision)
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val indexFile = File(cacheDir, CACHE_INDEX_FILE_NAME)
        if (!indexFile.exists() || !indexFile.isFile) return
        val payload = runCatching {
            val raw = indexFile.readText(Charsets.UTF_8)
            json.decodeFromString(LyricsCacheIndexPayload.serializer(), raw)
        }.getOrNull() ?: return
        entries.clear()
        entries.putAll(payload.entries)
    }

    private fun persistIndexSnapshot(
        snapshot: Map<String, LyricsCacheIndexEntry>,
        revision: Long
    ) {
        synchronized(persistLock) {
            // Skip obsolete snapshots already superseded by a newer mutation
            val latestRevision = synchronized(lock) { indexRevision }
            if (revision < latestRevision) return

            if (!cacheDir.exists()) cacheDir.mkdirs()
            val indexFile = File(cacheDir, CACHE_INDEX_FILE_NAME)
            val tmpFile = File(cacheDir, CACHE_INDEX_TMP_NAME)
            runCatching {
                val encoded = json.encodeToString(LyricsCacheIndexPayload(snapshot))
                tmpFile.writeText(encoded, Charsets.UTF_8)
                if (indexFile.exists()) indexFile.delete()
                if (!tmpFile.renameTo(indexFile)) {
                    indexFile.writeText(encoded, Charsets.UTF_8)
                    tmpFile.delete()
                }
            }
        }
    }

    private fun normalizeToken(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace(MULTI_SPACE_REGEX, " ")

    companion object {
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
