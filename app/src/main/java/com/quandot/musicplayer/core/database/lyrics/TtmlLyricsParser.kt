/**
 * TtmlLyricsParser — Apple Music & AMLL TTML lyrics parser built on Android's `XmlPullParser`.
 *
 * @remarks
 * Avoids heavy DOM/JAXB dependencies by streaming XML events directly. Handles AMLL metadata
 * extensions (`ttm:role="x-translation"`, `x-roman`, `x-bg`), `ttm:agent`, `itunes:song-part`,
 * all SMIL time variants, and exact whitespace preservation between `<span>` elements so
 * word-by-word karaoke rendering never concatenates adjacent words.
 *
 * @see LyricDocument
 * @see LrcLyricsParser
 * @see YamlLyricsParser
 */
package com.quandot.musicplayer.core.database.lyrics

// External SDK / Jetpack / third-party libraries
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import kotlin.math.roundToLong

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.EnhancementSource
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricWord

// ═══ Constants ═══
private const val DEFAULT_TRAILING_LINE_DURATION_MS = 5_000L
private const val ROLE_TRANSLATION = "x-translation"
private const val ROLE_ROMANIZATION = "x-roman"
private const val ROLE_BACKGROUND = "x-bg"
private val NEWLINE_INDENT_REGEX = Regex("""[\r\n]+\s*""")
private val HORIZONTAL_WHITESPACE_REGEX = Regex("""[ \t]+""")

// ═══ TTML Parser ═══
object TtmlLyricsParser {

    /**
     * Parses raw Apple Music / AMLL TTML XML into a unified [LyricDocument].
     */
    fun parse(
        rawXml: String,
        source: LyricSource = LyricSource.SIDECAR_TTML,
        trackDurationMs: Long = 0L
    ): LyricDocument? {
        val cleaned = rawXml.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return null

        return runCatching {
            val factory = XmlPullParserFactory.newInstance().apply {
                // Keep non-namespace-aware so community TTML files missing xmlns declarations still parse
                isNamespaceAware = false
            }
            val parser = factory.newPullParser().apply {
                setInput(StringReader(cleaned))
            }

            var title: String? = null
            val artists = mutableListOf<String>()
            var album: String? = null
            val songParts = mutableListOf<String>()
            val lines = mutableListOf<LyricLine>()
            val rawBlankTimestamps = mutableListOf<Long>()

            var inHead = false
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    val tag = localTagName(parser.name)
                    when {
                        tag.equals("head", ignoreCase = true) -> {
                            inHead = true
                        }
                        inHead && tag.equals("title", ignoreCase = true) -> {
                            val text = readElementText(parser).trim()
                            if (text.isNotEmpty() && title == null) title = text
                        }
                        inHead && tag.equals("meta", ignoreCase = true) -> {
                            val key = attrValue(parser, "key")
                            val value = attrValue(parser, "value")?.trim()
                            if (!key.isNullOrBlank() && !value.isNullOrBlank()) {
                                when (key.lowercase()) {
                                    "musicname", "title" -> if (title == null) title = value
                                    "artists", "artist" -> artists.add(value)
                                    "album" -> if (album == null) album = value
                                }
                            }
                        }
                        tag.equals("div", ignoreCase = true) -> {
                            val part = attrValue(parser, "song-part")?.trim()
                            if (!part.isNullOrEmpty() && part !in songParts) {
                                songParts.add(part)
                            }
                        }
                        tag.equals("p", ignoreCase = true) -> {
                            val pStart = parseSmilTimeToMs(attrValue(parser, "begin"))
                            val parsedParagraph = parseParagraph(parser)
                            if (parsedParagraph.isNotEmpty()) {
                                lines.addAll(parsedParagraph)
                            } else if (pStart != null) {
                                rawBlankTimestamps.add(pStart)
                            }
                        }
                    }
                } else if (eventType == XmlPullParser.END_TAG) {
                    if (localTagName(parser.name).equals("head", ignoreCase = true)) {
                        inHead = false
                    }
                }
                eventType = parser.next()
            }

            if (lines.isEmpty()) return null

            val sorted = lines.sortedBy { it.startMs }
            val finalized = finalizeLineEndTimes(sorted, trackDurationMs)
            val occupiedStarts = finalized.asSequence().map { it.startMs }.toHashSet()
            val blankTimestampsMs = rawBlankTimestamps
                .asSequence()
                .filter { it !in occupiedStarts }
                .distinct()
                .sorted()
                .toList()
            val allWords = finalized.flatMap { it.words }
            val hasIdenticalWordTimings = if (allWords.size > 1) {
                val firstStart = allWords.first().startMs
                val firstEnd = allWords.first().endMs
                allWords.all { it.startMs == firstStart && it.endMs == firstEnd }
            } else {
                false
            }
            val hasWords = !hasIdenticalWordTimings && finalized.any { line ->
                line.words.any { w -> w.startMs > 0L }
            }
            val hasMetadata = title != null || artists.isNotEmpty() || album != null || songParts.isNotEmpty()

            val hasEmbeddedEnhancement = finalized.any {
                !it.translation.isNullOrBlank() || !it.romanization.isNullOrBlank()
            }

            LyricDocument(
                lines = finalized,
                source = source,
                isWordSynced = hasWords,
                isInstrumental = false,
                metadata = if (hasMetadata) {
                    LyricMetadata(
                        title = title,
                        artist = artists.takeIf { it.isNotEmpty() }?.joinToString(", "),
                        album = album,
                        songParts = songParts
                    )
                } else {
                    null
                },
                blankTimestampsMs = blankTimestampsMs,
                enhancementSource = if (hasEmbeddedEnhancement) EnhancementSource.EMBEDDED else EnhancementSource.NONE,
            ).normalizedStatic()
        }.getOrNull()
    }

    /**
     * Converts SMIL / TTML clock and offset time strings into milliseconds.
     *
     * Supports `HH:MM:SS.mmm`, `MM:SS.mmm`, `SS.mmm`, `12.45s`, `12450ms`, and `m`/`h` suffixes.
     */
    fun parseSmilTimeToMs(raw: String?): Long? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null

        return when {
            s.endsWith("ms", ignoreCase = true) -> {
                s.dropLast(2).trim().replace(',', '.').toDoubleOrNull()?.roundToLong()?.coerceAtLeast(0L)
            }
            s.endsWith("s", ignoreCase = true) -> {
                s.dropLast(1).trim().replace(',', '.').toDoubleOrNull()?.let { (it * 1000.0).roundToLong().coerceAtLeast(0L) }
            }
            s.endsWith("m", ignoreCase = true) -> {
                s.dropLast(1).trim().replace(',', '.').toDoubleOrNull()?.let { (it * 60_000.0).roundToLong().coerceAtLeast(0L) }
            }
            s.endsWith("h", ignoreCase = true) -> {
                s.dropLast(1).trim().replace(',', '.').toDoubleOrNull()?.let { (it * 3_600_000.0).roundToLong().coerceAtLeast(0L) }
            }
            else -> {
                val parts = s.split(':')
                when (parts.size) {
                    3 -> {
                        val h = parts[0].toLongOrNull() ?: return null
                        val m = parts[1].toLongOrNull() ?: return null
                        val secMs = parseSecondsComponentToMs(parts[2]) ?: return null
                        (h * 3_600_000L + m * 60_000L + secMs).coerceAtLeast(0L)
                    }
                    2 -> {
                        val m = parts[0].toLongOrNull() ?: return null
                        val secMs = parseSecondsComponentToMs(parts[1]) ?: return null
                        (m * 60_000L + secMs).coerceAtLeast(0L)
                    }
                    1 -> parseSecondsComponentToMs(parts[0])?.coerceAtLeast(0L)
                    else -> null
                }
            }
        }
    }

    // ═══ Paragraph & Span Tree Parsing ═══

    private class SpanCollector(
        val startMs: Long?,
        val endMs: Long?,
        val agent: String?,
        val isBackgroundVocal: Boolean
    ) {
        val words = mutableListOf<LyricWord>()
        val untimedText = StringBuilder()
        val pendingText = StringBuilder()
        var hasContent = false
        val translations = mutableListOf<String>()
        val romanizations = mutableListOf<String>()
        val nestedBgLines = mutableListOf<LyricLine>()

        fun appendRawText(rawText: String, preserveNewlinesAsSpace: Boolean = false) {
            if (rawText.isEmpty()) return
            val normalized = if (preserveNewlinesAsSpace) {
                rawText.replace(NEWLINE_INDENT_REGEX, " ")
            } else {
                rawText.replace(NEWLINE_INDENT_REGEX, "")
            }
            if (normalized.isEmpty()) return
            if (!hasContent && normalized.isBlank()) {
                // Ignore formatting whitespace before the first content node inside <p>/<span>
                return
            }
            hasContent = true
            if (words.isNotEmpty()) {
                pendingText.append(normalized)
            } else {
                pendingText.append(normalized)
                untimedText.append(normalized)
            }
        }

        fun addTimedWord(wordStartMs: Long, wordEndMs: Long, wordText: String) {
            if (wordText.isEmpty()) return
            hasContent = true

            var prefixForNewWord = ""
            if (pendingText.isNotEmpty()) {
                val pending = pendingText.toString()
                pendingText.clear()
                if (words.isNotEmpty()) {
                    // Attach inter-span whitespace/punctuation to the previous word to preserve natural spacing
                    val prev = words.last()
                    words[words.lastIndex] = prev.copy(text = prev.text + pending)
                } else if (!pending.isBlank()) {
                    prefixForNewWord = pending
                }
            }

            val combined = prefixForNewWord + wordText
            words.add(
                LyricWord(
                    startMs = wordStartMs,
                    endMs = wordEndMs.coerceAtLeast(wordStartMs),
                    text = combined
                )
            )
        }

        fun mergeUntimedSpan(spanText: String) {
            if (spanText.isEmpty()) return
            if (!hasContent && spanText.isBlank()) return
            hasContent = true
            if (words.isNotEmpty()) {
                pendingText.append(spanText)
            } else {
                pendingText.append(spanText)
                untimedText.append(spanText)
            }
        }

        fun buildLine(fallbackStartMs: Long, fallbackEndMs: Long): LyricLine? {
            if (words.isNotEmpty()) {
                if (pendingText.isNotEmpty()) {
                    val trailing = pendingText.toString()
                    pendingText.clear()
                    if (!trailing.isBlank()) {
                        val prev = words.last()
                        words[words.lastIndex] = prev.copy(text = prev.text + trailing)
                    }
                }
                val joined = words.joinToString("") { it.text }.trim()
                if (joined.isEmpty()) return null
                val resolvedStart = startMs ?: if (isBackgroundVocal) {
                    words.first().startMs
                } else {
                    words.first().startMs.coerceAtLeast(fallbackStartMs)
                }
                val resolvedEnd = endMs ?: words.last().endMs.coerceAtLeast(resolvedStart)
                return LyricLine(
                    startMs = resolvedStart,
                    endMs = resolvedEnd.coerceAtLeast(resolvedStart),
                    text = joined,
                    words = words.toList(),
                    agent = agent,
                    isBackgroundVocal = isBackgroundVocal,
                    translation = translations.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                    romanization = romanizations.takeIf { it.isNotEmpty() }?.joinToString("\n")
                )
            }

            val plain = untimedText.toString()
                .replace(HORIZONTAL_WHITESPACE_REGEX, " ")
                .trim()
            if (plain.isEmpty()) return null
            val resolvedStart = startMs ?: fallbackStartMs
            val resolvedEnd = (endMs ?: fallbackEndMs).coerceAtLeast(resolvedStart)
            return LyricLine(
                startMs = resolvedStart,
                endMs = resolvedEnd,
                text = plain,
                words = emptyList(),
                agent = agent,
                isBackgroundVocal = isBackgroundVocal,
                translation = translations.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                romanization = romanizations.takeIf { it.isNotEmpty() }?.joinToString("\n")
            )
        }
    }

    private fun parseParagraph(parser: XmlPullParser): List<LyricLine> {
        val pStart = parseSmilTimeToMs(attrValue(parser, "begin"))
        val pDur = parseSmilTimeToMs(attrValue(parser, "dur"))
        val pEnd = parseSmilTimeToMs(attrValue(parser, "end"))
            ?: if (pStart != null && pDur != null) pStart + pDur else null
        val pAgent = attrValue(parser, "agent")?.trim()?.takeIf { it.isNotEmpty() }
        val pIsBg = attrValue(parser, "role")?.equals(ROLE_BACKGROUND, ignoreCase = true) == true

        val collector = SpanCollector(
            startMs = pStart,
            endMs = pEnd,
            agent = pAgent,
            isBackgroundVocal = pIsBg
        )
        collectElementBody(parser, elementTag = "p", collector = collector)

        val fallbackStart = pStart ?: 0L
        val fallbackEnd = pEnd ?: fallbackStart
        val mainLine = collector.buildLine(fallbackStart, fallbackEnd)
        val bgLines = collector.nestedBgLines

        if (mainLine == null && bgLines.isEmpty()) return emptyList()
        if (mainLine == null && bgLines.size == 1) {
            // Paragraph contained only a background vocal span plus optional p-level translation/romanization
            val bg = bgLines.first()
            return listOf(
                bg.copy(
                    translation = bg.translation ?: collector.translations.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                    romanization = bg.romanization ?: collector.romanizations.takeIf { it.isNotEmpty() }?.joinToString("\n")
                )
            )
        }

        val result = ArrayList<LyricLine>(1 + bgLines.size)
        if (mainLine != null) result.add(mainLine)
        result.addAll(bgLines)
        return result
    }

    private fun collectElementBody(
        parser: XmlPullParser,
        elementTag: String,
        collector: SpanCollector
    ) {
        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    collector.appendRawText(parser.text.orEmpty())
                }
                XmlPullParser.START_TAG -> {
                    val tag = localTagName(parser.name)
                    when {
                        tag.equals("br", ignoreCase = true) -> {
                            skipToElementEnd(parser, tag)
                            collector.appendRawText(" ", preserveNewlinesAsSpace = true)
                        }
                        tag.equals("span", ignoreCase = true) -> {
                            handleSpan(parser, collector)
                        }
                        else -> {
                            skipToElementEnd(parser, tag)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (localTagName(parser.name).equals(elementTag, ignoreCase = true)) {
                        return
                    }
                }
            }
            eventType = parser.next()
        }
    }

    private fun handleSpan(parser: XmlPullParser, parentCollector: SpanCollector) {
        val role = attrValue(parser, "role")?.trim()?.lowercase()
        when (role) {
            ROLE_TRANSLATION -> {
                val text = readElementText(parser).trim()
                if (text.isNotEmpty()) parentCollector.translations.add(text)
            }
            ROLE_ROMANIZATION -> {
                val text = readElementText(parser).trim()
                if (text.isNotEmpty()) parentCollector.romanizations.add(text)
            }
            ROLE_BACKGROUND -> {
                val bgStart = parseSmilTimeToMs(attrValue(parser, "begin"))
                val bgDur = parseSmilTimeToMs(attrValue(parser, "dur"))
                val bgEnd = parseSmilTimeToMs(attrValue(parser, "end"))
                    ?: if (bgStart != null && bgDur != null) bgStart + bgDur else null
                val bgAgent = attrValue(parser, "agent")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: parentCollector.agent

                val bgCollector = SpanCollector(
                    startMs = bgStart,
                    endMs = bgEnd,
                    agent = bgAgent,
                    isBackgroundVocal = true
                )
                collectElementBody(parser, elementTag = "span", collector = bgCollector)
                val fallbackStart = parentCollector.startMs ?: 0L
                val fallbackEnd = parentCollector.endMs ?: fallbackStart
                bgCollector.buildLine(fallbackStart, fallbackEnd)?.let {
                    parentCollector.nestedBgLines.add(it)
                }
                parentCollector.nestedBgLines.addAll(bgCollector.nestedBgLines)
            }
            else -> {
                val spanStart = parseSmilTimeToMs(attrValue(parser, "begin"))
                val spanDur = parseSmilTimeToMs(attrValue(parser, "dur"))
                val spanEnd = parseSmilTimeToMs(attrValue(parser, "end"))
                    ?: if (spanStart != null && spanDur != null) spanStart + spanDur else null

                if (spanStart != null) {
                    val spanCollector = SpanCollector(
                        startMs = spanStart,
                        endMs = spanEnd,
                        agent = parentCollector.agent,
                        isBackgroundVocal = parentCollector.isBackgroundVocal
                    )
                    collectElementBody(parser, elementTag = "span", collector = spanCollector)
                    // Propagate any nested translations/romanizations/background vocals inside timed span
                    parentCollector.translations.addAll(spanCollector.translations)
                    parentCollector.romanizations.addAll(spanCollector.romanizations)
                    parentCollector.nestedBgLines.addAll(spanCollector.nestedBgLines)

                    if (spanCollector.words.isNotEmpty()) {
                        for (w in spanCollector.words) {
                            parentCollector.addTimedWord(w.startMs, w.endMs, w.text)
                        }
                    } else {
                        val rawSpanText = spanCollector.untimedText.toString()
                        val resolvedEnd = spanEnd ?: spanStart
                        parentCollector.addTimedWord(spanStart, resolvedEnd, rawSpanText)
                    }
                } else {
                    // Untimed span wrapper (e.g. styling or container span)
                    val innerCollector = SpanCollector(
                        startMs = parentCollector.startMs,
                        endMs = parentCollector.endMs,
                        agent = parentCollector.agent,
                        isBackgroundVocal = parentCollector.isBackgroundVocal
                    )
                    collectElementBody(parser, elementTag = "span", collector = innerCollector)
                    parentCollector.translations.addAll(innerCollector.translations)
                    parentCollector.romanizations.addAll(innerCollector.romanizations)
                    parentCollector.nestedBgLines.addAll(innerCollector.nestedBgLines)

                    if (innerCollector.words.isNotEmpty()) {
                        for (w in innerCollector.words) {
                            parentCollector.addTimedWord(w.startMs, w.endMs, w.text)
                        }
                    } else {
                        parentCollector.mergeUntimedSpan(innerCollector.untimedText.toString())
                    }
                }
            }
        }
    }

    // ═══ Private Helpers ═══

    private fun parseSecondsComponentToMs(rawSec: String): Long? {
        val normalized = rawSec.trim().replace(',', '.')
        if (normalized.isEmpty()) return null
        val dotIdx = normalized.indexOf('.')
        if (dotIdx < 0) {
            val sec = normalized.toLongOrNull() ?: return null
            return sec * 1000L
        }
        val secPart = normalized.substring(0, dotIdx).ifEmpty { "0" }.toLongOrNull() ?: return null
        val fracPart = normalized.substring(dotIdx + 1)
        val millis = when (fracPart.length) {
            0 -> 0L
            1 -> (fracPart.toLongOrNull() ?: return null) * 100L
            2 -> (fracPart.toLongOrNull() ?: return null) * 10L
            else -> fracPart.take(3).toLongOrNull() ?: return null
        }
        return secPart * 1000L + millis
    }

    private fun finalizeLineEndTimes(lines: List<LyricLine>, trackDurationMs: Long): List<LyricLine> {
        if (lines.isEmpty()) return lines
        return lines.mapIndexed { idx, line ->
            val nextStart = (idx + 1 until lines.size)
                .asSequence()
                .map { lines[it].startMs }
                .firstOrNull { it > line.startMs }
            val resolvedEnd = if (line.endMs > line.startMs) {
                line.endMs
            } else {
                when {
                    nextStart != null -> nextStart
                    trackDurationMs > line.startMs -> trackDurationMs
                    else -> line.startMs + DEFAULT_TRAILING_LINE_DURATION_MS
                }
            }
            val fixedWords = if (line.words.isEmpty()) {
                emptyList()
            } else {
                line.words.mapIndexed { wIdx, w ->
                    val wEnd = if (w.endMs > w.startMs) {
                        w.endMs
                    } else {
                        val nextWordStart = (wIdx + 1 until line.words.size)
                            .asSequence()
                            .map { line.words[it].startMs }
                            .firstOrNull { it > w.startMs }
                        nextWordStart ?: resolvedEnd.coerceAtLeast(w.startMs)
                    }
                    if (wEnd != w.endMs) w.copy(endMs = wEnd) else w
                }
            }
            val (sanitizedWords, finalEndMs) = WordTimingSanitizer.sanitize(
                words = fixedWords,
                lineEndMs = resolvedEnd,
                nextLineStartMs = nextStart,
            )
            if (finalEndMs != line.endMs || sanitizedWords != line.words) {
                line.copy(endMs = finalEndMs, words = sanitizedWords)
            } else {
                line
            }
        }
    }

    private fun readElementText(parser: XmlPullParser): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0) {
            val event = parser.next()
            when (event) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> sb.append(parser.text.orEmpty())
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        return sb.toString()
    }

    private fun skipToElementEnd(parser: XmlPullParser, tagName: String) {
        var depth = 1
        while (depth > 0) {
            val event = parser.next()
            when (event) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> {
                    depth--
                    if (depth == 0 && localTagName(parser.name).equals(tagName, ignoreCase = true)) return
                }
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    private fun localTagName(rawName: String?): String =
        rawName?.substringAfter(':').orEmpty()

    private fun attrValue(parser: XmlPullParser, localName: String): String? {
        for (i in 0 until parser.attributeCount) {
            val name = parser.getAttributeName(i)
            if (name == localName || name.substringAfter(':') == localName) {
                return parser.getAttributeValue(i)
            }
        }
        return null
    }
}
