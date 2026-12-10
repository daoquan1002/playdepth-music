package com.quandot.musicplayer.core.network.webdav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavXmlParserTest {

    @Test
    fun parseMultiStatus_supportsDPrefixNextcloudWithVietnameseAndSpecialChars() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/remote.php/dav/files/alice/Hi-Res%20Music/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/remote.php/dav/files/alice/Hi-Res%20Music/Nh%E1%BA%A1c%20Vi%E1%BB%87t%20%231%20%5B24bit-192kHz%5D/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                    <D:getlastmodified>Mon, 01 Dec 2025 10:00:00 GMT</D:getlastmodified>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/remote.php/dav/files/alice/Hi-Res%20Music/01.%20%C4%90%C3%AAm%20%C4%90%C3%B4ng%20%2B%20Acoustic%20%2525.flac</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>104857600</D:getcontentlength>
                    <D:getlastmodified>Tue, 02 Dec 2025 12:30:00 GMT</D:getlastmodified>
                    <D:getcontenttype>audio/flac</D:getcontenttype>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/remote.php/dav/files/alice/Hi-Res%20Music/Folder.PNG</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype/>
                    <D:getcontentlength>245760</D:getcontentlength>
                  </D:prop>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val entries = WebDavXmlParser.parseMultiStatus(
            xml = xml,
            serverBaseUrlPath = "/remote.php/dav/files/alice",
            requestedRemotePath = "/Hi-Res Music"
        )

        assertEquals(3, entries.size)
        // Directories sort first
        val dir = entries[0]
        assertTrue(dir.isDirectory)
        assertEquals("Nhạc Việt #1 [24bit-192kHz]", dir.name)
        assertEquals("/Hi-Res Music/Nhạc Việt #1 [24bit-192kHz]", dir.remotePath)

        val flac = entries[1]
        assertFalse(flac.isDirectory)
        assertTrue(flac.isAudio)
        assertFalse(flac.isCoverImage)
        assertEquals("01. Đêm Đông + Acoustic %25.flac", flac.name)
        assertEquals(104857600L, flac.sizeBytes)
        assertTrue(flac.lastModifiedSec > 0L)

        val cover = entries[2]
        assertFalse(cover.isDirectory)
        assertFalse(cover.isAudio)
        assertTrue(cover.isCoverImage)
        assertEquals("Folder.PNG", cover.name)
    }

    @Test
    fun parseMultiStatus_supportsDefaultNamespaceAndLowercasePrefix() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <multistatus xmlns="DAV:">
              <response>
                <href>/dav/</href>
                <propstat>
                  <prop><resourcetype><collection/></resourcetype></prop>
                  <status>HTTP/1.1 200 OK</status>
                </propstat>
              </response>
              <response>
                <href>https://nas.local:5006/dav/track.dsf</href>
                <propstat>
                  <prop>
                    <getcontentlength>256000000</getcontentlength>
                    <displayname>track.dsf</displayname>
                  </prop>
                  <status>HTTP/1.1 200 OK</status>
                </propstat>
              </response>
            </multistatus>
        """.trimIndent()

        val entries = WebDavXmlParser.parseMultiStatus(
            xml = xml,
            serverBaseUrlPath = "/dav",
            requestedRemotePath = "/"
        )

        assertEquals(1, entries.size)
        assertEquals("/track.dsf", entries[0].remotePath)
        assertEquals(256000000L, entries[0].sizeBytes)
        assertTrue(entries[0].isAudio)
    }
}
