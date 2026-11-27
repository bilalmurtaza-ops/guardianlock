package com.guardianlock.app.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.guardianlock.app.R
import com.guardianlock.app.data.AppMetadataCache
import com.guardianlock.app.data.PreferenceManager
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

    private lateinit var prefManager: PreferenceManager
    private lateinit var appListRecyclerView: RecyclerView
    private lateinit var appListAdapter: AppListAdapter
    private lateinit var lockedCountText: TextView
    private lateinit var searchBar: EditText
    private var searchDebounceJob: Job? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_apps, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefManager = PreferenceManager.getInstance(requireContext())

        lockedCountText = view.findViewById(R.id.lockedCountText)
        searchBar = view.findViewById(R.id.searchBar)
        appListRecyclerView = view.findViewById(R.id.appListRecyclerView)

        searchBar.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString().orEmpty()
                searchDebounceJob?.cancel()
                searchDebounceJob = viewLifecycleOwner.lifecycleScope.launch {
                    delay(SEARCH_DEBOUNCE_MS)
                    appListAdapter.filter(query)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        appListAdapter = AppListAdapter { appInfo, isLocked ->
            if (isLocked) {
                prefManager.addLockedApp(appInfo.packageName)
                AppMetadataCache.put(appInfo.packageName, appInfo.appName, appInfo.icon)
            } else {
                prefManager.removeLockedApp(appInfo.packageName)
            }
            updateLockedCount()
        }

        appListRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        appListRecyclerView.adapter = appListAdapter

        loadApps()
    }

    override fun onResume() {
        super.onResume()
        if (::lockedCountText.isInitialized) updateLockedCount()
    }

    private fun loadApps() {
        val ctx = requireContext().applicationContext
        val lockedApps = prefManager.getLockedApps()

        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { buildAppList(ctx, lockedApps) }
            appListAdapter.submitApps(loaded)
            updateLockedCount()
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
                    isLocked = isLocked
                )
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
                        isLocked = isLocked
                    )
                )
            } catch (_: Exception) {
            }
        }

        result.sortWith(compareByDescending<AppInfo> { it.isLocked }.thenBy { it.appName.lowercase() })
        return result
    }

    private fun updateLockedCount() {
        val count = prefManager.getLockedApps().size
        lockedCountText.text = "$count app${if (count != 1) "s" else ""} locked"
    }
}
