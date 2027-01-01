package com.mobulum.jellite

import com.mobulum.jellite.security.MtlsConfig
import com.mobulum.jellite.security.MtlsHandshakeProbe
import com.mobulum.jellite.security.MtlsSocketFactory
import com.mobulum.jellite.security.ObservingKeyManager
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.security.auth.x500.X500Principal

class MtlsSocketFactoryTest {

    private fun generateTestPkcs12(passphrase: String): ByteArray {
        val tmpFile = File.createTempFile("jellite-mtls-test-", ".p12")
        tmpFile.delete()
        try {
            val keytool = "${System.getProperty("java.home")}/bin/keytool"
            val proc = ProcessBuilder(
                keytool,
                "-genkeypair",
                "-storetype", "PKCS12",
                "-keystore", tmpFile.absolutePath,
                "-alias", "client",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-validity", "30",
                "-storepass", passphrase,
                "-keypass", passphrase,
                "-dname", "CN=test-client",
            ).redirectErrorStream(true).start()
            val exit = proc.waitFor()
            assertTrue("keytool failed with exit $exit", exit == 0)
            return tmpFile.readBytes()
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun loadsValidPkcs12KeyManager() {
        val p12 = generateTestPkcs12("testpass")
        val km = MtlsSocketFactory.buildPkcs12KeyManager(p12, "testpass".toCharArray())
        val aliases = km.getClientAliases("RSA", null)
        assertNotNull(aliases)
        assertTrue(aliases.isNotEmpty())
        assertNotNull(km.getPrivateKey(aliases[0]))
        assertNotNull(km.getCertificateChain(aliases[0]))
    }

    @Test(expected = Exception::class)
    fun failsOnWrongPkcs12Passphrase() {
        val p12 = generateTestPkcs12("correct-pass")
        MtlsSocketFactory.buildPkcs12KeyManager(p12, "wrong-pass".toCharArray())
    }

    @Test
    fun observingKeyManagerRecordsCertificateRequestAndIssuers() {
        val probe = MtlsHandshakeProbe()
        val km = ObservingKeyManager(null, probe)
        val issuer = X500Principal("CN=Cloudflare Managed Client CA")

        val alias = km.chooseClientAlias(arrayOf("RSA"), arrayOf(issuer), null)
        assertNull(alias)
        assertTrue(probe.clientCertRequested)
        assertEquals(listOf("CN=Cloudflare Managed Client CA"), probe.requestedIssuers)
    }

    @Test
    fun detectsWrongPkcs12PassphraseError() {
        val p12 = generateTestPkcs12("correct-pass")
        val error = try {
            MtlsSocketFactory.buildPkcs12KeyManager(p12, "wrong-pass".toCharArray())
            null
        } catch (e: Exception) {
            e
        }
        assertNotNull(error)
        assertTrue(MtlsSocketFactory.isPkcs12PassphraseError(error!!))
    }

    @Test
    fun authHeadersScopedStrictlyToConfiguredOrigin() {
        val originServer = MockWebServer()
        val otherServer = MockWebServer()
        originServer.start()
        otherServer.start()
        try {
            val originBaseUrl = originServer.url("/").toString().trimEnd('/')
            val client = MtlsSocketFactory.buildOkHttpClient(
                context = null,
                mtlsConfig = MtlsConfig.None,
                accessToken = "super-secret-token",
                deviceId = "dev-123",
                baseUrl = originBaseUrl,
            )
            assertFalse(client.followSslRedirects)

            // Same origin (scheme, host, port) -> headers attached
            originServer.enqueue(MockResponse().setBody("ok"))
            client.newCall(Request.Builder().url("$originBaseUrl/Items").get().build()).execute().use {
                assertEquals(200, it.code)
            }
            val originReq = originServer.takeRequest()
            assertEquals("super-secret-token", originReq.getHeader("X-Emby-Token"))
            assertTrue(originReq.getHeader("Authorization").orEmpty().contains("Token=\"super-secret-token\""))

            // Different port (different MockWebServer) -> headers NOT attached
            otherServer.enqueue(MockResponse().setBody("ok"))
            client.newCall(Request.Builder().url(otherServer.url("/steal")).get().build()).execute().use {
                assertEquals(200, it.code)
            }
            val otherReq = otherServer.takeRequest()
            assertNull(otherReq.getHeader("X-Emby-Token"))
            assertNull(otherReq.getHeader("Authorization"))

            // Redirect from originServer to otherServer -> headers stripped on redirect hop
            originServer.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", otherServer.url("/redirected").toString()),
            )
            otherServer.enqueue(MockResponse().setBody("redirected-ok"))
            client.newCall(Request.Builder().url("$originBaseUrl/redir").get().build()).execute().use {
                assertEquals(200, it.code)
            }
            val firstHop = originServer.takeRequest()
            assertEquals("super-secret-token", firstHop.getHeader("X-Emby-Token"))
            val secondHop = otherServer.takeRequest()
            assertNull(secondHop.getHeader("X-Emby-Token"))
            assertNull(secondHop.getHeader("Authorization"))

            // Different scheme (https vs http) on same host and port -> headers NOT attached
            val httpsClient = MtlsSocketFactory.buildOkHttpClient(
                context = null,
                mtlsConfig = MtlsConfig.None,
                accessToken = "super-secret-token",
                deviceId = "dev-123",
                baseUrl = "https://${originServer.hostName}:${originServer.port}",
            )
            originServer.enqueue(MockResponse().setBody("ok"))
            httpsClient.newCall(Request.Builder().url("$originBaseUrl/scheme-mismatch").get().build()).execute().use {
                assertEquals(200, it.code)
            }
            val schemeReq = originServer.takeRequest()
            assertNull(schemeReq.getHeader("X-Emby-Token"))
            assertNull(schemeReq.getHeader("Authorization"))

            // Different host on same scheme and port -> headers NOT attached
            val diffHostClient = MtlsSocketFactory.buildOkHttpClient(
                context = null,
                mtlsConfig = MtlsConfig.None,
                accessToken = "super-secret-token",
                deviceId = "dev-123",
                baseUrl = "http://other.invalid:${originServer.port}",
            )
            originServer.enqueue(MockResponse().setBody("ok"))
            diffHostClient.newCall(Request.Builder().url("$originBaseUrl/host-mismatch").get().build()).execute().use {
                assertEquals(200, it.code)
            }
            val hostReq = originServer.takeRequest()
            assertNull(hostReq.getHeader("X-Emby-Token"))
            assertNull(hostReq.getHeader("Authorization"))
        } finally {
            originServer.shutdown()
            otherServer.shutdown()
        }
    }
}
