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
 * Evaluates each line independently across `[startMs, endMs]` so overlapping lines finish word-by-word
 * sweeps smoothly even after subsequent lines begin. Once all active windows expire, retains highlight on
 * the most recent vocal line across non-blank pauses unless an explicit empty/blank lyric line break occurs
 * in [lines] or [blankTimestampsMs].
 */
internal fun resolveActiveLyricState(
    lines: List<LyricLine>,
    positionMs: Long,
    blankTimestampsMs: List<Long> = emptyList(),
    anticipationMs: Long = 0L,
): ActiveLyricState {
    if (lines.isEmpty()) return ActiveLyricState(highlightIndex = -1, anchorIndex = -1)
    val anchorPosMs = positionMs + anticipationMs
    var low = 0
    var high = lines.lastIndex
    var anchor = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val ts = lines[mid].startMs
        if (ts <= anchorPosMs) {
            anchor = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    if (anchor < 0) return ActiveLyricState(highlightIndex = -1, anchorIndex = -1)

    var singleActive = -1
    var multiActive: LinkedHashSet<Int>? = null
    for (i in anchor downTo 0) {
        val (startMs, endMs, text) = lines[i]
        if ((positionMs - startMs) > 60_000L) break
        if (text.isBlank()) continue
        val isLineActive = if (endMs > startMs) {
            (positionMs <= endMs) && ((positionMs >= startMs) || (anchorPosMs >= startMs))
        } else {
            i == anchor
        }
        if (isLineActive) {
            if (singleActive < 0) {
                singleActive = i
            } else {
                val set = multiActive ?: LinkedHashSet<Int>(4).apply { add(singleActive) }
                set.add(i)
                multiActive = set
            }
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
    return ActiveLyricState(
        highlightIndex = heldIndex,
        anchorIndex = anchor,
        activeIndices = setOf(heldIndex),
    )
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
