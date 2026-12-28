/** WordTimingSanitizer — Minimal word timestamp hygiene and document-level corruption downgrade to line-sync. */
package com.quandot.musicplayer.core.database.lyrics

import kotlin.math.abs

import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricWord

// ═══ Constants ═══
private const val MIN_ZERO_DURATION_DUPLICATE_RUN_MS = 220L
private const val MIN_EVALUATED_WORD_LINES = 4
private const val MIN_CORRUPTED_WORD_LINES = 2
private const val CORRUPTED_LINE_RATIO_THRESHOLD = 0.20f
private const val LATE_TAIL_DRIFT_MS = 400L
private const val SIMULTANEOUS_LINE_START_WINDOW_MS = 350L
private const val ADJACENT_LINE_SEARCH_WINDOW_MS = 2_000L
private const val SHARED_WORD_MATCH_TOLERANCE_MS = 25L
private const val MIN_SHARED_WORD_STOLEN_COUNT = 2
private const val SYNTHETIC_BURST_MAX_WORD_MS = 55L
private const val SYNTHETIC_BURST_MIN_WORDS = 4

// ═══ Sanitizer ═══
internal object WordTimingSanitizer {

    /**
     * Applies minimal non-destructive word timestamp hygiene for a single lyric line:
     * ensures non-negative bounds (`endMs >= startMs`) and splits consecutive words sharing
     * an identical `startMs` by character weight without altering genuinely timed words.
     */
    fun sanitize(
        words: List<LyricWord>,
        lineEndMs: Long,
        nextLineStartMs: Long?,
    ): Pair<List<LyricWord>, Long> {
        if (words.isEmpty()) return words to lineEndMs
        val out = ArrayList<LyricWord>(words.size)
        var changed = false
        for (word in words) {
            val safeStart = word.startMs.coerceAtLeast(0L)
            val safeEnd = word.endMs.coerceAtLeast(safeStart)
            if ((safeStart != word.startMs) || (safeEnd != word.endMs)) {
                out.add(word.copy(startMs = safeStart, endMs = safeEnd))
                changed = true
            } else {
                out.add(word)
            }
        }
        if (out.none { it.startMs > 0L }) {
            return (if (changed) out else words) to lineEndMs
        }

        var effectiveLineEndMs = lineEndMs
        var idx = 0
        while (idx < out.size) {
            var endIdx = idx
            val runStart = out[idx].startMs
            var runMaxEnd = out[idx].endMs
            while ((endIdx + 1 < out.size) && (out[endIdx + 1].startMs == runStart)) {
                endIdx++
                if (out[endIdx].endMs > runMaxEnd) {
                    runMaxEnd = out[endIdx].endMs
                }
            }
            if (endIdx > idx) {
                val targetEnd = resolveDuplicateRunEndMs(
                    out = out,
                    endIdx = endIdx,
                    runStart = runStart,
                    runMaxEnd = runMaxEnd,
                    lineEndMs = effectiveLineEndMs,
                    nextLineStartMs = nextLineStartMs,
                )
                if (targetEnd > runStart) {
                    redistributeRangeByCharWeight(out, idx, endIdx, runStart, targetEnd)
                    changed = true
                    if (endIdx == out.lastIndex) {
                        effectiveLineEndMs = maxOf(effectiveLineEndMs, targetEnd)
                    }
                }
            }
            idx = endIdx + 1
        }

        return (if (changed) out else words) to effectiveLineEndMs
    }

    /**
     * Evaluates document-wide word-sync integrity and downgrades severely corrupted forced-aligned
     * lyrics to clean line-synced mode by stripping unreliable word lists while preserving line timings.
     */
    fun downgradeCorruptedWordSync(lines: List<LyricLine>): Pair<List<LyricLine>, Boolean> {
        if (!hasSeverelyCorruptedWordTimings(lines)) return lines to false
        val stripped = lines.map { line ->
            if (line.words.isEmpty()) line else line.copy(words = emptyList())
        }
        return stripped to true
    }

    /**
     * Returns `true` when a significant fraction of timed word lines exhibit clear forced-alignment
     * corruption (words outside line bounds, cross-line stolen word starts, or synthetic <=55ms bursts).
     */
    fun hasSeverelyCorruptedWordTimings(lines: List<LyricLine>): Boolean {
        if (lines.size < MIN_EVALUATED_WORD_LINES) return false
        var evaluatedCount = 0
        var corruptedCount = 0
        for (i in lines.indices) {
            val line = lines[i]
            val words = line.words
            if (words.isEmpty() || (line.endMs <= line.startMs) || words.none { it.startMs > 0L }) {
                continue
            }
            evaluatedCount++
            val isCorrupted = hasDisplacedWordWindow(line) ||
                hasSyntheticCompressedBurst(words) ||
                sharesWordStartsWithLaterSequentialLine(lines, i)
            if (isCorrupted) {
                corruptedCount++
            }
        }
        if ((evaluatedCount < MIN_EVALUATED_WORD_LINES) || (corruptedCount < MIN_CORRUPTED_WORD_LINES)) {
            return false
        }
        return (corruptedCount.toFloat() / evaluatedCount.toFloat()) >= CORRUPTED_LINE_RATIO_THRESHOLD
    }

    // ═══ Private Helpers ═══

    private fun hasDisplacedWordWindow(line: LyricLine): Boolean {
        val words = line.words
        val lineStart = line.startMs
        val lineEnd = line.endMs
        val firstStart = words.first().startMs
        val lastEnd = words.last().endMs

        if ((firstStart >= lineEnd) || (lastEnd <= lineStart)) return true
        val midPoint = lineStart + ((lineEnd - lineStart) / 2L)
        return (firstStart > midPoint) && (lastEnd > (lineEnd + LATE_TAIL_DRIFT_MS))
    }

    private fun hasSyntheticCompressedBurst(words: List<LyricWord>): Boolean {
        if (words.size < SYNTHETIC_BURST_MIN_WORDS) return false
        var run = 0
        for (w in words) {
            val dur = w.endMs - w.startMs
            if ((dur > 0L) && (dur <= SYNTHETIC_BURST_MAX_WORD_MS)) {
                run++
                if (run >= SYNTHETIC_BURST_MIN_WORDS) return true
            } else {
                run = 0
            }
        }
        return false
    }

    private fun sharesWordStartsWithLaterSequentialLine(lines: List<LyricLine>, idx: Int): Boolean {
        val current = lines[idx]
        val curWords = current.words
        if (curWords.size < MIN_SHARED_WORD_STOLEN_COUNT) return false
        val maxSearchStart = current.endMs + ADJACENT_LINE_SEARCH_WINDOW_MS
        for (j in (idx + 1) until lines.size) {
            val next = lines[j]
            if (next.startMs > maxSearchStart) break
            if (((next.startMs - current.startMs) <= SIMULTANEOUS_LINE_START_WINDOW_MS) ||
                !isSameVocalChannel(current, next)
            ) {
                continue
            }
            if (next.words.isEmpty()) continue
            var sharedCount = 0
            for (cw in curWords) {
                if (next.words.any { nw -> abs(cw.startMs - nw.startMs) <= SHARED_WORD_MATCH_TOLERANCE_MS }) {
                    sharedCount++
                    if (sharedCount >= MIN_SHARED_WORD_STOLEN_COUNT) return true
                }
            }
        }
        return false
    }

    private fun isSameVocalChannel(a: LyricLine, b: LyricLine): Boolean {
        if (a.isBackgroundVocal != b.isBackgroundVocal) return false
        val agentA = a.agent?.takeIf { it.isNotBlank() }?.lowercase()
        val agentB = b.agent?.takeIf { it.isNotBlank() }?.lowercase()
        return agentA == agentB
    }

    private fun resolveDuplicateRunEndMs(
        out: List<LyricWord>,
        endIdx: Int,
        runStart: Long,
        runMaxEnd: Long,
        lineEndMs: Long,
        nextLineStartMs: Long?,
    ): Long {
        if (runMaxEnd > runStart) return runMaxEnd
        if (endIdx < out.lastIndex) {
            return out[endIdx + 1].startMs.coerceAtLeast(runStart)
        }
        if (lineEndMs > runStart) return lineEndMs
        val fallbackEnd = runStart + MIN_ZERO_DURATION_DUPLICATE_RUN_MS
        return if ((nextLineStartMs != null) && (nextLineStartMs > runStart)) {
            minOf(fallbackEnd, nextLineStartMs)
        } else {
            fallbackEnd
        }
    }

    private fun redistributeRangeByCharWeight(
        words: MutableList<LyricWord>,
        fromIdx: Int,
        toIdx: Int,
        rangeStartMs: Long,
        rangeEndMs: Long,
    ) {
        val totalSpan = rangeEndMs - rangeStartMs
        if (totalSpan <= 0L) return
        var totalWeight = 0
        for (k in fromIdx..toIdx) {
            totalWeight += words[k].text.trim().length.coerceAtLeast(1)
        }
        if (totalWeight <= 0) return
        var cursorMs = rangeStartMs
        var accWeight = 0
        for (k in fromIdx..toIdx) {
            val weight = words[k].text.trim().length.coerceAtLeast(1)
            accWeight += weight
            val nextMs = if (k == toIdx) {
                rangeEndMs
            } else {
                rangeStartMs + (totalSpan * accWeight / totalWeight)
            }
            words[k] = words[k].copy(startMs = cursorMs, endMs = nextMs.coerceAtLeast(cursorMs))
            cursorMs = nextMs
        }
    }
}
