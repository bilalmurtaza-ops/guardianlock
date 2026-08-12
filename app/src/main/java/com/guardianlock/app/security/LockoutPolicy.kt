package com.guardianlock.app.security

/**
 * Pure PIN-lockout escalation policy — deliberately free of any Android
 * framework dependency (no View, no Context) so it's unit-testable in a
 * plain JVM test, unlike [com.guardianlock.app.ui.PinPadController] which
 * owns the Android-side orchestration (CountDownTimer, view state) around it.
 */
object LockoutPolicy {
    const val ATTEMPTS_FOR_SHORT_LOCKOUT = 5
    const val ATTEMPTS_FOR_LONG_LOCKOUT = 10
    const val SHORT_LOCKOUT_MS = 30_000L
    const val LONG_LOCKOUT_MS = 300_000L

    /**
     * Duration (ms) to lock out for, given the total number of failed
     * attempts so far (including the one that just failed). Null means no
     * lockout applies yet — the attempt was just wrong.
     */
    fun lockoutDurationMs(totalFailedAttempts: Int): Long? = when {
        totalFailedAttempts >= ATTEMPTS_FOR_LONG_LOCKOUT -> LONG_LOCKOUT_MS
        totalFailedAttempts >= ATTEMPTS_FOR_SHORT_LOCKOUT -> SHORT_LOCKOUT_MS
        else -> null
    }
}
