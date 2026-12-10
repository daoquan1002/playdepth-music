/**
 * WebDavBrowserView — Reusable Material 3 WebDAV directory & Hi-Res audio browser.
 *
 * @remarks
 * Used in the Library `Files` tab for browsing, playing single/folder tracks, queueing,
 * toggling folders synced into PlayDepth's unified library, and automatic playback caching.
 * Includes Breadcrumb navigation, `PredictiveBackEffect`, Pull-to-Refresh, loading skeletons,
 * and retryable error cards.
 *
 * @see MusicLibraryScreen
 */
package com.quandot.musicplayer.feature.library.ui.components

// External SDK / Jetpack / third-party libraries
import android.widget.Toast
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.network.webdav.WebDavHttpException
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavBrowseState
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.WebDavErrorKind
import com.quandot.musicplayer.core.model.computeStableWebDavSongId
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
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.horizontalFadingEdge
import com.quandot.musicplayer.core.designsystem.components.QueueEqualizerIndicator
import com.quandot.musicplayer.core.designsystem.components.buildWebDavBreadcrumbs
import com.quandot.musicplayer.core.designsystem.components.formatFileSizeCompact
import com.quandot.musicplayer.core.designsystem.components.localizedLabel
import com.quandot.musicplayer.core.designsystem.components.sortWebDavEntries
import com.quandot.musicplayer.core.designsystem.components.WebDavAudioListItem
import com.quandot.musicplayer.core.designsystem.components.WebDavSortMode

// ═══ Constants ═══
private const val WEBDAV_ASYNC_SORT_THRESHOLD = 150
private val WEBDAV_CRUMB_SHAPE = RoundedCornerShape(10.dp)
private val WEBDAV_ACTION_BTN_SHAPE = RoundedCornerShape(12.dp)
private val WEBDAV_SORT_MENU_SHAPE = RoundedCornerShape(20.dp)
private val WEBDAV_BUTTON_SHAPE = RoundedCornerShape(14.dp)
private val WEBDAV_CARD_SHAPE = RoundedCornerShape(16.dp)
private val WEBDAV_ICON_SHAPE = RoundedCornerShape(12.dp)
private val WEBDAV_THUMB_SHAPE = RoundedCornerShape(10.dp)
private val WEBDAV_ERROR_CARD_SHAPE = RoundedCornerShape(20.dp)
private val WEBDAV_RETRY_BTN_SHAPE = RoundedCornerShape(12.dp)

// ═══ Composable ═══
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebDavBrowserView(
    account: WebDavAccount,
    viewModel: MusicViewModel,
    isActiveOnTop: Boolean = true,
    onExitToRoot: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val layout = rememberAdaptiveLayoutInfo()
    val bottomPadding = LocalBottomContentPadding.current
    val scope = rememberCoroutineScope()
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    val rootBoundary = remember(account.basePath) {
        WebDavUrlUtils.normalizeRemotePath(account.basePath)
    }
    var currentPath by rememberSaveable(account.id) {
        mutableStateOf(rootBoundary)
    }
    var browseState by remember(account.id) {
        mutableStateOf<WebDavBrowseState>(WebDavBrowseState.Loading)
    }
    var isRefreshing by remember(account.id) { mutableStateOf(false) }
    var sortMode by rememberSaveable(account.id) { mutableStateOf(WebDavSortMode.DEFAULT) }
    var showSortMenu by remember { mutableStateOf(false) }

    val currentSong by viewModel.currentSong.collectWhenActive(isActiveOnTop)
    val allSongsById by viewModel.songsByIdMap.collectWhenActive(isActiveOnTop)
    val isPlaying by viewModel.isPlaying.collectWhenActive(isActiveOnTop)
    val isSyncingCurrentAccount by produceState(
        initialValue = false,
        account.id,
        isActiveOnTop,
        viewModel,
    ) {
        value = account.id in viewModel.webDavSyncingAccountIds.value
        if (!isActiveOnTop) return@produceState
        viewModel.webDavSyncingAccountIds
            .map { account.id in it }
            .distinctUntilChanged()
            .collect { value = it }
    }

    suspend fun loadDirectory(targetPath: String, forceRefresh: Boolean) {
        if (!forceRefresh) {
            browseState = WebDavBrowseState.Loading
        }
        val result = viewModel.listWebDavDirectory(account.id, targetPath, forceRefresh)
        browseState = result.fold(
            onSuccess = { (entries, fromCache) ->
                WebDavBrowseState.Content(entries = entries, fromCache = fromCache)
            },
            onFailure = { err ->
                val kind = (err as? WebDavHttpException)?.kind ?: WebDavErrorKind.NETWORK_ERROR
                WebDavBrowseState.Error(
                    kind = kind,
                    message = err.message ?: "Error"
                )
            }
        )
        isRefreshing = false
    }

    LaunchedEffect(account.id, currentPath) {
        loadDirectory(currentPath, forceRefresh = false)
    }

    fun navigateUp() {
        val parent = WebDavUrlUtils.parentRemotePath(currentPath, rootBoundary)
        if (parent == null) {
            onExitToRoot()
        } else {
            currentPath = parent
        }
    }

    val backState = rememberPredictiveBackState()
    LaunchedEffect(currentPath) { backState.reset() }
    PredictiveBackEffect(
        enabled = isActiveOnTop,
        state = backState,
        onBack = { navigateUp() }
    )

    val breadcrumbs = remember(currentPath, rootBoundary) {
        buildWebDavBreadcrumbs(currentPath, rootBoundary)
    }
    val breadcrumbListState = rememberLazyListState()
    LaunchedEffect(breadcrumbs.size) {
        if (breadcrumbs.isNotEmpty()) {
            runCatching { breadcrumbListState.animateScrollToItem(breadcrumbs.size) }
        }
    }

    val isCurrentFolderScanned = remember(account.scanFolders, currentPath) {
        val norm = WebDavUrlUtils.normalizeRemotePath(currentPath)
        account.scanFolders.any { WebDavUrlUtils.normalizeRemotePath(it) == norm }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .predictiveBackInline(backState)
    ) {
        val canCrumbScrollBack by remember(breadcrumbListState) {
            derivedStateOf { breadcrumbListState.canScrollBackward }
        }
        val canCrumbScrollFwd by remember(breadcrumbListState) {
            derivedStateOf { breadcrumbListState.canScrollForward }
        }

        // ── Breadcrumb & Navigation Bar ──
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .clip(WEBDAV_CRUMB_SHAPE)
                            .background(if (isRoot) colorScheme.primaryContainer else colorScheme.surfaceContainer)
                            .clickable(role = Role.Button) { currentPath = rootBoundary }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Cloud,
                            contentDescription = null,
                            tint = if (isRoot) colorScheme.onPrimaryContainer else colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = account.alias,
                            style = typography.labelMedium,
                            fontWeight = if (isRoot) FontWeight.Bold else FontWeight.Medium,
                            color = if (isRoot) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }

                itemsIndexed(
                    items = breadcrumbs,
                    key = { _, item -> item.remotePath },
                    contentType = { _, _ -> "crumb_seg" }
                ) { idx, crumb ->
                    val isLast = idx == breadcrumbs.lastIndex
                    val onCrumbClick = remember(crumb.remotePath) { { currentPath = crumb.remotePath } }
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
                        Box(
                            modifier = Modifier
                                .clip(WEBDAV_CRUMB_SHAPE)
                                .background(if (isLast) colorScheme.primaryContainer else colorScheme.surfaceContainer)
                                .clickable(role = Role.Button, onClick = onCrumbClick)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = crumb.label,
                                style = typography.labelMedium,
                                fontWeight = if (isLast) FontWeight.Bold else FontWeight.Medium,
                                color = if (isLast) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Scan-folder toggle icon button
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(WEBDAV_ACTION_BTN_SHAPE)
                    .background(if (isCurrentFolderScanned) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh)
                    .clickable(role = Role.Button) {
                        viewModel.toggleWebDavScanFolder(account.id, currentPath) { added ->
                            val msg = context.getString(
                                if (added) R.string.webdav_scan_folder_added else R.string.webdav_scan_folder_removed
                            )
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isSyncingCurrentAccount) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = if (isCurrentFolderScanned) colorScheme.onPrimaryContainer else colorScheme.primary,
                    )
                } else {
                    Icon(
                        imageVector = if (isCurrentFolderScanned) Icons.Default.LibraryAddCheck else Icons.Outlined.LibraryAdd,
                        contentDescription = stringResource(R.string.webdav_scan_this_folder),
                        tint = if (isCurrentFolderScanned) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            // Sort / Filter menu button
            Box {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(WEBDAV_ACTION_BTN_SHAPE)
                        .background(colorScheme.surfaceContainerHigh)
                        .clickable(role = Role.Button, onClick = { showSortMenu = true }),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Sort,
                        contentDescription = stringResource(R.string.action_sort),
                        tint = if (sortMode != WebDavSortMode.DEFAULT) colorScheme.primary else colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }

                FastDropdownMenu(
                    expanded = showSortMenu,
                    onDismissRequest = { showSortMenu = false },
                    shape = WEBDAV_SORT_MENU_SHAPE
                ) {
                    Text(
                        text = stringResource(R.string.sort_files_header),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = typography.labelSmall,
                        color = colorScheme.primary
                    )
                    WebDavSortMode.entries.forEach { option ->
                        FastDropdownMenuItem(
                            text = {
                                Text(
                                    text = option.localizedLabel(),
                                    fontWeight = if (sortMode == option) FontWeight.Bold else FontWeight.Normal,
                                    color = if (sortMode == option) colorScheme.primary else colorScheme.onSurface
                                )
                            },
                            leadingIcon = {
                                if (sortMode == option) {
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
                                sortMode = option
                                showSortMenu = false
                            }
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(if (layout.isLandscape) 8.dp else 12.dp))

        val maxRowWidth = if (layout.isTabletOrExpanded) layout.maxListContentWidth else null

        // ── Pull-to-Refresh Directory Content ──
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = {
                isRefreshing = true
                scope.launch { loadDirectory(currentPath, forceRefresh = true) }
            },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when (val state = browseState) {
                WebDavBrowseState.Idle,
                WebDavBrowseState.Loading -> {
                    WebDavSkeletonList(
                        horizontalPadding = layout.horizontalPadding,
                        bottomPadding = bottomPadding,
                        maxContentWidth = maxRowWidth
                    )
                }

                is WebDavBrowseState.Error -> {
                    WebDavErrorStateCard(
                        kind = state.kind,
                        detail = state.message,
                        onRetry = {
                            scope.launch { loadDirectory(currentPath, forceRefresh = true) }
                        },
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp)
                    )
                }

                is WebDavBrowseState.Content -> {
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
                    val (directories, audioItems) = syncSortedEntries
                        ?: asyncSortedEntries
                        ?: (emptyList<WebDavEntry>() to emptyList())
                    val audioFiles = remember(audioItems) { audioItems.map { it.entry } }
                    val folderLabel = remember(currentPath, account.alias) {
                        currentPath.substringAfterLast('/').ifBlank { account.alias }
                    }
                    val moreDesc = stringResource(R.string.action_more)

                    if (directories.isEmpty() && audioItems.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(
                                    start = 32.dp,
                                    top = 16.dp,
                                    end = 32.dp,
                                    bottom = bottomPadding + 48.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(52.dp),
                            )
                            Text(
                                text = stringResource(R.string.webdav_empty_folder),
                                style = typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    } else {
                        LazyColumn(
                            contentPadding = paneContentPadding(
                                baseHorizontal = layout.horizontalPadding,
                                bottom = bottomPadding
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            if (audioFiles.isNotEmpty()) {
                                item(key = "webdav_folder_actions", contentType = "actions") {
                                    Row(
                                        modifier = Modifier
                                            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
                                            .fillMaxWidth()
                                            .padding(bottom = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        FilledTonalButton(
                                            onClick = {
                                                viewModel.playWebDavFolder(account, audioFiles, folderLabel, shuffled = false)
                                            },
                                            modifier = Modifier.weight(1f),
                                            shape = WEBDAV_BUTTON_SHAPE
                                        ) {
                                            Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.action_play_all), maxLines = 1)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                viewModel.playWebDavFolder(account, audioFiles, folderLabel, shuffled = true)
                                            },
                                            modifier = Modifier.weight(1f),
                                            shape = WEBDAV_BUTTON_SHAPE
                                        ) {
                                            Icon(Icons.Default.Shuffle, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.action_shuffle), maxLines = 1)
                                        }
                                    }
                                }
                            }

                            items(
                                items = directories,
                                key = { "wdir_${it.remotePath}" },
                                contentType = { "dir" }
                            ) { dir ->
                                val isDirScanned = normalizedScanFolders.contains(dir.remotePath)
                                val onDirClick = remember(dir.remotePath) { { currentPath = dir.remotePath } }
                                WebDavDirectoryRow(
                                    dir = dir,
                                    isDirScanned = isDirScanned,
                                    maxRowWidth = maxRowWidth,
                                    onClick = onDirClick,
                                )
                            }

                            items(
                                items = audioItems,
                                key = { "waudio_${it.entry.remotePath}" },
                                contentType = { "audio" }
                            ) { audioItem ->
                                val fileEntry = audioItem.entry
                                val songId = audioItem.songId
                                val isCurrent = currentSong?.id == songId
                                val activeCurrentSong = if (isCurrent) currentSong else null
                                val mappedSong = allSongsById[songId]
                                val songObj = remember(fileEntry.remotePath, activeCurrentSong, mappedSong, account) {
                                    activeCurrentSong
                                        ?: mappedSong
                                        ?: viewModel.buildWebDavSongForBrowse(account, fileEntry)
                                }
                                val onTrackClick = remember(account, fileEntry, audioFiles, folderLabel, viewModel) {
                                    { viewModel.playWebDavTrack(account, fileEntry, audioFiles, folderLabel) }
                                }
                                WebDavAudioRow(
                                    account = account,
                                    fileEntry = fileEntry,
                                    songObj = songObj,
                                    isCurrent = isCurrent,
                                    isCurrentPlaying = isCurrent && isPlaying,
                                    maxRowWidth = maxRowWidth,
                                    moreContentDescription = moreDesc,
                                    viewModel = viewModel,
                                    onPlayClick = onTrackClick
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ═══ Row Components ═══

@Composable
private fun WebDavDirectoryRow(
    dir: WebDavEntry,
    isDirScanned: Boolean,
    maxRowWidth: Dp?,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Row(
        modifier = Modifier
            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
            .fillMaxWidth()
            .clip(WEBDAV_CARD_SHAPE)
            .background(colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(WEBDAV_ICON_SHAPE)
                .background(colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Folder,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = dir.name,
                style = typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (isDirScanned) {
                Text(
                    text = stringResource(R.string.webdav_scan_included),
                    style = typography.labelSmall,
                    color = colorScheme.primary
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun WebDavAudioRow(
    account: WebDavAccount,
    fileEntry: WebDavEntry,
    songObj: Song,
    isCurrent: Boolean,
    isCurrentPlaying: Boolean,
    maxRowWidth: Dp?,
    moreContentDescription: String,
    viewModel: MusicViewModel,
    onPlayClick: () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    var showMenu by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .then(if (maxRowWidth != null) Modifier.widthIn(max = maxRowWidth) else Modifier)
            .fillMaxWidth()
            .clip(WEBDAV_CARD_SHAPE)
            .background(
                if (isCurrent) colorScheme.primaryContainer.copy(alpha = 0.55f)
                else colorScheme.surfaceContainerLow
            )
            .clickable(onClick = onPlayClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(WEBDAV_THUMB_SHAPE)
        ) {
            AlbumArtImage(
                song = songObj,
                icon = Icons.Outlined.AudioFile,
                bucket = ArtResolutionBucket.THUMBNAIL,
                shape = RectangleShape,
                modifier = Modifier.fillMaxSize()
            )
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    QueueEqualizerIndicator(
                        isPlaying = isCurrentPlaying,
                        barColor = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = fileEntry.name,
                style = typography.bodyMedium,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                color = if (isCurrent) colorScheme.primary else colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val extLabel = remember(fileEntry.name) {
                    fileEntry.name.substringAfterLast('.', "").uppercase(Locale.ROOT)
                }
                if (extLabel.isNotBlank()) {
                    Text(
                        text = extLabel,
                        style = typography.labelSmall,
                        color = colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (fileEntry.sizeBytes > 0L) {
                    Text(
                        text = "• ${formatFileSizeCompact(fileEntry.sizeBytes)}",
                        style = typography.labelSmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Box {
            IconButton(onClick = { showMenu = true }) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = moreContentDescription,
                    tint = colorScheme.onSurfaceVariant
                )
            }
            FastDropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false }
            ) {
                FastDropdownMenuItem(
                    text = { Text(stringResource(R.string.song_action_play_now)) },
                    leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                    onClick = {
                        showMenu = false
                        onPlayClick()
                    }
                )
                FastDropdownMenuItem(
                    text = { Text(stringResource(R.string.song_action_play_next)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) },
                    onClick = {
                        showMenu = false
                        viewModel.playWebDavEntryNext(account, fileEntry)
                        Toast.makeText(context, context.getString(R.string.toast_added_play_next), Toast.LENGTH_SHORT).show()
                    }
                )
                FastDropdownMenuItem(
                    text = { Text(stringResource(R.string.song_action_add_queue)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAddCheck, null) },
                    onClick = {
                        showMenu = false
                        viewModel.addWebDavEntryToQueue(account, fileEntry)
                        Toast.makeText(context, context.getString(R.string.toast_added_queue), Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }
}

// ═══ Skeleton, Error & Helpers ═══

private fun sortAndWrapWebDavEntries(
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
private fun WebDavSkeletonList(
    horizontalPadding: Dp,
    bottomPadding: Dp,
    maxContentWidth: Dp?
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
                repeatMode = RepeatMode.Reverse
            ),
            label = "skeleton_alpha"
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
            .padding(pad)
    ) {
        repeat(7) {
            Box(
                modifier = Modifier
                    .then(if (maxContentWidth != null) Modifier.widthIn(max = maxContentWidth) else Modifier)
                    .fillMaxWidth()
                    .height(64.dp)
                    .graphicsLayer {
                        // Solid rounded card with no children: modulate alpha directly without an offscreen buffer
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        alpha = alphaState?.value ?: 0.55f
                    }
                    .clip(WEBDAV_CARD_SHAPE)
                    .background(cardColor)
            )
        }
    }
}

@Composable
private fun WebDavErrorStateCard(
    kind: WebDavErrorKind,
    detail: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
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
    Box(
        modifier = modifier
            .widthIn(max = 420.dp)
            .clip(WEBDAV_ERROR_CARD_SHAPE)
            .background(colorScheme.errorContainer.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudOff,
                contentDescription = null,
                tint = colorScheme.error,
                modifier = Modifier.size(36.dp)
            )
            Text(
                text = msg,
                style = typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            if (detail.isNotBlank()) {
                Text(
                    text = detail,
                    style = typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = onRetry,
                shape = WEBDAV_RETRY_BTN_SHAPE
            ) {
                Icon(Icons.Default.Refresh, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.webdav_retry))
            }
        }
    }
}


