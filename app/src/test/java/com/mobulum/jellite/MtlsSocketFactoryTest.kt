package com.mobulum.jellite

import com.mobulum.jellite.security.MtlsHandshakeProbe
import com.mobulum.jellite.security.MtlsSocketFactory
import com.mobulum.jellite.security.ObservingKeyManager
import org.junit.Assert.assertEquals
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
}
