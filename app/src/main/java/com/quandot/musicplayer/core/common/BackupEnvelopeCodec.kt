/**
 * BackupEnvelopeCodec — Portable AES-256-GCM encryption envelope and legacy backup decoder.
 *
 * @remarks
 * Portable backups cannot use `AndroidKeyStore` keys because hardware-bound keys are wiped on
 * uninstall and cannot move across devices. Instead, v2 backups GZIP-compress the JSON payload
 * and encrypt it with a per-file 256-bit AES-GCM key derived via HKDF-SHA256 from a split
 * application secret and a random 16-byte salt, binding format metadata via GCM AAD.
 *
 * Restoring auto-detects v2 encrypted envelopes while transparently accepting legacy unencrypted
 * v1 (`version: 1`) and pre-v1 (`favorites`/`playlists`/`history`) JSON backups.
 *
 * @see com.quandot.musicplayer.ui.MusicViewModel
 */
package com.quandot.musicplayer.core.common

// External SDK / Jetpack / third-party libraries
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

// ═══ Constants ═══
private const val ENVELOPE_FORMAT_ID = "playdepth_encrypted_backup"
private const val ENVELOPE_VERSION = 2
private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
private const val CIPHER_ALG_LABEL = "AES-256-GCM"
private const val KDF_ALG_LABEL = "HKDF-SHA256"
private const val HMAC_SHA256_ALG = "HmacSHA256"
private const val COMPRESSION_GZIP = "gzip"
private const val COMPRESSION_NONE = "none"

private const val SALT_LENGTH_BYTES = 16
private const val IV_LENGTH_BYTES = 12
private const val GCM_TAG_LENGTH_BITS = 128
private const val AES_KEY_LENGTH_BYTES = 32
private const val MAX_DECOMPRESSED_BYTES = 32 * 1024 * 1024
private const val GZIP_BUFFER_BYTES = 8192

private val ENVELOPE_AAD_BYTES =
    "$ENVELOPE_FORMAT_ID:v$ENVELOPE_VERSION:$CIPHER_ALG_LABEL".toByteArray(StandardCharsets.UTF_8)

// Split key-material segments combined at runtime so no single plaintext key literal exists in DEX
private val SECRET_SEGMENT_A = intArrayOf(
    0x4B, 0x91, 0x2E, 0xC7, 0x58, 0xA3, 0x19, 0xE4,
    0x7C, 0x35, 0xD2, 0x8F, 0x06, 0xB4, 0x6A, 0xF1,
    0x33, 0x9D, 0x47, 0xE8, 0x12, 0xC0, 0x5E, 0x89,
    0x71, 0x2A, 0xD6, 0x4F, 0xA8, 0x15, 0xB3, 0x64,
)
private val SECRET_SEGMENT_B = intArrayOf(
    0x1F, 0xD4, 0x79, 0x3A, 0x8E, 0x52, 0xC1, 0x67,
    0x20, 0xF8, 0x45, 0x9B, 0x6D, 0x13, 0xE7, 0x0C,
    0xA5, 0x38, 0xD9, 0x74, 0x62, 0x1E, 0xCB, 0x40,
    0x97, 0x5C, 0x0A, 0xE3, 0x21, 0x86, 0x4D, 0xBF,
)

// ═══ Models & Errors ═══

enum class BackupErrorKind {
    EMPTY_FILE,
    INVALID_FORMAT,
    UNSUPPORTED_VERSION,
    CORRUPTED_OR_INVALID_ENCRYPTED,
}

class BackupFormatException(
    val kind: BackupErrorKind,
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

sealed interface DecodedBackupPayload {
    data class EncryptedV2(val innerJson: String) : DecodedBackupPayload
    data class LegacyPlaintext(val rawJson: String) : DecodedBackupPayload
}

@Serializable
internal data class EncryptedBackupEnvelope(
    val format: String = ENVELOPE_FORMAT_ID,
    val version: Int = ENVELOPE_VERSION,
    val alg: String = CIPHER_ALG_LABEL,
    val kdf: String = KDF_ALG_LABEL,
    val comp: String = COMPRESSION_GZIP,
    val salt: String,
    val iv: String,
    val payload: String,
)

@Serializable
data class BackupWebDavAccount(
    val id: String,
    val alias: String,
    val serverUrl: String,
    val basePath: String = "/",
    val username: String = "",
    val password: String? = null,
    val allowSelfSignedSsl: Boolean = false,
    val timeoutSeconds: Int = 15,
    val scanFolders: List<String> = emptyList(),
    val enabled: Boolean = true,
    val createdAt: Long = 0L,
    val lastSyncedAt: Long = 0L,
)

// ═══ Backup Envelope Codec ═══
object BackupEnvelopeCodec {

    private val secureRandom = SecureRandom()
    private val envelopeJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /**
     * Compresses [innerJson] with GZIP and encrypts it inside a portable v2 AES-256-GCM envelope.
     */
    fun encodeEncryptedV2(innerJson: String): String {
        val salt = ByteArray(SALT_LENGTH_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_LENGTH_BYTES).also(secureRandom::nextBytes)
        val compressed = gzipCompress(innerJson.toByteArray(StandardCharsets.UTF_8))

        val aesKey = deriveBackupAesKey(salt)
        val encrypted = try {
            Cipher.getInstance(CIPHER_TRANSFORMATION).run {
                init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                updateAAD(ENVELOPE_AAD_BYTES)
                doFinal(compressed)
            }
        } finally {
            aesKey.encoded?.fill(0)
        }

        val b64 = Base64.getEncoder()
        val envelope = EncryptedBackupEnvelope(
            salt = b64.encodeToString(salt),
            iv = b64.encodeToString(iv),
            payload = b64.encodeToString(encrypted),
        )
        return envelopeJson.encodeToString(envelope)
    }

    /**
     * Auto-detects encrypted v2 envelopes vs legacy plaintext v1/v0 JSON and returns the inner JSON.
     *
     * @throws BackupFormatException if the file is empty, malformed, unsupported, or tampered with.
     */
    fun decodeBackupPayload(rawText: String): DecodedBackupPayload {
        val normalized = rawText.removePrefix("\uFEFF").trim()
        if (normalized.isEmpty()) {
            throw BackupFormatException(BackupErrorKind.EMPTY_FILE, "Backup file is empty")
        }

        val rootElement = runCatching { envelopeJson.parseToJsonElement(normalized) }
            .getOrElse { err ->
                throw BackupFormatException(BackupErrorKind.INVALID_FORMAT, "Invalid backup JSON format", err)
            }
        val rootObj = rootElement as? JsonObject
            ?: throw BackupFormatException(BackupErrorKind.INVALID_FORMAT, "Backup root must be a JSON object")

        val formatTag = rootObj["format"]?.jsonPrimitive?.contentOrNull
        if (formatTag != ENVELOPE_FORMAT_ID) {
            return DecodedBackupPayload.LegacyPlaintext(normalized)
        }

        val envelope = runCatching {
            envelopeJson.decodeFromJsonElement(EncryptedBackupEnvelope.serializer(), rootObj)
        }.getOrElse { err ->
            throw BackupFormatException(
                BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED,
                "Malformed encrypted backup header",
                err,
            )
        }

        if (envelope.version != ENVELOPE_VERSION) {
            throw BackupFormatException(
                BackupErrorKind.UNSUPPORTED_VERSION,
                "Unsupported encrypted backup version: ${envelope.version}",
            )
        }
        if (envelope.alg != CIPHER_ALG_LABEL) {
            throw BackupFormatException(
                BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED,
                "Unsupported cipher algorithm: ${envelope.alg}",
            )
        }

        val salt = decodeBase64Strict(envelope.salt, "salt")
        val iv = decodeBase64Strict(envelope.iv, "iv")
        val cipherBytes = decodeBase64Strict(envelope.payload, "payload")
        if (salt.size != SALT_LENGTH_BYTES || iv.size != IV_LENGTH_BYTES || cipherBytes.size <= 16) {
            throw BackupFormatException(
                BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED,
                "Invalid encrypted payload dimensions",
            )
        }

        val aesKey = deriveBackupAesKey(salt)
        val decryptedBytes = try {
            Cipher.getInstance(CIPHER_TRANSFORMATION).run {
                init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                updateAAD(ENVELOPE_AAD_BYTES)
                doFinal(cipherBytes)
            }
        } catch (err: GeneralSecurityException) {
            throw BackupFormatException(
                BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED,
                "Failed to verify or decrypt backup payload",
                err,
            )
        } finally {
            aesKey.encoded?.fill(0)
        }

        val plainBytes = when (envelope.comp) {
            COMPRESSION_GZIP -> gzipDecompressBounded(decryptedBytes)
            COMPRESSION_NONE -> decryptedBytes
            else -> throw BackupFormatException(
                BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED,
                "Unsupported compression mode: ${envelope.comp}",
            )
        }
        val innerJson = String(plainBytes, StandardCharsets.UTF_8)
        val innerObj = runCatching { envelopeJson.parseToJsonElement(innerJson) as? JsonObject }.getOrNull()
            ?: throw BackupFormatException(
                BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED,
                "Decrypted backup payload is not a valid JSON object",
            )
        check(innerObj.isNotEmpty()) { "Decrypted backup payload is empty" }
        return DecodedBackupPayload.EncryptedV2(innerJson)
    }

    fun encodeWebDavAccounts(accounts: List<BackupWebDavAccount>): String =
        envelopeJson.encodeToString(accounts)

    fun decodeWebDavAccounts(rawJson: String): List<BackupWebDavAccount> =
        runCatching { envelopeJson.decodeFromString<List<BackupWebDavAccount>>(rawJson) }
            .getOrDefault(emptyList())

    // ═══ Private Crypto & Compression Helpers ═══

    private fun decodeBase64Strict(encoded: String, fieldName: String): ByteArray {
        return runCatching { Base64.getDecoder().decode(encoded) }.getOrElse { err ->
            throw BackupFormatException(
                BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED,
                "Invalid Base64 encoding in $fieldName",
                err,
            )
        }
    }

    private fun deriveBackupAesKey(salt: ByteArray): SecretKeySpec {
        val master = assembleMasterSecret()
        return try {
            val prkMac = Mac.getInstance(HMAC_SHA256_ALG).apply {
                init(SecretKeySpec(salt, HMAC_SHA256_ALG))
            }
            val prk = prkMac.doFinal(master)
            val expandMac = Mac.getInstance(HMAC_SHA256_ALG).apply {
                init(SecretKeySpec(prk, HMAC_SHA256_ALG))
            }
            expandMac.update(ENVELOPE_AAD_BYTES)
            expandMac.update(0x01.toByte())
            val okm = expandMac.doFinal()
            SecretKeySpec(okm.copyOf(AES_KEY_LENGTH_BYTES), "AES").also {
                prk.fill(0)
                okm.fill(0)
            }
        } finally {
            master.fill(0)
        }
    }

    private fun assembleMasterSecret(): ByteArray {
        val out = ByteArray(AES_KEY_LENGTH_BYTES)
        for (i in 0 until AES_KEY_LENGTH_BYTES) {
            val mixed = (SECRET_SEGMENT_A[i] xor SECRET_SEGMENT_B[i]) xor ((i * 37 + 0x5A) and 0xFF)
            out[i] = (((mixed shl 3) or (mixed ushr 5)) and 0xFF).toByte()
        }
        return out
    }

    private fun gzipCompress(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(maxOf(256, input.size / 3))
        GZIPOutputStream(out).use { gz -> gz.write(input) }
        return out.toByteArray()
    }

    private fun gzipDecompressBounded(compressed: ByteArray): ByteArray {
        return runCatching {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { gz ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(GZIP_BUFFER_BYTES)
                var total = 0
                while (true) {
                    val read = gz.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_DECOMPRESSED_BYTES) {
                        throw BackupFormatException(
                            BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED,
                            "Backup payload exceeds maximum allowed size",
                        )
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        }.getOrElse { err ->
            if (err is BackupFormatException) throw err
            throw BackupFormatException(
                BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED,
                "Failed to decompress encrypted backup payload",
                err,
            )
        }
    }
}
