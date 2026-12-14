package com.guardianlock.app.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import androidx.annotation.RequiresApi
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Authenticated encryption primitive used to encrypt GuardianLock preferences.
 *
 * Separating the interface allows unit tests to run against a real JCA AES-GCM
 * cipher on the host JVM while Android runtime delegates key custody to hardware-backed
 * [KeystoreAeadCipher].
 */
interface AeadCipher {
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray
    fun resetKey()
}

/**
 * Hardware-backed AES-256-GCM cipher backed by `AndroidKeyStore`.
 *
 * - Prefers StrongBox Keymaster on API 28+ when available, gracefully falling back to TEE.
 * - Uses unique Keystore-generated 12-byte IVs and 128-bit GCM authentication tags.
 * - Enforces per-key Associated Authenticated Data (AAD) to prevent cross-key ciphertext swapping.
 */
class KeystoreAeadCipher(
    context: Context,
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : AeadCipher {

    companion object {
        private const val DEFAULT_KEY_ALIAS = "guardianlock_master_aes_gcm_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS = 256
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val ENVELOPE_VERSION: Byte = 0x01
    }

    private val appContext = context.applicationContext
    private val keyLock = Any()

    @Volatile
    private var cachedKey: SecretKey? = null

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val secretKey = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        if (associatedData.isNotEmpty()) {
            cipher.updateAAD(associatedData)
        }
        val iv = cipher.iv
        require(iv.size == GCM_IV_LENGTH_BYTES) { "Unexpected GCM IV length: ${iv.size}" }
        val encrypted = cipher.doFinal(plaintext)

        return ByteArray(1 + GCM_IV_LENGTH_BYTES + encrypted.size).apply {
            this[0] = ENVELOPE_VERSION
            System.arraycopy(iv, 0, this, 1, GCM_IV_LENGTH_BYTES)
            System.arraycopy(encrypted, 0, this, 1 + GCM_IV_LENGTH_BYTES, encrypted.size)
        }
    }

    override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray {
        val payloadOffset = 1 + GCM_IV_LENGTH_BYTES
        if (ciphertext.size <= payloadOffset || ciphertext[0] != ENVELOPE_VERSION) {
            throw AEADBadTagException("Unsupported or truncated ciphertext envelope")
        }

        val secretKey = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey,
            GCMParameterSpec(GCM_TAG_LENGTH_BITS, ciphertext, 1, GCM_IV_LENGTH_BYTES),
        )
        if (associatedData.isNotEmpty()) {
            cipher.updateAAD(associatedData)
        }
        return cipher.doFinal(ciphertext, payloadOffset, ciphertext.size - payloadOffset)
    }

    override fun resetKey() {
        synchronized(keyLock) {
            cachedKey = null
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
        }
    }

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(keyLock) {
            cachedKey?.let { return@synchronized it }
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(keyAlias, null) as? SecretKey
            val resolved = existing ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                tryGenerateStrongBoxKey() ?: generateAesGcmKey(useStrongBox = false)
            } else {
                generateAesGcmKey(useStrongBox = false)
            }
            cachedKey = resolved
            resolved
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun tryGenerateStrongBoxKey(): SecretKey? {
        if (!appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)) {
            return null
        }
        return try {
            generateAesGcmKey(useStrongBox = true)
        } catch (_: StrongBoxUnavailableException) {
            null
        } catch (_: ProviderException) {
            null
        }
    }

    private fun generateAesGcmKey(useStrongBox: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)

        if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }

        generator.init(builder.build())
        return generator.generateKey()
    }
}
