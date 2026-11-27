package com.guardianlock.app.service

import com.guardianlock.app.security.UnlockTracker
import com.guardianlock.app.service.PackageClassifier.Classification

/**
 * Pure-JVM session state machine for foreground app locking.
 *
 * Solves overlay/launcher transition races on Samsung One UI (e.g. Galaxy A55 5G):
 * - Circle to Search & Song Search (`OmnientActivity`, `SoundSearchActivity`, Gemini,
 *   Smart Capture) often trigger a brief launcher event during nav-bar long-press and
 *   occlude the underlying app window in `AccessibilityService.windows` while active.
 * - Launcher locks are deferred by [LAUNCHER_LOCK_GRACE_MS] and cancelled immediately if
 *   a transient overlay appears, preventing premature re-locking of the app underneath.
 * - While a transient overlay is active or within [OVERLAY_DISMISS_SETTLE_MS] of closing,
 *   empty/transitional window snapshots never wipe [UnlockTracker].
 */
class ForegroundSessionEngine {

    companion object {
        const val LAUNCHER_LOCK_GRACE_MS = 350L
        const val OVERLAY_DISMISS_SETTLE_MS = 700L
    }

    sealed class Action {
        object None : Action()
        data class ShowLock(val packageName: String) : Action()
        object DismissOverlay : Action()
        data class ScheduleLauncherLock(val delayMs: Long) : Action()
        data class DismissAndScheduleLauncherLock(val delayMs: Long) : Action()
    }

    private val lastActivityClassByPackage = HashMap<String, String>()
    private var transientOverlayActive = false
    private var lastTransientOverlayEventMs = 0L
    private var pendingLauncherLockPackage: String? = null
    private var pendingLauncherLockDueMs = 0L

    fun isTransientOverlayActive(nowMs: Long): Boolean {
        if (transientOverlayActive) return true
        return lastTransientOverlayEventMs > 0L &&
            (nowMs - lastTransientOverlayEventMs) < OVERLAY_DISMISS_SETTLE_MS
    }

    fun getLastActivityClass(packageName: String): String? =
        lastActivityClassByPackage[packageName]

    fun reset() {
        lastActivityClassByPackage.clear()
        transientOverlayActive = false
        lastTransientOverlayEventMs = 0L
        pendingLauncherLockPackage = null
        pendingLauncherLockDueMs = 0L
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
        currentlyShowingOverlayPackage: String?
    ): Action {
        if (!PackageClassifier.isGenericUiClassName(className) && className != null) {
            lastActivityClassByPackage[packageName] = className
        }

        val effectiveClass = if (!PackageClassifier.isGenericUiClassName(className)) {
            className
        } else {
            lastActivityClassByPackage[packageName]
        }

        val underlyingVisible = UnlockTracker.currentForegroundPackage?.let {
            it in visibleAppPackages
        } ?: false

        val classification = PackageClassifier.classify(
            packageName = packageName,
            className = effectiveClass,
            selfPackageName = selfPackage,
            launcherPackages = launcherPackages,
            lockedApps = lockedApps,
            isOverlayWindow = isOverlayWindow,
            underlyingAppStillVisible = underlyingVisible
        )

        return when (classification) {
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
                    if (currentlyShowingOverlayPackage != null) Action.DismissOverlay else Action.None
                } else {
                    val current = UnlockTracker.currentForegroundPackage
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

                val pendingPkg = pendingLauncherLockPackage
                if (pendingPkg != null) {
                    if (packageName != pendingPkg && pendingPkg !in visibleAppPackages) {
                        UnlockTracker.lock(pendingPkg)
                    }
                    cancelPendingLauncherLock()
                }

                if (visibleAppPackages.isNotEmpty() && !hasActiveTransientOverlay) {
                    UnlockTracker.retainOnlyUnlocked(visibleAppPackages + packageName)
                } else if (!hasActiveTransientOverlay &&
                    packageName != UnlockTracker.currentForegroundPackage
                ) {
                    UnlockTracker.currentForegroundPackage?.let { UnlockTracker.lock(it) }
                }

                UnlockTracker.currentForegroundPackage = packageName

                if (packageName in lockedApps && !UnlockTracker.isUnlocked(packageName)) {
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
        currentlyShowingOverlayPackage: String?
    ): Action {
        if (hasActiveTransientOverlay) {
            transientOverlayActive = true
            lastTransientOverlayEventMs = nowMs
            cancelPendingLauncherLock()
            return Action.None
        }

        // Transiently empty windows during overlay transitions must never evict unlocked apps.
        if (visibleAppPackages.isEmpty()) {
            return Action.None
        }

        if (currentlyShowingOverlayPackage != null &&
            currentlyShowingOverlayPackage !in visibleAppPackages
        ) {
            return Action.DismissOverlay
        }

        val nonLauncherVisible = visibleAppPackages.filterTo(LinkedHashSet()) {
            it !in launcherPackages
        }

        if (!isTransientOverlayActive(nowMs)) {
            if (nonLauncherVisible.isNotEmpty()) {
                transientOverlayActive = false
                UnlockTracker.retainOnlyUnlocked(nonLauncherVisible)

                for (pkg in nonLauncherVisible) {
                    if (pkg in lockedApps && !UnlockTracker.isUnlocked(pkg)) {
                        val classification = PackageClassifier.classify(
                            packageName = pkg,
                            className = lastActivityClassByPackage[pkg],
                            selfPackageName = selfPackage,
                            launcherPackages = launcherPackages,
                            lockedApps = lockedApps,
                            isOverlayWindow = false,
                            underlyingAppStillVisible = nonLauncherVisible.size > 1
                        )
                        if (classification == Classification.REGULAR_APP) {
                            UnlockTracker.currentForegroundPackage =
                                activeAppPackage?.takeIf { it in nonLauncherVisible } ?: pkg
                            if (UnlockTracker.currentForegroundPackage == pendingLauncherLockPackage) {
                                cancelPendingLauncherLock()
                            }
                            return Action.ShowLock(pkg)
                        }
                    }
                }

                val active = activeAppPackage?.takeIf { it in nonLauncherVisible }
                    ?: nonLauncherVisible.first()
                UnlockTracker.currentForegroundPackage = active
                if (active == pendingLauncherLockPackage) {
                    cancelPendingLauncherLock()
                }
                return Action.None
            } else {
                // Only launcher window is visible on screen
                val current = UnlockTracker.currentForegroundPackage
                if (pendingLauncherLockPackage == null &&
                    current != null &&
                    current !in launcherPackages
                ) {
                    pendingLauncherLockPackage = current
                    pendingLauncherLockDueMs = nowMs + LAUNCHER_LOCK_GRACE_MS
                    return if (currentlyShowingOverlayPackage != null) {
                        Action.DismissAndScheduleLauncherLock(LAUNCHER_LOCK_GRACE_MS)
                    } else {
                        Action.ScheduleLauncherLock(LAUNCHER_LOCK_GRACE_MS)
                    }
                }
                return Action.None
            }
        } else {
            // Within OVERLAY_DISMISS_SETTLE_MS right after Circle to Search / overlay closed:
            // preserve the returning unlocked app, only lock if user switched to a DIFFERENT locked app.
            if (nonLauncherVisible.isNotEmpty()) {
                transientOverlayActive = false
                for (pkg in nonLauncherVisible) {
                    if (pkg in lockedApps && !UnlockTracker.isUnlocked(pkg)) {
                        val classification = PackageClassifier.classify(
                            packageName = pkg,
                            className = lastActivityClassByPackage[pkg],
                            selfPackageName = selfPackage,
                            launcherPackages = launcherPackages,
                            lockedApps = lockedApps,
                            isOverlayWindow = false,
                            underlyingAppStillVisible = nonLauncherVisible.size > 1
                        )
                        if (classification == Classification.REGULAR_APP) {
                            UnlockTracker.retainOnlyUnlocked(nonLauncherVisible)
                            UnlockTracker.currentForegroundPackage =
                                activeAppPackage?.takeIf { it in nonLauncherVisible } ?: pkg
                            return Action.ShowLock(pkg)
                        }
                    }
                }
                val active = activeAppPackage?.takeIf { it in nonLauncherVisible }
                    ?: nonLauncherVisible.first()
                UnlockTracker.currentForegroundPackage = active
                cancelPendingLauncherLock()
            }
            return Action.None
        }
    }

    fun onLauncherGraceExpired(
        nowMs: Long,
        visibleAppPackages: Set<String>,
        hasActiveTransientOverlay: Boolean,
        launcherPackages: Set<String>
    ) {
        val pkgToLock = pendingLauncherLockPackage ?: return
        if (hasActiveTransientOverlay || isTransientOverlayActive(nowMs) || nowMs < pendingLauncherLockDueMs) {
            return
        }
        cancelPendingLauncherLock()
        if (pkgToLock !in visibleAppPackages) {
            UnlockTracker.lock(pkgToLock)
            if (UnlockTracker.currentForegroundPackage == pkgToLock) {
                UnlockTracker.currentForegroundPackage =
                    visibleAppPackages.firstOrNull { it in launcherPackages }
            }
        }
    }

    private fun cancelPendingLauncherLock() {
        pendingLauncherLockPackage = null
        pendingLauncherLockDueMs = 0L
    }
}
