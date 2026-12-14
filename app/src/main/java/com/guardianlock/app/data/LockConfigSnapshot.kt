package com.guardianlock.app.data

import com.guardianlock.app.security.LockoutState
import com.guardianlock.app.security.PinValidator
import com.guardianlock.app.security.RelockPolicy

/**
 * Immutable cryptographic material derived from the user's PIN.
 */
data class PinMaterial(
    val hash: ByteArray,
    val salt: ByteArray,
    val iterations: Int,
    val pinLength: Int = PinValidator.DEFAULT_PIN_LENGTH,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PinMaterial) return false
        return iterations == other.iterations &&
            pinLength == other.pinLength &&
            hash.contentEquals(other.hash) &&
            salt.contentEquals(other.salt)
    }

    override fun hashCode(): Int {
        var result = hash.contentHashCode()
        result = 31 * result + salt.contentHashCode()
        result = 31 * result + iterations
        result = 31 * result + pinLength
        return result
    }
}

/**
 * Single immutable snapshot of GuardianLock's persisted configuration.
 *
 * Publishing the entire config atomically prevents torn reads across
 * PIN hash, salt, iteration count, and lockout state.
 */
data class LockConfigSnapshot(
    val isSetupComplete: Boolean = false,
    val pinMaterial: PinMaterial? = null,
    val lockedApps: Set<String> = emptySet(),
    val lockoutState: LockoutState = LockoutState(),
    val relockPolicy: RelockPolicy = RelockPolicy.IMMEDIATE,
    val isWinkAnimationEnabled: Boolean = true,
    val isHapticFeedbackEnabled: Boolean = true,
    val isBiometricUnlockEnabled: Boolean = false,
    val storageWasReset: Boolean = false,
)
