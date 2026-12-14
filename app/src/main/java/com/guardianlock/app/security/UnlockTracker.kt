package com.guardianlock.app.security

import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe session unlock tracker.
 *
 * Tracks unlocked packages, optional background grace timestamps for [RelockPolicy],
 * the active foreground package, and the bounded self-unlock gate protecting
 * [com.guardianlock.app.ui.MainActivity] from Recents and stale permission-return bypasses.
 */
class SessionUnlockStore(initialClock: Clock = DefaultJvmClock) {

    companion object {
        const val DEFAULT_PERMISSION_RETURN_TTL_MS = 60_000L
    }

    @Volatile
    private var clock: Clock = initialClock

    internal fun setClock(newClock: Clock) {
        clock = newClock
    }

    private val unlockedApps = ConcurrentHashMap<String, Boolean>()
    private val backgroundedAtElapsedMs = ConcurrentHashMap<String, Long>()
    private val permissionReturnLock = Any()

    @Volatile
    var currentForegroundPackage: String? = null

    @Volatile
    var isScreenOn: Boolean = true

    @Volatile
    var isSelfUnlocked: Boolean = false

    @Volatile
    private var permissionReturnDeadlineElapsedMs: Long = 0L

    fun markAwaitingPermissionReturn(ttlMs: Long = DEFAULT_PERMISSION_RETURN_TTL_MS) {
        synchronized(permissionReturnLock) {
            permissionReturnDeadlineElapsedMs = clock.elapsedRealtimeMs() + ttlMs.coerceAtLeast(0L)
        }
    }

    fun hasValidPermissionReturn(): Boolean = synchronized(permissionReturnLock) {
        val deadline = permissionReturnDeadlineElapsedMs
        deadline > 0L && clock.elapsedRealtimeMs() <= deadline
    }

    fun consumePermissionReturnIfValid(): Boolean = synchronized(permissionReturnLock) {
        val deadline = permissionReturnDeadlineElapsedMs
        permissionReturnDeadlineElapsedMs = 0L
        deadline > 0L && clock.elapsedRealtimeMs() <= deadline
    }

    fun clearPermissionReturn() {
        synchronized(permissionReturnLock) {
            permissionReturnDeadlineElapsedMs = 0L
        }
    }

    fun revokeSelfUnlock() {
        isSelfUnlocked = false
    }

    fun unlock(packageName: String) {
        unlockedApps[packageName] = true
        backgroundedAtElapsedMs.remove(packageName)
    }

    fun lock(packageName: String) {
        unlockedApps.remove(packageName)
        backgroundedAtElapsedMs.remove(packageName)
    }

    fun markForegroundVisible(
        packageName: String,
        nowElapsedMs: Long = clock.elapsedRealtimeMs(),
        policy: RelockPolicy = RelockPolicy.IMMEDIATE,
    ) {
        if (isUnlocked(packageName, nowElapsedMs, policy)) {
            backgroundedAtElapsedMs.remove(packageName)
        }
    }

    fun markBackgrounded(
        packageName: String,
        nowElapsedMs: Long = clock.elapsedRealtimeMs(),
        policy: RelockPolicy = RelockPolicy.IMMEDIATE,
    ) {
        if (!unlockedApps.containsKey(packageName)) return
        when (policy) {
            RelockPolicy.IMMEDIATE -> lock(packageName)
            RelockPolicy.ON_SCREEN_OFF_ONLY -> Unit
            RelockPolicy.GRACE_15_SECONDS,
            RelockPolicy.GRACE_60_SECONDS -> backgroundedAtElapsedMs.putIfAbsent(packageName, nowElapsedMs)
        }
    }

    fun isUnlocked(
        packageName: String,
        nowElapsedMs: Long = clock.elapsedRealtimeMs(),
        policy: RelockPolicy = RelockPolicy.IMMEDIATE,
    ): Boolean {
        if (!unlockedApps.containsKey(packageName)) return false
        val bgAt = backgroundedAtElapsedMs[packageName] ?: return true
        return when (policy) {
            RelockPolicy.ON_SCREEN_OFF_ONLY -> true
            RelockPolicy.IMMEDIATE -> {
                lock(packageName)
                false
            }
            RelockPolicy.GRACE_15_SECONDS,
            RelockPolicy.GRACE_60_SECONDS -> {
                if ((nowElapsedMs - bgAt) >= policy.graceMs) {
                    lock(packageName)
                    false
                } else {
                    true
                }
            }
        }
    }

    /**
     * Retains unlocked apps that remain visible on screen (supporting Split Screen
     * and Pop-up View) and applies [policy] to any unlocked app no longer visible.
     */
    fun retainOnlyUnlocked(
        visiblePackages: Set<String>,
        nowElapsedMs: Long = clock.elapsedRealtimeMs(),
        policy: RelockPolicy = RelockPolicy.IMMEDIATE,
    ) {
        if (unlockedApps.isEmpty()) return
        val keys = unlockedApps.keys.toList()
        for (pkg in keys) {
            if (pkg in visiblePackages) {
                if (isUnlocked(pkg, nowElapsedMs, policy)) {
                    backgroundedAtElapsedMs.remove(pkg)
                }
            } else {
                markBackgrounded(pkg, nowElapsedMs, policy)
            }
        }
    }

    fun lockAll() {
        unlockedApps.clear()
        backgroundedAtElapsedMs.clear()
        currentForegroundPackage = null
        isSelfUnlocked = false
        clearPermissionReturn()
    }
}

/**
 * Process-wide default [SessionUnlockStore] used across Android services and activities.
 */
object UnlockTracker {

    val defaultStore: SessionUnlockStore = SessionUnlockStore(DefaultJvmClock)

    fun configureClock(clock: Clock) {
        defaultStore.setClock(clock)
    }

    var currentForegroundPackage: String?
        get() = defaultStore.currentForegroundPackage
        set(value) {
            defaultStore.currentForegroundPackage = value
        }

    var isScreenOn: Boolean
        get() = defaultStore.isScreenOn
        set(value) {
            defaultStore.isScreenOn = value
        }

    var isSelfUnlocked: Boolean
        get() = defaultStore.isSelfUnlocked
        set(value) {
            defaultStore.isSelfUnlocked = value
        }

    fun markAwaitingPermissionReturn(ttlMs: Long = SessionUnlockStore.DEFAULT_PERMISSION_RETURN_TTL_MS) =
        defaultStore.markAwaitingPermissionReturn(ttlMs)

    fun hasValidPermissionReturn(): Boolean = defaultStore.hasValidPermissionReturn()

    fun consumePermissionReturnIfValid(): Boolean = defaultStore.consumePermissionReturnIfValid()

    fun clearPermissionReturn() = defaultStore.clearPermissionReturn()

    fun revokeSelfUnlock() = defaultStore.revokeSelfUnlock()

    fun unlock(packageName: String) = defaultStore.unlock(packageName)

    fun lock(packageName: String) = defaultStore.lock(packageName)

    fun isUnlocked(
        packageName: String,
        nowElapsedMs: Long? = null,
        policy: RelockPolicy = RelockPolicy.IMMEDIATE,
    ): Boolean = if (nowElapsedMs != null) {
        defaultStore.isUnlocked(packageName, nowElapsedMs, policy)
    } else {
        defaultStore.isUnlocked(packageName, policy = policy)
    }

    fun retainOnlyUnlocked(
        visiblePackages: Set<String>,
        nowElapsedMs: Long? = null,
        policy: RelockPolicy = RelockPolicy.IMMEDIATE,
    ) {
        if (nowElapsedMs != null) {
            defaultStore.retainOnlyUnlocked(visiblePackages, nowElapsedMs, policy)
        } else {
            defaultStore.retainOnlyUnlocked(visiblePackages, policy = policy)
        }
    }

    fun lockAll() = defaultStore.lockAll()
}
