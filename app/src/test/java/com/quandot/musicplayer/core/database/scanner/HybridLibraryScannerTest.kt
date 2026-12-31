/**
 * HybridLibraryScannerTest — JVM unit tests for incremental delta diffing, two-tier deduplication,
 * and single-open byte-level [AudioMetadataParser] container decoding.
 */
package com.quandot.musicplayer.core.database.scanner

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.artwork.computeSongArtworkKey
import com.quandot.musicplayer.core.artwork.isStandaloneTrackAlbum

// ═══ Unit Tests ═══
class HybridLibraryScannerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun mergeTwoTierCandidates_deduplicatesAndEnrichesMissingStats() {
        val tier1 = listOf(
            ScannedFileCandidate("/storage/emulated/0/Music/track1.flac", "/storage/emulated/0/Music/track1.flac", null, 101L, "track1.flac", 0L, 0L, 1000L, 5L, 240_000L, sourceTier = ScanSourceTier.MEDIA_STORE),
        )
        val tier2 = listOf(
            ScannedFileCandidate("/storage/emulated/0/Music/track1.flac", "/storage/emulated/0/Music/track1.flac", null, null, "track1.flac", 35_000_000L, 1700000100L, 1700000100L, 0L, 0L, sourceTier = ScanSourceTier.DIRECT_FILE),
            ScannedFileCandidate("/storage/emulated/0/Hidden/.nomedia_album/dsd.dsf", "/storage/emulated/0/Hidden/.nomedia_album/dsd.dsf", null, null, "dsd.dsf", 95_000_000L, 1700000200L, 1700000200L, 0L, 0L, sourceTier = ScanSourceTier.DIRECT_FILE),
        )
        val merged = mergeTwoTierCandidates(tier1, tier2)
        assertEquals(2, merged.size)
        val track1 = merged["/storage/emulated/0/Music/track1.flac"]!!
        assertEquals(101L, track1.mediaStoreId)
        assertEquals(35_000_000L, track1.fileSize)
        assertEquals(1700000100L, track1.dateModifiedSec)
        assertEquals(ScanSourceTier.MEDIA_STORE, track1.sourceTier)
        assertEquals(ScanSourceTier.DIRECT_FILE, merged["/storage/emulated/0/Hidden/.nomedia_album/dsd.dsf"]!!.sourceTier)
    }

    @Test
    fun classifyScanDelta_identifiesUnchangedNewModifiedAndDeleted() {
        val existing = mapOf(
            "/music/unchanged.flac" to fingerprint(1L, "/music/unchanged.flac", 1000L, 500L),
            "/music/modified.flac" to fingerprint(2L, "/music/modified.flac", 2000L, 600L),
            "/music/deleted.mp3" to fingerprint(3L, "/music/deleted.mp3", 3000L, 700L),
        )
        val merged = mapOf(
            "/music/unchanged.flac" to candidate("/music/unchanged.flac", 1L, 1000L, 500L),
            "/music/modified.flac" to candidate("/music/modified.flac", 2L, 2048L, 610L),
            "/music/new.dsf" to candidate("/music/new.dsf", null, 5000L, 800L),
        )
        val delta = classifyScanDelta(merged, existing, minDurationMs = 10_000L, forceFullMetadataRefresh = false)
        assertEquals(listOf("/music/unchanged.flac"), delta.unchangedKeys)
        assertEquals(2, delta.toProcess.size)
        assertTrue(delta.toProcess.any { (it.first.path == "/music/modified.flac") && (it.second?.id == 2L) })
        assertTrue(delta.toProcess.any { (it.first.path == "/music/new.dsf") && (it.second == null) })
        assertEquals(1, delta.deleted.size)
        assertEquals(3L, delta.deleted.first().id)
    }

    @Test
    fun isSupportedAudioName_acceptsAllAudiophileFormatsAndRejectsNonAudio() {
        listOf("song.mp3", "album.FLAC", "master.dsf", "sacd.DFF", "lossless.ape", "pack.wv", "hi_res.opus", "apple.alac", "studio.aiff", "track.m4a", "audio.wav")
            .forEach { assertTrue("Expected supported: $it", isSupportedAudioName(it)) }
        assertFalse(isSupportedAudioName("cover.jpg"))
        assertFalse(isSupportedAudioName(".nomedia"))
        assertFalse(isSupportedAudioName("notes.txt"))
        assertTrue(isSupportedLyricsName("track.ttml"))
        assertTrue(isSupportedLyricsName("track.lyricsfile.yaml"))
        assertTrue(isSupportedLyricsName("track.yml"))
        assertTrue(isSupportedLyricsName("track.lrc"))
        assertFalse(isSupportedLyricsName("track.flac"))
    }

    @Test
    fun parseFileDirect_decodesFlacHiResAndVietnameseVorbisComments() {
        val file = tempFolder.newFile("tiếng_việt.flac")
        file.writeBytes(
            buildSyntheticFlacBytes(
                sampleRate = 96_000,
                bitsPerSample = 24,
                totalSamples = 96_000L * 185L,
                comments = listOf(
                    "TITLE=Chiều Hôm Ấy", "ARTIST=Nghệ Sĩ Việt", "ALBUM=Tuyển Tập Hi-Res",
                    "ALBUMARTIST=Various Vietnamese Artists", "GENRE=Acoustic", "DATE=2024-05-12",
                    "TRACKNUMBER=03/12", "DISCNUMBER=2/2",
                ),
            ),
        )
        val meta = AudioMetadataParser.parseFileDirect(file)!!
        assertEquals("FLAC", meta.codec)
        assertEquals(96_000, meta.sampleRate)
        assertEquals(24, meta.bitDepth)
        assertEquals(185_000L, meta.durationMs)
        assertEquals("Chiều Hôm Ấy", meta.title)
        assertEquals("Nghệ Sĩ Việt", meta.artist)
        assertEquals("Tuyển Tập Hi-Res", meta.album)
        assertEquals("Various Vietnamese Artists", meta.albumArtist)
        assertEquals("Acoustic", meta.genre)
        assertEquals(2024, meta.year)
        assertEquals(3, meta.trackNumber)
        assertEquals(2, meta.discNumber)
    }

    @Test
    fun parseFileDirect_decodesDsfHiResAndTrailingId3v2() {
        val file = tempFolder.newFile("sacd_track.dsf")
        file.writeBytes(buildSyntheticDsfBytes(2_822_400, 2_822_400L * 60L, "Đêm Đông DSD", "Audiophile Ensemble"))
        val meta = AudioMetadataParser.parseFileDirect(file)!!
        assertEquals("DSD64", meta.codec)
        assertEquals(2_822_400, meta.sampleRate)
        assertEquals(1, meta.bitDepth)
        assertEquals(60_000L, meta.durationMs)
        assertEquals("Đêm Đông DSD", meta.title)
        assertEquals("Audiophile Ensemble", meta.artist)
    }

    @Test
    fun parseFileDirect_decodesWavPackWithApeV2Tags() {
        val file = tempFolder.newFile("master.wv")
        file.writeBytes(buildSyntheticWavPackBytes(13, 2, 96_000L * 45L, "WavPack Hi-Res", "Studio Master"))
        val meta = AudioMetadataParser.parseFileDirect(file)!!
        assertEquals("WV", meta.codec)
        assertEquals(96_000, meta.sampleRate)
        assertEquals(24, meta.bitDepth)
        assertEquals(45_000L, meta.durationMs)
        assertEquals("WavPack Hi-Res", meta.title)
        assertEquals("Studio Master", meta.albumArtist)
    }

    @Test
    fun parseFileDirect_handlesZeroByteAndCorruptedFilesSafely() {
        assertNull(AudioMetadataParser.parseFileDirect(tempFolder.newFile("empty.flac")))
        val corrupted = tempFolder.newFile("corrupted.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6)) }
        assertNull(AudioMetadataParser.parseFileDirect(corrupted))
    }

    @Test
    fun artworkKeyIsolation_separatesEmptyAndGenericAlbumTracksButDeduplicatesRealAlbums() {
        assertEquals(224, ArtResolutionBucket.THUMBNAIL.maxSizePx)
        assertEquals(512, ArtResolutionBucket.CARD.maxSizePx)
        assertEquals(1024, ArtResolutionBucket.HIGH_RES.maxSizePx)
        assertTrue(isStandaloneTrackAlbum("", "/storage/emulated/0/Download/a.mp3"))
        assertTrue(isStandaloneTrackAlbum("Album không tên", "/storage/emulated/0/Download/a.mp3"))
        assertTrue(isStandaloneTrackAlbum("Download", "/storage/emulated/0/Download/a.mp3"))

        val singleAKey = computeSongArtworkKey(1001L, 99L, "Album không tên", "Artist A", "/storage/emulated/0/Download/a.mp3")
        val singleBKey = computeSongArtworkKey(1002L, 99L, "Download", "Artist B", "/storage/emulated/0/Download/b.mp3")
        assertNotEquals(singleAKey, singleBKey)
        assertEquals("trk_1001", singleAKey)
        assertEquals("trk_1002", singleBKey)

        assertFalse(isStandaloneTrackAlbum("Random Access Memories", "/storage/emulated/0/Music/Daft Punk/01.flac"))
        val albumTrack1 = computeSongArtworkKey(2001L, 555L, "Random Access Memories", "Daft Punk", "/storage/emulated/0/Music/Daft Punk/01.flac")
        val albumTrack2 = computeSongArtworkKey(2002L, 555L, "Random Access Memories", "Daft Punk", "/storage/emulated/0/Music/Daft Punk/02.flac")
        assertEquals("alb_555", albumTrack1)
        assertEquals(albumTrack1, albumTrack2)
    }

    @Test
    fun parseFileDirect_flacJoinsMultiArtistAndExcludesEmbeddedArtFromBitrate() {
        val file = tempFolder.newFile("multi_artist_with_art.flac")
        file.writeBytes(
            buildSyntheticFlacBytesWithPicture(
                sampleRate = 44_100,
                bitsPerSample = 16,
                totalSamples = 44_100L * 10L,
                comments = listOf("TITLE=Duet Song", "ARTIST=Artist One", "ARTIST=Artist Two", "GENRE=Pop", "GENRE=Electronic"),
                fakePictureBytesSize = 500_000,
                fakeAudioPayloadSize = 125_000,
            ),
        )
        val meta = AudioMetadataParser.parseFileDirect(file)!!
        assertEquals("Artist One, Artist Two", meta.artist)
        assertEquals("Pop, Electronic", meta.genre)
        assertEquals(10_000L, meta.durationMs)
        assertTrue("Expected ~100 kbps bitrate, got ${meta.bitrate}", meta.bitrate in 95_000..110_000)
    }

    @Test
    fun parseFileDirect_decodesId3v24NonSynchsafeAndUtf16MultiValueAndValidatesMp3Sync() {
        val file = tempFolder.newFile("id3v24_utf16.mp3")
        val frames = ByteArrayOutputStream()
        val artistsUtf16 = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x01, 0xFF.toByte(), 0xFE.toByte()))
            write("Ca Sĩ A\u0000Ca Sĩ B".toByteArray(Charsets.UTF_16LE))
            while (size() < 256) write(0)
        }.toByteArray()
        frames.write("TPE1".toByteArray(Charsets.ISO_8859_1))
        frames.write(beInt(artistsUtf16.size))
        frames.write(byteArrayOf(0, 0))
        frames.write(artistsUtf16)

        val titlePayload = ByteArrayOutputStream().apply {
            write(0x01)
            write("Bài Hát Test".toByteArray(Charsets.UTF_16LE))
        }.toByteArray()
        frames.write("TIT2".toByteArray(Charsets.ISO_8859_1))
        frames.write(beInt(titlePayload.size))
        frames.write(byteArrayOf(0, 0))
        frames.write(titlePayload)

        val frameBytes = frames.toByteArray()
        val out = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.ISO_8859_1))
            write(byteArrayOf(4, 0, 0))
            write(byteArrayOf(((frameBytes.size ushr 21) and 0x7F).toByte(), ((frameBytes.size ushr 14) and 0x7F).toByte(), ((frameBytes.size ushr 7) and 0x7F).toByte(), (frameBytes.size and 0x7F).toByte()))
            write(frameBytes)
            write(byteArrayOf(0x00, 0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00, 0x11, 0x22))
            val validMp3Frame = ByteArray(417).apply {
                this[0] = 0xFF.toByte()
                this[1] = 0xFB.toByte()
                this[2] = 0x90.toByte()
            }
            write(validMp3Frame)
            write(validMp3Frame)
        }
        file.writeBytes(out.toByteArray())

        val meta = AudioMetadataParser.parseFileDirect(file)!!
        assertEquals("Ca Sĩ A, Ca Sĩ B", meta.artist)
        assertEquals("Bài Hát Test", meta.title)
        assertEquals("MP3", meta.codec)
        assertEquals(44_100, meta.sampleRate)
        assertEquals(128_000, meta.bitrate)
        assertTrue("MP3 without Xing/VBRI should mark durationEstimated=true", meta.durationEstimated)
    }

    @Test
    fun classifyScanDelta_reprocessesTrackWhenTimestampIsZero() {
        val key = "/storage/emulated/0/Music/track.flac"
        val existing = mapOf(
            key to SongFingerprint(
                100L, key, 42_000_000L, 0L, 0L, 180_000L, 10L, "Test Album", "Test Artist", "Test Artist",
                "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2Ftrack.flac",
                96_000, 24, 0, "FLAC",
            ),
        )
        val merged = mapOf(
            key to ScannedFileCandidate(key, key, null, null, "track.flac", 42_000_000L, 0L, 0L, 0L, 0L, sourceTier = ScanSourceTier.SAF_DOCUMENT),
        )
        val delta = classifyScanDelta(merged, existing, minDurationMs = 10_000L, forceFullMetadataRefresh = false)
        assertTrue(delta.unchangedKeys.isEmpty())
        assertEquals(1, delta.toProcess.size)
        assertTrue(delta.deleted.isEmpty())
    }

    // ═══ Test Fixtures ═══
    private fun fingerprint(id: Long, path: String, size: Long, mod: Long) = SongFingerprint(
        id, path, size, mod, 0L, 180_000L, 10L, "Album", "Artist", "Artist", "file://$path", 44100, 16, 1000000, "FLAC",
    )

    private fun candidate(path: String, id: Long?, size: Long, mod: Long) = ScannedFileCandidate(
        path, path, null, id, File(path).name, size, mod, mod, 0L, 180_000L,
    )

    private fun buildSyntheticFlacBytes(sampleRate: Int, bitsPerSample: Int, totalSamples: Long, comments: List<String>): ByteArray =
        buildSyntheticFlacBytesWithPicture(sampleRate, bitsPerSample, totalSamples, comments, fakePictureBytesSize = 0, fakeAudioPayloadSize = 0)

    private fun buildSyntheticFlacBytesWithPicture(
        sampleRate: Int,
        bitsPerSample: Int,
        totalSamples: Long,
        comments: List<String>,
        fakePictureBytesSize: Int,
        fakeAudioPayloadSize: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0x00, 0x00, 0x00, 34))
        val streamInfo = ByteArray(34)
        val packed = (sampleRate.toLong() shl 44) or (1L shl 41) or ((bitsPerSample - 1).toLong() shl 36) or (totalSamples and 0x0000000FFFFFFFFFL)
        for (i in 0..7) streamInfo[10 + i] = ((packed ushr (56 - (i * 8))) and 0xFFL).toByte()
        out.write(streamInfo)

        val vc = ByteArrayOutputStream()
        val vendor = "PlayDepthTest".toByteArray(Charsets.UTF_8)
        vc.write(leInt(vendor.size))
        vc.write(vendor)
        vc.write(leInt(comments.size))
        for (c in comments) {
            val bytes = c.toByteArray(Charsets.UTF_8)
            vc.write(leInt(bytes.size))
            vc.write(bytes)
        }
        val vcBytes = vc.toByteArray()
        val vcHeaderByte = if (fakePictureBytesSize > 0) 0x04 else 0x84.toByte().toInt()
        out.write(byteArrayOf(vcHeaderByte.toByte(), ((vcBytes.size ushr 16) and 0xFF).toByte(), ((vcBytes.size ushr 8) and 0xFF).toByte(), (vcBytes.size and 0xFF).toByte()))
        out.write(vcBytes)
        if (fakePictureBytesSize > 0) {
            out.write(byteArrayOf(0x86.toByte(), ((fakePictureBytesSize ushr 16) and 0xFF).toByte(), ((fakePictureBytesSize ushr 8) and 0xFF).toByte(), (fakePictureBytesSize and 0xFF).toByte()))
            out.write(ByteArray(fakePictureBytesSize))
        }
        if (fakeAudioPayloadSize > 0) out.write(ByteArray(fakeAudioPayloadSize))
        return out.toByteArray()
    }

    private fun buildSyntheticDsfBytes(sampleRate: Int, sampleCount: Long, title: String, artist: String): ByteArray {
        val id3 = buildSyntheticId3v23(title, artist)
        val metaOffset = 80L + 12L
        return ByteArrayOutputStream().apply {
            write("DSD ".toByteArray(Charsets.US_ASCII))
            write(leLong(28L))
            write(leLong(metaOffset + id3.size))
            write(leLong(metaOffset))
            write("fmt ".toByteArray(Charsets.US_ASCII))
            write(leLong(52L))
            write(leInt(1))
            write(leInt(0))
            write(leInt(2))
            write(leInt(2))
            write(leInt(sampleRate))
            write(leInt(1))
            write(leLong(sampleCount))
            write(leInt(4096))
            write(leInt(0))
            write("data".toByteArray(Charsets.US_ASCII))
            write(leLong(12L))
            write(id3)
        }.toByteArray()
    }

    private fun buildSyntheticId3v23(title: String, artist: String): ByteArray {
        val frames = ByteArrayOutputStream()
        fun addTextFrame(id: String, value: String) {
            val textBytes = value.toByteArray(Charsets.UTF_8)
            val payload = ByteArray(1 + textBytes.size).apply { this[0] = 3; System.arraycopy(textBytes, 0, this, 1, textBytes.size) }
            frames.write(id.toByteArray(Charsets.ISO_8859_1))
            frames.write(beInt(payload.size))
            frames.write(byteArrayOf(0, 0))
            frames.write(payload)
        }
        addTextFrame("TIT2", title)
        addTextFrame("TPE1", artist)
        val frameBytes = frames.toByteArray()
        val size = frameBytes.size
        return ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.ISO_8859_1))
            write(byteArrayOf(3, 0, 0))
            write(byteArrayOf(((size ushr 21) and 0x7F).toByte(), ((size ushr 14) and 0x7F).toByte(), ((size ushr 7) and 0x7F).toByte(), (size and 0x7F).toByte()))
            write(frameBytes)
        }.toByteArray()
    }

    private fun buildSyntheticWavPackBytes(sampleRateIdx: Int, bytesPerSampleMinus1: Int, totalSamples: Long, title: String, albumArtist: String): ByteArray {
        val items = ByteArrayOutputStream()
        fun addApeItem(key: String, value: String) {
            val valBytes = value.toByteArray(Charsets.UTF_8)
            items.write(leInt(valBytes.size))
            items.write(leInt(0))
            items.write(key.toByteArray(Charsets.US_ASCII))
            items.write(0)
            items.write(valBytes)
        }
        addApeItem("Title", title)
        addApeItem("Album Artist", albumArtist)
        val itemBytes = items.toByteArray()
        return ByteArrayOutputStream().apply {
            write("wvpk".toByteArray(Charsets.US_ASCII))
            write(leInt(24))
            write(byteArrayOf(0x07, 0x04))
            write(byteArrayOf(0, 0))
            write(leInt(totalSamples.toInt()))
            write(leInt(0))
            write(leInt(1024))
            write(leInt((bytesPerSampleMinus1 and 0x03) or ((sampleRateIdx and 0x0F) shl 23)))
            write(leInt(0))
            write(itemBytes)
            write("APETAGEX".toByteArray(Charsets.US_ASCII))
            write(leInt(2000))
            write(leInt(itemBytes.size + 32))
            write(leInt(2))
            write(leInt(0))
            write(ByteArray(8))
        }.toByteArray()
    }

    private fun leInt(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun beInt(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()
    private fun leLong(v: Long): ByteArray = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()
}
