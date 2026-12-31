/** SyncedLyricsViewEffects — Single-source VSync hardware-synced clock for dynamic lyrics. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

import com.quandot.musicplayer.core.audio.PlaybackServiceGateway
import com.quandot.musicplayer.core.model.LyricDocument

// ═══ Constants ═══
private const val WORD_SYNC_ACTIVE_WINDOW_MARGIN_MS = 2_500L
private const val WORD_SYNC_IDLE_TICK_THRESHOLD_MS = 250L
private const val WORD_SYNC_LIVE_SEEK_MAX_HOLD_NS = 1_500_000_000L
private const val LINE_SYNC_MAX_WAKEUP_DELAY_MS = 2_000L
internal const val CLOCK_BACKWARD_SEEK_TOLERANCE_MS = 80L
internal const val CLOCK_DISCONTINUITY_TOLERANCE_MS = 300L
private const val NANOS_PER_MS_DOUBLE = 1_000_000.0

// ═══ Pure Single-Source Monotonic Clock (Unit-Testable) ═══

/**
 * Single-source monotonic clock modeled on Metrolist's `LyricsPositionClock`.
 *
 * Keeps playback time strictly non-decreasing during normal playback while snapping immediately
 * on backward seeks, forward jumps, or track switches.
 */
internal class LyricsPlaybackClock(
    private val discontinuityToleranceMs: Long = CLOCK_DISCONTINUITY_TOLERANCE_MS,
    private val backwardSeekToleranceMs: Long = CLOCK_BACKWARD_SEEK_TOLERANCE_MS,
) {
    var anchorPosMs: Long = 0L
        private set
    var anchorNanos: Long = Long.MIN_VALUE
        private set
    var lastPresentedMs: Long = 0L
        private set
    private var lastRawPosMs: Long = 0L
    private var initialized: Boolean = false

    fun reset(initialPosMs: Long, nowNanos: Long) {
        val clamped = initialPosMs.coerceAtLeast(0L)
        anchorPosMs = clamped
        anchorNanos = nowNanos
        lastRawPosMs = clamped
        lastPresentedMs = clamped
        initialized = true
    }

    fun sampleFlow(
        flowPosMs: Long,
        nowNanos: Long,
        playbackSpeed: Float,
        displayLeadMs: Long = 0L,
        isPlaying: Boolean,
    ): Long {
        val raw = flowPosMs.coerceAtLeast(0L)
        val lead = if (isPlaying) displayLeadMs.coerceAtLeast(0L) else 0L
        val projected = (raw + lead).coerceAtLeast(0L)
        val isDiscontinuity = !initialized ||
            !isPlaying ||
            isPlaybackDiscontinuity(
                rawPosMs = raw,
                nowNanos = nowNanos,
                playbackSpeed = playbackSpeed,
            )
        lastPresentedMs = if (isDiscontinuity) projected else maxOf(lastPresentedMs, projected)
        lastRawPosMs = raw
        anchorPosMs = raw
        anchorNanos = nowNanos
        initialized = true
        return lastPresentedMs
    }

    fun advanceFrame(
        livePosMs: Long?,
        nowNanos: Long,
        playbackSpeed: Float,
        displayLeadMs: Long,
        isPlaying: Boolean,
        isWarmingUp: Boolean,
    ): Long {
        val speed = safePlaybackSpeed(playbackSpeed)
        if (isWarmingUp) {
            anchorNanos = nowNanos
            return lastPresentedMs
        }
        if (!isPlaying) {
            val raw = (livePosMs ?: anchorPosMs).coerceAtLeast(0L)
            reset(raw, nowNanos)
            return raw
        }
        val lead = displayLeadMs.coerceAtLeast(0L)
        if (livePosMs != null) {
            val raw = livePosMs.coerceAtLeast(0L)
            val projected = (raw + lead).coerceAtLeast(0L)
            val isDiscontinuity = !initialized ||
                isPlaybackDiscontinuity(
                    rawPosMs = raw,
                    nowNanos = nowNanos,
                    playbackSpeed = speed,
                )
            lastPresentedMs = if (isDiscontinuity) projected else maxOf(lastPresentedMs, projected)
            lastRawPosMs = raw
            anchorPosMs = raw
            anchorNanos = nowNanos
            initialized = true
            return lastPresentedMs
        }
        val elapsedNs = if (anchorNanos != Long.MIN_VALUE) (nowNanos - anchorNanos).coerceAtLeast(0L) else 0L
        val extraMs = ((elapsedNs * speed) / NANOS_PER_MS_DOUBLE)
            .toLong()
            .coerceIn(0L, WORD_SYNC_INTERPOLATION_CAP_MS)
        val projected = (anchorPosMs + extraMs + lead).coerceAtLeast(0L)
        lastPresentedMs = if (!initialized) projected else maxOf(lastPresentedMs, projected)
        initialized = true
        return lastPresentedMs
    }

    private fun isPlaybackDiscontinuity(
        rawPosMs: Long,
        nowNanos: Long,
        playbackSpeed: Float,
    ): Boolean {
        if (rawPosMs < (lastRawPosMs - backwardSeekToleranceMs)) return true
        val elapsedMs = if (anchorNanos != Long.MIN_VALUE) {
            (nowNanos - anchorNanos).coerceAtLeast(0L).toDouble() / NANOS_PER_MS_DOUBLE
        } else {
            0.0
        }
        val expectedDeltaMs = elapsedMs * safePlaybackSpeed(playbackSpeed).coerceAtLeast(0.1f)
        val observedDeltaMs = (rawPosMs - anchorPosMs).toDouble()
        return abs(observedDeltaMs - expectedDeltaMs) > discontinuityToleranceMs.toDouble()
    }

    private fun safePlaybackSpeed(speed: Float): Float =
        if ((speed > 0f) && speed.isFinite()) speed else 1f
}

// ═══ Legacy Step & Tick Helpers (Unit-Testable) ═══

/**
 * Computes the next display position in milliseconds for a single VSync frame.
 */
internal fun computeNextClockPositionMs(
    livePosMs: Long?,
    anchorPosMs: Long,
    elapsedNanos: Long,
    playbackSpeed: Float,
    currentSmoothMs: Long,
    isPlaying: Boolean,
    hasClockAdvanced: Boolean,
    animationsEnabled: Boolean,
): Long {
    val speed = if ((playbackSpeed > 0f) && playbackSpeed.isFinite()) playbackSpeed else 1f
    val clampedElapsedMs = if (elapsedNanos > 0L) {
        ((elapsedNanos * speed) / NANOS_PER_MS_DOUBLE).toLong().coerceIn(0L, WORD_SYNC_INTERPOLATION_CAP_MS)
    } else {
        0L
    }
    val candidatePos = livePosMs ?: (anchorPosMs + clampedElapsedMs)

    if (!isPlaying || !animationsEnabled || !hasClockAdvanced) {
        return candidatePos.coerceAtLeast(0L)
    }

    val delta = candidatePos - currentSmoothMs
    return when {
        delta >= 0L -> candidatePos
        abs(delta) <= WORD_SYNC_BACKWARD_HOLD_TOLERANCE_MS -> currentSmoothMs
        else -> candidatePos.coerceAtLeast(0L)
    }
}

internal fun shouldAcceptLivePositionMs(
    livePosMs: Long?,
    anchorPosMs: Long,
    elapsedSinceAnchorNs: Long,
    isSeekPending: Boolean = false,
): Boolean {
    if (livePosMs == null) return false
    if (abs(livePosMs - anchorPosMs) <= WORD_SYNC_LIVE_SEEK_GUARD_MS) return true
    if (isSeekPending && (elapsedSinceAnchorNs < WORD_SYNC_LIVE_SEEK_MAX_HOLD_NS)) return false
    return elapsedSinceAnchorNs >= WORD_SYNC_LIVE_SEEK_SETTLE_NS
}

internal fun computeLineSyncWakeupDelayMs(
    effectivePosMs: Long,
    nextBoundaryMs: Long,
    playbackSpeed: Float,
    maxDelayMs: Long = LINE_SYNC_MAX_WAKEUP_DELAY_MS,
): Long? {
    if (nextBoundaryMs == Long.MAX_VALUE) return null
    val deltaLyricsMs = (nextBoundaryMs - effectivePosMs).coerceAtLeast(1L)
    val safeSpeed = if ((playbackSpeed > 0f) && playbackSpeed.isFinite()) playbackSpeed else 1f
    val wallMs = (deltaLyricsMs.toDouble() / safeSpeed.toDouble()).roundToLong().coerceAtLeast(1L)
    return minOf(wallMs, maxDelayMs)
}

internal fun shouldPublishSmoothClockTick(
    targetPosMs: Long,
    currentSmoothMs: Long,
    lyrics: LyricDocument,
    hasInterludeDots: Boolean,
    boundaryMarginMs: Long = WORD_SYNC_ACTIVE_WINDOW_MARGIN_MS,
): Boolean {
    if (targetPosMs == currentSmoothMs) return false
    if (hasInterludeDots || (abs(targetPosMs - currentSmoothMs) >= WORD_SYNC_IDLE_TICK_THRESHOLD_MS)) {
        return true
    }
    if (!lyrics.isWordSynced || lyrics.lines.isEmpty()) return true
    return hasLineNearPosition(lyrics, targetPosMs, boundaryMarginMs)
}

internal fun resolveInitialSyncedClockPosMs(
    livePosMs: Long?,
    anchorSongId: Long?,
    expectedSongId: Long,
    flowPosMs: Long,
): Long {
    if (livePosMs != null) return livePosMs.coerceAtLeast(0L)
    if ((anchorSongId != null) && (anchorSongId != expectedSongId)) return 0L
    return flowPosMs.coerceAtLeast(0L)
}

internal fun shouldSnapLiveClockFromPositionFlow(
    flowPosMs: Long,
    previousFlowPosMs: Long,
    elapsedFlowNs: Long,
    playbackSpeed: Float,
    clockAnchorPosMs: Long,
    isSeekPending: Boolean,
    snapThresholdMs: Long = WORD_SYNC_SEEK_SNAP_THRESHOLD_MS,
): Boolean {
    if (abs(flowPosMs - clockAnchorPosMs) <= snapThresholdMs) return false
    if (isSeekPending) return true
    if (previousFlowPosMs == Long.MIN_VALUE) return false
    val signedStepMs = flowPosMs - previousFlowPosMs
    if (signedStepMs < -snapThresholdMs) return true
    val safeSpeed = if ((playbackSpeed > 0f) && playbackSpeed.isFinite()) playbackSpeed else 1f
    val expectedMaxForwardMs = if (elapsedFlowNs > 0L) {
        ((elapsedFlowNs * safeSpeed) / NANOS_PER_MS_DOUBLE).toLong() + snapThresholdMs
    } else {
        snapThresholdMs
    }
    return signedStepMs > expectedMaxForwardMs
}

internal fun resolveNonVsyncFlowPositionMs(
    flowPosMs: Long,
    previousFlowPosMs: Long,
    livePosMs: Long?,
    currentSmoothPosMs: Long,
    isSeekPending: Boolean,
    isPlaying: Boolean,
): Long {
    if (isSeekPending && (abs(flowPosMs - currentSmoothPosMs) > WORD_SYNC_SEEK_SNAP_THRESHOLD_MS)) {
        return flowPosMs.coerceAtLeast(0L)
    }
    val candidate = (livePosMs ?: flowPosMs).coerceAtLeast(0L)
    if (!isPlaying) return candidate
    if ((previousFlowPosMs == Long.MIN_VALUE) && (livePosMs == null) && (flowPosMs > WORD_SYNC_SEEK_SNAP_THRESHOLD_MS)) {
        return candidate
    }
    val delta = candidate - currentSmoothPosMs
    return if ((delta < 0L) && (abs(delta) <= WORD_SYNC_BACKWARD_HOLD_TOLERANCE_MS)) {
        currentSmoothPosMs
    } else {
        candidate
    }
}

internal fun hasLineNearPosition(
    lyrics: LyricDocument,
    posMs: Long,
    marginMs: Long,
): Boolean {
    val lines = lyrics.lines
    for (i in lines.indices) {
        val line = lines[i]
        if (line.words.isEmpty()) continue
        val effectiveStart = resolveEffectiveLineStartMs(line, isWordSynced = true)
        val effectiveEnd = maxOf(line.endMs, line.words.maxOf { it.endMs })
        if ((posMs >= (effectiveStart - marginMs)) && (posMs <= (effectiveEnd + marginMs))) {
            return true
        }
        if (line.startMs > (posMs + marginMs)) break
    }
    return false
}

// ═══ Smooth VSync Clock Effect ═══
@Composable
internal fun SyncedLyricsSmoothClockEffect(
    songId: Long,
    lyrics: LyricDocument,
    currentPositionMsFlow: StateFlow<Long>,
    isPanelActive: Boolean,
    isPlaying: Boolean,
    animationsEnabled: Boolean,
    lifecycleOwner: LifecycleOwner,
    anchorPosRef: LongArray,
    hasClockAdvancedRef: BooleanArray,
    smoothPositionMsState: MutableLongState,
    hasInterludeDots: Boolean = false,
    wordSyncOffsetMs: Long = 0L,
    transitionIndex: LyricStateTransitionIndex? = null,
) {
    val useVSyncClock = isPlaying && animationsEnabled && (lyrics.isWordSynced || hasInterludeDots)
    val useLineSyncWakeup = isPlaying && !useVSyncClock && (transitionIndex != null)
    val presentationLead = rememberLyricsPresentationLeadProvider(
        active = isPanelActive && useVSyncClock,
        continuous = useVSyncClock,
    )

    LaunchedEffect(
        songId,
        lyrics,
        currentPositionMsFlow,
        isPanelActive,
        isPlaying,
        animationsEnabled,
        hasInterludeDots,
        wordSyncOffsetMs,
        transitionIndex,
        lifecycleOwner,
        presentationLead,
    ) {
        if (!isPanelActive) {
            smoothPositionMsState.longValue = currentPositionMsFlow.value
            return@LaunchedEffect
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val clock = LyricsPlaybackClock()
            val startNanos = SystemClock.elapsedRealtimeNanos()
            val initialAnchor = PlaybackServiceGateway.peekLiveClockAnchor()
            val initialLive = PlaybackServiceGateway.getLivePlayerPositionMsForSong(songId)
            val initialPos = resolveInitialSyncedClockPosMs(
                livePosMs = initialLive,
                anchorSongId = initialAnchor?.songId,
                expectedSongId = songId,
                flowPosMs = currentPositionMsFlow.value,
            )
            clock.reset(initialPos, startNanos)
            anchorPosRef[0] = initialPos
            anchorPosRef[1] = startNanos
            if (initialPos > 0L) hasClockAdvancedRef[0] = true
            smoothPositionMsState.longValue = initialPos

            var liveReaderActive = initialLive != null
            var lastClockWriteNanos = startNanos
            var externalSeekAnchorNanos = Long.MIN_VALUE
            var lineWakeupJob: Job? = null
            val lineWakeupWindow = LongArray(2)

            fun scheduleLineSyncWakeup(samplePosMs: Long, sampleNanos: Long) {
                lineWakeupJob?.cancel()
                lineWakeupJob = null
                val index = transitionIndex ?: return
                if (!useLineSyncWakeup) return
                lineWakeupJob = launch {
                    var anchorMs = samplePosMs
                    var anchorNs = sampleNanos
                    while (isActive) {
                        val rawSpeed = PlaybackServiceGateway.getLivePlaybackSpeed()
                        val safeSpeed = if ((rawSpeed > 0f) && rawSpeed.isFinite()) rawSpeed else 1f
                        val elapsedMs = ((SystemClock.elapsedRealtimeNanos() - anchorNs)
                            .coerceAtLeast(0L).toDouble() * safeSpeed / NANOS_PER_MS_DOUBLE).toLong()
                        val curPosMs = (anchorMs + elapsedMs).coerceAtLeast(0L)
                        index.fillWindow(curPosMs + wordSyncOffsetMs, lineWakeupWindow)
                        val delayMs = computeLineSyncWakeupDelayMs(
                            effectivePosMs = curPosMs + wordSyncOffsetMs,
                            nextBoundaryMs = lineWakeupWindow[1],
                            playbackSpeed = safeSpeed,
                        ) ?: break
                        delay(delayMs)
                        val wakeNanos = SystemClock.elapsedRealtimeNanos()
                        val projectedElapsedMs = ((wakeNanos - anchorNs)
                            .coerceAtLeast(0L).toDouble() * safeSpeed / NANOS_PER_MS_DOUBLE).toLong()
                        val estimatedPosMs = (anchorMs + projectedElapsedMs).coerceAtLeast(0L)
                        val rawLive = PlaybackServiceGateway.getLivePlayerPositionMsForSong(songId)
                        val pendingSeek = PlaybackServiceGateway.hasPendingUserSeekForSong(songId)
                        val resolvedPos = if (!pendingSeek && (rawLive != null) &&
                            shouldAcceptLivePositionMs(rawLive, estimatedPosMs, elapsedSinceAnchorNs = 0L, isSeekPending = false)
                        ) {
                            rawLive
                        } else {
                            estimatedPosMs
                        }
                        if (resolvedPos > smoothPositionMsState.longValue) {
                            smoothPositionMsState.longValue = resolvedPos
                        }
                        anchorMs = resolvedPos
                        anchorNs = wakeNanos
                        anchorPosRef[0] = resolvedPos
                        anchorPosRef[1] = wakeNanos
                    }
                }
            }

            if (useLineSyncWakeup) {
                scheduleLineSyncWakeup(initialPos, startNanos)
            }

            launch {
                var previousFlowPosMs = Long.MIN_VALUE
                var previousFlowNanos = SystemClock.elapsedRealtimeNanos()
                currentPositionMsFlow.collect { pos ->
                    val nowNanos = SystemClock.elapsedRealtimeNanos()
                    val livePos = PlaybackServiceGateway.getLivePlayerPositionMsForSong(songId)
                    val isSeekPending = PlaybackServiceGateway.hasPendingUserSeekForSong(songId)
                    if (!useVSyncClock) {
                        val resolvedPos = resolveNonVsyncFlowPositionMs(
                            flowPosMs = pos,
                            previousFlowPosMs = previousFlowPosMs,
                            livePosMs = livePos,
                            currentSmoothPosMs = smoothPositionMsState.longValue,
                            isSeekPending = isSeekPending,
                            isPlaying = isPlaying,
                        )
                        previousFlowPosMs = pos
                        previousFlowNanos = nowNanos
                        clock.reset(resolvedPos, nowNanos)
                        anchorPosRef[0] = resolvedPos
                        anchorPosRef[1] = nowNanos
                        lastClockWriteNanos = nowNanos
                        hasClockAdvancedRef[0] = resolvedPos > 0L
                        smoothPositionMsState.longValue = resolvedPos
                        scheduleLineSyncWakeup(resolvedPos, nowNanos)
                        return@collect
                    }
                    val speed = PlaybackServiceGateway.getLivePlaybackSpeed()
                    val elapsedFlowNs = (nowNanos - previousFlowNanos).coerceAtLeast(0L)
                    if (liveReaderActive) {
                        val shouldSnap = shouldSnapLiveClockFromPositionFlow(
                            flowPosMs = pos,
                            previousFlowPosMs = previousFlowPosMs,
                            elapsedFlowNs = elapsedFlowNs,
                            playbackSpeed = speed,
                            clockAnchorPosMs = clock.anchorPosMs,
                            isSeekPending = isSeekPending,
                        )
                        previousFlowPosMs = pos
                        previousFlowNanos = nowNanos
                        if (shouldSnap) {
                            clock.reset(pos, nowNanos)
                            anchorPosRef[0] = pos
                            anchorPosRef[1] = nowNanos
                            externalSeekAnchorNanos = nowNanos
                            lastClockWriteNanos = nowNanos
                            hasClockAdvancedRef[0] = pos > 0L
                            smoothPositionMsState.longValue = pos
                        }
                        return@collect
                    }
                    previousFlowPosMs = pos
                    previousFlowNanos = nowNanos
                    if (pos > 0L) {
                        hasClockAdvancedRef[0] = true
                    } else if (clock.anchorPosMs > WORD_SYNC_SEEK_SNAP_THRESHOLD_MS) {
                        hasClockAdvancedRef[0] = false
                    }
                    val leadMs = scaleDisplayLeadMs(presentationLead.leadMs(), speed)
                    val nextPos = clock.sampleFlow(
                        flowPosMs = pos,
                        nowNanos = nowNanos,
                        playbackSpeed = speed,
                        displayLeadMs = leadMs,
                        isPlaying = true,
                    )
                    anchorPosRef[0] = clock.anchorPosMs
                    anchorPosRef[1] = clock.anchorNanos
                    lastClockWriteNanos = clock.anchorNanos
                    smoothPositionMsState.longValue = nextPos
                }
            }

            if (useVSyncClock) {
                launch {
                    while (true) {
                        withFrameNanos { frameTimeNanos ->
                            val nowNanos = SystemClock.elapsedRealtimeNanos()
                            if (anchorPosRef[1] != lastClockWriteNanos) {
                                clock.reset(anchorPosRef[0], anchorPosRef[1])
                                externalSeekAnchorNanos = anchorPosRef[1]
                                lastClockWriteNanos = anchorPosRef[1]
                            }
                            val isWarmingUp = PlaybackServiceGateway.isHardwareOutputWarmingUp()
                            val speed = PlaybackServiceGateway.getLivePlaybackSpeed()
                            val rawLivePos = PlaybackServiceGateway.getLivePlayerPositionMsForSong(songId)
                            val isSeekPending = PlaybackServiceGateway.hasPendingUserSeekForSong(songId)
                            val elapsedSinceSeekNs = if (externalSeekAnchorNanos != Long.MIN_VALUE) {
                                (nowNanos - externalSeekAnchorNanos).coerceAtLeast(0L)
                            } else {
                                WORD_SYNC_LIVE_SEEK_SETTLE_NS
                            }
                            val acceptedLivePos = if (shouldAcceptLivePositionMs(
                                    livePosMs = rawLivePos,
                                    anchorPosMs = clock.anchorPosMs,
                                    elapsedSinceAnchorNs = elapsedSinceSeekNs,
                                    isSeekPending = isSeekPending,
                                )
                            ) {
                                rawLivePos
                            } else {
                                null
                            }
                            if ((acceptedLivePos != null) && (elapsedSinceSeekNs >= WORD_SYNC_LIVE_SEEK_SETTLE_NS)) {
                                externalSeekAnchorNanos = Long.MIN_VALUE
                            }
                            liveReaderActive = acceptedLivePos != null
                            if ((acceptedLivePos != null) && (acceptedLivePos > 0L)) {
                                hasClockAdvancedRef[0] = true
                            }
                            val leadMs = if (isWarmingUp) {
                                0L
                            } else {
                                scaleDisplayLeadMs(presentationLead.leadMs(frameTimeNanos), speed)
                            }
                            val targetPos = clock.advanceFrame(
                                livePosMs = acceptedLivePos,
                                nowNanos = nowNanos,
                                playbackSpeed = speed,
                                displayLeadMs = leadMs,
                                isPlaying = true,
                                isWarmingUp = isWarmingUp,
                            )
                            anchorPosRef[0] = clock.anchorPosMs
                            anchorPosRef[1] = clock.anchorNanos
                            lastClockWriteNanos = clock.anchorNanos
                            if (shouldPublishSmoothClockTick(
                                    targetPosMs = targetPos,
                                    currentSmoothMs = smoothPositionMsState.longValue,
                                    lyrics = lyrics,
                                    hasInterludeDots = hasInterludeDots,
                                )
                            ) {
                                smoothPositionMsState.longValue = targetPos
                            }
                        }
                    }
                }
            }
        }
    }
}
