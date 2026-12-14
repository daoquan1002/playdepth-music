/**
 * AudioReactiveAnalyzerTest — Unit tests for 512-pt FFT band extraction, asymmetric envelope smoothing,
 * and OkLab perceptual lightness clamping for fluid cover palettes.
 *
 * @remarks
 * Exercises pure Kotlin DSP and OkLab math without requiring Android runtime or `Visualizer` APIs.
 *
 * @see AudioReactiveAnalyzer
 * @see FluidCoverPaletteExtractor
 */
package com.quandot.musicplayer.core.audio

// External SDK / Jetpack / third-party libraries
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Internal modules
import com.quandot.musicplayer.core.designsystem.components.FLUID_BG_MAX_L
import com.quandot.musicplayer.core.designsystem.components.FLUID_MAX_LIGHTNESS
import com.quandot.musicplayer.core.designsystem.components.FluidColorSet
import com.quandot.musicplayer.core.designsystem.components.FluidCoverPaletteExtractor
import com.quandot.musicplayer.core.designsystem.components.OkLabColor
import com.quandot.musicplayer.core.designsystem.components.argbToOkLab
import com.quandot.musicplayer.core.designsystem.components.clampFluidOkLab
import com.quandot.musicplayer.core.designsystem.components.lerpOkLabToArgb
import com.quandot.musicplayer.feature.nowplaying.ui.components.BassTempoTracker
import com.quandot.musicplayer.feature.nowplaying.ui.components.computeFluidFlowSpeed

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

        // 100 Hz -> Bass (20-250 Hz)
        extractor.extractPcmBands(generateSine(100f, RATE_48K), RATE_48K, 0.018f, bands)
        assertInUnitRange(bands)
        assertTrue("Expected bass (${bands[0]}) > mid (${bands[1]})", bands[0] > (bands[1] * 2f))
        assertTrue("Expected bass (${bands[0]}) > treble (${bands[2]})", bands[0] > (bands[2] * 2f))

        // 1000 Hz -> Mid (250-4000 Hz)
        extractor.extractPcmBands(generateSine(1000f, RATE_48K), RATE_48K, 0.018f, bands)
        assertInUnitRange(bands)
        assertTrue("Expected mid (${bands[1]}) > bass (${bands[0]})", bands[1] > (bands[0] * 2f))
        assertTrue("Expected mid (${bands[1]}) > treble (${bands[2]})", bands[1] > (bands[2] * 2f))

        // 10000 Hz -> Treble (4000-20000 Hz)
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

        // Attack over 40 ms toward 1.0 should jump > 0.60
        follower.update(1f, 1f, 1f, dtSec = 0.040f)
        val afterAttack = follower.bass
        assertTrue("Expected fast attack >= 0.60, got $afterAttack", afterAttack >= 0.60f)

        // Release over 40 ms toward 0.0 should drop much less than attack rose
        follower.update(0f, 0f, 0f, dtSec = 0.040f)
        val releaseDrop = afterAttack - follower.bass
        assertTrue(
            "Expected attack rise ($afterAttack) >> 40ms release drop ($releaseDrop)",
            afterAttack > releaseDrop * 3f,
        )
    }

    @Test
    fun fluidCoverPaletteExtractor_clampsOkLabLightnessForExtremeCovers() {
        val pureWhitePixels = IntArray(64 * 64) { 0xFFFFFFFF.toInt() }
        val whiteSet = FluidCoverPaletteExtractor.extractFromPixels(pureWhitePixels)
        assertLightnessClamped(whiteSet)

        val neonPixels = IntArray(64 * 64) { idx ->
            when (idx % 4) {
                0 -> 0xFF00FFFF.toInt() // Cyan
                1 -> 0xFFFF40FF.toInt() // Neon magenta
                2 -> 0xFFFFFF30.toInt() // Bright yellow
                else -> 0xFF20FF70.toInt() // Neon green
            }
        }
        val neonSet = FluidCoverPaletteExtractor.extractFromPixels(neonPixels)
        assertLightnessClamped(neonSet)

        val emptySet = FluidCoverPaletteExtractor.extractFromPixels(IntArray(0))
        assertLightnessClamped(emptySet)
    }

    @Test
    fun lerpOkLabToArgb_preservesLightnessCeilingAndAvoidsGrayCollapse() {
        val cyan = clampFluidOkLab(OkLabColor(0.35f, -0.10f, -0.04f), 0.18f, 0.38f)
        val pink = clampFluidOkLab(OkLabColor(0.35f, 0.12f, -0.02f), 0.18f, 0.38f)
        val midArgb = lerpOkLabToArgb(cyan, pink, 0.5f)
        val midLab = FloatArray(3)
        argbToOkLab(midArgb, midLab)

        assertTrue("Midpoint lightness (${midLab[0]}) exceeded 0.42", midLab[0] <= FLUID_MAX_LIGHTNESS + 1e-3f)
        // Cyan -> Pink midpoint in OkLab passes cleanly through blue/violet (b < 0) rather than flat gray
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

    private fun assertLightnessClamped(set: FluidColorSet) {
        val tol = 1e-3f
        assertTrue("bg.l=${set.bg.l} exceeded $FLUID_BG_MAX_L", set.bg.l <= FLUID_BG_MAX_L + tol)
        assertTrue("primary.l=${set.primary.l} exceeded $FLUID_MAX_LIGHTNESS", set.primary.l <= FLUID_MAX_LIGHTNESS + tol)
        assertTrue("secondary.l=${set.secondary.l} exceeded $FLUID_MAX_LIGHTNESS", set.secondary.l <= FLUID_MAX_LIGHTNESS + tol)
        assertTrue("accent.l=${set.accent.l} exceeded $FLUID_MAX_LIGHTNESS", set.accent.l <= FLUID_MAX_LIGHTNESS + tol)
    }
}
