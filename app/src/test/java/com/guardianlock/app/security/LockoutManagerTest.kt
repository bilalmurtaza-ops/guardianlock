package com.guardianlock.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockoutManagerTest {

    private class FakeClock(
        var elapsedMs: Long = 10_000L,
        var wallMs: Long = 1_700_000_000_000L,
        var boot: Int = 1,
    ) : Clock {
        override fun elapsedRealtimeMs(): Long = elapsedMs
        override fun currentTimeMillis(): Long = wallMs
        override fun bootCount(): Int = boot
    }

    private class InMemoryLockoutStore : LockoutStateStore {
        var state: LockoutState = LockoutState()
        var writeCalls = 0
        override fun readLockoutState(): LockoutState = state
        override fun writeLockoutState(state: LockoutState) {
            writeCalls++
            this.state = state
        }
    }

    @Test
    fun `advancing or rewinding device wall clock does not bypass active lockout`() {
        val clock = FakeClock(elapsedMs = 5_000L, wallMs = 1_700_000_000_000L, boot = 3)
        val manager = LockoutManager(InMemoryLockoutStore(), clock)

        repeat(4) { idx ->
            val outcome = manager.recordFailedAttempt()
            assertEquals(LockoutOutcome.Failed(4 - idx), outcome)
            assertFalse(manager.isLockedOut())
        }

        val lockoutOutcome = manager.recordFailedAttempt()
        assertEquals(LockoutOutcome.LockedOut(LockoutPolicy.SHORT_LOCKOUT_MS), lockoutOutcome)
        assertTrue(manager.isLockedOut())

        // User advances wall clock forward by 2 hours while only 1 second of uptime passed
        clock.wallMs += 7_200_000L
        clock.elapsedMs += 1_000L
        assertEquals(29_000L, manager.remainingLockoutMs())
        assertTrue(manager.isLockedOut())

        // Rewinding wall clock backward also has no effect
        clock.wallMs -= 86_400_000L
        assertEquals(29_000L, manager.remainingLockoutMs())

        // Expires strictly once monotonic uptime completes
        clock.elapsedMs += 29_000L
        assertEquals(0L, manager.remainingLockoutMs())
        assertFalse(manager.isLockedOut())
    }

    @Test
    fun `rebooting device does not clear active lockout cooldown`() {
        val clock = FakeClock(elapsedMs = 50_000L, boot = 7)
        val store = InMemoryLockoutStore()
        val manager = LockoutManager(store, clock)

        // Trigger 10-attempt long lockout (5 minutes = 300_000ms)
        repeat(10) { manager.recordFailedAttempt() }
        assertEquals(LockoutPolicy.LONG_LOCKOUT_MS, manager.remainingLockoutMs())

        // Device reboots: bootCount increments and elapsedRealtime restarts near zero
        clock.boot = 8
        clock.elapsedMs = 2_000L

        assertEquals(LockoutPolicy.LONG_LOCKOUT_MS - 2_000L, manager.remainingLockoutMs())
        assertTrue(manager.isLockedOut())

        // Once uptime reaches full lockout duration, cooldown clears
        clock.elapsedMs = LockoutPolicy.LONG_LOCKOUT_MS
        assertEquals(0L, manager.remainingLockoutMs())
        assertFalse(manager.isLockedOut())
    }

    @Test
    fun `resetOnSuccess clears failed attempts and active lockout`() {
        val clock = FakeClock(elapsedMs = 1_000L)
        val store = InMemoryLockoutStore()
        val manager = LockoutManager(store, clock)

        repeat(5) { manager.recordFailedAttempt() }
        assertTrue(manager.isLockedOut())

        manager.resetOnSuccess()
        assertFalse(manager.isLockedOut())
        assertEquals(0L, manager.remainingLockoutMs())
        assertEquals(0, store.state.failedAttempts)
    }

    @Test
    fun `resetOnSuccess skips storage write when lockout state is already clean`() {
        val clock = FakeClock(elapsedMs = 1_000L)
        val store = InMemoryLockoutStore()
        val manager = LockoutManager(store, clock)

        manager.resetOnSuccess()
        assertEquals(0, store.writeCalls)

        manager.recordFailedAttempt()
        assertEquals(1, store.writeCalls)

        manager.resetOnSuccess()
        assertEquals(2, store.writeCalls)

        manager.resetOnSuccess()
        assertEquals(2, store.writeCalls)
    }
}
