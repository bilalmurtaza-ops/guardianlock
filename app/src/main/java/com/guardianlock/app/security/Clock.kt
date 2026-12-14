package com.guardianlock.app.security

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/**
 * Time and boot-generation source used across security primitives so lockout
 * cooldowns and permission-return windows rely on monotonic uptime rather than
 * user-mutable wall-clock time, while staying deterministically testable on JVM.
 */
interface Clock {
    fun elapsedRealtimeMs(): Long
    fun currentTimeMillis(): Long
    fun bootCount(): Int
}

/** Pure-JVM fallback clock used when no Android [Context] is supplied. */
object DefaultJvmClock : Clock {
    override fun elapsedRealtimeMs(): Long = System.nanoTime() / 1_000_000L
    override fun currentTimeMillis(): Long = System.currentTimeMillis()
    override fun bootCount(): Int = 0
}

/** Android clock backed by [SystemClock.elapsedRealtime] and `Settings.Global.BOOT_COUNT`. */
class SystemClockProvider(context: Context) : Clock {
    private val appContext = context.applicationContext

    private val cachedBootCount: Int by lazy(LazyThreadSafetyMode.PUBLICATION) {
        try {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, 0)
        } catch (_: Throwable) {
            0
        }
    }

    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

    override fun currentTimeMillis(): Long = System.currentTimeMillis()

    override fun bootCount(): Int = cachedBootCount
}
