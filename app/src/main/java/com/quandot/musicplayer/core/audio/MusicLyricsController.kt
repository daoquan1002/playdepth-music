/** MusicLyricsController — Cohesive owner of lyrics display, sync delays, providers, cache, and BYOK/free translation profiles. */
package com.quandot.musicplayer.core.audio

import android.app.Application
import android.content.SharedPreferences
import androidx.core.content.edit
import java.net.URI
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.decodeSongLyricsDelays
import com.quandot.musicplayer.core.common.encodeSongLyricsDelays
import com.quandot.musicplayer.core.common.runSuspendCatching
import com.quandot.musicplayer.core.common.songLyricsDelayKey
import com.quandot.musicplayer.core.common.updateSongLyricsDelayMap
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.database.MusicRepository
import com.quandot.musicplayer.core.database.lyrics.LyricsEnhancementCoordinator
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.network.lyrics.LyricsApiKeyVault

import com.quandot.musicplayer.core.model.ByokProviderType
import com.quandot.musicplayer.core.model.FreeTranslationServerProfile
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.TranslationProviderMode
import com.quandot.musicplayer.core.model.TranslationProviderProfile

// ═══ Constants ═══
private const val LYRICS_DELAY_MIN_MS = -2_000
private const val LYRICS_DELAY_MAX_MS = 2_000

// ═══ Lyrics Controller ═══
internal class MusicLyricsController(
    private val app: Application,
    private val scope: CoroutineScope,
    private val prefs: SharedPreferences,
    private val repository: MusicRepository,
    private val exceptionHandler: CoroutineExceptionHandler,
) {

    // ═══ State Flows ═══
    private val _lyricsFontSize = MutableStateFlow(DEFAULT_LYRICS_FONT_SIZE)
    val lyricsFontSize: StateFlow<String> = _lyricsFontSize.asStateFlow()

    private val _lyricsAlignment = MutableStateFlow(DEFAULT_LYRICS_ALIGNMENT)
    val lyricsAlignment: StateFlow<String> = _lyricsAlignment.asStateFlow()

    private val _lyricsAutoScroll = MutableStateFlow(true)
    val lyricsAutoScroll: StateFlow<Boolean> = _lyricsAutoScroll.asStateFlow()

    private val _lyricsAutoOpenLandscape = MutableStateFlow(true)
    val lyricsAutoOpenLandscape: StateFlow<Boolean> = _lyricsAutoOpenLandscape.asStateFlow()

    private val _lyricsDelayNormalMs = MutableStateFlow(0)
    val lyricsDelayNormalMs: StateFlow<Int> = _lyricsDelayNormalMs.asStateFlow()

    private val _lyricsDelayBluetoothMs = MutableStateFlow(0)
    val lyricsDelayBluetoothMs: StateFlow<Int> = _lyricsDelayBluetoothMs.asStateFlow()

    private val _lyricsDelayBitPerfectMs = MutableStateFlow(0)
    val lyricsDelayBitPerfectMs: StateFlow<Int> = _lyricsDelayBitPerfectMs.asStateFlow()

    private val _songLyricsDelays = MutableStateFlow<Map<String, Int>>(emptyMap())
    val songLyricsDelays: StateFlow<Map<String, Int>> = _songLyricsDelays.asStateFlow()

    private val _lyricsAutoDownload = MutableStateFlow(true)
    val lyricsAutoDownload: StateFlow<Boolean> = _lyricsAutoDownload.asStateFlow()

    private val _lyricsPreferOnline = MutableStateFlow(false)
    val lyricsPreferOnline: StateFlow<Boolean> = _lyricsPreferOnline.asStateFlow()

    private val _lyricsWifiOnly = MutableStateFlow(false)
    val lyricsWifiOnly: StateFlow<Boolean> = _lyricsWifiOnly.asStateFlow()

    private val _lyricsProviders = MutableStateFlow(LyricsProviderConfig.defaultList())
    val lyricsProviders: StateFlow<List<LyricsProviderConfig>> = _lyricsProviders.asStateFlow()

    private val _lyricsCacheSizeFormatted = MutableStateFlow("0 B")
    val lyricsCacheSizeFormatted: StateFlow<String> = _lyricsCacheSizeFormatted.asStateFlow()

    private val _lyricsCacheVersion = MutableStateFlow(0)
    val lyricsCacheVersion: StateFlow<Int> = _lyricsCacheVersion.asStateFlow()

    private val _freeTranslationServers = MutableStateFlow<List<FreeTranslationServerProfile>>(emptyList())
    val freeTranslationServers: StateFlow<List<FreeTranslationServerProfile>> = _freeTranslationServers.asStateFlow()

    private val _translationProviderProfiles = MutableStateFlow<List<TranslationProviderProfile>>(emptyList())
    val translationProviderProfiles: StateFlow<List<TranslationProviderProfile>> = _translationProviderProfiles.asStateFlow()

    private val _lyricsEnhancementConfig = MutableStateFlow(LyricsEnhancementConfig())
    val lyricsEnhancementConfig: StateFlow<LyricsEnhancementConfig> = _lyricsEnhancementConfig.asStateFlow()

    // ═══ Internal State ═══
    internal val json = Json { ignoreUnknownKeys = true }
    internal val apiKeyVault: LyricsApiKeyVault by lazy { LyricsApiKeyVault.getInstance(app) }
    internal val profilesMutex = Mutex()
    private var hydrationJob: Job? = null

    // ═══ Initialization ═══
    fun initialize() {
        _lyricsFontSize.value = normalizeLyricsFontSize(
            prefs.getString(PREF_LYRICS_FONT_SIZE, DEFAULT_LYRICS_FONT_SIZE) ?: DEFAULT_LYRICS_FONT_SIZE,
        )
        _lyricsAlignment.value = normalizeLyricsAlignment(
            prefs.getString(PREF_LYRICS_ALIGNMENT, DEFAULT_LYRICS_ALIGNMENT) ?: DEFAULT_LYRICS_ALIGNMENT,
        )
        _lyricsAutoScroll.value = prefs.getBoolean(PREF_LYRICS_AUTO_SCROLL, true)
        _lyricsAutoOpenLandscape.value = prefs.getBoolean(PREF_LYRICS_AUTO_OPEN_LANDSCAPE, true)
        _lyricsDelayNormalMs.value = prefs.getInt(PREF_LYRICS_DELAY_NORMAL_MS, 0).coerceIn(LYRICS_DELAY_MIN_MS, LYRICS_DELAY_MAX_MS)
        _lyricsDelayBluetoothMs.value = prefs.getInt(PREF_LYRICS_DELAY_BLUETOOTH_MS, 0).coerceIn(LYRICS_DELAY_MIN_MS, LYRICS_DELAY_MAX_MS)
        _lyricsDelayBitPerfectMs.value = prefs.getInt(PREF_LYRICS_DELAY_BIT_PERFECT_MS, 0).coerceIn(LYRICS_DELAY_MIN_MS, LYRICS_DELAY_MAX_MS)
        val savedAutoDownload = prefs.getBoolean(PREF_LYRICS_AUTO_DOWNLOAD, true)
        _lyricsAutoDownload.value = savedAutoDownload
        _lyricsPreferOnline.value = savedAutoDownload && prefs.getBoolean(PREF_LYRICS_PREFER_ONLINE, false)
        _lyricsWifiOnly.value = prefs.getBoolean(PREF_LYRICS_WIFI_ONLY, false)

        hydrationJob = scope.launch(AppDispatchers.backgroundWorker + exceptionHandler) {
            hydrateHeavyPrefsAndMigrate()
        }
        refreshLyricsCacheSize()
    }

    suspend fun awaitHydrated() {
        hydrationJob?.join()
    }

    // ═══ Display & Delay Settings ═══
    fun setLyricsFontSize(size: String) {
        val normalized = normalizeLyricsFontSize(size)
        _lyricsFontSize.value = normalized
        prefs.edit { putString(PREF_LYRICS_FONT_SIZE, normalized) }
    }

    fun setLyricsAlignment(alignment: String) {
        val normalized = normalizeLyricsAlignment(alignment)
        _lyricsAlignment.value = normalized
        prefs.edit { putString(PREF_LYRICS_ALIGNMENT, normalized) }
    }

    fun setLyricsAutoScroll(enabled: Boolean) {
        _lyricsAutoScroll.value = enabled
        prefs.edit { putBoolean(PREF_LYRICS_AUTO_SCROLL, enabled) }
    }

    fun setLyricsAutoOpenLandscape(enabled: Boolean) {
        _lyricsAutoOpenLandscape.value = enabled
        prefs.edit { putBoolean(PREF_LYRICS_AUTO_OPEN_LANDSCAPE, enabled) }
    }

    fun setLyricsDelayNormalMs(delayMs: Int) {
        val clamped = delayMs.coerceIn(LYRICS_DELAY_MIN_MS, LYRICS_DELAY_MAX_MS)
        _lyricsDelayNormalMs.value = clamped
        prefs.edit { putInt(PREF_LYRICS_DELAY_NORMAL_MS, clamped) }
    }

    fun setLyricsDelayBluetoothMs(delayMs: Int) {
        val clamped = delayMs.coerceIn(LYRICS_DELAY_MIN_MS, LYRICS_DELAY_MAX_MS)
        _lyricsDelayBluetoothMs.value = clamped
        prefs.edit { putInt(PREF_LYRICS_DELAY_BLUETOOTH_MS, clamped) }
    }

    fun setLyricsDelayBitPerfectMs(delayMs: Int) {
        val clamped = delayMs.coerceIn(LYRICS_DELAY_MIN_MS, LYRICS_DELAY_MAX_MS)
        _lyricsDelayBitPerfectMs.value = clamped
        prefs.edit { putInt(PREF_LYRICS_DELAY_BIT_PERFECT_MS, clamped) }
    }

    fun getSongLyricsDelayMs(song: Song, delays: Map<String, Int> = _songLyricsDelays.value): Int =
        delays[songLyricsDelayKey(song)] ?: 0

    fun setSongLyricsDelayMs(song: Song, delayMs: Int) {
        val updated = updateSongLyricsDelayMap(_songLyricsDelays.value, song, delayMs)
        _songLyricsDelays.value = updated
        prefs.edit { putString(PREF_SONG_LYRICS_DELAYS, encodeSongLyricsDelays(updated)) }
    }

    // ═══ Fetch, Providers & Cache ═══
    fun setLyricsAutoDownload(enabled: Boolean) {
        val wasAutoDownload = _lyricsAutoDownload.value
        val wasPreferOnline = _lyricsPreferOnline.value
        _lyricsAutoDownload.value = enabled
        if (!enabled && wasPreferOnline) _lyricsPreferOnline.value = false
        prefs.edit {
            putBoolean(PREF_LYRICS_AUTO_DOWNLOAD, enabled)
            if (!enabled) putBoolean(PREF_LYRICS_PREFER_ONLINE, false)
        }
        if (!enabled && wasPreferOnline) {
            invalidateLyricsMemoryCache()
        } else if (enabled && !wasAutoDownload) {
            clearLyricsNegativeCacheAsync()
        }
    }

    fun setLyricsPreferOnline(enabled: Boolean) {
        val effective = enabled && _lyricsAutoDownload.value
        if (_lyricsPreferOnline.value == effective) return
        _lyricsPreferOnline.value = effective
        prefs.edit { putBoolean(PREF_LYRICS_PREFER_ONLINE, effective) }
        invalidateLyricsMemoryCache()
    }

    fun setLyricsWifiOnly(enabled: Boolean) {
        _lyricsWifiOnly.value = enabled
        prefs.edit { putBoolean(PREF_LYRICS_WIFI_ONLY, enabled) }
    }

    fun setLyricsProviderEnabled(id: String, enabled: Boolean) {
        val updated = _lyricsProviders.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        saveLyricsProviders(updated)
    }

    fun moveLyricsProvider(id: String, delta: Int) {
        val current = _lyricsProviders.value.toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, current.lastIndex)
        if (target == idx) return
        val moved = current.removeAt(idx)
        current.add(target, moved)
        saveLyricsProviders(current)
    }

    fun refreshLyricsCacheSize() {
        scope.launch(AppDispatchers.backgroundWorker + exceptionHandler) {
            val bytes = LyricsRepository.getInstance(app).getDiskCacheSizeBytes()
            _lyricsCacheSizeFormatted.value = repository.artCache.formatCacheSize(bytes)
        }
    }

    fun clearLyricsCache() {
        scope.launch(exceptionHandler) {
            withContext(AppDispatchers.backgroundWorker) {
                LyricsRepository.getInstance(app).clearAllCache()
                LyricsEnhancementCoordinator.getInstance(app).clearMemoryCache()
                MusicDbHelper.getInstance(app).clearLyricEnhancements()
            }
            _lyricsCacheVersion.update { it + 1 }
            refreshLyricsCacheSize()
        }
    }

    fun clearLyricsNegativeCacheAsync() {
        scope.launch(exceptionHandler) {
            withContext(AppDispatchers.backgroundWorker) {
                LyricsRepository.getInstance(app).clearNegativeNotFoundCache()
            }
            _lyricsCacheVersion.update { it + 1 }
        }
    }

    // ═══ Translation & Transliteration ═══
    fun setLyricsAutoTransliterate(enabled: Boolean) {
        _lyricsEnhancementConfig.update { it.copy(autoTransliterate = enabled) }
        prefs.edit { putBoolean(PREF_LYRICS_AUTO_TRANSLIT, enabled) }
        LyricsEnhancementCoordinator.getInstance(app).setDisplayMode(null)
    }

    fun setLyricsKeepPinyinDiacritics(keep: Boolean) {
        _lyricsEnhancementConfig.update { it.copy(keepPinyinDiacritics = keep) }
        prefs.edit { putBoolean(PREF_LYRICS_KEEP_PINYIN_DIACRITICS, keep) }
    }

    fun setLyricsAutoTranslate(enabled: Boolean) {
        _lyricsEnhancementConfig.update { it.copy(autoTranslate = enabled) }
        prefs.edit { putBoolean(PREF_LYRICS_AUTO_TRANSLATE, enabled) }
        LyricsEnhancementCoordinator.getInstance(app).setDisplayMode(null)
    }

    fun setLyricsTargetLanguage(langCode: String) {
        val cleaned = normalizeBcp47LanguageTag(langCode)
        _lyricsEnhancementConfig.update { it.copy(targetLanguage = cleaned) }
        prefs.edit { putString(PREF_LYRICS_TARGET_LANG, cleaned) }
    }

    fun setLyricsProviderMode(mode: TranslationProviderMode) {
        val effectiveMode = if ((mode == TranslationProviderMode.BYOK) && _translationProviderProfiles.value.isEmpty()) {
            TranslationProviderMode.FREE
        } else {
            mode
        }
        _lyricsEnhancementConfig.update { it.copy(providerMode = effectiveMode) }
        prefs.edit { putString(PREF_LYRICS_PROVIDER_MODE, effectiveMode.name) }
    }

    fun saveFreeTranslationServer(draft: FreeTranslationServerProfile, onSaved: () -> Unit = {}) {
        val cleanedUrl = draft.endpointUrl.trim()
        if (cleanedUrl.isBlank()) return
        if (draft.id == FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID) return
        val isNew = draft.id.isBlank()
        val resolvedId = if (isNew) UUID.randomUUID().toString() else draft.id
        val fallbackAlias = runCatching { URI(cleanedUrl).host?.takeIf { it.isNotBlank() } }
            .getOrNull() ?: cleanedUrl
        val normalized = draft.copy(
            id = resolvedId,
            alias = draft.alias.trim().ifEmpty { fallbackAlias },
            endpointUrl = cleanedUrl,
        )
        val currentList = _freeTranslationServers.value.toMutableList()
        val existingIdx = currentList.indexOfFirst { it.id == resolvedId }
        if (existingIdx >= 0) currentList[existingIdx] = normalized else currentList.add(normalized)
        val updatedList = currentList.toList()
        val shouldActivate = isNew || (_lyricsEnhancementConfig.value.activeFreeServerId == resolvedId)
        val nextActiveId = if (shouldActivate) resolvedId else _lyricsEnhancementConfig.value.activeFreeServerId
        val nextEndpoint = if (nextActiveId == FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID) {
            ""
        } else {
            updatedList.firstOrNull { it.id == nextActiveId }?.endpointUrl.orEmpty()
        }
        persistFreeTranslationServers(updatedList, nextActiveId, nextEndpoint)
        _freeTranslationServers.value = updatedList
        _lyricsEnhancementConfig.update {
            it.copy(
                providerMode = if (shouldActivate) TranslationProviderMode.FREE else it.providerMode,
                activeFreeServerId = nextActiveId,
                freeCustomEndpoint = nextEndpoint,
            )
        }
        if (shouldActivate) prefs.edit { putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.FREE.name) }
        onSaved()
    }

    fun selectFreeTranslationServer(serverId: String) {
        val (resolvedId, resolvedEndpoint) = if (serverId == FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID) {
            FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID to ""
        } else {
            val target = _freeTranslationServers.value.firstOrNull { it.id == serverId } ?: return
            target.id to target.endpointUrl
        }
        prefs.edit {
            putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.FREE.name)
            putString(PREF_LYRICS_ACTIVE_FREE_SERVER_ID, resolvedId)
            putString(PREF_LYRICS_FREE_ENDPOINT, resolvedEndpoint)
        }
        _lyricsEnhancementConfig.update {
            it.copy(
                providerMode = TranslationProviderMode.FREE,
                activeFreeServerId = resolvedId,
                freeCustomEndpoint = resolvedEndpoint,
            )
        }
    }

    fun deleteFreeTranslationServer(serverId: String) {
        if (serverId == FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID) return
        val remaining = _freeTranslationServers.value.filterNot { it.id == serverId }
        val wasActive = _lyricsEnhancementConfig.value.activeFreeServerId == serverId
        val nextActiveId = if (wasActive) {
            FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID
        } else {
            _lyricsEnhancementConfig.value.activeFreeServerId
        }
        val nextEndpoint = if (nextActiveId == FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID) {
            ""
        } else {
            remaining.firstOrNull { it.id == nextActiveId }?.endpointUrl.orEmpty()
        }
        persistFreeTranslationServers(remaining, nextActiveId, nextEndpoint)
        _freeTranslationServers.value = remaining
        _lyricsEnhancementConfig.update {
            it.copy(activeFreeServerId = nextActiveId, freeCustomEndpoint = nextEndpoint)
        }
    }

    suspend fun getTranslationProviderApiKey(profileId: String): String =
        withContext(AppDispatchers.backgroundWorker) {
            apiKeyVault.getProfileApiKey(profileId).orEmpty()
        }

    suspend fun testDraftFreeTranslationEndpoint(customEndpoint: String): Result<String> =
        withContext(Dispatchers.IO) {
            LyricsEnhancementCoordinator.getInstance(app).testDraftFreeEndpoint(customEndpoint)
        }

    suspend fun testDraftTranslationProvider(
        providerType: ByokProviderType,
        model: String,
        baseUrl: String,
        apiKey: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        LyricsEnhancementCoordinator.getInstance(app).testDraftByokProvider(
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
        scope.launch(exceptionHandler) {
            val result = runSuspendCatching {
                profilesMutex.withLock {
                    withContext(AppDispatchers.backgroundWorker) {
                        val isNew = draft.id.isBlank()
                        val resolvedId = if (isNew) UUID.randomUUID().toString() else draft.id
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
                                ByokProviderType.OTHER -> app.getString(R.string.settings_lyrics_byok_other)
                            }
                        }
                        val normalized = draft.copy(
                            id = resolvedId,
                            alias = resolvedAlias,
                            model = resolvedModel,
                            baseUrl = resolvedBaseUrl,
                        )
                        val currentList = _translationProviderProfiles.value.toMutableList()
                        val existingIdx = currentList.indexOfFirst { it.id == resolvedId }
                        if (existingIdx >= 0) currentList[existingIdx] = normalized else currentList.add(normalized)
                        val updatedList = currentList.toList()
                        val nextActiveId = _lyricsEnhancementConfig.value.activeByokProfileId
                            ?.takeIf { id -> updatedList.any { it.id == id } }
                            ?: resolvedId
                        val activeProfile = updatedList.firstOrNull { it.id == nextActiveId } ?: normalized
                        if (apiKey != null) apiKeyVault.saveProfileApiKey(resolvedId, apiKey)
                        persistTranslationProviderProfiles(updatedList, activeProfile)
                        if (activateByok) {
                            prefs.edit { putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.BYOK.name) }
                        }
                        val hasKey = apiKeyVault.hasProfileApiKey(activeProfile.id)
                        _translationProviderProfiles.value = updatedList
                        _lyricsEnhancementConfig.update {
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
                    }
                }
            }
            result.onSuccess { onSaved() }.onFailure(onError)
        }
    }

    fun selectTranslationProviderProfile(profileId: String) {
        scope.launch(exceptionHandler) {
            runSuspendCatching {
                profilesMutex.withLock {
                    val target = _translationProviderProfiles.value.firstOrNull { it.id == profileId }
                        ?: return@withLock
                    val hasKey = withContext(AppDispatchers.backgroundWorker) {
                        prefs.edit {
                            putString(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID, target.id)
                            putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.BYOK.name)
                            putString(PREF_LYRICS_BYOK_PROVIDER, target.providerType.name)
                            putString(PREF_LYRICS_BYOK_MODEL, target.model)
                            putString(PREF_LYRICS_BYOK_BASE_URL, target.baseUrl)
                        }
                        apiKeyVault.hasProfileApiKey(target.id)
                    }
                    _lyricsEnhancementConfig.update {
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
            }.onFailure { err ->
                PDLog.e(PDLog.UI, "BYOK_SELECT_ERR", "err=${err.message}", err)
            }
        }
    }

    fun deleteTranslationProviderProfile(profileId: String) {
        scope.launch(exceptionHandler) {
            runSuspendCatching {
                profilesMutex.withLock {
                    withContext(AppDispatchers.backgroundWorker) {
                        apiKeyVault.deleteProfileApiKey(profileId)
                        val remaining = _translationProviderProfiles.value.filterNot { it.id == profileId }
                        val curActiveId = _lyricsEnhancementConfig.value.activeByokProfileId
                        val nextActive = if (curActiveId == profileId) {
                            remaining.firstOrNull()
                        } else {
                            remaining.firstOrNull { it.id == curActiveId } ?: remaining.firstOrNull()
                        }
                        persistTranslationProviderProfiles(remaining, nextActive)
                        val nextHasKey = nextActive?.let { apiKeyVault.hasProfileApiKey(it.id) } ?: false
                        _translationProviderProfiles.value = remaining
                        _lyricsEnhancementConfig.update { cur ->
                            if (nextActive != null) {
                                cur.copy(
                                    byokProvider = nextActive.providerType,
                                    byokModel = nextActive.model,
                                    byokBaseUrl = nextActive.baseUrl,
                                    activeByokProfileId = nextActive.id,
                                    activeByokProfileName = nextActive.alias,
                                    hasByokApiKey = nextHasKey,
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
            }.onFailure { err ->
                PDLog.e(PDLog.UI, "BYOK_DELETE_ERR", "err=${err.message}", err)
            }
        }
    }

    // ═══ Serialization & Backup Helpers ═══
    internal fun ensureBuiltInProvidersPresent(list: List<LyricsProviderConfig>): List<LyricsProviderConfig> {
        val builtInById = LyricsProviderConfig.defaultList().associateBy { it.id }
        val result = ArrayList<LyricsProviderConfig>(list.size + builtInById.size)
        val seenIds = HashSet<String>()
        for (item in list) {
            if (!seenIds.add(item.id)) continue
            val canonical = builtInById[item.id]
            if (canonical != null) {
                result.add(canonical.copy(enabled = item.enabled))
            } else if (item.baseUrl.isNotBlank()) {
                result.add(item)
            }
        }
        for (canonical in LyricsProviderConfig.defaultList()) {
            if (seenIds.add(canonical.id)) result.add(canonical)
        }
        return result
    }

    internal fun decodeLyricsProviders(raw: String?): List<LyricsProviderConfig> {
        if (raw.isNullOrBlank()) return LyricsProviderConfig.defaultList()
        val decoded = runCatching {
            json.decodeFromString(ListSerializer(LyricsProviderConfig.serializer()), raw)
        }.getOrNull() ?: return LyricsProviderConfig.defaultList()
        return ensureBuiltInProvidersPresent(decoded)
    }

    internal fun encodeLyricsProviders(list: List<LyricsProviderConfig>): String =
        json.encodeToString(ListSerializer(LyricsProviderConfig.serializer()), list)

    internal fun decodeFreeTranslationServers(raw: String?): List<FreeTranslationServerProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(FreeTranslationServerProfile.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    internal fun encodeFreeTranslationServers(list: List<FreeTranslationServerProfile>): String =
        json.encodeToString(ListSerializer(FreeTranslationServerProfile.serializer()), list)

    internal fun decodeTranslationProviderProfiles(raw: String?): List<TranslationProviderProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(TranslationProviderProfile.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    internal fun encodeTranslationProviderProfiles(list: List<TranslationProviderProfile>): String =
        json.encodeToString(ListSerializer(TranslationProviderProfile.serializer()), list)

    internal fun applyBackupDisplayState(
        fontSize: String?,
        alignment: String?,
        autoScroll: Boolean?,
        autoOpenLandscape: Boolean?,
        delayNormalMs: Int?,
        delayBluetoothMs: Int?,
        delayBitPerfectMs: Int?,
        songDelays: Map<String, Int>?,
        autoDownload: Boolean?,
        preferOnline: Boolean?,
        wifiOnly: Boolean?,
        providers: List<LyricsProviderConfig>?,
    ) {
        fontSize?.let { _lyricsFontSize.value = it }
        alignment?.let { _lyricsAlignment.value = it }
        autoScroll?.let { _lyricsAutoScroll.value = it }
        autoOpenLandscape?.let { _lyricsAutoOpenLandscape.value = it }
        delayNormalMs?.let { _lyricsDelayNormalMs.value = it }
        delayBluetoothMs?.let { _lyricsDelayBluetoothMs.value = it }
        delayBitPerfectMs?.let { _lyricsDelayBitPerfectMs.value = it }
        songDelays?.let { _songLyricsDelays.value = it }
        autoDownload?.let { _lyricsAutoDownload.value = it }
        preferOnline?.let { _lyricsPreferOnline.value = it }
        wifiOnly?.let { _lyricsWifiOnly.value = it }
        providers?.let { _lyricsProviders.value = it }
    }

    internal fun applyBackupEnhancementState(
        freeServers: List<FreeTranslationServerProfile>?,
        byokProfiles: List<TranslationProviderProfile>?,
        enhancementConfig: LyricsEnhancementConfig,
    ) {
        freeServers?.let { _freeTranslationServers.value = it }
        byokProfiles?.let { _translationProviderProfiles.value = it }
        _lyricsEnhancementConfig.value = enhancementConfig
    }

    internal fun updateHasByokApiKey(hasKey: Boolean) {
        _lyricsEnhancementConfig.update { it.copy(hasByokApiKey = hasKey) }
    }

    // ═══ Private Helpers ═══
    private suspend fun hydrateHeavyPrefsAndMigrate() {
        val loadedDelays = decodeSongLyricsDelays(prefs.getString(PREF_SONG_LYRICS_DELAYS, null))
        val loadedProviders = decodeLyricsProviders(prefs.getString(PREF_LYRICS_PROVIDERS, null))
        val legacyFreeEndpoint = prefs.getString(PREF_LYRICS_FREE_ENDPOINT, "").orEmpty().trim()
        val rawFreeServers = decodeFreeTranslationServers(prefs.getString(PREF_LYRICS_FREE_SERVERS, null))
        val savedActiveFreeId = prefs.getString(PREF_LYRICS_ACTIVE_FREE_SERVER_ID, null)

        val (loadedFreeServers, resolvedActiveFreeId, resolvedFreeEndpoint) =
            if (rawFreeServers.isEmpty() && legacyFreeEndpoint.isNotBlank()) {
                val migratedId = UUID.randomUUID().toString()
                val hostLabel = runCatching { URI(legacyFreeEndpoint).host?.takeIf { it.isNotBlank() } }
                    .getOrNull() ?: legacyFreeEndpoint
                val migrated = listOf(
                    FreeTranslationServerProfile(
                        id = migratedId,
                        alias = hostLabel,
                        endpointUrl = legacyFreeEndpoint,
                    ),
                )
                persistFreeTranslationServers(migrated, migratedId, legacyFreeEndpoint)
                Triple(migrated, migratedId, legacyFreeEndpoint)
            } else {
                val matched = savedActiveFreeId
                    ?.takeIf { it != FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID }
                    ?.let { id -> rawFreeServers.firstOrNull { it.id == id } }
                if (matched != null) {
                    Triple(rawFreeServers, matched.id, matched.endpointUrl)
                } else {
                    Triple(rawFreeServers, FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID, "")
                }
            }

        _songLyricsDelays.value = loadedDelays
        _lyricsProviders.value = loadedProviders
        _freeTranslationServers.value = loadedFreeServers

        profilesMutex.withLock {
            val loadedProfiles = decodeTranslationProviderProfiles(
                prefs.getString(PREF_LYRICS_TRANSLATION_PROFILES, null),
            )
            val savedActiveProfileId = prefs.getString(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID, null)
            var activeProfile = loadedProfiles.firstOrNull { it.id == savedActiveProfileId }
                ?: loadedProfiles.firstOrNull()
            val savedByokProvider = activeProfile?.providerType ?: runCatching {
                ByokProviderType.valueOf(
                    prefs.getString(PREF_LYRICS_BYOK_PROVIDER, ByokProviderType.GEMINI.name)
                        ?: ByokProviderType.GEMINI.name,
                )
            }.getOrDefault(ByokProviderType.GEMINI)
            val savedProviderMode = runCatching {
                TranslationProviderMode.valueOf(
                    prefs.getString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.FREE.name)
                        ?: TranslationProviderMode.FREE.name,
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

            var finalProfiles = loadedProfiles
            var hasKey = if (activeProfile != null) {
                apiKeyVault.hasProfileApiKey(activeProfile.id) || apiKeyVault.hasApiKey(savedByokProvider)
            } else {
                apiKeyVault.hasApiKey(savedByokProvider)
            }

            if (finalProfiles.isEmpty() && _translationProviderProfiles.value.isEmpty() && hasKey) {
                val legacyKey = apiKeyVault.getApiKey(savedByokProvider).orEmpty()
                if (legacyKey.isNotBlank()) {
                    val migratedId = UUID.randomUUID().toString()
                    val migrated = TranslationProviderProfile(
                        id = migratedId,
                        alias = savedByokProvider.name.lowercase(Locale.ROOT)
                            .replaceFirstChar { it.uppercaseChar() },
                        providerType = savedByokProvider,
                        model = resolvedModel,
                        baseUrl = resolvedBaseUrl,
                    )
                    apiKeyVault.saveProfileApiKey(migratedId, legacyKey)
                    finalProfiles = listOf(migrated)
                    activeProfile = migrated
                    persistTranslationProviderProfiles(finalProfiles, migrated)
                    hasKey = true
                }
            }

            if (_translationProviderProfiles.value.isEmpty()) {
                _translationProviderProfiles.value = finalProfiles
            } else {
                finalProfiles = _translationProviderProfiles.value
                activeProfile = finalProfiles.firstOrNull { it.id == _lyricsEnhancementConfig.value.activeByokProfileId }
                    ?: finalProfiles.firstOrNull()
                hasKey = activeProfile?.let { apiKeyVault.hasProfileApiKey(it.id) } ?: false
            }

            val effectiveMode = if ((savedProviderMode == TranslationProviderMode.BYOK) && finalProfiles.isEmpty()) {
                prefs.edit { putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.FREE.name) }
                TranslationProviderMode.FREE
            } else {
                savedProviderMode
            }
            _lyricsEnhancementConfig.value = LyricsEnhancementConfig(
                autoTransliterate = prefs.getBoolean(PREF_LYRICS_AUTO_TRANSLIT, false),
                keepPinyinDiacritics = prefs.getBoolean(PREF_LYRICS_KEEP_PINYIN_DIACRITICS, true),
                autoTranslate = prefs.getBoolean(PREF_LYRICS_AUTO_TRANSLATE, false),
                targetLanguage = prefs.getString(PREF_LYRICS_TARGET_LANG, "").orEmpty(),
                providerMode = effectiveMode,
                freeCustomEndpoint = resolvedFreeEndpoint,
                activeFreeServerId = resolvedActiveFreeId,
                byokProvider = activeProfile?.providerType ?: savedByokProvider,
                byokModel = activeProfile?.model?.takeIf { it.isNotBlank() } ?: resolvedModel,
                byokBaseUrl = activeProfile?.baseUrl?.takeIf { it.isNotBlank() } ?: resolvedBaseUrl,
                activeByokProfileId = activeProfile?.id,
                activeByokProfileName = activeProfile?.alias,
                hasByokApiKey = hasKey,
            )
        }
    }

    internal fun invalidateLyricsMemoryCache() {
        scope.launch(exceptionHandler) {
            withContext(AppDispatchers.backgroundWorker) {
                LyricsRepository.getInstance(app).clearMemoryCache()
            }
            _lyricsCacheVersion.update { it + 1 }
        }
    }

    fun notifyLyricsCacheUpdated() {
        _lyricsCacheVersion.update { it + 1 }
        refreshLyricsCacheSize()
    }

    private fun saveLyricsProviders(updated: List<LyricsProviderConfig>) {
        val normalized = ensureBuiltInProvidersPresent(updated)
        _lyricsProviders.value = normalized
        prefs.edit { putString(PREF_LYRICS_PROVIDERS, encodeLyricsProviders(normalized)) }
        clearLyricsNegativeCacheAsync()
    }

    private fun persistFreeTranslationServers(
        servers: List<FreeTranslationServerProfile>,
        activeServerId: String,
        activeEndpoint: String,
    ) {
        prefs.edit {
            putString(PREF_LYRICS_FREE_SERVERS, encodeFreeTranslationServers(servers))
            putString(PREF_LYRICS_ACTIVE_FREE_SERVER_ID, activeServerId)
            putString(PREF_LYRICS_FREE_ENDPOINT, activeEndpoint)
        }
    }

    private fun persistTranslationProviderProfiles(
        profiles: List<TranslationProviderProfile>,
        activeProfile: TranslationProviderProfile?,
    ) {
        prefs.edit {
            putString(PREF_LYRICS_TRANSLATION_PROFILES, encodeTranslationProviderProfiles(profiles))
            if (activeProfile != null) {
                putString(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID, activeProfile.id)
                putString(PREF_LYRICS_BYOK_PROVIDER, activeProfile.providerType.name)
                putString(PREF_LYRICS_BYOK_MODEL, activeProfile.model)
                putString(PREF_LYRICS_BYOK_BASE_URL, activeProfile.baseUrl)
            } else {
                remove(PREF_LYRICS_ACTIVE_BYOK_PROFILE_ID)
                remove(PREF_LYRICS_BYOK_PROVIDER)
                remove(PREF_LYRICS_BYOK_MODEL)
                remove(PREF_LYRICS_BYOK_BASE_URL)
                putString(PREF_LYRICS_PROVIDER_MODE, TranslationProviderMode.FREE.name)
            }
        }
    }
}
