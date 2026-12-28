/** WebDavDataSource — Media3 `DataSource` streaming Hi-Res WebDAV audio with Range 206 & read-ahead. */
package com.quandot.musicplayer.core.network.webdav

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

// ═══ Constants ═══
private const val READ_AHEAD_BUFFER_BYTES = 256 * 1024
private const val SMALL_FORWARD_SEEK_MAX_BYTES = 64 * 1024L
private const val MAX_NON_RANGE_SKIP_BYTES = 256 * 1024L
private const val DRAIN_SCRATCH_BYTES = 8 * 1024

// ═══ Pure-JVM Range Stream Session ═══
/**
 * Pure-JVM HTTP Range stream manager used by [WebDavDataSource] and testable directly with
 * `MockWebServer` without Android `Uri` framework stubs.
 */
@OptIn(UnstableApi::class)
internal class WebDavRangeStreamSession {
    @Volatile
    private var activeCall: Call? = null
    @Volatile
    private var closed: Boolean = false
    private var activeResponse: Response? = null
    private var activeStream: InputStream? = null
    private var activeUrl: String? = null
    private var streamPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var knownTotalSize: Long = C.LENGTH_UNSET.toLong()
    private val drainScratch = ByteArray(DRAIN_SCRATCH_BYTES)

    fun open(
        url: String,
        position: Long,
        length: Long,
        client: OkHttpClient,
        authHeader: String?,
        dataSpecForErrors: DataSpec? = null
    ): Long {
        if (position < 0L) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        closed = false

        val currentStream = activeStream
        if (currentStream != null &&
            activeUrl == url &&
            length == C.LENGTH_UNSET.toLong() &&
            position >= streamPosition &&
            (position - streamPosition) <= SMALL_FORWARD_SEEK_MAX_BYTES
        ) {
            val delta = position - streamPosition
            try {
                drainStreamBytes(currentStream, delta)
            } catch (io: IOException) {
                close()
                throw io
            }
            streamPosition = position
            bytesRemaining = if (knownTotalSize != C.LENGTH_UNSET.toLong() && knownTotalSize >= streamPosition) {
                knownTotalSize - streamPosition
            } else {
                C.LENGTH_UNSET.toLong()
            }
            return bytesRemaining
        }

        close()
        closed = false

        val requestBuilder = Request.Builder()
            .url(url)
            .get()
        if (authHeader != null) {
            requestBuilder.header("Authorization", authHeader)
        }

        val endInclusive = if (length != C.LENGTH_UNSET.toLong()) {
            position + length - 1L
        } else {
            null
        }
        val rangeHeader = if (endInclusive != null) {
            "bytes=$position-$endInclusive"
        } else {
            "bytes=$position-"
        }
        requestBuilder.header("Range", rangeHeader)

        val call = client.newCall(requestBuilder.build())
        activeCall = call
        val response = try {
            call.execute()
        } catch (io: IOException) {
            if (dataSpecForErrors != null) {
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    io,
                    dataSpecForErrors,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
            throw io
        } finally {
            if (activeCall === call) activeCall = null
        }

        if (closed) {
            response.close()
            throw IOException("Stream closed")
        }

        val code = response.code
        if (code == 416) {
            response.close()
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        if (code !in 200..299) {
            val headers = response.headers.toMultimap()
            val statusMessage = response.message
            response.close()
            if (dataSpecForErrors != null) {
                throw HttpDataSource.InvalidResponseCodeException(
                    code,
                    statusMessage,
                    null,
                    headers,
                    dataSpecForErrors,
                    ByteArray(0)
                )
            }
            throw IOException("HTTP $code $statusMessage")
        }

        val body = response.body ?: run {
            response.close()
            throw IOException("Empty WebDAV response body")
        }
        val rawStream = BufferedInputStream(body.byteStream(), READ_AHEAD_BUFFER_BYTES)
        val contentLength = body.contentLength()

        val resolvedRemaining: Long
        if (code == 206) {
            val totalFromRange = WebDavDataSource.parseContentRangeTotalLength(response.header("Content-Range"))
            if (totalFromRange > 0L) {
                knownTotalSize = totalFromRange
            }
            val rangeRemaining = if (totalFromRange > 0L && totalFromRange >= position) {
                totalFromRange - position
            } else {
                C.LENGTH_UNSET.toLong()
            }
            val serverAvailable = when {
                rangeRemaining != C.LENGTH_UNSET.toLong() && contentLength >= 0L -> minOf(rangeRemaining, contentLength)
                rangeRemaining != C.LENGTH_UNSET.toLong() -> rangeRemaining
                contentLength >= 0L -> contentLength
                else -> C.LENGTH_UNSET.toLong()
            }
            resolvedRemaining = when {
                length != C.LENGTH_UNSET.toLong() && serverAvailable != C.LENGTH_UNSET.toLong() -> {
                    minOf(length, serverAvailable)
                }
                length != C.LENGTH_UNSET.toLong() -> length
                else -> serverAvailable
            }
        } else {
            if (contentLength >= 0L) {
                knownTotalSize = contentLength
            }
            if (position > 0L) {
                if (position > MAX_NON_RANGE_SKIP_BYTES) {
                    response.close()
                    throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                }
                try {
                    drainStreamBytes(rawStream, position)
                } catch (io: IOException) {
                    response.close()
                    throw io
                }
            }
            val serverAvailable = if (contentLength >= 0L && contentLength >= position) {
                contentLength - position
            } else {
                C.LENGTH_UNSET.toLong()
            }
            resolvedRemaining = when {
                length != C.LENGTH_UNSET.toLong() && serverAvailable != C.LENGTH_UNSET.toLong() -> {
                    minOf(length, serverAvailable)
                }
                length != C.LENGTH_UNSET.toLong() -> length
                else -> serverAvailable
            }
        }

        activeResponse = response
        activeStream = rawStream
        activeUrl = url
        streamPosition = position
        bytesRemaining = resolvedRemaining
        return bytesRemaining
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val stream = activeStream ?: return C.RESULT_END_OF_INPUT

        val bytesToRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }

        val read = stream.read(buffer, offset, bytesToRead)
        if (read == -1) {
            return C.RESULT_END_OF_INPUT
        }
        streamPosition += read
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= read
        }
        return read
    }

    fun close() {
        closed = true
        activeCall?.cancel()
        activeCall = null
        runCatching { activeStream?.close() }
        runCatching { activeResponse?.close() }
        activeStream = null
        activeResponse = null
        activeUrl = null
        streamPosition = 0L
        bytesRemaining = 0L
        knownTotalSize = C.LENGTH_UNSET.toLong()
    }

    private fun drainStreamBytes(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            if (closed) {
                throw IOException("Stream closed")
            }
            val chunk = minOf(drainScratch.size.toLong(), remaining).toInt()
            val n = stream.read(drainScratch, 0, chunk)
            if (n <= 0) {
                throw EOFException("Unexpected EOF while skipping $bytesToSkip bytes")
            }
            remaining -= n
        }
    }
}

// ═══ Media3 DataSource Implementation ═══
@OptIn(UnstableApi::class)
class WebDavDataSource(
    private val accountRepository: WebDavAccountRepository?,
    private val clientFactory: WebDavHttpClientFactory = WebDavHttpClientFactory.getInstance(),
) : BaseDataSource(/* isNetwork = */ true) {

    private val streamSession = WebDavRangeStreamSession()
    private var openedUri: Uri? = null
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        if (dataSpec.position < 0L) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }

        val (targetUrl, client, authHeader) = resolveTarget(uri)
        transferInitializing(dataSpec)
        val remaining = streamSession.open(
            url = targetUrl,
            position = dataSpec.position,
            length = dataSpec.length,
            client = client,
            authHeader = authHeader,
            dataSpecForErrors = dataSpec
        )
        openedUri = uri
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val read = try {
            streamSession.read(buffer, offset, length)
        } catch (io: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                io,
                DataSpec(openedUri ?: Uri.EMPTY),
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }
        if (read > 0) {
            bytesTransferred(read)
        }
        return read
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        streamSession.close()
        openedUri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun resolveTarget(uri: Uri): Triple<String, OkHttpClient, String?> {
        val parsed = WebDavUrlUtils.parseWebDavInternalUri(uri.toString())
            ?: throw IOException("Invalid WebDAV URI: $uri")
        val (accountId, decodedPath) = parsed
        val repo = accountRepository ?: throw IOException("WebDavAccountRepository unavailable")
        val (account, password) = repo.getCredentials(accountId)
            ?: throw IOException("WebDAV account not found: $accountId")
        val httpUrl = WebDavUrlUtils.buildHttpUrl(account, decodedPath)
        if (httpUrl.isBlank()) {
            throw IOException("Invalid WebDAV server URL for account: ${account.alias}")
        }
        val client = clientFactory.getClient(account)
        val authHeader = clientFactory.buildBasicAuthHeader(account.username, password)
        return Triple(httpUrl, client, authHeader)
    }

    // ═══ Factory ═══
    class Factory(
        private val accountRepository: WebDavAccountRepository,
        private val clientFactory: WebDavHttpClientFactory = WebDavHttpClientFactory.getInstance(),
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = WebDavDataSource(
            accountRepository = accountRepository,
            clientFactory = clientFactory,
        )
    }

    companion object {
        private val CONTENT_RANGE_REGEX = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

        /**
         * Parses `<totalSize>` from `Content-Range: bytes start-end/totalSize`, returning
         * `C.LENGTH_UNSET` (`-1L`) when missing, wildcarded (`*`), or malformed.
         */
        fun parseContentRangeTotalLength(header: String?): Long {
            if (header.isNullOrBlank()) return C.LENGTH_UNSET.toLong()
            val match = CONTENT_RANGE_REGEX.find(header.trim()) ?: return C.LENGTH_UNSET.toLong()
            val totalStr = match.groupValues[3]
            if (totalStr == "*") return C.LENGTH_UNSET.toLong()
            return totalStr.toLongOrNull()?.takeIf { it > 0L } ?: C.LENGTH_UNSET.toLong()
        }
    }
}
