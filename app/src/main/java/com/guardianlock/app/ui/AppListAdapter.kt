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
    private val masterIndexByPackage = HashMap<String, Int>()
    private var displayedApps = mutableListOf<AppInfo>()
    private var currentQuery: String = ""
    private var showLockedOnly: Boolean = false

    private val stableIds = HashMap<String, Long>()
    private var nextStableId = 1L

    var isHapticEnabled: Boolean = true

    fun submitApps(newApps: List<AppInfo>, preSorted: Boolean = false) {
        masterApps.clear()
        masterApps.addAll(newApps)
        masterIndexByPackage.clear()
        for (i in masterApps.indices) {
            masterIndexByPackage[masterApps[i].packageName] = i
        }
        applyFilter(preSorted = preSorted)
    }

    fun filter(query: String, lockedOnly: Boolean = showLockedOnly) {
        currentQuery = query
        showLockedOnly = lockedOnly
        applyFilter(preSorted = false)
    }

    fun updateLockedState(packageName: String, isLocked: Boolean) {
        val masterIdx = masterIndexByPackage[packageName] ?: return
        masterApps[masterIdx] = masterApps[masterIdx].copy(isLocked = isLocked)
        applyFilter(preSorted = false)
    }

    fun clear() {
        masterApps.clear()
        displayedApps.clear()
        masterIndexByPackage.clear()
        stableIds.clear()
    }

    private fun applyFilter(preSorted: Boolean) {
        val newDisplayed = if (preSorted && currentQuery.isEmpty() && !showLockedOnly) {
            ArrayList(masterApps)
        } else {
            AppListFilter.filterAndSort(masterApps, currentQuery, showLockedOnly)
                .toMutableList()
        }
        val diff = DiffUtil.calculateDiff(AppDiffCallback(displayedApps, newDisplayed))
        displayedApps = newDisplayed
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemId(position: Int): Long {
        val pkg = displayedApps[position].packageName
        return stableIds.getOrPut(pkg) { nextStableId++ }
    }

    class AppViewHolder(val binding: ItemAppBinding) : RecyclerView.ViewHolder(binding.root) {
        var isBinding = false
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val holder = AppViewHolder(binding)
        binding.lockSwitch.onCheckedChangeListener = { isChecked ->
            if (!holder.isBinding) {
                handleSwitchToggled(holder.bindingAdapterPosition, isChecked)
            }
        }
        holder.itemView.setOnClickListener {
            binding.lockSwitch.setChecked(!binding.lockSwitch.isChecked, animate = true)
        }
        return holder
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        val app = displayedApps[position]
        holder.isBinding = true
        holder.binding.appIcon.setImageDrawable(app.icon)
        holder.binding.appName.text = app.appName
        holder.binding.appPackageName.text = app.packageName
        holder.binding.lockSwitch.isHapticEnabled = isHapticEnabled
        holder.binding.lockSwitch.setChecked(app.isLocked, animate = false)
        holder.isBinding = false
    }

    private fun handleSwitchToggled(adapterPos: Int, isChecked: Boolean) {
        if (adapterPos == RecyclerView.NO_POSITION || adapterPos >= displayedApps.size) return
        val current = displayedApps[adapterPos]
        val updatedApp = current.copy(isLocked = isChecked)
        val masterIndex = masterIndexByPackage[current.packageName]
        if (masterIndex != null && masterIndex < masterApps.size) {
            masterApps[masterIndex] = updatedApp
        }
        displayedApps[adapterPos] = updatedApp
        onToggle(updatedApp, isChecked)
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
