package com.orbit.launcher.core

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encryption abstraction for Private Vault notes persisted at rest in [OrbitStore].
 */
interface VaultCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String?
}

/**
 * Shared AES-256-GCM envelope framing: `v1:<base64(iv12 || ciphertext+tag16)>`.
 */
object AesGcmVaultFraming {
    const val PREFIX = "v1:"
    const val IV_BYTES = 12
    const val TAG_BITS = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private val random = SecureRandom()

    fun encrypt(key: SecretKey, plaintext: String, ivOverride: ByteArray? = null): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        if (ivOverride != null) {
            require(ivOverride.size == IV_BYTES) { "GCM IV must be $IV_BYTES bytes" }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, ivOverride))
        } else {
            // Let Android Keystore generate IV when key requires randomized encryption;
            // fall back cleanly on software keys if provider skips IV generation.
            val generated = runCatching { cipher.init(Cipher.ENCRYPT_MODE, key) }.isSuccess
            if (!generated) {
                val iv = ByteArray(IV_BYTES)
                random.nextBytes(iv)
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            }
        }
        val iv = cipher.iv
        val ct = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val packed = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, packed, 0, iv.size)
        System.arraycopy(ct, 0, packed, iv.size, ct.size)
        return PREFIX + Base64.getEncoder().encodeToString(packed)
    }

    fun decrypt(key: SecretKey, envelope: String): String? {
        if (!envelope.startsWith(PREFIX)) return null
        return runCatching {
            val packed = Base64.getDecoder().decode(envelope.substring(PREFIX.length))
            if (packed.size < IV_BYTES + 16) return null
            val iv = packed.copyOfRange(0, IV_BYTES)
            val ct = packed.copyOfRange(IV_BYTES, packed.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), StandardCharsets.UTF_8)
        }.getOrNull()
    }
}

/**
 * Hardware-backed Android Keystore AES-256-GCM cipher for Private Vault notes.
 */
class AndroidKeyStoreVaultCipher(
    private val alias: String = DEFAULT_ALIAS
) : VaultCipher {

    @Volatile
    private var cachedKey: SecretKey? = null

    @Synchronized
    private fun getOrCreateKey(forceReload: Boolean = false): SecretKey {
        if (!forceReload) {
            cachedKey?.let { return it }
        }
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(alias, null) as? SecretKey
        if (existing != null) {
            cachedKey = existing
            return existing
        }
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey().also { cachedKey = it }
    }

    override fun encrypt(plaintext: String): String {
        return try {
            val key = getOrCreateKey()
            AesGcmVaultFraming.encrypt(key, plaintext)
        } catch (t: Throwable) {
            if (isKeyInvalidationError(t)) {
                cachedKey = null
                val refreshed = getOrCreateKey(forceReload = true)
                AesGcmVaultFraming.encrypt(refreshed, plaintext)
            } else {
                throw t
            }
        }
    }

    override fun decrypt(ciphertext: String): String? {
        return OrbitLog.runLogged(TAG, "decrypt") {
            try {
                val key = getOrCreateKey()
                AesGcmVaultFraming.decrypt(key, ciphertext)
            } catch (t: Throwable) {
                if (isKeyInvalidationError(t)) {
                    cachedKey = null
                    val refreshed = getOrCreateKey(forceReload = true)
                    AesGcmVaultFraming.decrypt(refreshed, ciphertext)
                } else {
                    throw t
                }
            }
        }.getOrNull()
    }

    private fun isKeyInvalidationError(t: Throwable): Boolean {
        val name = t.javaClass.simpleName
        return name == "KeyPermanentlyInvalidatedException" ||
            name == "InvalidKeyException" ||
            name == "UnrecoverableKeyException" ||
            t is java.security.InvalidKeyException ||
            t is java.security.UnrecoverableKeyException
    }

    companion object {
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val DEFAULT_ALIAS = "orbit_private_vault_aes_v1"
        private const val TAG = "VaultCrypto"
    }
}

/**
 * In-memory AES-256-GCM cipher used strictly as a JVM/Robolectric fallback when
 * `AndroidKeyStore` is unavailable in unit-test environments.
 */
class InMemoryVaultCipher(
    private val key: SecretKey = generateKey()
) : VaultCipher {

    private val random = SecureRandom()

    override fun encrypt(plaintext: String): String {
        val iv = ByteArray(AesGcmVaultFraming.IV_BYTES)
        random.nextBytes(iv)
        return AesGcmVaultFraming.encrypt(key, plaintext, ivOverride = iv)
    }

    override fun decrypt(ciphertext: String): String? =
        AesGcmVaultFraming.decrypt(key, ciphertext)

    companion object {
        fun generateKey(): SecretKey = KeyGenerator.getInstance("AES").apply {
            init(256)
        }.generateKey()
    }
}

object VaultCrypto {
    private const val TAG = "VaultCrypto"

    @Volatile
    private var cachedCipher: VaultCipher? = null

    fun defaultCipher(): VaultCipher {
        cachedCipher?.let { return it }
        return synchronized(this) {
            cachedCipher ?: createDefaultCipher()
        }
    }

    private fun createDefaultCipher(): VaultCipher {
        val ks = try {
            KeyStore.getInstance(AndroidKeyStoreVaultCipher.KEYSTORE_PROVIDER)
        } catch (_: java.security.KeyStoreException) {
            OrbitLog.w(TAG, "AndroidKeyStore provider unavailable; using in-memory cipher fallback")
            return InMemoryVaultCipher().also { cachedCipher = it }
        } catch (_: java.security.NoSuchProviderException) {
            OrbitLog.w(TAG, "AndroidKeyStore provider unavailable; using in-memory cipher fallback")
            return InMemoryVaultCipher().also { cachedCipher = it }
        }
        val loaded = runCatching { ks.load(null) }.isSuccess
        return if (loaded) {
            AndroidKeyStoreVaultCipher().also { cachedCipher = it }
        } else {
            // Do not cache an ephemeral fallback on transient AndroidKeyStore load failure.
            OrbitLog.w(TAG, "AndroidKeyStore transient load failure; returning uncached Keystore cipher")
            AndroidKeyStoreVaultCipher()
        }
    }
}
