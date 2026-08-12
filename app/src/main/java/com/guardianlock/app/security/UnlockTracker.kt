package com.guardianlock.app.security

import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks which apps the user has unlocked via PIN in this session.
 * Unlocks persist until the user explicitly leaves: goes home, switches
 * to another app, or turns the screen off.  No timeout — the
 * currentForegroundPackage check in the accessibility service prevents
 * re-locking during internal navigation.
 */
object UnlockTracker {

    private val unlockedApps = ConcurrentHashMap<String, Boolean>()

    /** Shared with LockAccessibilityService + AppLockService (screen-off). */
    @Volatile
    var currentForegroundPackage: String? = null

    fun unlock(packageName: String) {
        unlockedApps[packageName] = true
    }

    fun lock(packageName: String) {
        unlockedApps.remove(packageName)
    }

    fun isUnlocked(packageName: String): Boolean {
        return unlockedApps.containsKey(packageName)
    }

    fun lockAll() {
        unlockedApps.clear()
        currentForegroundPackage = null
    }
}
