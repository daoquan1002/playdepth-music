/**
 * BackupEnvelopeCodecTest — Unit tests for encrypted v2 backup envelopes and legacy restore compatibility.
 *
 * @remarks
 * Verifies AES-256-GCM + HKDF-SHA256 + GZIP encryption round-trips, ciphertext non-determinism,
 * tamper detection, GZIP/format validation, WebDAV account credential serialization, and lossless
 * pass-through of legacy unencrypted v1 and pre-v1 JSON backups.
 *
 * @see BackupEnvelopeCodec
 */
package com.quandot.musicplayer.core.common

// External SDK / Jetpack / third-party libraries
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupEnvelopeCodecTest {

    @Test
    fun `encodeEncryptedV2 hides secrets and round-trips cleanly`() {
        val secretPassword = "S3cr3t!WebDav#Pass@2026"
        val secretUrl = "https://nas.private.local:8443/webdav"
        val accounts = listOf(
            BackupWebDavAccount(
                id = "acc-1",
                alias = "Home NAS",
                serverUrl = secretUrl,
                basePath = "/HiRes",
                username = "audiophile",
                password = secretPassword,
                allowSelfSignedSsl = true,
                timeoutSeconds = 30,
                scanFolders = listOf("/HiRes/FLAC", "/HiRes/DSD"),
                enabled = true,
                createdAt = 1700000000000L,
                lastSyncedAt = 1700001000000L,
            )
        )
        val innerJson = """
            {
              "version": 2,
              "createdAt": 1733500000000,
              "settings": {
                "theme_mode": "dark",
                "lyrics_providers_json": "[{\"id\":\"c1\",\"authHeader\":\"Bearer top-secret-token\"}]"
              },
              "webdav": {
                "cacheAutoClean": true,
                "cacheMaxMb": 2048,
                "accounts": ${BackupEnvelopeCodec.encodeWebDavAccounts(accounts)}
              },
              "wallpaper": {
                "dataBase64": "${"UklGRg==".repeat(64)}"
              },
              "libraryData": {
                "favorites": [{"title":"Nhạc Việt Hi-Res","artist":"Test"}],
                "playlists": [],
                "history": []
              }
            }
        """.trimIndent()

        val encrypted = BackupEnvelopeCodec.encodeEncryptedV2(innerJson)
        assertFalse("Encrypted output must not leak password", encrypted.contains(secretPassword))
        assertFalse("Encrypted output must not leak WebDAV URL", encrypted.contains(secretUrl))
        assertFalse("Encrypted output must not leak lyrics auth token", encrypted.contains("top-secret-token"))
        assertTrue(encrypted.contains("playdepth_encrypted_backup"))
        assertTrue(encrypted.contains("AES-256-GCM"))

        val decoded = BackupEnvelopeCodec.decodeBackupPayload(encrypted)
        assertTrue(decoded is DecodedBackupPayload.EncryptedV2)
        assertEquals(innerJson, (decoded as DecodedBackupPayload.EncryptedV2).innerJson)
    }

    @Test
    fun `encodeEncryptedV2 produces distinct salt iv and ciphertext per invocation`() {
        val sample = """{"version":2,"settings":{"amoled_mode":true}}"""
        val first = BackupEnvelopeCodec.encodeEncryptedV2(sample)
        val second = BackupEnvelopeCodec.encodeEncryptedV2(sample)

        assertNotEquals(first, second)
        val firstObj = Json.parseToJsonElement(first).jsonObject
        val secondObj = Json.parseToJsonElement(second).jsonObject
        assertNotEquals(firstObj["salt"], secondObj["salt"])
        assertNotEquals(firstObj["iv"], secondObj["iv"])
        assertNotEquals(firstObj["payload"], secondObj["payload"])
    }

    @Test
    fun `decodeBackupPayload detects tampered ciphertext and rejects cleanly`() {
        val encrypted = BackupEnvelopeCodec.encodeEncryptedV2("""{"version":2,"settings":{}}""")
        val envObj = Json.parseToJsonElement(encrypted).jsonObject.toMutableMap()
        val originalPayload = envObj["payload"]!!.jsonPrimitive.content
        val flippedChar = if (originalPayload[0] == 'A') 'B' else 'A'
        val tamperedPayload = flippedChar + originalPayload.substring(1)
        val tamperedJson = encrypted.replace(originalPayload, tamperedPayload)

        try {
            BackupEnvelopeCodec.decodeBackupPayload(tamperedJson)
            fail("Expected tampered payload to throw BackupFormatException")
        } catch (err: BackupFormatException) {
            assertEquals(BackupErrorKind.CORRUPTED_OR_INVALID_ENCRYPTED, err.kind)
        }
    }

    @Test
    fun `decodeBackupPayload rejects unsupported encrypted version`() {
        val encrypted = BackupEnvelopeCodec.encodeEncryptedV2("""{"version":2,"settings":{}}""")
        val futureVersion = encrypted.replace("\"version\": 2", "\"version\": 99")

        try {
            BackupEnvelopeCodec.decodeBackupPayload(futureVersion)
            fail("Expected unsupported version to throw BackupFormatException")
        } catch (err: BackupFormatException) {
            assertEquals(BackupErrorKind.UNSUPPORTED_VERSION, err.kind)
        }
    }

    @Test
    fun `decodeBackupPayload preserves legacy v1 unencrypted json including UTF-8 BOM`() {
        val legacyV1 = """
            {
              "version": 1,
              "createdAt": 1700000000000,
              "settings": {
                "theme_mode": "system",
                "usb_dac_direct_enabled": true
              },
              "libraryData": {
                "favorites": [],
                "playlists": [],
                "history": []
              }
            }
        """.trimIndent()

        val decoded = BackupEnvelopeCodec.decodeBackupPayload("\uFEFF  $legacyV1  ")
        assertTrue(decoded is DecodedBackupPayload.LegacyPlaintext)
        assertEquals(legacyV1, (decoded as DecodedBackupPayload.LegacyPlaintext).rawJson)
    }

    @Test
    fun `decodeBackupPayload preserves legacy pre-v1 library-only json`() {
        val legacyPreV1 = """{"favorites":[{"songId":42}],"playlists":[],"history":[]}"""
        val decoded = BackupEnvelopeCodec.decodeBackupPayload(legacyPreV1)
        assertTrue(decoded is DecodedBackupPayload.LegacyPlaintext)
        assertEquals(legacyPreV1, (decoded as DecodedBackupPayload.LegacyPlaintext).rawJson)
    }

    @Test
    fun `decodeBackupPayload rejects empty and non-json inputs`() {
        try {
            BackupEnvelopeCodec.decodeBackupPayload("   \n\t ")
            fail("Expected empty input error")
        } catch (err: BackupFormatException) {
            assertEquals(BackupErrorKind.EMPTY_FILE, err.kind)
        }

        try {
            BackupEnvelopeCodec.decodeBackupPayload("not a json backup")
            fail("Expected invalid format error")
        } catch (err: BackupFormatException) {
            assertEquals(BackupErrorKind.INVALID_FORMAT, err.kind)
        }
    }

    @Test
    fun `encodeWebDavAccounts and decodeWebDavAccounts preserve null empty and special passwords`() {
        val accounts = listOf(
            BackupWebDavAccount(
                id = "a1",
                alias = "NAS",
                serverUrl = "https://192.168.1.10:5006",
                username = "user1",
                password = "p@ss:word/123&*()",
                scanFolders = listOf("/Music"),
            ),
            BackupWebDavAccount(
                id = "a2",
                alias = "Public",
                serverUrl = "http://192.168.1.20",
                username = "",
                password = "",
            ),
            BackupWebDavAccount(
                id = "a3",
                alias = "NoVault",
                serverUrl = "https://cloud.example.com",
                username = "user3",
                password = null,
            ),
        )

        val encoded = BackupEnvelopeCodec.encodeWebDavAccounts(accounts)
        val decoded = BackupEnvelopeCodec.decodeWebDavAccounts(encoded)
        assertEquals(3, decoded.size)
        assertEquals("p@ss:word/123&*()", decoded[0].password)
        assertEquals("", decoded[1].password)
        assertNull(decoded[2].password)
    }
}
