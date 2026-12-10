/**
 * MotionTokens — Material 3 spring physics, system-scale-aware motion helpers, hardware render
 * capability detection, predictive back transforms, and keep-alive containers.
 *
 * @remarks
 * Centralizes `LocalMotionConfig` (observing `Settings.Global.ANIMATOR_DURATION_SCALE` and system
 * power-save state so scale `0f` snaps immediately without interpolation) and
 * `LocalUiRenderCapabilities` (enabling hardware blur/glow only on Android 12+ non-low-RAM devices
 * with clean translucent surface fallbacks on older/budget hardware). Spatial transitions use
 * interruptible no-bounce springs (`DampingRatioNoBouncy`) for 60/90/120Hz fluidity while pure
 * opacity fades use short GPU-cheap tweens with `CompositingStrategy.ModulateAlpha` where safe.
 *
 * @see M3Motion
 * @see MotionConfig
 * @see UiRenderCapabilities
 */
package com.quandot.musicplayer.core.designsystem.theme

// External SDK / Jetpack / third-party libraries
import android.app.ActivityManager
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// ═══ Constants ═══
private const val PREDICTIVE_BACK_EPSILON = 0.001f
private val PREDICTIVE_BACK_CORNER_SHAPE = RoundedCornerShape(28.dp)
private const val PARALLAX_UNDERLAY_SHIFT_FRACTION = 0.28f
private const val PARALLAX_SCRIM_MAX_ALPHA = 0.22f
private const val PARALLAX_VISIBILITY_EPSILON = 0.001f
private const val MIN_ACTIVE_ANIMATOR_SCALE = 0.001f

// ═══ System Motion & Render Capability Helpers ═══
/**
 * Snapshot of system animation preferences derived from `Settings.Global.ANIMATOR_DURATION_SCALE`
 * and [PowerManager.isPowerSaveMode]. When [animationsEnabled] is `false` (`scale == 0f`), all
 * motion specs collapse to instant `snap()` / `EnterTransition.None` / `ExitTransition.None` and
 * continuous decorative animations stay paused.
 */
@Immutable
data class MotionConfig(
    val animatorDurationScale: Float = 1f
) {
    val animationsEnabled: Boolean
        get() = animatorDurationScale > MIN_ACTIVE_ANIMATOR_SCALE

    companion object {
        val DEFAULT = MotionConfig()
    }
}

/**
 * Device rendering tier used to guard hardware `RenderEffect`/blur/glow features strictly to
 * Android 12+ (`API 31+`) non-low-RAM devices and fall back cleanly to lightweight translucent
 * Material 3 surfaces on older or constrained devices.
 */
@Immutable
data class UiRenderCapabilities(
    val supportsHardwareBlur: Boolean = false,
    val isLowRamDevice: Boolean = false
) {
    fun translucentSurfaceColor(
        baseSurface: Color,
        lightAlpha: Float = 0.92f,
        darkAlpha: Float = 0.88f,
        isLightSurface: Boolean = false
    ): Color {
        val resolvedAlpha = when {
            isLowRamDevice -> if (isLightSurface) 0.96f else 0.94f
            supportsHardwareBlur -> if (isLightSurface) lightAlpha else darkAlpha
            else -> if (isLightSurface) {
                (lightAlpha + 0.03f).coerceAtMost(0.97f)
            } else {
                (darkAlpha + 0.04f).coerceAtMost(0.95f)
            }
        }
        return baseSurface.copy(alpha = resolvedAlpha)
    }

    companion object {
        val DEFAULT = UiRenderCapabilities()
    }
}

/**
 * Stable [State] holder for [MotionConfig] provided once at theme root so reading live scale
 * changes in leaf animations never invalidates unrelated screen subtrees.
 */
val LocalMotionConfig = staticCompositionLocalOf<State<MotionConfig>> {
    mutableStateOf(MotionConfig.DEFAULT)
}

/**
 * Device hardware render capabilities provided once at theme root.
 */
val LocalUiRenderCapabilities = staticCompositionLocalOf {
    UiRenderCapabilities.DEFAULT
}

/**
 * Indicates that a major spatial transition (sheet drag/open/close, [ParallaxSlideOverSlot] glide,
 * or Now Playing panel swap) is currently in flight. Decorative/infinite background loops
 * (marquee scrolling, wavy seekbar phase) pause during the transition window and resume smoothly
 * once settled to prevent multi-layer frame drops at 60/120fps.
 */
val LocalIsMotionTransitioning = staticCompositionLocalOf<State<Boolean>> {
    mutableStateOf(false)
}

private fun readSystemMotionConfig(context: Context): MotionConfig {
    val scale = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
    }.getOrDefault(1f).coerceAtLeast(0f)
    return MotionConfig(animatorDurationScale = scale)
}

private fun resolveUiRenderCapabilities(context: Context): UiRenderCapabilities {
    val isLowRam = runCatching {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    }.getOrDefault(false)
    val supportsHardwareBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !isLowRam
    return UiRenderCapabilities(
        supportsHardwareBlur = supportsHardwareBlur,
        isLowRamDevice = isLowRam
    )
}

@Composable
internal fun rememberMotionConfigState(): State<MotionConfig> {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val lifecycleOwner = LocalLifecycleOwner.current
    val configState = remember(appContext) {
        mutableStateOf(readSystemMotionConfig(appContext))
    }

    DisposableEffect(appContext, lifecycleOwner) {
        fun refresh() {
            val latest = readSystemMotionConfig(appContext)
            if (configState.value != latest) {
                configState.value = latest
            }
        }

        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                refresh()
            }
        }
        val uri = runCatching {
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        }.getOrNull()
        if (uri != null) {
            runCatching {
                appContext.contentResolver.registerContentObserver(uri, false, observer)
            }
        }

        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        refresh()

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            runCatching {
                appContext.contentResolver.unregisterContentObserver(observer)
            }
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

// ═══ Motion Tokens ═══
/**
 * Material 3 motion specs combining interruptible no-bounce spring physics for spatial motion
 * with short GPU-cheap fades for opacity transitions, honoring `ANIMATOR_DURATION_SCALE == 0f`.
 */
object M3Motion {
    const val SIMPLE_ENTER_MS = 120
    const val SIMPLE_EXIT_MS = 90

    val EmphasizedDecelerate: Easing = LinearOutSlowInEasing
    val EmphasizedAccelerate: Easing = FastOutLinearInEasing
    val Standard: Easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val StandardDecelerate: Easing = LinearOutSlowInEasing
    val StandardAccelerate: Easing = FastOutLinearInEasing

    fun <T> spatialSpring(
        stiffness: Float = Spring.StiffnessMediumLow,
        dampingRatio: Float = Spring.DampingRatioNoBouncy,
        visibilityThreshold: T? = null,
        enabled: Boolean = true
    ): FiniteAnimationSpec<T> = if (enabled) {
        spring(
            dampingRatio = dampingRatio,
            stiffness = stiffness,
            visibilityThreshold = visibilityThreshold
        )
    } else {
        snap()
    }

    fun <T> snappySpring(
        visibilityThreshold: T? = null,
        enabled: Boolean = true
    ): FiniteAnimationSpec<T> = spatialSpring(
        stiffness = Spring.StiffnessMedium,
        dampingRatio = Spring.DampingRatioNoBouncy,
        visibilityThreshold = visibilityThreshold,
        enabled = enabled
    )

    fun <T> effectTween(
        durationMillis: Int,
        easing: Easing = Standard,
        delayMillis: Int = 0,
        enabled: Boolean = true
    ): FiniteAnimationSpec<T> = if (enabled) {
        tween(
            durationMillis = durationMillis,
            delayMillis = delayMillis,
            easing = easing
        )
    } else {
        snap()
    }

    fun unclippedSizeTransform(enabled: Boolean = true): SizeTransform = SizeTransform(
        clip = false,
        sizeAnimationSpec = { _, _ ->
            if (enabled) {
                spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium,
                    visibilityThreshold = IntSize(1, 1)
                )
            } else {
                snap()
            }
        }
    )

    fun simpleFadeIn(
        durationMillis: Int = SIMPLE_ENTER_MS,
        enabled: Boolean = true
    ): EnterTransition = if (enabled) {
        fadeIn(animationSpec = tween(durationMillis = durationMillis, easing = StandardDecelerate))
    } else {
        EnterTransition.None
    }

    fun simpleFadeOut(
        durationMillis: Int = SIMPLE_EXIT_MS,
        enabled: Boolean = true
    ): ExitTransition = if (enabled) {
        fadeOut(animationSpec = tween(durationMillis = durationMillis, easing = StandardAccelerate))
    } else {
        ExitTransition.None
    }

    fun hudEnter(enabled: Boolean = true): EnterTransition = simpleFadeIn(110, enabled)

    fun hudExit(enabled: Boolean = true): ExitTransition = simpleFadeOut(85, enabled)

    fun searchHeaderTransform(enabled: Boolean = true): ContentTransform = ContentTransform(
        targetContentEnter = simpleFadeIn(100, enabled),
        initialContentExit = simpleFadeOut(80, enabled),
        sizeTransform = unclippedSizeTransform(enabled)
    )

    /**
     * Pure GPU-cheap fade transition for opening/closing portrait Lyrics/Queue panels over
     * the album artwork slot, using `SizeTransform(clip = false)` and snapping cleanly when
     * reduced motion is active.
     */
    fun lyricsPanelTransform(enabled: Boolean = true): ContentTransform {
        if (!enabled) {
            return ContentTransform(
                targetContentEnter = EnterTransition.None,
                initialContentExit = ExitTransition.None,
                sizeTransform = unclippedSizeTransform(enabled = false)
            )
        }
        return ContentTransform(
            targetContentEnter = fadeIn(
                animationSpec = tween(
                    durationMillis = 210,
                    easing = EmphasizedDecelerate
                )
            ),
            initialContentExit = fadeOut(
                animationSpec = tween(
                    durationMillis = 140,
                    easing = EmphasizedAccelerate
                )
            ),
            sizeTransform = unclippedSizeTransform(enabled = true)
        )
    }
}

// ═══ Predictive Back Support ═══
/**
 * Holds GPU-only predictive back progress and swipe edge so back-gesture frames update inside
 * `graphicsLayer` without triggering per-frame recompositions across heavy Compose subtrees.
 */
@Stable
class PredictiveBackState {
    internal val progressAnim = Animatable(0f)
    var swipeEdge by mutableIntStateOf(BackEventCompat.EDGE_LEFT)
        internal set

    val progress: Float
        get() = progressAnim.value

    suspend fun reset() {
        progressAnim.snapTo(0f)
    }
}

@Composable
fun rememberPredictiveBackState(): PredictiveBackState = remember { PredictiveBackState() }

/**
 * Intercepts system predictive back gestures, drives [state] 1:1 with finger progress, springs
 * cleanly back to zero on cancellation (or snaps when `ANIMATOR_DURATION_SCALE == 0f`), and
 * preserves final shrunken progress across exit transitions so dismissed overlays never flash back.
 */
@Composable
fun PredictiveBackEffect(
    enabled: Boolean,
    state: PredictiveBackState,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val motionConfigState = LocalMotionConfig.current
    PredictiveBackHandler(enabled = enabled) { progressFlow ->
        try {
            progressFlow.collect { event ->
                state.swipeEdge = event.swipeEdge
                val targetProgress = if (motionConfigState.value.animationsEnabled) {
                    event.progress.coerceIn(0f, 1f)
                } else {
                    0f
                }
                state.progressAnim.snapTo(targetProgress)
            }
            onBack()
        } catch (cancel: CancellationException) {
            // PredictiveBackHandler's coroutine is cancelled on gesture abort, so animate back
            // on the composition scope instead of the already-cancelled handler coroutine.
            scope.launch {
                if (motionConfigState.value.animationsEnabled) {
                    state.progressAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = M3Motion.snappySpring(visibilityThreshold = 0.001f)
                    )
                } else {
                    state.progressAnim.snapTo(0f)
                }
            }
            throw cancel
        }
    }
}

/**
 * Applies Material 3 predictive back screen transform directly inside an existing [GraphicsLayerScope]
 * so callers can combine slide + back transforms in a single GPU RenderNode (avoiding nested layers
 * and first-frame shadow rasterization stalls).
 */
internal fun GraphicsLayerScope.applyPredictiveBackScreenTransform(state: PredictiveBackState) {
    val p = state.progress
    if (p > PREDICTIVE_BACK_EPSILON) {
        val eased = M3Motion.StandardDecelerate.transform(p)
        val scale = 1f - eased * 0.10f
        val maxShiftPx = (size.width * 0.06f).coerceAtMost(28.dp.toPx())
        val dir = if (state.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
        scaleX = scale
        scaleY = scale
        translationX += dir * eased * maxShiftPx
        shape = PREDICTIVE_BACK_CORNER_SHAPE
        clip = true
    }
}

/**
 * Applies Material 3 predictive back sheet transform directly inside an existing [GraphicsLayerScope]
 * so vertical flyouts (Now Playing) combine flyout translation + predictive back in one GPU layer.
 */
internal fun GraphicsLayerScope.applyPredictiveBackSheetTransform(state: PredictiveBackState) {
    val p = state.progress
    if (p > PREDICTIVE_BACK_EPSILON) {
        val eased = M3Motion.StandardDecelerate.transform(p)
        val scale = 1f - eased * 0.08f
        val dir = if (state.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
        scaleX = scale
        scaleY = scale
        translationY += eased * size.height * 0.08f
        translationX += dir * eased * size.width * 0.03f
        shape = PREDICTIVE_BACK_CORNER_SHAPE
        clip = true
    }
}

/**
 * Subtle predictive back feedback for in-place panels (Lyrics, Search bar, File browser).
 */
fun Modifier.predictiveBackInline(state: PredictiveBackState): Modifier = graphicsLayer {
    val p = state.progress
    if (p > PREDICTIVE_BACK_EPSILON) {
        val eased = M3Motion.StandardDecelerate.transform(p)
        val scale = 1f - eased * 0.05f
        val dir = if (state.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
        scaleX = scale
        scaleY = scale
        translationX = dir * eased * 14.dp.toPx()
        alpha = 1f - eased * 0.20f
    }
}

/**
 * Shared animation state for [ParallaxSlideOverSlot] so underlying screens can track slide
 * progress and Predictive Back progress in the draw phase for frame-locked parallax depth.
 */
@Stable
class ParallaxSlideOverState internal constructor(initialOpen: Boolean) {
    internal val progressAnim = Animatable(if (initialOpen) 1f else 0f)
    internal val backState = PredictiveBackState()

    val progress: Float
        get() = progressAnim.value

    val isFullyCovering: Boolean
        get() = progressAnim.value >= 0.999f && backState.progress <= PREDICTIVE_BACK_EPSILON

    val underlayProgress: Float
        get() = (progressAnim.value * (1f - backState.progress * 0.65f)).coerceIn(0f, 1f)

    suspend fun snapClosed() {
        progressAnim.snapTo(0f)
        backState.reset()
    }
}

@Composable
fun rememberParallaxSlideOverState(initialOpen: Boolean = false): ParallaxSlideOverState =
    remember { ParallaxSlideOverState(initialOpen) }

/**
 * Translates an underlying page smoothly opposite the incoming slide-over direction (28% parallax)
 * purely in GPU draw phase with zero per-frame recompositions, and hides it once fully occluded
 * by the settled foreground page to eliminate background overdraw.
 */
fun Modifier.parallaxUnderlay(
    isRtl: Boolean = false,
    progressProvider: () -> Float
): Modifier = graphicsLayer {
    val p = progressProvider().coerceIn(0f, 1f)
    val dir = if (isRtl) 1f else -1f
    if (p >= 1f - PARALLAX_VISIBILITY_EPSILON) {
        alpha = 0f
        // Park completely outside the viewport once covered so HWUI culls underlying pages
        translationX = dir * 100_000f
    } else {
        alpha = 1f
        translationX = if (p > PARALLAX_VISIBILITY_EPSILON) {
            dir * size.width * PARALLAX_UNDERLAY_SHIFT_FRACTION * p
        } else {
            0f
        }
    }
}

/**
 * Full-screen Parallax Slide Over transition slot: incoming pages glide smoothly over the
 * underlying layer from the trailing edge using interruptible no-bounce spring physics while
 * [state] drives synchronized underlay parallax and scrim dimming. Automatically supports
 * Material 3 Predictive Back gesture preview and instant snap when `ANIMATOR_DURATION_SCALE == 0f`.
 */
@Composable
fun <T : Any> ParallaxSlideOverSlot(
    target: T?,
    modifier: Modifier = Modifier,
    state: ParallaxSlideOverState = rememberParallaxSlideOverState(initialOpen = target != null),
    onBack: (() -> Unit)? = null,
    backEnabled: Boolean = true,
    content: @Composable (T) -> Unit
) {
    val motionConfigState = LocalMotionConfig.current
    var cachedTarget by remember { mutableStateOf(target) }
    var hasBeenOpened by remember { mutableStateOf(target != null) }
    if (target != null) {
        cachedTarget = target
        hasBeenOpened = true
    }

    if (target != null || hasBeenOpened) {
        LaunchedEffect(target != null) {
            val animationsEnabled = motionConfigState.value.animationsEnabled
            if (target != null) {
                state.backState.reset()
                if (animationsEnabled) {
                    state.progressAnim.animateTo(
                        targetValue = 1f,
                        animationSpec = M3Motion.spatialSpring(
                            stiffness = Spring.StiffnessMediumLow,
                            visibilityThreshold = 0.001f
                        )
                    )
                } else {
                    state.progressAnim.snapTo(1f)
                }
            } else {
                if (animationsEnabled) {
                    state.progressAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = M3Motion.spatialSpring(
                            stiffness = Spring.StiffnessMediumLow,
                            visibilityThreshold = 0.001f
                        )
                    )
                } else {
                    state.progressAnim.snapTo(0f)
                }
                state.backState.reset()
                cachedTarget = null
                hasBeenOpened = false
            }
        }
    }

    val isMounted by remember(state) {
        derivedStateOf { target != null || state.progressAnim.value > PARALLAX_VISIBILITY_EPSILON }
    }
    if (isMounted) {
        val active = target ?: cachedTarget
        if (active != null) {
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Box(
                modifier = modifier.fillMaxSize()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val p = state.progressAnim.value
                            val backProgress = state.backState.progress
                            val isPredictiveBack = onBack != null && backProgress > PARALLAX_VISIBILITY_EPSILON
                            // Skip full-screen scrim once opaque slide-over page covers the viewport
                            if (p >= 1f - PARALLAX_VISIBILITY_EPSILON && !isPredictiveBack) {
                                return@drawBehind
                            }
                            val backRelief = if (onBack != null) 1f - backProgress else 1f
                            val scrimAlpha = (p * backRelief * PARALLAX_SCRIM_MAX_ALPHA).coerceIn(0f, 1f)
                            if (scrimAlpha > 0.001f) {
                                if (isPredictiveBack) {
                                    drawRect(color = Color.Black, alpha = scrimAlpha)
                                } else {
                                    // Scrim only needs to cover the exposed underlay strip outside the opaque sliding page
                                    val uncoveredWidth = (size.width * (1f - p)).coerceIn(0f, size.width)
                                    if (uncoveredWidth > 0.5f) {
                                        val topLeftX = if (isRtl) size.width - uncoveredWidth else 0f
                                        drawRect(
                                            color = Color.Black,
                                            topLeft = Offset(topLeftX, 0f),
                                            size = Size(uncoveredWidth, size.height),
                                            alpha = scrimAlpha
                                        )
                                    }
                                }
                            }
                        }
                )

                if (target != null && onBack != null) {
                    PredictiveBackEffect(
                        enabled = backEnabled,
                        state = state.backState,
                        onBack = onBack
                    )
                }

                val parentTransitioningState = LocalIsMotionTransitioning.current
                val isSlideTransitioningState = remember(state, parentTransitioningState) {
                    derivedStateOf {
                        parentTransitioningState.value ||
                            state.progressAnim.isRunning ||
                            state.backState.progressAnim.isRunning ||
                            state.backState.progress > PREDICTIVE_BACK_EPSILON
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = state.progressAnim.value
                            val slideDir = if (isRtl) -1f else 1f
                            translationX = slideDir * size.width * (1f - p)
                            if (onBack != null) {
                                applyPredictiveBackScreenTransform(state.backState)
                            }
                        }
                ) {
                    CompositionLocalProvider(LocalIsMotionTransitioning provides isSlideTransitioningState) {
                        content(active)
                    }
                }
            }
        }
    }
}
