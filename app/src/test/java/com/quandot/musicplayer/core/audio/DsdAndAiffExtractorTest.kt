/**
 * DsdAndAiffExtractorTest — JVM unit tests for DSF/DFF DSD demuxing and AIFF PCM byte-swapping.
 *
 * @remarks
 * Exercises [DsdExtractor] and [AiffExtractor] against in-memory [ExtractorInput] buffers to
 * verify container sniffing, Sony DSF planar-to-interleaved + LSB-to-MSB conversion, sampleCount
 * tail clamping against ID3v2/zero-padding clicks, Philips DSDIFF `DSD ` demuxing, and AIFF
 * big-endian to little-endian PCM normalization.
 *
 * @see DsdExtractor
 * @see AiffExtractor
 */
package com.quandot.musicplayer.core.audio

// External SDK / Jetpack / third-party libraries
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException
import kotlin.math.min

// ═══ Unit Tests ═══
@OptIn(UnstableApi::class)
class DsdAndAiffExtractorTest {

    @Test
    fun dsdExtractor_sniffsDsfAndDffAndRejectsNonDsd() {
        val extractor = DsdExtractor()
        val dsf = buildMinimalDsf(
            leftBlock = byteArrayOf(0x80.toByte(), 0x0F, 0xAA.toByte(), 0x00),
            rightBlock = byteArrayOf(0x01, 0xF0.toByte(), 0x55, 0x00),
            trailingGarbage = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 0x03),
        )
        assertTrue(extractor.sniff(MemoryExtractorInput(dsf)))

        val dff = buildMinimalDff(
            sampleRate = 2_822_400,
            payload = byteArrayOf(0x12, 0x34, 0x56, 0x78),
        )
        assertTrue(extractor.sniff(MemoryExtractorInput(dff)))

        val bogus = ByteArray(32) { 0x41 }
        assertFalse(extractor.sniff(MemoryExtractorInput(bogus)))
    }

    @Test
    fun dsdExtractor_convertsDsfPlanarLsbToInterleavedMsbAndClampsPaddedTail() {
        val extractor = DsdExtractor()
        val output = RecordingExtractorOutput()
        extractor.init(output)

        // L: 0x80 (LSB -> 0x01 MSB), 0x0F (LSB -> 0xF0 MSB), plus 2 tail-padding bytes ignored via sampleCount=16
        // R: 0x01 (LSB -> 0x80 MSB), 0x55 (LSB -> 0xAA MSB), plus 2 tail-padding bytes ignored via sampleCount=16
        val dsf = buildMinimalDsf(
            leftBlock = byteArrayOf(0x80.toByte(), 0x0F, 0x77, 0x66),
            rightBlock = byteArrayOf(0x01, 0x55, 0x44, 0x33),
            trailingGarbage = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 0x03),
        )

        drainExtractor(extractor, dsf)

        val fmt = output.track.format
        assertNotNull(fmt)
        assertEquals(MIME_AUDIO_DSD, fmt!!.sampleMimeType)
        assertEquals(2, fmt.channelCount)
        assertEquals(2_822_400, fmt.sampleRate)
        assertNotNull(output.seekMap)
        assertTrue(output.endedTracks)

        // Expected chronological MSB-first interleaved frames: [L0, R0, L1, R1]
        // plus balanced 0x69 DSD silence padding up to a 4-frame (32-bit DSD_U32) boundary
        assertArrayEquals(
            byteArrayOf(
                0x01, 0x80.toByte(), 0xF0.toByte(), 0xAA.toByte(),
                0x69, 0x69, 0x69, 0x69,
            ),
            output.track.emittedBytes(),
        )
    }

    @Test
    fun dsdExtractor_streamsDffInterleavedPayload() {
        val extractor = DsdExtractor()
        val output = RecordingExtractorOutput()
        extractor.init(output)

        val dffPayload = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)
        val dff = buildMinimalDff(sampleRate = 5_644_800, payload = dffPayload)
        drainExtractor(extractor, dff)

        val fmt = output.track.format
        assertNotNull(fmt)
        assertEquals(MIME_AUDIO_DSD, fmt!!.sampleMimeType)
        assertEquals(5_644_800, fmt.sampleRate)
        assertArrayEquals(
            byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x69, 0x69),
            output.track.emittedBytes(),
        )
    }

    @Test
    fun aiffExtractor_swapsBigEndian16BitPcmToLittleEndianAndStopsAtSsndEnd() {
        val extractor = AiffExtractor()
        val output = RecordingExtractorOutput()
        extractor.init(output)

        // 2 frames stereo 16-bit big-endian -> little-endian, ignoring trailing ID3 chunk
        val ssndPayload = byteArrayOf(
            0x12, 0x34, // L0 BE -> 0x34, 0x12 LE
            0xAB.toByte(), 0xCD.toByte(), // R0 BE -> 0xCD, 0xAB LE
            0x01, 0x02, // L1 BE -> 0x02, 0x01 LE
            0x7F, 0x80.toByte(), // R1 BE -> 0x80, 0x7F LE
        )
        val aiff = buildMinimalAiff16Bit(
            pcmBigEndian = ssndPayload,
            trailingChunk = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), ' '.code.toByte(), 0, 0, 0, 2, 0x11, 0x22),
        )
        assertTrue(extractor.sniff(MemoryExtractorInput(aiff)))
        drainExtractor(extractor, aiff)

        val fmt = output.track.format
        assertNotNull(fmt)
        assertEquals(MimeTypes.AUDIO_RAW, fmt!!.sampleMimeType)
        assertEquals(C.ENCODING_PCM_16BIT, fmt.pcmEncoding)
        assertEquals(2, fmt.channelCount)
        assertEquals(44_100, fmt.sampleRate)
        assertArrayEquals(
            byteArrayOf(
                0x34, 0x12,
                0xCD.toByte(), 0xAB.toByte(),
                0x02, 0x01,
                0x80.toByte(), 0x7F,
            ),
            output.track.emittedBytes(),
        )
    }

    // ═══ Test Fixtures & Helpers ═══
    private fun drainExtractor(extractor: Extractor, data: ByteArray) {
        val input = MemoryExtractorInput(data)
        val pos = PositionHolder()
        var steps = 0
        while (steps++ < 64) {
            val res = extractor.read(input, pos)
            if (res == Extractor.RESULT_SEEK) {
                input.seekTo(pos.position)
            } else if (res == Extractor.RESULT_END_OF_INPUT) {
                break
            }
        }
        extractor.release()
    }

    private fun buildMinimalDsf(
        leftBlock: ByteArray,
        rightBlock: ByteArray,
        trailingGarbage: ByteArray,
    ): ByteArray {
        val channels = 2
        val sampleRate = 2_822_400
        val bitsPerSample = 1
        val blockSize = 4
        val sampleCountBits = 16L
        val dataPayloadSize = leftBlock.size + rightBlock.size
        val dataChunkSize = 12L + dataPayloadSize.toLong()
        val metadataOffset = 28L + 52L + dataChunkSize
        val totalFileSize = metadataOffset + trailingGarbage.size.toLong()

        return ByteArrayOutputStream().apply {
            // "DSD " chunk (28 bytes)
            writeAscii("DSD ")
            writeLe64(28L)
            writeLe64(totalFileSize)
            writeLe64(metadataOffset)
            // "fmt " chunk (52 bytes)
            writeAscii("fmt ")
            writeLe64(52L)
            writeLe32(1) // format version
            writeLe32(0) // raw DSD
            writeLe32(2)
            writeLe32(channels)
            writeLe32(sampleRate)
            writeLe32(bitsPerSample)
            writeLe64(sampleCountBits)
            writeLe32(blockSize)
            writeLe32(0) // reserved
            // "data" chunk
            writeAscii("data")
            writeLe64(dataChunkSize)
            write(leftBlock)
            write(rightBlock)
            write(trailingGarbage)
        }.toByteArray()
    }

    private fun buildMinimalDff(
        sampleRate: Int,
        payload: ByteArray,
    ): ByteArray {
        val channels = 2
        val fsChunk = ByteArrayOutputStream().apply {
            writeAscii("FS  ")
            writeBe64(4L)
            writeBe32(sampleRate)
        }.toByteArray()
        val chnlChunk = ByteArrayOutputStream().apply {
            writeAscii("CHNL")
            writeBe64(2L + (channels * 4L))
            writeBe16(channels)
            repeat(channels) { idx -> writeAscii(if (idx == 0) "SLFT" else "SRGT") }
        }.toByteArray()
        val propBodySize = 4L + fsChunk.size + chnlChunk.size
        val dsdPad = if ((payload.size and 1) != 0) 1L else 0L
        val frm8Size = 4L + 12L + propBodySize + 12L + payload.size.toLong() + dsdPad

        return ByteArrayOutputStream().apply {
            writeAscii("FRM8")
            writeBe64(frm8Size)
            writeAscii("DSD ")
            writeAscii("PROP")
            writeBe64(propBodySize)
            writeAscii("SND ")
            write(fsChunk)
            write(chnlChunk)
            writeAscii("DSD ")
            writeBe64(payload.size.toLong())
            write(payload)
            if (dsdPad == 1L) write(0)
        }.toByteArray()
    }

    private fun buildMinimalAiff16Bit(
        pcmBigEndian: ByteArray,
        trailingChunk: ByteArray,
    ): ByteArray {
        val channels = 2
        val numSampleFrames = pcmBigEndian.size / (channels * 2)
        val commPayload = ByteArrayOutputStream().apply {
            writeBe16(channels)
            writeBe32(numSampleFrames)
            writeBe16(16)
            // IEEE 80-bit extended representation for 44100 Hz: 0x400E 0xAC44 0x0000 0x0000 0x0000
            write(byteArrayOf(0x40, 0x0E, 0xAC.toByte(), 0x44, 0, 0, 0, 0, 0, 0))
        }.toByteArray()
        val ssndChunkSize = 8 + pcmBigEndian.size
        val formSize = 4 + (8 + commPayload.size) + (8 + ssndChunkSize) + trailingChunk.size

        return ByteArrayOutputStream().apply {
            writeAscii("FORM")
            writeBe32(formSize)
            writeAscii("AIFF")
            writeAscii("COMM")
            writeBe32(commPayload.size)
            write(commPayload)
            writeAscii("SSND")
            writeBe32(ssndChunkSize)
            writeBe32(0) // offset
            writeBe32(0) // blockSize
            write(pcmBigEndian)
            write(trailingChunk)
        }.toByteArray()
    }

    private class RecordingExtractorOutput : ExtractorOutput {
        val track = RecordingTrackOutput()
        var endedTracks = false
        var seekMap: SeekMap? = null

        override fun track(id: Int, type: Int): TrackOutput = track
        override fun endTracks() { endedTracks = true }
        override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }
    }

    private class RecordingTrackOutput : TrackOutput {
        var format: Format? = null
        private val out = ByteArrayOutputStream()

        fun emittedBytes(): ByteArray = out.toByteArray()

        override fun format(format: Format) { this.format = format }

        override fun sampleData(
            input: androidx.media3.common.DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int {
            val buf = ByteArray(length)
            val read = input.read(buf, 0, length)
            if (read > 0) out.write(buf, 0, read)
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val buf = ByteArray(length)
            data.readBytes(buf, 0, length)
            out.write(buf, 0, length)
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) = Unit
    }

    private class MemoryExtractorInput(private val data: ByteArray) : ExtractorInput {
        private var pos = 0
        private var peekPos = 0

        fun seekTo(target: Long) {
            pos = target.toInt().coerceIn(0, data.size)
            peekPos = pos
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= data.size) return C.RESULT_END_OF_INPUT
            val count = min(length, data.size - pos)
            System.arraycopy(data, pos, buffer, offset, count)
            pos += count
            peekPos = pos
            return count
        }

        override fun readFully(buffer: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if ((pos + length) > data.size) {
                if (allowEndOfInput && (pos >= data.size)) return false
                throw EOFException()
            }
            System.arraycopy(data, pos, buffer, offset, length)
            pos += length
            peekPos = pos
            return true
        }

        override fun readFully(buffer: ByteArray, offset: Int, length: Int) {
            readFully(buffer, offset, length, allowEndOfInput = false)
        }

        override fun skip(length: Int): Int {
            if (pos >= data.size) return C.RESULT_END_OF_INPUT
            val count = min(length, data.size - pos)
            pos += count
            peekPos = pos
            return count
        }

        override fun skipFully(length: Int, allowEndOfInput: Boolean): Boolean {
            if ((pos + length) > data.size) {
                if (allowEndOfInput && (pos >= data.size)) return false
                throw EOFException()
            }
            pos += length
            peekPos = pos
            return true
        }

        override fun skipFully(length: Int) {
            skipFully(length, allowEndOfInput = false)
        }

        override fun peek(buffer: ByteArray, offset: Int, length: Int): Int {
            if (peekPos >= data.size) return C.RESULT_END_OF_INPUT
            val count = min(length, data.size - peekPos)
            System.arraycopy(data, peekPos, buffer, offset, count)
            peekPos += count
            return count
        }

        override fun peekFully(buffer: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if ((peekPos + length) > data.size) {
                if (allowEndOfInput) return false
                throw EOFException()
            }
            System.arraycopy(data, peekPos, buffer, offset, length)
            peekPos += length
            return true
        }

        override fun peekFully(buffer: ByteArray, offset: Int, length: Int) {
            peekFully(buffer, offset, length, allowEndOfInput = false)
        }

        override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean): Boolean {
            if ((peekPos + length) > data.size) {
                if (allowEndOfInput) return false
                throw EOFException()
            }
            peekPos += length
            return true
        }

        override fun advancePeekPosition(length: Int) {
            advancePeekPosition(length, allowEndOfInput = false)
        }

        override fun resetPeekPosition() { peekPos = pos }
        override fun getPeekPosition(): Long = peekPos.toLong()
        override fun getPosition(): Long = pos.toLong()
        override fun getLength(): Long = data.size.toLong()
        override fun <E : Throwable> setRetryPosition(position: Long, e: E) = throw e
    }
}

private fun ByteArrayOutputStream.writeAscii(text: String) {
    write(text.toByteArray(Charsets.ISO_8859_1))
}

private fun ByteArrayOutputStream.writeLe32(v: Int) {
    write(v and 0xFF)
    write((v ushr 8) and 0xFF)
    write((v ushr 16) and 0xFF)
    write((v ushr 24) and 0xFF)
}

private fun ByteArrayOutputStream.writeLe64(v: Long) {
    for (shift in 0 until 64 step 8) {
        write(((v ushr shift) and 0xFFL).toInt())
    }
}

private fun ByteArrayOutputStream.writeBe16(v: Int) {
    write((v ushr 8) and 0xFF)
    write(v and 0xFF)
}

private fun ByteArrayOutputStream.writeBe32(v: Int) {
    write((v ushr 24) and 0xFF)
    write((v ushr 16) and 0xFF)
    write((v ushr 8) and 0xFF)
    write(v and 0xFF)
}

private fun ByteArrayOutputStream.writeBe64(v: Long) {
    for (shift in 56 downTo 0 step 8) {
        write(((v ushr shift) and 0xFFL).toInt())
    }
}
