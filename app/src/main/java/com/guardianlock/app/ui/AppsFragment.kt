package com.guardianlock.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.guardianlock.app.R
import com.guardianlock.app.data.AppMetadataCache
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.databinding.FragmentAppsBinding
import com.guardianlock.app.model.AppInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppsFragment : Fragment() {

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 160L
        const val SETTINGS_PACKAGE = "com.android.settings"
    }

    private var _binding: FragmentAppsBinding? = null
    private val binding get() = _binding!!

    private lateinit var prefManager: PreferenceManager
    private lateinit var appListAdapter: AppListAdapter
    private var searchDebounceJob: Job? = null
    private var loadAppsJob: Job? = null
    private var currentQuery: String = ""
    private var showLockedOnly: Boolean = false
    private var packageReceiverRegistered = false

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isAdded && _binding != null) {
                loadApps()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentAppsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefManager = PreferenceManager.getInstance(requireContext())

        appListAdapter = AppListAdapter { appInfo, isLocked ->
            if (isLocked) {
                prefManager.addLockedApp(appInfo.packageName)
                AppMetadataCache.put(appInfo.packageName, appInfo.appName, appInfo.icon)
            } else {
                prefManager.removeLockedApp(appInfo.packageName)
            }
            updateLockedCount()
            updateSettingsTipVisibility()
            if (showLockedOnly && !isLocked) {
                appListAdapter.filter(currentQuery, lockedOnly = true)
                updateEmptyState()
            }
        }
        appListAdapter.isHapticEnabled = prefManager.isHapticFeedbackEnabled

        binding.appListRecyclerView.setHasFixedSize(true)
        binding.appListRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.appListRecyclerView.adapter = appListAdapter

        setupSearchControls()
        setupFilterPills()
        setupSettingsTip()
        loadApps(showSpinner = true)
    }

    override fun onStart() {
        super.onStart()
        registerPackageReceiver()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            appListAdapter.isHapticEnabled = prefManager.isHapticFeedbackEnabled
            updateLockedCount()
            updateSettingsTipVisibility()
        }
    }

    override fun onStop() {
        unregisterPackageReceiver()
        super.onStop()
    }

    override fun onDestroyView() {
        searchDebounceJob?.cancel()
        loadAppsJob?.cancel()
        _binding?.appListRecyclerView?.adapter = null
        if (::appListAdapter.isInitialized) {
            appListAdapter.clear()
        }
        _binding = null
        super.onDestroyView()
    }

    private fun setupSearchControls() {
        binding.searchBar.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val query = s?.toString().orEmpty()
                    currentQuery = query
                    binding.btnClearSearch.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                    searchDebounceJob?.cancel()
                    searchDebounceJob = viewLifecycleOwner.lifecycleScope.launch {
                        delay(SEARCH_DEBOUNCE_MS)
                        appListAdapter.filter(query, showLockedOnly)
                        updateEmptyState()
                    }
                }
                override fun afterTextChanged(s: Editable?) {}
            },
        )
        binding.btnClearSearch.setOnClickListener {
            binding.searchBar.text?.clear()
        }
    }

    private fun setupFilterPills() {
        binding.filterAllButton.setOnClickListener { setFilterMode(lockedOnly = false) }
        binding.filterLockedButton.setOnClickListener { setFilterMode(lockedOnly = true) }
        renderFilterPills()
    }

    private fun setFilterMode(lockedOnly: Boolean) {
        if (showLockedOnly == lockedOnly) return
        showLockedOnly = lockedOnly
        renderFilterPills()
        appListAdapter.filter(currentQuery, showLockedOnly)
        updateEmptyState()
    }

    private fun renderFilterPills() {
        styleFilterPill(binding.filterAllButton, selected = !showLockedOnly)
        styleFilterPill(binding.filterLockedButton, selected = showLockedOnly)
    }

    private fun styleFilterPill(view: TextView, selected: Boolean) {
        val ctx = context ?: return
        if (selected) {
            view.setBackgroundResource(R.drawable.bg_permission_button)
            view.setTextColor(ctx.getColor(R.color.text_primary))
        } else {
            view.background = null
            view.setTextColor(ctx.getColor(R.color.text_secondary))
        }
    }

    private fun setupSettingsTip() {
        binding.btnLockSettingsTip.setOnClickListener {
            prefManager.addLockedApp(SETTINGS_PACKAGE)
            appListAdapter.updateLockedState(SETTINGS_PACKAGE, isLocked = true)
            updateLockedCount()
            updateSettingsTipVisibility()
            updateEmptyState()
        }
        updateSettingsTipVisibility()
    }

    private fun loadApps(showSpinner: Boolean = false) {
        val ctx = context?.applicationContext ?: return
        val lockedApps = prefManager.getLockedApps()

        if (showSpinner && _binding != null) {
            binding.loadingProgressBar.visibility = View.VISIBLE
            binding.emptyStateText.visibility = View.GONE
        }

        loadAppsJob?.cancel()
        loadAppsJob = viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { buildAppList(ctx, lockedApps) }
            if (_binding == null) return@launch
            binding.loadingProgressBar.visibility = View.GONE
            appListAdapter.submitApps(loaded, preSorted = true)
            updateLockedCount()
            updateSettingsTipVisibility()
            updateEmptyState()
        }
    }

    private fun buildAppList(ctx: Context, lockedApps: Set<String>): List<AppInfo> {
        val pm = ctx.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)

        val seenPackages = HashSet<String>(resolveInfos.size + 1)
        val result = ArrayList<AppInfo>(resolveInfos.size + 1)

        for (ri in resolveInfos) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == ctx.packageName || !seenPackages.add(pkg)) continue

            val label = ri.loadLabel(pm).toString()
            val icon = ri.loadIcon(pm)
            val isLocked = lockedApps.contains(pkg)
            if (isLocked) {
                AppMetadataCache.put(pkg, label, icon)
            }

            result.add(
                AppInfo(
                    packageName = pkg,
                    appName = label,
                    icon = icon,
                    isLocked = isLocked,
                ),
            )
        }

        // Ensure Settings can always be locked even if hidden/renamed from launcher queries on some OEMs.
        if (SETTINGS_PACKAGE !in seenPackages) {
            try {
                val settingsInfo = pm.getApplicationInfo(SETTINGS_PACKAGE, 0)
                val label = pm.getApplicationLabel(settingsInfo).toString()
                val icon = pm.getApplicationIcon(settingsInfo)
                val isLocked = lockedApps.contains(SETTINGS_PACKAGE)
                if (isLocked) {
                    AppMetadataCache.put(SETTINGS_PACKAGE, label, icon)
                }
                result.add(
                    AppInfo(
                        packageName = SETTINGS_PACKAGE,
                        appName = label,
                        icon = icon,
                        isLocked = isLocked,
                    ),
                )
            } catch (_: Exception) {
            }
        }

        return AppListFilter.filterAndSort(result, query = "", lockedOnly = false)
    }

    private fun updateLockedCount() {
        val b = _binding ?: return
        val count = prefManager.getLockedApps().size
        b.lockedCountText.text = resources.getQuantityString(R.plurals.apps_locked_count, count, count)
    }

    private fun updateSettingsTipVisibility() {
        val b = _binding ?: return
        b.settingsTipCard.visibility = if (prefManager.isAppLocked(SETTINGS_PACKAGE)) {
            View.GONE
        } else {
            View.VISIBLE
        }
    }

    private fun updateEmptyState() {
        val b = _binding ?: return
        if (b.loadingProgressBar.isVisible) return
        val isEmpty = appListAdapter.itemCount == 0
        b.emptyStateText.visibility = if (isEmpty) View.VISIBLE else View.GONE
        if (isEmpty) {
            b.emptyStateText.setText(
                if (showLockedOnly && currentQuery.isBlank()) {
                    R.string.apps_empty_locked
                } else {
                    R.string.apps_empty_search
                },
            )
        }
    }

    private fun registerPackageReceiver() {
        if (packageReceiverRegistered) return
        val ctx = context ?: return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            ctx,
            packageReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        packageReceiverRegistered = true
    }

    private fun unregisterPackageReceiver() {
        if (!packageReceiverRegistered) return
        try {
            context?.unregisterReceiver(packageReceiver)
        } catch (_: Exception) {
        }
        packageReceiverRegistered = false
    }
}
