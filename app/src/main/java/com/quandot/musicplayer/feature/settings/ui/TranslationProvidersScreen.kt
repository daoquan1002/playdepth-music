/**
 * TranslationProvidersScreen — Dedicated Translation / AI Providers & Target Language manager.
 *
 * @remarks
 * Modeled directly after [WebDavManagementScreen] and hosted inside [SettingsScreen]'s
 * `ParallaxSlideOverSlot`. Houses the 2-letter ISO 639-1 target language input (blank = device
 * locale), Free vs BYOK mode selector, optional LibreTranslate/Lingva custom endpoint, and
 * multi-profile BYOK (Gemini / OpenAI-compatible / DeepL) management backed by Android Keystore.
 *
 * @see SettingsScreen
 * @see WebDavManagementScreen
 * @see MusicViewModel
 */
package com.quandot.musicplayer.feature.settings.ui

// External SDK / Jetpack / third-party libraries
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.util.Locale

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.LyricsEnhancementConfig
import com.quandot.musicplayer.core.model.TranslationProviderMode
import com.quandot.musicplayer.core.model.TranslationProviderProfile
import com.quandot.musicplayer.core.designsystem.theme.LocalHasLeftRail
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedPill
import com.quandot.musicplayer.feature.settings.ui.components.TranslationProviderCard
import com.quandot.musicplayer.feature.settings.ui.components.TranslationProviderEditorDialog

// ═══ Constants & Shapes ═══
private const val WIDE_LAYOUT_BREAKPOINT_DP = 820
private const val WIDE_CONTENT_MAX_WIDTH_DP = 900
private val PROVIDER_CARD_SHAPE = RoundedCornerShape(20.dp)
private val PROVIDER_BUTTON_SHAPE = RoundedCornerShape(14.dp)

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
    val layout = rememberAdaptiveLayoutInfo()
    val config by viewModel.lyricsEnhancementConfig.collectAsStateWithLifecycle()
    val profiles by viewModel.translationProviderProfiles.collectAsStateWithLifecycle()

    var editingProfile by remember { mutableStateOf<TranslationProviderProfile?>(null) }
    var showProfileEditor by remember { mutableStateOf(false) }
    var profilePendingDelete by remember { mutableStateOf<TranslationProviderProfile?>(null) }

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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface),
    ) {
        CompositionLocalProvider(LocalHasLeftRail provides false) {
            Column(modifier = Modifier.fillMaxSize()) {
                TopAppBar(
                    title = {
                        Text(
                            text = stringResource(R.string.translation_providers_title),
                            style = typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        CircleBackButton(
                            onClick = onBackClick,
                            modifier = Modifier.padding(start = 12.dp, end = 8.dp),
                        )
                    },
                    actions = {
                        if (config.providerMode == TranslationProviderMode.BYOK) {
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
                    windowInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = colorScheme.surface,
                    ),
                )

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom)),
                    contentPadding = PaddingValues(
                        start = effectiveSafeStart,
                        end = effectiveSafeEnd,
                        top = 6.dp,
                        bottom = 28.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "translation_target_lang_card", contentType = "translation_target_lang") {
                        TranslationTargetLanguageCard(
                            targetLanguage = config.targetLanguage,
                            onSaveTargetLanguage = { viewModel.setLyricsTargetLanguage(it) },
                        )
                    }

                    item(key = "translation_provider_mode_card", contentType = "translation_provider_mode") {
                        TranslationProviderModeCard(
                            config = config,
                            onSelectProviderMode = { viewModel.setLyricsProviderMode(it) },
                            onSaveFreeEndpoint = { viewModel.setLyricsFreeCustomEndpoint(it) },
                            onTestFreeEndpoint = { endpoint ->
                                viewModel.testDraftFreeTranslationEndpoint(endpoint)
                            },
                        )
                    }

                    if (config.providerMode == TranslationProviderMode.BYOK) {
                        if (profiles.isEmpty()) {
                            item(key = "translation_providers_empty", contentType = "translation_empty") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(PROVIDER_CARD_SHAPE)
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
                                val isActive = config.activeByokProfileId == profile.id
                                TranslationProviderCard(
                                    profile = profile,
                                    isActive = isActive,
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
            }
        }
    }

    if (showProfileEditor) {
        TranslationProviderEditorDialog(
            initial = editingProfile,
            onDismiss = { showProfileEditor = false },
            onLoadApiKey = { profileId ->
                viewModel.getTranslationProviderApiKey(profileId)
            },
            onTestConnection = { providerType, model, baseUrl, apiKey ->
                viewModel.testDraftTranslationProvider(providerType, model, baseUrl, apiKey)
            },
            onSave = { draft, key ->
                viewModel.saveTranslationProviderProfile(
                    draft = draft,
                    apiKey = key,
                    onError = { err ->
                        Toast.makeText(
                            context,
                            err.localizedMessage ?: context.getString(R.string.webdav_err_network),
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    onSaved = {
                        showProfileEditor = false
                        Toast.makeText(
                            context,
                            context.getString(R.string.translation_provider_saved_toast),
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
                ) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { profilePendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

// ═══ Target Language Card ═══

@Composable
private fun TranslationTargetLanguageCard(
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
            .clip(PROVIDER_CARD_SHAPE)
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
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                keyboardType = KeyboardType.Ascii,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ═══ Provider Mode Card ═══

@Composable
private fun TranslationProviderModeCard(
    config: LyricsEnhancementConfig,
    onSelectProviderMode: (TranslationProviderMode) -> Unit,
    onSaveFreeEndpoint: (String) -> Unit,
    onTestFreeEndpoint: suspend (String) -> Result<String>,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val scope = rememberCoroutineScope()

    var freeEndpointDraft by remember { mutableStateOf(config.freeCustomEndpoint) }
    var isTestingFree by remember { mutableStateOf(false) }
    var freeTestText by remember { mutableStateOf<String?>(null) }
    var freeTestIsError by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PROVIDER_CARD_SHAPE)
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
            selectedIndex = if (config.providerMode == TranslationProviderMode.BYOK) 1 else 0,
            onSelect = { idx ->
                onSelectProviderMode(
                    if (idx == 1) TranslationProviderMode.BYOK else TranslationProviderMode.FREE,
                )
            },
        )

        AnimatedVisibility(visible = config.providerMode == TranslationProviderMode.FREE) {
            Column(modifier = Modifier.padding(top = 12.dp)) {
                OutlinedTextField(
                    value = freeEndpointDraft,
                    onValueChange = { value ->
                        freeEndpointDraft = value
                        freeTestText = null
                        onSaveFreeEndpoint(value)
                    },
                    label = { Text(stringResource(R.string.settings_lyrics_free_endpoint_label)) },
                    placeholder = { Text(stringResource(R.string.settings_lyrics_free_endpoint_placeholder)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                val successFmt = stringResource(R.string.settings_lyrics_test_success, "%s")
                val failedFmt = stringResource(R.string.settings_lyrics_test_failed, "%s")
                OutlinedButton(
                    onClick = {
                        isTestingFree = true
                        freeTestText = null
                        scope.launch {
                            val result = onTestFreeEndpoint(freeEndpointDraft)
                            isTestingFree = false
                            result.onSuccess { sample ->
                                freeTestIsError = false
                                val shortSample = sample.trim().let { if (it.length > 24) "${it.take(24)}…" else it }
                                freeTestText = successFmt.format(shortSample)
                            }.onFailure { err ->
                                freeTestIsError = true
                                val shortErr = err.message
                                    ?.lineSequence()
                                    ?.firstOrNull { it.isNotBlank() }
                                    ?.trim()
                                    ?.take(80)
                                    ?: "Error"
                                freeTestText = failedFmt.format(shortErr)
                            }
                        }
                    },
                    enabled = !isTestingFree,
                ) {
                    if (isTestingFree) {
                        ExpressiveLoadingIndicator(modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_lyrics_test_testing))
                    } else {
                        Icon(Icons.Outlined.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_lyrics_test_connection))
                    }
                }
                freeTestText?.let { status ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = status,
                        style = typography.bodySmall,
                        color = if (freeTestIsError) colorScheme.error else colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
