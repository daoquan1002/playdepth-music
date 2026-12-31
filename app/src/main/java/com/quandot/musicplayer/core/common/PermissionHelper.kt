/** PermissionHelper — Dynamic runtime permission and SAF folder-mode access evaluator. */
package com.quandot.musicplayer.core.common

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.R

// ═══ Constants ═══
private const val PREFS_NAME = "music_playback_prefs"
private const val PREF_WELCOME_COMPLETED = "welcome_onboarding_completed"
private const val PREF_LIBRARY_SCAN_MODE = "library_scan_mode"
private const val SAF_DISPLAY_NAME_CACHE_MAX = 256
private const val PREF_SAF_SCAN_URIS = "saf_scan_uris"
private const val PREF_NOTIFICATION_PERMISSION_PROMPTED = "notification_permission_prompted"
private const val PREF_NEARBY_DEVICES_PERMISSION_PROMPTED = "nearby_devices_permission_prompted"

// ═══ Models & Steps ═══
enum class LibraryScanMode(val prefValue: String) {
    FOLDER_SAF("folder_saf"),
    DEFAULT_MEDIASTORE("default_mediastore");

    companion object {
        fun fromPrefValue(raw: String?): LibraryScanMode? =
            entries.firstOrNull { it.prefValue == raw }
    }
}

enum class StoragePermissionStep {
    LEGACY_STORAGE,
    MUSIC_AND_AUDIO
}

data class StoragePermissionStatus(
    val sdkInt: Int,
    val scanMode: LibraryScanMode,
    val musicAndAudioGranted: Boolean,
    val hasPersistedSafFolders: Boolean,
    val isRequiredGranted: Boolean,
    val nextRequiredStep: StoragePermissionStep?
)

data class WelcomePermissionState(
    val storage: StoragePermissionStatus,
    val safFolderUris: List<String> = emptyList(),
) {
    /** Folder mode requires >= 1 persisted SAF folder; Default mode requires audio permission. */
    val allRequiredGranted: Boolean
        get() = storage.isRequiredGranted
}

// ═══ Permission Evaluator ═══
object PermissionHelper {

    fun isWelcomeCompleted(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_WELCOME_COMPLETED, false)

    fun markWelcomeCompleted(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { putBoolean(PREF_WELCOME_COMPLETED, true) }
    }

    /**
     * Resolves the active [LibraryScanMode], preserving MediaStore mode for upgraded users who
     * completed onboarding before dual-mode scanning was introduced.
     */
    fun getScanMode(context: Context): LibraryScanMode {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        LibraryScanMode.fromPrefValue(prefs.getString(PREF_LIBRARY_SCAN_MODE, null))?.let { return it }
        if (isWelcomeCompleted(context)) {
            if (hasAudioReadPermission(context)) return LibraryScanMode.DEFAULT_MEDIASTORE
            if (getPersistedSafTreeUris(context).isNotEmpty()) return LibraryScanMode.FOLDER_SAF
        }
        return LibraryScanMode.FOLDER_SAF
    }

    fun setScanMode(context: Context, mode: LibraryScanMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { putString(PREF_LIBRARY_SCAN_MODE, mode.prefValue) }
    }

    /**
     * Returns saved SAF tree URIs that still retain a live read permission in [android.content.ContentResolver].
     */
    fun getPersistedSafTreeUris(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getStringSet(PREF_SAF_SCAN_URIS, emptySet()).orEmpty()
        if (saved.isEmpty()) return emptyList()
        val liveReadUris = runCatching {
            context.contentResolver.persistedUriPermissions
                .asSequence()
                .filter { it.isReadPermission }
                .map { it.uri.toString() }
                .toHashSet()
        }.getOrElse { return saved.sorted() }
        return saved.filter { it in liveReadUris }.sorted()
    }

    fun hasPersistedSafFolders(context: Context): Boolean =
        getPersistedSafTreeUris(context).isNotEmpty()

    private val safDisplayNameCache = ConcurrentHashMap<String, String>()

    /**
     * Pure non-IPC fallback display name for a SAF tree URI or filesystem path, safe to invoke
     * directly on the main thread during initial composition before async lookup completes.
     */
    fun resolveSafFolderFallbackName(context: Context, rawEntry: String): String {
        val trimmed = rawEntry.trim()
        if (trimmed.isBlank()) return ""
        safDisplayNameCache[trimmed]?.let { return it }
        if (!trimmed.startsWith("content://", ignoreCase = true)) {
            val norm = trimmed.replace('\\', '/').trimEnd('/')
            return norm.substringAfterLast('/').ifBlank { norm }
        }

        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return trimmed
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            ?: Uri.decode(trimmed).substringAfter("tree/", "")
        val decodedDocId = Uri.decode(treeDocId)
        val parts = decodedDocId.split(':', limit = 2)
        val volume = parts.getOrNull(0).orEmpty().trim()
        val relative = parts.getOrNull(1).orEmpty().trim('/')

        if (relative.isNotBlank()) {
            return relative.substringAfterLast('/').ifBlank { relative }
        }

        return when {
            volume.equals("primary", ignoreCase = true) -> context.getString(R.string.storage_internal_name)
            volume.equals("home", ignoreCase = true) -> "Documents"
            volume.isNotBlank() -> volume
            else -> context.getString(R.string.storage_internal_name)
        }
    }

    /**
     * Resolves and caches a SAF tree folder display name off the main thread on [Dispatchers.IO].
     */
    suspend fun resolveSafFolderDisplayNameAsync(context: Context, rawEntry: String): String {
        val trimmed = rawEntry.trim()
        if (trimmed.isBlank()) return ""
        safDisplayNameCache[trimmed]?.let { return it }
        if (!trimmed.startsWith("content://", ignoreCase = true)) {
            return resolveSafFolderFallbackName(context, trimmed)
        }
        val appCtx = context.applicationContext
        val resolved = withContext(Dispatchers.IO) {
            resolveSafFolderDisplayName(appCtx, trimmed)
        }
        if (resolved.isNotBlank()) {
            if (safDisplayNameCache.size >= SAF_DISPLAY_NAME_CACHE_MAX) {
                safDisplayNameCache.clear()
            }
            safDisplayNameCache[trimmed] = resolved
        }
        return resolved
    }

    /**
     * Resolves a human-readable folder name for a SAF tree URI or filesystem path, never exposing
     * raw `content://` URIs when a document display name or volume/path segment can be derived.
     */
    fun resolveSafFolderDisplayName(context: Context, rawEntry: String): String {
        val trimmed = rawEntry.trim()
        if (trimmed.isBlank()) return ""
        safDisplayNameCache[trimmed]?.let { return it }
        if (!trimmed.startsWith("content://", ignoreCase = true)) {
            return resolveSafFolderFallbackName(context, trimmed)
        }

        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return trimmed

        val queriedName = runCatching {
            val treeDocId = DocumentsContract.getTreeDocumentId(uri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, treeDocId)
            val proj = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            context.contentResolver.query(docUri, proj, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.trim() else null
            }
        }.getOrNull()
        if (!queriedName.isNullOrBlank() && !queriedName.equals("primary", ignoreCase = true)) {
            return queriedName
        }

        return resolveSafFolderFallbackName(context, trimmed)
    }

    fun hasAudioReadPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(context, Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    fun hasNotificationPermission(context: Context): Boolean =
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) ||
            isGranted(context, Manifest.permission.POST_NOTIFICATIONS)

    fun hasPromptedNotificationPermission(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_NOTIFICATION_PERMISSION_PROMPTED, false)

    fun markNotificationPermissionPrompted(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { putBoolean(PREF_NOTIFICATION_PERMISSION_PROMPTED, true) }
    }

    fun shouldPromptNotificationPermission(
        sdkInt: Int,
        granted: Boolean,
        alreadyPrompted: Boolean,
    ): Boolean = (sdkInt >= Build.VERSION_CODES.TIRAMISU) && !granted && !alreadyPrompted

    @SuppressLint("InlinedApi")
    fun hasNearbyDevicesPermission(context: Context): Boolean =
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) ||
            (isGranted(context, Manifest.permission.BLUETOOTH_CONNECT) &&
                isGranted(context, Manifest.permission.BLUETOOTH_SCAN))

    fun hasPromptedNearbyDevicesPermission(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_NEARBY_DEVICES_PERMISSION_PROMPTED, false)

    fun markNearbyDevicesPermissionPrompted(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { putBoolean(PREF_NEARBY_DEVICES_PERMISSION_PROMPTED, true) }
    }

    fun shouldPromptNearbyDevicesPermission(
        sdkInt: Int,
        granted: Boolean,
        alreadyPrompted: Boolean,
    ): Boolean = (sdkInt >= Build.VERSION_CODES.S) && !granted && !alreadyPrompted

    @SuppressLint("InlinedApi")
    fun resolvePostWelcomeRuntimePermissions(
        sdkInt: Int,
        notificationsGranted: Boolean,
        notificationsPrompted: Boolean,
        nearbyDevicesGranted: Boolean,
        nearbyDevicesPrompted: Boolean,
    ): Array<String> {
        val permissions = ArrayList<String>(3)
        if (shouldPromptNotificationPermission(sdkInt, notificationsGranted, notificationsPrompted)) {
            permissions += Manifest.permission.POST_NOTIFICATIONS
        }
        if (shouldPromptNearbyDevicesPermission(sdkInt, nearbyDevicesGranted, nearbyDevicesPrompted)) {
            permissions += Manifest.permission.BLUETOOTH_CONNECT
            permissions += Manifest.permission.BLUETOOTH_SCAN
        }
        return permissions.toTypedArray()
    }

    fun canEnterMainActivity(context: Context): Boolean =
        isWelcomeCompleted(context) && hasAllRequiredPermissions(context)

    fun evaluateWelcomePermissions(
        context: Context,
        scanMode: LibraryScanMode = getScanMode(context)
    ): WelcomePermissionState {
        val safUris = getPersistedSafTreeUris(context)
        return WelcomePermissionState(
            storage = evaluateStoragePermissions(
                context = context,
                scanMode = scanMode,
                hasPersistedSafFolders = safUris.isNotEmpty()
            ),
            safFolderUris = safUris,
        )
    }

    fun hasAllRequiredPermissions(context: Context): Boolean =
        evaluateStoragePermissions(context).isRequiredGranted

    fun evaluateStoragePermissions(
        context: Context,
        scanMode: LibraryScanMode = getScanMode(context),
        hasPersistedSafFolders: Boolean = hasPersistedSafFolders(context)
    ): StoragePermissionStatus {
        val sdkInt = Build.VERSION.SDK_INT
        val legacyRead = isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        val readAudio = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(context, Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            false
        }

        return evaluateStorageStatus(
            sdkInt = sdkInt,
            scanMode = scanMode,
            legacyReadGranted = legacyRead,
            readMediaAudioGranted = readAudio,
            hasPersistedSafFolders = hasPersistedSafFolders
        )
    }

    /**
     * Pure API-level storage state machine shared by runtime checks and JVM unit tests.
     *
     * - [LibraryScanMode.FOLDER_SAF]: Requires >= 1 persisted SAF folder; audio permission is not needed.
     * - [LibraryScanMode.DEFAULT_MEDIASTORE]: Requires `READ_MEDIA_AUDIO` (API 33+) or
     *   `READ_EXTERNAL_STORAGE` (API <= 32).
     */
    fun evaluateStorageStatus(
        sdkInt: Int,
        scanMode: LibraryScanMode,
        legacyReadGranted: Boolean,
        readMediaAudioGranted: Boolean,
        hasPersistedSafFolders: Boolean
    ): StoragePermissionStatus {
        val isAndroid13Plus = sdkInt >= Build.VERSION_CODES.TIRAMISU
        val audioGranted = if (isAndroid13Plus) readMediaAudioGranted else legacyReadGranted
        val isRequiredGranted = when (scanMode) {
            LibraryScanMode.FOLDER_SAF -> hasPersistedSafFolders
            LibraryScanMode.DEFAULT_MEDIASTORE -> audioGranted
        }
        val nextStep = if (scanMode == LibraryScanMode.DEFAULT_MEDIASTORE && !audioGranted) {
            if (isAndroid13Plus) StoragePermissionStep.MUSIC_AND_AUDIO else StoragePermissionStep.LEGACY_STORAGE
        } else {
            null
        }
        return StoragePermissionStatus(
            sdkInt = sdkInt,
            scanMode = scanMode,
            musicAndAudioGranted = audioGranted,
            hasPersistedSafFolders = hasPersistedSafFolders,
            isRequiredGranted = isRequiredGranted,
            nextRequiredStep = nextStep
        )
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

    fun buildAppDetailsSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )

    // ═══ Private Helpers ═══
    private fun isGranted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
