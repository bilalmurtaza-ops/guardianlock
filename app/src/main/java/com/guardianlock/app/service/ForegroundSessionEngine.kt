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
        const val RECENTS_LOCK_GRACE_MS = 120L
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
    private var pendingLauncherIsRecents = false
    private var pendingLauncherIsDisplaced = false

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
        rolePackages: SystemRolePackages = SystemRolePackages.EMPTY,
        pipAppPackages: Set<String> = emptySet(),
        activeAppPackage: String? = null,
        hasDisplacedAppUnderLauncher: Boolean = false,
    ): Action = synchronized(stateLock) {
        if (packageName in pipAppPackages && packageName !in visibleAppPackages) {
            return@synchronized Action.None
        }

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
            rolePackages = rolePackages,
        )

        when (classification) {
            Classification.SELF -> Action.None

            Classification.URGENT_SYSTEM_YIELD -> {
                cancelPendingLauncherLock()
                if (currentlyShowingOverlayPackage != null) {
                    Action.DismissOverlay
                } else {
                    Action.None
                }
            }

            Classification.ALWAYS_IGNORE_SYSTEM -> {
                if (hasActiveTransientOverlay) {
                    transientOverlayActive = true
                    lastTransientOverlayEventMs = nowMs
                    cancelPendingLauncherLock()
                }
                Action.None
            }

            Classification.TRANSIENT_OVERLAY -> {
                transientOverlayActive = true
                lastTransientOverlayEventMs = nowMs
                cancelPendingLauncherLock()
                Action.None
            }

            Classification.LAUNCHER -> {
                val launcherOwnsScreen = !hasActiveTransientOverlay && (
                    isLauncherOwnedFocus(
                        visibleAppPackages = visibleAppPackages,
                        activeAppPackage = activeAppPackage,
                        launcherPackages = launcherPackages,
                        roleLaunchers = rolePackages.launchers,
                    ) ||
                        hasDisplacedAppUnderLauncher
                    )
                if (launcherOwnsScreen) {
                    clearTransientOverlayState()
                }
                if (hasActiveTransientOverlay || isTransientOverlayActive(nowMs)) {
                    // Never dismiss an active lock prompt on a transient-overlay launcher flash.
                    Action.None
                } else {
                    val isRecents = PackageClassifier.isRecentsClass(effectiveClass)
                    val activeIsLauncher = activeAppPackage != null &&
                        isLauncherPackage(activeAppPackage, launcherPackages, rolePackages.launchers)
                    val isRecentsLike = isRecents || hasDisplacedAppUnderLauncher || activeIsLauncher
                    val delayMs = if (isRecentsLike) RECENTS_LOCK_GRACE_MS else LAUNCHER_LOCK_GRACE_MS
                    val current = unlockStore.currentForegroundPackage
                    if (current != null && !isLauncherPackage(current, launcherPackages, rolePackages.launchers)) {
                        val requestedDueMs = nowMs + delayMs
                        pendingLauncherLockPackage = current
                        pendingLauncherIsRecents = pendingLauncherIsRecents || isRecentsLike
                        pendingLauncherIsDisplaced = pendingLauncherIsDisplaced || hasDisplacedAppUnderLauncher
                        pendingLauncherLockDueMs = if (pendingLauncherLockDueMs > 0L && isRecentsLike) {
                            minOf(pendingLauncherLockDueMs, requestedDueMs)
                        } else {
                            requestedDueMs
                        }
                        if (currentlyShowingOverlayPackage != null) {
                            Action.DismissAndScheduleLauncherLock(delayMs)
                        } else {
                            Action.ScheduleLauncherLock(delayMs)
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

                val prevFg = unlockStore.currentForegroundPackage
                if (prevFg != null &&
                    prevFg != packageName &&
                    prevFg !in visibleAppPackages &&
                    PackageClassifier.isDualModeOverlayHost(prevFg, rolePackages)
                ) {
                    lastActivityClassByPackage.remove(prevFg)
                }

                settlePendingLauncherLock(
                    returningPackage = packageName,
                    visibleAppPackages = visibleAppPackages,
                    nowMs = nowMs,
                    relockPolicy = relockPolicy,
                )

                if (visibleAppPackages.isNotEmpty() && !hasActiveTransientOverlay) {
                    val retained = if (packageName in visibleAppPackages) {
                        visibleAppPackages
                    } else {
                        visibleAppPackages + packageName
                    }
                    unlockStore.retainOnlyUnlocked(retained, nowMs, relockPolicy)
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
        rolePackages: SystemRolePackages = SystemRolePackages.EMPTY,
        hasUrgentSystemYield: Boolean = false,
        hasDisplacedAppUnderLauncher: Boolean = false,
    ): Action = synchronized(stateLock) {
        if (hasUrgentSystemYield) {
            cancelPendingLauncherLock()
            return@synchronized if (currentlyShowingOverlayPackage != null) {
                Action.DismissOverlay
            } else {
                Action.None
            }
        }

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
            !isLauncherPackage(it, launcherPackages, rolePackages.launchers)
        }
        val launcherOwnsFocus = isLauncherOwnedFocus(
            visibleAppPackages = visibleAppPackages,
            activeAppPackage = activeAppPackage,
            launcherPackages = launcherPackages,
            roleLaunchers = rolePackages.launchers,
        )
        if (launcherOwnsFocus || hasDisplacedAppUnderLauncher) {
            // Live non-empty snapshot confirms no transient overlay and launcher owns focus (Home/Recents).
            clearTransientOverlayState()
        }

        if (!isTransientOverlayActive(nowMs)) {
            if (nonLauncherVisible.isNotEmpty()) {
                transientOverlayActive = false
                if (launcherOwnsFocus || hasDisplacedAppUnderLauncher) {
                    // Launcher Recents owns focus (including QuickstepLauncher) while task previews stay listed.
                    val pendingPkg = pendingLauncherLockPackage
                    if (pendingPkg != null) {
                        pendingLauncherIsRecents = true
                        pendingLauncherIsDisplaced = pendingLauncherIsDisplaced || hasDisplacedAppUnderLauncher
                        val maxDueMs = nowMs + RECENTS_LOCK_GRACE_MS
                        if (hasDisplacedAppUnderLauncher && pendingLauncherLockDueMs > maxDueMs) {
                            pendingLauncherLockDueMs = maxDueMs
                        }
                        return@synchronized Action.None
                    }
                    val targetPkg = unlockStore.currentForegroundPackage?.takeIf {
                        !isLauncherPackage(it, launcherPackages, rolePackages.launchers)
                    } ?: nonLauncherVisible.firstOrNull { it in lockedApps }
                    if (targetPkg != null &&
                        (
                            unlockStore.isUnlocked(targetPkg, nowMs, relockPolicy) ||
                                currentlyShowingOverlayPackage != null
                            )
                    ) {
                        pendingLauncherLockPackage = targetPkg
                        pendingLauncherIsRecents = true
                        pendingLauncherIsDisplaced = hasDisplacedAppUnderLauncher
                        pendingLauncherLockDueMs = nowMs + RECENTS_LOCK_GRACE_MS
                        return@synchronized if (currentlyShowingOverlayPackage != null) {
                            Action.DismissAndScheduleLauncherLock(RECENTS_LOCK_GRACE_MS)
                        } else {
                            Action.ScheduleLauncherLock(RECENTS_LOCK_GRACE_MS)
                        }
                    }
                    return@synchronized Action.None
                }

                settlePendingLauncherLock(
                    returningPackage = null,
                    visibleAppPackages = visibleAppPackages,
                    nowMs = nowMs,
                    relockPolicy = relockPolicy,
                )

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
                            rolePackages = rolePackages,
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
                    !isLauncherPackage(current, launcherPackages, rolePackages.launchers)
                ) {
                    pendingLauncherLockPackage = current
                    pendingLauncherIsRecents = false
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
                            rolePackages = rolePackages,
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
        rolePackages: SystemRolePackages = SystemRolePackages.EMPTY,
        activeAppPackage: String? = null,
        hasDisplacedAppUnderLauncher: Boolean = false,
    ) {
        val nonLauncherVisible = visibleAppPackages.filterTo(HashSet()) {
            !isLauncherPackage(it, launcherPackages, rolePackages.launchers)
        }
        synchronized(stateLock) {
            if (pendingLauncherLockPackage == null) return
            if (hasActiveTransientOverlay || transientOverlayActive || nowMs < pendingLauncherLockDueMs) {
                return
            }
            val launcherOwnsFocus = isLauncherOwnedFocus(
                visibleAppPackages = visibleAppPackages,
                activeAppPackage = activeAppPackage,
                launcherPackages = launcherPackages,
                roleLaunchers = rolePackages.launchers,
            )
            val effectiveVisible = if (
                launcherOwnsFocus ||
                hasDisplacedAppUnderLauncher ||
                (pendingLauncherIsRecents && activeAppPackage == null)
            ) {
                emptySet()
            } else {
                nonLauncherVisible
            }
            cancelPendingLauncherLock()
            unlockStore.retainOnlyUnlocked(effectiveVisible, nowMs, relockPolicy)
            val currentFg = unlockStore.currentForegroundPackage
            if (currentFg != null && currentFg !in effectiveVisible) {
                unlockStore.currentForegroundPackage =
                    visibleAppPackages.firstOrNull { isLauncherPackage(it, launcherPackages, rolePackages.launchers) }
            }
        }
    }

    private fun isLauncherPackage(pkg: String, primary: Set<String>, secondary: Set<String>): Boolean =
        pkg in primary || pkg in secondary

    private fun isLauncherOwnedFocus(
        visibleAppPackages: Set<String>,
        activeAppPackage: String?,
        launcherPackages: Set<String>,
        roleLaunchers: Set<String>,
    ): Boolean {
        val launcherVisible = visibleAppPackages.any { isLauncherPackage(it, launcherPackages, roleLaunchers) }
        return launcherVisible &&
            (activeAppPackage == null || isLauncherPackage(activeAppPackage, launcherPackages, roleLaunchers))
    }

    private fun settlePendingLauncherLock(
        returningPackage: String?,
        visibleAppPackages: Set<String>,
        nowMs: Long,
        relockPolicy: RelockPolicy,
    ) {
        val pendingPkg = pendingLauncherLockPackage ?: return
        val pendingGraceElapsed = pendingLauncherLockDueMs > 0L && nowMs >= pendingLauncherLockDueMs
        val leftScreen = returningPackage != null && returningPackage != pendingPkg && pendingPkg !in visibleAppPackages
        val recentsTimedOutOrDisplaced = pendingLauncherIsDisplaced || pendingGraceElapsed
        val shouldBackgroundPending = if (returningPackage != null) {
            leftScreen || (returningPackage == pendingPkg && recentsTimedOutOrDisplaced)
        } else {
            recentsTimedOutOrDisplaced
        }
        if (shouldBackgroundPending) {
            unlockStore.markBackgrounded(pendingPkg, nowMs, relockPolicy)
        }
        cancelPendingLauncherLock()
    }

    private fun clearTransientOverlayState() {
        transientOverlayActive = false
        lastTransientOverlayEventMs = 0L
    }

    private fun cancelPendingLauncherLock() {
        pendingLauncherLockPackage = null
        pendingLauncherLockDueMs = 0L
        pendingLauncherIsRecents = false
        pendingLauncherIsDisplaced = false
    }
}
