/**
 * NowPlayingLyricsPanel — Main lyrics container and 5-state display router for Now Playing sheets.
 *
 * @remarks
 * Routes lyrics rendering across 5 distinct panel states (Loading, Instrumental, Empty/Search, Synced LRC, Static)
 * with animated transitions and handles online lyrics fetching and per-song sync delay adjustments.
 *
 * @see LyricsRepository
 * @see LyricDocument
 * @see SyncedLyricsList
 * @see StaticLyricsList
 */
package com.quandot.musicplayer.ui.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import com.quandot.musicplayer.audio.UsbDacStatus
import com.quandot.musicplayer.data.lyrics.LyricsFetchOptions
import com.quandot.musicplayer.data.lyrics.LyricsRepository
import com.quandot.musicplayer.service.PlaybackService
import com.quandot.musicplayer.ui.AudioOutputUiState
import com.quandot.musicplayer.ui.theme.LocalMotionConfig
import com.quandot.musicplayer.ui.theme.M3Motion
import com.quandot.musicplayer.ui.theme.collectWhenActive
import com.quandot.musicplayer.util.AppDispatchers
import com.quandot.musicplayer.util.PermissionHelper

// Domain models & theme tokens
import com.quandot.musicplayer.model.LyricSource
import com.quandot.musicplayer.model.Song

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
        val isBitPerfectActive = outputState != null &&
            outputState.directEnabled &&
            (outputState.dacStatus == UsbDacStatus.READY ||
                outputState.dacStatus == UsbDacStatus.PAUSED ||
                outputState.dacStatus == UsbDacStatus.STREAMING)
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
    var hasAllFilesAccess by remember { mutableStateOf(true) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var reloadCandidateIndex by remember(song.id, lyricsCacheVersion) { mutableIntStateOf(0) }
    var forceRefreshNext by remember { mutableStateOf(false) }
    var showDelayDialog by remember { mutableStateOf(false) }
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
    var lyrics by remember(song.id, reloadNonce, lyricsCacheVersion) {
        mutableStateOf(initialCached)
    }
    var isLoading by remember(song.id, reloadNonce, lyricsCacheVersion) {
        mutableStateOf(initialCached == null)
    }

    LaunchedEffect(song.id, song.path, reloadNonce, lyricsCacheVersion, fetchOptions) {
        val shouldForce = forceRefreshNext
        val candidateIdx = if (shouldForce) reloadCandidateIndex else 0
        if (lyrics == null || shouldForce) {
            isLoading = true
            forceRefreshNext = false
            val loaded = repo.loadLyrics(
                song = song,
                options = fetchOptions,
                forceRefresh = shouldForce,
                candidateIndex = candidateIdx,
            )
            lyrics = loaded
            isLoading = false
            if (loaded?.source == LyricSource.LRCLIB_REMOTE) {
                onLyricsCacheUpdated?.invoke()
            }
        }
    }

    val triggerManualReload: () -> Unit = {
        val hasExisting = lyrics != null && !lyrics!!.isEmpty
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
        lyrics == null || lyrics!!.isEmpty -> LyricsPanelState.EMPTY
        lyrics!!.isSynced -> LyricsPanelState.SYNCED
        else -> LyricsPanelState.STATIC
    }

    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
    AnimatedContent(
        targetState = panelState,
        transitionSpec = {
            ContentTransform(
                targetContentEnter = M3Motion.simpleFadeIn(200, animationsEnabled),
                initialContentExit = M3Motion.simpleFadeOut(140, animationsEnabled),
                sizeTransform = M3Motion.unclippedSizeTransform(animationsEnabled),
            )
        },
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
        label = "LyricsContentState",
    ) { state ->
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            when (state) {
                LyricsPanelState.LOADING -> {
                    ExpressiveLoadingIndicator(
                        modifier = Modifier.size(36.dp),
                        color = accentColor,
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
                    val resolved = lyrics
                    if (resolved != null) {
                        SyncedLyricsList(
                            songId = song.id,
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
                            isSyncDelayCustomized = songSyncDelayMs != 0,
                            primaryContentColor = primaryContentColor,
                            chipContainerColor = chipContainerColor,
                            chipContentColor = chipContentColor,
                            edgeFadeTopColor = edgeFadeTopColor,
                            edgeFadeBottomColor = edgeFadeBottomColor,
                            onSeekToMs = onSeekToMs,
                            onOpenSyncDelayDialog = { showDelayDialog = true },
                            onReloadLyrics = triggerManualReload,
                        )
                    }
                }
                LyricsPanelState.STATIC -> {
                    val resolved = lyrics
                    if (resolved != null) {
                        StaticLyricsList(
                            songId = song.id,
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
                            onReloadLyrics = triggerManualReload,
                        )
                    }
                }
            }
        }
    }

    if (showDelayDialog && onSongSyncDelayChange != null) {
        LyricsDelayAdjustDialog(
            delayMs = songSyncDelayMs,
            onDelayChange = onSongSyncDelayChange,
            onDismiss = { showDelayDialog = false },
        )
    }
}
