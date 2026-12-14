package com.guardianlock.app.receiver

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.UserManager
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class BootReceiverTest {

    @Test
    fun `ignores unrelated broadcast actions without starting service`() {
        val app = RuntimeEnvironment.getApplication()
        val receiver = BootReceiver()

        receiver.onReceive(app, Intent("com.example.UNRELATED_ACTION"))

        val started = Shadows.shadowOf(app).nextStartedService
        assertNull(started)
    }

    @Test
    fun `skips starting service during Direct Boot when user storage is locked`() {
        val app = RuntimeEnvironment.getApplication()
        val userManager = app.getSystemService(Context.USER_SERVICE) as UserManager
        Shadows.shadowOf(userManager).setUserUnlocked(false)

        val receiver = BootReceiver()
        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        val started = Shadows.shadowOf(app).nextStartedService
        assertNull(started)
    }

    @Test
    fun `handles MY_PACKAGE_REPLACED gracefully when no setup completed`() {
        val app = RuntimeEnvironment.getApplication()
        val userManager = app.getSystemService(Context.USER_SERVICE) as UserManager
        Shadows.shadowOf(userManager).setUserUnlocked(true)

        val receiver = BootReceiver()
        receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        // Async coroutine checks empty DataStore; must not start service without setup.
        Thread.sleep(250)
        val started = Shadows.shadowOf(app).nextStartedService
        assertNull(started)
    }
}
