package com.guardianlock.app.service

import com.guardianlock.app.security.Clock
import com.guardianlock.app.security.RelockPolicy
import com.guardianlock.app.security.SessionUnlockStore
import com.guardianlock.app.service.ForegroundSessionEngine.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ForegroundSessionEngineTest {

    private class FakeClock(var elapsedMs: Long = 1_000L) : Clock {
        override fun elapsedRealtimeMs(): Long = elapsedMs
        override fun currentTimeMillis(): Long = 1_700_000_000_000L + elapsedMs
        override fun bootCount(): Int = 1
    }

    private val selfPkg = "com.guardianlock.app"
    private val samsungLauncher = "com.sec.android.app.launcher"
    private val launchers = setOf(samsungLauncher)
    private val instagram = "com.instagram.android"
    private val whatsapp = "com.whatsapp"
    private val youtube = "com.google.android.youtube"
    private val chrome = "com.android.chrome"
    private val googleApp = "com.google.android.googlequicksearchbox"

    private lateinit var clock: FakeClock
    private lateinit var unlockStore: SessionUnlockStore
    private lateinit var engine: ForegroundSessionEngine

    @Before
    fun setUp() {
        clock = FakeClock()
        unlockStore = SessionUnlockStore(clock)
        engine = ForegroundSessionEngine(unlockStore)
    }

    @Test
    fun `circle to search with one ui launcher flash and occluded windows never locks instagram`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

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
            currentlyShowingOverlayPackage = null,
        )
        assertTrue(launcherAction is Action.ScheduleLauncherLock)
        assertTrue(unlockStore.isUnlocked(instagram))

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
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, ctsAction)
        assertTrue(unlockStore.isUnlocked(instagram))

        engine.onLauncherGraceExpired(
            nowMs = 1600L,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = true,
            launcherPackages = launchers,
        )
        assertTrue(unlockStore.isUnlocked(instagram))

        val winChangedDuringCts = engine.onWindowsChanged(
            visibleAppPackages = emptySet(),
            activeAppPackage = null,
            hasActiveTransientOverlay = true,
            nowMs = 1700L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, winChangedDuringCts)
        assertTrue(unlockStore.isUnlocked(instagram))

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
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, returnAction)
        assertTrue(unlockStore.isUnlocked(instagram))
    }

    @Test
    fun `circle to search and song search stay transparent even when google app is locked`() {
        val locked = setOf(instagram, googleApp)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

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
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, ctsAction)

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
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, childWidgetEvent)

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
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, songAction)
        assertTrue(unlockStore.isUnlocked(instagram))
    }

    @Test
    fun `tapping a locked youtube result from circle to search locks instagram and prompts youtube`() {
        val locked = setOf(instagram, youtube)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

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
            currentlyShowingOverlayPackage = null,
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
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.ShowLock(youtube), ytAction)
        assertFalse(unlockStore.isUnlocked(instagram))
    }

    @Test
    fun `actually pressing home locks previous app after grace period expires`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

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
            currentlyShowingOverlayPackage = null,
        )
        assertTrue(launcherAction is Action.ScheduleLauncherLock)

        engine.onLauncherGraceExpired(
            nowMs = 4000L + ForegroundSessionEngine.LAUNCHER_LOCK_GRACE_MS + 10L,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
        )
        assertFalse(unlockStore.isUnlocked(instagram))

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
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.ShowLock(instagram), reopenAction)
    }

    @Test
    fun `pressing home while lock overlay is showing dismisses overlay and schedules launcher lock`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram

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
            currentlyShowingOverlayPackage = instagram,
        )
        assertTrue(action is Action.DismissAndScheduleLauncherLock)
    }

    @Test
    fun `split screen keeps unlocked app unlocked while both visible and locks once left`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        val splitAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram, chrome),
            activeAppPackage = chrome,
            hasActiveTransientOverlay = false,
            nowMs = 7000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, splitAction)
        assertTrue(unlockStore.isUnlocked(instagram))

        val soloChromeAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(chrome),
            activeAppPackage = chrome,
            hasActiveTransientOverlay = false,
            nowMs = 7500L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, soloChromeAction)
        assertFalse(unlockStore.isUnlocked(instagram))
    }

    @Test
    fun `split screen with two unlocked apps locks both when pressing home`() {
        val locked = setOf(instagram, whatsapp)
        unlockStore.unlock(instagram)
        unlockStore.unlock(whatsapp)
        unlockStore.currentForegroundPackage = whatsapp

        val launcherAction = engine.onWindowStateChanged(
            packageName = samsungLauncher,
            className = "com.android.launcher3.Launcher",
            isOverlayWindow = false,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            nowMs = 8000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertTrue(launcherAction is Action.ScheduleLauncherLock)

        engine.onLauncherGraceExpired(
            nowMs = 8000L + ForegroundSessionEngine.LAUNCHER_LOCK_GRACE_MS + 10L,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
        )

        assertFalse(unlockStore.isUnlocked(instagram))
        assertFalse(unlockStore.isUnlocked(whatsapp))
    }

    @Test
    fun `transient overlay over active lock screen never dismisses lock overlay on launcher flash`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram

        engine.onWindowStateChanged(
            packageName = googleApp,
            className = "com.google.android.apps.search.omnient.host.activity.OmnientActivity",
            isOverlayWindow = true,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = true,
            nowMs = 9000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = instagram,
        )

        val launcherFlashAction = engine.onWindowStateChanged(
            packageName = samsungLauncher,
            className = "com.android.launcher3.Launcher",
            isOverlayWindow = false,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = true,
            nowMs = 9040L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = instagram,
        )
        assertEquals(Action.None, launcherFlashAction)
    }

    @Test
    fun `relock grace policy allows quick return within window and locks after expiration`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        // Switch to Chrome at t=1000ms under 15s grace policy
        val toChrome = engine.onWindowStateChanged(
            packageName = chrome,
            className = "com.google.android.apps.chrome.Main",
            isOverlayWindow = false,
            visibleAppPackages = setOf(chrome),
            hasActiveTransientOverlay = false,
            nowMs = 1000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            relockPolicy = RelockPolicy.GRACE_15_SECONDS,
        )
        assertEquals(Action.None, toChrome)

        // Return to Instagram 5s later -> still unlocked
        val returnEarly = engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.mainactivity.InstagramMainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 6000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            relockPolicy = RelockPolicy.GRACE_15_SECONDS,
        )
        assertEquals(Action.None, returnEarly)

        // Leave again at t=10_000ms and return at t=26_000ms (16s > 15s) -> must lock
        engine.onWindowStateChanged(
            packageName = chrome,
            className = "com.google.android.apps.chrome.Main",
            isOverlayWindow = false,
            visibleAppPackages = setOf(chrome),
            hasActiveTransientOverlay = false,
            nowMs = 10_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            relockPolicy = RelockPolicy.GRACE_15_SECONDS,
        )
        val returnExpired = engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.mainactivity.InstagramMainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 26_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            relockPolicy = RelockPolicy.GRACE_15_SECONDS,
        )
        assertEquals(Action.ShowLock(instagram), returnExpired)
    }

    @Test
    fun `onPackageRemoved clears unlock state and cached activity class`() {
        unlockStore.unlock(instagram)
        engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.MainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 1000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = setOf(instagram),
            currentlyShowingOverlayPackage = null,
        )

        engine.onPackageRemoved(instagram)

        assertFalse(unlockStore.isUnlocked(instagram))
        assertEquals(null, engine.getLastActivityClass(instagram))
    }

    @Test
    fun `activity class cache is bounded to MAX_TRACKED_PACKAGES`() {
        for (i in 1..(ForegroundSessionEngine.MAX_TRACKED_PACKAGES + 30)) {
            engine.onWindowStateChanged(
                packageName = "com.example.app$i",
                className = "com.example.app$i.MainActivity",
                isOverlayWindow = false,
                visibleAppPackages = setOf("com.example.app$i"),
                hasActiveTransientOverlay = false,
                nowMs = i.toLong(),
                selfPackage = selfPkg,
                launcherPackages = launchers,
                lockedApps = emptySet(),
                currentlyShowingOverlayPackage = null,
            )
        }
        assertEquals(ForegroundSessionEngine.MAX_TRACKED_PACKAGES, engine.getTrackedActivityClassCount())
    }
}
