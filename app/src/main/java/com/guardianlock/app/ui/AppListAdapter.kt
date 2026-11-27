package com.guardianlock.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.guardianlock.app.R
import com.guardianlock.app.model.AppInfo

class AppListAdapter(
    private val onToggle: (AppInfo, Boolean) -> Unit
) : RecyclerView.Adapter<AppListAdapter.AppViewHolder>() {

    init {
        setHasStableIds(true)
    }

    private val masterApps = mutableListOf<AppInfo>()
    private var displayedApps = mutableListOf<AppInfo>()
    private var currentQuery: String = ""

    private val stableIds = HashMap<String, Long>()
    private var nextStableId = 1L

    fun submitApps(newApps: List<AppInfo>) {
        masterApps.clear()
        masterApps.addAll(newApps)
        filter(currentQuery)
    }

    fun filter(query: String) {
        currentQuery = query.trim().lowercase()
        val newDisplayed = if (currentQuery.isEmpty()) {
            masterApps.toMutableList()
        } else {
            masterApps.filter {
                it.appName.lowercase().contains(currentQuery) ||
                    it.packageName.lowercase().contains(currentQuery)
            }.toMutableList()
        }
        val diff = DiffUtil.calculateDiff(AppDiffCallback(displayedApps, newDisplayed))
        displayedApps = newDisplayed
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemId(position: Int): Long {
        val pkg = displayedApps[position].packageName
        return stableIds.getOrPut(pkg) { nextStableId++ }
    }

    class AppViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.appIcon)
        val name: TextView = view.findViewById(R.id.appName)
        val packageName: TextView = view.findViewById(R.id.appPackageName)
        val lockSwitch: PremiumToggle = view.findViewById(R.id.lockSwitch)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_app, parent, false)
        return AppViewHolder(view)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        val app = displayedApps[position]

        holder.icon.setImageDrawable(app.icon)
        holder.name.text = app.appName
        holder.packageName.text = app.packageName

        holder.lockSwitch.onCheckedChangeListener = null
        holder.lockSwitch.setChecked(app.isLocked, animate = false)
        holder.lockSwitch.onCheckedChangeListener = { isChecked ->
            val updatedApp = app.copy(isLocked = isChecked)

            val masterIndex = masterApps.indexOfFirst { it.packageName == app.packageName }
            if (masterIndex >= 0) masterApps[masterIndex] = updatedApp

            val displayIndex = displayedApps.indexOfFirst { it.packageName == app.packageName }
            if (displayIndex >= 0) displayedApps[displayIndex] = updatedApp

            onToggle(updatedApp, isChecked)
            // Keep in-place mutation without notifyItemChanged so PremiumToggle's spring plays smoothly.
        }

        holder.itemView.setOnClickListener {
            holder.lockSwitch.setChecked(!holder.lockSwitch.isChecked, animate = true)
        }
    }

    override fun getItemCount() = displayedApps.size
}

private class AppDiffCallback(
    private val oldList: List<AppInfo>,
    private val newList: List<AppInfo>
) : DiffUtil.Callback() {
    override fun getOldListSize() = oldList.size
    override fun getNewListSize() = newList.size

    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
        oldList[oldItemPosition].packageName == newList[newItemPosition].packageName

    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
        oldList[oldItemPosition] == newList[newItemPosition]
}
