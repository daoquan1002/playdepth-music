/** YamlLyricsParser — Lyricsfile v1.0 YAML parser backed by `kotlinx.serialization` and `kaml`. */
package com.quandot.musicplayer.core.database.lyrics

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import kotlin.math.roundToLong
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

import com.quandot.musicplayer.core.model.EnhancementSource
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricWord

// ═══ Constants ═══
private const val DEFAULT_TRAILING_LINE_DURATION_MS = 5_000L

// ═══ Serialization DTOs ═══

@OptIn(ExperimentalSerializationApi::class)
internal object FlexibleNullableMillisSerializer : KSerializer<Long?> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("FlexibleNullableMillis", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Long?) {
        if (value == null) encoder.encodeNull() else encoder.encodeLong(value)
    }

    override fun deserialize(decoder: Decoder): Long? {
        if (!decoder.decodeNotNullMark()) {
            decoder.decodeNull()
            return null
        }
        val raw = decoder.decodeString().trim()
        return parseFlexibleMillis(raw)
    }
}

private fun parseFlexibleMillis(raw: String): Long? {
    if (raw.isEmpty() || raw.equals("null", ignoreCase = true) || (raw == "~")) return null
    raw.toLongOrNull()?.let { return it.coerceAtLeast(0L) }
    raw.toDoubleOrNull()?.let { if (it.isFinite()) return it.roundToLong().coerceAtLeast(0L) }
    return TtmlLyricsParser.parseSmilTimeToMs(raw)
}

@Serializable
internal data class YamlLyricsFileDto(
    val version: String? = null,
    val metadata: YamlLyricsMetadataDto? = null,
    val lines: List<YamlLyricLineDto>? = null,
)

@Serializable
internal data class YamlLyricsMetadataDto(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    @SerialName("song_parts")
    val songParts: List<String?>? = null,
    @SerialName("provider_name")
    val providerName: String? = null,
    @SerialName("provider_url")
    val providerUrl: String? = null,
    @SerialName("submitter_name")
    val submitterName: String? = null,
    @SerialName("submitter_url")
    val submitterUrl: String? = null,
)

@Serializable
internal data class YamlLyricLineDto(
    val text: String? = null,
    @SerialName("start_ms")
    @Serializable(with = FlexibleNullableMillisSerializer::class)
    val startMs: Long? = null,
    @SerialName("end_ms")
    @Serializable(with = FlexibleNullableMillisSerializer::class)
    val endMs: Long? = null,
    val agent: String? = null,
    @SerialName("is_background_vocal")
    val isBackgroundVocal: Boolean? = null,
    val translation: String? = null,
    val transliteration: String? = null,
    val romanization: String? = null,
    val words: List<YamlLyricWordDto>? = null,
)

@Serializable
internal data class YamlLyricWordDto(
    val text: String? = null,
    @SerialName("start_ms")
    @Serializable(with = FlexibleNullableMillisSerializer::class)
    val startMs: Long? = null,
    @SerialName("end_ms")
    @Serializable(with = FlexibleNullableMillisSerializer::class)
    val endMs: Long? = null,
)

// ═══ YAML Parser ═══
object YamlLyricsParser {

    private val yaml = Yaml(
        configuration = YamlConfiguration(
            strictMode = false
        )
    )

    /**
     * Parses a Lyricsfile v1.0 YAML document into a [LyricDocument].
     */
    fun parse(
        rawYaml: String,
        source: LyricSource = LyricSource.SIDECAR_YAML,
        trackDurationMs: Long = 0L
    ): LyricDocument? {
        val cleaned = rawYaml.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return null

        val dto = runCatching {
            yaml.decodeFromString(YamlLyricsFileDto.serializer(), cleaned)
        }.getOrNull() ?: return null

        val rawLineEntries = dto.lines.orEmpty()
        if (rawLineEntries.isEmpty()) return null

        val rawLines = rawLineEntries.sortedBy { it.startMs ?: 0L }
        val isAllStaticUnset = rawLines.all { line ->
            (line.startMs ?: 0L) <= 0L && (line.endMs == null || line.endMs <= 0L) && line.words.orEmpty().isEmpty()
        }
        val resolvedLines = ArrayList<LyricLine>(rawLines.size)
        val rawBlankTimestamps = ArrayList<Long>()

        for (i in rawLines.indices) {
            val item = rawLines[i]
            val startMs = if (isAllStaticUnset) 0L else (item.startMs ?: 0L).coerceAtLeast(0L)
            val wordDtos = item.words.orEmpty()
            val rawText = item.text
                ?: wordDtos.joinToString("") { it.text.orEmpty() }.takeIf { it.isNotEmpty() }
                ?: ""
            val trimmedText = rawText.trim()
            if (trimmedText.isEmpty() && wordDtos.isEmpty()) {
                if (!isAllStaticUnset) rawBlankTimestamps.add(startMs)
                continue
            }

            val nextLineStart = if (isAllStaticUnset) {
                null
            } else {
                (i + 1 until rawLines.size)
                    .asSequence()
                    .map { rawLines[it].startMs ?: 0L }
                    .firstOrNull { it > startMs }
            }
            val rawLineEndMs = if (isAllStaticUnset) {
                0L
            } else {
                val lastWordEnd = wordDtos.maxOfOrNull { it.endMs ?: 0L }?.takeIf { it > startMs }
                when {
                    item.endMs != null && item.endMs > startMs -> item.endMs
                    lastWordEnd != null -> lastWordEnd
                    nextLineStart != null -> nextLineStart
                    trackDurationMs > startMs -> trackDurationMs
                    else -> startMs + DEFAULT_TRAILING_LINE_DURATION_MS
                }
            }

            val sortedWordDtos = if (wordDtos.size > 1) wordDtos.sortedBy { it.startMs ?: 0L } else wordDtos
            val nonEmptyWords = sortedWordDtos.filter { !it.text.isNullOrEmpty() }
            val needsSpaceInsertion = nonEmptyWords.size > 1 &&
                nonEmptyWords.none { it.text.orEmpty().any(Char::isWhitespace) } &&
                trimmedText.isNotEmpty() &&
                nonEmptyWords.joinToString(" ") { it.text.orEmpty() } == trimmedText

            val rawParsedWords = if (nonEmptyWords.isEmpty()) {
                emptyList()
            } else {
                nonEmptyWords.mapIndexed { wIdx, w ->
                    val wText = w.text.orEmpty()
                    val wStart = (w.startMs ?: 0L).coerceAtLeast(0L)
                    val nextWordStart = (wIdx + 1 until nonEmptyWords.size)
                        .asSequence()
                        .map { (nonEmptyWords[it].startMs ?: 0L).coerceAtLeast(0L) }
                        .firstOrNull { it > wStart }
                    val wEnd = w.endMs?.takeIf { it > wStart }
                        ?: nextWordStart
                        ?: rawLineEndMs.coerceAtLeast(wStart)
                    val wordText = if (needsSpaceInsertion && wIdx < nonEmptyWords.lastIndex) {
                        "$wText "
                    } else {
                        wText
                    }
                    LyricWord(
                        startMs = wStart,
                        endMs = wEnd,
                        text = wordText
                    )
                }
            }

            resolvedLines.add(
                LyricLine(
                    startMs = startMs,
                    endMs = rawLineEndMs,
                    text = trimmedText,
                    words = rawParsedWords,
                    agent = item.agent?.trim()?.takeIf { it.isNotEmpty() },
                    isBackgroundVocal = item.isBackgroundVocal == true,
                    translation = item.translation?.trim()?.takeIf { it.isNotEmpty() },
                    romanization = item.transliteration?.trim()?.takeIf { it.isNotEmpty() }
                        ?: item.romanization?.trim()?.takeIf { it.isNotEmpty() }
                )
            )
        }

        if (resolvedLines.isEmpty()) return null

        val metadata = dto.metadata?.let { meta ->
            val title = meta.title?.trim()?.takeIf { it.isNotEmpty() }
            val artist = meta.artist?.trim()?.takeIf { it.isNotEmpty() }
            val album = meta.album?.trim()?.takeIf { it.isNotEmpty() }
            val parts = meta.songParts.orEmpty().mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
            val providerName = meta.providerName?.trim()?.takeIf { it.isNotEmpty() }
            val providerUrl = meta.providerUrl?.trim()?.takeIf { it.isNotEmpty() }
            val submitterName = meta.submitterName?.trim()?.takeIf { it.isNotEmpty() }
            val submitterUrl = meta.submitterUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (title != null || artist != null || album != null || parts.isNotEmpty() ||
                providerName != null || providerUrl != null || submitterName != null || submitterUrl != null
            ) {
                LyricMetadata(
                    title = title,
                    artist = artist,
                    album = album,
                    songParts = parts,
                    providerName = providerName,
                    providerUrl = providerUrl,
                    submitterName = submitterName,
                    submitterUrl = submitterUrl
                )
            } else {
                null
            }
        }

        val allWordDtos = rawLineEntries.flatMap { it.words.orEmpty() }
        val hasIdenticalWordTimings = if (allWordDtos.size > 1) {
            val firstStart = allWordDtos.first().startMs ?: 0L
            val firstEnd = allWordDtos.first().endMs
            allWordDtos.all { ((it.startMs ?: 0L) == firstStart) && (it.endMs == firstEnd) }
        } else {
            false
        }
        val isWordSynced = !hasIdenticalWordTimings && rawLineEntries.any { line ->
            line.words.orEmpty().any { w -> (w.startMs ?: 0L) > 0L || (w.endMs != null && w.endMs > 0L) }
        }

        val (finalLines, downgradedToLineSync) = if (isAllStaticUnset) {
            resolvedLines to false
        } else {
            val (checkedLines, downgraded) = WordTimingSanitizer.downgradeCorruptedWordSync(resolvedLines)
            val deduped = LyricLineSanitizer.deduplicateAndSort(checkedLines)
            if (downgraded) {
                deduped to true
            } else {
                val sanitized = deduped.mapIndexed { idx, line ->
                    val nextStart = (idx + 1 until deduped.size)
                        .asSequence()
                        .map { deduped[it].startMs }
                        .firstOrNull { it > line.startMs }
                    val (sanitizedWords, finalEndMs) = WordTimingSanitizer.sanitize(
                        words = line.words,
                        lineEndMs = line.endMs,
                        nextLineStartMs = nextStart,
                    )
                    if ((finalEndMs != line.endMs) || (sanitizedWords != line.words)) {
                        line.copy(endMs = finalEndMs, words = sanitizedWords)
                    } else {
                        line
                    }
                }
                sanitized to false
            }
        }

        val effectiveWordSynced = !downgradedToLineSync && isWordSynced

        val occupiedStarts = finalLines.asSequence().map { it.startMs }.toHashSet()
        val blankTimestampsMs = rawBlankTimestamps
            .asSequence()
            .filter { it !in occupiedStarts }
            .distinct()
            .sorted()
            .toList()

        val hasEmbeddedEnhancement = finalLines.any {
            !it.translation.isNullOrBlank() || !it.romanization.isNullOrBlank()
        }

        return LyricDocument(
            lines = finalLines,
            source = source,
            isWordSynced = effectiveWordSynced,
            isInstrumental = false,
            metadata = metadata,
            blankTimestampsMs = blankTimestampsMs,
            enhancementSource = if (hasEmbeddedEnhancement) EnhancementSource.EMBEDDED else EnhancementSource.NONE,
        ).normalizedStatic()
    }

    /**
     * Serializes a [LyricDocument] to Lyricsfile v1.0 YAML. When [includeTimings] is `false`,
     * omits per-line timestamps and word timings so static lyrics are stored cleanly alongside
     * attribution metadata.
     */
    fun encode(doc: LyricDocument, includeTimings: Boolean = doc.isSynced): String {
        val sb = StringBuilder(2048)
        sb.appendLine("version: \"1.0\"")
        doc.metadata?.let { meta ->
            val hasMeta = !meta.title.isNullOrBlank() ||
                !meta.artist.isNullOrBlank() ||
                !meta.album.isNullOrBlank() ||
                !meta.providerName.isNullOrBlank() ||
                !meta.providerUrl.isNullOrBlank() ||
                !meta.submitterName.isNullOrBlank() ||
                !meta.submitterUrl.isNullOrBlank()
            if (hasMeta) {
                sb.appendLine("metadata:")
                meta.title?.takeIf { it.isNotBlank() }?.let { sb.append("  title: ").appendLine(yamlQuote(it)) }
                meta.artist?.takeIf { it.isNotBlank() }?.let { sb.append("  artist: ").appendLine(yamlQuote(it)) }
                meta.album?.takeIf { it.isNotBlank() }?.let { sb.append("  album: ").appendLine(yamlQuote(it)) }
                meta.providerName?.takeIf { it.isNotBlank() }?.let { sb.append("  provider_name: ").appendLine(yamlQuote(it)) }
                meta.providerUrl?.takeIf { it.isNotBlank() }?.let { sb.append("  provider_url: ").appendLine(yamlQuote(it)) }
                meta.submitterName?.takeIf { it.isNotBlank() }?.let { sb.append("  submitter_name: ").appendLine(yamlQuote(it)) }
                meta.submitterUrl?.takeIf { it.isNotBlank() }?.let { sb.append("  submitter_url: ").appendLine(yamlQuote(it)) }
            }
        }
        sb.appendLine("lines:")
        for (line in doc.lines) {
            sb.append("  - text: ").appendLine(yamlQuote(line.text))
            if (includeTimings) {
                sb.append("    start_ms: ").appendLine(line.startMs)
                sb.append("    end_ms: ").appendLine(line.endMs)
            }
            if (line.isBackgroundVocal) {
                sb.appendLine("    is_background_vocal: true")
            }
            if (!line.agent.isNullOrBlank()) {
                sb.append("    agent: ").appendLine(yamlQuote(line.agent))
            }
            if (!line.translation.isNullOrBlank()) {
                sb.append("    translation: ").appendLine(yamlQuote(line.translation))
            }
            if (!line.romanization.isNullOrBlank()) {
                sb.append("    transliteration: ").appendLine(yamlQuote(line.romanization))
            }
            if (includeTimings && line.words.isNotEmpty()) {
                sb.appendLine("    words:")
                for (w in line.words) {
                    sb.append("      - text: ").appendLine(yamlQuote(w.text))
                    sb.append("        start_ms: ").appendLine(w.startMs)
                    sb.append("        end_ms: ").appendLine(w.endMs)
                }
            }
        }
        if (includeTimings) {
            for (blankMs in doc.blankTimestampsMs) {
                sb.appendLine("  - text: \"\"")
                sb.append("    start_ms: ").appendLine(blankMs)
            }
        }
        return sb.toString()
    }

    private fun yamlQuote(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "")
            .replace("\n", "\\n")
        return "\"$escaped\""
    }
}
