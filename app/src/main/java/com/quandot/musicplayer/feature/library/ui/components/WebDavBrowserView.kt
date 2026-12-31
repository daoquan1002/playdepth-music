/** WebDavBrowserView — Reusable Material 3 WebDAV directory & Hi-Res audio browser. */
package com.quandot.musicplayer.feature.library.ui.components

import android.widget.Toast
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.LibraryAddCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.isUnknownArtistName
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.common.runSuspendCatching
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.LazyListArtPrefetchEffect
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.core.designsystem.components.SongActionBottomSheet
import com.quandot.musicplayer.core.designsystem.components.SongInfoDialog
import com.quandot.musicplayer.core.designsystem.components.WebDavAudioListItem
import com.quandot.musicplayer.core.designsystem.components.WebDavSortMode
import com.quandot.musicplayer.core.designsystem.components.buildWebDavBreadcrumbs
import com.quandot.musicplayer.core.designsystem.components.enumStateSaver
import com.quandot.musicplayer.core.designsystem.components.formatFileSizeCompact
import com.quandot.musicplayer.core.designsystem.components.horizontalFadingEdge
import com.quandot.musicplayer.core.designsystem.components.localizedLabel
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.components.rememberIsFastScrolling
import com.quandot.musicplayer.core.designsystem.components.sortWebDavEntries
import com.quandot.musicplayer.core.designsystem.theme.AdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.LocalIsUiForeground
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.predictiveBackInline
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberPredictiveBackState
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavBrowseState
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.WebDavErrorKind
import com.quandot.musicplayer.core.model.computeStableWebDavSongId
import com.quandot.musicplayer.core.network.webdav.WebDavHttpException
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils
import com.quandot.musicplayer.feature.library.domain.matchesFileBrowserTrackFields

// ═══ Constants ═══
internal const val WEBDAV_ASYNC_SORT_THRESHOLD = 150

internal val WEBDAV_RETRY_BTN_SHAPE = RoundedCornerShape(12.dp)

// ═══ Composable ═══
@Composable
fun WebDavBrowserView(
    account: WebDavAccount,
    viewModel: MusicViewModel,
    modifier: Modifier = Modifier,
    searchQuery: String = "",
    isActiveOnTop: Boolean = true,
    onNavigateToAlbum: (Long) -> Unit = {},
    onNavigateToArtist: (String) -> Unit = {},
    onExitToRoot: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val scope = rememberCoroutineScope()
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    val rootBoundary = remember(account.basePath) {
        WebDavUrlUtils.normalizeRemotePath(account.basePath)
    }
    var currentPath by rememberSaveable(account.id) { mutableStateOf(rootBoundary) }
    var browseState by remember(account.id) { mutableStateOf<WebDavBrowseState>(WebDavBrowseState.Loading) }
    var retryJob by remember(account.id) { mutableStateOf<Job?>(null) }
    var sortMode by rememberSaveable(account.id, stateSaver = enumStateSaver(WebDavSortMode.DEFAULT)) {
        mutableStateOf(WebDavSortMode.DEFAULT)
    }
    var showSortMenu by remember { mutableStateOf(false) }
    var actionTarget by remember { mutableStateOf<Pair<WebDavEntry, Song>?>(null) }
    var infoDialogSong by remember { mutableStateOf<Song?>(null) }

    val currentSongState = viewModel.currentSong.collectWhenActive(isActiveOnTop)
    val allSongsById by viewModel.songsByIdMap.collectWhenActive(isActiveOnTop)
    val isPlayingState = viewModel.isPlaying.collectWhenActive(isActiveOnTop)
    val lifecycleOwner = LocalLifecycleOwner.current
    val isSyncingCurrentAccount by produceState(
        initialValue = false,
        account.id,
        isActiveOnTop,
        viewModel,
        lifecycleOwner,
    ) {
        value = account.id in viewModel.webDavSyncingAccountIds.value
        if (!isActiveOnTop) return@produceState
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.webDavSyncingAccountIds
                .map { account.id in it }
                .distinctUntilChanged()
                .collect { value = it }
        }
    }

    suspend fun loadDirectory(targetPath: String, forceRefresh: Boolean) {
        browseState = WebDavBrowseState.Loading
        val result = viewModel.listWebDavDirectory(account.id, targetPath, forceRefresh)
        if (targetPath != currentPath) return
        browseState = result.fold(
            onSuccess = { (entries, fromCache) ->
                WebDavBrowseState.Content(entries = entries, fromCache = fromCache)
            },
            onFailure = { err ->
                val kind = (err as? WebDavHttpException)?.kind ?: WebDavErrorKind.NETWORK_ERROR
                WebDavBrowseState.Error(kind = kind, message = err.message ?: "Error")
            },
        )
    }

    LaunchedEffect(account.id, currentPath) {
        retryJob?.cancel()
        loadDirectory(currentPath, forceRefresh = false)
    }

    fun navigateUp() {
        val parent = WebDavUrlUtils.parentRemotePath(currentPath, rootBoundary)
        if (parent == null) onExitToRoot() else currentPath = parent
    }

    val backState = rememberPredictiveBackState()
    LaunchedEffect(currentPath) { backState.reset() }
    PredictiveBackEffect(
        enabled = isActiveOnTop,
        state = backState,
        onBack = { navigateUp() },
    )

    val breadcrumbs = remember(currentPath, rootBoundary) {
        buildWebDavBreadcrumbs(currentPath, rootBoundary)
    }
    val breadcrumbListState = rememberLazyListState()
    LaunchedEffect(currentPath, breadcrumbs.size) {
        val targetIndex = breadcrumbs.size
        if (targetIndex > 0) {
            runSuspendCatching { breadcrumbListState.animateScrollToItem(targetIndex) }
        }
    }

    val isCurrentFolderScanned = remember(account.scanFolders, currentPath) {
        val norm = WebDavUrlUtils.normalizeRemotePath(currentPath)
        account.scanFolders.any { WebDavUrlUtils.normalizeRemotePath(it) == norm }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .predictiveBackInline(backState),
    ) {
        val canCrumbScrollBack by remember(breadcrumbListState) {
            derivedStateOf { breadcrumbListState.canScrollBackward }
        }
        val canCrumbScrollFwd by remember(breadcrumbListState) {
            derivedStateOf { breadcrumbListState.canScrollForward }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(paneHorizontalInsets())
                .padding(horizontal = layout.horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleBackButton(
                onClick = { navigateUp() },
                size = 36.dp,
                iconSize = 18.dp,
                containerColor = colorScheme.surfaceContainerHigh,
            )

            Spacer(modifier = Modifier.width(8.dp))

            val wallpaperState = LocalAppWallpaperState.current.value
            val hasWallpaper = wallpaperState.enabled && wallpaperState.hasWallpaper
            val breadcrumbFadeOverlayColor = if (!hasWallpaper) colorScheme.surface else null
            LazyRow(
                state = breadcrumbListState,
                modifier = Modifier
                    .weight(1f)
                    .horizontalFadingEdge(
                        enabled = canCrumbScrollBack || canCrumbScrollFwd,
                        startEdgeWidth = 14.dp,
                        endEdgeWidth = 18.dp,
                        fadeOverlayColor = breadcrumbFadeOverlayColor,
                        fadeFactorsProvider = {
                            (if (canCrumbScrollBack) 1f else 0f) to (if (canCrumbScrollFwd) 1f else 0f)
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item(key = "webdav_crumb_root", contentType = "crumb_root") {
                    val isRoot = currentPath == rootBoundary
                    FolderBreadcrumbChip(
                        label = account.alias,
                        isActive = isRoot,
                        onClick = { currentPath = rootBoundary },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Cloud,
                                contentDescription = null,
                                tint = if (isRoot) colorScheme.onPrimaryContainer else colorScheme.primary,
                                modifier = Modifier.size(14.dp),
                            )
                        },
                    )
                }

                itemsIndexed(
                    items = breadcrumbs,
                    key = { _, item -> item.remotePath },
                    contentType = { _, _ -> "crumb_seg" },
                ) { idx, crumb ->
                    val isLast = idx == breadcrumbs.lastIndex
                    val onCrumbClick = remember(crumb.remotePath) { { currentPath = crumb.remotePath } }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(16.dp),
                        )
                        FolderBreadcrumbChip(
                            label = crumb.label,
                            isActive = isLast,
                            onClick = onCrumbClick,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(FOLDER_ACTION_BTN_SHAPE)
                    .background(if (isCurrentFolderScanned) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh)
                    .noRippleClickable(
                        role = Role.Button,
                        onClick = {
                            viewModel.toggleWebDavScanFolder(account.id, currentPath) { added ->
                                val msg = resources.getString(
                                    if (added) R.string.webdav_scan_folder_added else R.string.webdav_scan_folder_removed,
                                )
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (isSyncingCurrentAccount) {
                    ExpressiveLoadingIndicator(
                        modifier = Modifier.size(18.dp),
                        color = if (isCurrentFolderScanned) colorScheme.onPrimaryContainer else colorScheme.primary,
                    )
                } else {
                    Icon(
                        imageVector = if (isCurrentFolderScanned) Icons.Default.LibraryAddCheck else Icons.Outlined.LibraryAdd,
                        contentDescription = stringResource(R.string.webdav_scan_this_folder),
                        tint = if (isCurrentFolderScanned) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            Box {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(FOLDER_ACTION_BTN_SHAPE)
                        .background(colorScheme.surfaceContainerHigh)
                        .noRippleClickable(role = Role.Button, onClick = { showSortMenu = true }),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Sort,
                        contentDescription = stringResource(R.string.action_sort),
                        tint = if (sortMode != WebDavSortMode.DEFAULT) colorScheme.primary else colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }

                FastDropdownMenu(
                    expanded = showSortMenu,
                    onDismissRequest = { showSortMenu = false },
                    shape = FOLDER_SORT_MENU_SHAPE,
                ) {
                    Text(
                        text = stringResource(R.string.sort_files_header),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = typography.labelSmall,
                        color = colorScheme.primary,
                    )
                    WebDavSortMode.entries.forEach { option ->
                        FastDropdownMenuItem(
                            text = {
                                Text(
                                    text = option.localizedLabel(),
                                    fontWeight = if (sortMode == option) FontWeight.Bold else FontWeight.Normal,
                                    color = if (sortMode == option) colorScheme.primary else colorScheme.onSurface,
                                )
                            },
                            leadingIcon = {
                                if (sortMode == option) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        tint = colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else {
                                    Spacer(modifier = Modifier.size(18.dp))
                                }
                            },
                            onClick = {
                                sortMode = option
                                showSortMenu = false
                            },
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(if (layout.isLandscape) 10.dp else 12.dp))

        val maxRowWidth = if (layout.isTabletOrExpanded) layout.maxListContentWidth else null
        val pathScrollStates = remember(account.id) { mutableMapOf<String, LazyListState>() }
        val activeListState = remember(currentPath) {
            pathScrollStates.getOrPut(currentPath) { LazyListState() }
        }

        WebDavDirectoryContent(
            account = account,
            browseState = browseState,
            currentPath = currentPath,
            searchQuery = searchQuery,
            sortMode = sortMode,
            allSongsById = allSongsById,
            activeListState = activeListState,
            currentSongState = currentSongState,
            isPlayingState = isPlayingState,
            viewModel = viewModel,
            layout = layout,
            bottomPadding = bottomPadding,
            maxRowWidth = maxRowWidth,
            colorScheme = colorScheme,
            typography = typography,
            onRetry = {
                retryJob?.cancel()
                retryJob = scope.launch { loadDirectory(currentPath, forceRefresh = true) }
            },
            onSelectDirectory = { currentPath = it },
            onSetActionTarget = { actionTarget = it },
        )
    }

    actionTarget?.let { (entry, song) ->
        val folderLabel = remember(currentPath, account.alias) {
            currentPath.substringAfterLast('/').ifBlank { account.alias }
        }
        val currentEntries = (browseState as? WebDavBrowseState.Content)?.entries.orEmpty()
        val folderAudioEntries = remember(currentEntries) { currentEntries.filter { it.isAudio } }
        SongActionBottomSheet(
            song = song,
            viewModel = viewModel,
            onDismissRequest = { actionTarget = null },
            onNavigateToAlbum = { albumId ->
                actionTarget = null
                onNavigateToAlbum(albumId)
            },
            onNavigateToArtist = { artistName ->
                actionTarget = null
                onNavigateToArtist(artistName)
            },
            onPlayNow = { viewModel.playWebDavTrack(account, entry, folderAudioEntries, folderLabel) },
            onPlayNext = { viewModel.playWebDavEntryNext(account, entry) },
            onAddToQueue = { viewModel.addWebDavEntryToQueue(account, entry) },
            onShowSongInfo = { infoDialogSong = it },
        )
    }

    infoDialogSong?.let { targetSong ->
        SongInfoDialog(song = targetSong) {
            infoDialogSong = null
        }
    }
}

// ═══ Directory Content ═══
@Composable
internal fun ColumnScope.WebDavDirectoryContent(
    account: WebDavAccount,
    browseState: WebDavBrowseState,
    currentPath: String,
    searchQuery: String,
    sortMode: WebDavSortMode,
    allSongsById: Map<Long, Song>,
    activeListState: LazyListState,
    currentSongState: State<Song?>,
    isPlayingState: State<Boolean>,
    viewModel: MusicViewModel,
    layout: AdaptiveLayoutInfo,
    bottomPadding: Dp,
    maxRowWidth: Dp?,
    colorScheme: ColorScheme,
    typography: Typography,
    onRetry: () -> Unit,
    onSelectDirectory: (String) -> Unit,
    onSetActionTarget: (Pair<WebDavEntry, Song>?) -> Unit,
) {
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
    ) {
        when (val state = browseState) {
            WebDavBrowseState.Idle,
            WebDavBrowseState.Loading -> {
                WebDavSkeletonList(
                    horizontalPadding = layout.horizontalPadding,
                    bottomPadding = bottomPadding,
                    maxContentWidth = maxRowWidth,
                )
            }

            is WebDavBrowseState.Error -> {
                WebDavErrorEmptyState(
                    kind = state.kind,
                    detail = state.message,
                    bottomPadding = bottomPadding,
                    onRetry = onRetry,
                )
            }

            is WebDavBrowseState.Content -> {
                val trimmedQuery = remember(searchQuery) { searchQuery.trim() }
                val isSearching = trimmedQuery.isNotEmpty()
                val normalizedScanFolders = remember(account.scanFolders) {
                    account.scanFolders.mapTo(HashSet()) { WebDavUrlUtils.normalizeRemotePath(it) }
                }
                val syncSortedEntries = remember(state.entries, sortMode, allSongsById, account.id) {
                    if (state.entries.size < WEBDAV_ASYNC_SORT_THRESHOLD) {
                        sortAndWrapWebDavEntries(state.entries, sortMode, account.id, allSongsById)
                    } else {
                        null
                    }
                }
                val asyncSortedEntries by produceState<Pair<List<WebDavEntry>, List<WebDavAudioListItem>>?>(
                    initialValue = syncSortedEntries,
                    state.entries,
                    sortMode,
                    allSongsById,
                    account.id,
                ) {
                    value = syncSortedEntries ?: withContext(AppDispatchers.backgroundWorker) {
                        sortAndWrapWebDavEntries(state.entries, sortMode, account.id, allSongsById)
                    }
                }
                val (sortedDirectories, sortedAudioItems) = syncSortedEntries
                    ?: asyncSortedEntries
                    ?: (emptyList<WebDavEntry>() to emptyList())
                val directories = if (isSearching) emptyList() else sortedDirectories
                val audioItems by produceState(
                    initialValue = if (trimmedQuery.isEmpty()) sortedAudioItems else emptyList(),
                    sortedAudioItems,
                    trimmedQuery,
                    allSongsById,
                    account,
                ) {
                    value = if (trimmedQuery.isEmpty()) {
                        sortedAudioItems
                    } else {
                        withContext(AppDispatchers.backgroundWorker) {
                            sortedAudioItems.filter { item ->
                                val resolvedSong = allSongsById[item.songId]
                                    ?: viewModel.buildWebDavSongForBrowse(account, item.entry)
                                matchesFileBrowserTrackFields(
                                    title = resolvedSong.title,
                                    artist = resolvedSong.artist,
                                    album = resolvedSong.album,
                                    fileName = item.entry.name,
                                    query = trimmedQuery,
                                )
                            }
                        }
                    }
                }
                val audioFiles = remember(audioItems) { audioItems.map { it.entry } }
                val folderLabel = remember(currentPath, account.alias) {
                    currentPath.substringAfterLast('/').ifBlank { account.alias }
                }
                val context = LocalContext.current
                val resources = LocalResources.current
                val moreDesc = stringResource(R.string.action_more)
                val folderTitleStyle = remember(typography) {
                    typography.bodyLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                val songTitleStyle = remember(typography) {
                    typography.bodyLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
                val songTitleCurrentStyle = remember(typography) {
                    typography.bodyLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                val songSubtitleStyle = remember(typography) {
                    typography.bodySmall.copy(fontSize = 12.sp)
                }

                if (directories.isEmpty() && audioItems.isEmpty()) {
                    EmptyLibraryMessage(
                        message = stringResource(
                            if (isSearching) R.string.empty_no_files_or_folders else R.string.webdav_empty_folder,
                        ),
                        icon = Icons.Outlined.FolderOpen,
                    )
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (audioFiles.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .windowInsetsPadding(paneHorizontalInsets())
                                    .padding(horizontal = layout.horizontalPadding)
                                    .padding(bottom = if (layout.isLandscape) 10.dp else 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CollectionPlaybackActionBar(
                                    onAddAllToQueue = {
                                        val addedCount = viewModel.addWebDavEntriesToQueue(account, audioFiles, folderLabel)
                                        showAddedSongsToQueueToast(context, resources, addedCount)
                                    },
                                    onPlayAll = { viewModel.playAllWebDavEntries(account, audioFiles, folderLabel) },
                                    onShuffleAll = { viewModel.shuffleWebDavEntries(account, audioFiles, folderLabel) },
                                    buttonHeight = if (layout.isLandscape) 38.dp else 42.dp,
                                    buttonSpacing = if (layout.isLandscape) 8.dp else 10.dp,
                                    modifier = Modifier
                                        .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
                                        .fillMaxWidth(),
                                )
                            }
                        }

                        key(currentPath) {
                            val isFastScrolling = rememberIsFastScrolling(activeListState)
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                CompositionLocalProvider(LocalFastScrollingState provides isFastScrolling) {
                                    LazyListArtPrefetchEffect(
                                        listState = activeListState,
                                        itemCount = audioItems.size,
                                        bucket = ArtResolutionBucket.THUMBNAIL,
                                        aheadCount = 6,
                                        behindCount = 3,
                                        stepThreshold = 3,
                                        maxRemotePreloads = 4,
                                        itemIndexOffset = directories.size,
                                        requestAtIndex = { idx ->
                                            audioItems.getOrNull(idx)?.let { item ->
                                                val resolvedSong = allSongsById[item.songId]
                                                    ?: viewModel.buildWebDavSongForBrowse(account, item.entry)
                                                resolvedSong.toAlbumArtRequest()
                                            }
                                        },
                                    )
                                    LazyColumn(
                                        state = activeListState,
                                        contentPadding = paneContentPadding(
                                            baseHorizontal = layout.horizontalPadding,
                                            bottom = bottomPadding,
                                        ),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        items(
                                            items = directories,
                                            key = { "wdir_${it.remotePath}" },
                                            contentType = { "folder_node" },
                                        ) { dir ->
                                            val isDirScanned = normalizedScanFolders.contains(dir.remotePath)
                                            val onDirClick = remember(dir.remotePath) { { onSelectDirectory(dir.remotePath) } }
                                            FolderDirectoryCard(
                                                name = dir.name,
                                                subtitle = if (isDirScanned) stringResource(R.string.webdav_scan_included) else null,
                                                subtitleColor = colorScheme.primary,
                                                maxRowWidth = maxRowWidth,
                                                titleStyle = folderTitleStyle,
                                                onClick = onDirClick,
                                            )
                                        }

                                        items(
                                            items = audioItems,
                                            key = { "waudio_${it.entry.remotePath}" },
                                            contentType = { "folder_song" },
                                        ) { audioItem ->
                                            val fileEntry = audioItem.entry
                                            val songId = audioItem.songId
                                            val isCurrent by remember(songId, currentSongState) {
                                                derivedStateOf { currentSongState.value?.id == songId }
                                            }
                                            val isCurrentPlaying by remember(songId, currentSongState, isPlayingState) {
                                                derivedStateOf { (currentSongState.value?.id == songId) && isPlayingState.value }
                                            }
                                            val activeCurrentSong by remember(songId, currentSongState) {
                                                derivedStateOf { currentSongState.value?.takeIf { it.id == songId } }
                                            }
                                            val mappedSong = allSongsById[songId]
                                            val songObj = remember(fileEntry.remotePath, activeCurrentSong, mappedSong, account) {
                                                activeCurrentSong
                                                    ?: mappedSong
                                                    ?: viewModel.buildWebDavSongForBrowse(account, fileEntry)
                                            }
                                            val onTrackClick = remember(account, fileEntry, audioFiles, folderLabel, viewModel) {
                                                { viewModel.playWebDavTrack(account, fileEntry, audioFiles, folderLabel) }
                                            }
                                            val onMoreClick = remember(fileEntry, songObj) {
                                                { onSetActionTarget(fileEntry to songObj) }
                                            }
                                            val hasResolvedMeta = songObj.duration > 0L || !isUnknownArtistName(songObj.artist)
                                            val subtitleText = if (hasResolvedMeta) {
                                                "${localizedArtistName(songObj.artist)} • ${localizedAlbumName(songObj.album)}"
                                            } else {
                                                buildWebDavEntryFallbackSubtitle(fileEntry)
                                            }
                                            FolderSongItemRow(
                                                song = songObj,
                                                displayTitle = songObj.title,
                                                subtitle = subtitleText,
                                                isCurrent = isCurrent,
                                                isCurrentPlaying = isCurrentPlaying,
                                                maxRowWidth = maxRowWidth,
                                                titleStyle = songTitleStyle,
                                                titleCurrentStyle = songTitleCurrentStyle,
                                                subtitleStyle = songSubtitleStyle,
                                                moreContentDescription = moreDesc,
                                                onClick = onTrackClick,
                                                onMoreClick = onMoreClick,
                                            )
                                        }
                                    }
                                }

                                LibraryFastScroller(
                                    listState = activeListState,
                                    modifier = Modifier.align(Alignment.TopEnd),
                                    getBubbleText = null,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ═══ Skeleton, Error & Helpers ═══
internal fun buildWebDavEntryFallbackSubtitle(entry: WebDavEntry): String {
    val extLabel = entry.name.substringAfterLast('.', "").uppercase(Locale.ROOT)
    val sizeLabel = if (entry.sizeBytes > 0L) formatFileSizeCompact(entry.sizeBytes) else ""
    return listOf(extLabel, sizeLabel).filter { it.isNotBlank() }.joinToString(" • ")
}

internal fun sortAndWrapWebDavEntries(
    entries: List<WebDavEntry>,
    sortMode: WebDavSortMode,
    accountId: String,
    allSongsById: Map<Long, Song>,
): Pair<List<WebDavEntry>, List<WebDavAudioListItem>> {
    val (dirs, audios) = sortWebDavEntries(
        entries = entries,
        sortMode = sortMode,
        accountId = accountId,
        allSongsById = allSongsById,
    )
    val items = audios.map { entry ->
        val internalUri = WebDavUrlUtils.buildWebDavInternalUri(accountId, entry.remotePath)
        WebDavAudioListItem(entry, computeStableWebDavSongId(internalUri))
    }
    return dirs to items
}

@Composable
internal fun WebDavSkeletonList(
    horizontalPadding: Dp,
    bottomPadding: Dp,
    maxContentWidth: Dp?,
) {
    val shouldAnimate = LocalMotionConfig.current.value.animationsEnabled &&
        LocalScreenVisible.current &&
        LocalIsUiForeground.current.value
    val alphaState = if (shouldAnimate) {
        rememberInfiniteTransition(label = "webdav_skeleton").animateFloat(
            initialValue = 0.35f,
            targetValue = 0.75f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 800),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "skeleton_alpha",
        )
    } else {
        null
    }
    val pad = paneContentPadding(baseHorizontal = horizontalPadding, bottom = bottomPadding)
    val cardColor = MaterialTheme.colorScheme.surfaceContainer
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxSize()
            .padding(pad),
    ) {
        repeat(7) {
            Box(
                modifier = Modifier
                    .then(if (maxContentWidth != null) Modifier.widthIn(max = maxContentWidth) else Modifier)
                    .fillMaxWidth()
                    .height(64.dp)
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        alpha = alphaState?.value ?: 0.55f
                    }
                    .clip(FOLDER_CARD_SHAPE)
                    .background(cardColor),
            )
        }
    }
}

@Composable
internal fun WebDavErrorEmptyState(
    kind: WebDavErrorKind,
    detail: String,
    bottomPadding: Dp,
    onRetry: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val msg = when (kind) {
        WebDavErrorKind.UNAUTHORIZED -> stringResource(R.string.webdav_err_unauthorized)
        WebDavErrorKind.NOT_FOUND -> stringResource(R.string.webdav_err_not_found)
        WebDavErrorKind.SSL_ERROR -> stringResource(R.string.webdav_err_ssl)
        WebDavErrorKind.TIMEOUT -> stringResource(R.string.webdav_err_timeout)
        WebDavErrorKind.METHOD_NOT_ALLOWED -> stringResource(R.string.webdav_err_method_not_allowed)
        WebDavErrorKind.INVALID_URL -> stringResource(R.string.webdav_err_invalid_url)
        else -> stringResource(R.string.webdav_err_network)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 32.dp, top = 16.dp, end = 32.dp, bottom = bottomPadding + 48.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Outlined.CloudOff,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant,
            modifier = Modifier.size(52.dp),
        )
        Text(
            text = msg,
            style = typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (detail.isNotBlank()) {
            Text(
                text = detail,
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        FilledTonalButton(
            onClick = onRetry,
            shape = WEBDAV_RETRY_BTN_SHAPE,
        ) {
            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.webdav_retry))
        }
    }
}
