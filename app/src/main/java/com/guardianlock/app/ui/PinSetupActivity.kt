package com.guardianlock.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager

class PinSetupActivity : AppCompatActivity() {

    private lateinit var prefManager: PreferenceManager
    private lateinit var pinPad: PinPadController
    private lateinit var titleText: TextView
    private lateinit var subtitleText: TextView

    private var firstPin: String? = null
    private var isConfirmMode = false
    private var isVerifyMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Prevent screenshots for security
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        setContentView(R.layout.activity_pin_setup)

        prefManager = PreferenceManager(this)
        titleText = findViewById(R.id.titleText)
        subtitleText = findViewById(R.id.subtitleText)

        pinPad = PinPadController(
            activity = this,
            prefManager = prefManager,
            lockoutGateEnabled = { isVerifyMode },
            onPinEntered = { pin -> onPinEntered(pin) }
        )
        pinPad.setupNumPad()
        setupBackHandler()

        if (prefManager.isSetupComplete) {
            isVerifyMode = true
            titleText.text = "Enter PIN"
            subtitleText.text = "Enter your PIN to continue"
        } else {
            titleText.text = "Create PIN"
            subtitleText.text = "Set a 4-digit PIN to protect your apps"
        }
    }

    override fun onResume() {
        super.onResume()
        if (isVerifyMode) pinPad.resumeLockoutCountdownIfNeeded()
    }

    override fun onDestroy() {
        pinPad.destroy()
        super.onDestroy()
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isVerifyMode) {
                    // Go home instead of back
                    val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_HOME)
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    startActivity(homeIntent)
                } else if (isConfirmMode) {
                    isConfirmMode = false
                    firstPin = null
                    titleText.text = "Create PIN"
                    subtitleText.text = "Set a 4-digit PIN to protect your apps"
                    pinPad.resetPin()
                    pinPad.hideError()
                } else {
                    finish()
                }
            }
        })
    }

    private fun onPinEntered(pin: String) {
        when {
            isVerifyMode -> pinPad.verifyStoredPin(pin, onSuccess = ::navigateToMain)
            isConfirmMode -> confirmNewPin(pin)
            else -> {
                // First entry of new PIN
                firstPin = pin
                isConfirmMode = true
                titleText.text = "Confirm PIN"
                subtitleText.text = "Enter the same PIN again"
                pinPad.resetPin()
            }
        }
    }

    private fun confirmNewPin(pin: String) {
        if (pin == firstPin) {
            prefManager.savePin(pin)
            navigateToMain()
        } else {
            pinPad.showError("PINs don't match. Try again")
            firstPin = null
            isConfirmMode = false
            titleText.text = "Create PIN"
            subtitleText.text = "Set a 4-digit PIN to protect your apps"
            pinPad.shakeAndReset()
        }
    }

    private fun navigateToMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
