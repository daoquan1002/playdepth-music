/** FreeTranslateProvider — Zero-config online lyrics translation & transliteration provider. */
package com.quandot.musicplayer.core.network.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.runSuspendCatching
import com.quandot.musicplayer.core.database.lyrics.LyricsScriptDetector
import com.quandot.musicplayer.core.network.NetworkClients
import com.quandot.musicplayer.core.network.awaitCancellable

import com.quandot.musicplayer.core.model.EnhancementSource

// ═══ Constants ═══
private const val DEFAULT_GOOGLE_TRANSLATE_URL = "https://translate.googleapis.com/translate_a/single"
private const val GOOGLE_CLIENT_PRIMARY = "gtx"
private const val GOOGLE_CLIENT_FALLBACK = "dict-chrome-ex"
private const val CONNECT_TIMEOUT_SEC = 10L
private const val READ_TIMEOUT_SEC = 20L
private const val MAX_BATCH_CHARS = 4_200
private const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private val INDEX_MARKER_REGEX = Regex("""[⟦【]\s*(\d+)\s*[⟧】]""")

// ═══ Provider ═══

class FreeTranslateProvider(
    private val customEndpoint: String = "",
    private val baseClient: OkHttpClient = defaultOkHttpClient(),
    private val googleTranslateUrl: String = DEFAULT_GOOGLE_TRANSLATE_URL,
) : LyricsEnhancementProvider {

    private val json = Json { ignoreUnknownKeys = true }

    override val sourceType: EnhancementSource = EnhancementSource.FREE_API

    override suspend fun enhance(request: EnhancementRequest): Result<Map<Int, LineEnhancement>> =
        withContext(Dispatchers.IO) {
            runSuspendCatching {
                val indexedNonBlank = request.lines.mapIndexedNotNull { idx, text ->
                    val cleaned = text.trim()
                    if (cleaned.isEmpty()) null else idx to cleaned
                }
                if (indexedNonBlank.isEmpty()) return@runSuspendCatching emptyMap()

                val chunks = splitIntoBatches(indexedNonBlank, MAX_BATCH_CHARS)
                val merged = LinkedHashMap<Int, LineEnhancement>(indexedNonBlank.size)
                val trimmedEndpoint = customEndpoint.trim()

                for (chunk in chunks) {
                    val payload = buildIndexedBatchPayload(chunk)
                    val chunkResult = when {
                        trimmedEndpoint.isEmpty() ->
                            executeGoogleTranslate(
                                payload = payload,
                                targetLang = request.targetLang,
                                needTransliteration = request.needTransliteration,
                                needTranslation = request.needTranslation,
                                sourceLinesByIdx = chunk.toMap(),
                            )
                        isLingvaEndpoint(trimmedEndpoint) ->
                            executeLingva(trimmedEndpoint, payload, request.targetLang, request.needTranslation)
                        else ->
                            executeLibreTranslate(trimmedEndpoint, payload, request.targetLang, request.needTranslation)
                    }
                    merged.putAll(chunkResult)
                }
                merged
            }
        }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val payload = "⟦0⟧ Hello"
            val trimmedEndpoint = customEndpoint.trim()
            val result = when {
                trimmedEndpoint.isEmpty() ->
                    executeGoogleTranslate(payload, "vi", needTransliteration = false, needTranslation = true)
                isLingvaEndpoint(trimmedEndpoint) ->
                    executeLingva(trimmedEndpoint, payload, "vi", needTranslation = true)
                else ->
                    executeLibreTranslate(trimmedEndpoint, payload, "vi", needTranslation = true)
            }
            val sample = result[0]?.tl?.takeIf { it.isNotBlank() }
                ?: error("Empty response from translation endpoint")
            sample
        }
    }

    // ═══ HTTP Execution ═══

    private suspend fun executeGoogleTranslate(
        payload: String,
        targetLang: String,
        needTransliteration: Boolean,
        needTranslation: Boolean,
        sourceLinesByIdx: Map<Int, String> = emptyMap(),
    ): Map<Int, LineEnhancement> {
        val baseUrl = requireNotNull(googleTranslateUrl.toHttpUrlOrNull()) {
            "Invalid Google Translate URL"
        }
        val clients = arrayOf(GOOGLE_CLIENT_PRIMARY, GOOGLE_CLIENT_FALLBACK)
        var lastError: Throwable? = null
        for (clientId in clients) {
            val url = baseUrl.newBuilder()
                .addQueryParameter("client", clientId)
                .addQueryParameter("sl", "auto")
                .addQueryParameter("tl", targetLang)
                .addQueryParameter("dt", "t")
                .addQueryParameter("dt", "rm")
                .build()

            val body = FormBody.Builder(Charsets.UTF_8)
                .add("q", payload)
                .build()

            val httpRequest = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .post(body)
                .build()

            try {
                baseClient.newCall(httpRequest).awaitCancellable().use { response ->
                    if (!response.isSuccessful) {
                        val code = response.code
                        PDLog.w(PDLog.UI, "GOOGLE_TRANSLATE_ERR", "client=$clientId status=$code")
                        lastError = IllegalStateException("Google Translate HTTP $code")
                        if (code == 429 || code == 403 || code >= 500) {
                            continue
                        }
                        throw lastError
                    }
                    val raw = response.body?.string().orEmpty()
                    val parsed = parseGoogleTranslateJson(
                        rawJson = raw,
                        includeTransliteration = needTransliteration,
                        includeTranslation = needTranslation,
                        sourceLinesByIdx = sourceLinesByIdx,
                    )
                    if (parsed.isNotEmpty()) return parsed
                    PDLog.w(PDLog.UI, "GOOGLE_TRANSLATE_ERR", "client=$clientId reason=empty_or_unparsed len=${raw.length}")
                    lastError = IllegalStateException("Empty or unparsed response from Google Translate ($clientId)")
                }
            } catch (err: Throwable) {
                if (err is CancellationException) throw err
                lastError = err
                PDLog.w(PDLog.UI, "GOOGLE_TRANSLATE_ERR", "client=$clientId err=${err.message}")
            }
        }
        throw (lastError ?: IllegalStateException("Google Translate request failed"))
    }

    private suspend fun executeLibreTranslate(
        endpoint: String,
        payload: String,
        targetLang: String,
        needTranslation: Boolean,
    ): Map<Int, LineEnhancement> {
        if (!needTranslation) return emptyMap()
        val normalizedUrl = endpoint.trimEnd('/').let {
            if (it.endsWith("/translate")) it else "$it/translate"
        }
        val reqJson = buildJsonObject {
            put("q", payload)
            put("source", "auto")
            put("target", targetLang)
            put("format", "text")
        }.toString()

        val httpRequest = Request.Builder()
            .url(normalizedUrl)
            .header("User-Agent", USER_AGENT)
            .post(reqJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        baseClient.newCall(httpRequest).awaitCancellable().use { response ->
            if (!response.isSuccessful) error("LibreTranslate HTTP ${response.code}")
            val raw = response.body?.string().orEmpty()
            val translated = (json.parseToJsonElement(raw) as? JsonObject)
                ?.get("translatedText")?.jsonPrimitive?.contentOrNull.orEmpty()
            return parseIndexedBatchResponse(translated).mapValues { (_, text) ->
                LineEnhancement(tr = null, tl = text)
            }
        }
    }

    private suspend fun executeLingva(
        endpoint: String,
        payload: String,
        targetLang: String,
        needTranslation: Boolean,
    ): Map<Int, LineEnhancement> {
        if (!needTranslation) return emptyMap()
        val encoded = URLEncoder.encode(payload, "UTF-8").replace("+", "%20")
        val base = endpoint.trimEnd('/')
        val url = if (base.contains("/api/v1")) {
            "$base/auto/$targetLang/$encoded"
        } else {
            "$base/api/v1/auto/$targetLang/$encoded"
        }
        val httpRequest = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        baseClient.newCall(httpRequest).awaitCancellable().use { response ->
            if (!response.isSuccessful) error("Lingva HTTP ${response.code}")
            val raw = response.body?.string().orEmpty()
            val translated = (json.parseToJsonElement(raw) as? JsonObject)
                ?.get("translation")?.jsonPrimitive?.contentOrNull.orEmpty()
            return parseIndexedBatchResponse(translated).mapValues { (_, text) ->
                LineEnhancement(tr = null, tl = text)
            }
        }
    }

    private fun isLingvaEndpoint(endpoint: String): Boolean =
        endpoint.contains("lingva", ignoreCase = true) || endpoint.contains("/api/v1", ignoreCase = true)

    // ═══ Pure Parsing Helpers (Unit-Testable) ═══

    internal fun parseGoogleTranslateJson(
        rawJson: String,
        includeTransliteration: Boolean,
        includeTranslation: Boolean,
        sourceLinesByIdx: Map<Int, String> = emptyMap(),
    ): Map<Int, LineEnhancement> {
        val root = json.parseToJsonElement(rawJson).jsonArray
        val sentences = root.getOrNull(0) as? JsonArray ?: return emptyMap()

        val translationBuilder = StringBuilder()
        val transliterationBuilder = StringBuilder()

        for (entry in sentences) {
            val arr = entry as? JsonArray ?: continue
            val translatedPart = (arr.getOrNull(0) as? JsonPrimitive)?.contentOrNull
            if (!translatedPart.isNullOrEmpty()) {
                translationBuilder.append(translatedPart)
            }
            val sourceRomanPart = (arr.getOrNull(3) as? JsonPrimitive)?.contentOrNull
            if (!sourceRomanPart.isNullOrEmpty()) {
                if (transliterationBuilder.isNotEmpty()) transliterationBuilder.append('\n')
                transliterationBuilder.append(sourceRomanPart)
            }
        }

        val translatedByIdx = if (includeTranslation) {
            parseIndexedBatchResponse(translationBuilder.toString())
        } else {
            emptyMap()
        }
        val transliteratedByIdx = if (includeTransliteration) {
            val markerParsed = parseIndexedBatchResponse(transliterationBuilder.toString())
            if (markerParsed.isNotEmpty() || translatedByIdx.isEmpty()) {
                markerParsed
            } else {
                val rawLines = transliterationBuilder.toString()
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toList()
                if (rawLines.size == translatedByIdx.size) {
                    translatedByIdx.keys.zip(rawLines).toMap()
                } else {
                    emptyMap()
                }
            }
        } else {
            emptyMap()
        }

        val allIndices = LinkedHashSet<Int>().apply {
            addAll(translatedByIdx.keys)
            addAll(transliteratedByIdx.keys)
        }
        val result = LinkedHashMap<Int, LineEnhancement>(allIndices.size)
        for (idx in allIndices) {
            val rawTr = transliteratedByIdx[idx]?.takeIf { it.isNotBlank() }
            val sourceText = sourceLinesByIdx[idx]
            val tr = if (sourceText != null) {
                LyricsScriptDetector.sanitizeTransliteration(sourceText, rawTr)
            } else {
                rawTr
            }
            val tl = translatedByIdx[idx]?.takeIf { it.isNotBlank() }
            if (tr != null || tl != null) {
                result[idx] = LineEnhancement(tr = tr, tl = tl)
            }
        }
        return result
    }

    companion object {
        fun defaultOkHttpClient(): OkHttpClient =
            NetworkClients.sharedBaseClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
                .callTimeout(30L, TimeUnit.SECONDS)
                .build()

        internal fun buildIndexedBatchPayload(indexedLines: List<Pair<Int, String>>): String =
            indexedLines.joinToString("\n") { (idx, text) ->
                "⟦$idx⟧ ${text.replace('\n', ' ').trim()}"
            }

        internal fun parseIndexedBatchResponse(rawText: String): Map<Int, String> {
            if (rawText.isBlank()) return emptyMap()
            val matches = INDEX_MARKER_REGEX.findAll(rawText).toList()
            if (matches.isEmpty()) return emptyMap()

            val result = LinkedHashMap<Int, String>(matches.size)
            for (i in matches.indices) {
                val match = matches[i]
                val lineIdx = match.groupValues[1].toIntOrNull() ?: continue
                val start = match.range.last + 1
                val end = if (i + 1 < matches.size) matches[i + 1].range.first else rawText.length
                val value = rawText.substring(start, end)
                    .replace(Regex("""[\r\n]+"""), " ")
                    .trim()
                if (value.isNotEmpty()) {
                    result[lineIdx] = value
                }
            }
            return result
        }

        internal fun splitIntoBatches(
            indexedLines: List<Pair<Int, String>>,
            maxChars: Int,
        ): List<List<Pair<Int, String>>> {
            if (indexedLines.isEmpty()) return emptyList()
            val batches = ArrayList<List<Pair<Int, String>>>()
            var current = ArrayList<Pair<Int, String>>()
            var currentLen = 0
            for (entry in indexedLines) {
                val entryLen = entry.second.length + 10
                if (current.isNotEmpty() && currentLen + entryLen > maxChars) {
                    batches.add(current)
                    current = ArrayList()
                    currentLen = 0
                }
                current.add(entry)
                currentLen += entryLen
            }
            if (current.isNotEmpty()) batches.add(current)
            return batches
        }
    }
}
