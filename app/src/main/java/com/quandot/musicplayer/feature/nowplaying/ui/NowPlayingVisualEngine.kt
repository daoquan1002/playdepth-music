/** NowPlayingVisualEngine — Direct ambient backdrop baking, synchronized track visuals, and neighbor prefetch. */
package com.quandot.musicplayer.feature.nowplaying.ui

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.Player
import kotlin.math.abs
import kotlin.math.min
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
import com.quandot.musicplayer.core.designsystem.color.MONET_MIN_ACCENT_CONTRAST
import com.quandot.musicplayer.core.designsystem.color.MONET_MIN_TEXT_CONTRAST
import com.quandot.musicplayer.core.designsystem.color.MonetFallbackPaletteSpec
import com.quandot.musicplayer.core.designsystem.color.MonetSchemeBundle
import com.quandot.musicplayer.core.designsystem.color.MonetTonalPalette
import com.quandot.musicplayer.core.designsystem.color.blendArgbOver
import com.quandot.musicplayer.core.designsystem.color.buildAlbumColorKey
import com.quandot.musicplayer.core.designsystem.color.contrastRatio
import com.quandot.musicplayer.core.designsystem.color.generateMonetSchemeBundle
import com.quandot.musicplayer.core.designsystem.color.hctFromArgb
import com.quandot.musicplayer.core.designsystem.color.relativeLuminance
import com.quandot.musicplayer.core.designsystem.color.resolveAndCacheAlbumColorPalette
import com.quandot.musicplayer.core.designsystem.color.resolveAndCacheAlbumColorPaletteFromBitmap
import com.quandot.musicplayer.core.designsystem.color.resolveContrastSafeAccent
import com.quandot.musicplayer.core.designsystem.color.resolveContrastSafeActivePillContainer
import com.quandot.musicplayer.core.designsystem.color.resolveContrastSafeChipColors
import com.quandot.musicplayer.core.designsystem.color.resolveContrastSafeOnAccent
import com.quandot.musicplayer.core.designsystem.components.EmptyCoverRasterCache
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtCacheVersion
import com.quandot.musicplayer.core.designsystem.components.LocalAlbumArtManager
import com.quandot.musicplayer.core.designsystem.components.MiniPlayerColorPalette
import com.quandot.musicplayer.core.designsystem.components.NowPlayingPalette
import com.quandot.musicplayer.core.designsystem.components.PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD
import com.quandot.musicplayer.core.designsystem.components.PortraitBackdropBitmapCache
import com.quandot.musicplayer.core.designsystem.components.PortraitBackdropKey
import com.quandot.musicplayer.core.designsystem.components.defaultMiniPlayerColorPalette
import com.quandot.musicplayer.core.designsystem.components.getOrBakePortraitBackdropBitmap
import com.quandot.musicplayer.core.designsystem.components.resolveEmptyCoverDrawableRes
import com.quandot.musicplayer.core.designsystem.components.resolveUnifiedMonochromeInk
import com.quandot.musicplayer.core.designsystem.components.sampleLandscapeBackdropArgb

import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.LocalAmoledMode
import com.quandot.musicplayer.core.designsystem.theme.LocalAppColorTheme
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

private const val COVER_FRACTION_QUANTIZE_STEPS = 200f
private const val COVER_BOUNDS_JITTER_EPSILON = 0.002f
private const val MINI_PROGRESS_MIN_BG_CONTRAST = 1.22
private const val MINI_CLASSIC_AMOLED_FILL_ALPHA = 0.50f
private val LIGHT_BG_PRIMARY_INK = Color(0xFF141416)
private val DEFAULT_FULL_PROGRESS_STATE: State<Float> = mutableFloatStateOf(1f)

// ═══ State & Models ═══

@Immutable
internal data class PortraitCoverBounds(
    val topFraction: Float,
    val bottomFraction: Float,
)

@Immutable
data class NowPlayingSharedMiniThemeSnapshot(
    val configKey: String,
    val miniColors: MiniPlayerColorPalette,
)

@Stable
class NowPlayingSharedColorBridge {
    var snapshot by mutableStateOf<NowPlayingSharedMiniThemeSnapshot?>(null)
        private set

    fun publishIfChanged(next: NowPlayingSharedMiniThemeSnapshot) {
        if (snapshot != next) {
            snapshot = next
        }
    }
}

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
    val lyricsAccentColor: Color = palette.accentColor,
    val bakedPortraitBackdrop: ImageBitmap? = null,
    val modalColorScheme: ColorScheme? = null,
    val fromEdgePalette: ArtworkEdgePalette? = null,
    val fromBakedPortraitBackdrop: ImageBitmap? = null,
    val fromArtBitmap: ImageBitmap? = null,
    val toArtBitmap: ImageBitmap? = null,
    val fadeProgressState: State<Float> = DEFAULT_FULL_PROGRESS_STATE,
    val isVisualCrossfading: Boolean = false,
    val useSynchronizedArt: Boolean = false,
    val miniThemeKey: String = "",
    val miniPlayerColors: MiniPlayerColorPalette? = null,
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

internal fun shouldBypassFadeForTrackChange(
    prevAlbumKey: String?,
    nextAlbumKey: String,
    animationsEnabled: Boolean,
    isScreenVisible: Boolean,
    isMotionTransitioning: Boolean,
): Boolean {
    if (!animationsEnabled || !isScreenVisible || isMotionTransitioning) return true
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
            return@LaunchedEffect
        }
        if (!isSheetActive) return@LaunchedEffect

        val request = latestRequest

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
            )
        }

        val prevBundle = transitionPair?.to
        val bypassFade = shouldBypassFadeForTrackChange(
            prevAlbumKey = prevBundle?.albumKey,
            nextAlbumKey = resolvedBundle.albumKey,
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
            val topLum = relativeLuminance(topEdgeArgb)
            val isTopLight = landscapeIsDarkAmbient?.let { !it }
                ?: (topLum > PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD)
            val isTopDark = !isTopLight
            val topInk = if (isTopLight) LIGHT_BG_PRIMARY_INK else Color.White
            val topSecondaryAlpha = when {
                isTopLight -> 0.72f
                topLum > 0.16 -> 0.86f
                else -> 0.76f
            }
            val topScheme = monetBundle?.let {
                if (isTopLight) it.lightScheme else it.darkScheme
            } ?: resolveModernAccentScheme(topInk, colorTheme, monetFallback)
            val topSecondaryPalette = monetBundle?.secondaryPalette ?: run {
                val secHct = hctFromArgb(topScheme.secondary.toArgb())
                MonetTonalPalette.fromHueAndChroma(secHct.hue, secHct.chroma)
            }
            val (topBtnContainer, topBtnContent) = resolveContrastSafeChipColors(
                containerPalette = topSecondaryPalette,
                bgArgb = topEdgeArgb,
                isDarkPolarity = isTopDark,
                preferredContainer = topScheme.secondaryContainer,
                preferredContent = topScheme.onSecondaryContainer,
                preferredAlpha = 0.78f,
            )
            palette.copy(
                primaryContentColor = topInk,
                secondaryContentColor = topInk.copy(alpha = topSecondaryAlpha),
                topBarButtonContainerColor = topBtnContainer,
                topBarButtonContentColor = topBtnContent,
            )
        }
    }

    val hudMonetScheme = remember(
        monetBundle,
        amoledMode,
    ) {
        monetBundle?.let { applyAmoledOverrides(it.darkScheme, darkTheme = true, amoledMode = amoledMode) }
    }
    val darkHudFallbackScheme = remember(
        isDarkTheme,
        colorScheme,
        colorTheme,
        monetFallback,
        amoledMode,
    ) {
        if (isDarkTheme) {
            colorScheme
        } else {
            val baseDark = resolveModernAccentScheme(
                primaryInk = Color.White,
                colorTheme = colorTheme,
                monetFallback = monetFallback,
            )
            applyAmoledOverrides(baseDark, darkTheme = true, amoledMode = amoledMode)
        }
    }
    val darkHudClassicPalette = remember(
        isDarkTheme,
        classicPalette,
        hudMonetScheme,
        darkHudFallbackScheme,
        monetBundle,
    ) {
        if (isDarkTheme && (hudMonetScheme == null)) {
            classicPalette
        } else {
            buildColorSchemeNowPlayingPalette(
                colorScheme = darkHudFallbackScheme,
                isDarkMonochrome = monetBundle?.isMonochrome == true,
            )
        }
    }

    val landscapeHudColors = remember(
        isLandscape,
        isModernStyle,
        isAudioFluidActive,
        hasAmbientColor,
        darkHudFallbackScheme,
        darkHudClassicPalette,
        hudMonetScheme,
        monetBundle,
        renderCaps,
    ) {
        resolveHudColors(
            isLandscape = isLandscape,
            isModernStyle = isModernStyle,
            isAudioFluidActive = isAudioFluidActive,
            hasAmbientColor = hasAmbientColor,
            isDarkTheme = true,
            fallbackScheme = darkHudFallbackScheme,
            classicPalette = darkHudClassicPalette,
            monetScheme = hudMonetScheme,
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
    val lyricsAccentColor = remember(
        palette,
        colorTheme,
        monetBundle,
        monetFallback,
        isModernStyle,
        isAudioFluidActive,
        hasAmbientColor,
        lyricsBgArgb,
        isLandscape,
    ) {
        resolveLyricsAccentColor(
            fallback = palette.accentColor,
            colorTheme = colorTheme,
            monet = monetBundle,
            monetFallback = monetFallback,
            isModernStyle = isModernStyle,
            isAudioFluidActive = isAudioFluidActive,
            hasAmbientColor = hasAmbientColor,
            lyricsBgArgb = lyricsBgArgb,
            isLandscape = isLandscape,
        )
    }

    val fromArtBitmap = committedFrom?.artBitmap
    val toArtBitmap = committedTo?.artBitmap
    val isCrossfading = effectivePair?.isCrossfading == true
    val activeVisualSongColorKey = committedTo?.songColorKey ?: songColorKey
    val miniThemeKey = buildNowPlayingMiniThemeKey(
        songColorKey = activeVisualSongColorKey,
        isModernStyle = isModernStyle,
        isAudioFluidActive = isAudioFluidActive,
        isLandscape = isLandscape,
        isDarkTheme = isDarkTheme,
        amoledMode = amoledMode,
    )
    val useAmbientMiniSurface = (isModernStyle || isAudioFluidActive) && hasAmbientColor && (controlsBgArgb != null)
    val miniPlayerColors = remember(
        useAmbientMiniSurface,
        controlsBgArgb,
        palette,
        classicScheme,
        classicPalette,
        isDarkTheme,
        amoledMode,
    ) {
        resolveMiniPlayerColorPaletteFromResolved(
            useAmbientSurface = useAmbientMiniSurface,
            controlsBgArgb = controlsBgArgb,
            controlsPalette = palette,
            classicScheme = classicScheme,
            classicPalette = classicPalette,
            isDarkTheme = isDarkTheme,
            amoledMode = amoledMode,
        )
    }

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
        lyricsAccentColor,
        bakedPortraitBackdrop,
        modalColorScheme,
        fromEdgePalette,
        fromBakedPortraitBackdrop,
        fromArtBitmap,
        toArtBitmap,
        fadeProgressState,
        isCrossfading,
        miniThemeKey,
        miniPlayerColors,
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
            lyricsAccentColor = lyricsAccentColor,
            bakedPortraitBackdrop = bakedPortraitBackdrop,
            modalColorScheme = modalColorScheme,
            fromEdgePalette = fromEdgePalette,
            fromBakedPortraitBackdrop = fromBakedPortraitBackdrop,
            fromArtBitmap = fromArtBitmap,
            toArtBitmap = toArtBitmap,
            fadeProgressState = fadeProgressState,
            isVisualCrossfading = isCrossfading,
            useSynchronizedArt = true,
            miniThemeKey = miniThemeKey,
            miniPlayerColors = miniPlayerColors,
        )
    }
}

// ═══ Shared MiniPlayer Color Pipeline ═══

internal fun buildNowPlayingMiniThemeKey(
    songColorKey: String,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    isLandscape: Boolean,
    isDarkTheme: Boolean,
    amoledMode: Boolean,
): String =
    "$songColorKey|${if (isModernStyle) 1 else 0}|${if (isAudioFluidActive) 1 else 0}|" +
        "${if (isLandscape) 1 else 0}|${if (isDarkTheme) 1 else 0}|${if (amoledMode) 1 else 0}"

@Composable
internal fun rememberSharedNowPlayingMiniColors(
    song: Song?,
    isActive: Boolean,
    isModernStyle: Boolean,
    isAudioReactiveBg: Boolean,
    isLandscape: Boolean,
    sharedBridge: NowPlayingSharedColorBridge? = null,
): MiniPlayerColorPalette? {
    val appContext = LocalContext.current.applicationContext
    val artManager = LocalAlbumArtManager.current ?: remember(appContext) { AlbumArtManager.getInstance(appContext) }
    val artCacheVersion = LocalAlbumArtCacheVersion.current?.value ?: 0L
    val colorTheme = LocalAppColorTheme.current
    val isDarkTheme = LocalIsDarkTheme.current
    val amoledMode = LocalAmoledMode.current
    val hostColorScheme = MaterialTheme.colorScheme
    val monetFallback = rememberMonetFallbackSpec(colorTheme, isDarkTheme)
    val monetSignature = monetFallback?.signature ?: 0
    val isAudioFluidActive = isLandscape && isAudioReactiveBg

    val songArtRequest = remember(
        song?.id,
        song?.albumId,
        song?.album,
        song?.albumArtist,
        song?.artist,
        song?.contentUri,
        song?.albumArtUri,
        song?.path,
    ) {
        song?.toAlbumArtRequest()
    }
    val songColorKey = songArtRequest?.let {
        buildAlbumColorKey(artCacheVersion, it.albumKey, colorTheme, monetSignature)
    }
    val miniConfigKey = songColorKey?.let {
        buildNowPlayingMiniThemeKey(
            songColorKey = it,
            isModernStyle = isModernStyle,
            isAudioFluidActive = isAudioFluidActive,
            isLandscape = isLandscape,
            isDarkTheme = isDarkTheme,
            amoledMode = amoledMode,
        )
    }

    val bridgeSnapshot = if (miniConfigKey != null) {
        sharedBridge?.snapshot?.takeIf { it.configKey == miniConfigKey }
    } else {
        null
    }
    val syncSnapshot = bridgeSnapshot ?: remember(
        miniConfigKey,
        songColorKey,
        songArtRequest,
        artManager,
        isModernStyle,
        isAudioFluidActive,
        isLandscape,
        isDarkTheme,
        amoledMode,
        colorTheme,
        monetFallback,
        hostColorScheme,
    ) {
        if (miniConfigKey == null) {
            null
        } else {
            val cachedPalette = AlbumColorPaletteCache.get(songColorKey)
                ?: if (artManager.isKnownMissing(songArtRequest.albumKey)) {
                    AlbumColorExtractor.fromEmptyCover(colorTheme, monetFallback).also {
                        AlbumColorPaletteCache.put(songColorKey, it)
                    }
                } else {
                    null
                }
            cachedPalette?.let { palette ->
                NowPlayingSharedMiniThemeSnapshot(
                    configKey = miniConfigKey,
                    miniColors = resolveMiniPlayerColorPalette(
                        albumPalette = palette,
                        isModernStyle = isModernStyle,
                        isAudioFluidActive = isAudioFluidActive,
                        isLandscape = isLandscape,
                        isDarkTheme = isDarkTheme,
                        amoledMode = amoledMode,
                        colorTheme = colorTheme,
                        monetFallback = monetFallback,
                        hostColorScheme = hostColorScheme,
                    ),
                )
            }
        }
    }

    var asyncSnapshot by remember { mutableStateOf<NowPlayingSharedMiniThemeSnapshot?>(null) }
    val latestArtRequest by rememberUpdatedState(songArtRequest)
    val latestHostColorScheme by rememberUpdatedState(hostColorScheme)

    LaunchedEffect(
        miniConfigKey,
        isActive,
        artManager,
        artCacheVersion,
        colorTheme,
        monetSignature,
        isModernStyle,
        isAudioFluidActive,
        isLandscape,
        isDarkTheme,
        amoledMode,
        syncSnapshot,
    ) {
        val targetKey = miniConfigKey
        val targetRequest = latestArtRequest
        if ((targetKey == null) || (targetRequest == null)) {
            asyncSnapshot = null
            return@LaunchedEffect
        }
        if (syncSnapshot != null) {
            asyncSnapshot = syncSnapshot
            return@LaunchedEffect
        }
        if (!isActive) return@LaunchedEffect
        val albumPalette = resolveAndCacheAlbumColorPalette(
            artManager = artManager,
            request = targetRequest,
            cacheVersion = artCacheVersion,
            colorTheme = colorTheme,
            monetFallback = monetFallback,
        )
        val resolved = NowPlayingSharedMiniThemeSnapshot(
            configKey = targetKey,
            miniColors = resolveMiniPlayerColorPalette(
                albumPalette = albumPalette,
                isModernStyle = isModernStyle,
                isAudioFluidActive = isAudioFluidActive,
                isLandscape = isLandscape,
                isDarkTheme = isDarkTheme,
                amoledMode = amoledMode,
                colorTheme = colorTheme,
                monetFallback = monetFallback,
                hostColorScheme = latestHostColorScheme,
            ),
        )
        asyncSnapshot = resolved
        sharedBridge?.publishIfChanged(resolved)
    }

    if (song == null) return null
    return (syncSnapshot ?: asyncSnapshot)?.miniColors
}

internal fun resolveMiniPlayerColorPalette(
    albumPalette: AlbumBackdropColorPalette?,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    isLandscape: Boolean,
    isDarkTheme: Boolean,
    amoledMode: Boolean,
    colorTheme: AppColorTheme,
    monetFallback: MonetFallbackPaletteSpec?,
    hostColorScheme: ColorScheme,
): MiniPlayerColorPalette {
    if (albumPalette == null) {
        return defaultMiniPlayerColorPalette(hostColorScheme, isDarkTheme)
    }
    val monetBundle = albumPalette.monet
    val modalColorScheme = applyAmoledOverrides(
        baseScheme = if (isDarkTheme) monetBundle.darkScheme else monetBundle.lightScheme,
        darkTheme = isDarkTheme,
        amoledMode = amoledMode,
    )
    val classicPalette = buildColorSchemeNowPlayingPalette(
        colorScheme = modalColorScheme,
        isDarkMonochrome = monetBundle.isMonochrome && isDarkTheme,
        isDarkTheme = isDarkTheme,
        useSecondarySurface = !amoledMode,
        isAmoled = amoledMode,
    )
    val useAmbient = isModernStyle || isAudioFluidActive
    val edgePalette = if (isModernStyle) {
        if (isLandscape) albumPalette.landscapeEdges else albumPalette.edges
    } else {
        null
    }
    val controlsBgArgb = when {
        isAudioFluidActive -> albumPalette.fluid.bgArgb
        !isModernStyle -> null
        isLandscape -> sampleLandscapeBackdropArgb(edgePalette!!, xFraction = 0.72f, yFraction = 0.50f)
        else -> edgePalette!!.bottomArgb
    }
    val landscapeIsDarkAmbient = when {
        isAudioFluidActive -> true
        isLandscape -> albumPalette.landscapeIsDarkAmbient
        else -> null
    }
    val controlsPalette = resolveControlsPalette(
        classicPalette = classicPalette,
        colorTheme = colorTheme,
        monet = monetBundle,
        isModernStyle = isModernStyle,
        isAudioFluidActive = isAudioFluidActive,
        hasAmbientColor = useAmbient && (controlsBgArgb != null),
        controlsBgArgb = controlsBgArgb,
        landscapeIsDarkAmbient = landscapeIsDarkAmbient,
        isLandscape = isLandscape,
        monetFallback = monetFallback,
    )
    return resolveMiniPlayerColorPaletteFromResolved(
        useAmbientSurface = useAmbient && (controlsBgArgb != null),
        controlsBgArgb = controlsBgArgb,
        controlsPalette = controlsPalette,
        classicScheme = modalColorScheme,
        classicPalette = classicPalette,
        isDarkTheme = isDarkTheme,
        amoledMode = amoledMode,
    )
}

internal fun resolveMiniPlayerColorPaletteFromResolved(
    useAmbientSurface: Boolean,
    controlsBgArgb: Int?,
    controlsPalette: NowPlayingPalette,
    classicScheme: ColorScheme,
    classicPalette: NowPlayingPalette,
    isDarkTheme: Boolean,
    amoledMode: Boolean,
): MiniPlayerColorPalette {
    if (useAmbientSurface && (controlsBgArgb != null)) {
        val isLightBg = controlsPalette.primaryContentColor != Color.White
        val borderAlpha = if (isLightBg) 0.12f else 0.18f
        val fillAlpha = if (isLightBg) 0.20f else 0.26f
        val progressFill = resolveMiniPlayerProgressFillColor(
            cardBgArgb = controlsBgArgb,
            primaryInkArgb = controlsPalette.primaryContentColor.toArgb(),
            preferredFillColor = controlsPalette.accentColor.copy(alpha = fillAlpha),
            fallbackFillColor = controlsPalette.activePillContainerColor,
            fallbackContainerColor = controlsPalette.chipContainerColor,
            isLightBg = isLightBg,
        )
        return MiniPlayerColorPalette(
            cardBgColor = Color(controlsBgArgb),
            borderColor = controlsPalette.primaryContentColor.copy(alpha = borderAlpha),
            progressFillColor = progressFill,
            primaryInkColor = controlsPalette.primaryContentColor,
            secondaryInkColor = controlsPalette.secondaryContentColor,
            placeholderBgColor = controlsPalette.chipContainerColor,
            placeholderInkColor = controlsPalette.secondaryContentColor,
        )
    }

    if (amoledMode) {
        val cardBg = classicScheme.surfaceContainerHigh
        val primaryInk = classicScheme.onSurface
        val secondaryInk = classicScheme.onSurfaceVariant
        val preferredFill = (if (isDarkTheme) classicScheme.primaryContainer else classicScheme.primaryFixedDim)
            .copy(alpha = MINI_CLASSIC_AMOLED_FILL_ALPHA)
        val progressFill = resolveMiniPlayerProgressFillColor(
            cardBgArgb = cardBg.toArgb(),
            primaryInkArgb = primaryInk.toArgb(),
            preferredFillColor = preferredFill,
            fallbackFillColor = classicScheme.primary.copy(alpha = 0.24f),
            fallbackContainerColor = classicScheme.secondaryContainer.copy(alpha = 0.50f),
            isLightBg = !isDarkTheme,
        )
        return MiniPlayerColorPalette(
            cardBgColor = cardBg,
            borderColor = classicScheme.outlineVariant.copy(alpha = 0.55f),
            progressFillColor = progressFill,
            primaryInkColor = primaryInk,
            secondaryInkColor = secondaryInk,
            placeholderBgColor = classicScheme.surfaceContainerHighest,
            placeholderInkColor = secondaryInk.copy(alpha = 0.6f),
        )
    }

    val cardBg = classicScheme.secondaryContainer
    val primaryInk = classicPalette.primaryContentColor
    val secondaryInk = classicPalette.secondaryContentColor
    val progressFill = resolveMiniPlayerProgressFillColor(
        cardBgArgb = cardBg.toArgb(),
        primaryInkArgb = primaryInk.toArgb(),
        preferredFillColor = classicScheme.primary.copy(alpha = if (isDarkTheme) 0.24f else 0.18f),
        fallbackFillColor = classicScheme.primaryContainer.copy(alpha = 0.50f),
        fallbackContainerColor = classicPalette.chipContainerColor,
        isLightBg = !isDarkTheme,
    )
    return MiniPlayerColorPalette(
        cardBgColor = cardBg,
        borderColor = primaryInk.copy(alpha = if (isDarkTheme) 0.18f else 0.14f),
        progressFillColor = progressFill,
        primaryInkColor = primaryInk,
        secondaryInkColor = secondaryInk,
        placeholderBgColor = classicPalette.chipContainerColor,
        placeholderInkColor = secondaryInk.copy(alpha = 0.6f),
    )
}

internal fun resolveMiniPlayerProgressFillColor(
    cardBgArgb: Int,
    primaryInkArgb: Int,
    preferredFillColor: Color,
    fallbackFillColor: Color,
    fallbackContainerColor: Color,
    isLightBg: Boolean,
): Color {
    val bgContrast = contrastRatio(primaryInkArgb, cardBgArgb)
    val requiredInkContrast = if (bgContrast >= MONET_MIN_TEXT_CONTRAST) {
        MONET_MIN_TEXT_CONTRAST
    } else {
        (bgContrast - 0.15).coerceAtLeast(3.0)
    }
    val softPreferred = preferredFillColor.copy(
        alpha = (preferredFillColor.alpha * 0.72f).coerceIn(0.12f, 0.36f),
    )
    val candidates = if (isLightBg) {
        listOf(
            preferredFillColor,
            softPreferred,
            fallbackFillColor,
            fallbackContainerColor,
            Color.Black.copy(alpha = 0.09f),
            Color.Black.copy(alpha = 0.14f),
        )
    } else {
        listOf(
            preferredFillColor,
            softPreferred,
            fallbackFillColor,
            fallbackContainerColor,
            Color.Black.copy(alpha = 0.24f),
            Color.Black.copy(alpha = 0.32f),
            Color.White.copy(alpha = 0.16f),
        )
    }

    var bestColor = preferredFillColor
    var bestScore = -1.0
    for (candidate in candidates) {
        val composited = blendArgbOver(candidate.toArgb(), cardBgArgb)
        val sepRatio = contrastRatio(composited, cardBgArgb)
        val inkRatio = contrastRatio(primaryInkArgb, composited)
        if ((sepRatio >= MINI_PROGRESS_MIN_BG_CONTRAST) && (inkRatio >= requiredInkContrast)) {
            return candidate
        }
        val score = if (inkRatio >= requiredInkContrast) {
            10.0 + sepRatio
        } else {
            inkRatio + min(sepRatio, MINI_PROGRESS_MIN_BG_CONTRAST)
        }
        if (score > bestScore) {
            bestScore = score
            bestColor = candidate
        }
    }
    return bestColor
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
internal fun rememberMonetFallbackSpec(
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

@Suppress("UNUSED_PARAMETER")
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
    val candidateScheme = monetScheme ?: fallbackScheme
    val needsDarkConversion = relativeLuminance(candidateScheme.surfaceContainerHigh.toArgb()) > 0.25
    val activeScheme = if (needsDarkConversion) {
        generateMonetSchemeBundle(
            seedArgb = candidateScheme.primary.toArgb(),
            forceMonochrome = isMonochromeMonet,
        ).darkScheme
    } else {
        candidateScheme
    }
    val hudPalette = if ((monetScheme != null) || needsDarkConversion) {
        buildColorSchemeNowPlayingPalette(
            colorScheme = activeScheme,
            isDarkMonochrome = isMonochromeMonet,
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
            isLightSurface = false,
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
    val controlsLum = relativeLuminance(controlsBgArgb)
    val isLightBg = if (isLandscapeAmbient) {
        !landscapeIsDarkAmbient!!
    } else {
        controlsLum > PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD
    }
    val (primaryInk, secondaryInk) = if (isLandscapeAmbient) {
        resolveUnifiedMonochromeInk(landscapeIsDarkAmbient!!)
    } else {
        val ink = if (isLightBg) LIGHT_BG_PRIMARY_INK else Color.White
        val secondaryAlpha = when {
            isLightBg -> 0.72f
            controlsLum > 0.16 -> 0.86f
            else -> 0.76f
        }
        ink to ink.copy(alpha = secondaryAlpha)
    }

    val isDarkPolarity = !isLightBg
    val activeScheme = if (monet != null) {
        if (isDarkPolarity) monet.darkScheme else monet.lightScheme
    } else {
        resolveModernAccentScheme(primaryInk, colorTheme, monetFallback)
    }
    val primaryPalette = monet?.primaryPalette ?: run {
        val priHct = hctFromArgb(activeScheme.primary.toArgb())
        MonetTonalPalette.fromHueAndChroma(priHct.hue, priHct.chroma)
    }
    val secondaryPalette = monet?.secondaryPalette ?: run {
        val secHct = hctFromArgb(activeScheme.secondary.toArgb())
        MonetTonalPalette.fromHueAndChroma(secHct.hue, secHct.chroma)
    }
    val isMonochromePalette = monet?.isMonochrome ?: false

    val safeAccent = resolveContrastSafeAccent(
        primaryPalette = primaryPalette,
        isDarkPolarity = isDarkPolarity,
        isMonochrome = isMonochromePalette,
        bgArgb = controlsBgArgb,
    )
    val safeOnAccent = resolveContrastSafeOnAccent(
        palette = primaryPalette,
        containerColor = safeAccent,
        preferredOnContainer = activeScheme.onPrimary,
    )
    val (chipContainer, chipContent) = resolveContrastSafeChipColors(
        containerPalette = secondaryPalette,
        bgArgb = controlsBgArgb,
        isDarkPolarity = isDarkPolarity,
        preferredContainer = activeScheme.secondaryContainer,
        preferredContent = activeScheme.onSecondaryContainer,
        preferredAlpha = 0.72f,
    )
    val (topBarContainer, topBarContent) = resolveContrastSafeChipColors(
        containerPalette = secondaryPalette,
        bgArgb = controlsBgArgb,
        isDarkPolarity = isDarkPolarity,
        preferredContainer = activeScheme.secondaryContainer,
        preferredContent = activeScheme.onSecondaryContainer,
        preferredAlpha = 0.78f,
    )
    val isDarkMono = isMonochromePalette && isDarkPolarity
    val activePillContainer = resolveContrastSafeActivePillContainer(
        containerPalette = secondaryPalette,
        bgArgb = controlsBgArgb,
        safeAccent = safeAccent,
        isDarkPolarity = isDarkPolarity,
        preferredContainer = if (isDarkMono) activeScheme.secondaryContainer else activeScheme.primaryContainer,
        preferredAlpha = if (isDarkMono) 0.65f else 0.55f,
    )

    return NowPlayingPalette(
        primaryContentColor = primaryInk,
        secondaryContentColor = secondaryInk,
        accentColor = safeAccent,
        onAccentColor = safeOnAccent,
        inactiveTrackColor = primaryInk.copy(alpha = if (isLightBg) 0.22f else 0.26f),
        chipContainerColor = chipContainer,
        chipContentColor = chipContent,
        activePillContainerColor = activePillContainer,
        playButtonContainerColor = safeAccent,
        playButtonContentColor = safeOnAccent,
        seekbarActiveColor = safeAccent,
        topBarButtonContainerColor = topBarContainer,
        topBarButtonContentColor = topBarContent,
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

internal fun resolveLyricsAccentColor(
    fallback: Color,
    colorTheme: AppColorTheme,
    monet: MonetSchemeBundle?,
    monetFallback: MonetFallbackPaletteSpec?,
    isModernStyle: Boolean,
    isAudioFluidActive: Boolean,
    hasAmbientColor: Boolean,
    lyricsBgArgb: Int?,
    isLandscape: Boolean,
): Color {
    if ((!isModernStyle && !isAudioFluidActive) || !hasAmbientColor || (lyricsBgArgb == null) || isLandscape) {
        return fallback
    }
    if (contrastRatio(fallback.toArgb(), lyricsBgArgb) >= MONET_MIN_ACCENT_CONTRAST) {
        return fallback
    }
    val isLightBg = relativeLuminance(lyricsBgArgb) > PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD
    val primaryPalette = monet?.primaryPalette ?: run {
        val ink = if (isLightBg) LIGHT_BG_PRIMARY_INK else Color.White
        val scheme = resolveModernAccentScheme(ink, colorTheme, monetFallback)
        val priHct = hctFromArgb(scheme.primary.toArgb())
        MonetTonalPalette.fromHueAndChroma(priHct.hue, priHct.chroma)
    }
    return resolveContrastSafeAccent(
        primaryPalette = primaryPalette,
        isDarkPolarity = !isLightBg,
        isMonochrome = monet?.isMonochrome == true,
        bgArgb = lyricsBgArgb,
    )
}
