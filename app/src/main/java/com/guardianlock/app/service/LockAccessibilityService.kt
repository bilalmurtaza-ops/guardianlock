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

    private var powerManager: PowerManager? = null
    private var keyguardManager: KeyguardManager? = null
    private var pollingJob: Job? = null
    private var receiversRegistered = false

    @Volatile
    private var lastAccessibilityEventAtMs = 0L

    @Volatile
    private var lastWindowStatePackage: String? = null

    @Volatile
    private var lastWindowStateClassName: String? = null

    @Volatile
    private var lastProcessedUsageEventTs = 0L

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    UnlockTracker.isScreenOn = false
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
            // Android 14-17 may disallow starting FGS from background if exemptions aren't active.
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

        lastAccessibilityEventAtMs = SystemClock.elapsedRealtime()

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString() ?: return
                val cls = event.className?.toString()
                lastWindowStatePackage = pkg
                lastWindowStateClassName = cls
                val snapshot = inspectWindows()
                val isOverlayWindow = pkg in snapshot.overlayPackages
                val underlyingVisible = UnlockTracker.currentForegroundPackage?.let {
                    it in snapshot.visibleAppPackages
                } ?: false
                handleForegroundChange(
                    packageName = pkg,
                    className = cls,
                    isOverlayWindow = isOverlayWindow,
                    underlyingAppStillVisible = underlyingVisible,
                    visibleAppPackages = snapshot.visibleAppPackages
                )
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
        val overlayPackages: Set<String>
    )

    private fun inspectWindows(): WindowSnapshot {
        val lockedApps = prefManager.getLockedApps()
        val visibleApps = LinkedHashSet<String>()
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

                when (win.type) {
                    AccessibilityWindowInfo.TYPE_APPLICATION -> {
                        if (!PackageClassifier.isAlwaysIgnoredSystemOrTransient(pkg, lockedApps)) {
                            visibleApps.add(pkg)
                            if (win.isActive || win.isFocused) {
                                activeApp = pkg
                            }
                        }
                    }
                    else -> {
                        overlays.add(pkg)
                    }
                }
            }
        }

        return WindowSnapshot(visibleApps, activeApp, overlays)
    }

    private fun checkVisibleWindowsNow() {
        val snapshot = inspectWindows()
        val lockedApps = prefManager.getLockedApps()

        if (snapshot.visibleAppPackages.isEmpty()) {
            val rootPkg = try {
                rootInActiveWindow?.packageName?.toString()
            } catch (_: Exception) {
                null
            } ?: return

            if (rootPkg in launcherPackages && overlayController.isShowing) {
                overlayController.dismiss(immediate = true)
            }
            handleForegroundChange(
                packageName = rootPkg,
                className = null,
                isOverlayWindow = false,
                underlyingAppStillVisible = false,
                visibleAppPackages = emptySet()
            )
            return
        }

        // If user left the locked app (Home/Recents/another app), dismiss our overlay immediately.
        if (overlayController.isShowing) {
            val lockedPkg = overlayController.currentLockedPackage
            if (lockedPkg != null && lockedPkg !in snapshot.visibleAppPackages) {
                overlayController.dismiss(immediate = true)
            }
        }

        // Keep only unlocked apps that remain visible on screen (Split Screen / Pop-up View safe).
        UnlockTracker.retainOnlyUnlocked(snapshot.visibleAppPackages)

        // Lock any visible locked app that hasn't been unlocked for this session.
        for (pkg in snapshot.visibleAppPackages) {
            if (pkg in lockedApps && !UnlockTracker.isUnlocked(pkg)) {
                val otherVisible = snapshot.visibleAppPackages.any { it != pkg }
                val knownClass = if (pkg == lastWindowStatePackage) lastWindowStateClassName else null
                val classification = PackageClassifier.classify(
                    packageName = pkg,
                    className = knownClass,
                    selfPackageName = packageName,
                    launcherPackages = launcherPackages,
                    lockedApps = lockedApps,
                    isOverlayWindow = false,
                    underlyingAppStillVisible = otherVisible
                )
                if (classification == PackageClassifier.Classification.REGULAR_APP) {
                    UnlockTracker.currentForegroundPackage = snapshot.activeAppPackage ?: pkg
                    showLockForPackage(pkg)
                    return
                }
            }
        }

        val active = snapshot.activeAppPackage ?: snapshot.visibleAppPackages.firstOrNull() ?: return
        if (active in launcherPackages) {
            UnlockTracker.currentForegroundPackage?.let { UnlockTracker.lock(it) }
            UnlockTracker.currentForegroundPackage = active
        } else {
            val classification = PackageClassifier.classify(
                packageName = active,
                className = null,
                selfPackageName = packageName,
                launcherPackages = launcherPackages,
                lockedApps = lockedApps,
                isOverlayWindow = false,
                underlyingAppStillVisible = false
            )
            if (classification == PackageClassifier.Classification.REGULAR_APP) {
                UnlockTracker.currentForegroundPackage = active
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

            while (isActive) {
                delay(USAGE_POLL_INTERVAL_MS)
                if (!UnlockTracker.isScreenOn) continue
                if (prefManager.getLockedApps().isEmpty()) continue
                if (overlayController.isShowing) continue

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

                if (SystemClock.elapsedRealtime() - lastAccessibilityEventAtMs < EVENT_SUPPRESS_POLL_WINDOW_MS) {
                    continue
                }

                withContext(Dispatchers.Main.immediate) {
                    val snapshot = inspectWindows()
                    val isOverlayWindow = pkg in snapshot.overlayPackages
                    val underlyingVisible = UnlockTracker.currentForegroundPackage?.let {
                        it in snapshot.visibleAppPackages
                    } ?: false
                    handleForegroundChange(
                        packageName = pkg,
                        className = topClass,
                        isOverlayWindow = isOverlayWindow,
                        underlyingAppStillVisible = underlyingVisible,
                        visibleAppPackages = snapshot.visibleAppPackages
                    )
                }
            }
        }
    }

    // ── Shared foreground-change logic ────────────────────────────────────

    private fun handleForegroundChange(
        packageName: String,
        className: String?,
        isOverlayWindow: Boolean,
        underlyingAppStillVisible: Boolean,
        visibleAppPackages: Set<String>
    ) {
        val lockedApps = prefManager.getLockedApps()
        val classification = PackageClassifier.classify(
            packageName = packageName,
            className = className,
            selfPackageName = this.packageName,
            launcherPackages = launcherPackages,
            lockedApps = lockedApps,
            isOverlayWindow = isOverlayWindow,
            underlyingAppStillVisible = underlyingAppStillVisible
        )

        when (classification) {
            PackageClassifier.Classification.SELF -> return
            PackageClassifier.Classification.LAUNCHER -> {
                overlayController.dismiss(immediate = true)
                UnlockTracker.currentForegroundPackage?.let { UnlockTracker.lock(it) }
                UnlockTracker.currentForegroundPackage = packageName
                return
            }
            PackageClassifier.Classification.ALWAYS_IGNORE_SYSTEM,
            PackageClassifier.Classification.TRANSIENT_OVERLAY -> return
            PackageClassifier.Classification.REGULAR_APP -> {
                if (visibleAppPackages.isNotEmpty()) {
                    UnlockTracker.retainOnlyUnlocked(visibleAppPackages)
                } else if (packageName != UnlockTracker.currentForegroundPackage) {
                    UnlockTracker.currentForegroundPackage?.let { UnlockTracker.lock(it) }
                }

                UnlockTracker.currentForegroundPackage = packageName

                if (packageName in lockedApps && !UnlockTracker.isUnlocked(packageName)) {
                    showLockForPackage(packageName)
                } else if (overlayController.isShowing && overlayController.currentLockedPackage != packageName) {
                    overlayController.dismiss(immediate = true)
                }
            }
        }
    }

    private fun showLockForPackage(packageName: String) {
        if (overlayController.show(packageName)) return

        // Fallback if SYSTEM_ALERT_WINDOW isn't granted or WindowManager attachment failed.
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
