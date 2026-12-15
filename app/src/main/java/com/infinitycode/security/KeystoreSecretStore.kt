package com.infinitycode.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts and decrypts provider API keys using an AES-256-GCM key stored in the
 * hardware-backed Android Keystore. Ciphertexts are formatted as:
 *   `v1:<base64(12-byte-iv || ciphertext+tag)>`
 *
 * Plaintext API keys are NEVER logged or included in exception messages.
 */
interface SecretStore {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String
    fun maskForDisplay(apiKey: String): String {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.length <= 8) return "••••••••"
        return "${trimmed.take(4)}••••${trimmed.takeLast(4)}"
    }
}

class KeystoreSecretStore(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : SecretStore {

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "infinity_code_provider_keys_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val IV_LENGTH_BYTES = 12
        private const val VERSION_PREFIX = "v1:"
        private const val JVM_TEST_PREFIX = "jvmtest:"
    }

    @Volatile
    private var jvmFallbackKey: SecretKey? = null

    override fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        val (secretKey, prefix) = resolveKeyAndPrefix()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        if (prefix == VERSION_PREFIX) {
            // AndroidKeyStore requires randomized encryption (Keystore generates the IV).
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        } else {
            val iv = ByteArray(IV_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        }
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return prefix + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    override fun decrypt(ciphertext: String): String {
        if (ciphertext.isEmpty()) return ""
        val prefix = when {
            ciphertext.startsWith(VERSION_PREFIX) -> VERSION_PREFIX
            ciphertext.startsWith(JVM_TEST_PREFIX) -> JVM_TEST_PREFIX
            else -> throw IllegalArgumentException("Unsupported secret payload format")
        }
        val payload = ciphertext.removePrefix(prefix)
        val combined = Base64.decode(payload, Base64.NO_WRAP)
        require(combined.size > IV_LENGTH_BYTES) { "Encrypted payload is truncated" }
        val iv = combined.copyOfRange(0, IV_LENGTH_BYTES)
        val body = combined.copyOfRange(IV_LENGTH_BYTES, combined.size)

        val secretKey = if (prefix == VERSION_PREFIX) {
            getOrCreateAndroidKeystoreKey()
        } else {
            getOrCreateJvmTestKey()
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val decrypted = cipher.doFinal(body)
        return String(decrypted, Charsets.UTF_8)
    }

    private fun resolveKeyAndPrefix(): Pair<SecretKey, String> {
        return try {
            getOrCreateAndroidKeystoreKey() to VERSION_PREFIX
        } catch (t: Throwable) {
            // Only fall back when running under a local JVM unit test environment (e.g. Robolectric)
            // where the AndroidKeyStore JCA provider is unavailable.
            if (isRobolectricOrJvmTest()) {
                getOrCreateJvmTestKey() to JVM_TEST_PREFIX
            } else {
                throw SecurityException("Android Keystore is unavailable for encrypting credentials", t)
            }
        }
    }

    private fun getOrCreateAndroidKeystoreKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun getOrCreateJvmTestKey(): SecretKey {
        jvmFallbackKey?.let { return it }
        synchronized(this) {
            jvmFallbackKey?.let { return it }
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return SecretKeySpec(bytes, "AES").also { jvmFallbackKey = it }
        }
    }

    private fun isRobolectricOrJvmTest(): Boolean {
        val runtime = System.getProperty("java.runtime.name").orEmpty()
        val fingerprint = runCatching { android.os.Build.FINGERPRINT }.getOrDefault("")
        return fingerprint.equals("robolectric", ignoreCase = true) ||
            runtime.contains("OpenJDK", ignoreCase = true) ||
            runtime.contains("Java", ignoreCase = true)
    }
}
