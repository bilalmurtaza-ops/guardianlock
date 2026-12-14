package com.guardianlock.app.ui

import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.fragment.app.Fragment
import com.guardianlock.app.R
import com.guardianlock.app.databinding.FragmentPermsBinding
import com.guardianlock.app.receiver.AdminReceiver
import com.guardianlock.app.security.UnlockTracker
import com.guardianlock.app.service.LockAccessibilityService
import com.guardianlock.app.service.PermissionChecker

class PermsFragment : Fragment() {

    private var _binding: FragmentPermsBinding? = null
    private val binding get() = _binding!!

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (_binding != null) updatePermissionStatus()
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentPermsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()

        binding.btnUsageAccess.setOnClickListener {
            val targeted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, "package:${ctx.packageName}".toUri())
            } else {
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            }
            launchSettings(targeted, fallback = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        binding.btnAccessibility.setOnClickListener {
            launchSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnOverlay.setOnClickListener {
            launchSettings(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${ctx.packageName}".toUri()),
            )
        }

        binding.btnDeviceAdmin.setOnClickListener {
            val component = ComponentName(ctx, AdminReceiver::class.java)

            @Suppress("DEPRECATION")
            val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component)
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    getString(R.string.device_admin_description),
                )
            }
            launchSettings(intent)
        }

        binding.btnBattery.setOnClickListener {
            openBatteryOptimizationSettings(ctx.packageName)
        }

        binding.restrictedSettingsBanner.setOnClickListener {
            launchSettings(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri()),
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            binding.notificationRow.visibility = View.VISIBLE
            binding.btnNotification.setOnClickListener {
                UnlockTracker.markAwaitingPermissionReturn()
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) updatePermissionStatus()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationSettings(packageName: String) {
        launchSettings(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = "package:$packageName".toUri()
            },
        )
    }

    private fun launchSettings(intent: Intent, fallback: Intent? = null) {
        val ctx = context ?: return
        UnlockTracker.markAwaitingPermissionReturn()
        try {
            startActivity(intent)
        } catch (_: Exception) {
            if (fallback != null) {
                try {
                    startActivity(fallback)
                    return
                } catch (_: Exception) {
                }
            }
            try {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri()),
                )
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                } catch (_: Exception) {
                    UnlockTracker.clearPermissionReturn()
                }
            }
        }
    }

    private fun updatePermissionStatus() {
        val ctx = context ?: return
        val b = _binding ?: return

        val usageOk = PermissionChecker.hasUsageStatsPermission(ctx)
        val accessibilityEnabled = PermissionChecker.isAccessibilityServiceEnabled(ctx)
        val accessibilityRunning = LockAccessibilityService.isRunning
        val accessibilityOk = accessibilityEnabled && accessibilityRunning
        val overlayOk = PermissionChecker.canDrawOverlays(ctx)
        val adminOk = PermissionChecker.isDeviceAdminEnabled(ctx)
        val batteryOk = PermissionChecker.isIgnoringBatteryOptimizations(ctx)

        bindPermissionRow(b.checkUsageAccess, b.btnUsageAccess, granted = usageOk)
        bindPermissionRow(b.checkAccessibility, b.btnAccessibility, granted = accessibilityOk)
        bindPermissionRow(b.checkOverlay, b.btnOverlay, granted = overlayOk)
        bindPermissionRow(b.checkDeviceAdmin, b.btnDeviceAdmin, granted = adminOk)
        bindPermissionRow(b.checkBattery, b.btnBattery, granted = batteryOk)

        val showRestrictedBanner =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !accessibilityEnabled
        b.restrictedSettingsBanner.visibility = if (showRestrictedBanner) View.VISIBLE else View.GONE

        var allGranted = usageOk && accessibilityOk && overlayOk && adminOk && batteryOk

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifOk = PermissionChecker.hasNotificationPermission(ctx)
            bindPermissionRow(b.checkNotification, b.btnNotification, granted = notifOk)
            allGranted = allGranted && notifOk
        }

        if (allGranted) {
            b.statusText.setText(R.string.perms_status_all_granted)
            b.statusText.setTextColor(ctx.getColor(R.color.accent_green))
            b.statusText.setBackgroundResource(R.drawable.bg_status_green)
        } else {
            val statusResId = if (accessibilityEnabled && !accessibilityRunning) {
                R.string.perms_status_accessibility_stopped
            } else {
                R.string.perms_status_setup_required
            }
            b.statusText.setText(statusResId)
            b.statusText.setTextColor(ctx.getColor(R.color.accent_orange))
            b.statusText.setBackgroundResource(R.drawable.bg_error_orange)
        }
    }

    private fun bindPermissionRow(checkIcon: View, actionButton: TextView, granted: Boolean) {
        checkIcon.visibility = if (granted) View.VISIBLE else View.GONE
        actionButton.isEnabled = !granted
        actionButton.alpha = if (granted) 0.55f else 1f
        actionButton.setText(if (granted) R.string.perms_btn_granted else R.string.perms_btn_grant)
    }
}
