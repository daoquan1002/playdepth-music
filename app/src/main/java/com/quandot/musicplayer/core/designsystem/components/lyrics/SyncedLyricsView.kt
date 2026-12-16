/**
 * SyncedLyricsView — Synced line & word-by-word karaoke lyrics list rendering and autoscroll engine.
 *
 * @remarks
 * Manages active line autoscrolling, user drag scroll overrides, sync delay adjustment pills,
 * and line item rendering for synced LRC and word-level karaoke lyrics.
 *
 * @see NowPlayingLyricsPanel
 * @see ActiveLyricState
 */
package com.quandot.musicplayer.core.designsystem.components.lyrics

// External SDK / Jetpack / third-party libraries
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.AvTimer
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricsDisplayMode

// ═══ Constants ═══
private val SYNC_PILL_SHAPE = RoundedCornerShape(50)
private const val WORD_SYNC_INTERPOLATION_CAP_MS = 280L
private const val WORD_SYNC_SEEK_SNAP_THRESHOLD_MS = 250L
private const val WORD_SYNC_BACKWARD_HOLD_TOLERANCE_MS = 80L
private const val WORD_SYNC_MIN_FRAME_INTERVAL_MS = 14L // Margin below 16.6ms VSync prevents Choreographer jitter from halving to 30fps on 60Hz

// ═══ Synced (Line & Word-by-Word) Lyrics List Composable ═══

@Composable
internal fun SyncedLyricsList(
    songId: Long,
    lyrics: LyricDocument,
    currentPositionMsFlow: StateFlow<Long>,
    isActive: Boolean,
    isPlaying: Boolean,
    isCompact: Boolean,
    isTabletExpanded: Boolean,
    syncButtonBottomPadding: Dp,
    syncButtonOffsetYPxProvider: (() -> Float)?,
    fontSizeMode: String,
    alignmentMode: String,
    autoScrollEnabled: Boolean,
    syncDelayMs: Int,
    canAdjustSyncDelay: Boolean,
    primaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    edgeFadeTopColor: Color? = null,
    edgeFadeBottomColor: Color? = null,
    displayMode: LyricsDisplayMode = LyricsDisplayMode.ORIGINAL_ONLY,
    canTransliterate: Boolean = lyrics.hasAnyTransliteration,
    canTranslate: Boolean = lyrics.hasAnyTranslation,
    isEnhancing: Boolean = false,
    canUpgradeWithByok: Boolean = false,
    onCycleDisplayMode: () -> Unit = {},
    onUpgradeWithByok: () -> Unit = {},
    onSeekToMs: (Long) -> Unit,
    onOpenSyncDelayDialog: () -> Unit,
    onReloadLyrics: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportHeightPx = this.constraints.maxHeight
        val viewportHeightDp = this.maxHeight
        val topPad = if (viewportHeightPx > 0) (viewportHeightDp * 0.28f).coerceIn(28.dp, 130.dp) else 36.dp
        val minBottomPad = if (isCompact) 72.dp else 140.dp
        val bottomPad = if (viewportHeightPx > 0) {
            (viewportHeightDp * 0.66f).coerceIn(minBottomPad, 420.dp)
        } else if (isCompact) {
            110.dp
        } else {
            200.dp
        }

        SyncedLyricsContent(
            songId = songId,
            lyrics = lyrics,
            currentPositionMsFlow = currentPositionMsFlow,
            isActive = isActive,
            isPlaying = isPlaying,
            isCompact = isCompact,
            isTabletExpanded = isTabletExpanded,
            viewportHeightPx = viewportHeightPx,
            topPad = topPad,
            bottomPad = bottomPad,
            syncButtonBottomPadding = syncButtonBottomPadding,
            syncButtonOffsetYPxProvider = syncButtonOffsetYPxProvider,
            fontSizeMode = fontSizeMode,
            alignmentMode = alignmentMode,
            autoScrollEnabled = autoScrollEnabled,
            syncDelayMs = syncDelayMs,
            canAdjustSyncDelay = canAdjustSyncDelay,
            primaryContentColor = primaryContentColor,
            chipContainerColor = chipContainerColor,
            chipContentColor = chipContentColor,
            edgeFadeTopColor = edgeFadeTopColor,
            edgeFadeBottomColor = edgeFadeBottomColor,
            displayMode = displayMode,
            canTransliterate = canTransliterate,
            canTranslate = canTranslate,
            isEnhancing = isEnhancing,
            canUpgradeWithByok = canUpgradeWithByok,
            onCycleDisplayMode = onCycleDisplayMode,
            onUpgradeWithByok = onUpgradeWithByok,
            onSeekToMs = onSeekToMs,
            onOpenSyncDelayDialog = onOpenSyncDelayDialog,
            onReloadLyrics = onReloadLyrics,
        )
    }
}

// ═══ Synced Lyrics Content Engine ═══

@Suppress("DestructuringDeclarationWithTooManyEntries")
@Composable
private fun SyncedLyricsContent(
    songId: Long,
    lyrics: LyricDocument,
    currentPositionMsFlow: StateFlow<Long>,
    isActive: Boolean,
    isPlaying: Boolean,
    isCompact: Boolean,
    isTabletExpanded: Boolean,
    viewportHeightPx: Int,
    topPad: Dp,
    bottomPad: Dp,
    syncButtonBottomPadding: Dp,
    syncButtonOffsetYPxProvider: (() -> Float)?,
    fontSizeMode: String,
    alignmentMode: String,
    autoScrollEnabled: Boolean,
    syncDelayMs: Int,
    canAdjustSyncDelay: Boolean,
    primaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    edgeFadeTopColor: Color? = null,
    edgeFadeBottomColor: Color? = null,
    displayMode: LyricsDisplayMode = LyricsDisplayMode.ORIGINAL_ONLY,
    canTransliterate: Boolean = lyrics.hasAnyTransliteration,
    canTranslate: Boolean = lyrics.hasAnyTranslation,
    isEnhancing: Boolean = false,
    canUpgradeWithByok: Boolean = false,
    onCycleDisplayMode: () -> Unit = {},
    onUpgradeWithByok: () -> Unit = {},
    onSeekToMs: (Long) -> Unit,
    onOpenSyncDelayDialog: () -> Unit,
    onReloadLyrics: () -> Unit,
) {
    val isUiForeground = LocalIsUiForeground.current.value
    val isPanelActive = isActive && isUiForeground
    val wordSyncOffsetMs = -syncDelayMs.toLong()
    val lifecycleOwner = LocalLifecycleOwner.current
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val activeStateHolder: State<ActiveLyricState> = remember(
        songId,
        isPanelActive,
        currentPositionMsFlow,
        lyrics.lines,
        lyrics.blankTimestampsMs,
        lyrics.isWordSynced,
        wordSyncOffsetMs,
    ) {
        mutableStateOf(
            resolveActiveLyricState(
                lines = lyrics.lines,
                positionMs = currentPositionMsFlow.value + wordSyncOffsetMs,
                blankTimestampsMs = lyrics.blankTimestampsMs,
                anticipationMs = SYNC_ANTICIPATION_MS,
                isWordSynced = lyrics.isWordSynced,
            ),
        )
    }.also { holder ->
        if (isPanelActive) {
            LaunchedEffect(
                songId,
                holder,
                currentPositionMsFlow,
                lifecycleOwner,
                lyrics.lines,
                lyrics.blankTimestampsMs,
                lyrics.isWordSynced,
                wordSyncOffsetMs,
            ) {
                lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    currentPositionMsFlow.collect { pos ->
                        val next = PerfTrace.section("PD:UI:ResolveActiveLyric") {
                            resolveActiveLyricState(
                                lines = lyrics.lines,
                                positionMs = pos + wordSyncOffsetMs,
                                blankTimestampsMs = lyrics.blankTimestampsMs,
                                anticipationMs = SYNC_ANTICIPATION_MS,
                                isWordSynced = lyrics.isWordSynced,
                            )
                        }
                        if (holder.value != next) {
                            holder.value = next
                        }
                    }
                }
            }
        }
    }

    val smoothPositionMsState = remember(songId, lyrics) {
        mutableLongStateOf(currentPositionMsFlow.value)
    }
    val anchorPosRef = remember(songId, lyrics) {
        longArrayOf(currentPositionMsFlow.value, SystemClock.uptimeMillis())
    }
    val hasClockAdvancedRef = remember(songId, lyrics) {
        booleanArrayOf(currentPositionMsFlow.value > 0L)
    }
    LaunchedEffect(
        songId,
        lyrics,
        currentPositionMsFlow,
        isPanelActive,
        isPlaying,
        animationsEnabled,
        lifecycleOwner,
    ) {
        if (!isPanelActive || !lyrics.isWordSynced) {
            smoothPositionMsState.longValue = currentPositionMsFlow.value
            return@LaunchedEffect
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                currentPositionMsFlow.collect { pos ->
                    val prevAnchor = anchorPosRef[0]
                    if (pos > 0L) {
                        hasClockAdvancedRef[0] = true
                    } else if (prevAnchor > WORD_SYNC_SEEK_SNAP_THRESHOLD_MS) {
                        hasClockAdvancedRef[0] = false
                    }
                    anchorPosRef[0] = pos
                    anchorPosRef[1] = SystemClock.uptimeMillis()
                    val curSmooth = smoothPositionMsState.longValue
                    val delta = abs(pos - curSmooth)
                    if (!isPlaying ||
                        !animationsEnabled ||
                        !hasClockAdvancedRef[0] ||
                        (delta > WORD_SYNC_SEEK_SNAP_THRESHOLD_MS) ||
                        (pos > curSmooth) ||
                        ((curSmooth - pos) > WORD_SYNC_BACKWARD_HOLD_TOLERANCE_MS)
                    ) {
                        smoothPositionMsState.longValue = pos
                    }
                }
            }
            if (isPlaying && animationsEnabled) {
                launch {
                    var lastCommitFrameMs = 0L
                    while (true) {
                        withFrameMillis { frameMs ->
                            if (!hasClockAdvancedRef[0]) return@withFrameMillis
                            if ((lastCommitFrameMs != 0L) &&
                                ((frameMs - lastCommitFrameMs) < WORD_SYNC_MIN_FRAME_INTERVAL_MS)
                            ) {
                                return@withFrameMillis
                            }
                            lastCommitFrameMs = frameMs
                            val elapsed = (SystemClock.uptimeMillis() - anchorPosRef[1])
                                .coerceIn(0L, WORD_SYNC_INTERPOLATION_CAP_MS)
                            val nextPos = anchorPosRef[0] + elapsed
                            val curSmooth = smoothPositionMsState.longValue
                            val targetPos = when {
                                nextPos >= curSmooth -> nextPos
                                (curSmooth - nextPos) <= WORD_SYNC_BACKWARD_HOLD_TOLERANCE_MS -> curSmooth
                                else -> nextPos
                            }
                            if (targetPos != curSmooth) {
                                smoothPositionMsState.longValue = targetPos
                            }
                        }
                    }
                }
            }
        }
    }

    val listState = rememberLazyListState()
    val isUserDragging by listState.interactionSource.collectIsDraggedAsState()
    var isManualBrowsing by remember(songId, lyrics) { mutableStateOf(value = false) }
    var syncRequestNonce by remember(songId, lyrics) { mutableIntStateOf(0) }
    var handledSyncNonce by remember(songId, lyrics) { mutableIntStateOf(0) }
    var hasInitialSnapped by remember(songId, lyrics) { mutableStateOf(value = false) }

    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val motionConfigState = LocalMotionConfig.current
    val baseTitleStyle = MaterialTheme.typography.titleLarge
    val baseBodyStyle = MaterialTheme.typography.bodyMedium

    val rawBaseSizeSp = when (fontSizeMode) {
        "small" -> when {
            isCompact -> 15f
            isTabletExpanded -> 20f
            else -> 17f
        }
        "large" -> when {
            isCompact -> 20f
            isTabletExpanded -> 26f
            else -> 23f
        }
        else -> when {
            isCompact -> 17f
            isTabletExpanded -> 23f
            else -> 20f
        }
    }
    val bgBaseSizeSp = (rawBaseSizeSp * 0.84f).coerceAtLeast(13f)
    val mainStyle = remember(baseTitleStyle, rawBaseSizeSp) {
        baseTitleStyle.copy(
            fontSize = rawBaseSizeSp.sp,
            lineHeight = (rawBaseSizeSp * 1.38f).sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
    val bgMainStyle = remember(baseTitleStyle, bgBaseSizeSp) {
        baseTitleStyle.copy(
            fontSize = bgBaseSizeSp.sp,
            lineHeight = (bgBaseSizeSp * 1.38f).sp,
            fontWeight = FontWeight.Medium,
        )
    }
    val subSizeSp = (rawBaseSizeSp * 0.72f).coerceAtLeast(12f)
    val bgSubSizeSp = (bgBaseSizeSp * 0.72f).coerceAtLeast(12f)
    val romanizationStyle = remember(baseBodyStyle, subSizeSp) {
        baseBodyStyle.copy(
            fontSize = subSizeSp.sp,
            lineHeight = (subSizeSp * 1.38f).sp,
            fontWeight = FontWeight.Medium,
        )
    }
    val bgRomanizationStyle = remember(baseBodyStyle, bgSubSizeSp) {
        baseBodyStyle.copy(
            fontSize = bgSubSizeSp.sp,
            lineHeight = (bgSubSizeSp * 1.38f).sp,
            fontWeight = FontWeight.Medium,
        )
    }
    val translationStyle = remember(baseBodyStyle, subSizeSp) {
        baseBodyStyle.copy(
            fontSize = subSizeSp.sp,
            lineHeight = (subSizeSp * 1.38f).sp,
            fontWeight = FontWeight.Medium,
        )
    }
    val bgTranslationStyle = remember(baseBodyStyle, bgSubSizeSp) {
        baseBodyStyle.copy(
            fontSize = bgSubSizeSp.sp,
            lineHeight = (bgSubSizeSp * 1.38f).sp,
            fontWeight = FontWeight.Medium,
        )
    }

    LaunchedEffect(isUserDragging) {
        if (isUserDragging) {
            isManualBrowsing = true
        }
    }

    val showOffscreenSyncButton by remember(listState, activeStateHolder, autoScrollEnabled, isManualBrowsing) {
        derivedStateOf {
            if (autoScrollEnabled || isManualBrowsing) {
                return@derivedStateOf false
            }
            val (highlightIndex, anchorIndex) = activeStateHolder.value
            val target = if (anchorIndex >= 0) anchorIndex else highlightIndex
            if (target < 0) return@derivedStateOf false
            val visible = listState.layoutInfo.visibleItemsInfo
            for (item in visible) {
                if (item.index == target) return@derivedStateOf false
            }
            true
        }
    }

    val showSyncButton = lyrics.lines.isNotEmpty() && (
        isManualBrowsing || showOffscreenSyncButton
    )

    LaunchedEffect(
        isPanelActive,
        autoScrollEnabled,
        viewportHeightPx,
        fontSizeMode,
        songId,
        lyrics,
        activeStateHolder,
    ) {
        if (!isPanelActive || (viewportHeightPx <= 0) || lyrics.lines.isEmpty()) {
            return@LaunchedEffect
        }
        snapshotFlow {
            val (highlightIndex, anchorIndex, activeIndices) = activeStateHolder.value
            val focusIdx = when {
                activeIndices.size > 1 -> {
                    // Anchor scroll to the earliest non-background active line so overlapping vocal
                    // clusters (e.g. main phrase + sustained harmony starting 60ms later) scroll once
                    // smoothly instead of double-jumping.
                    activeIndices
                        .asSequence()
                        .filter { idx -> (idx in lyrics.lines.indices) && !lyrics.lines[idx].isBackgroundVocal }
                        .minOrNull()
                        ?: activeIndices.minOrNull()
                        ?: anchorIndex
                }
                activeIndices.size == 1 -> activeIndices.first()
                anchorIndex >= 0 -> anchorIndex
                else -> highlightIndex
            }
            Triple(focusIdx, syncRequestNonce, isManualBrowsing)
        }
            .distinctUntilChanged()
            .collectLatest { (focusIdx, nonce, manualBrowsing) ->
                val isExplicitSync = nonce != handledSyncNonce
                if (isExplicitSync) {
                    handledSyncNonce = nonce
                } else if (!autoScrollEnabled || manualBrowsing) {
                    return@collectLatest
                }

                val targetIdx = focusIdx.coerceIn(0, lyrics.lines.lastIndex)
                val layoutInfo = listState.layoutInfo
                val beforePadPx = layoutInfo.beforeContentPadding
                val desiredVisualCenterPx = viewportHeightPx * ACTIVE_LINE_CENTER_FRACTION
                val estimatedHalfRowPx = with(density) { (if (isCompact) 18.dp else 24.dp).toPx() }
                val desiredScrollOffset = (beforePadPx - (desiredVisualCenterPx - estimatedHalfRowPx)).toInt()

                if (!hasInitialSnapped) {
                    hasInitialSnapped = true
                    listState.scrollToItem(index = targetIdx, scrollOffset = desiredScrollOffset)
                    val snappedItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIdx }
                    if (snappedItem != null) {
                        val actualCenter = snappedItem.offset + listState.layoutInfo.beforeContentPadding + (snappedItem.size / 2f)
                        val adjust = actualCenter - desiredVisualCenterPx
                        if (abs(adjust) > 2f) {
                            listState.scrollBy(adjust)
                        }
                    }
                    return@collectLatest
                }

                val visibleItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIdx }
                val allowSmoothScroll = motionConfigState.value.animationsEnabled
                if (visibleItem != null) {
                    val actualVisualCenterPx = visibleItem.offset + beforePadPx + (visibleItem.size / 2f)
                    val delta = actualVisualCenterPx - desiredVisualCenterPx
                    if (abs(delta) > 2f) {
                        if (allowSmoothScroll) {
                            listState.animateScrollBy(
                                value = delta,
                                animationSpec = tween(
                                    durationMillis = SMOOTH_SCROLL_DURATION_MS,
                                    easing = M3Motion.StandardDecelerate,
                                ),
                            )
                        } else {
                            listState.scrollBy(delta)
                        }
                    }
                } else {
                    val firstVisible = listState.firstVisibleItemIndex
                    if (allowSmoothScroll && (abs(targetIdx - firstVisible) <= FAR_JUMP_LINE_THRESHOLD)) {
                        listState.animateScrollToItem(index = targetIdx, scrollOffset = desiredScrollOffset)
                    } else {
                        listState.scrollToItem(index = targetIdx, scrollOffset = desiredScrollOffset)
                    }
                    val landedItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIdx }
                    if (landedItem != null) {
                        val actualCenter = landedItem.offset + listState.layoutInfo.beforeContentPadding + (landedItem.size / 2f)
                        val adjust = actualCenter - desiredVisualCenterPx
                        if (abs(adjust) > 4f) {
                            if (allowSmoothScroll) {
                                listState.animateScrollBy(
                                    value = adjust,
                                    animationSpec = tween(
                                        durationMillis = 180,
                                        easing = M3Motion.StandardDecelerate,
                                    ),
                                )
                            } else {
                                listState.scrollBy(adjust)
                            }
                        }
                    }
                }
            }
    }

    val isCenteredAlign = alignmentMode == "center"
    val onSelectLine: (LyricLine) -> Unit = remember(haptic, syncDelayMs, onSeekToMs) {
        { (startMs, _, _, words) ->
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            isManualBrowsing = false
            syncRequestNonce++
            val lyricStartMs = if (words.isNotEmpty()) {
                minOf(startMs, words.first().startMs)
            } else {
                startMs
            }
            val seekTargetMs = (lyricStartMs + syncDelayMs.toLong()).coerceAtLeast(0L)
            onSeekToMs(seekTargetMs)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .fadingVerticalEdges(
                    topOverlayColor = edgeFadeTopColor,
                    bottomOverlayColor = edgeFadeBottomColor,
                ),
            contentPadding = PaddingValues(
                top = topPad,
                bottom = bottomPad,
            ),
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
                    val (startMs, _, _, _, _, isBackgroundVocal) = lyrics.lines[idx]
                    "${songId}_${startMs}_${isBackgroundVocal}_$idx"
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

        AnimatedVisibility(
            visible = showSyncButton,
            enter = if (animationsEnabled) M3Motion.simpleFadeIn(160) else EnterTransition.None,
            exit = if (animationsEnabled) M3Motion.simpleFadeOut(120) else ExitTransition.None,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, bottom = syncButtonBottomPadding)
                .then(
                    if (syncButtonOffsetYPxProvider != null) {
                        Modifier.graphicsLayer { translationY = syncButtonOffsetYPxProvider() }
                    } else {
                        Modifier
                    },
                ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LyricsEnhancementToolbar(
                    displayMode = displayMode,
                    canTransliterate = canTransliterate,
                    canTranslate = canTranslate,
                    isEnhancing = isEnhancing,
                    canUpgradeWithByok = canUpgradeWithByok,
                    primaryContentColor = primaryContentColor,
                    chipContainerColor = chipContainerColor,
                    chipContentColor = chipContentColor,
                    onCycleDisplayMode = onCycleDisplayMode,
                    onUpgradeWithByok = onUpgradeWithByok,
                )

                Spacer(modifier = Modifier.weight(1f))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (canAdjustSyncDelay) {
                        FloatingLyricsIconButton(
                            icon = Icons.Outlined.AvTimer,
                            contentDescription = stringResource(R.string.lyrics_delay_action),
                            onClick = onOpenSyncDelayDialog,
                            primaryContentColor = primaryContentColor,
                            chipContainerColor = chipContainerColor,
                            chipContentColor = chipContentColor,
                        )
                    }

                    FloatingLyricsIconButton(
                        icon = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.lyrics_reload_action),
                        onClick = onReloadLyrics,
                        primaryContentColor = primaryContentColor,
                        chipContainerColor = chipContainerColor,
                        chipContentColor = chipContentColor,
                    )

                    CompositionLocalProvider(LocalContentColor provides chipContentColor) {
                        Box(
                            modifier = Modifier
                                .height(34.dp)
                                .clip(SYNC_PILL_SHAPE)
                                .background(chipContainerColor.copy(alpha = 0.86f))
                                .border(1.dp, primaryContentColor.copy(alpha = 0.16f), SYNC_PILL_SHAPE)
                                .clickable {
                                    isManualBrowsing = false
                                    syncRequestNonce++
                                }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.lyrics_sync_action),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}
