/** PlaybackOptionsPreferences — Immutable playback preference models, migration, and bypass rules. */
package com.quandot.musicplayer.core.model

import android.content.SharedPreferences
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.core.content.edit

// ═══ Constants ═══
const val PLAYBACK_PREFS_NAME = "music_playback_prefs"

const val LEGACY_PREF_AUTO_PLAY_HEADSET = "auto_play_headset"
const val LEGACY_PREF_KEEP_SCREEN_ON_PLAYER = "keep_screen_on_player"

const val PREF_GAPLESS_PLAYBACK = "pref_gapless_playback"
const val PREF_FADE_ON_PLAY_PAUSE = "pref_fade_on_play_pause"
const val PREF_SKIP_SILENCE = "pref_skip_silence"
const val PREF_ON_QUEUE_END = "pref_on_queue_end"
const val PREF_SESSION_RESTORE_MODE = "pref_session_restore_mode"
const val PREF_TRACK_TAP_ACTION = "pref_track_tap_action"
const val PREF_KEEP_SHUFFLE_ON_SELECT = "pref_keep_shuffle_on_select"
const val PREF_HEADSET_CONTROLS_ENABLED = "pref_headset_controls_enabled"
const val PREF_AUTO_PLAY_CONNECT_MODE = "auto_play_on_connect_mode"
const val PREF_PAUSE_ON_DISCONNECT = "pref_pause_on_disconnect"
const val PREF_AUDIO_FOCUS_MODE = "pref_audio_focus_mode"
const val PREF_KEEP_SCREEN_ON_MODE = "keep_screen_on_mode"

// ═══ Preference Enums & Snapshot ═══

enum class OnQueueEndMode {
    STOP,
    REPEAT_QUEUE,
    NEXT_ALBUM_OR_FOLDER;

    companion object {
        fun fromStoredValue(raw: String?): OnQueueEndMode =
            entries.firstOrNull { it.name == raw } ?: STOP
    }
}

enum class SessionRestoreMode {
    OFF,
    RESTORE_QUEUE_AND_POSITION,
    RESTORE_AND_PLAY;

    companion object {
        fun fromStoredValue(raw: String?): SessionRestoreMode =
            entries.firstOrNull { it.name == raw } ?: RESTORE_QUEUE_AND_POSITION
    }
}

enum class TrackTapAction {
    PLAY_LIST,
    INSERT_NEXT,
    PLAY_SINGLE;

    companion object {
        fun fromStoredValue(raw: String?): TrackTapAction =
            entries.firstOrNull { it.name == raw } ?: PLAY_LIST
    }
}

enum class AutoPlayConnectMode {
    OFF,
    WIRED_AND_USB,
    BLUETOOTH_ONLY,
    ALL;

    companion object {
        fun fromStoredValue(raw: String?): AutoPlayConnectMode =
            entries.firstOrNull { it.name == raw } ?: OFF
    }
}

enum class AudioFocusMode {
    PAUSE_ALWAYS,
    DUCK_NOTIFICATIONS,
    IGNORE_SHORT_NOTIFICATIONS;

    companion object {
        fun fromStoredValue(raw: String?): AudioFocusMode =
            entries.firstOrNull { it.name == raw } ?: DUCK_NOTIFICATIONS
    }
}

enum class KeepScreenOnMode {
    OFF,
    WHILE_PLAYING,
    ALWAYS_IN_NOW_PLAYING;

    companion object {
        fun fromStoredValue(raw: String?): KeepScreenOnMode =
            entries.firstOrNull { it.name == raw } ?: OFF
    }
}

@Immutable
data class PlaybackOptionsSnapshot(
    val gaplessPlaybackEnabled: Boolean = true,
    val fadeOnPlayPause: Boolean = false,
    val skipSilenceEnabled: Boolean = false,
    val onQueueEndMode: OnQueueEndMode = OnQueueEndMode.STOP,
    val sessionRestoreMode: SessionRestoreMode = SessionRestoreMode.RESTORE_QUEUE_AND_POSITION,
    val trackTapAction: TrackTapAction = TrackTapAction.PLAY_LIST,
    val keepShuffleOnTrackSelect: Boolean = true,
    val headsetControlsEnabled: Boolean = true,
    val autoPlayConnectMode: AutoPlayConnectMode = AutoPlayConnectMode.OFF,
    val pauseOnDisconnect: Boolean = true,
    val audioFocusMode: AudioFocusMode = AudioFocusMode.DUCK_NOTIFICATIONS,
    val keepScreenOnMode: KeepScreenOnMode = KeepScreenOnMode.OFF,
)

enum class AudioFocusDecision {
    NO_ACTION,
    DUCK,
    PAUSE_TRANSIENT,
    PAUSE_PERMANENT,
    RESUME_GAIN,
}

// ═══ Store, Migration & Pure Routing Rules ═══

object PlaybackOptionsStore {

    /**
     * Migrates legacy boolean preferences into their multi-option enum equivalents once,
     * preserving existing user choices (`auto_play_headset = true -> ALL`,
     * `keep_screen_on_player = true -> ALWAYS_IN_NOW_PLAYING`).
     */
    fun migrateLegacyIfNeeded(prefs: SharedPreferences) {
        val needsAutoPlayMigration = !prefs.contains(PREF_AUTO_PLAY_CONNECT_MODE) &&
            prefs.contains(LEGACY_PREF_AUTO_PLAY_HEADSET)
        val needsKeepScreenMigration = !prefs.contains(PREF_KEEP_SCREEN_ON_MODE) &&
            prefs.contains(LEGACY_PREF_KEEP_SCREEN_ON_PLAYER)
        if (!needsAutoPlayMigration && !needsKeepScreenMigration) return

        prefs.edit {
            if (needsAutoPlayMigration) {
                val legacyAutoPlay = prefs.getBoolean(LEGACY_PREF_AUTO_PLAY_HEADSET, false)
                putString(
                    PREF_AUTO_PLAY_CONNECT_MODE,
                    migrateLegacyAutoPlay(legacyAutoPlay).name,
                )
            }
            if (needsKeepScreenMigration) {
                val legacyKeepScreen = prefs.getBoolean(LEGACY_PREF_KEEP_SCREEN_ON_PLAYER, false)
                putString(
                    PREF_KEEP_SCREEN_ON_MODE,
                    migrateLegacyKeepScreenOn(legacyKeepScreen).name,
                )
            }
        }
    }

    fun loadSnapshot(prefs: SharedPreferences): PlaybackOptionsSnapshot {
        migrateLegacyIfNeeded(prefs)
        val autoPlayMode = prefs.getString(PREF_AUTO_PLAY_CONNECT_MODE, null)?.let {
            AutoPlayConnectMode.fromStoredValue(it)
        } ?: migrateLegacyAutoPlay(prefs.getBoolean(LEGACY_PREF_AUTO_PLAY_HEADSET, false))

        val keepScreenMode = prefs.getString(PREF_KEEP_SCREEN_ON_MODE, null)?.let {
            KeepScreenOnMode.fromStoredValue(it)
        } ?: migrateLegacyKeepScreenOn(prefs.getBoolean(LEGACY_PREF_KEEP_SCREEN_ON_PLAYER, false))

        return PlaybackOptionsSnapshot(
            gaplessPlaybackEnabled = prefs.getBoolean(PREF_GAPLESS_PLAYBACK, true),
            fadeOnPlayPause = prefs.getBoolean(PREF_FADE_ON_PLAY_PAUSE, false),
            skipSilenceEnabled = prefs.getBoolean(PREF_SKIP_SILENCE, false),
            onQueueEndMode = OnQueueEndMode.fromStoredValue(prefs.getString(PREF_ON_QUEUE_END, null)),
            sessionRestoreMode = SessionRestoreMode.fromStoredValue(prefs.getString(PREF_SESSION_RESTORE_MODE, null)),
            trackTapAction = TrackTapAction.fromStoredValue(prefs.getString(PREF_TRACK_TAP_ACTION, null)),
            keepShuffleOnTrackSelect = prefs.getBoolean(PREF_KEEP_SHUFFLE_ON_SELECT, true),
            headsetControlsEnabled = prefs.getBoolean(PREF_HEADSET_CONTROLS_ENABLED, true),
            autoPlayConnectMode = autoPlayMode,
            pauseOnDisconnect = prefs.getBoolean(PREF_PAUSE_ON_DISCONNECT, true),
            audioFocusMode = AudioFocusMode.fromStoredValue(prefs.getString(PREF_AUDIO_FOCUS_MODE, null)),
            keepScreenOnMode = keepScreenMode,
        )
    }

    fun migrateLegacyAutoPlay(legacyEnabled: Boolean): AutoPlayConnectMode =
        if (legacyEnabled) AutoPlayConnectMode.ALL else AutoPlayConnectMode.OFF

    fun migrateLegacyKeepScreenOn(legacyEnabled: Boolean): KeepScreenOnMode =
        if (legacyEnabled) KeepScreenOnMode.ALWAYS_IN_NOW_PLAYING else KeepScreenOnMode.OFF
}

/**
 * Returns true when signal- or volume-altering playback effects (Fade on Play/Pause, Skip Silence,
 * and software AudioFocus ducking) must be bypassed to preserve bit-exact USB DAC or DSD/DoP transport.
 */
fun shouldBypassSignalEffects(
    isUsbDirectReady: Boolean,
    isDsdOrDopActive: Boolean,
): Boolean = isUsbDirectReady || isDsdOrDopActive

/**
 * Resolves whether screen wake-lock should stay active for the current UI & playback state.
 */
fun resolveKeepScreenOn(
    mode: KeepScreenOnMode,
    isPlaying: Boolean,
    isNowPlayingOpen: Boolean,
): Boolean = when (mode) {
    KeepScreenOnMode.OFF -> false
    KeepScreenOnMode.WHILE_PLAYING -> isPlaying
    KeepScreenOnMode.ALWAYS_IN_NOW_PLAYING -> isNowPlayingOpen
}

/**
 * Matches newly added output sink device types against the user's [AutoPlayConnectMode].
 */
fun shouldAutoPlayForConnectedDeviceTypes(
    mode: AutoPlayConnectMode,
    hasWiredOrUsbDevice: Boolean,
    hasBluetoothDevice: Boolean,
): Boolean = when (mode) {
    AutoPlayConnectMode.OFF -> false
    AutoPlayConnectMode.WIRED_AND_USB -> hasWiredOrUsbDevice
    AutoPlayConnectMode.BLUETOOTH_ONLY -> hasBluetoothDevice
    AutoPlayConnectMode.ALL -> hasWiredOrUsbDevice || hasBluetoothDevice
}

fun isWiredOrUsbOutputType(deviceType: Int): Boolean =
    (deviceType == AudioDeviceInfo.TYPE_WIRED_HEADSET) ||
        (deviceType == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) ||
        (deviceType == AudioDeviceInfo.TYPE_USB_HEADSET) ||
        (deviceType == AudioDeviceInfo.TYPE_USB_DEVICE)

fun isBluetoothOutputType(deviceType: Int, sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
    (deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) ||
        (deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) ||
        ((sdkInt >= Build.VERSION_CODES.S) &&
            ((deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET) ||
                (deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER))) ||
        ((sdkInt >= Build.VERSION_CODES.TIRAMISU) &&
            (deviceType == AudioDeviceInfo.TYPE_BLE_BROADCAST))

/**
 * Pure audio-focus state transition resolver. Ensures voice/ringtone calls always pause playback
 * safely regardless of notification focus preference, while letting Bit-perfect/DSD bypass ducking.
 */
fun resolveAudioFocusDecision(
    focusChange: Int,
    mode: AudioFocusMode,
    isVoiceCallActive: Boolean,
    isBitPerfectOrDsd: Boolean,
): AudioFocusDecision = when (focusChange) {
    AudioManager.AUDIOFOCUS_GAIN -> AudioFocusDecision.RESUME_GAIN
    AudioManager.AUDIOFOCUS_LOSS -> AudioFocusDecision.PAUSE_PERMANENT
    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusDecision.PAUSE_TRANSIENT
    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> when {
        isVoiceCallActive -> AudioFocusDecision.PAUSE_TRANSIENT
        mode == AudioFocusMode.PAUSE_ALWAYS -> AudioFocusDecision.PAUSE_TRANSIENT
        mode == AudioFocusMode.IGNORE_SHORT_NOTIFICATIONS -> AudioFocusDecision.NO_ACTION
        isBitPerfectOrDsd -> AudioFocusDecision.NO_ACTION
        else -> AudioFocusDecision.DUCK
    }
    else -> AudioFocusDecision.NO_ACTION
}

/**
 * Resolves the next sequential album or folder song queue when [OnQueueEndMode.NEXT_ALBUM_OR_FOLDER]
 * triggers at the end of a non-repeating queue. Returns `null` for mixed/custom playlists.
 */
fun resolveNextAlbumOrFolderQueue(
    queueSourceName: String,
    currentQueue: List<Song>,
    albums: List<Album>,
    folders: List<Folder>,
    allSongs: List<Song>,
): Pair<List<Song>, String>? = resolveGenericNextAlbumOrFolderQueue(
    queueSourceName = queueSourceName,
    currentQueue = currentQueue,
    albums = albums.map { it.id to it.title },
    folders = folders.map { it.name to it.path },
    allSongs = allSongs,
    albumIdOf = Song::albumId,
    pathOf = Song::path,
    discOf = Song::discNumber,
    trackOf = Song::trackNumber,
    titleOf = Song::title,
)

/**
 * Pure JVM-testable variant of [resolveNextAlbumOrFolderQueue] decoupled from Android `Uri` fields.
 */
fun <T> resolveGenericNextAlbumOrFolderQueue(
    queueSourceName: String,
    currentQueue: List<T>,
    albums: List<Pair<Long, String>>,
    folders: List<Pair<String, String>>,
    allSongs: List<T>,
    albumIdOf: (T) -> Long,
    pathOf: (T) -> String,
    discOf: (T) -> Int,
    trackOf: (T) -> Int,
    titleOf: (T) -> String,
): Pair<List<T>, String>? {
    if (currentQueue.isEmpty() || allSongs.isEmpty()) return null

    val uniformAlbumId = albumIdOf(currentQueue.first()).takeIf { firstId ->
        (firstId != 0L) && currentQueue.all { albumIdOf(it) == firstId }
    }
    val matchedAlbumIdx = albums.indexOfFirst { (id, title) ->
        (title == queueSourceName) || ((uniformAlbumId != null) && (id == uniformAlbumId))
    }
    if ((matchedAlbumIdx >= 0) && (albums.size > 1)) {
        for (offset in 1 until albums.size) {
            val (nextAlbumId, nextAlbumTitle) = albums[(matchedAlbumIdx + offset) % albums.size]
            val nextSongs = allSongs.filter { albumIdOf(it) == nextAlbumId }
                .sortedWith(compareBy(discOf, trackOf, titleOf))
            if (nextSongs.isNotEmpty()) {
                return nextSongs to nextAlbumTitle
            }
        }
    }

    val matchedFolderIdx = folders.indexOfFirst { it.first == queueSourceName }
        .takeIf { it >= 0 }
        ?: run {
            val firstParent = pathOf(currentQueue.first()).replace('\\', '/').substringBeforeLast('/', "")
            if (firstParent.isNotBlank() && currentQueue.all {
                    pathOf(it).replace('\\', '/').substringBeforeLast('/', "") == firstParent
                }
            ) {
                folders.indexOfFirst { it.second.replace('\\', '/').trimEnd('/') == firstParent }
            } else {
                -1
            }
        }
    if ((matchedFolderIdx >= 0) && (folders.size > 1)) {
        for (offset in 1 until folders.size) {
            val (nextFolderName, nextFolderPath) = folders[(matchedFolderIdx + offset) % folders.size]
            val normFolderPath = nextFolderPath.replace('\\', '/').trimEnd('/')
            val nextSongs = allSongs.filter {
                pathOf(it).replace('\\', '/').substringBeforeLast('/', "") == normFolderPath
            }.sortedWith(compareBy(NATURAL_TEXT_COMPARATOR, titleOf))
            if (nextSongs.isNotEmpty()) {
                return nextSongs to nextFolderName
            }
        }
    }

    return null
}
