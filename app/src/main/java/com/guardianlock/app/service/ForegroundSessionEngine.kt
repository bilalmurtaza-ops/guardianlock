package com.guardianlock.app.service

import com.guardianlock.app.security.RelockPolicy
import com.guardianlock.app.security.SessionUnlockStore
import com.guardianlock.app.security.UnlockTracker
import com.guardianlock.app.service.PackageClassifier.Classification

/**
 * Pure-JVM session state machine for foreground app locking.
 *
 * Handles overlay and launcher transition races across Android OEM skins:
 * - Ephemeral overlays (Circle to Search, Song Search, Gemini, screenshot toolbars)
 *   often trigger a brief launcher event during nav-bar gestures and occlude the
 *   underlying app window in `AccessibilityService.windows` while active.
 * - Launcher locks are deferred by [LAUNCHER_LOCK_GRACE_MS] and cancelled immediately if
 *   a transient overlay appears, preventing premature re-locking of the app underneath.
 * - While a transient overlay is active or within [OVERLAY_DISMISS_SETTLE_MS] of closing,
 *   empty/transitional window snapshots never wipe [SessionUnlockStore] and never dismiss
 *   an active lock screen.
 */
class ForegroundSessionEngine(
    private val unlockStore: SessionUnlockStore = UnlockTracker.defaultStore,
) {

    companion object {
        const val LAUNCHER_LOCK_GRACE_MS = 350L
        const val OVERLAY_DISMISS_SETTLE_MS = 700L
        const val MAX_TRACKED_PACKAGES = 128
        private const val SETTINGS_PACKAGE = "com.android.settings"
    }

    sealed class Action {
        data object None : Action()
        data class ShowLock(val packageName: String) : Action()
        data object DismissOverlay : Action()
        data class ScheduleLauncherLock(val delayMs: Long) : Action()
        data class DismissAndScheduleLauncherLock(val delayMs: Long) : Action()
    }

    private val stateLock = Any()

    private val lastActivityClassByPackage = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_TRACKED_PACKAGES
    }

    @Volatile
    private var transientOverlayActive = false

    @Volatile
    private var lastTransientOverlayEventMs = 0L

    private var pendingLauncherLockPackage: String? = null
    private var pendingLauncherLockDueMs = 0L

    fun isTransientOverlayActive(nowMs: Long): Boolean {
        if (transientOverlayActive) return true
        val lastEvent = lastTransientOverlayEventMs
        return lastEvent > 0L && (nowMs - lastEvent) < OVERLAY_DISMISS_SETTLE_MS
    }

    fun getLastActivityClass(packageName: String): String? = synchronized(stateLock) {
        lastActivityClassByPackage[packageName]
    }

    fun getTrackedActivityClassCount(): Int = synchronized(stateLock) {
        lastActivityClassByPackage.size
    }

    fun reset() {
        synchronized(stateLock) {
            lastActivityClassByPackage.clear()
            transientOverlayActive = false
            lastTransientOverlayEventMs = 0L
            cancelPendingLauncherLock()
        }
    }

    fun onPackageRemoved(packageName: String) {
        synchronized(stateLock) {
            lastActivityClassByPackage.remove(packageName)
            if (pendingLauncherLockPackage == packageName) {
                cancelPendingLauncherLock()
            }
        }
        unlockStore.lock(packageName)
    }

    fun onWindowStateChanged(
        packageName: String,
        className: String?,
        isOverlayWindow: Boolean,
        visibleAppPackages: Set<String>,
        hasActiveTransientOverlay: Boolean,
        nowMs: Long,
        selfPackage: String,
        launcherPackages: Set<String>,
        lockedApps: Set<String>,
        currentlyShowingOverlayPackage: String?,
        imePackages: Set<String> = emptySet(),
        relockPolicy: RelockPolicy = RelockPolicy.IMMEDIATE,
    ): Action = synchronized(stateLock) {
        if (!PackageClassifier.isGenericUiClassName(className) && className != null) {
            lastActivityClassByPackage[packageName] = className
        }

        val effectiveClass = if (!PackageClassifier.isGenericUiClassName(className)) {
            className
        } else {
            lastActivityClassByPackage[packageName]
        }

        val underlyingVisible = unlockStore.currentForegroundPackage?.let {
            it in visibleAppPackages
        } ?: false

        val classification = PackageClassifier.classify(
            packageName = packageName,
            className = effectiveClass,
            selfPackageName = selfPackage,
            launcherPackages = launcherPackages,
            lockedApps = lockedApps,
            isOverlayWindow = isOverlayWindow,
            underlyingAppStillVisible = underlyingVisible,
            imePackages = imePackages,
        )

        when (classification) {
            Classification.SELF,
            Classification.ALWAYS_IGNORE_SYSTEM -> Action.None

            Classification.TRANSIENT_OVERLAY -> {
                transientOverlayActive = true
                lastTransientOverlayEventMs = nowMs
                cancelPendingLauncherLock()
                Action.None
            }

            Classification.LAUNCHER -> {
                if (hasActiveTransientOverlay || isTransientOverlayActive(nowMs)) {
                    // Never dismiss an active lock prompt on a transient-overlay launcher flash.
                    Action.None
                } else {
                    val current = unlockStore.currentForegroundPackage
                    if (current != null && current !in launcherPackages) {
                        pendingLauncherLockPackage = current
                        pendingLauncherLockDueMs = nowMs + LAUNCHER_LOCK_GRACE_MS
                        if (currentlyShowingOverlayPackage != null) {
                            Action.DismissAndScheduleLauncherLock(LAUNCHER_LOCK_GRACE_MS)
                        } else {
                            Action.ScheduleLauncherLock(LAUNCHER_LOCK_GRACE_MS)
                        }
                    } else if (currentlyShowingOverlayPackage != null) {
                        Action.DismissOverlay
                    } else {
                        Action.None
                    }
                }
            }

            Classification.REGULAR_APP -> {
                if (!hasActiveTransientOverlay) {
                    transientOverlayActive = false
                }

                if (packageName != selfPackage && packageName != SETTINGS_PACKAGE) {
                    unlockStore.clearPermissionReturn()
                }

                val pendingPkg = pendingLauncherLockPackage
                if (pendingPkg != null) {
                    if (packageName != pendingPkg && pendingPkg !in visibleAppPackages) {
                        unlockStore.markBackgrounded(pendingPkg, nowMs, relockPolicy)
                    }
                    cancelPendingLauncherLock()
                }

                if (visibleAppPackages.isNotEmpty() && !hasActiveTransientOverlay) {
                    unlockStore.retainOnlyUnlocked(visibleAppPackages + packageName, nowMs, relockPolicy)
                } else if (!hasActiveTransientOverlay &&
                    packageName != unlockStore.currentForegroundPackage
                ) {
                    unlockStore.currentForegroundPackage?.let {
                        unlockStore.markBackgrounded(it, nowMs, relockPolicy)
                    }
                }

                unlockStore.markForegroundVisible(packageName, nowMs, relockPolicy)
                unlockStore.currentForegroundPackage = packageName

                if (packageName in lockedApps && !unlockStore.isUnlocked(packageName, nowMs, relockPolicy)) {
                    Action.ShowLock(packageName)
                } else if (currentlyShowingOverlayPackage != null &&
                    currentlyShowingOverlayPackage != packageName
                ) {
                    Action.DismissOverlay
                } else {
                    Action.None
                }
            }
        }
    }

    fun onWindowsChanged(
        visibleAppPackages: Set<String>,
        activeAppPackage: String?,
        hasActiveTransientOverlay: Boolean,
        nowMs: Long,
        selfPackage: String,
        launcherPackages: Set<String>,
        lockedApps: Set<String>,
        currentlyShowingOverlayPackage: String?,
        imePackages: Set<String> = emptySet(),
        relockPolicy: RelockPolicy = RelockPolicy.IMMEDIATE,
    ): Action = synchronized(stateLock) {
        if (hasActiveTransientOverlay) {
            transientOverlayActive = true
            lastTransientOverlayEventMs = nowMs
            cancelPendingLauncherLock()
            return@synchronized Action.None
        }

        // Transiently empty windows during overlay transitions must never evict unlocked apps.
        if (visibleAppPackages.isEmpty()) {
            return@synchronized Action.None
        }

        if (currentlyShowingOverlayPackage != null &&
            currentlyShowingOverlayPackage !in visibleAppPackages &&
            !isTransientOverlayActive(nowMs)
        ) {
            return@synchronized Action.DismissOverlay
        }

        val nonLauncherVisible = visibleAppPackages.filterTo(LinkedHashSet()) {
            it !in launcherPackages
        }

        if (!isTransientOverlayActive(nowMs)) {
            if (nonLauncherVisible.isNotEmpty()) {
                transientOverlayActive = false
                unlockStore.retainOnlyUnlocked(nonLauncherVisible, nowMs, relockPolicy)

                for (pkg in nonLauncherVisible) {
                    if (pkg in lockedApps && !unlockStore.isUnlocked(pkg, nowMs, relockPolicy)) {
                        val classification = PackageClassifier.classify(
                            packageName = pkg,
                            className = lastActivityClassByPackage[pkg],
                            selfPackageName = selfPackage,
                            launcherPackages = launcherPackages,
                            lockedApps = lockedApps,
                            isOverlayWindow = false,
                            underlyingAppStillVisible = nonLauncherVisible.size > 1,
                            imePackages = imePackages,
                        )
                        if (classification == Classification.REGULAR_APP) {
                            unlockStore.currentForegroundPackage =
                                activeAppPackage?.takeIf { it in nonLauncherVisible } ?: pkg
                            if (unlockStore.currentForegroundPackage == pendingLauncherLockPackage) {
                                cancelPendingLauncherLock()
                            }
                            return@synchronized Action.ShowLock(pkg)
                        }
                    }
                }

                val active = activeAppPackage?.takeIf { it in nonLauncherVisible }
                    ?: nonLauncherVisible.first()
                unlockStore.markForegroundVisible(active, nowMs, relockPolicy)
                unlockStore.currentForegroundPackage = active
                if (active == pendingLauncherLockPackage) {
                    cancelPendingLauncherLock()
                }
                return@synchronized Action.None
            } else {
                // Only launcher window is visible on screen
                val current = unlockStore.currentForegroundPackage
                if (pendingLauncherLockPackage == null &&
                    current != null &&
                    current !in launcherPackages
                ) {
                    pendingLauncherLockPackage = current
                    pendingLauncherLockDueMs = nowMs + LAUNCHER_LOCK_GRACE_MS
                    return@synchronized if (currentlyShowingOverlayPackage != null) {
                        Action.DismissAndScheduleLauncherLock(LAUNCHER_LOCK_GRACE_MS)
                    } else {
                        Action.ScheduleLauncherLock(LAUNCHER_LOCK_GRACE_MS)
                    }
                }
                return@synchronized Action.None
            }
        } else {
            // Within OVERLAY_DISMISS_SETTLE_MS right after overlay closes:
            // preserve the returning unlocked app, only lock if user switched to a DIFFERENT locked app.
            if (nonLauncherVisible.isNotEmpty()) {
                transientOverlayActive = false
                for (pkg in nonLauncherVisible) {
                    if (pkg in lockedApps && !unlockStore.isUnlocked(pkg, nowMs, relockPolicy)) {
                        val classification = PackageClassifier.classify(
                            packageName = pkg,
                            className = lastActivityClassByPackage[pkg],
                            selfPackageName = selfPackage,
                            launcherPackages = launcherPackages,
                            lockedApps = lockedApps,
                            isOverlayWindow = false,
                            underlyingAppStillVisible = nonLauncherVisible.size > 1,
                            imePackages = imePackages,
                        )
                        if (classification == Classification.REGULAR_APP) {
                            unlockStore.retainOnlyUnlocked(nonLauncherVisible, nowMs, relockPolicy)
                            unlockStore.currentForegroundPackage =
                                activeAppPackage?.takeIf { it in nonLauncherVisible } ?: pkg
                            return@synchronized Action.ShowLock(pkg)
                        }
                    }
                }
                val active = activeAppPackage?.takeIf { it in nonLauncherVisible }
                    ?: nonLauncherVisible.first()
                unlockStore.markForegroundVisible(active, nowMs, relockPolicy)
                unlockStore.currentForegroundPackage = active
                cancelPendingLauncherLock()
            }
            return@synchronized Action.None
        }
    }

    fun onLauncherGraceExpired(
        nowMs: Long,
        visibleAppPackages: Set<String>,
        hasActiveTransientOverlay: Boolean,
        launcherPackages: Set<String>,
        relockPolicy: RelockPolicy = RelockPolicy.IMMEDIATE,
    ) {
        val nonLauncherVisible = visibleAppPackages.filterTo(HashSet()) { it !in launcherPackages }
        synchronized(stateLock) {
            if (pendingLauncherLockPackage == null) return
            if (hasActiveTransientOverlay || isTransientOverlayActive(nowMs) || nowMs < pendingLauncherLockDueMs) {
                return
            }
            cancelPendingLauncherLock()
            unlockStore.retainOnlyUnlocked(nonLauncherVisible, nowMs, relockPolicy)
            val currentFg = unlockStore.currentForegroundPackage
            if (currentFg != null && currentFg !in nonLauncherVisible) {
                unlockStore.currentForegroundPackage =
                    visibleAppPackages.firstOrNull { it in launcherPackages }
            }
        }
    }

    private fun cancelPendingLauncherLock() {
        pendingLauncherLockPackage = null
        pendingLauncherLockDueMs = 0L
    }
}
