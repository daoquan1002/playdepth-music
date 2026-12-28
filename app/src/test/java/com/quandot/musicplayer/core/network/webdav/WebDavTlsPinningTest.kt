/** WebDavTlsPinningTest — End-to-end TLS handshake tests for TOFU SHA-256 certificate pinning. */
package com.quandot.musicplayer.core.network.webdav

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

import com.quandot.musicplayer.core.model.WebDavAccount
import com.quandot.musicplayer.core.model.WebDavServerCertificateInfo

// ═══ TLS Pinning Tests ═══
class WebDavTlsPinningTest {

    private data class SelfSignedFixture(
        val sslContext: SSLContext,
        val certificate: X509Certificate,
        val certInfo: WebDavServerCertificateInfo,
    )

    private fun createSelfSignedFixture(cn: String): SelfSignedFixture {
        val tempDir = Files.createTempDirectory("pd_tls_test").toFile()
        val keystoreFile = File(tempDir, "server.p12")
        val password = "changeit"
        try {
            val keytoolBin = File(System.getProperty("java.home"), "bin/keytool")
            val exe = if (keytoolBin.exists()) keytoolBin.absolutePath else "keytool"
            val proc = ProcessBuilder(
                exe,
                "-genkeypair",
                "-alias", "test",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-validity", "30",
                "-dname", "CN=$cn",
                "-storetype", "PKCS12",
                "-keystore", keystoreFile.absolutePath,
                "-storepass", password,
                "-keypass", password,
            ).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            check(proc.waitFor() == 0) { "keytool failed: $out" }

            val keyStore = KeyStore.getInstance("PKCS12").apply {
                FileInputStream(keystoreFile).use { load(it, password.toCharArray()) }
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore, password.toCharArray())
            }
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(kmf.keyManagers, null, SecureRandom())
            }
            val cert = keyStore.getCertificate("test") as X509Certificate
            val info = WebDavTlsPinning.toCertificateInfo(cert, host = cn)
            return SelfSignedFixture(sslContext = sslContext, certificate = cert, certInfo = info)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun accountHelpers_validatePinPresenceAndHostMatch() {
        val base = WebDavAccount(
            id = "a1",
            alias = "NAS",
            serverUrl = "https://nas.local:5006",
            allowSelfSignedSsl = true,
        )
        assertFalse(base.hasValidSslPinForHost("nas.local"))
        assertTrue(base.needsSslCertConfirmation("nas.local"))

        val pinned = base.copy(
            pinnedCertSha256 = "AA:BB",
            pinnedCertHost = "nas.local",
            pinnedCertDerBase64 = "MIIB",
        )
        assertTrue(pinned.hasValidSslPinForHost("NAS.LOCAL"))
        assertFalse(pinned.needsSslCertConfirmation("nas.local"))
        assertFalse(pinned.hasValidSslPinForHost("other.local"))
        assertTrue(pinned.needsSslCertConfirmation("other.local"))
    }

    private fun assertThrowsSsl(message: String, block: () -> Unit) {
        try {
            block()
            fail(message)
        } catch (err: IOException) {
            val isSsl = err is SSLException || err.suppressed.any { it is SSLException }
            assertTrue("$message (unexpected exception: $err)", isSsl)
        }
    }

    @Test
    fun tlsPinning_enforcesPinMatchingAndRejectsDefaultUnpinnedAndWrongHostOrSha() {
        val fixture = createSelfSignedFixture("localhost")
        val otherFixture = createSelfSignedFixture("localhost")
        val server = MockWebServer()
        server.useHttps(fixture.sslContext.socketFactory, tunnelProxy = false)
        server.start()
        try {
            val url = server.url("/dav/").toString()
            val serverHost = server.url("/dav/").host
            val factory = WebDavHttpClientFactory.getInstance()

            val defaultClient = factory.buildTransientClient(allowSelfSignedSsl = false, timeoutSeconds = 10)
            assertThrowsSsl("Default client must reject self-signed certificate") {
                defaultClient.newCall(Request.Builder().url(url).build()).execute().use { }
            }

            val legacyUnpinned = WebDavAccount(
                id = "legacy",
                alias = "Legacy",
                serverUrl = url.trimEnd('/'),
                allowSelfSignedSsl = true,
            )
            val legacyClient = factory.buildTransientClient(legacyUnpinned)
            assertThrowsSsl("Legacy unpinned account must reject self-signed certificate") {
                legacyClient.newCall(Request.Builder().url(url).build()).execute().use { }
            }

            server.enqueue(MockResponse().setResponseCode(200).setBody("OK"))
            val pinnedAccount = legacyUnpinned.copy(
                id = "pinned",
                pinnedCertSha256 = fixture.certInfo.sha256Fingerprint,
                pinnedCertHost = serverHost,
                pinnedCertSubject = fixture.certInfo.subject,
                pinnedCertDerBase64 = fixture.certInfo.derBase64,
            )
            val pinnedClient = factory.buildTransientClient(pinnedAccount)
            pinnedClient.newCall(Request.Builder().url(url).build()).execute().use { res ->
                assertEquals(200, res.code)
                assertEquals("OK", res.body?.string())
            }

            val wrongHostAccount = pinnedAccount.copy(pinnedCertHost = "other.local")
            assertThrowsSsl("Wrong host pin must reject self-signed certificate") {
                factory.buildTransientClient(wrongHostAccount)
                    .newCall(Request.Builder().url(url).build()).execute().use { }
            }

            val wrongShaAccount = pinnedAccount.copy(
                pinnedCertSha256 = otherFixture.certInfo.sha256Fingerprint,
            )
            assertThrowsSsl("Mismatched SHA-256 pin must reject self-signed certificate") {
                factory.buildTransientClient(wrongShaAccount)
                    .newCall(Request.Builder().url(url).build()).execute().use { }
            }

            val pinnedConfig = WebDavTlsPinning.buildPinnedTlsConfig(
                pinnedCertDerBase64 = fixture.certInfo.derBase64,
                expectedSha256 = fixture.certInfo.sha256Fingerprint,
                pinnedHost = serverHost,
            )
            assertNotNull(pinnedConfig)
            val probed = WebDavTlsPinning.probeUntrustedCertificate(
                serverUrl = url,
                timeoutSeconds = 10,
                socketFactory = pinnedConfig?.sslSocketFactory,
            )
            assertNotNull(probed)
            assertEquals(fixture.certInfo.sha256Fingerprint, probed?.sha256Fingerprint)
            assertEquals(serverHost, probed?.host)

            val certPath = CertificateFactory.getInstance("X.509").generateCertPath(listOf(fixture.certificate))
            val simulatedErr = SSLHandshakeException("untrusted").initCause(
                CertPathValidatorException("Trust anchor not found", null, certPath, -1),
            )
            val extractedLeaf = WebDavTlsPinning.extractLeafCertFromCauseChain(simulatedErr)
            assertNotNull(extractedLeaf)
            assertEquals(
                fixture.certInfo.sha256Fingerprint,
                WebDavTlsPinning.computeSha256Fingerprint(checkNotNull(extractedLeaf)),
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun webDavClient_blocksHttpsToHttpDowngradeRedirect() {
        val fixture = createSelfSignedFixture("localhost")
        val httpsServer = MockWebServer()
        val httpServer = MockWebServer()
        httpsServer.useHttps(fixture.sslContext.socketFactory, tunnelProxy = false)
        httpsServer.start()
        httpServer.start()
        try {
            httpsServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", httpServer.url("/leak").toString()),
            )
            val httpsUrl = httpsServer.url("/dav/secret")
            val client = WebDavHttpClientFactory.getInstance().buildTransientClient(
                allowSelfSignedSsl = true,
                timeoutSeconds = 10,
                pinnedCertDerBase64 = fixture.certInfo.derBase64,
                pinnedCertSha256 = fixture.certInfo.sha256Fingerprint,
                pinnedCertHost = httpsUrl.host,
            )
            client.newCall(
                Request.Builder()
                    .url(httpsUrl)
                    .header("Authorization", "Basic dXNlcjpwYXNz")
                    .build(),
            ).execute().use { res ->
                assertEquals(302, res.code)
            }
            assertEquals(0, httpServer.requestCount)
        } finally {
            httpsServer.shutdown()
            httpServer.shutdown()
        }
    }
}
