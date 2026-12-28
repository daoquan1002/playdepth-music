/** AudioDecoderRoutingPolicyTest — Unit tests for Hybrid FFmpeg / MediaCodec+Offload decoder routing. */
package com.quandot.musicplayer.core.audio

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class AudioDecoderRoutingPolicyTest {

    @Test
    fun rawPcmAndDsd_alwaysRouteToMediaCodecPassthrough() {
        val usbDirectCtx = DecoderRoutingContext(isUsbDirectReady = true)
        val speakerCtx = DecoderRoutingContext()

        for (mime in listOf(
            MimeTypes.AUDIO_RAW,
            MIME_AUDIO_DSD,
            MIME_AUDIO_X_DSD,
            MIME_AUDIO_DSF,
            MIME_AUDIO_DFF,
            MIME_AUDIO_DSD_U8,
            MIME_AUDIO_DSD_U32_BE,
            MIME_AUDIO_DSD_U32_LE,
        )) {
            assertEquals(
                DecoderRoute.MEDIACODEC_PASSTHROUGH,
                AudioDecoderRoutingPolicy.resolveRoute(
                    mimeType = mime,
                    sampleRateHz = 2_822_400,
                    pcmEncoding = C.ENCODING_INVALID,
                    ffmpegSupportsMime = false,
                    sinkSupportsOffload = false,
                    sinkSupportsGaplessOffload = false,
                    context = usbDirectCtx,
                ),
            )
            assertEquals(
                DecoderRoute.MEDIACODEC_PASSTHROUGH,
                AudioDecoderRoutingPolicy.resolveRoute(
                    mimeType = mime,
                    sampleRateHz = 44_100,
                    pcmEncoding = C.ENCODING_PCM_16BIT,
                    ffmpegSupportsMime = true,
                    sinkSupportsOffload = true,
                    sinkSupportsGaplessOffload = true,
                    context = speakerCtx,
                ),
            )
        }
    }

    @Test
    fun usbDirectDspReactiveOrBtAutoMatch_disablesOffloadAndPrefersFfmpeg() {
        val contexts = listOf(
            DecoderRoutingContext(isUsbDirectReady = true),
            DecoderRoutingContext(isDspActive = true),
            DecoderRoutingContext(isReactiveTapNeeded = true),
            DecoderRoutingContext(isBluetoothA2dpAutoMatchActive = true),
        )
        for (ctx in contexts) {
            assertFalse(AudioDecoderRoutingPolicy.shouldEnableOffload(ctx))
            assertEquals(
                DecoderRoute.FFMPEG_SW,
                AudioDecoderRoutingPolicy.resolveRoute(
                    mimeType = MimeTypes.AUDIO_MPEG,
                    sampleRateHz = 44_100,
                    pcmEncoding = C.ENCODING_PCM_16BIT,
                    ffmpegSupportsMime = true,
                    sinkSupportsOffload = true,
                    sinkSupportsGaplessOffload = true,
                    context = ctx,
                ),
            )
        }
    }

    @Test
    fun hiResOrLosslessFlacAlac_prefersFfmpegEvenWhenOffloadIsAvailable() {
        val normalCtx = DecoderRoutingContext()
        assertTrue(AudioDecoderRoutingPolicy.shouldEnableOffload(normalCtx))

        assertEquals(
            DecoderRoute.FFMPEG_SW,
            AudioDecoderRoutingPolicy.resolveRoute(
                mimeType = MimeTypes.AUDIO_FLAC,
                sampleRateHz = 44_100,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                ffmpegSupportsMime = true,
                sinkSupportsOffload = true,
                sinkSupportsGaplessOffload = true,
                context = normalCtx,
            ),
        )
        assertEquals(
            DecoderRoute.FFMPEG_SW,
            AudioDecoderRoutingPolicy.resolveRoute(
                mimeType = MimeTypes.AUDIO_ALAC,
                sampleRateHz = 48_000,
                pcmEncoding = C.ENCODING_PCM_24BIT,
                ffmpegSupportsMime = true,
                sinkSupportsOffload = true,
                sinkSupportsGaplessOffload = true,
                context = normalCtx,
            ),
        )
        assertEquals(
            DecoderRoute.FFMPEG_SW,
            AudioDecoderRoutingPolicy.resolveRoute(
                mimeType = MimeTypes.AUDIO_AAC,
                sampleRateHz = 96_000,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                ffmpegSupportsMime = true,
                sinkSupportsOffload = true,
                sinkSupportsGaplessOffload = true,
                context = normalCtx,
            ),
        )
    }

    @Test
    fun standardLossyOnNormalOutput_usesHardwareOffloadWhenSupportedAndHonorsGapless() {
        val gaplessOnCtx = DecoderRoutingContext(gaplessPlaybackEnabled = true)
        val gaplessOffCtx = DecoderRoutingContext(gaplessPlaybackEnabled = false)

        assertEquals(
            DecoderRoute.MEDIACODEC_OFFLOAD,
            AudioDecoderRoutingPolicy.resolveRoute(
                mimeType = MimeTypes.AUDIO_MPEG,
                sampleRateHz = 44_100,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                ffmpegSupportsMime = true,
                sinkSupportsOffload = true,
                sinkSupportsGaplessOffload = true,
                context = gaplessOnCtx,
            ),
        )
        assertEquals(
            DecoderRoute.FFMPEG_SW,
            AudioDecoderRoutingPolicy.resolveRoute(
                mimeType = MimeTypes.AUDIO_OPUS,
                sampleRateHz = 48_000,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                ffmpegSupportsMime = true,
                sinkSupportsOffload = true,
                sinkSupportsGaplessOffload = false,
                context = gaplessOnCtx,
            ),
        )
        assertEquals(
            DecoderRoute.MEDIACODEC_OFFLOAD,
            AudioDecoderRoutingPolicy.resolveRoute(
                mimeType = MimeTypes.AUDIO_OPUS,
                sampleRateHz = 48_000,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                ffmpegSupportsMime = true,
                sinkSupportsOffload = true,
                sinkSupportsGaplessOffload = false,
                context = gaplessOffCtx,
            ),
        )
        assertEquals(
            DecoderRoute.FFMPEG_SW,
            AudioDecoderRoutingPolicy.resolveRoute(
                mimeType = MimeTypes.AUDIO_VORBIS,
                sampleRateHz = 44_100,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                ffmpegSupportsMime = true,
                sinkSupportsOffload = false,
                sinkSupportsGaplessOffload = false,
                context = gaplessOffCtx,
            ),
        )
    }

    @Test
    fun codecUnsupportedByFfmpeg_fallsBackToMediaCodec() {
        assertEquals(
            DecoderRoute.MEDIACODEC_FALLBACK,
            AudioDecoderRoutingPolicy.resolveRoute(
                mimeType = MimeTypes.AUDIO_AC4,
                sampleRateHz = 48_000,
                pcmEncoding = C.ENCODING_PCM_16BIT,
                ffmpegSupportsMime = false,
                sinkSupportsOffload = false,
                sinkSupportsGaplessOffload = false,
                context = DecoderRoutingContext(isUsbDirectReady = true),
            ),
        )
    }
}
