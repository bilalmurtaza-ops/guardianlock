package com.guardianlock.app.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for PBKDF2-HMAC-SHA256 PIN derivation, constant-time
 * verification, buffer hygiene, and legacy iteration upgrade detection.
 */
class CryptoManagerTest {

    private val testIterations = CryptoManager.MIN_ITERATIONS

    @Test
    fun `correct PIN verifies successfully`() {
        val salt = CryptoManager.generateSalt()
        val hash = CryptoManager.hashPin("1234", salt, testIterations)

        assertTrue(CryptoManager.verifyPin("1234", salt, hash, testIterations))
    }

    @Test
    fun `charArray overload derives identical hash and verifies`() {
        val salt = CryptoManager.generateSalt()
        val expected = CryptoManager.hashPin("582914", salt, testIterations)
        val chars = "582914".toCharArray()

        val actual = CryptoManager.hashPin(chars, salt, testIterations)
        assertArrayEquals(expected, actual)
        assertTrue(CryptoManager.verifyPin(chars, salt, expected, testIterations))
    }

    @Test
    fun `wrong PIN is rejected`() {
        val salt = CryptoManager.generateSalt()
        val hash = CryptoManager.hashPin("1234", salt, testIterations)

        assertFalse(CryptoManager.verifyPin("9999", salt, hash, testIterations))
    }

    @Test
    fun `same PIN with different salts produces different hashes`() {
        val saltA = CryptoManager.generateSalt()
        val saltB = CryptoManager.generateSalt()

        val hashA = CryptoManager.hashPin("1234", saltA, testIterations)
        val hashB = CryptoManager.hashPin("1234", saltB, testIterations)

        assertNotEquals(hashA.toList(), hashB.toList())
    }

    @Test
    fun `generateSalt produces distinct output across calls`() {
        val salts = List(20) { CryptoManager.generateSalt().toList() }
        assertEquals(salts.size, salts.toSet().size)
    }

    @Test
    fun `verification fails against a hash produced with a different iteration count`() {
        val salt = CryptoManager.generateSalt()
        val hash = CryptoManager.hashPin("1234", salt, CryptoManager.LEGACY_ITERATIONS)

        assertFalse(CryptoManager.verifyPin("1234", salt, hash, CryptoManager.DEFAULT_ITERATIONS))
    }

    @Test
    fun `verification succeeds when the historical iteration count is supplied`() {
        val salt = CryptoManager.generateSalt()
        val hash = CryptoManager.hashPin("1234", salt, CryptoManager.LEGACY_ITERATIONS)

        assertTrue(CryptoManager.verifyPin("1234", salt, hash, CryptoManager.LEGACY_ITERATIONS))
    }

    @Test
    fun `hashPin enforces non-empty PIN, minimum salt, and minimum iterations`() {
        val validSalt = CryptoManager.generateSalt()
        val shortSalt = ByteArray(8)

        assertThrows(IllegalArgumentException::class.java) {
            CryptoManager.hashPin("", validSalt, testIterations)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CryptoManager.hashPin("1234", shortSalt, testIterations)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CryptoManager.hashPin("1234", validSalt, CryptoManager.MIN_ITERATIONS - 1)
        }
    }

    @Test
    fun `needsRehash flags legacy hashes below default iteration count`() {
        assertTrue(CryptoManager.needsRehash(CryptoManager.LEGACY_ITERATIONS))
        assertFalse(CryptoManager.needsRehash(CryptoManager.DEFAULT_ITERATIONS))
        assertTrue(CryptoManager.DEFAULT_ITERATIONS >= 210_000)
    }
}
