package com.guardianlock.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnlockTrackerTest {

    private class FakeClock(var elapsedMs: Long = 1_000L) : Clock {
        override fun elapsedRealtimeMs(): Long = elapsedMs
        override fun currentTimeMillis(): Long = 1_700_000_000_000L + elapsedMs
        override fun bootCount(): Int = 1
    }

    @Test
    fun `unlock and lock manage per-package session state`() {
        val store = SessionUnlockStore(FakeClock())
        assertFalse(store.isUnlocked("com.instagram.android"))

        store.unlock("com.instagram.android")
        assertTrue(store.isUnlocked("com.instagram.android"))

        store.lock("com.instagram.android")
        assertFalse(store.isUnlocked("com.instagram.android"))
    }

    @Test
    fun `retainOnlyUnlocked keeps visible split-screen apps and locks hidden ones`() {
        val store = SessionUnlockStore(FakeClock())
        store.unlock("com.instagram.android")
        store.unlock("com.whatsapp")

        store.retainOnlyUnlocked(setOf("com.instagram.android", "com.android.chrome"))

        assertTrue(store.isUnlocked("com.instagram.android"))
        assertFalse(store.isUnlocked("com.whatsapp"))
    }

    @Test
    fun `lockAll clears unlocked apps, foreground package, self-unlock, and permission return`() {
        val store = SessionUnlockStore(FakeClock())
        store.unlock("com.instagram.android")
        store.currentForegroundPackage = "com.instagram.android"
        store.isSelfUnlocked = true
        store.markAwaitingPermissionReturn()

        store.lockAll()

        assertFalse(store.isUnlocked("com.instagram.android"))
        assertNull(store.currentForegroundPackage)
        assertFalse(store.isSelfUnlocked)
        assertFalse(store.hasValidPermissionReturn())
    }

    @Test
    fun `awaitingPermissionReturn is single-use and expires after TTL`() {
        val clock = FakeClock(elapsedMs = 10_000L)
        val store = SessionUnlockStore(clock)

        store.markAwaitingPermissionReturn(ttlMs = 30_000L)
        assertTrue(store.hasValidPermissionReturn())

        // Consuming once invalidates subsequent calls
        assertTrue(store.consumePermissionReturnIfValid())
        assertFalse(store.consumePermissionReturnIfValid())

        // Leaving beyond TTL also expires automatically
        store.markAwaitingPermissionReturn(ttlMs = 30_000L)
        clock.elapsedMs += 30_001L
        assertFalse(store.hasValidPermissionReturn())
        assertFalse(store.consumePermissionReturnIfValid())
    }

    @Test
    fun `revokeSelfUnlock disables Recents bypass without dropping app unlocks`() {
        val store = SessionUnlockStore(FakeClock())
        store.isSelfUnlocked = true
        store.unlock("com.instagram.android")

        store.revokeSelfUnlock()

        assertFalse(store.isSelfUnlocked)
        assertTrue(store.isUnlocked("com.instagram.android"))
    }

    @Test
    fun `grace relock policy keeps app unlocked during window and expires afterward`() {
        val clock = FakeClock(elapsedMs = 5_000L)
        val store = SessionUnlockStore(clock)
        store.unlock("com.instagram.android")

        store.markBackgrounded("com.instagram.android", nowElapsedMs = 5_000L, policy = RelockPolicy.GRACE_15_SECONDS)
        clock.elapsedMs = 14_000L
        assertTrue(store.isUnlocked("com.instagram.android", clock.elapsedMs, RelockPolicy.GRACE_15_SECONDS))

        clock.elapsedMs = 20_000L
        assertFalse(store.isUnlocked("com.instagram.android", clock.elapsedMs, RelockPolicy.GRACE_15_SECONDS))
    }

    @Test
    fun `all relock policy presets round-trip storage keys and honor exact durations`() {
        val timedPolicies = listOf(
            RelockPolicy.GRACE_10_SECONDS to 10_000L,
            RelockPolicy.GRACE_15_SECONDS to 15_000L,
            RelockPolicy.GRACE_30_SECONDS to 30_000L,
            RelockPolicy.GRACE_60_SECONDS to 60_000L,
            RelockPolicy.GRACE_5_MINUTES to 300_000L,
            RelockPolicy.GRACE_15_MINUTES to 900_000L,
        )

        for (policy in RelockPolicy.entries) {
            assertEquals(policy, RelockPolicy.fromStorageKey(policy.storageKey))
        }
        assertEquals(RelockPolicy.IMMEDIATE, RelockPolicy.fromStorageKey("unknown_key"))

        for ((policy, graceMs) in timedPolicies) {
            assertTrue(policy.isGraceTimed)
            val clock = FakeClock(elapsedMs = 10_000L)
            val store = SessionUnlockStore(clock)
            store.unlock("com.instagram.android")
            store.markBackgrounded("com.instagram.android", clock.elapsedMs, policy)

            clock.elapsedMs = 10_000L + graceMs - 1L
            assertTrue(
                "Expected unlocked just before ${policy.storageKey} expiry",
                store.isUnlocked("com.instagram.android", clock.elapsedMs, policy),
            )

            clock.elapsedMs = 10_000L + graceMs
            assertFalse(
                "Expected locked at exact ${policy.storageKey} expiry",
                store.isUnlocked("com.instagram.android", clock.elapsedMs, policy),
            )
        }

        // Screen-off-only remains unlocked across long durations until explicit lockAll()
        val store = SessionUnlockStore(FakeClock())
        store.unlock("com.instagram.android")
        store.markBackgrounded("com.instagram.android", 1_000L, RelockPolicy.ON_SCREEN_OFF_ONLY)
        assertTrue(store.isUnlocked("com.instagram.android", 86_400_000L, RelockPolicy.ON_SCREEN_OFF_ONLY))
        store.lockAll()
        assertFalse(store.isUnlocked("com.instagram.android", 86_400_001L, RelockPolicy.ON_SCREEN_OFF_ONLY))
    }
}
