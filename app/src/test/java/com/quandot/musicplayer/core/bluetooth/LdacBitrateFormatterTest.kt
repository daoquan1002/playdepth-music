package com.quandot.musicplayer.core.bluetooth

import com.quandot.musicplayer.core.bluetooth.hiddenapi.LdacBitrateFormatter
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BtBitsPerSample
import com.quandot.musicplayer.core.bluetooth.model.BtChannelMode
import com.quandot.musicplayer.core.bluetooth.model.BtCodecType
import com.quandot.musicplayer.core.bluetooth.model.BtSampleRate
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality
import org.junit.Assert.assertEquals
import org.junit.Test

class LdacBitrateFormatterTest {

    @Test
    fun `44_1 and 88_2 family formats 909 606 303 and ABR`() {
        for (rate in listOf(BtSampleRate.HZ_44100, BtSampleRate.HZ_88200, BtSampleRate.HZ_176400)) {
            assertEquals("909 kbps", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.HIGH, rate))
            assertEquals("606 kbps", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.MID, rate))
            assertEquals("303 kbps", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.LOW, rate))
            assertEquals("Adaptive (ABR)", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.BEST_EFFORT, rate))
        }
    }

    @Test
    fun `48 and 96 family formats 990 660 330 and ABR`() {
        for (rate in listOf(BtSampleRate.HZ_48000, BtSampleRate.HZ_96000, BtSampleRate.HZ_192000)) {
            assertEquals("990 kbps", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.HIGH, rate))
            assertEquals("660 kbps", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.MID, rate))
            assertEquals("330 kbps", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.LOW, rate))
            assertEquals("Adaptive (ABR)", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.BEST_EFFORT, rate))
        }
    }

    @Test
    fun `unknown sample rate formats dual bitrate labels`() {
        assertEquals("990/909 kbps", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.HIGH, null))
        assertEquals("660/606 kbps", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.MID, null))
        assertEquals("330/303 kbps", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.LOW, null))
        assertEquals("Adaptive (ABR)", LdacBitrateFormatter.formatBitrateLabel(LdacQuality.BEST_EFFORT, null))
    }

    @Test
    fun `formatSummary includes family-accurate LDAC bitrate`() {
        val snap441 = BluetoothCodecConfigSnapshot(
            codecType = BtCodecType.LDAC,
            sampleRate = BtSampleRate.HZ_44100,
            bitsPerSample = BtBitsPerSample.BITS_16,
            channelMode = BtChannelMode.STEREO,
            ldacQuality = LdacQuality.MID,
        )
        assertEquals("LDAC • 44.1 kHz • 16-bit • Stereo • 606 kbps", LdacBitrateFormatter.formatSummary(snap441))

        val snap96 = snap441.copy(
            sampleRate = BtSampleRate.HZ_96000,
            bitsPerSample = BtBitsPerSample.BITS_24,
            ldacQuality = LdacQuality.HIGH,
        )
        assertEquals("LDAC • 96 kHz • 24-bit • Stereo • 990 kbps", LdacBitrateFormatter.formatSummary(snap96))
    }

    @Test
    fun `LHDC bitrate formatting supports V5 1000 kbps and V3 900 kbps`() {
        assertEquals(
            "1000 kbps",
            LdacBitrateFormatter.formatBitrateLabel(LdacQuality.HIGH, BtSampleRate.HZ_96000, BtCodecType.LHDC, "LHDC V5"),
        )
        assertEquals(
            "900 kbps",
            LdacBitrateFormatter.formatBitrateLabel(LdacQuality.HIGH, BtSampleRate.HZ_96000, BtCodecType.LHDC, "LHDC V3"),
        )
        assertEquals(
            "500 kbps",
            LdacBitrateFormatter.formatBitrateLabel(LdacQuality.MID, BtSampleRate.HZ_48000, BtCodecType.LHDC, "LHDC V5"),
        )
        assertEquals(
            "400 kbps",
            LdacBitrateFormatter.formatBitrateLabel(LdacQuality.LOW, BtSampleRate.HZ_48000, BtCodecType.LHDC, "LHDC V5"),
        )
        assertEquals(
            "Adaptive (ABR)",
            LdacBitrateFormatter.formatBitrateLabel(LdacQuality.BEST_EFFORT, BtSampleRate.HZ_48000, BtCodecType.LHDC, "LHDC V5"),
        )
    }

    @Test
    fun `formatConnectedCodecLine renders codec bit-rate channel and quality`() {
        val ldac = BluetoothCodecConfigSnapshot(
            codecType = BtCodecType.LDAC,
            sampleRate = BtSampleRate.HZ_96000,
            bitsPerSample = BtBitsPerSample.BITS_24,
            channelMode = BtChannelMode.STEREO,
            ldacQuality = LdacQuality.HIGH,
        )
        assertEquals("LDAC · 24-bit/96 kHz · Stereo · 990 kbps", LdacBitrateFormatter.formatConnectedCodecLine(ldac))

        val lhdc = BluetoothCodecConfigSnapshot(
            codecType = BtCodecType.LHDC,
            sampleRate = BtSampleRate.HZ_192000,
            bitsPerSample = BtBitsPerSample.BITS_24,
            channelMode = BtChannelMode.STEREO,
            ldacQuality = LdacQuality.HIGH,
            extendedCodecName = "LHDC V5",
        )
        assertEquals("LHDC V5 · 24-bit/192 kHz · Stereo · 1000 kbps", LdacBitrateFormatter.formatConnectedCodecLine(lhdc))

        val aac = BluetoothCodecConfigSnapshot(
            codecType = BtCodecType.AAC,
            sampleRate = BtSampleRate.HZ_44100,
            bitsPerSample = BtBitsPerSample.BITS_16,
            channelMode = BtChannelMode.STEREO,
        )
        assertEquals("AAC · 16-bit/44.1 kHz · Stereo", LdacBitrateFormatter.formatConnectedCodecLine(aac))
    }
}
