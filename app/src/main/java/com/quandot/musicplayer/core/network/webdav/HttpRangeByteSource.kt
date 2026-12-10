/**
 * HttpRangeByteSource — Random-access HTTP Range (`206 Partial Content`) reader for metadata & art.
 *
 * @remarks
 * Implements [RandomAccessByteSource] using 64 KB LRU-cached chunks for container walking, direct
 * contiguous Range fetches for large multi-chunk reads (such as embedded album artwork), in-session
 * `302` redirect target caching (preserving cross-origin `Authorization` stripping), and coroutine
 * cancellation of active `OkHttp` calls. Tracks `hasNetworkError` separately from missing data so
 * callers never mistake transient I/O errors for permanently absent artwork.
 *
 * @see AudioMetadataParser
 * @see WebDavClient
 */
package com.quandot.musicplayer.core.network.webdav

// External SDK / Jetpack / third-party libraries
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

// Internal modules
import com.quandot.musicplayer.core.database.scanner.RandomAccessByteSource

// ═══ Constants ═══
private const val DEFAULT_CHUNK_SIZE_BYTES = 64 * 1024
private const val DEFAULT_MAX_CACHED_CHUNKS = 8
private const val DEFAULT_MAX_TOTAL_FETCHED_BYTES = 512L * 1024L
private const val STREAM_SCRATCH_BYTES = 8192

// ═══ Byte Source Implementation ═══
internal class HttpRangeByteSource(
    private val client: OkHttpClient,
    private val url: String,
    private val authHeader: String?,
    knownSize: Long = 0L,
    private val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
    private val maxCachedChunks: Int = DEFAULT_MAX_CACHED_CHUNKS,
    private val maxTotalFetchedBytes: Long = DEFAULT_MAX_TOTAL_FETCHED_BYTES,
    private val parentJob: Job? = null,
) : RandomAccessByteSource {

    @Volatile
    private var resolvedSize: Long = knownSize.coerceAtLeast(0L)

    @Volatile
    private var resolvedRedirectUrl: String? = null

    @Volatile
    private var sendAuthOnRedirect: Boolean = false

    @Volatile
    private var activeCall: Call? = null

    @Volatile
    private var cancelled: Boolean = false

    @Volatile
    var totalNetworkBytesFetched: Long = 0L
        private set

    @Volatile
    var rangeRequestCount: Int = 0
        private set

    @Volatile
    var hasNetworkError: Boolean = false
        private set

    private val chunkCache = object : LinkedHashMap<Long, ByteArray>(maxCachedChunks + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > maxCachedChunks
    }

    override val size: Long
        get() {
            if (resolvedSize <= 0L && !isAborted()) {
                // Probe first chunk to discover total file size from Content-Range
                readBytes(0L, 16)
            }
            return resolvedSize
        }

    fun cancel() {
        cancelled = true
        activeCall?.cancel()
    }

    override fun readBytes(offset: Long, length: Int): ByteArray? {
        if (isAborted() || offset < 0L || length <= 0) return null
        if (resolvedSize > 0L && offset >= resolvedSize) return null

        val effectiveLen = if (resolvedSize > 0L) {
            minOf(length.toLong(), resolvedSize - offset).toInt()
        } else {
            length
        }
        if (effectiveLen <= 0) return null

        if (effectiveLen > chunkSizeBytes) {
            return fetchContiguousRange(offset, effectiveLen)
        }

        val result = ByteArray(effectiveLen)
        var written = 0
        var cursor = offset

        while (written < effectiveLen && !isAborted()) {
            val chunkIndex = cursor / chunkSizeBytes
            val chunkOffset = chunkIndex * chunkSizeBytes
            val chunkData = getOrFetchChunk(chunkIndex, chunkOffset) ?: return null
            val inChunkStart = (cursor - chunkOffset).toInt()
            if (inChunkStart >= chunkData.size) {
                return if (written > 0) result.copyOf(written) else null
            }
            val toCopy = minOf(effectiveLen - written, chunkData.size - inChunkStart)
            System.arraycopy(chunkData, inChunkStart, result, written, toCopy)
            written += toCopy
            cursor += toCopy
        }

        return if (written == effectiveLen) result else null
    }

    @Synchronized
    private fun fetchContiguousRange(offset: Long, length: Int): ByteArray? {
        val result = ByteArray(length)
        var written = 0
        var cursor = offset

        while (written < length && !isAborted()) {
            val remainingBudget = maxTotalFetchedBytes - totalNetworkBytesFetched
            if (remainingBudget <= 0L) return null

            val maxChunkLen = minOf((length - written).toLong(), remainingBudget)
            val maxEnd = cursor + maxChunkLen - 1L
            val endByte = if (resolvedSize > 0L) minOf(maxEnd, resolvedSize - 1L) else maxEnd
            if (endByte < cursor) break

            val chunk = executeRangeWithRedirectFallback(
                rangeStart = cursor,
                rangeEnd = endByte,
                maxReadBytes = maxChunkLen.toInt(),
            ) ?: return null
            if (chunk.isEmpty()) break

            val toCopy = minOf(chunk.size, length - written)
            System.arraycopy(chunk, 0, result, written, toCopy)
            written += toCopy
            cursor += toCopy

            if (resolvedSize > 0L && cursor >= resolvedSize) break
        }

        return when {
            written == length -> result
            written > 0 && resolvedSize > 0L && cursor >= resolvedSize -> result.copyOf(written)
            else -> null
        }
    }

    @Synchronized
    private fun getOrFetchChunk(chunkIndex: Long, chunkStart: Long): ByteArray? {
        chunkCache[chunkIndex]?.let { return it }

        val remainingBudget = maxTotalFetchedBytes - totalNetworkBytesFetched
        if (remainingBudget <= 0L || isAborted()) return null

        val maxEnd = chunkStart + chunkSizeBytes - 1L
        val endByte = if (resolvedSize > 0L) minOf(maxEnd, resolvedSize - 1L) else maxEnd
        if (endByte < chunkStart) return null

        val maxRead = minOf(chunkSizeBytes.toLong(), remainingBudget).toInt()
        val bytes = executeRangeWithRedirectFallback(
            rangeStart = chunkStart,
            rangeEnd = endByte,
            maxReadBytes = maxRead,
        ) ?: return null

        if (bytes.isNotEmpty()) {
            chunkCache[chunkIndex] = bytes
        }
        return bytes
    }

    private fun executeRangeWithRedirectFallback(
        rangeStart: Long,
        rangeEnd: Long,
        maxReadBytes: Int,
    ): ByteArray? {
        val cachedRedirect = resolvedRedirectUrl
        val firstAttempt = executeRangeCall(
            targetUrl = cachedRedirect ?: url,
            attachAuth = if (cachedRedirect != null) sendAuthOnRedirect else true,
            allowRedirectCache = cachedRedirect == null,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            maxReadBytes = maxReadBytes,
        )
        if (firstAttempt != null) return firstAttempt.bytes

        // Pre-signed 302 targets (e.g., OSS/S3/OneDrive) can expire mid-parse; retry via origin URL
        if (cachedRedirect != null && !isAborted() && !hasNetworkError) {
            resolvedRedirectUrl = null
            sendAuthOnRedirect = false
            return executeRangeCall(
                targetUrl = url,
                attachAuth = true,
                allowRedirectCache = true,
                rangeStart = rangeStart,
                rangeEnd = rangeEnd,
                maxReadBytes = maxReadBytes,
            )?.bytes
        }
        return null
    }

    private class RangeCallResult(val bytes: ByteArray)

    private fun executeRangeCall(
        targetUrl: String,
        attachAuth: Boolean,
        allowRedirectCache: Boolean,
        rangeStart: Long,
        rangeEnd: Long,
        maxReadBytes: Int,
    ): RangeCallResult? {
        if (isAborted()) return null

        val request = Request.Builder()
            .url(targetUrl)
            .get()
            .header("Range", "bytes=$rangeStart-$rangeEnd")
            .apply {
                if (attachAuth && authHeader != null) header("Authorization", authHeader)
            }
            .build()

        val call = client.newCall(request)
        activeCall = call
        val completionHandle: DisposableHandle? = parentJob?.invokeOnCompletion { cause ->
            if (cause != null) {
                cancelled = true
                call.cancel()
            }
        }

        return try {
            rangeRequestCount++
            call.execute().use { response ->
                val code = response.code
                if (code != 206 && code != 200) {
                    if (code == 408 || code == 429 || code in 500..599) {
                        hasNetworkError = true
                    }
                    return@use null
                }

                if (code == 206) {
                    val totalFromHeader = WebDavDataSource.parseContentRangeTotalLength(
                        response.header("Content-Range"),
                    )
                    if (totalFromHeader > 0L) {
                        resolvedSize = totalFromHeader
                    }
                } else {
                    if (rangeStart > 0L) {
                        // Server ignored Range and returned 200 OK; abort to avoid draining large streams
                        return@use null
                    }
                    val contentLen = response.body?.contentLength() ?: -1L
                    if (contentLen > 0L && resolvedSize <= 0L) {
                        resolvedSize = contentLen
                    }
                }

                if (allowRedirectCache && response.priorResponse != null) {
                    val finalUrl = response.request.url.toString()
                    if (finalUrl != url) {
                        resolvedRedirectUrl = finalUrl
                        sendAuthOnRedirect = isSameOrigin(url, finalUrl)
                    }
                }

                val bodyStream = response.body?.byteStream() ?: return@use null
                val budgetCap = (maxTotalFetchedBytes - totalNetworkBytesFetched).coerceAtLeast(0L)
                val targetRead = minOf(
                    rangeEnd - rangeStart + 1L,
                    maxReadBytes.toLong(),
                    budgetCap,
                ).toInt()
                if (targetRead <= 0) return@use null

                val out = ByteArrayOutputStream(minOf(targetRead, DEFAULT_CHUNK_SIZE_BYTES))
                val buf = ByteArray(STREAM_SCRATCH_BYTES)
                var remaining = targetRead
                while (remaining > 0 && totalNetworkBytesFetched < maxTotalFetchedBytes && !isAborted()) {
                    val n = bodyStream.read(buf, 0, minOf(buf.size, remaining))
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    remaining -= n
                    totalNetworkBytesFetched += n
                }
                RangeCallResult(out.toByteArray())
            }
        } catch (_: IOException) {
            if (!isAborted() && !call.isCanceled()) {
                hasNetworkError = true
            }
            null
        } finally {
            completionHandle?.dispose()
            activeCall = null
        }
    }

    private fun isAborted(): Boolean = cancelled || parentJob?.isCancelled == true

    private fun isSameOrigin(sourceUrl: String, targetUrl: String): Boolean {
        val source = sourceUrl.toHttpUrlOrNull() ?: return false
        val target = targetUrl.toHttpUrlOrNull() ?: return false
        return source.scheme == target.scheme && source.host == target.host && source.port == target.port
    }
}
