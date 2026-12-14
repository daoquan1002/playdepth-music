package com.quandot.musicplayer.core.database

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.model.NowPlayingBlendStyle
import com.quandot.musicplayer.core.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.core.model.NowPlayingStyle
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "playdepth_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { err ->
        PDLog.w(PDLog.UI, "DATASTORE_CORRUPT", "err=${err.message}")
        emptyPreferences()
    },
)

/**
 * Preferences DataStore repository for user-facing appearance and player settings.
 */
class SettingsPreferencesRepository(context: Context) {
    private val dataStore = context.applicationContext.settingsDataStore

    private val safePreferencesFlow: Flow<Preferences> = dataStore.data.catch { err ->
        if (err is IOException) {
            PDLog.e(PDLog.UI, "DATASTORE_READ_ERR", "err=${err.message}", err)
            emit(emptyPreferences())
        } else {
            throw err
        }
    }

    val nowPlayingStyle: Flow<NowPlayingStyle> = safePreferencesFlow.map { prefs ->
        NowPlayingStyle.fromStoredValue(prefs[KEY_NOW_PLAYING_STYLE])
    }

    val nowPlayingBlendStyle: Flow<NowPlayingBlendStyle> = safePreferencesFlow.map { prefs ->
        NowPlayingBlendStyle.fromStoredValue(prefs[KEY_NOW_PLAYING_BLEND_STYLE])
    }

    val nowPlayingSeekbarStyle: Flow<NowPlayingSeekbarStyle> = safePreferencesFlow.map { prefs ->
        NowPlayingSeekbarStyle.fromStoredValue(prefs[KEY_NOW_PLAYING_SEEKBAR_STYLE])
    }

    val nowPlayingShowTrackBadges: Flow<Boolean> = safePreferencesFlow.map { prefs ->
        prefs[KEY_NOW_PLAYING_SHOW_TRACK_BADGES] ?: true
    }

    val nowPlayingAudioReactiveBg: Flow<Boolean> = safePreferencesFlow.map { prefs ->
        prefs[KEY_NOW_PLAYING_AUDIO_REACTIVE_BG] ?: true
    }

    val appWallpaperPath: Flow<String?> = safePreferencesFlow.map { prefs ->
        prefs[KEY_APP_WALLPAPER_PATH]?.takeIf { it.isNotBlank() }
    }

    val appWallpaperEnabled: Flow<Boolean> = safePreferencesFlow.map { prefs ->
        prefs[KEY_APP_WALLPAPER_ENABLED] ?: !prefs[KEY_APP_WALLPAPER_PATH].isNullOrBlank()
    }

    val appWallpaperTransparency: Flow<Float> = safePreferencesFlow.map { prefs ->
        (prefs[KEY_APP_WALLPAPER_TRANSPARENCY] ?: DEFAULT_APP_WALLPAPER_TRANSPARENCY).coerceIn(0f, 1f)
    }

    suspend fun setNowPlayingStyle(style: NowPlayingStyle) {
        safeEdit { prefs ->
            prefs[KEY_NOW_PLAYING_STYLE] = style.name
        }
    }

    suspend fun setNowPlayingBlendStyle(style: NowPlayingBlendStyle) {
        safeEdit { prefs ->
            prefs[KEY_NOW_PLAYING_BLEND_STYLE] = style.name
        }
    }

    suspend fun setNowPlayingSeekbarStyle(style: NowPlayingSeekbarStyle) {
        safeEdit { prefs ->
            prefs[KEY_NOW_PLAYING_SEEKBAR_STYLE] = style.name
        }
    }

    suspend fun setNowPlayingShowTrackBadges(enabled: Boolean) {
        safeEdit { prefs ->
            prefs[KEY_NOW_PLAYING_SHOW_TRACK_BADGES] = enabled
        }
    }

    suspend fun setNowPlayingAudioReactiveBg(enabled: Boolean) {
        safeEdit { prefs ->
            prefs[KEY_NOW_PLAYING_AUDIO_REACTIVE_BG] = enabled
        }
    }

    suspend fun setAppWallpaperPath(path: String?) {
        safeEdit { prefs ->
            if (path.isNullOrBlank()) {
                prefs.remove(KEY_APP_WALLPAPER_PATH)
            } else {
                prefs[KEY_APP_WALLPAPER_PATH] = path
            }
        }
    }

    suspend fun setAppWallpaperEnabled(enabled: Boolean) {
        safeEdit { prefs ->
            prefs[KEY_APP_WALLPAPER_ENABLED] = enabled
        }
    }

    suspend fun setAppWallpaperTransparency(transparency: Float) {
        safeEdit { prefs ->
            prefs[KEY_APP_WALLPAPER_TRANSPARENCY] = transparency.coerceIn(0f, 1f)
        }
    }

    /**
     * Atomically applies restored backup preferences inside a single DataStore transaction to avoid
     * multiple sequential protobuf rewrites and fsyncs.
     */
    suspend fun restoreSettings(
        nowPlayingStyle: NowPlayingStyle? = null,
        nowPlayingBlendStyle: NowPlayingBlendStyle? = null,
        nowPlayingSeekbarStyle: NowPlayingSeekbarStyle? = null,
        nowPlayingShowTrackBadges: Boolean? = null,
        nowPlayingAudioReactiveBg: Boolean? = null,
        appWallpaperPath: String? = null,
        appWallpaperEnabled: Boolean? = null,
        appWallpaperTransparency: Float? = null,
    ) {
        safeEdit { prefs ->
            nowPlayingStyle?.let { prefs[KEY_NOW_PLAYING_STYLE] = it.name }
            nowPlayingBlendStyle?.let { prefs[KEY_NOW_PLAYING_BLEND_STYLE] = it.name }
            nowPlayingSeekbarStyle?.let { prefs[KEY_NOW_PLAYING_SEEKBAR_STYLE] = it.name }
            nowPlayingShowTrackBadges?.let { prefs[KEY_NOW_PLAYING_SHOW_TRACK_BADGES] = it }
            nowPlayingAudioReactiveBg?.let { prefs[KEY_NOW_PLAYING_AUDIO_REACTIVE_BG] = it }
            appWallpaperPath?.takeIf { it.isNotBlank() }?.let { prefs[KEY_APP_WALLPAPER_PATH] = it }
            appWallpaperEnabled?.let { prefs[KEY_APP_WALLPAPER_ENABLED] = it }
            appWallpaperTransparency?.let {
                prefs[KEY_APP_WALLPAPER_TRANSPARENCY] = it.coerceIn(0f, 1f)
            }
        }
    }

    private suspend fun safeEdit(transform: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        try {
            dataStore.edit(transform)
        } catch (err: IOException) {
            PDLog.e(PDLog.UI, "DATASTORE_WRITE_ERR", "err=${err.message}", err)
        }
    }

    companion object {
        const val DEFAULT_APP_WALLPAPER_TRANSPARENCY = 0.70f

        private val KEY_NOW_PLAYING_STYLE = stringPreferencesKey("now_playing_style")
        private val KEY_NOW_PLAYING_BLEND_STYLE = stringPreferencesKey("now_playing_blend_style")
        private val KEY_NOW_PLAYING_SEEKBAR_STYLE = stringPreferencesKey("now_playing_seekbar_style")
        private val KEY_NOW_PLAYING_SHOW_TRACK_BADGES = booleanPreferencesKey("now_playing_show_track_badges")
        private val KEY_NOW_PLAYING_AUDIO_REACTIVE_BG = booleanPreferencesKey("now_playing_audio_reactive_bg")
        private val KEY_APP_WALLPAPER_PATH = stringPreferencesKey("app_wallpaper_path")
        private val KEY_APP_WALLPAPER_ENABLED = booleanPreferencesKey("app_wallpaper_enabled")
        private val KEY_APP_WALLPAPER_TRANSPARENCY = floatPreferencesKey("app_wallpaper_transparency")
    }
}
