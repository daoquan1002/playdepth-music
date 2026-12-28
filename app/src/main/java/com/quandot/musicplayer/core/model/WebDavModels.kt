/** WebDavModels — Domain models, error contracts, and deterministic negative ID helpers for WebDAV. */
package com.quandot.musicplayer.core.model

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
    val lastSyncedAt: Long = 0L,
    val pinnedCertSha256: String? = null,
    val pinnedCertHost: String? = null,
    val pinnedCertSubject: String? = null,
    val pinnedCertDerBase64: String? = null,
) {
    /**
     * Returns true when this account has a complete TOFU certificate pin matching [host].
     */
    fun hasValidSslPinForHost(host: String?): Boolean =
        allowSelfSignedSsl &&
            !pinnedCertSha256.isNullOrBlank() &&
            !pinnedCertDerBase64.isNullOrBlank() &&
            !host.isNullOrBlank() &&
            pinnedCertHost.equals(host, ignoreCase = true)

    /**
     * Returns true when HTTPS self-signed mode is enabled without a matching pinned certificate
     * for [currentHost], requiring explicit user TOFU confirmation before trusting the server.
     */
    fun needsSslCertConfirmation(currentHost: String?): Boolean =
        allowSelfSignedSsl &&
            serverUrl.startsWith("https://", ignoreCase = true) &&
            !hasValidSslPinForHost(currentHost)
}

@Immutable
data class WebDavServerCertificateInfo(
    val host: String,
    val sha256Fingerprint: String,
    val subject: String,
    val issuer: String,
    val validFromEpochMs: Long,
    val validUntilEpochMs: Long,
    val derBase64: String,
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
    data class UntrustedCertificate(
        val certificate: WebDavServerCertificateInfo,
        val detail: String = "",
    ) : WebDavConnectionResult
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
