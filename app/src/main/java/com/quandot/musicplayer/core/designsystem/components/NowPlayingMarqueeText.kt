/**
 * NowPlayingMarqueeText — Horizontal edge-fading marquee text and fade math helpers.
 *
 * @remarks
 * Extracted from [com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSheet] while
 * preserving `internal` visibility on [computeMarqueeEdgeFadeFactors] for unit tests and
 * draw-phase GPU optimization.
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import android.os.Build
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import java.util.WeakHashMap
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

// Domain models & theme tokens
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig

// ═══ Constants ═══
internal const val MARQUEE_REPEAT_DELAY_MS = 2000
internal const val MARQUEE_INITIAL_DELAY_MS = 1200
internal const val MAX_OFFSCREEN_MARQUEE_TEXTURE_PX = 3840

private const val RESET_GLIDE_DURATION_MS = 260

// ═══ Public API / Composable ═══

/**
 * Single-line marquee text constrained strictly within its frame bounds (`clipToBounds`),
 * remaining crisp at rest and fading overflowing edges smoothly during scroll.
 *
 * @remarks
 * Renders the wrapped marquee copy via a cached [rememberGraphicsLayer] recording in the Draw
 * phase rather than conditionally composing a second `Text`, eliminating frame-1 Layout ->
 * Composition backwards writes. Passing [resetKey] (such as a track instance ID) keeps title
 * and artist marquees synchronized even when consecutive tracks share the same artist text.
 */
@Composable
internal fun MarqueeFadingText(
    text: String,
    style: TextStyle,
    color: Color,
    marqueeIterations: Int,
    repeatDelayMillis: Int,
    initialDelayMillis: Int,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    centered: Boolean = false,
    edgeFadeWidth: Dp = 20.dp,
    fadeOverlayColor: Color? = null,
    resetKey: Any? = Unit,
) {
    val density = LocalDensity.current
    val hostView = LocalView.current
    val gapPx = remember(density) { with(density) { MARQUEE_GAP_DP.dp.toPx() } }
    val velocityPxPerSec = remember(density) { with(density) { MARQUEE_VELOCITY_DP_PER_SEC.dp.toPx() } }
    val edgeFadePx = remember(density, edgeFadeWidth) { with(density) { edgeFadeWidth.toPx() } }

    // Written in onSizeChanged/onTextLayout and read strictly in LaunchedEffect & Draw phase
    val containerWidthPxState = remember { mutableIntStateOf(0) }
    val textWidthPxState = remember { mutableIntStateOf(0) }
    val placedYRef = remember { intArrayOf(0) }
    val copy2BaseXRef = remember { floatArrayOf(0f) }
    val scrollAnim = remember(text, resetKey) { Animatable(0f) }
    val textLayer = rememberGraphicsLayer()
    val layerCache = remember { MarqueeLayerCacheState() }

    val isUiForeground = LocalIsUiForeground.current.value
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val isScreenVisible = com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible.current
    LaunchedEffect(
        text,
        resetKey,
        marqueeIterations,
        repeatDelayMillis,
        initialDelayMillis,
        isUiForeground,
        isScreenVisible,
        animationsEnabled,
    ) {
        snapshotFlow {
            val containerW = containerWidthPxState.intValue
            val textW = textWidthPxState.intValue
            if (containerW in (1..<textW)) textW else 0
        }
            .distinctUntilChanged()
            .collectLatest { overflowTextW ->
                if ((overflowTextW <= 0) || (marqueeIterations <= 0) || !isUiForeground || !isScreenVisible || !animationsEnabled) {
                    if (scrollAnim.value > 0.5f) {
                        if (isUiForeground && isScreenVisible && animationsEnabled && (overflowTextW > 0)) {
                            MarqueeHighRefreshRateVoter.withHighRefreshRate(hostView) {
                                scrollAnim.animateTo(
                                    targetValue = 0f,
                                    animationSpec = tween(durationMillis = RESET_GLIDE_DURATION_MS, easing = FastOutSlowInEasing),
                                )
                            }
                        } else {
                            scrollAnim.snapTo(0f)
                        }
                    } else if (scrollAnim.value != 0f) {
                        scrollAnim.snapTo(0f)
                    }
                    return@collectLatest
                }
                val cyclePx = overflowTextW.toFloat() + gapPx
                val totalDurationMs = ((cyclePx / velocityPxPerSec) * 1000f).roundToInt().coerceAtLeast(1000)
                var remaining = marqueeIterations
                if (scrollAnim.value <= 0.5f) {
                    scrollAnim.snapTo(0f)
                    delay(initialDelayMillis.toLong().coerceAtLeast(0L).milliseconds)
                }
                while (remaining > 0) {
                    val startVal = scrollAnim.value.coerceIn(0f, cyclePx)
                    val remainingPx = (cyclePx - startVal).coerceAtLeast(0f)
                    val remainingMs = ((remainingPx / cyclePx) * totalDurationMs).roundToInt().coerceAtLeast(1)
                    if (remainingPx > 0.5f) {
                        MarqueeHighRefreshRateVoter.withHighRefreshRate(hostView) {
                            scrollAnim.animateTo(
                                targetValue = cyclePx,
                                animationSpec = tween(durationMillis = remainingMs, easing = LinearEasing),
                            )
                        }
                    }
                    scrollAnim.snapTo(0f)
                    if (remaining != Int.MAX_VALUE) remaining--
                    if (remaining > 0) {
                        delay(repeatDelayMillis.toLong().coerceAtLeast(0L).milliseconds)
                    }
                }
            }
    }

    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Layout(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged { containerWidthPxState.intValue = it.width }
            .horizontalFadingEdge(
                enabled = true,
                startEdgeWidth = edgeFadeWidth,
                endEdgeWidth = edgeFadeWidth,
                fadeOverlayColor = fadeOverlayColor,
                isFadeActiveProvider = {
                    val cw = containerWidthPxState.intValue
                    val tw = textWidthPxState.intValue
                    cw in (1..<tw)
                },
            ) {
                val cw = containerWidthPxState.intValue
                val tw = textWidthPxState.intValue
                computeMarqueeEdgeFadeFactorsPacked(
                    isOverflowing = cw in (1..<tw),
                    scrollOffsetPx = scrollAnim.value,
                    fadeWidthPx = edgeFadePx,
                    containerWidthPx = cw.toFloat(),
                    textWidthPx = tw.toFloat(),
                    gapPx = gapPx,
                )
            }
            .drawWithContent {
                drawContent()
                val offset = scrollAnim.value
                val cw = containerWidthPxState.intValue
                val tw = textWidthPxState.intValue
                if ((offset > 0.01f) && (cw in (1..<tw)) && (textLayer.size.width > 0)) {
                    val tx = if (isRtl) offset else -offset
                    translate(
                        left = copy2BaseXRef[0] + tx,
                        top = placedYRef[0].toFloat(),
                    ) {
                        drawLayer(textLayer)
                    }
                }
            },
        content = {
            Text(
                text = text,
                style = style,
                fontWeight = fontWeight,
                color = color,
                textAlign = TextAlign.Start,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                onTextLayout = { result ->
                    if (textWidthPxState.intValue != result.size.width) {
                        textWidthPxState.intValue = result.size.width
                    }
                },
                modifier = Modifier
                    .graphicsLayer {
                        val offset = scrollAnim.value
                        if (offset != 0f) {
                            translationX = if (isRtl) offset else -offset
                        }
                    }
                    .drawWithContent {
                        if ((size.width >= 1f) && (size.height >= 1f)) {
                            val w = size.width.roundToInt()
                            val h = size.height.roundToInt()
                            val useOffscreenTexture = shouldUseOffscreenMarqueeTexture(
                                containerWidthPx = containerWidthPxState.intValue,
                                textWidthPx = w,
                            )
                            if (!layerCache.isValidFor(
                                    text = text,
                                    style = style,
                                    fontWeight = fontWeight,
                                    color = color,
                                    widthPx = w,
                                    heightPx = h,
                                    density = density.density,
                                    fontScale = density.fontScale,
                                    useOffscreenTexture = useOffscreenTexture,
                                )
                            ) {
                                // Backing overflowing text with a hardware offscreen texture enables
                                // GPU bilinear sub-pixel filtering (<1px/frame at 120Hz/144Hz) and
                                // avoids re-recording/re-rasterizing text glyphs on every VSync.
                                textLayer.compositingStrategy = if (useOffscreenTexture) {
                                    LayerCompositingStrategy.Offscreen
                                } else {
                                    LayerCompositingStrategy.Auto
                                }
                                textLayer.record { this@drawWithContent.drawContent() }
                                layerCache.markValid(
                                    text = text,
                                    style = style,
                                    fontWeight = fontWeight,
                                    color = color,
                                    widthPx = w,
                                    heightPx = h,
                                    density = density.density,
                                    fontScale = density.fontScale,
                                    useOffscreenTexture = useOffscreenTexture,
                                )
                            }
                            drawLayer(textLayer)
                        } else {
                            drawContent()
                        }
                    },
            )
        },
    ) { measurables, constraints ->
        val unbounded = constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity)
        val primary = measurables[0].measure(unbounded)
        val layoutW = constraints.constrainWidth(primary.width)
        val layoutH = constraints.constrainHeight(primary.height)
        val overflows = (layoutW > 0) && (primary.width > layoutW)
        val yPos = ((layoutH - primary.height) / 2).coerceAtLeast(0)
        placedYRef[0] = yPos
        copy2BaseXRef[0] = if (isRtl) {
            (layoutW - primary.width) - (primary.width + gapPx)
        } else {
            primary.width + gapPx
        }
        layout(layoutW, layoutH) {
            if (!overflows) {
                val xPos = if (centered) ((layoutW - primary.width) / 2).coerceAtLeast(0) else 0
                primary.placeRelative(xPos, yPos)
            } else {
                primary.placeRelative(0, yPos)
            }
        }
    }
}

// ═══ High Refresh Rate & GPU Texture Helpers ═══

/**
 * Enables hardware offscreen texture backing for overflowing marquee text within safe GPU
 * texture bounds so fractional sub-pixel translation uses bilinear filtering at 90Hz–144Hz+.
 */
internal fun shouldUseOffscreenMarqueeTexture(
    containerWidthPx: Int,
    textWidthPx: Int,
): Boolean = (containerWidthPx in 1..<textWidthPx) && (textWidthPx <= MAX_OFFSCREEN_MARQUEE_TEXTURE_PX)

/**
 * Allocation-free invalidation tracker for the cached marquee [androidx.compose.ui.graphics.layer.GraphicsLayer].
 */
internal class MarqueeLayerCacheState {
    private var recordedText: String? = null
    private var recordedStyle: TextStyle? = null
    private var recordedFontWeight: FontWeight? = null
    private var recordedColor: Color = Color.Unspecified
    private var recordedWidthPx: Int = -1
    private var recordedHeightPx: Int = -1
    private var recordedDensity: Float = Float.NaN
    private var recordedFontScale: Float = Float.NaN
    private var recordedOffscreen: Boolean = false

    fun isValidFor(
        text: String,
        style: TextStyle,
        fontWeight: FontWeight?,
        color: Color,
        widthPx: Int,
        heightPx: Int,
        density: Float,
        fontScale: Float,
        useOffscreenTexture: Boolean,
    ): Boolean =
        (recordedText == text) &&
            (recordedStyle == style) &&
            (recordedFontWeight == fontWeight) &&
            (recordedColor == color) &&
            (recordedWidthPx == widthPx) &&
            (recordedHeightPx == heightPx) &&
            (recordedDensity == density) &&
            (recordedFontScale == fontScale) &&
            (recordedOffscreen == useOffscreenTexture)

    fun markValid(
        text: String,
        style: TextStyle,
        fontWeight: FontWeight?,
        color: Color,
        widthPx: Int,
        heightPx: Int,
        density: Float,
        fontScale: Float,
        useOffscreenTexture: Boolean,
    ) {
        recordedText = text
        recordedStyle = style
        recordedFontWeight = fontWeight
        recordedColor = color
        recordedWidthPx = widthPx
        recordedHeightPx = heightPx
        recordedDensity = density
        recordedFontScale = fontScale
        recordedOffscreen = useOffscreenTexture
    }
}

/**
 * Reference-counted high-refresh-rate vote tracker so overlapping marquees (e.g. Title + Artist)
 * maintain a single balanced vote per host surface without premature downgrade or leaked votes.
 */
internal class MarqueeRefreshVoteCounter<T : Any> {
    private val activeCounts = WeakHashMap<T, Int>()

    fun acquire(key: T): Boolean {
        val next = (activeCounts[key] ?: 0) + 1
        activeCounts[key] = next
        return next == 1
    }

    fun release(key: T): Boolean {
        val current = activeCounts[key] ?: return false
        return if (current <= 1) {
            activeCounts.remove(key)
            true
        } else {
            activeCounts[key] = current - 1
            false
        }
    }
}

/**
 * Votes [View.REQUESTED_FRAME_RATE_CATEGORY_HIGH] on Android 15+ (API 35+) ARR/LTPO displays
 * strictly while a marquee is actively scrolling, reverting to default during delays/pause.
 */
private object MarqueeHighRefreshRateVoter {
    private val counter = MarqueeRefreshVoteCounter<View>()

    inline fun <T> withHighRefreshRate(view: View, block: () -> T): T {
        acquire(view)
        return try {
            block()
        } finally {
            release(view)
        }
    }

    fun acquire(view: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        if (counter.acquire(view)) {
            view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        }
    }

    fun release(view: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        if (counter.release(view)) {
            view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        }
    }
}
