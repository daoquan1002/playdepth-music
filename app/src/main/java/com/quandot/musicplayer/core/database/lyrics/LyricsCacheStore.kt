/** LyricsCacheStore — Persistent disk cache and negative-cache index for fetched lyrics. */
package com.quandot.musicplayer.core.database.lyrics

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.network.lyrics.CachedLyricFormat
import com.quandot.musicplayer.core.network.lyrics.LyricsTrackQuery

// ═══ Constants & Cache Contracts ═══
private const val CACHE_INDEX_FILE_NAME = "lyrics_cache_index.json"
private const val CACHE_INDEX_TMP_NAME = "lyrics_cache_index.json.tmp"
private const val NEGATIVE_TTL_NOT_FOUND_MS = 14L * 24L * 60L * 60L * 1000L
private const val NEGATIVE_TTL_INSTRUMENTAL_MS = 30L * 24L * 60L * 60L * 1000L
private val LCS_MULTI_SPACE_REGEX = Regex("""\s+""")
private val HEX_CHARS = "0123456789abcdef".toCharArray()

private enum class CacheRecordStatus { FOUND, INSTRUMENTAL, NOT_FOUND }

@Serializable
private data class LyricsCacheMetadataDto(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val providerName: String? = null,
    val providerUrl: String? = null,
    val submitterName: String? = null,
    val submitterUrl: String? = null,
) {
    fun toLyricMetadata(): LyricMetadata? =
        if (listOf(title, artist, album, providerName, providerUrl, submitterName, submitterUrl).any { !it.isNullOrBlank() }) {
            LyricMetadata(title = title, artist = artist, album = album, providerName = providerName, providerUrl = providerUrl, submitterName = submitterName, submitterUrl = submitterUrl)
        } else {
            null
        }
}

@Serializable
private data class LyricsCacheIndexEntry(
    val key: String,
    val status: String,
    val format: String? = null,
    val fileName: String? = null,
    val fetchedAtMs: Long,
    val metadata: LyricsCacheMetadataDto? = null,
    val userSelected: Boolean = false,
)

@Serializable
private data class LyricsCacheIndexPayload(val entries: Map<String, LyricsCacheIndexEntry> = emptyMap())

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
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val lock = Any()
    private val persistLock = Any()
    private val persistScope by lazy {
        CoroutineScope(
            SupervisorJob() + AppDispatchers.ioWorker + CoroutineExceptionHandler { _, t ->
                PDLog.e(PDLog.SCANNER, "LYRICS_CACHE_PERSIST_ERR", "err=${t.message}", t)
            },
        )
    }

    @Volatile
    private var persistJob: Job? = null
    private var loaded = false
    private var indexRevision = 0L
    private val entries = HashMap<String, LyricsCacheIndexEntry>()

    // ═══ Public Cache API ═══
    internal fun currentTimeMs(): Long = clockMs()

    fun computeCacheKey(query: LyricsTrackQuery): String {
        val normArtist = if (isUnknownArtistName(query.artist)) "" else normalizeToken(query.artist)
        val normTitle = normalizeToken(query.title)
        val normAlbum = if (isUnknownAlbumName(query.album)) "" else normalizeToken(query.album)
        val durationSec = (query.durationMs / 1000L).coerceAtLeast(0L)
        val digest = MessageDigest.getInstance("SHA-256").digest("$normArtist|$normTitle|$normAlbum|$durationSec".toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append(HEX_CHARS[v ushr 4]).append(HEX_CHARS[v and 0x0F])
            }
        }
    }

    fun lookupUserSelected(query: LyricsTrackQuery): LyricDocument? {
        val key = computeCacheKey(query)
        val isSelected = synchronized(lock) {
            ensureLoadedLocked()
            val entry = entries[key]
            (entry != null) && entry.userSelected && (entry.status == CacheRecordStatus.FOUND.name)
        }
        if (!isSelected) return null
        return (lookup(query, allowNegativeCache = false) as? CachedLookupResult.Hit)?.document
    }

    fun lookup(query: LyricsTrackQuery, allowNegativeCache: Boolean = true): CachedLookupResult {
        val key = computeCacheKey(query)
        val now = clockMs()
        val entry = synchronized(lock) { ensureLoadedLocked(); entries[key] } ?: return CachedLookupResult.Miss
        return when (entry.status) {
            CacheRecordStatus.FOUND.name -> {
                val fileName = entry.fileName
                val format = entry.format?.let { runCatching { CachedLyricFormat.valueOf(it) }.getOrNull() }
                val file = fileName?.takeIf { it.isNotBlank() }?.let { File(cacheDir, it) }
                val raw = if ((file != null) && file.exists() && file.isFile && (format != null)) runCatching { file.readText(Charsets.UTF_8) }.getOrNull() else null
                val doc = if (!raw.isNullOrBlank() && (format != null)) parseCachedContent(raw, format, query.durationMs) else null
                if ((doc == null) || doc.isEmpty) {
                    removeEntry(key)
                    return CachedLookupResult.Miss
                }
                val mergedMeta = mergeMetadata(doc.metadata, entry.metadata?.toLyricMetadata())
                val withMeta = if (mergedMeta != doc.metadata) doc.copy(metadata = mergedMeta) else doc
                if ((format != CachedLyricFormat.PLAIN) && !withMeta.isSynced) {
                    val staticDoc = withMeta.normalizedStatic()
                    migrateLegacyStaticEntry(key, fileName, staticDoc, entry.fetchedAtMs)
                    CachedLookupResult.Hit(staticDoc)
                } else {
                    CachedLookupResult.Hit(withMeta)
                }
            }
            CacheRecordStatus.INSTRUMENTAL.name -> when {
                !allowNegativeCache -> CachedLookupResult.Miss
                (now - entry.fetchedAtMs) > NEGATIVE_TTL_INSTRUMENTAL_MS -> { removeEntry(key); CachedLookupResult.Miss }
                else -> CachedLookupResult.Hit(LyricDocument(emptyList(), LyricSource.LOCAL_CACHE, isWordSynced = false, isInstrumental = true))
            }
            CacheRecordStatus.NOT_FOUND.name -> when {
                !allowNegativeCache -> CachedLookupResult.Miss
                (now - entry.fetchedAtMs) > NEGATIVE_TTL_NOT_FOUND_MS -> { removeEntry(key); CachedLookupResult.Miss }
                else -> CachedLookupResult.NegativeNotFound
            }
            else -> { removeEntry(key); CachedLookupResult.Miss }
        }
    }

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
        val (effectiveContent, effectiveFormat, effectiveMeta) = normalizeForCache(rawContent, format, query.durationMs, metadata)
        val fileName = "$key.${effectiveFormat.extension}"
        if (!cacheDir.exists()) cacheDir.mkdirs()
        writeCacheFileAtomic(fileName, effectiveContent)

        val (oldFileName, snapshot, revision) = synchronized(lock) {
            ensureLoadedLocked()
            val prevFileName = entries[key]?.fileName?.takeIf { it.isNotBlank() && (it != fileName) }
            entries[key] = LyricsCacheIndexEntry(
                key = key, status = CacheRecordStatus.FOUND.name, format = effectiveFormat.name, fileName = fileName,
                fetchedAtMs = clockMs(), metadata = effectiveMeta?.toCacheDto(), userSelected = userSelected,
            )
            Triple(prevFileName, entries.toMap(), ++indexRevision)
        }
        if (oldFileName != null) runCatching { File(cacheDir, oldFileName).delete() }
        if (flushImmediately || userSelected) {
            synchronized(lock) { persistJob.also { persistJob = null } }?.cancel()
            persistIndexSnapshot(snapshot, revision)
        } else {
            schedulePersistIndexSnapshot(snapshot, revision)
        }
    }

    fun putNotFound(query: LyricsTrackQuery) = putNegativeStatus(query, CacheRecordStatus.NOT_FOUND)
    fun putInstrumental(query: LyricsTrackQuery) = putNegativeStatus(query, CacheRecordStatus.INSTRUMENTAL)

    fun getCacheSizeBytes(): Long {
        if (!cacheDir.exists() || !cacheDir.isDirectory) return 0L
        return cacheDir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    }

    fun clearNegativeNotFoundEntries() {
        val pendingPersist = synchronized(lock) {
            ensureLoadedLocked()
            val toRemove = entries.values.filter { it.status == CacheRecordStatus.NOT_FOUND.name }.map { it.key }
            if (toRemove.isNotEmpty()) {
                toRemove.forEach(entries::remove)
                entries.toMap() to ++indexRevision
            } else null
        }
        if (pendingPersist != null) persistIndexSnapshot(pendingPersist.first, pendingPersist.second)
    }

    fun clearAll() {
        val jobToCancel = synchronized(lock) {
            persistJob.also {
                persistJob = null
                entries.clear()
                loaded = true
                indexRevision++
            }
        }
        jobToCancel?.cancel()
        if (cacheDir.exists() && cacheDir.isDirectory) cacheDir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    // ═══ Internal Index & Serialization Helpers ═══
    private fun putNegativeStatus(query: LyricsTrackQuery, status: CacheRecordStatus) {
        val key = computeCacheKey(query)
        val (oldFileName, snapshot, revision) = synchronized(lock) {
            ensureLoadedLocked()
            val prevFileName = entries[key]?.fileName?.takeIf { it.isNotBlank() }
            entries[key] = LyricsCacheIndexEntry(key = key, status = status.name, fetchedAtMs = clockMs())
            Triple(prevFileName, entries.toMap(), ++indexRevision)
        }
        if (oldFileName != null) runCatching { File(cacheDir, oldFileName).delete() }
        schedulePersistIndexSnapshot(snapshot, revision)
    }

    private fun normalizeForCache(
        rawContent: String,
        format: CachedLyricFormat,
        trackDurationMs: Long,
        explicitMetadata: LyricMetadata?,
    ): Triple<String, CachedLyricFormat, LyricMetadata?> {
        if (format == CachedLyricFormat.PLAIN) return Triple(rawContent, CachedLyricFormat.PLAIN, explicitMetadata)
        val parsed = parseCachedContent(rawContent, format, trackDurationMs) ?: return Triple(rawContent, format, explicitMetadata)
        if (parsed.isEmpty) return Triple(rawContent, format, explicitMetadata)
        val mergedMeta = mergeMetadata(explicitMetadata, parsed.metadata)
        if (parsed.isSynced) return Triple(rawContent, format, mergedMeta)
        val (payload, staticFormat) = serializeStaticDocument(parsed.normalizedStatic().copy(metadata = mergedMeta))
        return Triple(payload, staticFormat, mergedMeta)
    }

    private fun serializeStaticDocument(doc: LyricDocument): Pair<String, CachedLyricFormat> =
        if (doc.lines.none { !it.translation.isNullOrBlank() || !it.romanization.isNullOrBlank() }) {
            doc.lines.joinToString("\n") { it.text } to CachedLyricFormat.PLAIN
        } else {
            YamlLyricsParser.encode(doc, includeTimings = false) to CachedLyricFormat.YAML
        }

    private fun migrateLegacyStaticEntry(key: String, expectedFileName: String?, staticDoc: LyricDocument, fetchedAtMs: Long) {
        val (staticPayload, staticFormat) = serializeStaticDocument(staticDoc)
        val newFileName = "$key.${staticFormat.extension}"
        if (!cacheDir.exists()) cacheDir.mkdirs()
        writeCacheFileAtomic(newFileName, staticPayload)
        val pendingPersist = synchronized(lock) {
            val current = entries[key]
            if ((current == null) || (current.fileName != expectedFileName)) {
                null
            } else {
                entries[key] = LyricsCacheIndexEntry(
                    key = key, status = CacheRecordStatus.FOUND.name, format = staticFormat.name, fileName = newFileName,
                    fetchedAtMs = fetchedAtMs, metadata = staticDoc.metadata?.toCacheDto(), userSelected = current.userSelected,
                )
                entries.toMap() to ++indexRevision
            }
        } ?: return
        if (!expectedFileName.isNullOrBlank() && (expectedFileName != newFileName)) runCatching { File(cacheDir, expectedFileName).delete() }
        schedulePersistIndexSnapshot(pendingPersist.first, pendingPersist.second)
    }

    private fun writeCacheFileAtomic(fileName: String, content: String) {
        runCatching { atomicReplaceFile(File(cacheDir, "$fileName.tmp"), File(cacheDir, fileName), content) }
    }

    private fun mergeMetadata(primary: LyricMetadata?, fallback: LyricMetadata?): LyricMetadata? = when {
        primary == null -> fallback
        fallback == null -> primary
        else -> LyricMetadata(
            title = primary.title ?: fallback.title,
            artist = primary.artist ?: fallback.artist,
            album = primary.album ?: fallback.album,
            songParts = primary.songParts.ifEmpty { fallback.songParts },
            providerName = primary.providerName ?: fallback.providerName,
            providerUrl = primary.providerUrl ?: fallback.providerUrl,
            submitterName = primary.submitterName ?: fallback.submitterName,
            submitterUrl = primary.submitterUrl ?: fallback.submitterUrl,
        )
    }

    private fun parseCachedContent(raw: String, format: CachedLyricFormat, trackDurationMs: Long): LyricDocument? = when (format) {
        CachedLyricFormat.TTML -> TtmlLyricsParser.parse(raw, LyricSource.LOCAL_CACHE, trackDurationMs)
        CachedLyricFormat.YAML -> YamlLyricsParser.parse(raw, LyricSource.LOCAL_CACHE, trackDurationMs)
        CachedLyricFormat.LRC -> LrcLyricsParser.parseLrcOrPlain(raw, LyricSource.LOCAL_CACHE, trackDurationMs)
        CachedLyricFormat.PLAIN -> LrcLyricsParser.parsePlainText(raw, LyricSource.LOCAL_CACHE)
    }

    private fun removeEntry(key: String) {
        val (removedFile, snapshot, revision) = synchronized(lock) {
            ensureLoadedLocked()
            Triple(entries.remove(key)?.fileName, entries.toMap(), ++indexRevision)
        }
        if (removedFile != null) runCatching { File(cacheDir, removedFile).delete() }
        schedulePersistIndexSnapshot(snapshot, revision)
    }

    private fun schedulePersistIndexSnapshot(snapshot: Map<String, LyricsCacheIndexEntry>, revision: Long) {
        if (persistDebounceMs <= 0L) {
            persistIndexSnapshot(snapshot, revision)
            return
        }
        synchronized(lock) {
            persistJob?.cancel()
            persistJob = persistScope.launch {
                delay(persistDebounceMs)
                persistIndexSnapshot(snapshot, revision)
            }
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val indexFile = File(cacheDir, CACHE_INDEX_FILE_NAME)
        if (!indexFile.exists() || !indexFile.isFile) return
        val payload = runCatching { json.decodeFromString(LyricsCacheIndexPayload.serializer(), indexFile.readText(Charsets.UTF_8)) }.getOrNull() ?: return
        entries.clear()
        entries.putAll(payload.entries)
    }

    private fun persistIndexSnapshot(snapshot: Map<String, LyricsCacheIndexEntry>, revision: Long) {
        synchronized(persistLock) {
            if (revision < synchronized(lock) { indexRevision }) return
            if (!cacheDir.exists()) cacheDir.mkdirs()
            runCatching { atomicReplaceFile(File(cacheDir, CACHE_INDEX_TMP_NAME), File(cacheDir, CACHE_INDEX_FILE_NAME), json.encodeToString(LyricsCacheIndexPayload(snapshot))) }
        }
    }

    private fun normalizeToken(raw: String): String = raw.trim().lowercase(Locale.ROOT).replace(LCS_MULTI_SPACE_REGEX, " ")

    private fun LyricMetadata.toCacheDto(): LyricsCacheMetadataDto? =
        if (listOf(title, artist, album, providerName, providerUrl, submitterName, submitterUrl).any { !it.isNullOrBlank() }) {
            LyricsCacheMetadataDto(title, artist, album, providerName, providerUrl, submitterName, submitterUrl)
        } else {
            null
        }
}

private fun atomicReplaceFile(tmp: File, target: File, content: String) {
    tmp.writeText(content, Charsets.UTF_8)
    val atomicMoved = try {
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        true
    } catch (ignored: AtomicMoveNotSupportedException) { false }
    catch (ignored: IOException) { false }
    catch (ignored: SecurityException) { false }
    catch (ignored: UnsupportedOperationException) { false }
    if (atomicMoved) return

    val moved = try {
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        true
    } catch (ignored: IOException) { false }
    catch (ignored: SecurityException) { false }
    if (!moved && !tmp.renameTo(target)) {
        target.writeText(content, Charsets.UTF_8)
        tmp.delete()
    }
}
