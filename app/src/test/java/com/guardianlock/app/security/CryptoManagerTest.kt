package com.guardianlock.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the PBKDF2 hashing at the heart of PIN storage — no
 * Android framework needed, so these run as plain `testDebugUnitTest`.
 */
class CryptoManagerTest {

    // Low iteration count so the test suite stays fast; correctness of the
    // algorithm doesn't depend on the iteration count used.
    private val testIterations = 1_000

    @Test
    fun `correct PIN verifies successfully`() {
        val salt = CryptoManager.generateSalt()
        val hash = CryptoManager.hashPin("1234", salt, testIterations)

        assertTrue(CryptoManager.verifyPin("1234", salt, hash, testIterations))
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
        // This is the exact scenario PreferenceManager's stored-iterations field
        // exists to prevent from silently corrupting real PINs: hashing and
        // verifying MUST use the same iteration count.
        val salt = CryptoManager.generateSalt()
        val hash = CryptoManager.hashPin("1234", salt, 1_000)

        assertFalse(CryptoManager.verifyPin("1234", salt, hash, 2_000))
    }

    @Test
    fun `verification succeeds when the correct historical iteration count is supplied`() {
        val salt = CryptoManager.generateSalt()
        val hash = CryptoManager.hashPin("1234", salt, 1_000)

        assertTrue(CryptoManager.verifyPin("1234", salt, hash, 1_000))
    }

    @Test
    fun `default iteration count meets a modern minimum bar`() {
        // Regression guard: catches an accidental downgrade of DEFAULT_ITERATIONS.
        assertTrue(CryptoManager.DEFAULT_ITERATIONS >= 100_000)
    }
}
