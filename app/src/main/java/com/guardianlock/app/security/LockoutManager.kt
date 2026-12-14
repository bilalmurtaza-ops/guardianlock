package com.guardianlock.app.security

/**
 * Persistent lockout snapshot anchored to monotonic uptime and OS boot generation
 * so neither advancing the system wall clock nor rebooting resets an active cooldown.
 */
data class LockoutState(
    val failedAttempts: Int = 0,
    val lockoutDurationMs: Long = 0L,
    val lockoutUntilElapsedMs: Long = 0L,
    val lockoutBootCount: Int = -1,
)

interface LockoutStateStore {
    fun readLockoutState(): LockoutState
    fun writeLockoutState(state: LockoutState)
}

sealed class LockoutOutcome {
    data class Failed(val attemptsRemaining: Int) : LockoutOutcome()
    data class LockedOut(val durationMs: Long) : LockoutOutcome()
}

/**
 * Shared tamper-resistant lockout state machine used by all PIN verification surfaces
 * ([com.guardianlock.app.ui.PinPadController] and [com.guardianlock.app.ui.AuthFragment]).
 */
class LockoutManager(
    private val store: LockoutStateStore,
    private val clock: Clock,
) {
    private companion object {
        val CLEAN_STATE = LockoutState()
    }

    private val lock = Any()

    fun remainingLockoutMs(): Long = synchronized(lock) {
        val state = store.readLockoutState()
        if (state.lockoutDurationMs <= 0L) return@synchronized 0L

        val nowElapsed = clock.elapsedRealtimeMs().coerceAtLeast(0L)
        val remaining = if (state.lockoutBootCount == clock.bootCount()) {
            state.lockoutUntilElapsedMs - nowElapsed
        } else {
            // Device rebooted while a lockout was active: require waiting the full
            // cooldown against the new boot's monotonic uptime.
            state.lockoutDurationMs - nowElapsed
        }
        remaining.coerceIn(0L, state.lockoutDurationMs)
    }

    fun isLockedOut(): Boolean = remainingLockoutMs() > 0L

    fun recordFailedAttempt(): LockoutOutcome = synchronized(lock) {
        val current = store.readLockoutState()
        val attempts = current.failedAttempts + 1
        val durationMs = LockoutPolicy.lockoutDurationMs(attempts)
        if (durationMs != null) {
            val nowElapsed = clock.elapsedRealtimeMs().coerceAtLeast(0L)
            store.writeLockoutState(
                LockoutState(
                    failedAttempts = attempts,
                    lockoutDurationMs = durationMs,
                    lockoutUntilElapsedMs = nowElapsed + durationMs,
                    lockoutBootCount = clock.bootCount(),
                ),
            )
            LockoutOutcome.LockedOut(durationMs)
        } else {
            store.writeLockoutState(
                LockoutState(
                    failedAttempts = attempts,
                    lockoutDurationMs = 0L,
                    lockoutUntilElapsedMs = 0L,
                    lockoutBootCount = -1,
                ),
            )
            LockoutOutcome.Failed(LockoutPolicy.attemptsUntilNextLockout(attempts))
        }
    }

    fun resetOnSuccess() = synchronized(lock) {
        if (store.readLockoutState() != CLEAN_STATE) {
            store.writeLockoutState(CLEAN_STATE)
        }
    }
}
