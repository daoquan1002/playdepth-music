/** LyricsDisplaySync — Display pipeline presentation-lead provider for frame-accurate lyrics sync. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import android.os.Build
import android.view.Choreographer
import android.view.Display
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import kotlin.math.roundToLong

// ═══ Constants ═══
internal const val MAX_DISPLAY_PRESENTATION_LEAD_MS = 80L
private const val DEFAULT_REFRESH_RATE_HZ = 60f
private const val FRAME_SPAN_SMOOTHING_DIVISOR = 8L
private const val NANOS_PER_SECOND = 1_000_000_000.0
private const val NANOS_PER_MS_LONG = 1_000_000L

// ═══ Presentation Lead Contract ═══
internal interface LyricsPresentationLeadProvider {
    fun leadMs(frameTimeNanos: Long = 0L): Long
}

internal object ZeroLyricsPresentationLeadProvider : LyricsPresentationLeadProvider {
    override fun leadMs(frameTimeNanos: Long): Long = 0L
}

internal fun scaleDisplayLeadMs(leadMs: Long, playbackSpeed: Float): Long {
    if (leadMs <= 0L) return 0L
    val safeSpeed = if ((playbackSpeed > 0f) && playbackSpeed.isFinite()) playbackSpeed else 1f
    return (leadMs.toDouble() * safeSpeed.toDouble())
        .roundToLong()
        .coerceIn(0L, MAX_DISPLAY_PRESENTATION_LEAD_MS)
}

@Composable
internal fun rememberLyricsPresentationLeadProvider(
    active: Boolean,
    continuous: Boolean,
): LyricsPresentationLeadProvider {
    val view = LocalView.current
    val provider = remember(view) { AndroidLyricsPresentationLeadProvider(view) }
    DisposableEffect(provider, active, continuous) {
        if (active) {
            provider.start(continuous)
        } else {
            provider.stop()
        }
        onDispose {
            provider.stop()
        }
    }
    return if (active) provider else ZeroLyricsPresentationLeadProvider
}

// ═══ Android Choreographer Implementation ═══
private interface VsyncTracker {
    fun start()
    fun stop()
}

private class AndroidLyricsPresentationLeadProvider(
    private val view: View,
) : LyricsPresentationLeadProvider {
    private var smoothedFrameSpanNs = Long.MIN_VALUE
    private var sampledRefreshPeriodNs = 0L
    private var active = false
    private var continuous = false
    private val vsyncTracker: VsyncTracker? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Api33VsyncTracker()
    } else {
        null
    }

    fun start(continuous: Boolean) {
        this.active = true
        this.continuous = continuous
        vsyncTracker?.start()
    }

    fun stop() {
        this.active = false
        this.continuous = false
        vsyncTracker?.stop()
    }

    override fun leadMs(frameTimeNanos: Long): Long {
        val display = view.display
        val refreshPeriodNs = refreshPeriodNanos(display)
        val halfRefreshNs = refreshPeriodNs / 2L
        if ((smoothedFrameSpanNs > 0L) && (sampledRefreshPeriodNs != refreshPeriodNs)) {
            smoothedFrameSpanNs = Long.MIN_VALUE
            if (active) vsyncTracker?.start()
        }
        val spanNs = if (smoothedFrameSpanNs > 0L) {
            smoothedFrameSpanNs
        } else {
            fallbackPipelineNanos(display, refreshPeriodNs)
        }
        val leadNs = if (frameTimeNanos > 0L) {
            val nowNs = System.nanoTime()
            var targetPresentNs = frameTimeNanos + spanNs
            if ((targetPresentNs - nowNs) < halfRefreshNs) {
                val missedFrames = ((nowNs + halfRefreshNs - targetPresentNs) / refreshPeriodNs) + 1L
                targetPresentNs += missedFrames * refreshPeriodNs
            }
            targetPresentNs - nowNs + halfRefreshNs
        } else {
            spanNs + halfRefreshNs
        }
        return (leadNs / NANOS_PER_MS_LONG).coerceIn(0L, MAX_DISPLAY_PRESENTATION_LEAD_MS)
    }

    private fun refreshPeriodNanos(display: Display?): Long {
        val rate = display?.refreshRate?.takeIf { it.isFinite() && (it >= 1f) } ?: DEFAULT_REFRESH_RATE_HZ
        return (NANOS_PER_SECOND / rate.toDouble()).roundToLong().coerceAtLeast(1L)
    }

    private fun fallbackPipelineNanos(display: Display?, refreshPeriodNs: Long): Long {
        if (display == null) return refreshPeriodNs * 2L
        val deadlineNs = display.presentationDeadlineNanos.coerceAtLeast(0L)
        val appOffsetNs = display.appVsyncOffsetNanos.coerceIn(0L, refreshPeriodNs)
        val appFrameNs = (refreshPeriodNs - appOffsetNs).coerceAtLeast(0L)
        return (appFrameNs + deadlineNs).coerceAtLeast(refreshPeriodNs)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private inner class Api33VsyncTracker : VsyncTracker, Choreographer.VsyncCallback {
        private val choreographer = Choreographer.getInstance()

        override fun start() {
            choreographer.removeVsyncCallback(this)
            choreographer.postVsyncCallback(this)
        }

        override fun stop() {
            choreographer.removeVsyncCallback(this)
        }

        override fun onVsync(data: Choreographer.FrameData) {
            val frameTimeNs = data.frameTimeNanos
            val expectedPresentNs = data.preferredFrameTimeline.expectedPresentationTimeNanos
            if (expectedPresentNs > frameTimeNs) {
                val spanNs = expectedPresentNs - frameTimeNs
                val refreshPeriodNs = refreshPeriodNanos(view.display)
                smoothedFrameSpanNs = if ((smoothedFrameSpanNs == Long.MIN_VALUE) || (sampledRefreshPeriodNs != refreshPeriodNs)) {
                    spanNs
                } else {
                    smoothedFrameSpanNs + ((spanNs - smoothedFrameSpanNs) / FRAME_SPAN_SMOOTHING_DIVISOR)
                }
                sampledRefreshPeriodNs = refreshPeriodNs
            }
            if (active && continuous) {
                choreographer.postVsyncCallback(this)
            }
        }
    }
}
