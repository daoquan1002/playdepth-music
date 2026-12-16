/**
 * UpdateAvailableDialog — Application update notification dialog with changelog release notes.
 *
 * @remarks
 * Displays changelog notes and download browser links for new app versions. Handles forced update locks
 * by disabling dismiss gestures when `updateInfo.forceUpdate` is true.
 *
 * @see UpdateInfo
 * @see AppDialogInfrastructure
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.network.UpdateInfo

// ═══ Update Available Dialog ═══

/**
 * Modal dialog presenting release notes and download links for newly published app releases.
 */
@Composable
fun UpdateAvailableDialog(
    updateInfo: UpdateInfo,
    onDismiss: (skipVersion: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val changelogText = updateInfo.changelog.ifBlank {
        stringResource(R.string.update_dialog_default_changelog)
    }

    AlertDialog(
        onDismissRequest = {
            if (!updateInfo.forceUpdate) {
                onDismiss(false)
            }
        },
        modifier = Modifier.appDialogWidth(),
        properties = DialogProperties(
            dismissOnBackPress = !updateInfo.forceUpdate,
            dismissOnClickOutside = !updateInfo.forceUpdate,
            usePlatformDefaultWidth = false,
        ),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
        icon = {
            Icon(
                imageVector = Icons.Outlined.SystemUpdate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            SyncDialogSystemBars()
            Text(
                text = stringResource(R.string.update_dialog_title, updateInfo.versionName),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = changelogText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, updateInfo.downloadUrl.toUri()).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.update_dialog_browser_error),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    if (!updateInfo.forceUpdate) {
                        onDismiss(false)
                    }
                },
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(text = stringResource(R.string.update_dialog_download))
            }
        },
        dismissButton = if (!updateInfo.forceUpdate) {
            {
                TextButton(
                    onClick = { onDismiss(true) },
                    shape = APP_DIALOG_BUTTON_SHAPE,
                ) {
                    Text(text = stringResource(R.string.update_dialog_skip))
                }
            }
        } else {
            null
        },
    )
}
