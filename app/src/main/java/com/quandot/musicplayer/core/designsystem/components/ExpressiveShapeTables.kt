/**
 * ExpressiveShapeTables — Precomputed Material 3 Expressive LoadingIndicator shape tables and trig lookup arrays.
 *
 * @remarks
 * Precomputes normalized radius tables for 7 Material 3 Expressive shapes
 * (SoftBurst -> Cookie9Sided -> Pentagon -> Pill -> Sunny -> Cookie4Sided -> Oval)
 * and pre-populates sine/cosine lookup tables for 72 sample points to enable zero-allocation
 * shape morphing on Compose Canvas.
 *
 * @see ExpressiveLoadingIndicator
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// ═══ Layout & Animation Constants ═══
internal const val SAMPLE_COUNT: Int = 72
internal const val MORPH_INTERVAL_MS: Long = 650L
internal const val CONTINUOUS_ROTATION_DEG_PER_SEC: Float = 50f / (MORPH_INTERVAL_MS / 1000f)
internal const val MORPH_TWIST_DEGREES: Float = 90f
internal const val MAX_NORMALIZED_RADIUS: Float = 0.92f
internal val DEFAULT_INDICATOR_SIZE: Dp = 48.dp

// ═══ Precomputed Expressive Shape Tables ═══

/**
 * Precalculated trigonometric tables and normalized radius arrays for Material 3 Expressive loading morphs.
 */
internal object ExpressiveShapeTables {
    val cosTable = FloatArray(SAMPLE_COUNT)
    val sinTable = FloatArray(SAMPLE_COUNT)
    val shapes: Array<FloatArray>

    init {
        val twoPi = 2.0 * PI
        for (i in 0 until SAMPLE_COUNT) {
            val theta = (twoPi * i) / SAMPLE_COUNT
            cosTable[i] = cos(theta).toFloat()
            sinTable[i] = sin(theta).toFloat()
        }

        shapes = arrayOf(
            normalize(buildSoftBurst()),
            normalize(buildCookie9Sided()),
            normalize(buildRoundedPentagon()),
            normalize(buildPill()),
            normalize(buildSunny()),
            normalize(buildCookie4Sided()),
            normalize(buildOval()),
        )
    }

    private fun normalize(radii: FloatArray): FloatArray {
        var maxR = 0.0001f
        for (r in radii) {
            if (r > maxR) maxR = r
        }
        val scale = MAX_NORMALIZED_RADIUS / maxR
        for (i in radii.indices) {
            radii[i] *= scale
        }
        return radii
    }

    private fun buildSoftBurst(): FloatArray = FloatArray(SAMPLE_COUNT) { i ->
        val theta = (2.0 * PI * i) / SAMPLE_COUNT
        ((0.84 + (0.145 * cos(10.0 * theta))) - (0.018 * cos(20.0 * theta))).toFloat()
    }

    private fun buildCookie9Sided(): FloatArray = FloatArray(SAMPLE_COUNT) { i ->
        val theta = (2.0 * PI * i) / SAMPLE_COUNT
        ((0.89 + (0.11 * cos(9.0 * theta))) - (0.024 * cos(18.0 * theta))).toFloat()
    }

    private fun buildRoundedPentagon(): FloatArray = FloatArray(SAMPLE_COUNT) { i ->
        val theta = (2.0 * PI * i) / SAMPLE_COUNT
        val p = 8.0
        var sum = 0.0
        for (j in 0 until 5) {
            val normalAngle = ((2.0 * PI * j) / 5.0) - (PI / 2.0)
            val proj = max(0.0, cos(theta - normalAngle))
            sum += proj.pow(p)
        }
        val support = sum.pow(1.0 / p).coerceAtLeast(0.001)
        (1.0 / support).toFloat()
    }

    private fun buildPill(): FloatArray = FloatArray(SAMPLE_COUNT) { i ->
        val theta = (2.0 * PI * i) / SAMPLE_COUNT
        val cosT = abs(cos(theta))
        val sinT = abs(sin(theta))
        val halfStraight = 0.34
        val capRadius = 0.66
        val r = if ((sinT > 1e-6) && (((capRadius / sinT) * cosT) <= halfStraight)) {
            capRadius / sinT
        } else {
            val b = halfStraight * cosT
            val disc = ((b * b) - ((halfStraight * halfStraight) - (capRadius * capRadius))).coerceAtLeast(0.0)
            b + sqrt(disc)
        }
        r.toFloat()
    }

    private fun buildSunny(): FloatArray = FloatArray(SAMPLE_COUNT) { i ->
        val theta = (2.0 * PI * i) / SAMPLE_COUNT
        ((0.845 + (0.155 * cos(8.0 * theta))) - (0.024 * cos(16.0 * theta))).toFloat()
    }

    private fun buildCookie4Sided(): FloatArray = FloatArray(SAMPLE_COUNT) { i ->
        val theta = (2.0 * PI * i) / SAMPLE_COUNT
        ((0.82 + (0.185 * cos(4.0 * theta))) - (0.036 * cos(8.0 * theta))).toFloat()
    }

    private fun buildOval(): FloatArray = FloatArray(SAMPLE_COUNT) { i ->
        val theta = (2.0 * PI * i) / SAMPLE_COUNT
        val a = 1.0
        val b = 0.72
        val cosT = cos(theta)
        val sinT = sin(theta)
        ((a * b) / sqrt(((b * cosT) * (b * cosT)) + ((a * sinT) * (a * sinT)))).toFloat()
    }
}
