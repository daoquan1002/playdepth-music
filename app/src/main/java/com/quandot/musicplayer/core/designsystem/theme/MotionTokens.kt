/** MotionTokens — Material 3 motion specs, render capabilities, predictive back, and parallax transitions. */
package com.quandot.musicplayer.core.designsystem.theme

import android.app.ActivityManager
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// ═══ Constants ═══
internal const val PARALLAX_UNDERLAY_SHIFT_FRACTION = 0.28f

private const val MOTION_EPSILON = 0.001f
private const val PARALLAX_SCRIM_MAX_ALPHA = 0.22f
private const val PARALLAX_UNDERLAY_BACK_RELIEF = 0.65f
private const val OCCLUDED_OFFSCREEN_PX = 100_000f
private const val MIN_SCRIM_STRIP_PX = 0.5f

private const val SCREEN_BACK_SCALE_DELTA = 0.10f
private const val SCREEN_BACK_SHIFT_FRACTION = 0.06f
private const val SCREEN_BACK_MAX_SHIFT_DP = 28f
private const val SHEET_BACK_SCALE_DELTA = 0.08f
private const val SHEET_BACK_SHIFT_Y_FRACTION = 0.08f
private const val SHEET_BACK_SHIFT_X_FRACTION = 0.03f
private const val INLINE_BACK_SCALE_DELTA = 0.05f
private const val INLINE_BACK_SHIFT_DP = 14f
private const val INLINE_BACK_ALPHA_DELTA = 0.20f

private const val LOW_RAM_LIGHT_ALPHA = 0.96f
private const val LOW_RAM_DARK_ALPHA = 0.94f
private const val FALLBACK_LIGHT_ALPHA_BOOST = 0.03f
private const val FALLBACK_LIGHT_ALPHA_CAP = 0.97f
private const val FALLBACK_DARK_ALPHA_BOOST = 0.04f
private const val FALLBACK_DARK_ALPHA_CAP = 0.95f

private const val HUD_ENTER_MS = 110
private const val HUD_EXIT_MS = 85
private const val SEARCH_ENTER_MS = 100
private const val SEARCH_EXIT_MS = 80

private val PREDICTIVE_BACK_CORNER_SHAPE: Shape = RoundedCornerShape(28.dp)
private val PARALLAX_SLIDE_SPRING: FiniteAnimationSpec<Float> = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = MOTION_EPSILON,
)
private val PREDICTIVE_BACK_RECOVERY_SPRING: FiniteAnimationSpec<Float> = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMedium,
    visibilityThreshold = MOTION_EPSILON,
)

// ═══ Models & Capabilities ═══
/** System animation preferences derived from `Settings.Global.ANIMATOR_DURATION_SCALE`. */
@Immutable
data class MotionConfig(val animatorDurationScale: Float = 1f) {
    val animationsEnabled: Boolean
        get() = sanitizeAnimatorScale(animatorDurationScale) > MOTION_EPSILON

    companion object {
        val DEFAULT = MotionConfig()
    }
}

/** Device rendering tier guarding hardware blur to API 31+ non-low-RAM devices. */
@Immutable
data class UiRenderCapabilities(
    val supportsHardwareBlur: Boolean = false,
    val isLowRamDevice: Boolean = false,
) {
    fun translucentSurfaceColor(
        baseSurface: Color,
        lightAlpha: Float = 0.92f,
        darkAlpha: Float = 0.88f,
        isLightSurface: Boolean = false,
    ): Color {
        val safeLight = sanitizeUnitProgress(lightAlpha, fallback = 0.92f)
        val safeDark = sanitizeUnitProgress(darkAlpha, fallback = 0.88f)
        val resolvedAlpha = when {
            isLowRamDevice -> if (isLightSurface) LOW_RAM_LIGHT_ALPHA else LOW_RAM_DARK_ALPHA
            supportsHardwareBlur -> if (isLightSurface) safeLight else safeDark
            isLightSurface -> (safeLight + FALLBACK_LIGHT_ALPHA_BOOST).coerceAtMost(FALLBACK_LIGHT_ALPHA_CAP)
            else -> (safeDark + FALLBACK_DARK_ALPHA_BOOST).coerceAtMost(FALLBACK_DARK_ALPHA_CAP)
        }
        return baseSurface.copy(alpha = resolvedAlpha)
    }

    companion object {
        val DEFAULT = UiRenderCapabilities()
    }
}

// ═══ CompositionLocals & System Readers ═══
private val DEFAULT_MOTION_CONFIG_STATE: State<MotionConfig> = StaticState(MotionConfig.DEFAULT)
private val DEFAULT_TRANSITIONING_STATE: State<Boolean> = StaticState(false)

/** Stable [State] holder for [MotionConfig] provided once at theme root. */
val LocalMotionConfig = staticCompositionLocalOf<State<MotionConfig>> { DEFAULT_MOTION_CONFIG_STATE }

/** Device hardware render capabilities provided once at theme root. */
val LocalUiRenderCapabilities = staticCompositionLocalOf { UiRenderCapabilities.DEFAULT }

/** Indicates a programmatic spatial transition is in flight so decorative loops pause cleanly. */
val LocalIsMotionTransitioning = staticCompositionLocalOf<State<Boolean>> { DEFAULT_TRANSITIONING_STATE }

internal fun readSystemMotionConfig(context: Context): MotionConfig {
    val rawScale = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }.getOrDefault(1f)
    return MotionConfig(animatorDurationScale = sanitizeAnimatorScale(rawScale))
}

internal fun resolveUiRenderCapabilities(context: Context): UiRenderCapabilities {
    val isLowRam = runCatching {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    }.getOrDefault(false)
    return UiRenderCapabilities(
        supportsHardwareBlur = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) && !isLowRam,
        isLowRamDevice = isLowRam,
    )
}

@Composable
internal fun rememberMotionConfigState(): State<MotionConfig> {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val lifecycleOwner = LocalLifecycleOwner.current
    val configState = remember(appContext) { mutableStateOf(readSystemMotionConfig(appContext)) }
    val skipInitialRefresh = remember(appContext) { booleanArrayOf(true) }

    DisposableEffect(appContext, lifecycleOwner) {
        fun refresh() {
            val latest = readSystemMotionConfig(appContext)
            if (configState.value != latest) configState.value = latest
        }

        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = refresh()
        }
        runCatching { Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE) }
            .getOrNull()
            ?.let { uri -> runCatching { appContext.contentResolver.registerContentObserver(uri, false, observer) } }

        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        if (skipInitialRefresh[0]) skipInitialRefresh[0] = false else refresh()

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            runCatching { appContext.contentResolver.unregisterContentObserver(observer) }
        }
    }

    return configState
}

@Composable
internal fun rememberUiRenderCapabilities(): UiRenderCapabilities {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    return remember(appContext) { resolveUiRenderCapabilities(appContext) }
}

// ═══ Material 3 Motion Specs ═══
/** Material 3 easings and zero-allocation cached springs/transitions honoring system scale. */
object M3Motion {
    const val SIMPLE_ENTER_MS = 120
    const val SIMPLE_EXIT_MS = 90

    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
    val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
    val Standard: Easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val StandardDecelerate: Easing = CubicBezierEasing(0.0f, 0.0f, 0.0f, 1.0f)
    val StandardAccelerate: Easing = CubicBezierEasing(0.3f, 0.0f, 1.0f, 1.0f)

    private val INSTANT_SNAP: FiniteAnimationSpec<Any> = snap()
    private val DEFAULT_SPATIAL_SPRING: FiniteAnimationSpec<Any> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
    private val DEFAULT_SNAPPY_SPRING: FiniteAnimationSpec<Any> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
    private val UNCLIPPED_SIZE_SPEC: FiniteAnimationSpec<IntSize> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
        visibilityThreshold = IntSize(1, 1),
    )
    private val UNCLIPPED_SIZE_ENABLED = SizeTransform(clip = false) { _, _ -> UNCLIPPED_SIZE_SPEC }
    private val UNCLIPPED_SIZE_DISABLED = SizeTransform(clip = false) { _, _ -> instantSnap() }
    private val EXPANDABLE_SIZE_SPEC: FiniteAnimationSpec<IntSize> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = IntSize(1, 1),
    )
    private val FLOATING_PILL_OFFSET_SPRING: FiniteAnimationSpec<IntOffset> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = IntOffset(1, 1),
    )
    private val FLOATING_PILL_SCALE_SPRING: FiniteAnimationSpec<Float> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
        visibilityThreshold = MOTION_EPSILON,
    )
    private val SIMPLE_FADE_IN_DEFAULT = fadeIn(tween(SIMPLE_ENTER_MS, easing = StandardDecelerate))
    private val SIMPLE_FADE_OUT_DEFAULT = fadeOut(tween(SIMPLE_EXIT_MS, easing = StandardAccelerate))
    private val EXPANDABLE_ENTER_ENABLED = SIMPLE_FADE_IN_DEFAULT + expandVertically(animationSpec = EXPANDABLE_SIZE_SPEC)
    private val EXPANDABLE_EXIT_ENABLED = SIMPLE_FADE_OUT_DEFAULT + shrinkVertically(animationSpec = EXPANDABLE_SIZE_SPEC)
    private val FLOATING_PILL_ENTER_ENABLED = fadeIn(tween(180, easing = EmphasizedDecelerate)) +
        slideInVertically(animationSpec = FLOATING_PILL_OFFSET_SPRING) { it / 2 } +
        scaleIn(animationSpec = FLOATING_PILL_SCALE_SPRING, initialScale = 0.90f)
    private val FLOATING_PILL_EXIT_ENABLED = fadeOut(tween(140, easing = EmphasizedAccelerate)) +
        slideOutVertically(animationSpec = FLOATING_PILL_OFFSET_SPRING) { it / 2 } +
        scaleOut(animationSpec = FLOATING_PILL_SCALE_SPRING, targetScale = 0.92f)
    private val HUD_ENTER_ENABLED = fadeIn(tween(HUD_ENTER_MS, easing = StandardDecelerate))
    private val HUD_EXIT_ENABLED = fadeOut(tween(HUD_EXIT_MS, easing = StandardAccelerate))
    private val SEARCH_HEADER_ENABLED = ContentTransform(
        targetContentEnter = fadeIn(tween(SEARCH_ENTER_MS, easing = StandardDecelerate)),
        initialContentExit = fadeOut(tween(SEARCH_EXIT_MS, easing = StandardAccelerate)),
        sizeTransform = UNCLIPPED_SIZE_ENABLED,
    )
    private val SEARCH_HEADER_DISABLED = ContentTransform(
        targetContentEnter = EnterTransition.None,
        initialContentExit = ExitTransition.None,
        sizeTransform = UNCLIPPED_SIZE_DISABLED,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> instantSnap(): FiniteAnimationSpec<T> = INSTANT_SNAP as FiniteAnimationSpec<T>

    @Suppress("UNCHECKED_CAST")
    fun <T> spatialSpring(
        stiffness: Float = Spring.StiffnessMediumLow,
        dampingRatio: Float = Spring.DampingRatioNoBouncy,
        visibilityThreshold: T? = null,
        enabled: Boolean = true,
    ): FiniteAnimationSpec<T> {
        if (!enabled) return instantSnap()
        if (visibilityThreshold == null && dampingRatio == Spring.DampingRatioNoBouncy) {
            if (stiffness == Spring.StiffnessMediumLow) return DEFAULT_SPATIAL_SPRING as FiniteAnimationSpec<T>
            if (stiffness == Spring.StiffnessMedium) return DEFAULT_SNAPPY_SPRING as FiniteAnimationSpec<T>
        }
        return spring(dampingRatio, stiffness, visibilityThreshold)
    }

    fun <T> snappySpring(
        visibilityThreshold: T? = null,
        enabled: Boolean = true,
    ): FiniteAnimationSpec<T> = spatialSpring(
        stiffness = Spring.StiffnessMedium,
        dampingRatio = Spring.DampingRatioNoBouncy,
        visibilityThreshold = visibilityThreshold,
        enabled = enabled,
    )

    fun <T> effectTween(
        durationMillis: Int,
        easing: Easing = Standard,
        delayMillis: Int = 0,
        enabled: Boolean = true,
    ): FiniteAnimationSpec<T> = if (!enabled || durationMillis <= 0) {
        instantSnap()
    } else {
        tween(durationMillis, delayMillis.coerceAtLeast(0), easing)
    }

    fun unclippedSizeTransform(enabled: Boolean = true): SizeTransform =
        if (enabled) UNCLIPPED_SIZE_ENABLED else UNCLIPPED_SIZE_DISABLED

    fun simpleFadeIn(durationMillis: Int = SIMPLE_ENTER_MS, enabled: Boolean = true): EnterTransition = when {
        !enabled || durationMillis <= 0 -> EnterTransition.None
        durationMillis == SIMPLE_ENTER_MS -> SIMPLE_FADE_IN_DEFAULT
        durationMillis == HUD_ENTER_MS -> HUD_ENTER_ENABLED
        else -> fadeIn(tween(durationMillis, easing = StandardDecelerate))
    }

    fun simpleFadeOut(durationMillis: Int = SIMPLE_EXIT_MS, enabled: Boolean = true): ExitTransition = when {
        !enabled || durationMillis <= 0 -> ExitTransition.None
        durationMillis == SIMPLE_EXIT_MS -> SIMPLE_FADE_OUT_DEFAULT
        durationMillis == HUD_EXIT_MS -> HUD_EXIT_ENABLED
        else -> fadeOut(tween(durationMillis, easing = StandardAccelerate))
    }

    fun hudEnter(enabled: Boolean = true): EnterTransition =
        if (enabled) HUD_ENTER_ENABLED else EnterTransition.None

    fun hudExit(enabled: Boolean = true): ExitTransition =
        if (enabled) HUD_EXIT_ENABLED else ExitTransition.None

    fun searchHeaderTransform(enabled: Boolean = true): ContentTransform =
        if (enabled) SEARCH_HEADER_ENABLED else SEARCH_HEADER_DISABLED

    fun expandableEnter(enabled: Boolean = true): EnterTransition =
        if (enabled) EXPANDABLE_ENTER_ENABLED else EnterTransition.None

    fun expandableExit(enabled: Boolean = true): ExitTransition =
        if (enabled) EXPANDABLE_EXIT_ENABLED else ExitTransition.None

    fun floatingPillEnter(enabled: Boolean = true): EnterTransition =
        if (enabled) FLOATING_PILL_ENTER_ENABLED else EnterTransition.None

    fun floatingPillExit(enabled: Boolean = true): ExitTransition =
        if (enabled) FLOATING_PILL_EXIT_ENABLED else ExitTransition.None
}

// ═══ Predictive Back ═══
/** GPU-only predictive back progress and edge state evaluated in render layers without recomposition. */
@Stable
class PredictiveBackState {
    internal val progressAnim = Animatable(0f)
    var swipeEdge by mutableIntStateOf(BackEventCompat.EDGE_LEFT)
        internal set

    val progress: Float
        get() = progressAnim.value

    suspend fun reset() = progressAnim.snapTo(0f)
}

@Composable
fun rememberPredictiveBackState(): PredictiveBackState = remember { PredictiveBackState() }

/**
 * Intercepts predictive back gestures, drives [state] 1:1 with finger progress, springs back on
 * user cancellation, snaps to zero if disabled mid-gesture, and preserves final scale once [onBack] runs.
 */
@Composable
fun PredictiveBackEffect(
    enabled: Boolean,
    state: PredictiveBackState,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val motionConfigState = LocalMotionConfig.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentState by rememberUpdatedState(state)
    val currentOnBack by rememberUpdatedState(onBack)
    val recoveryJobHolder = remember { JobHolder() }

    DisposableEffect(state) {
        onDispose { recoveryJobHolder.cancel() }
    }

    PredictiveBackHandler(enabled = enabled) { progressFlow ->
        recoveryJobHolder.cancel()
        var completed = false
        try {
            progressFlow.collect { event ->
                val activeState = currentState
                activeState.swipeEdge = event.swipeEdge
                val target = if (motionConfigState.value.animationsEnabled) sanitizeUnitProgress(event.progress) else 0f
                activeState.progressAnim.snapTo(target)
            }
            completed = true
            currentOnBack()
        } catch (cancel: CancellationException) {
            if (!completed) {
                val activeState = currentState
                recoveryJobHolder.cancel()
                recoveryJobHolder.job = scope.launch {
                    if (currentEnabled && motionConfigState.value.animationsEnabled) {
                        activeState.progressAnim.animateTo(0f, PREDICTIVE_BACK_RECOVERY_SPRING)
                    } else {
                        activeState.progressAnim.snapTo(0f)
                    }
                }
            }
            throw cancel
        }
    }
}

/** Applies Material 3 predictive back sheet transform inside an existing [GraphicsLayerScope]. */
internal fun GraphicsLayerScope.applyPredictiveBackSheetTransform(
    state: PredictiveBackState,
    cornerShape: Shape = PREDICTIVE_BACK_CORNER_SHAPE,
) {
    val p = state.progress
    if (p <= MOTION_EPSILON) return
    val eased = M3Motion.StandardDecelerate.transform(p)
    val scale = 1f - (eased * SHEET_BACK_SCALE_DELTA)
    val dir = if (state.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
    scaleX = scale
    scaleY = scale
    translationY += eased * size.height * SHEET_BACK_SHIFT_Y_FRACTION
    translationX += dir * eased * size.width * SHEET_BACK_SHIFT_X_FRACTION
    shape = cornerShape
    clip = true
}

/** Subtle GPU-only predictive back feedback for in-place panels (Lyrics, Search, File browser). */
fun Modifier.predictiveBackInline(state: PredictiveBackState): Modifier =
    this then PredictiveBackInlineElement(state)

// ═══ Parallax Slide Over ═══
/** Shared slide and predictive-back state for [ParallaxSlideOverSlot] and underlying parallax layers. */
@Stable
class ParallaxSlideOverState internal constructor(initialOpen: Boolean) {
    internal val progressAnim = Animatable(if (initialOpen) 1f else 0f)
    internal val backState = PredictiveBackState()

    val progress: Float
        get() = progressAnim.value

    val isFullyCovering: Boolean
        get() = (progressAnim.value >= 1f - MOTION_EPSILON) && (backState.progress <= MOTION_EPSILON)

    val underlayProgress: Float
        get() = sanitizeUnitProgress(progressAnim.value * (1f - (backState.progress * PARALLAX_UNDERLAY_BACK_RELIEF)))

    suspend fun snapClosed() {
        progressAnim.snapTo(0f)
        backState.reset()
    }
}

@Composable
fun rememberParallaxSlideOverState(initialOpen: Boolean = false): ParallaxSlideOverState =
    remember { ParallaxSlideOverState(initialOpen) }

/**
 * Translates an underlying page opposite the incoming slide-over direction (28% parallax) in the
 * GPU layer with zero recompositions, auto-resolving layout direction when [isRtl] is omitted.
 */
fun Modifier.parallaxUnderlay(
    isRtl: Boolean? = null,
    progressProvider: () -> Float,
): Modifier = this then ParallaxUnderlayElement(isRtl, progressProvider)

/**
 * Full-screen Parallax Slide Over transition slot with interruptible no-bounce spring glide,
 * uncovered-strip scrim dimming, and Material 3 Predictive Back support.
 */
@Composable
fun <T : Any> ParallaxSlideOverSlot(
    target: T?,
    modifier: Modifier = Modifier,
    state: ParallaxSlideOverState = rememberParallaxSlideOverState(initialOpen = target != null),
    onBack: (() -> Unit)? = null,
    backEnabled: Boolean = true,
    content: @Composable (T) -> Unit,
) {
    val motionConfigState = LocalMotionConfig.current
    val isOpen = target != null
    val lastTargetHolder = remember { TargetHolder<T>() }
    if (target != null) SideEffect { lastTargetHolder.value = target }

    var isSessionActive by remember { mutableStateOf(isOpen) }
    if (isOpen || isSessionActive) {
        LaunchedEffect(state, isOpen) {
            val animationsEnabled = motionConfigState.value.animationsEnabled
            if (isOpen) {
                isSessionActive = true
                state.backState.reset()
                if (shouldYieldFrameBeforeParallaxOpen(state.progressAnim.value, animationsEnabled)) {
                    withFrameNanos { }
                }
                animateProgressTo(state.progressAnim, targetValue = 1f, animationsEnabled = animationsEnabled)
            } else {
                animateProgressTo(state.progressAnim, targetValue = 0f, animationsEnabled = animationsEnabled)
                state.backState.reset()
                lastTargetHolder.value = null
                isSessionActive = false
            }
        }
    } else if (lastTargetHolder.value != null) {
        SideEffect { lastTargetHolder.value = null }
    }

    val isAnimatingVisibleState = remember(state) { derivedStateOf { state.progressAnim.value > MOTION_EPSILON } }
    val active = target ?: if (isAnimatingVisibleState.value) lastTargetHolder.value else null
    if (active == null) return

    val hasBack = onBack != null
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val screenCornerShape = rememberDeviceCornerShape()
    val parentTransitioningState = LocalIsMotionTransitioning.current
    val isSlideTransitioningState = remember(state, parentTransitioningState) {
        derivedStateOf {
            parentTransitioningState.value ||
                state.progressAnim.isRunning ||
                state.backState.progressAnim.isRunning ||
                (state.backState.progress > MOTION_EPSILON)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val progress = state.progressAnim.value
                val backProgress = state.backState.progress
                val scrimAlpha = resolveParallaxScrimAlpha(progress, backProgress, hasBack)
                if (scrimAlpha <= MOTION_EPSILON) return@drawBehind
                if (hasBack && (backProgress > MOTION_EPSILON)) {
                    drawRect(color = Color.Black, alpha = scrimAlpha)
                    return@drawBehind
                }
                val uncoveredWidth = (size.width * (1f - progress)).coerceIn(0f, size.width)
                if (uncoveredWidth > MIN_SCRIM_STRIP_PX) {
                    val topLeftX = if (isRtl) size.width - uncoveredWidth else 0f
                    drawRect(Color.Black, Offset(topLeftX, 0f), Size(uncoveredWidth, size.height), scrimAlpha)
                }
            },
    ) {
        if (target != null && onBack != null) {
            PredictiveBackEffect(enabled = backEnabled, state = state.backState, onBack = onBack)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = state.progressAnim.value
                    val isSliding = p < (1f - MOTION_EPSILON)
                    val isBacking = hasBack && (state.backState.progress > MOTION_EPSILON)
                    translationX = (if (isRtl) -1f else 1f) * size.width * (1f - p)
                    if (isSliding || isBacking) {
                        shape = screenCornerShape
                        clip = true
                    } else {
                        clip = false
                    }
                    if (hasBack) applyPredictiveBackScreenTransform(state.backState, screenCornerShape)
                },
        ) {
            CompositionLocalProvider(LocalIsMotionTransitioning provides isSlideTransitioningState) {
                content(active)
            }
        }
    }
}

// ═══ Pure Math Helpers ═══
internal fun sanitizeAnimatorScale(raw: Float): Float =
    if (raw.isFinite()) raw.coerceAtLeast(0f) else 1f

internal fun sanitizeUnitProgress(raw: Float, fallback: Float = 0f): Float =
    if (raw.isFinite()) raw.coerceIn(0f, 1f) else fallback

internal fun shouldYieldFrameBeforeParallaxOpen(
    progressValue: Float,
    animationsEnabled: Boolean,
): Boolean = animationsEnabled && (sanitizeUnitProgress(progressValue) <= MOTION_EPSILON)

internal fun resolveUnderlayTranslationPx(progress: Float, widthPx: Float, isRtl: Boolean): Float {
    val p = sanitizeUnitProgress(progress)
    val dir = if (isRtl) 1f else -1f
    if (p >= 1f - MOTION_EPSILON) return dir * OCCLUDED_OFFSCREEN_PX
    if (p <= MOTION_EPSILON) return 0f
    return dir * widthPx * PARALLAX_UNDERLAY_SHIFT_FRACTION * p
}

internal fun resolveParallaxScrimAlpha(progress: Float, backProgress: Float, hasBack: Boolean): Float {
    val p = sanitizeUnitProgress(progress)
    if (p <= MOTION_EPSILON) return 0f
    val bp = if (hasBack) sanitizeUnitProgress(backProgress) else 0f
    if ((p >= 1f - MOTION_EPSILON) && !(hasBack && (bp > MOTION_EPSILON))) return 0f
    return (p * (1f - bp) * PARALLAX_SCRIM_MAX_ALPHA).coerceIn(0f, 1f)
}

// ═══ Private Helpers & Modifier Nodes ═══
private class StaticState<T>(override val value: T) : State<T>

private class JobHolder {
    var job: Job? = null

    fun cancel() {
        job?.cancel()
        job = null
    }
}

private class TargetHolder<T>(var value: T? = null)

private suspend fun animateProgressTo(anim: Animatable<Float, *>, targetValue: Float, animationsEnabled: Boolean) {
    if (abs(anim.value - targetValue) <= MOTION_EPSILON) {
        if (anim.value != targetValue) anim.snapTo(targetValue)
        return
    }
    if (animationsEnabled) anim.animateTo(targetValue, PARALLAX_SLIDE_SPRING) else anim.snapTo(targetValue)
}

private fun GraphicsLayerScope.applyPredictiveBackScreenTransform(
    state: PredictiveBackState,
    cornerShape: Shape = PREDICTIVE_BACK_CORNER_SHAPE,
) {
    val p = state.progress
    if (p <= MOTION_EPSILON) return
    val eased = M3Motion.StandardDecelerate.transform(p)
    val scale = 1f - (eased * SCREEN_BACK_SCALE_DELTA)
    val maxShiftPx = (size.width * SCREEN_BACK_SHIFT_FRACTION).coerceAtMost(SCREEN_BACK_MAX_SHIFT_DP.dp.toPx())
    val dir = if (state.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
    scaleX = scale
    scaleY = scale
    translationX += dir * eased * maxShiftPx
    shape = cornerShape
    clip = true
}

private data class PredictiveBackInlineElement(
    val state: PredictiveBackState,
) : ModifierNodeElement<PredictiveBackInlineNode>() {
    override fun create() = PredictiveBackInlineNode(state)
    override fun update(node: PredictiveBackInlineNode) {
        if (node.state !== state) {
            node.state = state
            if (node.isAttached) node.invalidatePlacement()
        }
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "predictiveBackInline"
        properties["state"] = state
    }
}

private class PredictiveBackInlineNode(var state: PredictiveBackState) : LayoutModifierNode, Modifier.Node() {
    override val shouldAutoInvalidate = false

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val p = state.progress
                if (p > MOTION_EPSILON) {
                    val eased = M3Motion.StandardDecelerate.transform(p)
                    val scale = 1f - (eased * INLINE_BACK_SCALE_DELTA)
                    val dir = if (state.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                    scaleX = scale
                    scaleY = scale
                    translationX = dir * eased * INLINE_BACK_SHIFT_DP.dp.toPx()
                    alpha = 1f - (eased * INLINE_BACK_ALPHA_DELTA)
                }
            }
        }
    }
}

private data class ParallaxUnderlayElement(
    val isRtl: Boolean?,
    val progressProvider: () -> Float,
) : ModifierNodeElement<ParallaxUnderlayNode>() {
    override fun create() = ParallaxUnderlayNode(isRtl, progressProvider)
    override fun update(node: ParallaxUnderlayNode) {
        val changed = (node.isRtl != isRtl) || (node.progressProvider != progressProvider)
        node.isRtl = isRtl
        node.progressProvider = progressProvider
        if (changed && node.isAttached) node.invalidatePlacement()
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "parallaxUnderlay"
        properties["isRtl"] = isRtl
    }
}

private class ParallaxUnderlayNode(
    var isRtl: Boolean?,
    var progressProvider: () -> Float,
) : LayoutModifierNode, Modifier.Node() {
    override val shouldAutoInvalidate = false

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        val resolvedRtl = isRtl ?: (layoutDirection == LayoutDirection.Rtl)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val progress = sanitizeUnitProgress(progressProvider())
                alpha = if (progress >= 1f - MOTION_EPSILON) 0f else 1f
                translationX = resolveUnderlayTranslationPx(progress, size.width, resolvedRtl)
            }
        }
    }
}
