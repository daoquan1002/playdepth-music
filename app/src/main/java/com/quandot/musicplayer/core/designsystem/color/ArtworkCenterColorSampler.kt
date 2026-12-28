/** ArtworkCenterColorSampler — Pure Material Color Utilities Score-based Monet seed extractor. */
package com.quandot.musicplayer.core.designsystem.color

import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.roundToInt

// ═══ Constants ═══
private const val MIN_OPAQUE_ALPHA = 180
private const val SCORE_TARGET_CHROMA = 48.0
private const val SCORE_WEIGHT_PROPORTION = 0.70
private const val SCORE_WEIGHT_CHROMA_ABOVE = 0.30
private const val SCORE_WEIGHT_CHROMA_BELOW = 0.10
private const val SCORE_CUTOFF_CHROMA = 5.0
private const val SCORE_CUTOFF_EXCITED_PROPORTION = 0.01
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
     * Quantizes opaque pixels of [pixels] and selects the Monet seed using Material Color
     * Utilities `Score` criteria (`hueExcitedProportions` + HCT `chroma` scoring), falling back
     * to Monochrome when no chromatic color clears the score cutoffs.
     */
    fun sampleCenterFromPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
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
            val hct = hctFromArgb(avgArgb)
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

        val scoredSeed = selectMaterialScoreSeed(clusters, huePopulation)
        if ((scoredSeed != null) && (scoredSeed.hct.chroma >= MONET_MONOCHROME_CHROMA_THRESHOLD)) {
            return ArtworkCenterColorSample(seedArgb = scoredSeed.argb, isMonochrome = false)
        }

        val neutralSeedArgb = computeTrimmedNeutralSeed(neutralL, opaqueCount)
        return ArtworkCenterColorSample(seedArgb = neutralSeedArgb, isMonochrome = true)
    }

    // ═══ Private Helpers ═══

    private fun selectMaterialScoreSeed(
        clusters: List<QuantizedHctCluster>,
        huePopulation: DoubleArray,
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

        var bestCluster: QuantizedHctCluster? = null
        var bestScore = -Double.MAX_VALUE
        for (cluster in clusters) {
            if (cluster.hct.chroma < SCORE_CUTOFF_CHROMA) continue
            val hueIdx = cluster.hct.hue.roundToInt().let { ((it % 360) + 360) % 360 }
            val excitedProportion = hueExcited[hueIdx]
            if (excitedProportion <= SCORE_CUTOFF_EXCITED_PROPORTION) continue

            val proportionScore = excitedProportion * 100.0 * SCORE_WEIGHT_PROPORTION
            val chromaWeight = if (cluster.hct.chroma < SCORE_TARGET_CHROMA) {
                SCORE_WEIGHT_CHROMA_BELOW
            } else {
                SCORE_WEIGHT_CHROMA_ABOVE
            }
            val chromaScore = (cluster.hct.chroma - SCORE_TARGET_CHROMA) * chromaWeight
            val score = proportionScore + chromaScore
            if (score > bestScore) {
                bestScore = score
                bestCluster = cluster
            }
        }
        return bestCluster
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
