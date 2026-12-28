/** WebDavClient — WebDAV PROPFIND, connection testing, directory caching, and Range helpers. */
package com.quandot.musicplayer.core.network.webdav

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.security.cert.CertPathValidatorException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

import com.quandot.musicplayer.core.artwork.isGenericAlbumOrFolderName
import com.quandot.musicplayer.core.network.awaitCancellable
import com.quandot.musicplayer.core.network.readUtf8Bounded

import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavConnectionResult
import com.quandot.musicplayer.core.model.WebDavEntry
import com.quandot.musicplayer.core.model.WebDavErrorKind

// ═══ Constants ═══
private const val DIR_CACHE_MAX_ENTRIES = 64
private const val FOLDER_COVER_CACHE_MAX_ENTRIES = 4096
private const val DIR_CACHE_TTL_MS = 60_000L
private const val MAX_COVER_IMAGE_BYTES = 8 * 1024 * 1024
private const val MAX_PROPFIND_XML_BYTES = 8 * 1024 * 1024

private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
private val PROPFIND_TEST_BODY = """
    <?xml version="1.0" encoding="utf-8"?>
    <d:propfind xmlns:d="DAV:">
      <d:prop>
        <d:resourcetype/>
      </d:prop>
    </d:propfind>
""".trimIndent()

private val PROPFIND_LIST_BODY = """
    <?xml version="1.0" encoding="utf-8"?>
    <d:propfind xmlns:d="DAV:">
      <d:prop>
        <d:resourcetype/>
        <d:getcontentlength/>
        <d:getlastmodified/>
        <d:getcontenttype/>
        <d:getetag/>
        <d:displayname/>
      </d:prop>
    </d:propfind>
""".trimIndent()

// ═══ Exceptions & Cache Entry ═══
class WebDavHttpException(
    val kind: WebDavErrorKind,
    val statusCode: Int = 0,
    message: String
) : IOException(message)

private data class CachedDirListing(
    val entries: List<WebDavEntry>,
    val cachedAtElapsedMs: Long
)

// ═══ WebDAV Client ═══
class WebDavClient(
    private val clientFactory: WebDavHttpClientFactory = WebDavHttpClientFactory.getInstance()
) {
    private val dirCache = object : LinkedHashMap<String, CachedDirListing>(DIR_CACHE_MAX_ENTRIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDirListing>?): Boolean =
            size > DIR_CACHE_MAX_ENTRIES
    }
    private val folderCoverCache = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > FOLDER_COVER_CACHE_MAX_ENTRIES
    }

    private fun monotonicElapsedMs(): Long = System.nanoTime() / 1_000_000L

    suspend fun testConnection(
        account: WebDavAccount,
        password: String
    ): WebDavConnectionResult = withContext(Dispatchers.IO) {
        val url = WebDavUrlUtils.buildHttpUrl(account, account.basePath)
        if (url.isBlank()) {
            return@withContext WebDavConnectionResult.Failure(
                kind = WebDavErrorKind.INVALID_URL,
                detail = "Invalid server URL"
            )
        }
        val client = clientFactory.buildTransientClient(account)
        val authHeader = clientFactory.buildBasicAuthHeader(account.username, password)
        val request = Request.Builder()
            .url(url)
            .method("PROPFIND", PROPFIND_TEST_BODY.toRequestBody(XML_MEDIA_TYPE))
            .header("Depth", "0")
            .apply {
                if (authHeader != null) header("Authorization", authHeader)
            }
            .build()

        val startMs = monotonicElapsedMs()
        try {
            client.newCall(request).awaitCancellable().use { response ->
                val latency = (monotonicElapsedMs() - startMs).coerceAtLeast(1L)
                val code = response.code
                if (code == 207 || code == 200) {
                    WebDavConnectionResult.Success(statusCode = code, latencyMs = latency)
                } else {
                    WebDavConnectionResult.Failure(
                        kind = mapHttpStatusToErrorKind(code),
                        statusCode = code,
                        detail = "HTTP $code ${response.message}".trim()
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val kind = mapThrowableToErrorKind(t)
            val detail = t.message ?: t.javaClass.simpleName
            if (kind == WebDavErrorKind.SSL_ERROR &&
                account.allowSelfSignedSsl &&
                account.serverUrl.startsWith("https://", ignoreCase = true)
            ) {
                val certInfo = WebDavTlsPinning.probeUntrustedCertificate(
                    serverUrl = account.serverUrl,
                    timeoutSeconds = account.timeoutSeconds,
                )
                val alreadyMatchesPin = certInfo != null &&
                    account.hasValidSslPinForHost(certInfo.host) &&
                    WebDavTlsPinning.normalizeSha256Hex(account.pinnedCertSha256.orEmpty()) ==
                    WebDavTlsPinning.normalizeSha256Hex(certInfo.sha256Fingerprint)
                if (certInfo != null && !alreadyMatchesPin) {
                    return@withContext WebDavConnectionResult.UntrustedCertificate(
                        certificate = certInfo,
                        detail = detail,
                    )
                }
            }
            WebDavConnectionResult.Failure(
                kind = kind,
                detail = detail,
            )
        }
    }

    suspend fun listDirectory(
        account: WebDavAccount,
        password: String,
        remotePath: String,
        forceRefresh: Boolean = false
    ): Result<Pair<List<WebDavEntry>, Boolean>> = withContext(Dispatchers.IO) {
        val normPath = WebDavUrlUtils.normalizeRemotePath(remotePath)
        val cacheKey = "${account.id}|$normPath"

        if (!forceRefresh) {
            val cached = synchronized(dirCache) { dirCache[cacheKey] }
            if (cached != null && (monotonicElapsedMs() - cached.cachedAtElapsedMs) <= DIR_CACHE_TTL_MS) {
                return@withContext Result.success(cached.entries to true)
            }
        }

        val url = WebDavUrlUtils.buildHttpUrl(account, normPath)
        if (url.isBlank()) {
            return@withContext Result.failure(
                WebDavHttpException(WebDavErrorKind.INVALID_URL, message = "Invalid server URL")
            )
        }
        val client = clientFactory.getClient(account)
        val authHeader = clientFactory.buildBasicAuthHeader(account.username, password)
        val request = Request.Builder()
            .url(url)
            .method("PROPFIND", PROPFIND_LIST_BODY.toRequestBody(XML_MEDIA_TYPE))
            .header("Depth", "1")
            .apply {
                if (authHeader != null) header("Authorization", authHeader)
            }
            .build()

        try {
            client.newCall(request).awaitCancellable().use { response ->
                val code = response.code
                if (code != 207 && code != 200) {
                    return@withContext Result.failure(
                        WebDavHttpException(
                            kind = mapHttpStatusToErrorKind(code),
                            statusCode = code,
                            message = "HTTP $code ${response.message}".trim()
                        )
                    )
                }
                val xml = response.body?.readUtf8Bounded(MAX_PROPFIND_XML_BYTES).orEmpty()
                val basePrefix = WebDavUrlUtils.extractServerUrlPathPrefix(account.serverUrl)
                val entries = WebDavXmlParser.parseMultiStatus(
                    xml = xml,
                    serverBaseUrlPath = basePrefix,
                    requestedRemotePath = normPath
                )
                synchronized(dirCache) {
                    dirCache[cacheKey] = CachedDirListing(entries, monotonicElapsedMs())
                }
                recordDirectoryCover(account.id, normPath, entries)
                Result.success(entries to false)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(
                WebDavHttpException(
                    kind = mapThrowableToErrorKind(t),
                    message = t.message ?: t.javaClass.simpleName
                )
            )
        }
    }

    fun fetchBytesBlocking(
        account: WebDavAccount,
        password: String,
        remotePath: String,
        maxBytes: Int = MAX_COVER_IMAGE_BYTES
    ): ByteArray? {
        val url = WebDavUrlUtils.buildHttpUrl(account, remotePath)
        if (url.isBlank()) return null
        val client = clientFactory.getClient(account)
        val authHeader = clientFactory.buildBasicAuthHeader(account.username, password)
        val request = Request.Builder()
            .url(url)
            .get()
            .apply {
                if (authHeader != null) header("Authorization", authHeader)
            }
            .build()

        return runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body ?: return@use null
                val contentLength = body.contentLength()
                if (contentLength > maxBytes) return@use null
                body.byteStream().use { input ->
                    val buf = ByteArray(8192)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) return@use null
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                }
            }
        }.getOrNull()
    }

    /**
     * Returns the cached best sibling cover remote path for [remoteDir], `""` if [remoteDir] was
     * recently listed with no valid cover image, or `null` if unknown/evicted.
     */
    fun getCachedFolderCoverPath(accountId: String, remoteDir: String): String? {
        val normPath = WebDavUrlUtils.normalizeRemotePath(remoteDir)
        val cacheKey = "$accountId|$normPath"
        return synchronized(folderCoverCache) { folderCoverCache[cacheKey] }
    }

    private fun recordDirectoryCover(accountId: String, normPath: String, entries: List<WebDavEntry>) {
        val dirName = normPath.trimEnd('/').substringAfterLast('/', "").trim()
        val bestCoverPath = if (normPath != "/" && !isGenericAlbumOrFolderName(dirName)) {
            WebDavUrlUtils.selectBestCoverEntry(entries)?.remotePath.orEmpty()
        } else {
            ""
        }
        val cacheKey = "$accountId|$normPath"
        synchronized(folderCoverCache) {
            folderCoverCache[cacheKey] = bestCoverPath
        }
    }

    fun invalidateDirectoryCache(accountId: String? = null) {
        synchronized(dirCache) {
            if (accountId == null) {
                dirCache.clear()
            } else {
                val keysToRemove = dirCache.keys.filter { it.startsWith("$accountId|") }
                for (key in keysToRemove) {
                    dirCache.remove(key)
                }
            }
        }
        synchronized(folderCoverCache) {
            if (accountId == null) {
                folderCoverCache.clear()
            } else {
                val keysToRemove = folderCoverCache.keys.filter { it.startsWith("$accountId|") }
                for (key in keysToRemove) {
                    folderCoverCache.remove(key)
                }
            }
        }
    }

    companion object {
        val shared: WebDavClient by lazy { WebDavClient() }

        fun mapHttpStatusToErrorKind(statusCode: Int): WebDavErrorKind = when (statusCode) {
            401, 403 -> WebDavErrorKind.UNAUTHORIZED
            404 -> WebDavErrorKind.NOT_FOUND
            405 -> WebDavErrorKind.METHOD_NOT_ALLOWED
            in 500..599 -> WebDavErrorKind.SERVER_ERROR
            else -> WebDavErrorKind.NETWORK_ERROR
        }

        fun mapThrowableToErrorKind(t: Throwable): WebDavErrorKind {
            var cur: Throwable? = t
            while (cur != null) {
                when (cur) {
                    is SSLHandshakeException, is SSLException, is CertPathValidatorException -> {
                        return WebDavErrorKind.SSL_ERROR
                    }
                    is SocketTimeoutException, is InterruptedIOException -> {
                        return WebDavErrorKind.TIMEOUT
                    }
                }
                cur = cur.cause
            }
            return WebDavErrorKind.NETWORK_ERROR
        }
    }
}
