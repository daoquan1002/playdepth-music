/** SettingsDetailPagesAndWallpaper — USB DAC telemetry page, lyrics provider manager, and wallpaper card. */
package com.quandot.musicplayer.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.designsystem.components.CircleIconButton
import com.quandot.musicplayer.core.designsystem.components.usbDacStatisticsItems
import com.quandot.musicplayer.core.designsystem.components.usbDacStatisticsPrimaryItems
import com.quandot.musicplayer.core.designsystem.components.usbDacStatisticsSecondaryItems
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.model.LyricsProviderConfig
import com.quandot.musicplayer.feature.settings.ui.components.CollapsingSettingsTopAppBar
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_PILL_SHAPE
import com.quandot.musicplayer.feature.settings.ui.components.SettingsNavBarBackground
import com.quandot.musicplayer.feature.settings.ui.components.rememberIsTabletSettingsViewport
import com.quandot.musicplayer.feature.settings.ui.components.rememberSettingsTopAppBarScrollBehavior
import com.quandot.musicplayer.feature.settings.ui.components.rememberUseCompactSettingsHeader

// ═══ Constants & Shapes ═══
internal val WALLPAPER_PREVIEW_SHAPE = RoundedCornerShape(20.dp)

internal val WALLPAPER_BUTTON_SHAPE = RoundedCornerShape(16.dp)

internal val PROVIDER_CARD_SHAPE = RoundedCornerShape(24.dp)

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
    val layout = rememberAdaptiveLayoutInfo()
    val useCompactHeader = rememberUseCompactSettingsHeader()
    val isTabletViewport = rememberIsTabletSettingsViewport()
    val listState = rememberLazyListState()
    val scrollBehavior = rememberSettingsTopAppBarScrollBehavior()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface)
            .then(
                if (!useCompactHeader) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                else Modifier,
            ),
    ) {
        CollapsingSettingsTopAppBar(
            title = stringResource(R.string.settings_usb_stats_screen_title),
            safeInsets = safeInsets,
            scrollBehavior = scrollBehavior,
            onBackClick = onBackClick,
            actions = {
                CircleIconButton(
                    onClick = onRefresh,
                    icon = Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.usb_stats_refresh),
                    modifier = Modifier.padding(end = 12.dp),
                )
            },
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val useTwoPane = isTabletViewport && (layout.screenWidthDp >= 600)
            if (useTwoPane) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentPadding = PaddingValues(start = safeStart, top = 6.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        usbDacStatisticsPrimaryItems(audioOutputState = audioOutputState)
                    }
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentPadding = PaddingValues(end = safeEnd, top = 6.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        usbDacStatisticsSecondaryItems(audioOutputState = audioOutputState)
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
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

        SettingsNavBarBackground()
    }
}

// ═══ App Wallpaper Transparency Controls ═══
@Composable
internal fun AppWallpaperTransparencyControls(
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

    val transparencyTarget = sliderTransparency.coerceIn(0f, 1f)
    val interactionSource = remember { MutableInteractionSource() }
    val isDragged by interactionSource.collectIsDraggedAsState()
    var sliderValue by remember { mutableFloatStateOf(transparencyTarget) }
    LaunchedEffect(transparencyTarget, isDragged) {
        if (!isDragged && (sliderValue != transparencyTarget)) {
            sliderValue = transparencyTarget
        }
    }
    Slider(
        value = sliderValue,
        onValueChange = { raw ->
            val snapped = ((raw * 100f).roundToInt() / 100f).coerceIn(0f, 1f)
            sliderValue = snapped
            onValueChange(snapped)
        },
        onValueChangeFinished = onValueChangeFinished,
        enabled = enabled,
        valueRange = 0f..1f,
        interactionSource = interactionSource,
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
    val useCompactHeader = rememberUseCompactSettingsHeader()
    val listState = rememberLazyListState()
    val scrollBehavior = rememberSettingsTopAppBarScrollBehavior()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface)
            .then(
                if (!useCompactHeader) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                else Modifier,
            ),
    ) {
        CollapsingSettingsTopAppBar(
            title = stringResource(R.string.settings_lyrics_providers_screen_title),
            safeInsets = safeInsets,
            scrollBehavior = scrollBehavior,
            onBackClick = onBackClick,
        )

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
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

        SettingsNavBarBackground()
    }
}

@Composable
internal fun LyricsProviderCard(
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
