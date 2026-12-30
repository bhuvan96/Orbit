package com.orbit.launcher.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class EncryptedOrbitBackupEnvelope(
    val format: String = BackupCrypto.FORMAT_ID,
    val version: Int = BackupCrypto.ENVELOPE_VERSION,
    val kdf: String = BackupCrypto.KDF_ALG,
    val iterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
    val saltB64: String,
    val ivB64: String,
    val ciphertextB64: String,
    val exportedAtMs: Long = 0L
)

/**
 * Pure-JVM password-based backup encryption using PBKDF2WithHmacSHA256 (310k iterations)
 * and AES-256-GCM (128-bit auth tag) with v2 header AAD binding. Safe for both Android
 * runtime and JVM unit tests. Reads legacy v1 envelopes cleanly.
 */
object BackupCrypto {

    const val FORMAT_ID = "orbit-encrypted-backup"
    const val LEGACY_ENVELOPE_VERSION = 1
    const val ENVELOPE_VERSION = 2
    const val KDF_ALG = "PBKDF2WithHmacSHA256"
    const val DEFAULT_ITERATIONS = 310_000
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 1_000_000
    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val KEY_BITS = 256
    const val TAG_BITS = 128
    const val MIN_PASSPHRASE_LENGTH = 6

    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val secureRandom = SecureRandom()

    fun isEncryptedEnvelope(raw: String): Boolean {
        if (raw.length < 32 || !raw.contains("\"$FORMAT_ID\"")) return false
        return runCatching {
            val env = json.decodeFromString<EncryptedOrbitBackupEnvelope>(raw)
            env.format == FORMAT_ID &&
                (env.version == LEGACY_ENVELOPE_VERSION || env.version == ENVELOPE_VERSION)
        }.getOrDefault(false)
    }

    fun encrypt(
        plaintext: String,
        passphrase: CharArray,
        nowMs: Long = System.currentTimeMillis(),
        iterations: Int = DEFAULT_ITERATIONS
    ): String {
        require(passphrase.size >= MIN_PASSPHRASE_LENGTH) {
            "Passphrase must be at least $MIN_PASSPHRASE_LENGTH characters"
        }
        val safeIterations = iterations.coerceIn(MIN_ITERATIONS, MAX_ITERATIONS)
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val enc = Base64.getEncoder()
        val saltB64 = enc.encodeToString(salt)
        val ivB64 = enc.encodeToString(iv)
        val keyBytes = deriveKey(passphrase, salt, safeIterations)
        return try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(TAG_BITS, iv)
            )
            cipher.updateAAD(
                buildAad(
                    format = FORMAT_ID,
                    version = ENVELOPE_VERSION,
                    kdf = KDF_ALG,
                    iterations = safeIterations,
                    saltB64 = saltB64,
                    exportedAtMs = nowMs
                )
            )
            val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val envelope = EncryptedOrbitBackupEnvelope(
                format = FORMAT_ID,
                version = ENVELOPE_VERSION,
                kdf = KDF_ALG,
                iterations = safeIterations,
                saltB64 = saltB64,
                ivB64 = ivB64,
                ciphertextB64 = enc.encodeToString(ct),
                exportedAtMs = nowMs
            )
            json.encodeToString(envelope)
        } finally {
            keyBytes.fill(0)
        }
    }

    fun decrypt(rawEnvelope: String, passphrase: CharArray): String? {
        if (passphrase.isEmpty()) return null
        val envelope = runCatching {
            json.decodeFromString<EncryptedOrbitBackupEnvelope>(rawEnvelope)
        }.getOrNull() ?: return null
        if (envelope.format != FORMAT_ID) return null
        if (envelope.version != LEGACY_ENVELOPE_VERSION && envelope.version != ENVELOPE_VERSION) return null
        if (envelope.kdf != KDF_ALG) return null
        if (envelope.iterations !in MIN_ITERATIONS..MAX_ITERATIONS) return null

        val dec = Base64.getDecoder()
        val salt = runCatching { dec.decode(envelope.saltB64) }.getOrNull() ?: return null
        val iv = runCatching { dec.decode(envelope.ivB64) }.getOrNull() ?: return null
        val ciphertext = runCatching { dec.decode(envelope.ciphertextB64) }.getOrNull() ?: return null
        if (salt.size != SALT_BYTES || iv.size != IV_BYTES || ciphertext.size < TAG_BITS / 8) return null

        val keyBytes = runCatching { deriveKey(passphrase, salt, envelope.iterations) }.getOrNull() ?: return null
        return try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(TAG_BITS, iv)
            )
            if (envelope.version == ENVELOPE_VERSION) {
                cipher.updateAAD(
                    buildAad(
                        format = envelope.format,
                        version = envelope.version,
                        kdf = envelope.kdf,
                        iterations = envelope.iterations,
                        saltB64 = envelope.saltB64,
                        exportedAtMs = envelope.exportedAtMs
                    )
                )
            }
            val plain = cipher.doFinal(ciphertext)
            plain.toString(Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        } finally {
            keyBytes.fill(0)
        }
    }

    private fun buildAad(
        format: String,
        version: Int,
        kdf: String,
        iterations: Int,
        saltB64: String,
        exportedAtMs: Long
    ): ByteArray = "$format|$version|$kdf|$iterations|$saltB64|$exportedAtMs".toByteArray(Charsets.UTF_8)

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(KDF_ALG)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
