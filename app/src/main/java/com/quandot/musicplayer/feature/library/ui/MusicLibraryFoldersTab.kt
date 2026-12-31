/** MusicLibraryFoldersTab — Hierarchical device storage and cloud WebDAV browser for the Files tab. */
package com.quandot.musicplayer.feature.library.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.runSuspendCatching
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.core.designsystem.components.horizontalFadingEdge
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.components.rememberIsFastScrolling
import com.quandot.musicplayer.core.designsystem.theme.AdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.predictiveBackInline
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberPredictiveBackState
import com.quandot.musicplayer.core.model.Folder
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.feature.library.domain.BreadcrumbSegment
import com.quandot.musicplayer.feature.library.domain.DirectoryLevelContent
import com.quandot.musicplayer.feature.library.domain.FileBrowserSortMode
import com.quandot.musicplayer.feature.library.domain.StorageVolumeNode
import com.quandot.musicplayer.feature.library.domain.buildBreadcrumbs
import com.quandot.musicplayer.feature.library.domain.buildDirectoryLevel
import com.quandot.musicplayer.feature.library.domain.buildStorageVolumes
import com.quandot.musicplayer.feature.library.domain.localizedLabel
import com.quandot.musicplayer.feature.library.domain.searchDirectoryLevel
import com.quandot.musicplayer.feature.library.ui.components.CollectionPlaybackActionBar
import com.quandot.musicplayer.feature.library.ui.components.EmptyLibraryMessage
import com.quandot.musicplayer.feature.library.ui.components.FOLDER_ACTION_BTN_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.FOLDER_SORT_MENU_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.FolderBreadcrumbChip
import com.quandot.musicplayer.feature.library.ui.components.WebDavBrowserView
import com.quandot.musicplayer.feature.library.ui.components.showAddedSongsToQueueToast

// ═══ Constants & State Contracts ═══
private const val FOLDER_SYNC_FILTER_THRESHOLD = 250

internal val CLOUD_MANAGE_SHAPE = RoundedCornerShape(8.dp)

internal data class StorageVolumesUiState(
    val volumes: List<StorageVolumeNode> = emptyList(),
    val hasLoaded: Boolean = false,
)

private data class ResolvedDirectoryLevel(
    val path: String,
    val content: DirectoryLevelContent,
)

/**
 * Discovers mounted local storage volumes on `backgroundWorker` and invalidates
 * when external/SD media mount broadcasts arrive.
 */
@Composable
internal fun rememberStorageVolumesState(
    songs: List<Song>,
    folders: List<Folder>,
    isActiveOnTop: Boolean,
): StorageVolumesUiState {
    val context = LocalContext.current
    var storageMountRevision by remember { mutableIntStateOf(0) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                storageMountRevision++
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    val internalStorageLabel = stringResource(R.string.storage_internal_name)
    val externalStorageLabel = stringResource(R.string.storage_external_name)
    val sdCardLabel = stringResource(R.string.storage_sdcard_name)

    var state by remember { mutableStateOf(StorageVolumesUiState()) }
    LaunchedEffect(
        isActiveOnTop,
        context,
        storageMountRevision,
        songs,
        folders,
        internalStorageLabel,
        externalStorageLabel,
        sdCardLabel,
    ) {
        if (!isActiveOnTop && state.hasLoaded) return@LaunchedEffect
        val resolved = withContext(AppDispatchers.backgroundWorker) {
            buildStorageVolumes(
                context = context,
                songs = songs,
                folders = folders,
                internalLabel = internalStorageLabel,
                externalLabel = externalStorageLabel,
                sdCardLabel = sdCardLabel,
            )
        }
        state = StorageVolumesUiState(volumes = resolved, hasLoaded = true)
    }
    return state
}

// ═══ Hierarchical Storage Browser ═══
/** Hierarchical directory tree browser for the Files tab with independent per-path scroll state. */
@Composable
internal fun FoldersListView(
    folders: List<Folder>,
    songs: List<Song> = emptyList(),
    searchQuery: String = "",
    viewModel: MusicViewModel? = null,
    onFolderClick: (Folder) -> Unit = {},
    onSongClick: (Song, List<Song>, String) -> Unit = { _, _, _ -> },
    onSongMoreClick: (Song) -> Unit = {},
    onNavigateToAlbum: (Long) -> Unit = {},
    onNavigateToArtist: (String) -> Unit = {},
    onOpenCloudSettings: () -> Unit = {},
    currentSongState: State<Song?> = remember { mutableStateOf(null) },
    isPlayingState: State<Boolean> = remember { mutableStateOf(false) },
    isActiveOnTop: Boolean = false,
    preloadedStorageVolumes: StorageVolumesUiState? = null,
) {
    val webDavAccountsFlow = remember(viewModel) {
        viewModel?.webDavAccounts ?: MutableStateFlow(emptyList())
    }
    val webDavAccounts by webDavAccountsFlow.collectWhenActive(isActiveOnTop)
    var activeWebDavAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    val activeWebDavAccount = remember(activeWebDavAccountId, webDavAccounts) {
        activeWebDavAccountId?.let { id -> webDavAccounts.firstOrNull { it.id == id } }
    }
    LaunchedEffect(activeWebDavAccountId, activeWebDavAccount) {
        if (activeWebDavAccountId != null && activeWebDavAccount == null) {
            activeWebDavAccountId = null
        }
    }

    if (activeWebDavAccount != null && viewModel != null) {
        WebDavBrowserView(
            account = activeWebDavAccount,
            viewModel = viewModel,
            searchQuery = searchQuery,
            isActiveOnTop = isActiveOnTop,
            onNavigateToAlbum = onNavigateToAlbum,
            onNavigateToArtist = onNavigateToArtist,
            onExitToRoot = { activeWebDavAccountId = null },
            modifier = Modifier.fillMaxSize(),
        )
        return
    }

    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val resolvedStorageState = preloadedStorageVolumes ?: rememberStorageVolumesState(
        songs = songs,
        folders = folders,
        isActiveOnTop = isActiveOnTop,
    )
    val storageVolumes = resolvedStorageState.volumes
    val hasLoadedVolumes = resolvedStorageState.hasLoaded

    if (hasLoadedVolumes && storageVolumes.isEmpty() && folders.isEmpty() && songs.isEmpty() && webDavAccounts.isEmpty()) {
        EmptyLibraryMessage(
            message = stringResource(R.string.empty_no_folders),
            icon = Icons.Outlined.FolderOpen,
        )
        return
    }

    var currentBrowsePath by rememberSaveable { mutableStateOf("") }

    val activeVolume = remember(currentBrowsePath, storageVolumes) {
        if (currentBrowsePath.isBlank()) null
        else storageVolumes.firstOrNull { vol ->
            currentBrowsePath == vol.rootPath || currentBrowsePath.startsWith("${vol.rootPath}/")
        }
    }
    LaunchedEffect(currentBrowsePath, activeVolume, storageVolumes.isNotEmpty()) {
        if (storageVolumes.isNotEmpty() && currentBrowsePath.isNotBlank() && activeVolume == null) {
            currentBrowsePath = ""
        }
    }

    val navigateUpToParent: () -> Unit = {
        val vol = activeVolume
        if (vol == null || currentBrowsePath == vol.rootPath) {
            currentBrowsePath = ""
        } else {
            val parent = currentBrowsePath.substringBeforeLast('/', "")
            currentBrowsePath = if (parent.length >= vol.rootPath.length && parent.startsWith(vol.rootPath)) {
                parent
            } else {
                vol.rootPath
            }
        }
    }

    val filesBackState = rememberPredictiveBackState()
    LaunchedEffect(currentBrowsePath) {
        filesBackState.reset()
    }
    PredictiveBackEffect(
        enabled = isActiveOnTop && currentBrowsePath.isNotBlank(),
        state = filesBackState,
        onBack = navigateUpToParent,
    )

    var fileSortMode by rememberSaveable { mutableStateOf(FileBrowserSortMode.DEFAULT) }
    var showFileSortMenu by remember { mutableStateOf(false) }

    val syncDirLevel = remember(currentBrowsePath, activeVolume, songs, folders, fileSortMode, searchQuery) {
        if (activeVolume == null || currentBrowsePath.isBlank() || songs.size > FOLDER_SYNC_FILTER_THRESHOLD) {
            null
        } else {
            val content = if (searchQuery.isNotBlank()) {
                searchDirectoryLevel(
                    currentPath = currentBrowsePath,
                    songs = songs,
                    folders = folders,
                    query = searchQuery,
                    sortMode = fileSortMode,
                )
            } else {
                buildDirectoryLevel(
                    currentPath = currentBrowsePath,
                    songs = songs,
                    folders = folders,
                    sortMode = fileSortMode,
                )
            }
            ResolvedDirectoryLevel(currentBrowsePath, content)
        }
    }
    var asyncDirLevel by remember { mutableStateOf<ResolvedDirectoryLevel?>(null) }
    LaunchedEffect(isActiveOnTop, currentBrowsePath, activeVolume, songs, folders, fileSortMode, searchQuery, syncDirLevel) {
        if (syncDirLevel != null || activeVolume == null || currentBrowsePath.isBlank()) {
            asyncDirLevel = null
            return@LaunchedEffect
        }
        if (!isActiveOnTop && asyncDirLevel?.path == currentBrowsePath) return@LaunchedEffect
        val targetPath = currentBrowsePath
        val resolved = withContext(AppDispatchers.backgroundWorker) {
            if (searchQuery.isNotBlank()) {
                searchDirectoryLevel(
                    currentPath = targetPath,
                    songs = songs,
                    folders = folders,
                    query = searchQuery,
                    sortMode = fileSortMode,
                )
            } else {
                buildDirectoryLevel(
                    currentPath = targetPath,
                    songs = songs,
                    folders = folders,
                    sortMode = fileSortMode,
                )
            }
        }
        asyncDirLevel = ResolvedDirectoryLevel(targetPath, resolved)
    }
    val currentDirLevel = syncDirLevel?.content ?: asyncDirLevel?.takeIf { it.path == currentBrowsePath }?.content
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val context = LocalContext.current
    val resources = LocalResources.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .predictiveBackInline(filesBackState),
    ) {
        if (activeVolume != null && currentBrowsePath.isNotBlank()) {
            val breadcrumbs = remember(currentBrowsePath, activeVolume) {
                buildBreadcrumbs(currentBrowsePath, activeVolume)
            }
            val breadcrumbListState = rememberLazyListState()
            LaunchedEffect(currentBrowsePath, breadcrumbs.size) {
                val targetIndex = breadcrumbs.lastIndex
                if (targetIndex > 0) {
                    runSuspendCatching { breadcrumbListState.animateScrollToItem(targetIndex) }
                }
            }
            val canCrumbScrollBack by remember(breadcrumbListState) {
                derivedStateOf { breadcrumbListState.canScrollBackward }
            }
            val canCrumbScrollFwd by remember(breadcrumbListState) {
                derivedStateOf { breadcrumbListState.canScrollForward }
            }

            FoldersBreadcrumbHeader(
                activeVolume = activeVolume,
                breadcrumbs = breadcrumbs,
                breadcrumbListState = breadcrumbListState,
                canCrumbScrollBack = canCrumbScrollBack,
                canCrumbScrollFwd = canCrumbScrollFwd,
                fileSortMode = fileSortMode,
                showFileSortMenu = showFileSortMenu,
                layout = layout,
                colorScheme = colorScheme,
                typography = typography,
                onNavigateUp = navigateUpToParent,
                onBrowsePath = { currentBrowsePath = it },
                onShowSortMenu = { showFileSortMenu = it },
                onSelectSortMode = { fileSortMode = it },
            )
            Spacer(modifier = Modifier.height(if (layout.isLandscape) 10.dp else 12.dp))
            if (viewModel != null && currentDirLevel != null && currentDirLevel.directSongs.isNotEmpty()) {
                val directSongs = currentDirLevel.directSongs
                val folderLabel = currentBrowsePath.substringAfterLast('/').ifBlank { activeVolume.displayName }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(paneHorizontalInsets())
                        .padding(horizontal = layout.horizontalPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CollectionPlaybackActionBar(
                        onAddAllToQueue = {
                            val addedCount = viewModel.addSongsToQueue(directSongs, sourceName = folderLabel)
                            showAddedSongsToQueueToast(context, resources, addedCount)
                        },
                        onPlayAll = { viewModel.playAll(directSongs, sourceName = folderLabel) },
                        onShuffleAll = { viewModel.shuffleAll(directSongs, sourceName = folderLabel) },
                        buttonHeight = if (layout.isLandscape) 38.dp else 42.dp,
                        buttonSpacing = if (layout.isLandscape) 8.dp else 10.dp,
                        modifier = Modifier
                            .then(if (layout.isTabletOrExpanded) Modifier.widthIn(max = layout.maxListContentWidth) else Modifier)
                            .fillMaxWidth(),
                    )
                }
                Spacer(modifier = Modifier.height(if (layout.isLandscape) 10.dp else 12.dp))
            }
        }
        val pathScrollStates = remember { mutableMapOf<String, LazyListState>() }
        val activeListState = remember(currentBrowsePath) {
            pathScrollStates.getOrPut(currentBrowsePath) { LazyListState() }
        }
        var lastScrollResetQuery by rememberSaveable { mutableStateOf(searchQuery) }
        LaunchedEffect(searchQuery, activeListState) {
            if (searchQuery == lastScrollResetQuery) return@LaunchedEffect
            lastScrollResetQuery = searchQuery
            activeListState.scrollToItem(0)
        }
        val isFolderFastScrolling = rememberIsFastScrolling(activeListState)
        val volumeTitleStyle = remember(typography) {
            typography.titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        val volumeCountStyle = remember(typography) {
            typography.bodySmall.copy(fontWeight = FontWeight.Medium)
        }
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
        val maxRowWidth = if (layout.isTabletOrExpanded) layout.maxListContentWidth else null
        val moreDesc = stringResource(R.string.action_more)

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (activeVolume != null &&
                currentDirLevel != null &&
                currentDirLevel.subDirectories.isEmpty() &&
                currentDirLevel.directSongs.isEmpty()
            ) {
                EmptyLibraryMessage(
                    message = stringResource(R.string.empty_no_files_or_folders),
                    icon = Icons.Outlined.FolderOpen,
                )
            } else {
                CompositionLocalProvider(LocalFastScrollingState provides isFolderFastScrolling) {
                    FoldersVolumeLazyList(
                        activeListState = activeListState,
                        activeVolume = activeVolume,
                        currentDirLevel = currentDirLevel,
                        currentBrowsePath = currentBrowsePath,
                        storageVolumes = storageVolumes,
                        webDavAccounts = webDavAccounts,
                        songs = songs,
                        viewModel = viewModel,
                        currentSongState = currentSongState,
                        isPlayingState = isPlayingState,
                        layout = layout,
                        bottomPadding = bottomPadding,
                        maxRowWidth = maxRowWidth,
                        moreDesc = moreDesc,
                        colorScheme = colorScheme,
                        typography = typography,
                        volumeTitleStyle = volumeTitleStyle,
                        volumeCountStyle = volumeCountStyle,
                        folderTitleStyle = folderTitleStyle,
                        songTitleStyle = songTitleStyle,
                        songTitleCurrentStyle = songTitleCurrentStyle,
                        songSubtitleStyle = songSubtitleStyle,
                        onBrowsePath = { currentBrowsePath = it },
                        onOpenWebDavAccount = { activeWebDavAccountId = it },
                        onOpenCloudSettings = onOpenCloudSettings,
                        onFolderClick = onFolderClick,
                        onSongClick = onSongClick,
                        onSongMoreClick = onSongMoreClick,
                    )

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

// ═══ Breadcrumb & Sort Header ═══
@Composable
internal fun FoldersBreadcrumbHeader(
    activeVolume: StorageVolumeNode,
    breadcrumbs: List<BreadcrumbSegment>,
    breadcrumbListState: LazyListState,
    canCrumbScrollBack: Boolean,
    canCrumbScrollFwd: Boolean,
    fileSortMode: FileBrowserSortMode,
    showFileSortMenu: Boolean,
    layout: AdaptiveLayoutInfo,
    colorScheme: ColorScheme,
    typography: Typography,
    onNavigateUp: () -> Unit,
    onBrowsePath: (String) -> Unit,
    onShowSortMenu: (Boolean) -> Unit,
    onSelectSortMode: (FileBrowserSortMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(paneHorizontalInsets())
            .padding(horizontal = layout.horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircleBackButton(
            onClick = onNavigateUp,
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
            itemsIndexed(
                items = breadcrumbs,
                key = { _, item -> item.path },
                contentType = { _, _ -> "crumb_seg" },
            ) { idx, crumb ->
                val isLast = idx == breadcrumbs.lastIndex
                val onCrumbClick = remember(crumb.path) { { onBrowsePath(crumb.path) } }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (idx > 0) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    FolderBreadcrumbChip(
                        label = crumb.label,
                        isActive = isLast,
                        onClick = onCrumbClick,
                        leadingIcon = if (idx == 0) {
                            {
                                Icon(
                                    imageVector = activeVolume.type.icon(),
                                    contentDescription = null,
                                    tint = if (isLast) colorScheme.onPrimaryContainer else colorScheme.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Box {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(FOLDER_ACTION_BTN_SHAPE)
                    .background(colorScheme.surfaceContainerHigh)
                    .noRippleClickable(role = Role.Button, onClick = { onShowSortMenu(true) }),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Sort,
                    contentDescription = stringResource(R.string.action_sort),
                    tint = if (fileSortMode != FileBrowserSortMode.DEFAULT) {
                        colorScheme.primary
                    } else {
                        colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(18.dp),
                )
            }

            FastDropdownMenu(
                expanded = showFileSortMenu,
                onDismissRequest = { onShowSortMenu(false) },
                shape = FOLDER_SORT_MENU_SHAPE,
            ) {
                Text(
                    text = stringResource(R.string.sort_files_header),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = typography.labelSmall,
                    color = colorScheme.primary,
                )
                FileBrowserSortMode.entries.forEach { mode ->
                    FastDropdownMenuItem(
                        text = {
                            Text(
                                text = mode.localizedLabel(),
                                fontWeight = if (fileSortMode == mode) FontWeight.Bold else FontWeight.Normal,
                                color = if (fileSortMode == mode) colorScheme.primary else colorScheme.onSurface,
                            )
                        },
                        leadingIcon = {
                            if (fileSortMode == mode) {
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
                            onSelectSortMode(mode)
                            onShowSortMenu(false)
                        },
                    )
                }
            }
        }
    }
}
