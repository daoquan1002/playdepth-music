/**
 * KaraokeWordLayoutEngine — Geometry calculation data classes and visual line layout cache for word-by-word karaoke text sweeps.
 *
 * @remarks
 * Maps individual word character boundaries ([WordCharRange]) against TextLayoutResult line layout coordinates
 * ([buildWordVisualLines]). Caches horizontal segment spans ([CachedWordSegment]) and visual lines ([CachedVisualLine])
 * so word-by-word Canvas clip sweeps run without allocating memory during playhead position updates.
 *
 * @see WordSyncedLyricText
 * @see NowPlayingLyricsSyncedRow
 */
package com.quandot.musicplayer.core.designsystem.components.lyrics

// External SDK / Jetpack / third-party libraries
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricWord

// ═══ Character & Word Geometry Models ═══

internal data class WordCharRange(
    val word: LyricWord,
    val startChar: Int,
    val endChar: Int,
)

internal class CachedWordSegment(
    val startMs: Long,
    val invDuration: Float,
    val xStart: Float,
    val xEnd: Float,
    val isPartial: Boolean,
    val segFracStart: Float,
    val invSegFracSpan: Float,
)

internal class CachedVisualLine(
    val topY: Float,
    val bottomY: Float,
    val isLastLine: Boolean,
    val isRtl: Boolean,
    val defaultFrontierX: Float,
    val segments: Array<CachedWordSegment>,
)

internal class WordLayoutCacheHolder {
    var sourceLayout: TextLayoutResult? = null
    var visualLines: Array<CachedVisualLine> = emptyArray()
    var hasOverlappingTimings: Boolean = false
}

// ═══ Word Layout Calculation Helpers ═══

/**
 * Checks whether word timestamps in [wordRanges] overlap chronologically.
 */
internal fun hasOverlappingWordTimings(wordRanges: List<WordCharRange>): Boolean {
    var maxEndMs = Long.MIN_VALUE
    for (i in 0 until wordRanges.size) {
        val w = wordRanges[i].word
        if (w.startMs < maxEndMs) return true
        if (w.endMs > maxEndMs) maxEndMs = w.endMs
    }
    return false
}

/**
 * Builds cached visual lines and word segments for pre-calculated [layout] geometry.
 */
internal fun buildWordVisualLines(
    layout: TextLayoutResult,
    wordRanges: List<WordCharRange>,
): Array<CachedVisualLine> {
    val lineCount = layout.lineCount
    if (lineCount <= 0) return emptyArray()
    val result = ArrayList<CachedVisualLine>(lineCount)
    val segBuffer = ArrayList<CachedWordSegment>(wordRanges.size)
    for (lineIdx in 0 until lineCount) {
        val topY = if (lineIdx == 0) 0f else layout.getLineTop(lineIdx)
        val bottomY = layout.getLineBottom(lineIdx)
        val isLast = lineIdx == lineCount - 1
        val lineCharStart = layout.getLineStart(lineIdx)
        val lineCharEnd = layout.getLineEnd(lineIdx, visibleEnd = true)
        val isRtl = layout.getParagraphDirection(lineIdx) == ResolvedTextDirection.Rtl
        val defaultFrontierX = if (isRtl) layout.getLineRight(lineIdx) else layout.getLineLeft(lineIdx)

        segBuffer.clear()
        for (i in 0 until wordRanges.size) {
            val r = wordRanges[i]
            if (r.endChar <= lineCharStart || r.startChar >= lineCharEnd) continue
            val segStart = maxOf(r.startChar, lineCharStart)
            val segEnd = minOf(r.endChar, lineCharEnd)
            if (segStart >= segEnd) continue

            val xStart = layout.getHorizontalPosition(segStart, usePrimaryDirection = true)
            val xEnd = if (segEnd >= lineCharEnd) {
                if (isRtl) layout.getLineLeft(lineIdx) else layout.getLineRight(lineIdx)
            } else {
                layout.getHorizontalPosition(segEnd, usePrimaryDirection = true)
            }
            val wordDur = (r.word.endMs - r.word.startMs).coerceAtLeast(1L)
            val totalWordChars = (r.endChar - r.startChar).coerceAtLeast(1)
            val isPartial = segStart > r.startChar || segEnd < r.endChar
            val segFracStart = if (isPartial) {
                (segStart - r.startChar).toFloat() / totalWordChars.toFloat()
            } else {
                0f
            }
            val segFracSpan = if (isPartial) {
                ((segEnd - segStart).toFloat() / totalWordChars.toFloat()).coerceAtLeast(0.0001f)
            } else {
                1f
            }
            segBuffer.add(
                CachedWordSegment(
                    startMs = r.word.startMs,
                    invDuration = 1f / wordDur.toFloat(),
                    xStart = xStart,
                    xEnd = xEnd,
                    isPartial = isPartial,
                    segFracStart = segFracStart,
                    invSegFracSpan = 1f / segFracSpan,
                ),
            )
        }
        result.add(
            CachedVisualLine(
                topY = topY,
                bottomY = bottomY,
                isLastLine = isLast,
                isRtl = isRtl,
                defaultFrontierX = defaultFrontierX,
                segments = segBuffer.toTypedArray(),
            ),
        )
    }
    return result.toTypedArray()
}
