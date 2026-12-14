package com.guardianlock.app.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.databinding.FragmentAuthBinding
import com.guardianlock.app.security.BiometricAuthHelper
import com.guardianlock.app.security.BiometricCapability
import com.guardianlock.app.security.LockoutOutcome
import com.guardianlock.app.security.PinValidator
import com.guardianlock.app.security.RelockPolicy
import com.guardianlock.app.security.UnlockTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AuthFragment : Fragment() {

    private var _binding: FragmentAuthBinding? = null
    private val binding get() = _binding!!

    private lateinit var prefManager: PreferenceManager
    private var selectedNewPinLength: Int = PinValidator.DEFAULT_PIN_LENGTH
    private var isSaving = false
    private var updatingBiometricToggle = false
    private var activeBiometricPrompt: BiometricPrompt? = null

    private enum class MessageTone { ERROR, INFO, SUCCESS }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentAuthBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefManager = PreferenceManager.getInstance(requireContext())
        selectedNewPinLength = prefManager.pinLength

        syncInputMaxLengths()
        setupNewPinLengthPills()
        setupRelockPolicyPills()
        setupToggles()

        binding.btnSavePin.setOnClickListener { attemptChangePin() }
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            syncInputMaxLengths()
            renderRelockPolicyPills()
            renderBiometricToggle()
        }
    }

    override fun onStop() {
        super.onStop()
        activeBiometricPrompt?.cancelAuthentication()
        activeBiometricPrompt = null
        clearPinInputs()
    }

    override fun onDestroyView() {
        clearPinInputs()
        _binding = null
        super.onDestroyView()
    }

    private fun setupNewPinLengthPills() {
        binding.authPinLength4.setOnClickListener { setNewPinLength(4) }
        binding.authPinLength6.setOnClickListener { setNewPinLength(6) }
        renderNewPinLengthPills()
    }

    private fun setNewPinLength(length: Int) {
        if (length !in PinValidator.SUPPORTED_LENGTHS || selectedNewPinLength == length) return
        selectedNewPinLength = length
        syncInputMaxLengths()
        renderNewPinLengthPills()
    }

    private fun syncInputMaxLengths() {
        val b = _binding ?: return
        val currentLength = prefManager.pinLength
        b.currentPinInput.filters = arrayOf(InputFilter.LengthFilter(currentLength))
        val newFilters = arrayOf(InputFilter.LengthFilter(selectedNewPinLength))
        b.newPinInput.filters = newFilters
        b.confirmPinInput.filters = newFilters
    }

    private fun renderNewPinLengthPills() {
        val b = _binding ?: return
        stylePill(b.authPinLength4, selected = selectedNewPinLength == 4)
        stylePill(b.authPinLength6, selected = selectedNewPinLength == 6)
    }

    private fun relockOptionViews(b: FragmentAuthBinding): List<Pair<RelockPolicy, TextView>> = listOf(
        RelockPolicy.IMMEDIATE to b.relockImmediate,
        RelockPolicy.GRACE_10_SECONDS to b.relock10s,
        RelockPolicy.GRACE_15_SECONDS to b.relock15s,
        RelockPolicy.GRACE_30_SECONDS to b.relock30s,
        RelockPolicy.GRACE_60_SECONDS to b.relock60s,
        RelockPolicy.GRACE_5_MINUTES to b.relock5m,
        RelockPolicy.GRACE_15_MINUTES to b.relock15m,
        RelockPolicy.ON_SCREEN_OFF_ONLY to b.relockScreenOff,
    )

    private fun setupRelockPolicyPills() {
        val b = _binding ?: return
        for ((policy, view) in relockOptionViews(b)) {
            view.setOnClickListener { updateRelockPolicy(policy) }
        }
        renderRelockPolicyPills()
    }

    private fun updateRelockPolicy(policy: RelockPolicy) {
        prefManager.relockPolicy = policy
        renderRelockPolicyPills()
    }

    private fun renderRelockPolicyPills() {
        val b = _binding ?: return
        val active = prefManager.relockPolicy
        for ((policy, view) in relockOptionViews(b)) {
            stylePill(view, selected = active == policy)
        }
        b.relockPolicySummary.text = formatRelockSummary(active)
    }

    private fun formatRelockSummary(policy: RelockPolicy): String = when (policy) {
        RelockPolicy.IMMEDIATE -> getString(R.string.auth_relock_summary_immediate)
        RelockPolicy.ON_SCREEN_OFF_ONLY -> getString(R.string.auth_relock_summary_screen_off)
        RelockPolicy.GRACE_10_SECONDS ->
            getString(R.string.auth_relock_summary_timed, getString(R.string.auth_relock_duration_10s))
        RelockPolicy.GRACE_15_SECONDS ->
            getString(R.string.auth_relock_summary_timed, getString(R.string.auth_relock_duration_15s))
        RelockPolicy.GRACE_30_SECONDS ->
            getString(R.string.auth_relock_summary_timed, getString(R.string.auth_relock_duration_30s))
        RelockPolicy.GRACE_60_SECONDS ->
            getString(R.string.auth_relock_summary_timed, getString(R.string.auth_relock_duration_1m))
        RelockPolicy.GRACE_5_MINUTES ->
            getString(R.string.auth_relock_summary_timed, getString(R.string.auth_relock_duration_5m))
        RelockPolicy.GRACE_15_MINUTES ->
            getString(R.string.auth_relock_summary_timed, getString(R.string.auth_relock_duration_15m))
    }

    private fun stylePill(view: TextView, selected: Boolean) {
        val ctx = context ?: return
        view.isSelected = selected
        if (selected) {
            view.setBackgroundResource(R.drawable.bg_segmented_pill_selected)
            view.setTextColor(ctx.getColor(R.color.text_primary))
        } else {
            view.background = null
            view.setTextColor(ctx.getColor(R.color.text_secondary))
        }
    }

    private fun setupToggles() {
        val haptics = prefManager.isHapticFeedbackEnabled
        binding.biometricToggle.isHapticEnabled = haptics
        renderBiometricToggle()
        binding.biometricToggle.onCheckedChangeListener = { isChecked ->
            if (!updatingBiometricToggle) {
                onBiometricToggleChanged(isChecked)
            }
        }

        binding.winkToggle.isHapticEnabled = haptics
        binding.winkToggle.isChecked = prefManager.isWinkAnimationEnabled
        binding.winkToggle.onCheckedChangeListener = { isChecked ->
            prefManager.isWinkAnimationEnabled = isChecked
        }

        binding.hapticToggle.isHapticEnabled = haptics
        binding.hapticToggle.isChecked = haptics
        binding.hapticToggle.onCheckedChangeListener = { isChecked ->
            prefManager.isHapticFeedbackEnabled = isChecked
            binding.biometricToggle.isHapticEnabled = isChecked
            binding.winkToggle.isHapticEnabled = isChecked
            binding.hapticToggle.isHapticEnabled = isChecked
        }
    }

    private fun renderBiometricToggle() {
        val b = _binding ?: return
        val ctx = context ?: return
        val capability = BiometricAuthHelper.getCapability(ctx)
        updatingBiometricToggle = true
        when (capability) {
            BiometricCapability.AVAILABLE -> {
                b.biometricToggle.isEnabled = true
                b.biometricToggle.alpha = 1f
                b.biometricToggle.setChecked(prefManager.isBiometricUnlockEnabled, animate = false)
                b.biometricDesc.setText(R.string.auth_biometric_desc_available)
                b.biometricCard.isClickable = false
                b.biometricCard.setOnClickListener(null)
            }
            BiometricCapability.NONE_ENROLLED -> {
                b.biometricToggle.isEnabled = false
                b.biometricToggle.alpha = 0.45f
                b.biometricToggle.setChecked(false, animate = false)
                b.biometricDesc.setText(R.string.auth_biometric_desc_none_enrolled)
                b.biometricCard.isClickable = true
                b.biometricCard.setOnClickListener { openBiometricEnrollment() }
            }
            BiometricCapability.UNAVAILABLE -> {
                b.biometricToggle.isEnabled = false
                b.biometricToggle.alpha = 0.45f
                b.biometricToggle.setChecked(false, animate = false)
                b.biometricDesc.setText(R.string.auth_biometric_desc_unavailable)
                b.biometricCard.isClickable = false
                b.biometricCard.setOnClickListener(null)
            }
        }
        updatingBiometricToggle = false
    }

    private fun onBiometricToggleChanged(isChecked: Boolean) {
        if (!isChecked) {
            prefManager.isBiometricUnlockEnabled = false
            return
        }
        val act = activity ?: return
        if (BiometricAuthHelper.getCapability(act) != BiometricCapability.AVAILABLE) {
            renderBiometricToggle()
            return
        }
        // Revert visually until user confirms biometrics via the system prompt.
        setBiometricToggleChecked(checked = false, animate = false)
        activeBiometricPrompt?.cancelAuthentication()
        activeBiometricPrompt = BiometricAuthHelper.authenticate(
            activity = act,
            title = getString(R.string.auth_biometric_enable_title),
            subtitle = getString(R.string.auth_biometric_enable_subtitle),
            negativeButtonText = getString(R.string.biometric_prompt_negative),
            onSuccess = {
                activeBiometricPrompt = null
                prefManager.isBiometricUnlockEnabled = true
                if (_binding != null) {
                    setBiometricToggleChecked(checked = true, animate = true)
                }
            },
            onError = {
                activeBiometricPrompt = null
                if (_binding != null) {
                    setBiometricToggleChecked(checked = false, animate = false)
                }
            },
            onCancel = {
                activeBiometricPrompt = null
                if (_binding != null) {
                    setBiometricToggleChecked(checked = false, animate = false)
                }
            },
        )
    }

    private fun setBiometricToggleChecked(checked: Boolean, animate: Boolean) {
        val b = _binding ?: return
        updatingBiometricToggle = true
        b.biometricToggle.setChecked(checked, animate = animate)
        updatingBiometricToggle = false
    }

    private fun openBiometricEnrollment() {
        UnlockTracker.markAwaitingPermissionReturn()
        try {
            startActivity(BiometricAuthHelper.buildEnrollIntent())
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            } catch (_: Exception) {
                UnlockTracker.clearPermissionReturn()
            }
        }
    }

    private fun attemptChangePin() {
        if (isSaving) return

        val remainingLockoutMs = prefManager.lockoutManager.remainingLockoutMs()
        if (remainingLockoutMs > 0L) {
            showMessage(formatLockoutMessage(remainingLockoutMs), MessageTone.ERROR)
            return
        }

        val current = binding.currentPinInput.text?.toString().orEmpty()
        val newPin = binding.newPinInput.text?.toString().orEmpty()
        val confirm = binding.confirmPinInput.text?.toString().orEmpty()
        val expectedCurrentLength = prefManager.pinLength

        val validation = PinValidator.validatePinChange(
            currentPin = current,
            expectedCurrentLength = expectedCurrentLength,
            newPin = newPin,
            confirmPin = confirm,
            expectedNewLength = selectedNewPinLength,
        )
        if (validation is PinValidator.ValidationResult.Invalid) {
            val errMsg = when (validation.reason) {
                PinValidator.InvalidReason.INVALID_LENGTH -> {
                    if (current.length != expectedCurrentLength) {
                        getString(R.string.auth_err_current_length, expectedCurrentLength)
                    } else {
                        resources.getQuantityString(
                            R.plurals.auth_err_new_length,
                            selectedNewPinLength,
                            selectedNewPinLength,
                        )
                    }
                }
                PinValidator.InvalidReason.NON_DIGIT_CHARACTERS -> getString(R.string.auth_err_digits_only)
                PinValidator.InvalidReason.MISMATCH -> getString(R.string.auth_err_mismatch)
                PinValidator.InvalidReason.SAME_AS_CURRENT -> getString(R.string.auth_err_same_as_current)
            }
            showMessage(errMsg, MessageTone.ERROR)
            return
        }

        isSaving = true
        binding.btnSavePin.isEnabled = false
        binding.btnSavePin.alpha = 0.5f
        showMessage(getString(R.string.auth_verifying), MessageTone.INFO)

        viewLifecycleOwner.lifecycleScope.launch {
            var verified = false
            var saveError = false
            try {
                verified = withContext(Dispatchers.Default) {
                    prefManager.verifyPinAndUpgradeIfNeeded(current)
                }
                if (verified) {
                    withContext(Dispatchers.Default) {
                        prefManager.savePin(newPin)
                    }
                }
            } catch (_: Exception) {
                saveError = true
            } finally {
                isSaving = false
                _binding?.let { b ->
                    b.btnSavePin.isEnabled = true
                    b.btnSavePin.alpha = 1f
                }
            }

            if (_binding == null) return@launch

            when {
                saveError && verified -> {
                    showMessage(getString(R.string.auth_err_save_failed), MessageTone.ERROR)
                }
                verified -> {
                    prefManager.lockoutManager.resetOnSuccess()
                    syncInputMaxLengths()
                    showMessage(getString(R.string.auth_pin_changed), MessageTone.SUCCESS)
                    clearPinInputs()
                }
                else -> {
                    when (val outcome = prefManager.lockoutManager.recordFailedAttempt()) {
                        is LockoutOutcome.LockedOut -> {
                            showMessage(formatLockoutMessage(outcome.durationMs), MessageTone.ERROR)
                        }
                        is LockoutOutcome.Failed -> {
                            showMessage(
                                resources.getQuantityString(
                                    R.plurals.auth_err_wrong_current,
                                    outcome.attemptsRemaining,
                                    outcome.attemptsRemaining,
                                ),
                                MessageTone.ERROR,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun clearPinInputs() {
        _binding?.let { b ->
            b.currentPinInput.text?.clear()
            b.newPinInput.text?.clear()
            b.confirmPinInput.text?.clear()
        }
    }

    private fun formatLockoutMessage(durationMs: Long): String {
        val totalSecs = (durationMs / 1000L).toInt().coerceAtLeast(1)
        val formatted = if (totalSecs >= 60) {
            getString(R.string.pin_duration_minutes, totalSecs / 60, totalSecs % 60)
        } else {
            getString(R.string.pin_duration_seconds, totalSecs)
        }
        return getString(R.string.pin_lockout_countdown, formatted)
    }

    private fun showMessage(text: String, tone: MessageTone) {
        val ctx = context ?: return
        val b = _binding ?: return
        b.changePinMessage.text = text
        when (tone) {
            MessageTone.ERROR -> {
                b.changePinMessage.setTextColor(ctx.getColor(R.color.error))
                b.changePinMessage.setBackgroundResource(R.drawable.bg_error_red)
            }
            MessageTone.INFO -> {
                b.changePinMessage.setTextColor(ctx.getColor(R.color.accent_orange))
                b.changePinMessage.setBackgroundResource(R.drawable.bg_error_orange)
            }
            MessageTone.SUCCESS -> {
                b.changePinMessage.setTextColor(ctx.getColor(R.color.accent_green))
                b.changePinMessage.setBackgroundResource(R.drawable.bg_status_green)
            }
        }
        b.changePinMessage.visibility = View.VISIBLE
    }
}
