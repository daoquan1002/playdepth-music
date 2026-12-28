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

import com.quandot.musicplayer.core.common.BackupErrorKind
import com.quandot.musicplayer.core.common.BackupFormatException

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
}
