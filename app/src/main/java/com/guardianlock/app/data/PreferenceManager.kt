package com.guardianlock.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.guardianlock.app.security.CryptoManager

class PreferenceManager(context: Context) {

    private val prefs: SharedPreferences = createEncryptedPrefs(context.applicationContext)

    // NOTE: No in-memory cache for lockedApps. EncryptedSharedPreferences
    // listeners don't fire reliably across different instances (the accessibility
    // service creates its own PreferenceManager). Reading from prefs each time
    // is safe — the accessibility service's currentForegroundPackage guard
    // prevents repeated reads for the same app.

    companion object {
        private const val PREFS_NAME = "guardian_lock_prefs"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_PIN_SALT = "pin_salt"
        private const val KEY_LOCKED_APPS = "locked_apps"
        private const val KEY_SETUP_COMPLETE = "setup_complete"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL = "lockout_until"
        private const val KEY_WINK_ANIMATION = "wink_animation_enabled"
        private const val KEY_HAPTIC_FEEDBACK = "haptic_feedback_enabled"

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

    // In-memory cache for lockout state to avoid repeated encrypted storage reads
    private var cachedFailedAttempts: Int? = null
    private var cachedLockoutUntil: Long? = null

    var failedAttempts: Int
        get() = cachedFailedAttempts ?: prefs.getInt(KEY_FAILED_ATTEMPTS, 0).also { cachedFailedAttempts = it }
        set(value) {
            cachedFailedAttempts = value
            prefs.edit().putInt(KEY_FAILED_ATTEMPTS, value).apply()
        }

    var lockoutUntil: Long
        get() = cachedLockoutUntil ?: prefs.getLong(KEY_LOCKOUT_UNTIL, 0L).also { cachedLockoutUntil = it }
        set(value) {
            cachedLockoutUntil = value
            prefs.edit().putLong(KEY_LOCKOUT_UNTIL, value).apply()
        }

    fun savePin(pin: String) {
        val salt = CryptoManager.generateSalt()
        val hash = CryptoManager.hashPin(pin, salt)

        prefs.edit()
            .putString(KEY_PIN_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
            .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putBoolean(KEY_SETUP_COMPLETE, true)
            .apply()
    }

    fun verifyPin(pin: String): Boolean {
        val hashStr = prefs.getString(KEY_PIN_HASH, null) ?: return false
        val saltStr = prefs.getString(KEY_PIN_SALT, null) ?: return false

        val hash = Base64.decode(hashStr, Base64.NO_WRAP)
        val salt = Base64.decode(saltStr, Base64.NO_WRAP)

        return CryptoManager.verifyPin(pin, salt, hash)
    }

    fun getLockedApps(): Set<String> {
        return prefs.getStringSet(KEY_LOCKED_APPS, emptySet()) ?: emptySet()
    }

    fun setLockedApps(apps: Set<String>) {
        // Always pass a new HashSet to ensure SharedPreferences detects the change
        prefs.edit().putStringSet(KEY_LOCKED_APPS, HashSet(apps)).apply()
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
