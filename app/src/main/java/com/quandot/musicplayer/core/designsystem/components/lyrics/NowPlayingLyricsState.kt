/** NowPlayingLyricsState — State models, active line calculations, and scroll timing constants for lyrics panels. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import androidx.compose.runtime.Immutable

import com.quandot.musicplayer.core.model.LyricLine

// ═══ Scroll & Timing Constants ═══
internal const val SYNC_ANTICIPATION_MS: Long = 160L
internal const val ACTIVE_LINE_CENTER_FRACTION: Float = 0.36f
internal const val SMOOTH_SCROLL_DURATION_MS: Int = 300
internal const val FAR_JUMP_LINE_THRESHOLD: Int = 8
internal const val LONG_LYRIC_GAP_THRESHOLD_MS: Long = 8_000L
internal const val AUTO_CLEAR_HIGHLIGHT_DELAY_MS: Long = 2_000L
private const val MIN_ESTIMATED_VOCAL_DURATION_MS: Long = 3_500L
private const val MAX_ESTIMATED_VOCAL_DURATION_MS: Long = 9_500L
private const val MIN_ESTIMATED_LAST_WORD_DURATION_MS: Long = 2_500L
private const val MAX_ESTIMATED_LAST_WORD_DURATION_MS: Long = 5_500L
private const val MAX_EXPLICIT_TRAILING_LINE_DURATION_MS: Long = 12_000L
private const val LATIN_CHAR_VOCAL_MS: Long = 180L
private const val CJK_CHAR_VOCAL_MS: Long = 500L
private const val SIMULTANEOUS_LINE_START_WINDOW_MS: Long = 350L
private const val WORD_SYNC_RELEASE_GRACE_MS: Long = 450L
internal const val INTERLUDE_MIN_GAP_MS: Long = 5_000L
internal const val INTERLUDE_EXIT_FADE_MS: Long = 350L

// ═══ Effective Word-Span Boundaries ═══

/**
 * Resolves the effective vocal start timestamp for [line], preferring the first word start
 * when [isWordSynced] and valid word timings exist.
 */
internal fun resolveEffectiveLineStartMs(line: LyricLine, isWordSynced: Boolean): Long {
    if (!isWordSynced || line.words.isEmpty()) return line.startMs
    val firstTimedWordStart = line.words.firstOrNull { word ->
        (word.endMs > word.startMs) && ((line.startMs <= 0L) || (word.startMs > 0L))
    }?.startMs ?: return line.startMs
    return maxOf(line.startMs, firstTimedWordStart)
}

/**
 * Resolves the effective vocal end timestamp for [line], preferring the latest word end
 * when [isWordSynced] and valid word timings exist so trailing words are never cut off early.
 */
internal fun resolveEffectiveLineEndMs(line: LyricLine, isWordSynced: Boolean): Long {
    if (!isWordSynced || line.words.isEmpty()) return line.endMs
    val maxWordEndMs = line.words.maxOf { it.endMs }
    val effectiveStartMs = resolveEffectiveLineStartMs(line, isWordSynced = true)
    return if (maxWordEndMs > effectiveStartMs) {
        maxWordEndMs
    } else {
        maxOf(line.endMs, maxWordEndMs)
    }
}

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

/**
 * Silent intro or musical break window `[startMs, endMs)` rendered as 3 Apple Music-style
 * countdown dots immediately above the next lyric line.
 */
@Immutable
internal data class InterludeGap(
    val startMs: Long,
    val endMs: Long,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(1L)
}

/**
 * Computes all intro and interlude countdown windows (`>= [minGapMs]`), keyed by the index of
 * the upcoming lyric line. Uses resolved vocal end times so active or backing vocals never
 * trigger premature dots.
 */
internal fun computeInterludeGaps(
    lines: List<LyricLine>,
    isWordSynced: Boolean,
    minGapMs: Long = INTERLUDE_MIN_GAP_MS,
): Map<Int, InterludeGap> {
    if (lines.isEmpty()) return emptyMap()
    var result: HashMap<Int, InterludeGap>? = null
    var maxPrevVocalEndMs = 0L

    for (i in lines.indices) {
        val line = lines[i]
        if (line.text.isBlank()) continue
        val effectiveStartMs = resolveEffectiveLineStartMs(line, isWordSynced)
        if (i == 0) {
            if (effectiveStartMs >= minGapMs) {
                result = HashMap<Int, InterludeGap>(4).apply {
                    put(0, InterludeGap(startMs = 0L, endMs = effectiveStartMs))
                }
            }
        } else {
            val gapMs = effectiveStartMs - maxPrevVocalEndMs
            if (gapMs >= minGapMs) {
                val map = result ?: HashMap<Int, InterludeGap>(4).also { result = it }
                map[i] = InterludeGap(startMs = maxPrevVocalEndMs, endMs = effectiveStartMs)
            }
        }
        val nextStartMs = findNextDistinctStartMs(lines, i, isWordSynced)
        val vocalEndMs = if (isWordSynced) {
            resolveWordSyncedVocalEndMs(line, nextStartMs)
        } else {
            resolveLineSyncedVocalEndMs(line, nextStartMs)
        }
        if (vocalEndMs > maxPrevVocalEndMs) {
            maxPrevVocalEndMs = vocalEndMs
        }
    }
    return result ?: emptyMap()
}

// ═══ Active Lyric Resolution Algorithm ═══

/**
 * Sorted transition boundary index providing `[validFromMs, validUntilMs)` validity windows
 * so VSync lyric clock collectors skip redundant `resolveActiveLyricState` calls between edges.
 */
internal class LyricStateTransitionIndex(private val boundariesMs: LongArray) {
    fun fillWindow(positionMs: Long, outWindow: LongArray) {
        if (boundariesMs.isEmpty()) {
            outWindow[0] = Long.MIN_VALUE
            outWindow[1] = Long.MAX_VALUE
            return
        }
        var low = 0
        var high = boundariesMs.lastIndex
        var floorIdx = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (boundariesMs[mid] <= positionMs) {
                floorIdx = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        outWindow[0] = if (floorIdx >= 0) boundariesMs[floorIdx] else Long.MIN_VALUE
        val nextIdx = floorIdx + 1
        outWindow[1] = if (nextIdx in boundariesMs.indices) boundariesMs[nextIdx] else Long.MAX_VALUE
    }
}

internal fun buildLyricStateTransitionIndex(
    lines: List<LyricLine>,
    blankTimestampsMs: List<Long> = emptyList(),
    anticipationMs: Long = 0L,
    isWordSynced: Boolean = true,
): LyricStateTransitionIndex {
    if (lines.isEmpty()) return LyricStateTransitionIndex(LongArray(0))
    val n = lines.size
    val raw = ArrayList<Long>((n * 7) + blankTimestampsMs.size + 8)
    val seenClusters = HashSet<Long>()
    for (i in 0 until n) {
        val line = lines[i]
        val effectiveStartMs = resolveEffectiveLineStartMs(line, isWordSynced)
        val effectiveEndMs = resolveEffectiveLineEndMs(line, isWordSynced)
        val nextStartMs = findNextDistinctStartMs(lines, i, isWordSynced)
        raw.add(effectiveStartMs - anticipationMs)
        raw.add(effectiveStartMs)
        raw.add(effectiveEndMs + 1L)
        raw.add(effectiveStartMs + 60_000L + 1L)
        if (isWordSynced) {
            raw.add(resolveWordSyncedActiveLimitMs(line, nextStartMs) + 1L)
            raw.add(resolveWordSyncedVocalEndMs(line, nextStartMs) + AUTO_CLEAR_HIGHLIGHT_DELAY_MS)
        } else {
            raw.add(resolveLineSyncedVocalEndMs(line, nextStartMs) + AUTO_CLEAR_HIGHLIGHT_DELAY_MS)
        }
        val cluster = findParallelClusterIndices(lines, i, isWordSynced)
        if (cluster.size >= 2) {
            appendClusterTransitionBoundaries(lines, cluster, isWordSynced, seenClusters, raw)
            continue
        }
        if (!isWordSynced) {
            appendNestedOverlapAutoClearBoundaries(lines, i, effectiveStartMs - anticipationMs, effectiveEndMs, nextStartMs, raw)
        }
    }
    for (blankTs in blankTimestampsMs) {
        raw.add(blankTs)
        raw.add(blankTs + 1L)
    }

    raw.sort()
    val unique = LongArray(raw.size)
    var count = 0
    for (ts in raw) {
        if ((count == 0) || (unique[count - 1] != ts)) {
            unique[count++] = ts
        }
    }
    return LyricStateTransitionIndex(if (count == unique.size) unique else unique.copyOf(count))
}

private fun appendClusterTransitionBoundaries(
    lines: List<LyricLine>,
    cluster: List<Int>,
    isWordSynced: Boolean,
    seenClusters: HashSet<Long>,
    out: ArrayList<Long>,
) {
    val clusterKey = (cluster.first().toLong() shl 32) or (cluster.last().toLong() and 0xFFFF_FFFFL)
    if (!seenClusters.add(clusterKey)) return
    val clusterNextStartMs = findNextStartAfterCluster(lines, cluster, isWordSynced)
    for (idx in cluster) {
        val cLine = lines[idx]
        out.add(resolveEffectiveLineEndMs(cLine, isWordSynced) + 1L)
        if (isWordSynced) {
            out.add(resolveWordSyncedActiveLimitMs(cLine, clusterNextStartMs) + 1L)
            out.add(resolveWordSyncedVocalEndMs(cLine, clusterNextStartMs) + AUTO_CLEAR_HIGHLIGHT_DELAY_MS)
        } else {
            out.add(resolveLineSyncedVocalEndMs(cLine, clusterNextStartMs) + AUTO_CLEAR_HIGHLIGHT_DELAY_MS)
        }
    }
}

private fun appendNestedOverlapAutoClearBoundaries(
    lines: List<LyricLine>,
    anchorIdx: Int,
    minAnchorPosMs: Long,
    anchorEndMs: Long,
    anchorNextStartMs: Long?,
    out: ArrayList<Long>,
) {
    val anchorLine = lines[anchorIdx]
    for (j in (anchorIdx - 1) downTo 0) {
        val prev = lines[j]
        if ((minAnchorPosMs - prev.startMs) > 60_000L) break
        if (prev.text.isBlank()) continue
        if (isSimultaneousOrNestedOverlap(prev, anchorLine) && (prev.endMs > anchorEndMs)) {
            out.add(resolveLineSyncedVocalEndMs(prev, anchorNextStartMs) + AUTO_CLEAR_HIGHLIGHT_DELAY_MS)
        }
    }
}

/** Resolves the currently active lyric line indices given playhead [positionMs] and anticipation lead time. */
internal fun resolveActiveLyricState(
    lines: List<LyricLine>,
    positionMs: Long,
    blankTimestampsMs: List<Long> = emptyList(),
    anticipationMs: Long = 0L,
    isWordSynced: Boolean = true,
): ActiveLyricState {
    if (lines.isEmpty()) return ActiveLyricState(highlightIndex = -1, anchorIndex = -1)
    val anchorPosMs = positionMs + anticipationMs
    val anchor = findAnchorIndex(lines, anchorPosMs, isWordSynced)
    if (anchor < 0) return ActiveLyricState(highlightIndex = -1, anchorIndex = -1)

    if (!isWordSynced) {
        return resolveLineSyncedState(lines, anchor, positionMs, anchorPosMs, blankTimestampsMs)
    }

    val parallelCluster = findParallelClusterIndices(lines, anchor, isWordSynced = true)
    if (parallelCluster.size >= 2) {
        return resolveParallelWordSyncedCluster(
            lines = lines,
            cluster = parallelCluster,
            anchor = anchor,
            positionMs = positionMs,
            anchorPosMs = anchorPosMs,
            blankTimestampsMs = blankTimestampsMs,
        )
    }

    val nextFutureStartMs = findNextDistinctStartMs(lines, anchor, isWordSynced = true)
    var singleActive = -1
    var multiActive: LinkedHashSet<Int>? = null
    for (i in anchor downTo 0) {
        val line = lines[i]
        val effectiveStartMs = resolveEffectiveLineStartMs(line, isWordSynced = true)
        if ((positionMs - effectiveStartMs) > 60_000L) break
        if (line.text.isBlank()) continue
        val lineNextStartMs = if (i == anchor) nextFutureStartMs else findNextDistinctStartMs(lines, i, isWordSynced = true)
        val effectiveEndMs = resolveWordSyncedActiveLimitMs(line, lineNextStartMs)
        val isLineActive = if (effectiveEndMs > effectiveStartMs) {
            (positionMs <= effectiveEndMs) && ((positionMs >= effectiveStartMs) || (anchorPosMs >= effectiveStartMs))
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

    val heldIndex = resolveHeldLineIndex(lines, anchor, positionMs, isWordSynced = true)
    if ((heldIndex < 0) || hasBlankBreakBetween(blankTimestampsMs, resolveEffectiveLineStartMs(lines[heldIndex], isWordSynced = true), positionMs)) {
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

private fun findParallelClusterIndices(
    lines: List<LyricLine>,
    anchor: Int,
    isWordSynced: Boolean,
): List<Int> {
    if (anchor !in lines.indices) return emptyList()
    val anchorLine = lines[anchor]
    if (anchorLine.text.isBlank()) return emptyList()
    val anchorStartMs = resolveEffectiveLineStartMs(anchorLine, isWordSynced)

    var firstIdx = anchor
    var minStartMs = anchorStartMs
    for (i in (anchor - 1) downTo 0) {
        val candidate = lines[i]
        if (candidate.text.isBlank()) continue
        val candStartMs = resolveEffectiveLineStartMs(candidate, isWordSynced)
        if ((anchorStartMs - candStartMs) > SIMULTANEOUS_LINE_START_WINDOW_MS) break
        firstIdx = i
        if (candStartMs < minStartMs) minStartMs = candStartMs
    }

    var lastIdx = anchor
    for (i in (anchor + 1) until lines.size) {
        val candidate = lines[i]
        if (candidate.text.isBlank()) continue
        val candStartMs = resolveEffectiveLineStartMs(candidate, isWordSynced)
        if ((candStartMs - minStartMs) > SIMULTANEOUS_LINE_START_WINDOW_MS) break
        lastIdx = i
    }

    if (lastIdx <= firstIdx) return emptyList()
    val cluster = ArrayList<Int>(lastIdx - firstIdx + 1)
    for (i in firstIdx..lastIdx) {
        if (lines[i].text.isNotBlank()) cluster.add(i)
    }
    if (cluster.size < 2) return emptyList()

    var maxEndMs = Long.MIN_VALUE
    var hasOverlap = false
    for (idx in cluster) {
        val line = lines[idx]
        val lineStartMs = resolveEffectiveLineStartMs(line, isWordSynced)
        val lineEndMs = resolveEffectiveLineEndMs(line, isWordSynced)
        if ((maxEndMs != Long.MIN_VALUE) && (maxEndMs > lineStartMs)) {
            hasOverlap = true
            break
        }
        if (lineEndMs > maxEndMs) maxEndMs = lineEndMs
    }
    return if (hasOverlap) cluster else emptyList()
}

private fun findNextStartAfterCluster(
    lines: List<LyricLine>,
    cluster: List<Int>,
    isWordSynced: Boolean,
): Long? {
    val maxClusterStartMs = cluster.maxOf { resolveEffectiveLineStartMs(lines[it], isWordSynced) }
    val searchFrom = cluster.last() + 1
    for (i in searchFrom until lines.size) {
        val candidateStartMs = resolveEffectiveLineStartMs(lines[i], isWordSynced)
        if (candidateStartMs > maxClusterStartMs) return candidateStartMs
    }
    return null
}

private fun resolveParallelWordSyncedCluster(
    lines: List<LyricLine>,
    cluster: List<Int>,
    anchor: Int,
    positionMs: Long,
    anchorPosMs: Long,
    blankTimestampsMs: List<Long>,
): ActiveLyricState {
    val clusterNextStartMs = findNextStartAfterCluster(lines, cluster, isWordSynced = true)
    var clusterStartMs = Long.MAX_VALUE
    var clusterEndMs = Long.MIN_VALUE
    var primaryIdx = cluster.first()
    var primaryEndMs = Long.MIN_VALUE

    for (idx in cluster) {
        val line = lines[idx]
        val lineStartMs = resolveEffectiveLineStartMs(line, isWordSynced = true)
        if (lineStartMs < clusterStartMs) clusterStartMs = lineStartMs
        val effectiveEndMs = resolveWordSyncedActiveLimitMs(line, clusterNextStartMs)
        if (effectiveEndMs > clusterEndMs) clusterEndMs = effectiveEndMs
        val isBetterPrimary = when {
            effectiveEndMs > primaryEndMs -> true
            effectiveEndMs < primaryEndMs -> false
            !line.isBackgroundVocal && lines[primaryIdx].isBackgroundVocal -> true
            line.isBackgroundVocal && !lines[primaryIdx].isBackgroundVocal -> false
            else -> line.words.size > lines[primaryIdx].words.size
        }
        if (isBetterPrimary) {
            primaryIdx = idx
            primaryEndMs = effectiveEndMs
        }
    }

    val clusterSet = cluster.toSet()
    val isClusterActive = if (clusterEndMs > clusterStartMs) {
        (positionMs <= clusterEndMs) && ((positionMs >= clusterStartMs) || (anchorPosMs >= clusterStartMs))
    } else {
        true
    }
    if (isClusterActive) {
        return ActiveLyricState(
            highlightIndex = primaryIdx,
            anchorIndex = anchor,
            activeIndices = clusterSet,
        )
    }

    val primaryLine = lines[primaryIdx]
    if (hasBlankBreakBetween(blankTimestampsMs, resolveEffectiveLineStartMs(primaryLine, isWordSynced = true), positionMs) ||
        shouldAutoClearWordSyncedHighlight(primaryLine, clusterNextStartMs, positionMs)
    ) {
        return ActiveLyricState(highlightIndex = -1, anchorIndex = anchor, activeIndices = emptySet())
    }
    return ActiveLyricState(
        highlightIndex = primaryIdx,
        anchorIndex = anchor,
        activeIndices = clusterSet,
    )
}

private fun findAnchorIndex(
    lines: List<LyricLine>,
    anchorPosMs: Long,
    isWordSynced: Boolean,
): Int {
    if (!isWordSynced) {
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
    var anchor = -1
    for (i in lines.indices) {
        val line = lines[i]
        if (resolveEffectiveLineStartMs(line, isWordSynced = true) <= anchorPosMs) {
            anchor = i
        } else if (line.startMs > anchorPosMs) {
            break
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
    val nextStartMs = findNextDistinctStartMs(lines, anchor, isWordSynced = false)

    val parallelCluster = findParallelClusterIndices(lines, anchor, isWordSynced = false)
    if (parallelCluster.size >= 2) {
        val clusterNextStartMs = findNextStartAfterCluster(lines, parallelCluster, isWordSynced = false)
        var clusterStartMs = Long.MAX_VALUE
        var clusterEndMs = Long.MIN_VALUE
        var primaryIdx = parallelCluster.first()
        for (idx in parallelCluster) {
            val line = lines[idx]
            if (line.startMs < clusterStartMs) clusterStartMs = line.startMs
            if (line.endMs > clusterEndMs) {
                clusterEndMs = line.endMs
                primaryIdx = idx
            }
        }
        val clusterSet = parallelCluster.toSet()
        val isClusterActive = if (clusterEndMs > clusterStartMs) {
            (positionMs <= clusterEndMs) && ((positionMs >= clusterStartMs) || (anchorPosMs >= clusterStartMs))
        } else {
            true
        }
        if (isClusterActive) {
            return ActiveLyricState(
                highlightIndex = primaryIdx,
                anchorIndex = anchor,
                activeIndices = clusterSet,
            )
        }
        val primaryLine = lines[primaryIdx]
        if (shouldAutoClearLineSyncedHighlight(primaryLine, clusterNextStartMs, positionMs)) {
            return ActiveLyricState(highlightIndex = -1, anchorIndex = anchor, activeIndices = emptySet())
        }
        return ActiveLyricState(
            highlightIndex = primaryIdx,
            anchorIndex = anchor,
            activeIndices = clusterSet,
        )
    }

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

private fun findNextDistinctStartMs(
    lines: List<LyricLine>,
    fromIndex: Int,
    isWordSynced: Boolean,
): Long? {
    val currentStartMs = resolveEffectiveLineStartMs(lines[fromIndex], isWordSynced)
    for (i in (fromIndex + 1) until lines.size) {
        val candidateStartMs = resolveEffectiveLineStartMs(lines[i], isWordSynced)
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
    val effectiveStartMs = resolveEffectiveLineStartMs(line, isWordSynced = true)
    val vocalEndMs = resolveWordSyncedVocalEndMs(line, nextStartMs)
    if (line.words.isEmpty()) {
        return if ((vocalEndMs > effectiveStartMs) && (vocalEndMs < line.endMs)) vocalEndMs else line.endMs
    }
    val maxWordEndMs = line.words.maxOf { it.endMs }
    if (maxWordEndMs <= effectiveStartMs) return line.endMs
    if ((vocalEndMs > effectiveStartMs) && (vocalEndMs < maxWordEndMs)) {
        return vocalEndMs
    }
    val releaseCapMs = maxWordEndMs + WORD_SYNC_RELEASE_GRACE_MS
    val extendedEndMs = maxOf(maxWordEndMs, line.endMs)
    return minOf(extendedEndMs, releaseCapMs)
}

private fun resolveLineSyncedVocalEndMs(line: LyricLine, nextStartMs: Long?): Long {
    if (nextStartMs != null) {
        if ((line.endMs > line.startMs) && (line.endMs < nextStartMs)) return line.endMs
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
    in 0x3040..0x30FF -> true
    in 0x3400..0x4DBF -> true
    in 0x4E00..0x9FFF -> true
    in 0xAC00..0xD7AF -> true
    else -> false
}

private fun resolveHeldLineIndex(
    lines: List<LyricLine>,
    anchor: Int,
    positionMs: Long,
    isWordSynced: Boolean,
): Int {
    val anchorLine = lines[anchor]
    if (anchorLine.text.isBlank()) return -1
    if (!anchorLine.isBackgroundVocal) return anchor

    var bestIndex = anchor
    var bestEndMs = resolveEffectiveLineEndMs(anchorLine, isWordSynced)
    for (i in (anchor - 1) downTo 0) {
        val candidate = lines[i]
        val cStartMs = resolveEffectiveLineStartMs(candidate, isWordSynced)
        val cEndMs = resolveEffectiveLineEndMs(candidate, isWordSynced)
        if ((positionMs - cStartMs) > 60_000L) break
        if (candidate.text.isBlank()) break
        if (!candidate.isBackgroundVocal && (cEndMs >= bestEndMs)) {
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
