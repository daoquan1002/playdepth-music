package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FastDropdownPlacementEngineTest {

    @Test
    fun defaultMenuOffset_leaves6DpVerticalGap() {
        assertEquals(6.dp, FAST_MENU_OFFSET.y)
    }

    @Test
    fun calculateFastMenuPlacement_appliesTopSpacingBelowAnchorAndAboveWhenFlipped() {
        val density = Density(density = 2f) // 6.dp == 12 px
        val windowSize = IntSize(width = 800, height = 1000)
        val menuSize = IntSize(width = 240, height = 200)

        val topAnchor = IntRect(left = 600, top = 100, right = 680, bottom = 148)
        val belowPlacement = calculateFastMenuPlacement(
            anchorBounds = topAnchor,
            windowSize = windowSize,
            layoutDirection = LayoutDirection.Ltr,
            menuSize = menuSize,
            contentOffset = FAST_MENU_OFFSET,
            density = density,
            margin = FAST_WINDOW_MARGIN,
        )
        assertFalse(belowPlacement.openedAbove)
        assertEquals(topAnchor.bottom + 12, belowPlacement.offset.y)

        val bottomAnchor = IntRect(left = 600, top = 860, right = 680, bottom = 908)
        val abovePlacement = calculateFastMenuPlacement(
            anchorBounds = bottomAnchor,
            windowSize = windowSize,
            layoutDirection = LayoutDirection.Ltr,
            menuSize = menuSize,
            contentOffset = FAST_MENU_OFFSET,
            density = density,
            margin = FAST_WINDOW_MARGIN,
        )
        assertTrue(abovePlacement.openedAbove)
        assertEquals(bottomAnchor.top - 12 - menuSize.height, abovePlacement.offset.y)
    }
}
