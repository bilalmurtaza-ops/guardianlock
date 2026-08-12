package com.guardianlock.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager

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
        prefManager = PreferenceManager(requireContext())

        currentPinInput = view.findViewById(R.id.currentPinInput)
        newPinInput = view.findViewById(R.id.newPinInput)
        confirmPinInput = view.findViewById(R.id.confirmPinInput)
        messageContainer = view.findViewById(R.id.changePinMessageContainer)
        message = view.findViewById(R.id.changePinMessage)
        btnSave = view.findViewById(R.id.btnSavePin)
        winkToggle = view.findViewById(R.id.winkToggle)
        hapticToggle = view.findViewById(R.id.hapticToggle)

        // --- Wink toggle ---
        winkToggle.isChecked = prefManager.isWinkAnimationEnabled
        winkToggle.onCheckedChangeListener = { isChecked ->
            prefManager.isWinkAnimationEnabled = isChecked
        }

        // --- Haptic feedback toggle ---
        hapticToggle.isChecked = prefManager.isHapticFeedbackEnabled
        hapticToggle.onCheckedChangeListener = { isChecked ->
            prefManager.isHapticFeedbackEnabled = isChecked
        }

        // --- Change PIN ---
        btnSave.setOnClickListener { attemptChangePIN() }
    }

    private fun attemptChangePIN() {
        if (isSaving) return

        val current = currentPinInput.text.toString()
        val newPin = newPinInput.text.toString()
        val confirm = confirmPinInput.text.toString()

        // Validate inputs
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

        // Run PBKDF2 verification off the main thread
        Thread {
            val isCorrect = try {
                prefManager.verifyPin(current)
            } catch (_: Exception) {
                false
            }

            if (isCorrect) {
                // Save new PIN (also does fresh salt + PBKDF2 hash)
                prefManager.savePin(newPin)
            }

            val ctx = context ?: return@Thread
            requireActivity().runOnUiThread {
                isSaving = false
                btnSave.isEnabled = true
                btnSave.alpha = 1f

                if (isCorrect) {
                    showMessage("PIN changed successfully", isError = false)
                    currentPinInput.text.clear()
                    newPinInput.text.clear()
                    confirmPinInput.text.clear()
                } else {
                    showMessage("Current PIN is incorrect", isError = true)
                }
            }
        }.start()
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

    private fun springBounce(view: View) {
        view.animate().cancel()
        view.animate()
            .scaleX(0.9f)
            .scaleY(0.9f)
            .setDuration(100)
            .withEndAction {
                view.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .setInterpolator(android.view.animation.OvershootInterpolator())
                    .setDuration(200)
                    .start()
            }
            .start()
    }
}
