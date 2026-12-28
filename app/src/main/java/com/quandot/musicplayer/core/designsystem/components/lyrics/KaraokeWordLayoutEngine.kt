/** KaraokeWordLayoutEngine — 1D monotonic row sweep timelines with critically-damped spring smoothing for karaoke text. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil

import com.quandot.musicplayer.core.model.LyricWord

// ═══ Constants ═══
private const val SPRING_ZETA = 1.0f
private const val SPRING_RESPONSE_SEC = 0.12f
private const val SPRING_SUBSTEP_SEC = 0.004f
private const val SPRING_MIN_SAMPLE_DT_MS = 8.0
private const val SPRING_MAX_SAMPLES = 480
private const val SPRING_SETTLE_TAIL_MS = 180L
private const val SPRING_SETTLE_EPSILON_PX = 0.5f

// ═══ Character & Row Sweep Geometry Models ═══

internal data class WordCharRange(
    val word: LyricWord,
    val startChar: Int,
    val endChar: Int,
)

internal data class RowSweepSegment(
    val startMs: Long,
    val endMs: Long,
    val xStart: Float,
    val xEnd: Float,
)

internal class CachedRowSweepTimeline(
    val timesMs: LongArray,
    val frontierXs: FloatArray,
    val startMs: Long,
    val endMs: Long,
) {
    fun sampleFrontierX(
        posMs: Long,
        defaultStartX: Float,
        defaultEndX: Float,
    ): Float {
        val count = timesMs.size
        if (count == 0) {
            return if (posMs >= endMs) defaultEndX else defaultStartX
        }
        if (posMs <= timesMs[0]) return frontierXs[0]
        val lastIdx = count - 1
        if (posMs >= timesMs[lastIdx]) return frontierXs[lastIdx]

        var low = 0
        var high = lastIdx
        while ((low + 1) < high) {
            val mid = (low + high) ushr 1
            if (timesMs[mid] <= posMs) {
                low = mid
            } else {
                high = mid
            }
        }
        val t0 = timesMs[low]
        val t1 = timesMs[low + 1]
        if (t1 <= t0) return frontierXs[low + 1]
        val fraction = ((posMs - t0).toFloat() / (t1 - t0).toFloat()).coerceIn(0f, 1f)
        return frontierXs[low] + ((frontierXs[low + 1] - frontierXs[low]) * fraction)
    }
}

internal class CachedVisualLine(
    val topY: Float,
    val bottomY: Float,
    val isLastLine: Boolean,
    val isRtl: Boolean,
    val startX: Float,
    val endX: Float,
    val hasTimedWords: Boolean,
    val timeline: CachedRowSweepTimeline,
)

internal class WordLayoutCacheHolder {
    var sourceLayout: TextLayoutResult? = null
    var smoothSpring: Boolean = true
    var visualLines: Array<CachedVisualLine> = emptyArray()
}

// ═══ Pure 1D Row Sweep Timeline Builders (Unit-Testable) ═══

internal fun trimVisibleWordEndIndex(
    displayText: String,
    startChar: Int,
    endChar: Int,
): Int {
    var visibleWordEnd = endChar.coerceAtMost(displayText.length)
    while ((visibleWordEnd > startChar) && displayText.getOrNull(visibleWordEnd - 1)?.isWhitespace() == true) {
        visibleWordEnd--
    }
    return visibleWordEnd.coerceAtLeast(startChar + 1)
}

/**
 * Builds a single monotonic 1D sweep timeline for one visual line, chaining adjacent segment
 * boundaries (eliminating whitespace jumps), clamping overlapping word timings cleanly, and
 * optionally applying a critically-damped 2nd-order spring filter (`zeta = 1.0`, `150 ms`).
 */
internal fun buildRowSweepTimeline(
    segments: List<RowSweepSegment>,
    isRtl: Boolean,
    lineStartX: Float,
    lineEndX: Float,
    smoothSpring: Boolean,
): CachedRowSweepTimeline {
    if (segments.isEmpty()) {
        return CachedRowSweepTimeline(
            timesMs = LongArray(0),
            frontierXs = FloatArray(0),
            startMs = Long.MAX_VALUE,
            endMs = Long.MIN_VALUE,
        )
    }
    val rowSpan = abs(lineEndX - lineStartX).coerceAtLeast(0f)
    fun toProgress(x: Float): Float {
        val raw = if (isRtl) lineStartX - x else x - lineStartX
        return raw.coerceIn(0f, rowSpan)
    }
    fun toCoord(p: Float): Float {
        val clamped = p.coerceIn(0f, rowSpan)
        return if (isRtl) lineStartX - clamped else lineStartX + clamped
    }

    val rawTimes = ArrayList<Long>((segments.size * 3) + 4)
    val rawPosP = ArrayList<Float>((segments.size * 3) + 4)
    fun pushPoint(timeMs: Long, posP: Float) {
        val len = rawTimes.size
        if (len >= 2) {
            val prevP = rawPosP[len - 1]
            val prevPrevP = rawPosP[len - 2]
            if ((abs(prevP - posP) < 0.01f) && (abs(prevPrevP - posP) < 0.01f)) {
                rawTimes[len - 1] = timeMs
                rawPosP[len - 1] = posP
                return
            }
        }
        if ((len >= 1) && (rawTimes[len - 1] == timeMs)) {
            rawPosP[len - 1] = maxOf(rawPosP[len - 1], posP)
            return
        }
        rawTimes.add(timeMs)
        rawPosP.add(posP)
    }

    val firstStartMs = segments.first().startMs
    var lastTimeMs = firstStartMs
    var currentP = 0f
    pushPoint(firstStartMs, 0f)

    for (j in segments.indices) {
        val seg = segments[j]
        val segStartP = if (j == 0) 0f else currentP
        val rawEndP = toProgress(seg.xEnd)
        val segEndP = if (j == segments.lastIndex) {
            maxOf(segStartP, rawEndP, rowSpan)
        } else {
            maxOf(segStartP, rawEndP)
        }

        val effectiveStart = maxOf(lastTimeMs, seg.startMs)
        val effectiveEnd = maxOf(effectiveStart, seg.endMs)
        if (effectiveStart > lastTimeMs) {
            pushPoint(effectiveStart, currentP)
        }

        val nextSeg = segments.getOrNull(j + 1)
        val nextStartMs = nextSeg?.startMs ?: Long.MAX_VALUE
        val dur = effectiveEnd - effectiveStart

        if ((dur > 0L) && (nextStartMs < effectiveEnd)) {
            val cutTime = maxOf(effectiveStart, nextStartMs)
            val fraction = (cutTime - effectiveStart).toFloat() / dur.toFloat()
            if ((cutTime > effectiveStart) && (fraction > 0f)) {
                currentP += (segEndP - currentP) * fraction
                pushPoint(cutTime, currentP)
            }
            currentP = segEndP
            pushPoint(cutTime, currentP)
            lastTimeMs = cutTime
        } else {
            currentP = segEndP
            pushPoint(effectiveEnd, currentP)
            lastTimeMs = effectiveEnd
        }
    }

    val lineStartMs = rawTimes.first()
    val lineEndMs = rawTimes.last()
    val linearTimes = LongArray(rawTimes.size) { rawTimes[it] }
    val linearPosP = FloatArray(rawPosP.size) { rawPosP[it] }

    if (!smoothSpring || (linearTimes.size < 2) || (lineEndMs <= lineStartMs) || (rowSpan <= 0f)) {
        val coords = FloatArray(linearPosP.size) { toCoord(linearPosP[it]) }
        return CachedRowSweepTimeline(
            timesMs = linearTimes,
            frontierXs = coords,
            startMs = lineStartMs,
            endMs = lineEndMs,
        )
    }

    return applyCriticallyDampedSpring(
        srcTimesMs = linearTimes,
        srcPosP = linearPosP,
        rowSpan = rowSpan,
        toCoord = ::toCoord,
    )
}

private fun applyCriticallyDampedSpring(
    srcTimesMs: LongArray,
    srcPosP: FloatArray,
    rowSpan: Float,
    toCoord: (Float) -> Float,
): CachedRowSweepTimeline {
    val startMs = srcTimesMs.first()
    val srcEndMs = srcTimesMs.last()
    val totalMs = (srcEndMs - startMs) + SPRING_SETTLE_TAIL_MS
    val sampleDtMs = maxOf(SPRING_MIN_SAMPLE_DT_MS, totalMs.toDouble() / SPRING_MAX_SAMPLES.toDouble())
    val numSamples = ceil(totalMs.toDouble() / sampleDtMs).toInt().coerceIn(2, SPRING_MAX_SAMPLES)
    val dtOutMs = totalMs.toDouble() / numSamples.toDouble()
    val dtOutSec = (dtOutMs / 1000.0).toFloat()
    val subSteps = ceil(dtOutSec / SPRING_SUBSTEP_SEC).toInt().coerceAtLeast(1)
    val dt = dtOutSec / subSteps.toFloat()

    val omega = ((2.0 * PI) / SPRING_RESPONSE_SEC.toDouble()).toFloat()
    val omegaSq = omega * omega
    val damp = 2f * SPRING_ZETA * omega

    var seg = 0
    fun sampleTarget(timeMs: Double): Float {
        if (timeMs <= srcTimesMs[0].toDouble()) return srcPosP[0]
        val last = srcTimesMs.lastIndex
        if (timeMs >= srcTimesMs[last].toDouble()) return srcPosP[last]
        while ((seg < (last - 1)) && (timeMs > srcTimesMs[seg + 1].toDouble())) {
            seg++
        }
        val t0 = srcTimesMs[seg].toDouble()
        val t1 = srcTimesMs[seg + 1].toDouble()
        if (t1 <= t0) return srcPosP[seg + 1]
        val alpha = ((timeMs - t0) / (t1 - t0)).toFloat().coerceIn(0f, 1f)
        return srcPosP[seg] + ((srcPosP[seg + 1] - srcPosP[seg]) * alpha)
    }

    val outTimes = ArrayList<Long>(numSamples + 2)
    val outCoords = ArrayList<Float>(numSamples + 2)
    var x = srcPosP[0]
    var v = 0f
    var maxEmittedP = x
    outTimes.add(startMs)
    outCoords.add(toCoord(x))

    var curTimeMs = startMs.toDouble()
    for (step in 1..numSamples) {
        val stepStartMs = curTimeMs
        val stepEndMs = startMs.toDouble() + (dtOutMs * step.toDouble())
        val subDtMs = (stepEndMs - stepStartMs) / subSteps.toDouble()
        for (s in 1..subSteps) {
            val target = sampleTarget(stepStartMs + (subDtMs * s.toDouble()))
            val accel = (omegaSq * (target - x)) - (damp * v)
            v += accel * dt
            x += v * dt
        }
        val clampedP = x.coerceIn(maxEmittedP, rowSpan)
        maxEmittedP = clampedP
        val emittedTimeMs = stepEndMs.toLong()
        outTimes.add(emittedTimeMs)
        outCoords.add(toCoord(clampedP))
        curTimeMs = stepEndMs
        if ((emittedTimeMs >= srcEndMs) && ((rowSpan - clampedP) <= SPRING_SETTLE_EPSILON_PX)) {
            outCoords[outCoords.lastIndex] = toCoord(rowSpan)
            break
        }
    }
    if (outCoords.last() != toCoord(rowSpan)) {
        outCoords[outCoords.lastIndex] = toCoord(rowSpan)
    }

    val finalTimes = LongArray(outTimes.size) { outTimes[it] }
    val finalCoords = FloatArray(outCoords.size) { outCoords[it] }
    return CachedRowSweepTimeline(
        timesMs = finalTimes,
        frontierXs = finalCoords,
        startMs = finalTimes.first(),
        endMs = finalTimes.last(),
    )
}

// ═══ Word Layout Calculation Helpers ═══

/**
 * Builds cached visual lines and precomputed 1D sweep timelines for [layout] geometry.
 */
internal fun buildWordVisualLines(
    layout: TextLayoutResult,
    displayText: String,
    wordRanges: List<WordCharRange>,
    smoothSpring: Boolean = true,
): Array<CachedVisualLine> {
    val lineCount = layout.lineCount
    if (lineCount <= 0) return emptyArray()
    val result = ArrayList<CachedVisualLine>(lineCount)
    val segBuffer = ArrayList<RowSweepSegment>(wordRanges.size)
    for (lineIdx in 0 until lineCount) {
        val topY = if (lineIdx == 0) 0f else layout.getLineTop(lineIdx)
        val bottomY = layout.getLineBottom(lineIdx)
        val isLast = lineIdx == (lineCount - 1)
        val lineCharStart = layout.getLineStart(lineIdx)
        val lineCharEnd = layout.getLineEnd(lineIdx, visibleEnd = true)
        val isRtl = layout.getParagraphDirection(lineIdx) == ResolvedTextDirection.Rtl
        val lineStartX = if (isRtl) layout.getLineRight(lineIdx) else layout.getLineLeft(lineIdx)
        val lineEndX = if (isRtl) layout.getLineLeft(lineIdx) else layout.getLineRight(lineIdx)

        segBuffer.clear()
        for ((w, rStartChar, rEndChar) in wordRanges) {
            if ((rEndChar <= lineCharStart) || (rStartChar >= lineCharEnd)) continue
            val segStart = maxOf(rStartChar, lineCharStart)
            val segEnd = minOf(rEndChar, lineCharEnd)
            if (segStart >= segEnd) continue

            val xStart = layout.getHorizontalPosition(segStart, usePrimaryDirection = true)
            val xEnd = if (segEnd >= lineCharEnd) {
                lineEndX
            } else {
                layout.getHorizontalPosition(segEnd, usePrimaryDirection = true)
            }
            val effectiveWordEnd = trimVisibleWordEndIndex(displayText, rStartChar, rEndChar)
            val totalWordChars = (effectiveWordEnd - rStartChar).coerceAtLeast(1)
            val clampedSegEnd = segEnd.coerceAtMost(effectiveWordEnd)
            val isPartial = (segStart > rStartChar) || (clampedSegEnd < effectiveWordEnd)

            val segStartMs: Long
            val segEndMs: Long
            if (isPartial) {
                val wordDur = (w.endMs - w.startMs).coerceAtLeast(0L)
                val fracStart = ((segStart - rStartChar).toFloat() / totalWordChars.toFloat()).coerceIn(0f, 1f)
                val fracEnd = ((clampedSegEnd - rStartChar).toFloat() / totalWordChars.toFloat()).coerceIn(fracStart, 1f)
                segStartMs = w.startMs + (wordDur * fracStart).toLong()
                segEndMs = maxOf(segStartMs, w.startMs + (wordDur * fracEnd).toLong())
            } else {
                segStartMs = w.startMs
                segEndMs = maxOf(w.startMs, w.endMs)
            }

            segBuffer.add(
                RowSweepSegment(
                    startMs = segStartMs,
                    endMs = segEndMs,
                    xStart = xStart,
                    xEnd = xEnd,
                ),
            )
        }
        val timeline = buildRowSweepTimeline(
            segments = segBuffer,
            isRtl = isRtl,
            lineStartX = lineStartX,
            lineEndX = lineEndX,
            smoothSpring = smoothSpring,
        )
        result.add(
            CachedVisualLine(
                topY = topY,
                bottomY = bottomY,
                isLastLine = isLast,
                isRtl = isRtl,
                startX = lineStartX,
                endX = lineEndX,
                hasTimedWords = segBuffer.isNotEmpty(),
                timeline = timeline,
            ),
        )
    }
    return result.toTypedArray()
}
