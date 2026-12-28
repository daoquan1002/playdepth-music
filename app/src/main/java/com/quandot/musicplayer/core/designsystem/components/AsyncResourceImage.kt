/** AsyncResourceImage — Lightweight off-main-thread raster drawable loader with bounded RAM cache. */
package com.quandot.musicplayer.core.designsystem.components

import android.content.res.Resources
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.util.packInts
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.common.AppDispatchers

// ═══ Constants ═══
private const val MAX_CACHED_RESOURCE_BITMAPS = 8
private const val SIZE_BUCKET_STEP_PX = 64

// ═══ Cache ═══
internal object AsyncResourceImageCache {
    private val cache = LruCache<Long, ImageBitmap>(MAX_CACHED_RESOURCE_BITMAPS)

    fun get(@DrawableRes resId: Int, targetBucketPx: Int = 0): ImageBitmap? =
        cache.get(packInts(resId, targetBucketPx))

    fun put(@DrawableRes resId: Int, targetBucketPx: Int = 0, bitmap: ImageBitmap) {
        cache.put(packInts(resId, targetBucketPx), bitmap)
    }

    fun clearCache() {
        cache.evictAll()
    }
}

// ═══ Sampling Helpers ═══
internal fun computeResourceInSampleSize(
    srcWidth: Int,
    srcHeight: Int,
    reqMaxPx: Int,
): Int {
    if ((srcWidth <= 0) || (srcHeight <= 0) || (reqMaxPx <= 0)) return 1
    var sampleSize = 1
    val maxDim = maxOf(srcWidth, srcHeight)
    while ((maxDim / (sampleSize * 2)) >= reqMaxPx) {
        sampleSize *= 2
    }
    return sampleSize
}

internal fun quantizeResourceSizeBucketPx(reqMaxPx: Int): Int {
    if (reqMaxPx <= 0) return 0
    return (((reqMaxPx + SIZE_BUCKET_STEP_PX - 1) / SIZE_BUCKET_STEP_PX) * SIZE_BUCKET_STEP_PX)
}

private fun decodeSampledResource(
    resources: Resources,
    @DrawableRes resId: Int,
    reqMaxPx: Int,
): ImageBitmap? {
    if (reqMaxPx <= 0) {
        return BitmapFactory.decodeResource(resources, resId)?.asImageBitmap()
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeResource(resources, resId, bounds)
    val sampleSize = computeResourceInSampleSize(bounds.outWidth, bounds.outHeight, reqMaxPx)
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return BitmapFactory.decodeResource(resources, resId, decodeOpts)?.asImageBitmap()
}

// ═══ Public Composable ═══
@Composable
internal fun AsyncResourceImage(
    @DrawableRes resId: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    colorFilter: ColorFilter? = null,
    maxSizeDp: Dp = Dp.Unspecified,
) {
    val resources = LocalResources.current
    val density = LocalDensity.current
    val reqMaxPx = if (maxSizeDp != Dp.Unspecified) {
        with(density) { maxSizeDp.roundToPx().coerceAtLeast(1) }
    } else {
        0
    }
    val bucketPx = quantizeResourceSizeBucketPx(reqMaxPx)
    val bitmapState = produceState(
        initialValue = AsyncResourceImageCache.get(resId, bucketPx),
        key1 = resId,
        key2 = resources,
        key3 = bucketPx,
    ) {
        if (value != null) return@produceState
        val decoded = withContext(AppDispatchers.backgroundWorker) {
            runCatching {
                decodeSampledResource(resources, resId, bucketPx)
            }.getOrNull()
        }
        if (decoded != null) {
            AsyncResourceImageCache.put(resId, bucketPx, decoded)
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
