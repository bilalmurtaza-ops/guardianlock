package com.guardianlock.app.ui

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Tactile haptic feedback engine using modern VibratorManager (API 31+)
 * and VibrationAttributes.USAGE_TOUCH (API 33+) for low-latency keypad response.
 */
object HapticEngine {

    private val KEY_TAP_EFFECT: VibrationEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
    } else {
        VibrationEffect.createOneShot(12, 220)
    }

    private val DELETE_TAP_EFFECT: VibrationEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
    } else {
        VibrationEffect.createOneShot(20, 255)
    }

    private val ERROR_EFFECT: VibrationEffect = VibrationEffect.createWaveform(
        longArrayOf(0, 38, 60, 38, 60, 38),
        intArrayOf(0, 230, 0, 230, 0, 230),
        -1,
    )

    private val TOUCH_ATTRIBUTES: VibrationAttributes? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_TOUCH)
                .build()
        } else {
            null
        }

    @Volatile
    private var vibratorResolved = false

    @Volatile
    private var cachedVibrator: Vibrator? = null

    @Volatile
    private var cachedHasVibrator = false

    fun keyTap(context: Context) {
        vibrate(context, KEY_TAP_EFFECT)
    }

    fun deleteTap(context: Context) {
        vibrate(context, DELETE_TAP_EFFECT)
    }

    fun error(context: Context) {
        vibrate(context, ERROR_EFFECT)
    }

    private fun vibrate(context: Context, effect: VibrationEffect) {
        val vib = resolveVibrator(context) ?: return
        if (!cachedHasVibrator) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && TOUCH_ATTRIBUTES != null) {
                vib.vibrate(effect, TOUCH_ATTRIBUTES)
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(effect)
            }
        } catch (_: Exception) {
        }
    }

    private fun resolveVibrator(context: Context): Vibrator? {
        if (!vibratorResolved) {
            synchronized(this) {
                if (!vibratorResolved) {
                    val appCtx = context.applicationContext ?: context
                    val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        appCtx.getSystemService(VibratorManager::class.java)?.defaultVibrator
                    } else {
                        @Suppress("DEPRECATION")
                        appCtx.getSystemService(Vibrator::class.java)
                    }
                    cachedVibrator = vib
                    cachedHasVibrator = vib?.hasVibrator() == true
                    vibratorResolved = true
                }
            }
        }
        return cachedVibrator
    }
}
