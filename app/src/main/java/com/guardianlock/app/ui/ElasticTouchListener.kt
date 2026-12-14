package com.guardianlock.app.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * Elastic touch feedback: scales down on press, tracks drag with subtle rubber-band
 * translation, springs back with overshoot on release, and delegates clicks through
 * standard [View.performClick] so TalkBack, Switch Access, and keyboard remain intact.
 */
class ElasticTouchListener(
    private val scaleDown: Float = 0.88f,
    private val maxTranslationDp: Float = 10f,
    private val onDown: (() -> Unit)? = null,
) : View.OnTouchListener {

    private companion object {
        val PRESS_INTERPOLATOR = DecelerateInterpolator(2f)
        val SPRING_BACK_INTERPOLATOR = OvershootInterpolator(3.2f)
    }

    private var startX = 0f
    private var startY = 0f
    private var cachedMaxTranslationPx = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        if (!v.isEnabled) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.rawX
                startY = event.rawY
                cachedMaxTranslationPx = maxTranslationDp * v.resources.displayMetrics.density
                onDown?.invoke()
                v.animate().cancel()
                v.animate()
                    .scaleX(scaleDown)
                    .scaleY(scaleDown)
                    .setDuration(130)
                    .setInterpolator(PRESS_INTERPOLATOR)
                    .start()
            }
            MotionEvent.ACTION_MOVE -> {
                val maxTranslation = cachedMaxTranslationPx
                val dx = ((event.rawX - startX) * 0.25f).coerceIn(-maxTranslation, maxTranslation)
                val dy = ((event.rawY - startY) * 0.25f).coerceIn(-maxTranslation, maxTranslation)
                v.translationX = dx
                v.translationY = dy
            }
            MotionEvent.ACTION_UP -> {
                springBack(v)
                if (event.x in 0f..v.width.toFloat() && event.y in 0f..v.height.toFloat()) {
                    v.performClick()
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
            .setInterpolator(SPRING_BACK_INTERPOLATOR)
            .start()
    }
}
