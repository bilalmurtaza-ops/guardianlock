package com.guardianlock.app.security

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Handles PIN key derivation and constant-time verification using PBKDF2WithHmacSHA256.
 *
 * The iteration count is stored alongside every derived hash so [DEFAULT_ITERATIONS]
 * can be raised in future releases while legacy hashes continue to verify and upgrade
 * transparently upon the next successful authentication.
 */
object CryptoManager {

    private const val ALGORITHM = "PBKDF2WithHmacSHA256"

    /** Iteration count for newly-created or rehashed PINs (OWASP 2023+ PBKDF2-HMAC-SHA256 floor). */
    const val DEFAULT_ITERATIONS = 210_000

    /** Iteration count implied by legacy installs prior to explicit iteration persistence. */
    const val LEGACY_ITERATIONS = 120_000

    /** Minimum acceptable iteration count enforced on all derivations. */
    const val MIN_ITERATIONS = 100_000

    /** Minimum salt size in bytes. */
    const val MIN_SALT_LENGTH = 16

    private const val KEY_LENGTH_BITS = 256
    private const val SALT_LENGTH_BYTES = 32

    private val secureRandom = SecureRandom()

    fun generateSalt(): ByteArray {
        val salt = ByteArray(SALT_LENGTH_BYTES)
        secureRandom.nextBytes(salt)
        return salt
    }

    fun hashPin(pin: CharArray, salt: ByteArray, iterations: Int = DEFAULT_ITERATIONS): ByteArray {
        require(pin.isNotEmpty()) { "PIN must not be empty" }
        require(salt.size >= MIN_SALT_LENGTH) { "Salt must be at least $MIN_SALT_LENGTH bytes" }
        require(iterations >= MIN_ITERATIONS) { "Iterations must be at least $MIN_ITERATIONS" }

        val spec = PBEKeySpec(pin, salt, iterations, KEY_LENGTH_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(ALGORITHM)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun hashPin(pin: String, salt: ByteArray, iterations: Int = DEFAULT_ITERATIONS): ByteArray {
        val chars = pin.toCharArray()
        return try {
            hashPin(chars, salt, iterations)
        } finally {
            chars.fill('\u0000')
        }
    }

    fun verifyPin(
        pin: CharArray,
        salt: ByteArray,
        expectedHash: ByteArray,
        iterations: Int,
    ): Boolean {
        if (pin.isEmpty() || salt.size < MIN_SALT_LENGTH || expectedHash.isEmpty() || iterations < MIN_ITERATIONS) {
            return false
        }
        val actualHash = hashPin(pin, salt, iterations)
        return try {
            MessageDigest.isEqual(actualHash, expectedHash)
        } finally {
            actualHash.fill(0)
        }
    }

    fun verifyPin(
        pin: String,
        salt: ByteArray,
        expectedHash: ByteArray,
        iterations: Int,
    ): Boolean {
        val chars = pin.toCharArray()
        return try {
            verifyPin(chars, salt, expectedHash, iterations)
        } finally {
            chars.fill('\u0000')
        }
    }

    fun needsRehash(storedIterations: Int): Boolean = storedIterations < DEFAULT_ITERATIONS
}
