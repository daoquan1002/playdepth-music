/**
 * MusicViewModel — Central UI state holder and playback/queue coordinator for PlayDepth.
 *
 * @remarks
 * Connects Compose screens to [PlaybackService] via a [MediaController] `SessionToken`, maintains
 * dual queue projections (`currentQueue` and `originalQueue`) with unique per-instance IDs so
 * duplicate tracks in a queue remain independently addressable across Media3 transitions, and
 * debounces rapid skip commands with optimistic UI resets so track-switch animations never hitch.
 *
 * @see PlaybackService
 * @see MusicRepository
 */
package com.quandot.musicplayer.core.audio

// External SDK / Jetpack / third-party libraries
import android.app.Application
import android.content.ComponentName
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.Base64
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

// Internal modules



import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.AlbumArtRequest
import com.quandot.musicplayer.core.common.AppWallpaperStorage
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket

import com.quandot.musicplayer.core.common.BackupEnvelopeCodec
import com.quandot.musicplayer.core.common.BackupWebDavAccount
import com.quandot.musicplayer.core.common.DecodedBackupPayload
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.database.MusicRepository
import com.quandot.musicplayer.core.database.SettingsPreferencesRepository
import com.quandot.musicplayer.core.database.lyrics.LyricsEnhancementCoordinator
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.network.lyrics.LyricsApiKeyVault
import com.quandot.musicplayer.core.database.scanner.LibraryScanConfig
import com.quandot.musicplayer.core.database.scanner.computeStableSyntheticSongId
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository
import com.quandot.musicplayer.core.network.webdav.WebDavClient
import com.quandot.musicplayer.core.network.webdav.WebDavHttpClientFactory
import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.network.webdav.WebDavLibraryScanner
import com.quandot.musicplayer.core.network.webdav.WebDavOfflineCacheManager
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.parseUniqueMediaId

import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.ByokProviderType
import com.quandot.musicplayer.core.model.FreeTranslationServerProfile
import com.quandot.musicplayer.core.model.LibraryScanState
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.core.model.TranslationProviderMode
import com.quandot.musicplayer.core.model.TranslationProviderProfile
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.NowPlayingStyle
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SortOption
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavConnectionResult
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.YearGroup
import com.quandot.musicplayer.core.model.computeStableWebDavSongId
import com.quandot.musicplayer.core.model.isWebDavPath
import com.quandot.musicplayer.core.model.isWebDavUri
import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.MaterialYouColorEngine
import com.quandot.musicplayer.core.common.calculateReorderedCurrentIndex
import com.quandot.musicplayer.core.common.decodeSongLyricsDelays
import com.quandot.musicplayer.core.common.encodeSongLyricsDelays
import com.quandot.musicplayer.core.common.formatUniqueMediaId
import com.quandot.musicplayer.core.common.isSameSongInstance
import com.quandot.musicplayer.core.common.mapWebDavAudioEntriesToSongs
import com.quandot.musicplayer.core.common.resolveWebDavSongForBrowse
import com.quandot.musicplayer.core.common.songLyricsDelayKey
import com.quandot.musicplayer.core.common.updateSongLyricsDelayMap
import com.quandot.musicplayer.core.common.SharedPrefsUpdatePreferencesStore

// ═══ Constants ═══
private const val PREFS_NAME = "music_playback_prefs"
private const val PREF_THEME_MODE = "theme_mode"
private const val PREF_DYNAMIC_COLOR = "dynamic_color"
private const val PREF_SONG_DYNAMIC_COLOR = "song_dynamic_color"
private const val PREF_AMOLED_MODE = "amoled_mode"
private const val PREF_NOW_PLAYING_STYLE = "now_playing_style"
private const val PREF_NOW_PLAYING_BLEND_STYLE = "now_playing_blend_style"
private const val PREF_NOW_PLAYING_SEEKBAR_STYLE = "now_playing_seekbar_style"
private const val PREF_NOW_PLAYING_SHOW_TRACK_BADGES = "now_playing_show_track_badges"
private const val PREF_NOW_PLAYING_AUDIO_REACTIVE_BG = "now_playing_audio_reactive_bg"
private const val PREF_APP_WALLPAPER_ENABLED = "app_wallpaper_enabled"
private const val PREF_APP_WALLPAPER_TRANSPARENCY = "app_wallpaper_transparency"
private const val PREF_SAVED_GRID_VIEW = "saved_is_grid_view"
private const val PREF_FILTER_SHORT_AUDIO = "filter_short_audio"
private const val PREF_MIN_AUDIO_DURATION_SEC = "min_audio_duration_sec"
private const val PREF_INITIAL_LIBRARY_SCAN_COMPLETED = "initial_library_scan_completed"
private const val PREF_CUSTOM_SCAN_FOLDERS = "custom_scan_folders"
private const val PREF_SAF_SCAN_URIS = "saf_scan_uris"
private const val PREF_AUTO_PLAY_HEADSET = "auto_play_headset"
private const val PREF_KEEP_SCREEN_ON_PLAYER = "keep_screen_on_player"
private const val PREF_LYRICS_FONT_SIZE = "lyrics_font_size"
private const val PREF_LYRICS_ALIGNMENT = "lyrics_alignment"
private const val PREF_LYRICS_AUTO_SCROLL = "lyrics_auto_scroll"
private const val PREF_LYRICS_AUTO_OPEN_LANDSCAPE = "lyrics_auto_open_landscape"
private const val PREF_LYRICS_DELAY_NORMAL_MS = "lyrics_delay_normal_ms"
private const val PREF_LYRICS_DELAY_BLUETOOTH_MS = "lyrics_delay_bluetooth_ms"
private const val PREF_LYRICS_DELAY_BIT_PERFECT_MS = "lyrics_delay_bit_perfect_ms"
private const val PREF_SONG_LYRICS_DELAYS = "song_lyrics_delays_json"
private const val PREF_LYRICS_AUTO_DOWNLOAD = "lyrics_auto_download"
private const val PREF_LYRICS_PREFER_ONLINE = "lyrics_prefer_online"
private const val PREF_LYRICS_WIFI_ONLY = "lyrics_wifi_only"
private const val PREF_LYRICS_PROVIDERS = "lyrics_providers_json"
private const val PREF_LYRICS_AUTO_TRANSLIT = "lyrics_auto_translit"
private const val PREF_LYRICS_KEEP_PINYIN_DIACRITICS = "lyrics_keep_pinyin_diacritics"
private const val PREF_LYRICS_AUTO_TRANSLATE = "lyrics_auto_translate"
private const val PREF_LYRICS_TARGET_LANG = "lyrics_target_lang"
private const val PREF_LYRICS_PROVIDER_MODE = "lyrics_provider_mode"
private const val PREF_LYRICS_FREE_ENDPOINT = "lyrics_free_custom_endpoint"
private const val PREF_LYRICS_FREE_SERVERS = "lyrics_free_servers_json"
private const val PREF_LYRICS_ACTIVE_FREE_SERVER_ID = "lyrics_active_free_server_id"
private const val PREF_LYRICS_BYOK_PROVIDER = "lyrics_byok_provider"
private const val PREF_LYRICS_BYOK_MODEL = "lyrics_byok_model"
private const val PREF_LYRICS_BYOK_BASE_URL = "lyrics_byok_base_url"
private const val PREF_LYRICS_TRANSLATION_PROFILES = "lyrics_translation_profiles_json"
private const val PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID = "lyrics_active_byok_profile_id"
private const val PREF_SORT_OPTION = "sort_option"
private const val PREF_REPEAT_MODE = "repeat_mode"
private const val PREF_IS_SHUFFLE = "is_shuffle"
private const val PREF_QUEUE_SOURCE = "queue_source"
private const val PREF_METADATA_PARSER_VERSION = "metadata_parser_version"
private const val CURRENT_METADATA_PARSER_VERSION = 2
private const val PREF_SAVED_QUEUE_IDS = "saved_queue_ids"
private const val PREF_SAVED_ORIGINAL_QUEUE_IDS = "saved_original_queue_ids"
private const val PREF_LAST_SONG_ID = "last_song_id"
private const val PREF_LAST_POSITION_MS = "last_position_ms"
private const val PREF_DEBUG_LOGGING_ENABLED = "debug_logging_enabled"
private const val PREF_SKIPPED_VERSION_CODE = "skipped_version_code"
private const val BACKUP_PAYLOAD_VERSION = 2

private const val EXTRA_HANDLED_EXTERNAL = "com.quandot.HANDLED_EXTERNAL"
private const val EXTRA_HANDLED_OPEN_PLAYER = "com.quandot.HANDLED_OPEN_PLAYER"
private const val EXTRA_GRAD_START = "grad_start"
private const val EXTRA_GRAD_END = "grad_end"
private const val EXTRA_SONG_ID = "song_id"
private const val EXTRA_ALBUM_ID = "album_id"
private const val EXTRA_ALBUM_ARTIST = "album_artist"
private const val EXTRA_SONG_PATH = "song_path"
private const val EXTRA_AUDIO_SPECS = "audio_specs"
private const val EXTRA_SOURCE_BIT_DEPTH = "source_bit_depth"
private const val EXTRA_SOURCE_CODEC = "source_codec"
private const val EXTRA_SOURCE_SAMPLE_RATE = "source_sample_rate"
private const val EXTRA_SOURCE_BITRATE = "source_bitrate"
private const val EXTRA_CONTENT_URI = "content_uri"
private const val EXTRA_ALBUM_ART_URI = "album_art_uri"
private const val QUERY_GRAD_START = "gradStart"
private const val QUERY_GRAD_END = "gradEnd"
private const val DEFAULT_MEDIA_GRADIENT_START = 0xFF8A2387L
private const val DEFAULT_MEDIA_GRADIENT_END = 0xFFE94057L

private const val DEFAULT_QUEUE_SOURCE = "Mặc định"
private const val UNKNOWN_ARTIST_FALLBACK = "Nghệ sĩ không xác định"
private const val UNKNOWN_ALBUM_FALLBACK = "Album không xác định"
private const val EXTERNAL_TRACK_FALLBACK_TITLE = "Audio Track"
private const val DEFAULT_THEME_MODE = "system"
private const val DEFAULT_LYRICS_FONT_SIZE = "medium"
private const val DEFAULT_LYRICS_ALIGNMENT = "left"
private const val DEFAULT_MIN_DURATION_SEC = 10
private const val SLEEP_TIMER_END_OF_TRACK = -1

private const val AUDIO_SPECS_DEFER_MS = 260L
private const val SONG_DYNAMIC_COLOR_SETTLE_DELAY_MS = 500L
private const val SONG_DYNAMIC_COLOR_NEIGHBOR_PREWARM_DELAY_MS = 380L
private const val QUEUE_SAVE_DEBOUNCE_MS = 1_200L
private const val SKIP_DEBOUNCE_MS = 110L
private const val REPEAT_COALESCE_MS = 220L
private const val REPEAT_EOS_SAFETY_MARGIN_MS = 300L
private const val RECORD_PLAY_DEBOUNCE_MS = 300L
private const val RECORD_PLAY_DEDUPE_WINDOW_MS = 1_500L
private const val OPTIMISTIC_RESET_WINDOW_MS = 1_200L
private const val PREVIOUS_RESTART_THRESHOLD_MS = 1_500L
private const val PREVIOUS_DOUBLE_TAP_WINDOW_MS = 3_000L
private const val STALE_POSITION_THRESHOLD_MS = 2_500L
private const val SEEK_END_SAFETY_MARGIN_MS = 800L
private const val SEEK_END_CLAMP_MIN_DURATION_MS = 2_000L
private const val SEEK_OPTIMISTIC_HOLD_MS = 450L
private const val PROGRESS_POLL_INTERVAL_MS = 100L
private const val PROGRESS_MINI_POLL_INTERVAL_MS = 400L
private const val PROGRESS_PENDING_POLL_INTERVAL_MS = 60L
private const val POSITION_PERSIST_INTERVAL_MS = 10_000L
private const val PRELOAD_ART_CONCURRENCY = 2
private const val PRELOAD_MEMORY_HEADROOM_RATIO = 0.50f
private const val PRELOAD_MAX_ALBUM_THUMBS = 24
private const val PRELOAD_MAX_SONG_THUMBS = 24
private const val MAX_CONSECUTIVE_AUTO_SKIPS = 3
private const val STATE_FLOW_STOP_TIMEOUT_MS = 5_000L
private const val LARGE_QUEUE_ASYNC_THRESHOLD = 1
private const val LARGE_QUEUE_IPC_WINDOW_BEFORE = 16
private const val LARGE_QUEUE_IPC_WINDOW_AFTER = 32
private const val LARGE_QUEUE_IPC_CHUNK_SIZE = 500
private const val LARGE_QUEUE_IPC_INITIAL_SETTLE_MS = 180L
private const val LARGE_QUEUE_IPC_CHUNK_PACING_MS = 48L
private const val LARGE_QUEUE_STAGED_MIN_SIZE =
    LARGE_QUEUE_IPC_WINDOW_BEFORE + LARGE_QUEUE_IPC_WINDOW_AFTER + LARGE_QUEUE_IPC_CHUNK_SIZE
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
)

/**
 * Consolidated immutable Now Playing & Lyrics preferences snapshot so
 * [com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSheet] subscribes to one
 * [StateFlow] instead of ~18 separate lifecycle collectors.
 */
@Immutable
data class NowPlayingPreferences(
    val style: NowPlayingStyle = NowPlayingStyle.MODERN,
    val blendStyle: NowPlayingBlendStyle = NowPlayingBlendStyle.LINEAR,
    val seekbarStyle: NowPlayingSeekbarStyle = NowPlayingSeekbarStyle.WAVY,
    val showTrackBadges: Boolean = true,
    val audioReactiveBackground: Boolean = true,
    val dynamicColor: Boolean = true,
    val songDynamicColor: Boolean = true,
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

// ═══ Music ViewModel ═══
class MusicViewModel(application: Application) : AndroidViewModel(application) {

    // ═══ Dependencies & Internal State ═══
    private val repository = MusicRepository(application)
    private val webDavAccountRepo = WebDavAccountRepository.getInstance(application)
    private val webDavClient = WebDavClient.shared
    private val webDavOfflineCache = WebDavOfflineCacheManager.getInstance(application)
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    private var progressJob: Job? = null
    private var preloadArtJob: Job? = null
    private var libraryScanJob: Job? = null
    private var libraryObserverJob: Job? = null
    private var saveQueueJob: Job? = null
    private var restoreQueueJob: Job? = null
    private var seekJob: Job? = null
    private var repeatToggleJob: Job? = null
    private var pendingRepeatMode: Int? = null
    private var recordPlayJob: Job? = null
    private var lastRecordedPlaySongId: Long = -1L
    private var lastRecordedPlayElapsedMs: Long = 0L
    private val knownHistorySongIdsLock = Any()
    private var knownHistorySongIds: MutableSet<Long>? = null
    private var queuePrepareJob: Job? = null
    private var skipArtPreloadJob: Job? = null
    private var lastQueueSourceListRef: java.lang.ref.WeakReference<List<Song>>? = null
    private var lastQueueContentFingerprint: Long = 0L
    private var lastSelfDeleteElapsedMs: Long = 0L
    private var lastScanCompletedElapsedMs: Long = 0L
    private val scanGeneration = AtomicLong(0L)
    private val webDavSyncJobs = ConcurrentHashMap<String, Job>()
    private var hasCompletedInitialSync: Boolean = false
    private val nextInstanceId = AtomicLong(1L)
    private val errorEventIdCounter = AtomicLong(1L)
    @Volatile
    private var hasPendingQueueSave: Boolean = false
    private var controllerQueueDesynced: Boolean = false
    private var consecutivePlaybackErrors: Int = 0
    private var pendingTrackMediaId: String? = null
    private var pendingResetDeadlineMs: Long = 0L
    private var seekHoldUntilElapsedMs: Long = 0L
    private var seekHoldTargetMs: Long = -1L
    private var lastPreviousResetElapsedMs: Long = 0L
    private var lastPreviousResetSongId: Long = -1L
    private var pendingExternalSong: Song? = null
    private var isUiVisible: Boolean = true
    @Volatile
    private var isNowPlayingExpanded: Boolean = false
    private val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        PDLog.e(PDLog.UI, "VM_COROUTINE_ERR", "err=${throwable.message}", throwable)
    }

    private val preloadArtDispatcher = AppDispatchers.newBackgroundDispatcher(
        threads = PRELOAD_ART_CONCURRENCY,
        namePrefix = "PD-ArtPreload",
        priority = Process.THREAD_PRIORITY_BACKGROUND,
    )

    // ═══ UI State Flows ═══
    // Permission & scan state
    val hasStoragePermission = MutableStateFlow(value = false)
    val isScanning = MutableStateFlow(value = false)
    val scanState: StateFlow<LibraryScanState> = repository.scanState

    // Library collections
    private val _allSongs = MutableStateFlow<List<Song>>(emptyList())
    val allSongs = _allSongs.asStateFlow()

    private val _songsByIdMap = MutableStateFlow<Map<Long, Song>>(emptyMap())
    val songsByIdMap: StateFlow<Map<Long, Song>> = _songsByIdMap.asStateFlow()

    private val _albums = MutableStateFlow<List<Album>>(emptyList())
    val albums = _albums.asStateFlow()

    private val _artists = MutableStateFlow<List<Artist>>(emptyList())
    val artists = _artists.asStateFlow()

    private val _folders = MutableStateFlow<List<Folder>>(emptyList())
    val folders = _folders.asStateFlow()

    private val _genres = MutableStateFlow<List<Genre>>(emptyList())
    val genres = _genres.asStateFlow()

    private val _yearGroups = MutableStateFlow<List<YearGroup>>(emptyList())
    val yearGroups = _yearGroups.asStateFlow()

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val playlists = _playlists.asStateFlow()

    val favoriteSongIds = MutableStateFlow<Set<Long>>(emptySet())
    val historyVersion = MutableStateFlow(0)

    // Active playback queue projections
    val currentQueue = MutableStateFlow<List<Song>>(emptyList())
    val originalQueue = MutableStateFlow<List<Song>>(emptyList())

    // Search & sort
    val searchQuery = MutableStateFlow("")
    val sortOption = MutableStateFlow(SortOption.TITLE_AZ)

    // Playback state
    val currentSong = MutableStateFlow<Song?>(null)
    val currentQueueIndex = MutableStateFlow(0)
    val currentAudioSpecs = MutableStateFlow("")
    val audioOutputDiagnosticsState: StateFlow<AudioOutputUiState> = combine(
        currentAudioSpecs,
        UsbDacManager.state,
    ) { sourceSpecs, dacState ->
        buildAudioOutputUiState(sourceSpecs, dacState)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STATE_FLOW_STOP_TIMEOUT_MS),
        initialValue = buildAudioOutputUiState(currentAudioSpecs.value, UsbDacManager.state.value),
    )
    val audioOutputState: StateFlow<AudioOutputUiState> = audioOutputDiagnosticsState
        .map { diag ->
            diag.copy(
                clockDriftPpmX10 = 0,
                underrunCount = 0L,
                stallCount = 0L,
                maxStallMs = 0L
            )
        }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STATE_FLOW_STOP_TIMEOUT_MS),
            initialValue = buildAudioOutputUiState(currentAudioSpecs.value, UsbDacManager.state.value).copy(
                clockDriftPpmX10 = 0,
                underrunCount = 0L,
                stallCount = 0L,
                maxStallMs = 0L
            )
        )
    val isPlaying = MutableStateFlow(value = false)
    val currentPosition = MutableStateFlow(0L)
    val currentDuration = MutableStateFlow(0L)
    val playbackProgress = MutableStateFlow(0f)
    val isShuffle = MutableStateFlow(value = false)
    val queueShuffleVersion = MutableStateFlow(0L)
    val repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF) // 0: Off, 1: One, 2: All
    val isLiked = MutableStateFlow(value = false)
    val queueSource = MutableStateFlow(DEFAULT_QUEUE_SOURCE)

    // User settings & preferences
    private val settingsPreferencesRepository = SettingsPreferencesRepository(application)
    val nowPlayingStyle: StateFlow<NowPlayingStyle> = settingsPreferencesRepository.nowPlayingStyle
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = NowPlayingStyle.MODERN
        )
    val nowPlayingBlendStyle: StateFlow<NowPlayingBlendStyle> = settingsPreferencesRepository.nowPlayingBlendStyle
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = NowPlayingBlendStyle.LINEAR
        )
    val nowPlayingSeekbarStyle: StateFlow<NowPlayingSeekbarStyle> = settingsPreferencesRepository.nowPlayingSeekbarStyle
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = NowPlayingSeekbarStyle.WAVY
        )
    val nowPlayingShowTrackBadges: StateFlow<Boolean> = settingsPreferencesRepository.nowPlayingShowTrackBadges
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = true
        )
    val nowPlayingAudioReactiveBg: StateFlow<Boolean> = settingsPreferencesRepository.nowPlayingAudioReactiveBg
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = true
        )
    private val _appWallpaperState = MutableStateFlow(AppWallpaperState.EMPTY)
    val appWallpaperState: StateFlow<AppWallpaperState> = _appWallpaperState.asStateFlow()
    val themeMode = MutableStateFlow(DEFAULT_THEME_MODE) // "system", "light", "dark"
    val dynamicColor = MutableStateFlow(true)
    val songDynamicColor = MutableStateFlow(true)
    private val _songSeedColorArgb = MutableStateFlow<Int?>(null)
    val songSeedColorArgb: StateFlow<Int?> = _songSeedColorArgb.asStateFlow()
    private val songSeedColorCache = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > 128
    }
    val amoledMode = MutableStateFlow(false)
    val isLibraryGridView = MutableStateFlow(false)
    val minAudioDurationSec = MutableStateFlow(DEFAULT_MIN_DURATION_SEC) // 0, 10, 15, 30, 60
    val libraryScanMode = MutableStateFlow(
        com.quandot.musicplayer.core.common.PermissionHelper.getScanMode(application)
    )
    val customScanFolders = MutableStateFlow<Set<String>>(emptySet())
    val safScanUris = MutableStateFlow<Set<String>>(emptySet())
    val sleepTimerMinutes: StateFlow<Int> = PlaybackService.sleepTimerMinutes
    val sleepTimerRemainingSec: StateFlow<Long> = PlaybackService.sleepTimerRemainingSec
    val sleepTimerTargetEpochMs: StateFlow<Long> = PlaybackService.sleepTimerTargetEpochMs
    private val _playbackErrorEvent = MutableStateFlow<PlaybackErrorEvent?>(null)
    val playbackErrorEvent: StateFlow<PlaybackErrorEvent?> = _playbackErrorEvent.asStateFlow()
    val autoPlayOnHeadset = MutableStateFlow(false)
    val keepScreenOnInPlayer = MutableStateFlow(false)
    val lyricsFontSize = MutableStateFlow(DEFAULT_LYRICS_FONT_SIZE) // "small", "medium", "large"
    val lyricsAlignment = MutableStateFlow(DEFAULT_LYRICS_ALIGNMENT) // "left", "center"
    val lyricsAutoScroll = MutableStateFlow(true)
    val lyricsAutoOpenLandscape = MutableStateFlow(true)
    val lyricsDelayNormalMs = MutableStateFlow(0)
    val lyricsDelayBluetoothMs = MutableStateFlow(0)
    val lyricsDelayBitPerfectMs = MutableStateFlow(0)
    val songLyricsDelays = MutableStateFlow<Map<String, Int>>(emptyMap())
    val lyricsAutoDownload = MutableStateFlow(true)
    val lyricsPreferOnline = MutableStateFlow(false)
    val lyricsWifiOnly = MutableStateFlow(false)
    val lyricsProviders = MutableStateFlow(LyricsProviderConfig.defaultList())
    private val lyricsProvidersJson = Json { ignoreUnknownKeys = true }
    val lyricsCacheSizeFormatted = MutableStateFlow("0 B")
    val lyricsCacheVersion = MutableStateFlow(0)
    private val lyricsApiKeyVault by lazy { LyricsApiKeyVault.getInstance(getApplication()) }
    val freeTranslationServers = MutableStateFlow<List<FreeTranslationServerProfile>>(emptyList())
    val translationProviderProfiles = MutableStateFlow<List<TranslationProviderProfile>>(emptyList())
    val lyricsEnhancementConfig = MutableStateFlow(LyricsEnhancementConfig())
    val openNowPlayingRequest = MutableStateFlow(false)

    val nowPlayingPreferences: StateFlow<NowPlayingPreferences> by lazy(LazyThreadSafetyMode.NONE) {
        val styleFlow = combine(
            nowPlayingStyle,
            nowPlayingBlendStyle,
            nowPlayingSeekbarStyle,
            nowPlayingShowTrackBadges,
            nowPlayingAudioReactiveBg,
        ) { style, blend, seekbar, showBadges, audioReactiveBg ->
            arrayOf<Any>(style, blend, seekbar, showBadges, audioReactiveBg)
        }
        val colorAndLyricsDisplayFlow = combine(
            dynamicColor,
            songDynamicColor,
            lyricsFontSize,
            lyricsAlignment,
            lyricsAutoScroll,
        ) { dynColor, songDynColor, fontSize, alignment, autoScroll ->
            arrayOf<Any>(dynColor, songDynColor, fontSize, alignment, autoScroll)
        }
        val lyricsOnlineFlagsFlow = combine(lyricsAutoDownload, lyricsPreferOnline) { autoDownload, preferOnline ->
            autoDownload to preferOnline
        }
        val lyricsFetchFlow = combine(
            lyricsAutoOpenLandscape,
            lyricsOnlineFlagsFlow,
            lyricsWifiOnly,
            lyricsProviders,
            lyricsCacheVersion,
        ) { autoOpenLand, onlineFlags, wifiOnly, providers, cacheVer ->
            arrayOf(autoOpenLand, onlineFlags.first, onlineFlags.second, wifiOnly, providers, cacheVer)
        }
        val lyricsDelayFlow = combine(
            lyricsDelayNormalMs,
            lyricsDelayBluetoothMs,
            lyricsDelayBitPerfectMs,
            songLyricsDelays,
            lyricsEnhancementConfig,
        ) { normalMs, btMs, bitPerfectMs, perSongDelays, enhanceCfg ->
            arrayOf(normalMs, btMs, bitPerfectMs, perSongDelays, enhanceCfg)
        }
        combine(styleFlow, colorAndLyricsDisplayFlow, lyricsFetchFlow, lyricsDelayFlow) { s, c, f, d ->
            @Suppress("UNCHECKED_CAST")
            NowPlayingPreferences(
                style = s[0] as NowPlayingStyle,
                blendStyle = s[1] as NowPlayingBlendStyle,
                seekbarStyle = s[2] as NowPlayingSeekbarStyle,
                showTrackBadges = s[3] as Boolean,
                audioReactiveBackground = s[4] as Boolean,
                dynamicColor = c[0] as Boolean,
                songDynamicColor = c[1] as Boolean,
                lyricsFontSize = c[2] as String,
                lyricsAlignment = c[3] as String,
                lyricsAutoScroll = c[4] as Boolean,
                lyricsAutoOpenLandscape = f[0] as Boolean,
                lyricsAutoDownload = f[1] as Boolean,
                lyricsPreferOnline = f[2] as Boolean,
                lyricsWifiOnly = f[3] as Boolean,
                lyricsProviders = f[4] as List<LyricsProviderConfig>,
                lyricsCacheVersion = f[5] as Int,
                lyricsDelayNormalMs = d[0] as Int,
                lyricsDelayBluetoothMs = d[1] as Int,
                lyricsDelayBitPerfectMs = d[2] as Int,
                songLyricsDelays = d[3] as Map<String, Int>,
                lyricsEnhancementConfig = d[4] as LyricsEnhancementConfig,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = NowPlayingPreferences(
                style = nowPlayingStyle.value,
                blendStyle = nowPlayingBlendStyle.value,
                seekbarStyle = nowPlayingSeekbarStyle.value,
                showTrackBadges = nowPlayingShowTrackBadges.value,
                audioReactiveBackground = nowPlayingAudioReactiveBg.value,
                dynamicColor = dynamicColor.value,
                songDynamicColor = songDynamicColor.value,
                lyricsFontSize = lyricsFontSize.value,
                lyricsAlignment = lyricsAlignment.value,
                lyricsAutoScroll = lyricsAutoScroll.value,
                lyricsAutoOpenLandscape = lyricsAutoOpenLandscape.value,
                lyricsAutoDownload = lyricsAutoDownload.value,
                lyricsPreferOnline = lyricsPreferOnline.value,
                lyricsWifiOnly = lyricsWifiOnly.value,
                lyricsProviders = lyricsProviders.value,
                lyricsCacheVersion = lyricsCacheVersion.value,
                lyricsDelayNormalMs = lyricsDelayNormalMs.value,
                lyricsDelayBluetoothMs = lyricsDelayBluetoothMs.value,
                lyricsDelayBitPerfectMs = lyricsDelayBitPerfectMs.value,
                songLyricsDelays = songLyricsDelays.value,
                lyricsEnhancementConfig = lyricsEnhancementConfig.value,
            )
        )
    }

    // ═══ Initialization & Controller Binding ═══
    init {
        PerfTrace.section("PD:VM:InitPrefs") {
            themeMode.value = prefs.getString(PREF_THEME_MODE, DEFAULT_THEME_MODE) ?: DEFAULT_THEME_MODE
            dynamicColor.value = prefs.getBoolean(PREF_DYNAMIC_COLOR, true)
            songDynamicColor.value = prefs.getBoolean(PREF_SONG_DYNAMIC_COLOR, true)
            amoledMode.value = prefs.getBoolean(PREF_AMOLED_MODE, false)
            isLibraryGridView.value = prefs.getBoolean(PREF_SAVED_GRID_VIEW, false)
            val defaultMinSec = if (prefs.getBoolean(PREF_FILTER_SHORT_AUDIO, true)) DEFAULT_MIN_DURATION_SEC else 0
            minAudioDurationSec.value = prefs.getInt(PREF_MIN_AUDIO_DURATION_SEC, defaultMinSec)
            libraryScanMode.value = com.quandot.musicplayer.core.common.PermissionHelper.getScanMode(getApplication())
            customScanFolders.value = (prefs.getStringSet(PREF_CUSTOM_SCAN_FOLDERS, emptySet()) ?: emptySet())
                .asSequence()
                .map { it.replace('\\', '/').trimEnd('/') }
                .filter { it.isNotBlank() }
                .toSet()
            safScanUris.value = (prefs.getStringSet(PREF_SAF_SCAN_URIS, emptySet()) ?: emptySet())
                .asSequence()
                .filter { it.isNotBlank() }
                .toSet()
            autoPlayOnHeadset.value = prefs.getBoolean(PREF_AUTO_PLAY_HEADSET, false)
            keepScreenOnInPlayer.value = prefs.getBoolean(PREF_KEEP_SCREEN_ON_PLAYER, false)
            lyricsFontSize.value = prefs.getString(PREF_LYRICS_FONT_SIZE, DEFAULT_LYRICS_FONT_SIZE) ?: DEFAULT_LYRICS_FONT_SIZE
            lyricsAlignment.value = prefs.getString(PREF_LYRICS_ALIGNMENT, DEFAULT_LYRICS_ALIGNMENT) ?: DEFAULT_LYRICS_ALIGNMENT
            lyricsAutoScroll.value = prefs.getBoolean(PREF_LYRICS_AUTO_SCROLL, true)
            lyricsAutoOpenLandscape.value = prefs.getBoolean(PREF_LYRICS_AUTO_OPEN_LANDSCAPE, true)
            lyricsDelayNormalMs.value = prefs.getInt(PREF_LYRICS_DELAY_NORMAL_MS, 0)
            lyricsDelayBluetoothMs.value = prefs.getInt(PREF_LYRICS_DELAY_BLUETOOTH_MS, 0)
            lyricsDelayBitPerfectMs.value = prefs.getInt(PREF_LYRICS_DELAY_BIT_PERFECT_MS, 0)
            songLyricsDelays.value = decodeSongLyricsDelays(prefs.getString(PREF_SONG_LYRICS_DELAYS, null))
            val savedAutoDownload = prefs.getBoolean(PREF_LYRICS_AUTO_DOWNLOAD, true)
            lyricsAutoDownload.value = savedAutoDownload
            lyricsPreferOnline.value = savedAutoDownload && prefs.getBoolean(PREF_LYRICS_PREFER_ONLINE, false)
            lyricsWifiOnly.value = prefs.getBoolean(PREF_LYRICS_WIFI_ONLY, false)
            lyricsProviders.value = decodeLyricsProviders(prefs.getString(PREF_LYRICS_PROVIDERS, null))
            val loadedProfiles = decodeTranslationProviderProfiles(
                prefs.getString(PREF_LYRICS_TRANSLATION_PROFILES, null)
            )
            translationProviderProfiles.value = loadedProfiles
            val savedActiveProfileId = prefs.getString(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID, null)
            val activeProfile = loadedProfiles.firstOrNull { it.id == savedActiveProfileId }
                ?: loadedProfiles.firstOrNull()

            val savedByokProvider = activeProfile?.providerType ?: runCatching {
                ByokProviderType.valueOf(
                    prefs.getString(PREF_LYRICS_BYOK_PROVIDER, ByokProviderType.GEMINI.name)
                        ?: ByokProviderType.GEMINI.name
                )
            }.getOrDefault(ByokProviderType.GEMINI)
            val savedProviderMode = runCatching {
                TranslationProviderMode.valueOf(
                    prefs.getString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.FREE.name)
                        ?: TranslationProviderMode.FREE.name
                )
            }.getOrDefault(TranslationProviderMode.FREE)
            val resolvedModel = activeProfile?.model?.takeIf { it.isNotBlank() }
                ?: prefs.getString(PREF_LYRICS_BYOK_MODEL, savedByokProvider.defaultModel)
                    ?.takeIf { it.isNotBlank() }
                ?: savedByokProvider.defaultModel
            val resolvedBaseUrl = activeProfile?.baseUrl?.takeIf { it.isNotBlank() }
                ?: prefs.getString(PREF_LYRICS_BYOK_BASE_URL, savedByokProvider.defaultBaseUrl)
                    ?.takeIf { it.isNotBlank() }
                ?: savedByokProvider.defaultBaseUrl

            val legacyFreeEndpoint = prefs.getString(PREF_LYRICS_FREE_ENDPOINT, "").orEmpty().trim()
            val rawFreeServers = decodeFreeTranslationServers(
                prefs.getString(PREF_LYRICS_FREE_SERVERS, null)
            )
            val savedActiveFreeId = prefs.getString(PREF_LYRICS_ACTIVE_FREE_SERVER_ID, null)
            val loadedFreeServers: List<FreeTranslationServerProfile>
            val resolvedActiveFreeId: String
            val resolvedFreeEndpoint: String
            if (rawFreeServers.isEmpty() && legacyFreeEndpoint.isNotBlank()) {
                val migratedId = java.util.UUID.randomUUID().toString()
                val hostLabel = runCatching { java.net.URI(legacyFreeEndpoint).host?.takeIf { it.isNotBlank() } }
                    .getOrNull() ?: legacyFreeEndpoint
                val migrated = FreeTranslationServerProfile(
                    id = migratedId,
                    alias = hostLabel,
                    endpointUrl = legacyFreeEndpoint,
                )
                loadedFreeServers = listOf(migrated)
                resolvedActiveFreeId = migratedId
                resolvedFreeEndpoint = legacyFreeEndpoint
                persistFreeTranslationServers(loadedFreeServers, resolvedActiveFreeId, resolvedFreeEndpoint)
            } else {
                loadedFreeServers = rawFreeServers
                val matched = savedActiveFreeId
                    ?.takeIf { it != FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID }
                    ?.let { id -> loadedFreeServers.firstOrNull { it.id == id } }
                if (matched != null) {
                    resolvedActiveFreeId = matched.id
                    resolvedFreeEndpoint = matched.endpointUrl
                } else {
                    resolvedActiveFreeId = FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID
                    resolvedFreeEndpoint = ""
                }
            }
            freeTranslationServers.value = loadedFreeServers

            val effectiveInitialProviderMode = if (
                savedProviderMode == TranslationProviderMode.BYOK && loadedProfiles.isEmpty()
            ) {
                TranslationProviderMode.FREE
            } else {
                savedProviderMode
            }
            lyricsEnhancementConfig.value = LyricsEnhancementConfig(
                autoTransliterate = prefs.getBoolean(PREF_LYRICS_AUTO_TRANSLIT, false),
                keepPinyinDiacritics = prefs.getBoolean(PREF_LYRICS_KEEP_PINYIN_DIACRITICS, true),
                autoTranslate = prefs.getBoolean(PREF_LYRICS_AUTO_TRANSLATE, false),
                targetLanguage = prefs.getString(PREF_LYRICS_TARGET_LANG, "").orEmpty(),
                providerMode = effectiveInitialProviderMode,
                freeCustomEndpoint = resolvedFreeEndpoint,
                activeFreeServerId = resolvedActiveFreeId,
                byokProvider = savedByokProvider,
                byokModel = resolvedModel,
                byokBaseUrl = resolvedBaseUrl,
                activeByokProfileId = activeProfile?.id,
                activeByokProfileName = activeProfile?.alias,
                hasByokApiKey = false,
            )
            viewModelScope.launch(AppDispatchers.backgroundWorker) {
                val activeId = activeProfile?.id
                val hasKey = if (activeId != null) {
                    lyricsApiKeyVault.hasProfileApiKey(activeId) || lyricsApiKeyVault.hasApiKey(savedByokProvider)
                } else {
                    lyricsApiKeyVault.hasApiKey(savedByokProvider)
                }
                // Migrate legacy single-provider key into a first profile so users never lose saved credentials
                if (loadedProfiles.isEmpty() && hasKey) {
                    val legacyKey = lyricsApiKeyVault.getApiKey(savedByokProvider).orEmpty()
                    if (legacyKey.isNotBlank()) {
                        val migratedId = java.util.UUID.randomUUID().toString()
                        val migrated = TranslationProviderProfile(
                            id = migratedId,
                            alias = savedByokProvider.name.lowercase(Locale.ROOT)
                                .replaceFirstChar { it.uppercaseChar() },
                            providerType = savedByokProvider,
                            model = resolvedModel,
                            baseUrl = resolvedBaseUrl,
                        )
                        lyricsApiKeyVault.saveProfileApiKey(migratedId, legacyKey)
                        val updatedList = listOf(migrated)
                        persistTranslationProviderProfiles(updatedList, migratedId)
                        translationProviderProfiles.value = updatedList
                        lyricsEnhancementConfig.update {
                            it.copy(
                                providerMode = savedProviderMode,
                                activeByokProfileId = migratedId,
                                activeByokProfileName = migrated.alias,
                                hasByokApiKey = true,
                            )
                        }
                        return@launch
                    }
                }
                if (loadedProfiles.isEmpty() && savedProviderMode == TranslationProviderMode.BYOK) {
                    prefs.edit { putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.FREE.name) }
                }
                if (hasKey) {
                    lyricsEnhancementConfig.update { it.copy(hasByokApiKey = true) }
                }
            }
            val savedSort = prefs.getString(PREF_SORT_OPTION, SortOption.TITLE_AZ.name) ?: SortOption.TITLE_AZ.name
            sortOption.value = runCatching { SortOption.valueOf(savedSort) }.getOrDefault(SortOption.TITLE_AZ)
            repeatMode.value = prefs.getInt(PREF_REPEAT_MODE, Player.REPEAT_MODE_OFF)
            isShuffle.value = prefs.getBoolean(PREF_IS_SHUFFLE, false)
            queueSource.value = prefs.getString(PREF_QUEUE_SOURCE, DEFAULT_QUEUE_SOURCE) ?: DEFAULT_QUEUE_SOURCE
        }
        initMediaController()
        initAudioSpecsTracker()
        initSongDynamicColorTracker()
        initAppWallpaperTracker()
        refreshLyricsCacheSize()
        refreshPlaylists()
    }

    private fun initAppWallpaperTracker() {
        viewModelScope.launch {
            settingsPreferencesRepository.appWallpaperEnabled
                .distinctUntilChanged()
                .collect { enabled ->
                    _appWallpaperState.update { it.copy(enabled = enabled) }
                }
        }
        viewModelScope.launch {
            settingsPreferencesRepository.appWallpaperTransparency
                .distinctUntilChanged()
                .collect { transparency ->
                    _appWallpaperState.update { it.copy(transparency = transparency) }
                }
        }
        viewModelScope.launch {
            settingsPreferencesRepository.appWallpaperPath
                .distinctUntilChanged()
                .collectLatest { path ->
                    if (path.isNullOrBlank()) {
                        _appWallpaperState.update { it.copy(filePath = null, bitmap = null) }
                        return@collectLatest
                    }
                    val current = _appWallpaperState.value
                    if ((current.filePath == path) && (current.bitmap != null)) {
                        return@collectLatest
                    }
                    val decoded = withContext(Dispatchers.IO) {
                        AppWallpaperStorage.loadBitmap(path)?.asImageBitmap()
                    }
                    if (decoded != null) {
                        _appWallpaperState.update { it.copy(filePath = path, bitmap = decoded) }
                    } else {
                        _appWallpaperState.update { it.copy(filePath = null, bitmap = null) }
                        settingsPreferencesRepository.setAppWallpaperPath(null)
                    }
                }
        }
    }

    private fun initSongDynamicColorTracker() {
        viewModelScope.launch {
            val artManager = AlbumArtManager.getInstance(getApplication())
            var lastCacheVersion = -1L
            var lastResolvedSongId: Long? = null
            var lastEnabled: Boolean? = null
            combine(songDynamicColor, currentSong, artManager.cacheVersion) { enabled, song, version ->
                Triple(enabled, song, version)
            }
                .distinctUntilChanged { old, new ->
                    (old.first == new.first) &&
                        (old.third == new.third) &&
                        (old.second?.id == new.second?.id) &&
                        (old.second?.albumId == new.second?.albumId) &&
                        (old.second?.albumArtUri == new.second?.albumArtUri) &&
                        (old.second?.path == new.second?.path)
                }
                .collectLatest { (enabled, song, cacheVersion) ->
                    if (cacheVersion != lastCacheVersion) {
                        lastCacheVersion = cacheVersion
                        synchronized(songSeedColorCache) { songSeedColorCache.clear() }
                    }
                    if ((!enabled) || (song == null)) {
                        lastResolvedSongId = song?.id
                        lastEnabled = enabled
                        _songSeedColorArgb.value = null
                        return@collectLatest
                    }
                    // Defer global MaterialTheme seed emissions across track skips so Classic NowPlaying
                    // animations finish before triggering an app-wide colorScheme recomposition.
                    val shouldDeferForTrackSwitch = (lastEnabled == true) &&
                        (lastResolvedSongId != null) &&
                        (lastResolvedSongId != song.id)
                    val switchStartedMs = SystemClock.elapsedRealtime()
                    val request = song.toAlbumArtRequest()
                    val cacheKey = request.albumKey
                    val sharedSeedKey = "${cacheVersion}_${request.albumKey}"
                    val cached = synchronized(songSeedColorCache) { songSeedColorCache[cacheKey] }
                        ?: MaterialYouColorEngine.getCachedSeedColorArgb(sharedSeedKey)
                    val resolvedSeed = if (cached != null) {
                        synchronized(songSeedColorCache) { songSeedColorCache[cacheKey] = cached }
                        if (cached != 0) {
                            withContext(AppDispatchers.backgroundWorker) {
                                MaterialYouColorEngine.buildColorScheme(cached, darkTheme = true)
                                MaterialYouColorEngine.buildColorScheme(cached, darkTheme = false)
                            }
                        }
                        if (cached == 0) null else cached
                    } else {
                        val bitmap = withContext(AppDispatchers.ioWorker) {
                            artManager.loadBitmap(request, ArtResolutionBucket.THUMBNAIL)
                        }
                        val extracted = withContext(AppDispatchers.backgroundWorker) {
                            val seed = if (bitmap != null) {
                                MaterialYouColorEngine.extractSeedColorArgbCached(sharedSeedKey, bitmap)
                            } else {
                                MaterialYouColorEngine.extractEmptyCoverSeedArgb()
                            }
                            if ((seed != null) && (seed != 0)) {
                                MaterialYouColorEngine.buildColorScheme(seed, darkTheme = true)
                                MaterialYouColorEngine.buildColorScheme(seed, darkTheme = false)
                            }
                            seed
                        }
                        if (extracted != null) {
                            synchronized(songSeedColorCache) {
                                songSeedColorCache[cacheKey] = extracted
                            }
                        }
                        extracted
                    }
                    if (shouldDeferForTrackSwitch) {
                        seekJob?.join()
                        val elapsedMs = SystemClock.elapsedRealtime() - switchStartedMs
                        val remainingMs = resolveSongColorSettleDelayRemainingMs(
                            shouldDeferForTrackSwitch = true,
                            isNowPlayingExpanded = isNowPlayingExpanded,
                            elapsedSinceSwitchMs = elapsedMs,
                            settleDelayMs = SONG_DYNAMIC_COLOR_SETTLE_DELAY_MS,
                        )
                        if (remainingMs > 0L) delay(remainingMs.milliseconds)
                    }
                    lastResolvedSongId = song.id
                    lastEnabled = true
                    if (_songSeedColorArgb.value != resolvedSeed) {
                        _songSeedColorArgb.value = resolvedSeed
                    }
                    val queueSnapshot = currentQueue.value
                    if (queueSnapshot.size > 1) {
                        delay(SONG_DYNAMIC_COLOR_NEIGHBOR_PREWARM_DELAY_MS.milliseconds)
                        val curIdx = currentQueueIndex.value.takeIf { it in queueSnapshot.indices }
                            ?: queueSnapshot.indexOfFirst { it.id == song.id }
                        if (curIdx in queueSnapshot.indices) {
                            val nextSong = queueSnapshot[(curIdx + 1) % queueSnapshot.size]
                            val prevSong = queueSnapshot[(curIdx - 1 + queueSnapshot.size) % queueSnapshot.size]
                            prewarmNeighborDynamicSeed(artManager, cacheVersion, nextSong)
                            if ((prevSong.id != nextSong.id) && (prevSong.albumId != nextSong.albumId)) {
                                prewarmNeighborDynamicSeed(artManager, cacheVersion, prevSong)
                            }
                        }
                    }
                }
        }
    }

    private suspend fun prewarmNeighborDynamicSeed(
        artManager: AlbumArtManager,
        cacheVersion: Long,
        song: Song,
    ) {
        val request = song.toAlbumArtRequest()
        val cacheKey = request.albumKey
        val sharedSeedKey = "${cacheVersion}_$cacheKey"
        val cached = synchronized(songSeedColorCache) { songSeedColorCache[cacheKey] }
            ?: MaterialYouColorEngine.getCachedSeedColorArgb(sharedSeedKey)
        if (cached != null) return
        val bitmap = artManager.getFromL1(cacheKey, ArtResolutionBucket.THUMBNAIL)?.bitmap
            ?: withContext(AppDispatchers.ioWorker) {
                runCatching { artManager.loadBitmap(request, ArtResolutionBucket.THUMBNAIL) }.getOrNull()
            }
        val extracted = withContext(AppDispatchers.backgroundWorker) {
            val seed = if (bitmap != null) {
                MaterialYouColorEngine.extractSeedColorArgbCached(sharedSeedKey, bitmap)
            } else {
                MaterialYouColorEngine.extractEmptyCoverSeedArgb()
            }
            if ((seed != null) && (seed != 0)) {
                MaterialYouColorEngine.buildColorScheme(seed, darkTheme = true)
                MaterialYouColorEngine.buildColorScheme(seed, darkTheme = false)
            }
            seed
        }
        if (extracted != null) {
            synchronized(songSeedColorCache) {
                songSeedColorCache[cacheKey] = extracted
            }
        }
    }

    private fun initAudioSpecsTracker() {
        viewModelScope.launch {
            val artManager = AlbumArtManager.getInstance(getApplication())
            currentSong.collectLatest { song ->
                if (song != null) {
                    val artRequest = song.toAlbumArtRequest()
                    artManager.setPinnedAlbumKey(artRequest.albumKey)

                    isLiked.value = favoriteSongIds.value.contains(song.id)
                    val cached = AudioSpecsHelper.getCachedSpecs(song.id)
                    val isExact = AudioSpecsHelper.hasExactCachedSpecs(song.id)
                    val targetNowPlayingBucket = if (nowPlayingStyle.value == NowPlayingStyle.MODERN) {
                        ArtResolutionBucket.ULTRA_RES
                    } else {
                        ArtResolutionBucket.HIGH_RES
                    }
                    if (cached != null && isExact) {
                        currentAudioSpecs.value = cached
                        // Defer high-res cover warm-up so rapid track skips cancel cleanly via collectLatest
                        delay(AUDIO_SPECS_DEFER_MS.milliseconds)
                        withContext(AppDispatchers.ioWorker) {
                            runCatching { artManager.loadEntry(artRequest, targetNowPlayingBucket, isPriority = false) }
                        }
                    } else {
                        currentAudioSpecs.value = cached ?: AudioSpecsHelper.getFastFallbackSpecs(song)
                        // Defer IO header parse and high-res art preload so rapid skips cancel before hitting storage/IPC
                        delay(AUDIO_SPECS_DEFER_MS.milliseconds)
                        val exactCachedAfterDelay = if (AudioSpecsHelper.hasExactCachedSpecs(song.id)) {
                            AudioSpecsHelper.getCachedSpecs(song.id)
                        } else {
                            null
                        }
                        val specs = exactCachedAfterDelay ?: run {
                            val exoFormat = PlaybackService.currentAudioFormat.value?.takeIf { it.songId == song.id }
                            withContext(AppDispatchers.ioWorker) {
                                AudioSpecsHelper.getAudioSpecs(getApplication(), song, exoFormat)
                            }
                        }
                        if (currentSong.value?.id == song.id) {
                            currentAudioSpecs.value = specs
                        }
                        withContext(AppDispatchers.ioWorker) {
                            runCatching { artManager.loadEntry(artRequest, targetNowPlayingBucket, isPriority = false) }
                        }
                    }
                } else {
                    artManager.setPinnedAlbumKey(null)
                    currentAudioSpecs.value = ""
                }
            }
        }
        viewModelScope.launch {
            PlaybackService.currentAudioFormat.collectLatest { exoFormat ->
                val song = currentSong.value ?: return@collectLatest
                if (exoFormat == null || exoFormat.songId != song.id) return@collectLatest
                if (AudioSpecsHelper.hasExactCachedSpecs(song.id)) return@collectLatest

                delay(AUDIO_SPECS_DEFER_MS.milliseconds)
                if (currentSong.value?.id != song.id || AudioSpecsHelper.hasExactCachedSpecs(song.id)) {
                    return@collectLatest
                }
                val specs = withContext(AppDispatchers.ioWorker) {
                    AudioSpecsHelper.getAudioSpecs(getApplication(), song, exoFormat)
                }
                if (currentSong.value?.id == song.id) {
                    currentAudioSpecs.value = specs
                }
            }
        }
    }

    private fun initMediaController() {
        val sessionToken = SessionToken(
            getApplication(),
            ComponentName(getApplication(), PlaybackService::class.java)
        )
        controllerFuture = MediaController.Builder(getApplication(), sessionToken).buildAsync()
        controllerFuture?.addListener({
            try {
                mediaController = controllerFuture?.get()?.apply {
                    val savedRepeat = prefs.getInt(PREF_REPEAT_MODE, Player.REPEAT_MODE_OFF)
                    val physicalShuffle = PlaybackService.isPhysicalShuffleEnabled.value

                    // Apply persisted repeat flag only when the service is idle with no active media item;
                    // ExoPlayer's internal shuffleModeEnabled stays false because PlayDepth shuffles physically.
                    if (!isPlaying && currentMediaItem == null) {
                        repeatMode = savedRepeat
                    }
                    shuffleModeEnabled = false

                    // Synchronize UI state immediately with the live PlaybackService session
                    this@MusicViewModel.isPlaying.value = isPlaying
                    this@MusicViewModel.repeatMode.value = repeatMode
                    this@MusicViewModel.isShuffle.value = physicalShuffle
                    if (isPlaying) {
                        startProgressTracker()
                    }

                    addListener(
                        object : Player.Listener {
                            override fun onIsPlayingChanged(playing: Boolean) {
                                this@MusicViewModel.isPlaying.value = playing
                                if (playing) {
                                    consecutivePlaybackErrors = 0
                                    startProgressTracker()
                                } else {
                                    stopProgressTracker()
                                }
                            }

                            override fun onPlaybackStateChanged(playbackState: Int) {
                                when (playbackState) {
                                    Player.STATE_IDLE -> {
                                        this@MusicViewModel.isPlaying.value = false
                                        stopProgressTracker()
                                    }
                                    Player.STATE_BUFFERING -> Unit
                                    Player.STATE_READY -> {
                                        consecutivePlaybackErrors = 0
                                        currentDuration.value = duration.coerceAtLeast(0L)
                                    }
                                    Player.STATE_ENDED -> {
                                        this@MusicViewModel.isPlaying.value = false
                                        val finalDur = duration.takeIf { it > 0L }
                                            ?: this@MusicViewModel.currentDuration.value
                                        if (finalDur > 0L) {
                                            this@MusicViewModel.currentDuration.value = finalDur
                                            this@MusicViewModel.currentPosition.value = finalDur
                                        }
                                        this@MusicViewModel.playbackProgress.value = 1f
                                    }
                                }
                            }

                        override fun onPlayerError(error: PlaybackException) {
                            pendingTrackMediaId = null
                            pendingResetDeadlineMs = 0L
                            this@MusicViewModel.isPlaying.value = false
                            stopProgressTracker()

                            val failedTitle = this@MusicViewModel.currentSong.value?.title
                                ?: currentMediaItem?.mediaMetadata?.title?.toString()
                                ?: EXTERNAL_TRACK_FALLBACK_TITLE
                            val maxSkips = minOf(MAX_CONSECUTIVE_AUTO_SKIPS, (mediaItemCount - 1).coerceAtLeast(0))
                            val shouldAutoSkip = consecutivePlaybackErrors < maxSkips && hasNextMediaItem()
                            PDLog.w(
                                PDLog.UI,
                                "VM_PLAYER_ERR",
                                "code=${error.errorCodeName} title='$failedTitle' skips=$consecutivePlaybackErrors/$maxSkips autoSkip=$shouldAutoSkip"
                            )
                            _playbackErrorEvent.value = PlaybackErrorEvent(
                                id = errorEventIdCounter.getAndIncrement(),
                                songTitle = failedTitle,
                                skippedToNext = shouldAutoSkip
                            )
                            if (shouldAutoSkip) {
                                consecutivePlaybackErrors++
                                runCatching {
                                    seekToNextMediaItem()
                                    prepare()
                                    play()
                                }
                            }
                        }

                        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                            val mediaItem = item ?: return
                            val mediaIdStr = mediaItem.mediaId
                            val queue = currentQueue.value
                            val currentIdx = currentMediaItemIndex
                            val fallbackDur = duration.takeIf { it > 0L } ?: 0L
                            val found = resolveSongFromMediaId(
                                mediaId = mediaIdStr,
                                index = currentIdx,
                                queue = queue,
                                fallbackSongs = _allSongs.value,
                                requireIndexSongIdMatch = true
                            ) ?: reconstructSongFromMediaItem(mediaItem, fallbackDurationMs = fallbackDur)
                            val songId = found?.id ?: mediaIdStr.substringBefore('#').toLongOrNull() ?: return

                            if (found != null) {
                                val current = this@MusicViewModel.currentSong.value
                                val isSameSongInstance = isSameSongInstance(found, current)

                                val currentQueueMatchesIdx = (currentIdx in queue.indices) && isSameSongInstance(queue[currentIdx], found)
                                val resolvedQueueIdx = if (!controllerQueueDesynced && currentQueueMatchesIdx) {
                                    currentIdx
                                } else {
                                    queue.indexOfFirst { isSameSongInstance(it, found) }
                                        .takeIf { it >= 0 } ?: currentIdx.coerceAtLeast(0)
                                }
                                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && isSameSongInstance) {
                                    // Queue reorder/chunk staging keeps the same track playing; refresh index without resetting position
                                    this@MusicViewModel.currentQueueIndex.value = resolvedQueueIdx
                                    val alignedSong = queue.getOrNull(resolvedQueueIdx) ?: found
                                    if (alignedSong != current) {
                                        this@MusicViewModel.currentSong.value = alignedSong
                                    }
                                    return
                                }

                                val expectedKey = pendingTrackMediaId
                                if (expectedKey != null) {
                                    val expectedSongId = expectedKey.substringBefore('#').toLongOrNull()
                                    val matchesPending = (mediaIdStr == expectedKey) ||
                                        (expectedSongId != null && songId == expectedSongId)
                                    if (!matchesPending) {
                                        // Skip stale transition event when user skipped rapidly to a newer target track
                                        return
                                    }
                                    pendingTrackMediaId = null
                                    pendingResetDeadlineMs = 0L
                                }

                                recordSongPlayed(songId)
                                seekHoldUntilElapsedMs = 0L
                                this@MusicViewModel.currentPosition.value = 0L
                                this@MusicViewModel.playbackProgress.value = 0f
                                this@MusicViewModel.currentDuration.value = found.duration
                                this@MusicViewModel.currentQueueIndex.value = resolvedQueueIdx
                                this@MusicViewModel.currentSong.value = found
                                if (prefs.getLong(PREF_LAST_SONG_ID, -1L) != found.id) {
                                    prefs.edit { putLong(PREF_LAST_SONG_ID, found.id) }
                                }
                                if (isPlaying) {
                                    startProgressTracker()
                                }
                            }
                        }

                        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                            // Physical queue shuffling keeps ExoPlayer's ShuffleOrder disabled; ignore false resets.
                            if (shuffleModeEnabled) {
                                this@apply.shuffleModeEnabled = false
                            }
                        }

                        override fun onRepeatModeChanged(newRepeatMode: Int) {
                            if ((repeatToggleJob?.isActive == true) &&
                                (pendingRepeatMode != null) &&
                                (newRepeatMode != pendingRepeatMode)
                            ) {
                                return
                            }
                            this@MusicViewModel.repeatMode.value = newRepeatMode
                        }
                    },
                    )
                }
                val externalPending = pendingExternalSong
                if (externalPending != null) {
                    pendingExternalSong = null
                    playSong(externalPending, listOf(externalPending), sourceName = externalPending.album)
                    openNowPlayingRequest.value = true
                } else {
                    restorePlaybackStateIfPossible()
                }
            } catch (e: Exception) {
                PDLog.e(PDLog.UI, "MEDIA_CTRL_INIT_ERR", "err=${e.message}", e)
            }
        }, ContextCompat.getMainExecutor(getApplication()))
    }

    // ═══ External Intent & Playback Error Events ═══
    fun consumePlaybackErrorEvent() {
        _playbackErrorEvent.value = null
    }

    fun consumeOpenNowPlayingRequest() {
        openNowPlayingRequest.value = false
    }

    fun handleExternalAudioIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == PlaybackService.ACTION_OPEN_NOW_PLAYING ||
            intent.getBooleanExtra(PlaybackService.EXTRA_OPEN_NOW_PLAYING, false)
        ) {
            if (!intent.getBooleanExtra(EXTRA_HANDLED_OPEN_PLAYER, false)) {
                intent.putExtra(EXTRA_HANDLED_OPEN_PLAYER, true)
                openNowPlayingRequest.value = true
                if (currentSong.value == null && mediaController?.currentMediaItem != null) {
                    restorePlaybackStateIfPossible()
                }
            }
            return
        }
        if (intent.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        if (intent.getBooleanExtra(EXTRA_HANDLED_EXTERNAL, false)) return
        intent.putExtra(EXTRA_HANDLED_EXTERNAL, true)

        pendingExternalSong = null

        viewModelScope.launch {
            val existingSongs = _allSongs.value
            val mediaStoreId = if (uri.scheme == "content" && uri.authority == "media") {
                runCatching { ContentUris.parseId(uri) }.getOrNull()
            } else null

            val matched = existingSongs.find { it.contentUri == uri }
                ?: (if (mediaStoreId != null) existingSongs.find { it.id == mediaStoreId } else null)
                ?: (if (uri.scheme == "file" && !uri.path.isNullOrBlank()) existingSongs.find { it.path == uri.path } else null)

            val resolvedSong = matched ?: withContext(Dispatchers.IO) {
                resolveExternalSongFromUri(uri)
            }

            val controller = mediaController
            if (controller != null) {
                playSong(resolvedSong, listOf(resolvedSong), sourceName = resolvedSong.album)
                openNowPlayingRequest.value = true
            } else {
                val queuedExternalSong = assignInstanceId(resolvedSong)
                pendingExternalSong = queuedExternalSong
                currentSong.value = queuedExternalSong
                currentQueue.value = listOf(queuedExternalSong)
                originalQueue.value = listOf(queuedExternalSong)
                currentQueueIndex.value = 0
                currentDuration.value = queuedExternalSong.duration
                openNowPlayingRequest.value = true
            }
        }
    }

    private fun resolveExternalSongFromUri(uri: Uri): Song {
        val appContext = getApplication<Application>()
        var displayName: String? = null
        if (uri.scheme == "content") {
            runCatching {
                appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val col = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (col >= 0) displayName = cursor.getString(col)
                    }
                }
            }
        }
        val fallbackName = (displayName ?: uri.lastPathSegment?.substringAfterLast('/'))
            ?.substringBeforeLast('.')
            ?.takeIf { it.isNotBlank() }
            ?: EXTERNAL_TRACK_FALLBACK_TITLE

        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var duration = 0L

        val mmr = MediaMetadataRetriever()
        fun extractMetadataFields() {
            title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()
            artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()
            album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()
            duration = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        }
        try {
            mmr.setDataSource(appContext, uri)
            extractMetadataFields()
        } catch (_: Exception) {
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                runCatching {
                    mmr.setDataSource(uri.path)
                    extractMetadataFields()
                }
            }
        } finally {
            runCatching { mmr.release() }
        }

        val uriPath = if (uri.scheme == "file") uri.path.orEmpty() else ""
        val mimeType = runCatching { appContext.contentResolver.getType(uri) }.getOrNull()
        val isAiffSource = AiffMetadataHelper.isAiffExtensionOrMime(displayName ?: uriPath, mimeType)
        if (isAiffSource && (duration <= 0L || title.isNullOrBlank() || artist.isNullOrBlank() || album.isNullOrBlank())) {
            AiffMetadataHelper.readMetadataFromUri(appContext, uri)?.let { aiffMeta ->
                if (title.isNullOrBlank()) title = aiffMeta.title
                if (artist.isNullOrBlank()) artist = aiffMeta.artist
                if (album.isNullOrBlank()) album = aiffMeta.album
                if (duration <= 0L && aiffMeta.durationMs > 0L) duration = aiffMeta.durationMs
            }
        }

        // Unified 61-bit high-bit synthetic ID namespace (matches LibraryScannerModels & PlaybackService)
        val syntheticId = computeStableSyntheticSongId("external://$uri")
        return Song(
            id = syntheticId,
            title = title.takeIf { !it.isNullOrBlank() } ?: fallbackName,
            artist = artist.takeIf { !it.isNullOrBlank() } ?: UNKNOWN_ARTIST_FALLBACK,
            album = album.takeIf { !it.isNullOrBlank() } ?: UNKNOWN_ALBUM_FALLBACK,
            duration = duration,
            contentUri = uri,
            albumArtUri = uri,
            path = uriPath
        )
    }

    // ═══ Library Scanning & Artwork Caching ═══
    fun onPermissionGranted() {
        hasStoragePermission.value = true
        loadMusic()
    }

    /**
     * Cancels any active library scan safely.
     */
    fun cancelLibraryScan() {
        scanGeneration.incrementAndGet()
        libraryScanJob?.cancel()
        libraryScanJob = null
        isScanning.value = false
    }

    fun loadMusic(
        forceRescan: Boolean = false,
        clearArtCache: Boolean = false,
        silent: Boolean = false,
        fullMetadataRefresh: Boolean = false
    ) {
        if (!forceRescan && !clearArtCache && (hasCompletedInitialSync || libraryScanJob?.isActive == true)) {
            return
        }
        // Avoid cancelling an active foreground scan for a silent background observer ping
        if (silent && libraryScanJob?.isActive == true) {
            return
        }

        val myGeneration = scanGeneration.incrementAndGet()
        libraryScanJob?.cancel()
        libraryScanJob = viewModelScope.launch {
            // Fast path: hydrate UI immediately from the local SQLite cache on cold start
            if (_allSongs.value.isEmpty() && !clearArtCache) {
                try {
                    val cachedSongs = repository.getCachedSongs()
                    if (cachedSongs.isNotEmpty()) {
                        val cachedAlbums = repository.getCachedAlbums().takeIf { it.isNotEmpty() }
                        val projections = repository.extractLibraryProjections(
                            songs = cachedSongs,
                            preloadedAlbums = cachedAlbums
                        )
                        publishLibrarySnapshot(
                            songs = cachedSongs,
                            albums = projections.albums,
                            artists = projections.artists,
                            folders = projections.folders,
                            genres = projections.genres,
                            yearGroups = projections.yearGroups,
                            targetPreloadAlbumKeys = null
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    PDLog.e(PDLog.SCANNER, "CACHE_HYDRATE_ERR", "err=${t.message}", t)
                }
            }

            // Automatic scanning only runs once on first install; subsequent launches hydrate from SQLite cache only.
            var initialScanDone = prefs.getBoolean(PREF_INITIAL_LIBRARY_SCAN_COMPLETED, false)
            if (!initialScanDone &&
                _allSongs.value.isNotEmpty() &&
                com.quandot.musicplayer.core.common.PermissionHelper.isWelcomeCompleted(getApplication())
            ) {
                initialScanDone = true
                prefs.edit { putBoolean(PREF_INITIAL_LIBRARY_SCAN_COMPLETED, true) }
            }
            if (!forceRescan && !clearArtCache && !fullMetadataRefresh && initialScanDone) {
                hasCompletedInitialSync = true
                return@launch
            }

            // Incremental delta scan: skips unchanged files with zero file I/O
            isScanning.value = true
            try {
                val appContext = getApplication<Application>()
                val artManager = AlbumArtManager.getInstance(appContext)
                val needsParserMigration =
                    prefs.getInt(PREF_METADATA_PARSER_VERSION, 0) < CURRENT_METADATA_PARSER_VERSION
                val forceFullRefresh = clearArtCache || needsParserMigration || fullMetadataRefresh
                val shouldInvalidateAllArt = clearArtCache || needsParserMigration

                if (shouldInvalidateAllArt) {
                    withContext(Dispatchers.IO) {
                        artManager.invalidateAllForRescan()
                    }
                }

                val cloudAccountsToSync = if (!silent) {
                    webDavAccountRepo.accounts.value.filter { it.enabled && it.scanFolders.isNotEmpty() }
                } else {
                    emptyList()
                }

                val config = LibraryScanConfig(
                    scanMode = libraryScanMode.value,
                    minDurationMs = minAudioDurationSec.value * 1000L,
                    customScanFolders = customScanFolders.value,
                    safTreeUris = safScanUris.value,
                    forceFullMetadataRefresh = forceFullRefresh,
                    clearArtCache = shouldInvalidateAllArt
                )

                val result = repository.runIncrementalScan(
                    config = config,
                    emitCompleted = cloudAccountsToSync.isEmpty(),
                )

                if (scanGeneration.get() != myGeneration) return@launch

                hasCompletedInitialSync = true
                prefs.edit {
                    putInt(PREF_METADATA_PARSER_VERSION, CURRENT_METADATA_PARSER_VERSION)
                    putBoolean(PREF_INITIAL_LIBRARY_SCAN_COMPLETED, true)
                }

                val hasLibraryDelta = result.addedCount > 0 || result.updatedCount > 0 || result.removedCount > 0
                if (hasLibraryDelta || _allSongs.value.isEmpty() || shouldInvalidateAllArt) {
                    // Selectively invalidate only albums/tracks added, modified, or removed
                    if (!shouldInvalidateAllArt && result.affectedAlbumKeys.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            artManager.invalidateAlbumArts(result.affectedAlbumKeys)
                        }
                    }

                    val projections = repository.extractLibraryProjections(
                        songs = result.songs,
                        preloadedAlbums = result.albums
                    )

                    publishLibrarySnapshot(
                        songs = result.songs,
                        albums = projections.albums,
                        artists = projections.artists,
                        folders = projections.folders,
                        genres = projections.genres,
                        yearGroups = projections.yearGroups,
                        targetPreloadAlbumKeys = if (!shouldInvalidateAllArt && _allSongs.value.isNotEmpty()) {
                            result.newlyAddedOrUpdatedAlbumKeys
                        } else {
                            null
                        }
                    )
                }

                if (cloudAccountsToSync.isNotEmpty()) {
                    var cloudAdded = 0
                    var cloudUpdated = 0
                    var cloudRemoved = 0
                    val cloudAffectedAlbumKeys = HashSet<String>()
                    val cloudWarmedAlbumKeys = HashSet<String>()
                    val localBaseCount = result.songs.size
                    val lastProgressiveRefreshMs = AtomicLong(0L)

                    for (account in cloudAccountsToSync) {
                        currentCoroutineContext().ensureActive()
                        if (scanGeneration.get() != myGeneration) return@launch

                        webDavSyncJobs.remove(account.id)?.cancel()
                        repository.updateLibraryScanProgress(localBaseCount, localBaseCount, account.alias)

                        _webDavSyncingAccountIds.update { it + account.id }
                        val cloudResult = try {
                            repository.syncWebDavAccount(
                                accountId = account.id,
                                minDurationMs = config.minDurationMs,
                                onProgress = { scanned, total, _ ->
                                    if (scanGeneration.get() == myGeneration) {
                                        val combinedScanned = localBaseCount + scanned
                                        val combinedTotal = localBaseCount + total
                                        repository.updateLibraryScanProgress(
                                            combinedScanned,
                                            combinedTotal,
                                            account.alias,
                                        )
                                    }
                                },
                                onBatchCommitted = {
                                    val nowMs = SystemClock.elapsedRealtime()
                                    val prevMs = lastProgressiveRefreshMs.get()
                                    if (scanGeneration.get() == myGeneration &&
                                        nowMs - prevMs >= 450L &&
                                        lastProgressiveRefreshMs.compareAndSet(prevMs, nowMs)
                                    ) {
                                        refreshLibraryFromDbCache(useDbAlbums = false, preloadArtwork = false)
                                    }
                                },
                            )
                        } finally {
                            _webDavSyncingAccountIds.update { it - account.id }
                        }

                        cloudAdded += cloudResult.addedCount
                        cloudUpdated += cloudResult.updatedCount
                        cloudRemoved += cloudResult.removedCount
                        cloudAffectedAlbumKeys.addAll(cloudResult.affectedAlbumKeys)
                        cloudWarmedAlbumKeys.addAll(cloudResult.warmedAlbumKeys)
                    }

                    if (scanGeneration.get() != myGeneration) return@launch

                    if (cloudAdded > 0 || cloudUpdated > 0 || cloudRemoved > 0) {
                        val keysToInvalidate = cloudAffectedAlbumKeys - cloudWarmedAlbumKeys
                        if (!shouldInvalidateAllArt && keysToInvalidate.isNotEmpty()) {
                            withContext(Dispatchers.IO) {
                                artManager.invalidateAlbumArts(keysToInvalidate)
                            }
                        }
                        refreshLibraryFromDbCache()
                    }

                    repository.completeLibraryScanState(
                        added = result.addedCount + cloudAdded,
                        updated = result.updatedCount + cloudUpdated,
                        removed = result.removedCount + cloudRemoved,
                        durationMs = result.durationMs,
                    )
                }

                PDLog.i(
                    PDLog.SCANNER,
                    "SCAN_DONE",
                    "ms=${result.durationMs} total=${result.songs.size} albums=${result.albums.size} " +
                        "added=${result.addedCount} updated=${result.updatedCount} removed=${result.removedCount} " +
                        "unchanged=${result.unchangedCount} affectedAlbums=${result.affectedAlbumKeys.size}"
                )
            } catch (ce: CancellationException) {
                if (scanGeneration.get() == myGeneration) {
                    repository.resetLibraryScanState()
                }
                throw ce
            } catch (t: Throwable) {
                PDLog.e(PDLog.SCANNER, "SCAN_ERR", "err=${t.message}", t)
            } finally {
                // Only the latest scan generation may finalize shared UI state
                if (scanGeneration.get() == myGeneration) {
                    isScanning.value = false
                    lastScanCompletedElapsedMs = SystemClock.elapsedRealtime()
                }
            }
        }
    }

    private suspend fun publishLibrarySnapshot(
        songs: List<Song>,
        albums: List<Album>,
        artists: List<Artist>,
        folders: List<Folder>,
        genres: List<Genre>,
        yearGroups: List<YearGroup>,
        targetPreloadAlbumKeys: Set<String>? = null,
        runArtworkPreload: Boolean = true,
    ) {
        val byId = withContext(AppDispatchers.backgroundWorker) {
            PerfTrace.section("PD:VM:IndexAlbumArtSources") {
                AlbumArtManager.getInstance(getApplication()).indexLibrarySources(songs, albums)
                songs.associateBy { it.id }
            }
        }
        PerfTrace.section("PD:VM:PublishSnapshot") {
            _songsByIdMap.value = byId
            _allSongs.value = songs
            _albums.value = albums
            _artists.value = artists
            _folders.value = folders
            _genres.value = genres
            _yearGroups.value = yearGroups
            refreshPlaylists()
            if (runArtworkPreload) {
                preloadAlbumArtIntoRam(songs, albums, targetPreloadAlbumKeys)
            }

            restorePlaybackStateIfPossible(songsById = byId)
        }
    }

    /**
     * Preloads album-deduplicated `CARD` (for top albums) and `THUMBNAIL` (for top songs) artwork
     * into [AlbumArtManager]'s L1 RAM + L2 WebP caches. When [targetAlbumKeys] is non-null
     * (incremental delta sync), only newly added or modified items are preloaded.
     */
    private fun preloadAlbumArtIntoRam(
        songs: List<Song>,
        albums: List<Album>,
        targetAlbumKeys: Set<String>? = null
    ) {
        preloadArtJob?.cancel()
        if (targetAlbumKeys != null && targetAlbumKeys.isEmpty()) return
        if (songs.isEmpty() && albums.isEmpty()) return

        preloadArtJob = viewModelScope.launch(preloadArtDispatcher) {
            val cardTargets = LinkedHashMap<String, AlbumArtRequest>(PRELOAD_MAX_ALBUM_THUMBS)
            val thumbTargets = LinkedHashMap<String, AlbumArtRequest>(PRELOAD_MAX_SONG_THUMBS)
            if (targetAlbumKeys != null) {
                for (album in albums) {
                    val req = album.toAlbumArtRequest()
                    if (req.albumKey in targetAlbumKeys) {
                        cardTargets.putIfAbsent(req.albumKey, req)
                        if (cardTargets.size >= PRELOAD_MAX_ALBUM_THUMBS) break
                    }
                }
                for (song in songs) {
                    val req = song.toAlbumArtRequest()
                    if (req.albumKey in targetAlbumKeys && req.albumKey !in cardTargets) {
                        thumbTargets.putIfAbsent(req.albumKey, req)
                        if (thumbTargets.size >= PRELOAD_MAX_SONG_THUMBS) break
                    }
                }
            } else {
                for (album in albums.take(PRELOAD_MAX_ALBUM_THUMBS)) {
                    val req = album.toAlbumArtRequest()
                    cardTargets.putIfAbsent(req.albumKey, req)
                }
                for (song in songs.take(PRELOAD_MAX_SONG_THUMBS)) {
                    val req = song.toAlbumArtRequest()
                    if (req.albumKey !in cardTargets) {
                        thumbTargets.putIfAbsent(req.albumKey, req)
                    }
                }
            }
            if (cardTargets.isEmpty() && thumbTargets.isEmpty()) return@launch

            val artManager = AlbumArtManager.getInstance(getApplication())
            val runtime = Runtime.getRuntime()

            fun hasMemoryHeadroom(): Boolean {
                val used = runtime.totalMemory() - runtime.freeMemory()
                return used.toFloat() / runtime.maxMemory().toFloat() < PRELOAD_MEMORY_HEADROOM_RATIO
            }

            fun shouldPreload(req: AlbumArtRequest, bucket: ArtResolutionBucket): Boolean {
                val isCloud = isWebDavUri(req.songContentUri) || isWebDavPath(req.songPath)
                return !isCloud || artManager.hasDiskCachedArt(req.albumKey, bucket)
            }

            // Loading CARD also opportunistically derives THUMBNAIL in RAM with zero extra I/O
            for (req in cardTargets.values) {
                if (!isActive || !hasMemoryHeadroom()) break
                if (!shouldPreload(req, ArtResolutionBucket.CARD)) continue
                runCatching { artManager.loadEntry(req, ArtResolutionBucket.CARD) }
            }
            for (req in thumbTargets.values) {
                if (!isActive || !hasMemoryHeadroom()) break
                if (!shouldPreload(req, ArtResolutionBucket.THUMBNAIL)) continue
                runCatching { artManager.loadEntry(req, ArtResolutionBucket.THUMBNAIL) }
            }
        }
    }

    // ═══ Playback History & Statistics ═══
    fun recordSongPlayed(songId: Long) {
        val now = SystemClock.elapsedRealtime()
        if ((songId == lastRecordedPlaySongId) &&
            ((now - lastRecordedPlayElapsedMs) < RECORD_PLAY_DEDUPE_WINDOW_MS)
        ) {
            return
        }
        recordPlayJob?.cancel()
        recordPlayJob = viewModelScope.launch(Dispatchers.IO + coroutineExceptionHandler) {
            delay(RECORD_PLAY_DEBOUNCE_MS.milliseconds)
            ensureActive()
            lastRecordedPlaySongId = songId
            lastRecordedPlayElapsedMs = SystemClock.elapsedRealtime()
            repository.recordPlay(songId)
            val isNewHistorySong = synchronized(knownHistorySongIdsLock) {
                val cached = knownHistorySongIds
                if (cached != null) cached.add(songId) else null
            } ?: run {
                val loadedIds = repository.getPlaylistSongIds(MusicDbHelper.HISTORY_PLAYLIST_ID).toMutableSet()
                loadedIds.add(songId)
                synchronized(knownHistorySongIdsLock) {
                    knownHistorySongIds = loadedIds
                }
                true
            }
            val currentPlaylists = _playlists.value
            if (currentPlaylists.isEmpty()) {
                val updatedPlaylists = repository.getAllPlaylists()
                if (updatedPlaylists != currentPlaylists) {
                    _playlists.value = updatedPlaylists
                }
            } else if (isNewHistorySong) {
                val nextHistoryCount = repository.getHistorySongCount()
                val updatedPlaylists = currentPlaylists.map { pl ->
                    if (pl.id == MusicDbHelper.HISTORY_PLAYLIST_ID && pl.songCount != nextHistoryCount) {
                        pl.copy(songCount = nextHistoryCount)
                    } else {
                        pl
                    }
                }
                if (updatedPlaylists != currentPlaylists) {
                    _playlists.value = updatedPlaylists
                }
            }
            historyVersion.update { it + 1 }
        }
    }

    // ═══ Queue Persistence & State Restoration ═══
    private fun assignInstanceId(song: Song): Song = song.copy(instanceId = nextInstanceId.getAndIncrement())

    private fun assignInstanceIds(songs: List<Song>): List<Song> =
        songs.map { it.copy(instanceId = nextInstanceId.getAndIncrement()) }

    private fun alignInstanceIdsWithQueue(targetSongs: List<Song>, referenceQueue: List<Song>): List<Song> {
        val buckets = HashMap<Long, ArrayDeque<Long>>(referenceQueue.size)
        for (s in referenceQueue) {
            if (s.instanceId > 0L) {
                buckets.getOrPut(s.id) { ArrayDeque() }.addLast(s.instanceId)
            }
        }
        return targetSongs.map { song ->
            val matchedInstId = buckets[song.id]?.removeFirstOrNull()
            if (matchedInstId != null) {
                song.copy(instanceId = matchedInstId)
            } else {
                assignInstanceId(song)
            }
        }
    }

    private fun saveQueueToPrefs() {
        val queueSnapshot = currentQueue.value
        val origSnapshot = originalQueue.value
        hasPendingQueueSave = true
        saveQueueJob?.cancel()
        saveQueueJob = viewModelScope.launch(AppDispatchers.ioWorker + coroutineExceptionHandler) {
            delay(QUEUE_SAVE_DEBOUNCE_MS.milliseconds)
            persistQueueSnapshots(queueSnapshot, origSnapshot)
            hasPendingQueueSave = false
        }
    }

    private suspend fun persistQueueSnapshots(queueSnapshot: List<Song>, origSnapshot: List<Song>) {
        val currentIds = LongArray(queueSnapshot.size) { queueSnapshot[it].id }
        val originalIds = LongArray(origSnapshot.size) { origSnapshot[it].id }
        repository.savePlaybackQueues(currentIds, originalIds)
        if (prefs.contains(PREF_SAVED_QUEUE_IDS) || prefs.contains(PREF_SAVED_ORIGINAL_QUEUE_IDS)) {
            prefs.edit {
                remove(PREF_SAVED_QUEUE_IDS)
                remove(PREF_SAVED_ORIGINAL_QUEUE_IDS)
            }
        }
    }

    private fun flushPendingQueueSaveSync() {
        if (!hasPendingQueueSave) return
        saveQueueJob?.cancel()
        saveQueueJob = null
        hasPendingQueueSave = false
        val queueSnapshot = currentQueue.value
        val origSnapshot = originalQueue.value
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            runCatching { persistQueueSnapshots(queueSnapshot, origSnapshot) }
        }
    }

    private fun restorePlaybackStateIfPossible(
        songsById: Map<Long, Song> = _songsByIdMap.value
    ) {
        if (pendingExternalSong != null) return
        val songs = _allSongs.value
        val controller = mediaController
        val existingQueueSnapshot = currentQueue.value
        val existingOrigSnapshot = originalQueue.value
        val activeMediaItem = controller?.currentMediaItem
        val hasActiveMediaItem = activeMediaItem != null

        // Live MediaController sessions (e.g. external content:// files) must restore immediately
        // even before SQLite/MediaStore library songs finish hydrating.
        if (!shouldRestorePlaybackState(songs.isEmpty(), hasActiveMediaItem)) return

        // Snapshot MediaController MediaItems on Main before offloading heavy list/MediaItem building
        val liveSnapshots: List<MediaItemSnapshot> = PerfTrace.section("PD:VM:RestoreQueueMainSnapshot") {
            if (hasActiveMediaItem && controller.mediaItemCount > 0) {
                List(controller.mediaItemCount) { idx ->
                    snapshotMediaItem(controller.getMediaItemAt(idx))
                }
            } else {
                emptyList()
            }
        }
        val activeItemSnapshot = activeMediaItem?.let(::snapshotMediaItem)
        val activeMediaIdStr = activeItemSnapshot?.mediaId
        val activeMediaIdx = if (hasActiveMediaItem) controller.currentMediaItemIndex else 0
        val activeDurationMs = if (hasActiveMediaItem) {
            controller.duration.takeIf { it > 0L } ?: 0L
        } else {
            0L
        }
        val savedQueueIdsStr = prefs.getString(PREF_SAVED_QUEUE_IDS, null)
        val savedOrigIdsStr = prefs.getString(PREF_SAVED_ORIGINAL_QUEUE_IDS, null)
        val savedSongId = prefs.getLong(PREF_LAST_SONG_ID, -1L)
        val savedPos = prefs.getLong(PREF_LAST_POSITION_MS, 0L)
        val shuffleEnabledSnapshot = isShuffle.value
        val serviceShuffleSnapshot = PlaybackService.isPhysicalShuffleEnabled.value

        restoreQueueJob?.cancel()
        restoreQueueJob = viewModelScope.launch(coroutineExceptionHandler) {
            val (dbQueueIds, dbOrigIds) = if (existingQueueSnapshot.isEmpty() || existingOrigSnapshot.isEmpty()) {
                repository.loadPlaybackQueues()
            } else {
                emptyList<Long>() to emptyList()
            }
            val computed = withContext(Dispatchers.Default) {
                val songMap = songsById.ifEmpty { songs.associateBy { it.id } }

                var resolvedQueue = existingQueueSnapshot
                if (resolvedQueue.isEmpty() && songs.isNotEmpty()) {
                    resolvedQueue = when {
                        dbQueueIds.isNotEmpty() -> {
                            val restored = dbQueueIds.mapNotNull { songMap[it] }
                            assignInstanceIds(restored.ifEmpty { songs })
                        }
                        savedQueueIdsStr != null -> {
                            val ids = savedQueueIdsStr.split(",").mapNotNull { it.trim().toLongOrNull() }
                            val restored = ids.mapNotNull { songMap[it] }
                            assignInstanceIds(restored.ifEmpty { songs })
                        }
                        else -> assignInstanceIds(songs)
                    }
                }

                var resolvedOrig = existingOrigSnapshot
                if (resolvedOrig.isEmpty() && resolvedQueue.isNotEmpty()) {
                    val origIdsSource = when {
                        dbOrigIds.isNotEmpty() -> dbOrigIds
                        savedOrigIdsStr != null -> savedOrigIdsStr.split(",").mapNotNull { it.trim().toLongOrNull() }
                        else -> emptyList()
                    }
                    if (origIdsSource.isNotEmpty()) {
                        val restoredOrig = origIdsSource.mapNotNull { songMap[it] }
                        if (restoredOrig.isNotEmpty()) {
                            resolvedOrig = alignInstanceIdsWithQueue(restoredOrig, resolvedQueue)
                        }
                    }
                    if (resolvedOrig.isEmpty()) {
                        resolvedOrig = resolvedQueue
                    }
                }

                if (hasActiveMediaItem) {
                    val liveResolution = resolveLiveSessionQueues(
                        liveSnapshots = liveSnapshots,
                        activeSnapshot = activeItemSnapshot,
                        activeMediaIdx = activeMediaIdx,
                        activeDurationMs = activeDurationMs,
                        songMap = songMap,
                        fallbackSongs = songs,
                        existingOrigQueue = resolvedOrig,
                        isServiceShuffled = serviceShuffleSnapshot,
                        allocateInstanceId = { parsedInstId ->
                            parsedInstId?.also { existing ->
                                nextInstanceId.updateAndGet { cur -> maxOf(cur, existing + 1L) }
                            } ?: nextInstanceId.getAndIncrement()
                        }
                    )
                    val finalQueue = liveResolution.queue.ifEmpty { resolvedQueue }
                    val finalOrig = liveResolution.originalQueue.ifEmpty { finalQueue }
                    val activeSong = liveResolution.activeSong ?: resolveSongFromMediaId(
                        mediaId = activeMediaIdStr,
                        index = activeMediaIdx,
                        queue = finalQueue,
                        fallbackSongs = songs,
                        requireIndexSongIdMatch = true
                    )
                    val origMediaItems = if (serviceShuffleSnapshot && finalOrig.isNotEmpty()) {
                        finalOrig.map { it.toMediaItem() }
                    } else {
                        emptyList()
                    }
                    RestoredPlaybackSnapshot(
                        modeLiveSession = true,
                        queue = finalQueue,
                        originalQueue = finalOrig,
                        activeSong = activeSong,
                        startIndex = activeMediaIdx,
                        safePos = 0L,
                        queueMediaItems = emptyList(),
                        origMediaItems = origMediaItems
                    )
                } else {
                    if (savedSongId == -1L) {
                        RestoredPlaybackSnapshot(
                            modeLiveSession = false,
                            queue = resolvedQueue,
                            originalQueue = resolvedOrig,
                            activeSong = null,
                            startIndex = 0,
                            safePos = 0L,
                            queueMediaItems = emptyList(),
                            origMediaItems = emptyList()
                        )
                    } else {
                        val initialSong = resolvedQueue.find { it.id == savedSongId }
                            ?: songMap[savedSongId]
                        if (initialSong == null) {
                            RestoredPlaybackSnapshot(
                                modeLiveSession = false,
                                queue = resolvedQueue,
                                originalQueue = resolvedOrig,
                                activeSong = null,
                                startIndex = 0,
                                safePos = 0L,
                                queueMediaItems = emptyList(),
                                origMediaItems = emptyList()
                            )
                        } else {
                            val startIndex = resolvedQueue.indexOfFirst { it.id == initialSong.id }.coerceAtLeast(0)
                            val safePos = if (savedPos in 0..initialSong.duration) savedPos else 0L
                            val queueMediaItems = if (controller != null) {
                                resolvedQueue.map { it.toMediaItem() }
                            } else {
                                emptyList()
                            }
                            val origMediaItems = if (controller != null && shuffleEnabledSnapshot && resolvedOrig.isNotEmpty()) {
                                resolvedOrig.map { it.toMediaItem() }
                            } else {
                                emptyList()
                            }
                            RestoredPlaybackSnapshot(
                                modeLiveSession = false,
                                queue = resolvedQueue,
                                originalQueue = resolvedOrig,
                                activeSong = initialSong,
                                startIndex = startIndex,
                                safePos = safePos,
                                queueMediaItems = queueMediaItems,
                                origMediaItems = origMediaItems
                            )
                        }
                    }
                }
            }

            ensureActive()
            if (pendingExternalSong != null) return@launch

            if (computed.modeLiveSession) {
                val c = mediaController ?: return@launch
                if (c.currentMediaItem == null) return@launch
                currentQueue.value = computed.queue
                originalQueue.value = computed.originalQueue
                if (PlaybackService.isPhysicalShuffleEnabled.value && computed.origMediaItems.isNotEmpty()) {
                    PlaybackService.setPhysicalShuffleState(true, computed.origMediaItems)
                }
                val activeSong = computed.activeSong
                if (activeSong != null) {
                    currentSong.value = activeSong
                    val liveSongId = activeMediaIdStr?.substringBefore('#')?.toLongOrNull() ?: activeSong.id
                    val resolvedIdx = if (activeMediaIdx in computed.queue.indices &&
                        computed.queue[activeMediaIdx].id == liveSongId
                    ) {
                        activeMediaIdx
                    } else {
                        computed.queue.indexOfFirst {
                            if (activeSong.instanceId > 0L && it.instanceId > 0L) {
                                it.instanceId == activeSong.instanceId
                            } else {
                                it.id == activeSong.id
                            }
                        }.coerceAtLeast(0)
                    }
                    currentQueueIndex.value = resolvedIdx
                }
                isPlaying.value = c.isPlaying
                val pos = c.currentPosition.coerceAtLeast(0L)
                val dur = c.duration.coerceAtLeast(1L)
                currentPosition.value = pos
                currentDuration.value = dur
                playbackProgress.value = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                repeatMode.value = c.repeatMode
                isShuffle.value = PlaybackService.isPhysicalShuffleEnabled.value
                if (c.isPlaying) {
                    startProgressTracker()
                }
            } else {
                if (currentQueue.value.isEmpty() && computed.queue.isNotEmpty()) {
                    currentQueue.value = computed.queue
                }
                if (originalQueue.value.isEmpty() && computed.originalQueue.isNotEmpty()) {
                    originalQueue.value = computed.originalQueue
                }
                val initialSong = computed.activeSong
                if (initialSong == null) {
                    // Clear stale notification open requests when controller is idle with no song to show
                    if (mediaController != null && currentSong.value == null && openNowPlayingRequest.value) {
                        openNowPlayingRequest.value = false
                    }
                    return@launch
                }
                if (currentSong.value == null) {
                    currentQueueIndex.value = computed.startIndex
                    currentSong.value = initialSong
                    currentPosition.value = computed.safePos
                    currentDuration.value = initialSong.duration
                    playbackProgress.value = if (initialSong.duration > 0) {
                        (computed.safePos.toFloat() / initialSong.duration).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    val c = mediaController
                    if (c != null && c.currentMediaItem == null && computed.queueMediaItems.isNotEmpty()) {
                        c.playWhenReady = false
                        if (isShuffle.value && computed.origMediaItems.isNotEmpty()) {
                            PlaybackService.setPhysicalShuffleState(true, computed.origMediaItems)
                        }
                        if (computed.queueMediaItems.size > LARGE_QUEUE_STAGED_MIN_SIZE) {
                            val targetRepeat = repeatMode.value
                            queuePrepareJob?.cancel()
                            queuePrepareJob = viewModelScope.launch(coroutineExceptionHandler) {
                                applyMediaItemsStaged(
                                    controller = c,
                                    mediaItems = computed.queueMediaItems,
                                    startIndex = computed.startIndex,
                                    startPosMs = computed.safePos,
                                    targetRepeatMode = targetRepeat,
                                    autoPlay = false
                                )
                            }
                        } else {
                            c.setMediaItems(computed.queueMediaItems, computed.startIndex, computed.safePos)
                            c.repeatMode = repeatMode.value
                            c.shuffleModeEnabled = false
                            c.prepare()
                        }
                        isPlaying.value = c.isPlaying
                    }
                }
            }
        }
    }

    private data class RestoredPlaybackSnapshot(
        val modeLiveSession: Boolean,
        val queue: List<Song>,
        val originalQueue: List<Song>,
        val activeSong: Song?,
        val startIndex: Int,
        val safePos: Long,
        val queueMediaItems: List<MediaItem>,
        val origMediaItems: List<MediaItem>
    )

    private suspend fun applyMediaItemsStaged(
        controller: MediaController,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPosMs: Long,
        targetRepeatMode: Int,
        autoPlay: Boolean
    ) {
        if (mediaItems.isEmpty()) {
            controller.stop()
            controller.clearMediaItems()
            controllerQueueDesynced = false
            return
        }
        val safeStart = startIndex.coerceIn(0, mediaItems.lastIndex)
        if (mediaItems.size <= LARGE_QUEUE_STAGED_MIN_SIZE) {
            controller.setMediaItems(mediaItems, safeStart, startPosMs)
            controller.repeatMode = targetRepeatMode
            controller.shuffleModeEnabled = false
            controller.prepare()
            if (autoPlay) {
                controller.play()
                isPlaying.value = true
                startProgressTracker()
            }
            controllerQueueDesynced = false
            return
        }

        // Apply a small window around the active track first so ExoPlayer begins playback in ~1-2ms
        // and stream remaining items across frames without blocking Main Thread on large IPC bursts.
        val winStart = (safeStart - LARGE_QUEUE_IPC_WINDOW_BEFORE).coerceAtLeast(0)
        val winEnd = (safeStart + LARGE_QUEUE_IPC_WINDOW_AFTER).coerceAtMost(mediaItems.size)
        val localStart = safeStart - winStart
        controllerQueueDesynced = true
        controller.setMediaItems(mediaItems.subList(winStart, winEnd), localStart, startPosMs)
        controller.repeatMode = targetRepeatMode
        controller.shuffleModeEnabled = false
        controller.prepare()
        if (autoPlay) {
            controller.play()
            isPlaying.value = true
            startProgressTracker()
        }

        // Let initial tap feedback and audio startup settle before streaming remaining timeline chunks.
        var hasSettledInitial = false
        var tailIdx = winEnd
        while (tailIdx < mediaItems.size) {
            delay((if (hasSettledInitial) LARGE_QUEUE_IPC_CHUNK_PACING_MS else LARGE_QUEUE_IPC_INITIAL_SETTLE_MS).milliseconds)
            hasSettledInitial = true
            currentCoroutineContext().ensureActive()
            val nextEnd = (tailIdx + LARGE_QUEUE_IPC_CHUNK_SIZE).coerceAtMost(mediaItems.size)
            controller.addMediaItems(mediaItems.subList(tailIdx, nextEnd))
            tailIdx = nextEnd
        }
        var headInserted = 0
        while (headInserted < winStart) {
            delay((if (hasSettledInitial) LARGE_QUEUE_IPC_CHUNK_PACING_MS else LARGE_QUEUE_IPC_INITIAL_SETTLE_MS).milliseconds)
            hasSettledInitial = true
            currentCoroutineContext().ensureActive()
            val nextEnd = (headInserted + LARGE_QUEUE_IPC_CHUNK_SIZE).coerceAtMost(winStart)
            controller.addMediaItems(headInserted, mediaItems.subList(headInserted, nextEnd))
            headInserted = nextEnd
        }
        controllerQueueDesynced = false
    }

    private fun resyncControllerQueue() {
        val queueSnapshot = currentQueue.value
        val origSnapshot = originalQueue.value
        val targetIndex = currentQueueIndex.value.coerceIn(0, (queueSnapshot.size - 1).coerceAtLeast(0))
        val targetRepeatMode = repeatMode.value
        val shuffleEnabled = isShuffle.value
        queuePrepareJob?.cancel()
        queuePrepareJob = viewModelScope.launch(coroutineExceptionHandler) {
            val (mediaItems, origMediaItems) = withContext(Dispatchers.Default) {
                val active = queueSnapshot.map { it.toMediaItem() }
                val orig = if (shuffleEnabled) origSnapshot.map { it.toMediaItem() } else emptyList()
                active to orig
            }
            ensureActive()
            val c = mediaController ?: return@launch
            val wasPlaying = c.isPlaying || isPlaying.value
            val preservePos = if (c.currentMediaItem != null) resolveAccuratePositionMs(c) else currentPosition.value.coerceAtLeast(0L)
            if (mediaItems.isEmpty()) {
                c.stop()
                c.clearMediaItems()
                controllerQueueDesynced = false
            } else {
                if (shuffleEnabled) {
                    PlaybackService.setPhysicalShuffleState(true, origMediaItems)
                }
                applyMediaItemsStaged(
                    controller = c,
                    mediaItems = mediaItems,
                    startIndex = targetIndex,
                    startPosMs = preservePos,
                    targetRepeatMode = targetRepeatMode,
                    autoPlay = wasPlaying
                )
            }
        }
    }

    private fun resolveSongFromMediaId(
        mediaId: String?,
        index: Int,
        queue: List<Song>,
        fallbackSongs: List<Song>,
        requireIndexSongIdMatch: Boolean = true
    ): Song? {
        val parts = mediaId?.split("#")
        val songId = parts?.getOrNull(0)?.toLongOrNull()
        val instanceId = parts?.getOrNull(1)?.toLongOrNull()
        val atIndex = if (index in queue.indices) {
            queue[index].let { candidate ->
                if (requireIndexSongIdMatch) candidate.takeIf { it.id == songId } else candidate
            }
        } else {
            null
        }
        return atIndex
            ?: (if (instanceId != null) queue.find { it.instanceId == instanceId } else null)
            ?: queue.find { it.id == songId }
            ?: fallbackSongs.find { it.id == songId }
    }

    // ═══ Playback & Queue Controls ═══
    fun playSong(song: Song, queue: List<Song> = _allSongs.value, sourceName: String = DEFAULT_QUEUE_SOURCE) {
        val controller = mediaController ?: return
        PerfTrace.section("PD:VM:PlaySong") {
            restoreQueueJob?.cancel()
            restoreQueueJob = null
            consecutivePlaybackErrors = 0
            val hadPendingQueuePrep = queuePrepareJob?.isActive == true || controllerQueueDesynced
            queuePrepareJob?.cancel()
            queuePrepareJob = null
            controllerQueueDesynced = false
            recordSongPlayed(song.id)
            isLiked.value = favoriteSongIds.value.contains(song.id)

            val sourceList = queue.ifEmpty { listOf(song) }
            val existingQueue = currentQueue.value
            val sourceFingerprint = computeQueueContentFingerprint(sourceList)
            val matchesLastSourceRef = (lastQueueSourceListRef?.get() === sourceList) ||
                ((lastQueueContentFingerprint != 0L) && (lastQueueContentFingerprint == sourceFingerprint))
            val isSameQueue = !hadPendingQueuePrep &&
                existingQueue.isNotEmpty() &&
                queueSource.value == sourceName &&
                controller.mediaItemCount == existingQueue.size &&
                sourceList.size == existingQueue.size &&
                (
                    matchesLastSourceRef ||
                        (sourceList === existingQueue) ||
                        (!isShuffle.value && (sourceList === _allSongs.value) && (sourceName == DEFAULT_QUEUE_SOURCE)) ||
                        ((sourceList.size <= 64) &&
                            sourceList.indices.all { sourceList[it].id == existingQueue[it].id })
                    )

            if (isSameQueue) {
                prefs.edit { putLong(PREF_LAST_SONG_ID, song.id) }
                val targetIndex = if (isShuffle.value && (sourceList !== existingQueue)) {
                    existingQueue.indexOfFirst {
                        if (song.instanceId > 0L && it.instanceId > 0L) it.instanceId == song.instanceId else it.id == song.id
                    }.coerceAtLeast(0)
                } else {
                    sourceList.indexOfFirst {
                        if (song.instanceId > 0L && it.instanceId > 0L) it.instanceId == song.instanceId else it === song
                    }.takeIf { it >= 0 } ?: existingQueue.indexOfFirst {
                        if (song.instanceId > 0L && it.instanceId > 0L) it.instanceId == song.instanceId else it.id == song.id
                    }.coerceAtLeast(0)
                }
                val targetSong = existingQueue[targetIndex]
                currentQueueIndex.value = targetIndex
                currentSong.value = targetSong
                beginOptimisticTrackReset(targetSong)

                if (controller.playbackState == Player.STATE_IDLE) {
                    controller.prepare()
                }
                controller.seekToDefaultPosition(targetIndex)
                if (!controller.isPlaying) {
                    controller.play()
                }
                isPlaying.value = true
                startProgressTracker()
                return@section
            }

            lastQueueSourceListRef = java.lang.ref.WeakReference(sourceList)
            lastQueueContentFingerprint = sourceFingerprint
            queueSource.value = sourceName
            prefs.edit {
                putLong(PREF_LAST_SONG_ID, song.id)
                putString(PREF_QUEUE_SOURCE, sourceName)
            }

            val shuffleActive = isShuffle.value && sourceList.size > 1
            if (sourceList.size > LARGE_QUEUE_ASYNC_THRESHOLD) {
                val roughIndex = sourceList.indexOfFirst {
                    if (song.instanceId > 0L && it.instanceId > 0L) it.instanceId == song.instanceId else it === song
                }.takeIf { it >= 0 } ?: sourceList.indexOfFirst { it.id == song.id }
                val rawOptimistic = if (roughIndex in sourceList.indices) sourceList[roughIndex] else song
                val optimisticSong = assignInstanceId(rawOptimistic)
                currentSong.value = optimisticSong
                beginOptimisticTrackReset(optimisticSong)
                isPlaying.value = true

                val targetRepeatMode = repeatMode.value
                val snapshotSource = if (sourceList is MutableList<*>) sourceList.toList() else sourceList
                queuePrepareJob = viewModelScope.launch {
                    val prepared = withContext(Dispatchers.Default) {
                        PerfTrace.section("PD:VM:PrepareLargeQueue") {
                            val songsToPlay = snapshotSource.mapIndexed { idx, item ->
                                if ((idx == roughIndex) && (item.id == optimisticSong.id)) {
                                    optimisticSong
                                } else {
                                    assignInstanceId(item)
                                }
                            }
                            val targetSong = if (roughIndex in songsToPlay.indices) {
                                songsToPlay[roughIndex]
                            } else {
                                songsToPlay.find { it.id == song.id } ?: optimisticSong
                            }
                            val activeQueue = if (shuffleActive) {
                                listOf(targetSong) + songsToPlay.filter { it.instanceId != targetSong.instanceId }.shuffled()
                            } else {
                                songsToPlay
                            }
                            val startIndex = activeQueue.indexOfFirst { it.instanceId == targetSong.instanceId }.coerceAtLeast(0)
                            val activeItems = activeQueue.map { it.toMediaItem() }
                            val origItems = if (shuffleActive) songsToPlay.map { it.toMediaItem() } else emptyList()
                            Triple(songsToPlay, activeQueue, startIndex) to Triple(targetSong, activeItems, origItems)
                        }
                    }
                    ensureActive()
                    val (queues, mediaTriple) = prepared
                    val (songsToPlay, activeQueue, startIndex) = queues
                    val (targetSong, mediaItems, origMediaItems) = mediaTriple

                    originalQueue.value = songsToPlay
                    currentQueue.value = activeQueue
                    currentQueueIndex.value = startIndex
                    if (currentSong.value?.instanceId != targetSong.instanceId) {
                        currentSong.value = targetSong
                    }
                    saveQueueToPrefs()

                    val c = mediaController ?: return@launch
                    if (shuffleActive) {
                        PlaybackService.setPhysicalShuffleState(true, origMediaItems)
                    }
                    applyMediaItemsStaged(
                        controller = c,
                        mediaItems = mediaItems,
                        startIndex = startIndex,
                        startPosMs = 0L,
                        targetRepeatMode = targetRepeatMode,
                        autoPlay = true
                    )
                }
                return@section
            }

            val songsToPlay = assignInstanceIds(sourceList)
            originalQueue.value = songsToPlay

            val originalIndex = sourceList.indexOfFirst {
                if (song.instanceId > 0L && it.instanceId > 0L) it.instanceId == song.instanceId else it === song
            }.takeIf { it >= 0 } ?: sourceList.indexOfFirst { it.id == song.id }
            val targetSong = if (originalIndex in songsToPlay.indices) {
                songsToPlay[originalIndex]
            } else {
                songsToPlay.find { it.id == song.id } ?: song
            }

            val activeQueue = if (shuffleActive) {
                listOf(targetSong) + songsToPlay.filter { it.instanceId != targetSong.instanceId }.shuffled()
            } else {
                songsToPlay
            }
            currentQueue.value = activeQueue
            saveQueueToPrefs()

            val startIndex = activeQueue.indexOfFirst { it.instanceId == targetSong.instanceId }.coerceAtLeast(0)
            currentQueueIndex.value = startIndex
            currentSong.value = targetSong
            beginOptimisticTrackReset(targetSong)
            isPlaying.value = true

            if (shuffleActive) {
                PlaybackService.setPhysicalShuffleState(true, songsToPlay.map { it.toMediaItem() })
            }
            val mediaItems = activeQueue.map { it.toMediaItem() }
            controller.setMediaItems(mediaItems, startIndex, 0L)
            controller.repeatMode = repeatMode.value
            controller.shuffleModeEnabled = false
            controller.prepare()
            controller.play()
            startProgressTracker()
        }
    }

    fun playSongFromQueue(song: Song) {
        playSongFromQueue(-1, song)
    }

    fun playSongFromQueue(index: Int, song: Song) {
        val controller = mediaController ?: return
        restoreQueueJob?.cancel()
        restoreQueueJob = null
        consecutivePlaybackErrors = 0
        val needsResync = queuePrepareJob?.isActive == true || controllerQueueDesynced
        queuePrepareJob?.cancel()
        queuePrepareJob = null
        val queue = currentQueue.value
        val targetIndex = if (index in queue.indices) {
            index
        } else {
            queue.indexOfFirst {
                if (song.instanceId > 0L && it.instanceId > 0L) it.instanceId == song.instanceId else it.id == song.id
            }.takeIf { it >= 0 } ?: queue.indexOfFirst { it.id == song.id }
        }
        if (targetIndex >= 0) {
            currentQueueIndex.value = targetIndex
            val selectedSong = queue.getOrNull(targetIndex) ?: song
            currentSong.value = selectedSong
            beginOptimisticTrackReset(selectedSong)
            prefs.edit { putLong(PREF_LAST_SONG_ID, selectedSong.id) }
            recordSongPlayed(selectedSong.id)

            if (needsResync) {
                isPlaying.value = true
                controllerQueueDesynced = true
                resyncControllerQueue()
                return
            }

            if (targetIndex in 0 until controller.mediaItemCount) {
                if (controller.playbackState == Player.STATE_IDLE) {
                    controller.prepare()
                }
                controller.seekToDefaultPosition(targetIndex)
                if (!controller.isPlaying) {
                    controller.play()
                }
                isPlaying.value = true
                startProgressTracker()
            }
        }
    }

    fun playAll(songs: List<Song>, startIndex: Int = 0, sourceName: String = DEFAULT_QUEUE_SOURCE) {
        if (songs.isEmpty()) return
        lastQueueSourceListRef = java.lang.ref.WeakReference(songs)
        lastQueueContentFingerprint = computeQueueContentFingerprint(songs)
        val controller = mediaController ?: return
        restoreQueueJob?.cancel()
        restoreQueueJob = null
        consecutivePlaybackErrors = 0
        queuePrepareJob?.cancel()
        queuePrepareJob = null
        controllerQueueDesynced = false
        val safeStartIndex = startIndex.coerceIn(0, songs.size - 1)
        val initialSong = songs[safeStartIndex]
        val shuffleActive = isShuffle.value && songs.size > 1

        queueSource.value = sourceName
        prefs.edit {
            putString(PREF_QUEUE_SOURCE, sourceName)
            putLong(PREF_LAST_SONG_ID, initialSong.id)
        }
        recordSongPlayed(initialSong.id)

        if (songs.size > LARGE_QUEUE_ASYNC_THRESHOLD) {
            currentSong.value = initialSong
            beginOptimisticTrackReset(initialSong)
            isPlaying.value = true

            val targetRepeatMode = repeatMode.value
            val snapshotSource = if (songs is MutableList<*>) songs.toList() else songs
            queuePrepareJob = viewModelScope.launch {
                val prepared = withContext(Dispatchers.Default) {
                    val songsToPlay = assignInstanceIds(snapshotSource)
                    val pinnedSong = songsToPlay[safeStartIndex]
                    val activeQueue = if (shuffleActive) {
                        listOf(pinnedSong) + songsToPlay.filter { it.instanceId != pinnedSong.instanceId }.shuffled()
                    } else {
                        songsToPlay
                    }
                    val actualStartIndex = if (shuffleActive) 0 else safeStartIndex
                    val activeItems = activeQueue.map { it.toMediaItem() }
                    val origItems = if (shuffleActive) songsToPlay.map { it.toMediaItem() } else emptyList()
                    Triple(songsToPlay, activeQueue, actualStartIndex) to Triple(pinnedSong, activeItems, origItems)
                }
                ensureActive()
                val (queues, mediaTriple) = prepared
                val (songsToPlay, activeQueue, actualStartIndex) = queues
                val (pinnedSong, mediaItems, origMediaItems) = mediaTriple

                originalQueue.value = songsToPlay
                currentQueue.value = activeQueue
                currentQueueIndex.value = actualStartIndex
                currentSong.value = pinnedSong
                saveQueueToPrefs()

                val c = mediaController ?: return@launch
                if (shuffleActive) {
                    PlaybackService.setPhysicalShuffleState(true, origMediaItems)
                }
                applyMediaItemsStaged(
                    controller = c,
                    mediaItems = mediaItems,
                    startIndex = actualStartIndex,
                    startPosMs = 0L,
                    targetRepeatMode = targetRepeatMode,
                    autoPlay = true
                )
            }
            return
        }

        val songsToPlay = assignInstanceIds(songs)
        originalQueue.value = songsToPlay
        val pinnedSong = songsToPlay[safeStartIndex]
        val activeQueue = if (shuffleActive) {
            listOf(pinnedSong) + songsToPlay.filter { it.instanceId != pinnedSong.instanceId }.shuffled()
        } else {
            songsToPlay
        }
        currentQueue.value = activeQueue
        saveQueueToPrefs()

        val actualStartIndex = if (shuffleActive) 0 else safeStartIndex
        currentQueueIndex.value = actualStartIndex
        currentSong.value = pinnedSong
        beginOptimisticTrackReset(pinnedSong)
        isPlaying.value = true

        if (shuffleActive) {
            PlaybackService.setPhysicalShuffleState(true, songsToPlay.map { it.toMediaItem() })
        }
        val mediaItems = activeQueue.map { it.toMediaItem() }
        controller.setMediaItems(mediaItems, actualStartIndex, 0L)
        controller.repeatMode = repeatMode.value
        controller.shuffleModeEnabled = false
        controller.prepare()
        controller.play()
        startProgressTracker()
    }

    fun shuffleAll(songs: List<Song>, sourceName: String = DEFAULT_QUEUE_SOURCE) {
        if (songs.isEmpty()) return
        lastQueueSourceListRef = java.lang.ref.WeakReference(songs)
        lastQueueContentFingerprint = computeQueueContentFingerprint(songs)
        val controller = mediaController ?: return
        restoreQueueJob?.cancel()
        restoreQueueJob = null
        consecutivePlaybackErrors = 0
        queuePrepareJob?.cancel()
        queuePrepareJob = null
        controllerQueueDesynced = false
        queueSource.value = sourceName
        isShuffle.value = true
        prefs.edit {
            putString(PREF_QUEUE_SOURCE, sourceName)
            putBoolean(PREF_IS_SHUFFLE, true)
        }

        if (songs.size > LARGE_QUEUE_ASYNC_THRESHOLD) {
            val firstIdx = kotlin.random.Random.nextInt(songs.size)
            val optimisticFirst = songs[firstIdx]
            currentSong.value = optimisticFirst
            beginOptimisticTrackReset(optimisticFirst)
            recordSongPlayed(optimisticFirst.id)
            prefs.edit { putLong(PREF_LAST_SONG_ID, optimisticFirst.id) }
            isPlaying.value = true

            val targetRepeatMode = repeatMode.value
            val snapshotSource = if (songs is MutableList<*>) songs.toList() else songs
            queuePrepareJob = viewModelScope.launch {
                val prepared = withContext(Dispatchers.Default) {
                    val origSongs = assignInstanceIds(snapshotSource)
                    val firstAssigned = origSongs[firstIdx]
                    val shuffledSongs = listOf(firstAssigned) + origSongs.filter { it.instanceId != firstAssigned.instanceId }.shuffled()
                    val activeItems = shuffledSongs.map { it.toMediaItem() }
                    val origItems = origSongs.map { it.toMediaItem() }
                    Triple(origSongs, shuffledSongs, firstAssigned) to (activeItems to origItems)
                }
                ensureActive()
                val (queues, itemsPair) = prepared
                val (origSongs, shuffledSongs, selectedSong) = queues
                val (mediaItems, origMediaItems) = itemsPair

                originalQueue.value = origSongs
                currentQueue.value = shuffledSongs
                currentQueueIndex.value = 0
                currentSong.value = selectedSong
                saveQueueToPrefs()

                val c = mediaController ?: return@launch
                PlaybackService.setPhysicalShuffleState(true, origMediaItems)
                applyMediaItemsStaged(
                    controller = c,
                    mediaItems = mediaItems,
                    startIndex = 0,
                    startPosMs = 0L,
                    targetRepeatMode = targetRepeatMode,
                    autoPlay = true
                )
            }
            return
        }

        // Preserve original queue order while building a physically shuffled active queue starting at index 0
        val origSongs = assignInstanceIds(songs)
        val shuffledSongs = origSongs.shuffled()
        originalQueue.value = origSongs
        currentQueue.value = shuffledSongs
        saveQueueToPrefs()

        val selectedSong = shuffledSongs.first()
        currentQueueIndex.value = 0
        currentSong.value = selectedSong
        beginOptimisticTrackReset(selectedSong)
        recordSongPlayed(selectedSong.id)
        prefs.edit { putLong(PREF_LAST_SONG_ID, selectedSong.id) }
        isPlaying.value = true

        val mediaItems = shuffledSongs.map { it.toMediaItem() }
        controller.setMediaItems(mediaItems, 0, 0L)
        controller.repeatMode = repeatMode.value
        controller.shuffleModeEnabled = false
        PlaybackService.setPhysicalShuffleState(true, origSongs.map { it.toMediaItem() })
        controller.prepare()
        controller.play()
        startProgressTracker()
    }

    fun reorderQueue(fromIndex: Int, toIndex: Int) {
        reorderQueueMoves(listOf(fromIndex to toIndex))
    }

    /**
     * Applies a batch of buffered drag swaps as coalesced moves so releasing a dragged queue row
     * commits exactly one state update, persistence schedule, and `MediaController` reorder.
     */
    fun reorderQueueMoves(moves: List<Pair<Int, Int>>) {
        val cancelledPendingPrep = queuePrepareJob?.isActive == true
        queuePrepareJob?.cancel()
        queuePrepareJob = null

        val coalesced = coalesceQueueMoves(moves)
        val list = currentQueue.value.toMutableList()
        var cur = currentQueueIndex.value
        var changed = false

        for ((fromIndex, toIndex) in coalesced) {
            if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) continue
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            cur = calculateReorderedCurrentIndex(fromIndex, toIndex, cur)
            changed = true
        }

        if (!changed) {
            if (cancelledPendingPrep) {
                controllerQueueDesynced = true
                resyncControllerQueue()
            }
            return
        }

        val updatedList = list.toList()
        currentQueue.value = updatedList
        if (!isShuffle.value) {
            originalQueue.value = updatedList
        }
        currentQueueIndex.value = cur

        saveQueueToPrefs()
        if (cancelledPendingPrep || controllerQueueDesynced) {
            controllerQueueDesynced = true
            resyncControllerQueue()
            return
        }
        mediaController?.let { c ->
            try {
                for ((fromIndex, toIndex) in coalesced) {
                    if (fromIndex in 0 until c.mediaItemCount && toIndex in 0 until c.mediaItemCount) {
                        c.moveMediaItem(fromIndex, toIndex)
                    }
                }
            } catch (e: Exception) {
                PDLog.e(PDLog.UI, "QUEUE_MOVE_ERR", "moves=$coalesced", e)
            }
        }
    }

    fun removeFromQueue(index: Int) {
        val cancelledPendingPrep = queuePrepareJob?.isActive == true
        queuePrepareJob?.cancel()
        queuePrepareJob = null
        val list = currentQueue.value.toMutableList()
        if (index !in list.indices) {
            if (cancelledPendingPrep) {
                controllerQueueDesynced = true
                resyncControllerQueue()
            }
            return
        }
        val cur = currentQueueIndex.value
        val wasRemovingCurrent = (index == cur)
        val removedSong = list.removeAt(index)
        currentQueue.value = list
        originalQueue.value = originalQueue.value.filterNot {
            if (removedSong.instanceId > 0L && it.instanceId > 0L) it.instanceId == removedSong.instanceId
            else it.id == removedSong.id
        }

        if (list.isEmpty()) {
            saveQueueJob?.cancel()
            saveQueueJob = null
            hasPendingQueueSave = false
            controllerQueueDesynced = false
            prefs.edit {
                remove(PREF_SAVED_QUEUE_IDS)
                remove(PREF_SAVED_ORIGINAL_QUEUE_IDS)
                putLong(PREF_LAST_SONG_ID, -1L)
                putLong(PREF_LAST_POSITION_MS, 0L)
            }
            try {
                mediaController?.stop()
                mediaController?.clearMediaItems()
            } catch (e: Exception) {
                PDLog.w(PDLog.UI, "QUEUE_CLEAR_ERR", "err=${e.message}", e)
            }
            currentQueueIndex.value = 0
            currentSong.value = null
            currentPosition.value = 0L
            currentDuration.value = 0L
            playbackProgress.value = 0f
            isPlaying.value = false
            stopProgressTracker()
            return
        }

        saveQueueToPrefs()

        if (cancelledPendingPrep || controllerQueueDesynced) {
            if (wasRemovingCurrent) {
                val nextIndex = index.coerceAtMost(list.size - 1)
                currentQueueIndex.value = nextIndex
                val nextSong = list[nextIndex]
                currentSong.value = nextSong
                currentPosition.value = 0L
                playbackProgress.value = 0f
                currentDuration.value = nextSong.duration
                prefs.edit { putLong(PREF_LAST_SONG_ID, nextSong.id) }
            } else if (index < cur) {
                currentQueueIndex.value = (cur - 1).coerceAtLeast(0)
            }
            controllerQueueDesynced = true
            resyncControllerQueue()
            return
        }

        mediaController?.let { c ->
            try {
                if (index in 0 until c.mediaItemCount) {
                    c.removeMediaItem(index)
                }
            } catch (e: Exception) {
                PDLog.e(PDLog.UI, "QUEUE_REMOVE_ERR", "idx=$index", e)
            }
        }

        if (wasRemovingCurrent) {
            val nextIndex = index.coerceAtMost(list.size - 1)
            currentQueueIndex.value = nextIndex
            val nextSong = list[nextIndex]
            currentSong.value = nextSong
            currentPosition.value = 0L
            playbackProgress.value = 0f
            currentDuration.value = nextSong.duration
            prefs.edit { putLong(PREF_LAST_SONG_ID, nextSong.id) }
            mediaController?.let { c ->
                if (nextIndex in 0 until c.mediaItemCount) {
                    c.seekToDefaultPosition(nextIndex)
                    if (isPlaying.value && !c.isPlaying) {
                        c.play()
                    }
                }
            }
        } else if (index < cur) {
            currentQueueIndex.value = (cur - 1).coerceAtLeast(0)
        }
    }

    fun removeFromQueue(song: Song) {
        val index = currentQueue.value.indexOfFirst {
            if (song.instanceId > 0L && it.instanceId > 0L) it.instanceId == song.instanceId else it.id == song.id
        }
        if (index >= 0) {
            removeFromQueue(index)
        }
    }

    private fun resolveAccuratePositionMs(controller: MediaController): Long {
        return PlaybackService.getLivePlayerPositionMs() ?: controller.currentPosition.coerceAtLeast(0L)
    }

    fun togglePlayPause() {
        val controller = mediaController ?: return
        when {
            controller.isPlaying -> {
                prefs.edit { putLong(PREF_LAST_POSITION_MS, resolveAccuratePositionMs(controller)) }
                controller.pause()
                isPlaying.value = false
                stopProgressTracker()
            }
            (controller.currentMediaItem == null) && (currentSong.value != null) -> {
                playSong(currentSong.value!!)
            }
            (controller.currentMediaItem == null) && (currentSong.value == null) -> {
                (currentQueue.value.firstOrNull() ?: _allSongs.value.firstOrNull())?.let { firstSong ->
                    playSong(firstSong, currentQueue.value.ifEmpty { _allSongs.value })
                }
            }
            else -> {
                when (controller.playbackState) {
                    Player.STATE_IDLE -> {
                        controller.prepare()
                        controller.seekTo(currentPosition.value.coerceAtLeast(0L))
                    }
                    Player.STATE_ENDED -> {
                        controller.seekTo(0, 0L)
                        currentQueue.value.firstOrNull()?.let { firstSong ->
                            currentQueueIndex.value = 0
                            currentSong.value = firstSong
                            currentPosition.value = 0L
                            playbackProgress.value = 0f
                            currentDuration.value = firstSong.duration
                        }
                    }
                    else -> Unit
                }
                controller.play()
                isPlaying.value = true
                startProgressTracker()
            }
        }
    }

    /**
     * Stops playback completely (`STATE_IDLE`), rewinds to `0s`, and clears persisted resume state
     * so long-pressing Play/Pause acts as a clean hardware/audio stop & reset.
     */
    fun stopAndReset() {
        val controller = mediaController ?: return
        queuePrepareJob?.cancel()
        queuePrepareJob = null
        seekJob?.cancel()
        pendingTrackMediaId = null
        pendingResetDeadlineMs = 0L
        seekHoldUntilElapsedMs = 0L
        lastPreviousResetElapsedMs = 0L
        lastPreviousResetSongId = -1L

        controller.pause()
        if (controller.currentMediaItem != null) {
            controller.seekTo(0L)
        }
        controller.stop()

        isPlaying.value = false
        currentPosition.value = 0L
        playbackProgress.value = 0f
        stopProgressTracker()
        prefs.edit { putLong(PREF_LAST_POSITION_MS, 0L) }
    }

    private fun beginOptimisticTrackReset(target: Song) {
        pendingTrackMediaId = formatUniqueMediaId(target)
        pendingResetDeadlineMs = SystemClock.elapsedRealtime() + OPTIMISTIC_RESET_WINDOW_MS
        seekHoldUntilElapsedMs = 0L
        stopProgressTracker()
        currentPosition.value = 0L
        playbackProgress.value = 0f
        currentDuration.value = target.duration
    }

    fun skipNext() {
        lastPreviousResetElapsedMs = 0L
        lastPreviousResetSongId = -1L
        skipTrack(forward = true)
    }

    fun skipPrevious() {
        val controller = mediaController ?: return
        val activeSongId = currentSong.value?.id ?: -1L
        val now = SystemClock.elapsedRealtime()
        val isRapidSkipping = seekJob?.isActive == true || pendingTrackMediaId != null
        val isSecondTap = lastPreviousResetSongId == activeSongId &&
            (now - lastPreviousResetElapsedMs) <= PREVIOUS_DOUBLE_TAP_WINDOW_MS

        if (!isRapidSkipping && !isSecondTap) {
            val currentPosMs = if (controller.playbackState == Player.STATE_IDLE) {
                currentPosition.value
            } else {
                resolveAccuratePositionMs(controller)
            }
            if (currentPosMs > PREVIOUS_RESTART_THRESHOLD_MS) {
                if (controller.playbackState == Player.STATE_IDLE && controller.currentMediaItem != null) {
                    controller.prepare()
                }
                controller.seekTo(0L)
                currentPosition.value = 0L
                playbackProgress.value = 0f
                prefs.edit { putLong(PREF_LAST_POSITION_MS, 0L) }
                lastPreviousResetElapsedMs = now
                lastPreviousResetSongId = activeSongId
                return
            }
        }

        lastPreviousResetElapsedMs = 0L
        lastPreviousResetSongId = -1L
        skipTrack(forward = false)
    }

    private fun skipTrack(forward: Boolean) {
        val controller = mediaController ?: return
        val queue = currentQueue.value
        if (queue.isEmpty()) return

        try {
            val current = currentSong.value
            val isStaged = controllerQueueDesynced || queuePrepareJob?.isActive == true
            val hasPendingOptimisticSkip = (seekJob?.isActive == true) || (pendingTrackMediaId != null)
            val currentIdx = resolveSkipBaseIndex(
                queueSize = queue.size,
                isStaged = isStaged,
                hasPendingOptimisticSkip = hasPendingOptimisticSkip,
                controllerIndex = controller.currentMediaItemIndex,
                optimisticIndex = currentQueueIndex.value,
                currentSongId = current?.id,
                currentInstanceId = current?.instanceId ?: 0L,
                idAt = { queue[it].id },
                instanceIdAt = { queue[it].instanceId },
            )

            val shuffleTargetIdx = if (forward) controller.nextMediaItemIndex else controller.previousMediaItemIndex
            val hasValidShuffleTarget = !isStaged &&
                !hasPendingOptimisticSkip &&
                controller.shuffleModeEnabled &&
                shuffleTargetIdx != C.INDEX_UNSET &&
                shuffleTargetIdx in 0 until controller.mediaItemCount

            val linearTargetIdx = if (forward) {
                if (currentIdx in 0 until queue.size - 1) currentIdx + 1 else 0
            } else {
                if (currentIdx > 0) currentIdx - 1 else (queue.size - 1).coerceAtLeast(0)
            }

            val targetSong: Song? = if (hasValidShuffleTarget) {
                val targetMediaId = controller.getMediaItemAt(shuffleTargetIdx).mediaId
                resolveSongFromMediaId(
                    mediaId = targetMediaId,
                    index = shuffleTargetIdx,
                    queue = queue,
                    fallbackSongs = _allSongs.value,
                    requireIndexSongIdMatch = false
                )
            } else {
                queue.getOrNull(linearTargetIdx)
            }

            val targetQueueIdx = if (hasValidShuffleTarget) shuffleTargetIdx else linearTargetIdx

            // Cancel any superseded skip artwork preload immediately so rapid taps never clog the decode pool
            skipArtPreloadJob?.cancel()
            skipArtPreloadJob = null

            // Apply optimistic track state immediately and freeze progress polling to prevent old-track position flicker
            if (targetSong != null) {
                currentQueueIndex.value = targetQueueIdx
                currentSong.value = targetSong
                beginOptimisticTrackReset(targetSong)
            } else {
                stopProgressTracker()
            }

            // Debounce MediaController seek, prefs persistence, and CARD art preload so rapid skips coalesce cleanly
            seekJob?.cancel()
            seekJob = viewModelScope.launch {
                delay(SKIP_DEBOUNCE_MS.milliseconds)
                val c = mediaController ?: return@launch
                try {
                    if (targetSong != null) {
                        prefs.edit {
                            putLong(PREF_LAST_SONG_ID, targetSong.id)
                            putLong(PREF_LAST_POSITION_MS, 0L)
                        }
                        skipArtPreloadJob = viewModelScope.launch(AppDispatchers.ioWorker) {
                            runCatching {
                                AlbumArtManager.getInstance(getApplication()).loadEntry(
                                    targetSong.toAlbumArtRequest(),
                                    ArtResolutionBucket.CARD,
                                    isPriority = false,
                                )
                            }
                        }
                    }

                    val shouldContinuePlaying = c.isPlaying ||
                        (c.playWhenReady &&
                            c.playbackState != Player.STATE_ENDED &&
                            c.playbackState != Player.STATE_IDLE) ||
                        isPlaying.value

                    if (hasValidShuffleTarget &&
                        c.shuffleModeEnabled &&
                        !controllerQueueDesynced &&
                        shuffleTargetIdx != C.INDEX_UNSET &&
                        shuffleTargetIdx in 0 until c.mediaItemCount
                    ) {
                        c.seekToDefaultPosition(shuffleTargetIdx)
                    } else if (controllerQueueDesynced && targetSong != null) {
                        val targetMediaId = formatUniqueMediaId(targetSong)
                        val stagedIdx = (0 until c.mediaItemCount).firstOrNull {
                            c.getMediaItemAt(it).mediaId == targetMediaId
                        }
                        if (stagedIdx != null) {
                            c.seekToDefaultPosition(stagedIdx)
                        } else {
                            isPlaying.value = shouldContinuePlaying
                            resyncControllerQueue()
                            return@launch
                        }
                    } else {
                        val latestQueue = currentQueue.value
                        val fastMatchIdx = targetQueueIdx.takeIf { idx ->
                            (targetSong != null) &&
                                (idx in latestQueue.indices) &&
                                (latestQueue[idx].instanceId == targetSong.instanceId)
                        }
                        val fallbackIdx = if (forward) {
                            (currentIdx + 1).coerceAtMost(c.mediaItemCount - 1)
                        } else {
                            (currentIdx - 1).coerceAtLeast(0)
                        }
                        val targetIndex = fastMatchIdx ?: if (targetSong != null) {
                            latestQueue.indexOfFirst { it.instanceId == targetSong.instanceId }.takeIf { it >= 0 }
                                ?: fallbackIdx
                        } else {
                            fallbackIdx
                        }

                        if (targetIndex in 0 until c.mediaItemCount) {
                            c.seekToDefaultPosition(targetIndex)
                        } else if (forward && c.hasNextMediaItem()) {
                            c.seekToNextMediaItem()
                        } else if (!forward && c.hasPreviousMediaItem()) {
                            c.seekToPreviousMediaItem()
                        }
                    }

                    if (c.playbackState == Player.STATE_IDLE) {
                        c.prepare()
                    }
                    if (shouldContinuePlaying) {
                        if (!c.isPlaying) {
                            c.play()
                            isPlaying.value = true
                        }
                        startProgressTracker()
                    } else {
                        if (c.playWhenReady || c.isPlaying) {
                            c.pause()
                        }
                        isPlaying.value = false
                        stopProgressTracker()
                    }
                } catch (e: Exception) {
                    PDLog.w(PDLog.UI, "PLAY_TOGGLE_ERR", "err=${e.message}", e)
                }
            }
        } catch (e: Exception) {
            PDLog.w(PDLog.UI, "PLAY_TOGGLE_ERR", "err=${e.message}", e)
        }
    }

    private fun clampSeekTargetMs(requestedMs: Long, durationMs: Long): Long {
        if (durationMs <= 0L) return requestedMs.coerceAtLeast(0L)
        val maxSeekableMs = if (durationMs >= SEEK_END_CLAMP_MIN_DURATION_MS) {
            (durationMs - SEEK_END_SAFETY_MARGIN_MS).coerceAtLeast(0L)
        } else {
            durationMs
        }
        return requestedMs.coerceIn(0L, maxSeekableMs)
    }

    fun seekToProgress(progress: Float) {
        val controller = mediaController ?: return
        val dur = controller.duration.takeIf { it > 0L } ?: currentDuration.value
        if (dur > 0) {
            pendingTrackMediaId = null
            pendingResetDeadlineMs = 0L
            if (controller.playbackState == Player.STATE_IDLE && controller.currentMediaItem != null) {
                controller.prepare()
            }
            val clampedProgress = progress.coerceIn(0f, 1f)
            val targetMs = clampSeekTargetMs((dur * clampedProgress).toLong(), dur)
            seekHoldTargetMs = targetMs
            seekHoldUntilElapsedMs = SystemClock.elapsedRealtime() + SEEK_OPTIMISTIC_HOLD_MS
            controller.seekTo(targetMs)
            currentPosition.value = targetMs
            playbackProgress.value = (targetMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        }
    }

    fun seekToPositionMs(positionMs: Long) {
        val controller = mediaController ?: return
        val dur = controller.duration.takeIf { it > 0L } ?: currentDuration.value
        val targetMs = clampSeekTargetMs(positionMs, dur)
        pendingTrackMediaId = null
        pendingResetDeadlineMs = 0L
        if (controller.playbackState == Player.STATE_IDLE && controller.currentMediaItem != null) {
            controller.prepare()
        }
        seekHoldTargetMs = targetMs
        seekHoldUntilElapsedMs = SystemClock.elapsedRealtime() + SEEK_OPTIMISTIC_HOLD_MS
        controller.seekTo(targetMs)
        currentPosition.value = targetMs
        if (dur > 0L) {
            playbackProgress.value = (targetMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        }
    }

    fun toggleShuffle() {
        val controller = mediaController ?: return
        val wasDesynced = controllerQueueDesynced || queuePrepareJob?.isActive == true
        queuePrepareJob?.cancel()
        queuePrepareJob = null
        val newShuffle = !isShuffle.value
        val curQueue = currentQueue.value

        if (curQueue.size <= 1) {
            controller.shuffleModeEnabled = false
            isShuffle.value = newShuffle
            prefs.edit { putBoolean(PREF_IS_SHUFFLE, newShuffle) }
            PlaybackService.setPhysicalShuffleState(newShuffle)
            return
        }

        if (curQueue.size > LARGE_QUEUE_ASYNC_THRESHOLD) {
            if (newShuffle && originalQueue.value.isEmpty()) {
                originalQueue.value = curQueue
            }
            val origSnapshot = originalQueue.value.takeIf { it.isNotEmpty() } ?: curQueue
            isShuffle.value = newShuffle
            prefs.edit { putBoolean(PREF_IS_SHUFFLE, newShuffle) }

            val activeSongFallback = currentSong.value ?: curQueue[
                if (!wasDesynced && controller.currentMediaItemIndex in curQueue.indices) {
                    controller.currentMediaItemIndex
                } else {
                    currentQueueIndex.value.coerceIn(0, curQueue.lastIndex)
                }
            ]
            val activeSongIdx = curQueue.indexOfFirst {
                if (activeSongFallback.instanceId > 0L && it.instanceId > 0L) it.instanceId == activeSongFallback.instanceId
                else it.id == activeSongFallback.id
            }.takeIf { it >= 0 } ?: currentQueueIndex.value.coerceIn(0, curQueue.lastIndex)
            val activeSong = curQueue[activeSongIdx]

            queuePrepareJob = viewModelScope.launch(coroutineExceptionHandler) {
                if (newShuffle) {
                    val (shuffledQueue, otherMediaItems, origMediaItems) = withContext(Dispatchers.Default) {
                        val others = curQueue.filterIndexed { index, _ -> index != activeSongIdx }.shuffled()
                        val fullShuffled = listOf(activeSong) + others
                        Triple(fullShuffled, others.map { it.toMediaItem() }, origSnapshot.map { it.toMediaItem() })
                    }
                    ensureActive()
                    currentQueue.value = shuffledQueue
                    currentQueueIndex.value = 0
                    queueShuffleVersion.value++
                    saveQueueToPrefs()

                    // Coalesce rapid shuffle taps before touching ExoPlayer / Binder IPC.
                    delay(120.milliseconds)
                    ensureActive()

                    val c = mediaController ?: return@launch
                    c.shuffleModeEnabled = false
                    val currentLiveIdx = c.currentMediaItemIndex
                    val liveMatchesActive = c.mediaItemCount > 0 &&
                        currentLiveIdx in 0 until c.mediaItemCount &&
                        parseUniqueMediaId(c.getMediaItemAt(currentLiveIdx).mediaId).first == activeSong.id
                    if (!liveMatchesActive) {
                        controllerQueueDesynced = true
                        resyncControllerQueue()
                        return@launch
                    }

                    if (currentLiveIdx > 0) {
                        c.moveMediaItem(currentLiveIdx, 0)
                    }
                    if (c.mediaItemCount > 1) {
                        c.removeMediaItems(1, c.mediaItemCount)
                    }
                    if (otherMediaItems.size > LARGE_QUEUE_IPC_CHUNK_SIZE) {
                        controllerQueueDesynced = true
                        var idx = 0
                        while (idx < otherMediaItems.size) {
                            val nextEnd = (idx + LARGE_QUEUE_IPC_CHUNK_SIZE).coerceAtMost(otherMediaItems.size)
                            c.addMediaItems(otherMediaItems.subList(idx, nextEnd))
                            idx = nextEnd
                            if (idx < otherMediaItems.size) {
                                delay(LARGE_QUEUE_IPC_CHUNK_PACING_MS.milliseconds)
                                ensureActive()
                            }
                        }
                        controllerQueueDesynced = false
                    } else if (otherMediaItems.isNotEmpty()) {
                        c.addMediaItems(1, otherMediaItems)
                    }
                    PlaybackService.setPhysicalShuffleState(enabled = true, originalMediaItems = origMediaItems)
                } else {
                    val computed = withContext(Dispatchers.Default) {
                        val foundIdx = origSnapshot.indexOfFirst {
                            if (activeSong.instanceId > 0L && it.instanceId > 0L) it.instanceId == activeSong.instanceId
                            else it.id == activeSong.id
                        }.takeIf { it >= 0 } ?: origSnapshot.indexOfFirst { it.id == activeSong.id }
                        val restoredMutable = origSnapshot.toMutableList()
                        val origIdx = if (foundIdx >= 0) {
                            restoredMutable[foundIdx] = activeSong
                            foundIdx
                        } else {
                            restoredMutable.add(0, activeSong)
                            0
                        }
                        val restoredQueue = restoredMutable.toList()
                        val beforeItems = restoredQueue.subList(0, origIdx).map { it.toMediaItem() }
                        val afterItems = restoredQueue.subList(origIdx + 1, restoredQueue.size).map { it.toMediaItem() }
                        Triple(restoredQueue, origIdx, beforeItems to afterItems)
                    }
                    ensureActive()
                    val (restoredQueue, origIdx, itemLists) = computed
                    val (beforeItems, afterItems) = itemLists
                    currentQueue.value = restoredQueue
                    originalQueue.value = restoredQueue
                    currentQueueIndex.value = origIdx
                    queueShuffleVersion.value++
                    saveQueueToPrefs()

                    delay(120.milliseconds)
                    ensureActive()

                    val c = mediaController ?: return@launch
                    c.shuffleModeEnabled = false
                    val currentLiveIdx = c.currentMediaItemIndex
                    val liveMatchesActive = c.mediaItemCount > 0 &&
                        currentLiveIdx in 0 until c.mediaItemCount &&
                        parseUniqueMediaId(c.getMediaItemAt(currentLiveIdx).mediaId).first == activeSong.id
                    if (!liveMatchesActive) {
                        PlaybackService.setPhysicalShuffleState(enabled = false, originalMediaItems = emptyList())
                        controllerQueueDesynced = true
                        resyncControllerQueue()
                        return@launch
                    }

                    if (currentLiveIdx + 1 < c.mediaItemCount) {
                        c.removeMediaItems(currentLiveIdx + 1, c.mediaItemCount)
                    }
                    if (currentLiveIdx > 0) {
                        c.removeMediaItems(0, currentLiveIdx)
                    }
                    if (afterItems.size > LARGE_QUEUE_IPC_CHUNK_SIZE || beforeItems.size > LARGE_QUEUE_IPC_CHUNK_SIZE) {
                        controllerQueueDesynced = true
                        var tailIdx = 0
                        while (tailIdx < afterItems.size) {
                            val nextEnd = (tailIdx + LARGE_QUEUE_IPC_CHUNK_SIZE).coerceAtMost(afterItems.size)
                            c.addMediaItems(afterItems.subList(tailIdx, nextEnd))
                            tailIdx = nextEnd
                            if (tailIdx < afterItems.size || beforeItems.isNotEmpty()) {
                                delay(LARGE_QUEUE_IPC_CHUNK_PACING_MS.milliseconds)
                                ensureActive()
                            }
                        }
                        var headInserted = 0
                        while (headInserted < beforeItems.size) {
                            val nextEnd = (headInserted + LARGE_QUEUE_IPC_CHUNK_SIZE).coerceAtMost(beforeItems.size)
                            c.addMediaItems(headInserted, beforeItems.subList(headInserted, nextEnd))
                            headInserted = nextEnd
                            if (headInserted < beforeItems.size) {
                                delay(LARGE_QUEUE_IPC_CHUNK_PACING_MS.milliseconds)
                                ensureActive()
                            }
                        }
                        controllerQueueDesynced = false
                    } else {
                        if (afterItems.isNotEmpty()) c.addMediaItems(afterItems)
                        if (beforeItems.isNotEmpty()) c.addMediaItems(0, beforeItems)
                    }
                    PlaybackService.setPhysicalShuffleState(enabled = false, originalMediaItems = emptyList())
                }
            }
            return
        }

        val liveIdx = if (!wasDesynced && controller.currentMediaItemIndex in curQueue.indices) {
            controller.currentMediaItemIndex
        } else {
            currentQueueIndex.value.coerceIn(0, curQueue.lastIndex)
        }
        val activeSong = curQueue[liveIdx]

        if (newShuffle) {
            // Preserve the unshuffled queue, pin the currently playing track at index 0,
            // and replace items [1..end) in-place so playback / USB DAC streaming never glitches.
            if (originalQueue.value.isEmpty()) {
                originalQueue.value = curQueue
            }
            val origSnapshot = originalQueue.value
            val others = curQueue.filterIndexed { index, _ -> index != liveIdx }.shuffled()
            val shuffledQueue = listOf(activeSong) + others

            currentQueue.value = shuffledQueue
            currentQueueIndex.value = 0
            isShuffle.value = true
            queueShuffleVersion.value++
            prefs.edit { putBoolean(PREF_IS_SHUFFLE, true) }
            saveQueueToPrefs()

            if (wasDesynced) {
                controllerQueueDesynced = true
                resyncControllerQueue()
                return
            }

            controller.shuffleModeEnabled = false
            if (controller.mediaItemCount > 0 && liveIdx in 0 until controller.mediaItemCount) {
                if (liveIdx > 0) {
                    controller.moveMediaItem(liveIdx, 0)
                }
                val otherMediaItems = others.map { it.toMediaItem() }
                if (controller.mediaItemCount > 1) {
                    if (otherMediaItems.isEmpty()) {
                        controller.removeMediaItems(1, controller.mediaItemCount)
                    } else {
                        controller.replaceMediaItems(1, controller.mediaItemCount, otherMediaItems)
                    }
                } else if (otherMediaItems.isNotEmpty()) {
                    controller.addMediaItems(1, otherMediaItems)
                }
            }
            PlaybackService.setPhysicalShuffleState(
                enabled = true,
                originalMediaItems = origSnapshot.map { it.toMediaItem() }
            )
        } else {
            // Restore original queue order strictly around the live playing MediaItem so audio stays uninterrupted
            val baseOrig = originalQueue.value.takeIf { it.isNotEmpty() } ?: curQueue
            val foundIdx = baseOrig.indexOfFirst {
                if (activeSong.instanceId > 0L && it.instanceId > 0L) it.instanceId == activeSong.instanceId
                else it.id == activeSong.id
            }.takeIf { it >= 0 } ?: baseOrig.indexOfFirst { it.id == activeSong.id }

            val restoredMutable = baseOrig.toMutableList()
            val origIdx = if (foundIdx >= 0) {
                restoredMutable[foundIdx] = activeSong
                foundIdx
            } else {
                restoredMutable.add(0, activeSong)
                0
            }
            val restoredQueue = restoredMutable.toList()
            val before = restoredQueue.subList(0, origIdx)
            val after = restoredQueue.subList(origIdx + 1, restoredQueue.size)

            currentQueue.value = restoredQueue
            originalQueue.value = restoredQueue
            currentQueueIndex.value = origIdx
            isShuffle.value = false
            queueShuffleVersion.value++
            prefs.edit { putBoolean(PREF_IS_SHUFFLE, false) }
            saveQueueToPrefs()

            if (wasDesynced) {
                PlaybackService.setPhysicalShuffleState(enabled = false, originalMediaItems = emptyList())
                controllerQueueDesynced = true
                resyncControllerQueue()
                return
            }

            controller.shuffleModeEnabled = false
            if (controller.mediaItemCount > 0 && liveIdx in 0 until controller.mediaItemCount) {
                val afterItems = after.map { it.toMediaItem() }
                if (liveIdx + 1 < controller.mediaItemCount) {
                    if (afterItems.isEmpty()) {
                        controller.removeMediaItems(liveIdx + 1, controller.mediaItemCount)
                    } else {
                        controller.replaceMediaItems(liveIdx + 1, controller.mediaItemCount, afterItems)
                    }
                } else if (afterItems.isNotEmpty()) {
                    controller.addMediaItems(liveIdx + 1, afterItems)
                }

                val beforeItems = before.map { it.toMediaItem() }
                if (liveIdx > 0) {
                    if (beforeItems.isEmpty()) {
                        controller.removeMediaItems(0, liveIdx)
                    } else {
                        controller.replaceMediaItems(0, liveIdx, beforeItems)
                    }
                } else if (beforeItems.isNotEmpty()) {
                    controller.addMediaItems(0, beforeItems)
                }
            }
            PlaybackService.setPhysicalShuffleState(enabled = false, originalMediaItems = emptyList())
        }
    }

    fun toggleRepeat() {
        val controller = mediaController ?: return
        val baseMode = pendingRepeatMode ?: repeatMode.value
        val nextMode = when (baseMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        repeatMode.value = nextMode
        pendingRepeatMode = nextMode

        val dur = controller.duration.takeIf { it > 0L } ?: currentDuration.value
        val delayMs = if (controller.isPlaying && (dur > 0L)) {
            val pos = resolveAccuratePositionMs(controller)
            val remainingMs = (dur - pos).coerceAtLeast(0L)
            (remainingMs - REPEAT_EOS_SAFETY_MARGIN_MS).coerceIn(0L, REPEAT_COALESCE_MS)
        } else {
            REPEAT_COALESCE_MS
        }

        repeatToggleJob?.cancel()
        repeatToggleJob = viewModelScope.launch(coroutineExceptionHandler) {
            if (delayMs > 0L) {
                delay(delayMs.milliseconds)
            }
            ensureActive()
            val targetMode = pendingRepeatMode ?: nextMode
            pendingRepeatMode = null
            val c = mediaController ?: return@launch
            if (c.repeatMode != targetMode) {
                c.repeatMode = targetMode
            }
        }
    }

    fun playNext(song: Song) {
        val cancelledPendingPrep = queuePrepareJob?.isActive == true
        queuePrepareJob?.cancel()
        queuePrepareJob = null
        val list = currentQueue.value.toMutableList()
        val current = currentSong.value
        val controller = mediaController
        val currentIndex = controller?.currentMediaItemIndex?.takeIf { it in list.indices }
            ?: if (current != null) {
                list.indexOfFirst { it.instanceId == current.instanceId }.takeIf { it >= 0 }
                    ?: list.indexOfFirst { it.id == current.id }
            } else {
                -1
            }
        val insertIndex = if (currentIndex >= 0) currentIndex + 1 else list.size
        val songToAdd = assignInstanceId(song)
        list.add(insertIndex, songToAdd)
        currentQueue.value = list
        if (!isShuffle.value) {
            originalQueue.value = list
        } else {
            val origList = originalQueue.value.toMutableList()
            val origCurIdx = if (current != null) {
                origList.indexOfFirst {
                    if (current.instanceId > 0L && it.instanceId > 0L) it.instanceId == current.instanceId
                    else it.id == current.id
                }
            } else {
                -1
            }
            val origInsertIdx = if (origCurIdx >= 0) origCurIdx + 1 else origList.size
            origList.add(origInsertIdx, songToAdd)
            originalQueue.value = origList
        }
        saveQueueToPrefs()

        if (cancelledPendingPrep || controllerQueueDesynced) {
            controllerQueueDesynced = true
            resyncControllerQueue()
            return
        }

        try {
            controller?.let { activeController ->
                if (activeController.mediaItemCount == 0) {
                    activeController.setMediaItems(
                        list.map { it.toMediaItem() },
                        insertIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0)),
                        0L
                    )
                    activeController.prepare()
                } else {
                    val safeIndex = insertIndex.coerceIn(0, activeController.mediaItemCount)
                    activeController.addMediaItem(safeIndex, songToAdd.toMediaItem())
                }
            }
        } catch (e: Exception) {
            PDLog.w(PDLog.UI, "QUEUE_PLAY_NEXT_ERR", "songId=${song.id} err=${e.message}", e)
        }
    }

    fun addToQueue(song: Song) {
        lastQueueSourceListRef = null
        lastQueueContentFingerprint = 0L
        val cancelledPendingPrep = queuePrepareJob?.isActive == true
        queuePrepareJob?.cancel()
        queuePrepareJob = null
        val list = currentQueue.value.toMutableList()
        val songToAdd = assignInstanceId(song)
        list.add(songToAdd)
        currentQueue.value = list
        originalQueue.value += songToAdd
        saveQueueToPrefs()

        if (cancelledPendingPrep || controllerQueueDesynced) {
            controllerQueueDesynced = true
            resyncControllerQueue()
            return
        }

        try {
            mediaController?.let { controller ->
                if (controller.mediaItemCount == 0) {
                    controller.setMediaItems(list.map { it.toMediaItem() }, 0, 0L)
                    controller.prepare()
                } else {
                    controller.addMediaItem(songToAdd.toMediaItem())
                }
            }
        } catch (e: Exception) {
            PDLog.w(PDLog.UI, "QUEUE_ADD_ERR", "songId=${song.id} err=${e.message}", e)
        }
    }

    // ═══ Settings & Sleep Timer ═══
    fun setThemeMode(mode: String) {
        themeMode.value = mode
        prefs.edit { putString(PREF_THEME_MODE, mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        dynamicColor.value = enabled
        prefs.edit { putBoolean(PREF_DYNAMIC_COLOR, enabled) }
    }

    fun setSongDynamicColor(enabled: Boolean) {
        songDynamicColor.value = enabled
        prefs.edit { putBoolean(PREF_SONG_DYNAMIC_COLOR, enabled) }
        if (!enabled) {
            _songSeedColorArgb.value = null
        }
    }

    fun setAmoledMode(enabled: Boolean) {
        amoledMode.value = enabled
        prefs.edit { putBoolean(PREF_AMOLED_MODE, enabled) }
    }

    fun setNowPlayingStyle(style: NowPlayingStyle) {
        viewModelScope.launch {
            settingsPreferencesRepository.setNowPlayingStyle(style)
        }
        currentSong.value?.let { activeSong ->
            val targetBucket = if (style == NowPlayingStyle.MODERN) {
                ArtResolutionBucket.ULTRA_RES
            } else {
                ArtResolutionBucket.HIGH_RES
            }
            AlbumArtManager.getInstance(getApplication()).preload(
                activeSong.toAlbumArtRequest(),
                targetBucket
            )
        }
    }

    fun setNowPlayingBlendStyle(style: NowPlayingBlendStyle) {
        viewModelScope.launch {
            settingsPreferencesRepository.setNowPlayingBlendStyle(style)
        }
    }

    fun setNowPlayingSeekbarStyle(style: NowPlayingSeekbarStyle) {
        viewModelScope.launch {
            settingsPreferencesRepository.setNowPlayingSeekbarStyle(style)
        }
    }

    fun setNowPlayingShowTrackBadges(enabled: Boolean) {
        viewModelScope.launch {
            settingsPreferencesRepository.setNowPlayingShowTrackBadges(enabled)
        }
    }

    fun setNowPlayingAudioReactiveBg(enabled: Boolean) {
        PlaybackService.setAudioReactiveBackgroundEnabled(enabled)
        viewModelScope.launch {
            settingsPreferencesRepository.setNowPlayingAudioReactiveBg(enabled)
        }
    }

    suspend fun setAppWallpaperFromUri(uri: Uri): Boolean {
        val saved = withContext(Dispatchers.IO) {
            AppWallpaperStorage.saveFromUri(getApplication(), uri)
        } ?: return false
        _appWallpaperState.update {
            it.copy(
                enabled = true,
                filePath = saved.first,
                bitmap = saved.second.asImageBitmap()
            )
        }
        settingsPreferencesRepository.setAppWallpaperPath(saved.first)
        settingsPreferencesRepository.setAppWallpaperEnabled(true)
        return true
    }

    fun setAppWallpaperEnabled(enabled: Boolean) {
        _appWallpaperState.update { it.copy(enabled = enabled) }
        viewModelScope.launch {
            settingsPreferencesRepository.setAppWallpaperEnabled(enabled)
        }
    }

    fun previewAppWallpaperTransparency(transparency: Float) {
        _appWallpaperState.update { it.copy(transparency = transparency.coerceIn(0f, 1f)) }
    }

    fun commitAppWallpaperTransparency(transparency: Float) {
        val clamped = transparency.coerceIn(0f, 1f)
        _appWallpaperState.update { it.copy(transparency = clamped) }
        viewModelScope.launch {
            settingsPreferencesRepository.setAppWallpaperTransparency(clamped)
        }
    }

    fun clearAppWallpaper() {
        _appWallpaperState.update { it.copy(filePath = null, bitmap = null) }
        viewModelScope.launch {
            settingsPreferencesRepository.setAppWallpaperPath(null)
            withContext(Dispatchers.IO) {
                AppWallpaperStorage.clearSavedFiles(getApplication())
            }
        }
    }

    fun setLibraryGridView(isGrid: Boolean) {
        isLibraryGridView.value = isGrid
        prefs.edit { putBoolean(PREF_SAVED_GRID_VIEW, isGrid) }
    }

    fun setMinAudioDurationSec(seconds: Int) {
        minAudioDurationSec.value = seconds
        val filterEnabled = seconds > 0
        prefs.edit {
            putInt(PREF_MIN_AUDIO_DURATION_SEC, seconds)
            putBoolean(PREF_FILTER_SHORT_AUDIO, filterEnabled)
        }
        loadMusic(forceRescan = true)
    }

    fun setLibraryScanMode(mode: com.quandot.musicplayer.core.common.LibraryScanMode) {
        if (libraryScanMode.value == mode) return
        libraryScanMode.value = mode
        com.quandot.musicplayer.core.common.PermissionHelper.setScanMode(getApplication(), mode)
        loadMusic(forceRescan = true)
    }

    /**
     * Registers a SAF scan directory (and resolved display path) for Folder mode scanning.
     */
    fun addCustomScanFolder(folderPath: String?, safTreeUri: Uri?) {
        var changed = false
        val normPath = folderPath?.replace('\\', '/')?.trimEnd('/').orEmpty()
        if (normPath.isNotBlank() && customScanFolders.value.none { it.equals(normPath, ignoreCase = true) }) {
            val updatedPaths = customScanFolders.value + normPath
            customScanFolders.value = updatedPaths
            prefs.edit { putStringSet(PREF_CUSTOM_SCAN_FOLDERS, HashSet(updatedPaths)) }
            changed = true
        }
        val uriStr = safTreeUri?.toString().orEmpty()
        if (uriStr.isNotBlank()) {
            val updatedUris = safScanUris.value + uriStr
            if (updatedUris != safScanUris.value) {
                safScanUris.value = updatedUris
                prefs.edit { putStringSet(PREF_SAF_SCAN_URIS, HashSet(updatedUris)) }
                changed = true
            }
        }
        if (changed) {
            loadMusic(forceRescan = true)
        }
    }

    fun removeCustomScanFolder(folderPath: String) {
        val norm = folderPath.replace('\\', '/').trimEnd('/')
        val resolvedFromUri = if (folderPath.startsWith("content://", ignoreCase = true)) {
            runCatching { resolveDocumentTreeToFilePath(folderPath.toUri()) }.getOrNull()
                ?.replace('\\', '/')?.trimEnd('/')
        } else {
            null
        }
        val updatedPaths = customScanFolders.value.asSequence().filterNot { path ->
            path.equals(norm, ignoreCase = true) ||
                (!resolvedFromUri.isNullOrBlank() && path.equals(resolvedFromUri, ignoreCase = true))
        }.toSet()
        // Also prune any SAF tree URI whose resolved path or decoded document ID matches this folder
        val updatedUris = safScanUris.value.asSequence().filterNot { uriStr ->
            uriStr.equals(folderPath, ignoreCase = true) ||
                runCatching {
                    val uri = uriStr.toUri()
                    val resolved = resolveDocumentTreeToFilePath(uri)?.replace('\\', '/')?.trimEnd('/')
                    (!resolved.isNullOrBlank() && resolved.equals(norm, ignoreCase = true)) ||
                        (norm.isNotBlank() && Uri.decode(uriStr).replace('\\', '/').trimEnd('/')
                            .endsWith(norm.substringAfterLast('/'), ignoreCase = true))
                }.getOrDefault(false)
        }.toSet()

        if (updatedPaths != customScanFolders.value || updatedUris != safScanUris.value) {
            customScanFolders.value = updatedPaths
            safScanUris.value = updatedUris
            prefs.edit {
                putStringSet(PREF_CUSTOM_SCAN_FOLDERS, HashSet(updatedPaths))
                putStringSet(PREF_SAF_SCAN_URIS, HashSet(updatedUris))
            }
            loadMusic(forceRescan = true)
        }
    }

    fun setSleepTimer(minutes: Int) {
        if (minutes <= 0) {
            val mode = if (minutes == SLEEP_TIMER_END_OF_TRACK) SLEEP_TIMER_END_OF_TRACK.toLong() else 0L
            dispatchSleepTimerToService(modeOrSeconds = mode, targetEpochMs = 0L)
            return
        }
        val totalSeconds = minutes * 60L
        setSleepTimerSeconds(
            totalSeconds = totalSeconds,
            targetEpochMs = System.currentTimeMillis() + totalSeconds * 1000L
        )
    }

    /**
     * Schedules playback to pause at the next occurrence of [hour]:[minute] (24-hour clock),
     * wrapping to tomorrow if that wall-clock time has already passed today.
     *
     * @return Total countdown duration in seconds.
     */
    fun setSleepTimerUntil(hour: Int, minute: Int): Long {
        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (!after(now)) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        val deltaSec = ((target.timeInMillis - now.timeInMillis + 999L) / 1000L).coerceAtLeast(1L)
        setSleepTimerSeconds(totalSeconds = deltaSec, targetEpochMs = target.timeInMillis)
        return deltaSec
    }

    private fun setSleepTimerSeconds(totalSeconds: Long, targetEpochMs: Long) {
        val safeSec = totalSeconds.coerceAtLeast(1L)
        dispatchSleepTimerToService(modeOrSeconds = safeSec, targetEpochMs = targetEpochMs)
    }

    private fun dispatchSleepTimerToService(modeOrSeconds: Long, targetEpochMs: Long) {
        val controller = mediaController
        if (controller != null && controller.isConnected) {
            val args = Bundle().apply {
                putLong(PlaybackService.EXTRA_SLEEP_TIMER_MODE, modeOrSeconds)
                putLong(PlaybackService.EXTRA_SLEEP_TIMER_TARGET_EPOCH_MS, targetEpochMs)
            }
            val cmd = SessionCommand(PlaybackService.ACTION_SET_SLEEP_TIMER, Bundle.EMPTY)
            runCatching { controller.sendCustomCommand(cmd, args) }.onFailure {
                PlaybackService.setSleepTimerDirect(modeOrSeconds, targetEpochMs)
            }
        } else {
            PlaybackService.setSleepTimerDirect(modeOrSeconds, targetEpochMs)
        }
    }

    fun setAutoPlayOnHeadset(enabled: Boolean) {
        autoPlayOnHeadset.value = enabled
        prefs.edit { putBoolean(PREF_AUTO_PLAY_HEADSET, enabled) }
    }

    fun setKeepScreenOnInPlayer(enabled: Boolean) {
        keepScreenOnInPlayer.value = enabled
        prefs.edit { putBoolean(PREF_KEEP_SCREEN_ON_PLAYER, enabled) }
    }

    fun setLyricsFontSize(size: String) {
        lyricsFontSize.value = size
        prefs.edit { putString(PREF_LYRICS_FONT_SIZE, size) }
    }

    fun setLyricsAlignment(alignment: String) {
        lyricsAlignment.value = alignment
        prefs.edit { putString(PREF_LYRICS_ALIGNMENT, alignment) }
    }

    fun setLyricsAutoScroll(enabled: Boolean) {
        lyricsAutoScroll.value = enabled
        prefs.edit { putBoolean(PREF_LYRICS_AUTO_SCROLL, enabled) }
    }

    fun setLyricsAutoOpenLandscape(enabled: Boolean) {
        lyricsAutoOpenLandscape.value = enabled
        prefs.edit { putBoolean(PREF_LYRICS_AUTO_OPEN_LANDSCAPE, enabled) }
    }

    fun setLyricsDelayNormalMs(delayMs: Int) {
        val clamped = delayMs.coerceIn(-2000, 2000)
        lyricsDelayNormalMs.value = clamped
        prefs.edit { putInt(PREF_LYRICS_DELAY_NORMAL_MS, clamped) }
    }

    fun setLyricsDelayBluetoothMs(delayMs: Int) {
        val clamped = delayMs.coerceIn(-2000, 2000)
        lyricsDelayBluetoothMs.value = clamped
        prefs.edit { putInt(PREF_LYRICS_DELAY_BLUETOOTH_MS, clamped) }
    }

    fun setLyricsDelayBitPerfectMs(delayMs: Int) {
        val clamped = delayMs.coerceIn(-2000, 2000)
        lyricsDelayBitPerfectMs.value = clamped
        prefs.edit { putInt(PREF_LYRICS_DELAY_BIT_PERFECT_MS, clamped) }
    }

    fun getSongLyricsDelayMs(
        song: Song,
        delays: Map<String, Int> = songLyricsDelays.value
    ): Int = delays[songLyricsDelayKey(song)] ?: 0

    fun setSongLyricsDelayMs(song: Song, delayMs: Int) {
        val updated = updateSongLyricsDelayMap(songLyricsDelays.value, song, delayMs)
        songLyricsDelays.value = updated
        prefs.edit { putString(PREF_SONG_LYRICS_DELAYS, encodeSongLyricsDelays(updated)) }
    }

    fun setLyricsAutoDownload(enabled: Boolean) {
        val wasPreferOnline = lyricsPreferOnline.value
        lyricsAutoDownload.value = enabled
        if (!enabled && wasPreferOnline) {
            lyricsPreferOnline.value = false
        }
        prefs.edit {
            putBoolean(PREF_LYRICS_AUTO_DOWNLOAD, enabled)
            if (!enabled) putBoolean(PREF_LYRICS_PREFER_ONLINE, false)
        }
        if (!enabled && wasPreferOnline) {
            invalidateLyricsMemoryCache()
        }
    }

    fun setLyricsPreferOnline(enabled: Boolean) {
        val effective = enabled && lyricsAutoDownload.value
        if (lyricsPreferOnline.value == effective) return
        lyricsPreferOnline.value = effective
        prefs.edit { putBoolean(PREF_LYRICS_PREFER_ONLINE, effective) }
        invalidateLyricsMemoryCache()
    }

    private fun invalidateLyricsMemoryCache() {
        viewModelScope.launch {
            withContext(AppDispatchers.backgroundWorker) {
                LyricsRepository.getInstance(getApplication()).clearMemoryCache()
            }
            lyricsCacheVersion.value++
        }
    }

    fun setLyricsWifiOnly(enabled: Boolean) {
        lyricsWifiOnly.value = enabled
        prefs.edit { putBoolean(PREF_LYRICS_WIFI_ONLY, enabled) }
    }

    fun setLyricsProviderEnabled(id: String, enabled: Boolean) {
        val updated = lyricsProviders.value.map {
            if (it.id == id) it.copy(enabled = enabled) else it
        }
        saveLyricsProviders(updated)
    }

    fun moveLyricsProvider(id: String, delta: Int) {
        val current = lyricsProviders.value.toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, current.lastIndex)
        if (target == idx) return
        val moved = current.removeAt(idx)
        current.add(target, moved)
        saveLyricsProviders(current)
    }

    private fun saveLyricsProviders(updated: List<LyricsProviderConfig>) {
        val normalized = ensureBuiltInProvidersPresent(updated)
        lyricsProviders.value = normalized
        val encoded = lyricsProvidersJson.encodeToString(
            ListSerializer(LyricsProviderConfig.serializer()),
            normalized
        )
        prefs.edit { putString(PREF_LYRICS_PROVIDERS, encoded) }
        viewModelScope.launch {
            withContext(AppDispatchers.backgroundWorker) {
                LyricsRepository.getInstance(getApplication()).clearNegativeNotFoundCache()
            }
            lyricsCacheVersion.value++
        }
    }

    private fun decodeLyricsProviders(raw: String?): List<LyricsProviderConfig> {
        if (raw.isNullOrBlank()) return LyricsProviderConfig.defaultList()
        val decoded = runCatching {
            lyricsProvidersJson.decodeFromString(
                ListSerializer(LyricsProviderConfig.serializer()),
                raw
            )
        }.getOrNull() ?: return LyricsProviderConfig.defaultList()
        return ensureBuiltInProvidersPresent(decoded)
    }

    private fun ensureBuiltInProvidersPresent(list: List<LyricsProviderConfig>): List<LyricsProviderConfig> {
        val builtInById = LyricsProviderConfig.defaultList().associateBy { it.id }
        val result = ArrayList<LyricsProviderConfig>(builtInById.size)
        val seenIds = HashSet<String>()
        for (item in list) {
            val canonical = builtInById[item.id] ?: continue
            if (seenIds.add(canonical.id)) {
                result.add(canonical.copy(enabled = item.enabled))
            }
        }
        for (canonical in LyricsProviderConfig.defaultList()) {
            if (seenIds.add(canonical.id)) {
                result.add(canonical)
            }
        }
        return result
    }

    fun refreshLyricsCacheSize() {
        viewModelScope.launch(AppDispatchers.backgroundWorker) {
            val bytes = LyricsRepository.getInstance(getApplication()).getDiskCacheSizeBytes()
            lyricsCacheSizeFormatted.value = repository.artCache.formatCacheSize(bytes)
        }
    }

    fun clearLyricsCache() {
        viewModelScope.launch {
            withContext(AppDispatchers.backgroundWorker) {
                LyricsRepository.getInstance(getApplication()).clearAllCache()
                LyricsEnhancementCoordinator.getInstance(getApplication()).clearMemoryCache()
                MusicDbHelper(getApplication()).clearLyricEnhancements()
            }
            lyricsCacheVersion.value++
            refreshLyricsCacheSize()
        }
    }

    fun setLyricsAutoTransliterate(enabled: Boolean) {
        lyricsEnhancementConfig.update { it.copy(autoTransliterate = enabled) }
        prefs.edit { putBoolean(PREF_LYRICS_AUTO_TRANSLIT, enabled) }
        LyricsEnhancementCoordinator.getInstance(getApplication()).setDisplayMode(null)
    }

    fun setLyricsKeepPinyinDiacritics(keep: Boolean) {
        lyricsEnhancementConfig.update { it.copy(keepPinyinDiacritics = keep) }
        prefs.edit { putBoolean(PREF_LYRICS_KEEP_PINYIN_DIACRITICS, keep) }
    }

    fun setLyricsAutoTranslate(enabled: Boolean) {
        lyricsEnhancementConfig.update { it.copy(autoTranslate = enabled) }
        prefs.edit { putBoolean(PREF_LYRICS_AUTO_TRANSLATE, enabled) }
        LyricsEnhancementCoordinator.getInstance(getApplication()).setDisplayMode(null)
    }

    fun setLyricsTargetLanguage(langCode: String) {
        val cleaned = langCode.trim().lowercase(Locale.ROOT).filter { it in 'a'..'z' }.take(2)
        lyricsEnhancementConfig.update { it.copy(targetLanguage = cleaned) }
        prefs.edit { putString(PREF_LYRICS_TARGET_LANG, cleaned) }
    }

    fun setLyricsProviderMode(mode: TranslationProviderMode) {
        val effectiveMode = if (mode == TranslationProviderMode.BYOK && translationProviderProfiles.value.isEmpty()) {
            TranslationProviderMode.FREE
        } else {
            mode
        }
        lyricsEnhancementConfig.update { it.copy(providerMode = effectiveMode) }
        prefs.edit { putString(PREF_LYRICS_PROVIDER_MODE, effectiveMode.name) }
    }

    fun saveFreeTranslationServer(
        draft: FreeTranslationServerProfile,
        onSaved: () -> Unit = {},
    ) {
        val cleanedUrl = draft.endpointUrl.trim()
        if (cleanedUrl.isBlank()) return
        val isNew = draft.id.isBlank()
        val resolvedId = if (isNew) java.util.UUID.randomUUID().toString() else draft.id
        val fallbackAlias = runCatching { java.net.URI(cleanedUrl).host?.takeIf { it.isNotBlank() } }
            .getOrNull() ?: cleanedUrl
        val normalized = draft.copy(
            id = resolvedId,
            alias = draft.alias.trim().ifEmpty { fallbackAlias },
            endpointUrl = cleanedUrl,
        )
        val currentList = freeTranslationServers.value.toMutableList()
        val existingIdx = currentList.indexOfFirst { it.id == resolvedId }
        if (existingIdx >= 0) {
            currentList[existingIdx] = normalized
        } else {
            currentList.add(normalized)
        }
        val updatedList = currentList.toList()
        val shouldActivate = isNew || lyricsEnhancementConfig.value.activeFreeServerId == resolvedId
        val nextActiveId = if (shouldActivate) resolvedId else lyricsEnhancementConfig.value.activeFreeServerId
        val nextEndpoint = if (nextActiveId == FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID) {
            ""
        } else {
            updatedList.firstOrNull { it.id == nextActiveId }?.endpointUrl.orEmpty()
        }
        persistFreeTranslationServers(updatedList, nextActiveId, nextEndpoint)
        freeTranslationServers.value = updatedList
        lyricsEnhancementConfig.update {
            it.copy(
                providerMode = if (shouldActivate) TranslationProviderMode.FREE else it.providerMode,
                activeFreeServerId = nextActiveId,
                freeCustomEndpoint = nextEndpoint,
            )
        }
        if (shouldActivate) {
            prefs.edit { putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.FREE.name) }
        }
        onSaved()
    }

    fun selectFreeTranslationServer(serverId: String) {
        val (resolvedId, resolvedEndpoint) = if (serverId == FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID) {
            FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID to ""
        } else {
            val target = freeTranslationServers.value.firstOrNull { it.id == serverId } ?: return
            target.id to target.endpointUrl
        }
        prefs.edit {
            putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.FREE.name)
            putString(PREF_LYRICS_ACTIVE_FREE_SERVER_ID, resolvedId)
            putString(PREF_LYRICS_FREE_ENDPOINT, resolvedEndpoint)
        }
        lyricsEnhancementConfig.update {
            it.copy(
                providerMode = TranslationProviderMode.FREE,
                activeFreeServerId = resolvedId,
                freeCustomEndpoint = resolvedEndpoint,
            )
        }
    }

    fun deleteFreeTranslationServer(serverId: String) {
        if (serverId == FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID) return
        val remaining = freeTranslationServers.value.filterNot { it.id == serverId }
        val wasActive = lyricsEnhancementConfig.value.activeFreeServerId == serverId
        val nextActiveId = if (wasActive) {
            FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID
        } else {
            lyricsEnhancementConfig.value.activeFreeServerId
        }
        val nextEndpoint = if (nextActiveId == FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID) {
            ""
        } else {
            remaining.firstOrNull { it.id == nextActiveId }?.endpointUrl.orEmpty()
        }
        persistFreeTranslationServers(remaining, nextActiveId, nextEndpoint)
        freeTranslationServers.value = remaining
        lyricsEnhancementConfig.update {
            it.copy(
                activeFreeServerId = nextActiveId,
                freeCustomEndpoint = nextEndpoint,
            )
        }
    }

    private fun persistFreeTranslationServers(
        servers: List<FreeTranslationServerProfile>,
        activeServerId: String,
        activeEndpoint: String,
    ) {
        val encoded = lyricsProvidersJson.encodeToString(
            ListSerializer(FreeTranslationServerProfile.serializer()),
            servers,
        )
        prefs.edit {
            putString(PREF_LYRICS_FREE_SERVERS, encoded)
            putString(PREF_LYRICS_ACTIVE_FREE_SERVER_ID, activeServerId)
            putString(PREF_LYRICS_FREE_ENDPOINT, activeEndpoint)
        }
    }

    private fun decodeFreeTranslationServers(raw: String?): List<FreeTranslationServerProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            lyricsProvidersJson.decodeFromString(
                ListSerializer(FreeTranslationServerProfile.serializer()),
                raw,
            )
        }.getOrDefault(emptyList())
    }

    suspend fun getTranslationProviderApiKey(profileId: String): String =
        withContext(AppDispatchers.backgroundWorker) {
            lyricsApiKeyVault.getProfileApiKey(profileId).orEmpty()
        }

    suspend fun testDraftFreeTranslationEndpoint(customEndpoint: String): Result<String> =
        withContext(Dispatchers.IO) {
            LyricsEnhancementCoordinator.getInstance(getApplication())
                .testDraftFreeEndpoint(customEndpoint)
        }

    suspend fun testDraftTranslationProvider(
        providerType: ByokProviderType,
        model: String,
        baseUrl: String,
        apiKey: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        LyricsEnhancementCoordinator.getInstance(getApplication())
            .testDraftByokProvider(
                providerType = providerType,
                model = model,
                baseUrl = baseUrl,
                apiKey = apiKey,
            )
    }

    fun saveTranslationProviderProfile(
        draft: TranslationProviderProfile,
        apiKey: String?,
        activateByok: Boolean = false,
        onError: (Throwable) -> Unit = {},
        onSaved: () -> Unit = {},
    ) {
        viewModelScope.launch {
            val result = withContext(AppDispatchers.backgroundWorker) {
                runCatching {
                    val isNew = draft.id.isBlank()
                    val resolvedId = if (isNew) java.util.UUID.randomUUID().toString() else draft.id
                    val resolvedModel = if (draft.providerType == ByokProviderType.DEEPL) {
                        ""
                    } else {
                        draft.model.trim().ifEmpty { draft.providerType.defaultModel }
                    }
                    val resolvedBaseUrl = draft.baseUrl.trim().ifEmpty { draft.providerType.defaultBaseUrl }
                    val resolvedAlias = draft.alias.trim().ifEmpty {
                        when (draft.providerType) {
                            ByokProviderType.GEMINI -> "Gemini"
                            ByokProviderType.OPENAI_COMPATIBLE -> "OpenAI"
                            ByokProviderType.DEEPL -> "DeepL"
                            ByokProviderType.OTHER -> getApplication<Application>().getString(
                                com.quandot.musicplayer.R.string.settings_lyrics_byok_other
                            )
                        }
                    }
                    val normalized = draft.copy(
                        id = resolvedId,
                        alias = resolvedAlias,
                        model = resolvedModel,
                        baseUrl = resolvedBaseUrl,
                    )
                    if (apiKey != null) {
                        lyricsApiKeyVault.saveProfileApiKey(resolvedId, apiKey)
                    }
                    val currentList = translationProviderProfiles.value.toMutableList()
                    val existingIdx = currentList.indexOfFirst { it.id == resolvedId }
                    if (existingIdx >= 0) {
                        currentList[existingIdx] = normalized
                    } else {
                        currentList.add(normalized)
                    }
                    val nextActiveId = lyricsEnhancementConfig.value.activeByokProfileId
                        ?.takeIf { id -> currentList.any { it.id == id } }
                        ?: resolvedId
                    persistTranslationProviderProfiles(currentList, nextActiveId)
                    if (activateByok) {
                        prefs.edit { putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.BYOK.name) }
                    }
                    val activeProfile = currentList.firstOrNull { it.id == nextActiveId } ?: normalized
                    val hasKey = lyricsApiKeyVault.hasProfileApiKey(activeProfile.id)
                    Triple(currentList.toList(), activeProfile, hasKey)
                }
            }
            result.onSuccess { (updatedList, activeProfile, hasKey) ->
                translationProviderProfiles.value = updatedList
                lyricsEnhancementConfig.update {
                    it.copy(
                        providerMode = if (activateByok) TranslationProviderMode.BYOK else it.providerMode,
                        byokProvider = activeProfile.providerType,
                        byokModel = activeProfile.model,
                        byokBaseUrl = activeProfile.baseUrl,
                        activeByokProfileId = activeProfile.id,
                        activeByokProfileName = activeProfile.alias,
                        hasByokApiKey = hasKey,
                    )
                }
                onSaved()
            }.onFailure(onError)
        }
    }

    fun selectTranslationProviderProfile(profileId: String) {
        val target = translationProviderProfiles.value.firstOrNull { it.id == profileId } ?: return
        viewModelScope.launch {
            val hasKey = withContext(AppDispatchers.backgroundWorker) {
                prefs.edit {
                    putString(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID, target.id)
                    putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.BYOK.name)
                    putString(PREF_LYRICS_BYOK_PROVIDER, target.providerType.name)
                    putString(PREF_LYRICS_BYOK_MODEL, target.model)
                    putString(PREF_LYRICS_BYOK_BASE_URL, target.baseUrl)
                }
                lyricsApiKeyVault.hasProfileApiKey(target.id)
            }
            lyricsEnhancementConfig.update {
                it.copy(
                    providerMode = TranslationProviderMode.BYOK,
                    byokProvider = target.providerType,
                    byokModel = target.model,
                    byokBaseUrl = target.baseUrl,
                    activeByokProfileId = target.id,
                    activeByokProfileName = target.alias,
                    hasByokApiKey = hasKey,
                )
            }
        }
    }

    fun deleteTranslationProviderProfile(profileId: String) {
        viewModelScope.launch {
            val (updatedList, nextActive, hasKey) = withContext(AppDispatchers.backgroundWorker) {
                lyricsApiKeyVault.deleteProfileApiKey(profileId)
                val remaining = translationProviderProfiles.value.filterNot { it.id == profileId }
                val next = if (lyricsEnhancementConfig.value.activeByokProfileId == profileId) {
                    remaining.firstOrNull()
                } else {
                    remaining.firstOrNull { it.id == lyricsEnhancementConfig.value.activeByokProfileId }
                        ?: remaining.firstOrNull()
                }
                persistTranslationProviderProfiles(remaining, next?.id)
                val nextHasKey = next?.let { lyricsApiKeyVault.hasProfileApiKey(it.id) } ?: false
                Triple(remaining, next, nextHasKey)
            }
            translationProviderProfiles.value = updatedList
            lyricsEnhancementConfig.update { cur ->
                if (nextActive != null) {
                    cur.copy(
                        byokProvider = nextActive.providerType,
                        byokModel = nextActive.model,
                        byokBaseUrl = nextActive.baseUrl,
                        activeByokProfileId = nextActive.id,
                        activeByokProfileName = nextActive.alias,
                        hasByokApiKey = hasKey,
                    )
                } else {
                    cur.copy(
                        providerMode = TranslationProviderMode.FREE,
                        activeByokProfileId = null,
                        activeByokProfileName = null,
                        hasByokApiKey = false,
                    )
                }
            }
        }
    }

    private fun persistTranslationProviderProfiles(
        profiles: List<TranslationProviderProfile>,
        activeProfileId: String?,
    ) {
        val encoded = lyricsProvidersJson.encodeToString(
            ListSerializer(TranslationProviderProfile.serializer()),
            profiles,
        )
        prefs.edit {
            putString(PREF_LYRICS_TRANSLATION_PROFILES, encoded)
            if (activeProfileId != null) {
                putString(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID, activeProfileId)
            } else {
                remove(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID)
            }
            if (profiles.isEmpty()) {
                putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.FREE.name)
            }
        }
    }

    private fun decodeTranslationProviderProfiles(raw: String?): List<TranslationProviderProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            lyricsProvidersJson.decodeFromString(
                ListSerializer(TranslationProviderProfile.serializer()),
                raw,
            )
        }.getOrDefault(emptyList())
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun updateSortOption(option: SortOption) {
        sortOption.value = option
        prefs.edit { putString(PREF_SORT_OPTION, option.name) }
    }

    // ═══ Playlists & Device File Deletion ═══
    /**
     * Permanently deletes [song] from device storage, invoking [onNeedPermission] if scoped
     * storage requires explicit user confirmation.
     */
    fun deleteSongFromDevice(
        song: Song,
        onNeedPermission: (IntentSender) -> Unit,
        onCompleted: (Boolean) -> Unit
    ) {
        viewModelScope.launch {
            try {
                val pendingSender = repository.deleteSongFromDevice(song)
                if (pendingSender != null) {
                    onNeedPermission(pendingSender)
                } else {
                    finalizeSongDeletion(song)
                    onCompleted(true)
                }
            } catch (e: Exception) {
                PDLog.e(PDLog.UI, "SONG_DELETE_ERR", "songId=${song.id} err=${e.message}", e)
                onCompleted(false)
            }
        }
    }

    /**
     * Removes [song] from the local database, in-memory library projections, active queue, and
     * playback history stats after storage deletion succeeds.
     */
    fun finalizeSongDeletion(song: Song) {
        lastSelfDeleteElapsedMs = SystemClock.elapsedRealtime()
        viewModelScope.launch {
            repository.removeSongFromLocalDb(song.id)
            withContext(Dispatchers.IO) {
                AlbumArtManager.getInstance(getApplication()).invalidateAlbumArt(
                    albumId = song.albumId,
                    albumName = song.album,
                    albumArtist = song.albumArtist.ifBlank { song.artist }
                )
            }

            val updatedSongs = _allSongs.value.filterNot { it.id == song.id }
            val projections = repository.extractLibraryProjections(updatedSongs)
            val byId = withContext(AppDispatchers.backgroundWorker) {
                AlbumArtManager.getInstance(getApplication()).indexLibrarySources(updatedSongs, projections.albums)
                updatedSongs.associateBy { it.id }
            }
            _songsByIdMap.value = byId
            _allSongs.value = updatedSongs
            _albums.value = projections.albums
            _artists.value = projections.artists
            _folders.value = projections.folders
            _genres.value = projections.genres
            _yearGroups.value = projections.yearGroups

            originalQueue.value = originalQueue.value.filterNot { it.id == song.id }
            val indicesToRemove = currentQueue.value.indices.filter { currentQueue.value[it].id == song.id }
            for (idx in indicesToRemove.asReversed()) {
                removeFromQueue(idx)
            }

            refreshPlaylists()
        }
    }

    fun refreshPlaylists() {
        viewModelScope.launch(coroutineExceptionHandler) {
            _playlists.value = repository.getAllPlaylists()
            favoriteSongIds.value = repository.getAllFavoriteSongIds()
            historyVersion.update { it + 1 }
            currentSong.value?.let { song ->
                isLiked.value = favoriteSongIds.value.contains(song.id)
            }
        }
    }

    fun toggleLike() {
        val song = currentSong.value ?: return
        viewModelScope.launch(coroutineExceptionHandler) {
            val isNowFavorite = repository.toggleFavorite(song.id)
            isLiked.value = isNowFavorite
            favoriteSongIds.value = repository.getAllFavoriteSongIds()
            _playlists.value = repository.getAllPlaylists()
        }
    }

    fun toggleLikeSong(song: Song) {
        viewModelScope.launch(coroutineExceptionHandler) {
            val isNowFavorite = repository.toggleFavorite(song.id)
            if (currentSong.value?.id == song.id) {
                isLiked.value = isNowFavorite
            }
            favoriteSongIds.value = repository.getAllFavoriteSongIds()
            _playlists.value = repository.getAllPlaylists()
        }
    }

    fun createPlaylist(name: String, onCreated: ((Long) -> Unit)? = null) {
        viewModelScope.launch(coroutineExceptionHandler) {
            val newId = repository.createPlaylist(name)
            if (newId > 0) {
                _playlists.value = repository.getAllPlaylists()
                onCreated?.invoke(newId)
            }
        }
    }

    fun createPlaylistWithSongs(name: String, songs: List<Song>, onCreated: ((Long) -> Unit)? = null) {
        viewModelScope.launch(coroutineExceptionHandler) {
            val newId = repository.createPlaylist(name)
            if (newId > 0) {
                val distinctIds = songs.asSequence().map { it.id }.distinct().toList()
                if (distinctIds.isNotEmpty()) {
                    repository.addSongsToPlaylist(newId, distinctIds)
                }
                _playlists.value = repository.getAllPlaylists()
                onCreated?.invoke(newId)
            }
        }
    }

    fun deletePlaylist(playlistId: Long) {
        if (playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID || playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) return
        viewModelScope.launch(coroutineExceptionHandler) {
            if (repository.deletePlaylist(playlistId)) {
                _playlists.value = repository.getAllPlaylists()
            }
        }
    }

    fun renamePlaylist(playlistId: Long, newName: String) {
        if (playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID || playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) return
        viewModelScope.launch(coroutineExceptionHandler) {
            if (repository.renamePlaylist(playlistId, newName)) {
                _playlists.value = repository.getAllPlaylists()
            }
        }
    }

    fun addSongToPlaylist(playlistId: Long, songId: Long) {
        if (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) return
        viewModelScope.launch(coroutineExceptionHandler) {
            if (repository.addSongToPlaylist(playlistId, songId)) {
                _playlists.value = repository.getAllPlaylists()
                if (playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) {
                    favoriteSongIds.value = repository.getAllFavoriteSongIds()
                    if (currentSong.value?.id == songId) {
                        isLiked.value = true
                    }
                }
            }
        }
    }

    fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        viewModelScope.launch(coroutineExceptionHandler) {
            if (repository.removeSongFromPlaylist(playlistId, songId)) {
                _playlists.value = repository.getAllPlaylists()
                if (playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID) {
                    historyVersion.update { it + 1 }
                } else if (playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID) {
                    favoriteSongIds.value = repository.getAllFavoriteSongIds()
                    if (currentSong.value?.id == songId) {
                        isLiked.value = false
                    }
                }
            }
        }
    }

    fun clearPlaybackHistory() {
        viewModelScope.launch(coroutineExceptionHandler) {
            if (repository.clearPlaybackHistory()) {
                synchronized(knownHistorySongIdsLock) {
                    knownHistorySongIds?.clear()
                }
                _playlists.value = repository.getAllPlaylists()
                historyVersion.update { it + 1 }
            }
        }
    }

    fun removeSongFromPlaybackHistory(songId: Long) {
        viewModelScope.launch(coroutineExceptionHandler) {
            if (repository.removeSongFromPlaybackHistory(songId)) {
                synchronized(knownHistorySongIdsLock) {
                    knownHistorySongIds?.remove(songId)
                }
                _playlists.value = repository.getAllPlaylists()
                historyVersion.update { it + 1 }
            }
        }
    }

    suspend fun getSongsForPlaylist(playlistId: Long): List<Song> {
        val ids = repository.getPlaylistSongIds(playlistId)
        val songMap = _songsByIdMap.value
        return withContext(AppDispatchers.backgroundWorker) {
            val resolvedMap = songMap.ifEmpty { _allSongs.value.associateBy { it.id } }
            ids.mapNotNull { resolvedMap[it] }
        }
    }

    // ═══ USB DAC & DSP Preferences ═══
    fun setUsbDirectEnabled(enabled: Boolean) {
        UsbDacManager.init(getApplication())
        UsbDacManager.setDirectEnabled(enabled)
    }

    fun requestUsbDacPermission() {
        UsbDacManager.init(getApplication())
        UsbDacManager.requestPermissionForCurrentDevice()
    }

    fun setUsbWarmUpMs(ms: Int) {
        UsbDacManager.init(getApplication())
        UsbDacManager.setWarmUpMs(ms)
    }

    fun setUsbIdleTimeoutSec(sec: Int) {
        UsbDacManager.init(getApplication())
        UsbDacManager.setIdleTimeoutSec(sec)
    }

    fun setUsbMaxVolumeSteps(steps: Int) {
        UsbDacManager.init(getApplication())
        UsbDacManager.setMaxVolumeSteps(steps)
    }

    fun setUsbKeepAliveAudioEnabled(enabled: Boolean) {
        UsbDacManager.init(getApplication())
        UsbDacManager.setKeepAliveAudioEnabled(enabled)
    }

    fun setUsbDsdMode(mode: Int) {
        UsbDacManager.init(getApplication())
        UsbDacManager.setDsdMode(mode)
    }

    fun setUsbDsdGainCompensationDb(gainDb: Float) {
        UsbDacManager.init(getApplication())
        UsbDacManager.setDsdGainCompensationDb(gainDb)
    }

    fun setUsbDitherEnabled(enabled: Boolean) {
        UsbDacManager.init(getApplication())
        UsbDacManager.setDitherEnabled(enabled)
    }

    fun setUsbResamplerQuality(quality: Int) {
        UsbDacManager.init(getApplication())
        UsbDacManager.setResamplerQuality(quality)
    }

    fun refreshUsbDacTelemetry() {
        viewModelScope.launch(AppDispatchers.backgroundWorker) {
            UsbDacManager.refreshStreamTelemetry()
        }
    }

    // ═══ Backup & Restore ═══
    suspend fun buildBackupJsonString(): String = withContext(Dispatchers.IO) {
        val appCtx = getApplication<Application>()
        val root = JSONObject()
        root.put("version", BACKUP_PAYLOAD_VERSION)
        root.put("createdAt", System.currentTimeMillis())

        val usbState = UsbDacManager.state.value
        val settingsObj = JSONObject().apply {
            put(PREF_THEME_MODE, themeMode.value)
            put(PREF_DYNAMIC_COLOR, dynamicColor.value)
            put(PREF_SONG_DYNAMIC_COLOR, songDynamicColor.value)
            put(PREF_AMOLED_MODE, amoledMode.value)
            put(PREF_NOW_PLAYING_STYLE, nowPlayingStyle.value.name)
            put(PREF_NOW_PLAYING_BLEND_STYLE, nowPlayingBlendStyle.value.name)
            put(PREF_NOW_PLAYING_SEEKBAR_STYLE, nowPlayingSeekbarStyle.value.name)
            put(PREF_NOW_PLAYING_SHOW_TRACK_BADGES, nowPlayingShowTrackBadges.value)
            put(PREF_NOW_PLAYING_AUDIO_REACTIVE_BG, nowPlayingAudioReactiveBg.value)
            put(PREF_APP_WALLPAPER_ENABLED, _appWallpaperState.value.enabled)
            put(PREF_APP_WALLPAPER_TRANSPARENCY, _appWallpaperState.value.transparency.toDouble())
            put(PREF_SAVED_GRID_VIEW, isLibraryGridView.value)
            put(PREF_MIN_AUDIO_DURATION_SEC, minAudioDurationSec.value)
            put(PREF_CUSTOM_SCAN_FOLDERS, JSONArray().apply { customScanFolders.value.forEach(::put) })
            put(PREF_SAF_SCAN_URIS, JSONArray().apply { safScanUris.value.forEach(::put) })
            put(PREF_AUTO_PLAY_HEADSET, autoPlayOnHeadset.value)
            put(PREF_KEEP_SCREEN_ON_PLAYER, keepScreenOnInPlayer.value)
            put(PREF_REPEAT_MODE, repeatMode.value)
            put(PREF_IS_SHUFFLE, isShuffle.value)
            put(PREF_QUEUE_SOURCE, queueSource.value)
            put(PREF_LYRICS_FONT_SIZE, lyricsFontSize.value)
            put(PREF_LYRICS_ALIGNMENT, lyricsAlignment.value)
            put(PREF_LYRICS_AUTO_SCROLL, lyricsAutoScroll.value)
            put(PREF_LYRICS_AUTO_OPEN_LANDSCAPE, lyricsAutoOpenLandscape.value)
            put(PREF_LYRICS_DELAY_NORMAL_MS, lyricsDelayNormalMs.value)
            put(PREF_LYRICS_DELAY_BLUETOOTH_MS, lyricsDelayBluetoothMs.value)
            put(PREF_LYRICS_DELAY_BIT_PERFECT_MS, lyricsDelayBitPerfectMs.value)
            put(PREF_SONG_LYRICS_DELAYS, encodeSongLyricsDelays(songLyricsDelays.value))
            put(PREF_LYRICS_AUTO_DOWNLOAD, lyricsAutoDownload.value)
            put(PREF_LYRICS_PREFER_ONLINE, lyricsPreferOnline.value)
            put(PREF_LYRICS_WIFI_ONLY, lyricsWifiOnly.value)
            put(
                PREF_LYRICS_PROVIDERS,
                lyricsProvidersJson.encodeToString(
                    ListSerializer(LyricsProviderConfig.serializer()),
                    lyricsProviders.value
                )
            )
            put(PREF_SORT_OPTION, sortOption.value.name)
            put(PREF_DEBUG_LOGGING_ENABLED, AppLogManager.isEnabled())
            put(
                PREF_SKIPPED_VERSION_CODE,
                SharedPrefsUpdatePreferencesStore(appCtx).getSkippedVersionCode()
            )
            put("usb_dac_direct_enabled", usbState.directEnabled)
            put("usb_dac_warmup_ms", usbState.warmUpMs)
            put("usb_dac_idle_timeout_sec", usbState.idleTimeoutSec)
            put("usb_dac_max_volume_steps", usbState.maxVolumeSteps)
            put("usb_dac_keep_alive_audio", usbState.keepAliveAudioEnabled)
            put("usb_dac_dsd_mode", usbState.dsdMode)
            put("usb_dac_dsd_gain_db", usbState.dsdGainCompensationDb.toDouble())
            put("usb_dac_dither_enabled", usbState.ditherEnabled)
            put("usb_dac_resampler_quality", usbState.resamplerQuality)
            put("webdav_cache_auto_clean", webDavOfflineCache.autoCleanEnabled.value)
            put("webdav_cache_max_mb", webDavOfflineCache.maxCacheSizeMb.value)
        }
        root.put("settings", settingsObj)

        val exportedAccounts = webDavAccountRepo.exportAccountsWithPasswords().map { (acc, pwd) ->
            BackupWebDavAccount(
                id = acc.id,
                alias = acc.alias,
                serverUrl = acc.serverUrl,
                basePath = acc.basePath,
                username = acc.username,
                password = pwd,
                allowSelfSignedSsl = acc.allowSelfSignedSsl,
                timeoutSeconds = acc.timeoutSeconds,
                scanFolders = acc.scanFolders,
                enabled = acc.enabled,
                createdAt = acc.createdAt,
                lastSyncedAt = acc.lastSyncedAt,
            )
        }
        val webDavObj = JSONObject().apply {
            put("cacheAutoClean", webDavOfflineCache.autoCleanEnabled.value)
            put("cacheMaxMb", webDavOfflineCache.maxCacheSizeMb.value)
            put("accounts", JSONArray(BackupEnvelopeCodec.encodeWebDavAccounts(exportedAccounts)))
        }
        root.put("webdav", webDavObj)

        val wallpaperBytes = AppWallpaperStorage.readSavedBytes(_appWallpaperState.value.filePath)
        if (wallpaperBytes != null) {
            root.put(
                "wallpaper",
                JSONObject().apply {
                    put("dataBase64", Base64.getEncoder().encodeToString(wallpaperBytes))
                }
            )
        }

        root.put("libraryData", repository.exportUserDataJson())
        BackupEnvelopeCodec.encodeEncryptedV2(root.toString())
    }

    suspend fun restoreFromBackupDetailed(rawContent: String): BackupRestoreResult {
        val appCtx = getApplication<Application>()
        val (decodedPayload, root) = withContext(Dispatchers.Default) {
            val decoded = BackupEnvelopeCodec.decodeBackupPayload(rawContent)
            val jsonText = when (decoded) {
                is DecodedBackupPayload.EncryptedV2 -> decoded.innerJson
                is DecodedBackupPayload.LegacyPlaintext -> decoded.rawJson
            }
            decoded to JSONObject(jsonText)
        }

        // 1. Restore WebDAV accounts & cache configuration before library import so WebDAV tracks can link cleanly
        var accountIdRemap = emptyMap<String, String>()
        var restoredWebDavIds = emptySet<String>()
        root.optJSONObject("webdav")?.let { webDavObj ->
            if (webDavObj.has("cacheAutoClean")) {
                webDavOfflineCache.setAutoCleanEnabled(webDavObj.optBoolean("cacheAutoClean", true))
            }
            if (webDavObj.has("cacheMaxMb")) {
                webDavOfflineCache.setMaxCacheSizeMb(webDavObj.optInt("cacheMaxMb", 1024))
            }
            val accountsArr = webDavObj.optJSONArray("accounts")
            if (accountsArr != null && accountsArr.length() > 0) {
                val parsedAccounts = BackupEnvelopeCodec.decodeWebDavAccounts(accountsArr.toString())
                if (parsedAccounts.isNotEmpty()) {
                    val entries = parsedAccounts.map { entry ->
                        WebDavAccount(
                            id = entry.id,
                            alias = entry.alias,
                            serverUrl = entry.serverUrl,
                            basePath = entry.basePath,
                            username = entry.username,
                            allowSelfSignedSsl = entry.allowSelfSignedSsl,
                            timeoutSeconds = entry.timeoutSeconds,
                            scanFolders = entry.scanFolders,
                            enabled = entry.enabled,
                            createdAt = entry.createdAt,
                            lastSyncedAt = entry.lastSyncedAt,
                        ) to entry.password
                    }
                    accountIdRemap = withContext(Dispatchers.IO) {
                        webDavAccountRepo.restoreAccountsFromBackup(entries).also { remap ->
                            remap.values.toSet().forEach { resolvedId ->
                                WebDavHttpClientFactory.getInstance().invalidateAccount(resolvedId)
                                webDavClient.invalidateDirectoryCache(resolvedId)
                            }
                        }
                    }
                    restoredWebDavIds = accountIdRemap.values.toSet()
                }
            }
        }

        // 2. Restore custom wallpaper binary before DataStore settings commit so UI updates immediately
        val restoredWallpaper = root.optJSONObject("wallpaper")
            ?.optString("dataBase64", "")
            ?.takeIf { it.isNotBlank() }
            ?.let { encoded ->
                withContext(Dispatchers.IO) {
                    runCatching { Base64.getDecoder().decode(encoded) }
                        .getOrNull()
                        ?.let { bytes -> AppWallpaperStorage.saveFromBytes(appCtx, bytes) }
                }
            }

        // 3. Restore settings (supports both v1 and v2 keys)
        root.optJSONObject("settings")?.let { settingsObj ->
            restoreSettingsFromBackupJson(
                appCtx = appCtx,
                settingsObj = settingsObj,
                restoredWallpaperPath = restoredWallpaper?.first,
            )
        } ?: restoredWallpaper?.let { wallpaper ->
            settingsPreferencesRepository.restoreSettings(appWallpaperPath = wallpaper.first)
        }
        restoredWallpaper?.let { wallpaper ->
            _appWallpaperState.update { state ->
                state.copy(
                    filePath = wallpaper.first,
                    bitmap = wallpaper.second.asImageBitmap(),
                )
            }
        }

        // 4. Restore playlists, favorites, history & referenced WebDAV track metadata
        val libraryObj = root.optJSONObject("libraryData") ?: root
        val importResult = repository.importUserDataJsonWithStats(
            data = libraryObj,
            webDavAccountIdRemap = accountIdRemap,
            validRestoredWebDavAccountIds = restoredWebDavIds,
        )
        if (importResult.seededWebDavTracksCount > 0) {
            refreshLibraryFromDbCache()
        }
        refreshPlaylists()
        historyVersion.value++

        // Kick off background sync for restored WebDAV accounts that already have scan folders
        if (restoredWebDavIds.isNotEmpty()) {
            webDavAccountRepo.accounts.value
                .filter { it.id in restoredWebDavIds && it.enabled && it.scanFolders.isNotEmpty() }
                .forEach { acc -> syncWebDavAccount(acc.id) }
        }

        return BackupRestoreResult(
            playlistsCount = importResult.playlistsCount,
            favoritesCount = importResult.favoritesCount,
            historyCount = importResult.historyCount,
            webDavAccountsCount = restoredWebDavIds.size,
            wallpaperRestored = restoredWallpaper != null,
            wasEncrypted = decodedPayload is DecodedBackupPayload.EncryptedV2,
        )
    }

    private suspend fun restoreSettingsFromBackupJson(
        appCtx: Application,
        settingsObj: JSONObject,
        restoredWallpaperPath: String? = null,
    ) {
        val prefsEditor = prefs.edit()
        var hasPrefsChanges = false
        var needsLibraryRescan = false
        var clearLyricsNegativeCache = false

        if (settingsObj.has(PREF_THEME_MODE)) {
            val mode = settingsObj.optString(PREF_THEME_MODE, DEFAULT_THEME_MODE)
            themeMode.value = mode
            prefsEditor.putString(PREF_THEME_MODE, mode)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_DYNAMIC_COLOR)) {
            val enabled = settingsObj.optBoolean(PREF_DYNAMIC_COLOR, true)
            dynamicColor.value = enabled
            prefsEditor.putBoolean(PREF_DYNAMIC_COLOR, enabled)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_SONG_DYNAMIC_COLOR)) {
            val enabled = settingsObj.optBoolean(PREF_SONG_DYNAMIC_COLOR, true)
            songDynamicColor.value = enabled
            prefsEditor.putBoolean(PREF_SONG_DYNAMIC_COLOR, enabled)
            if (!enabled) _songSeedColorArgb.value = null
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_AMOLED_MODE)) {
            val enabled = settingsObj.optBoolean(PREF_AMOLED_MODE, false)
            amoledMode.value = enabled
            prefsEditor.putBoolean(PREF_AMOLED_MODE, enabled)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_SAVED_GRID_VIEW)) {
            val isGrid = settingsObj.optBoolean(PREF_SAVED_GRID_VIEW, false)
            isLibraryGridView.value = isGrid
            prefsEditor.putBoolean(PREF_SAVED_GRID_VIEW, isGrid)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_MIN_AUDIO_DURATION_SEC)) {
            val restoredSec = settingsObj.optInt(PREF_MIN_AUDIO_DURATION_SEC, DEFAULT_MIN_DURATION_SEC).coerceAtLeast(0)
            if (restoredSec != minAudioDurationSec.value) {
                minAudioDurationSec.value = restoredSec
                prefsEditor
                    .putInt(PREF_MIN_AUDIO_DURATION_SEC, restoredSec)
                    .putBoolean(PREF_FILTER_SHORT_AUDIO, restoredSec > 0)
                hasPrefsChanges = true
                needsLibraryRescan = true
            }
        }
        val restoredCustomFolders = settingsObj.optJSONArray(PREF_CUSTOM_SCAN_FOLDERS)
            ?.takeIf { settingsObj.has(PREF_CUSTOM_SCAN_FOLDERS) }
            ?.let(::parseNormalizedFolderSet)
        val restoredSafUris = settingsObj.optJSONArray(PREF_SAF_SCAN_URIS)
            ?.takeIf { settingsObj.has(PREF_SAF_SCAN_URIS) }
            ?.let(::parseUriStringSet)
        if (restoredSafUris != null && restoredSafUris != safScanUris.value) {
            safScanUris.value = restoredSafUris
            prefsEditor.putStringSet(PREF_SAF_SCAN_URIS, HashSet(restoredSafUris))
            hasPrefsChanges = true
            needsLibraryRescan = true
        }
        // Promote SAF tree URIs to resolved filesystem paths when transferring devices so All Files scans keep working
        val mergedCustomFolders = LinkedHashSet<String>(restoredCustomFolders ?: customScanFolders.value)
        restoredSafUris?.forEach { uriStr ->
            val resolved = runCatching { resolveDocumentTreeToFilePath(uriStr.toUri()) }
                .getOrNull()
                ?.replace('\\', '/')
                ?.trimEnd('/')
            if (!resolved.isNullOrBlank() && mergedCustomFolders.none { it.equals(resolved, ignoreCase = true) }) {
                mergedCustomFolders.add(resolved)
            }
        }
        if ((restoredCustomFolders != null || restoredSafUris != null) && mergedCustomFolders != customScanFolders.value) {
            customScanFolders.value = mergedCustomFolders
            prefsEditor.putStringSet(PREF_CUSTOM_SCAN_FOLDERS, HashSet(mergedCustomFolders))
            hasPrefsChanges = true
            needsLibraryRescan = true
        }
        if (settingsObj.has(PREF_AUTO_PLAY_HEADSET)) {
            val enabled = settingsObj.optBoolean(PREF_AUTO_PLAY_HEADSET, false)
            autoPlayOnHeadset.value = enabled
            prefsEditor.putBoolean(PREF_AUTO_PLAY_HEADSET, enabled)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_KEEP_SCREEN_ON_PLAYER)) {
            val enabled = settingsObj.optBoolean(PREF_KEEP_SCREEN_ON_PLAYER, false)
            keepScreenOnInPlayer.value = enabled
            prefsEditor.putBoolean(PREF_KEEP_SCREEN_ON_PLAYER, enabled)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_REPEAT_MODE)) {
            val mode = settingsObj.optInt(PREF_REPEAT_MODE, Player.REPEAT_MODE_OFF).let { raw ->
                when (raw) {
                    Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL -> raw
                    else -> Player.REPEAT_MODE_OFF
                }
            }
            repeatMode.value = mode
            prefsEditor.putInt(PREF_REPEAT_MODE, mode)
            mediaController?.repeatMode = mode
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_IS_SHUFFLE)) {
            val enabled = settingsObj.optBoolean(PREF_IS_SHUFFLE, false)
            isShuffle.value = enabled
            prefsEditor.putBoolean(PREF_IS_SHUFFLE, enabled)
            PlaybackService.setPhysicalShuffleState(enabled)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_QUEUE_SOURCE)) {
            val src = settingsObj.optString(PREF_QUEUE_SOURCE, DEFAULT_QUEUE_SOURCE)
                .ifBlank { DEFAULT_QUEUE_SOURCE }
            queueSource.value = src
            prefsEditor.putString(PREF_QUEUE_SOURCE, src)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_LYRICS_FONT_SIZE)) {
            val size = settingsObj.optString(PREF_LYRICS_FONT_SIZE, DEFAULT_LYRICS_FONT_SIZE)
            lyricsFontSize.value = size
            prefsEditor.putString(PREF_LYRICS_FONT_SIZE, size)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_LYRICS_ALIGNMENT)) {
            val alignment = settingsObj.optString(PREF_LYRICS_ALIGNMENT, DEFAULT_LYRICS_ALIGNMENT)
            lyricsAlignment.value = alignment
            prefsEditor.putString(PREF_LYRICS_ALIGNMENT, alignment)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_LYRICS_AUTO_SCROLL)) {
            val enabled = settingsObj.optBoolean(PREF_LYRICS_AUTO_SCROLL, true)
            lyricsAutoScroll.value = enabled
            prefsEditor.putBoolean(PREF_LYRICS_AUTO_SCROLL, enabled)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_LYRICS_AUTO_OPEN_LANDSCAPE)) {
            val enabled = settingsObj.optBoolean(PREF_LYRICS_AUTO_OPEN_LANDSCAPE, true)
            lyricsAutoOpenLandscape.value = enabled
            prefsEditor.putBoolean(PREF_LYRICS_AUTO_OPEN_LANDSCAPE, enabled)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_LYRICS_DELAY_NORMAL_MS)) {
            val clamped = settingsObj.optInt(PREF_LYRICS_DELAY_NORMAL_MS, 0).coerceIn(-2000, 2000)
            lyricsDelayNormalMs.value = clamped
            prefsEditor.putInt(PREF_LYRICS_DELAY_NORMAL_MS, clamped)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_LYRICS_DELAY_BLUETOOTH_MS)) {
            val clamped = settingsObj.optInt(PREF_LYRICS_DELAY_BLUETOOTH_MS, 0).coerceIn(-2000, 2000)
            lyricsDelayBluetoothMs.value = clamped
            prefsEditor.putInt(PREF_LYRICS_DELAY_BLUETOOTH_MS, clamped)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_LYRICS_DELAY_BIT_PERFECT_MS)) {
            val clamped = settingsObj.optInt(PREF_LYRICS_DELAY_BIT_PERFECT_MS, 0).coerceIn(-2000, 2000)
            lyricsDelayBitPerfectMs.value = clamped
            prefsEditor.putInt(PREF_LYRICS_DELAY_BIT_PERFECT_MS, clamped)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_SONG_LYRICS_DELAYS)) {
            val decodedDelays = decodeSongLyricsDelays(settingsObj.optString(PREF_SONG_LYRICS_DELAYS, ""))
            songLyricsDelays.value = decodedDelays
            prefsEditor.putString(PREF_SONG_LYRICS_DELAYS, encodeSongLyricsDelays(decodedDelays))
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_LYRICS_AUTO_DOWNLOAD)) {
            val enabled = settingsObj.optBoolean(PREF_LYRICS_AUTO_DOWNLOAD, true)
            lyricsAutoDownload.value = enabled
            prefsEditor.putBoolean(PREF_LYRICS_AUTO_DOWNLOAD, enabled)
            if (!enabled) {
                lyricsPreferOnline.value = false
                prefsEditor.putBoolean(PREF_LYRICS_PREFER_ONLINE, false)
            }
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_LYRICS_PREFER_ONLINE)) {
            val enabled = settingsObj.optBoolean(PREF_LYRICS_PREFER_ONLINE, false) && lyricsAutoDownload.value
            lyricsPreferOnline.value = enabled
            prefsEditor.putBoolean(PREF_LYRICS_PREFER_ONLINE, enabled)
            hasPrefsChanges = true
            clearLyricsNegativeCache = true
        }
        if (settingsObj.has(PREF_LYRICS_WIFI_ONLY)) {
            val enabled = settingsObj.optBoolean(PREF_LYRICS_WIFI_ONLY, false)
            lyricsWifiOnly.value = enabled
            prefsEditor.putBoolean(PREF_LYRICS_WIFI_ONLY, enabled)
            hasPrefsChanges = true
        }
        if (settingsObj.has(PREF_LYRICS_PROVIDERS)) {
            val normalized = ensureBuiltInProvidersPresent(
                decodeLyricsProviders(settingsObj.optString(PREF_LYRICS_PROVIDERS, ""))
            )
            lyricsProviders.value = normalized
            val encoded = lyricsProvidersJson.encodeToString(
                ListSerializer(LyricsProviderConfig.serializer()),
                normalized
            )
            prefsEditor.putString(PREF_LYRICS_PROVIDERS, encoded)
            hasPrefsChanges = true
            clearLyricsNegativeCache = true
        }
        if (settingsObj.has(PREF_SORT_OPTION)) {
            runCatching { SortOption.valueOf(settingsObj.optString(PREF_SORT_OPTION)) }
                .getOrNull()
                ?.let { restoredSort ->
                    sortOption.value = restoredSort
                    prefsEditor.putString(PREF_SORT_OPTION, restoredSort.name)
                    hasPrefsChanges = true
                }
        }
        if (hasPrefsChanges) {
            prefsEditor.apply()
        }
        if (settingsObj.has(PREF_DEBUG_LOGGING_ENABLED)) {
            AppLogManager.setEnabled(settingsObj.optBoolean(PREF_DEBUG_LOGGING_ENABLED, false))
        }
        if (settingsObj.has(PREF_SKIPPED_VERSION_CODE)) {
            val skippedCode = settingsObj.optInt(
                PREF_SKIPPED_VERSION_CODE,
                SharedPrefsUpdatePreferencesStore.NO_SKIPPED_VERSION
            )
            SharedPrefsUpdatePreferencesStore(appCtx).setSkippedVersionCode(skippedCode)
        }
        if (settingsObj.has("webdav_cache_auto_clean")) {
            webDavOfflineCache.setAutoCleanEnabled(settingsObj.optBoolean("webdav_cache_auto_clean", true))
        }
        if (settingsObj.has("webdav_cache_max_mb")) {
            webDavOfflineCache.setMaxCacheSizeMb(settingsObj.optInt("webdav_cache_max_mb", 1024))
        }

        val restoredNowPlayingStyle = if (settingsObj.has(PREF_NOW_PLAYING_STYLE)) {
            NowPlayingStyle.fromStoredValue(
                settingsObj.optString(PREF_NOW_PLAYING_STYLE, NowPlayingStyle.MODERN.name)
            )
        } else null
        val restoredBlendStyle = if (settingsObj.has(PREF_NOW_PLAYING_BLEND_STYLE)) {
            NowPlayingBlendStyle.fromStoredValue(
                settingsObj.optString(PREF_NOW_PLAYING_BLEND_STYLE, NowPlayingBlendStyle.LINEAR.name)
            )
        } else null
        val restoredSeekbarStyle = if (settingsObj.has(PREF_NOW_PLAYING_SEEKBAR_STYLE)) {
            NowPlayingSeekbarStyle.fromStoredValue(
                settingsObj.optString(PREF_NOW_PLAYING_SEEKBAR_STYLE, NowPlayingSeekbarStyle.WAVY.name)
            )
        } else null
        val restoredShowTrackBadges = if (settingsObj.has(PREF_NOW_PLAYING_SHOW_TRACK_BADGES)) {
            settingsObj.optBoolean(PREF_NOW_PLAYING_SHOW_TRACK_BADGES, true)
        } else null
        val restoredAudioReactiveBg = if (settingsObj.has(PREF_NOW_PLAYING_AUDIO_REACTIVE_BG)) {
            settingsObj.optBoolean(PREF_NOW_PLAYING_AUDIO_REACTIVE_BG, true)
        } else null
        val restoredWallpaperEnabled = if (settingsObj.has(PREF_APP_WALLPAPER_ENABLED)) {
            settingsObj.optBoolean(PREF_APP_WALLPAPER_ENABLED, false)
        } else null
        val restoredWallpaperTransparency = if (settingsObj.has(PREF_APP_WALLPAPER_TRANSPARENCY)) {
            settingsObj.optDouble(
                PREF_APP_WALLPAPER_TRANSPARENCY,
                SettingsPreferencesRepository.DEFAULT_APP_WALLPAPER_TRANSPARENCY.toDouble()
            ).toFloat().coerceIn(0f, 1f)
        } else null

        val hasDataStoreUpdates = restoredNowPlayingStyle != null ||
            restoredBlendStyle != null ||
            restoredSeekbarStyle != null ||
            restoredShowTrackBadges != null ||
            restoredAudioReactiveBg != null ||
            restoredWallpaperPath != null ||
            restoredWallpaperEnabled != null ||
            restoredWallpaperTransparency != null
        if (hasDataStoreUpdates) {
            settingsPreferencesRepository.restoreSettings(
                nowPlayingStyle = restoredNowPlayingStyle,
                nowPlayingBlendStyle = restoredBlendStyle,
                nowPlayingSeekbarStyle = restoredSeekbarStyle,
                nowPlayingShowTrackBadges = restoredShowTrackBadges,
                nowPlayingAudioReactiveBg = restoredAudioReactiveBg,
                appWallpaperPath = restoredWallpaperPath,
                appWallpaperEnabled = restoredWallpaperEnabled,
                appWallpaperTransparency = restoredWallpaperTransparency,
            )
        }
        restoredAudioReactiveBg?.let { PlaybackService.setAudioReactiveBackgroundEnabled(it) }
        if (restoredWallpaperEnabled != null || restoredWallpaperTransparency != null) {
            _appWallpaperState.update { state ->
                state.copy(
                    enabled = restoredWallpaperEnabled ?: state.enabled,
                    transparency = restoredWallpaperTransparency ?: state.transparency,
                )
            }
        }
        restoredNowPlayingStyle?.let { style ->
            currentSong.value?.let { activeSong ->
                val targetBucket = if (style == NowPlayingStyle.MODERN) {
                    ArtResolutionBucket.ULTRA_RES
                } else {
                    ArtResolutionBucket.HIGH_RES
                }
                AlbumArtManager.getInstance(appCtx).preload(
                    activeSong.toAlbumArtRequest(),
                    targetBucket
                )
            }
        }

        if (clearLyricsNegativeCache) {
            viewModelScope.launch {
                withContext(AppDispatchers.backgroundWorker) {
                    LyricsRepository.getInstance(appCtx).clearNegativeNotFoundCache()
                }
                lyricsCacheVersion.value++
            }
        }
        if (needsLibraryRescan) {
            loadMusic(forceRescan = true)
        }

        UsbDacManager.init(appCtx)
        if (settingsObj.has("usb_dac_direct_enabled")) {
            UsbDacManager.setDirectEnabled(settingsObj.optBoolean("usb_dac_direct_enabled", true))
        }
        if (settingsObj.has("usb_dac_warmup_ms")) {
            UsbDacManager.setWarmUpMs(settingsObj.optInt("usb_dac_warmup_ms", UsbDacManager.DEFAULT_WARMUP_MS))
        }
        if (settingsObj.has("usb_dac_idle_timeout_sec")) {
            UsbDacManager.setIdleTimeoutSec(
                settingsObj.optInt("usb_dac_idle_timeout_sec", UsbDacManager.DEFAULT_IDLE_TIMEOUT_SEC)
            )
        }
        if (settingsObj.has("usb_dac_max_volume_steps")) {
            UsbDacManager.setMaxVolumeSteps(settingsObj.optInt("usb_dac_max_volume_steps", UsbDacManager.DEFAULT_VOLUME_STEPS))
        }
        if (settingsObj.has("usb_dac_keep_alive_audio")) {
            UsbDacManager.setKeepAliveAudioEnabled(settingsObj.optBoolean("usb_dac_keep_alive_audio", false))
        }
        if (settingsObj.has("usb_dac_dsd_mode")) {
            UsbDacManager.setDsdMode(settingsObj.optInt("usb_dac_dsd_mode", UsbDacNative.DSD_MODE_AUTO))
        }
        if (settingsObj.has("usb_dac_dsd_gain_db")) {
            UsbDacManager.setDsdGainCompensationDb(settingsObj.optDouble("usb_dac_dsd_gain_db", 6.0).toFloat())
        }
        if (settingsObj.has("usb_dac_dither_enabled")) {
            UsbDacManager.setDitherEnabled(settingsObj.optBoolean("usb_dac_dither_enabled", true))
        }
        if (settingsObj.has("usb_dac_resampler_quality")) {
            UsbDacManager.setResamplerQuality(
                settingsObj.optInt("usb_dac_resampler_quality", UsbDacNative.RESAMPLER_QUALITY_HIGH)
            )
        }
    }

    private fun parseNormalizedFolderSet(arr: JSONArray): Set<String> {
        val set = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val path = arr.optString(i, "").replace('\\', '/').trimEnd('/')
            if (path.isNotBlank()) set.add(path)
        }
        return set
    }

    private fun parseUriStringSet(arr: JSONArray): Set<String> {
        val set = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val raw = arr.optString(i, "").trim()
            if (raw.isNotBlank()) set.add(raw)
        }
        return set
    }

    // ═══ MediaItem Conversion & Progress Tracking ═══
    private fun Song.toMediaItem(): MediaItem = buildPlaybackMediaItem(this)

    fun setUiVisible(visible: Boolean) {
        val alreadyMatches = (isUiVisible == visible)
        isUiVisible = visible
        if (visible) {
            if (alreadyMatches && progressJob?.isActive == true) return
            mediaController?.let { controller ->
                val pos = resolveAccuratePositionMs(controller)
                val dur = controller.duration.takeIf { it > 0L }
                    ?: currentDuration.value.coerceAtLeast(1L)
                currentPosition.value = pos.coerceIn(0L, dur)
                currentDuration.value = dur
                playbackProgress.value = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                if (controller.isPlaying) {
                    startProgressTracker()
                }
            }
        } else {
            if (alreadyMatches) return
            mediaController?.let { controller ->
                if (controller.isPlaying) {
                    prefs.edit { putLong(PREF_LAST_POSITION_MS, resolveAccuratePositionMs(controller)) }
                }
            }
            stopProgressTracker()
        }
    }

    fun setNowPlayingExpanded(expanded: Boolean) {
        if (isNowPlayingExpanded == expanded) return
        isNowPlayingExpanded = expanded
        if (expanded && isUiVisible) {
            mediaController?.let { controller ->
                val pos = resolveAccuratePositionMs(controller)
                val dur = controller.duration.takeIf { it > 0L }
                    ?: currentDuration.value.coerceAtLeast(1L)
                currentPosition.value = pos.coerceIn(0L, dur)
                currentDuration.value = dur
                playbackProgress.value = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                if (controller.isPlaying) {
                    startProgressTracker()
                }
            }
        }
    }

    private fun startProgressTracker() {
        if (!isUiVisible) return
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            var elapsedSincePersistMs = 0L
            while (isActive) {
                val controller = mediaController
                if ((controller == null) ||
                    !controller.playWhenReady ||
                    (controller.playbackState == Player.STATE_IDLE) ||
                    (controller.playbackState == Player.STATE_ENDED)
                ) {
                    break
                }
                var nextDelayMs = if (!controller.isPlaying) {
                    PROGRESS_MINI_POLL_INTERVAL_MS
                } else if (isNowPlayingExpanded) {
                    PROGRESS_POLL_INTERVAL_MS
                } else {
                    PROGRESS_MINI_POLL_INTERVAL_MS
                }
                if (controller.isPlaying) {
                    PerfTrace.section("PD:VM:ProgressTick") {
                        val pendingKey = pendingTrackMediaId
                        if (pendingKey != null) {
                            val activeMediaId = controller.currentMediaItem?.mediaId
                            val pendingSongId = pendingKey.substringBefore('#').toLongOrNull()
                            val activeSongId = activeMediaId?.substringBefore('#')?.toLongOrNull()
                            val matchesTarget = (activeMediaId == pendingKey) ||
                                (pendingSongId != null && activeSongId == pendingSongId)
                            val posNow = resolveAccuratePositionMs(controller)
                            val beforeDeadline = SystemClock.elapsedRealtime() < pendingResetDeadlineMs
                            // Hold progress at 0 while MediaController finishes seeking to the newly selected track
                            if (!matchesTarget || (beforeDeadline && posNow > STALE_POSITION_THRESHOLD_MS)) {
                                nextDelayMs = PROGRESS_PENDING_POLL_INTERVAL_MS
                                return@section
                            }
                            pendingTrackMediaId = null
                            pendingResetDeadlineMs = 0L
                        }
                        if (SystemClock.elapsedRealtime() < seekHoldUntilElapsedMs) {
                            val candidatePos = resolveAccuratePositionMs(controller)
                            if (seekHoldTargetMs >= 0L && kotlin.math.abs(candidatePos - seekHoldTargetMs) <= 1_500L) {
                                // Seek landed in the player; resume real-time tracking immediately
                                seekHoldUntilElapsedMs = 0L
                                seekHoldTargetMs = -1L
                            } else {
                                // Hold optimistic seek position briefly while MediaController IPC and sink flush settle
                                nextDelayMs = PROGRESS_PENDING_POLL_INTERVAL_MS
                                return@section
                            }
                        }
                        val pos = resolveAccuratePositionMs(controller)
                        val dur = controller.duration.takeIf { it > 0L }
                            ?: currentDuration.value.coerceAtLeast(1L)
                        val clampedPos = pos.coerceIn(0L, dur)
                        val progress = (clampedPos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                        if (currentPosition.value != clampedPos) currentPosition.value = clampedPos
                        if (currentDuration.value != dur) currentDuration.value = dur
                        if (playbackProgress.value != progress) playbackProgress.value = progress
                        if (UsbDacManager.isDirectReady() &&
                            UsbDacNative.isLibraryLoaded &&
                            UsbDacNative.nativeIsWarmingUp()
                        ) {
                            // Poll faster during DAC warm-up so UI/lyrics lock onto playout start promptly
                            nextDelayMs = PROGRESS_PENDING_POLL_INTERVAL_MS
                        }
                        elapsedSincePersistMs += nextDelayMs
                        if (elapsedSincePersistMs >= POSITION_PERSIST_INTERVAL_MS) {
                            elapsedSincePersistMs = 0L
                            prefs.edit { putLong(PREF_LAST_POSITION_MS, pos) }
                        }
                    }
                }
                delay(nextDelayMs.milliseconds)
            }
        }
    }

    private fun stopProgressTracker() {
        progressJob?.cancel()
    }

    // ═══ Lifecycle Cleanup ═══
    override fun onCleared() {
        flushPendingQueueSaveSync()
        libraryObserverJob?.cancel()
        libraryScanJob?.cancel()
        restoreQueueJob?.cancel()
        queuePrepareJob?.cancel()
        stopProgressTracker()
        mediaController?.let { controller ->
            prefs.edit { putLong(PREF_LAST_POSITION_MS, resolveAccuratePositionMs(controller)) }
        }
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onCleared()
    }

    // ═══ WebDAV Cloud Storage & Hi-Res Streaming ═══
    val webDavAccounts: StateFlow<List<WebDavAccount>> = webDavAccountRepo.accounts
    val webDavCacheSizeBytes: StateFlow<Long> = webDavOfflineCache.cacheSizeBytes
    val webDavCacheAutoCleanEnabled: StateFlow<Boolean> = webDavOfflineCache.autoCleanEnabled
    val webDavCacheMaxSizeMb: StateFlow<Int> = webDavOfflineCache.maxCacheSizeMb
    private val _webDavSyncingAccountIds = MutableStateFlow<Set<String>>(emptySet())
    val webDavSyncingAccountIds: StateFlow<Set<String>> = _webDavSyncingAccountIds.asStateFlow()

    suspend fun getWebDavAccountPassword(accountId: String): String =
        withContext(Dispatchers.IO) {
            webDavAccountRepo.getCredentials(accountId)?.second.orEmpty()
        }

    fun saveWebDavAccount(
        account: WebDavAccount,
        password: String?,
        onError: ((Throwable) -> Unit)? = null,
        onSaved: ((WebDavAccount) -> Unit)? = null
    ) {
        viewModelScope.launch(coroutineExceptionHandler) {
            runCatching {
                withContext(Dispatchers.IO) {
                    val upserted = webDavAccountRepo.upsertAccount(account, password)
                    WebDavHttpClientFactory.getInstance().invalidateAccount(upserted.id)
                    webDavClient.invalidateDirectoryCache(upserted.id)
                    upserted
                }
            }.onSuccess { saved ->
                onSaved?.invoke(saved)
            }.onFailure { err ->
                PDLog.e(PDLog.SCANNER, "WEBDAV_SAVE_ERR", "err=${err.message}", err)
                onError?.invoke(err)
            }
        }
    }

    fun deleteWebDavAccount(accountId: String) {
        webDavSyncJobs.remove(accountId)?.cancel()
        viewModelScope.launch(coroutineExceptionHandler) {
            withContext(Dispatchers.IO) {
                webDavAccountRepo.deleteAccount(accountId)
                WebDavHttpClientFactory.getInstance().invalidateAccount(accountId)
                webDavClient.invalidateDirectoryCache(accountId)
                webDavOfflineCache.deleteAccountCache(accountId)
                repository.removeWebDavAccountSongs(accountId)
            }
            refreshLibraryFromDbCache()
        }
    }

    suspend fun testWebDavConnection(
        account: WebDavAccount,
        password: String,
        allowStoredFallback: Boolean = true
    ): WebDavConnectionResult {
        val resolvedPass = if (!allowStoredFallback || password.isNotEmpty() || account.id.isBlank()) {
            password
        } else {
            withContext(Dispatchers.IO) {
                webDavAccountRepo.getCredentials(account.id)?.second.orEmpty()
            }
        }
        return webDavClient.testConnection(account, resolvedPass)
    }

    suspend fun listWebDavDirectory(
        accountId: String,
        remotePath: String,
        forceRefresh: Boolean = false
    ): Result<Pair<List<WebDavEntry>, Boolean>> {
        val creds = withContext(Dispatchers.IO) {
            webDavAccountRepo.getCredentials(accountId)
        } ?: return Result.failure(IllegalStateException("Account not found"))
        return webDavClient.listDirectory(creds.first, creds.second, remotePath, forceRefresh)
    }

    fun toggleWebDavScanFolder(
        accountId: String,
        remotePath: String,
        onToggled: ((Boolean) -> Unit)? = null
    ) {
        viewModelScope.launch(coroutineExceptionHandler) {
            val added = withContext(Dispatchers.IO) {
                webDavAccountRepo.toggleScanFolder(accountId, remotePath)
            }
            onToggled?.invoke(added)
            syncWebDavAccount(accountId)
        }
    }

    fun syncWebDavAccount(accountId: String) {
        webDavSyncJobs.remove(accountId)?.cancel()
        lateinit var launchedJob: Job
        launchedJob = viewModelScope.launch(coroutineExceptionHandler) {
            _webDavSyncingAccountIds.update { it + accountId }
            val lastProgressiveRefreshMs = AtomicLong(0L)
            try {
                val minDurMs = minAudioDurationSec.value * 1000L
                val result = repository.syncWebDavAccount(
                    accountId = accountId,
                    minDurationMs = minDurMs,
                    onBatchCommitted = {
                        val nowMs = SystemClock.elapsedRealtime()
                        val prevMs = lastProgressiveRefreshMs.get()
                        if (nowMs - prevMs >= 450L &&
                            lastProgressiveRefreshMs.compareAndSet(prevMs, nowMs)
                        ) {
                            refreshLibraryFromDbCache(useDbAlbums = false, preloadArtwork = false)
                        }
                    },
                )
                val keysToInvalidate = result.affectedAlbumKeys - result.warmedAlbumKeys
                if (keysToInvalidate.isNotEmpty()) {
                    val artManager = AlbumArtManager.getInstance(getApplication())
                    withContext(Dispatchers.IO) {
                        artManager.invalidateAlbumArts(keysToInvalidate)
                    }
                }
                refreshLibraryFromDbCache()
            } finally {
                if (webDavSyncJobs.remove(accountId, launchedJob)) {
                    _webDavSyncingAccountIds.update { it - accountId }
                }
            }
        }
        webDavSyncJobs[accountId] = launchedJob
    }

    private suspend fun refreshLibraryFromDbCache(
        useDbAlbums: Boolean = true,
        preloadArtwork: Boolean = true,
    ) {
        val songs = repository.getCachedSongs()
        val cachedAlbums = if (useDbAlbums) {
            repository.getCachedAlbums().takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val projections = repository.extractLibraryProjections(
            songs = songs,
            preloadedAlbums = cachedAlbums,
        )
        publishLibrarySnapshot(
            songs = songs,
            albums = projections.albums,
            artists = projections.artists,
            folders = projections.folders,
            genres = projections.genres,
            yearGroups = projections.yearGroups,
            runArtworkPreload = preloadArtwork,
        )
    }

    fun buildWebDavSongForBrowse(account: WebDavAccount, entry: WebDavEntry): Song =
        resolveWebDavSongForBrowse(
            account = account,
            entry = entry,
            existingSongsById = _songsByIdMap.value,
        )

    fun playWebDavTrack(
        account: WebDavAccount,
        entry: WebDavEntry,
        folderEntries: List<WebDavEntry>,
        folderDisplayName: String
    ) {
        val songs = mapWebDavAudioEntriesToSongs(account, folderEntries, _songsByIdMap.value)
        if (songs.isEmpty()) return
        val targetId = computeStableWebDavSongId(
            WebDavUrlUtils.buildWebDavInternalUri(account.id, entry.remotePath)
        )
        val targetSong = songs.firstOrNull { it.id == targetId } ?: songs.first()
        playSong(targetSong, songs, sourceName = folderDisplayName)
        probeWebDavTrackInBackground(account, entry, targetSong)
    }

    fun playWebDavEntryNext(account: WebDavAccount, entry: WebDavEntry) {
        val song = buildWebDavSongForBrowse(account, entry)
        playNext(song)
        probeWebDavTrackInBackground(account, entry, song)
    }

    fun addWebDavEntryToQueue(account: WebDavAccount, entry: WebDavEntry) {
        val song = buildWebDavSongForBrowse(account, entry)
        addToQueue(song)
        probeWebDavTrackInBackground(account, entry, song)
    }

    private fun probeWebDavTrackInBackground(
        account: WebDavAccount,
        entry: WebDavEntry,
        baseSong: Song
    ) {
        if (baseSong.sampleRate > 0 && baseSong.duration > 0L) return
        viewModelScope.launch(Dispatchers.IO + coroutineExceptionHandler) {
            val creds = webDavAccountRepo.getCredentials(account.id) ?: return@launch
            val httpFactory = WebDavHttpClientFactory.getInstance()
            val meta = WebDavLibraryScanner.probeRemoteMetadata(
                account = creds.first,
                entry = entry,
                client = httpFactory.getClient(creds.first),
                authHeader = httpFactory.buildBasicAuthHeader(creds.first.username, creds.second)
            ) ?: return@launch
            val enriched = WebDavLibraryScanner.buildSongFromWebDavEntry(creds.first, entry, meta)
            withContext(Dispatchers.Main) {
                val cur = currentSong.value
                if (cur?.id == enriched.id) {
                    currentSong.value = enriched.copy(instanceId = cur.instanceId)
                }
            }
        }
    }

    fun setWebDavCacheAutoCleanEnabled(enabled: Boolean) {
        webDavOfflineCache.setAutoCleanEnabled(enabled)
    }

    fun setWebDavCacheMaxSizeMb(limitMb: Int) {
        webDavOfflineCache.setMaxCacheSizeMb(limitMb)
    }

    fun refreshWebDavOfflineCacheSize() {
        viewModelScope.launch(coroutineExceptionHandler) {
            webDavOfflineCache.refreshCacheSize()
        }
    }

    fun clearWebDavOfflineCache() {
        viewModelScope.launch(coroutineExceptionHandler) {
            webDavOfflineCache.clearAllCache()
        }
    }
}

internal fun resolveDocumentTreeToFilePath(treeUri: Uri): String? {
    val rawSegment = treeUri.lastPathSegment ?: return null
    val docId = rawSegment.substringAfter("tree/", rawSegment)
    val parts = docId.split(":", limit = 2)
    val volume = parts.getOrNull(0).orEmpty()
    val relative = parts.getOrNull(1).orEmpty().trim('/')
    return when {
        volume.equals("primary", ignoreCase = true) -> {
            if (relative.isEmpty()) "/storage/emulated/0" else "/storage/emulated/0/$relative"
        }
        volume.equals("home", ignoreCase = true) -> {
            if (relative.isEmpty()) "/storage/emulated/0/Documents" else "/storage/emulated/0/Documents/$relative"
        }
        volume.isNotBlank() -> {
            if (relative.isEmpty()) "/storage/$volume" else "/storage/$volume/$relative"
        }
        else -> null
    }
}

/**
 * Merges filesystem custom scan paths with SAF tree URIs without showing duplicate entries
 * when both refer to the same directory.
 */
internal fun mergeCustomScanFolderEntries(
    customScanFolders: Set<String>,
    safScanUris: Set<String>
): List<String> {
    val seenLower = HashSet<String>(customScanFolders.size + safScanUris.size)
    val result = ArrayList<String>(customScanFolders.size + safScanUris.size)

    for (rawPath in customScanFolders) {
        val norm = rawPath.replace('\\', '/').trimEnd('/')
        if (norm.isNotBlank() && seenLower.add(norm.lowercase(Locale.ROOT))) {
            result.add(norm)
        }
    }

    for (uriStr in safScanUris) {
        val resolved = runCatching { resolveDocumentTreeToFilePath(uriStr.toUri()) }
            .getOrNull()
            ?.replace('\\', '/')
            ?.trimEnd('/')
        if (!resolved.isNullOrBlank()) {
            if (seenLower.add(resolved.lowercase(Locale.ROOT))) {
                result.add(resolved)
            }
        } else if (uriStr.isNotBlank() && seenLower.add(uriStr.lowercase(Locale.ROOT))) {
            result.add(uriStr)
        }
    }

    return result.sorted()
}

// ═══ MediaItem & Live Session Restoration Helpers ═══
internal data class MediaItemSnapshot(
    val mediaId: String,
    val title: String? = null,
    val artist: String? = null,
    val albumTitle: String? = null,
    val albumArtist: String? = null,
    val durationMs: Long = 0L,
    val contentUriStr: String? = null,
    val albumArtUriStr: String? = null,
    val rawArtworkUriStr: String? = null,
    val path: String = "",
    val songIdExtra: Long? = null,
    val albumId: Long = 0L,
    val gradStart: Long? = null,
    val gradEnd: Long? = null,
    val bitDepth: Int = 0,
    val codec: String = "",
    val sampleRate: Int = 0,
    val bitrate: Int = 0,
)

internal data class LiveSessionQueueResolution(
    val queue: List<Song>,
    val originalQueue: List<Song>,
    val activeSong: Song?,
)

internal fun shouldRestorePlaybackState(
    songsEmpty: Boolean,
    hasActiveMediaItem: Boolean,
): Boolean = !songsEmpty || hasActiveMediaItem

internal fun parseMediaIdParts(mediaId: String?): Pair<Long?, Long> {
    if (mediaId.isNullOrBlank()) return null to 0L
    val hashIdx = mediaId.indexOf('#')
    if (hashIdx < 0) return mediaId.toLongOrNull() to 0L
    val songId = mediaId.substring(0, hashIdx).toLongOrNull()
    val instId = mediaId.substring(hashIdx + 1).toLongOrNull() ?: 0L
    return songId to instId
}

internal fun stripGradientQueryParamsFromUrl(rawUrl: String): String {
    val qIdx = rawUrl.indexOf('?')
    if (qIdx < 0) return rawUrl
    val base = rawUrl.substring(0, qIdx)
    val queryAndFrag = rawUrl.substring(qIdx + 1)
    val fragIdx = queryAndFrag.indexOf('#')
    val query = if (fragIdx >= 0) queryAndFrag.substring(0, fragIdx) else queryAndFrag
    val fragment = if (fragIdx >= 0) queryAndFrag.substring(fragIdx) else ""
    val keptParams = query.split('&').filter { param ->
        if (param.isBlank()) return@filter false
        val key = param.substringBefore('=')
        key != QUERY_GRAD_START && key != QUERY_GRAD_END
    }
    return if (keptParams.isEmpty()) {
        base + fragment
    } else {
        "$base?${keptParams.joinToString("&")}$fragment"
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun buildPlaybackMediaItem(song: Song): MediaItem {
    val baseArtUri = song.albumArtUri ?: song.contentUri
    val effectiveArtUri = if (baseArtUri.scheme == ContentResolver.SCHEME_CONTENT) {
        baseArtUri.buildUpon()
            .appendQueryParameter(QUERY_GRAD_START, song.albumGradientColorStart.toString())
            .appendQueryParameter(QUERY_GRAD_END, song.albumGradientColorEnd.toString())
            .build()
    } else {
        baseArtUri
    }
    val metadataExtras = Bundle().apply {
        putLong(EXTRA_GRAD_START, song.albumGradientColorStart)
        putLong(EXTRA_GRAD_END, song.albumGradientColorEnd)
        putLong(EXTRA_SONG_ID, song.id)
        putLong(EXTRA_ALBUM_ID, song.albumId)
        putString(EXTRA_ALBUM_ARTIST, song.albumArtist.ifBlank { song.artist })
        putString(EXTRA_SONG_PATH, song.path)
        putString(EXTRA_AUDIO_SPECS, AudioSpecsHelper.getFastFallbackSpecs(song))
        if (song.contentUri != Uri.EMPTY) putString(EXTRA_CONTENT_URI, song.contentUri.toString())
        song.albumArtUri?.takeIf { it != Uri.EMPTY }?.let {
            putString(EXTRA_ALBUM_ART_URI, it.toString())
        }
        if (song.bitDepth > 0) putInt(EXTRA_SOURCE_BIT_DEPTH, song.bitDepth)
        if (song.codec.isNotBlank()) putString(EXTRA_SOURCE_CODEC, song.codec)
        if (song.sampleRate > 0) putInt(EXTRA_SOURCE_SAMPLE_RATE, song.sampleRate)
        if (song.bitrate > 0) putInt(EXTRA_SOURCE_BITRATE, song.bitrate)
    }

    val uniqueId = if (song.instanceId > 0L) "${song.id}#${song.instanceId}" else song.id.toString()
    val metadataBuilder = MediaMetadata.Builder()
        .setTitle(song.title)
        .setArtist(song.artist)
        .setAlbumTitle(song.album)
        .setArtworkUri(effectiveArtUri)
        .setExtras(metadataExtras)
    if (song.duration > 0L) {
        metadataBuilder.setDurationMs(song.duration)
    }
    val itemBuilder = MediaItem.Builder()
        .setMediaId(uniqueId)
        .setUri(song.contentUri)
        .setMediaMetadata(metadataBuilder.build())
    if (song.contentUri != Uri.EMPTY) {
        itemBuilder.setRequestMetadata(
            MediaItem.RequestMetadata.Builder()
                .setMediaUri(song.contentUri)
                .build()
        )
    }
    return itemBuilder.build()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun snapshotMediaItem(item: MediaItem): MediaItemSnapshot {
    val meta = item.mediaMetadata
    val extras = meta.extras
    val rawArtUri = meta.artworkUri
    val gradStartFromQuery = runCatching {
        rawArtUri?.getQueryParameter(QUERY_GRAD_START)?.toLongOrNull()
    }.getOrNull()
    val gradEndFromQuery = runCatching {
        rawArtUri?.getQueryParameter(QUERY_GRAD_END)?.toLongOrNull()
    }.getOrNull()
    val contentUriStr = extras?.getString(EXTRA_CONTENT_URI)?.takeIf { it.isNotBlank() }
        ?: item.localConfiguration?.uri?.takeIf { it != Uri.EMPTY }?.toString()
        ?: item.requestMetadata.mediaUri?.takeIf { it != Uri.EMPTY }?.toString()
    return MediaItemSnapshot(
        mediaId = item.mediaId,
        title = meta.title?.toString(),
        artist = meta.artist?.toString(),
        albumTitle = meta.albumTitle?.toString(),
        albumArtist = extras?.getString(EXTRA_ALBUM_ARTIST),
        durationMs = meta.durationMs ?: 0L,
        contentUriStr = contentUriStr,
        albumArtUriStr = extras?.getString(EXTRA_ALBUM_ART_URI)?.takeIf { it.isNotBlank() },
        rawArtworkUriStr = rawArtUri?.takeIf { it != Uri.EMPTY }?.toString(),
        path = extras?.getString(EXTRA_SONG_PATH).orEmpty(),
        songIdExtra = extras?.takeIf { it.containsKey(EXTRA_SONG_ID) }?.getLong(EXTRA_SONG_ID),
        albumId = extras?.getLong(EXTRA_ALBUM_ID, 0L) ?: 0L,
        gradStart = extras?.takeIf { it.containsKey(EXTRA_GRAD_START) }?.getLong(EXTRA_GRAD_START)
            ?: gradStartFromQuery,
        gradEnd = extras?.takeIf { it.containsKey(EXTRA_GRAD_END) }?.getLong(EXTRA_GRAD_END)
            ?: gradEndFromQuery,
        bitDepth = extras?.getInt(EXTRA_SOURCE_BIT_DEPTH, 0) ?: 0,
        codec = extras?.getString(EXTRA_SOURCE_CODEC).orEmpty(),
        sampleRate = extras?.getInt(EXTRA_SOURCE_SAMPLE_RATE, 0) ?: 0,
        bitrate = extras?.getInt(EXTRA_SOURCE_BITRATE, 0) ?: 0,
    )
}

internal data class ReconstructedTrackFields(
    val id: Long,
    val instanceId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val durationMs: Long,
    val contentUriStr: String?,
    val albumArtUriStr: String?,
    val path: String,
    val albumId: Long,
    val gradStart: Long,
    val gradEnd: Long,
    val sampleRate: Int,
    val bitDepth: Int,
    val bitrate: Int,
    val codec: String,
)

internal fun resolveReconstructedTrackFields(
    snapshot: MediaItemSnapshot,
    fallbackDurationMs: Long = 0L,
): ReconstructedTrackFields? {
    val (parsedId, parsedInstId) = parseMediaIdParts(snapshot.mediaId)
    val contentUriStr = snapshot.contentUriStr?.takeIf { it.isNotBlank() }
    val songId = parsedId
        ?: snapshot.songIdExtra
        ?: contentUriStr?.let { computeStableSyntheticSongId("external://$it") }
        ?: return null

    val resolvedArtStr = snapshot.albumArtUriStr?.takeIf { it.isNotBlank() }
        ?: snapshot.rawArtworkUriStr?.takeIf { it.isNotBlank() }?.let(::stripGradientQueryParamsFromUrl)
        ?: contentUriStr
    val artist = snapshot.artist?.takeIf { it.isNotBlank() } ?: UNKNOWN_ARTIST_FALLBACK
    val title = snapshot.title?.takeIf { it.isNotBlank() } ?: EXTERNAL_TRACK_FALLBACK_TITLE
    val album = snapshot.albumTitle?.takeIf { it.isNotBlank() } ?: UNKNOWN_ALBUM_FALLBACK
    val albumArtist = snapshot.albumArtist?.takeIf { it.isNotBlank() } ?: artist
    val duration = snapshot.durationMs.takeIf { it > 0L } ?: fallbackDurationMs.coerceAtLeast(0L)

    return ReconstructedTrackFields(
        id = songId,
        instanceId = parsedInstId,
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist,
        durationMs = duration,
        contentUriStr = contentUriStr,
        albumArtUriStr = resolvedArtStr,
        path = snapshot.path,
        albumId = snapshot.albumId,
        gradStart = snapshot.gradStart ?: DEFAULT_MEDIA_GRADIENT_START,
        gradEnd = snapshot.gradEnd ?: DEFAULT_MEDIA_GRADIENT_END,
        sampleRate = snapshot.sampleRate,
        bitDepth = snapshot.bitDepth,
        bitrate = snapshot.bitrate,
        codec = snapshot.codec,
    )
}

internal fun reconstructSongFromSnapshot(
    snapshot: MediaItemSnapshot,
    fallbackDurationMs: Long = 0L,
): Song? {
    val fields = resolveReconstructedTrackFields(snapshot, fallbackDurationMs) ?: return null
    val contentUri = fields.contentUriStr?.let(Uri::parse) ?: Uri.EMPTY
    val albumArtUri = fields.albumArtUriStr?.let(Uri::parse)
    return Song(
        id = fields.id,
        title = fields.title,
        artist = fields.artist,
        album = fields.album,
        duration = fields.durationMs,
        contentUri = contentUri,
        albumArtUri = albumArtUri,
        albumGradientColorStart = fields.gradStart,
        albumGradientColorEnd = fields.gradEnd,
        path = fields.path,
        albumId = fields.albumId,
        instanceId = fields.instanceId,
        albumArtist = fields.albumArtist,
        sampleRate = fields.sampleRate,
        bitDepth = fields.bitDepth,
        bitrate = fields.bitrate,
        codec = fields.codec,
    )
}

internal fun reconstructSongFromMediaItem(
    item: MediaItem,
    fallbackDurationMs: Long = 0L,
): Song? = reconstructSongFromSnapshot(
    snapshot = snapshotMediaItem(item),
    fallbackDurationMs = fallbackDurationMs,
)

internal fun <T> resolveGenericLiveSessionQueues(
    liveSnapshots: List<MediaItemSnapshot>,
    activeSnapshot: MediaItemSnapshot?,
    activeMediaIdx: Int,
    activeDurationMs: Long,
    songMap: Map<Long, T>,
    fallbackSongs: List<T>,
    existingOrigQueue: List<T>,
    isServiceShuffled: Boolean,
    idOf: (T) -> Long,
    instanceIdOf: (T) -> Long,
    withInstanceId: (T, Long) -> T,
    fromSnapshot: (MediaItemSnapshot, Long) -> T?,
    allocateInstanceId: (Long?) -> Long,
): Triple<List<T>, List<T>, T?> {
    val activeMediaId = activeSnapshot?.mediaId
    val liveQueue = liveSnapshots.mapNotNull { snap ->
        val (id, parsedInst) = parseMediaIdParts(snap.mediaId)
        val instId = allocateInstanceId(parsedInst.takeIf { it > 0L })
        val fallbackDur = if (snap.mediaId == activeMediaId) activeDurationMs else 0L
        id?.let { songMap[it]?.let { matched -> withInstanceId(matched, instId) } }
            ?: fromSnapshot(snap, fallbackDur)?.let { reconstructed ->
                if (instanceIdOf(reconstructed) > 0L) reconstructed else withInstanceId(reconstructed, instId)
            }
    }

    val activeItem = activeSnapshot?.let { snap ->
        val (id, parsedInst) = parseMediaIdParts(snap.mediaId)
        val fromQueue = liveQueue.getOrNull(activeMediaIdx)?.takeIf { idOf(it) == id }
            ?: liveQueue.find { parsedInst > 0L && instanceIdOf(it) == parsedInst }
            ?: liveQueue.find { idOf(it) == id }
        val fromLibrary = id?.let { songId ->
            val fallbackMatch = songMap[songId] ?: fallbackSongs.find { idOf(it) == songId }
            fallbackMatch?.let { item ->
                if (parsedInst > 0L) withInstanceId(item, parsedInst) else item
            }
        }
        fromQueue ?: fromLibrary ?: fromSnapshot(snap, activeDurationMs)
    }

    val resolvedQueue = when {
        liveQueue.isNotEmpty() -> liveQueue
        activeItem != null -> listOf(activeItem)
        else -> emptyList()
    }

    val resolvedOrig = when {
        resolvedQueue.isEmpty() -> existingOrigQueue
        !isServiceShuffled -> resolvedQueue
        existingOrigQueue.isNotEmpty() && activeItem != null &&
            existingOrigQueue.any { idOf(it) == idOf(activeItem) } -> existingOrigQueue
        else -> resolvedQueue
    }

    return Triple(resolvedQueue, resolvedOrig, activeItem)
}

internal fun resolveLiveSessionQueues(
    liveSnapshots: List<MediaItemSnapshot>,
    activeSnapshot: MediaItemSnapshot?,
    activeMediaIdx: Int,
    activeDurationMs: Long,
    songMap: Map<Long, Song>,
    fallbackSongs: List<Song>,
    existingOrigQueue: List<Song>,
    isServiceShuffled: Boolean,
    allocateInstanceId: (Long?) -> Long,
): LiveSessionQueueResolution {
    val (queue, orig, activeSong) = resolveGenericLiveSessionQueues(
        liveSnapshots = liveSnapshots,
        activeSnapshot = activeSnapshot,
        activeMediaIdx = activeMediaIdx,
        activeDurationMs = activeDurationMs,
        songMap = songMap,
        fallbackSongs = fallbackSongs,
        existingOrigQueue = existingOrigQueue,
        isServiceShuffled = isServiceShuffled,
        idOf = Song::id,
        instanceIdOf = Song::instanceId,
        withInstanceId = { song, instId -> song.copy(instanceId = instId) },
        fromSnapshot = ::reconstructSongFromSnapshot,
        allocateInstanceId = allocateInstanceId,
    )
    return LiveSessionQueueResolution(
        queue = queue,
        originalQueue = orig,
        activeSong = activeSong,
    )
}

/**
 * Computes an O(1) sampled content fingerprint for a queue source list so `playSong` recognizes
 * the active queue even when `isShuffle` is enabled or UI filters re-emit an equal list instance.
 */
internal fun computeQueueContentFingerprint(songs: List<Song>): Long =
    computeQueueIdsFingerprint(songs.size) { songs[it].id }

internal inline fun computeQueueIdsFingerprint(size: Int, idAt: (Int) -> Long): Long {
    if (size == 0) return 0L
    var hash = size.toLong() * -7046029254386353131L
    if (size <= 64) {
        for (i in 0 until size) {
            hash = (hash * 31L) xor idAt(i)
        }
    } else {
        val sampleIndices = intArrayOf(
            0,
            1,
            size / 4,
            size / 2,
            (size * 3) / 4,
            size - 2,
            size - 1,
        )
        for (idx in sampleIndices) {
            hash = (hash * 31L) xor (idAt(idx) + idx.toLong())
        }
    }
    return if (hash == 0L) 1L else hash
}

/**
 * Resolves the active base index for [MusicViewModel.skipTrack], preferring the optimistic
 * [optimisticIndex] during debounced rapid skips or staged queue builds so consecutive taps never
 * snap backward to a stale `controller.currentMediaItemIndex`.
 */
internal inline fun resolveSkipBaseIndex(
    queueSize: Int,
    isStaged: Boolean,
    hasPendingOptimisticSkip: Boolean,
    controllerIndex: Int,
    optimisticIndex: Int,
    currentSongId: Long?,
    currentInstanceId: Long,
    idAt: (Int) -> Long,
    instanceIdAt: (Int) -> Long,
): Int {
    if (queueSize <= 0) return 0
    if (!isStaged && !hasPendingOptimisticSkip && (controllerIndex in 0 until queueSize)) {
        return controllerIndex
    }
    if (optimisticIndex in 0 until queueSize) {
        val matchesInstance = (currentInstanceId > 0L) && (instanceIdAt(optimisticIndex) == currentInstanceId)
        val matchesId = (currentSongId != null) && (idAt(optimisticIndex) == currentSongId)
        if (matchesInstance || matchesId) {
            return optimisticIndex
        }
    }
    if (currentInstanceId > 0L) {
        for (i in 0 until queueSize) {
            if (instanceIdAt(i) == currentInstanceId) return i
        }
    }
    if (currentSongId != null) {
        for (i in 0 until queueSize) {
            if (idAt(i) == currentSongId) return i
        }
    }
    return optimisticIndex.coerceIn(0, queueSize - 1)
}

internal fun resolveSongColorSettleDelayRemainingMs(
    shouldDeferForTrackSwitch: Boolean,
    isNowPlayingExpanded: Boolean,
    elapsedSinceSwitchMs: Long,
    settleDelayMs: Long,
): Long {
    if (!shouldDeferForTrackSwitch || !isNowPlayingExpanded) return 0L
    return (settleDelayMs - elapsedSinceSwitchMs).coerceAtLeast(0L)
}

/**
 * Merges consecutive intermediate drag steps (`a -> b`, `b -> c` => `a -> c`) and drops
 * round-trips returning an item to its starting index so Binder IPC stays minimal.
 */
internal fun coalesceQueueMoves(moves: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
    if (moves.isEmpty()) return emptyList()
    val result = ArrayList<Pair<Int, Int>>(moves.size)
    var curFrom = -1
    var curTo = -1
    for ((from, to) in moves) {
        if ((from < 0) || (to < 0) || (from == to)) continue
        when {
            curFrom < 0 -> {
                curFrom = from
                curTo = to
            }
            from == curTo -> {
                curTo = to
                if (curFrom == curTo) {
                    curFrom = -1
                    curTo = -1
                }
            }
            else -> {
                result.add(curFrom to curTo)
                curFrom = from
                curTo = to
            }
        }
    }
    if (curFrom >= 0) {
        result.add(curFrom to curTo)
    }
    return result
}


