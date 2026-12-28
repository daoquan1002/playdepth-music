/**
 * NowPlayingLyricsSyncedRow — Synced lyric row, duet/background vocal layout, and
 * draw-phase word-by-word karaoke fill renderer.
 */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Shader
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.abs

import com.quandot.musicplayer.core.database.lyrics.LyricsScriptDetector
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricsDisplayMode
import com.quandot.musicplayer.core.designsystem.theme.M3Motion

private const val WORD_SWEEP_DIM_ALPHA_FACTOR = 0.44f
private const val WORD_SWEEP_FEATHER_FONT_RATIO = 0.45f
private const val WORD_SWEEP_MIN_HALF_FEATHER_DP = 8f
private const val WORD_SWEEP_MAX_HALF_FEATHER_DP = 24f
private const val WORD_SWEEP_FINISHING_DURATION_MS = 250
private const val LYRIC_ROW_ALPHA_DURATION_MS = 280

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
    interludeGap: InterludeGap? = null,
    isPlaying: Boolean = true,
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
    val hasTimedWords = line.words.isNotEmpty()
    val wasCurrentRef = remember(line) { booleanArrayOf(false) }
    var isFinishing by remember(line) { mutableStateOf(false) }
    var finishAnchorPosMs by remember(line) { mutableLongStateOf(0L) }
    val finishProgressAnim = remember(line) { Animatable(0f) }

    LaunchedEffect(isCurrent, animationsEnabled, hasTimedWords) {
        if (!hasTimedWords) {
            wasCurrentRef[0] = false
            isFinishing = false
            return@LaunchedEffect
        }
        if (isCurrent) {
            wasCurrentRef[0] = true
            isFinishing = false
            finishProgressAnim.snapTo(0f)
            return@LaunchedEffect
        }
        if (!wasCurrentRef[0] || !animationsEnabled) {
            wasCurrentRef[0] = false
            isFinishing = false
            return@LaunchedEffect
        }
        wasCurrentRef[0] = false
        val currentPosMs = Snapshot.withoutReadObservation { smoothPositionMsState.value } + effectiveAnticipationMs
        val lineStartMs = resolveEffectiveLineStartMs(line, isWordSynced = true)
        val lineEndMs = resolveEffectiveLineEndMs(line, isWordSynced = true)
        if ((currentPosMs >= lineStartMs) && (currentPosMs < lineEndMs)) {
            finishAnchorPosMs = currentPosMs
            isFinishing = true
            finishProgressAnim.snapTo(0f)
            finishProgressAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = WORD_SWEEP_FINISHING_DURATION_MS, easing = LinearEasing),
            )
            isFinishing = false
        } else {
            isFinishing = false
        }
    }

    val useWordSyncSweep = (isCurrent || isFinishing) && hasTimedWords

    val targetAlpha = when {
        isCurrent -> if (line.isBackgroundVocal) 0.84f else 1.0f
        isManualBrowsing -> if (line.isBackgroundVocal) 0.58f else 0.72f
        isPast -> if (line.isBackgroundVocal) 0.28f else 0.36f
        else -> if (line.isBackgroundVocal) 0.34f else 0.44f
    }
    val animatedAlphaState = animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = M3Motion.effectTween(
            durationMillis = LYRIC_ROW_ALPHA_DURATION_MS,
            easing = M3Motion.Standard,
            enabled = animationsEnabled,
        ),
        label = "LyricRowAlpha",
    )

    val showTr = (displayMode == LyricsDisplayMode.WITH_TRANSLITERATION) || (displayMode == LyricsDisplayMode.FULL)
    val showTl = (displayMode == LyricsDisplayMode.WITH_TRANSLATION) || (displayMode == LyricsDisplayMode.FULL)
    val trText = if (showTr) {
        LyricsScriptDetector.sanitizeTransliteration(line.text, line.transliteration)
    } else {
        null
    }
    val tlText = if (showTl) line.translation?.takeIf { it.isNotBlank() } else null
    val topSecondaryText = trText ?: tlText
    val topSecondaryStyle = if (trText != null) romanizationStyle else translationStyle
    val bottomTranslationText = if (trText != null) tlText else null
    val secondaryColor = primaryContentColor.copy(alpha = 0.65f)

    val wordSweepAlpha = if (line.isBackgroundVocal) 0.84f else 1.0f
    Column(modifier = Modifier.fillMaxWidth()) {
        if (interludeGap != null) {
            InterludeCountdownDots(
                gap = interludeGap,
                smoothPositionMsState = smoothPositionMsState,
                effectiveAnticipationMs = effectiveAnticipationMs,
                alignmentMode = alignmentMode,
                isSecondaryAgent = isSecondaryAgent,
                primaryContentColor = primaryContentColor,
                isPlaying = isPlaying,
                animationsEnabled = animationsEnabled,
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = bgIndentStart, end = bgIndentEnd)
            .graphicsLayer {
                compositingStrategy = if (isCurrent && useWordSyncSweep) {
                    CompositingStrategy.Auto
                } else {
                    CompositingStrategy.ModulateAlpha
                }
                alpha = if (isCurrent && useWordSyncSweep) 1.0f else animatedAlphaState.value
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

        if (hasTimedWords) {
            WordSyncedLyricText(
                line = line,
                smoothPositionMsState = smoothPositionMsState,
                effectiveAnticipationMs = effectiveAnticipationMs,
                smoothSpring = animationsEnabled,
                isSweepActive = useWordSyncSweep,
                isFinishing = isFinishing,
                finishAnchorPosMs = finishAnchorPosMs,
                finishProgressProvider = { finishProgressAnim.value },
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
    smoothSpring: Boolean,
    isSweepActive: Boolean,
    isFinishing: Boolean,
    finishAnchorPosMs: Long,
    finishProgressProvider: () -> Float,
    style: TextStyle,
    textAlign: TextAlign,
    primaryContentColor: Color,
    contentAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val (displayText, wordRanges) = remember(line.text, line.words) {
        val sourceText = line.text
        val ranges = ArrayList<WordCharRange>(line.words.size)
        var cursor = 0
        var matchedAll = sourceText.isNotEmpty()
        if (matchedAll) {
            for (w in line.words) {
                val trimmedWord = w.text.trim()
                if (trimmedWord.isEmpty()) continue
                var idx = sourceText.indexOf(trimmedWord, startIndex = cursor)
                if (idx < 0) {
                    idx = sourceText.indexOf(trimmedWord, startIndex = cursor, ignoreCase = true)
                }
                if (idx < 0) {
                    matchedAll = false
                    break
                }
                var endIdx = idx + trimmedWord.length
                while ((endIdx < sourceText.length) && sourceText[endIdx].isWhitespace()) {
                    endIdx++
                }
                ranges.add(WordCharRange(w, idx, endIdx))
                cursor = endIdx
            }
        }
        if (matchedAll && ranges.isNotEmpty()) {
            sourceText to ranges
        } else {
            val sb = StringBuilder()
            val fallbackRanges = ArrayList<WordCharRange>(line.words.size)
            for (w in line.words) {
                val wordText = if (sb.isEmpty()) w.text.trimStart() else w.text
                if (wordText.isEmpty()) continue
                val start = sb.length
                sb.append(wordText)
                fallbackRanges.add(WordCharRange(w, start, sb.length))
            }
            val trimmed = sb.toString().trimEnd()
            val clampedRanges = ArrayList<WordCharRange>(fallbackRanges.size)
            for (r in fallbackRanges) {
                if (r.startChar < trimmed.length) {
                    val clampedEnd = minOf(r.endChar, trimmed.length)
                    clampedRanges.add(if (clampedEnd == r.endChar) r else r.copy(endChar = clampedEnd))
                }
            }
            trimmed to clampedRanges
        }
    }

    val layoutCache = remember(displayText, wordRanges) { WordLayoutCacheHolder() }
    val activeInk = remember(primaryContentColor, contentAlpha) {
        if (contentAlpha >= 0.999f) {
            primaryContentColor
        } else {
            primaryContentColor.copy(alpha = primaryContentColor.alpha * contentAlpha)
        }
    }
    val dimColor = remember(activeInk) { activeInk.copy(alpha = activeInk.alpha * WORD_SWEEP_DIM_ALPHA_FACTOR) }
    val latestIsSweepActive by rememberUpdatedState(isSweepActive)
    val latestIsFinishing by rememberUpdatedState(isFinishing)
    val latestFinishAnchorPosMs by rememberUpdatedState(finishAnchorPosMs)
    val latestSmoothSpring by rememberUpdatedState(smoothSpring)

    Text(
        text = displayText,
        style = style,
        textAlign = textAlign,
        color = primaryContentColor,
        onTextLayout = { layout ->
            if (layoutCache.sourceLayout !== layout) {
                layoutCache.sourceLayout = layout
                if (latestIsSweepActive) {
                    layoutCache.smoothSpring = latestSmoothSpring
                    layoutCache.visualLines = buildWordVisualLines(
                        layout = layout,
                        displayText = displayText,
                        wordRanges = wordRanges,
                        smoothSpring = latestSmoothSpring,
                    )
                } else {
                    layoutCache.visualLines = emptyArray()
                }
            }
        },
        modifier = modifier
            .drawWithCache {
                val halfFeather = (style.fontSize.toPx() * WORD_SWEEP_FEATHER_FONT_RATIO)
                    .coerceIn(WORD_SWEEP_MIN_HALF_FEATHER_DP.dp.toPx(), WORD_SWEEP_MAX_HALF_FEATHER_DP.dp.toPx())
                val activeArgb = activeInk.toArgb()
                val dimArgb = dimColor.toArgb()
                val ltrShader = LinearGradient(
                    -halfFeather,
                    0f,
                    halfFeather,
                    0f,
                    activeArgb,
                    dimArgb,
                    Shader.TileMode.CLAMP,
                )
                val rtlShader = LinearGradient(
                    -halfFeather,
                    0f,
                    halfFeather,
                    0f,
                    dimArgb,
                    activeArgb,
                    Shader.TileMode.CLAMP,
                )
                val ltrBrush = ShaderBrush(ltrShader)
                val rtlBrush = ShaderBrush(rtlShader)
                val sweepMatrix = Matrix()
                val lineEffectiveEndMs = resolveEffectiveLineEndMs(line, isWordSynced = true)
                onDrawWithContent {
                    if (!latestIsSweepActive) {
                        drawContent()
                        return@onDrawWithContent
                    }
                    val layout = layoutCache.sourceLayout
                    if (layout == null) {
                        drawContent()
                        return@onDrawWithContent
                    }
                    if (layoutCache.visualLines.isEmpty() || (layoutCache.smoothSpring != latestSmoothSpring)) {
                        layoutCache.smoothSpring = latestSmoothSpring
                        layoutCache.visualLines = buildWordVisualLines(
                            layout = layout,
                            displayText = displayText,
                            wordRanges = wordRanges,
                            smoothSpring = latestSmoothSpring,
                        )
                    }
                    val visualLines = layoutCache.visualLines
                    if (visualLines.isEmpty()) {
                        drawContent()
                        return@onDrawWithContent
                    }
                    val mp = layout.multiParagraph
                    val canvas = drawContext.canvas
                    val finishing = latestIsFinishing
                    val effectivePosMs = if (finishing) {
                        latestFinishAnchorPosMs
                    } else {
                        smoothPositionMsState.value + effectiveAnticipationMs
                    }
                    val finishFraction = if (finishing) finishProgressProvider().coerceIn(0f, 1f) else 0f

                    for (vIdx in visualLines.indices) {
                        val vLine = visualLines[vIdx]
                        val clipTop = if (vIdx == 0) 0f else vLine.topY
                        val clipBottom = if (vLine.isLastLine) size.height else vLine.bottomY
                        if (clipBottom <= clipTop) continue

                        if (!vLine.hasTimedWords) {
                            val color = if (finishing || (effectivePosMs >= lineEffectiveEndMs)) activeInk else dimColor
                            clipRect(left = 0f, top = clipTop, right = size.width, bottom = clipBottom) {
                                mp.paint(canvas = canvas, color = color)
                            }
                            continue
                        }

                        val rowSpan = abs(vLine.endX - vLine.startX)
                        val sampledX = vLine.timeline.sampleFrontierX(effectivePosMs, vLine.startX, vLine.endX)
                        val frontierX = if (finishing) {
                            sampledX + ((vLine.endX - sampledX) * finishFraction)
                        } else {
                            sampledX
                        }
                        val progress = if (rowSpan > 0.01f) {
                            (abs(frontierX - vLine.startX) / rowSpan).coerceIn(0f, 1f)
                        } else if (finishing || (effectivePosMs >= vLine.timeline.endMs)) {
                            1f
                        } else {
                            0f
                        }

                        when {
                            progress <= 0f -> {
                                clipRect(left = 0f, top = clipTop, right = size.width, bottom = clipBottom) {
                                    mp.paint(canvas = canvas, color = dimColor)
                                }
                            }
                            progress >= 1f -> {
                                clipRect(left = 0f, top = clipTop, right = size.width, bottom = clipBottom) {
                                    mp.paint(canvas = canvas, color = activeInk)
                                }
                            }
                            else -> {
                                val paddedStart = if (vLine.isRtl) vLine.startX + halfFeather else vLine.startX - halfFeather
                                val paddedEnd = if (vLine.isRtl) vLine.endX - halfFeather else vLine.endX + halfFeather
                                val shaderCenterX = paddedStart + ((paddedEnd - paddedStart) * progress)
                                drawFeatheredWordSweep(
                                    mp = mp,
                                    sweepShader = if (vLine.isRtl) rtlShader else ltrShader,
                                    sweepBrush = if (vLine.isRtl) rtlBrush else ltrBrush,
                                    sweepMatrix = sweepMatrix,
                                    frontierX = shaderCenterX,
                                    clipLeft = 0f,
                                    clipTop = clipTop,
                                    clipRight = size.width,
                                    clipBottom = clipBottom,
                                )
                            }
                        }
                    }
                }
            },
    )
}

private fun DrawScope.drawFeatheredWordSweep(
    mp: androidx.compose.ui.text.MultiParagraph,
    sweepShader: LinearGradient,
    sweepBrush: ShaderBrush,
    sweepMatrix: Matrix,
    frontierX: Float,
    clipLeft: Float,
    clipTop: Float,
    clipRight: Float,
    clipBottom: Float,
) {
    val canvas = drawContext.canvas
    sweepMatrix.setTranslate(frontierX, 0f)
    sweepShader.setLocalMatrix(sweepMatrix)
    clipRect(left = clipLeft, top = clipTop, right = clipRight, bottom = clipBottom) {
        mp.paint(canvas = canvas, brush = sweepBrush, alpha = 1f)
    }
}
