package com.guardianlock.app.ui

import android.app.Application
import android.content.Intent
import androidx.core.os.bundleOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class LockScreenActivityTest {

    @Test
    fun `launching without EXTRA_PACKAGE_NAME finishes cleanly without UninitializedPropertyAccessException`() {
        val controller = Robolectric.buildActivity(LockScreenActivity::class.java, Intent())
        val activity = controller.create().get()

        assertTrue(activity.isFinishing)
        assertNull(LockScreenActivity.activeLockedPackage)

        controller.destroy()
        assertNull(LockScreenActivity.activeLockedPackage)
    }

    @Test
    fun `launching with EXTRA_PACKAGE_NAME tracks activeLockedPackage and cleans up on destroy`() {
        val intent = Intent().apply {
            putExtras(bundleOf(LockScreenActivity.EXTRA_PACKAGE_NAME to "com.instagram.android"))
        }
        val controller = Robolectric.buildActivity(LockScreenActivity::class.java, intent)
        val activity = controller.setup().get()

        assertFalse(activity.isFinishing)
        assertEquals("com.instagram.android", LockScreenActivity.activeLockedPackage)

        controller.pause().stop().destroy()
        assertNull(LockScreenActivity.activeLockedPackage)
    }

    @Test
    fun `dismissActive finishes active LockScreenActivity and clears activeLockedPackage`() {
        val intent = Intent().apply {
            putExtras(bundleOf(LockScreenActivity.EXTRA_PACKAGE_NAME to "com.whatsapp"))
        }
        val controller = Robolectric.buildActivity(LockScreenActivity::class.java, intent)
        val activity = controller.setup().get()

        assertFalse(activity.isFinishing)
        assertEquals("com.whatsapp", LockScreenActivity.activeLockedPackage)

        LockScreenActivity.dismissActive()

        assertTrue(activity.isFinishing)
        assertNull(LockScreenActivity.activeLockedPackage)
        controller.destroy()
    }
}
