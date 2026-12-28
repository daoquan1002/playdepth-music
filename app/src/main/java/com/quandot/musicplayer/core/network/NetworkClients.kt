/** NetworkClients — App-wide shared OkHttpClient base instance. */
package com.quandot.musicplayer.core.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody

// ═══ Constants ═══
private const val MAX_TOTAL_REQUESTS = 64
private const val MAX_REQUESTS_PER_HOST = 12
private const val POOL_MAX_IDLE_CONNECTIONS = 16
private const val POOL_KEEP_ALIVE_MINUTES = 5L
private const val BOUNDED_READ_BUFFER_BYTES = 8 * 1024

// ═══ Shared OkHttp Base ═══
object NetworkClients {
    val sharedBaseClient: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = MAX_TOTAL_REQUESTS
            maxRequestsPerHost = MAX_REQUESTS_PER_HOST
        }
        val connectionPool = ConnectionPool(
            maxIdleConnections = POOL_MAX_IDLE_CONNECTIONS,
            keepAliveDuration = POOL_KEEP_ALIVE_MINUTES,
            timeUnit = TimeUnit.MINUTES,
        )
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(connectionPool)
            .build()
    }
}

// ═══ Cooperative OkHttp & Host Security Helpers ═══

/**
 * Awaits an OkHttp [Call] asynchronously and cancels the underlying socket immediately when
 * the calling coroutine is cancelled.
 */
suspend fun Call.awaitCancellable(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        runCatching { cancel() }
    }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) {
                cont.resumeWithException(e)
            }
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isCancelled) {
                response.close()
                return
            }
            cont.resume(response)
        }
    })
}

/**
 * Reads a response body as UTF-8 while enforcing an upper byte limit to prevent OOM on
 * unexpectedly large or malicious server responses.
 */
fun ResponseBody.readUtf8Bounded(maxBytes: Int): String {
    val declaredLength = contentLength()
    if (declaredLength > maxBytes.toLong()) {
        throw IOException("Response body exceeds limit ($maxBytes bytes)")
    }
    byteStream().use { input ->
        val initialSize = if (declaredLength in 1L..maxBytes.toLong()) {
            declaredLength.toInt().coerceAtMost(64 * 1024)
        } else {
            BOUNDED_READ_BUFFER_BYTES
        }
        val out = ByteArrayOutputStream(initialSize)
        val buffer = ByteArray(BOUNDED_READ_BUFFER_BYTES)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("Response body exceeds limit ($maxBytes bytes)")
            }
            out.write(buffer, 0, read)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}

/**
 * Returns true if [host] refers to the local loopback interface.
 */
fun isLoopbackHost(host: String): Boolean {
    val normalized = host.trim().trimStart('[').trimEnd(']').lowercase(Locale.ROOT)
    return normalized == "localhost" || normalized == "127.0.0.1" || normalized == "::1"
}

/**
 * Returns true if [host] refers to a loopback, mDNS `.local`, or private RFC1918 / ULA / link-local
 * address so self-hosted LAN servers (e.g. Ollama) can remain reachable while blocking public HTTP.
 */
fun isPrivateOrLoopbackHost(host: String): Boolean {
    val normalized = host.trim().trimStart('[').trimEnd(']').lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return false
    if (isLoopbackHost(normalized) || normalized.endsWith(".local")) return true
    if (normalized.startsWith("fe80:") || normalized.startsWith("fc") || normalized.startsWith("fd")) {
        return normalized.contains(':')
    }
    val parts = normalized.split('.')
    if (parts.size != 4) return false
    val octets = parts.map { it.toIntOrNull() ?: return false }
    if (octets.any { it !in 0..255 }) return false
    val (a, b) = octets
    return a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 127)
}
