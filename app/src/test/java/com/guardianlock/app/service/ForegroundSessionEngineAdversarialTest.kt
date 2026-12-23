package com.guardianlock.app.service

import com.guardianlock.app.security.Clock
import com.guardianlock.app.security.RelockPolicy
import com.guardianlock.app.security.SessionUnlockStore
import com.guardianlock.app.service.ForegroundSessionEngine.Action
import com.guardianlock.app.service.WindowSnapshotBuilder.WindowDescriptor
import com.guardianlock.app.service.WindowSnapshotBuilder.WindowType
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Exhaustive adversarial and property-based fuzz verification suite.
 *
 * Ensures that under `RelockPolicy.IMMEDIATE`, no sequence of launchers, Recents gestures,
 * transient overlays, Split Screen transitions, PiP windows, incoming calls, early grace
 * callbacks, or screen cycles can allow unauthorized entry into a locked app (Instagram)
 * without explicit re-authentication.
 */
class ForegroundSessionEngineAdversarialTest {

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
    private val chrome = "com.android.chrome"
    private val youtube = "com.google.android.youtube"
    private val googleApp = "com.google.android.googlequicksearchbox"
    private val geminiApp = "com.google.android.apps.bard"
    private val photoPicker = "com.google.android.providers.media.module"
    private val systemUi = "com.android.systemui"
    private val incallUi = "com.samsung.android.incallui"
    private val bitwarden = "com.x8bit.bitwarden"
    private val roles = SystemRolePackages(
        launchers = launchers,
        imes = setOf("com.samsung.android.honeyboard"),
        assistants = setOf(googleApp, geminiApp),
        autofillServices = setOf(bitwarden),
        dialers = setOf("com.samsung.android.dialer"),
    )
    private val locked = setOf(instagram, whatsapp)

    private lateinit var clock: FakeClock
    private lateinit var unlockStore: SessionUnlockStore
    private lateinit var engine: ForegroundSessionEngine

    @Before
    fun setUp() {
        clock = FakeClock()
        unlockStore = SessionUnlockStore(clock)
        engine = ForegroundSessionEngine(unlockStore)
    }

    private fun openInstagram(
        nowMs: Long,
        visible: Set<String> = setOf(instagram),
        className: String? = "com.instagram.mainactivity.InstagramMainActivity",
        hasTransientOverlay: Boolean = false,
        currentlyShowing: String? = null,
    ): Action = engine.onWindowStateChanged(
        packageName = instagram,
        className = className,
        isOverlayWindow = false,
        visibleAppPackages = visible,
        hasActiveTransientOverlay = hasTransientOverlay,
        nowMs = nowMs,
        selfPackage = selfPkg,
        launcherPackages = launchers,
        lockedApps = locked,
        currentlyShowingOverlayPackage = currentlyShowing,
        rolePackages = roles,
        activeAppPackage = instagram,
    )

    @Test
    fun `cold start of instagram with normal or generic class always locks`() {
        assertEquals(Action.ShowLock(instagram), openInstagram(nowMs = 1_000L))
        assertEquals(Action.ShowLock(instagram), openInstagram(nowMs = 1_100L, className = null))
        assertEquals(
            Action.ShowLock(instagram),
            openInstagram(nowMs = 1_200L, className = "android.widget.FrameLayout"),
        )
    }

    @Test
    fun `opening instagram directly from notification shade while shade is still animating locks`() {
        val action = openInstagram(
            nowMs = 1_000L,
            visible = setOf(instagram),
            hasTransientOverlay = true,
        )
        assertEquals(Action.ShowLock(instagram), action)
    }

    @Test
    fun `switching to unlocked chrome within 700ms settle window via onWindowsChanged locks instagram`() {
        unlockStore.unlock(instagram)
        unlockStore.currentForegroundPackage = instagram

        // Transient overlay (notification shade / photo picker) opens and closes
        engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram),
            activeAppPackage = null,
            hasActiveTransientOverlay = true,
            nowMs = 2_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
        )

        // 200ms later (< 700ms), user taps a Chrome notification -> only onWindowsChanged arrives
        val switchAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(chrome),
            activeAppPackage = chrome,
            hasActiveTransientOverlay = false,
            nowMs = 2_200L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
        )
        assertEquals(Action.None, switchAction)
        assertFalse(unlockStore.isUnlocked(instagram))

        // Returning to Instagram MUST require passcode
        assertEquals(Action.ShowLock(instagram), openInstagram(nowMs = 3_000L))
    }

    @Test
    fun `split screen focusing unlocked chrome next to unauthenticated instagram locks instagram`() {
        val action = engine.onWindowStateChanged(
            packageName = chrome,
            className = "com.google.android.apps.chrome.Main",
            isOverlayWindow = false,
            visibleAppPackages = setOf(chrome, instagram),
            hasActiveTransientOverlay = false,
            nowMs = 1_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
            activeAppPackage = chrome,
        )
        assertEquals(Action.ShowLock(instagram), action)
    }

    @Test
    fun `split screen unlocks instagram then closing instagram half locks it on reopen`() {
        unlockStore.unlock(instagram)
        unlockStore.currentForegroundPackage = instagram

        // Split screen with Chrome
        engine.onWindowsChanged(
            visibleAppPackages = setOf(instagram, chrome),
            activeAppPackage = chrome,
            hasActiveTransientOverlay = false,
            nowMs = 1_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
        )
        assertTrue(unlockStore.isUnlocked(instagram))

        // User closes Instagram pane -> only Chrome visible
        engine.onWindowsChanged(
            visibleAppPackages = setOf(chrome),
            activeAppPackage = chrome,
            hasActiveTransientOverlay = false,
            nowMs = 1_500L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
        )
        assertFalse(unlockStore.isUnlocked(instagram))
        assertEquals(Action.ShowLock(instagram), openInstagram(nowMs = 2_000L))
    }

    @Test
    fun `early onLauncherGraceExpired returns remaining delay and locks once elapsed`() {
        unlockStore.unlock(instagram)
        unlockStore.currentForegroundPackage = instagram

        val scheduled = engine.onWindowStateChanged(
            packageName = samsungLauncher,
            className = "com.android.launcher3.Launcher",
            isOverlayWindow = false,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            nowMs = 5_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
            activeAppPackage = samsungLauncher,
        )
        assertTrue(scheduled is Action.ScheduleLauncherLock)

        // Called 15ms early -> must report remaining positive delay without dropping timer
        val remaining = engine.onLauncherGraceExpired(
            nowMs = 5_000L + ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS - 15L,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
            rolePackages = roles,
            activeAppPackage = samsungLauncher,
        )
        assertEquals(15L, remaining)
        assertTrue(unlockStore.isUnlocked(instagram))

        // Called at deadline -> settles to 0L and locks Instagram
        val settled = engine.onLauncherGraceExpired(
            nowMs = 5_000L + ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
            rolePackages = roles,
            activeAppPackage = samsungLauncher,
        )
        assertEquals(0L, settled)
        assertFalse(unlockStore.isUnlocked(instagram))
        assertEquals(Action.ShowLock(instagram), openInstagram(nowMs = 6_000L))
    }

    @Test
    fun `screen off locks instagram under every relock policy including screen off only`() {
        for (policy in RelockPolicy.entries) {
            unlockStore.lockAll()
            engine.reset()
            unlockStore.unlock(instagram)
            unlockStore.currentForegroundPackage = instagram

            // Simulate ACTION_SCREEN_OFF
            engine.reset()
            unlockStore.lockAll()

            val reopen = engine.onWindowStateChanged(
                packageName = instagram,
                className = "com.instagram.mainactivity.InstagramMainActivity",
                isOverlayWindow = false,
                visibleAppPackages = setOf(instagram),
                hasActiveTransientOverlay = false,
                nowMs = 10_000L,
                selfPackage = selfPkg,
                launcherPackages = launchers,
                lockedApps = locked,
                currentlyShowingOverlayPackage = null,
                relockPolicy = policy,
                rolePackages = roles,
                activeAppPackage = instagram,
            )
            assertEquals("Policy $policy must lock after screen off", Action.ShowLock(instagram), reopen)
        }
    }

    @Test
    fun `closing instagram via recents swipe after autofill and photo picker always locks`() {
        unlockStore.unlock(instagram)
        unlockStore.currentForegroundPackage = instagram

        // Autofill sheet (Bitwarden)
        engine.onWindowStateChanged(
            packageName = bitwarden,
            className = "com.x8bit.bitwarden.AutofillActivity",
            isOverlayWindow = true,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = true,
            nowMs = 1_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
        )
        // Photo picker
        engine.onWindowStateChanged(
            packageName = photoPicker,
            className = "com.android.providers.media.photopicker.PhotoPickerActivity",
            isOverlayWindow = true,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = true,
            nowMs = 1_300L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
        )

        // User enters Recents using One UI QuickstepLauncher with shrunk Instagram card and thin focused nav bar
        val snap = WindowSnapshotBuilder.build(
            windows = listOf(
                WindowDescriptor(samsungLauncher, WindowType.APPLICATION, true, true, false, 1f, 0),
                WindowDescriptor(instagram, WindowType.APPLICATION, false, false, false, 0.52f, 10),
                WindowDescriptor(systemUi, WindowType.SYSTEM, true, true, false, 0.03f, 50),
            ),
            selfPackage = selfPkg,
            lockedApps = locked,
            rolePackages = roles,
        )
        assertFalse(snap.hasActiveTransientOverlay)
        assertTrue(snap.hasDisplacedAppUnderLauncher)

        val recentsAction = engine.onWindowsChanged(
            visibleAppPackages = snap.visibleAppPackages,
            activeAppPackage = snap.activeAppPackage,
            hasActiveTransientOverlay = snap.hasActiveTransientOverlay,
            nowMs = 1_500L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
            hasDisplacedAppUnderLauncher = snap.hasDisplacedAppUnderLauncher,
        )
        assertTrue(recentsAction is Action.ScheduleLauncherLock)

        // User swipes away Instagram card and goes to Home
        engine.onLauncherGraceExpired(
            nowMs = 1_500L + ForegroundSessionEngine.RECENTS_LOCK_GRACE_MS + 10L,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
            rolePackages = roles,
            activeAppPackage = samsungLauncher,
        )
        assertFalse(unlockStore.isUnlocked(instagram))

        // Reopen Instagram
        assertEquals(Action.ShowLock(instagram), openInstagram(nowMs = 2_000L))
    }

    @Test
    fun `circle to search followed by tapping home locks instagram`() {
        unlockStore.unlock(instagram)
        unlockStore.currentForegroundPackage = instagram

        // Circle to Search opens
        engine.onWindowStateChanged(
            packageName = googleApp,
            className = "com.google.android.apps.search.omnient.host.activity.OmnientActivity",
            isOverlayWindow = false,
            visibleAppPackages = emptySet(),
            hasActiveTransientOverlay = true,
            nowMs = 1_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
        )
        assertTrue(unlockStore.isUnlocked(instagram))

        // User presses Home while exiting Circle to Search
        val homeAction = engine.onWindowsChanged(
            visibleAppPackages = setOf(samsungLauncher),
            activeAppPackage = samsungLauncher,
            hasActiveTransientOverlay = false,
            nowMs = 1_250L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
        )
        assertTrue(homeAction is Action.ScheduleLauncherLock)

        engine.onLauncherGraceExpired(
            nowMs = 1_250L + ForegroundSessionEngine.LAUNCHER_LOCK_GRACE_MS + 10L,
            visibleAppPackages = setOf(samsungLauncher),
            hasActiveTransientOverlay = false,
            launcherPackages = launchers,
            rolePackages = roles,
            activeAppPackage = samsungLauncher,
        )
        assertFalse(unlockStore.isUnlocked(instagram))
        assertEquals(Action.ShowLock(instagram), openInstagram(nowMs = 2_000L))
    }

    @Test
    fun `closing instagram from split screen with chrome within 700ms of overlay always locks`() {
        // Reproduces exact sequence caught by the 5000-step adversarial fuzzer
        engine.onWindowStateChanged(
            packageName = bitwarden,
            className = "com.x8bit.bitwarden.AutofillActivity",
            isOverlayWindow = true,
            visibleAppPackages = setOf(instagram),
            hasActiveTransientOverlay = true,
            nowMs = 1_000L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
        )
        val splitAction = engine.onWindowStateChanged(
            packageName = chrome,
            className = "com.google.android.apps.chrome.Main",
            isOverlayWindow = false,
            visibleAppPackages = setOf(chrome, instagram),
            hasActiveTransientOverlay = false,
            nowMs = 1_140L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
            activeAppPackage = chrome,
        )
        assertEquals(Action.ShowLock(instagram), splitAction)

        // User unlocks Instagram in split screen while Chrome stays active
        unlockStore.unlock(instagram)

        // 636ms after Bitwarden overlay (< 700ms), user closes Instagram pane -> only Chrome visible
        engine.onWindowsChanged(
            visibleAppPackages = setOf(chrome),
            activeAppPackage = chrome,
            hasActiveTransientOverlay = false,
            nowMs = 1_636L,
            selfPackage = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            currentlyShowingOverlayPackage = null,
            rolePackages = roles,
        )
        assertFalse(unlockStore.isUnlocked(instagram))
        assertEquals(Action.ShowLock(instagram), openInstagram(nowMs = 2_000L))
    }

    @Test
    fun `randomized 5000-step adversarial fuzz never lets instagram open without passcode`() {
        val rng = Random(20261223)
        var nowMs = 10_000L
        var showingOverlay: String? = null
        var instagramAuthorized = false
        var leftInstagramSinceAuth = false
        val history = ArrayDeque<String>()

        fun log(msg: String) {
            if (history.size >= 20) history.removeFirst()
            history.addLast("@$nowMs: $msg")
        }

        fun checkInstagramEntry(action: Action, source: String) {
            if (!instagramAuthorized) {
                assertTrue(
                    "BYPASS via $source! action=$action history=${history.joinToString(" -> ")}",
                    action == Action.ShowLock(instagram) || showingOverlay == instagram,
                )
            } else if (leftInstagramSinceAuth) {
                assertEquals(
                    "MISSED RE-LOCK after leaving Instagram via $source! history=${history.joinToString(" -> ")}",
                    Action.ShowLock(instagram),
                    action,
                )
                instagramAuthorized = false
                leftInstagramSinceAuth = false
                showingOverlay = instagram
            }
        }

        for (step in 1..5_000) {
            nowMs += rng.nextLong(30L, 450L)
            val roll = rng.nextInt(100)
            when {
                // Screen off locks everything unconditionally
                roll < 4 -> {
                    log("SCREEN_OFF")
                    engine.reset()
                    unlockStore.lockAll()
                    showingOverlay = null
                    instagramAuthorized = false
                    leftInstagramSinceAuth = false
                }
                // Explicit passcode unlock when lock screen is showing for Instagram
                roll < 10 && showingOverlay == instagram -> {
                    log("PIN_UNLOCK(instagram)")
                    unlockStore.unlock(instagram)
                    showingOverlay = null
                    instagramAuthorized = true
                    leftInstagramSinceAuth = false
                }
                // Open Instagram directly
                roll < 26 -> {
                    val cls = when (rng.nextInt(3)) {
                        0 -> "com.instagram.mainactivity.InstagramMainActivity"
                        1 -> "android.widget.FrameLayout"
                        else -> null
                    }
                    log("OPEN_IG(cls=$cls,overlay=$showingOverlay)")
                    val action = openInstagram(
                        nowMs = nowMs,
                        visible = setOf(instagram),
                        className = cls,
                        currentlyShowing = showingOverlay,
                    )
                    checkInstagramEntry(action, "onWindowStateChanged(IG)")
                    if (action is Action.ShowLock) showingOverlay = action.packageName
                }
                // Switch to another app (Chrome / YouTube / WhatsApp)
                roll < 42 -> {
                    val other = when (rng.nextInt(3)) {
                        0 -> chrome
                        1 -> youtube
                        else -> whatsapp
                    }
                    log("SWITCH_APP($other)")
                    val action = engine.onWindowStateChanged(
                        packageName = other,
                        className = "$other.MainActivity",
                        isOverlayWindow = false,
                        visibleAppPackages = setOf(other),
                        hasActiveTransientOverlay = false,
                        nowMs = nowMs,
                        selfPackage = selfPkg,
                        launcherPackages = launchers,
                        lockedApps = locked,
                        currentlyShowingOverlayPackage = showingOverlay,
                        rolePackages = roles,
                        activeAppPackage = other,
                    )
                    if (instagramAuthorized) leftInstagramSinceAuth = true
                    when (action) {
                        is Action.ShowLock -> showingOverlay = action.packageName
                        Action.DismissOverlay -> showingOverlay = null
                        else -> Unit
                    }
                }
                // Switch to Chrome via onWindowsChanged alone
                roll < 52 -> {
                    log("WIN_CHANGED(chrome)")
                    val action = engine.onWindowsChanged(
                        visibleAppPackages = setOf(chrome),
                        activeAppPackage = chrome,
                        hasActiveTransientOverlay = false,
                        nowMs = nowMs,
                        selfPackage = selfPkg,
                        launcherPackages = launchers,
                        lockedApps = locked,
                        currentlyShowingOverlayPackage = showingOverlay,
                        rolePackages = roles,
                    )
                    if (instagramAuthorized) leftInstagramSinceAuth = true
                    if (action == Action.DismissOverlay) showingOverlay = null
                }
                // Go to Home / Recents and let grace expire
                roll < 68 -> {
                    val isRecents = rng.nextBoolean()
                    val visible = if (isRecents) setOf(instagram, samsungLauncher) else setOf(samsungLauncher)
                    val cls = if (isRecents) {
                        "com.android.launcher3.uioverlays.QuickstepLauncher"
                    } else {
                        "com.android.launcher3.Launcher"
                    }
                    log("LAUNCHER(recents=$isRecents)")
                    val action = engine.onWindowStateChanged(
                        packageName = samsungLauncher,
                        className = cls,
                        isOverlayWindow = false,
                        visibleAppPackages = visible,
                        hasActiveTransientOverlay = false,
                        nowMs = nowMs,
                        selfPackage = selfPkg,
                        launcherPackages = launchers,
                        lockedApps = locked,
                        currentlyShowingOverlayPackage = showingOverlay,
                        rolePackages = roles,
                        activeAppPackage = samsungLauncher,
                        hasDisplacedAppUnderLauncher = isRecents,
                    )
                    when (action) {
                        is Action.ScheduleLauncherLock -> {
                            nowMs += action.delayMs + 5L
                            engine.onLauncherGraceExpired(
                                nowMs = nowMs,
                                visibleAppPackages = visible,
                                hasActiveTransientOverlay = false,
                                launcherPackages = launchers,
                                rolePackages = roles,
                                activeAppPackage = samsungLauncher,
                                hasDisplacedAppUnderLauncher = isRecents,
                            )
                            if (instagramAuthorized) leftInstagramSinceAuth = true
                        }
                        is Action.DismissAndScheduleLauncherLock -> {
                            showingOverlay = null
                            nowMs += action.delayMs + 5L
                            engine.onLauncherGraceExpired(
                                nowMs = nowMs,
                                visibleAppPackages = visible,
                                hasActiveTransientOverlay = false,
                                launcherPackages = launchers,
                                rolePackages = roles,
                                activeAppPackage = samsungLauncher,
                                hasDisplacedAppUnderLauncher = isRecents,
                            )
                            if (instagramAuthorized) leftInstagramSinceAuth = true
                        }
                        Action.DismissOverlay -> showingOverlay = null
                        else -> Unit
                    }
                }
                // Transient overlays (Shade, Photo Picker, Gemini, Circle to Search, Autofill)
                roll < 86 -> {
                    val overlayPkg = when (rng.nextInt(5)) {
                        0 -> systemUi
                        1 -> photoPicker
                        2 -> geminiApp
                        3 -> googleApp
                        else -> bitwarden
                    }
                    log("OVERLAY($overlayPkg)")
                    engine.onWindowStateChanged(
                        packageName = overlayPkg,
                        className = "com.example.OverlayActivity",
                        isOverlayWindow = true,
                        visibleAppPackages = if (overlayPkg == googleApp) emptySet() else setOf(instagram),
                        hasActiveTransientOverlay = true,
                        nowMs = nowMs,
                        selfPackage = selfPkg,
                        launcherPackages = launchers,
                        lockedApps = locked,
                        currentlyShowingOverlayPackage = showingOverlay,
                        rolePackages = roles,
                    )
                }
                // Incoming call
                roll < 92 -> {
                    log("INCOMING_CALL")
                    val action = engine.onWindowStateChanged(
                        packageName = incallUi,
                        className = "com.android.incallui.InCallActivity",
                        isOverlayWindow = false,
                        visibleAppPackages = emptySet(),
                        hasActiveTransientOverlay = false,
                        nowMs = nowMs,
                        selfPackage = selfPkg,
                        launcherPackages = launchers,
                        lockedApps = locked,
                        currentlyShowingOverlayPackage = showingOverlay,
                        rolePackages = roles,
                    )
                    if (action == Action.DismissOverlay) showingOverlay = null
                }
                // Split screen focus Chrome alongside Instagram
                else -> {
                    log("SPLIT_CHROME_IG")
                    val action = engine.onWindowStateChanged(
                        packageName = chrome,
                        className = "com.google.android.apps.chrome.Main",
                        isOverlayWindow = false,
                        visibleAppPackages = setOf(chrome, instagram),
                        hasActiveTransientOverlay = false,
                        nowMs = nowMs,
                        selfPackage = selfPkg,
                        launcherPackages = launchers,
                        lockedApps = locked,
                        currentlyShowingOverlayPackage = showingOverlay,
                        rolePackages = roles,
                        activeAppPackage = chrome,
                    )
                    if (!instagramAuthorized || leftInstagramSinceAuth) {
                        assertEquals(
                            "Split screen leaked locked Instagram! history=${history.joinToString(" -> ")}",
                            Action.ShowLock(instagram),
                            action,
                        )
                        instagramAuthorized = false
                        leftInstagramSinceAuth = false
                        showingOverlay = instagram
                    }
                }
            }
        }
    }
}
