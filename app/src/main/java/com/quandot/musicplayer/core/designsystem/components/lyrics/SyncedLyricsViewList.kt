/** SyncedLyricsViewList — Synchronized lyrics LazyColumn extracted from [SyncedLyricsContent]. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricsDisplayMode

// ═══ Synced Lyrics List ═══
@Composable
internal fun SyncedLyricsLazyList(
    songId: Long,
    lyrics: LyricDocument,
    listState: LazyListState,
    activeStateHolder: androidx.compose.runtime.State<ActiveLyricState>,
    isManualBrowsing: Boolean,
    animationsEnabled: Boolean,
    isCompact: Boolean,
    isTabletExpanded: Boolean,
    topPad: Dp,
    bottomPad: Dp,
    edgeFadeTopColor: Color?,
    edgeFadeBottomColor: Color?,
    mainStyle: TextStyle,
    bgMainStyle: TextStyle,
    romanizationStyle: TextStyle,
    bgRomanizationStyle: TextStyle,
    translationStyle: TextStyle,
    bgTranslationStyle: TextStyle,
    alignmentMode: String,
    isCenteredAlign: Boolean,
    primaryContentColor: Color,
    smoothPositionMsState: State<Long>,
    wordSyncOffsetMs: Long,
    displayMode: LyricsDisplayMode,
    interludeGaps: Map<Int, InterludeGap> = emptyMap(),
    isPlaying: Boolean = true,
    onSelectLine: (LyricLine) -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .preferredFrameRate(if (isPlaying && lyrics.isWordSynced) FrameRateCategory.High else FrameRateCategory.Default)
            .fadingVerticalEdges(
                topOverlayColor = edgeFadeTopColor,
                bottomOverlayColor = edgeFadeBottomColor,
                showTopFadeProvider = { listState.canScrollBackward },
                showBottomFadeProvider = { listState.canScrollForward },
            ),
        contentPadding = PaddingValues(top = topPad, bottom = bottomPad),
        verticalArrangement = Arrangement.spacedBy(
            when {
                isCompact -> 10.dp
                isTabletExpanded -> 16.dp
                else -> 14.dp
            },
        ),
    ) {
        items(
            count = lyrics.lines.size,
            key = { idx ->
                val line = lyrics.lines[idx]
                "${songId}_${line.startMs}_${line.isBackgroundVocal}_$idx"
            },
            contentType = { "synced_lyric_line" },
        ) { idx ->
            val line = lyrics.lines[idx]
            SyncedLyricRow(
                index = idx,
                line = line,
                activeStateHolder = activeStateHolder,
                isManualBrowsing = isManualBrowsing,
                animationsEnabled = animationsEnabled,
                mainStyle = if (line.isBackgroundVocal) bgMainStyle else mainStyle,
                romanizationStyle = if (line.isBackgroundVocal) bgRomanizationStyle else romanizationStyle,
                translationStyle = if (line.isBackgroundVocal) bgTranslationStyle else translationStyle,
                alignmentMode = alignmentMode,
                primaryContentColor = primaryContentColor,
                smoothPositionMsState = smoothPositionMsState,
                effectiveAnticipationMs = wordSyncOffsetMs,
                displayMode = displayMode,
                interludeGap = interludeGaps[idx],
                isPlaying = isPlaying,
                onLineClick = onSelectLine,
            )
        }
        val meta = lyrics.metadata
        if ((meta != null) && !meta.providerName.isNullOrBlank()) {
            item(
                key = "${songId}_lyrics_attribution",
                contentType = "lyrics_attribution",
            ) {
                LyricsAttributionFooter(
                    metadata = meta,
                    isCentered = isCenteredAlign,
                    primaryContentColor = primaryContentColor,
                )
            }
        }
    }
}
