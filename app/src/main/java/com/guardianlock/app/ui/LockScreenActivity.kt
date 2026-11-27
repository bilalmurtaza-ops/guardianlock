package com.guardianlock.app.ui

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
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
import com.guardianlock.app.security.UnlockTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fallback Activity lock screen used when SYSTEM_ALERT_WINDOW is not granted.
 * Primary instant locking uses [LockOverlayController].
 */
class LockScreenActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
    }

    private lateinit var prefManager: PreferenceManager
    private lateinit var pinPad: PinPadController
    private lateinit var lockRootScroll: View
    private lateinit var appNameText: TextView
    private lateinit var appIconView: ImageView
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
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                putExtra(EXTRA_PACKAGE_NAME, pkg)
            }
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }

        // Prevent screenshots
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        setContentView(R.layout.activity_lock_screen)

        lockRootScroll = findViewById(R.id.lockRootScroll)
        ViewCompat.setOnApplyWindowInsetsListener(lockRootScroll) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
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
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

        prefManager = PreferenceManager.getInstance(this)
        lockedPackageName = intent.getStringExtra(EXTRA_PACKAGE_NAME)

        if (lockedPackageName == null) {
            finish()
            return
        }

        appNameText = findViewById(R.id.appNameText)
        appIconView = findViewById(R.id.appIconView)

        pinPad = PinPadController(
            context = this,
            rootView = lockRootScroll,
            scope = lifecycleScope,
            prefManager = prefManager,
            completeDelayMs = 0L,
            isHostAlive = { !isFinishing && !isDestroyed },
            onPinEntered = { pin -> pinPad.verifyStoredPin(pin, onSuccess = ::handleUnlockSuccess) }
        )
        pinPad.setupNumPad()
        setupBackHandler()
        displayAppInfo(lockedPackageName!!)
    }

    override fun onResume() {
        super.onResume()
        pinPad.resumeLockoutCountdownIfNeeded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newPkg = intent.getStringExtra(EXTRA_PACKAGE_NAME)
        lockedPackageName = newPkg
        if (newPkg == null) {
            finish()
            return
        }
        isUnlocking = false
        allowClose = false

        welcomeOverlay.cancel()
        welcomeOverlay.alpha = 1f
        lockRootScroll.visibility = View.VISIBLE

        pinPad.resetForNewEntry()
        pinPad.resumeLockoutCountdownIfNeeded()
        displayAppInfo(newPkg)
    }

    override fun onDestroy() {
        metadataJob?.cancel()
        relaunchHandler.removeCallbacks(relaunchRunnable)
        pinPad.destroy()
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

    private fun displayAppInfo(pkg: String) {
        metadataJob?.cancel()
        val cached = AppMetadataCache.getCached(pkg)
        if (cached != null) {
            appNameText.text = cached.label
            appIconView.setImageDrawable(cached.icon)
            return
        }

        appNameText.text = "Locked App"
        appIconView.setImageDrawable(null)
        metadataJob = lifecycleScope.launch {
            val meta = withContext(Dispatchers.IO) {
                AppMetadataCache.loadAndCache(applicationContext, pkg)
            }
            if (!isFinishing && !isDestroyed && lockedPackageName == pkg) {
                appNameText.text = meta.label
                appIconView.setImageDrawable(meta.icon)
            }
        }
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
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

    private fun handleUnlockSuccess() {
        isUnlocking = true
        lockedPackageName?.let { UnlockTracker.unlock(it) }
        if (prefManager.isWinkAnimationEnabled) {
            lockRootScroll.visibility = View.INVISIBLE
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
