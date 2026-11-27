package com.guardianlock.app.service

/**
 * Pure, Android-framework-free foreground package classifier.
 *
 * Centralizes how GuardianLock distinguishes real app switches from system UI,
 * keyboards, Samsung One UI edge/capture layers, and Google overlays such as
 * Circle to Search, Song Search, Lens, and Gemini — so both the runtime
 * AccessibilityService and pure-JVM unit tests share the exact same logic.
 */
object PackageClassifier {

    enum class Classification {
        /** GuardianLock itself — never self-triggers the app lock overlay. */
        SELF,

        /** Home screen / launcher — locks any previously active app and resets tracking. */
        LAUNCHER,

        /** Core system UI, keyboards, permission sheets, and in-call overlays — always ignore. */
        ALWAYS_IGNORE_SYSTEM,

        /**
         * Transparent / ephemeral overlay (Circle to Search, Song Search, Gemini,
         * screenshot toolbar, edge panels). Treated as see-through so the underlying
         * unlocked app stays unlocked and isn't covered by a redundant lock screen.
         */
        TRANSIENT_OVERLAY,

        /** Genuine foreground app subject to lock policy. */
        REGULAR_APP
    }

    private val alwaysIgnoreSystemPrefixes = listOf(
        "com.android.systemui",
        "com.samsung.android.honeyboard",
        "com.samsung.android.inputmethod",
        "com.google.android.inputmethod",
        "com.touchtype.swiftkey",
        "com.microsoft.swiftkey",
        "com.swiftkey.swiftkeyconfigurator",
        "com.samsung.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.samsung.android.incallui",
        "com.samsung.android.app.telephonyui",
        "com.android.server.telecom",
        "com.google.android.gms",
        "android"
    )

    private val googleOverlayPrefixes = listOf(
        "com.google.android.googlequicksearchbox",   // Circle to Search, Song Search, Assistant, Lens
        "com.google.android.apps.bard",              // Google Gemini overlay
        "com.google.android.apps.search.assistant",  // Standalone Google Assistant
        "com.google.android.as",                     // Android System Intelligence / Now Playing
        "com.google.android.as.oss",                 // Private Compute Services
        "com.google.android.musicsearch",            // Song / Hum to Search
        "com.google.android.soundsearch",            // Sound Search
        "com.google.android.apps.searchlite"         // Google Go / Search Lite
    )

    private val googleOverlayClassHints = listOf(
        "omni",
        "circletosearch",
        "vissearch",
        "soundsearch",
        "songsearch",
        "musicsearch",
        "hum",
        "voiceinteraction",
        "assistant",
        "searchoverlay",
        "lens",
        "recognition",
        "overlay"
    )

    private val transientOverlayPrefixes = listOf(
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
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller"
    )

    fun classify(
        packageName: String,
        className: String? = null,
        selfPackageName: String,
        launcherPackages: Set<String>,
        lockedApps: Set<String>,
        isOverlayWindow: Boolean = false,
        underlyingAppStillVisible: Boolean = false
    ): Classification {
        if (packageName == selfPackageName) return Classification.SELF
        if (packageName in launcherPackages) return Classification.LAUNCHER

        if (matchesAnyPrefix(packageName, alwaysIgnoreSystemPrefixes)) {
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

    fun isAlwaysIgnoredSystemOrTransient(
        packageName: String,
        lockedApps: Set<String>
    ): Boolean {
        if (matchesAnyPrefix(packageName, alwaysIgnoreSystemPrefixes)) return true
        if (matchesAnyPrefix(packageName, googleOverlayPrefixes) && packageName !in lockedApps) return true
        if (matchesAnyPrefix(packageName, transientOverlayPrefixes) && packageName !in lockedApps) return true
        return false
    }

    private fun isGoogleOverlayContext(
        className: String?,
        isOverlayWindow: Boolean,
        underlyingAppStillVisible: Boolean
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
