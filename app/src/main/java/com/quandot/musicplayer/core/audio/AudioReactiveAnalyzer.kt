/**
 * AudioReactiveAnalyzer — Lock-free 3-band spectral analyzer and VSync-locked envelope follower.
 *
 * @remarks
 * Extracts real-time normalized Bass (20-250 Hz), Mid (250-4000 Hz), and Treble (4000-20000 Hz)
 * energy from two strictly read-only, non-blocking side-tap sources:
 * 1. **USB DAC Direct (C++ NDK):** Polls the 512-sample mono PCM window or timestamped DSD
 *    bit-transition density slot from [UsbAudioDriver::readReactiveSnapshot] on `Dispatchers.Default`,
 *    aligned with the in-flight USB URB pipeline latency minus display scanout so visual motion
 *    hits zero phase lag against DAC analog output.
 * 2. **Media3 Speaker / Bluetooth (HAL):** Taps decoded PCM frames from [UsbDacAudioSink] into a
 *    512-slot pre-allocated PTS-indexed ring (4 ms step), pre-computes FFT band slots sequentially
 *    on `Dispatchers.Default`, and lets Compose's `withFrameNanos` interpolate directly at the
 *    exact display VSync `frameNanos` via [AudioReactiveAnalyzer.sampleForFrame] with zero scheduler jitter.
 *
 * @see UsbDacAudioSink
 * @see UsbDacNative
 */
package com.quandot.musicplayer.core.audio

// External SDK / Jetpack / third-party libraries
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// Internal modules
import com.quandot.musicplayer.core.common.PDLog

// ═══ Constants ═══
private const val FFT_SIZE = 512
private const val FFT_HALF = FFT_SIZE / 2
private const val ANALYZER_TICK_MS = 8L // ~125 Hz USB DAC tap polling matches 120 Hz displays cleanly
private const val TARGET_ANALYSIS_RATE_HZ = 48_000
private const val HAL_SLOT_COUNT = 512 // Covers >2.04 s of buffered HAL audio at 4 ms granularity
private const val HAL_SLOT_STEP_SAMPLES = 192 // ~4 ms at 48 kHz
private const val HAL_SLOT_NOMINAL_DT_SEC = 0.004f
private const val HAL_MAX_SYNC_WINDOW_US = 2_500_000L
private const val HAL_MAX_INTERP_GAP_US = 50_000L
private const val HAL_VISUAL_COMPENSATION_US = 8_000L // ~1-frame RenderThread + SurfaceFlinger scanout lead

private const val BASS_LOW_HZ = 20f
private const val LOW_BASS_PROBE_HZ = 40f
private const val MID_BASS_CENTER_HZ = 95f
private const val BASS_HIGH_HZ = 250f
private const val MID_HIGH_HZ = 4_000f
private const val TREBLE_HIGH_HZ = 20_000f

private const val MID_HIGH_BASS_GAIN = 1.45f
private const val MID_HIGH_BASS_KNEE = 0.22f
private const val LOW_BASS_WEIGHT = 0.16f

private const val ATTACK_TAU_SEC = 0.0f // Instant 0-frame attack locks onto transients on the exact VSync
private const val RELEASE_TAU_SEC = 0.068f // Snappy 68 ms decay separates fast 130-175 BPM kicks & hi-hats cleanly

private const val LOG_GAIN_BASS = 11.5f
private const val LOG_GAIN_MID = 13.5f
private const val LOG_GAIN_TREBLE = 18.0f
private const val AGC_FLOOR = 0.12f
private const val AGC_DECAY_PER_SEC = 0.72f
private const val DYNAMIC_CONTRAST_EXPONENT = 1.85f
private const val BASS_OUTPUT_BOOST = 1.15f

// ═══ Precomputed FFT Tables ═══
private val HANN_WINDOW = FloatArray(FFT_SIZE) { i ->
    (0.5 * (1.0 - cos((2.0 * PI * i) / (FFT_SIZE - 1)))).toFloat()
}

private val BIT_REVERSE = IntArray(FFT_SIZE).apply {
    val bits = 9 // log2(512)
    for (i in 0 until FFT_SIZE) {
        var x = i
        var rev = 0
        repeat(bits) {
            rev = (rev shl 1) or (x and 1)
            x = x ushr 1
        }
        this[i] = rev
    }
}

private val COS_TABLE = FloatArray(FFT_HALF) { k -> cos((2.0 * PI * k) / FFT_SIZE).toFloat() }
private val SIN_TABLE = FloatArray(FFT_HALF) { k -> (-sin((2.0 * PI * k) / FFT_SIZE)).toFloat() }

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
        val dt = dtSec.coerceIn(0.001f, 0.25f)
        val aAttack = if (attackTauSec <= 0f) 1f else 1f - exp(-dt / attackTauSec)
        val aRelease = if (releaseTauSec <= 0f) 1f else 1f - exp(-dt / releaseTauSec)

        bass = step(bass, targetBass.coerceIn(0f, 1f), aAttack, aRelease)
        mid = step(mid, targetMid.coerceIn(0f, 1f), aAttack, aRelease)
        treble = step(treble, targetTreble.coerceIn(0f, 1f), aAttack, aRelease)
    }

    fun reset() {
        bass = 0f
        mid = 0f
        treble = 0f
    }

    private fun step(current: Float, target: Float, aAttack: Float, aRelease: Float): Float {
        val alpha = if (target > current) aAttack else aRelease
        return (current + ((target - current) * alpha)).coerceIn(0f, 1f)
    }
}

/**
 * Reusable 512-point Radix-2 FFT + adaptive 3-band spectral extractor (zero per-frame heap allocations).
 */
internal class SpectralBandExtractor {
    private val real = FloatArray(FFT_SIZE)
    private val imag = FloatArray(FFT_SIZE)
    private val mag = FloatArray(FFT_HALF)

    private var agcBass = 0.55f
    private var agcMid = 0.50f
    private var agcTreble = 0.45f

    fun extractPcmBands(
        samples: FloatArray,
        sampleRate: Int,
        dtSec: Float,
        outBands: FloatArray,
    ) {
        if ((samples.size < FFT_SIZE) || (sampleRate <= 0) || (outBands.size < 3)) {
            outBands[0] = 0f
            outBands[1] = 0f
            outBands[2] = 0f
            return
        }

        // Remove DC offset, apply Hann window into bit-reversed slots, and run 40 Hz Goertzel probe
        var mean = 0f
        for (i in 0 until FFT_SIZE) mean += samples[i]
        mean /= FFT_SIZE

        val omegaLow = (2.0 * PI * LOW_BASS_PROBE_HZ) / sampleRate.toDouble()
        val coeffLow = (2.0 * cos(omegaLow)).toFloat()
        var gPrev1 = 0f
        var gPrev2 = 0f
        for (i in 0 until FFT_SIZE) {
            val wSample = (samples[i] - mean) * HANN_WINDOW[i]
            val rev = BIT_REVERSE[i]
            real[rev] = wSample
            imag[rev] = 0f
            val cur = (wSample + (coeffLow * gPrev1)) - gPrev2
            gPrev2 = gPrev1
            gPrev1 = cur
        }

        // In-place Cooley-Tukey Radix-2 FFT
        var halfLen = 1
        var step = FFT_HALF
        while (halfLen < FFT_SIZE) {
            val fullLen = halfLen shl 1
            var blockStart = 0
            while (blockStart < FFT_SIZE) {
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

        val normFactor = 2.0f / (FFT_SIZE * 0.5f) // Compensate 0.5 coherent gain of Hann window
        for (bin in 1 until FFT_HALF) {
            val re = real[bin]
            val im = imag[bin]
            mag[bin] = sqrt((re * re) + (im * im)) * normFactor
        }

        val binHz = sampleRate.toFloat() / FFT_SIZE.toFloat()
        val bassStart = max(1, (BASS_LOW_HZ / binHz).toInt())
        val bassEnd = max(bassStart, min(FFT_HALF - 1, (BASS_HIGH_HZ / binHz).toInt()))
        val midBassBin = max(bassStart, min(bassEnd, (MID_BASS_CENTER_HZ / binHz).toInt().coerceAtLeast(1)))
        val highBassStart = min(bassEnd, midBassBin + 1)
        val midStart = min(FFT_HALF - 1, bassEnd + 1)
        val midEnd = max(midStart, min(FFT_HALF - 1, (MID_HIGH_HZ / binHz).toInt()))
        val trebleStart = min(FFT_HALF - 1, midEnd + 1)
        val nyquist = sampleRate * 0.5f
        val trebleEnd = max(trebleStart, min(FFT_HALF - 1, (min(TREBLE_HIGH_HZ, nyquist) / binHz).toInt()))

        // Focus strong energy on Mid-Bass (60-140 Hz) and High-Bass (140-250 Hz), keeping Low-Bass weak
        val lowPower = (((gPrev1 * gPrev1) + (gPrev2 * gPrev2)) - (coeffLow * gPrev1 * gPrev2)).coerceAtLeast(0f)
        val lowBassRaw = sqrt(lowPower) * normFactor
        val midBassRaw = mag[midBassBin]
        val highBassRaw = if (highBassStart > midBassBin) bandScore(highBassStart, bassEnd) else 0f
        val excessLow = (lowBassRaw - (midBassRaw * 0.85f)).coerceAtLeast(0f)
        val midBassPure = (midBassRaw - (excessLow * 1.15f)).coerceAtLeast(0f)
        val upperBassEnergy = max(midBassPure, highBassRaw)
        // Soft-knee attenuation suppresses sub-bass leakage while releasing full mid-bass & high-bass punch
        val upperBassFocused = upperBassEnergy * MID_HIGH_BASS_GAIN * (upperBassEnergy / (upperBassEnergy + MID_HIGH_BASS_KNEE))
        val weightedBass = max(upperBassFocused, lowBassRaw * LOW_BASS_WEIGHT)

        val fullBassScore = max(bandScore(bassStart, bassEnd), lowBassRaw)
        val rawFullBass = compressLog(fullBassScore, LOG_GAIN_BASS)
        val rawBass = compressLog(weightedBass, LOG_GAIN_BASS)
        val rawMid = compressLog(bandScore(midStart, midEnd), LOG_GAIN_MID)
        val rawTreble = compressLog(bandScore(trebleStart, trebleEnd), LOG_GAIN_TREBLE)

        val agcDecay = exp(-dtSec.coerceIn(0.001f, 0.25f) * AGC_DECAY_PER_SEC)
        agcBass = max(rawFullBass, max(AGC_FLOOR, agcBass * agcDecay))
        agcMid = max(rawMid, max(AGC_FLOOR, agcMid * agcDecay))
        agcTreble = max(rawTreble, max(AGC_FLOOR, agcTreble * agcDecay))

        outBands[0] = (shapeEnergy(rawBass / agcBass) * BASS_OUTPUT_BOOST).coerceIn(0f, 1f)
        outBands[1] = shapeEnergy(rawMid / agcMid)
        outBands[2] = shapeEnergy(rawTreble / agcTreble)
    }

    private fun shapeEnergy(normalized: Float): Float =
        normalized.coerceIn(0f, 1f).pow(DYNAMIC_CONTRAST_EXPONENT)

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

    private fun compressLog(energy: Float, gain: Float): Float {
        if (energy <= 1e-6f) return 0f
        return (ln(1f + (gain * energy)) / ln(1f + gain)).coerceIn(0f, 1f)
    }
}

// ═══ HAL PTS-Synchronized Ring Buffers ═══
private class HalPcmSlot {
    val samples = FloatArray(FFT_SIZE)
    @Volatile var ptsUs: Long = C.TIME_UNSET
    @Volatile var effectiveRate: Int = 0
    @Volatile var seq: Long = 0L
}

private class HalBandSlot {
    @Volatile var ptsUs: Long = C.TIME_UNSET
    @Volatile var bass: Float = 0f
    @Volatile var mid: Float = 0f
    @Volatile var treble: Float = 0f
    @Volatile var epoch: Long = 0L
    @Volatile var seq: Long = 0L
}

// ═══ Singleton Analyzer ═══
@OptIn(UnstableApi::class)
object AudioReactiveAnalyzer {

    @Volatile var bass: Float = 0f
        private set
    @Volatile var mid: Float = 0f
        private set
    @Volatile var treble: Float = 0f
        private set

    @Volatile private var halTapActive: Boolean = false
    @Volatile private var halClockSeq: Long = 0L
    @Volatile private var halPlayheadPosUs: Long = C.TIME_UNSET
    @Volatile private var halPlayheadClockNs: Long = 0L
    @Volatile private var halPlaying: Boolean = false
    @Volatile private var usbDirectPlaying: Boolean = false

    @Volatile private var rawUsbBass: Float = 0f
    @Volatile private var rawUsbMid: Float = 0f
    @Volatile private var rawUsbTreble: Float = 0f
    @Volatile private var rawUsbValid: Boolean = false

    private val consumerCount = AtomicInteger(0)
    private val halEpoch = AtomicLong(1L)
    private val halWorkChannel = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, err ->
            PDLog.e(PDLog.PLAYBACK, "REACTIVE_ANALYZER_ERR", "err=${err.message}", err)
        },
    )
    private var analyzerJob: Job? = null

    private val extractor = SpectralBandExtractor()
    private val envelope = AsymmetricEnvelopeFollower()

    // Lazily allocated (~1.1 MB) only while an active HAL Fluid consumer is mounted; freed on release/trim
    private val halBufferLock = Any()
    @Volatile private var halSlots: Array<HalPcmSlot>? = null
    @Volatile private var halBandSlots: Array<HalBandSlot>? = null
    @Volatile private var usbTapArmed: Boolean = false
    @Volatile
    private var halBandWriteSeq = 0L
    private val halAccum = FloatArray(FFT_SIZE)
    private var halAccumPos = 0
    private var halAccumFilled = 0
    private var halSamplesSinceSlot = 0
    private var halAccumRate = 0
    private var halLastOfferedInputPtsUs = C.TIME_UNSET
    private var halOfferedFramesForPts = 0L
    private var halLastSlotPtsUs = C.TIME_UNSET
    @Volatile private var halSlotWriteSeq = 0L

    fun isHalTapActive(): Boolean = halTapActive

    fun acquireConsumer() {
        val count = consumerCount.incrementAndGet()
        if (count == 1) {
            startAnalyzerLoop()
        }
    }

    fun releaseConsumer() {
        val count = consumerCount.decrementAndGet().coerceAtLeast(0)
        if (count == 0) {
            stopAnalyzerLoop()
        }
    }

    fun updatePlaybackState(isPlaying: Boolean, isUsbDirect: Boolean) {
        halPlaying = isPlaying && !isUsbDirect
        usbDirectPlaying = isPlaying && isUsbDirect
        if (!isUsbDirect) {
            rawUsbValid = false
        }
        val hasConsumers = consumerCount.get() > 0
        if (hasConsumers && !isUsbDirect) {
            ensureHalBuffersAllocated()
        }
        halTapActive = hasConsumers && !isUsbDirect
        val wantUsbTap = hasConsumers && isUsbDirect
        if ((wantUsbTap || usbTapArmed) && UsbDacNative.isLibraryLoaded) {
            UsbDacNative.nativeSetReactiveTapEnabled(wantUsbTap)
            usbTapArmed = wantUsbTap
        }
        halWorkChannel.trySend(Unit)
    }

    /**
     * Releases lazily allocated HAL PCM/band ring buffers (~1.1 MB) when no Fluid consumer is active.
     */
    fun trimMemory() {
        if (consumerCount.get() > 0 || halTapActive) return
        synchronized(halBufferLock) {
            if (consumerCount.get() > 0 || halTapActive) return
            halSlots = null
            halBandSlots = null
            halSlotWriteSeq = 0L
            halBandWriteSeq = 0L
        }
    }

    fun updateHalPlaybackPosition(positionUs: Long) {
        val seq = halClockSeq + 1L
        halClockSeq = seq // odd = writing
        halPlayheadPosUs = positionUs
        halPlayheadClockNs = System.nanoTime()
        halClockSeq = seq + 1L // even = consistent
    }

    fun resetHalBuffer() {
        val seq = halClockSeq + 1L
        halClockSeq = seq
        halPlayheadPosUs = C.TIME_UNSET
        halPlayheadClockNs = 0L
        halClockSeq = seq + 1L
        halAccumPos = 0
        halAccumFilled = 0
        halSamplesSinceSlot = 0
        halLastOfferedInputPtsUs = C.TIME_UNSET
        halOfferedFramesForPts = 0L
        halLastSlotPtsUs = C.TIME_UNSET
        clearHalSlots()
    }

    /**
     * Evaluates the exact Bass/Mid/Treble envelope for Compose's current VSync [frameNanos].
     *
     * @remarks
     * Runs entirely lock-free and allocation-free on the UI thread inside `withFrameNanos`,
     * eliminating OS `delay()` scheduler jitter by linearly interpolating pre-analyzed HAL
     * spectral slots at `frameNanos` + visual scanout lead or stepping USB DAC snapshots directly.
     */
    fun sampleForFrame(frameNanos: Long, dtSec: Float, outBands: FloatArray) {
        if (outBands.size < 3) return
        val hasBands = when {
            halPlaying -> sampleInterpolatedHalBands(frameNanos, outBands)
            usbDirectPlaying && rawUsbValid -> {
                outBands[0] = rawUsbBass
                outBands[1] = rawUsbMid
                outBands[2] = rawUsbTreble
                true
            }
            else -> false
        }
        if (hasBands) {
            envelope.update(outBands[0], outBands[1], outBands[2], dtSec)
        } else {
            envelope.update(0f, 0f, 0f, dtSec)
        }
        val b = envelope.bass
        val m = envelope.mid
        val t = envelope.treble
        outBands[0] = b
        outBands[1] = m
        outBands[2] = t
        bass = b
        mid = m
        treble = t
    }

    /**
     * Copies decoded HAL PCM frames without altering [buffer]'s position, limit, or byte order.
     * Tracks cumulative frame offsets per input PTS and emits 4 ms-spaced slots tagged with each
     * FFT window's exact center timestamp so large AudioTrack/BT buffers stay dead-on synced.
     */
    fun offerHalPcmWindow(
        buffer: ByteBuffer,
        offset: Int,
        byteCount: Int,
        pcmEncoding: Int,
        sampleRate: Int,
        channelCount: Int,
        presentationTimeUs: Long,
    ) {
        if (!halTapActive || (byteCount <= 0) || (sampleRate <= 0) || (channelCount <= 0)) return

        val bytesPerSample = bytesPerSampleForEncoding(pcmEncoding)
        if (bytesPerSample <= 0) return
        val frameBytes = bytesPerSample * channelCount
        val totalFrames = byteCount / frameBytes
        if (totalFrames <= 0) return

        val stride = max(1, sampleRate / TARGET_ANALYSIS_RATE_HZ)
        val effRate = sampleRate / stride
        val activeCh = min(channelCount, 2)
        val isLe = buffer.order() == ByteOrder.LITTLE_ENDIAN

        if (halAccumRate != effRate) {
            halAccumPos = 0
            halAccumFilled = 0
            halSamplesSinceSlot = 0
            halAccumRate = effRate
        }

        if (presentationTimeUs != halLastOfferedInputPtsUs) {
            halLastOfferedInputPtsUs = presentationTimeUs
            halOfferedFramesForPts = 0L
        }
        val chunkStartPtsUs = presentationTimeUs + ((halOfferedFramesForPts * 1_000_000L) / sampleRate)
        if ((halLastSlotPtsUs != C.TIME_UNSET) && ((chunkStartPtsUs + 500_000L) < halLastSlotPtsUs)) {
            clearHalSlots()
            halLastSlotPtsUs = C.TIME_UNSET
        }

        val windowCenterOffsetUs = ((FFT_SIZE / 2).toLong() * 1_000_000L) / effRate
        var f = 0
        while (f < totalFrames) {
            val frameOff = offset + (f * frameBytes)
            var mono = 0f
            for (c in 0 until activeCh) {
                mono += readNormalizedSample(buffer, frameOff + (c * bytesPerSample), pcmEncoding, isLe)
            }
            if (activeCh == 2) mono *= 0.5f

            halAccum[halAccumPos] = mono
            halAccumPos = (halAccumPos + 1) and (FFT_SIZE - 1)
            if (halAccumFilled < FFT_SIZE) halAccumFilled++
            halSamplesSinceSlot++

            if ((halAccumFilled >= FFT_SIZE) && (halSamplesSinceSlot >= HAL_SLOT_STEP_SAMPLES)) {
                halSamplesSinceSlot = 0
                val frameEndPtsUs = chunkStartPtsUs + ((f.toLong() * 1_000_000L) / sampleRate)
                val centerPtsUs = frameEndPtsUs - windowCenterOffsetUs
                emitHalSlot(effRate, centerPtsUs)
            }
            f += stride
        }
        halOfferedFramesForPts += totalFrames.toLong()
    }

    private fun emitHalSlot(effRate: Int, ptsUs: Long) {
        val slots = halSlots ?: return
        val nextSeq = halSlotWriteSeq + 1L
        val slot = slots[(nextSeq % HAL_SLOT_COUNT).toInt()]
        val firstLen = FFT_SIZE - halAccumPos
        System.arraycopy(halAccum, halAccumPos, slot.samples, 0, firstLen)
        if (halAccumPos > 0) {
            System.arraycopy(halAccum, 0, slot.samples, firstLen, halAccumPos)
        }
        slot.effectiveRate = effRate
        slot.ptsUs = ptsUs
        slot.seq = nextSeq
        halSlotWriteSeq = nextSeq
        halLastSlotPtsUs = ptsUs
        halWorkChannel.trySend(Unit)
    }

    private fun clearHalSlots() {
        halEpoch.incrementAndGet()
        val slots = halSlots
        if (slots != null) {
            for (slot in slots) {
                slot.ptsUs = C.TIME_UNSET
                slot.seq = 0L
            }
        }
        halWorkChannel.trySend(Unit)
    }

    private fun ensureHalBuffersAllocated() {
        if ((halSlots != null) && (halBandSlots != null)) return
        synchronized(halBufferLock) {
            if (halSlots == null) {
                halSlots = Array(HAL_SLOT_COUNT) { HalPcmSlot() }
            }
            if (halBandSlots == null) {
                halBandSlots = Array(HAL_SLOT_COUNT) { HalBandSlot() }
            }
        }
    }

    private fun startAnalyzerLoop() {
        if (analyzerJob?.isActive == true) return
        val isUsb = UsbDacManager.isDirectReady()
        if (!isUsb) {
            ensureHalBuffersAllocated()
        }
        halTapActive = !isUsb
        if ((isUsb || usbTapArmed) && UsbDacNative.isLibraryLoaded) {
            UsbDacNative.nativeSetReactiveTapEnabled(isUsb)
            usbTapArmed = isUsb
        }

        analyzerJob = scope.launch {
            val nativeScratch = FloatArray(UsbDacNative.REACTIVE_PCM_WINDOW_SAMPLES + 1)
            val halScratch = FloatArray(FFT_SIZE)
            val bands = FloatArray(3)
            var lastUsbNs = System.nanoTime()
            var lastAnalyzedHalSeq = 0L
            var activeHalEpoch = halEpoch.get()
            var prevHalPtsUs = C.TIME_UNSET

            while (isActive) {
                if (usbDirectPlaying && UsbDacNative.isLibraryLoaded) {
                    val nowNs = System.nanoTime()
                    val dtSec = ((nowNs - lastUsbNs) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
                    lastUsbNs = nowNs

                    when (UsbDacNative.nativeReadReactiveSnapshot(nativeScratch)) {
                        UsbDacNative.REACTIVE_SNAPSHOT_PCM -> {
                            val effRate = nativeScratch[UsbDacNative.REACTIVE_PCM_WINDOW_SAMPLES].toInt()
                            extractor.extractPcmBands(nativeScratch, effRate, dtSec, bands)
                            rawUsbBass = bands[0]
                            rawUsbMid = bands[1]
                            rawUsbTreble = bands[2]
                            rawUsbValid = true
                        }
                        UsbDacNative.REACTIVE_SNAPSHOT_DSD -> {
                            rawUsbBass = (nativeScratch[0].coerceIn(0f, 1f).pow(1.45f) * BASS_OUTPUT_BOOST).coerceIn(0f, 1f)
                            rawUsbMid = nativeScratch[1].coerceIn(0f, 1f).pow(1.50f)
                            rawUsbTreble = nativeScratch[2].coerceIn(0f, 1f).pow(1.55f)
                            rawUsbValid = true
                        }
                        UsbDacNative.REACTIVE_SNAPSHOT_NONE -> Unit
                    }
                    delay(ANALYZER_TICK_MS.milliseconds)
                    continue
                }

                // Pre-analyze newly arrived HAL PCM slots in PTS order so VSync only interpolates
                val currentEpoch = halEpoch.get()
                if (currentEpoch != activeHalEpoch) {
                    activeHalEpoch = currentEpoch
                    extractor.reset()
                    prevHalPtsUs = C.TIME_UNSET
                }

                val targetSeq = halSlotWriteSeq
                if ((targetSeq - lastAnalyzedHalSeq) > HAL_SLOT_COUNT) {
                    lastAnalyzedHalSeq = targetSeq - HAL_SLOT_COUNT
                }

                val slots = halSlots
                val bandSlots = halBandSlots
                if ((slots == null) || (bandSlots == null)) {
                    halWorkChannel.receive()
                    continue
                }

                while (lastAnalyzedHalSeq < targetSeq) {
                    val nextSeq = lastAnalyzedHalSeq + 1L
                    lastAnalyzedHalSeq = nextSeq
                    val src = slots[(nextSeq % HAL_SLOT_COUNT).toInt()]
                    val seqBefore = src.seq
                    val pts = src.ptsUs
                    val rate = src.effectiveRate
                    if ((seqBefore != nextSeq) || (pts == C.TIME_UNSET) || (rate <= 0)) continue

                    System.arraycopy(src.samples, 0, halScratch, 0, FFT_SIZE)
                    if ((src.seq != seqBefore) || (halEpoch.get() != activeHalEpoch)) continue

                    val dtSec = if ((prevHalPtsUs != C.TIME_UNSET) && (pts > prevHalPtsUs)) {
                        ((pts - prevHalPtsUs) / 1_000_000f).coerceIn(0.002f, 0.050f)
                    } else {
                        HAL_SLOT_NOMINAL_DT_SEC
                    }
                    prevHalPtsUs = pts

                    extractor.extractPcmBands(halScratch, rate, dtSec, bands)

                    val dst = bandSlots[(nextSeq % HAL_SLOT_COUNT).toInt()]
                    dst.seq = 0L
                    dst.ptsUs = pts
                    dst.bass = bands[0]
                    dst.mid = bands[1]
                    dst.treble = bands[2]
                    dst.epoch = activeHalEpoch
                    dst.seq = nextSeq
                    halBandWriteSeq = nextSeq
                }

                halWorkChannel.receive()
            }
        }
    }

    private fun stopAnalyzerLoop() {
        analyzerJob?.cancel()
        analyzerJob = null
        halTapActive = false
        rawUsbValid = false
        halEpoch.incrementAndGet()
        if (usbTapArmed && UsbDacNative.isLibraryLoaded) {
            UsbDacNative.nativeSetReactiveTapEnabled(enabled = false)
            usbTapArmed = false
        }
        synchronized(halBufferLock) {
            halSlots = null
            halBandSlots = null
            halSlotWriteSeq = 0L
            halBandWriteSeq = 0L
        }
        extractor.reset()
        envelope.reset()
        bass = 0f
        mid = 0f
        treble = 0f
    }

    private val clockScratch = LongArray(2)

    private fun readHalClockSnapshot(): Boolean {
        repeat(3) {
            val s1 = halClockSeq
            if ((s1 and 1L) != 0L) return@repeat
            val pos = halPlayheadPosUs
            val ns = halPlayheadClockNs
            if (halClockSeq == s1) {
                clockScratch[0] = pos
                clockScratch[1] = ns
                return true
            }
        }
        return false
    }

    private fun sampleInterpolatedHalBands(frameNanos: Long, outBands: FloatArray): Boolean {
        val bandSlots = halBandSlots ?: return false
        val currentEpoch = halEpoch.get()
        val hasClock = readHalClockSnapshot()
        val rawPosUs = if (hasClock) clockScratch[0] else C.TIME_UNSET
        val clockNs = if (hasClock) clockScratch[1] else 0L
        val targetPtsUs = if ((rawPosUs != C.TIME_UNSET) && (clockNs > 0L)) {
            val deltaUs = ((frameNanos - clockNs) / 1000L).coerceIn(-50_000L, 250_000L)
            rawPosUs + deltaUs + HAL_VISUAL_COMPENSATION_US
        } else {
            C.TIME_UNSET
        }

        val writeCursor = halBandWriteSeq
        if (writeCursor <= 0L) return false
        val mask = (HAL_SLOT_COUNT - 1).toLong()
        val oldestSeq = max(1L, writeCursor - (HAL_SLOT_COUNT - 4L))

        if (targetPtsUs == C.TIME_UNSET) {
            var seq = writeCursor
            val minScan = max(oldestSeq, writeCursor - 8L)
            while (seq >= minScan) {
                val slot = bandSlots[(seq and mask).toInt()]
                val s1 = slot.seq
                val e1 = slot.epoch
                val b = slot.bass
                val m = slot.mid
                val t = slot.treble
                if ((s1 == seq) && (e1 == currentEpoch) && (slot.seq == s1) && (slot.epoch == currentEpoch)) {
                    outBands[0] = b
                    outBands[1] = m
                    outBands[2] = t
                    return true
                }
                seq--
            }
            return false
        }

        // O(log N) binary search across the entire 2.03 s PTS-sorted ring prevents large
        // AudioTrack/Bluetooth buffers (>256 ms) from snapping to future audio slots.
        var lo = oldestSeq
        var hi = writeCursor
        var hasPrev = false
        var prevPts = 0L
        var prevB = 0f
        var prevM = 0f
        var prevT = 0f

        var hasNext = false
        var nextPts = 0L
        var nextB = 0f
        var nextM = 0f
        var nextT = 0f

        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val slot = bandSlots[(mid and mask).toInt()]
            val s1 = slot.seq
            val e1 = slot.epoch
            val pts = slot.ptsUs
            val b = slot.bass
            val m = slot.mid
            val t = slot.treble
            val valid = (s1 == mid) && (e1 == currentEpoch) && (pts != C.TIME_UNSET) &&
                (slot.seq == s1) && (slot.epoch == currentEpoch)

            if (!valid) {
                // Unwritten or older-epoch slots always sit below newer slots in the ring
                lo = mid + 1L
                continue
            }
            if (pts <= targetPtsUs) {
                hasPrev = true
                prevPts = pts
                prevB = b
                prevM = m
                prevT = t
                lo = mid + 1L
            } else {
                hasNext = true
                nextPts = pts
                nextB = b
                nextM = m
                nextT = t
                hi = mid - 1L
            }
        }

        val prevValid = hasPrev && ((targetPtsUs - prevPts) <= HAL_MAX_SYNC_WINDOW_US)
        val nextValid = hasNext && ((nextPts - targetPtsUs) <= HAL_MAX_SYNC_WINDOW_US)

        return when {
            prevValid && nextValid && (nextPts > prevPts) && ((nextPts - prevPts) <= HAL_MAX_INTERP_GAP_US) -> {
                val frac = ((targetPtsUs - prevPts).toFloat() / (nextPts - prevPts).toFloat()).coerceIn(0f, 1f)
                outBands[0] = prevB + ((nextB - prevB) * frac)
                outBands[1] = prevM + ((nextM - prevM) * frac)
                outBands[2] = prevT + ((nextT - prevT) * frac)
                true
            }
            prevValid && (!nextValid || ((targetPtsUs - prevPts) <= (nextPts - targetPtsUs))) -> {
                outBands[0] = prevB
                outBands[1] = prevM
                outBands[2] = prevT
                true
            }
            nextValid -> {
                outBands[0] = nextB
                outBands[1] = nextM
                outBands[2] = nextT
                true
            }
            else -> false
        }
    }

    private fun bytesPerSampleForEncoding(pcmEncoding: Int): Int = when (pcmEncoding) {
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
        else -> 0
    }

    private fun readNormalizedSample(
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
}
