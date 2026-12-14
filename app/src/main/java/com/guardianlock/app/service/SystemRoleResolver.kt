package com.guardianlock.app.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.autofill.AutofillManager
import android.view.inputmethod.InputMethodManager

/**
 * Resolves active OS roles (launchers, IMEs, voice assistants, autofill services,
 * and default dialer) without requiring privileged permissions or brittle OEM hardcoding.
 */
object SystemRoleResolver {

    private const val ANDROID_SYSTEM_PACKAGE = "android"
    private const val SECURE_VOICE_INTERACTION_SERVICE = "voice_interaction_service"
    private const val SECURE_ASSISTANT = "assistant"
    private const val SECURE_AUTOFILL_SERVICE = "autofill_service"

    fun resolve(context: Context): SystemRolePackages = SystemRolePackages(
        launchers = resolveLaunchers(context),
        imes = resolveImes(context),
        assistants = resolveAssistants(context),
        autofillServices = resolveAutofillServices(context),
        dialers = resolveDialers(context),
    )

    private fun resolveLaunchers(context: Context): Set<String> = try {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        context.packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNullTo(HashSet()) { resolveInfo ->
                resolveInfo.activityInfo?.packageName?.takeIf { it != ANDROID_SYSTEM_PACKAGE }
            }
    } catch (_: Throwable) {
        emptySet()
    }

    private fun resolveImes(context: Context): Set<String> = try {
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.enabledInputMethodList
            ?.mapNotNullTo(HashSet()) { it.packageName }
            .orEmpty()
    } catch (_: Throwable) {
        emptySet()
    }

    private fun resolveAssistants(context: Context): Set<String> {
        val result = HashSet<String>()
        val cr = context.contentResolver
        extractPackageFromComponent(safeSecureString(cr, SECURE_VOICE_INTERACTION_SERVICE))
            ?.let(result::add)
        extractPackageFromComponent(safeSecureString(cr, SECURE_ASSISTANT))
            ?.let(result::add)

        try {
            val resolved = context.packageManager.resolveActivity(
                Intent(Intent.ACTION_ASSIST),
                PackageManager.MATCH_DEFAULT_ONLY,
            )
            resolved?.activityInfo?.packageName
                ?.takeIf { it != ANDROID_SYSTEM_PACKAGE }
                ?.let(result::add)
        } catch (_: Throwable) {
        }
        return result
    }

    private fun resolveAutofillServices(context: Context): Set<String> {
        val result = HashSet<String>()
        extractPackageFromComponent(safeSecureString(context.contentResolver, SECURE_AUTOFILL_SERVICE))
            ?.let(result::add)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val afm = context.getSystemService(AutofillManager::class.java)
                afm?.autofillServiceComponentName
                    ?.packageName
                    ?.takeIf { it != ANDROID_SYSTEM_PACKAGE }
                    ?.let(result::add)
            } catch (_: Throwable) {
            }
        }
        return result
    }

    private fun resolveDialers(context: Context): Set<String> = try {
        val telecom = context.getSystemService(TelecomManager::class.java)
        val pkg = telecom?.defaultDialerPackage
        if (!pkg.isNullOrBlank() && pkg != ANDROID_SYSTEM_PACKAGE) setOf(pkg) else emptySet()
    } catch (_: Throwable) {
        emptySet()
    }

    private fun safeSecureString(
        contentResolver: android.content.ContentResolver,
        key: String,
    ): String? = try {
        Settings.Secure.getString(contentResolver, key)
    } catch (_: Throwable) {
        null
    }

    private fun extractPackageFromComponent(rawComponent: String?): String? {
        if (rawComponent.isNullOrBlank()) return null
        val pkg = ComponentName.unflattenFromString(rawComponent)?.packageName
            ?: rawComponent.substringBefore('/').takeIf { it.contains('.') }
        return pkg?.takeIf { it.isNotBlank() && it != ANDROID_SYSTEM_PACKAGE }
    }
}

/**
 * Thread-safe caching wrapper around [SystemRoleResolver] with a short TTL so user changes
 * to Default Assistant / Autofill / Dialer take effect quickly without per-eventBinder overhead.
 */
class CachedSystemRoleResolver(
    private val context: Context,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    companion object {
        const val DEFAULT_TTL_MS = 30_000L
    }

    private val lock = Any()

    @Volatile
    private var cached: SystemRolePackages? = null

    @Volatile
    private var lastResolvedElapsedMs = 0L

    fun get(nowElapsedMs: Long = SystemClock.elapsedRealtime()): SystemRolePackages {
        val current = cached
        if (current != null && (nowElapsedMs - lastResolvedElapsedMs) < ttlMs) {
            return current
        }
        return synchronized(lock) {
            val recheck = cached
            if (recheck != null && (nowElapsedMs - lastResolvedElapsedMs) < ttlMs) {
                recheck
            } else {
                SystemRoleResolver.resolve(context).also {
                    cached = it
                    lastResolvedElapsedMs = nowElapsedMs
                }
            }
        }
    }

    fun invalidate() {
        synchronized(lock) {
            lastResolvedElapsedMs = 0L
        }
    }
}
