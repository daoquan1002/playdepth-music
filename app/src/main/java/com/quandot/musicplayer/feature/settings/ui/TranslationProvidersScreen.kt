/** TranslationProvidersScreen — Dedicated Translation / AI Providers & Target Language manager. */
package com.quandot.musicplayer.feature.settings.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_FIELD_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.theme.LocalHasLeftRail
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.FreeTranslationServerProfile
import com.quandot.musicplayer.core.model.TranslationProviderMode
import com.quandot.musicplayer.core.model.TranslationProviderProfile
import com.quandot.musicplayer.feature.settings.ui.components.CollapsingSettingsTopAppBar
import com.quandot.musicplayer.feature.settings.ui.components.FreeTranslationServerEditorDialog
import com.quandot.musicplayer.feature.settings.ui.components.SettingsNavBarBackground
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedPill
import com.quandot.musicplayer.feature.settings.ui.components.TranslationProviderCard
import com.quandot.musicplayer.feature.settings.ui.components.TranslationProviderEditorDialog
import com.quandot.musicplayer.feature.settings.ui.components.rememberIsTabletSettingsViewport
import com.quandot.musicplayer.feature.settings.ui.components.rememberSettingsTopAppBarScrollBehavior
import com.quandot.musicplayer.feature.settings.ui.components.rememberUseCompactSettingsHeader

// ═══ Constants & Shapes ═══
internal const val TP_WIDE_LAYOUT_BREAKPOINT_DP = 820

internal const val TP_WIDE_CONTENT_MAX_WIDTH_DP = 900

internal val TP_PROVIDER_CARD_SHAPE = RoundedCornerShape(20.dp)

internal val PROVIDER_BUTTON_SHAPE = RoundedCornerShape(14.dp)

// ═══ Management Screen ═══
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslationProvidersScreen(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val layout = rememberAdaptiveLayoutInfo()
    val config by viewModel.lyricsEnhancementConfig.collectAsStateWithLifecycle()
    val profiles by viewModel.translationProviderProfiles.collectAsStateWithLifecycle()

    var displayedMode by remember {
        mutableStateOf(
            if (config.providerMode == TranslationProviderMode.BYOK && profiles.isNotEmpty()) {
                TranslationProviderMode.BYOK
            } else {
                TranslationProviderMode.FREE
            },
        )
    }
    LaunchedEffect(config.providerMode, profiles.isNotEmpty()) {
        if (config.providerMode == TranslationProviderMode.BYOK && profiles.isNotEmpty()) {
            displayedMode = TranslationProviderMode.BYOK
        }
    }
    DisposableEffect(viewModel) {
        onDispose {
            if (viewModel.translationProviderProfiles.value.isEmpty() &&
                viewModel.lyricsEnhancementConfig.value.providerMode == TranslationProviderMode.BYOK
            ) {
                viewModel.setLyricsProviderMode(TranslationProviderMode.FREE)
            }
        }
    }

    var editingProfile by remember { mutableStateOf<TranslationProviderProfile?>(null) }
    var showProfileEditor by remember { mutableStateOf(false) }
    var profilePendingDelete by remember { mutableStateOf<TranslationProviderProfile?>(null) }
    var editingFreeServer by remember { mutableStateOf<FreeTranslationServerProfile?>(null) }
    var showFreeServerEditor by remember { mutableStateOf(false) }
    var freeServerPendingDelete by remember { mutableStateOf<FreeTranslationServerProfile?>(null) }

    val contentSidePadding = if (layout.screenWidthDp > TP_WIDE_LAYOUT_BREAKPOINT_DP) {
        ((layout.screenWidthDp - TP_WIDE_CONTENT_MAX_WIDTH_DP) / 2).dp.coerceAtLeast(layout.horizontalPadding)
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
                            if (!useCompactHeader) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                            else Modifier,
                        ),
                ) {
                    CollapsingSettingsTopAppBar(
                        title = stringResource(R.string.translation_providers_title),
                        safeInsets = safeInsets,
                        scrollBehavior = scrollBehavior,
                        onBackClick = onBackClick,
                        actions = {
                            if (displayedMode == TranslationProviderMode.BYOK) {
                                CircleIconButton(
                                    onClick = {
                                        editingProfile = null
                                        showProfileEditor = true
                                    },
                                    icon = Icons.Default.Add,
                                    contentDescription = stringResource(R.string.translation_provider_add),
                                    modifier = Modifier.padding(end = 12.dp),
                                )
                            }
                        },
                    )

                    val listItemsContent: LazyListScope.() -> Unit = {
                        if (displayedMode == TranslationProviderMode.BYOK) {
                            if (profiles.isEmpty()) {
                                item(key = "translation_providers_empty", contentType = "translation_empty") {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(TP_PROVIDER_CARD_SHAPE)
                                            .background(colorScheme.surfaceContainerLow)
                                            .padding(24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.AutoAwesome,
                                            contentDescription = null,
                                            tint = colorScheme.primary,
                                            modifier = Modifier.size(44.dp),
                                        )
                                        Text(
                                            text = stringResource(R.string.translation_providers_empty_title),
                                            style = typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            textAlign = TextAlign.Center,
                                        )
                                        Text(
                                            text = stringResource(R.string.translation_providers_empty_desc),
                                            style = typography.bodySmall,
                                            color = colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                        )
                                        Button(
                                            onClick = {
                                                editingProfile = null
                                                showProfileEditor = true
                                            },
                                            shape = PROVIDER_BUTTON_SHAPE,
                                        ) {
                                            Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.translation_provider_add))
                                        }
                                    }
                                }
                            } else {
                                items(
                                    items = profiles,
                                    key = { it.id },
                                    contentType = { "translation_profile" },
                                ) { profile ->
                                    TranslationProviderCard(
                                        profile = profile,
                                        isActive = config.activeByokProfileId == profile.id,
                                        onSelect = { viewModel.selectTranslationProviderProfile(profile.id) },
                                        onEdit = {
                                            editingProfile = profile
                                            showProfileEditor = true
                                        },
                                        onDelete = { profilePendingDelete = profile },
                                    )
                                }
                            }
                        }
                    }

                    val targetLangCardItem: LazyListScope.() -> Unit = {
                        item(key = "translation_target_lang_card", contentType = "translation_target_lang") {
                            TranslationTargetLanguageCard(
                                targetLanguage = config.targetLanguage,
                                onSaveTargetLanguage = { viewModel.setLyricsTargetLanguage(it) },
                            )
                        }
                        item(key = "translation_provider_mode_card", contentType = "translation_provider_mode") {
                            TranslationProviderModeCard(
                                selectedMode = displayedMode,
                                onSelectProviderMode = { mode ->
                                    displayedMode = mode
                                    if (mode == TranslationProviderMode.FREE) {
                                        viewModel.selectFreeTranslationServer(FreeTranslationServerProfile.GOOGLE_TRANSLATE_ID)
                                        viewModel.setLyricsProviderMode(TranslationProviderMode.FREE)
                                    } else if (profiles.isNotEmpty()) {
                                        viewModel.setLyricsProviderMode(TranslationProviderMode.BYOK)
                                    }
                                },
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .imePadding(),
                    ) {
                        val useTwoPane = isTabletViewport && (layout.screenWidthDp >= 600) && (displayedMode == TranslationProviderMode.BYOK)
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
                                    content = targetLangCardItem,
                                )
                                LazyColumn(
                                    modifier = Modifier
                                        .weight(1.25f)
                                        .fillMaxHeight(),
                                    contentPadding = PaddingValues(end = effectiveSafeEnd, top = 6.dp, bottom = 28.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    content = listItemsContent,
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
                                targetLangCardItem()
                                listItemsContent()
                            }
                        }
                    }

                    SettingsNavBarBackground()
                }
            }
        }

        if (showProfileEditor) {
            TranslationProviderEditorDialog(
                initial = editingProfile,
                onDismiss = { showProfileEditor = false },
                onLoadApiKey = { profileId -> viewModel.getTranslationProviderApiKey(profileId) },
                onTestConnection = { providerType, model, baseUrl, apiKey ->
                    viewModel.testDraftTranslationProvider(providerType, model, baseUrl, apiKey)
                },
                onSave = { draft, key ->
                    viewModel.saveTranslationProviderProfile(
                        draft = draft,
                        apiKey = key,
                        activateByok = displayedMode == TranslationProviderMode.BYOK,
                        onError = { err ->
                            Toast.makeText(
                                context,
                                err.localizedMessage ?: resources.getString(R.string.webdav_err_network),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        onSaved = {
                            showProfileEditor = false
                            Toast.makeText(
                                context,
                                resources.getString(R.string.translation_provider_saved_toast),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                },
            )
        }

        profilePendingDelete?.let { target ->
            AlertDialog(
                onDismissRequest = { profilePendingDelete = null },
                modifier = Modifier.appDialogWidth(),
                properties = APP_DIALOG_PROPERTIES,
                title = { Text(stringResource(R.string.translation_provider_delete_title)) },
                text = { Text(stringResource(R.string.translation_provider_delete_confirm, target.alias)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.deleteTranslationProviderProfile(target.id)
                            profilePendingDelete = null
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
                        onClick = { profilePendingDelete = null },
                        shape = APP_DIALOG_BUTTON_SHAPE,
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                },
            )
        }

        if (showFreeServerEditor) {
            FreeTranslationServerEditorDialog(
                initial = editingFreeServer,
                onDismiss = { showFreeServerEditor = false },
                onTestConnection = { endpoint -> viewModel.testDraftFreeTranslationEndpoint(endpoint) },
                onSave = { draft ->
                    viewModel.saveFreeTranslationServer(draft) {
                        showFreeServerEditor = false
                        Toast.makeText(
                            context,
                            resources.getString(R.string.translation_provider_saved_toast),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
            )
        }

        freeServerPendingDelete?.let { target ->
            AlertDialog(
                onDismissRequest = { freeServerPendingDelete = null },
                modifier = Modifier.appDialogWidth(),
                properties = APP_DIALOG_PROPERTIES,
                title = { Text(stringResource(R.string.translation_provider_delete_title)) },
                text = { Text(stringResource(R.string.translation_provider_delete_confirm, target.alias)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.deleteFreeTranslationServer(target.id)
                            freeServerPendingDelete = null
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
                        onClick = { freeServerPendingDelete = null },
                        shape = APP_DIALOG_BUTTON_SHAPE,
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                },
            )
        }
    }
}

// ═══ Target Language & Provider Mode Cards ═══
@Composable
internal fun TranslationTargetLanguageCard(
    targetLanguage: String,
    onSaveTargetLanguage: (String) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    var targetLangDraft by remember { mutableStateOf(targetLanguage) }
    val deviceLang = remember { Locale.getDefault().language.lowercase(Locale.ROOT).ifBlank { "vi" } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(TP_PROVIDER_CARD_SHAPE)
            .background(colorScheme.surfaceContainerLow)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_lyrics_target_lang_title),
            style = typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = targetLangDraft,
            onValueChange = { raw ->
                val filtered = raw.lowercase(Locale.ROOT).filter { it in 'a'..'z' }.take(2)
                targetLangDraft = filtered
                onSaveTargetLanguage(filtered)
            },
            label = { Text(stringResource(R.string.settings_lyrics_target_lang_code_label)) },
            placeholder = { Text(stringResource(R.string.settings_lyrics_target_lang_placeholder, deviceLang)) },
            supportingText = {
                Text(
                    text = if (targetLangDraft.isBlank()) {
                        stringResource(R.string.settings_lyrics_target_lang_device_hint, deviceLang)
                    } else {
                        stringResource(R.string.settings_lyrics_target_lang_code_hint)
                    },
                )
            },
            singleLine = true,
            shape = APP_DIALOG_FIELD_SHAPE,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                keyboardType = KeyboardType.Ascii,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun TranslationProviderModeCard(
    selectedMode: TranslationProviderMode,
    onSelectProviderMode: (TranslationProviderMode) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(TP_PROVIDER_CARD_SHAPE)
            .background(colorScheme.surfaceContainerLow)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_lyrics_provider_mode_title),
            style = typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(10.dp))
        SettingsSegmentedPill(
            options = listOf(
                stringResource(R.string.settings_lyrics_provider_free),
                stringResource(R.string.settings_lyrics_provider_byok),
            ),
            selectedIndex = if (selectedMode == TranslationProviderMode.BYOK) 1 else 0,
            onSelect = { idx ->
                onSelectProviderMode(
                    if (idx == 1) TranslationProviderMode.BYOK else TranslationProviderMode.FREE,
                )
            },
        )
        if (selectedMode == TranslationProviderMode.FREE) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.translation_free_powered_by_google),
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )
        }
    }
}
