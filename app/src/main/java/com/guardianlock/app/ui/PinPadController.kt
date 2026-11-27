package com.guardianlock.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.CountDownTimer
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.LockoutPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Host-agnostic 4-digit PIN pad controller shared across [LockOverlayController],
 * [LockScreenActivity], and [PinSetupActivity].
 */
class PinPadController(
    private val context: Context,
    rootView: View,
    private val scope: CoroutineScope,
    private val prefManager: PreferenceManager,
    private val lockoutGateEnabled: () -> Boolean = { true },
    private val completeDelayMs: Long = 0L,
    private val isHostAlive: () -> Boolean = { true },
    private val onPinEntered: (String) -> Unit
) {

    companion object {
        const val MAX_PIN_LENGTH = 4
    }

    private val pinDotsContainer: LinearLayout = rootView.findViewById(R.id.pinDotsContainer)
    private val errorContainer: LinearLayout = rootView.findViewById(R.id.errorContainer)
    private val errorText: TextView = rootView.findViewById(R.id.errorText)

    private val pinDots: List<ImageView> = (0 until MAX_PIN_LENGTH).map {
        pinDotsContainer.getChildAt(it) as ImageView
    }

    private val digitButtons: List<TextView> = listOf(
        R.id.btn0, R.id.btn1, R.id.btn2, R.id.btn3, R.id.btn4,
        R.id.btn5, R.id.btn6, R.id.btn7, R.id.btn8, R.id.btn9
    ).map { rootView.findViewById(it) }

    private val deleteButton: View = rootView.findViewById(R.id.btnDelete)
    private val allPadViews: List<View> = digitButtons + deleteButton

    private val currentPin = StringBuilder(MAX_PIN_LENGTH)
    private var isVerifying = false
    private var lockoutTimer: CountDownTimer? = null
    private var verifyJob: Job? = null
    private var pendingCompleteRunnable: Runnable? = null
    private var pendingShakeResetRunnable: Runnable? = null
    private var pinCompleteToken = 0

    @SuppressLint("ClickableViewAccessibility")
    fun setupNumPad() {
        for (btn in digitButtons) {
            val digit = btn.text.toString()
            btn.setOnTouchListener(
                ElasticTouchListener(
                    onDown = { if (prefManager.isHapticFeedbackEnabled) HapticEngine.keyTap(context) }
                ) {
                    onNumberPressed(digit)
                }
            )
        }
        deleteButton.setOnTouchListener(
            ElasticTouchListener(
                onDown = { if (prefManager.isHapticFeedbackEnabled) HapticEngine.deleteTap(context) }
            ) {
                onDeletePressed()
            }
        )
    }

    fun resumeLockoutCountdownIfNeeded() {
        val until = prefManager.lockoutUntil
        if (System.currentTimeMillis() < until) {
            startLockoutCountdown(until)
        } else {
            lockoutTimer?.cancel()
            lockoutTimer = null
            if (!isVerifying) setNumPadEnabled(true)
        }
    }

    fun resetForNewEntry() {
        pinCompleteToken++
        verifyJob?.cancel()
        verifyJob = null
        lockoutTimer?.cancel()
        lockoutTimer = null
        clearPendingRunnables()
        isVerifying = false
        resetPin()
        hideError()
        setNumPadEnabled(true)
    }

    fun destroy() {
        pinCompleteToken++
        verifyJob?.cancel()
        verifyJob = null
        lockoutTimer?.cancel()
        lockoutTimer = null
        clearPendingRunnables()
    }

    private fun clearPendingRunnables() {
        pendingCompleteRunnable?.let { pinDotsContainer.removeCallbacks(it) }
        pendingCompleteRunnable = null
        pendingShakeResetRunnable?.let { pinDotsContainer.removeCallbacks(it) }
        pendingShakeResetRunnable = null
    }

    fun verifyStoredPin(pin: String, onSuccess: () -> Unit) {
        val lockoutUntil = prefManager.lockoutUntil
        if (System.currentTimeMillis() < lockoutUntil) {
            startLockoutCountdown(lockoutUntil)
            resetPin()
            return
        }

        isVerifying = true
        setNumPadEnabled(false)
        val sessionToken = pinCompleteToken

        verifyJob?.cancel()
        verifyJob = scope.launch {
            val isCorrect = try {
                withContext(Dispatchers.Default) { prefManager.verifyPin(pin) }
            } catch (_: Exception) {
                false
            }

            if (!isHostAlive() || sessionToken != pinCompleteToken) return@launch
            isVerifying = false

            if (isCorrect) {
                prefManager.failedAttempts = 0
                prefManager.lockoutUntil = 0L
                onSuccess()
            } else {
                handleFailedAttempt()
            }
        }
    }

    val entrySessionToken: Int get() = pinCompleteToken

    fun isEntrySessionCurrent(token: Int): Boolean = token == pinCompleteToken

    fun resetPin() {
        currentPin.clear()
        updateDots()
    }

    fun hideError() {
        errorContainer.visibility = View.INVISIBLE
    }

    fun showError(message: String, isWarning: Boolean = false) {
        errorText.text = message
        if (isWarning) {
            errorText.setTextColor(context.getColor(R.color.accent_orange))
            errorContainer.setBackgroundResource(R.drawable.bg_error_orange)
        } else {
            errorText.setTextColor(context.getColor(R.color.error))
            errorContainer.setBackgroundResource(R.drawable.bg_error_red)
        }
        errorContainer.visibility = View.VISIBLE
    }

    fun shakeAndReset() {
        val token = pinCompleteToken
        val shake = AnimationUtils.loadAnimation(context, R.anim.shake)
        pinDotsContainer.startAnimation(shake)
        if (prefManager.isHapticFeedbackEnabled) HapticEngine.error(context)
        pendingShakeResetRunnable?.let { pinDotsContainer.removeCallbacks(it) }
        val runnable = Runnable {
            if (token == pinCompleteToken && isHostAlive()) {
                resetPin()
            }
        }
        pendingShakeResetRunnable = runnable
        pinDotsContainer.postDelayed(runnable, 300L)
    }

    // ── Private ──────────────────────────────────────────────────────────

    private fun onNumberPressed(number: String) {
        if (currentPin.length >= MAX_PIN_LENGTH || isVerifying) return

        if (lockoutGateEnabled() && System.currentTimeMillis() < prefManager.lockoutUntil) {
            startLockoutCountdown(prefManager.lockoutUntil)
            return
        }

        currentPin.append(number)
        updateDots()

        if (currentPin.length == MAX_PIN_LENGTH) {
            val token = ++pinCompleteToken
            val pin = currentPin.toString()
            if (completeDelayMs <= 0L) {
                onPinEntered(pin)
            } else {
                pendingCompleteRunnable?.let { pinDotsContainer.removeCallbacks(it) }
                val runnable = Runnable {
                    if (token != pinCompleteToken || !isHostAlive() || isVerifying) return@Runnable
                    if (currentPin.length == MAX_PIN_LENGTH) {
                        onPinEntered(currentPin.toString())
                    }
                }
                pendingCompleteRunnable = runnable
                pinDotsContainer.postDelayed(runnable, completeDelayMs)
            }
        }
    }

    private fun onDeletePressed() {
        if (currentPin.isEmpty() || isVerifying) return
        currentPin.deleteCharAt(currentPin.length - 1)
        updateDots()
        hideError()
    }

    private fun updateDots() {
        for (i in 0 until MAX_PIN_LENGTH) {
            pinDots[i].setImageResource(
                if (i < currentPin.length) R.drawable.pin_dot_filled else R.drawable.pin_dot_empty
            )
        }
    }

    private fun handleFailedAttempt() {
        val attempts = prefManager.failedAttempts + 1
        prefManager.failedAttempts = attempts

        val lockoutMs = LockoutPolicy.lockoutDurationMs(attempts)
        if (lockoutMs != null) {
            val until = System.currentTimeMillis() + lockoutMs
            prefManager.lockoutUntil = until
            startLockoutCountdown(until)
        } else {
            val remaining = LockoutPolicy.ATTEMPTS_FOR_SHORT_LOCKOUT - attempts
            showError("Wrong PIN. $remaining attempt${if (remaining == 1) "" else "s"} remaining")
            setNumPadEnabled(true)
        }
        shakeAndReset()
    }

    private fun startLockoutCountdown(lockoutUntil: Long) {
        lockoutTimer?.cancel()
        setNumPadEnabled(false)
        resetPin()

        val remaining = (lockoutUntil - System.currentTimeMillis())
            .coerceAtMost(LockoutPolicy.LONG_LOCKOUT_MS)
        if (remaining <= 0L) {
            hideError()
            setNumPadEnabled(true)
            return
        }

        lockoutTimer = object : CountDownTimer(remaining, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val secs = (millisUntilFinished / 1000L).toInt() + 1
                showError("Too many attempts. Try again in ${secs}s", isWarning = true)
            }

            override fun onFinish() {
                hideError()
                setNumPadEnabled(true)
            }
        }.start()
    }

    private fun setNumPadEnabled(enabled: Boolean) {
        val alpha = if (enabled) 1f else 0.4f
        for (view in allPadViews) {
            view.isEnabled = enabled
            view.alpha = alpha
        }
    }
}
