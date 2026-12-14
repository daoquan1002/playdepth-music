/**
 * NowPlayingLyricsState — State models, active line calculations, and scroll timing constants for lyrics panels.
 *
 * @remarks
 * Calculates real-time active lyric lines ([resolveActiveLyricState]) taking into account lead time anticipation
 * ([SYNC_ANTICIPATION_MS]), per-song delay offsets, and overlapping line windows.
 *
 * @see NowPlayingLyricsPanel
 * @see LyricLine
 */
package com.quandot.musicplayer.core.designsystem.components.lyrics

// External SDK / Jetpack / third-party libraries
import androidx.compose.runtime.Immutable

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricLine

// ═══ Scroll & Timing Constants ═══
internal const val SYNC_ANTICIPATION_MS: Long = 160L
internal const val ACTIVE_LINE_CENTER_FRACTION: Float = 0.36f
internal const val SMOOTH_SCROLL_DURATION_MS: Int = 300
internal const val FAR_JUMP_LINE_THRESHOLD: Int = 8
internal const val LONG_LYRIC_GAP_THRESHOLD_MS: Long = 8_000L
internal const val AUTO_CLEAR_HIGHLIGHT_DELAY_MS: Long = 3_000L
private const val MIN_ESTIMATED_VOCAL_DURATION_MS: Long = 3_500L
private const val MAX_ESTIMATED_VOCAL_DURATION_MS: Long = 9_500L
private const val MIN_ESTIMATED_LAST_WORD_DURATION_MS: Long = 2_500L
private const val MAX_ESTIMATED_LAST_WORD_DURATION_MS: Long = 5_500L
private const val MAX_EXPLICIT_TRAILING_LINE_DURATION_MS: Long = 12_000L
private const val LATIN_CHAR_VOCAL_MS: Long = 180L
private const val CJK_CHAR_VOCAL_MS: Long = 500L
private const val SIMULTANEOUS_LINE_START_WINDOW_MS: Long = 350L

// ═══ State Models ═══

/**
 * High-level state of the lyrics panel view.
 */
internal enum class LyricsPanelState {
    LOADING,
    INSTRUMENTAL,
    EMPTY,
    SYNCED,
    STATIC
}

/**
 * Immutable snapshot of active, highlighted, and anchored lyric line indices for synced scrolling.
 */
@Immutable
internal data class ActiveLyricState(
    val highlightIndex: Int,
    val anchorIndex: Int,
    val activeIndices: Set<Int> = emptySet(),
)

// ═══ Active Lyric Resolution Algorithm ═══

/**
 * Resolves the currently active lyric line indices given playhead [positionMs] and anticipation lead time.
 *
 * @remarks
 * Line-synced (`!isWordSynced`) lyrics advance strictly to the current `anchor` line like YouTube Music so
 * previous lines never remain highlighted across transitions or overlapping `endMs` bounds. Word-synced
 * (`isWordSynced`) lyrics evaluate `[startMs, endMs]` independently so overlapping vocals finish smoothly.
 * In both modes, when waiting for the next line exceeds [LONG_LYRIC_GAP_THRESHOLD_MS] (or after the final
 * line ends), highlights clear automatically after [AUTO_CLEAR_HIGHLIGHT_DELAY_MS].
 */
internal fun resolveActiveLyricState(
    lines: List<LyricLine>,
    positionMs: Long,
    blankTimestampsMs: List<Long> = emptyList(),
    anticipationMs: Long = 0L,
    isWordSynced: Boolean = true,
): ActiveLyricState {
    if (lines.isEmpty()) return ActiveLyricState(highlightIndex = -1, anchorIndex = -1)
    val anchorPosMs = positionMs + anticipationMs
    val anchor = findAnchorIndex(lines, anchorPosMs)
    if (anchor < 0) return ActiveLyricState(highlightIndex = -1, anchorIndex = -1)

    if (!isWordSynced) {
        return resolveLineSyncedState(lines, anchor, positionMs, anchorPosMs, blankTimestampsMs)
    }

    val nextFutureStartMs = findNextDistinctStartMs(lines, anchor)
    var singleActive = -1
    var multiActive: LinkedHashSet<Int>? = null
    for (i in anchor downTo 0) {
        val line = lines[i]
        if ((positionMs - line.startMs) > 60_000L) break
        if (line.text.isBlank()) continue
        val lineNextStartMs = if (i == anchor) nextFutureStartMs else findNextDistinctStartMs(lines, i)
        val effectiveEndMs = resolveWordSyncedActiveLimitMs(line, lineNextStartMs)
        val isLineActive = if (effectiveEndMs > line.startMs) {
            (positionMs <= effectiveEndMs) && ((positionMs >= line.startMs) || (anchorPosMs >= line.startMs))
        } else {
            i == anchor
        }
        if (!isLineActive) continue
        if (singleActive < 0) {
            singleActive = i
        } else {
            val set = multiActive ?: LinkedHashSet<Int>(4).apply { add(singleActive) }
            set.add(i)
            multiActive = set
        }
    }

    multiActive?.let {
        return ActiveLyricState(highlightIndex = singleActive, anchorIndex = anchor, activeIndices = it)
    }
    if (singleActive >= 0) {
        return ActiveLyricState(highlightIndex = singleActive, anchorIndex = anchor, activeIndices = setOf(singleActive))
    }

    val heldIndex = resolveHeldLineIndex(lines, anchor, positionMs)
    if ((heldIndex < 0) || hasBlankBreakBetween(blankTimestampsMs, lines[heldIndex].startMs, positionMs)) {
        return ActiveLyricState(highlightIndex = -1, anchorIndex = anchor, activeIndices = emptySet())
    }
    val heldLine = lines[heldIndex]
    if (shouldAutoClearWordSyncedHighlight(heldLine, nextFutureStartMs, positionMs)) {
        return ActiveLyricState(highlightIndex = -1, anchorIndex = anchor, activeIndices = emptySet())
    }
    return ActiveLyricState(
        highlightIndex = heldIndex,
        anchorIndex = anchor,
        activeIndices = setOf(heldIndex),
    )
}

private fun findAnchorIndex(lines: List<LyricLine>, anchorPosMs: Long): Int {
    var low = 0
    var high = lines.lastIndex
    var anchor = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (lines[mid].startMs <= anchorPosMs) {
            anchor = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return anchor
}

private fun resolveLineSyncedState(
    lines: List<LyricLine>,
    anchor: Int,
    positionMs: Long,
    anchorPosMs: Long,
    blankTimestampsMs: List<Long>,
): ActiveLyricState {
    val anchorLine = lines[anchor]
    if (anchorLine.text.isBlank() || hasBlankBreakBetween(blankTimestampsMs, anchorLine.startMs, positionMs)) {
        return ActiveLyricState(highlightIndex = -1, anchorIndex = anchor, activeIndices = emptySet())
    }
    val nextStartMs = findNextDistinctStartMs(lines, anchor)

    // Detect true simultaneous or nested vocal overlaps (e.g. Apple Music / LyricsPlus sustained
    // vocals where a companion line starts within 350ms of the lead or sits strictly nested inside
    // its [startMs, endMs] window). Sequential verse transitions with brief tail overlap stay
    // single-line like YouTube Music.
    val anchorStartMs = anchorLine.startMs
    var hasSimultaneousOrNestedOverlap = false
    for (i in (anchor - 1) downTo 0) {
        val prev = lines[i]
        if ((positionMs - prev.startMs) > 60_000L) break
        if (isSimultaneousOrNestedOverlap(prev, anchorLine)) {
            hasSimultaneousOrNestedOverlap = true
            break
        }
    }

    if (hasSimultaneousOrNestedOverlap) {
        var firstActive = -1
        var multiActive: LinkedHashSet<Int>? = null
        var latestEndedIdx = anchor
        var latestEndMs = anchorLine.endMs
        for (i in anchor downTo 0) {
            val line = lines[i]
            if ((positionMs - line.startMs) > 60_000L) break
            if (line.text.isBlank()) continue
            val isInCluster = (i == anchor) || isSimultaneousOrNestedOverlap(line, anchorLine)
            if (!isInCluster) continue
            if (line.endMs > latestEndMs) {
                latestEndMs = line.endMs
                latestEndedIdx = i
            }
            val isWithinWindow = if (line.endMs > line.startMs) {
                (positionMs <= line.endMs) && ((positionMs >= line.startMs) || (anchorPosMs >= line.startMs))
            } else {
                i == anchor
            }
            if (!isWithinWindow) continue
            if (firstActive < 0) {
                firstActive = i
            } else {
                val set = multiActive ?: LinkedHashSet<Int>(4).apply { add(firstActive) }
                set.add(i)
                multiActive = set
            }
        }
        multiActive?.let {
            return ActiveLyricState(highlightIndex = firstActive, anchorIndex = anchor, activeIndices = it)
        }
        if (firstActive >= 0) {
            return ActiveLyricState(highlightIndex = firstActive, anchorIndex = anchor, activeIndices = setOf(firstActive))
        }
        // All lines in the overlapping cluster have finished; clear highlight on long gaps, otherwise
        // hold the line that finished last until the next vocal starts.
        val heldLine = lines[latestEndedIdx]
        if (shouldAutoClearLineSyncedHighlight(heldLine, nextStartMs, positionMs)) {
            return ActiveLyricState(highlightIndex = -1, anchorIndex = anchor, activeIndices = emptySet())
        }
        return ActiveLyricState(
            highlightIndex = latestEndedIdx,
            anchorIndex = anchor,
            activeIndices = setOf(latestEndedIdx),
        )
    }

    if (shouldAutoClearLineSyncedHighlight(anchorLine, nextStartMs, positionMs)) {
        return ActiveLyricState(highlightIndex = -1, anchorIndex = anchor, activeIndices = emptySet())
    }

    var multiActive: LinkedHashSet<Int>? = null
    for (i in (anchor - 1) downTo 0) {
        val (cStartMs, _, cText) = lines[i]
        if (cStartMs != anchorStartMs) break
        if (cText.isBlank()) continue
        val set = multiActive ?: LinkedHashSet<Int>(2).apply { add(anchor) }
        set.add(i)
        multiActive = set
    }
    return ActiveLyricState(
        highlightIndex = anchor,
        anchorIndex = anchor,
        activeIndices = multiActive ?: setOf(anchor),
    )
}

private fun isSimultaneousOrNestedOverlap(prev: LyricLine, anchor: LyricLine): Boolean {
    if (prev.endMs <= anchor.startMs) return false
    val nearSimultaneousStart = (anchor.startMs - prev.startMs) <= SIMULTANEOUS_LINE_START_WINDOW_MS
    val strictlyNested = (anchor.endMs > anchor.startMs) && (anchor.endMs <= prev.endMs)
    return nearSimultaneousStart || strictlyNested
}

private fun findNextDistinctStartMs(lines: List<LyricLine>, fromIndex: Int): Long? {
    val currentStartMs = lines[fromIndex].startMs
    for (i in (fromIndex + 1) until lines.size) {
        val candidateStartMs = lines[i].startMs
        if (candidateStartMs > currentStartMs) return candidateStartMs
    }
    return null
}

private fun resolveWordSyncedVocalEndMs(line: LyricLine, nextStartMs: Long?): Long {
    if (line.words.isEmpty()) return resolveLineSyncedVocalEndMs(line, nextStartMs)
    var maxWordStart = Long.MIN_VALUE
    var maxWordEnd = Long.MIN_VALUE
    var lastWordText = ""
    for ((wStartMs, wEndMs, wText) in line.words) {
        if (wStartMs >= maxWordStart) {
            maxWordStart = wStartMs
            lastWordText = wText
        }
        if (wEndMs > maxWordEnd) maxWordEnd = wEndMs
    }
    // Enhanced LRC without a trailing end tag stretches the final word to nextStartMs or trackDurationMs;
    // preserve realistic singing duration for the held final word instead of cutting off at maxWordStart.
    if ((nextStartMs != null) && (maxWordEnd >= nextStartMs) && ((nextStartMs - maxWordStart) > LONG_LYRIC_GAP_THRESHOLD_MS)) {
        val estLastWordMs = estimateTextVocalDurationMs(
            text = lastWordText,
            minMs = MIN_ESTIMATED_LAST_WORD_DURATION_MS,
            maxMs = MAX_ESTIMATED_LAST_WORD_DURATION_MS,
        )
        return (maxWordStart + estLastWordMs).coerceAtMost(nextStartMs)
    }
    if ((nextStartMs != null) && (line.endMs < nextStartMs)) {
        return maxOf(line.endMs, maxWordEnd)
    }
    if ((nextStartMs == null) && (line.endMs > line.startMs) && (line.endMs < (maxWordStart + MAX_EXPLICIT_TRAILING_LINE_DURATION_MS))) {
        return maxOf(line.endMs, maxWordEnd)
    }
    if ((nextStartMs == null) && ((maxWordEnd - maxWordStart) > MAX_EXPLICIT_TRAILING_LINE_DURATION_MS)) {
        val estLastWordMs = estimateTextVocalDurationMs(
            text = lastWordText,
            minMs = MIN_ESTIMATED_LAST_WORD_DURATION_MS,
            maxMs = MAX_ESTIMATED_LAST_WORD_DURATION_MS,
        )
        return (maxWordStart + estLastWordMs).coerceAtMost(maxWordEnd)
    }
    return maxWordEnd
}

private fun resolveWordSyncedActiveLimitMs(line: LyricLine, nextStartMs: Long?): Long {
    val vocalEndMs = resolveWordSyncedVocalEndMs(line, nextStartMs)
    return if ((vocalEndMs > line.startMs) && (vocalEndMs < line.endMs)) vocalEndMs else line.endMs
}

private fun resolveLineSyncedVocalEndMs(line: LyricLine, nextStartMs: Long?): Long {
    if (nextStartMs != null) {
        if ((line.endMs > line.startMs) && (line.endMs < nextStartMs)) return line.endMs
        // Standard LRC sets endMs = nextStartMs; estimate singing duration so slow lines never clear mid-vocal.
        val estEndMs = line.startMs + estimateTextVocalDurationMs(
            text = line.text,
            minMs = MIN_ESTIMATED_VOCAL_DURATION_MS,
            maxMs = MAX_ESTIMATED_VOCAL_DURATION_MS,
        )
        return estEndMs.coerceAtMost(nextStartMs)
    }
    if (line.endMs > line.startMs) {
        if ((line.endMs - line.startMs) <= MAX_EXPLICIT_TRAILING_LINE_DURATION_MS) return line.endMs
        val estEndMs = line.startMs + estimateTextVocalDurationMs(
            text = line.text,
            minMs = MIN_ESTIMATED_VOCAL_DURATION_MS,
            maxMs = MAX_ESTIMATED_VOCAL_DURATION_MS,
        )
        return estEndMs.coerceAtMost(line.endMs)
    }
    return line.startMs + estimateTextVocalDurationMs(
        text = line.text,
        minMs = MIN_ESTIMATED_VOCAL_DURATION_MS,
        maxMs = MAX_ESTIMATED_VOCAL_DURATION_MS,
    )
}

private fun shouldAutoClearWordSyncedHighlight(
    line: LyricLine,
    nextStartMs: Long?,
    positionMs: Long,
): Boolean {
    val vocalEndMs = resolveWordSyncedVocalEndMs(line, nextStartMs)
    if (nextStartMs == null) return positionMs >= (vocalEndMs + AUTO_CLEAR_HIGHLIGHT_DELAY_MS)
    val gapMs = nextStartMs - vocalEndMs
    return (gapMs > LONG_LYRIC_GAP_THRESHOLD_MS) && (positionMs >= (vocalEndMs + AUTO_CLEAR_HIGHLIGHT_DELAY_MS))
}

private fun shouldAutoClearLineSyncedHighlight(
    line: LyricLine,
    nextStartMs: Long?,
    positionMs: Long,
): Boolean {
    val vocalEndMs = resolveLineSyncedVocalEndMs(line, nextStartMs)
    if (nextStartMs == null) return positionMs >= (vocalEndMs + AUTO_CLEAR_HIGHLIGHT_DELAY_MS)
    val gapMs = nextStartMs - vocalEndMs
    return (gapMs > LONG_LYRIC_GAP_THRESHOLD_MS) && (positionMs >= (vocalEndMs + AUTO_CLEAR_HIGHLIGHT_DELAY_MS))
}

private fun estimateTextVocalDurationMs(
    text: String,
    minMs: Long,
    maxMs: Long,
): Long {
    var estimatedMs = 0L
    for (ch in text.trim()) {
        estimatedMs += if (isCjkSyllableChar(ch)) CJK_CHAR_VOCAL_MS else LATIN_CHAR_VOCAL_MS
    }
    return estimatedMs.coerceIn(minMs, maxMs)
}

private fun isCjkSyllableChar(ch: Char): Boolean = when (ch.code) {
    in 0x3040..0x30FF -> true // Hiragana & Katakana
    in 0x3400..0x4DBF -> true // CJK Extension A
    in 0x4E00..0x9FFF -> true // CJK Unified Ideographs
    in 0xAC00..0xD7AF -> true // Hangul Syllables
    else -> false
}

@Suppress("DestructuringDeclarationWithTooManyEntries")
private fun resolveHeldLineIndex(
    lines: List<LyricLine>,
    anchor: Int,
    positionMs: Long,
): Int {
    val anchorLine = lines[anchor]
    if (anchorLine.text.isBlank()) return -1
    if (!anchorLine.isBackgroundVocal) return anchor

    var bestIndex = anchor
    var bestEndMs = anchorLine.endMs
    for (i in (anchor - 1) downTo 0) {
        val (cStartMs, cEndMs, cText, _, _, cIsBg) = lines[i]
        if ((positionMs - cStartMs) > 60_000L) break
        if (cText.isBlank()) break
        if (!cIsBg && (cEndMs >= bestEndMs)) {
            bestIndex = i
            bestEndMs = cEndMs
        }
    }
    return bestIndex
}

private fun hasBlankBreakBetween(
    blankTimestampsMs: List<Long>,
    afterStartMs: Long,
    upToPositionMs: Long,
): Boolean {
    if (blankTimestampsMs.isEmpty()) return false
    var low = 0
    var high = blankTimestampsMs.lastIndex
    var candidate = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (blankTimestampsMs[mid] <= upToPositionMs) {
            candidate = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return (candidate >= 0) && (blankTimestampsMs[candidate] > afterStartMs)
}
