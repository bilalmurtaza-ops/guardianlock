package com.guardianlock.app.data

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.LruCache
import com.guardianlock.app.R

/**
 * In-memory cache of app labels and icons so [com.guardianlock.app.ui.LockOverlayController]
 * and [com.guardianlock.app.ui.LockScreenActivity] avoid main-thread PackageManager Binder IPC
 * when displaying the lock screen.
 *
 * Returns mutated drawable clones per lookup so multiple ImageViews never share mutable state.
 */
object AppMetadataCache {

    data class AppMeta(
        val label: String,
        val icon: Drawable?,
    )

    private const val MAX_ENTRIES = 64
    private val cache = LruCache<String, AppMeta>(MAX_ENTRIES)

    fun getCached(packageName: String): AppMeta? = synchronized(cache) {
        cache.get(packageName)?.let { cloneMeta(it) }
    }

    fun contains(packageName: String): Boolean = synchronized(cache) {
        cache.get(packageName) != null
    }

    fun put(packageName: String, label: String, icon: Drawable?) {
        synchronized(cache) {
            cache.put(packageName, AppMeta(label, icon))
        }
    }

    fun invalidate(packageName: String) {
        synchronized(cache) {
            cache.remove(packageName)
        }
    }

    /** Blocking loader — call from Dispatchers.IO only. */
    fun loadAndCache(context: Context, packageName: String): AppMeta {
        getCached(packageName)?.let { return it }
        return fetchAndStore(context, packageName)?.let { cloneMeta(it) }
            ?: AppMeta(context.getString(R.string.fallback_locked_app), null)
    }

    /** Pre-warms metadata for locked apps — call from Dispatchers.IO. */
    fun prewarm(context: Context, packageNames: Collection<String>) {
        for (pkg in packageNames) {
            if (!contains(pkg)) {
                fetchAndStore(context, pkg)
            }
        }
    }

    private fun fetchAndStore(context: Context, packageName: String): AppMeta? = try {
        val pm = context.packageManager
        val appInfo = pm.getApplicationInfo(packageName, 0)
        val label = pm.getApplicationLabel(appInfo).toString()
        val icon = pm.getApplicationIcon(appInfo)
        val entry = AppMeta(label, icon)
        synchronized(cache) {
            cache.put(packageName, entry)
        }
        entry
    } catch (_: Exception) {
        null
    }

    fun clear() {
        synchronized(cache) {
            cache.evictAll()
        }
    }

    private fun cloneMeta(entry: AppMeta): AppMeta {
        val safeIcon = entry.icon?.constantState?.newDrawable()?.mutate() ?: entry.icon
        return AppMeta(entry.label, safeIcon)
    }
}
