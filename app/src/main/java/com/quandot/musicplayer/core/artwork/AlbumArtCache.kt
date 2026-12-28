/** AlbumArtCache — Embedded artwork extractor and folder-cover resolver. */
package com.quandot.musicplayer.core.artwork

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Base64
import java.util.Locale

import com.quandot.musicplayer.core.common.PDLog

// ═══ Constants ═══
private const val STREAM_BUFFER_BYTES = 64 * 1024
private const val MAX_FLAC_PICTURE_BYTES = 30 * 1024 * 1024
private const val MAX_ID3_TAG_BYTES = 25 * 1024 * 1024
private const val MAX_OGG_PACKET_BYTES = 10 * 1024 * 1024
private const val MAX_OGG_NON_TAG_PACKET_BYTES = 64 * 1024
private const val MAX_OGG_UNTAGGED_SCAN_BYTES = 256 * 1024
private const val MAX_OGG_UNTAGGED_PAGES = 32
private const val MAX_OGG_UNTAGGED_PACKETS = 8
private const val MAX_MP4_PICTURE_BYTES = 25 * 1024 * 1024
private const val MAX_TEMP_SPOOL_BYTES = 64L * 1024L * 1024L
private const val MAX_CONTAINER_WALK_STEPS = 4096
private const val DSF_HEADER_BYTES = 28
private const val DFF_FORM_HEADER_BYTES = 16
private const val DFF_CHUNK_HEADER_BYTES = 12
private const val FLAC_BLOCK_PICTURE = 6
private const val PICTURE_TYPE_FRONT_COVER = 3
private const val IMAGE_MAGIC_FALLBACK_WINDOW = 256
private const val TEMP_SPOOL_BUFFER_BYTES = 16 * 1024

private val OPUS_TAGS_MAGIC = "OpusTags".toByteArray(Charsets.US_ASCII)
private val VORBIS_TAGS_MAGIC = byteArrayOf(
    0x03, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(),
    'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(),
)
private val PIC_TAG_PREFIX = "METADATA_BLOCK_PICTURE=".toByteArray(Charsets.US_ASCII)
private val COVER_ART_TAG_PREFIX = "COVERART=".toByteArray(Charsets.US_ASCII)

private val STANDARD_COVER_NAMES = listOf(
    "cover.jpg", "folder.jpg", "front.jpg", "album.jpg",
    "cover.png", "folder.png", "front.png", "album.png",
    "cover.jpeg", "folder.jpeg", "front.jpeg", "album.jpeg",
    "cover.webp", "folder.webp", "front.webp", "album.webp",
    "art.jpg", "art.png", "art.jpeg",
)

private val STANDARD_COVER_PRIORITY: Map<String, Int> =
    STANDARD_COVER_NAMES.withIndex().associate { (idx, name) -> name to idx }

private val SIZE_UNITS = arrayOf("B", "KB", "MB", "GB")

// ═══ Album Art Cache ═══

class AlbumArtCache(context: Context) {
    private val appContext: Context = context.applicationContext

    /** Distinguishes confirmed absence of embedded artwork from transient SAF/IO failures. */
    sealed interface EmbeddedArtResult {
        data class Found(val bytes: ByteArray) : EmbeddedArtResult {
            override fun equals(other: Any?): Boolean =
                this === other || (other is Found && bytes.contentEquals(other.bytes))

            override fun hashCode(): Int = bytes.contentHashCode()
        }

        data object NoArt : EmbeddedArtResult
        data object TransientError : EmbeddedArtResult
    }

    private data class MmrExtractResult(val opened: Boolean, val bytes: ByteArray?)

    private sealed interface StreamArtResult {
        class Found(val bytes: ByteArray) : StreamArtResult
        data object ConfirmedNoArt : StreamArtResult
        data object FallbackToMmr : StreamArtResult
        data object TransientError : StreamArtResult
    }

    private enum class SeekableContainerType {
        MP4,
        AIFF,
        WAV,
        DSF,
        DFF,
    }

    // ═══ Public API ═══

    fun extractEmbeddedBytes(contentUri: Uri?, songPath: String?): ByteArray? =
        (extractEmbeddedArtResult(contentUri, songPath) as? EmbeddedArtResult.Found)?.bytes

    fun extractEmbeddedArtResult(contentUri: Uri?, songPath: String?): EmbeddedArtResult {
        val extLower = songPath?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()
        if (extLower == "dsf" || extLower == "dff") {
            val type = if (extLower == "dsf") SeekableContainerType.DSF else SeekableContainerType.DFF
            return when (val res = extractPictureFromSeekableContainer(contentUri, songPath, type)) {
                is StreamArtResult.Found -> EmbeddedArtResult.Found(res.bytes)
                StreamArtResult.TransientError -> EmbeddedArtResult.TransientError
                StreamArtResult.ConfirmedNoArt,
                StreamArtResult.FallbackToMmr -> EmbeddedArtResult.NoArt
            }
        }

        var hadTransientError = false
        when (val streamRes = extractPictureFromStreamResult(contentUri, songPath)) {
            is StreamArtResult.Found -> return EmbeddedArtResult.Found(streamRes.bytes)
            StreamArtResult.ConfirmedNoArt -> return EmbeddedArtResult.NoArt
            StreamArtResult.TransientError -> hadTransientError = true
            StreamArtResult.FallbackToMmr -> Unit
        }

        extractWithMmrFallback(contentUri, songPath)?.let { mmrRes ->
            return mmrRes
        }

        return if (hadTransientError) EmbeddedArtResult.TransientError else EmbeddedArtResult.NoArt
    }

    fun isGenericFolderOrAlbumName(name: String?): Boolean = isGenericAlbumOrFolderName(name)

    fun findFolderCoverFile(songPath: String?): File? = findFolderCoverFileStatic(songPath)

    fun findSafFolderCoverUri(songContentUri: Uri?): Uri? {
        if (songContentUri == null || !songContentUri.toString().contains("/tree/")) return null
        return runCatching {
            val authority = songContentUri.authority ?: return null
            val treeDocId = DocumentsContract.getTreeDocumentId(songContentUri) ?: return null
            val docId = DocumentsContract.getDocumentId(songContentUri) ?: return null
            val treeUri = DocumentsContract.buildTreeDocumentUri(authority, treeDocId)
            val parentDocId = when {
                docId.contains('/') -> docId.substringBeforeLast('/')
                docId.contains(':') -> docId.substringBefore(':') + ":"
                else -> treeDocId
            }
            val parentFolderName = parentDocId.substringAfterLast('/').substringAfterLast(':')
            if (parentFolderName.isBlank() || isGenericAlbumOrFolderName(parentFolderName)) return null

            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            var bestDocId: String? = null
            var bestPriority = Int.MAX_VALUE
            appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                if (idCol < 0 || nameCol < 0) return@use
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameCol) ?: continue
                    val priority = STANDARD_COVER_PRIORITY[name.lowercase(Locale.ROOT)] ?: continue
                    if (priority >= bestPriority) continue
                    val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol) else 1L
                    if (size <= 0L) continue
                    val id = cursor.getString(idCol) ?: continue
                    bestPriority = priority
                    bestDocId = id
                    if (bestPriority == 0) break
                }
            }
            bestDocId?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it) }
        }.getOrNull()
    }

    fun formatCacheSize(bytes: Long): String = formatCacheSizeStatic(bytes)

    fun clearCache() {
        try {
            AlbumArtManager.getInstance(appContext).clearAll()
        } catch (e: Exception) {
            PDLog.e(PDLog.ART_CACHE, "ART_CACHE_CLEAR_ERR", "err=${e.message}", e)
        }
    }

    // ═══ Stream & Container Dispatch ═══

    private fun extractPictureFromStreamResult(contentUri: Uri?, songPath: String?): StreamArtResult {
        var seekableType: SeekableContainerType? = null
        try {
            val stream = openSourceInputStream(contentUri, songPath) ?: return StreamArtResult.FallbackToMmr
            stream.use { raw ->
                val buffered = raw.buffered(STREAM_BUFFER_BYTES)
                buffered.mark(20)
                val header = ByteArray(16)
                val read = readFully(buffered, header)
                buffered.reset()
                if (read < 4) return StreamArtResult.FallbackToMmr

                when {
                    isAsciiTag(header, 0, "fLaC") -> {
                        val parsed = parseFlacPictureResult(buffered)
                        return when {
                            parsed.bytes != null -> StreamArtResult.Found(parsed.bytes)
                            parsed.cleanEnd -> StreamArtResult.ConfirmedNoArt
                            else -> StreamArtResult.FallbackToMmr
                        }
                    }
                    isId3Header(header) -> {
                        val id3Res = parseId3v2PictureResult(buffered)
                        if (id3Res.bytes != null) return StreamArtResult.Found(id3Res.bytes)
                        if (id3Res.cleanEnd) {
                            buffered.mark(8)
                            val trailing = ByteArray(4)
                            val trailingRead = readFully(buffered, trailing)
                            buffered.reset()
                            if (trailingRead == 4 && isAsciiTag(trailing, 0, "fLaC")) {
                                val flacRes = parseFlacPictureResult(buffered)
                                return when {
                                    flacRes.bytes != null -> StreamArtResult.Found(flacRes.bytes)
                                    flacRes.cleanEnd -> StreamArtResult.ConfirmedNoArt
                                    else -> StreamArtResult.FallbackToMmr
                                }
                            }
                            return StreamArtResult.ConfirmedNoArt
                        }
                        return StreamArtResult.FallbackToMmr
                    }
                    isAsciiTag(header, 0, "OggS") -> {
                        val oggRes = parseOggPictureResult(buffered)
                        return when {
                            oggRes.bytes != null -> StreamArtResult.Found(oggRes.bytes)
                            oggRes.cleanEnd -> StreamArtResult.ConfirmedNoArt
                            else -> StreamArtResult.FallbackToMmr
                        }
                    }
                    isAsciiTag(header, 0, "DSD ") -> seekableType = SeekableContainerType.DSF
                    read >= 16 && isAsciiTag(header, 0, "FRM8") && isAsciiTag(header, 12, "DSD ") -> {
                        seekableType = SeekableContainerType.DFF
                    }
                    read >= 8 && isAsciiTag(header, 4, "ftyp") -> seekableType = SeekableContainerType.MP4
                    read >= 12 && isAsciiTag(header, 0, "FORM") &&
                        (isAsciiTag(header, 8, "AIFF") || isAsciiTag(header, 8, "AIFC")) -> {
                        seekableType = SeekableContainerType.AIFF
                    }
                    read >= 12 && isAsciiTag(header, 0, "RIFF") && isAsciiTag(header, 8, "WAVE") -> {
                        seekableType = SeekableContainerType.WAV
                    }
                }
            }
        } catch (t: Throwable) {
            if (isTransientProviderError(t)) return StreamArtResult.TransientError
        }

        val resolvedType = seekableType ?: return StreamArtResult.FallbackToMmr
        return extractPictureFromSeekableContainer(contentUri, songPath, resolvedType)
    }

    private fun openSourceInputStream(contentUri: Uri?, songPath: String?): InputStream? {
        val localFile = songPath?.takeIf { it.isNotBlank() }?.let(::File)
        if (localFile != null && localFile.exists() && localFile.canRead()) {
            runCatching { FileInputStream(localFile) }.getOrNull()?.let { return it }
        }
        return contentUri?.let { appContext.contentResolver.openInputStream(it) }
    }

    private fun extractPictureFromSeekableContainer(
        contentUri: Uri?,
        songPath: String?,
        type: SeekableContainerType,
    ): StreamArtResult {
        var hadTransientError = false
        val localFile = songPath?.takeIf { it.isNotBlank() }?.let(::File)
        if (localFile != null && localFile.exists() && localFile.canRead()) {
            try {
                FileInputStream(localFile).use { fis ->
                    val channel = fis.channel
                    val size = channel.size()
                    if (size > 0L) {
                        val parsed = parseSeekableContainer(channel, size, type)
                        return if (parsed != null) StreamArtResult.Found(parsed) else StreamArtResult.ConfirmedNoArt
                    }
                }
            } catch (t: Throwable) {
                if (isTransientProviderError(t)) hadTransientError = true
            }
        }

        if (contentUri != null) {
            var needsNonSeekableSpool = false
            try {
                val pfd = appContext.contentResolver.openFileDescriptor(contentUri, "r")
                if (pfd != null) {
                    ParcelFileDescriptor.AutoCloseInputStream(pfd).use { fis ->
                        val channel = fis.channel
                        val size = runCatching { channel.size() }.getOrDefault(-1L)
                        if (size > 0L) {
                            val parsed = parseSeekableContainer(channel, size, type)
                            return if (parsed != null) StreamArtResult.Found(parsed) else StreamArtResult.ConfirmedNoArt
                        }
                        needsNonSeekableSpool = true
                    }
                } else {
                    needsNonSeekableSpool = true
                }
            } catch (t: Throwable) {
                if (t is UnsupportedOperationException) {
                    needsNonSeekableSpool = true
                } else if (isTransientProviderError(t)) {
                    hadTransientError = true
                }
            }

            val allowSpool = type != SeekableContainerType.DSF && type != SeekableContainerType.DFF
            if (needsNonSeekableSpool && allowSpool) {
                return extractSeekableFromBoundedSpool(contentUri, type)
            }
        }

        return if (hadTransientError) StreamArtResult.TransientError else StreamArtResult.ConfirmedNoArt
    }

    private fun extractSeekableFromBoundedSpool(
        contentUri: Uri,
        type: SeekableContainerType,
    ): StreamArtResult {
        val tempFile = runCatching {
            File.createTempFile("ext_cover_probe_", ".tmp", appContext.cacheDir)
        }.getOrNull() ?: return StreamArtResult.FallbackToMmr

        return try {
            val input = appContext.contentResolver.openInputStream(contentUri)
                ?: return StreamArtResult.TransientError
            var exceededCap = false
            input.use { src ->
                tempFile.outputStream().use { out ->
                    val buf = ByteArray(TEMP_SPOOL_BUFFER_BYTES)
                    var total = 0L
                    while (true) {
                        val n = src.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_TEMP_SPOOL_BYTES) {
                            exceededCap = true
                            break
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (exceededCap || !tempFile.exists() || tempFile.length() <= 0L) {
                return StreamArtResult.FallbackToMmr
            }
            FileInputStream(tempFile).use { fis ->
                val channel = fis.channel
                val parsed = parseSeekableContainer(channel, channel.size(), type)
                if (parsed != null) StreamArtResult.Found(parsed) else StreamArtResult.ConfirmedNoArt
            }
        } catch (t: Throwable) {
            if (isTransientProviderError(t)) StreamArtResult.TransientError else StreamArtResult.FallbackToMmr
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private fun parseSeekableContainer(
        channel: FileChannel,
        fileSize: Long,
        type: SeekableContainerType,
    ): ByteArray? = when (type) {
        SeekableContainerType.MP4 -> parseMp4CoverPicture(channel, fileSize)
        SeekableContainerType.AIFF -> parseIffId3Picture(channel, fileSize, bigEndian = true)
        SeekableContainerType.WAV -> parseIffId3Picture(channel, fileSize, bigEndian = false)
        SeekableContainerType.DSF -> parseDsfId3Picture(channel, fileSize)
        SeekableContainerType.DFF -> parseDffId3Picture(channel, fileSize)
    }

    // ═══ MediaMetadataRetriever Fallback ═══

    private fun extractWithMmrFallback(contentUri: Uri?, songPath: String?): EmbeddedArtResult? {
        if (!songPath.isNullOrBlank()) {
            val file = File(songPath)
            if (file.exists() && file.canRead()) {
                val res = extractWithMmr { it.setDataSource(songPath) }
                if (res.bytes != null) return EmbeddedArtResult.Found(res.bytes)
                if (res.opened) return EmbeddedArtResult.NoArt
            }
        }

        if (contentUri == null) return null

        val uriRes = extractWithMmr { it.setDataSource(appContext, contentUri) }
        if (uriRes.bytes != null) return EmbeddedArtResult.Found(uriRes.bytes)
        if (uriRes.opened) return EmbeddedArtResult.NoArt

        var hadTransient = false
        var afdOpened = false
        try {
            appContext.contentResolver.openAssetFileDescriptor(contentUri, "r")?.use { afd ->
                val afdRes = extractWithMmr { mmr ->
                    if (afd.declaredLength == AssetFileDescriptor.UNKNOWN_LENGTH && afd.startOffset == 0L) {
                        mmr.setDataSource(afd.fileDescriptor)
                    } else {
                        mmr.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                    }
                }
                if (afdRes.bytes != null) return EmbeddedArtResult.Found(afdRes.bytes)
                afdOpened = afdRes.opened
            }
        } catch (t: Throwable) {
            if (isTransientProviderError(t)) hadTransient = true
        }

        if (!afdOpened) {
            try {
                appContext.contentResolver.openFileDescriptor(contentUri, "r")?.use { pfd ->
                    extractWithMmr { it.setDataSource(pfd.fileDescriptor) }.bytes?.let {
                        return EmbeddedArtResult.Found(it)
                    }
                }
            } catch (t: Throwable) {
                if (isTransientProviderError(t)) hadTransient = true
            }
        }

        return if (hadTransient) EmbeddedArtResult.TransientError else null
    }

    private inline fun extractWithMmr(configure: (MediaMetadataRetriever) -> Unit): MmrExtractResult {
        val mmr = MediaMetadataRetriever()
        return try {
            configure(mmr)
            MmrExtractResult(opened = true, bytes = mmr.embeddedPicture?.takeIf { it.isNotEmpty() })
        } catch (ignored: Throwable) {
            MmrExtractResult(opened = false, bytes = null)
        } finally {
            try {
                mmr.release()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun isTransientProviderError(error: Throwable): Boolean =
        error is IOException ||
            error is SecurityException ||
            error is IllegalStateException ||
            error is DeadObjectException
}

// ═══ Pure Static Helpers & Binary Container Parsers ═══

internal data class ContainerParseOutcome(
    val bytes: ByteArray?,
    val cleanEnd: Boolean,
)

internal data class Mp4Box(
    val contentStart: Long,
    val end: Long,
)

internal fun findFolderCoverFileStatic(songPath: String?): File? {
    if (songPath.isNullOrBlank()) return null
    return try {
        val parentDir = File(songPath).parentFile ?: return null
        if (!parentDir.exists() || !parentDir.isDirectory) return null
        if (isGenericAlbumOrFolderName(parentDir.name) ||
            parentDir.parentFile?.name.equals("storage", ignoreCase = true)
        ) {
            return null
        }

        val entries = parentDir.list() ?: return null
        var bestName: String? = null
        var bestPriority = Int.MAX_VALUE
        for (entry in entries) {
            val priority = STANDARD_COVER_PRIORITY[entry.lowercase(Locale.ROOT)] ?: continue
            if (priority < bestPriority) {
                bestPriority = priority
                bestName = entry
                if (bestPriority == 0) break
            }
        }
        val chosen = bestName?.let { File(parentDir, it) } ?: return null
        if (chosen.isFile && chosen.length() > 0L && chosen.canRead()) chosen else null
    } catch (e: Exception) {
        PDLog.d(PDLog.ART_CACHE, "FOLDER_COVER_SCAN_ERR") { "err=${e.message}" }
        null
    }
}

internal fun formatCacheSizeStatic(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    var value = bytes.toDouble()
    var unitIdx = 0
    while (value >= 1024.0 && unitIdx < SIZE_UNITS.lastIndex) {
        value /= 1024.0
        unitIdx++
    }
    return String.format(Locale.US, "%.1f %s", value, SIZE_UNITS[unitIdx])
}

internal fun parseFlacPicture(input: InputStream): ByteArray? = parseFlacPictureResult(input).bytes

internal fun parseFlacPictureResult(input: InputStream): ContainerParseOutcome {
    val magic = ByteArray(4)
    if (readFully(input, magic) != 4 || !isAsciiTag(magic, 0, "fLaC")) {
        return ContainerParseOutcome(bytes = null, cleanEnd = false)
    }

    val header = ByteArray(4)
    var fallbackPicture: ByteArray? = null
    var steps = 0
    while (steps < MAX_CONTAINER_WALK_STEPS) {
        steps++
        if (readFully(input, header) != 4) {
            return ContainerParseOutcome(bytes = fallbackPicture, cleanEnd = false)
        }
        val isLast = (header[0].toInt() and 0x80) != 0
        val blockType = header[0].toInt() and 0x7F
        val length = ((header[1].toInt() and 0xFF) shl 16) or
            ((header[2].toInt() and 0xFF) shl 8) or
            (header[3].toInt() and 0xFF)

        if (blockType == FLAC_BLOCK_PICTURE && length in 32..MAX_FLAC_PICTURE_BYTES) {
            val blockData = ByteArray(length)
            if (readFully(input, blockData) != length) {
                return ContainerParseOutcome(bytes = fallbackPicture, cleanEnd = false)
            }
            val parsed = parseFlacPictureBlock(blockData)
            if (parsed != null) {
                if (parsed.second == PICTURE_TYPE_FRONT_COVER) {
                    return ContainerParseOutcome(bytes = parsed.first, cleanEnd = true)
                }
                if (fallbackPicture == null) fallbackPicture = parsed.first
            }
        } else {
            if (!skipFullyExact(input, length.toLong())) {
                return ContainerParseOutcome(bytes = fallbackPicture, cleanEnd = false)
            }
        }

        if (isLast) return ContainerParseOutcome(bytes = fallbackPicture, cleanEnd = true)
    }
    return ContainerParseOutcome(bytes = fallbackPicture, cleanEnd = false)
}

internal fun parseFlacPictureBlock(block: ByteArray): Pair<ByteArray, Int>? {
    val len = block.size
    if (len < 32) return null

    val pictureType = readBigEndianInt(block, 0)
    var offset = 4
    val mimeLen = readBigEndianInt(block, offset)
    offset += 4
    if (mimeLen < 0 || mimeLen > len - offset - 24) return null
    offset += mimeLen

    val descLen = readBigEndianInt(block, offset)
    offset += 4
    if (descLen < 0 || descLen > len - offset - 20) return null
    offset += descLen

    offset += 16
    val dataLen = readBigEndianInt(block, offset)
    offset += 4
    if (dataLen <= 0 || dataLen > len - offset) return null

    val payload = block.copyOfRange(offset, offset + dataLen)
    return if (hasSupportedImageMagic(payload)) payload to pictureType else null
}

internal fun parseId3v2Picture(input: InputStream): ByteArray? = parseId3v2PictureResult(input).bytes

internal fun parseId3v2PictureResult(input: InputStream): ContainerParseOutcome {
    val header = ByteArray(10)
    if (readFully(input, header) != 10 || !isId3Header(header)) {
        return ContainerParseOutcome(bytes = null, cleanEnd = false)
    }
    val major = header[3].toInt() and 0xFF
    val flags = header[5].toInt() and 0xFF
    val tagSize = readSynchsafeInt(header, 6)
    if (major !in 2..4 || tagSize <= 0 || tagSize > MAX_ID3_TAG_BYTES) {
        return ContainerParseOutcome(bytes = null, cleanEnd = false)
    }

    val rawBuf = ByteArray(tagSize)
    val bytesRead = readFully(input, rawBuf)
    if (bytesRead <= 0) return ContainerParseOutcome(bytes = null, cleanEnd = false)
    val rawTagData = if (bytesRead == tagSize) rawBuf else rawBuf.copyOf(bytesRead)

    if (major == 4 && bytesRead == tagSize && (flags and 0x10) != 0) {
        skipFullyExact(input, 10L)
    }

    val tagUnsync = (flags and 0x80) != 0
    val tagData = if (tagUnsync && major < 4) removeUnsynchronization(rawTagData) else rawTagData
    val effectiveSize = tagData.size
    var offset = skipId3ExtendedHeader(tagData, major, flags, effectiveSize)
    val frameHeaderLen = if (major == 2) 6 else 10
    var fallbackPicture: ByteArray? = null

    while (offset <= effectiveSize - frameHeaderLen) {
        if (tagData[offset] == 0.toByte()) break

        val frameId: String
        val frameSize: Int
        val frameFlagsLow: Int
        if (major == 2) {
            frameId = String(tagData, offset, 3, Charsets.ISO_8859_1)
            frameSize = ((tagData[offset + 3].toInt() and 0xFF) shl 16) or
                ((tagData[offset + 4].toInt() and 0xFF) shl 8) or
                (tagData[offset + 5].toInt() and 0xFF)
            frameFlagsLow = 0
        } else {
            frameId = String(tagData, offset, 4, Charsets.ISO_8859_1)
            frameSize = if (major == 4) {
                resolveId3v24FrameSize(tagData, offset, effectiveSize)
            } else {
                readBigEndianInt(tagData, offset + 4)
            }
            frameFlagsLow = tagData[offset + 9].toInt() and 0xFF
        }

        offset += frameHeaderLen
        if (frameSize <= 0 || offset >= effectiveSize) break

        val isPictureFrame = (major == 2 && frameId == "PIC") || (major >= 3 && frameId == "APIC")
        val remaining = effectiveSize - offset
        val frameTruncated = frameSize > remaining
        if (frameTruncated && !isPictureFrame) break

        val frameEnd = if (frameTruncated) effectiveSize else offset + frameSize
        if (isPictureFrame) {
            val parsed = parseId3PictureFrame(tagData, offset, frameEnd, major, tagUnsync, frameFlagsLow)
            if (parsed != null) {
                if (parsed.second == PICTURE_TYPE_FRONT_COVER) {
                    return ContainerParseOutcome(bytes = parsed.first, cleanEnd = true)
                }
                if (fallbackPicture == null) fallbackPicture = parsed.first
            }
        }
        if (frameTruncated) break
        offset = frameEnd
    }

    return ContainerParseOutcome(bytes = fallbackPicture, cleanEnd = bytesRead == tagSize)
}

private fun skipId3ExtendedHeader(tagData: ByteArray, major: Int, flags: Int, effectiveSize: Int): Int {
    if (major < 3 || (flags and 0x40) == 0 || effectiveSize < 4) return 0
    return if (major == 3) {
        val extSize = readBigEndianInt(tagData, 0)
        if (extSize >= 0 && extSize <= effectiveSize - 4) 4 + extSize else 0
    } else {
        val extSize = readSynchsafeInt(tagData, 0)
        if (extSize in 6..effectiveSize) extSize else 0
    }
}

private fun resolveId3v24FrameSize(tagData: ByteArray, headerOffset: Int, effectiveSize: Int): Int {
    val b4 = tagData[headerOffset + 4].toInt() and 0xFF
    val b5 = tagData[headerOffset + 5].toInt() and 0xFF
    val b6 = tagData[headerOffset + 6].toInt() and 0xFF
    val b7 = tagData[headerOffset + 7].toInt() and 0xFF
    val bigEndian = readBigEndianInt(tagData, headerOffset + 4)
    if (((b4 or b5 or b6 or b7) and 0x80) != 0) return bigEndian
    val synchsafe = readSynchsafeInt(tagData, headerOffset + 4)
    if (synchsafe == bigEndian) return synchsafe

    val bodyStart = headerOffset + 10
    val synchValid = isValidNextId3v2FrameBoundary(tagData, bodyStart, synchsafe, effectiveSize)
    val beValid = isValidNextId3v2FrameBoundary(tagData, bodyStart, bigEndian, effectiveSize)
    return if (!synchValid && beValid) bigEndian else synchsafe
}

private fun isValidNextId3v2FrameBoundary(
    tagData: ByteArray,
    bodyStart: Int,
    frameSize: Int,
    effectiveSize: Int,
): Boolean {
    if (frameSize <= 0 || frameSize > effectiveSize - bodyStart) return false
    val nextOffset = bodyStart + frameSize
    if (nextOffset == effectiveSize) return true
    if (tagData[nextOffset] == 0.toByte()) return true
    if (nextOffset > effectiveSize - 4) return false
    for (i in 0 until 4) {
        val c = tagData[nextOffset + i].toInt() and 0xFF
        val validChar = (c in 'A'.code..'Z'.code) || (c in '0'.code..'9'.code)
        if (!validChar) return false
    }
    return true
}

private fun parseId3PictureFrame(
    tagData: ByteArray,
    frameStart: Int,
    frameEnd: Int,
    major: Int,
    tagUnsync: Boolean,
    frameFlagsLow: Int,
): Pair<ByteArray, Int>? {
    var payloadStart = frameStart
    if (major == 3) {
        if ((frameFlagsLow and 0xC0) != 0) return null
        if ((frameFlagsLow and 0x20) != 0 && frameEnd - payloadStart > 1) payloadStart += 1
    } else if (major == 4) {
        if ((frameFlagsLow and 0x0C) != 0) return null
        if ((frameFlagsLow and 0x40) != 0 && frameEnd - payloadStart > 1) payloadStart += 1
        if ((frameFlagsLow and 0x01) != 0 && frameEnd - payloadStart > 4) payloadStart += 4
    }
    if (payloadStart >= frameEnd) return null

    var picData = tagData.copyOfRange(payloadStart, frameEnd)
    if (major == 4 && (tagUnsync || (frameFlagsLow and 0x02) != 0)) {
        picData = removeUnsynchronization(picData)
    }
    return if (major == 2) extractImageFromPic(picData) else extractImageFromApic(picData)
}

internal fun removeUnsynchronization(src: ByteArray): ByteArray {
    var unsyncCount = 0
    for (i in 0 until src.size - 1) {
        if (src[i] == 0xFF.toByte() && src[i + 1] == 0x00.toByte()) unsyncCount++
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

private fun extractImageFromApic(apic: ByteArray): Pair<ByteArray, Int>? {
    if (apic.size < 5) return null
    val encoding = apic[0].toInt() and 0xFF
    var pos = 1
    while (pos < apic.size && apic[pos] != 0.toByte()) pos++
    pos++
    if (pos >= apic.size) return null
    val pictureType = apic[pos].toInt() and 0xFF
    pos = advancePastId3Description(apic, pos + 1, encoding)
    return sliceValidatedImage(apic, pos, fallbackSearchStart = 1, pictureType = pictureType)
}

private fun extractImageFromPic(pic: ByteArray): Pair<ByteArray, Int>? {
    if (pic.size < 6) return null
    val encoding = pic[0].toInt() and 0xFF
    val pictureType = pic[4].toInt() and 0xFF
    val pos = advancePastId3Description(pic, 5, encoding)
    return sliceValidatedImage(pic, pos, fallbackSearchStart = 5, pictureType = pictureType)
}

private fun advancePastId3Description(data: ByteArray, start: Int, encoding: Int): Int {
    var pos = start
    if (encoding == 1 || encoding == 2) {
        while (pos + 1 < data.size) {
            if (data[pos] == 0.toByte() && data[pos + 1] == 0.toByte()) return pos + 2
            pos += 2
        }
        return data.size
    }
    while (pos < data.size && data[pos] != 0.toByte()) pos++
    return pos + 1
}

private fun sliceValidatedImage(
    raw: ByteArray,
    expectedStart: Int,
    fallbackSearchStart: Int,
    pictureType: Int,
): Pair<ByteArray, Int>? {
    if (expectedStart < raw.size) {
        val payload = raw.copyOfRange(expectedStart, raw.size)
        if (hasSupportedImageMagic(payload)) return payload to pictureType
    }
    val magicOffset = findEmbeddedImageMagicOffset(raw, fallbackSearchStart)
    if (magicOffset in fallbackSearchStart until raw.size) {
        return raw.copyOfRange(magicOffset, raw.size) to pictureType
    }
    return null
}

internal fun parseOggPicture(input: InputStream): ByteArray? = parseOggPictureResult(input).bytes

internal fun parseOggPictureResult(input: InputStream): ContainerParseOutcome {
    return try {
        val packetBuffer = ByteArrayOutputStream()
        val pageHeader = ByteArray(27)
        var pagesScanned = 0
        var bytesScanned = 0
        var completedPackets = 0
        var packetIsTagCandidate = true
        var packetIsConfirmedTag = false
        var packetOverflowed = false

        while (pagesScanned < MAX_CONTAINER_WALK_STEPS) {
            pagesScanned++
            if (readFully(input, pageHeader) != 27 || !isAsciiTag(pageHeader, 0, "OggS")) break
            val numSegments = pageHeader[26].toInt() and 0xFF
            val segTable = ByteArray(numSegments)
            if (readFully(input, segTable) != numSegments) break

            var pagePayloadLen = 0
            for (b in segTable) pagePayloadLen += (b.toInt() and 0xFF)
            val pagePayload = ByteArray(pagePayloadLen)
            if (readFully(input, pagePayload) != pagePayloadLen) break
            bytesScanned += 27 + numSegments + pagePayloadLen

            var payloadPos = 0
            for (seg in segTable) {
                val segLen = seg.toInt() and 0xFF
                if (segLen > 0 && packetIsTagCandidate && !packetOverflowed) {
                    val limit = if (packetIsConfirmedTag) MAX_OGG_PACKET_BYTES else MAX_OGG_NON_TAG_PACKET_BYTES
                    if (packetBuffer.size() + segLen <= limit) {
                        packetBuffer.write(pagePayload, payloadPos, segLen)
                        if (!packetIsConfirmedTag && packetBuffer.size() >= 8) {
                            val probe = packetBuffer.toByteArray()
                            if (startsWith(probe, 0, OPUS_TAGS_MAGIC) || startsWith(probe, 0, VORBIS_TAGS_MAGIC)) {
                                packetIsConfirmedTag = true
                            } else {
                                packetIsTagCandidate = false
                                packetBuffer.reset()
                            }
                        }
                    } else {
                        packetOverflowed = true
                        packetBuffer.reset()
                    }
                }
                payloadPos += segLen

                if (segLen < 255) {
                    completedPackets++
                    if (!packetOverflowed && packetBuffer.size() >= 8) {
                        val packet = packetBuffer.toByteArray()
                        if (startsWith(packet, 0, OPUS_TAGS_MAGIC) || startsWith(packet, 0, VORBIS_TAGS_MAGIC)) {
                            return ContainerParseOutcome(
                                bytes = parseVorbisCommentPicture(packet),
                                cleanEnd = true,
                            )
                        }
                    }
                    packetBuffer.reset()
                    packetIsTagCandidate = true
                    packetIsConfirmedTag = false
                    packetOverflowed = false
                    if (completedPackets >= MAX_OGG_UNTAGGED_PACKETS) {
                        return ContainerParseOutcome(bytes = null, cleanEnd = false)
                    }
                }
            }

            if (!packetIsConfirmedTag &&
                (pagesScanned >= MAX_OGG_UNTAGGED_PAGES || bytesScanned >= MAX_OGG_UNTAGGED_SCAN_BYTES)
            ) {
                break
            }
        }
        ContainerParseOutcome(bytes = null, cleanEnd = false)
    } catch (ignored: Exception) {
        ContainerParseOutcome(bytes = null, cleanEnd = false)
    }
}

internal fun parseVorbisCommentPicture(packet: ByteArray): ByteArray? {
    if (packet.size < 8) return null
    var offset = when {
        startsWith(packet, 0, OPUS_TAGS_MAGIC) -> OPUS_TAGS_MAGIC.size
        startsWith(packet, 0, VORBIS_TAGS_MAGIC) -> VORBIS_TAGS_MAGIC.size
        else -> return null
    }

    if (offset > packet.size - 4) return null
    val vendorLen = readInt32LE(packet, offset)
    offset += 4
    if (vendorLen < 0 || vendorLen > packet.size - offset - 4) return null
    offset += vendorLen

    val commentCount = readInt32LE(packet, offset)
    offset += 4
    if (commentCount <= 0) return null

    var fallbackPicture: ByteArray? = null
    val decoder = Base64.getMimeDecoder()
    for (i in 0 until commentCount) {
        if (offset > packet.size - 4) break
        val commentLen = readInt32LE(packet, offset)
        offset += 4
        if (commentLen <= 0 || commentLen > packet.size - offset) break

        if (commentLen > PIC_TAG_PREFIX.size && startsWithIgnoreCase(packet, offset, PIC_TAG_PREFIX)) {
            val b64Start = offset + PIC_TAG_PREFIX.size
            val b64Len = commentLen - PIC_TAG_PREFIX.size
            val flacBlock = runCatching {
                decoder.decode(String(packet, b64Start, b64Len, Charsets.US_ASCII))
            }.getOrNull()
            val parsed = flacBlock?.let(::parseFlacPictureBlock)
            if (parsed != null) {
                if (parsed.second == PICTURE_TYPE_FRONT_COVER) return parsed.first
                if (fallbackPicture == null) fallbackPicture = parsed.first
            }
        } else if (commentLen > COVER_ART_TAG_PREFIX.size &&
            startsWithIgnoreCase(packet, offset, COVER_ART_TAG_PREFIX)
        ) {
            val b64Start = offset + COVER_ART_TAG_PREFIX.size
            val b64Len = commentLen - COVER_ART_TAG_PREFIX.size
            val decoded = runCatching {
                decoder.decode(String(packet, b64Start, b64Len, Charsets.US_ASCII))
            }.getOrNull()
            if (decoded != null && hasSupportedImageMagic(decoded) && fallbackPicture == null) {
                fallbackPicture = decoded
            }
        }

        offset += commentLen
    }
    return fallbackPicture
}

internal fun parseMp4CoverPicture(channel: FileChannel, fileSize: Long): ByteArray? {
    val moov = findMp4ChildBox(channel, 0L, fileSize, "moov") ?: return null
    val udta = findMp4ChildBox(channel, moov.contentStart, moov.end, "udta")
    val meta = (if (udta != null) findMp4ChildBox(channel, udta.contentStart, udta.end, "meta") else null)
        ?: findMp4ChildBox(channel, moov.contentStart, moov.end, "meta")
        ?: return null

    if (meta.end - meta.contentStart < 8L) return null
    val metaHeader = readChannelBytes(channel, meta.contentStart, 8) ?: return null
    val startsWithChild = isAsciiTag(metaHeader, 4, "hdlr") || isAsciiTag(metaHeader, 4, "ilst")
    val childrenStart = if (startsWithChild) meta.contentStart else meta.contentStart + 4L
    if (childrenStart >= meta.end) return null

    val ilst = findMp4ChildBox(channel, childrenStart, meta.end, "ilst")
        ?: (if (!startsWithChild) findMp4ChildBox(channel, meta.contentStart, meta.end, "ilst") else null)
        ?: return null
    val covr = findMp4ChildBox(channel, ilst.contentStart, ilst.end, "covr") ?: return null

    var cursor = covr.contentStart
    var steps = 0
    var fallbackPayload: ByteArray? = null
    while (cursor <= covr.end - 8L && steps < MAX_CONTAINER_WALK_STEPS) {
        steps++
        val dataBox = findMp4ChildBox(channel, cursor, covr.end, "data") ?: break
        val payloadStart = dataBox.contentStart + 8L
        val payloadLen = dataBox.end - payloadStart
        if (payloadLen in 16L..MAX_MP4_PICTURE_BYTES.toLong()) {
            val payload = readChannelBytes(channel, payloadStart, payloadLen.toInt())
            if (payload != null) {
                if (hasSupportedImageMagic(payload)) return payload
                if (fallbackPayload == null) fallbackPayload = payload
            }
        }
        if (dataBox.end <= cursor) break
        cursor = dataBox.end
    }
    return fallbackPayload
}

internal fun findMp4ChildBox(
    channel: FileChannel,
    rangeStart: Long,
    rangeEnd: Long,
    targetType: String,
): Mp4Box? {
    var offset = rangeStart
    var steps = 0
    while (offset <= rangeEnd - 8L && steps < MAX_CONTAINER_WALK_STEPS) {
        steps++
        val header = readChannelBytes(channel, offset, 8) ?: break
        val size32 = readBigEndianInt(header, 0).toLong() and 0xFFFFFFFFL
        val boxType = String(header, 4, 4, Charsets.ISO_8859_1)
        val remaining = rangeEnd - offset

        val boxSize: Long
        val contentStart: Long
        when {
            size32 == 1L -> {
                if (remaining < 16L) break
                val extHeader = readChannelBytes(channel, offset + 8L, 8) ?: break
                val largeSize = ByteBuffer.wrap(extHeader).order(ByteOrder.BIG_ENDIAN).long
                if (largeSize < 16L) break
                boxSize = largeSize
                contentStart = offset + 16L
            }
            size32 == 0L -> {
                boxSize = remaining
                contentStart = offset + 8L
            }
            size32 < 8L -> break
            else -> {
                boxSize = size32
                contentStart = offset + 8L
            }
        }

        val clampedSize = minOf(boxSize, remaining)
        val boxEnd = offset + clampedSize
        if (boxType == targetType && contentStart <= boxEnd) {
            return Mp4Box(contentStart = contentStart, end = boxEnd)
        }
        if (clampedSize <= 0L || boxSize > remaining) break
        offset = boxEnd
    }
    return null
}

internal fun parseIffId3Picture(channel: FileChannel, fileSize: Long, bigEndian: Boolean): ByteArray? {
    var offset = 12L
    var steps = 0
    val byteOrder = if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN

    while (offset <= fileSize - 8L && steps < MAX_CONTAINER_WALK_STEPS) {
        steps++
        val header = readChannelBytes(channel, offset, 8) ?: break
        val chunkId = String(header, 0, 4, Charsets.ISO_8859_1)
        val chunkSize = ByteBuffer.wrap(header, 4, 4).order(byteOrder).int.toLong() and 0xFFFFFFFFL
        val contentStart = offset + 8L
        val remaining = fileSize - contentStart

        if ((chunkId == "ID3 " || chunkId == "id3 ") &&
            chunkSize in 10L..MAX_ID3_TAG_BYTES.toLong() &&
            chunkSize <= remaining
        ) {
            val id3Bytes = readChannelBytes(channel, contentStart, chunkSize.toInt())
            if (id3Bytes != null) {
                parseId3v2Picture(ByteArrayInputStream(id3Bytes))?.let { return it }
            }
        }

        val paddedSize = chunkSize + (chunkSize and 1L)
        if (paddedSize < 0L || paddedSize > remaining) break
        offset = contentStart + paddedSize
    }
    return null
}

internal fun parseDsfId3Picture(channel: FileChannel, fileSize: Long): ByteArray? {
    if (fileSize < DSF_HEADER_BYTES.toLong() + 10L) return null
    val dsdHdr = readChannelBytes(channel, 0L, DSF_HEADER_BYTES) ?: return null
    if (!isAsciiTag(dsdHdr, 0, "DSD ")) return null

    val metadataOffset = ByteBuffer.wrap(dsdHdr, 20, 8).order(ByteOrder.LITTLE_ENDIAN).long
    if (metadataOffset < 80L || metadataOffset > fileSize - 10L) return null

    val id3Hdr = readChannelBytes(channel, metadataOffset, 10) ?: return null
    if (!isId3Header(id3Hdr)) return null
    val tagSize = readSynchsafeInt(id3Hdr, 6)
    if (tagSize <= 0 || tagSize > MAX_ID3_TAG_BYTES) return null

    val readableLen = minOf(fileSize - metadataOffset, 10L + tagSize.toLong()).toInt()
    if (readableLen <= 10) return null
    val id3Bytes = readChannelBytes(channel, metadataOffset, readableLen) ?: return null
    return parseId3v2Picture(ByteArrayInputStream(id3Bytes))
}

internal fun parseDffId3Picture(channel: FileChannel, fileSize: Long): ByteArray? {
    if (fileSize < DFF_FORM_HEADER_BYTES.toLong() + DFF_CHUNK_HEADER_BYTES.toLong()) return null
    val formHdr = readChannelBytes(channel, 0L, DFF_FORM_HEADER_BYTES) ?: return null
    if (!isAsciiTag(formHdr, 0, "FRM8") || !isAsciiTag(formHdr, 12, "DSD ")) return null

    var offset = DFF_FORM_HEADER_BYTES.toLong()
    var steps = 0
    while (offset <= fileSize - DFF_CHUNK_HEADER_BYTES.toLong() && steps < MAX_CONTAINER_WALK_STEPS) {
        steps++
        val hdr = readChannelBytes(channel, offset, DFF_CHUNK_HEADER_BYTES) ?: break
        val chunkId = String(hdr, 0, 4, Charsets.ISO_8859_1)
        val chunkSize = ByteBuffer.wrap(hdr, 4, 8).order(ByteOrder.BIG_ENDIAN).long
        val contentStart = offset + DFF_CHUNK_HEADER_BYTES
        val remaining = fileSize - contentStart
        if (chunkSize < 0L || contentStart > fileSize) break

        if ((chunkId == "ID3 " || chunkId == "id3 ") &&
            chunkSize in 10L..MAX_ID3_TAG_BYTES.toLong() &&
            chunkSize <= remaining
        ) {
            val id3Bytes = readChannelBytes(channel, contentStart, chunkSize.toInt())
            if (id3Bytes != null) {
                parseId3v2Picture(ByteArrayInputStream(id3Bytes))?.let { return it }
            }
        }

        val paddedSize = chunkSize + (chunkSize and 1L)
        if (paddedSize < 0L || paddedSize > remaining) break
        offset = contentStart + paddedSize
    }
    return null
}

// ═══ Binary & Magic Utilities ═══

internal fun hasSupportedImageMagic(bytes: ByteArray): Boolean {
    if (bytes.size < 4) return false
    val isJpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
    val isPng = bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
    val isWebp = bytes.size >= 12 && isAsciiTag(bytes, 0, "RIFF") && isAsciiTag(bytes, 8, "WEBP")
    val isGif = bytes.size >= 6 && (isAsciiTag(bytes, 0, "GIF87a") || isAsciiTag(bytes, 0, "GIF89a"))
    val isBmp = bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()
    return isJpeg || isPng || isWebp || isGif || isBmp
}

internal fun findEmbeddedImageMagicOffset(bytes: ByteArray, startOffset: Int): Int {
    if (bytes.size < 4 || startOffset < 0) return -1
    val searchLimit = minOf(bytes.size - 4, startOffset + IMAGE_MAGIC_FALLBACK_WINDOW)
    for (i in startOffset..searchLimit) {
        if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD8.toByte() && bytes[i + 2] == 0xFF.toByte()) {
            return i
        }
        if (bytes[i] == 0x89.toByte() && bytes[i + 1] == 0x50.toByte() &&
            bytes[i + 2] == 0x4E.toByte() && bytes[i + 3] == 0x47.toByte()
        ) {
            return i
        }
        if (i <= bytes.size - 12 && isAsciiTag(bytes, i, "RIFF") && isAsciiTag(bytes, i + 8, "WEBP")) {
            return i
        }
    }
    return -1
}

private fun isId3Header(bytes: ByteArray): Boolean =
    bytes.size >= 3 &&
        bytes[0] == 0x49.toByte() &&
        bytes[1] == 0x44.toByte() &&
        bytes[2] == 0x33.toByte()

private fun readSynchsafeInt(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0x7F) shl 21) or
        ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
        ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
        (bytes[offset + 3].toInt() and 0x7F)

private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xFF) shl 24) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
        (bytes[offset + 3].toInt() and 0xFF)

private fun readInt32LE(data: ByteArray, offset: Int): Int =
    (data[offset].toInt() and 0xFF) or
        ((data[offset + 1].toInt() and 0xFF) shl 8) or
        ((data[offset + 2].toInt() and 0xFF) shl 16) or
        ((data[offset + 3].toInt() and 0xFF) shl 24)

private fun readChannelBytes(channel: FileChannel, offset: Long, length: Int): ByteArray? {
    if (offset < 0L || length <= 0) return null
    val data = ByteArray(length)
    val buffer = ByteBuffer.wrap(data)
    var pos = offset
    while (buffer.hasRemaining()) {
        val read = channel.read(buffer, pos)
        if (read <= 0) return null
        pos += read
    }
    return data
}

private fun readFully(input: InputStream, buffer: ByteArray): Int {
    var totalRead = 0
    while (totalRead < buffer.size) {
        val read = input.read(buffer, totalRead, buffer.size - totalRead)
        if (read < 0) break
        totalRead += read
    }
    return totalRead
}

private fun skipFullyExact(input: InputStream, n: Long): Boolean {
    var remaining = n
    while (remaining > 0L) {
        val skipped = input.skip(remaining)
        if (skipped <= 0L) {
            if (input.read() == -1) return false
            remaining--
        } else {
            remaining -= skipped
        }
    }
    return true
}

private fun isAsciiTag(bytes: ByteArray, offset: Int, tag: String): Boolean {
    if (offset < 0 || offset > bytes.size - tag.length) return false
    for (i in tag.indices) {
        if (bytes[offset + i] != tag[i].code.toByte()) return false
    }
    return true
}

private fun startsWith(source: ByteArray, offset: Int, target: ByteArray): Boolean {
    if (offset < 0 || offset > source.size - target.size) return false
    for (i in target.indices) {
        if (source[offset + i] != target[i]) return false
    }
    return true
}

private fun startsWithIgnoreCase(source: ByteArray, offset: Int, target: ByteArray): Boolean {
    if (offset < 0 || offset > source.size - target.size) return false
    for (i in target.indices) {
        val a = (source[offset + i].toInt() and 0xFF).toChar().lowercaseChar()
        val b = (target[i].toInt() and 0xFF).toChar().lowercaseChar()
        if (a != b) return false
    }
    return true
}
