/** SettingsNavModels — Sub-page navigation enums and overlay state classes. */
package com.quandot.musicplayer.feature.settings.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.ui.graphics.vector.ImageVector

import com.quandot.musicplayer.R

// ═══ Navigation Enums & Interfaces ═══

internal enum class SettingsSubPage {
    APPEARANCE,
    PLAYBACK,
    AUDIO,
    LYRICS,
    LIBRARY,
    DEBUG,
    BACKUP_RESTORE,
}

internal sealed interface SettingsRootOverlay {
    data class Category(val page: SettingsSubPage) : SettingsRootOverlay
    data object About : SettingsRootOverlay
}

internal enum class SettingsNestedPage {
    APP_WALLPAPER,
    LYRICS_PROVIDERS,
    LYRICS_TRANSLATION_PROVIDERS,
    AUDIO_BLUETOOTH,
    AUDIO_USB_DAC,
    USB_DAC_STATS,
    WEBDAV,
}

// ═══ Icon & Title Resource Extensions ═══

internal fun SettingsSubPage.titleResId(): Int = when (this) {
    SettingsSubPage.APPEARANCE -> R.string.settings_cat_appearance_title
    SettingsSubPage.PLAYBACK -> R.string.settings_cat_playback_title
    SettingsSubPage.AUDIO -> R.string.settings_cat_audio_title
    SettingsSubPage.LYRICS -> R.string.settings_cat_lyrics_title
    SettingsSubPage.LIBRARY -> R.string.settings_cat_library_title
    SettingsSubPage.DEBUG -> R.string.settings_cat_debug_title
    SettingsSubPage.BACKUP_RESTORE -> R.string.settings_cat_backup_title
}

internal fun SettingsSubPage.icon(): ImageVector = when (this) {
    SettingsSubPage.APPEARANCE -> Icons.Outlined.Palette
    SettingsSubPage.PLAYBACK -> Icons.Outlined.Tune
    SettingsSubPage.AUDIO -> Icons.Outlined.Headphones
    SettingsSubPage.LYRICS -> Icons.AutoMirrored.Filled.Article
    SettingsSubPage.LIBRARY -> Icons.Outlined.Storage
    SettingsSubPage.DEBUG -> Icons.Outlined.BugReport
    SettingsSubPage.BACKUP_RESTORE -> Icons.Outlined.SettingsBackupRestore
}
