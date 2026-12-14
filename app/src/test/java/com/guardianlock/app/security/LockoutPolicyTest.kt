package com.guardianlock.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockoutPolicyTest {

    @Test
    fun `no lockout below the short-lockout threshold`() {
        for (attempts in 0..4) {
            assertNull("expected no lockout at $attempts attempts", LockoutPolicy.lockoutDurationMs(attempts))
        }
    }

    @Test
    fun `short lockout applies from 5 through 7 attempts`() {
        for (attempts in 5..7) {
            assertEquals(
                "expected short lockout at $attempts attempts",
                LockoutPolicy.SHORT_LOCKOUT_MS,
                LockoutPolicy.lockoutDurationMs(attempts),
            )
        }
    }

    @Test
    fun `medium lockout applies for 8 and 9 attempts`() {
        for (attempts in 8..9) {
            assertEquals(
                "expected medium lockout at $attempts attempts",
                LockoutPolicy.MEDIUM_LOCKOUT_MS,
                LockoutPolicy.lockoutDurationMs(attempts),
            )
        }
    }

    @Test
    fun `long lockout applies from 10 through 14 attempts`() {
        for (attempts in 10..14) {
            assertEquals(
                "expected long lockout at $attempts attempts",
                LockoutPolicy.LONG_LOCKOUT_MS,
                LockoutPolicy.lockoutDurationMs(attempts),
            )
        }
    }

    @Test
    fun `extended lockout applies from 15 attempts onward`() {
        for (attempts in intArrayOf(15, 16, 25, 1000)) {
            assertEquals(
                "expected extended lockout at $attempts attempts",
                LockoutPolicy.EXTENDED_LOCKOUT_MS,
                LockoutPolicy.lockoutDurationMs(attempts),
            )
        }
    }

    @Test
    fun `lockout tiers escalate strictly`() {
        assertTrue(LockoutPolicy.MEDIUM_LOCKOUT_MS > LockoutPolicy.SHORT_LOCKOUT_MS)
        assertTrue(LockoutPolicy.LONG_LOCKOUT_MS > LockoutPolicy.MEDIUM_LOCKOUT_MS)
        assertTrue(LockoutPolicy.EXTENDED_LOCKOUT_MS > LockoutPolicy.LONG_LOCKOUT_MS)
    }

    @Test
    fun `attemptsUntilNextLockout counts down accurately and clamps at zero`() {
        assertEquals(5, LockoutPolicy.attemptsUntilNextLockout(0))
        assertEquals(1, LockoutPolicy.attemptsUntilNextLockout(4))
        assertEquals(0, LockoutPolicy.attemptsUntilNextLockout(5))
        assertEquals(0, LockoutPolicy.attemptsUntilNextLockout(12))
    }
}
