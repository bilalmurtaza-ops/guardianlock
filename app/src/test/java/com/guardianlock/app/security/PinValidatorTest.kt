package com.guardianlock.app.security

import com.guardianlock.app.security.PinValidator.InvalidReason
import com.guardianlock.app.security.PinValidator.ValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinValidatorTest {

    @Test
    fun `validateNewPin accepts valid 4 and 6 digit numeric PINs`() {
        assertEquals(ValidationResult.Valid, PinValidator.validateNewPin("4829", 4))
        assertEquals(ValidationResult.Valid, PinValidator.validateNewPin("739104", 6))
    }

    @Test
    fun `validateNewPin rejects wrong length, unsupported length, and non-digits`() {
        assertEquals(
            ValidationResult.Invalid(InvalidReason.INVALID_LENGTH),
            PinValidator.validateNewPin("123", 4),
        )
        assertEquals(
            ValidationResult.Invalid(InvalidReason.INVALID_LENGTH),
            PinValidator.validateNewPin("12345", 5),
        )
        assertEquals(
            ValidationResult.Invalid(InvalidReason.NON_DIGIT_CHARACTERS),
            PinValidator.validateNewPin("12a4", 4),
        )
    }

    @Test
    fun `validatePinChange checks current length, new length, mismatch, and reuse`() {
        assertEquals(
            ValidationResult.Valid,
            PinValidator.validatePinChange("4829", 4, "739104", "739104", 6),
        )
        assertEquals(
            ValidationResult.Invalid(InvalidReason.MISMATCH),
            PinValidator.validatePinChange("4829", 4, "7391", "7392", 4),
        )
        assertEquals(
            ValidationResult.Invalid(InvalidReason.SAME_AS_CURRENT),
            PinValidator.validatePinChange("4829", 4, "4829", "4829", 4),
        )
        assertEquals(
            ValidationResult.Invalid(InvalidReason.INVALID_LENGTH),
            PinValidator.validatePinChange("48", 4, "7391", "7391", 4),
        )
    }

    @Test
    fun `isWeakPin flags repeated, sequential, and common keypad PINs`() {
        assertTrue(PinValidator.isWeakPin("0000"))
        assertTrue(PinValidator.isWeakPin("999999"))
        assertTrue(PinValidator.isWeakPin("1234"))
        assertTrue(PinValidator.isWeakPin("654321"))
        assertTrue(PinValidator.isWeakPin("2580"))
        assertTrue(PinValidator.isWeakPin("1212"))

        assertFalse(PinValidator.isWeakPin("4829"))
        assertFalse(PinValidator.isWeakPin("739104"))
    }
}
