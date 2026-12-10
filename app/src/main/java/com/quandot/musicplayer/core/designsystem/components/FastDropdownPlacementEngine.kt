/**
 * FastDropdownPlacementEngine — Popup placement coordinate calculations and transform origin pivoting for FastDropdownMenu.
 *
 * @remarks
 * Calculates exact popup pixel offsets ([calculateFastMenuPlacement]) within window bounds, handling LTR/RTL
 * flips and above/below anchor auto-positioning. Computes transform origins ([calculateFastTransformOrigin]) so scale-in
 * animations pivot smoothly out of the anchor center.
 *
 * @see FastDropdownMenu
 * @see FastDropdownOverlayHost
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// ═══ Placement Constants ═══
internal val FAST_MENU_OFFSET: DpOffset = DpOffset(0.dp, 6.dp)
internal val FAST_WINDOW_MARGIN: Dp = 12.dp

// ═══ Placement Models & Math Engine ═══

/**
 * Calculated popup screen offset, transform pivot origin, and direction flag for dropdown menus.
 */
@Immutable
internal data class FastMenuPlacement(
    val offset: IntOffset,
    val transformOrigin: TransformOrigin,
    val openedAbove: Boolean,
)

/**
 * Calculates menu placement [FastMenuPlacement] given [anchorBounds], [windowSize], and [menuSize].
 */
internal fun calculateFastMenuPlacement(
    anchorBounds: IntRect,
    windowSize: IntSize,
    layoutDirection: LayoutDirection,
    menuSize: IntSize,
    contentOffset: DpOffset,
    density: Density,
    margin: Dp,
): FastMenuPlacement {
    val marginPx = with(density) { margin.roundToPx() }
    val offsetXPx = with(density) { contentOffset.x.roundToPx() } *
        if (layoutDirection == LayoutDirection.Ltr) 1 else -1
    val offsetYPx = with(density) { contentOffset.y.roundToPx() }

    val toRight = anchorBounds.left + offsetXPx
    val toLeft = anchorBounds.right - offsetXPx - menuSize.width
    val maxX = (windowSize.width - menuSize.width - marginPx).coerceAtLeast(marginPx)

    val candidatesX = if (layoutDirection == LayoutDirection.Ltr) {
        if (anchorBounds.left >= windowSize.width / 2) {
            sequenceOf(toLeft, toRight)
        } else {
            sequenceOf(toRight, toLeft)
        }
    } else {
        if (anchorBounds.right <= windowSize.width / 2) {
            sequenceOf(toRight, toLeft)
        } else {
            sequenceOf(toLeft, toRight)
        }
    }
    val x = candidatesX.firstOrNull { it >= marginPx && it + menuSize.width <= windowSize.width - marginPx }
        ?: candidatesX.first().coerceIn(marginPx, maxX)

    val toBottom = anchorBounds.bottom + offsetYPx
    val toTop = anchorBounds.top - offsetYPx - menuSize.height
    val maxY = (windowSize.height - menuSize.height - marginPx).coerceAtLeast(marginPx)
    val y = when {
        toBottom + menuSize.height <= windowSize.height - marginPx -> toBottom
        toTop >= marginPx -> toTop
        else -> toBottom.coerceIn(marginPx, maxY)
    }

    val menuBounds = IntRect(IntOffset(x, y), menuSize)
    val origin = calculateFastTransformOrigin(anchorBounds, menuBounds)
    return FastMenuPlacement(
        offset = IntOffset(x, y),
        transformOrigin = origin,
        openedAbove = menuBounds.bottom <= anchorBounds.top,
    )
}

/**
 * Computes scale/alpha animation pivot [TransformOrigin] relative to [parentBounds] and [menuBounds].
 */
internal fun calculateFastTransformOrigin(
    parentBounds: IntRect,
    menuBounds: IntRect,
): TransformOrigin {
    val pivotX = when {
        menuBounds.left >= parentBounds.right -> 0f
        menuBounds.right <= parentBounds.left -> 1f
        menuBounds.width == 0 -> 1f
        else -> {
            val intersectionCenter =
                (maxOf(parentBounds.left, menuBounds.left) + minOf(parentBounds.right, menuBounds.right)) / 2
            ((intersectionCenter - menuBounds.left).toFloat() / menuBounds.width.toFloat()).coerceIn(0f, 1f)
        }
    }
    val pivotY = when {
        menuBounds.top >= parentBounds.bottom -> 0f
        menuBounds.bottom <= parentBounds.top -> 1f
        menuBounds.height == 0 -> 0f
        else -> {
            val intersectionCenter =
                (maxOf(parentBounds.top, menuBounds.top) + minOf(parentBounds.bottom, menuBounds.bottom)) / 2
            ((intersectionCenter - menuBounds.top).toFloat() / menuBounds.height.toFloat()).coerceIn(0f, 1f)
        }
    }
    return TransformOrigin(pivotX, pivotY)
}
