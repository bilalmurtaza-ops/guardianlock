package com.guardianlock.app.service

import android.accessibilityservice.AccessibilityService
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.UnlockTracker
import com.guardianlock.app.ui.LockScreenActivity

class LockAccessibilityService : AccessibilityService() {

    private lateinit var prefManager: PreferenceManager
    private lateinit var launcherPackages: Set<String>
    private val handler = Handler(Looper.getMainLooper())

    // Polling fallback: catches apps that never fire TYPE_WINDOW_STATE_CHANGED
    // (single-Activity Compose apps, Flutter apps, some games, etc.).
    private var pollingActive = false
    private val pollInterval = 1200L // ms

    // System/transient packages to ignore — keyboards, overlays, system UI.
    // Uses prefix matching so all sub-packages are covered.
    private val systemPrefixes = listOf(
        "com.android.systemui",
        "com.google.android.packageinstaller",
        "com.google.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
        "com.samsung.android.honeyboard",
        "com.samsung.android.app.routines",
        "com.samsung.android.incallui",
        "com.samsung.android.app.cocktailbarservice",
        "com.google.android.inputmethod",
        "com.samsung.android.inputmethod",
        "com.swiftkey.swiftkeyconfigurator",
        "com.touchtype.swiftkey",
        "com.microsoft.swiftkey",
        "com.google.android.gms",
        "android"
    )

    // Overlay / assistant packages — treated as transparent layers.
    private val overlayPrefixes = listOf(
        "com.google.android.googlequicksearchbox",   // Circle to Search / Google Assistant
        "com.google.android.apps.bard",              // Google Gemini
        "com.google.android.apps.search.assistant",  // Google Assistant standalone
        "com.google.android.as",                     // Android System Intelligence
        "com.google.android.musicsearch",            // Music search via assistant
        "com.samsung.android.app.smartcapture",      // Screenshot toolbar
        "com.samsung.android.capture",               // Screen capture
        "com.samsung.android.app.clipboardedge",     // Clipboard panel
        "com.samsung.android.game.gametools",        // Game Tools
        "com.samsung.android.app.cocktailbarservice",// Edge panels
        "com.samsung.android.sidegesturepad",        // Side gesture
        "com.samsung.android.app.spage",             // Samsung Free
        "com.samsung.android.smartsuggestions",      // Smart suggestions
        "com.android.systemui",                      // Volume, power, biometric
        "com.android.settings"                       // Quick Settings
    )

    override fun onCreate() {
        super.onCreate()
        prefManager = PreferenceManager(this)
        launcherPackages = resolveLauncherPackages()
        startPolling()
    }

    override fun onDestroy() {
        stopPolling()
        super.onDestroy()
    }

    private fun resolveLauncherPackages(): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapTo(HashSet()) { it.activityInfo.packageName }
    }

    private fun isOverlayPackage(pkg: String): Boolean {
        // Any Google app overlapping should NOT trigger lock screen for underlying app, per user requirements
        if (pkg.startsWith("com.google.android.")) return true
        return overlayPrefixes.any { pkg.startsWith(it) }
    }

    private fun isSystemPackage(pkg: String): Boolean {
        return systemPrefixes.any { prefix ->
            pkg == prefix || pkg.startsWith("$prefix.")
        }
    }

    // ── Accessibility event path ─────────────────────────────────────────

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val packageName: String

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                packageName = event.packageName?.toString() ?: return
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                // Fallback: some apps only fire this. Use root window package.
                packageName = try {
                    rootInActiveWindow?.packageName?.toString() ?: return
                } catch (_: Exception) { return }
            }
            else -> return
        }

        handleForegroundChange(packageName)
    }

    override fun onInterrupt() {}

    // ── UsageStats polling fallback ──────────────────────────────────────

    private fun startPolling() {
        pollingActive = true
        handler.post(pollRunnable)
    }

    private fun stopPolling() {
        pollingActive = false
        handler.removeCallbacks(pollRunnable)
    }

    private val pollRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!pollingActive) return
            // Nothing can change foreground-app-wise while the screen is off — skip
            // the UsageStatsManager query entirely to avoid burning battery on a
            // 1200ms timer around the clock. Still re-posts so polling resumes
            // instantly the moment the screen comes back on.
            if (UnlockTracker.isScreenOn) {
                try {
                    val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                    if (usm != null) {
                        val now = System.currentTimeMillis()
                        val events = usm.queryEvents(now - 3000, now)
                        val event = android.app.usage.UsageEvents.Event()
                        var topPkg: String? = null
                        var matchTime = 0L

                        while (events != null && events.hasNextEvent()) {
                            events.getNextEvent(event)
                            if (event.eventType == 1) { // ACTIVITY_RESUMED (1) (constant added in API 28, raw value 1 exists since 21)
                                if (event.timeStamp > matchTime) {
                                    matchTime = event.timeStamp
                                    topPkg = event.packageName
                                }
                            }
                        }
                        if (topPkg != null) {
                            handleForegroundChange(topPkg)
                        }
                    }
                } catch (t: Throwable) {
                    // Ignore any exception or error (like NoSuchMethodError on older APIs)
                }
            }
            handler.postDelayed(this, pollInterval)
        }
    }

    // ── Shared foreground-change logic ────────────────────────────────────

    private fun handleForegroundChange(packageName: String) {
        // Skip our own app
        if (packageName == this.packageName) return

        // Launcher → lock previous app, reset tracking
        if (packageName in launcherPackages) {
            UnlockTracker.currentForegroundPackage?.let { UnlockTracker.lock(it) }
            UnlockTracker.currentForegroundPackage = packageName // Track launcher to prevent usage stats race condition
            return
        }

        // System UI / keyboards / overlays → ignore entirely
        if (isSystemPackage(packageName)) return

        // Transparent overlay (screenshot, Gemini, Circle-to-Search, etc.) →
        // the user is still inside the previous app, so skip without locking.
        if (isOverlayPackage(packageName)) return

        // Same app still in foreground
        if (packageName == UnlockTracker.currentForegroundPackage) return

        // New app → lock previous, track new
        UnlockTracker.currentForegroundPackage?.let { prev -> UnlockTracker.lock(prev) }
        UnlockTracker.currentForegroundPackage = packageName

        // Check if this app needs locking
        if (prefManager.isAppLocked(packageName) && !UnlockTracker.isUnlocked(packageName)) {
            launchLockScreen(packageName)
        }
    }

    private fun launchLockScreen(packageName: String) {
        val intent = Intent(this, LockScreenActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(LockScreenActivity.EXTRA_PACKAGE_NAME, packageName)
        }
        startActivity(intent)
    }
}
