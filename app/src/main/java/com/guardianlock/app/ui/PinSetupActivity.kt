package com.guardianlock.app.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.guardianlock.app.R
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.databinding.ActivityPinSetupBinding
import com.guardianlock.app.security.PinValidator
import com.guardianlock.app.security.UnlockTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PinSetupActivity : AppCompatActivity() {

    private val viewModel: PinSetupViewModel by viewModels()
    private lateinit var binding: ActivityPinSetupBinding
    private lateinit var prefManager: PreferenceManager
    private lateinit var pinPad: PinPadController

    private var isVerifyMode = false
    private var isSavingPin = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        // Prevent screenshots and Recents previews for security.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )

        binding = ActivityPinSetupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.setupRootScroll) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        prefManager = PreferenceManager.getInstance(this)
        prefManager.ensureLoadedBlocking()
        isVerifyMode = prefManager.isSetupComplete

        if (prefManager.storageWasReset && !isVerifyMode) {
            binding.storageResetBanner.visibility = View.VISIBLE
        }

        val activePinLength = if (isVerifyMode) prefManager.pinLength else viewModel.selectedPinLength

        pinPad = PinPadController(
            context = this,
            rootView = binding.setupRootScroll,
            scope = lifecycleScope,
            prefManager = prefManager,
            lockoutGateEnabled = { isVerifyMode },
            completeDelayMs = if (isVerifyMode) 0L else 70L,
            isHostAlive = { !isFinishing && !isDestroyed },
            onPinEntered = ::onPinEntered,
        )
        pinPad.setPinLength(activePinLength)
        pinPad.setupNumPad()

        setupPinLengthSelector()
        setupBackHandler()
        renderModeHeader()
    }

    override fun onResume() {
        super.onResume()
        if (isVerifyMode) pinPad.resumeLockoutCountdownIfNeeded()
    }

    override fun onDestroy() {
        if (::pinPad.isInitialized) {
            pinPad.destroy()
        }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::pinPad.isInitialized && pinPad.handleKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun setupPinLengthSelector() {
        binding.btnPinLength4.setOnClickListener { updateSelectedPinLength(4) }
        binding.btnPinLength6.setOnClickListener { updateSelectedPinLength(6) }
        renderPinLengthPills()
    }

    private fun updateSelectedPinLength(length: Int) {
        if (isVerifyMode || viewModel.isConfirmMode || viewModel.selectedPinLength == length) return
        viewModel.setSelectedPinLength(length)
        pinPad.setPinLength(length)
        pinPad.hideError()
        renderPinLengthPills()
        renderModeHeader()
    }

    private fun renderPinLengthPills() {
        val len = viewModel.selectedPinLength
        styleSegmentedPill(binding.btnPinLength4, selected = len == 4)
        styleSegmentedPill(binding.btnPinLength6, selected = len == 6)
    }

    private fun styleSegmentedPill(view: TextView, selected: Boolean) {
        if (selected) {
            view.setBackgroundResource(R.drawable.bg_permission_button)
            view.setTextColor(getColor(R.color.text_primary))
        } else {
            view.background = null
            view.setTextColor(getColor(R.color.text_secondary))
        }
    }

    private fun renderModeHeader() {
        val len = viewModel.selectedPinLength
        when {
            isVerifyMode -> {
                binding.pinLengthSelector.visibility = View.GONE
                binding.titleText.setText(R.string.pin_setup_verify_title)
                binding.subtitleText.setText(R.string.pin_setup_verify_subtitle)
            }
            viewModel.isConfirmMode -> {
                binding.pinLengthSelector.visibility = View.GONE
                binding.titleText.setText(R.string.pin_setup_confirm_title)
                binding.subtitleText.text = getString(R.string.pin_setup_confirm_subtitle, len)
            }
            else -> {
                binding.pinLengthSelector.visibility = View.VISIBLE
                binding.titleText.setText(R.string.pin_setup_create_title)
                binding.subtitleText.text = getString(R.string.pin_setup_create_subtitle, len)
            }
        }
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isVerifyMode) {
                        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        startActivity(homeIntent)
                    } else if (viewModel.isConfirmMode) {
                        viewModel.resetToCreate()
                        renderModeHeader()
                        pinPad.resetPin()
                        pinPad.hideError()
                    } else {
                        finish()
                    }
                }
            },
        )
    }

    private fun onPinEntered(pin: String) {
        if (isSavingPin) return
        when {
            isVerifyMode -> pinPad.verifyStoredPin(pin, onSuccess = ::navigateToMain)
            viewModel.isConfirmMode -> confirmNewPin(pin)
            else -> {
                viewModel.beginConfirm(pin)
                renderModeHeader()
                pinPad.resetPin()
                if (PinValidator.isWeakPin(pin)) {
                    pinPad.showError(getString(R.string.pin_setup_weak_warning), isWarning = true)
                } else {
                    pinPad.hideError()
                }
            }
        }
    }

    private fun confirmNewPin(pin: String) {
        if (viewModel.matchesFirstPin(pin)) {
            isSavingPin = true
            pinPad.setInputEnabled(false)
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.Default) {
                        prefManager.savePin(pin)
                    }
                    prefManager.acknowledgeStorageReset()
                    if (!isFinishing && !isDestroyed) {
                        navigateToMain()
                    }
                } catch (_: Exception) {
                    if (!isFinishing && !isDestroyed) {
                        pinPad.showError(getString(R.string.pin_setup_save_error))
                        pinPad.resetPin()
                    }
                } finally {
                    isSavingPin = false
                    if (!isFinishing && !isDestroyed) {
                        pinPad.setInputEnabled(true)
                    }
                }
            }
        } else {
            pinPad.showError(getString(R.string.pin_setup_mismatch_error))
            viewModel.resetToCreate()
            renderModeHeader()
            pinPad.shakeAndReset()
        }
    }

    private fun navigateToMain() {
        UnlockTracker.isSelfUnlocked = true
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
