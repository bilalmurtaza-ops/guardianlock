package com.guardianlock.app.data

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.LruCache

/**
 * In-memory cache of app labels and icons so LockOverlayController and
 * LockScreenActivity never block the main thread on PackageManager Binder IPC
 * when displaying the lock screen.
 */
object AppMetadataCache {

    data class AppMeta(
        val label: String,
        val icon: Drawable?
    )

    private const val MAX_ENTRIES = 64
    private val cache = LruCache<String, AppMeta>(MAX_ENTRIES)

    fun getCached(packageName: String): AppMeta? = synchronized(cache) {
        cache.get(packageName)
    }

    fun put(packageName: String, label: String, icon: Drawable?) {
        synchronized(cache) {
            cache.put(packageName, AppMeta(label, icon))
        }
    }

    /** Blocking loader — call from Dispatchers.IO only. */
    fun loadAndCache(context: Context, packageName: String): AppMeta {
        getCached(packageName)?.let { return it }
        return try {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            val label = pm.getApplicationLabel(appInfo).toString()
            val icon = pm.getApplicationIcon(appInfo)
            AppMeta(label, icon).also { put(packageName, it.label, it.icon) }
        } catch (_: Exception) {
            AppMeta("Locked App", null)
        }
    }

    /** Pre-warms metadata for locked apps — call from Dispatchers.IO. */
    fun prewarm(context: Context, packageNames: Collection<String>) {
        for (pkg in packageNames) {
            if (getCached(pkg) == null) {
                loadAndCache(context, pkg)
            }
        }
    }

    fun clear() {
        synchronized(cache) {
            cache.evictAll()
        }
    }
}
