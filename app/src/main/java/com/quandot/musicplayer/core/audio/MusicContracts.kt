/** MusicContracts — SharedPreferences keys, Media3 extras, timing constants, and immutable UI contracts. */
package com.quandot.musicplayer.core.audio

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

import com.quandot.musicplayer.core.common.BackupErrorKind

import com.quandot.musicplayer.core.model.LEGACY_PREF_AUTO_PLAY_HEADSET
import com.quandot.musicplayer.core.model.LEGACY_PREF_KEEP_SCREEN_ON_PLAYER
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.NowPlayingStyle
import com.quandot.musicplayer.core.model.PLAYBACK_PREFS_NAME

// ═══ SharedPreferences Keys ═══
internal const val PREFS_NAME = PLAYBACK_PREFS_NAME
internal const val PREF_THEME_MODE = "theme_mode"
internal const val PREF_APP_COLOR_THEME = "app_color_theme"
internal const val PREF_AMOLED_MODE = "amoled_mode"
internal const val PREF_NOW_PLAYING_STYLE = "now_playing_style"
internal const val PREF_NOW_PLAYING_BLEND_STYLE = "now_playing_blend_style"
internal const val PREF_NOW_PLAYING_SEEKBAR_STYLE = "now_playing_seekbar_style"
internal const val PREF_NOW_PLAYING_SHOW_TRACK_BADGES = "now_playing_show_track_badges"
internal const val PREF_NOW_PLAYING_AUDIO_REACTIVE_BG = "now_playing_audio_reactive_bg"
internal const val PREF_APP_WALLPAPER_ENABLED = "app_wallpaper_enabled"
internal const val PREF_APP_WALLPAPER_TRANSPARENCY = "app_wallpaper_transparency"
internal const val PREF_SAVED_GRID_VIEW = "saved_is_grid_view"
internal const val PREF_FILTER_SHORT_AUDIO = "filter_short_audio"
internal const val PREF_MIN_AUDIO_DURATION_SEC = "min_audio_duration_sec"
internal const val PREF_INITIAL_LIBRARY_SCAN_COMPLETED = "initial_library_scan_completed"
internal const val PREF_CUSTOM_SCAN_FOLDERS = "custom_scan_folders"
internal const val PREF_SAF_SCAN_URIS = "saf_scan_uris"
internal const val PREF_AUTO_PLAY_HEADSET = LEGACY_PREF_AUTO_PLAY_HEADSET
internal const val PREF_KEEP_SCREEN_ON_PLAYER = LEGACY_PREF_KEEP_SCREEN_ON_PLAYER
internal const val PREF_LYRICS_FONT_SIZE = "lyrics_font_size"
internal const val PREF_LYRICS_ALIGNMENT = "lyrics_alignment"
internal const val PREF_LYRICS_AUTO_SCROLL = "lyrics_auto_scroll"
internal const val PREF_LYRICS_AUTO_OPEN_LANDSCAPE = "lyrics_auto_open_landscape"
internal const val PREF_LYRICS_DELAY_NORMAL_MS = "lyrics_delay_normal_ms"
internal const val PREF_LYRICS_DELAY_BLUETOOTH_MS = "lyrics_delay_bluetooth_ms"
internal const val PREF_LYRICS_DELAY_BIT_PERFECT_MS = "lyrics_delay_bit_perfect_ms"
internal const val PREF_SONG_LYRICS_DELAYS = "song_lyrics_delays_json"
internal const val PREF_LYRICS_AUTO_DOWNLOAD = "lyrics_auto_download"
internal const val PREF_LYRICS_PREFER_ONLINE = "lyrics_prefer_online"
internal const val PREF_LYRICS_WIFI_ONLY = "lyrics_wifi_only"
internal const val PREF_LYRICS_PROVIDERS = "lyrics_providers_json"
internal const val PREF_LYRICS_AUTO_TRANSLIT = "lyrics_auto_translit"
internal const val PREF_LYRICS_KEEP_PINYIN_DIACRITICS = "lyrics_keep_pinyin_diacritics"
internal const val PREF_LYRICS_AUTO_TRANSLATE = "lyrics_auto_translate"
internal const val PREF_LYRICS_TARGET_LANG = "lyrics_target_lang"
internal const val PREF_LYRICS_PROVIDER_MODE = "lyrics_provider_mode"
internal const val PREF_LYRICS_FREE_ENDPOINT = "lyrics_free_custom_endpoint"
internal const val PREF_LYRICS_FREE_SERVERS = "lyrics_free_servers_json"
internal const val PREF_LYRICS_ACTIVE_FREE_SERVER_ID = "lyrics_active_free_server_id"
internal const val PREF_LYRICS_BYOK_PROVIDER = "lyrics_byok_provider"
internal const val PREF_LYRICS_BYOK_MODEL = "lyrics_byok_model"
internal const val PREF_LYRICS_BYOK_BASE_URL = "lyrics_byok_base_url"
internal const val PREF_LYRICS_TRANSLATION_PROFILES = "lyrics_translation_profiles_json"
internal const val PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID = "lyrics_active_byok_profile_id"
internal const val PREF_SORT_OPTION = "sort_option"
internal const val PREF_REPEAT_MODE = "repeat_mode"
internal const val PREF_IS_SHUFFLE = "is_shuffle"
internal const val PREF_QUEUE_SOURCE = "queue_source"
internal const val PREF_METADATA_PARSER_VERSION = "metadata_parser_version"
internal const val CURRENT_METADATA_PARSER_VERSION = 2
internal const val PREF_SAVED_QUEUE_IDS = "saved_queue_ids"
internal const val PREF_SAVED_ORIGINAL_QUEUE_IDS = "saved_original_queue_ids"
internal const val PREF_LAST_SONG_ID = "last_song_id"
internal const val PREF_LAST_POSITION_MS = "last_position_ms"
internal const val PREF_LAST_DURATION_MS = "last_duration_ms"
internal const val PREF_DEBUG_LOGGING_ENABLED = "debug_logging_enabled"
internal const val PREF_SKIPPED_VERSION_CODE = "skipped_version_code"
internal const val BACKUP_PAYLOAD_VERSION = 2

// ═══ Media3 Extras & Intents ═══
internal const val EXTRA_HANDLED_EXTERNAL = "com.quandot.HANDLED_EXTERNAL"
internal const val EXTRA_HANDLED_OPEN_PLAYER = "com.quandot.HANDLED_OPEN_PLAYER"
internal const val EXTRA_GRAD_START = "grad_start"
internal const val EXTRA_GRAD_END = "grad_end"
internal const val EXTRA_SONG_ID = "song_id"
internal const val EXTRA_ALBUM_ID = "album_id"
internal const val EXTRA_ALBUM_ARTIST = "album_artist"
internal const val EXTRA_SONG_PATH = "song_path"
internal const val EXTRA_AUDIO_SPECS = "audio_specs"
internal const val EXTRA_SOURCE_BIT_DEPTH = "source_bit_depth"
internal const val EXTRA_SOURCE_CODEC = "source_codec"
internal const val EXTRA_SOURCE_SAMPLE_RATE = "source_sample_rate"
internal const val EXTRA_SOURCE_BITRATE = "source_bitrate"
internal const val EXTRA_CONTENT_URI = "content_uri"
internal const val EXTRA_ALBUM_ART_URI = "album_art_uri"
internal const val QUERY_GRAD_START = "gradStart"
internal const val QUERY_GRAD_END = "gradEnd"
internal const val DEFAULT_MEDIA_GRADIENT_START = 0xFF8A2387L
internal const val DEFAULT_MEDIA_GRADIENT_END = 0xFFE94057L

// ═══ Defaults & Tuning ═══
internal const val DEFAULT_QUEUE_SOURCE = "Mặc định"
internal const val UNKNOWN_ARTIST_FALLBACK = "Nghệ sĩ không xác định"
internal const val UNKNOWN_ALBUM_FALLBACK = "Album không xác định"
internal const val EXTERNAL_TRACK_FALLBACK_TITLE = "Audio Track"
internal const val DEFAULT_THEME_MODE = "system"
internal const val DEFAULT_LYRICS_FONT_SIZE = "medium"
internal const val DEFAULT_LYRICS_ALIGNMENT = "left"
internal const val DEFAULT_MIN_DURATION_SEC = 10
internal const val SLEEP_TIMER_END_OF_TRACK = -1

internal const val AUDIO_SPECS_DEFER_MS = 260L
internal const val NOW_PLAYING_TRANSITION_GATE_TIMEOUT_MS = 450L
internal const val QUEUE_SAVE_DEBOUNCE_MS = 1_200L
internal const val SKIP_DEBOUNCE_MS = 110L
internal const val QUEUE_START_COALESCE_MS = 220L
internal const val QUEUE_START_BURST_WINDOW_MS = 260L
internal const val QUEUE_MAP_CANCEL_CHECK_STRIDE = 64
internal const val REPEAT_COALESCE_MS = 220L
internal const val SHUFFLE_COALESCE_MS = 260L
internal const val SHUFFLE_ECHO_SUPPRESSION_MS = 1_500L
internal const val REPEAT_EOS_SAFETY_MARGIN_MS = 300L
internal const val RECORD_PLAY_DEBOUNCE_MS = 300L
internal const val RECORD_PLAY_DEDUPE_WINDOW_MS = 1_500L
internal const val OPTIMISTIC_RESET_WINDOW_MS = 1_200L
internal const val PREVIOUS_RESTART_THRESHOLD_MS = 1_500L
internal const val PREVIOUS_DOUBLE_TAP_WINDOW_MS = 3_000L
internal const val STALE_POSITION_THRESHOLD_MS = 2_500L
internal const val SEEK_END_SAFETY_MARGIN_MS = 800L
internal const val SEEK_END_CLAMP_MIN_DURATION_MS = 2_000L
internal const val SEEK_OPTIMISTIC_HOLD_MS = 1_200L
internal const val FADE_PAUSE_UI_HOLD_MS = 450L
internal const val PROGRESS_POLL_INTERVAL_MS = 100L
internal const val PROGRESS_MINI_POLL_INTERVAL_MS = 400L
internal const val PROGRESS_PENDING_POLL_INTERVAL_MS = 60L
internal const val PRELOAD_ART_CONCURRENCY = 2
internal const val PRELOAD_MEMORY_HEADROOM_RATIO = 0.70f
internal const val PRELOAD_MAX_ALBUM_THUMBS = 36
internal const val PRELOAD_MAX_SONG_THUMBS = 40
internal const val MAX_CONSECUTIVE_AUTO_SKIPS = 3
internal const val STATE_FLOW_STOP_TIMEOUT_MS = 5_000L
internal const val LARGE_QUEUE_ASYNC_THRESHOLD = 1
internal const val LARGE_QUEUE_IPC_WINDOW_BEFORE = 2
internal const val LARGE_QUEUE_IPC_WINDOW_AFTER = 5
internal const val LARGE_QUEUE_IPC_CHUNK_SIZE = 400
internal const val LARGE_QUEUE_IPC_INITIAL_SETTLE_MS = 550L
internal const val LARGE_QUEUE_IPC_CHUNK_PACING_MS = 280L
internal const val LARGE_QUEUE_STAGED_MIN_SIZE = 24
internal const val WEBDAV_PROGRESSIVE_REFRESH_INTERVAL_MS = 450L
internal const val MAX_BACKUP_FILE_BYTES = 32 * 1024 * 1024
internal const val RESTORE_SEEK_HOLD_MS = 8_000L

internal const val PENDING_ACTION_KEY_PLAY = "play"
internal const val PENDING_ACTION_KEY_SEEK = "seek"
internal const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"

/**
 * Suspends until the Now Playing open/close motion finishes, bounded by [timeoutMs] so deferred
 * background work cannot stall indefinitely if an animation is cancelled mid-flight.
 */
internal suspend fun StateFlow<Boolean>.awaitTransitionIdle(
    timeoutMs: Long = NOW_PLAYING_TRANSITION_GATE_TIMEOUT_MS,
) {
    if (!value) return
    withTimeoutOrNull(timeoutMs) { first { !it } }
}

// ═══ State & Contracts ═══
@Immutable
data class PlaybackErrorEvent(
    val id: Long,
    val songTitle: String,
    val skippedToNext: Boolean,
)

@Immutable
data class BackupRestoreResult(
    val playlistsCount: Int,
    val favoritesCount: Int,
    val historyCount: Int,
    val webDavAccountsCount: Int,
    val wallpaperRestored: Boolean,
    val wasEncrypted: Boolean,
    val equalizerRestored: Boolean = false,
    val equalizerPresetsCount: Int = 0,
    val lyricsByokKeysCount: Int = 0,
    val bluetoothRestored: Boolean = false,
)

@Immutable
sealed interface BackupOperationEvent {
    val id: Long

    data class ExportSuccess(override val id: Long) : BackupOperationEvent
    data class RestoreSuccess(override val id: Long, val result: BackupRestoreResult) : BackupOperationEvent
    data class FormatError(override val id: Long, val kind: BackupErrorKind) : BackupOperationEvent
    data class Failure(override val id: Long, val message: String) : BackupOperationEvent
}

/**
 * Consolidated immutable Now Playing and Lyrics preferences snapshot so
 * NowPlayingSheet subscribes to one StateFlow instead of separate lifecycle collectors.
 */
@Immutable
data class NowPlayingPreferences(
    val style: NowPlayingStyle = NowPlayingStyle.MODERN,
    val blendStyle: NowPlayingBlendStyle = NowPlayingBlendStyle.LINEAR,
    val seekbarStyle: NowPlayingSeekbarStyle = NowPlayingSeekbarStyle.WAVY,
    val showTrackBadges: Boolean = true,
    val audioReactiveBackground: Boolean = true,
    val lyricsFontSize: String = DEFAULT_LYRICS_FONT_SIZE,
    val lyricsAlignment: String = DEFAULT_LYRICS_ALIGNMENT,
    val lyricsAutoScroll: Boolean = true,
    val lyricsAutoOpenLandscape: Boolean = true,
    val lyricsAutoDownload: Boolean = true,
    val lyricsPreferOnline: Boolean = false,
    val lyricsWifiOnly: Boolean = false,
    val lyricsProviders: List<LyricsProviderConfig> = LyricsProviderConfig.defaultList(),
    val lyricsCacheVersion: Int = 0,
    val lyricsDelayNormalMs: Int = 0,
    val lyricsDelayBluetoothMs: Int = 0,
    val lyricsDelayBitPerfectMs: Int = 0,
    val songLyricsDelays: Map<String, Int> = emptyMap(),
    val lyricsEnhancementConfig: LyricsEnhancementConfig = LyricsEnhancementConfig(),
)
