/** BtCodecWarmUpEngine — Pure state machine for zero-clipping Bluetooth LDAC warm-up silence injection. */
package com.quandot.musicplayer.core.bluetooth

// ═══ Constants ═══
const val BT_WARMUP_SAFETY_TIMEOUT_MS = 3_000L
const val BT_WARMUP_SILENCE_CHUNK_MS = 20
private const val MICROS_PER_SECOND = 1_000_000L

// ═══ State & Actions ═══
enum class BtWarmUpPhase {
    IDLE,
    WARMING_UP,
    ACTIVE_SHIFTED,
}

enum class BtWarmUpAction {
    /** Forward the real incoming buffer untouched (`ptsShiftUs == 0`). */
    PASS_REAL,

    /** Drain the currently held silence buffer instance (preserves DefaultAudioSink ref equality). */
    DRAIN_HELD_SILENCE,

    /** Refill and submit a fresh 0x00 silence chunk while keeping the real buffer held at Sample 0. */
    FEED_NEW_SILENCE,

    /** Warm-up just finished: emit `onPositionAdvancing`, then forward real buffer with shifted PTS. */
    COMPLETE_AND_PASS_REAL,

    /** Forward the real incoming buffer with `ptsShiftUs` added to its PTS. */
    PASS_REAL_SHIFTED,
}

// ═══ Engine ═══
class BtCodecWarmUpEngine(
    private val safetyTimeoutMs: Long = BT_WARMUP_SAFETY_TIMEOUT_MS,
) {
    @Volatile
    var phase: BtWarmUpPhase = BtWarmUpPhase.IDLE
        private set

    @Volatile
    var anchorPtsUs: Long = 0L
        private set

    @Volatile
    var ptsShiftUs: Long = 0L
        private set

    @Volatile
    private var activeGeneration: Long = 0L

    @Volatile
    private var switchCompleted: Boolean = false

    private val stateLock = Any()
    private var earlyCompletedGeneration: Long = 0L

    private var sampleRateHz: Int = 0
    private var frameBytes: Int = 0
    private var warmUpDeadlineMs: Long = 0L
    private var safetyDeadlineMs: Long = 0L
    private var silenceFramesWritten: Long = 0L
    private var wireAnchorPtsUs: Long = 0L
    private var priorShiftUs: Long = 0L
    var silenceBufferHeld: Boolean = false
        private set

    val isWarmingUp: Boolean
        get() = phase == BtWarmUpPhase.WARMING_UP

    val isShifted: Boolean
        get() = phase == BtWarmUpPhase.ACTIVE_SHIFTED && ptsShiftUs > 0L

    fun beginWarmUp(
        anchorPtsUs: Long,
        sampleRateHz: Int,
        frameBytes: Int,
        warmUpMs: Int,
        generation: Long,
        nowMs: Long,
    ) = synchronized(stateLock) {
        val safeAnchor = anchorPtsUs.coerceAtLeast(0L)
        val safeWarmMs = warmUpMs.coerceAtLeast(0).toLong()
        val carryShiftUs = if (phase == BtWarmUpPhase.ACTIVE_SHIFTED) ptsShiftUs.coerceAtLeast(0L) else 0L
        this.priorShiftUs = carryShiftUs
        this.anchorPtsUs = safeAnchor
        this.wireAnchorPtsUs = safeAnchor + carryShiftUs
        this.sampleRateHz = sampleRateHz.coerceAtLeast(1)
        this.frameBytes = frameBytes.coerceAtLeast(1)
        this.warmUpDeadlineMs = nowMs + safeWarmMs
        this.safetyDeadlineMs = nowMs + maxOf(safeWarmMs, safetyTimeoutMs)
        this.activeGeneration = generation
        this.switchCompleted = (earlyCompletedGeneration == generation)
        if (earlyCompletedGeneration <= generation) {
            earlyCompletedGeneration = 0L
        }
        this.silenceFramesWritten = 0L
        this.ptsShiftUs = carryShiftUs
        this.silenceBufferHeld = false
        this.phase = BtWarmUpPhase.WARMING_UP
    }

    fun markSwitchCompleted(generation: Long) = synchronized(stateLock) {
        if ((generation == activeGeneration) && (phase == BtWarmUpPhase.WARMING_UP)) {
            switchCompleted = true
        } else if (generation > activeGeneration) {
            earlyCompletedGeneration = maxOf(earlyCompletedGeneration, generation)
        }
    }

    fun nextAction(nowMs: Long): BtWarmUpAction = synchronized(stateLock) {
        when (phase) {
            BtWarmUpPhase.IDLE -> BtWarmUpAction.PASS_REAL
            BtWarmUpPhase.ACTIVE_SHIFTED -> BtWarmUpAction.PASS_REAL_SHIFTED
            BtWarmUpPhase.WARMING_UP -> {
                if (silenceBufferHeld) {
                    BtWarmUpAction.DRAIN_HELD_SILENCE
                } else {
                    val ready = (switchCompleted && nowMs >= warmUpDeadlineMs) || nowMs >= safetyDeadlineMs
                    if (ready) {
                        ptsShiftUs = priorShiftUs + computeSilenceDurationUs()
                        phase = if (ptsShiftUs > 0L) BtWarmUpPhase.ACTIVE_SHIFTED else BtWarmUpPhase.IDLE
                        BtWarmUpAction.COMPLETE_AND_PASS_REAL
                    } else {
                        BtWarmUpAction.FEED_NEW_SILENCE
                    }
                }
            }
        }
    }

    fun computeSilenceChunkBytes(): Int = synchronized(stateLock) {
        val frames = ((sampleRateHz.toLong() * BT_WARMUP_SILENCE_CHUNK_MS) / 1000L).coerceAtLeast(1L)
        (frames * frameBytes.toLong()).toInt()
    }

    fun currentSilencePtsUs(): Long = synchronized(stateLock) {
        wireAnchorPtsUs + computeSilenceDurationUs()
    }

    fun onSilenceConsumed(consumedBytes: Int, fullyDrained: Boolean) = synchronized(stateLock) {
        if (consumedBytes > 0 && frameBytes > 0) {
            silenceFramesWritten += (consumedBytes / frameBytes).toLong()
        }
        silenceBufferHeld = !fullyDrained
    }

    fun adjustInputPtsUs(realPtsUs: Long): Long = synchronized(stateLock) {
        if (ptsShiftUs > 0L) realPtsUs + ptsShiftUs else realPtsUs
    }

    fun adjustPositionUs(rawHalPosUs: Long): Long = synchronized(stateLock) {
        when (phase) {
            BtWarmUpPhase.WARMING_UP -> if (priorShiftUs > 0L) {
                (rawHalPosUs - priorShiftUs).coerceAtMost(anchorPtsUs)
            } else {
                anchorPtsUs
            }
            BtWarmUpPhase.ACTIVE_SHIFTED -> (rawHalPosUs - ptsShiftUs).coerceAtLeast(anchorPtsUs)
            BtWarmUpPhase.IDLE -> rawHalPosUs
        }
    }

    fun reset() = synchronized(stateLock) {
        phase = BtWarmUpPhase.IDLE
        anchorPtsUs = 0L
        wireAnchorPtsUs = 0L
        priorShiftUs = 0L
        ptsShiftUs = 0L
        activeGeneration = 0L
        earlyCompletedGeneration = 0L
        switchCompleted = false
        sampleRateHz = 0
        frameBytes = 0
        warmUpDeadlineMs = 0L
        safetyDeadlineMs = 0L
        silenceFramesWritten = 0L
        silenceBufferHeld = false
    }

    private fun computeSilenceDurationUs(): Long =
        if (sampleRateHz > 0) (silenceFramesWritten * MICROS_PER_SECOND) / sampleRateHz else 0L
}
