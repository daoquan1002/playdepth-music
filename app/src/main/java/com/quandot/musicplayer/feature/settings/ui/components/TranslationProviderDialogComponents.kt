/** TranslationProviderDialogComponents — Profile cards and editor dialogs for AI/Translation providers. */
package com.quandot.musicplayer.feature.settings.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_FIELD_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.Material3SystemScrollbar
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.components.rememberIsScrollable
import com.quandot.musicplayer.core.model.ByokProviderType
import com.quandot.musicplayer.core.model.FreeTranslationServerProfile
import com.quandot.musicplayer.core.model.TranslationProviderProfile

// ═══ Provider Profile Cards ═══
@Composable
internal fun TranslationProviderCard(
    profile: TranslationProviderProfile,
    isActive: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val engineLabel = when (profile.providerType) {
        ByokProviderType.GEMINI -> stringResource(R.string.settings_lyrics_byok_gemini)
        ByokProviderType.OPENAI_COMPATIBLE -> stringResource(R.string.settings_lyrics_byok_openai)
        ByokProviderType.DEEPL -> stringResource(R.string.settings_lyrics_byok_deepl)
        ByokProviderType.OTHER -> stringResource(R.string.settings_lyrics_byok_other)
    }
    val subtitle = if (profile.model.isNotBlank()) "$engineLabel · ${profile.model}" else engineLabel
    ProviderProfileCardShell(
        icon = Icons.Outlined.AutoAwesome,
        title = profile.alias,
        endpointSubtitle = profile.baseUrl.ifBlank { profile.providerType.defaultBaseUrl },
        engineLabel = subtitle,
        isActive = isActive,
        onSelect = onSelect,
        onEdit = onEdit,
        onDelete = onDelete,
    )
}

@Composable
internal fun FreeTranslationServerCard(
    title: String,
    endpointSubtitle: String,
    engineLabel: String,
    isActive: Boolean,
    isDefault: Boolean,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    ProviderProfileCardShell(
        icon = Icons.Outlined.Translate,
        title = title,
        endpointSubtitle = endpointSubtitle,
        engineLabel = engineLabel,
        isActive = isActive,
        onSelect = onSelect,
        onEdit = if (!isDefault) onEdit else null,
        onDelete = if (!isDefault) onDelete else null,
    )
}

@Composable
private fun ProviderProfileCardShell(
    icon: ImageVector,
    title: String,
    endpointSubtitle: String,
    engineLabel: String,
    isActive: Boolean,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colorScheme.surfaceContainerLow,
        border = if (isActive) BorderStroke(1.5.dp, colorScheme.primary.copy(alpha = 0.65f)) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isActive) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (isActive) colorScheme.primary else colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = endpointSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onEdit != null) {
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.action_edit))
                    }
                }
                if (onDelete != null) {
                    IconButton(onClick = onDelete) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.action_delete),
                            tint = colorScheme.error,
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = engineLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isActive) {
                    AssistChip(
                        onClick = {},
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = colorScheme.primary,
                            )
                        },
                        label = {
                            Text(
                                text = stringResource(R.string.translation_provider_active_badge),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                }
            }
        }
    }
}

// ═══ Add / Edit Provider Dialogs ═══
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TranslationProviderEditorDialog(
    initial: TranslationProviderProfile?,
    onDismiss: () -> Unit,
    onLoadApiKey: suspend (String) -> String,
    onTestConnection: suspend (ByokProviderType, String, String, String) -> Result<String>,
    onSave: (TranslationProviderProfile, String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var providerType by remember(initial?.id) { mutableStateOf(initial?.providerType ?: ByokProviderType.GEMINI) }
    var providerMenuExpanded by remember(initial?.id) { mutableStateOf(false) }
    var alias by remember(initial?.id) { mutableStateOf(initial?.alias.orEmpty()) }
    var model by remember(initial?.id) { mutableStateOf(initial?.model.orEmpty()) }
    var baseUrl by remember(initial?.id) { mutableStateOf(initial?.baseUrl ?: providerType.defaultBaseUrl) }
    val apiKeyState = remember(initial?.id) { TextFieldState("") }
    var loadedApiKey by remember(initial?.id) { mutableStateOf("") }
    val apiKey = apiKeyState.text.toString()
    var keyLoaded by remember(initial?.id) { mutableStateOf(initial == null) }
    var keyEdited by remember(initial?.id) { mutableStateOf(false) }
    var keyVisible by remember(initial?.id) { mutableStateOf(false) }

    var isTesting by remember(initial?.id) { mutableStateOf(false) }
    var testResultText by remember(initial?.id) { mutableStateOf<String?>(null) }
    var testResultIsError by remember(initial?.id) { mutableStateOf(false) }

    LaunchedEffect(initial?.id) {
        val profileId = initial?.id?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val storedKey = onLoadApiKey(profileId)
        loadedApiKey = storedKey
        if (!keyEdited) {
            apiKeyState.setTextAndPlaceCursorAtEnd(storedKey)
        }
        keyLoaded = true
    }

    LaunchedEffect(apiKeyState, keyLoaded, loadedApiKey) {
        snapshotFlow { apiKeyState.text.toString() }
            .collect { current ->
                if (keyLoaded && !keyEdited && current != loadedApiKey) {
                    keyEdited = true
                    testResultText = null
                } else if (keyEdited && testResultText != null) {
                    testResultText = null
                }
            }
    }

    val hasRequiredEndpointFields = when (providerType) {
        ByokProviderType.GEMINI -> model.isNotBlank()
        ByokProviderType.OTHER -> baseUrl.isNotBlank() && model.isNotBlank()
        else -> true
    }
    val canSave = keyLoaded && apiKey.isNotBlank() && hasRequiredEndpointFields
    val geminiLabel = stringResource(R.string.settings_lyrics_byok_gemini)
    val openAiLabel = stringResource(R.string.settings_lyrics_byok_openai)
    val deepLLabel = stringResource(R.string.settings_lyrics_byok_deepl)
    val otherLabel = stringResource(R.string.settings_lyrics_byok_other)
    val selectedProviderLabel = when (providerType) {
        ByokProviderType.GEMINI -> geminiLabel
        ByokProviderType.OPENAI_COMPATIBLE -> openAiLabel
        ByokProviderType.DEEPL -> deepLLabel
        ByokProviderType.OTHER -> otherLabel
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        title = {
            Text(
                text = stringResource(
                    if (initial == null) R.string.translation_provider_add else R.string.translation_provider_edit,
                ),
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            val formScroll = rememberScrollState()
            val showScrollbar = rememberIsScrollable(formScroll)
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(formScroll)
                        .padding(end = if (showScrollbar) 16.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ExposedDropdownMenuBox(
                        expanded = providerMenuExpanded,
                        onExpandedChange = { providerMenuExpanded = !providerMenuExpanded },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedTextField(
                            value = selectedProviderLabel,
                            onValueChange = {},
                            readOnly = true,
                            singleLine = true,
                            shape = APP_DIALOG_FIELD_SHAPE,
                            label = { Text(stringResource(R.string.settings_lyrics_byok_provider_title)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = providerMenuExpanded) },
                            modifier = Modifier
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth(),
                        )
                        val menuColorScheme = MaterialTheme.colorScheme
                        DropdownMenu(
                            expanded = providerMenuExpanded,
                            onDismissRequest = { providerMenuExpanded = false },
                            modifier = Modifier.exposedDropdownSize(),
                            offset = DpOffset(0.dp, 6.dp),
                            shape = RoundedCornerShape(20.dp),
                            containerColor = menuColorScheme.surfaceContainer,
                            tonalElevation = 2.dp,
                            shadowElevation = 0.dp,
                            border = BorderStroke(1.dp, menuColorScheme.outlineVariant.copy(alpha = 0.35f)),
                        ) {
                            val options = listOf(
                                ByokProviderType.GEMINI to geminiLabel,
                                ByokProviderType.OPENAI_COMPATIBLE to openAiLabel,
                                ByokProviderType.DEEPL to deepLLabel,
                                ByokProviderType.OTHER to otherLabel,
                            )
                            for ((type, label) in options) {
                                val isSelected = type == providerType
                                FastDropdownMenuItem(
                                    text = {
                                        Text(
                                            text = label,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                            color = if (isSelected) menuColorScheme.primary else menuColorScheme.onSurface,
                                        )
                                    },
                                    onClick = {
                                        providerMenuExpanded = false
                                        if (type != providerType) {
                                            val prevDefaultUrl = providerType.defaultBaseUrl
                                            providerType = type
                                            if (baseUrl.isBlank() || baseUrl == prevDefaultUrl) {
                                                baseUrl = type.defaultBaseUrl
                                            }
                                            testResultText = null
                                        }
                                    },
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = alias,
                        onValueChange = { alias = it },
                        label = { Text(stringResource(R.string.translation_provider_field_name)) },
                        singleLine = true,
                        shape = APP_DIALOG_FIELD_SHAPE,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (providerType != ByokProviderType.DEEPL) {
                        OutlinedTextField(
                            value = model,
                            onValueChange = {
                                model = it
                                testResultText = null
                            },
                            label = { Text(stringResource(R.string.settings_lyrics_byok_model_label)) },
                            singleLine = true,
                            shape = APP_DIALOG_FIELD_SHAPE,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = {
                            baseUrl = it
                            testResultText = null
                        },
                        label = { Text(stringResource(R.string.settings_lyrics_byok_base_url_label)) },
                        singleLine = true,
                        shape = APP_DIALOG_FIELD_SHAPE,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedSecureTextField(
                        state = apiKeyState,
                        label = { Text(stringResource(R.string.settings_lyrics_byok_api_key_label)) },
                        shape = APP_DIALOG_FIELD_SHAPE,
                        textObfuscationMode = if (keyVisible) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(onClick = { keyVisible = !keyVisible }) {
                                Icon(
                                    imageVector = if (keyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = null,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    val successFmt = stringResource(R.string.settings_lyrics_test_success, "%s")
                    val failedFmt = stringResource(R.string.settings_lyrics_test_failed, "%s")
                    ProviderTestConnectionButton(
                        isTesting = isTesting,
                        enabled = !isTesting && apiKey.isNotBlank() && hasRequiredEndpointFields,
                        testResultText = testResultText,
                        testResultIsError = testResultIsError,
                        onClick = {
                            isTesting = true
                            testResultText = null
                            scope.launch {
                                val result = onTestConnection(providerType, model, baseUrl, apiKey)
                                val (msg, err) = formatConnectionTestResult(result, successFmt, failedFmt)
                                isTesting = false
                                testResultText = msg
                                testResultIsError = err
                            }
                        },
                    )
                }
                Material3SystemScrollbar(
                    scrollState = formScroll,
                    alwaysVisible = true,
                    modifier = Modifier.matchParentSize(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val draft = TranslationProviderProfile(
                        id = initial?.id.orEmpty(),
                        alias = alias.trim(),
                        providerType = providerType,
                        model = if (providerType == ByokProviderType.DEEPL) "" else model.trim(),
                        baseUrl = baseUrl.trim(),
                    )
                    onSave(draft, if (initial == null || keyEdited) apiKey.trim() else null)
                },
                enabled = canSave,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
internal fun FreeTranslationServerEditorDialog(
    initial: FreeTranslationServerProfile?,
    onDismiss: () -> Unit,
    onTestConnection: suspend (String) -> Result<String>,
    onSave: (FreeTranslationServerProfile) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var alias by remember(initial?.id) { mutableStateOf(initial?.alias.orEmpty()) }
    var endpointUrl by remember(initial?.id) { mutableStateOf(initial?.endpointUrl.orEmpty()) }
    var isTesting by remember(initial?.id) { mutableStateOf(false) }
    var testResultText by remember(initial?.id) { mutableStateOf<String?>(null) }
    var testResultIsError by remember(initial?.id) { mutableStateOf(false) }

    val canSave = endpointUrl.trim().isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        title = {
            Text(
                text = stringResource(
                    if (initial == null) R.string.webdav_add_server else R.string.webdav_edit_server,
                ),
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            val freeServerScroll = rememberScrollState()
            val showScrollbar = rememberIsScrollable(freeServerScroll)
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(freeServerScroll)
                        .padding(end = if (showScrollbar) 16.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = alias,
                        onValueChange = { alias = it },
                        label = { Text(stringResource(R.string.translation_provider_field_name)) },
                        placeholder = { Text("LibreTranslate / Lingva") },
                        singleLine = true,
                        shape = APP_DIALOG_FIELD_SHAPE,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = endpointUrl,
                        onValueChange = {
                            endpointUrl = it
                            testResultText = null
                        },
                        label = { Text(stringResource(R.string.settings_lyrics_byok_base_url_label)) },
                        placeholder = { Text("https://libretranslate.com") },
                        singleLine = true,
                        shape = APP_DIALOG_FIELD_SHAPE,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    val successFmt = stringResource(R.string.settings_lyrics_test_success, "%s")
                    val failedFmt = stringResource(R.string.settings_lyrics_test_failed, "%s")
                    ProviderTestConnectionButton(
                        isTesting = isTesting,
                        enabled = !isTesting && endpointUrl.isNotBlank(),
                        testResultText = testResultText,
                        testResultIsError = testResultIsError,
                        onClick = {
                            isTesting = true
                            testResultText = null
                            scope.launch {
                                val result = onTestConnection(endpointUrl)
                                val (msg, err) = formatConnectionTestResult(result, successFmt, failedFmt)
                                isTesting = false
                                testResultText = msg
                                testResultIsError = err
                            }
                        },
                    )
                }
                Material3SystemScrollbar(
                    scrollState = freeServerScroll,
                    alwaysVisible = true,
                    modifier = Modifier.matchParentSize(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        FreeTranslationServerProfile(
                            id = initial?.id.orEmpty(),
                            alias = alias.trim(),
                            endpointUrl = endpointUrl.trim(),
                        ),
                    )
                },
                enabled = canSave,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun ProviderTestConnectionButton(
    isTesting: Boolean,
    enabled: Boolean,
    testResultText: String?,
    testResultIsError: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = APP_DIALOG_BUTTON_SHAPE,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (isTesting) {
            ExpressiveLoadingIndicator(modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_lyrics_test_testing))
        } else {
            Icon(Icons.Outlined.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_lyrics_test_connection))
        }
    }

    testResultText?.let { status ->
        Text(
            text = status,
            style = MaterialTheme.typography.bodySmall,
            color = if (testResultIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun formatConnectionTestResult(
    result: Result<String>,
    successFmt: String,
    failedFmt: String,
): Pair<String, Boolean> = result.fold(
    onSuccess = { sample ->
        val shortSample = sample.trim().let { if (it.length > 24) "${it.take(24)}…" else it }
        successFmt.format(shortSample) to false
    },
    onFailure = { err ->
        val shortErr = err.message
            ?.lineSequence()
            ?.firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.take(80)
            ?: "Error"
        failedFmt.format(shortErr) to true
    },
)
