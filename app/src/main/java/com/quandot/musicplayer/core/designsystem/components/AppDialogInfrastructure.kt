/**
 * AppDialogInfrastructure — Shared dialog properties, width modifiers, edge-to-edge modal sheets, and action rows.
 *
 * @remarks
 * Encapsulates adaptive dialog sizing ([appDialogWidth]), synchronous modal window system bar edge-to-edge
 * synchronization ([SyncDialogSystemBars]), edge-to-edge bottom sheet scaffolding ([AppModalBottomSheet]),
 * pill-only drag isolation, and action row items ([SongActionItem], [InfoRow]).
 *
 * @see SongActionBottomSheet
 * @see UsbDacStatisticsBottomSheet
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import android.os.Build
import android.view.View
import android.view.ViewParent
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo

// ═══ Threshold & Shape Constants ═══
private const val LUMINANCE_THRESHOLD = 0.5f
private val COMPACT_ACTION_SHAPE = RoundedCornerShape(12.dp)

// ═══ Dialog Properties & Width Modifiers ═══

internal val APP_DIALOG_PROPERTIES = DialogProperties(usePlatformDefaultWidth = false)
internal val APP_DIALOG_FIELD_SHAPE = RoundedCornerShape(12.dp)
internal val APP_DIALOG_BUTTON_SHAPE = RoundedCornerShape(14.dp)

/**
 * Applies the uniform dialog width and safe viewport max-height across the app when paired with
 * `usePlatformDefaultWidth = false`.
 */
@Composable
internal fun Modifier.appDialogWidth(): Modifier {
    val (screenWidthDp, screenHeightDp, isLandscape) = rememberAdaptiveLayoutInfo()
    val maxHeight = (screenHeightDp - if (isLandscape) 56 else 48)
        .coerceAtLeast(240)
        .dp
    return if (isLandscape) {
        val landscapeWidth = (screenWidthDp * 0.65f)
            .coerceIn(360f, 560f)
            .coerceAtMost(screenWidthDp * 0.92f)
            .dp
        this
            .width(landscapeWidth)
            .heightIn(max = maxHeight)
    } else {
        this
            .widthIn(min = 300.dp, max = 380.dp)
            .fillMaxWidth(0.92f)
            .heightIn(max = maxHeight)
    }
}

// ═══ System Bar Synchronization Helpers ═══

private class DialogBarSyncCache {
    var window: Window? = null
    var isDarkTheme: Boolean? = null
    var edgeToEdge: Boolean? = null
}

private tailrec fun findDialogWindow(parent: ViewParent?): Window? {
    if (parent == null) return null
    return if (parent is DialogWindowProvider) parent.window else findDialogWindow(parent.parent)
}

private fun applyDialogWindowBars(
    targetWindow: Window,
    targetView: View,
    isDarkTheme: Boolean,
    edgeToEdge: Boolean,
) {
    if (edgeToEdge) {
        WindowCompat.setDecorFitsSystemWindows(targetWindow, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            targetWindow.attributes = targetWindow.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            targetWindow.attributes = targetWindow.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }
    val controller = WindowCompat.getInsetsController(targetWindow, targetView)
    controller.isAppearanceLightStatusBars = !isDarkTheme
    controller.isAppearanceLightNavigationBars = !isDarkTheme
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        targetWindow.isNavigationBarContrastEnforced = false
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            targetWindow.isStatusBarContrastEnforced = false
        }
    }
    @Suppress("DEPRECATION")
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        targetWindow.statusBarColor = android.graphics.Color.TRANSPARENT
        targetWindow.navigationBarColor = android.graphics.Color.TRANSPARENT
    }
}

/**
 * Aligns status and navigation bar contrast and transparency inside modal windows with the in-app theme.
 *
 * Uses [SideEffect] rather than `LaunchedEffect` so transparent system bars and icon contrast are
 * applied on the first rendered frame before the modal enter animation begins.
 */
@Composable
internal fun SyncDialogSystemBars(edgeToEdge: Boolean = false) {
    val view = LocalView.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    val isDarkTheme = ((surfaceColor.red * 0.2126f) + (surfaceColor.green * 0.7152f) + (surfaceColor.blue * 0.0722f)) < LUMINANCE_THRESHOLD
    val cache = remember(view) { DialogBarSyncCache() }

    SideEffect {
        val dialogWindow = findDialogWindow(view.parent)
        if ((dialogWindow != null) &&
            ((cache.window !== dialogWindow) || (cache.isDarkTheme != isDarkTheme) || (cache.edgeToEdge != edgeToEdge))
        ) {
            cache.window = dialogWindow
            cache.isDarkTheme = isDarkTheme
            cache.edgeToEdge = edgeToEdge
            applyDialogWindowBars(dialogWindow, view, isDarkTheme, edgeToEdge)
        }
        if (!view.isAttachedToWindow) {
            view.post {
                findDialogWindow(view.parent)?.let { attachedWindow ->
                    applyDialogWindowBars(attachedWindow, view, isDarkTheme, edgeToEdge)
                }
            }
        }
    }
}

// ═══ Modal Bottom Sheet Infrastructure ═══

/**
 * Coordinates animated programmatic dismissal of an [AppModalBottomSheet] so action clicks slide
 * the sheet down cleanly instead of unmounting it mid-frame.
 */
@OptIn(ExperimentalMaterial3Api::class)
internal class AppModalSheetController(
    val sheetState: SheetState,
    private val scope: CoroutineScope,
    private val animationsEnabled: Boolean,
    private val onDismissRequest: () -> Unit,
    private val isDismissingRef: BooleanArray = booleanArrayOf(false),
    private val allowGestureDismissRef: BooleanArray = booleanArrayOf(true),
) {
    var allowGestureDismiss: Boolean
        get() = allowGestureDismissRef[0]
        set(value) {
            allowGestureDismissRef[0] = value
        }

    fun dismiss(afterDismiss: (() -> Unit)? = null) {
        if (isDismissingRef[0]) return
        isDismissingRef[0] = true
        if (!animationsEnabled) {
            isDismissingRef[0] = false
            onDismissRequest()
            afterDismiss?.invoke()
            return
        }
        scope.launch {
            try {
                if (sheetState.isVisible) {
                    sheetState.hide()
                }
                onDismissRequest()
                afterDismiss?.invoke()
            } finally {
                isDismissingRef[0] = false
            }
        }
    }
}

internal fun shouldAllowSheetValueChange(
    targetIsHidden: Boolean,
    isProgrammaticDismiss: Boolean,
    allowGestureDismiss: Boolean,
): Boolean = !targetIsHidden || isProgrammaticDismiss || allowGestureDismiss

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberAppModalSheetController(
    onDismissRequest: () -> Unit,
): AppModalSheetController {
    val isDismissingRef = remember { booleanArrayOf(false) }
    val allowGestureDismissRef = remember { booleanArrayOf(true) }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            shouldAllowSheetValueChange(
                targetIsHidden = target == SheetValue.Hidden,
                isProgrammaticDismiss = isDismissingRef[0],
                allowGestureDismiss = allowGestureDismissRef[0],
            )
        },
    )
    val scope = rememberCoroutineScope()
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    return remember(sheetState, scope, animationsEnabled, onDismissRequest) {
        AppModalSheetController(
            sheetState = sheetState,
            scope = scope,
            animationsEnabled = animationsEnabled,
            onDismissRequest = onDismissRequest,
            isDismissingRef = isDismissingRef,
            allowGestureDismissRef = allowGestureDismissRef,
        )
    }
}

/**
 * Edge-to-edge elevated modal bottom sheet that extends its surface seamlessly behind transparent
 * 3-button, 2-button, and gesture navigation bars while providing horizontal safe insets and
 * bottom scrollable clearance (`navBottomPadding`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppModalBottomSheet(
    onDismissRequest: () -> Unit,
    controller: AppModalSheetController = rememberAppModalSheetController(onDismissRequest),
    sheetMaxWidth: Dp = BottomSheetDefaults.SheetMaxWidth,
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    dragHandleOnly: Boolean = true,
    content: @Composable ColumnScope.(navBottomPadding: Dp) -> Unit,
) {
    val horizontalSafeInsets = WindowInsets.navigationBars
        .union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Horizontal)
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = Modifier.statusBarsPadding(),
        sheetState = controller.sheetState,
        sheetMaxWidth = sheetMaxWidth,
        shape = shape,
        containerColor = containerColor,
        dragHandle = {
            if (dragHandleOnly) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .trackSheetGestureOrigin(controller, allowDismiss = false)
                            .blockSheetVerticalDrag(),
                    )
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 24.dp)
                            .trackSheetGestureOrigin(controller, allowDismiss = true),
                    ) {
                        BottomSheetDefaults.DragHandle()
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .trackSheetGestureOrigin(controller, allowDismiss = false)
                            .blockSheetVerticalDrag(),
                    )
                }
            } else {
                BottomSheetDefaults.DragHandle()
            }
        },
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        SyncDialogSystemBars(edgeToEdge = true)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (dragHandleOnly) {
                        Modifier
                            .trackSheetGestureOrigin(controller, allowDismiss = false)
                            .nestedScroll(SheetHandleOnlyNestedScrollConnection)
                            .blockSheetVerticalDrag()
                    } else {
                        Modifier
                    },
                )
                .windowInsetsPadding(horizontalSafeInsets),
        ) {
            content(navBottomPadding)
        }
    }
}

internal object SheetHandleOnlyNestedScrollConnection : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = if (available.y != 0f) Offset(0f, available.y) else Offset.Zero

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        if (available.y != 0f) Velocity(0f, available.y) else Velocity.Zero
}

@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.trackSheetGestureOrigin(
    controller: AppModalSheetController,
    allowDismiss: Boolean,
): Modifier = pointerInput(controller, allowDismiss) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        controller.allowGestureDismiss = allowDismiss
    }
}

private fun Modifier.blockSheetVerticalDrag(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val touchSlop = viewConfiguration.touchSlop
        val startY = down.position.y
        var locking = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            if (!change.isConsumed) {
                if (!locking && (abs(change.position.y - startY) >= touchSlop)) {
                    locking = true
                }
                if (locking) {
                    change.consume()
                }
            }
        }
    }
}

// ═══ Action Sheet Items & Rows ═══

internal data class SheetActionEntry(
    val icon: ImageVector,
    val title: String,
    val iconTint: Color? = null,
    val textColor: Color? = null,
    val onClick: () -> Unit,
)

@Composable
internal fun SongActionItem(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    iconTint: Color = MaterialTheme.colorScheme.onSurface,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val typography = MaterialTheme.typography
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (compact) Modifier.clip(COMPACT_ACTION_SHAPE) else Modifier)
            .clickable(onClick = onClick)
            .padding(
                horizontal = if (compact) 14.dp else 20.dp,
                vertical = if (compact) 11.dp else 13.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 16.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(if (compact) 20.dp else 22.dp),
        )
        Text(
            text = title,
            style = if (compact) typography.bodyMedium else typography.bodyLarge,
            color = textColor,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun InfoRow(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
