package com.guardianlock.app.security

/**
 * Controls how long an unlocked app remains unlocked after leaving the foreground
 * (note: turning the screen off ALWAYS re-locks every app immediately regardless of policy).
 */
enum class RelockPolicy(val storageKey: String, val graceMs: Long) {
    IMMEDIATE("immediate", 0L),
    GRACE_10_SECONDS("grace_10s", 10_000L),
    GRACE_15_SECONDS("grace_15s", 15_000L),
    GRACE_30_SECONDS("grace_30s", 30_000L),
    GRACE_60_SECONDS("grace_60s", 60_000L),
    GRACE_5_MINUTES("grace_5m", 300_000L),
    GRACE_15_MINUTES("grace_15m", 900_000L),
    ON_SCREEN_OFF_ONLY("screen_off_only", Long.MAX_VALUE),
    ;

    val isImmediate: Boolean
        get() = this == IMMEDIATE

    val isScreenOffOnly: Boolean
        get() = this == ON_SCREEN_OFF_ONLY

    val isGraceTimed: Boolean
        get() = !isImmediate && !isScreenOffOnly

    companion object {
        fun fromStorageKey(key: String?): RelockPolicy =
            entries.firstOrNull { it.storageKey == key } ?: IMMEDIATE
    }
}
