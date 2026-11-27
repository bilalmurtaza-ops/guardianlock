package com.guardianlock.app.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.guardianlock.app.R
import com.guardianlock.app.receiver.AdminReceiver
import com.guardianlock.app.security.UnlockTracker
import com.guardianlock.app.service.LockAccessibilityService

class PermsFragment : Fragment() {

    private lateinit var permissionSection: LinearLayout
    private lateinit var statusContainer: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var restrictedSettingsBanner: View

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (::statusText.isInitialized) updatePermissionStatus()
        }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_perms, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        permissionSection = view.findViewById(R.id.permissionSection)
        statusContainer = view.findViewById(R.id.statusContainer)
        statusText = view.findViewById(R.id.statusText)
        restrictedSettingsBanner = view.findViewById(R.id.restrictedSettingsBanner)

        val ctx = requireContext()

        view.findViewById<View>(R.id.btnUsageAccess).setOnClickListener {
            launchSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        view.findViewById<View>(R.id.btnAccessibility).setOnClickListener {
            launchSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        view.findViewById<View>(R.id.btnOverlay).setOnClickListener {
            launchSettings(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${ctx.packageName}")
                )
            )
        }

        view.findViewById<View>(R.id.btnDeviceAdmin).setOnClickListener {
            val component = ComponentName(ctx, AdminReceiver::class.java)
            @Suppress("DEPRECATION")
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component)
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "GuardianLock needs Device Admin to prevent unauthorized uninstallation."
                )
            }
            launchSettings(intent)
        }

        view.findViewById<View>(R.id.btnBattery).setOnClickListener {
            launchSettings(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${ctx.packageName}")
                }
            )
        }

        restrictedSettingsBanner.setOnClickListener {
            launchSettings(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${ctx.packageName}")
                )
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            view.findViewById<View>(R.id.notificationRow).visibility = View.VISIBLE
            view.findViewById<View>(R.id.btnNotification).setOnClickListener {
                UnlockTracker.awaitingPermissionReturn = true
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::statusText.isInitialized) updatePermissionStatus()
    }

    private fun launchSettings(intent: Intent) {
        val ctx = context ?: return
        UnlockTracker.awaitingPermissionReturn = true
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${ctx.packageName}")
                    )
                )
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                } catch (_: Exception) {
                    UnlockTracker.awaitingPermissionReturn = false
                }
            }
        }
    }

    private fun updatePermissionStatus() {
        val ctx = requireContext()

        val usageOk = hasUsageStatsPermission(ctx)
        val accessibilityEnabled = isAccessibilityServiceEnabled(ctx)
        val accessibilityRunning = LockAccessibilityService.isRunning
        val accessibilityOk = accessibilityEnabled && accessibilityRunning
        val overlayOk = Settings.canDrawOverlays(ctx)
        val adminOk = isDeviceAdminEnabled(ctx)
        val batteryOk = isIgnoringBatteryOptimizations(ctx)

        val v = requireView()
        v.findViewById<View>(R.id.checkUsageAccess).visibility =
            if (usageOk) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.checkAccessibility).visibility =
            if (accessibilityOk) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.checkOverlay).visibility =
            if (overlayOk) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.checkDeviceAdmin).visibility =
            if (adminOk) View.VISIBLE else View.GONE
        v.findViewById<View>(R.id.checkBattery).visibility =
            if (batteryOk) View.VISIBLE else View.GONE

        v.findViewById<View>(R.id.btnUsageAccess).isEnabled = !usageOk
        v.findViewById<View>(R.id.btnAccessibility).isEnabled = !accessibilityOk
        v.findViewById<View>(R.id.btnOverlay).isEnabled = !overlayOk
        v.findViewById<View>(R.id.btnDeviceAdmin).isEnabled = !adminOk
        v.findViewById<View>(R.id.btnBattery).isEnabled = !batteryOk

        restrictedSettingsBanner.visibility =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !accessibilityEnabled) {
                View.VISIBLE
            } else {
                View.GONE
            }

        var allGranted = usageOk && accessibilityOk && overlayOk && adminOk && batteryOk

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifOk = ctx.checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            v.findViewById<View>(R.id.checkNotification).visibility =
                if (notifOk) View.VISIBLE else View.GONE
            v.findViewById<View>(R.id.btnNotification).isEnabled = !notifOk
            allGranted = allGranted && notifOk
        }

        if (allGranted) {
            statusText.text = "All permissions granted — Protection active"
            statusText.setTextColor(ctx.getColor(R.color.accent_green))
            statusContainer.setBackgroundResource(R.drawable.bg_status_green)
            permissionSection.visibility = View.GONE
        } else {
            statusText.text = if (accessibilityEnabled && !accessibilityRunning) {
                "Accessibility stopped — Re-enable below"
            } else {
                "Setup required — Grant permissions below"
            }
            statusText.setTextColor(ctx.getColor(R.color.accent_orange))
            statusContainer.setBackgroundResource(R.drawable.bg_error_orange)
            permissionSection.visibility = View.VISIBLE
        }
    }

    private fun hasUsageStatsPermission(ctx: Context): Boolean {
        val appOps = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(),
                ctx.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(),
                ctx.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun isAccessibilityServiceEnabled(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled =
            am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.packageName == ctx.packageName }
    }

    private fun isDeviceAdminEnabled(ctx: Context): Boolean {
        val dpm = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val component = ComponentName(ctx, AdminReceiver::class.java)
        return dpm.isAdminActive(component)
    }

    private fun isIgnoringBatteryOptimizations(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }
}
