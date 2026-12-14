/**
 * WebDavCredentialVault — Android Keystore AES-256-GCM encrypted storage for WebDAV passwords.
 *
 * @remarks
 * Credentials are encrypted with a hardware-backed (when available) AndroidKeyStore AES-GCM key
 * and stored as `IV(12B) || ciphertext || tag(16B)` Base64 blobs in a private SharedPreferences
 * file. Plain-text passwords are never persisted to disk or written to `PDLog`.
 *
 * @see WebDavAccountRepository
 */
package com.quandot.musicplayer.core.network.webdav

// External SDK / Jetpack / third-party libraries
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Internal modules
import com.quandot.musicplayer.core.common.PDLog

// ═══ Constants ═══
private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val KEY_ALIAS = "playdepth_webdav_cred_v1"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val GCM_IV_LENGTH_BYTES = 12
private const val GCM_TAG_LENGTH_BITS = 128
private const val AES_KEY_SIZE_BITS = 256
private const val VAULT_PREFS_NAME = "playdepth_webdav_vault"
private const val KEY_PREFIX = "cred_"

// ═══ Cipher Contract ═══
interface SecretCipher {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray): ByteArray
}

// ═══ AndroidKeyStore AES-GCM Implementation ═══
class AndroidKeyStoreAesGcmCipher(
    private val keyAlias: String = KEY_ALIAS,
) : SecretCipher {

    @Volatile
    private var cachedKey: SecretKey? = null

    private fun getOrCreateSecretKey(): SecretKey {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = runCatching { keyStore.getKey(keyAlias, null) as? SecretKey }.getOrNull()
            if (existing != null) {
                cachedKey = existing
                return existing
            }
            if (keyStore.containsAlias(keyAlias)) {
                runCatching { keyStore.deleteEntry(keyAlias) }
            }

            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(AES_KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .build()

            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
                init(spec)
                generateKey()
            }.also { cachedKey = it }
        }
    }

    override fun encrypt(plaintext: ByteArray): ByteArray {
        return try {
            encryptWithKey(plaintext, getOrCreateSecretKey())
        } catch (_: GeneralSecurityException) {
            cachedKey = null
            // Recover once if the AndroidKeyStore key was permanently invalidated (e.g. lockscreen change)
            runCatching {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (keyStore.containsAlias(keyAlias)) {
                    keyStore.deleteEntry(keyAlias)
                }
            }
            encryptWithKey(plaintext, getOrCreateSecretKey())
        }
    }

    private fun encryptWithKey(plaintext: ByteArray, secretKey: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext)
        val out = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, out, 0, iv.size)
        System.arraycopy(encrypted, 0, out, iv.size, encrypted.size)
        return out
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        require(ciphertext.size > GCM_IV_LENGTH_BYTES) { "Invalid encrypted payload" }
        val iv = ciphertext.copyOfRange(0, GCM_IV_LENGTH_BYTES)
        val payload = ciphertext.copyOfRange(GCM_IV_LENGTH_BYTES, ciphertext.size)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), spec)
            cipher.doFinal(payload)
        } catch (e: GeneralSecurityException) {
            cachedKey = null
            throw e
        }
    }
}

// ═══ Credential Vault ═══
class WebDavCredentialVault(
    private val prefs: SharedPreferences,
    private val cipher: SecretCipher = AndroidKeyStoreAesGcmCipher()
) {
    private val passwordCache = ConcurrentHashMap<String, String>()

    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(VAULT_PREFS_NAME, Context.MODE_PRIVATE),
        cipher = AndroidKeyStoreAesGcmCipher()
    )

    @SuppressLint("ApplySharedPref")
    fun savePassword(accountId: String, password: String) {
        if (accountId.isBlank()) return
        try {
            val encrypted = cipher.encrypt(password.toByteArray(Charsets.UTF_8))
            val encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
            prefs.edit(commit = true) { putString("$KEY_PREFIX$accountId", encoded) }
            passwordCache[accountId] = password
        } catch (t: Throwable) {
            PDLog.e(PDLog.SCANNER, "WEBDAV_VAULT_SAVE_ERR", "accountId=$accountId err=${t.message}")
            throw t
        }
    }

    fun getPassword(accountId: String): String? {
        if (accountId.isBlank()) return null
        passwordCache[accountId]?.let { return it }
        val encoded = prefs.getString("$KEY_PREFIX$accountId", null) ?: return null
        return try {
            val encrypted = Base64.decode(encoded, Base64.NO_WRAP)
            String(cipher.decrypt(encrypted), Charsets.UTF_8).also { plain ->
                passwordCache[accountId] = plain
            }
        } catch (t: Throwable) {
            PDLog.w(PDLog.SCANNER, "WEBDAV_VAULT_READ_ERR", "accountId=$accountId err=${t.message}")
            null
        }
    }

    fun deletePassword(accountId: String) {
        if (accountId.isBlank()) return
        passwordCache.remove(accountId)
        prefs.edit { remove("$KEY_PREFIX$accountId") }
    }
}
