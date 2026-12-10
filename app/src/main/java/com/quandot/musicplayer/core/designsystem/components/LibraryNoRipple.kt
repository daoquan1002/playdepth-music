/**
 * LibraryNoRipple — Ripple-free clickable modifier extensions and surface wrappers for library cards.
 *
 * @remarks
 * Provides a ripple-free click modifier ([noRippleClickable]) and surface wrapper ([NoRippleSurface])
 * that avoids allocating ripple indication nodes on custom card list items.
 *
 * @see noRippleClickable
 * @see NoRippleSurface
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role

// ═══ No-Ripple Clickable Modifier ═══

/**
 * Modifier extension applying a clickable gesture without default ripple indication highlights.
 */
internal fun Modifier.noRippleClickable(
    enabled: Boolean = true,
    role: Role? = null,
    onClick: () -> Unit,
): Modifier = clickable(
    interactionSource = null,
    indication = null,
    enabled = enabled,
    role = role,
    onClick = onClick,
)

// ═══ No-Ripple Surface Composable ═══

/**
 * Lightweight clipped background wrapper applying [noRippleClickable] without Material `Surface` overhead.
 */
@Suppress("FunctionNaming")
@Composable
internal fun NoRippleSurface(
    onClick: () -> Unit,
    shape: Shape,
    color: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(color)
            .noRippleClickable(role = Role.Button, onClick = onClick),
        propagateMinConstraints = true,
    ) {
        content()
    }
}
