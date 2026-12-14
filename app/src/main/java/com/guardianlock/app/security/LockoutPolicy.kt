package com.guardianlock.app.security

/**
 * Progressive PIN-lockout escalation policy.
 *
 * Pure JVM policy shared by [LockoutManager] and unit tests without any
 * Android framework dependency.
 */
object LockoutPolicy {
    const val ATTEMPTS_FOR_SHORT_LOCKOUT = 5
    const val ATTEMPTS_FOR_MEDIUM_LOCKOUT = 8
    const val ATTEMPTS_FOR_LONG_LOCKOUT = 10
    const val ATTEMPTS_FOR_EXTENDED_LOCKOUT = 15

    const val SHORT_LOCKOUT_MS = 30_000L
    const val MEDIUM_LOCKOUT_MS = 120_000L
    const val LONG_LOCKOUT_MS = 300_000L
    const val EXTENDED_LOCKOUT_MS = 900_000L

    /**
     * Returns the lockout duration (ms) for [totalFailedAttempts] (inclusive of the
     * just-failed attempt), or `null` if no cooldown applies yet.
     */
    fun lockoutDurationMs(totalFailedAttempts: Int): Long? = when {
        totalFailedAttempts >= ATTEMPTS_FOR_EXTENDED_LOCKOUT -> EXTENDED_LOCKOUT_MS
        totalFailedAttempts >= ATTEMPTS_FOR_LONG_LOCKOUT -> LONG_LOCKOUT_MS
        totalFailedAttempts >= ATTEMPTS_FOR_MEDIUM_LOCKOUT -> MEDIUM_LOCKOUT_MS
        totalFailedAttempts >= ATTEMPTS_FOR_SHORT_LOCKOUT -> SHORT_LOCKOUT_MS
        else -> null
    }

    /** Number of remaining wrong attempts before the first lockout triggers. */
    fun attemptsUntilNextLockout(currentFailedAttempts: Int): Int =
        (ATTEMPTS_FOR_SHORT_LOCKOUT - currentFailedAttempts).coerceAtLeast(0)
}
