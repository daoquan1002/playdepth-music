/** AlbumColorSpaceMath — Full-gamut OKLab/OKLCH perceptual color math and WCAG contrast helpers. */
package com.quandot.musicplayer.core.designsystem.color

import androidx.compose.runtime.Immutable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// ═══ Models ═══

/** Perceptual OKLab coordinates (`l` in `[0, 1]`, `a` and `b` chromaticity axes). */
@Immutable
internal data class OkLabColor(
    val l: Float,
    val a: Float,
    val b: Float,
)

// ═══ Full-Gamut OKLab & OKLCH Conversions ═══

internal fun srgbToLinear(channel: Float): Float =
    if (channel <= 0.04045f) channel / 12.92f else ((channel + 0.055f) / 1.055f).pow(2.4f)

internal fun linearToSrgb(channel: Float): Float {
    val clamped = channel.coerceIn(0f, 1f)
    return if (clamped <= 0.0031308f) {
        clamped * 12.92f
    } else {
        ((1.055f * clamped.pow(1f / 2.4f)) - 0.055f).coerceIn(0f, 1f)
    }
}

internal fun argbToOkLab(argb: Int, outLab: FloatArray) {
    val r = srgbToLinear(((argb ushr 16) and 0xFF) / 255f).toDouble()
    val g = srgbToLinear(((argb ushr 8) and 0xFF) / 255f).toDouble()
    val b = srgbToLinear((argb and 0xFF) / 255f).toDouble()

    val lCbrt = cbrt((0.4122214708 * r) + (0.5363325363 * g) + (0.0514459929 * b))
    val mCbrt = cbrt((0.2119034982 * r) + (0.6806995451 * g) + (0.1073969566 * b))
    val sCbrt = cbrt((0.0883024619 * r) + (0.2817188376 * g) + (0.6299787005 * b))

    outLab[0] = ((0.2104542553 * lCbrt) + (0.7936177850 * mCbrt) - (0.0040720468 * sCbrt)).toFloat()
    outLab[1] = ((1.9779984951 * lCbrt) - (2.4285922050 * mCbrt) + (0.4505937099 * sCbrt)).toFloat()
    outLab[2] = ((0.0259040371 * lCbrt) + (0.7827717662 * mCbrt) - (0.8086757660 * sCbrt)).toFloat()
}

internal fun argbToOkLabColor(argb: Int): OkLabColor {
    val lab = FloatArray(3)
    argbToOkLab(argb, lab)
    return OkLabColor(lab[0], lab[1], lab[2])
}

internal fun argbToOklch(argb: Int, outLch: FloatArray) {
    argbToOkLab(argb, outLch)
    val a = outLch[1].toDouble()
    val b = outLch[2].toDouble()
    val chroma = sqrt((a * a) + (b * b))
    val hue = (((atan2(b, a) * 180.0) / PI) + 360.0) % 360.0
    outLch[1] = chroma.toFloat()
    outLch[2] = hue.toFloat()
}

internal fun isOklabInSrgbGamut(l: Double, a: Double, b: Double): Boolean {
    val lCbrt = l + (0.3963377774 * a) + (0.2158037573 * b)
    val mCbrt = l - (0.1055613458 * a) - (0.0638541728 * b)
    val sCbrt = l - (0.0894841775 * a) - (1.2914855480 * b)
    val lLin = lCbrt * lCbrt * lCbrt
    val mLin = mCbrt * mCbrt * mCbrt
    val sLin = sCbrt * sCbrt * sCbrt
    val r = (4.0767416621 * lLin) - (3.3077115913 * mLin) + (0.2309699292 * sLin)
    val g = (-1.2684380046 * lLin) + (2.6097574011 * mLin) - (0.3413193965 * sLin)
    val bl = (-0.0041960863 * lLin) - (0.7034186147 * mLin) + (1.7076147010 * sLin)
    return (r in -0.0005..1.0005) && (g in -0.0005..1.0005) && (bl in -0.0005..1.0005)
}

internal fun clampOkLabToSrgb(
    color: OkLabColor,
    minL: Float = 0f,
    maxL: Float = 1f,
): OkLabColor {
    val clampedL = color.l.coerceIn(minL.coerceAtLeast(0f), maxL.coerceAtMost(1f)).toDouble()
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

internal fun okLabToArgb(color: OkLabColor): Int {
    val (clampedL, clampedA, clampedB) = clampOkLabToSrgb(color, 0f, 1f)
    val lCbrt = clampedL.toDouble() + (0.3963377774 * clampedA) + (0.2158037573 * clampedB)
    val mCbrt = clampedL.toDouble() - (0.1055613458 * clampedA) - (0.0638541728 * clampedB)
    val sCbrt = clampedL.toDouble() - (0.0894841775 * clampedA) - (1.2914855480 * clampedB)

    val lLin = lCbrt * lCbrt * lCbrt
    val mLin = mCbrt * mCbrt * mCbrt
    val sLin = sCbrt * sCbrt * sCbrt

    val rLin = (4.0767416621 * lLin) - (3.3077115913 * mLin) + (0.2309699292 * sLin)
    val gLin = (-1.2684380046 * lLin) + (2.6097574011 * mLin) - (0.3413193965 * sLin)
    val bLin = (-0.0041960863 * lLin) - (0.7034186147 * mLin) + (1.7076147010 * sLin)

    val r = (linearToSrgb(rLin.toFloat()) * 255f).roundToInt().coerceIn(0, 255)
    val g = (linearToSrgb(gLin.toFloat()) * 255f).roundToInt().coerceIn(0, 255)
    val b = (linearToSrgb(bLin.toFloat()) * 255f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

internal fun oklchToArgb(l: Float, c: Float, hDeg: Float): Int {
    val rad = (hDeg.toDouble() * PI) / 180.0
    val chroma = c.coerceAtLeast(0f).toDouble()
    return okLabToArgb(
        OkLabColor(
            l = l.coerceIn(0f, 1f),
            a = (chroma * cos(rad)).toFloat(),
            b = (chroma * sin(rad)).toFloat(),
        ),
    )
}

internal fun lerpOkLab(from: OkLabColor, to: OkLabColor, fraction: Float): OkLabColor {
    val t = fraction.coerceIn(0f, 1f)
    if (t <= 0f) return from
    if (t >= 1f) return to
    return OkLabColor(
        l = from.l + ((to.l - from.l) * t),
        a = from.a + ((to.a - from.a) * t),
        b = from.b + ((to.b - from.b) * t),
    )
}

internal fun lerpOkLabToArgb(from: OkLabColor, to: OkLabColor, fraction: Float): Int =
    okLabToArgb(lerpOkLab(from, to, fraction))

// ═══ Perceptual Distance & WCAG Contrast ═══

/** Computes WCAG 2.1 relative luminance directly from an ARGB int without Android framework calls. */
internal fun relativeLuminance(argb: Int): Double {
    val r = srgbToLinear(((argb ushr 16) and 0xFF) / 255f).toDouble()
    val g = srgbToLinear(((argb ushr 8) and 0xFF) / 255f).toDouble()
    val b = srgbToLinear((argb and 0xFF) / 255f).toDouble()
    return (0.2126 * r) + (0.7152 * g) + (0.0722 * b)
}

/** Computes WCAG 2.1 contrast ratio between two opaque ARGB colors. */
internal fun contrastRatio(fgArgb: Int, bgArgb: Int): Double {
    val lum1 = relativeLuminance(fgArgb)
    val lum2 = relativeLuminance(bgArgb)
    val lighter = max(lum1, lum2)
    val darker = min(lum1, lum2)
    return (lighter + 0.05) / (darker + 0.05)
}

/** Computes the shortest angular separation in degrees `[0, 180]` between two hues. */
internal fun circularHueDistanceDeg(h1: Float, h2: Float): Float {
    val diff = abs(h1 - h2) % 360f
    return if (diff > 180f) 360f - diff else diff
}

/** Computes Euclidean OKLab perceptual distance between two ARGB colors. */
internal fun okLabDistance(argb1: Int, argb2: Int): Float {
    val lab1 = FloatArray(3)
    val lab2 = FloatArray(3)
    argbToOkLab(argb1, lab1)
    argbToOkLab(argb2, lab2)
    val dl = lab1[0] - lab2[0]
    val da = lab1[1] - lab2[1]
    val db = lab1[2] - lab2[2]
    return sqrt((dl * dl) + (da * da) + (db * db))
}

/** Computes Euclidean OKLab perceptual distance between two [OkLabColor] points. */
internal fun okLabDistance(a: OkLabColor, b: OkLabColor): Float {
    val dl = a.l - b.l
    val da = a.a - b.a
    val db = a.b - b.b
    return sqrt((dl * dl) + (da * da) + (db * db))
}

/** Alpha-composites an ARGB foreground over an opaque ARGB background in sRGB space. */
internal fun blendArgbOver(fgArgb: Int, bgArgb: Int): Int {
    val alpha = ((fgArgb ushr 24) and 0xFF) / 255f
    if (alpha >= 1f) return fgArgb or (0xFF shl 24)
    if (alpha <= 0f) return bgArgb or (0xFF shl 24)
    val inv = 1f - alpha
    val r = ((((fgArgb ushr 16) and 0xFF) * alpha) + (((bgArgb ushr 16) and 0xFF) * inv))
        .roundToInt()
        .coerceIn(0, 255)
    val g = ((((fgArgb ushr 8) and 0xFF) * alpha) + (((bgArgb ushr 8) and 0xFF) * inv))
        .roundToInt()
        .coerceIn(0, 255)
    val b = (((fgArgb and 0xFF) * alpha) + ((bgArgb and 0xFF) * inv))
        .roundToInt()
        .coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}
