/** AudioReactiveAnalyzer — Lock-free 3-band spectral analyzer and VSync-locked envelope follower. */
package com.quandot.musicplayer.core.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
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

import com.quandot.musicplayer.core.common.PDLog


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
    private val halClockLock = Any()
    internal val halClockSeq = AtomicLong(0L)
    @Volatile internal var halPlayheadPosUs: Long = C.TIME_UNSET
    @Volatile internal var halPlayheadClockNs: Long = 0L
    @Volatile private var halPlaying: Boolean = false
    @Volatile private var usbDirectPlaying: Boolean = false
    @Volatile private var lastKnownUsbDirectRoute: Boolean = false

    @Volatile private var rawUsbBass: Float = 0f
    @Volatile private var rawUsbMid: Float = 0f
    @Volatile private var rawUsbTreble: Float = 0f
    @Volatile private var rawUsbValid: Boolean = false

    private val lifecycleLock = Any()
    private var consumerCount: Int = 0
    internal val halEpoch = AtomicLong(1L)
    private val pendingExtractorReset = AtomicBoolean(false)
    private val pendingEnvelopeReset = AtomicBoolean(false)
    private val halWorkChannel = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, err ->
            PDLog.e(PDLog.PLAYBACK, "REACTIVE_ANALYZER_ERR", "err=${err.message}", err)
        },
    )
    private var analyzerJob: Job? = null

    private val extractor = SpectralBandExtractor()
    private val envelope = AsymmetricEnvelopeFollower()

    private val halBufferLock = Any()
    @Volatile private var halSlots: Array<HalPcmSlot>? = null
    @Volatile internal var halBandSlots: Array<HalBandSlot>? = null
    @Volatile private var usbTapArmed: Boolean = false
    @Volatile
    internal var halBandWriteSeq = 0L
    private val halAccum = FloatArray(REACTIVE_FFT_SIZE)
    private var halAccumPos = 0
    private var halAccumFilled = 0
    private var halSamplesSinceSlot = 0
    private var halAccumRate = 0
    private var halLastOfferedInputPtsUs = C.TIME_UNSET
    private var halOfferedFramesForPts = 0L
    private var halLastSlotPtsUs = C.TIME_UNSET
    private val halSlotWriteSeq = AtomicLong(0L)

    fun isHalTapActive(): Boolean = halTapActive

    fun acquireConsumer() {
        synchronized(lifecycleLock) {
            consumerCount++
            if (consumerCount == 1) {
                startAnalyzerLoopLocked()
                PlaybackServiceGateway.setReactiveConsumerActive(true)
            }
        }
    }

    fun releaseConsumer() {
        synchronized(lifecycleLock) {
            if (consumerCount <= 0) return
            consumerCount--
            if (consumerCount == 0) {
                stopAnalyzerLoopLocked()
                PlaybackServiceGateway.setReactiveConsumerActive(false)
            }
        }
    }

    fun updatePlaybackState(isPlaying: Boolean, isUsbDirect: Boolean) {
        synchronized(lifecycleLock) {
            lastKnownUsbDirectRoute = isUsbDirect
            halPlaying = isPlaying && !isUsbDirect
            usbDirectPlaying = isPlaying && isUsbDirect
            if (!isUsbDirect) {
                rawUsbValid = false
            }
            val hasConsumers = consumerCount > 0
            if (hasConsumers && !isUsbDirect && ((halSlots == null) || (halBandSlots == null))) {
                scope.launch { ensureHalBuffersAllocated() }
            }
            halTapActive = hasConsumers && !isUsbDirect
            val wantUsbTap = hasConsumers && isUsbDirect
            if ((wantUsbTap || usbTapArmed) && UsbDacNative.isLibraryLoaded) {
                UsbDacNative.nativeSetReactiveTapEnabled(wantUsbTap)
                usbTapArmed = wantUsbTap
            }
        }
        halWorkChannel.trySend(Unit)
    }

    /**
     * Releases lazily allocated HAL PCM/band ring buffers (~1.1 MB) when no Fluid consumer is active.
     */
    fun trimMemory() {
        synchronized(lifecycleLock) {
            if (consumerCount > 0 || halTapActive) return
            synchronized(halBufferLock) {
                halSlots = null
                halBandSlots = null
                halSlotWriteSeq.set(0L)
                halBandWriteSeq = 0L
            }
        }
    }

    fun updateHalPlaybackPosition(positionUs: Long) {
        synchronized(halClockLock) {
            halClockSeq.incrementAndGet()
            halPlayheadPosUs = positionUs
            halPlayheadClockNs = System.nanoTime()
            halClockSeq.incrementAndGet()
        }
    }

    fun resetHalBuffer() {
        synchronized(halClockLock) {
            halClockSeq.incrementAndGet()
            halPlayheadPosUs = C.TIME_UNSET
            halPlayheadClockNs = 0L
            halClockSeq.incrementAndGet()
        }
        synchronized(halBufferLock) {
            halAccumPos = 0
            halAccumFilled = 0
            halSamplesSinceSlot = 0
            halLastOfferedInputPtsUs = C.TIME_UNSET
            halOfferedFramesForPts = 0L
            halLastSlotPtsUs = C.TIME_UNSET
            clearHalSlots()
        }
    }

    /** Evaluates the exact Bass/Mid/Treble envelope for Compose's current VSync [frameNanos]. */
    fun sampleForFrame(frameNanos: Long, dtSec: Float, outBands: FloatArray) {
        if (outBands.size < 3) return
        if (pendingEnvelopeReset.compareAndSet(true, false)) {
            envelope.reset()
        }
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
        if (!halTapActive || (offset < 0) || (byteCount <= 0) || (offset > (buffer.limit() - byteCount)) ||
            (sampleRate <= 0) || (channelCount <= 0)
        ) {
            return
        }

        val bytesPerSample = bytesPerSampleForEncoding(pcmEncoding)
        if (bytesPerSample <= 0) return
        val frameBytes = bytesPerSample * channelCount
        val totalFrames = byteCount / frameBytes
        if (totalFrames <= 0) return

        val stride = max(1, (sampleRate + (TARGET_ANALYSIS_RATE_HZ / 2)) / TARGET_ANALYSIS_RATE_HZ)
        val effRate = sampleRate / stride
        val activeCh = min(channelCount, 2)
        val isLe = buffer.order() == ByteOrder.LITTLE_ENDIAN
        val hasValidPts = presentationTimeUs != C.TIME_UNSET

        synchronized(halBufferLock) {
            if (halAccumRate != effRate) {
                halAccumPos = 0
                halAccumFilled = 0
                halSamplesSinceSlot = 0
                halAccumRate = effRate
            }

            if (hasValidPts && (presentationTimeUs != halLastOfferedInputPtsUs)) {
                halLastOfferedInputPtsUs = presentationTimeUs
                halOfferedFramesForPts = 0L
            }
            val chunkStartPtsUs = if (hasValidPts) {
                presentationTimeUs + ((halOfferedFramesForPts * 1_000_000L) / sampleRate)
            } else {
                C.TIME_UNSET
            }
            if (hasValidPts && (halLastSlotPtsUs != C.TIME_UNSET) && ((chunkStartPtsUs + 500_000L) < halLastSlotPtsUs)) {
                halAccumPos = 0
                halAccumFilled = 0
                halSamplesSinceSlot = 0
                halLastSlotPtsUs = C.TIME_UNSET
            }

            val windowCenterOffsetUs = ((REACTIVE_FFT_SIZE / 2).toLong() * 1_000_000L) / effRate
            var f = 0
            while (f < totalFrames) {
                val endF = min(f + stride, totalFrames)
                val span = (endF - f).coerceAtLeast(1)
                var monoSum = 0f
                var sub = f
                while (sub < endF) {
                    val frameOff = offset + (sub * frameBytes)
                    var mono = 0f
                    for (c in 0 until activeCh) {
                        mono += readNormalizedSample(buffer, frameOff + (c * bytesPerSample), pcmEncoding, isLe)
                    }
                    if (activeCh == 2) mono *= 0.5f
                    monoSum += mono
                    sub++
                }

                halAccum[halAccumPos] = monoSum / span.toFloat()
                halAccumPos = (halAccumPos + 1) and (REACTIVE_FFT_SIZE - 1)
                if (halAccumFilled < REACTIVE_FFT_SIZE) halAccumFilled++
                halSamplesSinceSlot++

                if ((halAccumFilled >= REACTIVE_FFT_SIZE) && (halSamplesSinceSlot >= HAL_SLOT_STEP_SAMPLES)) {
                    halSamplesSinceSlot = 0
                    if (hasValidPts) {
                        val frameEndPtsUs = chunkStartPtsUs + ((f.toLong() * 1_000_000L) / sampleRate)
                        val centerPtsUs = frameEndPtsUs - windowCenterOffsetUs
                        emitHalSlot(effRate, centerPtsUs)
                    }
                }
                f += stride
            }
            if (hasValidPts) {
                halOfferedFramesForPts += totalFrames.toLong()
            }
        }
    }

    private fun emitHalSlot(effRate: Int, ptsUs: Long) {
        val slots = halSlots ?: return
        val nextSeq = halSlotWriteSeq.get() + 1L
        val slot = slots[(nextSeq % HAL_SLOT_COUNT).toInt()]
        val firstLen = REACTIVE_FFT_SIZE - halAccumPos
        System.arraycopy(halAccum, halAccumPos, slot.samples, 0, firstLen)
        if (halAccumPos > 0) {
            System.arraycopy(halAccum, 0, slot.samples, firstLen, halAccumPos)
        }
        slot.effectiveRate = effRate
        slot.ptsUs = ptsUs
        slot.seq = nextSeq
        halSlotWriteSeq.set(nextSeq)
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

    private fun startAnalyzerLoopLocked() {
        if (analyzerJob?.isActive == true) return
        val isUsb = if (halPlaying || usbDirectPlaying) {
            usbDirectPlaying
        } else {
            lastKnownUsbDirectRoute && UsbDacManager.isDirectReady()
        }
        halTapActive = !isUsb
        if ((isUsb || usbTapArmed) && UsbDacNative.isLibraryLoaded) {
            UsbDacNative.nativeSetReactiveTapEnabled(isUsb)
            usbTapArmed = isUsb
        }

        analyzerJob = scope.launch {
            if (!isUsb) {
                ensureHalBuffersAllocated()
            }
            val nativeScratch = FloatArray(UsbDacNative.REACTIVE_PCM_WINDOW_SAMPLES + 1)
            val halScratch = FloatArray(REACTIVE_FFT_SIZE)
            val bands = FloatArray(3)
            var lastUsbNs = System.nanoTime()
            var lastAnalyzedHalSeq = 0L
            var activeHalEpoch = halEpoch.get()
            var prevHalPtsUs = C.TIME_UNSET

            while (isActive) {
                if (pendingExtractorReset.compareAndSet(true, false)) {
                    extractor.reset()
                }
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
                            val dsdB = nativeScratch[0].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
                            val dsdM = nativeScratch[1].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
                            val dsdT = nativeScratch[2].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
                            rawUsbBass = (dsdB.pow(1.45f) * BASS_OUTPUT_BOOST).coerceIn(0f, 1f)
                            rawUsbMid = dsdM.pow(1.50f)
                            rawUsbTreble = dsdT.pow(1.55f)
                            rawUsbValid = true
                        }
                        UsbDacNative.REACTIVE_SNAPSHOT_NONE -> Unit
                    }
                    delay(ANALYZER_TICK_MS.milliseconds)
                    continue
                }

                val currentEpoch = halEpoch.get()
                if (currentEpoch != activeHalEpoch) {
                    activeHalEpoch = currentEpoch
                    extractor.reset()
                    prevHalPtsUs = C.TIME_UNSET
                }

                val targetSeq = halSlotWriteSeq.get()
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

                    System.arraycopy(src.samples, 0, halScratch, 0, REACTIVE_FFT_SIZE)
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

    private fun stopAnalyzerLoopLocked() {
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
            clearHalSlots()
            halSlotWriteSeq.set(0L)
            halBandWriteSeq = 0L
        }
        pendingExtractorReset.set(true)
        pendingEnvelopeReset.set(true)
        bass = 0f
        mid = 0f
        treble = 0f
    }

    internal val clockScratch = LongArray(2)
}
