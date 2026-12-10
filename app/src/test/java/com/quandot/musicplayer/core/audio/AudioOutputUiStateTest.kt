/**
 * AudioOutputUiStateTest — Unit tests for USB DAC UI route, badge, DSP stage, and format projection.
 *
 * @remarks
 * Verifies [buildAudioOutputUiState] across disconnected/standby states, bit-perfect PCM,
 * software-attenuated Direct PCM, Native DSD, DoP, DSD-to-PCM fallback, and DSP stage badge
 * priority without touching Android runtime or native `.so` bindings.
 *
 * @see buildAudioOutputUiState
 */
package com.quandot.musicplayer.core.audio

// External SDK / Jetpack / third-party libraries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Internal modules




// ═══ Unit Tests ═══
class AudioOutputUiStateTest {

    @Test
    fun buildAudioOutputUiState_marksIdleAndDisabledStatesAsNotDirectStreaming() {
        val readyState = UsbDacState(
            status = UsbDacStatus.READY,
            directEnabled = true,
            activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT,
            activeSampleRate = 96_000,
            activeBitDepth = 24,
        )
        val readyUi = buildAudioOutputUiState("FLAC • 24-bit/96 kHz", readyState)
        assertFalse(readyUi.isDirectStreaming)
        assertFalse(readyUi.isBitExactRoute)
        assertEquals("", readyUi.audioPathBadge)
        assertEquals("", readyUi.wireFormatLabel)
        assertTrue(readyUi.activeDspStages.isEmpty())

        val disabledUi = buildAudioOutputUiState(
            "FLAC • 24-bit/96 kHz",
            readyState.copy(status = UsbDacStatus.STREAMING, directEnabled = false),
        )
        assertFalse(disabledUi.isDirectStreaming)
        assertEquals("", disabledUi.audioPathBadge)
    }

    @Test
    fun buildAudioOutputUiState_identifiesBitPerfectPcmAndSoftwareVolumeFallback() {
        val bitExact = buildAudioOutputUiState(
            sourceSpecs = "FLAC • 24-bit/96 kHz",
            dac = UsbDacState(
                status = UsbDacStatus.STREAMING,
                directEnabled = true,
                uacVersion = UsbDacNative.UAC_VERSION_2_0,
                softwareVolumeBypassed = true,
                activeSampleRate = 96_000,
                activeBitDepth = 24,
                activeChannels = 2,
                activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT,
                activeDspFlags = UsbDacNative.DSP_FLAG_NONE,
            ),
        )
        assertTrue(bitExact.isDirectStreaming)
        assertTrue(bitExact.isBitExactRoute)
        assertTrue(bitExact.softwareVolumeBypassed)
        assertEquals("UAC 2.0", bitExact.uacVersionLabel)
        assertEquals("Bit-Perfect", bitExact.audioPathBadge)
        assertEquals("96 kHz/24-bit", bitExact.wireFormatLabel)
        assertTrue(bitExact.activeDspStages.isEmpty())

        val swAttenuated = buildAudioOutputUiState(
            sourceSpecs = "FLAC • 24-bit/96 kHz",
            dac = UsbDacState(
                status = UsbDacStatus.STREAMING,
                directEnabled = true,
                softwareVolumeBypassed = true,
                activeSampleRate = 96_000,
                activeBitDepth = 24,
                activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT,
                activeDspFlags = UsbDacNative.DSP_FLAG_SW_VOLUME,
            ),
        )
        assertTrue(swAttenuated.isDirectStreaming)
        assertFalse(swAttenuated.isBitExactRoute)
        assertFalse(swAttenuated.softwareVolumeBypassed)
        assertEquals("Direct PCM", swAttenuated.audioPathBadge)
        assertEquals(listOf(ActiveDspStage.SW_VOLUME), swAttenuated.activeDspStages)
    }

    @Test
    fun buildAudioOutputUiState_formatsNativeDsdAndDopWhilePausedOrStreaming() {
        val nativeDsdUi = buildAudioOutputUiState(
            sourceSpecs = "DSD128 • 1-bit/5.6 MHz",
            dac = UsbDacState(
                status = UsbDacStatus.PAUSED,
                directEnabled = true,
                uacVersion = UsbDacNative.UAC_VERSION_3_0,
                inputSampleRate = 5_644_800,
                activeSampleRate = 176_400,
                activeBitDepth = 32,
                activeChannels = 2,
                activeOutputMode = UsbDacNative.OUTPUT_MODE_NATIVE_DSD,
                activeDspFlags = UsbDacNative.DSP_FLAG_NONE,
            ),
        )
        assertTrue(nativeDsdUi.isDirectStreaming)
        assertTrue(nativeDsdUi.isBitExactRoute)
        assertEquals("UAC 3.0", nativeDsdUi.uacVersionLabel)
        assertEquals("Native DSD", nativeDsdUi.audioPathBadge)
        assertEquals("1-bit/5.6 MHz", nativeDsdUi.wireFormatLabel)

        val dopUi = buildAudioOutputUiState(
            sourceSpecs = "DSD64 • 1-bit/2.8 MHz",
            dac = UsbDacState(
                status = UsbDacStatus.STREAMING,
                directEnabled = true,
                uacVersion = UsbDacNative.UAC_VERSION_1_0,
                inputSampleRate = 2_822_400,
                activeSampleRate = 176_400,
                activeBitDepth = 24,
                activeChannels = 2,
                activeOutputMode = UsbDacNative.OUTPUT_MODE_DOP,
                activeDspFlags = UsbDacNative.DSP_FLAG_DOP_PACKING,
            ),
        )
        assertTrue(dopUi.isBitExactRoute)
        assertEquals("UAC 1.0", dopUi.uacVersionLabel)
        assertEquals("DoP", dopUi.audioPathBadge)
        assertEquals("176.4 kHz/24-bit", dopUi.wireFormatLabel)
    }

    @Test
    fun buildAudioOutputUiState_ordersFallbackBadgesByStrictPriority() {
        val dsdToPcmUi = buildAudioOutputUiState(
            sourceSpecs = "DSD64 • 1-bit/2.8 MHz",
            dac = UsbDacState(
                status = UsbDacStatus.STREAMING,
                directEnabled = true,
                activeSampleRate = 176_400,
                activeBitDepth = 32,
                activeOutputMode = UsbDacNative.OUTPUT_MODE_DSD_TO_PCM,
                activeDspFlags = UsbDacNative.DSP_FLAG_DSD_TO_PCM or
                    UsbDacNative.DSP_FLAG_RESAMPLER or
                    UsbDacNative.DSP_FLAG_DITHER_TPDF,
            ),
        )
        assertFalse(dsdToPcmUi.isBitExactRoute)
        assertEquals("DSD to PCM", dsdToPcmUi.audioPathBadge)
        assertEquals(
            listOf(ActiveDspStage.DSD_TO_PCM, ActiveDspStage.RESAMPLED, ActiveDspStage.DITHERED),
            dsdToPcmUi.activeDspStages,
        )

        val resampledUi = buildAudioOutputUiState(
            sourceSpecs = "FLAC • 24-bit/192 kHz",
            dac = UsbDacState(
                status = UsbDacStatus.STREAMING,
                directEnabled = true,
                activeSampleRate = 48_000,
                activeBitDepth = 16,
                activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_DSP,
                activeDspFlags = UsbDacNative.DSP_FLAG_RESAMPLER or UsbDacNative.DSP_FLAG_DITHER_TPDF,
            ),
        )
        assertEquals("Resampled", resampledUi.audioPathBadge)

        val ditheredUi = buildAudioOutputUiState(
            sourceSpecs = "FLAC • 24-bit/48 kHz",
            dac = UsbDacState(
                status = UsbDacStatus.STREAMING,
                directEnabled = true,
                activeSampleRate = 48_000,
                activeBitDepth = 16,
                activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_DSP,
                activeDspFlags = UsbDacNative.DSP_FLAG_DITHER_TPDF,
            ),
        )
        assertEquals("Dithered", ditheredUi.audioPathBadge)
    }
}
