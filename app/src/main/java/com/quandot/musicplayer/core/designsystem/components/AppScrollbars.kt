/**
 * AppScrollbars — Lightweight Material 3 scrollbar and thumb-and-teardrop fast scroller.
 *
 * @remarks
 * `Material3SystemScrollbar` draws via pure Compose `Canvas` to stay allocation-free and avoid
 * view-interop overhead while clipping cleanly above `bottomPadding` (MiniPlayer clearance).
 * `LibraryFastScroller` renders a sleek trailing-edge pill thumb with an optional Material You
 * right-pointing teardrop popup bubble during dragging, using draw-phase `graphicsLayer`
 * translation and conflated scroll dispatch for smooth 120Hz/144Hz scrubbing from 0% to 100%.
 *
 * @see LocalBottomContentPadding
 */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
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
private const val FAST_SCROLLER_HIDE_DELAY_MS = 1600L

private val THUMB_HEIGHT = 52.dp
private val THUMB_WIDTH_IDLE = 6.dp
private val THUMB_WIDTH_DRAGGING = 8.dp
private val THUMB_TRAILING_PADDING = 4.dp
private val TOUCH_STRIP_WIDTH = 24.dp
private val BUBBLE_SIZE = 62.dp
private val BUBBLE_END_OFFSET = 28.dp
private val BUBBLE_SAFE_PAD_H = 20.dp
private val BUBBLE_SAFE_PAD_V = 12.dp

/**
 * Square rotated -45° so the softly rounded `bottomEnd` corner points horizontally right (3 o'clock)
 * directly toward the fast-scroller thumb, matching Material You teardrop indicators.
 */
private val TeardropBubbleShape = RoundedCornerShape(
    topStartPercent = 50,
    topEndPercent = 50,
    bottomStartPercent = 50,
    bottomEndPercent = 12
)

// ═══ Thumb & Teardrop Fast Scroller ═══
/**
 * Trailing-edge fast scroller with a pill thumb and an optional Material You teardrop popup bubble.
 *
 * @remarks
 * - Spans the full height of its parent container above [bottomPadding] (MiniPlayer clearance).
 * - Guarantees full 0%..100% scrolling from the very first item to the very bottom including
 *   `afterContentPadding`, for both homogeneous lists/grids and heterogeneous detail screens.
 * - Shows the teardrop indicator bubble only when [getBubbleText] is provided and the user is
 *   actively dragging the thumb.
 */
@Composable
fun LibraryFastScroller(
    modifier: Modifier = Modifier,
    listState: LazyListState? = null,
    gridState: LazyGridState? = null,
    bottomPadding: Dp = LocalBottomContentPadding.current,
    getBubbleText: ((index: Int) -> String)? = null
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

    if (totalItems <= 1 || !isScrollable) return

    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val thumbHeightPx = remember(density) { with(density) { THUMB_HEIGHT.toPx() } }
    val bubbleSizePx = remember(density) { with(density) { BUBBLE_SIZE.toPx() } }
    val bubbleSafePadVPx = remember(density) { with(density) { BUBBLE_SAFE_PAD_V.toPx() } }

    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var trackHeightPx by remember { mutableFloatStateOf(1f) }

    val observedHeaderSizes = remember(listState, gridState, totalItems) {
        HashMap<Int, Int>(HEADER_SAMPLE_LIMIT)
    }
    val cachedRegularItemSpan = remember(listState, gridState, totalItems) {
        mutableFloatStateOf(0f)
    }

    val isScrollInProgress by remember(listState, gridState) {
        derivedStateOf {
            listState?.isScrollInProgress == true || gridState?.isScrollInProgress == true
        }
    }

    val passiveFractionState = remember(listState, gridState) {
        derivedStateOf {
            computePassiveFraction(listState, gridState)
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
            enabled = animationsEnabled
        ),
        label = "FastScrollerThumbAlpha"
    )

    val thumbWidthState = animateDpAsState(
        targetValue = if (isDragging) THUMB_WIDTH_DRAGGING else THUMB_WIDTH_IDLE,
        animationSpec = M3Motion.snappySpring(enabled = animationsEnabled),
        label = "FastScrollerThumbWidth"
    )

    val thumbColorState = animateColorAsState(
        targetValue = if (isDragging) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
        },
        animationSpec = M3Motion.effectTween(
            durationMillis = 120,
            easing = M3Motion.Standard,
            enabled = animationsEnabled
        ),
        label = "FastScrollerThumbColor"
    )

    val medianScratch = remember { IntArray(MEDIAN_SAMPLE_CAPACITY) }

    // Conflated channel keeps 120Hz/144Hz scrubbing allocation-free without cancelling scroll jobs mid-suspend
    val scrollChannel = remember(listState, gridState) {
        Channel<Float>(capacity = Channel.CONFLATED)
    }
    LaunchedEffect(listState, gridState, scrollChannel, observedHeaderSizes, cachedRegularItemSpan, medianScratch) {
        for (targetFraction in scrollChannel) {
            scrollToFraction(
                fraction = targetFraction,
                listState = listState,
                gridState = gridState,
                observedHeaderSizes = observedHeaderSizes,
                cachedRegularItemSpan = cachedRegularItemSpan,
                sampleScratch = medianScratch,
            )
        }
    }

    val currentGetBubbleText by rememberUpdatedState(getBubbleText)
    val currentTotalItems by rememberUpdatedState(totalItems)
    val hasBubbleProvider = getBubbleText != null

    val activeBubbleTextState = remember(hasBubbleProvider) {
        derivedStateOf {
            val provider = currentGetBubbleText ?: return@derivedStateOf ""
            if (!isDragging || currentTotalItems <= 0) return@derivedStateOf ""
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
            if (label.isNotEmpty() && label != lastHapticLabel) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                lastHapticLabel = label
            }
        }
    }

    Box(
        modifier = modifier
            .windowInsetsPadding(paneHorizontalInsets().only(WindowInsetsSides.End))
            .padding(top = 4.dp, bottom = bottomPadding + 4.dp)
            .fillMaxHeight()
            .width(BUBBLE_SIZE + BUBBLE_END_OFFSET + BUBBLE_SAFE_PAD_H + 16.dp)
            .onSizeChanged { size ->
                trackHeightPx = size.height.toFloat().coerceAtLeast(1f)
            }
    ) {
        // Right-pointing Material You teardrop popup indicator (isolated so label updates never recompose the track)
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
                    .padding(end = (BUBBLE_END_OFFSET - BUBBLE_SAFE_PAD_H).coerceAtLeast(0.dp))
            )
        }

        val thumbGrabSlopPx = remember(density) { with(density) { 16.dp.toPx() } }

        // Trailing-edge touch hitbox + vertical pill thumb
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .width(TOUCH_STRIP_WIDTH)
                .fillMaxHeight()
                .pointerInput(listState, gridState, scrollChannel) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // Never hijack trailing-edge taps (such as song MoreVert buttons) when the scrollbar thumb is hidden
                        if (!isThumbVisible) return@awaitEachGesture

                        fun dispatchTouchY(y: Float) {
                            val usableTrackPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
                            val fraction = ((y - thumbHeightPx / 2f) / usableTrackPx).coerceIn(0f, 1f)
                            dragFraction = fraction
                            scrollChannel.trySend(fraction)
                        }

                        val usableTrackPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)
                        val thumbTop = passiveFractionState.value.coerceIn(0f, 1f) * usableTrackPx
                        val thumbBottom = thumbTop + thumbHeightPx
                        val hitThumbDirectly = down.position.y in (thumbTop - thumbGrabSlopPx)..(thumbBottom + thumbGrabSlopPx)

                        var engaged = false
                        try {
                            if (hitThumbDirectly) {
                                engaged = true
                                isDragging = true
                                isThumbVisible = true
                                dispatchTouchY(down.position.y)
                                down.consume()
                            }

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                    ?: break
                                if (!change.pressed) break
                                if (!engaged) {
                                    if (abs(change.position.y - down.position.y) > viewConfiguration.touchSlop) {
                                        engaged = true
                                        isDragging = true
                                        isThumbVisible = true
                                    } else {
                                        continue
                                    }
                                }
                                dispatchTouchY(change.position.y)
                                change.consume()
                            }
                        } finally {
                            if (engaged) {
                                isDragging = false
                            }
                        }
                    }
                }
        ) {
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
                        translationY = (fraction.coerceIn(0f, 1f) * usableTrackPx)
                    }
                    .drawBehind {
                        if (size.width <= 0.5f || size.height <= 0.5f) return@drawBehind
                        val wPx = thumbWidthState.value.toPx().coerceIn(minOf(1f, size.width), size.width)
                        val radius = wPx / 2f
                        val leftX = if (layoutDirection == LayoutDirection.Rtl) 0f else size.width - wPx
                        drawRoundRect(
                            color = thumbColorState.value,
                            topLeft = Offset(leftX, 0f),
                            size = Size(wPx, size.height),
                            cornerRadius = CornerRadius(radius, radius)
                        )
                    }
            )
        }
    }
}

@Composable
private fun FastScrollerTeardropBubble(
    isDragging: Boolean,
    activeBubbleTextState: State<String>,
    dragFractionProvider: () -> Float,
    trackHeightPxProvider: () -> Float,
    thumbHeightPx: Float,
    bubbleSizePx: Float,
    bubbleSafePadVPx: Float,
    modifier: Modifier = Modifier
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
            val visualTop = (thumbCenterY - bubbleSizePx / 2f)
                .coerceIn(0f, (trackHeightPx - bubbleSizePx).coerceAtLeast(0f))
            translationY = visualTop - bubbleSafePadVPx
        }
    ) {
        // Extra safe padding inside AnimatedVisibility prevents its alpha layer from clipping
        // the -45° rotated teardrop tip and drop shadow beyond BUBBLE_SIZE bounds.
        Box(
            modifier = Modifier
                .padding(horizontal = BUBBLE_SAFE_PAD_H, vertical = BUBBLE_SAFE_PAD_V)
                .size(BUBBLE_SIZE),
            contentAlignment = Alignment.Center
        ) {
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { rotationZ = if (isRtl) 45f else -45f }
                    .background(
                        color = MaterialTheme.colorScheme.primary,
                        shape = TeardropBubbleShape
                    )
            )
            Text(
                text = displayLabel,
                color = MaterialTheme.colorScheme.onPrimary,
                fontSize = if (displayLabel.length >= 4) 17.sp else 26.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
