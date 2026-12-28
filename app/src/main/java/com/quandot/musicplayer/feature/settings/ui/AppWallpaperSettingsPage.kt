/** AppWallpaperSettingsPage — Dedicated nested settings page for custom app wallpaper configuration. */
package com.quandot.musicplayer.feature.settings.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_SECTION_CARD_SHAPE
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSubPageScaffold

import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion

// ═══ Public / Screen Entry ═══

@Composable
internal fun AppWallpaperSettingsPage(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()
    val wallpaperStateHolder = viewModel.appWallpaperState.collectAsStateWithLifecycle()
    var isUpdatingWallpaper by remember { mutableStateOf(value = false) }

    val handlePickedWallpaperUri: (Uri?) -> Unit = { selectedUri ->
        if (selectedUri != null) {
            coroutineScope.launch {
                isUpdatingWallpaper = true
                try {
                    val saved = viewModel.setAppWallpaperFromUri(selectedUri)
                    Toast.makeText(
                        context,
                        resources.getString(
                            if (saved) R.string.toast_app_wallpaper_updated else R.string.toast_app_wallpaper_error,
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                } finally {
                    isUpdatingWallpaper = false
                }
            }
        }
    }

    val pickWallpaperMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        handlePickedWallpaperUri(uri)
    }

    val pickWallpaperDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        handlePickedWallpaperUri(uri)
    }

    val openWallpaperPicker: () -> Unit = {
        runCatching {
            pickWallpaperMediaLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        }.onFailure {
            runCatching {
                pickWallpaperDocumentLauncher.launch(arrayOf("image/*"))
            }.onFailure { err ->
                PDLog.e(PDLog.UI, "WALLPAPER_PICKER_ERR", "err=${err.message}", err)
                Toast.makeText(
                    context,
                    resources.getString(R.string.toast_app_wallpaper_error),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    val listState = rememberLazyListState()

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_app_wallpaper_title),
        safeInsets = safeInsets,
        safeStart = safeStart,
        safeEnd = safeEnd,
        onBackClick = onBackClick,
    ) { contentModifier, contentPadding ->
        val enabled by remember(wallpaperStateHolder) {
            derivedStateOf { wallpaperStateHolder.value.enabled }
        }
        val wallpaperAnimEnabled = LocalMotionConfig.current.value.animationsEnabled

        LazyColumn(
            state = listState,
            modifier = contentModifier,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "app_wallpaper_master_switch") {
                AppWallpaperMasterSwitchCard(
                    enabled = enabled,
                    onToggle = { viewModel.setAppWallpaperEnabled(it) },
                )
            }
            item(key = "app_wallpaper_controls") {
                AnimatedVisibility(
                    visible = enabled,
                    enter = M3Motion.expandableEnter(wallpaperAnimEnabled),
                    exit = M3Motion.expandableExit(wallpaperAnimEnabled),
                ) {
                    AppWallpaperControlsCard(
                        wallpaperStateHolder = wallpaperStateHolder,
                        isUpdating = isUpdatingWallpaper,
                        onPickImage = openWallpaperPicker,
                        onPreviewTransparency = { viewModel.previewAppWallpaperTransparency(it) },
                        onCommitTransparency = { viewModel.commitAppWallpaperTransparency(it) },
                        onRemoveImage = {
                            viewModel.clearAppWallpaper()
                            Toast.makeText(
                                context,
                                resources.getString(R.string.toast_app_wallpaper_removed),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                }
            }
        }
    }
}

// ═══ Sub-components ═══

@Composable
private fun AppWallpaperMasterSwitchCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val cardContainer = if (enabled) {
        colorScheme.secondaryContainer.copy(alpha = 0.45f)
    } else {
        colorScheme.surfaceContainerLow
    }
    val cardBorder = if (enabled) {
        colorScheme.primary.copy(alpha = 0.28f)
    } else {
        colorScheme.outlineVariant.copy(alpha = 0.28f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SETTINGS_SECTION_CARD_SHAPE)
            .background(cardContainer, SETTINGS_SECTION_CARD_SHAPE)
            .border(1.dp, cardBorder, SETTINGS_SECTION_CARD_SHAPE)
            .noRippleClickable { onToggle(!enabled) }
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_app_wallpaper_master_switch_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
            )
        }
    }
}

@Composable
private fun AppWallpaperControlsCard(
    wallpaperStateHolder: State<AppWallpaperState>,
    isUpdating: Boolean,
    onPickImage: () -> Unit,
    onPreviewTransparency: (Float) -> Unit,
    onCommitTransparency: (Float) -> Unit,
    onRemoveImage: () -> Unit,
) {
    val hasWallpaper by remember(wallpaperStateHolder) {
        derivedStateOf { wallpaperStateHolder.value.hasWallpaper }
    }
    val bitmap by remember(wallpaperStateHolder) {
        derivedStateOf { wallpaperStateHolder.value.bitmap }
    }

    var sliderTransparency by remember {
        mutableFloatStateOf(wallpaperStateHolder.value.transparency)
    }
    var isDragging by remember { mutableStateOf(value = false) }

    LaunchedEffect(wallpaperStateHolder) {
        snapshotFlow { wallpaperStateHolder.value.transparency }.collect { persisted ->
            if (!isDragging) {
                sliderTransparency = persisted
            }
        }
    }

    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colorScheme.surfaceContainerLow, SETTINGS_SECTION_CARD_SHAPE)
            .border(
                width = 1.dp,
                color = colorScheme.outlineVariant.copy(alpha = 0.28f),
                shape = SETTINGS_SECTION_CARD_SHAPE,
            )
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(164.dp)
                .clip(WALLPAPER_PREVIEW_SHAPE)
                .background(colorScheme.surface)
                .border(
                    width = 1.dp,
                    color = colorScheme.outlineVariant.copy(alpha = 0.45f),
                    shape = WALLPAPER_PREVIEW_SHAPE,
                ),
            contentAlignment = Alignment.Center,
        ) {
            bitmap?.let { bmp ->
                Image(
                    bitmap = bmp,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = (1f - sliderTransparency).coerceIn(0f, 1f)
                        },
                )
            }

            Column(
                modifier = Modifier.padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_app_wallpaper_preview_text),
                    style = typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                if (isUpdating) {
                    ExpressiveLoadingIndicator(modifier = Modifier.size(24.dp))
                } else if (!hasWallpaper) {
                    Text(
                        text = stringResource(R.string.settings_app_wallpaper_empty_hint),
                        style = typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        AppWallpaperTransparencyControls(
            transparencyProvider = { sliderTransparency },
            enabled = hasWallpaper && !isUpdating,
            onValueChange = { snapped ->
                isDragging = true
                sliderTransparency = snapped
                onPreviewTransparency(snapped)
            },
        ) {
            isDragging = false
            onCommitTransparency(sliderTransparency)
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (!hasWallpaper) {
            FilledTonalButton(
                onClick = onPickImage,
                enabled = !isUpdating,
                shape = WALLPAPER_BUTTON_SHAPE,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AddPhotoAlternate,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = stringResource(R.string.settings_app_wallpaper_pick))
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = onPickImage,
                    enabled = !isUpdating,
                    shape = WALLPAPER_BUTTON_SHAPE,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.settings_app_wallpaper_change),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = onRemoveImage,
                    enabled = !isUpdating,
                    shape = WALLPAPER_BUTTON_SHAPE,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = colorScheme.error,
                    ),
                    border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.45f)),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.settings_app_wallpaper_remove),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
