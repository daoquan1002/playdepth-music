/** BluetoothHiddenApiBridge — Centralized HiddenApiBypass wrapper for Android A2DP codec APIs. */
package com.quandot.musicplayer.core.bluetooth.hiddenapi

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.os.Build
import java.lang.reflect.InvocationTargetException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import org.lsposed.hiddenapibypass.HiddenApiBypass

import com.quandot.musicplayer.core.common.PDLog

import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecCapability
import com.quandot.musicplayer.core.bluetooth.model.BluetoothCodecConfigSnapshot
import com.quandot.musicplayer.core.bluetooth.model.BtBitsPerSample
import com.quandot.musicplayer.core.bluetooth.model.BtChannelMode
import com.quandot.musicplayer.core.bluetooth.model.BtCodecType
import com.quandot.musicplayer.core.bluetooth.model.BtSampleRate
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality

// ═══ Constants ═══
private const val CLASS_CODEC_CONFIG = "android.bluetooth.BluetoothCodecConfig"
private const val CLASS_CODEC_CONFIG_BUILDER = "android.bluetooth.BluetoothCodecConfig\$Builder"
private const val CLASS_EXTENDED_CODEC_TYPE = "android.bluetooth.BluetoothCodecType"

private const val DEFAULT_CODEC_PRIORITY_HIGHEST = 1_000_000
private const val DEFAULT_SOURCE_CODEC_TYPE_INVALID = 1_000_000
private const val MAX_EXTENDED_CODEC_CACHE = 64
private const val DEFAULT_SOURCE_CODEC_TYPE_SBC = 0
private const val DEFAULT_SOURCE_CODEC_TYPE_AAC = 1
private const val DEFAULT_SOURCE_CODEC_TYPE_APTX = 2
private const val DEFAULT_SOURCE_CODEC_TYPE_APTX_HD = 3
private const val DEFAULT_SOURCE_CODEC_TYPE_LDAC = 4

private const val LHDC_QUALITY_MAGIC_STANDARD = 0x8000L
private const val LHDC_QUALITY_MAGIC_ALT = 0xC000L
private const val LHDC_QUALITY_TAG_MASK = 0xFF00L
private const val LHDC_QUALITY_INDEX_MASK = 0xFFL
private const val LHDC_QUALITY_UPPER_MASK = -0x10000L
private const val LHDC_QUALITY_IDX_LOW = 5L
private const val LHDC_QUALITY_IDX_MID = 6L
private const val LHDC_QUALITY_IDX_HIGH = 7L
private const val LHDC_QUALITY_IDX_HIGH1 = 8L
private const val LHDC_QUALITY_IDX_ABR = 9L
private const val LDAC_QUALITY_MIN_RAW = 1000L
private const val LDAC_QUALITY_MAX_RAW = 1003L
private const val LHDC_VERSION_5 = 5
private const val LHDC_VERSION_4 = 4
private const val LHDC_VERSION_3 = 3
private const val LHDC_VERSION_2 = 2
private const val LHDC_VERSION_1 = 1

private data class LhdcCodecVariant(
    val version: Int,
    val displayName: String,
)

private const val DEFAULT_SAMPLE_RATE_44100 = 1 shl 0
private const val DEFAULT_SAMPLE_RATE_48000 = 1 shl 1
private const val DEFAULT_SAMPLE_RATE_88200 = 1 shl 2
private const val DEFAULT_SAMPLE_RATE_96000 = 1 shl 3
private const val DEFAULT_SAMPLE_RATE_176400 = 1 shl 4
private const val DEFAULT_SAMPLE_RATE_192000 = 1 shl 5

private const val DEFAULT_BITS_16 = 1 shl 0
private const val DEFAULT_BITS_24 = 1 shl 1
private const val DEFAULT_BITS_32 = 1 shl 2

private const val DEFAULT_CHANNEL_MONO = 1 shl 0
private const val DEFAULT_CHANNEL_STEREO = 1 shl 1

// ═══ Result Types ═══
internal sealed interface BridgeCodecStatusResult {
    data class Success(
        val currentConfig: BluetoothCodecConfigSnapshot?,
        val selectableCapabilities: List<BluetoothCodecCapability>,
    ) : BridgeCodecStatusResult

    data class Failure(
        val cause: Throwable,
        val isSecurityRestriction: Boolean,
    ) : BridgeCodecStatusResult
}

// ═══ Bridge Implementation ═══
internal object BluetoothHiddenApiBridge {

    private val codecConfigClass: Class<*>? by lazy {
        runCatching { Class.forName(CLASS_CODEC_CONFIG) }.getOrNull()
    }

    private val extendedCodecTypeClass: Class<*>? by lazy {
        runCatching { Class.forName(CLASS_EXTENDED_CODEC_TYPE) }.getOrNull()
    }

    private val lhdcRawTypeToInfo: Map<Int, LhdcCodecVariant> by lazy {
        discoverLhdcRawCodecTypes()
    }

    private val lhdcExtIdToInfo: Map<Long, LhdcCodecVariant> by lazy {
        discoverLhdcExtendedCodecIds()
    }

    private val codecPriorityHighest: Int by lazy {
        resolveIntConst("CODEC_PRIORITY_HIGHEST", DEFAULT_CODEC_PRIORITY_HIGHEST)
    }

    private val sourceCodecTypeInvalid: Int by lazy {
        resolveIntConst("SOURCE_CODEC_TYPE_INVALID", DEFAULT_SOURCE_CODEC_TYPE_INVALID)
    }

    private val extendedCodecTypeById = ConcurrentHashMap<Long, Any>()
    private val extendedCodecTypeByName = ConcurrentHashMap<String, Any>()

    private val codecTypeToRaw: Map<BtCodecType, Int> by lazy {
        buildMap {
            put(BtCodecType.SBC, resolveIntConst("SOURCE_CODEC_TYPE_SBC", DEFAULT_SOURCE_CODEC_TYPE_SBC))
            put(BtCodecType.AAC, resolveIntConst("SOURCE_CODEC_TYPE_AAC", DEFAULT_SOURCE_CODEC_TYPE_AAC))
            put(BtCodecType.APTX, resolveIntConst("SOURCE_CODEC_TYPE_APTX", DEFAULT_SOURCE_CODEC_TYPE_APTX))
            put(BtCodecType.APTX_HD, resolveIntConst("SOURCE_CODEC_TYPE_APTX_HD", DEFAULT_SOURCE_CODEC_TYPE_APTX_HD))
            put(BtCodecType.LDAC, resolveIntConst("SOURCE_CODEC_TYPE_LDAC", DEFAULT_SOURCE_CODEC_TYPE_LDAC))
            resolveOptionalIntConst("SOURCE_CODEC_TYPE_LC3")?.let { put(BtCodecType.LC3, it) }
            resolveOptionalIntConst("SOURCE_CODEC_TYPE_OPUS")?.let { put(BtCodecType.OPUS, it) }
        }
    }

    private val sampleRateMaskMap: Map<BtSampleRate, Int> by lazy {
        mapOf(
            BtSampleRate.HZ_44100 to resolveIntConst("SAMPLE_RATE_44100", DEFAULT_SAMPLE_RATE_44100),
            BtSampleRate.HZ_48000 to resolveIntConst("SAMPLE_RATE_48000", DEFAULT_SAMPLE_RATE_48000),
            BtSampleRate.HZ_88200 to resolveIntConst("SAMPLE_RATE_88200", DEFAULT_SAMPLE_RATE_88200),
            BtSampleRate.HZ_96000 to resolveIntConst("SAMPLE_RATE_96000", DEFAULT_SAMPLE_RATE_96000),
            BtSampleRate.HZ_176400 to resolveIntConst("SAMPLE_RATE_176400", DEFAULT_SAMPLE_RATE_176400),
            BtSampleRate.HZ_192000 to resolveIntConst("SAMPLE_RATE_192000", DEFAULT_SAMPLE_RATE_192000),
        )
    }

    private val bitsMaskMap: Map<BtBitsPerSample, Int> by lazy {
        mapOf(
            BtBitsPerSample.BITS_16 to resolveIntConst("BITS_PER_SAMPLE_16", DEFAULT_BITS_16),
            BtBitsPerSample.BITS_24 to resolveIntConst("BITS_PER_SAMPLE_24", DEFAULT_BITS_24),
            BtBitsPerSample.BITS_32 to resolveIntConst("BITS_PER_SAMPLE_32", DEFAULT_BITS_32),
        )
    }

    private val channelMaskMap: Map<BtChannelMode, Int> by lazy {
        mapOf(
            BtChannelMode.MONO to resolveIntConst("CHANNEL_MODE_MONO", DEFAULT_CHANNEL_MONO),
            BtChannelMode.STEREO to resolveIntConst("CHANNEL_MODE_STEREO", DEFAULT_CHANNEL_STEREO),
        )
    }

    @SuppressLint("MissingPermission")
    fun getActiveDevice(proxy: BluetoothA2dp): BluetoothDevice? {
        val active = invokeSafely(BluetoothA2dp::class.java, proxy, "getActiveDevice")
        if (active is BluetoothDevice) return active
        return runCatching { proxy.connectedDevices.firstOrNull() }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    fun getBatteryLevel(device: BluetoothDevice): Int? {
        val raw = invokeSafely(BluetoothDevice::class.java, device, "getBatteryLevel") as? Int ?: return null
        return raw.takeIf { it in 0..100 }
    }

    @SuppressLint("MissingPermission")
    fun getCodecStatus(proxy: BluetoothA2dp, device: BluetoothDevice): BridgeCodecStatusResult {
        return try {
            val statusObj = invokeOrThrow(BluetoothA2dp::class.java, proxy, "getCodecStatus", device)
                ?: return BridgeCodecStatusResult.Failure(
                    IllegalStateException("getCodecStatus returned null"),
                    isSecurityRestriction = false,
                )
            val statusClass = statusObj.javaClass
            val configObj = invokeOrThrow(statusClass, statusObj, "getCodecConfig")
            val capsRaw = invokeOrThrow(statusClass, statusObj, "getCodecsSelectableCapabilities") as? List<*>
            val currentSnapshot = configObj?.let(::parseCodecConfig)
            val capabilities = capsRaw.orEmpty().mapNotNull { cap -> cap?.let(::parseCodecCapability) }
            BridgeCodecStatusResult.Success(
                currentConfig = currentSnapshot,
                selectableCapabilities = capabilities,
            )
        } catch (t: Throwable) {
            val unwrapped = unwrap(t)
            BridgeCodecStatusResult.Failure(
                cause = unwrapped,
                isSecurityRestriction = isSystemRestrictionError(unwrapped),
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun setCodecConfigPreference(
        proxy: BluetoothA2dp,
        device: BluetoothDevice,
        target: BluetoothCodecConfigSnapshot,
    ): Throwable? {
        val configObj = buildCodecConfigObject(target)
            ?: return NoSuchMethodException("Unable to construct BluetoothCodecConfig")
        return try {
            invokeOrThrow(BluetoothA2dp::class.java, proxy, "setCodecConfigPreference", device, configObj)
            null
        } catch (t: Throwable) {
            unwrap(t)
        }
    }

    fun isSystemRestrictionError(error: Throwable?): Boolean {
        val unwrapped = error?.let(::unwrap) ?: return false
        return unwrapped is SecurityException ||
            unwrapped is NoSuchMethodException ||
            unwrapped is ClassNotFoundException ||
            unwrapped is IllegalAccessException ||
            unwrapped is LinkageError ||
            unwrapped is UnsupportedOperationException
    }

    // ═══ Parsing Helpers ═══

    private fun parseCodecConfig(configObj: Any): BluetoothCodecConfigSnapshot {
        val cls = configObj.javaClass
        val rawType = (invokeSafely(cls, configObj, "getCodecType") as? Int) ?: -1
        val extCodecObj = invokeSafely(cls, configObj, "getExtendedCodecType")
        val extName = extCodecObj?.let(::readExtendedCodecName)
        val extId = extCodecObj?.let(::readExtendedCodecId)
        if (extCodecObj != null) {
            cacheExtendedCodecType(extCodecObj, extId, extName)
        }
        val codecType = resolveCodecType(rawType, extId, extName)
        val resolvedExtName = resolveDisplayCodecName(codecType, rawType, extId, extName)

        val rateMask = (invokeSafely(cls, configObj, "getSampleRate") as? Int) ?: 0
        val bitsMask = (invokeSafely(cls, configObj, "getBitsPerSample") as? Int) ?: 0
        val chMask = (invokeSafely(cls, configObj, "getChannelMode") as? Int) ?: 0
        val sp1 = (invokeSafely(cls, configObj, "getCodecSpecific1") as? Long) ?: 0L
        val sp2 = (invokeSafely(cls, configObj, "getCodecSpecific2") as? Long) ?: 0L
        val sp3 = (invokeSafely(cls, configObj, "getCodecSpecific3") as? Long) ?: 0L
        val sp4 = (invokeSafely(cls, configObj, "getCodecSpecific4") as? Long) ?: 0L

        return BluetoothCodecConfigSnapshot(
            codecType = codecType,
            sampleRate = decodeSampleRates(rateMask).firstOrNull(),
            bitsPerSample = decodeBits(bitsMask).firstOrNull(),
            channelMode = decodeChannels(chMask).firstOrNull(),
            ldacQuality = parseCodecQuality(codecType, sp1),
            codecSpecific1 = sp1,
            codecSpecific2 = sp2,
            codecSpecific3 = sp3,
            codecSpecific4 = sp4,
            rawCodecType = rawType,
            extendedCodecName = resolvedExtName,
            extendedCodecId = extId,
        )
    }

    private fun parseCodecCapability(configObj: Any): BluetoothCodecCapability {
        val cls = configObj.javaClass
        val rawType = (invokeSafely(cls, configObj, "getCodecType") as? Int) ?: -1
        val extCodecObj = invokeSafely(cls, configObj, "getExtendedCodecType")
        val extName = extCodecObj?.let(::readExtendedCodecName)
        val extId = extCodecObj?.let(::readExtendedCodecId)
        if (extCodecObj != null) {
            cacheExtendedCodecType(extCodecObj, extId, extName)
        }
        val codecType = resolveCodecType(rawType, extId, extName)
        val resolvedExtName = resolveDisplayCodecName(codecType, rawType, extId, extName)
        val rateMask = (invokeSafely(cls, configObj, "getSampleRate") as? Int) ?: 0
        val bitsMask = (invokeSafely(cls, configObj, "getBitsPerSample") as? Int) ?: 0
        val chMask = (invokeSafely(cls, configObj, "getChannelMode") as? Int) ?: 0
        return BluetoothCodecCapability(
            codecType = codecType,
            sampleRates = decodeSampleRates(rateMask).toSet(),
            bitsPerSample = decodeBits(bitsMask).toSet(),
            channelModes = decodeChannels(chMask).toSet(),
            rawCodecType = rawType,
            extendedCodecName = resolvedExtName,
            extendedCodecId = extId,
        )
    }

    private fun cacheExtendedCodecType(extObj: Any, extId: Long?, extName: String?) {
        if ((extId != null) && (extId >= 0L) && (extendedCodecTypeById.size < MAX_EXTENDED_CODEC_CACHE)) {
            extendedCodecTypeById[extId] = extObj
        }
        val normalizedName = extName?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT)
        if ((normalizedName != null) && (extendedCodecTypeByName.size < MAX_EXTENDED_CODEC_CACHE)) {
            extendedCodecTypeByName[normalizedName] = extObj
        }
    }

    private fun resolveCachedExtendedCodecType(target: BluetoothCodecConfigSnapshot): Any? {
        target.extendedCodecId?.let(extendedCodecTypeById::get)?.let { return it }
        val normalizedName = target.extendedCodecName?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT)
        return normalizedName?.let(extendedCodecTypeByName::get)
    }

    private fun buildCodecConfigObject(target: BluetoothCodecConfigSnapshot): Any? {
        val isInvalidRaw = (target.rawCodecType < 0) || (target.rawCodecType == sourceCodecTypeInvalid)
        val extCodecObj = resolveCachedExtendedCodecType(target)
        val rawCodec = if (!isInvalidRaw) {
            target.rawCodecType
        } else if (target.codecType == BtCodecType.LHDC) {
            lhdcRawTypeToInfo.maxByOrNull { it.value.version }?.key
        } else {
            codecTypeToRaw[target.codecType]
        }
        if ((extCodecObj == null) && (rawCodec == null)) return null
        val useExtendedCodec = (extCodecObj != null) && isInvalidRaw
        val rateMask = target.sampleRate?.let { sampleRateMaskMap[it] } ?: 0
        val bitsMask = target.bitsPerSample?.let { bitsMaskMap[it] } ?: 0
        val chMask = target.channelMode?.let { channelMaskMap[it] } ?: 0
        val sp1 = resolveTargetCodecSpecific1(target)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            buildWithBuilderApi(rawCodec, extCodecObj, useExtendedCodec, rateMask, bitsMask, chMask, sp1, target)?.let { return it }
        }
        return rawCodec?.let { buildWithLegacyConstructor(it, rateMask, bitsMask, chMask, sp1, target) }
    }

    internal fun decodeLhdcQuality(sp1: Long): LdacQuality {
        val tag = sp1 and LHDC_QUALITY_TAG_MASK
        if ((tag == LHDC_QUALITY_MAGIC_STANDARD) || (tag == LHDC_QUALITY_MAGIC_ALT)) {
            return decodeLhdcQualityIndex(sp1 and LHDC_QUALITY_INDEX_MASK)
        }
        if (sp1 in LDAC_QUALITY_MIN_RAW..LDAC_QUALITY_MAX_RAW) {
            return LdacQuality.fromCodecSpecific1(sp1)
        }
        if (sp1 in 1L..LHDC_QUALITY_IDX_ABR) {
            return decodeLhdcQualityIndex(sp1)
        }
        return LdacQuality.UNCHANGED
    }

    internal fun encodeLhdcQuality(
        quality: LdacQuality,
        baseSpecific1: Long,
        lhdcVersion: Int,
    ): Long {
        if (quality == LdacQuality.UNCHANGED) return baseSpecific1
        if (baseSpecific1 in LDAC_QUALITY_MIN_RAW..LDAC_QUALITY_MAX_RAW) {
            return quality.codecSpecific1 ?: baseSpecific1
        }
        val existingTag = baseSpecific1 and LHDC_QUALITY_TAG_MASK
        val tag = if (existingTag == LHDC_QUALITY_MAGIC_ALT) {
            LHDC_QUALITY_MAGIC_ALT
        } else {
            LHDC_QUALITY_MAGIC_STANDARD
        }
        val upperFlags = baseSpecific1 and LHDC_QUALITY_UPPER_MASK
        val idx = when (quality) {
            LdacQuality.HIGH -> if (lhdcVersion >= LHDC_VERSION_5) LHDC_QUALITY_IDX_HIGH1 else LHDC_QUALITY_IDX_HIGH
            LdacQuality.MID -> LHDC_QUALITY_IDX_MID
            LdacQuality.LOW -> LHDC_QUALITY_IDX_LOW
            LdacQuality.BEST_EFFORT -> LHDC_QUALITY_IDX_ABR
            LdacQuality.UNCHANGED -> return baseSpecific1
        }
        return upperFlags or tag or idx
    }

    internal fun inferLhdcVersion(name: String?): Int {
        val upper = name?.uppercase(Locale.ROOT).orEmpty()
        return when {
            upper.contains("V5") || upper.contains("LHDC5") -> LHDC_VERSION_5
            upper.contains("V4") || upper.contains("LHDC4") -> LHDC_VERSION_4
            upper.contains("V3") || upper.contains("LHDC3") || upper.contains("LLAC") -> LHDC_VERSION_3
            upper.contains("V2") || upper.contains("LHDC2") -> LHDC_VERSION_2
            upper.contains("V1") || upper.contains("LHDC1") -> LHDC_VERSION_1
            upper.contains("LHDC") -> LHDC_VERSION_3
            else -> 0
        }
    }

    private fun parseCodecQuality(codecType: BtCodecType, sp1: Long): LdacQuality = when (codecType) {
        BtCodecType.LDAC -> LdacQuality.fromCodecSpecific1(sp1)
        BtCodecType.LHDC -> decodeLhdcQuality(sp1)
        else -> LdacQuality.UNCHANGED
    }

    private fun decodeLhdcQualityIndex(index: Long): LdacQuality = when (index) {
        LHDC_QUALITY_IDX_ABR -> LdacQuality.BEST_EFFORT
        LHDC_QUALITY_IDX_HIGH, LHDC_QUALITY_IDX_HIGH1 -> LdacQuality.HIGH
        LHDC_QUALITY_IDX_MID -> LdacQuality.MID
        in 0L..LHDC_QUALITY_IDX_LOW -> LdacQuality.LOW
        else -> LdacQuality.UNCHANGED
    }

    private fun resolveTargetCodecSpecific1(target: BluetoothCodecConfigSnapshot): Long = when {
        target.codecType == BtCodecType.LDAC && target.ldacQuality != LdacQuality.UNCHANGED ->
            target.ldacQuality.codecSpecific1 ?: target.codecSpecific1
        target.codecType == BtCodecType.LHDC && target.ldacQuality != LdacQuality.UNCHANGED ->
            encodeLhdcQuality(target.ldacQuality, target.codecSpecific1, inferLhdcVersion(target.extendedCodecName))
        else -> target.codecSpecific1
    }

    private fun buildWithBuilderApi(
        rawCodec: Int?,
        extCodecObj: Any?,
        useExtendedCodec: Boolean,
        rateMask: Int,
        bitsMask: Int,
        chMask: Int,
        sp1: Long,
        target: BluetoothCodecConfigSnapshot,
    ): Any? = runCatching {
        val builderClass = Class.forName(CLASS_CODEC_CONFIG_BUILDER)
        val builder = instantiate(builderClass) ?: return null
        if (useExtendedCodec && (extCodecObj != null)) {
            invokeBuilderCodecSetter(
                builderClass = builderClass,
                builder = builder,
                primaryMethod = "setExtendedCodecType",
                primaryArg = extCodecObj,
                fallbackMethod = "setCodecType",
                fallbackArg = rawCodec,
            )
        } else if (rawCodec != null) {
            invokeBuilderCodecSetter(
                builderClass = builderClass,
                builder = builder,
                primaryMethod = "setCodecType",
                primaryArg = rawCodec,
                fallbackMethod = "setExtendedCodecType",
                fallbackArg = extCodecObj,
            )
        } else {
            return null
        }
        invokeOrThrow(builderClass, builder, "setCodecPriority", codecPriorityHighest)
        invokeOrThrow(builderClass, builder, "setSampleRate", rateMask)
        invokeOrThrow(builderClass, builder, "setBitsPerSample", bitsMask)
        invokeOrThrow(builderClass, builder, "setChannelMode", chMask)
        invokeOrThrow(builderClass, builder, "setCodecSpecific1", sp1)
        invokeOrThrow(builderClass, builder, "setCodecSpecific2", target.codecSpecific2)
        invokeOrThrow(builderClass, builder, "setCodecSpecific3", target.codecSpecific3)
        invokeOrThrow(builderClass, builder, "setCodecSpecific4", target.codecSpecific4)
        invokeOrThrow(builderClass, builder, "build")
    }.onFailure { err ->
        PDLog.d(PDLog.BLUETOOTH, "CODEC_BUILDER_FALLBACK") { "err=${unwrap(err).message}" }
    }.getOrNull()

    private fun buildWithLegacyConstructor(
        rawCodec: Int,
        rateMask: Int,
        bitsMask: Int,
        chMask: Int,
        sp1: Long,
        target: BluetoothCodecConfigSnapshot,
    ): Any? {
        val cls = codecConfigClass ?: return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                HiddenApiBypass.newInstance(
                    cls,
                    rawCodec,
                    codecPriorityHighest,
                    rateMask,
                    bitsMask,
                    chMask,
                    sp1,
                    target.codecSpecific2,
                    target.codecSpecific3,
                    target.codecSpecific4,
                )
            } else {
                val ctor = cls.getConstructor(
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Long::class.javaPrimitiveType,
                    Long::class.javaPrimitiveType,
                    Long::class.javaPrimitiveType,
                    Long::class.javaPrimitiveType,
                )
                ctor.newInstance(
                    rawCodec,
                    codecPriorityHighest,
                    rateMask,
                    bitsMask,
                    chMask,
                    sp1,
                    target.codecSpecific2,
                    target.codecSpecific3,
                    target.codecSpecific4,
                )
            }
        }.onFailure { err ->
            PDLog.w(PDLog.BLUETOOTH, "CODEC_CTOR_FAIL", "err=${unwrap(err).message}")
        }.getOrNull()
    }

    // ═══ Reflection & Decoding Helpers ═══

    private fun invokeBuilderCodecSetter(
        builderClass: Class<*>,
        builder: Any,
        primaryMethod: String,
        primaryArg: Any,
        fallbackMethod: String,
        fallbackArg: Any?,
    ) {
        try {
            invokeOrThrow(builderClass, builder, primaryMethod, primaryArg)
        } catch (e: Throwable) {
            if ((unwrap(e) is NoSuchMethodException) && (fallbackArg != null)) {
                invokeOrThrow(builderClass, builder, fallbackMethod, fallbackArg)
            } else {
                throw e
            }
        }
    }

    private fun resolveCodecType(rawType: Int, extId: Long?, extName: String?): BtCodecType =
        classifyCodecType(
            rawType = rawType,
            extId = extId,
            extName = extName,
            codecTypeToRaw = codecTypeToRaw,
            lhdcRawTypes = lhdcRawTypeToInfo.keys,
            lhdcExtIds = lhdcExtIdToInfo.keys,
        )

    internal fun classifyCodecType(
        rawType: Int,
        extId: Long?,
        extName: String?,
        codecTypeToRaw: Map<BtCodecType, Int>,
        lhdcRawTypes: Set<Int> = emptySet(),
        lhdcExtIds: Set<Long> = emptySet(),
    ): BtCodecType {
        classifyCodecName(extName?.uppercase(Locale.ROOT).orEmpty())?.let { return it }
        if (rawType in lhdcRawTypes) return BtCodecType.LHDC
        if ((extId != null) && (extId in lhdcExtIds)) return BtCodecType.LHDC
        codecTypeToRaw.entries.firstOrNull { it.value == rawType }?.let { return it.key }
        if ((extId != null) && (extId >= 0L)) {
            codecTypeToRaw.entries.firstOrNull { it.value.toLong() == extId }?.let { return it.key }
        }
        return BtCodecType.UNKNOWN
    }

    private fun classifyCodecName(normalized: String): BtCodecType? = when {
        normalized.isEmpty() -> null
        normalized.contains("LDAC") -> BtCodecType.LDAC
        normalized.contains("LHDC") || normalized.contains("LLAC") -> BtCodecType.LHDC
        normalized.contains("APTX HD") || normalized.contains("APTX_HD") || normalized.contains("APTX-HD") ->
            BtCodecType.APTX_HD
        normalized.contains("APTX") -> BtCodecType.APTX
        normalized.contains("LC3") -> BtCodecType.LC3
        normalized.contains("OPUS") -> BtCodecType.OPUS
        normalized.contains("AAC") -> BtCodecType.AAC
        normalized.contains("SBC") -> BtCodecType.SBC
        else -> null
    }

    private fun resolveDisplayCodecName(
        codecType: BtCodecType,
        rawType: Int,
        extId: Long?,
        extName: String?,
    ): String? {
        if (!extName.isNullOrBlank()) return extName
        if (codecType != BtCodecType.LHDC) return null
        return lhdcRawTypeToInfo[rawType]?.displayName
            ?: extId?.let(lhdcExtIdToInfo::get)?.displayName
    }

    private fun discoverLhdcRawCodecTypes(): Map<Int, LhdcCodecVariant> {
        val cls = codecConfigClass ?: return emptyMap()
        val fields = readStaticFields(cls)
        val result = LinkedHashMap<Int, LhdcCodecVariant>()
        for (field in fields) {
            val name = field.name
            if (!name.startsWith("SOURCE_CODEC_TYPE_")) continue
            val upper = name.uppercase(Locale.ROOT)
            if (!upper.contains("LHDC") && !upper.contains("LLAC")) continue
            if (upper.contains("INVALID") || upper.contains("MAX")) continue
            val value = runCatching {
                field.isAccessible = true
                field.getInt(null)
            }.getOrNull() ?: continue
            if (value >= 0 && value != sourceCodecTypeInvalid) {
                result[value] = buildLhdcVariantFromFieldName(upper)
            }
        }
        return result
    }

    private fun discoverLhdcExtendedCodecIds(): Map<Long, LhdcCodecVariant> {
        val cls = extendedCodecTypeClass ?: return emptyMap()
        val fields = readStaticFields(cls)
        val result = LinkedHashMap<Long, LhdcCodecVariant>()
        for (field in fields) {
            val name = field.name
            if (!name.startsWith("CODEC_ID_")) continue
            val upper = name.uppercase(Locale.ROOT)
            if (!upper.contains("LHDC") && !upper.contains("LLAC")) continue
            val value = runCatching {
                field.isAccessible = true
                field.getLong(null)
            }.getOrNull() ?: continue
            if (value >= 0L) {
                result[value] = buildLhdcVariantFromFieldName(upper)
            }
        }
        return result
    }

    private fun buildLhdcVariantFromFieldName(upperFieldName: String): LhdcCodecVariant {
        val version = inferLhdcVersion(upperFieldName)
        val label = when {
            upperFieldName.contains("LHDCV5") || upperFieldName.contains("LHDC_V5") || upperFieldName.contains("LHDC5") -> "LHDC V5"
            upperFieldName.contains("LHDCV4") || upperFieldName.contains("LHDC_V4") || upperFieldName.contains("LHDC4") -> "LHDC V4"
            upperFieldName.contains("LHDCV3") || upperFieldName.contains("LHDC_V3") || upperFieldName.contains("LHDC3") -> "LHDC V3"
            upperFieldName.contains("LHDCV2") || upperFieldName.contains("LHDC_V2") || upperFieldName.contains("LHDC2") -> "LHDC V2"
            upperFieldName.contains("LHDCV1") || upperFieldName.contains("LHDC_V1") || upperFieldName.contains("LHDC1") -> "LHDC V1"
            upperFieldName.contains("LLAC") -> "LHDC V3"
            else -> "LHDC"
        }
        return LhdcCodecVariant(version = version.coerceAtLeast(LHDC_VERSION_1), displayName = label)
    }

    private fun readStaticFields(cls: Class<*>): List<java.lang.reflect.Field> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val bypassed = runCatching {
                HiddenApiBypass.getStaticFields(cls).filterIsInstance<java.lang.reflect.Field>()
            }.getOrNull()
            if (!bypassed.isNullOrEmpty()) return bypassed
        }
        return runCatching { cls.declaredFields.toList() }.getOrElse { emptyList() }
    }

    private fun readExtendedCodecName(extObj: Any): String? =
        invokeSafely(extObj.javaClass, extObj, "getCodecName") as? String

    private fun readExtendedCodecId(extObj: Any): Long? =
        invokeSafely(extObj.javaClass, extObj, "getCodecId") as? Long

    private fun decodeSampleRates(mask: Int): List<BtSampleRate> =
        sampleRateMaskMap.entries.filter { (_, bit) -> (mask and bit) != 0 }.map { it.key }

    private fun decodeBits(mask: Int): List<BtBitsPerSample> =
        bitsMaskMap.entries.filter { (_, bit) -> (mask and bit) != 0 }.map { it.key }

    private fun decodeChannels(mask: Int): List<BtChannelMode> =
        channelMaskMap.entries.filter { (_, bit) -> (mask and bit) != 0 }.map { it.key }

    private fun resolveIntConst(name: String, fallback: Int): Int =
        resolveOptionalIntConst(name) ?: fallback

    private fun resolveOptionalIntConst(name: String): Int? {
        val cls = codecConfigClass ?: return null
        val direct = runCatching {
            val field = cls.getDeclaredField(name)
            field.isAccessible = true
            field.getInt(null)
        }.getOrNull()
        if (direct != null) return direct
        return readStaticFields(cls).firstOrNull { it.name == name }?.let { field ->
            runCatching {
                field.isAccessible = true
                field.getInt(null)
            }.getOrNull()
        }
    }

    private fun instantiate(cls: Class<*>): Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            HiddenApiBypass.newInstance(cls)
        } else {
            cls.getDeclaredConstructor().newInstance()
        }

    private fun invokeSafely(cls: Class<*>, target: Any, methodName: String, vararg args: Any?): Any? =
        runCatching { invokeOrThrow(cls, target, methodName, *args) }.getOrNull()

    private fun invokeOrThrow(cls: Class<*>, target: Any, methodName: String, vararg args: Any?): Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            HiddenApiBypass.invoke(cls, target, methodName, *args)
        } else {
            val method = cls.methods.firstOrNull { it.name == methodName && it.parameterTypes.size == args.size }
                ?: throw NoSuchMethodException("${cls.name}#$methodName")
            method.invoke(target, *args)
        }

    private fun unwrap(t: Throwable): Throwable =
        if (t is InvocationTargetException && t.targetException != null) t.targetException else t
}
