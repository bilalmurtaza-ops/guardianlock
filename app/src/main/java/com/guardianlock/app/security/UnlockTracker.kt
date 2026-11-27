package com.guardianlock.app.security

import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks which apps the user has unlocked via PIN in this session.
 * Unlocks persist until the user explicitly leaves: goes home, switches
 * to another app, or turns the screen off. No timeout — the
 * currentForegroundPackage and visible-window checks prevent re-locking
 * during internal navigation or split-screen usage.
 */
object UnlockTracker {

    private val unlockedApps = ConcurrentHashMap<String, Boolean>()

    /** Shared with LockAccessibilityService + AppLockService (screen-off). */
    @Volatile
    var currentForegroundPackage: String? = null

    /**
     * Updated by LockAccessibilityService and AppLockService's screen receivers.
     * Polling skips work while false so no battery is wasted with screen off.
     */
    @Volatile
    var isScreenOn: Boolean = true

    /**
     * Guards MainActivity against Recents / back-stack bypass: MainActivity
     * verifies this is true in onStart(), otherwise redirects to PinSetupActivity.
     */
    @Volatile
    var isSelfUnlocked: Boolean = false

    /**
     * Set right before PermsFragment launches a system Settings screen so returning
     * to MainActivity does not force the user to re-enter their PIN mid-setup.
     */
    @Volatile
    var awaitingPermissionReturn: Boolean = false

    fun unlock(packageName: String) {
        unlockedApps[packageName] = true
    }

    fun lock(packageName: String) {
        unlockedApps.remove(packageName)
    }

    fun isUnlocked(packageName: String): Boolean {
        return unlockedApps.containsKey(packageName)
    }

    /**
     * Keeps only unlocked apps that are currently visible on screen (supports
     * Samsung Split Screen / Pop-up View without locking a visible app, while
     * immediately re-locking any app that left the screen).
     */
    fun retainOnlyUnlocked(visiblePackages: Set<String>) {
        if (unlockedApps.isEmpty()) return
        val iterator = unlockedApps.keys.iterator()
        while (iterator.hasNext()) {
            val pkg = iterator.next()
            if (pkg !in visiblePackages) {
                iterator.remove()
            }
        }
    }

    fun lockAll() {
        unlockedApps.clear()
        currentForegroundPackage = null
        isSelfUnlocked = false
    }
}
