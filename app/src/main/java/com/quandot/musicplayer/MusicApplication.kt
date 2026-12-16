/**
 * MusicApplication — Application entrypoint configuring diagnostics, [AlbumArtManager], and memory trimming.
 *
 * @remarks
 * Initializes `AppLogManager` and [AlbumArtManager] before any Activity or `MediaSessionService`
 * starts so cold-start diagnostics and the dedicated 13% heap L1 + WebP L2 artwork cache are
 * ready immediately, while avoiding any duplicate image-loader cache pools.
 *
 * @see AlbumArtManager
 * @see AppLogManager
 */
package com.quandot.musicplayer

// External SDK / Jetpack / third-party libraries
import android.app.Application
import android.content.ComponentCallbacks2

// Internal modules
import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.audio.AudioReactiveAnalyzer
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.common.AppLogManager
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.database.lyrics.LyricsRepository
import com.quandot.musicplayer.core.designsystem.components.AsyncResourceImageCache
import com.quandot.musicplayer.core.designsystem.components.EmptyCoverRasterCache
import com.quandot.musicplayer.core.designsystem.components.FluidPaletteCache
import com.quandot.musicplayer.core.designsystem.components.ModernArtworkColorCache
import com.quandot.musicplayer.core.designsystem.components.PortraitBackdropBitmapCache
import com.quandot.musicplayer.core.designsystem.theme.MaterialYouColorEngine
import com.quandot.musicplayer.core.network.webdav.WebDavLibraryScanner
import com.quandot.musicplayer.feature.settings.data.OpenSourceLicenses

// ═══ Application ═══
class MusicApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        PerfTrace.section("PD:App:OnCreate") {
            AppLogManager.init(this)
            AlbumArtManager.init(this)
            EmptyCoverRasterCache.prewarmBackground(this)
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        try {
            AlbumArtManager.getInstance(this).onTrimMemory(level)
            if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
            ) {
                EmptyCoverRasterCache.clearCache()
            }
            when {
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
                    AsyncResourceImageCache.clearCache()
                    AudioSpecsHelper.clearCache()
                    AudioReactiveAnalyzer.trimMemory()
                    WebDavLibraryScanner.clearProbeCache()
                    LyricsRepository.getInstance(this).clearMemoryCache()
                    OpenSourceLicenses.clearCaches()
                    PortraitBackdropBitmapCache.clearCache()
                    ModernArtworkColorCache.clearCache()
                    FluidPaletteCache.clearCache()
                    MaterialYouColorEngine.clearCaches()
                }
                level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                    level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                    level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                    AudioReactiveAnalyzer.trimMemory()
                    OpenSourceLicenses.clearCaches()
                    PortraitBackdropBitmapCache.clearCache()
                }
            }
        } catch (_: Exception) {
        }
    }
}
