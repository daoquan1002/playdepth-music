/** SeekbarVsyncSmoother — UI-only draw-phase VSync progress smoother backed by progressFlow and live service anchors. */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.media3.common.Player
import kotlin.math.abs

import com.quandot.musicplayer.core.audio.PlaybackServiceGateway

import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig

// ═══ Constants ═══
private const val MAX_VSYNC_DT_SEC = 0.05f
private const val NANOS_PER_SEC_FLOAT = 1_000_000_000f
private const val VSYNC_SNAP_THRESHOLD_FRAC = 0.03f
private const val MAX_LIVE_TO_FLOW_DRIFT_FRAC = 0.06f
private const val MAX_JITTER_HOLD_FRAC = 0.015f
private const val MAX_JITTER_HOLD_MS = 180f
private const val LIVE_CATCHUP_BLEND = 0.45f
private const val LIVE_BLEND_MIN_DELTA = 0.0015f
private const val FALLBACK_CATCHUP_BLEND = 0.25f

// ═══ Pure Smoother Math ═══

/** Clamps a unit fraction into `[0f, 1f]`, returning `0f` for non-finite inputs. */
internal fun sanitizeSeekbarFraction(raw: Float): Float = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f

/**
 * Resolves a live service anchor fraction only when it belongs to the active track, is free of
 * pending user seeks, and agrees with [flowFraction] within [MAX_LIVE_TO_FLOW_DRIFT_FRAC].
 */
internal fun resolveValidatedLiveAnchorFraction(
    livePosMs: Long?,
    durationMs: Long,
    flowFraction: Float,
    hasPendingUserSeek: Boolean,
    isLiveAnchorBuffering: Boolean = false,
): Float? {
    if ((livePosMs == null) || (durationMs <= 0L) || hasPendingUserSeek) return null
    val safeFlow = sanitizeSeekbarFraction(flowFraction)
    if (isLiveAnchorBuffering && (livePosMs <= 0L) && (safeFlow > 0f)) return null
    val liveFrac = (livePosMs.coerceIn(0L, durationMs).toDouble() / durationMs.toDouble()).toFloat().coerceIn(0f, 1f)
    if (abs(liveFrac - safeFlow) > MAX_LIVE_TO_FLOW_DRIFT_FRAC) return null
    return liveFrac
}

/**
 * Advances the UI-only VSync seekbar fraction without mutating playback controller state,
 * snapping on track changes or seeks and holding against tiny backward IPC jitter.
 */
internal fun computeNextVsyncSeekbarFraction(
    currentSmooth: Float,
    flowFraction: Float,
    liveFraction: Float?,
    dtSec: Float,
    durationMs: Long,
    playbackSpeed: Float,
    maxExtrapolationMs: Float,
    isWarmingUp: Boolean,
): Float {
    val safeFlow = sanitizeSeekbarFraction(flowFraction)
    if ((durationMs <= 0L) || isWarmingUp) return safeFlow

    val safeCurrent = sanitizeSeekbarFraction(currentSmooth)
    val safeLive = liveFraction?.let(::sanitizeSeekbarFraction)
    val anchor = safeLive ?: safeFlow
    if (abs(anchor - safeCurrent) > VSYNC_SNAP_THRESHOLD_FRAC) return anchor

    val maxJitterHold = minOf(MAX_JITTER_HOLD_FRAC, MAX_JITTER_HOLD_MS / durationMs.toFloat())
    if (safeLive != null) {
        val delta = safeLive - safeCurrent
        if (delta < 0f) {
            return if (-delta <= maxJitterHold) safeCurrent else safeLive
        }
        return if (delta > LIVE_BLEND_MIN_DELTA) {
            (safeCurrent + (delta * LIVE_CATCHUP_BLEND)).coerceIn(0f, 1f)
        } else {
            safeLive
        }
    }

    val safeDt = if (dtSec.isFinite()) dtSec.coerceIn(0f, MAX_VSYNC_DT_SEC) else 0f
    val safeSpeed = if (playbackSpeed.isFinite() && (playbackSpeed > 0f)) playbackSpeed else 1f
    val maxExtrapolationFrac = (maxExtrapolationMs * safeSpeed) / durationMs.toFloat()
    if (safeFlow < (safeCurrent - (maxExtrapolationFrac + maxJitterHold))) {
        return safeFlow
    }
    val deltaFrac = (safeDt * 1_000f * safeSpeed) / durationMs.toFloat()
    var predicted = (safeCurrent + deltaFrac).coerceIn(0f, 1f)
    if (safeFlow > predicted) {
        predicted = (predicted + ((safeFlow - predicted) * FALLBACK_CATCHUP_BLEND)).coerceIn(0f, 1f)
    }
    val maxAllowed = (safeFlow + maxExtrapolationFrac).coerceIn(0f, 1f)
    return minOf(predicted, maxAllowed)
}

// ═══ VSync Progress State Holder ═══

@Stable
internal class SeekbarVsyncProgressState(
    initialFraction: Float,
    private val rawProgressState: State<Float>,
) {
    private val smoothFractionState = mutableFloatStateOf(sanitizeSeekbarFraction(initialFraction))
    private var isVsyncLoopRunning by mutableStateOf(false)
    var isSmoothingEnabled by mutableStateOf(false)

    fun setLoopRunning(running: Boolean) {
        isVsyncLoopRunning = running
    }

    fun updateSmooth(value: Float) {
        val safe = sanitizeSeekbarFraction(value)
        if (smoothFractionState.floatValue != safe) {
            smoothFractionState.floatValue = safe
        }
    }

    fun snapTo(fraction: Float) {
        smoothFractionState.floatValue = sanitizeSeekbarFraction(fraction)
    }

    fun readFraction(): Float =
        if (isSmoothingEnabled && isVsyncLoopRunning) {
            sanitizeSeekbarFraction(smoothFractionState.floatValue)
        } else {
            sanitizeSeekbarFraction(rawProgressState.value)
        }
}

/**
 * Provides a VSync-interpolated seekbar progress holder anchored to [progressState] and
 * [PlaybackServiceGateway], returning to raw [progressState] immediately on pause, scrub, or rewind.
 */
@Composable
internal fun rememberVsyncSmoothProgress(
    songId: Long,
    instanceId: Long,
    durationMs: Long,
    progressState: State<Float>,
    isActive: Boolean,
    isPlaying: Boolean,
    isUserSeeking: Boolean,
    isRewinding: Boolean,
    maxExtrapolationMs: Float,
    minFrameIntervalNs: Long = 0L,
): SeekbarVsyncProgressState {
    val isUiForeground = LocalIsUiForeground.current.value
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val smootherState = remember(progressState) {
        SeekbarVsyncProgressState(progressState.value, progressState)
    }

    val shouldSmooth = isActive &&
        isUiForeground &&
        animationsEnabled &&
        isPlaying &&
        !isUserSeeking &&
        !isRewinding &&
        (durationMs > 0L)

    smootherState.isSmoothingEnabled = shouldSmooth

    val latestDurationMs = rememberUpdatedState(durationMs)
    val latestSongId = rememberUpdatedState(songId)

    LaunchedEffect(songId, instanceId) {
        smootherState.snapTo(progressState.value)
    }

    LaunchedEffect(shouldSmooth, songId, instanceId, minFrameIntervalNs) {
        if (!shouldSmooth) {
            smootherState.setLoopRunning(false)
            smootherState.snapTo(progressState.value)
            return@LaunchedEffect
        }
        smootherState.snapTo(progressState.value)
        smootherState.setLoopRunning(true)
        var lastFrameNanos = 0L
        var lastCommittedNanos = 0L
        try {
            while (true) {
                withFrameNanos { frameNanos ->
                    if (lastFrameNanos == 0L) {
                        lastFrameNanos = frameNanos
                        lastCommittedNanos = frameNanos
                        return@withFrameNanos
                    }
                    if ((minFrameIntervalNs > 0L) && ((frameNanos - lastCommittedNanos) < minFrameIntervalNs)) {
                        return@withFrameNanos
                    }
                    val dtSec = ((frameNanos - lastFrameNanos) / NANOS_PER_SEC_FLOAT).coerceIn(0f, MAX_VSYNC_DT_SEC)
                    lastFrameNanos = frameNanos
                    lastCommittedNanos = frameNanos

                    val activeSongId = latestSongId.value
                    val activeDur = latestDurationMs.value
                    val flowFrac = progressState.value
                    val warmingUp = PlaybackServiceGateway.isHardwareOutputWarmingUp()
                    val isAnchorBuffering =
                        PlaybackServiceGateway.peekLiveClockAnchor()?.playbackState == Player.STATE_BUFFERING
                    val livePosMs = if (!warmingUp && (activeSongId > 0L)) {
                        PlaybackServiceGateway.getLivePlayerPositionMsForSong(activeSongId)
                    } else {
                        null
                    }
                    val pendingSeek = (activeSongId > 0L) && PlaybackServiceGateway.hasPendingUserSeekForSong(activeSongId)
                    val liveFrac = resolveValidatedLiveAnchorFraction(
                        livePosMs = livePosMs,
                        durationMs = activeDur,
                        flowFraction = flowFrac,
                        hasPendingUserSeek = pendingSeek,
                        isLiveAnchorBuffering = isAnchorBuffering,
                    )
                    if ((livePosMs == null) && !warmingUp && !pendingSeek) {
                        PlaybackServiceGateway.requestLivePositionAnchorRefreshIfStale()
                    }
                    val next = computeNextVsyncSeekbarFraction(
                        currentSmooth = smootherState.readFraction(),
                        flowFraction = flowFrac,
                        liveFraction = liveFrac,
                        dtSec = dtSec,
                        durationMs = activeDur,
                        playbackSpeed = PlaybackServiceGateway.getLivePlaybackSpeed(),
                        maxExtrapolationMs = maxExtrapolationMs,
                        isWarmingUp = warmingUp,
                    )
                    smootherState.updateSmooth(next)
                }
            }
        } finally {
            smootherState.setLoopRunning(false)
        }
    }

    return smootherState
}
