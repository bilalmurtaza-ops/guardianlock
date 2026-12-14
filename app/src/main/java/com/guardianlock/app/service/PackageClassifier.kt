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

        /**
         * Incoming call UI, telecom, emergency dialer, or ringing alarm alert.
         * Must immediately yield any active lock overlay without unlocking the app underneath.
         */
        URGENT_SYSTEM_YIELD,

        /** Core system UI, enabled IMEs, permission/share/credential sheets — always ignore. */
        ALWAYS_IGNORE_SYSTEM,

        /**
         * Transparent / ephemeral overlay (Circle to Search, Song Search, Gemini,
         * Lens, Autofill sheets, screenshot toolbar, edge panels). Treated as see-through
         * so the underlying unlocked app stays unlocked and isn't covered by a redundant lock screen.
         */
        TRANSIENT_OVERLAY,

        /** Genuine foreground app subject to lock policy. */
        REGULAR_APP,
    }

    private const val ANDROID_SYSTEM_PACKAGE = "android"

    private val urgentSystemYieldPrefixes = listOf(
        "com.android.incallui",
        "com.samsung.android.incallui",
        "com.samsung.android.app.telephonyui",
        "com.android.server.telecom",
        "com.android.emergency",
        "com.google.android.apps.safetyhub",
    )

    private val dialerOrClockAlertPrefixes = listOf(
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.samsung.android.app.clockpackage",
        "com.google.android.deskclock",
        "com.android.deskclock",
    )

    private val urgentClassHints = listOf(
        "incall",
        "callactivity",
        "answer",
        "emergency",
        "alarmalert",
        "alarmactivity",
        "alarmdismiss",
        "ringing",
    )

    private val recentsClassHints = listOf(
        "recents",
        "overview",
        "taskswitcher",
    )

    private val alwaysIgnoreSystemPrefixes = listOf(
        "com.android.systemui",
        "com.android.intentresolver",
        "com.android.credentialmanager",
        "com.samsung.android.biometrics.app.setting",
        "com.samsung.android.app.soundassistant",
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
        "visualsearch",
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
        "gemini",
        "maestro",
        "live",
        "bard",
        "nga",
        "transparentvelvet",
        "velour",
        "translate",
        "assist",
        "screenctx",
        "photopicker",
        "capture",
        "bottomsheet",
        "sheet",
        "dialog",
    )

    private val autofillClassHints = listOf(
        "autofill",
        "credential",
        "passkey",
        "saveactivity",
        "filldialog",
        "bottomsheet",
        "picker",
        "chooser",
        "share",
        "dialog",
        "overlay",
    )

    private val transientOverlayPrefixes = listOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.android.providers.media.module",
        "com.google.android.providers.media.module",
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.google.android.apps.pixel.agent",
        "com.google.android.markup",
        "com.samsung.android.samsungpassautofill",
        "com.samsung.android.samsungpass",
        "com.samsung.android.app.smartcapture",
        "com.samsung.android.capture",
        "com.samsung.android.app.screenrecorder",
        "com.samsung.android.app.clipboardedge",
        "com.samsung.android.game.gametools",
        "com.samsung.android.game.gos",
        "com.samsung.android.app.cocktailbarservice",
        "com.samsung.android.sidegesturepad",
        "com.samsung.android.app.spage",
        "com.samsung.android.smartsuggestions",
        "com.samsung.android.app.galaxyfinder",
        "com.samsung.android.app.routines",
        "com.samsung.android.app.aodservice",
        "com.samsung.android.dynamiclock",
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
        rolePackages: SystemRolePackages = SystemRolePackages.EMPTY,
    ): Classification {
        if (packageName == selfPackageName) return Classification.SELF

        val allLaunchers = mergeSets(launcherPackages, rolePackages.launchers)
        if (packageName in allLaunchers) return Classification.LAUNCHER

        if (isUrgentSystemYield(packageName, className, isOverlayWindow, rolePackages)) {
            return Classification.URGENT_SYSTEM_YIELD
        }

        val allImes = mergeSets(imePackages, rolePackages.imes)
        if (packageName == ANDROID_SYSTEM_PACKAGE ||
            packageName in allImes ||
            matchesAnyPrefix(packageName, alwaysIgnoreSystemPrefixes)
        ) {
            return Classification.ALWAYS_IGNORE_SYSTEM
        }

        if (matchesAnyPrefix(packageName, googleOverlayPrefixes) ||
            packageName in rolePackages.assistants
        ) {
            if (packageName !in lockedApps) {
                return Classification.TRANSIENT_OVERLAY
            }
            return if (isOverlayContext(className, isOverlayWindow, underlyingAppStillVisible, googleOverlayClassHints)) {
                Classification.TRANSIENT_OVERLAY
            } else {
                Classification.REGULAR_APP
            }
        }

        if (packageName in rolePackages.autofillServices) {
            if (packageName !in lockedApps) {
                return Classification.TRANSIENT_OVERLAY
            }
            return if (isOverlayContext(className, isOverlayWindow, underlyingAppStillVisible, autofillClassHints)) {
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
        rolePackages: SystemRolePackages = SystemRolePackages.EMPTY,
    ): Boolean {
        if (matchesAnyPrefix(packageName, googleOverlayPrefixes) ||
            packageName in rolePackages.assistants
        ) {
            if (packageName !in lockedApps) return true
            return isOverlayContext(className, isOverlayWindow, underlyingAppStillVisible, googleOverlayClassHints)
        }
        if (packageName in rolePackages.autofillServices) {
            if (packageName !in lockedApps) return true
            return isOverlayContext(className, isOverlayWindow, underlyingAppStillVisible, autofillClassHints)
        }
        return matchesAnyPrefix(packageName, transientOverlayPrefixes) && packageName !in lockedApps
    }

    fun isAlwaysIgnoredSystemOrTransient(
        packageName: String,
        lockedApps: Set<String>,
        imePackages: Set<String> = emptySet(),
        rolePackages: SystemRolePackages = SystemRolePackages.EMPTY,
    ): Boolean {
        val allImes = mergeSets(imePackages, rolePackages.imes)
        if (packageName == ANDROID_SYSTEM_PACKAGE || packageName in allImes) return true
        if (matchesAnyPrefix(packageName, urgentSystemYieldPrefixes)) return true
        if (matchesAnyPrefix(packageName, alwaysIgnoreSystemPrefixes)) return true
        if (matchesAnyPrefix(packageName, googleOverlayPrefixes) && packageName !in lockedApps) return true
        if (packageName in rolePackages.assistants && packageName !in lockedApps) return true
        if (packageName in rolePackages.autofillServices && packageName !in lockedApps) return true
        if (matchesAnyPrefix(packageName, transientOverlayPrefixes) && packageName !in lockedApps) return true
        return false
    }

    fun isUrgentSystemYield(
        packageName: String,
        className: String? = null,
        isOverlayWindow: Boolean = false,
        rolePackages: SystemRolePackages = SystemRolePackages.EMPTY,
    ): Boolean {
        if (matchesAnyPrefix(packageName, urgentSystemYieldPrefixes)) return true
        val isDialer = packageName in rolePackages.dialers ||
            matchesAnyPrefix(packageName, dialerOrClockAlertPrefixes)
        if (!isDialer) return false
        if (packageName in rolePackages.dialers && isOverlayWindow) return true
        val lowerClass = className?.lowercase() ?: return false
        return urgentClassHints.any { lowerClass.contains(it) }
    }

    fun isRecentsClass(className: String?): Boolean {
        if (className.isNullOrBlank() || isGenericUiClassName(className)) return false
        val lower = className.lowercase()
        return recentsClassHints.any { lower.contains(it) }
    }

    fun isDualModeOverlayHost(
        packageName: String,
        rolePackages: SystemRolePackages = SystemRolePackages.EMPTY,
    ): Boolean =
        matchesAnyPrefix(packageName, googleOverlayPrefixes) ||
            packageName in rolePackages.assistants ||
            packageName in rolePackages.autofillServices ||
            packageName in rolePackages.dialers ||
            matchesAnyPrefix(packageName, dialerOrClockAlertPrefixes)

    fun isGenericUiClassName(className: String?): Boolean {
        if (className.isNullOrBlank()) return true
        return className.startsWith("android.widget.") ||
            className.startsWith("android.view.") ||
            className.startsWith("android.app.Dialog") ||
            className.startsWith("androidx.")
    }

    private fun isOverlayContext(
        className: String?,
        isOverlayWindow: Boolean,
        underlyingAppStillVisible: Boolean,
        hints: List<String>,
    ): Boolean {
        if (isOverlayWindow || underlyingAppStillVisible) return true
        val lowerClass = className?.lowercase() ?: return false
        return hints.any { lowerClass.contains(it) }
    }

    private fun mergeSets(primary: Set<String>, secondary: Set<String>): Set<String> = when {
        secondary.isEmpty() -> primary
        primary.isEmpty() -> secondary
        else -> primary + secondary
    }

    private fun matchesAnyPrefix(packageName: String, prefixes: List<String>): Boolean =
        prefixes.any { prefix ->
            packageName == prefix || packageName.startsWith("$prefix.")
        }
}
