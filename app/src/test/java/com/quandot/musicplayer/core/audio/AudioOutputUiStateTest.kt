/** AudioOutputUiStateTest — Unit tests for USB DAC UI route, badge, DSP stage, and format projection. */
package com.quandot.musicplayer.core.audio

import android.media.AudioDeviceInfo
import android.os.Build
import com.quandot.musicplayer.core.model.EqMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
        assertNotDirectStreaming(buildAudioOutputUiState("FLAC • 24-bit/96 kHz", readyState))

        assertNotDirectStreaming(
            buildAudioOutputUiState(
                "FLAC • 24-bit/96 kHz",
                readyState.copy(status = UsbDacStatus.STREAMING, directEnabled = false),
            ),
        )
    }

    private fun assertNotDirectStreaming(ui: AudioOutputUiState) {
        assertFalse(ui.isDirectStreaming)
        assertFalse(ui.isBitExactRoute)
        assertEquals("", ui.audioPathBadge)
        assertEquals("", ui.wireFormatLabel)
        assertTrue(ui.activeDspStages.isEmpty())
    }

    @Test
    fun buildAudioOutputUiState_identifiesBitPerfectPcmAndSoftwareVolumeFallback() {
        with(
            buildAudioOutputUiState(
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
            ),
        ) {
            assertTrue(isDirectStreaming)
            assertTrue(isBitExactRoute)
            assertTrue(softwareVolumeBypassed)
            assertEquals("UAC 2.0", uacVersionLabel)
            assertEquals("Bit-Perfect", audioPathBadge)
            assertEquals("24-bit/96 kHz", wireFormatLabel)
            assertTrue(activeDspStages.isEmpty())
        }

        with(
            buildAudioOutputUiState(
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
            ),
        ) {
            assertTrue(isDirectStreaming)
            assertFalse(isBitExactRoute)
            assertFalse(softwareVolumeBypassed)
            assertEquals("Direct PCM", audioPathBadge)
            assertEquals(listOf(ActiveDspStage.SW_VOLUME), activeDspStages)
        }
    }

    @Test
    fun buildAudioOutputUiState_formatsNativeDsdAndDopWhilePausedOrStreaming() {
        with(
            buildAudioOutputUiState(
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
            ),
        ) {
            assertTrue(isDirectStreaming)
            assertTrue(isBitExactRoute)
            assertEquals("UAC 3.0", uacVersionLabel)
            assertEquals("Native DSD", audioPathBadge)
            assertEquals("1-bit/5.6 MHz", wireFormatLabel)
        }

        with(
            buildAudioOutputUiState(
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
            ),
        ) {
            assertTrue(isBitExactRoute)
            assertEquals("UAC 1.0", uacVersionLabel)
            assertEquals("DoP", audioPathBadge)
            assertEquals("24-bit/176.4 kHz", wireFormatLabel)
        }
    }

    @Test
    fun buildAudioOutputUiState_ordersFallbackBadgesByStrictPriority() {
        with(
            buildAudioOutputUiState(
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
            ),
        ) {
            assertFalse(isBitExactRoute)
            assertEquals("DSD to PCM", audioPathBadge)
            assertEquals(
                listOf(ActiveDspStage.DSD_TO_PCM, ActiveDspStage.RESAMPLED, ActiveDspStage.DITHERED),
                activeDspStages,
            )
        }

        with(
            buildAudioOutputUiState(
                sourceSpecs = "FLAC • 24-bit/192 kHz",
                dac = UsbDacState(
                    status = UsbDacStatus.STREAMING,
                    directEnabled = true,
                    activeSampleRate = 48_000,
                    activeBitDepth = 16,
                    activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_DSP,
                    activeDspFlags = UsbDacNative.DSP_FLAG_RESAMPLER or UsbDacNative.DSP_FLAG_DITHER_TPDF,
                ),
            ),
        ) {
            assertEquals("Resampled", audioPathBadge)
        }

        with(
            buildAudioOutputUiState(
                sourceSpecs = "FLAC • 24-bit/48 kHz",
                dac = UsbDacState(
                    status = UsbDacStatus.STREAMING,
                    directEnabled = true,
                    activeSampleRate = 48_000,
                    activeBitDepth = 16,
                    activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_DSP,
                    activeDspFlags = UsbDacNative.DSP_FLAG_DITHER_TPDF,
                ),
            ),
        ) {
            assertEquals("Dithered", audioPathBadge)
        }
    }

    @Test
    fun buildAudioOutputUiState_surfacesAudiophileUserDspStagesAndClearsBitExact() {
        with(
            buildAudioOutputUiState(
                sourceSpecs = "FLAC • 24-bit/96 kHz",
                dac = UsbDacState(
                    status = UsbDacStatus.STREAMING,
                    directEnabled = true,
                    softwareVolumeBypassed = true,
                    activeSampleRate = 96_000,
                    activeBitDepth = 24,
                    activeChannels = 2,
                    activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_DSP,
                    activeDspFlags = UsbDacNative.DSP_FLAG_PEQ or
                        UsbDacNative.DSP_FLAG_CROSSFEED or
                        UsbDacNative.DSP_FLAG_LIMITER or
                        UsbDacNative.DSP_FLAG_DITHER_TPDF,
                ),
            ),
        ) {
            assertTrue(isDirectStreaming)
            assertFalse(isBitExactRoute)
            assertEquals("DSP", audioPathBadge)
            assertEquals(
                listOf(
                    ActiveDspStage.DITHERED,
                    ActiveDspStage.PEQ,
                    ActiveDspStage.CROSSFEED,
                    ActiveDspStage.LIMITER,
                ),
                activeDspStages,
            )
        }
    }

    @Test
    fun buildAudioOutputUiState_surfacesSurroundFlag() {
        val ui = buildAudioOutputUiState(
            sourceSpecs = "FLAC • 24-bit/48 kHz",
            dac = UsbDacState(
                status = UsbDacStatus.STREAMING,
                directEnabled = true,
                softwareVolumeBypassed = true,
                activeSampleRate = 48_000,
                activeBitDepth = 24,
                activeChannels = 2,
                activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_DSP,
                activeDspFlags = UsbDacNative.DSP_FLAG_SURROUND,
            ),
        )
        assertTrue(ui.isDirectStreaming)
        assertFalse(ui.isBitExactRoute)
        assertEquals("DSP", ui.audioPathBadge)
        assertEquals(listOf(ActiveDspStage.SURROUND), ui.activeDspStages)
    }

    @Test
    fun buildAudioOutputUiState_limiterAloneClearsBitExactAndReportsDspBadge() {
        val ui = buildAudioOutputUiState(
            sourceSpecs = "FLAC • 24-bit/96 kHz",
            dac = UsbDacState(
                status = UsbDacStatus.STREAMING,
                directEnabled = true,
                softwareVolumeBypassed = true,
                activeSampleRate = 96_000,
                activeBitDepth = 24,
                activeChannels = 2,
                activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT,
                activeDspFlags = UsbDacNative.DSP_FLAG_LIMITER,
            ),
        )
        assertTrue(ui.isDirectStreaming)
        assertFalse(ui.isBitExactRoute)
        assertEquals("DSP", ui.audioPathBadge)
        assertEquals(listOf(ActiveDspStage.LIMITER), ui.activeDspStages)
    }

    @Test
    fun buildAudioOutputUiState_preservesActiveEqModeForStatisticsDisplay() {
        val peqUi = buildAudioOutputUiState(
            sourceSpecs = "FLAC • 24-bit/96 kHz",
            dac = UsbDacState(
                status = UsbDacStatus.STREAMING,
                directEnabled = true,
                activeSampleRate = 96_000,
                activeBitDepth = 24,
                activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_DSP,
                activeDspFlags = UsbDacNative.DSP_FLAG_PEQ,
            ),
            activeEqMode = EqMode.PARAMETRIC,
        )
        assertEquals(EqMode.PARAMETRIC, peqUi.activeEqMode)
        assertEquals(listOf(ActiveDspStage.PEQ), peqUi.activeDspStages)
    }

    @Test
    fun resolveBluetoothRouteStatus_respectsRoutedDeviceAndUsbDirectAcrossApiLevels() {
        val mixedDevices = listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)

        val api33WiredRouted = resolveBluetoothRouteStatus(
            outputDeviceTypes = mixedDevices,
            routedDeviceTypes = listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET),
            isUsbDirectReady = false,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
        )
        assertFalse(api33WiredRouted.isBluetoothOutputActive)
        assertFalse(api33WiredRouted.isStrictA2dpActive)

        val api33A2dpRouted = resolveBluetoothRouteStatus(
            outputDeviceTypes = mixedDevices,
            routedDeviceTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            isUsbDirectReady = false,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
        )
        assertTrue(api33A2dpRouted.isBluetoothOutputActive)
        assertTrue(api33A2dpRouted.isStrictA2dpActive)

        val api33BleAudioRouted = resolveBluetoothRouteStatus(
            outputDeviceTypes = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET),
            routedDeviceTypes = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET),
            isUsbDirectReady = false,
            sdkInt = Build.VERSION_CODES.TIRAMISU,
        )
        assertTrue(api33BleAudioRouted.isBluetoothOutputActive)
        assertFalse(api33BleAudioRouted.isStrictA2dpActive)

        val api31WiredWinsOverIdleA2dp = resolveBluetoothRouteStatus(
            outputDeviceTypes = mixedDevices,
            routedDeviceTypes = null,
            isUsbDirectReady = false,
            sdkInt = Build.VERSION_CODES.S,
        )
        assertFalse(api31WiredWinsOverIdleA2dp.isBluetoothOutputActive)
        assertFalse(api31WiredWinsOverIdleA2dp.isStrictA2dpActive)

        val usbDirectBypass = resolveBluetoothRouteStatus(
            outputDeviceTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            routedDeviceTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            isUsbDirectReady = true,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        )
        assertFalse(usbDirectBypass.isBluetoothOutputActive)
        assertFalse(usbDirectBypass.isStrictA2dpActive)
    }
}
