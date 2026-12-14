package com.guardianlock.app.data

import android.content.Context
import android.os.UserManager
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import com.guardianlock.app.security.KeystoreAeadCipher
import com.guardianlock.app.security.LockoutManager
import com.guardianlock.app.security.PinValidator
import com.guardianlock.app.security.RelockPolicy
import com.guardianlock.app.security.SystemClockProvider
import kotlinx.coroutines.flow.StateFlow

private val Context.guardianLockDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "guardian_lock_config",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * Process-wide configuration facade backed by [SecureConfigStore] (Jetpack Preferences
 * DataStore + AndroidKeyStore AES-256-GCM) and [LockoutManager].
 */
class PreferenceManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val clock = SystemClockProvider(appContext)
    private val store = SecureConfigStore(
        dataStore = appContext.guardianLockDataStore,
        cipher = KeystoreAeadCipher(appContext),
        isUserUnlockedProvider = {
            appContext.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
        },
    )

    val lockoutManager: LockoutManager = LockoutManager(store, clock)
    val configFlow: StateFlow<LockConfigSnapshot> = store.state

    companion object {
        @Volatile
        private var instance: PreferenceManager? = null

        fun getInstance(context: Context): PreferenceManager {
            val appCtx = context.applicationContext
            val existing = instance
            if (existing != null && existing.appContext === appCtx) {
                return existing
            }
            return synchronized(this) {
                val current = instance
                if (current != null && current.appContext === appCtx) {
                    current
                } else {
                    PreferenceManager(appCtx).also { instance = it }
                }
            }
        }
    }

    suspend fun prewarm() {
        store.ensureLoaded()
    }

    fun ensureLoadedBlocking() {
        store.ensureLoadedBlocking()
    }

    val isSetupComplete: Boolean
        get() = store.currentSnapshot.isSetupComplete

    val pinLength: Int
        get() = store.currentSnapshot.pinMaterial?.pinLength ?: PinValidator.DEFAULT_PIN_LENGTH

    val storageWasReset: Boolean
        get() = store.currentSnapshot.storageWasReset

    fun acknowledgeStorageReset() {
        store.acknowledgeStorageReset()
    }

    var relockPolicy: RelockPolicy
        get() = store.currentSnapshot.relockPolicy
        set(value) = store.setRelockPolicy(value)

    var isWinkAnimationEnabled: Boolean
        get() = store.currentSnapshot.isWinkAnimationEnabled
        set(value) = store.setWinkAnimationEnabled(value)

    var isHapticFeedbackEnabled: Boolean
        get() = store.currentSnapshot.isHapticFeedbackEnabled
        set(value) = store.setHapticFeedbackEnabled(value)

    var isBiometricUnlockEnabled: Boolean
        get() = store.currentSnapshot.isBiometricUnlockEnabled
        set(value) = store.setBiometricUnlockEnabled(value)

    suspend fun savePin(pin: String) {
        store.savePin(pin)
    }

    suspend fun verifyPinAndUpgradeIfNeeded(pin: String): Boolean =
        store.verifyPinAndUpgradeIfNeeded(pin)

    fun getLockedApps(): Set<String> = store.currentSnapshot.lockedApps

    fun setLockedApps(apps: Set<String>) {
        store.setLockedApps(apps)
    }

    fun addLockedApp(packageName: String) {
        store.addLockedApp(packageName)
    }

    fun removeLockedApp(packageName: String) {
        store.removeLockedApp(packageName)
    }

    fun isAppLocked(packageName: String): Boolean = getLockedApps().contains(packageName)
}
