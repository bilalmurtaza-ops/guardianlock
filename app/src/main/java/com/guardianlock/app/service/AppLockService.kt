package com.guardianlock.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.guardianlock.app.GuardianLockApp
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.BiometricAuthHelper
import com.guardianlock.app.security.UnlockTracker
import com.guardianlock.app.ui.LockOverlayController
import com.guardianlock.app.ui.LockScreenActivity
import com.guardianlock.app.ui.PinSetupActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Persistent foreground monitoring supervisor.
 *
 * - Keeps the persistent status notification synchronized with live protection state
 *   (Accessibility active, UsageStats fallback active, or paused).
 * - Automatically activates an off-main-thread `UsageStatsManager` fallback monitor
 *   whenever [LockAccessibilityService] is inactive and Usage Access is granted, ensuring
 *   locked apps stay protected instead of failing silently.
 */
class AppLockService : Service() {

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val FALLBACK_POLL_INTERVAL_MS = 500L
        private const val FALLBACK_LOOKBACK_MS = 3_000L
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefManager: PreferenceManager
    private lateinit var roleResolver: CachedSystemRoleResolver
    private var notificationManager: NotificationManager? = null

    private var fallbackOverlayController: LockOverlayController? = null
    private val fallbackSessionEngine = ForegroundSessionEngine()
    private var fallbackPollJob: Job? = null
    private var fallbackLauncherJob: Job? = null
    private var monitorJob: Job? = null

    @Volatile
    private var lastFallbackEventTs = 0L

    private var lastNotificationState: Triple<Int, Boolean, Boolean>? = null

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
                    fallbackPollJob?.cancel()
                    fallbackPollJob = null
                    fallbackLauncherJob?.cancel()
                    fallbackLauncherJob = null
                    fallbackSessionEngine.reset()
                    UnlockTracker.lockAll()
                    fallbackOverlayController?.dismiss(immediate = true)
                    if (!LockAccessibilityService.isRunning) {
                        LockScreenActivity.dismissActive()
                    }
                }
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> {
                    UnlockTracker.isScreenOn = true
                    updateFallbackPolling(LockAccessibilityService.isRunning)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefManager = PreferenceManager.getInstance(this)
        roleResolver = CachedSystemRoleResolver(this, scope = serviceScope)
        notificationManager = getSystemService(NotificationManager::class.java)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        serviceScope.launch(Dispatchers.IO) {
            try {
                roleResolver.prewarm()
                prefManager.prewarm()
            } catch (_: Exception) {
            }
        }

        observeProtectionState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = createNotification(
            lockedCount = prefManager.configFlow.value.lockedApps.size,
            accessibilityRunning = LockAccessibilityService.isRunning,
            usageAccessGranted = PermissionChecker.hasUsageStatsPermission(this),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        updateFallbackPolling(LockAccessibilityService.isRunning)
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        fallbackOverlayController?.onConfigurationChanged()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        monitorJob?.cancel()
        fallbackPollJob?.cancel()
        fallbackLauncherJob?.cancel()
        fallbackOverlayController?.destroy()
        fallbackOverlayController = null
        if (!LockAccessibilityService.isRunning) {
            LockScreenActivity.onOverlayShieldDismissRequested = null
            LockScreenActivity.dismissActive()
        }
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observeProtectionState() {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            combine(
                prefManager.configFlow.map { it.lockedApps.size }.distinctUntilChanged(),
                LockAccessibilityService.isRunningFlow,
            ) { lockedCount, a11yRunning ->
                lockedCount to a11yRunning
            }.distinctUntilChanged().collect { (lockedCount, a11yRunning) ->
                val usageGranted = PermissionChecker.hasUsageStatsPermission(this@AppLockService)
                val nextState = Triple(lockedCount, a11yRunning, usageGranted)
                if (nextState != lastNotificationState) {
                    lastNotificationState = nextState
                    notificationManager?.notify(
                        NOTIFICATION_ID,
                        createNotification(lockedCount, a11yRunning, usageGranted),
                    )
                }
                updateFallbackPolling(a11yRunning)
            }
        }
    }

    private fun updateFallbackPolling(accessibilityRunning: Boolean) {
        if (accessibilityRunning) {
            fallbackPollJob?.cancel()
            fallbackPollJob = null
            fallbackLauncherJob?.cancel()
            fallbackLauncherJob = null
            fallbackOverlayController?.dismiss(immediate = true)
            fallbackSessionEngine.reset()
            return
        }

        if (!UnlockTracker.isScreenOn || prefManager.getLockedApps().isEmpty()) {
            fallbackPollJob?.cancel()
            fallbackPollJob = null
            return
        }

        if (fallbackPollJob?.isActive == true) return
        if (!PermissionChecker.hasUsageStatsPermission(this)) return

        lastFallbackEventTs = System.currentTimeMillis()
        fallbackPollJob = serviceScope.launch(Dispatchers.Default) {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return@launch
            val reusableEvent = UsageEvents.Event()
            val targetEventType = activityResumedEventType

            while (isActive && !LockAccessibilityService.isRunning && UnlockTracker.isScreenOn) {
                delay(FALLBACK_POLL_INTERVAL_MS)
                if (LockAccessibilityService.isRunning || !UnlockTracker.isScreenOn) break
                val lockedApps = prefManager.getLockedApps()
                if (lockedApps.isEmpty()) break
                if (fallbackOverlayController?.isShowing == true ||
                    LockScreenActivity.isForegroundActive
                ) {
                    continue
                }

                val now = System.currentTimeMillis()
                if (lastFallbackEventTs > now) {
                    lastFallbackEventTs = now - FALLBACK_LOOKBACK_MS
                }
                val queryStart = maxOf(lastFallbackEventTs, now - FALLBACK_LOOKBACK_MS)
                if (queryStart >= now) continue

                var topPkg: String? = null
                var topClass: String? = null
                var latestTs = lastFallbackEventTs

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

                lastFallbackEventTs = latestTs
                val pkg = topPkg ?: continue

                withContext(Dispatchers.Main.immediate) {
                    if (LockAccessibilityService.isRunning) return@withContext
                    val mainNowMs = SystemClock.elapsedRealtime()
                    val roles = roleResolver.get(mainNowMs)
                    val activeLockPkg = fallbackOverlayController?.currentLockedPackage
                        ?: LockScreenActivity.activeLockedPackage?.takeIf { LockScreenActivity.isForegroundActive }
                    val action = fallbackSessionEngine.onWindowStateChanged(
                        packageName = pkg,
                        className = topClass,
                        isOverlayWindow = false,
                        visibleAppPackages = emptySet(),
                        hasActiveTransientOverlay = false,
                        nowMs = mainNowMs,
                        selfPackage = packageName,
                        launcherPackages = roles.launchers,
                        lockedApps = prefManager.getLockedApps(),
                        currentlyShowingOverlayPackage = activeLockPkg,
                        imePackages = roles.imes,
                        relockPolicy = prefManager.relockPolicy,
                        rolePackages = roles,
                    )
                    executeFallbackAction(action)
                }
            }
        }
    }

    private fun executeFallbackAction(action: ForegroundSessionEngine.Action) {
        when (action) {
            ForegroundSessionEngine.Action.None -> return
            ForegroundSessionEngine.Action.DismissOverlay -> {
                fallbackOverlayController?.dismiss(immediate = true)
                LockScreenActivity.dismissActive()
            }
            is ForegroundSessionEngine.Action.ShowLock -> {
                fallbackLauncherJob?.cancel()
                fallbackLauncherJob = null
                showFallbackLock(action.packageName)
            }
            is ForegroundSessionEngine.Action.ScheduleLauncherLock -> {
                scheduleFallbackLauncherLock(action.delayMs)
            }
            is ForegroundSessionEngine.Action.DismissAndScheduleLauncherLock -> {
                fallbackOverlayController?.dismiss(immediate = true)
                LockScreenActivity.dismissActive()
                scheduleFallbackLauncherLock(action.delayMs)
            }
        }
    }

    private fun scheduleFallbackLauncherLock(delayMs: Long) {
        fallbackLauncherJob?.cancel()
        fallbackLauncherJob = serviceScope.launch {
            var remainingWaitMs = delayMs
            var retries = 0
            while (remainingWaitMs > 0L && retries < 3) {
                delay(remainingWaitMs)
                val nowMs = SystemClock.elapsedRealtime()
                val roles = roleResolver.get(nowMs)
                remainingWaitMs = fallbackSessionEngine.onLauncherGraceExpired(
                    nowMs = nowMs,
                    visibleAppPackages = roles.launchers,
                    hasActiveTransientOverlay = false,
                    launcherPackages = roles.launchers,
                    relockPolicy = prefManager.relockPolicy,
                    rolePackages = roles,
                )
                retries++
            }
        }
    }

    private fun showFallbackLock(packageName: String) {
        if (LockScreenActivity.isForegroundActive && LockScreenActivity.activeLockedPackage == packageName) return
        val controller = fallbackOverlayController ?: LockOverlayController(
            serviceContext = this,
            scope = serviceScope,
            prefManager = prefManager,
            onBackPressed = { sendToHome() },
            onBiometricRequested = { pkg -> launchFallbackLockActivity(pkg, autoBiometric = true) },
        ).also { fallbackOverlayController = it }

        LockScreenActivity.onOverlayShieldDismissRequested = { handoffPkg ->
            if (fallbackOverlayController?.currentLockedPackage == handoffPkg) {
                fallbackOverlayController?.dismiss(immediate = true)
            }
        }

        val useBiometric = prefManager.isBiometricUnlockEnabled &&
            !prefManager.lockoutManager.isLockedOut() &&
            BiometricAuthHelper.canUseBiometrics(this)

        val shieldShown = controller.show(packageName)
        if (!shieldShown || useBiometric) {
            launchFallbackLockActivity(packageName, autoBiometric = useBiometric)
        }
    }

    private fun launchFallbackLockActivity(packageName: String, autoBiometric: Boolean) {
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

    private fun sendToHome() {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        try {
            startActivity(homeIntent)
        } catch (_: Exception) {
        }
    }

    private fun createNotification(
        lockedCount: Int,
        accessibilityRunning: Boolean,
        usageAccessGranted: Boolean,
    ): Notification {
        val intent = Intent(this, PinSetupActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val (title, text) = when {
            !accessibilityRunning && usageAccessGranted -> {
                getString(R.string.notification_title_fallback) to
                    getString(R.string.notification_text_fallback)
            }
            !accessibilityRunning && !usageAccessGranted -> {
                getString(R.string.notification_title_paused) to
                    getString(R.string.notification_text_paused)
            }
            lockedCount == 0 -> {
                getString(R.string.notification_title_active) to
                    getString(R.string.notification_text_no_apps)
            }
            else -> {
                getString(R.string.notification_title_active) to
                    resources.getQuantityString(R.plurals.notification_text_protecting, lockedCount, lockedCount)
            }
        }

        return NotificationCompat.Builder(this, GuardianLockApp.CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_lock)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }
}
