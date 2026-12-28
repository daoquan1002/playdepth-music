package com.quandot.musicplayer.core.bluetooth

import android.Manifest
import android.os.Build
import com.quandot.musicplayer.core.bluetooth.permission.BluetoothPermissionHelper
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothPermissionHelperTest {

    @Test
    fun `api 31 and above requires BLUETOOTH_CONNECT and BLUETOOTH_SCAN`() {
        val perms = BluetoothPermissionHelper.requiredRuntimePermissions(Build.VERSION_CODES.S)
        assertArrayEquals(
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN),
            perms,
        )

        val granted = BluetoothPermissionHelper.evaluateStatus(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            btConnectGranted = true,
            btScanGranted = false,
            legacyBluetoothGranted = false,
            legacyBluetoothAdminGranted = false,
        )
        assertTrue(granted.isReady)
        assertTrue(granted.connectGranted)
        assertFalse(granted.scanGranted)

        val denied = BluetoothPermissionHelper.evaluateStatus(
            sdkInt = Build.VERSION_CODES.S,
            btConnectGranted = false,
            btScanGranted = true,
            legacyBluetoothGranted = true,
            legacyBluetoothAdminGranted = true,
        )
        assertFalse(denied.isReady)
    }

    @Test
    fun `api 30 and below uses legacy BLUETOOTH permissions`() {
        val perms = BluetoothPermissionHelper.requiredRuntimePermissions(Build.VERSION_CODES.R)
        assertArrayEquals(
            arrayOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN),
            perms,
        )

        val granted = BluetoothPermissionHelper.evaluateStatus(
            sdkInt = Build.VERSION_CODES.R,
            btConnectGranted = false,
            btScanGranted = false,
            legacyBluetoothGranted = true,
            legacyBluetoothAdminGranted = true,
        )
        assertTrue(granted.isReady)
        assertTrue(granted.connectGranted)
        assertTrue(granted.scanGranted)
    }
}
