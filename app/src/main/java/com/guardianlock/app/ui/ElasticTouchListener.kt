package com.guardianlock.app.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * iOS 26-style elastic touch: scales down on press, follows drag with rubber-band
 * translation, and springs back with overshoot on release.
 */
class ElasticTouchListener(
    private val scaleDown: Float = 0.88f,
    private val maxTranslationDp: Float = 10f,
    private val onDown: (() -> Unit)? = null,
    private val onClick: (() -> Unit)? = null
) : View.OnTouchListener {

    private var startX = 0f
    private var startY = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        if (!v.isEnabled) return false

        val maxTranslation = maxTranslationDp * v.resources.displayMetrics.density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.rawX
                startY = event.rawY
                onDown?.invoke()
                v.animate().cancel()
                v.animate()
                    .scaleX(scaleDown)
                    .scaleY(scaleDown)
                    .setDuration(130)
                    .setInterpolator(DecelerateInterpolator(2f))
                    .start()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ((event.rawX - startX) * 0.25f).coerceIn(-maxTranslation, maxTranslation)
                val dy = ((event.rawY - startY) * 0.25f).coerceIn(-maxTranslation, maxTranslation)
                v.translationX = dx
                v.translationY = dy
            }
            MotionEvent.ACTION_UP -> {
                springBack(v)
                if (event.x in 0f..v.width.toFloat() && event.y in 0f..v.height.toFloat()) {
                    onClick?.invoke()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                springBack(v)
            }
        }
        return true
    }

    private fun springBack(v: View) {
        v.animate()
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .translationY(0f)
            .setDuration(420)
            .setInterpolator(OvershootInterpolator(3.2f))
            .start()
    }
}
