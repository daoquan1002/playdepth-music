/**
 * AlbumArtImage — Lifecycle-aware Compose artwork renderer backed by [AlbumArtManager].
 *
 * @remarks
 * Resolves L1 RAM hits synchronously inside `remember` for 0 ms Frame 0 display. For `HIGH_RES`
 * (Now Playing), immediately renders any L1-cached `THUMBNAIL` as a zero-flash backdrop and
 * crossfades via GPU `graphicsLayer { alpha }` once `HIGH_RES` finishes decoding on `Dispatchers.IO`.
 * During high-velocity list/grid flings ([LocalFastScrollingState]), non-cached loads pause until
 * scroll velocity settles and crossfade is disabled; items leaving the viewport cancel their
 * `LaunchedEffect` immediately, propagating cancellation down to [AlbumArtManager]'s single-flight
 * decode jobs and `CancellationSignal`.
 *
 * @see AlbumArtManager
 * @see ArtResolutionBucket
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.AlbumArtRequest
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.designsystem.theme.LocalIsDarkTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalMotionConfig
import com.quandot.musicplayer.core.designsystem.theme.themedDrawableRes

// ═══ Constants ═══
private const val HIGH_RES_CROSSFADE_MS = 180
private const val THUMB_CROSSFADE_MS = 120
private const val MAX_TRANSIENT_ART_RETRIES = 2
private const val TRANSIENT_RETRY_BASE_DELAY_MS = 450L
internal const val EMPTY_COVER_RASTER_SIZE_PX = 512
private val EMPTY_COVER_DARK_BG_COLOR = Color(0xFF151821)
private val EMPTY_COVER_LIGHT_BG_COLOR = Color(0xFFDCE4F2)
private val DEFAULT_SONG_ART_SHAPE = RoundedCornerShape(8.dp)
private val DEFAULT_ALBUM_ART_SHAPE = RoundedCornerShape(12.dp)

// ═══ Empty Cover Raster Cache ═══

/**
 * Shared RAM cache holding pre-baked 512x512 `ARGB_8888` bitmaps for `ic_cover_empty` and
 * `ic_cover_empty_light` so fallback rendering avoids both color banding on subtle gradients
 * and main-thread VectorDrawable software rasterization.
 */
internal object EmptyCoverRasterCache {
    private val cache = ConcurrentHashMap<Int, ImageBitmap>(2)
    private val locks = ConcurrentHashMap<Int, Any>(2)
    private val prewarmScope = CoroutineScope(SupervisorJob() + AppDispatchers.backgroundWorker)

    fun get(@DrawableRes resId: Int): ImageBitmap? = cache[resId]

    fun clearCache() {
        cache.clear()
    }

    suspend fun getOrBake(
        context: Context,
        @DrawableRes resId: Int,
        sizePx: Int = EMPTY_COVER_RASTER_SIZE_PX,
    ): ImageBitmap? {
        cache[resId]?.let { return it }
        val appContext = context.applicationContext
        return withContext(AppDispatchers.backgroundWorker) {
            bakeIfAbsent(appContext, resId, sizePx)
        }
    }

    fun prewarmBackground(context: Context) {
        if (cache.containsKey(R.drawable.ic_cover_empty) &&
            cache.containsKey(R.drawable.ic_cover_empty_light)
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
            bakeIfAbsent(appContext, R.drawable.ic_cover_empty, EMPTY_COVER_RASTER_SIZE_PX)
            bakeIfAbsent(appContext, R.drawable.ic_cover_empty_light, EMPTY_COVER_RASTER_SIZE_PX)
        }
    }

    private fun bakeIfAbsent(
        appContext: Context,
        @DrawableRes resId: Int,
        sizePx: Int,
    ): ImageBitmap? {
        cache[resId]?.let { return it }
        val lock = locks.computeIfAbsent(resId) { Any() }
        return synchronized(lock) {
            cache[resId]?.let { return@synchronized it }
            runCatching {
                val safeSize = sizePx.coerceAtLeast(1)
                val drawable = ContextCompat.getDrawable(appContext, resId)?.mutate()
                    ?: return@runCatching null
                val bitmap = createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, safeSize, safeSize)
                drawable.draw(canvas)
                bitmap.asImageBitmap().also { baked ->
                    cache[resId] = baked
                }
            }.getOrNull()
        }
    }
}

internal fun resolveEmptyCoverDrawableRes(isDarkTheme: Boolean): Int =
    if (isDarkTheme) R.drawable.ic_cover_empty else R.drawable.ic_cover_empty_light

internal fun resolveEmptyCoverPlaceholderColor(isDarkTheme: Boolean): Color =
    if (isDarkTheme) EMPTY_COVER_DARK_BG_COLOR else EMPTY_COVER_LIGHT_BG_COLOR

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

@Suppress("UNUSED_PARAMETER")
@Composable
fun AlbumArtImage(
    song: Song,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Default.MusicNote,
    bucket: ArtResolutionBucket = ArtResolutionBucket.THUMBNAIL,
    shape: Shape = DEFAULT_SONG_ART_SHAPE,
    enableCrossfade: Boolean = true,
    isPriority: Boolean = false,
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
    )
}

@Suppress("UNUSED_PARAMETER")
@Composable
fun AlbumArtImage(
    album: Album,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Default.Album,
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
    Box(modifier = if (shape == RectangleShape) modifier else modifier.clip(shape)) {
        if (request == null) {
            EmptyCoverFallback()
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

        // 1. Frame 0 synchronous L1 RAM lookup (0 ms, zero flicker even during fast fling)
        val syncTargetBitmap = remember(request.albumKey, bucket, cacheVersion) {
            artManager.getCachedImageBitmap(request.albumKey, bucket)
        }

        // 2. Progressive 0 ms L1 backdrop: ULTRA_RES -> HIGH_RES -> CARD -> THUMBNAIL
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
            Image(
                bitmap = syncTargetBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            return@Box
        }

        val isKnownMissing = remember(request.albumKey, cacheVersion) {
            artManager.isKnownMissing(request.albumKey)
        }

        if (isKnownMissing && (syncBackdrop == null)) {
            EmptyCoverFallback()
            return@Box
        }

        var loadedState by remember(request.albumKey, bucket, cacheVersion) {
            mutableStateOf<LoadedArtState?>(null)
        }
        val revealAlpha = remember(request.albumKey, bucket, cacheVersion) {
            Animatable(0f)
        }

        // Lifecycle-bound coroutine: leaving viewport cancels LaunchedEffect and in-flight I/O immediately
        LaunchedEffect(request.albumKey, bucket, cacheVersion) {
            // During fast fling on list/grid thumbnails & cards, wait for velocity to settle before touching disk
            val isNowPlayingBucket = (bucket == ArtResolutionBucket.HIGH_RES) || (bucket == ArtResolutionBucket.ULTRA_RES)
            val isPriorityLoad = isPriority || isNowPlayingBucket
            if (!isPriorityLoad && fastScrollingState.value) {
                snapshotFlow { fastScrollingState.value }.first { !it }
            }

            var resolved: ImageBitmap? = null
            for (attempt in 0..MAX_TRANSIENT_ART_RETRIES) {
                resolved = artManager.loadImageBitmap(request, bucket, isPriority = isPriorityLoad)
                if ((resolved != null) || artManager.isKnownMissing(request.albumKey)) break
                if (attempt < MAX_TRANSIENT_ART_RETRIES) {
                    delay((TRANSIENT_RETRY_BASE_DELAY_MS * (attempt + 1)).milliseconds)
                }
            }
            if (resolved != null) {
                val shouldAnimate = enableCrossfade &&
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
                } else {
                    // Snap alpha before publishing state so non-animated loads trigger 1 recomposition total
                    revealAlpha.snapTo(1f)
                    loadedState = LoadedArtState(bitmap = resolved, keepBackdropForFade = false)
                }
            }
        }

        val currentLoaded = loadedState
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
                if (syncBackdrop != null) {
                    Image(
                        bitmap = syncBackdrop,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    EmptyCoverFallback()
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
}

/**
 * Circular vector artist avatar backed by `ic_artist`.
 */
@Composable
fun ArtistAvatarImage(
    modifier: Modifier = Modifier,
) {
    Image(
        painter = painterResource(themedDrawableRes(R.drawable.ic_artist, R.drawable.ic_artist_light)),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(CircleShape),
    )
}

// ═══ Sub-components ═══
@Composable
private fun EmptyCoverFallback() {
    val isDark = LocalIsDarkTheme.current
    val resId = resolveEmptyCoverDrawableRes(isDark)
    val syncCached = EmptyCoverRasterCache.get(resId)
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
    val bitmapState = produceState<ImageBitmap?>(initialValue = null, key1 = resId) {
        value = EmptyCoverRasterCache.getOrBake(context, resId)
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
        val placeholderColor = resolveEmptyCoverPlaceholderColor(isDark)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind { drawRect(color = placeholderColor) },
        )
    }
}
