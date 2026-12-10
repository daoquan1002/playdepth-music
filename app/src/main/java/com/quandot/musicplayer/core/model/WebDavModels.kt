/**
 * WebDavModels — Domain models, error contracts, and deterministic negative ID helpers for WebDAV.
 *
 * @remarks
 * Credentials (passwords) are deliberately excluded from [WebDavAccount] and stored exclusively in
 * [com.quandot.musicplayer.data.webdav.WebDavCredentialVault]. WebDAV tracks always receive
 * deterministic negative `Song.id` values (`<= -2L`) hashed from their canonical `webdav://` URI so
 * they never collide with positive `MediaStore._ID`s or the `-1L` `PREF_LAST_SONG_ID` sentinel.
 *
 * @see com.quandot.musicplayer.data.webdav.WebDavAccountRepository
 * @see com.quandot.musicplayer.data.webdav.WebDavUrlUtils
 */
package com.quandot.musicplayer.core.model

// External SDK / Jetpack / third-party libraries
import android.net.Uri
import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

// ═══ Constants ═══
const val WEBDAV_URI_SCHEME = "webdav"
const val DEFAULT_WEBDAV_TIMEOUT_SEC = 15
val WEBDAV_TIMEOUT_OPTIONS_SEC = listOf(10, 15, 30, 60)

// ═══ Account & Directory Models ═══
@Serializable
@Immutable
data class WebDavAccount(
    val id: String,
    val alias: String,
    val serverUrl: String,
    val basePath: String = "/",
    val username: String = "",
    val allowSelfSignedSsl: Boolean = false,
    val timeoutSeconds: Int = DEFAULT_WEBDAV_TIMEOUT_SEC,
    val scanFolders: List<String> = emptyList(),
    val enabled: Boolean = true,
    val createdAt: Long = 0L,
    val lastSyncedAt: Long = 0L
)

@Immutable
data class WebDavEntry(
    val name: String,
    val remotePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedSec: Long,
    val contentType: String = "",
    val etag: String = "",
    val isAudio: Boolean = false,
    val isCoverImage: Boolean = false
)

// ═══ Connection & Browse State ═══
enum class WebDavErrorKind {
    UNAUTHORIZED,
    NOT_FOUND,
    METHOD_NOT_ALLOWED,
    SSL_ERROR,
    TIMEOUT,
    NETWORK_ERROR,
    INVALID_URL,
    PARSE_ERROR,
    SERVER_ERROR
}

sealed interface WebDavConnectionResult {
    data class Success(val statusCode: Int, val latencyMs: Long) : WebDavConnectionResult
    data class Failure(
        val kind: WebDavErrorKind,
        val statusCode: Int = 0,
        val detail: String = ""
    ) : WebDavConnectionResult
}

@Immutable
sealed interface WebDavBrowseState {
    data object Idle : WebDavBrowseState
    data object Loading : WebDavBrowseState
    data class Content(val entries: List<WebDavEntry>, val fromCache: Boolean) : WebDavBrowseState
    data class Error(val kind: WebDavErrorKind, val message: String) : WebDavBrowseState
}

// ═══ Identification & Deterministic ID Helpers ═══
fun isWebDavPath(path: String?): Boolean =
    path?.startsWith("$WEBDAV_URI_SCHEME://", ignoreCase = true) == true

fun isWebDavUri(uri: Uri?): Boolean =
    uri?.scheme?.equals(WEBDAV_URI_SCHEME, ignoreCase = true) == true

fun Song.isWebDav(): Boolean =
    isWebDavUri(contentUri) || isWebDavPath(path)

/**
 * Computes a deterministic strictly negative (`<= -2L`) 64-bit FNV-1a song ID from a canonical
 * `webdav://` URI so WebDAV tracks never collide with positive `MediaStore._ID`s, positive
 * direct-file synthetic IDs, `0L`, or the `-1L` `PREF_LAST_SONG_ID` sentinel.
 */
fun computeStableWebDavSongId(canonicalWebDavUri: String): Long {
    var hash = 0xcbf29ce484222325UL.toLong()
    for (ch in canonicalWebDavUri) {
        hash = (hash xor ch.code.toLong()) * 0x100000001b3L
    }
    val positive = (hash and 0x3FFF_FFFF_FFFF_FFFFL).coerceAtLeast(2L)
    return -positive
}
