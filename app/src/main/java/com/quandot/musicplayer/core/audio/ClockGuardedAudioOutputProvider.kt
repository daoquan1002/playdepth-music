/** ClockGuardedAudioOutputProvider — Media3 AudioOutput decorator guarding against clock wrap jumps and observing live track routing. */
@file:androidx.annotation.OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import java.nio.ByteBuffer

// ═══ Constants ═══
internal const val AUDIO_OUTPUT_FORWARD_JUMP_TOLERANCE_US = 450_000L
private const val MICROS_PER_MILLISECOND = 1_000L

// ═══ Pure Position Guard ═══
internal data class PositionGuardSample(
    val positionUs: Long,
    val anomalyDetected: Boolean,
    val rawJumpDeltaUs: Long,
)

/**
 * Guards monotonic hardware playout position reported by an [AudioOutput] against impossible
 * forward jumps caused by AudioFlinger track restoration, offload teardown, or API 30+
 * `rawPlaybackHeadWrapCount` false wrap-arounds in Media3's `AudioTrackPositionTracker`.
 */
internal class AudioOutputPositionGuard(
    private val forwardJumpToleranceUs: Long = AUDIO_OUTPUT_FORWARD_JUMP_TOLERANCE_US,
) {
    private var lastAcceptedPosUs: Long = 0L
    private var lastSampleRealtimeUs: Long = C.TIME_UNSET
    private var playing: Boolean = false
    private var frozenByError: Boolean = false
    private var anomalyReportedSinceReset: Boolean = false

    fun onPlay(nowRealtimeUs: Long) {
        playing = true
        lastSampleRealtimeUs = nowRealtimeUs
    }

    fun onPause(nowRealtimeUs: Long) {
        playing = false
        lastSampleRealtimeUs = nowRealtimeUs
    }

    fun onRecoverableError() {
        frozenByError = true
    }

    fun reset() {
        lastAcceptedPosUs = 0L
        lastSampleRealtimeUs = C.TIME_UNSET
        playing = false
        frozenByError = false
        anomalyReportedSinceReset = false
    }

    fun filterPositionUs(
        rawPosUs: Long,
        nowRealtimeUs: Long,
        playbackSpeed: Float = 1.0f,
    ): PositionGuardSample {
        val safeRaw = rawPosUs.coerceAtLeast(0L)
        if (frozenByError) {
            return PositionGuardSample(
                positionUs = lastAcceptedPosUs,
                anomalyDetected = false,
                rawJumpDeltaUs = 0L,
            )
        }
        if (!playing) {
            if (safeRaw > (lastAcceptedPosUs + forwardJumpToleranceUs)) {
                val shouldReport = !anomalyReportedSinceReset
                anomalyReportedSinceReset = true
                return PositionGuardSample(
                    positionUs = lastAcceptedPosUs,
                    anomalyDetected = shouldReport,
                    rawJumpDeltaUs = safeRaw - lastAcceptedPosUs,
                )
            }
            return PositionGuardSample(
                positionUs = lastAcceptedPosUs,
                anomalyDetected = false,
                rawJumpDeltaUs = 0L,
            )
        }

        val safeSpeed = if ((playbackSpeed > 0f) && playbackSpeed.isFinite()) playbackSpeed.toDouble() else 1.0
        val elapsedUs = if (lastSampleRealtimeUs != C.TIME_UNSET) {
            (nowRealtimeUs - lastSampleRealtimeUs).coerceAtLeast(0L)
        } else {
            0L
        }
        val expectedAdvanceUs = (elapsedUs.toDouble() * safeSpeed).toLong().coerceAtLeast(0L)
        val maxPlausibleUs = lastAcceptedPosUs + expectedAdvanceUs + forwardJumpToleranceUs

        if (safeRaw > maxPlausibleUs) {
            val clamped = lastAcceptedPosUs + expectedAdvanceUs
            val shouldReport = !anomalyReportedSinceReset
            anomalyReportedSinceReset = true
            lastAcceptedPosUs = clamped
            lastSampleRealtimeUs = nowRealtimeUs
            return PositionGuardSample(
                positionUs = clamped,
                anomalyDetected = shouldReport,
                rawJumpDeltaUs = safeRaw - clamped,
            )
        }

        if (safeRaw > lastAcceptedPosUs) {
            lastAcceptedPosUs = safeRaw
            lastSampleRealtimeUs = nowRealtimeUs
        } else if (lastSampleRealtimeUs == C.TIME_UNSET) {
            lastSampleRealtimeUs = nowRealtimeUs
        }
        return PositionGuardSample(
            positionUs = safeRaw,
            anomalyDetected = false,
            rawJumpDeltaUs = 0L,
        )
    }
}

// ═══ Forwarding AudioOutputProvider ═══
internal class ClockGuardedAudioOutputProvider(
    delegate: AudioOutputProvider,
    private val onActiveRouteChanged: (oldDeviceId: Int, newDeviceId: Int, isOffload: Boolean) -> Unit,
    private val onClockAnomaly: (reason: String, isOffload: Boolean) -> Unit,
) : ForwardingAudioOutputProvider(delegate) {

    @Volatile
    private var clock: Clock = Clock.DEFAULT

    override fun setClock(clock: Clock) {
        this.clock = clock
        super.setClock(clock)
    }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val created = super.getAudioOutput(config)
        return ClockGuardedAudioOutput(
            delegate = created,
            clock = clock,
            onActiveRouteChanged = onActiveRouteChanged,
            onClockAnomaly = onClockAnomaly,
        )
    }
}

// ═══ Forwarding AudioOutput ═══
private class ClockGuardedAudioOutput(
    private val delegate: AudioOutput,
    private val clock: Clock,
    private val onActiveRouteChanged: (oldDeviceId: Int, newDeviceId: Int, isOffload: Boolean) -> Unit,
    private val onClockAnomaly: (reason: String, isOffload: Boolean) -> Unit,
) : ForwardingAudioOutput(delegate) {

    private val guard = AudioOutputPositionGuard()
    private var playbackSpeed: Float = 1.0f
    private var observedAudioTrack: AudioTrack? = null
    private var routingListener: AudioRouting.OnRoutingChangedListener? = null
    private var lastRoutedDeviceId: Int = -1
    private var released: Boolean = false

    init {
        attachRoutingObserverIfAvailable()
    }

    override fun play() {
        guard.onPlay(nowRealtimeUs())
        super.play()
    }

    override fun pause() {
        guard.onPause(nowRealtimeUs())
        super.pause()
    }

    override fun flush() {
        guard.reset()
        super.flush()
    }

    override fun setPlaybackParameters(playbackParams: PlaybackParameters) {
        playbackSpeed = playbackParams.speed
        super.setPlaybackParameters(playbackParams)
    }

    override fun write(
        buffer: ByteBuffer,
        encodedAccessUnitCount: Int,
        presentationTimeUs: Long,
    ): Boolean {
        return try {
            super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        } catch (err: AudioOutput.WriteException) {
            if (err.isRecoverable) {
                guard.onRecoverableError()
                onClockAnomaly("recoverable_write_err_${err.errorCode}", isOffloadedPlayback)
            }
            throw err
        }
    }

    override fun getPositionUs(): Long {
        val rawUs = super.getPositionUs()
        val sample = guard.filterPositionUs(
            rawPosUs = rawUs,
            nowRealtimeUs = nowRealtimeUs(),
            playbackSpeed = playbackSpeed,
        )
        if (sample.anomalyDetected) {
            onClockAnomaly("clock_jump_${sample.rawJumpDeltaUs / MICROS_PER_MILLISECOND}ms", isOffloadedPlayback)
        }
        return sample.positionUs
    }

    override fun release() {
        released = true
        detachRoutingObserver()
        super.release()
    }

    private fun nowRealtimeUs(): Long = clock.elapsedRealtime() * MICROS_PER_MILLISECOND

    private fun attachRoutingObserverIfAvailable() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val track = (delegate as? AudioTrackAudioOutput)?.audioTrack ?: return
        val handler = Handler(Looper.myLooper() ?: Looper.getMainLooper())
        val listener = AudioRouting.OnRoutingChangedListener { router ->
            if (released) return@OnRoutingChangedListener
            val routedId = runCatching { router.routedDevice?.id }.getOrNull() ?: return@OnRoutingChangedListener
            if (routedId <= 0) return@OnRoutingChangedListener
            val prevId = lastRoutedDeviceId
            if (prevId == -1) {
                lastRoutedDeviceId = routedId
                return@OnRoutingChangedListener
            }
            if (routedId != prevId) {
                lastRoutedDeviceId = routedId
                onActiveRouteChanged(prevId, routedId, isOffloadedPlayback)
            }
        }
        runCatching {
            val initialId = track.routedDevice?.id ?: -1
            if (initialId > 0) {
                lastRoutedDeviceId = initialId
            }
            track.addOnRoutingChangedListener(listener, handler)
            observedAudioTrack = track
            routingListener = listener
        }
    }

    private fun detachRoutingObserver() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val track = observedAudioTrack
        val listener = routingListener
        observedAudioTrack = null
        routingListener = null
        if ((track != null) && (listener != null)) {
            runCatching { track.removeOnRoutingChangedListener(listener) }
        }
    }
}
