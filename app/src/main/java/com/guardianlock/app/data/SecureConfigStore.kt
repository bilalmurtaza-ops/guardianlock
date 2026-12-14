package com.guardianlock.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.guardianlock.app.security.AeadCipher
import com.guardianlock.app.security.CryptoManager
import com.guardianlock.app.security.LockoutState
import com.guardianlock.app.security.LockoutStateStore
import com.guardianlock.app.security.PinValidator
import com.guardianlock.app.security.RelockPolicy
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Encrypted configuration store backed by Jetpack Preferences DataStore + [AeadCipher].
 *
 * Every key is individually authenticated with domain-separated Associated Data
 * (`"guardianlock.v1.<keyName>"`), and all in-memory reads are served lock-free from a
 * single atomic [StateFlow]<[LockConfigSnapshot]>.
 */
class SecureConfigStore(
    private val dataStore: DataStore<Preferences>,
    private val cipher: AeadCipher,
    private val isUserUnlockedProvider: () -> Boolean = { true },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LockoutStateStore {

    companion object {
        private const val AAD_PREFIX = "guardianlock.v1."
        private val KEY_SETUP_COMPLETE = stringPreferencesKey("setup_complete")
        private val KEY_PIN_MATERIAL = stringPreferencesKey("pin_material")
        private val KEY_LOCKED_APPS = stringPreferencesKey("locked_apps")
        private val KEY_LOCKOUT_STATE = stringPreferencesKey("lockout_state")
        private val KEY_RELOCK_POLICY = stringPreferencesKey("relock_policy")
        private val KEY_WINK_ANIMATION = stringPreferencesKey("wink_animation_enabled")
        private val KEY_HAPTIC_FEEDBACK = stringPreferencesKey("haptic_feedback_enabled")
        private val KEY_BIOMETRIC_UNLOCK = stringPreferencesKey("biometric_unlock_enabled")

        private val AAD_SETUP_COMPLETE = (AAD_PREFIX + KEY_SETUP_COMPLETE.name).toByteArray(Charsets.UTF_8)
        private val AAD_PIN_MATERIAL = (AAD_PREFIX + KEY_PIN_MATERIAL.name).toByteArray(Charsets.UTF_8)
        private val AAD_LOCKED_APPS = (AAD_PREFIX + KEY_LOCKED_APPS.name).toByteArray(Charsets.UTF_8)
        private val AAD_LOCKOUT_STATE = (AAD_PREFIX + KEY_LOCKOUT_STATE.name).toByteArray(Charsets.UTF_8)
        private val AAD_RELOCK_POLICY = (AAD_PREFIX + KEY_RELOCK_POLICY.name).toByteArray(Charsets.UTF_8)
        private val AAD_WINK_ANIMATION = (AAD_PREFIX + KEY_WINK_ANIMATION.name).toByteArray(Charsets.UTF_8)
        private val AAD_HAPTIC_FEEDBACK = (AAD_PREFIX + KEY_HAPTIC_FEEDBACK.name).toByteArray(Charsets.UTF_8)
        private val AAD_BIOMETRIC_UNLOCK = (AAD_PREFIX + KEY_BIOMETRIC_UNLOCK.name).toByteArray(Charsets.UTF_8)
    }

    private val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val loadMutex = Mutex()
    private val writeMutex = Mutex()
    private val stateLock = Any()
    private val persistDirty = AtomicBoolean(false)
    private val persistRunning = AtomicBoolean(false)

    @Volatile
    private var loaded = false

    @Volatile
    private var activePersistJob: Job? = null

    private var lastPersistedSnapshot: LockConfigSnapshot? = null

    private val _state = MutableStateFlow(LockConfigSnapshot())
    val state: StateFlow<LockConfigSnapshot> = _state.asStateFlow()

    val currentSnapshot: LockConfigSnapshot
        get() {
            if (!loaded) ensureLoadedBlocking()
            return _state.value
        }

    suspend fun ensureLoaded(): LockConfigSnapshot {
        if (loaded) return _state.value
        return loadMutex.withLock {
            if (loaded) return@withLock _state.value
            val snapshot = try {
                decodePreferences(dataStore.data.first())
            } catch (_: Exception) {
                // Retry once for transient Keystore Binder hiccups before assuming corruption.
                try {
                    decodePreferences(dataStore.data.first())
                } catch (secondError: Exception) {
                    if (isUserUnlockedProvider() && isCorruptionError(secondError)) {
                        cipher.resetKey()
                        dataStore.edit { it.clear() }
                        LockConfigSnapshot(storageWasReset = true)
                    } else {
                        throw secondError
                    }
                }
            }
            lastPersistedSnapshot = if (!snapshot.storageWasReset && snapshot.isSetupComplete) {
                snapshot
            } else {
                null
            }
            synchronized(stateLock) {
                _state.value = snapshot
                loaded = true
            }
            snapshot
        }
    }

    fun ensureLoadedBlocking(): LockConfigSnapshot {
        if (loaded) return _state.value
        return runBlocking(ioDispatcher) { ensureLoaded() }
    }

    suspend fun savePin(pin: String) {
        ensureLoaded()
        require(pin.length in PinValidator.SUPPORTED_LENGTHS) {
            "Unsupported PIN length: ${pin.length}"
        }
        val salt = CryptoManager.generateSalt()
        val iterations = CryptoManager.DEFAULT_ITERATIONS
        val hash = CryptoManager.hashPin(pin, salt, iterations)
        val material = PinMaterial(
            hash = hash,
            salt = salt,
            iterations = iterations,
            pinLength = pin.length,
        )

        updateSnapshot {
            copy(
                isSetupComplete = true,
                pinMaterial = material,
                storageWasReset = false,
            )
        }
        persistLatestSnapshot()
    }

    suspend fun verifyPinAndUpgradeIfNeeded(pin: String): Boolean {
        val snapshot = ensureLoaded()
        val material = snapshot.pinMaterial ?: return false
        val matches = CryptoManager.verifyPin(
            pin = pin,
            salt = material.salt,
            expectedHash = material.hash,
            iterations = material.iterations,
        )
        if (!matches) return false

        if (CryptoManager.needsRehash(material.iterations)) {
            val newSalt = CryptoManager.generateSalt()
            val newIterations = CryptoManager.DEFAULT_ITERATIONS
            val newHash = CryptoManager.hashPin(pin, newSalt, newIterations)
            val upgraded = PinMaterial(
                hash = newHash,
                salt = newSalt,
                iterations = newIterations,
                pinLength = pin.length,
            )
            updateSnapshot { copy(pinMaterial = upgraded) }
            persistLatestSnapshot()
        }
        return true
    }

    fun setLockedApps(apps: Set<String>) {
        ensureLoadedIfPossible()
        val snapshot = apps.toSet()
        updateSnapshot { copy(lockedApps = snapshot) }
        enqueuePersist()
    }

    fun addLockedApp(packageName: String) {
        ensureLoadedIfPossible()
        updateSnapshot { copy(lockedApps = lockedApps + packageName) }
        enqueuePersist()
    }

    fun removeLockedApp(packageName: String) {
        ensureLoadedIfPossible()
        updateSnapshot { copy(lockedApps = lockedApps - packageName) }
        enqueuePersist()
    }

    fun setRelockPolicy(policy: RelockPolicy) {
        ensureLoadedIfPossible()
        updateSnapshot { copy(relockPolicy = policy) }
        enqueuePersist()
    }

    fun setWinkAnimationEnabled(enabled: Boolean) {
        ensureLoadedIfPossible()
        updateSnapshot { copy(isWinkAnimationEnabled = enabled) }
        enqueuePersist()
    }

    fun setHapticFeedbackEnabled(enabled: Boolean) {
        ensureLoadedIfPossible()
        updateSnapshot { copy(isHapticFeedbackEnabled = enabled) }
        enqueuePersist()
    }

    fun setBiometricUnlockEnabled(enabled: Boolean) {
        ensureLoadedIfPossible()
        updateSnapshot { copy(isBiometricUnlockEnabled = enabled) }
        enqueuePersist()
    }

    fun acknowledgeStorageReset() {
        updateSnapshot { copy(storageWasReset = false) }
    }

    override fun readLockoutState(): LockoutState = currentSnapshot.lockoutState

    override fun writeLockoutState(state: LockoutState) {
        ensureLoadedIfPossible()
        updateSnapshot { copy(lockoutState = state) }
        enqueuePersist()
    }

    internal suspend fun awaitPendingWrites() {
        while (true) {
            val job = activePersistJob ?: break
            job.join()
            if (!persistRunning.get()) break
        }
    }

    private fun ensureLoadedIfPossible() {
        if (!loaded) ensureLoadedBlocking()
    }

    private inline fun updateSnapshot(transform: LockConfigSnapshot.() -> LockConfigSnapshot) {
        synchronized(stateLock) {
            _state.value = _state.value.transform()
        }
    }

    private fun enqueuePersist() {
        persistDirty.set(true)
        if (!persistRunning.compareAndSet(false, true)) return
        activePersistJob = ioScope.launch {
            while (true) {
                persistDirty.set(false)
                try {
                    persistLatestSnapshot()
                } catch (_: Exception) {
                    // Storage write failure is non-fatal for in-memory session; next edit retries.
                }
                if (!persistDirty.get()) {
                    persistRunning.set(false)
                    if (!persistDirty.get() || !persistRunning.compareAndSet(false, true)) {
                        break
                    }
                }
            }
        }
    }

    private suspend fun persistLatestSnapshot() {
        writeMutex.withLock {
            val snap = synchronized(stateLock) { _state.value }
            val prev = lastPersistedSnapshot
            if (prev != null && persistedFieldsEqual(prev, snap)) {
                return
            }

            dataStore.edit { prefs ->
                if (prev == null || prev.isSetupComplete != snap.isSetupComplete) {
                    prefs[KEY_SETUP_COMPLETE] = encryptString(
                        AAD_SETUP_COMPLETE,
                        if (snap.isSetupComplete) "1" else "0",
                    )
                }

                if (prev == null || prev.pinMaterial != snap.pinMaterial) {
                    val pinMat = snap.pinMaterial
                    if (pinMat != null) {
                        prefs[KEY_PIN_MATERIAL] = encryptBytes(AAD_PIN_MATERIAL, encodePinMaterial(pinMat))
                    } else {
                        prefs.remove(KEY_PIN_MATERIAL)
                    }
                }

                if (prev == null || prev.lockedApps != snap.lockedApps) {
                    prefs[KEY_LOCKED_APPS] = encryptString(
                        AAD_LOCKED_APPS,
                        snap.lockedApps.sorted().joinToString("\n"),
                    )
                }

                if (prev == null || prev.lockoutState != snap.lockoutState) {
                    prefs[KEY_LOCKOUT_STATE] = encryptString(
                        AAD_LOCKOUT_STATE,
                        encodeLockoutState(snap.lockoutState),
                    )
                }

                if (prev == null || prev.relockPolicy != snap.relockPolicy) {
                    prefs[KEY_RELOCK_POLICY] = encryptString(
                        AAD_RELOCK_POLICY,
                        snap.relockPolicy.storageKey,
                    )
                }

                if (prev == null || prev.isWinkAnimationEnabled != snap.isWinkAnimationEnabled) {
                    prefs[KEY_WINK_ANIMATION] = encryptString(
                        AAD_WINK_ANIMATION,
                        if (snap.isWinkAnimationEnabled) "1" else "0",
                    )
                }

                if (prev == null || prev.isHapticFeedbackEnabled != snap.isHapticFeedbackEnabled) {
                    prefs[KEY_HAPTIC_FEEDBACK] = encryptString(
                        AAD_HAPTIC_FEEDBACK,
                        if (snap.isHapticFeedbackEnabled) "1" else "0",
                    )
                }

                if (prev == null || prev.isBiometricUnlockEnabled != snap.isBiometricUnlockEnabled) {
                    prefs[KEY_BIOMETRIC_UNLOCK] = encryptString(
                        AAD_BIOMETRIC_UNLOCK,
                        if (snap.isBiometricUnlockEnabled) "1" else "0",
                    )
                }
            }
            lastPersistedSnapshot = snap
        }
    }

    private fun persistedFieldsEqual(a: LockConfigSnapshot, b: LockConfigSnapshot): Boolean =
        a.isSetupComplete == b.isSetupComplete &&
            a.pinMaterial == b.pinMaterial &&
            a.lockedApps == b.lockedApps &&
            a.lockoutState == b.lockoutState &&
            a.relockPolicy == b.relockPolicy &&
            a.isWinkAnimationEnabled == b.isWinkAnimationEnabled &&
            a.isHapticFeedbackEnabled == b.isHapticFeedbackEnabled &&
            a.isBiometricUnlockEnabled == b.isBiometricUnlockEnabled

    private fun decodePreferences(prefs: Preferences): LockConfigSnapshot {
        val setupComplete = prefs[KEY_SETUP_COMPLETE]?.let {
            decryptString(AAD_SETUP_COMPLETE, it) == "1"
        } ?: false

        val pinMaterial = prefs[KEY_PIN_MATERIAL]?.let {
            decodePinMaterial(decryptBytes(AAD_PIN_MATERIAL, it))
        }

        val lockedApps = prefs[KEY_LOCKED_APPS]?.let { encoded ->
            val raw = decryptString(AAD_LOCKED_APPS, encoded)
            if (raw.isEmpty()) emptySet() else raw.split('\n').filterTo(HashSet()) { it.isNotBlank() }
        } ?: emptySet()

        val lockoutState = prefs[KEY_LOCKOUT_STATE]?.let {
            decodeLockoutState(decryptString(AAD_LOCKOUT_STATE, it))
        } ?: LockoutState()

        val relockPolicy = prefs[KEY_RELOCK_POLICY]?.let {
            RelockPolicy.fromStorageKey(decryptString(AAD_RELOCK_POLICY, it))
        } ?: RelockPolicy.IMMEDIATE

        val winkEnabled = prefs[KEY_WINK_ANIMATION]?.let {
            decryptString(AAD_WINK_ANIMATION, it) != "0"
        } ?: true

        val hapticEnabled = prefs[KEY_HAPTIC_FEEDBACK]?.let {
            decryptString(AAD_HAPTIC_FEEDBACK, it) != "0"
        } ?: true

        val biometricEnabled = prefs[KEY_BIOMETRIC_UNLOCK]?.let {
            decryptString(AAD_BIOMETRIC_UNLOCK, it) == "1"
        } ?: false

        return LockConfigSnapshot(
            isSetupComplete = setupComplete && pinMaterial != null,
            pinMaterial = pinMaterial,
            lockedApps = lockedApps,
            lockoutState = lockoutState,
            relockPolicy = relockPolicy,
            isWinkAnimationEnabled = winkEnabled,
            isHapticFeedbackEnabled = hapticEnabled,
            isBiometricUnlockEnabled = biometricEnabled,
            storageWasReset = false,
        )
    }

    private fun encryptString(aad: ByteArray, value: String): String =
        encryptBytes(aad, value.toByteArray(Charsets.UTF_8))

    private fun decryptString(aad: ByteArray, encoded: String): String =
        decryptBytes(aad, encoded).toString(Charsets.UTF_8)

    private fun encryptBytes(aad: ByteArray, plaintext: ByteArray): String {
        val ciphertext = cipher.encrypt(plaintext, aad)
        return Base64.getEncoder().withoutPadding().encodeToString(ciphertext)
    }

    private fun decryptBytes(aad: ByteArray, encoded: String): ByteArray {
        val raw = Base64.getDecoder().decode(encoded)
        return cipher.decrypt(raw, aad)
    }

    private fun encodePinMaterial(material: PinMaterial): ByteArray {
        val buf = ByteBuffer.allocate(16 + material.salt.size + material.hash.size)
        buf.putInt(material.pinLength)
        buf.putInt(material.iterations)
        buf.putInt(material.salt.size)
        buf.putInt(material.hash.size)
        buf.put(material.salt)
        buf.put(material.hash)
        return buf.array()
    }

    private fun decodePinMaterial(bytes: ByteArray): PinMaterial {
        val buf = ByteBuffer.wrap(bytes)
        require(buf.remaining() >= 16) { "Corrupt PIN material header" }
        val pinLength = buf.getInt()
        val iterations = buf.getInt()
        val saltLen = buf.getInt()
        val hashLen = buf.getInt()
        require(saltLen >= CryptoManager.MIN_SALT_LENGTH && hashLen > 0 && buf.remaining() == saltLen + hashLen) {
            "Corrupt PIN material payload"
        }
        val salt = ByteArray(saltLen).also { buf.get(it) }
        val hash = ByteArray(hashLen).also { buf.get(it) }
        return PinMaterial(
            hash = hash,
            salt = salt,
            iterations = iterations,
            pinLength = if (pinLength in PinValidator.SUPPORTED_LENGTHS) pinLength else PinValidator.DEFAULT_PIN_LENGTH,
        )
    }

    private fun encodeLockoutState(state: LockoutState): String =
        "${state.failedAttempts}|${state.lockoutDurationMs}|${state.lockoutUntilElapsedMs}|${state.lockoutBootCount}"

    private fun decodeLockoutState(raw: String): LockoutState {
        val parts = raw.split('|')
        if (parts.size != 4) return LockoutState()
        return LockoutState(
            failedAttempts = parts[0].toIntOrNull()?.coerceAtLeast(0) ?: 0,
            lockoutDurationMs = parts[1].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            lockoutUntilElapsedMs = parts[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            lockoutBootCount = parts[3].toIntOrNull() ?: -1,
        )
    }

    private fun isCorruptionError(t: Throwable?): Boolean {
        var cur = t
        while (cur != null) {
            if (cur is GeneralSecurityException || cur is IllegalArgumentException) return true
            val name = cur.javaClass.name
            if (name.contains("CorruptionException") || name.contains("KeyStoreException")) {
                return true
            }
            cur = cur.cause
        }
        return false
    }
}
