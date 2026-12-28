/** WebDavDialogComponents — Account cards and server editor dialog composables for WebDAV management. */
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
import androidx.compose.material3.OutlinedSecureTextField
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.launch
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_FIELD_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.Material3SystemScrollbar
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.components.rememberIsScrollable
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavConnectionResult
import com.quandot.musicplayer.core.model.WebDavErrorKind
import com.quandot.musicplayer.core.model.WebDavServerCertificateInfo
import com.quandot.musicplayer.core.network.webdav.WebDavTlsPinning
import com.quandot.musicplayer.core.network.webdav.WebDavUrlUtils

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
                    val host = WebDavUrlUtils.extractOriginHost(account.serverUrl)
                    if (account.needsSslCertConfirmation(host)) {
                        AssistChip(
                            onClick = onEdit,
                            label = {
                                Text(
                                    stringResource(R.string.webdav_ssl_reconfirm_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                        )
                    } else if (account.hasValidSslPinForHost(host)) {
                        AssistChip(
                            onClick = onEdit,
                            label = {
                                Text(
                                    stringResource(R.string.webdav_ssl_pinned_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                        )
                    }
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
    val passwordState = remember(initial?.id) { TextFieldState("") }
    var loadedPassword by remember(initial?.id) { mutableStateOf("") }
    val password = passwordState.text.toString()
    var passwordLoaded by remember(initial?.id) { mutableStateOf(initial == null) }
    var passwordEdited by remember(initial?.id) { mutableStateOf(false) }
    var passwordVisible by remember(initial?.id) { mutableStateOf(false) }
    var allowSelfSigned by remember(initial?.id) { mutableStateOf(initial?.allowSelfSignedSsl ?: false) }
    var timeoutSec by remember(initial?.id) { mutableIntStateOf(initial?.timeoutSeconds ?: DEFAULT_WEBDAV_TIMEOUT_SEC) }
    var pinnedCertSha256 by remember(initial?.id) { mutableStateOf(initial?.pinnedCertSha256) }
    var pinnedCertHost by remember(initial?.id) { mutableStateOf(initial?.pinnedCertHost) }
    var pinnedCertSubject by remember(initial?.id) { mutableStateOf(initial?.pinnedCertSubject) }
    var pinnedCertDerBase64 by remember(initial?.id) { mutableStateOf(initial?.pinnedCertDerBase64) }

    var isTesting by remember(initial?.id) { mutableStateOf(false) }
    var testResult by remember(initial?.id) { mutableStateOf<WebDavConnectionResult?>(null) }
    var pendingTofuCert by remember(initial?.id) { mutableStateOf<WebDavServerCertificateInfo?>(null) }
    var saveAfterTofuPin by remember(initial?.id) { mutableStateOf(false) }

    fun clearDraftPin() {
        pinnedCertSha256 = null
        pinnedCertHost = null
        pinnedCertSubject = null
        pinnedCertDerBase64 = null
    }

    LaunchedEffect(initial?.id) {
        val accountId = initial?.id?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val storedPassword = onLoadPassword(accountId)
        loadedPassword = storedPassword
        if (!passwordEdited) {
            passwordState.setTextAndPlaceCursorAtEnd(storedPassword)
        }
        passwordLoaded = true
    }

    LaunchedEffect(passwordState, passwordLoaded, loadedPassword) {
        snapshotFlow { passwordState.text.toString() }
            .collect { current ->
                if (passwordLoaded && !passwordEdited && current != loadedPassword) {
                    passwordEdited = true
                    testResult = null
                } else if (passwordEdited && testResult != null) {
                    testResult = null
                }
            }
    }

    fun buildDraft(
        sha256: String? = pinnedCertSha256,
        host: String? = pinnedCertHost,
        subject: String? = pinnedCertSubject,
        derBase64: String? = pinnedCertDerBase64,
    ): WebDavAccount {
        val normUrl = WebDavUrlUtils.normalizeServerUrl(serverUrl)
        val originHost = WebDavUrlUtils.extractOriginHost(normUrl)
        val keepPin = allowSelfSigned &&
            !sha256.isNullOrBlank() &&
            !derBase64.isNullOrBlank() &&
            !originHost.isNullOrBlank() &&
            host.equals(originHost, ignoreCase = true)
        return WebDavAccount(
            id = initial?.id.orEmpty(),
            alias = alias.trim(),
            serverUrl = normUrl,
            basePath = WebDavUrlUtils.normalizeRemotePath(basePath),
            username = username.trim(),
            allowSelfSignedSsl = allowSelfSigned,
            timeoutSeconds = timeoutSec,
            scanFolders = initial?.scanFolders ?: emptyList(),
            enabled = initial?.enabled ?: true,
            createdAt = initial?.createdAt ?: 0L,
            lastSyncedAt = initial?.lastSyncedAt ?: 0L,
            pinnedCertSha256 = if (keepPin) sha256 else null,
            pinnedCertHost = if (keepPin) host else null,
            pinnedCertSubject = if (keepPin) subject else null,
            pinnedCertDerBase64 = if (keepPin) derBase64 else null,
        )
    }

    val normalizedUrl = WebDavUrlUtils.normalizeServerUrl(serverUrl)
    val currentOriginHost = WebDavUrlUtils.extractOriginHost(normalizedUrl)
    val isUrlValid = normalizedUrl.isNotBlank()
    val hasActivePinForHost = allowSelfSigned &&
        !pinnedCertSha256.isNullOrBlank() &&
        !pinnedCertDerBase64.isNullOrBlank() &&
        !currentOriginHost.isNullOrBlank() &&
        pinnedCertHost.equals(currentOriginHost, ignoreCase = true)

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
            val formScroll = rememberScrollState()
            Box(modifier = Modifier.fillMaxWidth()) {
                val showScrollbar = rememberIsScrollable(formScroll)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(formScroll)
                        .padding(end = if (showScrollbar) 16.dp else 0.dp),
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
                            val nextHost = WebDavUrlUtils.extractOriginHost(WebDavUrlUtils.normalizeServerUrl(it))
                            if (!pinnedCertHost.isNullOrBlank() && !pinnedCertHost.equals(nextHost, ignoreCase = true)) {
                                clearDraftPin()
                            }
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
                    OutlinedSecureTextField(
                        state = passwordState,
                        label = { Text(stringResource(R.string.webdav_field_password)) },
                        shape = APP_DIALOG_FIELD_SHAPE,
                        textObfuscationMode = if (passwordVisible) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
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
                            .clickable {
                                val next = !allowSelfSigned
                                allowSelfSigned = next
                                if (!next) clearDraftPin()
                                testResult = null
                            },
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
                            onCheckedChange = { next ->
                                allowSelfSigned = next
                                if (!next) clearDraftPin()
                                testResult = null
                            },
                        )
                    }

                    if (allowSelfSigned && normalizedUrl.startsWith("https://", ignoreCase = true)) {
                        val statusText = if (hasActivePinForHost) {
                            stringResource(
                                R.string.webdav_ssl_pinned_status,
                                WebDavTlsPinning.shortenFingerprint(pinnedCertSha256.orEmpty()),
                            )
                        } else {
                            stringResource(R.string.webdav_ssl_pin_required_hint)
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hasActivePinForHost) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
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
                            saveAfterTofuPin = false
                            testResult = null
                            scope.launch {
                                val allowFallback = initial != null && !passwordLoaded && !passwordEdited
                                val res = onTestConnection(buildDraft(), password, allowFallback)
                                if (res is WebDavConnectionResult.UntrustedCertificate) {
                                    pendingTofuCert = res.certificate
                                } else {
                                    testResult = res
                                }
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
                        if (res is WebDavConnectionResult.UntrustedCertificate) {
                            return@let
                        }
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
                            is WebDavConnectionResult.UntrustedCertificate -> ""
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
                    val passArg = if (initial != null && !passwordLoaded && !passwordEdited) {
                        null
                    } else {
                        password
                    }
                    val draft = buildDraft()
                    if (draft.needsSslCertConfirmation(currentOriginHost)) {
                        isTesting = true
                        saveAfterTofuPin = true
                        testResult = null
                        scope.launch {
                            val allowFallback = initial != null && !passwordLoaded && !passwordEdited
                            val res = onTestConnection(draft, password, allowFallback)
                            isTesting = false
                            when (res) {
                                is WebDavConnectionResult.Success -> onSave(draft, passArg)
                                is WebDavConnectionResult.UntrustedCertificate -> pendingTofuCert = res.certificate
                                is WebDavConnectionResult.Failure -> {
                                    saveAfterTofuPin = false
                                    testResult = res
                                }
                            }
                        }
                    } else {
                        onSave(draft, passArg)
                    }
                },
                enabled = isUrlValid && !isTesting,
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

    pendingTofuCert?.let { certInfo ->
        WebDavSslPinConfirmDialog(
            certificate = certInfo,
            onDismiss = {
                pendingTofuCert = null
                saveAfterTofuPin = false
            },
            onConfirmPin = {
                val shouldSave = saveAfterTofuPin
                pinnedCertSha256 = certInfo.sha256Fingerprint
                pinnedCertHost = certInfo.host
                pinnedCertSubject = certInfo.subject
                pinnedCertDerBase64 = certInfo.derBase64
                pendingTofuCert = null
                saveAfterTofuPin = false
                val updatedDraft = buildDraft(
                    sha256 = certInfo.sha256Fingerprint,
                    host = certInfo.host,
                    subject = certInfo.subject,
                    derBase64 = certInfo.derBase64,
                )
                val passArg = if (initial != null && !passwordLoaded && !passwordEdited) {
                    null
                } else {
                    password
                }
                if (shouldSave) {
                    onSave(updatedDraft, passArg)
                } else {
                    isTesting = true
                    testResult = null
                    scope.launch {
                        val allowFallback = initial != null && !passwordLoaded && !passwordEdited
                        testResult = onTestConnection(updatedDraft, password, allowFallback)
                        isTesting = false
                    }
                }
            },
        )
    }
}

// ═══ TOFU Certificate Pinning Confirmation Dialog ═══
@Composable
private fun WebDavSslPinConfirmDialog(
    certificate: WebDavServerCertificateInfo,
    onDismiss: () -> Unit,
    onConfirmPin: () -> Unit,
) {
    val dateRange = remember(certificate.validFromEpochMs, certificate.validUntilEpochMs) {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val from = if (certificate.validFromEpochMs > 0L) fmt.format(Date(certificate.validFromEpochMs)) else "—"
        val until = if (certificate.validUntilEpochMs > 0L) fmt.format(Date(certificate.validUntilEpochMs)) else "—"
        "$from → $until"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        title = {
            Text(
                text = stringResource(R.string.webdav_ssl_pin_title),
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.webdav_ssl_pin_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CertificateMetaRow(stringResource(R.string.webdav_ssl_pin_host), certificate.host)
                CertificateMetaRow(
                    stringResource(R.string.webdav_ssl_pin_subject),
                    certificate.subject.ifBlank { "—" },
                )
                CertificateMetaRow(
                    stringResource(R.string.webdav_ssl_pin_issuer),
                    certificate.issuer.ifBlank { "—" },
                )
                CertificateMetaRow(stringResource(R.string.webdav_ssl_pin_validity), dateRange)
                Text(
                    text = stringResource(R.string.webdav_ssl_pin_fingerprint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = certificate.sha256Fingerprint,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirmPin,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.webdav_ssl_pin_confirm))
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
private fun CertificateMetaRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
