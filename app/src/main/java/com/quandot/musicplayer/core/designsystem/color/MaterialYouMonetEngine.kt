/** MaterialYouMonetEngine — Pure Kotlin Material You CAM16/HCT Monet & Monochrome color scheme generator. */
package com.quandot.musicplayer.core.designsystem.color

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import java.util.HashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

// ═══ Constants ═══
internal const val MONET_MONOCHROME_CHROMA_THRESHOLD: Double = 10.0
internal const val MONET_MIN_ACCENT_CONTRAST: Double = 3.2

private const val LAB_KAPPA: Double = 24389.0 / 27.0
private const val LAB_EPSILON: Double = 216.0 / 24389.0
private const val WHITE_D65_X: Double = 95.047
private const val WHITE_D65_Y: Double = 100.0
private const val WHITE_D65_Z: Double = 108.883
private const val GAMUT_MAX_CHANNEL: Double = 100.0
private const val GAMUT_TOLERANCE: Double = 0.0001
private const val SOLVER_J_EPSILON: Double = 0.0005
private const val SOLVER_Y_EPSILON: Double = 0.002

// ═══ Public Models ═══

@Immutable
internal class MonetTonalPalette private constructor(
    val hue: Double,
    val chroma: Double,
) {
    private val cache = HashMap<Int, Int>(16)

    fun tone(tone: Int): Int {
        val clampedTone = tone.coerceIn(0, 100)
        synchronized(cache) {
            cache[clampedTone]?.let { return it }
        }
        val argb = solveHctToArgb(hue, chroma, clampedTone.toDouble())
        synchronized(cache) {
            cache[clampedTone] = argb
        }
        return argb
    }

    fun color(tone: Int): Color = Color(tone(tone))

    override fun equals(other: Any?): Boolean =
        (other is MonetTonalPalette) && (hue == other.hue) && (chroma == other.chroma)

    override fun hashCode(): Int = (hue.hashCode() * 31) + chroma.hashCode()

    companion object {
        fun fromHueAndChroma(hue: Double, chroma: Double): MonetTonalPalette =
            MonetTonalPalette(sanitizeDegrees(hue), chroma.coerceAtLeast(0.0))
    }
}

@Immutable
internal data class MonetSchemeBundle(
    val seedArgb: Int,
    val isMonochrome: Boolean,
    val primaryPalette: MonetTonalPalette,
    val darkScheme: ColorScheme,
    val lightScheme: ColorScheme,
)

@Immutable
internal data class HctColor(
    val hue: Double,
    val chroma: Double,
    val tone: Double,
    val argb: Int,
)

// ═══ Monet Scheme Generation ═══

/**
 * Generates Material You Dark and Light [ColorScheme]s from [seedArgb] in pure Kotlin
 * across all Android versions (`minSdk 26+`), selecting Monochrome automatically for
 * neutral/achromatic seeds or when [forceMonochrome] is `true`.
 */
internal fun generateMonetSchemeBundle(
    seedArgb: Int,
    forceMonochrome: Boolean = false,
): MonetSchemeBundle {
    val seedHct = hctFromArgb(seedArgb)
    val isMonochrome = forceMonochrome || (seedHct.chroma < MONET_MONOCHROME_CHROMA_THRESHOLD)
    val errorPalette = MonetTonalPalette.fromHueAndChroma(25.0, 84.0)

    if (isMonochrome) {
        val monoPalette = MonetTonalPalette.fromHueAndChroma(seedHct.hue, 0.0)
        return MonetSchemeBundle(
            seedArgb = seedArgb,
            isMonochrome = true,
            primaryPalette = monoPalette,
            darkScheme = buildMonochromeColorScheme(
                mono = monoPalette,
                error = errorPalette,
                isDark = true,
            ),
            lightScheme = buildMonochromeColorScheme(
                mono = monoPalette,
                error = errorPalette,
                isDark = false,
            ),
        )
    }

    val primaryPalette = MonetTonalPalette.fromHueAndChroma(seedHct.hue, max(36.0, seedHct.chroma))
    val secondaryPalette = MonetTonalPalette.fromHueAndChroma(seedHct.hue, 16.0)
    val tertiaryPalette = MonetTonalPalette.fromHueAndChroma(sanitizeDegrees(seedHct.hue + 60.0), 24.0)
    val neutralPalette = MonetTonalPalette.fromHueAndChroma(seedHct.hue, 6.0)
    val neutralVariantPalette = MonetTonalPalette.fromHueAndChroma(seedHct.hue, 8.0)

    return MonetSchemeBundle(
        seedArgb = seedArgb,
        isMonochrome = false,
        primaryPalette = primaryPalette,
        darkScheme = buildTonalSpotColorScheme(
            primary = primaryPalette,
            secondary = secondaryPalette,
            tertiary = tertiaryPalette,
            neutral = neutralPalette,
            neutralVariant = neutralVariantPalette,
            error = errorPalette,
            isDark = true,
        ),
        lightScheme = buildTonalSpotColorScheme(
            primary = primaryPalette,
            secondary = secondaryPalette,
            tertiary = tertiaryPalette,
            neutral = neutralPalette,
            neutralVariant = neutralVariantPalette,
            error = errorPalette,
            isDark = false,
        ),
    )
}

/**
 * Steps along [primaryPalette] tone so foreground accents (seekbar active track, shuffle/repeat
 * icons) preserve the exact Monet hue while clearing [minContrast] against [bgArgb].
 */
internal fun resolveContrastSafeAccent(
    primaryPalette: MonetTonalPalette,
    isDarkPolarity: Boolean,
    isMonochrome: Boolean,
    bgArgb: Int,
    minContrast: Double = MONET_MIN_ACCENT_CONTRAST,
): Color {
    val startTone = when {
        isMonochrome && isDarkPolarity -> 100
        isMonochrome -> 0
        isDarkPolarity -> 80
        else -> 40
    }
    val initialArgb = primaryPalette.tone(startTone)
    if (contrastRatio(initialArgb, bgArgb) >= minContrast) {
        return Color(initialArgb)
    }

    var bestArgb = initialArgb
    var bestContrast = contrastRatio(initialArgb, bgArgb)
    if (isDarkPolarity) {
        var tone = startTone + 4
        while (tone <= 100) {
            val candidate = primaryPalette.tone(tone)
            val ratio = contrastRatio(candidate, bgArgb)
            if (ratio >= minContrast) return Color(candidate)
            if (ratio > bestContrast) {
                bestContrast = ratio
                bestArgb = candidate
            }
            if (tone == 100) break
            tone = min(100, tone + 4)
        }
    } else {
        var tone = startTone - 4
        while (tone >= 0) {
            val candidate = primaryPalette.tone(tone)
            val ratio = contrastRatio(candidate, bgArgb)
            if (ratio >= minContrast) return Color(candidate)
            if (ratio > bestContrast) {
                bestContrast = ratio
                bestArgb = candidate
            }
            if (tone == 0) break
            tone = max(0, tone - 4)
        }
    }
    return Color(bestArgb)
}

private fun buildTonalSpotColorScheme(
    primary: MonetTonalPalette,
    secondary: MonetTonalPalette,
    tertiary: MonetTonalPalette,
    neutral: MonetTonalPalette,
    neutralVariant: MonetTonalPalette,
    error: MonetTonalPalette,
    isDark: Boolean,
): ColorScheme = if (isDark) {
    darkColorScheme(
        primary = primary.color(80),
        onPrimary = primary.color(20),
        primaryContainer = primary.color(30),
        onPrimaryContainer = primary.color(90),
        inversePrimary = primary.color(40),
        secondary = secondary.color(80),
        onSecondary = secondary.color(20),
        secondaryContainer = secondary.color(30),
        onSecondaryContainer = secondary.color(90),
        tertiary = tertiary.color(80),
        onTertiary = tertiary.color(20),
        tertiaryContainer = tertiary.color(30),
        onTertiaryContainer = tertiary.color(90),
        background = neutral.color(6),
        onBackground = neutral.color(90),
        surface = neutral.color(6),
        onSurface = neutral.color(90),
        surfaceVariant = neutralVariant.color(30),
        onSurfaceVariant = neutralVariant.color(80),
        surfaceTint = primary.color(80),
        inverseSurface = neutral.color(90),
        inverseOnSurface = neutral.color(20),
        error = error.color(80),
        onError = error.color(20),
        errorContainer = error.color(30),
        onErrorContainer = error.color(90),
        outline = neutralVariant.color(60),
        outlineVariant = neutralVariant.color(30),
        scrim = neutral.color(0),
        surfaceBright = neutral.color(24),
        surfaceDim = neutral.color(6),
        surfaceContainerLowest = neutral.color(4),
        surfaceContainerLow = neutral.color(10),
        surfaceContainer = neutral.color(12),
        surfaceContainerHigh = neutral.color(17),
        surfaceContainerHighest = neutral.color(22),
        primaryFixed = primary.color(90),
        primaryFixedDim = primary.color(80),
        onPrimaryFixed = primary.color(10),
        onPrimaryFixedVariant = primary.color(30),
        secondaryFixed = secondary.color(90),
        secondaryFixedDim = secondary.color(80),
        onSecondaryFixed = secondary.color(10),
        onSecondaryFixedVariant = secondary.color(30),
        tertiaryFixed = tertiary.color(90),
        tertiaryFixedDim = tertiary.color(80),
        onTertiaryFixed = tertiary.color(10),
        onTertiaryFixedVariant = tertiary.color(30),
    )
} else {
    lightColorScheme(
        primary = primary.color(40),
        onPrimary = primary.color(100),
        primaryContainer = primary.color(90),
        onPrimaryContainer = primary.color(10),
        inversePrimary = primary.color(80),
        secondary = secondary.color(40),
        onSecondary = secondary.color(100),
        secondaryContainer = secondary.color(90),
        onSecondaryContainer = secondary.color(10),
        tertiary = tertiary.color(40),
        onTertiary = tertiary.color(100),
        tertiaryContainer = tertiary.color(90),
        onTertiaryContainer = tertiary.color(10),
        background = neutral.color(98),
        onBackground = neutral.color(10),
        surface = neutral.color(98),
        onSurface = neutral.color(10),
        surfaceVariant = neutralVariant.color(90),
        onSurfaceVariant = neutralVariant.color(30),
        surfaceTint = primary.color(40),
        inverseSurface = neutral.color(20),
        inverseOnSurface = neutral.color(95),
        error = error.color(40),
        onError = error.color(100),
        errorContainer = error.color(90),
        onErrorContainer = error.color(10),
        outline = neutralVariant.color(50),
        outlineVariant = neutralVariant.color(80),
        scrim = neutral.color(0),
        surfaceBright = neutral.color(98),
        surfaceDim = neutral.color(87),
        surfaceContainerLowest = neutral.color(100),
        surfaceContainerLow = neutral.color(96),
        surfaceContainer = neutral.color(94),
        surfaceContainerHigh = neutral.color(92),
        surfaceContainerHighest = neutral.color(90),
        primaryFixed = primary.color(90),
        primaryFixedDim = primary.color(80),
        onPrimaryFixed = primary.color(10),
        onPrimaryFixedVariant = primary.color(30),
        secondaryFixed = secondary.color(90),
        secondaryFixedDim = secondary.color(80),
        onSecondaryFixed = secondary.color(10),
        onSecondaryFixedVariant = secondary.color(30),
        tertiaryFixed = tertiary.color(90),
        tertiaryFixedDim = tertiary.color(80),
        onTertiaryFixed = tertiary.color(10),
        onTertiaryFixedVariant = tertiary.color(30),
    )
}

private fun buildMonochromeColorScheme(
    mono: MonetTonalPalette,
    error: MonetTonalPalette,
    isDark: Boolean,
): ColorScheme = if (isDark) {
    darkColorScheme(
        primary = mono.color(100),
        onPrimary = mono.color(10),
        primaryContainer = mono.color(85),
        onPrimaryContainer = mono.color(0),
        inversePrimary = mono.color(40),
        secondary = mono.color(80),
        onSecondary = mono.color(10),
        secondaryContainer = mono.color(30),
        onSecondaryContainer = mono.color(90),
        tertiary = mono.color(90),
        onTertiary = mono.color(10),
        tertiaryContainer = mono.color(60),
        onTertiaryContainer = mono.color(0),
        background = mono.color(6),
        onBackground = mono.color(90),
        surface = mono.color(6),
        onSurface = mono.color(90),
        surfaceVariant = mono.color(30),
        onSurfaceVariant = mono.color(80),
        surfaceTint = mono.color(100),
        inverseSurface = mono.color(90),
        inverseOnSurface = mono.color(20),
        error = error.color(80),
        onError = error.color(20),
        errorContainer = error.color(30),
        onErrorContainer = error.color(90),
        outline = mono.color(60),
        outlineVariant = mono.color(30),
        scrim = mono.color(0),
        surfaceBright = mono.color(24),
        surfaceDim = mono.color(6),
        surfaceContainerLowest = mono.color(4),
        surfaceContainerLow = mono.color(10),
        surfaceContainer = mono.color(12),
        surfaceContainerHigh = mono.color(17),
        surfaceContainerHighest = mono.color(22),
        primaryFixed = mono.color(40),
        primaryFixedDim = mono.color(30),
        onPrimaryFixed = mono.color(100),
        onPrimaryFixedVariant = mono.color(90),
        secondaryFixed = mono.color(80),
        secondaryFixedDim = mono.color(70),
        onSecondaryFixed = mono.color(10),
        onSecondaryFixedVariant = mono.color(30),
        tertiaryFixed = mono.color(40),
        tertiaryFixedDim = mono.color(30),
        onTertiaryFixed = mono.color(100),
        onTertiaryFixedVariant = mono.color(90),
    )
} else {
    lightColorScheme(
        primary = mono.color(0),
        onPrimary = mono.color(100),
        primaryContainer = mono.color(85),
        onPrimaryContainer = mono.color(0),
        inversePrimary = mono.color(80),
        secondary = mono.color(40),
        onSecondary = mono.color(100),
        secondaryContainer = mono.color(85),
        onSecondaryContainer = mono.color(10),
        tertiary = mono.color(25),
        onTertiary = mono.color(90),
        tertiaryContainer = mono.color(49),
        onTertiaryContainer = mono.color(100),
        background = mono.color(98),
        onBackground = mono.color(10),
        surface = mono.color(98),
        onSurface = mono.color(10),
        surfaceVariant = mono.color(90),
        onSurfaceVariant = mono.color(30),
        surfaceTint = mono.color(0),
        inverseSurface = mono.color(20),
        inverseOnSurface = mono.color(95),
        error = error.color(40),
        onError = error.color(100),
        errorContainer = error.color(90),
        onErrorContainer = error.color(10),
        outline = mono.color(50),
        outlineVariant = mono.color(80),
        scrim = mono.color(0),
        surfaceBright = mono.color(98),
        surfaceDim = mono.color(87),
        surfaceContainerLowest = mono.color(100),
        surfaceContainerLow = mono.color(96),
        surfaceContainer = mono.color(94),
        surfaceContainerHigh = mono.color(92),
        surfaceContainerHighest = mono.color(90),
        primaryFixed = mono.color(40),
        primaryFixedDim = mono.color(30),
        onPrimaryFixed = mono.color(100),
        onPrimaryFixedVariant = mono.color(90),
        secondaryFixed = mono.color(80),
        secondaryFixedDim = mono.color(70),
        onSecondaryFixed = mono.color(10),
        onSecondaryFixedVariant = mono.color(30),
        tertiaryFixed = mono.color(40),
        tertiaryFixedDim = mono.color(30),
        onTertiaryFixed = mono.color(100),
        onTertiaryFixedVariant = mono.color(90),
    )
}

// ═══ CAM16 & HCT Conversion ═══

private object DefaultViewingConditions {
    const val C: Double = 0.69
    const val NC: Double = 1.0
    val aw: Double
    val nbb: Double
    val ncb: Double
    val rgbD: DoubleArray
    val fl: Double
    val flRoot: Double
    val z: Double

    init {
        val adaptingLuminance = (200.0 / PI) * yFromLstar(50.0) / 100.0
        val f = 1.0
        val rW = (0.401288 * WHITE_D65_X) + (0.650173 * WHITE_D65_Y) - (0.051461 * WHITE_D65_Z)
        val gW = (-0.250268 * WHITE_D65_X) + (1.204414 * WHITE_D65_Y) + (0.045854 * WHITE_D65_Z)
        val bW = (-0.002079 * WHITE_D65_X) + (0.048952 * WHITE_D65_Y) + (0.953127 * WHITE_D65_Z)
        val d = (f * (1.0 - ((1.0 / 3.6) * exp((-adaptingLuminance - 42.0) / 92.0)))).coerceIn(0.0, 1.0)
        val rD = (d * (100.0 / rW)) + (1.0 - d)
        val gD = (d * (100.0 / gW)) + (1.0 - d)
        val bD = (d * (100.0 / bW)) + (1.0 - d)
        rgbD = doubleArrayOf(rD, gD, bD)

        val k = 1.0 / ((5.0 * adaptingLuminance) + 1.0)
        val k4 = k * k * k * k
        val k4F = 1.0 - k4
        fl = (k4 * adaptingLuminance) + (0.1 * k4F * k4F * cbrt(5.0 * adaptingLuminance))
        flRoot = fl.pow(0.25)

        val n = yFromLstar(50.0) / WHITE_D65_Y
        z = 1.48 + sqrt(n)
        nbb = 0.725 / n.pow(0.2)
        ncb = nbb

        val rAF = ((fl * rD * rW) / 100.0).pow(0.42)
        val gAF = ((fl * gD * gW) / 100.0).pow(0.42)
        val bAF = ((fl * bD * bW) / 100.0).pow(0.42)
        val rA = (400.0 * rAF) / (rAF + 27.13)
        val gA = (400.0 * gAF) / (gAF + 27.13)
        val bA = (400.0 * bAF) / (bAF + 27.13)
        aw = (((2.0 * rA) + gA + (0.05 * bA)) * nbb)
    }
}

internal fun hctFromArgb(argb: Int): HctColor {
    val rLin = srgbByteToLin100((argb ushr 16) and 0xFF)
    val gLin = srgbByteToLin100((argb ushr 8) and 0xFF)
    val bLin = srgbByteToLin100(argb and 0xFF)

    val x = (0.41233895 * rLin) + (0.35762064 * gLin) + (0.18051042 * bLin)
    val y = (0.2126 * rLin) + (0.7152 * gLin) + (0.0722 * bLin)
    val z = (0.01932141 * rLin) + (0.11916382 * gLin) + (0.95034478 * bLin)

    val rC = (0.401288 * x) + (0.650173 * y) - (0.051461 * z)
    val gC = (-0.250268 * x) + (1.204414 * y) + (0.045854 * z)
    val bC = (-0.002079 * x) + (0.048952 * y) + (0.953127 * z)

    val vc = DefaultViewingConditions
    val rD = vc.rgbD[0] * rC
    val gD = vc.rgbD[1] * gC
    val bD = vc.rgbD[2] * bC

    val rAF = ((vc.fl * abs(rD)) / 100.0).pow(0.42)
    val gAF = ((vc.fl * abs(gD)) / 100.0).pow(0.42)
    val bAF = ((vc.fl * abs(bD)) / 100.0).pow(0.42)
    val rA = (sign(rD) * 400.0 * rAF) / (rAF + 27.13)
    val gA = (sign(gD) * 400.0 * gAF) / (gAF + 27.13)
    val bA = (sign(bD) * 400.0 * bAF) / (bAF + 27.13)

    val redness = ((11.0 * rA) + (-12.0 * gA) + bA) / 11.0
    val yellowness = ((rA + gA) - (2.0 * bA)) / 9.0
    val u = ((20.0 * rA) + (20.0 * gA) + (21.0 * bA)) / 20.0
    val p2 = ((40.0 * rA) + (20.0 * gA) + bA) / 20.0

    val atanDegrees = (atan2(yellowness, redness) * 180.0) / PI
    val hue = sanitizeDegrees(atanDegrees)
    val achromaticResponse = p2 * vc.nbb
    val j = 100.0 * (achromaticResponse / vc.aw).pow(vc.C * vc.z)

    val huePrime = if (hue < 20.14) hue + 360.0 else hue
    val eHue = 0.25 * (cos(((huePrime * PI) / 180.0) + 2.0) + 3.8)
    val p1 = (50000.0 / 13.0) * eHue * vc.NC * vc.ncb
    val t = (p1 * hypot(redness, yellowness)) / (u + 0.305)
    val alpha = (1.64 - 0.29.pow(WHITE_D65_Y / 100.0)).pow(0.73) * t.pow(0.9)
    val chroma = alpha * sqrt(j / 100.0)
    val tone = lstarFromY(y)

    return HctColor(hue = hue, chroma = chroma, tone = tone, argb = argb)
}

internal fun solveHctToArgb(
    hueDegrees: Double,
    chroma: Double,
    tone: Double,
): Int {
    if ((chroma < 0.0001) || (tone < 0.0001) || (tone > 99.9999)) {
        return argbFromLstar(tone)
    }
    val hue = sanitizeDegrees(hueDegrees)
    val hueRad = (hue * PI) / 180.0
    val y = yFromLstar(tone)
    val exact = findResultByJ(hueRad, chroma, y)
    if (exact != 0) return exact
    val linRgb = bisectToLimit(y, hueRad)
    return linearRgbToArgb(linRgb[0], linRgb[1], linRgb[2])
}

// ═══ Exact sRGB-Cube HCT Solver ═══

private fun findResultByJ(
    hueRad: Double,
    chroma: Double,
    y: Double,
): Int {
    var j = chroma
    var low = 0.0
    var high = 100.0
    var bestLin: DoubleArray? = null
    var bestDeltaY = Double.MAX_VALUE
    var first = true

    while (abs(low - high) > SOLVER_J_EPSILON) {
        val mid = low + ((high - low) / 2.0)
        if (first) {
            first = false
            j = mid
        } else {
            j = mid
        }
        val lin = solveLinearRgbFromJch(j, chroma, hueRad)
        val possibleY = (0.2126 * lin[0]) + (0.7152 * lin[1]) + (0.0722 * lin[2])
        val deltaY = abs(y - possibleY)
        if (deltaY < SOLVER_Y_EPSILON) {
            if (isInLinearRgbGamut(lin)) {
                return linearRgbToArgb(lin[0], lin[1], lin[2])
            }
            return 0
        }
        if (deltaY < bestDeltaY) {
            bestDeltaY = deltaY
            bestLin = lin
        }
        if (possibleY < y) {
            low = mid
        } else {
            high = mid
        }
    }
    val candidate = bestLin ?: return 0
    return if (isInLinearRgbGamut(candidate) && (bestDeltaY < 0.05)) {
        linearRgbToArgb(candidate[0], candidate[1], candidate[2])
    } else {
        0
    }
}

private fun solveLinearRgbFromJch(
    j: Double,
    chroma: Double,
    hueRad: Double,
): DoubleArray {
    val vc = DefaultViewingConditions
    val jRoot = sqrt(j / 100.0)
    val n = yFromLstar(50.0) / WHITE_D65_Y
    val alpha = if (jRoot > 0.0) chroma / jRoot else 0.0
    val t = (alpha / (1.64 - 0.29.pow(n)).pow(0.73)).pow(1.0 / 0.9)
    val ac = vc.aw * (j / 100.0).pow(1.0 / (vc.C * vc.z))
    val p2 = ac / vc.nbb

    val hDeg = sanitizeDegrees((hueRad * 180.0) / PI)
    val hPrime = if (hDeg < 20.14) hDeg + 360.0 else hDeg
    val eHue = 0.25 * (cos(((hPrime * PI) / 180.0) + 2.0) + 3.8)
    val p1 = (50000.0 / 13.0) * eHue * vc.NC * vc.ncb

    val gamma = (23.0 * (p2 + 0.305) * t) / ((23.0 * p1) + (11.0 * t * cos(hueRad)) + (108.0 * t * sin(hueRad)))
    val a = gamma * cos(hueRad)
    val b = gamma * sin(hueRad)

    val rA = ((460.0 * p2) + (451.0 * a) + (288.0 * b)) / 1403.0
    val gA = ((460.0 * p2) - (891.0 * a) - (261.0 * b)) / 1403.0
    val bA = ((460.0 * p2) - (220.0 * a) - (6300.0 * b)) / 1403.0

    val rLinC = inverseAdapted(rA, vc.rgbD[0], vc.fl)
    val gLinC = inverseAdapted(gA, vc.rgbD[1], vc.fl)
    val bLinC = inverseAdapted(bA, vc.rgbD[2], vc.fl)

    val x = (1.86206786 * rLinC) - (1.01125463 * gLinC) + (0.14918677 * bLinC)
    val y = (0.38752654 * rLinC) + (0.62144744 * gLinC) - (0.00897398 * bLinC)
    val z = (-0.01584150 * rLinC) - (0.03412294 * gLinC) + (1.04996444 * bLinC)

    val r = (3.2413774792388685 * x) - (1.5376652402851851 * y) - (0.49885366846268053 * z)
    val g = (-0.9691452513005321 * x) + (1.8758853451067872 * y) + (0.04156585616912061 * z)
    val bl = (0.05562093689691305 * x) - (0.20395524564742123 * y) + (1.0571799111220335 * z)
    return doubleArrayOf(r, g, bl)
}

private fun inverseAdapted(adapted: Double, d: Double, fl: Double): Double {
    val denom = max(1e-6, 400.0 - abs(adapted))
    val base = max(0.0, (27.13 * abs(adapted)) / denom)
    return sign(adapted) * (100.0 / fl) * base.pow(1.0 / 0.42) / d
}

private fun bisectToLimit(y: Double, targetHueRad: Double): DoubleArray {
    val segment = findGamutSegment(y, targetHueRad)
    var left = segment[0]
    var right = segment[1]
    if ((abs(left[0] - right[0]) + abs(left[1] - right[1]) + abs(left[2] - right[2])) < 1e-6) {
        return left
    }
    var leftHue = hueOf(left)
    var mid = left
    repeat(32) {
        mid = doubleArrayOf(
            (left[0] + right[0]) * 0.5,
            (left[1] + right[1]) * 0.5,
            (left[2] + right[2]) * 0.5,
        )
        val midHue = hueOf(mid)
        if (isAngleBetween(targetHueRad, leftHue, midHue)) {
            right = mid
        } else {
            left = mid
            leftHue = midHue
        }
    }
    return mid
}

private fun findGamutSegment(y: Double, targetHueRad: Double): Array<DoubleArray> {
    val vertices = ArrayList<DoubleArray>(12)
    val pairs = arrayOf(
        intArrayOf(0, 0, 0),
        intArrayOf(0, 0, 1),
        intArrayOf(0, 1, 0),
        intArrayOf(0, 1, 1),
        intArrayOf(1, 0, 0),
        intArrayOf(1, 0, 1),
        intArrayOf(1, 1, 0),
        intArrayOf(1, 1, 1),
        intArrayOf(2, 0, 0),
        intArrayOf(2, 0, 1),
        intArrayOf(2, 1, 0),
        intArrayOf(2, 1, 1),
    )
    for (p in pairs) {
        val pt = intersectLineWithYPlane(p[0], p[1], p[2], y)
        if (pt != null) vertices.add(pt)
    }
    if (vertices.size < 2) {
        return arrayOf(doubleArrayOf(y, y, y), doubleArrayOf(y, y, y))
    }
    val ordered = sortVerticesCounterClockwise(vertices, y)
    for (i in ordered.indices) {
        val a = ordered[i]
        val b = ordered[(i + 1) % ordered.size]
        val hA = hueOf(a)
        val hB = hueOf(b)
        if (isAngleBetween(targetHueRad, hA, hB)) {
            return arrayOf(a, b)
        }
    }
    return arrayOf(ordered[0], ordered[1])
}

private fun intersectLineWithYPlane(
    freeAxis: Int,
    v1: Int,
    v2: Int,
    y: Double,
): DoubleArray? {
    val weights = doubleArrayOf(0.2126, 0.7152, 0.0722)
    val fixed = DoubleArray(3)
    var otherSum = 0.0
    var seenFirst = false
    for (axis in 0 until 3) {
        if (axis == freeAxis) continue
        val bit = if (!seenFirst) v1 else v2
        seenFirst = true
        val valChannel = bit * 100.0
        fixed[axis] = valChannel
        otherSum += weights[axis] * valChannel
    }
    val freeVal = (y - otherSum) / weights[freeAxis]
    if ((freeVal < -1e-6) || (freeVal > 100.0 + 1e-6)) return null
    fixed[freeAxis] = freeVal.coerceIn(0.0, 100.0)
    return fixed
}

private fun sortVerticesCounterClockwise(
    vertices: List<DoubleArray>,
    y: Double,
): List<DoubleArray> {
    val deduped = ArrayList<DoubleArray>(vertices.size)
    for (v in vertices) {
        val duplicate = deduped.any {
            (abs(it[0] - v[0]) < 1e-4) && (abs(it[1] - v[1]) < 1e-4) && (abs(it[2] - v[2]) < 1e-4)
        }
        if (!duplicate) deduped.add(v)
    }
    if (deduped.size <= 2) return deduped
    return deduped.sortedBy { pt ->
        val dr = pt[0] - y
        val dg = pt[1] - y
        val db = pt[2] - y
        if ((abs(dr) < 1e-6) && (abs(dg) < 1e-6) && (abs(db) < 1e-6)) 0.0 else hueOf(pt)
    }
}

private fun hueOf(lin: DoubleArray): Double {
    val r = lin[0]
    val g = lin[1]
    val bl = lin[2]
    val x = (0.41233895 * r) + (0.35762064 * g) + (0.18051042 * bl)
    val y = (0.2126 * r) + (0.7152 * g) + (0.0722 * bl)
    val z = (0.01932141 * r) + (0.11916382 * g) + (0.95034478 * bl)

    val rC = (0.401288 * x) + (0.650173 * y) - (0.051461 * z)
    val gC = (-0.250268 * x) + (1.204414 * y) + (0.045854 * z)
    val bC = (-0.002079 * x) + (0.048952 * y) + (0.953127 * z)

    val vc = DefaultViewingConditions
    val rD = vc.rgbD[0] * rC
    val gD = vc.rgbD[1] * gC
    val bD = vc.rgbD[2] * bC

    val rAF = ((vc.fl * abs(rD)) / 100.0).pow(0.42)
    val gAF = ((vc.fl * abs(gD)) / 100.0).pow(0.42)
    val bAF = ((vc.fl * abs(bD)) / 100.0).pow(0.42)
    val rA = (sign(rD) * 400.0 * rAF) / (rAF + 27.13)
    val gA = (sign(gD) * 400.0 * gAF) / (gAF + 27.13)
    val bA = (sign(bD) * 400.0 * bAF) / (bAF + 27.13)

    val redness = ((11.0 * rA) + (-12.0 * gA) + bA) / 11.0
    val yellowness = ((rA + gA) - (2.0 * bA)) / 9.0
    return atan2(yellowness, redness)
}

private fun isAngleBetween(angle: Double, start: Double, end: Double): Boolean {
    val twoPi = 2.0 * PI
    val normAngle = ((angle % twoPi) + twoPi) % twoPi
    val normStart = ((start % twoPi) + twoPi) % twoPi
    val normEnd = ((end % twoPi) + twoPi) % twoPi
    val span = (normEnd - normStart + twoPi) % twoPi
    if (span > PI) {
        return ((normStart - normAngle + twoPi) % twoPi) <= ((normStart - normEnd + twoPi) % twoPi)
    }
    return ((normAngle - normStart + twoPi) % twoPi) <= span
}

// ═══ Low-Level Color Math ═══

private fun isInLinearRgbGamut(lin: DoubleArray): Boolean =
    (lin[0] in -GAMUT_TOLERANCE..(GAMUT_MAX_CHANNEL + GAMUT_TOLERANCE)) &&
        (lin[1] in -GAMUT_TOLERANCE..(GAMUT_MAX_CHANNEL + GAMUT_TOLERANCE)) &&
        (lin[2] in -GAMUT_TOLERANCE..(GAMUT_MAX_CHANNEL + GAMUT_TOLERANCE))

private fun sanitizeDegrees(degrees: Double): Double {
    val mod = degrees % 360.0
    return if (mod < 0.0) mod + 360.0 else mod
}

private fun srgbByteToLin100(channelByte: Int): Double {
    val normalized = (channelByte and 0xFF) / 255.0
    val linear = if (normalized <= 0.040449936) {
        normalized / 12.92
    } else {
        ((normalized + 0.055) / 1.055).pow(2.4)
    }
    return linear * 100.0
}

private fun lin100ToSrgbByte(lin100: Double): Int {
    val normalized = (lin100 / 100.0).coerceIn(0.0, 1.0)
    val srgb = if (normalized <= 0.0031308) {
        12.92 * normalized
    } else {
        (1.055 * normalized.pow(1.0 / 2.4)) - 0.055
    }
    return (srgb * 255.0).roundToInt().coerceIn(0, 255)
}

private fun linearRgbToArgb(r: Double, g: Double, b: Double): Int {
    val rByte = lin100ToSrgbByte(r)
    val gByte = lin100ToSrgbByte(g)
    val bByte = lin100ToSrgbByte(b)
    return (0xFF shl 24) or (rByte shl 16) or (gByte shl 8) or bByte
}

private fun argbFromLstar(lstar: Double): Int {
    val y = yFromLstar(lstar)
    val component = lin100ToSrgbByte(y)
    return (0xFF shl 24) or (component shl 16) or (component shl 8) or component
}

private fun yFromLstar(lstar: Double): Double {
    val clamped = lstar.coerceIn(0.0, 100.0)
    return if (clamped > 8.0) {
        val ft = (clamped + 16.0) / 116.0
        ft * ft * ft * 100.0
    } else {
        (clamped / LAB_KAPPA) * 100.0
    }
}

private fun lstarFromY(y: Double): Double {
    val fy = (y / 100.0).coerceAtLeast(0.0)
    return if (fy <= LAB_EPSILON) {
        fy * LAB_KAPPA
    } else {
        (116.0 * cbrt(fy)) - 16.0
    }
}
