/** AudioReactiveAnalyzerMath — FFT tables, envelope follower, spectral extractor, and PCM sample decoders. */
@file:OptIn(UnstableApi::class)
package com.quandot.musicplayer.core.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// ═══ Constants ═══
internal const val REACTIVE_FFT_SIZE = 512
internal const val REACTIVE_FFT_HALF = REACTIVE_FFT_SIZE / 2
internal const val ANALYZER_TICK_MS = 14L
internal const val TARGET_ANALYSIS_RATE_HZ = 48_000
internal const val HAL_SLOT_COUNT = 256
internal const val HAL_SLOT_STEP_SAMPLES = 384
internal const val HAL_SLOT_NOMINAL_DT_SEC = 0.008f
internal const val HAL_MAX_SYNC_WINDOW_US = 2_500_000L
internal const val HAL_MAX_INTERP_GAP_US = 50_000L
internal const val HAL_VISUAL_COMPENSATION_US = 8_000L

private const val BASS_LOW_HZ = 20f
private const val LOW_BASS_PROBE_HZ = 40f
private const val MID_BASS_CENTER_HZ = 95f
private const val BASS_HIGH_HZ = 250f
private const val MID_HIGH_HZ = 4_000f
private const val TREBLE_HIGH_HZ = 20_000f

private const val MID_HIGH_BASS_GAIN = 1.45f
private const val MID_HIGH_BASS_KNEE = 0.22f
private const val LOW_BASS_WEIGHT = 0.16f

private const val ATTACK_TAU_SEC = 0.0f
private const val RELEASE_TAU_SEC = 0.068f

private const val LOG_GAIN_BASS = 11.5f
private const val LOG_GAIN_MID = 13.5f
private const val LOG_GAIN_TREBLE = 18.0f
private val INV_LN_ONE_PLUS_BASS = 1f / ln(1f + LOG_GAIN_BASS)
private val INV_LN_ONE_PLUS_MID = 1f / ln(1f + LOG_GAIN_MID)
private val INV_LN_ONE_PLUS_TREBLE = 1f / ln(1f + LOG_GAIN_TREBLE)
private const val AGC_FLOOR = 0.12f
private const val AGC_DECAY_PER_SEC = 0.72f
private const val DYNAMIC_CONTRAST_EXPONENT = 1.85f
internal const val BASS_OUTPUT_BOOST = 1.15f

// ═══ Precomputed FFT Tables ═══
private val HANN_WINDOW = FloatArray(REACTIVE_FFT_SIZE) { i ->
    (0.5 * (1.0 - cos((2.0 * PI * i) / (REACTIVE_FFT_SIZE - 1)))).toFloat()
}

private val BIT_REVERSE = IntArray(REACTIVE_FFT_SIZE).apply {
    val bits = 9
    for (i in 0 until REACTIVE_FFT_SIZE) {
        var x = i
        var rev = 0
        repeat(bits) {
            rev = (rev shl 1) or (x and 1)
            x = x ushr 1
        }
        this[i] = rev
    }
}

private val COS_TABLE = FloatArray(REACTIVE_FFT_HALF) { k -> cos((2.0 * PI * k) / REACTIVE_FFT_SIZE).toFloat() }
private val SIN_TABLE = FloatArray(REACTIVE_FFT_HALF) { k -> (-sin((2.0 * PI * k) / REACTIVE_FFT_SIZE)).toFloat() }

// ═══ Envelope & Spectral Math ═══

/**
 * Asymmetric exponential envelope follower supporting 0 ms instant attack and liquid release.
 */
internal class AsymmetricEnvelopeFollower(
    private val attackTauSec: Float = ATTACK_TAU_SEC,
    private val releaseTauSec: Float = RELEASE_TAU_SEC,
) {
    var bass: Float = 0f
        private set
    var mid: Float = 0f
        private set
    var treble: Float = 0f
        private set

    fun update(targetBass: Float, targetMid: Float, targetTreble: Float, dtSec: Float) {
        val safeDt = if (dtSec.isFinite()) dtSec else HAL_SLOT_NOMINAL_DT_SEC
        val dt = safeDt.coerceIn(0.001f, 0.25f)
        val aAttack = if (attackTauSec <= 0f) 1f else 1f - exp(-dt / attackTauSec)
        val aRelease = if (releaseTauSec <= 0f) 1f else 1f - exp(-dt / releaseTauSec)

        val safeBass = if (targetBass.isFinite()) targetBass.coerceIn(0f, 1f) else 0f
        val safeMid = if (targetMid.isFinite()) targetMid.coerceIn(0f, 1f) else 0f
        val safeTreble = if (targetTreble.isFinite()) targetTreble.coerceIn(0f, 1f) else 0f
        val curBass = if (bass.isFinite()) bass else 0f
        val curMid = if (mid.isFinite()) mid else 0f
        val curTreble = if (treble.isFinite()) treble else 0f

        bass = step(curBass, safeBass, aAttack, aRelease)
        mid = step(curMid, safeMid, aAttack, aRelease)
        treble = step(curTreble, safeTreble, aAttack, aRelease)
    }

    fun reset() {
        bass = 0f
        mid = 0f
        treble = 0f
    }

    private fun step(current: Float, target: Float, aAttack: Float, aRelease: Float): Float {
        val alpha = if (target > current) aAttack else aRelease
        val next = current + ((target - current) * alpha)
        return if (next.isFinite()) next.coerceIn(0f, 1f) else 0f
    }
}

/**
 * Reusable 512-point Radix-2 FFT + adaptive 3-band spectral extractor (zero per-frame heap allocations).
 */
internal class SpectralBandExtractor {
    private val real = FloatArray(REACTIVE_FFT_SIZE)
    private val imag = FloatArray(REACTIVE_FFT_SIZE)
    private val mag = FloatArray(REACTIVE_FFT_HALF)

    private var agcBass = 0.55f
    private var agcMid = 0.50f
    private var agcTreble = 0.45f
    private var cachedLowBassRate = -1
    private var cachedCoeffLow = 0f

    fun extractPcmBands(
        samples: FloatArray,
        sampleRate: Int,
        dtSec: Float,
        outBands: FloatArray,
    ) {
        if ((samples.size < REACTIVE_FFT_SIZE) || (sampleRate <= 0) || (outBands.size < 3)) {
            outBands[0] = 0f
            outBands[1] = 0f
            outBands[2] = 0f
            return
        }

        var mean = 0f
        for (i in 0 until REACTIVE_FFT_SIZE) {
            val s = samples[i]
            if (s.isFinite()) mean += s.coerceIn(-1f, 1f)
        }
        mean /= REACTIVE_FFT_SIZE

        if (sampleRate != cachedLowBassRate) {
            val omegaLow = (2.0 * PI * LOW_BASS_PROBE_HZ) / sampleRate.toDouble()
            cachedCoeffLow = (2.0 * cos(omegaLow)).toFloat()
            cachedLowBassRate = sampleRate
        }
        val coeffLow = cachedCoeffLow
        var gPrev1 = 0f
        var gPrev2 = 0f
        for (i in 0 until REACTIVE_FFT_SIZE) {
            val raw = samples[i]
            val s = if (raw.isFinite()) raw.coerceIn(-1f, 1f) else 0f
            val wSample = (s - mean) * HANN_WINDOW[i]
            val rev = BIT_REVERSE[i]
            real[rev] = wSample
            imag[rev] = 0f
            val cur = (wSample + (coeffLow * gPrev1)) - gPrev2
            gPrev2 = gPrev1
            gPrev1 = cur
        }

        var halfLen = 1
        var step = REACTIVE_FFT_HALF
        while (halfLen < REACTIVE_FFT_SIZE) {
            val fullLen = halfLen shl 1
            var blockStart = 0
            while (blockStart < REACTIVE_FFT_SIZE) {
                var twIdx = 0
                for (k in 0 until halfLen) {
                    val evenIdx = blockStart + k
                    val oddIdx = evenIdx + halfLen
                    val cosW = COS_TABLE[twIdx]
                    val sinW = SIN_TABLE[twIdx]
                    val oRe = real[oddIdx]
                    val oIm = imag[oddIdx]
                    val tRe = (oRe * cosW) - (oIm * sinW)
                    val tIm = (oRe * sinW) + (oIm * cosW)
                    val eRe = real[evenIdx]
                    val eIm = imag[evenIdx]
                    real[oddIdx] = eRe - tRe
                    imag[oddIdx] = eIm - tIm
                    real[evenIdx] = eRe + tRe
                    imag[evenIdx] = eIm + tIm
                    twIdx += step
                }
                blockStart += fullLen
            }
            halfLen = fullLen
            step = step ushr 1
        }

        val normFactor = 2.0f / (REACTIVE_FFT_SIZE * 0.5f)
        for (bin in 1 until REACTIVE_FFT_HALF) {
            val re = real[bin]
            val im = imag[bin]
            mag[bin] = sqrt((re * re) + (im * im)) * normFactor
        }

        val binHz = sampleRate.toFloat() / REACTIVE_FFT_SIZE.toFloat()
        val bassStart = max(1, (BASS_LOW_HZ / binHz).toInt())
        val bassEnd = max(bassStart, min(REACTIVE_FFT_HALF - 1, (BASS_HIGH_HZ / binHz).toInt()))
        val midBassBin = max(bassStart, min(bassEnd, (MID_BASS_CENTER_HZ / binHz).toInt().coerceAtLeast(1)))
        val highBassStart = min(bassEnd, midBassBin + 1)
        val midStart = min(REACTIVE_FFT_HALF - 1, bassEnd + 1)
        val midEnd = max(midStart, min(REACTIVE_FFT_HALF - 1, (MID_HIGH_HZ / binHz).toInt()))
        val trebleStart = min(REACTIVE_FFT_HALF - 1, midEnd + 1)
        val nyquist = sampleRate * 0.5f
        val trebleEnd = max(trebleStart, min(REACTIVE_FFT_HALF - 1, (min(TREBLE_HIGH_HZ, nyquist) / binHz).toInt()))

        val lowPower = (((gPrev1 * gPrev1) + (gPrev2 * gPrev2)) - (coeffLow * gPrev1 * gPrev2)).coerceAtLeast(0f)
        val lowBassRaw = sqrt(lowPower) * normFactor
        val midBassRaw = mag[midBassBin]
        val highBassRaw = if (highBassStart > midBassBin) bandScore(highBassStart, bassEnd) else 0f
        val excessLow = (lowBassRaw - (midBassRaw * 0.85f)).coerceAtLeast(0f)
        val midBassPure = (midBassRaw - (excessLow * 1.15f)).coerceAtLeast(0f)
        val upperBassEnergy = max(midBassPure, highBassRaw)
        val upperBassFocused = upperBassEnergy * MID_HIGH_BASS_GAIN * (upperBassEnergy / (upperBassEnergy + MID_HIGH_BASS_KNEE))
        val weightedBass = max(upperBassFocused, lowBassRaw * LOW_BASS_WEIGHT)

        val fullBassScore = max(bandScore(bassStart, bassEnd), lowBassRaw)
        val rawFullBass = compressLog(fullBassScore, LOG_GAIN_BASS, INV_LN_ONE_PLUS_BASS).let { if (it.isFinite()) it else 0f }
        val rawBass = compressLog(weightedBass, LOG_GAIN_BASS, INV_LN_ONE_PLUS_BASS).let { if (it.isFinite()) it else 0f }
        val rawMid = compressLog(bandScore(midStart, midEnd), LOG_GAIN_MID, INV_LN_ONE_PLUS_MID).let { if (it.isFinite()) it else 0f }
        val rawTreble = compressLog(bandScore(trebleStart, trebleEnd), LOG_GAIN_TREBLE, INV_LN_ONE_PLUS_TREBLE).let { if (it.isFinite()) it else 0f }

        val safeDt = if (dtSec.isFinite()) dtSec else HAL_SLOT_NOMINAL_DT_SEC
        val agcDecay = exp(-safeDt.coerceIn(0.001f, 0.25f) * AGC_DECAY_PER_SEC)
        val prevAgcBass = if (agcBass.isFinite()) agcBass else AGC_FLOOR
        val prevAgcMid = if (agcMid.isFinite()) agcMid else AGC_FLOOR
        val prevAgcTreble = if (agcTreble.isFinite()) agcTreble else AGC_FLOOR
        agcBass = max(rawFullBass, max(AGC_FLOOR, prevAgcBass * agcDecay))
        agcMid = max(rawMid, max(AGC_FLOOR, prevAgcMid * agcDecay))
        agcTreble = max(rawTreble, max(AGC_FLOOR, prevAgcTreble * agcDecay))

        outBands[0] = (shapeEnergy(rawBass / agcBass) * BASS_OUTPUT_BOOST).coerceIn(0f, 1f)
        outBands[1] = shapeEnergy(rawMid / agcMid)
        outBands[2] = shapeEnergy(rawTreble / agcTreble)
    }

    private fun shapeEnergy(normalized: Float): Float =
        if (normalized.isFinite()) normalized.coerceIn(0f, 1f).pow(DYNAMIC_CONTRAST_EXPONENT) else 0f

    fun reset() {
        agcBass = 0.55f
        agcMid = 0.50f
        agcTreble = 0.45f
    }

    private fun bandScore(startBin: Int, endBin: Int): Float {
        if (endBin < startBin) return 0f
        var sumSq = 0f
        var peak = 0f
        val count = (endBin - startBin) + 1
        for (b in startBin..endBin) {
            val v = mag[b]
            sumSq += v * v
            if (v > peak) peak = v
        }
        val rms = sqrt(sumSq / count.toFloat())
        return (0.62f * rms) + (0.38f * peak)
    }

    private fun compressLog(energy: Float, gain: Float, invLnOnePlusGain: Float): Float {
        if (energy <= 1e-6f) return 0f
        return (ln(1f + (gain * energy)) * invLnOnePlusGain).coerceIn(0f, 1f)
    }
}

// ═══ HAL PTS-Synchronized Ring Buffers ═══
internal class HalPcmSlot {
    val samples = FloatArray(REACTIVE_FFT_SIZE)
    @Volatile var ptsUs: Long = C.TIME_UNSET
    @Volatile var effectiveRate: Int = 0
    @Volatile var seq: Long = 0L
}

internal class HalBandSlot {
    @Volatile var ptsUs: Long = C.TIME_UNSET
    @Volatile var bass: Float = 0f
    @Volatile var mid: Float = 0f
    @Volatile var treble: Float = 0f
    @Volatile var epoch: Long = 0L
    @Volatile var seq: Long = 0L
}

// ═══ PCM Sample Decoding Helpers ═══
internal fun bytesPerSampleForEncoding(pcmEncoding: Int): Int = when (pcmEncoding) {
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
    else -> 0
}

internal fun readNormalizedSample(
    buffer: ByteBuffer,
    idx: Int,
    pcmEncoding: Int,
    isLe: Boolean,
): Float = when (pcmEncoding) {
    C.ENCODING_PCM_FLOAT -> {
        val f = if (isLe) buffer.getFloat(idx) else Float.fromBits(readInt32Be(buffer, idx))
        if (f.isFinite()) f.coerceIn(-1f, 1f) else 0f
    }
    C.ENCODING_PCM_16BIT -> {
        val b0 = buffer[idx].toInt() and 0xFF
        val b1 = buffer[idx + 1].toInt()
        ((b1 shl 8) or b0).toFloat() / 32768f
    }
    C.ENCODING_PCM_16BIT_BIG_ENDIAN -> {
        val b0 = buffer[idx].toInt()
        val b1 = buffer[idx + 1].toInt() and 0xFF
        ((b0 shl 8) or b1).toFloat() / 32768f
    }
    C.ENCODING_PCM_24BIT -> {
        val b0 = buffer[idx].toInt() and 0xFF
        val b1 = buffer[idx + 1].toInt() and 0xFF
        val b2 = buffer[idx + 2].toInt()
        ((b2 shl 16) or (b1 shl 8) or b0).toFloat() / 8388608f
    }
    C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
        val b0 = buffer[idx].toInt()
        val b1 = buffer[idx + 1].toInt() and 0xFF
        val b2 = buffer[idx + 2].toInt() and 0xFF
        ((b0 shl 16) or (b1 shl 8) or b2).toFloat() / 8388608f
    }
    C.ENCODING_PCM_32BIT -> {
        (readInt32Le(buffer, idx).toDouble() / 2_147_483_648.0).toFloat()
    }
    C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
        (readInt32Be(buffer, idx).toDouble() / 2_147_483_648.0).toFloat()
    }
    else -> 0f
}

private fun readInt32Le(buffer: ByteBuffer, idx: Int): Int =
    (buffer[idx].toInt() and 0xFF) or
        ((buffer[idx + 1].toInt() and 0xFF) shl 8) or
        ((buffer[idx + 2].toInt() and 0xFF) shl 16) or
        (buffer[idx + 3].toInt() shl 24)

private fun readInt32Be(buffer: ByteBuffer, idx: Int): Int =
    (buffer[idx].toInt() shl 24) or
        ((buffer[idx + 1].toInt() and 0xFF) shl 16) or
        ((buffer[idx + 2].toInt() and 0xFF) shl 8) or
        (buffer[idx + 3].toInt() and 0xFF)
