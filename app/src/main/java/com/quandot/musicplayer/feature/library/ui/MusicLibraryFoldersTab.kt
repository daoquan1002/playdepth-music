/**
 * MusicLibraryFoldersTab — Hierarchical device storage and cloud WebDAV browser for the Files tab.
 *
 * @remarks
 * Preserves independent `LazyListState` instances per visited directory path and offloads storage volume
 * discovery and directory tree sorting onto `AppDispatchers.backgroundWorker` only while active on top,
 * preventing background library updates or animations from contending with Main/RenderThread.
 *
 * @see buildDirectoryLevel
 * @see WebDavBrowserView
 */
package com.quandot.musicplayer.feature.library.ui

// External SDK / Jetpack / third-party libraries
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.feature.library.ui.components.WebDavBrowserView
import com.quandot.musicplayer.core.designsystem.components.horizontalFadingEdge
import com.quandot.musicplayer.core.designsystem.components.rememberIsFastScrolling
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.localizedAlbumName
import com.quandot.musicplayer.core.common.localizedArtistName

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.*
import com.quandot.musicplayer.core.designsystem.theme.LocalAppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalBottomContentPadding
import com.quandot.musicplayer.core.designsystem.theme.LocalIsDarkTheme
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.predictiveBackInline
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberPredictiveBackState
import com.quandot.musicplayer.core.designsystem.theme.themedDrawableRes
import com.quandot.musicplayer.feature.library.domain.buildBreadcrumbs
import com.quandot.musicplayer.feature.library.domain.buildDirectoryLevel
import com.quandot.musicplayer.feature.library.domain.buildStorageVolumes
import com.quandot.musicplayer.feature.library.domain.DirectoryLevelContent
import com.quandot.musicplayer.feature.library.domain.FileBrowserSortMode
import com.quandot.musicplayer.feature.library.domain.localizedLabel
import com.quandot.musicplayer.feature.library.domain.searchDirectoryLevel
import com.quandot.musicplayer.feature.library.domain.StorageVolumeNode
import com.quandot.musicplayer.feature.library.domain.StorageVolumeType
import com.quandot.musicplayer.feature.library.ui.components.EmptyLibraryMessage
import com.quandot.musicplayer.feature.library.ui.components.FOLDER_ACTION_BTN_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.FOLDER_SORT_MENU_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.FolderBreadcrumbChip
import com.quandot.musicplayer.feature.library.ui.components.FolderDirectoryCard
import com.quandot.musicplayer.feature.library.ui.components.FolderSongItemRow
import com.quandot.musicplayer.feature.library.ui.components.LibraryListTopFade
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.feature.library.ui.components.VOLUME_CARD_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.VOLUME_ICON_SHAPE


// ═══ Constants ═══
private val CLOUD_MANAGE_SHAPE = RoundedCornerShape(8.dp)

// ═══ State & Contracts ═══
internal data class StorageVolumesUiState(
    val volumes: List<StorageVolumeNode> = emptyList(),
    val hasLoaded: Boolean = false,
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
                // Only refresh local volume list UI; MediaStoreChangeObserver handles debounced rescans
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
        sdCardLabel
    ) {
        if (!isActiveOnTop && state.hasLoaded) return@LaunchedEffect
        val resolved = withContext(AppDispatchers.backgroundWorker) {
            buildStorageVolumes(
                context = context,
                songs = songs,
                folders = folders,
                internalLabel = internalStorageLabel,
                externalLabel = externalStorageLabel,
                sdCardLabel = sdCardLabel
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
            modifier = Modifier.fillMaxSize()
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

    // Validate currentBrowsePath against available storage roots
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

    val filesBackState = rememberPredictiveBackState()
    LaunchedEffect(currentBrowsePath) {
        filesBackState.reset()
    }
    PredictiveBackEffect(
        enabled = isActiveOnTop && currentBrowsePath.isNotBlank(),
        state = filesBackState,
        onBack = {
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
    )

    var fileSortMode by rememberSaveable { mutableStateOf(FileBrowserSortMode.DEFAULT) }
    var showFileSortMenu by remember { mutableStateOf(false) }

    val currentDirLevelState = remember { mutableStateOf<DirectoryLevelContent?>(null) }
    LaunchedEffect(isActiveOnTop, currentBrowsePath, activeVolume, songs, folders, fileSortMode, searchQuery) {
        if (activeVolume == null || currentBrowsePath.isBlank()) {
            currentDirLevelState.value = null
            return@LaunchedEffect
        }
        if (!isActiveOnTop && currentDirLevelState.value != null) return@LaunchedEffect
        currentDirLevelState.value = withContext(AppDispatchers.backgroundWorker) {
            if (searchQuery.isNotBlank()) {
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
        }
    }
    val currentDirLevel = currentDirLevelState.value
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    Column(
        modifier = Modifier
            .fillMaxSize()
            .predictiveBackInline(filesBackState)
    ) {
        // Breadcrumb navigation bar when inside a storage volume
        if (activeVolume != null && currentBrowsePath.isNotBlank()) {
            val breadcrumbs = remember(currentBrowsePath, activeVolume) {
                buildBreadcrumbs(currentBrowsePath, activeVolume)
            }
            val breadcrumbListState = rememberLazyListState()
            LaunchedEffect(currentBrowsePath, breadcrumbs.size) {
                val targetIndex = breadcrumbs.lastIndex
                if (targetIndex > 0) {
                    runCatching { breadcrumbListState.animateScrollToItem(targetIndex) }
                }
            }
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
                    onClick = {
                        if (currentBrowsePath == activeVolume.rootPath) {
                            currentBrowsePath = ""
                        } else {
                            val parent = currentBrowsePath.substringBeforeLast('/', "")
                            currentBrowsePath = if (parent.length >= activeVolume.rootPath.length && parent.startsWith(activeVolume.rootPath)) {
                                parent
                            } else {
                                activeVolume.rootPath
                            }
                        }
                    },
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
                        contentType = { _, _ -> "crumb_seg" }
                    ) { idx, crumb ->
                        val isLast = idx == breadcrumbs.lastIndex
                        val onCrumbClick = remember(crumb.path) { { currentBrowsePath = crumb.path } }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (idx > 0) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.size(16.dp)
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
                            .noRippleClickable(role = Role.Button, onClick = { showFileSortMenu = true }),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Sort,
                            contentDescription = stringResource(R.string.action_sort),
                            tint = if (fileSortMode != FileBrowserSortMode.DEFAULT) {
                                colorScheme.primary
                            } else {
                                colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    FastDropdownMenu(
                        expanded = showFileSortMenu,
                        onDismissRequest = { showFileSortMenu = false },
                        shape = FOLDER_SORT_MENU_SHAPE
                    ) {
                        Text(
                            text = stringResource(R.string.sort_files_header),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = typography.labelSmall,
                            color = colorScheme.primary
                        )
                        FileBrowserSortMode.entries.forEach { mode ->
                            FastDropdownMenuItem(
                                text = {
                                    Text(
                                        text = mode.localizedLabel(),
                                        fontWeight = if (fileSortMode == mode) FontWeight.Bold else FontWeight.Normal,
                                        color = if (fileSortMode == mode) colorScheme.primary else colorScheme.onSurface
                                    )
                                },
                                leadingIcon = {
                                    if (fileSortMode == mode) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    } else {
                                        Spacer(modifier = Modifier.size(18.dp))
                                    }
                                },
                                onClick = {
                                    fileSortMode = mode
                                    showFileSortMenu = false
                                }
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(if (layout.isLandscape) 10.dp else 14.dp))
        }

        // Independent LazyListState per directory path so each folder level preserves its own scroll position
        val pathScrollStates = remember { mutableMapOf<String, LazyListState>() }
        val activeListState = remember(currentBrowsePath) {
            pathScrollStates.getOrPut(currentBrowsePath) { LazyListState() }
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
                .fillMaxWidth()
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
                        LazyColumn(
                            state = activeListState,
                            contentPadding = paneContentPadding(
                                baseHorizontal = layout.horizontalPadding,
                                bottom = bottomPadding
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            if (activeVolume == null || currentDirLevel == null) {
                                if (storageVolumes.isNotEmpty()) {
                                    item(key = "local_storage_root_header", contentType = "section_header") {
                                        Row(
                                            modifier = Modifier
                                                .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
                                                .fillMaxWidth()
                                                .padding(top = 4.dp, bottom = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = stringResource(R.string.files_section_on_device),
                                                style = typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = colorScheme.primary
                                            )
                                        }
                                    }
                                }
                                items(
                                    items = storageVolumes,
                                    key = { "vol_${it.rootPath}" },
                                    contentType = { "storage_volume" }
                                ) { volume ->
                                    val onVolumeClick = remember(volume.rootPath) {
                                        { currentBrowsePath = volume.rootPath }
                                    }
                                    StorageVolumeRow(
                                        volume = volume,
                                        maxRowWidth = maxRowWidth,
                                        volumeTitleStyle = volumeTitleStyle,
                                        volumeCountStyle = volumeCountStyle,
                                        onClick = onVolumeClick
                                    )
                                }

                                if (viewModel != null) {
                                    item(key = "webdav_root_header", contentType = "section_header") {
                                        Row(
                                            modifier = Modifier
                                                .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
                                                .fillMaxWidth()
                                                .padding(top = 6.dp, bottom = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = stringResource(R.string.webdav_title),
                                                style = typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = colorScheme.primary
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .clip(CLOUD_MANAGE_SHAPE)
                                                    .noRippleClickable(role = Role.Button, onClick = onOpenCloudSettings)
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.webdav_manage_action),
                                                    style = typography.labelLarge,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = colorScheme.primary
                                                )
                                            }
                                        }
                                    }

                                    if (webDavAccounts.isEmpty()) {
                                        item(key = "webdav_root_empty", contentType = "storage_volume") {
                                            WebDavAccountEmptyRow(
                                                maxRowWidth = maxRowWidth,
                                                volumeTitleStyle = volumeTitleStyle,
                                                onClick = onOpenCloudSettings
                                            )
                                        }
                                    } else {
                                        items(
                                            items = webDavAccounts,
                                            key = { "webdav_vol_${it.id}" },
                                            contentType = { "storage_volume" }
                                        ) { account ->
                                            val onAccountClick = remember(account.id) {
                                                { activeWebDavAccountId = account.id }
                                            }
                                            WebDavAccountRow(
                                                account = account,
                                                maxRowWidth = maxRowWidth,
                                                volumeTitleStyle = volumeTitleStyle,
                                                onClick = onAccountClick
                                            )
                                        }
                                    }
                                }
                            } else {
                                items(
                                    items = currentDirLevel.subDirectories,
                                    key = { "dir_${it.path}" },
                                    contentType = { "folder_node" }
                                ) { dirNode ->
                                    val hasEmptySongs = songs.isEmpty()
                                    val onDirClick = remember(dirNode, hasEmptySongs, onFolderClick) {
                                        {
                                            if (dirNode.subFolderCount == 0 && dirNode.directSongCount > 0 && hasEmptySongs) {
                                                onFolderClick(Folder(name = dirNode.name, path = dirNode.path, songCount = dirNode.totalSongCount))
                                            } else {
                                                currentBrowsePath = dirNode.path
                                            }
                                        }
                                    }
                                    val subSummary = when {
                                        dirNode.subFolderCount > 0 && dirNode.totalSongCount > 0 -> stringResource(
                                            R.string.folder_tree_summary_both,
                                            pluralStringResource(R.plurals.folder_count, dirNode.subFolderCount, dirNode.subFolderCount),
                                            pluralStringResource(R.plurals.song_count, dirNode.totalSongCount, dirNode.totalSongCount),
                                        )
                                        dirNode.subFolderCount > 0 -> pluralStringResource(
                                            R.plurals.folder_count,
                                            dirNode.subFolderCount,
                                            dirNode.subFolderCount,
                                        )
                                        else -> pluralStringResource(R.plurals.song_count, dirNode.totalSongCount, dirNode.totalSongCount)
                                    }
                                    FolderDirectoryCard(
                                        name = dirNode.name,
                                        subtitle = subSummary,
                                        maxRowWidth = maxRowWidth,
                                        titleStyle = folderTitleStyle,
                                        onClick = onDirClick,
                                    )
                                }

                                if (currentDirLevel.directSongs.isNotEmpty()) {
                                    val currentFolderDisplayName = currentBrowsePath.substringAfterLast('/').ifBlank { activeVolume.displayName }
                                    itemsIndexed(
                                        items = currentDirLevel.directSongs,
                                        key = { _, song -> "file_${song.id}" },
                                        contentType = { _, _ -> "folder_song" }
                                    ) { _, song ->
                                        val isCurrent by remember(song.id, currentSongState) {
                                            derivedStateOf { currentSongState.value?.id == song.id }
                                        }
                                        val isCurrentPlaying by remember(song.id, currentSongState, isPlayingState) {
                                            derivedStateOf { (currentSongState.value?.id == song.id) && isPlayingState.value }
                                        }
                                        val onRowClick = remember(song.id, currentDirLevel.directSongs, currentFolderDisplayName, onSongClick) {
                                            { onSongClick(song, currentDirLevel.directSongs, currentFolderDisplayName) }
                                        }
                                        val onMoreClick = remember(song.id, onSongMoreClick) {
                                            { onSongMoreClick(song) }
                                        }
                                        val artistLabel = localizedArtistName(song.artist)
                                        val albumLabel = localizedAlbumName(song.album)
                                        val subtitle = remember(artistLabel, albumLabel) {
                                            "$artistLabel • $albumLabel"
                                        }
                                        FolderSongItemRow(
                                            song = song,
                                            displayTitle = song.title,
                                            subtitle = subtitle,
                                            isCurrent = isCurrent,
                                            isCurrentPlaying = isCurrentPlaying,
                                            maxRowWidth = maxRowWidth,
                                            titleStyle = songTitleStyle,
                                            titleCurrentStyle = songTitleCurrentStyle,
                                            subtitleStyle = songSubtitleStyle,
                                            moreContentDescription = moreDesc,
                                            onClick = onRowClick,
                                            onMoreClick = onMoreClick,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    LibraryListTopFade(listState = activeListState)

                    LibraryFastScroller(
                        listState = activeListState,
                        modifier = Modifier.align(Alignment.TopEnd),
                        getBubbleText = null
                    )
            }
        }
    }
}

// ═══ Row Components ═══

@Composable
private fun StorageVolumeRow(
    volume: StorageVolumeNode,
    maxRowWidth: Dp?,
    volumeTitleStyle: TextStyle,
    volumeCountStyle: TextStyle,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    StorageCardShell(
        maxRowWidth = maxRowWidth,
        iconRes = volume.type.cardIconRes(LocalIsDarkTheme.current),
        onClick = onClick,
    ) {
        Text(
            text = volume.displayName,
            style = volumeTitleStyle,
            color = colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = stringResource(
                R.string.folder_tree_summary_both,
                pluralStringResource(R.plurals.folder_count, volume.folderCount, volume.folderCount),
                pluralStringResource(R.plurals.song_count, volume.songCount, volume.songCount),
            ),
            style = volumeCountStyle,
            color = colorScheme.primary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = volume.rootPath,
            style = typography.labelSmall,
            color = colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun WebDavAccountEmptyRow(
    maxRowWidth: Dp?,
    volumeTitleStyle: TextStyle,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    StorageCardShell(
        maxRowWidth = maxRowWidth,
        iconRes = themedDrawableRes(R.drawable.ic_cloud_storage, R.drawable.ic_cloud_storage_light),
        onClick = onClick,
    ) {
        Text(
            text = stringResource(R.string.webdav_add_server),
            style = volumeTitleStyle,
            color = colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun WebDavAccountRow(
    account: WebDavAccount,
    maxRowWidth: Dp?,
    volumeTitleStyle: TextStyle,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    StorageCardShell(
        maxRowWidth = maxRowWidth,
        iconRes = themedDrawableRes(R.drawable.ic_cloud_storage, R.drawable.ic_cloud_storage_light),
        onClick = onClick,
    ) {
        Text(
            text = account.alias,
            style = volumeTitleStyle,
            color = colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = account.serverUrl,
            style = typography.bodySmall,
            color = colorScheme.primary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StorageCardShell(
    maxRowWidth: Dp?,
    @DrawableRes iconRes: Int,
    onClick: () -> Unit,
    textColumn: @Composable ColumnScope.() -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
            .fillMaxWidth()
            .clip(VOLUME_CARD_SHAPE)
            .background(colorScheme.surfaceContainer)
            .noRippleClickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Image(
            painter = painterResource(iconRes),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(48.dp)
                .clip(VOLUME_ICON_SHAPE),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = textColumn,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp),
        )
    }
}

// ═══ Private Helpers ═══
@DrawableRes
private fun StorageVolumeType.cardIconRes(isDark: Boolean): Int = when (this) {
    StorageVolumeType.INTERNAL -> if (isDark) R.drawable.ic_internal_storage else R.drawable.ic_internal_storage_light
    StorageVolumeType.SD_CARD,
    StorageVolumeType.EXTERNAL_USB -> if (isDark) R.drawable.ic_external_storage else R.drawable.ic_external_storage_light
}

private fun StorageVolumeType.icon(): ImageVector = when (this) {
    StorageVolumeType.INTERNAL -> Icons.Default.PhoneAndroid
    StorageVolumeType.SD_CARD -> Icons.Default.SdStorage
    StorageVolumeType.EXTERNAL_USB -> Icons.Default.Usb
}

