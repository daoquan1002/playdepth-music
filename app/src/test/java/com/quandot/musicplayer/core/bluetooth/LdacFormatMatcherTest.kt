package com.quandot.musicplayer.core.bluetooth

import com.quandot.musicplayer.core.bluetooth.matcher.LdacFormatMatcher
import com.quandot.musicplayer.core.bluetooth.model.BitDepthMatchPolicy
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecCapability
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BtBitsPerSample
import com.quandot.musicplayer.core.bluetooth.model.BtChannelMode
import com.quandot.musicplayer.core.bluetooth.model.BtCodecType
import com.quandot.musicplayer.core.bluetooth.model.BtSampleRate
import com.quandot.musicplayer.core.bluetooth.model.BtSourceAudioFormat
import com.quandot.musicplayer.core.bluetooth.model.CodecSwitchRequest
import com.quandot.musicplayer.core.bluetooth.model.LdacAutoMatchSettings
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LdacFormatMatcherTest {

    private val fullLdacCap = BluetoothCodecCapability(
        codecType = BtCodecType.LDAC,
        sampleRates = setOf(
            BtSampleRate.HZ_44100,
            BtSampleRate.HZ_48000,
            BtSampleRate.HZ_88200,
            BtSampleRate.HZ_96000,
        ),
        bitsPerSample = setOf(
            BtBitsPerSample.BITS_16,
            BtBitsPerSample.BITS_24,
            BtBitsPerSample.BITS_32,
        ),
        channelModes = setOf(BtChannelMode.MONO, BtChannelMode.STEREO),
    )

    private val only48kCap = fullLdacCap.copy(
        sampleRates = setOf(BtSampleRate.HZ_48000),
        bitsPerSample = setOf(BtBitsPerSample.BITS_16, BtBitsPerSample.BITS_24),
    )

    @Test
    fun `sample rate matches family multiples accurately`() {
        assertEquals(BtSampleRate.HZ_44100, LdacFormatMatcher.matchSampleRate(44_100, fullLdacCap.sampleRates))
        assertEquals(BtSampleRate.HZ_48000, LdacFormatMatcher.matchSampleRate(48_000, fullLdacCap.sampleRates))
        assertEquals(BtSampleRate.HZ_88200, LdacFormatMatcher.matchSampleRate(88_200, fullLdacCap.sampleRates))
        assertEquals(BtSampleRate.HZ_96000, LdacFormatMatcher.matchSampleRate(96_000, fullLdacCap.sampleRates))
        assertEquals(BtSampleRate.HZ_88200, LdacFormatMatcher.matchSampleRate(176_400, fullLdacCap.sampleRates))
        assertEquals(BtSampleRate.HZ_96000, LdacFormatMatcher.matchSampleRate(192_000, fullLdacCap.sampleRates))
    }

    @Test
    fun `48kHz-only headset clamps every source rate to 48kHz`() {
        for (srcRate in listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)) {
            assertEquals(BtSampleRate.HZ_48000, LdacFormatMatcher.matchSampleRate(srcRate, only48kCap.sampleRates))
        }
    }

    @Test
    fun `bit depth policies handle 16 24 and 32-bit float sources`() {
        val bits = fullLdacCap.bitsPerSample

        assertEquals(BtBitsPerSample.BITS_16, LdacFormatMatcher.matchBitDepth(16, BitDepthMatchPolicy.EXACT, bits))
        assertEquals(BtBitsPerSample.BITS_24, LdacFormatMatcher.matchBitDepth(24, BitDepthMatchPolicy.EXACT, bits))
        assertEquals(BtBitsPerSample.BITS_32, LdacFormatMatcher.matchBitDepth(32, BitDepthMatchPolicy.EXACT, bits))

        assertEquals(BtBitsPerSample.BITS_16, LdacFormatMatcher.matchBitDepth(16, BitDepthMatchPolicy.CAP_AT_24_BIT, bits))
        assertEquals(BtBitsPerSample.BITS_24, LdacFormatMatcher.matchBitDepth(24, BitDepthMatchPolicy.CAP_AT_24_BIT, bits))
        assertEquals(BtBitsPerSample.BITS_24, LdacFormatMatcher.matchBitDepth(32, BitDepthMatchPolicy.CAP_AT_24_BIT, bits))

        assertEquals(BtBitsPerSample.BITS_32, LdacFormatMatcher.matchBitDepth(16, BitDepthMatchPolicy.MINIMUM_32_BIT, bits))
        assertEquals(BtBitsPerSample.BITS_32, LdacFormatMatcher.matchBitDepth(24, BitDepthMatchPolicy.MINIMUM_32_BIT, bits))
        assertEquals(BtBitsPerSample.BITS_32, LdacFormatMatcher.matchBitDepth(32, BitDepthMatchPolicy.MINIMUM_32_BIT, bits))
        assertEquals(BtBitsPerSample.BITS_24, LdacFormatMatcher.matchBitDepth(16, BitDepthMatchPolicy.MINIMUM_32_BIT, only48kCap.bitsPerSample))

        assertEquals(BtBitsPerSample.BITS_24, LdacFormatMatcher.matchBitDepth(32, BitDepthMatchPolicy.EXACT, only48kCap.bitsPerSample))
    }

    @Test
    fun `isAlreadyMatched compares codec rate bits channel and LDAC quality`() {
        val current = BluetoothCodecConfigSnapshot(
            codecType = BtCodecType.LDAC,
            sampleRate = BtSampleRate.HZ_96000,
            bitsPerSample = BtBitsPerSample.BITS_24,
            channelMode = BtChannelMode.STEREO,
            ldacQuality = LdacQuality.HIGH,
        )
        assertTrue(
            LdacFormatMatcher.isAlreadyMatched(
                current,
                CodecSwitchRequest(
                    codecType = BtCodecType.LDAC,
                    sampleRate = BtSampleRate.HZ_96000,
                    bitsPerSample = BtBitsPerSample.BITS_24,
                    channelMode = BtChannelMode.STEREO,
                    ldacQuality = LdacQuality.UNCHANGED,
                ),
            ),
        )
        assertFalse(
            LdacFormatMatcher.isAlreadyMatched(
                current,
                CodecSwitchRequest(
                    codecType = BtCodecType.LDAC,
                    sampleRate = BtSampleRate.HZ_44100,
                    bitsPerSample = BtBitsPerSample.BITS_24,
                    channelMode = BtChannelMode.STEREO,
                    ldacQuality = LdacQuality.HIGH,
                ),
            ),
        )
        assertFalse(
            LdacFormatMatcher.isAlreadyMatched(
                current,
                CodecSwitchRequest(
                    codecType = BtCodecType.LDAC,
                    sampleRate = BtSampleRate.HZ_96000,
                    bitsPerSample = BtBitsPerSample.BITS_24,
                    channelMode = BtChannelMode.STEREO,
                    ldacQuality = LdacQuality.MID,
                ),
            ),
        )
    }

    @Test
    fun `computeTargetRequest respects autoMatchEnabled and autoSwitchToLdac`() {
        val aacCurrent = BluetoothCodecConfigSnapshot(
            codecType = BtCodecType.AAC,
            sampleRate = BtSampleRate.HZ_44100,
            bitsPerSample = BtBitsPerSample.BITS_16,
            channelMode = BtChannelMode.STEREO,
        )
        val hiRes = BtSourceAudioFormat(sampleRateHz = 96_000, bitDepth = 24, channelCount = 2, isLossless = true)

        assertNull(
            LdacFormatMatcher.computeTargetRequest(
                hiRes,
                aacCurrent,
                listOf(fullLdacCap),
                LdacAutoMatchSettings(autoMatchEnabled = false),
            ),
        )
        assertNull(
            LdacFormatMatcher.computeTargetRequest(
                hiRes,
                aacCurrent,
                listOf(fullLdacCap),
                LdacAutoMatchSettings(autoMatchEnabled = true, autoSwitchToLdac = false),
            ),
        )

        val switchReq = LdacFormatMatcher.computeTargetRequest(
            hiRes,
            aacCurrent,
            listOf(fullLdacCap),
            LdacAutoMatchSettings(autoMatchEnabled = true, autoSwitchToLdac = true),
        )
        assertNotNull(switchReq)
        assertEquals(BtCodecType.LDAC, switchReq?.codecType)
        assertEquals(BtSampleRate.HZ_96000, switchReq?.sampleRate)
        assertEquals(BtBitsPerSample.BITS_24, switchReq?.bitsPerSample)
        assertEquals(BtChannelMode.STEREO, switchReq?.channelMode)
    }

    @Test
    fun `LHDC V5 matches 192kHz and auto-switches from AAC when headset supports LHDC`() {
        val lhdcV3Cap = BluetoothCodecCapability(
            codecType = BtCodecType.LHDC,
            sampleRates = setOf(BtSampleRate.HZ_44100, BtSampleRate.HZ_48000, BtSampleRate.HZ_96000),
            bitsPerSample = setOf(BtBitsPerSample.BITS_16, BtBitsPerSample.BITS_24),
            channelModes = setOf(BtChannelMode.STEREO),
            rawCodecType = 9,
            extendedCodecName = "LHDC V3",
        )
        val lhdcV5Cap = BluetoothCodecCapability(
            codecType = BtCodecType.LHDC,
            sampleRates = setOf(
                BtSampleRate.HZ_44100,
                BtSampleRate.HZ_48000,
                BtSampleRate.HZ_96000,
                BtSampleRate.HZ_192000,
            ),
            bitsPerSample = setOf(BtBitsPerSample.BITS_16, BtBitsPerSample.BITS_24),
            channelModes = setOf(BtChannelMode.STEREO),
            rawCodecType = 11,
            extendedCodecName = "LHDC V5",
        )
        val aacCurrent = BluetoothCodecConfigSnapshot(
            codecType = BtCodecType.AAC,
            sampleRate = BtSampleRate.HZ_44100,
            bitsPerSample = BtBitsPerSample.BITS_16,
            channelMode = BtChannelMode.STEREO,
        )
        val src192 = BtSourceAudioFormat(sampleRateHz = 192_000, bitDepth = 24, channelCount = 2, isLossless = true)

        val switchReq = LdacFormatMatcher.computeTargetRequest(
            source = src192,
            current = aacCurrent,
            capabilities = listOf(lhdcV3Cap, lhdcV5Cap),
            settings = LdacAutoMatchSettings(
                autoMatchEnabled = true,
                autoSwitchToLdac = true,
                preferredLdacQuality = LdacQuality.HIGH,
            ),
        )
        assertNotNull(switchReq)
        assertEquals(BtCodecType.LHDC, switchReq?.codecType)
        assertEquals(BtSampleRate.HZ_192000, switchReq?.sampleRate)
        assertEquals(BtBitsPerSample.BITS_24, switchReq?.bitsPerSample)
        assertEquals(LdacQuality.HIGH, switchReq?.ldacQuality)

        val built = LdacFormatMatcher.buildTargetConfig(aacCurrent, switchReq!!, listOf(lhdcV3Cap, lhdcV5Cap))
        assertEquals(11, built.rawCodecType)
        assertEquals("LHDC V5", built.extendedCodecName)
        assertEquals(0x8008L, built.codecSpecific1)
    }

    @Test
    fun `LHDC buildTargetConfig preserves active variant and codecSpecific2 to 4`() {
        val lhdcV3Cap = BluetoothCodecCapability(
            codecType = BtCodecType.LHDC,
            sampleRates = setOf(BtSampleRate.HZ_44100, BtSampleRate.HZ_48000, BtSampleRate.HZ_96000),
            bitsPerSample = setOf(BtBitsPerSample.BITS_16, BtBitsPerSample.BITS_24),
            channelModes = setOf(BtChannelMode.STEREO),
            rawCodecType = 9,
            extendedCodecName = "LHDC V3",
        )
        val lhdcV5Cap = lhdcV3Cap.copy(rawCodecType = 11, extendedCodecName = "LHDC V5")
        val currentV3 = BluetoothCodecConfigSnapshot(
            codecType = BtCodecType.LHDC,
            sampleRate = BtSampleRate.HZ_48000,
            bitsPerSample = BtBitsPerSample.BITS_24,
            channelMode = BtChannelMode.STEREO,
            ldacQuality = LdacQuality.MID,
            codecSpecific1 = 0xC006L,
            codecSpecific2 = 0x10L,
            codecSpecific3 = 0x20L,
            codecSpecific4 = 0x30L,
            rawCodecType = 9,
            extendedCodecName = "LHDC V3",
        )

        val built = LdacFormatMatcher.buildTargetConfig(
            current = currentV3,
            request = CodecSwitchRequest(
                codecType = BtCodecType.LHDC,
                sampleRate = BtSampleRate.HZ_96000,
                ldacQuality = LdacQuality.HIGH,
            ),
            capabilities = listOf(lhdcV3Cap, lhdcV5Cap),
        )
        assertEquals(9, built.rawCodecType)
        assertEquals("LHDC V3", built.extendedCodecName)
        assertEquals(0xC007L, built.codecSpecific1)
        assertEquals(0x10L, built.codecSpecific2)
        assertEquals(0x20L, built.codecSpecific3)
        assertEquals(0x30L, built.codecSpecific4)
    }
}
