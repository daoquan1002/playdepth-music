package com.quandot.musicplayer.core.network.webdav

import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.computeStableWebDavSongId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavUrlUtilsTest {

    @Test
    fun encodeAndDecode_preservesVietnameseSpacesPlusAndSpecialCharacters() {
        val original = "/Nhạc Việt/01 - Đêm & Ngày + #1 [24-192] (100%).flac"
        val encoded = WebDavUrlUtils.encodePathSegments(original)

        assertTrue(encoded.contains("%20"))
        assertFalseContainsRawPlus(encoded)
        assertTrue(encoded.contains("%2B"))
        assertTrue(encoded.contains("%23"))
        assertTrue(encoded.contains("%25"))

        val decoded = WebDavUrlUtils.decodePathSegments(encoded)
        assertEquals(original, decoded)
    }

    private fun assertFalseContainsRawPlus(s: String) {
        assertTrue("Expected literal + to be percent-encoded: $s", !s.contains('+'))
    }

    @Test
    fun internalUriRoundTrip_andBuildHttpUrl() {
        val account = WebDavAccount(
            id = "acc-123",
            alias = "NAS",
            serverUrl = "https://nas.example.com:5006/dav/",
            basePath = "/Music"
        )
        val remotePath = "/Music/Sơn Tùng/Bài Hát #1.flac"
        val internalUri = WebDavUrlUtils.buildWebDavInternalUri(account.id, remotePath)
        val parsed = WebDavUrlUtils.parseWebDavInternalUri(internalUri)

        assertEquals("acc-123", parsed?.first)
        assertEquals(remotePath, parsed?.second)

        val httpUrl = WebDavUrlUtils.buildHttpUrl(account, remotePath)
        assertTrue(httpUrl.startsWith("https://nas.example.com:5006/dav/Music/"))
        assertTrue(httpUrl.endsWith(".flac"))
        assertTrue(!httpUrl.contains(' '))
    }

    @Test
    fun computeStableWebDavSongId_isDeterministicAndStrictlyNegative() {
        val uri1 = "webdav://acc1/Music/01.flac"
        val uri2 = "webdav://acc1/Music/02.flac"

        val id1a = computeStableWebDavSongId(uri1)
        val id1b = computeStableWebDavSongId(uri1)
        val id2 = computeStableWebDavSongId(uri2)

        assertEquals(id1a, id1b)
        assertNotEquals(id1a, id2)
        assertTrue("ID must be <= -2L to avoid 0L and -1L sentinel: $id1a", id1a <= -2L)
        assertTrue("ID must be <= -2L to avoid 0L and -1L sentinel: $id2", id2 <= -2L)
    }

    @Test
    fun parentRemotePath_enforcesSlashBoundary() {
        assertEquals(null, WebDavUrlUtils.parentRemotePath("/Music", "/Music"))
        assertEquals(null, WebDavUrlUtils.parentRemotePath("/Music2", "/Music"))
        assertEquals("/Music", WebDavUrlUtils.parentRemotePath("/Music/Jazz", "/Music"))
    }
}
