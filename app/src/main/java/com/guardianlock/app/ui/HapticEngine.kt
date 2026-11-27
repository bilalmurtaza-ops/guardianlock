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

    fun keyTap(context: Context) {
        val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
        } else {
            VibrationEffect.createOneShot(12, 220)
        }
        vibrate(context, effect)
    }

    fun deleteTap(context: Context) {
        val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
        } else {
            VibrationEffect.createOneShot(20, 255)
        }
        vibrate(context, effect)
    }

    fun error(context: Context) {
        val timings = longArrayOf(0, 38, 60, 38, 60, 38)
        val amplitudes = intArrayOf(0, 230, 0, 230, 0, 230)
        vibrate(context, VibrationEffect.createWaveform(timings, amplitudes, -1))
    }

    private fun vibrate(context: Context, effect: VibrationEffect) {
        val vib = getVibrator(context) ?: return
        if (!vib.hasVibrator()) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_TOUCH)
                    .build()
                vib.vibrate(effect, attrs)
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(effect)
            }
        } catch (_: Exception) {
        }
    }

    private fun getVibrator(context: Context): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
    }
}
