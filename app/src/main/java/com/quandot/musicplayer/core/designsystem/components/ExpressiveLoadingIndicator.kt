/**
 * ExpressiveLoadingIndicator — Material 3 Expressive morphing-polygon indeterminate loading indicator.
 *
 * @remarks
 * Implements the Material 3 Expressive `LoadingIndicator` choreography (continuous morphing across
 * 7 signature Material shapes — SoftBurst, Cookie9Sided, Pentagon, Pill, Sunny, Cookie4Sided, Oval
 * — paired with a spring-driven 90° twist per 650 ms beat and continuous clockwise rotation).
 * All polygon radii and trigonometric tables are precomputed once globally, and per-frame rendering
 * reuses a single [Path] and coordinate buffers for zero-allocation 60/120 fps drawing.
 */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import kotlin.math.min
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ═══ Public Composables ═══
/**
 * Material 3 Expressive indeterminate loading indicator that smoothly morphs across organic
 * geometric shapes with expressive spring choreography.
 */
@Composable
fun ExpressiveLoadingIndicator(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary
) {
    val shapes = ExpressiveShapeTables.shapes
    val shapeCount = shapes.size

    val currentShapeIndex = remember { mutableIntStateOf(0) }
    val steppedRotation = remember { mutableFloatStateOf(0f) }
    val continuousRotation = remember { mutableFloatStateOf(0f) }
    val morphAnim = remember { Animatable(0f) }

    val isUiForeground = LocalIsUiForeground.current.value
    val isScreenVisible = LocalScreenVisible.current
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val shouldAnimate = isUiForeground && isScreenVisible && animationsEnabled

    LaunchedEffect(shouldAnimate) {
        if (!shouldAnimate) return@LaunchedEffect
        launch {
            var lastNanos = withFrameNanos { it }
            while (true) {
                val nowNanos = withFrameNanos { it }
                val dtSec = ((nowNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNanos = nowNanos
                continuousRotation.floatValue =
                    (continuousRotation.floatValue + dtSec * CONTINUOUS_ROTATION_DEG_PER_SEC) % 360f
            }
        }

        val morphSpring = spring<Float>(
            dampingRatio = 0.6f,
            stiffness = 200f,
            visibilityThreshold = 0.005f
        )
        while (true) {
            val animJob = launch {
                morphAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = morphSpring
                )
            }
            delay(MORPH_INTERVAL_MS)
            animJob.cancel()
            steppedRotation.floatValue = (steppedRotation.floatValue + MORPH_TWIST_DEGREES * morphAnim.value) % 360f
            currentShapeIndex.intValue = (currentShapeIndex.intValue + 1) % shapeCount
            morphAnim.snapTo(0f)
        }
    }

    val path = remember { Path() }
    val xs = remember { FloatArray(SAMPLE_COUNT) }
    val ys = remember { FloatArray(SAMPLE_COUNT) }

    Canvas(
        modifier = modifier
            .size(DEFAULT_INDICATOR_SIZE)
            .semantics(mergeDescendants = true) {
                progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
            }
    ) {
        val shapeIdx = currentShapeIndex.intValue
        val fromRadii = shapes[shapeIdx]
        val toRadii = shapes[(shapeIdx + 1) % shapeCount]
        val morph = morphAnim.value
        val rotationDeg = (continuousRotation.floatValue + steppedRotation.floatValue + MORPH_TWIST_DEGREES * morph) % 360f

        val halfSide = min(size.width, size.height) * 0.5f
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val cosTable = ExpressiveShapeTables.cosTable
        val sinTable = ExpressiveShapeTables.sinTable

        for (i in 0 until SAMPLE_COUNT) {
            val r = (fromRadii[i] + (toRadii[i] - fromRadii[i]) * morph) * halfSide
            xs[i] = cx + cosTable[i] * r
            ys[i] = cy + sinTable[i] * r
        }

        path.rewind()
        val last = SAMPLE_COUNT - 1
        path.moveTo((xs[last] + xs[0]) * 0.5f, (ys[last] + ys[0]) * 0.5f)
        for (i in 0 until SAMPLE_COUNT) {
            val next = if (i == last) 0 else i + 1
            path.quadraticTo(
                xs[i],
                ys[i],
                (xs[i] + xs[next]) * 0.5f,
                (ys[i] + ys[next]) * 0.5f
            )
        }
        path.close()

        rotate(degrees = rotationDeg) {
            drawPath(path = path, color = color)
        }
    }
}
