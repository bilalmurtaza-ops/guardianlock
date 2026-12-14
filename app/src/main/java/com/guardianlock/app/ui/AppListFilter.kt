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
        val normalized = query.trim()
        return apps
            .asSequence()
            .filter { !lockedOnly || it.isLocked }
            .filter {
                normalized.isEmpty() ||
                    it.appName.contains(normalized, ignoreCase = true) ||
                    it.packageName.contains(normalized, ignoreCase = true)
            }
            .sortedWith(
                compareByDescending<AppInfo> { it.isLocked }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.appName },
            )
            .toList()
    }
}
