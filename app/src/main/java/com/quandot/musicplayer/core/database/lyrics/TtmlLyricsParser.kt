/** TtmlLyricsParser — Apple Music & AMLL TTML lyrics parser built on Android's `XmlPullParser`. */
package com.quandot.musicplayer.core.database.lyrics

import java.io.StringReader
import kotlin.math.roundToLong
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

import com.quandot.musicplayer.core.model.EnhancementSource
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricWord

// ═══ Constants ═══
private const val TTML_DEFAULT_TRAILING_LINE_DURATION_MS = 5_000L
private const val ROLE_TRANSLATION = "x-translation"
private const val ROLE_ROMANIZATION = "x-roman"
private const val ROLE_BACKGROUND = "x-bg"
private val NEWLINE_INDENT_REGEX = Regex("""[\r\n]+\s*""")
private val HORIZONTAL_WHITESPACE_REGEX = Regex("""[ \t]+""")

// ═══ TTML Parser ═══
object TtmlLyricsParser {
    private class SpanCollector(
        val startMs: Long?,
        val endMs: Long?,
        val agent: String?,
        val isBackgroundVocal: Boolean,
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
            val normalized = rawText.replace(NEWLINE_INDENT_REGEX, if (preserveNewlinesAsSpace) " " else "")
            if (normalized.isEmpty() || (!hasContent && normalized.isBlank())) return
            hasContent = true
            pendingText.append(normalized)
            if (words.isEmpty()) untimedText.append(normalized)
        }

        fun addTimedWord(wordStartMs: Long, wordEndMs: Long, wordText: String) {
            if (wordText.isEmpty()) return
            hasContent = true
            var prefixForNewWord = ""
            if (pendingText.isNotEmpty()) {
                val pending = pendingText.toString()
                pendingText.clear()
                if (words.isNotEmpty()) {
                    words[words.lastIndex] = words.last().let { it.copy(text = it.text + pending) }
                } else if (!pending.isBlank()) {
                    prefixForNewWord = pending
                }
            }
            words.add(LyricWord(wordStartMs, wordEndMs.coerceAtLeast(wordStartMs), prefixForNewWord + wordText))
        }

        fun mergeUntimedSpan(spanText: String) {
            if (spanText.isEmpty() || (!hasContent && spanText.isBlank())) return
            hasContent = true
            pendingText.append(spanText)
            if (words.isEmpty()) untimedText.append(spanText)
        }

        fun mergeMetadataFrom(other: SpanCollector) {
            translations.addAll(other.translations)
            romanizations.addAll(other.romanizations)
            nestedBgLines.addAll(other.nestedBgLines)
        }

        fun buildLine(fallbackStartMs: Long, fallbackEndMs: Long): LyricLine? {
            val tl = translations.takeIf { it.isNotEmpty() }?.joinToString("\n")
            val tr = romanizations.takeIf { it.isNotEmpty() }?.joinToString("\n")
            if (words.isNotEmpty()) {
                if (pendingText.isNotEmpty()) {
                    val trailing = pendingText.toString()
                    pendingText.clear()
                    if (!trailing.isBlank()) words[words.lastIndex] = words.last().let { it.copy(text = it.text + trailing) }
                }
                val joined = words.joinToString("") { it.text }.trim()
                if (joined.isEmpty()) return null
                val resolvedStart = startMs ?: if (isBackgroundVocal) words.first().startMs else words.first().startMs.coerceAtLeast(fallbackStartMs)
                val resolvedEnd = (endMs ?: words.last().endMs).coerceAtLeast(resolvedStart)
                return LyricLine(resolvedStart, resolvedEnd, joined, words.toList(), agent, isBackgroundVocal, tl, tr)
            }
            val plain = untimedText.toString().replace(HORIZONTAL_WHITESPACE_REGEX, " ").trim()
            if (plain.isEmpty()) return null
            val resolvedStart = startMs ?: fallbackStartMs
            val resolvedEnd = (endMs ?: fallbackEndMs).coerceAtLeast(resolvedStart)
            return LyricLine(resolvedStart, resolvedEnd, plain, emptyList(), agent, isBackgroundVocal, tl, tr)
        }
    }

    // ═══ Public API ═══
    fun parse(rawXml: String, source: LyricSource = LyricSource.SIDECAR_TTML, trackDurationMs: Long = 0L): LyricDocument? {
        val cleaned = rawXml.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return null
        return runCatching {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = false
                runCatching { setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            }
            val parser = factory.newPullParser().apply { setInput(StringReader(cleaned)) }
            var title: String? = null
            val artists = mutableListOf<String>()
            var album: String? = null
            val songParts = mutableListOf<String>()
            val headTranslations = HeadKeyedEnhancements()
            val headTransliterations = HeadKeyedEnhancements()
            val lines = mutableListOf<LyricLine>()
            val rawBlankTimestamps = mutableListOf<Long>()
            var inHead = false

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    val tag = localTagName(parser.name)
                    when {
                        tag.equals("head", ignoreCase = true) -> inHead = true
                        inHead && tag.equals("title", ignoreCase = true) -> {
                            val text = readElementTextPreservingBreaks(parser).trim()
                            if (text.isNotEmpty() && (title == null)) title = text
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
                        inHead && tag.equals("translation", ignoreCase = true) -> {
                            parseHeadEnhancementSection(parser, "translation", headTranslations)
                        }
                        inHead && tag.equals("transliteration", ignoreCase = true) -> {
                            parseHeadEnhancementSection(parser, "transliteration", headTransliterations)
                        }
                        tag.equals("div", ignoreCase = true) -> {
                            attrValue(parser, "song-part")?.trim()?.takeIf { it.isNotEmpty() && (it !in songParts) }?.let(songParts::add)
                        }
                        tag.equals("p", ignoreCase = true) -> {
                            val pStart = parseSmilTimeToMs(attrValue(parser, "begin"))
                            val parsedParagraph = parseParagraph(parser, headTranslations, headTransliterations)
                            if (parsedParagraph.isNotEmpty()) lines.addAll(parsedParagraph) else if (pStart != null) rawBlankTimestamps.add(pStart)
                        }
                    }
                } else if ((eventType == XmlPullParser.END_TAG) && localTagName(parser.name).equals("head", ignoreCase = true)) {
                    inHead = false
                }
                eventType = parser.next()
            }
            if (lines.isEmpty()) return null

            val (checkedLines, _) = WordTimingSanitizer.downgradeCorruptedWordSync(lines.sortedBy { it.startMs })
            val finalized = finalizeLineEndTimes(LyricLineSanitizer.deduplicateAndSort(checkedLines), trackDurationMs)
            val occupiedStarts = finalized.asSequence().map { it.startMs }.toHashSet()
            val blankTimestampsMs = rawBlankTimestamps.asSequence().filter { it !in occupiedStarts }.distinct().sorted().toList()
            val allWords = finalized.flatMap { it.words }
            val hasIdenticalWordTimings = (allWords.size > 1) && allWords.all { (it.startMs == allWords.first().startMs) && (it.endMs == allWords.first().endMs) }
            val hasWords = !hasIdenticalWordTimings && finalized.any { line -> line.words.any { it.startMs > 0L } }
            val hasMetadata = (title != null) || artists.isNotEmpty() || (album != null) || songParts.isNotEmpty()
            val hasEmbeddedEnhancement = finalized.any { !it.translation.isNullOrBlank() || !it.romanization.isNullOrBlank() }

            LyricDocument(
                lines = finalized,
                source = source,
                isWordSynced = hasWords,
                isInstrumental = false,
                metadata = if (hasMetadata) LyricMetadata(title, artists.takeIf { it.isNotEmpty() }?.joinToString(", "), album, songParts) else null,
                blankTimestampsMs = blankTimestampsMs,
                enhancementSource = if (hasEmbeddedEnhancement) EnhancementSource.EMBEDDED else EnhancementSource.NONE,
            ).normalizedStatic()
        }.getOrNull()
    }

    fun parseSmilTimeToMs(raw: String?): Long? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        return when {
            s.endsWith("ms", ignoreCase = true) -> s.dropLast(2).trim().replace(',', '.').toDoubleOrNull()?.roundToLong()?.coerceAtLeast(0L)
            s.endsWith("s", ignoreCase = true) -> s.dropLast(1).trim().replace(',', '.').toDoubleOrNull()?.let { (it * 1000.0).roundToLong().coerceAtLeast(0L) }
            s.endsWith("m", ignoreCase = true) -> s.dropLast(1).trim().replace(',', '.').toDoubleOrNull()?.let { (it * 60_000.0).roundToLong().coerceAtLeast(0L) }
            s.endsWith("h", ignoreCase = true) -> s.dropLast(1).trim().replace(',', '.').toDoubleOrNull()?.let { (it * 3_600_000.0).roundToLong().coerceAtLeast(0L) }
            else -> {
                val parts = s.split(':')
                when (parts.size) {
                    4 -> {
                        val h = parts[0].toLongOrNull() ?: return null
                        val m = parts[1].toLongOrNull() ?: return null
                        val sec = parts[2].toLongOrNull() ?: return null
                        val frames = parts[3].toLongOrNull() ?: return null
                        val frameMs = ((frames.coerceAtLeast(0L) * 1_000.0) / 30.0).roundToLong()
                        ((h * 3_600_000L) + (m * 60_000L) + (sec * 1_000L) + frameMs).coerceAtLeast(0L)
                    }
                    3 -> {
                        val h = parts[0].toLongOrNull() ?: return null
                        val m = parts[1].toLongOrNull() ?: return null
                        val secMs = parseSecondsComponentToMs(parts[2]) ?: return null
                        ((h * 3_600_000L) + (m * 60_000L) + secMs).coerceAtLeast(0L)
                    }
                    2 -> {
                        val m = parts[0].toLongOrNull() ?: return null
                        val secMs = parseSecondsComponentToMs(parts[1]) ?: return null
                        ((m * 60_000L) + secMs).coerceAtLeast(0L)
                    }
                    1 -> parseSecondsComponentToMs(parts[0])?.coerceAtLeast(0L)
                    else -> null
                }
            }
        }
    }

    // ═══ Paragraph & Span Tree Parsing ═══
    private class HeadKeyedEnhancements {
        val mainByKey = HashMap<String, String>()
        val bgByKey = HashMap<String, String>()
    }

    private fun parseHeadEnhancementSection(
        parser: XmlPullParser,
        sectionTag: String,
        target: HeadKeyedEnhancements,
    ) {
        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = localTagName(parser.name)
                    if (tag.equals("text", ignoreCase = true)) {
                        val forKey = attrValue(parser, "for")?.trim()?.takeIf { it.isNotEmpty() }
                        val (mainText, bgText) = readHeadTextEntry(parser)
                        if (forKey != null) {
                            if (!mainText.isNullOrBlank() && !target.mainByKey.containsKey(forKey)) {
                                target.mainByKey[forKey] = mainText
                            }
                            if (!bgText.isNullOrBlank() && !target.bgByKey.containsKey(forKey)) {
                                target.bgByKey[forKey] = bgText
                            }
                        }
                    } else {
                        skipToElementEnd(parser, tag)
                    }
                }
                XmlPullParser.END_TAG -> if (localTagName(parser.name).equals(sectionTag, ignoreCase = true)) return
            }
            eventType = parser.next()
        }
    }

    private fun readHeadTextEntry(parser: XmlPullParser): Pair<String?, String?> {
        val mainSb = StringBuilder()
        val bgSb = StringBuilder()
        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> mainSb.append(parser.text.orEmpty())
                XmlPullParser.START_TAG -> {
                    val tag = localTagName(parser.name)
                    when {
                        tag.equals("br", ignoreCase = true) -> {
                            skipToElementEnd(parser, tag)
                            mainSb.append(' ')
                        }
                        tag.equals("span", ignoreCase = true) -> {
                            val role = attrValue(parser, "role")?.trim()?.lowercase()
                            val spanText = readElementTextPreservingBreaks(parser)
                            if (role == ROLE_BACKGROUND) {
                                if (spanText.isNotBlank()) {
                                    if (bgSb.isNotEmpty()) bgSb.append(' ')
                                    bgSb.append(spanText.trim())
                                }
                            } else {
                                mainSb.append(spanText)
                            }
                        }
                        else -> mainSb.append(readElementTextPreservingBreaks(parser))
                    }
                }
                XmlPullParser.END_TAG -> if (localTagName(parser.name).equals("text", ignoreCase = true)) break
            }
            eventType = parser.next()
        }
        val main = mainSb.toString().replace(NEWLINE_INDENT_REGEX, " ").replace(HORIZONTAL_WHITESPACE_REGEX, " ").trim().ifEmpty { null }
        val bg = bgSb.toString().replace(NEWLINE_INDENT_REGEX, " ").replace(HORIZONTAL_WHITESPACE_REGEX, " ").trim().ifEmpty { null }
        return main to bg
    }

    private fun parseParagraph(
        parser: XmlPullParser,
        headTranslations: HeadKeyedEnhancements,
        headTransliterations: HeadKeyedEnhancements,
    ): List<LyricLine> {
        val pStart = parseSmilTimeToMs(attrValue(parser, "begin"))
        val pDur = parseSmilTimeToMs(attrValue(parser, "dur"))
        val pEnd = parseSmilTimeToMs(attrValue(parser, "end")) ?: if ((pStart != null) && (pDur != null)) pStart + pDur else null
        val pAgent = attrValue(parser, "agent")?.trim()?.takeIf { it.isNotEmpty() }
        val pIsBg = attrValue(parser, "role")?.equals(ROLE_BACKGROUND, ignoreCase = true) == true
        val pKey = attrValue(parser, "key")?.trim()?.takeIf { it.isNotEmpty() }
            ?: attrValue(parser, "id")?.trim()?.takeIf { it.isNotEmpty() }
        val collector = SpanCollector(pStart, pEnd, pAgent, pIsBg)
        collectElementBody(parser, "p", collector)

        val fallbackStart = pStart ?: 0L
        val headMainTl = pKey?.let(headTranslations.mainByKey::get)
        val headMainTr = pKey?.let(headTransliterations.mainByKey::get)
        val headBgTl = pKey?.let(headTranslations.bgByKey::get)
        val headBgTr = pKey?.let(headTransliterations.bgByKey::get)

        val rawMainLine = collector.buildLine(fallbackStart, pEnd ?: fallbackStart)
        val mainLine = rawMainLine?.let { line ->
            val resolvedTl = line.translation ?: if (pIsBg) headBgTl ?: headMainTl else headMainTl
            val resolvedTr = line.romanization ?: if (pIsBg) headBgTr ?: headMainTr else headMainTr
            if ((resolvedTl != line.translation) || (resolvedTr != line.romanization)) {
                line.copy(translation = resolvedTl, romanization = resolvedTr)
            } else {
                line
            }
        }
        val bgLines = collector.nestedBgLines.map { bg ->
            val resolvedTl = bg.translation ?: headBgTl
            val resolvedTr = bg.romanization ?: headBgTr
            if ((resolvedTl != bg.translation) || (resolvedTr != bg.romanization)) {
                bg.copy(translation = resolvedTl, romanization = resolvedTr)
            } else {
                bg
            }
        }
        if ((mainLine == null) && bgLines.isEmpty()) return emptyList()
        if ((mainLine == null) && (bgLines.size == 1)) {
            val bg = bgLines.first()
            return listOf(
                bg.copy(
                    translation = bg.translation ?: collector.translations.takeIf { it.isNotEmpty() }?.joinToString("\n") ?: headBgTl ?: headMainTl,
                    romanization = bg.romanization ?: collector.romanizations.takeIf { it.isNotEmpty() }?.joinToString("\n") ?: headBgTr ?: headMainTr,
                ),
            )
        }
        return buildList(1 + bgLines.size) {
            if (mainLine != null) add(mainLine)
            addAll(bgLines)
        }
    }

    private fun collectElementBody(parser: XmlPullParser, elementTag: String, collector: SpanCollector) {
        var eventType = parser.next()
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> collector.appendRawText(parser.text.orEmpty())
                XmlPullParser.START_TAG -> {
                    val tag = localTagName(parser.name)
                    when {
                        tag.equals("br", ignoreCase = true) -> { skipToElementEnd(parser, tag); collector.appendRawText(" ", preserveNewlinesAsSpace = true) }
                        tag.equals("span", ignoreCase = true) -> handleSpan(parser, collector)
                        else -> skipToElementEnd(parser, tag)
                    }
                }
                XmlPullParser.END_TAG -> if (localTagName(parser.name).equals(elementTag, ignoreCase = true)) return
            }
            eventType = parser.next()
        }
    }

    private fun handleSpan(parser: XmlPullParser, parentCollector: SpanCollector) {
        when (attrValue(parser, "role")?.trim()?.lowercase()) {
            ROLE_TRANSLATION -> readElementTextPreservingBreaks(parser).trim().takeIf { it.isNotEmpty() }?.let(parentCollector.translations::add)
            ROLE_ROMANIZATION -> readElementTextPreservingBreaks(parser).trim().takeIf { it.isNotEmpty() }?.let(parentCollector.romanizations::add)
            ROLE_BACKGROUND -> {
                val bgStart = parseSmilTimeToMs(attrValue(parser, "begin"))
                val bgDur = parseSmilTimeToMs(attrValue(parser, "dur"))
                val bgEnd = parseSmilTimeToMs(attrValue(parser, "end")) ?: if ((bgStart != null) && (bgDur != null)) bgStart + bgDur else null
                val bgCollector = SpanCollector(bgStart, bgEnd, attrValue(parser, "agent")?.trim()?.takeIf { it.isNotEmpty() } ?: parentCollector.agent, isBackgroundVocal = true)
                collectElementBody(parser, "span", bgCollector)
                val fallbackStart = parentCollector.startMs ?: 0L
                bgCollector.buildLine(fallbackStart, parentCollector.endMs ?: fallbackStart)?.let(parentCollector.nestedBgLines::add)
                parentCollector.nestedBgLines.addAll(bgCollector.nestedBgLines)
            }
            else -> {
                val spanStart = parseSmilTimeToMs(attrValue(parser, "begin"))
                val spanDur = parseSmilTimeToMs(attrValue(parser, "dur"))
                val spanEnd = parseSmilTimeToMs(attrValue(parser, "end")) ?: if ((spanStart != null) && (spanDur != null)) spanStart + spanDur else null
                val inner = SpanCollector(spanStart ?: parentCollector.startMs, if (spanStart != null) spanEnd else parentCollector.endMs, parentCollector.agent, parentCollector.isBackgroundVocal)
                collectElementBody(parser, "span", inner)
                parentCollector.mergeMetadataFrom(inner)
                if (inner.words.isNotEmpty()) {
                    inner.words.forEach { parentCollector.addTimedWord(it.startMs, it.endMs, it.text) }
                } else if (spanStart != null) {
                    parentCollector.addTimedWord(spanStart, spanEnd ?: spanStart, inner.untimedText.toString())
                } else {
                    parentCollector.mergeUntimedSpan(inner.untimedText.toString())
                }
            }
        }
    }

    private fun parseSecondsComponentToMs(rawSec: String): Long? {
        val normalized = rawSec.trim().replace(',', '.')
        if (normalized.isEmpty()) return null
        val dotIdx = normalized.indexOf('.')
        if (dotIdx < 0) return normalized.toLongOrNull()?.times(1000L)
        val secPart = normalized.substring(0, dotIdx).ifEmpty { "0" }.toLongOrNull() ?: return null
        val fracPart = normalized.substring(dotIdx + 1)
        val millis = when (fracPart.length) {
            0 -> 0L
            1 -> (fracPart.toLongOrNull() ?: return null) * 100L
            2 -> (fracPart.toLongOrNull() ?: return null) * 10L
            else -> fracPart.take(3).toLongOrNull() ?: return null
        }
        return (secPart * 1000L) + millis
    }

    private fun finalizeLineEndTimes(lines: List<LyricLine>, trackDurationMs: Long): List<LyricLine> {
        if (lines.isEmpty()) return lines
        return lines.mapIndexed { idx, line ->
            val nextStart = (idx + 1 until lines.size).asSequence().map { lines[it].startMs }.firstOrNull { it > line.startMs }
            val resolvedEnd = if (line.endMs > line.startMs) line.endMs else when {
                nextStart != null -> nextStart
                trackDurationMs > line.startMs -> trackDurationMs
                else -> line.startMs + TTML_DEFAULT_TRAILING_LINE_DURATION_MS
            }
            val fixedWords = if (line.words.isEmpty()) {
                emptyList()
            } else {
                line.words.mapIndexed { wIdx, w ->
                    val wEnd = if (w.endMs > w.startMs) {
                        w.endMs
                    } else {
                        ((wIdx + 1 until line.words.size).asSequence().map { line.words[it].startMs }.firstOrNull { it > w.startMs })
                            ?: resolvedEnd.coerceAtLeast(w.startMs)
                    }
                    if (wEnd != w.endMs) w.copy(endMs = wEnd) else w
                }
            }
            val (sanitizedWords, finalEndMs) = WordTimingSanitizer.sanitize(fixedWords, resolvedEnd, nextStart)
            if ((finalEndMs != line.endMs) || (sanitizedWords != line.words)) line.copy(endMs = finalEndMs, words = sanitizedWords) else line
        }
    }

    private fun readElementTextPreservingBreaks(parser: XmlPullParser): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> sb.append(parser.text.orEmpty())
                XmlPullParser.START_TAG -> {
                    val tag = localTagName(parser.name)
                    if (tag.equals("br", ignoreCase = true)) {
                        skipToElementEnd(parser, tag)
                        sb.append(' ')
                    } else {
                        depth++
                    }
                }
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        return sb.toString().replace(NEWLINE_INDENT_REGEX, " ").replace(HORIZONTAL_WHITESPACE_REGEX, " ")
    }

    private fun skipToElementEnd(parser: XmlPullParser, tagName: String) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> if ((--depth == 0) && localTagName(parser.name).equals(tagName, ignoreCase = true)) return
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    private fun localTagName(rawName: String?): String = rawName?.substringAfter(':').orEmpty()

    private fun attrValue(parser: XmlPullParser, localName: String): String? {
        for (i in 0 until parser.attributeCount) {
            val name = parser.getAttributeName(i)
            if ((name == localName) || (name.substringAfter(':') == localName)) return parser.getAttributeValue(i)
        }
        return null
    }
}
