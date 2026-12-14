package com.guardianlock.app.ui

import com.guardianlock.app.security.PinValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinSetupViewModelTest {

    @Test
    fun `initial state defaults to 4-digit create mode`() {
        val vm = PinSetupViewModel()
        assertEquals(PinValidator.DEFAULT_PIN_LENGTH, vm.selectedPinLength)
        assertFalse(vm.isConfirmMode)
        assertFalse(vm.matchesFirstPin("1234"))
    }

    @Test
    fun `pin length can change in create mode but not after entering confirm mode`() {
        val vm = PinSetupViewModel()
        vm.setSelectedPinLength(6)
        assertEquals(6, vm.selectedPinLength)

        vm.beginConfirm("739104")
        assertTrue(vm.isConfirmMode)
        vm.setSelectedPinLength(4)
        assertEquals(6, vm.selectedPinLength)
    }

    @Test
    fun `confirm and reset lifecycle verifies match and wipes stored PIN`() {
        val vm = PinSetupViewModel()
        vm.beginConfirm("4829")
        assertTrue(vm.matchesFirstPin("4829"))
        assertFalse(vm.matchesFirstPin("9999"))

        vm.resetToCreate()
        assertFalse(vm.isConfirmMode)
        assertFalse(vm.matchesFirstPin("4829"))
    }
}
