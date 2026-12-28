/** WebDavTlsPinning — Platform KeyStore TOFU SHA-256 certificate pinning for self-signed WebDAV. */
package com.quandot.musicplayer.core.network.webdav

import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

import com.quandot.musicplayer.core.model.WebDavServerCertificateInfo

// ═══ Constants ═══
private const val PIN_ALIAS = "playdepth_tofu_pin"
private const val MIN_PROBE_TIMEOUT_SEC = 5
private const val MAX_PROBE_TIMEOUT_SEC = 30

// ═══ Pinned TLS Bundle ═══
internal class PinnedTlsConfig(
    val sslSocketFactory: SSLSocketFactory,
    val trustManager: X509TrustManager,
    val hostnameVerifier: HostnameVerifier,
)

// ═══ Certificate Pinning Helpers ═══
internal object WebDavTlsPinning {

    fun computeSha256Fingerprint(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString(":") { byte ->
            "%02X".format(Locale.ROOT, byte.toInt() and 0xFF)
        }
    }

    fun normalizeSha256Hex(raw: String): String =
        raw.replace(":", "").replace(" ", "").trim().uppercase(Locale.ROOT)

    fun shortenFingerprint(fingerprint: String): String =
        if (fingerprint.length > 23) "${fingerprint.take(23)}…" else fingerprint

    fun parseCertificateFromDerBase64(derBase64: String): X509Certificate? = runCatching {
        val bytes = Base64.getDecoder().decode(derBase64.trim())
        val factory = CertificateFactory.getInstance("X.509")
        factory.generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
    }.getOrNull()

    fun toCertificateInfo(cert: X509Certificate, host: String): WebDavServerCertificateInfo =
        WebDavServerCertificateInfo(
            host = host,
            sha256Fingerprint = computeSha256Fingerprint(cert),
            subject = cert.subjectX500Principal?.name.orEmpty(),
            issuer = cert.issuerX500Principal?.name.orEmpty(),
            validFromEpochMs = cert.notBefore?.time ?: 0L,
            validUntilEpochMs = cert.notAfter?.time ?: 0L,
            derBase64 = Base64.getEncoder().encodeToString(cert.encoded),
        )

    /**
     * Builds a platform [TrustManagerFactory]-backed TLS configuration trusting standard system
     * CAs plus the single pinned leaf certificate when its SHA-256 matches [expectedSha256].
     */
    fun buildPinnedTlsConfig(
        pinnedCertDerBase64: String,
        expectedSha256: String,
        pinnedHost: String,
    ): PinnedTlsConfig? {
        if (pinnedHost.isBlank() || expectedSha256.isBlank() || pinnedCertDerBase64.isBlank()) {
            return null
        }
        val pinnedCert = parseCertificateFromDerBase64(pinnedCertDerBase64) ?: return null
        val expectedNorm = normalizeSha256Hex(expectedSha256)
        val actualNorm = normalizeSha256Hex(computeSha256Fingerprint(pinnedCert))
        if (expectedNorm.length != 64 || actualNorm != expectedNorm) {
            return null
        }

        val defaultAlgo = TrustManagerFactory.getDefaultAlgorithm()
        val systemTmf = TrustManagerFactory.getInstance(defaultAlgo).apply {
            init(null as KeyStore?)
        }
        val systemTm = systemTmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: return null

        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            systemTm.acceptedIssuers.forEachIndexed { idx, ca ->
                setCertificateEntry("sys_$idx", ca)
            }
            setCertificateEntry(PIN_ALIAS, pinnedCert)
        }

        val pinnedTmf = TrustManagerFactory.getInstance(defaultAlgo).apply {
            init(keyStore)
        }
        val platformTm = pinnedTmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: return null

        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(platformTm), SecureRandom())
        }

        val defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        val verifier = HostnameVerifier { hostname, session ->
            if (defaultVerifier.verify(hostname, session)) return@HostnameVerifier true
            if (!hostname.equals(pinnedHost, ignoreCase = true)) return@HostnameVerifier false
            val peerCert = runCatching {
                session.peerCertificates.firstOrNull() as? X509Certificate
            }.getOrNull() ?: return@HostnameVerifier false
            normalizeSha256Hex(computeSha256Fingerprint(peerCert)) == expectedNorm
        }

        return PinnedTlsConfig(
            sslSocketFactory = sslContext.socketFactory,
            trustManager = platformTm,
            hostnameVerifier = verifier,
        )
    }

    /**
     * Performs a credential-free TLS handshake against [serverUrl] to extract the server's leaf
     * certificate metadata for explicit user TOFU confirmation. Never transmits HTTP data.
     */
    fun probeUntrustedCertificate(
        serverUrl: String,
        timeoutSeconds: Int,
        socketFactory: SSLSocketFactory? = null,
    ): WebDavServerCertificateInfo? {
        val uri = runCatching { URI(serverUrl) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val timeoutMs = timeoutSeconds.coerceIn(MIN_PROBE_TIMEOUT_SEC, MAX_PROBE_TIMEOUT_SEC) * 1000

        val tcpSocket = Socket()
        var sslSocket: SSLSocket? = null
        return try {
            tcpSocket.connect(InetSocketAddress(host, port), timeoutMs)
            val baseFactory = socketFactory ?: (SSLSocketFactory.getDefault() as? SSLSocketFactory) ?: return null
            val wrapped = baseFactory.createSocket(tcpSocket, host, port, true) as? SSLSocket
                ?: return null
            sslSocket = wrapped
            wrapped.soTimeout = timeoutMs
            if (!isIpLiteral(host)) {
                runCatching {
                    val params = wrapped.sslParameters
                    params.serverNames = listOf(SNIHostName(host))
                    wrapped.sslParameters = params
                }
            }
            wrapped.startHandshake()
            val leaf = runCatching {
                wrapped.session.peerCertificates.firstOrNull() as? X509Certificate
            }.getOrNull() ?: return null
            toCertificateInfo(leaf, host)
        } catch (sslErr: SSLException) {
            extractLeafCertFromCauseChain(sslErr)?.let { leaf ->
                toCertificateInfo(leaf, host)
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { sslSocket?.close() }
            runCatching { tcpSocket.close() }
        }
    }

    internal fun extractLeafCertFromCauseChain(error: Throwable): X509Certificate? {
        var current: Throwable? = error
        while (current != null) {
            if (current is CertPathValidatorException) {
                val leaf = current.certPath?.certificates?.firstOrNull() as? X509Certificate
                if (leaf != null) return leaf
            }
            current = current.cause
        }
        return null
    }

    internal fun isIpLiteral(host: String): Boolean {
        val cleaned = host.trim().trimStart('[').trimEnd(']')
        if (cleaned.contains(':')) return true
        val parts = cleaned.split('.')
        return parts.size == 4 && parts.all { part ->
            val n = part.toIntOrNull()
            n != null && n in 0..255
        }
    }
}
