/** PlaybackNotificationManager — Media3 notification provider, crisp ARGB_8888 BitmapLoader, and buffering coalescer. */
@file:androidx.annotation.OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import android.app.ActivityManager
import android.app.Notification
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.provider.MediaStore
import android.util.LruCache
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.AlbumArtRequest
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.computeAlbumArtKey
import com.quandot.musicplayer.core.artwork.computeTrackArtKey
import com.quandot.musicplayer.core.artwork.isStandaloneTrackAlbum
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.common.LocaleUtils
import com.quandot.musicplayer.core.database.scanner.SYNTHETIC_ANY_ID_MASK

import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.resolveDynamicColorSchemes

// ═══ Constants ═══
internal const val NOTIFICATION_ARTWORK_SIZE_PX = 768
internal const val NOTIFICATION_ARTWORK_LOW_RAM_SIZE_PX = 512
internal const val NOTIFICATION_BITMAP_CACHE_MAX_ENTRIES = 2
private const val ALBUM_ART_BASE_URI = "content://media/external/audio/albumart"
private const val BUFFERING_NOTIFICATION_COALESCE_MS = 150L

internal fun resolveNotificationArtworkSizePx(isLowRamDevice: Boolean): Int =
    if (isLowRamDevice) NOTIFICATION_ARTWORK_LOW_RAM_SIZE_PX else NOTIFICATION_ARTWORK_SIZE_PX

// ═══ Pure Buffering Coalescer Logic ═══
internal enum class BufferingNotificationAction {
    DISPATCH_NOW,
    DEFER_BUFFERING,
}

internal fun resolveBufferingNotificationAction(
    isServiceForeground: Boolean,
    hasLastNotification: Boolean,
    startInForegroundRequired: Boolean,
    playWhenReady: Boolean,
    playbackState: Int,
    currentMediaId: String?,
    bufferingTimeoutElapsed: Boolean,
): BufferingNotificationAction {
    if (!isServiceForeground || !hasLastNotification || !startInForegroundRequired || !playWhenReady) {
        return BufferingNotificationAction.DISPATCH_NOW
    }
    if ((playbackState != Player.STATE_BUFFERING) || bufferingTimeoutElapsed || (currentMediaId == null)) {
        return BufferingNotificationAction.DISPATCH_NOW
    }
    return BufferingNotificationAction.DEFER_BUFFERING
}

// ═══ Notification & Artwork Manager ═══
internal class PlaybackNotificationManager(
    private val context: Context,
    private val serviceScope: CoroutineScope,
    private val mainHandler: Handler,
    private val playbackDispatcher: CoroutineDispatcher,
    private val getPlayer: () -> ExoPlayer?,
    private val getPlayerSnapshot: () -> PlaybackServicePlayerSnapshot,
    private val getSession: () -> MediaSession?,
    private val triggerNotificationUpdate: () -> Unit,
    private val isServiceDestroyed: () -> Boolean,
) {
    private val bitmapCache = LruCache<String, Bitmap>(NOTIFICATION_BITMAP_CACHE_MAX_ENTRIES)
    private val inFlightArt = ConcurrentHashMap<String, ListenableFuture<Bitmap>>(4)
    private val artVersionLock = Any()
    private val emptyCoverLock = Any()
    private val targetArtworkSizePx: Int = resolveNotificationArtworkSizePx(
        isLowRamDevice = (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true,
    )

    @Volatile
    private var observedArtCacheVersion = -1L

    @Volatile
    private var cachedEmptyCoverTheme: AppColorTheme? = null

    @Volatile
    private var cachedEmptyCoverBgArgb: Int = 0

    @Volatile
    private var cachedEmptyCoverFgArgb: Int = 0

    @Volatile
    private var cachedEmptyCoverBitmap: Bitmap? = null

    private var artPrefetchJob: Job? = null
    private var pendingBufferingRunnable: Runnable? = null
    private var pendingBufferingMediaId: String? = null
    private var bufferingFallbackAllowedOnce = false

    @Volatile
    var lastNotification: MediaNotification? = null
        private set

    @Volatile
    var isForeground: Boolean = false

    // ═══ Media3 Notification Provider & BitmapLoader ═══
    fun createNotificationProvider(): MediaNotification.Provider {
        PlaybackNotificationChannelSync.sync(context, forceChannelLookup = true)
        val localizedContext = LocaleUtils.getLocalizedContext(context)
        val baseProvider = DefaultMediaNotificationProvider.Builder(localizedContext)
            .setChannelId(PLAYBACK_NOTIFICATION_CHANNEL_ID)
            .setChannelName(R.string.notification_channel_now_playing)
            .build()
            .apply { setSmallIcon(R.drawable.ic_notification) }
        return ChronometerFreeMediaNotificationProvider(
            context = localizedContext,
            delegate = baseProvider,
            onNotificationPrepared = { prepared -> lastNotification = prepared },
        )
    }

    fun createBitmapLoader(): BitmapLoader = object : BitmapLoader {
        override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = loadNotificationBitmap(
            ArtDescriptor(
                cacheKey = "bytes:${data.size}:${data.contentHashCode()}",
                artRequest = null,
                fallbackArtworkData = data,
            ),
        )

        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            val cleanUri = stripQuery(uri)
            val isSongUri = cleanUri.toString().contains("/audio/media/") ||
                (cleanUri.scheme == ContentResolver.SCHEME_FILE)
            val albumArtUri = cleanUri.takeIf { it.toString().contains("albumart") }
            val parsedId = runCatching { ContentUris.parseId(cleanUri) }.getOrDefault(0L)
            val albumId = if (albumArtUri != null) parsedId else 0L
            val key = computeAlbumArtKey(albumId, null, null, cleanUri.toString())
            val req = AlbumArtRequest(
                albumKey = key,
                albumId = albumId,
                songContentUri = if (isSongUri) cleanUri else null,
                albumArtUri = albumArtUri,
                songPath = if (cleanUri.scheme == ContentResolver.SCHEME_FILE) cleanUri.path else null,
            )
            return loadNotificationBitmap(ArtDescriptor(cacheKey = "uri:$key", artRequest = req))
        }

        override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap> =
            loadNotificationBitmap(buildArtDescriptor(enrichMetadataWithCurrentItem(metadata)))
    }

    // ═══ Buffering Notification Coalescing ═══
    fun shouldDispatchNotificationNow(startInForegroundRequired: Boolean): Boolean {
        if (isServiceDestroyed()) return false
        val snap = getPlayerSnapshot()
        val curMediaId = snap.mediaId
        val decision = resolveBufferingNotificationAction(
            isServiceForeground = isForeground,
            hasLastNotification = lastNotification != null,
            startInForegroundRequired = startInForegroundRequired,
            playWhenReady = snap.playWhenReady,
            playbackState = snap.playbackState,
            currentMediaId = curMediaId,
            bufferingTimeoutElapsed = bufferingFallbackAllowedOnce,
        )
        bufferingFallbackAllowedOnce = false
        if (decision == BufferingNotificationAction.DEFER_BUFFERING) {
            if ((pendingBufferingMediaId != curMediaId) || (pendingBufferingRunnable == null)) {
                cancelPendingBufferingNotification()
                pendingBufferingMediaId = curMediaId
                val fallback = Runnable {
                    pendingBufferingRunnable = null
                    pendingBufferingMediaId = null
                    val liveSnap = getPlayerSnapshot()
                    if (!isServiceDestroyed() &&
                        isForeground &&
                        (getSession() != null) &&
                        liveSnap.playWhenReady &&
                        (liveSnap.playbackState == Player.STATE_BUFFERING) &&
                        (liveSnap.mediaId == curMediaId)
                    ) {
                        bufferingFallbackAllowedOnce = true
                        runCatching { triggerNotificationUpdate() }
                    }
                }
                pendingBufferingRunnable = fallback
                mainHandler.postDelayed(fallback, BUFFERING_NOTIFICATION_COALESCE_MS)
            }
            return false
        }
        cancelPendingBufferingNotification()
        return true
    }

    fun cancelPendingBufferingNotification() {
        pendingBufferingRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingBufferingRunnable = null
        pendingBufferingMediaId = null
    }

    fun clearNotificationState() {
        cancelPendingBufferingNotification()
        lastNotification = null
        isForeground = false
    }

    // ═══ Artwork Prefetch, Theme Refresh & Memory Trim ═══
    fun preloadNextTrackArtwork(delayMs: Long = 0L) {
        artPrefetchJob?.cancel()
        artPrefetchJob = serviceScope.launch(playbackDispatcher) {
            if (delayMs > 0L) {
                delay(delayMs.milliseconds)
                ensureActive()
            }
            val p = getPlayer() ?: return@launch
            val nextIdx = p.nextMediaItemIndex
            if ((nextIdx == C.INDEX_UNSET) || (nextIdx !in 0 until p.mediaItemCount)) return@launch
            val metadata = p.getMediaItemAt(nextIdx).mediaMetadata
            withContext(AppDispatchers.backgroundWorker) {
                val artManager = AlbumArtManager.getInstance(context.applicationContext)
                syncArtCacheVersionIfNeeded(artManager)
                val desc = buildArtDescriptor(metadata)
                if (bitmapCache[desc.cacheKey]?.takeIf { !it.isRecycled } != null) return@withContext
                if (inFlightArt.containsKey(desc.cacheKey)) return@withContext
                val req = desc.artRequest
                if ((req != null) && artManager.isKnownMissing(req.albumKey) && (desc.fallbackArtworkData == null)) {
                    return@withContext
                }
                val bmp = runCatching { resolveBitmapOnIo(desc, artManager) }.getOrNull()
                if ((bmp != null) && !bmp.isRecycled) {
                    bitmapCache.put(desc.cacheKey, bmp)
                }
            }
        }
    }

    fun refreshEmptyCoverIfColorThemeChanged(overrideTheme: AppColorTheme? = null) {
        val colorTheme = overrideTheme ?: activeColorTheme()
        val (bgArgb, fgArgb) = resolveMonetEmptyCoverColors(colorTheme)
        if ((cachedEmptyCoverTheme == colorTheme) &&
            (cachedEmptyCoverBgArgb == bgArgb) &&
            (cachedEmptyCoverFgArgb == fgArgb)
        ) {
            return
        }
        synchronized(emptyCoverLock) {
            cachedEmptyCoverTheme = colorTheme
            cachedEmptyCoverBgArgb = bgArgb
            cachedEmptyCoverFgArgb = fgArgb
            cachedEmptyCoverBitmap = null
        }
        val livePlayer = getPlayer() ?: return
        if (isServiceDestroyed() || (getSession() == null) || (livePlayer.currentMediaItem == null)) return
        val desc = buildArtDescriptor(livePlayer.mediaMetadata)
        val hasRealArt = bitmapCache[desc.cacheKey]?.takeIf { !it.isRecycled } != null
        if (!hasRealArt) {
            runCatching { triggerNotificationUpdate() }
        }
    }

    suspend fun loadBitmapForSongBlocking(mediaItem: MediaItem): Bitmap? {
        val artManager = AlbumArtManager.getInstance(context.applicationContext)
        syncArtCacheVersionIfNeeded(artManager)
        val desc = buildArtDescriptor(mediaItem.mediaMetadata)
        return bitmapCache[desc.cacheKey]?.takeIf { !it.isRecycled }
            ?: resolveBitmapOnIo(desc, artManager)
            ?: getOrCreateEmptyCoverBitmap()
    }

    fun onTrimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            bitmapCache.evictAll()
            synchronized(emptyCoverLock) { cachedEmptyCoverBitmap = null }
        }
    }

    fun release() {
        cancelPendingBufferingNotification()
        bufferingFallbackAllowedOnce = false
        artPrefetchJob?.cancel()
        artPrefetchJob = null
        inFlightArt.clear()
        bitmapCache.evictAll()
        synchronized(emptyCoverLock) {
            cachedEmptyCoverBitmap = null
            cachedEmptyCoverTheme = null
        }
        lastNotification = null
        isForeground = false
    }

    fun stripQuery(uri: Uri): Uri =
        if (!uri.query.isNullOrEmpty()) uri.buildUpon().clearQuery().build() else uri

    // ═══ Private Artwork Helpers ═══
    private data class ArtDescriptor(
        val cacheKey: String,
        val artRequest: AlbumArtRequest?,
        val fallbackArtworkData: ByteArray? = null,
    )

    private fun enrichMetadataWithCurrentItem(metadata: MediaMetadata): MediaMetadata {
        if ((metadata.extras != null) && (metadata.artworkUri != null)) return metadata
        val itemMeta = getPlayerSnapshot().mediaMetadata ?: return metadata
        val sameTrack = (metadata.title == null) || (itemMeta.title == null) || (metadata.title == itemMeta.title)
        if (!sameTrack) return metadata
        return metadata.buildUpon().apply {
            if ((metadata.extras == null) && (itemMeta.extras != null)) setExtras(itemMeta.extras)
            if ((metadata.artworkUri == null) && (itemMeta.artworkUri != null)) setArtworkUri(itemMeta.artworkUri)
            if (metadata.albumTitle.isNullOrEmpty() && !itemMeta.albumTitle.isNullOrEmpty()) setAlbumTitle(itemMeta.albumTitle)
            if (metadata.artist.isNullOrEmpty() && !itemMeta.artist.isNullOrEmpty()) setArtist(itemMeta.artist)
        }.build()
    }

    private fun buildArtDescriptor(metadata: MediaMetadata): ArtDescriptor {
        val extras = metadata.extras
        val songId = extras?.getLong(EXTRA_SONG_ID, 0L) ?: 0L
        val albumId = extras?.getLong(EXTRA_ALBUM_ID, 0L) ?: 0L
        val albumName = metadata.albumTitle?.toString().orEmpty()
        val albumArtist = extras?.getString(EXTRA_ALBUM_ARTIST)?.takeIf { it.isNotBlank() }
            ?: metadata.artist?.toString().orEmpty()
        val songPath = extras?.getString(EXTRA_SONG_PATH)?.takeIf { it.isNotBlank() }
        val cleanUri = metadata.artworkUri?.let(::stripQuery)
        val fallbackData = metadata.artworkData?.takeIf { it.isNotEmpty() }

        if ((cleanUri == null) && (songId == 0L) && (albumId <= 0L) && songPath.isNullOrBlank()) {
            return if (fallbackData != null) {
                ArtDescriptor("bytes:${fallbackData.size}:${fallbackData.contentHashCode()}", null, fallbackData)
            } else {
                ArtDescriptor("empty_cover", null)
            }
        }

        val uriStr = cleanUri?.toString().orEmpty()
        val isAlbumArtUri = uriStr.contains("albumart")
        val isSongMediaUri = (cleanUri != null) &&
            (uriStr.contains("/audio/media/") || (cleanUri.scheme == ContentResolver.SCHEME_FILE))
        val resolvedPath = songPath ?: if (cleanUri?.scheme == ContentResolver.SCHEME_FILE) cleanUri.path else null
        val isValidSongId = (songId > 0L) && ((songId and SYNTHETIC_ANY_ID_MASK) == 0L)
        val resolvedSongUri = when {
            isSongMediaUri -> cleanUri
            isValidSongId -> ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, songId)
            (cleanUri != null) && !isAlbumArtUri -> cleanUri
            else -> null
        }
        val effectiveSongId = when {
            songId != 0L -> songId
            (cleanUri != null) && uriStr.contains("/audio/media/") -> runCatching { ContentUris.parseId(cleanUri) }.getOrDefault(0L)
            else -> 0L
        }
        val isolated = isStandaloneTrackAlbum(albumName, resolvedPath) &&
            ((effectiveSongId != 0L) || !resolvedPath.isNullOrBlank() || (resolvedSongUri != null))

        val request = if (isolated) {
            val trackKey = computeTrackArtKey(effectiveSongId, resolvedPath, resolvedSongUri?.toString() ?: uriStr.takeIf { it.isNotEmpty() })
            AlbumArtRequest(
                albumKey = trackKey,
                albumId = 0L,
                albumName = albumName,
                albumArtist = albumArtist,
                songContentUri = resolvedSongUri,
                albumArtUri = null,
                songPath = resolvedPath,
                isTrackIsolated = true,
            )
        } else {
            val effectiveAlbumId = when {
                albumId > 0L -> albumId
                (cleanUri != null) && isAlbumArtUri -> runCatching { ContentUris.parseId(cleanUri) }.getOrDefault(0L)
                else -> 0L
            }
            val validAlbumId = (effectiveAlbumId > 0L) && ((effectiveAlbumId and SYNTHETIC_ANY_ID_MASK) == 0L)
            val resolvedAlbumArtUri = when {
                isAlbumArtUri -> cleanUri
                validAlbumId -> ContentUris.withAppendedId(ALBUM_ART_BASE_URI.toUri(), effectiveAlbumId)
                else -> null
            }
            val albumKey = computeAlbumArtKey(
                albumId = effectiveAlbumId,
                albumName = albumName,
                albumArtist = albumArtist,
                fallbackUriOrPath = resolvedPath ?: resolvedSongUri?.toString() ?: uriStr.takeIf { it.isNotEmpty() },
            )
            AlbumArtRequest(
                albumKey = albumKey,
                albumId = effectiveAlbumId,
                albumName = albumName,
                albumArtist = albumArtist,
                songContentUri = resolvedSongUri,
                albumArtUri = resolvedAlbumArtUri,
                songPath = resolvedPath,
                isTrackIsolated = false,
            )
        }
        return ArtDescriptor("art:${request.albumKey}", request, fallbackData)
    }

    private fun loadNotificationBitmap(desc: ArtDescriptor): ListenableFuture<Bitmap> {
        val artManager = AlbumArtManager.getInstance(context.applicationContext)
        syncArtCacheVersionIfNeeded(artManager)
        bitmapCache[desc.cacheKey]?.takeIf { !it.isRecycled }?.let { return Futures.immediateFuture(it) }

        val request = desc.artRequest
        if (request == null) {
            return if (desc.fallbackArtworkData == null) {
                loadEmptyCoverFuture()
            } else {
                loadNotificationBitmapAsync(desc, artManager)
            }
        }

        val syncArt = resolveHighResL1Bitmap(artManager, request.albumKey)
        if ((syncArt != null) && !syncArt.isRecycled) {
            if (!syncArt.isMutable &&
                (syncArt.config == Bitmap.Config.ARGB_8888) &&
                (max(syncArt.width, syncArt.height) <= targetArtworkSizePx)
            ) {
                bitmapCache.put(desc.cacheKey, syncArt)
                return Futures.immediateFuture(syncArt)
            }
            return prepareNotificationBitmapAsync(desc.cacheKey, syncArt)
        }
        if (artManager.isKnownMissing(request.albumKey) && (desc.fallbackArtworkData == null)) {
            return loadEmptyCoverFuture()
        }
        return loadNotificationBitmapAsync(desc, artManager)
    }

    private fun loadEmptyCoverFuture(): ListenableFuture<Bitmap> {
        val theme = activeColorTheme()
        synchronized(emptyCoverLock) {
            if (cachedEmptyCoverTheme == theme) {
                cachedEmptyCoverBitmap?.takeIf { !it.isRecycled }?.let { return Futures.immediateFuture(it) }
            }
        }
        val future = SettableFuture.create<Bitmap>()
        if (isServiceDestroyed() || !serviceScope.isActive) {
            future.cancel(false)
            return future
        }
        val job = serviceScope.launch(AppDispatchers.backgroundWorker) {
            try {
                future.set(getOrCreateEmptyCoverBitmap(theme))
            } catch (ce: CancellationException) {
                future.cancel(false)
                throw ce
            } catch (t: Throwable) {
                future.setException(t)
            }
        }
        job.invokeOnCompletion { cause -> if ((cause != null) && !future.isDone) future.cancel(false) }
        return future
    }

    private fun prepareNotificationBitmapAsync(cacheKey: String, source: Bitmap): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        if (isServiceDestroyed() || !serviceScope.isActive) {
            future.cancel(false)
            return future
        }
        val job = serviceScope.launch(AppDispatchers.backgroundWorker) {
            try {
                val ready = toNotificationBitmap(source)
                bitmapCache.put(cacheKey, ready)
                future.set(ready)
            } catch (ce: CancellationException) {
                future.cancel(false)
                throw ce
            } catch (ignored: Exception) {
                future.set(getOrCreateEmptyCoverBitmap())
            }
        }
        job.invokeOnCompletion { cause -> if ((cause != null) && !future.isDone) future.cancel(false) }
        return future
    }

    private fun loadNotificationBitmapAsync(desc: ArtDescriptor, artManager: AlbumArtManager): ListenableFuture<Bitmap> {
        inFlightArt[desc.cacheKey]?.takeIf { !it.isCancelled }?.let { return it }
        val future = SettableFuture.create<Bitmap>()
        if (isServiceDestroyed() || !serviceScope.isActive) {
            future.cancel(false)
            return future
        }
        val prev = inFlightArt.putIfAbsent(desc.cacheKey, future)
        if ((prev != null) && !prev.isCancelled) return prev
        if (prev != null) inFlightArt[desc.cacheKey] = future
        val job = serviceScope.launch(AppDispatchers.backgroundWorker) {
            try {
                val resolved = resolveBitmapOnIo(desc, artManager)
                if ((resolved != null) && !resolved.isRecycled) {
                    bitmapCache.put(desc.cacheKey, resolved)
                    future.set(resolved)
                } else {
                    future.set(getOrCreateEmptyCoverBitmap())
                }
            } catch (ce: CancellationException) {
                future.cancel(false)
                throw ce
            } catch (ignored: Exception) {
                future.set(getOrCreateEmptyCoverBitmap())
            } finally {
                inFlightArt.remove(desc.cacheKey, future)
            }
        }
        job.invokeOnCompletion { cause ->
            inFlightArt.remove(desc.cacheKey, future)
            if ((cause != null) && !future.isDone) future.cancel(false)
        }
        return future
    }

    private fun resolveHighResL1Bitmap(artManager: AlbumArtManager, albumKey: String): Bitmap? {
        val hiRes = artManager.getFromL1(albumKey, ArtResolutionBucket.ULTRA_RES)?.bitmap?.takeIf { !it.isRecycled }
            ?: artManager.getFromL1(albumKey, ArtResolutionBucket.HIGH_RES)?.bitmap?.takeIf { !it.isRecycled }
        if (hiRes != null) return hiRes
        if (targetArtworkSizePx <= ArtResolutionBucket.CARD.maxSizePx) {
            return artManager.getFromL1(albumKey, ArtResolutionBucket.CARD)?.bitmap?.takeIf { !it.isRecycled }
        }
        return null
    }

    private suspend fun resolveBitmapOnIo(desc: ArtDescriptor, artManager: AlbumArtManager): Bitmap? {
        val targetBucket = if (targetArtworkSizePx <= ArtResolutionBucket.CARD.maxSizePx) {
            ArtResolutionBucket.CARD
        } else {
            ArtResolutionBucket.ULTRA_RES
        }
        val fromManager = desc.artRequest?.let { req ->
            resolveHighResL1Bitmap(artManager, req.albumKey)
                ?: try {
                    artManager.loadBitmap(req, targetBucket, isPriority = true)?.takeIf { !it.isRecycled }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ignored: Throwable) {
                    null
                }
                ?: artManager.getFromL1(req.albumKey, ArtResolutionBucket.CARD)?.bitmap?.takeIf { !it.isRecycled }
                ?: artManager.getFromL1(req.albumKey, ArtResolutionBucket.THUMBNAIL)?.bitmap?.takeIf { !it.isRecycled }
        }
        val raw = fromManager ?: desc.fallbackArtworkData?.let(::decodeByteArrayDownsampled)
        return raw?.takeIf { !it.isRecycled }?.let(::toNotificationBitmap)
    }

    private fun toNotificationBitmap(source: Bitmap): Bitmap {
        val maxDim = max(source.width, source.height)
        val sw = if (source.config == Bitmap.Config.HARDWARE) {
            runCatching { source.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: source
        } else {
            source
        }
        val targetW: Int
        val targetH: Int
        if (maxDim > targetArtworkSizePx) {
            val ratio = targetArtworkSizePx.toFloat() / maxDim.toFloat()
            targetW = (sw.width * ratio).roundToInt().coerceAtLeast(1)
            targetH = (sw.height * ratio).roundToInt().coerceAtLeast(1)
        } else {
            if (!sw.isMutable && (sw.config == Bitmap.Config.ARGB_8888)) return sw
            targetW = sw.width.coerceAtLeast(1)
            targetH = sw.height.coerceAtLeast(1)
        }
        return runCatching {
            val dst = createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(dst)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(sw, null, Rect(0, 0, targetW, targetH), paint)
            if ((sw !== source) && !sw.isRecycled) sw.recycle()
            toImmutableSharedBitmap(dst)
        }.getOrDefault(sw)
    }

    private fun toImmutableSharedBitmap(mutableBitmap: Bitmap): Bitmap {
        if (!mutableBitmap.isMutable) return mutableBitmap
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val shared = runCatching { mutableBitmap.asShared() }.getOrNull()
            if (shared != null) {
                if ((shared !== mutableBitmap) && !mutableBitmap.isRecycled) mutableBitmap.recycle()
                return shared
            }
        }
        val immutable = runCatching { mutableBitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        if (immutable != null) {
            if (!mutableBitmap.isRecycled) mutableBitmap.recycle()
            return immutable
        }
        return mutableBitmap
    }

    private fun decodeByteArrayDownsampled(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if ((bounds.outWidth <= 0) || (bounds.outHeight <= 0)) return null
            var sampleSize = 1
            while (((bounds.outHeight / 2) / sampleSize >= targetArtworkSizePx) &&
                ((bounds.outWidth / 2) / sampleSize >= targetArtworkSizePx)
            ) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize.coerceAtLeast(1)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }.getOrNull()
    }

    private fun syncArtCacheVersionIfNeeded(artManager: AlbumArtManager) {
        val current = artManager.cacheVersion.value
        if (observedArtCacheVersion == current) return
        synchronized(artVersionLock) {
            if (observedArtCacheVersion != current) {
                observedArtCacheVersion = current
                bitmapCache.evictAll()
                inFlightArt.clear()
            }
        }
    }

    private fun activeColorTheme(): AppColorTheme {
        val stored = context.getSharedPreferences(PS_PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PS_PREF_APP_COLOR_THEME, null)
        return AppColorTheme.fromPrefValue(stored)
    }

    private fun resolveMonetEmptyCoverColors(theme: AppColorTheme): Pair<Int, Int> {
        if (theme != AppColorTheme.MONET) return 0 to 0
        val dynamicSchemes = resolveDynamicColorSchemes(context) ?: return 0 to 0
        val prefs = context.getSharedPreferences(PS_PREFS_NAME, Context.MODE_PRIVATE)
        val isDark = when (prefs.getString(PREF_THEME_MODE, DEFAULT_THEME_MODE)) {
            "light" -> false
            "dark" -> true
            else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
        val scheme = if (isDark) dynamicSchemes.first else dynamicSchemes.second
        return scheme.primaryContainer.toArgb() to scheme.onPrimaryContainer.toArgb()
    }

    private fun getOrCreateEmptyCoverBitmap(theme: AppColorTheme = activeColorTheme()): Bitmap =
        synchronized(emptyCoverLock) {
            val (bgArgb, fgArgb) = resolveMonetEmptyCoverColors(theme)
            if ((cachedEmptyCoverTheme == theme) &&
                (cachedEmptyCoverBgArgb == bgArgb) &&
                (cachedEmptyCoverFgArgb == fgArgb)
            ) {
                cachedEmptyCoverBitmap?.takeIf { !it.isRecycled }?.let { return it }
            }
            val size = targetArtworkSizePx
            val mutableBitmap = createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(mutableBitmap)
            val resId = when (theme) {
                AppColorTheme.COBALT -> R.drawable.ic_cover_empty
                AppColorTheme.GOLD -> R.drawable.ic_cover_empty_light
                AppColorTheme.MONET -> R.drawable.ic_cover_empty_mono
            }
            ContextCompat.getDrawable(context, resId)?.mutate()?.let { drawable ->
                if ((theme == AppColorTheme.MONET) && ((bgArgb != 0) || (fgArgb != 0))) {
                    canvas.drawColor(bgArgb)
                    drawable.colorFilter = PorterDuffColorFilter(fgArgb, PorterDuff.Mode.SRC_IN)
                }
                drawable.setBounds(0, 0, size, size)
                drawable.draw(canvas)
            }
            val bitmap = toImmutableSharedBitmap(mutableBitmap)
            cachedEmptyCoverTheme = theme
            cachedEmptyCoverBgArgb = bgArgb
            cachedEmptyCoverFgArgb = fgArgb
            cachedEmptyCoverBitmap = bitmap
            bitmap
        }
}

// ═══ Chronometer-Free Notification Provider ═══
private class ChronometerFreeMediaNotificationProvider(
    private val context: Context,
    private val delegate: DefaultMediaNotificationProvider,
    private val onNotificationPrepared: (MediaNotification) -> Unit,
) : MediaNotification.Provider {

    override fun createNotification(
        mediaSession: MediaSession,
        customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification {
        val wrapped = MediaNotification.Provider.Callback { updated ->
            val prepared = stripChronometer(updated)
            onNotificationPrepared(prepared)
            onNotificationChangedCallback.onNotificationChanged(prepared)
        }
        return stripChronometer(
            delegate.createNotification(mediaSession, customLayout, actionFactory, wrapped),
        ).also(onNotificationPrepared)
    }

    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle): Boolean =
        delegate.handleCustomCommand(session, action, extras)

    private fun stripChronometer(mediaNotification: MediaNotification): MediaNotification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return mediaNotification
        val source = mediaNotification.notification
        source.`when` = 0L
        source.extras.putBoolean(Notification.EXTRA_SHOW_WHEN, false)
        source.extras.putBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        source.extras.remove(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
        @Suppress("DEPRECATION")
        if ((source.contentView == null) && (source.bigContentView == null)) return mediaNotification
        val rebuilt = runCatching {
            Notification.Builder.recoverBuilder(context, source)
                .setWhen(0L)
                .setShowWhen(false)
                .setUsesChronometer(false)
                .build()
        }.getOrNull() ?: return mediaNotification
        return MediaNotification(mediaNotification.notificationId, rebuilt)
    }
}
