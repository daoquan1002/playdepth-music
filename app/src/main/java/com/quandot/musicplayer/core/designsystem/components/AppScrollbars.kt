/** AppScrollbars — Lightweight Material 3 scrollbar and thumb-and-teardrop fast scroller. */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets

// ═══ Constants ═══
internal const val FAST_SCROLLER_HIDE_DELAY_MS = 1600L

internal val THUMB_HEIGHT = 52.dp
internal val THUMB_WIDTH_IDLE = 6.dp
internal val THUMB_WIDTH_DRAGGING = 8.dp
internal val THUMB_TRAILING_PADDING = 4.dp
internal val TOUCH_STRIP_WIDTH = 24.dp
internal val THUMB_GRAB_SLOP = 16.dp
internal val BUBBLE_SIZE = 62.dp
internal val BUBBLE_END_OFFSET = 28.dp
internal val BUBBLE_SAFE_PAD_H = 20.dp
internal val BUBBLE_SAFE_PAD_V = 12.dp

/**
 * Square rotated -45° so the softly rounded `bottomEnd` corner points horizontally right (3 o'clock)
 * directly toward the fast-scroller thumb, matching Material You teardrop indicators.
 */
internal val TeardropBubbleShape = RoundedCornerShape(
    topStartPercent = 50,
    topEndPercent = 50,
    bottomStartPercent = 50,
    bottomEndPercent = 12,
)

internal val SYSTEM_SCROLLBAR_WIDTH = 4.dp
internal val SYSTEM_SCROLLBAR_MIN_THUMB_HEIGHT = 28.dp
internal val SYSTEM_SCROLLBAR_END_PADDING = 2.dp

// ═══ System Scrollbar ═══

/** Returns whether [listState] overflows its viewport and needs a trailing scrollbar gutter. */
@Composable
fun rememberIsScrollable(listState: LazyListState): Boolean {
    val isScrollable by remember(listState) {
        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
    }
    return isScrollable
}

/** Returns whether [scrollState] overflows its viewport and needs a trailing scrollbar gutter. */
@Composable
fun rememberIsScrollable(scrollState: ScrollState): Boolean {
    val isScrollable by remember(scrollState) {
        derivedStateOf { (scrollState.maxValue > 0) && (scrollState.maxValue != Int.MAX_VALUE) }
    }
    return isScrollable
}

/** Pure Compose Material 3 vertical scrollbar drawn in draw phase with zero scroll-time recomposition. */
@Composable
fun Material3SystemScrollbar(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    alwaysVisible: Boolean = true,
    bottomPadding: Dp = 0.dp,
) {
    if (!rememberIsScrollable(listState)) return
    SystemScrollbarCanvas(
        isScrollInProgress = listState.isScrollInProgress,
        alwaysVisible = alwaysVisible,
        bottomPadding = bottomPadding,
        modifier = modifier,
    ) { viewportHeight ->
        val info = listState.layoutInfo
        val totalItems = info.totalItemsCount
        val visibleItems = info.visibleItemsInfo
        if ((totalItems <= 0) || visibleItems.isEmpty()) return@SystemScrollbarCanvas null

        val avgItemSize = visibleItems.sumOf { it.size }.toFloat() / visibleItems.size.toFloat()
        if (avgItemSize <= 1f) return@SystemScrollbarCanvas null

        val estimatedTotalHeight = (avgItemSize * totalItems) +
            (info.mainAxisItemSpacing * (totalItems - 1).coerceAtLeast(0))
        val maxScrollOffset = (estimatedTotalHeight - viewportHeight).coerceAtLeast(1f)
        val firstItem = visibleItems.first()
        val scrollOffset = (firstItem.index * (avgItemSize + info.mainAxisItemSpacing)) -
            firstItem.offset.toFloat()
        (scrollOffset / maxScrollOffset).coerceIn(0f, 1f) to estimatedTotalHeight
    }
}

/** [ScrollState] overload of [Material3SystemScrollbar] for scrollable columns. */
@Composable
fun Material3SystemScrollbar(
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
    alwaysVisible: Boolean = true,
    bottomPadding: Dp = 0.dp,
) {
    if (!rememberIsScrollable(scrollState)) return
    SystemScrollbarCanvas(
        isScrollInProgress = scrollState.isScrollInProgress,
        alwaysVisible = alwaysVisible,
        bottomPadding = bottomPadding,
        modifier = modifier,
    ) { viewportHeight ->
        val maxScroll = scrollState.maxValue.toFloat()
        if (maxScroll <= 0f) return@SystemScrollbarCanvas null
        val totalHeight = viewportHeight + maxScroll
        (scrollState.value.toFloat() / maxScroll).coerceIn(0f, 1f) to totalHeight
    }
}

@Composable
private fun SystemScrollbarCanvas(
    isScrollInProgress: Boolean,
    alwaysVisible: Boolean,
    bottomPadding: Dp,
    modifier: Modifier,
    computeMetrics: (viewportHeight: Float) -> Pair<Float, Float>?,
) {
    val colorScheme = MaterialTheme.colorScheme
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val thumbColor by animateColorAsState(
        targetValue = if (isScrollInProgress) {
            colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
        } else {
            colorScheme.onSurfaceVariant.copy(alpha = if (alwaysVisible) 0.42f else 0f)
        },
        animationSpec = M3Motion.effectTween(
            durationMillis = if (isScrollInProgress) 100 else 280,
            easing = M3Motion.Standard,
            enabled = animationsEnabled,
        ),
        label = "SystemScrollbarThumbColor",
    )
    val trackColor = colorScheme.outlineVariant.copy(alpha = if (alwaysVisible) 0.18f else 0f)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .padding(end = SYSTEM_SCROLLBAR_END_PADDING, bottom = bottomPadding),
    ) {
        val viewportHeight = size.height
        if (viewportHeight <= 1f) return@Canvas
        val (progress, totalHeight) = computeMetrics(viewportHeight) ?: return@Canvas

        val barWidthPx = SYSTEM_SCROLLBAR_WIDTH.toPx()
        val minThumbPx = SYSTEM_SCROLLBAR_MIN_THUMB_HEIGHT.toPx()
        val thumbHeightPx = ((viewportHeight / totalHeight) * viewportHeight)
            .coerceIn(minThumbPx.coerceAtMost(viewportHeight), viewportHeight)
        val usableTrackPx = (viewportHeight - thumbHeightPx).coerceAtLeast(0f)
        val barX = if (layoutDirection == LayoutDirection.Rtl) 0f else size.width - barWidthPx
        val corner = CornerRadius(barWidthPx / 2f, barWidthPx / 2f)

        if (trackColor.alpha > 0f) {
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(barX, 0f),
                size = Size(barWidthPx, viewportHeight),
                cornerRadius = corner,
            )
        }
        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(barX, progress * usableTrackPx),
            size = Size(barWidthPx, thumbHeightPx),
            cornerRadius = corner,
        )
    }
}

// ═══ Thumb & Teardrop Fast Scroller ═══
/** Trailing-edge fast scroller with a pill thumb and an optional Material You teardrop popup bubble. */
@Composable
fun LibraryFastScroller(
    modifier: Modifier = Modifier,
    listState: LazyListState? = null,
    gridState: LazyGridState? = null,
    bottomPadding: Dp = LocalBottomContentPadding.current,
    thumbColor: Color = MaterialTheme.colorScheme.primary,
    applyEndWindowInsets: Boolean = true,
    enabled: Boolean = true,
    thumbOnlyTouchTarget: Boolean = false,
    getBubbleText: ((index: Int) -> String)? = null,
) {
    val totalItems by remember(listState, gridState) {
        derivedStateOf {
            listState?.layoutInfo?.totalItemsCount
                ?: gridState?.layoutInfo?.totalItemsCount
                ?: 0
        }
    }

    val isScrollable by remember(listState, gridState) {
        derivedStateOf {
            listState?.canScrollForward == true ||
                listState?.canScrollBackward == true ||
                gridState?.canScrollForward == true ||
                gridState?.canScrollBackward == true
        }
    }

    if ((totalItems <= 1) || !isScrollable) return

    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val thumbHeightPx = remember(density) { with(density) { THUMB_HEIGHT.toPx() } }
    val bubbleSizePx = remember(density) { with(density) { BUBBLE_SIZE.toPx() } }
    val bubbleSafePadVPx = remember(density) { with(density) { BUBBLE_SAFE_PAD_V.toPx() } }

    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var trackHeightPx by remember { mutableFloatStateOf(1f) }

    val metricsCache = remember(listState, gridState, totalItems) {
        FastScrollerMetricsCache()
    }

    val isScrollInProgress by remember(listState, gridState) {
        derivedStateOf {
            listState?.isScrollInProgress == true || gridState?.isScrollInProgress == true
        }
    }

    val passiveFractionState = remember(listState, gridState, metricsCache) {
        derivedStateOf {
            computePassiveFraction(listState, gridState, metricsCache)
        }
    }

    var isThumbVisible by remember { mutableStateOf(false) }
    LaunchedEffect(isScrollInProgress, isDragging) {
        if (isScrollInProgress || isDragging) {
            isThumbVisible = true
        } else {
            delay(FAST_SCROLLER_HIDE_DELAY_MS)
            isThumbVisible = false
        }
    }

    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val thumbAlphaState = animateFloatAsState(
        targetValue = if (isThumbVisible || isDragging) 1f else 0f,
        animationSpec = M3Motion.effectTween(
            durationMillis = if (isThumbVisible || isDragging) 120 else 260,
            easing = M3Motion.Standard,
            enabled = animationsEnabled,
        ),
        label = "FastScrollerThumbAlpha",
    )

    val thumbWidthState = animateDpAsState(
        targetValue = if (isDragging) THUMB_WIDTH_DRAGGING else THUMB_WIDTH_IDLE,
        animationSpec = M3Motion.snappySpring(enabled = animationsEnabled),
        label = "FastScrollerThumbWidth",
    )

    val thumbColorState = animateColorAsState(
        targetValue = if (isDragging) {
            thumbColor
        } else {
            thumbColor.copy(alpha = thumbColor.alpha * 0.72f)
        },
        animationSpec = M3Motion.effectTween(
            durationMillis = 120,
            easing = M3Motion.Standard,
            enabled = animationsEnabled,
        ),
        label = "FastScrollerThumbColor",
    )

    val scrollChannel = remember(listState, gridState) {
        Channel<Float>(capacity = Channel.CONFLATED)
    }
    LaunchedEffect(listState, gridState, scrollChannel, metricsCache) {
        for (targetFraction in scrollChannel) {
            scrollToFraction(
                fraction = targetFraction,
                listState = listState,
                gridState = gridState,
                metricsCache = metricsCache,
            )
        }
    }

    val currentGetBubbleText by rememberUpdatedState(getBubbleText)
    val currentTotalItems by rememberUpdatedState(totalItems)
    val hasBubbleProvider = getBubbleText != null

    val activeBubbleTextState = remember(hasBubbleProvider) {
        derivedStateOf {
            val provider = currentGetBubbleText ?: return@derivedStateOf ""
            if (!isDragging || (currentTotalItems <= 0)) return@derivedStateOf ""
            val idx = (dragFraction * (currentTotalItems - 1).coerceAtLeast(0))
                .roundToInt()
                .coerceIn(0, currentTotalItems - 1)
            provider(idx).trim()
        }
    }

    var lastHapticLabel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(isDragging, hasBubbleProvider) {
        if (!isDragging) {
            lastHapticLabel = null
            return@LaunchedEffect
        }
        if (!hasBubbleProvider) {
            if (lastHapticLabel == null) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                lastHapticLabel = ""
            }
            return@LaunchedEffect
        }
        snapshotFlow { activeBubbleTextState.value }.collectLatest { label ->
            if (label.isNotEmpty() && (label != lastHapticLabel)) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                lastHapticLabel = label
            }
        }
    }

    val trackInsetsModifier = if (applyEndWindowInsets) {
        Modifier.windowInsetsPadding(paneHorizontalInsets().only(WindowInsetsSides.End))
    } else {
        Modifier
    }
    val trackWidth = if (hasBubbleProvider) {
        BUBBLE_SIZE + BUBBLE_END_OFFSET + BUBBLE_SAFE_PAD_H + 16.dp
    } else {
        TOUCH_STRIP_WIDTH
    }

    Box(
        modifier = modifier
            .then(trackInsetsModifier)
            .padding(top = 4.dp, bottom = bottomPadding + 4.dp)
            .fillMaxHeight()
            .width(trackWidth)
            .onSizeChanged { size ->
                trackHeightPx = size.height.toFloat().coerceAtLeast(1f)
            },
    ) {
        if (hasBubbleProvider) {
            FastScrollerTeardropBubble(
                isDragging = isDragging,
                activeBubbleTextState = activeBubbleTextState,
                dragFractionProvider = { dragFraction },
                trackHeightPxProvider = { trackHeightPx },
                thumbHeightPx = thumbHeightPx,
                bubbleSizePx = bubbleSizePx,
                bubbleSafePadVPx = bubbleSafePadVPx,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = (BUBBLE_END_OFFSET - BUBBLE_SAFE_PAD_H).coerceAtLeast(0.dp)),
            )
        }

        val thumbGrabSlopPx = remember(density) { with(density) { THUMB_GRAB_SLOP.toPx() } }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = THUMB_TRAILING_PADDING)
                .width(THUMB_WIDTH_DRAGGING)
                .height(THUMB_HEIGHT)
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    alpha = thumbAlphaState.value
                    val fraction = if (isDragging) dragFraction else passiveFractionState.value
                    val usableTrackPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)
                    translationY = fraction.coerceIn(0f, 1f) * usableTrackPx
                }
                .drawBehind {
                    if ((size.width <= 0.5f) || (size.height <= 0.5f)) return@drawBehind
                    val wPx = thumbWidthState.value.toPx().coerceIn(minOf(1f, size.width), size.width)
                    val radius = wPx / 2f
                    val leftX = if (layoutDirection == LayoutDirection.Rtl) 0f else size.width - wPx
                    drawRoundRect(
                        color = thumbColorState.value,
                        topLeft = Offset(leftX, 0f),
                        size = Size(wPx, size.height),
                        cornerRadius = CornerRadius(radius, radius),
                    )
                },
        )

        val isTouchActive = (enabled && isThumbVisible) || isDragging
        if (isTouchActive) {
            val touchCoordsRef = remember { arrayOfNulls<LayoutCoordinates>(1) }
            val touchBoxTopPxRef = remember { intArrayOf(0) }
            val currentThumbOnly by rememberUpdatedState(thumbOnlyTouchTarget)
            val touchTargetModifier = if (thumbOnlyTouchTarget) {
                val touchWindowHeightDp = remember(density, trackHeightPx, thumbHeightPx, thumbGrabSlopPx) {
                    val windowPx = (thumbHeightPx + (thumbGrabSlopPx * 2f)).coerceAtMost(trackHeightPx)
                    with(density) { windowPx.toDp() }
                }
                Modifier
                    .align(Alignment.TopEnd)
                    .width(TOUCH_STRIP_WIDTH)
                    .height(touchWindowHeightDp)
                    .offset {
                        val topPx = if (isDragging) {
                            touchBoxTopPxRef[0]
                        } else {
                            computeThumbTouchWindow(
                                fraction = passiveFractionState.value,
                                trackHeightPx = trackHeightPx,
                                thumbHeightPx = thumbHeightPx,
                                grabSlopPx = thumbGrabSlopPx,
                            ).topPx.also { touchBoxTopPxRef[0] = it }
                        }
                        IntOffset(0, topPx)
                    }
                    .onPlaced { touchCoordsRef[0] = it }
            } else {
                Modifier
                    .align(Alignment.TopEnd)
                    .width(TOUCH_STRIP_WIDTH)
                    .fillMaxHeight()
            }

            Box(
                modifier = touchTargetModifier.pointerInput(listState, gridState, scrollChannel) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!isThumbVisible) return@awaitEachGesture

                        fun toTrackY(localY: Float): Float {
                            if (!currentThumbOnly) return localY
                            val boxTopY = touchCoordsRef[0]
                                ?.takeIf { it.isAttached }
                                ?.positionInParent()
                                ?.y
                                ?: touchBoxTopPxRef[0].toFloat()
                            return boxTopY + localY
                        }

                        fun dispatchTouchY(trackY: Float) {
                            val usableTrackPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
                            val fraction = ((trackY - (thumbHeightPx / 2f)) / usableTrackPx).coerceIn(0f, 1f)
                            dragFraction = fraction
                            scrollChannel.trySend(fraction)
                        }

                        val downTrackY = toTrackY(down.position.y)
                        val usableTrackPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)
                        val thumbTop = passiveFractionState.value.coerceIn(0f, 1f) * usableTrackPx
                        val thumbBottom = thumbTop + thumbHeightPx
                        val hitThumbDirectly = currentThumbOnly ||
                            (downTrackY in (thumbTop - thumbGrabSlopPx)..(thumbBottom + thumbGrabSlopPx))

                        var engaged = false
                        try {
                            if (hitThumbDirectly) {
                                engaged = true
                                isDragging = true
                                isThumbVisible = true
                                dispatchTouchY(downTrackY)
                                down.consume()
                            }

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                    ?: break
                                if (!change.pressed) break
                                val currentTrackY = toTrackY(change.position.y)
                                if (!engaged) {
                                    if (abs(currentTrackY - downTrackY) > viewConfiguration.touchSlop) {
                                        engaged = true
                                        isDragging = true
                                        isThumbVisible = true
                                    } else {
                                        continue
                                    }
                                }
                                dispatchTouchY(currentTrackY)
                                change.consume()
                            }
                        } finally {
                            if (engaged) {
                                isDragging = false
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
internal fun FastScrollerTeardropBubble(
    isDragging: Boolean,
    activeBubbleTextState: State<String>,
    dragFractionProvider: () -> Float,
    trackHeightPxProvider: () -> Float,
    thumbHeightPx: Float,
    bubbleSizePx: Float,
    bubbleSafePadVPx: Float,
    modifier: Modifier = Modifier,
) {
    val activeBubbleText = activeBubbleTextState.value
    val lastNonEmptyLabelRef = remember { arrayOf("") }
    val displayLabel = activeBubbleText.ifEmpty { lastNonEmptyLabelRef[0] }
    SideEffect {
        if (activeBubbleText.isNotEmpty()) {
            lastNonEmptyLabelRef[0] = activeBubbleText
        }
    }

    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    AnimatedVisibility(
        visible = isDragging && activeBubbleText.isNotEmpty(),
        enter = M3Motion.simpleFadeIn(90, animationsEnabled),
        exit = M3Motion.simpleFadeOut(110, animationsEnabled),
        modifier = modifier.graphicsLayer {
            val trackHeightPx = trackHeightPxProvider()
            val usableTrackPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)
            val thumbCenterY = (dragFractionProvider() * usableTrackPx) + (thumbHeightPx / 2f)
            val visualTop = (thumbCenterY - (bubbleSizePx / 2f))
                .coerceIn(0f, (trackHeightPx - bubbleSizePx).coerceAtLeast(0f))
            translationY = visualTop - bubbleSafePadVPx
        },
    ) {
        Box(
            modifier = Modifier
                .padding(horizontal = BUBBLE_SAFE_PAD_H, vertical = BUBBLE_SAFE_PAD_V)
                .size(BUBBLE_SIZE),
            contentAlignment = Alignment.Center,
        ) {
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { rotationZ = if (isRtl) 45f else -45f }
                    .background(
                        color = MaterialTheme.colorScheme.primary,
                        shape = TeardropBubbleShape,
                    ),
            )
            Text(
                text = displayLabel,
                color = MaterialTheme.colorScheme.onPrimary,
                fontSize = if (displayLabel.length >= 4) 17.sp else 26.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
