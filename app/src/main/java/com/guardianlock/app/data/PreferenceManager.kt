package com.guardianlock.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.guardianlock.app.security.CryptoManager

class PreferenceManager(context: Context) {

    private val prefs: SharedPreferences = createEncryptedPrefs(context.applicationContext)

    companion object {
        private const val PREFS_NAME = "guardian_lock_prefs"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_PIN_ITERATIONS = "pin_iterations"
        private const val KEY_LOCKED_APPS = "locked_apps"
        private const val KEY_SETUP_COMPLETE = "setup_complete"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL = "lockout_until"
        private const val KEY_WINK_ANIMATION = "wink_animation_enabled"
        private const val KEY_HAPTIC_FEEDBACK = "haptic_feedback_enabled"

        // Iteration count implied by any PIN saved before KEY_PIN_ITERATIONS existed.
        // Never change this — it's how old installs keep verifying correctly.
        private const val LEGACY_PIN_ITERATIONS = 120_000

        // ── Process-wide caches ──────────────────────────────────────────
        // MainActivity/AppsFragment, LockAccessibilityService, LockScreenActivity,
        // PinSetupActivity, etc. each construct their own PreferenceManager, but
        // they all wrap the same underlying encrypted file. A *companion object*
        // cache is genuinely static — every instance in the process shares this
        // exact state — so a write from one instance is immediately visible to
        // all others without re-hitting (and re-decrypting) EncryptedSharedPreferences.
        // That's the property an instance-level cache can never have, which is why
        // one wasn't used before: getLockedApps() used to hit disk on every single
        // foreground-app change reported by the accessibility service.
        @Volatile private var lockedAppsCache: Set<String>? = null
        @Volatile private var failedAttemptsCache: Int? = null
        @Volatile private var lockoutUntilCache: Long? = null
        private val cacheLock = Any()

        private fun createEncryptedPrefs(context: Context): SharedPreferences {
            return try {
                buildEncryptedPrefs(context)
            } catch (e: Exception) {
                // If encrypted storage is corrupted, delete and recreate
                context.deleteSharedPreferences(PREFS_NAME)
                buildEncryptedPrefs(context)
            }
        }

        private fun buildEncryptedPrefs(context: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
    }

    var isSetupComplete: Boolean
        get() = prefs.getBoolean(KEY_SETUP_COMPLETE, false)
        set(value) = prefs.edit().putBoolean(KEY_SETUP_COMPLETE, value).apply()

    var isWinkAnimationEnabled: Boolean
        get() = prefs.getBoolean(KEY_WINK_ANIMATION, true)
        set(value) = prefs.edit().putBoolean(KEY_WINK_ANIMATION, value).apply()

    var isHapticFeedbackEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC_FEEDBACK, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTIC_FEEDBACK, value).apply()

    var failedAttempts: Int
        get() = failedAttemptsCache ?: prefs.getInt(KEY_FAILED_ATTEMPTS, 0).also { failedAttemptsCache = it }
        set(value) {
            failedAttemptsCache = value
            prefs.edit().putInt(KEY_FAILED_ATTEMPTS, value).apply()
        }

    var lockoutUntil: Long
        get() = lockoutUntilCache ?: prefs.getLong(KEY_LOCKOUT_UNTIL, 0L).also { lockoutUntilCache = it }
        set(value) {
            lockoutUntilCache = value
            prefs.edit().putLong(KEY_LOCKOUT_UNTIL, value).apply()
        }

    fun savePin(pin: String) {
        val salt = CryptoManager.generateSalt()
        val iterations = CryptoManager.DEFAULT_ITERATIONS
        val hash = CryptoManager.hashPin(pin, salt, iterations)

        prefs.edit()
            .putString(KEY_PIN_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
            .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putInt(KEY_PIN_ITERATIONS, iterations)
            .putBoolean(KEY_SETUP_COMPLETE, true)
            .apply()
    }

    fun verifyPin(pin: String): Boolean {
        val hashStr = prefs.getString(KEY_PIN_HASH, null) ?: return false
        val saltStr = prefs.getString(KEY_PIN_SALT, null) ?: return false
        // Missing key = a PIN saved before iterations were tracked explicitly.
        val iterations = prefs.getInt(KEY_PIN_ITERATIONS, LEGACY_PIN_ITERATIONS)

        val hash = Base64.decode(hashStr, Base64.NO_WRAP)
        val salt = Base64.decode(saltStr, Base64.NO_WRAP)

        return CryptoManager.verifyPin(pin, salt, hash, iterations)
    }

    fun getLockedApps(): Set<String> {
        lockedAppsCache?.let { return it }
        synchronized(cacheLock) {
            lockedAppsCache?.let { return it }
            val loaded = (prefs.getStringSet(KEY_LOCKED_APPS, emptySet()) ?: emptySet()).toSet()
            lockedAppsCache = loaded
            return loaded
        }
    }

    fun setLockedApps(apps: Set<String>) {
        val snapshot = apps.toSet() // immutable — safe to publish via the volatile cache as-is
        synchronized(cacheLock) { lockedAppsCache = snapshot }
        // Always pass a new HashSet to ensure SharedPreferences detects the change
        prefs.edit().putStringSet(KEY_LOCKED_APPS, HashSet(snapshot)).apply()
    }

    fun addLockedApp(packageName: String) {
        val apps = getLockedApps().toMutableSet()
        apps.add(packageName)
        setLockedApps(apps)
    }

    fun removeLockedApp(packageName: String) {
        val apps = getLockedApps().toMutableSet()
        apps.remove(packageName)
        setLockedApps(apps)
    }

    fun isAppLocked(packageName: String): Boolean {
        return getLockedApps().contains(packageName)
    }
}
