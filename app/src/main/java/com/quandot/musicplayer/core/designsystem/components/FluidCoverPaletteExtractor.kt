/**
 * FluidCoverPaletteExtractor — Cover art K-Means color extraction & OkLab lightness clamping.
 *
 * @remarks
 * Extracts 4 perceptual role colors (`bg`, `primary`, `secondary`, `accent`) from a downscaled
 * Coordinates are clamped in OkLab (`L <= 0.47f`) with sRGB gamut binary-search scaling so
 * white typography and lossless badges remain legible while keeping the liquid current vibrant.
 *
 * @see com.quandot.musicplayer.feature.nowplaying.ui.components.AudioFluidBackground
 * @see com.quandot.musicplayer.core.designsystem.theme.MaterialYouColorEngine
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.core.graphics.scale
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.withContext

// Internal modules
import com.quandot.musicplayer.core.artwork.AlbumArtManager
import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.toAlbumArtRequest
import com.quandot.musicplayer.core.common.AppDispatchers

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Song

// ═══ Constants ═══
private const val SAMPLE_TARGET_SIZE_PX = 64
private const val MAX_SAMPLE_PIXELS = 1024
private const val KMEANS_CLUSTERS = 4
private const val KMEANS_ITERATIONS = 8
private const val MIN_PIXEL_ALPHA = 180
private const val MONOCHROME_CHROMA_THRESHOLD = 0.03f
private const val FLUID_PALETTE_CACHE_MAX = 160

internal const val FLUID_BG_MIN_L = 0.09f
internal const val FLUID_BG_MAX_L = 0.17f
internal const val FLUID_BLOB_MIN_L = 0.28f
internal const val FLUID_BLOB_MAX_L = 0.45f
internal const val FLUID_ACCENT_MIN_L = 0.32f
internal const val FLUID_MAX_LIGHTNESS = 0.47f

private const val BG_CHROMA_BOOST = 1.20f
private const val BLOB_CHROMA_BOOST = 1.52f
private const val ACCENT_CHROMA_BOOST = 1.65f
private const val LOW_CHROMA_ACCENT_BOOST = 1.85f

// ═══ Models & Cache ═══

@Immutable
internal data class OkLabColor(
    val l: Float,
    val a: Float,
    val b: Float,
)

@Immutable
internal data class FluidColorSet(
    val bg: OkLabColor,
    val primary: OkLabColor,
    val secondary: OkLabColor,
    val accent: OkLabColor,
    val bgArgb: Int = okLabToArgb(bg),
    val primaryArgb: Int = okLabToArgb(primary),
    val secondaryArgb: Int = okLabToArgb(secondary),
    val accentArgb: Int = okLabToArgb(accent),
) {
    companion object {
        val DEFAULT = FluidColorSet(
            bg = clampFluidOkLab(OkLabColor(0.09f, -0.01f, -0.04f), FLUID_BG_MIN_L, FLUID_BG_MAX_L),
            primary = clampFluidOkLab(OkLabColor(0.38f, 0.08f, -0.14f), FLUID_BLOB_MIN_L, FLUID_BLOB_MAX_L),
            secondary = clampFluidOkLab(OkLabColor(0.34f, -0.09f, -0.08f), FLUID_BLOB_MIN_L, FLUID_BLOB_MAX_L),
            accent = clampFluidOkLab(OkLabColor(0.44f, 0.11f, -0.13f), FLUID_ACCENT_MIN_L, FLUID_MAX_LIGHTNESS),
        )
    }
}

internal object FluidPaletteCache {
    private val map = object : LinkedHashMap<String, FluidColorSet>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FluidColorSet>?): Boolean =
            size > FLUID_PALETTE_CACHE_MAX
    }

    fun get(key: String): FluidColorSet? = synchronized(map) { map[key] }

    fun put(key: String, value: FluidColorSet) {
        synchronized(map) { map[key] = value }
    }

    fun clearCache() {
        synchronized(map) { map.clear() }
    }
}

// ═══ Palette Resolution & Extraction ═══

internal suspend fun resolveAndCacheFluidPalette(
    artManager: AlbumArtManager,
    song: Song,
    cacheVersion: Long,
): FluidColorSet {
    val request = song.toAlbumArtRequest()
    val key = buildModernColorKey(cacheVersion, request.albumKey)
    FluidPaletteCache.get(key)?.let { return it }
    if (artManager.isKnownMissing(request.albumKey)) {
        return FluidColorSet.DEFAULT.also { FluidPaletteCache.put(key, it) }
    }
    val extracted = withContext(AppDispatchers.backgroundWorker) {
        val bitmap = artManager.loadBitmap(request, ArtResolutionBucket.THUMBNAIL)
        if (bitmap != null) {
            FluidCoverPaletteExtractor.extractFromBitmap(bitmap)
        } else {
            FluidColorSet.DEFAULT
        }
    }
    FluidPaletteCache.put(key, extracted)
    return extracted
}

internal object FluidCoverPaletteExtractor {

    fun extractFromBitmap(bitmap: Bitmap): FluidColorSet {
        if ((bitmap.width <= 0) || (bitmap.height <= 0)) return FluidColorSet.DEFAULT

        val softwareBitmap = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return FluidColorSet.DEFAULT
        } else {
            bitmap
        }

        val needsScale = (softwareBitmap.width > SAMPLE_TARGET_SIZE_PX) ||
            (softwareBitmap.height > SAMPLE_TARGET_SIZE_PX)
        val sampledBitmap = if (needsScale) {
            val scale = SAMPLE_TARGET_SIZE_PX.toFloat() / maxOf(softwareBitmap.width, softwareBitmap.height)
            val dstW = (softwareBitmap.width * scale).roundToInt().coerceAtLeast(1)
            val dstH = (softwareBitmap.height * scale).roundToInt().coerceAtLeast(1)
            softwareBitmap.scale(dstW, dstH)
        } else {
            softwareBitmap
        }

        return try {
            val w = sampledBitmap.width
            val h = sampledBitmap.height
            val pixels = IntArray(w * h)
            sampledBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            extractFromPixels(pixels)
        } finally {
            if (sampledBitmap !== softwareBitmap) {
                sampledBitmap.recycle()
            }
            if (softwareBitmap !== bitmap) {
                softwareBitmap.recycle()
            }
        }
    }

    fun extractFromPixels(pixels: IntArray): FluidColorSet {
        if (pixels.isEmpty()) return FluidColorSet.DEFAULT

        val stride = (pixels.size / MAX_SAMPLE_PIXELS).coerceAtLeast(1)
        val sampleL = FloatArray(MAX_SAMPLE_PIXELS)
        val sampleA = FloatArray(MAX_SAMPLE_PIXELS)
        val sampleB = FloatArray(MAX_SAMPLE_PIXELS)
        var sampleCount = 0
        val tmpLab = FloatArray(3)

        var idx = 0
        while ((idx < pixels.size) && (sampleCount < MAX_SAMPLE_PIXELS)) {
            val argb = pixels[idx]
            if (((argb ushr 24) and 0xFF) >= MIN_PIXEL_ALPHA) {
                argbToOkLab(argb, tmpLab)
                sampleL[sampleCount] = tmpLab[0]
                sampleA[sampleCount] = tmpLab[1]
                sampleB[sampleCount] = tmpLab[2]
                sampleCount++
            }
            idx += stride
        }
        if (sampleCount == 0) return FluidColorSet.DEFAULT

        val k = minOf(KMEANS_CLUSTERS, sampleCount)
        val centL = FloatArray(k)
        val centA = FloatArray(k)
        val centB = FloatArray(k)
        val counts = IntArray(k)

        // Deterministic farthest-first seeding spreads initial clusters across chromatic outliers
        centL[0] = sampleL[0]
        centA[0] = sampleA[0]
        centB[0] = sampleB[0]
        val minDistSq = FloatArray(sampleCount) { Float.MAX_VALUE }
        for (c in 1 until k) {
            var farthestIdx = 0
            var farthestDist = -1f
            for (i in 0 until sampleCount) {
                val dl = sampleL[i] - centL[c - 1]
                val da = sampleA[i] - centA[c - 1]
                val db = sampleB[i] - centB[c - 1]
                val d = dl * dl + da * da + db * db
                if (d < minDistSq[i]) minDistSq[i] = d
                if (minDistSq[i] > farthestDist) {
                    farthestDist = minDistSq[i]
                    farthestIdx = i
                }
            }
            centL[c] = sampleL[farthestIdx]
            centA[c] = sampleA[farthestIdx]
            centB[c] = sampleB[farthestIdx]
        }

        val sumL = FloatArray(k)
        val sumA = FloatArray(k)
        val sumB = FloatArray(k)
        repeat(KMEANS_ITERATIONS) {
            sumL.fill(0f)
            sumA.fill(0f)
            sumB.fill(0f)
            counts.fill(0)
            for (i in 0 until sampleCount) {
                var bestCluster = 0
                var bestDist = Float.MAX_VALUE
                for (c in 0 until k) {
                    val dl = sampleL[i] - centL[c]
                    val da = sampleA[i] - centA[c]
                    val db = sampleB[i] - centB[c]
                    val d = dl * dl + da * da + db * db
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
            for (c in 0 until k) {
                val cnt = counts[c]
                if (cnt > 0) {
                    centL[c] = sumL[c] / cnt
                    centA[c] = sumA[c] / cnt
                    centB[c] = sumB[c] / cnt
                }
            }
        }

        val clusters = ArrayList<ClusterInfo>(k)
        for (c in 0 until k) {
            if (counts[c] == 0) continue
            val chroma = sqrt(centA[c] * centA[c] + centB[c] * centB[c])
            clusters.add(
                ClusterInfo(
                    color = OkLabColor(centL[c], centA[c], centB[c]),
                    weight = counts[c].toFloat() / sampleCount.toFloat(),
                    chroma = chroma,
                ),
            )
        }
        if (clusters.isEmpty()) return FluidColorSet.DEFAULT

        val maxChroma = clusters.maxOf { it.chroma }
        if (maxChroma < MONOCHROME_CHROMA_THRESHOLD) {
            return buildMonochromeFallback(clusters.maxBy { it.weight }.color)
        }

        // Primary: highest salience combining pixel coverage and perceptual chroma
        val primaryCluster = clusters.maxBy { it.weight * (0.35f + it.chroma * 4.5f) }

        // Background: darkest or lowest-chroma large cluster so fluid base anchors the canvas
        val bgCluster = clusters.minBy { it.color.l * 1.4f + it.chroma * 0.8f }

        // Secondary: maximize OkLab separation among prominent non-background clusters first
        val secondaryCluster = (
            clusters
                .asSequence()
                .filter { (it !== primaryCluster) && (it !== bgCluster) }
                .ifEmpty { clusters.asSequence().filter { it !== primaryCluster } }
            )
            .maxByOrNull { candidate ->
                val da = candidate.color.a - primaryCluster.color.a
                val db = candidate.color.b - primaryCluster.color.b
                val colorSep = sqrt((da * da) + (db * db))
                (colorSep * (0.4f + candidate.weight)) + (candidate.chroma * 0.5f)
            } ?: primaryCluster

        // Accent: vivid highlight biased toward highest chroma distinct from background
        val accentCluster = clusters
            .asSequence()
            .filter { it !== bgCluster }
            .maxByOrNull { candidate ->
                val bonus = if (candidate !== primaryCluster && candidate !== secondaryCluster) 1.25f else 1.0f
                candidate.chroma * bonus
            } ?: primaryCluster

        val accentBoost = if (accentCluster.chroma < 0.08f) LOW_CHROMA_ACCENT_BOOST else ACCENT_CHROMA_BOOST

        return FluidColorSet(
            bg = clampFluidOkLab(boostChroma(bgCluster.color, BG_CHROMA_BOOST), FLUID_BG_MIN_L, FLUID_BG_MAX_L),
            primary = clampFluidOkLab(boostChroma(primaryCluster.color, BLOB_CHROMA_BOOST), FLUID_BLOB_MIN_L, FLUID_BLOB_MAX_L),
            secondary = clampFluidOkLab(boostChroma(secondaryCluster.color, BLOB_CHROMA_BOOST), FLUID_BLOB_MIN_L, FLUID_BLOB_MAX_L),
            accent = clampFluidOkLab(boostChroma(accentCluster.color, accentBoost), FLUID_ACCENT_MIN_L, FLUID_MAX_LIGHTNESS),
        )
    }

    private fun boostChroma(color: OkLabColor, multiplier: Float): OkLabColor =
        OkLabColor(color.l, color.a * multiplier, color.b * multiplier)

    private fun buildMonochromeFallback(dominant: OkLabColor): FluidColorSet {
        // Deep slate base + high-contrast silver-indigo highlight keeps monochrome covers dramatic
        val tintA = (dominant.a * 0.5f - 0.008f).coerceIn(-0.025f, 0.025f)
        val tintB = (dominant.b * 0.5f - 0.024f).coerceIn(-0.04f, 0.025f)
        return FluidColorSet(
            bg = clampFluidOkLab(OkLabColor(0.08f, tintA * 0.7f, tintB * 0.7f), FLUID_BG_MIN_L, FLUID_BG_MAX_L),
            primary = clampFluidOkLab(OkLabColor(0.30f, tintA * 1.2f, tintB * 1.2f), FLUID_BLOB_MIN_L, FLUID_BLOB_MAX_L),
            secondary = clampFluidOkLab(OkLabColor(0.25f, -tintA * 0.5f, tintB * 1.5f), FLUID_BLOB_MIN_L, FLUID_BLOB_MAX_L),
            accent = clampFluidOkLab(OkLabColor(0.40f, tintA * 1.5f, tintB * 1.6f), FLUID_ACCENT_MIN_L, FLUID_MAX_LIGHTNESS),
        )
    }

    private class ClusterInfo(
        val color: OkLabColor,
        val weight: Float,
        val chroma: Float,
    )
}

// ═══ OkLab Color Space Helpers ═══

internal fun clampFluidOkLab(
    color: OkLabColor,
    minL: Float,
    maxL: Float,
): OkLabColor {
    val clampedL = color.l.coerceIn(minL, minOf(maxL, FLUID_MAX_LIGHTNESS)).toDouble()
    val a = color.a.toDouble()
    val b = color.b.toDouble()
    if (isOklabInSrgbGamut(clampedL, a, b)) {
        return OkLabColor(clampedL.toFloat(), a.toFloat(), b.toFloat())
    }
    var lo = 0.0
    var hi = 1.0
    repeat(12) {
        val mid = (lo + hi) * 0.5
        if (isOklabInSrgbGamut(clampedL, a * mid, b * mid)) {
            lo = mid
        } else {
            hi = mid
        }
    }
    return OkLabColor(clampedL.toFloat(), (a * lo).toFloat(), (b * lo).toFloat())
}

internal fun lerpOkLabToArgb(
    from: OkLabColor,
    to: OkLabColor,
    fraction: Float,
): Int {
    val t = fraction.coerceIn(0f, 1f)
    if (t <= 0f) return okLabToArgb(from)
    if (t >= 1f) return okLabToArgb(to)
    val l = (from.l + (to.l - from.l) * t).coerceAtMost(FLUID_MAX_LIGHTNESS)
    val a = from.a + (to.a - from.a) * t
    val b = from.b + (to.b - from.b) * t
    return okLabToArgb(OkLabColor(l, a, b))
}

internal fun okLabToArgb(color: OkLabColor): Int {
    val (clampedL, clampedA, clampedB) = clampFluidOkLab(color, 0f, FLUID_MAX_LIGHTNESS)
    val lCbrt = clampedL.toDouble() + 0.3963377774 * clampedA + 0.2158037573 * clampedB
    val mCbrt = clampedL.toDouble() - 0.1055613458 * clampedA - 0.0638541728 * clampedB
    val sCbrt = clampedL.toDouble() - 0.0894841775 * clampedA - 1.2914855480 * clampedB

    val lLin = lCbrt * lCbrt * lCbrt
    val mLin = mCbrt * mCbrt * mCbrt
    val sLin = sCbrt * sCbrt * sCbrt

    val rLin = +4.0767416621 * lLin - 3.3077115913 * mLin + 0.2309699292 * sLin
    val gLin = -1.2684380046 * lLin + 2.6097574011 * mLin - 0.3413193965 * sLin
    val bLin = -0.0041960863 * lLin - 0.7034186147 * mLin + 1.7076147010 * sLin

    val r = (linearToSrgbChannel(rLin.toFloat()) * 255f).roundToInt().coerceIn(0, 255)
    val g = (linearToSrgbChannel(gLin.toFloat()) * 255f).roundToInt().coerceIn(0, 255)
    val b = (linearToSrgbChannel(bLin.toFloat()) * 255f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

internal fun argbToOkLab(argb: Int, outLab: FloatArray) {
    val r = srgbToLinearChannel(((argb ushr 16) and 0xFF) / 255f)
    val g = srgbToLinearChannel(((argb ushr 8) and 0xFF) / 255f)
    val b = srgbToLinearChannel((argb and 0xFF) / 255f)

    val l = 0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b
    val m = 0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b
    val s = 0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b

    val lCbrt = cbrt(l)
    val mCbrt = cbrt(m)
    val sCbrt = cbrt(s)

    outLab[0] = (0.2104542553 * lCbrt + 0.7936177850 * mCbrt - 0.0040720468 * sCbrt).toFloat()
    outLab[1] = (1.9779984951 * lCbrt - 2.4285922050 * mCbrt + 0.4505937099 * sCbrt).toFloat()
    outLab[2] = (0.0259040371 * lCbrt + 0.7827717662 * mCbrt - 0.8086757660 * sCbrt).toFloat()
}

private fun isOklabInSrgbGamut(l: Double, a: Double, b: Double): Boolean {
    val lCbrt = l + 0.3963377774 * a + 0.2158037573 * b
    val mCbrt = l - 0.1055613458 * a - 0.0638541728 * b
    val sCbrt = l - 0.0894841775 * a - 1.2914855480 * b

    val lLin = lCbrt * lCbrt * lCbrt
    val mLin = mCbrt * mCbrt * mCbrt
    val sLin = sCbrt * sCbrt * sCbrt

    val r = +4.0767416621 * lLin - 3.3077115913 * mLin + 0.2309699292 * sLin
    val g = -1.2684380046 * lLin + 2.6097574011 * mLin - 0.3413193965 * sLin
    val bl = -0.0041960863 * lLin - 0.7034186147 * mLin + 1.7076147010 * sLin

    return r in -0.001..1.001 && g in -0.001..1.001 && bl in -0.001..1.001
}

private fun srgbToLinearChannel(channel: Float): Double =
    if (channel <= 0.04045f) (channel / 12.92f).toDouble() else ((channel + 0.055) / 1.055).pow(2.4)

private fun linearToSrgbChannel(channel: Float): Float {
    val c = channel.coerceIn(0f, 1f)
    return if (c <= 0.0031308f) c * 12.92f else (1.055f * c.pow(1f / 2.4f) - 0.055f)
}
