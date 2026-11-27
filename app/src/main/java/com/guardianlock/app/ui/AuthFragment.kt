package com.guardianlock.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.LockoutPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AuthFragment : Fragment() {

    private lateinit var prefManager: PreferenceManager
    private lateinit var currentPinInput: EditText
    private lateinit var newPinInput: EditText
    private lateinit var confirmPinInput: EditText
    private lateinit var messageContainer: LinearLayout
    private lateinit var message: TextView
    private lateinit var btnSave: View
    private lateinit var winkToggle: PremiumToggle
    private lateinit var hapticToggle: PremiumToggle

    private var isSaving = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_auth, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefManager = PreferenceManager.getInstance(requireContext())

        currentPinInput = view.findViewById(R.id.currentPinInput)
        newPinInput = view.findViewById(R.id.newPinInput)
        confirmPinInput = view.findViewById(R.id.confirmPinInput)
        messageContainer = view.findViewById(R.id.changePinMessageContainer)
        message = view.findViewById(R.id.changePinMessage)
        btnSave = view.findViewById(R.id.btnSavePin)
        winkToggle = view.findViewById(R.id.winkToggle)
        hapticToggle = view.findViewById(R.id.hapticToggle)

        winkToggle.isChecked = prefManager.isWinkAnimationEnabled
        winkToggle.onCheckedChangeListener = { isChecked ->
            prefManager.isWinkAnimationEnabled = isChecked
        }

        hapticToggle.isChecked = prefManager.isHapticFeedbackEnabled
        hapticToggle.onCheckedChangeListener = { isChecked ->
            prefManager.isHapticFeedbackEnabled = isChecked
        }

        btnSave.setOnClickListener { attemptChangePIN() }
    }

    private fun attemptChangePIN() {
        if (isSaving) return

        val remainingLockoutMs = (prefManager.lockoutUntil - System.currentTimeMillis())
            .coerceAtMost(LockoutPolicy.LONG_LOCKOUT_MS)
        if (remainingLockoutMs > 0L) {
            val secs = (remainingLockoutMs / 1000L).toInt() + 1
            showMessage("Too many attempts. Try again in ${secs}s", isError = true)
            return
        }

        val current = currentPinInput.text.toString()
        val newPin = newPinInput.text.toString()
        val confirm = confirmPinInput.text.toString()

        if (current.length != 4) {
            showMessage("Enter your current 4-digit PIN", isError = true)
            return
        }
        if (newPin.length != 4) {
            showMessage("New PIN must be 4 digits", isError = true)
            return
        }
        if (newPin != confirm) {
            showMessage("PINs do not match", isError = true)
            return
        }
        if (newPin == current) {
            showMessage("New PIN must be different from current", isError = true)
            return
        }

        isSaving = true
        btnSave.isEnabled = false
        btnSave.alpha = 0.5f
        showMessage("Verifying…", isError = false)

        viewLifecycleOwner.lifecycleScope.launch {
            val isCorrect = try {
                withContext(Dispatchers.Default) {
                    val ok = prefManager.verifyPin(current)
                    if (ok) {
                        prefManager.savePin(newPin)
                    }
                    ok
                }
            } catch (_: Exception) {
                false
            }

            isSaving = false
            btnSave.isEnabled = true
            btnSave.alpha = 1f

            if (isCorrect) {
                prefManager.failedAttempts = 0
                prefManager.lockoutUntil = 0L
                showMessage("PIN changed successfully", isError = false)
                currentPinInput.text.clear()
                newPinInput.text.clear()
                confirmPinInput.text.clear()
            } else {
                val attempts = prefManager.failedAttempts + 1
                prefManager.failedAttempts = attempts
                val lockoutMs = LockoutPolicy.lockoutDurationMs(attempts)
                if (lockoutMs != null) {
                    prefManager.lockoutUntil = System.currentTimeMillis() + lockoutMs
                    val secs = (lockoutMs / 1000L).toInt()
                    showMessage("Too many attempts. Try again in ${secs}s", isError = true)
                } else {
                    val remaining = LockoutPolicy.ATTEMPTS_FOR_SHORT_LOCKOUT - attempts
                    showMessage("Current PIN is incorrect ($remaining left)", isError = true)
                }
            }
        }
    }

    private fun showMessage(text: String, isError: Boolean) {
        message.text = text
        val ctx = requireContext()
        if (isError) {
            message.setTextColor(ctx.getColor(R.color.error))
            messageContainer.setBackgroundResource(R.drawable.bg_error_red)
        } else if (text.contains("Verifying", ignoreCase = true)) {
            message.setTextColor(ctx.getColor(R.color.accent_orange))
            messageContainer.setBackgroundResource(R.drawable.bg_error_orange)
        } else {
            message.setTextColor(ctx.getColor(R.color.accent_green))
            messageContainer.setBackgroundResource(R.drawable.bg_status_green)
        }
        messageContainer.visibility = View.VISIBLE
    }
}
