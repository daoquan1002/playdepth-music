/** ArtworkCenterColorSampler — Backdrop-aware Material Score Monet seed extractor. */
package com.quandot.musicplayer.core.designsystem.color

import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt
import com.quandot.musicplayer.core.designsystem.components.PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD

// ═══ Constants ═══
private const val MIN_OPAQUE_ALPHA = 180
private const val CHROMATIC_MIN_OKLAB_CHROMA = 0.028f
private const val WHITE_GLARE_MIN_OKLAB_L = 0.90f
private const val WHITE_GLARE_MIN_OKLAB_CHROMA = 0.042f
private const val BLACK_VOID_MAX_OKLAB_L = 0.14f
private const val BLACK_VOID_MIN_OKLAB_CHROMA = 0.032f
private const val SCORE_TARGET_CHROMA = 48.0
private const val SCORE_WEIGHT_PROPORTION = 0.70
private const val SCORE_WEIGHT_CHROMA_ABOVE = 0.30
private const val SCORE_WEIGHT_CHROMA_BELOW = 0.35
private const val SCORE_CUTOFF_CHROMA = MONET_MONOCHROME_CHROMA_THRESHOLD
private const val SCORE_CUTOFF_EXCITED_PROPORTION = 0.01
private const val CHROMA_PROPORTION_FLOOR = 0.22
private const val BACKDROP_LOW_CHROMA_PENALTY_THRESHOLD = 32.0
private const val BACKDROP_HUE_COLLISION_DEG = 35f
private const val BACKDROP_DISTINCT_HUE_MIN_DEG = 40f
private const val BACKDROP_TONE_COLLISION_DELTA = 28.0
private const val BACKDROP_SINKING_PENALTY = 18.0
private const val BACKDROP_LOW_CONTRAST_PENALTY = 12.0
private const val BACKDROP_CONTRAST_BONUS_MAX = 6.0
private const val NEUTRAL_INLIER_KEEP_FRACTION = 0.75f
private const val FALLBACK_NEUTRAL_GRAY_ARGB = 0xFF808080.toInt()

// ═══ Models ═══

@Immutable
internal data class ArtworkCenterColorSample(
    val seedArgb: Int,
    val isMonochrome: Boolean,
)

private class RgbQuantizeBucket {
    var sumR: Long = 0L
    var sumG: Long = 0L
    var sumB: Long = 0L
    var count: Int = 0
}

private data class QuantizedHctCluster(
    val argb: Int,
    val hct: HctColor,
    val proportion: Double,
)

// ═══ Sampler ═══

internal object ArtworkCenterColorSampler {

    /**
     * Quantizes opaque pixels of [pixels] and selects the Monet seed using backdrop-aware Material
     * Color Utilities `Score` criteria (`hueExcitedProportions`, OKLab/HCT chroma salience, and
     * separation from [edgePalette]), falling back to Monochrome when artwork is near-neutral.
     */
    fun sampleCenterFromPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        edgePalette: ArtworkEdgePalette? = null,
    ): ArtworkCenterColorSample {
        if (pixels.isEmpty() || (width <= 0) || (height <= 0) || (pixels.size < (width * height))) {
            return ArtworkCenterColorSample(seedArgb = FALLBACK_NEUTRAL_GRAY_ARGB, isMonochrome = true)
        }

        val totalPixels = width * height
        val buckets = HashMap<Int, RgbQuantizeBucket>(256)
        val neutralL = FloatArray(totalPixels)
        val tmpLab = FloatArray(3)
        var opaqueCount = 0

        for (i in 0 until totalPixels) {
            val argb = pixels[i]
            if (((argb ushr 24) and 0xFF) < MIN_OPAQUE_ALPHA) continue
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            val key = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)
            val bucket = buckets.getOrPut(key) { RgbQuantizeBucket() }
            bucket.sumR += r.toLong()
            bucket.sumG += g.toLong()
            bucket.sumB += b.toLong()
            bucket.count++

            argbToOkLab(argb, tmpLab)
            neutralL[opaqueCount] = tmpLab[0]
            opaqueCount++
        }

        if (opaqueCount == 0) {
            return ArtworkCenterColorSample(seedArgb = FALLBACK_NEUTRAL_GRAY_ARGB, isMonochrome = true)
        }

        val clusters = ArrayList<QuantizedHctCluster>(buckets.size)
        val huePopulation = DoubleArray(360)
        val totalOpaque = opaqueCount.toDouble()

        for (bucket in buckets.values) {
            val cnt = bucket.count
            if (cnt <= 0) continue
            val avgR = (bucket.sumR / cnt).toInt().coerceIn(0, 255)
            val avgG = (bucket.sumG / cnt).toInt().coerceIn(0, 255)
            val avgB = (bucket.sumB / cnt).toInt().coerceIn(0, 255)
            val avgArgb = (0xFF shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
            argbToOkLab(avgArgb, tmpLab)
            val okChroma = sqrt((tmpLab[1] * tmpLab[1]) + (tmpLab[2] * tmpLab[2]))
            val hct = hctFromArgb(avgArgb)
            if (!isQualifiedChromaticBucket(tmpLab[0], okChroma, hct.chroma)) continue

            val proportion = cnt.toDouble() / totalOpaque
            val hueIdx = hct.hue.roundToInt().let { ((it % 360) + 360) % 360 }
            huePopulation[hueIdx] += proportion
            clusters.add(
                QuantizedHctCluster(
                    argb = avgArgb,
                    hct = hct,
                    proportion = proportion,
                ),
            )
        }

        val scoredSeed = selectMaterialScoreSeed(clusters, huePopulation, edgePalette)
        if ((scoredSeed != null) && (scoredSeed.hct.chroma >= MONET_MONOCHROME_CHROMA_THRESHOLD)) {
            return ArtworkCenterColorSample(seedArgb = scoredSeed.argb, isMonochrome = false)
        }

        val neutralSeedArgb = computeTrimmedNeutralSeed(neutralL, opaqueCount)
        return ArtworkCenterColorSample(seedArgb = neutralSeedArgb, isMonochrome = true)
    }

    // ═══ Private Helpers ═══

    private fun isQualifiedChromaticBucket(
        okL: Float,
        okChroma: Float,
        hctChroma: Double,
    ): Boolean {
        if (hctChroma < SCORE_CUTOFF_CHROMA) return false
        if (okChroma < CHROMATIC_MIN_OKLAB_CHROMA) return false
        if ((okL >= WHITE_GLARE_MIN_OKLAB_L) && (okChroma < WHITE_GLARE_MIN_OKLAB_CHROMA)) return false
        if ((okL <= BLACK_VOID_MAX_OKLAB_L) && (okChroma < BLACK_VOID_MIN_OKLAB_CHROMA)) return false
        return true
    }

    private fun selectMaterialScoreSeed(
        clusters: List<QuantizedHctCluster>,
        huePopulation: DoubleArray,
        edgePalette: ArtworkEdgePalette?,
    ): QuantizedHctCluster? {
        if (clusters.isEmpty()) return null

        val hueExcited = DoubleArray(360)
        for (hue in 0 until 360) {
            val prop = huePopulation[hue]
            if (prop <= 0.0) continue
            for (offset in -14..15) {
                val bucket = (((hue + offset) % 360) + 360) % 360
                hueExcited[bucket] += prop
            }
        }

        val backdropArgb = edgePalette?.bottomArgb
        val backdropHct = backdropArgb?.let(::hctFromArgb)
        val backdropIsLight = backdropArgb?.let {
            relativeLuminance(it) > PORTRAIT_UNCLAMPED_LUMINANCE_THRESHOLD
        } ?: false

        var bestCluster: QuantizedHctCluster? = null
        var bestScore = -Double.MAX_VALUE
        for (cluster in clusters) {
            val hueIdx = cluster.hct.hue.roundToInt().let { ((it % 360) + 360) % 360 }
            val excitedProportion = hueExcited[hueIdx]
            if (excitedProportion <= SCORE_CUTOFF_EXCITED_PROPORTION) continue

            val chromaSpan = (SCORE_TARGET_CHROMA - SCORE_CUTOFF_CHROMA).coerceAtLeast(1.0)
            val normalizedChroma = ((cluster.hct.chroma - SCORE_CUTOFF_CHROMA) / chromaSpan).coerceIn(0.0, 1.0)
            val chromaQuality = CHROMA_PROPORTION_FLOOR + ((1.0 - CHROMA_PROPORTION_FLOOR) * normalizedChroma)
            val proportionScore = excitedProportion * 100.0 * SCORE_WEIGHT_PROPORTION * chromaQuality
            val chromaWeight = if (cluster.hct.chroma < SCORE_TARGET_CHROMA) {
                SCORE_WEIGHT_CHROMA_BELOW
            } else {
                SCORE_WEIGHT_CHROMA_ABOVE
            }
            val chromaScore = (cluster.hct.chroma - SCORE_TARGET_CHROMA) * chromaWeight
            val backdropAdjustment = if ((backdropArgb != null) && (backdropHct != null)) {
                computeBackdropScoreAdjustment(
                    clusterHct = cluster.hct,
                    backdropArgb = backdropArgb,
                    backdropHct = backdropHct,
                    backdropIsLight = backdropIsLight,
                )
            } else {
                0.0
            }
            val score = proportionScore + chromaScore + backdropAdjustment
            if (score > bestScore) {
                bestScore = score
                bestCluster = cluster
            }
        }
        return bestCluster
    }

    private fun computeBackdropScoreAdjustment(
        clusterHct: HctColor,
        backdropArgb: Int,
        backdropHct: HctColor,
        backdropIsLight: Boolean,
    ): Double {
        val hueDiff = circularHueDistanceDeg(clusterHct.hue.toFloat(), backdropHct.hue.toFloat())
        val toneDiff = abs(clusterHct.tone - backdropHct.tone)
        val nativePrimaryTone = if (backdropIsLight) 40.0 else 80.0
        val nativePrimaryArgb = solveHctToArgb(
            hueDegrees = clusterHct.hue,
            chroma = max(36.0, clusterHct.chroma),
            tone = nativePrimaryTone,
        )
        val nativePrimaryContrast = contrastRatio(nativePrimaryArgb, backdropArgb)

        var adjustment = 0.0
        if ((hueDiff < BACKDROP_HUE_COLLISION_DEG) &&
            (clusterHct.chroma < BACKDROP_LOW_CHROMA_PENALTY_THRESHOLD) &&
            (toneDiff < BACKDROP_TONE_COLLISION_DELTA)
        ) {
            adjustment -= BACKDROP_SINKING_PENALTY
        }
        if ((hueDiff < BACKDROP_HUE_COLLISION_DEG) && (nativePrimaryContrast < MONET_MIN_ACCENT_CONTRAST)) {
            adjustment -= BACKDROP_LOW_CONTRAST_PENALTY
        }
        if ((hueDiff >= BACKDROP_DISTINCT_HUE_MIN_DEG) && (nativePrimaryContrast >= MONET_MIN_TEXT_CONTRAST)) {
            adjustment += BACKDROP_CONTRAST_BONUS_MAX * (hueDiff / 180.0)
        }
        return adjustment
    }

    private fun computeTrimmedNeutralSeed(
        neutralL: FloatArray,
        count: Int,
    ): Int {
        val sortedL = FloatArray(count)
        System.arraycopy(neutralL, 0, sortedL, 0, count)
        sortedL.sort()
        val medL = if ((count % 2) == 1) sortedL[count / 2] else (sortedL[(count / 2) - 1] + sortedL[count / 2]) * 0.5f

        val dists = FloatArray(count)
        for (i in 0 until count) {
            dists[i] = abs(neutralL[i] - medL)
        }
        val sortedDists = FloatArray(count)
        System.arraycopy(dists, 0, sortedDists, 0, count)
        sortedDists.sort()
        val thresholdIdx = ((count - 1) * NEUTRAL_INLIER_KEEP_FRACTION).toInt().coerceIn(0, count - 1)
        val maxDist = sortedDists[thresholdIdx]

        var lSum = 0.0
        var inlierCount = 0
        for (i in 0 until count) {
            if (dists[i] <= maxDist) {
                lSum += neutralL[i]
                inlierCount++
            }
        }
        val finalL = if (inlierCount > 0) (lSum / inlierCount).toFloat() else medL
        return okLabToArgb(clampOkLabToSrgb(OkLabColor(finalL.coerceIn(0f, 1f), 0f, 0f)))
    }
}
