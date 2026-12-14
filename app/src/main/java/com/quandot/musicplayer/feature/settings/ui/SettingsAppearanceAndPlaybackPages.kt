/**
 * SettingsAppearanceAndPlaybackPages — Appearance and Playback/USB DAC settings sub-pages.
 *
 * @remarks
 * Each section card scopes its own `StateFlow` subscriptions and activity launchers so preference
 * updates, telemetry ticks, or wallpaper picker flows never recompose unrelated cards or the root
 * [SettingsScreen]. Binder IPC calls (`LocaleManager`, `PowerManager`) run on
 * [AppDispatchers.backgroundWorker] instead of the Main thread.
 *
 * @see SettingsScreen
 * @see AppWallpaperSettingsCard
 */
package com.quandot.musicplayer.feature.settings.ui

// External SDK / Jetpack / third-party libraries
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Tune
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.core.net.toUri
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.UsbDacNative
import com.quandot.musicplayer.core.audio.UsbDacStatus
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.LocaleUtils

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.NowPlayingStyle
import com.quandot.musicplayer.core.designsystem.theme.AdaptiveLayoutInfo
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.feature.settings.ui.components.formatSignedGainDb
import com.quandot.musicplayer.feature.settings.ui.components.SETTINGS_PILL_SHAPE
import com.quandot.musicplayer.feature.settings.ui.components.SettingsActionRow
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSectionCard
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSegmentedPill
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSwitchRow

// ═══ Constants & Shapes ═══
private const val THEME_SYSTEM = "system"
private const val THEME_LIGHT = "light"
private const val THEME_DARK = "dark"

private const val DEFAULT_USB_WARMUP_MS = 500
private const val DEFAULT_USB_IDLE_TIMEOUT_SEC = 15
private const val DEFAULT_USB_MAX_VOLUME_STEPS = 100

private const val CONTENT_TYPE_SECTION_CARD = "settings_section_card"
private const val CONTENT_TYPE_WALLPAPER_CARD = "wallpaper_card"

private val USB_WARMUP_OPTIONS_MS = listOf(0, 300, 500, 1000, 2000)
private val USB_WARMUP_LABELS = listOf("0s", "0.3s", "0.5s", "1s", "2s")
private val USB_IDLE_TIMEOUT_OPTIONS_SEC = listOf(0, 5, 15, 30, 60)
private val USB_IDLE_TIMEOUT_LABELS = listOf("0s", "5s", "15s", "30s", "60s")
private val USB_VOLUME_STEP_OPTIONS = listOf(20, 40, 50, 100)
private val USB_VOLUME_STEP_LABELS = listOf("20", "40", "50", "100")
private val USB_DSD_MODE_OPTIONS = listOf(
    UsbDacNative.DSD_MODE_AUTO,
    UsbDacNative.DSD_MODE_NATIVE,
    UsbDacNative.DSD_MODE_DOP,
    UsbDacNative.DSD_MODE_PCM_DECIMATE,
)
private val USB_DSD_GAIN_OPTIONS_DB = listOf(0.0f, 3.0f, 6.0f)
private val USB_DSD_GAIN_LABELS = listOf("0 dB", "+3 dB", "+6 dB")
private val USB_RESAMPLER_QUALITY_OPTIONS = listOf(
    UsbDacNative.RESAMPLER_QUALITY_MEDIUM,
    UsbDacNative.RESAMPLER_QUALITY_HIGH,
    UsbDacNative.RESAMPLER_QUALITY_ULTRA,
)
private val USB_PERMISSION_BUTTON_SHAPE = RoundedCornerShape(16.dp)

// ═══ Appearance Sub-Page ═══

@Composable
internal fun AppearanceSubPageContent(
    viewModel: MusicViewModel,
    layout: AdaptiveLayoutInfo,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var isUpdatingWallpaper by remember { mutableStateOf(value = false) }

    val handlePickedWallpaperUri: (Uri?) -> Unit = { selectedUri ->
        if (selectedUri != null) {
            coroutineScope.launch {
                isUpdatingWallpaper = true
                try {
                    val saved = viewModel.setAppWallpaperFromUri(selectedUri)
                    Toast.makeText(
                        context,
                        context.getString(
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
                    context.getString(R.string.toast_app_wallpaper_error),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "appearance_theme_color_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            AppearanceThemeAndColorCard(viewModel = viewModel)
        }
        item(key = "now_playing_style_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            NowPlayingStyleCard(viewModel = viewModel, isTablet = layout.isTabletOrExpanded)
        }
        item(key = "app_wallpaper_card", contentType = CONTENT_TYPE_WALLPAPER_CARD) {
            AppWallpaperSettingsCardHost(
                viewModel = viewModel,
                isUpdatingWallpaper = isUpdatingWallpaper,
                openWallpaperPicker = openWallpaperPicker,
            )
        }
    }
}

@Composable
private fun AppearanceThemeAndColorCard(viewModel: MusicViewModel) {
    val context = LocalContext.current
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val dynamicColor by viewModel.dynamicColor.collectAsStateWithLifecycle()
    val songDynamicColor by viewModel.songDynamicColor.collectAsStateWithLifecycle()
    val amoledMode by viewModel.amoledMode.collectAsStateWithLifecycle()
    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(
        icon = Icons.Outlined.Palette,
        title = stringResource(R.string.settings_cat_appearance_title),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = stringResource(R.string.settings_theme_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        SettingsSegmentedPill(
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
                val mode = when (idx) {
                    1 -> THEME_LIGHT
                    2 -> THEME_DARK
                    else -> THEME_SYSTEM
                }
                viewModel.setThemeMode(mode)
            },
        )

        if (supportsDynamicColor) {
            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = stringResource(R.string.settings_color_title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(8.dp))
            SettingsSegmentedPill(
                options = listOf(
                    stringResource(R.string.settings_color_dynamic),
                    stringResource(R.string.settings_color_default),
                ),
                selectedIndex = if (dynamicColor) 0 else 1,
                onSelect = { idx -> viewModel.setDynamicColor(idx == 0) },
            )
        }

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_song_color_title),
            subtitle = stringResource(R.string.settings_song_color_desc),
            checked = songDynamicColor,
        ) { viewModel.setSongDynamicColor(it) }

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 4.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_amoled_title),
            subtitle = stringResource(R.string.settings_amoled_desc),
            checked = amoledMode,
        ) { viewModel.setAmoledMode(it) }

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
private fun NowPlayingStyleCard(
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

    SettingsSectionCard(
        icon = Icons.Outlined.MusicNote,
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
                viewModel.setNowPlayingStyle(
                    if (idx == 0) NowPlayingStyle.MODERN else NowPlayingStyle.CLASSIC,
                )
            },
        )

        Text(
            text = stringResource(
                when {
                    (isTablet && (nowPlayingStyle == NowPlayingStyle.MODERN)) ->
                        R.string.settings_now_playing_style_modern_desc_tablet
                    isTablet ->
                        R.string.settings_now_playing_style_classic_desc_tablet
                    nowPlayingStyle == NowPlayingStyle.MODERN ->
                        R.string.settings_now_playing_style_modern_desc
                    else ->
                        R.string.settings_now_playing_style_classic_desc
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 10.dp),
        )

        // Artwork edge feathering applies to Modern portrait playback on both phone and tablet
        val animationsEnabled = LocalMotionConfig.current.value.animationsEnabled
        AnimatedVisibility(
            visible = nowPlayingStyle == NowPlayingStyle.MODERN,
            enter = M3Motion.simpleFadeIn(110, animationsEnabled),
            exit = M3Motion.simpleFadeOut(85, animationsEnabled),
        ) {
            Column {
                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(top = 14.dp, bottom = 12.dp),
                )

                Text(
                    text = stringResource(R.string.settings_now_playing_blend_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(8.dp))
                SettingsSegmentedPill(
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
                )
                Text(
                    text = stringResource(
                        if (nowPlayingBlendStyle == NowPlayingBlendStyle.LINEAR) {
                            R.string.settings_now_playing_blend_linear_desc
                        } else {
                            R.string.settings_now_playing_blend_curved_desc
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        }

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(top = 14.dp, bottom = 12.dp),
        )

        Text(
            text = stringResource(R.string.settings_now_playing_seekbar_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        SettingsSegmentedPill(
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
        )
        Text(
            text = stringResource(
                if (nowPlayingSeekbarStyle == NowPlayingSeekbarStyle.SLIDER) {
                    R.string.settings_now_playing_seekbar_slider_desc
                } else {
                    R.string.settings_now_playing_seekbar_wavy_desc
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 10.dp),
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

        AnimatedVisibility(
            visible = nowPlayingStyle == NowPlayingStyle.MODERN,
            enter = M3Motion.simpleFadeIn(110, animationsEnabled),
            exit = M3Motion.simpleFadeOut(85, animationsEnabled),
        ) {
            Column {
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
    }
}

@Composable
private fun AppWallpaperSettingsCardHost(
    viewModel: MusicViewModel,
    isUpdatingWallpaper: Boolean,
    openWallpaperPicker: () -> Unit,
) {
    val context = LocalContext.current
    val wallpaperStateHolder = viewModel.appWallpaperState.collectAsStateWithLifecycle()
    AppWallpaperSettingsCard(
        wallpaperStateHolder = wallpaperStateHolder,
        isUpdating = isUpdatingWallpaper,
        onEnabledChange = { viewModel.setAppWallpaperEnabled(it) },
        onPickImage = openWallpaperPicker,
        onPreviewTransparency = { viewModel.previewAppWallpaperTransparency(it) },
        onCommitTransparency = { viewModel.commitAppWallpaperTransparency(it) },
        onRemoveImage = {
            viewModel.clearAppWallpaper()
            Toast.makeText(
                context,
                context.getString(R.string.toast_app_wallpaper_removed),
                Toast.LENGTH_SHORT,
            ).show()
        },
    )
}

// ═══ Playback Sub-Page ═══

@Composable
internal fun PlaybackSubPageContent(
    viewModel: MusicViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    onOpenUsbDacStats: () -> Unit,
) {
    val audioOutputState by viewModel.audioOutputState.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "playback_display_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            PlaybackDisplayCard(viewModel = viewModel)
        }
        item(key = "usb_dac_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            UsbDacControlCard(
                viewModel = viewModel,
                audioOutputState = audioOutputState,
                onOpenUsbDacStats = onOpenUsbDacStats,
            )
        }
        if (audioOutputState.directEnabled) {
            item(key = "usb_dsp_dsd_card", contentType = CONTENT_TYPE_SECTION_CARD) {
                UsbDacDspCard(
                    viewModel = viewModel,
                    audioOutputState = audioOutputState,
                )
            }
        }
    }
}

@SuppressLint("BatteryLife")
@Composable
private fun PlaybackDisplayCard(viewModel: MusicViewModel) {
    val context = LocalContext.current
    val autoPlayOnHeadset by viewModel.autoPlayOnHeadset.collectAsStateWithLifecycle()
    val keepScreenOnInPlayer by viewModel.keepScreenOnInPlayer.collectAsStateWithLifecycle()

    val powerManager = remember(context) {
        context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }
    var isIgnoringBatteryOpt by remember { mutableStateOf(value = true) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    DisposableEffect(lifecycleOwner, powerManager, context) {
        fun refreshBatteryOpt() {
            val pm = powerManager ?: return
            val packageName = context.packageName
            scope.launch(AppDispatchers.backgroundWorker) {
                val ignored = runCatching {
                    pm.isIgnoringBatteryOptimizations(packageName)
                }.getOrElse { true }
                withContext(Dispatchers.Main.immediate) {
                    isIgnoringBatteryOpt = ignored
                }
            }
        }
        refreshBatteryOpt()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshBatteryOpt()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(
        icon = Icons.Outlined.Tune,
        title = stringResource(R.string.settings_cat_playback_title),
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_autoplay_title),
            subtitle = stringResource(R.string.settings_autoplay_desc),
            checked = autoPlayOnHeadset,
            onCheckedChange = { viewModel.setAutoPlayOnHeadset(it) },
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 4.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_keep_screen_title),
            subtitle = stringResource(R.string.settings_keep_screen_desc),
            checked = keepScreenOnInPlayer,
            onCheckedChange = { viewModel.setKeepScreenOnInPlayer(it) },
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 4.dp),
        )

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_battery_opt_title),
            subtitle = stringResource(
                if (isIgnoringBatteryOpt) {
                    R.string.settings_battery_opt_exempt
                } else {
                    R.string.settings_battery_opt_restricted
                },
            ),
            iconTint = if (isIgnoringBatteryOpt) colorScheme.primary else colorScheme.error,
            onClick = {
                try {
                    val reqIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = "package:${context.packageName}".toUri()
                    }
                    context.startActivity(reqIntent)
                } catch (_: Throwable) {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }
            },
        )
    }
}

@Composable
private fun UsbDacControlCard(
    viewModel: MusicViewModel,
    audioOutputState: AudioOutputUiState,
    onOpenUsbDacStats: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)
    val pillBgColor = colorScheme.primary.copy(alpha = 0.14f)

    SettingsSectionCard(
        icon = Icons.Default.Usb,
        title = stringResource(R.string.settings_usb_dac_section_title),
    ) {
        Spacer(modifier = Modifier.height(6.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_usb_dac_title),
            subtitle = buildUsbDacSubtitle(audioOutputState),
            checked = audioOutputState.directEnabled,
            onCheckedChange = { viewModel.setUsbDirectEnabled(it) },
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(vertical = 4.dp),
        )

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_usb_stats_btn_title),
            subtitle = null,
            trailingContent = {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
            onClick = onOpenUsbDacStats,
        )

        val dacAnimationsEnabled = LocalMotionConfig.current.value.animationsEnabled
        AnimatedVisibility(
            visible = audioOutputState.directEnabled,
            enter = M3Motion.simpleFadeIn(110, dacAnimationsEnabled),
            exit = M3Motion.simpleFadeOut(85, dacAnimationsEnabled),
        ) {
            Column {
                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                SettingsSwitchRow(
                    icon = null,
                    title = stringResource(R.string.settings_usb_keep_alive_title),
                    subtitle = stringResource(R.string.settings_usb_keep_alive_desc),
                    checked = audioOutputState.keepAliveAudioEnabled,
                    onCheckedChange = { viewModel.setUsbKeepAliveAudioEnabled(it) },
                )

                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )

                val selectedWarmUpIdx = USB_WARMUP_OPTIONS_MS.indexOf(audioOutputState.warmUpMs)
                    .takeIf { it >= 0 }
                    ?: USB_WARMUP_OPTIONS_MS.indices.minByOrNull {
                        abs(USB_WARMUP_OPTIONS_MS[it] - audioOutputState.warmUpMs)
                    }
                    ?: 2
                SettingPillHeader(
                    title = stringResource(R.string.settings_usb_warmup_title),
                    badgeText = if (audioOutputState.warmUpMs == 0) "0s" else "${audioOutputState.warmUpMs} ms",
                    pillBgColor = pillBgColor,
                )
                Text(
                    text = stringResource(R.string.settings_usb_warmup_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
                )
                SettingsSegmentedPill(
                    options = USB_WARMUP_LABELS,
                    selectedIndex = selectedWarmUpIdx,
                    onSelect = { idx ->
                        viewModel.setUsbWarmUpMs(
                            USB_WARMUP_OPTIONS_MS.getOrElse(idx) { DEFAULT_USB_WARMUP_MS },
                        )
                    },
                )

                Spacer(modifier = Modifier.height(14.dp))

                val selectedIdleIdx = USB_IDLE_TIMEOUT_OPTIONS_SEC.indexOf(audioOutputState.idleTimeoutSec)
                    .takeIf { it >= 0 }
                    ?: USB_IDLE_TIMEOUT_OPTIONS_SEC.indices.minByOrNull {
                        abs(USB_IDLE_TIMEOUT_OPTIONS_SEC[it] - audioOutputState.idleTimeoutSec)
                    }
                    ?: 2
                SettingPillHeader(
                    title = stringResource(R.string.settings_usb_idle_timeout_title),
                    badgeText = "${audioOutputState.idleTimeoutSec}s",
                    pillBgColor = pillBgColor,
                )
                Text(
                    text = stringResource(R.string.settings_usb_idle_timeout_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
                )
                SettingsSegmentedPill(
                    options = USB_IDLE_TIMEOUT_LABELS,
                    selectedIndex = selectedIdleIdx,
                    onSelect = { idx ->
                        viewModel.setUsbIdleTimeoutSec(
                            USB_IDLE_TIMEOUT_OPTIONS_SEC.getOrElse(idx) { DEFAULT_USB_IDLE_TIMEOUT_SEC },
                        )
                    },
                )

                Spacer(modifier = Modifier.height(14.dp))

                val selectedStepIdx = USB_VOLUME_STEP_OPTIONS
                    .indexOf(audioOutputState.maxVolumeSteps)
                    .takeIf { it >= 0 } ?: 3
                SettingPillHeader(
                    title = stringResource(R.string.settings_usb_vol_steps_title),
                    badgeText = "${audioOutputState.volumeStep} / ${audioOutputState.maxVolumeSteps}",
                    pillBgColor = pillBgColor,
                )
                Spacer(modifier = Modifier.height(8.dp))
                SettingsSegmentedPill(
                    options = USB_VOLUME_STEP_LABELS,
                    selectedIndex = selectedStepIdx,
                    onSelect = { idx ->
                        viewModel.setUsbMaxVolumeSteps(
                            USB_VOLUME_STEP_OPTIONS.getOrElse(idx) { DEFAULT_USB_MAX_VOLUME_STEPS },
                        )
                    },
                )
            }
        }

        AnimatedVisibility(
            visible = (audioOutputState.dacStatus == UsbDacStatus.PERMISSION_REQUIRED) && audioOutputState.directEnabled,
            enter = M3Motion.simpleFadeIn(110, dacAnimationsEnabled),
            exit = M3Motion.simpleFadeOut(85, dacAnimationsEnabled),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clip(USB_PERMISSION_BUTTON_SHAPE)
                    .background(colorScheme.primaryContainer)
                    .clickable { viewModel.requestUsbDacPermission() }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.settings_usb_dac_grant_permission),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onPrimaryContainer,
                )
                Icon(
                    imageVector = Icons.Default.Usb,
                    contentDescription = null,
                    tint = colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun UsbDacDspCard(
    viewModel: MusicViewModel,
    audioOutputState: AudioOutputUiState,
) {
    val colorScheme = MaterialTheme.colorScheme
    val pillBgColor = colorScheme.primary.copy(alpha = 0.14f)

    SettingsSectionCard(
        icon = Icons.Outlined.GraphicEq,
        title = stringResource(R.string.settings_usb_dsp_section_title),
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = stringResource(R.string.settings_usb_dsd_mode_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.settings_usb_dsd_mode_desc),
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
        val selectedDsdModeIdx = USB_DSD_MODE_OPTIONS
            .indexOf(audioOutputState.dsdMode)
            .takeIf { it >= 0 } ?: 0
        SettingsSegmentedPill(
            options = listOf(
                stringResource(R.string.settings_usb_dsd_mode_auto),
                stringResource(R.string.settings_usb_dsd_mode_native),
                stringResource(R.string.settings_usb_dsd_mode_dop),
                stringResource(R.string.settings_usb_dsd_mode_pcm),
            ),
            selectedIndex = selectedDsdModeIdx,
            onSelect = { idx ->
                viewModel.setUsbDsdMode(
                    USB_DSD_MODE_OPTIONS.getOrElse(idx) { UsbDacNative.DSD_MODE_AUTO },
                )
            },
        )

        Spacer(modifier = Modifier.height(14.dp))

        SettingPillHeader(
            title = stringResource(R.string.settings_usb_dsd_gain_title),
            badgeText = formatSignedGainDb(audioOutputState.dsdGainCompensationDb),
            pillBgColor = pillBgColor,
        )
        Text(
            text = stringResource(R.string.settings_usb_dsd_gain_desc),
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
        val selectedGainIdx = USB_DSD_GAIN_OPTIONS_DB.indices.minByOrNull { idx ->
            abs(USB_DSD_GAIN_OPTIONS_DB[idx] - audioOutputState.dsdGainCompensationDb)
        } ?: 2
        SettingsSegmentedPill(
            options = USB_DSD_GAIN_LABELS,
            selectedIndex = selectedGainIdx,
            onSelect = { idx ->
                viewModel.setUsbDsdGainCompensationDb(
                    USB_DSD_GAIN_OPTIONS_DB.getOrElse(idx) { 6.0f },
                )
            },
        )

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = stringResource(R.string.settings_usb_resampler_title),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.settings_usb_resampler_desc),
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
        val selectedResamplerIdx = USB_RESAMPLER_QUALITY_OPTIONS
            .indexOf(audioOutputState.resamplerQuality)
            .takeIf { it >= 0 } ?: 1
        SettingsSegmentedPill(
            options = listOf(
                stringResource(R.string.settings_usb_resampler_medium),
                stringResource(R.string.settings_usb_resampler_high),
                stringResource(R.string.settings_usb_resampler_ultra),
            ),
            selectedIndex = selectedResamplerIdx,
            onSelect = { idx ->
                viewModel.setUsbResamplerQuality(
                    USB_RESAMPLER_QUALITY_OPTIONS.getOrElse(idx) {
                        UsbDacNative.RESAMPLER_QUALITY_HIGH
                    },
                )
            },
        )

        HorizontalDivider(
            color = colorScheme.outlineVariant.copy(alpha = 0.28f),
            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
        )

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_usb_dither_title),
            subtitle = stringResource(R.string.settings_usb_dither_desc),
            checked = audioOutputState.ditherEnabled,
            onCheckedChange = { viewModel.setUsbDitherEnabled(it) },
        )
    }
}

// ═══ Private Helpers ═══

@Composable
private fun SettingPillHeader(
    title: String,
    badgeText: String,
    pillBgColor: androidx.compose.ui.graphics.Color,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = badgeText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = colorScheme.primary,
            modifier = Modifier
                .background(pillBgColor, SETTINGS_PILL_SHAPE)
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun buildUsbDacSubtitle(audioOutputState: AudioOutputUiState): String {
    if (!audioOutputState.directEnabled) {
        return stringResource(R.string.settings_usb_dac_desc_disconnected)
    }
    return when (audioOutputState.dacStatus) {
        UsbDacStatus.STREAMING, UsbDacStatus.PAUSED -> {
            val modeText = audioOutputState.audioPathBadge.ifBlank {
                stringResource(
                    if (audioOutputState.dacStatus == UsbDacStatus.PAUSED) {
                        R.string.usb_stats_status_paused
                    } else {
                        R.string.usb_stats_status_streaming
                    },
                )
            }
            val wireText = audioOutputState.wireFormatLabel.ifBlank {
                val rateLabel = AudioSpecsHelper.formatKhz(audioOutputState.wireSampleRate)
                    .ifBlank { "${audioOutputState.wireSampleRate} Hz" }
                "$rateLabel / ${audioOutputState.wireBitDepth}-bit"
            }
            stringResource(
                R.string.settings_usb_dac_desc_streaming_mode,
                audioOutputState.deviceName,
                modeText,
                wireText,
            )
        }
        UsbDacStatus.READY -> {
            val uacLabel = audioOutputState.uacVersionLabel.ifBlank { "USB" }
            stringResource(
                R.string.settings_usb_dac_desc_ready,
                audioOutputState.deviceName,
                uacLabel,
            )
        }
        UsbDacStatus.PERMISSION_REQUIRED -> stringResource(
            R.string.settings_usb_dac_desc_permission,
            audioOutputState.deviceName,
        )
        UsbDacStatus.ERROR -> {
            val errorDesc = audioOutputState.errorMessage ?: stringResource(R.string.usb_stats_status_error)
            "${audioOutputState.deviceName}: $errorDesc"
        }
        UsbDacStatus.DISCONNECTED -> stringResource(R.string.settings_usb_dac_desc_disconnected)
    }
}

private fun formatDisplayLanguage(locale: Locale): String =
    locale.getDisplayName(locale).replaceFirstChar { ch ->
        if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString()
    }
