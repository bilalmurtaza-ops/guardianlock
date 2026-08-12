package com.guardianlock.app.security

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Handles PIN hashing using PBKDF2WithHmacSHA256.
 *
 * The iteration count is a parameter, not a fixed assumption baked into
 * every hash: callers must persist whatever count was used to produce a
 * given hash (see [com.guardianlock.app.data.PreferenceManager]) and pass
 * that same count back into [verifyPin]. That's what lets [DEFAULT_ITERATIONS]
 * be raised later — to keep pace with hardware getting faster at brute-forcing
 * — without invalidating every PIN created under the old count.
 */
object CryptoManager {

    private const val ALGORITHM = "PBKDF2WithHmacSHA256"

    /** Iteration count for newly-created PINs. OWASP's 2023 minimum for PBKDF2-HMAC-SHA256. */
    const val DEFAULT_ITERATIONS = 210_000

    private const val KEY_LENGTH = 256
    private const val SALT_LENGTH = 32

    fun generateSalt(): ByteArray {
        val salt = ByteArray(SALT_LENGTH)
        SecureRandom().nextBytes(salt)
        return salt
    }

    fun hashPin(pin: String, salt: ByteArray, iterations: Int = DEFAULT_ITERATIONS): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_LENGTH)
        try {
            val factory = SecretKeyFactory.getInstance(ALGORITHM)
            return factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun verifyPin(pin: String, salt: ByteArray, expectedHash: ByteArray, iterations: Int): Boolean {
        val actualHash = hashPin(pin, salt, iterations)
        // Constant-time comparison to prevent timing attacks
        return MessageDigest.isEqual(actualHash, expectedHash)
    }
}
