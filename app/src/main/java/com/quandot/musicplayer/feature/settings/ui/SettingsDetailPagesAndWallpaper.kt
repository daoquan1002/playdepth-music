/**
 * SettingsDetailPagesAndWallpaper — USB DAC telemetry page, lyrics provider manager, and wallpaper card.
 *
 * @remarks
 * Isolates live wallpaper transparency dragging behind a [State] holder + `snapshotFlow` + draw-phase
 * [graphicsLayer] read so 60fps slider scrubs never recompose the wallpaper preview image or card
 * action buttons. Also triggers initial USB DAC telemetry refresh asynchronously in [LaunchedEffect].
 *
 * @see SettingsScreen
 * @see AppWallpaperState
 */
package com.quandot.musicplayer.feature.settings.ui

// External SDK / Jetpack / third-party libraries
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.designsystem.components.CircleBackButton
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.ExpressiveLoadingIndicator
import com.quandot.musicplayer.core.designsystem.components.usbDacStatisticsItems

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.core.designsystem.theme.AppWallpaperState
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_PILL_SHAPE
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_SECTION_CARD_SHAPE

// ═══ Constants & Shapes ═══
private val WALLPAPER_HEADER_ROW_SHAPE = RoundedCornerShape(16.dp)
private val WALLPAPER_PREVIEW_SHAPE = RoundedCornerShape(20.dp)
private val WALLPAPER_BUTTON_SHAPE = RoundedCornerShape(16.dp)
private val PROVIDER_CARD_SHAPE = RoundedCornerShape(24.dp)

// ═══ USB DAC Telemetry Sub-Page ═══

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UsbDacStatisticsPage(
    audioOutputState: AudioOutputUiState,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onRefresh: () -> Unit,
    onBackClick: () -> Unit,
) {
    LaunchedEffect(Unit) {
        onRefresh()
    }

    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface),
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.settings_usb_stats_screen_title),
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
            actions = {
                CircleIconButton(
                    onClick = onRefresh,
                    icon = Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.usb_stats_refresh),
                    modifier = Modifier.padding(end = 12.dp),
                )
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
                start = safeStart,
                end = safeEnd,
                top = 6.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            usbDacStatisticsItems(audioOutputState = audioOutputState)
        }
    }
}

// ═══ App Wallpaper Settings Card ═══

@Composable
internal fun AppWallpaperSettingsCard(
    wallpaperStateHolder: State<AppWallpaperState>,
    isUpdating: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onPickImage: () -> Unit,
    onPreviewTransparency: (Float) -> Unit,
    onCommitTransparency: (Float) -> Unit,
    onRemoveImage: () -> Unit,
) {
    val enabled by remember(wallpaperStateHolder) {
        derivedStateOf { wallpaperStateHolder.value.enabled }
    }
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
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(WALLPAPER_HEADER_ROW_SHAPE)
                .clickable { onEnabledChange(!enabled) }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Wallpaper,
                contentDescription = null,
                tint = colorScheme.onSurface,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.settings_app_wallpaper_title),
                style = typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
            )
        }

        val wallpaperAnimEnabled = LocalMotionConfig.current.value.animationsEnabled
        AnimatedVisibility(
            visible = enabled,
            enter = M3Motion.simpleFadeIn(110, wallpaperAnimEnabled),
            exit = M3Motion.simpleFadeOut(85, wallpaperAnimEnabled),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    color = colorScheme.outlineVariant.copy(alpha = 0.28f),
                    modifier = Modifier.padding(top = 12.dp, bottom = 14.dp),
                )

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
    }
}

@Composable
private fun AppWallpaperTransparencyControls(
    transparencyProvider: () -> Float,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    val sliderTransparency = transparencyProvider()
    val transparencyPercent = (sliderTransparency * 100f).roundToInt().coerceIn(0, 100)
    val colorScheme = MaterialTheme.colorScheme

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.settings_app_wallpaper_transparency_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurface,
        )
        Box(
            modifier = Modifier.background(
                color = colorScheme.primary.copy(alpha = 0.14f),
                shape = SETTINGS_PILL_SHAPE,
            ),
        ) {
            Text(
                text = "$transparencyPercent%",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = colorScheme.primary,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }

    Slider(
        value = sliderTransparency,
        onValueChange = { raw ->
            val snapped = ((raw * 100f).roundToInt() / 100f).coerceIn(0f, 1f)
            onValueChange(snapped)
        },
        onValueChangeFinished = onValueChangeFinished,
        valueRange = 0f..1f,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
}

// ═══ Lyrics Providers Sub-Page ═══

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsProvidersPage(
    providers: List<LyricsProviderConfig>,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onToggleEnabled: (String, Boolean) -> Unit,
    onMoveProvider: (String, Int) -> Unit,
    onBackClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val cardColor = colorScheme.surfaceContainerLow
    val inactiveBorderColor = colorScheme.outlineVariant.copy(alpha = 0.28f)
    val activeBorderColor = colorScheme.primary.copy(alpha = 0.25f)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface),
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.settings_lyrics_providers_screen_title),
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
                containerColor = colorScheme.surface,
            ),
        )

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .windowInsetsPadding(safeInsets.only(WindowInsetsSides.Bottom)),
            contentPadding = PaddingValues(
                start = safeStart,
                end = safeEnd,
                top = 6.dp,
                bottom = 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "providers_info_header", contentType = "providers_info_header") {
                Text(
                    text = stringResource(R.string.settings_lyrics_providers_info),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(PROVIDER_CARD_SHAPE)
                        .background(cardColor)
                        .border(1.dp, inactiveBorderColor, PROVIDER_CARD_SHAPE)
                        .padding(16.dp),
                )
            }

            itemsIndexed(
                items = providers,
                key = { _, p -> p.id },
                contentType = { _, _ -> "lyrics_provider" },
            ) { idx, provider ->
                LyricsProviderCard(
                    provider = provider,
                    index = idx,
                    totalCount = providers.size,
                    cardColor = cardColor,
                    borderColor = if (provider.enabled) activeBorderColor else inactiveBorderColor,
                    onToggleEnabled = { enabled -> onToggleEnabled(provider.id, enabled) },
                    onMoveUp = { onMoveProvider(provider.id, -1) },
                    onMoveDown = { onMoveProvider(provider.id, 1) },
                )
            }
        }
    }
}

@Composable
private fun LyricsProviderCard(
    provider: LyricsProviderConfig,
    index: Int,
    totalCount: Int,
    cardColor: Color,
    borderColor: Color,
    onToggleEnabled: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PROVIDER_CARD_SHAPE)
            .background(cardColor)
            .border(1.dp, borderColor, PROVIDER_CARD_SHAPE)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "${index + 1}. ${provider.name}",
                    style = typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Text(
                    text = provider.baseUrl,
                    style = typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Switch(
                checked = provider.enabled,
                onCheckedChange = onToggleEnabled,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onMoveUp,
                enabled = index > 0,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.settings_lyrics_providers_move_up),
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(
                onClick = onMoveDown,
                enabled = index < (totalCount - 1),
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.settings_lyrics_providers_move_down),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
