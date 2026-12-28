/** ArtworkEdgeColorSampler — Full-gamut 4-edge and 4-corner border color extractor for Modern Now Playing. */
package com.quandot.musicplayer.core.designsystem.color

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.core.graphics.scale
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme

// ═══ Models ═══

@Immutable
data class ArtworkEdgePalette(
    val topArgb: Int,
    val bottomArgb: Int,
    val leftArgb: Int,
    val rightArgb: Int,
    val topLeftArgb: Int,
    val topRightArgb: Int,
    val bottomLeftArgb: Int,
    val bottomRightArgb: Int,
    val horizontalMidArgb: Int,
    val unifiedArgb: Int,
)

// ═══ Edge Sampler ═══

object ArtworkEdgeColorSampler {

    private const val SAMPLE_SIZE_PX = 96
    private const val EDGE_STRIP_FRACTION = 0.065f
    private const val MIN_EDGE_STRIP_PX = 3
    private const val MIN_OPAQUE_ALPHA = 180
    private const val INLIER_KEEP_FRACTION = 0.78f
    private const val EMPTY_COVER_COBALT_START_COLOR = 0xFF232733L
    private const val EMPTY_COVER_COBALT_END_COLOR = 0xFF151821L
    private const val EMPTY_COVER_GOLD_START_COLOR = 0xFFDCD8CCL
    private const val EMPTY_COVER_GOLD_END_COLOR = 0xFFEAE7DEL
    private const val EMPTY_COVER_MONET_FALLBACK_COLOR = 0xFF4F378BL

    private val SRGB_TO_LINEAR_LUT = FloatArray(256) { byte ->
        val v = byte / 255f
        if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    /**
     * Synthesizes a 4-edge [ArtworkEdgePalette] matching the active color theme's empty cover
     * backdrop (Cobalt `#232733 -> #151821`, Gold `#DCD8CC -> #EAE7DE`, or Monet container color)
     * so tracks without cover art dissolve seamlessly into Modern mode.
     */
    fun fromEmptyCover(
        colorTheme: AppColorTheme = AppColorTheme.DEFAULT,
        monetEmptyBgArgb: Int? = null,
    ): ArtworkEdgePalette {
        val (startArgb, endArgb) = when (colorTheme) {
            AppColorTheme.COBALT -> EMPTY_COVER_COBALT_START_COLOR.toInt() to EMPTY_COVER_COBALT_END_COLOR.toInt()
            AppColorTheme.GOLD -> EMPTY_COVER_GOLD_START_COLOR.toInt() to EMPTY_COVER_GOLD_END_COLOR.toInt()
            AppColorTheme.MONET -> {
                val flatArgb = monetEmptyBgArgb ?: EMPTY_COVER_MONET_FALLBACK_COLOR.toInt()
                flatArgb to flatArgb
            }
        }
        val sLin = floatArrayOf(
            srgbByteToLinear((startArgb ushr 16) and 0xFF),
            srgbByteToLinear((startArgb ushr 8) and 0xFF),
            srgbByteToLinear(startArgb and 0xFF),
        )
        val eLin = floatArrayOf(
            srgbByteToLinear((endArgb ushr 16) and 0xFF),
            srgbByteToLinear((endArgb ushr 8) and 0xFF),
            srgbByteToLinear(endArgb and 0xFF),
        )
        val topLin = blendLinear(sLin, eLin, 0.25f)
        val bottomLin = blendLinear(sLin, eLin, 0.75f)
        val midLin = blendLinear(sLin, eLin, 0.50f)

        val topArgb = linearRgbToArgb(topLin[0], topLin[1], topLin[2])
        val bottomArgb = linearRgbToArgb(bottomLin[0], bottomLin[1], bottomLin[2])
        val midArgb = linearRgbToArgb(midLin[0], midLin[1], midLin[2])

        return ArtworkEdgePalette(
            topArgb = topArgb,
            bottomArgb = bottomArgb,
            leftArgb = topArgb,
            rightArgb = bottomArgb,
            topLeftArgb = startArgb or (0xFF shl 24),
            topRightArgb = midArgb,
            bottomLeftArgb = midArgb,
            bottomRightArgb = endArgb or (0xFF shl 24),
            horizontalMidArgb = midArgb,
            unifiedArgb = midArgb,
        )
    }

    /**
     * Extracts full-gamut 24-bit ARGB colors independently for all four outer border edges and
     * corner segments of [bitmap]. Must be called off the main thread.
     */
    fun extractFourEdgeColors(bitmap: Bitmap): ArtworkEdgePalette? {
        if (bitmap.isRecycled || (bitmap.width <= 0) || (bitmap.height <= 0)) return null

        var softwareCopy: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val readable = if (bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)?.also { softwareCopy = it } ?: return null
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
            extractFourEdgeColorsFromPixels(pixels, w, h)
        } catch (_: Throwable) {
            null
        } finally {
            scaled?.let { if (!it.isRecycled) it.recycle() }
            softwareCopy?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    /** Extracts 4-edge and 4-corner colors directly from an already decoded pixel buffer. */
    internal fun extractFourEdgeColorsFromPixels(pixels: IntArray, w: Int, h: Int): ArtworkEdgePalette? {
        if ((w <= 0) || (h <= 0) || (pixels.size < (w * h))) return null

        val bandH = (h * EDGE_STRIP_FRACTION).roundToInt().coerceIn(MIN_EDGE_STRIP_PX.coerceAtMost(h), h)
        val bandW = (w * EDGE_STRIP_FRACTION).roundToInt().coerceIn(MIN_EDGE_STRIP_PX.coerceAtMost(w), w)
        val cornerSpanW = (w * 0.42f).roundToInt().coerceIn(1, w)

        val topLin = sampleHorizontalStrip(pixels, w, startX = 0, endXExclusive = w, startY = 0, endYExclusive = bandH, outerAtStart = true)
            ?: return null
        val bottomLin = sampleHorizontalStrip(pixels, w, startX = 0, endXExclusive = w, startY = h - bandH, endYExclusive = h, outerAtStart = false)
            ?: topLin
        val leftLin = sampleVerticalStrip(pixels, w, h, startX = 0, endXExclusive = bandW, outerAtStart = true)
            ?: blendLinear(topLin, bottomLin, 0.5f)
        val rightLin = sampleVerticalStrip(pixels, w, h, startX = w - bandW, endXExclusive = w, outerAtStart = false)
            ?: leftLin

        val topLeftLin = sampleHorizontalStrip(pixels, w, startX = 0, endXExclusive = cornerSpanW, startY = 0, endYExclusive = bandH, outerAtStart = true)
            ?: topLin
        val topRightLin = sampleHorizontalStrip(pixels, w, startX = w - cornerSpanW, endXExclusive = w, startY = 0, endYExclusive = bandH, outerAtStart = true)
            ?: topLin
        val bottomLeftLin = sampleHorizontalStrip(pixels, w, startX = 0, endXExclusive = cornerSpanW, startY = h - bandH, endYExclusive = h, outerAtStart = false)
            ?: bottomLin
        val bottomRightLin = sampleHorizontalStrip(pixels, w, startX = w - cornerSpanW, endXExclusive = w, startY = h - bandH, endYExclusive = h, outerAtStart = false)
            ?: bottomLin

        val midLR = blendLinear(leftLin, rightLin, 0.5f)
        val unified = FloatArray(3) { ch ->
            (topLin[ch] * 0.30f) + (bottomLin[ch] * 0.30f) + (leftLin[ch] * 0.20f) + (rightLin[ch] * 0.20f)
        }

        return ArtworkEdgePalette(
            topArgb = linearRgbToArgb(topLin[0], topLin[1], topLin[2]),
            bottomArgb = linearRgbToArgb(bottomLin[0], bottomLin[1], bottomLin[2]),
            leftArgb = linearRgbToArgb(leftLin[0], leftLin[1], leftLin[2]),
            rightArgb = linearRgbToArgb(rightLin[0], rightLin[1], rightLin[2]),
            topLeftArgb = linearRgbToArgb(topLeftLin[0], topLeftLin[1], topLeftLin[2]),
            topRightArgb = linearRgbToArgb(topRightLin[0], topRightLin[1], topRightLin[2]),
            bottomLeftArgb = linearRgbToArgb(bottomLeftLin[0], bottomLeftLin[1], bottomLeftLin[2]),
            bottomRightArgb = linearRgbToArgb(bottomRightLin[0], bottomRightLin[1], bottomRightLin[2]),
            horizontalMidArgb = linearRgbToArgb(midLR[0], midLR[1], midLR[2]),
            unifiedArgb = linearRgbToArgb(unified[0], unified[1], unified[2]),
        )
    }

    // ═══ Private Helpers ═══

    private fun sampleHorizontalStrip(
        pixels: IntArray,
        width: Int,
        startX: Int,
        endXExclusive: Int,
        startY: Int,
        endYExclusive: Int,
        outerAtStart: Boolean,
    ): FloatArray? {
        val rows = (endYExclusive - startY).coerceAtLeast(1)
        val cols = (endXExclusive - startX).coerceAtLeast(1)
        val capacity = rows * cols
        val rBuf = FloatArray(capacity)
        val gBuf = FloatArray(capacity)
        val bBuf = FloatArray(capacity)
        val wBuf = FloatArray(capacity)
        var count = 0

        for (y in startY until endYExclusive) {
            val distFromOuter = if (outerAtStart) (y - startY) else (endYExclusive - 1 - y)
            val proxWeight = 1.0f - ((distFromOuter.toFloat() / rows.toFloat()) * 0.72f)
            val rowOffset = y * width
            for (x in startX until endXExclusive) {
                val argb = pixels[rowOffset + x]
                if (((argb ushr 24) and 0xFF) < MIN_OPAQUE_ALPHA) continue
                rBuf[count] = srgbByteToLinear((argb ushr 16) and 0xFF)
                gBuf[count] = srgbByteToLinear((argb ushr 8) and 0xFF)
                bBuf[count] = srgbByteToLinear(argb and 0xFF)
                wBuf[count] = proxWeight
                count++
            }
        }
        return computeTrimmedLinearCentroid(rBuf, gBuf, bBuf, wBuf, count)
    }

    private fun sampleVerticalStrip(
        pixels: IntArray,
        width: Int,
        height: Int,
        startX: Int,
        endXExclusive: Int,
        outerAtStart: Boolean,
    ): FloatArray? {
        val cols = (endXExclusive - startX).coerceAtLeast(1)
        val capacity = cols * height
        val rBuf = FloatArray(capacity)
        val gBuf = FloatArray(capacity)
        val bBuf = FloatArray(capacity)
        val wBuf = FloatArray(capacity)
        var count = 0

        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in startX until endXExclusive) {
                val argb = pixels[rowOffset + x]
                if (((argb ushr 24) and 0xFF) < MIN_OPAQUE_ALPHA) continue
                val distFromOuter = if (outerAtStart) (x - startX) else (endXExclusive - 1 - x)
                val proxWeight = 1.0f - ((distFromOuter.toFloat() / cols.toFloat()) * 0.72f)
                rBuf[count] = srgbByteToLinear((argb ushr 16) and 0xFF)
                gBuf[count] = srgbByteToLinear((argb ushr 8) and 0xFF)
                bBuf[count] = srgbByteToLinear(argb and 0xFF)
                wBuf[count] = proxWeight
                count++
            }
        }
        return computeTrimmedLinearCentroid(rBuf, gBuf, bBuf, wBuf, count)
    }

    private fun computeTrimmedLinearCentroid(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        wBuf: FloatArray,
        count: Int,
    ): FloatArray? {
        if (count == 0) return null

        val scratch = FloatArray(count)
        val medR = medianOf(rBuf, scratch, count)
        val medG = medianOf(gBuf, scratch, count)
        val medB = medianOf(bBuf, scratch, count)

        val dists = FloatArray(count)
        for (i in 0 until count) {
            val dr = rBuf[i] - medR
            val dg = gBuf[i] - medG
            val db = bBuf[i] - medB
            dists[i] = (0.299f * dr * dr) + (0.587f * dg * dg) + (0.114f * db * db)
        }

        System.arraycopy(dists, 0, scratch, 0, count)
        scratch.sort()
        val thresholdIdx = ((count - 1) * INLIER_KEEP_FRACTION).toInt().coerceIn(0, count - 1)
        val maxInlierDist = scratch[thresholdIdx]

        var rSum = 0.0
        var gSum = 0.0
        var bSum = 0.0
        var wSum = 0.0
        for (i in 0 until count) {
            if (dists[i] <= maxInlierDist) {
                val w = wBuf[i].toDouble()
                rSum += rBuf[i] * w
                gSum += gBuf[i] * w
                bSum += bBuf[i] * w
                wSum += w
            }
        }
        if (wSum <= 0.0) return floatArrayOf(medR, medG, medB)
        return floatArrayOf(
            (rSum / wSum).toFloat().coerceIn(0f, 1f),
            (gSum / wSum).toFloat().coerceIn(0f, 1f),
            (bSum / wSum).toFloat().coerceIn(0f, 1f),
        )
    }

    private fun medianOf(values: FloatArray, scratch: FloatArray, count: Int): Float {
        System.arraycopy(values, 0, scratch, 0, count)
        scratch.sort()
        val mid = count / 2
        return if (count % 2 == 1) scratch[mid] else (scratch[mid - 1] + scratch[mid]) * 0.5f
    }

    private fun blendLinear(a: FloatArray, b: FloatArray, fraction: Float): FloatArray {
        val inv = 1f - fraction
        return floatArrayOf(
            (a[0] * inv) + (b[0] * fraction),
            (a[1] * inv) + (b[1] * fraction),
            (a[2] * inv) + (b[2] * fraction),
        )
    }

    private fun srgbByteToLinear(channelByte: Int): Float =
        SRGB_TO_LINEAR_LUT[channelByte and 0xFF]

    private fun linearToSrgbByte(linear: Float): Int {
        val clamped = linear.coerceIn(0f, 1f)
        val srgb = if (clamped <= 0.0031308f) {
            12.92f * clamped
        } else {
            ((1.055 * clamped.toDouble().pow(1.0 / 2.4)) - 0.055).toFloat()
        }
        return (srgb * 255f).roundToInt().coerceIn(0, 255)
    }

    private fun linearRgbToArgb(rLin: Float, gLin: Float, bLin: Float): Int {
        val r = linearToSrgbByte(rLin)
        val g = linearToSrgbByte(gLin)
        val b = linearToSrgbByte(bLin)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
