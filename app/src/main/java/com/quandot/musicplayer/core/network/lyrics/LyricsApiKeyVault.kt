/**
 * LyricsApiKeyVault — Android Keystore AES-256-GCM encrypted vault for BYOK translation API keys.
 *
 * @remarks
 * Reuses [AndroidKeyStoreAesGcmCipher] with an isolated KeyStore alias and private SharedPreferences
 * file so user-supplied Gemini, OpenAI-compatible, and DeepL API keys are never persisted in
 * plain-text DataStore/SharedPreferences or logged via `PDLog`.
 *
 * @see AndroidKeyStoreAesGcmCipher
 */
package com.quandot.musicplayer.core.network.lyrics

// External SDK / Jetpack / third-party libraries
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.core.content.edit
import java.util.concurrent.ConcurrentHashMap

// Internal modules
import com.quandot.musicplayer.core.common.PDLog
import com.quandot.musicplayer.core.network.webdav.AndroidKeyStoreAesGcmCipher
import com.quandot.musicplayer.core.network.webdav.SecretCipher

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.ByokProviderType

// ═══ Constants ═══
private const val LYRICS_KEYSTORE_ALIAS = "playdepth_lyrics_byok_v1"
private const val LYRICS_VAULT_PREFS_NAME = "playdepth_lyrics_byok_vault"
private const val KEY_PREFIX = "byok_key_"

// ═══ Vault ═══

class LyricsApiKeyVault(
    private val prefs: SharedPreferences,
    private val cipher: SecretCipher = AndroidKeyStoreAesGcmCipher(keyAlias = LYRICS_KEYSTORE_ALIAS),
) {
    private val keyCache = ConcurrentHashMap<String, String>()

    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(LYRICS_VAULT_PREFS_NAME, Context.MODE_PRIVATE),
        cipher = AndroidKeyStoreAesGcmCipher(keyAlias = LYRICS_KEYSTORE_ALIAS),
    )

    @SuppressLint("ApplySharedPref")
    fun saveProfileApiKey(profileId: String, apiKey: String) {
        if (profileId.isBlank()) return
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            deleteProfileApiKey(profileId)
            return
        }
        saveRawKey(profilePrefKey(profileId), trimmed)
    }

    fun getProfileApiKey(profileId: String): String? {
        if (profileId.isBlank()) return null
        return getRawKey(profilePrefKey(profileId))
    }

    fun hasProfileApiKey(profileId: String): Boolean = !getProfileApiKey(profileId).isNullOrBlank()

    fun deleteProfileApiKey(profileId: String) {
        if (profileId.isBlank()) return
        deleteRawKey(profilePrefKey(profileId))
    }

    @SuppressLint("ApplySharedPref")
    fun saveApiKey(provider: ByokProviderType, apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            deleteApiKey(provider)
            return
        }
        saveRawKey(prefKeyFor(provider), trimmed)
    }

    fun getApiKey(provider: ByokProviderType): String? = getRawKey(prefKeyFor(provider))

    fun hasApiKey(provider: ByokProviderType): Boolean = !getApiKey(provider).isNullOrBlank()

    fun deleteApiKey(provider: ByokProviderType) = deleteRawKey(prefKeyFor(provider))

    @SuppressLint("ApplySharedPref")
    private fun saveRawKey(prefKey: String, trimmed: String) {
        try {
            val encrypted = cipher.encrypt(trimmed.toByteArray(Charsets.UTF_8))
            val encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
            prefs.edit(commit = true) { putString(prefKey, encoded) }
            keyCache[prefKey] = trimmed
        } catch (t: Throwable) {
            PDLog.e(PDLog.UI, "LYRICS_VAULT_SAVE_ERR", "key=$prefKey err=${t.message}")
            throw t
        }
    }

    private fun getRawKey(prefKey: String): String? {
        keyCache[prefKey]?.let { return it }
        val encoded = prefs.getString(prefKey, null) ?: return null
        return try {
            val encrypted = Base64.decode(encoded, Base64.NO_WRAP)
            String(cipher.decrypt(encrypted), Charsets.UTF_8).also { plain ->
                keyCache[prefKey] = plain
            }
        } catch (t: Throwable) {
            PDLog.w(PDLog.UI, "LYRICS_VAULT_READ_ERR", "key=$prefKey err=${t.message}")
            null
        }
    }

    private fun deleteRawKey(prefKey: String) {
        keyCache.remove(prefKey)
        prefs.edit { remove(prefKey) }
    }

    private fun prefKeyFor(provider: ByokProviderType): String = "$KEY_PREFIX${provider.name.lowercase()}"

    private fun profilePrefKey(profileId: String): String = "${KEY_PREFIX}profile_$profileId"

    companion object {
        @Volatile
        private var instance: LyricsApiKeyVault? = null

        fun getInstance(context: Context): LyricsApiKeyVault =
            instance ?: synchronized(this) {
                instance ?: LyricsApiKeyVault(context.applicationContext).also { instance = it }
            }
    }
}
