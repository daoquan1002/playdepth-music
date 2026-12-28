/** NowPlayingVisualEngine — Direct ambient backdrop baking, synchronized track visuals, and neighbor prefetch. */
package com.quandot.musicplayer.feature.nowplaying.ui

import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.Player
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.AlbumArtRequest
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.CachedArtEntry
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.designsystem.color.AlbumBackdropColorPalette
import com.quandot.musicplayer.core.designsystem.color.AlbumColorExtractor
import com.quandot.musicplayer.core.designsystem.color.AlbumColorPaletteCache
import com.quandot.musicplayer.core.designsystem.color.ArtworkEdgePalette
import com.quandot.musicplayer.core.designsystem.color.FluidColorSet
import com.quandot.musicplayer.core.designsystem.color.MonetFallbackPaletteSpec
import com.quandot.musicplayer.core.designsystem.color.MonetSchemeBundle
import com.quandot.musicplayer.core.designsystem.color.buildAlbumColorKey
import com.quandot.musicplayer.core.designsystem.color.relativeLuminance
import com.quandot.musicplayer.core.designsystem.color.resolveAndCacheAlbumColorPaletteFromBitmap
import com.quandot.musicplayer.core.designsystem.color.resolveContrastSafeAccent
import com.quandot.musicplayer.core.designsystem.components.EmptyCoverRasterCache
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.components.PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD
import com.quandot.musicplayer.core.designsystem.components.PortraitBackdropBitmapCache
import com.quandot.musicplayer.core.designsystem.components.PortraitBackdropKey
import com.quandot.musicplayer.core.designsystem.components.getOrBakePortraitBackdropBitmap
import com.quandot.musicplayer.core.designsystem.components.resolveEmptyCoverDrawableRes
import com.quandot.musicplayer.core.designsystem.components.resolveUnifiedMonochromeInk
import com.quandot.musicplayer.core.designsystem.components.sampleLandscapeBackdropArgb

import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalIsDarkTheme
import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.designsystem.theme.UiRenderCapabilities
import com.quandot.musicplayer.core.designsystem.theme.applyAmoledOverrides
import com.quandot.musicplayer.core.designsystem.theme.resolveBaseColorScheme
import com.quandot.musicplayer.core.designsystem.theme.resolveDynamicColorSchemes
import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
internal const val DEFAULT_COVER_TOP_FRACTION = 0.13f
internal const val DEFAULT_COVER_BOTTOM_FRACTION = 0.58f
internal const val ART_PREFETCH_DELAY_MS = 120L
internal const val ART_PREFETCH_AFTER_OPEN_MS = 350L
internal const val TRACK_VISUAL_CROSSFADE_MS = 260
internal const val SPAM_SKIP_WINDOW_MS = 450L
internal const val SPAM_SKIP_COOLDOWN_MS = 600L
internal const val SPAM_DECODE_DEBOUNCE_MS = 90L

private const val COVER_FRACTION_QUANTIZE_STEPS = 200f
private const val COVER_BOUNDS_JITTER_EPSILON = 0.002f
private val LIGHT_BG_PRIMARY_INK = Color(0xFF141416)
private val DEFAULT_FULL_PROGRESS_STATE: State<Float> = mutableFloatStateOf(1f)

// ═══ State & Models ═══

@Immutable
internal data class PortraitCoverBounds(
    val topFraction: Float,
    val bottomFraction: Float,
)

@Immutable
internal data class NowPlayingVisualState(
    val edgePalette: ArtworkEdgePalette?,
    val extractedFluidPalette: FluidColorSet?,
    val lyricsBgArgb: Int?,
    val palette: NowPlayingPalette,
    val topBarPalette: NowPlayingPalette,
    val landscapeHudColors: LandscapeHudColors,
    val landscapeHeroInk: LandscapeHeroInk,
    val lyricsPrimaryColor: Color,
    val lyricsSecondaryColor: Color,
    val bakedPortraitBackdrop: ImageBitmap? = null,
    val modalColorScheme: ColorScheme? = null,
    val fromEdgePalette: ArtworkEdgePalette? = null,
    val fromBakedPortraitBackdrop: ImageBitmap? = null,
    val fromArtBitmap: ImageBitmap? = null,
    val toArtBitmap: ImageBitmap? = null,
    val fadeProgressState: State<Float> = DEFAULT_FULL_PROGRESS_STATE,
    val isVisualCrossfading: Boolean = false,
    val useSynchronizedArt: Boolean = false,
)

private data class CommittedVisualBundle(
    val songColorKey: String,
    val albumKey: String,
    val colorTheme: AppColorTheme,
    val artCacheVersion: Long,
    val isModernStyle: Boolean,
    val isLandscape: Boolean,
    val artBitmap: ImageBitmap?,
    val isArtUltraRes: Boolean,
    val albumPalette: AlbumBackdropColorPalette?,
    val edgePalette: ArtworkEdgePalette?,
    val portraitBackdropKey: PortraitBackdropKey?,
    val bakedPortraitBackdrop: ImageBitmap?,
)

private data class VisualTransitionPair(
    val from: CommittedVisualBundle?,
    val to: CommittedVisualBundle,
    val isCrossfading: Boolean,
)

private class TrackSkipSpamTracker {
    var lastObservedSongKey: String? = null
    var lastChangeElapsedMs: Long = -1L
    var isRapidSkipping: Boolean = false

    fun onSongObserved(songKey: String, nowElapsedMs: Long): Boolean {
        if (lastObservedSongKey == null) {
            lastObservedSongKey = songKey
            lastChangeElapsedMs = nowElapsedMs
            isRapidSkipping = false
            return false
        }
        if (lastObservedSongKey == songKey) {
            return isRapidSkipping
        }
        val elapsed = nowElapsedMs - lastChangeElapsedMs
        lastObservedSongKey = songKey
        lastChangeElapsedMs = nowElapsedMs
        isRapidSkipping = resolveNextRapidSkipState(
            elapsedSinceLastChangeMs = elapsed,
            wasRapidSkip = isRapidSkipping,
        )
        return isRapidSkipping
    }

    fun clearIfCooldownElapsed(nowElapsedMs: Long) {
        if (!isRapidSkipping) return
        if ((nowElapsedMs - lastChangeElapsedMs) >= SPAM_SKIP_COOLDOWN_MS) {
            isRapidSkipping = false
        }
    }

    fun reset() {
        lastObservedSongKey = null
        lastChangeElapsedMs = -1L
        isRapidSkipping = false
    }
}

private class SysBarOverrideTracker {
    var initialized = false
    var topDark: Boolean? = null
    var bottomDark: Boolean? = null

    fun emitIfChanged(
        top: Boolean?,
        bottom: Boolean?,
        callback: (Boolean?, Boolean?) -> Unit,
    ) {
        if (initialized && (topDark == top) && (bottomDark == bottom)) return
        initialized = true
        topDark = top
        bottomDark = bottom
        callback(top, bottom)
    }
}

/**
 * Tracks root and portrait cover slot coordinates outside Compose snapshot state so layout
 * placement never triggers a Composition backwards write.
 */
@Stable
internal class CoverBoundsTracker {
    private var rootCoords: LayoutCoordinates? = null
    private var coverCoords: LayoutCoordinates? = null
    val boundsFlow = MutableStateFlow<PortraitCoverBounds?>(null)

    fun onRootPlaced(coords: LayoutCoordinates) {
        rootCoords = coords
        recompute()
    }

    fun onCoverSlotPlaced(coords: LayoutCoordinates) {
        coverCoords = coords
        recompute()
    }

    fun buildBackdropKey(edgePalette: ArtworkEdgePalette): PortraitBackdropKey {
        val bounds = boundsFlow.value
        return PortraitBackdropKey(
            edgePalette = edgePalette,
            coverTopFraction = bounds?.topFraction ?: DEFAULT_COVER_TOP_FRACTION,
            coverBottomFraction = bounds?.bottomFraction ?: DEFAULT_COVER_BOTTOM_FRACTION,
        )
    }

    private fun recompute() {
        val root = rootCoords ?: return
        val slot = coverCoords ?: return
        if (!root.isAttached || !slot.isAttached) return
        val rootHeight = root.size.height.toFloat()
        if (rootHeight <= 1f) return
        val slotBounds = root.localBoundingBoxOf(slot, clipBounds = false)
        val next = quantizeCoverBounds(
            slotTop = slotBounds.top,
            slotWidth = slotBounds.width,
            slotHeight = slotBounds.height,
            rootHeight = rootHeight,
            previous = boundsFlow.value,
        )
        if (next != null) {
            boundsFlow.value = next
        }
    }
}

// ═══ Pure Visual & Ink Math ═══

/** Quantizes portrait cover top/bottom ratios and suppresses sub-pixel jitter updates. */
internal fun quantizeCoverBounds(
    slotTop: Float,
    slotWidth: Float,
    slotHeight: Float,
    rootHeight: Float,
    previous: PortraitCoverBounds?,
): PortraitCoverBounds? {
    if (rootHeight <= 1f) return null
    val coverSide = minOf(slotWidth, slotHeight)
    val coverTop = slotTop + ((slotHeight - coverSide) * 0.5f)
    val coverBottom = coverTop + coverSide
    val nextTop = (coverTop / rootHeight).coerceIn(0.05f, 0.35f)
    val nextBottom = (coverBottom / rootHeight).coerceIn(nextTop + 0.18f, 0.88f)
    val qTop = (nextTop * COVER_FRACTION_QUANTIZE_STEPS).roundToInt() / COVER_FRACTION_QUANTIZE_STEPS
    val qBottom = (nextBottom * COVER_FRACTION_QUANTIZE_STEPS).roundToInt() / COVER_FRACTION_QUANTIZE_STEPS
    val changed = (previous == null) ||
        (abs(qTop - previous.topFraction) > COVER_BOUNDS_JITTER_EPSILON) ||
        (abs(qBottom - previous.bottomFraction) > COVER_BOUNDS_JITTER_EPSILON)
    return if (changed) PortraitCoverBounds(qTop, qBottom) else null
}

internal fun resolveModernAccentScheme(
    primaryInk: Color,
    colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
    monetFallback: MonetFallbackPaletteSpec? = null,
): ColorScheme {
    val isDark = primaryInk == Color.White
    if ((colorTheme == AppColorTheme.MONET) && (monetFallback != null)) {
        return if (isDark) monetFallback.darkScheme else monetFallback.lightScheme
    }
    return resolveBaseColorScheme(
        colorTheme = colorTheme,
        darkTheme = isDark,
    )
}

internal fun resolveNextRapidSkipState(
    elapsedSinceLastChangeMs: Long,
    wasRapidSkip: Boolean,
    spamWindowMs: Long = SPAM_SKIP_WINDOW_MS,
    cooldownMs: Long = SPAM_SKIP_COOLDOWN_MS,
): Boolean {
    if (elapsedSinceLastChangeMs < 0L) return false
    if (elapsedSinceLastChangeMs <= spamWindowMs) return true
    return wasRapidSkip && (elapsedSinceLastChangeMs <= cooldownMs)
}

internal fun shouldBypassFadeForTrackChange(
    prevAlbumKey: String?,
    nextAlbumKey: String,
    isRapidSkip: Boolean,
    animationsEnabled: Boolean,
    isScreenVisible: Boolean,
    isMotionTransitioning: Boolean,
): Boolean {
    if (!animationsEnabled || !isScreenVisible || isMotionTransitioning) return true
    if (isRapidSkip) return true
    if (prevAlbumKey == null) return true
    return prevAlbumKey == nextAlbumKey
}

internal fun canCommitSynchronizedVisualsSync(
    hasArtBitmap: Boolean,
    isModernStyle: Boolean,
    hasPalette: Boolean,
    needsPortraitBake: Boolean,
    hasBakedPortraitBackdrop: Boolean,
): Boolean {
    if (!hasArtBitmap || !hasPalette) return false
    if (!isModernStyle) return true
    return !needsPortraitBake || hasBakedPortraitBackdrop
}

// ═══ Unified Visual Pipeline Composable ═══

@Composable
internal fun rememberNowPlayingVisualState(
    song: Song,
    isSheetActive: Boolean,
    retainVisualState: Boolean = isSheetActive,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    isLandscape: Boolean,
    isDarkTheme: Boolean,
    amoledMode: Boolean = false,
    animationsEnabled: Boolean = true,
    isScreenVisible: Boolean = isSheetActive,
    isMotionTransitioning: Boolean = false,
    colorTheme: AppColorTheme,
    artCacheVersion: Long,
    artManager: AlbumArtManager,
    coverBoundsTracker: CoverBoundsTracker,
    colorScheme: ColorScheme,
    renderCaps: UiRenderCapabilities,
    onSystemBarsDarkOverrideChanged: (Boolean?, Boolean?) -> Unit,
): NowPlayingVisualState {
    val appContext = LocalContext.current.applicationContext
    val monetFallback = rememberMonetFallbackSpec(colorTheme, isDarkTheme)
    val monetSignature = monetFallback?.signature ?: 0
    val songArtRequest = remember(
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
    val songIdentityKey = "${song.id}_${song.instanceId}_${songArtRequest.albumKey}"
    val songColorKey = buildAlbumColorKey(artCacheVersion, songArtRequest.albumKey, colorTheme, monetSignature)
    val needsPortraitBake = isModernStyle && !isLandscape && !isAudioFluidActive

    val syncBundle = remember(
        retainVisualState,
        isModernStyle,
        isLandscape,
        needsPortraitBake,
        colorTheme,
        monetSignature,
        artCacheVersion,
        songColorKey,
        songArtRequest,
    ) {
        if (!retainVisualState) {
            null
        } else {
            tryResolveSyncBundle(
                artManager = artManager,
                request = songArtRequest,
                songColorKey = songColorKey,
                colorTheme = colorTheme,
                monetFallback = monetFallback,
                artCacheVersion = artCacheVersion,
                isModernStyle = isModernStyle,
                isLandscape = isLandscape,
                needsPortraitBake = needsPortraitBake,
                coverBoundsTracker = coverBoundsTracker,
            )
        }
    }

    var transitionPair by remember { mutableStateOf<VisualTransitionPair?>(null) }
    val fadeAnim = remember { Animatable(1f) }
    val skipTracker = remember { TrackSkipSpamTracker() }
    val latestRequest by rememberUpdatedState(songArtRequest)
    val latestAnimationsEnabled by rememberUpdatedState(animationsEnabled)
    val latestScreenVisible by rememberUpdatedState(isScreenVisible)
    val latestMotionTransitioning by rememberUpdatedState(isMotionTransitioning)

    val effectivePair = if (!retainVisualState) {
        null
    } else {
        transitionPair ?: syncBundle?.let { VisualTransitionPair(from = null, to = it, isCrossfading = false) }
    }

    SideEffect {
        if (retainVisualState && (transitionPair == null) && (effectivePair != null)) {
            transitionPair = effectivePair
        }
    }

    LaunchedEffect(
        retainVisualState,
        isSheetActive,
        isModernStyle,
        isLandscape,
        isAudioFluidActive,
        colorTheme,
        artCacheVersion,
        songIdentityKey,
    ) {
        if (!retainVisualState) {
            transitionPair = null
            fadeAnim.snapTo(1f)
            skipTracker.reset()
            return@LaunchedEffect
        }
        if (!isSheetActive) return@LaunchedEffect

        val request = latestRequest
        val nowElapsedMs = SystemClock.elapsedRealtime()
        val isSpam = skipTracker.onSongObserved(songIdentityKey, nowElapsedMs)
        val existingPair = transitionPair
        if (isSpam && (existingPair != null) && existingPair.isCrossfading) {
            fadeAnim.snapTo(1f)
            transitionPair = VisualTransitionPair(from = null, to = existingPair.to, isCrossfading = false)
        }

        val currentTo = transitionPair?.to
        val sameConfigSource = currentTo?.takeIf {
            (it.albumKey == request.albumKey) &&
                (it.songColorKey == songColorKey) &&
                (it.isModernStyle == isModernStyle) &&
                (it.colorTheme == colorTheme) &&
                (it.artCacheVersion == artCacheVersion)
        }

        val resolvedBundle = if (sameConfigSource != null) {
            val syncedEdge = sameConfigSource.albumPalette?.let { if (isLandscape) it.landscapeEdges else it.edges }
            val syncedBackdropKey = if (needsPortraitBake && (syncedEdge != null)) {
                coverBoundsTracker.buildBackdropKey(syncedEdge)
            } else {
                null
            }
            val syncedBaked = when {
                !needsPortraitBake -> null
                (syncedBackdropKey != null) &&
                    (sameConfigSource.portraitBackdropKey == syncedBackdropKey) &&
                    (sameConfigSource.bakedPortraitBackdrop != null) ->
                    sameConfigSource.bakedPortraitBackdrop
                syncedBackdropKey != null ->
                    PortraitBackdropBitmapCache.get(syncedBackdropKey) ?: getOrBakePortraitBackdropBitmap(syncedBackdropKey)
                else -> null
            }
            sameConfigSource.copy(
                songColorKey = songColorKey,
                isLandscape = isLandscape,
                edgePalette = syncedEdge,
                portraitBackdropKey = syncedBackdropKey,
                bakedPortraitBackdrop = syncedBaked,
            )
        } else {
            syncBundle ?: resolveAsyncVisualBundle(
                appContext = appContext,
                artManager = artManager,
                request = request,
                songColorKey = songColorKey,
                colorTheme = colorTheme,
                monetFallback = monetFallback,
                artCacheVersion = artCacheVersion,
                isModernStyle = isModernStyle,
                isLandscape = isLandscape,
                needsPortraitBake = needsPortraitBake,
                coverBoundsTracker = coverBoundsTracker,
                debounceBeforeDecode = isSpam,
            )
        }

        val prevBundle = transitionPair?.to
        val bypassFade = shouldBypassFadeForTrackChange(
            prevAlbumKey = prevBundle?.albumKey,
            nextAlbumKey = resolvedBundle.albumKey,
            isRapidSkip = isSpam,
            animationsEnabled = latestAnimationsEnabled,
            isScreenVisible = latestScreenVisible,
            isMotionTransitioning = latestMotionTransitioning,
        )

        if (!bypassFade && (prevBundle != null)) {
            fadeAnim.snapTo(0f)
            transitionPair = VisualTransitionPair(from = prevBundle, to = resolvedBundle, isCrossfading = true)
            fadeAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = TRACK_VISUAL_CROSSFADE_MS, easing = M3Motion.StandardDecelerate),
            )
            transitionPair = VisualTransitionPair(from = null, to = resolvedBundle, isCrossfading = false)
        } else {
            fadeAnim.snapTo(1f)
            transitionPair = VisualTransitionPair(from = null, to = resolvedBundle, isCrossfading = false)
        }

        if (!resolvedBundle.isArtUltraRes && !artManager.isKnownMissing(request.albumKey)) {
            val ultraEntry = artManager.loadEntry(request, ArtResolutionBucket.ULTRA_RES, isPriority = true)
            if ((ultraEntry != null) && !ultraEntry.bitmap.isRecycled) {
                val latest = transitionPair
                if ((latest != null) && (latest.to.albumKey == resolvedBundle.albumKey)) {
                    transitionPair = latest.copy(
                        from = null,
                        to = latest.to.copy(
                            artBitmap = ultraEntry.imageBitmap,
                            isArtUltraRes = true,
                        ),
                        isCrossfading = false,
                    )
                }
            }
        }

        if (isSpam) {
            delay(SPAM_SKIP_COOLDOWN_MS.milliseconds)
            skipTracker.clearIfCooldownElapsed(SystemClock.elapsedRealtime())
        }
    }

    LaunchedEffect(needsPortraitBake, isSheetActive) {
        if (!needsPortraitBake || !isSheetActive) return@LaunchedEffect
        snapshotFlow {
            val current = transitionPair?.to
            val edges = current?.edgePalette
            if ((current == null) || (edges == null)) null else current.albumKey to coverBoundsTracker.buildBackdropKey(edges)
        }
            .distinctUntilChanged()
            .collectLatest { pair ->
                val (albumKey, key) = pair ?: return@collectLatest
                val existing = transitionPair?.to ?: return@collectLatest
                if ((existing.albumKey != albumKey) ||
                    ((existing.portraitBackdropKey == key) && (existing.bakedPortraitBackdrop != null))
                ) {
                    return@collectLatest
                }
                val baked = PortraitBackdropBitmapCache.get(key) ?: getOrBakePortraitBackdropBitmap(key)
                val latest = transitionPair ?: return@collectLatest
                if ((latest.to.albumKey == albumKey) && !latest.isCrossfading) {
                    transitionPair = latest.copy(
                        to = latest.to.copy(
                            portraitBackdropKey = key,
                            bakedPortraitBackdrop = baked,
                        ),
                    )
                }
            }
    }

    val committedTo = effectivePair?.to
    val committedFrom = if (effectivePair?.isCrossfading == true) effectivePair.from else null
    val extractedAlbumPalette = if (retainVisualState) committedTo?.albumPalette else null
    val extractedFluidPalette = if (isAudioFluidActive) {
        extractedAlbumPalette?.fluid ?: AlbumColorExtractor.fromEmptyCover(colorTheme, monetFallback).fluid
    } else {
        null
    }

    val landscapeIsDarkAmbient = remember(isLandscape, isAudioFluidActive, extractedAlbumPalette) {
        when {
            isAudioFluidActive -> true
            isLandscape && (extractedAlbumPalette != null) -> extractedAlbumPalette.landscapeIsDarkAmbient
            else -> null
        }
    }
    val edgePalette = if (isModernStyle && retainVisualState) committedTo?.edgePalette else null
    val bakedPortraitBackdrop = if (needsPortraitBake && retainVisualState) committedTo?.bakedPortraitBackdrop else null
    val fromEdgePalette = if (isModernStyle && retainVisualState) committedFrom?.edgePalette else null
    val fromBakedPortraitBackdrop = if (needsPortraitBake && retainVisualState) committedFrom?.bakedPortraitBackdrop else null
    val fadeProgressState = remember(fadeAnim) { fadeAnim.asState() }

    val hasAmbientColor = (isModernStyle && (edgePalette != null)) || isAudioFluidActive
    val topEdgeArgb = if (isAudioFluidActive) extractedFluidPalette?.bgArgb else edgePalette?.topArgb
    val bottomEdgeArgb = if (isAudioFluidActive) extractedFluidPalette?.bgArgb else edgePalette?.bottomArgb
    val controlsBgArgb = when {
        isAudioFluidActive -> extractedFluidPalette?.bgArgb
            ?: AlbumColorExtractor.fromEmptyCover(colorTheme, monetFallback).fluid.bgArgb
        edgePalette == null -> null
        isLandscape -> sampleLandscapeBackdropArgb(edgePalette, xFraction = 0.72f, yFraction = 0.50f)
        else -> edgePalette.bottomArgb
    }
    val lyricsBgArgb = if (isAudioFluidActive) extractedFluidPalette?.bgArgb else edgePalette?.unifiedArgb

    SystemBarsDarkOverrideSync(
        isSheetActive = isSheetActive,
        isModernStyle = isModernStyle,
        isAudioFluidActive = isAudioFluidActive,
        hasAmbientColor = hasAmbientColor,
        topEdgeArgb = topEdgeArgb,
        bottomEdgeArgb = bottomEdgeArgb,
        landscapeIsDarkAmbient = landscapeIsDarkAmbient,
        onSystemBarsDarkOverrideChanged = onSystemBarsDarkOverrideChanged,
    )

    val monetBundle = extractedAlbumPalette?.monet
    val modalColorScheme = remember(
        monetBundle,
        isDarkTheme,
        amoledMode,
    ) {
        if (monetBundle == null) {
            null
        } else {
            val baseMonet = if (isDarkTheme) monetBundle.darkScheme else monetBundle.lightScheme
            applyAmoledOverrides(baseMonet, isDarkTheme, amoledMode)
        }
    }
    val classicScheme = modalColorScheme ?: colorScheme
    val classicPalette = remember(classicScheme, isDarkTheme, amoledMode) {
        buildColorSchemeNowPlayingPalette(
            colorScheme = classicScheme,
            isDarkMonochrome = monetBundle?.isMonochrome == true && isDarkTheme,
            isDarkTheme = isDarkTheme,
            useSecondarySurface = !amoledMode,
            isAmoled = amoledMode,
        )
    }

    val palette = remember(
        classicPalette,
        colorTheme,
        monetFallback,
        monetBundle,
        isModernStyle,
        isAudioFluidActive,
        hasAmbientColor,
        controlsBgArgb,
        landscapeIsDarkAmbient,
        isLandscape,
    ) {
        resolveControlsPalette(
            classicPalette = classicPalette,
            colorTheme = colorTheme,
            monetFallback = monetFallback,
            monet = monetBundle,
            isModernStyle = isModernStyle,
            isAudioFluidActive = isAudioFluidActive,
            hasAmbientColor = hasAmbientColor,
            controlsBgArgb = controlsBgArgb,
            landscapeIsDarkAmbient = landscapeIsDarkAmbient,
            isLandscape = isLandscape,
        )
    }

    val topBarPalette = remember(
        palette,
        monetBundle,
        colorTheme,
        monetFallback,
        isModernStyle,
        isAudioFluidActive,
        hasAmbientColor,
        topEdgeArgb,
        landscapeIsDarkAmbient,
    ) {
        if ((!isModernStyle && !isAudioFluidActive) || !hasAmbientColor || (topEdgeArgb == null)) {
            palette
        } else {
            val isTopLight = landscapeIsDarkAmbient?.let { !it }
                ?: (relativeLuminance(topEdgeArgb) > PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD)
            val topInk = if (isTopLight) LIGHT_BG_PRIMARY_INK else Color.White
            val topScheme = monetBundle?.let {
                if (isTopLight) it.lightScheme else it.darkScheme
            } ?: resolveModernAccentScheme(topInk, colorTheme, monetFallback)
            palette.copy(
                primaryContentColor = topInk,
                secondaryContentColor = topInk.copy(alpha = if (isTopLight) 0.72f else 0.76f),
                topBarButtonContainerColor = topScheme.secondaryContainer.copy(alpha = 0.78f),
                topBarButtonContentColor = topScheme.onSecondaryContainer,
            )
        }
    }

    val landscapeHudColors = remember(
        isLandscape,
        isModernStyle,
        isAudioFluidActive,
        hasAmbientColor,
        isDarkTheme,
        colorScheme,
        classicPalette,
        modalColorScheme,
        monetBundle,
        renderCaps,
    ) {
        resolveHudColors(
            isLandscape = isLandscape,
            isModernStyle = isModernStyle,
            isAudioFluidActive = isAudioFluidActive,
            hasAmbientColor = hasAmbientColor,
            isDarkTheme = isDarkTheme,
            fallbackScheme = colorScheme,
            classicPalette = classicPalette,
            monetScheme = modalColorScheme,
            isMonochromeMonet = monetBundle?.isMonochrome == true,
            renderCaps = renderCaps,
        )
    }

    val landscapeHeroInk = remember(palette, isModernStyle, isAudioFluidActive, hasAmbientColor, landscapeIsDarkAmbient) {
        if ((!isModernStyle && !isAudioFluidActive) || !hasAmbientColor || (landscapeIsDarkAmbient == null)) {
            LandscapeHeroInk(palette.primaryContentColor, palette.secondaryContentColor)
        } else {
            val (primary, secondary) = resolveUnifiedMonochromeInk(landscapeIsDarkAmbient)
            LandscapeHeroInk(primary, secondary)
        }
    }

    val lyricsPrimaryColor = remember(
        palette,
        isModernStyle,
        isAudioFluidActive,
        hasAmbientColor,
        lyricsBgArgb,
        landscapeIsDarkAmbient,
        isLandscape,
    ) {
        resolveLyricsPrimaryColor(
            fallback = palette.primaryContentColor,
            isModernStyle = isModernStyle,
            isAudioFluidActive = isAudioFluidActive,
            hasAmbientColor = hasAmbientColor,
            lyricsBgArgb = lyricsBgArgb,
            landscapeIsDarkAmbient = landscapeIsDarkAmbient,
            isLandscape = isLandscape,
        )
    }
    val lyricsSecondaryColor = remember(
        palette,
        isModernStyle,
        isAudioFluidActive,
        hasAmbientColor,
        lyricsBgArgb,
        landscapeIsDarkAmbient,
        isLandscape,
    ) {
        resolveLyricsSecondaryColor(
            fallback = palette.secondaryContentColor,
            isModernStyle = isModernStyle,
            isAudioFluidActive = isAudioFluidActive,
            hasAmbientColor = hasAmbientColor,
            lyricsBgArgb = lyricsBgArgb,
            landscapeIsDarkAmbient = landscapeIsDarkAmbient,
            isLandscape = isLandscape,
        )
    }

    val fromArtBitmap = committedFrom?.artBitmap
    val toArtBitmap = committedTo?.artBitmap
    val isCrossfading = effectivePair?.isCrossfading == true

    return remember(
        edgePalette,
        extractedFluidPalette,
        lyricsBgArgb,
        palette,
        topBarPalette,
        landscapeHudColors,
        landscapeHeroInk,
        lyricsPrimaryColor,
        lyricsSecondaryColor,
        bakedPortraitBackdrop,
        modalColorScheme,
        fromEdgePalette,
        fromBakedPortraitBackdrop,
        fromArtBitmap,
        toArtBitmap,
        fadeProgressState,
        isCrossfading,
    ) {
        NowPlayingVisualState(
            edgePalette = edgePalette,
            extractedFluidPalette = extractedFluidPalette,
            lyricsBgArgb = lyricsBgArgb,
            palette = palette,
            topBarPalette = topBarPalette,
            landscapeHudColors = landscapeHudColors,
            landscapeHeroInk = landscapeHeroInk,
            lyricsPrimaryColor = lyricsPrimaryColor,
            lyricsSecondaryColor = lyricsSecondaryColor,
            bakedPortraitBackdrop = bakedPortraitBackdrop,
            modalColorScheme = modalColorScheme,
            fromEdgePalette = fromEdgePalette,
            fromBakedPortraitBackdrop = fromBakedPortraitBackdrop,
            fromArtBitmap = fromArtBitmap,
            toArtBitmap = toArtBitmap,
            fadeProgressState = fadeProgressState,
            isVisualCrossfading = isCrossfading,
            useSynchronizedArt = true,
        )
    }
}

// ═══ Queue Neighbor Art & Palette Prefetch ═══

@Composable
internal fun NowPlayingNeighborPrefetchEffect(
    isSheetActive: Boolean,
    isSheetSettled: Boolean,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    isLandscape: Boolean,
    isLowRamDevice: Boolean,
    colorTheme: AppColorTheme,
    song: Song,
    isShuffle: Boolean,
    queue: List<Song>,
    repeatMode: Int,
    artCacheVersion: Long,
    artManager: AlbumArtManager,
    coverBoundsTracker: CoverBoundsTracker,
    isDraggingOrSettling: () -> Boolean,
) {
    val wasActiveRef = remember { booleanArrayOf(false) }
    val isRepeatAll = repeatMode == Player.REPEAT_MODE_ALL
    val monetFallback = rememberMonetFallbackSpec(colorTheme, LocalIsDarkTheme.current)
    val monetSignature = monetFallback?.signature ?: 0
    LaunchedEffect(
        isSheetActive,
        isSheetSettled,
        isModernStyle,
        isAudioFluidActive,
        isLandscape,
        colorTheme,
        monetSignature,
        song.id,
        song.instanceId,
        isShuffle,
        queue.size,
        isRepeatAll,
        artCacheVersion,
    ) {
        val wasActive = wasActiveRef[0]
        wasActiveRef[0] = isSheetActive && isSheetSettled
        if (!isSheetActive || !isSheetSettled || queue.isEmpty()) return@LaunchedEffect
        val delayMs = if (!wasActive || isDraggingOrSettling()) ART_PREFETCH_AFTER_OPEN_MS else ART_PREFETCH_DELAY_MS
        delay(delayMs.milliseconds)
        val idx = resolveQueueIndex(queue, song)
        if (idx < 0) return@LaunchedEffect
        val thumbAhead = if (isLowRamDevice) 10 else 18
        val thumbBehind = if (isLowRamDevice) 4 else 6
        if (queue.size <= 1) {
            artManager.preloadQueueNeighbors(
                queue = queue,
                currentIndex = idx,
                repeatMode = repeatMode,
                bucket = ArtResolutionBucket.ULTRA_RES,
                thumbnailAhead = thumbAhead,
                thumbnailBehind = thumbBehind,
            )
            return@LaunchedEffect
        }
        artManager.preloadQueueThumbnails(
            queue = queue,
            currentIndex = idx,
            repeatMode = repeatMode,
            ahead = thumbAhead,
            behind = thumbBehind,
        )
        val offsets = if (isLowRamDevice) intArrayOf(1, -1) else intArrayOf(1, -1, 2, -2)
        val shouldPrebakePortrait = isModernStyle && !isLandscape && !isAudioFluidActive
        val seenKeys = HashSet<String>(offsets.size)
        for (offset in offsets) {
            val rawIdx = idx + offset
            val targetIdx = when {
                rawIdx in queue.indices -> rawIdx
                isRepeatAll -> ((rawIdx % queue.size) + queue.size) % queue.size
                else -> -1
            }
            if ((targetIdx !in queue.indices) || (targetIdx == idx)) continue
            val neighbor = queue[targetIdx]
            val request = neighbor.toAlbumArtRequest()
            val colorKey = buildAlbumColorKey(artCacheVersion, request.albumKey, colorTheme, monetSignature)
            if (!seenKeys.add(colorKey)) continue
            val bucket = if (abs(offset) <= 1) ArtResolutionBucket.ULTRA_RES else ArtResolutionBucket.CARD
            val entry = artManager.getFromL1(request.albumKey, bucket)
                ?: artManager.loadEntry(request, bucket, isPriority = false)
            val palette = AlbumColorPaletteCache.get(colorKey)
                ?: withContext(AppDispatchers.backgroundWorker) {
                    resolveAndCacheAlbumColorPaletteFromBitmap(
                        albumKey = request.albumKey,
                        bitmap = entry?.bitmap,
                        isKnownMissing = artManager.isKnownMissing(request.albumKey),
                        cacheVersion = artCacheVersion,
                        colorTheme = colorTheme,
                        monetFallback = monetFallback,
                    )
                }
            if (shouldPrebakePortrait) {
                val backdropKey = coverBoundsTracker.buildBackdropKey(palette.edges)
                if (PortraitBackdropBitmapCache.get(backdropKey) == null) {
                    getOrBakePortraitBackdropBitmap(backdropKey)
                }
            }
        }
    }
}

// ═══ Private Helpers ═══

@Composable
private fun rememberMonetFallbackSpec(
    colorTheme: AppColorTheme,
    isDarkTheme: Boolean,
): MonetFallbackPaletteSpec? {
    if (colorTheme != AppColorTheme.MONET) return null
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration, isDarkTheme) {
        resolveDynamicColorSchemes(context)?.let { (darkScheme, lightScheme) ->
            MonetFallbackPaletteSpec(
                darkScheme = darkScheme,
                lightScheme = lightScheme,
                isDarkTheme = isDarkTheme,
            )
        }
    }
}

private fun tryResolveSyncBundle(
    artManager: AlbumArtManager,
    request: AlbumArtRequest,
    songColorKey: String,
    colorTheme: AppColorTheme,
    monetFallback: MonetFallbackPaletteSpec?,
    artCacheVersion: Long,
    isModernStyle: Boolean,
    isLandscape: Boolean,
    needsPortraitBake: Boolean,
    coverBoundsTracker: CoverBoundsTracker,
): CommittedVisualBundle? {
    val albumKey = request.albumKey
    val ultraEntry = artManager.getFromL1(albumKey, ArtResolutionBucket.ULTRA_RES)
    val highResEntry = if (ultraEntry == null) artManager.getFromL1(albumKey, ArtResolutionBucket.HIGH_RES) else null
    val cardEntry = if ((ultraEntry == null) && (highResEntry == null)) {
        artManager.getFromL1(albumKey, ArtResolutionBucket.CARD)
    } else {
        null
    }
    val isKnownMissing = artManager.isKnownMissing(albumKey)
    val emptyBgArgb = if (colorTheme == AppColorTheme.MONET) (monetFallback?.emptyBgArgb ?: 0) else 0
    val emptyFgArgb = if (colorTheme == AppColorTheme.MONET) (monetFallback?.emptyFgArgb ?: 0) else 0
    val emptyArt = if (isKnownMissing) {
        EmptyCoverRasterCache.get(resolveEmptyCoverDrawableRes(colorTheme), emptyBgArgb, emptyFgArgb)
    } else {
        null
    }
    val artBitmap = ultraEntry?.imageBitmap ?: highResEntry?.imageBitmap ?: cardEntry?.imageBitmap ?: emptyArt
    val isArtUltraRes = (ultraEntry != null) || (highResEntry != null) || isKnownMissing

    val syncPalette = AlbumColorPaletteCache.get(songColorKey) ?: if (isKnownMissing) {
        AlbumColorExtractor.fromEmptyCover(colorTheme, monetFallback).also { AlbumColorPaletteCache.put(songColorKey, it) }
    } else {
        null
    }
    val edgePalette = if (isModernStyle) {
        syncPalette?.let { if (isLandscape) it.landscapeEdges else it.edges }
    } else {
        null
    }
    val backdropKey = if (needsPortraitBake && (edgePalette != null)) {
        coverBoundsTracker.buildBackdropKey(edgePalette)
    } else {
        null
    }
    val bakedBackdrop = backdropKey?.let { PortraitBackdropBitmapCache.get(it) }

    if (!canCommitSynchronizedVisualsSync(
            hasArtBitmap = artBitmap != null,
            isModernStyle = isModernStyle,
            hasPalette = syncPalette != null,
            needsPortraitBake = needsPortraitBake,
            hasBakedPortraitBackdrop = bakedBackdrop != null,
        )
    ) {
        return null
    }
    return CommittedVisualBundle(
        songColorKey = songColorKey,
        albumKey = albumKey,
        colorTheme = colorTheme,
        artCacheVersion = artCacheVersion,
        isModernStyle = isModernStyle,
        isLandscape = isLandscape,
        artBitmap = artBitmap,
        isArtUltraRes = isArtUltraRes,
        albumPalette = syncPalette,
        edgePalette = edgePalette,
        portraitBackdropKey = backdropKey,
        bakedPortraitBackdrop = bakedBackdrop,
    )
}

private suspend fun resolveAsyncVisualBundle(
    appContext: Context,
    artManager: AlbumArtManager,
    request: AlbumArtRequest,
    songColorKey: String,
    colorTheme: AppColorTheme,
    monetFallback: MonetFallbackPaletteSpec?,
    artCacheVersion: Long,
    isModernStyle: Boolean,
    isLandscape: Boolean,
    needsPortraitBake: Boolean,
    coverBoundsTracker: CoverBoundsTracker,
    debounceBeforeDecode: Boolean,
): CommittedVisualBundle {
    val albumKey = request.albumKey
    var resolvedEntry: CachedArtEntry? = artManager.getFromL1(albumKey, ArtResolutionBucket.ULTRA_RES)
        ?: artManager.getFromL1(albumKey, ArtResolutionBucket.HIGH_RES)
    var isUltra = resolvedEntry != null

    if (resolvedEntry == null) {
        val cardL1 = artManager.getFromL1(albumKey, ArtResolutionBucket.CARD)
        if (cardL1 != null) {
            resolvedEntry = cardL1
        } else {
            if (debounceBeforeDecode) {
                delay(SPAM_DECODE_DEBOUNCE_MS.milliseconds)
            }
            val cardL2 = if (!artManager.isKnownMissing(albumKey)) {
                artManager.loadEntryFromL2Only(request, ArtResolutionBucket.CARD)
            } else {
                null
            }
            if (cardL2 != null) {
                resolvedEntry = cardL2
            } else {
                resolvedEntry = artManager.loadEntry(request, ArtResolutionBucket.ULTRA_RES, isPriority = true)
                isUltra = resolvedEntry != null
            }
        }
    }

    val isKnownMissing = artManager.isKnownMissing(albumKey)
    val emptyBgArgb = if (colorTheme == AppColorTheme.MONET) (monetFallback?.emptyBgArgb ?: 0) else 0
    val emptyFgArgb = if (colorTheme == AppColorTheme.MONET) (monetFallback?.emptyFgArgb ?: 0) else 0
    val artBitmap = resolvedEntry?.imageBitmap ?: run {
        isUltra = true
        EmptyCoverRasterCache.getOrBake(
            context = appContext,
            resId = resolveEmptyCoverDrawableRes(colorTheme),
            bgArgb = emptyBgArgb,
            fgArgb = emptyFgArgb,
        )
    }

    val albumPalette = AlbumColorPaletteCache.get(songColorKey)
        ?: withContext(AppDispatchers.backgroundWorker) {
            resolveAndCacheAlbumColorPaletteFromBitmap(
                albumKey = albumKey,
                bitmap = resolvedEntry?.bitmap,
                isKnownMissing = isKnownMissing || (resolvedEntry == null),
                cacheVersion = artCacheVersion,
                colorTheme = colorTheme,
                monetFallback = monetFallback,
            )
        }
    val edgePalette = if (isModernStyle) {
        albumPalette.let { if (isLandscape) it.landscapeEdges else it.edges }
    } else {
        null
    }
    val backdropKey = if (needsPortraitBake && (edgePalette != null)) {
        coverBoundsTracker.buildBackdropKey(edgePalette)
    } else {
        null
    }
    val bakedBackdrop = backdropKey?.let { key ->
        PortraitBackdropBitmapCache.get(key) ?: getOrBakePortraitBackdropBitmap(key)
    }

    return CommittedVisualBundle(
        songColorKey = songColorKey,
        albumKey = albumKey,
        colorTheme = colorTheme,
        artCacheVersion = artCacheVersion,
        isModernStyle = isModernStyle,
        isLandscape = isLandscape,
        artBitmap = artBitmap,
        isArtUltraRes = isUltra,
        albumPalette = albumPalette,
        edgePalette = edgePalette,
        portraitBackdropKey = backdropKey,
        bakedPortraitBackdrop = bakedBackdrop,
    )
}

@Composable
private fun SystemBarsDarkOverrideSync(
    isSheetActive: Boolean,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    hasAmbientColor: Boolean,
    topEdgeArgb: Int?,
    bottomEdgeArgb: Int?,
    landscapeIsDarkAmbient: Boolean?,
    onSystemBarsDarkOverrideChanged: (Boolean?, Boolean?) -> Unit,
) {
    val latestCallback by rememberUpdatedState(onSystemBarsDarkOverrideChanged)
    val tracker = remember { SysBarOverrideTracker() }

    val useAmbientSurface = isModernStyle || isAudioFluidActive
    val targetTopDark = if (isSheetActive && useAmbientSurface && hasAmbientColor && (topEdgeArgb != null)) {
        landscapeIsDarkAmbient ?: (relativeLuminance(topEdgeArgb) <= PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD)
    } else {
        null
    }
    val targetBottomDark = if (isSheetActive && useAmbientSurface && hasAmbientColor && (bottomEdgeArgb != null)) {
        landscapeIsDarkAmbient ?: (relativeLuminance(bottomEdgeArgb) <= PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD)
    } else {
        null
    }

    SideEffect {
        tracker.emitIfChanged(targetTopDark, targetBottomDark, latestCallback)
    }

    DisposableEffect(Unit) {
        onDispose {
            latestCallback(null, null)
        }
    }
}

internal fun buildColorSchemeNowPlayingPalette(
    colorScheme: ColorScheme,
    isDarkMonochrome: Boolean = false,
    isDarkTheme: Boolean = true,
    useSecondarySurface: Boolean = false,
    isAmoled: Boolean = false,
): NowPlayingPalette {
    val activePillContainer = when {
        useSecondarySurface -> colorScheme.primary.copy(alpha = if (isDarkTheme) 0.26f else 0.16f)
        isDarkMonochrome -> colorScheme.secondaryContainer.copy(alpha = 0.65f)
        else -> colorScheme.primaryContainer.copy(alpha = 0.55f)
    }
    val chipContainer = when {
        useSecondarySurface -> colorScheme.surface.copy(alpha = if (isDarkTheme) 0.52f else 0.72f)
        isAmoled -> colorScheme.surfaceContainerHigh
        else -> colorScheme.secondaryContainer.copy(alpha = 0.7f)
    }
    val chipContent = if (useSecondarySurface) {
        colorScheme.onSecondaryContainer
    } else {
        colorScheme.onSurface
    }
    val primaryInk = if (useSecondarySurface) colorScheme.onSecondaryContainer else colorScheme.onSurface
    val secondaryInk = if (useSecondarySurface) {
        colorScheme.onSecondaryContainer.copy(alpha = 0.76f)
    } else {
        colorScheme.onSurfaceVariant
    }
    val inactiveTrack = if (useSecondarySurface) {
        colorScheme.onSecondaryContainer.copy(alpha = 0.24f)
    } else {
        colorScheme.surfaceVariant
    }
    return NowPlayingPalette(
        primaryContentColor = primaryInk,
        secondaryContentColor = secondaryInk,
        accentColor = colorScheme.primary,
        onAccentColor = colorScheme.onPrimary,
        inactiveTrackColor = inactiveTrack,
        chipContainerColor = chipContainer,
        chipContentColor = if (useSecondarySurface || isAmoled) chipContent else colorScheme.onSecondaryContainer,
        activePillContainerColor = activePillContainer,
        playButtonContainerColor = colorScheme.primary,
        playButtonContentColor = colorScheme.onPrimary,
        seekbarActiveColor = colorScheme.primary,
        topBarButtonContainerColor = chipContainer,
        topBarButtonContentColor = if (useSecondarySurface || isAmoled) chipContent else colorScheme.onSecondaryContainer,
    )
}

internal fun resolveHudColors(
    isLandscape: Boolean,
    isModernStyle: Boolean,
    hasAmbientColor: Boolean,
    isDarkTheme: Boolean,
    fallbackScheme: ColorScheme,
    classicPalette: NowPlayingPalette,
    monetScheme: ColorScheme?,
    isMonochromeMonet: Boolean,
    renderCaps: UiRenderCapabilities,
    isAudioFluidActive: Boolean = false,
): LandscapeHudColors {
    val activeScheme = monetScheme ?: fallbackScheme
    val hudPalette = if (monetScheme != null) {
        buildColorSchemeNowPlayingPalette(
            colorScheme = monetScheme,
            isDarkMonochrome = isMonochromeMonet && isDarkTheme,
        )
    } else {
        classicPalette
    }
    val baseSurface = activeScheme.surfaceContainerHigh
    val containerColor = if (isLandscape && (isModernStyle || isAudioFluidActive) && hasAmbientColor) {
        renderCaps.translucentSurfaceColor(
            baseSurface = baseSurface,
            lightAlpha = 0.92f,
            darkAlpha = 0.88f,
            isLightSurface = !isDarkTheme,
        )
    } else {
        baseSurface
    }
    return LandscapeHudColors(
        containerColor = containerColor,
        borderColor = activeScheme.outlineVariant,
        palette = hudPalette,
    )
}

internal fun resolveControlsPalette(
    classicPalette: NowPlayingPalette,
    colorTheme: AppColorTheme,
    monet: MonetSchemeBundle? = null,
    isModernStyle: Boolean,
    hasAmbientColor: Boolean,
    controlsBgArgb: Int?,
    landscapeIsDarkAmbient: Boolean?,
    isLandscape: Boolean,
    monetFallback: MonetFallbackPaletteSpec? = null,
    isAudioFluidActive: Boolean = false,
): NowPlayingPalette {
    if ((!isModernStyle && !isAudioFluidActive) || !hasAmbientColor || (controlsBgArgb == null)) return classicPalette

    val isLandscapeAmbient = isLandscape && (landscapeIsDarkAmbient != null)
    val isLightBg = if (isLandscapeAmbient) {
        !landscapeIsDarkAmbient!!
    } else {
        relativeLuminance(controlsBgArgb) > PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD
    }
    val (primaryInk, secondaryInk) = if (isLandscapeAmbient) {
        resolveUnifiedMonochromeInk(landscapeIsDarkAmbient!!)
    } else {
        val ink = if (isLightBg) LIGHT_BG_PRIMARY_INK else Color.White
        ink to ink.copy(alpha = if (isLightBg) 0.72f else 0.76f)
    }

    val isDarkPolarity = !isLightBg
    if (monet != null) {
        val accentScheme = if (isDarkPolarity) monet.darkScheme else monet.lightScheme
        val safeAccent = resolveContrastSafeAccent(
            primaryPalette = monet.primaryPalette,
            isDarkPolarity = isDarkPolarity,
            isMonochrome = monet.isMonochrome,
            bgArgb = controlsBgArgb,
        )
        val activePillContainer = if (monet.isMonochrome && isDarkPolarity) {
            accentScheme.secondaryContainer.copy(alpha = 0.65f)
        } else {
            accentScheme.primaryContainer.copy(alpha = 0.55f)
        }
        return NowPlayingPalette(
            primaryContentColor = primaryInk,
            secondaryContentColor = secondaryInk,
            accentColor = safeAccent,
            onAccentColor = accentScheme.onPrimary,
            inactiveTrackColor = primaryInk.copy(alpha = if (isLightBg) 0.22f else 0.26f),
            chipContainerColor = accentScheme.secondaryContainer.copy(alpha = 0.72f),
            chipContentColor = accentScheme.onSecondaryContainer,
            activePillContainerColor = activePillContainer,
            playButtonContainerColor = accentScheme.primary,
            playButtonContentColor = accentScheme.onPrimary,
            seekbarActiveColor = safeAccent,
            topBarButtonContainerColor = accentScheme.secondaryContainer.copy(alpha = 0.78f),
            topBarButtonContentColor = accentScheme.onSecondaryContainer,
        )
    }

    val fallbackScheme = resolveModernAccentScheme(primaryInk, colorTheme, monetFallback)
    return NowPlayingPalette(
        primaryContentColor = primaryInk,
        secondaryContentColor = secondaryInk,
        accentColor = fallbackScheme.primary,
        onAccentColor = fallbackScheme.onPrimary,
        inactiveTrackColor = primaryInk.copy(alpha = if (isLightBg) 0.22f else 0.26f),
        chipContainerColor = fallbackScheme.secondaryContainer.copy(alpha = 0.72f),
        chipContentColor = fallbackScheme.onSecondaryContainer,
        activePillContainerColor = fallbackScheme.primaryContainer.copy(alpha = 0.55f),
        playButtonContainerColor = fallbackScheme.primary,
        playButtonContentColor = fallbackScheme.onPrimary,
        seekbarActiveColor = fallbackScheme.primary,
        topBarButtonContainerColor = fallbackScheme.secondaryContainer.copy(alpha = 0.78f),
        topBarButtonContentColor = fallbackScheme.onSecondaryContainer,
    )
}

private fun resolveLyricsPrimaryColor(
    fallback: Color,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    hasAmbientColor: Boolean,
    lyricsBgArgb: Int?,
    landscapeIsDarkAmbient: Boolean?,
    isLandscape: Boolean,
): Color {
    if ((!isModernStyle && !isAudioFluidActive) || !hasAmbientColor || (lyricsBgArgb == null)) return fallback
    if (isLandscape && (landscapeIsDarkAmbient != null)) {
        return resolveUnifiedMonochromeInk(landscapeIsDarkAmbient).first
    }
    return if (relativeLuminance(lyricsBgArgb) > PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD) {
        LIGHT_BG_PRIMARY_INK
    } else {
        Color.White
    }
}

private fun resolveLyricsSecondaryColor(
    fallback: Color,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    hasAmbientColor: Boolean,
    lyricsBgArgb: Int?,
    landscapeIsDarkAmbient: Boolean?,
    isLandscape: Boolean,
): Color {
    if ((!isModernStyle && !isAudioFluidActive) || !hasAmbientColor || (lyricsBgArgb == null)) return fallback
    if (isLandscape && (landscapeIsDarkAmbient != null)) {
        return resolveUnifiedMonochromeInk(landscapeIsDarkAmbient).second
    }
    val isLight = relativeLuminance(lyricsBgArgb) > PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD
    val primary = if (isLight) LIGHT_BG_PRIMARY_INK else Color.White
    return primary.copy(alpha = if (isLight) 0.72f else 0.76f)
}
