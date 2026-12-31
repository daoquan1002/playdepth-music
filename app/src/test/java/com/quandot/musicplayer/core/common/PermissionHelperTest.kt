/** PermissionHelperTest — Unit tests for dual-mode (SAF Folder vs Default MediaStore) access rules. */
package com.quandot.musicplayer.core.common

import android.Manifest
import android.os.Build
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class PermissionHelperTest {

    @Test
    fun folderMode_requiresOnlyPersistedSafFolder_noAudioPermissionNeeded() {
        val noFolders = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            scanMode = LibraryScanMode.FOLDER_SAF,
            legacyReadGranted = false,
            readMediaAudioGranted = false,
            hasPersistedSafFolders = false
        )
        assertFalse(noFolders.isRequiredGranted)
        assertNull(noFolders.nextRequiredStep)

        val withFolder = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            scanMode = LibraryScanMode.FOLDER_SAF,
            legacyReadGranted = false,
            readMediaAudioGranted = false,
            hasPersistedSafFolders = true
        )
        assertTrue(withFolder.isRequiredGranted)
        assertFalse(withFolder.musicAndAudioGranted)
        assertTrue(withFolder.hasPersistedSafFolders)
        assertNull(withFolder.nextRequiredStep)
    }

    @Test
    fun defaultMode_android12AndBelow_requiresLegacyReadStorage() {
        val denied = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.S_V2,
            scanMode = LibraryScanMode.DEFAULT_MEDIASTORE,
            legacyReadGranted = false,
            readMediaAudioGranted = false,
            hasPersistedSafFolders = true
        )
        assertFalse(denied.isRequiredGranted)
        assertEquals(StoragePermissionStep.LEGACY_STORAGE, denied.nextRequiredStep)

        val granted = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.S_V2,
            scanMode = LibraryScanMode.DEFAULT_MEDIASTORE,
            legacyReadGranted = true,
            readMediaAudioGranted = false,
            hasPersistedSafFolders = false
        )
        assertTrue(granted.isRequiredGranted)
        assertTrue(granted.musicAndAudioGranted)
        assertNull(granted.nextRequiredStep)
    }

    @Test
    fun defaultMode_android13Plus_requiresReadMediaAudio() {
        val denied = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            scanMode = LibraryScanMode.DEFAULT_MEDIASTORE,
            legacyReadGranted = false,
            readMediaAudioGranted = false,
            hasPersistedSafFolders = false
        )
        assertFalse(denied.isRequiredGranted)
        assertEquals(StoragePermissionStep.MUSIC_AND_AUDIO, denied.nextRequiredStep)

        val granted = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
            scanMode = LibraryScanMode.DEFAULT_MEDIASTORE,
            legacyReadGranted = false,
            readMediaAudioGranted = true,
            hasPersistedSafFolders = false
        )
        assertTrue(granted.isRequiredGranted)
        assertTrue(granted.musicAndAudioGranted)
        assertNull(granted.nextRequiredStep)
    }

    @Test
    fun welcomePermissionState_reflectsActiveScanModeReadiness() {
        val safReady = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            scanMode = LibraryScanMode.FOLDER_SAF,
            legacyReadGranted = false,
            readMediaAudioGranted = false,
            hasPersistedSafFolders = true
        )
        val minimalSafState = WelcomePermissionState(
            storage = safReady,
            safFolderUris = listOf("content://com.android.externalstorage.documents/tree/primary%3AMusic")
        )
        assertTrue(minimalSafState.allRequiredGranted)

        val missingDefault = PermissionHelper.evaluateStorageStatus(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            scanMode = LibraryScanMode.DEFAULT_MEDIASTORE,
            legacyReadGranted = false,
            readMediaAudioGranted = false,
            hasPersistedSafFolders = true
        )
        val missingDefaultState = WelcomePermissionState(
            storage = missingDefault
        )
        assertFalse(missingDefaultState.allRequiredGranted)
    }

    @Test
    fun shouldPromptNotificationPermission_respectsSdkGrantedAndPromptedFlags() {
        assertFalse(
            PermissionHelper.shouldPromptNotificationPermission(
                sdkInt = Build.VERSION_CODES.S_V2,
                granted = false,
                alreadyPrompted = false,
            ),
        )
        assertTrue(
            PermissionHelper.shouldPromptNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                granted = false,
                alreadyPrompted = false,
            ),
        )
        assertFalse(
            PermissionHelper.shouldPromptNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                granted = true,
                alreadyPrompted = false,
            ),
        )
        assertFalse(
            PermissionHelper.shouldPromptNotificationPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                granted = false,
                alreadyPrompted = true,
            ),
        )
    }

    @Test
    fun shouldPromptNearbyDevicesPermission_respectsSdkGrantedAndPromptedFlags() {
        assertFalse(
            PermissionHelper.shouldPromptNearbyDevicesPermission(
                sdkInt = Build.VERSION_CODES.R,
                granted = false,
                alreadyPrompted = false,
            ),
        )
        assertTrue(
            PermissionHelper.shouldPromptNearbyDevicesPermission(
                sdkInt = Build.VERSION_CODES.S,
                granted = false,
                alreadyPrompted = false,
            ),
        )
        assertFalse(
            PermissionHelper.shouldPromptNearbyDevicesPermission(
                sdkInt = Build.VERSION_CODES.S,
                granted = true,
                alreadyPrompted = false,
            ),
        )
        assertFalse(
            PermissionHelper.shouldPromptNearbyDevicesPermission(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                granted = false,
                alreadyPrompted = true,
            ),
        )
    }

    @Test
    fun resolvePostWelcomeRuntimePermissions_handlesApiLevelsAndPromptFlags() {
        assertArrayEquals(
            emptyArray<String>(),
            PermissionHelper.resolvePostWelcomeRuntimePermissions(
                sdkInt = Build.VERSION_CODES.R,
                notificationsGranted = false,
                notificationsPrompted = false,
                nearbyDevicesGranted = false,
                nearbyDevicesPrompted = false,
            ),
        )
        assertArrayEquals(
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
            ),
            PermissionHelper.resolvePostWelcomeRuntimePermissions(
                sdkInt = Build.VERSION_CODES.S_V2,
                notificationsGranted = false,
                notificationsPrompted = false,
                nearbyDevicesGranted = false,
                nearbyDevicesPrompted = false,
            ),
        )
        assertArrayEquals(
            arrayOf(
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
            ),
            PermissionHelper.resolvePostWelcomeRuntimePermissions(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                notificationsGranted = false,
                notificationsPrompted = false,
                nearbyDevicesGranted = false,
                nearbyDevicesPrompted = false,
            ),
        )
        assertArrayEquals(
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            PermissionHelper.resolvePostWelcomeRuntimePermissions(
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                notificationsGranted = false,
                notificationsPrompted = false,
                nearbyDevicesGranted = true,
                nearbyDevicesPrompted = false,
            ),
        )
        assertArrayEquals(
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
            ),
            PermissionHelper.resolvePostWelcomeRuntimePermissions(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                notificationsGranted = false,
                notificationsPrompted = true,
                nearbyDevicesGranted = false,
                nearbyDevicesPrompted = false,
            ),
        )
        assertArrayEquals(
            emptyArray<String>(),
            PermissionHelper.resolvePostWelcomeRuntimePermissions(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                notificationsGranted = true,
                notificationsPrompted = false,
                nearbyDevicesGranted = true,
                nearbyDevicesPrompted = false,
            ),
        )
    }
}
