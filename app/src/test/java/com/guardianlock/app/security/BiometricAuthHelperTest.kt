package com.guardianlock.app.security

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BiometricAuthHelperTest {

    @Test
    fun `allowed authenticators include strong and weak biometrics and exclude device credential`() {
        val allowed = BiometricAuthHelper.ALLOWED_AUTHENTICATORS
        assertNotEquals(0, allowed and Authenticators.BIOMETRIC_STRONG)
        assertNotEquals(0, allowed and Authenticators.BIOMETRIC_WEAK)
        assertEquals(0, allowed and Authenticators.DEVICE_CREDENTIAL)
    }

    @Test
    fun `mapCapabilityStatus maps Android BiometricManager codes accurately`() {
        assertEquals(
            BiometricCapability.AVAILABLE,
            BiometricAuthHelper.mapCapabilityStatus(BiometricManager.BIOMETRIC_SUCCESS),
        )
        assertEquals(
            BiometricCapability.NONE_ENROLLED,
            BiometricAuthHelper.mapCapabilityStatus(BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED),
        )
        assertEquals(
            BiometricCapability.UNAVAILABLE,
            BiometricAuthHelper.mapCapabilityStatus(BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE),
        )
        assertEquals(
            BiometricCapability.UNAVAILABLE,
            BiometricAuthHelper.mapCapabilityStatus(BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE),
        )
        assertEquals(
            BiometricCapability.UNAVAILABLE,
            BiometricAuthHelper.mapCapabilityStatus(BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED),
        )
    }

    @Test
    fun `classifyErrorCode distinguishes user cancels, lockout, and hardware failures`() {
        assertEquals(
            BiometricErrorKind.USER_CANCELED,
            BiometricAuthHelper.classifyErrorCode(BiometricPrompt.ERROR_USER_CANCELED),
        )
        assertEquals(
            BiometricErrorKind.USER_CANCELED,
            BiometricAuthHelper.classifyErrorCode(BiometricPrompt.ERROR_NEGATIVE_BUTTON),
        )
        assertEquals(
            BiometricErrorKind.USER_CANCELED,
            BiometricAuthHelper.classifyErrorCode(BiometricPrompt.ERROR_CANCELED),
        )
        assertEquals(
            BiometricErrorKind.USER_CANCELED,
            BiometricAuthHelper.classifyErrorCode(BiometricPrompt.ERROR_TIMEOUT),
        )
        assertEquals(
            BiometricErrorKind.LOCKOUT,
            BiometricAuthHelper.classifyErrorCode(BiometricPrompt.ERROR_LOCKOUT),
        )
        assertEquals(
            BiometricErrorKind.LOCKOUT,
            BiometricAuthHelper.classifyErrorCode(BiometricPrompt.ERROR_LOCKOUT_PERMANENT),
        )
        assertEquals(
            BiometricErrorKind.HARDWARE_OR_OTHER,
            BiometricAuthHelper.classifyErrorCode(BiometricPrompt.ERROR_HW_UNAVAILABLE),
        )
    }
}
