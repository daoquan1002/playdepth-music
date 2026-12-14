/**
 * EmbeddedLyricsExtractor — Bounded binary container parser for embedded track lyrics.
 *
 * @remarks
 * Reads lyrics tags via bounded `FileChannel` seeks over `ContentResolver` file descriptors so
 * embedded lyrics work reliably on Android 11+ without `MANAGE_EXTERNAL_STORAGE`. Supports FLAC/Ogg
 * Vorbis comments (`LYRICS`, `SYNCEDLYRICS`, `UNSYNCEDLYRICS`, `LRC`), ID3v2 (`SYLT`, `USLT`,
 * `TXXX`) across MP3/AIFF/WAV, and MP4/M4A (`©lyr`). Extracted text auto-detects TTML XML and
 * YAML Lyricsfile payloads before falling back to LRC or plain text.
 *
 * @see TtmlLyricsParser
 * @see YamlLyricsParser
 * @see LrcLyricsParser
 */
package com.quandot.musicplayer.core.database.lyrics

// External SDK / Jetpack / third-party libraries
import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.Charset
import java.util.Locale

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
private const val MAX_LYRICS_PAYLOAD_BYTES = 512 * 1024
private const val MAX_VORBIS_COMMENT_BYTES = 10 * 1024 * 1024
private const val MAX_OGG_SCAN_BYTES = 2 * 1024 * 1024
private const val MAX_OGG_TAG_DISCOVERY_BYTES = 256 * 1024L
private const val READ_CACHE_WINDOW_BYTES = 8 * 1024
private const val READ_CACHE_MAX_ITEM_BYTES = 4 * 1024
private const val MAX_ID3_FRAME_BYTES = 256 * 1024
private const val MAX_MP4_ATOM_BYTES = 256 * 1024
private const val MAX_CONTAINER_WALK_STEPS = 2048
private const val ID3_HEADER_BYTES = 10
private val YAML_FRONT_KEY_REGEX = Regex("""(?m)^\s*(version|lines)\s*:""")

// ═══ Embedded Extractor ═══
object EmbeddedLyricsExtractor {
    private class ChannelReadWindow(val channel: FileChannel) {
        val data = ByteArray(READ_CACHE_WINDOW_BYTES)
        var startPos = -1L
        var validLen = 0
    }

    private val channelWindowTl = ThreadLocal<ChannelReadWindow?>()

    /**
     * Extracts embedded lyrics from [song] using `ContentResolver` PFD first and direct file path
     * fallback. Safe to call on `Dispatchers.IO`.
     */
    fun extract(context: Context, song: Song): LyricDocument? {
        if (song.path.isNotBlank()) {
            val file = File(song.path)
            if (file.exists() && file.canRead()) {
                val directResult = runCatching {
                    FileInputStream(file).use { fis ->
                        extractFromChannel(fis.channel, song.duration)?.takeIf { !it.isEmpty }
                    }
                }
                if (directResult.isSuccess) {
                    return directResult.getOrNull()
                }
            }
        }

        return runCatching {
            context.contentResolver.openFileDescriptor(song.contentUri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { fis ->
                    extractFromChannel(fis.channel, song.duration)?.takeIf { !it.isEmpty }
                }
            }
        }.getOrNull()
    }

    /**
     * Auto-detects TTML XML, YAML Lyricsfile, LRC, or plain text inside an embedded text payload.
     */
    internal fun parseDetectedPayload(
        rawText: String,
        source: LyricSource,
        trackDurationMs: Long
    ): LyricDocument? {
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return null

        val lowerStart = cleaned.take(64).lowercase(Locale.ROOT)
        if (lowerStart.startsWith("<?xml") || lowerStart.startsWith("<tt")) {
            TtmlLyricsParser.parse(cleaned, source, trackDurationMs)?.let { doc ->
                if (!doc.isEmpty) return doc
            }
        }

        if (YAML_FRONT_KEY_REGEX.containsMatchIn(cleaned)) {
            YamlLyricsParser.parse(cleaned, source, trackDurationMs)?.let { doc ->
                if (!doc.isEmpty) return doc
            }
        }

        return LrcLyricsParser.parseLrcOrPlain(cleaned, source, trackDurationMs)
    }

    internal fun decodeTextBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        return when {
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
                String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> String(bytes, Charsets.UTF_8)
        }
    }

    // ═══ Container Demuxers ═══

    internal fun extractFromChannel(channel: FileChannel, trackDurationMs: Long): LyricDocument? {
        val fileSize = channel.size()
        if (fileSize < 12L) return null
        val magic = readChannelBytes(channel, 0L, 12) ?: return null

        return when {
            isAscii(magic, 0, "fLaC") -> parseFlacLyrics(channel, 4L, fileSize, trackDurationMs)
            magic[0] == 'I'.code.toByte() && magic[1] == 'D'.code.toByte() && magic[2] == '3'.code.toByte() -> {
                val id3Lyrics = parseId3v2Lyrics(channel, 0L, fileSize, trackDurationMs)
                if (id3Lyrics != null && !id3Lyrics.isEmpty) {
                    id3Lyrics
                } else {
                    val id3TagSize = readSynchsafeInt(magic, 6)
                    val afterId3 = ID3_HEADER_BYTES + id3TagSize.toLong() +
                        if ((magic[3].toInt() and 0xFF) == 4 && (magic[5].toInt() and 0x10) != 0) 10L else 0L
                    if (afterId3 + 4L <= fileSize) {
                        val trailing = readChannelBytes(channel, afterId3, 4)
                        if (trailing != null && isAscii(trailing, 0, "fLaC")) {
                            parseFlacLyrics(channel, afterId3 + 4L, fileSize, trackDurationMs)
                        } else null
                    } else null
                }
            }
            isAscii(magic, 0, "OggS") -> parseOggLyrics(channel, fileSize, trackDurationMs)
            isAscii(magic, 4, "ftyp") -> parseMp4Lyrics(channel, fileSize, trackDurationMs)
            isAscii(magic, 0, "FORM") && (isAscii(magic, 8, "AIFF") || isAscii(magic, 8, "AIFC")) -> {
                parseIffId3Lyrics(channel, fileSize, trackDurationMs, bigEndianSizes = true)
            }
            isAscii(magic, 0, "RIFF") && isAscii(magic, 8, "WAVE") -> {
                parseIffId3Lyrics(channel, fileSize, trackDurationMs, bigEndianSizes = false)
            }
            else -> null
        }
    }

    private fun parseFlacLyrics(channel: FileChannel, startOffset: Long, fileSize: Long, trackDurationMs: Long): LyricDocument? {
        var offset = startOffset
        var steps = 0
        while (offset + 4L <= fileSize && steps < MAX_CONTAINER_WALK_STEPS) {
            steps++
            val header = readChannelBytes(channel, offset, 4) ?: break
            val isLast = (header[0].toInt() and 0x80) != 0
            val blockType = header[0].toInt() and 0x7F
            val length = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
            val contentStart = offset + 4L

            if (blockType == 4 && length in 8..MAX_VORBIS_COMMENT_BYTES && contentStart + length <= fileSize) {
                val block = readChannelBytes(channel, contentStart, length) ?: return null
                return parseVorbisCommentLyrics(block, 0, trackDurationMs)
            }

            offset = contentStart + length.toLong()
            if (isLast) break
        }
        return null
    }

    private fun parseOggLyrics(channel: FileChannel, fileSize: Long, trackDurationMs: Long): LyricDocument? {
        val packet = ByteArrayOutputStream()
        var offset = 0L
        var foundTags = false
        var steps = 0
        val opusMagic = "OpusTags".toByteArray(Charsets.US_ASCII)
        val vorbisMagic = byteArrayOf(0x03, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte())

        while (offset <= fileSize - 27L && offset < MAX_OGG_SCAN_BYTES && steps < MAX_CONTAINER_WALK_STEPS) {
            if (!foundTags && offset > MAX_OGG_TAG_DISCOVERY_BYTES) break
            steps++
            val pageHeader = readChannelBytes(channel, offset, 27) ?: break
            if (!isAscii(pageHeader, 0, "OggS")) break
            val segCount = pageHeader[26].toInt() and 0xFF
            if (segCount.toLong() > fileSize - (offset + 27L)) break
            val segTable = if (segCount > 0) {
                readChannelBytes(channel, offset + 27L, segCount) ?: break
            } else {
                ByteArray(0)
            }

            val dataPos = offset + 27L + segCount
            var pageDataSize = 0
            for (s in segTable) pageDataSize += (s.toInt() and 0xFF)
            if (pageDataSize.toLong() > fileSize - dataPos) break
            if (pageDataSize == 0) {
                offset = dataPos
                continue
            }

            val pagePayload = readChannelBytes(channel, dataPos, pageDataSize) ?: return null
            var segOffset = 0
            for (i in 0 until segCount) {
                val segLen = segTable[i].toInt() and 0xFF
                if (segLen > 0) {
                    if (!foundTags) {
                        if (startsWithBytesAt(pagePayload, segOffset, segLen, opusMagic) ||
                            startsWithBytesAt(pagePayload, segOffset, segLen, vorbisMagic)
                        ) {
                            foundTags = true
                            packet.write(pagePayload, segOffset, segLen)
                        }
                    } else if (packet.size() < MAX_VORBIS_COMMENT_BYTES) {
                        val toWrite = minOf(segLen, MAX_VORBIS_COMMENT_BYTES - packet.size())
                        if (toWrite > 0) packet.write(pagePayload, segOffset, toWrite)
                    }
                    segOffset += segLen
                }
                if (foundTags && segLen < 255) {
                    val bytes = packet.toByteArray()
                    val bodyStart = if (startsWithBytes(bytes, opusMagic)) opusMagic.size else vorbisMagic.size
                    return parseVorbisCommentLyrics(bytes, bodyStart, trackDurationMs)
                }
            }
            offset = dataPos + pageDataSize
        }
        return null
    }

    private fun parseVorbisCommentLyrics(block: ByteArray, startOffset: Int, trackDurationMs: Long): LyricDocument? {
        if (startOffset + 8 > block.size) return null
        val buf = ByteBuffer.wrap(block, startOffset, block.size - startOffset).order(ByteOrder.LITTLE_ENDIAN)
        val vendorLen = buf.int
        if (vendorLen < 0 || vendorLen > buf.remaining()) return null
        buf.position(buf.position() + vendorLen)
        if (buf.remaining() < 4) return null
        val commentCount = buf.int
        if (commentCount <= 0 || commentCount > 2048) return null

        var bestDoc: LyricDocument? = null

        for (i in 0 until commentCount) {
            if (buf.remaining() < 4) break
            val len = buf.int
            if (len < 0 || len > buf.remaining()) break
            if (len == 0 || len > MAX_LYRICS_PAYLOAD_BYTES) {
                buf.position(buf.position() + len)
                continue
            }
            val bytes = ByteArray(len)
            buf.get(bytes)
            val entry = String(bytes, Charsets.UTF_8)
            val eqIdx = entry.indexOf('=')
            if (eqIdx <= 0) continue
            val key = entry.substring(0, eqIdx).trim().uppercase(Locale.ROOT)
            val value = entry.substring(eqIdx + 1)
            if (key == "LYRICS" || key == "UNSYNCEDLYRICS" || key == "SYNCEDLYRICS" || key == "LRC") {
                val parsed = parseDetectedPayload(value, LyricSource.EMBEDDED, trackDurationMs)
                if (parsed != null && !parsed.isEmpty) {
                    if (bestDoc == null || scoreDocRichness(parsed) > scoreDocRichness(bestDoc)) {
                        bestDoc = parsed
                    }
                }
            }
        }
        return bestDoc
    }

    private fun parseIffId3Lyrics(
        channel: FileChannel,
        fileSize: Long,
        trackDurationMs: Long,
        bigEndianSizes: Boolean
    ): LyricDocument? {
        var offset = 12L
        var steps = 0
        while (offset + 8L <= fileSize && steps < MAX_CONTAINER_WALK_STEPS) {
            steps++
            val hdr = readChannelBytes(channel, offset, 8) ?: break
            val id = String(hdr, 0, 4, Charsets.US_ASCII)
            val size = if (bigEndianSizes) readUInt32BE(hdr, 4) else readUInt32LE(hdr, 4)
            val dataOffset = offset + 8L
            if (id.equals("ID3 ", ignoreCase = true) && size >= ID3_HEADER_BYTES && dataOffset + size <= fileSize) {
                val parsed = parseId3v2Lyrics(channel, dataOffset, dataOffset + size, trackDurationMs)
                if (parsed != null && !parsed.isEmpty) return parsed
            }
            val paddedSize = size + (size and 1L)
            if (paddedSize < 0L || dataOffset + paddedSize <= offset) break
            offset = dataOffset + paddedSize
        }
        return null
    }

    private fun parseId3v2Lyrics(
        channel: FileChannel,
        tagStart: Long,
        fileLimit: Long,
        trackDurationMs: Long
    ): LyricDocument? {
        val header = readChannelBytes(channel, tagStart, ID3_HEADER_BYTES) ?: return null
        if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) {
            return null
        }
        val versionMajor = header[3].toInt() and 0xFF
        val flags = header[5].toInt() and 0xFF
        if (versionMajor !in 3..4) return null

        val tagSize = readSynchsafeInt(header, 6)
        if (tagSize <= 0) return null
        val tagEnd = minOf(tagStart + ID3_HEADER_BYTES + tagSize.toLong(), fileLimit)

        var pos = tagStart + ID3_HEADER_BYTES
        if ((flags and 0x40) != 0 && pos + 4L <= tagEnd) {
            val ext = readChannelBytes(channel, pos, 4) ?: return null
            val extSize = if (versionMajor == 4) readSynchsafeInt(ext, 0) else readInt32BE(ext, 0)
            if (extSize > 0) {
                pos += if (versionMajor == 4) extSize.toLong() else extSize.toLong() + 4L
            }
        }

        val tagUnsync = (flags and 0x80) != 0
        var bestDoc: LyricDocument? = null
        var steps = 0

        while (pos <= tagEnd - 10L && steps < MAX_CONTAINER_WALK_STEPS) {
            steps++
            val fh = readChannelBytes(channel, pos, 10) ?: break
            if (fh[0].toInt() == 0 && fh[1].toInt() == 0 && fh[2].toInt() == 0 && fh[3].toInt() == 0) break
            val frameId = String(fh, 0, 4, Charsets.US_ASCII)
            val bodyOffset = pos + 10L
            val frameSize = if (versionMajor == 4) {
                val hasHighBit = ((fh[4].toInt() or fh[5].toInt() or fh[6].toInt() or fh[7].toInt()) and 0x80) != 0
                val synchSize = readSynchsafeInt(fh, 4)
                val beSize = readInt32BE(fh, 4)
                when {
                    hasHighBit -> beSize
                    synchSize == beSize -> synchSize
                    else -> {
                        val synchScore = scoreId3v24NextBoundary(channel, bodyOffset + synchSize.toLong(), tagEnd)
                        val beScore = if (beSize > 0 && beSize.toLong() <= tagEnd - bodyOffset) {
                            scoreId3v24NextBoundary(channel, bodyOffset + beSize.toLong(), tagEnd)
                        } else 0
                        if (beScore > synchScore) beSize else synchSize
                    }
                }
            } else {
                readInt32BE(fh, 4)
            }
            if (frameSize <= 0 || frameSize.toLong() > tagEnd - bodyOffset) break
            val frameFlagsLo = fh[9].toInt() and 0xFF
            val frameUnsync = tagUnsync || (versionMajor == 4 && (frameFlagsLo and 0x02) != 0)
            val hasDataLengthIndicator = versionMajor == 4 && (frameFlagsLo and 0x01) != 0
            if (frameSize <= MAX_ID3_FRAME_BYTES && (frameId == "SYLT" || frameId == "USLT" || frameId == "TXXX")) {
                var raw = readChannelBytes(channel, bodyOffset, frameSize) ?: break
                if (frameUnsync) raw = removeId3Unsync(raw)
                val startIdx = if (hasDataLengthIndicator && raw.size > 4) 4 else 0

                val candidate = when (frameId) {
                    "SYLT" -> parseSyltFrame(raw, startIdx, trackDurationMs)
                    "USLT" -> parseUsltFrame(raw, startIdx)?.let { text ->
                        parseDetectedPayload(text, LyricSource.EMBEDDED, trackDurationMs)
                    }
                    "TXXX" -> {
                        val (desc, value) = parseTxxxFrame(raw, startIdx) ?: (null to null)
                        val key = desc?.trim()?.uppercase(Locale.ROOT).orEmpty()
                        if (!value.isNullOrBlank() && (key == "LYRICS" || key == "UNSYNCEDLYRICS" || key == "SYNCEDLYRICS")) {
                            parseDetectedPayload(value, LyricSource.EMBEDDED, trackDurationMs)
                        } else null
                    }
                    else -> null
                }
                if (candidate != null && !candidate.isEmpty) {
                    if (bestDoc == null || scoreDocRichness(candidate) > scoreDocRichness(bestDoc)) {
                        bestDoc = candidate
                    }
                }
            }
            pos = bodyOffset + frameSize.toLong()
        }

        return bestDoc
    }

    private fun parseUsltFrame(data: ByteArray, startIdx: Int): String? {
        if (startIdx + 5 >= data.size) return null
        val encoding = data[startIdx].toInt() and 0xFF
        val descStart = startIdx + 4
        val termPos = findId3StringTerminator(data, descStart, encoding)
        val textStart = termPos + if (encoding == 1 || encoding == 2) 2 else 1
        if (textStart >= data.size) return null
        return decodeId3String(data, textStart, data.size - textStart, encoding)
    }

    private fun parseTxxxFrame(data: ByteArray, startIdx: Int): Pair<String, String>? {
        if (startIdx + 2 >= data.size) return null
        val encoding = data[startIdx].toInt() and 0xFF
        val descStart = startIdx + 1
        val termPos = findId3StringTerminator(data, descStart, encoding)
        val desc = decodeId3String(data, descStart, termPos - descStart, encoding)
        val valStart = termPos + if (encoding == 1 || encoding == 2) 2 else 1
        if (valStart >= data.size) return null
        val value = decodeId3String(data, valStart, data.size - valStart, encoding)
        return desc to value
    }

    private fun parseSyltFrame(data: ByteArray, startIdx: Int, trackDurationMs: Long): LyricDocument? {
        if (startIdx + 7 >= data.size) return null
        val encoding = data[startIdx].toInt() and 0xFF
        val timestampFormat = data[startIdx + 4].toInt() and 0xFF
        if (timestampFormat != 2) return null
        val descStart = startIdx + 6
        val termPos = findId3StringTerminator(data, descStart, encoding)
        var cursor = termPos + if (encoding == 1 || encoding == 2) 2 else 1

        val rawLines = mutableListOf<Pair<Long, String>>()
        val termWidth = if (encoding == 1 || encoding == 2) 2 else 1
        while (cursor < data.size) {
            val end = findId3StringTerminator(data, cursor, encoding)
            val tsPos = end + termWidth
            if (tsPos + 4 > data.size) break
            val lineText = decodeId3String(data, cursor, end - cursor, encoding).trim()
            val timeMs = readUInt32BE(data, tsPos)
            if (lineText.isNotEmpty()) {
                rawLines.add(timeMs to lineText)
            }
            cursor = tsPos + 4
        }
        return LrcLyricsParser.fromTimedEntries(rawLines, LyricSource.EMBEDDED, trackDurationMs)
    }

    private fun parseMp4Lyrics(channel: FileChannel, fileSize: Long, trackDurationMs: Long): LyricDocument? {
        val text = findMp4LyricsAtom(channel, 0L, fileSize, depth = 0) ?: return null
        return parseDetectedPayload(text, LyricSource.EMBEDDED, trackDurationMs)
    }

    private fun findMp4LyricsAtom(channel: FileChannel, start: Long, end: Long, depth: Int): String? {
        if (depth > 6) return null
        var offset = start
        var steps = 0
        while (offset + 8L <= end && steps < MAX_CONTAINER_WALK_STEPS) {
            steps++
            val hdr = readChannelBytes(channel, offset, 8) ?: break
            var atomSize = readUInt32BE(hdr, 0)
            var headerLen = 8L
            if (atomSize == 1L && offset + 16L <= end) {
                val ext = readChannelBytes(channel, offset + 8L, 8) ?: break
                atomSize = ByteBuffer.wrap(ext).order(ByteOrder.BIG_ENDIAN).long
                headerLen = 16L
            } else if (atomSize == 0L) {
                atomSize = end - offset
            }
            if (atomSize < headerLen || atomSize > end - offset) break
            val atomEnd = offset + atomSize
            val contentStart = offset + headerLen

            val b0 = hdr[4].toInt() and 0xFF
            val b1 = hdr[5].toInt() and 0xFF
            val b2 = hdr[6].toInt() and 0xFF
            val b3 = hdr[7].toInt() and 0xFF

            val isLyr = (b0 == 0xA9 && b1 == 'l'.code && b2 == 'y'.code && b3 == 'r'.code)
            if (isLyr) {
                return readMp4DataAtomText(channel, contentStart, atomEnd)
            }

            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            when (type) {
                "moov", "udta", "ilst" -> {
                    findMp4LyricsAtom(channel, contentStart, atomEnd, depth + 1)?.let { return it }
                }
                "meta" -> {
                    val childStart = contentStart + 4L
                    if (childStart < atomEnd) {
                        findMp4LyricsAtom(channel, childStart, atomEnd, depth + 1)?.let { return it }
                    }
                }
            }
            offset = atomEnd
        }
        return null
    }

    private fun readMp4DataAtomText(channel: FileChannel, start: Long, end: Long): String? {
        var offset = start
        var steps = 0
        while (offset + 8L <= end && steps < MAX_CONTAINER_WALK_STEPS) {
            steps++
            val hdr = readChannelBytes(channel, offset, 8) ?: break
            val size = readUInt32BE(hdr, 0)
            if (size < 8L || offset + size > end) break
            if (isAscii(hdr, 4, "data") && size >= 16L) {
                val metaHdr = readChannelBytes(channel, offset + 8L, 8) ?: return null
                val typeIndicator = readInt32BE(metaHdr, 0) and 0x00FFFFFF
                val textLen = (size - 16L).toInt()
                if (textLen in 1..MAX_MP4_ATOM_BYTES) {
                    val bytes = readChannelBytes(channel, offset + 16L, textLen) ?: return null
                    return if (typeIndicator == 2) {
                        String(bytes, Charsets.UTF_16BE).trimEnd('\u0000')
                    } else {
                        decodeTextBytes(bytes)
                    }
                }
            }
            offset += size
        }
        return null
    }

    // ═══ Low-Level Binary Helpers ═══

    private fun scoreDocRichness(doc: LyricDocument): Int = when {
        doc.isWordSynced -> 3
        doc.isSynced -> 2
        else -> 1
    }

    private fun findId3StringTerminator(data: ByteArray, start: Int, encoding: Int): Int {
        if (encoding == 1 || encoding == 2) {
            var i = start
            while (i + 1 < data.size) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) return i
                i += 2
            }
            return data.size
        }
        var i = start
        while (i < data.size) {
            if (data[i].toInt() == 0) return i
            i++
        }
        return data.size
    }

    private fun decodeId3String(data: ByteArray, offset: Int, length: Int, encoding: Int): String {
        if (offset < 0 || length <= 0 || offset + length > data.size) return ""
        return when (encoding) {
            0 -> String(data, offset, length, Charset.forName("ISO-8859-1"))
            1 -> {
                if (length >= 2 && data[offset] == 0xFF.toByte() && data[offset + 1] == 0xFE.toByte()) {
                    String(data, offset + 2, length - 2, Charsets.UTF_16LE)
                } else if (length >= 2 && data[offset] == 0xFE.toByte() && data[offset + 1] == 0xFF.toByte()) {
                    String(data, offset + 2, length - 2, Charsets.UTF_16BE)
                } else {
                    String(data, offset, length, Charsets.UTF_16)
                }
            }
            2 -> String(data, offset, length, Charsets.UTF_16BE)
            3 -> String(data, offset, length, Charsets.UTF_8)
            else -> String(data, offset, length, Charsets.UTF_8)
        }.trimEnd('\u0000')
    }

    private fun removeId3Unsync(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size)
        var i = 0
        while (i < data.size) {
            out.write(data[i].toInt() and 0xFF)
            if (data[i] == 0xFF.toByte() && i + 1 < data.size && data[i + 1].toInt() == 0) {
                i += 2
            } else {
                i++
            }
        }
        return out.toByteArray()
    }

    private fun readChannelBytes(channel: FileChannel, position: Long, length: Int): ByteArray? {
        if (position < 0L || length <= 0) return null
        if (length <= READ_CACHE_MAX_ITEM_BYTES) {
            var window = channelWindowTl.get()
            if (window == null || window.channel !== channel) {
                window = ChannelReadWindow(channel)
                channelWindowTl.set(window)
            }
            val endPos = position + length
            if (window.startPos >= 0L && position >= window.startPos && endPos <= window.startPos + window.validLen) {
                val rel = (position - window.startPos).toInt()
                return window.data.copyOfRange(rel, rel + length)
            }
            // Refill 8 KB window starting at position to coalesce sequential header pread64 calls
            val buf = ByteBuffer.wrap(window.data)
            var filled = 0
            while (filled < READ_CACHE_WINDOW_BYTES) {
                val read = channel.read(buf, position + filled)
                if (read <= 0) break
                filled += read
            }
            window.startPos = position
            window.validLen = filled
            if (filled >= length) {
                return window.data.copyOfRange(0, length)
            }
            return null
        }

        val buf = ByteBuffer.allocate(length)
        var total = 0
        while (total < length) {
            val read = channel.read(buf, position + total)
            if (read <= 0) break
            total += read
        }
        return if (total == length) buf.array() else null
    }

    private fun isAscii(bytes: ByteArray, offset: Int, expected: String): Boolean {
        if (offset + expected.length > bytes.size) return false
        for (i in expected.indices) {
            if (bytes[offset + i].toInt() != expected[i].code) return false
        }
        return true
    }

    private fun startsWithBytes(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) {
            if (bytes[i] != prefix[i]) return false
        }
        return true
    }

    private fun startsWithBytesAt(bytes: ByteArray, offset: Int, length: Int, prefix: ByteArray): Boolean {
        if (length < prefix.size || offset < 0 || offset > bytes.size - prefix.size) return false
        for (i in prefix.indices) {
            if (bytes[offset + i] != prefix[i]) return false
        }
        return true
    }

    private fun scoreId3v24NextBoundary(channel: FileChannel, nextOffset: Long, tagEnd: Long): Int {
        if (nextOffset == tagEnd) return 2
        if (nextOffset > tagEnd || nextOffset > tagEnd - 4L) return 0
        val peek = readChannelBytes(channel, nextOffset, 4) ?: return 0
        val isPadding = peek[0].toInt() == 0 && peek[1].toInt() == 0 && peek[2].toInt() == 0 && peek[3].toInt() == 0
        if (isPadding) return 1
        val looksLikeFrameId = peek.all { b ->
            val c = b.toInt() and 0xFF
            c in 'A'.code..'Z'.code || c in '0'.code..'9'.code
        }
        return if (looksLikeFrameId) 3 else 0
    }

    private fun readSynchsafeInt(b: ByteArray, offset: Int): Int {
        return ((b[offset].toInt() and 0x7F) shl 21) or
            ((b[offset + 1].toInt() and 0x7F) shl 14) or
            ((b[offset + 2].toInt() and 0x7F) shl 7) or
            (b[offset + 3].toInt() and 0x7F)
    }

    private fun readInt32BE(b: ByteArray, offset: Int): Int {
        return ((b[offset].toInt() and 0xFF) shl 24) or
            ((b[offset + 1].toInt() and 0xFF) shl 16) or
            ((b[offset + 2].toInt() and 0xFF) shl 8) or
            (b[offset + 3].toInt() and 0xFF)
    }

    private fun readUInt32BE(b: ByteArray, offset: Int): Long =
        readInt32BE(b, offset).toLong() and 0xFFFFFFFFL

    private fun readUInt32LE(b: ByteArray, offset: Int): Long {
        return (b[offset].toLong() and 0xFFL) or
            ((b[offset + 1].toLong() and 0xFFL) shl 8) or
            ((b[offset + 2].toLong() and 0xFFL) shl 16) or
            ((b[offset + 3].toLong() and 0xFFL) shl 24)
    }
}
