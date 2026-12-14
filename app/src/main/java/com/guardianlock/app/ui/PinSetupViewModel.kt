package com.guardianlock.app.ui

import androidx.lifecycle.ViewModel
import com.guardianlock.app.security.PinValidator

/**
 * Holds transient PIN creation state strictly in process memory across
 * configuration changes so plaintext PIN digits are never serialized into
 * Android `onSaveInstanceState` Bundles.
 */
class PinSetupViewModel : ViewModel() {

    private var firstPin: CharArray? = null

    var isConfirmMode: Boolean = false
        private set

    var selectedPinLength: Int = PinValidator.DEFAULT_PIN_LENGTH
        private set

    fun setSelectedPinLength(length: Int) {
        if (!isConfirmMode && length in PinValidator.SUPPORTED_LENGTHS) {
            selectedPinLength = length
        }
    }

    fun beginConfirm(pin: String) {
        clearFirstPin()
        firstPin = pin.toCharArray()
        isConfirmMode = true
    }

    fun matchesFirstPin(pin: String): Boolean {
        val stored = firstPin ?: return false
        if (stored.size != pin.length) return false
        var diff = 0
        for (i in stored.indices) {
            diff = diff or (stored[i].code xor pin[i].code)
        }
        return diff == 0
    }

    fun resetToCreate() {
        clearFirstPin()
        isConfirmMode = false
    }

    private fun clearFirstPin() {
        firstPin?.fill('\u0000')
        firstPin = null
    }

    override fun onCleared() {
        clearFirstPin()
        super.onCleared()
    }
}
