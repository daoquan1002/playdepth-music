/**
 * QueueEqualizerIndicator — Lightweight 3-bar animated audio equalizer pulse for active queue rows.
 *
 * @remarks
 * Renders an animated 3-bar equalizer pulse on the active track thumbnail. Isolates 60Hz bar height updates in
 * its own RenderNode (`graphicsLayer { }`) so enclosing song rows never redraw during active playback.
 *
 * @see com.quandot.musicplayer.feature.nowplaying.ui.components.TabletInlineQueuePanel
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.PI
import kotlin.math.cos

// Internal modules
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible

// ═══ Constants ═══
private const val MIN_EQ_FRAME_INTERVAL_NS = 28_000_000L // Margin below 33.3ms VSync avoids 44ms jitter drops while holding ~30fps
private const val MAX_EQ_DT_SEC = 0.08f
private const val EQ_PHASE_WRAP_SEC = 180f // Least multiple window keeping bar periods seamless

// ═══ Animated Equalizer Indicator ═══

/**
 * Lightweight 3-bar equalizer pulse rendered on the active track thumbnail or track slot.
 * Allocates zero animation loops when paused or off-screen and caps draw cadence to ~30fps.
 */
@Composable
internal fun QueueEqualizerIndicator(
    isPlaying: Boolean,
    barColor: Color,
    modifier: Modifier = Modifier,
) {
    val shouldAnimate = isPlaying &&
        LocalScreenVisible.current &&
        LocalIsUiForeground.current.value &&
        LocalMotionConfig.current.value.animationsEnabled
    if (!shouldAnimate) {
        Canvas(modifier = modifier.graphicsLayer { }) {
            val barW = size.width * 0.22f
            val gap = (size.width - (barW * 3f)) / 2f
            val corner = CornerRadius(barW / 2f, barW / 2f)
            val h0 = size.height * 0.36f
            val h1 = size.height * 0.62f
            val h2 = size.height * 0.44f
            drawRoundRect(barColor, Offset(0f, size.height - h0), Size(barW, h0), corner)
            drawRoundRect(barColor, Offset(barW + gap, size.height - h1), Size(barW, h1), corner)
            drawRoundRect(barColor, Offset(2f * (barW + gap), size.height - h2), Size(barW, h2), corner)
        }
        return
    }

    val elapsedSecState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var lastCommittedNanos = 0L
        while (true) {
            withFrameNanos { nowNanos ->
                if (lastCommittedNanos == 0L) {
                    lastCommittedNanos = nowNanos
                    return@withFrameNanos
                }
                val deltaNanos = nowNanos - lastCommittedNanos
                if (deltaNanos < MIN_EQ_FRAME_INTERVAL_NS) return@withFrameNanos
                lastCommittedNanos = nowNanos
                val dtSec = (deltaNanos / 1_000_000_000f).coerceIn(0f, MAX_EQ_DT_SEC)
                elapsedSecState.floatValue = (elapsedSecState.floatValue + dtSec) % EQ_PHASE_WRAP_SEC
            }
        }
    }

    Canvas(modifier = modifier.graphicsLayer { }) {
        val t = elapsedSecState.floatValue
        val barW = size.width * 0.22f
        val gap = (size.width - (barW * 3f)) / 2f
        val corner = CornerRadius(barW / 2f, barW / 2f)
        val h0 = size.height * computeEqualizerBarFraction(t, halfPeriodSec = 0.46f, from = 0.25f, to = 0.92f)
        val h1 = size.height * computeEqualizerBarFraction(t, halfPeriodSec = 0.39f, from = 0.88f, to = 0.28f)
        val h2 = size.height * computeEqualizerBarFraction(t, halfPeriodSec = 0.52f, from = 0.35f, to = 0.85f)
        drawRoundRect(barColor, Offset(0f, size.height - h0), Size(barW, h0), corner)
        drawRoundRect(barColor, Offset(barW + gap, size.height - h1), Size(barW, h1), corner)
        drawRoundRect(barColor, Offset(2f * (barW + gap), size.height - h2), Size(barW, h2), corner)
    }
}

// ═══ Pure Helpers ═══
internal fun computeEqualizerBarFraction(
    elapsedSec: Float,
    halfPeriodSec: Float,
    from: Float,
    to: Float,
): Float {
    val phase = (0.5f - (0.5f * cos((PI.toFloat() * elapsedSec) / halfPeriodSec))).coerceIn(0f, 1f)
    return from + ((to - from) * phase)
}
