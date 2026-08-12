package com.guardianlock.app.ui

import android.annotation.SuppressLint
import android.os.CountDownTimer
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.LockoutPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Everything a 4-digit PIN pad screen needs — numpad wiring, pin-dot
 * rendering, applying [LockoutPolicy]'s escalation, shake+haptic on error,
 * and PBKDF2 verification against the stored PIN off the main thread —
 * shared between [LockScreenActivity] and [PinSetupActivity] so this logic
 * only exists in one place.
 *
 * What's deliberately NOT here: deciding what a completed entry *means*
 * (unlock and finish vs. compare-to-first-entry vs. navigate to Main) is
 * still the host activity's job, via [onPinEntered] and [verifyStoredPin]'s
 * onSuccess callback.
 */
class PinPadController(
    private val activity: AppCompatActivity,
    private val prefManager: PreferenceManager,
    /** Only [LockScreenActivity] wants this always-on; PinSetupActivity's create/confirm flow has no stored PIN to be locked out of yet. */
    private val lockoutGateEnabled: () -> Boolean = { true },
    private val onPinEntered: (String) -> Unit
) {

    companion object {
        const val MAX_PIN_LENGTH = 4
    }

    private val pinDotsContainer: LinearLayout = activity.findViewById(R.id.pinDotsContainer)
    private val errorContainer: LinearLayout = activity.findViewById(R.id.errorContainer)
    private val errorText: TextView = activity.findViewById(R.id.errorText)

    private val pinDots: List<ImageView> = (0 until MAX_PIN_LENGTH).map {
        pinDotsContainer.getChildAt(it) as ImageView
    }

    private val numPadIds = listOf(
        R.id.btn0, R.id.btn1, R.id.btn2, R.id.btn3, R.id.btn4,
        R.id.btn5, R.id.btn6, R.id.btn7, R.id.btn8, R.id.btn9,
        R.id.btnDelete
    )

    private val currentPin = StringBuilder()
    private var isVerifying = false
    private var lockoutTimer: CountDownTimer? = null
    private var pinCompleteToken = 0 // guards stale postDelayed callbacks (e.g. LockScreenActivity.onNewIntent)

    @SuppressLint("ClickableViewAccessibility")
    fun setupNumPad() {
        val digitIds = listOf(
            R.id.btn0, R.id.btn1, R.id.btn2, R.id.btn3, R.id.btn4,
            R.id.btn5, R.id.btn6, R.id.btn7, R.id.btn8, R.id.btn9
        )
        for (id in digitIds) {
            val btn = activity.findViewById<TextView>(id)
            btn.setOnTouchListener(ElasticTouchListener(
                onDown = { if (prefManager.isHapticFeedbackEnabled) HapticEngine.keyTap(activity) }
            ) {
                onNumberPressed(btn.text.toString())
            })
        }
        activity.findViewById<View>(R.id.btnDelete).setOnTouchListener(
            ElasticTouchListener(onDown = { if (prefManager.isHapticFeedbackEnabled) HapticEngine.deleteTap(activity) }) {
                onDeletePressed()
            }
        )
    }

    /** Call from the host's onResume(). */
    fun resumeLockoutCountdownIfNeeded() {
        val until = prefManager.lockoutUntil
        if (System.currentTimeMillis() < until) startLockoutCountdown(until)
    }

    /** Call from LockScreenActivity.onNewIntent() — a new locked app may now be showing. */
    fun resetForNewEntry() {
        pinCompleteToken++ // invalidate any pending postDelayed from the previous entry
        isVerifying = false
        resetPin()
        hideError()
        setNumPadEnabled(true)
    }

    /** Call from the host's onDestroy(). */
    fun destroy() {
        lockoutTimer?.cancel()
        pinDotsContainer.handler?.removeCallbacksAndMessages(null)
    }

    /**
     * Shared verify-against-stored-PIN flow: lockout check, PBKDF2 off the
     * main thread via a lifecycle-scoped coroutine (auto-cancelled if the
     * activity is destroyed mid-hash — no manual bookkeeping needed), then
     * either [onSuccess] or the shared failed-attempt/lockout escalation.
     */
    fun verifyStoredPin(pin: String, onSuccess: () -> Unit) {
        val lockoutUntil = prefManager.lockoutUntil
        if (System.currentTimeMillis() < lockoutUntil) {
            startLockoutCountdown(lockoutUntil)
            resetPin()
            return
        }

        isVerifying = true
        setNumPadEnabled(false)

        activity.lifecycleScope.launch {
            val isCorrect = try {
                withContext(Dispatchers.Default) { prefManager.verifyPin(pin) }
            } catch (_: Exception) {
                false
            }

            if (activity.isFinishing || activity.isDestroyed) return@launch
            isVerifying = false

            if (isCorrect) {
                prefManager.failedAttempts = 0
                onSuccess()
            } else {
                handleFailedAttempt()
            }
        }
    }

    /**
     * Snapshot of the current entry session, to compare later via
     * [isEntrySessionCurrent] — lets a caller guard a delayed callback (e.g.
     * LockScreenActivity's wink-animation finish()) against a newer PIN
     * entry — like a fresh onNewIntent for a different locked app — having
     * started in the meantime.
     */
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
            errorText.setTextColor(activity.getColor(R.color.accent_orange))
            errorContainer.setBackgroundResource(R.drawable.bg_error_orange)
        } else {
            errorText.setTextColor(activity.getColor(R.color.error))
            errorContainer.setBackgroundResource(R.drawable.bg_error_red)
        }
        errorContainer.visibility = View.VISIBLE
    }

    fun shakeAndReset() {
        val shake = AnimationUtils.loadAnimation(activity, R.anim.shake)
        pinDotsContainer.startAnimation(shake)
        if (prefManager.isHapticFeedbackEnabled) HapticEngine.error(activity)
        pinDotsContainer.postDelayed({ resetPin() }, 300)
    }

    // ── Private ──────────────────────────────────────────────────────────

    private fun onNumberPressed(number: String) {
        if (currentPin.length >= MAX_PIN_LENGTH) return
        if (isVerifying) return

        if (lockoutGateEnabled() && System.currentTimeMillis() < prefManager.lockoutUntil) {
            startLockoutCountdown(prefManager.lockoutUntil)
            return
        }

        currentPin.append(number)
        updateDots()

        if (currentPin.length == MAX_PIN_LENGTH) {
            val token = ++pinCompleteToken
            pinDotsContainer.postDelayed({
                if (token != pinCompleteToken) return@postDelayed
                if (activity.isFinishing || activity.isDestroyed) return@postDelayed
                if (isVerifying) return@postDelayed
                val pin = currentPin.toString()
                if (pin.length == MAX_PIN_LENGTH) onPinEntered(pin)
            }, 200)
        }
    }

    private fun onDeletePressed() {
        if (currentPin.isEmpty()) return
        if (isVerifying) return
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
            showError("Wrong PIN. $remaining attempts remaining")
            setNumPadEnabled(true)
        }
        shakeAndReset()
    }

    private fun startLockoutCountdown(lockoutUntil: Long) {
        lockoutTimer?.cancel()
        setNumPadEnabled(false)
        resetPin()

        val remaining = lockoutUntil - System.currentTimeMillis()
        if (remaining <= 0) {
            hideError()
            setNumPadEnabled(true)
            return
        }

        lockoutTimer = object : CountDownTimer(remaining, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                val secs = (millisUntilFinished / 1000).toInt() + 1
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
        for (id in numPadIds) {
            activity.findViewById<View>(id)?.let {
                it.isEnabled = enabled
                it.alpha = alpha
            }
        }
    }
}
