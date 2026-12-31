/** SettingsLibraryAndSystemPages — Library scan, Debug Logs, and Backup/Restore settings sub-pages. */
package com.quandot.musicplayer.feature.settings.ui

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.audio.mergeCustomScanFolderEntries
import com.quandot.musicplayer.core.audio.resolveDocumentTreeToFilePath
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.LibraryScanMode
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PermissionHelper
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.Material3SystemScrollbar
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.components.rememberIsScrollable
import com.quandot.musicplayer.core.designsystem.theme.AdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.LibraryScanState
import com.quandot.musicplayer.feature.settings.ui.components.SettingsActionRow
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSectionCard
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedCard
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedPill
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSwitchRow
import com.quandot.musicplayer.feature.settings.ui.components.formatLogSize

// ═══ Constants & Shapes ═══
internal const val DEFAULT_MIN_DURATION_SEC = 10

internal val DURATION_FILTER_OPTIONS_SEC = listOf(0, 10, 15, 30, 60)

internal const val MIME_TYPE_TEXT_PLAIN = "text/plain"

internal const val MIME_TYPE_BACKUP = "application/x-playdepth-backup"

internal const val MIME_TYPE_JSON = "application/json"

internal const val MIME_TYPE_OCTET_STREAM = "application/octet-stream"

internal const val CONTENT_TYPE_SECTION_CARD = "settings_section_card"

internal val DIALOG_SHAPE = RoundedCornerShape(28.dp)

internal val DIALOG_ACTION_SHAPE = RoundedCornerShape(16.dp)

internal val DIALOG_ITEM_SHAPE = RoundedCornerShape(14.dp)

// ═══ Library Sub-Page ═══
@Composable
internal fun LibrarySubPageContent(
    viewModel: MusicViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    onOpenWebDav: () -> Unit,
) {
    val context = LocalContext.current
    var showScanFoldersDialog by remember { mutableStateOf(false) }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        if (PermissionHelper.hasAudioReadPermission(context)) {
            viewModel.setLibraryScanMode(LibraryScanMode.DEFAULT_MEDIASTORE)
        }
    }

    val pickScanFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }.recoverCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val resolvedPath = resolveDocumentTreeToFilePath(treeUri)
        viewModel.addCustomScanFolder(folderPath = resolvedPath, safTreeUri = treeUri)
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "library_storage_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            LibraryStorageCard(viewModel = viewModel)
        }
        item(key = "short_audio_filter_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            ShortAudioFilterCard(viewModel = viewModel)
        }
        item(key = "library_folders_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            LibraryFoldersCard(
                viewModel = viewModel,
                onSelectScanMode = { mode ->
                    when (mode) {
                        LibraryScanMode.DEFAULT_MEDIASTORE -> {
                            if (PermissionHelper.hasAudioReadPermission(context)) {
                                viewModel.setLibraryScanMode(mode)
                            } else {
                                val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
                                } else {
                                    PermissionHelper.legacyStoragePermissions()
                                }
                                audioPermissionLauncher.launch(perms)
                            }
                        }
                        LibraryScanMode.FOLDER_SAF -> {
                            viewModel.setLibraryScanMode(mode)
                            if (viewModel.safScanUris.value.isEmpty()) {
                                showScanFoldersDialog = true
                            }
                        }
                    }
                },
                onOpenScanFolders = { showScanFoldersDialog = true },
                onOpenWebDav = onOpenWebDav,
            )
        }
    }

    if (showScanFoldersDialog) {
        val customScanFolders by viewModel.customScanFolders.collectAsStateWithLifecycle()
        val safScanUris by viewModel.safScanUris.collectAsStateWithLifecycle()
        val sortedFolders = remember(customScanFolders, safScanUris) {
            mergeCustomScanFolderEntries(customScanFolders, safScanUris)
        }
        FolderListManagementDialog(
            title = stringResource(R.string.settings_scan_folders_title),
            addButtonLabel = stringResource(R.string.settings_scan_folders_add),
            emptyLabel = stringResource(R.string.settings_scan_folders_empty),
            entries = sortedFolders,
            entryDisplayName = { entry -> PermissionHelper.resolveSafFolderFallbackName(context, entry) },
            entryDisplayNameAsync = { entry -> PermissionHelper.resolveSafFolderDisplayNameAsync(context, entry) },
            onAddClick = { runCatching { pickScanFolderLauncher.launch(null) } },
            onRemoveEntry = { viewModel.removeCustomScanFolder(it) },
            onDismiss = { showScanFoldersDialog = false },
        )
    }
}

@Composable
internal fun LibraryStorageCard(viewModel: MusicViewModel) {
    val allSongs by viewModel.allSongs.collectAsStateWithLifecycle()
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val colorScheme = MaterialTheme.colorScheme

    SettingsSectionCard(title = stringResource(R.string.settings_library_title)) {
        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = stringResource(
                R.string.settings_library_stats,
                pluralStringResource(R.plurals.song_count, allSongs.size, allSongs.size),
                pluralStringResource(R.plurals.album_count, albums.size, albums.size),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )

        val rescanSubtitle = when (val state = scanState) {
            is LibraryScanState.Scanning -> when {
                state.totalCount > 0 && state.currentFolder.isNotBlank() -> stringResource(
                    R.string.settings_rescan_progress_folder,
                    state.scannedCount,
                    state.totalCount,
                    state.currentFolder,
                )
                state.totalCount > 0 -> pluralStringResource(
                    R.plurals.settings_rescan_progress,
                    state.totalCount,
                    state.scannedCount,
                    state.totalCount,
                )
                else -> stringResource(R.string.settings_rescan_scanning)
            }
            is LibraryScanState.Completed, LibraryScanState.Idle -> if (isScanning) {
                stringResource(R.string.settings_rescan_scanning)
            } else {
                stringResource(R.string.settings_rescan_desc)
            }
        }

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_rescan_title),
            subtitle = rescanSubtitle,
            enabled = !isScanning,
            trailingContent = if (isScanning) {
                {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ExpressiveLoadingIndicator(modifier = Modifier.size(22.dp))
                        IconButton(
                            onClick = { viewModel.cancelLibraryScan() },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.settings_rescan_cancel),
                                tint = colorScheme.error,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            } else {
                null
            },
            onClick = { viewModel.loadMusic(forceRescan = true) },
        )
    }
}

@Composable
internal fun ShortAudioFilterCard(viewModel: MusicViewModel) {
    val minAudioDurationSec by viewModel.minAudioDurationSec.collectAsStateWithLifecycle()
    val selectedIdx = DURATION_FILTER_OPTIONS_SEC.indexOf(minAudioDurationSec).takeIf { it >= 0 } ?: 1

    SettingsSegmentedCard(
        title = stringResource(R.string.settings_short_filter_title),
        options = listOf(
            stringResource(R.string.settings_filter_0s),
            stringResource(R.string.settings_filter_10s),
            stringResource(R.string.settings_filter_15s),
            stringResource(R.string.settings_filter_30s),
            stringResource(R.string.settings_filter_60s),
        ),
        selectedIndex = selectedIdx,
        onSelect = { idx ->
            val sec = DURATION_FILTER_OPTIONS_SEC.getOrElse(idx) { DEFAULT_MIN_DURATION_SEC }
            viewModel.setMinAudioDurationSec(sec)
        },
    )
}

@Composable
internal fun LibraryFoldersCard(
    viewModel: MusicViewModel,
    onSelectScanMode: (LibraryScanMode) -> Unit,
    onOpenScanFolders: () -> Unit,
    onOpenWebDav: () -> Unit,
) {
    val scanMode by viewModel.libraryScanMode.collectAsStateWithLifecycle()
    val customScanFolders by viewModel.customScanFolders.collectAsStateWithLifecycle()
    val safScanUris by viewModel.safScanUris.collectAsStateWithLifecycle()
    val webDavAccounts by viewModel.webDavAccounts.collectAsStateWithLifecycle()

    val selectedFolderCount = remember(customScanFolders, safScanUris) {
        mergeCustomScanFolderEntries(customScanFolders, safScanUris).size
    }
    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)
    val selectedModeIndex = if (scanMode == LibraryScanMode.FOLDER_SAF) 0 else 1

    SettingsSectionCard(title = stringResource(R.string.settings_folders_title)) {
        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = stringResource(R.string.settings_scan_mode_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))

        SettingsSegmentedPill(
            options = listOf(
                stringResource(R.string.welcome_scan_mode_folder_title),
                stringResource(R.string.welcome_scan_mode_default_title),
            ),
            selectedIndex = selectedModeIndex,
            onSelect = { idx ->
                onSelectScanMode(
                    if (idx == 0) LibraryScanMode.FOLDER_SAF else LibraryScanMode.DEFAULT_MEDIASTORE,
                )
            },
        )
        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = if (scanMode == LibraryScanMode.FOLDER_SAF) {
                stringResource(R.string.settings_scan_mode_folder_desc)
            } else {
                stringResource(R.string.settings_scan_mode_default_desc)
            },
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )

        if (scanMode == LibraryScanMode.FOLDER_SAF) {
            HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))
            SettingsActionRow(
                icon = null,
                title = stringResource(R.string.settings_scan_folders_title),
                subtitle = if (selectedFolderCount == 0) {
                    stringResource(R.string.settings_scan_folders_desc_none)
                } else {
                    pluralStringResource(
                        R.plurals.settings_scan_folders_desc_count,
                        selectedFolderCount,
                        selectedFolderCount,
                    )
                },
                trailingContent = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                },
                onClick = onOpenScanFolders,
            )
        }

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.webdav_title),
            subtitle = if (webDavAccounts.isEmpty()) {
                stringResource(R.string.webdav_settings_desc_none)
            } else {
                pluralStringResource(
                    R.plurals.webdav_settings_desc_count,
                    webDavAccounts.size,
                    webDavAccounts.size,
                )
            },
            trailingContent = {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
            onClick = onOpenWebDav,
        )
    }
}

@Composable
internal fun FolderListManagementDialog(
    title: String,
    addButtonLabel: String,
    emptyLabel: String,
    entries: List<String>,
    entryDisplayName: (String) -> String,
    entryDisplayNameAsync: (suspend (String) -> String)? = null,
    onAddClick: () -> Unit,
    onRemoveEntry: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = DIALOG_SHAPE,
        title = { Text(text = title, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DIALOG_ACTION_SHAPE)
                        .background(colorScheme.primaryContainer)
                        .clickable(onClick = onAddClick)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.CreateNewFolder,
                        contentDescription = null,
                        tint = colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = addButtonLabel,
                        style = typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onPrimaryContainer,
                    )
                }

                if (entries.isEmpty()) {
                    Text(
                        text = emptyLabel,
                        style = typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    val folderListState = rememberLazyListState()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 260.dp),
                    ) {
                        val showScrollbar = rememberIsScrollable(folderListState)
                        LazyColumn(
                            state = folderListState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = if (showScrollbar) 16.dp else 0.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(
                                count = entries.size,
                                key = { entries[it] },
                                contentType = { "folder_entry" },
                            ) { index ->
                                val entry = entries[index]
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(DIALOG_ITEM_SHAPE)
                                        .background(colorScheme.surfaceContainer)
                                        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        val resolvedName by produceState(
                                            initialValue = entryDisplayName(entry),
                                            entry,
                                            entryDisplayNameAsync,
                                        ) {
                                            if (entryDisplayNameAsync != null) {
                                                value = entryDisplayNameAsync(entry)
                                            }
                                        }
                                        Text(
                                            text = resolvedName,
                                            style = typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = entry,
                                            style = typography.labelSmall,
                                            color = colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(onClick = { onRemoveEntry(entry) }) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = stringResource(R.string.action_delete),
                                            tint = colorScheme.error,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                        Material3SystemScrollbar(
                            listState = folderListState,
                            alwaysVisible = true,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}

// ═══ Debug Logs Sub-Page ═══
@Composable
internal fun DebugSubPageContent(
    layout: AdaptiveLayoutInfo,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current

    var showClearLogsDialog by remember { mutableStateOf(false) }
    var logPreviewText by remember { mutableStateOf<String?>(null) }
    var isExportingLogs by remember { mutableStateOf(false) }

    val saveLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(MIME_TYPE_TEXT_PLAIN),
    ) { targetUri ->
        if (targetUri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            isExportingLogs = true
            try {
                val report = withContext(AppDispatchers.backgroundWorker) {
                    AppLogManager.buildFullDiagnosticReport(context)
                }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(targetUri)?.use { out ->
                        out.write(report.toByteArray(Charsets.UTF_8))
                    } ?: error("Cannot open output stream")
                }
                Toast.makeText(context, resources.getString(R.string.toast_logs_saved), Toast.LENGTH_SHORT).show()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PDLog.e(PDLog.UI, "LOG_SAVE_ERR", "err=${t.message}", t)
                Toast.makeText(
                    context,
                    resources.getString(R.string.toast_logs_error, t.message ?: "error"),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                isExportingLogs = false
            }
        }
    }

    val shareDebugReport: () -> Unit = {
        coroutineScope.launch {
            isExportingLogs = true
            try {
                val shareIntent = withContext(AppDispatchers.backgroundWorker) {
                    AppLogManager.createShareLogIntent(context)
                }
                context.startActivity(
                    Intent.createChooser(shareIntent, resources.getString(R.string.share_log_chooser_title)),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PDLog.e(PDLog.UI, "LOG_SHARE_ERR", "err=${t.message}", t)
                Toast.makeText(
                    context,
                    resources.getString(R.string.toast_logs_error, t.message ?: "error"),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                isExportingLogs = false
            }
        }
    }

    val launchSaveLogs: () -> Unit = {
        try {
            saveLogLauncher.launch(AppLogManager.defaultExportFileName())
        } catch (t: Throwable) {
            PDLog.e(PDLog.UI, "LOG_PICKER_ERR", "err=${t.message}", t)
            Toast.makeText(
                context,
                resources.getString(R.string.toast_logs_error, t.message ?: "error"),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "debug_logs_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            DebugLogsCard(
                isExportingLogs = isExportingLogs,
                onPreviewLogs = {
                    coroutineScope.launch {
                        val preview = withContext(AppDispatchers.backgroundWorker) {
                            AppLogManager.buildPreviewSummary(context)
                        }
                        logPreviewText = preview
                    }
                },
                onShareLogs = shareDebugReport,
                onSaveLogs = launchSaveLogs,
                onOpenClearLogs = { showClearLogsDialog = true },
            )
        }
    }

    if (showClearLogsDialog) {
        val colorScheme = MaterialTheme.colorScheme
        AlertDialog(
            onDismissRequest = { showClearLogsDialog = false },
            modifier = Modifier.appDialogWidth(),
            properties = APP_DIALOG_PROPERTIES,
            containerColor = colorScheme.surfaceContainerHigh,
            shape = DIALOG_SHAPE,
            title = { Text(stringResource(R.string.dialog_logs_clear_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.dialog_logs_clear_msg)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearLogsDialog = false
                        AppLogManager.clearLogs()
                        Toast.makeText(
                            context,
                            resources.getString(R.string.toast_logs_cleared),
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    shape = APP_DIALOG_BUTTON_SHAPE,
                ) {
                    Text(stringResource(R.string.action_clear), color = colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearLogsDialog = false },
                    shape = APP_DIALOG_BUTTON_SHAPE,
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    logPreviewText?.let { preview ->
        val vScroll = rememberScrollState()
        val hScroll = rememberScrollState()
        val colorScheme = MaterialTheme.colorScheme
        AlertDialog(
            onDismissRequest = { logPreviewText = null },
            modifier = Modifier.appDialogWidth(),
            properties = APP_DIALOG_PROPERTIES,
            containerColor = colorScheme.surfaceContainerHigh,
            shape = DIALOG_SHAPE,
            title = { Text(stringResource(R.string.dialog_logs_preview_title), fontWeight = FontWeight.Bold) },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 100.dp, max = if (layout.isShortLandscape) 170.dp else 380.dp)
                        .clip(DIALOG_ACTION_SHAPE)
                        .background(colorScheme.surface),
                ) {
                    val showScrollbar = rememberIsScrollable(vScroll)
                    Text(
                        text = preview,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(vScroll)
                            .horizontalScroll(hScroll)
                            .padding(
                                start = 12.dp,
                                top = 12.dp,
                                bottom = 12.dp,
                                end = if (showScrollbar) 24.dp else 12.dp,
                            ),
                    )
                    Material3SystemScrollbar(
                        scrollState = vScroll,
                        alwaysVisible = true,
                        modifier = Modifier
                            .matchParentSize()
                            .padding(top = 4.dp, bottom = 4.dp, end = 4.dp),
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            coroutineScope.launch {
                                clipboard.setClipEntry(
                                    ClipData.newPlainText("logs", preview).toClipEntry(),
                                )
                            }
                            Toast.makeText(
                                context,
                                resources.getString(R.string.toast_logs_copied),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        shape = APP_DIALOG_BUTTON_SHAPE,
                    ) {
                        Text(stringResource(R.string.action_copy))
                    }
                    TextButton(
                        onClick = {
                            logPreviewText = null
                            shareDebugReport()
                        },
                        shape = APP_DIALOG_BUTTON_SHAPE,
                    ) {
                        Text(stringResource(R.string.action_share))
                    }
                    TextButton(
                        onClick = { logPreviewText = null },
                        shape = APP_DIALOG_BUTTON_SHAPE,
                    ) {
                        Text(stringResource(R.string.action_close))
                    }
                }
            },
        )
    }
}

@Composable
internal fun DebugLogsCard(
    isExportingLogs: Boolean,
    onPreviewLogs: () -> Unit,
    onShareLogs: () -> Unit,
    onSaveLogs: () -> Unit,
    onOpenClearLogs: () -> Unit,
) {
    val context = LocalContext.current
    val debugLogStats by AppLogManager.stats.collectAsStateWithLifecycle()
    val formattedLogSize = remember(debugLogStats.fileSizeBytes) {
        formatLogSize(debugLogStats.fileSizeBytes)
    }
    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(title = stringResource(R.string.settings_logs_title)) {
        Spacer(modifier = Modifier.height(6.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_logs_toggle_title),
            subtitle = pluralStringResource(
                if (debugLogStats.enabled) R.plurals.settings_logs_toggle_desc_on
                else R.plurals.settings_logs_toggle_desc_off,
                debugLogStats.lineCount,
                debugLogStats.lineCount,
                formattedLogSize,
            ),
            checked = debugLogStats.enabled,
            onCheckedChange = { enabled ->
                AppLogManager.init(context)
                AppLogManager.setEnabled(enabled)
            },
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_logs_preview_title),
            subtitle = stringResource(R.string.settings_logs_preview_desc),
            onClick = onPreviewLogs,
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_logs_share_title),
            subtitle = stringResource(R.string.settings_logs_share_desc),
            enabled = !isExportingLogs,
            trailingContent = if (isExportingLogs) {
                { ExpressiveLoadingIndicator(modifier = Modifier.size(22.dp)) }
            } else {
                null
            },
            onClick = onShareLogs,
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_logs_save_title),
            subtitle = stringResource(R.string.settings_logs_save_desc),
            enabled = !isExportingLogs,
            onClick = onSaveLogs,
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_logs_clear_title),
            subtitle = stringResource(R.string.settings_logs_clear_desc),
            iconTint = colorScheme.error,
            titleColor = colorScheme.error,
            onClick = onOpenClearLogs,
        )
    }
}

// ═══ Backup & Restore Sub-Page ═══
@Composable
internal fun BackupRestoreSubPageContent(
    viewModel: MusicViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val isProcessingBackup by viewModel.isBackupProcessing.collectAsStateWithLifecycle()

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(MIME_TYPE_BACKUP),
    ) { targetUri ->
        if (targetUri != null) viewModel.exportBackupToUri(targetUri)
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { sourceUri ->
        if (sourceUri != null) viewModel.importBackupFromUri(sourceUri)
    }

    val launchBackupPicker: (Boolean, () -> Unit) -> Unit = { isCreate, launch ->
        try {
            launch()
        } catch (t: Throwable) {
            val tag = if (isCreate) "mode=create" else "mode=restore"
            PDLog.e(PDLog.UI, "BACKUP_PICKER_ERR", "$tag err=${t.message}", t)
            Toast.makeText(
                context,
                resources.getString(R.string.toast_backup_error, t.message ?: "error"),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "backup_restore_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            val colorScheme = MaterialTheme.colorScheme
            SettingsSectionCard(title = null) {
                SettingsActionRow(
                    icon = null,
                    title = stringResource(R.string.settings_backup_create_title),
                    enabled = !isProcessingBackup,
                    trailingContent = if (isProcessingBackup) {
                        { ExpressiveLoadingIndicator(modifier = Modifier.size(22.dp)) }
                    } else {
                        null
                    },
                    onClick = {
                        launchBackupPicker(true) {
                            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                            createBackupLauncher.launch("PlayDepth_Backup_$stamp.backup")
                        }
                    },
                )

                HorizontalDivider(
                    color = colorScheme.outlineVariant.copy(alpha = 0.28f),
                    modifier = Modifier.padding(vertical = 2.dp),
                )

                SettingsActionRow(
                    icon = null,
                    title = stringResource(R.string.settings_backup_restore_title),
                    enabled = !isProcessingBackup,
                    onClick = {
                        launchBackupPicker(false) {
                            restoreBackupLauncher.launch(
                                arrayOf(
                                    MIME_TYPE_BACKUP,
                                    MIME_TYPE_JSON,
                                    MIME_TYPE_OCTET_STREAM,
                                    "*/*",
                                ),
                            )
                        }
                    },
                )
            }
        }
    }
}
