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
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.semantics.Role

// ═══ No-Ripple Composition Locals ═══

/**
 * Zero-allocation [IndicationNodeFactory] that suppresses click indication nodes.
 */
internal object NoIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        object : Modifier.Node() {}

    override fun hashCode(): Int = -1

    override fun equals(other: Any?): Boolean = other === this
}

/**
 * Disables Compose foundation and Material 3 ripple effects for the entire [content] subtree,
 * including nested dialogs, bottom sheets, and dropdown menus.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProvideNoRipple(
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalIndication provides NoIndication,
        LocalRippleConfiguration provides null,
        content = content,
    )
}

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
