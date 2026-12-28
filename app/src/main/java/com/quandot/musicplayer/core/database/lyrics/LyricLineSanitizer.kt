/** LyricLineSanitizer — Exact-duplicate lyric line removal and Apple Music-style tie-break sorting. */
package com.quandot.musicplayer.core.database.lyrics

import kotlin.math.abs

import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricWord

// ═══ Constants ═══
private const val DUPLICATE_WORD_TIMING_TOLERANCE_MS = 25L
private const val DUPLICATE_LINE_START_TOLERANCE_MS = 80L
private const val MIN_WORD_ANCHOR_MATCH_NUMERATOR = 3
private const val MIN_WORD_ANCHOR_MATCH_DENOMINATOR = 5

private val DISPLAY_ORDER_COMPARATOR = compareBy<LyricLine>(
    { it.startMs },
    { it.isBackgroundVocal },
    { -it.words.size },
    { -it.endMs },
)

// ═══ Sanitizer ═══
internal object LyricLineSanitizer {

    /**
     * Removes only exact full-line duplicates sharing the same vocalist (`agent`),
     * background-vocal role (`isBackgroundVocal`), normalized full-line text, and timings.
     * Merges any missing translation/romanization onto the surviving line and returns lines
     * sorted in deterministic display order.
     */
    fun deduplicateAndSort(lines: List<LyricLine>): List<LyricLine> {
        if (lines.size <= 1) return lines

        val priorityIndices = lines.indices.sortedWith(
            compareBy<Int>(
                { -enhancementScore(lines[it]) },
                { -lines[it].words.size },
                { -(lines[it].endMs - lines[it].startMs) },
                { lines[it].startMs },
            ),
        )

        val keptLines = ArrayList<LyricLine>(lines.size)
        val buckets = HashMap<Triple<String, Boolean, String>, MutableList<Int>>()

        for (idx in priorityIndices) {
            val candidate = lines[idx]
            val normalizedText = normalizeLineText(candidate.text)
            if (normalizedText.isEmpty()) {
                keptLines.add(candidate)
                continue
            }
            val bucketKey = Triple(normalizeAgent(candidate.agent), candidate.isBackgroundVocal, normalizedText)
            val bucket = buckets.getOrPut(bucketKey) { ArrayList() }

            val matchingKeeperPos = findExactDuplicateKeeperIndex(candidate, keptLines, bucket)
            if (matchingKeeperPos >= 0) {
                keptLines[matchingKeeperPos] = mergeMissingEnhancements(keptLines[matchingKeeperPos], candidate)
                continue
            }

            bucket.add(keptLines.size)
            keptLines.add(candidate)
        }

        return keptLines.sortedWith(DISPLAY_ORDER_COMPARATOR)
    }

    // ═══ Private Helpers ═══

    private fun findExactDuplicateKeeperIndex(
        candidate: LyricLine,
        keptLines: List<LyricLine>,
        bucket: List<Int>,
    ): Int {
        for (keptIdx in bucket) {
            if (isExactDuplicateOf(candidate, keptLines[keptIdx])) return keptIdx
        }
        return -1
    }

    private fun isExactDuplicateOf(candidate: LyricLine, keeper: LyricLine): Boolean {
        if (abs(candidate.startMs - keeper.startMs) <= DUPLICATE_LINE_START_TOLERANCE_MS) {
            if (candidate.words.isEmpty() && keeper.words.isEmpty()) return true
            if (candidate.words.size != keeper.words.size) return false
            return areWordsIdentical(candidate.words, keeper.words)
        }
        return isWordAnchoredDuplicate(candidate, keeper)
    }

    /**
     * Detects forced-alignment ghost duplicates whose line-level `startMs` drifted apart
     * (> 80 ms) while still anchoring the exact same word timings. Real repeated chorus lines
     * have distinct word start times and are preserved untouched.
     */
    private fun isWordAnchoredDuplicate(candidate: LyricLine, keeper: LyricLine): Boolean {
        if ((candidate.words.size < 2) || (candidate.words.size != keeper.words.size)) return false
        if (abs(candidate.words.first().startMs - keeper.words.first().startMs) > DUPLICATE_WORD_TIMING_TOLERANCE_MS) {
            return false
        }
        var matchingStarts = 0
        for (i in candidate.words.indices) {
            val cWord = candidate.words[i]
            val kWord = keeper.words[i]
            if (normalizeWordToken(cWord.text) != normalizeWordToken(kWord.text)) return false
            if (abs(cWord.startMs - kWord.startMs) <= DUPLICATE_WORD_TIMING_TOLERANCE_MS) {
                matchingStarts++
            }
        }
        return (matchingStarts * MIN_WORD_ANCHOR_MATCH_DENOMINATOR) >=
            (candidate.words.size * MIN_WORD_ANCHOR_MATCH_NUMERATOR)
    }

    private fun areWordsIdentical(
        candidateWords: List<LyricWord>,
        keeperWords: List<LyricWord>,
    ): Boolean {
        for (i in candidateWords.indices) {
            val cWord = candidateWords[i]
            val kWord = keeperWords[i]
            if ((normalizeWordToken(cWord.text) != normalizeWordToken(kWord.text)) ||
                (abs(cWord.startMs - kWord.startMs) > DUPLICATE_WORD_TIMING_TOLERANCE_MS) ||
                (abs(cWord.endMs - kWord.endMs) > DUPLICATE_WORD_TIMING_TOLERANCE_MS)
            ) {
                return false
            }
        }
        return true
    }

    private fun mergeMissingEnhancements(keeper: LyricLine, duplicate: LyricLine): LyricLine {
        val mergedTranslation = keeper.translation ?: duplicate.translation
        val mergedRomanization = keeper.romanization ?: duplicate.romanization
        if ((mergedTranslation == keeper.translation) && (mergedRomanization == keeper.romanization)) {
            return keeper
        }
        return keeper.copy(
            translation = mergedTranslation,
            romanization = mergedRomanization,
        )
    }

    private fun enhancementScore(line: LyricLine): Int {
        var score = 0
        if (!line.translation.isNullOrBlank()) score++
        if (!line.romanization.isNullOrBlank()) score++
        return score
    }

    private fun normalizeAgent(agent: String?): String = agent?.trim()?.lowercase().orEmpty()

    private fun normalizeWordToken(text: String): String =
        text.trim().trim { !it.isLetterOrDigit() }.lowercase()

    private fun normalizeLineText(text: String): String =
        text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
}
