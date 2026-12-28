/** AudiophileDspScreen — Equalizer main menu hosting master switch and GEQ / PEQ navigation cards. */
package com.quandot.musicplayer.feature.dsp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Balance
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Equalizer
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.outlined.SurroundSound
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.AppDropdownMenu
import com.quandot.musicplayer.core.designsystem.components.FastDropdownMenuItem
import com.quandot.musicplayer.core.designsystem.components.ProvideNoRipple
import com.quandot.musicplayer.core.designsystem.components.noRippleClickable
import com.quandot.musicplayer.feature.dsp.ui.components.DspOutputDeviceBadge
import com.quandot.musicplayer.feature.dsp.ui.components.dspOutputDeviceIcon
import com.quandot.musicplayer.feature.dsp.ui.components.dspOutputDeviceLabel
import com.quandot.musicplayer.feature.dsp.ui.components.dspPresetDisplayName
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_SECTION_CARD_SHAPE
import com.quandot.musicplayer.feature.settings.ui.components.SettingsCategoryButton
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSubPageScaffold

import com.quandot.musicplayer.core.designsystem.theme.ParallaxSlideOverSlot
import com.quandot.musicplayer.core.designsystem.theme.parallaxUnderlay
import com.quandot.musicplayer.core.designsystem.theme.rememberAdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.rememberParallaxSlideOverState
import com.quandot.musicplayer.core.model.AudiophileDspConfig
import com.quandot.musicplayer.core.model.BUILT_IN_DSP_PRESETS
import com.quandot.musicplayer.core.model.BUILT_IN_PEQ_PRESETS
import com.quandot.musicplayer.core.model.CrossfeedPreset
import com.quandot.musicplayer.core.model.DspMenuModule
import com.quandot.musicplayer.core.model.DspOutputDevice
import com.quandot.musicplayer.core.model.DspPreset
import com.quandot.musicplayer.core.model.EqMode
import com.quandot.musicplayer.core.model.visibleDspModulesForDevice

// ═══ Equalizer Page Host ═══
private enum class DspSubPage {
    GRAPHIC_EQ,
    PARAMETRIC_EQ,
    COMPRESSOR,
    CROSSFEED,
    SURROUND,
    STEREO_TOOLS,
}

private data class DspMenuEntry(
    val key: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val title: String,
    val subtitle: String? = null,
    val selected: Boolean,
    val onClick: () -> Unit,
)

@Composable
internal fun AudiophileDspPage(
    viewModel: MusicViewModel,
    safeInsets: WindowInsets,
    safeStart: Dp,
    safeEnd: Dp,
    onBackClick: () -> Unit,
) {
    val dspConfig by viewModel.audiophileDspConfig.collectAsStateWithLifecycle()
    val connectedDevice by viewModel.dspConnectedOutputDevice.collectAsStateWithLifecycle()
    val selectedDevice by viewModel.dspSelectedOutputDevice.collectAsStateWithLifecycle()
    val customPresets by viewModel.customDspPresets.collectAsStateWithLifecycle()
    var activeSubPage by remember { mutableStateOf<DspSubPage?>(null) }
    var showProfileMenu by remember { mutableStateOf(false) }
    val slideState = rememberParallaxSlideOverState(initialOpen = false)
    val menuListState = rememberLazyListState()
    val isPreviewing = selectedDevice != connectedDevice
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    LaunchedEffect(Unit) {
        viewModel.refreshDspConnectedOutputDevice()
        viewModel.selectDspOutputDevice(viewModel.dspConnectedOutputDevice.value)
    }

    LaunchedEffect(selectedDevice, isPreviewing) {
        menuListState.scrollToItem(0)
        val visible = visibleDspModulesForDevice(selectedDevice)
        val invalid = when (activeSubPage) {
            DspSubPage.CROSSFEED -> DspMenuModule.CROSSFEED !in visible
            DspSubPage.SURROUND -> DspMenuModule.SURROUND !in visible
            DspSubPage.COMPRESSOR -> DspMenuModule.COMPRESSOR !in visible
            else -> false
        }
        if (invalid) activeSubPage = null
    }

    ProvideNoRipple {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .parallaxUnderlay(isRtl = isRtl) { slideState.underlayProgress },
            ) {
                SettingsSubPageScaffold(
                    title = stringResource(R.string.dsp_screen_title),
                    safeInsets = safeInsets,
                    safeStart = safeStart,
                    safeEnd = safeEnd,
                    resetHeaderKey = selectedDevice,
                    onBackClick = onBackClick,
                    actions = {
                        Box(modifier = Modifier.padding(end = 12.dp)) {
                            DspOutputDeviceBadge(
                                device = selectedDevice,
                                onClick = { showProfileMenu = true },
                            )
                            AppDropdownMenu(
                                expanded = showProfileMenu,
                                onDismissRequest = { showProfileMenu = false },
                            ) {
                                val colorScheme = MaterialTheme.colorScheme
                                listOf(
                                    DspOutputDevice.SPEAKER,
                                    DspOutputDevice.BLUETOOTH,
                                    DspOutputDevice.WIRED_HEADPHONES,
                                    DspOutputDevice.USB_DAC,
                                ).forEach { device ->
                                    val isConnected = device == connectedDevice
                                    val isSelected = device == selectedDevice
                                    val label = dspOutputDeviceLabel(device) +
                                        if (isConnected) " • ${stringResource(R.string.dsp_device_status_connected)}" else ""
                                    FastDropdownMenuItem(
                                        text = {
                                            Text(
                                                text = label,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isSelected) colorScheme.primary else colorScheme.onSurface,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = dspOutputDeviceIcon(device),
                                                contentDescription = null,
                                                tint = if (isSelected) colorScheme.primary else colorScheme.onSurfaceVariant,
                                            )
                                        },
                                        onClick = {
                                            showProfileMenu = false
                                            viewModel.selectDspOutputDevice(device)
                                        },
                                    )
                                }
                            }
                        }
                    },
                ) { contentModifier, contentPadding ->
                    AudiophileDspMenuContent(
                        dspConfig = dspConfig,
                        selectedDevice = selectedDevice,
                        connectedDevice = connectedDevice,
                        customPresets = customPresets,
                        onMasterToggle = { viewModel.setDspMasterEnabled(it) },
                        onSwitchBackToConnected = { viewModel.selectDspOutputDevice(connectedDevice) },
                        onOpenGraphicEq = { activeSubPage = DspSubPage.GRAPHIC_EQ },
                        onOpenParametricEq = { activeSubPage = DspSubPage.PARAMETRIC_EQ },
                        onOpenCompressor = { activeSubPage = DspSubPage.COMPRESSOR },
                        onOpenCrossfeed = { activeSubPage = DspSubPage.CROSSFEED },
                        onOpenSurround = { activeSubPage = DspSubPage.SURROUND },
                        onOpenStereoTools = { activeSubPage = DspSubPage.STEREO_TOOLS },
                        listState = menuListState,
                        contentPadding = contentPadding,
                        modifier = contentModifier,
                    )
                }
            }

            ParallaxSlideOverSlot(
                target = activeSubPage,
                state = slideState,
                onBack = { activeSubPage = null },
                backEnabled = activeSubPage != null,
            ) { page ->
                when (page) {
                    DspSubPage.GRAPHIC_EQ -> GraphicEqPage(
                        viewModel = viewModel,
                        safeInsets = safeInsets,
                        safeStart = safeStart,
                        safeEnd = safeEnd,
                        onBackClick = { activeSubPage = null },
                    )
                    DspSubPage.PARAMETRIC_EQ -> ParametricEqPage(
                        viewModel = viewModel,
                        safeInsets = safeInsets,
                        safeStart = safeStart,
                        safeEnd = safeEnd,
                        onBackClick = { activeSubPage = null },
                    )
                    DspSubPage.COMPRESSOR -> CompressorPage(
                        viewModel = viewModel,
                        safeInsets = safeInsets,
                        safeStart = safeStart,
                        safeEnd = safeEnd,
                        onBackClick = { activeSubPage = null },
                    )
                    DspSubPage.CROSSFEED -> CrossfeedPage(
                        viewModel = viewModel,
                        safeInsets = safeInsets,
                        safeStart = safeStart,
                        safeEnd = safeEnd,
                        onBackClick = { activeSubPage = null },
                    )
                    DspSubPage.SURROUND -> SurroundVirtualizerPage(
                        viewModel = viewModel,
                        safeInsets = safeInsets,
                        safeStart = safeStart,
                        safeEnd = safeEnd,
                        onBackClick = { activeSubPage = null },
                    )
                    DspSubPage.STEREO_TOOLS -> StereoToolsPage(
                        viewModel = viewModel,
                        safeInsets = safeInsets,
                        safeStart = safeStart,
                        safeEnd = safeEnd,
                        onBackClick = { activeSubPage = null },
                    )
                }
            }
        }
    }
}

// ═══ Sub-components ═══
@Composable
private fun AudiophileDspMenuContent(
    dspConfig: AudiophileDspConfig,
    selectedDevice: DspOutputDevice,
    connectedDevice: DspOutputDevice,
    customPresets: List<DspPreset>,
    onMasterToggle: (Boolean) -> Unit,
    onSwitchBackToConnected: () -> Unit,
    onOpenGraphicEq: () -> Unit,
    onOpenParametricEq: () -> Unit,
    onOpenCompressor: () -> Unit,
    onOpenCrossfeed: () -> Unit,
    onOpenSurround: () -> Unit,
    onOpenStereoTools: () -> Unit,
    listState: androidx.compose.foundation.lazy.LazyListState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val graphicActive = dspConfig.isEqModeActive(EqMode.GRAPHIC)
    val parametricActive = dspConfig.isEqModeActive(EqMode.PARAMETRIC)
    val customLabel = stringResource(R.string.dsp_preset_custom)

    val graphicPreset = remember(dspConfig.activeGraphicPresetId, customPresets) {
        (BUILT_IN_DSP_PRESETS + customPresets.filter { it.mode == EqMode.GRAPHIC })
            .firstOrNull { it.id == dspConfig.activeGraphicPresetId }
    }
    val parametricPreset = remember(dspConfig.activeParametricPresetId, customPresets) {
        (BUILT_IN_PEQ_PRESETS + customPresets.filter { it.mode == EqMode.PARAMETRIC })
            .firstOrNull { it.id == dspConfig.activeParametricPresetId }
    }

    val geqSubtitle = graphicPreset?.let { dspPresetDisplayName(it) } ?: customLabel
    val peqSubtitle = parametricPreset?.let { dspPresetDisplayName(it) } ?: customLabel

    val masterEnabled = dspConfig.masterEnabled
    val isPreviewing = selectedDevice != connectedDevice
    val layout = rememberAdaptiveLayoutInfo()

    val entries = visibleDspModulesForDevice(selectedDevice).map { module ->
        when (module) {
            DspMenuModule.GRAPHIC_EQ -> DspMenuEntry(
                key = "dsp_menu_graphic_eq",
                icon = Icons.Outlined.Equalizer,
                title = stringResource(R.string.dsp_geq_title),
                subtitle = geqSubtitle,
                selected = graphicActive,
                onClick = onOpenGraphicEq,
            )
            DspMenuModule.PARAMETRIC_EQ -> DspMenuEntry(
                key = "dsp_menu_parametric_eq",
                icon = Icons.Outlined.Tune,
                title = stringResource(R.string.dsp_peq_page_title),
                subtitle = peqSubtitle,
                selected = parametricActive,
                onClick = onOpenParametricEq,
            )
            DspMenuModule.COMPRESSOR -> DspMenuEntry(
                key = "dsp_menu_compressor",
                icon = Icons.Outlined.Compress,
                title = stringResource(R.string.dsp_compressor_title),
                selected = dspConfig.isCompressorActive(),
                onClick = onOpenCompressor,
            )
            DspMenuModule.CROSSFEED -> DspMenuEntry(
                key = "dsp_menu_crossfeed",
                icon = Icons.Outlined.Headphones,
                title = stringResource(R.string.dsp_crossfeed_title),
                subtitle = crossfeedPresetLabel(
                    CrossfeedPreset.match(dspConfig.crossfeedCutoffHz, dspConfig.crossfeedFeedDb),
                ),
                selected = masterEnabled && dspConfig.crossfeedEnabled,
                onClick = onOpenCrossfeed,
            )
            DspMenuModule.SURROUND -> DspMenuEntry(
                key = "dsp_menu_surround",
                icon = Icons.Outlined.SurroundSound,
                title = stringResource(R.string.dsp_surround_title),
                subtitle = surroundPresetLabel(dspConfig.surroundPreset),
                selected = masterEnabled && dspConfig.surroundEnabled,
                onClick = onOpenSurround,
            )
            DspMenuModule.STEREO_TOOLS -> DspMenuEntry(
                key = "dsp_menu_stereo_tools",
                icon = Icons.Outlined.Balance,
                title = stringResource(R.string.dsp_stereo_tools_title),
                selected = dspConfig.hasStereoToolsActive(),
                onClick = onOpenStereoTools,
            )
        }
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.TopCenter,
    ) {
        val useTwoColumns = layout.screenWidthDp >= 600
        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = 1040.dp)
                .fillMaxSize(),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isPreviewing) {
                item(key = "dsp_preview_banner") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SETTINGS_SECTION_CARD_SHAPE)
                            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f), SETTINGS_SECTION_CARD_SHAPE)
                            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.dsp_device_preview_banner,
                                dspOutputDeviceLabel(selectedDevice),
                                dspOutputDeviceLabel(connectedDevice),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onSwitchBackToConnected) {
                            Text(
                                text = stringResource(
                                    R.string.dsp_device_switch_back,
                                    dspOutputDeviceLabel(connectedDevice),
                                ),
                            )
                        }
                    }
                }
            }
            item(key = "dsp_master_switch") {
                MasterSwitchCard(
                    enabled = masterEnabled,
                    onToggle = onMasterToggle,
                )
            }
            if (useTwoColumns) {
                items(
                    items = entries.chunked(2),
                    key = { row -> row.joinToString("_") { it.key } },
                    contentType = { "dsp_menu_row" },
                ) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        row.forEach { entry ->
                            Box(modifier = Modifier.weight(1f)) {
                                SettingsCategoryButton(
                                    icon = entry.icon,
                                    title = entry.title,
                                    subtitle = entry.subtitle,
                                    selected = entry.selected,
                                    enabled = masterEnabled,
                                    onClick = entry.onClick,
                                )
                            }
                        }
                        if (row.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            } else {
                items(
                    items = entries,
                    key = { it.key },
                    contentType = { "dsp_menu_item" },
                ) { entry ->
                    SettingsCategoryButton(
                        icon = entry.icon,
                        title = entry.title,
                        subtitle = entry.subtitle,
                        selected = entry.selected,
                        enabled = masterEnabled,
                        onClick = entry.onClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun MasterSwitchCard(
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
                text = stringResource(R.string.dsp_master_switch_title),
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
