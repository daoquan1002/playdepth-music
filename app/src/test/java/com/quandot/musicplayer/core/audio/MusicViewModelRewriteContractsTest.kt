/** MusicViewModelRewriteContractsTest — Unit tests verifying bug fixes and pure contracts from the MusicViewModel rewrite. */
package com.quandot.musicplayer.core.audio

import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

import com.quandot.musicplayer.core.bluetooth.KEY_AUTO_MATCH_ENABLED
import com.quandot.musicplayer.core.bluetooth.KEY_AUTO_SWITCH_TO_LDAC
import com.quandot.musicplayer.core.bluetooth.KEY_BIT_DEPTH_POLICY
import com.quandot.musicplayer.core.bluetooth.KEY_BT_WARMUP_MS
import com.quandot.musicplayer.core.bluetooth.KEY_FORCE_STEREO
import com.quandot.musicplayer.core.bluetooth.KEY_KEEP_CONFIG_ENABLED
import com.quandot.musicplayer.core.bluetooth.KEY_MATCH_BIT_DEPTH
import com.quandot.musicplayer.core.bluetooth.KEY_MATCH_SAMPLE_RATE
import com.quandot.musicplayer.core.bluetooth.KEY_PREFERRED_LDAC_QUALITY
import com.quandot.musicplayer.core.common.BackupErrorKind
import com.quandot.musicplayer.core.common.BackupFormatException
import com.quandot.musicplayer.core.database.resolveRestoredQueueStartIndex

import com.quandot.musicplayer.core.bluetooth.model.BitDepthMatchPolicy
import com.quandot.musicplayer.core.bluetooth.model.DEFAULT_BT_WARMUP_MS
import com.quandot.musicplayer.core.bluetooth.model.LdacAutoMatchSettings
import com.quandot.musicplayer.core.bluetooth.model.LdacQuality

// ═══ Contract & Bug-Fix Tests ═══
class MusicViewModelRewriteContractsTest {

    private data class FakeTrack(
        val id: Long,
        val instanceId: Long = 0L,
        val label: String = "",
    )

    @Test
    fun pendingControllerActionQueue_coalescesKeyedActionsToLatestTarget() {
        val queue = PendingControllerActionQueue<MutableList<String>>(maxCapacity = 4)
        queue.enqueueCoalesced("play") { it.add("play-A") }
        queue.enqueueCoalesced("seek") { it.add("seek-1000") }
        queue.enqueueCoalesced("play") { it.add("play-B") }
        queue.enqueueCoalesced("seek") { it.add("seek-5000") }
        queue.enqueue { it.add("toggle-repeat") }

        val log = mutableListOf<String>()
        queue.drainTo(log)

        assertEquals(listOf("play-B", "seek-5000", "toggle-repeat"), log)
        assertTrue(queue.isEmpty)
    }

    @Test
    fun resolveGenericLiveSessionQueues_preservesInstanceIdForExternalNonNumericMediaId() {
        val externalSnap = MediaItemSnapshot(
            mediaId = "external-doc-uri-01",
            title = "Voice Memo",
            contentUriStr = "content://downloads/public_downloads/77",
        )
        var nextId = 500L
        val (queue, _, active) = resolveGenericLiveSessionQueues(
            liveSnapshots = listOf(externalSnap),
            activeSnapshot = externalSnap,
            activeMediaIdx = 0,
            activeDurationMs = 12_000L,
            songMap = emptyMap(),
            fallbackSongs = emptyList(),
            existingOrigQueue = emptyList(),
            isServiceShuffled = false,
            idOf = FakeTrack::id,
            instanceIdOf = FakeTrack::instanceId,
            withInstanceId = { item, inst -> item.copy(instanceId = inst) },
            fromSnapshot = { snap, _ ->
                resolveReconstructedTrackFields(snap)?.let { f -> FakeTrack(id = f.id, instanceId = f.instanceId, label = f.title) }
            },
            allocateInstanceId = { parsed -> parsed ?: nextId++ },
        )

        assertEquals(1, queue.size)
        assertNotNull(active)
        assertEquals(queue[0].instanceId, active!!.instanceId)
        assertTrue(active.instanceId >= 500L)
    }

    @Test
    fun resolveVerifiedControllerIndex_rejectsDifferentSongIdEvenWhenInstanceIdCollides() {
        val timeline = listOf("20#5", "10#9", "10#5")
        val resolved = resolveVerifiedControllerIndex(
            targetMediaId = "10#5",
            preferredIndex = 0,
            itemCount = timeline.size,
            mediaIdAt = { timeline[it] },
        )
        assertEquals(2, resolved)

        val noMatch = resolveVerifiedControllerIndex(
            targetMediaId = "99#5",
            preferredIndex = 0,
            itemCount = timeline.size,
            mediaIdAt = { timeline[it] },
        )
        assertEquals(-1, noMatch)
    }

    @Test
    fun resolvePlayTargetIndexInQueue_matchesCopiedValueObjectAtAlignedSourceIndex() {
        val sourceList = listOf(
            FakeTrack(id = 10L, instanceId = 0L, label = "A"),
            FakeTrack(id = 20L, instanceId = 0L, label = "B"),
            FakeTrack(id = 10L, instanceId = 0L, label = "A-dup"),
        )
        val existingQueue = listOf(
            FakeTrack(id = 10L, instanceId = 1L, label = "A"),
            FakeTrack(id = 20L, instanceId = 2L, label = "B"),
            FakeTrack(id = 10L, instanceId = 3L, label = "A-dup"),
        )
        val copiedSecondDuplicate = sourceList[2].copy()
        val idx = resolvePlayTargetIndexInQueue(
            song = copiedSecondDuplicate,
            sourceList = sourceList,
            existingQueue = existingQueue,
            isShuffleEnabled = false,
            idOf = FakeTrack::id,
            instanceIdOf = FakeTrack::instanceId,
        )
        assertEquals(2, idx)
    }

    @Test
    fun normalizeBcp47LanguageTag_preservesScriptAndNumericRegions() {
        assertEquals("zh-Hans", normalizeBcp47LanguageTag("zh_hans"))
        assertEquals("zh-Hans-CN", normalizeBcp47LanguageTag("zh-hans-cn"))
        assertEquals("zh-Hant-TW", normalizeBcp47LanguageTag("ZH_HANT_tw"))
        assertEquals("es-419", normalizeBcp47LanguageTag("es-419"))
        assertEquals("vi", normalizeBcp47LanguageTag("  VI "))
        assertEquals("pt-BR", normalizeBcp47LanguageTag("pt_br"))
        assertEquals("", normalizeBcp47LanguageTag("x"))
        assertEquals("", normalizeBcp47LanguageTag("   "))
    }

    @Test
    fun lyricsValidationAndFiniteFloatGuards_rejectCorruptedValues() {
        assertEquals("large", normalizeLyricsFontSize("LARGE"))
        assertEquals(DEFAULT_LYRICS_FONT_SIZE, normalizeLyricsFontSize("giant-invalid"))
        assertEquals("center", normalizeLyricsAlignment("Center"))
        assertEquals(DEFAULT_LYRICS_ALIGNMENT, normalizeLyricsAlignment("justify"))

        assertNull(Double.NaN.finiteFloatOrNull())
        assertNull(Double.POSITIVE_INFINITY.finiteFloatOrNull())
        assertNull(Double.NEGATIVE_INFINITY.finiteFloatOrNull())
        assertEquals(0.5f, 0.5.finiteFloatOrNull())

        assertFalse(shouldAcceptAudioSpecsUpdate(incomingHasExoFormat = false, currentIsExact = true))
        assertTrue(shouldAcceptAudioSpecsUpdate(incomingHasExoFormat = true, currentIsExact = true))
        assertTrue(shouldAcceptAudioSpecsUpdate(incomingHasExoFormat = false, currentIsExact = false))
    }

    @Test
    fun webDavSyncRefCounter_isImmuneToConcurrentStartEndToctou() {
        val counter = WebDavSyncRefCounter()
        val pool = Executors.newFixedThreadPool(4)
        val latch = CountDownLatch(4)
        repeat(4) {
            pool.execute {
                try {
                    repeat(500) {
                        counter.markStarted("acc-1")
                        counter.markEnded("acc-1")
                    }
                } finally {
                    latch.countDown()
                }
            }
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertEquals(emptySet<String>(), counter.activeIds.value)

        counter.markStarted("acc-1")
        counter.markStarted("acc-1")
        counter.markEnded("acc-1")
        assertEquals(setOf("acc-1"), counter.activeIds.value)
        counter.markEnded("acc-1")
        assertEquals(emptySet<String>(), counter.activeIds.value)
    }

    @Test
    fun readBoundedUtf8Text_readsValidPayloadAndRejectsOversizedStreams() {
        val valid = "{\"version\":2}"
        assertEquals(valid, readBoundedUtf8Text(ByteArrayInputStream(valid.toByteArray()), maxBytes = 64))

        val oversized = ByteArray(128) { 'A'.code.toByte() }
        try {
            readBoundedUtf8Text(ByteArrayInputStream(oversized), maxBytes = 64)
            fail("Expected BackupFormatException for oversized backup stream")
        } catch (expected: BackupFormatException) {
            assertEquals(BackupErrorKind.INVALID_FORMAT, expected.kind)
        }
    }

    @Test
    fun clampSeekTargetMs_clampsNearTrackEndWithoutNegativeValues() {
        assertEquals(0L, clampSeekTargetMs(-500L, 10_000L))
        assertEquals(9_200L, clampSeekTargetMs(9_999L, 10_000L))
        assertEquals(1_500L, clampSeekTargetMs(2_000L, 1_500L))
    }

    @Test
    fun parseBluetoothBackupSettings_parsesAllFieldsAndSanitizesInvalidValues() {
        val values = mapOf<String, Any?>(
            KEY_AUTO_MATCH_ENABLED to true,
            KEY_MATCH_SAMPLE_RATE to false,
            KEY_MATCH_BIT_DEPTH to true,
            KEY_BIT_DEPTH_POLICY to "EXACT",
            KEY_PREFERRED_LDAC_QUALITY to "HIGH",
            KEY_FORCE_STEREO to false,
            KEY_BT_WARMUP_MS to 2000,
            KEY_KEEP_CONFIG_ENABLED to true,
            KEY_AUTO_SWITCH_TO_LDAC to true,
        )
        val (restored, hasAny) = parseBluetoothBackupSettings(
            hasKey = values::containsKey,
            getBool = { k, fb -> (values[k] as? Boolean) ?: fb },
            getInt = { k, fb -> (values[k] as? Int) ?: fb },
            getString = { k, fb -> (values[k] as? String) ?: fb },
        )
        assertTrue(hasAny)
        assertTrue(restored.autoMatchEnabled)
        assertFalse(restored.matchSampleRate)
        assertTrue(restored.matchBitDepth)
        assertEquals(BitDepthMatchPolicy.EXACT, restored.bitDepthPolicy)
        assertEquals(LdacQuality.HIGH, restored.preferredLdacQuality)
        assertFalse(restored.forceStereo)
        assertEquals(2000, restored.warmUpMs)
        assertTrue(restored.keepConfigEnabled)
        assertTrue(restored.autoSwitchToLdac)

        val invalidValues = mapOf<String, Any?>(
            KEY_BIT_DEPTH_POLICY to "MINIMUM_24_BIT",
            KEY_PREFERRED_LDAC_QUALITY to "UNKNOWN_QUALITY",
            KEY_BT_WARMUP_MS to 9999,
        )
        val (sanitized, sanitizedAny) = parseBluetoothBackupSettings(
            hasKey = invalidValues::containsKey,
            getBool = { k, fb -> (invalidValues[k] as? Boolean) ?: fb },
            getInt = { k, fb -> (invalidValues[k] as? Int) ?: fb },
            getString = { k, fb -> (invalidValues[k] as? String) ?: fb },
            base = LdacAutoMatchSettings(preferredLdacQuality = LdacQuality.MID),
        )
        assertTrue(sanitizedAny)
        assertEquals(BitDepthMatchPolicy.MINIMUM_32_BIT, sanitized.bitDepthPolicy)
        assertEquals(LdacQuality.MID, sanitized.preferredLdacQuality)
        assertEquals(DEFAULT_BT_WARMUP_MS, sanitized.warmUpMs)

        val empty = emptyMap<String, Any?>()
        val (_, emptyPresent) = parseBluetoothBackupSettings(
            hasKey = empty::containsKey,
            getBool = { _, fb -> fb },
            getInt = { _, fb -> fb },
            getString = { _, fb -> fb },
        )
        assertFalse(emptyPresent)
    }

    @Test
    fun resolveStrippedBackupDisplayName_stripsForcedSuffixesOnly() {
        assertEquals(
            "PlayDepth_Backup_20261229_143000.backup",
            resolveStrippedBackupDisplayName("PlayDepth_Backup_20261229_143000.backup.bin"),
        )
        assertEquals(
            "PlayDepth_Backup_20261229_143000.backup",
            resolveStrippedBackupDisplayName("PlayDepth_Backup_20261229_143000.backup.json"),
        )
        assertNull(resolveStrippedBackupDisplayName("PlayDepth_Backup_20261229_143000.backup"))
        assertNull(resolveStrippedBackupDisplayName("legacy_backup.json"))
    }

    @Test
    fun resolveRestoredQueueStartIndex_prefersClosestMatchedSongIdThenClamps() {
        assertEquals(0, resolveRestoredQueueStartIndex(emptyList(), targetSongId = 10L, savedIndex = 3))
        assertEquals(4, resolveRestoredQueueStartIndex(listOf(1L, 5L, 9L, 8L, 5L), targetSongId = 5L, savedIndex = 3))
        assertEquals(1, resolveRestoredQueueStartIndex(listOf(1L, 5L, 9L, 5L), targetSongId = 5L, savedIndex = 0))
        assertEquals(2, resolveRestoredQueueStartIndex(listOf(1L, 2L, 3L), targetSongId = 99L, savedIndex = 10))
    }
}
