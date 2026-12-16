/**
 * WebDavDialogComponents — Account cards and server editor dialog composables for WebDAV management.
 *
 * @remarks
 * Renders account item cards ([WebDavAccountCard]) and modal server configuration dialogs ([WebDavAccountEditorDialog])
 * supporting server URL normalization, Basic Auth credential inputs, SSL toggles, and async connection testing.
 *
 * @see WebDavManagementScreen
 * @see WebDavAccount
 */
package com.quandot.musicplayer.feature.settings.ui.components

// External SDK / Jetpack / third-party libraries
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.quandot.musicplayer.R
import kotlinx.coroutines.launch

// Internal modules
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_FIELD_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavConnectionResult
import com.quandot.musicplayer.core.model.WebDavErrorKind

import com.quandot.musicplayer.feature.settings.ui.WebDavManagementScreen

// ═══ Timeout Constants ═══
internal const val DEFAULT_WEBDAV_TIMEOUT_SEC: Int = 15
internal val WEBDAV_TIMEOUT_OPTIONS_SEC: List<Int> = listOf(5, 10, 15, 30)

// ═══ Account Item Card ═══

/**
 * Account summary card displaying WebDAV alias, server URL, and folder scan count.
 */
@Composable
internal fun WebDavAccountCard(
    account: WebDavAccount,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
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
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Cloud,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = account.alias,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = account.serverUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.action_edit))
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val folderCountText = if (account.scanFolders.isEmpty()) {
                    stringResource(R.string.webdav_scan_folders_none)
                } else {
                    pluralStringResource(
                        R.plurals.webdav_scan_folders_count,
                        account.scanFolders.size,
                        account.scanFolders.size,
                    )
                }
                Text(
                    text = folderCountText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                if (account.allowSelfSignedSsl) {
                    AssistChip(
                        onClick = {},
                        label = { Text("Self-SSL", style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
        }
    }
}

// ═══ Add / Edit Server Dialog ═══

/**
 * Modal dialog for configuring WebDAV connection credentials, base URL path, and SSL options.
 */
@Composable
internal fun WebDavAccountEditorDialog(
    initial: WebDavAccount?,
    onDismiss: () -> Unit,
    onLoadPassword: suspend (String) -> String,
    onTestConnection: suspend (WebDavAccount, String, Boolean) -> WebDavConnectionResult,
    onSave: (WebDavAccount, String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var alias by remember(initial?.id) { mutableStateOf(initial?.alias.orEmpty()) }
    var serverUrl by remember(initial?.id) { mutableStateOf(initial?.serverUrl.orEmpty()) }
    var basePath by remember(initial?.id) { mutableStateOf(initial?.basePath ?: "/") }
    var username by remember(initial?.id) { mutableStateOf(initial?.username.orEmpty()) }
    var password by remember(initial?.id) { mutableStateOf("") }
    var passwordLoaded by remember(initial?.id) { mutableStateOf(initial == null) }
    var passwordEdited by remember(initial?.id) { mutableStateOf(false) }
    var passwordVisible by remember(initial?.id) { mutableStateOf(false) }
    var allowSelfSigned by remember(initial?.id) { mutableStateOf(initial?.allowSelfSignedSsl ?: false) }
    var timeoutSec by remember(initial?.id) { mutableIntStateOf(initial?.timeoutSeconds ?: DEFAULT_WEBDAV_TIMEOUT_SEC) }

    var isTesting by remember(initial?.id) { mutableStateOf(false) }
    var testResult by remember(initial?.id) { mutableStateOf<WebDavConnectionResult?>(null) }

    LaunchedEffect(initial?.id) {
        val accountId = initial?.id?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val storedPassword = onLoadPassword(accountId)
        if (!passwordEdited) {
            password = storedPassword
        }
        passwordLoaded = true
    }

    fun buildDraft(): WebDavAccount = WebDavAccount(
        id = initial?.id.orEmpty(),
        alias = alias.trim(),
        serverUrl = WebDavUrlUtils.normalizeServerUrl(serverUrl),
        basePath = WebDavUrlUtils.normalizeRemotePath(basePath),
        username = username.trim(),
        allowSelfSignedSsl = allowSelfSigned,
        timeoutSeconds = timeoutSec,
        scanFolders = initial?.scanFolders ?: emptyList(),
        enabled = initial?.enabled ?: true,
        createdAt = initial?.createdAt ?: 0L,
        lastSyncedAt = initial?.lastSyncedAt ?: 0L,
    )

    val isUrlValid = WebDavUrlUtils.normalizeServerUrl(serverUrl).isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        title = {
            Text(
                stringResource(
                    if (initial == null) R.string.webdav_add_server else R.string.webdav_edit_server,
                ),
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text(stringResource(R.string.webdav_field_alias)) },
                    singleLine = true,
                    shape = APP_DIALOG_FIELD_SHAPE,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = {
                        serverUrl = it
                        testResult = null
                    },
                    label = { Text(stringResource(R.string.webdav_field_url)) },
                    singleLine = true,
                    shape = APP_DIALOG_FIELD_SHAPE,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = basePath,
                    onValueChange = {
                        basePath = it
                        testResult = null
                    },
                    label = { Text(stringResource(R.string.webdav_field_base_path)) },
                    singleLine = true,
                    shape = APP_DIALOG_FIELD_SHAPE,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = {
                        username = it
                        testResult = null
                    },
                    label = { Text(stringResource(R.string.webdav_field_username)) },
                    singleLine = true,
                    shape = APP_DIALOG_FIELD_SHAPE,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        passwordEdited = true
                        testResult = null
                    },
                    label = { Text(stringResource(R.string.webdav_field_password)) },
                    singleLine = true,
                    shape = APP_DIALOG_FIELD_SHAPE,
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { allowSelfSigned = !allowSelfSigned },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.webdav_field_self_signed_ssl),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = stringResource(R.string.webdav_field_self_signed_ssl_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = allowSelfSigned,
                        onCheckedChange = { allowSelfSigned = it },
                    )
                }

                Text(
                    text = stringResource(R.string.webdav_field_timeout),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WEBDAV_TIMEOUT_OPTIONS_SEC.forEach { sec ->
                        val isSelected = timeoutSec == sec
                        FilterChip(
                            selected = isSelected,
                            onClick = { timeoutSec = sec },
                            label = {
                                Text(
                                    text = "${sec}s",
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = isSelected,
                                selectedBorderColor = MaterialTheme.colorScheme.primary,
                                selectedBorderWidth = 1.dp,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        isTesting = true
                        testResult = null
                        scope.launch {
                            val allowFallback = initial != null && !passwordLoaded && !passwordEdited
                            testResult = onTestConnection(buildDraft(), password, allowFallback)
                            isTesting = false
                        }
                    },
                    enabled = isUrlValid && !isTesting,
                    modifier = Modifier.fillMaxWidth(),
                    shape = APP_DIALOG_BUTTON_SHAPE,
                ) {
                    if (isTesting) {
                        ExpressiveLoadingIndicator(
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                    } else {
                        Icon(Icons.Outlined.NetworkCheck, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.webdav_test_connection))
                }

                testResult?.let { res ->
                    val isOk = res is WebDavConnectionResult.Success
                    val bannerColor = if (isOk) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                    } else {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                    }
                    val bannerText = when (res) {
                        is WebDavConnectionResult.Success -> stringResource(
                            R.string.webdav_test_success,
                            res.latencyMs,
                        )
                        is WebDavConnectionResult.Failure -> when (res.kind) {
                            WebDavErrorKind.UNAUTHORIZED -> stringResource(R.string.webdav_err_unauthorized)
                            WebDavErrorKind.NOT_FOUND -> stringResource(R.string.webdav_err_not_found)
                            WebDavErrorKind.SSL_ERROR -> stringResource(R.string.webdav_err_ssl)
                            WebDavErrorKind.TIMEOUT -> stringResource(R.string.webdav_err_timeout)
                            WebDavErrorKind.METHOD_NOT_ALLOWED -> stringResource(R.string.webdav_err_method_not_allowed)
                            WebDavErrorKind.INVALID_URL -> stringResource(R.string.webdav_err_invalid_url)
                            else -> "${stringResource(R.string.webdav_err_network)} (${res.detail})"
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = bannerColor,
                        border = BorderStroke(
                            1.dp,
                            if (isOk) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                            else MaterialTheme.colorScheme.error.copy(alpha = 0.4f),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = bannerText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isOk) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val passArg = if (initial != null && !passwordLoaded && !passwordEdited) {
                        null
                    } else {
                        password
                    }
                    onSave(buildDraft(), passArg)
                },
                enabled = isUrlValid,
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
