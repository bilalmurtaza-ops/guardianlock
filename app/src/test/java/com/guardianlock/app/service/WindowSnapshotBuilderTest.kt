package com.guardianlock.app.service

import com.guardianlock.app.service.WindowSnapshotBuilder.WindowDescriptor
import com.guardianlock.app.service.WindowSnapshotBuilder.WindowType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowSnapshotBuilderTest {

    private val selfPkg = "com.guardianlock.app"
    private val instagram = "com.instagram.android"
    private val chrome = "com.android.chrome"
    private val youtube = "com.google.android.youtube"
    private val googleApp = "com.google.android.googlequicksearchbox"
    private val systemUi = "com.android.systemui"
    private val samsungLauncher = "com.sec.android.app.launcher"
    private val roles = SystemRolePackages(
        launchers = setOf(samsungLauncher),
        imes = setOf("com.samsung.android.honeyboard"),
        assistants = setOf(googleApp, "com.google.android.apps.bard"),
        autofillServices = setOf("com.x8bit.bitwarden"),
        dialers = setOf("com.samsung.android.dialer"),
    )

    @Test
    fun `pip locked youtube window is excluded from visible apps and never triggers lock over chrome`() {
        val windows = listOf(
            WindowDescriptor(
                packageName = chrome,
                type = WindowType.APPLICATION,
                isActive = true,
                isFocused = true,
                isInPip = false,
                boundsAreaRatio = 1f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = youtube,
                type = WindowType.APPLICATION,
                isActive = false,
                isFocused = false,
                isInPip = true,
                boundsAreaRatio = 0.14f,
                layer = 20,
            ),
        )

        val snap = WindowSnapshotBuilder.build(
            windows = windows,
            selfPackage = selfPkg,
            lockedApps = setOf(youtube),
            rolePackages = roles,
        )

        assertEquals(setOf(chrome), snap.visibleAppPackages)
        assertEquals(chrome, snap.activeAppPackage)
        assertEquals(setOf(youtube), snap.pipAppPackages)
        assertFalse(snap.hasActiveTransientOverlay)
        assertFalse(snap.hasUrgentSystemYield)
    }

    @Test
    fun `passive status and navigation bars do not trigger hasActiveTransientOverlay`() {
        val windows = listOf(
            WindowDescriptor(
                packageName = instagram,
                type = WindowType.APPLICATION,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 1f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = systemUi,
                type = WindowType.SYSTEM,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 0.03f,
                layer = 50,
            ),
        )

        val snap = WindowSnapshotBuilder.build(
            windows = windows,
            selfPackage = selfPkg,
            lockedApps = setOf(instagram),
            rolePackages = roles,
        )

        assertEquals(setOf(instagram), snap.visibleAppPackages)
        assertEquals(instagram, snap.activeAppPackage)
        assertFalse(snap.hasActiveTransientOverlay)
    }

    @Test
    fun `active notification shade or direct reply marks hasActiveTransientOverlay`() {
        val windows = listOf(
            WindowDescriptor(
                packageName = instagram,
                type = WindowType.APPLICATION,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 1f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = systemUi,
                type = WindowType.SYSTEM,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 0.92f,
                layer = 60,
            ),
        )

        val snap = WindowSnapshotBuilder.build(
            windows = windows,
            selfPackage = selfPkg,
            lockedApps = setOf(instagram),
            rolePackages = roles,
        )

        assertTrue(snap.hasActiveTransientOverlay)
        assertEquals(setOf(systemUi), snap.overlayPackages)
        assertEquals(setOf(instagram), snap.visibleAppPackages)
    }

    @Test
    fun `unknown IME and split screen divider windows are always skipped`() {
        val windows = listOf(
            WindowDescriptor(
                packageName = instagram,
                type = WindowType.APPLICATION,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 0.48f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = chrome,
                type = WindowType.APPLICATION,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 0.48f,
                layer = 1,
            ),
            WindowDescriptor(
                packageName = "org.example.customkeyboard",
                type = WindowType.INPUT_METHOD,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 0.35f,
                layer = 40,
            ),
            WindowDescriptor(
                packageName = systemUi,
                type = WindowType.SPLIT_SCREEN_DIVIDER,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 0.01f,
                layer = 30,
            ),
        )

        val snap = WindowSnapshotBuilder.build(
            windows = windows,
            selfPackage = selfPkg,
            lockedApps = setOf(instagram),
            rolePackages = roles,
        )

        assertEquals(setOf(instagram, chrome), snap.visibleAppPackages)
        assertEquals(instagram, snap.activeAppPackage)
        assertFalse(snap.hasActiveTransientOverlay)
    }

    @Test
    fun `unlocked floating chat bubble or autofill sheet over app acts as transient overlay`() {
        val messengerBubble = "com.facebook.orca"
        val windows = listOf(
            WindowDescriptor(
                packageName = chrome,
                type = WindowType.APPLICATION,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 1f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = messengerBubble,
                type = WindowType.APPLICATION,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 0.45f,
                layer = 15,
            ),
        )

        val snap = WindowSnapshotBuilder.build(
            windows = windows,
            selfPackage = selfPkg,
            lockedApps = setOf(instagram),
            rolePackages = roles,
        )

        assertTrue(snap.hasActiveTransientOverlay)
        assertEquals(setOf(chrome), snap.visibleAppPackages)
        assertTrue(messengerBubble in snap.overlayPackages)
    }

    @Test
    fun `locked app in popup view or freeform stays in visibleAppPackages to prevent bypass`() {
        val windows = listOf(
            WindowDescriptor(
                packageName = chrome,
                type = WindowType.APPLICATION,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 1f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = instagram,
                type = WindowType.APPLICATION,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 0.40f,
                layer = 15,
            ),
        )

        val snap = WindowSnapshotBuilder.build(
            windows = windows,
            selfPackage = selfPkg,
            lockedApps = setOf(instagram),
            rolePackages = roles,
        )

        assertFalse(snap.hasActiveTransientOverlay)
        assertTrue(instagram in snap.visibleAppPackages)
        assertEquals(instagram, snap.activeAppPackage)
    }

    @Test
    fun `locked google app appearing as floating overlay sheet stays transient even with stale class`() {
        val windows = listOf(
            WindowDescriptor(
                packageName = instagram,
                type = WindowType.APPLICATION,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 1f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = googleApp,
                type = WindowType.APPLICATION,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 0.50f,
                layer = 20,
            ),
        )

        val snap = WindowSnapshotBuilder.build(
            windows = windows,
            selfPackage = selfPkg,
            lockedApps = setOf(instagram, googleApp),
            rolePackages = roles,
            lastActivityClassLookup = { "com.google.android.googlequicksearchbox.SearchActivity" },
        )

        assertTrue(snap.hasActiveTransientOverlay)
        assertTrue(googleApp in snap.overlayPackages)
        assertFalse(googleApp in snap.visibleAppPackages)
    }

    @Test
    fun `incoming call window sets hasUrgentSystemYield`() {
        val windows = listOf(
            WindowDescriptor(
                packageName = instagram,
                type = WindowType.APPLICATION,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 1f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = "com.samsung.android.incallui",
                type = WindowType.APPLICATION,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 1f,
                layer = 50,
            ),
        )

        val snap = WindowSnapshotBuilder.build(
            windows = windows,
            selfPackage = selfPkg,
            lockedApps = setOf(instagram),
            rolePackages = roles,
        )

        assertTrue(snap.hasUrgentSystemYield)
        assertEquals(setOf(instagram), snap.visibleAppPackages)
    }

    @Test
    fun `focused thin gesture navigation bar does not trigger hasActiveTransientOverlay`() {
        val windows = listOf(
            WindowDescriptor(
                packageName = instagram,
                type = WindowType.APPLICATION,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 1f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = samsungLauncher,
                type = WindowType.APPLICATION,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 1f,
                layer = 10,
            ),
            WindowDescriptor(
                packageName = systemUi,
                type = WindowType.SYSTEM,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 0.03f,
                layer = 50,
            ),
        )

        val snap = WindowSnapshotBuilder.build(
            windows = windows,
            selfPackage = selfPkg,
            lockedApps = setOf(instagram),
            rolePackages = roles,
        )

        assertFalse(snap.hasActiveTransientOverlay)
        assertEquals(samsungLauncher, snap.activeAppPackage)
    }

    @Test
    fun `shrunk unfocused app under active launcher marks displaced while active popup over launcher does not`() {
        val displacedWindows = listOf(
            WindowDescriptor(
                packageName = samsungLauncher,
                type = WindowType.APPLICATION,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 1f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = instagram,
                type = WindowType.APPLICATION,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 0.72f,
                layer = 10,
            ),
        )

        val displacedSnap = WindowSnapshotBuilder.build(
            windows = displacedWindows,
            selfPackage = selfPkg,
            lockedApps = setOf(instagram),
            rolePackages = roles,
        )

        assertTrue(displacedSnap.hasDisplacedAppUnderLauncher)
        assertEquals(samsungLauncher, displacedSnap.activeAppPackage)

        val activePopupWindows = listOf(
            WindowDescriptor(
                packageName = samsungLauncher,
                type = WindowType.APPLICATION,
                isActive = false,
                isFocused = false,
                boundsAreaRatio = 1f,
                layer = 0,
            ),
            WindowDescriptor(
                packageName = instagram,
                type = WindowType.APPLICATION,
                isActive = true,
                isFocused = true,
                boundsAreaRatio = 0.45f,
                layer = 15,
            ),
        )

        val popupSnap = WindowSnapshotBuilder.build(
            windows = activePopupWindows,
            selfPackage = selfPkg,
            lockedApps = setOf(instagram),
            rolePackages = roles,
        )

        assertFalse(popupSnap.hasDisplacedAppUnderLauncher)
        assertEquals(instagram, popupSnap.activeAppPackage)
    }
}
