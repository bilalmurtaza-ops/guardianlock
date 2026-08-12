package com.guardianlock.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.appcompat.app.AppCompatDelegate

class GuardianLockApp : Application() {

    companion object {
        const val CHANNEL_ID = "guardian_lock_service"
        const val CHANNEL_NAME = "App Lock Service"
    }

    override fun onCreate() {
        super.onCreate()
        // Force dark theme always (OLED black)
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps GuardianLock running to protect your apps"
            setShowBadge(false)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }
}
