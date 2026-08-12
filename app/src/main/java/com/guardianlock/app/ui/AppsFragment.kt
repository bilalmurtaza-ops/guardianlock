package com.guardianlock.app.ui

import android.content.Context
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
import com.guardianlock.app.data.PreferenceManager
import com.guardianlock.app.model.AppInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppsFragment : Fragment() {

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 200L
    }

    private lateinit var prefManager: PreferenceManager
    private lateinit var appListRecyclerView: RecyclerView
    private lateinit var appListAdapter: AppListAdapter
    private lateinit var lockedCountText: TextView
    private lateinit var searchBar: EditText
    private val apps = mutableListOf<AppInfo>()
    private var searchDebounceJob: Job? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_apps, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefManager = PreferenceManager(requireContext())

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

        appListAdapter = AppListAdapter(apps) { appInfo, isLocked ->
            if (isLocked) {
                prefManager.addLockedApp(appInfo.packageName)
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

    /**
     * PackageManager enumeration + icon decoding for every installed app is
     * genuinely slow on a phone with hundreds of apps — doing it synchronously
     * on the main thread (as this used to) is a guaranteed jank/ANR risk.
     * viewLifecycleOwner.lifecycleScope auto-cancels this if the view is torn
     * down mid-load, so there's no risk of touching a dead RecyclerView.
     */
    private fun loadApps() {
        val ctx = requireContext().applicationContext
        val lockedApps = prefManager.getLockedApps()

        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { buildAppList(ctx, lockedApps) }
            apps.clear()
            apps.addAll(loaded)
            appListAdapter.refilter()
            updateLockedCount()
        }
    }

    private fun buildAppList(ctx: Context, lockedApps: Set<String>): List<AppInfo> {
        val pm = ctx.packageManager
        val installedApps = pm.getInstalledApplications(PackageManager.GET_META_DATA)

        val result = ArrayList<AppInfo>(installedApps.size)
        for (appInfo in installedApps) {
            if (appInfo.packageName == ctx.packageName) continue
            if (pm.getLaunchIntentForPackage(appInfo.packageName) == null) continue

            result.add(
                AppInfo(
                    packageName = appInfo.packageName,
                    appName = pm.getApplicationLabel(appInfo).toString(),
                    icon = pm.getApplicationIcon(appInfo),
                    isLocked = lockedApps.contains(appInfo.packageName)
                )
            )
        }

        result.sortWith(compareByDescending<AppInfo> { it.isLocked }.thenBy { it.appName.lowercase() })
        return result
    }

    private fun updateLockedCount() {
        val count = prefManager.getLockedApps().size
        lockedCountText.text = "$count app${if (count != 1) "s" else ""} locked"
    }
}
