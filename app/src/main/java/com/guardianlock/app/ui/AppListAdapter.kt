package com.guardianlock.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.guardianlock.app.databinding.ItemAppBinding
import com.guardianlock.app.model.AppInfo

class AppListAdapter(
    private val onToggle: (AppInfo, Boolean) -> Unit,
) : RecyclerView.Adapter<AppListAdapter.AppViewHolder>() {

    init {
        setHasStableIds(true)
    }

    private val masterApps = mutableListOf<AppInfo>()
    private var displayedApps = mutableListOf<AppInfo>()
    private var currentQuery: String = ""
    private var showLockedOnly: Boolean = false

    private val stableIds = HashMap<String, Long>()
    private var nextStableId = 1L

    var isHapticEnabled: Boolean = true

    fun submitApps(newApps: List<AppInfo>) {
        masterApps.clear()
        masterApps.addAll(newApps)
        applyFilter()
    }

    fun filter(query: String, lockedOnly: Boolean = showLockedOnly) {
        currentQuery = query
        showLockedOnly = lockedOnly
        applyFilter()
    }

    fun updateLockedState(packageName: String, isLocked: Boolean) {
        val masterIdx = masterApps.indexOfFirst { it.packageName == packageName }
        if (masterIdx >= 0) {
            masterApps[masterIdx] = masterApps[masterIdx].copy(isLocked = isLocked)
        }
        applyFilter()
    }

    private fun applyFilter() {
        val newDisplayed = AppListFilter.filterAndSort(masterApps, currentQuery, showLockedOnly)
            .toMutableList()
        val diff = DiffUtil.calculateDiff(AppDiffCallback(displayedApps, newDisplayed))
        displayedApps = newDisplayed
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemId(position: Int): Long {
        val pkg = displayedApps[position].packageName
        return stableIds.getOrPut(pkg) { nextStableId++ }
    }

    class AppViewHolder(val binding: ItemAppBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return AppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        val app = displayedApps[position]

        holder.binding.appIcon.setImageDrawable(app.icon)
        holder.binding.appName.text = app.appName
        holder.binding.appPackageName.text = app.packageName

        holder.binding.lockSwitch.isHapticEnabled = isHapticEnabled
        holder.binding.lockSwitch.onCheckedChangeListener = null
        holder.binding.lockSwitch.setChecked(app.isLocked, animate = false)
        holder.binding.lockSwitch.onCheckedChangeListener = { isChecked ->
            val adapterPos = holder.bindingAdapterPosition
            if (adapterPos != RecyclerView.NO_POSITION && adapterPos < displayedApps.size) {
                val current = displayedApps[adapterPos]
                val updatedApp = current.copy(isLocked = isChecked)

                val masterIndex = masterApps.indexOfFirst { it.packageName == current.packageName }
                if (masterIndex >= 0) masterApps[masterIndex] = updatedApp
                displayedApps[adapterPos] = updatedApp

                onToggle(updatedApp, isChecked)
            }
        }

        holder.itemView.setOnClickListener {
            holder.binding.lockSwitch.setChecked(!holder.binding.lockSwitch.isChecked, animate = true)
        }
    }

    override fun getItemCount() = displayedApps.size
}

private class AppDiffCallback(
    private val oldList: List<AppInfo>,
    private val newList: List<AppInfo>,
) : DiffUtil.Callback() {
    override fun getOldListSize() = oldList.size
    override fun getNewListSize() = newList.size

    override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
        oldList[oldItemPosition].packageName == newList[newItemPosition].packageName

    override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
        oldList[oldItemPosition] == newList[newItemPosition]
}
