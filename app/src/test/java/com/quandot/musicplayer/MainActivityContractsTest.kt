/** MainActivityContractsTest — Unit tests for MainActivity routing, security, locale, hardware key, and system bar policies. */
package com.quandot.musicplayer

import android.content.Intent
import android.content.res.Configuration
import android.hardware.usb.UsbManager
import android.view.KeyEvent
import android.view.View
import androidx.compose.ui.graphics.Color
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class MainActivityContractsTest {

    @Test
    fun resolveDarkTheme_honorsExplicitModesAndSystemFallback() {
        assertFalse(resolveDarkTheme("light", isSystemDark = true))
        assertTrue(resolveDarkTheme("dark", isSystemDark = false))
        assertTrue(resolveDarkTheme("system", isSystemDark = true))
        assertFalse(resolveDarkTheme("system", isSystemDark = false))
        assertTrue(resolveDarkTheme("unknown", isSystemDark = true))
    }

    @Test
    fun isColorDark_distinguishesDarkAndLightSurfaces() {
        assertTrue(isColorDark(Color.Black))
        assertTrue(isColorDark(Color(0xFF17130B)))
        assertFalse(isColorDark(Color.White))
        assertFalse(isColorDark(Color(0xFFFFF8F2)))
    }

    @Test
    fun isAllowedExternalAudioScheme_acceptsContentAndFileOnly() {
        assertTrue(isAllowedExternalAudioScheme("content"))
        assertTrue(isAllowedExternalAudioScheme("CONTENT"))
        assertTrue(isAllowedExternalAudioScheme("file"))
        assertTrue(isAllowedExternalAudioScheme("FILE"))
        assertFalse(isAllowedExternalAudioScheme(null))
        assertFalse(isAllowedExternalAudioScheme(""))
        assertFalse(isAllowedExternalAudioScheme("http"))
        assertFalse(isAllowedExternalAudioScheme("https"))
        assertFalse(isAllowedExternalAudioScheme("intent"))
        assertFalse(isAllowedExternalAudioScheme("javascript"))
    }

    @Test
    fun isUsbDeviceAttachedAction_matchesOnlySystemUsbAttachAction() {
        assertTrue(isUsbDeviceAttachedAction(UsbManager.ACTION_USB_DEVICE_ATTACHED))
        assertFalse(isUsbDeviceAttachedAction(Intent.ACTION_MAIN))
        assertFalse(isUsbDeviceAttachedAction(Intent.ACTION_VIEW))
        assertFalse(isUsbDeviceAttachedAction(null))
        assertFalse(isUsbDeviceAttachedAction(""))
    }

    @Test
    fun shouldFinishDuplicateLauncherTask_finishesOnlyNonRootLauncherMain() {
        assertTrue(
            shouldFinishDuplicateLauncherTask(
                isTaskRoot = false,
                action = Intent.ACTION_MAIN,
                hasLauncherCategory = true,
            ),
        )
        assertFalse(
            shouldFinishDuplicateLauncherTask(
                isTaskRoot = true,
                action = Intent.ACTION_MAIN,
                hasLauncherCategory = true,
            ),
        )
        assertFalse(
            shouldFinishDuplicateLauncherTask(
                isTaskRoot = false,
                action = Intent.ACTION_VIEW,
                hasLauncherCategory = false,
            ),
        )
        assertFalse(
            shouldFinishDuplicateLauncherTask(
                isTaskRoot = false,
                action = null,
                hasLauncherCategory = true,
            ),
        )
    }

    @Test
    fun classifyDirectUsbVolumeKey_handlesVolumeKeysAndIgnoresOthers() {
        assertEquals(
            DirectUsbVolumeAction.STEP_UP,
            classifyDirectUsbVolumeKey(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, repeatCount = 0),
        )
        assertEquals(
            DirectUsbVolumeAction.STEP_UP,
            classifyDirectUsbVolumeKey(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, repeatCount = 3),
        )
        assertEquals(
            DirectUsbVolumeAction.CONSUME_ONLY,
            classifyDirectUsbVolumeKey(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_UP, repeatCount = 0),
        )
        assertEquals(
            DirectUsbVolumeAction.STEP_DOWN,
            classifyDirectUsbVolumeKey(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, repeatCount = 0),
        )
        assertEquals(
            DirectUsbVolumeAction.CONSUME_ONLY,
            classifyDirectUsbVolumeKey(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, repeatCount = 0),
        )
        assertEquals(
            DirectUsbVolumeAction.TOGGLE_MUTE,
            classifyDirectUsbVolumeKey(KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.ACTION_DOWN, repeatCount = 0),
        )
        assertEquals(
            DirectUsbVolumeAction.CONSUME_ONLY,
            classifyDirectUsbVolumeKey(KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.ACTION_DOWN, repeatCount = 1),
        )
        assertEquals(
            DirectUsbVolumeAction.CONSUME_ONLY,
            classifyDirectUsbVolumeKey(KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.ACTION_UP, repeatCount = 0),
        )
        assertEquals(
            DirectUsbVolumeAction.PASSTHROUGH,
            classifyDirectUsbVolumeKey(KeyEvent.KEYCODE_BACK, KeyEvent.ACTION_DOWN, repeatCount = 0),
        )
        assertEquals(
            DirectUsbVolumeAction.PASSTHROUGH,
            classifyDirectUsbVolumeKey(KeyEvent.KEYCODE_SPACE, KeyEvent.ACTION_DOWN, repeatCount = 0),
        )
    }

    @Test
    fun needsLocaleOverlay_skipsOverlayWhenLocaleAndDirectionAlreadyMatch() {
        assertFalse(
            needsLocaleOverlay(
                currentLang = "en",
                currentCountry = "US",
                currentScript = "",
                currentLayoutDir = View.LAYOUT_DIRECTION_LTR,
                targetLocale = Locale.ENGLISH,
                expectedLayoutDir = View.LAYOUT_DIRECTION_LTR,
            ),
        )
        assertFalse(
            needsLocaleOverlay(
                currentLang = "in",
                currentCountry = "ID",
                currentScript = "",
                currentLayoutDir = View.LAYOUT_DIRECTION_LTR,
                targetLocale = Locale.forLanguageTag("id"),
                expectedLayoutDir = View.LAYOUT_DIRECTION_LTR,
            ),
        )
        assertFalse(
            needsLocaleOverlay(
                currentLang = "no",
                currentCountry = "NO",
                currentScript = "",
                currentLayoutDir = View.LAYOUT_DIRECTION_LTR,
                targetLocale = Locale.forLanguageTag("nb"),
                expectedLayoutDir = View.LAYOUT_DIRECTION_LTR,
            ),
        )
        assertTrue(
            needsLocaleOverlay(
                currentLang = "zh",
                currentCountry = "CN",
                currentScript = "",
                currentLayoutDir = View.LAYOUT_DIRECTION_LTR,
                targetLocale = Locale.TRADITIONAL_CHINESE,
                expectedLayoutDir = View.LAYOUT_DIRECTION_LTR,
            ),
        )
        assertTrue(
            needsLocaleOverlay(
                currentLang = "ar",
                currentCountry = "SA",
                currentScript = "",
                currentLayoutDir = View.LAYOUT_DIRECTION_LTR,
                targetLocale = Locale.forLanguageTag("ar"),
                expectedLayoutDir = View.LAYOUT_DIRECTION_RTL,
            ),
        )
        assertTrue(
            needsLocaleOverlay(
                currentLang = "th",
                currentCountry = "TH",
                currentScript = "",
                currentLayoutDir = View.LAYOUT_DIRECTION_LTR,
                targetLocale = Locale.ENGLISH,
                expectedLayoutDir = View.LAYOUT_DIRECTION_LTR,
            ),
        )
    }

    @Test
    fun computeSystemBarUpdate_skipsRedundantIpcOnDialogDismissAndRehidesInImmersiveMode() {
        val initial = computeSystemBarUpdate(
            initialized = false,
            prevStatusDark = false,
            prevNavDark = false,
            prevHideSystemBars = false,
            prevOrientation = Configuration.ORIENTATION_UNDEFINED,
            prevFocused = false,
            isStatusDark = true,
            isNavDark = true,
            hideSystemBars = false,
            orientation = Configuration.ORIENTATION_PORTRAIT,
            isWindowFocused = true,
        )
        assertTrue(initial.hasWork)
        assertTrue(initial.updateWindowFlags)
        assertTrue(initial.updateBehavior)
        assertTrue(initial.updatePolarity)
        assertTrue(initial.updateVisibility)

        val focusRegainedNormal = computeSystemBarUpdate(
            initialized = true,
            prevStatusDark = true,
            prevNavDark = true,
            prevHideSystemBars = false,
            prevOrientation = Configuration.ORIENTATION_PORTRAIT,
            prevFocused = false,
            isStatusDark = true,
            isNavDark = true,
            hideSystemBars = false,
            orientation = Configuration.ORIENTATION_PORTRAIT,
            isWindowFocused = true,
        )
        assertFalse(focusRegainedNormal.hasWork)

        val focusRegainedImmersive = computeSystemBarUpdate(
            initialized = true,
            prevStatusDark = true,
            prevNavDark = true,
            prevHideSystemBars = true,
            prevOrientation = Configuration.ORIENTATION_LANDSCAPE,
            prevFocused = false,
            isStatusDark = true,
            isNavDark = true,
            hideSystemBars = true,
            orientation = Configuration.ORIENTATION_LANDSCAPE,
            isWindowFocused = true,
        )
        assertTrue(focusRegainedImmersive.hasWork)
        assertFalse(focusRegainedImmersive.updateWindowFlags)
        assertTrue(focusRegainedImmersive.updateBehavior)
        assertTrue(focusRegainedImmersive.updatePolarity)
        assertTrue(focusRegainedImmersive.updateVisibility)

        val polarityOnly = computeSystemBarUpdate(
            initialized = true,
            prevStatusDark = true,
            prevNavDark = true,
            prevHideSystemBars = false,
            prevOrientation = Configuration.ORIENTATION_PORTRAIT,
            prevFocused = true,
            isStatusDark = false,
            isNavDark = true,
            hideSystemBars = false,
            orientation = Configuration.ORIENTATION_PORTRAIT,
            isWindowFocused = true,
        )
        assertTrue(polarityOnly.hasWork)
        assertFalse(polarityOnly.updateWindowFlags)
        assertFalse(polarityOnly.updateBehavior)
        assertTrue(polarityOnly.updatePolarity)
        assertFalse(polarityOnly.updateVisibility)
    }

    @Test
    fun shouldRunAutoLibraryScanOnLaunch_requiresFreshLaunchWithoutRunningServicesOrActiveHost() {
        assertTrue(
            shouldRunAutoLibraryScanOnLaunch(
                isFreshLaunch = true,
                hasRunningService = false,
                hasActiveActivity = false,
            ),
        )
        assertFalse(
            shouldRunAutoLibraryScanOnLaunch(
                isFreshLaunch = true,
                hasRunningService = true,
                hasActiveActivity = false,
            ),
        )
        assertFalse(
            shouldRunAutoLibraryScanOnLaunch(
                isFreshLaunch = true,
                hasRunningService = false,
                hasActiveActivity = true,
            ),
        )
        assertFalse(
            shouldRunAutoLibraryScanOnLaunch(
                isFreshLaunch = false,
                hasRunningService = false,
                hasActiveActivity = false,
            ),
        )
        assertFalse(
            shouldRunAutoLibraryScanOnLaunch(
                isFreshLaunch = false,
                hasRunningService = true,
                hasActiveActivity = true,
            ),
        )
    }
}
