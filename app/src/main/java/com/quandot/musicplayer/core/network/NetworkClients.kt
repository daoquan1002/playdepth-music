/**
 * NetworkClients — App-wide shared OkHttpClient base instance.
 *
 * @remarks
 * Deriving specialized clients via `sharedBaseClient.newBuilder()` shares a single
 * `ConnectionPool` and `Dispatcher` across lyrics, update checks, and WebDAV accounts
 * instead of spawning isolated thread pools per feature.
 */
package com.quandot.musicplayer.core.network

// External SDK / Jetpack / third-party libraries
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

// ═══ Constants ═══
private const val MAX_TOTAL_REQUESTS = 64
private const val MAX_REQUESTS_PER_HOST = 12
private const val POOL_MAX_IDLE_CONNECTIONS = 16
private const val POOL_KEEP_ALIVE_MINUTES = 5L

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
