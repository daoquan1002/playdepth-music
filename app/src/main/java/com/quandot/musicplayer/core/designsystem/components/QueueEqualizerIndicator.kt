/** QueueEqualizerIndicator — Lightweight 3-bar animated audio equalizer pulse for active queue rows. */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.cos

import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible

// ═══ Constants ═══
private const val MAX_EQ_DT_SEC = 0.08f
private const val EQ_PHASE_WRAP_SEC = 287.04f

// ═══ Animated Equalizer Indicator ═══

/**
 * Lightweight 3-bar equalizer pulse rendered on the active track thumbnail or track slot.
 * Allocates zero animation loops when paused or off-screen and updates at native VSync cadence.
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
        Spacer(
            modifier = modifier.drawWithCache {
                val barW = size.width * 0.22f
                val gap = (size.width - (barW * 3f)) / 2f
                val corner = CornerRadius(barW / 2f, barW / 2f)
                val h0 = size.height * 0.36f
                val h1 = size.height * 0.62f
                val h2 = size.height * 0.44f
                val bar0TopLeft = Offset(0f, size.height - h0)
                val bar0Size = Size(barW, h0)
                val bar1TopLeft = Offset(barW + gap, size.height - h1)
                val bar1Size = Size(barW, h1)
                val bar2TopLeft = Offset(2f * (barW + gap), size.height - h2)
                val bar2Size = Size(barW, h2)
                onDrawBehind {
                    drawRoundRect(barColor, bar0TopLeft, bar0Size, corner)
                    drawRoundRect(barColor, bar1TopLeft, bar1Size, corner)
                    drawRoundRect(barColor, bar2TopLeft, bar2Size, corner)
                }
            },
        )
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
                lastCommittedNanos = nowNanos
                val dtSec = (deltaNanos / 1_000_000_000f).coerceIn(0f, MAX_EQ_DT_SEC)
                elapsedSecState.floatValue = (elapsedSecState.floatValue + dtSec) % EQ_PHASE_WRAP_SEC
            }
        }
    }

    Spacer(
        modifier = modifier.drawWithCache {
            val barW = size.width * 0.22f
            val gap = (size.width - (barW * 3f)) / 2f
            val corner = CornerRadius(barW / 2f, barW / 2f)
            val x1 = barW + gap
            val x2 = 2f * x1
            onDrawBehind {
                val t = elapsedSecState.floatValue
                val h0 = size.height * computeEqualizerBarFraction(t, halfPeriodSec = 0.46f, from = 0.25f, to = 0.92f)
                val h1 = size.height * computeEqualizerBarFraction(t, halfPeriodSec = 0.39f, from = 0.88f, to = 0.28f)
                val h2 = size.height * computeEqualizerBarFraction(t, halfPeriodSec = 0.52f, from = 0.35f, to = 0.85f)
                drawRoundRect(barColor, Offset(0f, size.height - h0), Size(barW, h0), corner)
                drawRoundRect(barColor, Offset(x1, size.height - h1), Size(barW, h1), corner)
                drawRoundRect(barColor, Offset(x2, size.height - h2), Size(barW, h2), corner)
            }
        },
    )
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
