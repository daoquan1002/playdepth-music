/** BluetoothCodecModels — Immutable models, enums, and result contracts for A2DP codec control. */
package com.quandot.musicplayer.core.bluetooth.model

// ═══ Constants ═══
const val BT_PREFS_NAME = "playdepth_bluetooth_codec_prefs"
const val DEFAULT_BT_WARMUP_MS = 1000
val BT_WARMUP_OPTIONS_MS = listOf(1000, 1500, 2000)
const val DEFAULT_BT_FAILURE_COOLDOWN_MS = 30_000L
const val DEFAULT_BT_KEEP_CONFIG_COOLDOWN_MS = 5_000L
const val DEFAULT_BT_KEEP_CONFIG_MAX_RETRIES = 2

// ═══ Codec & Format Enums ═══

enum class BtCodecType(val displayLabel: String) {
    SBC("SBC"),
    AAC("AAC"),
    APTX("aptX"),
    APTX_HD("aptX HD"),
    LDAC("LDAC"),
    LHDC("LHDC"),
    LC3("LC3"),
    OPUS("Opus"),
    UNKNOWN("Unknown");

    val isHiResAutoMatchCodec: Boolean
        get() = this == LDAC || this == LHDC
}

enum class BtSampleRate(
    val rateHz: Int,
    val displayLabel: String,
    val is441Family: Boolean,
) {
    HZ_44100(44_100, "44.1 kHz", true),
    HZ_48000(48_000, "48 kHz", false),
    HZ_88200(88_200, "88.2 kHz", true),
    HZ_96000(96_000, "96 kHz", false),
    HZ_176400(176_400, "176.4 kHz", true),
    HZ_192000(192_000, "192 kHz", false);

    companion object {
        fun fromRateHz(rateHz: Int): BtSampleRate? = entries.firstOrNull { it.rateHz == rateHz }
    }
}

enum class BtBitsPerSample(
    val bits: Int,
    val displayLabel: String,
) {
    BITS_16(16, "16-bit"),
    BITS_24(24, "24-bit"),
    BITS_32(32, "32-bit");

    companion object {
        fun fromBits(bits: Int): BtBitsPerSample? = entries.firstOrNull { it.bits == bits }
    }
}

enum class BtChannelMode(
    val channelCount: Int,
    val displayLabel: String,
) {
    MONO(1, "Mono"),
    STEREO(2, "Stereo");

    companion object {
        fun fromChannelCount(count: Int): BtChannelMode? = entries.firstOrNull { it.channelCount == count }
    }
}

enum class LdacQuality(val codecSpecific1: Long?) {
    HIGH(1000L),
    MID(1001L),
    LOW(1002L),
    BEST_EFFORT(1003L),
    UNCHANGED(null);

    companion object {
        fun fromCodecSpecific1(value: Long): LdacQuality =
            entries.firstOrNull { it.codecSpecific1 == value } ?: UNCHANGED
    }
}

enum class BitDepthMatchPolicy {
    EXACT,
    CAP_AT_24_BIT,
    MINIMUM_32_BIT,
}

enum class ReadSource {
    A2DP_HIDDEN_API,
    AUDIO_DEVICE_INFO_ONLY,
    UNAVAILABLE,
}

// ═══ Snapshots & Capabilities ═══

data class BluetoothCodecConfigSnapshot(
    val codecType: BtCodecType = BtCodecType.UNKNOWN,
    val sampleRate: BtSampleRate? = null,
    val bitsPerSample: BtBitsPerSample? = null,
    val channelMode: BtChannelMode? = null,
    val ldacQuality: LdacQuality = LdacQuality.UNCHANGED,
    val codecSpecific1: Long = 0L,
    val codecSpecific2: Long = 0L,
    val codecSpecific3: Long = 0L,
    val codecSpecific4: Long = 0L,
    val rawCodecType: Int = -1,
    val extendedCodecName: String? = null,
    val extendedCodecId: Long? = null,
) {
    fun signatureKey(): String = buildString {
        append(codecType.name)
        append('|')
        append(sampleRate?.rateHz ?: 0)
        append('|')
        append(bitsPerSample?.bits ?: 0)
        append('|')
        append(channelMode?.channelCount ?: 0)
        append('|')
        if (codecType.isHiResAutoMatchCodec) append(ldacQuality.name)
    }
}

data class BluetoothCodecCapability(
    val codecType: BtCodecType,
    val sampleRates: Set<BtSampleRate> = emptySet(),
    val bitsPerSample: Set<BtBitsPerSample> = emptySet(),
    val channelModes: Set<BtChannelMode> = emptySet(),
    val rawCodecType: Int = -1,
    val extendedCodecName: String? = null,
    val extendedCodecId: Long? = null,
)

data class ConnectedA2dpDeviceSnapshot(
    val name: String,
    val address: String,
    val batteryLevel: Int? = null,
    val mediaVolume: Int = 0,
    val mediaMaxVolume: Int = 0,
)

data class BluetoothAudioSnapshot(
    val device: ConnectedA2dpDeviceSnapshot? = null,
    val currentConfig: BluetoothCodecConfigSnapshot? = null,
    val selectableCapabilities: List<BluetoothCodecCapability> = emptyList(),
    val readSource: ReadSource = ReadSource.UNAVAILABLE,
    val canReadCodecStatus: Boolean = false,
    val canWriteCodecConfig: Boolean = true,
    val lastReadError: String? = null,
    val timestampMs: Long = 0L,
)

data class BtSourceAudioFormat(
    val sampleRateHz: Int,
    val bitDepth: Int,
    val channelCount: Int,
    val isLossless: Boolean = false,
    val mediaId: String? = null,
)

// ═══ Requests, Rules & Results ═══

data class CodecSwitchRequest(
    val codecType: BtCodecType? = null,
    val sampleRate: BtSampleRate? = null,
    val bitsPerSample: BtBitsPerSample? = null,
    val channelMode: BtChannelMode? = null,
    val ldacQuality: LdacQuality? = null,
) {
    fun signatureKey(fallbackCurrent: BluetoothCodecConfigSnapshot? = null): String {
        val effCodec = codecType ?: fallbackCurrent?.codecType ?: BtCodecType.UNKNOWN
        val effRate = sampleRate ?: fallbackCurrent?.sampleRate
        val effBits = bitsPerSample ?: fallbackCurrent?.bitsPerSample
        val effCh = channelMode ?: fallbackCurrent?.channelMode
        val effLdac = when {
            !effCodec.isHiResAutoMatchCodec -> LdacQuality.UNCHANGED
            ldacQuality == null || ldacQuality == LdacQuality.UNCHANGED ->
                fallbackCurrent?.ldacQuality ?: LdacQuality.UNCHANGED
            else -> ldacQuality
        }
        return "$effCodec|${effRate?.rateHz ?: 0}|${effBits?.bits ?: 0}|${effCh?.channelCount ?: 0}|$effLdac"
    }
}

data class LdacAutoMatchSettings(
    val autoMatchEnabled: Boolean = false,
    val matchSampleRate: Boolean = true,
    val matchBitDepth: Boolean = true,
    val bitDepthPolicy: BitDepthMatchPolicy = BitDepthMatchPolicy.CAP_AT_24_BIT,
    val preferredLdacQuality: LdacQuality = LdacQuality.UNCHANGED,
    val forceStereo: Boolean = true,
    val warmUpMs: Int = DEFAULT_BT_WARMUP_MS,
    val keepConfigEnabled: Boolean = false,
    val autoSwitchToLdac: Boolean = false,
) {
    fun sanitized(): LdacAutoMatchSettings = copy(
        warmUpMs = BT_WARMUP_OPTIONS_MS.firstOrNull { it == warmUpMs } ?: DEFAULT_BT_WARMUP_MS,
    )
}

sealed interface CodecSwitchResult {
    data class Applied(
        val actualConfig: BluetoothCodecConfigSnapshot,
    ) : CodecSwitchResult

    data class PartiallyAppliedOrReverted(
        val requested: BluetoothCodecConfigSnapshot,
        val actual: BluetoothCodecConfigSnapshot,
        val reason: String,
    ) : CodecSwitchResult

    data class RestrictedBySystem(
        val targetConfig: BluetoothCodecConfigSnapshot,
        val reason: String,
    ) : CodecSwitchResult

    data class Failed(
        val reason: String,
        val cause: Throwable? = null,
    ) : CodecSwitchResult
}

data class BluetoothDiagnosticState(
    val readSource: ReadSource = ReadSource.UNAVAILABLE,
    val canRead: Boolean = false,
    val canWrite: Boolean = true,
    val lastStatusReason: String? = null,
    val lastResult: CodecSwitchResult? = null,
    val lastUpdatedMs: Long = 0L,
)

data class BluetoothPermissionState(
    val sdkInt: Int = 0,
    val connectGranted: Boolean = false,
    val scanGranted: Boolean = false,
    val isReady: Boolean = false,
)

data class BluetoothAudioUiState(
    val permissionState: BluetoothPermissionState = BluetoothPermissionState(),
    val snapshot: BluetoothAudioSnapshot = BluetoothAudioSnapshot(),
    val diagnostics: BluetoothDiagnosticState = BluetoothDiagnosticState(),
    val settings: LdacAutoMatchSettings = LdacAutoMatchSettings(),
    val isSwitching: Boolean = false,
    val activeSourceFormat: BtSourceAudioFormat? = null,
)
