/** MusicAppearanceController — Cohesive owner of theme, NowPlaying UI preferences, and custom app wallpaper. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import java.io.File
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.common.AppWallpaperStorage
import com.quandot.musicplayer.core.database.SettingsPreferencesRepository

import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperState
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.NowPlayingStyle
import com.quandot.musicplayer.core.model.Song

// ═══ Internal Grouping Models ═══
private data class DataStoreNowPlayingSnapshot(
    val style: NowPlayingStyle,
    val blend: NowPlayingBlendStyle,
    val seekbar: NowPlayingSeekbarStyle,
    val showTrackBadges: Boolean,
    val audioReactiveBg: Boolean,
)

private data class LyricsDisplayGroup(
    val fontSize: String,
    val alignment: String,
    val autoScroll: Boolean,
)

private data class LyricsFetchGroup(
    val autoOpenLandscape: Boolean,
    val autoDownload: Boolean,
    val preferOnline: Boolean,
    val wifiOnly: Boolean,
    val providers: List<LyricsProviderConfig>,
    val cacheVersion: Int,
)

private data class LyricsDelayGroup(
    val normalMs: Int,
    val bluetoothMs: Int,
    val bitPerfectMs: Int,
    val perSongDelays: Map<String, Int>,
    val enhancementConfig: LyricsEnhancementConfig,
)

// ═══ Appearance Controller ═══
internal class MusicAppearanceController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val prefs: SharedPreferences,
    private val settingsPreferencesRepository: SettingsPreferencesRepository,
    private val exceptionHandler: CoroutineExceptionHandler,
    private val currentSongProvider: () -> Song?,
) {

    // ═══ State Flows ═══
    private val _themeMode = MutableStateFlow(DEFAULT_THEME_MODE)
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    private val _colorTheme = MutableStateFlow(AppColorTheme.DEFAULT)
    val colorTheme: StateFlow<AppColorTheme> = _colorTheme.asStateFlow()

    private val _amoledMode = MutableStateFlow(false)
    val amoledMode: StateFlow<Boolean> = _amoledMode.asStateFlow()

    private val _isLibraryGridView = MutableStateFlow(false)
    val isLibraryGridView: StateFlow<Boolean> = _isLibraryGridView.asStateFlow()

    private val _nowPlayingStyle = MutableStateFlow(NowPlayingStyle.MODERN)
    val nowPlayingStyle: StateFlow<NowPlayingStyle> = _nowPlayingStyle.asStateFlow()

    private val _nowPlayingBlendStyle = MutableStateFlow(NowPlayingBlendStyle.LINEAR)
    val nowPlayingBlendStyle: StateFlow<NowPlayingBlendStyle> = _nowPlayingBlendStyle.asStateFlow()

    private val _nowPlayingSeekbarStyle = MutableStateFlow(NowPlayingSeekbarStyle.WAVY)
    val nowPlayingSeekbarStyle: StateFlow<NowPlayingSeekbarStyle> = _nowPlayingSeekbarStyle.asStateFlow()

    private val _nowPlayingShowTrackBadges = MutableStateFlow(true)
    val nowPlayingShowTrackBadges: StateFlow<Boolean> = _nowPlayingShowTrackBadges.asStateFlow()

    private val _nowPlayingAudioReactiveBg = MutableStateFlow(true)
    val nowPlayingAudioReactiveBg: StateFlow<Boolean> = _nowPlayingAudioReactiveBg.asStateFlow()

    private val _appWallpaperState = MutableStateFlow(AppWallpaperState.EMPTY)
    val appWallpaperState: StateFlow<AppWallpaperState> = _appWallpaperState.asStateFlow()

    private val wallpaperMutex = Mutex()

    // ═══ Initialization ═══
    fun initialize() {
        _themeMode.value = prefs.getString(PREF_THEME_MODE, DEFAULT_THEME_MODE) ?: DEFAULT_THEME_MODE
        _colorTheme.value = AppColorTheme.fromPrefValue(prefs.getString(PREF_APP_COLOR_THEME, null))
        _amoledMode.value = prefs.getBoolean(PREF_AMOLED_MODE, false)
        _isLibraryGridView.value = prefs.getBoolean(PREF_SAVED_GRID_VIEW, false)
        startNowPlayingDataStoreCollector()
        startWallpaperTracker()
    }

    fun buildNowPlayingPreferencesFlow(lyrics: MusicLyricsController): StateFlow<NowPlayingPreferences> {
        val styleFlow = combine(
            nowPlayingStyle,
            nowPlayingBlendStyle,
            nowPlayingSeekbarStyle,
            nowPlayingShowTrackBadges,
            nowPlayingAudioReactiveBg,
        ) { style, blend, seekbar, showBadges, audioReactiveBg ->
            DataStoreNowPlayingSnapshot(style, blend, seekbar, showBadges, audioReactiveBg)
        }
        val lyricsDisplayFlow = combine(
            lyrics.lyricsFontSize,
            lyrics.lyricsAlignment,
            lyrics.lyricsAutoScroll,
        ) { fontSize, alignment, autoScroll ->
            LyricsDisplayGroup(fontSize, alignment, autoScroll)
        }
        val lyricsOnlineFlagsFlow = combine(lyrics.lyricsAutoDownload, lyrics.lyricsPreferOnline) { autoDl, preferOnline ->
            autoDl to preferOnline
        }
        val lyricsFetchFlow = combine(
            lyrics.lyricsAutoOpenLandscape,
            lyricsOnlineFlagsFlow,
            lyrics.lyricsWifiOnly,
            lyrics.lyricsProviders,
            lyrics.lyricsCacheVersion,
        ) { autoOpenLand, onlineFlags, wifiOnly, providers, cacheVer ->
            LyricsFetchGroup(autoOpenLand, onlineFlags.first, onlineFlags.second, wifiOnly, providers, cacheVer)
        }
        val lyricsDelayFlow = combine(
            lyrics.lyricsDelayNormalMs,
            lyrics.lyricsDelayBluetoothMs,
            lyrics.lyricsDelayBitPerfectMs,
            lyrics.songLyricsDelays,
            lyrics.lyricsEnhancementConfig,
        ) { normalMs, btMs, bitPerfectMs, perSongDelays, enhanceCfg ->
            LyricsDelayGroup(normalMs, btMs, bitPerfectMs, perSongDelays, enhanceCfg)
        }
        return combine(styleFlow, lyricsDisplayFlow, lyricsFetchFlow, lyricsDelayFlow) { s, c, f, d ->
            NowPlayingPreferences(
                style = s.style,
                blendStyle = s.blend,
                seekbarStyle = s.seekbar,
                showTrackBadges = s.showTrackBadges,
                audioReactiveBackground = s.audioReactiveBg,
                lyricsFontSize = c.fontSize,
                lyricsAlignment = c.alignment,
                lyricsAutoScroll = c.autoScroll,
                lyricsAutoOpenLandscape = f.autoOpenLandscape,
                lyricsAutoDownload = f.autoDownload,
                lyricsPreferOnline = f.preferOnline,
                lyricsWifiOnly = f.wifiOnly,
                lyricsProviders = f.providers,
                lyricsCacheVersion = f.cacheVersion,
                lyricsDelayNormalMs = d.normalMs,
                lyricsDelayBluetoothMs = d.bluetoothMs,
                lyricsDelayBitPerfectMs = d.bitPerfectMs,
                songLyricsDelays = d.perSongDelays,
                lyricsEnhancementConfig = d.enhancementConfig,
            )
        }.stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(STATE_FLOW_STOP_TIMEOUT_MS),
            initialValue = NowPlayingPreferences(
                style = nowPlayingStyle.value,
                blendStyle = nowPlayingBlendStyle.value,
                seekbarStyle = nowPlayingSeekbarStyle.value,
                showTrackBadges = nowPlayingShowTrackBadges.value,
                audioReactiveBackground = nowPlayingAudioReactiveBg.value,
                lyricsFontSize = lyrics.lyricsFontSize.value,
                lyricsAlignment = lyrics.lyricsAlignment.value,
                lyricsAutoScroll = lyrics.lyricsAutoScroll.value,
                lyricsAutoOpenLandscape = lyrics.lyricsAutoOpenLandscape.value,
                lyricsAutoDownload = lyrics.lyricsAutoDownload.value,
                lyricsPreferOnline = lyrics.lyricsPreferOnline.value,
                lyricsWifiOnly = lyrics.lyricsWifiOnly.value,
                lyricsProviders = lyrics.lyricsProviders.value,
                lyricsCacheVersion = lyrics.lyricsCacheVersion.value,
                lyricsDelayNormalMs = lyrics.lyricsDelayNormalMs.value,
                lyricsDelayBluetoothMs = lyrics.lyricsDelayBluetoothMs.value,
                lyricsDelayBitPerfectMs = lyrics.lyricsDelayBitPerfectMs.value,
                songLyricsDelays = lyrics.songLyricsDelays.value,
                lyricsEnhancementConfig = lyrics.lyricsEnhancementConfig.value,
            ),
        )
    }

    // ═══ Theme & Library Display ═══
    fun setThemeMode(mode: String) {
        _themeMode.value = mode
        prefs.edit { putString(PREF_THEME_MODE, mode) }
        if (_colorTheme.value == AppColorTheme.MONET) {
            PlaybackServiceGateway.onColorThemeChanged(AppColorTheme.MONET)
        }
    }

    fun setColorTheme(theme: AppColorTheme) {
        val resolved = AppColorTheme.resolveSupported(theme)
        _colorTheme.value = resolved
        prefs.edit { putString(PREF_APP_COLOR_THEME, resolved.prefValue) }
        PlaybackServiceGateway.onColorThemeChanged(resolved)
    }

    fun setAmoledMode(enabled: Boolean) {
        _amoledMode.value = enabled
        prefs.edit { putBoolean(PREF_AMOLED_MODE, enabled) }
    }

    fun setLibraryGridView(isGrid: Boolean) {
        _isLibraryGridView.value = isGrid
        prefs.edit { putBoolean(PREF_SAVED_GRID_VIEW, isGrid) }
    }

    // ═══ Now Playing Visual Preferences ═══
    fun setNowPlayingStyle(style: NowPlayingStyle) {
        _nowPlayingStyle.value = style
        scope.launch(exceptionHandler) { settingsPreferencesRepository.setNowPlayingStyle(style) }
        preloadCurrentSongArtwork()
    }

    fun setNowPlayingBlendStyle(style: NowPlayingBlendStyle) {
        _nowPlayingBlendStyle.value = style
        scope.launch(exceptionHandler) { settingsPreferencesRepository.setNowPlayingBlendStyle(style) }
    }

    fun setNowPlayingSeekbarStyle(style: NowPlayingSeekbarStyle) {
        _nowPlayingSeekbarStyle.value = style
        scope.launch(exceptionHandler) { settingsPreferencesRepository.setNowPlayingSeekbarStyle(style) }
    }

    fun setNowPlayingShowTrackBadges(enabled: Boolean) {
        _nowPlayingShowTrackBadges.value = enabled
        scope.launch(exceptionHandler) { settingsPreferencesRepository.setNowPlayingShowTrackBadges(enabled) }
    }

    fun setNowPlayingAudioReactiveBg(enabled: Boolean) {
        _nowPlayingAudioReactiveBg.value = enabled
        PlaybackServiceGateway.setAudioReactiveBackgroundEnabled(enabled)
        scope.launch(exceptionHandler) { settingsPreferencesRepository.setNowPlayingAudioReactiveBg(enabled) }
    }

    // ═══ Custom App Wallpaper ═══
    suspend fun setAppWallpaperFromUri(uri: Uri): Boolean = wallpaperMutex.withLock {
        val saved = withContext(Dispatchers.IO) {
            AppWallpaperStorage.saveFromUri(app, uri)
        } ?: return@withLock false
        val imageBitmap = saved.second.asImageBitmap()
        _appWallpaperState.update {
            it.copy(enabled = true, filePath = saved.first, bitmap = imageBitmap)
        }
        settingsPreferencesRepository.restoreSettings(
            appWallpaperPath = saved.first,
            appWallpaperEnabled = true,
        )
        true
    }

    fun setAppWallpaperEnabled(enabled: Boolean) {
        _appWallpaperState.update { state ->
            if (enabled) state.copy(enabled = true) else state.copy(enabled = false, bitmap = null)
        }
        scope.launch(exceptionHandler) {
            settingsPreferencesRepository.setAppWallpaperEnabled(enabled)
        }
    }

    fun previewAppWallpaperTransparency(transparency: Float) {
        if (!transparency.isFinite()) return
        _appWallpaperState.update { it.copy(transparency = transparency.coerceIn(0f, 1f)) }
    }

    fun commitAppWallpaperTransparency(transparency: Float) {
        if (!transparency.isFinite()) return
        val clamped = transparency.coerceIn(0f, 1f)
        _appWallpaperState.update { it.copy(transparency = clamped) }
        scope.launch(exceptionHandler) {
            settingsPreferencesRepository.setAppWallpaperTransparency(clamped)
        }
    }

    fun clearAppWallpaper() {
        _appWallpaperState.update { it.copy(enabled = false, filePath = null, bitmap = null) }
        scope.launch(exceptionHandler) {
            wallpaperMutex.withLock {
                settingsPreferencesRepository.setAppWallpaperEnabled(false)
                settingsPreferencesRepository.setAppWallpaperPath(null)
                withContext(Dispatchers.IO) {
                    AppWallpaperStorage.clearSavedFiles(app)
                }
            }
        }
    }

    // ═══ Backup Restore Hook ═══
    fun applyBackupState(
        themeMode: String? = null,
        colorTheme: AppColorTheme? = null,
        amoledMode: Boolean? = null,
        isGridView: Boolean? = null,
        nowPlayingStyle: NowPlayingStyle? = null,
        blendStyle: NowPlayingBlendStyle? = null,
        seekbarStyle: NowPlayingSeekbarStyle? = null,
        showTrackBadges: Boolean? = null,
        audioReactiveBg: Boolean? = null,
        wallpaperEnabled: Boolean? = null,
        wallpaperTransparency: Float? = null,
        wallpaperPath: String? = null,
        wallpaperBitmap: android.graphics.Bitmap? = null,
    ) {
        themeMode?.let { _themeMode.value = it }
        colorTheme?.let {
            val resolved = AppColorTheme.resolveSupported(it)
            _colorTheme.value = resolved
            PlaybackServiceGateway.onColorThemeChanged(resolved)
        }
        amoledMode?.let { _amoledMode.value = it }
        isGridView?.let { _isLibraryGridView.value = it }
        nowPlayingStyle?.let {
            _nowPlayingStyle.value = it
            preloadCurrentSongArtwork()
        }
        blendStyle?.let { _nowPlayingBlendStyle.value = it }
        seekbarStyle?.let { _nowPlayingSeekbarStyle.value = it }
        showTrackBadges?.let { _nowPlayingShowTrackBadges.value = it }
        audioReactiveBg?.let {
            _nowPlayingAudioReactiveBg.value = it
            PlaybackServiceGateway.setAudioReactiveBackgroundEnabled(it)
        }
        val effectiveEnabled = wallpaperEnabled ?: _appWallpaperState.value.enabled
        _appWallpaperState.update { cur ->
            val nextPath = wallpaperPath ?: cur.filePath
            val nextBitmap = when {
                !effectiveEnabled -> null
                wallpaperBitmap != null -> wallpaperBitmap.asImageBitmap()
                nextPath == cur.filePath -> cur.bitmap
                else -> null
            }
            cur.copy(
                enabled = effectiveEnabled,
                transparency = wallpaperTransparency ?: cur.transparency,
                filePath = nextPath,
                bitmap = nextBitmap,
            )
        }
    }

    // ═══ Private Helpers ═══
    private fun startNowPlayingDataStoreCollector() {
        scope.launch(exceptionHandler) {
            combine(
                settingsPreferencesRepository.nowPlayingStyle,
                settingsPreferencesRepository.nowPlayingBlendStyle,
                settingsPreferencesRepository.nowPlayingSeekbarStyle,
                settingsPreferencesRepository.nowPlayingShowTrackBadges,
                settingsPreferencesRepository.nowPlayingAudioReactiveBg,
            ) { style, blend, seekbar, showBadges, audioReactiveBg ->
                DataStoreNowPlayingSnapshot(style, blend, seekbar, showBadges, audioReactiveBg)
            }.distinctUntilChanged().collect { snap ->
                _nowPlayingStyle.value = snap.style
                _nowPlayingBlendStyle.value = snap.blend
                _nowPlayingSeekbarStyle.value = snap.seekbar
                _nowPlayingShowTrackBadges.value = snap.showTrackBadges
                _nowPlayingAudioReactiveBg.value = snap.audioReactiveBg
            }
        }
    }

    private fun startWallpaperTracker() {
        scope.launch(exceptionHandler) {
            combine(
                settingsPreferencesRepository.appWallpaperEnabled.distinctUntilChanged(),
                settingsPreferencesRepository.appWallpaperTransparency.distinctUntilChanged(),
                settingsPreferencesRepository.appWallpaperPath.distinctUntilChanged(),
            ) { enabled, transparency, path ->
                Triple(enabled, transparency, path)
            }.collectLatest { (enabled, transparency, path) ->
                if (!enabled || path.isNullOrBlank()) {
                    _appWallpaperState.update {
                        it.copy(
                            enabled = enabled && !path.isNullOrBlank(),
                            transparency = transparency,
                            filePath = path?.takeIf { p -> p.isNotBlank() },
                            bitmap = null,
                        )
                    }
                    return@collectLatest
                }
                val current = _appWallpaperState.value
                if ((current.filePath == path) && (current.bitmap != null)) {
                    _appWallpaperState.update { it.copy(enabled = true, transparency = transparency) }
                    return@collectLatest
                }
                val decoded = withContext(Dispatchers.IO) {
                    AppWallpaperStorage.loadBitmap(path)?.asImageBitmap()
                }
                if (decoded != null) {
                    _appWallpaperState.update {
                        it.copy(enabled = true, transparency = transparency, filePath = path, bitmap = decoded)
                    }
                } else {
                    val fileMissing = withContext(Dispatchers.IO) { !File(path).exists() }
                    _appWallpaperState.update {
                        it.copy(
                            enabled = !fileMissing && enabled,
                            transparency = transparency,
                            filePath = if (fileMissing) null else path,
                            bitmap = null,
                        )
                    }
                    if (fileMissing) {
                        settingsPreferencesRepository.setAppWallpaperPath(null)
                    }
                }
            }
        }
    }

    private fun preloadCurrentSongArtwork() {
        currentSongProvider()?.let { activeSong ->
            AlbumArtManager.getInstance(app).preload(
                activeSong.toAlbumArtRequest(),
                ArtResolutionBucket.ULTRA_RES,
            )
        }
    }
}
