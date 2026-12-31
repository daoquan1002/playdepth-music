/** NowPlayingLyricsPanel — Main lyrics container and 5-state display router for Now Playing sheets. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.audio.PlaybackServiceGateway
import com.quandot.musicplayer.core.database.lyrics.LyricsEnhancementCoordinator
import com.quandot.musicplayer.core.database.lyrics.LyricsFetchOptions
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.database.lyrics.LyricsScriptDetector
import com.quandot.musicplayer.core.database.lyrics.ScriptAnalysisResult
import com.quandot.musicplayer.core.database.lyrics.readBoundedImportLyricsText
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.model.ByokProviderType
import com.quandot.musicplayer.core.model.EnhancementSource
import com.quandot.musicplayer.core.model.LyricDocument
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricsDisplayMode
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.TranslationProviderMode

// ═══ Types & Contracts ═══
@Immutable
data class LyricsDelayConfig(
    val normalMs: Int = 0,
    val bluetoothMs: Int = 0,
    val bitPerfectMs: Int = 0,
    val audioOutputStateFlow: StateFlow<AudioOutputUiState>? = null,
)

internal val ENHANCE_CHIP_SHAPE = RoundedCornerShape(50)

// ═══ Main Lyrics Panel Container ═══
/** Top-level lyrics panel fetching online/local lyrics and routing display between Synced and Static views. */
@Composable
fun NowPlayingLyricsPanel(
    song: Song,
    currentPositionMsFlow: StateFlow<Long>,
    isActive: Boolean,
    isCompact: Boolean,
    onSeekToMs: (Long) -> Unit,
    modifier: Modifier = Modifier,
    isPanelOpen: Boolean = isActive,
    isPlaying: Boolean = true,
    isTabletExpanded: Boolean = false,
    syncButtonBottomPadding: Dp = 10.dp,
    syncButtonOffsetYPxProvider: (() -> Float)? = null,
    fontSizeMode: String = "medium",
    alignmentMode: String = "left",
    autoScrollEnabled: Boolean = true,
    syncDelayMs: Int = 0,
    delayConfig: LyricsDelayConfig? = null,
    songSyncDelayMs: Int = 0,
    onSongSyncDelayChange: ((Int) -> Unit)? = null,
    fetchOptions: LyricsFetchOptions = LyricsFetchOptions(),
    enhancementConfig: LyricsEnhancementConfig = LyricsEnhancementConfig(),
    lyricsCacheVersion: Int = 0,
    onLyricsCacheUpdated: (() -> Unit)? = null,
    primaryContentColor: Color = MaterialTheme.colorScheme.onSurface,
    secondaryContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    chipContainerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    chipContentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    edgeFadeTopColor: Color? = null,
    edgeFadeBottomColor: Color? = null,
) {
    val activeSyncDelayMs = if (delayConfig != null) {
        val outputState = delayConfig.audioOutputStateFlow?.collectWhenActive(isActive)?.value
        val isBtActive by PlaybackServiceGateway.isBluetoothOutputActive.collectWhenActive(isActive)
        when {
            outputState?.isDirectStreaming == true -> delayConfig.bitPerfectMs
            isBtActive -> delayConfig.bluetoothMs
            else -> delayConfig.normalMs
        }
    } else {
        syncDelayMs
    }
    val context = LocalContext.current
    val resources = LocalResources.current
    val repo = remember(context) { LyricsRepository.getInstance(context) }
    val enhancementCoordinator = remember(context) { LyricsEnhancementCoordinator.getInstance(context) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var reloadCandidateIndex by remember(song.id, lyricsCacheVersion) { mutableIntStateOf(0) }
    var forceRefreshNext by remember(song.id, lyricsCacheVersion) { mutableStateOf(value = false) }
    var showDelayDialog by remember { mutableStateOf(value = false) }
    var byokUpgradeNonce by remember(song.id, lyricsCacheVersion) { mutableIntStateOf(0) }
    var handledByokUpgradeNonce by remember(song.id, lyricsCacheVersion) { mutableIntStateOf(0) }
    var isEnhancing by remember(song.id, reloadNonce, lyricsCacheVersion) { mutableStateOf(false) }
    val defaultDisplayMode = remember(enhancementConfig.autoTransliterate, enhancementConfig.autoTranslate) {
        when {
            enhancementConfig.autoTransliterate && enhancementConfig.autoTranslate -> LyricsDisplayMode.FULL
            enhancementConfig.autoTransliterate -> LyricsDisplayMode.WITH_TRANSLITERATION
            enhancementConfig.autoTranslate -> LyricsDisplayMode.WITH_TRANSLATION
            else -> LyricsDisplayMode.ORIGINAL_ONLY
        }
    }
    LaunchedEffect(isActive, song.id) {
        if (!isActive) return@LaunchedEffect
        enhancementCoordinator.onActiveSongChanged(song.id)
        showDelayDialog = false
    }
    val persistedSelection by enhancementCoordinator.selectedDisplayMode.collectWhenActive(isActive)
    val displayMode = persistedSelection
        ?.takeIf { it.songId == song.id }
        ?.mode
        ?: defaultDisplayMode

    val initialCached = remember(song.id, reloadNonce, lyricsCacheVersion) {
        if (forceRefreshNext) null else repo.peekMemoryCache(song.id)
    }
    val initialEnhanced = remember(song.id, reloadNonce, lyricsCacheVersion, enhancementConfig, initialCached) {
        if (forceRefreshNext) {
            null
        } else {
            enhancementCoordinator.peekMemoryCache(
                songId = song.id,
                config = enhancementConfig,
                expectedDocument = initialCached,
            ) ?: initialCached
        }
    }
    var lastKnownBaseLyrics by remember(song.id, lyricsCacheVersion) { mutableStateOf<LyricDocument?>(null) }
    var lastKnownEnhancedLyrics by remember(song.id, lyricsCacheVersion) { mutableStateOf<LyricDocument?>(null) }
    var baseLyrics by remember(song.id, reloadNonce, lyricsCacheVersion) { mutableStateOf(initialCached) }
    var enhancedLyrics by remember(
        song.id,
        reloadNonce,
        lyricsCacheVersion,
        enhancementConfig.targetLanguage,
        enhancementConfig.keepPinyinDiacritics,
    ) {
        mutableStateOf(initialEnhanced)
    }
    var isLoading by remember(song.id, reloadNonce, lyricsCacheVersion) { mutableStateOf(initialCached == null) }
    var scriptAnalysisEntry by remember(
        song.id,
        lyricsCacheVersion,
        enhancementConfig.targetLanguage,
        enhancementConfig.keepPinyinDiacritics,
    ) {
        mutableStateOf<Pair<LyricDocument, ScriptAnalysisResult>?>(null)
    }

    LaunchedEffect(isActive, song.id, song.path, reloadNonce, lyricsCacheVersion, fetchOptions) {
        if (!isActive) return@LaunchedEffect
        val shouldForce = forceRefreshNext
        val candidateIdx = if (shouldForce) reloadCandidateIndex else 0
        val previousBase = lastKnownBaseLyrics
        val previousEnhanced = lastKnownEnhancedLyrics
        if ((baseLyrics == null) || shouldForce) {
            isLoading = true
            forceRefreshNext = false
            if (shouldForce) {
                byokUpgradeNonce = 0
                handledByokUpgradeNonce = 0
            }
            val loaded = repo.loadLyrics(
                song = song,
                options = fetchOptions,
                forceRefresh = shouldForce,
                candidateIndex = candidateIdx,
            )
            if (shouldForce && ((loaded == null) || (loaded.source != LyricSource.LRCLIB_REMOTE))) {
                Toast.makeText(
                    context,
                    resources.getString(R.string.toast_lyrics_online_not_found),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            val resolvedBase = if (shouldForce && (loaded == null) && (previousBase != null) && !previousBase.isEmpty) {
                previousBase
            } else {
                loaded
            }
            val resolvedEnhanced = when {
                shouldForce && (loaded == null) && (previousBase != null) && !previousBase.isEmpty ->
                    previousEnhanced ?: previousBase
                !shouldForce && (resolvedBase != null) ->
                    enhancementCoordinator.peekMemoryCache(song.id, enhancementConfig, expectedDocument = resolvedBase)
                        ?: resolvedBase
                else -> resolvedBase
            }
            val detectedScript = if ((resolvedBase != null) && !resolvedBase.isEmpty && !resolvedBase.isInstrumental) {
                val targetLang = LyricsEnhancementCoordinator.resolveTargetLanguage(enhancementConfig.targetLanguage, context)
                val uiLang = LyricsEnhancementCoordinator.resolveAppUiLanguage(context)
                LyricsScriptDetector.detect(
                    lines = resolvedBase.lines,
                    targetLang = targetLang,
                    keepPinyinDiacritics = enhancementConfig.keepPinyinDiacritics,
                    uiLang = uiLang,
                )
            } else {
                null
            }
            val didResetModeForRemote = shouldForce && (resolvedBase != null) && (resolvedBase.source == LyricSource.LRCLIB_REMOTE)
            if (didResetModeForRemote) {
                enhancementCoordinator.setDisplayMode(null, song.id)
            }
            if ((resolvedBase != null) && (detectedScript != null)) {
                scriptAnalysisEntry = resolvedBase to detectedScript
            }
            val canPreEnhance = shouldPrestartLyricsEnhancement(
                resolvedBase = resolvedBase,
                resolvedEnhanced = resolvedEnhanced,
                detectedScript = detectedScript,
                preferredMode = if (didResetModeForRemote) defaultDisplayMode else displayMode,
                enhancementConfig = enhancementConfig,
            )
            if (canPreEnhance) {
                isEnhancing = true
            }
            baseLyrics = resolvedBase
            enhancedLyrics = resolvedEnhanced
            if ((resolvedBase != null) && !resolvedBase.isEmpty) {
                lastKnownBaseLyrics = resolvedBase
                lastKnownEnhancedLyrics = resolvedEnhanced
            }
            isLoading = false
            if (loaded?.source == LyricSource.LRCLIB_REMOTE) {
                onLyricsCacheUpdated?.invoke()
            }
        }
    }

    LaunchedEffect(
        isActive,
        song.id,
        baseLyrics,
        enhancementConfig.targetLanguage,
        enhancementConfig.keepPinyinDiacritics,
    ) {
        if (!isActive) return@LaunchedEffect
        val doc = baseLyrics
        if ((doc == null) || doc.isEmpty || doc.isInstrumental) {
            scriptAnalysisEntry = null
            return@LaunchedEffect
        }
        if (scriptAnalysisEntry?.first === doc) return@LaunchedEffect
        val targetLang = LyricsEnhancementCoordinator.resolveTargetLanguage(enhancementConfig.targetLanguage, context)
        val uiLang = LyricsEnhancementCoordinator.resolveAppUiLanguage(context)
        val detected = LyricsScriptDetector.detect(
            lines = doc.lines,
            targetLang = targetLang,
            keepPinyinDiacritics = enhancementConfig.keepPinyinDiacritics,
            uiLang = uiLang,
        )
        scriptAnalysisEntry = doc to detected
    }

    val scriptAnalysis = scriptAnalysisEntry?.takeIf { it.first === baseLyrics }?.second

    val currentDoc = enhancedLyrics ?: baseLyrics
    val canTransliterate = (currentDoc?.hasAnyTransliteration == true) ||
        (scriptAnalysis?.let { it.supportsOfflineIcu || it.requiresOnlineTransliteration } == true)
    val canTranslate = (currentDoc?.hasAnyTranslation == true) ||
        (scriptAnalysis?.let { !it.skipEnhancement } == true)
    val effectiveDisplayMode = resolveEffectiveDisplayMode(
        preferred = displayMode,
        canTransliterate = canTransliterate,
        canTranslate = canTranslate,
        allowTranslationFallback = enhancementConfig.autoTranslate,
    )
    val needsTrForMode = (effectiveDisplayMode == LyricsDisplayMode.WITH_TRANSLITERATION) ||
        (effectiveDisplayMode == LyricsDisplayMode.FULL)
    val needsTlForMode = (effectiveDisplayMode == LyricsDisplayMode.WITH_TRANSLATION) ||
        (effectiveDisplayMode == LyricsDisplayMode.FULL)
    val isDeepLOnly = (enhancementConfig.providerMode == TranslationProviderMode.BYOK) &&
        (enhancementConfig.byokProvider == ByokProviderType.DEEPL)
    val wantsAnyForMode = needsTrForMode || needsTlForMode
    val effectiveEnhancementConfig = remember(enhancementConfig, needsTrForMode, needsTlForMode, isDeepLOnly) {
        enhancementConfig.copy(
            autoTransliterate = enhancementConfig.autoTransliterate || needsTrForMode || (wantsAnyForMode && !isDeepLOnly),
            autoTranslate = enhancementConfig.autoTranslate || needsTlForMode || wantsAnyForMode,
        )
    }

    LaunchedEffect(isActive, song.id, baseLyrics, effectiveEnhancementConfig, byokUpgradeNonce) {
        val sourceDoc = baseLyrics
        if (!isActive || (sourceDoc == null) || sourceDoc.isEmpty || sourceDoc.isInstrumental) {
            isEnhancing = false
            return@LaunchedEffect
        }
        val forceByok = byokUpgradeNonce != handledByokUpgradeNonce
        if (forceByok) {
            handledByokUpgradeNonce = byokUpgradeNonce
        }
        if (!effectiveEnhancementConfig.isAnyEnhancementEnabled && !forceByok) {
            isEnhancing = false
            enhancedLyrics = sourceDoc
            return@LaunchedEffect
        }
        val previousEnhanced = enhancedLyrics
        var failed = false
        isEnhancing = true
        try {
            val result = enhancementCoordinator.enhance(
                document = sourceDoc,
                config = effectiveEnhancementConfig,
                songId = song.id,
                forceByokUpgrade = forceByok,
                onIntermediateUpdate = { intermediate ->
                    if (!forceByok) enhancedLyrics = intermediate
                },
                onOnlineError = { failed = true },
            )
            if (failed) {
                Toast.makeText(
                    context,
                    resources.getString(R.string.toast_lyrics_translate_failed),
                    Toast.LENGTH_SHORT,
                ).show()
                if (forceByok) {
                    enhancedLyrics = previousEnhanced ?: result
                } else {
                    enhancedLyrics = result
                    if (persistedSelection?.songId == song.id) {
                        val fallbackMode = when {
                            (effectiveDisplayMode == LyricsDisplayMode.FULL) && result.hasAnyTransliteration ->
                                LyricsDisplayMode.WITH_TRANSLITERATION
                            (effectiveDisplayMode == LyricsDisplayMode.FULL) && result.hasAnyTranslation ->
                                LyricsDisplayMode.WITH_TRANSLATION
                            (effectiveDisplayMode == LyricsDisplayMode.WITH_TRANSLATION) && !result.hasAnyTranslation ->
                                LyricsDisplayMode.ORIGINAL_ONLY
                            (effectiveDisplayMode == LyricsDisplayMode.WITH_TRANSLITERATION) && !result.hasAnyTransliteration ->
                                LyricsDisplayMode.ORIGINAL_ONLY
                            else -> null
                        }
                        if (fallbackMode != null) {
                            enhancementCoordinator.setDisplayMode(fallbackMode, song.id)
                        }
                    }
                }
            } else {
                enhancedLyrics = result
                if (!result.isEmpty) {
                    lastKnownEnhancedLyrics = result
                }
            }
        } finally {
            isEnhancing = false
        }
    }

    val lyrics = enhancedLyrics ?: baseLyrics

    val triggerManualReload: () -> Unit = {
        val currentBase = baseLyrics
        if ((currentBase != null) && !currentBase.isEmpty) {
            lastKnownBaseLyrics = currentBase
            lastKnownEnhancedLyrics = enhancedLyrics ?: currentBase
        }
        val hasExistingRemote = (lyrics != null) && !lyrics.isEmpty &&
            ((lyrics.source == LyricSource.LRCLIB_REMOTE) || (lyrics.source == LyricSource.LOCAL_CACHE))
        if (hasExistingRemote) reloadCandidateIndex++ else reloadCandidateIndex = 0
        forceRefreshNext = true
        reloadNonce++
    }

    val coroutineScope = rememberCoroutineScope()
    val latestSong by rememberUpdatedState(song)
    val latestOnCacheUpdated by rememberUpdatedState(onLyricsCacheUpdated)
    val importLyricsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val targetSong = latestSong
        coroutineScope.launch {
            val (displayName, rawText) = withContext(Dispatchers.IO) {
                readBoundedImportLyricsText(context, uri)
            }
            val imported = if (!rawText.isNullOrBlank()) {
                repo.importLocalLyrics(targetSong, rawText, displayName)
            } else {
                null
            }
            if ((imported != null) && !imported.isEmpty) {
                enhancementCoordinator.setDisplayMode(null, targetSong.id)
                if (latestSong.id == targetSong.id) {
                    baseLyrics = imported
                    lastKnownBaseLyrics = imported
                    enhancedLyrics = imported
                    lastKnownEnhancedLyrics = imported
                    isLoading = false
                }
                latestOnCacheUpdated?.invoke()
                Toast.makeText(
                    context,
                    resources.getString(R.string.toast_lyrics_import_success),
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                Toast.makeText(
                    context,
                    resources.getString(R.string.toast_lyrics_import_invalid),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val triggerImportLyrics: () -> Unit = {
        runCatching { importLyricsLauncher.launch(arrayOf("*/*")) }
    }

    val panelState = when {
        isLoading -> LyricsPanelState.LOADING
        lyrics?.isInstrumental == true -> LyricsPanelState.INSTRUMENTAL
        (lyrics == null) || lyrics.isEmpty -> LyricsPanelState.EMPTY
        lyrics.isSynced -> LyricsPanelState.SYNCED
        else -> LyricsPanelState.STATIC
    }

    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val isPanelVisible = LocalScreenVisible.current
    val liveContentKey = remember(panelState, song.id) { panelState to song.id }
    val frozenContentKeyRef = remember { arrayOf<Pair<LyricsPanelState, Long>?>(null) }
    val contentKey = if (isActive || (frozenContentKeyRef[0] == null)) {
        frozenContentKeyRef[0] = liveContentKey
        liveContentKey
    } else {
        frozenContentKeyRef[0] ?: liveContentKey
    }
    val frozenLyricsBySongId = remember { mutableMapOf<Long, LyricDocument?>() }
    SideEffect {
        frozenLyricsBySongId[song.id] = lyrics
        if (frozenLyricsBySongId.size > 4) {
            val oldestKey = frozenLyricsBySongId.keys.firstOrNull { it != song.id }
            if (oldestKey != null) frozenLyricsBySongId.remove(oldestKey)
        }
    }
    AnimatedContent(
        targetState = contentKey,
        transitionSpec = {
            ContentTransform(
                targetContentEnter = M3Motion.simpleFadeIn(200, animationsEnabled),
                initialContentExit = M3Motion.simpleFadeOut(140, animationsEnabled),
                sizeTransform = null,
            )
        },
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
        label = "LyricsContentState",
    ) { (state, snapshotSongId) ->
        val snapshotLyrics = if (snapshotSongId == song.id) lyrics else frozenLyricsBySongId[snapshotSongId]
        val isSnapshotCurrent = isActive && (snapshotSongId == song.id)
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            when (state) {
                LyricsPanelState.LOADING -> ExpressiveLoadingIndicator(
                    modifier = Modifier.size(36.dp),
                    color = accentColor,
                    isAnimating = isActive && isPanelVisible,
                )
                LyricsPanelState.INSTRUMENTAL -> InstrumentalLyricsState(
                    isCompact = isCompact,
                    primaryContentColor = primaryContentColor,
                    secondaryContentColor = secondaryContentColor,
                    chipContainerColor = chipContainerColor,
                    chipContentColor = chipContentColor,
                    onReloadLyrics = triggerManualReload,
                    onImportLyrics = triggerImportLyrics,
                )
                LyricsPanelState.EMPTY -> EmptyLyricsState(
                    isCompact = isCompact,
                    primaryContentColor = primaryContentColor,
                    chipContainerColor = chipContainerColor,
                    chipContentColor = chipContentColor,
                    onReloadLyrics = triggerManualReload,
                    onImportLyrics = triggerImportLyrics,
                )
                LyricsPanelState.SYNCED,
                LyricsPanelState.STATIC,
                -> NowPlayingLyricsStateContent(
                    panelState = state,
                    snapshotLyrics = snapshotLyrics,
                    snapshotSongId = snapshotSongId,
                    currentPositionMsFlow = currentPositionMsFlow,
                    isActive = isSnapshotCurrent,
                    isPanelOpen = isPanelOpen,
                    isPlaying = isPlaying,
                    isCompact = isCompact,
                    isTabletExpanded = isTabletExpanded,
                    syncButtonBottomPadding = syncButtonBottomPadding,
                    syncButtonOffsetYPxProvider = syncButtonOffsetYPxProvider,
                    fontSizeMode = fontSizeMode,
                    alignmentMode = alignmentMode,
                    autoScrollEnabled = autoScrollEnabled,
                    activeSyncDelayMs = activeSyncDelayMs,
                    songSyncDelayMs = songSyncDelayMs,
                    onSongSyncDelayChange = onSongSyncDelayChange,
                    primaryContentColor = primaryContentColor,
                    chipContainerColor = chipContainerColor,
                    chipContentColor = chipContentColor,
                    edgeFadeTopColor = edgeFadeTopColor,
                    edgeFadeBottomColor = edgeFadeBottomColor,
                    displayMode = displayMode,
                    canTransliterate = canTransliterate,
                    canTranslate = canTranslate,
                    isEnhancing = isEnhancing,
                    enhancementConfig = enhancementConfig,
                    enhancementCoordinator = enhancementCoordinator,
                    onUpgradeWithByok = { byokUpgradeNonce++ },
                    onSeekToMs = onSeekToMs,
                    onOpenSyncDelayDialog = { showDelayDialog = true },
                    onReloadLyrics = triggerManualReload,
                    onImportLyrics = triggerImportLyrics,
                )
            }
        }
    }

    if (showDelayDialog && (onSongSyncDelayChange != null)) {
        LyricsDelayAdjustDialog(
            delayMs = songSyncDelayMs,
            onDelayChange = onSongSyncDelayChange,
        ) { showDelayDialog = false }
    }
}

// ═══ Quick Toggle & AI Upgrade Toolbar ═══
@Composable
internal fun LyricsEnhancementToolbar(
    displayMode: LyricsDisplayMode,
    canTransliterate: Boolean,
    canTranslate: Boolean,
    isEnhancing: Boolean,
    canUpgradeWithByok: Boolean,
    primaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    onCycleDisplayMode: () -> Unit,
    onUpgradeWithByok: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!canTransliterate && !canTranslate && !isEnhancing) return

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val labelRes = when (displayMode) {
            LyricsDisplayMode.ORIGINAL_ONLY -> R.string.lyrics_mode_original
            LyricsDisplayMode.WITH_TRANSLITERATION -> R.string.lyrics_mode_translit
            LyricsDisplayMode.WITH_TRANSLATION -> R.string.lyrics_mode_translate
            LyricsDisplayMode.FULL -> when {
                canTransliterate && canTranslate -> R.string.lyrics_mode_full
                canTransliterate -> R.string.lyrics_mode_translit
                canTranslate -> R.string.lyrics_mode_translate
                else -> R.string.lyrics_mode_original
            }
        }

        Row(
            modifier = Modifier
                .weight(1f, fill = false)
                .height(34.dp)
                .clip(ENHANCE_CHIP_SHAPE)
                .background(chipContainerColor.copy(alpha = 0.86f))
                .border(1.dp, primaryContentColor.copy(alpha = 0.16f), ENHANCE_CHIP_SHAPE)
                .clickable(enabled = !isEnhancing && (canTransliterate || canTranslate), onClick = onCycleDisplayMode)
                .padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isEnhancing) {
                ExpressiveLoadingIndicator(
                    modifier = Modifier.size(16.dp),
                    color = chipContentColor,
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Translate,
                    contentDescription = null,
                    tint = chipContentColor,
                    modifier = Modifier.size(15.dp),
                )
            }
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = chipContentColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (canUpgradeWithByok) {
            FloatingLyricsIconButton(
                icon = Icons.Outlined.AutoAwesome,
                contentDescription = stringResource(R.string.lyrics_retranslate_ai),
                onClick = onUpgradeWithByok,
                primaryContentColor = primaryContentColor,
                chipContainerColor = chipContainerColor,
                chipContentColor = chipContentColor,
            )
        }
    }
}

internal fun shouldPrestartLyricsEnhancement(
    resolvedBase: LyricDocument?,
    resolvedEnhanced: LyricDocument?,
    detectedScript: ScriptAnalysisResult?,
    preferredMode: LyricsDisplayMode,
    enhancementConfig: LyricsEnhancementConfig,
): Boolean {
    if ((resolvedBase == null) || resolvedBase.isEmpty || resolvedBase.isInstrumental) return false
    if (resolvedEnhanced !== resolvedBase) return false
    val canTr = resolvedBase.hasAnyTransliteration ||
        (detectedScript?.let { it.supportsOfflineIcu || it.requiresOnlineTransliteration } == true)
    val canTl = resolvedBase.hasAnyTranslation || (detectedScript?.let { !it.skipEnhancement } == true)
    val effectiveMode = resolveEffectiveDisplayMode(
        preferred = preferredMode,
        canTransliterate = canTr,
        canTranslate = canTl,
        allowTranslationFallback = enhancementConfig.autoTranslate,
    )
    val wantsAnyForMode = (effectiveMode == LyricsDisplayMode.WITH_TRANSLITERATION) ||
        (effectiveMode == LyricsDisplayMode.WITH_TRANSLATION) ||
        (effectiveMode == LyricsDisplayMode.FULL)
    return enhancementConfig.isAnyEnhancementEnabled || wantsAnyForMode
}

internal fun resolveEffectiveDisplayMode(
    preferred: LyricsDisplayMode,
    canTransliterate: Boolean,
    canTranslate: Boolean,
    allowTranslationFallback: Boolean,
): LyricsDisplayMode = when (preferred) {
    LyricsDisplayMode.ORIGINAL_ONLY -> LyricsDisplayMode.ORIGINAL_ONLY
    LyricsDisplayMode.WITH_TRANSLITERATION -> when {
        canTransliterate -> LyricsDisplayMode.WITH_TRANSLITERATION
        allowTranslationFallback && canTranslate -> LyricsDisplayMode.WITH_TRANSLATION
        else -> LyricsDisplayMode.ORIGINAL_ONLY
    }
    LyricsDisplayMode.WITH_TRANSLATION -> when {
        canTranslate -> LyricsDisplayMode.WITH_TRANSLATION
        canTransliterate -> LyricsDisplayMode.WITH_TRANSLITERATION
        else -> LyricsDisplayMode.ORIGINAL_ONLY
    }
    LyricsDisplayMode.FULL -> when {
        canTransliterate && canTranslate -> LyricsDisplayMode.FULL
        canTransliterate -> LyricsDisplayMode.WITH_TRANSLITERATION
        canTranslate -> LyricsDisplayMode.WITH_TRANSLATION
        else -> LyricsDisplayMode.ORIGINAL_ONLY
    }
}

internal fun nextAvailableDisplayMode(
    current: LyricsDisplayMode,
    canTransliterate: Boolean,
    canTranslate: Boolean,
): LyricsDisplayMode {
    val available = buildList {
        add(LyricsDisplayMode.ORIGINAL_ONLY)
        if (canTransliterate) add(LyricsDisplayMode.WITH_TRANSLITERATION)
        if (canTranslate) add(LyricsDisplayMode.WITH_TRANSLATION)
        if (canTransliterate && canTranslate) add(LyricsDisplayMode.FULL)
    }
    if (available.size <= 1) return LyricsDisplayMode.ORIGINAL_ONLY
    val idx = available.indexOf(current)
    return available[(idx + 1) % available.size]
}

// ═══ Synced & Static State Renderers ═══
@Composable
internal fun NowPlayingLyricsStateContent(
    panelState: LyricsPanelState,
    snapshotLyrics: LyricDocument?,
    snapshotSongId: Long,
    currentPositionMsFlow: StateFlow<Long>,
    isActive: Boolean,
    isPanelOpen: Boolean = isActive,
    isPlaying: Boolean,
    isCompact: Boolean,
    isTabletExpanded: Boolean,
    syncButtonBottomPadding: Dp,
    syncButtonOffsetYPxProvider: (() -> Float)?,
    fontSizeMode: String,
    alignmentMode: String,
    autoScrollEnabled: Boolean,
    activeSyncDelayMs: Int,
    songSyncDelayMs: Int,
    onSongSyncDelayChange: ((Int) -> Unit)?,
    primaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    edgeFadeTopColor: Color?,
    edgeFadeBottomColor: Color?,
    displayMode: LyricsDisplayMode,
    canTransliterate: Boolean,
    canTranslate: Boolean,
    isEnhancing: Boolean,
    enhancementConfig: LyricsEnhancementConfig,
    enhancementCoordinator: LyricsEnhancementCoordinator,
    onUpgradeWithByok: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    onOpenSyncDelayDialog: () -> Unit,
    onReloadLyrics: () -> Unit,
    onImportLyrics: () -> Unit,
) {
    val resolved = snapshotLyrics ?: return
    val rowCanTr = resolved.hasAnyTransliteration || canTransliterate
    val rowCanTl = resolved.hasAnyTranslation || canTranslate
    val rowDisplayMode = resolveEffectiveDisplayMode(
        preferred = displayMode,
        canTransliterate = rowCanTr,
        canTranslate = rowCanTl,
        allowTranslationFallback = enhancementConfig.autoTranslate,
    )
    val canUpgradeWithByok = enhancementConfig.hasByokApiKey &&
        !isEnhancing &&
        (rowDisplayMode != LyricsDisplayMode.ORIGINAL_ONLY) &&
        (resolved.enhancementSource != EnhancementSource.EMBEDDED)
    val cycleMode = {
        enhancementCoordinator.setDisplayMode(
            mode = nextAvailableDisplayMode(rowDisplayMode, rowCanTr, rowCanTl),
            songId = snapshotSongId,
        )
    }

    when (panelState) {
        LyricsPanelState.SYNCED -> SyncedLyricsList(
            songId = snapshotSongId,
            lyrics = resolved,
            currentPositionMsFlow = currentPositionMsFlow,
            isActive = isActive,
            isPanelOpen = isPanelOpen,
            isPlaying = isPlaying,
            isCompact = isCompact,
            isTabletExpanded = isTabletExpanded,
            syncButtonBottomPadding = syncButtonBottomPadding,
            syncButtonOffsetYPxProvider = syncButtonOffsetYPxProvider,
            fontSizeMode = fontSizeMode,
            alignmentMode = alignmentMode,
            autoScrollEnabled = autoScrollEnabled,
            syncDelayMs = activeSyncDelayMs + songSyncDelayMs,
            canAdjustSyncDelay = onSongSyncDelayChange != null,
            primaryContentColor = primaryContentColor,
            chipContainerColor = chipContainerColor,
            chipContentColor = chipContentColor,
            edgeFadeTopColor = edgeFadeTopColor,
            edgeFadeBottomColor = edgeFadeBottomColor,
            displayMode = rowDisplayMode,
            canTransliterate = rowCanTr,
            canTranslate = rowCanTl,
            isEnhancing = isEnhancing,
            canUpgradeWithByok = canUpgradeWithByok,
            onCycleDisplayMode = cycleMode,
            onUpgradeWithByok = onUpgradeWithByok,
            onSeekToMs = onSeekToMs,
            onOpenSyncDelayDialog = onOpenSyncDelayDialog,
            onReloadLyrics = onReloadLyrics,
            onImportLyrics = onImportLyrics,
        )
        LyricsPanelState.STATIC -> StaticLyricsList(
            songId = snapshotSongId,
            lyrics = resolved,
            isCompact = isCompact,
            isTabletExpanded = isTabletExpanded,
            fontSizeMode = fontSizeMode,
            alignmentMode = alignmentMode,
            primaryContentColor = primaryContentColor,
            chipContainerColor = chipContainerColor,
            chipContentColor = chipContentColor,
            edgeFadeTopColor = edgeFadeTopColor,
            edgeFadeBottomColor = edgeFadeBottomColor,
            syncButtonBottomPadding = syncButtonBottomPadding,
            syncButtonOffsetYPxProvider = syncButtonOffsetYPxProvider,
            displayMode = rowDisplayMode,
            canTransliterate = rowCanTr,
            canTranslate = rowCanTl,
            isEnhancing = isEnhancing,
            canUpgradeWithByok = canUpgradeWithByok,
            onCycleDisplayMode = cycleMode,
            onUpgradeWithByok = onUpgradeWithByok,
            onReloadLyrics = onReloadLyrics,
            onImportLyrics = onImportLyrics,
        )
        else -> Unit
    }
}
