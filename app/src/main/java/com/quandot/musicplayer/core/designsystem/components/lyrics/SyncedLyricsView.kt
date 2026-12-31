/** SyncedLyricsView — Synced line & word-by-word karaoke lyrics list rendering and autoscroll engine. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import android.os.SystemClock
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricLine
import com.quandot.musicplayer.core.model.LyricsDisplayMode

// ═══ Constants ═══
internal val SYNC_PILL_SHAPE = RoundedCornerShape(50)

internal const val WORD_SYNC_INTERPOLATION_CAP_MS = 750L
internal const val WORD_SYNC_SEEK_SNAP_THRESHOLD_MS = 250L
internal const val WORD_SYNC_BACKWARD_HOLD_TOLERANCE_MS = 120L
internal const val WORD_SYNC_LIVE_SEEK_GUARD_MS = 350L
internal const val WORD_SYNC_LIVE_SEEK_SETTLE_NS = 180_000_000L
internal const val LYRICS_SCROLL_SPRING_OMEGA = 14.5f
private const val LYRICS_SCROLL_SETTLE_PX = 0.75f
private const val LYRICS_SCROLL_SETTLE_VEL_PX_PER_SEC = 4f
private const val LYRICS_SCROLL_MAX_DT_SEC = 0.05f
private const val NANOS_PER_SEC_FLOAT = 1_000_000_000f
private const val STALLED_EDGE_FRAME_THRESHOLD = 2

internal data class ScrollSpringStep(
    val displacementPx: Float,
    val velocityPxPerSec: Float,
    val settled: Boolean,
)

internal fun stepLyricsScrollSpring(
    remainingPx: Float,
    velocityPxPerSec: Float,
    dtSec: Float,
    omegaRadPerSec: Float = LYRICS_SCROLL_SPRING_OMEGA,
): ScrollSpringStep {
    if ((abs(remainingPx) <= LYRICS_SCROLL_SETTLE_PX) &&
        (abs(velocityPxPerSec) <= LYRICS_SCROLL_SETTLE_VEL_PX_PER_SEC)
    ) {
        return ScrollSpringStep(displacementPx = remainingPx, velocityPxPerSec = 0f, settled = true)
    }
    val safeDt = dtSec.coerceIn(0.001f, LYRICS_SCROLL_MAX_DT_SEC)
    val subSteps = if (safeDt > 0.008f) 2 else 1
    val subDt = safeDt / subSteps.toFloat()
    var curX = -remainingPx
    var v = velocityPxPerSec
    val omegaSq = omegaRadPerSec * omegaRadPerSec
    val damp = 2f * omegaRadPerSec
    for (i in 0 until subSteps) {
        val accel = (-omegaSq * curX) - (damp * v)
        v += accel * subDt
        curX += v * subDt
    }
    val nextRemaining = -curX
    val disp = remainingPx - nextRemaining
    return if ((abs(nextRemaining) <= LYRICS_SCROLL_SETTLE_PX) &&
        (abs(v) <= LYRICS_SCROLL_SETTLE_VEL_PX_PER_SEC)
    ) {
        ScrollSpringStep(displacementPx = remainingPx, velocityPxPerSec = 0f, settled = true)
    } else {
        ScrollSpringStep(displacementPx = disp, velocityPxPerSec = v, settled = false)
    }
}

internal fun computeLyricScrollDeltaPx(
    targetIdx: Int,
    layoutInfo: LazyListLayoutInfo,
    desiredVisualCenterPx: Float,
): Float? {
    val visibleItems = layoutInfo.visibleItemsInfo
    if (visibleItems.isEmpty()) return null
    val beforePadPx = layoutInfo.beforeContentPadding
    val visibleItem = visibleItems.firstOrNull { it.index == targetIdx }
    if (visibleItem != null) {
        val actualVisualCenterPx = visibleItem.offset + beforePadPx + (visibleItem.size / 2f)
        return actualVisualCenterPx - desiredVisualCenterPx
    }
    val first = visibleItems.first()
    val last = visibleItems.last()
    val avgSizePx = (visibleItems.sumOf { it.size }.toFloat() / visibleItems.size.toFloat()) +
        layoutInfo.mainAxisItemSpacing.toFloat()
    val approxCenterPx = if (targetIdx < first.index) {
        val linesAbove = first.index - targetIdx
        first.offset + beforePadPx - (linesAbove * avgSizePx) + (avgSizePx * 0.5f)
    } else {
        val linesBelow = targetIdx - last.index
        last.offset + beforePadPx + last.size + ((linesBelow - 1) * avgSizePx) + (avgSizePx * 0.5f)
    }
    return approxCenterPx - desiredVisualCenterPx
}

internal fun shouldResetLyricsBrowseState(
    wasPanelOpen: Boolean,
    isPanelOpen: Boolean,
): Boolean = !wasPanelOpen && isPanelOpen

internal fun isLyricsListNonScrollable(
    totalItemsCount: Int,
    hasVisibleItems: Boolean,
    canScrollForward: Boolean,
    canScrollBackward: Boolean,
    viewportReady: Boolean = true,
): Boolean = viewportReady && (totalItemsCount > 0) && hasVisibleItems && !canScrollForward && !canScrollBackward

internal fun shouldShowOffscreenSyncButton(
    autoScrollEnabled: Boolean,
    isManualBrowsing: Boolean,
    isPanelActive: Boolean,
    hasInitialSnapped: Boolean,
    viewportReady: Boolean,
    hasVisibleItems: Boolean,
    targetIndex: Int,
    isTargetVisible: Boolean,
): Boolean {
    if (autoScrollEnabled || isManualBrowsing || !viewportReady || !hasVisibleItems || (targetIndex < 0)) {
        return false
    }
    if (isPanelActive && !hasInitialSnapped) return false
    return !isTargetVisible
}

internal fun isScrollStepStalledAtEdge(
    displacementPx: Float,
    consumedPx: Float,
): Boolean = (abs(displacementPx) > 0.05f) && (abs(consumedPx) < 0.01f)

private suspend fun snapLyricToCenter(
    listState: LazyListState,
    targetIdx: Int,
    desiredScrollOffset: Int,
    desiredVisualCenterPx: Float,
): Boolean = try {
    listState.scrollToItem(index = targetIdx, scrollOffset = desiredScrollOffset)
    val landedDelta = computeLyricScrollDeltaPx(
        targetIdx = targetIdx,
        layoutInfo = listState.layoutInfo,
        desiredVisualCenterPx = desiredVisualCenterPx,
    )
    if ((landedDelta != null) && (abs(landedDelta) > 2f)) {
        listState.scrollBy(landedDelta)
    }
    true
} catch (_: CancellationException) {
    currentCoroutineContext().ensureActive()
    false
}

private suspend fun CoroutineScope.stepLyricsSmoothScrollFrameLoop(
    listState: LazyListState,
    getTargetIdx: () -> Int,
    getViewportHeightPx: () -> Int,
    isAutoScrollActive: () -> Boolean,
    getVelocity: () -> Float,
    setVelocity: (Float) -> Unit,
): Long {
    var settledTargetIdx = -1
    var missedTargetIdx = -1
    var stalledEdgeFrames = 0
    listState.scroll {
        var lastFrameNanos = withFrameNanos { it }
        while (isActive) {
            val frameNanos = withFrameNanos { it }
            val dtSec = (frameNanos - lastFrameNanos).coerceAtLeast(1_000_000L) / NANOS_PER_SEC_FLOAT
            lastFrameNanos = frameNanos
            val currentTarget = getTargetIdx()
            val currentVh = getViewportHeightPx()
            if ((currentTarget < 0) || (currentVh <= 0) || !isAutoScrollActive()) {
                setVelocity(0f)
                settledTargetIdx = currentTarget
                break
            }
            val targetDelta = computeLyricScrollDeltaPx(
                targetIdx = currentTarget,
                layoutInfo = listState.layoutInfo,
                desiredVisualCenterPx = currentVh * ACTIVE_LINE_CENTER_FRACTION,
            )
            if (targetDelta == null) {
                setVelocity(0f)
                missedTargetIdx = currentTarget
                break
            }
            val step = stepLyricsScrollSpring(
                remainingPx = targetDelta,
                velocityPxPerSec = getVelocity(),
                dtSec = dtSec,
            )
            setVelocity(step.velocityPxPerSec)
            val consumed = scrollBy(step.displacementPx)
            val hitEdge = (abs(step.displacementPx) > 0.5f) && (abs(consumed) < 0.1f)
            stalledEdgeFrames = if (isScrollStepStalledAtEdge(step.displacementPx, consumed)) {
                stalledEdgeFrames + 1
            } else {
                0
            }
            if (step.settled || hitEdge || (stalledEdgeFrames >= STALLED_EDGE_FRAME_THRESHOLD)) {
                setVelocity(0f)
                settledTargetIdx = currentTarget
                break
            }
        }
    }
    return androidx.compose.ui.util.packInts(settledTargetIdx, missedTargetIdx)
}

private suspend fun CoroutineScope.runLyricsSmoothScrollLoop(
    listState: LazyListState,
    getTargetIdx: () -> Int,
    getViewportHeightPx: () -> Int,
    isAutoScrollActive: () -> Boolean,
    getVelocity: () -> Float,
    setVelocity: (Float) -> Unit,
    onFinished: (Job?) -> Unit = {},
) {
    val currentJob = coroutineContext[Job]
    var offscreenSnapTarget = -1
    try {
        while (isActive) {
            val packed = stepLyricsSmoothScrollFrameLoop(
                listState = listState,
                getTargetIdx = getTargetIdx,
                getViewportHeightPx = getViewportHeightPx,
                isAutoScrollActive = isAutoScrollActive,
                getVelocity = getVelocity,
                setVelocity = setVelocity,
            )
            val settledTargetIdx = androidx.compose.ui.util.unpackInt1(packed)
            val missedTargetIdx = androidx.compose.ui.util.unpackInt2(packed)
            val vh = getViewportHeightPx()
            if ((missedTargetIdx >= 0) && (missedTargetIdx != offscreenSnapTarget) && isAutoScrollActive() && (vh > 0)) {
                offscreenSnapTarget = missedTargetIdx
                listState.scrollToItem(index = missedTargetIdx)
                listState.scroll {
                    val snapDelta = computeLyricScrollDeltaPx(
                        targetIdx = missedTargetIdx,
                        layoutInfo = listState.layoutInfo,
                        desiredVisualCenterPx = vh * ACTIVE_LINE_CENTER_FRACTION,
                    )
                    if ((snapDelta != null) && (abs(snapDelta) > 2f)) {
                        scrollBy(snapDelta)
                    }
                }
                continue
            }
            val nextTarget = getTargetIdx()
            if ((nextTarget < 0) || !isAutoScrollActive() || (nextTarget == settledTargetIdx) || (missedTargetIdx >= 0)) {
                break
            }
        }
    } finally {
        onFinished(currentJob)
    }
}

// ═══ Synced Lyrics Container & Content Engine ═══
@Composable
internal fun SyncedLyricsList(
    songId: Long,
    lyrics: LyricDocument,
    currentPositionMsFlow: StateFlow<Long>,
    isActive: Boolean,
    isPanelOpen: Boolean = isActive,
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
    onImportLyrics: () -> Unit = {},
) {
    var viewportHeightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                if (viewportHeightPx != size.height) viewportHeightPx = size.height
            },
    ) {
        val viewportHeightDp = with(density) { viewportHeightPx.toDp() }
        val topPad = if (viewportHeightPx > 0) (viewportHeightDp * 0.28f).coerceIn(28.dp, 130.dp) else 36.dp
        val minBottomPad = if (isCompact) 72.dp else 140.dp
        val toolbarClearancePad = syncButtonBottomPadding + 52.dp
        val computedBottomPad = when {
            viewportHeightPx > 0 -> (viewportHeightDp * 0.66f).coerceIn(minBottomPad, 420.dp)
            isCompact -> 110.dp
            else -> 200.dp
        }
        val bottomPad = maxOf(computedBottomPad, toolbarClearancePad)

        SyncedLyricsContent(
            songId = songId,
            lyrics = lyrics,
            currentPositionMsFlow = currentPositionMsFlow,
            isActive = isActive,
            isPanelOpen = isPanelOpen,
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
            onImportLyrics = onImportLyrics,
        )
    }
}

@Suppress("DestructuringDeclarationWithTooManyEntries")
@Composable
internal fun SyncedLyricsContent(
    songId: Long,
    lyrics: LyricDocument,
    currentPositionMsFlow: StateFlow<Long>,
    isActive: Boolean,
    isPanelOpen: Boolean = isActive,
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
    onImportLyrics: () -> Unit = {},
) {
    val isUiForeground = LocalIsUiForeground.current.value
    val isPanelActive = isActive && isUiForeground
    val wordSyncOffsetMs = -syncDelayMs.toLong()
    val lifecycleOwner = LocalLifecycleOwner.current
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val smoothPositionMsState = remember(songId) { mutableLongStateOf(currentPositionMsFlow.value) }
    val anchorPosRef = remember(songId) {
        longArrayOf(currentPositionMsFlow.value, SystemClock.elapsedRealtimeNanos())
    }
    val hasClockAdvancedRef = remember(songId) { booleanArrayOf(currentPositionMsFlow.value > 0L) }
    val interludeGaps = remember(lyrics.lines, lyrics.isWordSynced) {
        computeInterludeGaps(lyrics.lines, lyrics.isWordSynced)
    }
    val transitionIndex = remember(lyrics.lines, lyrics.blankTimestampsMs, lyrics.isWordSynced) {
        buildLyricStateTransitionIndex(
            lines = lyrics.lines,
            blankTimestampsMs = lyrics.blankTimestampsMs,
            anticipationMs = SYNC_ANTICIPATION_MS,
            isWordSynced = lyrics.isWordSynced,
        )
    }
    SyncedLyricsSmoothClockEffect(
        songId = songId,
        lyrics = lyrics,
        currentPositionMsFlow = currentPositionMsFlow,
        isPanelActive = isPanelActive,
        isPlaying = isPlaying,
        animationsEnabled = animationsEnabled,
        lifecycleOwner = lifecycleOwner,
        anchorPosRef = anchorPosRef,
        hasClockAdvancedRef = hasClockAdvancedRef,
        smoothPositionMsState = smoothPositionMsState,
        hasInterludeDots = interludeGaps.isNotEmpty(),
        wordSyncOffsetMs = wordSyncOffsetMs,
        transitionIndex = transitionIndex,
    )

    val activeStateHolder: State<ActiveLyricState> = remember(
        songId,
        isPanelActive,
        smoothPositionMsState,
        lyrics.lines,
        lyrics.blankTimestampsMs,
        lyrics.isWordSynced,
        wordSyncOffsetMs,
    ) {
        mutableStateOf(
            resolveActiveLyricState(
                lines = lyrics.lines,
                positionMs = Snapshot.withoutReadObservation { smoothPositionMsState.longValue } + wordSyncOffsetMs,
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
                smoothPositionMsState,
                transitionIndex,
                lifecycleOwner,
                lyrics.lines,
                lyrics.blankTimestampsMs,
                lyrics.isWordSynced,
                wordSyncOffsetMs,
            ) {
                lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    val validWindow = longArrayOf(Long.MAX_VALUE, Long.MIN_VALUE)
                    snapshotFlow { smoothPositionMsState.longValue }.collect { pos ->
                        val effectivePosMs = pos + wordSyncOffsetMs
                        if ((effectivePosMs >= validWindow[0]) && (effectivePosMs < validWindow[1])) {
                            return@collect
                        }
                        val next = PerfTrace.section("PD:UI:ResolveActiveLyric") {
                            transitionIndex.fillWindow(effectivePosMs, validWindow)
                            resolveActiveLyricState(
                                lines = lyrics.lines,
                                positionMs = effectivePosMs,
                                blankTimestampsMs = lyrics.blankTimestampsMs,
                                anticipationMs = SYNC_ANTICIPATION_MS,
                                isWordSynced = lyrics.isWordSynced,
                            )
                        }
                        if (holder.value != next) holder.value = next
                    }
                }
            }
        }
    }

    val listState = rememberLazyListState()
    val isUserDragging by listState.interactionSource.collectIsDraggedAsState()
    var isManualBrowsing by remember(songId) { mutableStateOf(value = false) }
    var syncRequestNonce by remember(songId) { mutableIntStateOf(0) }
    var handledSyncNonce by remember(songId) { mutableIntStateOf(0) }
    var hasInitialSnapped by remember(songId) { mutableStateOf(value = false) }
    val panelOpenTracker = remember(songId) { booleanArrayOf(isPanelOpen) }
    if (shouldResetLyricsBrowseState(wasPanelOpen = panelOpenTracker[0], isPanelOpen = isPanelOpen)) {
        isManualBrowsing = false
        syncRequestNonce = 0
        handledSyncNonce = 0
        hasInitialSnapped = false
    }
    panelOpenTracker[0] = isPanelOpen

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
        baseTitleStyle.copy(fontSize = rawBaseSizeSp.sp, lineHeight = (rawBaseSizeSp * 1.38f).sp, fontWeight = FontWeight.SemiBold)
    }
    val bgMainStyle = remember(baseTitleStyle, bgBaseSizeSp) {
        baseTitleStyle.copy(fontSize = bgBaseSizeSp.sp, lineHeight = (bgBaseSizeSp * 1.38f).sp, fontWeight = FontWeight.Medium)
    }
    val subSizeSp = (rawBaseSizeSp * 0.72f).coerceAtLeast(12f)
    val bgSubSizeSp = (bgBaseSizeSp * 0.72f).coerceAtLeast(12f)
    val subStyle = remember(baseBodyStyle, subSizeSp) {
        baseBodyStyle.copy(fontSize = subSizeSp.sp, lineHeight = (subSizeSp * 1.38f).sp, fontWeight = FontWeight.Medium)
    }
    val bgSubStyle = remember(baseBodyStyle, bgSubSizeSp) {
        baseBodyStyle.copy(fontSize = bgSubSizeSp.sp, lineHeight = (bgSubSizeSp * 1.38f).sp, fontWeight = FontWeight.Medium)
    }

    LaunchedEffect(isUserDragging) {
        if (isUserDragging) isManualBrowsing = true
    }

    val showOffscreenSyncButton by remember(
        listState,
        activeStateHolder,
        autoScrollEnabled,
        isManualBrowsing,
        isPanelActive,
        viewportHeightPx,
    ) {
        derivedStateOf {
            val (highlightIndex, anchorIndex) = activeStateHolder.value
            val target = if (anchorIndex >= 0) anchorIndex else highlightIndex
            val visibleItems = listState.layoutInfo.visibleItemsInfo
            shouldShowOffscreenSyncButton(
                autoScrollEnabled = autoScrollEnabled,
                isManualBrowsing = isManualBrowsing,
                isPanelActive = isPanelActive,
                hasInitialSnapped = hasInitialSnapped,
                viewportReady = viewportHeightPx > 0,
                hasVisibleItems = visibleItems.isNotEmpty(),
                targetIndex = target,
                isTargetVisible = visibleItems.any { it.index == target },
            )
        }
    }

    val isListNonScrollable by remember(listState, viewportHeightPx) {
        derivedStateOf {
            val info = listState.layoutInfo
            isLyricsListNonScrollable(
                totalItemsCount = info.totalItemsCount,
                hasVisibleItems = info.visibleItemsInfo.isNotEmpty(),
                canScrollForward = listState.canScrollForward,
                canScrollBackward = listState.canScrollBackward,
                viewportReady = viewportHeightPx > 0,
            )
        }
    }

    val showSyncButton = lyrics.lines.isNotEmpty() && (isManualBrowsing || showOffscreenSyncButton || isListNonScrollable)

    val latestViewportHeightPx by rememberUpdatedState(viewportHeightPx)
    val latestAutoScrollEnabled by rememberUpdatedState(autoScrollEnabled)
    val latestManualBrowsing by rememberUpdatedState(isManualBrowsing)

    val focusTargetIdxState = remember(lyrics, activeStateHolder) {
        derivedStateOf {
            if (lyrics.lines.isEmpty()) return@derivedStateOf -1
            val (highlightIndex, anchorIndex, activeIndices) = activeStateHolder.value
            val raw = when {
                activeIndices.size > 1 -> {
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
            raw.coerceIn(0, lyrics.lines.lastIndex)
        }
    }
    val latestFocusTargetIdxState by rememberUpdatedState(focusTargetIdxState)

    LaunchedEffect(
        isPanelActive,
        fontSizeMode,
        displayMode,
        songId,
        lyrics,
        activeStateHolder,
        wordSyncOffsetMs,
        lifecycleOwner,
    ) {
        if (!isPanelActive || lyrics.lines.isEmpty()) return@LaunchedEffect
        var scrollVelocityPxPerSec = 0f
        var activeTargetIdx = -1
        var scrollJob: Job? = null

        fun cancelScrollJob() {
            scrollJob?.cancel()
            scrollJob = null
        }

        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                snapshotFlow {
                    val hasViewport = latestViewportHeightPx > 0
                    val target = latestFocusTargetIdxState.value
                    Triple(target, syncRequestNonce, (isManualBrowsing || !latestAutoScrollEnabled) to hasViewport)
                }
                    .distinctUntilChanged()
                    .collect { (targetIdx, nonce, flags) ->
                        val (pausedByUserOrSetting, hasViewport) = flags
                        val isExplicitSync = nonce != handledSyncNonce
                        if (isExplicitSync) {
                            handledSyncNonce = nonce
                        } else if (pausedByUserOrSetting) {
                            cancelScrollJob()
                            scrollVelocityPxPerSec = 0f
                            return@collect
                        }
                        if (!hasViewport || (targetIdx < 0)) return@collect
                        val vh = latestViewportHeightPx
                        if (vh <= 0) return@collect

                        activeTargetIdx = targetIdx
                        val desiredVisualCenterPx = vh * ACTIVE_LINE_CENTER_FRACTION
                        val layoutInfo = listState.layoutInfo
                        val beforePadPx = layoutInfo.beforeContentPadding
                        val estimatedHalfRowPx = with(density) { (if (isCompact) 18.dp else 24.dp).toPx() }
                        val desiredScrollOffset = (beforePadPx - (desiredVisualCenterPx - estimatedHalfRowPx)).toInt()
                        val allowSmoothScroll = motionConfigState.value.animationsEnabled
                        val firstVisibleIdx = layoutInfo.visibleItemsInfo.firstOrNull()?.index ?: listState.firstVisibleItemIndex
                        val isVisible = layoutInfo.visibleItemsInfo.any { it.index == targetIdx }
                        val isFarJump = !isVisible && (abs(targetIdx - firstVisibleIdx) > FAR_JUMP_LINE_THRESHOLD)

                        if (!hasInitialSnapped || !allowSmoothScroll || isFarJump) {
                            cancelScrollJob()
                            scrollVelocityPxPerSec = 0f
                            val snapped = snapLyricToCenter(
                                listState = listState,
                                targetIdx = targetIdx,
                                desiredScrollOffset = desiredScrollOffset,
                                desiredVisualCenterPx = desiredVisualCenterPx,
                            )
                            if (snapped) hasInitialSnapped = true
                            return@collect
                        }

                        if (scrollJob?.isActive == true) {
                            return@collect
                        }

                        scrollVelocityPxPerSec = 0f
                        scrollJob = launch {
                            runLyricsSmoothScrollLoop(
                                listState = listState,
                                getTargetIdx = { activeTargetIdx },
                                getViewportHeightPx = { latestViewportHeightPx },
                                isAutoScrollActive = { latestAutoScrollEnabled && !latestManualBrowsing },
                                getVelocity = { scrollVelocityPxPerSec },
                                setVelocity = { scrollVelocityPxPerSec = it },
                                onFinished = { finishedJob -> if (scrollJob === finishedJob) scrollJob = null },
                            )
                        }
                    }
            } finally {
                cancelScrollJob()
                scrollVelocityPxPerSec = 0f
            }
        }
    }

    val isCenteredAlign = alignmentMode == "center"
    val onSelectLine: (LyricLine) -> Unit = remember(
        haptic,
        syncDelayMs,
        onSeekToMs,
        anchorPosRef,
        hasClockAdvancedRef,
        smoothPositionMsState,
        activeStateHolder,
        lyrics.lines,
        lyrics.blankTimestampsMs,
        lyrics.isWordSynced,
        wordSyncOffsetMs,
    ) {
        { line ->
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            val lyricStartMs = resolveEffectiveLineStartMs(line, lyrics.isWordSynced)
            val seekTargetMs = (lyricStartMs + syncDelayMs.toLong()).coerceAtLeast(0L)
            anchorPosRef[0] = seekTargetMs
            anchorPosRef[1] = SystemClock.elapsedRealtimeNanos()
            hasClockAdvancedRef[0] = seekTargetMs > 0L
            smoothPositionMsState.longValue = seekTargetMs
            val mutableHolder = activeStateHolder as? androidx.compose.runtime.MutableState<ActiveLyricState>
            if (mutableHolder != null) {
                mutableHolder.value = resolveActiveLyricState(
                    lines = lyrics.lines,
                    positionMs = seekTargetMs + wordSyncOffsetMs,
                    blankTimestampsMs = lyrics.blankTimestampsMs,
                    anticipationMs = SYNC_ANTICIPATION_MS,
                    isWordSynced = lyrics.isWordSynced,
                )
            }
            isManualBrowsing = false
            syncRequestNonce++
            onSeekToMs(seekTargetMs)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        SyncedLyricsLazyList(
            songId = songId,
            lyrics = lyrics,
            listState = listState,
            activeStateHolder = activeStateHolder,
            isManualBrowsing = isManualBrowsing,
            animationsEnabled = animationsEnabled,
            isCompact = isCompact,
            isTabletExpanded = isTabletExpanded,
            topPad = topPad,
            bottomPad = bottomPad,
            edgeFadeTopColor = edgeFadeTopColor,
            edgeFadeBottomColor = edgeFadeBottomColor,
            mainStyle = mainStyle,
            bgMainStyle = bgMainStyle,
            romanizationStyle = subStyle,
            bgRomanizationStyle = bgSubStyle,
            translationStyle = subStyle,
            bgTranslationStyle = bgSubStyle,
            alignmentMode = alignmentMode,
            isCenteredAlign = isCenteredAlign,
            primaryContentColor = primaryContentColor,
            smoothPositionMsState = smoothPositionMsState,
            wordSyncOffsetMs = wordSyncOffsetMs,
            displayMode = displayMode,
            interludeGaps = interludeGaps,
            isPlaying = isPlaying,
            onSelectLine = onSelectLine,
        )

        SyncedLyricsFloatingToolbar(
            visible = showSyncButton,
            animationsEnabled = animationsEnabled,
            syncButtonBottomPadding = syncButtonBottomPadding,
            syncButtonOffsetYPxProvider = syncButtonOffsetYPxProvider,
            displayMode = displayMode,
            canTransliterate = canTransliterate,
            canTranslate = canTranslate,
            isEnhancing = isEnhancing,
            canUpgradeWithByok = canUpgradeWithByok,
            canAdjustSyncDelay = canAdjustSyncDelay,
            primaryContentColor = primaryContentColor,
            chipContainerColor = chipContainerColor,
            chipContentColor = chipContentColor,
            onCycleDisplayMode = onCycleDisplayMode,
            onUpgradeWithByok = onUpgradeWithByok,
            onOpenSyncDelayDialog = onOpenSyncDelayDialog,
            onReloadLyrics = onReloadLyrics,
            onImportLyrics = onImportLyrics,
            onSyncNow = {
                isManualBrowsing = false
                syncRequestNonce++
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}
