package com.guardianlock.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.service.AppLockService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Restarts [AppLockService] off the main thread after device boot or app upgrade.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != ACTION_QUICKBOOT_POWERON &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val userManager = context.getSystemService(UserManager::class.java)
        if (userManager != null && !userManager.isUserUnlocked) {
            return
        }

        val appContext = context.applicationContext
        val pendingResult: PendingResult? = goAsync()
        val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        receiverScope.launch {
            try {
                val prefManager = PreferenceManager.getInstance(appContext)
                prefManager.prewarm()
                if (prefManager.isSetupComplete) {
                    appContext.startForegroundService(Intent(appContext, AppLockService::class.java))
                }
            } catch (_: Exception) {
                // Ignore ForegroundServiceStartNotAllowedException / locked keystore edge cases.
            } finally {
                pendingResult?.finish()
                receiverScope.cancel()
            }
        }
    }
}
