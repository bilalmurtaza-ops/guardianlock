package com.guardianlock.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.CountDownTimer
import android.view.KeyEvent
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.LockoutOutcome
import com.guardianlock.app.security.LockoutPolicy
import com.guardianlock.app.security.PinValidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Host-agnostic 4- or 6-digit PIN pad controller shared across [LockOverlayController],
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
    private val onLockoutStateChanged: ((Boolean) -> Unit)? = null,
    private val onPinEntered: (String) -> Unit,
) {

    companion object {
        const val MAX_SUPPORTED_DOTS = 6
    }

    private val pinDotsContainer: LinearLayout = rootView.findViewById(R.id.pinDotsContainer)
    private val errorText: TextView = rootView.findViewById(R.id.errorText)

    private val pinDots: List<ImageView> = (0 until pinDotsContainer.childCount.coerceAtMost(MAX_SUPPORTED_DOTS)).map {
        pinDotsContainer.getChildAt(it) as ImageView
    }

    private val digitButtons: List<TextView> = listOf(
        R.id.btn0,
        R.id.btn1,
        R.id.btn2,
        R.id.btn3,
        R.id.btn4,
        R.id.btn5,
        R.id.btn6,
        R.id.btn7,
        R.id.btn8,
        R.id.btn9,
    ).map { rootView.findViewById(it) }

    private val deleteButton: View = rootView.findViewById(R.id.btnDelete)
    private val allPadViews: List<View> = digitButtons + deleteButton

    private val currentPin = StringBuilder(MAX_SUPPORTED_DOTS)
    private val dotFilledStates = BooleanArray(MAX_SUPPORTED_DOTS)
    private val shakeAnimation by lazy { AnimationUtils.loadAnimation(context, R.anim.shake) }
    private var pinLength: Int = PinValidator.DEFAULT_PIN_LENGTH
    private var isVerifying = false
    private var lockoutTimer: CountDownTimer? = null
    private var verifyJob: Job? = null
    private var pendingCompleteRunnable: Runnable? = null
    private var pendingShakeResetRunnable: Runnable? = null
    private var pinCompleteToken = 0

    init {
        errorText.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        for (dot in pinDots) {
            dot.setImageResource(R.drawable.pin_dot_empty)
        }
        setPinLength(PinValidator.DEFAULT_PIN_LENGTH)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun setupNumPad() {
        for (btn in digitButtons) {
            val digit = btn.text.toString()
            btn.setOnClickListener { onNumberPressed(digit) }
            btn.setOnTouchListener(
                ElasticTouchListener(
                    onDown = { if (prefManager.isHapticFeedbackEnabled) HapticEngine.keyTap(context) },
                ),
            )
        }
        deleteButton.setOnClickListener { onDeletePressed() }
        deleteButton.setOnTouchListener(
            ElasticTouchListener(
                onDown = { if (prefManager.isHapticFeedbackEnabled) HapticEngine.deleteTap(context) },
            ),
        )
    }

    fun setPinLength(length: Int) {
        val target = if (length in PinValidator.SUPPORTED_LENGTHS) length else PinValidator.DEFAULT_PIN_LENGTH
        pinLength = target
        val marginPx = ((if (target == 6) 10f else 14f) * context.resources.displayMetrics.density).toInt()
        for (i in pinDots.indices) {
            val dot = pinDots[i]
            dot.visibility = if (i < target) View.VISIBLE else View.GONE
            val lp = dot.layoutParams as? LinearLayout.LayoutParams
            if (lp != null && lp.marginStart != marginPx) {
                lp.setMargins(marginPx, marginPx, marginPx, marginPx)
                dot.layoutParams = lp
            }
        }
        resetPin()
    }

    fun resumeLockoutCountdownIfNeeded() {
        val remaining = prefManager.lockoutManager.remainingLockoutMs()
        if (remaining > 0L) {
            startLockoutCountdown(remaining)
        } else {
            lockoutTimer?.cancel()
            lockoutTimer = null
            onLockoutStateChanged?.invoke(false)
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
        zeroPinBuffer()
    }

    fun setInputEnabled(enabled: Boolean) {
        setNumPadEnabled(enabled)
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return false
        val digitChar: Char? = when (event.keyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> ('0'.code + (event.keyCode - KeyEvent.KEYCODE_0)).toChar()
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
                ('0'.code + (event.keyCode - KeyEvent.KEYCODE_NUMPAD_0)).toChar()
            else -> null
        }
        if (digitChar != null) {
            onNumberPressed(digitChar.toString())
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_DEL) {
            onDeletePressed()
            return true
        }
        return false
    }

    fun verifyStoredPin(pin: String, onSuccess: () -> Unit) {
        val remainingLockout = prefManager.lockoutManager.remainingLockoutMs()
        if (remainingLockout > 0L) {
            startLockoutCountdown(remainingLockout)
            resetPin()
            return
        }

        isVerifying = true
        setNumPadEnabled(false)
        val sessionToken = pinCompleteToken

        verifyJob?.cancel()
        verifyJob = scope.launch {
            val isCorrect = try {
                withContext(Dispatchers.Default) {
                    prefManager.verifyPinAndUpgradeIfNeeded(pin)
                }
            } catch (_: Exception) {
                false
            }

            if (!isHostAlive() || sessionToken != pinCompleteToken) return@launch
            isVerifying = false

            if (isCorrect) {
                prefManager.lockoutManager.resetOnSuccess()
                onSuccess()
            } else {
                handleFailedAttempt()
            }
        }
    }

    val entrySessionToken: Int get() = pinCompleteToken

    fun isEntrySessionCurrent(token: Int): Boolean = token == pinCompleteToken

    fun resetPin() {
        zeroPinBuffer()
        updateDots()
    }

    fun hideError() {
        errorText.visibility = View.INVISIBLE
    }

    fun showError(message: String, isWarning: Boolean = false) {
        errorText.text = message
        if (isWarning) {
            errorText.setTextColor(context.getColor(R.color.accent_orange))
            errorText.setBackgroundResource(R.drawable.bg_error_orange)
        } else {
            errorText.setTextColor(context.getColor(R.color.error))
            errorText.setBackgroundResource(R.drawable.bg_error_red)
        }
        errorText.visibility = View.VISIBLE
    }

    fun shakeAndReset() {
        val token = pinCompleteToken
        pinDotsContainer.startAnimation(shakeAnimation)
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

    private fun clearPendingRunnables() {
        pendingCompleteRunnable?.let { pinDotsContainer.removeCallbacks(it) }
        pendingCompleteRunnable = null
        pendingShakeResetRunnable?.let { pinDotsContainer.removeCallbacks(it) }
        pendingShakeResetRunnable = null
    }

    private fun zeroPinBuffer() {
        for (i in 0 until currentPin.length) {
            currentPin.setCharAt(i, '\u0000')
        }
        currentPin.setLength(0)
    }

    private fun onNumberPressed(number: String) {
        if (currentPin.length >= pinLength || isVerifying) return

        if (lockoutGateEnabled()) {
            val remaining = prefManager.lockoutManager.remainingLockoutMs()
            if (remaining > 0L) {
                startLockoutCountdown(remaining)
                return
            }
        }

        currentPin.append(number)
        updateDots()

        if (currentPin.length == pinLength) {
            val token = ++pinCompleteToken
            val pin = currentPin.toString()
            if (completeDelayMs <= 0L) {
                onPinEntered(pin)
            } else {
                pendingCompleteRunnable?.let { pinDotsContainer.removeCallbacks(it) }
                val runnable = Runnable {
                    if (token != pinCompleteToken || !isHostAlive() || isVerifying) return@Runnable
                    if (currentPin.length == pinLength) {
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
        val lastIdx = currentPin.length - 1
        currentPin.setCharAt(lastIdx, '\u0000')
        currentPin.deleteCharAt(lastIdx)
        updateDots()
        hideError()
    }

    private fun updateDots() {
        val entered = currentPin.length
        for (i in 0 until pinLength.coerceAtMost(pinDots.size)) {
            val shouldFill = i < entered
            if (dotFilledStates[i] != shouldFill) {
                dotFilledStates[i] = shouldFill
                pinDots[i].setImageResource(
                    if (shouldFill) R.drawable.pin_dot_filled else R.drawable.pin_dot_empty,
                )
            }
        }
        pinDotsContainer.contentDescription =
            context.getString(R.string.cd_pin_dots_progress, entered, pinLength)
    }

    private fun handleFailedAttempt() {
        when (val outcome = prefManager.lockoutManager.recordFailedAttempt()) {
            is LockoutOutcome.LockedOut -> startLockoutCountdown(outcome.durationMs)
            is LockoutOutcome.Failed -> {
                val msg = context.resources.getQuantityString(
                    R.plurals.pin_wrong_attempts_remaining,
                    outcome.attemptsRemaining,
                    outcome.attemptsRemaining,
                )
                showError(msg)
                setNumPadEnabled(true)
            }
        }
        shakeAndReset()
    }

    private fun startLockoutCountdown(remainingMs: Long) {
        lockoutTimer?.cancel()
        setNumPadEnabled(false)
        resetPin()

        val bounded = remainingMs.coerceAtMost(LockoutPolicy.EXTENDED_LOCKOUT_MS)
        if (bounded <= 0L) {
            hideError()
            setNumPadEnabled(true)
            onLockoutStateChanged?.invoke(false)
            return
        }

        onLockoutStateChanged?.invoke(true)
        lockoutTimer = object : CountDownTimer(bounded, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                val totalSecs = (millisUntilFinished / 1000L).toInt() + 1
                val formatted = if (totalSecs >= 60) {
                    context.getString(R.string.pin_duration_minutes, totalSecs / 60, totalSecs % 60)
                } else {
                    context.getString(R.string.pin_duration_seconds, totalSecs)
                }
                showError(context.getString(R.string.pin_lockout_countdown, formatted), isWarning = true)
            }

            override fun onFinish() {
                hideError()
                setNumPadEnabled(true)
                onLockoutStateChanged?.invoke(false)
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
