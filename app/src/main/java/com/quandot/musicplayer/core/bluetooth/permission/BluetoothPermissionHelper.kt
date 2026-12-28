/** BluetoothPermissionHelper — Runtime Bluetooth permission evaluator across API <= 30 and API 31+. */
package com.quandot.musicplayer.core.bluetooth.permission

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

import com.quandot.musicplayer.core.bluetooth.model.BluetoothPermissionState

// ═══ Permission Helper ═══
object BluetoothPermissionHelper {

    @SuppressLint("InlinedApi")
    fun requiredRuntimePermissions(sdkInt: Int = Build.VERSION.SDK_INT): Array<String> =
        if (sdkInt >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
            )
        } else {
            arrayOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
            )
        }

    fun hasConnectPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isGranted(context, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            isGranted(context, Manifest.permission.BLUETOOTH)
        }

    fun hasScanPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isGranted(context, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            isGranted(context, Manifest.permission.BLUETOOTH_ADMIN)
        }

    fun evaluate(context: Context): BluetoothPermissionState = evaluateStatus(
        sdkInt = Build.VERSION.SDK_INT,
        btConnectGranted = hasConnectPermission(context),
        btScanGranted = hasScanPermission(context),
        legacyBluetoothGranted = hasConnectPermission(context),
        legacyBluetoothAdminGranted = hasScanPermission(context),
    )

    /**
     * Pure permission status resolver shared by runtime checks and JVM unit tests.
     *
     * On API 31+, `BLUETOOTH_CONNECT` is mandatory for reading A2DP profile state and codec
     * configs; `BLUETOOTH_SCAN` is requested alongside it for completeness without location access.
     */
    fun evaluateStatus(
        sdkInt: Int,
        btConnectGranted: Boolean,
        btScanGranted: Boolean,
        legacyBluetoothGranted: Boolean,
        legacyBluetoothAdminGranted: Boolean,
    ): BluetoothPermissionState = if (sdkInt >= Build.VERSION_CODES.S) {
        BluetoothPermissionState(
            sdkInt = sdkInt,
            connectGranted = btConnectGranted,
            scanGranted = btScanGranted,
            isReady = btConnectGranted,
        )
    } else {
        BluetoothPermissionState(
            sdkInt = sdkInt,
            connectGranted = legacyBluetoothGranted,
            scanGranted = legacyBluetoothAdminGranted,
            isReady = legacyBluetoothGranted,
        )
    }

    fun buildAppDetailsSettingsIntent(context: Context): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    )

    private fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
