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
package com.quandot.musicplayer.core.database.lyrics

// External SDK / Jetpack / third-party libraries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Locale

// Internal modules
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.network.lyrics.CachedLyricFormat
import com.quandot.musicplayer.core.network.lyrics.LrcLibDataSource
import com.quandot.musicplayer.core.network.lyrics.LyricsTrackQuery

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
internal data class LyricsCacheMetadataDto(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val providerName: String? = null,
    val providerUrl: String? = null,
    val submitterName: String? = null,
    val submitterUrl: String? = null
)

@Serializable
internal data class LyricsCacheIndexEntry(
    val key: String,
    val status: String,
    val format: String? = null,
    val fileName: String? = null,
    val fetchedAtMs: Long,
    val metadata: LyricsCacheMetadataDto? = null,
    val userSelected: Boolean = false,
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
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val persistDebounceMs: Long = 0L,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    private val lock = Any()
    private val persistLock = Any()
    private val persistScope by lazy { CoroutineScope(SupervisorJob() + AppDispatchers.ioWorker) }
    private var persistJob: Job? = null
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
     * Returns the cached [LyricDocument] only when the user explicitly selected it for [query]
     * (e.g. via cycling providers/candidates), so explicit user choices take precedence over
     * embedded or sidecar lyrics across app restarts.
     */
    fun lookupUserSelected(query: LyricsTrackQuery): LyricDocument? {
        val key = computeCacheKey(query)
        val isSelected = synchronized(lock) {
            ensureLoadedLocked()
            val entry = entries[key]
            entry != null && entry.userSelected && entry.status == CacheRecordStatus.FOUND.name
        }
        if (!isSelected) return null
        return (lookup(query, allowNegativeCache = false) as? CachedLookupResult.Hit)?.document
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
                    val mergedMeta = mergeMetadata(doc.metadata, entry.metadata?.toLyricMetadata())
                    val withMeta = if (mergedMeta != doc.metadata) doc.copy(metadata = mergedMeta) else doc
                    if (format != CachedLyricFormat.PLAIN && !withMeta.isSynced) {
                        val staticDoc = withMeta.normalizedStatic()
                        migrateLegacyStaticEntry(key, fileName, staticDoc, entry.fetchedAtMs)
                        CachedLookupResult.Hit(staticDoc)
                    } else {
                        CachedLookupResult.Hit(withMeta)
                    }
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
     * Dynamic payloads whose lines share uniform/static timings are normalized to static format
     * while preserving attribution metadata (such as LyricsPlus credits) in the index.
     */
    fun putFound(
        query: LyricsTrackQuery,
        rawContent: String,
        format: CachedLyricFormat,
        metadata: LyricMetadata? = null,
        userSelected: Boolean = false,
        flushImmediately: Boolean = false,
    ) {
        if (rawContent.isBlank()) return
        val key = computeCacheKey(query)
        val (effectiveContent, effectiveFormat, effectiveMeta) = normalizeForCache(
            rawContent = rawContent,
            format = format,
            trackDurationMs = query.durationMs,
            explicitMetadata = metadata
        )
        val fileName = "$key.${effectiveFormat.extension}"
        if (!cacheDir.exists()) cacheDir.mkdirs()
        writeCacheFileAtomic(fileName, effectiveContent)

        val (oldFileName, snapshot, revision) = synchronized(lock) {
            ensureLoadedLocked()
            val prevFileName = entries[key]?.fileName?.takeIf { it.isNotBlank() && it != fileName }
            entries[key] = LyricsCacheIndexEntry(
                key = key,
                status = CacheRecordStatus.FOUND.name,
                format = effectiveFormat.name,
                fileName = fileName,
                fetchedAtMs = clockMs(),
                metadata = effectiveMeta?.toCacheDto(),
                userSelected = userSelected,
            )
            Triple(prevFileName, entries.toMap(), ++indexRevision)
        }
        if (oldFileName != null) {
            runCatching { File(cacheDir, oldFileName).delete() }
        }
        if (flushImmediately || userSelected) {
            persistJob?.cancel()
            persistJob = null
            persistIndexSnapshot(snapshot, revision)
        } else {
            schedulePersistIndexSnapshot(snapshot, revision)
        }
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
        val (oldFileName, snapshot, revision) = synchronized(lock) {
            ensureLoadedLocked()
            val prevFileName = entries[key]?.fileName?.takeIf { it.isNotBlank() }
            entries[key] = LyricsCacheIndexEntry(
                key = key,
                status = status.name,
                format = null,
                fileName = null,
                fetchedAtMs = clockMs()
            )
            Triple(prevFileName, entries.toMap(), ++indexRevision)
        }
        if (oldFileName != null) {
            runCatching { File(cacheDir, oldFileName).delete() }
        }
        schedulePersistIndexSnapshot(snapshot, revision)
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
        persistJob?.cancel()
        persistJob = null
        synchronized(lock) {
            entries.clear()
            loaded = true
            indexRevision++
        }
        if (cacheDir.exists() && cacheDir.isDirectory) {
            cacheDir.listFiles()?.forEach { file ->
                runCatching { file.delete() }
            }
        }
    }

    // ═══ Private Helpers ═══

    private fun normalizeForCache(
        rawContent: String,
        format: CachedLyricFormat,
        trackDurationMs: Long,
        explicitMetadata: LyricMetadata?
    ): Triple<String, CachedLyricFormat, LyricMetadata?> {
        if (format == CachedLyricFormat.PLAIN) {
            return Triple(rawContent, CachedLyricFormat.PLAIN, explicitMetadata)
        }
        val parsed = parseCachedContent(rawContent, format, trackDurationMs)
            ?: return Triple(rawContent, format, explicitMetadata)
        if (parsed.isEmpty) return Triple(rawContent, format, explicitMetadata)
        val mergedMeta = mergeMetadata(explicitMetadata, parsed.metadata)
        if (parsed.isSynced) return Triple(rawContent, format, mergedMeta)

        val staticDoc = parsed.normalizedStatic().copy(metadata = mergedMeta)
        val (staticPayload, staticFormat) = serializeStaticDocument(staticDoc)
        return Triple(staticPayload, staticFormat, mergedMeta)
    }

    private fun serializeStaticDocument(doc: LyricDocument): Pair<String, CachedLyricFormat> {
        val hasRichLineText = doc.lines.any {
            !it.translation.isNullOrBlank() || !it.romanization.isNullOrBlank()
        }
        return if (!hasRichLineText) {
            doc.lines.joinToString("\n") { it.text } to CachedLyricFormat.PLAIN
        } else {
            YamlLyricsParser.encode(doc, includeTimings = false) to CachedLyricFormat.YAML
        }
    }

    private fun migrateLegacyStaticEntry(
        key: String,
        expectedFileName: String?,
        staticDoc: LyricDocument,
        fetchedAtMs: Long
    ) {
        val (staticPayload, staticFormat) = serializeStaticDocument(staticDoc)
        val newFileName = "$key.${staticFormat.extension}"
        if (!cacheDir.exists()) cacheDir.mkdirs()
        writeCacheFileAtomic(newFileName, staticPayload)

        val pendingPersist = synchronized(lock) {
            val current = entries[key]
            if (current == null || current.fileName != expectedFileName) {
                null
            } else {
                entries[key] = LyricsCacheIndexEntry(
                    key = key,
                    status = CacheRecordStatus.FOUND.name,
                    format = staticFormat.name,
                    fileName = newFileName,
                    fetchedAtMs = fetchedAtMs,
                    metadata = staticDoc.metadata?.toCacheDto(),
                    userSelected = current.userSelected,
                )
                entries.toMap() to ++indexRevision
            }
        }
        if (pendingPersist != null) {
            if (!expectedFileName.isNullOrBlank() && expectedFileName != newFileName) {
                runCatching { File(cacheDir, expectedFileName).delete() }
            }
            schedulePersistIndexSnapshot(pendingPersist.first, pendingPersist.second)
        }
    }

    private fun writeCacheFileAtomic(fileName: String, content: String) {
        val target = File(cacheDir, fileName)
        val tmp = File(cacheDir, "$fileName.tmp")
        runCatching {
            tmp.writeText(content, Charsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun mergeMetadata(primary: LyricMetadata?, fallback: LyricMetadata?): LyricMetadata? {
        if (primary == null) return fallback
        if (fallback == null) return primary
        return LyricMetadata(
            title = primary.title ?: fallback.title,
            artist = primary.artist ?: fallback.artist,
            album = primary.album ?: fallback.album,
            songParts = primary.songParts.ifEmpty { fallback.songParts },
            providerName = primary.providerName ?: fallback.providerName,
            providerUrl = primary.providerUrl ?: fallback.providerUrl,
            submitterName = primary.submitterName ?: fallback.submitterName,
            submitterUrl = primary.submitterUrl ?: fallback.submitterUrl
        )
    }

    private fun LyricMetadata.toCacheDto(): LyricsCacheMetadataDto? {
        val hasAny = !title.isNullOrBlank() ||
            !artist.isNullOrBlank() ||
            !album.isNullOrBlank() ||
            !providerName.isNullOrBlank() ||
            !providerUrl.isNullOrBlank() ||
            !submitterName.isNullOrBlank() ||
            !submitterUrl.isNullOrBlank()
        if (!hasAny) return null
        return LyricsCacheMetadataDto(
            title = title,
            artist = artist,
            album = album,
            providerName = providerName,
            providerUrl = providerUrl,
            submitterName = submitterName,
            submitterUrl = submitterUrl
        )
    }

    private fun LyricsCacheMetadataDto.toLyricMetadata(): LyricMetadata? {
        val hasAny = !title.isNullOrBlank() ||
            !artist.isNullOrBlank() ||
            !album.isNullOrBlank() ||
            !providerName.isNullOrBlank() ||
            !providerUrl.isNullOrBlank() ||
            !submitterName.isNullOrBlank() ||
            !submitterUrl.isNullOrBlank()
        if (!hasAny) return null
        return LyricMetadata(
            title = title,
            artist = artist,
            album = album,
            providerName = providerName,
            providerUrl = providerUrl,
            submitterName = submitterName,
            submitterUrl = submitterUrl
        )
    }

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
        val (removedFile, snapshot, revision) = synchronized(lock) {
            ensureLoadedLocked()
            val removed = entries.remove(key)
            Triple(removed?.fileName, entries.toMap(), ++indexRevision)
        }
        if (removedFile != null) {
            runCatching { File(cacheDir, removedFile).delete() }
        }
        schedulePersistIndexSnapshot(snapshot, revision)
    }

    private fun schedulePersistIndexSnapshot(
        snapshot: Map<String, LyricsCacheIndexEntry>,
        revision: Long,
    ) {
        if (persistDebounceMs <= 0L) {
            persistIndexSnapshot(snapshot, revision)
            return
        }
        persistJob?.cancel()
        persistJob = persistScope.launch {
            delay(persistDebounceMs)
            persistIndexSnapshot(snapshot, revision)
        }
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
