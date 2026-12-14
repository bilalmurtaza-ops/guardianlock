package com.guardianlock.app.security

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Device biometric enrollment & hardware availability state under [BiometricAuthHelper.ALLOWED_AUTHENTICATORS].
 */
enum class BiometricCapability {
    AVAILABLE,
    NONE_ENROLLED,
    UNAVAILABLE,
}

/**
 * Categorized outcome for [BiometricPrompt] terminal error callbacks.
 */
enum class BiometricErrorKind {
    USER_CANCELED,
    LOCKOUT,
    HARDWARE_OR_OTHER,
}

/**
 * Thin wrapper around Jetpack `androidx.biometric` (`BiometricManager` + `BiometricPrompt`)
 * supporting all device-enrolled biometrics (Fingerprint, Face, Iris) across API 26–37
 * without custom biometric implementations.
 *
 * Intentionally excludes [Authenticators.DEVICE_CREDENTIAL] so the fallback always
 * returns to GuardianLock's independent PIN rather than accepting the device screen lock.
 */
object BiometricAuthHelper {

    const val ALLOWED_AUTHENTICATORS = Authenticators.BIOMETRIC_STRONG or Authenticators.BIOMETRIC_WEAK

    fun mapCapabilityStatus(status: Int): BiometricCapability = when (status) {
        BiometricManager.BIOMETRIC_SUCCESS -> BiometricCapability.AVAILABLE
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricCapability.NONE_ENROLLED
        else -> BiometricCapability.UNAVAILABLE
    }

    fun classifyErrorCode(errorCode: Int): BiometricErrorKind = when (errorCode) {
        BiometricPrompt.ERROR_USER_CANCELED,
        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
        BiometricPrompt.ERROR_CANCELED,
        BiometricPrompt.ERROR_TIMEOUT -> BiometricErrorKind.USER_CANCELED
        BiometricPrompt.ERROR_LOCKOUT,
        BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> BiometricErrorKind.LOCKOUT
        else -> BiometricErrorKind.HARDWARE_OR_OTHER
    }

    fun getCapability(context: Context): BiometricCapability = try {
        val status = BiometricManager.from(context).canAuthenticate(ALLOWED_AUTHENTICATORS)
        mapCapabilityStatus(status)
    } catch (_: Throwable) {
        BiometricCapability.UNAVAILABLE
    }

    fun canUseBiometrics(context: Context): Boolean =
        getCapability(context) == BiometricCapability.AVAILABLE

    fun buildEnrollIntent(): Intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Intent(Settings.ACTION_BIOMETRIC_ENROLL).apply {
            putExtra(Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED, ALLOWED_AUTHENTICATORS)
        }
    } else {
        Intent(Settings.ACTION_SECURITY_SETTINGS)
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        negativeButtonText: String,
        onSuccess: () -> Unit,
        onError: (BiometricErrorKind) -> Unit,
        onCancel: () -> Unit,
    ): BiometricPrompt {
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val kind = classifyErrorCode(errorCode)
                if (kind == BiometricErrorKind.USER_CANCELED) {
                    onCancel()
                } else {
                    onError(kind)
                }
            }
        }

        val prompt = BiometricPrompt(activity, executor, callback)
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText(negativeButtonText)
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .setConfirmationRequired(false)
            .build()

        prompt.authenticate(promptInfo)
        return prompt
    }
}
