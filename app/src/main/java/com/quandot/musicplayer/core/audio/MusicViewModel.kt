/** MusicViewModel — Lean facade composing domain controllers for playback, library, appearance, lyrics, DSP, WebDAV, and backup. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.StateFlow

import com.quandot.musicplayer.core.common.LibraryScanMode
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.database.MusicRepository
import com.quandot.musicplayer.core.database.SettingsPreferencesRepository
import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository
import com.quandot.musicplayer.core.network.webdav.WebDavClient
import com.quandot.musicplayer.core.network.webdav.WebDavOfflineCacheManager
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperState
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Artist
import com.quandot.musicplayer.core.model.AudiophileDspConfig
import com.quandot.musicplayer.core.model.AutoEqParser
import com.quandot.musicplayer.core.model.AutoPlayConnectMode
import com.quandot.musicplayer.core.model.ByokProviderType
import com.quandot.musicplayer.core.model.CrossfeedPreset
import com.quandot.musicplayer.core.model.DspOutputDevice
import com.quandot.musicplayer.core.model.DspPreset
import com.quandot.musicplayer.core.model.EqMode
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.FreeTranslationServerProfile
import com.quandot.musicplayer.core.model.Genre
import com.quandot.musicplayer.core.model.KeepScreenOnMode
import com.quandot.musicplayer.core.model.LibraryScanState
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.NowPlayingStyle
import com.quandot.musicplayer.core.model.PeqBand
import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot
import com.quandot.musicplayer.core.model.Playlist
import com.quandot.musicplayer.core.model.SessionRestoreMode
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SortOption
import com.quandot.musicplayer.core.model.SurroundPreset
import com.quandot.musicplayer.core.model.TrackTapAction
import com.quandot.musicplayer.core.model.TranslationProviderMode
import com.quandot.musicplayer.core.model.TranslationProviderProfile
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavConnectionResult
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.YearGroup

// ═══ Music ViewModel Facade ═══
class MusicViewModel(application: Application) : AndroidViewModel(application) {

    // ═══ Shared Dependencies & Domain Controllers ═══
    private val repository = MusicRepository(application)
    private val settingsPreferencesRepository = SettingsPreferencesRepository(application)
    private val webDavAccountRepo = WebDavAccountRepository.getInstance(application)
    private val webDavClient = WebDavClient.shared
    private val webDavOfflineCache = WebDavOfflineCacheManager.getInstance(application)
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        PDLog.e(PDLog.UI, "VM_COROUTINE_ERR", "err=${throwable.message}", throwable)
    }

    private val playback: MusicPlaybackController
    private val library: MusicLibraryController
    private val appearance: MusicAppearanceController
    private val lyrics: MusicLyricsController
    private val audioOutputDsp: MusicAudioOutputDspController
    private val webDav: MusicWebDavController
    private val backup: MusicBackupController

    init {
        playback = MusicPlaybackController(
            app = application,
            scope = viewModelScope,
            prefs = prefs,
            repository = repository,
            exceptionHandler = exceptionHandler,
            allSongsProvider = { library.allSongs.value },
            songsByIdProvider = { library.songsByIdMap.value },
            albumsProvider = { library.albums.value },
            foldersProvider = { library.folders.value },
            favoriteIdsProvider = { library.favoriteSongIds.value },
            onRecordSongPlayed = { songId -> library.recordSongPlayed(songId) },
        )
        library = MusicLibraryController(
            app = application,
            scope = viewModelScope,
            prefs = prefs,
            repository = repository,
            webDavAccountRepo = webDavAccountRepo,
            exceptionHandler = exceptionHandler,
            onLibrarySnapshotPublished = { byId, allowRestore ->
                playback.onLibrarySnapshotPublished(byId, allowRestore)
            },
            onSongDeletedFromLibrary = { songId -> playback.removeAllOccurrencesFromQueue(songId) },
            currentSongIdProvider = { playback.currentSong.value?.id },
            onCurrentSongLikedChanged = { liked -> playback.setCurrentSongLiked(liked) },
            onCancelWebDavAccountSync = { accountId -> webDav.cancelAndAwaitAccountSync(accountId) },
            onMarkWebDavSync = { accountId, started -> webDav.markSyncState(accountId, started) },
            onLocalLyricsUpdated = { lyrics.invalidateLyricsMemoryCache() },
        )
        appearance = MusicAppearanceController(
            app = application,
            scope = viewModelScope,
            prefs = prefs,
            settingsPreferencesRepository = settingsPreferencesRepository,
            exceptionHandler = exceptionHandler,
            currentSongProvider = { playback.currentSong.value },
        )
        lyrics = MusicLyricsController(
            app = application,
            scope = viewModelScope,
            prefs = prefs,
            repository = repository,
            exceptionHandler = exceptionHandler,
        )
        audioOutputDsp = MusicAudioOutputDspController(
            app = application,
            scope = viewModelScope,
            exceptionHandler = exceptionHandler,
            currentSongFlow = playback.currentSong,
            favoriteSongIdsProvider = { library.favoriteSongIds.value },
            onCurrentSongLikedSynced = { liked -> playback.setCurrentSongLiked(liked) },
            isNowPlayingTransitioningFlow = playback.isNowPlayingTransitioning,
        )
        webDav = MusicWebDavController(
            app = application,
            scope = viewModelScope,
            repository = repository,
            webDavAccountRepo = webDavAccountRepo,
            webDavClient = webDavClient,
            webDavOfflineCache = webDavOfflineCache,
            exceptionHandler = exceptionHandler,
            songsByIdProvider = { library.songsByIdMap.value },
            minAudioDurationSecProvider = { library.minAudioDurationSec.value },
            currentSongProvider = { playback.currentSong.value },
            onRefreshLibraryFromDbCache = { useDbAlbums, preloadArtwork, allowRestore ->
                library.refreshLibraryFromDbCache(useDbAlbums, preloadArtwork, allowRestore)
            },
            onPlaySong = { song, queue, source -> playback.playSong(song, queue, source) },
            onPlayAll = { songs, startIndex, source -> playback.playAll(songs, startIndex, source) },
            onShuffleAll = { songs, source -> playback.shuffleAll(songs, source) },
            onPlayNext = { song -> playback.playNext(song) },
            onAddToQueue = { song -> playback.addToQueue(song) },
            onAddSongsToQueue = { songs, source -> playback.addSongsToQueue(songs, source) },
            onSongEnriched = { enriched ->
                library.updateEnrichedSongInCatalog(enriched)
                playback.updateEnrichedSongInState(enriched)
            },
            onPurgeDeletedAccountFromQueue = { accountId ->
                playback.removeSongsMatching { song ->
                    (WebDavUrlUtils.parseWebDavInternalUri(song.contentUri.toString())?.first == accountId) ||
                        (WebDavUrlUtils.parseWebDavInternalUri(song.path)?.first == accountId)
                }
            },
            onLocalLyricsUpdated = { lyrics.invalidateLyricsMemoryCache() },
        )
        backup = MusicBackupController(
            app = application,
            scope = viewModelScope,
            prefs = prefs,
            repository = repository,
            settingsPreferencesRepository = settingsPreferencesRepository,
            webDavAccountRepo = webDavAccountRepo,
            webDavClient = webDavClient,
            webDavOfflineCache = webDavOfflineCache,
            playback = playback,
            library = library,
            appearance = appearance,
            lyrics = lyrics,
            webDav = webDav,
            exceptionHandler = exceptionHandler,
        )

        appearance.initialize()
        library.initialize()
        lyrics.initialize()
        playback.initialize()
        audioOutputDsp.initialize()
    }

    // ═══ Playback & Queue State ═══
    val currentQueue: StateFlow<List<Song>> get() = playback.currentQueue
    val currentSong: StateFlow<Song?> get() = playback.currentSong
    val currentQueueIndex: StateFlow<Int> get() = playback.currentQueueIndex
    val isPlaying: StateFlow<Boolean> get() = playback.isPlaying
    val currentPosition: StateFlow<Long> get() = playback.currentPosition
    val currentDuration: StateFlow<Long> get() = playback.currentDuration
    val playbackProgress: StateFlow<Float> get() = playback.playbackProgress
    val isShuffle: StateFlow<Boolean> get() = playback.isShuffle
    val isQueueShuffling: StateFlow<Boolean> get() = playback.isQueueShuffling
    val queueShuffleVersion: StateFlow<Long> get() = playback.queueShuffleVersion
    val repeatMode: StateFlow<Int> get() = playback.repeatMode
    val isLiked: StateFlow<Boolean> get() = playback.isLiked
    val queueSource: StateFlow<String> get() = playback.queueSource
    val playbackOptions: StateFlow<PlaybackOptionsSnapshot> get() = playback.playbackOptions
    val playbackErrorEvent: StateFlow<PlaybackErrorEvent?> get() = playback.playbackErrorEvent
    val openNowPlayingRequest: StateFlow<Boolean> get() = playback.openNowPlayingRequest
    val sleepTimerMinutes: StateFlow<Int> get() = playback.sleepTimerMinutes
    val sleepTimerRemainingSec: StateFlow<Long> get() = playback.sleepTimerRemainingSec
    val sleepTimerTargetEpochMs: StateFlow<Long> get() = playback.sleepTimerTargetEpochMs

    // ═══ Library State ═══
    val isScanning: StateFlow<Boolean> get() = library.isScanning
    val scanState: StateFlow<LibraryScanState> get() = library.scanState
    val allSongs: StateFlow<List<Song>> get() = library.allSongs
    val songsByIdMap: StateFlow<Map<Long, Song>> get() = library.songsByIdMap
    val albums: StateFlow<List<Album>> get() = library.albums
    val artists: StateFlow<List<Artist>> get() = library.artists
    val folders: StateFlow<List<Folder>> get() = library.folders
    val genres: StateFlow<List<Genre>> get() = library.genres
    val yearGroups: StateFlow<List<YearGroup>> get() = library.yearGroups
    val playlists: StateFlow<List<Playlist>> get() = library.playlists
    val favoriteSongIds: StateFlow<Set<Long>> get() = library.favoriteSongIds
    val searchQuery: StateFlow<String> get() = library.searchQuery
    val sortOption: StateFlow<SortOption> get() = library.sortOption
    val minAudioDurationSec: StateFlow<Int> get() = library.minAudioDurationSec
    val libraryScanMode: StateFlow<LibraryScanMode> get() = library.libraryScanMode
    val customScanFolders: StateFlow<Set<String>> get() = library.customScanFolders
    val safScanUris: StateFlow<Set<String>> get() = library.safScanUris

    // ═══ Appearance & Wallpaper State ═══
    val themeMode: StateFlow<String> get() = appearance.themeMode
    val colorTheme: StateFlow<AppColorTheme> get() = appearance.colorTheme
    val amoledMode: StateFlow<Boolean> get() = appearance.amoledMode
    val isLibraryGridView: StateFlow<Boolean> get() = appearance.isLibraryGridView
    val nowPlayingStyle: StateFlow<NowPlayingStyle> get() = appearance.nowPlayingStyle
    val nowPlayingBlendStyle: StateFlow<NowPlayingBlendStyle> get() = appearance.nowPlayingBlendStyle
    val nowPlayingSeekbarStyle: StateFlow<NowPlayingSeekbarStyle> get() = appearance.nowPlayingSeekbarStyle
    val nowPlayingShowTrackBadges: StateFlow<Boolean> get() = appearance.nowPlayingShowTrackBadges
    val nowPlayingAudioReactiveBg: StateFlow<Boolean> get() = appearance.nowPlayingAudioReactiveBg
    val appWallpaperState: StateFlow<AppWallpaperState> get() = appearance.appWallpaperState
    val nowPlayingPreferences: StateFlow<NowPlayingPreferences> by lazy {
        appearance.buildNowPlayingPreferencesFlow(lyrics)
    }

    // ═══ Lyrics & Translation State ═══
    val lyricsFontSize: StateFlow<String> get() = lyrics.lyricsFontSize
    val lyricsAlignment: StateFlow<String> get() = lyrics.lyricsAlignment
    val lyricsAutoScroll: StateFlow<Boolean> get() = lyrics.lyricsAutoScroll
    val lyricsAutoOpenLandscape: StateFlow<Boolean> get() = lyrics.lyricsAutoOpenLandscape
    val lyricsDelayNormalMs: StateFlow<Int> get() = lyrics.lyricsDelayNormalMs
    val lyricsDelayBluetoothMs: StateFlow<Int> get() = lyrics.lyricsDelayBluetoothMs
    val lyricsDelayBitPerfectMs: StateFlow<Int> get() = lyrics.lyricsDelayBitPerfectMs
    val lyricsAutoDownload: StateFlow<Boolean> get() = lyrics.lyricsAutoDownload
    val lyricsPreferOnline: StateFlow<Boolean> get() = lyrics.lyricsPreferOnline
    val lyricsWifiOnly: StateFlow<Boolean> get() = lyrics.lyricsWifiOnly
    val lyricsProviders: StateFlow<List<LyricsProviderConfig>> get() = lyrics.lyricsProviders
    val lyricsCacheSizeFormatted: StateFlow<String> get() = lyrics.lyricsCacheSizeFormatted
    val freeTranslationServers: StateFlow<List<FreeTranslationServerProfile>> get() = lyrics.freeTranslationServers
    val translationProviderProfiles: StateFlow<List<TranslationProviderProfile>> get() = lyrics.translationProviderProfiles
    val lyricsEnhancementConfig: StateFlow<LyricsEnhancementConfig> get() = lyrics.lyricsEnhancementConfig

    // ═══ Audio Output, USB DAC & DSP State ═══
    val currentAudioSpecs: StateFlow<String> get() = audioOutputDsp.currentAudioSpecs
    val audioOutputDiagnosticsState: StateFlow<AudioOutputUiState> get() = audioOutputDsp.audioOutputDiagnosticsState
    val audioOutputState: StateFlow<AudioOutputUiState> get() = audioOutputDsp.audioOutputState
    val audiophileDspConfig: StateFlow<AudiophileDspConfig> get() = audioOutputDsp.audiophileDspConfig
    val dspConnectedOutputDevice: StateFlow<DspOutputDevice> get() = audioOutputDsp.dspConnectedOutputDevice
    val dspSelectedOutputDevice: StateFlow<DspOutputDevice> get() = audioOutputDsp.dspSelectedOutputDevice
    val customDspPresets: StateFlow<List<DspPreset>> get() = audioOutputDsp.customDspPresets
    val isAudiophileDspActive: StateFlow<Boolean> get() = audioOutputDsp.isAudiophileDspActive

    // ═══ WebDAV & Backup State ═══
    val webDavAccounts: StateFlow<List<WebDavAccount>> get() = webDav.webDavAccounts
    val webDavCacheSizeBytes: StateFlow<Long> get() = webDav.webDavCacheSizeBytes
    val webDavCacheAutoCleanEnabled: StateFlow<Boolean> get() = webDav.webDavCacheAutoCleanEnabled
    val webDavCacheMaxSizeMb: StateFlow<Int> get() = webDav.webDavCacheMaxSizeMb
    val webDavSyncingAccountIds: StateFlow<Set<String>> get() = webDav.webDavSyncingAccountIds
    val isBackupProcessing: StateFlow<Boolean> get() = backup.isBackupProcessing
    val backupOperationEvent: StateFlow<BackupOperationEvent?> get() = backup.backupOperationEvent

    // ═══ Playback & Queue Actions ═══
    fun setUiVisible(visible: Boolean) = playback.setUiVisible(visible)
    fun setNowPlayingExpanded(expanded: Boolean) = playback.setNowPlayingExpanded(expanded)
    fun setNowPlayingTransitioning(transitioning: Boolean) = playback.setNowPlayingTransitioning(transitioning)
    fun handleExternalAudioIntent(intent: Intent?) = playback.handleExternalAudioIntent(intent)
    fun consumeOpenNowPlayingRequest() = playback.consumeOpenNowPlayingRequest()
    fun consumePlaybackErrorEvent() = playback.consumePlaybackErrorEvent()
    fun playSong(song: Song, queue: List<Song> = allSongs.value, sourceName: String = DEFAULT_QUEUE_SOURCE) =
        playback.playSong(song, queue, sourceName)
    fun playSongFromTap(song: Song, queue: List<Song> = allSongs.value, sourceName: String = DEFAULT_QUEUE_SOURCE) =
        playback.playSongFromTap(song, queue, sourceName)
    fun playSongFromQueue(song: Song) = playback.playSongFromQueue(song)
    fun playSongFromQueue(index: Int, song: Song) = playback.playSongFromQueue(index, song)
    fun playAll(songs: List<Song>, startIndex: Int = 0, sourceName: String = DEFAULT_QUEUE_SOURCE) =
        playback.playAll(songs, startIndex, sourceName)
    fun shuffleAll(songs: List<Song>, sourceName: String = DEFAULT_QUEUE_SOURCE) =
        playback.shuffleAll(songs, sourceName)
    fun playNext(song: Song) = playback.playNext(song)
    fun addToQueue(song: Song) = playback.addToQueue(song)
    fun addSongsToQueue(songs: List<Song>, sourceName: String? = null): Int =
        playback.addSongsToQueue(songs, sourceName)
    fun removeFromQueue(index: Int) = playback.removeFromQueue(index)
    fun removeFromQueue(song: Song) = playback.removeFromQueue(song)
    fun reorderQueue(fromIndex: Int, toIndex: Int) = playback.reorderQueue(fromIndex, toIndex)
    fun reorderQueueMoves(moves: List<Pair<Int, Int>>) = playback.reorderQueueMoves(moves)
    fun togglePlayPause() = playback.togglePlayPause()
    fun stopAndReset() = playback.stopAndReset()
    fun skipNext() = playback.skipNext()
    fun skipPrevious() = playback.skipPrevious()
    fun seekToProgress(progress: Float) = playback.seekToProgress(progress)
    fun seekToPositionMs(positionMs: Long) = playback.seekToPositionMs(positionMs)
    fun toggleShuffle() = playback.toggleShuffle()
    fun toggleRepeat() = playback.toggleRepeat()
    fun setSleepTimer(minutes: Int) = playback.setSleepTimer(minutes)
    fun setSleepTimerUntil(hour: Int, minute: Int): Long = playback.setSleepTimerUntil(hour, minute)
    fun setSessionRestoreMode(mode: SessionRestoreMode) = playback.setSessionRestoreMode(mode)
    fun setTrackTapAction(action: TrackTapAction) = playback.setTrackTapAction(action)
    fun setHeadsetControlsEnabled(enabled: Boolean) = playback.setHeadsetControlsEnabled(enabled)
    fun setAutoPlayConnectMode(mode: AutoPlayConnectMode) = playback.setAutoPlayConnectMode(mode)
    fun setPauseOnDisconnect(enabled: Boolean) = playback.setPauseOnDisconnect(enabled)
    fun setKeepScreenOnMode(mode: KeepScreenOnMode) = playback.setKeepScreenOnMode(mode)

    // ═══ Library, Playlists & History Actions ═══
    fun onPermissionGranted(allowAutoScan: Boolean = false) = library.onPermissionGranted(allowAutoScan)
    fun cancelLibraryScan() = library.cancelLibraryScan()
    fun loadMusic(
        forceRescan: Boolean = false,
        clearArtCache: Boolean = false,
        silent: Boolean = false,
        fullMetadataRefresh: Boolean = false,
    ) = library.loadMusic(forceRescan, clearArtCache, silent, fullMetadataRefresh)
    fun updateSearchQuery(query: String) = library.updateSearchQuery(query)
    fun updateSortOption(option: SortOption) = library.updateSortOption(option)
    fun setMinAudioDurationSec(seconds: Int) = library.setMinAudioDurationSec(seconds)
    fun setLibraryScanMode(mode: LibraryScanMode) = library.setLibraryScanMode(mode)
    fun addCustomScanFolder(folderPath: String?, safTreeUri: Uri?) = library.addCustomScanFolder(folderPath, safTreeUri)
    fun removeCustomScanFolder(folderPath: String) = library.removeCustomScanFolder(folderPath)
    fun toggleLike() = library.toggleLike()
    fun toggleLikeSong(song: Song) = library.toggleLikeSong(song)
    fun createPlaylist(name: String, onCreated: ((Long) -> Unit)? = null) = library.createPlaylist(name, onCreated)
    fun createPlaylistWithSongs(name: String, songs: List<Song>, onCreated: ((Long) -> Unit)? = null) =
        library.createPlaylistWithSongs(name, songs, onCreated)
    fun deletePlaylist(playlistId: Long) = library.deletePlaylist(playlistId)
    fun renamePlaylist(playlistId: Long, newName: String) = library.renamePlaylist(playlistId, newName)
    fun addSongToPlaylist(playlistId: Long, songId: Long) = library.addSongToPlaylist(playlistId, songId)
    fun removeSongFromPlaylist(playlistId: Long, songId: Long) = library.removeSongFromPlaylist(playlistId, songId)
    suspend fun updatePlaylistSongs(playlistId: Long, orderedSongIds: List<Long>): Boolean =
        library.updatePlaylistSongs(playlistId, orderedSongIds)
    fun clearPlaybackHistory() = library.clearPlaybackHistory()
    fun removeSongFromPlaybackHistory(songId: Long) = library.removeSongFromPlaybackHistory(songId)
    suspend fun getSongsForPlaylist(playlistId: Long): List<Song> = library.getSongsForPlaylist(playlistId)
    suspend fun getHistoryPlayCounts(): Map<Long, Int> = library.getHistoryPlayCounts()
    fun deleteSongFromDevice(song: Song, onNeedPermission: (IntentSender) -> Unit, onCompleted: (Boolean) -> Unit) =
        library.deleteSongFromDevice(song, onNeedPermission, onCompleted)
    fun finalizeSongDeletion(song: Song) = library.finalizeSongDeletion(song)

    // ═══ Appearance & Wallpaper Actions ═══
    fun setThemeMode(mode: String) = appearance.setThemeMode(mode)
    fun setColorTheme(theme: AppColorTheme) = appearance.setColorTheme(theme)
    fun setAmoledMode(enabled: Boolean) = appearance.setAmoledMode(enabled)
    fun setLibraryGridView(isGrid: Boolean) = appearance.setLibraryGridView(isGrid)
    fun setNowPlayingStyle(style: NowPlayingStyle) = appearance.setNowPlayingStyle(style)
    fun setNowPlayingBlendStyle(style: NowPlayingBlendStyle) = appearance.setNowPlayingBlendStyle(style)
    fun setNowPlayingSeekbarStyle(style: NowPlayingSeekbarStyle) = appearance.setNowPlayingSeekbarStyle(style)
    fun setNowPlayingShowTrackBadges(enabled: Boolean) = appearance.setNowPlayingShowTrackBadges(enabled)
    fun setNowPlayingAudioReactiveBg(enabled: Boolean) = appearance.setNowPlayingAudioReactiveBg(enabled)
    suspend fun setAppWallpaperFromUri(uri: Uri): Boolean = appearance.setAppWallpaperFromUri(uri)
    fun setAppWallpaperEnabled(enabled: Boolean) = appearance.setAppWallpaperEnabled(enabled)
    fun previewAppWallpaperTransparency(transparency: Float) = appearance.previewAppWallpaperTransparency(transparency)
    fun commitAppWallpaperTransparency(transparency: Float) = appearance.commitAppWallpaperTransparency(transparency)
    fun clearAppWallpaper() = appearance.clearAppWallpaper()

    // ═══ Lyrics & Translation Actions ═══
    fun setLyricsFontSize(size: String) = lyrics.setLyricsFontSize(size)
    fun setLyricsAlignment(alignment: String) = lyrics.setLyricsAlignment(alignment)
    fun setLyricsAutoScroll(enabled: Boolean) = lyrics.setLyricsAutoScroll(enabled)
    fun setLyricsAutoOpenLandscape(enabled: Boolean) = lyrics.setLyricsAutoOpenLandscape(enabled)
    fun setLyricsDelayNormalMs(delayMs: Int) = lyrics.setLyricsDelayNormalMs(delayMs)
    fun setLyricsDelayBluetoothMs(delayMs: Int) = lyrics.setLyricsDelayBluetoothMs(delayMs)
    fun setLyricsDelayBitPerfectMs(delayMs: Int) = lyrics.setLyricsDelayBitPerfectMs(delayMs)
    fun getSongLyricsDelayMs(song: Song, delays: Map<String, Int> = lyrics.songLyricsDelays.value): Int =
        lyrics.getSongLyricsDelayMs(song, delays)
    fun setSongLyricsDelayMs(song: Song, delayMs: Int) = lyrics.setSongLyricsDelayMs(song, delayMs)
    fun setLyricsAutoDownload(enabled: Boolean) = lyrics.setLyricsAutoDownload(enabled)
    fun setLyricsPreferOnline(enabled: Boolean) = lyrics.setLyricsPreferOnline(enabled)
    fun setLyricsWifiOnly(enabled: Boolean) = lyrics.setLyricsWifiOnly(enabled)
    fun setLyricsProviderEnabled(id: String, enabled: Boolean) = lyrics.setLyricsProviderEnabled(id, enabled)
    fun moveLyricsProvider(id: String, delta: Int) = lyrics.moveLyricsProvider(id, delta)
    fun refreshLyricsCacheSize() = lyrics.refreshLyricsCacheSize()
    fun notifyLyricsCacheUpdated() = lyrics.notifyLyricsCacheUpdated()
    fun clearLyricsCache() = lyrics.clearLyricsCache()
    fun setLyricsAutoTransliterate(enabled: Boolean) = lyrics.setLyricsAutoTransliterate(enabled)
    fun setLyricsKeepPinyinDiacritics(keep: Boolean) = lyrics.setLyricsKeepPinyinDiacritics(keep)
    fun setLyricsAutoTranslate(enabled: Boolean) = lyrics.setLyricsAutoTranslate(enabled)
    fun setLyricsTargetLanguage(langCode: String) = lyrics.setLyricsTargetLanguage(langCode)
    fun setLyricsProviderMode(mode: TranslationProviderMode) = lyrics.setLyricsProviderMode(mode)
    fun saveFreeTranslationServer(draft: FreeTranslationServerProfile, onSaved: () -> Unit = {}) =
        lyrics.saveFreeTranslationServer(draft, onSaved)
    fun selectFreeTranslationServer(serverId: String) = lyrics.selectFreeTranslationServer(serverId)
    fun deleteFreeTranslationServer(serverId: String) = lyrics.deleteFreeTranslationServer(serverId)
    suspend fun getTranslationProviderApiKey(profileId: String): String = lyrics.getTranslationProviderApiKey(profileId)
    suspend fun testDraftFreeTranslationEndpoint(customEndpoint: String): Result<String> =
        lyrics.testDraftFreeTranslationEndpoint(customEndpoint)
    suspend fun testDraftTranslationProvider(
        providerType: ByokProviderType,
        model: String,
        baseUrl: String,
        apiKey: String,
    ): Result<String> = lyrics.testDraftTranslationProvider(providerType, model, baseUrl, apiKey)
    fun saveTranslationProviderProfile(
        draft: TranslationProviderProfile,
        apiKey: String?,
        activateByok: Boolean = false,
        onError: (Throwable) -> Unit = {},
        onSaved: () -> Unit = {},
    ) = lyrics.saveTranslationProviderProfile(draft, apiKey, activateByok, onError, onSaved)
    fun selectTranslationProviderProfile(profileId: String) = lyrics.selectTranslationProviderProfile(profileId)
    fun deleteTranslationProviderProfile(profileId: String) = lyrics.deleteTranslationProviderProfile(profileId)

    // ═══ USB DAC & Audiophile DSP Actions ═══
    fun setUsbDirectEnabled(enabled: Boolean) = audioOutputDsp.setUsbDirectEnabled(enabled)
    fun requestUsbDacPermission() = audioOutputDsp.requestUsbDacPermission()
    fun setUsbWarmUpMs(ms: Int) = audioOutputDsp.setUsbWarmUpMs(ms)
    fun setUsbIdleTimeoutSec(sec: Int) = audioOutputDsp.setUsbIdleTimeoutSec(sec)
    fun setUsbMaxVolumeSteps(steps: Int) = audioOutputDsp.setUsbMaxVolumeSteps(steps)
    fun setUsbKeepAliveAudioEnabled(enabled: Boolean) = audioOutputDsp.setUsbKeepAliveAudioEnabled(enabled)
    fun setUsbDsdMode(mode: Int) = audioOutputDsp.setUsbDsdMode(mode)
    fun setUsbDsdGainCompensationDb(gainDb: Float) = audioOutputDsp.setUsbDsdGainCompensationDb(gainDb)
    fun setUsbDitherEnabled(enabled: Boolean) = audioOutputDsp.setUsbDitherEnabled(enabled)
    fun setUsbResamplerQuality(quality: Int) = audioOutputDsp.setUsbResamplerQuality(quality)
    fun refreshUsbDacTelemetry() = audioOutputDsp.refreshUsbDacTelemetry()

    fun selectDspOutputDevice(device: DspOutputDevice) = audioOutputDsp.selectDspOutputDevice(device)
    fun refreshDspConnectedOutputDevice() = audioOutputDsp.refreshDspConnectedOutputDevice()
    fun setDspMasterEnabled(enabled: Boolean) = audioOutputDsp.setDspMasterEnabled(enabled)
    fun setDspEqModeEnabled(mode: EqMode, enabled: Boolean) = audioOutputDsp.setDspEqModeEnabled(mode, enabled)
    fun setDspGraphicPreampDb(preampDb: Float) = audioOutputDsp.setDspGraphicPreampDb(preampDb)
    fun setDspGraphicBandGain(index: Int, gainDb: Float) = audioOutputDsp.setDspGraphicBandGain(index, gainDb)
    fun resetDspGraphicEqToFlat() = audioOutputDsp.resetDspGraphicEqToFlat()
    fun setDspParametricPreampDb(preampDb: Float) = audioOutputDsp.setDspParametricPreampDb(preampDb)
    fun updateDspParametricBand(index: Int, transform: (PeqBand) -> PeqBand) =
        audioOutputDsp.updateDspParametricBand(index, transform)
    fun resetDspParametricBand(index: Int) = audioOutputDsp.resetDspParametricBand(index)
    fun resetDspParametricEqToFlat() = audioOutputDsp.resetDspParametricEqToFlat()
    fun setDspCrossfeedEnabled(enabled: Boolean) = audioOutputDsp.setDspCrossfeedEnabled(enabled)
    fun setDspCrossfeedPreset(preset: CrossfeedPreset) = audioOutputDsp.setDspCrossfeedPreset(preset)
    fun setDspCrossfeedParams(cutoffHz: Float, feedDb: Float) = audioOutputDsp.setDspCrossfeedParams(cutoffHz, feedDb)
    fun resetDspCrossfeed() = audioOutputDsp.resetDspCrossfeed()
    fun setDspBalanceDb(balanceDb: Float) = audioOutputDsp.setDspBalanceDb(balanceDb)
    fun setDspMonoFoldDown(enabled: Boolean) = audioOutputDsp.setDspMonoFoldDown(enabled)
    fun setDspSwapChannels(enabled: Boolean) = audioOutputDsp.setDspSwapChannels(enabled)
    fun setDspInvertPhase(enabled: Boolean) = audioOutputDsp.setDspInvertPhase(enabled)
    fun setDspLimiterEnabled(enabled: Boolean) = audioOutputDsp.setDspLimiterEnabled(enabled)
    fun resetDspStereoTools() = audioOutputDsp.resetDspStereoTools()
    fun setDspCompressorEnabled(enabled: Boolean) = audioOutputDsp.setDspCompressorEnabled(enabled)
    fun setDspCompressorAttackMs(attackMs: Float) = audioOutputDsp.setDspCompressorAttackMs(attackMs)
    fun setDspCompressorReleaseMs(releaseMs: Float) = audioOutputDsp.setDspCompressorReleaseMs(releaseMs)
    fun setDspCompressorRatio(ratio: Float) = audioOutputDsp.setDspCompressorRatio(ratio)
    fun setDspCompressorFreqHz(freqHz: Float) = audioOutputDsp.setDspCompressorFreqHz(freqHz)
    fun setDspCompressorThresholdDb(thresholdDb: Float) = audioOutputDsp.setDspCompressorThresholdDb(thresholdDb)
    fun setDspCompressorGainDb(gainDb: Float) = audioOutputDsp.setDspCompressorGainDb(gainDb)
    fun resetDspCompressor() = audioOutputDsp.resetDspCompressor()
    fun setDspSurroundEnabled(enabled: Boolean) = audioOutputDsp.setDspSurroundEnabled(enabled)
    fun setDspSurroundPreset(preset: SurroundPreset) = audioOutputDsp.setDspSurroundPreset(preset)
    fun setDspSurroundWidth(width: Float) = audioOutputDsp.setDspSurroundWidth(width)
    fun resetDspSurround() = audioOutputDsp.resetDspSurround()
    fun applyDspPreset(preset: DspPreset) = audioOutputDsp.applyDspPreset(preset)
    fun selectDspCustomPresetSlot(mode: EqMode) = audioOutputDsp.selectDspCustomPresetSlot(mode)
    fun saveCustomDspPreset(name: String, mode: EqMode): DspPreset? = audioOutputDsp.saveCustomDspPreset(name, mode)
    fun deleteCustomDspPreset(presetId: String) = audioOutputDsp.deleteCustomDspPreset(presetId)
    fun importGraphicEqText(rawText: String, presetName: String? = null): AutoEqParser.GraphicSnapResult? =
        audioOutputDsp.importGraphicEqText(rawText, presetName)
    fun exportGraphicEqText(): String = audioOutputDsp.exportGraphicEqText()
    fun importAutoEqText(rawText: String, presetName: String? = null): AutoEqParser.ParseResult? =
        audioOutputDsp.importAutoEqText(rawText, presetName)
    fun exportParametricEqText(): String = audioOutputDsp.exportParametricEqText()

    // ═══ WebDAV & Backup Actions ═══
    suspend fun getWebDavAccountPassword(accountId: String): String = webDav.getWebDavAccountPassword(accountId)
    fun saveWebDavAccount(
        account: WebDavAccount,
        password: String?,
        onError: ((Throwable) -> Unit)? = null,
        onSaved: ((WebDavAccount) -> Unit)? = null,
    ) = webDav.saveWebDavAccount(account, password, onError, onSaved)
    fun deleteWebDavAccount(accountId: String) = webDav.deleteWebDavAccount(accountId)
    suspend fun testWebDavConnection(
        account: WebDavAccount,
        password: String,
        allowStoredFallback: Boolean = true,
    ): WebDavConnectionResult = webDav.testWebDavConnection(account, password, allowStoredFallback)
    suspend fun listWebDavDirectory(
        accountId: String,
        remotePath: String,
        forceRefresh: Boolean = false,
    ): Result<Pair<List<WebDavEntry>, Boolean>> = webDav.listWebDavDirectory(accountId, remotePath, forceRefresh)
    fun toggleWebDavScanFolder(accountId: String, remotePath: String, onToggled: ((Boolean) -> Unit)? = null) =
        webDav.toggleWebDavScanFolder(accountId, remotePath, onToggled)
    fun buildWebDavSongForBrowse(account: WebDavAccount, entry: WebDavEntry): Song =
        webDav.buildWebDavSongForBrowse(account, entry)
    fun playWebDavTrack(
        account: WebDavAccount,
        entry: WebDavEntry,
        folderEntries: List<WebDavEntry>,
        folderDisplayName: String,
    ) = webDav.playWebDavTrack(account, entry, folderEntries, folderDisplayName)
    fun playWebDavEntryNext(account: WebDavAccount, entry: WebDavEntry) = webDav.playWebDavEntryNext(account, entry)
    fun addWebDavEntryToQueue(account: WebDavAccount, entry: WebDavEntry) = webDav.addWebDavEntryToQueue(account, entry)
    fun playAllWebDavEntries(
        account: WebDavAccount,
        folderEntries: List<WebDavEntry>,
        folderDisplayName: String,
    ) = webDav.playAllWebDavEntries(account, folderEntries, folderDisplayName)
    fun shuffleWebDavEntries(
        account: WebDavAccount,
        folderEntries: List<WebDavEntry>,
        folderDisplayName: String,
    ) = webDav.shuffleWebDavEntries(account, folderEntries, folderDisplayName)
    fun addWebDavEntriesToQueue(
        account: WebDavAccount,
        folderEntries: List<WebDavEntry>,
        folderDisplayName: String,
    ): Int = webDav.addWebDavEntriesToQueue(account, folderEntries, folderDisplayName)
    fun setWebDavCacheAutoCleanEnabled(enabled: Boolean) = webDav.setWebDavCacheAutoCleanEnabled(enabled)
    fun setWebDavCacheMaxSizeMb(limitMb: Int) = webDav.setWebDavCacheMaxSizeMb(limitMb)
    fun refreshWebDavOfflineCacheSize() = webDav.refreshWebDavOfflineCacheSize()
    fun clearWebDavOfflineCache() = webDav.clearWebDavOfflineCache()

    fun exportBackupToUri(targetUri: Uri) = backup.exportBackupToUri(targetUri)
    fun importBackupFromUri(sourceUri: Uri) = backup.importBackupFromUri(sourceUri)
    fun consumeBackupOperationEvent(eventId: Long) = backup.consumeBackupOperationEvent(eventId)

    // ═══ Lifecycle Cleanup ═══
    override fun onCleared() {
        webDav.release()
        library.release()
        playback.release()
    }
}
