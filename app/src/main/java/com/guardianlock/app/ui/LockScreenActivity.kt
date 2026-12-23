package com.guardianlock.app.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricPrompt
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.guardianlock.app.R
import com.guardianlock.app.data.AppMetadataCache
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.databinding.ActivityLockScreenBinding
import com.guardianlock.app.security.BiometricAuthHelper
import com.guardianlock.app.security.BiometricErrorKind
import com.guardianlock.app.security.UnlockTracker
import java.lang.ref.WeakReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fallback Activity lock screen used when `SYSTEM_ALERT_WINDOW` is not granted.
 * Primary instant locking uses [LockOverlayController].
 */
class LockScreenActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
        const val EXTRA_AUTO_BIOMETRIC = "extra_auto_biometric"

        @Volatile
        var activeLockedPackage: String? = null
            private set

        @Volatile
        var isForegroundActive: Boolean = false
            private set

        @Volatile
        var onOverlayShieldDismissRequested: ((String) -> Unit)? = null

        @Volatile
        private var activeInstance: WeakReference<LockScreenActivity>? = null

        fun dismissActive() {
            activeInstance?.get()?.dismissCleanly()
        }
    }

    private lateinit var binding: ActivityLockScreenBinding
    private lateinit var prefManager: PreferenceManager
    private lateinit var pinPad: PinPadController
    private lateinit var welcomeOverlay: WelcomeAnimationView

    private var lockedPackageName: String? = null
    private var isUnlocking = false
    private var allowClose = false
    private var shouldAutoPromptBiometric = false
    private var hasAutoPromptedBiometric = false
    private var isBiometricPromptShowing = false
    private var activeBiometricPrompt: BiometricPrompt? = null
    private var metadataJob: Job? = null

    private val relaunchHandler = Handler(Looper.getMainLooper())
    private val relaunchRunnable = Runnable {
        val pkg = lockedPackageName ?: return@Runnable
        if (isFinishing || isDestroyed || isUnlocking || allowClose) return@Runnable
        if (UnlockTracker.currentForegroundPackage != pkg) return@Runnable
        startActivity(
            Intent(this, LockScreenActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION,
                )
                putExtra(EXTRA_PACKAGE_NAME, pkg)
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }

        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )

        val pkg = intent.getStringExtra(EXTRA_PACKAGE_NAME)
        if (pkg.isNullOrBlank()) {
            finish()
            return
        }
        lockedPackageName = pkg
        activeLockedPackage = pkg
        activeInstance = WeakReference(this)
        shouldAutoPromptBiometric = intent.getBooleanExtra(EXTRA_AUTO_BIOMETRIC, false)

        binding = ActivityLockScreenBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.lockRootScroll) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        welcomeOverlay = WelcomeAnimationView(this)
        window.decorView.findViewById<FrameLayout>(android.R.id.content)
            .addView(
                welcomeOverlay,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )

        prefManager = PreferenceManager.getInstance(this)
        prefManager.ensureLoadedBlocking()

        pinPad = PinPadController(
            context = this,
            rootView = binding.lockRootScroll,
            scope = lifecycleScope,
            prefManager = prefManager,
            completeDelayMs = 0L,
            isHostAlive = { !isFinishing && !isDestroyed },
            onLockoutStateChanged = { lockedOut -> updateBiometricButtonVisibility(lockedOut) },
            onPinEntered = { pin -> pinPad.verifyStoredPin(pin, onSuccess = ::handleUnlockSuccess) },
        )
        pinPad.setPinLength(prefManager.pinLength)
        pinPad.setupNumPad()
        setupBiometricButton()
        setupBackHandler()
        displayAppInfo(pkg)
        updateBiometricButtonVisibility()
    }

    override fun onStart() {
        super.onStart()
        if (activeInstance?.get() === this) {
            isForegroundActive = true
        }
    }

    override fun onResume() {
        super.onResume()
        if (activeInstance?.get() === this) {
            isForegroundActive = true
        }
        if (::pinPad.isInitialized) {
            pinPad.resumeLockoutCountdownIfNeeded()
            updateBiometricButtonVisibility()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || isFinishing || isDestroyed || isUnlocking) return
        val pkg = lockedPackageName ?: return
        onOverlayShieldDismissRequested?.invoke(pkg)
        if (shouldAutoPromptBiometric && !hasAutoPromptedBiometric && canTriggerBiometricNow()) {
            hasAutoPromptedBiometric = true
            triggerBiometricPrompt()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newPkg = intent.getStringExtra(EXTRA_PACKAGE_NAME)
        if (newPkg.isNullOrBlank()) {
            activeLockedPackage = null
            finish()
            return
        }
        lockedPackageName = newPkg
        activeLockedPackage = newPkg
        isUnlocking = false
        allowClose = false
        shouldAutoPromptBiometric = intent.getBooleanExtra(EXTRA_AUTO_BIOMETRIC, false)
        hasAutoPromptedBiometric = false
        cancelActiveBiometricPrompt()

        if (::welcomeOverlay.isInitialized) {
            welcomeOverlay.cancel()
            welcomeOverlay.alpha = 1f
        }
        if (::binding.isInitialized) {
            binding.lockRootScroll.visibility = View.VISIBLE
        }
        if (::pinPad.isInitialized) {
            pinPad.setPinLength(prefManager.pinLength)
            pinPad.resetForNewEntry()
            pinPad.resumeLockoutCountdownIfNeeded()
        }
        displayAppInfo(newPkg)
        updateBiometricButtonVisibility()
    }

    override fun onStop() {
        if (activeInstance?.get() === this) {
            isForegroundActive = false
        }
        super.onStop()
        relaunchHandler.removeCallbacks(relaunchRunnable)
        if (!isFinishing &&
            !isDestroyed &&
            !isUnlocking &&
            !allowClose &&
            !isBiometricPromptShowing &&
            UnlockTracker.isScreenOn &&
            lockedPackageName != null
        ) {
            relaunchHandler.postDelayed(relaunchRunnable, 200)
        }
    }

    override fun onDestroy() {
        metadataJob?.cancel()
        relaunchHandler.removeCallbacks(relaunchRunnable)
        cancelActiveBiometricPrompt()
        if (activeInstance?.get() === this) {
            isForegroundActive = false
            activeInstance = null
        }
        if (activeLockedPackage == lockedPackageName) {
            activeLockedPackage = null
        }
        if (::pinPad.isInitialized) {
            pinPad.destroy()
        }
        if (::welcomeOverlay.isInitialized) {
            welcomeOverlay.cancel()
        }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::pinPad.isInitialized && pinPad.handleKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBiometricButton() {
        binding.btnBiometric.setOnClickListener { triggerBiometricPrompt() }
        binding.btnBiometric.setOnTouchListener(
            ElasticTouchListener(
                onDown = { if (prefManager.isHapticFeedbackEnabled) HapticEngine.keyTap(this) },
            ),
        )
    }

    private fun canTriggerBiometricNow(): Boolean =
        ::prefManager.isInitialized &&
            prefManager.isBiometricUnlockEnabled &&
            !prefManager.lockoutManager.isLockedOut() &&
            BiometricAuthHelper.canUseBiometrics(this)

    private fun updateBiometricButtonVisibility(
        lockedOut: Boolean = prefManager.lockoutManager.isLockedOut(),
    ) {
        if (!::binding.isInitialized) return
        val visible = !lockedOut &&
            prefManager.isBiometricUnlockEnabled &&
            BiometricAuthHelper.canUseBiometrics(this)
        binding.btnBiometric.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        if (lockedOut && isBiometricPromptShowing) {
            cancelActiveBiometricPrompt()
        }
    }

    private fun triggerBiometricPrompt() {
        if (isFinishing || isDestroyed || isUnlocking || isBiometricPromptShowing) return
        if (!canTriggerBiometricNow()) {
            updateBiometricButtonVisibility()
            return
        }
        val pkg = lockedPackageName ?: return
        val appLabel = AppMetadataCache.getCached(pkg)?.label ?: binding.appNameText.text.toString()
        isBiometricPromptShowing = true
        activeBiometricPrompt = BiometricAuthHelper.authenticate(
            activity = this,
            title = getString(R.string.biometric_prompt_title_app, appLabel),
            subtitle = getString(R.string.biometric_prompt_subtitle),
            negativeButtonText = getString(R.string.biometric_prompt_negative),
            onSuccess = {
                isBiometricPromptShowing = false
                activeBiometricPrompt = null
                if (!isFinishing && !isDestroyed && !isUnlocking) {
                    prefManager.lockoutManager.resetOnSuccess()
                    handleUnlockSuccess()
                }
            },
            onError = { kind ->
                isBiometricPromptShowing = false
                activeBiometricPrompt = null
                if (!isFinishing && !isDestroyed) {
                    val msgRes = if (kind == BiometricErrorKind.LOCKOUT) {
                        R.string.biometric_err_lockout
                    } else {
                        R.string.biometric_err_generic
                    }
                    pinPad.showError(getString(msgRes), isWarning = true)
                }
            },
            onCancel = {
                isBiometricPromptShowing = false
                activeBiometricPrompt = null
            },
        )
    }

    private fun cancelActiveBiometricPrompt() {
        isBiometricPromptShowing = false
        try {
            activeBiometricPrompt?.cancelAuthentication()
        } catch (_: Exception) {
        }
        activeBiometricPrompt = null
    }

    private fun dismissCleanly() {
        allowClose = true
        relaunchHandler.removeCallbacks(relaunchRunnable)
        cancelActiveBiometricPrompt()
        if (activeInstance?.get() === this) {
            isForegroundActive = false
        }
        if (activeLockedPackage == lockedPackageName) {
            activeLockedPackage = null
        }
        if (!isFinishing && !isDestroyed) {
            finish()
        }
    }

    private fun displayAppInfo(pkg: String) {
        metadataJob?.cancel()
        val cached = AppMetadataCache.getCached(pkg)
        if (cached != null) {
            binding.appNameText.text = cached.label
            binding.appIconView.setImageDrawable(cached.icon)
            return
        }

        binding.appNameText.text = getString(R.string.fallback_locked_app)
        binding.appIconView.setImageDrawable(null)
        metadataJob = lifecycleScope.launch {
            val meta = withContext(Dispatchers.IO) {
                AppMetadataCache.loadAndCache(applicationContext, pkg)
            }
            if (!isFinishing && !isDestroyed && lockedPackageName == pkg) {
                binding.appNameText.text = meta.label
                binding.appIconView.setImageDrawable(meta.icon)
            }
        }
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    allowClose = true
                    if (activeLockedPackage == lockedPackageName) {
                        activeLockedPackage = null
                    }
                    val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_HOME)
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    startActivity(homeIntent)
                    finish()
                }
            },
        )
    }

    private fun handleUnlockSuccess() {
        isUnlocking = true
        if (activeInstance?.get() === this) {
            isForegroundActive = false
        }
        if (activeLockedPackage == lockedPackageName) {
            activeLockedPackage = null
        }
        lockedPackageName?.let { UnlockTracker.unlock(it) }
        if (prefManager.isWinkAnimationEnabled) {
            binding.lockRootScroll.visibility = View.INVISIBLE
            val finishToken = pinPad.entrySessionToken
            welcomeOverlay.play {
                if (!isFinishing && !isDestroyed && pinPad.isEntrySessionCurrent(finishToken)) {
                    finish()
                }
            }
        } else {
            finish()
        }
    }
}
