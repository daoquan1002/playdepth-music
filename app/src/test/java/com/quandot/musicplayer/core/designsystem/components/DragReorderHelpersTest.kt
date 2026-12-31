/** DragReorderHelpersTest — JVM unit tests for playlist draft reorder and item removal helpers. */
package com.quandot.musicplayer.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Test

// ═══ Unit Tests ═══
class DragReorderHelpersTest {

    private data class FakeTrack(val id: Long, val title: String)

    @Test
    fun moveDraftListItem_movesWithinBoundsAndIgnoresInvalidIndices() {
        val initial = listOf("A", "B", "C", "D")
        assertEquals(listOf("B", "C", "A", "D"), moveDraftListItem(initial, fromIndex = 0, toIndex = 2))
        assertEquals(listOf("D", "A", "B", "C"), moveDraftListItem(initial, fromIndex = 3, toIndex = 0))
        assertEquals(initial, moveDraftListItem(initial, fromIndex = 1, toIndex = 1))
        assertEquals(initial, moveDraftListItem(initial, fromIndex = -1, toIndex = 2))
        assertEquals(initial, moveDraftListItem(initial, fromIndex = 0, toIndex = 10))
    }

    @Test
    fun removeDraftListItemById_removesMatchingItemOnly() {
        val items = listOf(
            FakeTrack(1L, "One"),
            FakeTrack(2L, "Two"),
            FakeTrack(3L, "Three"),
        )
        val remaining = removeDraftListItemById(items, targetId = 2L, idSelector = FakeTrack::id)
        assertEquals(listOf(FakeTrack(1L, "One"), FakeTrack(3L, "Three")), remaining)
        assertEquals(items, removeDraftListItemById(items, targetId = 99L, idSelector = FakeTrack::id))
    }
}
