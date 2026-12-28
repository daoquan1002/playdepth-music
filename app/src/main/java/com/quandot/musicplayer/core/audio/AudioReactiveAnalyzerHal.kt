/** AudioReactiveAnalyzerHal — Lock-free PTS-indexed HAL clock snapshot and band interpolation helpers. */
package com.quandot.musicplayer.core.audio

import androidx.media3.common.C
import kotlin.math.max
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal fun AudioReactiveAnalyzer.readHalClockSnapshot(): Boolean {
    repeat(3) {
        val s1 = halClockSeq.get()
        if ((s1 and 1L) != 0L) return@repeat
        val pos = halPlayheadPosUs
        val ns = halPlayheadClockNs
        if (halClockSeq.get() == s1) {
            clockScratch[0] = pos
            clockScratch[1] = ns
            return true
        }
    }
    return false
}

internal fun AudioReactiveAnalyzer.sampleInterpolatedHalBands(frameNanos: Long, outBands: FloatArray): Boolean {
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
            var foundProbe = -1L
            var probe = mid - 1L
            val minProbe = max(lo, mid - 8L)
            while (probe >= minProbe) {
                val pSlot = bandSlots[(probe and mask).toInt()]
                val ps1 = pSlot.seq
                val pe1 = pSlot.epoch
                val pPts = pSlot.ptsUs
                if ((ps1 == probe) && (pe1 == currentEpoch) && (pPts != C.TIME_UNSET) &&
                    (pSlot.seq == ps1) && (pSlot.epoch == currentEpoch)
                ) {
                    foundProbe = probe
                    if (pPts <= targetPtsUs) {
                        hasPrev = true
                        prevPts = pPts
                        prevB = pSlot.bass
                        prevM = pSlot.mid
                        prevT = pSlot.treble
                        lo = mid + 1L
                    } else {
                        hasNext = true
                        nextPts = pPts
                        nextB = pSlot.bass
                        nextM = pSlot.mid
                        nextT = pSlot.treble
                        hi = probe - 1L
                    }
                    break
                }
                probe--
            }
            if (foundProbe < 0L) {
                lo = mid + 1L
            }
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
