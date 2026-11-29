package com.quandot.musicplayer.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.quandot.musicplayer.debug.PDLog
import com.quandot.musicplayer.model.NowPlayingBlendStyle
import com.quandot.musicplayer.model.NowPlayingSeekbarStyle
import com.quandot.musicplayer.model.NowPlayingStyle
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "playdepth_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { err ->
        PDLog.w(PDLog.UI, "DATASTORE_CORRUPT", "err=${err.message}")
        emptyPreferences()
    }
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

    private suspend fun safeEdit(transform: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        try {
            dataStore.edit(transform)
        } catch (err: IOException) {
            PDLog.e(PDLog.UI, "DATASTORE_WRITE_ERR", "err=${err.message}", err)
        }
    }

    companion object {
        private val KEY_NOW_PLAYING_STYLE = stringPreferencesKey("now_playing_style")
        private val KEY_NOW_PLAYING_BLEND_STYLE = stringPreferencesKey("now_playing_blend_style")
        private val KEY_NOW_PLAYING_SEEKBAR_STYLE = stringPreferencesKey("now_playing_seekbar_style")
    }
}
