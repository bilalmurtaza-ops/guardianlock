package com.guardianlock.app.service

import com.guardianlock.app.service.PackageClassifier.Classification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageClassifierTest {

    private val selfPkg = "com.guardianlock.app"
    private val launchers = setOf("com.sec.android.app.launcher", "com.google.android.apps.nexuslauncher")

    @Test
    fun `own package is classified as SELF`() {
        val result = PackageClassifier.classify(
            packageName = selfPkg,
            selfPackageName = selfPkg,
            launcherPackages = launchers,
            lockedApps = setOf(selfPkg)
        )
        assertEquals(Classification.SELF, result)
    }

    @Test
    fun `samsung launcher is classified as LAUNCHER`() {
        val result = PackageClassifier.classify(
            packageName = "com.sec.android.app.launcher",
            selfPackageName = selfPkg,
            launcherPackages = launchers,
            lockedApps = emptySet()
        )
        assertEquals(Classification.LAUNCHER, result)
    }

    @Test
    fun `circle to search and song search are TRANSIENT_OVERLAY when google app is not locked`() {
        val overlayPackages = listOf(
            "com.google.android.googlequicksearchbox",
            "com.google.android.apps.bard",
            "com.google.android.apps.search.assistant",
            "com.google.android.as",
            "com.google.android.musicsearch",
            "com.google.android.soundsearch"
        )
        for (pkg in overlayPackages) {
            assertEquals(
                "Expected TRANSIENT_OVERLAY for $pkg",
                Classification.TRANSIENT_OVERLAY,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = setOf("com.instagram.android")
                )
            )
        }
    }

    @Test
    fun `circle to search and song search stay TRANSIENT_OVERLAY even if google app is locked`() {
        val locked = setOf("com.google.android.googlequicksearchbox")
        val overlayClasses = listOf(
            "com.google.android.apps.search.omnient.OmniActivity",
            "com.google.android.apps.search.soundsearch.SoundSearchActivity",
            "com.google.android.search.musicsearch.MusicSearchActivity",
            "com.google.android.voiceinteraction.GsaVoiceInteractionService"
        )
        for (cls in overlayClasses) {
            assertEquals(
                "Expected TRANSIENT_OVERLAY for class $cls",
                Classification.TRANSIENT_OVERLAY,
                PackageClassifier.classify(
                    packageName = "com.google.android.googlequicksearchbox",
                    className = cls,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = locked
                )
            )
        }

        // Also transparent when window inspection shows an overlay window or underlying app visible
        assertEquals(
            Classification.TRANSIENT_OVERLAY,
            PackageClassifier.classify(
                packageName = "com.google.android.googlequicksearchbox",
                className = "com.google.android.googlequicksearchbox.SearchActivity",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = locked,
                isOverlayWindow = true
            )
        )
        assertEquals(
            Classification.TRANSIENT_OVERLAY,
            PackageClassifier.classify(
                packageName = "com.google.android.googlequicksearchbox",
                className = null,
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = locked,
                underlyingAppStillVisible = true
            )
        )
    }

    @Test
    fun `standalone locked google app launch is REGULAR_APP`() {
        val locked = setOf("com.google.android.googlequicksearchbox")
        val result = PackageClassifier.classify(
            packageName = "com.google.android.googlequicksearchbox",
            className = "com.google.android.googlequicksearchbox.SearchActivity",
            selfPackageName = selfPkg,
            launcherPackages = launchers,
            lockedApps = locked,
            isOverlayWindow = false,
            underlyingAppStillVisible = false
        )
        assertEquals(Classification.REGULAR_APP, result)
    }

    @Test
    fun `google user apps are REGULAR_APP and can be locked`() {
        val googleApps = listOf(
            "com.google.android.gm",
            "com.google.android.youtube",
            "com.google.android.apps.photos",
            "com.google.android.apps.messaging",
            "com.google.android.apps.docs"
        )
        for (pkg in googleApps) {
            assertEquals(
                "Expected REGULAR_APP for $pkg",
                Classification.REGULAR_APP,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = googleApps.toSet()
                )
            )
        }
    }

    @Test
    fun `android settings is REGULAR_APP so it can be locked`() {
        val result = PackageClassifier.classify(
            packageName = "com.android.settings",
            selfPackageName = selfPkg,
            launcherPackages = launchers,
            lockedApps = setOf("com.android.settings")
        )
        assertEquals(Classification.REGULAR_APP, result)
    }

    @Test
    fun `samsung one ui system and overlay packages are ignored cleanly`() {
        val systemPkgs = listOf(
            "com.android.systemui",
            "com.samsung.android.honeyboard",
            "com.samsung.android.permissioncontroller",
            "com.samsung.android.incallui",
            "android"
        )
        for (pkg in systemPkgs) {
            assertEquals(
                "Expected ALWAYS_IGNORE_SYSTEM for $pkg",
                Classification.ALWAYS_IGNORE_SYSTEM,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = emptySet()
                )
            )
        }

        val oneUiOverlays = listOf(
            "com.samsung.android.app.smartcapture",
            "com.samsung.android.app.cocktailbarservice",
            "com.samsung.android.game.gametools",
            "com.samsung.android.sidegesturepad"
        )
        for (pkg in oneUiOverlays) {
            assertEquals(
                "Expected TRANSIENT_OVERLAY for $pkg",
                Classification.TRANSIENT_OVERLAY,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = emptySet()
                )
            )
        }
    }

    @Test
    fun `android prefix does not falsely match unrelated packages starting with android`() {
        val result = PackageClassifier.classify(
            packageName = "android.fake.package",
            selfPackageName = selfPkg,
            launcherPackages = launchers,
            lockedApps = emptySet()
        )
        // "android." IS a system prefix; "androidx.something" should be REGULAR_APP
        assertEquals(Classification.ALWAYS_IGNORE_SYSTEM, result)
        assertEquals(
            Classification.REGULAR_APP,
            PackageClassifier.classify(
                packageName = "androidx.benchmark",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = emptySet()
            )
        )
    }

    @Test
    fun `modern android share sheet, aicore, lens, and google overlay host classes are handled`() {
        assertEquals(
            Classification.ALWAYS_IGNORE_SYSTEM,
            PackageClassifier.classify(
                packageName = "com.android.intentresolver",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = emptySet()
            )
        )

        for (pkg in listOf("com.google.android.aicore", "com.google.ar.lens", "com.google.android.apps.lens")) {
            assertEquals(
                Classification.TRANSIENT_OVERLAY,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = setOf("com.instagram.android")
                )
            )
        }

        val locked = setOf("com.google.android.googlequicksearchbox")
        assertTrue(
            PackageClassifier.isTransientOverlayPackage(
                packageName = "com.google.android.googlequicksearchbox",
                className = "com.google.android.apps.gsa.velour.dynamichosts.TransparentVelvetDynamicHostActivity",
                lockedApps = locked
            )
        )
        assertTrue(
            PackageClassifier.isTransientOverlayPackage(
                packageName = "com.google.android.googlequicksearchbox",
                className = "com.google.android.apps.search.omnient.host.activity.OmnientActivity",
                lockedApps = locked
            )
        )

        assertTrue(PackageClassifier.isGenericUiClassName("android.widget.FrameLayout"))
        assertTrue(PackageClassifier.isGenericUiClassName("android.app.Dialog"))
        assertFalse(PackageClassifier.isGenericUiClassName("com.google.android.apps.search.omnient.host.activity.OmnientActivity"))
    }
}
