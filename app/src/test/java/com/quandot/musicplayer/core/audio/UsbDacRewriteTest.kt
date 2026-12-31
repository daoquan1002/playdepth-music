/** UsbDacRewriteTest — Comprehensive unit and regression tests for UsbDacManager and UsbDacAudioSink. */
@file:androidx.annotation.OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import android.media.AudioDeviceInfo
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import com.quandot.musicplayer.core.common.AppLogManager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

// ═══ Unit Tests ═══
class UsbDacRewriteTest {

    // ═══ UsbDacManager State & Sanitizer Tests ═══
    @Test
    fun usbDacState_toDisconnectedAndWithClearedStream_stripStaleMetricsAndCapabilities() {
        val streaming = UsbDacState(
            status = UsbDacStatus.STREAMING,
            deviceName = "Test DAC",
            devicePath = "/dev/bus/usb/001/002",
            vendorId = 0x1234,
            productId = 0x5678,
            uacVersion = UsbDacNative.UAC_VERSION_2_0,
            supportedSampleRates = listOf(44_100, 96_000, 192_000),
            supportedBitDepths = listOf(16, 24, 32),
            maxSupportedChannels = 8,
            supportsNativeDsd = true,
            supportsDop = true,
            maxDsdRate = 11_289_600,
            hasHardwareVolume = true,
            hardwareVolumeMinDb256 = -12_800,
            hardwareVolumeMaxDb256 = 0,
            hardwareVolumeResDb256 = 128,
            softwareVolumeBypassed = false,
            inputSampleRate = 96_000,
            inputBitDepth = 24,
            inputChannels = 2,
            inputEncoding = UsbDacNative.ENCODING_PCM_24BIT,
            activeSampleRate = 96_000,
            activeBitDepth = 24,
            activeChannels = 2,
            activeOutputMode = UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT,
            activeDspFlags = UsbDacNative.DSP_FLAG_PEQ,
            clockSyncMode = UsbDacNative.SYNC_MODE_ASYNC_FEEDBACK,
            feedbackLocked = true,
            clockDriftPpmX10 = 15,
            underrunCount = 3L,
            stallCount = 1L,
            maxStallMs = 12L,
            directEnabled = true,
            warmUpMs = 750,
            idleTimeoutSec = 30,
            volumeStep = 42,
            maxVolumeSteps = 100,
            isMuted = true,
            dsdMode = UsbDacNative.DSD_MODE_DOP,
            dsdGainCompensationDb = 3.0f,
            ditherEnabled = false,
            resamplerQuality = UsbDacNative.RESAMPLER_QUALITY_ULTRA,
            wakeLockHeld = true,
            keepAliveAudioEnabled = true,
            errorMessage = "stale err",
        )

        val readyCleared = streaming.withClearedStream(newStatus = UsbDacStatus.READY, clearCapabilities = false)
        assertEquals(UsbDacStatus.READY, readyCleared.status)
        assertEquals(0, readyCleared.activeSampleRate)
        assertEquals(0, readyCleared.inputSampleRate)
        assertEquals(UsbDacNative.OUTPUT_MODE_INACTIVE, readyCleared.activeOutputMode)
        assertEquals(UsbDacNative.DSP_FLAG_NONE, readyCleared.activeDspFlags)
        assertEquals(0L, readyCleared.underrunCount)
        assertEquals(listOf(44_100, 96_000, 192_000), readyCleared.supportedSampleRates)
        assertTrue(readyCleared.supportsNativeDsd)

        val detachedCleared = streaming.withClearedStream(newStatus = UsbDacStatus.READY, clearCapabilities = true)
        assertEquals(0, detachedCleared.uacVersion)
        assertTrue(detachedCleared.supportedSampleRates.isEmpty())
        assertTrue(detachedCleared.supportedBitDepths.isEmpty())
        assertEquals(2, detachedCleared.maxSupportedChannels)
        assertFalse(detachedCleared.supportsNativeDsd)
        assertFalse(detachedCleared.supportsDop)
        assertEquals(0, detachedCleared.maxDsdRate)
        assertFalse(detachedCleared.hasHardwareVolume)
        assertTrue(detachedCleared.softwareVolumeBypassed)
        assertFalse(detachedCleared.wakeLockHeld)
        assertNull(detachedCleared.errorMessage)

        val disconnected = streaming.toDisconnected()
        assertEquals(UsbDacStatus.DISCONNECTED, disconnected.status)
        assertEquals("", disconnected.deviceName)
        assertEquals(750, disconnected.warmUpMs)
        assertEquals(30, disconnected.idleTimeoutSec)
        assertEquals(42, disconnected.volumeStep)
        assertTrue(disconnected.isMuted)
        assertEquals(UsbDacNative.DSD_MODE_DOP, disconnected.dsdMode)
        assertEquals(3.0f, disconnected.dsdGainCompensationDb, 0.001f)
        assertFalse(disconnected.ditherEnabled)
        assertEquals(UsbDacNative.RESAMPLER_QUALITY_ULTRA, disconnected.resamplerQuality)
        assertTrue(disconnected.keepAliveAudioEnabled)
        assertFalse(disconnected.wakeLockHeld)
    }

    @Test
    fun managerSanitizers_clampAndValidateAllInputs() {
        assertEquals(20, sanitizeVolumeStepScale(20))
        assertEquals(40, sanitizeVolumeStepScale(40))
        assertEquals(50, sanitizeVolumeStepScale(50))
        assertEquals(100, sanitizeVolumeStepScale(100))
        assertEquals(100, sanitizeVolumeStepScale(77))
        assertEquals(100, sanitizeVolumeStepScale(-5))

        assertEquals(25, scaleVolumeStep(oldStep = 50, oldMax = 100, newMax = 50))
        assertEquals(10, scaleVolumeStep(oldStep = 25, oldMax = 50, newMax = 20))
        assertEquals(0, scaleVolumeStep(oldStep = -10, oldMax = 100, newMax = 40))
        assertEquals(40, scaleVolumeStep(oldStep = 999, oldMax = 100, newMax = 40))

        assertEquals(30, safeCapStepForScale(100))
        assertEquals(15, safeCapStepForScale(50))
        assertEquals(6, safeCapStepForScale(20))
        assertEquals(1, safeCapStepForScale(0))

        assertEquals(UsbDacNative.DSD_MODE_DOP, sanitizeDsdMode(UsbDacNative.DSD_MODE_DOP))
        assertEquals(UsbDacNative.DSD_MODE_AUTO, sanitizeDsdMode(999))

        assertEquals(UsbDacNative.RESAMPLER_QUALITY_ULTRA, sanitizeResamplerQuality(UsbDacNative.RESAMPLER_QUALITY_ULTRA))
        assertEquals(UsbDacNative.RESAMPLER_QUALITY_HIGH, sanitizeResamplerQuality(-1))

        assertEquals(6.0f, sanitizeDsdGainDb(Float.NaN), 0.001f)
        assertEquals(6.0f, sanitizeDsdGainDb(Float.POSITIVE_INFINITY), 0.001f)
        assertEquals(-6.0f, sanitizeDsdGainDb(-20.0f), 0.001f)
        assertEquals(12.0f, sanitizeDsdGainDb(24.0f), 0.001f)

        assertEquals("0d8c:0014", formatUsbVidPid(0x0D8C, 0x0014))
        assertEquals("FiiO KA17", formatUsbDeviceLabel("FiiO", "KA17", 0x2972, 0x0001))
        assertEquals("FiiO KA17", formatUsbDeviceLabel("FiiO", "FiiO KA17", 0x2972, 0x0001))
        assertEquals("USB Audio DAC (1234:ABCD)", formatUsbDeviceLabel(null, "  ", 0x1234, 0xABCD))

        assertEquals(120L, computePostStreamVolumeSyncDelayMs(500))
        assertEquals(80L, computePostStreamVolumeSyncDelayMs(100))
        assertEquals(120L, computePostStreamVolumeSyncDelayMs(0))

        assertEquals(10_000_000L, computeAdpfTargetDurationNs(false, 96_000, 24, UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT))
        assertEquals(2_000_000L, computeAdpfTargetDurationNs(true, 96_000, 16, UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT))
        assertEquals(2_000_000L, computeAdpfTargetDurationNs(true, 44_100, 24, UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT))
        assertEquals(2_000_000L, computeAdpfTargetDurationNs(true, 44_100, 16, UsbDacNative.OUTPUT_MODE_NATIVE_DSD))
        assertEquals(4_000_000L, computeAdpfTargetDurationNs(true, 44_100, 16, UsbDacNative.OUTPUT_MODE_PCM_BIT_PERFECT))

        assertTrue(shouldTreatSystemUsbPromptAsForeground(activityForeground = true, lastActivityPausedRealtimeMs = 0L, nowRealtimeMs = 5_000L))
        assertTrue(shouldTreatSystemUsbPromptAsForeground(activityForeground = false, lastActivityPausedRealtimeMs = 4_000L, nowRealtimeMs = 5_000L))
        assertFalse(shouldTreatSystemUsbPromptAsForeground(activityForeground = false, lastActivityPausedRealtimeMs = 1_000L, nowRealtimeMs = 5_000L))
        assertFalse(shouldTreatSystemUsbPromptAsForeground(activityForeground = false, lastActivityPausedRealtimeMs = 0L, nowRealtimeMs = 5_000L))
    }

    // ═══ Format Parsing, Float Restoration & DSD Mapping Tests ═══
    @Test
    fun parseFlacAndAlacBitsPerSample_handlesFramedAndRawInitData() {
        val flacFramed24 = ByteArray(42).apply {
            this[0] = 'f'.code.toByte()
            this[1] = 'L'.code.toByte()
            this[2] = 'a'.code.toByte()
            this[3] = 'C'.code.toByte()
            this[20] = 0x01
            this[21] = 0x70
        }
        assertEquals(24, parseFlacBitsPerSample(listOf(flacFramed24)))

        val flacRaw16 = ByteArray(34).apply {
            this[12] = 0x00
            this[13] = 0xF0.toByte()
        }
        assertEquals(16, parseFlacBitsPerSample(listOf(flacRaw16)))
        assertEquals(0, parseFlacBitsPerSample(listOf(ByteArray(10))))

        val alacWithHeader24 = ByteArray(28).apply {
            this[9] = 24.toByte()
        }
        assertEquals(24, parseAlacBitsPerSample(listOf(alacWithHeader24)))

        val alacRaw16 = ByteArray(24).apply {
            this[0] = 1
            this[5] = 16.toByte()
        }
        assertEquals(16, parseAlacBitsPerSample(listOf(alacRaw16)))
    }

    @Test
    fun resolveFloatRestorationAndDsdMapping_selectExactNativeEncodings() {
        assertEquals(
            UsbDacNative.ENCODING_PCM_16BIT to 16,
            resolveFloatRestorationTarget(SourceFormatHint(sourceBitsPerSample = 16, isSourceLossless = true)),
        )
        assertEquals(
            UsbDacNative.ENCODING_PCM_24BIT to 24,
            resolveFloatRestorationTarget(SourceFormatHint(sourceBitsPerSample = 24, isSourceLossless = true)),
        )
        assertEquals(
            UsbDacNative.ENCODING_PCM_32BIT to 32,
            resolveFloatRestorationTarget(SourceFormatHint(sourceBitsPerSample = 32, isSourceLossless = true)),
        )
        assertEquals(
            UsbDacNative.ENCODING_PCM_FLOAT to 32,
            resolveFloatRestorationTarget(SourceFormatHint(sourceBitsPerSample = 32, isSourceLossless = true, isSourceFloat = true)),
        )
        assertEquals(
            UsbDacNative.ENCODING_PCM_FLOAT to 32,
            resolveFloatRestorationTarget(SourceFormatHint(sourceBitsPerSample = 16, isSourceLossless = false)),
        )

        assertEquals(UsbDacNative.ENCODING_DSD_U8, mapDsdMimeToNative(MIME_AUDIO_DSD, null))
        assertEquals(UsbDacNative.ENCODING_DSD_U32_BE, mapDsdMimeToNative(MIME_AUDIO_DSD, "dsd.u32be"))
        assertEquals(UsbDacNative.ENCODING_DSD_U32_LE, mapDsdMimeToNative(MIME_AUDIO_DSF, "u32le"))
        assertEquals(UsbDacNative.ENCODING_DSD_U32_BE, mapDsdMimeToNative(MIME_AUDIO_X_DSD_U32_BE, null))
        assertEquals(0, mapDsdMimeToNative(MimeTypes.AUDIO_FLAC, null))
    }

    @Test
    fun convertFloatLeToPcmKotlin_handles16_24_32BitClampingNanAndBigEndianOrderFlag() {
        val samples = floatArrayOf(0.0f, 1.0f, -1.0f, Float.NaN, 2.5f, -3.0f)
        val srcLe = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) srcLe.putFloat(s)
        srcLe.flip()

        val dst16 = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        convertFloatLeToPcmKotlin(srcLe, 0, samples.size, UsbDacNative.ENCODING_PCM_16BIT, dst16)
        assertEquals(12, dst16.remaining())
        assertEquals(0.toShort(), dst16.short)
        assertEquals(32_767.toShort(), dst16.short)
        assertEquals((-32_768).toShort(), dst16.short)
        assertEquals(0.toShort(), dst16.short)
        assertEquals(32_767.toShort(), dst16.short)
        assertEquals((-32_768).toShort(), dst16.short)

        val srcWithBeOrderFlag = ByteBuffer.wrap(srcLe.array()).order(ByteOrder.BIG_ENDIAN)
        val dst24 = ByteBuffer.allocate(samples.size * 3).order(ByteOrder.LITTLE_ENDIAN)
        convertFloatLeToPcmKotlin(srcWithBeOrderFlag, 0, samples.size, UsbDacNative.ENCODING_PCM_24BIT, dst24)
        assertEquals(18, dst24.remaining())
        fun readInt24(buf: ByteBuffer): Int {
            val b0 = buf.get().toInt() and 0xFF
            val b1 = buf.get().toInt() and 0xFF
            val b2 = buf.get().toInt()
            return b0 or (b1 shl 8) or (b2 shl 16)
        }
        assertEquals(0, readInt24(dst24))
        assertEquals(8_388_607, readInt24(dst24))
        assertEquals(-8_388_608, readInt24(dst24))
        assertEquals(0, readInt24(dst24))

        val dst32 = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        convertFloatLeToPcmKotlin(srcLe, 0, samples.size, UsbDacNative.ENCODING_PCM_32BIT, dst32)
        assertEquals(0, dst32.int)
        assertEquals(Int.MAX_VALUE, dst32.int)
        assertEquals(Int.MIN_VALUE, dst32.int)
        assertEquals(0, dst32.int)
    }

    // ═══ Clock Re-Anchor & Buffer Sizing Regression Tests (Bug S5) ═══
    @Test
    fun asyncReopenClockAnchor_advancesImmediatelyWithoutStall() {
        val lastPosUs = 12_500_000L
        val pipelineLatencyUs = 24_000L
        val anchoredStartUs = computeAsyncReopenAnchorPtsUs(lastPosUs, pipelineLatencyUs)

        val posAtZeroFrames = computeUsbDirectPositionUs(
            startPresentationTimeUs = anchoredStartUs,
            baseFramesWritten = 0L,
            framesWrittenNow = 0L,
            wireSampleRate = 48_000,
            estimatedPipelineLatencyUs = pipelineLatencyUs,
            drainRemainingMs = null,
            sourceEndedAndDrained = false,
            lastReportedPositionUs = lastPosUs,
        )
        assertEquals(lastPosUs, posAtZeroFrames)

        val posAfter480Frames = computeUsbDirectPositionUs(
            startPresentationTimeUs = anchoredStartUs,
            baseFramesWritten = 0L,
            framesWrittenNow = 480L,
            wireSampleRate = 48_000,
            estimatedPipelineLatencyUs = pipelineLatencyUs,
            drainRemainingMs = null,
            sourceEndedAndDrained = false,
            lastReportedPositionUs = posAtZeroFrames,
        )
        assertEquals(lastPosUs + 10_000L, posAfter480Frames)
    }

    @Test
    fun computeTargetBufferBytes_alignsFramesAndClampsDuration() {
        val pcmBytes = computeTargetBufferBytes(
            sampleRate = 48_000,
            channels = 2,
            isDsd = false,
            pcmEncoding = C.ENCODING_PCM_24BIT,
            targetDurationMs = 2_500L,
        )
        assertEquals(0, pcmBytes % 6)
        assertEquals(720_000, pcmBytes)

        val dsdBytes = computeTargetBufferBytes(
            sampleRate = 2_822_400,
            channels = 2,
            isDsd = true,
            pcmEncoding = Format.NO_VALUE,
            targetDurationMs = 500L,
        )
        assertEquals(0, dsdBytes % 8)
        assertEquals(1_411_200, dsdBytes)
    }

    // ═══ UsbDacAudioSink Fallback Lifecycle Regression Tests (Bugs S2, S6, S7, S8) ═══
    @Test
    fun audioSink_discontinuityAndRelease_clearHeldBuffersAndBtWarmUp() {
        val fakeFallback = FakeAudioSink()
        val sink = UsbDacAudioSink(fakeFallback)

        val heldBuf = ByteBuffer.allocateDirect(64)
        sink.fallbackSinkHeldBuffer = heldBuf
        sink.handleDiscontinuity()
        assertNull(sink.fallbackSinkHeldBuffer)
        assertEquals(1, fakeFallback.discontinuityCount)

        sink.btWarmUp.beginWarmUp(
            anchorPtsUs = 1_000_000L,
            sampleRateHz = 96_000,
            frameBytes = 8,
            warmUpMs = 500,
            generation = 1L,
            nowMs = 1_000L,
        )
        assertTrue(sink.btWarmUp.isWarmingUp)

        val genBefore = sink.unplugEventGeneration
        sink.suppressFallbackUntilNextPlay = true
        sink.releaseUnplugSuppression()
        assertFalse(sink.suppressFallbackUntilNextPlay)
        assertNotEquals(genBefore, sink.unplugEventGeneration)

        sink.release()
        assertFalse(sink.btWarmUp.isWarmingUp)
        assertEquals(1, fakeFallback.releaseCount)
    }

    @Test
    fun audioSink_hasPendingDataAndIsEnded_respectHeldBufferAndBtWarmUp() {
        val fakeFallback = FakeAudioSink(ended = true, pendingData = false)
        val sink = UsbDacAudioSink(fakeFallback)
        val pcmFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(48_000)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build()
        sink.configure(pcmFormat, 0, null)

        assertTrue(sink.isEnded())
        assertFalse(sink.hasPendingData())

        sink.fallbackSinkHeldBuffer = ByteBuffer.allocate(16)
        assertTrue(sink.hasPendingData())
        assertFalse(sink.isEnded())

        sink.fallbackSinkHeldBuffer = null
        sink.btWarmUp.beginWarmUp(
            anchorPtsUs = 0L,
            sampleRateHz = 48_000,
            frameBytes = 4,
            warmUpMs = 400,
            generation = 2L,
            nowMs = 100L,
        )
        assertTrue(sink.hasPendingData())
        assertFalse(sink.isEnded())

        sink.release()
    }

    @Test
    fun usbOutputPolicy_distinguishesPhysicalDisconnectAndSuppressesUsbDirectAutoPlay() {
        assertTrue(
            shouldPauseOnUsbDirectExit(
                exitedUsbDirect = true,
                directEnabled = true,
                pauseOnDisconnect = true,
            ),
        )
        assertFalse(
            shouldPauseOnUsbDirectExit(
                exitedUsbDirect = true,
                directEnabled = false,
                pauseOnDisconnect = true,
            ),
        )
        assertFalse(
            shouldPauseOnUsbDirectExit(
                exitedUsbDirect = true,
                directEnabled = true,
                pauseOnDisconnect = false,
            ),
        )
        assertFalse(
            shouldPauseOnUsbDirectExit(
                exitedUsbDirect = false,
                directEnabled = true,
                pauseOnDisconnect = true,
            ),
        )

        assertTrue(
            shouldSuppressAutoPlayOnUsbConnect(
                isUsbAdded = true,
                directEnabled = true,
                nowElapsedMs = 10_000L,
                lastSafetyPauseElapsedMs = 0L,
            ),
        )
        assertFalse(
            shouldSuppressAutoPlayOnUsbConnect(
                isUsbAdded = true,
                directEnabled = false,
                nowElapsedMs = 10_000L,
                lastSafetyPauseElapsedMs = 0L,
            ),
        )
        assertTrue(
            shouldSuppressAutoPlayOnUsbConnect(
                isUsbAdded = false,
                directEnabled = true,
                nowElapsedMs = 10_000L,
                lastSafetyPauseElapsedMs = 8_500L,
            ),
        )
        assertFalse(
            shouldSuppressAutoPlayOnUsbConnect(
                isUsbAdded = false,
                directEnabled = true,
                nowElapsedMs = 15_000L,
                lastSafetyPauseElapsedMs = 8_500L,
            ),
        )
    }

    @Test
    fun audioSink_attachSafetyPause_resetsOnDirectSwitchPlayAndClear() {
        val sink = UsbDacAudioSink(FakeAudioSink())
        assertFalse(sink.suppressDirectSwitchForSafetyPause)

        sink.armDirectAttachSafetyPause()
        assertTrue(sink.suppressDirectSwitchForSafetyPause)
        sink.resetForUsbDirectSwitch()
        assertFalse(sink.suppressDirectSwitchForSafetyPause)

        sink.armDirectAttachSafetyPause()
        sink.play()
        assertFalse(sink.suppressDirectSwitchForSafetyPause)

        sink.armDirectAttachSafetyPause()
        sink.clearDirectAttachSafetyPause()
        assertFalse(sink.suppressDirectSwitchForSafetyPause)
        sink.release()
    }

    @Test
    fun appLogManager_formatDspFlags_decodesAllFifteenBitmasks() {
        assertEquals("NONE", AppLogManager.formatDspFlags(UsbDacNative.DSP_FLAG_NONE))
        val expected = listOf(
            UsbDacNative.DSP_FLAG_RESAMPLER to "RESAMPLER",
            UsbDacNative.DSP_FLAG_DITHER_TPDF to "DITHER_TPDF",
            UsbDacNative.DSP_FLAG_DSD_TO_PCM to "DSD_TO_PCM",
            UsbDacNative.DSP_FLAG_CHANNEL_DOWNMIX to "CHANNEL_DOWNMIX",
            UsbDacNative.DSP_FLAG_CHANNEL_MONO_TO_STEREO to "MONO_TO_STEREO",
            UsbDacNative.DSP_FLAG_SW_VOLUME to "SW_VOLUME",
            UsbDacNative.DSP_FLAG_DOP_PACKING to "DOP_PACKING",
            UsbDacNative.DSP_FLAG_ZERO_PADDING to "ZERO_PADDING",
            UsbDacNative.DSP_FLAG_FLOAT_TO_PCM to "FLOAT_TO_PCM",
            UsbDacNative.DSP_FLAG_PEQ to "PEQ",
            UsbDacNative.DSP_FLAG_CROSSFEED to "CROSSFEED",
            UsbDacNative.DSP_FLAG_STEREO_TOOLS to "STEREO_TOOLS",
            UsbDacNative.DSP_FLAG_LIMITER to "LIMITER",
            UsbDacNative.DSP_FLAG_COMPRESSOR to "COMPRESSOR",
            UsbDacNative.DSP_FLAG_SURROUND to "SURROUND",
        )
        var combined = 0
        for ((flag, name) in expected) {
            assertEquals(name, AppLogManager.formatDspFlags(flag))
            combined = combined or flag
        }
        assertEquals(expected.joinToString("|") { it.second }, AppLogManager.formatDspFlags(combined))
        assertEquals("UNKNOWN(0x4000)", AppLogManager.formatDspFlags(1 shl 14))
    }

    // ═══ Test Fakes ═══
    private class FakeAudioSink(
        private var ended: Boolean = false,
        private var pendingData: Boolean = false,
    ) : AudioSink {
        var discontinuityCount = 0
        var releaseCount = 0
        var configureCount = 0
        private var params = PlaybackParameters.DEFAULT
        private var attrs = AudioAttributes.DEFAULT
        private var skipSilence = false

        override fun setListener(listener: AudioSink.Listener) = Unit
        override fun setPlayerId(playerId: PlayerId?) = Unit
        override fun setClock(clock: Clock) = Unit
        override fun supportsFormat(format: Format): Boolean = format.sampleMimeType == MimeTypes.AUDIO_RAW
        override fun getFormatSupport(format: Format): Int =
            if (supportsFormat(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
        override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
            AudioOffloadSupport.DEFAULT_UNSUPPORTED
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            configureCount++
        }
        override fun play() = Unit
        override fun handleDiscontinuity() {
            discontinuityCount++
        }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            buffer.position(buffer.limit())
            return true
        }
        override fun playToEndOfStream() {
            ended = true
        }
        override fun isEnded(): Boolean = ended
        override fun hasPendingData(): Boolean = pendingData
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
            params = playbackParameters
        }
        override fun getPlaybackParameters(): PlaybackParameters = params
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
            skipSilence = skipSilenceEnabled
        }
        override fun getSkipSilenceEnabled(): Boolean = skipSilence
        override fun setAudioAttributes(audioAttributes: AudioAttributes) {
            attrs = audioAttributes
        }
        override fun getAudioAttributes(): AudioAttributes = attrs
        override fun setAudioSessionId(audioSessionId: Int) = Unit
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit
        override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) = Unit
        override fun setVirtualDeviceId(virtualDeviceId: Int) = Unit
        override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) = Unit
        override fun enableTunnelingV21() = Unit
        override fun disableTunneling() = Unit
        override fun setOffloadMode(offloadMode: Int) = Unit
        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
        override fun setAudioOutputProvider(audioOutputProvider: AudioOutputProvider) = Unit
        override fun setVolume(volume: Float) = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun reset() = Unit
        override fun release() {
            releaseCount++
        }
        override fun getAudioTrackBufferSizeUs(): Long = 0L
    }
}
