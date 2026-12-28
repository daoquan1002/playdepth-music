/** HeadsetButtonTapDetector — Pure multi-tap state machine for wired/BT hook media buttons. */
package com.quandot.musicplayer.core.audio

// ═══ Constants & Actions ═══
const val HEADSET_TAP_WINDOW_MS = 350L
private const val TRIPLE_TAP_COUNT = 3

enum class HeadsetTapAction {
    SINGLE_TAP_PLAY_PAUSE,
    DOUBLE_TAP_NEXT,
    TRIPLE_TAP_PREVIOUS,
}

// ═══ Multi-Tap State Machine ═══

/**
 * Tracks consecutive `KEYCODE_HEADSETHOOK` presses and dispatches the resolved [HeadsetTapAction]
 * either immediately upon reaching triple-tap or once [HEADSET_TAP_WINDOW_MS] elapses.
 */
class HeadsetButtonTapDetector(
    private val tapWindowMs: Long = HEADSET_TAP_WINDOW_MS,
    private val scheduleCommit: (delayMs: Long, commit: () -> Unit) -> Any?,
    private val cancelScheduled: (token: Any?) -> Unit,
    private val onAction: (HeadsetTapAction) -> Unit,
) {
    private var tapCount: Int = 0
    private var pendingToken: Any? = null

    fun onTap() {
        cancelScheduled(pendingToken)
        pendingToken = null
        tapCount++
        if (tapCount >= TRIPLE_TAP_COUNT) {
            tapCount = 0
            onAction(HeadsetTapAction.TRIPLE_TAP_PREVIOUS)
            return
        }
        val expectedCount = tapCount
        pendingToken = scheduleCommit(tapWindowMs) {
            if (tapCount != expectedCount) return@scheduleCommit
            tapCount = 0
            pendingToken = null
            when (expectedCount) {
                1 -> onAction(HeadsetTapAction.SINGLE_TAP_PLAY_PAUSE)
                2 -> onAction(HeadsetTapAction.DOUBLE_TAP_NEXT)
                else -> onAction(HeadsetTapAction.TRIPLE_TAP_PREVIOUS)
            }
        }
    }

    fun reset() {
        cancelScheduled(pendingToken)
        pendingToken = null
        tapCount = 0
    }
}
