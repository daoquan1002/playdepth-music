/**
 * PermissionHelper — Dynamic runtime and optional enhanced-access permission evaluator.
 *
 * @remarks
 * Always queries Android permission APIs live without caching grant states in memory so runtime
 * revocations or returns from System Settings take effect immediately. Separates pure API-level
 * decision logic (`evaluateStorageStatus`) from `Context` lookups so every Android 8–16 tier
 * (API <= 32 `READ_EXTERNAL_STORAGE`, API 33+ `READ_MEDIA_AUDIO`, with optional
 * `MANAGE_EXTERNAL_STORAGE` enhanced access on API 30+) is deterministically unit-testable.
 *
 * @see WelcomeActivity
 * @see MainActivity
 */
package com.quandot.musicplayer.core.common

// External SDK / Jetpack / third-party libraries
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit

// ═══ Constants ═══
private const val PREFS_NAME = "music_playback_prefs"
private const val PREF_WELCOME_COMPLETED = "welcome_onboarding_completed"

// ═══ Models & Steps ═══
enum class StoragePermissionStep {
    LEGACY_STORAGE,
    MUSIC_AND_AUDIO
}

data class StoragePermissionStatus(
    val sdkInt: Int,
    val musicAndAudioGranted: Boolean,
    val allFilesAccessGranted: Boolean,
    val supportsAllFilesAccess: Boolean,
    val isRequiredGranted: Boolean,
    val nextRequiredStep: StoragePermissionStep?
)

data class WelcomePermissionState(
    val storage: StoragePermissionStatus,
    val notificationGranted: Boolean
) {
    /** Audio read access is mandatory; Enhanced Access (All Files) and notifications are optional. */
    val allRequiredGranted: Boolean
        get() = storage.isRequiredGranted
}

// ═══ Permission Evaluator ═══
object PermissionHelper {

    fun isWelcomeCompleted(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(PREF_WELCOME_COMPLETED, false)
    }

    fun markWelcomeCompleted(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit { putBoolean(PREF_WELCOME_COMPLETED, true) }
    }

    fun canEnterMainActivity(context: Context): Boolean =
        isWelcomeCompleted(context) && hasAllRequiredPermissions(context)

    fun evaluateWelcomePermissions(context: Context): WelcomePermissionState {
        return WelcomePermissionState(
            storage = evaluateStoragePermissions(context),
            notificationGranted = isNotificationPermissionGranted(context)
        )
    }

    fun hasAllRequiredPermissions(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(context, Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    fun isAllFilesAccessGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    fun evaluateStoragePermissions(context: Context): StoragePermissionStatus {
        val sdkInt = Build.VERSION.SDK_INT
        val legacyRead = isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        val readAudio = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(context, Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            false
        }
        val allFilesAccess = if (sdkInt >= Build.VERSION_CODES.R) {
            @Suppress("NewApi")
            Environment.isExternalStorageManager()
        } else {
            legacyRead
        }

        return evaluateStorageStatus(
            sdkInt = sdkInt,
            legacyReadGranted = legacyRead,
            readMediaAudioGranted = readAudio,
            isExternalStorageManager = allFilesAccess
        )
    }

    /**
     * Pure API-level storage state machine shared by runtime checks and JVM unit tests.
     *
     * - API <= 32 (Android 8–12): `READ_EXTERNAL_STORAGE` is the sole mandatory gate.
     * - API 33+ (Android 13–16+): `READ_MEDIA_AUDIO` is the sole mandatory gate.
     * - API 30+: `MANAGE_EXTERNAL_STORAGE` is tracked as optional Enhanced Access for direct
     *   DSD / sidecar `.lrc` / `.nomedia` scanning (with Scoped Storage + SAF fallback when off).
     */
    fun evaluateStorageStatus(
        sdkInt: Int,
        legacyReadGranted: Boolean,
        readMediaAudioGranted: Boolean,
        isExternalStorageManager: Boolean
    ): StoragePermissionStatus {
        return if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            StoragePermissionStatus(
                sdkInt = sdkInt,
                musicAndAudioGranted = readMediaAudioGranted,
                allFilesAccessGranted = isExternalStorageManager,
                supportsAllFilesAccess = true,
                isRequiredGranted = readMediaAudioGranted,
                nextRequiredStep = if (readMediaAudioGranted) null else StoragePermissionStep.MUSIC_AND_AUDIO
            )
        } else {
            val supportsAllFiles = sdkInt >= Build.VERSION_CODES.R
            StoragePermissionStatus(
                sdkInt = sdkInt,
                musicAndAudioGranted = legacyReadGranted,
                allFilesAccessGranted = if (supportsAllFiles) isExternalStorageManager else legacyReadGranted,
                supportsAllFilesAccess = supportsAllFiles,
                isRequiredGranted = legacyReadGranted,
                nextRequiredStep = if (legacyReadGranted) null else StoragePermissionStep.LEGACY_STORAGE
            )
        }
    }

    fun isNotificationPermissionGranted(context: Context): Boolean {
        val notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(context, Manifest.permission.POST_NOTIFICATIONS) && notificationsEnabled
        } else {
            notificationsEnabled
        }
    }

    fun hasPostNotificationsRuntimePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(context, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
    }

    fun legacyStoragePermissions(sdkInt: Int = Build.VERSION.SDK_INT): Array<String> =
        if (sdkInt <= Build.VERSION_CODES.Q) {
            arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    // ═══ System Settings Intents ═══

    /**
     * Builds an Activity-result-safe intent for All Files Access without `FLAG_ACTIVITY_NEW_TASK`
     * so `ActivityResultLauncher` delivers the callback after the user navigates back.
     */
    fun buildAllFilesAccessIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.fromParts("package", context.packageName, null)
            )
        } else {
            buildAppDetailsSettingsIntent(context)
        }
    }

    fun buildFallbackAllFilesAccessIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        } else {
            Intent(Settings.ACTION_SETTINGS)
        }
    }

    fun buildNotificationSettingsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
    }

    fun buildAppDetailsSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )
    }

    // ═══ Private Helpers ═══
    private fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
