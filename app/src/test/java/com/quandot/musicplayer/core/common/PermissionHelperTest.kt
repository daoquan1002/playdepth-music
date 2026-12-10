/**
 * PermissionHelperTest — Unit tests for API-level storage and optional enhanced-access permission rules.
 *
 * @remarks
 * Verifies that `READ_EXTERNAL_STORAGE` (API <= 32) and `READ_MEDIA_AUDIO` (API 33+) act as the
 * sole mandatory gate to enter `MainActivity`, while `MANAGE_EXTERNAL_STORAGE` (API 30+) and
 * notifications remain strictly optional.
 *
 * @see PermissionHelper
 */
package com.quandot.musicplayer.core.common

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class PermissionHelperTest {

    @Test
    fun android10AndBelow_requiresOnlyLegacyReadStorage() {
        val denied = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.Q,
            legacyReadGranted = false,
            readMediaAudioGranted = false,
            isExternalStorageManager = false
        )
        assertFalse(denied.isRequiredGranted)
        assertFalse(denied.supportsAllFilesAccess)
        assertEquals(StoragePermissionStep.LEGACY_STORAGE, denied.nextRequiredStep)

        val granted = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.Q,
            legacyReadGranted = true,
            readMediaAudioGranted = false,
            isExternalStorageManager = false
        )
        assertTrue(granted.isRequiredGranted)
        assertTrue(granted.musicAndAudioGranted)
        assertTrue(granted.allFilesAccessGranted)
        assertFalse(granted.supportsAllFilesAccess)
        assertNull(granted.nextRequiredStep)
    }

    @Test
    fun android11And12_requiresLegacyReadStorage_allFilesAccessIsOptional() {
        val denied = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.R,
            legacyReadGranted = false,
            readMediaAudioGranted = false,
            isExternalStorageManager = false
        )
        assertFalse(denied.isRequiredGranted)
        assertTrue(denied.supportsAllFilesAccess)
        assertEquals(StoragePermissionStep.LEGACY_STORAGE, denied.nextRequiredStep)

        val audioOnly = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.S_V2,
            legacyReadGranted = true,
            readMediaAudioGranted = false,
            isExternalStorageManager = false
        )
        assertTrue(audioOnly.isRequiredGranted)
        assertTrue(audioOnly.musicAndAudioGranted)
        assertFalse(audioOnly.allFilesAccessGranted)
        assertTrue(audioOnly.supportsAllFilesAccess)
        assertNull(audioOnly.nextRequiredStep)

        val withEnhanced = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.S_V2,
            legacyReadGranted = true,
            readMediaAudioGranted = false,
            isExternalStorageManager = true
        )
        assertTrue(withEnhanced.isRequiredGranted)
        assertTrue(withEnhanced.allFilesAccessGranted)
        assertNull(withEnhanced.nextRequiredStep)
    }

    @Test
    fun android13Plus_requiresOnlyReadMediaAudio_allFilesAccessIsOptional() {
        val denied = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            legacyReadGranted = false,
            readMediaAudioGranted = false,
            isExternalStorageManager = false
        )
        assertFalse(denied.isRequiredGranted)
        assertTrue(denied.supportsAllFilesAccess)
        assertEquals(StoragePermissionStep.MUSIC_AND_AUDIO, denied.nextRequiredStep)

        // Granting only READ_MEDIA_AUDIO (without All Files Access) unlocks MainActivity
        val audioOnly = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            legacyReadGranted = false,
            readMediaAudioGranted = true,
            isExternalStorageManager = false
        )
        assertTrue(audioOnly.isRequiredGranted)
        assertTrue(audioOnly.musicAndAudioGranted)
        assertFalse(audioOnly.allFilesAccessGranted)
        assertTrue(audioOnly.supportsAllFilesAccess)
        assertNull(audioOnly.nextRequiredStep)

        // Optional Enhanced Access enabled alongside READ_MEDIA_AUDIO
        val audioAndEnhanced = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            legacyReadGranted = false,
            readMediaAudioGranted = true,
            isExternalStorageManager = true
        )
        assertTrue(audioAndEnhanced.isRequiredGranted)
        assertTrue(audioAndEnhanced.allFilesAccessGranted)
        assertNull(audioAndEnhanced.nextRequiredStep)
    }

    @Test
    fun notificationsAndEnhancedAccessAreBothOptionalForAllRequiredGranted() {
        val audioOnlyStorage = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            legacyReadGranted = false,
            readMediaAudioGranted = true,
            isExternalStorageManager = false
        )
        val minimalState = WelcomePermissionState(
            storage = audioOnlyStorage,
            notificationGranted = false
        )
        assertTrue(minimalState.allRequiredGranted)

        val missingAudioStorage = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            legacyReadGranted = false,
            readMediaAudioGranted = false,
            isExternalStorageManager = true
        )
        val missingAudioState = WelcomePermissionState(
            storage = missingAudioStorage,
            notificationGranted = true
        )
        assertFalse(missingAudioState.allRequiredGranted)
    }
}
