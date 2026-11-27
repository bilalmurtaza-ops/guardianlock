package com.guardianlock.app.security

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UnlockTrackerTest {

    @Before
    fun setUp() {
        UnlockTracker.lockAll()
        UnlockTracker.isScreenOn = true
        UnlockTracker.awaitingPermissionReturn = false
    }

    @After
    fun tearDown() {
        UnlockTracker.lockAll()
        UnlockTracker.awaitingPermissionReturn = false
    }

    @Test
    fun `unlock and lock manage per-package session state`() {
        assertFalse(UnlockTracker.isUnlocked("com.instagram.android"))

        UnlockTracker.unlock("com.instagram.android")
        assertTrue(UnlockTracker.isUnlocked("com.instagram.android"))

        UnlockTracker.lock("com.instagram.android")
        assertFalse(UnlockTracker.isUnlocked("com.instagram.android"))
    }

    @Test
    fun `retainOnlyUnlocked keeps visible split-screen apps and locks hidden ones`() {
        UnlockTracker.unlock("com.instagram.android")
        UnlockTracker.unlock("com.whatsapp")

        UnlockTracker.retainOnlyUnlocked(setOf("com.instagram.android", "com.android.chrome"))

        assertTrue(UnlockTracker.isUnlocked("com.instagram.android"))
        assertFalse(UnlockTracker.isUnlocked("com.whatsapp"))
    }

    @Test
    fun `lockAll clears unlocked apps, foreground package, and self-unlock gate`() {
        UnlockTracker.unlock("com.instagram.android")
        UnlockTracker.currentForegroundPackage = "com.instagram.android"
        UnlockTracker.isSelfUnlocked = true

        UnlockTracker.lockAll()

        assertFalse(UnlockTracker.isUnlocked("com.instagram.android"))
        assertNull(UnlockTracker.currentForegroundPackage)
        assertFalse(UnlockTracker.isSelfUnlocked)
    }
}
