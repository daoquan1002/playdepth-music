/** AudiophileDspModels — Immutable DSP domain models, built-in presets, and RBJ response math. */
package com.quandot.musicplayer.core.model

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

// ═══ Constants ═══
const val AUDIOPHILE_MAX_PEQ_BANDS = 10
const val PEQ_MIN_FREQ_HZ = 20f
const val PEQ_MAX_FREQ_HZ = 20_000f
const val PEQ_MIN_GAIN_DB = -18f
const val PEQ_MAX_GAIN_DB = 18f
const val PEQ_MIN_Q = 0.10f
const val PEQ_MAX_Q = 18.0f
const val GRAPHIC_EQ_MIN_GAIN_DB = -12f
const val GRAPHIC_EQ_MAX_GAIN_DB = 12f
const val GRAPHIC_EQ_Q = 1.41f
const val PREAMP_MIN_DB = -24f
const val PREAMP_MAX_DB = 12f
const val CROSSFEED_MIN_CUTOFF_HZ = 500f
const val CROSSFEED_MAX_CUTOFF_HZ = 1200f
const val CROSSFEED_MIN_FEED_DB = 1.0f
const val CROSSFEED_MAX_FEED_DB = 15.0f
const val BALANCE_MIN_DB = -12.0f
const val BALANCE_MAX_DB = 12.0f
const val SURROUND_DEFAULT_WIDTH = 0.55f
const val SURROUND_EARLY_REFL_MAX_SAMPLE_RATE_HZ = 192_000
const val PRESET_ID_FLAT = "builtin_flat"
const val PRESET_ID_PEQ_FLAT = "builtin_peq_flat"
const val RESPONSE_REF_SAMPLE_RATE = 48_000.0

val GRAPHIC_EQ_FREQS_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
val GRAPHIC_EQ_SHORT_LABELS = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

internal const val FLAT_DB_EPSILON = 0.01f
internal const val MIN_VALID_SAMPLE_RATE_HZ = 8_000.0
internal const val GRAPHIC_LS_CORNER_HZ = 48.0f
internal const val GRAPHIC_HS_CORNER_HZ = 10_800.0f
internal const val GRAPHIC_SHELF_Q = 0.707f
internal const val GRAPHIC_MID_PK_Q = 0.85f
internal const val GRAPHIC_SOLVER_PROBE_DB = 6.0
internal const val GRAPHIC_SOLVER_PIVOT_EPS = 1e-12
internal const val AUTO_PREAMP_GRID_POINTS = 192
internal const val ISO_FREQ_TOLERANCE_HZ = 1.5f
internal const val ISO_Q_TOLERANCE = 0.05f
internal val DEFAULT_ISO_CENTER_FREQS = GRAPHIC_EQ_FREQS_HZ

// ═══ Types & State ═══
@Serializable
enum class EqMode {
    GRAPHIC,
    PARAMETRIC,
}

@Serializable
enum class DspOutputDevice(val nativeCode: Int) {
    SPEAKER(0),
    WIRED_HEADPHONES(1),
    BLUETOOTH(2),
    USB_DAC(3),
}

@Serializable
enum class SurroundPreset(val nativeCode: Int) {
    NATURAL(0),
    MUSIC(1),
    CINEMA(2),
}

enum class DspMenuModule {
    GRAPHIC_EQ,
    PARAMETRIC_EQ,
    COMPRESSOR,
    CROSSFEED,
    SURROUND,
    STEREO_TOOLS,
}

fun visibleDspModulesForDevice(device: DspOutputDevice): List<DspMenuModule> = when (device) {
    DspOutputDevice.SPEAKER -> listOf(
        DspMenuModule.GRAPHIC_EQ,
        DspMenuModule.PARAMETRIC_EQ,
        DspMenuModule.STEREO_TOOLS,
    )
    DspOutputDevice.BLUETOOTH,
    DspOutputDevice.WIRED_HEADPHONES,
    DspOutputDevice.USB_DAC,
    -> listOf(
        DspMenuModule.GRAPHIC_EQ,
        DspMenuModule.PARAMETRIC_EQ,
        DspMenuModule.CROSSFEED,
        DspMenuModule.SURROUND,
        DspMenuModule.COMPRESSOR,
        DspMenuModule.STEREO_TOOLS,
    )
}

@Serializable
enum class PeqFilterType(
    val nativeCode: Int,
    val shortLabel: String,
    val apoCode: String,
) {
    BYPASS(0, "OFF", "None"),
    PEAKING(1, "PK", "PK"),
    LOW_SHELF(2, "LS", "LSC"),
    HIGH_SHELF(3, "HS", "HSC"),
    LOW_PASS(4, "LP", "LPQ"),
    HIGH_PASS(5, "HP", "HPQ"),
    BAND_PASS(6, "BP", "BP"),
    ;

    fun supportsGain(): Boolean = (this == PEAKING) || (this == LOW_SHELF) || (this == HIGH_SHELF)

    companion object {
        fun fromNativeCode(code: Int): PeqFilterType =
            entries.firstOrNull { it.nativeCode == code } ?: PEAKING

        fun fromApoCode(raw: String): PeqFilterType = when (raw.trim().uppercase(Locale.US)) {
            "PK", "PEAK", "PEAKING" -> PEAKING
            "LS", "LSC", "LOWSHELF", "LOW_SHELF" -> LOW_SHELF
            "HS", "HSC", "HIGHSHELF", "HIGH_SHELF" -> HIGH_SHELF
            "LP", "LPQ", "LOWPASS", "LOW_PASS" -> LOW_PASS
            "HP", "HPQ", "HIGHPASS", "HIGH_PASS" -> HIGH_PASS
            "BP", "BANDPASS", "BAND_PASS" -> BAND_PASS
            "NONE", "NO", "OFF", "BYPASS" -> BYPASS
            else -> PEAKING
        }
    }
}

enum class CrossfeedPreset(
    val cutoffHz: Float,
    val feedDb: Float,
) {
    DEFAULT(700f, 4.5f),
    SUBTLE(800f, 3.0f),
    CHU_MOY(700f, 6.0f),
    STUDIO_NEARFIELD(550f, 7.5f),
    JAN_MEIER(650f, 9.5f),
    CUSTOM(700f, 4.5f),
    ;

    companion object {
        fun match(cutoffHz: Float, feedDb: Float): CrossfeedPreset =
            entries.firstOrNull { preset ->
                (preset != CUSTOM) &&
                    (abs(preset.cutoffHz - cutoffHz) < 5f) &&
                    (abs(preset.feedDb - feedDb) < 0.15f)
            } ?: CUSTOM
    }
}

@Immutable
@Serializable
data class PeqBand(
    val enabled: Boolean = true,
    val type: PeqFilterType = PeqFilterType.PEAKING,
    val freqHz: Float = 1000f,
    val gainDb: Float = 0f,
    val q: Float = 1.41f,
) {
    fun hasEffect(): Boolean {
        if (!enabled || (type == PeqFilterType.BYPASS)) return false
        return if (type.supportsGain()) abs(gainDb) >= FLAT_DB_EPSILON else true
    }

    fun sanitized(): PeqBand = copy(
        freqHz = freqHz.sanitizeFinite(PEQ_MIN_FREQ_HZ, PEQ_MAX_FREQ_HZ, 1000f),
        gainDb = gainDb.sanitizeFinite(PEQ_MIN_GAIN_DB, PEQ_MAX_GAIN_DB, 0f),
        q = q.sanitizeFinite(PEQ_MIN_Q, PEQ_MAX_Q, 1.41f),
    )
}

@Immutable
@Serializable
data class AudiophileDspConfig(
    val masterEnabled: Boolean = false,
    val peqEnabled: Boolean = false,
    val preampDb: Float = 0f,
    val bands: List<PeqBand> = defaultFlatPeqBands(),
    val activeEqMode: EqMode = EqMode.GRAPHIC,
    val graphicPreampDb: Float = 0f,
    val graphicBands: List<PeqBand> = defaultFlatPeqBands(),
    val activeGraphicPresetId: String? = PRESET_ID_FLAT,
    val parametricPreampDb: Float = 0f,
    val parametricBands: List<PeqBand> = defaultFlatPeqBands(),
    val activeParametricPresetId: String? = PRESET_ID_PEQ_FLAT,
    val crossfeedEnabled: Boolean = false,
    val crossfeedCutoffHz: Float = CrossfeedPreset.DEFAULT.cutoffHz,
    val crossfeedFeedDb: Float = CrossfeedPreset.DEFAULT.feedDb,
    val balanceDb: Float = 0f,
    val monoFoldDown: Boolean = false,
    val swapChannels: Boolean = false,
    val invertPhase: Boolean = false,
    val limiterEnabled: Boolean = true,
    val compressorEnabled: Boolean = false,
    val compressorAttackMs: Float = COMP_DEFAULT_ATTACK_MS,
    val compressorReleaseMs: Float = COMP_DEFAULT_RELEASE_MS,
    val compressorRatio: Float = COMP_DEFAULT_RATIO,
    val compressorFreqHz: Float = COMP_DEFAULT_FREQ_HZ,
    val compressorThresholdDb: Float = COMP_DEFAULT_THRESHOLD_DB,
    val compressorGainDb: Float = COMP_DEFAULT_GAIN_DB,
    val surroundEnabled: Boolean = false,
    val surroundPreset: SurroundPreset = SurroundPreset.MUSIC,
    val surroundWidth: Float = SURROUND_DEFAULT_WIDTH,
    val activePresetId: String? = PRESET_ID_FLAT,
) {
    fun resolveEffectiveGraphicEq(sampleRateHz: Double = RESPONSE_REF_SAMPLE_RATE): EffectiveGraphicEq =
        resolveEffectiveGraphicEq(graphicPreampDb, graphicBands, sampleRateHz)

    fun effectivePreampDb(): Float =
        if (activeEqMode == EqMode.GRAPHIC) graphicPreampDb else parametricPreampDb

    fun effectiveBands(sampleRateHz: Double = RESPONSE_REF_SAMPLE_RATE): List<PeqBand> =
        if (activeEqMode == EqMode.GRAPHIC) resolveEffectiveGraphicEq(sampleRateHz).bands else parametricBands

    fun effectivePresetId(): String? =
        if (activeEqMode == EqMode.GRAPHIC) activeGraphicPresetId else activeParametricPresetId

    fun isEqModeActive(mode: EqMode): Boolean =
        masterEnabled && peqEnabled && (activeEqMode == mode)

    fun hasGraphicEqModified(): Boolean =
        (abs(graphicPreampDb) >= FLAT_DB_EPSILON) || graphicBands.any { it.hasEffect() }

    fun hasParametricEqModified(): Boolean =
        (abs(parametricPreampDb) >= FLAT_DB_EPSILON) || parametricBands.any { it.hasEffect() }

    fun activeParametricBandCount(): Int = parametricBands.count { it.hasEffect() }

    fun hasPeqActive(): Boolean {
        if (!masterEnabled || !peqEnabled) return false
        if (abs(effectivePreampDb()) >= FLAT_DB_EPSILON) return true
        val rawBands = if (activeEqMode == EqMode.GRAPHIC) graphicBands else parametricBands
        return rawBands.any { it.hasEffect() }
    }

    fun hasStereoToolsActive(): Boolean =
        masterEnabled && ((abs(balanceDb) >= FLAT_DB_EPSILON) || monoFoldDown || swapChannels || invertPhase)

    fun isCompressorActive(): Boolean = masterEnabled && compressorEnabled

    fun isSurroundActive(device: DspOutputDevice = DspOutputDevice.WIRED_HEADPHONES): Boolean =
        masterEnabled && surroundEnabled && (device != DspOutputDevice.SPEAKER)

    fun hasSurroundModified(): Boolean =
        (surroundPreset != SurroundPreset.MUSIC) || (abs(surroundWidth - SURROUND_DEFAULT_WIDTH) >= 0.01f)

    fun hasCompressorModified(): Boolean =
        (abs(compressorAttackMs - COMP_DEFAULT_ATTACK_MS) >= 0.05f) ||
            (abs(compressorReleaseMs - COMP_DEFAULT_RELEASE_MS) >= 0.5f) ||
            (abs(compressorRatio - COMP_DEFAULT_RATIO) >= 0.05f) ||
            (abs(compressorFreqHz - COMP_DEFAULT_FREQ_HZ) >= 1f) ||
            (abs(compressorThresholdDb - COMP_DEFAULT_THRESHOLD_DB) >= 0.05f) ||
            (abs(compressorGainDb - COMP_DEFAULT_GAIN_DB) >= 0.05f)

    fun hasActiveProcessing(): Boolean {
        if (!masterEnabled) return false
        return hasPeqActive() || crossfeedEnabled || hasStereoToolsActive() || compressorEnabled || surroundEnabled
    }

    fun hasActiveProcessing(
        channels: Int,
        device: DspOutputDevice = DspOutputDevice.WIRED_HEADPHONES,
    ): Boolean {
        if (!masterEnabled) return false
        val nonSpeaker = device != DspOutputDevice.SPEAKER
        val stereo = channels == 2
        return hasPeqActive() ||
            (crossfeedEnabled && nonSpeaker && stereo) ||
            hasStereoToolsActive() ||
            (compressorEnabled && nonSpeaker) ||
            (surroundEnabled && nonSpeaker && stereo)
    }

    fun hasModifiedEqOrPreamp(): Boolean = peqEnabled || hasGraphicEqModified() || hasParametricEqModified()

    fun hasModifiedCrossfeed(): Boolean =
        crossfeedEnabled ||
            (abs(crossfeedCutoffHz - CrossfeedPreset.DEFAULT.cutoffHz) >= 1f) ||
            (abs(crossfeedFeedDb - CrossfeedPreset.DEFAULT.feedDb) >= 0.05f)

    fun hasModifiedStereoTools(): Boolean =
        (abs(balanceDb) >= FLAT_DB_EPSILON) || monoFoldDown || swapChannels || invertPhase || !limiterEnabled

    fun sanitized(): AudiophileDspConfig {
        val defaults = defaultFlatPeqBands()
        val cleanGraphicPreamp = graphicPreampDb.sanitizeFinite(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB, 0f)
        val cleanGraphicBands = sanitizeGraphicBands(graphicBands)
        val cleanParametricPreamp = parametricPreampDb.sanitizeFinite(PREAMP_MIN_DB, PREAMP_MAX_DB, 0f)
        val cleanParametricBands = List(AUDIOPHILE_MAX_PEQ_BANDS) { idx ->
            (parametricBands.getOrNull(idx) ?: defaults[idx]).sanitized()
        }
        return copy(
            preampDb = if (activeEqMode == EqMode.GRAPHIC) cleanGraphicPreamp else cleanParametricPreamp,
            bands = if (activeEqMode == EqMode.GRAPHIC) cleanGraphicBands else cleanParametricBands,
            graphicPreampDb = cleanGraphicPreamp,
            graphicBands = cleanGraphicBands,
            parametricPreampDb = cleanParametricPreamp,
            parametricBands = cleanParametricBands,
            crossfeedCutoffHz = crossfeedCutoffHz.sanitizeFinite(CROSSFEED_MIN_CUTOFF_HZ, CROSSFEED_MAX_CUTOFF_HZ, CrossfeedPreset.DEFAULT.cutoffHz),
            crossfeedFeedDb = crossfeedFeedDb.sanitizeFinite(CROSSFEED_MIN_FEED_DB, CROSSFEED_MAX_FEED_DB, CrossfeedPreset.DEFAULT.feedDb),
            balanceDb = balanceDb.sanitizeFinite(BALANCE_MIN_DB, BALANCE_MAX_DB, 0f),
            compressorAttackMs = compressorAttackMs.sanitizeFinite(COMP_MIN_ATTACK_MS, COMP_MAX_ATTACK_MS, COMP_DEFAULT_ATTACK_MS),
            compressorReleaseMs = compressorReleaseMs.sanitizeFinite(COMP_MIN_RELEASE_MS, COMP_MAX_RELEASE_MS, COMP_DEFAULT_RELEASE_MS),
            compressorRatio = compressorRatio.sanitizeFinite(COMP_MIN_RATIO, COMP_MAX_RATIO, COMP_DEFAULT_RATIO),
            compressorFreqHz = compressorFreqHz.sanitizeFinite(COMP_MIN_FREQ_HZ, COMP_MAX_FREQ_HZ, COMP_DEFAULT_FREQ_HZ),
            compressorThresholdDb = compressorThresholdDb.sanitizeFinite(COMP_MIN_THRESHOLD_DB, COMP_MAX_THRESHOLD_DB, COMP_DEFAULT_THRESHOLD_DB),
            compressorGainDb = compressorGainDb.sanitizeFinite(COMP_MIN_GAIN_DB, COMP_MAX_GAIN_DB, COMP_DEFAULT_GAIN_DB),
            surroundWidth = surroundWidth.sanitizeFinite(0f, 1f, SURROUND_DEFAULT_WIDTH),
            activePresetId = if (activeEqMode == EqMode.GRAPHIC) activeGraphicPresetId else activeParametricPresetId,
        )
    }
}

@Immutable
data class EffectiveGraphicEq(
    val preampDb: Float,
    val bands: List<PeqBand>,
    val extractedCommonGainDb: Float,
)

@Immutable
@Serializable
data class DspPreset(
    val id: String,
    val name: String,
    val isBuiltIn: Boolean,
    val config: AudiophileDspConfig,
    val mode: EqMode = EqMode.GRAPHIC,
)

@Immutable
@Serializable
data class DspDeviceProfiles(
    val profiles: Map<DspOutputDevice, AudiophileDspConfig> = defaultDeviceProfilesMap(),
) {
    fun configFor(device: DspOutputDevice): AudiophileDspConfig =
        (profiles[device] ?: AudiophileDspConfig()).sanitized()

    fun withConfig(device: DspOutputDevice, config: AudiophileDspConfig): DspDeviceProfiles =
        copy(profiles = profiles + (device to config.sanitized()))

    fun sanitized(): DspDeviceProfiles = DspDeviceProfiles(
        profiles = DspOutputDevice.entries.associateWith { (profiles[it] ?: AudiophileDspConfig()).sanitized() },
    )

    companion object {
        fun fromLegacyConfig(legacyConfig: AudiophileDspConfig, seedDevice: DspOutputDevice): DspDeviceProfiles =
            DspDeviceProfiles(
                profiles = DspOutputDevice.entries.associateWith { device ->
                    if (device == seedDevice) legacyConfig.sanitized() else AudiophileDspConfig()
                },
            )
    }
}

fun defaultConfigForDevice(device: DspOutputDevice): AudiophileDspConfig = when (device) {
    DspOutputDevice.BLUETOOTH -> AudiophileDspConfig(crossfeedEnabled = false, surroundEnabled = false, limiterEnabled = true)
    DspOutputDevice.SPEAKER -> AudiophileDspConfig(crossfeedEnabled = false, surroundEnabled = false, compressorEnabled = false, limiterEnabled = true)
    DspOutputDevice.WIRED_HEADPHONES,
    DspOutputDevice.USB_DAC,
    -> AudiophileDspConfig()
}

internal fun defaultDeviceProfilesMap(): Map<DspOutputDevice, AudiophileDspConfig> =
    DspOutputDevice.entries.associateWith { defaultConfigForDevice(it) }

// ═══ Graphic EQ Solver & Built-In Presets ═══
fun isIsoGraphicEqLayout(bands: List<PeqBand>): Boolean {
    if (bands.size != AUDIOPHILE_MAX_PEQ_BANDS) return false
    return bands.indices.all { idx ->
        val b = bands[idx]
        b.enabled &&
            (b.type == PeqFilterType.PEAKING) &&
            (abs(b.freqHz - GRAPHIC_EQ_FREQS_HZ[idx]) <= ISO_FREQ_TOLERANCE_HZ) &&
            (abs(b.q - GRAPHIC_EQ_Q) <= ISO_Q_TOLERANCE) &&
            (b.gainDb in GRAPHIC_EQ_MIN_GAIN_DB..GRAPHIC_EQ_MAX_GAIN_DB)
    }
}

fun inferEqMode(bands: List<PeqBand>): EqMode =
    if (isIsoGraphicEqLayout(bands)) EqMode.GRAPHIC else EqMode.PARAMETRIC

fun sanitizeGraphicBands(bands: List<PeqBand>): List<PeqBand> =
    List(AUDIOPHILE_MAX_PEQ_BANDS) { idx ->
        val rawGain = bands.getOrNull(idx)?.takeIf { it.enabled && (it.type != PeqFilterType.BYPASS) }?.gainDb ?: 0f
        PeqBand(true, PeqFilterType.PEAKING, GRAPHIC_EQ_FREQS_HZ[idx], rawGain.coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB), GRAPHIC_EQ_Q)
    }

/** Resolves effective preamp and shelf-anchored 10-band biquads by extracting median common gain. */
fun resolveEffectiveGraphicEq(
    graphicPreampDb: Float,
    graphicBands: List<PeqBand>,
    sampleRateHz: Double = RESPONSE_REF_SAMPLE_RATE,
): EffectiveGraphicEq {
    val cleanPreamp = graphicPreampDb.coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB)
    val cleanBands = sanitizeGraphicBands(graphicBands)
    val gains = DoubleArray(AUDIOPHILE_MAX_PEQ_BANDS) { cleanBands[it].gainDb.toDouble() }
    val sorted = gains.sortedArray()
    val mid = sorted.size / 2
    val medianGain = (sorted[mid - 1] + sorted[mid]) * 0.5

    val safeLo = maxOf(sorted.last() - PEQ_MAX_GAIN_DB.toDouble(), PREAMP_MIN_DB.toDouble() - cleanPreamp.toDouble())
    val safeHi = minOf(sorted.first() - PEQ_MIN_GAIN_DB.toDouble(), PREAMP_MAX_DB.toDouble() - cleanPreamp.toDouble())
    val extracted = if (safeLo <= safeHi) medianGain.coerceIn(safeLo, safeHi) else 0.0

    val effectivePreamp = (cleanPreamp.toDouble() + extracted).toFloat().coerceIn(PREAMP_MIN_DB, PREAMP_MAX_DB)
    val residualBands = List(AUDIOPHILE_MAX_PEQ_BANDS) { cleanBands[it].copy(gainDb = (gains[it] - extracted).toFloat()) }
    return EffectiveGraphicEq(effectivePreamp, residualBands.toEffectiveGraphicFilterBands(sampleRateHz), extracted.toFloat())
}

/** Maps 10 ISO Graphic EQ gains onto a shelf-anchored biquad bank solving band interaction. */
fun List<PeqBand>.toEffectiveGraphicFilterBands(
    sampleRateHz: Double = RESPONSE_REF_SAMPLE_RATE,
): List<PeqBand> {
    val targets = DoubleArray(AUDIOPHILE_MAX_PEQ_BANDS) { idx ->
        (getOrNull(idx)?.takeIf { it.enabled && (it.type != PeqFilterType.BYPASS) }?.gainDb ?: 0f)
            .coerceIn(PEQ_MIN_GAIN_DB, PEQ_MAX_GAIN_DB).toDouble()
    }
    val templates = List(AUDIOPHILE_MAX_PEQ_BANDS) { idx ->
        when (idx) {
            0 -> PeqBand(true, PeqFilterType.LOW_SHELF, GRAPHIC_LS_CORNER_HZ, 0f, GRAPHIC_SHELF_Q)
            AUDIOPHILE_MAX_PEQ_BANDS - 1 -> PeqBand(true, PeqFilterType.HIGH_SHELF, GRAPHIC_HS_CORNER_HZ, 0f, GRAPHIC_SHELF_Q)
            else -> PeqBand(true, PeqFilterType.PEAKING, GRAPHIC_EQ_FREQS_HZ[idx], 0f, GRAPHIC_MID_PK_Q)
        }
    }
    if (targets.all { abs(it) < FLAT_DB_EPSILON.toDouble() }) return templates.map { it.copy(enabled = false, gainDb = 0f) }

    val safeFs = if (sampleRateHz.isFinite() && (sampleRateHz >= MIN_VALID_SAMPLE_RATE_HZ)) sampleRateHz else RESPONSE_REF_SAMPLE_RATE
    val probes = templates.map { it.copy(enabled = true, gainDb = GRAPHIC_SOLVER_PROBE_DB.toFloat()) }
    val interaction = Array(AUDIOPHILE_MAX_PEQ_BANDS) { row ->
        val freq = GRAPHIC_EQ_FREQS_HZ[row].toDouble()
        DoubleArray(AUDIOPHILE_MAX_PEQ_BANDS) { col ->
            BiquadFrequencyResponse.evaluateBandDb(probes[col], freq, safeFs) / GRAPHIC_SOLVER_PROBE_DB
        }
    }
    val solved = solveLinearSystem(interaction, targets)
    return List(AUDIOPHILE_MAX_PEQ_BANDS) { idx ->
        val clamped = (solved[idx].takeIf { it.isFinite() } ?: targets[idx]).toFloat().coerceIn(PEQ_MIN_GAIN_DB, PEQ_MAX_GAIN_DB)
        templates[idx].copy(enabled = abs(clamped) >= FLAT_DB_EPSILON, gainDb = clamped)
    }
}

internal fun solveLinearSystem(matrix: Array<DoubleArray>, rhs: DoubleArray): DoubleArray {
    val n = rhs.size
    val aug = Array(n) { r -> DoubleArray(n + 1) { c -> if (c < n) matrix[r][c] else rhs[r] } }
    for (col in 0 until n) {
        var pivotRow = col
        var pivotAbs = abs(aug[col][col])
        for (r in (col + 1) until n) {
            val cand = abs(aug[r][col])
            if (cand > pivotAbs) {
                pivotAbs = cand
                pivotRow = r
            }
        }
        if (pivotAbs < GRAPHIC_SOLVER_PIVOT_EPS) continue
        if (pivotRow != col) {
            val tmp = aug[col]
            aug[col] = aug[pivotRow]
            aug[pivotRow] = tmp
        }
        val diag = aug[col][col]
        for (c in col..n) aug[col][c] /= diag
        for (r in 0 until n) {
            if (r == col) continue
            val factor = aug[r][col]
            for (c in col..n) aug[r][c] -= factor * aug[col][c]
        }
    }
    return DoubleArray(n) { aug[it][n] }
}

private fun graphicPreset(id: String, name: String, preampDb: Float, vararg gainsDb: Float): DspPreset {
    val bands = buildGraphicEqBands(*gainsDb)
    return DspPreset(
        id = id, name = name, isBuiltIn = true, mode = EqMode.GRAPHIC,
        config = AudiophileDspConfig(
            masterEnabled = true, peqEnabled = true, activeEqMode = EqMode.GRAPHIC, preampDb = preampDb,
            bands = bands, graphicPreampDb = preampDb, graphicBands = bands, activeGraphicPresetId = id, activePresetId = id,
        ),
    )
}

private fun parametricPreset(id: String, name: String, preampDb: Float, bands: List<PeqBand>): DspPreset = DspPreset(
    id = id, name = name, isBuiltIn = true, mode = EqMode.PARAMETRIC,
    config = AudiophileDspConfig(
        masterEnabled = true, peqEnabled = true, activeEqMode = EqMode.PARAMETRIC, preampDb = preampDb,
        bands = bands, parametricPreampDb = preampDb, parametricBands = bands, activeParametricPresetId = id, activePresetId = id,
    ),
)

fun defaultFlatPeqBands(): List<PeqBand> =
    List(AUDIOPHILE_MAX_PEQ_BANDS) { PeqBand(true, PeqFilterType.PEAKING, DEFAULT_ISO_CENTER_FREQS[it], 0f, 1.41f) }

fun buildPeqBands(vararg overrides: Pair<Int, PeqBand>): List<PeqBand> {
    val mutable = defaultFlatPeqBands().toMutableList()
    for ((idx, band) in overrides) {
        if (idx in mutable.indices) mutable[idx] = band.sanitized()
    }
    return mutable
}

fun buildGraphicEqBands(vararg gainsDb: Float): List<PeqBand> =
    List(AUDIOPHILE_MAX_PEQ_BANDS) { idx ->
        PeqBand(true, PeqFilterType.PEAKING, GRAPHIC_EQ_FREQS_HZ[idx], gainsDb.getOrElse(idx) { 0f }.coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB), GRAPHIC_EQ_Q)
    }

val BUILT_IN_DSP_PRESETS: List<DspPreset> = listOf(
    graphicPreset(PRESET_ID_FLAT, "Default", 0f),
    graphicPreset("builtin_harman", "Harman Target", -3.5f, 3.5f, 3.0f, 1.0f, -1.0f, -0.5f, 0.5f, 2.0f, 2.5f, 0.5f, -1.0f),
    graphicPreset("builtin_warm_analog", "Warm Analog", -3.0f, 2.5f, 3.0f, 2.0f, 1.0f, 0.0f, -0.5f, -1.0f, -1.5f, -2.0f, -2.5f),
    graphicPreset("builtin_vocal_acoustic", "Vocal & Acoustic", -3.0f, -1.0f, -1.0f, -1.5f, 0.0f, 1.5f, 2.5f, 3.0f, 2.0f, 1.5f, 1.0f),
    graphicPreset("builtin_deep_bass", "Deep Sub-Bass", -5.0f, 5.0f, 4.0f, 2.0f, -1.0f, 0.0f, 0.0f, 0.5f, 1.5f, 1.0f, 0.5f),
    graphicPreset("builtin_clarity_air", "Clarity & Air", -3.5f, 0.0f, 0.0f, -0.5f, -0.5f, 0.0f, 1.0f, 2.0f, 2.5f, 3.5f, 3.5f),
    graphicPreset("builtin_vshape_fun", "V-Shape", -4.5f, 4.0f, 3.5f, 1.5f, -1.0f, -2.0f, -1.5f, 0.5f, 2.5f, 3.5f, 3.0f),
    graphicPreset("builtin_studio_ref", "Studio Reference", -1.5f, 0.5f, 0.5f, 0.0f, -0.5f, 0.0f, 0.5f, 1.0f, 1.0f, 0.5f, 0.0f),
    graphicPreset("builtin_classical", "Classical & Orchestra", -3.0f, 1.5f, 1.0f, 0.5f, 0.0f, 0.0f, 0.5f, 1.5f, 2.0f, 2.5f, 2.0f),
    graphicPreset("builtin_jazz", "Jazz & Lounge", -3.0f, 2.0f, 2.0f, 1.0f, 0.5f, -0.5f, -0.5f, 0.5f, 1.5f, 2.0f, 1.5f),
    graphicPreset("builtin_rock_metal", "Rock & Metal", -4.0f, 3.0f, 2.5f, 1.5f, -0.5f, -1.5f, -0.5f, 1.5f, 3.0f, 3.5f, 2.5f),
    graphicPreset("builtin_edm", "Electronic / EDM", -5.0f, 4.5f, 4.0f, 2.0f, 0.0f, -1.5f, -1.0f, 0.5f, 2.0f, 3.5f, 4.0f),
    graphicPreset("builtin_pop", "Pop", -3.0f, 1.5f, 2.0f, 1.0f, 0.0f, -0.5f, 0.5f, 2.0f, 2.5f, 1.5f, 1.0f),
    graphicPreset("builtin_late_night", "Late Night", -4.0f, 3.5f, 3.0f, 1.5f, 0.0f, -1.0f, -1.0f, 0.5f, 1.5f, 2.5f, 2.5f),
)

val BUILT_IN_PEQ_PRESETS: List<DspPreset> = listOf(
    parametricPreset(PRESET_ID_PEQ_FLAT, "Default", 0f, defaultFlatPeqBands()),
    parametricPreset(
        "builtin_peq_harman_shelf", "Harman Shelf (PEQ)", -4.5f,
        buildPeqBands(
            0 to PeqBand(true, PeqFilterType.LOW_SHELF, 105f, 4.5f, 0.71f),
            1 to PeqBand(true, PeqFilterType.PEAKING, 220f, -1.2f, 1.2f),
            2 to PeqBand(true, PeqFilterType.PEAKING, 3100f, 2.2f, 1.4f),
            3 to PeqBand(true, PeqFilterType.HIGH_SHELF, 9000f, 1.5f, 0.71f),
        ),
    ),
    parametricPreset(
        "builtin_peq_warm_tilt", "Warm Tilt (PEQ)", -3.0f,
        buildPeqBands(
            0 to PeqBand(true, PeqFilterType.LOW_SHELF, 140f, 3.0f, 0.65f),
            1 to PeqBand(true, PeqFilterType.HIGH_SHELF, 4500f, -2.0f, 0.70f),
        ),
    ),
    parametricPreset(
        "builtin_peq_ief_neutral", "IEF Neutral Bass (PEQ)", -4.0f,
        buildPeqBands(
            0 to PeqBand(true, PeqFilterType.LOW_SHELF, 100f, 4.0f, 0.71f),
            1 to PeqBand(true, PeqFilterType.PEAKING, 250f, -1.0f, 1.1f),
        ),
    ),
    parametricPreset(
        "builtin_peq_bright_air", "Bright & Airy (PEQ)", -3.5f,
        buildPeqBands(
            0 to PeqBand(true, PeqFilterType.PEAKING, 4000f, 1.8f, 1.5f),
            1 to PeqBand(true, PeqFilterType.HIGH_SHELF, 10000f, 3.5f, 0.71f),
        ),
    ),
    parametricPreset(
        "builtin_peq_vocal_forward", "Vocal Forward (PEQ)", -3.0f,
        buildPeqBands(
            0 to PeqBand(true, PeqFilterType.PEAKING, 180f, -1.5f, 1.2f),
            1 to PeqBand(true, PeqFilterType.PEAKING, 1800f, 2.8f, 1.3f),
            2 to PeqBand(true, PeqFilterType.PEAKING, 3200f, 1.5f, 2.0f),
        ),
    ),
    parametricPreset(
        "builtin_peq_vshape_dynamic", "V-Shape Dynamic (PEQ)", -5.0f,
        buildPeqBands(
            0 to PeqBand(true, PeqFilterType.LOW_SHELF, 90f, 5.0f, 0.71f),
            1 to PeqBand(true, PeqFilterType.PEAKING, 650f, -2.0f, 1.1f),
            2 to PeqBand(true, PeqFilterType.HIGH_SHELF, 7500f, 4.0f, 0.71f),
        ),
    ),
    parametricPreset(
        "builtin_peq_de_ess", "Smooth Treble / De-Ess (PEQ)", -1.0f,
        buildPeqBands(
            0 to PeqBand(true, PeqFilterType.PEAKING, 6000f, -3.5f, 3.2f),
            1 to PeqBand(true, PeqFilterType.PEAKING, 8500f, -2.5f, 3.5f),
            2 to PeqBand(true, PeqFilterType.HIGH_SHELF, 12000f, 1.0f, 0.71f),
        ),
    ),
    parametricPreset(
        "builtin_peq_subbass_ext", "Sub-Bass Extension (PEQ)", -5.5f,
        buildPeqBands(
            0 to PeqBand(true, PeqFilterType.LOW_SHELF, 65f, 5.5f, 0.80f),
            1 to PeqBand(true, PeqFilterType.PEAKING, 220f, -1.5f, 1.4f),
        ),
    ),
    parametricPreset(
        "builtin_peq_late_night", "Late Night Loudness (PEQ)", -4.0f,
        buildPeqBands(
            0 to PeqBand(true, PeqFilterType.LOW_SHELF, 110f, 4.0f, 0.65f),
            1 to PeqBand(true, PeqFilterType.PEAKING, 1000f, -1.2f, 0.9f),
            2 to PeqBand(true, PeqFilterType.HIGH_SHELF, 6500f, 2.8f, 0.71f),
        ),
    ),
)

// ═══ RBJ Frequency Response & Auto-Preamp Math ═══
object BiquadFrequencyResponse {
    private data class NormCoeffs(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double,
    )

    /** Evaluates the combined PEQ magnitude response in dB at [freqHz] (including [preampDb]). */
    fun evaluateDb(
        bands: List<PeqBand>,
        freqHz: Double,
        preampDb: Double = 0.0,
        sampleRateHz: Double = RESPONSE_REF_SAMPLE_RATE,
    ): Double {
        val w = (2.0 * PI * freqHz.coerceIn(10.0, sampleRateHz * 0.47)) / sampleRateHz
        val cos1 = cos(w)
        val sin1 = sin(w)
        val cos2 = cos(2.0 * w)
        val sin2 = sin(2.0 * w)
        var totalDb = preampDb
        for (band in bands) {
            totalDb += evaluateBandAtTrig(band, sampleRateHz, cos1, sin1, cos2, sin2)
        }
        return totalDb
    }

    /** Evaluates a single band's magnitude contribution in dB at [freqHz] (excluding preamp). */
    fun evaluateBandDb(
        band: PeqBand,
        freqHz: Double,
        sampleRateHz: Double = RESPONSE_REF_SAMPLE_RATE,
    ): Double {
        val w = (2.0 * PI * freqHz.coerceIn(10.0, sampleRateHz * 0.47)) / sampleRateHz
        return evaluateBandAtTrig(band, sampleRateHz, cos(w), sin(w), cos(2.0 * w), sin(2.0 * w))
    }

    /** Computes negative headroom preamp (in 0.1 dB steps) keeping peak across 20 Hz..20 kHz <= 0 dB. */
    fun computeAutoPreampDb(bands: List<PeqBand>): Float {
        if (bands.none { it.hasEffect() }) return 0f
        var maxPeakDb = 0.0
        val logMin = ln(PEQ_MIN_FREQ_HZ.toDouble())
        val logMax = ln(PEQ_MAX_FREQ_HZ.toDouble())
        for (i in 0 until AUTO_PREAMP_GRID_POINTS) {
            val t = i.toDouble() / (AUTO_PREAMP_GRID_POINTS - 1).toDouble()
            val f = exp(logMin + (t * (logMax - logMin)))
            val db = evaluateDb(bands = bands, freqHz = f, preampDb = 0.0)
            if (db > maxPeakDb) maxPeakDb = db
        }
        if (maxPeakDb <= 0.05) return 0f
        val roundedDownTenths = ceil(maxPeakDb * 10.0) / 10.0
        return (-roundedDownTenths.toFloat()).coerceIn(PREAMP_MIN_DB, 0f)
    }

    private fun evaluateBandAtTrig(
        band: PeqBand,
        sampleRateHz: Double,
        cos1: Double,
        sin1: Double,
        cos2: Double,
        sin2: Double,
    ): Double {
        val c = computeCoeffs(band, sampleRateHz) ?: return 0.0
        val numRe = c.b0 + (c.b1 * cos1) + (c.b2 * cos2)
        val numIm = (-c.b1 * sin1) - (c.b2 * sin2)
        val denRe = 1.0 + (c.a1 * cos1) + (c.a2 * cos2)
        val denIm = (-c.a1 * sin1) - (c.a2 * sin2)
        val numMagSq = (numRe * numRe) + (numIm * numIm)
        val denMagSq = ((denRe * denRe) + (denIm * denIm)).coerceAtLeast(1e-24)
        return 10.0 * log10((numMagSq / denMagSq).coerceAtLeast(1e-12))
    }

    private fun computeCoeffs(band: PeqBand, sampleRateHz: Double): NormCoeffs? {
        if (!band.hasEffect()) return null
        val fc = band.freqHz.toDouble().coerceIn(10.0, sampleRateHz * 0.47)
        val q = band.q.toDouble().coerceIn(PEQ_MIN_Q.toDouble(), PEQ_MAX_Q.toDouble())
        val gainDb = band.gainDb.toDouble().coerceIn(PEQ_MIN_GAIN_DB.toDouble(), PEQ_MAX_GAIN_DB.toDouble())
        val w0 = (2.0 * PI * fc) / sampleRateHz
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)
        val aAmp = 10.0.pow(gainDb / 40.0)

        var b0 = 1.0
        var b1 = 0.0
        var b2 = 0.0
        var a0 = 1.0
        var a1 = 0.0
        var a2 = 0.0
        when (band.type) {
            PeqFilterType.PEAKING -> {
                b0 = 1.0 + (alpha * aAmp)
                b1 = -2.0 * cosW0
                b2 = 1.0 - (alpha * aAmp)
                a0 = 1.0 + (alpha / aAmp)
                a1 = -2.0 * cosW0
                a2 = 1.0 - (alpha / aAmp)
            }
            PeqFilterType.LOW_SHELF -> {
                val sqrtA2 = 2.0 * sqrt(aAmp) * alpha
                b0 = aAmp * (((aAmp + 1.0) - ((aAmp - 1.0) * cosW0)) + sqrtA2)
                b1 = 2.0 * aAmp * ((aAmp - 1.0) - ((aAmp + 1.0) * cosW0))
                b2 = aAmp * (((aAmp + 1.0) - ((aAmp - 1.0) * cosW0)) - sqrtA2)
                a0 = (aAmp + 1.0) + ((aAmp - 1.0) * cosW0) + sqrtA2
                a1 = -2.0 * ((aAmp - 1.0) + ((aAmp + 1.0) * cosW0))
                a2 = ((aAmp + 1.0) + ((aAmp - 1.0) * cosW0)) - sqrtA2
            }
            PeqFilterType.HIGH_SHELF -> {
                val sqrtA2 = 2.0 * sqrt(aAmp) * alpha
                b0 = aAmp * ((aAmp + 1.0) + ((aAmp - 1.0) * cosW0) + sqrtA2)
                b1 = -2.0 * aAmp * ((aAmp - 1.0) + ((aAmp + 1.0) * cosW0))
                b2 = aAmp * (((aAmp + 1.0) + ((aAmp - 1.0) * cosW0)) - sqrtA2)
                a0 = ((aAmp + 1.0) - ((aAmp - 1.0) * cosW0)) + sqrtA2
                a1 = 2.0 * ((aAmp - 1.0) - ((aAmp + 1.0) * cosW0))
                a2 = ((aAmp + 1.0) - ((aAmp - 1.0) * cosW0)) - sqrtA2
            }
            PeqFilterType.LOW_PASS -> {
                b0 = 0.5 * (1.0 - cosW0)
                b1 = 1.0 - cosW0
                b2 = b0
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            PeqFilterType.HIGH_PASS -> {
                b0 = 0.5 * (1.0 + cosW0)
                b1 = -(1.0 + cosW0)
                b2 = b0
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            PeqFilterType.BAND_PASS -> {
                b0 = alpha
                b1 = 0.0
                b2 = -alpha
                a0 = 1.0 + alpha
                a1 = -2.0 * cosW0
                a2 = 1.0 - alpha
            }
            PeqFilterType.BYPASS -> return null
        }
        if (abs(a0) < 1e-18) return null
        val invA0 = 1.0 / a0
        return NormCoeffs(b0 * invA0, b1 * invA0, b2 * invA0, a1 * invA0, a2 * invA0)
    }
}
