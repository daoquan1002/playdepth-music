/** DsdExtractorReaders — DSD sample readers, planar-to-interleaved DSF conversion, SeekMap, and binary helpers. */
@file:OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput

// ═══ Format & SeekMap Emission ═══
internal fun DsdExtractor.emitFormatAndSeekMap() {
    val output = extractorOutput ?: return
    val track = trackOutput ?: return
    val bitrate = (sampleRate.toLong() * channels.toLong())
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()
    val maxInputSize = if (containerType == CONTAINER_DSF) {
        dsfInterleavedBuf.size
    } else {
        (dffReadBuf.size / channels.coerceAtLeast(1)) * channels
    }

    val format = Format.Builder()
        .setSampleMimeType(MIME_AUDIO_DSD)
        .setCodecs(DSD_U8_CODEC_HINT)
        .setChannelCount(channels)
        .setSampleRate(sampleRate)
        .setAverageBitrate(bitrate)
        .setPeakBitrate(bitrate)
        .setMaxInputSize(maxInputSize)
        .build()

    track.format(format)
    output.endTracks()
    output.seekMap(
        DsdSeekMap(
            streamDurationUs = streamDurationUs,
            totalByteFrames = totalByteFrames,
            byteFrameRate = byteFrameRate,
            dataStartPosition = dataStartPosition,
            channels = channels,
            isDsf = containerType == CONTAINER_DSF,
            blockSizePerChannel = blockSizePerChannel,
        ),
    )
}

// ═══ Sample Readers ═══
internal fun DsdExtractor.readDsfSamples(input: ExtractorInput): Int {
    val track = trackOutput ?: return Extractor.RESULT_END_OF_INPUT
    val remainingFramesTotal = totalByteFrames - currentByteFrame
    if ((remainingFramesTotal <= 0L) || (input.position >= dataEndPosition)) {
        return Extractor.RESULT_END_OF_INPUT
    }

    val remainingBlocksInFile = (dataEndPosition - input.position) / superBlockBytes.toLong()
    val neededBlocks =
        ((remainingFramesTotal + blockSizePerChannel.toLong()) - 1L) / blockSizePerChannel.toLong()
    val blocksToRead = minOf(dsfBlocksPerBatch.toLong(), remainingBlocksInFile, neededBlocks).toInt()
    if (blocksToRead <= 0) return Extractor.RESULT_END_OF_INPUT

    val bytesToRead = blocksToRead * superBlockBytes
    if (!input.readFully(dsfBatchBuf, 0, bytesToRead, true)) {
        return Extractor.RESULT_END_OF_INPUT
    }

    val totalValidFramesInBatch = minOf(blocksToRead.toLong() * blockSizePerChannel.toLong(), remainingFramesTotal).toInt()
    val totalOutBytes = totalValidFramesInBatch * channels
    val wordAlignBytes = channels * DFF_SEEK_WORD_FRAMES.toInt()
    if ((totalOutBytes + wordAlignBytes) <= dsfInterleavedBuf.size) {
        var dstOffset = 0
        var framesLeft = totalValidFramesInBatch
        for (b in 0 until blocksToRead) {
            val blockFrames = minOf(blockSizePerChannel, framesLeft)
            if (blockFrames <= 0) break
            interleaveDsfSlice(
                srcPlanar = dsfBatchBuf,
                blockByteOffset = b * superBlockBytes,
                dstInterleaved = dsfInterleavedBuf,
                dstByteOffset = dstOffset,
                startFrameInBlock = 0,
                frameCount = blockFrames,
            )
            dstOffset += blockFrames * channels
            framesLeft -= blockFrames
        }

        val remBytes = dstOffset % wordAlignBytes
        if (remBytes != 0) {
            val padBytes = wordAlignBytes - remBytes
            dsfInterleavedBuf.fill(DSD_SILENCE_BYTE, dstOffset, dstOffset + padBytes)
            dstOffset += padBytes
        }

        val sampleTimeUs = Util.scaleLargeTimestamp(currentByteFrame, C.MICROS_PER_SECOND, byteFrameRate)
        currentByteFrame += totalValidFramesInBatch.toLong()

        parsableData.reset(dsfInterleavedBuf, dstOffset)
        track.sampleData(parsableData, dstOffset)
        track.sampleMetadata(sampleTimeUs, C.BUFFER_FLAG_KEY_FRAME, dstOffset, 0, null)
        return Extractor.RESULT_CONTINUE
    }

    val maxFramesPerSlice = ((dsfInterleavedBuf.size - wordAlignBytes) / channels)
        .let { (it / DFF_SEEK_WORD_FRAMES.toInt()) * DFF_SEEK_WORD_FRAMES.toInt() }
        .coerceAtLeast(DFF_SEEK_WORD_FRAMES.toInt())
    var framesLeft = totalValidFramesInBatch
    for (b in 0 until blocksToRead) {
        val validFrames = minOf(blockSizePerChannel, framesLeft)
        var frameOffset = 0
        while (frameOffset < validFrames) {
            val sliceFrames = minOf(validFrames - frameOffset, maxFramesPerSlice)
            var sliceBytes = sliceFrames * channels
            interleaveDsfSlice(
                srcPlanar = dsfBatchBuf,
                blockByteOffset = b * superBlockBytes,
                dstInterleaved = dsfInterleavedBuf,
                dstByteOffset = 0,
                startFrameInBlock = frameOffset,
                frameCount = sliceFrames,
            )
            val remBytes = sliceBytes % wordAlignBytes
            if (remBytes != 0) {
                val padBytes = wordAlignBytes - remBytes
                dsfInterleavedBuf.fill(DSD_SILENCE_BYTE, sliceBytes, sliceBytes + padBytes)
                sliceBytes += padBytes
            }

            val sampleTimeUs = Util.scaleLargeTimestamp(currentByteFrame, C.MICROS_PER_SECOND, byteFrameRate)
            currentByteFrame += sliceFrames.toLong()
            frameOffset += sliceFrames

            parsableData.reset(dsfInterleavedBuf, sliceBytes)
            track.sampleData(parsableData, sliceBytes)
            track.sampleMetadata(sampleTimeUs, C.BUFFER_FLAG_KEY_FRAME, sliceBytes, 0, null)
        }
        framesLeft -= validFrames
    }

    return Extractor.RESULT_CONTINUE
}

internal fun DsdExtractor.interleaveDsfSlice(
    srcPlanar: ByteArray,
    blockByteOffset: Int,
    dstInterleaved: ByteArray,
    dstByteOffset: Int,
    startFrameInBlock: Int,
    frameCount: Int,
) {
    val stride = blockSizePerChannel
    var dst = dstByteOffset
    if (channels == 2) {
        val leftBase = blockByteOffset + startFrameInBlock
        val rightBase = leftBase + stride
        if (reverseBits) {
            val lut = BIT_REVERSE_TABLE
            for (i in 0 until frameCount) {
                dstInterleaved[dst++] = lut[srcPlanar[leftBase + i].toInt() and 0xFF]
                dstInterleaved[dst++] = lut[srcPlanar[rightBase + i].toInt() and 0xFF]
            }
        } else {
            for (i in 0 until frameCount) {
                dstInterleaved[dst++] = srcPlanar[leftBase + i]
                dstInterleaved[dst++] = srcPlanar[rightBase + i]
            }
        }
        return
    }

    val frameBase = blockByteOffset + startFrameInBlock
    if (reverseBits) {
        val lut = BIT_REVERSE_TABLE
        for (i in 0 until frameCount) {
            val idx = frameBase + i
            for (ch in 0 until channels) {
                dstInterleaved[dst++] = lut[srcPlanar[(ch * stride) + idx].toInt() and 0xFF]
            }
        }
    } else {
        for (i in 0 until frameCount) {
            val idx = frameBase + i
            for (ch in 0 until channels) {
                dstInterleaved[dst++] = srcPlanar[(ch * stride) + idx]
            }
        }
    }
}

internal fun DsdExtractor.readDffSamples(input: ExtractorInput): Int {
    val track = trackOutput ?: return Extractor.RESULT_END_OF_INPUT
    val remainingInChunk = (dataEndPosition - input.position).coerceAtLeast(0L)
    if ((remainingInChunk == 0L) && (pendingDffBytes < channels)) {
        return Extractor.RESULT_END_OF_INPUT
    }

    var hitEof = false
    if (remainingInChunk > 0L) {
        val maxCapacity = DSD_TARGET_READ_BYTES - pendingDffBytes
        val toRead = minOf(maxCapacity.toLong(), remainingInChunk).toInt()
        if (toRead > 0) {
            val read = input.read(dffReadBuf, pendingDffBytes, toRead)
            if (read == C.RESULT_END_OF_INPUT) {
                hitEof = true
                if (pendingDffBytes < channels) return Extractor.RESULT_END_OF_INPUT
            } else {
                pendingDffBytes += read
            }
        }
    }

    val isAtChunkEnd = hitEof || ((dataEndPosition - input.position) <= 0L)
    val wordAlignBytes = channels * DFF_SEEK_WORD_FRAMES.toInt()
    val alignedBytes = (pendingDffBytes / wordAlignBytes) * wordAlignBytes
    val bytesConsumed = if (alignedBytes > 0) {
        alignedBytes
    } else if (isAtChunkEnd) {
        (pendingDffBytes / channels) * channels
    } else {
        0
    }

    if (bytesConsumed <= 0) {
        return if (isAtChunkEnd) Extractor.RESULT_END_OF_INPUT else Extractor.RESULT_CONTINUE
    }

    val framesEmitted = (bytesConsumed / channels).toLong()
    val sampleTimeUs = Util.scaleLargeTimestamp(currentByteFrame, C.MICROS_PER_SECOND, byteFrameRate)
    currentByteFrame += framesEmitted

    val leftover = pendingDffBytes - bytesConsumed
    var emitBytes = bytesConsumed
    if (isAtChunkEnd && (leftover == 0)) {
        val remBytes = emitBytes % wordAlignBytes
        if (remBytes != 0) {
            val padBytes = wordAlignBytes - remBytes
            dffReadBuf.fill(DSD_SILENCE_BYTE, emitBytes, emitBytes + padBytes)
            emitBytes += padBytes
        }
    }

    parsableData.reset(dffReadBuf, emitBytes)
    track.sampleData(parsableData, emitBytes)
    track.sampleMetadata(sampleTimeUs, C.BUFFER_FLAG_KEY_FRAME, emitBytes, 0, null)

    if (leftover > 0) {
        System.arraycopy(dffReadBuf, bytesConsumed, dffReadBuf, 0, leftover)
    }
    pendingDffBytes = leftover

    return Extractor.RESULT_CONTINUE
}

// ═══ SeekMap ═══
internal class DsdSeekMap(
    private val streamDurationUs: Long,
    private val totalByteFrames: Long,
    private val byteFrameRate: Long,
    private val dataStartPosition: Long,
    private val channels: Int,
    private val isDsf: Boolean,
    private val blockSizePerChannel: Int,
) : SeekMap {
    override fun isSeekable(): Boolean = (totalByteFrames > 0L) && (byteFrameRate > 0L)

    override fun getDurationUs(): Long = streamDurationUs

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        if ((totalByteFrames <= 0L) || (byteFrameRate <= 0L)) {
            return SeekMap.SeekPoints(SeekPoint(0L, dataStartPosition))
        }
        val maxTimeUs = if (streamDurationUs != C.TIME_UNSET) streamDurationUs else 0L
        val clampedTimeUs = timeUs.coerceIn(0L, maxTimeUs)
        val targetByteFrame = Util.scaleLargeTimestamp(clampedTimeUs, byteFrameRate, C.MICROS_PER_SECOND)
            .coerceIn(0L, maxOf(0L, totalByteFrames - 1L))

        val alignedByteFrame: Long
        val bytePos: Long
        if (isDsf && (blockSizePerChannel > 0)) {
            val blockIndex = targetByteFrame / blockSizePerChannel.toLong()
            alignedByteFrame = blockIndex * blockSizePerChannel.toLong()
            bytePos = dataStartPosition + (blockIndex * channels.toLong() * blockSizePerChannel.toLong())
        } else {
            alignedByteFrame = (targetByteFrame / DFF_SEEK_WORD_FRAMES) * DFF_SEEK_WORD_FRAMES
            bytePos = dataStartPosition + (alignedByteFrame * channels.toLong())
        }

        val actualTimeUs = Util.scaleLargeTimestamp(alignedByteFrame, C.MICROS_PER_SECOND, byteFrameRate)
        return SeekMap.SeekPoints(SeekPoint(actualTimeUs, bytePos))
    }
}

// ═══ Binary Helpers ═══
internal fun skipFullyLarge(input: ExtractorInput, bytesToSkip: Long) {
    var remaining = bytesToSkip
    while (remaining > 0L) {
        val step = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()
        input.skipFully(step)
        remaining -= step
    }
}

internal fun isAscii(bytes: ByteArray, offset: Int, tag: String): Boolean {
    if ((offset + tag.length) > bytes.size) return false
    for (i in tag.indices) {
        if (bytes[offset + i] != tag[i].code.toByte()) return false
    }
    return true
}

internal fun readBeU16(bytes: ByteArray): Int =
    ((bytes[0].toInt() and 0xFF) shl 8) or
        (bytes[1].toInt() and 0xFF)

internal fun readBeU32(bytes: ByteArray): Long =
    ((bytes[0].toLong() and 0xFFL) shl 24) or
        ((bytes[1].toLong() and 0xFFL) shl 16) or
        ((bytes[2].toLong() and 0xFFL) shl 8) or
        (bytes[3].toLong() and 0xFFL)

internal fun readBeU64(bytes: ByteArray): Long {
    var value = 0L
    for (i in 0 until 8) {
        value = (value shl 8) or (bytes[4 + i].toLong() and 0xFFL)
    }
    return value
}

internal fun readLeU32(bytes: ByteArray, offset: Int): Long =
    (bytes[offset].toLong() and 0xFFL) or
        ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

internal fun readLeU64(bytes: ByteArray, offset: Int): Long {
    var value = 0L
    for (i in 7 downTo 0) {
        value = (value shl 8) or (bytes[offset + i].toLong() and 0xFFL)
    }
    return value
}
