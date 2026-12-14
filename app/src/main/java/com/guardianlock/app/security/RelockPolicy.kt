package com.guardianlock.app.security

/**
 * Controls how long an unlocked app remains unlocked after leaving the foreground
 * (note: turning the screen off ALWAYS re-locks every app immediately regardless of policy).
 */
enum class RelockPolicy(val storageKey: String, val graceMs: Long) {
    IMMEDIATE("immediate", 0L),
    GRACE_15_SECONDS("grace_15s", 15_000L),
    GRACE_60_SECONDS("grace_60s", 60_000L),
    ON_SCREEN_OFF_ONLY("screen_off_only", Long.MAX_VALUE),
    ;

    companion object {
        fun fromStorageKey(key: String?): RelockPolicy =
            entries.firstOrNull { it.storageKey == key } ?: IMMEDIATE
    }
}
