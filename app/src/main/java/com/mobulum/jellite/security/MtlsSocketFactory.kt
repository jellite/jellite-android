package com.mobulum.jellite.security

import android.content.Context
import android.security.KeyChain
import com.mobulum.jellite.BuildConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.crypto.BadPaddingException
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

enum class MtlsMode {
    NONE,
    PKCS12,
    KEYCHAIN;

    companion object {
        fun parse(raw: String?): MtlsMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NONE
    }
}

sealed interface MtlsConfig {
    data object None : MtlsConfig
    data class Pkcs12(val p12Bytes: ByteArray, val passphrase: CharArray) : MtlsConfig
    data class SystemKeyChain(val alias: String) : MtlsConfig
}

/**
 * Records whether the server requested a client certificate (TLS CertificateRequest)
 * during the handshake, even when no client certificate is configured.
 */
class MtlsHandshakeProbe {
    @Volatile
    var clientCertRequested: Boolean = false
        private set

    @Volatile
    var requestedIssuers: List<String> = emptyList()
        private set

    fun recordCertificateRequest(issuers: Array<out Principal>?) {
        clientCertRequested = true
        if (!issuers.isNullOrEmpty()) {
            requestedIssuers = issuers.take(5).map { it.name }
        }
    }

    fun reset() {
        clientCertRequested = false
        requestedIssuers = emptyList()
    }
}

class ObservingKeyManager(
    private val delegate: X509KeyManager?,
    private val probe: MtlsHandshakeProbe,
) : X509ExtendedKeyManager() {
    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
        delegate?.getClientAliases(keyType, issuers)

    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? {
        probe.recordCertificateRequest(issuers)
        return delegate?.chooseClientAlias(keyType, issuers, socket)
    }

    override fun chooseEngineClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ): String? {
        probe.recordCertificateRequest(issuers)
        return (delegate as? X509ExtendedKeyManager)?.chooseEngineClientAlias(keyType, issuers, engine)
            ?: delegate?.chooseClientAlias(keyType, issuers, null)
    }

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

    override fun chooseServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = null

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        delegate?.getCertificateChain(alias)

    override fun getPrivateKey(alias: String?): PrivateKey? =
        delegate?.getPrivateKey(alias)
}

/**
 * Builds OkHttp clients supporting native Cloudflare mTLS (imported PKCS#12 or Android KeyChain)
 * while ALWAYS keeping the platform default X509TrustManager for full server TLS verification.
 */
object MtlsSocketFactory {

    fun isPkcs12PassphraseError(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is UnrecoverableKeyException || current is BadPaddingException) {
                return true
            }
            val msg = current.message?.lowercase().orEmpty()
            if (msg.contains("mac verify failed") ||
                msg.contains("keystore password was incorrect") ||
                msg.contains("wrong password") ||
                msg.contains("integrity check failed") ||
                msg.contains("failed to decrypt")
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    fun buildPkcs12KeyManager(p12Bytes: ByteArray, passphrase: CharArray): X509KeyManager {
        val keyStore = KeyStore.getInstance("PKCS12")
        ByteArrayInputStream(p12Bytes).use { input ->
            keyStore.load(input, passphrase)
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, passphrase)
        return kmf.keyManagers.filterIsInstance<X509KeyManager>().firstOrNull()
            ?: error("No X509KeyManager found in PKCS#12 certificate")
    }

    fun buildKeyChainKeyManager(context: Context, alias: String): X509KeyManager {
        val appContext = context.applicationContext
        return object : X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> =
                arrayOf(alias)

            override fun chooseClientAlias(
                keyType: Array<out String>?,
                issuers: Array<out Principal>?,
                socket: Socket?,
            ): String = alias

            override fun chooseEngineClientAlias(
                keyType: Array<out String>?,
                issuers: Array<out Principal>?,
                engine: SSLEngine?,
            ): String = alias

            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

            override fun chooseServerAlias(
                keyType: String?,
                issuers: Array<out Principal>?,
                socket: Socket?,
            ): String? = null

            override fun getCertificateChain(requestedAlias: String?): Array<X509Certificate>? =
                if (requestedAlias == alias) {
                    try {
                        KeyChain.getCertificateChain(appContext, alias)
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }

            override fun getPrivateKey(requestedAlias: String?): PrivateKey? =
                if (requestedAlias == alias) {
                    try {
                        KeyChain.getPrivateKey(appContext, alias)
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
        }
    }

    private fun systemDefaultTrustManager(): X509TrustManager {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private val sharedBaseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }

    private fun parseOrigin(baseUrl: String?): HttpUrl? {
        val raw = baseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
        val normalized = when {
            raw.startsWith("https://", ignoreCase = true) -> "https://${raw.substring(8)}"
            raw.startsWith("http://", ignoreCase = true) -> "http://${raw.substring(7)}"
            else -> "https://$raw"
        }
        return normalized.toHttpUrlOrNull()
    }

    private fun matchesOrigin(requestUrl: HttpUrl, targetOrigin: HttpUrl): Boolean =
        requestUrl.scheme.equals(targetOrigin.scheme, ignoreCase = true) &&
            requestUrl.host.equals(targetOrigin.host, ignoreCase = true) &&
            requestUrl.port == targetOrigin.port

    fun buildOkHttpClient(
        context: Context?,
        mtlsConfig: MtlsConfig,
        accessToken: String?,
        deviceId: String,
        baseUrl: String? = null,
        baseClient: OkHttpClient = defaultBaseClient(),
        handshakeProbe: MtlsHandshakeProbe? = null,
    ): OkHttpClient {
        val builder = baseClient.newBuilder()
            .followSslRedirects(false)
        val targetOrigin = parseOrigin(baseUrl)

        val keyManager: X509KeyManager? = when (mtlsConfig) {
            MtlsConfig.None -> null
            is MtlsConfig.Pkcs12 -> buildPkcs12KeyManager(mtlsConfig.p12Bytes, mtlsConfig.passphrase)
            is MtlsConfig.SystemKeyChain -> {
                requireNotNull(context) { "Android Context required for KeyChain mTLS" }
                buildKeyChainKeyManager(context, mtlsConfig.alias)
            }
        }

        if (keyManager != null || handshakeProbe != null) {
            val effectiveKeyManager: X509KeyManager =
                if (handshakeProbe != null) ObservingKeyManager(keyManager, handshakeProbe) else keyManager!!
            val trustManager = systemDefaultTrustManager()
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(arrayOf(effectiveKeyManager), arrayOf(trustManager), SecureRandom())
            builder.sslSocketFactory(sslContext.socketFactory, trustManager)
        }

        // Network interceptor ensures auth headers are only sent to the exact configured origin
        // and stripped if an HTTP redirect ever points to a different scheme, host, or port.
        builder.addNetworkInterceptor { chain ->
            val original = chain.request()
            val reqBuilder = original.newBuilder()
            val sameOrigin = targetOrigin != null && matchesOrigin(original.url, targetOrigin)
            if (sameOrigin) {
                val token = accessToken?.takeIf { it.isNotBlank() }
                if (token != null) {
                    reqBuilder.header("X-Emby-Token", token)
                    reqBuilder.header(
                        "Authorization",
                        "MediaBrowser Client=\"Jellite\", Device=\"Android\", DeviceId=\"$deviceId\", " +
                            "Version=\"${BuildConfig.APP_VERSION}\", Token=\"$token\"",
                    )
                } else {
                    reqBuilder.header(
                        "Authorization",
                        "MediaBrowser Client=\"Jellite\", Device=\"Android\", DeviceId=\"$deviceId\", " +
                            "Version=\"${BuildConfig.APP_VERSION}\"",
                    )
                }
            } else {
                reqBuilder.removeHeader("X-Emby-Token")
                reqBuilder.removeHeader("Authorization")
            }
            chain.proceed(reqBuilder.build())
        }

        return builder.build()
    }

    fun defaultBaseClient(): OkHttpClient = sharedBaseClient
}
