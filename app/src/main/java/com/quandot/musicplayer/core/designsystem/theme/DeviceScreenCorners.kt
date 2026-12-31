/** DeviceScreenCorners — Reads hardware display rounded corner radii for seamless page transitions. */
package com.quandot.musicplayer.core.designsystem.theme

import android.os.Build
import android.view.RoundedCorner
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp

// ═══ Constants ═══
internal const val DEFAULT_TRANSITION_CORNER_DP = 24f

// ═══ Models & Pure Resolver ═══
@Immutable
internal data class DeviceScreenCornerRadiiPx(
    val topLeft: Float,
    val topRight: Float,
    val bottomRight: Float,
    val bottomLeft: Float,
)

internal fun resolveTransitionCornerRadiiPx(
    topLeft: Int,
    topRight: Int,
    bottomRight: Int,
    bottomLeft: Int,
    fallbackPx: Float,
    includeBottomCorners: Boolean = true,
): DeviceScreenCornerRadiiPx {
    val tl = topLeft.coerceAtLeast(0).toFloat()
    val tr = topRight.coerceAtLeast(0).toFloat()
    val br = bottomRight.coerceAtLeast(0).toFloat()
    val bl = bottomLeft.coerceAtLeast(0).toFloat()
    val hasHardwareRadius = (tl > 0f) || (tr > 0f) || (br > 0f) || (bl > 0f)
    if (!hasHardwareRadius) {
        val safeFallback = fallbackPx.coerceAtLeast(0f)
        return DeviceScreenCornerRadiiPx(
            topLeft = safeFallback,
            topRight = safeFallback,
            bottomRight = if (includeBottomCorners) safeFallback else 0f,
            bottomLeft = if (includeBottomCorners) safeFallback else 0f,
        )
    }
    return DeviceScreenCornerRadiiPx(
        topLeft = tl,
        topRight = tr,
        bottomRight = if (includeBottomCorners) br else 0f,
        bottomLeft = if (includeBottomCorners) bl else 0f,
    )
}

internal fun resolveUniformTransitionCornerRadiusPx(
    topLeft: Int,
    topRight: Int,
    bottomRight: Int,
    bottomLeft: Int,
    fallbackPx: Float,
): Float {
    val topMax = maxOf(topLeft.coerceAtLeast(0), topRight.coerceAtLeast(0)).toFloat()
    if (topMax > 0f) return topMax
    val bottomMax = maxOf(bottomRight.coerceAtLeast(0), bottomLeft.coerceAtLeast(0)).toFloat()
    if (bottomMax > 0f) return bottomMax
    return fallbackPx.coerceAtLeast(0f)
}

// ═══ Compose Reader ═══
/**
 * Returns a physical [Shape] matching the current display's hardware rounded corners on Android 12+
 * (`API 31+`), falling back to [DEFAULT_TRANSITION_CORNER_DP] when unavailable or unreported.
 * Uses a uniform [RoundedCornerShape] when [includeBottomCorners] is `true` so Compose keeps
 * hardware `RoundRect` outline clipping without triggering slow `Path` clipping on older HWUI.
 */
@Composable
fun rememberDeviceCornerShape(
    includeBottomCorners: Boolean = true,
): Shape {
    val view = LocalView.current
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val containerSize = LocalWindowInfo.current.containerSize
    return remember(
        view,
        config.orientation,
        density.density,
        containerSize.width,
        containerSize.height,
        includeBottomCorners,
    ) {
        val fallbackPx = with(density) { DEFAULT_TRANSITION_CORNER_DP.dp.toPx() }
        val rawRadii = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val insets = view.rootWindowInsets
            DeviceScreenCornerRadiiPx(
                topLeft = (insets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius ?: 0)
                    .coerceAtLeast(0).toFloat(),
                topRight = (insets?.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)?.radius ?: 0)
                    .coerceAtLeast(0).toFloat(),
                bottomRight = (insets?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0)
                    .coerceAtLeast(0).toFloat(),
                bottomLeft = (insets?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0)
                    .coerceAtLeast(0).toFloat(),
            )
        } else {
            DeviceScreenCornerRadiiPx(0f, 0f, 0f, 0f)
        }
        if (includeBottomCorners) {
            val uniformPx = resolveUniformTransitionCornerRadiusPx(
                topLeft = rawRadii.topLeft.toInt(),
                topRight = rawRadii.topRight.toInt(),
                bottomRight = rawRadii.bottomRight.toInt(),
                bottomLeft = rawRadii.bottomLeft.toInt(),
                fallbackPx = fallbackPx,
            )
            RoundedCornerShape(uniformPx)
        } else {
            val radii = resolveTransitionCornerRadiiPx(
                topLeft = rawRadii.topLeft.toInt(),
                topRight = rawRadii.topRight.toInt(),
                bottomRight = rawRadii.bottomRight.toInt(),
                bottomLeft = rawRadii.bottomLeft.toInt(),
                fallbackPx = fallbackPx,
                includeBottomCorners = false,
            )
            AbsoluteRoundedCornerShape(
                topLeft = radii.topLeft,
                topRight = radii.topRight,
                bottomRight = radii.bottomRight,
                bottomLeft = radii.bottomLeft,
            )
        }
    }
}
