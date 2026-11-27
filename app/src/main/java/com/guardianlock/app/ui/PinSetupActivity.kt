package com.guardianlock.app.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.UnlockTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PinSetupActivity : AppCompatActivity() {

    private companion object {
        const val STATE_FIRST_PIN = "state_first_pin"
        const val STATE_CONFIRM_MODE = "state_confirm_mode"
    }

    private lateinit var prefManager: PreferenceManager
    private lateinit var pinPad: PinPadController
    private lateinit var titleText: TextView
    private lateinit var subtitleText: TextView

    private var firstPin: String? = null
    private var isConfirmMode = false
    private var isVerifyMode = false
    private var isSavingPin = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        // Prevent screenshots for security
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        setContentView(R.layout.activity_pin_setup)

        val rootScroll = findViewById<View>(R.id.setupRootScroll)
        ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        prefManager = PreferenceManager.getInstance(this)
        titleText = findViewById(R.id.titleText)
        subtitleText = findViewById(R.id.subtitleText)

        isVerifyMode = prefManager.isSetupComplete
        if (!isVerifyMode && savedInstanceState != null) {
            firstPin = savedInstanceState.getString(STATE_FIRST_PIN)
            isConfirmMode = savedInstanceState.getBoolean(STATE_CONFIRM_MODE, false)
        }

        pinPad = PinPadController(
            context = this,
            rootView = rootScroll,
            scope = lifecycleScope,
            prefManager = prefManager,
            lockoutGateEnabled = { isVerifyMode },
            completeDelayMs = if (isVerifyMode) 0L else 70L,
            isHostAlive = { !isFinishing && !isDestroyed },
            onPinEntered = ::onPinEntered
        )
        pinPad.setupNumPad()
        setupBackHandler()

        when {
            isVerifyMode -> {
                titleText.text = "Enter PIN"
                subtitleText.text = "Enter your PIN to continue"
            }
            isConfirmMode -> {
                titleText.text = "Confirm PIN"
                subtitleText.text = "Enter the same PIN again"
            }
            else -> {
                titleText.text = "Create PIN"
                subtitleText.text = "Set a 4-digit PIN to protect your apps"
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!isVerifyMode) {
            outState.putString(STATE_FIRST_PIN, firstPin)
            outState.putBoolean(STATE_CONFIRM_MODE, isConfirmMode)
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
        if (isSavingPin) return
        when {
            isVerifyMode -> pinPad.verifyStoredPin(pin, onSuccess = ::navigateToMain)
            isConfirmMode -> confirmNewPin(pin)
            else -> {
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
            isSavingPin = true
            lifecycleScope.launch {
                withContext(Dispatchers.Default) {
                    prefManager.savePin(pin)
                }
                if (!isFinishing && !isDestroyed) {
                    navigateToMain()
                }
            }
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
        UnlockTracker.isSelfUnlocked = true
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
