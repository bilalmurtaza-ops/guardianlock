package com.guardianlock.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.content.Context
import android.app.usage.UsageStatsManager
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.UnlockTracker

class LockScreenActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
        private const val MAX_PIN_LENGTH = 4
    }

    private lateinit var prefManager: PreferenceManager
    private lateinit var pinDotsContainer: LinearLayout
    private lateinit var errorContainer: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var appNameText: TextView
    private lateinit var appIconView: ImageView

    private val pinDots = mutableListOf<ImageView>()
    private var currentPin = StringBuilder()
    private var lockedPackageName: String? = null
    private var isVerifying = false
    private var lockoutTimer: CountDownTimer? = null
    private lateinit var welcomeOverlay: WelcomeAnimationView
    private var pinCompleteToken = 0  // guards stale postDelayed runnables
    private var isUnlocking = false
    private var allowClose = false
    private val relaunchHandler = Handler(Looper.getMainLooper())
    private val relaunchRunnable = Runnable {
        val pkg = lockedPackageName ?: return@Runnable
        if (isFinishing || isDestroyed || isUnlocking || allowClose) return@Runnable
        if (getLikelyForegroundPackage() != pkg) return@Runnable
        startActivity(
            Intent(this, LockScreenActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_PACKAGE_NAME, pkg)
            }
        )
    }

    private val numPadIds = listOf(
        R.id.btn0, R.id.btn1, R.id.btn2, R.id.btn3, R.id.btn4,
        R.id.btn5, R.id.btn6, R.id.btn7, R.id.btn8, R.id.btn9,
        R.id.btnDelete
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Prevent screenshots
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        setContentView(R.layout.activity_lock_screen)

        // Attach the welcome-animation overlay on top of all content
        welcomeOverlay = WelcomeAnimationView(this)
        window.decorView.findViewById<FrameLayout>(android.R.id.content)
            .addView(
                welcomeOverlay,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

        prefManager = PreferenceManager(this)
        lockedPackageName = intent.getStringExtra(EXTRA_PACKAGE_NAME)

        if (lockedPackageName == null) {
            finish()
            return
        }

        initViews()
        setupNumPad()
        setupBackHandler()
        displayAppInfo()
    }

    override fun onResume() {
        super.onResume()
        // If still in lockout, start the real-time countdown
        val lockoutUntil = prefManager.lockoutUntil
        if (System.currentTimeMillis() < lockoutUntil) {
            startLockoutCountdown(lockoutUntil)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        lockedPackageName = intent.getStringExtra(EXTRA_PACKAGE_NAME)
        if (lockedPackageName == null) {
            finish()
            return
        }
        isUnlocking = false
        allowClose = false
        isVerifying = false
        pinCompleteToken++          // invalidate any pending postDelayed

        // Cancel any in-progress wink animation and restore keypad visibility
        welcomeOverlay.cancel()
        welcomeOverlay.alpha = 1f
        window.decorView.findViewById<FrameLayout>(android.R.id.content)
            .getChildAt(0)?.visibility = View.VISIBLE

        resetPin()
        displayAppInfo()
        errorContainer.visibility = View.INVISIBLE
        setNumPadEnabled(true)
    }

    override fun onDestroy() {
        lockoutTimer?.cancel()
        relaunchHandler.removeCallbacks(relaunchRunnable)
        pinDotsContainer.handler?.removeCallbacksAndMessages(null)
        welcomeOverlay.cancel()
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        relaunchHandler.removeCallbacks(relaunchRunnable)
        if (!isFinishing && !isDestroyed && !isUnlocking && !allowClose) {
            relaunchHandler.postDelayed(relaunchRunnable, 200)
        }
    }

    private fun initViews() {
        pinDotsContainer = findViewById(R.id.pinDotsContainer)
        errorContainer = findViewById(R.id.errorContainer)
        errorText = findViewById(R.id.errorText)
        appNameText = findViewById(R.id.appNameText)
        appIconView = findViewById(R.id.appIconView)

        for (i in 0 until MAX_PIN_LENGTH) {
            val dot = pinDotsContainer.getChildAt(i) as ImageView
            pinDots.add(dot)
        }
    }

    private fun displayAppInfo() {
        try {
            val pm = packageManager
            val appInfo = pm.getApplicationInfo(lockedPackageName!!, 0)
            val appName = pm.getApplicationLabel(appInfo).toString()
            appNameText.text = appName
            appIconView.setImageDrawable(pm.getApplicationIcon(appInfo))
        } catch (e: Exception) {
            appNameText.text = "Locked App"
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
                // Go home — don't let user back into the locked app
                allowClose = true
                val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                startActivity(homeIntent)
                finish()
            }
        })
    }

    private fun onNumberPressed(number: String) {
        if (currentPin.length >= MAX_PIN_LENGTH) return
        if (isVerifying) return

        // Block input during lockout
        if (System.currentTimeMillis() < prefManager.lockoutUntil) {
            startLockoutCountdown(prefManager.lockoutUntil)
            return
        }

        currentPin.append(number)
        updateDots()

        if (currentPin.length == MAX_PIN_LENGTH) {
            val token = ++pinCompleteToken
            pinDotsContainer.postDelayed({
                if (token == pinCompleteToken) onPinComplete()
            }, 200)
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
                    isUnlocking = true
                    prefManager.failedAttempts = 0
                    lockedPackageName?.let { UnlockTracker.unlock(it) }
                    if (prefManager.isWinkAnimationEnabled) {
                        // Hide the keypad immediately so it never bleeds through the overlay fade-out
                        window.decorView.findViewById<FrameLayout>(android.R.id.content)
                            .getChildAt(0)?.visibility = View.INVISIBLE
                        val finishToken = pinCompleteToken
                        welcomeOverlay.play {
                            if (!isFinishing && !isDestroyed && pinCompleteToken == finishToken) finish()
                        }
                    } else {
                        finish()
                    }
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

    private fun getLikelyForegroundPackage(): String? {
        return try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            val now = System.currentTimeMillis()
            usm?.queryUsageStats(UsageStatsManager.INTERVAL_BEST, now - 3000, now)
                ?.maxByOrNull { it.lastTimeUsed }
                ?.packageName
        } catch (_: Exception) {
            null
        }
    }
}
