package com.guardianlock.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentCallbacks2
import androidx.appcompat.app.AppCompatDelegate
import com.guardianlock.app.data.AppMetadataCache
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.security.SystemClockProvider
import com.guardianlock.app.security.UnlockTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class GuardianLockApp : Application() {

    companion object {
        const val CHANNEL_ID = "guardian_lock_service"
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Force dark theme always (OLED black)
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        UnlockTracker.configureClock(SystemClockProvider(this))
        createNotificationChannel()

        // Pre-warm encrypted DataStore + locked app icons/labels off the main thread
        // so first UI render and first lock screen display have zero cold-start I/O stutter.
        appScope.launch {
            try {
                val prefManager = PreferenceManager.getInstance(this@GuardianLockApp)
                prefManager.prewarm()
                AppMetadataCache.prewarm(this@GuardianLockApp, prefManager.getLockedApps())
            } catch (_: Exception) {
                // Direct Boot or transient keystore state; components will retry on demand.
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            AppMetadataCache.clear()
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }
}
