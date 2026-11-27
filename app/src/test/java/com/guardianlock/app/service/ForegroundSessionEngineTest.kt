package com.guardianlock.app.service

import com.guardianlock.app.security.UnlockTracker
import com.guardianlock.app.service.ForegroundSessionEngine.Action
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ForegroundSessionEngineTest {

    private val selfPkg = "com.guardianlock.app"
    private val samsungLauncher = "com.sec.android.app.launcher"
    private val launchers = setOf(samsungLauncher)
    private val instagram = "com.instagram.android"
    private val youtube = "com.google.android.youtube"
    private val chrome = "com.android.chrome"
    private val googleApp = "com.google.android.googlequicksearchbox"

    private lateinit var engine: ForegroundSessionEngine

    @Before
    fun setUp() {
        UnlockTracker.lockAll()
        engine = ForegroundSessionEngine()
    }

    @After
    fun tearDown() {
        UnlockTracker.lockAll()
    }

    @Test
    fun `circle to search with one ui launcher flash and occluded windows never locks instagram`() {
        val locked = setOf(instagram)
        UnlockTracker.currentForegroundPackage = instagram
        UnlockTracker.unlock(instagram)

        // 1. Long-press gesture on nav pill causes Samsung Launcher to emit an event
        val launcherAction = engine.onWindowStateChanged(
            packageName = samsungLauncher,
            className = "com.android.launcher3.uioverlays.QuickstepLauncher",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram, samsungLauncher),
            hasActiveTransientOverlay = false,
            nowMs = 1000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertTrue(launcherAction is Action.ScheduleLauncherLock)
        // Must still be unlocked during the 350ms grace window!
        assertTrue(UnlockTracker.isUnlocked(instagram))

        // 2. 80ms later, Circle to Search (OmnientActivity) appears and cancels launcher lock
        val ctsAction = engine.onWindowStateChanged(
            packageName = googleApp,
            className = "com.google.android.apps.search.omnient.host.activity.OmnientActivity",
            isOverlayWindow = false,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = true,
            nowMs = 1080L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertEquals(Action.None, ctsAction)
        assertTrue(UnlockTracker.isUnlocked(instagram))

        // 3. Even after 350ms passes while Circle to Search is active, grace expiration does NOT lock Instagram
        engine.onLauncherGraceExpired(
            nowMs = 1600L,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = true,
            launcherPackages = launchers
        )
        assertTrue(UnlockTracker.isUnlocked(instagram))

        // 4. Occluded TYPE_WINDOWS_CHANGED while Circle to Search covers screen
        val winChangedDuringCts = engine.onWindowsChanged(
            visibleAppPackages = emptySet(),
            activeAppPackage = null,
            hasActiveTransientOverlay = true,
            nowMs = 1700L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertEquals(Action.None, winChangedDuringCts)
        assertTrue(UnlockTracker.isUnlocked(instagram))

        // 5. User closes Circle to Search; Instagram returns to foreground -> must NOT re-lock!
        val returnAction = engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.mainactivity.InstagramMainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 1900L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertEquals(Action.None, returnAction)
        assertTrue(UnlockTracker.isUnlocked(instagram))
    }

    @Test
    fun `circle to search and song search stay transparent even when google app is locked`() {
        val locked = setOf(instagram, googleApp)
        UnlockTracker.currentForegroundPackage = instagram
        UnlockTracker.unlock(instagram)

        // Circle to Search opens
        val ctsAction = engine.onWindowStateChanged(
            packageName = googleApp,
            className = "com.google.android.apps.search.omnient.host.activity.OmnientActivity",
            isOverlayWindow = false,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = true,
            nowMs = 2000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertEquals(Action.None, ctsAction)

        // User taps Song Search button inside Circle to Search, firing a generic FrameLayout event
        val childWidgetEvent = engine.onWindowStateChanged(
            packageName = googleApp,
            className = "android.widget.FrameLayout",
            isOverlayWindow = false,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = true,
            nowMs = 2150L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertEquals(Action.None, childWidgetEvent)

        // SoundSearchActivity opens
        val songAction = engine.onWindowStateChanged(
            packageName = googleApp,
            className = "com.google.android.apps.search.soundsearch.SoundSearchActivity",
            isOverlayWindow = false,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = true,
            nowMs = 2250L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertEquals(Action.None, songAction)
        assertTrue(UnlockTracker.isUnlocked(instagram))
    }

    @Test
    fun `tapping a locked youtube result from circle to search locks instagram and prompts youtube`() {
        val locked = setOf(instagram, youtube)
        UnlockTracker.currentForegroundPackage = instagram
        UnlockTracker.unlock(instagram)

        engine.onWindowStateChanged(
            packageName = googleApp,
            className = "com.google.android.apps.search.omnient.host.activity.OmnientActivity",
            isOverlayWindow = false,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = true,
            nowMs = 3000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )

        val ytAction = engine.onWindowStateChanged(
            packageName = youtube,
            className = "com.google.android.youtube.HomeActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(youtube),
            hasActiveTransientOverlay = false,
            nowMs = 3500L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertEquals(Action.ShowLock(youtube), ytAction)
        assertFalse(UnlockTracker.isUnlocked(instagram))
    }

    @Test
    fun `actually pressing home locks previous app after grace period expires`() {
        val locked = setOf(instagram)
        UnlockTracker.currentForegroundPackage = instagram
        UnlockTracker.unlock(instagram)

        val launcherAction = engine.onWindowStateChanged(
            packageName = samsungLauncher,
            className = "com.android.launcher3.Launcher",
            isOverlayWindow = false,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            nowMs = 4000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertTrue(launcherAction is Action.ScheduleLauncherLock)

        engine.onLauncherGraceExpired(
            nowMs = 4000L + ForegroundSessionEngine.LAUNCHER_LOCK_GRACE_MS + 10L,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers
        )
        assertFalse(UnlockTracker.isUnlocked(instagram))

        // Reopening Instagram must immediately request lock
        val reopenAction = engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.mainactivity.InstagramMainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 5000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertEquals(Action.ShowLock(instagram), reopenAction)
    }

    @Test
    fun `pressing home while lock overlay is showing dismisses overlay and schedules launcher lock`() {
        val locked = setOf(instagram)
        UnlockTracker.currentForegroundPackage = instagram

        val action = engine.onWindowStateChanged(
            packageName = samsungLauncher,
            className = "com.android.launcher3.Launcher",
            isOverlayWindow = false,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            nowMs = 6000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = instagram
        )
        assertTrue(action is Action.DismissAndScheduleLauncherLock)
    }

    @Test
    fun `split screen keeps unlocked app unlocked while both visible and locks once left`() {
        val locked = setOf(instagram)
        UnlockTracker.currentForegroundPackage = instagram
        UnlockTracker.unlock(instagram)

        // Focus moves to Chrome in split screen while Instagram remains visible
        val splitAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram, chrome),
            activeAppPackage = chrome,
            hasActiveTransientOverlay = false,
            nowMs = 7000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertEquals(Action.None, splitAction)
        assertTrue(UnlockTracker.isUnlocked(instagram))

        // Split screen closed, only Chrome remains visible -> Instagram locks
        val soloChromeAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(chrome),
            activeAppPackage = chrome,
            hasActiveTransientOverlay = false,
            nowMs = 7500L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null
        )
        assertEquals(Action.None, soloChromeAction)
        assertFalse(UnlockTracker.isUnlocked(instagram))
    }
}
