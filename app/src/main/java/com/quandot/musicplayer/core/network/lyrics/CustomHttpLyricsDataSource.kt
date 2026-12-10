/**
 * CustomHttpLyricsDataSource — Flexible HTTP fetcher for user-configured lyrics endpoints.
 *
 * @remarks
 * Enables PlayDepth to query third-party or self-hosted lyrics APIs beyond LRCLIB. Expands
 * URL template placeholders (`{title}`, `{artist}`, `{album}`, `{duration}`, `{duration_ms}`)
 * or appends standard query parameters when a bare base URL is configured, attaches optional
 * authorization headers, and auto-detects JSON, TTML XML, YAML Lyricsfile, LRC, or plain-text
 * payloads.
 *
 * @see LrcLibDataSource
 * @see LyricsRepository
 */
package com.quandot.musicplayer.core.network.lyrics

// External SDK / Jetpack / third-party libraries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

// Internal modules
import com.quandot.musicplayer.BuildConfig
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.core.database.lyrics.LrcLyricsParser
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.database.lyrics.TtmlLyricsParser
import com.quandot.musicplayer.core.database.lyrics.YamlLyricsParser

// ═══ Constants ═══
private const val REPO_URL = "https://github.com/daoquan1002/playdepth-music"
private val YAML_FRONT_KEY_REGEX = Regex("""(?m)^\s*(version|lines)\s*:""")

// ═══ Custom HTTP Lyrics Client ═══
class CustomHttpLyricsDataSource(
    private val client: OkHttpClient = LrcLibDataSource.defaultOkHttpClient(),
    private val versionName: String = BuildConfig.VERSION_NAME
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val userAgent: String = "PlayDepth/$versionName ($REPO_URL)"

    /**
     * Queries a user-defined [provider] endpoint for [query] on `Dispatchers.IO`.
     */
    suspend fun fetchLyrics(
        query: LyricsTrackQuery,
        provider: LyricsProviderConfig
    ): LrcLibOutcome = withContext(Dispatchers.IO) {
        val rawTitle = query.title.trim()
        val rawArtist = query.artist.trim()
        if (rawTitle.isEmpty() || isUnknownArtistName(rawArtist)) {
            return@withContext LrcLibOutcome.NotFound
        }

        val resolvedUrl = buildRequestUrl(provider.baseUrl, query)
            ?: return@withContext LrcLibOutcome.TransientError("Invalid provider URL")

        val requestBuilder = Request.Builder()
            .url(resolvedUrl)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json, text/plain, application/xml, text/xml, */*")
            .get()

        applyAuthHeader(requestBuilder, provider.authHeader)

        try {
            client.newCall(requestBuilder.build()).execute().use { response ->
                when (response.code) {
                    in 200..299 -> {
                        val body = response.body?.string().orEmpty().trim()
                        if (body.isEmpty()) LrcLibOutcome.NotFound
                        else parseResponseBody(body, query.durationMs)
                    }
                    404 -> LrcLibOutcome.NotFound
                    else -> LrcLibOutcome.TransientError("HTTP ${response.code}")
                }
            }
        } catch (e: IOException) {
            LrcLibOutcome.TransientError(e.message ?: "Network I/O error")
        }
    }

    // ═══ URL & Header Builders ═══

    internal fun buildRequestUrl(template: String, query: LyricsTrackQuery): String? {
        val trimmed = template.trim()
        if (trimmed.isEmpty()) return null

        val cleanArtist = if (isUnknownArtistName(query.artist)) "" else query.artist.trim()
        val cleanAlbum = if (isUnknownAlbumName(query.album)) "" else query.album.trim()
        val durationSec = if (query.durationMs > 0L) (query.durationMs / 1000L).coerceAtLeast(1L) else 0L

        val hasPlaceholders = trimmed.contains("{title}") ||
            trimmed.contains("{artist}") ||
            trimmed.contains("{album}") ||
            trimmed.contains("{duration}") ||
            trimmed.contains("{duration_ms}")

        if (hasPlaceholders) {
            val expanded = trimmed
                .replace("{title}", encodeUrlSegment(query.title.trim()))
                .replace("{artist}", encodeUrlSegment(cleanArtist))
                .replace("{album}", encodeUrlSegment(cleanAlbum))
                .replace("{duration}", durationSec.toString())
                .replace("{duration_ms}", query.durationMs.coerceAtLeast(0L).toString())
            return expanded.toHttpUrlOrNull()?.toString()
        }

        val base = trimmed.toHttpUrlOrNull() ?: return null
        val builder = base.newBuilder()
            .addQueryParameter("track_name", query.title.trim())
            .addQueryParameter("artist_name", cleanArtist)
        if (cleanAlbum.isNotEmpty()) {
            builder.addQueryParameter("album_name", cleanAlbum)
        }
        if (durationSec > 0L) {
            builder.addQueryParameter("duration", durationSec.toString())
        }
        return builder.build().toString()
    }

    private fun applyAuthHeader(builder: Request.Builder, rawHeader: String?) {
        val trimmed = rawHeader?.trim().orEmpty()
        if (trimmed.isEmpty()) return
        val colonIdx = trimmed.indexOf(':')
        if (colonIdx > 0) {
            val name = trimmed.substring(0, colonIdx).trim()
            val value = trimmed.substring(colonIdx + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                builder.header(name, value)
            }
        } else {
            builder.header("Authorization", trimmed)
        }
    }

    // ═══ Flexible Response Parsing ═══

    internal fun parseResponseBody(body: String, trackDurationMs: Long): LrcLibOutcome {
        val cleaned = body.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return LrcLibOutcome.NotFound

        if (cleaned.startsWith("{")) {
            val parsedJson = runCatching { json.parseToJsonElement(cleaned) as? JsonObject }.getOrNull()
            if (parsedJson != null) {
                parseJsonObject(parsedJson, trackDurationMs)?.let { return it }
            }
        }

        return parseRawTextPayload(cleaned, trackDurationMs) ?: LrcLibOutcome.NotFound
    }

    private fun parseJsonObject(root: JsonObject, trackDurationMs: Long): LrcLibOutcome? {
        val obj = (root["data"] as? JsonObject) ?: root

        val isInstrumental = (obj["instrumental"] as? JsonPrimitive)?.booleanOrNull == true
        if (isInstrumental) {
            return LrcLibOutcome.Instrumental(
                LyricDocument(
                    lines = emptyList(),
                    source = LyricSource.LRCLIB_REMOTE,
                    isWordSynced = false,
                    isInstrumental = true
                )
            )
        }

        extractString(obj, "lyricsfile", "yaml")?.let { rawYaml ->
            YamlLyricsParser.parse(rawYaml, LyricSource.LRCLIB_REMOTE, trackDurationMs)?.let { doc ->
                if (!doc.isEmpty) return buildFoundOutcome(doc, rawYaml, CachedLyricFormat.YAML)
            }
        }

        extractString(obj, "ttml")?.let { rawTtml ->
            TtmlLyricsParser.parse(rawTtml, LyricSource.LRCLIB_REMOTE, trackDurationMs)?.let { doc ->
                if (!doc.isEmpty) return buildFoundOutcome(doc, rawTtml, CachedLyricFormat.TTML)
            }
        }

        extractString(obj, "syncedLyrics", "synced_lyrics", "lrc")?.let { rawLrc ->
            LrcLyricsParser.parseLrcOrPlain(rawLrc, LyricSource.LRCLIB_REMOTE, trackDurationMs)?.let { doc ->
                if (!doc.isEmpty) return buildFoundOutcome(doc, rawLrc, CachedLyricFormat.LRC)
            }
        }

        extractString(obj, "plainLyrics", "plain_lyrics", "lyrics", "text")?.let { rawAny ->
            parseRawTextPayload(rawAny, trackDurationMs)?.let { return it }
        }

        return null
    }

    private fun parseRawTextPayload(rawText: String, trackDurationMs: Long): LrcLibOutcome? {
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return null

        val lowerStart = cleaned.take(64).lowercase(Locale.ROOT)
        if (lowerStart.startsWith("<?xml") || lowerStart.startsWith("<tt")) {
            TtmlLyricsParser.parse(cleaned, LyricSource.LRCLIB_REMOTE, trackDurationMs)?.let { doc ->
                if (!doc.isEmpty) return buildFoundOutcome(doc, cleaned, CachedLyricFormat.TTML)
            }
        }

        if (YAML_FRONT_KEY_REGEX.containsMatchIn(cleaned)) {
            YamlLyricsParser.parse(cleaned, LyricSource.LRCLIB_REMOTE, trackDurationMs)?.let { doc ->
                if (!doc.isEmpty) return buildFoundOutcome(doc, cleaned, CachedLyricFormat.YAML)
            }
        }

        val lrcOrPlain = LrcLyricsParser.parseLrcOrPlain(cleaned, LyricSource.LRCLIB_REMOTE, trackDurationMs)
        if (lrcOrPlain != null && !lrcOrPlain.isEmpty) {
            return buildFoundOutcome(lrcOrPlain, cleaned, CachedLyricFormat.LRC)
        }
        return null
    }

    private fun buildFoundOutcome(
        document: LyricDocument,
        rawContent: String,
        syncedFormat: CachedLyricFormat
    ): LrcLibOutcome.Found {
        if (document.isSynced) {
            return LrcLibOutcome.Found(document, rawContent, syncedFormat)
        }
        val staticDoc = document.normalizedStatic()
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

    private fun extractString(obj: JsonObject, vararg keys: String): String? {
        for (key in keys) {
            val el: JsonElement = obj[key] ?: continue
            val value = (el as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            if (value != null) return value
        }
        return null
    }

    private fun encodeUrlSegment(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
