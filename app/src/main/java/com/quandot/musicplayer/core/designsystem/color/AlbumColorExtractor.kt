/** AlbumColorExtractor — Single-pass full-spectrum OKLab & 4-edge album color measurement engine. */
package com.quandot.musicplayer.core.designsystem.color

import android.graphics.Bitmap
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.scale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.AlbumArtRequest
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.common.AppDispatchers
import com.quandot.musicplayer.core.designsystem.components.isLandscapeAmbientDark
import com.quandot.musicplayer.core.designsystem.components.stabilizeEdgePaletteForLandscape

import com.quandot.musicplayer.core.model.Album
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme
import com.quandot.musicplayer.core.designsystem.theme.COBALT_DARK_COLOR_SCHEME
import com.quandot.musicplayer.core.designsystem.theme.COBALT_LIGHT_COLOR_SCHEME
import com.quandot.musicplayer.core.designsystem.theme.GOLD_DARK_COLOR_SCHEME
import com.quandot.musicplayer.core.designsystem.theme.GOLD_LIGHT_COLOR_SCHEME

// ═══ Constants ═══
private const val SAMPLE_SIZE_PX = 64
private const val MAX_SAMPLE_PIXELS = 4096
private const val KMEANS_CLUSTERS = 8
private const val KMEANS_ITERATIONS = 12
private const val FLUID_KMEANS_CLUSTERS = 6
private const val FLUID_KMEANS_ITERATIONS = 10
private const val FLUID_CLUSTER_LIGHTNESS_WEIGHT = 0.35f
private const val MIN_OPAQUE_ALPHA = 180
private const val ACHROMATIC_CHROMA_THRESHOLD = 0.025f
private const val SUBSTANTIAL_POPULATION_MIN = 0.025f
private const val TERTIARY_POPULATION_MIN = 0.020f
private const val DISTINCT_OKLAB_DISTANCE_MIN = 0.12f
private const val DISTINCT_HUE_DEG_MIN = 28f
private const val DISTINCT_LIGHTNESS_MIN = 0.20f
private const val DISTINCT_CHROMA_DIFF_MIN = 0.08f
private const val FLUID_PIXEL_MIN_CHROMA = 0.028f
private const val FLUID_PIXEL_WHITE_MIN_L = 0.92f
private const val FLUID_PIXEL_WHITE_MIN_CHROMA = 0.042f
private const val FLUID_COVER_MIN_CHROMATIC_RATIO = 0.005f
private const val FLUID_MIN_CHROMATIC_SAMPLE_GATE = 200
private const val FLUID_MIN_CHROMATIC_PIXELS = 4
private const val FLUID_CHROMATIC_POPULATION_MIN = 0.020f
private const val FLUID_DISTINCT_OKLAB_MIN = 0.055f
private const val FLUID_DISTINCT_CHROMA_MIN = 0.048f
private const val FLUID_DISTINCT_HUE_DEG_MIN = 20f
private const val FLUID_PAPER_WHITE_MIN_L = 0.90f
private const val FLUID_PAPER_WHITE_MAX_CHROMA = 0.038f
private const val FLUID_BG_CHROMA_BOOST = 1.20f
private const val FLUID_BLOB_CHROMA_BOOST = 1.48f
private const val FLUID_ACCENT_CHROMA_BOOST = 1.62f
private const val FLUID_LOW_CHROMA_ACCENT_BOOST = 1.80f
private const val FLUID_LOW_CHROMA_THRESHOLD = 0.08f

internal const val FLUID_BG_MIN_L = 0.09f
internal const val FLUID_BG_MAX_L = 0.17f
internal const val FLUID_STREAM_MIN_L = 0.28f
internal const val FLUID_STREAM_MAX_L = 0.45f
internal const val FLUID_ACCENT_MIN_L = 0.32f
internal const val FLUID_ACCENT_MAX_L = 0.47f

// ═══ Async Resolution ═══
private val paletteSingleFlightScope = CoroutineScope(SupervisorJob() + AppDispatchers.backgroundWorker)
private val inFlightPaletteExtractions = ConcurrentHashMap<String, Deferred<AlbumBackdropColorPalette>>()

internal fun shouldCacheResolvedAlbumPalette(
    hasValidBitmap: Boolean,
    isKnownMissing: Boolean,
): Boolean = hasValidBitmap || isKnownMissing

internal suspend fun resolveAndCacheAlbumColorPalette(
    artManager: AlbumArtManager,
    song: Song,
    cacheVersion: Long,
    colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
    monetFallback: MonetFallbackPaletteSpec? = null,
): AlbumBackdropColorPalette = resolveAndCacheAlbumColorPalette(
    artManager = artManager,
    request = song.toAlbumArtRequest(),
    cacheVersion = cacheVersion,
    colorTheme = colorTheme,
    monetFallback = monetFallback,
)

internal suspend fun resolveAndCacheAlbumColorPalette(
    artManager: AlbumArtManager,
    album: Album,
    cacheVersion: Long,
    colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
    monetFallback: MonetFallbackPaletteSpec? = null,
): AlbumBackdropColorPalette = resolveAndCacheAlbumColorPalette(
    artManager = artManager,
    request = album.toAlbumArtRequest(),
    cacheVersion = cacheVersion,
    colorTheme = colorTheme,
    monetFallback = monetFallback,
)

internal suspend fun resolveAndCacheAlbumColorPalette(
    artManager: AlbumArtManager,
    request: AlbumArtRequest,
    cacheVersion: Long,
    colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
    monetFallback: MonetFallbackPaletteSpec? = null,
): AlbumBackdropColorPalette {
    val key = buildAlbumColorKey(cacheVersion, request.albumKey, colorTheme, monetFallback?.signature ?: 0)
    AlbumColorPaletteCache.get(key)?.let { return it }
    if (artManager.isKnownMissing(request.albumKey)) {
        return AlbumColorExtractor.fromEmptyCover(colorTheme, monetFallback).also {
            AlbumColorPaletteCache.put(key, it)
        }
    }
    val created = paletteSingleFlightScope.async(start = CoroutineStart.LAZY) {
        val bitmap = (
            artManager.getFromL1(request.albumKey, ArtResolutionBucket.ULTRA_RES)?.bitmap
                ?: artManager.getFromL1(request.albumKey, ArtResolutionBucket.CARD)?.bitmap
                ?: artManager.getFromL1(request.albumKey, ArtResolutionBucket.THUMBNAIL)?.bitmap
                ?: artManager.getFromL1(request.albumKey, ArtResolutionBucket.HIGH_RES)?.bitmap
            )?.takeIf { !it.isRecycled }
            ?: artManager.loadBitmap(request, ArtResolutionBucket.THUMBNAIL)
        val hasValidBitmap = (bitmap != null) && !bitmap.isRecycled
        val extracted = if (hasValidBitmap) {
            AlbumColorExtractor.extractFromBitmap(bitmap, colorTheme)
        } else {
            AlbumColorExtractor.fromEmptyCover(colorTheme, monetFallback)
        }
        val shouldCache = shouldCacheResolvedAlbumPalette(
            hasValidBitmap = hasValidBitmap,
            isKnownMissing = artManager.isKnownMissing(request.albumKey),
        )
        if (shouldCache) {
            AlbumColorPaletteCache.put(key, extracted)
        }
        extracted
    }
    val active = inFlightPaletteExtractions.putIfAbsent(key, created) ?: created
    if (active === created) {
        created.invokeOnCompletion { inFlightPaletteExtractions.remove(key, created) }
        created.start()
    } else {
        created.cancel()
    }
    return active.await()
}

internal fun resolveAndCacheAlbumColorPaletteFromBitmap(
    albumKey: String,
    bitmap: Bitmap?,
    isKnownMissing: Boolean,
    cacheVersion: Long,
    colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
    monetFallback: MonetFallbackPaletteSpec? = null,
): AlbumBackdropColorPalette {
    val key = buildAlbumColorKey(cacheVersion, albumKey, colorTheme, monetFallback?.signature ?: 0)
    AlbumColorPaletteCache.get(key)?.let { return it }
    val hasValidBitmap = (bitmap != null) && !bitmap.isRecycled
    val extracted = if (hasValidBitmap) {
        AlbumColorExtractor.extractFromBitmap(bitmap, colorTheme)
    } else {
        AlbumColorExtractor.fromEmptyCover(colorTheme, monetFallback)
    }
    if (shouldCacheResolvedAlbumPalette(hasValidBitmap = hasValidBitmap, isKnownMissing = isKnownMissing)) {
        AlbumColorPaletteCache.put(key, extracted)
    }
    return extracted
}

// ═══ Single-Pass Full-Spectrum Extractor ═══

internal object AlbumColorExtractor {

    fun fromEmptyCover(
        colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
        monetFallback: MonetFallbackPaletteSpec? = null,
    ): AlbumBackdropColorPalette {
        val isCobalt = colorTheme == AppColorTheme.COBALT
        val edges = ArtworkEdgeColorSampler.fromEmptyCover(
            colorTheme = colorTheme,
            monetEmptyBgArgb = if (colorTheme == AppColorTheme.MONET) monetFallback?.emptyBgArgb else null,
        )
        val darkAmbient = isLandscapeAmbientDark(edges)
        val stabilized = stabilizeEdgePaletteForLandscape(edges, darkAmbient)
        val unifiedLab = argbToOkLabColor(edges.unifiedArgb)
        val fluid = buildThemeEmptyFluidSet(colorTheme, monetFallback?.darkScheme)
        val monet = buildThemeEmptyMonetBundle(colorTheme, edges.unifiedArgb, monetFallback)
        val swatch = AlbumColorSwatch(
            okLab = unifiedLab,
            argb = edges.unifiedArgb,
            population = 1f,
            chroma = sqrt((unifiedLab.a * unifiedLab.a) + (unifiedLab.b * unifiedLab.b)),
            lightness = unifiedLab.l,
        )
        return AlbumBackdropColorPalette(
            edges = edges,
            landscapeIsDarkAmbient = darkAmbient,
            landscapeEdges = stabilized,
            fluid = fluid,
            monet = monet,
            dominantArgb = edges.unifiedArgb,
            primaryColorArgb = edges.unifiedArgb,
            secondaryColorArgb = null,
            tertiaryColorArgb = null,
            accentColorArgb = edges.topLeftArgb,
            shadowColorArgb = if (isCobalt) edges.bottomRightArgb else edges.topLeftArgb,
            highlightColorArgb = if (isCobalt) edges.topLeftArgb else edges.bottomRightArgb,
            isAchromatic = swatch.chroma < ACHROMATIC_CHROMA_THRESHOLD,
            swatches = listOf(swatch),
        )
    }

    fun extractFromBitmap(
        bitmap: Bitmap,
        colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
    ): AlbumBackdropColorPalette {
        if (bitmap.isRecycled || (bitmap.width <= 0) || (bitmap.height <= 0)) {
            return fromEmptyCover(colorTheme)
        }
        var softwareCopy: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val readable = if (bitmap.config == Bitmap.Config.HARDWARE) {
                (bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return fromEmptyCover(colorTheme)).also {
                    softwareCopy = it
                }
            } else {
                bitmap
            }
            val sampleBitmap = if ((readable.width > SAMPLE_SIZE_PX) || (readable.height > SAMPLE_SIZE_PX)) {
                val scale = SAMPLE_SIZE_PX.toFloat() / max(readable.width, readable.height).toFloat()
                val dstW = (readable.width * scale).roundToInt().coerceAtLeast(1)
                val dstH = (readable.height * scale).roundToInt().coerceAtLeast(1)
                readable.scale(dstW, dstH).also {
                    if (it !== readable) scaled = it
                }
            } else {
                readable
            }
            val w = sampleBitmap.width
            val h = sampleBitmap.height
            val pixels = IntArray(w * h)
            sampleBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            extractFromPixels(pixels, w, h, colorTheme)
        } catch (_: Throwable) {
            fromEmptyCover(colorTheme)
        } finally {
            scaled?.let { if (!it.isRecycled) it.recycle() }
            softwareCopy?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    fun extractFromPixels(
        pixels: IntArray,
        colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
    ): AlbumBackdropColorPalette {
        if (pixels.isEmpty()) return fromEmptyCover(colorTheme)
        val side = sqrt(pixels.size.toDouble()).toInt().coerceAtLeast(1)
        val width = if ((side * side) == pixels.size) side else pixels.size
        val height = if ((side * side) == pixels.size) side else 1
        return extractFromPixels(pixels, width, height, colorTheme)
    }

    fun extractFromPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
    ): AlbumBackdropColorPalette {
        if (pixels.isEmpty() || (width <= 0) || (height <= 0)) {
            return fromEmptyCover(colorTheme)
        }

        val edges = ArtworkEdgeColorSampler.extractFourEdgeColorsFromPixels(pixels, width, height)
            ?: ArtworkEdgeColorSampler.fromEmptyCover(colorTheme)
        val darkAmbient = isLandscapeAmbientDark(edges)
        val landscapeEdges = stabilizeEdgePaletteForLandscape(edges, darkAmbient)

        val swatches = clusterPixelsInOkLab(pixels)
        if (swatches.isEmpty()) return fromEmptyCover(colorTheme)

        val substantial = swatches.filter { it.population >= SUBSTANTIAL_POPULATION_MIN }.ifEmpty { swatches }
        val maxChroma = substantial.maxOf { it.chroma }
        val isAchromatic = maxChroma < ACHROMATIC_CHROMA_THRESHOLD

        val dominant = swatches.first()
        val shadow = substantial.minBy { it.lightness }
        val highlight = substantial.maxBy { it.lightness }

        val primary = if (isAchromatic) {
            dominant
        } else {
            substantial.maxBy { swatch ->
                swatch.population * (0.55f + (min(swatch.chroma, 0.25f) * 2.4f))
            }
        }

        val secondary = selectDistinctSwatch(
            candidates = substantial,
            existing = listOf(primary),
            isAchromatic = isAchromatic,
        )

        val tertiaryPool = swatches.filter { it.population >= TERTIARY_POPULATION_MIN }.ifEmpty { substantial }
        val tertiary = if (secondary != null) {
            selectDistinctSwatch(
                candidates = tertiaryPool,
                existing = listOf(primary, secondary),
                isAchromatic = isAchromatic,
            )
        } else {
            null
        }

        val accent = selectAccentSwatch(
            candidates = substantial,
            dominant = dominant,
            shadow = shadow,
            highlight = highlight,
            isAchromatic = isAchromatic,
        )

        val fluid = buildTrueFluidColorSet(
            pixels = pixels,
            edges = edges,
            dominant = dominant,
            shadow = shadow,
            swatches = swatches,
        )
        val centerSample = ArtworkCenterColorSampler.sampleCenterFromPixels(
            pixels = pixels,
            width = width,
            height = height,
            edgePalette = edges,
        )
        val monet = generateMonetSchemeBundle(
            seedArgb = centerSample.seedArgb,
            forceMonochrome = centerSample.isMonochrome,
        )

        return AlbumBackdropColorPalette(
            edges = edges,
            landscapeIsDarkAmbient = darkAmbient,
            landscapeEdges = landscapeEdges,
            fluid = fluid,
            monet = monet,
            dominantArgb = dominant.argb,
            primaryColorArgb = primary.argb,
            secondaryColorArgb = secondary?.argb,
            tertiaryColorArgb = tertiary?.argb,
            accentColorArgb = accent.argb,
            shadowColorArgb = shadow.argb,
            highlightColorArgb = highlight.argb,
            isAchromatic = isAchromatic,
            swatches = swatches,
        )
    }

    // ═══ Full-Spectrum OKLab K-Means++ ═══

    private fun clusterPixelsInOkLab(pixels: IntArray): List<AlbumColorSwatch> {
        val rawStride = (pixels.size / MAX_SAMPLE_PIXELS).coerceAtLeast(1)
        val stride = if ((rawStride > 1) && ((rawStride % 2) == 0)) rawStride - 1 else rawStride
        val capacity = min(pixels.size, MAX_SAMPLE_PIXELS)
        val sampleL = FloatArray(capacity)
        val sampleA = FloatArray(capacity)
        val sampleB = FloatArray(capacity)
        var sampleCount = 0
        val tmpLab = FloatArray(3)

        var idx = 0
        while ((idx < pixels.size) && (sampleCount < capacity)) {
            val argb = pixels[idx]
            if (((argb ushr 24) and 0xFF) >= MIN_OPAQUE_ALPHA) {
                argbToOkLab(argb, tmpLab)
                sampleL[sampleCount] = tmpLab[0]
                sampleA[sampleCount] = tmpLab[1]
                sampleB[sampleCount] = tmpLab[2]
                sampleCount++
            }
            idx += stride
        }
        if (sampleCount == 0) return emptyList()

        val k = min(KMEANS_CLUSTERS, sampleCount)
        val centL = FloatArray(k)
        val centA = FloatArray(k)
        val centB = FloatArray(k)
        val counts = IntArray(k)

        val firstIdx = findMedianSeedIndex(sampleL, sampleA, sampleB, sampleCount)
        centL[0] = sampleL[firstIdx]
        centA[0] = sampleA[firstIdx]
        centB[0] = sampleB[firstIdx]

        val minDistSq = FloatArray(sampleCount) { Float.MAX_VALUE }
        var actualK = 1
        for (c in 1 until k) {
            var farthestIdx = -1
            var farthestDist = 1e-6f
            for (i in 0 until sampleCount) {
                val dl = sampleL[i] - centL[c - 1]
                val da = sampleA[i] - centA[c - 1]
                val db = sampleB[i] - centB[c - 1]
                val d = (dl * dl) + (da * da) + (db * db)
                if (d < minDistSq[i]) minDistSq[i] = d
                if (minDistSq[i] > farthestDist) {
                    farthestDist = minDistSq[i]
                    farthestIdx = i
                }
            }
            if (farthestIdx < 0) break
            centL[c] = sampleL[farthestIdx]
            centA[c] = sampleA[farthestIdx]
            centB[c] = sampleB[farthestIdx]
            actualK++
        }

        val sumL = FloatArray(actualK)
        val sumA = FloatArray(actualK)
        val sumB = FloatArray(actualK)
        repeat(KMEANS_ITERATIONS) {
            sumL.fill(0f)
            sumA.fill(0f)
            sumB.fill(0f)
            counts.fill(0)
            for (i in 0 until sampleCount) {
                var bestCluster = 0
                var bestDist = Float.MAX_VALUE
                for (c in 0 until actualK) {
                    val dl = sampleL[i] - centL[c]
                    val da = sampleA[i] - centA[c]
                    val db = sampleB[i] - centB[c]
                    val d = (dl * dl) + (da * da) + (db * db)
                    if (d < bestDist) {
                        bestDist = d
                        bestCluster = c
                    }
                }
                sumL[bestCluster] += sampleL[i]
                sumA[bestCluster] += sampleA[i]
                sumB[bestCluster] += sampleB[i]
                counts[bestCluster]++
            }
            for (c in 0 until actualK) {
                val cnt = counts[c]
                if (cnt > 0) {
                    centL[c] = sumL[c] / cnt
                    centA[c] = sumA[c] / cnt
                    centB[c] = sumB[c] / cnt
                }
            }
        }

        val rawSwatches = ArrayList<AlbumColorSwatch>(actualK)
        for (c in 0 until actualK) {
            val cnt = counts[c]
            if (cnt == 0) continue
            val lab = clampOkLabToSrgb(OkLabColor(centL[c], centA[c], centB[c]))
            val chroma = sqrt((lab.a * lab.a) + (lab.b * lab.b))
            rawSwatches.add(
                AlbumColorSwatch(
                    okLab = lab,
                    argb = okLabToArgb(lab),
                    population = cnt.toFloat() / sampleCount.toFloat(),
                    chroma = chroma,
                    lightness = lab.l,
                ),
            )
        }
        return rawSwatches.sortedByDescending { it.population }
    }

    private fun findMedianSeedIndex(
        sampleL: FloatArray,
        sampleA: FloatArray,
        sampleB: FloatArray,
        count: Int,
    ): Int {
        var meanL = 0f
        var meanA = 0f
        var meanB = 0f
        for (i in 0 until count) {
            meanL += sampleL[i]
            meanA += sampleA[i]
            meanB += sampleB[i]
        }
        meanL /= count
        meanA /= count
        meanB /= count
        var bestIdx = 0
        var bestDist = Float.MAX_VALUE
        for (i in 0 until count) {
            val dl = sampleL[i] - meanL
            val da = sampleA[i] - meanA
            val db = sampleB[i] - meanB
            val d = (dl * dl) + (da * da) + (db * db)
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    // ═══ Role Selection & True-Color Fluid Projection ═══

    private fun selectDistinctSwatch(
        candidates: List<AlbumColorSwatch>,
        existing: List<AlbumColorSwatch>,
        isAchromatic: Boolean,
    ): AlbumColorSwatch? {
        var best: AlbumColorSwatch? = null
        var bestScore = -1f
        for (candidate in candidates) {
            if (existing.any { it === candidate }) continue
            val minOkDist = existing.minOf { okLabDistance(candidate.okLab, it.okLab) }
            if (minOkDist < DISTINCT_OKLAB_DISTANCE_MIN) continue
            val passesSeparation = existing.all { ref ->
                isPerceptuallyDistinct(candidate, ref, isAchromatic)
            }
            if (!passesSeparation) continue
            val score = (minOkDist * 0.55f) + (candidate.population * 0.30f) + (candidate.chroma * 0.35f)
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best
    }

    private fun isPerceptuallyDistinct(
        a: AlbumColorSwatch,
        b: AlbumColorSwatch,
        isAchromatic: Boolean,
    ): Boolean {
        val lightnessDiff = abs(a.lightness - b.lightness)
        if (lightnessDiff >= DISTINCT_LIGHTNESS_MIN) return true
        if (isAchromatic) return false
        val chromaDiff = abs(a.chroma - b.chroma)
        if (chromaDiff >= DISTINCT_CHROMA_DIFF_MIN) return true
        if ((a.chroma >= 0.03f) && (b.chroma >= 0.03f)) {
            val hA = okLabHueDeg(a.okLab)
            val hB = okLabHueDeg(b.okLab)
            return circularHueDistanceDeg(hA, hB) >= DISTINCT_HUE_DEG_MIN
        }
        return okLabDistance(a.okLab, b.okLab) >= 0.18f
    }

    private fun selectAccentSwatch(
        candidates: List<AlbumColorSwatch>,
        dominant: AlbumColorSwatch,
        shadow: AlbumColorSwatch,
        highlight: AlbumColorSwatch,
        isAchromatic: Boolean,
    ): AlbumColorSwatch {
        if (isAchromatic) {
            val shadowDist = abs(shadow.lightness - dominant.lightness)
            val highlightDist = abs(highlight.lightness - dominant.lightness)
            return if (highlightDist >= shadowDist) highlight else shadow
        }
        val distinct = candidates.filter { okLabDistance(it.okLab, dominant.okLab) >= 0.08f }
        val pool = distinct.ifEmpty { candidates }
        return pool.maxBy { swatch ->
            swatch.chroma * (0.65f + min(swatch.population, 0.35f))
        }
    }

    private fun buildTrueFluidColorSet(
        pixels: IntArray,
        edges: ArtworkEdgePalette,
        dominant: AlbumColorSwatch,
        shadow: AlbumColorSwatch,
        swatches: List<AlbumColorSwatch>,
    ): FluidColorSet {
        val chromaticSwatches = clusterChromaticPixelsForFluid(pixels)
        if (chromaticSwatches.isEmpty()) {
            return buildObsidianPearlFluidSet()
        }

        val chromaticPool = chromaticSwatches
            .filter { it.population >= FLUID_CHROMATIC_POPULATION_MIN }
            .ifEmpty { chromaticSwatches }
        val rankedChromatic = chromaticPool.sortedByDescending { fluidSalienceScore(it) }

        val fluidPrimarySwatch = rankedChromatic.first()
        val fluidSecondarySwatch = pickDistinctFluidSwatch(
            candidates = rankedChromatic,
            excluded = listOf(fluidPrimarySwatch),
            preferVivid = false,
        )
        val fluidAccentSwatch = pickDistinctFluidSwatch(
            candidates = rankedChromatic,
            excluded = listOfNotNull(fluidPrimarySwatch, fluidSecondarySwatch),
            preferVivid = true,
        ) ?: fluidSecondarySwatch ?: fluidPrimarySwatch

        val darkAlbumBg = swatches
            .filter { (it.lightness <= 0.34f) && (it.population >= 0.08f) }
            .maxByOrNull { it.population }
        val rawBg = when {
            darkAlbumBg != null -> {
                val unifiedLab = argbToOkLabColor(edges.unifiedArgb)
                if (unifiedLab.l <= 0.38f) {
                    lerpOkLab(darkAlbumBg.okLab, unifiedLab, 0.30f)
                } else {
                    darkAlbumBg.okLab
                }
            }
            !isWhitePaperSwatch(dominant) && (dominant.lightness <= 0.45f) -> {
                OkLabColor(
                    l = dominant.okLab.l.coerceIn(FLUID_BG_MIN_L, FLUID_BG_MAX_L),
                    a = dominant.okLab.a * 0.55f,
                    b = dominant.okLab.b * 0.55f,
                )
            }
            else -> {
                OkLabColor(
                    l = 0.11f,
                    a = fluidPrimarySwatch.okLab.a * 0.42f,
                    b = fluidPrimarySwatch.okLab.b * 0.42f,
                )
            }
        }

        val rawPrimary = fluidPrimarySwatch.okLab
        val rawSecondary = fluidSecondarySwatch?.okLab
            ?: OkLabColor(
                l = (rawPrimary.l - 0.08f).coerceIn(FLUID_STREAM_MIN_L, FLUID_STREAM_MAX_L),
                a = rawPrimary.a * 0.85f,
                b = rawPrimary.b * 0.85f,
            )
        val rawAccent = when {
            (fluidAccentSwatch === fluidPrimarySwatch) && (fluidSecondarySwatch == null) -> {
                OkLabColor(
                    l = (rawPrimary.l + 0.08f).coerceIn(FLUID_ACCENT_MIN_L, FLUID_ACCENT_MAX_L),
                    a = rawPrimary.a,
                    b = rawPrimary.b,
                )
            }
            fluidAccentSwatch === fluidSecondarySwatch -> {
                OkLabColor(
                    l = (fluidSecondarySwatch.okLab.l + 0.05f).coerceIn(FLUID_ACCENT_MIN_L, FLUID_ACCENT_MAX_L),
                    a = fluidSecondarySwatch.okLab.a,
                    b = fluidSecondarySwatch.okLab.b,
                )
            }
            else -> fluidAccentSwatch.okLab
        }
        val rawTertiary = pickDistinctFluidSwatch(
            candidates = rankedChromatic,
            excluded = listOfNotNull(fluidPrimarySwatch, fluidSecondarySwatch, fluidAccentSwatch),
            preferVivid = false,
        )?.okLab ?: shadow.okLab.takeIf { !isWhitePaperSwatch(shadow) && (it.l <= 0.45f) }?.let {
            lerpOkLab(rawSecondary, it, 0.35f)
        } ?: rawAccent

        val accentBoost = if (fluidAccentSwatch.chroma < FLUID_LOW_CHROMA_THRESHOLD) {
            FLUID_LOW_CHROMA_ACCENT_BOOST
        } else {
            FLUID_ACCENT_CHROMA_BOOST
        }

        return FluidColorSet(
            bg = clampOkLabToSrgb(preserveChroma(rawBg, FLUID_BG_CHROMA_BOOST), FLUID_BG_MIN_L, FLUID_BG_MAX_L),
            primary = clampOkLabToSrgb(preserveChroma(rawPrimary, FLUID_BLOB_CHROMA_BOOST), FLUID_STREAM_MIN_L, FLUID_STREAM_MAX_L),
            secondary = clampOkLabToSrgb(preserveChroma(rawSecondary, FLUID_BLOB_CHROMA_BOOST), FLUID_STREAM_MIN_L, FLUID_STREAM_MAX_L),
            tertiary = clampOkLabToSrgb(preserveChroma(rawTertiary, FLUID_BLOB_CHROMA_BOOST), FLUID_STREAM_MIN_L, FLUID_STREAM_MAX_L),
            accent = clampOkLabToSrgb(preserveChroma(rawAccent, accentBoost), FLUID_ACCENT_MIN_L, FLUID_ACCENT_MAX_L),
        )
    }

    private fun clusterChromaticPixelsForFluid(pixels: IntArray): List<AlbumColorSwatch> {
        val rawStride = (pixels.size / MAX_SAMPLE_PIXELS).coerceAtLeast(1)
        val stride = if ((rawStride > 1) && ((rawStride % 2) == 0)) rawStride - 1 else rawStride
        val capacity = min(pixels.size, MAX_SAMPLE_PIXELS)
        val chromaL = FloatArray(capacity)
        val chromaA = FloatArray(capacity)
        val chromaB = FloatArray(capacity)
        val tmpLab = FloatArray(3)
        var opaqueCount = 0
        var chromaticCount = 0
        var bestSeedIdx = 0
        var bestSeedScore = -1f

        var idx = 0
        while ((idx < pixels.size) && (opaqueCount < capacity)) {
            val argb = pixels[idx]
            idx += stride
            if (((argb ushr 24) and 0xFF) < MIN_OPAQUE_ALPHA) continue
            opaqueCount++
            argbToOkLab(argb, tmpLab)
            val l = tmpLab[0]
            val a = tmpLab[1]
            val b = tmpLab[2]
            val chroma = sqrt((a * a) + (b * b))
            if (!isChromaticFluidPixel(l, chroma)) continue
            chromaL[chromaticCount] = l
            chromaA[chromaticCount] = a
            chromaB[chromaticCount] = b
            val seedScore = chroma * (1f - (abs(l - 0.52f) * 0.4f))
            if (seedScore > bestSeedScore) {
                bestSeedScore = seedScore
                bestSeedIdx = chromaticCount
            }
            chromaticCount++
        }

        val minChromaticCount = if (opaqueCount >= FLUID_MIN_CHROMATIC_SAMPLE_GATE) {
            max(FLUID_MIN_CHROMATIC_PIXELS, (opaqueCount * FLUID_COVER_MIN_CHROMATIC_RATIO).roundToInt())
        } else {
            1
        }
        if ((chromaticCount == 0) || (chromaticCount < minChromaticCount)) {
            return emptyList()
        }

        val k = min(FLUID_KMEANS_CLUSTERS, chromaticCount)
        val centL = FloatArray(k)
        val centA = FloatArray(k)
        val centB = FloatArray(k)
        val counts = IntArray(k)
        centL[0] = chromaL[bestSeedIdx]
        centA[0] = chromaA[bestSeedIdx]
        centB[0] = chromaB[bestSeedIdx]

        val minDistSq = FloatArray(chromaticCount) { Float.MAX_VALUE }
        var actualK = 1
        for (c in 1 until k) {
            var farthestIdx = -1
            var farthestDist = 1e-6f
            for (i in 0 until chromaticCount) {
                val d = weightedChromaticDistSq(
                    l1 = chromaL[i],
                    a1 = chromaA[i],
                    b1 = chromaB[i],
                    l2 = centL[c - 1],
                    a2 = centA[c - 1],
                    b2 = centB[c - 1],
                )
                if (d < minDistSq[i]) minDistSq[i] = d
                if (minDistSq[i] > farthestDist) {
                    farthestDist = minDistSq[i]
                    farthestIdx = i
                }
            }
            if (farthestIdx < 0) break
            centL[c] = chromaL[farthestIdx]
            centA[c] = chromaA[farthestIdx]
            centB[c] = chromaB[farthestIdx]
            actualK++
        }

        val sumL = FloatArray(actualK)
        val sumA = FloatArray(actualK)
        val sumB = FloatArray(actualK)
        repeat(FLUID_KMEANS_ITERATIONS) {
            sumL.fill(0f)
            sumA.fill(0f)
            sumB.fill(0f)
            counts.fill(0)
            for (i in 0 until chromaticCount) {
                var bestCluster = 0
                var bestDist = Float.MAX_VALUE
                for (c in 0 until actualK) {
                    val d = weightedChromaticDistSq(
                        l1 = chromaL[i],
                        a1 = chromaA[i],
                        b1 = chromaB[i],
                        l2 = centL[c],
                        a2 = centA[c],
                        b2 = centB[c],
                    )
                    if (d < bestDist) {
                        bestDist = d
                        bestCluster = c
                    }
                }
                sumL[bestCluster] += chromaL[i]
                sumA[bestCluster] += chromaA[i]
                sumB[bestCluster] += chromaB[i]
                counts[bestCluster]++
            }
            for (c in 0 until actualK) {
                val cnt = counts[c]
                if (cnt > 0) {
                    centL[c] = sumL[c] / cnt
                    centA[c] = sumA[c] / cnt
                    centB[c] = sumB[c] / cnt
                }
            }
        }

        val result = ArrayList<AlbumColorSwatch>(actualK)
        for (c in 0 until actualK) {
            val cnt = counts[c]
            if (cnt == 0) continue
            val lab = clampOkLabToSrgb(OkLabColor(centL[c], centA[c], centB[c]))
            val chroma = sqrt((lab.a * lab.a) + (lab.b * lab.b))
            result.add(
                AlbumColorSwatch(
                    okLab = lab,
                    argb = okLabToArgb(lab),
                    population = cnt.toFloat() / chromaticCount.toFloat(),
                    chroma = chroma,
                    lightness = lab.l,
                ),
            )
        }
        return result.sortedByDescending { it.population }
    }

    private fun isChromaticFluidPixel(l: Float, chroma: Float): Boolean {
        if (chroma < FLUID_PIXEL_MIN_CHROMA) return false
        return !((l >= FLUID_PIXEL_WHITE_MIN_L) && (chroma < FLUID_PIXEL_WHITE_MIN_CHROMA))
    }

    private fun weightedChromaticDistSq(
        l1: Float,
        a1: Float,
        b1: Float,
        l2: Float,
        a2: Float,
        b2: Float,
    ): Float {
        val dl = (l1 - l2) * FLUID_CLUSTER_LIGHTNESS_WEIGHT
        val da = a1 - a2
        val db = b1 - b2
        return (dl * dl) + (da * da) + (db * db)
    }

    private fun fluidSalienceScore(swatch: AlbumColorSwatch): Float =
        swatch.population * (0.45f + (min(swatch.chroma, 0.28f) * 3.6f))

    private fun pickDistinctFluidSwatch(
        candidates: List<AlbumColorSwatch>,
        excluded: List<AlbumColorSwatch>,
        preferVivid: Boolean,
    ): AlbumColorSwatch? {
        val hueDistinct = selectFluidCandidate(
            candidates = candidates,
            excluded = excluded,
            preferVivid = preferVivid,
            requireHueSeparation = true,
        )
        if (hueDistinct != null) return hueDistinct
        return selectFluidCandidate(
            candidates = candidates,
            excluded = excluded,
            preferVivid = preferVivid,
            requireHueSeparation = false,
        )
    }

    private fun selectFluidCandidate(
        candidates: List<AlbumColorSwatch>,
        excluded: List<AlbumColorSwatch>,
        preferVivid: Boolean,
        requireHueSeparation: Boolean,
    ): AlbumColorSwatch? {
        var best: AlbumColorSwatch? = null
        var bestScore = -1f
        for (candidate in candidates) {
            if (excluded.any { it === candidate }) continue
            val minOkDist = excluded.minOf { okLabDistance(candidate.okLab, it.okLab) }
            val minChromaDist = excluded.minOf { ref ->
                val da = candidate.okLab.a - ref.okLab.a
                val db = candidate.okLab.b - ref.okLab.b
                sqrt((da * da) + (db * db))
            }
            val candidateHue = okLabHueDeg(candidate.okLab)
            val minHueSep = excluded.minOf { ref -> circularHueDistanceDeg(candidateHue, okLabHueDeg(ref.okLab)) }
            val passesGate = if (requireHueSeparation) {
                (minChromaDist >= FLUID_DISTINCT_CHROMA_MIN) && (minHueSep >= FLUID_DISTINCT_HUE_DEG_MIN)
            } else {
                minOkDist >= FLUID_DISTINCT_OKLAB_MIN
            }
            if (!passesGate) continue
            val baseSalience = fluidSalienceScore(candidate)
            val separationGain = if (requireHueSeparation) {
                0.35f + min(minHueSep / 55f, 1.35f) + min(minChromaDist / 0.14f, 0.90f)
            } else {
                0.40f + min(minOkDist * 3.0f, 1.20f)
            }
            val vividWeight = if (preferVivid) (0.75f + (candidate.chroma * 3.8f)) else 1f
            val score = baseSalience * separationGain * vividWeight
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best
    }

    private fun buildThemeEmptyMonetBundle(
        colorTheme: AppColorTheme,
        seedArgb: Int,
        monetFallback: MonetFallbackPaletteSpec? = null,
    ): MonetSchemeBundle {
        if (colorTheme == AppColorTheme.MONET) {
            if (monetFallback != null) {
                val primarySeed = monetFallback.activeScheme.primary.toArgb()
                val seedHct = hctFromArgb(primarySeed)
                val isMono = seedHct.chroma < MONET_MONOCHROME_CHROMA_THRESHOLD
                return MonetSchemeBundle(
                    seedArgb = primarySeed,
                    isMonochrome = isMono,
                    primaryPalette = MonetTonalPalette.fromHueAndChroma(
                        hue = seedHct.hue,
                        chroma = if (isMono) 0.0 else max(36.0, seedHct.chroma),
                    ),
                    darkScheme = monetFallback.darkScheme,
                    lightScheme = monetFallback.lightScheme,
                    secondaryPalette = MonetTonalPalette.fromHueAndChroma(
                        hue = seedHct.hue,
                        chroma = if (isMono) 0.0 else 16.0,
                    ),
                )
            }
            return generateMonetSchemeBundle(0xFF6750A4.toInt())
        }
        val isCobalt = colorTheme == AppColorTheme.COBALT
        val primaryHue = if (isCobalt) 220.0 else 45.0
        return MonetSchemeBundle(
            seedArgb = seedArgb,
            isMonochrome = false,
            primaryPalette = MonetTonalPalette.fromHueAndChroma(
                hue = primaryHue,
                chroma = 36.0,
            ),
            darkScheme = if (isCobalt) COBALT_DARK_COLOR_SCHEME else GOLD_DARK_COLOR_SCHEME,
            lightScheme = if (isCobalt) COBALT_LIGHT_COLOR_SCHEME else GOLD_LIGHT_COLOR_SCHEME,
            secondaryPalette = MonetTonalPalette.fromHueAndChroma(
                hue = primaryHue,
                chroma = 16.0,
            ),
        )
    }

    private fun buildThemeEmptyFluidSet(
        colorTheme: AppColorTheme,
        monetDarkScheme: ColorScheme? = null,
    ): FluidColorSet {
        val scheme = when (colorTheme) {
            AppColorTheme.COBALT -> COBALT_DARK_COLOR_SCHEME
            AppColorTheme.GOLD -> GOLD_DARK_COLOR_SCHEME
            AppColorTheme.MONET -> monetDarkScheme ?: generateMonetSchemeBundle(0xFF6750A4.toInt()).darkScheme
        }
        val baseBg = argbToOkLabColor(scheme.surfaceContainerLowest.toArgb())
        val basePrimary = argbToOkLabColor(scheme.primary.toArgb())
        val baseSecondary = argbToOkLabColor(scheme.secondary.toArgb())
        val baseAccent = argbToOkLabColor(scheme.tertiary.toArgb())
        return FluidColorSet(
            bg = clampOkLabToSrgb(
                OkLabColor(baseBg.l.coerceIn(FLUID_BG_MIN_L, FLUID_BG_MAX_L), basePrimary.a * 0.35f, basePrimary.b * 0.35f),
                FLUID_BG_MIN_L,
                FLUID_BG_MAX_L,
            ),
            primary = clampOkLabToSrgb(preserveChroma(basePrimary, 1.35f), FLUID_STREAM_MIN_L, FLUID_STREAM_MAX_L),
            secondary = clampOkLabToSrgb(preserveChroma(baseSecondary, 1.30f), FLUID_STREAM_MIN_L, FLUID_STREAM_MAX_L),
            tertiary = clampOkLabToSrgb(preserveChroma(baseAccent, 1.30f), FLUID_STREAM_MIN_L, FLUID_STREAM_MAX_L),
            accent = clampOkLabToSrgb(preserveChroma(baseAccent, 1.50f), FLUID_ACCENT_MIN_L, FLUID_ACCENT_MAX_L),
        )
    }

    private fun isWhitePaperSwatch(swatch: AlbumColorSwatch): Boolean =
        (swatch.lightness >= FLUID_PAPER_WHITE_MIN_L) && (swatch.chroma <= FLUID_PAPER_WHITE_MAX_CHROMA)

    private fun buildObsidianPearlFluidSet(): FluidColorSet = FluidColorSet(
        bg = clampOkLabToSrgb(OkLabColor(0.09f, 0f, 0f), FLUID_BG_MIN_L, FLUID_BG_MAX_L),
        primary = clampOkLabToSrgb(OkLabColor(0.36f, 0f, 0f), FLUID_STREAM_MIN_L, FLUID_STREAM_MAX_L),
        secondary = clampOkLabToSrgb(OkLabColor(0.27f, 0f, 0f), FLUID_STREAM_MIN_L, FLUID_STREAM_MAX_L),
        tertiary = clampOkLabToSrgb(OkLabColor(0.32f, 0f, 0f), FLUID_STREAM_MIN_L, FLUID_STREAM_MAX_L),
        accent = clampOkLabToSrgb(OkLabColor(0.48f, 0f, 0f), FLUID_ACCENT_MIN_L, FLUID_ACCENT_MAX_L),
    )

    private fun preserveChroma(color: OkLabColor, multiplier: Float): OkLabColor {
        val chroma = sqrt((color.a * color.a) + (color.b * color.b))
        if (chroma < ACHROMATIC_CHROMA_THRESHOLD) return OkLabColor(color.l, 0f, 0f)
        return OkLabColor(color.l, color.a * multiplier, color.b * multiplier)
    }

    private fun okLabHueDeg(color: OkLabColor): Float =
        ((((atan2(color.b.toDouble(), color.a.toDouble()) * 180.0) / PI) + 360.0) % 360.0).toFloat()
}
