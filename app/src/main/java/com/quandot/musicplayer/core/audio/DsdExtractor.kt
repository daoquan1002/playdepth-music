/** DsdExtractor — Media3 Extractor for raw 1-bit DSD audio in DSF and DFF (DSDIFF) containers. */
package com.quandot.musicplayer.core.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput

// ═══ Constants ═══
const val MIME_AUDIO_DSD = "audio/dsd"

internal const val DSD_U8_CODEC_HINT = "dsd-u8"

internal const val DSD_STATE_READING_HEADER = 0
internal const val DSD_STATE_READING_SAMPLES = 1

internal const val CONTAINER_UNKNOWN = 0
internal const val CONTAINER_DSF = 1
internal const val CONTAINER_DFF = 2

internal const val SNIFF_BYTES = 16
internal const val DSF_DSD_CHUNK_MIN_BYTES = 28L
internal const val DSF_FMT_CHUNK_MIN_BYTES = 52L
internal const val DSF_DATA_HEADER_BYTES = 12L
internal const val DSF_MAX_HEADER_CHUNK_BYTES = 4096L
internal const val DSF_FORMAT_VERSION_1 = 1
internal const val DSF_FORMAT_ID_RAW = 0
internal const val DSF_BITS_LSB_FIRST = 1
internal const val DSF_BITS_MSB_FIRST = 8
internal const val DSF_MAX_BLOCK_SIZE_BYTES = 1_048_576

internal const val DFF_FORM_HEADER_BYTES = 16
internal const val DSD_DFF_CHUNK_HEADER_BYTES = 12
internal const val DSD_MAX_CHUNKS_WALKED = 512
internal const val MAX_CHANNELS = 8
internal const val MIN_DSD_SAMPLE_RATE_HZ = 1_000_000
internal const val MAX_DSD_SAMPLE_RATE_HZ = 49_152_000

internal const val DSD_TARGET_READ_BYTES = 128 * 1024
internal const val DSF_BATCH_TARGET_BYTES = 128 * 1024
internal const val MAX_EMIT_BYTES = 128 * 1024
internal const val DFF_SEEK_WORD_FRAMES = 4L
internal const val DSD_SILENCE_BYTE: Byte = 0x69
internal const val NO_PENDING_SEEK_POSITION = -1L

internal val BIT_REVERSE_TABLE = ByteArray(256) { v ->
    var b = v
    var r = 0
    repeat(8) {
        r = (r shl 1) or (b and 1)
        b = b ushr 1
    }
    r.toByte()
}

// ═══ Extractor Implementation ═══
@OptIn(UnstableApi::class)
class DsdExtractor : Extractor {

    // ─── Pipeline State ───
    internal var extractorOutput: ExtractorOutput? = null
    internal var trackOutput: TrackOutput? = null

    internal var state = DSD_STATE_READING_HEADER
    internal var containerType = CONTAINER_UNKNOWN
    internal var headersParsed = false
    internal var formatAndSeekMapEmitted = false

    internal var channels = 0
    internal var sampleRate = 0
    internal var byteFrameRate = 0L
    internal var reverseBits = false
    internal var blockSizePerChannel = 0
    internal var superBlockBytes = 0
    internal var dsfBlocksPerBatch = 1

    internal var dataStartPosition = 0L
    internal var dataEndPosition = 0L
    internal var effectiveDataSize = 0L
    internal var totalByteFrames = 0L
    internal var streamDurationUs = C.TIME_UNSET
    internal var currentByteFrame = 0L
    internal var pendingSeekBytePosition = NO_PENDING_SEEK_POSITION

    internal val sniffBuf = ByteArray(SNIFF_BYTES)
    internal val chunkHdrBuf = ByteArray(DSD_DFF_CHUNK_HEADER_BYTES)
    internal var dffReadBuf = ByteArray(0)
    internal var dsfBatchBuf = ByteArray(0)
    internal var dsfInterleavedBuf = ByteArray(0)
    internal val parsableData = ParsableByteArray()
    internal var pendingDffBytes = 0

    // ═══ Extractor Lifecycle ═══
    override fun sniff(input: ExtractorInput): Boolean {
        if (!input.peekFully(sniffBuf, 0, SNIFF_BYTES, true)) return false
        if (isAscii(sniffBuf, 0, "DSD ")) {
            val dsdChunkSize = readLeU64(sniffBuf, 4)
            return dsdChunkSize in (DSF_DSD_CHUNK_MIN_BYTES..DSF_MAX_HEADER_CHUNK_BYTES)
        }
        return isAscii(sniffBuf, 0, "FRM8") && isAscii(sniffBuf, 12, "DSD ")
    }

    override fun init(output: ExtractorOutput) {
        extractorOutput = output
        trackOutput = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (state == DSD_STATE_READING_HEADER) {
            if (!input.peekFully(sniffBuf, 0, SNIFF_BYTES, true)) {
                return Extractor.RESULT_END_OF_INPUT
            }
            when {
                isAscii(sniffBuf, 0, "DSD ") -> {
                    containerType = CONTAINER_DSF
                    parseDsfContainer(input)
                }
                isAscii(sniffBuf, 0, "FRM8") && isAscii(sniffBuf, 12, "DSD ") -> {
                    containerType = CONTAINER_DFF
                    parseDffContainer(input)
                }
                else -> throw ParserException.createForMalformedContainer(
                    "Unrecognized DSD container header",
                    null,
                )
            }

            headersParsed = true
            state = DSD_STATE_READING_SAMPLES
            currentByteFrame = 0L
            pendingDffBytes = 0
            pendingSeekBytePosition = NO_PENDING_SEEK_POSITION

            if (input.position != dataStartPosition) {
                seekPosition.position = dataStartPosition
                return Extractor.RESULT_SEEK
            }
        }

        if (!formatAndSeekMapEmitted) {
            emitFormatAndSeekMap()
            formatAndSeekMapEmitted = true
        }

        if (pendingSeekBytePosition != NO_PENDING_SEEK_POSITION) {
            val target = pendingSeekBytePosition
            pendingSeekBytePosition = NO_PENDING_SEEK_POSITION
            if (input.position != target) {
                seekPosition.position = target
                return Extractor.RESULT_SEEK
            }
        }

        if (input.position < dataStartPosition) {
            seekPosition.position = dataStartPosition
            return Extractor.RESULT_SEEK
        }

        return if (containerType == CONTAINER_DSF) {
            readDsfSamples(input)
        } else {
            readDffSamples(input)
        }
    }

    override fun seek(position: Long, timeUs: Long) {
        pendingDffBytes = 0
        if (!headersParsed) {
            state = DSD_STATE_READING_HEADER
            currentByteFrame = 0L
            pendingSeekBytePosition = NO_PENDING_SEEK_POSITION
            return
        }

        state = DSD_STATE_READING_SAMPLES
        if ((containerType == CONTAINER_DSF) && (superBlockBytes > 0)) {
            val relBytes = (position - dataStartPosition).coerceAtLeast(0L)
            val blockIndex = relBytes / superBlockBytes.toLong()
            val alignedBytePos = (dataStartPosition + (blockIndex * superBlockBytes.toLong()))
                .coerceAtMost(dataEndPosition)
            currentByteFrame = (blockIndex * blockSizePerChannel.toLong()).coerceAtMost(totalByteFrames)
            pendingSeekBytePosition = alignedBytePos
        } else if (channels > 0) {
            val clampedOffset = (position - dataStartPosition).coerceIn(0L, effectiveDataSize)
            val rawFrameIndex = clampedOffset / channels.toLong()
            val alignedFrame = (rawFrameIndex / DFF_SEEK_WORD_FRAMES) * DFF_SEEK_WORD_FRAMES
            val alignedBytePos = dataStartPosition + (alignedFrame * channels.toLong())
            currentByteFrame = alignedFrame.coerceAtMost(totalByteFrames)
            pendingSeekBytePosition = alignedBytePos
        } else {
            currentByteFrame = 0L
            pendingSeekBytePosition = dataStartPosition
        }
    }

    override fun release() {
        dffReadBuf = ByteArray(0)
        dsfBatchBuf = ByteArray(0)
        dsfInterleavedBuf = ByteArray(0)
    }

}
