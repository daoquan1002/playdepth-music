/** InterludeCountdownDots — Apple Music-style 3-dot intro and interlude countdown indicator. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

// ═══ Constants ═══
private const val DOT_COUNT = 3
private const val DOT_MIN_ALPHA = 0.24f
private const val DOT_ALPHA_SPAN = 0.76f
private const val DOT_BASE_RADIUS_DP = 5.2f
private const val DOT_SPACING_DP = 18f
private const val DOT_SWELL_FACTOR = 0.14f

// ═══ Composable ═══
@Composable
internal fun InterludeCountdownDots(
    gap: InterludeGap,
    smoothPositionMsState: State<Long>,
    effectiveAnticipationMs: Long,
    alignmentMode: String,
    isSecondaryAgent: Boolean,
    primaryContentColor: Color,
    isPlaying: Boolean,
    animationsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val isCentered = alignmentMode == "center"
    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(26.dp)
            .padding(horizontal = 4.dp)
            .drawWithCache {
                val radiusPx = DOT_BASE_RADIUS_DP.dp.toPx()
                val spacingPx = DOT_SPACING_DP.dp.toPx()
                val groupWidthPx = spacingPx * (DOT_COUNT - 1)
                val startX = when {
                    isCentered -> (size.width - groupWidthPx) / 2f
                    isSecondaryAgent -> size.width - groupWidthPx - radiusPx
                    else -> radiusPx
                }
                val centerY = size.height / 2f
                val durationMs = gap.durationMs.toFloat()

                onDrawBehind {
                    val posMs = smoothPositionMsState.value + effectiveAnticipationMs
                    if ((posMs < gap.startMs) || (posMs >= gap.endMs)) return@onDrawBehind

                    val elapsedMs = (posMs - gap.startMs).toFloat()
                    val overallProgress = (elapsedMs / durationMs).coerceIn(0f, 1f)

                    val remainingMs = (gap.endMs - posMs).toFloat()
                    val enterFactor = if (animationsEnabled && (elapsedMs < INTERLUDE_EXIT_FADE_MS)) {
                        (elapsedMs / INTERLUDE_EXIT_FADE_MS.toFloat()).coerceIn(0f, 1f)
                    } else {
                        1f
                    }
                    val exitFactor = if (animationsEnabled && (remainingMs < INTERLUDE_EXIT_FADE_MS)) {
                        (remainingMs / INTERLUDE_EXIT_FADE_MS.toFloat()).coerceIn(0f, 1f)
                    } else {
                        1f
                    }
                    val visibilityFactor = minOf(enterFactor, exitFactor)

                    for (d in 0 until DOT_COUNT) {
                        val phaseStart = d / DOT_COUNT.toFloat()
                        val localProgress = ((overallProgress - phaseStart) * DOT_COUNT).coerceIn(0f, 1f)
                        val dotAlpha = (DOT_MIN_ALPHA + (DOT_ALPHA_SPAN * localProgress)) * visibilityFactor
                        val swell = if (animationsEnabled && isPlaying && (localProgress > 0f) && (localProgress < 1f)) {
                            1f + (DOT_SWELL_FACTOR * sin(localProgress * PI).toFloat())
                        } else {
                            1f
                        }
                        val dotRadius = radiusPx * swell * (0.65f + (0.35f * visibilityFactor))
                        drawCircle(
                            color = primaryContentColor.copy(alpha = dotAlpha.coerceIn(0f, 1f)),
                            radius = dotRadius,
                            center = Offset(x = startX + (d * spacingPx), y = centerY),
                        )
                    }
                }
            },
    )
}
