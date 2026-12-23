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

    @Test
    fun `extended 10s gemini session with system ui and keyboard events keeps instagram unlocked`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        val geminiAction = engine.onWindowStateChanged(
            packageName = "com.google.android.apps.bard",
            className = "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.RobinActivity",
            isOverlayWindow = true,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = true,
            nowMs = 1_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, geminiAction)

        // User interacts with Gemini + keyboard + SystemUI for 10 seconds
        for (step in 1..10) {
            val sysAction = engine.onWindowStateChanged(
                packageName = "com.android.systemui",
                className = "android.widget.FrameLayout",
                isOverlayWindow = true,
                visibleAppPackages = emptySet(),
                hasActiveTransientOverlay = true,
                nowMs = 1_000L + step * 1_000L,
                selfPackage = selfPkg,
                launcherPackages = launchers,
                lockedApps = locked,
                currentlyShowingOverlayPackage = null,
            )
            assertEquals(Action.None, sysAction)
        }

        // Gemini dismisses back to Instagram after 10.2s -> stays unlocked
        val returnWinAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram),
            activeAppPackage = instagram,
            hasActiveTransientOverlay = false,
            nowMs = 11_200L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, returnWinAction)
        assertTrue(unlockStore.isUnlocked(instagram))
    }

    @Test
    fun `notification shade and direct reply preserve instagram unlock until switching to another app`() {
        val locked = setOf(instagram, whatsapp)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        // Notification shade pulled down + direct reply
        val shadeAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram),
            activeAppPackage = null,
            hasActiveTransientOverlay = true,
            nowMs = 2_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, shadeAction)
        assertTrue(unlockStore.isUnlocked(instagram))

        // Tapping a WhatsApp notification launches WhatsApp and locks Instagram
        val tapWaAction = engine.onWindowStateChanged(
            packageName = whatsapp,
            className = "com.whatsapp.HomeActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(whatsapp),
            hasActiveTransientOverlay = false,
            nowMs = 4_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.ShowLock(whatsapp), tapWaAction)
        assertFalse(unlockStore.isUnlocked(instagram))
    }

    @Test
    fun `incoming call yields active lock overlay without unlocking app and re-locks after call`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram

        // Incoming call while Instagram lock overlay is showing
        val callAction = engine.onWindowStateChanged(
            packageName = "com.samsung.android.incallui",
            className = "com.android.incallui.InCallActivity",
            isOverlayWindow = false,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = false,
            nowMs = 1_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = instagram,
        )
        assertEquals(Action.DismissOverlay, callAction)
        assertFalse(unlockStore.isUnlocked(instagram))

        // Returning to Instagram after call ends immediately shows lock again
        val returnAction = engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.mainactivity.InstagramMainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 20_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.ShowLock(instagram), returnAction)
    }

    @Test
    fun `recents under instant mode locks after RECENTS_LOCK_GRACE_MS even if paused preview stays listed`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        val recentsAction = engine.onWindowStateChanged(
            packageName = samsungLauncher,
            className = "com.sec.android.app.launcher.recents.RecentsActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram, samsungLauncher),
            hasActiveTransientOverlay = false,
            nowMs = 5_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(
            Action.ScheduleLauncherLock(ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS),
            recentsAction,
        )

        // Intermediate TYPE_WINDOWS_CHANGED where launcher still owns active focus must not cancel timer
        val midTransition = engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram, samsungLauncher),
            activeAppPackage = samsungLauncher,
            hasActiveTransientOverlay = false,
            nowMs = 5_050L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, midTransition)
        assertTrue(unlockStore.isUnlocked(instagram))

        // Once 120ms expires while launcher still holds focus, Instagram locks
        engine.onLauncherGraceExpired(
            nowMs = 5_000L + ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS + 10L,
            visibleAppPackages = setOf(instagram, samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
            activeAppPackage = samsungLauncher,
        )
        assertFalse(unlockStore.isUnlocked(instagram))
    }

    @Test
    fun `leaving google app clears cached SearchActivity so later circle to search does not false-lock`() {
        val locked = setOf(instagram, googleApp)

        engine.onWindowStateChanged(
            packageName = googleApp,
            className = "com.google.android.googlequicksearchbox.SearchActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(googleApp),
            hasActiveTransientOverlay = false,
            nowMs = 1_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(
            "com.google.android.googlequicksearchbox.SearchActivity",
            engine.getLastActivityClass(googleApp),
        )

        // Switch to Instagram -> Google app's stale class must be evicted
        unlockStore.unlock(instagram)
        engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.mainactivity.InstagramMainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 2_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(null, engine.getLastActivityClass(googleApp))
    }

    @Test
    fun `pip youtube stays silent over chrome and re-locks when expanded back to fullscreen`() {
        val locked = setOf(youtube)
        unlockStore.currentForegroundPackage = youtube
        unlockStore.unlock(youtube)

        // User switches to Chrome while YouTube shrinks to PiP (visibleAppPackages={chrome}, pipAppPackages={youtube})
        val chromeAction = engine.onWindowStateChanged(
            packageName = chrome,
            className = "com.google.android.apps.chrome.Main",
            isOverlayWindow = false,
            visibleAppPackages = setOf(chrome),
            hasActiveTransientOverlay = false,
            nowMs = 1_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            pipAppPackages = setOf(youtube),
        )
        assertEquals(Action.None, chromeAction)
        assertFalse(unlockStore.isUnlocked(youtube))

        // Spurious window state event from PiP YouTube never triggers full-screen lock
        val pipNoiseAction = engine.onWindowStateChanged(
            packageName = youtube,
            className = "com.google.android.youtube.PlayerActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(chrome),
            hasActiveTransientOverlay = false,
            nowMs = 1_500L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            pipAppPackages = setOf(youtube),
        )
        assertEquals(Action.None, pipNoiseAction)

        // Expanding PiP YouTube back to full-screen prompts for PIN immediately
        val expandAction = engine.onWindowStateChanged(
            packageName = youtube,
            className = "com.google.android.youtube.HomeActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(youtube),
            hasActiveTransientOverlay = false,
            nowMs = 3_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            pipAppPackages = emptySet(),
        )
        assertEquals(Action.ShowLock(youtube), expandAction)
    }

    @Test
    fun `one ui quickstep recents with active launcher locks previewed app after grace and prompts on return`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        val quickstepAction = engine.onWindowStateChanged(
            packageName = samsungLauncher,
            className = "com.android.launcher3.uioverlays.QuickstepLauncher",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram, samsungLauncher),
            hasActiveTransientOverlay = false,
            nowMs = 10_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            activeAppPackage = samsungLauncher,
        )
        assertEquals(
            Action.ScheduleLauncherLock(ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS),
            quickstepAction,
        )

        val midWindowsChanged = engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram, samsungLauncher),
            activeAppPackage = samsungLauncher,
            hasActiveTransientOverlay = false,
            nowMs = 10_040L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, midWindowsChanged)
        assertTrue(unlockStore.isUnlocked(instagram))

        engine.onLauncherGraceExpired(
            nowMs = 10_000L + ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS + 10L,
            visibleAppPackages = setOf(instagram, samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
            activeAppPackage = samsungLauncher,
        )
        assertFalse(unlockStore.isUnlocked(instagram))

        val returnAction = engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.mainactivity.InstagramMainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 11_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            activeAppPackage = instagram,
        )
        assertEquals(Action.ShowLock(instagram), returnAction)
    }

    @Test
    fun `windows changed alone with active launcher and previewed app schedules recents lock`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        val action = engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram, samsungLauncher),
            activeAppPackage = samsungLauncher,
            hasActiveTransientOverlay = false,
            nowMs = 12_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(
            Action.ScheduleLauncherLock(ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS),
            action,
        )

        engine.onLauncherGraceExpired(
            nowMs = 12_000L + ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS + 10L,
            visibleAppPackages = setOf(instagram, samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
            activeAppPackage = samsungLauncher,
        )
        assertFalse(unlockStore.isUnlocked(instagram))
    }

    @Test
    fun `displacing app toward recents and immediately returning locks instantly under immediate policy`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        val dragStartAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram, samsungLauncher),
            activeAppPackage = samsungLauncher,
            hasActiveTransientOverlay = false,
            nowMs = 15_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            hasDisplacedAppUnderLauncher = true,
        )
        assertEquals(
            Action.ScheduleLauncherLock(ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS),
            dragStartAction,
        )

        val releaseBackAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram),
            activeAppPackage = instagram,
            hasActiveTransientOverlay = false,
            nowMs = 15_060L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            hasDisplacedAppUnderLauncher = false,
        )
        assertEquals(Action.ShowLock(instagram), releaseBackAction)
        assertFalse(unlockStore.isUnlocked(instagram))
    }

    @Test
    fun `displacing app toward recents also locks on window state return before grace expires`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        val dragAction = engine.onWindowStateChanged(
            packageName = samsungLauncher,
            className = "com.android.launcher3.uioverlays.QuickstepLauncher",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram, samsungLauncher),
            hasActiveTransientOverlay = false,
            nowMs = 16_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            activeAppPackage = samsungLauncher,
            hasDisplacedAppUnderLauncher = true,
        )
        assertEquals(
            Action.ScheduleLauncherLock(ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS),
            dragAction,
        )

        val returnAction = engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.mainactivity.InstagramMainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 16_050L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            activeAppPackage = instagram,
            hasDisplacedAppUnderLauncher = false,
        )
        assertEquals(Action.ShowLock(instagram), returnAction)
        assertFalse(unlockStore.isUnlocked(instagram))
    }

    @Test
    fun `going home after transient overlay clears stuck overlay state and locks instagram`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        // Photo Picker / Share Sheet / Notification Shade marks transientOverlayActive = true
        val overlayAction = engine.onWindowStateChanged(
            packageName = "com.google.android.providers.media.module",
            className = "com.android.providers.media.photopicker.PhotoPickerActivity",
            isOverlayWindow = true,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = true,
            nowMs = 20_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(Action.None, overlayAction)
        assertTrue(unlockStore.isUnlocked(instagram))

        // User goes straight to Home (only launcher visible, no transient overlay present) 200ms later
        val homeAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(samsungLauncher),
            activeAppPackage = samsungLauncher,
            hasActiveTransientOverlay = false,
            nowMs = 20_200L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertTrue(homeAction is Action.ScheduleLauncherLock)

        // Grace expires within the 700ms settle window (at 20_560ms) -> Instagram MUST still lock
        engine.onLauncherGraceExpired(
            nowMs = 20_200L + ForegroundSessionEngine.LAUNCHER_LOCK_GRACE_MS + 10L,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
            activeAppPackage = samsungLauncher,
        )
        assertFalse(unlockStore.isUnlocked(instagram))

        // Reopening Instagram triggers the lock prompt
        val reopenAction = engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.mainactivity.InstagramMainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 21_500L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            activeAppPackage = instagram,
        )
        assertEquals(Action.ShowLock(instagram), reopenAction)
    }

    @Test
    fun `swiping to recents within 700ms of closing transient overlay still locks instagram`() {
        val locked = setOf(instagram)
        unlockStore.currentForegroundPackage = instagram
        unlockStore.unlock(instagram)

        // Notification shade opens and closes
        engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram),
            activeAppPackage = null,
            hasActiveTransientOverlay = true,
            nowMs = 30_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram),
            activeAppPackage = instagram,
            hasActiveTransientOverlay = false,
            nowMs = 30_150L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertTrue(unlockStore.isUnlocked(instagram))

        // 200ms later (< 700ms OVERLAY_DISMISS_SETTLE_MS), user swipes into One UI Recents
        val recentsAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram, samsungLauncher),
            activeAppPackage = samsungLauncher,
            hasActiveTransientOverlay = false,
            nowMs = 30_350L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
        )
        assertEquals(
            Action.ScheduleLauncherLock(ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS),
            recentsAction,
        )

        engine.onLauncherGraceExpired(
            nowMs = 30_350L + ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS + 10L,
            visibleAppPackages = setOf(instagram, samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
            activeAppPackage = samsungLauncher,
        )
        assertFalse(unlockStore.isUnlocked(instagram))

        val reopenAction = engine.onWindowStateChanged(
            packageName = instagram,
            className = "com.instagram.mainactivity.InstagramMainActivity",
            isOverlayWindow = false,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = false,
            nowMs = 31_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            activeAppPackage = instagram,
        )
        assertEquals(Action.ShowLock(instagram), reopenAction)
    }
}
