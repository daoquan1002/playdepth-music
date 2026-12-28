/** SettingsAppearanceAndPlaybackPages — Appearance and Playback settings sub-pages & selectors. */
package com.quandot.musicplayer.feature.settings.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.LocaleUtils
import com.quandot.musicplayer.core.designsystem.theme.AdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.model.AutoPlayConnectMode
import com.quandot.musicplayer.core.model.KeepScreenOnMode
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.NowPlayingStyle
import com.quandot.musicplayer.core.model.PlaybackOptionsSnapshot
import com.quandot.musicplayer.core.model.SessionRestoreMode
import com.quandot.musicplayer.core.model.TrackTapAction
import com.quandot.musicplayer.feature.settings.ui.components.SettingsActionRow
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSectionCard
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedPill
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSelectorRow
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSingleChoiceDialog
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSwitchRow

// ═══ Constants ═══
internal const val THEME_SYSTEM = "system"

internal const val THEME_LIGHT = "light"

internal const val THEME_DARK = "dark"

internal const val APP_CONTENT_TYPE_SECTION_CARD = "settings_section_card"

// ═══ Shared Segmented Setting Helper ═══
@Composable
internal fun SettingsLabeledSegmentedGroup(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    description: String? = null,
    caption: String? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
        color = colorScheme.onSurface,
    )
    if (!description.isNullOrBlank()) {
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
    } else {
        Spacer(modifier = Modifier.height(8.dp))
    }
    SettingsSegmentedPill(
        options = options,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
    )
    if (!caption.isNullOrBlank()) {
        Text(
            text = caption,
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

// ═══ Appearance Sub-Page ═══
@Composable
internal fun AppearanceSubPageContent(
    viewModel: MusicViewModel,
    layout: AdaptiveLayoutInfo,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    onOpenAppWallpaper: () -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "appearance_theme_color_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
            AppearanceThemeAndColorCard(
                viewModel = viewModel,
                onOpenAppWallpaper = onOpenAppWallpaper,
            )
        }
        item(key = "now_playing_style_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
            NowPlayingStyleCard(viewModel = viewModel, isTablet = layout.isTabletOrExpanded)
        }
    }
}

@Composable
internal fun AppearanceThemeAndColorCard(
    viewModel: MusicViewModel,
    onOpenAppWallpaper: () -> Unit,
) {
    val context = LocalContext.current
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val colorTheme by viewModel.colorTheme.collectAsStateWithLifecycle()
    val amoledMode by viewModel.amoledMode.collectAsStateWithLifecycle()
    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(
        title = stringResource(R.string.settings_look_and_feel_title),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        SettingsLabeledSegmentedGroup(
            title = stringResource(R.string.settings_theme_title),
            options = listOf(
                stringResource(R.string.settings_theme_system),
                stringResource(R.string.settings_theme_light),
                stringResource(R.string.settings_theme_dark),
            ),
            selectedIndex = when (themeMode) {
                THEME_LIGHT -> 1
                THEME_DARK -> 2
                else -> 0
            },
            onSelect = { idx ->
                viewModel.setThemeMode(
                    when (idx) {
                        1 -> THEME_LIGHT
                        2 -> THEME_DARK
                        else -> THEME_SYSTEM
                    },
                )
            },
        )

        Spacer(modifier = Modifier.height(14.dp))

        val availableColorThemes = remember { AppColorTheme.availableEntries() }
        SettingsLabeledSegmentedGroup(
            title = stringResource(R.string.settings_color_theme_title),
            options = availableColorThemes.map { theme ->
                stringResource(
                    when (theme) {
                        AppColorTheme.GOLD -> R.string.settings_color_theme_gold
                        AppColorTheme.COBALT -> R.string.settings_color_theme_cobalt
                        AppColorTheme.MONET -> R.string.settings_color_theme_monet
                    },
                )
            },
            selectedIndex = availableColorThemes.indexOf(colorTheme).coerceAtLeast(0),
            onSelect = { idx ->
                availableColorThemes.getOrNull(idx)?.let { viewModel.setColorTheme(it) }
            },
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_amoled_title),
            subtitle = stringResource(R.string.settings_amoled_desc),
            checked = amoledMode,
        ) { viewModel.setAmoledMode(it) }

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_app_wallpaper_title),
            trailingContent = {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                )
            },
            onClick = onOpenAppWallpaper,
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            HorizontalDivider(
                color = dividerColor,
                modifier = Modifier.padding(vertical = 4.dp),
            )
            val currentLanguageLabel by produceState(
                initialValue = remember { formatDisplayLanguage(Locale.getDefault()) },
                key1 = context,
            ) {
                value = withContext(AppDispatchers.backgroundWorker) {
                    formatDisplayLanguage(LocaleUtils.getResolvedLocale(context))
                }
            }
            SettingsActionRow(
                icon = null,
                title = stringResource(R.string.settings_language_title),
                subtitle = currentLanguageLabel,
                trailingContent = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = colorScheme.onSurfaceVariant,
                    )
                },
            ) {
                val intent = Intent(Settings.ACTION_APP_LOCALE_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                }
                runCatching { context.startActivity(intent) }
            }
        }
    }
}

@Composable
internal fun NowPlayingStyleCard(
    viewModel: MusicViewModel,
    isTablet: Boolean,
) {
    val nowPlayingStyle by viewModel.nowPlayingStyle.collectAsStateWithLifecycle()
    val nowPlayingBlendStyle by viewModel.nowPlayingBlendStyle.collectAsStateWithLifecycle()
    val nowPlayingSeekbarStyle by viewModel.nowPlayingSeekbarStyle.collectAsStateWithLifecycle()
    val nowPlayingShowTrackBadges by viewModel.nowPlayingShowTrackBadges.collectAsStateWithLifecycle()
    val nowPlayingAudioReactiveBg by viewModel.nowPlayingAudioReactiveBg.collectAsStateWithLifecycle()

    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)
    val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled

    SettingsSectionCard(
        title = stringResource(R.string.settings_now_playing_style_title),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        SettingsSegmentedPill(
            options = listOf(
                stringResource(R.string.settings_now_playing_style_modern),
                stringResource(R.string.settings_now_playing_style_classic),
            ),
            selectedIndex = if (nowPlayingStyle == NowPlayingStyle.MODERN) 0 else 1,
            onSelect = { idx ->
                viewModel.setNowPlayingStyle(if (idx == 0) NowPlayingStyle.MODERN else NowPlayingStyle.CLASSIC)
            },
        )

        Text(
            text = stringResource(
                when {
                    isTablet && (nowPlayingStyle == NowPlayingStyle.MODERN) ->
                        R.string.settings_now_playing_style_modern_desc_tablet
                    isTablet -> R.string.settings_now_playing_style_classic_desc_tablet
                    nowPlayingStyle == NowPlayingStyle.MODERN -> R.string.settings_now_playing_style_modern_desc
                    else -> R.string.settings_now_playing_style_classic_desc
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 10.dp),
        )

        AnimatedVisibility(
            visible = nowPlayingStyle == NowPlayingStyle.MODERN,
            enter = M3Motion.expandableEnter(animationsEnabled),
            exit = M3Motion.expandableExit(animationsEnabled),
        ) {
            Column {
                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(top = 14.dp, bottom = 12.dp),
                )

                SettingsLabeledSegmentedGroup(
                    title = stringResource(R.string.settings_now_playing_blend_title),
                    options = listOf(
                        stringResource(R.string.settings_now_playing_blend_linear),
                        stringResource(R.string.settings_now_playing_blend_curved),
                    ),
                    selectedIndex = if (nowPlayingBlendStyle == NowPlayingBlendStyle.LINEAR) 0 else 1,
                    onSelect = { idx ->
                        viewModel.setNowPlayingBlendStyle(
                            if (idx == 0) NowPlayingBlendStyle.LINEAR else NowPlayingBlendStyle.CURVED,
                        )
                    },
                    caption = stringResource(
                        if (nowPlayingBlendStyle == NowPlayingBlendStyle.LINEAR) {
                            R.string.settings_now_playing_blend_linear_desc
                        } else {
                            R.string.settings_now_playing_blend_curved_desc
                        },
                    ),
                )
            }
        }

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(top = 14.dp, bottom = 12.dp),
        )

        SettingsLabeledSegmentedGroup(
            title = stringResource(R.string.settings_now_playing_seekbar_title),
            options = listOf(
                stringResource(R.string.settings_now_playing_seekbar_slider),
                stringResource(R.string.settings_now_playing_seekbar_wavy),
            ),
            selectedIndex = if (nowPlayingSeekbarStyle == NowPlayingSeekbarStyle.SLIDER) 0 else 1,
            onSelect = { idx ->
                viewModel.setNowPlayingSeekbarStyle(
                    if (idx == 0) NowPlayingSeekbarStyle.SLIDER else NowPlayingSeekbarStyle.WAVY,
                )
            },
            caption = stringResource(
                if (nowPlayingSeekbarStyle == NowPlayingSeekbarStyle.SLIDER) {
                    R.string.settings_now_playing_seekbar_slider_desc
                } else {
                    R.string.settings_now_playing_seekbar_wavy_desc
                },
            ),
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_now_playing_badges_title),
            subtitle = stringResource(R.string.settings_now_playing_badges_desc),
            checked = nowPlayingShowTrackBadges,
        ) { viewModel.setNowPlayingShowTrackBadges(it) }

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 4.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_now_playing_audio_reactive_bg_title),
            subtitle = stringResource(
                if (animationsEnabled) {
                    R.string.settings_now_playing_audio_reactive_bg_desc
                } else {
                    R.string.settings_now_playing_audio_reactive_bg_reduced_motion
                },
            ),
            checked = nowPlayingAudioReactiveBg && animationsEnabled,
            enabled = animationsEnabled,
        ) { viewModel.setNowPlayingAudioReactiveBg(it) }
    }
}

// ═══ Playback Sub-Page ═══
internal enum class PlaybackSelectorDialog {
    SESSION_RESTORE,
    TRACK_TAP_ACTION,
    AUTO_PLAY_CONNECT,
    KEEP_SCREEN_ON,
}

@Composable
internal fun PlaybackSubPageContent(
    viewModel: MusicViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
) {
    val playbackOptions by viewModel.playbackOptions.collectAsStateWithLifecycle()
    var activeSelector by remember { mutableStateOf<PlaybackSelectorDialog?>(null) }

    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "playback_queue_controls_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
            PlaybackQueueControlsCard(
                viewModel = viewModel,
                sessionRestoreMode = playbackOptions.sessionRestoreMode,
                trackTapAction = playbackOptions.trackTapAction,
                headsetControlsEnabled = playbackOptions.headsetControlsEnabled,
                onSelectSessionRestore = { activeSelector = PlaybackSelectorDialog.SESSION_RESTORE },
                onSelectTrackTap = { activeSelector = PlaybackSelectorDialog.TRACK_TAP_ACTION },
            )
        }
        item(key = "playback_device_focus_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
            PlaybackDeviceFocusCard(
                viewModel = viewModel,
                autoPlayConnectMode = playbackOptions.autoPlayConnectMode,
                pauseOnDisconnect = playbackOptions.pauseOnDisconnect,
                onSelectAutoPlay = { activeSelector = PlaybackSelectorDialog.AUTO_PLAY_CONNECT },
            )
        }
        item(key = "playback_display_card", contentType = APP_CONTENT_TYPE_SECTION_CARD) {
            PlaybackDisplayCard(
                keepScreenOnMode = playbackOptions.keepScreenOnMode,
                onSelectKeepScreenOn = { activeSelector = PlaybackSelectorDialog.KEEP_SCREEN_ON },
            )
        }
    }

    activeSelector?.let { dialogType ->
        PlaybackOptionSelectorDialogHost(
            dialogType = dialogType,
            playbackOptions = playbackOptions,
            viewModel = viewModel,
            onDismiss = { activeSelector = null },
        )
    }
}

@Composable
internal fun PlaybackQueueControlsCard(
    viewModel: MusicViewModel,
    sessionRestoreMode: SessionRestoreMode,
    trackTapAction: TrackTapAction,
    headsetControlsEnabled: Boolean,
    onSelectSessionRestore: () -> Unit,
    onSelectTrackTap: () -> Unit,
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
    SettingsSectionCard(title = stringResource(R.string.settings_pb_card_queue_title)) {
        Spacer(modifier = Modifier.height(6.dp))
        SettingsSelectorRow(
            title = stringResource(R.string.settings_pb_restore_title),
            selectedLabel = sessionRestoreLabel(sessionRestoreMode),
            onClick = onSelectSessionRestore,
        )
        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 4.dp))
        SettingsSelectorRow(
            title = stringResource(R.string.settings_pb_tap_action_title),
            selectedLabel = trackTapActionLabel(trackTapAction),
            onClick = onSelectTrackTap,
        )
        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 4.dp))
        SettingsSwitchRow(
            title = stringResource(R.string.settings_pb_headset_buttons_title),
            subtitle = stringResource(R.string.settings_pb_headset_buttons_desc),
            checked = headsetControlsEnabled,
            onCheckedChange = { viewModel.setHeadsetControlsEnabled(it) },
        )
    }
}

@Composable
internal fun PlaybackDeviceFocusCard(
    viewModel: MusicViewModel,
    autoPlayConnectMode: AutoPlayConnectMode,
    pauseOnDisconnect: Boolean,
    onSelectAutoPlay: () -> Unit,
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
    SettingsSectionCard(title = stringResource(R.string.settings_pb_card_device_title)) {
        Spacer(modifier = Modifier.height(6.dp))
        SettingsSelectorRow(
            title = stringResource(R.string.settings_autoplay_title),
            selectedLabel = autoPlayConnectLabel(autoPlayConnectMode),
            onClick = onSelectAutoPlay,
        )
        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 4.dp))
        SettingsSwitchRow(
            title = stringResource(R.string.settings_pb_pause_disconnect_title),
            subtitle = stringResource(R.string.settings_pb_pause_disconnect_desc),
            checked = pauseOnDisconnect,
            onCheckedChange = { viewModel.setPauseOnDisconnect(it) },
        )
    }
}

@SuppressLint("BatteryLife")
@Composable
internal fun PlaybackDisplayCard(
    keepScreenOnMode: KeepScreenOnMode,
    onSelectKeepScreenOn: () -> Unit,
) {
    val context = LocalContext.current
    val powerManager = remember(context) { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
    var isIgnoringBatteryOpt by remember { mutableStateOf(value = true) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    DisposableEffect(lifecycleOwner, powerManager, context) {
        fun refreshBatteryOpt() {
            val pm = powerManager ?: return
            val packageName = context.packageName
            scope.launch(AppDispatchers.backgroundWorker) {
                val ignored = runCatching { pm.isIgnoringBatteryOptimizations(packageName) }.getOrElse { true }
                withContext(Dispatchers.Main.immediate) { isIgnoringBatteryOpt = ignored }
            }
        }
        refreshBatteryOpt()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshBatteryOpt()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val colorScheme = MaterialTheme.colorScheme
    SettingsSectionCard(title = stringResource(R.string.settings_pb_card_display_title)) {
        Spacer(modifier = Modifier.height(6.dp))
        SettingsSelectorRow(
            title = stringResource(R.string.settings_keep_screen_title),
            selectedLabel = keepScreenOnLabel(keepScreenOnMode),
            onClick = onSelectKeepScreenOn,
        )
        HorizontalDivider(
            color = colorScheme.outlineVariant.copy(alpha = 0.28f),
            modifier = Modifier.padding(vertical = 4.dp),
        )
        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_battery_opt_title),
            subtitle = stringResource(
                if (isIgnoringBatteryOpt) R.string.settings_battery_opt_exempt
                else R.string.settings_battery_opt_restricted,
            ),
            iconTint = if (isIgnoringBatteryOpt) colorScheme.primary else colorScheme.error,
            onClick = {
                try {
                    val reqIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = "package:${context.packageName}".toUri()
                    }
                    context.startActivity(reqIntent)
                } catch (_: Throwable) {
                    runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                }
            },
        )
    }
}

@Composable
internal fun PlaybackOptionSelectorDialogHost(
    dialogType: PlaybackSelectorDialog,
    playbackOptions: PlaybackOptionsSnapshot,
    viewModel: MusicViewModel,
    onDismiss: () -> Unit,
) {
    when (dialogType) {
        PlaybackSelectorDialog.SESSION_RESTORE -> {
            val modes = SessionRestoreMode.entries
            SettingsSingleChoiceDialog(
                title = stringResource(R.string.settings_pb_restore_title),
                options = modes.map { sessionRestoreLabel(it) },
                selectedIndex = modes.indexOf(playbackOptions.sessionRestoreMode).coerceAtLeast(0),
                onSelect = { idx -> viewModel.setSessionRestoreMode(modes[idx]) },
                onDismiss = onDismiss,
            )
        }
        PlaybackSelectorDialog.TRACK_TAP_ACTION -> {
            val modes = TrackTapAction.entries
            SettingsSingleChoiceDialog(
                title = stringResource(R.string.settings_pb_tap_action_title),
                options = modes.map { trackTapActionLabel(it) },
                selectedIndex = modes.indexOf(playbackOptions.trackTapAction).coerceAtLeast(0),
                onSelect = { idx -> viewModel.setTrackTapAction(modes[idx]) },
                onDismiss = onDismiss,
            )
        }
        PlaybackSelectorDialog.AUTO_PLAY_CONNECT -> {
            val modes = AutoPlayConnectMode.entries
            SettingsSingleChoiceDialog(
                title = stringResource(R.string.settings_autoplay_title),
                options = modes.map { autoPlayConnectLabel(it) },
                selectedIndex = modes.indexOf(playbackOptions.autoPlayConnectMode).coerceAtLeast(0),
                onSelect = { idx -> viewModel.setAutoPlayConnectMode(modes[idx]) },
                onDismiss = onDismiss,
            )
        }
        PlaybackSelectorDialog.KEEP_SCREEN_ON -> {
            val modes = KeepScreenOnMode.entries
            SettingsSingleChoiceDialog(
                title = stringResource(R.string.settings_keep_screen_title),
                options = modes.map { keepScreenOnLabel(it) },
                selectedIndex = modes.indexOf(playbackOptions.keepScreenOnMode).coerceAtLeast(0),
                onSelect = { idx -> viewModel.setKeepScreenOnMode(modes[idx]) },
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
internal fun sessionRestoreLabel(mode: SessionRestoreMode): String = stringResource(
    when (mode) {
        SessionRestoreMode.OFF -> R.string.settings_pb_restore_off
        SessionRestoreMode.RESTORE_QUEUE_AND_POSITION -> R.string.settings_pb_restore_queue
        SessionRestoreMode.RESTORE_AND_PLAY -> R.string.settings_pb_restore_play
    },
)

@Composable
internal fun trackTapActionLabel(action: TrackTapAction): String = stringResource(
    when (action) {
        TrackTapAction.PLAY_LIST -> R.string.settings_pb_tap_play_list
        TrackTapAction.INSERT_NEXT -> R.string.settings_pb_tap_insert_next
        TrackTapAction.PLAY_SINGLE -> R.string.settings_pb_tap_play_single
    },
)

@Composable
internal fun autoPlayConnectLabel(mode: AutoPlayConnectMode): String = stringResource(
    when (mode) {
        AutoPlayConnectMode.OFF -> R.string.settings_pb_autoplay_off
        AutoPlayConnectMode.WIRED_AND_USB -> R.string.settings_pb_autoplay_wired_usb
        AutoPlayConnectMode.BLUETOOTH_ONLY -> R.string.settings_pb_autoplay_bt
        AutoPlayConnectMode.ALL -> R.string.settings_pb_autoplay_all
    },
)

@Composable
internal fun keepScreenOnLabel(mode: KeepScreenOnMode): String = stringResource(
    when (mode) {
        KeepScreenOnMode.OFF -> R.string.settings_pb_keep_screen_off
        KeepScreenOnMode.WHILE_PLAYING -> R.string.settings_pb_keep_screen_playing
        KeepScreenOnMode.ALWAYS_IN_NOW_PLAYING -> R.string.settings_pb_keep_screen_now_playing
    },
)

internal fun formatDisplayLanguage(locale: Locale): String =
    locale.getDisplayName(locale).replaceFirstChar { ch ->
        if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString()
    }
