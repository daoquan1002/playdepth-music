/**
 * SourceFormatTrackingAudioRenderer — Zero-overhead Media3 Renderer decorator that forwards the
 * exact container/extractor `Format` directly to [UsbDacAudioSink] on the ExoPlayer Playback Thread.
 */
package com.quandot.musicplayer.core.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.MediaClock
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream

// ═══ Audio Renderer Decorator ═══
@UnstableApi
class SourceFormatTrackingAudioRenderer(
    private val delegate: Renderer,
    private val onInputFormatRead: (Format) -> Unit,
) : Renderer {

    private var originalStream: SampleStream? = null
    private val reinject = ReinjectState()

    /** Set before an Opus seek to 0:00; consumed in [resetPosition] on the playback thread. */
    @Volatile
    var reinitDecoderOnNextSeek = false

    override fun getName(): String = delegate.name

    override fun getTrackType(): Int = delegate.trackType

    override fun getCapabilities(): RendererCapabilities = delegate.capabilities

    override fun init(index: Int, playerId: PlayerId, clock: Clock) {
        delegate.init(index, playerId, clock)
    }

    override fun getMediaClock(): MediaClock? = delegate.mediaClock

    override fun getState(): Int = delegate.state

    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<Format>,
        stream: SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        originalStream = stream
        if (formats.isNotEmpty()) {
            reinject.lastFormat = formats[0]
            onInputFormatRead(formats[0])
        }
        delegate.enable(
            configuration,
            formats,
            InterceptingSampleStream(stream, onInputFormatRead, reinject),
            positionUs,
            joining,
            mayRenderStartOfStream,
            startPositionUs,
            offsetUs,
            mediaPeriodId,
        )
    }

    override fun start() {
        delegate.start()
    }

    override fun replaceStream(
        formats: Array<Format>,
        stream: SampleStream,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        originalStream = stream
        reinitDecoderOnNextSeek = false
        reinject.pending = false
        delegate.replaceStream(
            formats,
            InterceptingSampleStream(stream, onInputFormatRead, reinject),
            startPositionUs,
            offsetUs,
            mediaPeriodId,
        )
    }

    override fun getStream(): SampleStream? = if (delegate.stream != null) originalStream else null

    override fun hasReadStreamToEnd(): Boolean = delegate.hasReadStreamToEnd()

    override fun getReadingPositionUs(): Long = delegate.readingPositionUs

    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long =
        delegate.getDurationToProgressUs(positionUs, elapsedRealtimeUs)

    override fun setCurrentStreamFinal() {
        delegate.setCurrentStreamFinal()
    }

    override fun isCurrentStreamFinal(): Boolean = delegate.isCurrentStreamFinal

    override fun maybeThrowStreamError() {
        delegate.maybeThrowStreamError()
    }

    override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) {
        if (reinitDecoderOnNextSeek) {
            reinitDecoderOnNextSeek = false
            reinject.pending = true
        }
        delegate.resetPosition(positionUs, sampleStreamIsResetToKeyFrame)
    }

    override fun supportsResetPositionWithoutKeyFrameReset(positionUs: Long): Boolean =
        delegate.supportsResetPositionWithoutKeyFrameReset(positionUs)

    override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) {
        delegate.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)
    }

    override fun enableMayRenderStartOfStream() {
        delegate.enableMayRenderStartOfStream()
    }

    override fun setTimeline(timeline: Timeline) {
        delegate.setTimeline(timeline)
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        delegate.render(positionUs, elapsedRealtimeUs)
    }

    override fun isReady(): Boolean = delegate.isReady

    override fun isEnded(): Boolean = delegate.isEnded

    override fun stop() {
        delegate.stop()
    }

    override fun disable() {
        originalStream = null
        reinitDecoderOnNextSeek = false
        reinject.pending = false
        reinject.lastFormat = null
        delegate.disable()
    }

    override fun reset() {
        originalStream = null
        reinitDecoderOnNextSeek = false
        reinject.pending = false
        reinject.lastFormat = null
        delegate.reset()
    }

    override fun release() {
        originalStream = null
        reinitDecoderOnNextSeek = false
        reinject.pending = false
        reinject.lastFormat = null
        delegate.release()
    }

    override fun handleMessage(messageType: Int, message: Any?) {
        delegate.handleMessage(messageType, message)
    }

    private class ReinjectState {
        @Volatile var pending = false
        @Volatile var lastFormat: Format? = null
    }

    // ═══ SampleStream Format Interceptor ═══
    private class InterceptingSampleStream(
        private val delegate: SampleStream,
        private val onFormatRead: (Format) -> Unit,
        private val state: ReinjectState,
    ) : SampleStream {

        override fun isReady(): Boolean = delegate.isReady

        override fun maybeThrowError() {
            delegate.maybeThrowError()
        }

        override fun readData(
            formatHolder: FormatHolder,
            buffer: DecoderInputBuffer,
            readFlags: Int,
        ): Int {
            val last = state.lastFormat
            if (state.pending && (last != null)) {
                state.pending = false
                formatHolder.format = last
                return C.RESULT_FORMAT_READ
            }
            val result = delegate.readData(formatHolder, buffer, readFlags)
            if (result == C.RESULT_FORMAT_READ) {
                formatHolder.format?.let { state.lastFormat = it; onFormatRead(it) }
            }
            return result
        }

        override fun skipData(positionUs: Long): Int = delegate.skipData(positionUs)
    }
}
