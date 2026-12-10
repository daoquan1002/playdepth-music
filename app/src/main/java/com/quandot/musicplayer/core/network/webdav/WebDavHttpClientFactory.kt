/**
 * WebDavHttpClientFactory — Per-account OkHttpClient pool with scoped SSL and timeout settings.
 *
 * @remarks
 * Never attaches `Authorization` via `addNetworkInterceptor` so OkHttp's `RetryAndFollowUpInterceptor`
 * automatically strips credentials when following cross-origin `302 Redirect` responses (e.g.,
 * OpenList/Alist redirecting to pre-signed OSS/S3/OneDrive URLs). Self-signed SSL trust is scoped
 * strictly to accounts that opt in via `allowSelfSignedSsl = true`.
 *
 * @see WebDavClient
 * @see WebDavDataSource
 */
package com.quandot.musicplayer.core.network.webdav

// External SDK / Jetpack / third-party libraries
import android.annotation.SuppressLint
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.Credentials
import okhttp3.OkHttpClient

// Domain models & theme tokens (last)
import com.quandot.musicplayer.core.model.WebDavAccount

// ═══ Client Factory ═══
class WebDavHttpClientFactory private constructor() {

    companion object {
        @Volatile
        private var instance: WebDavHttpClientFactory? = null

        fun getInstance(): WebDavHttpClientFactory {
            return instance ?: synchronized(this) {
                instance ?: WebDavHttpClientFactory().also { instance = it }
            }
        }
    }

    private data class ClientCacheKey(
        val accountId: String,
        val allowSelfSignedSsl: Boolean,
        val timeoutSeconds: Int
    )

    private val clientCache = ConcurrentHashMap<ClientCacheKey, OkHttpClient>()

    fun getClient(account: WebDavAccount): OkHttpClient {
        val timeout = account.timeoutSeconds.coerceIn(5, 120)
        val key = ClientCacheKey(
            accountId = account.id,
            allowSelfSignedSsl = account.allowSelfSignedSsl,
            timeoutSeconds = timeout
        )
        return clientCache.getOrPut(key) {
            buildClient(allowSelfSignedSsl = account.allowSelfSignedSsl, timeoutSeconds = timeout)
        }
    }

    fun buildTransientClient(allowSelfSignedSsl: Boolean, timeoutSeconds: Int): OkHttpClient {
        return buildClient(
            allowSelfSignedSsl = allowSelfSignedSsl,
            timeoutSeconds = timeoutSeconds.coerceIn(5, 120)
        )
    }

    fun invalidateAccount(accountId: String) {
        clientCache.keys.removeAll { it.accountId == accountId }
    }

    fun buildBasicAuthHeader(username: String, password: String): String? {
        if (username.isBlank() && password.isEmpty()) return null
        return Credentials.basic(username, password, Charsets.UTF_8)
    }

    private fun buildClient(allowSelfSignedSsl: Boolean, timeoutSeconds: Int): OkHttpClient {
        val builder = com.quandot.musicplayer.core.network.NetworkClients.sharedBaseClient.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .writeTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)

        if (allowSelfSignedSsl) {
            configureTrustAllSsl(builder)
        }
        return builder.build()
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun configureTrustAllSsl(builder: OkHttpClient.Builder) {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        }
        val hostnameVerifier = HostnameVerifier { _, _ -> true }
        builder.sslSocketFactory(sslContext.socketFactory, trustManager)
        builder.hostnameVerifier(hostnameVerifier)
    }
}
