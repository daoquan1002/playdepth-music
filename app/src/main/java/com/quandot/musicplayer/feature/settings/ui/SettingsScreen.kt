/**
 * SettingsScreen — Root master-detail navigation host for application settings and About screen.
 *
 * @remarks
 * Keeps the root destination completely free of heavy `StateFlow` subscriptions, `PowerManager`/
 * `LocaleManager` Binder IPC, and SAF/Media `ActivityResultLauncher` registrations. Each category
 * sub-page and card isolates its own state, pickers, and dialogs so opening Settings or About and
 * navigating between categories causes zero off-screen or cross-card recomposition churn.
 *
 * @see MainScreen
 * @see AboutScreen
 * @see MusicViewModel
 */
package com.quandot.musicplayer.feature.settings.ui

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.designsystem.theme.AdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible
import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverSlot
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive
import com.quandot.musicplayer.core.designsystem.theme.parallaxUnderlay
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberParallaxSlideOverState
import com.quandot.musicplayer.core.designsystem.theme.systemSafeInsets
import com.quandot.musicplayer.feature.settings.ui.components.AboutHeaderCard
import com.quandot.musicplayer.feature.settings.ui.components.formatLogSize
import com.quandot.musicplayer.feature.settings.ui.components.SettingsCategoryButton
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSubPageScaffold


// ═══ Constants ═══
private const val WIDE_LAYOUT_BREAKPOINT_DP = 820
private const val WIDE_CONTENT_MAX_WIDTH_DP = 900
private const val TWO_PANE_MASTER_WIDTH_FRACTION = 0.34f
private const val TWO_PANE_MASTER_MIN_WIDTH_DP = 300
private const val TWO_PANE_MASTER_MAX_WIDTH_DP = 376
private const val TWO_PANE_DETAIL_MAX_WIDTH_DP = 760

// ═══ Settings Screen ═══
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: MusicViewModel,
    onBackClick: () -> Unit,
    isActive: Boolean = true,
) {
    val layout = rememberAdaptiveLayoutInfo()
    val useTwoPane = layout.isTabletOrExpanded && layout.isLandscape && (layout.screenWidthDp >= 840)
    var activeSubPage by rememberSaveable { mutableStateOf<SettingsSubPage?>(null) }
    var selectedTwoPanePage by rememberSaveable { mutableStateOf(SettingsSubPage.APPEARANCE) }
    var activeNestedPage by rememberSaveable { mutableStateOf<SettingsNestedPage?>(null) }
    var showAboutScreen by rememberSaveable { mutableStateOf(value = false) }

    LaunchedEffect(isActive) {
        if (!isActive) {
            showAboutScreen = false
            activeNestedPage = null
            activeSubPage = null
        }
    }

    val categoryScrollState = rememberScrollState()
    val safeInsets = systemSafeInsets()
    val contentSidePadding = if (layout.screenWidthDp > WIDE_LAYOUT_BREAKPOINT_DP) {
        ((layout.screenWidthDp - WIDE_CONTENT_MAX_WIDTH_DP) / 2).dp.coerceAtLeast(layout.horizontalPadding)
    } else {
        layout.horizontalPadding
    }

    val layoutDir = LocalLayoutDirection.current
    val horizontalSafePad = safeInsets.only(WindowInsetsSides.Horizontal).asPaddingValues()
    val safeStart = maxOf(
        horizontalSafePad.calculateStartPadding(layoutDir) + layout.horizontalPadding,
        contentSidePadding,
    )
    val safeEnd = maxOf(
        horizontalSafePad.calculateEndPadding(layoutDir) + layout.horizontalPadding,
        contentSidePadding,
    )

    val subPageSlideState = rememberParallaxSlideOverState()
    val nestedSlideState = rememberParallaxSlideOverState()

    var wasTwoPane by remember { mutableStateOf(useTwoPane) }
    LaunchedEffect(useTwoPane) {
        if (useTwoPane && activeSubPage != null) {
            selectedTwoPanePage = activeSubPage!!
            activeSubPage = null
            subPageSlideState.snapClosed()
        } else if (wasTwoPane && !useTwoPane && activeSubPage == null) {
            activeSubPage = selectedTwoPanePage
        }
        wasTwoPane = useTwoPane
    }

    val onSelectCategory: (SettingsSubPage) -> Unit = { page ->
        selectedTwoPanePage = page
        if (!useTwoPane) {
            activeSubPage = page
        }
    }

    val isBaseSettingsVisible = LocalScreenVisible.current &&
        isActive &&
        activeNestedPage == null &&
        !showAboutScreen &&
        (useTwoPane || activeSubPage == null)

    ProvideNoRipple {
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .parallaxUnderlay {
                    maxOf(
                        subPageSlideState.underlayProgress,
                        if (useTwoPane) nestedSlideState.underlayProgress else 0f,
                    )
                }
                .background(MaterialTheme.colorScheme.surface),
        ) {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_title),
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    CircleBackButton(
                        onClick = onBackClick,
                        modifier = Modifier.padding(start = 12.dp, end = 8.dp),
                    )
                },
                windowInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )

            val paneWeightModifier = Modifier
                .weight(1f)
                .fillMaxWidth()

            CompositionLocalProvider(LocalScreenVisible provides isBaseSettingsVisible) {
                if (useTwoPane) {
                    val startInsetDp = horizontalSafePad.calculateStartPadding(layoutDir)
                    val endInsetDp = horizontalSafePad.calculateEndPadding(layoutDir)
                    val masterWidthDp = (layout.screenWidthDp * TWO_PANE_MASTER_WIDTH_FRACTION)
                        .roundToInt()
                        .coerceIn(TWO_PANE_MASTER_MIN_WIDTH_DP, TWO_PANE_MASTER_MAX_WIDTH_DP)
                    val rightAvailableWidthDp = (layout.screenWidthDp - masterWidthDp).coerceAtLeast(320)
                    val rightPaneSideMargin = ((rightAvailableWidthDp - TWO_PANE_DETAIL_MAX_WIDTH_DP) / 2)
                        .coerceAtLeast(24).dp

                    Row(modifier = paneWeightModifier) {
                        Column(
                            modifier = Modifier
                                .width(masterWidthDp.dp + startInsetDp)
                                .fillMaxHeight()
                                .verticalScroll(categoryScrollState)
                                .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom))
                                .padding(
                                    start = startInsetDp + 20.dp,
                                    end = 16.dp,
                                    top = 14.dp,
                                    bottom = 24.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SettingsCategoryList(
                                viewModel = viewModel,
                                isTwoPane = true,
                                selectedTwoPanePage = selectedTwoPanePage,
                                isRootBadgesActive = isBaseSettingsVisible,
                                onOpenAbout = { showAboutScreen = true },
                                onSelectCategory = onSelectCategory,
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        ) {
                            key(selectedTwoPanePage) {
                                SettingsSubPageBody(
                                    subPage = selectedTwoPanePage,
                                    viewModel = viewModel,
                                    layout = layout,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom)),
                                    contentPadding = PaddingValues(
                                        start = rightPaneSideMargin,
                                        end = endInsetDp + rightPaneSideMargin,
                                        top = 14.dp,
                                        bottom = 28.dp,
                                    ),
                                    onOpenLyricsProviders = {
                                        activeNestedPage = SettingsNestedPage.LYRICS_PROVIDERS
                                    },
                                    onOpenTranslationProviders = {
                                        activeNestedPage = SettingsNestedPage.LYRICS_TRANSLATION_PROVIDERS
                                    },
                                    onOpenUsbDacStats = {
                                        activeNestedPage = SettingsNestedPage.USB_DAC_STATS
                                    },
                                ) {
                                    activeNestedPage = SettingsNestedPage.WEBDAV
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = paneWeightModifier
                            .verticalScroll(categoryScrollState)
                            .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom))
                            .padding(
                                start = safeStart,
                                end = safeEnd,
                                top = 6.dp,
                                bottom = 20.dp,
                            ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SettingsCategoryList(
                            viewModel = viewModel,
                            isTwoPane = false,
                            selectedTwoPanePage = selectedTwoPanePage,
                            isRootBadgesActive = isBaseSettingsVisible,
                            onOpenAbout = { showAboutScreen = true },
                            onSelectCategory = onSelectCategory,
                        )
                    }
                }
            }
        }

        val rootOverlayTarget: SettingsRootOverlay? = when {
            showAboutScreen -> SettingsRootOverlay.About
            !useTwoPane && activeSubPage != null -> SettingsRootOverlay.Category(activeSubPage!!)
            else -> null
        }

        ParallaxSlideOverSlot(
            target = rootOverlayTarget,
            state = subPageSlideState,
            onBack = {
                if (showAboutScreen) showAboutScreen = false else activeSubPage = null
            },
            backEnabled = isActive && activeNestedPage == null,
        ) { overlay ->
            when (overlay) {
                is SettingsRootOverlay.About -> {
                    AboutScreen(
                        onBackClick = { showAboutScreen = false },
                    )
                }

                is SettingsRootOverlay.Category -> {
                    val isSubPageVisible = LocalScreenVisible.current &&
                        activeNestedPage == null &&
                        !showAboutScreen
                    CompositionLocalProvider(LocalScreenVisible provides isSubPageVisible) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .parallaxUnderlay { nestedSlideState.underlayProgress },
                        ) {
                            SettingsSubPageScaffold(
                                title = stringResource(overlay.page.titleResId()),
                                safeInsets = safeInsets,
                                safeStart = safeStart,
                                safeEnd = safeEnd,
                                onBackClick = { activeSubPage = null },
                            ) { contentModifier, contentPadding ->
                                SettingsSubPageBody(
                                    subPage = overlay.page,
                                    viewModel = viewModel,
                                    layout = layout,
                                    modifier = contentModifier,
                                    contentPadding = contentPadding,
                                    onOpenLyricsProviders = {
                                        activeNestedPage = SettingsNestedPage.LYRICS_PROVIDERS
                                    },
                                    onOpenTranslationProviders = {
                                        activeNestedPage = SettingsNestedPage.LYRICS_TRANSLATION_PROVIDERS
                                    },
                                    onOpenUsbDacStats = {
                                        activeNestedPage = SettingsNestedPage.USB_DAC_STATS
                                    },
                                    onOpenWebDav = {
                                        activeNestedPage = SettingsNestedPage.WEBDAV
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        ParallaxSlideOverSlot(
            target = activeNestedPage,
            state = nestedSlideState,
            onBack = { activeNestedPage = null },
            backEnabled = isActive,
        ) { nestedPage ->
            when (nestedPage) {
                SettingsNestedPage.LYRICS_PROVIDERS -> {
                    val lyricsProviders by viewModel.lyricsProviders.collectAsStateWithLifecycle()
                    LyricsProvidersPage(
                        providers = lyricsProviders,
                        safeInsets = safeInsets,
                        safeStart = safeStart,
                        safeEnd = safeEnd,
                        onToggleEnabled = { id, enabled -> viewModel.setLyricsProviderEnabled(id, enabled) },
                        onMoveProvider = { id, delta -> viewModel.moveLyricsProvider(id, delta) },
                        onBackClick = { activeNestedPage = null },
                    )
                }

                SettingsNestedPage.USB_DAC_STATS -> {
                    val liveDiagnosticsState by viewModel.audioOutputDiagnosticsState.collectAsStateWithLifecycle()
                    UsbDacStatisticsPage(
                        audioOutputState = liveDiagnosticsState,
                        safeInsets = safeInsets,
                        safeStart = safeStart,
                        safeEnd = safeEnd,
                        onRefresh = { viewModel.refreshUsbDacTelemetry() },
                        onBackClick = { activeNestedPage = null },
                    )
                }

                SettingsNestedPage.LYRICS_TRANSLATION_PROVIDERS -> {
                    TranslationProvidersScreen(
                        viewModel = viewModel,
                        safeInsets = safeInsets,
                        safeStart = safeStart,
                        safeEnd = safeEnd,
                        onBackClick = { activeNestedPage = null },
                    )
                }

                SettingsNestedPage.WEBDAV -> {
                    WebDavManagementScreen(
                        viewModel = viewModel,
                        safeInsets = safeInsets,
                        safeStart = safeStart,
                        safeEnd = safeEnd,
                        onBackClick = { activeNestedPage = null },
                    )
                }
            }
        }
    }
    }
}

// ═══ Sub-components & Scoped Badges ═══

@Composable
private fun SettingsCategoryList(
    viewModel: MusicViewModel,
    isTwoPane: Boolean,
    selectedTwoPanePage: SettingsSubPage,
    isRootBadgesActive: Boolean,
    onOpenAbout: () -> Unit,
    onSelectCategory: (SettingsSubPage) -> Unit,
) {
    AboutHeaderCard(onClick = onOpenAbout)

    SettingsCategoryButton(
        icon = Icons.Outlined.Palette,
        title = stringResource(R.string.settings_cat_appearance_title),
        selected = isTwoPane && selectedTwoPanePage == SettingsSubPage.APPEARANCE,
        showChevron = !isTwoPane,
        onClick = { onSelectCategory(SettingsSubPage.APPEARANCE) },
    )

    SettingsCategoryButton(
        icon = Icons.Outlined.Tune,
        title = stringResource(R.string.settings_cat_playback_title),
        selected = isTwoPane && selectedTwoPanePage == SettingsSubPage.PLAYBACK,
        showChevron = !isTwoPane,
        onClick = { onSelectCategory(SettingsSubPage.PLAYBACK) },
    )

    SettingsCategoryButton(
        icon = Icons.AutoMirrored.Filled.Article,
        title = stringResource(R.string.settings_cat_lyrics_title),
        selected = isTwoPane && selectedTwoPanePage == SettingsSubPage.LYRICS,
        showChevron = !isTwoPane,
        onClick = { onSelectCategory(SettingsSubPage.LYRICS) },
    )

    LibraryCategoryButton(
        viewModel = viewModel,
        isActive = isRootBadgesActive,
        selected = isTwoPane && selectedTwoPanePage == SettingsSubPage.LIBRARY,
        showChevron = !isTwoPane,
        onClick = { onSelectCategory(SettingsSubPage.LIBRARY) },
    )

    DebugCategoryButton(
        isActive = isRootBadgesActive,
        selected = isTwoPane && selectedTwoPanePage == SettingsSubPage.DEBUG,
        showChevron = !isTwoPane,
        onClick = { onSelectCategory(SettingsSubPage.DEBUG) },
    )

    SettingsCategoryButton(
        icon = Icons.Outlined.SettingsBackupRestore,
        title = stringResource(R.string.settings_cat_backup_title),
        selected = isTwoPane && selectedTwoPanePage == SettingsSubPage.BACKUP_RESTORE,
        showChevron = !isTwoPane,
        onClick = { onSelectCategory(SettingsSubPage.BACKUP_RESTORE) },
    )
}

@Composable
private fun LibraryCategoryButton(
    viewModel: MusicViewModel,
    isActive: Boolean,
    selected: Boolean,
    showChevron: Boolean,
    onClick: () -> Unit,
) {
    val allSongs by viewModel.allSongs.collectWhenActive(isActive)
    SettingsCategoryButton(
        icon = Icons.Outlined.Storage,
        title = stringResource(R.string.settings_cat_library_title),
        badgeText = pluralStringResource(R.plurals.settings_song_badge, allSongs.size, allSongs.size),
        selected = selected,
        showChevron = showChevron,
        onClick = onClick,
    )
}

@Composable
private fun DebugCategoryButton(
    isActive: Boolean,
    selected: Boolean,
    showChevron: Boolean,
    onClick: () -> Unit,
) {
    val debugLogStats by AppLogManager.stats.collectWhenActive(isActive)
    val formattedLogSize = remember(debugLogStats.fileSizeBytes) {
        formatLogSize(debugLogStats.fileSizeBytes)
    }
    SettingsCategoryButton(
        icon = Icons.Outlined.BugReport,
        title = stringResource(R.string.settings_cat_debug_title),
        badgeText = formattedLogSize,
        selected = selected,
        showChevron = showChevron,
        onClick = onClick,
    )
}

@Composable
private fun SettingsSubPageBody(
    subPage: SettingsSubPage,
    viewModel: MusicViewModel,
    layout: AdaptiveLayoutInfo,
    modifier: Modifier,
    contentPadding: PaddingValues,
    onOpenLyricsProviders: () -> Unit,
    onOpenTranslationProviders: () -> Unit,
    onOpenUsbDacStats: () -> Unit,
    onOpenWebDav: () -> Unit,
) {
    when (subPage) {
        SettingsSubPage.APPEARANCE -> AppearanceSubPageContent(
            viewModel = viewModel,
            layout = layout,
            modifier = modifier,
            contentPadding = contentPadding,
        )

        SettingsSubPage.PLAYBACK -> PlaybackSubPageContent(
            viewModel = viewModel,
            modifier = modifier,
            contentPadding = contentPadding,
            onOpenUsbDacStats = onOpenUsbDacStats,
        )

        SettingsSubPage.LYRICS -> LyricsSubPageContent(
            viewModel = viewModel,
            modifier = modifier,
            contentPadding = contentPadding,
            onOpenLyricsProviders = onOpenLyricsProviders,
            onOpenTranslationProviders = onOpenTranslationProviders,
        )

        SettingsSubPage.LIBRARY -> LibrarySubPageContent(
            viewModel = viewModel,
            modifier = modifier,
            contentPadding = contentPadding,
            onOpenWebDav = onOpenWebDav,
        )

        SettingsSubPage.DEBUG -> DebugSubPageContent(
            layout = layout,
            modifier = modifier,
            contentPadding = contentPadding,
        )

        SettingsSubPage.BACKUP_RESTORE -> BackupRestoreSubPageContent(
            viewModel = viewModel,
            modifier = modifier,
            contentPadding = contentPadding,
        )
    }
}
