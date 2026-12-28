/** WebDavManagementScreen — Cloud Storage (WebDAV) server manager, connection tester & cache settings. */
package com.quandot.musicplayer.feature.settings.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.network.webdav.WEBDAV_CACHE_LIMIT_OPTIONS_MB
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.feature.settings.ui.components.CollapsingSettingsTopAppBar
import com.quandot.musicplayer.feature.settings.ui.components.SettingsNavBarBackground
import com.quandot.musicplayer.feature.settings.ui.components.rememberIsTabletSettingsViewport
import com.quandot.musicplayer.feature.settings.ui.components.rememberSettingsTopAppBarScrollBehavior
import com.quandot.musicplayer.feature.settings.ui.components.rememberUseCompactSettingsHeader
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.components.formatFileSizeCompact

import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.designsystem.theme.LocalHasLeftRail
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedPill
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSwitchRow
import com.quandot.musicplayer.feature.settings.ui.components.WebDavAccountCard
import com.quandot.musicplayer.feature.settings.ui.components.WebDavAccountEditorDialog

// ═══ Constants & Shapes ═══
private const val WIDE_LAYOUT_BREAKPOINT_DP = 820
private const val WIDE_CONTENT_MAX_WIDTH_DP = 900
private val WEBDAV_CARD_SHAPE = RoundedCornerShape(20.dp)
private val WEBDAV_BUTTON_SHAPE = RoundedCornerShape(14.dp)

// ═══ Management Screen ═══
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebDavManagementScreen(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val layout = rememberAdaptiveLayoutInfo()
    val accounts by viewModel.webDavAccounts.collectAsStateWithLifecycle()
    val offlineCacheBytes by viewModel.webDavCacheSizeBytes.collectAsStateWithLifecycle()
    val cacheAutoCleanEnabled by viewModel.webDavCacheAutoCleanEnabled.collectAsStateWithLifecycle()
    val cacheMaxSizeMb by viewModel.webDavCacheMaxSizeMb.collectAsStateWithLifecycle()

    var editingAccount by remember { mutableStateOf<WebDavAccount?>(null) }
    var showAccountEditor by remember { mutableStateOf(false) }
    var accountPendingDelete by remember { mutableStateOf<WebDavAccount?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshWebDavOfflineCacheSize()
    }

    val contentSidePadding = if (layout.screenWidthDp > WIDE_LAYOUT_BREAKPOINT_DP) {
        ((layout.screenWidthDp - WIDE_CONTENT_MAX_WIDTH_DP) / 2).dp.coerceAtLeast(layout.horizontalPadding)
    } else {
        layout.horizontalPadding
    }
    val layoutDir = LocalLayoutDirection.current
    val horizontalSafePad = safeInsets.only(WindowInsetsSides.Horizontal).asPaddingValues()
    val effectiveSafeStart = maxOf(
        safeStart,
        horizontalSafePad.calculateStartPadding(layoutDir) + layout.horizontalPadding,
        contentSidePadding,
    )
    val effectiveSafeEnd = maxOf(
        safeEnd,
        horizontalSafePad.calculateEndPadding(layoutDir) + layout.horizontalPadding,
        contentSidePadding,
    )

    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    ProvideNoRipple {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface),
    ) {
        CompositionLocalProvider(LocalHasLeftRail provides false) {
            val useCompactHeader = rememberUseCompactSettingsHeader()
            val isTabletViewport = rememberIsTabletSettingsViewport()
            val listState = rememberLazyListState()
            val scrollBehavior = rememberSettingsTopAppBarScrollBehavior()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (!useCompactHeader) {
                            Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                        } else {
                            Modifier
                        },
                    ),
            ) {
                CollapsingSettingsTopAppBar(
                    title = stringResource(R.string.webdav_title),
                    safeInsets = safeInsets,
                    scrollBehavior = scrollBehavior,
                    onBackClick = onBackClick,
                    actions = {
                        CircleIconButton(
                            onClick = {
                                editingAccount = null
                                showAccountEditor = true
                            },
                            icon = Icons.Default.Add,
                            contentDescription = stringResource(R.string.webdav_add_server),
                            modifier = Modifier.padding(end = 12.dp),
                        )
                    },
                )

                val accountItemsContent: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
                    if (accounts.isEmpty()) {
                        item(key = "webdav_empty", contentType = "webdav_empty") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(WEBDAV_CARD_SHAPE)
                                    .background(colorScheme.surfaceContainerLow)
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CloudQueue,
                                    contentDescription = null,
                                    tint = colorScheme.primary,
                                    modifier = Modifier.size(44.dp),
                                )
                                Text(
                                    text = stringResource(R.string.webdav_empty_title),
                                    style = typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = stringResource(R.string.webdav_empty_desc),
                                    style = typography.bodySmall,
                                    color = colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                Button(
                                    onClick = {
                                        editingAccount = null
                                        showAccountEditor = true
                                    },
                                    shape = WEBDAV_BUTTON_SHAPE,
                                ) {
                                    Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.webdav_add_server))
                                }
                            }
                        }
                    } else {
                        items(
                            items = accounts,
                            key = { it.id },
                            contentType = { "webdav_account" },
                        ) { account ->
                            WebDavAccountCard(
                                account = account,
                                onEdit = {
                                    editingAccount = account
                                    showAccountEditor = true
                                },
                                onDelete = { accountPendingDelete = account },
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    val useTwoPane = isTabletViewport && (layout.screenWidthDp >= 600)
                    if (useTwoPane) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            LazyColumn(
                                modifier = Modifier
                                    .weight(0.95f)
                                    .fillMaxHeight(),
                                contentPadding = PaddingValues(start = effectiveSafeStart, top = 6.dp, bottom = 28.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                item(key = "webdav_offline_cache_card", contentType = "webdav_offline_cache") {
                                    WebDavOfflineCacheCard(
                                        cacheBytes = offlineCacheBytes,
                                        autoCleanEnabled = cacheAutoCleanEnabled,
                                        maxCacheSizeMb = cacheMaxSizeMb,
                                        onAutoCleanChange = { viewModel.setWebDavCacheAutoCleanEnabled(it) },
                                        onMaxCacheSizeSelect = { viewModel.setWebDavCacheMaxSizeMb(it) },
                                        onClearCache = {
                                            viewModel.clearWebDavOfflineCache()
                                            Toast.makeText(
                                                context,
                                                resources.getString(R.string.webdav_offline_cleared),
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        },
                                    )
                                }
                            }
                            LazyColumn(
                                modifier = Modifier
                                    .weight(1.25f)
                                    .fillMaxHeight(),
                                contentPadding = PaddingValues(end = effectiveSafeEnd, top = 6.dp, bottom = 28.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                content = accountItemsContent,
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = effectiveSafeStart,
                                end = effectiveSafeEnd,
                                top = 6.dp,
                                bottom = 28.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            item(key = "webdav_offline_cache_card", contentType = "webdav_offline_cache") {
                                WebDavOfflineCacheCard(
                                    cacheBytes = offlineCacheBytes,
                                    autoCleanEnabled = cacheAutoCleanEnabled,
                                    maxCacheSizeMb = cacheMaxSizeMb,
                                    onAutoCleanChange = { viewModel.setWebDavCacheAutoCleanEnabled(it) },
                                    onMaxCacheSizeSelect = { viewModel.setWebDavCacheMaxSizeMb(it) },
                                    onClearCache = {
                                        viewModel.clearWebDavOfflineCache()
                                        Toast.makeText(
                                            context,
                                            resources.getString(R.string.webdav_offline_cleared),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    },
                                )
                            }
                            accountItemsContent()
                        }
                    }
                }

                SettingsNavBarBackground()
            }
        }
    }

    if (showAccountEditor) {
        WebDavAccountEditorDialog(
            initial = editingAccount,
            onDismiss = { showAccountEditor = false },
            onLoadPassword = { accountId ->
                viewModel.getWebDavAccountPassword(accountId)
            },
            onTestConnection = { draft, pass, allowFallback ->
                viewModel.testWebDavConnection(draft, pass, allowFallback)
            },
            onSave = { draft, pass ->
                viewModel.saveWebDavAccount(
                    account = draft,
                    password = pass,
                    onError = { err ->
                        Toast.makeText(
                            context,
                            err.localizedMessage ?: resources.getString(R.string.webdav_err_network),
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    onSaved = {
                        showAccountEditor = false
                        Toast.makeText(
                            context,
                            resources.getString(R.string.webdav_saved_toast),
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                )
            },
        )
    }

    accountPendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { accountPendingDelete = null },
            modifier = Modifier.appDialogWidth(),
            properties = APP_DIALOG_PROPERTIES,
            title = { Text(stringResource(R.string.webdav_delete_title)) },
            text = { Text(stringResource(R.string.webdav_delete_confirm, target.alias)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteWebDavAccount(target.id)
                        accountPendingDelete = null
                    },
                    shape = APP_DIALOG_BUTTON_SHAPE,
                ) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { accountPendingDelete = null },
                    shape = APP_DIALOG_BUTTON_SHAPE,
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
    }
}

// ═══ Offline Cache Card ═══
@Composable
private fun WebDavOfflineCacheCard(
    cacheBytes: Long,
    autoCleanEnabled: Boolean,
    maxCacheSizeMb: Int,
    onAutoCleanChange: (Boolean) -> Unit,
    onMaxCacheSizeSelect: (Int) -> Unit,
    onClearCache: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val hasCache = cacheBytes > 0L

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(WEBDAV_CARD_SHAPE)
            .background(colorScheme.surfaceContainerLow)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.webdav_offline_cache_title),
                    style = typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(
                        R.string.webdav_offline_cache_size,
                        formatFileSizeCompact(cacheBytes),
                    ),
                    style = typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onClearCache,
                enabled = hasCache,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = stringResource(R.string.action_clear),
                    tint = if (hasCache) colorScheme.error else colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.webdav_offline_cache_auto_note),
            style = typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
        )

        HorizontalDivider(
            color = colorScheme.outlineVariant.copy(alpha = 0.28f),
            modifier = Modifier.padding(vertical = 8.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.webdav_offline_cache_auto_clean_title),
            subtitle = stringResource(R.string.webdav_offline_cache_auto_clean_desc),
            checked = autoCleanEnabled,
            onCheckedChange = onAutoCleanChange,
        )

        val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
        AnimatedVisibility(
            visible = autoCleanEnabled,
            enter = M3Motion.expandableEnter(animationsEnabled),
            exit = M3Motion.expandableExit(animationsEnabled),
        ) {
            Column(modifier = Modifier.padding(top = 6.dp)) {
                Text(
                    text = stringResource(R.string.webdav_offline_cache_limit_title),
                    style = typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(8.dp))
                val selectedIndex = WEBDAV_CACHE_LIMIT_OPTIONS_MB.indexOf(maxCacheSizeMb).takeIf { it >= 0 } ?: 1
                val optionLabels = remember {
                    WEBDAV_CACHE_LIMIT_OPTIONS_MB.map(::formatCacheLimitLabel)
                }
                SettingsSegmentedPill(
                    options = optionLabels,
                    selectedIndex = selectedIndex,
                    onSelect = { idx ->
                        WEBDAV_CACHE_LIMIT_OPTIONS_MB.getOrNull(idx)?.let(onMaxCacheSizeSelect)
                    },
                )
            }
        }
    }
}

private fun formatCacheLimitLabel(limitMb: Int): String =
    if (limitMb >= 1024 && limitMb % 1024 == 0) "${limitMb / 1024} GB" else "$limitMb MB"
