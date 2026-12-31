/** LyricsSidecarMatcher — Pure JVM normalization, header metadata extraction, and sidecar ranking. */
package com.quandot.musicplayer.core.database.lyrics

import java.io.File
import java.util.Locale

import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.database.scanner.normalizePathKey
import com.quandot.musicplayer.core.model.isWebDavPath

// ═══ Constants & Contracts ═══
internal const val MAX_LYRICS_HEADER_PEEK_BYTES = 8 * 1024
internal val COMPOUND_LYRICS_EXTENSIONS = listOf("lyricsfile.yaml", "lyricsfile.yml")
internal val SIMPLE_LYRICS_EXTENSIONS = listOf("ttml", "yaml", "yml", "lrc", "txt")
internal val ALL_KNOWN_LYRICS_EXTENSIONS = COMPOUND_LYRICS_EXTENSIONS + SIMPLE_LYRICS_EXTENSIONS

private val LYRICS_MULTI_SPACE_REGEX = Regex("""\s+""")
private val LEADING_TRACK_NUM_REGEX = Regex("""^\d{1,3}(?:[-.]\d{1,3})?(?:\s*[.\-)\]]\s*|\s+)""")
private val ARTIST_TITLE_SPLIT_REGEX = Regex("""\s+[-–—]\s+""")
private val YAML_KEY_LINE_REGEX = Regex("""^\s*(version|lines)\s*:""", RegexOption.MULTILINE)
private val LRC_TAG_PEEK_REGEX = Regex("""\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?]|\[(ti|ar|al|offset):""", RegexOption.IGNORE_CASE)
private val TTML_META_ATTR_REGEX = Regex(
    """<[^>]*(?:meta)\b[^>]*\bkey\s*=\s*["']([^"']+)["'][^>]*\bvalue\s*=\s*["']([^"']*)["']""",
    RegexOption.IGNORE_CASE,
)
private val TTML_META_ATTR_REV_REGEX = Regex(
    """<[^>]*(?:meta)\b[^>]*\bvalue\s*=\s*["']([^"']*)["'][^>]*\bkey\s*=\s*["']([^"']+)["']""",
    RegexOption.IGNORE_CASE,
)
private val TTML_TITLE_TAG_REGEX = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
private val LRC_TI_TAG_REGEX = Regex("""^\[ti:\s*(.+?)\s*]$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
private val LRC_AR_TAG_REGEX = Regex("""^\[ar:\s*(.+?)\s*]$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
private val YAML_META_HEADER_REGEX = Regex("""^metadata\s*:\s*$""", RegexOption.MULTILINE)
private val YAML_TITLE_LINE_REGEX = Regex("""^\s{2,}title\s*:\s*(.+)$""", RegexOption.MULTILINE)
private val YAML_ARTIST_LINE_REGEX = Regex("""^\s{2,}artist\s*:\s*(.+)$""", RegexOption.MULTILINE)

data class IndexedLyricsRecord(
    val lookupKey: String,
    val parentDirKey: String,
    val treeRootKey: String,
    val path: String,
    val contentUriStr: String,
    val displayName: String,
    val stemLower: String,
    val extLower: String,
    val inLyricsFolder: Boolean,
    val fileSize: Long,
    val dateModifiedSec: Long,
    val parsedTitleNorm: String,
    val parsedArtistNorm: String,
    val sourceTier: String,
)

// ═══ Extension & Format Helpers ═══
internal object LyricsSidecarMatcher {

    fun stripLyricsExtension(fileNameOrPath: String): Pair<String, String>? {
        val rawName = fileNameOrPath.trim().substringAfterLast('/').substringAfterLast('\\')
        if (rawName.isBlank()) return null
        val lower = rawName.lowercase(Locale.ROOT)
        for (ext in ALL_KNOWN_LYRICS_EXTENSIONS) {
            val suffix = ".$ext"
            if (lower.endsWith(suffix) && (rawName.length > suffix.length)) {
                val stem = rawName.substring(0, rawName.length - suffix.length)
                if (stem.isNotBlank()) return stem to ext
            }
        }
        return null
    }

    fun detectExtensionFromContentOrName(rawText: String, fileNameHint: String? = null): String? {
        fileNameHint?.let { stripLyricsExtension(it)?.second }?.let { return it }
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return null
        val lowerHead = cleaned.take(64).lowercase(Locale.ROOT)
        if (lowerHead.startsWith("<?xml") || lowerHead.startsWith("<tt")) return "ttml"
        if (YAML_KEY_LINE_REGEX.containsMatchIn(cleaned)) return "yaml"
        if (LRC_TAG_PEEK_REGEX.containsMatchIn(cleaned)) return "lrc"
        return "txt"
    }

    fun normalizeToken(raw: String): String =
        raw.trim()
            .replace('_', ' ')
            .replace('–', '-')
            .replace('—', '-')
            .lowercase(Locale.ROOT)
            .replace(LYRICS_MULTI_SPACE_REGEX, " ")
            .trim()

    fun stripLeadingTrackNumber(rawStem: String): String =
        rawStem.trim().replace(LEADING_TRACK_NUM_REGEX, "").trim()

    fun extractArtistTitleFromStem(stem: String): Pair<String, String>? {
        val trimmed = stem.trim()
        if (trimmed.isBlank()) return null
        val parts = trimmed.split(ARTIST_TITLE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
        return when {
            parts.size == 2 -> parts[0] to parts[1]
            (parts.size == 3) && parts[0].all(Char::isDigit) -> parts[1] to parts[2]
            else -> null
        }
    }

    fun extractLightweightMetadata(
        extLower: String,
        headerText: String,
        fileName: String,
    ): Pair<String, String> {
        val cleaned = headerText.removePrefix("\uFEFF")
        var rawTitle: String? = null
        var rawArtist: String? = null

        when (extLower) {
            "ttml" -> {
                val headBlock = cleaned.substringBefore("<body", missingDelimiterValue = cleaned)
                for (match in TTML_META_ATTR_REGEX.findAll(headBlock)) {
                    val key = match.groupValues[1].trim().lowercase(Locale.ROOT)
                    val value = match.groupValues[2].trim()
                    if (value.isBlank()) continue
                    when (key) {
                        "musicname", "title" -> if (rawTitle == null) rawTitle = value
                        "artists", "artist" -> rawArtist = if (rawArtist == null) value else "$rawArtist, $value"
                    }
                }
                if ((rawTitle == null) || (rawArtist == null)) {
                    for (match in TTML_META_ATTR_REV_REGEX.findAll(headBlock)) {
                        val value = match.groupValues[1].trim()
                        val key = match.groupValues[2].trim().lowercase(Locale.ROOT)
                        if (value.isBlank()) continue
                        when (key) {
                            "musicname", "title" -> if (rawTitle == null) rawTitle = value
                            "artists", "artist" -> if (rawArtist == null) rawArtist = value
                        }
                    }
                }
                if (rawTitle == null) {
                    rawTitle = TTML_TITLE_TAG_REGEX.find(headBlock)?.groupValues?.getOrNull(1)?.trim()
                }
            }
            "yaml", "yml", "lyricsfile.yaml", "lyricsfile.yml" -> {
                val linesIdx = cleaned.indexOf("\nlines:")
                val metaBlock = if (linesIdx > 0) cleaned.substring(0, linesIdx) else cleaned
                if (YAML_META_HEADER_REGEX.containsMatchIn(metaBlock)) {
                    rawTitle = YAML_TITLE_LINE_REGEX.find(metaBlock)?.groupValues?.getOrNull(1)?.let(::unquoteYamlScalar)
                    rawArtist = YAML_ARTIST_LINE_REGEX.find(metaBlock)?.groupValues?.getOrNull(1)?.let(::unquoteYamlScalar)
                }
            }
            "lrc", "txt" -> {
                rawTitle = LRC_TI_TAG_REGEX.find(cleaned)?.groupValues?.getOrNull(1)?.trim()
                rawArtist = LRC_AR_TAG_REGEX.find(cleaned)?.groupValues?.getOrNull(1)?.trim()
            }
        }

        if (rawTitle.isNullOrBlank() || rawArtist.isNullOrBlank()) {
            val stem = stripLyricsExtension(fileName)?.first.orEmpty()
            val pair = extractArtistTitleFromStem(stem)
            if (pair != null) {
                if (rawArtist.isNullOrBlank()) rawArtist = pair.first
                if (rawTitle.isNullOrBlank()) rawTitle = pair.second
            }
        }

        val normTitle = rawTitle?.takeIf { it.isNotBlank() }?.let(::normalizeToken).orEmpty()
        val normArtist = rawArtist?.takeIf { it.isNotBlank() }?.let(::normalizeToken).orEmpty()
        return normTitle to normArtist
    }

    fun resolveAudioStemLower(audioPath: String, contentUriStr: String): String {
        if (audioPath.isNotBlank()) {
            val name = audioPath.substringAfterLast('/').substringAfterLast('\\')
            val stem = name.substringBeforeLast('.', name)
            if (stem.isNotBlank()) return stem.lowercase(Locale.ROOT)
        }
        val decodedUri = UriDecodeSafe.decodeLastPathSegment(contentUriStr)
        val stem = decodedUri.substringBeforeLast('.', decodedUri)
        return stem.lowercase(Locale.ROOT)
    }

    fun resolveTrackParentDirKeys(audioPath: String, contentUriStr: String): List<String> {
        val keys = ArrayList<String>(2)
        if (isWebDavPath(contentUriStr) || isWebDavPath(audioPath)) {
            val raw = audioPath.takeIf(::isWebDavPath) ?: contentUriStr
            val norm = normalizePathKey(raw)
            val parent = norm.substringBeforeLast('/', "")
            if (parent.isNotBlank()) keys.add(parent.lowercase(Locale.ROOT))
            return keys
        }
        if (audioPath.isNotBlank()) {
            File(audioPath).parent?.let(::normalizePathKey)?.takeIf { it.isNotBlank() }?.let {
                keys.add(it.lowercase(Locale.ROOT))
            }
        }
        if (contentUriStr.contains("/tree/")) {
            val safParent = resolveSafParentKeyFromUri(contentUriStr)
            if (!safParent.isNullOrBlank() && keys.none { it.equals(safParent, ignoreCase = true) }) {
                keys.add(safParent.lowercase(Locale.ROOT))
            }
        }
        return keys
    }

    fun selectBestIndexedCandidates(
        trackPath: String,
        trackContentUriStr: String,
        trackTitle: String,
        trackArtist: String,
        records: List<IndexedLyricsRecord>,
        allowedExtensions: List<String>,
        trackAudioBaseOverride: String? = null,
    ): List<IndexedLyricsRecord> {
        if (records.isEmpty() || allowedExtensions.isEmpty()) return emptyList()
        val extPriority = HashMap<String, Int>(allowedExtensions.size)
        allowedExtensions.forEachIndexed { idx, ext -> extPriority[ext.lowercase(Locale.ROOT)] = idx }

        val parentKeys = resolveTrackParentDirKeys(trackPath, trackContentUriStr)
        val subLyricsKeys = parentKeys.map { "$it/lyrics" }
        val audioStemLower = trackAudioBaseOverride?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
            ?: resolveAudioStemLower(trackPath, trackContentUriStr)
        val strippedStemNorm = normalizeToken(stripLeadingTrackNumber(audioStemLower))
        val normTrackTitle = normalizeToken(trackTitle)
        val trackArtistKnown = !isUnknownArtistName(trackArtist) && trackArtist.isNotBlank()
        val normTrackArtist = if (trackArtistKnown) normalizeToken(trackArtist) else ""
        val isWebDavTrack = isWebDavPath(trackContentUriStr) || isWebDavPath(trackPath)
        val webDavAccountPrefix = if (isWebDavTrack) {
            val raw = trackContentUriStr.takeIf(::isWebDavPath) ?: trackPath
            val rest = raw.substringAfter("://", "")
            val accId = rest.substringBefore('/')
            if (accId.isNotBlank()) "webdav://${accId.lowercase(Locale.ROOT)}" else ""
        } else {
            ""
        }

        val ranked = ArrayList<Pair<Int, IndexedLyricsRecord>>()
        for (rec in records) {
            val extRank = extPriority[rec.extLower.lowercase(Locale.ROOT)] ?: continue
            val recIsWebDav = isWebDavPath(rec.lookupKey) || isWebDavPath(rec.treeRootKey)
            if (recIsWebDav != isWebDavTrack) continue
            if (isWebDavTrack && webDavAccountPrefix.isNotBlank() && !rec.treeRootKey.equals(webDavAccountPrefix, ignoreCase = true)) {
                continue
            }

            val recParentLower = rec.parentDirKey.lowercase(Locale.ROOT)
            val recStemLower = rec.stemLower.lowercase(Locale.ROOT)
            val exactStemMatch = audioStemLower.isNotBlank() && (recStemLower == audioStemLower)
            val sameDir = parentKeys.any { it == recParentLower }
            val inSubLyricsDir = subLyricsKeys.any { it == recParentLower }
            val stemPair = extractArtistTitleFromStem(rec.stemLower)
            val stemArtistNorm = stemPair?.first?.let(::normalizeToken).orEmpty()
            val stemTitleNorm = stemPair?.second?.let(::normalizeToken).orEmpty()
            val revStemArtistNorm = stemPair?.second?.let(::normalizeToken).orEmpty()
            val revStemTitleNorm = stemPair?.first?.let(::normalizeToken).orEmpty()

            val metaExactMatch = (normTrackTitle.isNotBlank() && trackArtistKnown) && (
                ((rec.parsedTitleNorm == normTrackTitle) && artistMatches(rec.parsedArtistNorm, normTrackArtist)) ||
                    ((stemTitleNorm == normTrackTitle) && artistMatches(stemArtistNorm, normTrackArtist)) ||
                    ((revStemTitleNorm == normTrackTitle) && artistMatches(revStemArtistNorm, normTrackArtist))
                )
            val strippedStemInLyricsMatch = rec.inLyricsFolder &&
                strippedStemNorm.isNotBlank() &&
                (normalizeToken(recStemLower) == strippedStemNorm) &&
                trackArtistKnown &&
                ((rec.parsedArtistNorm.isBlank()) || artistMatches(rec.parsedArtistNorm, normTrackArtist))

            val tier = when {
                sameDir && exactStemMatch -> 0
                inSubLyricsDir && exactStemMatch -> 1
                rec.inLyricsFolder && exactStemMatch -> 2
                rec.inLyricsFolder && metaExactMatch -> 3
                rec.inLyricsFolder && strippedStemInLyricsMatch -> 4
                metaExactMatch -> 5
                else -> -1
            }
            if (tier >= 0) {
                ranked.add(((tier * 32) + extRank) to rec)
            }
        }
        return ranked.sortedBy { it.first }.map { it.second }
    }

    private fun artistMatches(candidateArtistNorm: String, trackArtistNorm: String): Boolean {
        if (candidateArtistNorm.isBlank() || trackArtistNorm.isBlank()) return false
        if (candidateArtistNorm == trackArtistNorm) return true
        return (candidateArtistNorm.contains(trackArtistNorm) || trackArtistNorm.contains(candidateArtistNorm)) &&
            minOf(candidateArtistNorm.length, trackArtistNorm.length) >= 3
    }

    private fun unquoteYamlScalar(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length >= 2) {
            val first = trimmed.first()
            val last = trimmed.last()
            if (((first == '"') && (last == '"')) || ((first == '\'') && (last == '\''))) {
                return trimmed.substring(1, trimmed.length - 1).trim()
            }
        }
        return trimmed
    }

    private fun resolveSafParentKeyFromUri(uriStr: String): String? {
        val decoded = UriDecodeSafe.decodeUriRaw(uriStr)
        val treePart = decoded.substringAfter("/tree/", "").substringBefore("/document/", "")
        val docPart = decoded.substringAfter("/document/", "")
        if (treePart.isBlank() || docPart.isBlank()) return null
        val parentDoc = when {
            docPart.contains('/') -> docPart.substringBeforeLast('/')
            docPart.contains(':') -> docPart.substringBefore(':') + ":"
            else -> treePart
        }
        return "saf://$treePart|$parentDoc"
    }
}

private object UriDecodeSafe {
    fun decodeUriRaw(raw: String): String = runCatching {
        java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(raw)

    fun decodeLastPathSegment(raw: String): String {
        if (raw.isBlank()) return ""
        val decoded = decodeUriRaw(raw)
        return decoded.substringAfterLast('/').substringAfterLast(':')
    }
}
