/** SheetScrollDismissGuardTest — Unit tests for handle-only ModalBottomSheet drag isolation. */
package com.quandot.musicplayer.core.designsystem.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══

class SheetScrollDismissGuardTest {

    @Test
    fun handleOnlyConnection_consumesAllVerticalScrollAndFling() {
        val postScroll = SheetHandleOnlyNestedScrollConnection.onPostScroll(
            consumed = Offset.Zero,
            available = Offset(x = 12f, y = 48f),
            source = NestedScrollSource.UserInput,
        )
        assertEquals(0f, postScroll.x, 0.001f)
        assertEquals(48f, postScroll.y, 0.001f)

        val postFling = runBlocking {
            SheetHandleOnlyNestedScrollConnection.onPostFling(
                consumed = Velocity.Zero,
                available = Velocity(x = 100f, y = 900f),
            )
        }
        assertEquals(0f, postFling.x, 0.001f)
        assertEquals(900f, postFling.y, 0.001f)
    }

    @Test
    fun sheetValueChange_allowsHiddenOnlyFromHandleOrProgrammaticDismiss() {
        assertFalse(
            shouldAllowSheetValueChange(
                targetIsHidden = true,
                isProgrammaticDismiss = false,
                allowGestureDismiss = false,
            ),
        )
        assertTrue(
            shouldAllowSheetValueChange(
                targetIsHidden = true,
                isProgrammaticDismiss = false,
                allowGestureDismiss = true,
            ),
        )
        assertTrue(
            shouldAllowSheetValueChange(
                targetIsHidden = true,
                isProgrammaticDismiss = true,
                allowGestureDismiss = false,
            ),
        )
        assertTrue(
            shouldAllowSheetValueChange(
                targetIsHidden = false,
                isProgrammaticDismiss = false,
                allowGestureDismiss = false,
            ),
        )
    }

    @Test
    fun resolveSheetScrimColor_usesBoostedAlphaInLightModeAndStandardInDarkMode() {
        val lightScrim = resolveSheetScrimColor(isDarkTheme = false)
        val darkScrim = resolveSheetScrimColor(isDarkTheme = true)

        assertEquals(Color.Black.copy(alpha = SHEET_SCRIM_ALPHA_LIGHT), lightScrim)
        assertEquals(Color.Black.copy(alpha = SHEET_SCRIM_ALPHA_DARK), darkScrim)
    }

    @Test
    fun resolveSheetSystemBarPolarity_keepsStatusIconsLightOverDarkScrimAndNavAlignedWithSurface() {
        val lightSheetSurface = Color(0xFFFDF9F3)
        val darkSheetSurface = Color(0xFF18130B)
        val amoledSurface = Color.Black

        val lightPolarity = resolveSheetSystemBarPolarity(
            sheetSurfaceColor = lightSheetSurface,
            scrimColor = resolveSheetScrimColor(isDarkTheme = false),
        )
        assertFalse(lightPolarity.lightStatusBars)
        assertTrue(lightPolarity.lightNavigationBars)

        val darkPolarity = resolveSheetSystemBarPolarity(
            sheetSurfaceColor = darkSheetSurface,
            scrimColor = resolveSheetScrimColor(isDarkTheme = true),
        )
        assertFalse(darkPolarity.lightStatusBars)
        assertFalse(darkPolarity.lightNavigationBars)

        val amoledPolarity = resolveSheetSystemBarPolarity(
            sheetSurfaceColor = amoledSurface,
            scrimColor = resolveSheetScrimColor(isDarkTheme = true),
        )
        assertFalse(amoledPolarity.lightStatusBars)
        assertFalse(amoledPolarity.lightNavigationBars)

        val transparentScrimPolarity = resolveSheetSystemBarPolarity(
            sheetSurfaceColor = lightSheetSurface,
            scrimColor = Color.Transparent,
        )
        assertTrue(transparentScrimPolarity.lightStatusBars)
        assertTrue(transparentScrimPolarity.lightNavigationBars)
    }

    @Test
    fun shouldDismissSheetOnRelease_checksPositionalVelocityAndShortSheetBounds() {
        assertFalse(
            shouldDismissSheetOnRelease(
                dragProgress = 0.95f,
                velocityYPx = 100f,
                sheetHeightPx = 1000f,
                positionalThresholdPx = 168f,
                velocityThresholdPx = 375f,
            ),
        )
        assertTrue(
            shouldDismissSheetOnRelease(
                dragProgress = 0.80f,
                velocityYPx = 0f,
                sheetHeightPx = 1000f,
                positionalThresholdPx = 168f,
                velocityThresholdPx = 375f,
            ),
        )
        assertTrue(
            shouldDismissSheetOnRelease(
                dragProgress = 0.96f,
                velocityYPx = 420f,
                sheetHeightPx = 1000f,
                positionalThresholdPx = 168f,
                velocityThresholdPx = 375f,
            ),
        )
        assertTrue(
            shouldDismissSheetOnRelease(
                dragProgress = 0.60f,
                velocityYPx = 0f,
                sheetHeightPx = 200f,
                positionalThresholdPx = 168f,
                velocityThresholdPx = 375f,
            ),
        )
        assertFalse(
            shouldDismissSheetOnRelease(
                dragProgress = Float.NaN,
                velocityYPx = 900f,
                sheetHeightPx = 0f,
                positionalThresholdPx = 168f,
                velocityThresholdPx = 375f,
            ),
        )
    }

    @Test
    fun resolveSheetCloseDurationMs_scalesProportionallyAndClampsEdges() {
        assertEquals(SHEET_CLOSE_DURATION_MS, resolveSheetCloseDurationMs(1f))
        assertEquals(130, resolveSheetCloseDurationMs(0.5f))
        assertEquals(MIN_SHEET_CLOSE_DURATION_MS, resolveSheetCloseDurationMs(0.1f))
        assertEquals(MIN_SHEET_CLOSE_DURATION_MS, resolveSheetCloseDurationMs(0f))
        assertEquals(MIN_SHEET_CLOSE_DURATION_MS, resolveSheetCloseDurationMs(Float.NaN))
        assertEquals(SHEET_SCRIM_DURATION_MS, resolveSheetCloseDurationMs(1.5f, SHEET_SCRIM_DURATION_MS))
    }

    @Test
    fun resolveSheetDismissVelocityProgressPerSec_preservesDownwardFlingAndClampsInvalidInputs() {
        assertEquals(0f, resolveSheetDismissVelocityProgressPerSec(velocityYPx = -300f, sheetHeightPx = 1000f), 0.0001f)
        assertEquals(0f, resolveSheetDismissVelocityProgressPerSec(velocityYPx = Float.NaN, sheetHeightPx = 1000f), 0.0001f)
        assertEquals(0f, resolveSheetDismissVelocityProgressPerSec(velocityYPx = 800f, sheetHeightPx = 0f), 0.0001f)
        assertEquals(-1.5f, resolveSheetDismissVelocityProgressPerSec(velocityYPx = 1500f, sheetHeightPx = 1000f), 0.0001f)
    }
}
