package com.guardianlock.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.guardianlock.app.R
import com.guardianlock.app.data.AppMetadataCache
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.BiometricAuthHelper
import com.guardianlock.app.security.UnlockTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Instant `WindowManager`-backed lock screen overlay.
 *
 * Pre-inflates the PIN screen once and attaches it directly via
 * [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY] — eliminating Activity
 * Manager launch latency so the lock screen appears on frame 1, while supporting
 * API 33+ Predictive Back and hardware keyboards.
 */
class LockOverlayController(
    private val serviceContext: Context,
    private val scope: CoroutineScope,
    private val prefManager: PreferenceManager,
    private val onBackPressed: () -> Unit,
    private val onBiometricRequested: ((String) -> Unit)? = null,
) {

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class PredictiveBackHelper(
        private val host: View,
        private val onBack: () -> Unit,
    ) {
        private val callback = OnBackInvokedCallback { onBack() }

        fun register() {
            host.findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
        }

        fun unregister() {
            host.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(callback)
        }
    }

    private class OverlayContainer(
        context: Context,
        private val onBack: () -> Unit,
        private val onKeyEvent: (KeyEvent) -> Boolean,
    ) : FrameLayout(context) {

        private var predictiveBackHelper: Any? = null

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val helper = PredictiveBackHelper(this, onBack)
                helper.register()
                predictiveBackHelper = helper
            }
        }

        override fun onDetachedFromWindow() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                (predictiveBackHelper as? PredictiveBackHelper)?.unregister()
                predictiveBackHelper = null
            }
            super.onDetachedFromWindow()
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN) return true
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    onBack()
                    return true
                }
            }
            if (onKeyEvent(event)) return true
            return super.dispatchKeyEvent(event)
        }
    }

    private val themedContext: Context = ContextThemeWrapper(serviceContext, R.style.Theme_GuardianLock)
    private val windowManager: WindowManager =
        serviceContext.getSystemService(WindowManager::class.java)

    private var container: OverlayContainer? = null
    private var lockRootScroll: View? = null
    private var appIconView: ImageView? = null
    private var appNameText: TextView? = null
    private var biometricButton: View? = null
    private var welcomeOverlay: WelcomeAnimationView? = null
    private var pinPad: PinPadController? = null

    private var isAttached = false
    private var isUnlocking = false
    private var metadataJob: Job? = null

    @Volatile
    var currentLockedPackage: String? = null
        private set

    val isShowing: Boolean
        get() = isAttached

    private val layoutParams: WindowManager.LayoutParams by lazy {
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            windowAnimations = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
    }

    /** Pre-inflates views and wires numpad listeners ahead of time for zero first-lock latency. */
    fun prewarm() {
        ensureInflated()
    }

    fun onConfigurationChanged() {
        container?.requestApplyInsets()
    }

    /**
     * Displays the lock overlay immediately for [packageName].
     * Returns `false` if overlay permission is missing or WindowManager rejects attachment,
     * signaling the caller to fall back to [LockScreenActivity].
     */
    fun show(packageName: String): Boolean {
        if (!Settings.canDrawOverlays(serviceContext)) return false

        ensureInflated()

        if (isAttached && currentLockedPackage == packageName && !isUnlocking) {
            return true
        }

        currentLockedPackage = packageName
        isUnlocking = false

        welcomeOverlay?.cancel()
        welcomeOverlay?.alpha = 1f
        lockRootScroll?.visibility = View.VISIBLE

        pinPad?.setPinLength(prefManager.pinLength)
        pinPad?.resetForNewEntry()
        pinPad?.resumeLockoutCountdownIfNeeded()
        updateBiometricButtonVisibility()
        bindAppInfo(packageName)

        if (!isAttached) {
            return try {
                windowManager.addView(container, layoutParams)
                isAttached = true
                container?.requestFocus()
                true
            } catch (_: Exception) {
                isAttached = false
                currentLockedPackage = null
                false
            }
        }
        return true
    }

    fun dismiss(immediate: Boolean = true) {
        metadataJob?.cancel()
        metadataJob = null
        isUnlocking = false
        currentLockedPackage = null
        welcomeOverlay?.cancel()
        pinPad?.resetForNewEntry()
        appIconView?.setImageDrawable(null)

        if (isAttached) {
            try {
                if (immediate) {
                    windowManager.removeViewImmediate(container)
                } else {
                    windowManager.removeView(container)
                }
            } catch (_: Exception) {
            }
            isAttached = false
        }
    }

    fun destroy() {
        dismiss(immediate = true)
        pinPad?.destroy()
        pinPad = null
        welcomeOverlay = null
        lockRootScroll = null
        appIconView = null
        appNameText = null
        biometricButton = null
        container = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureInflated() {
        if (container != null) return

        val rootContainer = OverlayContainer(
            context = themedContext,
            onBack = {
                dismiss(immediate = true)
                onBackPressed()
            },
            onKeyEvent = { event -> pinPad?.handleKeyEvent(event) ?: false },
        ).apply {
            isFocusableInTouchMode = true
            setBackgroundColor(themedContext.getColor(R.color.background))
        }

        val lockView = LayoutInflater.from(themedContext)
            .inflate(R.layout.activity_lock_screen, rootContainer, false)

        ViewCompat.setOnApplyWindowInsetsListener(lockView) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val overlay = WelcomeAnimationView(themedContext)

        rootContainer.addView(
            lockView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        rootContainer.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val controller = PinPadController(
            context = themedContext,
            rootView = lockView,
            scope = scope,
            prefManager = prefManager,
            completeDelayMs = 0L,
            isHostAlive = { isAttached },
            onLockoutStateChanged = { lockedOut -> updateBiometricButtonVisibility(lockedOut) },
            onPinEntered = { pin -> pinPad?.verifyStoredPin(pin, onSuccess = ::handleUnlockSuccess) },
        )
        controller.setupNumPad()

        val bioBtn = lockView.findViewById<View>(R.id.btnBiometric)
        bioBtn.setOnClickListener {
            currentLockedPackage?.let { onBiometricRequested?.invoke(it) }
        }
        bioBtn.setOnTouchListener(
            ElasticTouchListener(
                onDown = { if (prefManager.isHapticFeedbackEnabled) HapticEngine.keyTap(themedContext) },
            ),
        )

        container = rootContainer
        lockRootScroll = lockView
        appIconView = lockView.findViewById(R.id.appIconView)
        appNameText = lockView.findViewById(R.id.appNameText)
        biometricButton = bioBtn
        welcomeOverlay = overlay
        pinPad = controller
    }

    private fun updateBiometricButtonVisibility(
        lockedOut: Boolean = prefManager.lockoutManager.isLockedOut(),
    ) {
        val visible = onBiometricRequested != null &&
            !lockedOut &&
            prefManager.isBiometricUnlockEnabled &&
            BiometricAuthHelper.canUseBiometrics(serviceContext)
        biometricButton?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    private fun bindAppInfo(packageName: String) {
        metadataJob?.cancel()
        val cached = AppMetadataCache.getCached(packageName)
        if (cached != null) {
            appNameText?.text = cached.label
            appIconView?.setImageDrawable(cached.icon)
            return
        }

        appNameText?.text = themedContext.getString(R.string.fallback_locked_app)
        appIconView?.setImageDrawable(null)
        metadataJob = scope.launch {
            val meta = withContext(Dispatchers.IO) {
                AppMetadataCache.loadAndCache(themedContext, packageName)
            }
            if (isAttached && currentLockedPackage == packageName) {
                appNameText?.text = meta.label
                appIconView?.setImageDrawable(meta.icon)
            }
        }
    }

    private fun handleUnlockSuccess() {
        isUnlocking = true
        val pkg = currentLockedPackage
        if (pkg != null) {
            UnlockTracker.unlock(pkg)
        }

        if (prefManager.isWinkAnimationEnabled) {
            lockRootScroll?.visibility = View.INVISIBLE
            val token = pinPad?.entrySessionToken ?: 0
            welcomeOverlay?.play {
                if (isAttached && pinPad?.isEntrySessionCurrent(token) == true) {
                    dismiss(immediate = true)
                }
            }
        } else {
            dismiss(immediate = true)
        }
    }
}
