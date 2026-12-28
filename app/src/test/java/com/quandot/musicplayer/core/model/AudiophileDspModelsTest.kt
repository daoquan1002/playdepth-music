/** AudiophileDspModelsTest — Unit tests for dual-mode GEQ/PEQ invariants, RBJ math, AutoEq codec, and migration. */
package com.quandot.musicplayer.core.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ═══ Unit Tests ═══
class AudiophileDspModelsTest {

    @Test
    fun hasActiveProcessing_autoBypassesWhenMasterOffOrAllStagesNeutral() {
        val defaultCfg = AudiophileDspConfig()
        assertFalse(defaultCfg.hasActiveProcessing())

        val masterOnFlat = defaultCfg.copy(masterEnabled = true)
        assertFalse(masterOnFlat.hasActiveProcessing())

        val disabledBandWithGain = masterOnFlat.copy(
            activeEqMode = EqMode.PARAMETRIC,
            parametricBands = buildPeqBands(3 to PeqBand(enabled = false, type = PeqFilterType.PEAKING, freqHz = 1000f, gainDb = 6f, q = 1.4f)),
        )
        assertFalse(disabledBandWithGain.hasActiveProcessing())

        val activePeq = masterOnFlat.copy(
            peqEnabled = true,
            activeEqMode = EqMode.PARAMETRIC,
            parametricBands = buildPeqBands(3 to PeqBand(enabled = true, type = PeqFilterType.PEAKING, freqHz = 1000f, gainDb = 4.5f, q = 1.4f)),
        )
        assertTrue(activePeq.hasActiveProcessing())
        assertTrue(activePeq.hasPeqActive())
        assertTrue(activePeq.isEqModeActive(EqMode.PARAMETRIC))
        assertFalse(activePeq.isEqModeActive(EqMode.GRAPHIC))
        assertFalse(activePeq.copy(peqEnabled = false).hasActiveProcessing())

        assertTrue(masterOnFlat.copy(crossfeedEnabled = true).hasActiveProcessing())
        assertTrue(masterOnFlat.copy(balanceDb = -1.5f).hasActiveProcessing())
        assertTrue(masterOnFlat.copy(monoFoldDown = true).hasActiveProcessing())
        assertTrue(masterOnFlat.copy(swapChannels = true).hasActiveProcessing())
        assertTrue(masterOnFlat.copy(invertPhase = true).hasActiveProcessing())

        PeqFilterType.entries.forEach { assertEquals(it, PeqFilterType.fromNativeCode(it.nativeCode)) }
    }

    @Test
    fun dualModeState_isolatesGraphicAndParametricConfigurations() {
        val gBands = buildGraphicEqBands(3f, 2f, 0f, -1f, 0f, 1f, 2f, 1f, 0f, -1f)
        val pBands = buildPeqBands(
            0 to PeqBand(true, PeqFilterType.LOW_SHELF, 105f, 5.5f, 0.71f),
            4 to PeqBand(true, PeqFilterType.PEAKING, 3250f, -3.2f, 2.8f),
        )
        val cfg = AudiophileDspConfig(
            masterEnabled = true,
            peqEnabled = true,
            activeEqMode = EqMode.GRAPHIC,
            graphicPreampDb = -3.0f,
            graphicBands = gBands,
            parametricPreampDb = -5.5f,
            parametricBands = pBands,
        ).sanitized()

        assertEquals(-3.0f, cfg.effectivePreampDb(), 0.01f)
        assertEquals(3.0f, cfg.graphicBands[0].gainDb, 0.01f)
        assertEquals(PeqFilterType.LOW_SHELF, cfg.effectiveBands()[0].type)
        assertEquals(PeqFilterType.HIGH_SHELF, cfg.effectiveBands()[9].type)

        val switched = cfg.copy(activeEqMode = EqMode.PARAMETRIC).sanitized()
        assertEquals(-5.5f, switched.effectivePreampDb(), 0.01f)
        assertEquals(PeqFilterType.LOW_SHELF, switched.effectiveBands()[0].type)
        assertEquals(105f, switched.effectiveBands()[0].freqHz, 0.01f)
        assertEquals(-3.0f, switched.graphicPreampDb, 0.01f)
        assertEquals(3.0f, switched.graphicBands[0].gainDb, 0.01f)
    }

    @Test
    fun biquadFrequencyResponse_matchesRbjPeakingGainAndAutoPreampHeadroom() {
        val bands = buildPeqBands(5 to PeqBand(enabled = true, type = PeqFilterType.PEAKING, freqHz = 1000f, gainDb = 6.0f, q = 2.0f))
        assertEquals(6.0, BiquadFrequencyResponse.evaluateDb(bands = bands, freqHz = 1000.0, preampDb = 0.0), 0.05)
        assertEquals(0.0, BiquadFrequencyResponse.evaluateDb(bands = bands, freqHz = 30.0, preampDb = 0.0), 0.05)

        val autoPreamp = BiquadFrequencyResponse.computeAutoPreampDb(bands)
        assertTrue(autoPreamp <= -5.9f)
        assertTrue(BiquadFrequencyResponse.evaluateDb(bands = bands, freqHz = 1000.0, preampDb = autoPreamp.toDouble()) <= 0.05)
    }

    @Test
    fun autoEqParser_acceptsCommaAndDotDecimalsAndExportsLocaleUs() {
        val sampleWithCommas = """
            # Localized comma decimals
            Preamp: -5,4 dB
            Filter 1: ON LSC Fc 105,5 Hz Gain 5,5 dB Q 0,71
            Filter 2: ON PK Fc 2200 Hz Gain -2.8 dB Q 1.60
            Filter 3: ON HSC Fc 9500 Hz Gain 3,2 dB Q 0,70
            Filter 4: OFF PK Fc 500 Hz Gain 4.0 dB Q 1.00
        """.trimIndent()

        val parsed = AutoEqParser.parse(sampleWithCommas)!!
        assertEquals(-5.4f, parsed.preampDb, 0.01f)
        assertEquals(4, parsed.parsedFilterCount)
        assertEquals(PeqFilterType.LOW_SHELF, parsed.bands[0].type)
        assertEquals(105.5f, parsed.bands[0].freqHz, 0.05f)
        assertEquals(5.5f, parsed.bands[0].gainDb, 0.01f)
        assertEquals(0.71f, parsed.bands[0].q, 0.01f)
        assertEquals(PeqFilterType.PEAKING, parsed.bands[1].type)
        assertEquals(-2.8f, parsed.bands[1].gainDb, 0.01f)
        assertEquals(PeqFilterType.HIGH_SHELF, parsed.bands[2].type)
        assertFalse(parsed.bands[3].enabled)

        val exported = AutoEqParser.export(parsed.preampDb, parsed.bands)
        assertTrue(exported.contains("Preamp: -5.4 dB"))
        assertTrue(exported.contains("Q 0.71"))
        assertFalse(exported.contains(','))

        val reparsed = AutoEqParser.parse(exported)!!
        assertEquals(parsed.preampDb, reparsed.preampDb, 0.1f)
        assertEquals(parsed.bands[0].gainDb, reparsed.bands[0].gainDb, 0.1f)
        assertEquals(parsed.bands[1].freqHz, reparsed.bands[1].freqHz, 1.0f)

        assertNull(AutoEqParser.parse("not a valid autoeq file"))
        assertEquals(-3.25f, parseLocalizedFloat(" -3,25 ")!!, 0.001f)
        assertEquals(1234.5f, parseLocalizedFloat("1234.5")!!, 0.001f)
        assertNull(parseLocalizedFloat("NaN"))
        assertNull(parseLocalizedFloat("  "))
    }

    @Test
    fun snapToGraphicEq_snapsNearbyFrequenciesAndFlagsNonIsoProfiles() {
        val raw = """
            Preamp: -14.0 dB
            Filter 1: ON PK Fc 32 Hz Gain 4.0 dB Q 1.41
            Filter 2: ON PK Fc 64 Hz Gain 10.0 dB Q 1.41
            Filter 3: ON PK Fc 60 Hz Gain 5.0 dB Q 1.41
            Filter 4: ON LSC Fc 105 Hz Gain 3.0 dB Q 0.71
        """.trimIndent()
        val snapped = AutoEqParser.snapToGraphicEq(AutoEqParser.parse(raw)!!)
        assertTrue(snapped.hasWarnings)
        assertTrue(snapped.preampClamped)
        assertEquals(GRAPHIC_EQ_MIN_GAIN_DB, snapped.preampDb, 0.01f)
        assertEquals(4.0f, snapped.bands[0].gainDb, 0.01f)
        assertEquals(GRAPHIC_EQ_MAX_GAIN_DB, snapped.bands[1].gainDb, 0.01f)
        assertEquals(1, snapped.nonPeakingCount)
        assertEquals(1, snapped.clippedBandCount)
        assertTrue(snapped.snappedCount >= 2)
    }

    @Test
    fun jsonCodec_roundTripsSplitConfigAndCustomPresetModes() {
        val original = AudiophileDspConfig(
            masterEnabled = true,
            peqEnabled = true,
            activeEqMode = EqMode.PARAMETRIC,
            graphicPreampDb = -2.0f,
            graphicBands = buildGraphicEqBands(2f, 1f, 0f, 0f, 0f, 0f, 1f, 2f, 1f, 0f),
            parametricPreampDb = -4.2f,
            parametricBands = buildPeqBands(
                0 to PeqBand(true, PeqFilterType.LOW_SHELF, 80f, 3.5f, 0.71f),
                6 to PeqBand(true, PeqFilterType.PEAKING, 3200f, -2.0f, 2.4f),
            ),
            crossfeedEnabled = true,
            crossfeedCutoffHz = 650f,
            crossfeedFeedDb = 9.5f,
            balanceDb = 1.5f,
            swapChannels = true,
            invertPhase = true,
            limiterEnabled = true,
            activeParametricPresetId = "user_peq_1",
        )
        val decoded = AudiophileDspCodec.decodeConfigString(AudiophileDspCodec.encodeConfigString(original))
        assertTrue(decoded.masterEnabled)
        assertEquals(EqMode.PARAMETRIC, decoded.activeEqMode)
        assertEquals(-2.0f, decoded.graphicPreampDb, 0.01f)
        assertEquals(2.0f, decoded.graphicBands[0].gainDb, 0.01f)
        assertEquals(-4.2f, decoded.parametricPreampDb, 0.01f)
        assertEquals(PeqFilterType.LOW_SHELF, decoded.parametricBands[0].type)
        assertEquals(3.5f, decoded.parametricBands[0].gainDb, 0.01f)
        assertTrue(decoded.crossfeedEnabled)
        assertEquals(650f, decoded.crossfeedCutoffHz, 0.1f)
        assertEquals(9.5f, decoded.crossfeedFeedDb, 0.01f)
        assertTrue(abs(decoded.balanceDb - 1.5f) < 0.01f)
        assertTrue(decoded.swapChannels)
        assertTrue(decoded.invertPhase)

        val peqPreset = DspPreset("user_peq_1", "My IEM PEQ", false, original, EqMode.PARAMETRIC)
        val geqPreset = DspPreset("user_geq_1", "My GEQ", false, original.copy(activeEqMode = EqMode.GRAPHIC), EqMode.GRAPHIC)
        val presetsJson = AudiophileDspCodec.encodePresetsString(listOf(peqPreset, geqPreset) + BUILT_IN_DSP_PRESETS + BUILT_IN_PEQ_PRESETS)
        val decodedPresets = AudiophileDspCodec.decodePresetsString(presetsJson)
        assertEquals(2, decodedPresets.size)
        assertEquals(EqMode.PARAMETRIC, decodedPresets[0].mode)
        assertEquals(EqMode.GRAPHIC, decodedPresets[1].mode)
        assertFalse(decodedPresets[0].isBuiltIn)
    }

    @Test
    fun legacyPresetMigration_infersGraphicVsParametricMode() {
        val legacyGraphicBandsJson = GRAPHIC_EQ_FREQS_HZ.joinToString(",") { freq ->
            """{"enabled":true,"type":"PEAKING","freqHz":$freq,"gainDb":2.0,"q":1.41}"""
        }
        val legacyPeqBandsJson = GRAPHIC_EQ_FREQS_HZ.mapIndexed { idx, freq ->
            if (idx == 0) """{"enabled":true,"type":"LOW_SHELF","freqHz":105.0,"gainDb":4.5,"q":0.71}"""
            else """{"enabled":true,"type":"PEAKING","freqHz":$freq,"gainDb":0.0,"q":1.41}"""
        }.joinToString(",")
        val legacyJson = """
            [
              {"id":"legacy_g","name":"Old GEQ","isBuiltIn":false,"config":{"preampDb":-2.0,"bands":[$legacyGraphicBandsJson]}},
              {"id":"legacy_p","name":"Old PEQ","isBuiltIn":false,"config":{"preampDb":-4.5,"bands":[$legacyPeqBandsJson]}}
            ]
        """.trimIndent()

        val migrated = AudiophileDspCodec.decodePresetsString(legacyJson)
        assertEquals(2, migrated.size)
        assertEquals(EqMode.GRAPHIC, migrated[0].mode)
        assertEquals(-2.0f, migrated[0].config.graphicPreampDb, 0.01f)
        assertEquals(EqMode.PARAMETRIC, migrated[1].mode)
        assertEquals(-4.5f, migrated[1].config.parametricPreampDb, 0.01f)
        assertEquals(PeqFilterType.LOW_SHELF, migrated[1].config.parametricBands[0].type)
    }

    @Test
    fun builtInPresets_matchDeclaredModesAndIsoLayout() {
        BUILT_IN_DSP_PRESETS.forEach { preset ->
            assertEquals(EqMode.GRAPHIC, preset.mode)
            assertTrue(isIsoGraphicEqLayout(preset.config.graphicBands))
        }
        assertTrue(BUILT_IN_PEQ_PRESETS.all { it.mode == EqMode.PARAMETRIC })
    }

    @Test
    fun sectionModificationPredicates_detectOnlyTheirOwnOverrides() {
        val clean = AudiophileDspConfig()
        assertFalse(clean.hasModifiedEqOrPreamp())
        assertFalse(clean.hasGraphicEqModified())
        assertFalse(clean.hasParametricEqModified())
        assertFalse(clean.hasModifiedCrossfeed())
        assertFalse(clean.hasModifiedStereoTools())

        assertTrue(clean.copy(peqEnabled = true).hasModifiedEqOrPreamp())
        assertTrue(clean.copy(graphicPreampDb = -2.5f).hasGraphicEqModified())
        assertFalse(clean.copy(graphicPreampDb = -2.5f).hasParametricEqModified())
        assertTrue(clean.copy(parametricBands = buildPeqBands(0 to PeqBand(true, PeqFilterType.PEAKING, 31f, 1.5f, 1.41f))).hasParametricEqModified())
        assertFalse(clean.copy(crossfeedEnabled = true).hasModifiedEqOrPreamp())

        assertTrue(clean.copy(crossfeedEnabled = true).hasModifiedCrossfeed())
        assertTrue(clean.copy(crossfeedCutoffHz = CrossfeedPreset.JAN_MEIER.cutoffHz).hasModifiedCrossfeed())
        assertTrue(clean.copy(crossfeedFeedDb = CrossfeedPreset.CHU_MOY.feedDb).hasModifiedCrossfeed())
        assertFalse(clean.copy(graphicPreampDb = 3.0f).hasModifiedCrossfeed())

        assertTrue(clean.copy(balanceDb = -1.0f).hasModifiedStereoTools())
        assertTrue(clean.copy(monoFoldDown = true).hasModifiedStereoTools())
        assertTrue(clean.copy(swapChannels = true).hasModifiedStereoTools())
        assertTrue(clean.copy(invertPhase = true).hasModifiedStereoTools())
        assertTrue(clean.copy(limiterEnabled = false).hasModifiedStereoTools())
        assertFalse(clean.copy(crossfeedEnabled = true).hasModifiedStereoTools())
    }

    @Test
    fun deviceProfiles_isolateAllFourOutputDevicesAndRoundTripJson() {
        val speakerCfg = AudiophileDspConfig(true, activeEqMode = EqMode.GRAPHIC, graphicPreampDb = -2.0f, graphicBands = buildGraphicEqBands(-1f, 0f, 1f, 2f, 1f, 0f, 0f, 0f, 0f, 0f))
        val btCfg = AudiophileDspConfig(true, activeEqMode = EqMode.PARAMETRIC, parametricPreampDb = -4.5f, parametricBands = buildPeqBands(0 to PeqBand(true, PeqFilterType.LOW_SHELF, 100f, 4.5f, 0.71f)))
        val usbCfg = AudiophileDspConfig(false, activeEqMode = EqMode.GRAPHIC)

        val profiles = DspDeviceProfiles()
            .withConfig(DspOutputDevice.SPEAKER, speakerCfg)
            .withConfig(DspOutputDevice.BLUETOOTH, btCfg)
            .withConfig(DspOutputDevice.USB_DAC, usbCfg)
        val decoded = AudiophileDspCodec.decodeDeviceProfilesString(AudiophileDspCodec.encodeDeviceProfilesString(profiles))

        assertTrue(decoded.configFor(DspOutputDevice.SPEAKER).masterEnabled)
        assertEquals(2.0f, decoded.configFor(DspOutputDevice.SPEAKER).graphicBands[3].gainDb, 0.01f)
        assertEquals(EqMode.PARAMETRIC, decoded.configFor(DspOutputDevice.BLUETOOTH).activeEqMode)
        assertEquals(4.5f, decoded.configFor(DspOutputDevice.BLUETOOTH).parametricBands[0].gainDb, 0.01f)
        assertFalse(decoded.configFor(DspOutputDevice.USB_DAC).masterEnabled)
        assertFalse(decoded.configFor(DspOutputDevice.WIRED_HEADPHONES).hasModifiedEqOrPreamp())
    }

    @Test
    fun deviceProfiles_migratesLegacySingleConfigOnlyIntoSeedDevice() {
        val legacyCfg = AudiophileDspConfig(true, activeEqMode = EqMode.GRAPHIC, graphicPreampDb = -3.0f, graphicBands = buildGraphicEqBands(3f, 2f))
        val migrated = AudiophileDspCodec.decodeDeviceProfilesString(null, legacyFallbackConfig = legacyCfg, legacySeedDevice = DspOutputDevice.BLUETOOTH)
        assertTrue(migrated.configFor(DspOutputDevice.BLUETOOTH).masterEnabled)
        assertEquals(3.0f, migrated.configFor(DspOutputDevice.BLUETOOTH).graphicBands[0].gainDb, 0.01f)
        assertFalse(migrated.configFor(DspOutputDevice.SPEAKER).masterEnabled)
        assertFalse(migrated.configFor(DspOutputDevice.WIRED_HEADPHONES).masterEnabled)
        assertFalse(migrated.configFor(DspOutputDevice.USB_DAC).masterEnabled)
    }

    @Test
    fun effectiveGraphicEq_extractsCommonGainAcrossAllSampleRatesAndScenarios() {
        val sampleRates = doubleArrayOf(44_100.0, 48_000.0, 96_000.0, 192_000.0)
        val gridPoints = 200
        val logMin = ln(PEQ_MIN_FREQ_HZ.toDouble())
        val logMax = ln(PEQ_MAX_FREQ_HZ.toDouble())
        val freqs = DoubleArray(gridPoints) { exp(logMin + ((it.toDouble() / (gridPoints - 1).toDouble()) * (logMax - logMin))) }
        data class Scenario(val name: String, val preampDb: Float, val gains: FloatArray)
        val scenarios = listOf(
            Scenario("amp0_all-12", 0f, FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { -12f }),
            Scenario("amp0_all+12", 0f, FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { 12f }),
            Scenario("amp-12_all-12", -12f, FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { -12f }),
            Scenario("amp+12_all+12_clamped", 12f, FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { 12f }),
            Scenario("9x-12_1k-8", 0f, FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { if (it == 5) -8f else -12f }),
            Scenario("9x-12_16k-8", 0f, FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { if (it == 9) -8f else -12f }),
            Scenario("vshape_-12x5_+12x5", 0f, FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { if (it < 5) -12f else 12f }),
        )

        for (sc in scenarios) {
            val rawBands = buildGraphicEqBands(*sc.gains)
            for (fs in sampleRates) {
                val resolved = resolveEffectiveGraphicEq(sc.preampDb, rawBands, fs)
                assertTrue(resolved.preampDb in PREAMP_MIN_DB..PREAMP_MAX_DB)
                assertTrue(resolved.bands.all { it.gainDb in PEQ_MIN_GAIN_DB..PEQ_MAX_GAIN_DB })

                var minDb = Double.POSITIVE_INFINITY
                var maxDb = Double.NEGATIVE_INFINITY
                for (f in freqs) {
                    val db = BiquadFrequencyResponse.evaluateDb(resolved.bands, f, resolved.preampDb.toDouble(), fs)
                    if (db < minDb) minDb = db
                    if (db > maxDb) maxDb = db
                }
                val ripple = maxDb - minDb
                when (sc.name) {
                    "amp0_all-12" -> {
                        assertEquals(-12.0f, resolved.preampDb, 0.01f)
                        assertEquals(0.0, ripple, 0.001)
                        assertEquals(-12.0, minDb, 0.001)
                        assertTrue(resolved.bands.none { it.hasEffect() })
                    }
                    "amp0_all+12" -> {
                        assertEquals(12.0f, resolved.preampDb, 0.01f)
                        assertEquals(0.0, ripple, 0.001)
                        assertEquals(12.0, maxDb, 0.001)
                        assertTrue(resolved.bands.none { it.hasEffect() })
                    }
                    "amp-12_all-12" -> {
                        assertEquals(-24.0f, resolved.preampDb, 0.01f)
                        assertEquals(0.0, ripple, 0.001)
                        assertEquals(-24.0, minDb, 0.001)
                        assertTrue(resolved.bands.none { it.hasEffect() })
                    }
                    "amp+12_all+12_clamped" -> {
                        assertEquals(12.0f, resolved.preampDb, 0.01f)
                        assertEquals(0.0f, resolved.extractedCommonGainDb, 0.01f)
                        assertTrue("Residual ripple too high at $fs Hz: $ripple", ripple < 1.0)
                    }
                    "9x-12_1k-8" -> {
                        assertEquals(-12.0f, resolved.preampDb, 0.01f)
                        assertEquals(-8.0, maxDb, 0.15)
                        assertTrue("Floor dip too deep at $fs Hz: $minDb", minDb >= -12.6)
                    }
                    "9x-12_16k-8" -> {
                        assertEquals(-12.0f, resolved.preampDb, 0.01f)
                        assertTrue("16k peak out of expected range at $fs Hz: $maxDb", maxDb in -8.2..-7.2)
                        assertTrue("Floor dip too deep at $fs Hz: $minDb", minDb >= -12.6)
                    }
                    "vshape_-12x5_+12x5" -> {
                        assertEquals(0.0f, resolved.extractedCommonGainDb, 0.01f)
                        assertTrue(resolved.bands.all { it.gainDb in PEQ_MIN_GAIN_DB..PEQ_MAX_GAIN_DB })
                    }
                }
            }
        }
    }

    @Test
    fun autoEqExport_graphicModeKeepsStandardIsoPeakingFormat() {
        val cfg = AudiophileDspConfig(true, activeEqMode = EqMode.GRAPHIC, graphicPreampDb = -2.0f, graphicBands = buildGraphicEqBands(*FloatArray(AUDIOPHILE_MAX_PEQ_BANDS) { -12f }))
        val exported = AutoEqParser.export(cfg)
        assertTrue(exported.contains("Filter 1: ON PK Fc 31 Hz Gain -12.0 dB Q 1.41"))
        assertTrue(exported.contains("Filter 10: ON PK Fc 16000 Hz Gain -12.0 dB Q 1.41"))
        assertFalse(exported.contains("LSC"))
        assertFalse(exported.contains("HSC"))
    }

    @Test
    fun compressorConfig_defaultsBypassSanitizesAndMigratesLegacyJson() {
        val defaultCfg = AudiophileDspConfig()
        assertFalse(defaultCfg.compressorEnabled)
        assertFalse(defaultCfg.isCompressorActive())
        assertFalse(defaultCfg.hasActiveProcessing())
        assertFalse(defaultCfg.hasCompressorModified())
        assertEquals(COMP_DEFAULT_ATTACK_MS, defaultCfg.compressorAttackMs, 0.001f)
        assertEquals(COMP_DEFAULT_RELEASE_MS, defaultCfg.compressorReleaseMs, 0.001f)
        assertEquals(COMP_DEFAULT_RATIO, defaultCfg.compressorRatio, 0.001f)
        assertEquals(COMP_DEFAULT_FREQ_HZ, defaultCfg.compressorFreqHz, 0.001f)
        assertEquals(COMP_DEFAULT_THRESHOLD_DB, defaultCfg.compressorThresholdDb, 0.001f)
        assertEquals(COMP_DEFAULT_GAIN_DB, defaultCfg.compressorGainDb, 0.001f)

        assertFalse(defaultCfg.copy(masterEnabled = false, compressorEnabled = true).isCompressorActive())
        assertTrue(defaultCfg.copy(masterEnabled = true, compressorEnabled = true).isCompressorActive())

        val extreme = defaultCfg.copy(compressorAttackMs = -5f, compressorReleaseMs = 9999f, compressorRatio = Float.NaN, compressorFreqHz = 50_000f, compressorThresholdDb = -120f, compressorGainDb = 35f).sanitized()
        assertEquals(COMP_MIN_ATTACK_MS, extreme.compressorAttackMs, 0.001f)
        assertEquals(COMP_MAX_RELEASE_MS, extreme.compressorReleaseMs, 0.001f)
        assertEquals(COMP_DEFAULT_RATIO, extreme.compressorRatio, 0.001f)
        assertEquals(COMP_MAX_FREQ_HZ, extreme.compressorFreqHz, 0.001f)
        assertEquals(COMP_MIN_THRESHOLD_DB, extreme.compressorThresholdDb, 0.001f)
        assertEquals(COMP_MAX_GAIN_DB, extreme.compressorGainDb, 0.001f)

        val migrated = AudiophileDspCodec.decodeConfigString("""{"masterEnabled":true,"peqEnabled":false,"preampDb":0.0}""")
        assertTrue(migrated.masterEnabled)
        assertFalse(migrated.compressorEnabled)
        assertEquals(COMP_DEFAULT_ATTACK_MS, migrated.compressorAttackMs, 0.001f)
        assertEquals(COMP_DEFAULT_RELEASE_MS, migrated.compressorReleaseMs, 0.001f)
        assertEquals(COMP_DEFAULT_RATIO, migrated.compressorRatio, 0.001f)
        assertEquals(COMP_DEFAULT_FREQ_HZ, migrated.compressorFreqHz, 0.001f)
        assertEquals(COMP_DEFAULT_THRESHOLD_DB, migrated.compressorThresholdDb, 0.001f)
        assertEquals(COMP_DEFAULT_GAIN_DB, migrated.compressorGainDb, 0.001f)
    }

    @Test
    fun compressorMath_roundTripsLogAndLinearMappingsAndSteps() {
        CompressorParam.entries.forEach { param ->
            listOf(0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1f).forEach { f ->
                assertEquals("Round-trip failed for $param at f=$f", f, param.valueToFraction(param.fractionToValue(f)), 0.001f)
            }
            assertEquals(param.defaultValue, param.fractionToValue(param.valueToFraction(param.defaultValue)), 0.01f)
        }
        assertEquals(10.0f, stepCompressorValue(CompressorParam.ATTACK, 9.5f, 1), 0.001f)
        assertEquals(11.0f, stepCompressorValue(CompressorParam.ATTACK, 10.0f, 1), 0.001f)
        assertEquals(95.0f, stepCompressorValue(CompressorParam.RELEASE, 100.0f, -1), 0.001f)
        assertEquals(110.0f, stepCompressorValue(CompressorParam.RELEASE, 100.0f, 1), 0.001f)
        assertEquals(3.9f, stepCompressorValue(CompressorParam.RATIO, 4.0f, -1), 0.001f)
        assertEquals(4.5f, stepCompressorValue(CompressorParam.RATIO, 4.0f, 1), 0.001f)
        assertEquals(-17.5f, stepCompressorValue(CompressorParam.THRESHOLD, -18.0f, 1), 0.001f)
        assertEquals(0.5f, stepCompressorValue(CompressorParam.GAIN, 0.0f, 1), 0.001f)
        assertTrue(stepCompressorValue(CompressorParam.FREQUENCY, 1000.0f, 1) > 1000.0f)
        assertTrue(stepCompressorValue(CompressorParam.FREQUENCY, 1000.0f, -1) < 1000.0f)
    }

    @Test
    fun compressorRatioOne_producesZeroGainReduction() {
        val slope = 1.0 - (1.0 / COMP_MIN_RATIO.toDouble())
        val levelDb = -6.0
        val thresholdDb = -60.0
        val targetGrDb = if ((levelDb > thresholdDb) && (slope > 0.0)) (thresholdDb - levelDb) * slope else 0.0
        assertEquals(0.0, slope, 1e-12)
        assertEquals(0.0, targetGrDb, 1e-12)
    }

    @Test
    fun crossfeedAndStereoTools_presetsClampingAndBypassInvariants() {
        assertEquals(CrossfeedPreset.DEFAULT, CrossfeedPreset.match(700f, 4.5f))
        assertEquals(CrossfeedPreset.SUBTLE, CrossfeedPreset.match(800f, 3.0f))
        assertEquals(CrossfeedPreset.CHU_MOY, CrossfeedPreset.match(700f, 6.0f))
        assertEquals(CrossfeedPreset.STUDIO_NEARFIELD, CrossfeedPreset.match(550f, 7.5f))
        assertEquals(CrossfeedPreset.JAN_MEIER, CrossfeedPreset.match(650f, 9.5f))
        assertEquals(CrossfeedPreset.CUSTOM, CrossfeedPreset.match(850f, 7.2f))

        val defaultCfg = AudiophileDspConfig()
        assertFalse(defaultCfg.hasStereoToolsActive())
        assertFalse(defaultCfg.hasModifiedStereoTools())
        assertFalse(defaultCfg.hasModifiedCrossfeed())
        assertFalse(defaultCfg.copy(masterEnabled = true, limiterEnabled = true).hasActiveProcessing())

        val clamped = defaultCfg.copy(crossfeedCutoffHz = 250f, crossfeedFeedDb = 25f, balanceDb = -30f).sanitized()
        assertEquals(CROSSFEED_MIN_CUTOFF_HZ, clamped.crossfeedCutoffHz, 0.001f)
        assertEquals(CROSSFEED_MAX_FEED_DB, clamped.crossfeedFeedDb, 0.001f)
        assertEquals(BALANCE_MIN_DB, clamped.balanceDb, 0.001f)

        val monoActive = defaultCfg.copy(masterEnabled = true, monoFoldDown = true)
        assertTrue(monoActive.hasStereoToolsActive())
        assertTrue(monoActive.hasModifiedStereoTools())
        assertTrue(monoActive.hasActiveProcessing())
    }

    @Test
    fun profileCardVisibility_matchesFourAndSixCardSpecs() {
        assertEquals(listOf(DspMenuModule.GRAPHIC_EQ, DspMenuModule.PARAMETRIC_EQ, DspMenuModule.STEREO_TOOLS), visibleDspModulesForDevice(DspOutputDevice.SPEAKER))
        val headphoneModules = listOf(DspMenuModule.GRAPHIC_EQ, DspMenuModule.PARAMETRIC_EQ, DspMenuModule.CROSSFEED, DspMenuModule.SURROUND, DspMenuModule.COMPRESSOR, DspMenuModule.STEREO_TOOLS)
        assertEquals(headphoneModules, visibleDspModulesForDevice(DspOutputDevice.BLUETOOTH))
        assertEquals(headphoneModules, visibleDspModulesForDevice(DspOutputDevice.WIRED_HEADPHONES))
        assertEquals(headphoneModules, visibleDspModulesForDevice(DspOutputDevice.USB_DAC))
    }

    @Test
    fun surround_defaultsSanitizeRouteBypassAndLegacyJson() {
        val btDefault = defaultConfigForDevice(DspOutputDevice.BLUETOOTH)
        assertFalse(btDefault.crossfeedEnabled)
        assertFalse(btDefault.surroundEnabled)
        assertTrue(btDefault.limiterEnabled)
        val speakerDefault = defaultConfigForDevice(DspOutputDevice.SPEAKER)
        assertFalse(speakerDefault.crossfeedEnabled)
        assertFalse(speakerDefault.surroundEnabled)
        assertFalse(speakerDefault.compressorEnabled)

        val surroundOn = AudiophileDspConfig(masterEnabled = true, surroundEnabled = true)
        assertFalse(surroundOn.isSurroundActive(DspOutputDevice.SPEAKER))
        assertTrue(surroundOn.isSurroundActive(DspOutputDevice.BLUETOOTH))
        assertTrue(surroundOn.isSurroundActive(DspOutputDevice.WIRED_HEADPHONES))
        assertTrue(surroundOn.isSurroundActive(DspOutputDevice.USB_DAC))
        assertEquals(1.0f, AudiophileDspConfig(surroundWidth = 2.5f).sanitized().surroundWidth, 0.001f)

        val legacy = AudiophileDspCodec.decodeConfigString("""{"masterEnabled":true,"peqEnabled":false,"speakerBoostEnabled":true}""")
        assertFalse(legacy.surroundEnabled)
        assertEquals(SurroundPreset.MUSIC, legacy.surroundPreset)
        assertEquals(SURROUND_DEFAULT_WIDTH, legacy.surroundWidth, 0.001f)
    }

    @Test
    fun hasActiveProcessingForChannels_gatesCrossfeedAndSurroundToStereoNonSpeaker() {
        val crossfeedOnly = AudiophileDspConfig(masterEnabled = true, crossfeedEnabled = true)
        assertFalse(crossfeedOnly.hasActiveProcessing(1, DspOutputDevice.WIRED_HEADPHONES))
        assertFalse(crossfeedOnly.hasActiveProcessing(6, DspOutputDevice.USB_DAC))
        assertFalse(crossfeedOnly.hasActiveProcessing(2, DspOutputDevice.SPEAKER))
        assertTrue(crossfeedOnly.hasActiveProcessing(2, DspOutputDevice.WIRED_HEADPHONES))

        val surroundOnly = AudiophileDspConfig(masterEnabled = true, surroundEnabled = true)
        assertFalse(surroundOnly.hasActiveProcessing(1, DspOutputDevice.BLUETOOTH))
        assertFalse(surroundOnly.hasActiveProcessing(2, DspOutputDevice.SPEAKER))
        assertTrue(surroundOnly.hasActiveProcessing(2, DspOutputDevice.BLUETOOTH))

        val compressorOnly = AudiophileDspConfig(masterEnabled = true, compressorEnabled = true)
        assertTrue(compressorOnly.hasActiveProcessing(1, DspOutputDevice.USB_DAC))
        assertFalse(compressorOnly.hasActiveProcessing(2, DspOutputDevice.SPEAKER))
    }
}
