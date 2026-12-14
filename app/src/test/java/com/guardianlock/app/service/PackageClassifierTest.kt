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
            lockedApps = setOf(selfPkg),
        )
        assertEquals(Classification.SELF, result)
    }

    @Test
    fun `samsung launcher is classified as LAUNCHER`() {
        val result = PackageClassifier.classify(
            packageName = "com.sec.android.app.launcher",
            selfPackageName = selfPkg,
            launcherPackages = launchers,
            lockedApps = emptySet(),
        )
        assertEquals(Classification.LAUNCHER, result)
    }

    @Test
    fun `dynamically resolved IME packages are ALWAYS_IGNORE_SYSTEM`() {
        val dynamicImes = setOf("org.dslul.openboard.inputmethod.latin")
        val result = PackageClassifier.classify(
            packageName = "org.dslul.openboard.inputmethod.latin",
            selfPackageName = selfPkg,
            launcherPackages = launchers,
            lockedApps = emptySet(),
            imePackages = dynamicImes,
        )
        assertEquals(Classification.ALWAYS_IGNORE_SYSTEM, result)
    }

    @Test
    fun `circle to search and song search are TRANSIENT_OVERLAY when google app is not locked`() {
        val overlayPackages = listOf(
            "com.google.android.googlequicksearchbox",
            "com.google.android.apps.bard",
            "com.google.android.apps.search.assistant",
            "com.google.android.as",
            "com.google.android.musicsearch",
            "com.google.android.soundsearch",
        )
        for (pkg in overlayPackages) {
            assertEquals(
                "Expected TRANSIENT_OVERLAY for $pkg",
                Classification.TRANSIENT_OVERLAY,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = setOf("com.instagram.android"),
                ),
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
            "com.google.android.voiceinteraction.GsaVoiceInteractionService",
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
                    lockedApps = locked,
                ),
            )
        }

        assertEquals(
            Classification.TRANSIENT_OVERLAY,
            PackageClassifier.classify(
                packageName = "com.google.android.googlequicksearchbox",
                className = "com.google.android.googlequicksearchbox.SearchActivity",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = locked,
                isOverlayWindow = true,
            ),
        )
        assertEquals(
            Classification.TRANSIENT_OVERLAY,
            PackageClassifier.classify(
                packageName = "com.google.android.googlequicksearchbox",
                className = null,
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = locked,
                underlyingAppStillVisible = true,
            ),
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
            underlyingAppStillVisible = false,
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
            "com.google.android.apps.docs",
        )
        for (pkg in googleApps) {
            assertEquals(
                "Expected REGULAR_APP for $pkg",
                Classification.REGULAR_APP,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = googleApps.toSet(),
                ),
            )
        }
    }

    @Test
    fun `android settings is REGULAR_APP so it can be locked`() {
        val result = PackageClassifier.classify(
            packageName = "com.android.settings",
            selfPackageName = selfPkg,
            launcherPackages = launchers,
            lockedApps = setOf("com.android.settings"),
        )
        assertEquals(Classification.REGULAR_APP, result)
    }

    @Test
    fun `multi-oem system and overlay packages are handled cleanly`() {
        val systemPkgs = listOf(
            "com.android.systemui",
            "com.samsung.android.honeyboard",
            "com.samsung.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.credentialmanager",
            "com.samsung.android.biometrics.app.setting",
            "com.samsung.android.app.soundassistant",
            "android",
        )
        for (pkg in systemPkgs) {
            assertEquals(
                "Expected ALWAYS_IGNORE_SYSTEM for $pkg",
                Classification.ALWAYS_IGNORE_SYSTEM,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = emptySet(),
                ),
            )
        }

        val urgentPkgs = listOf(
            "com.samsung.android.incallui",
            "com.android.incallui",
            "com.samsung.android.app.telephonyui",
            "com.android.server.telecom",
            "com.android.emergency",
        )
        for (pkg in urgentPkgs) {
            assertEquals(
                "Expected URGENT_SYSTEM_YIELD for $pkg",
                Classification.URGENT_SYSTEM_YIELD,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = setOf(pkg),
                ),
            )
        }

        val oemOverlays = listOf(
            "com.samsung.android.app.smartcapture",
            "com.samsung.android.app.cocktailbarservice",
            "com.samsung.android.game.gametools",
            "com.samsung.android.sidegesturepad",
            "com.android.packageinstaller",
            "com.google.android.apps.pixel.agent",
            "com.miui.screenshot",
            "com.oneplus.screenshot",
            "com.nothing.smartcenter",
        )
        for (pkg in oemOverlays) {
            assertEquals(
                "Expected TRANSIENT_OVERLAY for $pkg",
                Classification.TRANSIENT_OVERLAY,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = emptySet(),
                ),
            )
        }
    }

    @Test
    fun `android exact match does not ignore third-party packages starting with android`() {
        assertEquals(
            Classification.ALWAYS_IGNORE_SYSTEM,
            PackageClassifier.classify(
                packageName = "android",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = emptySet(),
            ),
        )
        assertEquals(
            Classification.REGULAR_APP,
            PackageClassifier.classify(
                packageName = "android.fake.package",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = emptySet(),
            ),
        )
        assertEquals(
            Classification.REGULAR_APP,
            PackageClassifier.classify(
                packageName = "androidx.benchmark",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = emptySet(),
            ),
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
                lockedApps = emptySet(),
            ),
        )

        for (pkg in listOf("com.google.android.aicore", "com.google.ar.lens", "com.google.android.apps.lens")) {
            assertEquals(
                Classification.TRANSIENT_OVERLAY,
                PackageClassifier.classify(
                    packageName = pkg,
                    selfPackageName = selfPkg,
                    launcherPackages = launchers,
                    lockedApps = setOf("com.instagram.android"),
                ),
            )
        }

        val locked = setOf("com.google.android.googlequicksearchbox")
        assertTrue(
            PackageClassifier.isTransientOverlayPackage(
                packageName = "com.google.android.googlequicksearchbox",
                className = "com.google.android.apps.gsa.velour.dynamichosts.TransparentVelvetDynamicHostActivity",
                lockedApps = locked,
            ),
        )
        assertTrue(
            PackageClassifier.isTransientOverlayPackage(
                packageName = "com.google.android.googlequicksearchbox",
                className = "com.google.android.apps.search.omnient.host.activity.OmnientActivity",
                lockedApps = locked,
            ),
        )

        assertTrue(PackageClassifier.isGenericUiClassName("android.widget.FrameLayout"))
        assertTrue(PackageClassifier.isGenericUiClassName("android.app.Dialog"))
        assertFalse(PackageClassifier.isGenericUiClassName("com.google.android.apps.search.omnient.host.activity.OmnientActivity"))
    }

    @Test
    fun `dynamic assistant, autofill, dialer, and recents roles classify accurately`() {
        val customAssistant = "ai.perplexity.app.android"
        val bitwarden = "com.x8bit.bitwarden"
        val googleDialer = "com.google.android.dialer"
        val roles = SystemRolePackages(
            launchers = launchers,
            imes = setOf("com.google.android.inputmethod.latin"),
            assistants = setOf(customAssistant),
            autofillServices = setOf(bitwarden),
            dialers = setOf(googleDialer),
        )

        // Unlocked dynamic assistant acts as transient overlay
        assertEquals(
            Classification.TRANSIENT_OVERLAY,
            PackageClassifier.classify(
                packageName = customAssistant,
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = emptySet(),
                rolePackages = roles,
            ),
        )

        // Locked Bitwarden autofill inline overlay stays transient, while direct vault launch locks
        assertEquals(
            Classification.TRANSIENT_OVERLAY,
            PackageClassifier.classify(
                packageName = bitwarden,
                className = "com.x8bit.bitwarden.AutofillActivity",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = setOf(bitwarden),
                rolePackages = roles,
            ),
        )
        assertEquals(
            Classification.REGULAR_APP,
            PackageClassifier.classify(
                packageName = bitwarden,
                className = "com.x8bit.bitwarden.MainActivity",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = setOf(bitwarden),
                rolePackages = roles,
            ),
        )

        // Locked Google Dialer prompts on call log launch, but yields immediately on incoming call
        assertEquals(
            Classification.REGULAR_APP,
            PackageClassifier.classify(
                packageName = googleDialer,
                className = "com.android.dialer.main.impl.MainActivity",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = setOf(googleDialer),
                rolePackages = roles,
            ),
        )
        assertEquals(
            Classification.URGENT_SYSTEM_YIELD,
            PackageClassifier.classify(
                packageName = googleDialer,
                className = "com.android.incallui.InCallActivity",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = setOf(googleDialer),
                rolePackages = roles,
            ),
        )

        // Gemini classes and One UI/Pixel pickers + Recents classes
        assertEquals(
            Classification.TRANSIENT_OVERLAY,
            PackageClassifier.classify(
                packageName = "com.google.android.googlequicksearchbox",
                className = "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.RobinActivity",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = setOf("com.google.android.googlequicksearchbox"),
                rolePackages = roles,
            ),
        )
        assertTrue(PackageClassifier.isRecentsClass("com.sec.android.app.launcher.recents.RecentsActivity"))
        assertTrue(PackageClassifier.isRecentsClass("com.google.android.apps.nexuslauncher.OverviewActivity"))
        assertFalse(PackageClassifier.isRecentsClass("com.android.launcher3.uioverlays.QuickstepLauncher"))
    }

    @Test
    fun `prefix matching distinguishes subpackages from lookalike package names`() {
        assertEquals(
            Classification.ALWAYS_IGNORE_SYSTEM,
            PackageClassifier.classify(
                packageName = "com.google.android.gms.auth",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = emptySet(),
            ),
        )
        assertEquals(
            Classification.REGULAR_APP,
            PackageClassifier.classify(
                packageName = "com.google.android.gmsfake",
                selfPackageName = selfPkg,
                launcherPackages = launchers,
                lockedApps = emptySet(),
            ),
        )
    }
}
