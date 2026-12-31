/** DragReorderHelpers — Shared drag-handle gesture detector and pure playlist draft mutation helpers. */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.unit.dp
import sh.calvin.reorderable.DragGestureDetector

import com.quandot.musicplayer.core.model.Song

// ═══ Constants & Gesture Detector ═══
private const val HANDLE_DRAG_SLOP_DP = 3f

/** Shared immediate drag detector for reorderable list handles on [PointerEventPass.Initial]. */
internal val ReorderableHandleDragDetector = object : DragGestureDetector {
    override suspend fun PointerInputScope.detect(
        onDragStart: (Offset) -> Unit,
        onDragEnd: () -> Unit,
        onDragCancel: () -> Unit,
        onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit,
    ) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            down.consume()
            val slopPx = with(this) { HANDLE_DRAG_SLOP_DP.dp.toPx() }
            var activePointerId = down.id
            var dragStarted = false
            var dragCompleted = false
            var accumulatedDelta = Offset.Zero
            try {
                while (true) {
                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == activePointerId }
                    if (change == null) {
                        val fallbackPointer = event.changes.firstOrNull { it.pressed }
                        if (fallbackPointer != null) {
                            activePointerId = fallbackPointer.id
                            continue
                        }
                        if (dragStarted) dragCompleted = true
                        break
                    }
                    if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                        val otherDown = event.changes.firstOrNull { it.id != activePointerId && it.pressed }
                        if (otherDown != null) {
                            activePointerId = otherDown.id
                            continue
                        }
                        if (dragStarted) {
                            change.consume()
                            dragCompleted = true
                        }
                        break
                    }
                    val delta = change.positionChangeIgnoreConsumed()
                    change.consume()
                    if (delta == Offset.Zero) continue
                    if (!dragStarted) {
                        accumulatedDelta += delta
                        if (accumulatedDelta.getDistance() < slopPx) continue
                        dragStarted = true
                        onDragStart(down.position)
                        onDrag(change, accumulatedDelta)
                    } else {
                        onDrag(change, delta)
                    }
                }
            } finally {
                if (dragStarted) {
                    if (dragCompleted) onDragEnd() else onDragCancel()
                }
            }
        }
    }
}

// ═══ Pure Draft List Helpers ═══

/** Reorders an immutable list by moving the item at [fromIndex] to [toIndex]. */
internal fun <T> moveDraftListItem(items: List<T>, fromIndex: Int, toIndex: Int): List<T> {
    if ((fromIndex !in items.indices) || (toIndex !in items.indices) || (fromIndex == toIndex)) {
        return items
    }
    return items.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
}

/** Returns a copy of [items] excluding any element matching [idSelector] == [targetId]. */
internal inline fun <T> removeDraftListItemById(
    items: List<T>,
    targetId: Long,
    idSelector: (T) -> Long,
): List<T> = items.filterNot { idSelector(it) == targetId }

/** Returns a copy of [items] excluding the track matching [songId]. */
internal fun removeSongFromDraftList(items: List<Song>, songId: Long): List<Song> =
    removeDraftListItemById(items, songId, Song::id)
