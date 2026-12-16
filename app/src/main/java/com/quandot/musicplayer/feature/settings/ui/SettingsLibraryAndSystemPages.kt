/**
 * SettingsLibraryAndSystemPages — Lyrics, Library, Debug Logs, and Backup/Restore settings sub-pages.
 *
 * @remarks
 * Each sub-page scopes its own `StateFlow` subscriptions, folder/document launchers, and modal
 * dialogs so root [SettingsScreen] stays completely free of inactive observers and SAF launchers.
 *
 * @see SettingsScreen
 * @see AppLogManager
 */
package com.quandot.musicplayer.feature.settings.ui

// External SDK / Jetpack / third-party libraries
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.outlined.AvTimer
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.common.BackupErrorKind
import com.quandot.musicplayer.core.common.BackupFormatException
import com.quandot.musicplayer.core.common.LibraryScanMode
import com.quandot.musicplayer.core.common.PermissionHelper
import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.audio.mergeCustomScanFolderEntries
import com.quandot.musicplayer.core.audio.resolveDocumentTreeToFilePath
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.LibraryScanState
import com.quandot.musicplayer.core.model.TranslationProviderMode
import com.quandot.musicplayer.core.designsystem.theme.AdaptiveLayoutInfo
import com.quandot.musicplayer.feature.settings.ui.components.formatLogSize
import com.quandot.musicplayer.feature.settings.ui.components.LyricsDelaySeekbarRow
import com.quandot.musicplayer.feature.settings.ui.components.SettingsActionRow
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSectionCard
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedCard
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedPill
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSwitchRow

// ═══ Constants & Shapes ═══
private const val LYRICS_FONT_SMALL = "small"
private const val LYRICS_FONT_MEDIUM = "medium"
private const val LYRICS_FONT_LARGE = "large"
private const val LYRICS_ALIGN_LEFT = "left"
private const val LYRICS_ALIGN_CENTER = "center"

private const val DEFAULT_MIN_DURATION_SEC = 10
private val DURATION_FILTER_OPTIONS_SEC = listOf(0, 10, 15, 30, 60)

private const val MIME_TYPE_TEXT_PLAIN = "text/plain"
private const val MIME_TYPE_JSON = "application/json"

private const val CONTENT_TYPE_SECTION_CARD = "settings_section_card"
private const val CONTENT_TYPE_LYRICS_DELAY = "lyrics_delay_card"

private val DIALOG_SHAPE = RoundedCornerShape(28.dp)
private val DIALOG_ACTION_SHAPE = RoundedCornerShape(16.dp)
private val DIALOG_ITEM_SHAPE = RoundedCornerShape(14.dp)

// ═══ Lyrics Sub-Page ═══

@Composable
internal fun LyricsSubPageContent(
    viewModel: MusicViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    onOpenLyricsProviders: () -> Unit,
    onOpenTranslationProviders: () -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "lyrics_settings_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            LyricsDisplaySettingsCard(viewModel = viewModel)
        }
        item(key = "lyrics_delay_card", contentType = CONTENT_TYPE_LYRICS_DELAY) {
            LyricsDelaySettingsCard(viewModel = viewModel)
        }
        item(key = "lyrics_enhancement_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            LyricsEnhancementSettingsCard(
                viewModel = viewModel,
                onOpenTranslationProviders = onOpenTranslationProviders,
            )
        }
        item(key = "lyrics_online_cache_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            LyricsOnlineCacheCard(
                viewModel = viewModel,
                onOpenLyricsProviders = onOpenLyricsProviders,
            )
        }
    }
}

@Composable
private fun LyricsEnhancementSettingsCard(
    viewModel: MusicViewModel,
    onOpenTranslationProviders: () -> Unit,
) {
    val config by viewModel.lyricsEnhancementConfig.collectAsStateWithLifecycle()
    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(
        icon = Icons.Outlined.Translate,
        title = stringResource(R.string.settings_lyrics_enhance_section_title),
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_auto_translit_title),
            subtitle = stringResource(R.string.settings_lyrics_auto_translit_desc),
            checked = config.autoTransliterate,
            onCheckedChange = { viewModel.setLyricsAutoTransliterate(it) },
        )

        if (config.autoTransliterate) {
            HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))
            SettingsSwitchRow(
                icon = null,
                title = stringResource(R.string.settings_lyrics_pinyin_tones_title),
                subtitle = stringResource(R.string.settings_lyrics_pinyin_tones_desc),
                checked = config.keepPinyinDiacritics,
                onCheckedChange = { viewModel.setLyricsKeepPinyinDiacritics(it) },
            )
        }

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_auto_translate_title),
            subtitle = stringResource(R.string.settings_lyrics_auto_translate_desc),
            checked = config.autoTranslate,
            onCheckedChange = { viewModel.setLyricsAutoTranslate(it) },
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        val langSummary = config.targetLanguage.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT)
            ?: stringResource(R.string.settings_lyrics_lang_auto)
        val providerSummary = if (config.providerMode == TranslationProviderMode.BYOK) {
            "BYOK · $langSummary"
        } else {
            "${stringResource(R.string.settings_lyrics_provider_free)} · $langSummary"
        }

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.translation_providers_title),
            subtitle = providerSummary,
            trailingContent = {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
            onClick = onOpenTranslationProviders,
        )
    }
}

@Composable
private fun LyricsDisplaySettingsCard(viewModel: MusicViewModel) {
    val lyricsFontSize by viewModel.lyricsFontSize.collectAsStateWithLifecycle()
    val lyricsAlignment by viewModel.lyricsAlignment.collectAsStateWithLifecycle()
    val lyricsAutoScroll by viewModel.lyricsAutoScroll.collectAsStateWithLifecycle()
    val lyricsAutoOpenLandscape by viewModel.lyricsAutoOpenLandscape.collectAsStateWithLifecycle()
    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(
        icon = Icons.AutoMirrored.Filled.Article,
        title = stringResource(R.string.settings_lyrics_title),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = stringResource(R.string.settings_lyrics_font_size_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        SettingsSegmentedPill(
            options = listOf(
                stringResource(R.string.settings_lyrics_size_small),
                stringResource(R.string.settings_lyrics_size_medium),
                stringResource(R.string.settings_lyrics_size_large),
            ),
            selectedIndex = when (lyricsFontSize) {
                LYRICS_FONT_SMALL -> 0
                LYRICS_FONT_LARGE -> 2
                else -> 1
            },
            onSelect = { idx ->
                val mode = when (idx) {
                    0 -> LYRICS_FONT_SMALL
                    2 -> LYRICS_FONT_LARGE
                    else -> LYRICS_FONT_MEDIUM
                }
                viewModel.setLyricsFontSize(mode)
            },
        )

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = stringResource(R.string.settings_lyrics_align_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        SettingsSegmentedPill(
            options = listOf(
                stringResource(R.string.settings_lyrics_align_left),
                stringResource(R.string.settings_lyrics_align_center),
            ),
            selectedIndex = if (lyricsAlignment == LYRICS_ALIGN_CENTER) 1 else 0,
            onSelect = { idx ->
                viewModel.setLyricsAlignment(
                    if (idx == 1) LYRICS_ALIGN_CENTER else LYRICS_ALIGN_LEFT,
                )
            },
        )

        Spacer(modifier = Modifier.height(8.dp))

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 4.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_autoscroll_title),
            subtitle = stringResource(R.string.settings_lyrics_autoscroll_desc),
            checked = lyricsAutoScroll,
            onCheckedChange = { viewModel.setLyricsAutoScroll(it) },
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_auto_open_landscape_title),
            subtitle = stringResource(R.string.settings_lyrics_auto_open_landscape_desc),
            checked = lyricsAutoOpenLandscape,
            onCheckedChange = { viewModel.setLyricsAutoOpenLandscape(it) },
        )
    }
}

@Composable
private fun LyricsDelaySettingsCard(viewModel: MusicViewModel) {
    val delayNormalMs by viewModel.lyricsDelayNormalMs.collectAsStateWithLifecycle()
    val delayBluetoothMs by viewModel.lyricsDelayBluetoothMs.collectAsStateWithLifecycle()
    val delayBitPerfectMs by viewModel.lyricsDelayBitPerfectMs.collectAsStateWithLifecycle()
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(
        icon = Icons.Outlined.AvTimer,
        title = stringResource(R.string.settings_lyrics_delay_section_title),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        LyricsDelaySeekbarRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_delay_normal_title),
            delayMs = delayNormalMs,
            onDelayChange = { viewModel.setLyricsDelayNormalMs(it) },
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 8.dp),
        )

        LyricsDelaySeekbarRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_delay_bt_title),
            delayMs = delayBluetoothMs,
            onDelayChange = { viewModel.setLyricsDelayBluetoothMs(it) },
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 8.dp),
        )

        LyricsDelaySeekbarRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_delay_bp_title),
            delayMs = delayBitPerfectMs,
            onDelayChange = { viewModel.setLyricsDelayBitPerfectMs(it) },
        )
    }
}

@Composable
private fun LyricsOnlineCacheCard(
    viewModel: MusicViewModel,
    onOpenLyricsProviders: () -> Unit,
) {
    val context = LocalContext.current
    val lyricsAutoDownload by viewModel.lyricsAutoDownload.collectAsStateWithLifecycle()
    val lyricsPreferOnline by viewModel.lyricsPreferOnline.collectAsStateWithLifecycle()
    val lyricsWifiOnly by viewModel.lyricsWifiOnly.collectAsStateWithLifecycle()
    val lyricsProviders by viewModel.lyricsProviders.collectAsStateWithLifecycle()
    val lyricsCacheSizeFormatted by viewModel.lyricsCacheSizeFormatted.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refreshLyricsCacheSize()
    }

    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(
        icon = Icons.Outlined.CloudDownload,
        title = stringResource(R.string.settings_lyrics_online_section_title),
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_auto_download_title),
            subtitle = stringResource(R.string.settings_lyrics_auto_download_desc),
            checked = lyricsAutoDownload,
            onCheckedChange = { viewModel.setLyricsAutoDownload(it) },
        )

        if (lyricsAutoDownload) {
            HorizontalDivider(
                color = dividerColor,
                modifier = Modifier.padding(vertical = 2.dp),
            )

            SettingsSwitchRow(
                icon = null,
                title = stringResource(R.string.settings_lyrics_prefer_online_title),
                subtitle = stringResource(R.string.settings_lyrics_prefer_online_desc),
                checked = lyricsPreferOnline,
                onCheckedChange = { viewModel.setLyricsPreferOnline(it) },
            )
        }

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_wifi_only_title),
            subtitle = stringResource(R.string.settings_lyrics_wifi_only_desc),
            checked = lyricsWifiOnly,
            enabled = lyricsAutoDownload,
            onCheckedChange = { viewModel.setLyricsWifiOnly(it) },
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        val activeProviderNames = remember(lyricsProviders) {
            lyricsProviders.filter { it.enabled }.joinToString(", ") { it.name }
        }
        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_providers_title),
            subtitle = if (activeProviderNames.isBlank()) {
                stringResource(R.string.settings_lyrics_providers_desc_none)
            } else {
                stringResource(R.string.settings_lyrics_providers_desc_active, activeProviderNames)
            },
            trailingContent = {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
            onClick = onOpenLyricsProviders,
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_clear_cache_title),
            subtitle = stringResource(
                R.string.settings_lyrics_clear_cache_desc,
                lyricsCacheSizeFormatted,
            ),
            iconTint = colorScheme.error,
            titleColor = colorScheme.error,
            onClick = {
                viewModel.clearLyricsCache()
                Toast.makeText(
                    context,
                    context.getString(R.string.toast_lyrics_cache_cleared),
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }
}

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
            entryDisplayName = { entry ->
                PermissionHelper.resolveSafFolderDisplayName(context, entry)
            },
            onAddClick = { runCatching { pickScanFolderLauncher.launch(null) } },
            onRemoveEntry = { viewModel.removeCustomScanFolder(it) },
            onDismiss = { showScanFoldersDialog = false },
        )
    }
}

@Composable
private fun LibraryStorageCard(viewModel: MusicViewModel) {
    val allSongs by viewModel.allSongs.collectAsStateWithLifecycle()
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val colorScheme = MaterialTheme.colorScheme

    SettingsSectionCard(
        icon = Icons.Outlined.Storage,
        title = stringResource(R.string.settings_library_title),
    ) {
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
            } else null,
            onClick = { viewModel.loadMusic(forceRescan = true) },
        )
    }
}

@Composable
private fun ShortAudioFilterCard(viewModel: MusicViewModel) {
    val minAudioDurationSec by viewModel.minAudioDurationSec.collectAsStateWithLifecycle()
    val selectedIdx = DURATION_FILTER_OPTIONS_SEC.indexOf(minAudioDurationSec).takeIf { it >= 0 } ?: 1

    SettingsSegmentedCard(
        icon = Icons.Outlined.FilterAlt,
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
private fun LibraryFoldersCard(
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

    SettingsSectionCard(
        icon = Icons.Outlined.Folder,
        title = stringResource(R.string.settings_folders_title),
    ) {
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
            HorizontalDivider(
                color = dividerColor,
                modifier = Modifier.padding(vertical = 2.dp),
            )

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

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 2.dp),
        )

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
private fun FolderListManagementDialog(
    title: String,
    addButtonLabel: String,
    emptyLabel: String,
    entries: List<String>,
    entryDisplayName: (String) -> String,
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
        title = {
            Text(
                text = title,
                fontWeight = FontWeight.Bold,
            )
        },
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
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 260.dp),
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
                                    Text(
                                        text = entryDisplayName(entry),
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
    val coroutineScope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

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
                Toast.makeText(context, context.getString(R.string.toast_logs_saved), Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                PDLog.e(PDLog.UI, "LOG_SAVE_ERR", "err=${t.message}", t)
                Toast.makeText(
                    context,
                    context.getString(R.string.toast_logs_error, t.message ?: "error"),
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
                val chooser = Intent.createChooser(
                    shareIntent,
                    context.getString(R.string.share_log_chooser_title),
                )
                context.startActivity(chooser)
            } catch (t: Throwable) {
                PDLog.e(PDLog.UI, "LOG_SHARE_ERR", "err=${t.message}", t)
                Toast.makeText(
                    context,
                    context.getString(R.string.toast_logs_error, t.message ?: "error"),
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
                context.getString(R.string.toast_logs_error, t.message ?: "error"),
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
                            context.getString(R.string.toast_logs_cleared),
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
                Text(
                    text = preview,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 100.dp, max = if (layout.isShortLandscape) 170.dp else 380.dp)
                        .clip(DIALOG_ACTION_SHAPE)
                        .background(colorScheme.surface)
                        .verticalScroll(vScroll)
                        .horizontalScroll(hScroll)
                        .padding(12.dp),
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(preview))
                            Toast.makeText(
                                context,
                                context.getString(R.string.toast_logs_copied),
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
private fun DebugLogsCard(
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

    SettingsSectionCard(
        icon = Icons.Outlined.BugReport,
        title = stringResource(R.string.settings_logs_title),
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_logs_toggle_title),
            subtitle = pluralStringResource(
                if (debugLogStats.enabled) {
                    R.plurals.settings_logs_toggle_desc_on
                } else {
                    R.plurals.settings_logs_toggle_desc_off
                },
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

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_logs_preview_title),
            subtitle = stringResource(R.string.settings_logs_preview_desc),
            onClick = onPreviewLogs,
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_logs_share_title),
            subtitle = stringResource(R.string.settings_logs_share_desc),
            enabled = !isExportingLogs,
            trailingContent = if (isExportingLogs) {
                { ExpressiveLoadingIndicator(modifier = Modifier.size(22.dp)) }
            } else null,
            onClick = onShareLogs,
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_logs_save_title),
            subtitle = stringResource(R.string.settings_logs_save_desc),
            enabled = !isExportingLogs,
            onClick = onSaveLogs,
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 2.dp),
        )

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
    val coroutineScope = rememberCoroutineScope()
    var isProcessingBackup by remember { mutableStateOf(false) }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(MIME_TYPE_JSON),
    ) { targetUri ->
        if (targetUri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            isProcessingBackup = true
            try {
                val backupJson = viewModel.buildBackupJsonString()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(targetUri)?.use { out ->
                        out.write(backupJson.toByteArray(Charsets.UTF_8))
                    } ?: error("Cannot open output stream")
                }
                Toast.makeText(context, context.getString(R.string.toast_backup_saved), Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                PDLog.e(PDLog.UI, "BACKUP_CREATE_ERR", "err=${t.message}", t)
                Toast.makeText(
                    context,
                    context.getString(R.string.toast_backup_error, t.message ?: "error"),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                isProcessingBackup = false
            }
        }
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { sourceUri ->
        if (sourceUri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            isProcessingBackup = true
            try {
                val jsonContent = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(sourceUri)?.use { input ->
                        input.bufferedReader(Charsets.UTF_8).readText()
                    } ?: error("Cannot open input stream")
                }
                val result = viewModel.restoreFromBackupDetailed(jsonContent)
                val playlistsText = context.resources.getQuantityString(
                    R.plurals.playlist_count,
                    result.playlistsCount,
                    result.playlistsCount,
                )
                val favoritesText = context.resources.getQuantityString(
                    R.plurals.favorite_count,
                    result.favoritesCount,
                    result.favoritesCount,
                )
                val message = if (result.webDavAccountsCount > 0) {
                    val webDavText = context.resources.getQuantityString(
                        R.plurals.webdav_account_count,
                        result.webDavAccountsCount,
                        result.webDavAccountsCount,
                    )
                    context.getString(
                        R.string.toast_backup_restored_with_webdav,
                        playlistsText,
                        favoritesText,
                        webDavText,
                    )
                } else {
                    context.getString(R.string.toast_backup_restored, playlistsText, favoritesText)
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            } catch (err: BackupFormatException) {
                PDLog.e(PDLog.UI, "BACKUP_RESTORE_FORMAT_ERR", "kind=${err.kind} err=${err.message}", err)
                val msg = when (err.kind) {
                    BackupErrorKind.EMPTY_FILE -> context.getString(R.string.toast_backup_error_empty)
                    BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED -> context.getString(R.string.toast_backup_error_corrupt)
                    BackupErrorKind.INVALID_FORMAT,
                    BackupErrorKind.UNSUPPORTED_VERSION -> context.getString(R.string.toast_backup_error_invalid)
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            } catch (t: Throwable) {
                PDLog.e(PDLog.UI, "BACKUP_RESTORE_ERR", "err=${t.message}", t)
                Toast.makeText(
                    context,
                    context.getString(R.string.toast_backup_error, t.message ?: "error"),
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                isProcessingBackup = false
            }
        }
    }

    val launchCreateBackup: () -> Unit = {
        try {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            createBackupLauncher.launch("PlayDepth_Backup_$stamp.json")
        } catch (t: Throwable) {
            PDLog.e(PDLog.UI, "BACKUP_PICKER_ERR", "mode=create err=${t.message}", t)
            Toast.makeText(
                context,
                context.getString(R.string.toast_backup_error, t.message ?: "error"),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    val launchRestoreBackup: () -> Unit = {
        try {
            restoreBackupLauncher.launch(arrayOf(MIME_TYPE_JSON, "*/*"))
        } catch (t: Throwable) {
            PDLog.e(PDLog.UI, "BACKUP_PICKER_ERR", "mode=restore err=${t.message}", t)
            Toast.makeText(
                context,
                context.getString(R.string.toast_backup_error, t.message ?: "error"),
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
            SettingsSectionCard(
                icon = Icons.Outlined.SettingsBackupRestore,
                title = stringResource(R.string.settings_backup_section_title),
            ) {
                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(R.string.settings_backup_info),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )

                SettingsActionRow(
                    icon = null,
                    title = stringResource(R.string.settings_backup_create_title),
                    enabled = !isProcessingBackup,
                    trailingContent = if (isProcessingBackup) {
                        { ExpressiveLoadingIndicator(modifier = Modifier.size(22.dp)) }
                    } else null,
                    onClick = launchCreateBackup,
                )

                HorizontalDivider(
                    color = colorScheme.outlineVariant.copy(alpha = 0.28f),
                    modifier = Modifier.padding(vertical = 2.dp),
                )

                SettingsActionRow(
                    icon = null,
                    title = stringResource(R.string.settings_backup_restore_title),
                    enabled = !isProcessingBackup,
                    onClick = launchRestoreBackup,
                )
            }
        }
    }
}
