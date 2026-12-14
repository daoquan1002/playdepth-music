/**
 * QueueUtilsTest — Unit tests for queue display position resolution and index math.
 *
 * @remarks
 * Verifies 1-based queue position formatting boundaries (empty queue, first/middle/last item,
 * and out-of-range indices during transient queue transitions).
 *
 * @see resolveQueueDisplayPosition
 */
package com.quandot.musicplayer.core.common

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueUtilsTest {

    @Test
    fun `resolveQueueDisplayPosition returns 1-based position for valid indices`() {
        assertEquals(1, resolveQueueDisplayPosition(currentIndex = 0, totalCount = 12))
        assertEquals(5, resolveQueueDisplayPosition(currentIndex = 4, totalCount = 12))
        assertEquals(12, resolveQueueDisplayPosition(currentIndex = 11, totalCount = 12))
        assertEquals(1, resolveQueueDisplayPosition(currentIndex = 0, totalCount = 1))
    }

    @Test
    fun `resolveQueueDisplayPosition returns 0 for empty queue or out-of-range indices`() {
        assertEquals(0, resolveQueueDisplayPosition(currentIndex = 0, totalCount = 0))
        assertEquals(0, resolveQueueDisplayPosition(currentIndex = -1, totalCount = 0))
        assertEquals(0, resolveQueueDisplayPosition(currentIndex = -1, totalCount = 12))
        assertEquals(0, resolveQueueDisplayPosition(currentIndex = 12, totalCount = 12))
        assertEquals(0, resolveQueueDisplayPosition(currentIndex = 0, totalCount = -3))
    }
}
