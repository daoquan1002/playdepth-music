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
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer

// Internal modules
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.M3Motion


// ═══ Animated Equalizer Indicator ═══

/**
 * Lightweight 3-bar equalizer pulse rendered on the active track thumbnail or track slot.
 * Allocates zero animation loops when paused or off-screen.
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

    val transition = rememberInfiniteTransition(label = "QueueEqPulse")
    val bar0State = transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 460, easing = M3Motion.Standard),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "QueueEqBar0",
    )
    val bar1State = transition.animateFloat(
        initialValue = 0.88f,
        targetValue = 0.28f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 390, easing = M3Motion.Standard),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "QueueEqBar1",
    )
    val bar2State = transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 520, easing = M3Motion.Standard),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "QueueEqBar2",
    )

    Canvas(modifier = modifier.graphicsLayer { }) {
        val barW = size.width * 0.22f
        val gap = (size.width - (barW * 3f)) / 2f
        val corner = CornerRadius(barW / 2f, barW / 2f)
        val h0 = size.height * bar0State.value
        val h1 = size.height * bar1State.value
        val h2 = size.height * bar2State.value
        drawRoundRect(barColor, Offset(0f, size.height - h0), Size(barW, h0), corner)
        drawRoundRect(barColor, Offset(barW + gap, size.height - h1), Size(barW, h1), corner)
        drawRoundRect(barColor, Offset(2f * (barW + gap), size.height - h2), Size(barW, h2), corner)
    }
}
