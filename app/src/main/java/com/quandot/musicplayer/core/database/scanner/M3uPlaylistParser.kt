/** M3uPlaylistParser — Pure M3U/M3U8 parser, library track matcher, and incremental sync decision engine. */
package com.quandot.musicplayer.core.database.scanner

import android.net.Uri
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale

import com.quandot.musicplayer.core.database.M3uPlaylistSyncRecord
import com.quandot.musicplayer.core.model.Song

// ═══ Constants & Contracts ═══
internal const val MAX_M3U_FILE_BYTES: Int = 4 * 1024 * 1024
private const val UTF8_BOM: Char = '\uFEFF'
private const val MIN_SUFFIX_SEGMENTS: Int = 2
private const val MAX_SUFFIX_SEGMENTS: Int = 5

internal val SUPPORTED_M3U_MIMES: Set<String> = setOf(
    "audio/x-mpegurl",
    "audio/mpegurl",
    "application/vnd.apple.mpegurl",
    "application/x-mpegurl",
)

private val REMOTE_STREAM_PREFIXES = listOf(
    "http://", "https://", "rtsp://", "rtmp://", "mms://", "udp://",
)

internal data class ParsedM3uPlaylist(
    val title: String,
    val entries: List<String>,
    val contentHash: String,
)

internal enum class M3uSyncAction {
    NO_OP,
    CREATE,
    UPDATE,
    DELETE,
}

// ═══ M3U / M3U8 Parser ═══

/** Parses `.m3u` or `.m3u8` bytes into a normalized title, raw entry list, and SHA-256 content hash. */
internal fun parseM3uBytes(
    rawBytes: ByteArray,
    fileDisplayName: String,
    preferUtf8: Boolean = true,
): ParsedM3uPlaylist {
    val fallbackTitle = fileDisplayName
        .replace('\\', '/')
        .substringAfterLast('/')
        .substringBeforeLast('.')
        .trim()
        .ifBlank { "Playlist" }
    if (rawBytes.isEmpty()) {
        return ParsedM3uPlaylist(title = fallbackTitle, entries = emptyList(), contentHash = computeSha256Hex(rawBytes))
    }

    val text = decodeM3uText(rawBytes, preferUtf8)
    var directiveTitle: String? = null
    val entries = ArrayList<String>()

    for (rawLine in text.lineSequence()) {
        val trimmed = rawLine.trimStart(UTF8_BOM).trim()
        if (trimmed.isEmpty()) continue
        if (trimmed.startsWith("#")) {
            if (trimmed.startsWith("#PLAYLIST:", ignoreCase = true)) {
                val parsedName = trimmed.substringAfter(':').trim()
                if (parsedName.isNotEmpty()) directiveTitle = parsedName
            }
            continue
        }
        val cleaned = stripSurroundingQuotes(trimmed).trim()
        if (cleaned.isEmpty() || isRemoteStreamEntry(cleaned)) continue
        entries.add(cleaned)
    }

    return ParsedM3uPlaylist(
        title = directiveTitle ?: fallbackTitle,
        entries = entries,
        contentHash = computeSha256Hex(rawBytes),
    )
}

internal fun computeSha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val sb = StringBuilder(digest.size * 2)
    for (b in digest) {
        val v = b.toInt() and 0xFF
        if (v < 0x10) sb.append('0')
        sb.append(v.toString(16))
    }
    return sb.toString()
}

private fun decodeM3uText(rawBytes: ByteArray, preferUtf8: Boolean): String {
    if ((rawBytes.size >= 3) && (rawBytes[0] == 0xEF.toByte()) && (rawBytes[1] == 0xBB.toByte()) && (rawBytes[2] == 0xBF.toByte())) {
        return String(rawBytes, 3, rawBytes.size - 3, Charsets.UTF_8)
    }
    if ((rawBytes.size >= 2) && (rawBytes[0] == 0xFF.toByte()) && (rawBytes[1] == 0xFE.toByte())) {
        return String(rawBytes, 2, rawBytes.size - 2, Charsets.UTF_16LE)
    }
    if ((rawBytes.size >= 2) && (rawBytes[0] == 0xFE.toByte()) && (rawBytes[1] == 0xFF.toByte())) {
        return String(rawBytes, 2, rawBytes.size - 2, Charsets.UTF_16BE)
    }
    if (preferUtf8) {
        val utf8Decoded = runCatching {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(rawBytes)).toString()
        }.getOrNull()
        if (utf8Decoded != null) return utf8Decoded
    }
    val legacyCharset = runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
    return String(rawBytes, legacyCharset)
}

private fun stripSurroundingQuotes(value: String): String {
    if ((value.length >= 2) && (value.first() == '"') && (value.last() == '"')) {
        return value.substring(1, value.length - 1)
    }
    return value
}

private fun isRemoteStreamEntry(entry: String): Boolean {
    val lower = entry.lowercase(Locale.ROOT)
    return REMOTE_STREAM_PREFIXES.any { lower.startsWith(it) }
}

// ═══ Path Normalization & Library Track Matcher ═══

/** Resolves relative `.m3u` entries, `file://` URIs, and Windows path separators cleanly without disk I/O. */
internal fun resolveM3uEntryPath(rawEntry: String, playlistParentDir: String?): String {
    var cleaned = rawEntry.trim()
    if (cleaned.startsWith("file://", ignoreCase = true)) {
        cleaned = cleaned.substring(7)
        if (cleaned.startsWith("localhost/", ignoreCase = true)) {
            cleaned = cleaned.substring(9)
        }
        cleaned = decodePercentEncoding(cleaned)
    }
    cleaned = cleaned.replace('\\', '/')
    if ((cleaned.length >= 2) && cleaned[0].isLetter() && (cleaned[1] == ':')) {
        cleaned = cleaned.substring(2)
    }

    val isAbsolute = cleaned.startsWith("/")
    val combined = if (!isAbsolute && !playlistParentDir.isNullOrBlank()) {
        "${normalizePathKey(playlistParentDir)}/$cleaned"
    } else {
        cleaned
    }
    return collapsePathSegments(combined, preserveLeadingSlash = combined.startsWith("/"))
}

internal fun decodePercentEncoding(input: String): String {
    if ('%' !in input) return input
    val out = ArrayList<Byte>(input.length)
    var i = 0
    while (i < input.length) {
        val ch = input[i]
        if ((ch == '%') && ((i + 2) < input.length)) {
            val hi = Character.digit(input[i + 1], 16)
            val lo = Character.digit(input[i + 2], 16)
            if ((hi >= 0) && (lo >= 0)) {
                out.add(((hi shl 4) or lo).toByte())
                i += 3
                continue
            }
        }
        val charBytes = ch.toString().toByteArray(Charsets.UTF_8)
        for (b in charBytes) out.add(b)
        i++
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}

private fun collapsePathSegments(rawPath: String, preserveLeadingSlash: Boolean): String {
    val parts = rawPath.split('/')
    val stack = ArrayList<String>(parts.size)
    for (part in parts) {
        if (part.isEmpty() || (part == ".")) continue
        if (part == "..") {
            if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
            continue
        }
        stack.add(part)
    }
    val joined = stack.joinToString("/")
    return if (preserveLeadingSlash) "/$joined" else joined
}

internal data class M3uTrackRef(
    val id: Long,
    val path: String,
    val contentUriStr: String = "",
)

internal class M3uSongMatcher(tracks: List<M3uTrackRef>) {
    private val byExactPathLower = HashMap<String, M3uTrackRef>(tracks.size)
    private val byContentUri = HashMap<String, M3uTrackRef>(tracks.size)
    private val bySuffixUnique = HashMap<String, M3uTrackRef?>(tracks.size * 2)
    private val byFileNameUnique = HashMap<String, M3uTrackRef?>(tracks.size)

    init {
        for (track in tracks) {
            if (track.contentUriStr.isNotBlank()) {
                byContentUri.putIfAbsent(track.contentUriStr, track)
            }
            val normPath = normalizePathKey(track.path)
            if (normPath.isNotBlank()) {
                val lowerPath = normPath.lowercase(Locale.ROOT)
                byExactPathLower.putIfAbsent(lowerPath, track)
                indexSuffixes(lowerPath, track)
            }
        }
    }

    companion object {
        fun fromSongs(songs: List<Song>): M3uSongMatcher = M3uSongMatcher(
            songs.map { song ->
                val uriStr = if (song.contentUri != Uri.EMPTY) song.contentUri.toString() else ""
                M3uTrackRef(id = song.id, path = song.path, contentUriStr = uriStr)
            },
        )
    }

    fun matchEntries(entries: List<String>, playlistFilePath: String?): List<Long> {
        if (entries.isEmpty()) return emptyList()
        val parentDir = playlistFilePath
            ?.takeIf { it.isNotBlank() }
            ?.let { normalizePathKey(it).substringBeforeLast('/', "") }
            ?.takeIf { it.isNotBlank() }
        val matchedIds = LinkedHashSet<Long>(entries.size)

        for (rawEntry in entries) {
            val matched = findMatch(rawEntry, parentDir) ?: continue
            matchedIds.add(matched.id)
        }
        return matchedIds.toList()
    }

    private fun findMatch(rawEntry: String, parentDir: String?): M3uTrackRef? {
        byContentUri[rawEntry]?.let { return it }

        val resolvedLower = resolveM3uEntryPath(rawEntry, parentDir).lowercase(Locale.ROOT)
        byExactPathLower[resolvedLower]?.let { return it }

        val rawCollapsedLower = resolveM3uEntryPath(rawEntry, playlistParentDir = null).lowercase(Locale.ROOT)
        byExactPathLower[rawCollapsedLower]?.let { return it }

        if ('%' in resolvedLower) {
            byExactPathLower[decodePercentEncoding(resolvedLower)]?.let { return it }
        }
        if ('%' in rawCollapsedLower) {
            byExactPathLower[decodePercentEncoding(rawCollapsedLower)]?.let { return it }
        }

        val suffixSource = decodePercentEncoding(rawCollapsedLower)
        val segments = suffixSource.split('/').filter { it.isNotEmpty() }
        val maxSeg = minOf(segments.size, MAX_SUFFIX_SEGMENTS)
        for (len in maxSeg downTo MIN_SUFFIX_SEGMENTS) {
            val suffix = segments.subList(segments.size - len, segments.size).joinToString("/")
            val candidate = bySuffixUnique[suffix]
            if (candidate != null) return candidate
        }

        val fileName = segments.lastOrNull() ?: return null
        return byFileNameUnique[fileName]
    }

    private fun indexSuffixes(lowerPath: String, track: M3uTrackRef) {
        val segments = lowerPath.split('/').filter { it.isNotEmpty() }
        val fileName = segments.lastOrNull() ?: return
        putUniqueOrAmbiguous(byFileNameUnique, fileName, track)

        val maxSeg = minOf(segments.size, MAX_SUFFIX_SEGMENTS)
        for (len in MIN_SUFFIX_SEGMENTS..maxSeg) {
            val suffix = segments.subList(segments.size - len, segments.size).joinToString("/")
            putUniqueOrAmbiguous(bySuffixUnique, suffix, track)
        }
    }

    private fun putUniqueOrAmbiguous(map: HashMap<String, M3uTrackRef?>, key: String, track: M3uTrackRef) {
        if (!map.containsKey(key)) {
            map[key] = track
        } else if (map[key]?.id != track.id) {
            map[key] = null
        }
    }
}

// ═══ Incremental Sync Decision Helpers ═══

/** Determines whether reading an `.m3u` file from disk can be skipped during incremental scan. */
internal fun canSkipReadingM3uCandidate(
    existing: M3uPlaylistSyncRecord?,
    fileSize: Long,
    dateModifiedSec: Long,
    audioLibraryDelta: Boolean,
): Boolean {
    if (existing == null) return false
    val statsMatch = (fileSize > 0L) && (fileSize == existing.sourceSize) &&
        (dateModifiedSec > 0L) && (dateModifiedSec == existing.sourceModifiedSec)
    if (!statsMatch) return false
    return existing.userDeleted || existing.userModified || !audioLibraryDelta
}

/** Pure state transition deciding what DB operation to perform for an `.m3u` playlist candidate. */
internal fun decideM3uSyncAction(
    existing: M3uPlaylistSyncRecord?,
    parsedTitle: String,
    contentHash: String,
    matchedSongIds: List<Long>,
    existingSongIds: List<Long> = emptyList(),
): M3uSyncAction {
    if (existing == null) {
        return if (matchedSongIds.isNotEmpty()) M3uSyncAction.CREATE else M3uSyncAction.NO_OP
    }
    val fileUnchanged = existing.sourceHash.isNotEmpty() && (existing.sourceHash == contentHash)
    if (existing.userDeleted) {
        if (fileUnchanged) return M3uSyncAction.NO_OP
        return if (matchedSongIds.isNotEmpty()) M3uSyncAction.UPDATE else M3uSyncAction.NO_OP
    }
    if (existing.userModified) {
        if (fileUnchanged) return M3uSyncAction.NO_OP
        return if (matchedSongIds.isNotEmpty()) M3uSyncAction.UPDATE else M3uSyncAction.NO_OP
    }
    if (matchedSongIds.isEmpty()) return M3uSyncAction.DELETE
    val metadataChanged = !fileUnchanged || (existing.name != parsedTitle.trim())
    val tracksChanged = existingSongIds != matchedSongIds
    return if (metadataChanged || tracksChanged) M3uSyncAction.UPDATE else M3uSyncAction.NO_OP
}
