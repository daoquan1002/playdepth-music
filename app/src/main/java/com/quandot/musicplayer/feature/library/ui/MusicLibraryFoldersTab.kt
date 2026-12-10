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
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.LibraryFastScroller
import com.quandot.musicplayer.core.designsystem.components.LocalFastScrollingState
import com.quandot.musicplayer.core.designsystem.components.QueueEqualizerIndicator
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
import com.quandot.musicplayer.core.designsystem.theme.PredictiveBackEffect
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.paneContentPadding
import com.quandot.musicplayer.core.designsystem.theme.paneHorizontalInsets
import com.quandot.musicplayer.core.designsystem.theme.predictiveBackInline
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberPredictiveBackState
import com.quandot.musicplayer.feature.library.domain.buildBreadcrumbs
import com.quandot.musicplayer.feature.library.domain.buildDirectoryLevel
import com.quandot.musicplayer.feature.library.domain.buildStorageVolumes
import com.quandot.musicplayer.feature.library.domain.DirectoryLevelContent
import com.quandot.musicplayer.feature.library.domain.DirectoryTreeNode
import com.quandot.musicplayer.feature.library.domain.FileBrowserSortMode
import com.quandot.musicplayer.feature.library.domain.localizedLabel
import com.quandot.musicplayer.feature.library.domain.searchDirectoryLevel
import com.quandot.musicplayer.feature.library.domain.StorageVolumeNode
import com.quandot.musicplayer.feature.library.domain.StorageVolumeType
import com.quandot.musicplayer.feature.library.ui.components.EmptyLibraryMessage
import com.quandot.musicplayer.feature.library.ui.components.FOLDER_CARD_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.FOLDER_ICON_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.FOLDER_SONG_ROW_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.FOLDER_SONG_THUMB_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.LibraryListTopFade
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.components.NoRippleSurface
import com.quandot.musicplayer.feature.library.ui.components.SongDurationColumn
import com.quandot.musicplayer.feature.library.ui.components.VOLUME_CARD_SHAPE
import com.quandot.musicplayer.feature.library.ui.components.VOLUME_ICON_SHAPE


// ═══ Constants ═══
private val CRUMB_CHIP_SHAPE = RoundedCornerShape(10.dp)
private val FILE_SORT_BTN_SHAPE = RoundedCornerShape(12.dp)
private val FILE_SORT_MENU_SHAPE = RoundedCornerShape(20.dp)
private val CLOUD_MANAGE_SHAPE = RoundedCornerShape(8.dp)

// ═══ Hierarchical Storage Browser ═══
/** Hierarchical directory tree browser for the Files tab with independent per-path scroll state. */
@Composable
fun FoldersListView(
    folders: List<Folder>,
    songs: List<Song> = emptyList(),
    searchQuery: String = "",
    viewModel: MusicViewModel? = null,
    onFolderClick: (Folder) -> Unit = {},
    onSongClick: (Song, List<Song>, String) -> Unit = { _, _, _ -> },
    onSongMoreClick: (Song) -> Unit = {},
    onOpenCloudSettings: () -> Unit = {},
    currentSongId: Long? = null,
    isPlaying: Boolean = false,
    isActiveOnTop: Boolean = false
) {
    val context = LocalContext.current
    var storageMountRevision by remember { mutableIntStateOf(0) }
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
            isActiveOnTop = isActiveOnTop,
            onExitToRoot = { activeWebDavAccountId = null },
            modifier = Modifier.fillMaxSize()
        )
        return
    }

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

    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current

    val internalStorageLabel = stringResource(R.string.storage_internal_name)
    val externalStorageLabel = stringResource(R.string.storage_external_name)
    val sdCardLabel = stringResource(R.string.storage_sdcard_name)
    val rootStorageLabel = stringResource(R.string.storage_root_label)

    var storageVolumes by remember { mutableStateOf<List<StorageVolumeNode>>(emptyList()) }
    var hasLoadedVolumes by remember { mutableStateOf(false) }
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
        if (!isActiveOnTop && hasLoadedVolumes) return@LaunchedEffect
        storageVolumes = withContext(AppDispatchers.backgroundWorker) {
            buildStorageVolumes(
                context = context,
                songs = songs,
                folders = folders,
                internalLabel = internalStorageLabel,
                externalLabel = externalStorageLabel,
                sdCardLabel = sdCardLabel
            )
        }
        hasLoadedVolumes = true
    }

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
                val targetIndex = breadcrumbs.size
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
                    item(key = "crumb_root", contentType = "crumb_root") {
                        NoRippleSurface(
                            onClick = { currentBrowsePath = "" },
                            shape = CRUMB_CHIP_SHAPE,
                            color = colorScheme.surfaceContainer
                        ) {
                            Text(
                                text = rootStorageLabel,
                                style = typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }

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
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.size(16.dp)
                            )
                            NoRippleSurface(
                                onClick = onCrumbClick,
                                shape = CRUMB_CHIP_SHAPE,
                                color = if (isLast) colorScheme.primaryContainer else colorScheme.surfaceContainer
                            ) {
                                Text(
                                    text = crumb.label,
                                    style = typography.labelMedium,
                                    fontWeight = if (isLast) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isLast) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Box {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(FILE_SORT_BTN_SHAPE)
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
                        shape = FILE_SORT_MENU_SHAPE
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
        key(currentBrowsePath) {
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
                                    FolderDirectoryRow(
                                        dirNode = dirNode,
                                        maxRowWidth = maxRowWidth,
                                        folderTitleStyle = folderTitleStyle,
                                        onClick = onDirClick
                                    )
                                }

                                if (currentDirLevel.directSongs.isNotEmpty()) {
                                    val currentFolderDisplayName = currentBrowsePath.substringAfterLast('/').ifBlank { activeVolume.displayName }
                                    itemsIndexed(
                                        items = currentDirLevel.directSongs,
                                        key = { _, song -> "file_${song.id}" },
                                        contentType = { _, _ -> "folder_song" }
                                    ) { _, song ->
                                        val isCurrent = currentSongId == song.id
                                        val onRowClick = remember(song.id, currentDirLevel.directSongs, currentFolderDisplayName, onSongClick) {
                                            { onSongClick(song, currentDirLevel.directSongs, currentFolderDisplayName) }
                                        }
                                        val onMoreClick = remember(song.id, onSongMoreClick) {
                                            { onSongMoreClick(song) }
                                        }
                                        FolderSongRow(
                                            song = song,
                                            isCurrent = isCurrent,
                                            isCurrentPlaying = isCurrent && isPlaying,
                                            maxRowWidth = maxRowWidth,
                                            songTitleStyle = songTitleStyle,
                                            songTitleCurrentStyle = songTitleCurrentStyle,
                                            songSubtitleStyle = songSubtitleStyle,
                                            moreContentDescription = moreDesc,
                                            onClick = onRowClick,
                                            onMoreClick = onMoreClick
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
        icon = when (volume.type) {
            StorageVolumeType.INTERNAL -> Icons.Default.PhoneAndroid
            StorageVolumeType.SD_CARD -> Icons.Default.SdStorage
            StorageVolumeType.EXTERNAL_USB -> Icons.Default.Usb
        },
        iconTint = colorScheme.onPrimaryContainer,
        iconContainerColor = colorScheme.primaryContainer,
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
        icon = Icons.Outlined.CloudQueue,
        iconTint = colorScheme.onSecondaryContainer,
        iconContainerColor = colorScheme.secondaryContainer,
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
        icon = Icons.Outlined.Cloud,
        iconTint = colorScheme.onPrimaryContainer,
        iconContainerColor = colorScheme.primaryContainer,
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
    icon: ImageVector,
    iconTint: Color,
    iconContainerColor: Color,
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
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(VOLUME_ICON_SHAPE)
                .background(iconContainerColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(24.dp),
            )
        }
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

@Composable
private fun FolderDirectoryRow(
    dirNode: DirectoryTreeNode,
    maxRowWidth: Dp?,
    folderTitleStyle: TextStyle,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Row(
        modifier = Modifier
            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
            .fillMaxWidth()
            .clip(FOLDER_CARD_SHAPE)
            .background(colorScheme.surfaceContainer)
            .noRippleClickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(FOLDER_ICON_SHAPE)
                .background(colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Folder,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = dirNode.name,
                style = folderTitleStyle,
                color = colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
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
            Text(
                text = subSummary,
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun FolderSongRow(
    song: Song,
    isCurrent: Boolean,
    isCurrentPlaying: Boolean,
    maxRowWidth: Dp?,
    songTitleStyle: TextStyle,
    songTitleCurrentStyle: TextStyle,
    songSubtitleStyle: TextStyle,
    moreContentDescription: String,
    onClick: () -> Unit,
    onMoreClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Row(
        modifier = Modifier
            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
            .fillMaxWidth()
            .then(
                if (isCurrent) Modifier.background(colorScheme.primary.copy(alpha = 0.12f), FOLDER_SONG_ROW_SHAPE)
                else Modifier
            )
            .noRippleClickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(FOLDER_SONG_THUMB_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            AlbumArtImage(
                song = song,
                icon = Icons.Default.MusicNote,
                bucket = ArtResolutionBucket.THUMBNAIL,
                shape = RectangleShape,
                modifier = Modifier.fillMaxSize(),
            )
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center,
                ) {
                    QueueEqualizerIndicator(
                        isPlaying = isCurrentPlaying,
                        barColor = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = if (isCurrent) songTitleCurrentStyle else songTitleStyle,
                color = if (isCurrent) colorScheme.primary else colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${localizedArtistName(song.artist)} • ${localizedAlbumName(song.album)}",
                style = songSubtitleStyle,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }

        SongDurationColumn(
            song = song,
            durationStyle = typography.bodySmall,
            durationColor = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier.padding(horizontal = 6.dp),
        )

        IconButton(onClick = onMoreClick) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = moreContentDescription,
                tint = if (isCurrent) colorScheme.primary else colorScheme.onSurfaceVariant,
            )
        }
    }
}

