/** BackupEnvelopeCodecTest — Unit tests for encrypted v2 backup envelopes and legacy restore compatibility. */
package com.quandot.musicplayer.core.common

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
import com.quandot.musicplayer.core.model.AudiophileDspCodec
import com.quandot.musicplayer.core.model.AudiophileDspConfig
import com.quandot.musicplayer.core.model.DspDeviceProfiles
import com.quandot.musicplayer.core.model.DspOutputDevice
import com.quandot.musicplayer.core.model.DspPreset
import com.quandot.musicplayer.core.model.EqMode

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
                pinnedCertSha256 = "AA:BB:CC:DD",
                pinnedCertHost = "nas.private.local",
                pinnedCertSubject = "CN=nas.private.local",
                pinnedCertDerBase64 = "MIIB",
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

    @Test
    fun `encodeWebDavAccounts round-trips pinned SSL fields and handles legacy json`() {
        val withPin = BackupWebDavAccount(
            id = "p1",
            alias = "Pinned NAS",
            serverUrl = "https://nas.local:5006",
            allowSelfSignedSsl = true,
            pinnedCertSha256 = "11:22:33:44",
            pinnedCertHost = "nas.local",
            pinnedCertSubject = "CN=nas.local",
            pinnedCertDerBase64 = "DER_BASE64",
        )
        val roundTripped = BackupEnvelopeCodec.decodeWebDavAccounts(
            BackupEnvelopeCodec.encodeWebDavAccounts(listOf(withPin)),
        ).single()
        assertEquals("11:22:33:44", roundTripped.pinnedCertSha256)
        assertEquals("nas.local", roundTripped.pinnedCertHost)
        assertEquals("CN=nas.local", roundTripped.pinnedCertSubject)
        assertEquals("DER_BASE64", roundTripped.pinnedCertDerBase64)

        val legacyJson = """[{"id":"old","alias":"Old NAS","serverUrl":"https://old.local","allowSelfSignedSsl":true}]"""
        val legacyDecoded = BackupEnvelopeCodec.decodeWebDavAccounts(legacyJson).single()
        assertTrue(legacyDecoded.allowSelfSignedSsl)
        assertNull(legacyDecoded.pinnedCertSha256)
        assertNull(legacyDecoded.pinnedCertDerBase64)
    }

    @Test
    fun `encodeEncryptedV2 hides BYOK api keys and round-trips lyrics keys`() {
        val profileKey = "sk-live-profile-9876543210-secret"
        val legacyKey = "AIzaSySecretLegacyGeminiKey123"
        val keys = BackupLyricsByokKeys(
            profileKeys = mapOf("prof-1" to profileKey),
            providerKeys = mapOf("GEMINI" to legacyKey),
        )
        val encodedKeys = BackupEnvelopeCodec.encodeLyricsByokKeys(keys)
        val innerJson = """{"version":2,"lyricsByokKeys":$encodedKeys}"""

        val encrypted = BackupEnvelopeCodec.encodeEncryptedV2(innerJson)
        assertFalse("Encrypted output must not leak profile API key", encrypted.contains(profileKey))
        assertFalse("Encrypted output must not leak legacy provider API key", encrypted.contains(legacyKey))

        val decoded = BackupEnvelopeCodec.decodeBackupPayload(encrypted) as DecodedBackupPayload.EncryptedV2
        val parsedRoot = Json.parseToJsonElement(decoded.innerJson).jsonObject
        val restoredKeys = BackupEnvelopeCodec.decodeLyricsByokKeys(parsedRoot["lyricsByokKeys"].toString())
        assertEquals(profileKey, restoredKeys.profileKeys["prof-1"])
        assertEquals(legacyKey, restoredKeys.providerKeys["GEMINI"])
    }

    @Test
    fun `encodeEncryptedV2 round-trips equalizer device profiles and custom presets`() {
        val speakerCfg = AudiophileDspConfig(
            masterEnabled = true,
            activeEqMode = EqMode.GRAPHIC,
            graphicPreampDb = -2.5f,
        )
        val usbCfg = AudiophileDspConfig(
            masterEnabled = true,
            activeEqMode = EqMode.PARAMETRIC,
            parametricPreampDb = -4.0f,
            crossfeedEnabled = true,
        )
        val profiles = DspDeviceProfiles()
            .withConfig(DspOutputDevice.SPEAKER, speakerCfg)
            .withConfig(DspOutputDevice.USB_DAC, usbCfg)
        val customPreset = DspPreset(
            id = "custom-test-1",
            name = "Studio Warm",
            isBuiltIn = false,
            config = usbCfg,
            mode = EqMode.PARAMETRIC,
        )

        val profilesJson = AudiophileDspCodec.encodeDeviceProfilesString(profiles)
        val presetsJson = AudiophileDspCodec.encodePresetsString(listOf(customPreset))
        val innerJson = """
            {
              "version": 2,
              "settings": {
                "audiophile_dsp_device_profiles": $profilesJson,
                "audiophile_dsp_custom_presets": $presetsJson
              }
            }
        """.trimIndent()

        val encrypted = BackupEnvelopeCodec.encodeEncryptedV2(innerJson)
        val decoded = BackupEnvelopeCodec.decodeBackupPayload(encrypted) as DecodedBackupPayload.EncryptedV2
        val settingsObj = Json.parseToJsonElement(decoded.innerJson).jsonObject["settings"]!!.jsonObject

        val restoredProfiles = AudiophileDspCodec.decodeDeviceProfilesString(
            settingsObj["audiophile_dsp_device_profiles"].toString(),
        )
        val restoredPresets = AudiophileDspCodec.decodePresetsString(
            settingsObj["audiophile_dsp_custom_presets"].toString(),
        )

        assertTrue(restoredProfiles.configFor(DspOutputDevice.SPEAKER).masterEnabled)
        assertEquals(-2.5f, restoredProfiles.configFor(DspOutputDevice.SPEAKER).graphicPreampDb, 0.01f)
        assertTrue(restoredProfiles.configFor(DspOutputDevice.USB_DAC).crossfeedEnabled)
        assertEquals(-4.0f, restoredProfiles.configFor(DspOutputDevice.USB_DAC).parametricPreampDb, 0.01f)
        assertEquals(1, restoredPresets.size)
        assertEquals("Studio Warm", restoredPresets[0].name)
        assertEquals(EqMode.PARAMETRIC, restoredPresets[0].mode)
    }

    @Test
    fun `encodeEncryptedV2 round-trips bluetooth settings and playbackQueue`() {
        val innerJson = """
            {
              "version": 2,
              "settings": {
                "bt_ldac_auto_match_enabled": true,
                "bt_ldac_match_sample_rate": false,
                "bt_ldac_match_bit_depth": true,
                "bt_ldac_bit_depth_policy": "EXACT",
                "bt_ldac_preferred_quality": "HIGH",
                "bt_ldac_force_stereo": false,
                "bt_ldac_warmup_ms": 1500,
                "bt_keep_config_enabled": true,
                "bt_auto_switch_to_ldac": true
              },
              "playbackQueue": {
                "currentIndex": 1,
                "positionMs": 42500,
                "durationMs": 240000,
                "currentSong": {"songId": 102, "path": "/Music/TrackB.flac", "title": "Track B", "artist": "Artist"},
                "songs": [
                  {"songId": 101, "path": "/Music/TrackA.flac", "title": "Track A", "artist": "Artist"},
                  {"songId": 102, "path": "/Music/TrackB.flac", "title": "Track B", "artist": "Artist"}
                ]
              }
            }
        """.trimIndent()

        val encrypted = BackupEnvelopeCodec.encodeEncryptedV2(innerJson)
        val decoded = BackupEnvelopeCodec.decodeBackupPayload(encrypted) as DecodedBackupPayload.EncryptedV2
        val parsed = Json.parseToJsonElement(decoded.innerJson).jsonObject
        val settingsObj = parsed["settings"]!!.jsonObject
        val queueObj = parsed["playbackQueue"]!!.jsonObject

        assertEquals("HIGH", settingsObj["bt_ldac_preferred_quality"]!!.jsonPrimitive.content)
        assertEquals("42500", queueObj["positionMs"]!!.jsonPrimitive.content)
        assertEquals(innerJson, decoded.innerJson)
    }
}
