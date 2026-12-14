/**
 * AsyncResourceImage — Lightweight off-main-thread raster drawable loader with bounded RAM cache.
 *
 * @remarks
 * Replaces a full image-loader pipeline for the few bundled static APK raster drawables
 * (`ic_launcher_monochrome`, `ic_splash_logo`, `avatar_maintainer_quandot`) so cold startup
 * allocates zero disk-cache journals or duplicate heap pools while keeping bitmap decoding
 * strictly off `Dispatchers.Main`.
 *
 * @see com.quandot.musicplayer.MusicApplication
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.core.common.AppDispatchers

// ═══ Constants ═══
private const val MAX_CACHED_RESOURCE_BITMAPS = 8

// ═══ Cache ═══
internal object AsyncResourceImageCache {
    private val cache = LruCache<Int, ImageBitmap>(MAX_CACHED_RESOURCE_BITMAPS)

    fun get(@DrawableRes resId: Int): ImageBitmap? = cache.get(resId)

    fun put(@DrawableRes resId: Int, bitmap: ImageBitmap) {
        cache.put(resId, bitmap)
    }

    fun clearCache() {
        cache.evictAll()
    }
}

// ═══ Public Composable ═══
@Composable
internal fun AsyncResourceImage(
    @DrawableRes resId: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    colorFilter: ColorFilter? = null,
) {
    val context = LocalContext.current
    val bitmapState = produceState(initialValue = AsyncResourceImageCache.get(resId), key1 = resId, key2 = context) {
        if (value != null) return@produceState
        val decoded = withContext(AppDispatchers.backgroundWorker) {
            runCatching {
                BitmapFactory.decodeResource(context.resources, resId)?.asImageBitmap()
            }.getOrNull()
        }
        if (decoded != null) {
            AsyncResourceImageCache.put(resId, decoded)
            value = decoded
        }
    }

    val bitmap = bitmapState.value
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            contentScale = contentScale,
            colorFilter = colorFilter,
            modifier = modifier,
        )
    } else {
        Box(modifier = modifier)
    }
}
