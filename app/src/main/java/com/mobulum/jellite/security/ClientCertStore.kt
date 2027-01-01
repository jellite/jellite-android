package com.mobulum.jellite.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts imported PKCS#12 (.p12/.pfx) client certificates + passphrases at rest
 * using an Android Keystore AES-256-GCM master key. Zero deprecated EncryptedSharedPreferences.
 */
class ClientCertStore(context: Context) {

    private val certsDir: File = File(context.filesDir, "certs")

    private fun ensureCertsDir(): File = certsDir.apply { if (!exists()) mkdirs() }

    fun hasCert(serverId: String): Boolean = certFile(serverId).exists()

    fun isEncryptedToken(stored: String): Boolean = stored.startsWith(TOKEN_ENC_PREFIX)

    /**
     * Encrypts an access token using the Android Keystore AES-256-GCM master key.
     * Returns an `"enc_v1:"`-prefixed Base64 string.
     */
    fun encryptToken(token: String): String {
        if (token.isBlank() || isEncryptedToken(token)) return token
        val plaintext = token.toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext)
            val baos = ByteArrayOutputStream(8 + iv.size + ciphertext.size)
            DataOutputStream(baos).use { dos ->
                dos.writeInt(iv.size)
                dos.write(iv)
                dos.writeInt(ciphertext.size)
                dos.write(ciphertext)
            }
            TOKEN_ENC_PREFIX + Base64.getEncoder().encodeToString(baos.toByteArray())
        } finally {
            plaintext.fill(0)
        }
    }

    /**
     * Decrypts an `"enc_v1:"`-prefixed token. Plaintext legacy tokens are returned as-is
     * so existing installs continue working and can be transparently migrated.
     */
    fun decryptToken(stored: String): String {
        if (stored.isBlank() || !isEncryptedToken(stored)) return stored
        return try {
            val packed = Base64.getDecoder().decode(stored.removePrefix(TOKEN_ENC_PREFIX))
            val (iv, ciphertext) = DataInputStream(ByteArrayInputStream(packed)).use { dis ->
                val ivLen = dis.readInt()
                val iv = ByteArray(ivLen)
                dis.readFully(iv)
                val ctLen = dis.readInt()
                val ct = ByteArray(ctLen)
                dis.readFully(ct)
                iv to ct
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
            val plaintext = cipher.doFinal(ciphertext)
            try {
                String(plaintext, Charsets.UTF_8)
            } finally {
                plaintext.fill(0)
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun savePkcs12(serverId: String, p12Bytes: ByteArray, passphrase: CharArray) {
        val dir = ensureCertsDir()
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { dos ->
            val pwBytes = String(passphrase).toByteArray(Charsets.UTF_8)
            dos.writeInt(pwBytes.size)
            dos.write(pwBytes)
            dos.writeInt(p12Bytes.size)
            dos.write(p12Bytes)
            pwBytes.fill(0)
        }
        val plaintext = baos.toByteArray()
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext)

            val out = certFile(serverId)
            val tmp = File(dir, ".${serverId}.tmp")
            DataOutputStream(tmp.outputStream()).use { dos ->
                dos.writeInt(iv.size)
                dos.write(iv)
                dos.writeInt(ciphertext.size)
                dos.write(ciphertext)
            }
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
            }
        } finally {
            plaintext.fill(0)
        }
    }

    fun loadPkcs12(serverId: String): Pair<ByteArray, CharArray>? {
        val file = certFile(serverId)
        if (!file.exists()) return null
        return try {
            val (iv, ciphertext) = DataInputStream(file.inputStream()).use { dis ->
                val ivLen = dis.readInt()
                val iv = ByteArray(ivLen)
                dis.readFully(iv)
                val ctLen = dis.readInt()
                val ct = ByteArray(ctLen)
                dis.readFully(ct)
                iv to ct
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
            val plaintext = cipher.doFinal(ciphertext)
            try {
                DataInputStream(ByteArrayInputStream(plaintext)).use { dis ->
                    val pwLen = dis.readInt()
                    val pwBytes = ByteArray(pwLen)
                    dis.readFully(pwBytes)
                    val p12Len = dis.readInt()
                    val p12Bytes = ByteArray(p12Len)
                    dis.readFully(p12Bytes)
                    val chars = String(pwBytes, Charsets.UTF_8).toCharArray()
                    pwBytes.fill(0)
                    p12Bytes to chars
                }
            } finally {
                plaintext.fill(0)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun deleteCert(serverId: String) {
        val file = certFile(serverId)
        if (file.exists()) file.delete()
    }

    private fun certFile(serverId: String): File {
        val safeId = serverId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(certsDir, "$safeId.enc")
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "jellite_mtls_master_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TOKEN_ENC_PREFIX = "enc_v1:"
    }
}
