/** HorizontalEqFader — Reusable Material 3 horizontal fader matching [GraphicEqPage]'s vertical deck. */
package com.quandot.musicplayer.feature.dsp.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.feature.dsp.ui.NUDGE_BUTTON_SHAPE
import com.quandot.musicplayer.feature.dsp.ui.READOUT_CHIP_SHAPE
import com.quandot.musicplayer.feature.dsp.ui.THUMB_HIT_SLOP_DP

// ═══ Constants ═══
private val FADER_TRACK_HEIGHT = 44.dp
private val FADER_PAD_HORIZONTAL = 14.dp
private val FADER_THUMB_WIDTH = 16.dp
private val FADER_THUMB_HEIGHT = 30.dp
private val NUDGE_BUTTON_WIDTH = 34.dp
private val NUDGE_BUTTON_HEIGHT = 34.dp
private const val DEFAULT_EPSILON_FRAC = 0.008f
private val HORIZONTAL_FADER_DASH_EFFECT = PathEffect.dashPathEffect(floatArrayOf(2.5f, 9f), 0f)

// ═══ Public Composable ═══
@Composable
internal fun HorizontalEqFader(
    label: String,
    valueText: String,
    value: Float,
    defaultValue: Float,
    isActive: Boolean,
    valueToFraction: (Float) -> Float,
    fractionToValue: (Float) -> Float,
    onValueChange: (Float) -> Unit,
    onStepMinus: () -> Unit,
    onStepPlus: () -> Unit,
    onValueClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    val latestValue by rememberUpdatedState(value)
    val latestDefault by rememberUpdatedState(defaultValue)
    val latestIsActive by rememberUpdatedState(isActive)
    val latestToFrac by rememberUpdatedState(valueToFraction)
    val latestFromFrac by rememberUpdatedState(fractionToValue)
    val latestOnChange by rememberUpdatedState(onValueChange)

    var lastTapMs by remember { mutableLongStateOf(0L) }
    var lastTapX by remember { mutableFloatStateOf(0f) }

    val currentFraction = latestToFrac(value).coerceIn(0f, 1f)
    val defaultFraction = latestToFrac(defaultValue).coerceIn(0f, 1f)
    val isModified = abs(currentFraction - defaultFraction) >= DEFAULT_EPSILON_FRAC

    val activeTrackColor = when {
        !isActive -> colorScheme.outline.copy(alpha = 0.55f)
        else -> colorScheme.primary.copy(alpha = 0.85f)
    }
    val thumbColor = when {
        !isActive -> colorScheme.surfaceContainerHighest
        isModified -> colorScheme.primary
        else -> colorScheme.outline
    }
    val thumbGlyphColor = if (isActive && isModified) {
        colorScheme.onPrimary
    } else {
        colorScheme.surface
    }
    val dotTrackColor = colorScheme.outlineVariant.copy(alpha = 0.72f)
    val defaultTickColor = colorScheme.onSurfaceVariant.copy(alpha = 0.50f)
    val thumbHitSlopPx = with(density) { THUMB_HIT_SLOP_DP.dp.toPx() }
    val padXPx = with(density) { FADER_PAD_HORIZONTAL.toPx() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = label
                stateDescription = valueText
            },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (isModified && isActive) FontWeight.Bold else FontWeight.SemiBold,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (isModified && isActive) FontWeight.Bold else FontWeight.Medium,
                ),
                color = if (isModified && isActive) colorScheme.primary else colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .clip(READOUT_CHIP_SHAPE)
                    .noRippleClickable(enabled = isActive, onClick = onValueClick)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            NudgeButton(
                symbol = "−",
                enabled = isActive,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onStepMinus()
                },
            )

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(FADER_TRACK_HEIGHT)
                    .pointerInput(thumbHitSlopPx, padXPx) {
                        awaitEachGesture {
                            if (!latestIsActive) return@awaitEachGesture
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val usableW = (size.width.toFloat() - (padXPx * 2f)).coerceAtLeast(1f)

                            fun xToFrac(x: Float): Float =
                                ((x - padXPx) / usableW).coerceIn(0f, 1f)

                            fun fracToX(frac: Float): Float =
                                padXPx + (frac.coerceIn(0f, 1f) * usableW)

                            fun emitWithDetent(prevFrac: Float, nextFrac: Float) {
                                val defFrac = latestToFrac(latestDefault)
                                val crossedDefault = (prevFrac < defFrac && nextFrac >= defFrac) ||
                                    (prevFrac > defFrac && nextFrac <= defFrac)
                                if (crossedDefault) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                latestOnChange(latestFromFrac(nextFrac))
                            }

                            var lastEmittedFrac = latestToFrac(latestValue)
                            val dragStart = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                                change.consume()
                                val nextFrac = xToFrac(change.position.x)
                                emitWithDetent(lastEmittedFrac, nextFrac)
                                lastEmittedFrac = nextFrac
                            }

                            if (dragStart != null) {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == dragStart.id } ?: break
                                    if (!change.pressed) break
                                    change.consume()
                                    val nextFrac = xToFrac(change.position.x)
                                    emitWithDetent(lastEmittedFrac, nextFrac)
                                    lastEmittedFrac = nextFrac
                                }
                                return@awaitEachGesture
                            }

                            val upEvent = currentEvent.changes.firstOrNull { it.id == down.id }
                            if ((upEvent == null) || upEvent.isConsumed || upEvent.pressed) {
                                return@awaitEachGesture
                            }
                            val movedY = abs(upEvent.position.y - down.position.y)
                            val movedX = abs(upEvent.position.x - down.position.x)
                            if (movedY > viewConfiguration.touchSlop || movedX > viewConfiguration.touchSlop) {
                                return@awaitEachGesture
                            }

                            val now = System.currentTimeMillis()
                            val thumbX = fracToX(latestToFrac(latestValue))
                            val nearThumb = abs(down.position.x - thumbX) <= thumbHitSlopPx
                            val isDoubleTap = (now - lastTapMs) <= viewConfiguration.doubleTapTimeoutMillis &&
                                (abs(down.position.x - lastTapX) <= thumbHitSlopPx)
                            if (isDoubleTap && nearThumb) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                latestOnChange(latestDefault)
                                lastTapMs = 0L
                            } else {
                                lastTapMs = now
                                lastTapX = down.position.x
                                if (!nearThumb) {
                                    val nextFrac = xToFrac(upEvent.position.x)
                                    emitWithDetent(lastEmittedFrac, nextFrac)
                                }
                            }
                        }
                    },
            ) {
                val trackW = (size.width - (padXPx * 2f)).coerceAtLeast(1f)
                val cy = size.height * 0.5f
                val defaultX = padXPx + (defaultFraction * trackW)
                val thumbX = padXPx + (currentFraction * trackW)

                drawLine(
                    color = defaultTickColor,
                    start = Offset(defaultX, 8.dp.toPx()),
                    end = Offset(defaultX, size.height - 8.dp.toPx()),
                    strokeWidth = 1.dp.toPx(),
                )

                drawLine(
                    color = dotTrackColor,
                    start = Offset(padXPx, cy),
                    end = Offset(padXPx + trackW, cy),
                    strokeWidth = 1.8.dp.toPx(),
                    pathEffect = HORIZONTAL_FADER_DASH_EFFECT,
                    cap = StrokeCap.Round,
                )

                if (currentFraction > 0.002f) {
                    drawLine(
                        color = activeTrackColor,
                        start = Offset(padXPx, cy),
                        end = Offset(thumbX, cy),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                val thumbW = FADER_THUMB_WIDTH.toPx()
                val thumbH = FADER_THUMB_HEIGHT.toPx().coerceAtMost(size.height - 6.dp.toPx())
                drawRoundRect(
                    color = thumbColor,
                    topLeft = Offset(thumbX - (thumbW * 0.5f), cy - (thumbH * 0.5f)),
                    size = Size(thumbW, thumbH),
                    cornerRadius = CornerRadius(thumbW * 0.5f, thumbW * 0.5f),
                )

                val notchHalfH = 4.dp.toPx()
                drawLine(
                    color = thumbGlyphColor,
                    start = Offset(thumbX, cy - notchHalfH),
                    end = Offset(thumbX, cy + notchHalfH),
                    strokeWidth = 1.8.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            NudgeButton(
                symbol = "+",
                enabled = isActive,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onStepPlus()
                },
            )
        }
    }
}

// ═══ Sub-components ═══
@Composable
private fun NudgeButton(
    symbol: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(width = NUDGE_BUTTON_WIDTH, height = NUDGE_BUTTON_HEIGHT)
            .clip(NUDGE_BUTTON_SHAPE)
            .noRippleClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = symbol,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = if (enabled) colorScheme.primary else colorScheme.onSurfaceVariant,
        )
    }
}
