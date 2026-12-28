/** AudioSpecsHelper — High-resolution audio format extraction, source probing, and quality classification. */
package com.quandot.musicplayer.core.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.common.isUnknownAlbumName
import com.quandot.musicplayer.core.database.scanner.AudioMetadataParser
import com.quandot.musicplayer.core.database.scanner.ExtractedAudioMetadata
import com.quandot.musicplayer.core.database.scanner.computeSyntheticAlbumId
import com.quandot.musicplayer.core.network.webdav.HttpRangeByteSource
import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository
import com.quandot.musicplayer.core.network.webdav.WebDavHttpClientFactory
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.isWebDav
import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.core.model.isWebDavUri

// ═══ Constants ═══
private const val MAX_CACHE_ENTRIES = 2048
private const val INITIAL_CACHE_CAPACITY = 128
private const val EXTRACTION_STRIPE_MASK = 31
private const val STREAM_BUFFER_BYTES = 8192

private const val HI_RES_MIN_BIT_DEPTH = 24
private const val HI_RES_MAX_STANDARD_HZ = 48_000
private const val HI_RES_MAX_STANDARD_KHZ = 48.0
private const val HQ_STANDARD_BIT_DEPTH = 16
private const val HQ_CD_HZ = 44_100
private const val HQ_DAT_HZ = 48_000
private const val HQ_CD_KHZ = 44.1
private const val HQ_DAT_KHZ = 48.0

private const val ALBUM_STATE_DSD = 1
private const val ALBUM_STATE_HI_RES = 2
private const val ALBUM_STATE_HQ = 3
private const val ALBUM_STATE_INELIGIBLE = -1
private const val UNKNOWN_ALBUM_FALLBACK_NAME = "Album không xác định"

private const val MIN_RATE_HZ = 8_000
private const val MAX_RATE_HZ = 768_000
private const val MIN_BITS = 8
private const val MAX_BITS = 32
private const val MIN_BITRATE_BPS = 1_000
private const val MIN_EST_DURATION_MS = 5_000L
private const val MIN_EST_BITRATE_BPS = 16_000L
private const val MAX_EST_BITRATE_BPS = 1_024_000L

private const val ID3_HEADER_BYTES = 10
private const val ID3_V24_FOOTER_FLAG = 0x10
private const val MAX_ID3_SKIP_BYTES = 16L * 1024L * 1024L
private const val FLAC_STREAMINFO_BYTES = 34

private const val RIFF_HEADER_BYTES = 12
private const val CHUNK_HEADER_BYTES = 8
private const val WAV_FMT_MIN_BYTES = 16
private const val WAV_FMT_EXTENSIBLE_BYTES = 40
private const val WAV_DS64_MIN_BYTES = 28
private const val MAX_CHUNKS_WALKED = 128
private const val MAX_STREAM_SKIP_BYTES = 512L * 1024L
private const val WAVE_FORMAT_PCM = 0x0001
private const val WAVE_FORMAT_IEEE_FLOAT = 0x0003
private const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE
private const val UINT32_MAX = 0xFFFFFFFFL

private const val MP4_BOX_HDR_BYTES = 8
private const val MP4_EXT_HDR_BYTES = 16
private const val MP4_MAX_DEPTH = 8
private const val MP4_STSD_HDR_BYTES = 8
private const val MP4_MAX_STSD_ENTRIES = 16
private const val MP4_ENTRY_V0_BYTES = 28
private const val MP4_ENTRY_V1_BYTES = 44
private const val MP4_ENTRY_V2_BYTES = 64
private const val ALAC_CONFIG_BYTES = 24
private const val ALAC_FULLBOX_BYTES = 4

private const val DSD_MIN_RATE_HZ = 1_000_000
private const val DSD_MAX_RATE_HZ = 100_000_000
private const val DSF_MIN_CHUNK0_BYTES = 28L
private const val DSF_MAX_CHUNK0_BYTES = 4096L
private const val DSF_FMT_PROBE_BYTES = 32
private const val DFF_CHUNK_HDR_BYTES = 12
private const val DSD64_HZ = 2_800_000
private const val DSD128_HZ = 5_500_000
private const val DSD256_HZ = 11_000_000
private const val DSD512_HZ = 22_000_000
private const val DSD1024_HZ = 44_000_000

private const val APE_NEW_MIN_VER = 3980
private const val APE_PROBE_BYTES = 16
private const val APE_DESC_MIN_BYTES = 52L
private const val APE_DESC_MAX_BYTES = 4096L
private const val APE_AUDIO_HDR_BYTES = 24

private const val WV_HEADER_BYTES = 32
private const val WV_FLAG_FLOAT = 0x80
private const val WV_FLAG_DSD = Int.MIN_VALUE

private val WV_SAMPLE_RATES = intArrayOf(
    6_000, 8_000, 9_600, 11_025, 12_000, 16_000, 22_050, 24_000,
    32_000, 44_100, 48_000, 64_000, 88_200, 96_000, 192_000,
)

private val LOSSY_EXTS = setOf("mp3", "aac", "ogg", "oga", "opus", "wma", "eac3", "ec3", "ac3", "m4b", "amr", "3gp")
private val LOSSY_CODECS = setOf("MP3", "AAC", "OGG", "OPUS", "WMA", "EAC3", "AC3")
private val CONTAINER_LOSSLESS_EXTS = setOf("flac", "alac", "ape", "wv")
private val CONTAINER_LOSSLESS_CODECS = setOf("FLAC", "ALAC", "APE", "WV")
private val PCM_CONTAINER_EXTS = setOf("wav", "aiff", "aif", "aifc")
private val PCM_CONTAINER_CODECS = setOf("WAV", "AIFF")
private val FLOAT_CAPABLE_EXTS = setOf("wav", "aiff", "aif", "aifc", "wv")
private val FLOAT_CAPABLE_CODECS = setOf("WAV", "AIFF", "WV", "PCM")
private val LOSSLESS_CODECS = setOf("FLAC", "WAV", "ALAC", "APE", "WV", "PCM", "AIFF")
private val KNOWN_FALLBACK_EXTS = setOf(
    "FLAC", "WAV", "AIFF", "AIF", "AIFC", "MP3", "AAC", "M4A",
    "OPUS", "OGG", "OGA", "ALAC", "APE", "WV", "WMA", "DSF", "DFF", "EAC3", "AC3",
)
private val MP4_LOSSY_STSD_TYPES = setOf("mp4a", "Opus", "ac-3", "ec-3")

private val UNKNOWN_ALBUM_ID: Long by lazy { computeSyntheticAlbumId(UNKNOWN_ALBUM_FALLBACK_NAME, "") }

// ═══ State & Contracts ═══
data class SourceAudioFormat(
    val sourceBitsPerSample: Int = 0,
    val isSourceLossless: Boolean = false,
    val isSourceFloat: Boolean = false,
)

enum class SongQualityBadge(val label: String) {
    DSD("DSD"),
    HI_RES("HR"),
    HQ("HQ"),
}

data class ExoAudioFormatSnapshot(
    val songId: Long,
    val mimeType: String?,
    val sampleRate: Int,
    val pcmEncoding: Int,
    val bitrate: Int,
)

internal data class ParsedHeaderInfo(
    val codec: String,
    val sampleRate: Int,
    val bitDepth: Int,
    val isFloat: Boolean = false,
    val isDsd: Boolean = false,
)

private data class CachedSpecs(val specs: String, val exact: Boolean)
private data class RawAudioMeta(
    val mime: String = "",
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val bitrate: Int = 0,
    val isFloat: Boolean = false,
)
private data class SpecsResult(val specs: String, val exact: Boolean)
private data class FormatResult(val format: SourceAudioFormat, val cacheable: Boolean)
private data class Mp4Box(val size: Long, val headerLen: Int, val type: String)

private sealed interface ProbeOutcome {
    data class Parsed(val info: ParsedHeaderInfo) : ProbeOutcome
    data object ConfirmedLossy : ProbeOutcome
    data object Unreadable : ProbeOutcome
}

private sealed interface ByteCursor {
    fun readExact(buf: ByteArray, length: Int = buf.size): Boolean
    fun skip(bytes: Long): Boolean

    class Channel(
        private val ch: FileChannel,
        private var pos: Long,
        private val endLimit: Long,
    ) : ByteCursor {
        override fun readExact(buf: ByteArray, length: Int): Boolean {
            if ((length <= 0) || (length.toLong() > (endLimit - pos))) return false
            val bb = ByteBuffer.wrap(buf, 0, length)
            while (bb.hasRemaining()) {
                val n = ch.read(bb, pos)
                if (n <= 0) return false
                pos += n
            }
            return true
        }

        override fun skip(bytes: Long): Boolean {
            if ((bytes < 0L) || (bytes > (endLimit - pos))) return false
            pos += bytes
            return true
        }
    }

    class Stream(
        private val stream: InputStream,
        private val maxSkipBytes: Long = MAX_STREAM_SKIP_BYTES,
    ) : ByteCursor {
        private var skippedTotal = 0L
        private var scratch: ByteArray? = null

        override fun readExact(buf: ByteArray, length: Int): Boolean {
            var total = 0
            while (total < length) {
                val n = stream.read(buf, total, length - total)
                if (n <= 0) return false
                total += n
            }
            return true
        }

        override fun skip(bytes: Long): Boolean {
            if ((bytes < 0L) || (bytes > (maxSkipBytes - skippedTotal))) return false
            var rem = bytes
            while (rem > 0L) {
                val s = stream.skip(rem)
                if (s > 0L) {
                    rem -= s
                } else {
                    val buf = scratch ?: ByteArray(4096).also { scratch = it }
                    val n = stream.read(buf, 0, minOf(rem, buf.size.toLong()).toInt())
                    if (n <= 0) return false
                    rem -= n
                }
            }
            skippedTotal += bytes
            return true
        }
    }
}

// ═══ Public API ═══
object AudioSpecsHelper {

    private val specsLock = Any()
    private val formatLock = Any()
    private val stripes = Array(EXTRACTION_STRIPE_MASK + 1) { Any() }

    @Volatile
    private var hasSpecsCached: Boolean = false

    private val specsCache = object : LinkedHashMap<Long, CachedSpecs>(INITIAL_CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CachedSpecs>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val sourceFormatCache = object : LinkedHashMap<String, SourceAudioFormat>(INITIAL_CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SourceAudioFormat>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    /** Clears all in-memory specs and source-format LRU caches. */
    fun clearCache() {
        synchronized(specsLock) {
            specsCache.clear()
            hasSpecsCached = false
        }
        synchronized(formatLock) { sourceFormatCache.clear() }
    }

    /** Returns a previously resolved [SourceAudioFormat] from memory with zero I/O. */
    fun getCachedSourceAudioFormat(uri: Uri?, path: String?): SourceAudioFormat? {
        val key = formatCacheKey(uri, path)
        if (key.isEmpty()) return null
        return synchronized(formatLock) { sourceFormatCache[key] }
    }

    /**
     * Derives an immediate non-blocking [SourceAudioFormat] from cache, persisted metadata, and
     * extension without touching storage or Binder IPC. Returns `Pair(format, isExact)` where
     * `isExact == false` indicates an async header probe is still recommended.
     */
    fun inferFastSourceAudioFormat(
        uri: Uri?,
        path: String?,
        persistedBitDepth: Int = 0,
        persistedCodec: String = "",
        mimeHint: String? = null,
    ): Pair<SourceAudioFormat, Boolean> {
        getCachedSourceAudioFormat(uri, path)?.let { return it to true }

        val ext = extractExtFromPathOrUriFast(uri, path)
        val codecUpper = normalizeUpperAsciiFast(persistedCodec)
        val bits = persistedBitDepth.takeIf { it in MIN_BITS..MAX_BITS } ?: 0

        if ((ext == "dsf") || (ext == "dff") || isDsdCodec(codecUpper)) {
            return SourceAudioFormat(1, isSourceLossless = true, isSourceFloat = false) to true
        }
        if ((ext in LOSSY_EXTS) || (codecUpper in LOSSY_CODECS)) {
            return SourceAudioFormat(0, isSourceLossless = false, isSourceFloat = false) to true
        }
        if ((ext in PCM_CONTAINER_EXTS) || (codecUpper in PCM_CONTAINER_CODECS)) {
            return SourceAudioFormat(bits, isSourceLossless = true, isSourceFloat = false) to false
        }
        if ((ext == "wv") || (codecUpper == "WV")) {
            return SourceAudioFormat(bits, isSourceLossless = true, isSourceFloat = false) to ((bits > 0) && (bits < MAX_BITS))
        }
        if ((ext in CONTAINER_LOSSLESS_EXTS) || (codecUpper in CONTAINER_LOSSLESS_CODECS)) {
            return SourceAudioFormat(bits, isSourceLossless = true, isSourceFloat = false) to (bits > 0)
        }
        if ((ext == "m4a") || (ext == "mp4")) {
            return SourceAudioFormat(bits, isSourceLossless = false, isSourceFloat = false) to false
        }
        if (isLossyMimeHint(mimeHint)) {
            return SourceAudioFormat(0, isSourceLossless = false, isSourceFloat = false) to true
        }
        return SourceAudioFormat(bits, isSourceLossless = false, isSourceFloat = false) to false
    }

    /**
     * Inspects container headers to determine true source bit-depth, lossless status, and native
     * floating-point PCM flag so `UsbDacAudioSink` can route Bit-Perfect PCM accurately.
     */
    fun resolveSourceAudioFormat(
        context: Context,
        uri: Uri?,
        path: String?,
        mimeHint: String? = null,
    ): SourceAudioFormat {
        val cleanPath = path?.trim().orEmpty()
        val key = formatCacheKey(uri, cleanPath)
        if (key.isNotEmpty()) {
            synchronized(formatLock) { sourceFormatCache[key] }?.let { return it }
        }
        synchronized(stripes[key.hashCode() and EXTRACTION_STRIPE_MASK]) {
            if (key.isNotEmpty()) {
                synchronized(formatLock) { sourceFormatCache[key] }?.let { return it }
            }
            val result = extractSourceAudioFormat(context, uri, cleanPath, mimeHint)
            if (result.cacheable && key.isNotEmpty()) putFormatCache(key, result.format)
            return result.format
        }
    }

    fun getCachedSpecs(songId: Long): String? =
        if (!hasSpecsCached) null else synchronized(specsLock) { specsCache[songId]?.specs }

    fun hasExactCachedSpecs(songId: Long): Boolean =
        if (!hasSpecsCached) false else synchronized(specsLock) { specsCache[songId]?.exact == true }

    /**
     * Infers instant non-fabricated placeholder specs from cache, persisted metadata, or extension.
     */
    fun getFastFallbackSpecs(song: Song): String {
        getCachedSpecs(song.id)?.let { return it }
        formatPersistedSongSpecs(song)?.let { return it }
        val extUpper = extractExtensionLowerFast(song.path).uppercase(Locale.ROOT)
        return if (extUpper in KNOWN_FALLBACK_EXTS) extUpper else extUpper.ifBlank { "AUDIO" }
    }

    /**
     * Resolves track audio specs via direct container parsing, live [exoFormat], or fallbacks,
     * caching exact results and allowing partial entries to upgrade.
     */
    fun getAudioSpecs(
        context: Context,
        song: Song,
        exoFormat: ExoAudioFormatSnapshot? = null,
    ): String = PerfTrace.section("PD:Data:AudioSpecs") {
        getExactCachedSpecs(song.id)?.let { return@section it }
        synchronized(stripes[song.id.toInt() and EXTRACTION_STRIPE_MASK]) {
            getExactCachedSpecs(song.id)?.let { return@section it }
            val (specs, exact) = extractSpecs(context, song, exoFormat)
            if (specs.isNotBlank()) {
                putSpecsCache(song.id, specs, exact)
                return@section specs
            }
            getCachedSpecs(song.id) ?: getFastFallbackSpecs(song)
        }
    }

    /**
     * Returns true when [specs] indicates DSD or non-lossy PCM exceeding standard 16-bit/48 kHz
     * limits (`>= 24-bit` or `> 48 kHz`). Explicitly rejects known lossy codec prefixes.
     */
    fun isHiRes(specs: String): Boolean {
        if (specs.isBlank()) return false
        if (extractCodecPrefixUpper(specs) in LOSSY_CODECS) return false
        if (specs.contains("DSD", ignoreCase = true)) return true
        return (parseBitDepthFromSpecs(specs) >= HI_RES_MIN_BIT_DEPTH) ||
            (parseKhzFromSpecs(specs) > HI_RES_MAX_STANDARD_KHZ)
    }

    /** Classifies [song] into `DSD`, `HR`, or `HQ` using strict lossless verification. */
    fun resolveSongQualityBadge(song: Song): SongQualityBadge? = resolveSongQualityBadge(
        codec = song.codec,
        sampleRate = song.sampleRate,
        bitDepth = song.bitDepth,
        path = song.path,
        cachedSpecs = getCachedSpecs(song.id),
    )

    internal fun resolveSongQualityBadge(
        codec: String,
        sampleRate: Int,
        bitDepth: Int,
        path: String,
        cachedSpecs: String? = null,
    ): SongQualityBadge? {
        val codecUpper = normalizeUpperAsciiFast(codec)
        val ext = extractExtensionLowerFast(path)
        if (isDsdCodec(codecUpper) || (ext == "dsf") || (ext == "dff")) return SongQualityBadge.DSD

        val hasCached = !cachedSpecs.isNullOrBlank()
        val cachedCodec = if (hasCached) extractCodecPrefixUpper(cachedSpecs) else ""
        if (isDsdCodec(cachedCodec) || (hasCached && cachedSpecs.contains("DSD", ignoreCase = true))) {
            return SongQualityBadge.DSD
        }
        if ((codecUpper in LOSSY_CODECS) || (ext in LOSSY_EXTS) || (cachedCodec in LOSSY_CODECS)) return null

        val confirmedLossless = (codecUpper in LOSSLESS_CODECS) ||
            (ext in CONTAINER_LOSSLESS_EXTS) ||
            (ext in PCM_CONTAINER_EXTS) ||
            (cachedCodec in LOSSLESS_CODECS)
        if (!confirmedLossless) return null

        if ((bitDepth >= HI_RES_MIN_BIT_DEPTH) || (sampleRate > HI_RES_MAX_STANDARD_HZ)) return SongQualityBadge.HI_RES
        if (hasCached && isHiRes(cachedSpecs)) return SongQualityBadge.HI_RES

        if ((bitDepth == HQ_STANDARD_BIT_DEPTH) && ((sampleRate == HQ_CD_HZ) || (sampleRate == HQ_DAT_HZ))) {
            return SongQualityBadge.HQ
        }
        if (hasCached && (parseBitDepthFromSpecs(cachedSpecs) == HQ_STANDARD_BIT_DEPTH)) {
            val khz = parseKhzFromSpecs(cachedSpecs)
            if ((khz == HQ_CD_KHZ) || (khz == HQ_DAT_KHZ)) return SongQualityBadge.HQ
        }
        return null
    }

    /** Resolves song and uniform album badges in one linear pass with at most one cache lock. */
    fun resolveSongAndAlbumQualityBadges(
        songs: List<Song>,
    ): Pair<Map<Long, SongQualityBadge>, Map<Long, SongQualityBadge>> {
        if (songs.isEmpty()) return emptyMap<Long, SongQualityBadge>() to emptyMap()
        val snapshot = snapshotSpecsCacheIfNonEmpty()
        val albumStates = HashMap<Long, Int>((songs.size / 4).coerceAtLeast(16))
        val songBadges = HashMap<Long, SongQualityBadge>((songs.size / 2).coerceAtLeast(16))
        for (i in songs.indices) {
            val s = songs[i]
            val badge = resolveSongQualityBadge(s.codec, s.sampleRate, s.bitDepth, s.path, snapshot?.get(s.id))
            if (badge != null) songBadges[s.id] = badge
            accumulateAlbumState(albumStates, if (isUnknownAlbumName(s.album)) UNKNOWN_ALBUM_ID else s.albumId, badge)
        }
        return songBadges to finalizeAlbumBadges(albumStates)
    }

    /** Resolves album badges for albums whose tracks all share one exact [SongQualityBadge]. */
    fun resolveUniformAlbumQualityBadges(
        songs: List<Song>,
        targetAlbumIds: Set<Long>? = null,
    ): Map<Long, SongQualityBadge> {
        if (songs.isEmpty()) return emptyMap()
        val snapshot = snapshotSpecsCacheIfNonEmpty()
        val states = HashMap<Long, Int>(targetAlbumIds?.size?.coerceAtLeast(16) ?: (songs.size / 4).coerceAtLeast(16))
        for (i in songs.indices) {
            val s = songs[i]
            val albumKey = if (isUnknownAlbumName(s.album)) UNKNOWN_ALBUM_ID else s.albumId
            if ((targetAlbumIds != null) && (albumKey !in targetAlbumIds)) continue
            val badge = resolveSongQualityBadge(s.codec, s.sampleRate, s.bitDepth, s.path, snapshot?.get(s.id))
            accumulateAlbumState(states, albumKey, badge)
        }
        return finalizeAlbumBadges(states)
    }

    internal fun resolveUniformAlbumQualityBadgesFromEntries(
        entries: Iterable<Pair<Long, SongQualityBadge?>>,
    ): Map<Long, SongQualityBadge> {
        val states = HashMap<Long, Int>()
        for ((albumId, badge) in entries) accumulateAlbumState(states, albumId, badge)
        return finalizeAlbumBadges(states)
    }

    /** Formats a sample rate in Hz as locale-independent kHz with half-up tenths rounding. */
    fun formatKhz(sampleRate: Int): String = formatScaledUnit(sampleRate, halfStep = 50L, divisor = 100L, unit = "kHz")

    /** Formats a DSD sample rate in Hz as locale-independent MHz with half-up tenths rounding. */
    fun formatMhz(sampleRate: Int): String = formatScaledUnit(sampleRate, halfStep = 50_000L, divisor = 100_000L, unit = "MHz")

    // ═══ Quality Classification & Formatting ═══
    private fun formatScaledUnit(sampleRate: Int, halfStep: Long, divisor: Long, unit: String): String {
        if (sampleRate <= 0) return ""
        val tenths = (sampleRate.toLong() + halfStep) / divisor
        if (tenths <= 0L) return ""
        val whole = tenths / 10L
        val frac = tenths % 10L
        return if (frac == 0L) "$whole $unit" else "$whole.$frac $unit"
    }

    private fun accumulateAlbumState(states: MutableMap<Long, Int>, albumId: Long, badge: SongQualityBadge?) {
        val cur = states[albumId] ?: 0
        if (cur == ALBUM_STATE_INELIGIBLE) return
        val next = when (badge) {
            SongQualityBadge.DSD -> ALBUM_STATE_DSD
            SongQualityBadge.HI_RES -> ALBUM_STATE_HI_RES
            SongQualityBadge.HQ -> ALBUM_STATE_HQ
            null -> ALBUM_STATE_INELIGIBLE
        }
        states[albumId] = if ((next != ALBUM_STATE_INELIGIBLE) && ((cur == 0) || (cur == next))) next else ALBUM_STATE_INELIGIBLE
    }

    private fun finalizeAlbumBadges(states: Map<Long, Int>): Map<Long, SongQualityBadge> {
        if (states.isEmpty()) return emptyMap()
        val result = HashMap<Long, SongQualityBadge>(states.size)
        for ((id, state) in states) {
            when (state) {
                ALBUM_STATE_DSD -> result[id] = SongQualityBadge.DSD
                ALBUM_STATE_HI_RES -> result[id] = SongQualityBadge.HI_RES
                ALBUM_STATE_HQ -> result[id] = SongQualityBadge.HQ
            }
        }
        return result
    }

    private fun isDsdCodec(codecUpper: String): Boolean =
        codecUpper.startsWith("DSD") || (codecUpper == "DSF") || (codecUpper == "DFF")

    private fun isLosslessCodec(codecUpper: String): Boolean = isDsdCodec(codecUpper) || (codecUpper in LOSSLESS_CODECS)

    private fun isLossyMimeHint(mimeHint: String?): Boolean {
        val lower = mimeHint?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return false
        return lower.contains("mpeg") || lower.contains("opus") || lower.contains("vorbis") ||
            lower.contains("eac3") || lower.contains("ec-3") || lower.contains("ac3") || lower.contains("wma")
    }

    internal fun resolveDsdLabel(sampleRate: Int): String = when {
        sampleRate >= DSD1024_HZ -> "DSD1024"
        sampleRate >= DSD512_HZ -> "DSD512"
        sampleRate >= DSD256_HZ -> "DSD256"
        sampleRate >= DSD128_HZ -> "DSD128"
        sampleRate >= DSD64_HZ -> "DSD64"
        else -> "DSD"
    }

    internal fun resolveCodecName(mime: String, path: String, sampleRate: Int = 0): String {
        val ext = extractExtensionLowerFast(path)
        return when {
            mime.contains("dsd", true) || mime.contains("dsf", true) || mime.contains("dff", true) ||
                (ext == "dsf") || (ext == "dff") -> resolveDsdLabel(sampleRate)
            mime.contains("wavpack", true) || (ext == "wv") -> "WV"
            mime.contains("flac", true) || (ext == "flac") -> "FLAC"
            mime.contains("alac", true) || (ext == "alac") -> "ALAC"
            mime.contains("ape", true) || mime.contains("monkeys", true) || (ext == "ape") -> "APE"
            mime.contains("aiff", true) || (ext == "aiff") || (ext == "aif") || (ext == "aifc") -> "AIFF"
            mime.contains("wav", true) || (ext == "wav") -> "WAV"
            mime.contains("opus", true) || (ext == "opus") -> "OPUS"
            mime.contains("ogg", true) || mime.contains("vorbis", true) || (ext == "ogg") || (ext == "oga") -> "OGG"
            mime.contains("eac3", true) || mime.contains("ec-3", true) || (ext == "eac3") || (ext == "ec3") -> "EAC3"
            mime.contains("ac3", true) || mime.contains("ac-3", true) || (ext == "ac3") -> "AC3"
            mime.contains("wma", true) || (ext == "wma") -> "WMA"
            mime.contains("mpeg", true) || mime.contains("mp3", true) || (ext == "mp3") -> "MP3"
            mime.contains("mp4a", true) || mime.contains("aac", true) ||
                (ext == "aac") || (ext == "m4a") || (ext == "m4b") -> "AAC"
            ext.isNotEmpty() -> ext.uppercase(Locale.ROOT)
            else -> "AUDIO"
        }
    }

    internal fun formatAudioSpecs(
        codec: String,
        sampleRate: Int,
        bitDepth: Int,
        bitrate: Int,
        isFloat: Boolean = false,
    ): String {
        val codecUpper = normalizeUpperAsciiFast(codec)
        if (codecUpper.isEmpty()) return ""
        if (isDsdCodec(codecUpper)) {
            val label = if (sampleRate > 0) resolveDsdLabel(sampleRate) else codecUpper
            val mhz = formatMhz(sampleRate)
            return if (mhz.isNotEmpty()) "$label • 1-bit/$mhz" else label
        }

        val khz = formatKhz(sampleRate)
        val depthPrefix = when {
            bitDepth !in MIN_BITS..MAX_BITS -> ""
            isFloat && (codecUpper in FLOAT_CAPABLE_CODECS) -> "$bitDepth-bit float/"
            else -> "$bitDepth-bit/"
        }
        val kbps = if (bitrate >= MIN_BITRATE_BPS) "${bitrate / 1000} kbps" else ""
        return when {
            codecUpper in LOSSLESS_CODECS -> when {
                khz.isNotEmpty() -> "$codecUpper • $depthPrefix$khz"
                kbps.isNotEmpty() -> "$codecUpper • $kbps"
                else -> codecUpper
            }
            codecUpper in LOSSY_CODECS -> joinSpecParts(codecUpper, kbps, khz)
            else -> joinSpecParts(codecUpper, "$depthPrefix$khz".trimEnd('/'), "")
        }
    }

    private fun joinSpecParts(a: String, b: String, c: String): String = buildString(32) {
        append(a)
        if (b.isNotEmpty()) append(" • ").append(b)
        if (c.isNotEmpty()) append(" • ").append(c)
    }

    private fun hasCompletePersistedSpecs(song: Song): Boolean {
        if (song.sampleRate <= 0) return false
        val c = normalizeUpperAsciiFast(song.codec)
        return when {
            c.isEmpty() -> false
            isDsdCodec(c) -> true
            c in LOSSLESS_CODECS -> song.bitDepth in MIN_BITS..MAX_BITS
            else -> song.bitrate >= MIN_BITRATE_BPS
        }
    }

    private fun formatPersistedSongSpecs(song: Song): String? {
        if ((song.sampleRate <= 0) && (song.bitrate < MIN_BITRATE_BPS)) return null
        val c = normalizeUpperAsciiFast(song.codec)
        if (c.isEmpty()) return null
        return formatAudioSpecs(c, song.sampleRate, song.bitDepth, song.bitrate).takeIf { it.isNotEmpty() }
    }

    // ═══ Specs & Source Format Extraction ═══
    private fun extractSpecs(context: Context, song: Song, exoFormat: ExoAudioFormatSnapshot?): SpecsResult {
        if (song.isWebDav()) return extractWebDavSpecs(context, song, exoFormat)

        val ext = resolveExtension(context, song.contentUri, song.path, mimeHint = null)
        val needsFloatProbe = (ext in FLOAT_CAPABLE_EXTS) && ((song.bitDepth == 0) || (song.bitDepth >= MAX_BITS))
        val canTrustPersisted = when {
            needsFloatProbe || (ext == "alac") -> false
            (ext == "m4a") || (ext == "mp4") -> song.codec.equals("AAC", ignoreCase = true)
            else -> true
        }
        if (canTrustPersisted && hasCompletePersistedSpecs(song)) {
            formatPersistedSongSpecs(song)?.let { return SpecsResult(it, exact = true) }
        }

        probeDirectLocalSpecs(context, song, ext)?.let { return it }

        if (hasCompletePersistedSpecs(song)) {
            formatPersistedSongSpecs(song)?.let { return SpecsResult(it, exact = true) }
        }

        var merged = buildMetaFromExo(song, exoFormat)
        if (isMetaComplete(merged, song.path)) return formatMergedMeta(merged, song.path, exact = true)

        extractWithMediaExtractor(context, song)?.let {
            merged = mergeMeta(merged, it)
            if (isMetaComplete(merged, song.path)) return formatMergedMeta(merged, song.path, exact = true)
        }
        extractWithMetadataRetriever(context, song)?.let {
            merged = mergeMeta(merged, it)
            if (isMetaComplete(merged, song.path)) return formatMergedMeta(merged, song.path, exact = true)
        }

        val resolvedCodec = resolveCodecName(merged.mime, song.path, merged.sampleRate)
        if (!isLosslessCodec(resolvedCodec) && (merged.bitrate < MIN_BITRATE_BPS) && (merged.sampleRate > 0)) {
            val est = estimateAverageBitrateBps(context, song)
            if (est >= MIN_BITRATE_BPS) merged = merged.copy(bitrate = est)
        }
        if ((merged.sampleRate > 0) || (merged.bitrate >= MIN_BITRATE_BPS) || merged.mime.isNotBlank()) {
            return formatMergedMeta(merged, song.path, exact = isMetaComplete(merged, song.path))
        }
        return SpecsResult("", exact = false)
    }

    private fun probeDirectLocalSpecs(context: Context, song: Song, ext: String): SpecsResult? {
        val key = formatCacheKey(song.contentUri, song.path)
        return when (val outcome = probeLocalContainer(context, song.contentUri, song.path, ext)) {
            is ProbeOutcome.Parsed -> {
                val info = outcome.info
                seedFormatCache(key, info)
                val rate = if (info.sampleRate > 0) info.sampleRate else song.sampleRate
                when {
                    info.isDsd -> if (rate > 0) SpecsResult(formatAudioSpecs(resolveDsdLabel(rate), rate, 1, 0), exact = true) else null
                    (rate > 0) && (info.bitDepth in MIN_BITS..MAX_BITS) ->
                        SpecsResult(formatAudioSpecs(info.codec, rate, info.bitDepth, 0, info.isFloat), exact = true)
                    else -> null
                }
            }
            ProbeOutcome.ConfirmedLossy -> {
                if ((ext != "alac") && key.isNotEmpty()) {
                    putFormatCache(key, SourceAudioFormat(0, isSourceLossless = false, isSourceFloat = false))
                }
                null
            }
            ProbeOutcome.Unreadable -> null
        }
    }

    private fun extractWebDavSpecs(context: Context, song: Song, exoFormat: ExoAudioFormatSnapshot?): SpecsResult {
        val ext = extractExtensionLowerFast(song.path)
        val codecUpper = normalizeUpperAsciiFast(song.codec)
        val losslessOrAmbiguous = isLosslessCodec(codecUpper) || (ext in CONTAINER_LOSSLESS_EXTS) ||
            (ext in PCM_CONTAINER_EXTS) || (ext == "dsf") || (ext == "dff") || (ext == "m4a") || (ext == "mp4")
        val needsFloatProbe = (ext in FLOAT_CAPABLE_EXTS) && ((song.bitDepth == 0) || (song.bitDepth >= MAX_BITS))

        if (!needsFloatProbe && hasCompletePersistedSpecs(song)) {
            formatPersistedSongSpecs(song)?.let { return SpecsResult(it, exact = true) }
        }
        if (!losslessOrAmbiguous) {
            formatWebDavExo(song, exoFormat)?.let { return it }
        }

        val meta = parseWebDavMetadata(context, song.contentUri, song.path, song.fileSize)
        if ((meta != null) && ((meta.sampleRate > 0) || (meta.bitrate >= MIN_BITRATE_BPS))) {
            val formatted = formatAudioSpecs(
                codec = meta.codec.ifBlank { song.codec },
                sampleRate = if (meta.sampleRate > 0) meta.sampleRate else song.sampleRate,
                bitDepth = if (meta.bitDepth > 0) meta.bitDepth else song.bitDepth,
                bitrate = if (meta.bitrate >= MIN_BITRATE_BPS) meta.bitrate else song.bitrate,
                isFloat = meta.isFloat,
            )
            val key = formatCacheKey(song.contentUri, song.path)
            if (key.isNotEmpty()) putFormatCache(key, meta.toSourceAudioFormat())
            if (formatted.isNotEmpty()) return SpecsResult(formatted, exact = true)
        }
        return formatWebDavExo(song, exoFormat) ?: SpecsResult(getFastFallbackSpecs(song), exact = false)
    }

    private fun formatWebDavExo(song: Song, exoFormat: ExoAudioFormatSnapshot?): SpecsResult? {
        val snap = exoFormat?.takeIf { (id, mime, sr) ->
            (id == song.id) && (sr > 0) && isMimeCompatibleWithPath(mime, song.path)
        } ?: return null
        val (exoBits, exoFloat) = decodeExoPcmEncoding(snap.pcmEncoding)
        val rate = if (song.sampleRate > 0) song.sampleRate else snap.sampleRate
        val bits = if (song.bitDepth in MIN_BITS..MAX_BITS) song.bitDepth else exoBits
        val bitrate = if (song.bitrate >= MIN_BITRATE_BPS) song.bitrate else snap.bitrate.coerceAtLeast(0)
        val codec = resolveCodecName(snap.mimeType.orEmpty(), song.path, rate)
        val isFloat = exoFloat && (codec in FLOAT_CAPABLE_CODECS)
        val formatted = formatAudioSpecs(codec, rate, bits, bitrate, isFloat)
        if (formatted.isEmpty()) return null
        val usedDecoderFallback = isLosslessCodec(codec) && (song.bitDepth !in MIN_BITS..MAX_BITS) && (exoBits > 0)
        val complete = isMetaComplete(RawAudioMeta(snap.mimeType.orEmpty(), rate, bits, bitrate, isFloat), song.path)
        return SpecsResult(formatted, exact = complete && !usedDecoderFallback)
    }

    private fun extractSourceAudioFormat(context: Context, uri: Uri?, path: String, mimeHint: String?): FormatResult {
        if (isWebDavUri(uri) || isWebDavPath(path)) {
            val meta = parseWebDavMetadata(context, uri, path, knownSize = 0L)
            if (meta != null) return FormatResult(meta.toSourceAudioFormat(), cacheable = true)
            val (fallback, exact) = inferFastSourceAudioFormat(uri = uri, path = path, mimeHint = mimeHint)
            return FormatResult(fallback, cacheable = exact)
        }

        val ext = resolveExtension(context, uri, path, mimeHint)
        if ((ext == "dsf") || (ext == "dff")) {
            return FormatResult(SourceAudioFormat(1, isSourceLossless = true, isSourceFloat = false), cacheable = true)
        }
        if (ext in LOSSY_EXTS) {
            return FormatResult(SourceAudioFormat(0, isSourceLossless = false, isSourceFloat = false), cacheable = true)
        }

        return when (val outcome = probeLocalContainer(context, uri, path, ext)) {
            is ProbeOutcome.Parsed -> FormatResult(outcome.info.toSourceAudioFormat(), cacheable = true)
            ProbeOutcome.ConfirmedLossy -> if (ext == "alac") {
                val bits = queryBitsPerSampleFallback(context, uri, path)
                FormatResult(SourceAudioFormat(bits, isSourceLossless = true, isSourceFloat = false), cacheable = bits in MIN_BITS..MAX_BITS)
            } else {
                FormatResult(SourceAudioFormat(0, isSourceLossless = false, isSourceFloat = false), cacheable = true)
            }
            ProbeOutcome.Unreadable -> resolveUnreadableSourceFormat(context, uri, path, ext, mimeHint)
        }
    }

    private fun resolveUnreadableSourceFormat(
        context: Context,
        uri: Uri?,
        path: String,
        ext: String,
        mimeHint: String?,
    ): FormatResult {
        val isKnownLosslessExt = (ext in CONTAINER_LOSSLESS_EXTS) || (ext in PCM_CONTAINER_EXTS)
        val isLosslessMime = !isKnownLosslessExt && (ext != "m4a") && (ext != "mp4") && isLosslessMimeHint(mimeHint)
        if (isKnownLosslessExt || isLosslessMime) {
            val bits = queryBitsPerSampleFallback(context, uri, path)
            val cacheable = (ext !in FLOAT_CAPABLE_EXTS) && (bits in MIN_BITS..MAX_BITS)
            return FormatResult(SourceAudioFormat(bits, isSourceLossless = true, isSourceFloat = false), cacheable)
        }
        val cacheable = (ext != "m4a") && (ext != "mp4") && !mimeHint.isNullOrBlank()
        return FormatResult(SourceAudioFormat(0, isSourceLossless = false, isSourceFloat = false), cacheable)
    }

    private fun isLosslessMimeHint(mimeHint: String?): Boolean {
        val lower = mimeHint?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return false
        return lower.contains("flac") || lower.contains("alac") || lower.contains("wav") ||
            lower.contains("aiff") || lower.contains("ape") || lower.contains("wavpack")
    }

    private fun probeLocalContainer(context: Context, uri: Uri?, path: String, ext: String): ProbeOutcome = when (ext) {
        "flac" -> openAudioInputStream(context, uri, path)?.use { parseFlacHeaderInfo(it) }
            ?.let(ProbeOutcome::Parsed) ?: ProbeOutcome.Unreadable
        "wav" -> openReadableChannel(context, uri, path) { ch, base, end ->
            probeWav(ByteCursor.Channel(ch, base, end))
        }?.takeIf { it != ProbeOutcome.Unreadable }
            ?: openAudioInputStream(context, uri, path)?.use { probeWav(ByteCursor.Stream(it)) }
            ?: ProbeOutcome.Unreadable
        "aiff", "aif", "aifc" -> resolveAiffMetadata(context, uri, path)?.let { m ->
            if (m.bitDepth in MIN_BITS..MAX_BITS) {
                ProbeOutcome.Parsed(ParsedHeaderInfo("AIFF", m.sampleRate, m.bitDepth, m.isFloat))
            } else {
                ProbeOutcome.Unreadable
            }
        } ?: ProbeOutcome.Unreadable
        "m4a", "mp4", "alac" -> openReadableChannel(context, uri, path) { ch, base, end ->
            probeMp4Alac(ch, base, end)
        } ?: ProbeOutcome.Unreadable
        "dsf", "dff" -> {
            val rate = openReadableChannel(context, uri, path) { ch, base, end ->
                parseDsdSampleRate(ByteCursor.Channel(ch, base, end))
            } ?: openAudioInputStream(context, uri, path)?.use { parseDsdSampleRate(ByteCursor.Stream(it)) }
            rate?.let { ProbeOutcome.Parsed(ParsedHeaderInfo(resolveDsdLabel(it), it, bitDepth = 1, isDsd = true)) }
                ?: ProbeOutcome.Unreadable
        }
        "ape" -> openAudioInputStream(context, uri, path)?.use { parseApeHeaderInfo(it) }
            ?.let(ProbeOutcome::Parsed) ?: ProbeOutcome.Unreadable
        "wv" -> openAudioInputStream(context, uri, path)?.use { parseWavPackHeaderInfo(it) }
            ?.let(ProbeOutcome::Parsed) ?: ProbeOutcome.Unreadable
        else -> ProbeOutcome.Unreadable
    }

    private fun resolveAiffMetadata(context: Context, uri: Uri?, path: String): AiffTrackMetadata? {
        val local = resolveLocalFilePath(uri, path)
        if (local.isNotEmpty()) AiffMetadataHelper.readMetadata(local)?.let { return it }
        return uri?.takeIf { it != Uri.EMPTY }?.let { AiffMetadataHelper.readMetadataFromUri(context, it) }
    }

    private fun ParsedHeaderInfo.toSourceAudioFormat(): SourceAudioFormat =
        if (isDsd) SourceAudioFormat(1, isSourceLossless = true, isSourceFloat = false)
        else SourceAudioFormat(bitDepth, isSourceLossless = true, isSourceFloat = isFloat)

    private fun ExtractedAudioMetadata.toSourceAudioFormat(): SourceAudioFormat {
        val c = normalizeUpperAsciiFast(codec)
        val dsd = isDsdCodec(c)
        val bits = when {
            dsd -> 1
            bitDepth in MIN_BITS..MAX_BITS -> bitDepth
            else -> 0
        }
        return SourceAudioFormat(bits, isSourceLossless = dsd || (c in LOSSLESS_CODECS), isSourceFloat = isFloat && (c in FLOAT_CAPABLE_CODECS))
    }

    private fun buildMetaFromExo(song: Song, exoFormat: ExoAudioFormatSnapshot?): RawAudioMeta {
        val snap = exoFormat?.takeIf { (id, mime, sr) ->
            (id == song.id) && (sr > 0) && isMimeCompatibleWithPath(mime, song.path)
        } ?: return RawAudioMeta()
        val (bits, isFloat) = decodeExoPcmEncoding(snap.pcmEncoding)
        val codec = resolveCodecName(snap.mimeType.orEmpty(), song.path, snap.sampleRate)
        return RawAudioMeta(snap.mimeType.orEmpty(), snap.sampleRate, bits, snap.bitrate.coerceAtLeast(0), isFloat && (codec in FLOAT_CAPABLE_CODECS))
    }

    private fun formatMergedMeta(meta: RawAudioMeta, path: String, exact: Boolean): SpecsResult {
        val codec = resolveCodecName(meta.mime, path, meta.sampleRate)
        return SpecsResult(formatAudioSpecs(codec, meta.sampleRate, meta.bitDepth, meta.bitrate, meta.isFloat), exact)
    }

    @OptIn(UnstableApi::class)
    private fun decodeExoPcmEncoding(pcmEncoding: Int): Pair<Int, Boolean> = when (pcmEncoding) {
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16 to false
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24 to false
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32 to false
        C.ENCODING_PCM_FLOAT -> 32 to true
        else -> 0 to false
    }

    private fun mergeMeta(base: RawAudioMeta, extra: RawAudioMeta): RawAudioMeta = RawAudioMeta(
        mime = when {
            base.mime.isBlank() -> extra.mime
            extra.mime.contains("alac", ignoreCase = true) -> extra.mime
            (base.mime == "audio/mp4") && extra.mime.isNotBlank() -> extra.mime
            else -> base.mime
        },
        sampleRate = if (base.sampleRate > 0) base.sampleRate else extra.sampleRate,
        bitDepth = if (base.bitDepth in MIN_BITS..MAX_BITS) base.bitDepth else extra.bitDepth,
        bitrate = if (base.bitrate >= MIN_BITRATE_BPS) base.bitrate else extra.bitrate,
        isFloat = base.isFloat || extra.isFloat,
    )

    private fun isMetaComplete(meta: RawAudioMeta, path: String): Boolean {
        if (meta.sampleRate <= 0) return false
        val c = resolveCodecName(meta.mime, path, meta.sampleRate)
        return when {
            isDsdCodec(c) -> true
            isLosslessCodec(c) -> meta.bitDepth in MIN_BITS..MAX_BITS
            else -> meta.bitrate >= MIN_BITRATE_BPS
        }
    }

    private fun isMimeCompatibleWithPath(mime: String?, path: String): Boolean {
        if (mime.isNullOrBlank() || path.isBlank()) return true
        return when (extractExtensionLowerFast(path)) {
            "mp3" -> mime.contains("mpeg", true) || mime.contains("mp3", true)
            "flac" -> mime.contains("flac", true)
            "wv" -> mime.contains("wavpack", true) || mime.contains("raw", true)
            "wav" -> !mime.contains("wavpack", true) && (mime.contains("raw", true) || mime.contains("wav", true) || mime.contains("pcm", true))
            "aiff", "aif", "aifc" -> mime.contains("raw", true) || mime.contains("aiff", true) || mime.contains("pcm", true)
            "dsf", "dff" -> mime.contains("dsd", true) || mime.contains("dsf", true) || mime.contains("dff", true)
            "opus" -> mime.contains("opus", true)
            "ogg", "oga" -> mime.contains("ogg", true) || mime.contains("vorbis", true) || mime.contains("opus", true)
            "m4a", "mp4", "aac", "m4b" -> mime.contains("mp4", true) || mime.contains("aac", true) || mime.contains("alac", true)
            "alac" -> mime.contains("alac", true) || mime.contains("mp4", true)
            else -> true
        }
    }

    // ═══ Container Header Parsers ═══
    internal fun parseFlacHeaderInfo(stream: InputStream): ParsedHeaderInfo? = runCatching {
        val cursor = ByteCursor.Stream(stream, maxSkipBytes = MAX_ID3_SKIP_BYTES)
        val marker = readFourBytesAfterOptionalId3(cursor) ?: return null
        if (!isAscii4(marker, 0, 'f', 'L', 'a', 'C')) return null

        val blockHdr = ByteArray(4)
        if (!cursor.readExact(blockHdr)) return null
        val blockType = blockHdr[0].toInt() and 0x7F
        val blockLen = ((blockHdr[1].toInt() and 0xFF) shl 16) or
            ((blockHdr[2].toInt() and 0xFF) shl 8) or (blockHdr[3].toInt() and 0xFF)
        if ((blockType != 0) || (blockLen < FLAC_STREAMINFO_BYTES)) return null

        val payload = ByteArray(FLAC_STREAMINFO_BYTES)
        if (!cursor.readExact(payload)) return null
        var packed = 0L
        for (i in 10..17) packed = (packed shl 8) or (payload[i].toLong() and 0xFFL)
        val sampleRate = (packed ushr 44).toInt()
        val bits = (((packed ushr 36) and 0x1FL) + 1L).toInt()
        if ((sampleRate !in MIN_RATE_HZ..MAX_RATE_HZ) || (bits !in MIN_BITS..MAX_BITS)) return null
        ParsedHeaderInfo("FLAC", sampleRate, bits)
    }.getOrNull()

    internal fun parseWavHeaderInfo(stream: InputStream): ParsedHeaderInfo? =
        (probeWav(ByteCursor.Stream(stream)) as? ProbeOutcome.Parsed)?.info

    internal fun parseWavHeaderFromChannel(
        channel: FileChannel,
        baseOffset: Long = 0L,
        endLimit: Long = channel.size(),
    ): ParsedHeaderInfo? = (probeWav(ByteCursor.Channel(channel, baseOffset, endLimit)) as? ProbeOutcome.Parsed)?.info

    private fun probeWav(cursor: ByteCursor): ProbeOutcome = runCatching {
        val riff = ByteArray(RIFF_HEADER_BYTES)
        if (!cursor.readExact(riff)) return ProbeOutcome.Unreadable
        val validRiff = (isAscii4(riff, 0, 'R', 'I', 'F', 'F') || isAscii4(riff, 0, 'R', 'F', '6', '4')) &&
            isAscii4(riff, 8, 'W', 'A', 'V', 'E')
        if (!validRiff) return ProbeOutcome.Unreadable

        val hdr = ByteArray(CHUNK_HEADER_BYTES)
        var ds64DataSize = -1L
        var steps = 0
        while (steps < MAX_CHUNKS_WALKED) {
            steps++
            if (!cursor.readExact(hdr)) return ProbeOutcome.Unreadable
            val chunkSize = readLeU32(hdr, 4)

            if (isAscii4(hdr, 0, 'f', 'm', 't', ' ') && (chunkSize >= WAV_FMT_MIN_BYTES)) {
                val toRead = minOf(chunkSize, WAV_FMT_EXTENSIBLE_BYTES.toLong()).toInt()
                val fmt = ByteArray(toRead)
                return if (cursor.readExact(fmt, toRead)) parseWavFmtPayload(fmt, toRead) else ProbeOutcome.Unreadable
            }
            if (isAscii4(hdr, 0, 'd', 's', '6', '4') && (chunkSize >= WAV_DS64_MIN_BYTES)) {
                val ds64 = ByteArray(WAV_DS64_MIN_BYTES)
                if (!cursor.readExact(ds64)) return ProbeOutcome.Unreadable
                val dataLen = readLeU64(ds64, 8)
                if (dataLen >= 0L) ds64DataSize = dataLen
                val rem = (chunkSize - WAV_DS64_MIN_BYTES) + (chunkSize and 1L)
                if ((rem > 0L) && !cursor.skip(rem)) return ProbeOutcome.Unreadable
                continue
            }

            val effSize = if (isAscii4(hdr, 0, 'd', 'a', 't', 'a') && (chunkSize == UINT32_MAX) && (ds64DataSize >= 0L)) {
                ds64DataSize
            } else {
                chunkSize
            }
            val padded = effSize + (effSize and 1L)
            if ((padded > 0L) && !cursor.skip(padded)) return ProbeOutcome.Unreadable
        }
        ProbeOutcome.Unreadable
    }.getOrDefault(ProbeOutcome.Unreadable)

    private fun parseWavFmtPayload(fmt: ByteArray, length: Int): ProbeOutcome {
        val formatTag = readLeU16(fmt, 0)
        val sampleRate = readLeU32(fmt, 4)
        var bits = readLeU16(fmt, 14)
        val isFloat = when (formatTag) {
            WAVE_FORMAT_PCM -> false
            WAVE_FORMAT_IEEE_FLOAT -> true
            WAVE_FORMAT_EXTENSIBLE -> {
                if (length < WAV_FMT_EXTENSIBLE_BYTES) return ProbeOutcome.Unreadable
                val validBits = readLeU16(fmt, 18)
                if (validBits in MIN_BITS..MAX_BITS) bits = validBits
                val subTag = readLeU16(fmt, 24)
                if ((subTag != WAVE_FORMAT_PCM) && (subTag != WAVE_FORMAT_IEEE_FLOAT)) return ProbeOutcome.ConfirmedLossy
                subTag == WAVE_FORMAT_IEEE_FLOAT
            }
            else -> return ProbeOutcome.ConfirmedLossy
        }
        if ((sampleRate !in MIN_RATE_HZ.toLong()..MAX_RATE_HZ.toLong()) || (bits !in MIN_BITS..MAX_BITS)) {
            return ProbeOutcome.Unreadable
        }
        return ProbeOutcome.Parsed(ParsedHeaderInfo("WAV", sampleRate.toInt(), bits, isFloat))
    }

    internal fun parseApeHeaderInfo(stream: InputStream): ParsedHeaderInfo? = runCatching {
        val cursor = ByteCursor.Stream(stream, maxSkipBytes = MAX_ID3_SKIP_BYTES)
        val marker = readFourBytesAfterOptionalId3(cursor) ?: return null
        if (!isAscii4(marker, 0, 'M', 'A', 'C', ' ')) return null

        val rest = ByteArray(APE_PROBE_BYTES - 4)
        if (!cursor.readExact(rest)) return null
        val version = readLeU16(rest, 0)
        val sampleRate: Long
        val bits: Int
        if (version >= APE_NEW_MIN_VER) {
            val descBytes = readLeU32(rest, 4)
            if (descBytes !in APE_DESC_MIN_BYTES..APE_DESC_MAX_BYTES) return null
            val skipRest = descBytes - APE_PROBE_BYTES.toLong()
            if ((skipRest > 0L) && !cursor.skip(skipRest)) return null
            val hdr = ByteArray(APE_AUDIO_HDR_BYTES)
            if (!cursor.readExact(hdr)) return null
            bits = readLeU16(hdr, 16)
            sampleRate = readLeU32(hdr, 20)
        } else {
            val flags = readLeU16(rest, 4)
            bits = when {
                (flags and 0x01) != 0 -> 8
                (flags and 0x08) != 0 -> 24
                else -> 16
            }
            sampleRate = readLeU32(rest, 8)
        }
        if ((sampleRate !in MIN_RATE_HZ.toLong()..MAX_RATE_HZ.toLong()) || (bits !in MIN_BITS..MAX_BITS)) return null
        ParsedHeaderInfo("APE", sampleRate.toInt(), bits)
    }.getOrNull()

    internal fun parseWavPackHeaderInfo(stream: InputStream): ParsedHeaderInfo? = runCatching {
        val cursor = ByteCursor.Stream(stream, maxSkipBytes = MAX_ID3_SKIP_BYTES)
        val marker = readFourBytesAfterOptionalId3(cursor) ?: return null
        if (!isAscii4(marker, 0, 'w', 'v', 'p', 'k')) return null

        val rest = ByteArray(WV_HEADER_BYTES - 4)
        if (!cursor.readExact(rest)) return null
        val flags = readLeU32(rest, 20).toInt()
        if ((flags and WV_FLAG_DSD) != 0) {
            return ParsedHeaderInfo("DSD", sampleRate = 0, bitDepth = 1, isFloat = false, isDsd = true)
        }
        val bits = ((flags and 0x03) + 1) * 8
        if (bits !in MIN_BITS..MAX_BITS) return null
        val sampleRate = WV_SAMPLE_RATES.getOrElse((flags ushr 23) and 0x0F) { 0 }
        ParsedHeaderInfo("WV", sampleRate, bits, isFloat = (flags and WV_FLAG_FLOAT) != 0)
    }.getOrNull()

    internal fun parseMp4AlacFromChannel(
        channel: FileChannel,
        baseOffset: Long = 0L,
        endLimit: Long = channel.size(),
    ): ParsedHeaderInfo? = (probeMp4Alac(channel, baseOffset, endLimit) as? ProbeOutcome.Parsed)?.info

    private fun probeMp4Alac(channel: FileChannel, baseOffset: Long, endLimit: Long): ProbeOutcome {
        var pos = baseOffset
        var steps = 0
        while (((pos + MP4_BOX_HDR_BYTES) <= endLimit) && (steps < MAX_CHUNKS_WALKED)) {
            steps++
            val box = readMp4Box(channel, pos, endLimit) ?: return ProbeOutcome.Unreadable
            if (box.type == "moov") {
                return findAlacInMp4Container(channel, pos + box.headerLen, pos + box.size, depth = 0)
            }
            pos += box.size
        }
        return ProbeOutcome.Unreadable
    }

    private fun findAlacInMp4Container(channel: FileChannel, start: Long, end: Long, depth: Int): ProbeOutcome {
        if ((depth > MP4_MAX_DEPTH) || (start >= end)) return ProbeOutcome.Unreadable
        var pos = start
        var steps = 0
        var sawLossy = false
        while (((pos + MP4_BOX_HDR_BYTES) <= end) && (steps < MAX_CHUNKS_WALKED)) {
            steps++
            val box = readMp4Box(channel, pos, end) ?: break
            val payloadStart = pos + box.headerLen
            val boxEnd = pos + box.size
            val childOutcome = when (box.type) {
                "trak", "mdia", "minf", "stbl" -> findAlacInMp4Container(channel, payloadStart, boxEnd, depth + 1)
                "stsd" -> parseStsdForAlac(channel, payloadStart, boxEnd)
                else -> ProbeOutcome.Unreadable
            }
            if (childOutcome is ProbeOutcome.Parsed) return childOutcome
            if (childOutcome == ProbeOutcome.ConfirmedLossy) sawLossy = true
            pos = boxEnd
        }
        return if (sawLossy) ProbeOutcome.ConfirmedLossy else ProbeOutcome.Unreadable
    }

    private fun parseStsdForAlac(channel: FileChannel, start: Long, end: Long): ProbeOutcome {
        val header = readChannelBytes(channel, start, MP4_STSD_HDR_BYTES, end) ?: return ProbeOutcome.Unreadable
        val entryCount = readBeU32(header, 4).coerceAtMost(MP4_MAX_STSD_ENTRIES.toLong()).toInt()
        var pos = start + MP4_STSD_HDR_BYTES
        var sawLossy = false
        var idx = 0
        while ((idx < entryCount) && ((pos + MP4_BOX_HDR_BYTES) <= end)) {
            idx++
            val entry = readMp4Box(channel, pos, end) ?: break
            val entryEnd = pos + entry.size
            if (entry.type == "alac") {
                parseAlacSampleEntry(channel, pos + entry.headerLen, entryEnd)?.let { return ProbeOutcome.Parsed(it) }
            } else if (entry.type in MP4_LOSSY_STSD_TYPES) {
                sawLossy = true
            }
            pos = entryEnd
        }
        return if (sawLossy) ProbeOutcome.ConfirmedLossy else ProbeOutcome.Unreadable
    }

    private fun parseAlacSampleEntry(channel: FileChannel, payloadStart: Long, entryEnd: Long): ParsedHeaderInfo? {
        val verBytes = readChannelBytes(channel, payloadStart + 8L, 2, entryEnd) ?: return null
        val headerBytes = when (readBeU16(verBytes, 0)) {
            1 -> MP4_ENTRY_V1_BYTES
            2 -> MP4_ENTRY_V2_BYTES
            else -> MP4_ENTRY_V0_BYTES
        }
        var pos = payloadStart + headerBytes
        var steps = 0
        while (((pos + MP4_BOX_HDR_BYTES) <= entryEnd) && (steps < MP4_MAX_STSD_ENTRIES)) {
            steps++
            val child = readMp4Box(channel, pos, entryEnd) ?: break
            val childStart = pos + child.headerLen
            val childEnd = pos + child.size
            val childLen = childEnd - childStart
            if ((child.type == "alac") && (childLen >= ALAC_CONFIG_BYTES)) {
                val cfgOffset = if (childLen >= (ALAC_FULLBOX_BYTES + ALAC_CONFIG_BYTES)) childStart + ALAC_FULLBOX_BYTES else childStart
                val cfg = readChannelBytes(channel, cfgOffset, ALAC_CONFIG_BYTES, childEnd) ?: break
                val compatVer = cfg[4].toInt() and 0xFF
                val bits = cfg[5].toInt() and 0xFF
                val rate = readBeU32(cfg, 20)
                if ((compatVer == 0) && (bits in MIN_BITS..MAX_BITS) && (rate in MIN_RATE_HZ.toLong()..MAX_RATE_HZ.toLong())) {
                    return ParsedHeaderInfo("ALAC", rate.toInt(), bits)
                }
            }
            pos = childEnd
        }
        return null
    }

    private fun readMp4Box(channel: FileChannel, offset: Long, limit: Long): Mp4Box? {
        val buf = readChannelBytes(channel, offset, MP4_BOX_HDR_BYTES, limit) ?: return null
        val size32 = readBeU32(buf, 0)
        val type = String(buf, 4, 4, Charsets.ISO_8859_1)
        val (size, headerLen) = when (size32) {
            1L -> {
                val ext = readChannelBytes(channel, offset + MP4_BOX_HDR_BYTES, 8, limit) ?: return null
                readBeU64(ext, 0) to MP4_EXT_HDR_BYTES
            }
            0L -> (limit - offset) to MP4_BOX_HDR_BYTES
            else -> size32 to MP4_BOX_HDR_BYTES
        }
        if ((size < headerLen.toLong()) || (size > (limit - offset))) return null
        return Mp4Box(size, headerLen, type)
    }

    internal fun parseDsdHeader(stream: InputStream): String? =
        parseDsdSampleRate(ByteCursor.Stream(stream))?.let { formatAudioSpecs(resolveDsdLabel(it), it, 1, 0) }

    internal fun parseDsdFromChannel(
        channel: FileChannel,
        baseOffset: Long = 0L,
        endLimit: Long = channel.size(),
    ): String? = parseDsdSampleRate(ByteCursor.Channel(channel, baseOffset, endLimit))
        ?.let { formatAudioSpecs(resolveDsdLabel(it), it, 1, 0) }

    private fun parseDsdSampleRate(cursor: ByteCursor): Int? = runCatching {
        val head = ByteArray(16)
        if (!cursor.readExact(head)) return null
        when {
            isAscii4(head, 0, 'D', 'S', 'D', ' ') -> {
                val chunk0Size = readLeU64(head, 4)
                if (chunk0Size !in DSF_MIN_CHUNK0_BYTES..DSF_MAX_CHUNK0_BYTES) return null
                if (((chunk0Size - 16L) > 0L) && !cursor.skip(chunk0Size - 16L)) return null
                val fmt = ByteArray(DSF_FMT_PROBE_BYTES)
                if (!cursor.readExact(fmt) || !isAscii4(fmt, 0, 'f', 'm', 't', ' ')) return null
                validateDsdRate(readLeU32(fmt, 28))
            }
            isAscii4(head, 0, 'F', 'R', 'M', '8') && isAscii4(head, 12, 'D', 'S', 'D', ' ') -> parseDffSampleRate(cursor)
            else -> null
        }
    }.getOrNull()

    private fun parseDffSampleRate(cursor: ByteCursor): Int? {
        val hdr = ByteArray(DFF_CHUNK_HDR_BYTES)
        var steps = 0
        while (steps < MAX_CHUNKS_WALKED) {
            steps++
            if (!cursor.readExact(hdr)) return null
            val chunkSize = readBeU64(hdr, 4)
            if (chunkSize !in 0L until Long.MAX_VALUE) return null

            if (isAscii4(hdr, 0, 'P', 'R', 'O', 'P') && (chunkSize >= 4L)) {
                val propType = ByteArray(4)
                if (!cursor.readExact(propType)) return null
                val rem = chunkSize - 4L
                if (isAscii4(propType, 0, 'S', 'N', 'D', ' ')) return parseDffPropSnd(cursor, hdr, rem)
                val skipLeft = rem + (chunkSize and 1L)
                if ((skipLeft > 0L) && !cursor.skip(skipLeft)) return null
                continue
            }
            if (isAscii4(hdr, 0, 'D', 'S', 'D', ' ')) return null
            val padded = chunkSize + (chunkSize and 1L)
            if ((padded > 0L) && !cursor.skip(padded)) return null
        }
        return null
    }

    private fun parseDffPropSnd(cursor: ByteCursor, hdr: ByteArray, initialRemaining: Long): Int? {
        var remaining = initialRemaining
        var steps = 0
        while ((remaining >= DFF_CHUNK_HDR_BYTES) && (steps < MAX_CHUNKS_WALKED)) {
            steps++
            if (!cursor.readExact(hdr)) return null
            remaining -= DFF_CHUNK_HDR_BYTES
            val subSize = readBeU64(hdr, 4)
            if (subSize !in 0L..remaining) return null
            if (isAscii4(hdr, 0, 'F', 'S', ' ', ' ') && (subSize >= 4L)) {
                val fsBuf = ByteArray(4)
                return if (cursor.readExact(fsBuf)) validateDsdRate(readBeU32(fsBuf, 0)) else null
            }
            val toSkip = minOf(subSize + (subSize and 1L), remaining)
            if ((toSkip > 0L) && !cursor.skip(toSkip)) return null
            remaining -= toSkip
        }
        return null
    }

    private fun validateDsdRate(rateLong: Long): Int? =
        if (rateLong in DSD_MIN_RATE_HZ.toLong()..DSD_MAX_RATE_HZ.toLong()) rateLong.toInt() else null

    // ═══ Platform & WebDAV Fallbacks ═══
    private fun parseWebDavMetadata(context: Context, uri: Uri?, path: String, knownSize: Long): ExtractedAudioMetadata? {
        val rawUri = uri?.toString()?.takeIf { isWebDavPath(it) } ?: path
        val parsed = WebDavUrlUtils.parseWebDavInternalUri(rawUri) ?: return null
        val (account, password) = WebDavAccountRepository.getInstance(context).getCredentials(parsed.first) ?: return null
        val httpUrl = WebDavUrlUtils.buildHttpUrl(account, parsed.second)
        if (httpUrl.isBlank()) return null

        val factory = WebDavHttpClientFactory.getInstance()
        val byteSource = HttpRangeByteSource(
            client = factory.getClient(account),
            url = httpUrl,
            authHeader = factory.buildBasicAuthHeader(account.username, password),
            knownSize = knownSize,
        )
        return runCatching { AudioMetadataParser.parseByteSource(byteSource, extractExtensionLowerFast(parsed.second)) }.getOrNull()
    }

    private fun extractWithMediaExtractor(context: Context, song: Song): RawAudioMeta? =
        withAudioMediaFormat(context, song.contentUri, song.path) { fmt ->
            val mime = if (fmt.containsKey(MediaFormat.KEY_MIME)) fmt.getString(MediaFormat.KEY_MIME).orEmpty() else ""
            val sr = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
            val br = if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) fmt.getInteger(MediaFormat.KEY_BIT_RATE) else 0
            val bits = if (fmt.containsKey("bits-per-sample")) fmt.getInteger("bits-per-sample") else 0
            if ((sr <= 0) && (br < MIN_BITRATE_BPS) && mime.isBlank() && (bits <= 0)) null else RawAudioMeta(mime, sr, bits, br)
        }

    @SuppressLint("InlinedApi")
    private fun extractWithMetadataRetriever(context: Context, song: Song): RawAudioMeta? =
        withMetadataRetriever(context, song.contentUri, song.path) { mmr ->
            val mime = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
            val br = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            val sr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() ?: 0
            } else 0
            val bits = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull() ?: 0
            } else 0
            if ((sr <= 0) && (br < MIN_BITRATE_BPS) && mime.isBlank() && (bits <= 0)) null else RawAudioMeta(mime, sr, bits, br)
        }

    private fun queryBitsPerSampleFallback(context: Context, uri: Uri?, path: String): Int {
        val fromExtractor = withAudioMediaFormat(context, uri, path, logErrors = true) { fmt ->
            if (fmt.containsKey("bits-per-sample")) fmt.getInteger("bits-per-sample").takeIf { it in MIN_BITS..MAX_BITS } else null
        }
        if (fromExtractor != null) return fromExtractor
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0
        return withMetadataRetriever(context, uri, path, logErrors = true) { mmr ->
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()?.takeIf { it in MIN_BITS..MAX_BITS }
        } ?: 0
    }

    private inline fun <T> withAudioMediaFormat(
        context: Context,
        uri: Uri?,
        path: String,
        logErrors: Boolean = false,
        block: (MediaFormat) -> T?,
    ): T? {
        val extractor = MediaExtractor()
        return try {
            val local = resolveLocalFilePath(uri, path)
            val setLocal = local.isNotEmpty() && File(local).let { it.exists() && it.canRead() } &&
                runCatching { extractor.setDataSource(local) }.isSuccess
            if (!setLocal) {
                if ((uri == null) || (uri == Uri.EMPTY)) return null
                extractor.setDataSource(context, uri, null)
            }
            val count = extractor.trackCount
            if (count <= 0) return null
            var chosen: MediaFormat? = null
            for (i in 0 until count) {
                val cand = extractor.getTrackFormat(i)
                val mime = if (cand.containsKey(MediaFormat.KEY_MIME)) cand.getString(MediaFormat.KEY_MIME).orEmpty() else ""
                if (mime.startsWith("audio/", ignoreCase = true)) {
                    chosen = cand
                    break
                }
            }
            block(chosen ?: extractor.getTrackFormat(0))
        } catch (e: Exception) {
            if (logErrors) PDLog.d(PDLog.PLAYBACK, "SPECS_BITS_EXTRACTOR_ERR") { "err=${e.message}" }
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private inline fun <T> withMetadataRetriever(
        context: Context,
        uri: Uri?,
        path: String,
        logErrors: Boolean = false,
        block: (MediaMetadataRetriever) -> T?,
    ): T? {
        val mmr = MediaMetadataRetriever()
        return try {
            val local = resolveLocalFilePath(uri, path)
            val setLocal = local.isNotEmpty() && File(local).let { it.exists() && it.canRead() } &&
                runCatching { mmr.setDataSource(local) }.isSuccess
            if (!setLocal) {
                if ((uri == null) || (uri == Uri.EMPTY)) return null
                mmr.setDataSource(context, uri)
            }
            block(mmr)
        } catch (e: Exception) {
            if (logErrors) PDLog.d(PDLog.PLAYBACK, "SPECS_BITS_MMR_ERR") { "err=${e.message}" }
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun estimateAverageBitrateBps(context: Context, song: Song): Int {
        if (song.duration < MIN_EST_DURATION_MS) return 0
        val bytes = resolveFileSizeBytes(context, song)
        if (bytes <= 0L) return 0
        val bps = (bytes * 8_000L) / song.duration
        return if (bps in MIN_EST_BITRATE_BPS..MAX_EST_BITRATE_BPS) bps.toInt() else 0
    }

    private fun resolveFileSizeBytes(context: Context, song: Song): Long {
        if (song.fileSize > 0L) return song.fileSize
        val local = resolveLocalFilePath(song.contentUri, song.path)
        if (local.isNotEmpty()) {
            val len = File(local).takeIf { it.exists() && it.canRead() }?.length() ?: 0L
            if (len > 0L) return len
        }
        if (song.contentUri == Uri.EMPTY) return 0L
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(song.contentUri, "r")?.use { it.length.coerceAtLeast(0L) } ?: 0L
        }.getOrDefault(0L)
    }

    // ═══ Low-Level Cache, I/O & Binary Helpers ═══
    private fun getExactCachedSpecs(songId: Long): String? =
        if (!hasSpecsCached) null else synchronized(specsLock) { specsCache[songId]?.takeIf { it.exact }?.specs }

    private fun putSpecsCache(songId: Long, specs: String, exact: Boolean) {
        synchronized(specsLock) {
            val cur = specsCache[songId]
            if (exact || (cur == null) || !cur.exact) {
                specsCache[songId] = CachedSpecs(specs, exact)
                hasSpecsCached = true
            }
        }
    }

    private fun snapshotSpecsCacheIfNonEmpty(): Map<Long, String>? {
        if (!hasSpecsCached) return null
        return synchronized(specsLock) {
            if (specsCache.isEmpty()) return null
            HashMap<Long, String>(specsCache.size).apply {
                for ((id, entry) in specsCache) put(id, entry.specs)
            }
        }
    }

    private fun formatCacheKey(uri: Uri?, path: String?): String =
        path?.trim()?.takeIf { it.isNotEmpty() } ?: uri?.takeIf { it != Uri.EMPTY }?.toString().orEmpty()

    private fun putFormatCache(key: String, format: SourceAudioFormat) {
        synchronized(formatLock) { sourceFormatCache[key] = format }
    }

    private fun seedFormatCache(key: String, info: ParsedHeaderInfo) {
        if (key.isNotEmpty()) putFormatCache(key, info.toSourceAudioFormat())
    }

    private fun resolveLocalFilePath(uri: Uri?, path: String?): String =
        path?.trim()?.takeIf { it.isNotEmpty() } ?: uri?.takeIf { it.scheme == "file" }?.path?.trim().orEmpty()

    private inline fun <T> openReadableChannel(
        context: Context,
        uri: Uri?,
        path: String,
        block: (channel: FileChannel, baseOffset: Long, endLimit: Long) -> T?,
    ): T? {
        val local = resolveLocalFilePath(uri, path)
        if (local.isNotEmpty()) {
            val file = File(local)
            if (file.exists() && file.canRead()) {
                val res = runCatching {
                    FileInputStream(file).use { fis ->
                        val sz = fis.channel.size()
                        if (sz > 0L) block(fis.channel, 0L, sz) else null
                    }
                }.getOrNull()
                if (res != null) return res
            }
        }
        if ((uri == null) || (uri == Uri.EMPTY)) return null
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                val start = afd.startOffset.coerceAtLeast(0L)
                FileInputStream(afd.fileDescriptor).use { fis ->
                    val total = fis.channel.size()
                    if (total <= start) return@use null
                    val end = if (afd.declaredLength > 0L) minOf(total, start + afd.declaredLength) else total
                    if (end > start) block(fis.channel, start, end) else null
                }
            }
        }.getOrNull()
    }

    private fun openAudioInputStream(context: Context, uri: Uri?, path: String): InputStream? {
        val local = resolveLocalFilePath(uri, path)
        if (local.isNotEmpty()) {
            val file = File(local)
            if (file.exists() && file.canRead()) {
                runCatching { return BufferedInputStream(FileInputStream(file), STREAM_BUFFER_BYTES) }
            }
        }
        if ((uri == null) || (uri == Uri.EMPTY)) return null
        return runCatching {
            context.contentResolver.openInputStream(uri)?.let { BufferedInputStream(it, STREAM_BUFFER_BYTES) }
        }.getOrNull()
    }

    private fun resolveExtension(context: Context, uri: Uri?, path: String, mimeHint: String?): String {
        val fast = extractExtFromPathOrUriFast(uri, path)
        if (fast.isNotEmpty()) return fast
        val mime = mimeHint?.takeIf { it.isNotBlank() } ?: runCatching {
            if ((uri != null) && (uri != Uri.EMPTY)) context.contentResolver.getType(uri).orEmpty() else ""
        }.getOrDefault("")
        return when {
            mime.isBlank() -> ""
            mime.contains("flac", true) -> "flac"
            mime.contains("wavpack", true) -> "wv"
            mime.contains("wav", true) -> "wav"
            mime.contains("aiff", true) -> "aiff"
            mime.contains("ape", true) || mime.contains("monkeys", true) -> "ape"
            mime.contains("dsf", true) -> "dsf"
            mime.contains("dff", true) -> "dff"
            mime.contains("dsd", true) -> "dsf"
            mime.contains("alac", true) -> "alac"
            mime.contains("mp4", true) -> "m4a"
            mime.contains("mpeg", true) || mime.contains("mp3", true) -> "mp3"
            mime.contains("opus", true) -> "opus"
            mime.contains("ogg", true) || mime.contains("vorbis", true) -> "ogg"
            mime.contains("aac", true) -> "aac"
            mime.contains("eac3", true) || mime.contains("ec-3", true) -> "eac3"
            mime.contains("ac3", true) || mime.contains("ac-3", true) -> "ac3"
            mime.contains("wma", true) -> "wma"
            else -> ""
        }
    }

    private fun extractExtFromPathOrUriFast(uri: Uri?, path: String?): String {
        val fromPath = extractExtensionLowerFast(path)
        if (fromPath.isNotEmpty()) return fromPath
        val fromUri = extractExtensionLowerFast(uri?.lastPathSegment)
        return if ((fromUri.length in 2..5) && fromUri.all(Char::isLetterOrDigit)) fromUri else ""
    }

    internal fun extractExtensionLowerFast(pathOrName: String?): String {
        if (pathOrName.isNullOrBlank()) return ""
        var end = pathOrName.length
        while ((end > 0) && pathOrName[end - 1].isWhitespace()) end--
        if (end == 0) return ""
        val lastDot = pathOrName.lastIndexOf('.', startIndex = end - 1)
        if ((lastDot <= 0) || (lastDot >= end - 1)) return ""
        val lastSep = maxOf(pathOrName.lastIndexOf('/', end - 1), pathOrName.lastIndexOf('\\', end - 1))
        if (lastDot <= lastSep + 1) return ""
        return pathOrName.substring(lastDot + 1, end).lowercase(Locale.ROOT)
    }

    private fun normalizeUpperAsciiFast(raw: String): String {
        if (raw.isEmpty()) return ""
        var start = 0
        var end = raw.length
        while ((start < end) && raw[start].isWhitespace()) start++
        while ((end > start) && raw[end - 1].isWhitespace()) end--
        if (start >= end) return ""
        var needsChange = (start != 0) || (end != raw.length)
        if (!needsChange) {
            for (i in start until end) {
                if ((raw[i] in 'a'..'z') || (raw[i].code > 127)) {
                    needsChange = true
                    break
                }
            }
        }
        return if (!needsChange) raw else raw.substring(start, end).uppercase(Locale.ROOT)
    }

    private fun extractCodecPrefixUpper(specs: String): String {
        val bullet = specs.indexOf('•')
        return normalizeUpperAsciiFast(if (bullet >= 0) specs.substring(0, bullet) else specs)
    }

    private fun parseBitDepthFromSpecs(specs: String): Int {
        var i = 0
        while (i <= specs.length - 3) {
            val isBit = ((specs[i] == 'b') || (specs[i] == 'B')) &&
                ((specs[i + 1] == 'i') || (specs[i + 1] == 'I')) &&
                ((specs[i + 2] == 't') || (specs[i + 2] == 'T'))
            if (isBit) {
                var p = i - 1
                while ((p >= 0) && ((specs[p] == '-') || specs[p].isWhitespace())) p--
                val digitEnd = p
                while ((p >= 0) && (specs[p] in '0'..'9')) p--
                val digitStart = p + 1
                if ((digitStart <= digitEnd) && ((digitEnd - digitStart) < 4)) {
                    var value = 0
                    for (k in digitStart..digitEnd) value = (value * 10) + (specs[k] - '0')
                    return value
                }
            }
            i++
        }
        return 0
    }

    private fun parseKhzFromSpecs(specs: String): Double {
        var i = 0
        while (i <= specs.length - 3) {
            val isKhz = ((specs[i] == 'k') || (specs[i] == 'K')) &&
                ((specs[i + 1] == 'h') || (specs[i + 1] == 'H')) &&
                ((specs[i + 2] == 'z') || (specs[i + 2] == 'Z'))
            if (isKhz) {
                var p = i - 1
                while ((p >= 0) && specs[p].isWhitespace()) p--
                val end = p + 1
                while ((p >= 0) && ((specs[p] in '0'..'9') || (specs[p] == '.') || (specs[p] == ','))) p--
                val start = p + 1
                if (start < end) return parseSimpleDecimalSlice(specs, start, end)
            }
            i++
        }
        return 0.0
    }

    private fun parseSimpleDecimalSlice(text: String, start: Int, end: Int): Double {
        var whole = 0L
        var frac = 0L
        var fracScale = 1L
        var seenSep = false
        var hasDigits = false
        for (i in start until end) {
            val c = text[i]
            when {
                c in '0'..'9' -> {
                    hasDigits = true
                    if (!seenSep) {
                        whole = (whole * 10L) + (c - '0')
                    } else if (fracScale < 1_000_000L) {
                        frac = (frac * 10L) + (c - '0')
                        fracScale *= 10L
                    }
                }
                (c == '.') || (c == ',') -> {
                    if (seenSep) return 0.0
                    seenSep = true
                }
                else -> return 0.0
            }
        }
        if (!hasDigits) return 0.0
        return if (fracScale == 1L) whole.toDouble() else ((whole * fracScale) + frac).toDouble() / fracScale.toDouble()
    }

    private fun readFourBytesAfterOptionalId3(cursor: ByteCursor): ByteArray? {
        val marker = ByteArray(4)
        if (!cursor.readExact(marker)) return null
        if ((marker[0] != 'I'.code.toByte()) || (marker[1] != 'D'.code.toByte()) || (marker[2] != '3'.code.toByte())) {
            return marker
        }
        val major = marker[3].toInt() and 0xFF
        val rest = ByteArray(ID3_HEADER_BYTES - 4)
        if (!cursor.readExact(rest)) return null
        val flags = rest[1].toInt() and 0xFF
        val id3Size = ((rest[2].toLong() and 0x7FL) shl 21) or ((rest[3].toLong() and 0x7FL) shl 14) or
            ((rest[4].toLong() and 0x7FL) shl 7) or (rest[5].toLong() and 0x7FL)
        val totalSkip = id3Size + if ((major == 4) && ((flags and ID3_V24_FOOTER_FLAG) != 0)) 10L else 0L
        if ((totalSkip > MAX_ID3_SKIP_BYTES) || ((totalSkip > 0L) && !cursor.skip(totalSkip))) return null
        return if (cursor.readExact(marker)) marker else null
    }

    private fun readChannelBytes(channel: FileChannel, offset: Long, length: Int, limit: Long): ByteArray? {
        if ((offset < 0L) || (length <= 0) || (length.toLong() > (limit - offset))) return null
        val out = ByteArray(length)
        val bb = ByteBuffer.wrap(out)
        var pos = offset
        while (bb.hasRemaining()) {
            val n = channel.read(bb, pos)
            if (n <= 0) return null
            pos += n
        }
        return out
    }

    private fun isAscii4(b: ByteArray, o: Int, c0: Char, c1: Char, c2: Char, c3: Char): Boolean =
        (b[o] == c0.code.toByte()) && (b[o + 1] == c1.code.toByte()) && (b[o + 2] == c2.code.toByte()) && (b[o + 3] == c3.code.toByte())

    private fun readLeU16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun readBeU16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun readLeU32(b: ByteArray, o: Int): Long = (b[o].toLong() and 0xFFL) or
        ((b[o + 1].toLong() and 0xFFL) shl 8) or ((b[o + 2].toLong() and 0xFFL) shl 16) or ((b[o + 3].toLong() and 0xFFL) shl 24)
    private fun readBeU32(b: ByteArray, o: Int): Long = ((b[o].toLong() and 0xFFL) shl 24) or
        ((b[o + 1].toLong() and 0xFFL) shl 16) or ((b[o + 2].toLong() and 0xFFL) shl 8) or (b[o + 3].toLong() and 0xFFL)
    private fun readLeU64(b: ByteArray, o: Int): Long = readLeU32(b, o) or (readLeU32(b, o + 4) shl 32)
    private fun readBeU64(b: ByteArray, o: Int): Long = (readBeU32(b, o) shl 32) or readBeU32(b, o + 4)
}
