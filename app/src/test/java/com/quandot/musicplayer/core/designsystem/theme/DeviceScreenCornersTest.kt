/** DeviceScreenCornersTest — Unit tests for hardware rounded corner radius resolution. */
package com.quandot.musicplayer.core.designsystem.theme

import org.junit.Assert.assertEquals
import org.junit.Test

// ═══ Unit Tests ═══
class DeviceScreenCornersTest {

    @Test
    fun resolveTransitionCornerRadiiPx_usesFallbackWhenAllHardwareRadiiAreZero() {
        val resolved = resolveTransitionCornerRadiiPx(
            topLeft = 0,
            topRight = 0,
            bottomRight = 0,
            bottomLeft = 0,
            fallbackPx = 72f,
        )
        assertEquals(72f, resolved.topLeft, 0.001f)
        assertEquals(72f, resolved.topRight, 0.001f)
        assertEquals(72f, resolved.bottomRight, 0.001f)
        assertEquals(72f, resolved.bottomLeft, 0.001f)
    }

    @Test
    fun resolveTransitionCornerRadiiPx_preservesSymmetricHardwareRadii() {
        val resolved = resolveTransitionCornerRadiiPx(
            topLeft = 96,
            topRight = 96,
            bottomRight = 96,
            bottomLeft = 96,
            fallbackPx = 72f,
        )
        assertEquals(96f, resolved.topLeft, 0.001f)
        assertEquals(96f, resolved.topRight, 0.001f)
        assertEquals(96f, resolved.bottomRight, 0.001f)
        assertEquals(96f, resolved.bottomLeft, 0.001f)
    }

    @Test
    fun resolveTransitionCornerRadiiPx_preservesAsymmetricHardwareRadiiAndClampsNegatives() {
        val resolved = resolveTransitionCornerRadiiPx(
            topLeft = 108,
            topRight = 108,
            bottomRight = 64,
            bottomLeft = -5,
            fallbackPx = 72f,
        )
        assertEquals(108f, resolved.topLeft, 0.001f)
        assertEquals(108f, resolved.topRight, 0.001f)
        assertEquals(64f, resolved.bottomRight, 0.001f)
        assertEquals(0f, resolved.bottomLeft, 0.001f)
    }

    @Test
    fun resolveTransitionCornerRadiiPx_omitsBottomCornersWhenDisabledForHardwareAndFallback() {
        val hardware = resolveTransitionCornerRadiiPx(
            topLeft = 108,
            topRight = 96,
            bottomRight = 84,
            bottomLeft = 84,
            fallbackPx = 72f,
            includeBottomCorners = false,
        )
        assertEquals(108f, hardware.topLeft, 0.001f)
        assertEquals(96f, hardware.topRight, 0.001f)
        assertEquals(0f, hardware.bottomRight, 0.001f)
        assertEquals(0f, hardware.bottomLeft, 0.001f)

        val fallback = resolveTransitionCornerRadiiPx(
            topLeft = 0,
            topRight = 0,
            bottomRight = 0,
            bottomLeft = 0,
            fallbackPx = 72f,
            includeBottomCorners = false,
        )
        assertEquals(72f, fallback.topLeft, 0.001f)
        assertEquals(72f, fallback.topRight, 0.001f)
        assertEquals(0f, fallback.bottomRight, 0.001f)
        assertEquals(0f, fallback.bottomLeft, 0.001f)
    }

    @Test
    fun resolveUniformTransitionCornerRadiusPx_unifiesAllFourCornersAcrossDisplays() {
        assertEquals(
            96f,
            resolveUniformTransitionCornerRadiusPx(
                topLeft = 96,
                topRight = 96,
                bottomRight = 96,
                bottomLeft = 96,
                fallbackPx = 72f,
            ),
            0.001f,
        )
        assertEquals(
            108f,
            resolveUniformTransitionCornerRadiusPx(
                topLeft = 108,
                topRight = 96,
                bottomRight = 64,
                bottomLeft = 64,
                fallbackPx = 72f,
            ),
            0.001f,
        )
        assertEquals(
            84f,
            resolveUniformTransitionCornerRadiusPx(
                topLeft = 0,
                topRight = 0,
                bottomRight = 84,
                bottomLeft = 72,
                fallbackPx = 72f,
            ),
            0.001f,
        )
        assertEquals(
            72f,
            resolveUniformTransitionCornerRadiusPx(
                topLeft = 0,
                topRight = -4,
                bottomRight = 0,
                bottomLeft = 0,
                fallbackPx = 72f,
            ),
            0.001f,
        )
    }
}
