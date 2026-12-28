/** AudiophileDspCodecs — AutoEq EqualizerAPO parser/exporter and DSP JSON codecs. */
package com.quandot.musicplayer.core.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.json.JSONArray
import org.json.JSONObject

// ═══ Constants & Parsing Helpers ═══
private val PREAMP_LINE_REGEX = Regex(
    """^\s*Preamp\s*:\s*([+-]?\d+(?:[.,]\d+)?)\s*dB""",
    RegexOption.IGNORE_CASE,
)

private val FILTER_LINE_REGEX = Regex(
    """^\s*Filter\s+\d*\s*:\s*(ON|OFF)\s+([A-Z0-9_]+)(?:\s+Fc\s+([0-9]+(?:[.,][0-9]+)?)\s*Hz)?(?:\s+Gain\s+([+-]?[0-9]+(?:[.,][0-9]+)?)\s*dB)?(?:\s+Q\s+([0-9]+(?:[.,][0-9]+)?))?""",
    RegexOption.IGNORE_CASE,
)

fun parseLocalizedFloat(raw: String?): Float? {
    val normalized = raw?.trim()?.replace(',', '.') ?: return null
    if (normalized.isEmpty()) return null
    return normalized.toFloatOrNull()?.takeIf { it.isFinite() }
}

// ═══ AutoEq / EqualizerAPO Import & Export ═══
object AutoEqParser {
    data class ParseResult(
        val preampDb: Float,
        val bands: List<PeqBand>,
        val parsedFilterCount: Int,
        val truncatedBands: Int,
    )

    data class GraphicSnapResult(
        val preampDb: Float,
        val bands: List<PeqBand>,
        val appliedFilterCount: Int,
        val snappedCount: Int,
        val nonPeakingCount: Int,
        val clippedBandCount: Int,
        val preampClamped: Boolean,
        val truncatedBands: Int,
    ) {
        val hasWarnings: Boolean
            get() = (snappedCount > 0) ||
                (nonPeakingCount > 0) ||
                (clippedBandCount > 0) ||
                preampClamped ||
                (truncatedBands > 0)
    }

    fun parse(text: String): ParseResult? {
        var preamp = 0f
        var foundPreamp = false
        val parsedBands = mutableListOf<PeqBand>()

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#')) continue

            PREAMP_LINE_REGEX.find(line)?.let { match ->
                parseLocalizedFloat(match.groupValues[1])?.let { valDb ->
                    preamp = valDb.coerceIn(PREAMP_MIN_DB, PREAMP_MAX_DB)
                    foundPreamp = true
                }
                continue
            }

            FILTER_LINE_REGEX.find(line)?.let { match ->
                val enabled = match.groupValues[1].equals("ON", ignoreCase = true)
                val type = PeqFilterType.fromApoCode(match.groupValues[2])
                if (type != PeqFilterType.BYPASS) {
                    parsedBands.add(
                        PeqBand(
                            enabled = enabled,
                            type = type,
                            freqHz = parseLocalizedFloat(match.groupValues[3]) ?: 1000f,
                            gainDb = parseLocalizedFloat(match.groupValues[4]) ?: 0f,
                            q = parseLocalizedFloat(match.groupValues[5]) ?: 1.41f,
                        ).sanitized(),
                    )
                }
            }
        }

        if (!foundPreamp && parsedBands.isEmpty()) return null
        val kept = parsedBands.take(AUDIOPHILE_MAX_PEQ_BANDS)
        val truncated = (parsedBands.size - kept.size).coerceAtLeast(0)
        val defaults = defaultFlatPeqBands()
        val padded = List(AUDIOPHILE_MAX_PEQ_BANDS) { idx ->
            kept.getOrNull(idx) ?: defaults[idx].copy(enabled = false, gainDb = 0f)
        }
        return ParseResult(preamp, padded, kept.size, truncated)
    }

    /** Snaps parsed AutoEq filters onto the fixed 10 ISO Graphic EQ centers in log-frequency space. */
    fun snapToGraphicEq(parsed: ParseResult): GraphicSnapResult {
        val rawSums = FloatArray(AUDIOPHILE_MAX_PEQ_BANDS)
        var applied = 0
        var snapped = 0
        var nonPeaking = 0
        val logCenters = DoubleArray(AUDIOPHILE_MAX_PEQ_BANDS) { ln(GRAPHIC_EQ_FREQS_HZ[it].toDouble()) }

        parsed.bands.forEach { band ->
            if (!band.enabled || (band.type == PeqFilterType.BYPASS)) return@forEach
            if (band.type != PeqFilterType.PEAKING) nonPeaking += 1
            if (!band.type.supportsGain()) return@forEach
            val logF = ln(band.freqHz.coerceIn(PEQ_MIN_FREQ_HZ, PEQ_MAX_FREQ_HZ).toDouble())
            var bestIdx = 0
            var bestDist = Double.MAX_VALUE
            for (idx in logCenters.indices) {
                val dist = abs(logF - logCenters[idx])
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = idx
                }
            }
            if (abs(band.freqHz - GRAPHIC_EQ_FREQS_HZ[bestIdx]) > ISO_FREQ_TOLERANCE_HZ) snapped += 1
            rawSums[bestIdx] += band.gainDb
            applied += 1
        }

        var clippedBands = 0
        val isoBands = List(AUDIOPHILE_MAX_PEQ_BANDS) { idx ->
            val sum = rawSums[idx]
            val clamped = sum.coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB)
            if (abs(sum - clamped) > 0.01f) clippedBands += 1
            PeqBand(true, PeqFilterType.PEAKING, GRAPHIC_EQ_FREQS_HZ[idx], clamped, GRAPHIC_EQ_Q)
        }
        val clampedPreamp = parsed.preampDb.coerceIn(GRAPHIC_EQ_MIN_GAIN_DB, GRAPHIC_EQ_MAX_GAIN_DB)
        return GraphicSnapResult(
            preampDb = clampedPreamp,
            bands = isoBands,
            appliedFilterCount = applied,
            snappedCount = snapped,
            nonPeakingCount = nonPeaking,
            clippedBandCount = clippedBands,
            preampClamped = abs(clampedPreamp - parsed.preampDb) > 0.01f,
            truncatedBands = parsed.truncatedBands,
        )
    }

    fun export(preampDb: Float, bands: List<PeqBand>): String = buildString {
        appendLine(String.format(Locale.US, "Preamp: %.1f dB", preampDb))
        bands.forEachIndexed { idx, band ->
            val state = if (band.enabled && (band.type != PeqFilterType.BYPASS)) "ON" else "OFF"
            val typeCode = if (band.type == PeqFilterType.BYPASS) "PK" else band.type.apoCode
            val gainPart = if (band.type.supportsGain()) String.format(Locale.US, " Gain %.1f dB", band.gainDb) else ""
            val freqText = if (abs(band.freqHz - band.freqHz.toInt()) < 0.05f) {
                String.format(Locale.US, "%.0f", band.freqHz)
            } else {
                String.format(Locale.US, "%.1f", band.freqHz)
            }
            appendLine(String.format(Locale.US, "Filter %d: %s %s Fc %s Hz%s Q %.2f", idx + 1, state, typeCode, freqText, gainPart, band.q))
        }
    }

    fun export(config: AudiophileDspConfig): String {
        val rawBands = if (config.activeEqMode == EqMode.GRAPHIC) config.graphicBands else config.parametricBands
        return export(config.effectivePreampDb(), rawBands)
    }
}

// ═══ JSON Codec (Persistence & Backup) ═══
object AudiophileDspCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun encodeConfigString(config: AudiophileDspConfig): String =
        json.encodeToString(AudiophileDspConfig.serializer(), config.sanitized())

    fun decodeConfigString(raw: String?): AudiophileDspConfig {
        if (raw.isNullOrBlank()) return AudiophileDspConfig()
        return runCatching {
            val rawObj = json.parseToJsonElement(raw) as? JsonObject
            val decoded = if (rawObj != null) {
                json.decodeFromJsonElement(AudiophileDspConfig.serializer(), rawObj)
            } else {
                json.decodeFromString(AudiophileDspConfig.serializer(), raw)
            }
            migrateLegacyConfig(decoded, rawObj).sanitized()
        }.getOrElse { AudiophileDspConfig() }
    }

    fun encodePresetsString(presets: List<DspPreset>): String {
        val customOnly = presets.filter { !it.isBuiltIn }.map { preset ->
            val cfg = preset.config.sanitized()
            val syncedCfg = if (preset.mode == EqMode.GRAPHIC) {
                cfg.copy(activeEqMode = EqMode.GRAPHIC, activeGraphicPresetId = preset.id, activePresetId = preset.id)
            } else {
                cfg.copy(activeEqMode = EqMode.PARAMETRIC, activeParametricPresetId = preset.id, activePresetId = preset.id)
            }
            preset.copy(config = syncedCfg)
        }
        return json.encodeToString(ListSerializer(DspPreset.serializer()), customOnly)
    }

    fun decodePresetsString(raw: String?): List<DspPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val rawArr = json.parseToJsonElement(raw) as? JsonArray ?: return emptyList()
            rawArr.mapNotNull { element ->
                val itemObj = element as? JsonObject ?: return@mapNotNull null
                val preset = runCatching { json.decodeFromJsonElement(DspPreset.serializer(), itemObj) }.getOrNull()
                    ?: return@mapNotNull null
                if (preset.id.isBlank() || preset.name.isBlank()) return@mapNotNull null
                val cfgObj = itemObj["config"] as? JsonObject
                val migratedCfg = migrateLegacyConfig(preset.config, cfgObj)
                val resolvedMode = if (itemObj.containsKey("mode")) preset.mode else inferEqMode(migratedCfg.bands)
                preset.copy(
                    isBuiltIn = false,
                    mode = resolvedMode,
                    config = resolvePresetConfig(preset.id, resolvedMode, migratedCfg, cfgObj),
                )
            }
        }.getOrElse { emptyList() }
    }

    private fun resolvePresetConfig(
        presetId: String,
        resolvedMode: EqMode,
        migratedCfg: AudiophileDspConfig,
        cfgObj: JsonObject?,
    ): AudiophileDspConfig = if (resolvedMode == EqMode.GRAPHIC) {
        migratedCfg.copy(
            activeEqMode = EqMode.GRAPHIC,
            graphicPreampDb = if (cfgObj?.containsKey("graphicPreampDb") == true) migratedCfg.graphicPreampDb else migratedCfg.preampDb,
            graphicBands = if (cfgObj?.containsKey("graphicBands") == true) migratedCfg.graphicBands else migratedCfg.bands,
            activeGraphicPresetId = presetId,
            activePresetId = presetId,
        ).sanitized()
    } else {
        migratedCfg.copy(
            activeEqMode = EqMode.PARAMETRIC,
            parametricPreampDb = if (cfgObj?.containsKey("parametricPreampDb") == true) migratedCfg.parametricPreampDb else migratedCfg.preampDb,
            parametricBands = if (cfgObj?.containsKey("parametricBands") == true) migratedCfg.parametricBands else migratedCfg.bands,
            activeParametricPresetId = presetId,
            activePresetId = presetId,
        ).sanitized()
    }

    private fun migrateLegacyConfig(decoded: AudiophileDspConfig, rawObj: JsonObject?): AudiophileDspConfig {
        val hasNewSplit = (rawObj != null) &&
            (rawObj.containsKey("graphicBands") || rawObj.containsKey("parametricBands") || rawObj.containsKey("activeEqMode"))
        if (hasNewSplit) return decoded
        return if (inferEqMode(decoded.bands) == EqMode.GRAPHIC) {
            decoded.copy(
                activeEqMode = EqMode.GRAPHIC,
                graphicPreampDb = decoded.preampDb,
                graphicBands = decoded.bands,
                activeGraphicPresetId = decoded.activePresetId ?: PRESET_ID_FLAT,
            )
        } else {
            decoded.copy(
                activeEqMode = EqMode.PARAMETRIC,
                parametricPreampDb = decoded.preampDb,
                parametricBands = decoded.bands,
                activeParametricPresetId = decoded.activePresetId,
            )
        }
    }

    fun encodeDeviceProfilesString(profiles: DspDeviceProfiles): String =
        json.encodeToString(DspDeviceProfiles.serializer(), profiles.sanitized())

    fun decodeDeviceProfilesString(
        raw: String?,
        legacyFallbackConfig: AudiophileDspConfig = AudiophileDspConfig(),
        legacySeedDevice: DspOutputDevice = DspOutputDevice.SPEAKER,
    ): DspDeviceProfiles {
        if (raw.isNullOrBlank()) return DspDeviceProfiles.fromLegacyConfig(legacyFallbackConfig, legacySeedDevice)
        return runCatching {
            val rawObj = json.parseToJsonElement(raw) as? JsonObject
            val profilesObj = rawObj?.get("profiles") as? JsonObject
                ?: return@runCatching DspDeviceProfiles.fromLegacyConfig(legacyFallbackConfig, legacySeedDevice)
            val resolved = DspOutputDevice.entries.associateWith { device ->
                val cfgObj = profilesObj[device.name] as? JsonObject
                if (cfgObj != null) {
                    migrateLegacyConfig(json.decodeFromJsonElement(AudiophileDspConfig.serializer(), cfgObj), cfgObj).sanitized()
                } else {
                    AudiophileDspConfig()
                }
            }
            DspDeviceProfiles(resolved).sanitized()
        }.getOrElse { DspDeviceProfiles.fromLegacyConfig(legacyFallbackConfig, legacySeedDevice) }
    }

    fun configToJson(config: AudiophileDspConfig): JSONObject = JSONObject(encodeConfigString(config))
    fun configFromJson(obj: JSONObject?): AudiophileDspConfig = decodeConfigString(obj?.toString())
    fun profilesToJson(profiles: DspDeviceProfiles): JSONObject = JSONObject(encodeDeviceProfilesString(profiles))
    fun profilesFromJson(
        obj: JSONObject?,
        legacyFallbackObj: JSONObject? = null,
        legacySeedDevice: DspOutputDevice = DspOutputDevice.SPEAKER,
    ): DspDeviceProfiles = decodeDeviceProfilesString(obj?.toString(), configFromJson(legacyFallbackObj), legacySeedDevice)
    fun presetsToJson(presets: List<DspPreset>): JSONArray = JSONArray(encodePresetsString(presets))
    fun presetsFromJson(arr: JSONArray?): List<DspPreset> = decodePresetsString(arr?.toString())
}
