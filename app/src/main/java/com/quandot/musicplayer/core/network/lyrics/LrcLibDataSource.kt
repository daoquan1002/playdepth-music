/**
 * LrcLibDataSource — HTTP client for the LRCLIB lyrics API (`https://lrclib.net`).
 *
 * @remarks
 * Executes strictly on `Dispatchers.IO`, includes the required `User-Agent` header, passes track
 * `duration` in whole seconds (never milliseconds), and applies a two-step lookup (`/api/get`
 * followed by `/api/search` with ±5s duration filtering and query normalization). Distinguishes
 * authoritative `NotFound` / `Instrumental` outcomes from transient network failures so offline
 * playback errors do not poison negative caches.
 *
 * @see LyricsRepository
 * @see LyricsCacheStore
 */
package com.quandot.musicplayer.core.network.lyrics

// External SDK / Jetpack / third-party libraries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

// Internal modules
import com.quandot.musicplayer.BuildConfig
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.common.isUnknownArtistName

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricMetadata
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.database.lyrics.LrcLyricsParser
import com.quandot.musicplayer.core.database.lyrics.LyricsCacheStore
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.database.lyrics.YamlLyricsParser

// ═══ Constants ═══
private const val DEFAULT_LRCLIB_BASE_URL = "https://lrclib.net"
private const val REPO_URL = "https://github.com/daoquan1002/playdepth-music"
private const val DURATION_TOLERANCE_SEC = 5.0
private const val CONNECT_TIMEOUT_SEC = 8L
private const val READ_TIMEOUT_SEC = 12L

private val TITLE_NOISE_REGEX = Regex(
    """(?i)(\s*[\[(][^)\]]*\b(remaster(?:ed)?|deluxe|edition|flac|24\s*bit|16\s*bit|hi-?res|lossless|explicit|clean|live|mono|stereo|bonus\s+track|official\s+(?:audio|video|lyric\s+video)|feat\.?[^)\]]*|ft\.?[^)\]]*)[^)\]]*[\])])"""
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
    val plainLyrics: String? = null
)

enum class CachedLyricFormat(val extension: String) {
    TTML("ttml"),
    YAML("yaml"),
    LRC("lrc"),
    PLAIN("txt")
}

data class LyricsTrackQuery(
    val songId: Long,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val path: String = "",
    val contentUriString: String = ""
)

fun Song.toLyricsQuery(): LyricsTrackQuery = LyricsTrackQuery(
    songId = id,
    title = title,
    artist = artist,
    album = album,
    durationMs = duration,
    path = path,
    contentUriString = contentUri.toString()
)

sealed interface LrcLibOutcome {
    data class Found(
        val document: LyricDocument,
        val rawContent: String,
        val format: CachedLyricFormat
    ) : LrcLibOutcome

    data class Instrumental(val document: LyricDocument) : LrcLibOutcome
    data object NotFound : LrcLibOutcome
    data class TransientError(val reason: String) : LrcLibOutcome
}

// ═══ LRCLIB Client ═══
class LrcLibDataSource(
    private val baseUrl: HttpUrl = DEFAULT_LRCLIB_BASE_URL.toHttpUrl(),
    private val client: OkHttpClient = defaultOkHttpClient(),
    private val versionName: String = BuildConfig.VERSION_NAME
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val userAgent: String = "PlayDepth/$versionName ($REPO_URL)"

    /**
     * Fetches lyrics for [query] from LRCLIB using `/api/get` with `/api/search` fallback.
     */
    suspend fun fetchLyrics(query: LyricsTrackQuery): LrcLibOutcome = withContext(Dispatchers.IO) {
        val rawTitle = query.title.trim()
        val rawArtist = query.artist.trim()
        if (rawTitle.isEmpty() || isUnknownArtistName(rawArtist)) {
            return@withContext LrcLibOutcome.NotFound
        }
        val rawAlbum = query.album.trim().takeUnless { isUnknownAlbumName(it) }
        val durationSec = if (query.durationMs > 0L) (query.durationMs / 1000L).coerceAtLeast(1L) else 0L

        // Step 1: Exact match via GET /api/get (requires duration in whole seconds)
        if (durationSec > 0L) {
            when (val exactResult = requestGetExact(rawTitle, rawArtist, rawAlbum, durationSec)) {
                is HttpResult.Success -> {
                    val dto = runCatching {
                        json.decodeFromString(LrcLibTrackDto.serializer(), exactResult.body)
                    }.getOrNull()
                    if (dto != null) {
                        extractOutcome(dto, query.durationMs)?.let { return@withContext it }
                    }
                }
                HttpResult.NotFound -> Unit // Proceed to /api/search fallback
                is HttpResult.Error -> return@withContext LrcLibOutcome.TransientError(exactResult.message)
            }
        }

        // Step 2: Search fallback via GET /api/search
        val searchCandidates = requestSearch(rawTitle, rawArtist)
        when (searchCandidates) {
            is SearchResult.Error -> return@withContext LrcLibOutcome.TransientError(searchCandidates.message)
            is SearchResult.Items -> {
                pickBestCandidate(searchCandidates.items, query.durationMs)?.let { best ->
                    extractOutcome(best, query.durationMs)?.let { return@withContext it }
                }
            }
        }

        // Retry search with cleaned title & artist when noisy release/codec suffixes blocked matching
        val cleanTitle = normalizeQueryTitle(rawTitle)
        val cleanArtist = normalizeQueryArtist(rawArtist)
        if (cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty() &&
            (cleanTitle != rawTitle || cleanArtist != rawArtist)
        ) {
            when (val retryCandidates = requestSearch(cleanTitle, cleanArtist)) {
                is SearchResult.Error -> return@withContext LrcLibOutcome.TransientError(retryCandidates.message)
                is SearchResult.Items -> {
                    pickBestCandidate(retryCandidates.items, query.durationMs)?.let { best ->
                        extractOutcome(best, query.durationMs)?.let { return@withContext it }
                    }
                }
            }
        }

        LrcLibOutcome.NotFound
    }

    /**
     * Fetches all distinct usable lyrics variants (YAML, synced LRC, plain, and alternate search
     * results) for [query] so manual reload can cycle to another lyric version when available.
     */
    suspend fun fetchAllCandidates(query: LyricsTrackQuery): List<LrcLibOutcome.Found> = withContext(Dispatchers.IO) {
        val rawTitle = query.title.trim()
        val rawArtist = query.artist.trim()
        if (rawTitle.isEmpty() || isUnknownArtistName(rawArtist)) {
            return@withContext emptyList()
        }
        val rawAlbum = query.album.trim().takeUnless { isUnknownAlbumName(it) }
        val durationSec = if (query.durationMs > 0L) (query.durationMs / 1000L).coerceAtLeast(1L) else 0L

        val collectedDtos = ArrayList<LrcLibTrackDto>()
        val seenIds = HashSet<Long>()
        fun addDto(dto: LrcLibTrackDto) {
            val id = dto.id
            if (id != null && !seenIds.add(id)) return
            collectedDtos.add(dto)
        }

        if (durationSec > 0L) {
            val exactResult = requestGetExact(rawTitle, rawArtist, rawAlbum, durationSec)
            if (exactResult is HttpResult.Success) {
                runCatching {
                    json.decodeFromString(LrcLibTrackDto.serializer(), exactResult.body)
                }.getOrNull()?.let(::addDto)
            }
        }

        val searchResult = requestSearch(rawTitle, rawArtist)
        if (searchResult is SearchResult.Items) {
            searchResult.items.forEach(::addDto)
        }

        val cleanTitle = normalizeQueryTitle(rawTitle)
        val cleanArtist = normalizeQueryArtist(rawArtist)
        if (cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty() &&
            (cleanTitle != rawTitle || cleanArtist != rawArtist)
        ) {
            val retryResult = requestSearch(cleanTitle, cleanArtist)
            if (retryResult is SearchResult.Items) {
                retryResult.items.forEach(::addDto)
            }
        }

        if (collectedDtos.isEmpty()) return@withContext emptyList()

        val targetSec = query.durationMs / 1000.0
        val filtered = if (query.durationMs > 0L) {
            val strict = collectedDtos.filter { dto ->
                val d = dto.duration ?: return@filter false
                abs(d - targetSec) <= DURATION_TOLERANCE_SEC
            }
            if (strict.isNotEmpty()) {
                strict
            } else {
                collectedDtos.filter { dto ->
                    val d = dto.duration ?: return@filter true
                    abs(d - targetSec) <= DURATION_TOLERANCE_SEC * 2.0
                }
            }
        } else {
            collectedDtos
        }

        val rankedDtos = filtered
            .asSequence()
            .filter { hasUsableContent(it) && !it.instrumental }
            .sortedWith(
                compareByDescending<LrcLibTrackDto> { richnessRank(it) }
                    .thenBy { dto ->
                        if (query.durationMs > 0L && dto.duration != null) {
                            abs(dto.duration - targetSec)
                        } else {
                            0.0
                        }
                    }
            )
            .toList()

        val variants = ArrayList<LrcLibOutcome.Found>()
        val seenRawKeys = HashSet<String>()
        for (dto in rankedDtos) {
            for (variant in extractAllVariants(dto, query.durationMs)) {
                val key = "${variant.format.name}:${variant.rawContent.trim()}"
                if (seenRawKeys.add(key)) {
                    variants.add(variant)
                }
            }
        }
        variants
    }

    // ═══ HTTP Requests ═══

    private sealed interface HttpResult {
        data class Success(val body: String) : HttpResult
        data object NotFound : HttpResult
        data class Error(val message: String) : HttpResult
    }

    private sealed interface SearchResult {
        data class Items(val items: List<LrcLibTrackDto>) : SearchResult
        data class Error(val message: String) : SearchResult
    }

    private fun requestGetExact(
        trackName: String,
        artistName: String,
        albumName: String?,
        durationSec: Long
    ): HttpResult {
        val urlBuilder = baseUrl.newBuilder()
            .addPathSegments("api/get")
            .addQueryParameter("track_name", trackName)
            .addQueryParameter("artist_name", artistName)
            .addQueryParameter("duration", durationSec.toString())
        if (!albumName.isNullOrBlank()) {
            urlBuilder.addQueryParameter("album_name", albumName)
        }
        return executeGet(urlBuilder.build())
    }

    private fun requestSearch(trackName: String, artistName: String): SearchResult {
        val url = baseUrl.newBuilder()
            .addPathSegments("api/search")
            .addQueryParameter("track_name", trackName)
            .addQueryParameter("artist_name", artistName)
            .build()

        return when (val res = executeGet(url)) {
            is HttpResult.Success -> {
                val list = runCatching {
                    json.decodeFromString(ListSerializer(LrcLibTrackDto.serializer()), res.body)
                }.getOrDefault(emptyList())
                SearchResult.Items(list)
            }
            HttpResult.NotFound -> SearchResult.Items(emptyList())
            is HttpResult.Error -> SearchResult.Error(res.message)
        }
    }

    private fun executeGet(url: HttpUrl): HttpResult {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .get()
            .build()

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

    // ═══ Candidate Ranking & Content Extraction ═══

    private fun pickBestCandidate(
        candidates: List<LrcLibTrackDto>,
        trackDurationMs: Long
    ): LrcLibTrackDto? {
        if (candidates.isEmpty()) return null
        val targetSec = trackDurationMs / 1000.0
        val filtered = if (trackDurationMs > 0L) {
            candidates.filter { dto ->
                val d = dto.duration ?: return@filter false
                abs(d - targetSec) <= DURATION_TOLERANCE_SEC
            }
        } else {
            candidates
        }
        if (filtered.isEmpty()) return null

        return filtered
            .asSequence()
            .filter { hasUsableContent(it) }
            .sortedWith(
                compareByDescending<LrcLibTrackDto> { richnessRank(it) }
                    .thenBy { dto ->
                        if (trackDurationMs > 0L && dto.duration != null) {
                            abs(dto.duration - targetSec)
                        } else {
                            0.0
                        }
                    }
            )
            .firstOrNull()
    }

    private fun hasUsableContent(dto: LrcLibTrackDto): Boolean =
        dto.instrumental ||
            !dto.lyricsfile.isNullOrBlank() ||
            !dto.syncedLyrics.isNullOrBlank() ||
            !dto.plainLyrics.isNullOrBlank()

    private fun richnessRank(dto: LrcLibTrackDto): Int = when {
        !dto.lyricsfile.isNullOrBlank() -> 4
        !dto.syncedLyrics.isNullOrBlank() -> 3
        !dto.plainLyrics.isNullOrBlank() -> 2
        dto.instrumental -> 1
        else -> 0
    }

    private fun extractOutcome(dto: LrcLibTrackDto, trackDurationMs: Long): LrcLibOutcome? {
        val meta = buildMetadata(dto)
        if (dto.instrumental) {
            return LrcLibOutcome.Instrumental(
                LyricDocument(
                    lines = emptyList(),
                    source = LyricSource.LRCLIB_REMOTE,
                    isWordSynced = false,
                    isInstrumental = true,
                    metadata = meta
                )
            )
        }

        val rawYaml = dto.lyricsfile?.takeIf { it.isNotBlank() }
        if (rawYaml != null) {
            val parsedYaml = YamlLyricsParser.parse(
                rawYaml = rawYaml,
                source = LyricSource.LRCLIB_REMOTE,
                trackDurationMs = trackDurationMs
            )
            if (parsedYaml != null && !parsedYaml.isEmpty) {
                return buildFoundOutcome(
                    document = parsedYaml.copy(metadata = parsedYaml.metadata ?: meta),
                    rawContent = rawYaml,
                    syncedFormat = CachedLyricFormat.YAML
                )
            }
        }

        val rawSynced = dto.syncedLyrics?.takeIf { it.isNotBlank() }
        if (rawSynced != null) {
            val parsedLrc = LrcLyricsParser.parseLrcOrPlain(
                rawText = rawSynced,
                source = LyricSource.LRCLIB_REMOTE,
                trackDurationMs = trackDurationMs
            )
            if (parsedLrc != null && !parsedLrc.isEmpty) {
                return buildFoundOutcome(
                    document = parsedLrc.copy(metadata = parsedLrc.metadata ?: meta),
                    rawContent = rawSynced,
                    syncedFormat = CachedLyricFormat.LRC
                )
            }
        }

        val rawPlain = dto.plainLyrics?.takeIf { it.isNotBlank() }
        if (rawPlain != null) {
            val parsedPlain = LrcLyricsParser.parsePlainText(
                rawText = rawPlain,
                source = LyricSource.LRCLIB_REMOTE
            )
            if (parsedPlain != null && !parsedPlain.isEmpty) {
                return LrcLibOutcome.Found(
                    document = parsedPlain.copy(metadata = meta),
                    rawContent = rawPlain,
                    format = CachedLyricFormat.PLAIN
                )
            }
        }

        return null
    }

    private fun extractAllVariants(dto: LrcLibTrackDto, trackDurationMs: Long): List<LrcLibOutcome.Found> {
        if (dto.instrumental) return emptyList()
        val meta = buildMetadata(dto)
        val result = ArrayList<LrcLibOutcome.Found>(3)

        val rawYaml = dto.lyricsfile?.takeIf { it.isNotBlank() }
        if (rawYaml != null) {
            val parsedYaml = YamlLyricsParser.parse(
                rawYaml = rawYaml,
                source = LyricSource.LRCLIB_REMOTE,
                trackDurationMs = trackDurationMs
            )
            if (parsedYaml != null && !parsedYaml.isEmpty) {
                result.add(
                    buildFoundOutcome(
                        document = parsedYaml.copy(metadata = parsedYaml.metadata ?: meta),
                        rawContent = rawYaml,
                        syncedFormat = CachedLyricFormat.YAML
                    )
                )
            }
        }

        val rawSynced = dto.syncedLyrics?.takeIf { it.isNotBlank() }
        if (rawSynced != null) {
            val parsedLrc = LrcLyricsParser.parseLrcOrPlain(
                rawText = rawSynced,
                source = LyricSource.LRCLIB_REMOTE,
                trackDurationMs = trackDurationMs
            )
            if (parsedLrc != null && !parsedLrc.isEmpty) {
                result.add(
                    buildFoundOutcome(
                        document = parsedLrc.copy(metadata = parsedLrc.metadata ?: meta),
                        rawContent = rawSynced,
                        syncedFormat = CachedLyricFormat.LRC
                    )
                )
            }
        }

        val rawPlain = dto.plainLyrics?.takeIf { it.isNotBlank() }
        if (rawPlain != null) {
            val parsedPlain = LrcLyricsParser.parsePlainText(
                rawText = rawPlain,
                source = LyricSource.LRCLIB_REMOTE
            )
            if (parsedPlain != null && !parsedPlain.isEmpty) {
                result.add(
                    LrcLibOutcome.Found(
                        document = parsedPlain.copy(metadata = meta),
                        rawContent = rawPlain,
                        format = CachedLyricFormat.PLAIN
                    )
                )
            }
        }

        return result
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

    private fun buildMetadata(dto: LrcLibTrackDto): LyricMetadata? {
        val t = dto.trackName?.trim()?.takeIf { it.isNotEmpty() }
        val a = dto.artistName?.trim()?.takeIf { it.isNotEmpty() }
        val al = dto.albumName?.trim()?.takeIf { it.isNotEmpty() }
        return if (t != null || a != null || al != null) {
            LyricMetadata(title = t, artist = a, album = al)
        } else {
            null
        }
    }

    // ═══ Query Normalization ═══

    companion object {
        internal fun normalizeQueryTitle(raw: String): String {
            return raw
                .replace(TITLE_NOISE_REGEX, "")
                .replace(FEAT_SUFFIX_REGEX, "")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
        }

        internal fun normalizeQueryArtist(raw: String): String {
            return raw
                .replace(FEAT_SUFFIX_REGEX, "")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
        }

        internal fun defaultOkHttpClient(): OkHttpClient = com.quandot.musicplayer.core.network.NetworkClients.sharedBaseClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
    }
}
