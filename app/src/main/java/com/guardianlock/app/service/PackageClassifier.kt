package com.guardianlock.app.service

/**
 * Pure, Android-framework-free foreground package classifier.
 *
 * Centralizes how GuardianLock distinguishes real app switches from system UI,
 * dynamically enabled keyboards, multi-OEM edge/capture layers, and Google overlays
 * such as Circle to Search, Song Search, Lens, and Gemini — so both the runtime
 * services and pure-JVM unit tests share the exact same logic.
 */
object PackageClassifier {

    enum class Classification {
        /** GuardianLock itself — never self-triggers the app lock overlay. */
        SELF,

        /** Home screen / launcher — locks previously active apps after grace period. */
        LAUNCHER,

        /** Core system UI, enabled IMEs, permission/share sheets, and in-call overlays — always ignore. */
        ALWAYS_IGNORE_SYSTEM,

        /**
         * Transparent / ephemeral overlay (Circle to Search, Song Search, Gemini,
         * screenshot toolbar, edge panels). Treated as see-through so the underlying
         * unlocked app stays unlocked and isn't covered by a redundant lock screen.
         */
        TRANSIENT_OVERLAY,

        /** Genuine foreground app subject to lock policy. */
        REGULAR_APP,
    }

    private const val ANDROID_SYSTEM_PACKAGE = "android"

    private val alwaysIgnoreSystemPrefixes = listOf(
        "com.android.systemui",
        "com.android.intentresolver",
        "com.google.android.ext.services",
        "com.android.ext.services",
        "com.android.inputmethod.latin",
        "com.samsung.android.honeyboard",
        "com.samsung.android.inputmethod",
        "com.google.android.inputmethod",
        "com.touchtype.swiftkey",
        "com.microsoft.swiftkey",
        "com.swiftkey.swiftkeyconfigurator",
        "com.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.incallui",
        "com.samsung.android.incallui",
        "com.samsung.android.app.telephonyui",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.server.telecom",
        "com.android.vpndialogs",
        "com.google.android.gms",
    )

    private val googleOverlayPrefixes = listOf(
        "com.google.android.googlequicksearchbox",
        "com.google.android.apps.bard",
        "com.google.android.apps.search.assistant",
        "com.google.android.as",
        "com.google.android.as.oss",
        "com.google.android.musicsearch",
        "com.google.android.soundsearch",
        "com.google.android.apps.searchlite",
        "com.google.android.aicore",
        "com.google.ar.lens",
        "com.google.android.apps.lens",
        "com.google.android.tts",
    )

    private val googleOverlayClassHints = listOf(
        "omni",
        "omnient",
        "circletosearch",
        "vissearch",
        "soundsearch",
        "songsearch",
        "musicsearch",
        "music",
        "song",
        "sound",
        "hum",
        "voiceinteraction",
        "assistant",
        "searchoverlay",
        "lens",
        "recognition",
        "overlay",
        "opa",
        "robin",
        "nga",
        "transparentvelvet",
        "velour",
        "translate",
        "assist",
        "capture",
        "bottomsheet",
        "dialog",
    )

    private val transientOverlayPrefixes = listOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.google.android.apps.pixel.agent",
        "com.google.android.markup",
        "com.samsung.android.app.smartcapture",
        "com.samsung.android.capture",
        "com.samsung.android.app.clipboardedge",
        "com.samsung.android.game.gametools",
        "com.samsung.android.game.gos",
        "com.samsung.android.app.cocktailbarservice",
        "com.samsung.android.sidegesturepad",
        "com.samsung.android.app.spage",
        "com.samsung.android.smartsuggestions",
        "com.samsung.android.app.routines",
        "com.samsung.android.app.aodservice",
        "com.samsung.android.bixby.agent",
        "com.samsung.android.visionintelligence",
        "com.samsung.android.intellivoiceservice",
        "com.samsung.android.scs",
        "com.samsung.android.app.interpreter",
        "com.samsung.android.app.sharelive",
        "com.samsung.android.mdx.quickboard",
        "com.miui.screenshot",
        "com.oneplus.screenshot",
        "com.oplus.screenshot",
        "com.nothing.smartcenter",
        "com.nothing.glyph",
    )

    fun classify(
        packageName: String,
        className: String? = null,
        selfPackageName: String,
        launcherPackages: Set<String>,
        lockedApps: Set<String>,
        isOverlayWindow: Boolean = false,
        underlyingAppStillVisible: Boolean = false,
        imePackages: Set<String> = emptySet(),
    ): Classification {
        if (packageName == selfPackageName) return Classification.SELF
        if (packageName in launcherPackages) return Classification.LAUNCHER

        if (packageName == ANDROID_SYSTEM_PACKAGE ||
            packageName in imePackages ||
            matchesAnyPrefix(packageName, alwaysIgnoreSystemPrefixes)
        ) {
            return Classification.ALWAYS_IGNORE_SYSTEM
        }

        if (matchesAnyPrefix(packageName, googleOverlayPrefixes)) {
            if (packageName !in lockedApps) {
                return Classification.TRANSIENT_OVERLAY
            }
            return if (isGoogleOverlayContext(className, isOverlayWindow, underlyingAppStillVisible)) {
                Classification.TRANSIENT_OVERLAY
            } else {
                Classification.REGULAR_APP
            }
        }

        if (matchesAnyPrefix(packageName, transientOverlayPrefixes) && packageName !in lockedApps) {
            return Classification.TRANSIENT_OVERLAY
        }

        return Classification.REGULAR_APP
    }

    fun isTransientOverlayPackage(
        packageName: String,
        className: String?,
        lockedApps: Set<String>,
        isOverlayWindow: Boolean = false,
        underlyingAppStillVisible: Boolean = false,
    ): Boolean {
        if (matchesAnyPrefix(packageName, googleOverlayPrefixes)) {
            if (packageName !in lockedApps) return true
            return isGoogleOverlayContext(className, isOverlayWindow, underlyingAppStillVisible)
        }
        return matchesAnyPrefix(packageName, transientOverlayPrefixes) && packageName !in lockedApps
    }

    fun isAlwaysIgnoredSystemOrTransient(
        packageName: String,
        lockedApps: Set<String>,
        imePackages: Set<String> = emptySet(),
    ): Boolean {
        if (packageName == ANDROID_SYSTEM_PACKAGE || packageName in imePackages) return true
        if (matchesAnyPrefix(packageName, alwaysIgnoreSystemPrefixes)) return true
        if (matchesAnyPrefix(packageName, googleOverlayPrefixes) && packageName !in lockedApps) return true
        if (matchesAnyPrefix(packageName, transientOverlayPrefixes) && packageName !in lockedApps) return true
        return false
    }

    fun isGenericUiClassName(className: String?): Boolean {
        if (className.isNullOrBlank()) return true
        return className.startsWith("android.widget.") ||
            className.startsWith("android.view.") ||
            className.startsWith("android.app.Dialog") ||
            className.startsWith("androidx.")
    }

    private fun isGoogleOverlayContext(
        className: String?,
        isOverlayWindow: Boolean,
        underlyingAppStillVisible: Boolean,
    ): Boolean {
        if (isOverlayWindow || underlyingAppStillVisible) return true
        val lowerClass = className?.lowercase() ?: return false
        return googleOverlayClassHints.any { lowerClass.contains(it) }
    }

    private fun matchesAnyPrefix(packageName: String, prefixes: List<String>): Boolean {
        return prefixes.any { prefix ->
            packageName == prefix || packageName.startsWith("$prefix.")
        }
    }
}
