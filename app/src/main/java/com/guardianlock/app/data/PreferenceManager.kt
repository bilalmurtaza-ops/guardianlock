package com.guardianlock.app.data

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.guardianlock.app.security.CryptoManager
import java.security.GeneralSecurityException

class PreferenceManager private constructor(context: Context) {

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

        @Volatile
        private var instance: PreferenceManager? = null

        fun getInstance(context: Context): PreferenceManager {
            return instance ?: synchronized(this) {
                instance ?: PreferenceManager(context.applicationContext).also { instance = it }
            }
        }

        // ── Process-wide RAM caches ──────────────────────────────────────
        @Volatile private var lockedAppsCache: Set<String>? = null
        @Volatile private var setupCompleteCache: Boolean? = null
        @Volatile private var winkAnimationCache: Boolean? = null
        @Volatile private var hapticFeedbackCache: Boolean? = null
        @Volatile private var failedAttemptsCache: Int? = null
        @Volatile private var lockoutUntilCache: Long? = null
        @Volatile private var pinHashCache: ByteArray? = null
        @Volatile private var pinSaltCache: ByteArray? = null
        @Volatile private var pinIterationsCache: Int? = null
        private val cacheLock = Any()

        @Suppress("DEPRECATION")
        private fun createEncryptedPrefs(context: Context): SharedPreferences {
            return try {
                buildEncryptedPrefs(context)
            } catch (firstError: Exception) {
                // Retry once for transient Android Keystore Binder hiccups before assuming corruption.
                try {
                    buildEncryptedPrefs(context)
                } catch (secondError: Exception) {
                    val userManager = context.getSystemService(UserManager::class.java)
                    val isUserUnlocked = userManager?.isUserUnlocked ?: true
                    if (isUserUnlocked && isCryptoCorruption(secondError)) {
                        context.deleteSharedPreferences(PREFS_NAME)
                        buildEncryptedPrefs(context)
                    } else {
                        throw secondError
                    }
                }
            }
        }

        private fun isCryptoCorruption(t: Throwable?): Boolean {
            var current = t
            while (current != null) {
                if (current is GeneralSecurityException) return true
                val name = current.javaClass.name
                if (name.contains("InvalidProtocolBufferException") ||
                    name.contains("KeyStoreException") ||
                    name.contains("AEADBadTagException")
                ) {
                    return true
                }
                current = current.cause
            }
            return false
        }

        @Suppress("DEPRECATION")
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

    /**
     * Hydrates all in-memory caches off the main thread so subsequent PIN checks
     * and foreground-package classifications incur zero disk or crypto I/O.
     */
    fun prewarm() {
        isSetupComplete
        isWinkAnimationEnabled
        isHapticFeedbackEnabled
        failedAttempts
        lockoutUntil
        getLockedApps()
        loadPinMaterial()
    }

    var isSetupComplete: Boolean
        get() = setupCompleteCache ?: prefs.getBoolean(KEY_SETUP_COMPLETE, false).also {
            setupCompleteCache = it
        }
        set(value) {
            setupCompleteCache = value
            prefs.edit().putBoolean(KEY_SETUP_COMPLETE, value).apply()
        }

    var isWinkAnimationEnabled: Boolean
        get() = winkAnimationCache ?: prefs.getBoolean(KEY_WINK_ANIMATION, true).also {
            winkAnimationCache = it
        }
        set(value) {
            winkAnimationCache = value
            prefs.edit().putBoolean(KEY_WINK_ANIMATION, value).apply()
        }

    var isHapticFeedbackEnabled: Boolean
        get() = hapticFeedbackCache ?: prefs.getBoolean(KEY_HAPTIC_FEEDBACK, true).also {
            hapticFeedbackCache = it
        }
        set(value) {
            hapticFeedbackCache = value
            prefs.edit().putBoolean(KEY_HAPTIC_FEEDBACK, value).apply()
        }

    var failedAttempts: Int
        get() = failedAttemptsCache ?: prefs.getInt(KEY_FAILED_ATTEMPTS, 0).also {
            failedAttemptsCache = it
        }
        set(value) {
            failedAttemptsCache = value
            prefs.edit().putInt(KEY_FAILED_ATTEMPTS, value).apply()
        }

    var lockoutUntil: Long
        get() = lockoutUntilCache ?: prefs.getLong(KEY_LOCKOUT_UNTIL, 0L).also {
            lockoutUntilCache = it
        }
        set(value) {
            lockoutUntilCache = value
            prefs.edit().putLong(KEY_LOCKOUT_UNTIL, value).apply()
        }

    fun savePin(pin: String) {
        val salt = CryptoManager.generateSalt()
        val iterations = CryptoManager.DEFAULT_ITERATIONS
        val hash = CryptoManager.hashPin(pin, salt, iterations)

        synchronized(cacheLock) {
            pinHashCache = hash.copyOf()
            pinSaltCache = salt.copyOf()
            pinIterationsCache = iterations
            setupCompleteCache = true
        }

        prefs.edit()
            .putString(KEY_PIN_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
            .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putInt(KEY_PIN_ITERATIONS, iterations)
            .putBoolean(KEY_SETUP_COMPLETE, true)
            .apply()
    }

    fun verifyPin(pin: String): Boolean {
        val (hash, salt, iterations) = loadPinMaterial() ?: return false
        return CryptoManager.verifyPin(pin, salt, hash, iterations)
    }

    private fun loadPinMaterial(): Triple<ByteArray, ByteArray, Int>? {
        val cachedHash = pinHashCache
        val cachedSalt = pinSaltCache
        val cachedIterations = pinIterationsCache
        if (cachedHash != null && cachedSalt != null && cachedIterations != null) {
            return Triple(cachedHash, cachedSalt, cachedIterations)
        }

        synchronized(cacheLock) {
            val h = pinHashCache
            val s = pinSaltCache
            val it = pinIterationsCache
            if (h != null && s != null && it != null) {
                return Triple(h, s, it)
            }

            val hashStr = prefs.getString(KEY_PIN_HASH, null) ?: return null
            val saltStr = prefs.getString(KEY_PIN_SALT, null) ?: return null
            val iterations = prefs.getInt(KEY_PIN_ITERATIONS, LEGACY_PIN_ITERATIONS)

            val hash = Base64.decode(hashStr, Base64.NO_WRAP)
            val salt = Base64.decode(saltStr, Base64.NO_WRAP)

            pinHashCache = hash
            pinSaltCache = salt
            pinIterationsCache = iterations
            return Triple(hash, salt, iterations)
        }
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
        val snapshot = apps.toSet()
        synchronized(cacheLock) { lockedAppsCache = snapshot }
        // Always pass a new HashSet so SharedPreferences detects the change.
        prefs.edit().putStringSet(KEY_LOCKED_APPS, HashSet(snapshot)).apply()
    }

    fun addLockedApp(packageName: String) {
        synchronized(cacheLock) {
            val updated = (getLockedApps() + packageName).toSet()
            lockedAppsCache = updated
            prefs.edit().putStringSet(KEY_LOCKED_APPS, HashSet(updated)).apply()
        }
    }

    fun removeLockedApp(packageName: String) {
        synchronized(cacheLock) {
            val updated = (getLockedApps() - packageName).toSet()
            lockedAppsCache = updated
            prefs.edit().putStringSet(KEY_LOCKED_APPS, HashSet(updated)).apply()
        }
    }

    fun isAppLocked(packageName: String): Boolean {
        return getLockedApps().contains(packageName)
    }
}
