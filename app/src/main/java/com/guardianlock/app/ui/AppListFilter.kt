package com.guardianlock.app.ui

import com.guardianlock.app.model.AppInfo

/**
 * Pure-JVM filtering and sorting helper for installed apps.
 */
object AppListFilter {

    fun filterAndSort(
        apps: List<AppInfo>,
        query: String,
        lockedOnly: Boolean,
    ): List<AppInfo> {
        val normalized = query.trim().lowercase()
        return apps
            .asSequence()
            .filter { !lockedOnly || it.isLocked }
            .filter {
                normalized.isEmpty() ||
                    it.appName.lowercase().contains(normalized) ||
                    it.packageName.lowercase().contains(normalized)
            }
            .sortedWith(
                compareByDescending<AppInfo> { it.isLocked }
                    .thenBy { it.appName.lowercase() },
            )
            .toList()
    }
}
