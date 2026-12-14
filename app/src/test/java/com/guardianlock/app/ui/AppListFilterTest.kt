package com.guardianlock.app.ui

import com.guardianlock.app.model.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class AppListFilterTest {

    private val sampleApps = listOf(
        AppInfo("com.whatsapp", "WhatsApp", null, isLocked = false),
        AppInfo("com.instagram.android", "Instagram", null, isLocked = true),
        AppInfo("com.android.settings", "Settings", null, isLocked = false),
        AppInfo("com.google.android.gm", "Gmail", null, isLocked = true),
    )

    @Test
    fun `empty query returns locked apps first then alphabetical order`() {
        val result = AppListFilter.filterAndSort(sampleApps, query = "", lockedOnly = false)
        assertEquals(
            listOf("Gmail", "Instagram", "Settings", "WhatsApp"),
            result.map { it.appName },
        )
    }

    @Test
    fun `query matches either app label or package name case-insensitively`() {
        val byLabel = AppListFilter.filterAndSort(sampleApps, query = "inst", lockedOnly = false)
        assertEquals(listOf("com.instagram.android"), byLabel.map { it.packageName })

        val byPkg = AppListFilter.filterAndSort(sampleApps, query = "GOOGLE.ANDROID.GM", lockedOnly = false)
        assertEquals(listOf("com.google.android.gm"), byPkg.map { it.packageName })
    }

    @Test
    fun `lockedOnly filters out unlocked apps`() {
        val result = AppListFilter.filterAndSort(sampleApps, query = "", lockedOnly = true)
        assertEquals(
            listOf("Gmail", "Instagram"),
            result.map { it.appName },
        )
    }
}
