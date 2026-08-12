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
    private val apps: MutableList<AppInfo>,
    private val onToggle: (AppInfo, Boolean) -> Unit
) : RecyclerView.Adapter<AppListAdapter.AppViewHolder>() {

    init {
        setHasStableIds(true)
    }

    /** Filtered subset currently displayed. */
    private var filteredApps: MutableList<AppInfo> = apps
    private var currentQuery: String = ""

    fun filter(query: String) {
        currentQuery = query.trim().lowercase()
        val newFiltered = if (currentQuery.isEmpty()) {
            apps
        } else {
            apps.filter {
                it.appName.lowercase().contains(currentQuery) ||
                it.packageName.lowercase().contains(currentQuery)
            }.toMutableList()
        }
        // DiffUtil instead of notifyDataSetChanged(): a full rebind on every keystroke
        // flickers and throws away in-flight item state; this only touches rows that
        // actually entered/left/moved within the filtered set.
        val diff = DiffUtil.calculateDiff(AppDiffCallback(filteredApps, newFiltered))
        filteredApps = newFiltered
        diff.dispatchUpdatesTo(this)
    }

    /** Re-apply current filter (call after the backing list changes). */
    fun refilter() = filter(currentQuery)

    override fun getItemId(position: Int): Long = filteredApps[position].packageName.hashCode().toLong()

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
        val app = filteredApps[position]

        holder.icon.setImageDrawable(app.icon)
        holder.name.text = app.appName
        holder.packageName.text = app.packageName

        // Remove listener before setting checked to avoid triggering callback
        holder.lockSwitch.onCheckedChangeListener = null
        holder.lockSwitch.setChecked(app.isLocked, animate = false)
        holder.lockSwitch.onCheckedChangeListener = { isChecked ->
            val updatedApp = app.copy(isLocked = isChecked)

            // Update master record
            val masterIndex = apps.indexOfFirst { it.packageName == app.packageName }
            if (masterIndex >= 0) apps[masterIndex] = updatedApp

            // Update filter record so scrolling maintains state
            if (filteredApps !== apps) {
                val filterIndex = filteredApps.indexOfFirst { it.packageName == app.packageName }
                if (filterIndex >= 0) filteredApps[filterIndex] = updatedApp
            }

            onToggle(app, isChecked)
            // Removed refilter() / notifyDataSetChanged() entirely here to allow the toggle animation to play smoothly
        }

        holder.itemView.setOnClickListener {
            holder.lockSwitch.setChecked(!holder.lockSwitch.isChecked, animate = true)
        }
    }

    override fun getItemCount() = filteredApps.size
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
        oldList[oldItemPosition] == newList[newItemPosition] // AppInfo is a data class
}
