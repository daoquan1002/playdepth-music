/**
 * NowPlayingPalette — Backdrop bitmap baking, palette generation, and artwork color caching engine.
 *
 * @remarks
 * Pre-renders the 5-pass Modern portrait ambient backdrop into a low-res offscreen bitmap so sheet
 * expansion and seekbar scrubs blit a single bilinear texture. Calculates contrast-safe landscape accent
 * colors and maintains an LRU cache of extracted artwork edge palettes.
 *
 * @see ArtworkEdgePalette
 * @see MaterialYouColorEngine
 * @see com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSheet
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.common.PerfTrace
import com.quandot.musicplayer.core.designsystem.theme.ArtworkEdgeColorSampler
import com.quandot.musicplayer.core.designsystem.theme.ArtworkEdgePalette
import com.quandot.musicplayer.core.designsystem.theme.MaterialYouColorEngine
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Song

// ═══ Backdrop Rendering Constants ═══
internal const val AMBIENT_LUMINANCE_THRESHOLD: Double = 0.45
internal const val LANDSCAPE_VERT_WASH_ALPHA: Float = 0.40f
internal const val LANDSCAPE_VERT_TOP_STOP: Float = 0.36f
internal const val LANDSCAPE_VERT_BOTTOM_STOP: Float = 0.64f
private const val LANDSCAPE_DARK_MAX_EDGE_LUM: Double = 0.19
private const val LANDSCAPE_LIGHT_MIN_EDGE_LUM: Double = 0.38
private const val PORTRAIT_BACKDROP_WIDTH_PX: Int = 270
private const val PORTRAIT_BACKDROP_HEIGHT_PX: Int = 600

// ═══ Models & Data Classes ═══

internal enum class PortraitCenterSlot {
    COVER,
    LYRICS,
    QUEUE
}

@Immutable
internal data class ModernArtworkColors(
    val edges: ArtworkEdgePalette?,
    val seedArgb: Int?,
    val landscapeIsDarkAmbient: Boolean? = null,
    val landscapeEdges: ArtworkEdgePalette? = null,
)

@Immutable
internal data class NowPlayingPalette(
    val primaryContentColor: Color,
    val secondaryContentColor: Color,
    val accentColor: Color,
    val onAccentColor: Color,
    val inactiveTrackColor: Color,
    val chipContainerColor: Color,
    val chipContentColor: Color,
    val activePillContainerColor: Color,
)

@Immutable
internal data class PortraitBackdropKey(
    val edgePalette: ArtworkEdgePalette,
    val coverTopFraction: Float,
    val coverBottomFraction: Float,
)

// ═══ Cache Engine ═══

internal object ModernArtworkColorCache {
    private const val MAX_ENTRIES = 160
    private val map = object : LinkedHashMap<String, ModernArtworkColors>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ModernArtworkColors>?): Boolean =
            size > MAX_ENTRIES
    }

    fun get(key: String): ModernArtworkColors? = synchronized(map) { map[key] }

    fun put(key: String, value: ModernArtworkColors) {
        synchronized(map) { map[key] = value }
    }

    fun clearCache() {
        synchronized(map) { map.clear() }
    }
}

/**
 * Bounded LRU cache of pre-baked 270x600 Modern portrait backdrops so reopening the sheet or
 * skipping back/forth hits memory immediately without re-running software gradient passes.
 */
internal object PortraitBackdropBitmapCache {
    private const val MAX_ENTRIES = 12
    private val map = object : LinkedHashMap<PortraitBackdropKey, ImageBitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PortraitBackdropKey, ImageBitmap>?): Boolean =
            size > MAX_ENTRIES
    }

    fun get(key: PortraitBackdropKey): ImageBitmap? = synchronized(map) { map[key] }

    fun put(key: PortraitBackdropKey, value: ImageBitmap) {
        synchronized(map) { map[key] = value }
    }

    fun clearCache() {
        synchronized(map) { map.clear() }
    }
}

internal suspend fun getOrBakePortraitBackdropBitmap(key: PortraitBackdropKey): ImageBitmap {
    PortraitBackdropBitmapCache.get(key)?.let { return it }
    val baked = withContext(AppDispatchers.backgroundWorker) {
        bakeModernPortraitBackdropBitmap(
            edgePalette = key.edgePalette,
            coverTopFraction = key.coverTopFraction,
            coverBottomFraction = key.coverBottomFraction,
        )
    }
    PortraitBackdropBitmapCache.put(key, baked)
    return baked
}

internal fun buildModernColorKey(cacheVersion: Long, albumKey: String): String =
    "${cacheVersion}_$albumKey"

internal fun buildModernColorKey(cacheVersion: Long, albumKey: String, isDarkTheme: Boolean): String =
    "${cacheVersion}_${if (isDarkTheme) "d" else "l"}_$albumKey"

internal fun createEmptyModernArtworkColors(isDarkTheme: Boolean = true): ModernArtworkColors {
    val emptyEdges = ArtworkEdgeColorSampler.fromEmptyCover(isDarkTheme)
    val emptyDark = isLandscapeAmbientDark(emptyEdges)
    return ModernArtworkColors(
        edges = emptyEdges,
        seedArgb = MaterialYouColorEngine.extractEmptyCoverSeedArgb(),
        landscapeIsDarkAmbient = emptyDark,
        landscapeEdges = stabilizeEdgePaletteForLandscape(emptyEdges, emptyDark),
    )
}

internal suspend fun resolveAndCacheModernColors(
    artManager: AlbumArtManager,
    song: Song,
    cacheVersion: Long,
    isDarkTheme: Boolean = true,
): ModernArtworkColors {
    val request = song.toAlbumArtRequest()
    val key = buildModernColorKey(cacheVersion, request.albumKey, isDarkTheme)
    ModernArtworkColorCache.get(key)?.let { return it }
    val extracted = withContext(AppDispatchers.backgroundWorker) {
        val bitmap = artManager.loadBitmap(request, ArtResolutionBucket.THUMBNAIL)
        if (bitmap != null) {
            val edges = ArtworkEdgeColorSampler.extractFourEdgeColors(bitmap)
            val darkAmbient = edges?.let { isLandscapeAmbientDark(it) }
            ModernArtworkColors(
                edges = edges,
                seedArgb = MaterialYouColorEngine.extractSeedColorArgbCached(
                    cacheKey = "${cacheVersion}_${request.albumKey}",
                    bitmap = bitmap,
                ),
                landscapeIsDarkAmbient = darkAmbient,
                landscapeEdges = if ((edges != null) && (darkAmbient != null)) {
                    stabilizeEdgePaletteForLandscape(edges, darkAmbient)
                } else {
                    null
                },
            )
        } else {
            createEmptyModernArtworkColors(isDarkTheme)
        }
    }
    ModernArtworkColorCache.put(key, extracted)
    return extracted
}

// ═══ Backdrop Bitmap Baking & Color Calculations ═══

/**
 * Pre-renders the 5-pass Modern portrait ambient backdrop (1 vertical linear wash + 4 radial
 * corner glows) into a low-res offscreen bitmap.
 */
internal fun bakeModernPortraitBackdropBitmap(
    edgePalette: ArtworkEdgePalette,
    coverTopFraction: Float,
    coverBottomFraction: Float,
): ImageBitmap = PerfTrace.section("PD:UI:BakePortraitBackdrop") {
    val width = PORTRAIT_BACKDROP_WIDTH_PX.toFloat()
    val height = PORTRAIT_BACKDROP_HEIGHT_PX.toFloat()
    val cTop = coverTopFraction.coerceIn(0.05f, 0.35f)
    val cBot = coverBottomFraction.coerceIn(cTop + 0.18f, 0.85f)
    val cSpan = cBot - cTop
    val topHoldStop = (cTop + (cSpan * 0.16f)).coerceIn(0.06f, 0.45f)
    val midStop = (cTop + (cSpan * 0.50f)).coerceIn(topHoldStop + 0.05f, 0.75f)
    val bottomHoldStop = (cBot - (cSpan * 0.16f)).coerceIn(midStop + 0.05f, 0.92f)

    val bitmap = createBitmap(
        PORTRAIT_BACKDROP_WIDTH_PX,
        PORTRAIT_BACKDROP_HEIGHT_PX,
    )
    val canvas = AndroidCanvas(bitmap)
    val paint = Paint(Paint.DITHER_FLAG)

    paint.shader = LinearGradient(
        0f,
        0f,
        0f,
        height,
        intArrayOf(
            edgePalette.topArgb,
            edgePalette.topArgb,
            edgePalette.horizontalMidArgb,
            edgePalette.bottomArgb,
            edgePalette.bottomArgb,
        ),
        floatArrayOf(0f, topHoldStop, midStop, bottomHoldStop, 1f),
        Shader.TileMode.CLAMP,
    )
    canvas.drawRect(0f, 0f, width, height, paint)

    val cornerRadius = (width * 0.72f).coerceAtLeast(1f)
    val topAnchorY = height * (cTop + (cSpan * 0.06f))
    val bottomAnchorY = height * (cBot - (cSpan * 0.06f))

    fun drawCornerGlow(centerX: Float, centerY: Float, argb: Int) {
        val glowArgb = Color(argb).copy(alpha = 0.65f).toArgb()
        paint.shader = RadialGradient(
            centerX,
            centerY,
            cornerRadius,
            intArrayOf(glowArgb, 0x00000000),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, width, height, paint)
    }

    drawCornerGlow(0f, topAnchorY, edgePalette.topLeftArgb)
    drawCornerGlow(width, topAnchorY, edgePalette.topRightArgb)
    drawCornerGlow(0f, bottomAnchorY, edgePalette.bottomLeftArgb)
    drawCornerGlow(width, bottomAnchorY, edgePalette.bottomRightArgb)

    bitmap.asImageBitmap()
}

internal fun sampleLandscapeBackdropArgb(
    edges: ArtworkEdgePalette,
    xFraction: Float,
    yFraction: Float,
): Int {
    val horizBase = when {
        xFraction <= 0.42f -> ColorUtils.blendARGB(
            edges.leftArgb,
            edges.unifiedArgb,
            (xFraction / 0.42f).coerceIn(0f, 1f),
        )
        xFraction <= 0.72f -> ColorUtils.blendARGB(
            edges.unifiedArgb,
            edges.rightArgb,
            ((xFraction - 0.42f) / 0.30f).coerceIn(0f, 1f),
        )
        else -> edges.rightArgb
    }
    val vertOverlayAlpha = when {
        yFraction < LANDSCAPE_VERT_TOP_STOP ->
            ((LANDSCAPE_VERT_TOP_STOP - yFraction) / LANDSCAPE_VERT_TOP_STOP).coerceIn(0f, 1f) * LANDSCAPE_VERT_WASH_ALPHA
        yFraction > LANDSCAPE_VERT_BOTTOM_STOP ->
            ((yFraction - LANDSCAPE_VERT_BOTTOM_STOP) / (1f - LANDSCAPE_VERT_BOTTOM_STOP)).coerceIn(0f, 1f) * LANDSCAPE_VERT_WASH_ALPHA
        else -> 0f
    }
    val blended = if (vertOverlayAlpha > 0.001f) {
        val overlayColor = if (yFraction < LANDSCAPE_VERT_TOP_STOP) edges.topArgb else edges.bottomArgb
        ColorUtils.blendARGB(horizBase, overlayColor, vertOverlayAlpha)
    } else {
        horizBase
    }
    return blended or (0xFF shl 24)
}

/**
 * Determines unified light/dark monochrome ink polarity across the landscape canvas.
 */
internal fun isLandscapeAmbientDark(edges: ArtworkEdgePalette): Boolean {
    val leftLum = ColorUtils.calculateLuminance(edges.leftArgb or (0xFF shl 24))
    val unifiedLum = ColorUtils.calculateLuminance(edges.unifiedArgb or (0xFF shl 24))
    val rightLum = ColorUtils.calculateLuminance(edges.rightArgb or (0xFF shl 24))
    val topLum = ColorUtils.calculateLuminance(edges.topArgb or (0xFF shl 24))
    val bottomLum = ColorUtils.calculateLuminance(edges.bottomArgb or (0xFF shl 24))
    val weightedLum =
        (unifiedLum * 0.35) +
            (leftLum * 0.25) +
            (rightLum * 0.25) +
            (topLum * 0.075) +
            (bottomLum * 0.075)
    return weightedLum <= AMBIENT_LUMINANCE_THRESHOLD
}

private fun clampEdgeArgbForInk(argb: Int, isDarkAmbient: Boolean): Int {
    val opaque = argb or (0xFF shl 24)
    val lum = ColorUtils.calculateLuminance(opaque)
    if (isDarkAmbient) {
        if (lum <= LANDSCAPE_DARK_MAX_EDGE_LUM) return opaque
        var low = 0f
        var high = 1f
        repeat(10) {
            val mid = (low + high) * 0.5f
            val candidate = ColorUtils.blendARGB(opaque, android.graphics.Color.BLACK, mid) or (0xFF shl 24)
            if (ColorUtils.calculateLuminance(candidate) > LANDSCAPE_DARK_MAX_EDGE_LUM) {
                low = mid
            } else {
                high = mid
            }
        }
        return ColorUtils.blendARGB(opaque, android.graphics.Color.BLACK, high) or (0xFF shl 24)
    } else {
        if (lum >= LANDSCAPE_LIGHT_MIN_EDGE_LUM) return opaque
        val lightTarget = 0xFFF5F5F7.toInt()
        var low = 0f
        var high = 1f
        repeat(10) {
            val mid = (low + high) * 0.5f
            val candidate = ColorUtils.blendARGB(opaque, lightTarget, mid) or (0xFF shl 24)
            if (ColorUtils.calculateLuminance(candidate) < LANDSCAPE_LIGHT_MIN_EDGE_LUM) {
                low = mid
            } else {
                high = mid
            }
        }
        return ColorUtils.blendARGB(opaque, lightTarget, high) or (0xFF shl 24)
    }
}

internal fun stabilizeEdgePaletteForLandscape(
    edges: ArtworkEdgePalette,
    isDarkAmbient: Boolean,
): ArtworkEdgePalette = ArtworkEdgePalette(
    topArgb = clampEdgeArgbForInk(edges.topArgb, isDarkAmbient),
    bottomArgb = clampEdgeArgbForInk(edges.bottomArgb, isDarkAmbient),
    leftArgb = clampEdgeArgbForInk(edges.leftArgb, isDarkAmbient),
    rightArgb = clampEdgeArgbForInk(edges.rightArgb, isDarkAmbient),
    topLeftArgb = clampEdgeArgbForInk(edges.topLeftArgb, isDarkAmbient),
    topRightArgb = clampEdgeArgbForInk(edges.topRightArgb, isDarkAmbient),
    bottomLeftArgb = clampEdgeArgbForInk(edges.bottomLeftArgb, isDarkAmbient),
    bottomRightArgb = clampEdgeArgbForInk(edges.bottomRightArgb, isDarkAmbient),
    horizontalMidArgb = clampEdgeArgbForInk(edges.horizontalMidArgb, isDarkAmbient),
    unifiedArgb = clampEdgeArgbForInk(edges.unifiedArgb, isDarkAmbient),
)

internal fun resolveUnifiedMonochromeInk(isDarkAmbient: Boolean): Pair<Color, Color> {
    val primaryInk = if (isDarkAmbient) Color.White else Color(0xFF141416)
    val secondaryInk = primaryInk.copy(alpha = if (isDarkAmbient) 0.80f else 0.76f)
    return primaryInk to secondaryInk
}

internal fun resolveLandscapeSafeAccent(
    rawAccent: Color,
    primaryInk: Color,
    isDarkAmbient: Boolean,
    controlsBgArgb: Int,
): Color {
    val opaqueBg = controlsBgArgb or (0xFF shl 24)
    val rowOverlayAlpha = if (isDarkAmbient) 41 else 31
    val activeRowBg = ColorUtils.compositeColors(
        ColorUtils.setAlphaComponent(primaryInk.toArgb(), rowOverlayAlpha),
        opaqueBg,
    ) or (0xFF shl 24)
    val accentArgb = rawAccent.toArgb() or (0xFF shl 24)
    val accentLum = ColorUtils.calculateLuminance(accentArgb)
    val polarityMatches = if (isDarkAmbient) accentLum > 0.35 else accentLum < 0.30
    val minContrast = minOf(
        ColorUtils.calculateContrast(accentArgb, opaqueBg),
        ColorUtils.calculateContrast(accentArgb, activeRowBg),
    )
    return if (polarityMatches && (minContrast >= 4.2)) rawAccent else primaryInk
}
