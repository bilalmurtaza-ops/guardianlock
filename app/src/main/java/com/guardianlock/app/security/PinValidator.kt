package com.guardianlock.app.security

/**
 * Pure-JVM validator for PIN creation and PIN-change flows.
 */
object PinValidator {

    val SUPPORTED_LENGTHS: Set<Int> = setOf(4, 6)
    const val DEFAULT_PIN_LENGTH = 4

    enum class InvalidReason {
        INVALID_LENGTH,
        NON_DIGIT_CHARACTERS,
        MISMATCH,
        SAME_AS_CURRENT,
    }

    sealed class ValidationResult {
        data object Valid : ValidationResult()
        data class Invalid(val reason: InvalidReason) : ValidationResult()
    }

    private val commonWeakPins = setOf(
        "1212", "2121", "1122", "2211", "2580", "0852", "1379", "2468", "1004", "2000",
        "121212", "112233", "123123", "654321", "123456",
    )

    fun validateNewPin(pin: String, expectedLength: Int): ValidationResult {
        if (expectedLength !in SUPPORTED_LENGTHS || pin.length != expectedLength) {
            return ValidationResult.Invalid(InvalidReason.INVALID_LENGTH)
        }
        if (!pin.all { it in '0'..'9' }) {
            return ValidationResult.Invalid(InvalidReason.NON_DIGIT_CHARACTERS)
        }
        return ValidationResult.Valid
    }

    fun validatePinChange(
        currentPin: String,
        expectedCurrentLength: Int,
        newPin: String,
        confirmPin: String,
        expectedNewLength: Int,
    ): ValidationResult {
        val currentCheck = validateNewPin(currentPin, expectedCurrentLength)
        if (currentCheck !is ValidationResult.Valid) return currentCheck

        val newCheck = validateNewPin(newPin, expectedNewLength)
        if (newCheck !is ValidationResult.Valid) return newCheck

        if (newPin != confirmPin) {
            return ValidationResult.Invalid(InvalidReason.MISMATCH)
        }
        if (newPin == currentPin) {
            return ValidationResult.Invalid(InvalidReason.SAME_AS_CURRENT)
        }
        return ValidationResult.Valid
    }

    /**
     * Returns `true` for trivially guessable PINs (all identical digits, consecutive
     * ascending/descending sequences, or common keypad patterns) so the UI can warn
     * the user without blocking deliberate choices.
     */
    fun isWeakPin(pin: String): Boolean {
        if (pin.length < 4 || !pin.all { it in '0'..'9' }) return false
        if (pin in commonWeakPins) return true
        if (pin.all { it == pin[0] }) return true

        val diffs = pin.zipWithNext { a, b -> b - a }
        return diffs.all { it == 1 } || diffs.all { it == -1 }
    }
}
