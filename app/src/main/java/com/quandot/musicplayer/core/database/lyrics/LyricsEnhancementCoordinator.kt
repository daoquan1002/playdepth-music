/** LyricsEnhancementCoordinator — 4-tier hybrid orchestrator for lyrics transliteration & translation. */
package com.quandot.musicplayer.core.database.lyrics

import android.content.Context
import androidx.core.content.edit
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.LocaleUtils
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.database.CachedLyricEnhancementRow
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.model.ByokProviderType
import com.quandot.musicplayer.core.model.EnhancementSource
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricsDisplayMode
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.TranslationProviderMode
import com.quandot.musicplayer.core.network.lyrics.ByokAiProvider
import com.quandot.musicplayer.core.network.lyrics.EnhancementRequest
import com.quandot.musicplayer.core.network.lyrics.FreeTranslateProvider
import com.quandot.musicplayer.core.network.lyrics.LineEnhancement
import com.quandot.musicplayer.core.network.lyrics.LyricsApiKeyVault
import com.quandot.musicplayer.core.network.lyrics.LyricsEnhancementProvider

// ═══ Constants & Persistence Abstraction ═══
private const val ENH_MEMORY_CACHE_CAPACITY = 128
private const val DISPLAY_MODE_PREFS_NAME = "lyrics_enhancement_ui_state"
private const val KEY_DISPLAY_MODE = "selected_display_mode"
private const val KEY_DISPLAY_MODE_SONG_ID = "selected_display_mode_song_id"

internal interface LyricEnhancementStore {
    fun get(sha256: String, targetLang: String): CachedLyricEnhancementRow?
    fun upsert(sha256: String, targetLang: String, linesJson: String, sourceType: String)
}

internal class SqliteLyricEnhancementStore(
    private val dbHelper: MusicDbHelper,
) : LyricEnhancementStore {
    override fun get(sha256: String, targetLang: String): CachedLyricEnhancementRow? =
        dbHelper.getLyricEnhancement(sha256, targetLang)

    override fun upsert(sha256: String, targetLang: String, linesJson: String, sourceType: String) {
        dbHelper.upsertLyricEnhancement(sha256, targetLang, linesJson, sourceType)
    }
}

// ═══ Coordinator ═══
class LyricsEnhancementCoordinator internal constructor(
    private val store: LyricEnhancementStore,
    private val keyVault: LyricsApiKeyVault?,
    private val appContext: Context? = null,
    private val onlineProviderOverride: ((LyricsEnhancementConfig, Boolean) -> LyricsEnhancementProvider?)? = null,
) {
    constructor(
        dbHelper: MusicDbHelper,
        keyVault: LyricsApiKeyVault,
        appContext: Context? = null,
    ) : this(SqliteLyricEnhancementStore(dbHelper), keyVault, appContext)

    private data class MemoryCacheKey(val songId: Long, val targetLang: String, val keepPinyinDiacritics: Boolean)

    private data class InFlightKey(
        val sha256: String,
        val targetLang: String,
        val wantsTr: Boolean,
        val wantsTl: Boolean,
        val forceByokUpgrade: Boolean,
        val providerMode: TranslationProviderMode,
        val activeProfileId: String?,
    )

    private data class OnlineExecutionResult(val document: LyricDocument, val failed: Boolean)

    data class DisplayModeSelection(val mode: LyricsDisplayMode, val songId: Long)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val mapSerializer = MapSerializer(Int.serializer(), LineEnhancement.serializer())
    private val memoryLock = Any()
    private val memoryCache = object : LinkedHashMap<MemoryCacheKey, LyricDocument>(ENH_MEMORY_CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MemoryCacheKey, LyricDocument>?): Boolean =
            size > ENH_MEMORY_CACHE_CAPACITY
    }

    private val displayModePrefs by lazy(LazyThreadSafetyMode.PUBLICATION) {
        appContext?.getSharedPreferences(DISPLAY_MODE_PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val _selectedDisplayMode = MutableStateFlow<DisplayModeSelection?>(loadPersistedDisplayMode())
    val selectedDisplayMode: StateFlow<DisplayModeSelection?> = _selectedDisplayMode.asStateFlow()

    @Volatile
    private var lastObservedSongId: Long? = null
    private val inFlightScope = CoroutineScope(SupervisorJob() + AppDispatchers.ioWorker)
    private val inFlightJobs = ConcurrentHashMap<InFlightKey, Deferred<OnlineExecutionResult>>()

    fun clearMemoryCache() {
        synchronized(memoryLock) { memoryCache.clear() }
    }

    fun setDisplayMode(mode: LyricsDisplayMode?, songId: Long = lastObservedSongId ?: 0L) {
        val next = mode?.let { DisplayModeSelection(it, songId) }
        _selectedDisplayMode.value = next
        persistDisplayMode(next)
    }

    fun onActiveSongChanged(songId: Long) {
        if ((songId == 0L) || (songId == lastObservedSongId)) return
        val isInitialObservation = lastObservedSongId == null
        lastObservedSongId = songId
        if (isInitialObservation && (_selectedDisplayMode.value?.songId == songId)) return
        if (_selectedDisplayMode.value != null) {
            _selectedDisplayMode.value = null
            persistDisplayMode(null)
        }
    }

    fun peekMemoryCache(
        songId: Long,
        config: LyricsEnhancementConfig,
        expectedDocument: LyricDocument? = null,
    ): LyricDocument? {
        if (songId == 0L) return null
        val key = MemoryCacheKey(songId, resolveTargetLanguage(config.targetLanguage, appContext), config.keepPinyinDiacritics)
        val cached = synchronized(memoryLock) { memoryCache[key] } ?: return null
        return if ((expectedDocument == null) || hasMatchingLineTexts(cached, expectedDocument)) cached else null
    }

    suspend fun enhance(
        document: LyricDocument,
        config: LyricsEnhancementConfig,
        songId: Long = 0L,
        forceByokUpgrade: Boolean = false,
        onIntermediateUpdate: ((LyricDocument) -> Unit)? = null,
        onOnlineError: (() -> Unit)? = null,
    ): LyricDocument {
        if (document.isEmpty || document.isInstrumental) return document
        if (!config.isAnyEnhancementEnabled && !forceByokUpgrade) return document

        val targetLang = resolveTargetLanguage(config.targetLanguage, appContext)
        if (!forceByokUpgrade && (songId != 0L)) {
            peekMemoryCache(songId, config, expectedDocument = document)?.let { cachedDoc ->
                if ((!config.autoTransliterate || cachedDoc.hasAnyTransliteration) &&
                    (!config.autoTranslate || cachedDoc.hasAnyTranslation)
                ) return cachedDoc
            }
        }

        val isDeepLOnly = (config.providerMode == TranslationProviderMode.BYOK) && (config.byokProvider == ByokProviderType.DEEPL)
        val requestFull = (config.autoTransliterate || config.autoTranslate || forceByokUpgrade) && !isDeepLOnly
        val wantsTr = (config.autoTransliterate || requestFull) && !document.hasAnyTransliteration
        val wantsTl = (config.autoTranslate || requestFull || forceByokUpgrade) && !document.hasAnyTranslation
        if (!wantsTr && !wantsTl) {
            val embeddedDoc = if (document.hasAnyTransliteration || document.hasAnyTranslation) document.copy(enhancementSource = EnhancementSource.EMBEDDED) else document
            return embeddedDoc.also { storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, it) }
        }

        val analysis = LyricsScriptDetector.detect(document.lines, targetLang, config.keepPinyinDiacritics, resolveAppUiLanguage(appContext))
        val effectiveWantsTr = wantsTr && (analysis.supportsOfflineIcu || analysis.requiresOnlineTransliteration)
        val effectiveWantsTl = wantsTl && (!analysis.skipEnhancement || forceByokUpgrade)
        if (!effectiveWantsTr && !effectiveWantsTl) return document.also { storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, it) }

        val sha256 = withContext(Dispatchers.Default) { computeLyricsSha256(document.lines.map { it.text }) }
        var workingDoc = document
        if (!forceByokUpgrade) {
            val cachedRow = withContext(Dispatchers.IO) { store.get(sha256, targetLang) }
            if (cachedRow != null) {
                val cachedSource = runCatching { EnhancementSource.valueOf(cachedRow.sourceType) }.getOrDefault(EnhancementSource.FREE_API)
                val isStaleHanIcu = (cachedSource == EnhancementSource.ICU_OFFLINE) && (analysis.primaryScript == DetectedScript.HAN_ONLY)
                if (!isStaleHanIcu) {
                    val mergedCached = applyEnhancements(document, decodeEnhancementMap(cachedRow.linesJson), cachedSource)
                    if ((!effectiveWantsTr || mergedCached.hasAnyTransliteration) && (!effectiveWantsTl || mergedCached.hasAnyTranslation)) {
                        return mergedCached.also { storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, it) }
                    }
                    workingDoc = mergedCached
                }
            }
        }

        coroutineContext.ensureActive()
        if (effectiveWantsTr && !workingDoc.hasAnyTransliteration && analysis.supportsOfflineIcu && OfflineIcuTransliterator.isSupported()) {
            val icuDoc = OfflineIcuTransliterator.transliterate(workingDoc, analysis)
            if (icuDoc !== workingDoc) {
                workingDoc = icuDoc
                storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, workingDoc)
                onIntermediateUpdate?.invoke(workingDoc)
            }
        }

        val stillNeedsOnlineTr = effectiveWantsTr && !isDeepLOnly && (
            forceByokUpgrade || (!workingDoc.hasAnyTransliteration && (analysis.requiresOnlineTransliteration || (analysis.supportsOfflineIcu && !OfflineIcuTransliterator.isSupported())))
            )
        val stillNeedsOnlineTl = effectiveWantsTl && (forceByokUpgrade || !workingDoc.hasAnyTranslation)
        if (!stillNeedsOnlineTr && !stillNeedsOnlineTl) {
            if (workingDoc.enhancementSource == EnhancementSource.ICU_OFFLINE) {
                persistEnhancementMap(sha256, targetLang, extractEnhancementMap(workingDoc), EnhancementSource.ICU_OFFLINE)
            }
            return workingDoc.also { storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, it) }
        }

        coroutineContext.ensureActive()
        val inFlightKey = InFlightKey(sha256, targetLang, stillNeedsOnlineTr, stillNeedsOnlineTl, forceByokUpgrade, config.providerMode, config.activeByokProfileId)
        val docSnapshot = workingDoc
        val deferred = inFlightJobs[inFlightKey] ?: run {
            val created = inFlightScope.async(start = CoroutineStart.LAZY) {
                executeOnlineEnhancement(docSnapshot, config, sha256, targetLang, stillNeedsOnlineTr, stillNeedsOnlineTl, analysis, forceByokUpgrade)
            }
            val existing = inFlightJobs.putIfAbsent(inFlightKey, created)
            if (existing == null) {
                created.invokeOnCompletion { inFlightJobs.remove(inFlightKey, created) }
                created.start()
                created
            } else {
                created.cancel()
                existing
            }
        }

        val outcome = deferred.await()
        if (outcome.failed) {
            onOnlineError?.invoke()
            if (!forceByokUpgrade) storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, outcome.document)
            return outcome.document
        }
        return outcome.document.also { storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, it) }
    }

    suspend fun testProviderConnection(config: LyricsEnhancementConfig): Result<String> {
        val provider = resolveOnlineProvider(config, config.providerMode == TranslationProviderMode.BYOK)
            ?: return Result.failure(IllegalStateException("API key is missing"))
        return provider.testConnection()
    }

    suspend fun testDraftFreeEndpoint(customEndpoint: String): Result<String> =
        FreeTranslateProvider(customEndpoint = customEndpoint.trim()).testConnection()

    suspend fun testDraftByokProvider(providerType: ByokProviderType, model: String, baseUrl: String, apiKey: String): Result<String> {
        if (apiKey.isBlank()) return Result.failure(IllegalStateException("API key is missing"))
        return ByokAiProvider(
            providerType = providerType,
            apiKey = apiKey.trim(),
            model = model.trim().ifEmpty { providerType.defaultModel },
            baseUrl = baseUrl.trim().ifEmpty { providerType.defaultBaseUrl },
        ).testConnection()
    }

    // ═══ Internal Execution, Cache & Storage Helpers ═══
    private fun loadPersistedDisplayMode(): DisplayModeSelection? {
        val prefs = displayModePrefs ?: return null
        val songId = prefs.getLong(KEY_DISPLAY_MODE_SONG_ID, 0L)
        val rawMode = prefs.getString(KEY_DISPLAY_MODE, null) ?: return null
        if (songId == 0L) return null
        val mode = runCatching { LyricsDisplayMode.valueOf(rawMode) }.getOrNull() ?: return null
        return DisplayModeSelection(mode, songId)
    }

    private fun persistDisplayMode(selection: DisplayModeSelection?) {
        displayModePrefs?.edit {
            if ((selection == null) || (selection.songId == 0L)) {
                remove(KEY_DISPLAY_MODE).remove(KEY_DISPLAY_MODE_SONG_ID)
            } else {
                putString(KEY_DISPLAY_MODE, selection.mode.name).putLong(KEY_DISPLAY_MODE_SONG_ID, selection.songId)
            }
        }
    }

    private fun storeMemoryCache(songId: Long, targetLang: String, keepPinyinDiacritics: Boolean, document: LyricDocument) {
        if (songId == 0L) return
        synchronized(memoryLock) { memoryCache[MemoryCacheKey(songId, targetLang, keepPinyinDiacritics)] = document }
    }

    private suspend fun executeOnlineEnhancement(
        workingDoc: LyricDocument,
        config: LyricsEnhancementConfig,
        sha256: String,
        targetLang: String,
        stillNeedsOnlineTr: Boolean,
        stillNeedsOnlineTl: Boolean,
        analysis: ScriptAnalysisResult,
        forceByokUpgrade: Boolean,
    ): OnlineExecutionResult {
        val provider = resolveOnlineProvider(config, forceByokUpgrade) ?: return OnlineExecutionResult(workingDoc, failed = true)
        val request = EnhancementRequest(workingDoc.lines.map { it.text }, targetLang, stillNeedsOnlineTr, stillNeedsOnlineTl, analysis)
        val remoteMap = provider.enhance(request).getOrElse { err ->
            PDLog.w(PDLog.UI, "LYRIC_ENHANCE_ONLINE_ERR", "provider=${provider.sourceType} err=${err.message}")
            return OnlineExecutionResult(workingDoc, failed = true)
        }
        if (remoteMap.isEmpty()) return OnlineExecutionResult(workingDoc, failed = true)
        val finalDoc = applyEnhancements(workingDoc, remoteMap, provider.sourceType, overwriteExisting = forceByokUpgrade)
        val combinedToPersist = extractEnhancementMap(finalDoc)
        if (combinedToPersist.isNotEmpty()) persistEnhancementMap(sha256, targetLang, combinedToPersist, provider.sourceType)
        return OnlineExecutionResult(finalDoc, failed = false)
    }

    private fun resolveOnlineProvider(config: LyricsEnhancementConfig, forceByokUpgrade: Boolean): LyricsEnhancementProvider? {
        onlineProviderOverride?.let { return it(config, forceByokUpgrade) }
        if (forceByokUpgrade || (config.providerMode == TranslationProviderMode.BYOK)) {
            val profileKey = config.activeByokProfileId?.let { keyVault?.getProfileApiKey(it) }
            val apiKey = (profileKey ?: keyVault?.getApiKey(config.byokProvider)).orEmpty()
            if (apiKey.isNotBlank()) {
                return ByokAiProvider(
                    providerType = config.byokProvider,
                    apiKey = apiKey,
                    model = config.byokModel.ifBlank { config.byokProvider.defaultModel },
                    baseUrl = config.byokBaseUrl.ifBlank { config.byokProvider.defaultBaseUrl },
                )
            }
            if (forceByokUpgrade) return null
        }
        return FreeTranslateProvider(customEndpoint = config.freeCustomEndpoint)
    }

    private suspend fun persistEnhancementMap(sha256: String, targetLang: String, map: Map<Int, LineEnhancement>, source: EnhancementSource) {
        withContext(Dispatchers.IO) {
            val encoded = runCatching { json.encodeToString(mapSerializer, map) }.getOrNull() ?: return@withContext
            store.upsert(sha256, targetLang, encoded, source.name)
        }
    }

    private fun hasMatchingLineTexts(cached: LyricDocument, expected: LyricDocument): Boolean =
        (cached.lines.size == expected.lines.size) && cached.lines.indices.all { cached.lines[it].text == expected.lines[it].text }

    private fun decodeEnhancementMap(linesJson: String): Map<Int, LineEnhancement> =
        runCatching { json.decodeFromString(mapSerializer, linesJson) }.getOrDefault(emptyMap())

    private fun extractEnhancementMap(document: LyricDocument): Map<Int, LineEnhancement> = buildMap {
        document.lines.forEachIndexed { idx, line ->
            val tr = line.romanization?.takeIf { it.isNotBlank() }
            val tl = line.translation?.takeIf { it.isNotBlank() }
            if ((tr != null) || (tl != null)) put(idx, LineEnhancement(tr, tl))
        }
    }

    internal fun applyEnhancements(
        document: LyricDocument,
        enhancements: Map<Int, LineEnhancement>,
        source: EnhancementSource,
        overwriteExisting: Boolean = false,
    ): LyricDocument {
        if (enhancements.isEmpty()) return document
        var anyChanged = false
        val updatedLines = document.lines.mapIndexed { idx, line ->
            val item = enhancements[idx] ?: return@mapIndexed line
            val incomingTr = LyricsScriptDetector.sanitizeTransliteration(line.text, item.tr)
            val incomingTl = item.tl?.takeIf { it.isNotBlank() }
            val existingTr = line.romanization?.takeIf { it.isNotBlank() }
            val existingTl = line.translation?.takeIf { it.isNotBlank() }
            val nextTr = if (overwriteExisting) incomingTr ?: existingTr else existingTr ?: incomingTr
            val nextTl = if (overwriteExisting) incomingTl ?: existingTl else existingTl ?: incomingTl
            if ((nextTr != line.romanization) || (nextTl != line.translation)) {
                anyChanged = true
                line.copy(romanization = nextTr, translation = nextTl)
            } else {
                line
            }
        }
        if (!anyChanged && (!overwriteExisting || (document.enhancementSource == source))) return document
        val resolvedSource = if ((document.enhancementSource == EnhancementSource.EMBEDDED) && (source == EnhancementSource.ICU_OFFLINE)) {
            EnhancementSource.EMBEDDED
        } else {
            source
        }
        return document.copy(lines = updatedLines, enhancementSource = resolvedSource)
    }

    companion object {
        @Volatile
        private var instance: LyricsEnhancementCoordinator? = null

        fun getInstance(context: Context): LyricsEnhancementCoordinator =
            instance ?: synchronized(this) {
                val appCtx = context.applicationContext
                instance ?: LyricsEnhancementCoordinator(
                    dbHelper = MusicDbHelper.getInstance(appCtx),
                    keyVault = LyricsApiKeyVault.getInstance(appCtx),
                    appContext = appCtx,
                ).also { instance = it }
            }

        fun resolveAppUiLanguage(context: Context? = null): String {
            val resolved = context?.let { runCatching { LocaleUtils.getResolvedLanguageCode(it) }.getOrNull() }
            val raw = resolved?.takeIf { it.isNotBlank() } ?: Locale.getDefault().language
            return raw.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_').ifBlank { "vi" }
        }

        fun resolveTargetLanguage(configured: String, context: Context? = null): String {
            val trimmed = configured.trim().lowercase(Locale.ROOT)
            return if (trimmed.isNotEmpty() && (trimmed != "auto")) trimmed else resolveAppUiLanguage(context)
        }

        internal fun computeLyricsSha256(lines: List<String>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (line in lines) {
                digest.update(line.trim().toByteArray(Charsets.UTF_8))
                digest.update('\n'.code.toByte())
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
