/** SettingsLyricsPages — Lyrics display, delay synchronization, enhancement, and online cache settings. */
package com.quandot.musicplayer.feature.settings.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.model.TranslationProviderMode
import com.quandot.musicplayer.feature.settings.ui.components.LyricsDelaySeekbarRow
import com.quandot.musicplayer.feature.settings.ui.components.SettingsActionRow
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSectionCard
import com.quandot.musicplayer.feature.settings.ui.components.SettingsSwitchRow

// ═══ Constants ═══
internal const val LYRICS_FONT_SMALL = "small"

internal const val LYRICS_FONT_MEDIUM = "medium"

internal const val LYRICS_FONT_LARGE = "large"

internal const val LYRICS_ALIGN_LEFT = "left"

internal const val LYRICS_ALIGN_CENTER = "center"

internal const val CONTENT_TYPE_LYRICS_DELAY = "lyrics_delay_card"

// ═══ Lyrics Sub-Page ═══
@Composable
internal fun LyricsSubPageContent(
    viewModel: MusicViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    onOpenLyricsProviders: () -> Unit,
    onOpenTranslationProviders: () -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "lyrics_settings_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            LyricsDisplaySettingsCard(viewModel = viewModel)
        }
        item(key = "lyrics_delay_card", contentType = CONTENT_TYPE_LYRICS_DELAY) {
            LyricsDelaySettingsCard(viewModel = viewModel)
        }
        item(key = "lyrics_enhancement_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            LyricsEnhancementSettingsCard(
                viewModel = viewModel,
                onOpenTranslationProviders = onOpenTranslationProviders,
            )
        }
        item(key = "lyrics_online_cache_card", contentType = CONTENT_TYPE_SECTION_CARD) {
            LyricsOnlineCacheCard(
                viewModel = viewModel,
                onOpenLyricsProviders = onOpenLyricsProviders,
            )
        }
    }
}

// ═══ Lyrics Cards ═══
@Composable
internal fun LyricsEnhancementSettingsCard(
    viewModel: MusicViewModel,
    onOpenTranslationProviders: () -> Unit,
) {
    val config by viewModel.lyricsEnhancementConfig.collectAsStateWithLifecycle()
    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(title = stringResource(R.string.settings_lyrics_enhance_section_title)) {
        Spacer(modifier = Modifier.height(6.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_auto_translit_title),
            subtitle = stringResource(R.string.settings_lyrics_auto_translit_desc),
            checked = config.autoTransliterate,
            onCheckedChange = { viewModel.setLyricsAutoTransliterate(it) },
        )

        if (config.autoTransliterate) {
            HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))
            SettingsSwitchRow(
                icon = null,
                title = stringResource(R.string.settings_lyrics_pinyin_tones_title),
                subtitle = stringResource(R.string.settings_lyrics_pinyin_tones_desc),
                checked = config.keepPinyinDiacritics,
                onCheckedChange = { viewModel.setLyricsKeepPinyinDiacritics(it) },
            )
        }

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_auto_translate_title),
            subtitle = stringResource(R.string.settings_lyrics_auto_translate_desc),
            checked = config.autoTranslate,
            onCheckedChange = { viewModel.setLyricsAutoTranslate(it) },
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        val langSummary = config.targetLanguage.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT)
            ?: stringResource(R.string.settings_lyrics_lang_auto)
        val providerSummary = if (config.providerMode == TranslationProviderMode.BYOK) {
            "BYOK · $langSummary"
        } else {
            "${stringResource(R.string.settings_lyrics_provider_free)} · $langSummary"
        }

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.translation_providers_title),
            subtitle = providerSummary,
            trailingContent = {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
            onClick = onOpenTranslationProviders,
        )
    }
}

@Composable
internal fun LyricsDisplaySettingsCard(viewModel: MusicViewModel) {
    val lyricsFontSize by viewModel.lyricsFontSize.collectAsStateWithLifecycle()
    val lyricsAlignment by viewModel.lyricsAlignment.collectAsStateWithLifecycle()
    val lyricsAutoScroll by viewModel.lyricsAutoScroll.collectAsStateWithLifecycle()
    val lyricsAutoOpenLandscape by viewModel.lyricsAutoOpenLandscape.collectAsStateWithLifecycle()
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(title = stringResource(R.string.settings_lyrics_title)) {
        Spacer(modifier = Modifier.height(10.dp))

        SettingsLabeledSegmentedGroup(
            title = stringResource(R.string.settings_lyrics_font_size_title),
            options = listOf(
                stringResource(R.string.settings_lyrics_size_small),
                stringResource(R.string.settings_lyrics_size_medium),
                stringResource(R.string.settings_lyrics_size_large),
            ),
            selectedIndex = when (lyricsFontSize) {
                LYRICS_FONT_SMALL -> 0
                LYRICS_FONT_LARGE -> 2
                else -> 1
            },
            onSelect = { idx ->
                viewModel.setLyricsFontSize(
                    when (idx) {
                        0 -> LYRICS_FONT_SMALL
                        2 -> LYRICS_FONT_LARGE
                        else -> LYRICS_FONT_MEDIUM
                    },
                )
            },
        )

        Spacer(modifier = Modifier.height(14.dp))

        SettingsLabeledSegmentedGroup(
            title = stringResource(R.string.settings_lyrics_align_title),
            options = listOf(
                stringResource(R.string.settings_lyrics_align_left),
                stringResource(R.string.settings_lyrics_align_center),
            ),
            selectedIndex = if (lyricsAlignment == LYRICS_ALIGN_CENTER) 1 else 0,
            onSelect = { idx ->
                viewModel.setLyricsAlignment(if (idx == 1) LYRICS_ALIGN_CENTER else LYRICS_ALIGN_LEFT)
            },
        )

        Spacer(modifier = Modifier.height(8.dp))

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 4.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_autoscroll_title),
            subtitle = stringResource(R.string.settings_lyrics_autoscroll_desc),
            checked = lyricsAutoScroll,
            onCheckedChange = { viewModel.setLyricsAutoScroll(it) },
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_auto_open_landscape_title),
            subtitle = stringResource(R.string.settings_lyrics_auto_open_landscape_desc),
            checked = lyricsAutoOpenLandscape,
            onCheckedChange = { viewModel.setLyricsAutoOpenLandscape(it) },
        )
    }
}

@Composable
internal fun LyricsDelaySettingsCard(viewModel: MusicViewModel) {
    val delayNormalMs by viewModel.lyricsDelayNormalMs.collectAsStateWithLifecycle()
    val delayBluetoothMs by viewModel.lyricsDelayBluetoothMs.collectAsStateWithLifecycle()
    val delayBitPerfectMs by viewModel.lyricsDelayBitPerfectMs.collectAsStateWithLifecycle()
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(title = stringResource(R.string.settings_lyrics_delay_section_title)) {
        Spacer(modifier = Modifier.height(10.dp))

        LyricsDelaySeekbarRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_delay_normal_title),
            delayMs = delayNormalMs,
            onDelayChange = { viewModel.setLyricsDelayNormalMs(it) },
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 8.dp))

        LyricsDelaySeekbarRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_delay_bt_title),
            delayMs = delayBluetoothMs,
            onDelayChange = { viewModel.setLyricsDelayBluetoothMs(it) },
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 8.dp))

        LyricsDelaySeekbarRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_delay_bp_title),
            delayMs = delayBitPerfectMs,
            onDelayChange = { viewModel.setLyricsDelayBitPerfectMs(it) },
        )
    }
}

@Composable
internal fun LyricsOnlineCacheCard(
    viewModel: MusicViewModel,
    onOpenLyricsProviders: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lyricsAutoDownload by viewModel.lyricsAutoDownload.collectAsStateWithLifecycle()
    val lyricsPreferOnline by viewModel.lyricsPreferOnline.collectAsStateWithLifecycle()
    val lyricsWifiOnly by viewModel.lyricsWifiOnly.collectAsStateWithLifecycle()
    val lyricsProviders by viewModel.lyricsProviders.collectAsStateWithLifecycle()
    val lyricsCacheSizeFormatted by viewModel.lyricsCacheSizeFormatted.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refreshLyricsCacheSize()
    }

    val colorScheme = MaterialTheme.colorScheme
    val dividerColor = colorScheme.outlineVariant.copy(alpha = 0.28f)

    SettingsSectionCard(title = stringResource(R.string.settings_lyrics_online_section_title)) {
        Spacer(modifier = Modifier.height(6.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_auto_download_title),
            subtitle = stringResource(R.string.settings_lyrics_auto_download_desc),
            checked = lyricsAutoDownload,
            onCheckedChange = { viewModel.setLyricsAutoDownload(it) },
        )

        if (lyricsAutoDownload) {
            HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))
            SettingsSwitchRow(
                icon = null,
                title = stringResource(R.string.settings_lyrics_prefer_online_title),
                subtitle = stringResource(R.string.settings_lyrics_prefer_online_desc),
                checked = lyricsPreferOnline,
                onCheckedChange = { viewModel.setLyricsPreferOnline(it) },
            )
        }

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        SettingsSwitchRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_wifi_only_title),
            subtitle = stringResource(R.string.settings_lyrics_wifi_only_desc),
            checked = lyricsWifiOnly,
            enabled = lyricsAutoDownload,
            onCheckedChange = { viewModel.setLyricsWifiOnly(it) },
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        val activeProviderNames = remember(lyricsProviders) {
            lyricsProviders.filter { it.enabled }.joinToString(", ") { it.name }
        }
        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_providers_title),
            subtitle = if (activeProviderNames.isBlank()) {
                stringResource(R.string.settings_lyrics_providers_desc_none)
            } else {
                stringResource(R.string.settings_lyrics_providers_desc_active, activeProviderNames)
            },
            trailingContent = {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
            onClick = onOpenLyricsProviders,
        )

        HorizontalDivider(color = dividerColor, modifier = Modifier.padding(vertical = 2.dp))

        SettingsActionRow(
            icon = null,
            title = stringResource(R.string.settings_lyrics_clear_cache_title),
            subtitle = stringResource(
                R.string.settings_lyrics_clear_cache_desc,
                lyricsCacheSizeFormatted,
            ),
            iconTint = colorScheme.error,
            titleColor = colorScheme.error,
            onClick = {
                viewModel.clearLyricsCache()
                Toast.makeText(
                    context,
                    resources.getString(R.string.toast_lyrics_cache_cleared),
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }
}
