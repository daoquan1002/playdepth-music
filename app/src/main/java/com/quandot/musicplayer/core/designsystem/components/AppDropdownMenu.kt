/**
 * AppDropdownMenu — Lightweight app dropdown menu wrapper delegating to FastDropdownMenu.
 *
 * @remarks
 * Delegates menu rendering to [FastDropdownMenu] for zero-PopupWindow 60fps overlay positioning
 * with scale-in animations and transform pivot calculations.
 *
 * @see FastDropdownMenu
 * @see FastDropdownMenuItem
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties

// ═══ Default Menu Styling ═══
private val DEFAULT_MENU_SHAPE = RoundedCornerShape(20.dp)
private val DEFAULT_MENU_OFFSET = DpOffset(0.dp, 6.dp)

// ═══ App Dropdown Menu Composable ═══

/**
 * Dropdown menu wrapper rendering popup options via [FastDropdownMenu].
 */
@Composable
fun AppDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DEFAULT_MENU_OFFSET,
    shape: Shape = DEFAULT_MENU_SHAPE,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    shadowElevation: Dp = 0.dp,
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    FastDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        shape = shape,
        containerColor = containerColor,
        shadowElevation = shadowElevation,
        properties = properties,
        content = content,
    )
}
