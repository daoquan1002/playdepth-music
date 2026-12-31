package com.quandot.musicplayer.core.designsystem.components.lyrics

import com.quandot.musicplayer.core.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Test

class NowPlayingLyricsStateTest {

    @Test
    fun resolveActiveLyricState_lineSyncedOverlappingVocals_highlightsBothUntilLongestEnds() {
        val lines = listOf(
            LyricLine(startMs = 347L, endMs = 3694L, text = "Hey, hey, hey, hey, hey", agent = "v1"),
            LyricLine(startMs = 420L, endMs = 2260L, text = "Hey", agent = "v1"),
            LyricLine(startMs = 4017L, endMs = 6337L, text = "Hey", agent = "v1"),
            LyricLine(startMs = 4017L, endMs = 7436L, text = "Hey, hey, hey, hey, hey", agent = "v1"),
        )

        val s1 = resolveActiveLyricState(lines, positionMs = 350L, isWordSynced = false)
        assertEquals(setOf(0, 1), s1.activeIndices)
        assertEquals(0, s1.highlightIndex)

        val s2 = resolveActiveLyricState(lines, positionMs = 1000L, isWordSynced = false)
        assertEquals(setOf(0, 1), s2.activeIndices)
        assertEquals(0, s2.highlightIndex)

        val s3 = resolveActiveLyricState(lines, positionMs = 2600L, isWordSynced = false)
        assertEquals(setOf(0, 1), s3.activeIndices)
        assertEquals(0, s3.highlightIndex)

        val s4 = resolveActiveLyricState(lines, positionMs = 5000L, isWordSynced = false)
        assertEquals(setOf(2, 3), s4.activeIndices)
        assertEquals(3, s4.highlightIndex)

        val s5 = resolveActiveLyricState(lines, positionMs = 6800L, isWordSynced = false)
        assertEquals(setOf(2, 3), s5.activeIndices)
        assertEquals(3, s5.highlightIndex)
    }

    @Test
    fun resolveActiveLyricState_standardNonOverlappingLrc_highlightsSingleLineOnly() {
        val lines = listOf(
            LyricLine(startMs = 1000L, endMs = 5000L, text = "Line 1"),
            LyricLine(startMs = 5000L, endMs = 9000L, text = "Line 2"),
        )

        val state = resolveActiveLyricState(lines, positionMs = 5200L, isWordSynced = false)
        assertEquals(setOf(1), state.activeIndices)
    }

    @Test
    fun computeInterludeGaps_detectsIntroAndLongBreaksAndIgnoresShortGaps() {
        val lines = listOf(
            LyricLine(startMs = 6_000L, endMs = 9_000L, text = "First line"),
            LyricLine(startMs = 10_000L, endMs = 13_000L, text = "Second line"),
            LyricLine(startMs = 20_000L, endMs = 23_000L, text = "After interlude"),
        )
        val gaps = computeInterludeGaps(lines, isWordSynced = false)
        assertEquals(InterludeGap(startMs = 0L, endMs = 6_000L), gaps[0])
        assertEquals(null, gaps[1])
        assertEquals(InterludeGap(startMs = 13_000L, endMs = 20_000L), gaps[2])
    }

    @Test
    fun computeInterludeGaps_backingVocalBridgingGap_suppressesFalseInterludeDots() {
        val lines = listOf(
            LyricLine(startMs = 0L, endMs = 3_000L, text = "Lead line"),
            LyricLine(startMs = 1_500L, endMs = 8_000L, text = "(sustained echo)", isBackgroundVocal = true),
            LyricLine(startMs = 10_000L, endMs = 13_000L, text = "Next verse"),
        )
        val gaps = computeInterludeGaps(lines, isWordSynced = false)
        assertEquals(emptyMap<Int, InterludeGap>(), gaps)
    }

    @Test
    fun resolveActiveLyricState_wordSyncedParallelCluster_startsAndReleasesTogether() {
        val lines = listOf(
            LyricLine(
                startMs = 33_303L,
                endMs = 36_811L,
                text = "Hey, hey, hey, hey, hey",
                agent = "v1",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(33_440L, 33_640L, "Hey, "),
                    com.quandot.musicplayer.core.model.LyricWord(33_640L, 36_195L, "hey"),
                ),
            ),
            LyricLine(
                startMs = 33_314L,
                endMs = 35_685L,
                text = "Hey",
                agent = "v1",
                isBackgroundVocal = true,
                words = listOf(com.quandot.musicplayer.core.model.LyricWord(33_440L, 33_640L, "Hey")),
            ),
        )

        val atStart = resolveActiveLyricState(lines, positionMs = 33_440L, isWordSynced = true)
        assertEquals(setOf(0, 1), atStart.activeIndices)
        assertEquals(0, atStart.highlightIndex)

        val withAnticipation = resolveActiveLyricState(
            lines,
            positionMs = 33_303L,
            anticipationMs = SYNC_ANTICIPATION_MS,
            isWordSynced = true,
        )
        assertEquals(setOf(0, 1), withAnticipation.activeIndices)
        assertEquals(0, withAnticipation.highlightIndex)

        val duringLongerLine = resolveActiveLyricState(lines, positionMs = 35_000L, isWordSynced = true)
        assertEquals(setOf(0, 1), duringLongerLine.activeIndices)
        assertEquals(0, duringLongerLine.highlightIndex)

        val afterLongerRelease = resolveActiveLyricState(lines, positionMs = 39_000L, isWordSynced = true)
        assertEquals(emptySet<Int>(), afterLongerRelease.activeIndices)
    }

    @Test
    fun transitionIndex_matchesUncachedResolutionAcrossAllTimestampsWithHighHitRate() {
        val wordLines = listOf(
            LyricLine(
                startMs = 2_000L,
                endMs = 4_500L,
                text = "First line",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(2_000L, 3_000L, "First "),
                    com.quandot.musicplayer.core.model.LyricWord(3_000L, 4_200L, "line"),
                ),
            ),
            LyricLine(
                startMs = 2_050L,
                endMs = 5_000L,
                text = "Backing",
                isBackgroundVocal = true,
                words = listOf(com.quandot.musicplayer.core.model.LyricWord(2_050L, 4_600L, "Backing")),
            ),
            LyricLine(
                startMs = 15_000L,
                endMs = 18_000L,
                text = "After gap",
                words = listOf(com.quandot.musicplayer.core.model.LyricWord(15_000L, 17_500L, "After gap")),
            ),
        )
        val blanks = listOf(8_000L)
        val anticipationMs = 150L
        val wordIndex = buildLyricStateTransitionIndex(wordLines, blanks, anticipationMs, isWordSynced = true)
        val lineIndex = buildLyricStateTransitionIndex(wordLines, blanks, anticipationMs, isWordSynced = false)
        for ((index, isWord) in listOf(wordIndex to true, lineIndex to false)) {
            val validWindow = longArrayOf(Long.MAX_VALUE, Long.MIN_VALUE)
            var cachedState = ActiveLyricState(-1, -1)
            var misses = 0
            var samples = 0
            var pos = 0L
            while (pos <= 22_000L) {
                samples++
                if ((pos < validWindow[0]) || (pos >= validWindow[1])) {
                    misses++
                    index.fillWindow(pos, validWindow)
                    cachedState = resolveActiveLyricState(wordLines, pos, blanks, anticipationMs, isWord)
                }
                val expected = resolveActiveLyricState(wordLines, pos, blanks, anticipationMs, isWord)
                assertEquals("Mismatch at pos=$pos word=$isWord", expected, cachedState)
                pos += 10L
            }
            val hitRate = 1.0 - (misses.toDouble() / samples.toDouble())
            org.junit.Assert.assertTrue("Expected >95% hit rate, got $hitRate", hitRate > 0.95)
        }
    }

    @Test
    fun transitionIndex_overlappingChainAndNestedOverlap_matchesUncachedResolution() {
        val chainLines = listOf(
            LyricLine(
                startMs = 0L,
                endMs = 2_000L,
                text = "Line A",
                words = listOf(com.quandot.musicplayer.core.model.LyricWord(0L, 1_800L, "Line A")),
            ),
            LyricLine(
                startMs = 300L,
                endMs = 2_500L,
                text = "Line B",
                words = listOf(com.quandot.musicplayer.core.model.LyricWord(300L, 2_200L, "Line B")),
            ),
            LyricLine(
                startMs = 600L,
                endMs = 3_000L,
                text = "Line C",
                words = listOf(com.quandot.musicplayer.core.model.LyricWord(600L, 2_600L, "Line C")),
            ),
            LyricLine(
                startMs = 12_000L,
                endMs = 14_000L,
                text = "After chain",
                words = listOf(com.quandot.musicplayer.core.model.LyricWord(12_000L, 13_500L, "After chain")),
            ),
        )
        for (isWord in listOf(true, false)) {
            assertTransitionIndexMatchesUncached(chainLines, isWordSynced = isWord, maxPosMs = 16_000L)
        }

        val nestedLines = listOf(
            LyricLine(startMs = 0L, endMs = 10_000L, text = "Outer line"),
            LyricLine(startMs = 2_000L, endMs = 5_000L, text = "Nested line"),
            LyricLine(startMs = 20_000L, endMs = 22_000L, text = "Next verse"),
        )
        assertTransitionIndexMatchesUncached(nestedLines, isWordSynced = false, maxPosMs = 24_000L)
    }

    @Test
    fun resolveActiveLyricState_wordSpanPastLineEnd_keepsLineActiveThroughLastWordAndMatchesIndex() {
        val montagemLines = listOf(
            LyricLine(
                startMs = 0L,
                endMs = 1_850L,
                text = "Pobre mi gatito, alguien le ha pegado",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(539L, 1_667L, "Pobre mi gatito, alguien le "),
                    com.quandot.musicplayer.core.model.LyricWord(1_667L, 1_866L, "ha "),
                    com.quandot.musicplayer.core.model.LyricWord(1_866L, 2_066L, "pegado"),
                ),
            ),
            LyricLine(
                startMs = 1_850L,
                endMs = 3_640L,
                text = "Por comeloncito ahora está llorando",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(2_066L, 2_248L, "Por "),
                    com.quandot.musicplayer.core.model.LyricWord(2_248L, 3_351L, "comeloncito ahora está llorando"),
                ),
            ),
        )

        val duringLastWord = resolveActiveLyricState(montagemLines, positionMs = 1_950L, isWordSynced = true)
        assertEquals(setOf(0), duringLastWord.activeIndices)
        assertEquals(0, duringLastWord.highlightIndex)

        val onNextLineStart = resolveActiveLyricState(montagemLines, positionMs = 2_100L, isWordSynced = true)
        assertEquals(setOf(1), onNextLineStart.activeIndices)
        assertEquals(1, onNextLineStart.highlightIndex)

        assertTransitionIndexMatchesUncached(montagemLines, isWordSynced = true, maxPosMs = 5_000L)
    }

    @Test
    fun resolveActiveLyricState_changingSeasonsParallelAndVerseHandoff_matchesIndex() {
        val lines = listOf(
            LyricLine(
                startMs = 25_965L,
                endMs = 29_624L,
                text = "Hey, hey, hey, hey, hey",
                agent = "v1",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(26_106L, 26_530L, "Hey, "),
                    com.quandot.musicplayer.core.model.LyricWord(26_530L, 28_170L, "hey, hey, hey, hey"),
                ),
            ),
            LyricLine(
                startMs = 26_000L,
                endMs = 29_627L,
                text = "Hey, hey",
                agent = "v1",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(26_106L, 26_530L, "Hey, "),
                    com.quandot.musicplayer.core.model.LyricWord(26_530L, 26_817L, "hey"),
                ),
            ),
            LyricLine(
                startMs = 44_275L,
                endMs = 47_976L,
                text = "Sun's up, another day goes by",
                agent = "v1",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(44_431L, 47_568L, "Sun's up, another day goes "),
                    com.quandot.musicplayer.core.model.LyricWord(47_568L, 48_027L, "by"),
                ),
            ),
            LyricLine(
                startMs = 47_976L,
                endMs = 51_336L,
                text = "Look at the time fly",
                agent = "v1",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(48_027L, 51_272L, "Look at the time fly"),
                ),
            ),
        )

        val duringFinalWord = resolveActiveLyricState(lines, positionMs = 48_000L, isWordSynced = true)
        assertEquals(setOf(2), duringFinalWord.activeIndices)

        assertTransitionIndexMatchesUncached(lines, isWordSynced = true, maxPosMs = 55_000L)
    }

    @Test
    fun resolveActiveLyricState_corruptZeroOrEarlyWordOnLaterLine_neverHijacksAnchorIndex() {
        val lines = listOf(
            LyricLine(
                startMs = 5_000L,
                endMs = 9_000L,
                text = "First verse line",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(5_000L, 6_500L, "First"),
                    com.quandot.musicplayer.core.model.LyricWord(6_500L, 9_000L, "line"),
                ),
            ),
            LyricLine(
                startMs = 10_000L,
                endMs = 14_000L,
                text = "Second verse line",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(10_000L, 12_000L, "Second"),
                    com.quandot.musicplayer.core.model.LyricWord(12_000L, 14_000L, "line"),
                ),
            ),
            LyricLine(
                startMs = 120_000L,
                endMs = 124_000L,
                text = "Late chorus with untimed prefix token",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(0L, 0L, ""),
                    com.quandot.musicplayer.core.model.LyricWord(120_200L, 124_000L, "Late chorus"),
                ),
            ),
            LyricLine(
                startMs = 150_000L,
                endMs = 154_000L,
                text = "Bridge with corrupt zero-start word",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(0L, 300L, "Bridge"),
                    com.quandot.musicplayer.core.model.LyricWord(150_500L, 154_000L, "end"),
                ),
            ),
            LyricLine(
                startMs = 170_000L,
                endMs = 174_000L,
                text = "Outro with corrupt early word",
                words = listOf(
                    com.quandot.musicplayer.core.model.LyricWord(12_000L, 12_300L, "Outro"),
                    com.quandot.musicplayer.core.model.LyricWord(170_500L, 174_000L, "end"),
                ),
            ),
        )

        assertEquals(120_200L, resolveEffectiveLineStartMs(lines[2], isWordSynced = true))
        assertEquals(150_500L, resolveEffectiveLineStartMs(lines[3], isWordSynced = true))
        assertEquals(170_000L, resolveEffectiveLineStartMs(lines[4], isWordSynced = true))

        val atFirstLine = resolveActiveLyricState(lines, positionMs = 6_000L, isWordSynced = true)
        assertEquals(setOf(0), atFirstLine.activeIndices)

        val atSecondLine = resolveActiveLyricState(lines, positionMs = 11_000L, isWordSynced = true)
        assertEquals(setOf(1), atSecondLine.activeIndices)

        val atEarlyCorruptTime = resolveActiveLyricState(lines, positionMs = 13_000L, isWordSynced = true)
        assertEquals(setOf(1), atEarlyCorruptTime.activeIndices)

        assertTransitionIndexMatchesUncached(lines, isWordSynced = true, maxPosMs = 180_000L)
    }

    private fun assertTransitionIndexMatchesUncached(
        lines: List<LyricLine>,
        isWordSynced: Boolean,
        maxPosMs: Long,
    ) {
        val index = buildLyricStateTransitionIndex(lines, emptyList(), anticipationMs = 0L, isWordSynced = isWordSynced)
        val validWindow = longArrayOf(Long.MAX_VALUE, Long.MIN_VALUE)
        var cachedState = ActiveLyricState(-1, -1)
        var pos = 0L
        while (pos <= maxPosMs) {
            if ((pos < validWindow[0]) || (pos >= validWindow[1])) {
                index.fillWindow(pos, validWindow)
                cachedState = resolveActiveLyricState(lines, pos, emptyList(), anticipationMs = 0L, isWordSynced = isWordSynced)
            }
            val expected = resolveActiveLyricState(lines, pos, emptyList(), anticipationMs = 0L, isWordSynced = isWordSynced)
            assertEquals("Mismatch at pos=$pos word=$isWordSynced", expected, cachedState)
            pos += 10L
        }
    }
}
