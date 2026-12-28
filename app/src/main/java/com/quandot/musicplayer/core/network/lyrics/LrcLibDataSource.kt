/** LrcLibDataSource — HTTP client for the LRCLIB lyrics API (`https://lrclib.net`). */
package com.quandot.musicplayer.core.network.lyrics

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

import com.quandot.musicplayer.BuildConfig
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.database.lyrics.LrcLyricsParser
import com.quandot.musicplayer.core.database.lyrics.YamlLyricsParser
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.network.NetworkClients

// ═══ Constants ═══
private const val DEFAULT_LRCLIB_BASE_URL = "https://lrclib.net"
private const val LRCLIB_REPO_URL = "https://github.com/daoquan1002/playdepth-music"
private const val DURATION_TOLERANCE_SEC = 5.0
private const val LRCLIB_CONNECT_TIMEOUT_SEC = 8L
private const val LRCLIB_READ_TIMEOUT_SEC = 12L

private val TITLE_NOISE_REGEX = Regex(
    """(?i)(\s*[\[(][^)\]]*\b(remaster(?:ed)?|deluxe|edition|flac|24\s*bit|16\s*bit|hi-?res|lossless|explicit|clean|live|mono|stereo|bonus\s+track|official\s+(?:audio|video|lyric\s+video)|feat\.?[^)\]]*|ft\.?[^)\]]*)[^)\]]*[\])])""",
)
private val FEAT_SUFFIX_REGEX = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+.+$""")
private val MULTI_SPACE_REGEX = Regex("""\s+""")

// ═══ Serialization & Outcome Contracts ═══
@Serializable
internal data class LrcLibTrackDto(
    val id: Long? = null,
    val trackName: String? = null,
    val artistName: String? = null,
    val albumName: String? = null,
    val duration: Double? = null,
    val instrumental: Boolean = false,
    val lyricsfile: String? = null,
    val syncedLyrics: String? = null,
    val plainLyrics: String? = null,
)

enum class CachedLyricFormat(val extension: String) {
    TTML("ttml"),
    YAML("yaml"),
    LRC("lrc"),
    PLAIN("txt"),
}

data class LyricsTrackQuery(
    val songId: Long,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val path: String = "",
    val contentUriString: String = "",
)

fun Song.toLyricsQuery(): LyricsTrackQuery = LyricsTrackQuery(
    songId = id,
    title = title,
    artist = artist,
    album = album,
    durationMs = duration,
    path = path,
    contentUriString = contentUri.toString(),
)

sealed interface LrcLibOutcome {
    data class Found(
        val document: LyricDocument,
        val rawContent: String,
        val format: CachedLyricFormat,
    ) : LrcLibOutcome

    data class Instrumental(val document: LyricDocument) : LrcLibOutcome
    data object NotFound : LrcLibOutcome
    data class TransientError(val reason: String) : LrcLibOutcome
}

// ═══ LRCLIB Client ═══
class LrcLibDataSource(
    internal val baseUrl: HttpUrl = DEFAULT_LRCLIB_BASE_URL.toHttpUrl(),
    private val client: OkHttpClient = defaultOkHttpClient(),
    private val versionName: String = BuildConfig.VERSION_NAME,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val userAgent: String = "PlayDepth/$versionName ($LRCLIB_REPO_URL)"

    private sealed interface HttpResult {
        data class Success(val body: String) : HttpResult
        data object NotFound : HttpResult
        data class Error(val message: String) : HttpResult
    }

    private sealed interface SearchResult {
        data class Items(val items: List<LrcLibTrackDto>) : SearchResult
        data class Error(val message: String) : SearchResult
    }

    companion object {
        internal fun normalizeQueryTitle(raw: String): String =
            raw.replace(TITLE_NOISE_REGEX, "").replace(FEAT_SUFFIX_REGEX, "").replace(MULTI_SPACE_REGEX, " ").trim()

        internal fun normalizeQueryArtist(raw: String): String =
            raw.replace(FEAT_SUFFIX_REGEX, "").replace(MULTI_SPACE_REGEX, " ").trim()

        internal fun defaultOkHttpClient(): OkHttpClient = NetworkClients.sharedBaseClient.newBuilder()
            .connectTimeout(LRCLIB_CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(LRCLIB_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(25L, TimeUnit.SECONDS)
            .build()
    }

    // ═══ Public API ═══
    suspend fun fetchLyrics(query: LyricsTrackQuery): LrcLibOutcome = withContext(Dispatchers.IO) {
        val rawTitle = query.title.trim()
        val rawArtist = query.artist.trim()
        if (rawTitle.isEmpty() || isUnknownArtistName(rawArtist)) return@withContext LrcLibOutcome.NotFound
        val rawAlbum = query.album.trim().takeUnless { isUnknownAlbumName(it) }
        val durationSec = if (query.durationMs > 0L) (query.durationMs / 1000L).coerceAtLeast(1L) else 0L

        if (durationSec > 0L) {
            when (val exactResult = requestGetExact(rawTitle, rawArtist, rawAlbum, durationSec)) {
                is HttpResult.Success -> {
                    val dto = runCatching { json.decodeFromString(LrcLibTrackDto.serializer(), exactResult.body) }.getOrNull()
                    if (dto != null) extractOutcome(dto, query.durationMs)?.let { return@withContext it }
                }
                HttpResult.NotFound -> Unit
                is HttpResult.Error -> return@withContext LrcLibOutcome.TransientError(exactResult.message)
            }
        }

        findOutcomeInSearch(rawTitle, rawArtist, query.durationMs)?.let { return@withContext it }

        val cleanTitle = normalizeQueryTitle(rawTitle)
        val cleanArtist = normalizeQueryArtist(rawArtist)
        if (cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty() && ((cleanTitle != rawTitle) || (cleanArtist != rawArtist))) {
            findOutcomeInSearch(cleanTitle, cleanArtist, query.durationMs)?.let { return@withContext it }
        }
        LrcLibOutcome.NotFound
    }

    suspend fun fetchAllCandidates(query: LyricsTrackQuery): List<LrcLibOutcome.Found> = withContext(Dispatchers.IO) {
        val rawTitle = query.title.trim()
        val rawArtist = query.artist.trim()
        if (rawTitle.isEmpty() || isUnknownArtistName(rawArtist)) return@withContext emptyList()
        val rawAlbum = query.album.trim().takeUnless { isUnknownAlbumName(it) }
        val durationSec = if (query.durationMs > 0L) (query.durationMs / 1000L).coerceAtLeast(1L) else 0L

        val collectedDtos = ArrayList<LrcLibTrackDto>()
        val seenIds = HashSet<Long>()
        fun addDto(dto: LrcLibTrackDto) {
            if ((dto.id == null) || seenIds.add(dto.id)) collectedDtos.add(dto)
        }

        if (durationSec > 0L) {
            val exact = requestGetExact(rawTitle, rawArtist, rawAlbum, durationSec)
            if (exact is HttpResult.Success) {
                runCatching { json.decodeFromString(LrcLibTrackDto.serializer(), exact.body) }.getOrNull()?.let(::addDto)
            }
        }
        (requestSearch(rawTitle, rawArtist) as? SearchResult.Items)?.items?.forEach(::addDto)
        val cleanTitle = normalizeQueryTitle(rawTitle)
        val cleanArtist = normalizeQueryArtist(rawArtist)
        if (cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty() && ((cleanTitle != rawTitle) || (cleanArtist != rawArtist))) {
            (requestSearch(cleanTitle, cleanArtist) as? SearchResult.Items)?.items?.forEach(::addDto)
        }
        if (collectedDtos.isEmpty()) return@withContext emptyList()

        val targetSec = query.durationMs / 1000.0
        val filtered = filterCandidateDtos(collectedDtos, query.durationMs, targetSec)
        val rankedDtos = filtered.asSequence()
            .filter { hasUsableContent(it) && !it.instrumental }
            .sortedWith(
                compareByDescending<LrcLibTrackDto> { richnessRank(it) }
                    .thenBy { dto -> if ((query.durationMs > 0L) && (dto.duration != null)) abs(dto.duration - targetSec) else 0.0 },
            )
            .toList()

        val variants = ArrayList<LrcLibOutcome.Found>()
        val seenRawKeys = HashSet<String>()
        for (dto in rankedDtos) {
            for (variant in extractVariants(dto, query.durationMs, stopAfterFirst = false)) {
                if (seenRawKeys.add("${variant.format.name}:${variant.rawContent.trim()}")) variants.add(variant)
            }
        }
        variants
    }

    // ═══ HTTP & Candidate Ranking ═══
    private fun findOutcomeInSearch(title: String, artist: String, durationMs: Long): LrcLibOutcome? =
        when (val res = requestSearch(title, artist)) {
            is SearchResult.Error -> LrcLibOutcome.TransientError(res.message)
            is SearchResult.Items -> pickBestCandidate(res.items, durationMs)?.let { extractOutcome(it, durationMs) }
        }

    private fun requestGetExact(trackName: String, artistName: String, albumName: String?, durationSec: Long): HttpResult {
        val urlBuilder = baseUrl.newBuilder()
            .addPathSegments("api/get")
            .addQueryParameter("track_name", trackName)
            .addQueryParameter("artist_name", artistName)
            .addQueryParameter("duration", durationSec.toString())
        if (!albumName.isNullOrBlank()) urlBuilder.addQueryParameter("album_name", albumName)
        return executeGet(urlBuilder.build())
    }

    private fun requestSearch(trackName: String, artistName: String): SearchResult {
        val url = baseUrl.newBuilder()
            .addPathSegments("api/search")
            .addQueryParameter("track_name", trackName)
            .addQueryParameter("artist_name", artistName)
            .build()
        return when (val res = executeGet(url)) {
            is HttpResult.Success -> SearchResult.Items(
                runCatching { json.decodeFromString(ListSerializer(LrcLibTrackDto.serializer()), res.body) }.getOrDefault(emptyList()),
            )
            HttpResult.NotFound -> SearchResult.Items(emptyList())
            is HttpResult.Error -> SearchResult.Error(res.message)
        }
    }

    private fun executeGet(url: HttpUrl): HttpResult {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).header("Accept", "application/json").get().build()
        return try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    in 200..299 -> {
                        val body = response.body?.string().orEmpty()
                        if (body.isBlank()) HttpResult.NotFound else HttpResult.Success(body)
                    }
                    404 -> HttpResult.NotFound
                    else -> HttpResult.Error("HTTP ${response.code}")
                }
            }
        } catch (e: IOException) {
            HttpResult.Error(e.message ?: "Network I/O error")
        }
    }

    private fun filterCandidateDtos(dtos: List<LrcLibTrackDto>, durationMs: Long, targetSec: Double): List<LrcLibTrackDto> {
        if (durationMs <= 0L) return dtos
        val strict = dtos.filter { (it.duration != null) && (abs(it.duration - targetSec) <= DURATION_TOLERANCE_SEC) }
        if (strict.isNotEmpty()) return strict
        return dtos.filter { (it.duration == null) || (abs(it.duration - targetSec) <= (DURATION_TOLERANCE_SEC * 2.0)) }
    }

    internal fun pickBestCandidate(candidates: List<LrcLibTrackDto>, trackDurationMs: Long): LrcLibTrackDto? {
        if (candidates.isEmpty()) return null
        val targetSec = trackDurationMs / 1000.0
        val filtered = if (trackDurationMs > 0L) {
            candidates.filter { (it.duration != null) && (abs(it.duration - targetSec) <= DURATION_TOLERANCE_SEC) }
        } else {
            candidates
        }
        return filtered.asSequence()
            .filter { hasUsableContent(it) }
            .sortedWith(
                compareByDescending<LrcLibTrackDto> { richnessRank(it) }
                    .thenBy { dto -> if ((trackDurationMs > 0L) && (dto.duration != null)) abs(dto.duration - targetSec) else 0.0 },
            )
            .firstOrNull()
    }

    private fun hasUsableContent(dto: LrcLibTrackDto): Boolean =
        dto.instrumental || !dto.lyricsfile.isNullOrBlank() || !dto.syncedLyrics.isNullOrBlank() || !dto.plainLyrics.isNullOrBlank()

    private fun richnessRank(dto: LrcLibTrackDto): Int = when {
        !dto.lyricsfile.isNullOrBlank() -> 4
        !dto.syncedLyrics.isNullOrBlank() -> 3
        !dto.plainLyrics.isNullOrBlank() -> 2
        dto.instrumental -> 1
        else -> 0
    }

    // ═══ DTO Extraction ═══
    private fun extractOutcome(dto: LrcLibTrackDto, trackDurationMs: Long): LrcLibOutcome? {
        if (dto.instrumental) {
            return LrcLibOutcome.Instrumental(
                LyricDocument(
                    lines = emptyList(),
                    source = LyricSource.LRCLIB_REMOTE,
                    isWordSynced = false,
                    isInstrumental = true,
                    metadata = buildMetadata(dto),
                ),
            )
        }
        return extractVariants(dto, trackDurationMs, stopAfterFirst = true).firstOrNull()
    }

    private fun extractVariants(dto: LrcLibTrackDto, trackDurationMs: Long, stopAfterFirst: Boolean): List<LrcLibOutcome.Found> {
        if (dto.instrumental) return emptyList()
        val meta = buildMetadata(dto)
        val result = ArrayList<LrcLibOutcome.Found>(3)

        dto.lyricsfile?.takeIf { it.isNotBlank() }?.let { rawYaml ->
            val parsed = YamlLyricsParser.parse(rawYaml, LyricSource.LRCLIB_REMOTE, trackDurationMs)
            if ((parsed != null) && !parsed.isEmpty) {
                result.add(buildFoundOutcome(parsed.copy(metadata = mergeProviderMetadata(parsed.metadata, meta)), rawYaml, CachedLyricFormat.YAML))
                if (stopAfterFirst) return result
            }
        }
        dto.syncedLyrics?.takeIf { it.isNotBlank() }?.let { rawSynced ->
            val parsed = LrcLyricsParser.parseLrcOrPlain(rawSynced, LyricSource.LRCLIB_REMOTE, trackDurationMs)
            if ((parsed != null) && !parsed.isEmpty) {
                result.add(buildFoundOutcome(parsed.copy(metadata = mergeProviderMetadata(parsed.metadata, meta)), rawSynced, CachedLyricFormat.LRC))
                if (stopAfterFirst) return result
            }
        }
        dto.plainLyrics?.takeIf { it.isNotBlank() }?.let { rawPlain ->
            val parsed = LrcLyricsParser.parsePlainText(rawPlain, LyricSource.LRCLIB_REMOTE)
            if ((parsed != null) && !parsed.isEmpty) {
                result.add(LrcLibOutcome.Found(parsed.copy(metadata = meta), rawPlain, CachedLyricFormat.PLAIN))
            }
        }
        return result
    }

    private fun buildFoundOutcome(document: LyricDocument, rawContent: String, syncedFormat: CachedLyricFormat): LrcLibOutcome.Found {
        if (document.isSynced) return LrcLibOutcome.Found(document, rawContent, syncedFormat)
        val staticDoc = document.normalizedStatic()
        val hasRichLineText = staticDoc.lines.any { !it.translation.isNullOrBlank() || !it.romanization.isNullOrBlank() }
        return if (!hasRichLineText) {
            LrcLibOutcome.Found(staticDoc, staticDoc.lines.joinToString("\n") { it.text }, CachedLyricFormat.PLAIN)
        } else {
            LrcLibOutcome.Found(staticDoc, YamlLyricsParser.encode(staticDoc, includeTimings = false), CachedLyricFormat.YAML)
        }
    }

    private fun buildMetadata(dto: LrcLibTrackDto): LyricMetadata = LyricMetadata(
        title = dto.trackName?.trim()?.takeIf { it.isNotEmpty() },
        artist = dto.artistName?.trim()?.takeIf { it.isNotEmpty() },
        album = dto.albumName?.trim()?.takeIf { it.isNotEmpty() },
        providerName = "LRCLIB",
        providerUrl = baseUrl.toString().trimEnd('/'),
    )
}

internal fun mergeProviderMetadata(parsedMeta: LyricMetadata?, fallbackMeta: LyricMetadata): LyricMetadata {
    if (parsedMeta == null) return fallbackMeta
    return if (parsedMeta.providerName.isNullOrBlank()) {
        parsedMeta.copy(providerName = fallbackMeta.providerName, providerUrl = parsedMeta.providerUrl ?: fallbackMeta.providerUrl)
    } else {
        parsedMeta
    }
}
