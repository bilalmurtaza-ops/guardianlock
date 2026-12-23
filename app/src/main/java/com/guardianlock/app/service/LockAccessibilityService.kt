package com.guardianlock.app.service

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import com.guardianlock.app.data.AppMetadataCache
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.BiometricAuthHelper
import com.guardianlock.app.security.UnlockTracker
import com.guardianlock.app.ui.LockOverlayController
import com.guardianlock.app.ui.LockScreenActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LockAccessibilityService : AccessibilityService() {

    companion object {
        private const val USAGE_POLL_INTERVAL_MS = 500L
        private const val EVENT_SUPPRESS_POLL_WINDOW_MS = 150L
        private const val POST_UNLOCK_RECHECK_DELAY_MS = 150L
        private const val USAGE_LOOKBACK_MS = 3_000L
        private const val USAGE_PERM_CHECK_TTL_MS = 60_000L
        private const val SETTINGS_PACKAGE = "com.android.settings"

        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var prefManager: PreferenceManager
    private lateinit var roleResolver: CachedSystemRoleResolver

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var overlayController: LockOverlayController
    private val sessionEngine = ForegroundSessionEngine()
    private val reusableBoundsRect = Rect()

    private var windowManager: WindowManager? = null
    private var powerManager: PowerManager? = null
    private var keyguardManager: KeyguardManager? = null
    private var pollingJob: Job? = null
    private var configObserveJob: Job? = null
    private var pendingLauncherLockJob: Job? = null
    private var postUnlockRecheckJob: Job? = null
    private var receiversRegistered = false

    @Volatile
    private var cachedScreenAreaPx = 1f

    @Volatile
    private var cachedHasUsagePermission = false

    @Volatile
    private var lastUsagePermCheckMs = 0L

    @Volatile
    private var lastAccessibilityEventAtMs = 0L

    @Volatile
    private var lastProcessedUsageEventTs = 0L

    private val activityResumedEventType: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            UsageEvents.Event.ACTIVITY_RESUMED
        } else {
            @Suppress("DEPRECATION")
            UsageEvents.Event.MOVE_TO_FOREGROUND
        }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    UnlockTracker.isScreenOn = false
                    pollingJob?.cancel()
                    pollingJob = null
                    pendingLauncherLockJob?.cancel()
                    pendingLauncherLockJob = null
                    postUnlockRecheckJob?.cancel()
                    postUnlockRecheckJob = null
                    sessionEngine.reset()
                    UnlockTracker.lockAll()
                    if (::overlayController.isInitialized) {
                        overlayController.dismiss(immediate = true)
                    }
                    LockScreenActivity.dismissActive()
                }
                Intent.ACTION_USER_PRESENT -> {
                    UnlockTracker.isScreenOn = true
                    lastUsagePermCheckMs = 0L
                    if (::roleResolver.isInitialized) {
                        roleResolver.invalidate()
                    }
                    syncPollingState()
                    checkVisibleWindowsNow()
                    schedulePostUnlockRecheck()
                }
                Intent.ACTION_SCREEN_ON -> {
                    UnlockTracker.isScreenOn = true
                    lastUsagePermCheckMs = 0L
                    syncPollingState()
                    if (keyguardManager?.isKeyguardLocked == false) {
                        checkVisibleWindowsNow()
                    }
                }
            }
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (::roleResolver.isInitialized) {
                roleResolver.invalidate()
            }
            val pkg = intent?.data?.schemeSpecificPart ?: return
            when (intent.action) {
                Intent.ACTION_PACKAGE_REMOVED -> {
                    if (!intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                        if (::prefManager.isInitialized) {
                            prefManager.removeLockedApp(pkg)
                        }
                        AppMetadataCache.invalidate(pkg)
                        sessionEngine.onPackageRemoved(pkg)
                    }
                }
                Intent.ACTION_PACKAGE_REPLACED -> {
                    AppMetadataCache.invalidate(pkg)
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isRunning = true
        _isRunningFlow.value = true

        prefManager = PreferenceManager.getInstance(this)
        roleResolver = CachedSystemRoleResolver(this, scope = serviceScope)
        windowManager = getSystemService(WindowManager::class.java)
        powerManager = getSystemService(PowerManager::class.java)
        keyguardManager = getSystemService(KeyguardManager::class.java)
        cachedScreenAreaPx = resolveScreenAreaPx()
        UnlockTracker.isScreenOn = powerManager?.isInteractive ?: true

        overlayController = LockOverlayController(
            serviceContext = this,
            scope = serviceScope,
            prefManager = prefManager,
            onBackPressed = { performGlobalAction(GLOBAL_ACTION_HOME) },
            onBiometricRequested = { pkg -> launchLockScreenActivity(pkg, autoBiometric = true) },
        )
        overlayController.prewarm()
        LockScreenActivity.onOverlayShieldDismissRequested = { handoffPkg ->
            if (::overlayController.isInitialized &&
                overlayController.currentLockedPackage == handoffPkg
            ) {
                overlayController.dismiss(immediate = true)
            }
        }

        registerServiceReceivers()

        serviceScope.launch(Dispatchers.IO) {
            try {
                roleResolver.prewarm()
                prefManager.prewarm()
                AppMetadataCache.prewarm(this@LockAccessibilityService, prefManager.getLockedApps())
            } catch (_: Exception) {
            }
            withContext(Dispatchers.Main.immediate) {
                if (isRunning && UnlockTracker.isScreenOn) {
                    checkVisibleWindowsNow()
                }
            }
        }

        ensureForegroundServiceRunning()
        observePollingPreconditions()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        cachedScreenAreaPx = resolveScreenAreaPx()
        if (::overlayController.isInitialized) {
            overlayController.onConfigurationChanged()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        isRunning = false
        _isRunningFlow.value = false
        configObserveJob?.cancel()
        configObserveJob = null
        pollingJob?.cancel()
        pollingJob = null
        pendingLauncherLockJob?.cancel()
        pendingLauncherLockJob = null
        postUnlockRecheckJob?.cancel()
        postUnlockRecheckJob = null
        sessionEngine.reset()
        unregisterServiceReceivers()
        LockScreenActivity.onOverlayShieldDismissRequested = null
        LockScreenActivity.dismissActive()
        if (::overlayController.isInitialized) {
            overlayController.destroy()
        }
        serviceScope.cancel()
    }

    private fun registerServiceReceivers() {
        if (receiversRegistered) return
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            screenFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            this,
            packageReceiver,
            pkgFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiversRegistered = true
    }

    private fun unregisterServiceReceivers() {
        if (!receiversRegistered) return
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(packageReceiver)
        } catch (_: Exception) {
        }
        receiversRegistered = false
    }

    private fun ensureForegroundServiceRunning() {
        try {
            startForegroundService(Intent(this, AppLockService::class.java))
        } catch (_: Exception) {
        }
    }

    private fun currentRolePackages(nowMs: Long = SystemClock.elapsedRealtime()): SystemRolePackages =
        if (::roleResolver.isInitialized) roleResolver.get(nowMs) else SystemRolePackages.EMPTY

    private fun observePollingPreconditions() {
        configObserveJob?.cancel()
        configObserveJob = serviceScope.launch {
            prefManager.configFlow
                .map { it.lockedApps.isNotEmpty() }
                .distinctUntilChanged()
                .collect { syncPollingState() }
        }
    }

    private fun syncPollingState() {
        if (!isRunning || !::prefManager.isInitialized) return
        val shouldPoll = UnlockTracker.isScreenOn && prefManager.getLockedApps().isNotEmpty()
        if (shouldPoll) {
            if (pollingJob?.isActive != true) {
                startPolling()
            }
        } else {
            pollingJob?.cancel()
            pollingJob = null
        }
    }

    private fun hasUsageStatsPermissionCached(nowMs: Long): Boolean {
        if (lastUsagePermCheckMs == 0L || (nowMs - lastUsagePermCheckMs) >= USAGE_PERM_CHECK_TTL_MS) {
            cachedHasUsagePermission = PermissionChecker.hasUsageStatsPermission(this)
            lastUsagePermCheckMs = nowMs
        }
        return cachedHasUsagePermission
    }

    // ── Accessibility event path ─────────────────────────────────────────

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !isRunning || !::prefManager.isInitialized) return
        if (!UnlockTracker.isScreenOn && powerManager?.isInteractive == false) return

        val eventType = event.eventType
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            if (pkg == this.packageName) return
            if (pkg == SETTINGS_PACKAGE) {
                lastUsagePermCheckMs = 0L
                roleResolver.invalidate()
            }
            val lockedApps = prefManager.getLockedApps()
            if (lockedApps.isEmpty() && currentActiveLockPackage() == null) return

            val nowMs = SystemClock.elapsedRealtime()
            lastAccessibilityEventAtMs = nowMs
            val cls = event.className?.toString()
            val roles = currentRolePackages(nowMs)
            val snapshot = inspectWindows(roles)
            val action = sessionEngine.onWindowStateChanged(
                packageName = pkg,
                className = cls,
                isOverlayWindow = pkg in snapshot.overlayPackages,
                visibleAppPackages = snapshot.visibleAppPackages,
                hasActiveTransientOverlay = snapshot.hasActiveTransientOverlay,
                nowMs = nowMs,
                selfPackage = this.packageName,
                launcherPackages = roles.launchers,
                lockedApps = lockedApps,
                currentlyShowingOverlayPackage = currentActiveLockPackage(),
                imePackages = roles.imes,
                relockPolicy = prefManager.relockPolicy,
                rolePackages = roles,
                pipAppPackages = snapshot.pipAppPackages,
                activeAppPackage = snapshot.activeAppPackage,
                hasDisplacedAppUnderLauncher = snapshot.hasDisplacedAppUnderLauncher,
            )
            executeAction(action)
        } else if (eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (prefManager.getLockedApps().isEmpty() && currentActiveLockPackage() == null) return
            lastAccessibilityEventAtMs = SystemClock.elapsedRealtime()
            checkVisibleWindowsNow()
        }
    }

    override fun onInterrupt() {}

    // ── Window inspection (handles Split Screen, PiP, Floating & System Overlays) ──

    private fun inspectWindows(roles: SystemRolePackages): WindowSnapshotBuilder.WindowSnapshot {
        val lockedApps = prefManager.getLockedApps()
        val windowList = try {
            windows
        } catch (_: Exception) {
            null
        }

        if (windowList.isNullOrEmpty()) {
            return WindowSnapshotBuilder.WindowSnapshot(
                visibleAppPackages = emptySet(),
                activeAppPackage = null,
                overlayPackages = emptySet(),
                pipAppPackages = emptySet(),
                hasActiveTransientOverlay = false,
                hasUrgentSystemYield = false,
            )
        }

        val screenArea = cachedScreenAreaPx
        val descriptors = ArrayList<WindowSnapshotBuilder.WindowDescriptor>(windowList.size)

        for (win in windowList) {
            val winType = win.type
            if (winType == AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
                winType == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER
            ) {
                continue
            }

            var root: AccessibilityNodeInfo? = null
            val pkg = try {
                root = win.root
                root?.packageName?.toString()
            } catch (_: Exception) {
                null
            } finally {
                recycleCompat(root)
            } ?: continue

            try {
                win.getBoundsInScreen(reusableBoundsRect)
            } catch (_: Exception) {
                reusableBoundsRect.setEmpty()
            }
            val areaRatio = if (reusableBoundsRect.isEmpty) {
                1f
            } else {
                val w = reusableBoundsRect.width().coerceAtLeast(0).toFloat()
                val h = reusableBoundsRect.height().coerceAtLeast(0).toFloat()
                ((w * h) / screenArea).coerceIn(0f, 1f)
            }

            descriptors.add(
                WindowSnapshotBuilder.WindowDescriptor(
                    packageName = pkg,
                    type = mapWindowType(winType),
                    isActive = win.isActive,
                    isFocused = win.isFocused,
                    isInPip = win.isInPictureInPictureMode,
                    boundsAreaRatio = areaRatio,
                    layer = win.layer,
                ),
            )
        }

        return WindowSnapshotBuilder.build(
            windows = descriptors,
            selfPackage = this.packageName,
            lockedApps = lockedApps,
            rolePackages = roles,
            lastActivityClassLookup = sessionEngine::getLastActivityClass,
        )
    }

    private fun resolveScreenAreaPx(): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager?.currentWindowMetrics?.bounds
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return (bounds.width().toFloat() * bounds.height().toFloat()).coerceAtLeast(1f)
            }
        }
        val dm = resources.displayMetrics
        return (dm.widthPixels.toFloat() * dm.heightPixels.toFloat()).coerceAtLeast(1f)
    }

    private fun mapWindowType(winType: Int): WindowSnapshotBuilder.WindowType = when (winType) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> WindowSnapshotBuilder.WindowType.APPLICATION
        AccessibilityWindowInfo.TYPE_SYSTEM -> WindowSnapshotBuilder.WindowType.SYSTEM
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> WindowSnapshotBuilder.WindowType.INPUT_METHOD
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ->
            WindowSnapshotBuilder.WindowType.ACCESSIBILITY_OVERLAY
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER ->
            WindowSnapshotBuilder.WindowType.SPLIT_SCREEN_DIVIDER
        else -> WindowSnapshotBuilder.WindowType.OTHER
    }

    private fun checkVisibleWindowsNow() {
        val nowMs = SystemClock.elapsedRealtime()
        val roles = currentRolePackages(nowMs)
        val snapshot = inspectWindows(roles)
        val lockedApps = prefManager.getLockedApps()

        if (!snapshot.hasUrgentSystemYield &&
            snapshot.visibleAppPackages.isEmpty() &&
            !snapshot.hasActiveTransientOverlay
        ) {
            var root: AccessibilityNodeInfo? = null
            val rootPkg = try {
                root = rootInActiveWindow
                root?.packageName?.toString()
            } catch (_: Exception) {
                null
            } finally {
                recycleCompat(root)
            }

            if (rootPkg != null) {
                val rootIsLauncher = rootPkg in roles.launchers
                val action = sessionEngine.onWindowStateChanged(
                    packageName = rootPkg,
                    className = null,
                    isOverlayWindow = false,
                    visibleAppPackages = if (rootIsLauncher) setOf(rootPkg) else emptySet(),
                    hasActiveTransientOverlay = false,
                    nowMs = nowMs,
                    selfPackage = packageName,
                    launcherPackages = roles.launchers,
                    lockedApps = lockedApps,
                    currentlyShowingOverlayPackage = currentActiveLockPackage(),
                    imePackages = roles.imes,
                    relockPolicy = prefManager.relockPolicy,
                    rolePackages = roles,
                    pipAppPackages = snapshot.pipAppPackages,
                    activeAppPackage = if (rootIsLauncher) rootPkg else null,
                )
                executeAction(action)
            }
            return
        }

        val action = sessionEngine.onWindowsChanged(
            visibleAppPackages = snapshot.visibleAppPackages,
            activeAppPackage = snapshot.activeAppPackage,
            hasActiveTransientOverlay = snapshot.hasActiveTransientOverlay,
            nowMs = nowMs,
            selfPackage = packageName,
            launcherPackages = roles.launchers,
            lockedApps = lockedApps,
            currentlyShowingOverlayPackage = currentActiveLockPackage(),
            imePackages = roles.imes,
            relockPolicy = prefManager.relockPolicy,
            rolePackages = roles,
            hasUrgentSystemYield = snapshot.hasUrgentSystemYield,
            hasDisplacedAppUnderLauncher = snapshot.hasDisplacedAppUnderLauncher,
        )
        executeAction(action)
    }

    private fun schedulePostUnlockRecheck() {
        postUnlockRecheckJob?.cancel()
        postUnlockRecheckJob = serviceScope.launch {
            delay(POST_UNLOCK_RECHECK_DELAY_MS)
            if (UnlockTracker.isScreenOn && currentActiveLockPackage() == null) {
                checkVisibleWindowsNow()
            }
        }
    }

    private fun executeAction(action: ForegroundSessionEngine.Action) {
        when (action) {
            ForegroundSessionEngine.Action.None -> return
            ForegroundSessionEngine.Action.DismissOverlay -> {
                overlayController.dismiss(immediate = true)
                LockScreenActivity.dismissActive()
            }
            is ForegroundSessionEngine.Action.ShowLock -> {
                pendingLauncherLockJob?.cancel()
                pendingLauncherLockJob = null
                showLockForPackage(action.packageName)
            }
            is ForegroundSessionEngine.Action.ScheduleLauncherLock -> {
                scheduleLauncherLock(action.delayMs)
            }
            is ForegroundSessionEngine.Action.DismissAndScheduleLauncherLock -> {
                overlayController.dismiss(immediate = true)
                LockScreenActivity.dismissActive()
                scheduleLauncherLock(action.delayMs)
            }
        }
    }

    private fun scheduleLauncherLock(delayMs: Long) {
        pendingLauncherLockJob?.cancel()
        pendingLauncherLockJob = serviceScope.launch {
            var remainingWaitMs = delayMs
            var retries = 0
            while (remainingWaitMs > 0L && retries < 3) {
                delay(remainingWaitMs)
                val nowMs = SystemClock.elapsedRealtime()
                val roles = currentRolePackages(nowMs)
                val snapshot = inspectWindows(roles)
                remainingWaitMs = sessionEngine.onLauncherGraceExpired(
                    nowMs = nowMs,
                    visibleAppPackages = snapshot.visibleAppPackages,
                    hasActiveTransientOverlay = snapshot.hasActiveTransientOverlay,
                    launcherPackages = roles.launchers,
                    relockPolicy = prefManager.relockPolicy,
                    rolePackages = roles,
                    activeAppPackage = snapshot.activeAppPackage,
                    hasDisplacedAppUnderLauncher = snapshot.hasDisplacedAppUnderLauncher,
                )
                retries++
            }
        }
    }

    // ── UsageStats off-main-thread polling fallback ───────────────────────

    private fun startPolling() {
        pollingJob?.cancel()
        lastProcessedUsageEventTs = System.currentTimeMillis()
        pollingJob = serviceScope.launch(Dispatchers.Default) {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return@launch
            val reusableEvent = UsageEvents.Event()
            val targetEventType = activityResumedEventType

            while (isActive && UnlockTracker.isScreenOn) {
                delay(USAGE_POLL_INTERVAL_MS)
                if (!UnlockTracker.isScreenOn) break
                val lockedApps = prefManager.getLockedApps()
                if (lockedApps.isEmpty()) break
                if (overlayController.isShowing || LockScreenActivity.isForegroundActive) continue
                val elapsedBeforeQuery = SystemClock.elapsedRealtime()
                if (sessionEngine.isTransientOverlayActive(elapsedBeforeQuery)) continue
                if (elapsedBeforeQuery - lastAccessibilityEventAtMs < EVENT_SUPPRESS_POLL_WINDOW_MS) {
                    continue
                }
                if (!hasUsageStatsPermissionCached(elapsedBeforeQuery)) continue

                val now = System.currentTimeMillis()
                if (lastProcessedUsageEventTs > now) {
                    lastProcessedUsageEventTs = now - USAGE_LOOKBACK_MS
                }
                val queryStart = maxOf(lastProcessedUsageEventTs, now - USAGE_LOOKBACK_MS)
                if (queryStart >= now) continue

                var topPkg: String? = null
                var topClass: String? = null
                var latestTs = lastProcessedUsageEventTs

                try {
                    val events = usm.queryEvents(queryStart, now)
                    while (events != null && events.hasNextEvent()) {
                        events.getNextEvent(reusableEvent)
                        if (reusableEvent.eventType == targetEventType && reusableEvent.timeStamp > latestTs) {
                            latestTs = reusableEvent.timeStamp
                            topPkg = reusableEvent.packageName
                            topClass = reusableEvent.className
                        }
                    }
                } catch (_: Throwable) {
                    continue
                }

                lastProcessedUsageEventTs = latestTs
                val pkg = topPkg ?: continue

                withContext(Dispatchers.Main.immediate) {
                    val mainNowMs = SystemClock.elapsedRealtime()
                    val roles = currentRolePackages(mainNowMs)
                    val snapshot = inspectWindows(roles)
                    if (snapshot.hasActiveTransientOverlay) return@withContext
                    val action = sessionEngine.onWindowStateChanged(
                        packageName = pkg,
                        className = topClass,
                        isOverlayWindow = pkg in snapshot.overlayPackages,
                        visibleAppPackages = snapshot.visibleAppPackages,
                        hasActiveTransientOverlay = false,
                        nowMs = mainNowMs,
                        selfPackage = packageName,
                        launcherPackages = roles.launchers,
                        lockedApps = prefManager.getLockedApps(),
                        currentlyShowingOverlayPackage = currentActiveLockPackage(),
                        imePackages = roles.imes,
                        relockPolicy = prefManager.relockPolicy,
                        rolePackages = roles,
                        pipAppPackages = snapshot.pipAppPackages,
                        activeAppPackage = snapshot.activeAppPackage,
                        hasDisplacedAppUnderLauncher = snapshot.hasDisplacedAppUnderLauncher,
                    )
                    executeAction(action)
                }
            }
        }
    }

    private fun currentActiveLockPackage(): String? {
        if (::overlayController.isInitialized) {
            overlayController.currentLockedPackage?.let { return it }
        }
        return LockScreenActivity.activeLockedPackage?.takeIf { LockScreenActivity.isForegroundActive }
    }

    private fun showLockForPackage(packageName: String) {
        if (LockScreenActivity.isForegroundActive && LockScreenActivity.activeLockedPackage == packageName) return
        val useBiometric = prefManager.isBiometricUnlockEnabled &&
            !prefManager.lockoutManager.isLockedOut() &&
            BiometricAuthHelper.canUseBiometrics(this)

        val shieldShown = overlayController.show(packageName)
        if (!shieldShown || useBiometric) {
            launchLockScreenActivity(packageName, autoBiometric = useBiometric)
        }
    }

    private fun launchLockScreenActivity(packageName: String, autoBiometric: Boolean) {
        val intent = Intent(this, LockScreenActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION,
            )
            putExtra(LockScreenActivity.EXTRA_PACKAGE_NAME, packageName)
            putExtra(LockScreenActivity.EXTRA_AUTO_BIOMETRIC, autoBiometric)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun recycleCompat(node: AccessibilityNodeInfo?) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                node.recycle()
            } catch (_: Exception) {
            }
        }
    }
}
