/** DsdExtractorParsers — Sony DSF and Philips DSDIFF (DFF) container header parsers. */
@file:OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.extractor.ExtractorInput

// ═══ DSF Header Parser ═══
internal fun DsdExtractor.parseDsfContainer(input: ExtractorInput) {
    val dsdHdr = ByteArray(DSF_DSD_CHUNK_MIN_BYTES.toInt())
    input.readFully(dsdHdr, 0, dsdHdr.size)
    if (!isAscii(dsdHdr, 0, "DSD ")) {
        throw ParserException.createForMalformedContainer("Invalid DSF DSD chunk magic", null)
    }

    val dsdChunkSize = readLeU64(dsdHdr, 4)
    if (dsdChunkSize !in (DSF_DSD_CHUNK_MIN_BYTES..DSF_MAX_HEADER_CHUNK_BYTES)) {
        throw ParserException.createForMalformedContainer("Invalid DSF DSD chunk size: $dsdChunkSize", null)
    }
    val metadataOffset = readLeU64(dsdHdr, 20)
    if (dsdChunkSize > DSF_DSD_CHUNK_MIN_BYTES) {
        skipFullyLarge(input, dsdChunkSize - DSF_DSD_CHUNK_MIN_BYTES)
    }

    input.readFully(chunkHdrBuf, 0, DSD_DFF_CHUNK_HEADER_BYTES)
    if (!isAscii(chunkHdrBuf, 0, "fmt ")) {
        throw ParserException.createForMalformedContainer("Missing DSF fmt chunk", null)
    }
    val fmtChunkSize = readLeU64(chunkHdrBuf, 4)
    if (fmtChunkSize !in (DSF_FMT_CHUNK_MIN_BYTES..DSF_MAX_HEADER_CHUNK_BYTES)) {
        throw ParserException.createForMalformedContainer("Invalid DSF fmt chunk size: $fmtChunkSize", null)
    }
    val fmtBody = ByteArray(40)
    input.readFully(fmtBody, 0, fmtBody.size)
    val extraFmtBytes = fmtChunkSize - DSF_FMT_CHUNK_MIN_BYTES
    if (extraFmtBytes > 0L) {
        skipFullyLarge(input, extraFmtBytes)
    }

    val formatVersionRaw = readLeU32(fmtBody, 0)
    val formatIdRaw = readLeU32(fmtBody, 4)
    val channelsRaw = readLeU32(fmtBody, 12)
    val sampleRateRaw = readLeU32(fmtBody, 16)
    val bitsPerSampleRaw = readLeU32(fmtBody, 20)
    val sampleCount = readLeU64(fmtBody, 24)
    val blockSizeRaw = readLeU32(fmtBody, 32)

    if ((formatVersionRaw != DSF_FORMAT_VERSION_1.toLong()) || (formatIdRaw != DSF_FORMAT_ID_RAW.toLong())) {
        throw ParserException.createForUnsupportedContainerFeature(
            "Unsupported DSF format: version=$formatVersionRaw, id=$formatIdRaw",
        )
    }
    if ((channelsRaw !in (1L..MAX_CHANNELS.toLong())) || (sampleRateRaw !in (MIN_DSD_SAMPLE_RATE_HZ.toLong()..MAX_DSD_SAMPLE_RATE_HZ.toLong()))) {
        throw ParserException.createForMalformedContainer(
            "Invalid DSF stream parameters: ch=$channelsRaw rate=$sampleRateRaw",
            null,
        )
    }
    if ((blockSizeRaw <= 0L) || (blockSizeRaw > DSF_MAX_BLOCK_SIZE_BYTES.toLong())) {
        throw ParserException.createForMalformedContainer(
            "Invalid DSF block size per channel: $blockSizeRaw",
            null,
        )
    }
    channels = channelsRaw.toInt()
    sampleRate = sampleRateRaw.toInt()
    val bitsPerSample = bitsPerSampleRaw.toInt()
    blockSizePerChannel = blockSizeRaw.toInt()
    validateDsdStreamParameters()

    reverseBits = when (bitsPerSample) {
        DSF_BITS_LSB_FIRST -> true
        DSF_BITS_MSB_FIRST -> false
        else -> throw ParserException.createForUnsupportedContainerFeature(
            "Unsupported DSF bits-per-sample: $bitsPerSample",
        )
    }

    input.readFully(chunkHdrBuf, 0, DSD_DFF_CHUNK_HEADER_BYTES)
    if (!isAscii(chunkHdrBuf, 0, "data")) {
        throw ParserException.createForMalformedContainer("Missing DSF data chunk", null)
    }
    val dataChunkSize = readLeU64(chunkHdrBuf, 4)
    if (dataChunkSize < DSF_DATA_HEADER_BYTES) {
        throw ParserException.createForMalformedContainer("Invalid DSF data chunk size: $dataChunkSize", null)
    }

    dataStartPosition = input.position
    var availablePayload = dataChunkSize - DSF_DATA_HEADER_BYTES
    if (metadataOffset > dataStartPosition) {
        availablePayload = minOf(availablePayload, metadataOffset - dataStartPosition)
    }
    val inputLength = input.length
    if ((inputLength != C.LENGTH_UNSET.toLong()) && (inputLength > dataStartPosition)) {
        availablePayload = minOf(availablePayload, inputLength - dataStartPosition)
    }
    availablePayload = availablePayload.coerceAtLeast(0L)

    superBlockBytes = channels * blockSizePerChannel
    val maxCompleteBlocks = availablePayload / superBlockBytes.toLong()
    val maxByteFramesFromPayload = maxCompleteBlocks * blockSizePerChannel.toLong()

    totalByteFrames = if (sampleCount > 0L) {
        minOf(sampleCount / 8L, maxByteFramesFromPayload)
    } else {
        maxByteFramesFromPayload
    }

    val blockSizeL = blockSizePerChannel.toLong()
    val requiredBlocks = if (totalByteFrames > 0L) {
        ((totalByteFrames - 1L) / blockSizeL) + 1L
    } else {
        0L
    }
    effectiveDataSize = requiredBlocks * superBlockBytes.toLong()
    dataEndPosition = dataStartPosition + effectiveDataSize

    byteFrameRate = sampleRate / 8L
    streamDurationUs = if ((totalByteFrames > 0L) && (byteFrameRate > 0L)) {
        Util.scaleLargeTimestamp(totalByteFrames, C.MICROS_PER_SECOND, byteFrameRate)
    } else {
        C.TIME_UNSET
    }

    dsfBlocksPerBatch = (DSF_BATCH_TARGET_BYTES / superBlockBytes).coerceAtLeast(1)
    val batchBytes = dsfBlocksPerBatch * superBlockBytes
    dsfBatchBuf = ByteArray(batchBytes)
    dsfInterleavedBuf =
        ByteArray(minOf(batchBytes, MAX_EMIT_BYTES) + (channels * DFF_SEEK_WORD_FRAMES.toInt()))
}

// ═══ DFF (DSDIFF) Header Parser ═══
internal fun DsdExtractor.parseDffContainer(input: ExtractorInput) {
    val formHdr = ByteArray(DFF_FORM_HEADER_BYTES)
    input.readFully(formHdr, 0, formHdr.size)
    if (!isAscii(formHdr, 0, "FRM8") || !isAscii(formHdr, 12, "DSD ")) {
        throw ParserException.createForMalformedContainer("Invalid DSDIFF FRM8 header", null)
    }

    var propParsed = false
    var dsdDataParsed = false
    var rawDsdDataSize = 0L
    var chunksWalked = 0

    while ((chunksWalked < DSD_MAX_CHUNKS_WALKED) && !(propParsed && dsdDataParsed)) {
        chunksWalked++
        if (!input.readFully(chunkHdrBuf, 0, DSD_DFF_CHUNK_HEADER_BYTES, true)) {
            break
        }
        val chunkId = String(chunkHdrBuf, 0, 4, Charsets.ISO_8859_1)
        val chunkSize = readBeU64(chunkHdrBuf)
        if (chunkSize < 0L) {
            throw ParserException.createForMalformedContainer("Negative DSDIFF chunk size for $chunkId", null)
        }
        val padByte = chunkSize and 1L

        when (chunkId) {
            "PROP" -> {
                if (chunkSize < 4L) {
                    throw ParserException.createForMalformedContainer("Truncated DSDIFF PROP chunk", null)
                }
                val propTypeBuf = ByteArray(4)
                input.readFully(propTypeBuf, 0, 4)
                val remainingProp = chunkSize - 4L
                if (isAscii(propTypeBuf, 0, "SND ")) {
                    parseDffSoundProperties(input, remainingProp)
                    propParsed = true
                } else if (remainingProp > 0L) {
                    skipFullyLarge(input, remainingProp)
                }
                if (padByte != 0L) skipFullyLarge(input, padByte)
            }
            "DSD " -> {
                dataStartPosition = input.position
                rawDsdDataSize = chunkSize
                dsdDataParsed = true
                if (!propParsed) {
                    if (padByte > (Long.MAX_VALUE - chunkSize)) {
                        throw ParserException.createForMalformedContainer("DSDIFF chunk size overflow for $chunkId", null)
                    }
                    skipFullyLarge(input, chunkSize + padByte)
                }
            }
            "DST " -> {
                throw ParserException.createForUnsupportedContainerFeature(
                    "DST-compressed DSDIFF streams are not supported",
                )
            }
            else -> {
                if (padByte > (Long.MAX_VALUE - chunkSize)) {
                    throw ParserException.createForMalformedContainer("DSDIFF chunk size overflow for $chunkId", null)
                }
                val skipTotal = chunkSize + padByte
                if (skipTotal > 0L) {
                    skipFullyLarge(input, skipTotal)
                }
            }
        }
    }

    if (!propParsed || !dsdDataParsed) {
        throw ParserException.createForMalformedContainer(
            "Incomplete DSDIFF container (prop=$propParsed, dsd=$dsdDataParsed)",
            null,
        )
    }

    validateDsdStreamParameters()
    reverseBits = false

    val inputLength = input.length
    val boundedPayload = if ((inputLength != C.LENGTH_UNSET.toLong()) && (inputLength > dataStartPosition)) {
        minOf(rawDsdDataSize, inputLength - dataStartPosition)
    } else {
        rawDsdDataSize
    }.coerceAtLeast(0L)

    totalByteFrames = boundedPayload / channels.toLong()
    effectiveDataSize = totalByteFrames * channels.toLong()
    dataEndPosition = dataStartPosition + effectiveDataSize
    byteFrameRate = sampleRate / 8L
    streamDurationUs = if ((totalByteFrames > 0L) && (byteFrameRate > 0L)) {
        Util.scaleLargeTimestamp(totalByteFrames, C.MICROS_PER_SECOND, byteFrameRate)
    } else {
        C.TIME_UNSET
    }
    dffReadBuf = ByteArray(DSD_TARGET_READ_BYTES + (channels * DFF_SEEK_WORD_FRAMES.toInt()))
}

internal fun DsdExtractor.parseDffSoundProperties(input: ExtractorInput, propPayloadSize: Long) {
    if ((propPayloadSize < 0L) || (propPayloadSize > (Long.MAX_VALUE - input.position))) {
        throw ParserException.createForMalformedContainer("DSDIFF PROP chunk size overflow", null)
    }
    val propEndPosition = input.position + propPayloadSize
    var subChunksWalked = 0

    while (((input.position + DSD_DFF_CHUNK_HEADER_BYTES) <= propEndPosition) && (subChunksWalked < 64)) {
        subChunksWalked++
        input.readFully(chunkHdrBuf, 0, DSD_DFF_CHUNK_HEADER_BYTES)
        val subId = String(chunkHdrBuf, 0, 4, Charsets.ISO_8859_1)
        val subSize = readBeU64(chunkHdrBuf)
        if ((subSize < 0L) || (subSize > (propEndPosition - input.position))) {
            break
        }
        val subPad = subSize and 1L
        val subEnd = if (subPad > ((propEndPosition - input.position) - subSize)) {
            propEndPosition
        } else {
            input.position + subSize + subPad
        }

        when (subId) {
            "FS  " -> {
                if (subSize < 4L) {
                    throw ParserException.createForMalformedContainer("Truncated DSDIFF FS chunk", null)
                }
                val fsBuf = ByteArray(4)
                input.readFully(fsBuf, 0, 4)
                val rawFs = readBeU32(fsBuf)
                if (rawFs > Int.MAX_VALUE.toLong()) {
                    throw ParserException.createForMalformedContainer("Invalid DSDIFF sample rate: $rawFs", null)
                }
                sampleRate = rawFs.toInt()
            }
            "CHNL" -> {
                if (subSize < 2L) {
                    throw ParserException.createForMalformedContainer("Truncated DSDIFF CHNL chunk", null)
                }
                val chBuf = ByteArray(2)
                input.readFully(chBuf, 0, 2)
                channels = readBeU16(chBuf)
            }
            "CMPR" -> {
                if (subSize >= 4L) {
                    val cmprBuf = ByteArray(4)
                    input.readFully(cmprBuf, 0, 4)
                    val cmprId = String(cmprBuf, 0, 4, Charsets.ISO_8859_1)
                    if (cmprId != "DSD ") {
                        throw ParserException.createForUnsupportedContainerFeature(
                            "Unsupported DSDIFF compression type: $cmprId",
                        )
                    }
                }
            }
        }

        val remainingSub = minOf(subEnd, propEndPosition) - input.position
        if (remainingSub > 0L) {
            skipFullyLarge(input, remainingSub)
        }
    }

    val leftoverProp = propEndPosition - input.position
    if (leftoverProp > 0L) {
        skipFullyLarge(input, leftoverProp)
    }
}

internal fun DsdExtractor.validateDsdStreamParameters() {
    if ((channels !in (1..MAX_CHANNELS)) ||
        (sampleRate !in (MIN_DSD_SAMPLE_RATE_HZ..MAX_DSD_SAMPLE_RATE_HZ)) ||
        ((sampleRate % 8) != 0)
    ) {
        throw ParserException.createForMalformedContainer(
            "Unsupported DSD stream parameters: ch=$channels, rate=$sampleRate",
            null,
        )
    }
}

