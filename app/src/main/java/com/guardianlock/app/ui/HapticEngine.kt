package com.guardianlock.app.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * Premium, iPhone-grade haptic feedback engine.
 *
 * Three distinct feels mirror iOS UIFeedbackGenerator families:
 *  keyTap    — crisp, focused click  (UIImpactFeedbackGenerator.medium)
 *  deleteTap — deeper, weighted thud (UIImpactFeedbackGenerator.heavy)
 *  error     — triple-pulse rejection (UINotificationFeedbackGenerator.error)
 *
 * All effects fire on ACTION_DOWN for zero-latency tactile response.
 * API 29+: uses the actuator's native predefined effects for the closest
 *          possible match to iPhone's linear resonant actuator feel.
 * API 26–28: falls back to tight one-shot pulses at near-max amplitude.
 */
object HapticEngine {

    /** Crisp digit key-press — immediate, short, clean. */
    fun keyTap(context: Context) {
        val vib = context.getSystemService(Vibrator::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
        } else {
            vib.vibrate(VibrationEffect.createOneShot(12, 220))
        }
    }

    /** Heavier delete-key impact — more mass, same precision. */
    fun deleteTap(context: Context) {
        val vib = context.getSystemService(Vibrator::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
        } else {
            vib.vibrate(VibrationEffect.createOneShot(20, 255))
        }
    }

    /**
     * Wrong-PIN triple-thud pattern.
     * Three sharp pulses with short gaps — unmistakable rejection signal.
     */
    fun error(context: Context) {
        val vib = context.getSystemService(Vibrator::class.java) ?: return
        // timings: [delay, on, off, on, off, on]
        val timings    = longArrayOf(0, 38, 60, 38, 60, 38)
        val amplitudes = intArrayOf(  0, 230,  0, 230,  0, 230)
        vib.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
    }
}
