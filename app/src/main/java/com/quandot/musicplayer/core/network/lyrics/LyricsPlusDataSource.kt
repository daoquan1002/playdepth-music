/** LyricsPlusDataSource — HTTP client for the open-source LyricsPlus (YouLy+) V2 lyrics API. */
package com.quandot.musicplayer.core.network.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

import com.quandot.musicplayer.BuildConfig
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricWord
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.network.awaitCancellable
import com.quandot.musicplayer.core.network.readUtf8Bounded
import com.quandot.musicplayer.core.database.lyrics.LyricLineSanitizer
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.database.lyrics.WordTimingSanitizer
import com.quandot.musicplayer.core.database.lyrics.YamlLyricsParser

// ═══ Constants ═══
private const val LYRICSPLUS_REPO_URL = "https://github.com/ibratabian17/LyricsPlus"
private const val PLAYDEPTH_REPO_URL = "https://github.com/daoquan1002/playdepth-music"
private const val DEFAULT_TRAILING_LINE_DURATION_MS = 5_000L

private val LYRICSPLUS_MIRRORS = listOf(
    "https://lyricsplus.binimum.org",
    "https://lyricsplus.prjktla.workers.dev"
)

// ═══ LyricsPlus Client ═══
class LyricsPlusDataSource(
    private val client: OkHttpClient = LrcLibDataSource.defaultOkHttpClient(),
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val mirrors: List<String> = LYRICSPLUS_MIRRORS
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val userAgent: String = "PlayDepth/$versionName ($PLAYDEPTH_REPO_URL)"

    suspend fun fetchLyrics(query: LyricsTrackQuery): LrcLibOutcome = withContext(Dispatchers.IO) {
        val rawTitle = query.title.trim()
        val rawArtist = query.artist.trim()
        if (rawTitle.isEmpty() || isUnknownArtistName(rawArtist)) {
            return@withContext LrcLibOutcome.NotFound
        }
        val rawAlbum = query.album.trim().takeUnless { isUnknownAlbumName(it) }
        val durationSec = if (query.durationMs > 0L) (query.durationMs / 1000L).coerceAtLeast(1L) else 0L

        var lastError: String? = null
        var anyNotFound = false

        for (mirrorBase in mirrors) {
            val urlBuilder = mirrorBase.toHttpUrl().newBuilder()
                .addPathSegments("v2/lyrics/get")
                .addQueryParameter("title", rawTitle)
                .addQueryParameter("artist", rawArtist)
            if (!rawAlbum.isNullOrBlank()) {
                urlBuilder.addQueryParameter("album", rawAlbum)
            }
            if (durationSec > 0L) {
                urlBuilder.addQueryParameter("duration", durationSec.toString())
            }

            val request = Request.Builder()
                .url(urlBuilder.build())
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .get()
                .build()

            try {
                client.newCall(request).awaitCancellable().use { response ->
                    when {
                        response.code == 404 -> {
                            val errBody = response.body?.readUtf8Bounded(2 * 1024 * 1024).orEmpty()
                            if (errBody.contains("cloudflare", ignoreCase = true) && errBody.contains("Error 10", ignoreCase = true)) {
                                lastError = "HTTP 404 (Cloudflare error)"
                            } else {
                                anyNotFound = true
                            }
                        }
                        response.isSuccessful -> {
                            val body = response.body?.readUtf8Bounded(2 * 1024 * 1024).orEmpty()
                            val parsed = parseV2Response(body, query)
                            if (parsed != null) {
                                return@withContext parsed
                            }
                            anyNotFound = true
                        }
                        else -> {
                            lastError = "HTTP ${response.code}"
                        }
                    }
                }
            } catch (e: IOException) {
                lastError = e.message ?: "Network error"
            }
        }

        val finalError = lastError
        if (anyNotFound) LrcLibOutcome.NotFound
        else if (finalError != null) LrcLibOutcome.TransientError(finalError)
        else LrcLibOutcome.TransientError("LyricsPlus unavailable")
    }

    // ═══ V2 JSON Parsing ═══

    private fun parseV2Response(body: String, query: LyricsTrackQuery): LrcLibOutcome.Found? {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val lyricsArr = (root["lyrics"] as? JsonArray) ?: (root["lines"] as? JsonArray) ?: return null
        if (lyricsArr.isEmpty()) return null

        val lines = ArrayList<LyricLine>(lyricsArr.size)
        val rawBlankTimestamps = ArrayList<Long>()
        for (item in lyricsArr) {
            val obj = item as? JsonObject ?: continue
            val rawLineText = obj.stringField("text")
            val startMs = obj.longField("time", "startTime", "start_ms")
                ?: if (!rawLineText.isNullOrBlank()) 0L else continue
            val durMs = obj.longField("duration")
            val explicitEnd = obj.longField("endTime", "end_ms")
            val endMs = explicitEnd ?: if (durMs != null && durMs > 0L) startMs + durMs else startMs

            val elementObj = obj["element"] as? JsonObject
            val isBg = obj.boolField("isBackground", "is_background_vocal")
                ?: elementObj?.boolField("isBackground")
                ?: false
            val agent = obj.stringField("agent") ?: elementObj?.stringField("singer")

            val sylArr = (obj["syllabus"] as? JsonArray) ?: (obj["syllables"] as? JsonArray)
            val mainWords = ArrayList<LyricWord>()
            val bgWords = ArrayList<LyricWord>()
            if (sylArr != null && sylArr.isNotEmpty()) {
                for (sItem in sylArr) {
                    val sObj = sItem as? JsonObject ?: continue
                    val wText = sObj.stringField("text") ?: continue
                    if (wText.isEmpty()) continue
                    val wStart = sObj.longField("time", "startTime", "start_ms") ?: startMs
                    val wDur = sObj.longField("duration")
                    val wEnd = sObj.longField("endTime", "end_ms")
                        ?: if (wDur != null && wDur > 0L) wStart + wDur else wStart
                    val wElem = sObj["element"] as? JsonObject
                    val sylIsBg = sObj.boolField("isBackground", "is_background_vocal")
                        ?: wElem?.boolField("isBackground")
                        ?: false
                    val word = LyricWord(
                        startMs = wStart.coerceAtLeast(0L),
                        endMs = wEnd.coerceAtLeast(wStart.coerceAtLeast(0L)),
                        text = wText
                    )
                    if (!isBg && sylIsBg) {
                        bgWords.add(word)
                    } else {
                        mainWords.add(word)
                    }
                }
            }

            val rawText = if (bgWords.isNotEmpty() && mainWords.isNotEmpty()) {
                mainWords.joinToString("") { it.text }.trim()
            } else {
                rawLineText?.trim()
                    ?: mainWords.joinToString("") { it.text }.trim()
            }
            if (rawText.isEmpty() && mainWords.isEmpty() && bgWords.isEmpty()) {
                rawBlankTimestamps.add(startMs.coerceAtLeast(0L))
                continue
            }

            if (mainWords.isNotEmpty() || rawText.isNotEmpty()) {
                val sortedWords = if (mainWords.size > 1) mainWords.sortedBy { it.startMs } else mainWords
                val mainStart = if (bgWords.isNotEmpty() && sortedWords.isNotEmpty()) {
                    sortedWords.first().startMs
                } else {
                    startMs.coerceAtLeast(0L)
                }
                val mainEnd = if (bgWords.isNotEmpty() && sortedWords.isNotEmpty()) {
                    maxOf(mainStart, sortedWords.maxOf { it.endMs })
                } else {
                    endMs.coerceAtLeast(mainStart)
                }
                lines.add(
                    LyricLine(
                        startMs = mainStart,
                        endMs = mainEnd,
                        text = rawText.ifEmpty { sortedWords.joinToString("") { it.text }.trim() },
                        words = sortedWords,
                        agent = agent?.takeIf { it.isNotBlank() },
                        isBackgroundVocal = isBg
                    )
                )
            }
            if (bgWords.isNotEmpty()) {
                val sortedBgWords = if (bgWords.size > 1) bgWords.sortedBy { it.startMs } else bgWords
                val bgText = sortedBgWords.joinToString("") { it.text }.trim()
                if (bgText.isNotEmpty()) {
                    val bgStart = sortedBgWords.first().startMs
                    val bgEnd = maxOf(bgStart, sortedBgWords.maxOf { it.endMs })
                    lines.add(
                        LyricLine(
                            startMs = bgStart,
                            endMs = bgEnd,
                            text = bgText,
                            words = sortedBgWords,
                            agent = agent?.takeIf { it.isNotBlank() },
                            isBackgroundVocal = true
                        )
                    )
                }
            }
        }

        if (lines.isEmpty()) return null
        val sortedRaw = lines.sortedBy { it.startMs }
        val (checkedLines, downgradedToLineSync) = WordTimingSanitizer.downgradeCorruptedWordSync(sortedRaw)
        val dedupedLines = LyricLineSanitizer.deduplicateAndSort(checkedLines)
        val sanitizedFinalized = dedupedLines.mapIndexed { idx, line ->
            val nextStart = (idx + 1 until dedupedLines.size)
                .asSequence()
                .map { dedupedLines[it].startMs }
                .firstOrNull { it > line.startMs }
            val resolvedEnd = if (line.endMs > line.startMs) {
                line.endMs
            } else {
                when {
                    nextStart != null -> nextStart
                    query.durationMs > line.startMs -> query.durationMs
                    else -> line.startMs + DEFAULT_TRAILING_LINE_DURATION_MS
                }
            }
            if (downgradedToLineSync || line.words.isEmpty()) {
                if (resolvedEnd != line.endMs) line.copy(endMs = resolvedEnd) else line
            } else {
                val fixedWords = line.words.mapIndexed { wIdx, w ->
                    val wEnd = if (w.endMs > w.startMs) {
                        w.endMs
                    } else {
                        line.words.getOrNull(wIdx + 1)?.startMs?.takeIf { it > w.startMs }
                            ?: resolvedEnd.coerceAtLeast(w.startMs)
                    }
                    if (wEnd != w.endMs) w.copy(endMs = wEnd) else w
                }
                val (sanitizedWords, finalEndMs) = WordTimingSanitizer.sanitize(
                    words = fixedWords,
                    lineEndMs = resolvedEnd,
                    nextLineStartMs = nextStart,
                )
                line.copy(endMs = finalEndMs, words = sanitizedWords)
            }
        }

        val allWords = sanitizedFinalized.flatMap { it.words }
        val hasIdenticalWordTimings = if (allWords.size > 1) {
            val firstStart = allWords.first().startMs
            val firstEnd = allWords.first().endMs
            allWords.all { it.startMs == firstStart && it.endMs == firstEnd }
        } else {
            false
        }
        val hasWords = !hasIdenticalWordTimings && sanitizedFinalized.any { line ->
            line.words.any { w -> w.startMs > 0L || w.endMs > 0L }
        }
        val metadata = LyricMetadata(
            title = query.title.takeIf { it.isNotBlank() },
            artist = query.artist.takeIf { it.isNotBlank() },
            album = query.album.takeIf { it.isNotBlank() },
            providerName = "LyricsPlus",
            providerUrl = LYRICSPLUS_REPO_URL
        )
        val occupiedStarts = sanitizedFinalized.asSequence().map { it.startMs }.toHashSet()
        val blankTimestampsMs = rawBlankTimestamps
            .asSequence()
            .filter { it !in occupiedStarts }
            .distinct()
            .sorted()
            .toList()
        val rawDocument = LyricDocument(
            lines = sanitizedFinalized,
            source = LyricSource.LRCLIB_REMOTE,
            isWordSynced = hasWords,
            isInstrumental = false,
            metadata = metadata,
            blankTimestampsMs = blankTimestampsMs,
        )
        if (!rawDocument.isSynced) {
            val staticDoc = rawDocument.normalizedStatic()
            val hasRichLineText = staticDoc.lines.any {
                !it.translation.isNullOrBlank() || !it.romanization.isNullOrBlank()
            }
            return if (!hasRichLineText) {
                LrcLibOutcome.Found(
                    document = staticDoc,
                    rawContent = staticDoc.lines.joinToString("\n") { it.text },
                    format = CachedLyricFormat.PLAIN
                )
            } else {
                LrcLibOutcome.Found(
                    document = staticDoc,
                    rawContent = YamlLyricsParser.encode(staticDoc, includeTimings = false),
                    format = CachedLyricFormat.YAML
                )
            }
        }
        return LrcLibOutcome.Found(
            document = rawDocument,
            rawContent = YamlLyricsParser.encode(rawDocument, includeTimings = true),
            format = CachedLyricFormat.YAML
        )
    }

    private fun JsonObject.stringField(vararg keys: String): String? {
        for (k in keys) {
            val v = (this[k] as? JsonPrimitive)?.contentOrNull
            if (v != null) return v
        }
        return null
    }

    private fun JsonObject.longField(vararg keys: String): Long? {
        for (k in keys) {
            val prim = this[k] as? JsonPrimitive ?: continue
            prim.longOrNull?.let { return it }
            prim.contentOrNull?.toDoubleOrNull()?.toLong()?.let { return it }
        }
        return null
    }

    private fun JsonObject.boolField(vararg keys: String): Boolean? {
        for (k in keys) {
            val v = (this[k] as? JsonPrimitive)?.booleanOrNull
            if (v != null) return v
        }
        return null
    }
}
