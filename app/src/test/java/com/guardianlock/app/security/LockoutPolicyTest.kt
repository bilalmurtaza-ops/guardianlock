package com.guardianlock.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LockoutPolicyTest {

    @Test
    fun `no lockout below the short-lockout threshold`() {
        for (attempts in 0..4) {
            assertNull("expected no lockout at $attempts attempts", LockoutPolicy.lockoutDurationMs(attempts))
        }
    }

    @Test
    fun `short lockout applies from 5 through 9 attempts`() {
        for (attempts in 5..9) {
            assertEquals(
                "expected short lockout at $attempts attempts",
                LockoutPolicy.SHORT_LOCKOUT_MS,
                LockoutPolicy.lockoutDurationMs(attempts)
            )
        }
    }

    @Test
    fun `long lockout applies from 10 attempts onward`() {
        for (attempts in intArrayOf(10, 11, 25, 1000)) {
            assertEquals(
                "expected long lockout at $attempts attempts",
                LockoutPolicy.LONG_LOCKOUT_MS,
                LockoutPolicy.lockoutDurationMs(attempts)
            )
        }
    }

    @Test
    fun `long lockout is strictly longer than short lockout`() {
        assert(LockoutPolicy.LONG_LOCKOUT_MS > LockoutPolicy.SHORT_LOCKOUT_MS)
    }
}
