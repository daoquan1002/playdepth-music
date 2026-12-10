/**
 * NowPlayingLyricsSyncedRow — Synced lyric row, duet/background vocal layout, and
 * draw-phase word-by-word karaoke fill renderer.
 *
 * @remarks
 * Extracted from [NowPlayingLyricsPanel] while preserving exact `startMs..endMs` timing,
 * `isBackgroundVocal` (`x-bg`) styling, `v1`/`v2` agent alignment, and `withFrameMillis` vsync
 * interpolation.
 */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricWord
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion

private const val INTERPOLATION_CAP_MS = 120L
private val LYRIC_ROW_SHAPE_COMPACT = RoundedCornerShape(12.dp)

@Composable
internal fun SyncedLyricRow(
    index: Int,
    line: LyricLine,
    activeStateHolder: State<ActiveLyricState>,
    isManualBrowsing: Boolean,
    animationsEnabled: Boolean,
    mainStyle: TextStyle,
    romanizationStyle: TextStyle,
    translationStyle: TextStyle,
    alignmentMode: String,
    primaryContentColor: Color,
    currentPositionMsFlow: StateFlow<Long>,
    isActivePanel: Boolean,
    isPlaying: Boolean,
    effectiveAnticipationMs: Long,
    onLineClick: (LyricLine) -> Unit,
) {
    val isCentered = alignmentMode == "center"
    val isSecondaryAgent = !isCentered && !line.agent.isNullOrBlank() && !line.agent.equals("v1", ignoreCase = true)
    val rowAlignment = when {
        isCentered -> Alignment.CenterHorizontally
        isSecondaryAgent -> Alignment.End
        else -> Alignment.Start
    }
    val textAlign = when {
        isCentered -> TextAlign.Center
        isSecondaryAgent -> TextAlign.End
        else -> TextAlign.Start
    }

    val bgIndentStart = if (line.isBackgroundVocal && !isCentered && !isSecondaryAgent) 14.dp else if (isSecondaryAgent) 28.dp else 0.dp
    val bgIndentEnd = if (line.isBackgroundVocal && !isCentered && isSecondaryAgent) 14.dp else 0.dp

    val rowClick = remember(onLineClick, line) { { onLineClick(line) } }

    // Isolate activeStateHolder reads per visible row so only transitioning lines recompose
    val rowStatus by remember(index, activeStateHolder) {
        derivedStateOf {
            val st = activeStateHolder.value
            val current = index in st.activeIndices
            val past = !current && when {
                st.highlightIndex >= 0 -> index < st.highlightIndex
                st.anchorIndex >= 0 -> index <= st.anchorIndex
                else -> false
            }
            (if (current) 1 else 0) or (if (past) 2 else 0)
        }
    }
    val isCurrent = (rowStatus and 1) != 0
    val isPast = (rowStatus and 2) != 0
    val useWordSyncSweep = isCurrent && line.words.isNotEmpty()

    val targetAlpha = when {
        isCurrent -> if (line.isBackgroundVocal) 0.84f else 1.0f
        isManualBrowsing -> if (line.isBackgroundVocal) 0.58f else 0.72f
        isPast -> if (line.isBackgroundVocal) 0.28f else 0.36f
        else -> if (line.isBackgroundVocal) 0.34f else 0.44f
    }
    val animatedAlphaState = animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = M3Motion.effectTween(
            durationMillis = 180,
            easing = M3Motion.Standard,
            enabled = animationsEnabled,
        ),
        label = "LyricRowAlpha",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = bgIndentStart, end = bgIndentEnd)
            .clip(LYRIC_ROW_SHAPE_COMPACT)
            .graphicsLayer {
                // Use Auto when child renders an Offscreen DstIn/SrcIn layer so alpha compositing never bleeds
                compositingStrategy = if (useWordSyncSweep) {
                    CompositingStrategy.Auto
                } else {
                    CompositingStrategy.ModulateAlpha
                }
                alpha = animatedAlphaState.value
            }
            .clickable(interactionSource = null, indication = null, onClick = rowClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = rowAlignment,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (useWordSyncSweep) {
            WordSyncedLyricText(
                line = line,
                currentPositionMsFlow = currentPositionMsFlow,
                isActivePanel = isActivePanel,
                isPlaying = isPlaying,
                effectiveAnticipationMs = effectiveAnticipationMs,
                style = mainStyle,
                textAlign = textAlign,
                primaryContentColor = primaryContentColor,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = line.text,
                style = mainStyle,
                textAlign = textAlign,
                color = primaryContentColor,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        LyricSubLines(
            line = line,
            isCurrent = isCurrent,
            romanizationStyle = romanizationStyle,
            translationStyle = translationStyle,
            textAlign = textAlign,
            baseColor = primaryContentColor,
        )
    }
}

@Composable
private fun LyricSubLines(
    line: LyricLine,
    isCurrent: Boolean,
    romanizationStyle: TextStyle,
    translationStyle: TextStyle,
    textAlign: TextAlign,
    baseColor: Color,
) {
    if (!line.romanization.isNullOrBlank()) {
        Text(
            text = line.romanization,
            style = romanizationStyle,
            textAlign = textAlign,
            color = baseColor.copy(alpha = if (isCurrent) 0.72f else 0.62f),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (!line.translation.isNullOrBlank()) {
        Text(
            text = line.translation,
            style = translationStyle,
            textAlign = textAlign,
            color = baseColor.copy(alpha = if (isCurrent) 0.78f else 0.68f),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}



/**
 * Renders per-word progressive horizontal gradient sweep inside `drawWithCache` so word
 * animation stays confined to the GPU Draw phase with zero Text recompositions and zero
 * per-frame heap/shader allocations at 60-120fps.
 */
@Composable
private fun WordSyncedLyricText(
    line: LyricLine,
    currentPositionMsFlow: StateFlow<Long>,
    isActivePanel: Boolean,
    isPlaying: Boolean,
    effectiveAnticipationMs: Long,
    style: TextStyle,
    textAlign: TextAlign,
    primaryContentColor: Color,
    modifier: Modifier = Modifier
) {
    val (displayText, wordRanges) = remember(line.words) {
        val sb = StringBuilder()
        val ranges = ArrayList<WordCharRange>(line.words.size)
        for (i in 0 until line.words.size) {
            val w = line.words[i]
            val wordText = if (sb.isEmpty()) w.text.trimStart() else w.text
            if (wordText.isEmpty()) continue
            val start = sb.length
            sb.append(wordText)
            ranges.add(WordCharRange(w, start, sb.length))
        }
        val trimmed = sb.toString().trimEnd()
        val clampedRanges = ArrayList<WordCharRange>(ranges.size)
        for (i in 0 until ranges.size) {
            val r = ranges[i]
            if (r.startChar < trimmed.length) {
                val clampedEnd = minOf(r.endChar, trimmed.length)
                clampedRanges.add(if (clampedEnd == r.endChar) r else r.copy(endChar = clampedEnd))
            }
        }
        trimmed to clampedRanges
    }

    val isUiForeground = LocalIsUiForeground.current.value
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val (firstWordStartMs, lastWordEndMs) = remember(line.words, line.startMs, line.endMs) {
        if (line.words.isEmpty()) {
            line.startMs to line.endMs
        } else {
            var minStart = Long.MAX_VALUE
            var maxEnd = Long.MIN_VALUE
            for (i in 0 until line.words.size) {
                val w = line.words[i]
                if (w.startMs < minStart) minStart = w.startMs
                if (w.endMs > maxEnd) maxEnd = w.endMs
            }
            minStart to maxEnd
        }
    }
    val livePosMsState = remember(line) { mutableLongStateOf(currentPositionMsFlow.value) }
    val anchorPosRef = remember(line) { longArrayOf(currentPositionMsFlow.value, SystemClock.uptimeMillis()) }

    // Combine flow collection + vsync interpolation into a single LaunchedEffect;
    // freeze only during panel hide, backgrounding, pause, or reduced motion.
    LaunchedEffect(
        currentPositionMsFlow,
        isActivePanel,
        isPlaying,
        isUiForeground,
        animationsEnabled,
        line
    ) {
        if (!isActivePanel || !isUiForeground) {
            livePosMsState.longValue = currentPositionMsFlow.value
            return@LaunchedEffect
        }
        launch {
            currentPositionMsFlow.collect { pos ->
                anchorPosRef[0] = pos
                anchorPosRef[1] = SystemClock.uptimeMillis()
                livePosMsState.longValue = pos
            }
        }
        if (isPlaying && animationsEnabled) {
            launch {
                val windowStart = firstWordStartMs - INTERPOLATION_CAP_MS
                val windowEnd = maxOf(lastWordEndMs, line.endMs) + INTERPOLATION_CAP_MS
                while (true) {
                    withFrameMillis {
                        val elapsed = (SystemClock.uptimeMillis() - anchorPosRef[1]).coerceIn(0L, INTERPOLATION_CAP_MS)
                        val nextPos = anchorPosRef[0] + elapsed
                        val effectiveNext = nextPos + effectiveAnticipationMs
                        if (nextPos != livePosMsState.longValue && effectiveNext in windowStart..windowEnd) {
                            livePosMsState.longValue = nextPos
                        }
                    }
                }
            }
        }
    }

    val layoutCache = remember(displayText, wordRanges) { WordLayoutCacheHolder() }
    val dimColor = remember(primaryContentColor) { primaryContentColor.copy(alpha = 0.44f) }

    Text(
        text = displayText,
        style = style,
        textAlign = textAlign,
        color = primaryContentColor,
        onTextLayout = { layout ->
            if (layoutCache.sourceLayout !== layout) {
                layoutCache.sourceLayout = layout
                layoutCache.visualLines = buildWordVisualLines(layout, wordRanges)
                layoutCache.hasOverlappingTimings = hasOverlappingWordTimings(wordRanges)
            }
        },
        modifier = modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithCache {
                // Cache horizontal gradient shaders once; per-frame sweep translates the canvas by frontierX
                val halfFeather = 5.dp.toPx()
                val ltrBrush = Brush.horizontalGradient(
                    colors = listOf(primaryContentColor, dimColor),
                    startX = -halfFeather,
                    endX = halfFeather
                )
                val rtlBrush = Brush.horizontalGradient(
                    colors = listOf(dimColor, primaryContentColor),
                    startX = -halfFeather,
                    endX = halfFeather
                )
                onDrawWithContent {
                    drawContent()
                    val visualLines = layoutCache.visualLines
                    if (visualLines.isEmpty()) return@onDrawWithContent
                    val effectivePosMs = livePosMsState.longValue + effectiveAnticipationMs
                    val hasOverlappingTimings = layoutCache.hasOverlappingTimings

                    if (hasOverlappingTimings) {
                        for (lineIdx in 0 until visualLines.size) {
                            val vLine = visualLines[lineIdx]
                            val topY = vLine.topY
                            val bottomY = if (vLine.isLastLine) size.height else vLine.bottomY
                            val bandHeight = bottomY - topY
                            if (bandHeight <= 0f) continue

                            val segments = vLine.segments
                            if (segments.isEmpty()) {
                                val color = if (effectivePosMs >= line.endMs) primaryContentColor else dimColor
                                drawRect(
                                    color = color,
                                    topLeft = Offset(0f, topY),
                                    size = Size(size.width, bandHeight),
                                    blendMode = BlendMode.SrcIn
                                )
                                continue
                            }

                            val bandSize = Size(size.width, bandHeight)
                            val brush = if (vLine.isRtl) rtlBrush else ltrBrush
                            for (sIdx in 0 until segments.size) {
                                val seg = segments[sIdx]
                                val segLeft = minOf(seg.xStart, seg.xEnd)
                                val segRight = maxOf(seg.xStart, seg.xEnd)
                                val segWidth = segRight - segLeft
                                if (segWidth <= 0f) continue

                                val rawWordProgress = ((effectivePosMs - seg.startMs).toFloat() * seg.invDuration).coerceIn(0f, 1f)
                                val wordProgress = if (seg.isPartial) {
                                    ((rawWordProgress - seg.segFracStart) * seg.invSegFracSpan).coerceIn(0f, 1f)
                                } else {
                                    rawWordProgress
                                }

                                when {
                                    wordProgress <= 0f -> {
                                        drawRect(
                                            color = dimColor,
                                            topLeft = Offset(segLeft, topY),
                                            size = Size(segWidth, bandHeight),
                                            blendMode = BlendMode.SrcIn
                                        )
                                    }
                                    wordProgress >= 1f -> {
                                        drawRect(
                                            color = primaryContentColor,
                                            topLeft = Offset(segLeft, topY),
                                            size = Size(segWidth, bandHeight),
                                            blendMode = BlendMode.SrcIn
                                        )
                                    }
                                    else -> {
                                        val frontierX = seg.xStart + (seg.xEnd - seg.xStart) * wordProgress
                                        clipRect(left = segLeft, top = topY, right = segRight, bottom = bottomY) {
                                            translate(left = frontierX) {
                                                drawRect(
                                                    brush = brush,
                                                    topLeft = Offset(-frontierX, topY),
                                                    size = bandSize,
                                                    blendMode = BlendMode.SrcIn
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        return@onDrawWithContent
                    }

                    var prevLineCompleted = true
                    for (lineIdx in 0 until visualLines.size) {
                        val vLine = visualLines[lineIdx]
                        val topY = vLine.topY
                        val bottomY = if (vLine.isLastLine) size.height else vLine.bottomY
                        val bandHeight = bottomY - topY
                        if (bandHeight <= 0f) continue

                        val segments = vLine.segments
                        var hasAnyWordOnLine = segments.isNotEmpty()
                        var anyStartedOnLine = false
                        var allCompletedOnLine = true
                        var frontierX = vLine.defaultFrontierX

                        if (!prevLineCompleted) {
                            hasAnyWordOnLine = true
                            anyStartedOnLine = false
                            allCompletedOnLine = false
                        } else if (hasAnyWordOnLine) {
                            for (sIdx in 0 until segments.size) {
                                val seg = segments[sIdx]
                                val rawWordProgress = ((effectivePosMs - seg.startMs).toFloat() * seg.invDuration).coerceIn(0f, 1f)
                                val wordProgress = if (seg.isPartial) {
                                    ((rawWordProgress - seg.segFracStart) * seg.invSegFracSpan).coerceIn(0f, 1f)
                                } else {
                                    rawWordProgress
                                }

                                if (wordProgress <= 0f) {
                                    allCompletedOnLine = false
                                    if (!anyStartedOnLine) {
                                        frontierX = seg.xStart
                                    }
                                    break
                                } else if (wordProgress < 1f) {
                                    anyStartedOnLine = true
                                    allCompletedOnLine = false
                                    frontierX = seg.xStart + (seg.xEnd - seg.xStart) * wordProgress
                                    break
                                } else {
                                    anyStartedOnLine = true
                                    frontierX = seg.xEnd
                                }
                            }
                        }
                        prevLineCompleted = prevLineCompleted && (!hasAnyWordOnLine || allCompletedOnLine)

                        val bandTopLeft = Offset(0f, topY)
                        val bandSize = Size(size.width, bandHeight)

                        when {
                            !hasAnyWordOnLine || allCompletedOnLine -> {
                                val color = if (allCompletedOnLine || effectivePosMs >= line.endMs) {
                                    primaryContentColor
                                } else {
                                    dimColor
                                }
                                drawRect(
                                    color = color,
                                    topLeft = bandTopLeft,
                                    size = bandSize,
                                    blendMode = BlendMode.SrcIn
                                )
                            }
                            !anyStartedOnLine -> {
                                drawRect(
                                    color = dimColor,
                                    topLeft = bandTopLeft,
                                    size = bandSize,
                                    blendMode = BlendMode.SrcIn
                                )
                            }
                            else -> {
                                val brush = if (vLine.isRtl) rtlBrush else ltrBrush
                                translate(left = frontierX) {
                                    drawRect(
                                        brush = brush,
                                        topLeft = Offset(-frontierX, topY),
                                        size = bandSize,
                                        blendMode = BlendMode.SrcIn
                                    )
                                }
                            }
                        }
                    }
                }
            }
    )
}
