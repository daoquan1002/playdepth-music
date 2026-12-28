/** AlbumArtImage — Lifecycle-aware Compose artwork renderer backed by [AlbumArtManager]. */
package com.quandot.musicplayer.core.designsystem.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint as AndroidPaint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.AlbumArtRequest
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.common.AppDispatchers

import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalAppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.ThemedArtworkIcon
import com.quandot.musicplayer.core.designsystem.theme.themedDrawableRes

// ═══ Constants ═══
private const val HIGH_RES_CROSSFADE_MS = 180
private const val THUMB_CROSSFADE_MS = 60
private const val FAST_CACHE_SNAP_THRESHOLD_NS = 45_000_000L
private const val MAX_TRANSIENT_ART_RETRIES = 2
private const val TRANSIENT_RETRY_BASE_DELAY_MS = 450L
internal const val EMPTY_COVER_RASTER_SIZE_PX = 512
private val EMPTY_COVER_COBALT_BG_COLOR = Color(0xFF151821)
private val EMPTY_COVER_GOLD_BG_COLOR = Color(0xFFEAE7DE)
private val DEFAULT_SONG_ART_SHAPE = RoundedCornerShape(8.dp)
private val DEFAULT_ALBUM_ART_SHAPE = RoundedCornerShape(12.dp)

internal const val FEATHER_CROSSFADE_AGSL_SHADER = """
uniform shader uFrom;
uniform shader uTo;
uniform float uProgress;
uniform float uHeight;
uniform float uStripH;
uniform float uClearPx;
uniform float uUseQuintic;

float evalCurve(float t) {
    float c = clamp(t, 0.0, 1.0);
    if (uUseQuintic > 0.5) {
        return c * c * c * (c * (c * 6.0 - 15.0) + 10.0);
    }
    return c * c * (3.0 - 2.0 * c);
}

half4 main(float2 fragCoord) {
    half4 fromCol = uFrom.eval(fragCoord);
    half4 toCol = uTo.eval(fragCoord);
    half4 blended = mix(fromCol, toCol, half(clamp(uProgress, 0.0, 1.0)));
    float span = max(uStripH - uClearPx, 1.0);
    float mask = 1.0;
    if (fragCoord.y < uStripH) {
        mask = evalCurve((fragCoord.y - uClearPx) / span);
    } else if (fragCoord.y > (uHeight - uStripH)) {
        mask = evalCurve(((uHeight - fragCoord.y) - uClearPx) / span);
    }
    return blended * half(mask);
}
"""

// ═══ Empty Cover Raster Cache ═══

private const val EMPTY_COVER_RASTER_CACHE_MAX = 6

private data class EmptyCoverRasterKey(
    val resId: Int,
    val bgArgb: Int,
    val fgArgb: Int,
)

/**
 * Shared RAM cache holding pre-baked 512x512 `ARGB_8888` bitmaps for `ic_cover_empty`,
 * `ic_cover_empty_light`, and dynamically tinted `ic_cover_empty_mono` so fallback rendering
 * avoids color banding and main-thread VectorDrawable software rasterization.
 */
internal object EmptyCoverRasterCache {
    private val cache = ConcurrentHashMap<EmptyCoverRasterKey, ImageBitmap>(4)
    private val locks = ConcurrentHashMap<EmptyCoverRasterKey, Any>(4)
    private val prewarmScope = CoroutineScope(
        SupervisorJob() + AppDispatchers.backgroundWorker + CoroutineExceptionHandler { _, t ->
            com.quandot.musicplayer.core.common.PDLog.e(
                com.quandot.musicplayer.core.common.PDLog.ART_CACHE,
                "EMPTY_COVER_PREWARM_ERR",
                "err=${t.message}",
                t,
            )
        },
    )

    fun get(
        @DrawableRes resId: Int,
        bgArgb: Int = 0,
        fgArgb: Int = 0,
    ): ImageBitmap? = cache[EmptyCoverRasterKey(resId, bgArgb, fgArgb)]

    fun clearCache() {
        cache.clear()
    }

    suspend fun getOrBake(
        context: Context,
        @DrawableRes resId: Int,
        sizePx: Int = EMPTY_COVER_RASTER_SIZE_PX,
        bgArgb: Int = 0,
        fgArgb: Int = 0,
    ): ImageBitmap? {
        val key = EmptyCoverRasterKey(resId, bgArgb, fgArgb)
        cache[key]?.let { return it }
        val appContext = context.applicationContext
        return withContext(AppDispatchers.backgroundWorker) {
            bakeIfAbsent(appContext, resId, sizePx, bgArgb, fgArgb)
        }
    }

    fun prewarmBackground(context: Context) {
        if (cache.containsKey(EmptyCoverRasterKey(R.drawable.ic_cover_empty, 0, 0)) &&
            cache.containsKey(EmptyCoverRasterKey(R.drawable.ic_cover_empty_light, 0, 0))
        ) {
            return
        }
        val appContext = context.applicationContext
        prewarmScope.launch {
            prewarmAsync(appContext)
        }
    }

    suspend fun prewarmAsync(context: Context) {
        val appContext = context.applicationContext
        withContext(AppDispatchers.backgroundWorker) {
            bakeIfAbsent(appContext, R.drawable.ic_cover_empty, EMPTY_COVER_RASTER_SIZE_PX, 0, 0)
            bakeIfAbsent(appContext, R.drawable.ic_cover_empty_light, EMPTY_COVER_RASTER_SIZE_PX, 0, 0)
        }
    }

    private fun bakeIfAbsent(
        appContext: Context,
        @DrawableRes resId: Int,
        sizePx: Int,
        bgArgb: Int,
        fgArgb: Int,
    ): ImageBitmap? {
        val key = EmptyCoverRasterKey(resId, bgArgb, fgArgb)
        cache[key]?.let { return it }
        val lock = locks.computeIfAbsent(key) { Any() }
        return synchronized(lock) {
            cache[key]?.let { return@synchronized it }
            runCatching {
                val safeSize = sizePx.coerceAtLeast(1)
                val drawable = ContextCompat.getDrawable(appContext, resId)?.mutate()
                    ?: return@runCatching null
                val bitmap = createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                if ((bgArgb != 0) || (fgArgb != 0)) {
                    canvas.drawColor(bgArgb)
                    drawable.colorFilter = PorterDuffColorFilter(fgArgb, PorterDuff.Mode.SRC_IN)
                }
                drawable.setBounds(0, 0, safeSize, safeSize)
                drawable.draw(canvas)
                if (cache.size >= EMPTY_COVER_RASTER_CACHE_MAX) {
                    cache.clear()
                }
                bitmap.asImageBitmap().also { baked ->
                    cache[key] = baked
                }
            }.getOrNull()
        }
    }
}

internal fun resolveEmptyCoverDrawableRes(colorTheme: AppColorTheme): Int = when (colorTheme) {
    AppColorTheme.COBALT -> R.drawable.ic_cover_empty
    AppColorTheme.GOLD -> R.drawable.ic_cover_empty_light
    AppColorTheme.MONET -> R.drawable.ic_cover_empty_mono
}

internal fun resolveEmptyCoverPlaceholderColor(
    colorTheme: AppColorTheme,
    monetColor: Color = EMPTY_COVER_COBALT_BG_COLOR,
): Color = when (colorTheme) {
    AppColorTheme.COBALT -> EMPTY_COVER_COBALT_BG_COLOR
    AppColorTheme.GOLD -> EMPTY_COVER_GOLD_BG_COLOR
    AppColorTheme.MONET -> monetColor
}

@Immutable
private data class LoadedArtState(
    val bitmap: ImageBitmap,
    val keepBackdropForFade: Boolean,
)

// ═══ Fast-Scroll Velocity Tracking ═══

/**
 * Root-hoisted [AlbumArtManager] instance provided once by `MainActivity` so lazy list items
 * never query `LocalContext.current` or `AlbumArtManager.getInstance(...)` per row.
 */
val LocalAlbumArtManager = staticCompositionLocalOf<AlbumArtManager?> { null }

/**
 * Root-hoisted [AlbumArtManager.cacheVersion] state provided once by `MainActivity` so scrolling
 * lists share a single `StateFlow` collector instead of spawning one subscription per visible row.
 */
val LocalAlbumArtCacheVersion = staticCompositionLocalOf<State<Long>?> { null }

// ═══ Public Composables ═══

@Immutable
internal data class VerticalFeatherSpec(
    val fadeEndFrac: Float,
    val steps: Int,
    val useQuintic: Boolean,
    val clearMarginDp: Dp = 3.dp,
)

internal fun evalVerticalFeatherCurve(t: Float, useQuintic: Boolean): Float = if (useQuintic) {
    (t * t * t) * ((t * ((t * 6f) - 15f)) + 10f)
} else {
    (t * t) * (3f - (2f * t))
}

/**
 * Evaluates the exact single-pass vertical feather alpha at vertical pixel [yPx] for a container
 * of height [containerHeightPx], matching both the `LinearGradient` mask and AGSL crossfade shader.
 */
internal fun evalSinglePassVerticalFeatherMask(
    yPx: Float,
    containerHeightPx: Float,
    clearMarginPx: Float,
    spec: VerticalFeatherSpec,
): Float {
    val safeH = containerHeightPx.coerceAtLeast(1f)
    val stripH = (safeH * spec.fadeEndFrac)
        .coerceAtMost(safeH * 0.5f)
        .coerceAtLeast(1f)
    val clearStopInStrip = (clearMarginPx / stripH).coerceIn(0.02f, 0.25f)
    val clearPx = stripH * clearStopInStrip
    val span = (stripH - clearPx).coerceAtLeast(1f)
    return when {
        yPx < stripH -> evalVerticalFeatherCurve(((yPx - clearPx) / span).coerceIn(0f, 1f), spec.useQuintic)
        yPx > (safeH - stripH) -> evalVerticalFeatherCurve((((safeH - yPx) - clearPx) / span).coerceIn(0f, 1f), spec.useQuintic)
        else -> 1f
    }
}

/**
 * Computes the effective composited alpha when blending two opaque images first and applying
 * [maskAlpha] once (`mix(from, to, progress) * maskAlpha`), invariant to [progress].
 */
internal fun evalSinglePassFeatheredCrossfadeAlpha(
    maskAlpha: Float,
    progress: Float,
): Float {
    val clampedMask = maskAlpha.coerceIn(0f, 1f)
    val clampedProgress = progress.coerceIn(0f, 1f)
    val blendedOpaqueAlpha = (1f - clampedProgress) + clampedProgress
    return blendedOpaqueAlpha * clampedMask
}

/**
 * Decides whether `AlbumArtImage` should keep displaying [lastDisplayedBitmap] while an async load
 * is in flight instead of flashing `EmptyCoverFallback`.
 */
internal fun shouldHoldPreviousArtwork(
    holdPreviousWhileLoading: Boolean,
    isKnownMissing: Boolean,
    loadResolvedEmpty: Boolean,
    hasSameKeyBackdrop: Boolean,
    hasPreviousBitmap: Boolean,
): Boolean = holdPreviousWhileLoading &&
    !isKnownMissing &&
    !loadResolvedEmpty &&
    !hasSameKeyBackdrop &&
    hasPreviousBitmap

internal fun buildVerticalFeatherGradientColorsAndStops(
    containerHeightPx: Float,
    clearMarginPx: Float,
    spec: VerticalFeatherSpec,
): Pair<IntArray, FloatArray> {
    val safeH = containerHeightPx.coerceAtLeast(1f)
    val stripH = (safeH * spec.fadeEndFrac)
        .coerceAtMost(safeH * 0.5f)
        .coerceAtLeast(1f)
    val clearStopInStrip = (clearMarginPx / stripH).coerceIn(0.02f, 0.25f)
    val spanInStrip = (1f - clearStopInStrip).coerceAtLeast(0.01f)
    val stripFrac = (stripH / safeH).coerceIn(0.001f, 0.5f)
    val steps = spec.steps.coerceAtLeast(2)

    val count = (steps * 2) + 4
    val colors = IntArray(count)
    val stops = FloatArray(count)
    var idx = 0

    colors[idx] = 0x00000000
    stops[idx] = 0f
    idx++

    colors[idx] = 0x00000000
    stops[idx] = (clearStopInStrip * stripFrac).coerceIn(0f, 1f)
    idx++

    for (i in 1 until steps) {
        val t = i.toFloat() / steps
        val a = (evalVerticalFeatherCurve(t, spec.useQuintic) * 255f).toInt().coerceIn(0, 255)
        colors[idx] = a shl 24
        stops[idx] = ((clearStopInStrip + (spanInStrip * t)) * stripFrac).coerceIn(0f, 1f)
        idx++
    }

    colors[idx] = 0xFF000000.toInt()
    stops[idx] = stripFrac
    idx++

    val bottomStartFrac = (1f - stripFrac).coerceIn(stripFrac, 1f)
    colors[idx] = 0xFF000000.toInt()
    stops[idx] = bottomStartFrac
    idx++

    for (i in 1 until steps) {
        val t = i.toFloat() / steps
        val a = (evalVerticalFeatherCurve(1f - t, spec.useQuintic) * 255f).toInt().coerceIn(0, 255)
        colors[idx] = a shl 24
        stops[idx] = (bottomStartFrac + ((spanInStrip * t) * stripFrac)).coerceIn(0f, 1f)
        idx++
    }

    colors[idx] = 0x00000000
    stops[idx] = (bottomStartFrac + (spanInStrip * stripFrac)).coerceIn(0f, 1f)
    idx++

    colors[idx] = 0x00000000
    stops[idx] = 1f

    return colors to stops
}

@Composable
private fun FeatheredBitmapImage(
    bitmap: ImageBitmap,
    spec: VerticalFeatherSpec,
    modifier: Modifier = Modifier,
    alphaProvider: (() -> Float)? = null,
) {
    val androidBitmap = remember(bitmap) {
        runCatching { bitmap.asAndroidBitmap() }.getOrNull()
    }
    if ((androidBitmap == null) || androidBitmap.isRecycled) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .then(
                    if (alphaProvider != null) {
                        Modifier.graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) }
                    } else {
                        Modifier
                    },
                )
                .verticalFeatherOffscreenMask(spec),
        )
        return
    }
    Box(
        modifier = modifier.drawWithCache {
            val cw = size.width
            val ch = size.height
            if ((cw <= 1f) || (ch <= 1f) || androidBitmap.isRecycled) {
                return@drawWithCache onDrawBehind { }
            }
            val bw = androidBitmap.width.toFloat().coerceAtLeast(1f)
            val bh = androidBitmap.height.toFloat().coerceAtLeast(1f)
            val scale = maxOf(cw / bw, ch / bh)
            val dx = (cw - (bw * scale)) * 0.5f
            val dy = (ch - (bh * scale)) * 0.5f
            val cropMatrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(dx, dy)
            }
            val bmpShader = BitmapShader(androidBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(cropMatrix)
            }
            val (colors, stops) = buildVerticalFeatherGradientColorsAndStops(
                containerHeightPx = ch,
                clearMarginPx = spec.clearMarginDp.toPx(),
                spec = spec,
            )
            val maskShader = LinearGradient(0f, 0f, 0f, ch, colors, stops, Shader.TileMode.CLAMP)
            val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.FILTER_BITMAP_FLAG).apply {
                shader = ComposeShader(bmpShader, maskShader, PorterDuff.Mode.DST_IN)
            }
            onDrawBehind {
                if (!androidBitmap.isRecycled) {
                    val alphaInt = if (alphaProvider != null) {
                        (alphaProvider().coerceIn(0f, 1f) * 255f).toInt()
                    } else {
                        255
                    }
                    if (alphaInt > 0) {
                        paint.alpha = alphaInt
                        drawContext.canvas.nativeCanvas.drawRect(0f, 0f, cw, ch, paint)
                    }
                }
            }
        },
    )
}

@Composable
internal fun CrossfadeFeatheredSlot(
    fromBitmap: ImageBitmap?,
    toBitmap: ImageBitmap?,
    spec: VerticalFeatherSpec,
    progressProvider: () -> Float,
    isTransitioning: Boolean,
    modifier: Modifier = Modifier,
) {
    val colorTheme = LocalAppColorTheme.current
    val emptyResId = resolveEmptyCoverDrawableRes(colorTheme)
    val isMonet = colorTheme == AppColorTheme.MONET
    val activeColorScheme = MaterialTheme.colorScheme
    val emptyBgArgb = if (isMonet) activeColorScheme.primaryContainer.toArgb() else 0
    val emptyFgArgb = if (isMonet) activeColorScheme.onPrimaryContainer.toArgb() else 0
    val emptyRaster = EmptyCoverRasterCache.get(emptyResId, emptyBgArgb, emptyFgArgb)
    val resolvedTo = toBitmap ?: emptyRaster
    val resolvedFrom = if (isTransitioning) (fromBitmap ?: emptyRaster) else null

    if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) && (resolvedTo != null)) {
        val toAndroid = remember(resolvedTo) { runCatching { resolvedTo.asAndroidBitmap() }.getOrNull() }
        val fromAndroid = remember(resolvedFrom) { resolvedFrom?.let { runCatching { it.asAndroidBitmap() }.getOrNull() } }
        if ((toAndroid != null) && !toAndroid.isRecycled) {
            AgslPersistentFeatheredCover(
                fromBitmap = fromAndroid?.takeIf { !it.isRecycled },
                toBitmap = toAndroid,
                isTransitioning = isTransitioning && (fromAndroid != null) && !fromAndroid.isRecycled && (fromAndroid !== toAndroid),
                spec = spec,
                progressProvider = progressProvider,
                modifier = modifier,
            )
            return
        }
    }

    if (!isTransitioning) {
        if (resolvedTo != null) {
            FeatheredBitmapImage(
                bitmap = resolvedTo,
                spec = spec,
                modifier = modifier,
            )
        } else {
            Box(modifier = modifier.verticalFeatherOffscreenMask(spec)) {
                EmptyCoverFallback()
            }
        }
        return
    }

    if ((resolvedFrom != null) && (resolvedTo != null)) {
        if (resolvedFrom === resolvedTo) {
            FeatheredBitmapImage(
                bitmap = resolvedTo,
                spec = spec,
                modifier = modifier,
            )
            return
        }
        CrossfadeFeatheredBitmapImage(
            fromBitmap = resolvedFrom,
            toBitmap = resolvedTo,
            spec = spec,
            progressProvider = progressProvider,
            modifier = modifier,
        )
        return
    }

    Box(modifier = modifier.verticalFeatherOffscreenMask(spec)) {
        if (resolvedFrom != null) {
            Image(
                bitmap = resolvedFrom,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            EmptyCoverFallback()
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    alpha = progressProvider().coerceIn(0f, 1f)
                },
        ) {
            if (resolvedTo != null) {
                Image(
                    bitmap = resolvedTo,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                EmptyCoverFallback()
            }
        }
    }
}

@Composable
internal fun CrossfadeFeatheredBitmapImage(
    fromBitmap: ImageBitmap,
    toBitmap: ImageBitmap,
    spec: VerticalFeatherSpec,
    progressProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val fromAndroid = remember(fromBitmap) { runCatching { fromBitmap.asAndroidBitmap() }.getOrNull() }
        val toAndroid = remember(toBitmap) { runCatching { toBitmap.asAndroidBitmap() }.getOrNull() }
        if ((fromAndroid != null) && !fromAndroid.isRecycled && (toAndroid != null) && !toAndroid.isRecycled) {
            AgslCrossfadeFeatheredBitmapImage(
                fromBitmap = fromAndroid,
                toBitmap = toAndroid,
                spec = spec,
                progressProvider = progressProvider,
                modifier = modifier,
            )
            return
        }
    }

    Box(modifier = modifier.verticalFeatherOffscreenMask(spec)) {
        Image(
            bitmap = fromBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Image(
            bitmap = toBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    alpha = progressProvider().coerceIn(0f, 1f)
                },
        )
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AgslPersistentFeatheredCover(
    fromBitmap: Bitmap?,
    toBitmap: Bitmap,
    isTransitioning: Boolean,
    spec: VerticalFeatherSpec,
    progressProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val shader = remember {
        runCatching { RuntimeShader(FEATHER_CROSSFADE_AGSL_SHADER) }.getOrNull()
    }
    if (shader == null) {
        if (!isTransitioning || (fromBitmap == null) || (fromBitmap === toBitmap)) {
            FeatheredBitmapImage(
                bitmap = remember(toBitmap) { toBitmap.asImageBitmap() },
                spec = spec,
                modifier = modifier,
            )
        } else {
            Box(modifier = modifier.verticalFeatherOffscreenMask(spec)) {
                Image(
                    bitmap = remember(fromBitmap) { fromBitmap.asImageBitmap() },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Image(
                    bitmap = remember(toBitmap) { toBitmap.asImageBitmap() },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            alpha = progressProvider().coerceIn(0f, 1f)
                        },
                )
            }
        }
        return
    }
    Box(
        modifier = modifier.drawWithCache {
            val cw = size.width
            val ch = size.height
            if ((cw <= 1f) || (ch <= 1f) || toBitmap.isRecycled) {
                return@drawWithCache onDrawBehind { }
            }
            val toShader = buildCenterCropBitmapShader(toBitmap, cw, ch)
            val activeCrossfade = isTransitioning && (fromBitmap != null) && !fromBitmap.isRecycled && (fromBitmap !== toBitmap)
            if (activeCrossfade) {
                val fromShader = buildCenterCropBitmapShader(fromBitmap, cw, ch)
                val stripH = (ch * spec.fadeEndFrac)
                    .coerceAtMost(ch * 0.5f)
                    .coerceAtLeast(1f)
                val clearStopInStrip = (spec.clearMarginDp.toPx() / stripH).coerceIn(0.02f, 0.25f)
                val clearPx = stripH * clearStopInStrip
                shader.setInputShader("uFrom", fromShader)
                shader.setInputShader("uTo", toShader)
                shader.setFloatUniform("uHeight", ch)
                shader.setFloatUniform("uStripH", stripH)
                shader.setFloatUniform("uClearPx", clearPx)
                shader.setFloatUniform("uUseQuintic", if (spec.useQuintic) 1f else 0f)
                val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.FILTER_BITMAP_FLAG).apply {
                    this.shader = shader
                }
                onDrawBehind {
                    if (!fromBitmap.isRecycled && !toBitmap.isRecycled) {
                        shader.setFloatUniform("uProgress", progressProvider().coerceIn(0f, 1f))
                        drawContext.canvas.nativeCanvas.drawRect(0f, 0f, cw, ch, paint)
                    }
                }
            } else {
                val (colors, stops) = buildVerticalFeatherGradientColorsAndStops(
                    containerHeightPx = ch,
                    clearMarginPx = spec.clearMarginDp.toPx(),
                    spec = spec,
                )
                val maskShader = LinearGradient(0f, 0f, 0f, ch, colors, stops, Shader.TileMode.CLAMP)
                val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.FILTER_BITMAP_FLAG).apply {
                    this.shader = ComposeShader(toShader, maskShader, PorterDuff.Mode.DST_IN)
                }
                onDrawBehind {
                    if (!toBitmap.isRecycled) {
                        drawContext.canvas.nativeCanvas.drawRect(0f, 0f, cw, ch, paint)
                    }
                }
            }
        },
    )
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AgslCrossfadeFeatheredBitmapImage(
    fromBitmap: Bitmap,
    toBitmap: Bitmap,
    spec: VerticalFeatherSpec,
    progressProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val shader = remember {
        runCatching { RuntimeShader(FEATHER_CROSSFADE_AGSL_SHADER) }.getOrNull()
    }
    if (shader == null) {
        Box(modifier = modifier.verticalFeatherOffscreenMask(spec)) {
            Image(
                bitmap = fromBitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Image(
                bitmap = toBitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        alpha = progressProvider().coerceIn(0f, 1f)
                    },
            )
        }
        return
    }
    Box(
        modifier = modifier.drawWithCache {
            val cw = size.width
            val ch = size.height
            if ((cw <= 1f) || (ch <= 1f) || fromBitmap.isRecycled || toBitmap.isRecycled) {
                return@drawWithCache onDrawBehind { }
            }
            val fromShader = buildCenterCropBitmapShader(fromBitmap, cw, ch)
            val toShader = buildCenterCropBitmapShader(toBitmap, cw, ch)
            val stripH = (ch * spec.fadeEndFrac)
                .coerceAtMost(ch * 0.5f)
                .coerceAtLeast(1f)
            val clearStopInStrip = (spec.clearMarginDp.toPx() / stripH).coerceIn(0.02f, 0.25f)
            val clearPx = stripH * clearStopInStrip
            shader.setInputShader("uFrom", fromShader)
            shader.setInputShader("uTo", toShader)
            shader.setFloatUniform("uHeight", ch)
            shader.setFloatUniform("uStripH", stripH)
            shader.setFloatUniform("uClearPx", clearPx)
            shader.setFloatUniform("uUseQuintic", if (spec.useQuintic) 1f else 0f)
            val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.FILTER_BITMAP_FLAG).apply {
                this.shader = shader
            }
            onDrawBehind {
                if (!fromBitmap.isRecycled && !toBitmap.isRecycled) {
                    shader.setFloatUniform("uProgress", progressProvider().coerceIn(0f, 1f))
                    drawContext.canvas.nativeCanvas.drawRect(0f, 0f, cw, ch, paint)
                }
            }
        },
    )
}

private fun buildCenterCropBitmapShader(bitmap: Bitmap, cw: Float, ch: Float): BitmapShader {
    val bw = bitmap.width.toFloat().coerceAtLeast(1f)
    val bh = bitmap.height.toFloat().coerceAtLeast(1f)
    val scale = maxOf(cw / bw, ch / bh)
    val dx = (cw - (bw * scale)) * 0.5f
    val dy = (ch - (bh * scale)) * 0.5f
    val cropMatrix = Matrix().apply {
        setScale(scale, scale)
        postTranslate(dx, dy)
    }
    return BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        setLocalMatrix(cropMatrix)
    }
}

internal fun Modifier.verticalFeatherOffscreenMask(spec: VerticalFeatherSpec): Modifier =
    this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithCache {
            val stripH = (size.height * spec.fadeEndFrac)
                .coerceAtMost(size.height * 0.5f)
                .coerceAtLeast(1f)
            val clearStop = (spec.clearMarginDp.toPx() / stripH).coerceIn(0.02f, 0.25f)
            val span = (1f - clearStop).coerceAtLeast(0.01f)
            val steps = spec.steps.coerceAtLeast(2)

            val topStops = buildList(steps + 2) {
                add(0f to Color.Transparent)
                add(clearStop to Color.Transparent)
                for (i in 1 until steps) {
                    val t = i.toFloat() / steps
                    add((clearStop + (span * t)) to Color.Black.copy(alpha = evalVerticalFeatherCurve(t, spec.useQuintic)))
                }
                add(1f to Color.Black)
            }.toTypedArray()

            val bottomStops = buildList(steps + 2) {
                add(0f to Color.Black)
                for (i in 1 until steps) {
                    val t = i.toFloat() / steps
                    add((span * t) to Color.Black.copy(alpha = evalVerticalFeatherCurve(1f - t, spec.useQuintic)))
                }
                add(span to Color.Transparent)
                add(1f to Color.Transparent)
            }.toTypedArray()

            val topMaskBrush = Brush.verticalGradient(colorStops = topStops, startY = 0f, endY = stripH)
            val bottomTopY = (size.height - stripH).coerceAtLeast(0f)
            val bottomMaskBrush = Brush.verticalGradient(colorStops = bottomStops, startY = bottomTopY, endY = size.height)
            val stripSize = Size(size.width, stripH)
            val bottomTopLeft = Offset(0f, bottomTopY)

            onDrawWithContent {
                drawContent()
                if ((size.width <= 1f) || (size.height <= 1f)) return@onDrawWithContent
                drawRect(brush = topMaskBrush, topLeft = Offset.Zero, size = stripSize, blendMode = BlendMode.DstIn)
                drawRect(brush = bottomMaskBrush, topLeft = bottomTopLeft, size = stripSize, blendMode = BlendMode.DstIn)
            }
        }

@Composable
internal fun AlbumArtImage(
    song: Song,
    verticalFeather: VerticalFeatherSpec?,
    modifier: Modifier = Modifier,
    bucket: ArtResolutionBucket = ArtResolutionBucket.THUMBNAIL,
    shape: Shape = DEFAULT_SONG_ART_SHAPE,
    enableCrossfade: Boolean = true,
    isPriority: Boolean = false,
    holdPreviousWhileLoading: Boolean = false,
) {
    val request = remember(
        song.id,
        song.albumId,
        song.album,
        song.albumArtist,
        song.artist,
        song.contentUri,
        song.albumArtUri,
        song.path,
    ) {
        song.toAlbumArtRequest()
    }
    AlbumArtImage(
        request = request,
        modifier = modifier,
        bucket = bucket,
        shape = shape,
        enableCrossfade = enableCrossfade,
        isPriority = isPriority,
        verticalFeather = verticalFeather,
        holdPreviousWhileLoading = holdPreviousWhileLoading,
    )
}

@Composable
fun AlbumArtImage(
    song: Song,
    modifier: Modifier = Modifier,
    bucket: ArtResolutionBucket = ArtResolutionBucket.THUMBNAIL,
    shape: Shape = DEFAULT_SONG_ART_SHAPE,
    enableCrossfade: Boolean = true,
    isPriority: Boolean = false,
    holdPreviousWhileLoading: Boolean = false,
) {
    val request = remember(
        song.id,
        song.albumId,
        song.album,
        song.albumArtist,
        song.artist,
        song.contentUri,
        song.albumArtUri,
        song.path,
    ) {
        song.toAlbumArtRequest()
    }
    AlbumArtImage(
        request = request,
        modifier = modifier,
        bucket = bucket,
        shape = shape,
        enableCrossfade = enableCrossfade,
        isPriority = isPriority,
        verticalFeather = null,
        holdPreviousWhileLoading = holdPreviousWhileLoading,
    )
}

@Composable
fun AlbumArtImage(
    album: Album,
    modifier: Modifier = Modifier,
    bucket: ArtResolutionBucket = ArtResolutionBucket.THUMBNAIL,
    shape: Shape = DEFAULT_ALBUM_ART_SHAPE,
    enableCrossfade: Boolean = true,
    isPriority: Boolean = false,
) {
    val request = remember(
        album.id,
        album.title,
        album.artist,
        album.albumArtUri,
        album.sampleSongUri,
        album.sampleSongPath,
    ) {
        album.toAlbumArtRequest()
    }
    AlbumArtImage(
        request = request,
        modifier = modifier,
        bucket = bucket,
        shape = shape,
        enableCrossfade = enableCrossfade,
        isPriority = isPriority,
    )
}

@Composable
fun AlbumArtImage(
    request: AlbumArtRequest?,
    modifier: Modifier = Modifier,
    bucket: ArtResolutionBucket = ArtResolutionBucket.THUMBNAIL,
    shape: Shape = DEFAULT_SONG_ART_SHAPE,
    enableCrossfade: Boolean = true,
    isPriority: Boolean = false,
) {
    AlbumArtImage(
        request = request,
        modifier = modifier,
        bucket = bucket,
        shape = shape,
        enableCrossfade = enableCrossfade,
        isPriority = isPriority,
        verticalFeather = null,
    )
}

@Composable
internal fun AlbumArtImage(
    request: AlbumArtRequest?,
    verticalFeather: VerticalFeatherSpec?,
    modifier: Modifier = Modifier,
    bucket: ArtResolutionBucket = ArtResolutionBucket.THUMBNAIL,
    shape: Shape = DEFAULT_SONG_ART_SHAPE,
    enableCrossfade: Boolean = true,
    isPriority: Boolean = false,
    holdPreviousWhileLoading: Boolean = false,
) {
    val lastDisplayedBitmapRef = remember { arrayOfNulls<ImageBitmap>(1) }
    val baseModifier = if (shape == RectangleShape) modifier else modifier.clip(shape)
    Box(modifier = baseModifier) {
        if (request == null) {
            SideEffect { lastDisplayedBitmapRef[0] = null }
            if (verticalFeather != null) {
                Box(modifier = Modifier.fillMaxSize().verticalFeatherOffscreenMask(verticalFeather)) {
                    EmptyCoverFallback()
                }
            } else {
                EmptyCoverFallback()
            }
            return@Box
        }

        val providedManager = LocalAlbumArtManager.current
        val artManager = providedManager ?: run {
            val context = LocalContext.current
            remember(context) { AlbumArtManager.getInstance(context) }
        }
        val cacheVersion = LocalAlbumArtCacheVersion.current?.value
            ?: artManager.cacheVersion.collectAsStateWithLifecycle().value
        val fastScrollingState = LocalFastScrollingState.current
        val motionConfigState = LocalMotionConfig.current

        val syncTargetBitmap = remember(request.albumKey, bucket, cacheVersion) {
            artManager.getCachedImageBitmap(request.albumKey, bucket)
        }

        val syncBackdrop = remember(request.albumKey, bucket, syncTargetBitmap, cacheVersion) {
            if (syncTargetBitmap != null) {
                null
            } else {
                when (bucket) {
                    ArtResolutionBucket.ULTRA_RES -> {
                        artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.HIGH_RES)
                            ?: artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.CARD)
                            ?: artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.THUMBNAIL)
                    }
                    ArtResolutionBucket.HIGH_RES -> {
                        artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.ULTRA_RES)
                            ?: artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.CARD)
                            ?: artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.THUMBNAIL)
                    }
                    ArtResolutionBucket.CARD -> {
                        artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.HIGH_RES)
                            ?: artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.ULTRA_RES)
                            ?: artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.THUMBNAIL)
                    }
                    ArtResolutionBucket.THUMBNAIL -> {
                        artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.CARD)
                            ?: artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.HIGH_RES)
                            ?: artManager.getCachedImageBitmap(request.albumKey, ArtResolutionBucket.ULTRA_RES)
                    }
                }
            }
        }

        if (syncTargetBitmap != null) {
            SideEffect {
                lastDisplayedBitmapRef[0] = if (holdPreviousWhileLoading) syncTargetBitmap else null
            }
            if (verticalFeather != null) {
                FeatheredBitmapImage(
                    bitmap = syncTargetBitmap,
                    spec = verticalFeather,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Image(
                    bitmap = syncTargetBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            return@Box
        }

        val isKnownMissing = remember(request.albumKey, cacheVersion) {
            artManager.isKnownMissing(request.albumKey)
        }

        if (isKnownMissing && (syncBackdrop == null)) {
            SideEffect { lastDisplayedBitmapRef[0] = null }
            if (verticalFeather != null) {
                Box(modifier = Modifier.fillMaxSize().verticalFeatherOffscreenMask(verticalFeather)) {
                    EmptyCoverFallback()
                }
            } else {
                EmptyCoverFallback()
            }
            return@Box
        }

        var loadedState by remember(request.albumKey, bucket, cacheVersion) {
            mutableStateOf<LoadedArtState?>(null)
        }
        var loadResolvedEmpty by remember(request.albumKey, bucket, cacheVersion) {
            mutableStateOf(false)
        }
        val revealAlpha = remember(request.albumKey, bucket, cacheVersion) {
            Animatable(0f)
        }

        val isScreenVisible = com.quandot.musicplayer.core.designsystem.theme.LocalScreenVisible.current
        val needsReload = !isKnownMissing && isScreenVisible
        LaunchedEffect(request.albumKey, bucket, cacheVersion, needsReload) {
            if (!needsReload) return@LaunchedEffect
            val isNowPlayingBucket = (bucket == ArtResolutionBucket.HIGH_RES) || (bucket == ArtResolutionBucket.ULTRA_RES)
            val isPriorityLoad = isPriority || isNowPlayingBucket
            var resolved: ImageBitmap? = null
            var resolvedFastFromCache = false
            if (!isPriorityLoad && fastScrollingState.value) {
                resolved = artManager.loadImageBitmapFromL2Only(request, bucket)
                if (resolved != null) {
                    resolvedFastFromCache = true
                } else {
                    snapshotFlow { fastScrollingState.value }.first { !it }
                }
            }

            if (resolved == null) {
                val loadStartNs = System.nanoTime()
                for (attempt in 0..MAX_TRANSIENT_ART_RETRIES) {
                    resolved = artManager.loadImageBitmap(request, bucket, isPriority = isPriorityLoad)
                    if ((resolved != null) || artManager.isKnownMissing(request.albumKey)) break
                    if (attempt < MAX_TRANSIENT_ART_RETRIES) {
                        delay((TRANSIENT_RETRY_BASE_DELAY_MS * (attempt + 1)).milliseconds)
                    }
                }
                if ((resolved != null) && !isNowPlayingBucket &&
                    ((System.nanoTime() - loadStartNs) <= FAST_CACHE_SNAP_THRESHOLD_NS)
                ) {
                    resolvedFastFromCache = true
                }
            }
            if (resolved != null) {
                val isSameKeySharpnessUpgrade = syncBackdrop != null
                val shouldAnimate = enableCrossfade &&
                    !isSameKeySharpnessUpgrade &&
                    !resolvedFastFromCache &&
                    motionConfigState.value.animationsEnabled &&
                    !fastScrollingState.value
                if (shouldAnimate) {
                    loadedState = LoadedArtState(bitmap = resolved, keepBackdropForFade = true)
                    val duration = if (isNowPlayingBucket) {
                        HIGH_RES_CROSSFADE_MS
                    } else {
                        THUMB_CROSSFADE_MS
                    }
                    revealAlpha.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = duration),
                    )
                    loadedState = LoadedArtState(bitmap = resolved, keepBackdropForFade = false)
                } else {
                    revealAlpha.snapTo(1f)
                    loadedState = LoadedArtState(bitmap = resolved, keepBackdropForFade = false)
                }
            } else {
                loadResolvedEmpty = true
            }
        }

        val currentLoaded = loadedState
        val heldPrevious = lastDisplayedBitmapRef[0]
        val useHeldPrevious = shouldHoldPreviousArtwork(
            holdPreviousWhileLoading = holdPreviousWhileLoading,
            isKnownMissing = isKnownMissing,
            loadResolvedEmpty = loadResolvedEmpty,
            hasSameKeyBackdrop = syncBackdrop != null,
            hasPreviousBitmap = heldPrevious != null,
        )
        val effectiveBackdrop = syncBackdrop ?: if (useHeldPrevious) heldPrevious else null

        SideEffect {
            if (holdPreviousWhileLoading) {
                when {
                    currentLoaded != null -> lastDisplayedBitmapRef[0] = currentLoaded.bitmap
                    syncBackdrop != null -> lastDisplayedBitmapRef[0] = syncBackdrop
                    loadResolvedEmpty -> lastDisplayedBitmapRef[0] = null
                }
            } else {
                lastDisplayedBitmapRef[0] = null
            }
        }

        if (verticalFeather != null) {
            if ((currentLoaded != null) && !currentLoaded.keepBackdropForFade) {
                FeatheredBitmapImage(
                    bitmap = currentLoaded.bitmap,
                    spec = verticalFeather,
                    modifier = Modifier.fillMaxSize(),
                )
                return@Box
            }
            if (currentLoaded != null) {
                CrossfadeFeatheredSlot(
                    fromBitmap = effectiveBackdrop,
                    toBitmap = currentLoaded.bitmap,
                    spec = verticalFeather,
                    progressProvider = { revealAlpha.value },
                    isTransitioning = true,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (effectiveBackdrop != null) {
                FeatheredBitmapImage(
                    bitmap = effectiveBackdrop,
                    spec = verticalFeather,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize().verticalFeatherOffscreenMask(verticalFeather)) {
                    EmptyCoverFallback()
                }
            }
            return@Box
        }

        val renderContent: @Composable () -> Unit = {
            if ((currentLoaded == null) || currentLoaded.keepBackdropForFade) {
                val backdropModifier = if (currentLoaded != null) {
                    Modifier
                        .fillMaxSize()
                        .drawWithContent {
                            if (revealAlpha.value < 1f) drawContent()
                        }
                } else {
                    Modifier.fillMaxSize()
                }
                Box(modifier = backdropModifier) {
                    if (effectiveBackdrop != null) {
                        Image(
                            bitmap = effectiveBackdrop,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = (1f - revealAlpha.value).coerceIn(0f, 1f)
                                },
                        ) {
                            EmptyCoverFallback()
                        }
                    }
                }
            }

            currentLoaded?.let { (bitmap) ->
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            alpha = revealAlpha.value
                        },
                )
            }
        }
        renderContent()
    }
}

/**
 * Circular vector artist avatar backed by `ic_artist`.
 */
@Composable
fun ArtistAvatarImage(
    modifier: Modifier = Modifier,
) {
    ThemedArtworkIcon(
        iconRes = themedDrawableRes(
            R.drawable.ic_artist,
            R.drawable.ic_artist_light,
            R.drawable.ic_artist_mono,
        ),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(CircleShape),
    )
}

// ═══ Sub-components ═══
@Composable
internal fun EmptyCoverFallback() {
    val colorTheme = LocalAppColorTheme.current
    val resId = resolveEmptyCoverDrawableRes(colorTheme)
    val isMonet = colorTheme == AppColorTheme.MONET
    val colorScheme = MaterialTheme.colorScheme
    val bgArgb = if (isMonet) colorScheme.primaryContainer.toArgb() else 0
    val fgArgb = if (isMonet) colorScheme.onPrimaryContainer.toArgb() else 0
    val syncCached = EmptyCoverRasterCache.get(resId, bgArgb, fgArgb)
    if (syncCached != null) {
        Image(
            bitmap = syncCached,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        return
    }

    val context = LocalContext.current
    val bitmapState = produceState<ImageBitmap?>(initialValue = null, key1 = resId, key2 = bgArgb, key3 = fgArgb) {
        value = EmptyCoverRasterCache.getOrBake(context, resId, bgArgb = bgArgb, fgArgb = fgArgb)
    }
    val bakedBitmap = bitmapState.value
    if (bakedBitmap != null) {
        Image(
            bitmap = bakedBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        val placeholderColor = resolveEmptyCoverPlaceholderColor(colorTheme, colorScheme.primaryContainer)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind { drawRect(color = placeholderColor) },
        )
    }
}
