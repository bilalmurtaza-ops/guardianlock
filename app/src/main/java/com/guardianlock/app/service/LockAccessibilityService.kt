package com.guardianlock.app.service

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import com.guardianlock.app.data.AppMetadataCache
import com.guardianlock.app.data.PreferenceManager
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LockAccessibilityService : AccessibilityService() {

    companion object {
        private const val USAGE_POLL_INTERVAL_MS = 500L
        private const val EVENT_SUPPRESS_POLL_WINDOW_MS = 150L
        private const val POST_UNLOCK_RECHECK_DELAY_MS = 150L
        private const val USAGE_LOOKBACK_MS = 3_000L

        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var prefManager: PreferenceManager

    @Volatile
    private var launcherPackages: Set<String> = emptySet()

    @Volatile
    private var imePackages: Set<String> = emptySet()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var overlayController: LockOverlayController
    private val sessionEngine = ForegroundSessionEngine()

    private var powerManager: PowerManager? = null
    private var keyguardManager: KeyguardManager? = null
    private var pollingJob: Job? = null
    private var pendingLauncherLockJob: Job? = null
    private var postUnlockRecheckJob: Job? = null
    private var receiversRegistered = false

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
                    pendingLauncherLockJob?.cancel()
                    pendingLauncherLockJob = null
                    postUnlockRecheckJob?.cancel()
                    postUnlockRecheckJob = null
                    sessionEngine.reset()
                    UnlockTracker.lockAll()
                    if (::overlayController.isInitialized) {
                        overlayController.dismiss(immediate = true)
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    UnlockTracker.isScreenOn = true
                    checkVisibleWindowsNow()
                    schedulePostUnlockRecheck()
                }
                Intent.ACTION_SCREEN_ON -> {
                    UnlockTracker.isScreenOn = true
                    if (keyguardManager?.isKeyguardLocked == false) {
                        checkVisibleWindowsNow()
                    }
                }
            }
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            launcherPackages = resolveLauncherPackages()
            imePackages = resolveImePackages()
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
        launcherPackages = resolveLauncherPackages()
        imePackages = resolveImePackages()
        powerManager = getSystemService(PowerManager::class.java)
        keyguardManager = getSystemService(KeyguardManager::class.java)
        UnlockTracker.isScreenOn = powerManager?.isInteractive ?: true

        overlayController = LockOverlayController(
            serviceContext = this,
            scope = serviceScope,
            prefManager = prefManager,
            onBackPressed = { performGlobalAction(GLOBAL_ACTION_HOME) },
        )
        overlayController.prewarm()

        registerServiceReceivers()

        serviceScope.launch(Dispatchers.IO) {
            try {
                prefManager.prewarm()
                AppMetadataCache.prewarm(this@LockAccessibilityService, prefManager.getLockedApps())
            } catch (_: Exception) {
            }
        }

        ensureForegroundServiceRunning()
        startPolling()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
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
        pollingJob?.cancel()
        pollingJob = null
        pendingLauncherLockJob?.cancel()
        pendingLauncherLockJob = null
        postUnlockRecheckJob?.cancel()
        postUnlockRecheckJob = null
        sessionEngine.reset()
        unregisterServiceReceivers()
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

    private fun resolveLauncherPackages(): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapTo(HashSet()) { it.activityInfo.packageName }
    }

    private fun resolveImePackages(): Set<String> {
        val imm = getSystemService(InputMethodManager::class.java) ?: return emptySet()
        return imm.enabledInputMethodList.mapNotNullTo(HashSet()) { it.packageName }
    }

    // ── Accessibility event path ─────────────────────────────────────────

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !isRunning || !::prefManager.isInitialized) return

        val nowMs = SystemClock.elapsedRealtime()
        lastAccessibilityEventAtMs = nowMs

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            val cls = event.className?.toString()
            val snapshot = inspectWindows()
            val action = sessionEngine.onWindowStateChanged(
                packageName = pkg,
                className = cls,
                isOverlayWindow = pkg in snapshot.overlayPackages,
                visibleAppPackages = snapshot.visibleAppPackages,
                hasActiveTransientOverlay = snapshot.hasActiveTransientOverlay,
                nowMs = nowMs,
                selfPackage = this.packageName,
                launcherPackages = launcherPackages,
                lockedApps = prefManager.getLockedApps(),
                currentlyShowingOverlayPackage = currentActiveLockPackage(),
                imePackages = imePackages,
                relockPolicy = prefManager.relockPolicy,
            )
            executeAction(action)
        } else if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            checkVisibleWindowsNow()
        }
    }

    override fun onInterrupt() {}

    // ── Window inspection (handles Split Screen, Pop-up View, Overlays) ──

    private data class WindowSnapshot(
        val visibleAppPackages: Set<String>,
        val activeAppPackage: String?,
        val overlayPackages: Set<String>,
        val hasActiveTransientOverlay: Boolean,
    )

    private fun inspectWindows(): WindowSnapshot {
        val lockedApps = prefManager.getLockedApps()
        val rawWindows = ArrayList<Triple<String, Int, Boolean>>()
        val overlays = HashSet<String>()
        var activeApp: String? = null

        val windowList = try {
            windows
        } catch (_: Exception) {
            null
        }

        if (!windowList.isNullOrEmpty()) {
            for (win in windowList) {
                var root: AccessibilityNodeInfo? = null
                val pkg = try {
                    root = win.root
                    root?.packageName?.toString()
                } catch (_: Exception) {
                    null
                } finally {
                    recycleCompat(root)
                } ?: continue

                if (pkg == this.packageName) continue
                val isAppWin = win.type == AccessibilityWindowInfo.TYPE_APPLICATION
                val isActive = win.isActive || win.isFocused
                rawWindows.add(Triple(pkg, win.type, isActive))
                if (!isAppWin) {
                    overlays.add(pkg)
                }
            }
        }

        val visibleApps = LinkedHashSet<String>()
        var hasTransientOverlay = false
        val appWindowCount = rawWindows.count { it.second == AccessibilityWindowInfo.TYPE_APPLICATION }

        for ((pkg, winType, isActive) in rawWindows) {
            val isOverlayWin = winType != AccessibilityWindowInfo.TYPE_APPLICATION
            val knownClass = sessionEngine.getLastActivityClass(pkg)
            val isTransient = PackageClassifier.isTransientOverlayPackage(
                packageName = pkg,
                className = knownClass,
                lockedApps = lockedApps,
                isOverlayWindow = isOverlayWin,
                underlyingAppStillVisible = appWindowCount > 1,
            )
            if (isTransient) {
                hasTransientOverlay = true
                continue
            }

            if (winType == AccessibilityWindowInfo.TYPE_APPLICATION &&
                !PackageClassifier.isAlwaysIgnoredSystemOrTransient(pkg, lockedApps, imePackages)
            ) {
                visibleApps.add(pkg)
                if (isActive) {
                    activeApp = pkg
                }
            }
        }

        return WindowSnapshot(
            visibleAppPackages = visibleApps,
            activeAppPackage = activeApp,
            overlayPackages = overlays,
            hasActiveTransientOverlay = hasTransientOverlay,
        )
    }

    private fun checkVisibleWindowsNow() {
        val nowMs = SystemClock.elapsedRealtime()
        val snapshot = inspectWindows()
        val lockedApps = prefManager.getLockedApps()

        if (snapshot.visibleAppPackages.isEmpty() && !snapshot.hasActiveTransientOverlay) {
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
                val action = sessionEngine.onWindowStateChanged(
                    packageName = rootPkg,
                    className = null,
                    isOverlayWindow = false,
                    visibleAppPackages = emptySet(),
                    hasActiveTransientOverlay = false,
                    nowMs = nowMs,
                    selfPackage = packageName,
                    launcherPackages = launcherPackages,
                    lockedApps = lockedApps,
                    currentlyShowingOverlayPackage = currentActiveLockPackage(),
                    imePackages = imePackages,
                    relockPolicy = prefManager.relockPolicy,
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
            launcherPackages = launcherPackages,
            lockedApps = lockedApps,
            currentlyShowingOverlayPackage = currentActiveLockPackage(),
            imePackages = imePackages,
            relockPolicy = prefManager.relockPolicy,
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
                scheduleLauncherLock(action.delayMs)
            }
        }
    }

    private fun scheduleLauncherLock(delayMs: Long) {
        pendingLauncherLockJob?.cancel()
        pendingLauncherLockJob = serviceScope.launch {
            delay(delayMs)
            val snapshot = inspectWindows()
            sessionEngine.onLauncherGraceExpired(
                nowMs = SystemClock.elapsedRealtime(),
                visibleAppPackages = snapshot.visibleAppPackages,
                hasActiveTransientOverlay = snapshot.hasActiveTransientOverlay,
                launcherPackages = launcherPackages,
                relockPolicy = prefManager.relockPolicy,
            )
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

            while (isActive) {
                delay(USAGE_POLL_INTERVAL_MS)
                if (!UnlockTracker.isScreenOn) continue
                if (prefManager.getLockedApps().isEmpty()) continue
                if (overlayController.isShowing || LockScreenActivity.activeLockedPackage != null) continue
                if (sessionEngine.isTransientOverlayActive(SystemClock.elapsedRealtime())) continue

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

                val elapsedNow = SystemClock.elapsedRealtime()
                if (elapsedNow - lastAccessibilityEventAtMs < EVENT_SUPPRESS_POLL_WINDOW_MS) {
                    continue
                }

                withContext(Dispatchers.Main.immediate) {
                    val snapshot = inspectWindows()
                    if (snapshot.hasActiveTransientOverlay) return@withContext
                    val action = sessionEngine.onWindowStateChanged(
                        packageName = pkg,
                        className = topClass,
                        isOverlayWindow = pkg in snapshot.overlayPackages,
                        visibleAppPackages = snapshot.visibleAppPackages,
                        hasActiveTransientOverlay = false,
                        nowMs = SystemClock.elapsedRealtime(),
                        selfPackage = packageName,
                        launcherPackages = launcherPackages,
                        lockedApps = prefManager.getLockedApps(),
                        currentlyShowingOverlayPackage = currentActiveLockPackage(),
                        imePackages = imePackages,
                        relockPolicy = prefManager.relockPolicy,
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
        return LockScreenActivity.activeLockedPackage
    }

    private fun showLockForPackage(packageName: String) {
        if (overlayController.show(packageName)) return

        val intent = Intent(this, LockScreenActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION,
            )
            putExtra(LockScreenActivity.EXTRA_PACKAGE_NAME, packageName)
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
