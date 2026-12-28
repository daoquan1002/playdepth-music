/** CompressorMath — Pure Kotlin parameter definitions, log/linear slider mapping, and step helpers. */
package com.quandot.musicplayer.core.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

// ═══ Constants (Must Match audiophile_dsp.cpp) ═══
const val COMP_MIN_ATTACK_MS = 0.5f
const val COMP_MAX_ATTACK_MS = 200.0f
const val COMP_DEFAULT_ATTACK_MS = 10.0f

const val COMP_MIN_RELEASE_MS = 10.0f
const val COMP_MAX_RELEASE_MS = 2000.0f
const val COMP_DEFAULT_RELEASE_MS = 120.0f

const val COMP_MIN_RATIO = 1.0f
const val COMP_MAX_RATIO = 20.0f
const val COMP_DEFAULT_RATIO = 2.0f

const val COMP_MIN_FREQ_HZ = 20.0f
const val COMP_MAX_FREQ_HZ = 20_000.0f
const val COMP_DEFAULT_FREQ_HZ = 20_000.0f

const val COMP_MIN_THRESHOLD_DB = -60.0f
const val COMP_MAX_THRESHOLD_DB = 0.0f
const val COMP_DEFAULT_THRESHOLD_DB = -18.0f

const val COMP_MIN_GAIN_DB = 0.0f
const val COMP_MAX_GAIN_DB = 24.0f
const val COMP_DEFAULT_GAIN_DB = 0.0f

private const val COMP_FREQ_LOG_STEP_FRACTION = 0.025f
private const val COMP_RATIO_STEP_THRESHOLD = 4.0f
private const val COMP_ATTACK_STEP_THRESHOLD_MS = 10.0f
private const val COMP_RELEASE_STEP_THRESHOLD_MS = 100.0f

// ═══ Parameter Spec & Mapping ═══
enum class CompressorParam(
    val minValue: Float,
    val maxValue: Float,
    val defaultValue: Float,
    val isLogScale: Boolean,
    val decimals: Int,
    val unitSuffix: String,
) {
    ATTACK(COMP_MIN_ATTACK_MS, COMP_MAX_ATTACK_MS, COMP_DEFAULT_ATTACK_MS, isLogScale = true, decimals = 1, unitSuffix = "ms"),
    RELEASE(COMP_MIN_RELEASE_MS, COMP_MAX_RELEASE_MS, COMP_DEFAULT_RELEASE_MS, isLogScale = true, decimals = 0, unitSuffix = "ms"),
    RATIO(COMP_MIN_RATIO, COMP_MAX_RATIO, COMP_DEFAULT_RATIO, isLogScale = true, decimals = 1, unitSuffix = ":1"),
    FREQUENCY(COMP_MIN_FREQ_HZ, COMP_MAX_FREQ_HZ, COMP_DEFAULT_FREQ_HZ, isLogScale = true, decimals = 0, unitSuffix = "Hz"),
    THRESHOLD(COMP_MIN_THRESHOLD_DB, COMP_MAX_THRESHOLD_DB, COMP_DEFAULT_THRESHOLD_DB, isLogScale = false, decimals = 1, unitSuffix = "dB"),
    GAIN(COMP_MIN_GAIN_DB, COMP_MAX_GAIN_DB, COMP_DEFAULT_GAIN_DB, isLogScale = false, decimals = 1, unitSuffix = "dB"),
    ;

    fun clamp(value: Float): Float =
        (if (value.isFinite()) value else defaultValue).coerceIn(minValue, maxValue)

    fun valueToFraction(value: Float): Float {
        val safe = clamp(value)
        if (!isLogScale) {
            return ((safe - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
        }
        val logMin = ln(minValue.toDouble())
        val logMax = ln(maxValue.toDouble())
        return ((ln(safe.toDouble()) - logMin) / (logMax - logMin)).toFloat().coerceIn(0f, 1f)
    }

    fun fractionToValue(fraction: Float): Float {
        val f = (if (fraction.isFinite()) fraction else valueToFraction(defaultValue)).coerceIn(0f, 1f)
        if (!isLogScale) {
            return clamp(minValue + f * (maxValue - minValue))
        }
        val logMin = ln(minValue.toDouble())
        val logMax = ln(maxValue.toDouble())
        return clamp(exp(logMin + f.toDouble() * (logMax - logMin)).toFloat())
    }
}

// ═══ Public Helpers ═══
fun Float.sanitizeFinite(min: Float, max: Float, fallback: Float): Float =
    (if (isFinite()) this else fallback).coerceIn(min, max)

fun stepCompressorValue(param: CompressorParam, current: Float, direction: Int): Float {
    val sign = if (direction >= 0) 1f else -1f
    val safe = param.clamp(current)
    val next = when (param) {
        CompressorParam.THRESHOLD, CompressorParam.GAIN -> roundToTenths(safe + sign * 0.5f)
        CompressorParam.RATIO -> {
            val step = if (safe < COMP_RATIO_STEP_THRESHOLD || (sign < 0f && safe <= COMP_RATIO_STEP_THRESHOLD)) 0.1f else 0.5f
            roundToTenths(safe + sign * step)
        }
        CompressorParam.ATTACK -> {
            val step = if (safe < COMP_ATTACK_STEP_THRESHOLD_MS || (sign < 0f && safe <= COMP_ATTACK_STEP_THRESHOLD_MS)) 0.5f else 1.0f
            roundToTenths(safe + sign * step)
        }
        CompressorParam.RELEASE -> {
            val step = if (safe < COMP_RELEASE_STEP_THRESHOLD_MS || (sign < 0f && safe <= COMP_RELEASE_STEP_THRESHOLD_MS)) 5.0f else 10.0f
            (safe + sign * step).roundToInt().toFloat()
        }
        CompressorParam.FREQUENCY -> {
            val curFrac = param.valueToFraction(safe)
            param.fractionToValue((curFrac + sign * COMP_FREQ_LOG_STEP_FRACTION).coerceIn(0f, 1f))
                .roundToInt()
                .toFloat()
        }
    }
    return param.clamp(next)
}

fun formatCompressorValue(param: CompressorParam, value: Float): String {
    val safe = param.clamp(value)
    return when (param) {
        CompressorParam.ATTACK -> String.format(Locale.US, "%.1f ms", safe)
        CompressorParam.RELEASE -> String.format(Locale.US, "%.0f ms", safe)
        CompressorParam.RATIO -> String.format(Locale.US, "%.1f:1", safe)
        CompressorParam.FREQUENCY -> if (safe >= 1000f) {
            String.format(Locale.US, "%.1f kHz", safe / 1000f)
        } else {
            String.format(Locale.US, "%.0f Hz", safe)
        }
        CompressorParam.THRESHOLD -> {
            val zeroed = if (abs(safe) < 0.05f) 0f else safe
            String.format(Locale.US, "%.1f dB", zeroed)
        }
        CompressorParam.GAIN -> {
            val zeroed = if (abs(safe) < 0.05f) 0f else safe
            String.format(Locale.US, "+%.1f dB", zeroed)
        }
    }
}

private fun roundToTenths(value: Float): Float = (value * 10f).roundToInt() / 10f
