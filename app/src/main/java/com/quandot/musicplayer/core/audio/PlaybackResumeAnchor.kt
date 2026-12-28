/** PlaybackResumeAnchor — Pure position anchor tracker and force-flush seek planner for focus and route transitions. */
package com.quandot.musicplayer.core.audio

import androidx.media3.common.C
import androidx.media3.common.Player

// ═══ Constants ═══
private const val MICROS_PER_MILLISECOND = 1_000L

// ═══ State & Contracts ═══
internal data class PlaybackResumeAnchor(
    val mediaId: String,
    val positionMs: Long,
    val reason: String,
)

internal data class ResumeSeekPlan(
    val anchorPosMs: Long,
    val seekTargetMs: Long,
    val forceSinkReconfigureAtZero: Boolean,
    val reason: String,
)

// ═══ Pure Helpers ═══
/**
 * Converts a Media3 renderer-timeline timestamp (`presentationTimeUs` / `AudioSink` clock) into
 * window/media milliseconds by subtracting the active `outputStreamOffsetUs`. Returns `null` when
 * the offset is unknown or precedes the renderer clock so callers safely fall back to player time.
 */
internal fun resolveMediaPositionMsFromRendererUs(
    rendererPosUs: Long,
    streamOffsetUs: Long,
): Long? {
    if ((rendererPosUs == C.TIME_UNSET) || (rendererPosUs < 0L)) return null
    if ((streamOffsetUs == C.TIME_UNSET) || (streamOffsetUs < 0L)) return null
    if (rendererPosUs < streamOffsetUs) return null
    return (rendererPosUs - streamOffsetUs) / MICROS_PER_MILLISECOND
}

/**
 * Computes a seek target that guarantees ExoPlayer flushes the active audio renderer and
 * downstream sink instead of hitting `ExoPlayerImplInternal.seekToInternal`'s same-millisecond
 * no-op short-circuit when the buffered tail was discarded without advancing `playbackInfo.positionUs`.
 */
internal fun computeForceFlushSeekPositionMs(
    anchorPosMs: Long,
    currentPosMs: Long,
): Long {
    val safeAnchor = anchorPosMs.coerceAtLeast(0L)
    val safeCurrent = currentPosMs.coerceAtLeast(0L)
    if (safeAnchor != safeCurrent) return safeAnchor
    return if (safeAnchor > 0L) safeAnchor - 1L else 0L
}

// ═══ Anchor Tracker ═══
internal class PlaybackResumeAnchorTracker {
    var activeAnchor: PlaybackResumeAnchor? = null
        private set

    fun capture(
        mediaId: String?,
        positionMs: Long,
        reason: String,
    ): Boolean {
        if (mediaId.isNullOrBlank()) return false
        val clamped = positionMs.coerceAtLeast(0L)
        val existing = activeAnchor
        if ((existing != null) && (existing.mediaId == mediaId)) {
            if (clamped < existing.positionMs) {
                activeAnchor = existing.copy(positionMs = clamped, reason = reason)
                return true
            }
            return false
        }
        activeAnchor = PlaybackResumeAnchor(
            mediaId = mediaId,
            positionMs = clamped,
            reason = reason,
        )
        return true
    }

    fun clear() {
        activeAnchor = null
    }

    fun clearIfMediaChanged(currentMediaId: String?) {
        val existing = activeAnchor ?: return
        if (existing.mediaId != currentMediaId) {
            activeAnchor = null
        }
    }

    fun peekForMedia(currentMediaId: String?): PlaybackResumeAnchor? {
        val existing = activeAnchor ?: return null
        return if (existing.mediaId == currentMediaId) existing else null
    }

    fun consumeForResume(
        currentMediaId: String?,
        currentPosMs: Long,
        playbackState: Int,
    ): ResumeSeekPlan? {
        val anchor = activeAnchor ?: return null
        activeAnchor = null
        if (currentMediaId.isNullOrBlank() || (currentMediaId != anchor.mediaId)) {
            return null
        }
        if ((playbackState == Player.STATE_IDLE) || (playbackState == Player.STATE_ENDED)) {
            return null
        }
        val safeCurrent = currentPosMs.coerceAtLeast(0L)
        val seekTarget = computeForceFlushSeekPositionMs(anchor.positionMs, safeCurrent)
        val forceAtZero = (anchor.positionMs == 0L) && (safeCurrent == 0L)
        return ResumeSeekPlan(
            anchorPosMs = anchor.positionMs,
            seekTargetMs = seekTarget,
            forceSinkReconfigureAtZero = forceAtZero,
            reason = anchor.reason,
        )
    }
}
