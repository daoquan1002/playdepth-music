/**
 * OemPowerPolicy — Device OEM detection for aggressive background power managers.
 *
 * @remarks
 * Identifies ROM families (Samsung OneUI, Huawei/Honor HarmonyOS/EMUI/MagicOS, Xiaomi HyperOS/MIUI,
 * OPPO/OnePlus/Realme ColorOS/OxygenOS, and Vivo OriginOS/FuntouchOS) using standard `Build` fields
 * and read-only system properties without requiring privileged permissions, root, or Shizuku.
 * Used to enable [SilentAudioKeepAlive] by default only where OEM daemons freeze or kill
 * USB Direct players that bypass AudioFlinger.
 *
 * @see SilentAudioKeepAlive
 * @see UsbDacManager
 */
package com.quandot.musicplayer.core.audio

// External SDK / Jetpack / third-party libraries
import android.annotation.SuppressLint
import android.os.Build

// ═══ Constants ═══
private val AGGRESSIVE_OEM_TOKENS = arrayOf(
    "samsung",
    "huawei",
    "honor",
    "xiaomi",
    "redmi",
    "poco",
    "oppo",
    "oneplus",
    "realme",
    "vivo",
    "iqoo",
)

private val AGGRESSIVE_ROM_PROP_KEYS = arrayOf(
    "ro.build.version.emui",
    "hw_sc.build.platform.version",
    "ro.miui.ui.version.name",
    "ro.build.version.oneui",
    "ro.build.version.oplusrom",
    "ro.vivo.os.version",
)

// ═══ OEM Classification ═══
enum class OemPowerFamily {
    SAMSUNG_ONEUI,
    HUAWEI_HARMONY_EMUI,
    XIAOMI_HYPEROS_MIUI,
    OPPO_COLOROS,
    VIVO_ORIGINOS,
    STANDARD_ANDROID,
}

object OemPowerPolicy {

    /**
     * Classifies the host device ROM family from `Build.MANUFACTURER`, `Build.BRAND`, and standard
     * read-only vendor properties.
     */
    val family: OemPowerFamily by lazy(LazyThreadSafetyMode.PUBLICATION) { detectOemFamily() }

    /**
     * Returns `true` when the OEM is known to freeze or SIGKILL background media apps that write
     * directly to `usbdevfs` without an active AudioFlinger `AudioTrack`.
     */
    fun shouldDefaultEnableKeepAlive(): Boolean = family != OemPowerFamily.STANDARD_ANDROID

    // ═══ Private Helpers ═══
    private fun detectOemFamily(): OemPowerFamily {
        val identity = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        return when {
            identity.contains("samsung") || hasSystemProp("ro.build.version.oneui") ->
                OemPowerFamily.SAMSUNG_ONEUI
            identity.contains("huawei") || identity.contains("honor") ||
                hasSystemProp("ro.build.version.emui") || hasSystemProp("hw_sc.build.platform.version") ->
                OemPowerFamily.HUAWEI_HARMONY_EMUI
            identity.contains("xiaomi") || identity.contains("redmi") || identity.contains("poco") ||
                hasSystemProp("ro.miui.ui.version.name") ->
                OemPowerFamily.XIAOMI_HYPEROS_MIUI
            identity.contains("oppo") || identity.contains("oneplus") || identity.contains("realme") ||
                hasSystemProp("ro.build.version.oplusrom") ->
                OemPowerFamily.OPPO_COLOROS
            identity.contains("vivo") || identity.contains("iqoo") ||
                hasSystemProp("ro.vivo.os.version") ->
                OemPowerFamily.VIVO_ORIGINOS
            AGGRESSIVE_OEM_TOKENS.any { identity.contains(it) } ||
                AGGRESSIVE_ROM_PROP_KEYS.any(::hasSystemProp) ->
                OemPowerFamily.XIAOMI_HYPEROS_MIUI
            else -> OemPowerFamily.STANDARD_ANDROID
        }
    }

    @SuppressLint("PrivateApi")
    private fun hasSystemProp(key: String): Boolean = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val get = cls.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String)?.isNotBlank() == true
    }.getOrDefault(defaultValue = false)
}
