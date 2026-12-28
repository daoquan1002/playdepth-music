/** WebDavHttpClientFactory — Per-account OkHttpClient pool with scoped SSL and timeout settings. */
package com.quandot.musicplayer.core.network.webdav

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Credentials
import okhttp3.OkHttpClient

import com.quandot.musicplayer.core.network.NetworkClients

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
        val timeoutSeconds: Int,
        val pinnedCertSha256: String?,
        val pinnedCertHost: String?,
    )

    private val clientCache = ConcurrentHashMap<ClientCacheKey, OkHttpClient>()

    fun getClient(account: WebDavAccount): OkHttpClient {
        val timeout = account.timeoutSeconds.coerceIn(5, 120)
        val originHost = WebDavUrlUtils.extractOriginHost(account.serverUrl)
        val usePin = account.hasValidSslPinForHost(originHost)
        val key = ClientCacheKey(
            accountId = account.id,
            allowSelfSignedSsl = usePin,
            timeoutSeconds = timeout,
            pinnedCertSha256 = if (usePin) account.pinnedCertSha256 else null,
            pinnedCertHost = if (usePin) account.pinnedCertHost else null,
        )
        return clientCache.getOrPut(key) {
            buildClient(
                allowSelfSignedSsl = usePin,
                timeoutSeconds = timeout,
                pinnedCertDerBase64 = if (usePin) account.pinnedCertDerBase64 else null,
                pinnedCertSha256 = if (usePin) account.pinnedCertSha256 else null,
                pinnedCertHost = if (usePin) account.pinnedCertHost else null,
            )
        }
    }

    fun buildTransientClient(account: WebDavAccount): OkHttpClient {
        val originHost = WebDavUrlUtils.extractOriginHost(account.serverUrl)
        val usePin = account.hasValidSslPinForHost(originHost)
        return buildClient(
            allowSelfSignedSsl = usePin,
            timeoutSeconds = account.timeoutSeconds.coerceIn(5, 120),
            pinnedCertDerBase64 = if (usePin) account.pinnedCertDerBase64 else null,
            pinnedCertSha256 = if (usePin) account.pinnedCertSha256 else null,
            pinnedCertHost = if (usePin) account.pinnedCertHost else null,
        )
    }

    fun buildTransientClient(
        allowSelfSignedSsl: Boolean,
        timeoutSeconds: Int,
        pinnedCertDerBase64: String? = null,
        pinnedCertSha256: String? = null,
        pinnedCertHost: String? = null,
    ): OkHttpClient {
        return buildClient(
            allowSelfSignedSsl = allowSelfSignedSsl,
            timeoutSeconds = timeoutSeconds.coerceIn(5, 120),
            pinnedCertDerBase64 = pinnedCertDerBase64,
            pinnedCertSha256 = pinnedCertSha256,
            pinnedCertHost = pinnedCertHost,
        )
    }

    fun invalidateAccount(accountId: String) {
        clientCache.keys.removeAll { it.accountId == accountId }
    }

    fun buildBasicAuthHeader(username: String, password: String): String? {
        if (username.isBlank() && password.isEmpty()) return null
        return Credentials.basic(username, password, Charsets.UTF_8)
    }

    private fun buildClient(
        allowSelfSignedSsl: Boolean,
        timeoutSeconds: Int,
        pinnedCertDerBase64: String?,
        pinnedCertSha256: String?,
        pinnedCertHost: String?,
    ): OkHttpClient {
        val builder = NetworkClients.sharedBaseClient.newBuilder()
            .followRedirects(true)
            .followSslRedirects(false)
            .connectTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            .writeTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS)

        if (allowSelfSignedSsl &&
            !pinnedCertDerBase64.isNullOrBlank() &&
            !pinnedCertSha256.isNullOrBlank() &&
            !pinnedCertHost.isNullOrBlank()
        ) {
            val tlsConfig = WebDavTlsPinning.buildPinnedTlsConfig(
                pinnedCertDerBase64 = pinnedCertDerBase64,
                expectedSha256 = pinnedCertSha256,
                pinnedHost = pinnedCertHost,
            )
            if (tlsConfig != null) {
                builder.sslSocketFactory(tlsConfig.sslSocketFactory, tlsConfig.trustManager)
                builder.hostnameVerifier(tlsConfig.hostnameVerifier)
            }
        }
        return builder.build()
    }
}
