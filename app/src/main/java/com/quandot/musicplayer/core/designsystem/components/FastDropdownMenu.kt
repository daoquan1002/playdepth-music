/**
 * FastDropdownMenu — Zero-PopupWindow inline Compose dropdown menu & root overlay host.
 *
 * Renders menus directly in the Compose coordinate system via [FastDropdownOverlayHost]
 * instead of Android `PopupWindow`, eliminating `relayoutWindow` jank and running open/close
 * scale + fade + slide animations purely on the GPU draw phase (`graphicsLayer`).
 */
package com.quandot.musicplayer.core.designsystem.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import kotlin.math.roundToInt

// ═══ Constants ═══
private val FAST_MENU_SHAPE = RoundedCornerShape(20.dp)
private val FAST_ENTER_SLIDE_DP = 8.dp
private val DEFAULT_MENU_SHAPE = RoundedCornerShape(20.dp)
private val DEFAULT_MENU_OFFSET = DpOffset(0.dp, 6.dp)
private val FAST_EXIT_SLIDE_DP = 6.dp
private const val FAST_ENTER_FADE_MS = 150
private const val FAST_EXIT_SCALE_MS = 150
private const val FAST_EXIT_FADE_MS = 140
private const val OVERLAY_Z_INDEX = 100f

// ═══ Overlay Host State ═══
@Stable
internal class FastDropdownEntry(
    val key: Any,
) {
    var expanded by mutableStateOf(false)
    var onDismissRequest by mutableStateOf<() -> Unit>({})
    var modifier by mutableStateOf<Modifier>(Modifier)
    var offset by mutableStateOf(FAST_MENU_OFFSET)
    var shape by mutableStateOf<Shape>(FAST_MENU_SHAPE)
    var containerColor by mutableStateOf(Color.Unspecified)
    var anchorCoordinates by mutableStateOf<LayoutCoordinates?>(null)
    var content by mutableStateOf<@Composable ColumnScope.() -> Unit>({})
}

@Stable
class FastDropdownHostState internal constructor() {
    internal var hostCoordinates by mutableStateOf<LayoutCoordinates?>(null)
    internal var activeEntry by mutableStateOf<FastDropdownEntry?>(null)
}

val LocalFastDropdownHost = staticCompositionLocalOf<FastDropdownHostState?> { null }

/**
 * Root overlay container that hosts [FastDropdownMenu] instances above all app content
 * without creating Android `PopupWindow`s.
 */
@Composable
fun FastDropdownOverlayHost(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val hostState = remember { FastDropdownHostState() }

    CompositionLocalProvider(LocalFastDropdownHost provides hostState) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onPlaced { coords ->
                    hostState.hostCoordinates = coords
                }
        ) {
            content()

            val entry = hostState.activeEntry
            if (entry != null) {
                FastDropdownOverlayLayer(
                    hostState = hostState,
                    entry = entry
                )
            }
        }
    }
}

@Composable
private fun FastDropdownOverlayLayer(
    hostState: FastDropdownHostState,
    entry: FastDropdownEntry
) {
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    val expandedState = remember(entry.key) { MutableTransitionState(false) }
    expandedState.targetState = entry.expanded

    if (!expandedState.currentState && !expandedState.targetState) {
        SideEffect {
            if (hostState.activeEntry === entry && !entry.expanded) {
                hostState.activeEntry = null
            }
        }
        return
    }

    BackHandler(enabled = entry.expanded) {
        entry.onDismissRequest()
    }

    val transition = rememberTransition(expandedState, label = "FastDropdownTransition")
    val enterSlidePx = with(density) { FAST_ENTER_SLIDE_DP.toPx() }
    val exitSlidePx = with(density) { FAST_EXIT_SLIDE_DP.toPx() }

    val scaleState = transition.animateFloat(
        transitionSpec = {
            M3Motion.spatialSpring(
                visibilityThreshold = 0.001f,
                enabled = animationsEnabled,
            )
        },
        label = "FastDropdownScale"
    ) { isExpanded ->
        if (isExpanded) 1f else 0.86f
    }

    val alphaState = transition.animateFloat(
        transitionSpec = {
            if (!animationsEnabled) {
                snap()
            } else if (false isTransitioningTo true) {
                tween(durationMillis = FAST_ENTER_FADE_MS, easing = M3Motion.EmphasizedDecelerate)
            } else {
                tween(durationMillis = FAST_EXIT_FADE_MS, easing = M3Motion.EmphasizedAccelerate)
            }
        },
        label = "FastDropdownAlpha"
    ) { isExpanded ->
        if (isExpanded) 1f else 0f
    }

    var transformOrigin by remember(entry.key) { mutableStateOf(TransformOrigin(1f, 0f)) }
    var openedAbove by remember(entry.key) { mutableStateOf(false) }

    val slideOffsetState = transition.animateFloat(
        transitionSpec = {
            M3Motion.spatialSpring(
                visibilityThreshold = 0.5f,
                enabled = animationsEnabled,
            )
        },
        label = "FastDropdownSlideY"
    ) { isExpanded ->
        if (isExpanded) {
            0f
        } else {
            val distance = if (expandedState.targetState) enterSlidePx else exitSlidePx
            if (openedAbove) distance else -distance
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(OVERLAY_Z_INDEX)
    ) {
        if (entry.expanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(entry.key) {
                        detectTapGestures { entry.onDismissRequest() }
                    }
            )
        }

        val resolvedContainerColor = if (entry.containerColor == Color.Unspecified) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            entry.containerColor
        }

        Surface(
            modifier = entry.modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                    val windowSize = IntSize(constraints.maxWidth, constraints.maxHeight)
                    val menuSize = IntSize(placeable.width, placeable.height)
                    val hostCoords = hostState.hostCoordinates
                    val anchorCoords = entry.anchorCoordinates
                    val anchorBounds = if (
                        hostCoords != null && hostCoords.isAttached &&
                        anchorCoords != null && anchorCoords.isAttached
                    ) {
                        val rect = hostCoords.localBoundingBoxOf(anchorCoords, clipBounds = false)
                        IntRect(
                            left = rect.left.roundToInt(),
                            top = rect.top.roundToInt(),
                            right = rect.right.roundToInt(),
                            bottom = rect.bottom.roundToInt()
                        )
                    } else {
                        IntRect(windowSize.width / 2, 0, windowSize.width / 2, 0)
                    }

                    val placement = calculateFastMenuPlacement(
                        anchorBounds = anchorBounds,
                        windowSize = windowSize,
                        layoutDirection = layoutDirection,
                        menuSize = menuSize,
                        contentOffset = entry.offset,
                        density = density,
                        margin = FAST_WINDOW_MARGIN
                    )
                    transformOrigin = placement.transformOrigin
                    openedAbove = placement.openedAbove

                    layout(constraints.maxWidth, constraints.maxHeight) {
                        placeable.place(placement.offset.x, placement.offset.y)
                    }
                }
                .pointerInput(entry.expanded) {
                    if (!entry.expanded) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
                .graphicsLayer {
                    val s = scaleState.value
                    scaleX = s
                    scaleY = s
                    alpha = alphaState.value
                    translationY = slideOffsetState.value
                    this.transformOrigin = transformOrigin
                },
            shape = entry.shape,
            color = resolvedContainerColor,
            tonalElevation = 2.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        ) {
            Column(
                modifier = Modifier
                    .padding(vertical = 8.dp)
                    .width(IntrinsicSize.Max)
                    .verticalScroll(rememberScrollState()),
                content = entry.content
            )
        }
    }
}

// ═══ Public Composables ═══
@Composable
fun FastDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = FAST_MENU_OFFSET,
    shape: Shape = FAST_MENU_SHAPE,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable ColumnScope.() -> Unit
) {
    val hostState = LocalFastDropdownHost.current ?: return
    val menuKey = remember { Any() }
    val entry = remember(menuKey) { FastDropdownEntry(menuKey) }

    Spacer(
        modifier = Modifier
            .size(0.dp)
            .onPlaced { coords ->
                entry.anchorCoordinates = coords.parentLayoutCoordinates ?: coords
            }
    )

    SideEffect {
        entry.expanded = expanded
        entry.onDismissRequest = onDismissRequest
        entry.modifier = modifier
        entry.offset = offset
        entry.shape = shape
        entry.containerColor = containerColor
        entry.content = content

        if (expanded) {
            hostState.activeEntry = entry
        } else if (hostState.activeEntry === entry) {
            entry.expanded = false
        }
    }

    DisposableEffect(menuKey) {
        onDispose {
            if (hostState.activeEntry === entry) {
                hostState.activeEntry = null
            }
        }
    }
}

@Composable
fun FastDropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true
) {
    val textColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val iconColor = if (enabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minWidth = 112.dp, minHeight = 48.dp)
            .clickable(interactionSource = null, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (leadingIcon != null) {
            CompositionLocalProvider(LocalContentColor provides iconColor) {
                Box(
                    modifier = Modifier.sizeIn(maxWidth = 24.dp, maxHeight = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    leadingIcon()
                }
            }
        }
        Box(modifier = Modifier.weight(1f)) {
            ProvideTextStyle(MaterialTheme.typography.bodyLarge.copy(color = textColor)) {
                text()
            }
        }
        if (trailingIcon != null) {
            CompositionLocalProvider(LocalContentColor provides iconColor) {
                Box(
                    modifier = Modifier.sizeIn(maxWidth = 24.dp, maxHeight = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    trailingIcon()
                }
            }
        }
    }
}

// ═══ App Dropdown Menu Wrapper ═══
/** Dropdown menu wrapper rendering popup options via [FastDropdownMenu]. */
@Composable
fun AppDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DEFAULT_MENU_OFFSET,
    shape: Shape = DEFAULT_MENU_SHAPE,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable ColumnScope.() -> Unit,
) {
    FastDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        shape = shape,
        containerColor = containerColor,
        content = content,
    )
}
