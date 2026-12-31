/** AlbumArtRewriteTest — Comprehensive unit tests for rewritten [AlbumArtCache] parsers and [AlbumArtManager] contracts. */
package com.quandot.musicplayer.core.artwork

import android.content.ComponentCallbacks2
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

import com.quandot.musicplayer.core.designsystem.components.ViewportPrefetchState
import com.quandot.musicplayer.core.designsystem.components.computePrefetchIndices
import com.quandot.musicplayer.core.designsystem.components.shouldDispatchPrefetchBatch

// ═══ Constants ═══
private val SAMPLE_JPEG = byteArrayOf(
    0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
    0x00, 0x10, 'J'.code.toByte(), 'F'.code.toByte(),
    'I'.code.toByte(), 'F'.code.toByte(), 0x00, 0x01,
    0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
)

private val SAMPLE_PNG = byteArrayOf(
    0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
)

private val SAMPLE_WEBP = byteArrayOf(
    'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
    0x10, 0x00, 0x00, 0x00,
    'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(),
    'V'.code.toByte(), 'P'.code.toByte(), '8'.code.toByte(), ' '.code.toByte(),
)

// ═══ Unit Tests ═══

class AlbumArtRewriteTest {

    // ═══ FLAC Parser Tests ═══

    @Test
    fun parseFlacPicture_prefersFrontCoverOverBackCoverAndSkipsCorruptBlock() {
        val corruptBlock = ByteArray(40)
        val backCoverBlock = buildFlacPictureBlock(pictureType = 4, imageBytes = SAMPLE_PNG)
        val frontCoverBlock = buildFlacPictureBlock(pictureType = 3, imageBytes = SAMPLE_JPEG)

        val flac = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(Charsets.US_ASCII))
            writeFlacMetadataBlock(type = 6, isLast = false, payload = corruptBlock)
            writeFlacMetadataBlock(type = 6, isLast = false, payload = backCoverBlock)
            writeFlacMetadataBlock(type = 6, isLast = true, payload = frontCoverBlock)
        }.toByteArray()

        val outcome = parseFlacPictureResult(ByteArrayInputStream(flac))
        assertTrue(outcome.cleanEnd)
        assertArrayEquals(SAMPLE_JPEG, outcome.bytes)
    }

    @Test
    fun parseFlacPicture_confirmedNoArtWhenLastBlockHasNoPicture() {
        val flac = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(Charsets.US_ASCII))
            writeFlacMetadataBlock(type = 0, isLast = true, payload = ByteArray(34))
        }.toByteArray()

        val outcome = parseFlacPictureResult(ByteArrayInputStream(flac))
        assertTrue(outcome.cleanEnd)
        assertNull(outcome.bytes)
    }

    @Test
    fun parseFlacPictureBlock_rejectsOverflowingLengthsWithoutCrashing() {
        val malformed = ByteBuffer.allocate(40).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(3)
            putInt(Int.MAX_VALUE - 4)
            putInt(Int.MAX_VALUE - 4)
        }.array()
        assertNull(parseFlacPictureBlock(malformed))
    }

    // ═══ ID3v2 Parser Tests ═══

    @Test
    fun parseId3v2Picture_v23PrefersFrontCoverAndHandlesUnsynchronization() {
        val backFrame = buildId3v23ApicFrame(pictureType = 4, imageBytes = SAMPLE_PNG)
        val frontFrame = buildId3v23ApicFrame(pictureType = 3, imageBytes = SAMPLE_JPEG)
        val rawBody = backFrame + frontFrame
        val unsyncBody = applyUnsynchronization(rawBody)

        val tag = buildId3Tag(major = 3, flags = 0x80, body = unsyncBody)
        val outcome = parseId3v2PictureResult(ByteArrayInputStream(tag))
        assertTrue(outcome.cleanEnd)
        assertArrayEquals(SAMPLE_JPEG, outcome.bytes)
    }

    @Test
    fun parseId3v2Picture_v24HandlesItunesNonSynchsafeFrameSize() {
        val padding = ByteArray(250) { 0x22 }
        val bigJpeg = SAMPLE_JPEG + padding
        val payload = buildApicPayload(pictureType = 3, imageBytes = bigJpeg)
        val apicHeader = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
            put("APIC".toByteArray(Charsets.US_ASCII))
            putInt(payload.size)
            putShort(0)
        }.array()
        val trailingFrame = ByteBuffer.allocate(14).order(ByteOrder.BIG_ENDIAN).apply {
            put("TIT2".toByteArray(Charsets.US_ASCII))
            putInt(4)
            putShort(0)
            put("Test".toByteArray(Charsets.US_ASCII))
        }.array()
        val tag = buildId3Tag(major = 4, flags = 0, body = apicHeader + payload + trailingFrame)

        val extracted = parseId3v2Picture(ByteArrayInputStream(tag))
        assertArrayEquals(bigJpeg, extracted)
    }

    @Test
    fun parseId3v2Picture_v22PicAndWebpMagicFallbackWorkCleanly() {
        val picPayload = ByteArrayOutputStream().apply {
            write(0)
            write("WBP".toByteArray(Charsets.US_ASCII))
            write(3)
            write(byteArrayOf(0x41, 0x42))
            write(SAMPLE_WEBP)
        }.toByteArray()
        val frameHeader = ByteArray(6).apply {
            System.arraycopy("PIC".toByteArray(Charsets.US_ASCII), 0, this, 0, 3)
            this[3] = ((picPayload.size ushr 16) and 0xFF).toByte()
            this[4] = ((picPayload.size ushr 8) and 0xFF).toByte()
            this[5] = (picPayload.size and 0xFF).toByte()
        }
        val tag = buildId3Tag(major = 2, flags = 0, body = frameHeader + picPayload)

        val extracted = parseId3v2Picture(ByteArrayInputStream(tag))
        assertArrayEquals(SAMPLE_WEBP, extracted)
    }

    @Test
    fun parseId3v2Picture_rejectsOverflowingFrameSizeWithoutCrashing() {
        val frame = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN).apply {
            put("APIC".toByteArray(Charsets.US_ASCII))
            putInt(Int.MAX_VALUE)
            putShort(0)
            put(ByteArray(10))
        }.array()
        val tag = buildId3Tag(major = 3, flags = 0, body = frame)
        assertNull(parseId3v2Picture(ByteArrayInputStream(tag)))
    }

    // ═══ Ogg / Opus / Vorbis Parser Tests ═══

    @Test
    fun parseOggPicture_stopsAtPacketBoundaryWhenMultiPacketPageContinues() {
        val frontBlock = buildFlacPictureBlock(pictureType = 3, imageBytes = SAMPLE_JPEG)
        val b64Front = Base64.getEncoder().encodeToString(frontBlock)
        val opusTagsPacket = buildVorbisCommentPacket(
            prefix = "OpusTags".toByteArray(Charsets.US_ASCII),
            comments = listOf(
                "TITLE=Short",
                "METADATA_BLOCK_PICTURE=!!!not-valid-base64!!!",
                "METADATA_BLOCK_PICTURE=$b64Front",
            ),
        )
        val bosPage = buildOggPage(packets = listOf("OpusHead12345678901".toByteArray(Charsets.US_ASCII)))
        val setupContinuationStart = ByteArray(255) { 0x55 }
        val multiPacketPage = buildOggPage(
            packets = listOf(opusTagsPacket, setupContinuationStart),
            lastPacketIncomplete = true,
        )
        val garbageAudioPage = ByteArray(512) { 0x7F }

        val oggBytes = bosPage + multiPacketPage + garbageAudioPage
        val outcome = parseOggPictureResult(ByteArrayInputStream(oggBytes))
        assertTrue(outcome.cleanEnd)
        assertArrayEquals(SAMPLE_JPEG, outcome.bytes)
    }

    @Test
    fun parseVorbisCommentPicture_handlesShortCommentsAndOverflowingVendorLen() {
        val shortPacket = buildVorbisCommentPacket(
            prefix = byteArrayOf(0x03, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte()),
            comments = listOf("A=1", "METADATA_BLOCK_PICTURE=", "COVERART="),
        )
        assertNull(parseVorbisCommentPicture(shortPacket))

        val overflowPacket = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OpusTags".toByteArray(Charsets.US_ASCII))
            putInt(Int.MAX_VALUE - 2)
            putInt(1)
        }.array()
        assertNull(parseVorbisCommentPicture(overflowPacket))
    }

    // ═══ Seekable Containers (MP4, AIFF, WAV, DSF, DFF) ═══

    @Test
    fun parseMp4CoverPicture_extractsCovrAndGuardsLargeSizeOverflow() {
        val dataPayload = ByteArray(8) + SAMPLE_PNG
        val dataBox = buildMp4Box("data", dataPayload)
        val covrBox = buildMp4Box("covr", dataBox)
        val ilstBox = buildMp4Box("ilst", covrBox)
        val metaBox = buildMp4Box("meta", ByteArray(4) + ilstBox)
        val udtaBox = buildMp4Box("udta", metaBox)
        val moovBox = buildMp4Box("moov", udtaBox)
        val ftypBox = buildMp4Box("ftyp", "M4A \u0000\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1))

        withTempChannel(ftypBox + moovBox) { ch, size ->
            assertArrayEquals(SAMPLE_PNG, parseMp4CoverPicture(ch, size))
        }

        val badLargeBox = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(1)
            put("free".toByteArray(Charsets.ISO_8859_1))
            putLong(Long.MAX_VALUE)
            putLong(0L)
        }.array()
        withTempChannel(badLargeBox) { ch, size ->
            assertNull(parseMp4CoverPicture(ch, size))
        }
    }

    @Test
    fun parseIffDsfAndDffContainers_extractEmbeddedId3Cover() {
        val id3Tag = buildId3Tag(
            major = 3,
            flags = 0,
            body = buildId3v23ApicFrame(pictureType = 3, imageBytes = SAMPLE_JPEG),
        )

        val aiffBytes = ByteArrayOutputStream().apply {
            write("FORM".toByteArray(Charsets.US_ASCII))
            writeIntBE(4 + 8 + id3Tag.size)
            write("AIFF".toByteArray(Charsets.US_ASCII))
            write("ID3 ".toByteArray(Charsets.US_ASCII))
            writeIntBE(id3Tag.size)
            write(id3Tag)
        }.toByteArray()
        withTempChannel(aiffBytes) { ch, size ->
            assertArrayEquals(SAMPLE_JPEG, parseIffId3Picture(ch, size, bigEndian = true))
        }

        val wavBytes = ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.US_ASCII))
            writeIntLE(4 + 8 + id3Tag.size)
            write("WAVE".toByteArray(Charsets.US_ASCII))
            write("id3 ".toByteArray(Charsets.US_ASCII))
            writeIntLE(id3Tag.size)
            write(id3Tag)
        }.toByteArray()
        withTempChannel(wavBytes) { ch, size ->
            assertArrayEquals(SAMPLE_JPEG, parseIffId3Picture(ch, size, bigEndian = false))
        }

        val dsfBytes = ByteArrayOutputStream().apply {
            write("DSD ".toByteArray(Charsets.US_ASCII))
            writeLongLE(28L)
            writeLongLE(80L + id3Tag.size.toLong())
            writeLongLE(80L)
            write(ByteArray(52))
            write(id3Tag)
        }.toByteArray()
        withTempChannel(dsfBytes) { ch, size ->
            assertArrayEquals(SAMPLE_JPEG, parseDsfId3Picture(ch, size))
        }

        val dffBytes = ByteArrayOutputStream().apply {
            write("FRM8".toByteArray(Charsets.US_ASCII))
            writeLongBE(4L + 12L + id3Tag.size.toLong())
            write("DSD ".toByteArray(Charsets.US_ASCII))
            write("ID3 ".toByteArray(Charsets.US_ASCII))
            writeLongBE(id3Tag.size.toLong())
            write(id3Tag)
        }.toByteArray()
        withTempChannel(dffBytes) { ch, size ->
            assertArrayEquals(SAMPLE_JPEG, parseDffId3Picture(ch, size))
        }
    }

    // ═══ Folder Cover & Formatting Tests ═══

    @Test
    fun findFolderCoverFileStatic_prioritizesCoverCaseInsensitivelyAndSkipsGenericDirs() {
        val root = File.createTempFile("art_dir_test_", "").apply {
            delete()
            mkdirs()
        }
        try {
            val albumDir = File(root, "Discovery").apply { mkdirs() }
            val songFile = File(albumDir, "01.flac").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            File(albumDir, "art.png").writeBytes(SAMPLE_PNG)
            val upperCover = File(albumDir, "Cover.JPG").apply { writeBytes(SAMPLE_JPEG) }
            assertEquals(upperCover.name, findFolderCoverFileStatic(songFile.absolutePath)?.name)

            val genericDir = File(root, "Download").apply { mkdirs() }
            val downloadSong = File(genericDir, "track.mp3").apply { writeBytes(byteArrayOf(1)) }
            File(genericDir, "cover.jpg").writeBytes(SAMPLE_JPEG)
            assertNull(findFolderCoverFileStatic(downloadSong.absolutePath))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun formatCacheSizeStatic_formatsUnitsAccurately() {
        assertEquals("0 B", formatCacheSizeStatic(0L))
        assertEquals("0 B", formatCacheSizeStatic(-10L))
        assertEquals("512.0 B", formatCacheSizeStatic(512L))
        assertEquals("1.0 KB", formatCacheSizeStatic(1024L))
        assertEquals("1.5 MB", formatCacheSizeStatic((1.5 * 1024 * 1024).toLong()))
        assertEquals("2.0 GB", formatCacheSizeStatic(2L * 1024L * 1024L * 1024L))
    }

    // ═══ Concurrency, Epoch, Key & Trim Contract Tests ═══

    @Test
    fun singleFlightPool_deduplicatesConcurrentCallersAndHandlesExternalCancelWithoutKillingCaller() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val pool = SingleFlightPool<String, String?>()
            val executions = AtomicInteger(0)
            val gate = CompletableDeferred<Unit>()

            val jobs = List(5) {
                async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    pool.awaitOrCreate(key = "alb_1", scope = scope, onExternalCancel = null) {
                        executions.incrementAndGet()
                        gate.await()
                        "ok"
                    }
                }
            }
            gate.complete(Unit)
            val results = jobs.awaitAll()
            assertEquals(1, executions.get())
            assertTrue(results.all { it == "ok" })

            val started = CompletableDeferred<Unit>()
            val neverFinishes = CompletableDeferred<Unit>()
            val waiter = async(Dispatchers.Default) {
                pool.awaitOrCreate(key = "alb_2", scope = scope, onExternalCancel = "external_cancelled") {
                    started.complete(Unit)
                    neverFinishes.await()
                    "unreachable"
                }
            }
            started.await()
            pool.cancel("alb_2")
            assertEquals("external_cancelled", waiter.await())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun singleFlightPool_cancelsUnderlyingWorkOnlyWhenLastWaiterCancels() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val pool = SingleFlightPool<String, String>()
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val cancelledUnderlying = CompletableDeferred<Boolean>()

            val waiter1 = launch(Dispatchers.Default) {
                pool.awaitOrCreate(key = "k1", scope = scope, onExternalCancel = "ext") {
                    started.complete(Unit)
                    try {
                        gate.await()
                        "done"
                    } catch (ce: CancellationException) {
                        cancelledUnderlying.complete(true)
                        throw ce
                    }
                }
            }
            started.await()
            val waiter2 = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                pool.awaitOrCreate(key = "k1", scope = scope, onExternalCancel = "ext") {
                    "should_not_run"
                }
            }

            waiter1.cancel()
            assertFalse(cancelledUnderlying.isCompleted)
            gate.complete(Unit)
            assertEquals("done", waiter2.await())
            assertFalse(cancelledUnderlying.isCompleted)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun invalidationTracker_rejectsStaleWritesAfterKeyOrGlobalInvalidation() {
        val tracker = InvalidationTracker()
        val tokenA = tracker.captureToken("alb_1")
        val tokenB = tracker.captureToken("alb_2")
        assertTrue(tracker.isValid("alb_1", tokenA))
        assertTrue(tracker.isValid("alb_2", tokenB))

        tracker.invalidateKeys(listOf("alb_1"))
        assertFalse(tracker.isValid("alb_1", tokenA))
        assertTrue(tracker.isValid("alb_2", tokenB))

        val freshTokenA = tracker.captureToken("alb_1")
        assertTrue(tracker.isValid("alb_1", freshTokenA))

        tracker.invalidateAll()
        assertFalse(tracker.isValid("alb_1", freshTokenA))
        assertFalse(tracker.isValid("alb_2", tokenB))
    }

    @Test
    @Suppress("DEPRECATION")
    fun resolveTrimAction_evictsAllOnBackgroundForAndroid14To17Compliance() {
        assertEquals(TrimAction.NONE, resolveTrimAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertEquals(TrimAction.TRIM_HALF, resolveTrimAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertEquals(TrimAction.EVICT_ALL, resolveTrimAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertEquals(TrimAction.TRIM_UI_HIDDEN, resolveTrimAction(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertEquals(TrimAction.EVICT_ALL, resolveTrimAction(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertEquals(TrimAction.EVICT_ALL, resolveTrimAction(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
        assertEquals(TrimAction.EVICT_ALL, resolveTrimAction(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun keySanitizationAndInSampleSize_matchContracts() {
        assertEquals("alb_42", safeDiskKey("alb_42"))
        assertEquals("trk_h_abcdef0123456789", safeDiskKey("trk_h_abcdef0123456789"))
        val sanitized = safeDiskKey("../evil:path/name")
        assertFalse(sanitized.contains('/'))
        assertFalse(sanitized.contains('.'))
        assertFalse(sanitized.contains(':'))
        assertTrue(sanitized.startsWith("k_"))

        assertEquals(1, calculateInSampleSize(512, 512, 512))
        assertEquals(2, calculateInSampleSize(1024, 1024, 512))
        assertEquals(4, calculateInSampleSize(2048, 2048, 512))
        assertNotEquals(
            computeSongArtworkKey(1L, 10L, "", "Artist", "/storage/emulated/0/Download/a.mp3"),
            computeSongArtworkKey(2L, 10L, "", "Artist", "/storage/emulated/0/Download/b.mp3"),
        )
    }

    @Test
    fun partitionedL1Sizes_respectTotalBudgetAndUiHiddenRetainsThumbnails() {
        val totalKb = 64 * 1024
        val sizes = computePartitionedL1SizesKb(totalKb)
        assertEquals(totalKb, sizes.thumbKb + sizes.cardKb + sizes.hiResKb)
        assertTrue(sizes.thumbKb >= 16 * 1024)
        assertTrue(sizes.cardKb >= 24 * 1024)
        assertTrue(sizes.hiResKb >= 16 * 1024)

        val uiHidden = computeUiHiddenPartitionTargetsKb(sizes)
        assertEquals(0, uiHidden.hiResKb)
        assertEquals(sizes.cardKb / 4, uiHidden.cardKb)
        assertEquals(sizes.thumbKb / 2, uiHidden.thumbKb)
        val retainedKb = uiHidden.thumbKb + uiHidden.cardKb + uiHidden.hiResKb
        assertTrue(retainedKb <= (totalKb * 30) / 100)
    }

    @Test
    fun computePrefetchIndices_ordersClosestToViewportFirstAndRespectsOffset() {
        val forward = computePrefetchIndices(
            firstVisibleLayoutIdx = 4,
            lastVisibleLayoutIdx = 6,
            itemIndexOffset = 2,
            itemCount = 20,
            aheadCount = 3,
            behindCount = 1,
            scrollingForward = true,
        )
        assertEquals(listOf(2, 3, 4, 5, 6, 7, 1), forward)

        val backward = computePrefetchIndices(
            firstVisibleLayoutIdx = 5,
            lastVisibleLayoutIdx = 7,
            itemIndexOffset = 0,
            itemCount = 20,
            aheadCount = 3,
            behindCount = 1,
            scrollingForward = false,
        )
        assertEquals(listOf(7, 6, 5, 4, 3, 2, 8), backward)
    }

    @Test
    fun shouldDispatchPrefetchBatch_throttlesWithinStepButFiresOnDirectionFlipOrFlingSettle() {
        val state = ViewportPrefetchState()
        assertTrue(shouldDispatchPrefetchBatch(state, firstVisible = 0, isFastScrolling = false, stepThreshold = 4))
        assertFalse(shouldDispatchPrefetchBatch(state, firstVisible = 2, isFastScrolling = false, stepThreshold = 4))
        assertTrue(shouldDispatchPrefetchBatch(state, firstVisible = 4, isFastScrolling = false, stepThreshold = 4))
        assertTrue(shouldDispatchPrefetchBatch(state, firstVisible = 3, isFastScrolling = false, stepThreshold = 4))

        assertTrue(shouldDispatchPrefetchBatch(state, firstVisible = 10, isFastScrolling = true, stepThreshold = 4))
        assertTrue(shouldDispatchPrefetchBatch(state, firstVisible = 10, isFastScrolling = false, stepThreshold = 4))
    }

    // ═══ Binary Fixture Builders ═══

    private fun withTempChannel(data: ByteArray, block: (java.nio.channels.FileChannel, Long) -> Unit) {
        val tmp = File.createTempFile("art_bin_", ".bin")
        try {
            tmp.writeBytes(data)
            RandomAccessFile(tmp, "r").use { raf ->
                block(raf.channel, raf.length())
            }
        } finally {
            tmp.delete()
        }
    }

    private fun buildFlacPictureBlock(pictureType: Int, imageBytes: ByteArray): ByteArray {
        val mime = "image/jpeg".toByteArray(Charsets.US_ASCII)
        val desc = "cover".toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(32 + mime.size + desc.size + imageBytes.size)
            .order(ByteOrder.BIG_ENDIAN)
            .apply {
                putInt(pictureType)
                putInt(mime.size)
                put(mime)
                putInt(desc.size)
                put(desc)
                putInt(100)
                putInt(100)
                putInt(24)
                putInt(0)
                putInt(imageBytes.size)
                put(imageBytes)
            }.array()
    }

    private fun ByteArrayOutputStream.writeFlacMetadataBlock(type: Int, isLast: Boolean, payload: ByteArray) {
        val headerByte = (if (isLast) 0x80 else 0) or (type and 0x7F)
        write(headerByte)
        write((payload.size ushr 16) and 0xFF)
        write((payload.size ushr 8) and 0xFF)
        write(payload.size and 0xFF)
        write(payload)
    }

    private fun buildApicPayload(pictureType: Int, imageBytes: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            write(0)
            write("image/jpeg".toByteArray(Charsets.ISO_8859_1))
            write(0)
            write(pictureType)
            write(0)
            write(imageBytes)
        }.toByteArray()

    private fun buildId3v23ApicFrame(pictureType: Int, imageBytes: ByteArray): ByteArray {
        val payload = buildApicPayload(pictureType, imageBytes)
        val header = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
            put("APIC".toByteArray(Charsets.US_ASCII))
            putInt(payload.size)
            putShort(0)
        }.array()
        return header + payload
    }

    private fun buildId3Tag(major: Int, flags: Int, body: ByteArray): ByteArray {
        val size = body.size
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            major.toByte(), 0, flags.toByte(),
            ((size ushr 21) and 0x7F).toByte(),
            ((size ushr 14) and 0x7F).toByte(),
            ((size ushr 7) and 0x7F).toByte(),
            (size and 0x7F).toByte(),
        )
        return header + body
    }

    private fun applyUnsynchronization(src: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(src.size + 16)
        for (i in src.indices) {
            out.write(src[i].toInt() and 0xFF)
            if (src[i] == 0xFF.toByte() && i + 1 < src.size && ((src[i + 1].toInt() and 0xE0) == 0xE0 || src[i + 1] == 0.toByte())) {
                out.write(0x00)
            }
        }
        return out.toByteArray()
    }

    private fun buildVorbisCommentPacket(prefix: ByteArray, comments: List<String>): ByteArray =
        ByteArrayOutputStream().apply {
            write(prefix)
            val vendor = "PlayDepthTest".toByteArray(Charsets.UTF_8)
            writeIntLE(vendor.size)
            write(vendor)
            writeIntLE(comments.size)
            for (comment in comments) {
                val bytes = comment.toByteArray(Charsets.UTF_8)
                writeIntLE(bytes.size)
                write(bytes)
            }
        }.toByteArray()

    private fun buildOggPage(packets: List<ByteArray>, lastPacketIncomplete: Boolean = false): ByteArray {
        val segments = ArrayList<Byte>()
        val payload = ByteArrayOutputStream()
        for ((idx, pkt) in packets.withIndex()) {
            payload.write(pkt)
            var rem = pkt.size
            while (rem >= 255) {
                segments.add(255.toByte())
                rem -= 255
            }
            val isLast = idx == packets.lastIndex
            if (!(isLast && lastPacketIncomplete)) {
                segments.add(rem.toByte())
            }
        }
        val header = ByteArray(27).apply {
            System.arraycopy("OggS".toByteArray(Charsets.US_ASCII), 0, this, 0, 4)
            this[26] = segments.size.toByte()
        }
        val segBytes = ByteArray(segments.size) { segments[it] }
        return header + segBytes + payload.toByteArray()
    }

    private fun buildMp4Box(type: String, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(8 + payload.size)
            put(type.toByteArray(Charsets.ISO_8859_1))
            put(payload)
        }.array()

    private fun ByteArrayOutputStream.writeIntBE(value: Int) {
        write((value ushr 24) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 8) and 0xFF)
        write(value and 0xFF)
    }

    private fun ByteArrayOutputStream.writeIntLE(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeLongBE(value: Long) {
        write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(value).array())
    }

    private fun ByteArrayOutputStream.writeLongLE(value: Long) {
        write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array())
    }
}
