/**
 * WebDavUrlUtils — Pure JVM URL/path normalization and RFC 3986 percent-encoding for WebDAV.
 *
 * @remarks
 * Kept free of `android.net.Uri` dependencies so all path encoding, Vietnamese UTF-8 handling,
 * literal `+` preservation, and `webdav://` URI round-tripping can be verified directly on JVM.
 *
 * @see com.quandot.musicplayer.model.WebDavAccount
 * @see WebDavXmlParser
 */
package com.quandot.musicplayer.core.network.webdav

// External SDK / Jetpack / third-party libraries
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.Locale

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.WEBDAV_URI_SCHEME
import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavEntry

// ═══ Constants ═══
private val HEX_DIGITS = "0123456789ABCDEF".toCharArray()
private val STANDARD_COVER_PRIORITY = listOf(
    "cover.jpg", "cover.jpeg", "cover.png", "cover.webp",
    "folder.jpg", "folder.jpeg", "folder.png", "folder.webp",
    "front.jpg", "front.jpeg", "front.png", "front.webp",
    "album.jpg", "album.jpeg", "album.png", "album.webp",
    "art.jpg", "art.jpeg", "art.png", "art.webp",
)
private val STANDARD_COVER_NAMES_LOWER = STANDARD_COVER_PRIORITY.toHashSet()

// ═══ Server & Remote Path Normalization ═══
object WebDavUrlUtils {

    /**
     * Validates and normalizes a user-entered WebDAV server URL (`http://` or `https://`),
     * stripping trailing slashes while preserving any base DAV subpath (e.g. `/remote.php/dav/files/user`).
     */
    fun normalizeServerUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return ""
        }
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return ""
        if (parsed.host.isNullOrBlank()) return ""
        return trimmed.trimEnd('/')
    }

    /**
     * Normalizes a remote WebDAV path relative to the server URL: converts backslashes, collapses
     * repeated slashes, resolves `.` and `..` segments safely, and ensures a leading `/`.
     */
    fun normalizeRemotePath(raw: String): String {
        val replaced = raw.trim().replace('\\', '/')
        if (replaced.isEmpty() || replaced == "/") return "/"
        val segments = ArrayList<String>()
        for (part in replaced.split('/')) {
            when {
                part.isEmpty() || part == "." -> continue
                part == ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments.add(part)
            }
        }
        return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
    }

    fun joinRemotePaths(base: String, child: String): String {
        val normBase = normalizeRemotePath(base)
        val cleanChild = child.trim().replace('\\', '/').trim('/')
        if (cleanChild.isEmpty()) return normBase
        val combined = if (normBase == "/") "/$cleanChild" else "$normBase/$cleanChild"
        return normalizeRemotePath(combined)
    }

    fun parentRemotePath(remotePath: String, rootBoundary: String = "/"): String? {
        val normPath = normalizeRemotePath(remotePath)
        val normRoot = normalizeRemotePath(rootBoundary)
        if (normPath == normRoot || normPath == "/") return null
        val parent = normPath.substringBeforeLast('/', "").ifEmpty { "/" }
        if (normRoot != "/" && !parent.startsWith(normRoot)) {
            return null
        }
        return parent
    }

    // ═══ RFC 3986 Segment Percent-Encoding / Decoding ═══

    /**
     * Percent-encodes each path segment using UTF-8 while preserving `/` separators.
     * Spaces encode as `%20` (never `+`), and literal `+`, `#`, `%`, `?`, `&`, `[`, `]`, and
     * Vietnamese diacritics are safely percent-encoded.
     */
    fun encodePathSegments(decodedPath: String): String {
        val norm = normalizeRemotePath(decodedPath)
        if (norm == "/") return "/"
        return norm.split('/').joinToString("/") { segment ->
            if (segment.isEmpty()) "" else encodeSegment(segment)
        }
    }

    /**
     * Percent-decodes a URI path using UTF-8 while preserving literal `+` characters.
     */
    fun decodePathSegments(encodedPath: String): String {
        if (encodedPath.isEmpty()) return "/"
        val decoded = decodePercentUtf8(encodedPath)
        return normalizeRemotePath(decoded)
    }

    private fun encodeSegment(segment: String): String {
        val bytes = segment.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            if (isUnreservedRfc3986(code)) {
                sb.append(code.toChar())
            } else {
                sb.append('%')
                sb.append(HEX_DIGITS[code ushr 4])
                sb.append(HEX_DIGITS[code and 0x0F])
            }
        }
        return sb.toString()
    }

    private fun decodePercentUtf8(input: String): String {
        if (!input.contains('%')) return input
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%' && i + 2 < input.length) {
                val hi = hexValue(input[i + 1])
                val lo = hexValue(input[i + 2])
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
            out.write(utf8, 0, utf8.size)
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun isUnreservedRfc3986(c: Int): Boolean =
        (c in 'A'.code..'Z'.code) ||
            (c in 'a'.code..'z'.code) ||
            (c in '0'.code..'9'.code) ||
            c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'A'..'F' -> c - 'A' + 10
        in 'a'..'f' -> c - 'a' + 10
        else -> -1
    }

    // ═══ Internal URI & HTTP URL Mapping ═══

    fun buildWebDavInternalUri(accountId: String, decodedRemotePath: String): String {
        val normPath = normalizeRemotePath(decodedRemotePath)
        val encoded = encodePathSegments(normPath)
        return "$WEBDAV_URI_SCHEME://$accountId$encoded"
    }

    fun buildWebDavDisplayPath(accountId: String, decodedRemotePath: String): String {
        val normPath = normalizeRemotePath(decodedRemotePath)
        return "$WEBDAV_URI_SCHEME://$accountId$normPath"
    }

    /**
     * Parses `webdav://<accountId>/<path>` (percent-encoded or decoded) into `(accountId, decodedRemotePath)`.
     */
    fun parseWebDavInternalUri(uriOrPath: String): Pair<String, String>? {
        val prefix = "$WEBDAV_URI_SCHEME://"
        if (!uriOrPath.startsWith(prefix, ignoreCase = true)) return null
        val rest = uriOrPath.substring(prefix.length)
        val slashIdx = rest.indexOf('/')
        val accountId = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
        if (accountId.isBlank()) return null
        val rawPath = if (slashIdx >= 0) rest.substring(slashIdx) else "/"
        val decodedPath = decodePathSegments(rawPath)
        return accountId to decodedPath
    }

    /**
     * Resolves the full HTTP(S) request URL for [decodedRemotePath] under [account.serverUrl].
     *
     * `account.serverUrl` may include a base DAV subpath (e.g. `https://nas.local/remote.php/dav/files/alice`),
     * and `decodedRemotePath` is always normalized relative to that server URL.
     */
    fun buildHttpUrl(account: WebDavAccount, decodedRemotePath: String): String {
        val base = normalizeServerUrl(account.serverUrl)
        if (base.isEmpty()) return ""
        val encoded = encodePathSegments(decodedRemotePath)
        return if (encoded == "/") "$base/" else "$base$encoded"
    }

    /**
     * Extracts the decoded path component of `serverUrl` (empty string if at domain root, or `/subpath`).
     */
    fun extractServerUrlPathPrefix(serverUrl: String): String {
        val normalized = normalizeServerUrl(serverUrl)
        if (normalized.isEmpty()) return ""
        val parsed = runCatching { URI(normalized) }.getOrNull() ?: return ""
        val rawPath = parsed.rawPath ?: ""
        val decoded = decodePathSegments(rawPath)
        return if (decoded == "/") "" else decoded
    }

    /**
     * Extracts the host name (for display or origin matching) from [serverUrl].
     */
    fun extractOriginHost(serverUrl: String): String? {
        val normalized = normalizeServerUrl(serverUrl)
        if (normalized.isEmpty()) return null
        return runCatching { URI(normalized).host }.getOrNull()
    }

    fun isStandardCoverImageName(fileName: String?): Boolean {
        if (fileName.isNullOrBlank()) return false
        return fileName.trim().lowercase(Locale.ROOT) in STANDARD_COVER_NAMES_LOWER
    }

    fun coverImagePriority(fileName: String?): Int {
        if (fileName.isNullOrBlank()) return Int.MAX_VALUE
        val idx = STANDARD_COVER_PRIORITY.indexOf(fileName.trim().lowercase(Locale.ROOT))
        return if (idx >= 0) idx else Int.MAX_VALUE
    }

    fun selectBestCoverEntry(entries: List<WebDavEntry>): WebDavEntry? =
        entries.asSequence()
            .filter { !it.isDirectory && it.isCoverImage }
            .minByOrNull { coverImagePriority(it.name) }
}
