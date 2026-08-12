package com.guardianlock.app.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.UnlockTracker

class LockScreenActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PACKAGE_NAME = "extra_package_name"
    }

    private lateinit var prefManager: PreferenceManager
    private lateinit var pinPad: PinPadController
    private lateinit var appNameText: TextView
    private lateinit var appIconView: ImageView

    private var lockedPackageName: String? = null
    private lateinit var welcomeOverlay: WelcomeAnimationView
    private var isUnlocking = false
    private var allowClose = false

    private val relaunchHandler = Handler(Looper.getMainLooper())
    private val relaunchRunnable = Runnable {
        val pkg = lockedPackageName ?: return@Runnable
        if (isFinishing || isDestroyed || isUnlocking || allowClose) return@Runnable
        // UnlockTracker.currentForegroundPackage is kept continuously up to date by
        // LockAccessibilityService and doesn't depend on Usage Access being granted,
        // unlike a fresh UsageStatsManager query — more reliable anti-bypass check.
        if (UnlockTracker.currentForegroundPackage != pkg) return@Runnable
        startActivity(
            Intent(this, LockScreenActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_PACKAGE_NAME, pkg)
            }
        )
    }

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

        appNameText = findViewById(R.id.appNameText)
        appIconView = findViewById(R.id.appIconView)

        pinPad = PinPadController(
            activity = this,
            prefManager = prefManager,
            onPinEntered = { pin -> pinPad.verifyStoredPin(pin, onSuccess = ::handleUnlockSuccess) }
        )
        pinPad.setupNumPad()
        setupBackHandler()
        displayAppInfo()
    }

    override fun onResume() {
        super.onResume()
        pinPad.resumeLockoutCountdownIfNeeded()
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

        // Cancel any in-progress wink animation and restore keypad visibility
        welcomeOverlay.cancel()
        welcomeOverlay.alpha = 1f
        window.decorView.findViewById<FrameLayout>(android.R.id.content)
            .getChildAt(0)?.visibility = View.VISIBLE

        pinPad.resetForNewEntry()
        displayAppInfo()
    }

    override fun onDestroy() {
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

    private fun handleUnlockSuccess() {
        isUnlocking = true
        lockedPackageName?.let { UnlockTracker.unlock(it) }
        if (prefManager.isWinkAnimationEnabled) {
            // Hide the keypad immediately so it never bleeds through the overlay fade-out
            window.decorView.findViewById<FrameLayout>(android.R.id.content)
                .getChildAt(0)?.visibility = View.INVISIBLE
            val finishToken = pinPad.entrySessionToken
            welcomeOverlay.play {
                if (!isFinishing && !isDestroyed && pinPad.isEntrySessionCurrent(finishToken)) finish()
            }
        } else {
            finish()
        }
    }
}
