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
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LockAccessibilityService : AccessibilityService() {

    companion object {
        private const val USAGE_POLL_INTERVAL_MS = 500L
        private const val EVENT_SUPPRESS_POLL_WINDOW_MS = 150L

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var prefManager: PreferenceManager
    @Volatile
    private var launcherPackages: Set<String> = emptySet()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var overlayController: LockOverlayController
    private val sessionEngine = ForegroundSessionEngine()

    private var powerManager: PowerManager? = null
    private var keyguardManager: KeyguardManager? = null
    private var pollingJob: Job? = null
    private var pendingLauncherLockJob: Job? = null
    private var receiversRegistered = false

    @Volatile
    private var lastAccessibilityEventAtMs = 0L

    @Volatile
    private var lastProcessedUsageEventTs = 0L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    UnlockTracker.isScreenOn = false
                    pendingLauncherLockJob?.cancel()
                    pendingLauncherLockJob = null
                    sessionEngine.reset()
                    UnlockTracker.lockAll()
                    overlayController.dismiss(immediate = true)
                }
                Intent.ACTION_USER_PRESENT -> {
                    UnlockTracker.isScreenOn = true
                    checkVisibleWindowsNow()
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
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isRunning = true

        prefManager = PreferenceManager.getInstance(this)
        launcherPackages = resolveLauncherPackages()
        powerManager = getSystemService(PowerManager::class.java)
        keyguardManager = getSystemService(KeyguardManager::class.java)
        UnlockTracker.isScreenOn = powerManager?.isInteractive ?: true

        overlayController = LockOverlayController(
            serviceContext = this,
            scope = serviceScope,
            prefManager = prefManager,
            onBackPressed = { performGlobalAction(GLOBAL_ACTION_HOME) }
        )
        overlayController.prewarm()

        registerServiceReceivers()

        serviceScope.launch(Dispatchers.IO) {
            prefManager.prewarm()
            AppMetadataCache.prewarm(this@LockAccessibilityService, prefManager.getLockedApps())
        }

        ensureForegroundServiceRunning()
        startPolling()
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
        pollingJob?.cancel()
        pollingJob = null
        pendingLauncherLockJob?.cancel()
        pendingLauncherLockJob = null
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
            ContextCompat.RECEIVER_NOT_EXPORTED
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
            ContextCompat.RECEIVER_NOT_EXPORTED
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
            val intent = Intent(this, AppLockService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {
        }
    }

    private fun resolveLauncherPackages(): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapTo(HashSet()) { it.activityInfo.packageName }
    }

    // ── Accessibility event path ─────────────────────────────────────────

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !isRunning) return

        val nowMs = SystemClock.elapsedRealtime()
        lastAccessibilityEventAtMs = nowMs

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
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
                    currentlyShowingOverlayPackage = overlayController.currentLockedPackage
                )
                executeAction(action)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                checkVisibleWindowsNow()
            }
        }
    }

    override fun onInterrupt() {}

    // ── Window inspection (handles Split Screen, Pop-up View, Overlays) ──

    private data class WindowSnapshot(
        val visibleAppPackages: Set<String>,
        val activeAppPackage: String?,
        val overlayPackages: Set<String>,
        val hasActiveTransientOverlay: Boolean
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
                val pkg = try {
                    win.root?.packageName?.toString()
                } catch (_: Exception) {
                    null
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
                underlyingAppStillVisible = appWindowCount > 1
            )
            if (isTransient) {
                hasTransientOverlay = true
                continue
            }

            if (winType == AccessibilityWindowInfo.TYPE_APPLICATION &&
                !PackageClassifier.isAlwaysIgnoredSystemOrTransient(pkg, lockedApps)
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
            hasActiveTransientOverlay = hasTransientOverlay
        )
    }

    private fun checkVisibleWindowsNow() {
        val nowMs = SystemClock.elapsedRealtime()
        val snapshot = inspectWindows()
        val lockedApps = prefManager.getLockedApps()

        if (snapshot.visibleAppPackages.isEmpty() && !snapshot.hasActiveTransientOverlay) {
            val rootPkg = try {
                rootInActiveWindow?.packageName?.toString()
            } catch (_: Exception) {
                null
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
                    currentlyShowingOverlayPackage = overlayController.currentLockedPackage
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
            currentlyShowingOverlayPackage = overlayController.currentLockedPackage
        )
        executeAction(action)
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
                launcherPackages = launcherPackages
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

            while (isActive) {
                delay(USAGE_POLL_INTERVAL_MS)
                if (!UnlockTracker.isScreenOn) continue
                if (prefManager.getLockedApps().isEmpty()) continue
                if (overlayController.isShowing) continue
                if (sessionEngine.isTransientOverlayActive(SystemClock.elapsedRealtime())) continue

                val now = System.currentTimeMillis()
                val queryStart = maxOf(lastProcessedUsageEventTs, now - 3000L)
                if (queryStart >= now) continue

                var topPkg: String? = null
                var topClass: String? = null
                var latestTs = lastProcessedUsageEventTs

                try {
                    val events = usm.queryEvents(queryStart, now)
                    while (events != null && events.hasNextEvent()) {
                        events.getNextEvent(reusableEvent)
                        if (reusableEvent.eventType == 1 && reusableEvent.timeStamp > latestTs) {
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
                        currentlyShowingOverlayPackage = overlayController.currentLockedPackage
                    )
                    executeAction(action)
                }
            }
        }
    }

    private fun showLockForPackage(packageName: String) {
        if (overlayController.show(packageName)) return

        val intent = Intent(this, LockScreenActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
            putExtra(LockScreenActivity.EXTRA_PACKAGE_NAME, packageName)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
        }
    }
}
