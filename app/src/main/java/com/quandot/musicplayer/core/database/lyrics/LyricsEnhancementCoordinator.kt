/**
 * LyricsEnhancementCoordinator — 4-tier hybrid orchestrator for lyrics transliteration & translation.
 *
 * @remarks
 * Coordinates:
 * 1. Tier 1 (Embedded/Sidecar): Preserves embedded TTML/YAML annotations and skips redundant work.
 * 2. Persistent SQLite Cache (`lyric_enhancements` keyed by `(lyric_sha256, target_lang)`),
 *    supporting explicit `FREE_API` -> `BYOK` cache upgrades.
 * 3. Tier 2 & 3 (Script Detector + Offline ICU): Runs on `Dispatchers.Default` and immediately
 *    emits an intermediate [LyricDocument] to UI before any network call completes.
 * 4. Tier 4 (Online Batch): Executes a single whole-song request via [FreeTranslateProvider] or
 *    [ByokAiProvider] on `Dispatchers.IO` and persists results back to SQLite.
 *
 * @see LyricsScriptDetector
 * @see OfflineIcuTransliterator
 * @see LyricsEnhancementProvider
 */
package com.quandot.musicplayer.core.database.lyrics

// External SDK / Jetpack / third-party libraries
import android.content.Context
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
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

// Internal modules
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.LocaleUtils
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.database.MusicDbHelper
import com.quandot.musicplayer.core.network.lyrics.ByokAiProvider
import com.quandot.musicplayer.core.network.lyrics.EnhancementRequest
import com.quandot.musicplayer.core.network.lyrics.FreeTranslateProvider
import com.quandot.musicplayer.core.network.lyrics.LineEnhancement
import com.quandot.musicplayer.core.network.lyrics.LyricsApiKeyVault
import com.quandot.musicplayer.core.network.lyrics.LyricsEnhancementProvider

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.EnhancementSource
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricsDisplayMode
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.TranslationProviderMode

// ═══ Constants ═══
private const val MEMORY_CACHE_CAPACITY = 128

// ═══ Coordinator ═══

class LyricsEnhancementCoordinator(
    private val dbHelper: MusicDbHelper,
    private val keyVault: LyricsApiKeyVault,
    private val appContext: Context? = null,
) {
    private data class MemoryCacheKey(
        val songId: Long,
        val targetLang: String,
        val keepPinyinDiacritics: Boolean,
    )

    private data class InFlightKey(
        val sha256: String,
        val targetLang: String,
        val wantsTr: Boolean,
        val wantsTl: Boolean,
        val forceByokUpgrade: Boolean,
        val providerMode: TranslationProviderMode,
        val activeProfileId: String?,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
    private val mapSerializer = MapSerializer(Int.serializer(), LineEnhancement.serializer())

    private val memoryLock = Any()
    private val memoryCache = object : LinkedHashMap<MemoryCacheKey, LyricDocument>(MEMORY_CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MemoryCacheKey, LyricDocument>?): Boolean =
            size > MEMORY_CACHE_CAPACITY
    }

    private data class OnlineExecutionResult(
        val document: LyricDocument,
        val failed: Boolean,
    )

    data class DisplayModeSelection(
        val mode: LyricsDisplayMode,
        val songId: Long,
    )

    private val _selectedDisplayMode = MutableStateFlow<DisplayModeSelection?>(null)
    val selectedDisplayMode: StateFlow<DisplayModeSelection?> = _selectedDisplayMode.asStateFlow()

    @Volatile
    private var lastObservedSongId: Long? = null

    fun setDisplayMode(mode: LyricsDisplayMode?, songId: Long = lastObservedSongId ?: 0L) {
        _selectedDisplayMode.value = mode?.let { DisplayModeSelection(mode = it, songId = songId) }
    }

    /**
     * Resets per-track manual display mode overrides back to the settings-driven default whenever
     * the active track changes (while preserving the selection across portrait/landscape rotations
     * on the same track).
     */
    fun onActiveSongChanged(songId: Long) {
        if (songId == 0L || songId == lastObservedSongId) return
        lastObservedSongId = songId
        _selectedDisplayMode.value = null
    }

    private val inFlightScope = CoroutineScope(SupervisorJob() + AppDispatchers.ioWorker)
    private val inFlightJobs = ConcurrentHashMap<InFlightKey, Deferred<OnlineExecutionResult>>()

    /**
     * Synchronously returns an already-enhanced [LyricDocument] from RAM so portrait/landscape
     * configuration changes render translated/romanized lyrics on the very first frame with zero
     * flicker and zero redundant SQLite or network calls.
     */
    fun peekMemoryCache(
        songId: Long,
        config: LyricsEnhancementConfig,
    ): LyricDocument? {
        if (songId == 0L) return null
        val key = MemoryCacheKey(
            songId = songId,
            targetLang = resolveTargetLanguage(config.targetLanguage),
            keepPinyinDiacritics = config.keepPinyinDiacritics,
        )
        return synchronized(memoryLock) { memoryCache[key] }
    }

    fun clearMemoryCache() {
        synchronized(memoryLock) { memoryCache.clear() }
    }

    private fun storeMemoryCache(
        songId: Long,
        targetLang: String,
        keepPinyinDiacritics: Boolean,
        document: LyricDocument,
    ) {
        if (songId == 0L) return
        val key = MemoryCacheKey(songId, targetLang, keepPinyinDiacritics)
        synchronized(memoryLock) { memoryCache[key] = document }
    }

    /**
     * Enhances [document] according to [config].
     *
     * Calls [onIntermediateUpdate] when offline ICU transliteration finishes before an online
     * translation request, so UI renders romanization immediately with zero perceived latency.
     * Calls [onOnlineError] when an online translation/transliteration attempt fails.
     */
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

        val targetLang = resolveTargetLanguage(config.targetLanguage)

        // Fast RAM hit for portrait/landscape rotations (bypassed on explicit AI re-translate)
        if (!forceByokUpgrade && songId != 0L) {
            peekMemoryCache(songId, config)?.let { cachedDoc ->
                val trReady = !config.autoTransliterate || cachedDoc.hasAnyTransliteration
                val tlReady = !config.autoTranslate || cachedDoc.hasAnyTranslation
                if (cachedDoc.lines.size == document.lines.size && trReady && tlReady) {
                    return cachedDoc
                }
            }
        }

        val hasEmbeddedTr = document.hasAnyTransliteration
        val hasEmbeddedTl = document.hasAnyTranslation
        val wantsTr = config.autoTransliterate && !hasEmbeddedTr
        val wantsTl = (config.autoTranslate || forceByokUpgrade) && !hasEmbeddedTl

        // Tier 1: All requested annotations already embedded in TTML/YAML sidecar
        if (!wantsTr && !wantsTl) {
            val embeddedDoc = if (hasEmbeddedTr || hasEmbeddedTl) {
                document.copy(enhancementSource = EnhancementSource.EMBEDDED)
            } else {
                document
            }
            storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, embeddedDoc)
            return embeddedDoc
        }

        // Tier 2: Script analysis on Dispatchers.Default BEFORE cache satisfaction check so
        // lyrics already matching the active app UI language or target language are never translated.
        val appUiLang = resolveAppUiLanguage(appContext)
        val analysis = LyricsScriptDetector.detect(
            lines = document.lines,
            targetLang = targetLang,
            keepPinyinDiacritics = config.keepPinyinDiacritics,
            uiLang = appUiLang,
        )
        val scriptNeedsTr = analysis.supportsOfflineIcu || analysis.requiresOnlineTransliteration
        val effectiveWantsTr = wantsTr && scriptNeedsTr
        val effectiveWantsTl = wantsTl && (!analysis.skipEnhancement || forceByokUpgrade)

        if (!effectiveWantsTr && !effectiveWantsTl) {
            storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, document)
            return document
        }

        val sha256 = withContext(Dispatchers.Default) {
            computeLyricsSha256(document.lines.map { it.text })
        }

        // SQLite cache lookup (bypassed only when user explicitly triggers "AI Re-translate")
        var workingDoc = document
        if (!forceByokUpgrade) {
            val cachedRow = withContext(Dispatchers.IO) {
                dbHelper.getLyricEnhancement(sha256, targetLang)
            }
            if (cachedRow != null) {
                val cachedMap = decodeEnhancementMap(cachedRow.linesJson)
                val cachedSource = runCatching { EnhancementSource.valueOf(cachedRow.sourceType) }
                    .getOrDefault(EnhancementSource.FREE_API)
                val mergedCached = applyEnhancements(document, cachedMap, cachedSource)
                val isOnlineCached = cachedSource == EnhancementSource.FREE_API || cachedSource == EnhancementSource.BYOK
                val trSatisfied = !effectiveWantsTr || mergedCached.hasAnyTransliteration || isOnlineCached
                val tlSatisfied = !effectiveWantsTl || mergedCached.hasAnyTranslation
                if (trSatisfied && tlSatisfied) {
                    storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, mergedCached)
                    return mergedCached
                }
                // Preserve already-cached annotations (e.g. translation) when upgrading to full mode
                workingDoc = mergedCached
            }
        }

        coroutineContext.ensureActive()

        // Tier 3: Offline Android ICU transliteration (Hangul, Han-only, Cyrillic on API 29+)
        if (effectiveWantsTr && !workingDoc.hasAnyTransliteration &&
            analysis.supportsOfflineIcu && OfflineIcuTransliterator.isSupported()
        ) {
            val icuDoc = OfflineIcuTransliterator.transliterate(workingDoc, analysis)
            if (icuDoc !== workingDoc) {
                workingDoc = icuDoc
                storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, workingDoc)
                onIntermediateUpdate?.invoke(workingDoc)
            }
        }

        val stillNeedsOnlineTr = effectiveWantsTr && !workingDoc.hasAnyTransliteration &&
            (analysis.requiresOnlineTransliteration || (analysis.supportsOfflineIcu && !OfflineIcuTransliterator.isSupported()))
        val stillNeedsOnlineTl = effectiveWantsTl && !workingDoc.hasAnyTranslation

        if (!stillNeedsOnlineTr && !stillNeedsOnlineTl) {
            if (workingDoc.enhancementSource == EnhancementSource.ICU_OFFLINE) {
                persistEnhancementMap(sha256, targetLang, extractEnhancementMap(workingDoc), EnhancementSource.ICU_OFFLINE)
            }
            storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, workingDoc)
            return workingDoc
        }

        coroutineContext.ensureActive()

        // Tier 4: Coalesce in-flight online requests so rotating portrait <-> landscape mid-request
        // awaits the exact same response instead of cancelling and burning tokens a second time.
        val inFlightKey = InFlightKey(
            sha256 = sha256,
            targetLang = targetLang,
            wantsTr = stillNeedsOnlineTr,
            wantsTl = stillNeedsOnlineTl,
            forceByokUpgrade = forceByokUpgrade,
            providerMode = config.providerMode,
            activeProfileId = config.activeByokProfileId,
        )
        val docSnapshot = workingDoc
        val deferred = inFlightJobs[inFlightKey] ?: run {
            val created = inFlightScope.async(start = CoroutineStart.LAZY) {
                executeOnlineEnhancement(
                    workingDoc = docSnapshot,
                    config = config,
                    sha256 = sha256,
                    targetLang = targetLang,
                    stillNeedsOnlineTr = stillNeedsOnlineTr,
                    stillNeedsOnlineTl = stillNeedsOnlineTl,
                    analysis = analysis,
                    forceByokUpgrade = forceByokUpgrade,
                )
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
            // Never overwrite an existing cached Free/ICU translation when a BYOK upgrade fails
            if (!forceByokUpgrade) {
                storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, outcome.document)
            }
            return outcome.document
        }
        storeMemoryCache(songId, targetLang, config.keepPinyinDiacritics, outcome.document)
        return outcome.document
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
        val provider = resolveOnlineProvider(config, forceByokUpgrade)
            ?: return OnlineExecutionResult(workingDoc, failed = true)
        val request = EnhancementRequest(
            lines = workingDoc.lines.map { it.text },
            targetLang = targetLang,
            needTransliteration = stillNeedsOnlineTr,
            needTranslation = stillNeedsOnlineTl,
            scriptAnalysis = analysis,
        )

        val remoteResult = provider.enhance(request)
        val remoteMap = remoteResult.getOrElse { err ->
            PDLog.w(PDLog.UI, "LYRIC_ENHANCE_ONLINE_ERR", "provider=${provider.sourceType} err=${err.message}")
            return OnlineExecutionResult(workingDoc, failed = true)
        }
        if (remoteMap.isEmpty()) return OnlineExecutionResult(workingDoc, failed = true)

        val finalDoc = applyEnhancements(workingDoc, remoteMap, provider.sourceType)
        val combinedToPersist = extractEnhancementMap(finalDoc)
        if (combinedToPersist.isNotEmpty()) {
            persistEnhancementMap(sha256, targetLang, combinedToPersist, provider.sourceType)
        }
        return OnlineExecutionResult(finalDoc, failed = false)
    }

    suspend fun testProviderConnection(config: LyricsEnhancementConfig): Result<String> {
        val provider = resolveOnlineProvider(config, forceByokUpgrade = config.providerMode == TranslationProviderMode.BYOK)
            ?: return Result.failure(IllegalStateException("API key is missing"))
        return provider.testConnection()
    }

    suspend fun testDraftFreeEndpoint(customEndpoint: String): Result<String> =
        FreeTranslateProvider(customEndpoint = customEndpoint.trim()).testConnection()

    suspend fun testDraftByokProvider(
        providerType: com.quandot.musicplayer.core.model.ByokProviderType,
        model: String,
        baseUrl: String,
        apiKey: String,
    ): Result<String> {
        if (apiKey.isBlank()) return Result.failure(IllegalStateException("API key is missing"))
        return ByokAiProvider(
            providerType = providerType,
            apiKey = apiKey.trim(),
            model = model.trim().ifEmpty { providerType.defaultModel },
            baseUrl = baseUrl.trim().ifEmpty { providerType.defaultBaseUrl },
        ).testConnection()
    }

    // ═══ Private Helpers ═══

    private fun resolveOnlineProvider(
        config: LyricsEnhancementConfig,
        forceByokUpgrade: Boolean,
    ): LyricsEnhancementProvider? {
        val useByok = forceByokUpgrade || config.providerMode == TranslationProviderMode.BYOK
        if (useByok) {
            val profileKey = config.activeByokProfileId?.let { keyVault.getProfileApiKey(it) }
            val apiKey = (profileKey ?: keyVault.getApiKey(config.byokProvider)).orEmpty()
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

    private suspend fun persistEnhancementMap(
        sha256: String,
        targetLang: String,
        map: Map<Int, LineEnhancement>,
        source: EnhancementSource,
    ) {
        withContext(Dispatchers.IO) {
            val encoded = runCatching { json.encodeToString(mapSerializer, map) }.getOrNull() ?: return@withContext
            dbHelper.upsertLyricEnhancement(
                lyricSha256 = sha256,
                targetLang = targetLang,
                linesJson = encoded,
                sourceType = source.name,
            )
        }
    }

    private fun decodeEnhancementMap(linesJson: String): Map<Int, LineEnhancement> =
        runCatching { json.decodeFromString(mapSerializer, linesJson) }.getOrDefault(emptyMap())

    private fun applyEnhancements(
        document: LyricDocument,
        enhancements: Map<Int, LineEnhancement>,
        source: EnhancementSource,
    ): LyricDocument {
        if (enhancements.isEmpty()) return document
        var anyChanged = false
        val updatedLines = document.lines.mapIndexed { idx, line ->
            val item = enhancements[idx] ?: return@mapIndexed line
            val nextTr = line.romanization?.takeIf { it.isNotBlank() } ?: item.tr?.takeIf { it.isNotBlank() }
            val nextTl = line.translation?.takeIf { it.isNotBlank() } ?: item.tl?.takeIf { it.isNotBlank() }
            if (nextTr != line.romanization || nextTl != line.translation) {
                anyChanged = true
                line.copy(romanization = nextTr, translation = nextTl)
            } else {
                line
            }
        }
        if (!anyChanged) return document
        val resolvedSource = if (document.enhancementSource == EnhancementSource.EMBEDDED && source == EnhancementSource.ICU_OFFLINE) {
            EnhancementSource.EMBEDDED
        } else {
            source
        }
        return document.copy(lines = updatedLines, enhancementSource = resolvedSource)
    }

    private fun extractEnhancementMap(document: LyricDocument): Map<Int, LineEnhancement> {
        val map = LinkedHashMap<Int, LineEnhancement>()
        document.lines.forEachIndexed { idx, line ->
            val tr = line.romanization?.takeIf { it.isNotBlank() }
            val tl = line.translation?.takeIf { it.isNotBlank() }
            if (tr != null || tl != null) {
                map[idx] = LineEnhancement(tr = tr, tl = tl)
            }
        }
        return map
    }

    companion object {
        @Volatile
        private var instance: LyricsEnhancementCoordinator? = null

        fun getInstance(context: Context): LyricsEnhancementCoordinator =
            instance ?: synchronized(this) {
                val appCtx = context.applicationContext
                instance ?: LyricsEnhancementCoordinator(
                    dbHelper = MusicDbHelper(appCtx),
                    keyVault = LyricsApiKeyVault.getInstance(appCtx),
                    appContext = appCtx,
                ).also { instance = it }
            }

        fun resolveAppUiLanguage(context: Context? = null): String {
            val resolved = if (context != null) {
                runCatching { LocaleUtils.getResolvedLanguageCode(context) }.getOrNull()
            } else {
                null
            }
            val raw = resolved?.takeIf { it.isNotBlank() } ?: Locale.getDefault().language
            return raw.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_').ifBlank { "vi" }
        }

        fun resolveTargetLanguage(configured: String, context: Context? = null): String {
            val trimmed = configured.trim().lowercase(Locale.ROOT)
            if (trimmed.isNotEmpty() && trimmed != "auto") return trimmed
            return resolveAppUiLanguage(context)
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
