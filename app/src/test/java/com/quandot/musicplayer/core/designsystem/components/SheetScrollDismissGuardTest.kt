/**
 * SheetScrollDismissGuardTest — Unit tests for handle-only ModalBottomSheet drag isolation.
 *
 * @remarks
 * Verifies that [SheetHandleOnlyNestedScrollConnection] consumes all vertical scroll/fling
 * deltas and [shouldAllowSheetValueChange] only permits gesture-driven dismissal when the touch
 * originated on the top pill handle.
 *
 * @see SheetHandleOnlyNestedScrollConnection
 * @see shouldAllowSheetValueChange
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.ui.geometry.Offset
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
}
