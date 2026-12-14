/**
 * LrcLyricsParser — Standard LRC, Enhanced LRC (`<mm:ss.xx>`), plain text, and SYLT parser.
 *
 * @remarks
 * Normalizes legacy line-synced `.lrc`, Enhanced LRC per-word inline timestamps, ID3 `SYLT`
 * binary frames, and static plain-text lyrics into [LyricDocument]. Same-timestamp translation
 * lines are merged prior to computing `endMs` so bilingual lyrics inherit the next lyric line's
 * timestamp rather than a zero-length interval.
 *
 * @see LyricDocument
 * @see TtmlLyricsParser
 * @see YamlLyricsParser
 */
package com.quandot.musicplayer.core.database.lyrics

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricWord

// ═══ Constants ═══
private const val DEFAULT_TRAILING_LINE_DURATION_MS = 5_000L

private val LRC_TIME_TAG_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
private val LRC_OFFSET_REGEX = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)
private val LRC_META_TAG_REGEX = Regex("""^\[(ar|ti|al|au|by|re|ve|length|tool|id|la):(.*)]$""", RegexOption.IGNORE_CASE)
private val ENHANCED_WORD_TAG_REGEX = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?>""")

// ═══ LRC & Plain Parser ═══
object LrcLyricsParser {

    /**
     * Parses LRC (standard or Enhanced `<mm:ss.xx>`) or falls back to static plain-text lines.
     */
    fun parseLrcOrPlain(
        rawText: String,
        source: LyricSource,
        trackDurationMs: Long = 0L
    ): LyricDocument? {
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return null

        val syncedResult = parseSyncedLrc(cleaned, trackDurationMs)
        if (syncedResult != null && syncedResult.lines.isNotEmpty()) {
            val isWordSynced = syncedResult.lines.any { line ->
                line.words.any { w -> w.startMs > 0L }
            }
            return LyricDocument(
                lines = syncedResult.lines,
                source = source,
                isWordSynced = isWordSynced,
                isInstrumental = false,
                metadata = syncedResult.metadata,
                blankTimestampsMs = syncedResult.blankTimestampsMs,
            ).normalizedStatic()
        }

        return parsePlainText(cleaned, source)
    }

    /**
     * Parses strictly unsynchronized plain text where every line uses `startMs = 0L, endMs = 0L`.
     */
    fun parsePlainText(
        rawText: String,
        source: LyricSource
    ): LyricDocument? {
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return null

        val out = mutableListOf<LyricLine>()
        var lastBlank = true
        for (raw in cleaned.split('\n')) {
            val line = raw.trimEnd('\r').trim()
            if (line.isEmpty()) {
                if (!lastBlank) {
                    out.add(LyricLine(startMs = 0L, endMs = 0L, text = ""))
                    lastBlank = true
                }
            } else {
                out.add(LyricLine(startMs = 0L, endMs = 0L, text = line))
                lastBlank = false
            }
        }
        while (out.isNotEmpty() && out.last().text.isEmpty()) {
            out.removeAt(out.lastIndex)
        }
        if (out.isEmpty()) return null

        return LyricDocument(
            lines = out,
            source = source,
            isWordSynced = false,
            isInstrumental = false,
            metadata = null
        )
    }

    /**
     * Converts raw `(timeMs, text)` entries (e.g. from ID3v2 `SYLT`) into a [LyricDocument].
     */
    fun fromTimedEntries(
        entries: List<Pair<Long, String>>,
        source: LyricSource,
        trackDurationMs: Long = 0L
    ): LyricDocument? {
        if (entries.isEmpty()) return null
        val nonEmpty = entries.filter { it.second.isNotBlank() }
        if (nonEmpty.isEmpty()) return null
        val firstTs = nonEmpty.first().first
        if (nonEmpty.all { it.first == firstTs } && (nonEmpty.size > 1 || firstTs == 0L)) {
            return LyricDocument(
                lines = nonEmpty.map { LyricLine(startMs = 0L, endMs = 0L, text = it.second.trim()) },
                source = source,
                isWordSynced = false,
                isInstrumental = false,
                metadata = null
            )
        }
        val merged = mergeSameTimestampEntries(
            entries.map { (ts, txt) -> ParsedLrcEntry(ts, txt, emptyList()) }
        )
        val finalizedAll = assignEndTimes(merged, trackDurationMs)
        val blankTimestampsMs = finalizedAll
            .asSequence()
            .filter { it.text.isBlank() }
            .map { it.startMs }
            .distinct()
            .sorted()
            .toList()
        val finalized = finalizedAll.filter { it.text.isNotBlank() }
        if (finalized.isEmpty()) return null
        return LyricDocument(
            lines = finalized,
            source = source,
            isWordSynced = false,
            isInstrumental = false,
            metadata = null,
            blankTimestampsMs = blankTimestampsMs,
        ).normalizedStatic()
    }

    // ═══ Private Parsing Helpers ═══

    private data class ParsedLrcEntry(
        val startMs: Long,
        val text: String,
        val words: List<LyricWord>
    )

    private data class SyncedLrcParseResult(
        val lines: List<LyricLine>,
        val metadata: LyricMetadata?,
        val blankTimestampsMs: List<Long>,
    )

    private fun parseSyncedLrc(text: String, trackDurationMs: Long): SyncedLrcParseResult? {
        var offsetMs = 0L
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        val entries = mutableListOf<ParsedLrcEntry>()

        for (rawLine in text.split('\n')) {
            val line = rawLine.trimEnd('\r').trim()
            if (line.isEmpty()) continue

            val offsetMatch = LRC_OFFSET_REGEX.matchEntire(line)
            if (offsetMatch != null) {
                offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                continue
            }

            val metaMatch = LRC_META_TAG_REGEX.matchEntire(line)
            if (metaMatch != null) {
                val tag = metaMatch.groupValues[1].lowercase()
                val value = metaMatch.groupValues[2].trim()
                if (value.isNotEmpty()) {
                    when (tag) {
                        "ti" -> if (title == null) title = value
                        "ar" -> if (artist == null) artist = value
                        "al" -> if (album == null) album = value
                    }
                }
                continue
            }

            val lineMatches = LRC_TIME_TAG_REGEX.findAll(line).toList()
            if (lineMatches.isEmpty()) continue

            val contentStartIdx = lineMatches.last().range.last + 1
            val rawBody = if (contentStartIdx < line.length) line.substring(contentStartIdx) else ""

            val wordMatches = ENHANCED_WORD_TAG_REGEX.findAll(rawBody).toList()
            if (wordMatches.isEmpty() || lineMatches.size > 1) {
                val strippedText = line
                    .replace(LRC_TIME_TAG_REGEX, "")
                    .replace(ENHANCED_WORD_TAG_REGEX, "")
                    .trim()
                for (m in lineMatches) {
                    val ts = parseTagMatchToMs(m, offsetMs)
                    entries.add(ParsedLrcEntry(ts, strippedText, emptyList()))
                }
            } else {
                val lineStartMs = parseTagMatchToMs(lineMatches.first(), offsetMs)
                val (plainLineText, parsedWords) = parseEnhancedWordBody(
                    rawBody = rawBody,
                    lineStartMs = lineStartMs,
                    offsetMs = offsetMs,
                    wordMatches = wordMatches
                )
                entries.add(ParsedLrcEntry(lineStartMs, plainLineText, parsedWords))
            }
        }

        val nonEmptyEntries = entries.filter { it.text.isNotEmpty() }
        if (nonEmptyEntries.isEmpty()) return null

        val metadata = if (title != null || artist != null || album != null) {
            LyricMetadata(title = title, artist = artist, album = album)
        } else {
            null
        }
        val firstTs = nonEmptyEntries.first().startMs
        val allSameStart = nonEmptyEntries.all { it.startMs == firstTs } &&
            nonEmptyEntries.all { e -> e.words.none { it.startMs > 0L } }
        if (allSameStart && (nonEmptyEntries.size > 1 || firstTs == 0L)) {
            val staticLines = nonEmptyEntries.map { LyricLine(startMs = 0L, endMs = 0L, text = it.text) }
            return SyncedLrcParseResult(staticLines, metadata, emptyList())
        }

        val merged = mergeSameTimestampEntries(entries)
        val finalizedAll = assignEndTimes(merged, trackDurationMs)
        val blankTimestampsMs = finalizedAll
            .asSequence()
            .filter { it.text.isBlank() }
            .map { it.startMs }
            .distinct()
            .sorted()
            .toList()
        val finalized = finalizedAll.filter { it.text.isNotBlank() }
        if (finalized.isEmpty()) return null
        return SyncedLrcParseResult(finalized, metadata, blankTimestampsMs)
    }

    private fun parseEnhancedWordBody(
        rawBody: String,
        lineStartMs: Long,
        offsetMs: Long,
        wordMatches: List<MatchResult>
    ): Pair<String, List<LyricWord>> {
        val rawSegments = mutableListOf<Pair<Long, String>>()

        // Handle any text before the first <mm:ss.xx> tag
        val prefix = rawBody.substring(0, wordMatches.first().range.first)
        if (prefix.isNotBlank()) {
            rawSegments.add(lineStartMs to prefix.trimStart())
        }

        var trailingEndMs: Long? = null
        for (i in wordMatches.indices) {
            val match = wordMatches[i]
            val wordStartMs = parseTagMatchToMs(match, offsetMs)
            val textStart = match.range.last + 1
            val textEnd = wordMatches.getOrNull(i + 1)?.range?.first ?: rawBody.length
            val segmentText = rawBody.substring(textStart, textEnd)
            if (segmentText.isEmpty()) {
                // Trailing end-timestamp marker like `<00:15.40>` at the end of a line
                if (i == wordMatches.lastIndex) {
                    trailingEndMs = wordStartMs
                }
            } else {
                rawSegments.add(wordStartMs to segmentText)
            }
        }

        if (rawSegments.isEmpty()) {
            return "" to emptyList()
        }

        val words = ArrayList<LyricWord>(rawSegments.size)
        for (i in rawSegments.indices) {
            val (wStart, wText) = rawSegments[i]
            val cleanSegment = if (i == rawSegments.lastIndex) wText.trimEnd() else wText
            if (cleanSegment.isEmpty()) continue
            val wEnd = rawSegments.getOrNull(i + 1)?.first?.coerceAtLeast(wStart)
                ?: trailingEndMs?.coerceAtLeast(wStart)
                ?: wStart
            words.add(LyricWord(startMs = wStart, endMs = wEnd, text = cleanSegment))
        }

        val joined = words.joinToString("") { it.text }.trim()
        return joined to words
    }

    private fun parseTagMatchToMs(match: MatchResult, offsetMs: Long): Long {
        val mins = match.groupValues[1].toLongOrNull() ?: 0L
        val secs = match.groupValues[2].toLongOrNull() ?: 0L
        val fracRaw = match.groupValues[3]
        val millis = when (fracRaw.length) {
            0 -> 0L
            1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
            2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
            else -> fracRaw.take(3).toLongOrNull() ?: 0L
        }
        return (mins * 60_000L + secs * 1_000L + millis - offsetMs).coerceAtLeast(0L)
    }

    private fun mergeSameTimestampEntries(entries: List<ParsedLrcEntry>): List<LyricLine> {
        val sorted = entries.sortedWith(
            compareBy<ParsedLrcEntry> { it.startMs }.thenBy { it.text.isEmpty() }
        )
        val result = mutableListOf<LyricLine>()
        for (entry in sorted) {
            val prev = result.lastOrNull()
            if (prev != null && prev.startMs == entry.startMs) {
                if (entry.text.isNotEmpty() && prev.translation == null && prev.text != entry.text) {
                    result[result.lastIndex] = prev.copy(translation = entry.text)
                }
                continue
            }
            result.add(
                LyricLine(
                    startMs = entry.startMs,
                    endMs = entry.startMs,
                    text = entry.text,
                    words = entry.words
                )
            )
        }
        return result
    }

    private fun assignEndTimes(lines: List<LyricLine>, trackDurationMs: Long): List<LyricLine> {
        if (lines.isEmpty()) return emptyList()
        return lines.mapIndexed { idx, line ->
            val nextStart = lines.getOrNull(idx + 1)?.startMs
            val resolvedEnd = when {
                nextStart != null && nextStart > line.startMs -> nextStart
                trackDurationMs > line.startMs -> trackDurationMs
                else -> line.startMs + DEFAULT_TRAILING_LINE_DURATION_MS
            }
            val fixedWords = if (line.words.isEmpty()) {
                emptyList()
            } else {
                line.words.mapIndexed { wIdx, w ->
                    val wEnd = when {
                        w.endMs > w.startMs -> w.endMs
                        wIdx < line.words.lastIndex -> line.words[wIdx + 1].startMs.coerceAtLeast(w.startMs)
                        else -> resolvedEnd.coerceAtLeast(w.startMs)
                    }
                    if (wEnd != w.endMs) w.copy(endMs = wEnd) else w
                }
            }
            val (sanitizedWords, finalEndMs) = WordTimingSanitizer.sanitize(
                words = fixedWords,
                lineEndMs = resolvedEnd,
                nextLineStartMs = nextStart?.takeIf { it > line.startMs },
            )
            line.copy(endMs = finalEndMs, words = sanitizedWords)
        }
    }
}
