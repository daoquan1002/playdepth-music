/** ByokAiProvider — Bring-Your-Own-Key LLM & DeepL lyrics enhancement provider. */
package com.quandot.musicplayer.core.network.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.concurrent.TimeUnit

import com.quandot.musicplayer.core.common.runSuspendCatching
import com.quandot.musicplayer.core.database.lyrics.LyricsScriptDetector
import com.quandot.musicplayer.core.network.NetworkClients
import com.quandot.musicplayer.core.network.awaitCancellable
import com.quandot.musicplayer.core.network.isPrivateOrLoopbackHost

import com.quandot.musicplayer.core.model.ByokProviderType
import com.quandot.musicplayer.core.model.EnhancementSource

// ═══ Constants ═══
private const val CONNECT_TIMEOUT_SEC = 12L
private const val READ_TIMEOUT_SEC = 45L
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private val CODE_FENCE_REGEX = Regex("""^```(?:json)?\s*|\s*```$""", RegexOption.IGNORE_CASE)

// ═══ Serialization DTOs ═══

@Serializable
internal data class CompactInputLine(
    val i: Int,
    val t: String,
)

@Serializable
internal data class ByokOutputLine(
    val i: Int,
    val tr: String? = null,
    val tl: String? = null,
)

@Serializable
internal data class ByokOutputEnvelope(
    val lines: List<ByokOutputLine> = emptyList(),
)

// ═══ Provider ═══

class ByokAiProvider(
    private val providerType: ByokProviderType,
    private val apiKey: String,
    private val model: String = providerType.defaultModel,
    private val baseUrl: String = providerType.defaultBaseUrl,
    private val baseClient: OkHttpClient = defaultOkHttpClient(),
) : LyricsEnhancementProvider {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override val sourceType: EnhancementSource = EnhancementSource.BYOK

    override suspend fun enhance(request: EnhancementRequest): Result<Map<Int, LineEnhancement>> =
        withContext(Dispatchers.IO) {
            runSuspendCatching {
                require(apiKey.isNotBlank()) { "API key is required" }
                requireSecureByokEndpoint(baseUrl.trim().ifEmpty { providerType.defaultBaseUrl })
                val inputLines = request.lines.mapIndexedNotNull { idx, text ->
                    val cleaned = text.trim()
                    if (cleaned.isEmpty()) null else CompactInputLine(i = idx, t = cleaned)
                }
                if (inputLines.isEmpty()) return@runSuspendCatching emptyMap()

                val rawMap = when (providerType) {
                    ByokProviderType.GEMINI -> executeGemini(inputLines, request)
                    ByokProviderType.OPENAI_COMPATIBLE,
                    ByokProviderType.OTHER -> executeOpenAiCompatible(inputLines, request)
                    ByokProviderType.DEEPL -> executeDeepL(inputLines, request)
                }
                val sourceByIdx = inputLines.associate { it.i to it.t }
                val sanitized = LinkedHashMap<Int, LineEnhancement>(rawMap.size)
                for ((idx, item) in rawMap) {
                    val sourceText = sourceByIdx[idx]
                    val nextTr = if (sourceText != null) {
                        LyricsScriptDetector.sanitizeTransliteration(sourceText, item.tr)
                    } else {
                        item.tr
                    }
                    if (nextTr != null || item.tl != null) {
                        sanitized[idx] = LineEnhancement(tr = nextTr, tl = item.tl)
                    }
                }
                sanitized
            }
        }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            require(apiKey.isNotBlank()) { "API key is required" }
            requireSecureByokEndpoint(baseUrl.trim().ifEmpty { providerType.defaultBaseUrl })
            val probeLines = listOf(CompactInputLine(i = 0, t = "Hello world"))
            val dummyAnalysis = com.quandot.musicplayer.core.database.lyrics.ScriptAnalysisResult(
                primaryScript = com.quandot.musicplayer.core.database.lyrics.DetectedScript.LATIN,
                supportsOfflineIcu = false,
                requiresOnlineTransliteration = false,
                skipEnhancement = false,
            )
            val probeReq = EnhancementRequest(
                lines = listOf("Hello world"),
                targetLang = "vi",
                needTransliteration = false,
                needTranslation = true,
                scriptAnalysis = dummyAnalysis,
            )
            val result = when (providerType) {
                ByokProviderType.GEMINI -> executeGemini(probeLines, probeReq)
                ByokProviderType.OPENAI_COMPATIBLE,
                ByokProviderType.OTHER -> executeOpenAiCompatible(probeLines, probeReq)
                ByokProviderType.DEEPL -> executeDeepL(probeLines, probeReq)
            }
            result[0]?.tl?.takeIf { it.isNotBlank() } ?: "OK"
        }
    }

    // ═══ Gemini Execution ═══

    private suspend fun executeGemini(
        inputLines: List<CompactInputLine>,
        request: EnhancementRequest,
    ): Map<Int, LineEnhancement> {
        val resolvedModel = model.trim().ifEmpty { ByokProviderType.GEMINI.defaultModel }
        require(resolvedModel.isNotBlank()) { "Gemini model ID is required" }
        val resolvedBase = baseUrl.trim().trimEnd('/').ifEmpty { ByokProviderType.GEMINI.defaultBaseUrl }
        val url = "$resolvedBase/v1beta/models/$resolvedModel:generateContent"

        val systemPrompt = buildSystemPrompt(request)
        val userPayload = json.encodeToString(inputLines)

        val requestJson = buildJsonObject {
            putJsonObject("systemInstruction") {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", systemPrompt) })
                })
            }
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", userPayload) })
                    })
                })
            })
            putJsonObject("generationConfig") {
                put("responseMimeType", "application/json")
                put("temperature", 0.2)
            }
        }.toString()

        val httpRequest = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey.trim())
            .post(requestJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        baseClient.newCall(httpRequest).awaitCancellable().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error(formatConciseHttpError(response.code, raw))
            }
            return parseGeminiResponse(raw, request.needTransliteration, request.needTranslation)
        }
    }

    // ═══ OpenAI-Compatible Execution ═══

    private suspend fun executeOpenAiCompatible(
        inputLines: List<CompactInputLine>,
        request: EnhancementRequest,
    ): Map<Int, LineEnhancement> {
        val resolvedModel = model.trim().ifEmpty {
            if (providerType == ByokProviderType.OTHER) {
                error("Model is required")
            } else {
                ByokProviderType.OPENAI_COMPATIBLE.defaultModel
            }
        }
        val resolvedBase = baseUrl.trim().trimEnd('/').ifEmpty {
            if (providerType == ByokProviderType.OTHER) {
                error("Base URL is required")
            } else {
                ByokProviderType.OPENAI_COMPATIBLE.defaultBaseUrl
            }
        }
        val url = if (resolvedBase.endsWith("/chat/completions")) {
            resolvedBase
        } else {
            "$resolvedBase/chat/completions"
        }

        val systemPrompt = buildSystemPrompt(request)
        val userPayload = json.encodeToString(inputLines)

        val requestJson = buildJsonObject {
            put("model", resolvedModel)
            put("temperature", 0.2)
            putJsonObject("response_format") {
                put("type", "json_object")
            }
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userPayload)
                })
            })
        }.toString()

        val httpRequest = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .post(requestJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        baseClient.newCall(httpRequest).awaitCancellable().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error(formatConciseHttpError(response.code, raw))
            }
            return parseOpenAiResponse(raw, request.needTransliteration, request.needTranslation)
        }
    }

    // ═══ DeepL Execution ═══

    private suspend fun executeDeepL(
        inputLines: List<CompactInputLine>,
        request: EnhancementRequest,
    ): Map<Int, LineEnhancement> {
        if (!request.needTranslation) return emptyMap()
        val trimmedKey = apiKey.trim()
        val resolvedBase = baseUrl.trim().trimEnd('/').ifEmpty {
            if (trimmedKey.endsWith(":fx")) "https://api-free.deepl.com" else "https://api.deepl.com"
        }
        val url = if (resolvedBase.endsWith("/v2/translate")) resolvedBase else "$resolvedBase/v2/translate"

        val requestJson = buildJsonObject {
            put("text", buildJsonArray {
                for (line in inputLines) {
                    add(kotlinx.serialization.json.JsonPrimitive(line.t))
                }
            })
            put("target_lang", mapToDeepLTargetLang(request.targetLang))
        }.toString()

        val httpRequest = Request.Builder()
            .url(url)
            .header("Authorization", "DeepL-Auth-Key $trimmedKey")
            .post(requestJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        baseClient.newCall(httpRequest).awaitCancellable().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error(formatConciseHttpError(response.code, raw))
            }
            return parseDeepLResponse(raw, inputLines)
        }
    }

    // ═══ Pure Parsers & Prompt Builders (Unit-Testable) ═══

    internal fun buildSystemPrompt(request: EnhancementRequest): String {
        val trRule = if (request.needTransliteration) {
            "Include \"tr\" with accurate contextual romanization (e.g. Hepburn Romaji for Japanese Kanji/Kana, Pinyin, Revised Romanization for Korean) ONLY for non-Latin lines; omit \"tr\" or set null for Latin lines."
        } else {
            "Do NOT include \"tr\" (set null or omit it) to save tokens."
        }
        val tlRule = if (request.needTranslation) {
            "Include \"tl\" with a natural, poetic lyric translation into language code \"${request.targetLang}\"."
        } else {
            "Do NOT include \"tl\" (set null or omit it)."
        }
        return buildString {
            append("You are an expert song lyrics translator and romanizer. ")
            append("Input is a JSON array of objects [{\"i\": index, \"t\": \"lyric line\"}]. ")
            append("Return ONLY valid JSON matching {\"lines\":[{\"i\":0,\"tr\":\"...\",\"tl\":\"...\"}]} preserving every exact index \"i\". ")
            append(trRule).append(' ')
            append(tlRule)
        }
    }

    internal fun parseGeminiResponse(
        rawBody: String,
        includeTransliteration: Boolean,
        includeTranslation: Boolean,
    ): Map<Int, LineEnhancement> {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val text = root["candidates"]?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("text")?.jsonPrimitive?.contentOrNull
            ?: error("Missing Gemini text content")
        return parseLlmJsonEnvelope(text, includeTransliteration, includeTranslation)
    }

    internal fun parseOpenAiResponse(
        rawBody: String,
        includeTransliteration: Boolean,
        includeTranslation: Boolean,
    ): Map<Int, LineEnhancement> {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val text = root["choices"]?.jsonArray
            ?.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject
            ?.get("content")?.jsonPrimitive?.contentOrNull
            ?: error("Missing OpenAI message content")
        return parseLlmJsonEnvelope(text, includeTransliteration, includeTranslation)
    }

    internal fun parseLlmJsonEnvelope(
        rawContent: String,
        includeTransliteration: Boolean,
        includeTranslation: Boolean,
    ): Map<Int, LineEnhancement> {
        val cleaned = rawContent.trim().replace(CODE_FENCE_REGEX, "").trim()
        val envelope = json.decodeFromString(ByokOutputEnvelope.serializer(), cleaned)
        val result = LinkedHashMap<Int, LineEnhancement>(envelope.lines.size)
        for (line in envelope.lines) {
            val tr = if (includeTransliteration) line.tr?.trim()?.takeIf { it.isNotEmpty() } else null
            val tl = if (includeTranslation) line.tl?.trim()?.takeIf { it.isNotEmpty() } else null
            if (tr != null || tl != null) {
                result[line.i] = LineEnhancement(tr = tr, tl = tl)
            }
        }
        return result
    }

    internal fun parseDeepLResponse(
        rawBody: String,
        inputLines: List<CompactInputLine>,
    ): Map<Int, LineEnhancement> {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val translations = root["translations"] as? JsonArray ?: return emptyMap()
        val result = LinkedHashMap<Int, LineEnhancement>(minOf(translations.size, inputLines.size))
        for (idx in translations.indices) {
            if (idx >= inputLines.size) break
            val translated = (translations[idx] as? JsonObject)
                ?.get("text")?.jsonPrimitive?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: continue
            result[inputLines[idx].i] = LineEnhancement(tr = null, tl = translated)
        }
        return result
    }

    internal fun formatConciseHttpError(httpCode: Int, rawBody: String): String {
        val extracted = runCatching {
            val obj = json.parseToJsonElement(rawBody).jsonObject
            val nestedMsg = (obj["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
            val directMsg = obj["message"]?.jsonPrimitive?.contentOrNull
            (nestedMsg ?: directMsg)
                ?.lineSequence()
                ?.firstOrNull { it.isNotBlank() }
                ?.substringBefore(". ")
                ?.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() && !it.startsWith("{") }

        val conciseReason = when {
            !extracted.isNullOrBlank() -> if (extracted.length > 64) "${extracted.take(64).trimEnd()}…" else extracted
            httpCode == 400 -> "Bad request"
            httpCode == 401 || httpCode == 403 -> "Invalid API key"
            httpCode == 404 -> "Model or URL not found"
            httpCode == 429 -> "Rate limit exceeded"
            httpCode >= 500 -> "Server error"
            else -> null
        }
        return if (conciseReason != null) "HTTP $httpCode ($conciseReason)" else "HTTP $httpCode"
    }

    private fun mapToDeepLTargetLang(lang: String): String {
        val lower = lang.trim().lowercase(Locale.ROOT)
        return when {
            lower == "en" -> "EN-US"
            lower == "pt" -> "PT-BR"
            lower.startsWith("zh") -> "ZH"
            else -> lower.uppercase(Locale.ROOT)
        }
    }

    private fun requireSecureByokEndpoint(resolvedBase: String) {
        val parsed = resolvedBase.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid provider base URL")
        require(parsed.isHttps || isPrivateOrLoopbackHost(parsed.host)) {
            "HTTPS is required for public AI provider endpoints"
        }
    }

    companion object {
        fun defaultOkHttpClient(): OkHttpClient =
            NetworkClients.sharedBaseClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
                .callTimeout(60L, TimeUnit.SECONDS)
                .build()
    }
}
