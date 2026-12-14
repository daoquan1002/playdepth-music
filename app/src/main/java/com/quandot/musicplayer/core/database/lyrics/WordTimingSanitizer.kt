/**
 * WordTimingSanitizer — Shared word-level timestamp repair for karaoke lyrics parsers.
 *
 * @remarks
 * Forced-alignment pipelines (Whisper, Gentle, auto-synced LRC/TTML/YAML) frequently emit
 * degenerate word intervals: duplicate `startMs` groups, zero-duration trailing words, and
 * compressed bursts where 3+ words are crammed into `< 65ms` each (either after a stalled word
 * or at the start of a line before trailing silence). Sanitizing these during parsing keeps the
 * Compose draw path allocation-free and guarantees consistent sweep behavior across YAML, TTML,
 * and Enhanced LRC sources.
 *
 * @see YamlLyricsParser
 * @see TtmlLyricsParser
 * @see LrcLyricsParser
 */
package com.quandot.musicplayer.core.database.lyrics

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricWord

// ═══ Constants ═══
private const val MIN_TRAILING_WORD_DURATION_MS = 160L
private const val TARGET_TRAILING_WORD_DURATION_MS = 220L
private const val MIN_BURST_WORDS = 3
private const val BURST_WORD_THRESHOLD_MS = 65L
private const val STALL_PRECEDING_WORD_MS = 600L
private const val NATURAL_STALL_KEEP_MS = 300L
private const val TARGET_BURST_WORD_MS = 180L
private const val MAX_EXPANDED_BURST_SPAN_MS = 3_500L

// ═══ Sanitizer ═══
internal object WordTimingSanitizer {

    /**
     * Repairs degenerate word timings for a single lyric line without encroaching on [nextLineStartMs].
     *
     * Returns the sanitized word list alongside the (possibly extended) effective line end timestamp.
     */
    fun sanitize(
        words: List<LyricWord>,
        lineEndMs: Long,
        nextLineStartMs: Long?,
    ): Pair<List<LyricWord>, Long> {
        if (words.isEmpty() || words.none { it.startMs > 0L }) return words to lineEndMs
        val out = words.toMutableList()
        var effectiveLineEndMs = lineEndMs

        // 1. Split identical startMs word groups that already span a positive window
        splitDuplicateStartRuns(out)

        // 2. Decompress forced-alignment bursts (>= 3 consecutive words averaging < 65ms)
        var i = 0
        while (i <= out.size - MIN_BURST_WORDS) {
            if ((out[i].endMs - out[i].startMs) >= BURST_WORD_THRESHOLD_MS) {
                i++
                continue
            }
            var j = i
            while (j + 1 < out.size && (out[j + 1].endMs - out[j + 1].startMs) < BURST_WORD_THRESHOLD_MS) {
                j++
            }
            val burstCount = j - i + 1
            if (burstCount >= MIN_BURST_WORDS) {
                val prev = if (i > 0) out[i - 1] else null
                val prevDur = if (prev != null) prev.endMs - prev.startMs else 0L
                if (prev != null && prevDur >= STALL_PRECEDING_WORD_MS) {
                    // Case A: Borrow excess time from the preceding stalled word
                    val prevNewEnd = prev.startMs + NATURAL_STALL_KEEP_MS
                    val burstEnd = out[j].endMs
                    if (burstEnd > prevNewEnd) {
                        out[i - 1] = prev.copy(endMs = prevNewEnd)
                        redistributeRangeByCharWeight(out, i, j, prevNewEnd, burstEnd)
                    }
                } else {
                    // Case B: Whole-line or leading burst — expand forward into available trailing gap
                    val burstStart = out[i].startMs
                    val desiredSpan = (burstCount * TARGET_BURST_WORD_MS)
                        .coerceAtMost(MAX_EXPANDED_BURST_SPAN_MS)
                    val desiredEnd = burstStart + desiredSpan
                    val availableEnd = when {
                        j < out.lastIndex -> out[j + 1].startMs
                        nextLineStartMs != null && nextLineStartMs > burstStart -> nextLineStartMs
                        nextLineStartMs == null -> desiredEnd
                        else -> maxOf(effectiveLineEndMs, out[j].endMs)
                    }
                    val targetEnd = minOf(desiredEnd, availableEnd)
                    if (targetEnd > out[j].endMs) {
                        redistributeRangeByCharWeight(out, i, j, burstStart, targetEnd)
                        if (j == out.lastIndex) {
                            effectiveLineEndMs = maxOf(effectiveLineEndMs, targetEnd)
                        }
                    }
                }
            }
            i = j + 1
        }

        // 3. Give zero/near-zero trailing words a natural sweep window without encroaching on the next line
        val last = out.last()
        if ((last.endMs - last.startMs) < MIN_TRAILING_WORD_DURATION_MS) {
            val desiredEnd = last.startMs + TARGET_TRAILING_WORD_DURATION_MS
            val clampedEnd = when {
                nextLineStartMs != null && nextLineStartMs > last.startMs -> minOf(desiredEnd, nextLineStartMs)
                nextLineStartMs == null -> desiredEnd
                else -> last.endMs
            }
            if (clampedEnd > last.endMs) {
                val oldEnd = last.endMs
                var groupStartIdx = out.lastIndex
                for (k in out.lastIndex downTo 0) {
                    if (k == out.lastIndex || (out[k].endMs == oldEnd && out[k].startMs == last.startMs)) {
                        out[k] = out[k].copy(endMs = clampedEnd)
                        groupStartIdx = k
                    } else {
                        break
                    }
                }
                if (groupStartIdx < out.lastIndex) {
                    redistributeRangeByCharWeight(out, groupStartIdx, out.lastIndex, last.startMs, clampedEnd)
                }
                effectiveLineEndMs = maxOf(effectiveLineEndMs, clampedEnd)
            }
        }

        return out to effectiveLineEndMs
    }

    // ═══ Private Helpers ═══

    private fun splitDuplicateStartRuns(words: MutableList<LyricWord>) {
        var idx = 0
        while (idx < words.size) {
            var endIdx = idx
            while (endIdx + 1 < words.size && words[endIdx + 1].startMs == words[idx].startMs) {
                endIdx++
            }
            if (endIdx > idx && words[endIdx].endMs > words[idx].startMs) {
                redistributeRangeByCharWeight(words, idx, endIdx, words[idx].startMs, words[endIdx].endMs)
            }
            idx = endIdx + 1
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
