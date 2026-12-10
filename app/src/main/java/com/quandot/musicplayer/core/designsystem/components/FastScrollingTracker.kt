/**
 * FastScrollingTracker — Fast-scroller fling gesture detection and state sharing across lazy lists & grids.
 *
 * @remarks
 * Tracks list/grid scroll velocity to report whether an enclosing lazy view is undergoing a high-velocity fling.
 * Exposing a `State<Boolean>` via [LocalFastScrollingState] defers high-res bitmap decoding until scrolling settles,
 * avoiding dropped frames during rapid list scrubs.
 *
 * @see AlbumArtImage
 * @see LibraryFastScroller
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import android.os.SystemClock
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.math.abs

// ═══ Fling Threshold Constants ═══
internal const val FAST_FLING_INDEX_JUMP_THRESHOLD: Int = 3
internal const val FAST_FLING_WINDOW_MS: Long = 65L
internal const val SLOW_SCROLL_SETTLE_MS: Long = 90L

// ═══ Fast-Scrolling Composition Local ═══

/**
 * Provides a stable [State] reference reporting whether an enclosing lazy list/grid is currently
 * undergoing a high-velocity fling or fast-scroller scrub.
 */
val LocalFastScrollingState = staticCompositionLocalOf<State<Boolean>> {
    mutableStateOf(false)
}

// ═══ Fast-Scrolling Velocity Trackers ═══

/**
 * Observes [listState] visible item index jumps and velocity to track high-speed fling gestures.
 */
@Composable
fun rememberIsFastScrolling(listState: LazyListState): State<Boolean> {
    val fastState = remember(listState) { mutableStateOf(false) }
    LaunchedEffect(listState) {
        var lastIdx = listState.firstVisibleItemIndex
        var lastTimeMs = SystemClock.uptimeMillis()
        snapshotFlow { listState.isScrollInProgress to listState.firstVisibleItemIndex }
            .collect { (scrolling, idx) ->
                if (!scrolling) {
                    fastState.value = false
                    lastIdx = idx
                    lastTimeMs = SystemClock.uptimeMillis()
                } else {
                    val now = SystemClock.uptimeMillis()
                    val dt = (now - lastTimeMs).coerceAtLeast(1L)
                    val delta = abs(idx - lastIdx)
                    if (delta >= FAST_FLING_INDEX_JUMP_THRESHOLD && dt <= FAST_FLING_WINDOW_MS) {
                        fastState.value = true
                        lastIdx = idx
                        lastTimeMs = now
                    } else if (delta > 0) {
                        if (dt >= SLOW_SCROLL_SETTLE_MS && delta <= 1) {
                            fastState.value = false
                        }
                        lastIdx = idx
                        lastTimeMs = now
                    }
                }
            }
    }
    return fastState
}

/**
 * Observes [gridState] visible item index jumps and velocity to track high-speed fling gestures.
 */
@Composable
fun rememberIsFastScrolling(gridState: LazyGridState): State<Boolean> {
    val fastState = remember(gridState) { mutableStateOf(false) }
    LaunchedEffect(gridState) {
        var lastIdx = gridState.firstVisibleItemIndex
        var lastTimeMs = SystemClock.uptimeMillis()
        snapshotFlow { gridState.isScrollInProgress to gridState.firstVisibleItemIndex }
            .collect { (scrolling, idx) ->
                if (!scrolling) {
                    fastState.value = false
                    lastIdx = idx
                    lastTimeMs = SystemClock.uptimeMillis()
                } else {
                    val now = SystemClock.uptimeMillis()
                    val dt = (now - lastTimeMs).coerceAtLeast(1L)
                    val delta = abs(idx - lastIdx)
                    if (delta >= FAST_FLING_INDEX_JUMP_THRESHOLD && dt <= FAST_FLING_WINDOW_MS) {
                        fastState.value = true
                        lastIdx = idx
                        lastTimeMs = now
                    } else if (delta > 0) {
                        if (dt >= SLOW_SCROLL_SETTLE_MS && delta <= 1) {
                            fastState.value = false
                        }
                        lastIdx = idx
                        lastTimeMs = now
                    }
                }
            }
    }
    return fastState
}
