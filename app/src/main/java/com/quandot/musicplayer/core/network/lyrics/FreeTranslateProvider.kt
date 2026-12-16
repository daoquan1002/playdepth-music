/**
 * FreeTranslateProvider — Zero-config online lyrics translation & transliteration provider.
 *
 * @remarks
 * Batches all non-blank lyric lines into a single request prefixed with rare Unicode brackets
 * (`⟦0⟧`, `⟦1⟧`, ...) so line indices never drift even when the translation engine inserts line
 * breaks. Supports Google Translate (`dt=t&dt=rm`, returning both translation and Japanese/CJK
 * romanization) by default, as well as user-configured LibreTranslate or Lingva endpoints.
 *
 * @see LyricsEnhancementProvider
 * @see ByokAiProvider
 */
package com.quandot.musicplayer.core.network.lyrics

// External SDK / Jetpack / third-party libraries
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

// Internal modules
import com.quandot.musicplayer.core.network.NetworkClients

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.EnhancementSource

// ═══ Constants ═══
private const val DEFAULT_GOOGLE_TRANSLATE_URL = "https://translate.googleapis.com/translate_a/single"
private const val CONNECT_TIMEOUT_SEC = 10L
private const val READ_TIMEOUT_SEC = 20L
private const val MAX_BATCH_CHARS = 4_200
private const val USER_AGENT = "Mozilla/5.0 (Android; PlayDepth)"
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private val INDEX_MARKER_REGEX = Regex("""⟦\s*(\d+)\s*⟧""")

// ═══ Provider ═══

class FreeTranslateProvider(
    private val customEndpoint: String = "",
    private val baseClient: OkHttpClient = defaultOkHttpClient(),
) : LyricsEnhancementProvider {

    private val json = Json { ignoreUnknownKeys = true }

    override val sourceType: EnhancementSource = EnhancementSource.FREE_API

    override suspend fun enhance(request: EnhancementRequest): Result<Map<Int, LineEnhancement>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val indexedNonBlank = request.lines.mapIndexedNotNull { idx, text ->
                    val cleaned = text.trim()
                    if (cleaned.isEmpty()) null else idx to cleaned
                }
                if (indexedNonBlank.isEmpty()) return@runCatching emptyMap()

                val chunks = splitIntoBatches(indexedNonBlank, MAX_BATCH_CHARS)
                val merged = LinkedHashMap<Int, LineEnhancement>(indexedNonBlank.size)
                val trimmedEndpoint = customEndpoint.trim()

                for (chunk in chunks) {
                    val payload = buildIndexedBatchPayload(chunk)
                    val chunkResult = when {
                        trimmedEndpoint.isEmpty() ->
                            executeGoogleTranslate(payload, request.targetLang, request.needTransliteration, request.needTranslation)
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
        runCatching {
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
    ): Map<Int, LineEnhancement> {
        val url = DEFAULT_GOOGLE_TRANSLATE_URL.toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("client", "gtx")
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

        baseClient.newCall(httpRequest).awaitCancellable().use { response ->
            if (!response.isSuccessful) {
                error("Google Translate HTTP ${response.code}")
            }
            val raw = response.body?.string().orEmpty()
            return parseGoogleTranslateJson(
                rawJson = raw,
                includeTransliteration = needTransliteration,
                includeTranslation = needTranslation,
            )
        }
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
            // Google Translate returns source romanization in element [3] of the trailing sentence tuple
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
                // Fallback when Google Translate strips ⟦n⟧ markers from the romanization tuple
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
            val tr = transliteratedByIdx[idx]?.takeIf { it.isNotBlank() }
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
