/**
 * NowPlayingLyricsPanel — Main lyrics container and 5-state display router for Now Playing sheets.
 *
 * @remarks
 * Routes lyrics rendering across 5 distinct panel states (Loading, Instrumental, Empty/Search, Synced LRC, Static)
 * with animated transitions and handles online lyrics fetching and per-song sync delay adjustments.
 *
 * @see LyricsRepository
 * @see com.quandot.musicplayer.core.model.LyricDocument
 * @see SyncedLyricsList
 * @see StaticLyricsList
 */
package com.quandot.musicplayer.core.designsystem.components.lyrics

// External SDK / Jetpack / third-party libraries
import android.widget.Toast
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.database.lyrics.LyricsEnhancementCoordinator
import com.quandot.musicplayer.core.database.lyrics.LyricsFetchOptions
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.database.lyrics.LyricsScriptDetector
import com.quandot.musicplayer.core.database.lyrics.ScriptAnalysisResult
import com.quandot.musicplayer.core.audio.PlaybackService
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.PermissionHelper

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.EnhancementSource
import com.quandot.musicplayer.core.model.LyricSource
import com.quandot.musicplayer.core.model.LyricsDisplayMode
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator

// ═══ Types & Contracts ═══

@Immutable
data class LyricsDelayConfig(
    val normalMs: Int = 0,
    val bluetoothMs: Int = 0,
    val bitPerfectMs: Int = 0,
    val audioOutputStateFlow: StateFlow<AudioOutputUiState>? = null,
)

// ═══ Main Lyrics Panel Container ═══

/**
 * Top-level lyrics panel fetching online/local lyrics and routing display between Synced and Static views.
 */
@Composable
fun NowPlayingLyricsPanel(
    song: Song,
    currentPositionMsFlow: StateFlow<Long>,
    isActive: Boolean,
    isCompact: Boolean,
    onSeekToMs: (Long) -> Unit,
    modifier: Modifier = Modifier,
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
        val isBtActive by PlaybackService.isBluetoothOutputActive.collectWhenActive(isActive)
        val isBitPerfectActive = outputState?.isDirectStreaming == true
        when {
            isBitPerfectActive -> delayConfig.bitPerfectMs
            isBtActive -> delayConfig.bluetoothMs
            else -> delayConfig.normalMs
        }
    } else {
        syncDelayMs
    }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val permissionScope = rememberCoroutineScope()
    val repo = remember(context) { LyricsRepository.getInstance(context) }
    val enhancementCoordinator = remember(context) { LyricsEnhancementCoordinator.getInstance(context) }
    var hasAllFilesAccess by remember { mutableStateOf(value = true) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var reloadCandidateIndex by remember(song.id, lyricsCacheVersion) { mutableIntStateOf(0) }
    var forceRefreshNext by remember { mutableStateOf(value = false) }
    var showDelayDialog by remember { mutableStateOf(value = false) }
    var byokUpgradeNonce by remember(song.id, lyricsCacheVersion) { mutableIntStateOf(0) }
    var isEnhancing by remember(song.id, reloadNonce, lyricsCacheVersion) { mutableStateOf(false) }
    val defaultDisplayMode = remember(enhancementConfig.autoTransliterate, enhancementConfig.autoTranslate) {
        when {
            enhancementConfig.autoTransliterate && enhancementConfig.autoTranslate -> LyricsDisplayMode.FULL
            enhancementConfig.autoTransliterate -> LyricsDisplayMode.WITH_TRANSLITERATION
            enhancementConfig.autoTranslate -> LyricsDisplayMode.WITH_TRANSLATION
            else -> LyricsDisplayMode.ORIGINAL_ONLY
        }
    }
    LaunchedEffect(song.id) {
        enhancementCoordinator.onActiveSongChanged(song.id)
    }
    val persistedSelection by enhancementCoordinator.selectedDisplayMode.collectAsState()
    val displayMode = persistedSelection
        ?.takeIf { it.songId == song.id }
        ?.mode
        ?: defaultDisplayMode
    LaunchedEffect(song.id) { showDelayDialog = false }

    LaunchedEffect(context) {
        hasAllFilesAccess = withContext(AppDispatchers.backgroundWorker) {
            PermissionHelper.isAllFilesAccessGranted(context)
        }
    }

    // Re-check All Files Access off the Main Thread when returning from Android Settings
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionScope.launch(AppDispatchers.backgroundWorker) {
                    val nowGranted = PermissionHelper.isAllFilesAccessGranted(context)
                    withContext(Dispatchers.Main) {
                        if (nowGranted != hasAllFilesAccess) {
                            hasAllFilesAccess = nowGranted
                            if (nowGranted) {
                                repo.clearMemoryCache()
                                reloadNonce++
                            }
                        }
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val initialCached = remember(song.id, reloadNonce, lyricsCacheVersion) {
        if (forceRefreshNext) null else repo.peekMemoryCache(song.id)
    }
    val initialEnhanced = remember(song.id, reloadNonce, lyricsCacheVersion, enhancementConfig) {
        if (forceRefreshNext) {
            null
        } else {
            enhancementCoordinator.peekMemoryCache(song.id, enhancementConfig) ?: initialCached
        }
    }
    var baseLyrics by remember(song.id, reloadNonce, lyricsCacheVersion) {
        mutableStateOf(initialCached)
    }
    var enhancedLyrics by remember(song.id, reloadNonce, lyricsCacheVersion) {
        mutableStateOf(initialEnhanced)
    }
    var isLoading by remember(song.id, reloadNonce, lyricsCacheVersion) {
        mutableStateOf(initialCached == null)
    }

    LaunchedEffect(isActive, song.id, song.path, reloadNonce, lyricsCacheVersion, fetchOptions) {
        if (!isActive) return@LaunchedEffect
        val shouldForce = forceRefreshNext
        val candidateIdx = if (shouldForce) reloadCandidateIndex else 0
        if ((baseLyrics == null) || shouldForce) {
            isLoading = true
            forceRefreshNext = false
            val loaded = repo.loadLyrics(
                song = song,
                options = fetchOptions,
                forceRefresh = shouldForce,
                candidateIndex = candidateIdx,
            )
            baseLyrics = loaded
            enhancedLyrics = if (!shouldForce) {
                enhancementCoordinator.peekMemoryCache(song.id, enhancementConfig) ?: loaded
            } else {
                loaded
            }
            isLoading = false
            if (loaded?.source == LyricSource.LRCLIB_REMOTE) {
                onLyricsCacheUpdated?.invoke()
            }
        }
    }

    var scriptAnalysis by remember(
        song.id,
        baseLyrics,
        enhancementConfig.targetLanguage,
        enhancementConfig.keepPinyinDiacritics,
    ) {
        mutableStateOf<ScriptAnalysisResult?>(null)
    }
    LaunchedEffect(
        song.id,
        baseLyrics,
        enhancementConfig.targetLanguage,
        enhancementConfig.keepPinyinDiacritics,
    ) {
        val doc = baseLyrics
        if (doc == null || doc.isEmpty || doc.isInstrumental) {
            scriptAnalysis = null
            return@LaunchedEffect
        }
        val targetLang = LyricsEnhancementCoordinator.resolveTargetLanguage(enhancementConfig.targetLanguage, context)
        val uiLang = LyricsEnhancementCoordinator.resolveAppUiLanguage(context)
        scriptAnalysis = LyricsScriptDetector.detect(
            lines = doc.lines,
            targetLang = targetLang,
            keepPinyinDiacritics = enhancementConfig.keepPinyinDiacritics,
            uiLang = uiLang,
        )
    }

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
    val needsTrForMode = effectiveDisplayMode == LyricsDisplayMode.WITH_TRANSLITERATION ||
        effectiveDisplayMode == LyricsDisplayMode.FULL
    val needsTlForMode = effectiveDisplayMode == LyricsDisplayMode.WITH_TRANSLATION ||
        effectiveDisplayMode == LyricsDisplayMode.FULL
    val effectiveEnhancementConfig = remember(enhancementConfig, needsTrForMode, needsTlForMode) {
        enhancementConfig.copy(
            autoTransliterate = enhancementConfig.autoTransliterate || needsTrForMode,
            autoTranslate = enhancementConfig.autoTranslate || needsTlForMode,
        )
    }

    // Tied to song.id lifecycle; in-flight requests are coalesced inside coordinator across rotations
    LaunchedEffect(isActive, song.id, baseLyrics, effectiveEnhancementConfig, byokUpgradeNonce) {
        val sourceDoc = baseLyrics
        if (!isActive || sourceDoc == null || sourceDoc.isEmpty || sourceDoc.isInstrumental) {
            isEnhancing = false
            return@LaunchedEffect
        }
        val forceByok = byokUpgradeNonce > 0
        if (!effectiveEnhancementConfig.isAnyEnhancementEnabled && !forceByok) {
            isEnhancing = false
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
                    if (!forceByok) {
                        enhancedLyrics = intermediate
                    }
                },
                onOnlineError = {
                    failed = true
                },
            )
            if (failed) {
                Toast.makeText(
                    context,
                    context.getString(R.string.toast_lyrics_translate_failed),
                    Toast.LENGTH_SHORT,
                ).show()
                if (forceByok) {
                    // Keep existing Free/ICU translation and toolbar intact when AI upgrade fails
                    enhancedLyrics = previousEnhanced ?: result
                    byokUpgradeNonce = 0
                } else {
                    enhancedLyrics = result
                    // Revert manual per-track override if requested enhancement could not be produced
                    if (persistedSelection?.songId == song.id) {
                        val fallbackMode = when {
                            effectiveDisplayMode == LyricsDisplayMode.FULL && result.hasAnyTransliteration ->
                                LyricsDisplayMode.WITH_TRANSLITERATION
                            effectiveDisplayMode == LyricsDisplayMode.FULL && result.hasAnyTranslation ->
                                LyricsDisplayMode.WITH_TRANSLATION
                            effectiveDisplayMode == LyricsDisplayMode.WITH_TRANSLATION && !result.hasAnyTranslation ->
                                LyricsDisplayMode.ORIGINAL_ONLY
                            effectiveDisplayMode == LyricsDisplayMode.WITH_TRANSLITERATION && !result.hasAnyTransliteration ->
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
            }
        } finally {
            isEnhancing = false
        }
    }

    val lyrics = enhancedLyrics ?: baseLyrics

    val triggerManualReload: () -> Unit = {
        val hasExisting = (lyrics != null) && !lyrics.isEmpty
        if (hasExisting) {
            reloadCandidateIndex++
        } else {
            reloadCandidateIndex = 0
        }
        forceRefreshNext = true
        reloadNonce++
    }

    val panelState = when {
        isLoading -> LyricsPanelState.LOADING
        lyrics?.isInstrumental == true -> LyricsPanelState.INSTRUMENTAL
        (lyrics == null) || lyrics!!.isEmpty -> LyricsPanelState.EMPTY
        lyrics!!.isSynced -> LyricsPanelState.SYNCED
        else -> LyricsPanelState.STATIC
    }

    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    val isPanelVisible = com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible.current
    val contentSnapshot = remember(panelState, song.id, lyrics) {
        Triple(panelState, song.id, lyrics)
    }
    AnimatedContent(
        targetState = contentSnapshot,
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
    ) { (state, snapshotSongId, snapshotLyrics) ->
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            when (state) {
                LyricsPanelState.LOADING -> {
                    ExpressiveLoadingIndicator(
                        modifier = Modifier.size(36.dp),
                        color = accentColor,
                        isAnimating = isActive && isPanelVisible,
                    )
                }
                LyricsPanelState.INSTRUMENTAL -> {
                    InstrumentalLyricsState(
                        isCompact = isCompact,
                        primaryContentColor = primaryContentColor,
                        secondaryContentColor = secondaryContentColor,
                        chipContainerColor = chipContainerColor,
                        chipContentColor = chipContentColor,
                        onReloadLyrics = triggerManualReload,
                    )
                }
                LyricsPanelState.EMPTY -> {
                    EmptyLyricsState(
                        hasAllFilesAccess = hasAllFilesAccess,
                        isCompact = isCompact,
                        primaryContentColor = primaryContentColor,
                        chipContainerColor = chipContainerColor,
                        chipContentColor = chipContentColor,
                        onRequestFileAccess = {
                            runCatching {
                                context.startActivity(
                                    PermissionHelper.buildAllFilesAccessIntent(context)
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                        onReloadLyrics = triggerManualReload,
                    )
                }
                LyricsPanelState.SYNCED -> {
                    snapshotLyrics?.let { resolved ->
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
                            rowDisplayMode != LyricsDisplayMode.ORIGINAL_ONLY &&
                            (resolved.enhancementSource == EnhancementSource.FREE_API ||
                                resolved.enhancementSource == EnhancementSource.ICU_OFFLINE)
                        SyncedLyricsList(
                            songId = snapshotSongId,
                            lyrics = resolved,
                            currentPositionMsFlow = currentPositionMsFlow,
                            isActive = isActive,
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
                            onCycleDisplayMode = {
                                enhancementCoordinator.setDisplayMode(
                                    mode = nextAvailableDisplayMode(rowDisplayMode, rowCanTr, rowCanTl),
                                    songId = snapshotSongId,
                                )
                            },
                            onUpgradeWithByok = { byokUpgradeNonce++ },
                            onSeekToMs = onSeekToMs,
                            onOpenSyncDelayDialog = { showDelayDialog = true },
                            onReloadLyrics = triggerManualReload,
                        )
                    }
                }
                LyricsPanelState.STATIC -> {
                    snapshotLyrics?.let { resolved ->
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
                            rowDisplayMode != LyricsDisplayMode.ORIGINAL_ONLY &&
                            (resolved.enhancementSource == EnhancementSource.FREE_API ||
                                resolved.enhancementSource == EnhancementSource.ICU_OFFLINE)
                        StaticLyricsList(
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
                            onCycleDisplayMode = {
                                enhancementCoordinator.setDisplayMode(
                                    mode = nextAvailableDisplayMode(rowDisplayMode, rowCanTr, rowCanTl),
                                    songId = snapshotSongId,
                                )
                            },
                            onUpgradeWithByok = { byokUpgradeNonce++ },
                            onReloadLyrics = triggerManualReload,
                        )
                    }
                }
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

private val ENHANCE_CHIP_SHAPE = RoundedCornerShape(50)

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
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 1.8.dp,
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
