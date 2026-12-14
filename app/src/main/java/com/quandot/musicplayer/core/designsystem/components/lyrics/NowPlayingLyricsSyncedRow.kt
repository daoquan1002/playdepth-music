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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricsDisplayMode
import com.quandot.musicplayer.core.designsystem.theme.M3Motion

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
    smoothPositionMsState: State<Long>,
    effectiveAnticipationMs: Long,
    displayMode: LyricsDisplayMode = LyricsDisplayMode.FULL,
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
            val (highlightIndex, anchorIndex, activeIndices) = activeStateHolder.value
            val current = index in activeIndices
            val past = !current && when {
                highlightIndex >= 0 -> index < highlightIndex
                anchorIndex >= 0 -> index <= anchorIndex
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

    val showTr = (displayMode == LyricsDisplayMode.WITH_TRANSLITERATION) || (displayMode == LyricsDisplayMode.FULL)
    val showTl = (displayMode == LyricsDisplayMode.WITH_TRANSLATION) || (displayMode == LyricsDisplayMode.FULL)
    val trText = if (showTr) line.transliteration?.takeIf { it.isNotBlank() } else null
    val tlText = if (showTl) line.translation?.takeIf { it.isNotBlank() } else null
    val topSecondaryText = trText ?: tlText
    val topSecondaryStyle = if (trText != null) romanizationStyle else translationStyle
    val bottomTranslationText = if (trText != null) tlText else null
    val secondaryColor = primaryContentColor.copy(alpha = 0.65f)

    val wordSweepAlpha = if (line.isBackgroundVocal) 0.84f else 1.0f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = bgIndentStart, end = bgIndentEnd)
            .clip(LYRIC_ROW_SHAPE_COMPACT)
            .graphicsLayer {
                // Keep outer Column at alpha=1f during active word-sync sweep so background vocals
                // do not allocate an extra Offscreen saveLayer FBO around WordSyncedLyricText.
                compositingStrategy = if (useWordSyncSweep) {
                    CompositingStrategy.Auto
                } else {
                    CompositingStrategy.ModulateAlpha
                }
                alpha = if (useWordSyncSweep) 1.0f else animatedAlphaState.value
            }
            .clickable(interactionSource = null, indication = null, onClick = rowClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = rowAlignment,
    ) {
        if (topSecondaryText != null) {
            Text(
                text = topSecondaryText,
                style = topSecondaryStyle,
                textAlign = textAlign,
                color = secondaryColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 2.dp),
            )
        }

        if (useWordSyncSweep) {
            WordSyncedLyricText(
                line = line,
                smoothPositionMsState = smoothPositionMsState,
                effectiveAnticipationMs = effectiveAnticipationMs,
                style = mainStyle,
                textAlign = textAlign,
                primaryContentColor = primaryContentColor,
                contentAlpha = wordSweepAlpha,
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

        if (bottomTranslationText != null) {
            Text(
                text = bottomTranslationText,
                style = translationStyle,
                textAlign = textAlign,
                color = secondaryColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            )
        }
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
    smoothPositionMsState: State<Long>,
    effectiveAnticipationMs: Long,
    style: TextStyle,
    textAlign: TextAlign,
    primaryContentColor: Color,
    contentAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val (displayText, wordRanges) = remember(line.words) {
        val sb = StringBuilder()
        val ranges = ArrayList<WordCharRange>(line.words.size)
        for (w in line.words) {
            val wordText = if (sb.isEmpty()) w.text.trimStart() else w.text
            if (wordText.isEmpty()) continue
            val start = sb.length
            sb.append(wordText)
            ranges.add(WordCharRange(w, start, sb.length))
        }
        val trimmed = sb.toString().trimEnd()
        val clampedRanges = ArrayList<WordCharRange>(ranges.size)
        for (r in ranges) {
            if (r.startChar < trimmed.length) {
                val clampedEnd = minOf(r.endChar, trimmed.length)
                clampedRanges.add(if (clampedEnd == r.endChar) r else r.copy(endChar = clampedEnd))
            }
        }
        trimmed to clampedRanges
    }

    val layoutCache = remember(displayText, wordRanges) { WordLayoutCacheHolder() }
    val activeInk = remember(primaryContentColor, contentAlpha) {
        if (contentAlpha >= 0.999f) {
            primaryContentColor
        } else {
            primaryContentColor.copy(alpha = primaryContentColor.alpha * contentAlpha)
        }
    }
    val dimColor = remember(activeInk) { activeInk.copy(alpha = activeInk.alpha * 0.44f) }

    Text(
        text = displayText,
        style = style,
        textAlign = textAlign,
        color = activeInk,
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
                    colors = listOf(activeInk, dimColor),
                    startX = -halfFeather,
                    endX = halfFeather,
                )
                val rtlBrush = Brush.horizontalGradient(
                    colors = listOf(dimColor, activeInk),
                    startX = -halfFeather,
                    endX = halfFeather,
                )
                onDrawWithContent {
                    drawContent()
                    val visualLines = layoutCache.visualLines
                    if (visualLines.isEmpty()) return@onDrawWithContent
                    val effectivePosMs = smoothPositionMsState.value + effectiveAnticipationMs
                    val hasOverlappingTimings = layoutCache.hasOverlappingTimings

                    if (hasOverlappingTimings) {
                        for (vLine in visualLines) {
                            val topY = vLine.topY
                            val bottomY = if (vLine.isLastLine) size.height else vLine.bottomY
                            val bandHeight = bottomY - topY
                            if (bandHeight <= 0f) continue

                            val segments = vLine.segments
                            if (segments.isEmpty()) {
                                val color = if (effectivePosMs >= line.endMs) activeInk else dimColor
                                drawRect(
                                    color = color,
                                    topLeft = Offset(0f, topY),
                                    size = Size(size.width, bandHeight),
                                    blendMode = BlendMode.SrcIn,
                                )
                                continue
                            }

                            val bandSize = Size(size.width, bandHeight)
                            val brush = if (vLine.isRtl) rtlBrush else ltrBrush
                            for (seg in segments) {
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
                                            blendMode = BlendMode.SrcIn,
                                        )
                                    }
                                    wordProgress >= 1f -> {
                                        drawRect(
                                            color = activeInk,
                                            topLeft = Offset(segLeft, topY),
                                            size = Size(segWidth, bandHeight),
                                            blendMode = BlendMode.SrcIn,
                                        )
                                    }
                                    else -> {
                                        val frontierX = seg.xStart + ((seg.xEnd - seg.xStart) * wordProgress)
                                        clipRect(left = segLeft, top = topY, right = segRight, bottom = bottomY) {
                                            translate(left = frontierX) {
                                                drawRect(
                                                    brush = brush,
                                                    topLeft = Offset(-frontierX, topY),
                                                    size = bandSize,
                                                    blendMode = BlendMode.SrcIn,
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
                    for (vLine in visualLines) {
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
                            for (seg in segments) {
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
                                    frontierX = seg.xStart + ((seg.xEnd - seg.xStart) * wordProgress)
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
                                val color = if (hasAnyWordOnLine || (effectivePosMs >= line.endMs)) {
                                    activeInk
                                } else {
                                    dimColor
                                }
                                drawRect(
                                    color = color,
                                    topLeft = bandTopLeft,
                                    size = bandSize,
                                    blendMode = BlendMode.SrcIn,
                                )
                            }
                            !anyStartedOnLine -> {
                                drawRect(
                                    color = dimColor,
                                    topLeft = bandTopLeft,
                                    size = bandSize,
                                    blendMode = BlendMode.SrcIn,
                                )
                            }
                            else -> {
                                val brush = if (vLine.isRtl) rtlBrush else ltrBrush
                                translate(left = frontierX) {
                                    drawRect(
                                        brush = brush,
                                        topLeft = Offset(-frontierX, topY),
                                        size = bandSize,
                                        blendMode = BlendMode.SrcIn,
                                    )
                                }
                            }
                        }
                    }
                }
            },
    )
}
