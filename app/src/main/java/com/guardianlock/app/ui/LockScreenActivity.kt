package com.guardianlock.app.ui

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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.guardianlock.app.R
import com.guardianlock.app.data.AppMetadataCache
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.databinding.ActivityLockScreenBinding
import com.guardianlock.app.security.UnlockTracker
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

        @Volatile
        var activeLockedPackage: String? = null
            private set
    }

    private lateinit var binding: ActivityLockScreenBinding
    private lateinit var prefManager: PreferenceManager
    private lateinit var pinPad: PinPadController
    private lateinit var welcomeOverlay: WelcomeAnimationView

    private var lockedPackageName: String? = null
    private var isUnlocking = false
    private var allowClose = false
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
            onPinEntered = { pin -> pinPad.verifyStoredPin(pin, onSuccess = ::handleUnlockSuccess) },
        )
        pinPad.setPinLength(prefManager.pinLength)
        pinPad.setupNumPad()
        setupBackHandler()
        displayAppInfo(pkg)
    }

    override fun onResume() {
        super.onResume()
        if (::pinPad.isInitialized) {
            pinPad.resumeLockoutCountdownIfNeeded()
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
    }

    override fun onStop() {
        super.onStop()
        relaunchHandler.removeCallbacks(relaunchRunnable)
        if (!isFinishing && !isDestroyed && !isUnlocking && !allowClose && lockedPackageName != null) {
            relaunchHandler.postDelayed(relaunchRunnable, 200)
        }
    }

    override fun onDestroy() {
        metadataJob?.cancel()
        relaunchHandler.removeCallbacks(relaunchRunnable)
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
