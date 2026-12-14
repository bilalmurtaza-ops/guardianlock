package com.guardianlock.app.service

/**
 * Pure-JVM window topology analyzer.
 *
 * Converts raw interactive windows into a semantic [WindowSnapshot] that:
 * - Excludes Picture-in-Picture windows from full-screen lock tracking while reporting them in [WindowSnapshot.pipAppPackages].
 * - Always ignores IME and split-screen divider windows regardless of keyboard vendor.
 * - Treats active system overlays (Notification Shade, Heads-Up, Direct Reply, Quick Settings,
 *   Volume Panel) and floating non-locked modal sheets (Gemini, Chat Bubbles, Autofill) as
 *   transient overlays rather than backgrounding the user's app.
 * - Never allows a locked app in Pop-up View, Freeform, or Split Screen to bypass locking.
 */
object WindowSnapshotBuilder {

    const val FLOATING_OVERLAY_MAX_AREA_RATIO = 0.75f
    const val FULLSCREEN_BASE_MIN_AREA_RATIO = 0.80f
    const val SYSTEM_OVERLAY_MIN_AREA_RATIO = 0.08f
    const val DISPLACED_APP_MAX_AREA_RATIO = 0.86f

    enum class WindowType {
        APPLICATION,
        SYSTEM,
        INPUT_METHOD,
        ACCESSIBILITY_OVERLAY,
        SPLIT_SCREEN_DIVIDER,
        OTHER,
    }

    data class WindowDescriptor(
        val packageName: String,
        val type: WindowType,
        val isActive: Boolean,
        val isFocused: Boolean,
        val isInPip: Boolean = false,
        val boundsAreaRatio: Float = 1f,
        val layer: Int = 0,
    )

    data class WindowSnapshot(
        val visibleAppPackages: Set<String>,
        val activeAppPackage: String?,
        val overlayPackages: Set<String>,
        val pipAppPackages: Set<String> = emptySet(),
        val hasActiveTransientOverlay: Boolean,
        val hasUrgentSystemYield: Boolean = false,
        val hasDisplacedAppUnderLauncher: Boolean = false,
    )

    fun build(
        windows: List<WindowDescriptor>,
        selfPackage: String,
        lockedApps: Set<String>,
        rolePackages: SystemRolePackages = SystemRolePackages.EMPTY,
        lastActivityClassLookup: (String) -> String? = { null },
    ): WindowSnapshot {
        val visibleApps = LinkedHashSet<String>()
        val overlays = HashSet<String>()
        val pipApps = HashSet<String>()
        var activeApp: String? = null
        var hasTransientOverlay = false
        var hasUrgentSystemYield = false
        var nonLauncherVisibleCount = 0
        var hasShrunkUnfocusedApp = false

        val filtered = ArrayList<WindowDescriptor>(windows.size)
        var nonPipAppCount = 0
        var baseFullscreenAppLayer: Int? = null

        for (win in windows) {
            if (win.packageName == selfPackage) continue
            if (win.type == WindowType.INPUT_METHOD || win.type == WindowType.SPLIT_SCREEN_DIVIDER) {
                continue
            }
            if (win.isInPip) {
                pipApps.add(win.packageName)
                continue
            }
            filtered.add(win)
            if (win.type == WindowType.APPLICATION) {
                nonPipAppCount++
                val isBaseCandidate = win.boundsAreaRatio >= FULLSCREEN_BASE_MIN_AREA_RATIO &&
                    !PackageClassifier.isAlwaysIgnoredSystemOrTransient(
                        packageName = win.packageName,
                        lockedApps = lockedApps,
                        rolePackages = rolePackages,
                    )
                if (isBaseCandidate && (baseFullscreenAppLayer == null || win.layer < baseFullscreenAppLayer)) {
                    baseFullscreenAppLayer = win.layer
                }
            }
        }

        for (win in filtered) {
            val knownClass = lastActivityClassLookup(win.packageName)
            val isFloatingOverBase = win.type == WindowType.APPLICATION &&
                baseFullscreenAppLayer != null &&
                win.layer > baseFullscreenAppLayer &&
                win.boundsAreaRatio in 0.01f..FLOATING_OVERLAY_MAX_AREA_RATIO
            val isOverlayWin = win.type != WindowType.APPLICATION || isFloatingOverBase

            if (PackageClassifier.isUrgentSystemYield(
                    packageName = win.packageName,
                    className = knownClass,
                    isOverlayWindow = isOverlayWin,
                    rolePackages = rolePackages,
                )
            ) {
                hasUrgentSystemYield = true
                continue
            }

            if (win.type != WindowType.APPLICATION) {
                overlays.add(win.packageName)
                val isInteractiveSystemWindow = (win.isActive || win.isFocused) &&
                    win.boundsAreaRatio >= SYSTEM_OVERLAY_MIN_AREA_RATIO
                val isLargeTransientSystemOverlay = win.boundsAreaRatio >= SYSTEM_OVERLAY_MIN_AREA_RATIO &&
                    PackageClassifier.isTransientOverlayPackage(
                        packageName = win.packageName,
                        className = knownClass,
                        lockedApps = lockedApps,
                        isOverlayWindow = true,
                        underlyingAppStillVisible = nonPipAppCount >= 1,
                        rolePackages = rolePackages,
                    )
                if (isInteractiveSystemWindow || isLargeTransientSystemOverlay) {
                    hasTransientOverlay = true
                }
                continue
            }

            val isTransientApp = PackageClassifier.isTransientOverlayPackage(
                packageName = win.packageName,
                className = knownClass,
                lockedApps = lockedApps,
                isOverlayWindow = isFloatingOverBase,
                underlyingAppStillVisible = nonPipAppCount > 1,
                rolePackages = rolePackages,
            )
            val isUnlockedFloatingSheet = isFloatingOverBase &&
                win.packageName !in lockedApps &&
                win.packageName !in rolePackages.launchers

            if (isTransientApp || isUnlockedFloatingSheet) {
                overlays.add(win.packageName)
                hasTransientOverlay = true
                continue
            }

            if (!PackageClassifier.isAlwaysIgnoredSystemOrTransient(
                    packageName = win.packageName,
                    lockedApps = lockedApps,
                    rolePackages = rolePackages,
                )
            ) {
                visibleApps.add(win.packageName)
                if (win.isActive || win.isFocused) {
                    activeApp = win.packageName
                }
                if (win.packageName !in rolePackages.launchers) {
                    nonLauncherVisibleCount++
                    if (!win.isActive &&
                        !win.isFocused &&
                        win.boundsAreaRatio < DISPLACED_APP_MAX_AREA_RATIO
                    ) {
                        hasShrunkUnfocusedApp = true
                    }
                }
            }
        }

        val launcherVisible = visibleApps.any { it in rolePackages.launchers }
        val launcherOwnsFocus = launcherVisible && (activeApp == null || activeApp in rolePackages.launchers)
        val hasDisplacedAppUnderLauncher = launcherOwnsFocus &&
            nonLauncherVisibleCount == 1 &&
            hasShrunkUnfocusedApp

        return WindowSnapshot(
            visibleAppPackages = visibleApps,
            activeAppPackage = activeApp,
            overlayPackages = overlays,
            pipAppPackages = pipApps,
            hasActiveTransientOverlay = hasTransientOverlay,
            hasUrgentSystemYield = hasUrgentSystemYield,
            hasDisplacedAppUnderLauncher = hasDisplacedAppUnderLauncher,
        )
    }
}
