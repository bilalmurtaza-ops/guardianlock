package com.guardianlock.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.CountDownTimer
import android.view.View
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager

class PinSetupActivity : AppCompatActivity() {

    private lateinit var prefManager: PreferenceManager
    private lateinit var titleText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var pinDotsContainer: LinearLayout
    private lateinit var errorContainer: LinearLayout
    private lateinit var errorText: TextView

    private val pinDots = mutableListOf<ImageView>()
    private var currentPin = StringBuilder()
    private var firstPin: String? = null
    private var isConfirmMode = false
    private var isVerifyMode = false
    private var isVerifying = false
    private var lockoutTimer: CountDownTimer? = null

    private val numPadIds = listOf(
        R.id.btn0, R.id.btn1, R.id.btn2, R.id.btn3, R.id.btn4,
        R.id.btn5, R.id.btn6, R.id.btn7, R.id.btn8, R.id.btn9,
        R.id.btnDelete
    )

    companion object {
        private const val MAX_PIN_LENGTH = 4
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Prevent screenshots for security
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        setContentView(R.layout.activity_pin_setup)

        prefManager = PreferenceManager(this)

        initViews()
        setupNumPad()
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
        if (isVerifyMode) {
            val lockoutUntil = prefManager.lockoutUntil
            if (System.currentTimeMillis() < lockoutUntil) {
                startLockoutCountdown(lockoutUntil)
            }
        }
    }

    override fun onDestroy() {
        lockoutTimer?.cancel()
        pinDotsContainer.handler?.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun initViews() {
        titleText = findViewById(R.id.titleText)
        subtitleText = findViewById(R.id.subtitleText)
        pinDotsContainer = findViewById(R.id.pinDotsContainer)
        errorContainer = findViewById(R.id.errorContainer)
        errorText = findViewById(R.id.errorText)

        for (i in 0 until MAX_PIN_LENGTH) {
            val dot = pinDotsContainer.getChildAt(i) as ImageView
            pinDots.add(dot)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupNumPad() {
        val buttonIds = listOf(
            R.id.btn0, R.id.btn1, R.id.btn2, R.id.btn3, R.id.btn4,
            R.id.btn5, R.id.btn6, R.id.btn7, R.id.btn8, R.id.btn9
        )

        for (id in buttonIds) {
            val btn = findViewById<TextView>(id)
            btn.setOnTouchListener(ElasticTouchListener(
                onDown = { if (prefManager.isHapticFeedbackEnabled) HapticEngine.keyTap(this) }
            ) {
                onNumberPressed(btn.text.toString())
            })
        }

        findViewById<View>(R.id.btnDelete).setOnTouchListener(
            ElasticTouchListener(onDown = { if (prefManager.isHapticFeedbackEnabled) HapticEngine.deleteTap(this) }) { onDeletePressed() }
        )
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
                    resetPin()
                    errorContainer.visibility = View.INVISIBLE
                } else {
                    finish()
                }
            }
        })
    }

    private fun onNumberPressed(number: String) {
        if (currentPin.length >= MAX_PIN_LENGTH) return
        if (isVerifying) return

        // Block input during lockout (verify mode only)
        if (isVerifyMode && System.currentTimeMillis() < prefManager.lockoutUntil) {
            startLockoutCountdown(prefManager.lockoutUntil)
            return
        }

        currentPin.append(number)
        updateDots()

        if (currentPin.length == MAX_PIN_LENGTH) {
            pinDotsContainer.postDelayed({ onPinComplete() }, 200)
        }
    }

    private fun onDeletePressed() {
        if (currentPin.isEmpty()) return
        if (isVerifying) return
        currentPin.deleteCharAt(currentPin.length - 1)
        updateDots()
        errorContainer.visibility = View.INVISIBLE
    }

    private fun updateDots() {
        for (i in 0 until MAX_PIN_LENGTH) {
            if (i < currentPin.length) {
                pinDots[i].setImageResource(R.drawable.pin_dot_filled)
            } else {
                pinDots[i].setImageResource(R.drawable.pin_dot_empty)
            }
        }
    }

    private fun onPinComplete() {
        if (isVerifying) return
        if (isFinishing || isDestroyed) return

        val pin = currentPin.toString()
        if (pin.length != MAX_PIN_LENGTH) return

        when {
            isVerifyMode -> verifyExistingPin(pin)
            isConfirmMode -> confirmNewPin(pin)
            else -> {
                // First entry of new PIN
                firstPin = pin
                isConfirmMode = true
                titleText.text = "Confirm PIN"
                subtitleText.text = "Enter the same PIN again"
                resetPin()
            }
        }
    }

    private fun verifyExistingPin(pin: String) {
        // Check lockout before starting verification
        val lockoutUntil = prefManager.lockoutUntil
        if (System.currentTimeMillis() < lockoutUntil) {
            startLockoutCountdown(lockoutUntil)
            resetPin()
            return
        }

        isVerifying = true
        setNumPadEnabled(false)

        // Run PBKDF2 off the main thread to prevent ANR
        Thread {
            val isCorrect = try {
                prefManager.verifyPin(pin)
            } catch (_: Exception) {
                false
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isVerifying = false

                if (isCorrect) {
                    prefManager.failedAttempts = 0
                    navigateToMain()
                } else {
                    handleFailedAttempt()
                }
            }
        }.start()
    }

    private fun handleFailedAttempt() {
        val attempts = prefManager.failedAttempts + 1
        prefManager.failedAttempts = attempts

        when {
            attempts >= 10 -> {
                val until = System.currentTimeMillis() + 300_000
                prefManager.lockoutUntil = until
                startLockoutCountdown(until)
            }
            attempts >= 5 -> {
                val until = System.currentTimeMillis() + 30_000
                prefManager.lockoutUntil = until
                startLockoutCountdown(until)
            }
            else -> {
                showError("Wrong PIN. ${5 - attempts} attempts remaining")
                setNumPadEnabled(true)
            }
        }
        shakeAndReset()
    }

    private fun startLockoutCountdown(lockoutUntil: Long) {
        lockoutTimer?.cancel()
        setNumPadEnabled(false)
        resetPin()

        val remaining = lockoutUntil - System.currentTimeMillis()
        if (remaining <= 0) {
            errorContainer.visibility = View.INVISIBLE
            setNumPadEnabled(true)
            return
        }

        lockoutTimer = object : CountDownTimer(remaining, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                val secs = (millisUntilFinished / 1000).toInt() + 1
                showError("Too many attempts. Try again in ${secs}s", isWarning = true)
            }

            override fun onFinish() {
                errorContainer.visibility = View.INVISIBLE
                setNumPadEnabled(true)
            }
        }.start()
    }

    private fun setNumPadEnabled(enabled: Boolean) {
        val alpha = if (enabled) 1f else 0.4f
        for (id in numPadIds) {
            findViewById<View>(id)?.let {
                it.isEnabled = enabled
                it.alpha = alpha
            }
        }
    }

    private fun confirmNewPin(pin: String) {
        if (pin == firstPin) {
            prefManager.savePin(pin)
            navigateToMain()
        } else {
            showError("PINs don't match. Try again")
            firstPin = null
            isConfirmMode = false
            titleText.text = "Create PIN"
            subtitleText.text = "Set a 4-digit PIN to protect your apps"
            shakeAndReset()
        }
    }

    private fun showError(message: String, isWarning: Boolean = false) {
        errorText.text = message
        if (isWarning) {
            errorText.setTextColor(getColor(R.color.accent_orange))
            errorContainer.setBackgroundResource(R.drawable.bg_error_orange)
        } else {
            errorText.setTextColor(getColor(R.color.error))
            errorContainer.setBackgroundResource(R.drawable.bg_error_red)
        }
        errorContainer.visibility = View.VISIBLE
    }

    private fun shakeAndReset() {
        val shake = AnimationUtils.loadAnimation(this, R.anim.shake)
        pinDotsContainer.startAnimation(shake)

        if (prefManager.isHapticFeedbackEnabled) HapticEngine.error(this)

        pinDotsContainer.postDelayed({ resetPin() }, 300)
    }

    private fun resetPin() {
        currentPin.clear()
        updateDots()
    }

    private fun navigateToMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
