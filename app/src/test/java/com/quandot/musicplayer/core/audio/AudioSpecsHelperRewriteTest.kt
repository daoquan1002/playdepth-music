/** AudioSpecsHelperRewriteTest — Pure-JVM unit tests for AudioSpecsHelper parsers, badges, and formatting. */
package com.quandot.musicplayer.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

// ═══ Test Suite ═══
class AudioSpecsHelperRewriteTest {

    @Before
    fun setUp() {
        AudioSpecsHelper.clearCache()
    }

    // ═══ FLAC Parser Tests ═══
    @Test
    fun parseFlacHeaderInfo_parsesStandardAndId3v24FooterPrefixedStreams() {
        val rawFlac = buildFlacBytes(sampleRate = 96_000, bitDepth = 24)
        val parsed = AudioSpecsHelper.parseFlacHeaderInfo(ByteArrayInputStream(rawFlac))
        assertEquals(ParsedHeaderInfo(codec = "FLAC", sampleRate = 96_000, bitDepth = 24), parsed)

        val withId3v24Footer = buildId3v2Prefix(major = 4, hasFooter = true, payloadBytes = 32) + rawFlac
        val parsedWithId3 = AudioSpecsHelper.parseFlacHeaderInfo(ByteArrayInputStream(withId3v24Footer))
        assertEquals(ParsedHeaderInfo(codec = "FLAC", sampleRate = 96_000, bitDepth = 24), parsedWithId3)
    }

    @Test
    fun parseFlacHeaderInfo_rejectsCorruptNonStreaminfoBlock() {
        val bad = buildFlacBytes(sampleRate = 44_100, bitDepth = 16, blockType = 4)
        assertNull(AudioSpecsHelper.parseFlacHeaderInfo(ByteArrayInputStream(bad)))
    }

    // ═══ WAV & RF64 Parser Tests ═══
    @Test
    fun parseWavHeaderInfo_parsesPcmFloatAndExtensibleAndRejectsCompressed() {
        val pcm24 = buildWavBytes(audioFormat = 1, sampleRate = 48_000, bitsPerSample = 24)
        assertEquals(
            ParsedHeaderInfo(codec = "WAV", sampleRate = 48_000, bitDepth = 24, isFloat = false),
            AudioSpecsHelper.parseWavHeaderInfo(ByteArrayInputStream(pcm24)),
        )

        val float32 = buildWavBytes(audioFormat = 3, sampleRate = 96_000, bitsPerSample = 32)
        assertEquals(
            ParsedHeaderInfo(codec = "WAV", sampleRate = 96_000, bitDepth = 32, isFloat = true),
            AudioSpecsHelper.parseWavHeaderInfo(ByteArrayInputStream(float32)),
        )

        val extensiblePcm24In32 = buildWavExtensibleBytes(
            sampleRate = 192_000,
            containerBits = 32,
            validBits = 24,
            subFormatTag = 1,
        )
        assertEquals(
            ParsedHeaderInfo(codec = "WAV", sampleRate = 192_000, bitDepth = 24, isFloat = false),
            AudioSpecsHelper.parseWavHeaderInfo(ByteArrayInputStream(extensiblePcm24In32)),
        )

        val extensibleFloat32 = buildWavExtensibleBytes(
            sampleRate = 44_100,
            containerBits = 32,
            validBits = 32,
            subFormatTag = 3,
        )
        assertEquals(
            ParsedHeaderInfo(codec = "WAV", sampleRate = 44_100, bitDepth = 32, isFloat = true),
            AudioSpecsHelper.parseWavHeaderInfo(ByteArrayInputStream(extensibleFloat32)),
        )

        val adpcm = buildWavBytes(audioFormat = 2, sampleRate = 44_100, bitsPerSample = 16)
        assertNull(AudioSpecsHelper.parseWavHeaderInfo(ByteArrayInputStream(adpcm)))

        val extensibleUnknown = buildWavExtensibleBytes(
            sampleRate = 44_100,
            containerBits = 16,
            validBits = 16,
            subFormatTag = 7,
        )
        assertNull(AudioSpecsHelper.parseWavHeaderInfo(ByteArrayInputStream(extensibleUnknown)))
    }

    @Test
    fun parseWavHeaderFromChannel_skipsLargeDataChunkBeforeFmt() {
        val largeDataSize = 600_000
        val fmtPayload = buildWavFmtChunk(audioFormat = 3, sampleRate = 88_200, bitsPerSample = 32)
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeLe32(out, 4 + 8 + largeDataSize + 8 + fmtPayload.size)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("data".toByteArray(Charsets.US_ASCII))
        writeLe32(out, largeDataSize)
        out.write(ByteArray(largeDataSize))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeLe32(out, fmtPayload.size)
        out.write(fmtPayload)

        withTempFileChannel(out.toByteArray()) { ch ->
            val info = AudioSpecsHelper.parseWavHeaderFromChannel(ch)
            assertEquals(
                ParsedHeaderInfo(codec = "WAV", sampleRate = 88_200, bitDepth = 32, isFloat = true),
                info,
            )
        }
    }

    // ═══ WavPack & APE Parser Tests ═══
    @Test
    fun parseWavPackHeaderInfo_decodesSampleRateFloatDsdAndId3Prefix() {
        val wv24Int = buildWavPackBytes(bytesPerSampleMinus1 = 2, srIndex = 13, isFloat = false, isDsd = false)
        assertEquals(
            ParsedHeaderInfo(codec = "WV", sampleRate = 96_000, bitDepth = 24, isFloat = false),
            AudioSpecsHelper.parseWavPackHeaderInfo(ByteArrayInputStream(wv24Int)),
        )

        val wv32Float = buildWavPackBytes(bytesPerSampleMinus1 = 3, srIndex = 10, isFloat = true, isDsd = false)
        val prefixedFloat = buildId3v2Prefix(major = 3, hasFooter = false, payloadBytes = 16) + wv32Float
        assertEquals(
            ParsedHeaderInfo(codec = "WV", sampleRate = 48_000, bitDepth = 32, isFloat = true),
            AudioSpecsHelper.parseWavPackHeaderInfo(ByteArrayInputStream(prefixedFloat)),
        )

        val wvDsd = buildWavPackBytes(bytesPerSampleMinus1 = 0, srIndex = 15, isFloat = false, isDsd = true)
        assertEquals(
            ParsedHeaderInfo(codec = "DSD", sampleRate = 0, bitDepth = 1, isFloat = false, isDsd = true),
            AudioSpecsHelper.parseWavPackHeaderInfo(ByteArrayInputStream(wvDsd)),
        )
    }

    @Test
    fun parseApeHeaderInfo_parsesNewAndLegacyAndRejectsInvalidRate() {
        val apeNew = buildApeNewBytes(sampleRate = 192_000, bitDepth = 24)
        assertEquals(
            ParsedHeaderInfo(codec = "APE", sampleRate = 192_000, bitDepth = 24),
            AudioSpecsHelper.parseApeHeaderInfo(ByteArrayInputStream(apeNew)),
        )

        val apeLegacy = buildApeLegacyBytes(sampleRate = 44_100, formatFlags = 0x08)
        assertEquals(
            ParsedHeaderInfo(codec = "APE", sampleRate = 44_100, bitDepth = 24),
            AudioSpecsHelper.parseApeHeaderInfo(ByteArrayInputStream(apeLegacy)),
        )

        val apeBadRate = buildApeLegacyBytes(sampleRate = 0, formatFlags = 0)
        assertNull(AudioSpecsHelper.parseApeHeaderInfo(ByteArrayInputStream(apeBadRate)))
    }

    // ═══ DSD (DSF & DFF) Parser Tests ═══
    @Test
    fun parseDsdHeader_parsesDsfAndDsd1024AndDffViaChannelWithLargePreChunk() {
        val dsf64 = buildDsfBytes(sampleRate = 2_822_400)
        assertEquals("DSD64 • 1-bit/2.8 MHz", AudioSpecsHelper.parseDsdHeader(ByteArrayInputStream(dsf64)))

        val dsf1024 = buildDsfBytes(sampleRate = 45_158_400)
        assertEquals("DSD1024 • 1-bit/45.2 MHz", AudioSpecsHelper.parseDsdHeader(ByteArrayInputStream(dsf1024)))

        val dffWithLargeId3 = buildDffBytes(sampleRate = 11_289_600, leadingId3Size = 600_000)
        withTempFileChannel(dffWithLargeId3) { ch ->
            assertEquals("DSD256 • 1-bit/11.3 MHz", AudioSpecsHelper.parseDsdFromChannel(ch))
        }
    }

    // ═══ MP4 / ALAC Parser Tests ═══
    @Test
    fun parseMp4AlacFromChannel_parsesV0AndQuickTimeV1AndRejectsNonAlacAndCorrupt() {
        val mp4V0 = buildMp4AlacBytes(sampleRate = 96_000, bitDepth = 24, sampleEntryVersion = 0)
        withTempFileChannel(mp4V0) { ch ->
            assertEquals(
                ParsedHeaderInfo(codec = "ALAC", sampleRate = 96_000, bitDepth = 24),
                AudioSpecsHelper.parseMp4AlacFromChannel(ch),
            )
        }

        val mp4V1 = buildMp4AlacBytes(sampleRate = 44_100, bitDepth = 16, sampleEntryVersion = 1)
        withTempFileChannel(mp4V1) { ch ->
            assertEquals(
                ParsedHeaderInfo(codec = "ALAC", sampleRate = 44_100, bitDepth = 16),
                AudioSpecsHelper.parseMp4AlacFromChannel(ch),
            )
        }

        val mp4Aac = buildMp4NonAlacBytes(entryType = "mp4a")
        withTempFileChannel(mp4Aac) { ch ->
            assertNull(AudioSpecsHelper.parseMp4AlacFromChannel(ch))
        }

        val corrupt = byteArrayOf(0, 0, 0, 2, 'm'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte())
        withTempFileChannel(corrupt) { ch ->
            assertNull(AudioSpecsHelper.parseMp4AlacFromChannel(ch))
        }
    }

    // ═══ Quality Badge, Strict HR & Formatting Regression Tests ═══
    @Test
    fun strictHiResAndBadgeClassification_rejectsLossyAndAmbiguousM4a() {
        assertFalse(AudioSpecsHelper.isHiRes("MP3 • 24-bit/96 kHz"))
        assertFalse(AudioSpecsHelper.isHiRes("AAC • 256 kbps • 96 kHz"))
        assertFalse(AudioSpecsHelper.isHiRes("OPUS • 160 kbps • 96 kHz"))
        assertTrue(AudioSpecsHelper.isHiRes("24-bit/96 kHz"))
        assertTrue(AudioSpecsHelper.isHiRes("WAV • 32-bit float/48 kHz"))
        assertTrue(AudioSpecsHelper.isHiRes("FLAC • 16-bit/88,2 kHz"))

        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge(
                codec = "",
                sampleRate = 0,
                bitDepth = 0,
                path = "/music/track.m4a",
                cachedSpecs = "AAC • 256 kbps • 96 kHz",
            ),
        )
        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge(
                codec = "",
                sampleRate = 96_000,
                bitDepth = 24,
                path = "/music/unscanned.m4a",
            ),
        )
        assertEquals(
            SongQualityBadge.HI_RES,
            AudioSpecsHelper.resolveSongQualityBadge(
                codec = "",
                sampleRate = 0,
                bitDepth = 0,
                path = "/music/alac.m4a",
                cachedSpecs = "ALAC • 24-bit/96 kHz",
            ),
        )
        assertNull(
            AudioSpecsHelper.resolveSongQualityBadge(
                codec = "",
                sampleRate = 96_000,
                bitDepth = 24,
                path = "/music/album.flac/track_without_extension",
            ),
        )
    }

    @Test
    fun inferFastSourceAudioFormat_requiresAsyncProbeFor32BitWavPackAndPcmAndM4a() {
        val (wv32, wv32Exact) = AudioSpecsHelper.inferFastSourceAudioFormat(
            uri = null,
            path = "/music/master.wv",
            persistedBitDepth = 32,
            persistedCodec = "WV",
        )
        assertTrue(wv32.isSourceLossless)
        assertEquals(32, wv32.sourceBitsPerSample)
        assertFalse(wv32Exact)

        val (wv24, wv24Exact) = AudioSpecsHelper.inferFastSourceAudioFormat(
            uri = null,
            path = "/music/master.wv",
            persistedBitDepth = 24,
            persistedCodec = "WV",
        )
        assertTrue(wv24.isSourceLossless)
        assertEquals(24, wv24.sourceBitsPerSample)
        assertTrue(wv24Exact)

        val (wav16, wav16Exact) = AudioSpecsHelper.inferFastSourceAudioFormat(
            uri = null,
            path = "/music/cd.wav",
            persistedBitDepth = 16,
            persistedCodec = "WAV",
        )
        assertTrue(wav16.isSourceLossless)
        assertFalse(wav16Exact)

        val (dsf, dsfExact) = AudioSpecsHelper.inferFastSourceAudioFormat(
            uri = null,
            path = "/music/sacd.dsf",
        )
        assertEquals(SourceAudioFormat(1, isSourceLossless = true, isSourceFloat = false), dsf)
        assertTrue(dsfExact)
    }

    @Test
    fun codecResolutionExtensionAndFormatting_handleAllEdgeCases() {
        assertEquals("WV", AudioSpecsHelper.resolveCodecName("audio/x-wavpack", "/music/song.wv"))
        assertEquals("WV", AudioSpecsHelper.resolveCodecName("audio/x-wavpack", ""))
        assertEquals("WAV", AudioSpecsHelper.resolveCodecName("audio/wav", "/music/song.wav"))
        assertEquals("APE", AudioSpecsHelper.resolveCodecName("audio/x-monkeys-audio", ""))
        assertEquals("EAC3", AudioSpecsHelper.resolveCodecName("audio/eac3", ""))
        assertEquals("WMA", AudioSpecsHelper.resolveCodecName("audio/x-ms-wma", ""))

        assertEquals("", AudioSpecsHelper.extractExtensionLowerFast("/music/album.flac/track_no_ext"))
        assertEquals("", AudioSpecsHelper.extractExtensionLowerFast("/music/.hidden"))
        assertEquals("flac", AudioSpecsHelper.extractExtensionLowerFast("/music/album.v1/track.FLAC  "))
        assertEquals("wav", AudioSpecsHelper.extractExtensionLowerFast("C:\\Music\\track.WAV"))

        assertEquals("FLAC • 24-bit/96 kHz", AudioSpecsHelper.formatAudioSpecs("FLAC", 96_000, 24, 0, isFloat = true))
        assertEquals("WAV • 32-bit float/48 kHz", AudioSpecsHelper.formatAudioSpecs("WAV", 48_000, 32, 0, isFloat = true))
        assertEquals("WV • 32-bit float/96 kHz", AudioSpecsHelper.formatAudioSpecs("WV", 96_000, 32, 0, isFloat = true))
        assertEquals("MP3 • 44.1 kHz", AudioSpecsHelper.formatAudioSpecs("MP3", 44_100, 0, bitrate = 500))
        assertEquals("MP3 • 320 kbps • 44.1 kHz", AudioSpecsHelper.formatAudioSpecs("MP3", 44_100, 0, bitrate = 320_000))
        assertEquals("DSD1024 • 1-bit/45.2 MHz", AudioSpecsHelper.formatAudioSpecs("DSD", 45_158_400, 1, 0))

        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("22.1 kHz", AudioSpecsHelper.formatKhz(22_050))
            assertEquals("", AudioSpecsHelper.formatKhz(10))
            assertEquals("", AudioSpecsHelper.formatKhz(-44_100))
            assertEquals("", AudioSpecsHelper.formatMhz(10_000))
            assertEquals("45.2 MHz", AudioSpecsHelper.formatMhz(45_158_400))
        } finally {
            Locale.setDefault(prev)
        }
    }

    // ═══ Synthetic Binary Builders ═══
    private fun withTempFileChannel(bytes: ByteArray, block: (java.nio.channels.FileChannel) -> Unit) {
        val temp = File.createTempFile("playdepth_specs_test_", ".bin")
        try {
            temp.writeBytes(bytes)
            FileInputStream(temp).use { fis ->
                assertNotNull(fis.channel)
                block(fis.channel)
            }
        } finally {
            temp.delete()
        }
    }

    private fun buildId3v2Prefix(major: Int, hasFooter: Boolean, payloadBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.US_ASCII))
        out.write(major)
        out.write(0)
        out.write(if (hasFooter) 0x10 else 0x00)
        out.write((payloadBytes ushr 21) and 0x7F)
        out.write((payloadBytes ushr 14) and 0x7F)
        out.write((payloadBytes ushr 7) and 0x7F)
        out.write(payloadBytes and 0x7F)
        out.write(ByteArray(payloadBytes))
        if (hasFooter) {
            out.write("3DI".toByteArray(Charsets.US_ASCII))
            out.write(ByteArray(7))
        }
        return out.toByteArray()
    }

    private fun buildFlacBytes(sampleRate: Int, bitDepth: Int, blockType: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(0x80 or (blockType and 0x7F))
        out.write(0)
        out.write(0)
        out.write(34)
        val payload = ByteArray(34)
        val packed = (sampleRate.toLong() shl 44) or (1L shl 41) or (((bitDepth - 1).toLong() and 0x1FL) shl 36)
        for (i in 0..7) {
            payload[10 + i] = ((packed ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
        out.write(payload)
        return out.toByteArray()
    }

    private fun buildWavFmtChunk(audioFormat: Int, sampleRate: Int, bitsPerSample: Int): ByteArray {
        val bb = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(audioFormat.toShort())
        bb.putShort(2)
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 2 * (bitsPerSample / 8))
        bb.putShort((2 * (bitsPerSample / 8)).toShort())
        bb.putShort(bitsPerSample.toShort())
        return bb.array()
    }

    private fun buildWavBytes(audioFormat: Int, sampleRate: Int, bitsPerSample: Int): ByteArray {
        val fmt = buildWavFmtChunk(audioFormat, sampleRate, bitsPerSample)
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeLe32(out, 4 + 8 + fmt.size)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeLe32(out, fmt.size)
        out.write(fmt)
        return out.toByteArray()
    }

    private fun buildWavExtensibleBytes(
        sampleRate: Int,
        containerBits: Int,
        validBits: Int,
        subFormatTag: Int,
    ): ByteArray {
        val bb = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(0xFFFE.toShort())
        bb.putShort(2)
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 2 * (containerBits / 8))
        bb.putShort((2 * (containerBits / 8)).toShort())
        bb.putShort(containerBits.toShort())
        bb.putShort(22)
        bb.putShort(validBits.toShort())
        bb.putInt(3)
        bb.putShort(subFormatTag.toShort())
        val fmt = bb.array()
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeLe32(out, 4 + 8 + fmt.size)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeLe32(out, fmt.size)
        out.write(fmt)
        return out.toByteArray()
    }

    private fun buildWavPackBytes(
        bytesPerSampleMinus1: Int,
        srIndex: Int,
        isFloat: Boolean,
        isDsd: Boolean,
    ): ByteArray {
        val bb = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("wvpk".toByteArray(Charsets.US_ASCII))
        bb.putInt(24)
        bb.putShort(0x0410)
        bb.put(0)
        bb.put(0)
        bb.putInt(1000)
        bb.putInt(0)
        bb.putInt(1000)
        var flags = (bytesPerSampleMinus1 and 0x03) or ((srIndex and 0x0F) shl 23)
        if (isFloat) flags = flags or 0x80
        if (isDsd) flags = flags or Int.MIN_VALUE
        bb.putInt(flags)
        bb.putInt(0)
        return bb.array()
    }

    private fun buildApeNewBytes(sampleRate: Int, bitDepth: Int): ByteArray {
        val descriptor = ByteBuffer.allocate(52).order(ByteOrder.LITTLE_ENDIAN)
        descriptor.put("MAC ".toByteArray(Charsets.US_ASCII))
        descriptor.putShort(3990)
        descriptor.putShort(0)
        descriptor.putInt(52)
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        header.position(16)
        header.putShort(bitDepth.toShort())
        header.putShort(2)
        header.putInt(sampleRate)
        return descriptor.array() + header.array()
    }

    private fun buildApeLegacyBytes(sampleRate: Int, formatFlags: Int): ByteArray {
        val bb = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("MAC ".toByteArray(Charsets.US_ASCII))
        bb.putShort(3970)
        bb.putShort(2000)
        bb.putShort(formatFlags.toShort())
        bb.putShort(2)
        bb.putInt(sampleRate)
        return bb.array()
    }

    private fun buildDsfBytes(sampleRate: Int): ByteArray {
        val bb = ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("DSD ".toByteArray(Charsets.US_ASCII))
        bb.putLong(28L)
        bb.putLong(80L)
        bb.putLong(0L)
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putLong(52L)
        bb.putInt(1)
        bb.putInt(0)
        bb.putInt(2)
        bb.putInt(2)
        bb.putInt(sampleRate)
        return bb.array()
    }

    private fun buildDffBytes(sampleRate: Int, leadingId3Size: Int): ByteArray {
        val fsChunk = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
            put("FS  ".toByteArray(Charsets.US_ASCII))
            putLong(4L)
            putInt(sampleRate)
        }.array()
        val propPayload = "SND ".toByteArray(Charsets.US_ASCII) + fsChunk
        val propChunk = ByteBuffer.allocate(12 + propPayload.size).order(ByteOrder.BIG_ENDIAN).apply {
            put("PROP".toByteArray(Charsets.US_ASCII))
            putLong(propPayload.size.toLong())
            put(propPayload)
        }.array()
        val id3Chunk = ByteBuffer.allocate(12 + leadingId3Size).order(ByteOrder.BIG_ENDIAN).apply {
            put("ID3 ".toByteArray(Charsets.US_ASCII))
            putLong(leadingId3Size.toLong())
            put(ByteArray(leadingId3Size))
        }.array()
        val body = id3Chunk + propChunk
        return ByteBuffer.allocate(16 + body.size).order(ByteOrder.BIG_ENDIAN).apply {
            put("FRM8".toByteArray(Charsets.US_ASCII))
            putLong((4 + body.size).toLong())
            put("DSD ".toByteArray(Charsets.US_ASCII))
            put(body)
        }.array()
    }

    private fun buildMp4AlacBytes(sampleRate: Int, bitDepth: Int, sampleEntryVersion: Int): ByteArray {
        val config = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(4096)
            put(0)
            put(bitDepth.toByte())
            put(40)
            put(10)
            put(14)
            put(2)
            putShort(255)
            putInt(0)
            putInt(0)
            putInt(sampleRate)
        }.array()
        val childAlacBox = wrapMp4Box("alac", ByteArray(4) + config)
        val headerSize = if (sampleEntryVersion == 1) 44 else 28
        val entryHeader = ByteArray(headerSize)
        entryHeader[8] = ((sampleEntryVersion ushr 8) and 0xFF).toByte()
        entryHeader[9] = (sampleEntryVersion and 0xFF).toByte()
        val alacEntry = wrapMp4Box("alac", entryHeader + childAlacBox)
        val stsdPayload = ByteBuffer.allocate(8 + alacEntry.size).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0)
            putInt(1)
            put(alacEntry)
        }.array()
        val stsd = wrapMp4Box("stsd", stsdPayload)
        val stbl = wrapMp4Box("stbl", stsd)
        val minf = wrapMp4Box("minf", stbl)
        val mdia = wrapMp4Box("mdia", minf)
        val trak = wrapMp4Box("trak", mdia)
        val moov = wrapMp4Box("moov", trak)
        val ftyp = wrapMp4Box("ftyp", "M4A ".toByteArray(Charsets.US_ASCII))
        return ftyp + moov
    }

    private fun buildMp4NonAlacBytes(entryType: String): ByteArray {
        val entry = wrapMp4Box(entryType, ByteArray(28))
        val stsdPayload = ByteBuffer.allocate(8 + entry.size).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(0)
            putInt(1)
            put(entry)
        }.array()
        val moov = wrapMp4Box("moov", wrapMp4Box("trak", wrapMp4Box("mdia", wrapMp4Box("minf", wrapMp4Box("stbl", wrapMp4Box("stsd", stsdPayload))))))
        return wrapMp4Box("ftyp", "M4A ".toByteArray(Charsets.US_ASCII)) + moov
    }

    private fun wrapMp4Box(type: String, payload: ByteArray): ByteArray {
        val bb = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(8 + payload.size)
        bb.put(type.toByteArray(Charsets.ISO_8859_1))
        bb.put(payload)
        return bb.array()
    }

    private fun writeLe32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
