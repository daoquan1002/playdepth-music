/** EqActionDialogs — Shared Material 3 top bar, pill actions, inactive-mode banner, and dialogs for GEQ/PEQ. */
package com.quandot.musicplayer.feature.dsp.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BluetoothAudio
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_FIELD_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.Material3SystemScrollbar
import com.quandot.musicplayer.core.designsystem.components.SyncDialogSystemBars
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.core.designsystem.components.rememberIsScrollable
import com.quandot.musicplayer.core.model.DspOutputDevice
import com.quandot.musicplayer.core.model.DspPreset
import com.quandot.musicplayer.core.model.PRESET_ID_FLAT
import com.quandot.musicplayer.core.model.PRESET_ID_PEQ_FLAT
import com.quandot.musicplayer.core.model.parseLocalizedFloat
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_PILL_SHAPE

// ═══ Constants ═══
internal val EQ_TOP_BAR_HEIGHT = 56.dp
internal val EQ_DEVICE_BADGE_HEIGHT = 40.dp
internal val EQ_ACTION_HEIGHT = 40.dp
internal val EQ_ROW_SHAPE = RoundedCornerShape(14.dp)
internal val EQ_PREVIEW_BOX_SHAPE = RoundedCornerShape(14.dp)
internal val EQ_DIALOG_SHAPE = RoundedCornerShape(28.dp)
internal const val CUSTOM_PRESET_ROW_KEY = "__custom_preset_row__"

// ═══ Output Device Badge, Top Bar & Action Strip ═══
@Composable
internal fun dspPresetDisplayName(preset: DspPreset): String =
    if ((preset.id == PRESET_ID_FLAT) || (preset.id == PRESET_ID_PEQ_FLAT)) {
        stringResource(R.string.dsp_preset_default)
    } else {
        preset.name
    }

internal fun dspOutputDeviceIcon(device: DspOutputDevice): ImageVector = when (device) {
    DspOutputDevice.SPEAKER -> Icons.Outlined.Speaker
    DspOutputDevice.WIRED_HEADPHONES -> Icons.Outlined.Headphones
    DspOutputDevice.BLUETOOTH -> Icons.Outlined.BluetoothAudio
    DspOutputDevice.USB_DAC -> Icons.Outlined.Usb
}

@Composable
internal fun dspOutputDeviceLabel(device: DspOutputDevice): String = when (device) {
    DspOutputDevice.SPEAKER -> stringResource(R.string.dsp_device_speaker)
    DspOutputDevice.WIRED_HEADPHONES -> stringResource(R.string.dsp_device_wired)
    DspOutputDevice.BLUETOOTH -> stringResource(R.string.dsp_device_bluetooth)
    DspOutputDevice.USB_DAC -> stringResource(R.string.dsp_device_usb_dac)
}

/** Output device profile badge matching [CircleBackButton]'s 40 dp height and surface fill. */
@Composable
internal fun DspOutputDeviceBadge(
    device: DspOutputDevice,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val clickMod = if (onClick != null) Modifier.noRippleClickable(onClick = onClick) else Modifier
    Row(
        modifier = modifier
            .height(EQ_DEVICE_BADGE_HEIGHT)
            .clip(SETTINGS_PILL_SHAPE)
            .background(colorScheme.surfaceContainer, SETTINGS_PILL_SHAPE)
            .then(clickMod)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = dspOutputDeviceIcon(device),
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = dspOutputDeviceLabel(device),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Greys out and intercepts every pointer event on its content when disabled. */
@Composable
internal fun EqDisableableContent(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier.graphicsLayer { alpha = if (enabled) 1f else 0.38f }) {
        content()
        if (!enabled) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EqCompactTopBar(
    title: String,
    safeInsets: WindowInsets,
    enabled: Boolean,
    resetEnabled: Boolean,
    resetContentDescription: String,
    onBackClick: () -> Unit,
    onResetClick: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
) {
    TopAppBar(
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            CircleBackButton(onClick = onBackClick, modifier = Modifier.padding(start = 12.dp, end = 6.dp))
        },
        actions = {
            CircleIconButton(
                onClick = onResetClick,
                icon = Icons.Outlined.Refresh,
                contentDescription = resetContentDescription,
                enabled = resetEnabled,
                size = 38.dp,
                iconSize = 19.dp,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Switch(checked = enabled, onCheckedChange = onToggleEnabled, modifier = Modifier.padding(end = 12.dp))
        },
        expandedHeight = EQ_TOP_BAR_HEIGHT,
        windowInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
        ),
    )
}

@Composable
internal fun EqActionPillRow(
    activePresetLabel: String,
    hasActivePreset: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onPresetClick: () -> Unit,
    onSaveClick: () -> Unit,
    onImportClick: () -> Unit,
    onShareClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val highlighted = hasActivePreset && enabled
    val bg = if (highlighted) colorScheme.secondaryContainer else colorScheme.surfaceContainerLow
    val border = if (highlighted) colorScheme.primary.copy(alpha = 0.35f) else colorScheme.outlineVariant.copy(alpha = 0.45f)
    val fg = if (highlighted) colorScheme.onSecondaryContainer else colorScheme.onSurface
    val actionBorderColor = colorScheme.outlineVariant.copy(alpha = 0.45f)

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(EQ_ACTION_HEIGHT)
                .clip(SETTINGS_PILL_SHAPE)
                .background(bg, SETTINGS_PILL_SHAPE)
                .border(1.dp, border, SETTINGS_PILL_SHAPE)
                .noRippleClickable(enabled = enabled, onClick = onPresetClick)
                .padding(start = 16.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = activePresetLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = fg.copy(alpha = 0.78f),
                modifier = Modifier.size(18.dp),
            )
        }

        val actionIcons = listOf(
            Triple(Icons.Outlined.Save, stringResource(R.string.dsp_pill_save), onSaveClick),
            Triple(Icons.Outlined.FileOpen, stringResource(R.string.dsp_pill_import), onImportClick),
            Triple(Icons.Outlined.Share, stringResource(R.string.dsp_pill_share), onShareClick),
        )
        actionIcons.forEach { (icon, desc, onClick) ->
            CircleIconButton(
                onClick = onClick,
                icon = icon,
                contentDescription = desc,
                enabled = enabled,
                size = EQ_ACTION_HEIGHT,
                iconSize = 19.dp,
                containerColor = colorScheme.surfaceContainerLow,
                contentColor = colorScheme.onSurface,
                modifier = Modifier.border(1.dp, actionBorderColor, CircleShape),
            )
        }
    }
}

// ═══ Preset Picker & Save Dialogs ═══
@Composable
internal fun EqPresetPickerDialog(
    title: String,
    presets: List<DspPreset>,
    selectedPresetId: String?,
    onSelect: (DspPreset) -> Unit,
    onSelectCustom: () -> Unit,
    onDeleteCustom: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val listState = rememberLazyListState()
    val showScrollbar = rememberIsScrollable(listState)
    val customSelected = (selectedPresetId == null) || presets.none { it.id == selectedPresetId }
    val customLabel = stringResource(R.string.dsp_preset_custom)
    val firstPreset = presets.firstOrNull()
    val remainingPresets = if (presets.size > 1) presets.drop(1) else emptyList()

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = EQ_DIALOG_SHAPE,
        title = {
            SyncDialogSystemBars()
            Text(text = title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        },
        text = {
            Box(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().padding(end = if (showScrollbar) 16.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (firstPreset != null) {
                        item(key = firstPreset.id) {
                            EqPresetRow(
                                label = dspPresetDisplayName(firstPreset),
                                selected = firstPreset.id == selectedPresetId,
                                canDelete = !firstPreset.isBuiltIn,
                                onClick = { onSelect(firstPreset); onDismiss() },
                                onDelete = { onDeleteCustom(firstPreset.id) },
                            )
                        }
                    }
                    item(key = CUSTOM_PRESET_ROW_KEY) {
                        EqPresetRow(
                            label = customLabel,
                            selected = customSelected,
                            canDelete = false,
                            onClick = { onSelectCustom(); onDismiss() },
                            onDelete = {},
                        )
                    }
                    items(items = remainingPresets, key = { it.id }, contentType = { "eq_preset" }) { preset ->
                        EqPresetRow(
                            label = dspPresetDisplayName(preset),
                            selected = preset.id == selectedPresetId,
                            canDelete = !preset.isBuiltIn,
                            onClick = { onSelect(preset); onDismiss() },
                            onDelete = { onDeleteCustom(preset.id) },
                        )
                    }
                }
                Material3SystemScrollbar(listState = listState, alwaysVisible = true, modifier = Modifier.matchParentSize())
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = APP_DIALOG_BUTTON_SHAPE) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}

@Composable
internal fun EqPresetRow(
    label: String,
    selected: Boolean,
    canDelete: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(EQ_ROW_SHAPE)
            .background(if (selected) colorScheme.secondaryContainer.copy(alpha = 0.80f) else Color.Transparent, EQ_ROW_SHAPE)
            .noRippleClickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) colorScheme.onSecondaryContainer else colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(imageVector = Icons.Outlined.Check, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(18.dp))
        }
        if (canDelete) {
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = stringResource(R.string.dsp_action_delete_preset),
                    tint = colorScheme.error,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun EqSavePresetDialog(
    initialName: String = "",
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    var name by remember { mutableStateOf(initialName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = EQ_DIALOG_SHAPE,
        title = {
            SyncDialogSystemBars()
            Text(text = stringResource(R.string.dsp_save_preset_dialog_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.dsp_save_preset_hint)) },
                shape = APP_DIALOG_FIELD_SHAPE,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = APP_DIALOG_BUTTON_SHAPE) { Text(stringResource(R.string.action_cancel)) }
        },
        confirmButton = {
            Button(
                onClick = {
                    val clean = name.trim()
                    if (clean.isNotEmpty()) { onSave(clean); onDismiss() }
                },
                enabled = name.trim().isNotEmpty(),
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.dsp_pill_save))
            }
        },
    )
}

// ═══ Import, Share & Exact Numeric Dialogs ═══
@Composable
internal fun EqImportDialog(
    title: String,
    hintText: String? = null,
    onImportText: (rawText: String, presetName: String?) -> String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colorScheme = MaterialTheme.colorScheme
    var rawText by remember { mutableStateOf("") }
    var presetName by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var importJob by remember { mutableStateOf<Job?>(null) }

    val filePicker = rememberLauncherForActivityResult(contract = ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importJob?.cancel()
        importJob = scope.launch {
            val content = try {
                withContext(Dispatchers.IO) {
                    val maxBytes = 512 * 1024
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8 * 1024)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > maxBytes) error("File exceeds 512 KB limit")
                            out.write(buf, 0, n)
                        }
                        String(out.toByteArray(), Charsets.UTF_8)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                errorMessage = t.message
                null
            }
            if (content != null) {
                rawText = content
                errorMessage = null
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = EQ_DIALOG_SHAPE,
        title = {
            SyncDialogSystemBars()
            Text(text = title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!hintText.isNullOrBlank()) {
                    Text(text = hintText, style = MaterialTheme.typography.bodySmall, color = colorScheme.onSurfaceVariant)
                }
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("text/*", "*/*")) },
                    shape = APP_DIALOG_BUTTON_SHAPE,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(imageVector = Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.dsp_autoeq_pick_file))
                }
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.dsp_autoeq_preset_name_optional)) },
                    shape = APP_DIALOG_FIELD_SHAPE,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it; errorMessage = null },
                    label = { Text(stringResource(R.string.dsp_autoeq_paste_hint)) },
                    minLines = 4,
                    maxLines = 7,
                    shape = APP_DIALOG_FIELD_SHAPE,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!errorMessage.isNullOrBlank()) {
                    Text(text = errorMessage.orEmpty(), style = MaterialTheme.typography.labelSmall, color = colorScheme.error)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = APP_DIALOG_BUTTON_SHAPE) { Text(stringResource(R.string.action_cancel)) }
        },
        confirmButton = {
            Button(
                onClick = {
                    val err = onImportText(rawText, presetName.trim().ifEmpty { null })
                    if (err == null) onDismiss() else errorMessage = err
                },
                enabled = rawText.isNotBlank(),
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.dsp_pill_import))
            }
        },
    )
}

@Composable
internal fun EqShareDialog(
    title: String,
    exportText: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val copiedToast = stringResource(R.string.dsp_autoeq_copied)

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = EQ_DIALOG_SHAPE,
        title = {
            SyncDialogSystemBars()
            Text(text = title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val previewScroll = rememberScrollState()
                val showScrollbar = rememberIsScrollable(previewScroll)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 260.dp)
                        .background(colorScheme.surfaceContainer, EQ_PREVIEW_BOX_SHAPE)
                        .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.35f), EQ_PREVIEW_BOX_SHAPE),
                ) {
                    Text(
                        text = exportText.trimEnd(),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(previewScroll)
                            .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = if (showScrollbar) 24.dp else 12.dp),
                    )
                    Material3SystemScrollbar(
                        scrollState = previewScroll,
                        alwaysVisible = true,
                        modifier = Modifier.matchParentSize().padding(top = 4.dp, bottom = 4.dp, end = 4.dp),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cb?.setPrimaryClip(ClipData.newPlainText(title, exportText))
                            Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
                        },
                        shape = APP_DIALOG_BUTTON_SHAPE,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(imageVector = Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = stringResource(R.string.dsp_autoeq_copy_short), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Button(
                        onClick = {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, title)
                                putExtra(Intent.EXTRA_TEXT, exportText)
                            }
                            runCatching { context.startActivity(Intent.createChooser(shareIntent, title)) }
                        },
                        shape = APP_DIALOG_BUTTON_SHAPE,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(imageVector = Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = stringResource(R.string.dsp_pill_share), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shape = APP_DIALOG_BUTTON_SHAPE) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
internal fun EqExactNumberDialog(
    title: String,
    initialValue: Float,
    minValue: Float,
    maxValue: Float,
    unitSuffix: String,
    decimals: Int = 1,
    onConfirm: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val fmt = remember(decimals) { "%.${decimals}f" }
    var text by remember(initialValue, fmt) { mutableStateOf(String.format(Locale.US, fmt, initialValue)) }
    val parsed = parseLocalizedFloat(text)
    val valid = (parsed != null) && (parsed in minValue..maxValue)

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = colorScheme.surfaceContainerHigh,
        shape = EQ_DIALOG_SHAPE,
        title = {
            SyncDialogSystemBars()
            Text(text = title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    isError = !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    suffix = if (unitSuffix.isNotEmpty()) { { Text(unitSuffix) } } else null,
                    shape = APP_DIALOG_FIELD_SHAPE,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = String.format(Locale.US, "$fmt – $fmt%s", minValue, maxValue, if (unitSuffix.isNotEmpty()) " $unitSuffix" else ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (valid) colorScheme.onSurfaceVariant else colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shape = APP_DIALOG_BUTTON_SHAPE) { Text(stringResource(R.string.action_cancel)) }
        },
        confirmButton = {
            Button(
                onClick = {
                    if ((parsed != null) && (parsed in minValue..maxValue)) { onConfirm(parsed); onDismiss() }
                },
                enabled = valid,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.dsp_action_apply))
            }
        },
    )
}
