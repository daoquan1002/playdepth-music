/** AudioMetadataParser — Single-open byte-level audio tag and Hi-Res technical spec extractor. */
package com.quandot.musicplayer.core.database.scanner

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.CodingErrorAction
import java.util.Locale

// ═══ Constants ═══
internal const val MIN_VALID_YEAR = 1900
internal const val MAX_VALID_YEAR = 2100
internal const val MAX_CONTAINER_WALK_STEPS = 2048
internal const val MAX_ID3_FRAMES_WALKED = 512
internal const val MAX_TEXT_FRAME_BYTES = 8192
internal const val MAX_UNSYNC_ID3_TAG_BYTES = 16 * 1024 * 1024
internal const val MAX_VORBIS_COMMENT_BYTES = 16 * 1024 * 1024
internal const val MAX_OGG_SCAN_BYTES = 20 * 1024 * 1024
internal const val MAX_APEV2_TAG_BYTES = 2 * 1024 * 1024
internal const val OGG_TAIL_SEARCH_BYTES = 65_536
internal const val MP3_SYNC_SEARCH_BYTES = 32_768
internal const val ID3_HEADER_BYTES = 10
internal const val FLAC_BLOCK_STREAMINFO = 0
internal const val FLAC_BLOCK_VORBIS_COMMENT = 4
internal const val MAX_EMBEDDED_ART_BYTES = 4 * 1024 * 1024
internal const val MAX_ID3_CHUNK_BYTES = 8 * 1024 * 1024L
internal const val OGG_PICTURE_KEY_PREFIX = "METADATA_BLOCK_PICTURE="
internal const val WAVE_FORMAT_IEEE_FLOAT = 3
internal const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE

internal val YEAR_REGEX = Regex("""\b(19\d{2}|20\d{2}|2100)\b""")
internal val ID3_GENRE_NUMERIC_REGEX = Regex("""^\((\d+)\)(.*)$""")

internal val WAVPACK_SAMPLE_RATES = intArrayOf(
    6000, 8000, 9600, 11025, 12000, 16000, 22050, 24000,
    32000, 44100, 48000, 64000, 88200, 96000, 192000, 0
)

internal val MPEG1_L3_BITRATES = intArrayOf(
    0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0
)
internal val MPEG2_L3_BITRATES = intArrayOf(
    0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0
)
internal val MPEG1_L2_BITRATES = intArrayOf(
    0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 0
)
internal val MPEG1_SAMPLE_RATES = intArrayOf(44100, 48000, 32000, 0)
internal val MPEG2_SAMPLE_RATES = intArrayOf(22050, 24000, 16000, 0)
internal val MPEG25_SAMPLE_RATES = intArrayOf(11025, 12000, 8000, 0)

internal val ID3V1_GENRES = arrayOf(
    "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop",
    "Jazz", "Metal", "New Age", "Oldies", "Other", "Pop", "R&B", "Rap", "Reggae", "Rock",
    "Techno", "Industrial", "Alternative", "Ska", "Death Metal", "Pranks", "Soundtrack",
    "Euro-Techno", "Ambient", "Trip-Hop", "Vocal", "Jazz+Funk", "Fusion", "Trance",
    "Classical", "Instrumental", "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise",
    "AlternRock", "Bass", "Soul", "Punk", "Space", "Meditative", "Instrumental Pop",
    "Instrumental Rock", "Ethnic", "Gothic", "Darkwave", "Techno-Industrial", "Electronic",
    "Pop-Folk", "Eurodance", "Dream", "Southern Rock", "Comedy", "Cult", "Gangsta",
    "Top 40", "Christian Rap", "Pop/Funk", "Jungle", "Native American", "Cabaret",
    "New Wave", "Psychedelic", "Rave", "Showtunes", "Trailer", "Lo-Fi", "Tribal",
    "Acid Punk", "Acid Jazz", "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock",
    "Folk", "Folk-Rock", "National Folk", "Swing", "Fast Fusion", "Bebob", "Latin",
    "Revival", "Celtic", "Bluegrass", "Avantgarde", "Gothic Rock", "Progressive Rock",
    "Psychedelic Rock", "Symphonic Rock", "Slow Rock", "Big Band", "Chorus",
    "Easy Listening", "Acoustic", "Humour", "Speech", "Chanson", "Opera", "Chamber Music",
    "Sonata", "Symphony", "Booty Bass", "Primus", "Porn Groove", "Satire", "Slow Jam",
    "Club", "Tango", "Samba", "Folklore", "Ballad", "Power Ballad", "Rhythmic Soul",
    "Freestyle", "Duet", "Punk Rock", "Drum Solo", "A capella", "Euro-House", "Dance Hall"
)

internal val OGG_OPUS_HEAD_MAGIC = "OpusHead".toByteArray(Charsets.US_ASCII)
internal val OGG_OPUS_TAGS_MAGIC = "OpusTags".toByteArray(Charsets.US_ASCII)
internal val OGG_VORBIS_ID_MAGIC = byteArrayOf(
    0x01, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte()
)
internal val OGG_VORBIS_TAGS_MAGIC = byteArrayOf(
    0x03, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte()
)

// ═══ Byte Source Abstraction ═══
internal interface RandomAccessByteSource {
    val size: Long
    fun readBytes(offset: Long, length: Int): ByteArray?
}

internal class FileChannelByteSource(
    internal val channel: FileChannel
) : RandomAccessByteSource {
    internal val readAheadBuf = ByteArray(16 * 1024)
    internal var bufStart = -1L
    internal var bufLen = 0

    override val size: Long = runCatching { channel.size() }.getOrDefault(0L)

    override fun readBytes(offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0) return null
        if (size > 0L && offset >= size) return null

        if (length <= readAheadBuf.size) {
            if (bufStart >= 0L && offset >= bufStart && offset + length <= bufStart + bufLen) {
                val rel = (offset - bufStart).toInt()
                return readAheadBuf.copyOfRange(rel, rel + length)
            }
            val readStart = if (size > readAheadBuf.size && offset + readAheadBuf.size > size) {
                (size - readAheadBuf.size).coerceAtLeast(0L)
            } else {
                offset
            }
            val bb = ByteBuffer.wrap(readAheadBuf)
            var pos = readStart
            var total = 0
            while (bb.hasRemaining()) {
                val n = channel.read(bb, pos)
                if (n <= 0) break
                pos += n
                total += n
            }
            if (total > 0) {
                bufStart = readStart
                bufLen = total
                if (offset >= bufStart && offset + length <= bufStart + bufLen) {
                    val rel = (offset - bufStart).toInt()
                    return readAheadBuf.copyOfRange(rel, rel + length)
                }
            }
            return null
        }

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
}

// ═══ Parser API ═══
object AudioMetadataParser {
    internal data class MpegFrameHeader(
        val versionBits: Int,
        val layerBits: Int,
        val sampleRate: Int,
        val bitrateKbps: Int,
        val samplesPerFrame: Int,
        val frameLengthBytes: Int,
        val isMono: Boolean
    )

    internal data class Mp4Box(val contentStart: Long, val end: Long)

    fun extract(context: Context, candidate: ScannedFileCandidate): ExtractedAudioMetadata {
        val ext = extractExtensionLower(candidate.path.ifBlank { candidate.displayName })
        var parsed = parseViaDirectChannel(context, candidate.path, candidate.contentUri, ext)

        val needsMmrFallback = parsed == null ||
            (parsed.durationMs <= 0L && candidate.durationMs <= 0L) ||
            (parsed.durationEstimated && candidate.durationMs <= 0L) ||
            (parsed.sampleRate <= 0 && parsed.bitrate <= 0) ||
            (parsed.title.isNullOrBlank() && parsed.artist.isNullOrBlank())

        if (needsMmrFallback) {
            val mmrMeta = extractWithMmr(context, candidate.path, candidate.contentUri, ext)
            if (mmrMeta != null) {
                parsed = mergeMetadata(primary = parsed, fallback = mmrMeta)
            }
        }

        return parsed ?: ExtractedAudioMetadata(codec = ext.uppercase(Locale.ROOT))
    }

    fun parseFileDirect(file: File): ExtractedAudioMetadata? {
        if (!file.exists() || !file.isFile || file.length() <= 0L || !file.canRead()) return null
        val ext = file.extension.lowercase(Locale.ROOT)
        return runCatching {
            FileInputStream(file).use { fis ->
                parseChannel(fis.channel, ext)
            }
        }.getOrNull()
    }

    internal fun parseViaDirectChannel(
        context: Context,
        path: String,
        contentUri: Uri?,
        ext: String
    ): ExtractedAudioMetadata? {
        if (path.isNotBlank()) {
            val file = File(path)
            if (file.exists() && file.isFile && file.length() > 0L && file.canRead()) {
                val direct = runCatching {
                    FileInputStream(file).use { fis ->
                        parseChannel(fis.channel, ext)
                    }
                }.getOrNull()
                if (direct != null) return direct
            }
        }

        if (contentUri != null && contentUri != Uri.EMPTY) {
            return runCatching {
                context.contentResolver.openFileDescriptor(contentUri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        parseChannel(fis.channel, ext)
                    }
                }
            }.getOrNull()
        }
        return null
    }

    internal fun parseChannel(channel: FileChannel, extHint: String): ExtractedAudioMetadata? =
        parseByteSource(FileChannelByteSource(channel), extHint)

    internal fun parseByteSource(source: RandomAccessByteSource, extHint: String): ExtractedAudioMetadata? {
        val fileSize = source.size
        if (fileSize < 12L) return null

        val header = source.readBytes(0L, minOf(fileSize, 16L).toInt()) ?: return null
        return when {
            isAscii(header, 0, "fLaC") -> parseFlac(source, 4L, fileSize, id3Fallback = null)
            header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte() -> {
                parseId3PrefixedFile(source, header, fileSize)
            }
            isAscii(header, 0, "OggS") -> parseOgg(source, fileSize)
            header.size >= 8 && isAscii(header, 4, "ftyp") -> parseMp4(source, fileSize)
            (isAscii(header, 0, "RIFF") || isAscii(header, 0, "RF64")) && isAscii(header, 8, "WAVE") -> {
                parseWav(source, fileSize)
            }
            isAscii(header, 0, "FORM") && (isAscii(header, 8, "AIFF") || isAscii(header, 8, "AIFC")) -> {
                parseAiff(source, fileSize, isAscii(header, 8, "AIFC"))
            }
            isAscii(header, 0, "DSD ") -> parseDsf(source, fileSize)
            header.size >= 16 && isAscii(header, 0, "FRM8") && isAscii(header, 12, "DSD ") -> {
                parseDff(source, fileSize)
            }
            isAscii(header, 0, "wvpk") -> parseWavPack(source, fileSize)
            isAscii(header, 0, "MAC ") -> parseMonkeysAudio(source, fileSize)
            extHint == "mp3" -> parseMp3Audio(source, 0L, fileSize, id3Meta = null)
            else -> null
        }
    }

    internal fun extractEmbeddedPicture(source: RandomAccessByteSource, extHint: String): ByteArray? {
        val fileSize = source.size
        if (fileSize < 16L) return null
        val header = source.readBytes(0L, minOf(fileSize, 16L).toInt()) ?: return null
        return when {
            isAscii(header, 0, "fLaC") -> extractFlacPicture(source, 4L, fileSize)
            header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte() -> {
                extractId3v2PictureAt(source, 0L, fileSize)?.let { return it }
                val major = header[3].toInt() and 0xFF
                val flags = header[5].toInt() and 0xFF
                val tagSize = readSynchsafeInt(header, 6)
                val afterId3 = ID3_HEADER_BYTES + tagSize.toLong() +
                    if (major == 4 && (flags and 0x10) != 0) 10L else 0L
                if (afterId3 + 4L <= fileSize) {
                    val trailing = source.readBytes(afterId3, 4)
                    if (trailing != null && isAscii(trailing, 0, "fLaC")) {
                        return extractFlacPicture(source, afterId3 + 4L, fileSize)
                    }
                }
                null
            }
            isAscii(header, 0, "DSD ") -> extractDsfPicture(source, fileSize)
            isAscii(header, 0, "OggS") -> extractOggPicture(source, fileSize)
            header.size >= 8 && isAscii(header, 4, "ftyp") -> extractMp4Picture(source, fileSize)
            (isAscii(header, 0, "RIFF") || isAscii(header, 0, "RF64")) && isAscii(header, 8, "WAVE") -> {
                extractIffId3Picture(source, fileSize, bigEndian = false)
            }
            isAscii(header, 0, "FORM") && header.size >= 12 &&
                (isAscii(header, 8, "AIFF") || isAscii(header, 8, "AIFC")) -> {
                extractIffId3Picture(source, fileSize, bigEndian = true)
            }
            else -> if (extHint == "mp3") extractId3v2PictureAt(source, 0L, fileSize) else null
        }
    }

    // ═══ Fallback & Merge Helpers ═══
    internal fun extractWithMmr(
        context: Context,
        path: String,
        contentUri: Uri?,
        ext: String
    ): ExtractedAudioMetadata? {
        val mmr = MediaMetadataRetriever()
        return try {
            var opened = false
            if (path.isNotBlank()) {
                val f = File(path)
                if (f.exists() && f.isFile && f.length() > 0L && f.canRead()) {
                    runCatching {
                        mmr.setDataSource(path)
                        opened = true
                    }
                }
            }
            if (!opened && contentUri != null && contentUri != Uri.EMPTY) {
                mmr.setDataSource(context, contentUri)
                opened = true
            }
            if (!opened) return null

            val title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.takeIf { it.isNotEmpty() }
            val artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()?.takeIf { it.isNotEmpty() }
            val album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.takeIf { it.isNotEmpty() }
            val albumArtist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.trim()?.takeIf { it.isNotEmpty() }
            val genre = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.trim()?.takeIf { it.isNotEmpty() }
            val durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val trackNumber = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                ?.let { parseSlashNumber(it) } ?: 0
            val discNumber = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)
                ?.let { parseSlashNumber(it) } ?: 0
            val year = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
                ?.let { parseFourDigitYear(it) }
                ?: mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
                    ?.let { parseFourDigitYear(it) }
                ?: 0
            val bitrate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            val sampleRate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() ?: 0
            } else 0
            val bitDepth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull() ?: 0
            } else 0
            val mime = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()

            ExtractedAudioMetadata(
                title = title,
                artist = artist,
                album = album,
                albumArtist = albumArtist,
                genre = genre,
                year = year,
                trackNumber = trackNumber,
                discNumber = discNumber,
                durationMs = durationMs,
                sampleRate = sampleRate,
                bitDepth = bitDepth,
                bitrate = bitrate,
                codec = resolveCodecFromMimeOrExt(mime, ext)
            )
        } catch (ignored: Throwable) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    internal fun mergeMetadata(
        primary: ExtractedAudioMetadata?,
        fallback: ExtractedAudioMetadata?
    ): ExtractedAudioMetadata {
        if (primary == null) return fallback ?: ExtractedAudioMetadata()
        if (fallback == null) return primary
        val resolvedDuration = when {
            primary.durationMs > 0L && (!primary.durationEstimated || fallback.durationMs <= 0L) -> primary.durationMs
            fallback.durationMs > 0L -> fallback.durationMs
            else -> primary.durationMs
        }
        val resolvedDurationEstimated = if (resolvedDuration == fallback.durationMs && fallback.durationMs > 0L) {
            fallback.durationEstimated
        } else {
            primary.durationEstimated
        }
        return ExtractedAudioMetadata(
            title = primary.title ?: fallback.title,
            artist = primary.artist ?: fallback.artist,
            album = primary.album ?: fallback.album,
            albumArtist = primary.albumArtist ?: fallback.albumArtist,
            genre = primary.genre ?: fallback.genre,
            year = if (primary.year > 0) primary.year else fallback.year,
            trackNumber = if (primary.trackNumber > 0) primary.trackNumber else fallback.trackNumber,
            discNumber = if (primary.discNumber > 0) primary.discNumber else fallback.discNumber,
            durationMs = resolvedDuration,
            durationEstimated = resolvedDurationEstimated,
            sampleRate = if (primary.sampleRate > 0) primary.sampleRate else fallback.sampleRate,
            bitDepth = if (primary.bitDepth > 0) primary.bitDepth else fallback.bitDepth,
            bitrate = if (primary.bitrate > 0) primary.bitrate else fallback.bitrate,
            codec = primary.codec.ifBlank { fallback.codec },
            isFloat = primary.isFloat || fallback.isFloat
        )
    }

    // ═══ Text & Binary Helpers ═══
    internal fun scoreId3v24NextBoundary(
        nextOffset: Long,
        effectiveEnd: Long,
        readSlice: (Long, Int) -> ByteArray?
    ): Int {
        if (nextOffset == effectiveEnd) return 2
        if (nextOffset < 0L || nextOffset > effectiveEnd) return 0
        val remaining = (effectiveEnd - nextOffset).toInt()
        if (remaining < 4) {
            val rem = readSlice(nextOffset, remaining) ?: return 0
            return if (rem.all { it == 0.toByte() }) 1 else 0
        }
        val probe = readSlice(nextOffset, 4) ?: return 0
        if (probe[0] == 0.toByte()) {
            val padWindowLen = minOf(remaining, 64)
            val padSlice = readSlice(nextOffset, padWindowLen) ?: return 0
            return if (padSlice.all { it == 0.toByte() }) 1 else 0
        }
        for (b in probe) {
            val c = b.toInt() and 0xFF
            val isUpperAscii = c in 'A'.code..'Z'.code
            val isDigit = c in '0'.code..'9'.code
            if (!isUpperAscii && !isDigit) return 0
        }
        return 2
    }

    internal fun removeId3Unsynchronization(src: ByteArray): ByteArray {
        var unsyncCount = 0
        for (i in 0 until src.size - 1) {
            if (src[i] == 0xFF.toByte() && src[i + 1] == 0x00.toByte()) {
                unsyncCount++
            }
        }
        if (unsyncCount == 0) return src
        val dst = ByteArray(src.size - unsyncCount)
        var outIdx = 0
        var i = 0
        while (i < src.size) {
            dst[outIdx++] = src[i]
            if (src[i] == 0xFF.toByte() && i + 1 < src.size && src[i + 1] == 0x00.toByte()) {
                i += 2
            } else {
                i++
            }
        }
        return dst
    }

    internal fun decodeId3Text(frameBytes: ByteArray): String {
        if (frameBytes.size <= 1) return ""
        val encoding = frameBytes[0].toInt() and 0xFF
        val payloadLen = frameBytes.size - 1
        val raw = when (encoding) {
            1 -> decodeUtf16Smart(frameBytes, 1, payloadLen)
            2 -> String(frameBytes, 1, payloadLen, Charsets.UTF_16BE)
            3 -> String(frameBytes, 1, payloadLen, Charsets.UTF_8)
            else -> decodeSmartBytesMulti(frameBytes, 1, payloadLen)
        }
        val parts = raw.split('\u0000')
            .map { it.replace("\uFEFF", "").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        return parts.joinToString(", ")
    }

    internal fun decodeUtf16Smart(bytes: ByteArray, offset: Int, length: Int): String {
        if (length <= 0) return ""
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = if (length >= 2) bytes[offset + 1].toInt() and 0xFF else 0
        return when {
            length >= 2 && b0 == 0xFF && b1 == 0xFE -> {
                val evenLen = (length - 2) and 0x7FFFFFFE
                if (evenLen <= 0) "" else String(bytes, offset + 2, evenLen, Charsets.UTF_16LE)
            }
            length >= 2 && b0 == 0xFE && b1 == 0xFF -> {
                val evenLen = (length - 2) and 0x7FFFFFFE
                if (evenLen <= 0) "" else String(bytes, offset + 2, evenLen, Charsets.UTF_16BE)
            }
            else -> {
                val evenLen = length and 0x7FFFFFFE
                if (evenLen <= 0) return ""
                var evenZeros = 0
                var oddZeros = 0
                var i = 0
                while (i + 1 < evenLen) {
                    if (bytes[offset + i] == 0.toByte()) evenZeros++
                    if (bytes[offset + i + 1] == 0.toByte()) oddZeros++
                    i += 2
                }
                val charset = if (oddZeros >= evenZeros) Charsets.UTF_16LE else Charsets.UTF_16BE
                String(bytes, offset, evenLen, charset)
            }
        }
    }

    internal fun decodeSmartBytesMulti(bytes: ByteArray, offset: Int, length: Int): String {
        val end = minOf(bytes.size, offset + length)
        var start = offset
        val sb = StringBuilder()
        while (start < end) {
            var segEnd = start
            while (segEnd < end && bytes[segEnd] != 0.toByte()) segEnd++
            if (segEnd > start) {
                val seg = decodeSmartBytes(bytes, start, segEnd - start)
                if (seg.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\u0000')
                    sb.append(seg)
                }
            }
            start = segEnd + 1
        }
        return sb.toString()
    }

    internal fun decodeSmartBytes(bytes: ByteArray, offset: Int, length: Int): String {
        val end = minOf(bytes.size, offset + length)
        var actualEnd = offset
        while (actualEnd < end && bytes[actualEnd] != 0.toByte()) actualEnd++
        val sliceLen = actualEnd - offset
        if (sliceLen <= 0) return ""

        var hasHighByte = false
        for (i in offset until actualEnd) {
            if ((bytes[i].toInt() and 0x80) != 0) {
                hasHighByte = true
                break
            }
        }
        if (!hasHighByte) {
            return String(bytes, offset, sliceLen, Charsets.US_ASCII).trim()
        }

        val utf8Decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return runCatching {
            utf8Decoder.decode(ByteBuffer.wrap(bytes, offset, sliceLen)).toString().trim()
        }.getOrElse {
            String(bytes, offset, sliceLen, Charsets.ISO_8859_1).trim()
        }
    }

    internal fun cleanId3Genre(raw: String): String {
        val trimmed = raw.trim()
        val match = ID3_GENRE_NUMERIC_REGEX.matchEntire(trimmed)
        if (match != null) {
            val rest = match.groupValues[2].trim()
            if (rest.isNotEmpty()) return rest
            val idx = match.groupValues[1].toIntOrNull()
            if (idx != null) {
                return ID3V1_GENRES.getOrNull(idx) ?: trimmed
            }
        }
        trimmed.toIntOrNull()?.let { numericIdx ->
            ID3V1_GENRES.getOrNull(numericIdx)?.let { return it }
        }
        return trimmed
    }

    internal fun parseSlashNumber(raw: String): Int =
        raw.substringBefore('/').trim().toIntOrNull()?.coerceAtLeast(0) ?: 0

    internal fun parseFourDigitYear(raw: String): Int {
        val match = YEAR_REGEX.find(raw.trim()) ?: return 0
        val year = match.groupValues[1].toIntOrNull() ?: return 0
        return if (year in MIN_VALID_YEAR..MAX_VALID_YEAR) year else 0
    }

    internal fun resolveCodecFromMimeOrExt(mime: String, ext: String): String = when {
        mime.contains("flac", true) || ext == "flac" -> "FLAC"
        mime.contains("alac", true) || ext == "alac" -> "ALAC"
        mime.contains("opus", true) || ext == "opus" -> "OPUS"
        mime.contains("vorbis", true) || ext == "ogg" -> "OGG"
        mime.contains("mpeg", true) || ext == "mp3" -> "MP3"
        mime.contains("aac", true) || mime.contains("mp4", true) || ext == "m4a" || ext == "aac" -> "AAC"
        mime.contains("wav", true) || ext == "wav" -> "WAV"
        mime.contains("aiff", true) || ext == "aiff" || ext == "aif" || ext == "aifc" -> "AIFF"
        mime.contains("dsd", true) || mime.contains("dsf", true) || mime.contains("dff", true) ||
            ext == "dsf" || ext == "dff" -> "DSD"
        ext.isNotBlank() -> ext.uppercase(Locale.ROOT)
        else -> ""
    }

    internal fun isAscii(bytes: ByteArray, offset: Int, tag: String): Boolean {
        if (offset + tag.length > bytes.size) return false
        for (i in tag.indices) {
            if (bytes[offset + i] != tag[i].code.toByte()) return false
        }
        return true
    }

    internal fun indexOfBytes(source: ByteArray, target: ByteArray): Int {
        if (target.isEmpty() || source.size < target.size) return -1
        for (i in 0..(source.size - target.size)) {
            var match = true
            for (j in target.indices) {
                if (source[i + j] != target[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }

    internal fun readSynchsafeInt(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0x7F) shl 21) or
            ((b[o + 1].toInt() and 0x7F) shl 14) or
            ((b[o + 2].toInt() and 0x7F) shl 7) or
            (b[o + 3].toInt() and 0x7F)

    internal fun readBeU16(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    internal fun readBeS32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or
            ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)

    internal fun readBeU32(b: ByteArray, o: Int): Long =
        readBeS32(b, o).toLong() and 0xFFFFFFFFL

    internal fun readBeS64(b: ByteArray, o: Int): Long =
        ByteBuffer.wrap(b, o, 8).order(ByteOrder.BIG_ENDIAN).long

    internal fun readLeU16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    internal fun readLeS32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    internal fun readLeU32(b: ByteArray, o: Int): Long =
        readLeS32(b, o).toLong() and 0xFFFFFFFFL

    internal fun readLeS64(b: ByteArray, o: Int): Long =
        ByteBuffer.wrap(b, o, 8).order(ByteOrder.LITTLE_ENDIAN).long
}
