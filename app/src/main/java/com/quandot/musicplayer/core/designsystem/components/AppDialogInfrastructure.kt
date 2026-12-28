/** AppDialogInfrastructure — Shared dialog properties, width modifiers, edge-to-edge modal sheets, and action rows. */
package com.quandot.musicplayer.core.designsystem.components

import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalUiRenderCapabilities
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.applyPredictiveBackSheetTransform
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo

// ═══ Threshold & Shape Constants ═══
private const val LUMINANCE_THRESHOLD = 0.5f
private const val SHEET_OPEN_STIFFNESS = Spring.StiffnessMediumLow
private const val SHEET_OPEN_DAMPING = Spring.DampingRatioNoBouncy
internal const val SHEET_CLOSE_DURATION_MS = 260
internal const val MIN_SHEET_CLOSE_DURATION_MS = 90
internal const val SHEET_SCRIM_DURATION_MS = 280
internal const val SHEET_SCRIM_ALPHA_LIGHT = 0.42f
internal const val SHEET_SCRIM_ALPHA_DARK = 0.32f
private const val SHEET_HIDDEN_EPSILON = 0.001f
private const val SHEET_BACK_SCRIM_RELIEF = 0.35f
private const val SHEET_MAX_HEIGHT_DISMISS_FRACTION = 0.35f
private val SHEET_POSITIONAL_THRESHOLD_DP = 56.dp
private val SHEET_VELOCITY_THRESHOLD_DP = 125.dp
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
    var lightStatusBars: Boolean? = null
    var lightNavigationBars: Boolean? = null
    var edgeToEdge: Boolean? = null
    var clearWindowDim: Boolean? = null
}

internal data class SheetSystemBarPolarity(
    val lightStatusBars: Boolean,
    val lightNavigationBars: Boolean,
)

private fun isSurfaceColorDark(color: Color): Boolean =
    ((color.red * 0.2126f) + (color.green * 0.7152f) + (color.blue * 0.0722f)) < LUMINANCE_THRESHOLD

internal fun resolveSheetScrimColor(isDarkTheme: Boolean): Color =
    Color.Black.copy(alpha = if (isDarkTheme) SHEET_SCRIM_ALPHA_DARK else SHEET_SCRIM_ALPHA_LIGHT)

internal fun resolveSheetSystemBarPolarity(
    sheetSurfaceColor: Color,
    scrimColor: Color,
): SheetSystemBarPolarity {
    val isDarkSheet = isSurfaceColorDark(sheetSurfaceColor)
    val hasOpaqueOrDarkScrim = scrimColor.alpha > 0f && isSurfaceColorDark(scrimColor.copy(alpha = 1f))
    return SheetSystemBarPolarity(
        lightStatusBars = if (hasOpaqueOrDarkScrim) false else !isDarkSheet,
        lightNavigationBars = !isDarkSheet,
    )
}

private tailrec fun findDialogWindow(parent: ViewParent?): Window? {
    if (parent == null) return null
    return if (parent is DialogWindowProvider) parent.window else findDialogWindow(parent.parent)
}

private fun applyDialogWindowBars(
    targetWindow: Window,
    lightStatusBars: Boolean,
    lightNavigationBars: Boolean,
    edgeToEdge: Boolean,
    clearWindowDim: Boolean,
) {
    if (edgeToEdge) {
        WindowCompat.setDecorFitsSystemWindows(targetWindow, false)
        targetWindow.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        if ((targetWindow.attributes.width != ViewGroup.LayoutParams.MATCH_PARENT) ||
            (targetWindow.attributes.height != ViewGroup.LayoutParams.MATCH_PARENT)
        ) {
            targetWindow.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        if (targetWindow.attributes.windowAnimations != 0) {
            targetWindow.setWindowAnimations(0)
        }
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
    if (clearWindowDim) {
        targetWindow.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        targetWindow.setDimAmount(0f)
    }
    val controller = WindowCompat.getInsetsController(targetWindow, targetWindow.decorView)
    controller.isAppearanceLightStatusBars = lightStatusBars
    controller.isAppearanceLightNavigationBars = lightNavigationBars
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
internal fun SyncDialogSystemBars(
    edgeToEdge: Boolean = false,
    lightStatusBarsOverride: Boolean? = null,
    lightNavigationBarsOverride: Boolean? = null,
    clearWindowDim: Boolean = false,
) {
    val view = LocalView.current
    val isDarkTheme = isSurfaceColorDark(MaterialTheme.colorScheme.surface)
    val lightStatusBars = lightStatusBarsOverride ?: !isDarkTheme
    val lightNavigationBars = lightNavigationBarsOverride ?: !isDarkTheme
    val cache = remember(view) { DialogBarSyncCache() }

    SideEffect {
        val dialogWindow = findDialogWindow(view.parent)
        val needsSync = (dialogWindow != null) && (
            (cache.window !== dialogWindow) ||
                (cache.lightStatusBars != lightStatusBars) ||
                (cache.lightNavigationBars != lightNavigationBars) ||
                (cache.edgeToEdge != edgeToEdge) ||
                (cache.clearWindowDim != clearWindowDim)
            )
        if (needsSync && dialogWindow != null) {
            cache.window = dialogWindow
            cache.lightStatusBars = lightStatusBars
            cache.lightNavigationBars = lightNavigationBars
            cache.edgeToEdge = edgeToEdge
            cache.clearWindowDim = clearWindowDim
            applyDialogWindowBars(
                targetWindow = dialogWindow,
                lightStatusBars = lightStatusBars,
                lightNavigationBars = lightNavigationBars,
                edgeToEdge = edgeToEdge,
                clearWindowDim = clearWindowDim,
            )
        }
        if (!view.isAttachedToWindow) {
            view.post {
                findDialogWindow(view.parent)?.let { attachedWindow ->
                    applyDialogWindowBars(
                        targetWindow = attachedWindow,
                        lightStatusBars = lightStatusBars,
                        lightNavigationBars = lightNavigationBars,
                        edgeToEdge = edgeToEdge,
                        clearWindowDim = clearWindowDim,
                    )
                }
            }
        }
    }
}

// ═══ Modal Bottom Sheet Infrastructure ═══

@Immutable
internal data class SheetDragLayoutState(
    var heightPx: Float = 0f,
    var restingHandleBounds: Rect = Rect.Zero,
)

/**
 * Coordinates animated programmatic and gesture dismissal of an [AppModalBottomSheet] so actions,
 * scrim taps, drags, and predictive back glide cleanly instead of unmounting mid-frame.
 */
@Stable
internal class AppModalSheetController(
    private val scope: CoroutineScope,
    animationsEnabled: Boolean,
    private val onDismissRequest: () -> Unit,
) {
    internal val progressAnim = Animatable(0f)
    internal val backState = PredictiveBackState()
    internal var animationsEnabled: Boolean = animationsEnabled
    var isDismissing by mutableStateOf(false)
        internal set
    var allowGestureDismiss: Boolean = true
    private var motionJob: Job? = null

    internal fun open() {
        if (isDismissing) return
        animateToOpen(resetPredictiveBack = true)
    }

    internal fun settleOpen() {
        if (isDismissing) return
        animateToOpen(resetPredictiveBack = false)
    }

    internal suspend fun snapDragBy(deltaYPx: Float, sheetHeightPx: Float) {
        if (isDismissing || (sheetHeightPx <= 0f)) return
        motionJob?.cancel()
        motionJob = null
        val nextProgress = (progressAnim.value - (deltaYPx / sheetHeightPx)).coerceIn(0f, 1f)
        progressAnim.snapTo(nextProgress)
    }

    internal fun finishDrag(
        velocityYPx: Float,
        sheetHeightPx: Float,
        positionalThresholdPx: Float,
        velocityThresholdPx: Float,
    ) {
        if (isDismissing) return
        val shouldDismiss = shouldDismissSheetOnRelease(
            dragProgress = progressAnim.value,
            velocityYPx = velocityYPx,
            sheetHeightPx = sheetHeightPx,
            positionalThresholdPx = positionalThresholdPx,
            velocityThresholdPx = velocityThresholdPx,
        )
        if (shouldDismiss) {
            dismiss(
                initialVelocityProgressPerSec = resolveSheetDismissVelocityProgressPerSec(
                    velocityYPx = velocityYPx,
                    sheetHeightPx = sheetHeightPx,
                ),
            )
        } else {
            settleOpen()
        }
    }

    fun dismiss(
        initialVelocityProgressPerSec: Float = 0f,
        afterDismiss: (() -> Unit)? = null,
    ) {
        if (isDismissing) return
        isDismissing = true
        motionJob?.cancel()
        if (!animationsEnabled) {
            motionJob = null
            isDismissing = false
            onDismissRequest()
            afterDismiss?.invoke()
            return
        }
        val safeVelocity = if (initialVelocityProgressPerSec.isFinite()) {
            initialVelocityProgressPerSec.coerceAtMost(0f)
        } else {
            0f
        }
        motionJob = scope.launch {
            try {
                progressAnim.animateTo(
                    targetValue = 0f,
                    initialVelocity = safeVelocity,
                    animationSpec = M3Motion.spatialSpring(
                        stiffness = SHEET_OPEN_STIFFNESS,
                        dampingRatio = SHEET_OPEN_DAMPING,
                        visibilityThreshold = SHEET_HIDDEN_EPSILON,
                        enabled = true,
                    ),
                )
                onDismissRequest()
                afterDismiss?.invoke()
            } finally {
                withContext(NonCancellable) { backState.reset() }
                isDismissing = false
            }
        }
    }

    private fun animateToOpen(resetPredictiveBack: Boolean) {
        motionJob?.cancel()
        motionJob = scope.launch {
            if (resetPredictiveBack) backState.reset()
            if (!animationsEnabled) {
                progressAnim.snapTo(1f)
                return@launch
            }
            progressAnim.animateTo(
                targetValue = 1f,
                animationSpec = M3Motion.spatialSpring(
                    stiffness = SHEET_OPEN_STIFFNESS,
                    dampingRatio = SHEET_OPEN_DAMPING,
                    visibilityThreshold = SHEET_HIDDEN_EPSILON,
                    enabled = true,
                ),
            )
        }
    }
}

internal fun resolveSheetDismissVelocityProgressPerSec(
    velocityYPx: Float,
    sheetHeightPx: Float,
): Float {
    if (!velocityYPx.isFinite() || !sheetHeightPx.isFinite() || (sheetHeightPx <= 1f) || (velocityYPx <= 0f)) {
        return 0f
    }
    return -(velocityYPx / sheetHeightPx)
}

internal fun shouldAllowSheetValueChange(
    targetIsHidden: Boolean,
    isProgrammaticDismiss: Boolean,
    allowGestureDismiss: Boolean,
): Boolean = !targetIsHidden || isProgrammaticDismiss || allowGestureDismiss

internal fun shouldDismissSheetOnRelease(
    dragProgress: Float,
    velocityYPx: Float,
    sheetHeightPx: Float,
    positionalThresholdPx: Float,
    velocityThresholdPx: Float,
): Boolean {
    if ((sheetHeightPx <= 0f) || !dragProgress.isFinite()) return false
    val clampedProgress = dragProgress.coerceIn(0f, 1f)
    val draggedDistancePx = (1f - clampedProgress) * sheetHeightPx
    val effectivePositionalThreshold = min(positionalThresholdPx, sheetHeightPx * SHEET_MAX_HEIGHT_DISMISS_FRACTION)
    val safeVelocity = if (velocityYPx.isFinite()) velocityYPx else 0f
    return (draggedDistancePx >= effectivePositionalThreshold) || (safeVelocity >= velocityThresholdPx)
}

internal fun resolveSheetCloseDurationMs(
    currentProgress: Float,
    maxDurationMs: Int = SHEET_CLOSE_DURATION_MS,
): Int {
    if ((maxDurationMs <= 0) || !currentProgress.isFinite()) return MIN_SHEET_CLOSE_DURATION_MS
    val clamped = currentProgress.coerceIn(0f, 1f)
    val minDuration = min(MIN_SHEET_CLOSE_DURATION_MS, maxDurationMs)
    return (maxDurationMs * clamped).roundToInt().coerceIn(minDuration, maxDurationMs)
}

@Composable
internal fun rememberAppModalSheetController(
    onDismissRequest: () -> Unit,
): AppModalSheetController {
    val scope = rememberCoroutineScope()
    val currentOnDismissRequest by rememberUpdatedState(onDismissRequest)
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val controller = remember(scope) {
        AppModalSheetController(
            scope = scope,
            animationsEnabled = animationsEnabled,
            onDismissRequest = { currentOnDismissRequest() },
        )
    }
    SideEffect {
        controller.animationsEnabled = animationsEnabled
    }
    return controller
}

/**
 * Edge-to-edge elevated modal bottom sheet that extends its surface seamlessly behind transparent
 * 3-button, 2-button, and gesture navigation bars while providing horizontal safe insets,
 * light status bar icons over its dark scrim, `M3Motion` curves, and bottom clearance (`navBottomPadding`).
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
    val navBottomPadding = WindowInsets.navigationBars
        .exclude(WindowInsets.ime)
        .asPaddingValues()
        .calculateBottomPadding()

    val density = LocalDensity.current
    val positionalThresholdPx = with(density) { SHEET_POSITIONAL_THRESHOLD_DP.toPx() }
    val velocityThresholdPx = with(density) { SHEET_VELOCITY_THRESHOLD_DP.toPx() }
    val isDarkTheme = isSurfaceColorDark(MaterialTheme.colorScheme.surface)
    val scrimColor = resolveSheetScrimColor(isDarkTheme)
    val barPolarity = resolveSheetSystemBarPolarity(
        sheetSurfaceColor = containerColor,
        scrimColor = scrimColor,
    )
    val closeActionLabel = stringResource(R.string.action_close)
    val dragLayoutState = remember { SheetDragLayoutState() }
    val dragNestedScrollScope = rememberCoroutineScope()
    val bodyNestedScrollConnection = remember(
        controller,
        dragHandleOnly,
        dragLayoutState,
        dragNestedScrollScope,
        positionalThresholdPx,
        velocityThresholdPx,
    ) {
        if (dragHandleOnly) {
            SheetHandleOnlyNestedScrollConnection
        } else {
            SheetDismissNestedScrollConnection(
                controller = controller,
                layoutState = dragLayoutState,
                scope = dragNestedScrollScope,
                positionalThresholdPx = positionalThresholdPx,
                velocityThresholdPx = velocityThresholdPx,
            )
        }
    }

    Dialog(
        onDismissRequest = { controller.dismiss() },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val dialogView = LocalView.current
        SyncDialogSystemBars(
            edgeToEdge = true,
            lightStatusBarsOverride = barPolarity.lightStatusBars,
            lightNavigationBarsOverride = barPolarity.lightNavigationBars,
            clearWindowDim = true,
        )

        LaunchedEffect(controller, dialogView) {
            var yieldedFrame = false
            while (!dialogView.isAttachedToWindow || (dragLayoutState.heightPx <= 0f)) {
                yieldedFrame = true
                withFrameNanos { }
            }
            if (!yieldedFrame) {
                withFrameNanos { }
            }
            controller.open()
        }

        PredictiveBackEffect(
            enabled = !controller.isDismissing,
            state = controller.backState,
            onBack = { controller.dismiss() },
        )

        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val visibleProgress = controller.progressAnim.value.coerceIn(0f, 1f)
                        val backRelief = 1f - (controller.backState.progress.coerceIn(0f, 1f) * SHEET_BACK_SCRIM_RELIEF)
                        val alphaScale = (visibleProgress * backRelief).coerceIn(0f, 1f)
                        if (alphaScale > SHEET_HIDDEN_EPSILON) {
                            drawRect(color = scrimColor, alpha = alphaScale)
                        }
                    }
                    .then(
                        if (!controller.isDismissing) {
                            Modifier
                                .pointerInput(controller) {
                                    while (currentCoroutineContext().isActive) {
                                        val down = awaitPointerEventScope {
                                            awaitFirstDown(requireUnconsumed = false)
                                        }
                                        val up = awaitPointerEventScope {
                                            var lastChange = down
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Main)
                                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                lastChange = change
                                                if (!change.pressed) break
                                            }
                                            lastChange
                                        }
                                        if (!up.pressed && !up.isConsumed && !controller.isDismissing) {
                                            val distance = (up.position - down.position).getDistance()
                                            if (distance < viewConfiguration.touchSlop) {
                                                controller.dismiss()
                                            }
                                        }
                                    }
                                }
                                .semantics {
                                    traversalIndex = 1f
                                    contentDescription = closeActionLabel
                                    onClick(label = closeActionLabel) {
                                        controller.dismiss()
                                        true
                                    }
                                }
                        } else {
                            Modifier
                        },
                    ),
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding(),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(
                    modifier = Modifier
                        .statusBarsPadding()
                        .widthIn(max = sheetMaxWidth)
                        .fillMaxWidth()
                        .onSizeChanged { dragLayoutState.heightPx = it.height.toFloat() }
                        .sheetDragDismiss(
                            controller = controller,
                            layoutState = dragLayoutState,
                            dragHandleOnly = dragHandleOnly,
                            positionalThresholdPx = positionalThresholdPx,
                            velocityThresholdPx = velocityThresholdPx,
                        )
                        .graphicsLayer {
                            val progress = controller.progressAnim.value.coerceIn(0f, 1f)
                            translationY = (1f - progress) * size.height
                            alpha = if (progress <= SHEET_HIDDEN_EPSILON) 0f else 1f
                            applyPredictiveBackSheetTransform(controller.backState, shape)
                        },
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { paneTitle = closeActionLabel },
                        shape = shape,
                        color = containerColor,
                        contentColor = contentColorFor(containerColor),
                        tonalElevation = 0.dp,
                        shadowElevation = if (LocalUiRenderCapabilities.current.isLowRamDevice) {
                            0.dp
                        } else {
                            BottomSheetDefaults.Elevation
                        },
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .padding(horizontal = if (dragHandleOnly) 24.dp else 0.dp)
                                    .onPlaced { coordinates ->
                                        dragLayoutState.restingHandleBounds = Rect(
                                            offset = coordinates.positionInParent(),
                                            size = coordinates.size.toSize(),
                                        )
                                    },
                            ) {
                                BottomSheetDefaults.DragHandle()
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .nestedScroll(bodyNestedScrollConnection)
                                    .windowInsetsPadding(horizontalSafeInsets),
                            ) {
                                content(navBottomPadding)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.sheetDragDismiss(
    controller: AppModalSheetController,
    layoutState: SheetDragLayoutState,
    dragHandleOnly: Boolean,
    positionalThresholdPx: Float,
    velocityThresholdPx: Float,
): Modifier = pointerInput(
    controller,
    layoutState,
    dragHandleOnly,
    positionalThresholdPx,
    velocityThresholdPx,
) {
    val velocityTracker = VelocityTracker()
    while (currentCoroutineContext().isActive) {
        val down = awaitPointerEventScope { awaitFirstDown(requireUnconsumed = false) }
        if (controller.isDismissing) continue

        val currentTranslationY = (1f - controller.progressAnim.value.coerceIn(0f, 1f)) * layoutState.heightPx
        val activeHandleBounds = layoutState.restingHandleBounds.translate(0f, currentTranslationY)
        val allowDown = if (dragHandleOnly) {
            activeHandleBounds.contains(down.position)
        } else {
            controller.allowGestureDismiss
        }
        controller.allowGestureDismiss = allowDown
        if (!allowDown) continue

        velocityTracker.resetTracking()
        velocityTracker.addPointerInputChange(down)
        val touchSlop = viewConfiguration.touchSlop
        var totalDx = 0f
        var totalDy = 0f
        var prevY = down.position.y
        var dragging = false

        while (true) {
            val event = awaitPointerEventScope { awaitPointerEvent(PointerEventPass.Main) }
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            if (change.isConsumed) {
                dragging = false
                break
            }

            val deltaX = change.position.x - change.previousPosition.x
            val deltaY = change.position.y - prevY
            prevY = change.position.y
            totalDx += deltaX
            totalDy += deltaY

            if (!dragging) {
                val verticalSlopPassed = (abs(totalDy) >= touchSlop) && (abs(totalDy) > abs(totalDx))
                if (!verticalSlopPassed) continue
                dragging = true
            }

            velocityTracker.addPointerInputChange(change)
            change.consume()
            controller.snapDragBy(deltaY, layoutState.heightPx)
        }

        if (dragging) {
            controller.finishDrag(
                velocityYPx = velocityTracker.calculateVelocity().y,
                sheetHeightPx = layoutState.heightPx,
                positionalThresholdPx = positionalThresholdPx,
                velocityThresholdPx = velocityThresholdPx,
            )
        }
    }
}

private class SheetDismissNestedScrollConnection(
    private val controller: AppModalSheetController,
    private val layoutState: SheetDragLayoutState,
    private val scope: CoroutineScope,
    private val positionalThresholdPx: Float,
    private val velocityThresholdPx: Float,
) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if ((source != NestedScrollSource.UserInput) ||
            !controller.allowGestureDismiss ||
            controller.isDismissing ||
            (available.y >= 0f) ||
            (layoutState.heightPx <= 0f)
        ) {
            return Offset.Zero
        }
        val currentProgress = controller.progressAnim.value.coerceIn(0f, 1f)
        if (currentProgress >= 1f) return Offset.Zero
        val maxPullUpPx = (1f - currentProgress) * layoutState.heightPx
        val consumedY = available.y.coerceAtLeast(-maxPullUpPx)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.snapDragBy(consumedY, layoutState.heightPx)
        }
        return Offset(0f, consumedY)
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if ((source != NestedScrollSource.UserInput) ||
            !controller.allowGestureDismiss ||
            controller.isDismissing ||
            (available.y <= 0f) ||
            (layoutState.heightPx <= 0f)
        ) {
            return Offset.Zero
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.snapDragBy(available.y, layoutState.heightPx)
        }
        return Offset(0f, available.y)
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        if (!controller.allowGestureDismiss || controller.isDismissing) return Velocity.Zero
        if (controller.progressAnim.value >= 1f - SHEET_HIDDEN_EPSILON) return Velocity.Zero
        controller.finishDrag(
            velocityYPx = available.y,
            sheetHeightPx = layoutState.heightPx,
            positionalThresholdPx = positionalThresholdPx,
            velocityThresholdPx = velocityThresholdPx,
        )
        return Velocity(0f, available.y)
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

// ═══ Enum State Savers ═══
internal inline fun <reified T : Enum<T>> enumStateSaver(default: T): Saver<T, Int> = Saver(
    save = { it.ordinal },
    restore = { ordinal -> enumValues<T>().getOrNull(ordinal) ?: default },
)

internal inline fun <reified T : Enum<T>> nullableEnumStateSaver(): Saver<T?, Int> = Saver(
    save = { it?.ordinal ?: -1 },
    restore = { ordinal -> if (ordinal >= 0) enumValues<T>().getOrNull(ordinal) else null },
)
