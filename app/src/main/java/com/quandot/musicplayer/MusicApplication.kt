/** MusicApplication — Application entrypoint configuring diagnostics, [AlbumArtManager], and memory trimming. */
package com.quandot.musicplayer

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.lsposed.hiddenapibypass.HiddenApiBypass

import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.audio.AudioReactiveAnalyzer
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.audio.LocaleChangedReceiver
import com.quandot.musicplayer.core.audio.PlaybackNotificationChannelSync
import com.quandot.musicplayer.core.audio.PlaybackService
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.designsystem.color.AlbumColorPaletteCache
import com.quandot.musicplayer.core.designsystem.components.AsyncResourceImageCache
import com.quandot.musicplayer.core.designsystem.components.EmptyCoverRasterCache
import com.quandot.musicplayer.core.designsystem.components.PortraitBackdropBitmapCache
import com.quandot.musicplayer.core.network.webdav.WebDavLibraryScanner
import com.quandot.musicplayer.feature.settings.data.OpenSourceLicenses

// ═══ Application ═══
class MusicApplication : Application() {

    private val localeChangedReceiver = LocaleChangedReceiver()

    companion object {
        fun trimUiHiddenCaches(context: android.content.Context) {
            val appCtx = context.applicationContext
            runCatching {
                AlbumArtManager.getInstance(appCtx).onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                AudioReactiveAnalyzer.trimMemory()
                OpenSourceLicenses.clearCaches()
                PortraitBackdropBitmapCache.clearCache()
                EmptyCoverRasterCache.clearCache()
                AsyncResourceImageCache.clearCache()
            }.onFailure { err ->
                PDLog.w(PDLog.UI, "TRIM_UI_HIDDEN_ERR", "err=${err.message}")
            }
        }

        /**
         * Supervised process-lifetime scope for final persistence flushes that must outlive
         * `ViewModel.onCleared()` without leaking ad-hoc unsupervised `CoroutineScope`s.
         */
        val persistenceScope: CoroutineScope = CoroutineScope(
            SupervisorJob() + AppDispatchers.ioWorker + CoroutineExceptionHandler { _, t ->
                PDLog.e(PDLog.PLAYBACK, "PERSISTENCE_SCOPE_ERR", "err=${t.message}", t)
            },
        )
    }

    override fun onCreate() {
        super.onCreate()
        PerfTrace.section("PD:App:OnCreate") {
            exemptBluetoothHiddenApis()
            AppLogManager.init(this)
            AlbumArtManager.init(this)
            val isLowRam = runCatching {
                (getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
            }.getOrDefault(defaultValue = false)
            PortraitBackdropBitmapCache.configure(isLowRam = isLowRam)
            EmptyCoverRasterCache.prewarmBackground(this)
            registerLocaleChangedFallback()
            persistenceScope.launch {
                PlaybackNotificationChannelSync.sync(this@MusicApplication, forceChannelLookup = true)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        persistenceScope.launch {
            PlaybackNotificationChannelSync.sync(this@MusicApplication, forceChannelLookup = true)
        }
        PlaybackService.onLocaleChanged()
    }

    private fun registerLocaleChangedFallback() {
        runCatching {
            ContextCompat.registerReceiver(
                this,
                localeChangedReceiver,
                IntentFilter(Intent.ACTION_LOCALE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.onFailure { err ->
            PDLog.w(PDLog.UI, "LOCALE_RECEIVER_REG_FAIL", "err=${err.message}")
        }
    }

    private fun exemptBluetoothHiddenApis() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        runCatching {
            HiddenApiBypass.addHiddenApiExemptions(
                "Landroid/bluetooth/BluetoothA2dp;",
                "Landroid/bluetooth/BluetoothCodecConfig;",
                "Landroid/bluetooth/BluetoothCodecConfig\$Builder;",
                "Landroid/bluetooth/BluetoothCodecStatus;",
                "Landroid/bluetooth/BluetoothCodecType;",
                "Landroid/bluetooth/BluetoothDevice;",
            )
        }.onFailure { err ->
            PDLog.w(PDLog.BLUETOOTH, "HIDDEN_API_EXEMPT_FAIL", "err=${err.message}")
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        try {
            AlbumArtManager.getInstance(this).onTrimMemory(level)
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
                EmptyCoverRasterCache.clearCache()
                AsyncResourceImageCache.clearCache()
                AudioSpecsHelper.clearCache()
                AudioReactiveAnalyzer.trimMemory()
                WebDavLibraryScanner.clearProbeCache()
                LyricsRepository.getInstance(this).clearMemoryCache()
                OpenSourceLicenses.clearCaches()
                PortraitBackdropBitmapCache.clearCache()
                AlbumColorPaletteCache.clearCache()
            } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                AudioReactiveAnalyzer.trimMemory()
                OpenSourceLicenses.clearCaches()
                PortraitBackdropBitmapCache.clearCache()
                EmptyCoverRasterCache.clearCache()
            }
        } catch (e: Exception) {
            PDLog.w(PDLog.UI, "TRIM_MEMORY_ERR", "level=$level err=${e.message}")
        }
    }
}
