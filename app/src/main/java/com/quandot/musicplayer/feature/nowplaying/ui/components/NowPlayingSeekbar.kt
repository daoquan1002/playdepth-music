/** NowPlayingSeekbar — Isolated playback seekbar for Now Playing supporting wavy and standard styles. */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.components.formatElapsedMmSs
import com.quandot.musicplayer.core.designsystem.components.rememberVsyncSmoothProgress

import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle

// ═══ Constants & Pure Helpers ═══
private val SEEKBAR_THUMB_SHAPE = RoundedCornerShape(50)
private const val MIN_WAVY_FRAME_INTERVAL_NS = 14_000_000L
private const val MAX_WAVY_DT_SEC = 0.08f
private const val NANOS_PER_SEC_FLOAT = 1_000_000_000f
private const val WAVE_PHASE_RAD_PER_SEC = 3.4f
private const val WAVE_AMPLITUDE_TWEEN_MS = 240
private const val REWIND_END_THRESHOLD_FRAC = 0.80f
private const val REWIND_TARGET_MAX_FRAC = 0.08f
private const val REWIND_INTERRUPT_MIN_FRAC = 0.12f
private const val REWIND_POST_SEEK_COOLDOWN_MS = 600L
private const val SEEKBAR_VSYNC_EXTRAPOLATION_CAP_MS = 180f
private const val STANDARD_SLIDER_VSYNC_MIN_INTERVAL_NS = 14_000_000L

internal fun computeClampedWavyDtSec(
    lastCommittedNanos: Long,
    nowNanos: Long,
): Float {
    if (lastCommittedNanos <= 0L) return 0f
    return ((nowNanos - lastCommittedNanos) / NANOS_PER_SEC_FLOAT).coerceIn(0f, MAX_WAVY_DT_SEC)
}

internal fun shouldStartTrackEndSpringRewind(
    prevFraction: Float,
    currFraction: Float,
    animationsEnabled: Boolean,
    msSinceUserSeekEnd: Long,
): Boolean = animationsEnabled &&
    (prevFraction >= REWIND_END_THRESHOLD_FRAC) &&
    (currFraction <= REWIND_TARGET_MAX_FRAC) &&
    (msSinceUserSeekEnd >= REWIND_POST_SEEK_COOLDOWN_MS)

// ═══ Public Seekbar Composable ═══
@Composable
internal fun NowPlayingSeekbar(
    songId: Long,
    instanceId: Long,
    progressFlow: StateFlow<Float>,
    currentPositionMsFlow: StateFlow<Long>,
    durationMs: Long,
    isActive: Boolean,
    isPlaying: Boolean,
    seekbarStyle: NowPlayingSeekbarStyle,
    formattedDuration: String,
    palette: NowPlayingPalette,
    onProgressChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    isCompact: Boolean = false,
    inlineTimestamps: Boolean = false,
    slimVertical: Boolean = false,
    onSeekingChanged: ((Boolean) -> Unit)? = null,
) {
    var isUserSeeking by remember { mutableStateOf(value = false) }
    val seekProgressState = remember { mutableFloatStateOf(0f) }
    val seekProgressProvider = remember(seekProgressState) { { seekProgressState.floatValue } }
    val currentOnSeekingChanged by rememberUpdatedState(onSeekingChanged)

    LaunchedEffect(isActive, songId, instanceId) {
        if (isUserSeeking) {
            isUserSeeking = false
            currentOnSeekingChanged?.invoke(false)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (isUserSeeking) {
                isUserSeeking = false
                currentOnSeekingChanged?.invoke(false)
            }
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        if (inlineTimestamps) {
            Row(
                modifier = modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp),
            ) {
                NowPlayingElapsedTimeText(
                    currentPositionMsFlow = currentPositionMsFlow,
                    isActive = isActive,
                    durationMs = durationMs,
                    isUserSeeking = isUserSeeking,
                    seekProgressProvider = seekProgressProvider,
                    color = palette.secondaryContentColor,
                    fontWeight = FontWeight.SemiBold,
                )
                NowPlayingSeekbarSliderTrack(
                    songId = songId,
                    instanceId = instanceId,
                    progressFlow = progressFlow,
                    durationMs = durationMs,
                    isActive = isActive,
                    isPlaying = isPlaying,
                    seekbarStyle = seekbarStyle,
                    palette = palette,
                    isUserSeeking = isUserSeeking,
                    seekProgressProvider = seekProgressProvider,
                    onSeekStartOrUpdate = { clamped ->
                        if (!isUserSeeking) {
                            currentOnSeekingChanged?.invoke(true)
                        }
                        isUserSeeking = true
                        seekProgressState.floatValue = clamped
                    },
                    onSeekCommit = { finalValue ->
                        val target = if (finalValue.isFinite()) {
                            finalValue.coerceIn(0f, 1f)
                        } else {
                            seekProgressState.floatValue.coerceIn(0f, 1f)
                        }
                        seekProgressState.floatValue = target
                        onProgressChange(target)
                        isUserSeeking = false
                        currentOnSeekingChanged?.invoke(false)
                    },
                    isCompact = isCompact,
                    inlineTimestamps = true,
                    slimVertical = slimVertical,
                    modifier = if (isCompact) Modifier.weight(1f).height(30.dp) else Modifier.weight(1f),
                )
                Text(
                    text = formattedDuration,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.secondaryContentColor,
                )
            }
        } else {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(
                        vertical = when {
                            slimVertical -> 0.dp
                            isCompact -> 4.dp
                            else -> 10.dp
                        },
                    ),
            ) {
                NowPlayingSeekbarSliderTrack(
                    songId = songId,
                    instanceId = instanceId,
                    progressFlow = progressFlow,
                    durationMs = durationMs,
                    isActive = isActive,
                    isPlaying = isPlaying,
                    seekbarStyle = seekbarStyle,
                    palette = palette,
                    isUserSeeking = isUserSeeking,
                    seekProgressProvider = seekProgressProvider,
                    onSeekStartOrUpdate = { clamped ->
                        if (!isUserSeeking) {
                            currentOnSeekingChanged?.invoke(true)
                        }
                        isUserSeeking = true
                        seekProgressState.floatValue = clamped
                    },
                    onSeekCommit = { finalValue ->
                        val target = if (finalValue.isFinite()) {
                            finalValue.coerceIn(0f, 1f)
                        } else {
                            seekProgressState.floatValue.coerceIn(0f, 1f)
                        }
                        seekProgressState.floatValue = target
                        onProgressChange(target)
                        isUserSeeking = false
                        currentOnSeekingChanged?.invoke(false)
                    },
                    isCompact = isCompact,
                    inlineTimestamps = false,
                    slimVertical = slimVertical,
                    modifier = if (slimVertical) Modifier.fillMaxWidth().height(28.dp) else Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    NowPlayingElapsedTimeText(
                        currentPositionMsFlow = currentPositionMsFlow,
                        isActive = isActive,
                        durationMs = durationMs,
                        isUserSeeking = isUserSeeking,
                        seekProgressProvider = seekProgressProvider,
                        color = palette.secondaryContentColor,
                        fontWeight = null,
                    )
                    Text(
                        text = formattedDuration,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.secondaryContentColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun NowPlayingElapsedTimeText(
    currentPositionMsFlow: StateFlow<Long>,
    isActive: Boolean,
    durationMs: Long,
    isUserSeeking: Boolean,
    seekProgressProvider: () -> Float,
    color: Color,
    fontWeight: FontWeight?,
) {
    val elapsedSecState = remember(currentPositionMsFlow, isActive) {
        mutableLongStateOf((currentPositionMsFlow.value / 1000L).coerceAtLeast(0L))
    }
    if (isActive) {
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(currentPositionMsFlow, lifecycleOwner) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                currentPositionMsFlow.collect { posMs ->
                    val sec = (posMs / 1000L).coerceAtLeast(0L)
                    if (elapsedSecState.longValue != sec) {
                        elapsedSecState.longValue = sec
                    }
                }
            }
        }
    }

    val displaySec by remember(isUserSeeking, durationMs, elapsedSecState, seekProgressProvider) {
        derivedStateOf {
            if (isUserSeeking && (durationMs > 0L)) {
                ((seekProgressProvider() * durationMs).toLong().coerceIn(0L, durationMs) / 1000L).coerceAtLeast(0L)
            } else {
                elapsedSecState.longValue
            }
        }
    }
    val elapsedText = remember(displaySec) { formatElapsedMmSs(displaySec) }

    Text(
        text = elapsedText,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = fontWeight,
        color = color,
    )
}

// ═══ Seekbar Track Controller ═══
@Composable
private fun NowPlayingSeekbarSliderTrack(
    songId: Long,
    instanceId: Long,
    progressFlow: StateFlow<Float>,
    durationMs: Long,
    isActive: Boolean,
    isPlaying: Boolean,
    seekbarStyle: NowPlayingSeekbarStyle,
    palette: NowPlayingPalette,
    isUserSeeking: Boolean,
    seekProgressProvider: () -> Float,
    onSeekStartOrUpdate: (Float) -> Unit,
    onSeekCommit: (Float) -> Unit,
    isCompact: Boolean,
    inlineTimestamps: Boolean,
    slimVertical: Boolean,
    modifier: Modifier = Modifier,
) {
    val progressState = progressFlow.collectWhenActive(isActive)

    val rewindAnim = remember { Animatable(0f) }
    val rewindScope = rememberCoroutineScope()
    var rewindJob by remember { mutableStateOf<Job?>(null) }
    val rewindTokenRef = remember { longArrayOf(0L) }
    val isRewindingState = remember { mutableStateOf(value = false) }
    val hasSnappedRewindState = remember { mutableStateOf(value = false) }
    val rewindAnchorProgressState = remember { mutableFloatStateOf(0f) }
    val lastUserSeekEndMsRef = remember { longArrayOf(0L) }
    val motionConfigState = LocalMotionConfig.current
    val animationsEnabled = motionConfigState.value.animationsEnabled

    LaunchedEffect(isActive, isUserSeeking, songId, instanceId) {
        if (!isActive || isUserSeeking) {
            rewindTokenRef[0]++
            rewindJob?.cancel()
            rewindJob = null
            isRewindingState.value = false
            hasSnappedRewindState.value = false
            return@LaunchedEffect
        }
        var prev = progressState.value
        snapshotFlow { progressState.value }.collect { curr ->
            if (isRewindingState.value) {
                if (curr > REWIND_INTERRUPT_MIN_FRAC) {
                    rewindTokenRef[0]++
                    rewindJob?.cancel()
                    rewindJob = null
                    isRewindingState.value = false
                    hasSnappedRewindState.value = false
                }
            } else if (
                shouldStartTrackEndSpringRewind(
                    prevFraction = prev,
                    currFraction = curr,
                    animationsEnabled = motionConfigState.value.animationsEnabled,
                    msSinceUserSeekEnd = SystemClock.uptimeMillis() - lastUserSeekEndMsRef[0],
                )
            ) {
                val startFrom = prev.coerceIn(0f, 1f)
                rewindJob?.cancel()
                val myToken = ++rewindTokenRef[0]
                rewindAnchorProgressState.floatValue = startFrom
                hasSnappedRewindState.value = false
                isRewindingState.value = true
                rewindJob = rewindScope.launch {
                    try {
                        rewindAnim.snapTo(startFrom)
                        hasSnappedRewindState.value = true
                        if (motionConfigState.value.animationsEnabled) {
                            rewindAnim.animateTo(
                                targetValue = 0f,
                                animationSpec = M3Motion.spatialSpring(
                                    stiffness = Spring.StiffnessMediumLow,
                                    visibilityThreshold = 0.001f,
                                ),
                            )
                        } else {
                            rewindAnim.snapTo(0f)
                        }
                    } finally {
                        if (rewindTokenRef[0] == myToken) {
                            isRewindingState.value = false
                            hasSnappedRewindState.value = false
                        }
                    }
                }
            }
            prev = curr
        }
    }

    val smoothProgressState = rememberVsyncSmoothProgress(
        songId = songId,
        instanceId = instanceId,
        durationMs = durationMs,
        progressState = progressState,
        isActive = isActive,
        isPlaying = isPlaying,
        isUserSeeking = isUserSeeking,
        isRewinding = isRewindingState.value,
        maxExtrapolationMs = SEEKBAR_VSYNC_EXTRAPOLATION_CAP_MS,
        minFrameIntervalNs = if (seekbarStyle == NowPlayingSeekbarStyle.WAVY) {
            0L
        } else {
            STANDARD_SLIDER_VSYNC_MIN_INTERVAL_NS
        },
    )

    val displayProgressProvider = remember(
        smoothProgressState,
        isUserSeeking,
        seekProgressProvider,
        isRewindingState,
        hasSnappedRewindState,
        rewindAnchorProgressState,
        rewindAnim,
    ) {
        {
            val raw = when {
                isUserSeeking -> seekProgressProvider()
                isRewindingState.value -> {
                    if (hasSnappedRewindState.value) rewindAnim.value else rewindAnchorProgressState.floatValue
                }
                else -> smoothProgressState.readFraction()
            }
            if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
        }
    }

    val cancelRewind = {
        if (isRewindingState.value) {
            rewindTokenRef[0]++
            rewindJob?.cancel()
            rewindJob = null
            isRewindingState.value = false
            hasSnappedRewindState.value = false
        }
    }

    val thumbHeight = when {
        inlineTimestamps && isCompact -> 22.dp
        slimVertical -> 24.dp
        inlineTimestamps -> 30.dp
        else -> 44.dp
    }

    if (seekbarStyle == NowPlayingSeekbarStyle.WAVY) {
        val isUiForeground = LocalIsUiForeground.current.value
        val shouldAnimateWave = isActive && isUiForeground && animationsEnabled &&
            isPlaying && !isUserSeeking && !isRewindingState.value
        val waveAmplitudeFractionState = animateFloatAsState(
            targetValue = if (shouldAnimateWave) 1f else 0f,
            animationSpec = M3Motion.effectTween(
                durationMillis = WAVE_AMPLITUDE_TWEEN_MS,
                easing = M3Motion.Standard,
                enabled = animationsEnabled,
            ),
            label = "WavySeekbarAmplitude",
        )
        val wavePhaseState = remember { mutableFloatStateOf(0f) }
        LaunchedEffect(shouldAnimateWave) {
            if (!shouldAnimateWave) return@LaunchedEffect
            var lastCommittedNanos = 0L
            while (true) {
                withFrameNanos { nowNanos ->
                    if (lastCommittedNanos == 0L) {
                        lastCommittedNanos = nowNanos
                        return@withFrameNanos
                    }
                    val deltaNanos = nowNanos - lastCommittedNanos
                    if (deltaNanos < MIN_WAVY_FRAME_INTERVAL_NS) return@withFrameNanos
                    val dtSec = computeClampedWavyDtSec(lastCommittedNanos, nowNanos)
                    lastCommittedNanos = nowNanos
                    wavePhaseState.floatValue =
                        (wavePhaseState.floatValue + (dtSec * WAVE_PHASE_RAD_PER_SEC)) % (2f * PI.toFloat())
                }
            }
        }

        WavySeekbarCanvas(
            displayProgressProvider = displayProgressProvider,
            waveAmplitudeProvider = { waveAmplitudeFractionState.value },
            wavePhaseProvider = { wavePhaseState.floatValue },
            isAnimating = shouldAnimateWave || isRewindingState.value || smoothProgressState.isSmoothingEnabled,
            activeColor = palette.seekbarActiveColor,
            inactiveColor = palette.inactiveTrackColor,
            thumbHeight = thumbHeight,
            onSeekStartOrUpdate = { clamped ->
                cancelRewind()
                onSeekStartOrUpdate(clamped)
            },
            onSeekCommit = { clamped ->
                lastUserSeekEndMsRef[0] = SystemClock.uptimeMillis()
                smoothProgressState.snapTo(clamped)
                onSeekCommit(clamped)
            },
            modifier = modifier,
        )
    } else {
        StandardSeekbarSlider(
            displayProgressProvider = displayProgressProvider,
            palette = palette,
            thumbHeight = thumbHeight,
            onSeekStartOrUpdate = { clamped ->
                cancelRewind()
                onSeekStartOrUpdate(clamped)
            },
            onSeekCommit = { clamped ->
                lastUserSeekEndMsRef[0] = SystemClock.uptimeMillis()
                smoothProgressState.snapTo(clamped)
                onSeekCommit(clamped)
            },
            modifier = modifier,
        )
    }
}

// ═══ WAVY & STANDARD Draw Renderers ═══
@Composable
private fun WavySeekbarCanvas(
    displayProgressProvider: () -> Float,
    waveAmplitudeProvider: () -> Float,
    wavePhaseProvider: () -> Float,
    isAnimating: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    thumbHeight: Dp,
    onSeekStartOrUpdate: (Float) -> Unit,
    onSeekCommit: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val wavePath = remember { Path() }
    val density = LocalDensity.current
    val wavyStroke = remember(density) {
        Stroke(
            width = with(density) { 4.dp.toPx() },
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
    }
    val currentOnSeekStartOrUpdate by rememberUpdatedState(onSeekStartOrUpdate)
    val currentOnSeekCommit by rememberUpdatedState(onSeekCommit)

    val minContainerHeight = maxOf(thumbHeight, 44.dp)

    val semanticsProgress by remember(displayProgressProvider) {
        derivedStateOf {
            (displayProgressProvider().coerceIn(0f, 1f) * 20f).toInt() / 20f
        }
    }

    Layout(
        content = {},
        modifier = modifier
            .preferredFrameRate(if (isAnimating) FrameRateCategory.High else FrameRateCategory.Default)
            .semantics(mergeDescendants = true) {
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = semanticsProgress,
                    range = 0f..1f,
                )
                setProgress { targetValue ->
                    val clamped = if (targetValue.isFinite()) targetValue.coerceIn(0f, 1f) else 0f
                    currentOnSeekStartOrUpdate(clamped)
                    currentOnSeekCommit(clamped)
                    true
                }
            }
            .pointerInput(Unit) {
                val strokePx = 4.dp.toPx()
                val halfStroke = strokePx / 2f
                fun xToFraction(x: Float, widthPx: Float): Float {
                    val trackSpan = (widthPx - strokePx).coerceAtLeast(1f)
                    return ((x - halfStroke) / trackSpan).coerceIn(0f, 1f)
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val widthPx = size.width.toFloat().coerceAtLeast(1f)
                    val touchSlop = viewConfiguration.touchSlop
                    var isHorizontalDragging = false
                    var isVerticalCancelled = false
                    var lastFraction = xToFraction(down.position.x, widthPx)

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.changedToUpIgnoreConsumed()) {
                            if (!isVerticalCancelled) {
                                if (!isHorizontalDragging) {
                                    lastFraction = xToFraction(change.position.x, widthPx)
                                    currentOnSeekStartOrUpdate(lastFraction)
                                }
                                currentOnSeekCommit(lastFraction)
                                change.consume()
                            }
                            break
                        }
                        if (!change.pressed) {
                            if (isHorizontalDragging) {
                                currentOnSeekCommit(lastFraction)
                            }
                            break
                        }
                        val dx = change.position.x - down.position.x
                        val dy = change.position.y - down.position.y
                        if (!isHorizontalDragging && !isVerticalCancelled) {
                            if ((abs(dx) > touchSlop) && (abs(dx) >= abs(dy))) {
                                isHorizontalDragging = true
                                lastFraction = xToFraction(change.position.x, widthPx)
                                currentOnSeekStartOrUpdate(lastFraction)
                                change.consume()
                            } else if ((abs(dy) > touchSlop) && (abs(dy) > abs(dx))) {
                                isVerticalCancelled = true
                            }
                        } else if (isHorizontalDragging) {
                            lastFraction = xToFraction(change.position.x, widthPx)
                            currentOnSeekStartOrUpdate(lastFraction)
                            change.consume()
                        }
                    }
                }
            }
            .drawWithCache {
                val centerY = size.height / 2f
                val strokePx = 4.dp.toPx()
                val halfStroke = strokePx / 2f
                val thumbWidthPx = 4.dp.toPx()
                val halfThumbWidth = thumbWidthPx / 2f
                val thumbHeightPx = minOf(thumbHeight.toPx(), size.height).coerceAtLeast(strokePx)
                val thumbCorner = CornerRadius(halfThumbWidth, halfThumbWidth)
                val thumbGapPx = 7.dp.toPx()
                val trackEnd = (size.width - halfStroke).coerceAtLeast(halfStroke)
                val trackSpan = trackEnd - halfStroke
                val maxWaveAmpPx = 3.2.dp.toPx()
                val wavelengthPx = 28.dp.toPx()
                val twoPiOverWave = (2f * PI.toFloat()) / wavelengthPx
                val stepPx = 2.dp.toPx().coerceAtLeast(2f)
                val maxTaperPx = 10.dp.toPx()

                onDrawBehind {
                    val activeFraction = displayProgressProvider().coerceIn(0f, 1f)
                    val thumbX = halfStroke + (trackSpan * activeFraction)
                    val activeEnd = (thumbX - thumbGapPx).coerceAtLeast(halfStroke)
                    val inactiveStart = (thumbX + thumbGapPx).coerceAtMost(trackEnd)

                    if ((trackEnd - inactiveStart) > 1f) {
                        drawLine(
                            color = inactiveColor,
                            start = Offset(inactiveStart, centerY),
                            end = Offset(trackEnd, centerY),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                    }

                    val activeLen = activeEnd - halfStroke
                    if (activeLen > 1f) {
                        val maxAmpPx = maxWaveAmpPx * waveAmplitudeProvider()
                        if (maxAmpPx <= 0.15f) {
                            drawLine(
                                color = activeColor,
                                start = Offset(halfStroke, centerY),
                                end = Offset(activeEnd, centerY),
                                strokeWidth = strokePx,
                                cap = StrokeCap.Round,
                            )
                        } else {
                            val phase = wavePhaseProvider()
                            val taperPx = maxTaperPx.coerceAtMost(activeLen * 0.35f)
                            val invTaper = if (taperPx > 0.5f) 1f / taperPx else 0f

                            wavePath.rewind()
                            var x = halfStroke
                            var first = true
                            while (true) {
                                val clampedX = if (x > activeEnd) activeEnd else x
                                val distStart = clampedX - halfStroke
                                val distEnd = activeEnd - clampedX
                                val edgeFade = if (invTaper > 0f) {
                                    minOf(distStart * invTaper, distEnd * invTaper, 1f).coerceIn(0f, 1f)
                                } else {
                                    1f
                                }
                                val angle = ((clampedX - halfStroke) * twoPiOverWave) - phase
                                val y = centerY + (sin(angle) * maxAmpPx * edgeFade)
                                if (first) {
                                    wavePath.moveTo(clampedX, y)
                                    first = false
                                } else {
                                    wavePath.lineTo(clampedX, y)
                                }
                                if (clampedX >= activeEnd) break
                                x += stepPx
                            }
                            drawPath(
                                path = wavePath,
                                color = activeColor,
                                style = wavyStroke,
                            )
                        }
                    }

                    drawRoundRect(
                        color = activeColor,
                        topLeft = Offset(thumbX - halfThumbWidth, centerY - (thumbHeightPx / 2f)),
                        size = Size(thumbWidthPx, thumbHeightPx),
                        cornerRadius = thumbCorner,
                    )
                }
            },
    ) { _, constraints ->
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val height = if (constraints.hasFixedHeight) {
            constraints.maxHeight
        } else {
            constraints.constrainHeight(minContainerHeight.roundToPx())
        }
        layout(width, height) {}
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StandardSeekbarSlider(
    displayProgressProvider: () -> Float,
    palette: NowPlayingPalette,
    thumbHeight: Dp,
    onSeekStartOrUpdate: (Float) -> Unit,
    onSeekCommit: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayProgress = displayProgressProvider()
    val latestSeekProgressRef = remember { floatArrayOf(displayProgress) }
    SideEffect {
        latestSeekProgressRef[0] = displayProgress
    }
    val sliderColors = SliderDefaults.colors(
        thumbColor = palette.seekbarActiveColor,
        activeTrackColor = palette.seekbarActiveColor,
        inactiveTrackColor = palette.inactiveTrackColor,
    )

    Slider(
        value = displayProgress,
        onValueChange = { rawValue ->
            val clampedValue = if (rawValue.isFinite()) rawValue.coerceIn(0f, 1f) else 0f
            latestSeekProgressRef[0] = clampedValue
            onSeekStartOrUpdate(clampedValue)
        },
        onValueChangeFinished = {
            val liveSeek = latestSeekProgressRef[0]
            onSeekCommit(if (liveSeek.isFinite()) liveSeek.coerceIn(0f, 1f) else 0f)
        },
        modifier = modifier.layout { measurable, constraints ->
            val overExtension = 6.dp.roundToPx()
            val safeMaxWidth = if (constraints.hasBoundedWidth) {
                (constraints.maxWidth + (overExtension * 2)).coerceAtLeast(0)
            } else {
                Constraints.Infinity
            }
            val safeMinWidth = (constraints.minWidth + (overExtension * 2)).coerceAtMost(safeMaxWidth)
            val placeable = measurable.measure(
                constraints.copy(
                    maxWidth = safeMaxWidth,
                    minWidth = safeMinWidth,
                ),
            )
            val layoutWidth = if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                (placeable.width - (overExtension * 2)).coerceAtLeast(0)
            }
            layout(layoutWidth, placeable.height) {
                placeable.placeRelative(-overExtension, 0)
            }
        },
        thumb = {
            Box(
                modifier = Modifier
                    .size(width = 4.dp, height = thumbHeight)
                    .background(palette.seekbarActiveColor, SEEKBAR_THUMB_SHAPE),
            )
        },
        track = { sliderState ->
            SliderDefaults.Track(
                sliderState = sliderState,
                drawStopIndicator = null,
                colors = sliderColors,
            )
        },
        colors = sliderColors,
    )
}
