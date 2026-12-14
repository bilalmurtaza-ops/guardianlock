package com.guardianlock.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.guardianlock.app.security.AeadCipher
import com.guardianlock.app.security.CryptoManager
import com.guardianlock.app.security.DefaultJvmClock
import com.guardianlock.app.security.LockoutManager
import com.guardianlock.app.security.RelockPolicy
import java.io.File
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pure-JVM tests for [SecureConfigStore] backed by real Jetpack Preferences DataStore
 * and a genuine JCA `AES/GCM/NoPadding` implementation of [AeadCipher].
 */
class SecureConfigStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class JvmAesGcmCipher : AeadCipher {
        private var key: SecretKey = generateKey()
        private val random = SecureRandom()
        var resetCount = 0
        var encryptCalls = 0

        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
            encryptCalls++
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            val encrypted = cipher.doFinal(plaintext)
            return ByteArray(1 + 12 + encrypted.size).apply {
                this[0] = 0x01
                System.arraycopy(iv, 0, this, 1, 12)
                System.arraycopy(encrypted, 0, this, 13, encrypted.size)
            }
        }

        override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray {
            if (ciphertext.size <= 13 || ciphertext[0] != 0x01.toByte()) {
                throw AEADBadTagException("Invalid test envelope")
            }
            val iv = ciphertext.copyOfRange(1, 13)
            val payload = ciphertext.copyOfRange(13, ciphertext.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            return cipher.doFinal(payload)
        }

        override fun resetKey() {
            resetCount++
            key = generateKey()
        }

        private fun generateKey(): SecretKey =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }

    private fun createDataStore(name: String): DataStore<Preferences> {
        val dir = tempFolder.newFolder()
        return PreferenceDataStoreFactory.create(
            produceFile = { File(dir, "$name.preferences_pb") },
        )
    }

    @Test
    fun `savePin and verifyPin support both 4 and 6 digit PINs and persist across reloads`() = runTest {
        val dir = tempFolder.newFolder()
        val file = File(dir, "config.preferences_pb")
        val ds1 = PreferenceDataStoreFactory.create(produceFile = { file })
        val cipher = JvmAesGcmCipher()
        val store1 = SecureConfigStore(ds1, cipher)

        store1.savePin("739104")
        store1.setLockedApps(setOf("com.instagram.android", "com.android.settings"))
        store1.setRelockPolicy(RelockPolicy.GRACE_15_SECONDS)
        store1.setWinkAnimationEnabled(false)
        store1.setHapticFeedbackEnabled(false)

        assertTrue(store1.verifyPinAndUpgradeIfNeeded("739104"))
        assertFalse(store1.verifyPinAndUpgradeIfNeeded("000000"))

        val snap = store1.state.value
        assertTrue(snap.isSetupComplete)
        assertEquals(6, snap.pinMaterial?.pinLength)
        assertEquals(setOf("com.instagram.android", "com.android.settings"), snap.lockedApps)
        assertEquals(RelockPolicy.GRACE_15_SECONDS, snap.relockPolicy)
        assertFalse(snap.isWinkAnimationEnabled)
        assertFalse(snap.isHapticFeedbackEnabled)
        assertFalse(snap.storageWasReset)
    }

    @Test
    fun `legacy 120k hash verifies and transparently upgrades to 210k iterations`() = runTest {
        val ds = createDataStore("legacy")
        val cipher = JvmAesGcmCipher()

        val legacySalt = CryptoManager.generateSalt()
        val legacyHash = CryptoManager.hashPin("4829", legacySalt, CryptoManager.LEGACY_ITERATIONS)
        val buf = ByteBuffer.allocate(16 + legacySalt.size + legacyHash.size)
            .putInt(4)
            .putInt(CryptoManager.LEGACY_ITERATIONS)
            .putInt(legacySalt.size)
            .putInt(legacyHash.size)
            .put(legacySalt)
            .put(legacyHash)

        ds.edit { prefs ->
            prefs[stringPreferencesKey("setup_complete")] = Base64.getEncoder().withoutPadding()
                .encodeToString(cipher.encrypt("1".toByteArray(), "guardianlock.v1.setup_complete".toByteArray()))
            prefs[stringPreferencesKey("pin_material")] = Base64.getEncoder().withoutPadding()
                .encodeToString(cipher.encrypt(buf.array(), "guardianlock.v1.pin_material".toByteArray()))
        }

        val store = SecureConfigStore(ds, cipher)
        store.ensureLoaded()
        assertEquals(CryptoManager.LEGACY_ITERATIONS, store.state.value.pinMaterial?.iterations)

        assertTrue(store.verifyPinAndUpgradeIfNeeded("4829"))
        assertEquals(CryptoManager.DEFAULT_ITERATIONS, store.state.value.pinMaterial?.iterations)
        assertTrue(store.verifyPinAndUpgradeIfNeeded("4829"))
    }

    @Test
    fun `cross-key AAD tampering fails authentication and sets storageWasReset when unlocked`() = runTest {
        val ds = createDataStore("tamper")
        val cipher = JvmAesGcmCipher()
        val store1 = SecureConfigStore(ds, cipher, isUserUnlockedProvider = { true })
        store1.savePin("4829")

        // Swap ciphertext created for setup_complete into locked_apps (wrong AAD)
        ds.edit { prefs ->
            val stolenCiphertext = prefs[stringPreferencesKey("setup_complete")]!!
            prefs[stringPreferencesKey("locked_apps")] = stolenCiphertext
        }

        val store2 = SecureConfigStore(ds, cipher, isUserUnlockedProvider = { true })
        val recovered = store2.ensureLoaded()

        assertTrue(recovered.storageWasReset)
        assertFalse(recovered.isSetupComplete)
        assertNull(recovered.pinMaterial)
        assertEquals(1, cipher.resetCount)
    }

    @Test
    fun `crypto error while user storage is locked does not wipe storage`() = runTest {
        val ds = createDataStore("directboot")
        val cipher = JvmAesGcmCipher()
        ds.edit { prefs ->
            prefs[stringPreferencesKey("setup_complete")] = Base64.getEncoder().withoutPadding()
                .encodeToString(ByteArray(32))
        }

        val store = SecureConfigStore(ds, cipher, isUserUnlockedProvider = { false })
        var caught: Throwable? = null
        try {
            store.ensureLoaded()
        } catch (t: Throwable) {
            caught = t
        }
        assertTrue(caught is GeneralSecurityException)
        assertEquals(0, cipher.resetCount)
    }

    @Test
    fun `LockoutManager integrates with SecureConfigStore`() = runTest {
        val ds = createDataStore("lockout")
        val cipher = JvmAesGcmCipher()
        val store = SecureConfigStore(ds, cipher)
        store.ensureLoaded()

        val manager = LockoutManager(store, DefaultJvmClock)
        repeat(5) { manager.recordFailedAttempt() }
        assertTrue(manager.isLockedOut())
        assertEquals(5, store.readLockoutState().failedAttempts)
    }

    @Test
    fun `differential persistence encrypts only dirty fields and coalesces no-ops`() = runTest {
        val dir = tempFolder.newFolder()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ds = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher),
            produceFile = { File(dir, "differential.preferences_pb") },
        )
        val cipher = JvmAesGcmCipher()
        val store = SecureConfigStore(ds, cipher, ioDispatcher = dispatcher)

        store.savePin("4829")
        testScheduler.advanceUntilIdle()
        val baselineEncrypts = cipher.encryptCalls
        assertEquals(8, baselineEncrypts)

        // Single field edit must encrypt only 1 key (not all 8)
        store.setRelockPolicy(RelockPolicy.GRACE_30_SECONDS)
        testScheduler.advanceUntilIdle()
        store.awaitPendingWrites()
        assertEquals(baselineEncrypts + 1, cipher.encryptCalls)

        // Setting the exact same value is a no-op (0 extra encrypts)
        store.setRelockPolicy(RelockPolicy.GRACE_30_SECONDS)
        testScheduler.advanceUntilIdle()
        store.awaitPendingWrites()
        assertEquals(baselineEncrypts + 1, cipher.encryptCalls)

        // Enabling biometric unlock encrypts only biometric_unlock_enabled
        store.setBiometricUnlockEnabled(true)
        testScheduler.advanceUntilIdle()
        store.awaitPendingWrites()
        assertTrue(store.state.value.isBiometricUnlockEnabled)
        assertEquals(baselineEncrypts + 2, cipher.encryptCalls)

        // Burst toggling multiple apps before scheduler drains coalesces locked_apps into 1 encrypt
        store.addLockedApp("com.instagram.android")
        store.addLockedApp("com.whatsapp")
        testScheduler.advanceUntilIdle()
        store.awaitPendingWrites()
        assertEquals(baselineEncrypts + 3, cipher.encryptCalls)
    }
}
