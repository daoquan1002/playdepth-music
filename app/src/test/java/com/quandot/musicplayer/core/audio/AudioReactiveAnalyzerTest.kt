/**
 * AudioReactiveAnalyzerTest — Unit tests for 512-pt FFT band extraction, asymmetric envelope smoothing,
 * and OkLab perceptual lightness clamping for fluid cover palettes.
 */
package com.quandot.musicplayer.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.core.designsystem.color.AlbumColorExtractor
import com.quandot.musicplayer.core.designsystem.color.FLUID_ACCENT_MAX_L
import com.quandot.musicplayer.core.designsystem.color.FLUID_BG_MAX_L
import com.quandot.musicplayer.core.designsystem.color.FluidColorSet
import com.quandot.musicplayer.core.designsystem.color.OkLabColor
import com.quandot.musicplayer.core.designsystem.color.argbToOkLab
import com.quandot.musicplayer.core.designsystem.color.clampOkLabToSrgb
import com.quandot.musicplayer.core.designsystem.color.lerpOkLabToArgb
import com.quandot.musicplayer.feature.nowplaying.ui.components.BassTempoTracker
import com.quandot.musicplayer.feature.nowplaying.ui.components.computeFluidFlowSpeed
import com.quandot.musicplayer.core.designsystem.theme.AppColorTheme

// ═══ Constants ═══
private const val TEST_WINDOW_SIZE = 512
private const val RATE_48K = 48_000
private const val RATE_44K = 44_100

// ═══ Tests ═══

class AudioReactiveAnalyzerTest {

    @Test
    fun extractPcmBands_separatesBassMidTrebleAt48kHz() {
        val extractor = SpectralBandExtractor()
        val bands = FloatArray(3)

        extractor.extractPcmBands(generateSine(100f, RATE_48K), RATE_48K, 0.018f, bands)
        assertInUnitRange(bands)
        assertTrue("Expected bass (${bands[0]}) > mid (${bands[1]})", bands[0] > (bands[1] * 2f))
        assertTrue("Expected bass (${bands[0]}) > treble (${bands[2]})", bands[0] > (bands[2] * 2f))

        extractor.extractPcmBands(generateSine(1000f, RATE_48K), RATE_48K, 0.018f, bands)
        assertInUnitRange(bands)
        assertTrue("Expected mid (${bands[1]}) > bass (${bands[0]})", bands[1] > (bands[0] * 2f))
        assertTrue("Expected mid (${bands[1]}) > treble (${bands[2]})", bands[1] > (bands[2] * 2f))

        extractor.extractPcmBands(generateSine(10_000f, RATE_48K), RATE_48K, 0.018f, bands)
        assertInUnitRange(bands)
        assertTrue("Expected treble (${bands[2]}) > bass (${bands[0]})", bands[2] > (bands[0] * 2f))
        assertTrue("Expected treble (${bands[2]}) > mid (${bands[1]})", bands[2] > bands[1] * 2f)
    }

    @Test
    fun extractPcmBands_handles44100HzAndSilenceCleanly() {
        val extractor = SpectralBandExtractor()
        val bands = FloatArray(3)

        extractor.extractPcmBands(FloatArray(TEST_WINDOW_SIZE), RATE_44K, 0.018f, bands)
        assertEquals(0f, bands[0], 1e-5f)
        assertEquals(0f, bands[1], 1e-5f)
        assertEquals(0f, bands[2], 1e-5f)

        extractor.extractPcmBands(generateSine(80f, RATE_44K), RATE_44K, 0.018f, bands)
        assertTrue("Expected bass dominant at 44.1 kHz", bands[0] > bands[1] && bands[0] > bands[2])
    }

    @Test
    fun extractPcmBands_focusesStrongEnergyOnMidAndHighBassOverLowBass() {
        val lowBassExtractor = SpectralBandExtractor()
        val midBassExtractor = SpectralBandExtractor()
        val highBassExtractor = SpectralBandExtractor()
        val lowBands = FloatArray(3)
        val midBands = FloatArray(3)
        val highBands = FloatArray(3)

        lowBassExtractor.extractPcmBands(generateSine(40f, RATE_48K), RATE_48K, 0.018f, lowBands)
        midBassExtractor.extractPcmBands(generateSine(95f, RATE_48K), RATE_48K, 0.018f, midBands)
        highBassExtractor.extractPcmBands(generateSine(190f, RATE_48K), RATE_48K, 0.018f, highBands)

        assertTrue("Expected strong mid-bass (${midBands[0]}) >= 0.70", midBands[0] >= 0.70f)
        assertTrue("Expected strong high-bass (${highBands[0]}) >= 0.70", highBands[0] >= 0.70f)
        assertTrue("Expected weak low-bass (${lowBands[0]}) << mid-bass (${midBands[0]})", lowBands[0] < midBands[0] * 0.45f)
        assertTrue("Expected weak low-bass (${lowBands[0]}) << high-bass (${highBands[0]})", lowBands[0] < highBands[0] * 0.45f)
    }

    @Test
    fun asymmetricEnvelopeFollower_attacksFastAndReleasesSlowly() {
        val follower = AsymmetricEnvelopeFollower(attackTauSec = 0.040f, releaseTauSec = 0.310f)

        follower.update(1f, 1f, 1f, dtSec = 0.040f)
        val afterAttack = follower.bass
        assertTrue("Expected fast attack >= 0.60, got $afterAttack", afterAttack >= 0.60f)

        follower.update(0f, 0f, 0f, dtSec = 0.040f)
        val releaseDrop = afterAttack - follower.bass
        assertTrue(
            "Expected attack rise ($afterAttack) >> 40ms release drop ($releaseDrop)",
            afterAttack > releaseDrop * 3f,
        )
    }

    @Test
    fun albumColorExtractor_usesObsidianPearlForWhiteAndDeepVelvetStageForChromaticFluid() {
        val pureWhitePixels = IntArray(64 * 64) { 0xFFFFFFFF.toInt() }
        val whiteSet = AlbumColorExtractor.extractFromPixels(pureWhitePixels).fluid
        assertDarkFluidBounds(whiteSet)
        assertTrue("Expected clear pearl stream contrast over obsidian bg", (whiteSet.primary.l - whiteSet.bg.l) >= 0.20f)
        assertTrue("Expected pure neutral obsidian bg without blue tint", abs(whiteSet.bg.a) + abs(whiteSet.bg.b) < 0.005f)
        assertTrue("Expected pure neutral pearl primary without blue tint", abs(whiteSet.primary.a) + abs(whiteSet.primary.b) < 0.005f)

        val darkNeonPixels = IntArray(64 * 64) { idx ->
            when (idx % 4) {
                0 -> 0xFF0A0D1A.toInt()
                1 -> 0xFF1E3A8A.toInt()
                2 -> 0xFF9D174D.toInt()
                else -> 0xFF065F46.toInt()
            }
        }
        val darkSet = AlbumColorExtractor.extractFromPixels(darkNeonPixels).fluid
        assertDarkFluidBounds(darkSet)

        val emptySet = AlbumColorExtractor.extractFromPixels(IntArray(0), colorTheme = AppColorTheme.COBALT).fluid
        assertDarkFluidBounds(emptySet)
        val goldEmptySet = AlbumColorExtractor.extractFromPixels(IntArray(0), colorTheme = AppColorTheme.GOLD).fluid
        assertDarkFluidBounds(goldEmptySet)
    }

    @Test
    fun lerpOkLabToArgb_interpolatesAcrossFullGamutWithoutGrayCollapse() {
        val cyan = clampOkLabToSrgb(OkLabColor(0.55f, -0.10f, -0.04f))
        val pink = clampOkLabToSrgb(OkLabColor(0.75f, 0.12f, -0.02f))
        val midArgb = lerpOkLabToArgb(cyan, pink, 0.5f)
        val midLab = FloatArray(3)
        argbToOkLab(midArgb, midLab)

        assertTrue("Midpoint lightness (${midLab[0]}) expected between 0.55 and 0.75", midLab[0] in 0.58f..0.72f)
        assertTrue("Expected non-zero chroma in OkLab midpoint", abs(midLab[1]) + abs(midLab[2]) > 0.01f)
    }

    @Test
    fun bassTempoTracker_tracksBpmAndScalesLiquidFlowSpeedWithEnergy() {
        val slowTracker = simulateBassPulseTrain(bpm = 70f)
        val fastTracker = simulateBassPulseTrain(bpm = 165f)
        val ultraFastTracker = simulateBassPulseTrain(bpm = 240f)

        assertTrue(
            "Expected fast BPM (${fastTracker.estimatedBpm}) >> slow BPM (${slowTracker.estimatedBpm})",
            fastTracker.estimatedBpm > slowTracker.estimatedBpm + 40f,
        )
        assertTrue(
            "Expected ultra-fast BPM (${ultraFastTracker.estimatedBpm}) > fast BPM (${fastTracker.estimatedBpm})",
            ultraFastTracker.estimatedBpm > fastTracker.estimatedBpm + 25f,
        )

        val weakSpeed = computeFluidFlowSpeed(bassDrive = 0.10f, bpmFactor = 0.15f, bassFluxFactor = 0.10f)
        val slowHeavySpeed = computeFluidFlowSpeed(
            bassDrive = 0.70f,
            bpmFactor = slowTracker.bpmScale,
            bassFluxFactor = slowTracker.fluxScale,
        )
        val fastHeavySpeed = computeFluidFlowSpeed(
            bassDrive = 0.70f,
            bpmFactor = fastTracker.bpmScale,
            bassFluxFactor = fastTracker.fluxScale,
        )
        val ultraFastSpeed = computeFluidFlowSpeed(
            bassDrive = 0.70f,
            bpmFactor = ultraFastTracker.bpmScale,
            bassFluxFactor = ultraFastTracker.fluxScale,
        )

        assertTrue("Expected heavy bass ($slowHeavySpeed) >> weak bass ($weakSpeed)", slowHeavySpeed > weakSpeed * 2.5f)
        assertTrue("Expected fast 165 BPM ($fastHeavySpeed) > slow 70 BPM ($slowHeavySpeed)", fastHeavySpeed > slowHeavySpeed)
        assertTrue("Expected uncapped 240 BPM ($ultraFastSpeed) > 165 BPM ($fastHeavySpeed)", ultraFastSpeed > fastHeavySpeed)
    }

    @Test
    fun extractPcmBands_andEnvelopeFollower_rejectNonFiniteSamplesWithoutPoisoningState() {
        val extractor = SpectralBandExtractor()
        val bands = FloatArray(3)
        val poisoned = generateSine(100f, RATE_48K).also {
            it[5] = Float.NaN
            it[42] = Float.POSITIVE_INFINITY
            it[100] = Float.NEGATIVE_INFINITY
        }

        extractor.extractPcmBands(poisoned, RATE_48K, 0.018f, bands)
        assertTrue(bands.all { it.isFinite() && it in 0f..1f })

        extractor.extractPcmBands(generateSine(100f, RATE_48K), RATE_48K, 0.018f, bands)
        assertTrue(bands.all { it.isFinite() && it in 0f..1f })
        assertTrue("Expected finite bass response after NaN input", bands[0] > 0.1f)

        val follower = AsymmetricEnvelopeFollower(attackTauSec = 0.040f, releaseTauSec = 0.310f)
        follower.update(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, dtSec = 0.016f)
        assertTrue(follower.bass.isFinite() && follower.mid.isFinite() && follower.treble.isFinite())

        follower.update(0.8f, 0.6f, 0.4f, dtSec = Float.NaN)
        assertTrue(follower.bass.isFinite() && follower.mid.isFinite() && follower.treble.isFinite())

        follower.update(0.8f, 0.6f, 0.4f, dtSec = 0.040f)
        assertTrue("Expected envelope to recover after non-finite input", follower.bass > 0.4f)
    }

    private fun simulateBassPulseTrain(bpm: Float): BassTempoTracker {
        val tracker = BassTempoTracker()
        val dt = 0.016f
        val beatPeriod = 60f / bpm
        var t = 0f
        var env = 0f
        var nextBeatAt = 0.2f
        while (t < 8f) {
            if (t >= nextBeatAt) {
                env = 0.85f
                nextBeatAt += beatPeriod
            } else {
                env *= 0.78f
            }
            tracker.update(rawBass = env, dtSec = dt, isPlaying = true)
            t += dt
        }
        return tracker
    }

    private fun generateSine(freqHz: Float, sampleRate: Int): FloatArray =
        FloatArray(TEST_WINDOW_SIZE) { i ->
            (0.65 * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat()
        }

    private fun assertInUnitRange(bands: FloatArray) {
        for (v in bands) {
            assertTrue("Band energy $v out of [0, 1]", v in 0f..1f)
        }
    }

    private fun assertDarkFluidBounds(set: FluidColorSet) {
        val tol = 1e-3f
        assertTrue("bg.l=${set.bg.l} exceeded $FLUID_BG_MAX_L", set.bg.l <= FLUID_BG_MAX_L + tol)
        assertTrue("primary.l=${set.primary.l} exceeded $FLUID_ACCENT_MAX_L", set.primary.l <= FLUID_ACCENT_MAX_L + tol)
        assertTrue("secondary.l=${set.secondary.l} exceeded $FLUID_ACCENT_MAX_L", set.secondary.l <= FLUID_ACCENT_MAX_L + tol)
        assertTrue("tertiary.l=${set.tertiary.l} exceeded $FLUID_ACCENT_MAX_L", set.tertiary.l <= FLUID_ACCENT_MAX_L + tol)
        assertTrue("accent.l=${set.accent.l} exceeded $FLUID_ACCENT_MAX_L", set.accent.l <= FLUID_ACCENT_MAX_L + tol)
    }
}
