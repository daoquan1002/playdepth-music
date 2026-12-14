/**
 * LocaleUtils — Automatic system-locale resolution and legacy sentinel string localization.
 *
 * @remarks
 * Constrains the app locale exclusively to Vietnamese (`vi`) or English (`en`) so unsupported OS
 * languages do not produce partially translated screens from mixed resource fallbacks. The
 * `@Composable` `localized*` helpers also map persisted Vietnamese/English sentinel strings from
 * historical SQLite scans onto localized `R.string.*` resources at render time without requiring a
 * database rescan on locale switch.
 *
 * @see MainActivity
 * @see ScanNotificationHelper
 */
@file:Suppress("AppBundleLocaleChanges")

package com.quandot.musicplayer.core.common

// External SDK / Jetpack / third-party libraries
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.util.Locale

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.database.MusicDbHelper

// ═══ Constants ═══
private const val LANG_VI = "vi"
private const val LANG_EN = "en"
private const val LANG_IN = "in"
private const val LANG_ID = "id"
private const val LANG_NB = "nb"
private const val LANG_NO = "no"
private const val LANG_ZH = "zh"
private const val LANG_ZH_CN = "zh-CN"
private const val LANG_ZH_TW = "zh-TW"

private val SUPPORTED_SIMPLE_LANGUAGES = setOf(
    LANG_EN, LANG_VI, "de", "es", "fr", "it", LANG_NB,
    "pl", "pt", "ro", "tr", "ru", "uk", "ar", "fa", "hi", "ko", "ja"
)

// ═══ Locale Resolution ═══
object LocaleUtils {

    fun getResolvedLanguageCode(context: Context? = null): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && context != null) {
            val appLocales = runCatching {
                context.getSystemService(LocaleManager::class.java)?.applicationLocales
            }.getOrNull()
            if (appLocales != null && !appLocales.isEmpty) {
                return resolveSupportedTag(appLocales[0])
            }
        }
        val sysLocales = Resources.getSystem().configuration.locales
        val primaryLocale = if (!sysLocales.isEmpty) {
            sysLocales[0]
        } else {
            context?.resources?.configuration?.locales?.let { if (!it.isEmpty) it[0] else null }
                ?: Locale.getDefault()
        }
        return resolveSupportedTag(primaryLocale)
    }

    fun getResolvedLocale(context: Context? = null): Locale =
        localeForCode(getResolvedLanguageCode(context))

    fun getLocalizedContext(
        baseContext: Context,
        languageCode: String = getResolvedLanguageCode(baseContext)
    ): Context {
        val targetLocale = localeForCode(languageCode)
        Locale.setDefault(targetLocale)
        // Use an empty Configuration delta so only locale/layoutDirection are overridden;
        // copying baseContext's Configuration freezes screenWidthDp/screenHeightDp/orientation
        // across rotations and breaks Compose Dialog window sizing in landscape.
        val config = Configuration().apply {
            setLocale(targetLocale)
            setLocales(LocaleList(targetLocale))
            setLayoutDirection(targetLocale)
        }
        return baseContext.createConfigurationContext(config)
    }

    private fun resolveSupportedTag(locale: Locale): String {
        val lang = locale.language.lowercase(Locale.ROOT)
        return when {
            lang == LANG_ID || lang == LANG_IN -> LANG_ID
            lang == LANG_NO || lang == LANG_NB -> LANG_NB
            lang == LANG_ZH -> {
                val script = locale.script
                val country = locale.country.uppercase(Locale.ROOT)
                if (script.equals("Hant", ignoreCase = true) ||
                    country == "TW" || country == "HK" || country == "MO"
                ) {
                    LANG_ZH_TW
                } else {
                    LANG_ZH_CN
                }
            }
            lang in SUPPORTED_SIMPLE_LANGUAGES -> lang
            else -> LANG_EN
        }
    }

    private fun localeForCode(languageCode: String): Locale = when (languageCode) {
        LANG_EN -> Locale.ENGLISH
        LANG_IN, LANG_ID -> Locale.forLanguageTag(LANG_ID)
        LANG_ZH_CN -> Locale.SIMPLIFIED_CHINESE
        LANG_ZH_TW -> Locale.TRADITIONAL_CHINESE
        else -> Locale.forLanguageTag(languageCode)
    }
}

// ═══ Unknown Sentinel Matchers & Localized Display Mappers ═══
fun isUnknownArtistName(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.isEmpty() ||
        trimmed.equals("<unknown>", ignoreCase = true) ||
        trimmed.equals("Nghệ sĩ không xác định", ignoreCase = true) ||
        trimmed.equals("Unknown artist", ignoreCase = true)
}

fun isUnknownAlbumName(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.isEmpty() ||
        trimmed.equals("<unknown>", ignoreCase = true) ||
        trimmed.equals("Album không tên", ignoreCase = true) ||
        trimmed.equals("Album không xác định", ignoreCase = true) ||
        trimmed.equals("Unknown album", ignoreCase = true)
}

fun isUnknownGenreName(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.isEmpty() ||
        trimmed.equals("<unknown>", ignoreCase = true) ||
        trimmed.equals("Không rõ thể loại", ignoreCase = true) ||
        trimmed.equals("Thể loại không xác định", ignoreCase = true) ||
        trimmed.equals("Unknown genre", ignoreCase = true)
}

@Composable
fun localizedArtistName(raw: String): String {
    val trimmed = raw.trim()
    return when {
        isUnknownArtistName(trimmed) -> stringResource(R.string.unknown_artist)
        trimmed.equals("Nhiều nghệ sĩ", ignoreCase = true) ||
            trimmed.equals("Various artists", ignoreCase = true) -> stringResource(R.string.various_artists)
        else -> raw
    }
}

@Composable
fun localizedAlbumName(raw: String): String {
    return if (isUnknownAlbumName(raw)) {
        stringResource(R.string.unknown_album)
    } else {
        raw
    }
}

@Composable
fun localizedGenreName(raw: String): String {
    return if (isUnknownGenreName(raw)) {
        stringResource(R.string.unknown_genre)
    } else {
        raw
    }
}

@Composable
fun localizedPlaylistName(raw: String, isSystem: Boolean = false, playlistId: Long = 0L): String {
    val trimmed = raw.trim()
    return when {
        playlistId == MusicDbHelper.HISTORY_PLAYLIST_ID ||
            trimmed.equals(MusicDbHelper.HISTORY_PLAYLIST_NAME, ignoreCase = true) ||
            trimmed.equals("Listening history", ignoreCase = true) -> stringResource(R.string.history_playlist_name)
        isSystem ||
            playlistId == MusicDbHelper.FAVORITES_PLAYLIST_ID ||
            trimmed.equals("Bài hát yêu thích", ignoreCase = true) ||
            trimmed.equals("Favorite songs", ignoreCase = true) -> stringResource(R.string.favorites_playlist_name)
        else -> raw
    }
}

@Composable
fun localizedQueueSource(raw: String): String {
    val trimmed = raw.trim()
    return when {
        trimmed.isEmpty() || trimmed.equals("Mặc định", ignoreCase = true) ||
            trimmed.equals("Default", ignoreCase = true) -> stringResource(R.string.queue_source_default)
        trimmed.equals("Nghe gần đây", ignoreCase = true) ||
            trimmed.equals("Nghe nhiều nhất", ignoreCase = true) ||
            trimmed.equals("Recently played", ignoreCase = true) -> stringResource(R.string.home_recent_source)
        trimmed.equals("Tệp bên ngoài", ignoreCase = true) -> stringResource(R.string.queue_source_default)
        else -> raw
    }
}
