/** MusicBackupController — Encrypted v2 backup export and off-main-thread v2/legacy restore orchestrator. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.media3.common.Player
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

import com.quandot.musicplayer.core.bluetooth.KEY_AUTO_MATCH_ENABLED
import com.quandot.musicplayer.core.bluetooth.KEY_AUTO_SWITCH_TO_LDAC
import com.quandot.musicplayer.core.bluetooth.KEY_BIT_DEPTH_POLICY
import com.quandot.musicplayer.core.bluetooth.KEY_BT_WARMUP_MS
import com.quandot.musicplayer.core.bluetooth.KEY_FORCE_STEREO
import com.quandot.musicplayer.core.bluetooth.KEY_KEEP_CONFIG_ENABLED
import com.quandot.musicplayer.core.bluetooth.KEY_MATCH_BIT_DEPTH
import com.quandot.musicplayer.core.bluetooth.KEY_MATCH_SAMPLE_RATE
import com.quandot.musicplayer.core.bluetooth.KEY_PREFERRED_LDAC_QUALITY
import com.quandot.musicplayer.core.bluetooth.PlayDepthBluetoothCodecManager
import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.AppWallpaperStorage
import com.quandot.musicplayer.core.common.BackupEnvelopeCodec
import com.quandot.musicplayer.core.common.BackupErrorKind
import com.quandot.musicplayer.core.common.BackupFormatException
import com.quandot.musicplayer.core.common.BackupLyricsByokKeys
import com.quandot.musicplayer.core.common.BackupWebDavAccount
import com.quandot.musicplayer.core.common.DecodedBackupPayload
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.SharedPrefsUpdatePreferencesStore
import com.quandot.musicplayer.core.common.decodeSongLyricsDelays
import com.quandot.musicplayer.core.common.encodeSongLyricsDelays
import com.quandot.musicplayer.core.database.MusicRepository
import com.quandot.musicplayer.core.database.SettingsPreferencesRepository
import com.quandot.musicplayer.core.network.webdav.WebDavAccountRepository
import com.quandot.musicplayer.core.network.webdav.WebDavClient
import com.quandot.musicplayer.core.network.webdav.WebDavHttpClientFactory
import com.quandot.musicplayer.core.network.webdav.WebDavOfflineCacheManager

import com.quandot.musicplayer.core.bluetooth.model.BT_WARMUP_OPTIONS_MS
import com.quandot.musicplayer.core.bluetooth.model.BitDepthMatchPolicy
import com.quandot.musicplayer.core.bluetooth.model.DEFAULT_BT_WARMUP_MS
import com.quandot.musicplayer.core.bluetooth.model.LdacAutoMatchSettings
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.model.AudioFocusMode
import com.quandot.musicplayer.core.model.AudiophileDspCodec
import com.quandot.musicplayer.core.model.AutoPlayConnectMode
import com.quandot.musicplayer.core.model.ByokProviderType
import com.quandot.musicplayer.core.model.FreeTranslationServerProfile
import com.quandot.musicplayer.core.model.KeepScreenOnMode
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.NowPlayingStyle
import com.quandot.musicplayer.core.model.OnQueueEndMode
import com.quandot.musicplayer.core.model.PREF_AUDIO_FOCUS_MODE
import com.quandot.musicplayer.core.model.PREF_AUTO_PLAY_CONNECT_MODE
import com.quandot.musicplayer.core.model.PREF_FADE_ON_PLAY_PAUSE
import com.quandot.musicplayer.core.model.PREF_GAPLESS_PLAYBACK
import com.quandot.musicplayer.core.model.PREF_HEADSET_CONTROLS_ENABLED
import com.quandot.musicplayer.core.model.PREF_KEEP_SCREEN_ON_MODE
import com.quandot.musicplayer.core.model.PREF_KEEP_SHUFFLE_ON_SELECT
import com.quandot.musicplayer.core.model.PREF_ON_QUEUE_END
import com.quandot.musicplayer.core.model.PREF_PAUSE_ON_DISCONNECT
import com.quandot.musicplayer.core.model.PREF_SESSION_RESTORE_MODE
import com.quandot.musicplayer.core.model.PREF_SKIP_SILENCE
import com.quandot.musicplayer.core.model.PREF_TRACK_TAP_ACTION
import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot
import com.quandot.musicplayer.core.model.PlaybackOptionsStore
import com.quandot.musicplayer.core.model.SessionRestoreMode
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.SortOption
import com.quandot.musicplayer.core.model.TrackTapAction
import com.quandot.musicplayer.core.model.TranslationProviderMode
import com.quandot.musicplayer.core.model.WebDavAccount

// ═══ Constants & Pure Backup Helpers ═══
private const val STREAM_READ_BUFFER_BYTES = 8_192
private const val LYRICS_DELAY_MIN_MS = -2_000
private const val LYRICS_DELAY_MAX_MS = 2_000

internal fun resolveStrippedBackupDisplayName(displayName: String?): String? {
    val trimmed = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        trimmed.endsWith(".backup.bin", ignoreCase = true) -> trimmed.dropLast(".bin".length)
        trimmed.endsWith(".backup.json", ignoreCase = true) -> trimmed.dropLast(".json".length)
        else -> null
    }
}

internal fun writeBluetoothBackupSettings(settingsObj: JSONObject, bt: LdacAutoMatchSettings) {
    val clean = bt.sanitized()
    settingsObj.put(KEY_AUTO_MATCH_ENABLED, clean.autoMatchEnabled)
    settingsObj.put(KEY_MATCH_SAMPLE_RATE, clean.matchSampleRate)
    settingsObj.put(KEY_MATCH_BIT_DEPTH, clean.matchBitDepth)
    settingsObj.put(KEY_BIT_DEPTH_POLICY, clean.bitDepthPolicy.name)
    settingsObj.put(KEY_PREFERRED_LDAC_QUALITY, clean.preferredLdacQuality.name)
    settingsObj.put(KEY_FORCE_STEREO, clean.forceStereo)
    settingsObj.put(KEY_BT_WARMUP_MS, clean.warmUpMs)
    settingsObj.put(KEY_KEEP_CONFIG_ENABLED, clean.keepConfigEnabled)
    settingsObj.put(KEY_AUTO_SWITCH_TO_LDAC, clean.autoSwitchToLdac)
}

internal fun parseBluetoothBackupSettings(
    settingsObj: JSONObject,
    base: LdacAutoMatchSettings = LdacAutoMatchSettings(),
): Pair<LdacAutoMatchSettings, Boolean> = parseBluetoothBackupSettings(
    hasKey = settingsObj::has,
    getBool = { key, fallback -> settingsObj.optBoolean(key, fallback) },
    getInt = { key, fallback -> settingsObj.optInt(key, fallback) },
    getString = { key, fallback -> settingsObj.optString(key, fallback) },
    base = base,
)

internal fun parseBluetoothBackupSettings(
    hasKey: (String) -> Boolean,
    getBool: (String, Boolean) -> Boolean,
    getInt: (String, Int) -> Int,
    getString: (String, String) -> String,
    base: LdacAutoMatchSettings = LdacAutoMatchSettings(),
): Pair<LdacAutoMatchSettings, Boolean> {
    var updated = base
    var anyPresent = false

    if (hasKey(KEY_AUTO_MATCH_ENABLED)) {
        updated = updated.copy(autoMatchEnabled = getBool(KEY_AUTO_MATCH_ENABLED, base.autoMatchEnabled))
        anyPresent = true
    }
    if (hasKey(KEY_MATCH_SAMPLE_RATE)) {
        updated = updated.copy(matchSampleRate = getBool(KEY_MATCH_SAMPLE_RATE, base.matchSampleRate))
        anyPresent = true
    }
    if (hasKey(KEY_MATCH_BIT_DEPTH)) {
        updated = updated.copy(matchBitDepth = getBool(KEY_MATCH_BIT_DEPTH, base.matchBitDepth))
        anyPresent = true
    }
    if (hasKey(KEY_BIT_DEPTH_POLICY)) {
        val rawPolicy = getString(KEY_BIT_DEPTH_POLICY, "")
        val parsedPolicy = when (rawPolicy) {
            "MINIMUM_24_BIT" -> BitDepthMatchPolicy.MINIMUM_32_BIT
            else -> BitDepthMatchPolicy.entries.firstOrNull { it.name == rawPolicy } ?: base.bitDepthPolicy
        }
        updated = updated.copy(bitDepthPolicy = parsedPolicy)
        anyPresent = true
    }
    if (hasKey(KEY_PREFERRED_LDAC_QUALITY)) {
        val rawQuality = getString(KEY_PREFERRED_LDAC_QUALITY, "")
        val parsedQuality = LdacQuality.entries.firstOrNull { it.name == rawQuality } ?: base.preferredLdacQuality
        updated = updated.copy(preferredLdacQuality = parsedQuality)
        anyPresent = true
    }
    if (hasKey(KEY_FORCE_STEREO)) {
        updated = updated.copy(forceStereo = getBool(KEY_FORCE_STEREO, base.forceStereo))
        anyPresent = true
    }
    if (hasKey(KEY_BT_WARMUP_MS)) {
        val rawWarmUp = getInt(KEY_BT_WARMUP_MS, base.warmUpMs)
        val warmUp = BT_WARMUP_OPTIONS_MS.firstOrNull { it == rawWarmUp } ?: DEFAULT_BT_WARMUP_MS
        updated = updated.copy(warmUpMs = warmUp)
        anyPresent = true
    }
    if (hasKey(KEY_KEEP_CONFIG_ENABLED)) {
        updated = updated.copy(keepConfigEnabled = getBool(KEY_KEEP_CONFIG_ENABLED, base.keepConfigEnabled))
        anyPresent = true
    }
    if (hasKey(KEY_AUTO_SWITCH_TO_LDAC)) {
        updated = updated.copy(autoSwitchToLdac = getBool(KEY_AUTO_SWITCH_TO_LDAC, base.autoSwitchToLdac))
        anyPresent = true
    }
    return updated.sanitized() to anyPresent
}

internal fun readBoundedUtf8Text(input: InputStream, maxBytes: Int = MAX_BACKUP_FILE_BYTES): String {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(STREAM_READ_BUFFER_BYTES)
    var total = 0
    while (true) {
        val read = input.read(buf)
        if (read <= 0) break
        total += read
        if (total > maxBytes) {
            throw BackupFormatException(BackupErrorKind.INVALID_FORMAT, "Backup file exceeds maximum allowed size ($maxBytes bytes)")
        }
        out.write(buf, 0, read)
    }
    return out.toString(Charsets.UTF_8.name())
}

// ═══ Backup Controller ═══
internal class MusicBackupController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val prefs: SharedPreferences,
    private val repository: MusicRepository,
    private val settingsPreferencesRepository: SettingsPreferencesRepository,
    private val webDavAccountRepo: WebDavAccountRepository,
    private val webDavClient: WebDavClient,
    private val webDavOfflineCache: WebDavOfflineCacheManager,
    private val playback: MusicPlaybackController,
    private val library: MusicLibraryController,
    private val appearance: MusicAppearanceController,
    private val lyrics: MusicLyricsController,
    private val webDav: MusicWebDavController,
    private val exceptionHandler: CoroutineExceptionHandler,
) {
    private val _isBackupProcessing = MutableStateFlow(false)
    val isBackupProcessing: StateFlow<Boolean> = _isBackupProcessing.asStateFlow()

    private val _backupOperationEvent = MutableStateFlow<BackupOperationEvent?>(null)
    val backupOperationEvent: StateFlow<BackupOperationEvent?> = _backupOperationEvent.asStateFlow()

    private val operationMutex = Mutex()
    private val backupEventIdCounter = AtomicLong(1L)

    @Volatile
    private var operationJob: Job? = null

    @Volatile
    private var restoreByokKeysCountHolder: Int = 0

    // ═══ Public Actions ═══
    fun consumeBackupOperationEvent(eventId: Long) {
        if (_backupOperationEvent.value?.id == eventId) _backupOperationEvent.value = null
    }

    fun exportBackupToUri(targetUri: Uri) {
        if (operationJob?.isActive == true) return
        operationJob = scope.launch(exceptionHandler) {
            operationMutex.withLock {
                _isBackupProcessing.value = true
                try {
                    val backupJson = buildBackupJsonString()
                    withContext(Dispatchers.IO) {
                        app.contentResolver.openOutputStream(targetUri)?.bufferedWriter(Charsets.UTF_8)?.use {
                            it.write(backupJson)
                        } ?: error("Cannot open output stream")
                        stripForcedBackupExtensionIfNeeded(targetUri)
                    }
                    _backupOperationEvent.value = BackupOperationEvent.ExportSuccess(backupEventIdCounter.getAndIncrement())
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    PDLog.e(PDLog.UI, "BACKUP_CREATE_ERR", "err=${t.message}", t)
                    _backupOperationEvent.value = BackupOperationEvent.Failure(backupEventIdCounter.getAndIncrement(), t.message ?: "error")
                } finally {
                    _isBackupProcessing.value = false
                }
            }
        }
    }

    fun importBackupFromUri(sourceUri: Uri) {
        if (operationJob?.isActive == true) return
        operationJob = scope.launch(exceptionHandler) {
            operationMutex.withLock {
                _isBackupProcessing.value = true
                try {
                    val jsonContent = withContext(Dispatchers.IO) {
                        app.contentResolver.openInputStream(sourceUri)?.use { readBoundedUtf8Text(it, MAX_BACKUP_FILE_BYTES) }
                            ?: error("Cannot open input stream")
                    }
                    val result = restoreFromBackupDetailed(jsonContent)
                    _backupOperationEvent.value = BackupOperationEvent.RestoreSuccess(backupEventIdCounter.getAndIncrement(), result)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: BackupFormatException) {
                    PDLog.e(PDLog.UI, "BACKUP_RESTORE_FORMAT_ERR", "kind=${err.kind} err=${err.message}", err)
                    _backupOperationEvent.value = BackupOperationEvent.FormatError(backupEventIdCounter.getAndIncrement(), err.kind)
                } catch (t: Throwable) {
                    PDLog.e(PDLog.UI, "BACKUP_RESTORE_ERR", "err=${t.message}", t)
                    _backupOperationEvent.value = BackupOperationEvent.Failure(backupEventIdCounter.getAndIncrement(), t.message ?: "error")
                } finally {
                    _isBackupProcessing.value = false
                }
            }
        }
    }

    // ═══ Export Implementation ═══
    private suspend fun buildBackupJsonString(): String = withContext(Dispatchers.IO) {
        lyrics.awaitHydrated()
        UsbDacManager.init(app)
        if (!UsbDacManager.awaitInitialized()) PDLog.w(PDLog.UI, "BACKUP_USB_INIT_TIMEOUT", "UsbDacManager not hydrated before export")
        AudiophileDspManager.initSync(app)

        val usbState = UsbDacManager.state.value
        val btSettings = PlayDepthBluetoothCodecManager.exportSettingsSnapshot(app)
        val enhCfg = lyrics.lyricsEnhancementConfig.value
        val wallpaper = appearance.appWallpaperState.value
        val pbOpts = playback.playbackOptions.value
        val queueSnapshot = playback.resolveBackupQueueSnapshot()

        val settingsObj = JSONObject().apply {
            put(PREF_THEME_MODE, appearance.themeMode.value)
            put(PREF_APP_COLOR_THEME, appearance.colorTheme.value.prefValue)
            put(PREF_AMOLED_MODE, appearance.amoledMode.value)
            put(PREF_NOW_PLAYING_STYLE, appearance.nowPlayingStyle.value.name)
            put(PREF_NOW_PLAYING_BLEND_STYLE, appearance.nowPlayingBlendStyle.value.name)
            put(PREF_NOW_PLAYING_SEEKBAR_STYLE, appearance.nowPlayingSeekbarStyle.value.name)
            put(PREF_NOW_PLAYING_SHOW_TRACK_BADGES, appearance.nowPlayingShowTrackBadges.value)
            put(PREF_NOW_PLAYING_AUDIO_REACTIVE_BG, appearance.nowPlayingAudioReactiveBg.value)
            put(PREF_APP_WALLPAPER_ENABLED, wallpaper.enabled)
            put(PREF_APP_WALLPAPER_TRANSPARENCY, wallpaper.transparency.toDouble())
            put(PREF_SAVED_GRID_VIEW, appearance.isLibraryGridView.value)
            put(PREF_MIN_AUDIO_DURATION_SEC, library.minAudioDurationSec.value)
            put(PREF_CUSTOM_SCAN_FOLDERS, JSONArray().apply { library.customScanFolders.value.forEach(::put) })
            put(PREF_SAF_SCAN_URIS, JSONArray().apply { library.safScanUris.value.forEach(::put) })

            put(PREF_AUTO_PLAY_HEADSET, pbOpts.autoPlayConnectMode != AutoPlayConnectMode.OFF)
            put(PREF_KEEP_SCREEN_ON_PLAYER, pbOpts.keepScreenOnMode != KeepScreenOnMode.OFF)
            put(PREF_GAPLESS_PLAYBACK, pbOpts.gaplessPlaybackEnabled)
            put(PREF_FADE_ON_PLAY_PAUSE, pbOpts.fadeOnPlayPause)
            put(PREF_SKIP_SILENCE, pbOpts.skipSilenceEnabled)
            put(PREF_ON_QUEUE_END, pbOpts.onQueueEndMode.name)
            put(PREF_SESSION_RESTORE_MODE, pbOpts.sessionRestoreMode.name)
            put(PREF_TRACK_TAP_ACTION, pbOpts.trackTapAction.name)
            put(PREF_KEEP_SHUFFLE_ON_SELECT, pbOpts.keepShuffleOnTrackSelect)
            put(PREF_HEADSET_CONTROLS_ENABLED, pbOpts.headsetControlsEnabled)
            put(PREF_AUTO_PLAY_CONNECT_MODE, pbOpts.autoPlayConnectMode.name)
            put(PREF_PAUSE_ON_DISCONNECT, pbOpts.pauseOnDisconnect)
            put(PREF_AUDIO_FOCUS_MODE, pbOpts.audioFocusMode.name)
            put(PREF_KEEP_SCREEN_ON_MODE, pbOpts.keepScreenOnMode.name)
            put(PREF_REPEAT_MODE, playback.repeatMode.value)
            put(PREF_IS_SHUFFLE, playback.isShuffle.value)
            put(PREF_QUEUE_SOURCE, playback.queueSource.value)

            put(PREF_LYRICS_FONT_SIZE, lyrics.lyricsFontSize.value)
            put(PREF_LYRICS_ALIGNMENT, lyrics.lyricsAlignment.value)
            put(PREF_LYRICS_AUTO_SCROLL, lyrics.lyricsAutoScroll.value)
            put(PREF_LYRICS_AUTO_OPEN_LANDSCAPE, lyrics.lyricsAutoOpenLandscape.value)
            put(PREF_LYRICS_DELAY_NORMAL_MS, lyrics.lyricsDelayNormalMs.value)
            put(PREF_LYRICS_DELAY_BLUETOOTH_MS, lyrics.lyricsDelayBluetoothMs.value)
            put(PREF_LYRICS_DELAY_BIT_PERFECT_MS, lyrics.lyricsDelayBitPerfectMs.value)
            put(PREF_SONG_LYRICS_DELAYS, encodeSongLyricsDelays(lyrics.songLyricsDelays.value))
            put(PREF_LYRICS_AUTO_DOWNLOAD, lyrics.lyricsAutoDownload.value)
            put(PREF_LYRICS_PREFER_ONLINE, lyrics.lyricsPreferOnline.value)
            put(PREF_LYRICS_WIFI_ONLY, lyrics.lyricsWifiOnly.value)
            put(PREF_LYRICS_PROVIDERS, lyrics.encodeLyricsProviders(lyrics.lyricsProviders.value))
            put(PREF_LYRICS_AUTO_TRANSLIT, enhCfg.autoTransliterate)
            put(PREF_LYRICS_KEEP_PINYIN_DIACRITICS, enhCfg.keepPinyinDiacritics)
            put(PREF_LYRICS_AUTO_TRANSLATE, enhCfg.autoTranslate)
            put(PREF_LYRICS_TARGET_LANG, enhCfg.targetLanguage)
            put(PREF_LYRICS_PROVIDER_MODE, enhCfg.providerMode.name)
            put(PREF_LYRICS_FREE_ENDPOINT, enhCfg.freeCustomEndpoint)
            put(PREF_LYRICS_FREE_SERVERS, lyrics.encodeFreeTranslationServers(lyrics.freeTranslationServers.value))
            put(PREF_LYRICS_ACTIVE_FREE_SERVER_ID, enhCfg.activeFreeServerId)
            put(PREF_LYRICS_BYOK_PROVIDER, enhCfg.byokProvider.name)
            put(PREF_LYRICS_BYOK_MODEL, enhCfg.byokModel)
            put(PREF_LYRICS_BYOK_BASE_URL, enhCfg.byokBaseUrl)
            put(PREF_LYRICS_TRANSLATION_PROFILES, lyrics.encodeTranslationProviderProfiles(lyrics.translationProviderProfiles.value))
            enhCfg.activeByokProfileId?.let { put(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID, it) }
            put(PREF_SORT_OPTION, library.sortOption.value.name)
            put(PREF_DEBUG_LOGGING_ENABLED, AppLogManager.isEnabled())
            put(PREF_SKIPPED_VERSION_CODE, SharedPrefsUpdatePreferencesStore(app).getSkippedVersionCode())

            put("usb_dac_direct_enabled", usbState.directEnabled)
            put("usb_dac_warmup_ms", usbState.warmUpMs)
            put("usb_dac_idle_timeout_sec", usbState.idleTimeoutSec)
            put("usb_dac_max_volume_steps", usbState.maxVolumeSteps)
            put("usb_dac_keep_alive_audio", usbState.keepAliveAudioEnabled)
            put("usb_dac_dsd_mode", usbState.dsdMode)
            put("usb_dac_dsd_gain_db", usbState.dsdGainCompensationDb.toDouble())
            put("usb_dac_dither_enabled", usbState.ditherEnabled)
            put("usb_dac_resampler_quality", usbState.resamplerQuality)
            put("audiophile_dsp_config", AudiophileDspCodec.configToJson(AudiophileDspManager.deviceProfiles.value.configFor(AudiophileDspManager.connectedOutputDevice.value)))
            put("audiophile_dsp_device_profiles", AudiophileDspCodec.profilesToJson(AudiophileDspManager.deviceProfiles.value))
            put("audiophile_dsp_custom_presets", AudiophileDspCodec.presetsToJson(AudiophileDspManager.customPresets.value))
            writeBluetoothBackupSettings(this, btSettings)
        }

        val exportedAccounts = webDavAccountRepo.exportAccountsWithPasswords().map { (acc, pwd) ->
            BackupWebDavAccount(
                id = acc.id, alias = acc.alias, serverUrl = acc.serverUrl, basePath = acc.basePath,
                username = acc.username, password = pwd, allowSelfSignedSsl = acc.allowSelfSignedSsl,
                timeoutSeconds = acc.timeoutSeconds, scanFolders = acc.scanFolders, enabled = acc.enabled,
                createdAt = acc.createdAt, lastSyncedAt = acc.lastSyncedAt, pinnedCertSha256 = acc.pinnedCertSha256,
                pinnedCertHost = acc.pinnedCertHost, pinnedCertSubject = acc.pinnedCertSubject, pinnedCertDerBase64 = acc.pinnedCertDerBase64,
            )
        }
        val webDavObj = JSONObject().apply {
            put("cacheAutoClean", webDavOfflineCache.autoCleanEnabled.value)
            put("cacheMaxMb", webDavOfflineCache.maxCacheSizeMb.value)
            put("accounts", JSONArray(BackupEnvelopeCodec.encodeWebDavAccounts(exportedAccounts)))
        }

        val root = JSONObject().apply {
            put("version", BACKUP_PAYLOAD_VERSION)
            put("createdAt", System.currentTimeMillis())
            put("settings", settingsObj)
            put("webdav", webDavObj)
        }
        AppWallpaperStorage.readSavedBytes(wallpaper.filePath)?.let { bytes ->
            root.put("wallpaper", JSONObject().apply { put("dataBase64", Base64.getEncoder().encodeToString(bytes)) })
        }

        val byokKeys = BackupLyricsByokKeys(
            profileKeys = buildMap {
                lyrics.translationProviderProfiles.value.forEach { profile ->
                    lyrics.apiKeyVault.getProfileApiKey(profile.id)?.takeIf { it.isNotBlank() }?.let { put(profile.id, it) }
                }
            },
            providerKeys = buildMap {
                ByokProviderType.entries.forEach { provider ->
                    lyrics.apiKeyVault.getApiKey(provider)?.takeIf { it.isNotBlank() }?.let { put(provider.name, it) }
                }
            },
        )
        if (!byokKeys.isEmpty()) root.put("lyricsByokKeys", JSONObject(BackupEnvelopeCodec.encodeLyricsByokKeys(byokKeys)))
        val extraQueueSongs = if (queueSnapshot.currentQueue.isNotEmpty()) {
            buildPlaybackQueueJson(queueSnapshot)?.let { root.put("playbackQueue", it) }
            (queueSnapshot.currentQueue + queueSnapshot.originalQueue).distinctBy(Song::id)
        } else {
            emptyList()
        }
        root.put("libraryData", repository.exportUserDataJson(extraReferencedSongs = extraQueueSongs))
        BackupEnvelopeCodec.encodeEncryptedV2(root.toString())
    }

    // ═══ Restore Implementation (Off-Main) ═══
    private data class SettingsRestoreOutcome(
        val dspStats: DspBackupRestoreStats = DspBackupRestoreStats(),
        val needsLibraryRescan: Boolean = false,
        val restoredByokKeysCount: Int = 0,
        val bluetoothRestored: Boolean = false,
        val repeatMode: Int? = null,
        val shuffleEnabled: Boolean? = null,
        val queueSource: String? = null,
    )

    private suspend fun restoreFromBackupDetailed(rawContent: String): BackupRestoreResult = withContext(Dispatchers.IO) {
        lyrics.awaitHydrated()
        val decodedPayload = BackupEnvelopeCodec.decodeBackupPayload(rawContent)
        val jsonText = when (decodedPayload) {
            is DecodedBackupPayload.EncryptedV2 -> decodedPayload.innerJson
            is DecodedBackupPayload.LegacyPlaintext -> decodedPayload.rawJson
        }
        val root = JSONObject(jsonText)
        val (accountIdRemap, restoredWebDavIds) = restoreWebDavSection(root.optJSONObject("webdav"))
        val restoredWallpaper = restoreWallpaperBytes(root.optJSONObject("wallpaper"))
        val byokObj = root.optJSONObject("lyricsByokKeys")
        val queueObj = root.optJSONObject("playbackQueue")

        val settingsOutcome = root.optJSONObject("settings")?.let { settingsObj ->
            restoreSettingsSection(
                settingsObj = settingsObj,
                restoredWallpaper = restoredWallpaper,
                byokObj = byokObj,
                deferShuffleServiceSync = queueObj != null,
            )
        } ?: run {
            restoredWallpaper?.let { (path, bmp) ->
                settingsPreferencesRepository.restoreSettings(appWallpaperPath = path, appWallpaperEnabled = false)
                appearance.applyBackupState(wallpaperEnabled = false, wallpaperPath = path, wallpaperBitmap = bmp)
            }
            SettingsRestoreOutcome(restoredByokKeysCount = restoreByokKeysUnderLock(byokObj))
        }

        val importResult = repository.importUserDataJsonWithStats(
            data = root.optJSONObject("libraryData") ?: root,
            webDavAccountIdRemap = accountIdRemap,
            validRestoredWebDavAccountIds = restoredWebDavIds,
        )
        val queueRestored = if (queueObj != null) {
            restorePlaybackQueueSection(
                queueObj = queueObj,
                webDavAccountIdRemap = accountIdRemap,
                repeatMode = settingsOutcome.repeatMode,
                shuffleEnabled = settingsOutcome.shuffleEnabled,
                queueSource = settingsOutcome.queueSource,
            )
        } else {
            false
        }
        if ((queueObj != null) && !queueRestored && (settingsOutcome.shuffleEnabled != null)) {
            playback.applyBackupState(
                playbackOptions = null,
                repeatMode = settingsOutcome.repeatMode,
                shuffleEnabled = settingsOutcome.shuffleEnabled,
                queueSource = settingsOutcome.queueSource,
                syncShuffleToService = true,
            )
        }
        if (importResult.seededWebDavTracksCount > 0) {
            library.refreshLibraryFromDbCache(allowPlaybackRestore = false)
        } else {
            library.refreshPlaylists()
        }

        if (settingsOutcome.needsLibraryRescan) {
            withContext(Dispatchers.Main.immediate) { library.loadMusic(forceRescan = true) }
        } else if (restoredWebDavIds.isNotEmpty()) {
            webDavAccountRepo.accounts.value
                .filter { (it.id in restoredWebDavIds) && it.enabled && it.scanFolders.isNotEmpty() }
                .forEach { webDav.syncWebDavAccount(it.id) }
        }

        BackupRestoreResult(
            playlistsCount = importResult.playlistsCount,
            favoritesCount = importResult.favoritesCount,
            historyCount = importResult.historyCount,
            webDavAccountsCount = restoredWebDavIds.size,
            wallpaperRestored = restoredWallpaper != null,
            wasEncrypted = decodedPayload is DecodedBackupPayload.EncryptedV2,
            equalizerRestored = settingsOutcome.dspStats.profilesRestored || (settingsOutcome.dspStats.customPresetsCount > 0),
            equalizerPresetsCount = settingsOutcome.dspStats.customPresetsCount,
            lyricsByokKeysCount = settingsOutcome.restoredByokKeysCount,
            bluetoothRestored = settingsOutcome.bluetoothRestored,
        )
    }

    private suspend fun restoreWebDavSection(webDavObj: JSONObject?): Pair<Map<String, String>, Set<String>> {
        if (webDavObj == null) return emptyMap<String, String>() to emptySet()
        if (webDavObj.has("cacheAutoClean")) webDavOfflineCache.setAutoCleanEnabled(webDavObj.optBoolean("cacheAutoClean", true))
        if (webDavObj.has("cacheMaxMb")) webDavOfflineCache.setMaxCacheSizeMb(webDavObj.optInt("cacheMaxMb", 1024))
        val accountsArr = webDavObj.optJSONArray("accounts")
        if ((accountsArr == null) || (accountsArr.length() == 0)) return emptyMap<String, String>() to emptySet()
        val parsedAccounts = BackupEnvelopeCodec.decodeWebDavAccounts(accountsArr.toString())
        if (parsedAccounts.isEmpty()) return emptyMap<String, String>() to emptySet()
        val entries = parsedAccounts.map { entry ->
            WebDavAccount(
                id = entry.id, alias = entry.alias, serverUrl = entry.serverUrl, basePath = entry.basePath,
                username = entry.username, allowSelfSignedSsl = entry.allowSelfSignedSsl, timeoutSeconds = entry.timeoutSeconds,
                scanFolders = entry.scanFolders, enabled = entry.enabled, createdAt = entry.createdAt, lastSyncedAt = entry.lastSyncedAt,
                pinnedCertSha256 = entry.pinnedCertSha256, pinnedCertHost = entry.pinnedCertHost,
                pinnedCertSubject = entry.pinnedCertSubject, pinnedCertDerBase64 = entry.pinnedCertDerBase64,
            ) to entry.password
        }
        val remap = webDavAccountRepo.restoreAccountsFromBackup(entries)
        val restoredIds = remap.values.toSet()
        restoredIds.forEach { resolvedId ->
            WebDavHttpClientFactory.getInstance().invalidateAccount(resolvedId)
            webDavClient.invalidateDirectoryCache(resolvedId)
        }
        return remap to restoredIds
    }

    private fun restoreWallpaperBytes(wallpaperObj: JSONObject?): Pair<String, Bitmap>? {
        val encoded = wallpaperObj?.optString("dataBase64", "")?.takeIf { it.isNotBlank() } ?: return null
        val bytes = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull() ?: return null
        return AppWallpaperStorage.saveFromBytes(app, bytes)
    }

    // ═══ Settings & Controller Field Restoration ═══
    private suspend fun restoreSettingsSection(
        settingsObj: JSONObject,
        restoredWallpaper: Pair<String, Bitmap>?,
        byokObj: JSONObject?,
        deferShuffleServiceSync: Boolean = false,
    ): SettingsRestoreOutcome {
        val prefsEditor = prefs.edit()
        var hasPrefsChanges = false
        var needsLibraryRescan = false

        val restoredThemeMode = settingsObj.readAndPutString(PREF_THEME_MODE, DEFAULT_THEME_MODE, prefsEditor)?.also { hasPrefsChanges = true }
        val restoredColorTheme = settingsObj.optMappedString(PREF_APP_COLOR_THEME) {
            AppColorTheme.fromPrefValue(it).also { theme -> prefsEditor.putString(PREF_APP_COLOR_THEME, theme.prefValue); hasPrefsChanges = true }
        }
        val restoredAmoled = settingsObj.readAndPutBool(PREF_AMOLED_MODE, false, prefsEditor)?.also { hasPrefsChanges = true }
        val restoredGrid = settingsObj.readAndPutBool(PREF_SAVED_GRID_VIEW, false, prefsEditor)?.also { hasPrefsChanges = true }

        val restoredMinSec = settingsObj.optPresentInt(PREF_MIN_AUDIO_DURATION_SEC, DEFAULT_MIN_DURATION_SEC)?.coerceAtLeast(0)?.also { sec ->
            if (sec != library.minAudioDurationSec.value) {
                prefsEditor.putInt(PREF_MIN_AUDIO_DURATION_SEC, sec).putBoolean(PREF_FILTER_SHORT_AUDIO, sec > 0)
                hasPrefsChanges = true
                needsLibraryRescan = true
            }
        }

        val restoredCustomFolders = settingsObj.optJSONArray(PREF_CUSTOM_SCAN_FOLDERS)?.let { parseStringArray(it, normalizePath = true) }
        val rawSafUris = settingsObj.optJSONArray(PREF_SAF_SCAN_URIS)?.let { parseStringArray(it, normalizePath = false) }
        val persistedGrants = runCatching { app.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toHashSet() }.getOrDefault(emptySet())
        val grantedSafUris = rawSafUris?.filterTo(LinkedHashSet()) { it in persistedGrants }
        if ((grantedSafUris != null) && (grantedSafUris != library.safScanUris.value)) {
            prefsEditor.putStringSet(PREF_SAF_SCAN_URIS, HashSet(grantedSafUris))
            hasPrefsChanges = true
            needsLibraryRescan = true
        }
        val mergedCustomFolders = LinkedHashSet<String>(restoredCustomFolders ?: library.customScanFolders.value)
        rawSafUris?.forEach { uriStr ->
            val resolved = runCatching { resolveDocumentTreeToFilePath(uriStr.toUri()) }.getOrNull()?.replace('\\', '/')?.trimEnd('/')
            if (!resolved.isNullOrBlank() && mergedCustomFolders.none { it.equals(resolved, ignoreCase = true) }) {
                mergedCustomFolders.add(resolved)
            }
        }
        val finalCustomFolders = if ((restoredCustomFolders != null) || (rawSafUris != null)) {
            if (mergedCustomFolders != library.customScanFolders.value) {
                prefsEditor.putStringSet(PREF_CUSTOM_SCAN_FOLDERS, HashSet(mergedCustomFolders))
                hasPrefsChanges = true
                needsLibraryRescan = true
            }
            mergedCustomFolders
        } else {
            null
        }

        val restoredPb = restorePlaybackOptionsFields(settingsObj, prefsEditor)?.also { hasPrefsChanges = true }
        val restoredRepeat = settingsObj.optPresentInt(PREF_REPEAT_MODE, Player.REPEAT_MODE_OFF)?.let { raw ->
            when (raw) {
                Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ONE
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ALL
                else -> Player.REPEAT_MODE_OFF
            }.also { prefsEditor.putInt(PREF_REPEAT_MODE, it); hasPrefsChanges = true }
        }
        val restoredShuffle = settingsObj.readAndPutBool(PREF_IS_SHUFFLE, false, prefsEditor)?.also { hasPrefsChanges = true }
        val restoredQueueSource = settingsObj.optMappedString(PREF_QUEUE_SOURCE) {
            it.ifBlank { DEFAULT_QUEUE_SOURCE }.also { src -> prefsEditor.putString(PREF_QUEUE_SOURCE, src); hasPrefsChanges = true }
        }
        val restoredSort = settingsObj.optMappedString(PREF_SORT_OPTION) { raw ->
            runCatching { SortOption.valueOf(raw) }.getOrNull()?.also { prefsEditor.putString(PREF_SORT_OPTION, it.name); hasPrefsChanges = true }
        }

        val (lyricsDisplayChanged, clearLyricsNegativeCache) = restoreLyricsDisplayFields(settingsObj, prefsEditor)
        if (lyricsDisplayChanged) hasPrefsChanges = true
        if (restoreLyricsEnhancementFields(settingsObj, prefsEditor, byokObj)) hasPrefsChanges = true
        if (hasPrefsChanges) prefsEditor.apply()

        library.applyBackupScanSettings(restoredMinSec, finalCustomFolders, grantedSafUris, restoredSort)
        playback.applyBackupState(
            playbackOptions = restoredPb,
            repeatMode = restoredRepeat,
            shuffleEnabled = restoredShuffle,
            queueSource = restoredQueueSource,
            syncShuffleToService = !deferShuffleServiceSync,
        )

        if (settingsObj.has(PREF_DEBUG_LOGGING_ENABLED)) AppLogManager.setEnabled(settingsObj.optBoolean(PREF_DEBUG_LOGGING_ENABLED, false))
        settingsObj.optPresentInt(PREF_SKIPPED_VERSION_CODE, SharedPrefsUpdatePreferencesStore.NO_SKIPPED_VERSION)?.let {
            SharedPrefsUpdatePreferencesStore(app).setSkippedVersionCode(it)
        }
        restoreDataStoreAndAppearance(settingsObj, restoredThemeMode, restoredColorTheme, restoredAmoled, restoredGrid, restoredWallpaper)
        if (clearLyricsNegativeCache) lyrics.clearLyricsNegativeCacheAsync()
        val btBase = PlayDepthBluetoothCodecManager.exportSettingsSnapshot(app)
        val (restoredBt, btRestored) = parseBluetoothBackupSettings(settingsObj, btBase)
        if (btRestored) {
            PlayDepthBluetoothCodecManager.restoreSettingsFromBackup(app, restoredBt)
        }
        return SettingsRestoreOutcome(
            dspStats = restoreUsbDacAndDsp(settingsObj),
            needsLibraryRescan = needsLibraryRescan,
            restoredByokKeysCount = restoreByokKeysCountHolder,
            bluetoothRestored = btRestored,
            repeatMode = restoredRepeat,
            shuffleEnabled = restoredShuffle,
            queueSource = restoredQueueSource,
        )
    }

    private fun buildPlaybackQueueJson(snapshot: BackupQueueSnapshot): JSONObject? {
        if (snapshot.currentQueue.isEmpty()) return null
        fun Song.toQueueEntry(): JSONObject = JSONObject().apply {
            put("songId", id)
            put("path", path)
            put("title", title)
            put("artist", artist)
        }
        val songsArr = JSONArray().apply {
            snapshot.currentQueue.forEach { put(it.toQueueEntry()) }
        }
        val isOrigDistinct = (snapshot.originalQueue.size != snapshot.currentQueue.size) ||
            snapshot.originalQueue.indices.any { snapshot.originalQueue[it].id != snapshot.currentQueue[it].id }
        return JSONObject().apply {
            put("currentIndex", snapshot.currentIndex)
            put("positionMs", snapshot.positionMs)
            put("durationMs", snapshot.durationMs)
            snapshot.currentSong?.let { put("currentSong", it.toQueueEntry()) }
            put("songs", songsArr)
            if (isOrigDistinct && snapshot.originalQueue.isNotEmpty()) {
                put("originalSongs", JSONArray().apply { snapshot.originalQueue.forEach { put(it.toQueueEntry()) } })
            }
        }
    }

    private suspend fun restorePlaybackQueueSection(
        queueObj: JSONObject,
        webDavAccountIdRemap: Map<String, String>,
        repeatMode: Int?,
        shuffleEnabled: Boolean?,
        queueSource: String?,
    ): Boolean {
        val resolved = repository.resolveBackupPlaybackQueue(queueObj, webDavAccountIdRemap)
        if (resolved.currentQueue.isEmpty()) return false
        val safeIdx = resolved.startIndex.coerceIn(0, resolved.currentQueue.lastIndex)
        val activeSong = resolved.currentQueue[safeIdx]
        val durationMs = activeSong.duration.takeIf { it > 0L }
            ?: queueObj.optLong("durationMs", 0L).coerceAtLeast(0L)
        val positionMs = resolveRestoredPositionMs(
            savedPosMs = queueObj.optLong("positionMs", 0L),
            durationMs = durationMs,
        )
        val currentIds = LongArray(resolved.currentQueue.size) { resolved.currentQueue[it].id }
        val originalIds = LongArray(resolved.originalQueue.size) { resolved.originalQueue[it].id }
        repository.savePlaybackQueues(currentIds, originalIds)
        prefs.edit()
            .putLong(PREF_LAST_SONG_ID, activeSong.id)
            .putLong(PREF_LAST_POSITION_MS, positionMs)
            .putLong(PREF_LAST_DURATION_MS, durationMs)
            .remove(PREF_SAVED_QUEUE_IDS)
            .remove(PREF_SAVED_ORIGINAL_QUEUE_IDS)
            .apply()
        playback.applyRestoredQueuePaused(
            queue = resolved.currentQueue,
            originalQueue = resolved.originalQueue,
            startIndex = safeIdx,
            positionMs = positionMs,
            durationMs = durationMs,
            repeatMode = repeatMode,
            shuffleEnabled = shuffleEnabled,
            queueSource = queueSource,
        )
        return true
    }

    private fun stripForcedBackupExtensionIfNeeded(uri: Uri) {
        runCatching {
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_FLAGS,
            )
            app.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val flagsIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
                if ((nameIdx < 0) || (flagsIdx < 0)) return
                val displayName = cursor.getString(nameIdx)
                val flags = cursor.getInt(flagsIdx)
                val supportsRename = (flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0
                val desiredName = if (supportsRename) resolveStrippedBackupDisplayName(displayName) else null
                if (desiredName != null) {
                    DocumentsContract.renameDocument(app.contentResolver, uri, desiredName)
                }
            }
        }
    }

    private fun restorePlaybackOptionsFields(settingsObj: JSONObject, prefsEditor: SharedPreferences.Editor): PlaybackOptionsSnapshot? {
        val original = playback.playbackOptions.value
        var updated = original
        var wrote = false

        fun <T> restoreField(key: String, getter: () -> T, applyVal: (T) -> Unit) {
            if (!settingsObj.has(key)) return
            applyVal(getter())
            wrote = true
        }

        if (settingsObj.has(PREF_AUTO_PLAY_HEADSET) && !settingsObj.has(PREF_AUTO_PLAY_CONNECT_MODE)) {
            val enabled = settingsObj.optBoolean(PREF_AUTO_PLAY_HEADSET, false)
            val migrated = PlaybackOptionsStore.migrateLegacyAutoPlay(enabled)
            updated = updated.copy(autoPlayConnectMode = migrated)
            prefsEditor.putBoolean(PREF_AUTO_PLAY_HEADSET, enabled).putString(PREF_AUTO_PLAY_CONNECT_MODE, migrated.name)
            wrote = true
        }
        if (settingsObj.has(PREF_KEEP_SCREEN_ON_PLAYER) && !settingsObj.has(PREF_KEEP_SCREEN_ON_MODE)) {
            val enabled = settingsObj.optBoolean(PREF_KEEP_SCREEN_ON_PLAYER, false)
            val migrated = PlaybackOptionsStore.migrateLegacyKeepScreenOn(enabled)
            updated = updated.copy(keepScreenOnMode = migrated)
            prefsEditor.putBoolean(PREF_KEEP_SCREEN_ON_PLAYER, enabled).putString(PREF_KEEP_SCREEN_ON_MODE, migrated.name)
            wrote = true
        }

        restoreField(PREF_GAPLESS_PLAYBACK, { settingsObj.optBoolean(PREF_GAPLESS_PLAYBACK, true) }) {
            updated = updated.copy(gaplessPlaybackEnabled = it); prefsEditor.putBoolean(PREF_GAPLESS_PLAYBACK, it)
        }
        restoreField(PREF_FADE_ON_PLAY_PAUSE, { settingsObj.optBoolean(PREF_FADE_ON_PLAY_PAUSE, false) }) {
            updated = updated.copy(fadeOnPlayPause = it); prefsEditor.putBoolean(PREF_FADE_ON_PLAY_PAUSE, it)
        }
        restoreField(PREF_SKIP_SILENCE, { settingsObj.optBoolean(PREF_SKIP_SILENCE, false) }) {
            updated = updated.copy(skipSilenceEnabled = it); prefsEditor.putBoolean(PREF_SKIP_SILENCE, it)
        }
        restoreField(PREF_KEEP_SHUFFLE_ON_SELECT, { settingsObj.optBoolean(PREF_KEEP_SHUFFLE_ON_SELECT, true) }) {
            updated = updated.copy(keepShuffleOnTrackSelect = it); prefsEditor.putBoolean(PREF_KEEP_SHUFFLE_ON_SELECT, it)
        }
        restoreField(PREF_HEADSET_CONTROLS_ENABLED, { settingsObj.optBoolean(PREF_HEADSET_CONTROLS_ENABLED, true) }) {
            updated = updated.copy(headsetControlsEnabled = it); prefsEditor.putBoolean(PREF_HEADSET_CONTROLS_ENABLED, it)
        }
        restoreField(PREF_PAUSE_ON_DISCONNECT, { settingsObj.optBoolean(PREF_PAUSE_ON_DISCONNECT, true) }) {
            updated = updated.copy(pauseOnDisconnect = it); prefsEditor.putBoolean(PREF_PAUSE_ON_DISCONNECT, it)
        }
        restoreField(PREF_ON_QUEUE_END, { OnQueueEndMode.fromStoredValue(settingsObj.optString(PREF_ON_QUEUE_END, "").ifEmpty { null }) }) {
            updated = updated.copy(onQueueEndMode = it); prefsEditor.putString(PREF_ON_QUEUE_END, it.name)
        }
        restoreField(PREF_SESSION_RESTORE_MODE, { SessionRestoreMode.fromStoredValue(settingsObj.optString(PREF_SESSION_RESTORE_MODE, "").ifEmpty { null }) }) {
            updated = updated.copy(sessionRestoreMode = it); prefsEditor.putString(PREF_SESSION_RESTORE_MODE, it.name)
        }
        restoreField(PREF_TRACK_TAP_ACTION, { TrackTapAction.fromStoredValue(settingsObj.optString(PREF_TRACK_TAP_ACTION, "").ifEmpty { null }) }) {
            updated = updated.copy(trackTapAction = it); prefsEditor.putString(PREF_TRACK_TAP_ACTION, it.name)
        }
        restoreField(PREF_AUDIO_FOCUS_MODE, { AudioFocusMode.fromStoredValue(settingsObj.optString(PREF_AUDIO_FOCUS_MODE, "").ifEmpty { null }) }) {
            updated = updated.copy(audioFocusMode = it); prefsEditor.putString(PREF_AUDIO_FOCUS_MODE, it.name)
        }
        restoreField(PREF_AUTO_PLAY_CONNECT_MODE, { AutoPlayConnectMode.fromStoredValue(settingsObj.optString(PREF_AUTO_PLAY_CONNECT_MODE, "").ifEmpty { null }) }) {
            updated = updated.copy(autoPlayConnectMode = it)
            prefsEditor.putString(PREF_AUTO_PLAY_CONNECT_MODE, it.name).putBoolean(PREF_AUTO_PLAY_HEADSET, it != AutoPlayConnectMode.OFF)
        }
        restoreField(PREF_KEEP_SCREEN_ON_MODE, { KeepScreenOnMode.fromStoredValue(settingsObj.optString(PREF_KEEP_SCREEN_ON_MODE, "").ifEmpty { null }) }) {
            updated = updated.copy(keepScreenOnMode = it)
            prefsEditor.putString(PREF_KEEP_SCREEN_ON_MODE, it.name).putBoolean(PREF_KEEP_SCREEN_ON_PLAYER, it != KeepScreenOnMode.OFF)
        }
        return if (wrote && (updated != original)) updated else null
    }

    private fun restoreLyricsDisplayFields(settingsObj: JSONObject, prefsEditor: SharedPreferences.Editor): Pair<Boolean, Boolean> {
        var changed = false
        var clearNegative = false
        val fontSize = settingsObj.optMappedString(PREF_LYRICS_FONT_SIZE, DEFAULT_LYRICS_FONT_SIZE) {
            normalizeLyricsFontSize(it).also { v -> prefsEditor.putString(PREF_LYRICS_FONT_SIZE, v); changed = true }
        }
        val alignment = settingsObj.optMappedString(PREF_LYRICS_ALIGNMENT, DEFAULT_LYRICS_ALIGNMENT) {
            normalizeLyricsAlignment(it).also { v -> prefsEditor.putString(PREF_LYRICS_ALIGNMENT, v); changed = true }
        }
        val autoScroll = settingsObj.readAndPutBool(PREF_LYRICS_AUTO_SCROLL, true, prefsEditor)?.also { changed = true }
        val autoOpenLand = settingsObj.readAndPutBool(PREF_LYRICS_AUTO_OPEN_LANDSCAPE, true, prefsEditor)?.also { changed = true }
        val delayNormal = settingsObj.readAndPutIntClamped(PREF_LYRICS_DELAY_NORMAL_MS, 0, LYRICS_DELAY_MIN_MS..LYRICS_DELAY_MAX_MS, prefsEditor)?.also { changed = true }
        val delayBt = settingsObj.readAndPutIntClamped(PREF_LYRICS_DELAY_BLUETOOTH_MS, 0, LYRICS_DELAY_MIN_MS..LYRICS_DELAY_MAX_MS, prefsEditor)?.also { changed = true }
        val delayBp = settingsObj.readAndPutIntClamped(PREF_LYRICS_DELAY_BIT_PERFECT_MS, 0, LYRICS_DELAY_MIN_MS..LYRICS_DELAY_MAX_MS, prefsEditor)?.also { changed = true }
        val songDelays = settingsObj.optMappedString(PREF_SONG_LYRICS_DELAYS, "") { raw ->
            decodeSongLyricsDelays(raw).also { prefsEditor.putString(PREF_SONG_LYRICS_DELAYS, encodeSongLyricsDelays(it)); changed = true }
        }
        val wasAutoDl = lyrics.lyricsAutoDownload.value
        val autoDl = if (settingsObj.has(PREF_LYRICS_AUTO_DOWNLOAD)) {
            settingsObj.optBoolean(PREF_LYRICS_AUTO_DOWNLOAD, true).also { enabled ->
                prefsEditor.putBoolean(PREF_LYRICS_AUTO_DOWNLOAD, enabled)
                if (!enabled) prefsEditor.putBoolean(PREF_LYRICS_PREFER_ONLINE, false)
                if (enabled && !wasAutoDl) clearNegative = true
                changed = true
            }
        } else {
            null
        }
        val effectiveAutoDl = autoDl ?: wasAutoDl
        val preferOnline = if (settingsObj.has(PREF_LYRICS_PREFER_ONLINE)) {
            (settingsObj.optBoolean(PREF_LYRICS_PREFER_ONLINE, false) && effectiveAutoDl).also {
                prefsEditor.putBoolean(PREF_LYRICS_PREFER_ONLINE, it)
                changed = true
                clearNegative = true
            }
        } else if (autoDl == false) {
            false
        } else {
            null
        }
        val wifiOnly = settingsObj.readAndPutBool(PREF_LYRICS_WIFI_ONLY, false, prefsEditor)?.also { changed = true }
        val providers = settingsObj.optMappedString(PREF_LYRICS_PROVIDERS, "") { raw ->
            lyrics.ensureBuiltInProvidersPresent(lyrics.decodeLyricsProviders(raw)).also {
                prefsEditor.putString(PREF_LYRICS_PROVIDERS, lyrics.encodeLyricsProviders(it))
                changed = true
                clearNegative = true
            }
        }
        if (changed) {
            lyrics.applyBackupDisplayState(fontSize, alignment, autoScroll, autoOpenLand, delayNormal, delayBt, delayBp, songDelays, autoDl, preferOnline, wifiOnly, providers)
        }
        return changed to clearNegative
    }

    private suspend fun restoreLyricsEnhancementFields(
        settingsObj: JSONObject,
        prefsEditor: SharedPreferences.Editor,
        byokObj: JSONObject?,
    ): Boolean = lyrics.profilesMutex.withLock {
        val relevantKeys = arrayOf(
            PREF_LYRICS_AUTO_TRANSLIT, PREF_LYRICS_KEEP_PINYIN_DIACRITICS, PREF_LYRICS_AUTO_TRANSLATE,
            PREF_LYRICS_TARGET_LANG, PREF_LYRICS_PROVIDER_MODE, PREF_LYRICS_FREE_ENDPOINT,
            PREF_LYRICS_FREE_SERVERS, PREF_LYRICS_ACTIVE_FREE_SERVER_ID, PREF_LYRICS_BYOK_PROVIDER,
            PREF_LYRICS_BYOK_MODEL, PREF_LYRICS_BYOK_BASE_URL, PREF_LYRICS_TRANSLATION_PROFILES,
            PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID,
        )
        if (relevantKeys.none(settingsObj::has)) {
            restoreByokKeysCountHolder = restoreByokKeysInternal(byokObj, lyrics.lyricsEnhancementConfig.value.activeByokProfileId)
            return@withLock false
        }
        val cur = lyrics.lyricsEnhancementConfig.value
        val autoTranslit = settingsObj.readAndPutBool(PREF_LYRICS_AUTO_TRANSLIT, false, prefsEditor) ?: cur.autoTransliterate
        val keepPinyin = settingsObj.readAndPutBool(PREF_LYRICS_KEEP_PINYIN_DIACRITICS, true, prefsEditor) ?: cur.keepPinyinDiacritics
        val autoTranslate = settingsObj.readAndPutBool(PREF_LYRICS_AUTO_TRANSLATE, false, prefsEditor) ?: cur.autoTranslate
        val targetLang = settingsObj.optMappedString(PREF_LYRICS_TARGET_LANG, "") {
            normalizeBcp47LanguageTag(it).also { tag -> prefsEditor.putString(PREF_LYRICS_TARGET_LANG, tag) }
        } ?: cur.targetLanguage

        val restoredFreeServers = settingsObj.optMappedString(PREF_LYRICS_FREE_SERVERS, "") { raw ->
            lyrics.decodeFreeTranslationServers(raw).also { prefsEditor.putString(PREF_LYRICS_FREE_SERVERS, lyrics.encodeFreeTranslationServers(it)) }
        } ?: lyrics.freeTranslationServers.value
        val rawActiveFreeId = settingsObj.optMappedString(PREF_LYRICS_ACTIVE_FREE_SERVER_ID, FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID) { it } ?: cur.activeFreeServerId
        val matchedFree = rawActiveFreeId.takeIf { it != FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID }
            ?.let { id -> restoredFreeServers.firstOrNull { it.id == id } }
        val resolvedActiveFreeId = matchedFree?.id ?: FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID
        val resolvedFreeEndpoint = matchedFree?.endpointUrl ?: when {
            settingsObj.has(PREF_LYRICS_FREE_ENDPOINT) && restoredFreeServers.isEmpty() -> settingsObj.optString(PREF_LYRICS_FREE_ENDPOINT, "").trim()
            restoredFreeServers.isEmpty() && !settingsObj.has(PREF_LYRICS_FREE_SERVERS) -> cur.freeCustomEndpoint
            else -> ""
        }
        if (settingsObj.has(PREF_LYRICS_ACTIVE_FREE_SERVER_ID) || settingsObj.has(PREF_LYRICS_FREE_SERVERS) || settingsObj.has(PREF_LYRICS_FREE_ENDPOINT)) {
            prefsEditor.putString(PREF_LYRICS_ACTIVE_FREE_SERVER_ID, resolvedActiveFreeId).putString(PREF_LYRICS_FREE_ENDPOINT, resolvedFreeEndpoint)
        }

        val restoredProfiles = settingsObj.optMappedString(PREF_LYRICS_TRANSLATION_PROFILES, "") { raw ->
            lyrics.decodeTranslationProviderProfiles(raw).also { prefsEditor.putString(PREF_LYRICS_TRANSLATION_PROFILES, lyrics.encodeTranslationProviderProfiles(it)) }
        } ?: lyrics.translationProviderProfiles.value
        val rawActiveProfileId = if (settingsObj.has(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID)) {
            settingsObj.optString(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID, "").takeIf { it.isNotBlank() }
        } else {
            cur.activeByokProfileId
        }
        val activeProfile = restoredProfiles.firstOrNull { it.id == rawActiveProfileId } ?: restoredProfiles.firstOrNull()
        if (settingsObj.has(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID) || settingsObj.has(PREF_LYRICS_TRANSLATION_PROFILES)) {
            if (activeProfile != null) prefsEditor.putString(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID, activeProfile.id) else prefsEditor.remove(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID)
        }

        val byokProvider = activeProfile?.providerType ?: runCatching {
            ByokProviderType.valueOf(settingsObj.optString(PREF_LYRICS_BYOK_PROVIDER, cur.byokProvider.name))
        }.getOrDefault(cur.byokProvider)
        val byokModel = activeProfile?.model?.takeIf { it.isNotBlank() }
            ?: settingsObj.optString(PREF_LYRICS_BYOK_MODEL, cur.byokModel).takeIf { it.isNotBlank() }
            ?: byokProvider.defaultModel
        val byokBaseUrl = activeProfile?.baseUrl?.takeIf { it.isNotBlank() }
            ?: settingsObj.optString(PREF_LYRICS_BYOK_BASE_URL, cur.byokBaseUrl).takeIf { it.isNotBlank() }
            ?: byokProvider.defaultBaseUrl
        prefsEditor.putString(PREF_LYRICS_BYOK_PROVIDER, byokProvider.name)
            .putString(PREF_LYRICS_BYOK_MODEL, byokModel)
            .putString(PREF_LYRICS_BYOK_BASE_URL, byokBaseUrl)

        val requestedMode = if (settingsObj.has(PREF_LYRICS_PROVIDER_MODE)) {
            runCatching { TranslationProviderMode.valueOf(settingsObj.optString(PREF_LYRICS_PROVIDER_MODE, cur.providerMode.name)) }
                .getOrDefault(TranslationProviderMode.FREE)
        } else {
            cur.providerMode
        }
        val effectiveMode = if ((requestedMode == TranslationProviderMode.BYOK) && restoredProfiles.isEmpty()) TranslationProviderMode.FREE else requestedMode
        prefsEditor.putString(PREF_LYRICS_PROVIDER_MODE, effectiveMode.name)

        restoreByokKeysCountHolder = restoreByokKeysInternal(byokObj, activeProfile?.id)
        val hasActiveKey = activeProfile?.let { lyrics.apiKeyVault.hasProfileApiKey(it.id) } ?: false
        lyrics.applyBackupEnhancementState(
            restoredFreeServers,
            restoredProfiles,
            cur.copy(
                autoTransliterate = autoTranslit, keepPinyinDiacritics = keepPinyin, autoTranslate = autoTranslate,
                targetLanguage = targetLang, providerMode = effectiveMode, freeCustomEndpoint = resolvedFreeEndpoint,
                activeFreeServerId = resolvedActiveFreeId, byokProvider = byokProvider, byokModel = byokModel,
                byokBaseUrl = byokBaseUrl, activeByokProfileId = activeProfile?.id, activeByokProfileName = activeProfile?.alias,
                hasByokApiKey = hasActiveKey,
            ),
        )
        true
    }

    private suspend fun restoreByokKeysUnderLock(byokObj: JSONObject?): Int = lyrics.profilesMutex.withLock {
        restoreByokKeysInternal(byokObj, lyrics.lyricsEnhancementConfig.value.activeByokProfileId).also { restoreByokKeysCountHolder = it }
    }

    private fun restoreByokKeysInternal(byokObj: JSONObject?, activeProfileId: String?): Int {
        var restoredCount = 0
        if (byokObj != null) {
            val decoded = BackupEnvelopeCodec.decodeLyricsByokKeys(byokObj.toString())
            decoded.profileKeys.forEach { (id, key) ->
                if (id.isNotBlank() && key.isNotBlank()) { lyrics.apiKeyVault.saveProfileApiKey(id, key); restoredCount++ }
            }
            decoded.providerKeys.forEach { (name, key) ->
                val provider = runCatching { ByokProviderType.valueOf(name) }.getOrNull()
                if ((provider != null) && key.isNotBlank()) { lyrics.apiKeyVault.saveApiKey(provider, key); restoredCount++ }
            }
        }
        lyrics.updateHasByokApiKey(activeProfileId?.let { lyrics.apiKeyVault.hasProfileApiKey(it) } ?: false)
        return restoredCount
    }

    private suspend fun restoreDataStoreAndAppearance(
        settingsObj: JSONObject,
        restoredThemeMode: String?,
        restoredColorTheme: AppColorTheme?,
        restoredAmoled: Boolean?,
        restoredGrid: Boolean?,
        restoredWallpaper: Pair<String, Bitmap>?,
    ) {
        val npStyle = settingsObj.optMappedString(PREF_NOW_PLAYING_STYLE, NowPlayingStyle.MODERN.name, NowPlayingStyle::fromStoredValue)
        val blendStyle = settingsObj.optMappedString(PREF_NOW_PLAYING_BLEND_STYLE, NowPlayingBlendStyle.LINEAR.name, NowPlayingBlendStyle::fromStoredValue)
        val seekbarStyle = settingsObj.optMappedString(PREF_NOW_PLAYING_SEEKBAR_STYLE, NowPlayingSeekbarStyle.WAVY.name, NowPlayingSeekbarStyle::fromStoredValue)
        val showBadges = if (settingsObj.has(PREF_NOW_PLAYING_SHOW_TRACK_BADGES)) settingsObj.optBoolean(PREF_NOW_PLAYING_SHOW_TRACK_BADGES, true) else null
        val reactiveBg = if (settingsObj.has(PREF_NOW_PLAYING_AUDIO_REACTIVE_BG)) settingsObj.optBoolean(PREF_NOW_PLAYING_AUDIO_REACTIVE_BG, true) else null
        val requestedWpEnabled = if (settingsObj.has(PREF_APP_WALLPAPER_ENABLED)) settingsObj.optBoolean(PREF_APP_WALLPAPER_ENABLED, false) else null
        val hasUsableWallpaperPath = (restoredWallpaper != null) || !appearance.appWallpaperState.value.filePath.isNullOrBlank()
        val effectiveWpEnabled = if ((requestedWpEnabled == true) && !hasUsableWallpaperPath) false else requestedWpEnabled
        val wpTransparency = if (settingsObj.has(PREF_APP_WALLPAPER_TRANSPARENCY)) {
            settingsObj.optDouble(PREF_APP_WALLPAPER_TRANSPARENCY, SettingsPreferencesRepository.DEFAULT_APP_WALLPAPER_TRANSPARENCY.toDouble())
                .finiteFloatOrNull()?.coerceIn(0f, 1f)
        } else {
            null
        }

        if ((npStyle != null) || (blendStyle != null) || (seekbarStyle != null) || (showBadges != null) ||
            (reactiveBg != null) || (restoredWallpaper != null) || (effectiveWpEnabled != null) || (wpTransparency != null)
        ) {
            settingsPreferencesRepository.restoreSettings(
                nowPlayingStyle = npStyle, nowPlayingBlendStyle = blendStyle, nowPlayingSeekbarStyle = seekbarStyle,
                nowPlayingShowTrackBadges = showBadges, nowPlayingAudioReactiveBg = reactiveBg,
                appWallpaperPath = restoredWallpaper?.first, appWallpaperEnabled = effectiveWpEnabled, appWallpaperTransparency = wpTransparency,
            )
        }
        appearance.applyBackupState(
            themeMode = restoredThemeMode, colorTheme = restoredColorTheme, amoledMode = restoredAmoled, isGridView = restoredGrid,
            nowPlayingStyle = npStyle, blendStyle = blendStyle, seekbarStyle = seekbarStyle, showTrackBadges = showBadges,
            audioReactiveBg = reactiveBg, wallpaperEnabled = effectiveWpEnabled, wallpaperTransparency = wpTransparency,
            wallpaperPath = restoredWallpaper?.first, wallpaperBitmap = restoredWallpaper?.second,
        )
    }

    private fun restoreUsbDacAndDsp(settingsObj: JSONObject): DspBackupRestoreStats {
        UsbDacManager.init(app)
        UsbDacManager.awaitInitialized()
        if (settingsObj.has("usb_dac_direct_enabled")) {
            val enabled = settingsObj.optBoolean("usb_dac_direct_enabled", true)
            if (!enabled) PlaybackServiceGateway.prepareForUsbDirectDisable()
            UsbDacManager.setDirectEnabled(enabled)
        }
        settingsObj.optPresentInt("usb_dac_warmup_ms", UsbDacManager.DEFAULT_WARMUP_MS)?.let(UsbDacManager::setWarmUpMs)
        settingsObj.optPresentInt("usb_dac_idle_timeout_sec", UsbDacManager.DEFAULT_IDLE_TIMEOUT_SEC)?.let(UsbDacManager::setIdleTimeoutSec)
        settingsObj.optPresentInt("usb_dac_max_volume_steps", UsbDacManager.DEFAULT_VOLUME_STEPS)?.let(UsbDacManager::setMaxVolumeSteps)
        if (settingsObj.has("usb_dac_keep_alive_audio")) UsbDacManager.setKeepAliveAudioEnabled(settingsObj.optBoolean("usb_dac_keep_alive_audio", false))
        settingsObj.optPresentInt("usb_dac_dsd_mode", UsbDacNative.DSD_MODE_AUTO)?.let(UsbDacManager::setDsdMode)
        if (settingsObj.has("usb_dac_dsd_gain_db")) {
            settingsObj.optDouble("usb_dac_dsd_gain_db", 6.0).finiteFloatOrNull()?.let(UsbDacManager::setDsdGainCompensationDb)
        }
        if (settingsObj.has("usb_dac_dither_enabled")) UsbDacManager.setDitherEnabled(settingsObj.optBoolean("usb_dac_dither_enabled", true))
        settingsObj.optPresentInt("usb_dac_resampler_quality", UsbDacNative.RESAMPLER_QUALITY_HIGH)?.let(UsbDacManager::setResamplerQuality)
        AudiophileDspManager.initSync(app)
        return AudiophileDspManager.restoreFromBackup(
            configObj = settingsObj.optJSONObject("audiophile_dsp_config"),
            customPresetsArr = settingsObj.optJSONArray("audiophile_dsp_custom_presets"),
            profilesObj = settingsObj.optJSONObject("audiophile_dsp_device_profiles"),
        )
    }

    // ═══ JSON / SharedPreferences Micro-Helpers ═══
    private fun JSONObject.readAndPutString(key: String, defaultValue: String, editor: SharedPreferences.Editor): String? =
        if (has(key)) optString(key, defaultValue).also { editor.putString(key, it) } else null

    private fun JSONObject.readAndPutBool(key: String, defaultValue: Boolean, editor: SharedPreferences.Editor): Boolean? =
        if (has(key)) optBoolean(key, defaultValue).also { editor.putBoolean(key, it) } else null

    private fun JSONObject.readAndPutIntClamped(key: String, defaultValue: Int, range: IntRange, editor: SharedPreferences.Editor): Int? =
        if (has(key)) optInt(key, defaultValue).coerceIn(range).also { editor.putInt(key, it) } else null

    private fun JSONObject.optPresentInt(key: String, defaultValue: Int): Int? =
        if (has(key)) optInt(key, defaultValue) else null

    private inline fun <T> JSONObject.optMappedString(key: String, fallback: String = "", map: (String) -> T?): T? =
        if (has(key)) map(optString(key, fallback)) else null

    private fun parseStringArray(arr: JSONArray, normalizePath: Boolean): Set<String> = buildSet {
        for (i in 0 until arr.length()) {
            val raw = arr.optString(i, "")
            val item = if (normalizePath) raw.replace('\\', '/').trimEnd('/') else raw.trim()
            if (item.isNotBlank()) add(item)
        }
    }
}
