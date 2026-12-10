package com.quandot.musicplayer.core.network.webdav

import androidx.media3.common.C
import com.quandot.musicplayer.core.database.scanner.AudioMetadataParser
import com.quandot.musicplayer.core.database.scanner.RandomAccessByteSource
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavConnectionResult
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.WebDavErrorKind
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavRangeAndStreamTest {

    @Test
    fun parseContentRangeTotalLength_parsesValidAndWildcardHeaders() {
        assertEquals(104857600L, WebDavDataSource.parseContentRangeTotalLength("bytes 0-65535/104857600"))
        assertEquals(512L, WebDavDataSource.parseContentRangeTotalLength("BYTES 128-511/512"))
        assertEquals(C.LENGTH_UNSET.toLong(), WebDavDataSource.parseContentRangeTotalLength("bytes 0-100/*"))
        assertEquals(C.LENGTH_UNSET.toLong(), WebDavDataSource.parseContentRangeTotalLength(null))
        assertEquals(C.LENGTH_UNSET.toLong(), WebDavDataSource.parseContentRangeTotalLength("invalid"))
    }

    @Test
    fun rangeStreamSession_returnsExactRemainingAndDrainsSmallForwardSeekWithoutReconnect() {
        val payload = ByteArray(256 * 1024) { (it and 0xFF).toByte() }
        val server = MockWebServer()
        server.dispatcher = rangeDispatcher(payload)
        server.start()
        try {
            val client = OkHttpClient()
            val url = server.url("/hires.flac").toString()
            val auth = Credentials.basic("alice", "secret", Charsets.UTF_8)
            val session = WebDavRangeStreamSession()

            // 1. Open from byte 0 -> must return exact total length from Content-Range
            val len0 = session.open(url, 0L, C.LENGTH_UNSET.toLong(), client, auth)
            assertEquals(payload.size.toLong(), len0)

            val firstChunk = ByteArray(1024)
            assertEquals(1024, session.read(firstChunk, 0, 1024))
            assertArrayEquals(payload.copyOfRange(0, 1024), firstChunk)
            assertEquals(1, server.requestCount)

            // 2. Small forward seek (+16 KB <= 64 KB) must drain active stream without a 2nd HTTP request
            val lenSeekSmall = session.open(url, 17 * 1024L, C.LENGTH_UNSET.toLong(), client, auth)
            assertEquals(payload.size - 17 * 1024L, lenSeekSmall)
            val afterSmallSeek = ByteArray(512)
            assertEquals(512, session.read(afterSmallSeek, 0, 512))
            assertArrayEquals(payload.copyOfRange(17 * 1024, 17 * 1024 + 512), afterSmallSeek)
            assertEquals(1, server.requestCount)

            // 3. Large forward seek (> 64 KB) must issue a new Range request
            val targetOffset = 150 * 1024L
            val lenSeekLarge = session.open(url, targetOffset, C.LENGTH_UNSET.toLong(), client, auth)
            assertEquals(payload.size - targetOffset, lenSeekLarge)
            val afterLargeSeek = ByteArray(512)
            assertEquals(512, session.read(afterLargeSeek, 0, 512))
            assertArrayEquals(payload.copyOfRange(targetOffset.toInt(), targetOffset.toInt() + 512), afterLargeSeek)
            assertEquals(2, server.requestCount)

            session.close()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun crossOriginRedirect_stripsAuthorizationHeader() {
        val originServer = MockWebServer()
        val cdnServer = MockWebServer()
        originServer.start()
        cdnServer.start()
        try {
            val cdnPayload = "OK_CDN_AUDIO_DATA".toByteArray()
            cdnServer.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-${cdnPayload.size - 1}/${cdnPayload.size}")
                    .setBody(Buffer().write(cdnPayload))
            )
            originServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", cdnServer.url("/presigned/track.flac?token=abc").toString())
            )

            val client = WebDavHttpClientFactory.getInstance().buildTransientClient(
                allowSelfSignedSsl = false,
                timeoutSeconds = 10
            )
            val auth = Credentials.basic("user", "super-secret-password", Charsets.UTF_8)
            val session = WebDavRangeStreamSession()

            val len = session.open(originServer.url("/dav/track.flac").toString(), 0L, C.LENGTH_UNSET.toLong(), client, auth)
            assertEquals(cdnPayload.size.toLong(), len)
            session.close()

            val reqOrigin = originServer.takeRequest()
            val reqCdn = cdnServer.takeRequest()
            assertEquals(auth, reqOrigin.getHeader("Authorization"))
            assertNull("Authorization must be stripped on cross-origin 302 redirect!", reqCdn.getHeader("Authorization"))
        } finally {
            originServer.shutdown()
            cdnServer.shutdown()
        }
    }

    @Test
    fun testConnection_reportsSuccessUnauthorizedAndNotFound() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(207).setBody("<D:multistatus xmlns:D=\"DAV:\"/>"))
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().setResponseCode(404))

            val client = WebDavClient()
            val account = WebDavAccount(
                id = "",
                alias = "Test",
                serverUrl = server.url("/").toString().trimEnd('/'),
                basePath = "/Music",
                username = "alice"
            )

            val ok = client.testConnection(account, "pass")
            assertTrue(ok is WebDavConnectionResult.Success)

            val unauth = client.testConnection(account, "wrong")
            assertTrue(unauth is WebDavConnectionResult.Failure && unauth.kind == WebDavErrorKind.UNAUTHORIZED)

            val notFound = client.testConnection(account, "pass")
            assertTrue(notFound is WebDavConnectionResult.Failure && notFound.kind == WebDavErrorKind.NOT_FOUND)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun httpRangeByteSource_extractsFlac24Bit192kHzMetadataWithoutDownloadingFullFile() {
        val flacBytes = buildSyntheticFlac24Bit192kHz(totalSizeBytes = 2 * 1024 * 1024)
        val server = MockWebServer()
        server.dispatcher = rangeDispatcher(flacBytes)
        server.start()
        try {
            val byteSource = HttpRangeByteSource(
                client = OkHttpClient(),
                url = server.url("/hi-res.flac").toString(),
                authHeader = Credentials.basic("alice", "secret", Charsets.UTF_8),
                knownSize = flacBytes.size.toLong()
            )
            val meta = AudioMetadataParser.parseByteSource(byteSource, "flac")!!

            assertEquals("FLAC", meta.codec)
            assertEquals(192_000, meta.sampleRate)
            assertEquals(24, meta.bitDepth)
            assertEquals("Ánh Trăng", meta.title)
            assertEquals("Trịnh Công Sơn", meta.artist)
            assertEquals("Hi-Res Test", meta.album)
            assertTrue(
                "Expected bounded Range fetch (< 128 KB) on 2 MB file, got ${byteSource.totalNetworkBytesFetched}",
                byteSource.totalNetworkBytesFetched <= 128 * 1024L
            )
            assertFalse(byteSource.hasNetworkError)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun httpRangeByteSource_contiguousLargeReadUsesSingleRangeRequest() {
        val payload = ByteArray(512 * 1024) { ((it * 7) and 0xFF).toByte() }
        val server = MockWebServer()
        server.dispatcher = rangeDispatcher(payload)
        server.start()
        try {
            val byteSource = HttpRangeByteSource(
                client = OkHttpClient(),
                url = server.url("/large-cover.mp3").toString(),
                authHeader = null,
                knownSize = payload.size.toLong(),
                chunkSizeBytes = 64 * 1024,
                maxTotalFetchedBytes = 512L * 1024L,
            )

            val slice = byteSource.readBytes(offset = 128 * 1024L, length = 192 * 1024)
            assertNotNull(slice)
            assertArrayEquals(payload.copyOfRange(128 * 1024, (128 + 192) * 1024), slice)
            assertEquals(1, byteSource.rangeRequestCount)
            assertEquals(1, server.requestCount)
            assertFalse(byteSource.hasNetworkError)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun httpRangeByteSource_cachesRedirectStripsAuthAndFallsBackWhenPresignedExpires() {
        val originServer = MockWebServer()
        val cdnServer = MockWebServer()
        originServer.start()
        cdnServer.start()
        try {
            val payload = ByteArray(256 * 1024) { (it and 0xFF).toByte() }
            val auth = Credentials.basic("alice", "top-secret", Charsets.UTF_8)

            // 1st origin hit -> 302 to sig=1
            originServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", cdnServer.url("/cdn/track.flac?sig=1").toString())
            )
            // 2nd origin hit (after sig=1 expires with 403) -> 302 to sig=2
            originServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", cdnServer.url("/cdn/track.flac?sig=2").toString())
            )

            val sig1Hits = java.util.concurrent.atomic.AtomicInteger(0)
            cdnServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    assertNull("Cross-origin CDN request must strip Authorization!", request.getHeader("Authorization"))
                    if (request.path?.contains("sig=1") == true && sig1Hits.incrementAndGet() >= 2) {
                        return MockResponse().setResponseCode(403)
                    }
                    val match = Regex("""bytes=(\d+)-(\d*)""").find(request.getHeader("Range") ?: "")
                        ?: return MockResponse().setResponseCode(400)
                    val start = match.groupValues[1].toInt()
                    val end = match.groupValues[2].toInt().coerceAtMost(payload.size - 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                        .setBody(Buffer().write(payload.copyOfRange(start, end + 1)))
                }
            }

            val client = WebDavHttpClientFactory.getInstance().buildTransientClient(
                allowSelfSignedSsl = false,
                timeoutSeconds = 10,
            )
            val byteSource = HttpRangeByteSource(
                client = client,
                url = originServer.url("/dav/track.flac").toString(),
                authHeader = auth,
                knownSize = payload.size.toLong(),
                chunkSizeBytes = 64 * 1024,
                maxTotalFetchedBytes = 512L * 1024L,
            )

            // Read 1: hits origin (302 -> sig=1) + CDN (206)
            assertArrayEquals(payload.copyOfRange(0, 1024), byteSource.readBytes(0L, 1024))
            assertEquals(1, originServer.requestCount)
            assertEquals(1, cdnServer.requestCount)

            // Read 2 at cached redirect offset: hits CDN sig=1 directly (no origin call!), gets 206...
            // Wait: sig1Hits >= 2 returns 403 so fallback re-queries origin -> sig=2!
            assertArrayEquals(payload.copyOfRange(128 * 1024, 128 * 1024 + 512), byteSource.readBytes(128 * 1024L, 512))
            assertEquals(2, originServer.requestCount)
            assertEquals(3, cdnServer.requestCount)
            assertFalse(byteSource.hasNetworkError)
        } finally {
            originServer.shutdown()
            cdnServer.shutdown()
        }
    }

    @Test
    fun httpRangeByteSource_setsHasNetworkErrorOnServerFailure() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(503))
        server.start()
        try {
            val byteSource = HttpRangeByteSource(
                client = OkHttpClient(),
                url = server.url("/broken.flac").toString(),
                authHeader = null,
                knownSize = 65_536L,
            )
            assertNull(byteSource.readBytes(0L, 64))
            assertTrue(byteSource.hasNetworkError)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun audioMetadataParser_extractsEmbeddedArtFromMp4DirectMeta_AiffId3_AndOggVorbis() {
        val expectedArt = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)

        val mp4Source = inMemoryByteSource(buildSyntheticMp4DirectMetaCovr(expectedArt))
        assertArrayEquals(expectedArt, AudioMetadataParser.extractEmbeddedPicture(mp4Source, "m4a"))

        val aiffSource = inMemoryByteSource(buildSyntheticAiffWithId3Apic(expectedArt))
        assertArrayEquals(expectedArt, AudioMetadataParser.extractEmbeddedPicture(aiffSource, "aiff"))

        val oggSource = inMemoryByteSource(buildSyntheticOggWithVorbisPicture(expectedArt))
        assertArrayEquals(expectedArt, AudioMetadataParser.extractEmbeddedPicture(oggSource, "ogg"))
    }

    @Test
    fun webDavUrlUtils_selectBestCoverEntry_followsStandardCoverPriority() {
        val entries = listOf(
            WebDavEntry("folder.jpg", "/Album/folder.jpg", isDirectory = true, sizeBytes = 0, lastModifiedSec = 0),
            WebDavEntry("art.webp", "/Album/art.webp", isDirectory = false, sizeBytes = 1000, lastModifiedSec = 0, isCoverImage = true),
            WebDavEntry("album.jpg", "/Album/album.jpg", isDirectory = false, sizeBytes = 1000, lastModifiedSec = 0, isCoverImage = true),
            WebDavEntry("front.jpeg", "/Album/front.jpeg", isDirectory = false, sizeBytes = 1000, lastModifiedSec = 0, isCoverImage = true),
            WebDavEntry("folder.png", "/Album/folder.png", isDirectory = false, sizeBytes = 1000, lastModifiedSec = 0, isCoverImage = true),
            WebDavEntry("cover.jpg", "/Album/cover.jpg", isDirectory = false, sizeBytes = 1000, lastModifiedSec = 0, isCoverImage = true),
        )
        assertEquals("cover.jpg", WebDavUrlUtils.selectBestCoverEntry(entries)?.name)

        val withoutCover = entries.filterNot { it.name == "cover.jpg" }
        assertEquals("folder.png", WebDavUrlUtils.selectBestCoverEntry(withoutCover)?.name)

        val withoutFolder = withoutCover.filterNot { it.name == "folder.png" }
        assertEquals("front.jpeg", WebDavUrlUtils.selectBestCoverEntry(withoutFolder)?.name)
    }

    @Test
    fun webDavClient_listDirectory_recordsAndClearsFolderCoverCache_skippingGenericDirs() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(207).setBody(
                    buildMultiStatusXml("/Albums/Kid%20A/", listOf("01.flac", "folder.jpg", "cover.png"))
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(207).setBody(
                    buildMultiStatusXml("/Music/", listOf("01.flac", "cover.jpg"))
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(207).setBody(
                    buildMultiStatusXml("/Albums/NoCover/", listOf("01.flac"))
                )
            )

            val client = WebDavClient()
            val account = WebDavAccount(
                id = "acc_test",
                alias = "NAS",
                serverUrl = server.url("/").toString().trimEnd('/'),
                basePath = "/",
                username = "alice"
            )

            assertTrue(client.listDirectory(account, "pass", "/Albums/Kid A", forceRefresh = true).isSuccess)
            assertEquals("/Albums/Kid A/cover.png", client.getCachedFolderCoverPath("acc_test", "/Albums/Kid A"))

            assertTrue(client.listDirectory(account, "pass", "/Music", forceRefresh = true).isSuccess)
            assertEquals("", client.getCachedFolderCoverPath("acc_test", "/Music"))

            assertTrue(client.listDirectory(account, "pass", "/Albums/NoCover", forceRefresh = true).isSuccess)
            assertEquals("", client.getCachedFolderCoverPath("acc_test", "/Albums/NoCover"))

            client.invalidateDirectoryCache()
            assertNull(client.getCachedFolderCoverPath("acc_test", "/Albums/Kid A"))
        } finally {
            server.shutdown()
        }
    }

    private fun rangeDispatcher(payload: ByteArray): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val range = request.getHeader("Range") ?: ""
            val match = Regex("""bytes=(\d+)-(\d*)""").find(range)
            if (match == null) {
                return MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(payload))
            }
            val start = match.groupValues[1].toInt().coerceIn(0, payload.size - 1)
            val end = match.groupValues[2].toIntOrNull()?.coerceAtMost(payload.size - 1) ?: (payload.size - 1)
            if (start > end) {
                return MockResponse().setResponseCode(416)
            }
            val slice = payload.copyOfRange(start, end + 1)
            return MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes $start-$end/${payload.size}")
                .setBody(Buffer().write(slice))
        }
    }

    private fun inMemoryByteSource(data: ByteArray) = object : RandomAccessByteSource {
        override val size: Long = data.size.toLong()
        override fun readBytes(offset: Long, length: Int): ByteArray? {
            if (offset < 0L || offset >= data.size || length <= 0) return null
            val end = minOf(data.size.toLong(), offset + length).toInt()
            return data.copyOfRange(offset.toInt(), end)
        }
    }

    private fun buildSyntheticMp4DirectMetaCovr(art: ByteArray): ByteArray {
        val ftyp = mp4Box("ftyp", "M4A ".toByteArray(Charsets.US_ASCII) + ByteArray(4))
        val dataPayload = ByteArray(8 + art.size).also {
            System.arraycopy(art, 0, it, 8, art.size)
        }
        val dataBox = mp4Box("data", dataPayload)
        val covrBox = mp4Box("covr", dataBox)
        val ilstBox = mp4Box("ilst", covrBox)
        // Non-FullBox `meta` directly under `moov` containing `ilst` (edge case fixed in Stage 2)
        val metaBox = mp4Box("meta", ilstBox)
        val moovBox = mp4Box("moov", metaBox)
        return ftyp + moovBox
    }

    private fun mp4Box(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        return ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(total)
            put(type.toByteArray(Charsets.US_ASCII))
            put(payload)
        }.array()
    }

    private fun buildSyntheticAiffWithId3Apic(art: ByteArray): ByteArray {
        val commPayload = ByteArray(18)
        val commChunk = "COMM".toByteArray(Charsets.US_ASCII) + be32(commPayload.size) + commPayload
        val id3Payload = buildSyntheticId3v23Apic(art)
        val id3Padded = if ((id3Payload.size and 1) != 0) id3Payload + byteArrayOf(0) else id3Payload
        val id3Chunk = "ID3 ".toByteArray(Charsets.US_ASCII) + be32(id3Payload.size) + id3Padded
        val formBody = "AIFF".toByteArray(Charsets.US_ASCII) + commChunk + id3Chunk
        return "FORM".toByteArray(Charsets.US_ASCII) + be32(formBody.size) + formBody
    }

    private fun buildSyntheticId3v23Apic(art: ByteArray): ByteArray {
        val apicBody = ByteArrayOutputStream().apply {
            write(0) // ISO-8859-1 encoding
            write("image/jpeg\u0000".toByteArray(Charsets.ISO_8859_1))
            write(3) // front cover
            write(0) // empty description
            write(art)
        }.toByteArray()
        val apicFrame = "APIC".toByteArray(Charsets.US_ASCII) + be32(apicBody.size) + ByteArray(2) + apicBody
        val synchSize = byteArrayOf(
            ((apicFrame.size ushr 21) and 0x7F).toByte(),
            ((apicFrame.size ushr 14) and 0x7F).toByte(),
            ((apicFrame.size ushr 7) and 0x7F).toByte(),
            (apicFrame.size and 0x7F).toByte(),
        )
        return "ID3".toByteArray(Charsets.US_ASCII) + byteArrayOf(3, 0, 0) + synchSize + apicFrame
    }

    private fun buildSyntheticOggWithVorbisPicture(art: ByteArray): ByteArray {
        val flacPicture = ByteArrayOutputStream().apply {
            write(be32(3)) // Front Cover
            val mime = "image/jpeg".toByteArray(Charsets.US_ASCII)
            write(be32(mime.size))
            write(mime)
            write(be32(0)) // desc len
            write(ByteArray(16)) // dims/colors
            write(be32(art.size))
            write(art)
        }.toByteArray()
        val b64Comment = "METADATA_BLOCK_PICTURE=" + Base64.getEncoder().encodeToString(flacPicture)
        val b64Bytes = b64Comment.toByteArray(Charsets.UTF_8)

        val vorbisTagPacket = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x03))
            write("vorbis".toByteArray(Charsets.US_ASCII))
            val vendor = "PD".toByteArray(Charsets.US_ASCII)
            write(le32(vendor.size))
            write(vendor)
            write(le32(1))
            write(le32(b64Bytes.size))
            write(b64Bytes)
        }.toByteArray()

        // Single OggS page with 1 segment (< 255) carrying the Vorbis comment packet
        val segLen = vorbisTagPacket.size.coerceAtMost(254)
        return ByteArrayOutputStream().apply {
            write("OggS".toByteArray(Charsets.US_ASCII))
            write(ByteArray(22)) // version..page_checksum placeholder
            write(1) // page_segments
            write(segLen)
            write(vorbisTagPacket, 0, segLen)
        }.toByteArray()
    }

    private fun buildMultiStatusXml(dirHref: String, childNames: List<String>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?><D:multistatus xmlns:D=\"DAV:\">")
        sb.append("<D:response><D:href>").append(dirHref).append("</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>")
        for (name in childNames) {
            val encodedName = name.replace(" ", "%20")
            sb.append("<D:response><D:href>").append(dirHref).append(encodedName)
                .append("</D:href><D:propstat><D:prop><D:getcontentlength>1024</D:getcontentlength></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>")
        }
        sb.append("</D:multistatus>")
        return sb.toString()
    }

    private fun buildSyntheticFlac24Bit192kHz(totalSizeBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))

        // STREAMINFO (type 0, 34 bytes)
        out.write(byteArrayOf(0x00, 0x00, 0x00, 34))
        val streamInfo = ByteArray(34)
        // Pack sampleRate=192000 (20 bits), channels=2 (3 bits -> 1), bps=24 (5 bits -> 23), totalSamples=192000*180
        val totalSamples = 192_000L * 180L
        val packed = (192_000L shl 44) or (1L shl 41) or (23L shl 36) or totalSamples
        for (i in 0 until 8) {
            streamInfo[10 + i] = ((packed ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
        out.write(streamInfo)

        // VORBIS_COMMENT (type 4, last=true -> 0x84)
        val comments = listOf(
            "TITLE=Ánh Trăng",
            "ARTIST=Trịnh Công Sơn",
            "ALBUM=Hi-Res Test"
        )
        val vc = ByteArrayOutputStream()
        val vendor = "PlayDepth".toByteArray(Charsets.UTF_8)
        vc.write(le32(vendor.size))
        vc.write(vendor)
        vc.write(le32(comments.size))
        for (c in comments) {
            val bytes = c.toByteArray(Charsets.UTF_8)
            vc.write(le32(bytes.size))
            vc.write(bytes)
        }
        val vcBytes = vc.toByteArray()
        out.write(
            byteArrayOf(
                0x84.toByte(),
                ((vcBytes.size ushr 16) and 0xFF).toByte(),
                ((vcBytes.size ushr 8) and 0xFF).toByte(),
                (vcBytes.size and 0xFF).toByte()
            )
        )
        out.write(vcBytes)

        val padSize = (totalSizeBytes - out.size()).coerceAtLeast(0)
        if (padSize > 0) {
            out.write(ByteArray(padSize))
        }
        return out.toByteArray()
    }

    private fun be32(v: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array()

    private fun le32(v: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
}
