package com.guardianlock.app.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/**
 * Full-screen overlay that plays a fast, 120Hz-tuned wink success animation.
 *
 * Allocates its GPU hardware layer strictly while playing and releases it on
 * completion or [cancel] to avoid holding idle VRAM between locks, while
 * respecting the system Reduce Motion setting ([ValueAnimator.areAnimatorsEnabled]).
 */
class WelcomeAnimationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    private inner class WinkFaceView(ctx: Context) : View(ctx) {

        /** 0 -> both eyes open · 1 -> left eye fully winked */
        var winkProgress: Float = 0f
            set(v) {
                field = v.coerceIn(0f, 1f)
                invalidate()
            }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
            setShadowLayer(20f, 0f, 0f, 0x70FFFFFF)
        }

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            setShadowLayer(20f, 0f, 0f, 0x70FFFFFF)
        }

        private val smilePath = Path()
        private val archPath = Path()

        private fun dp(v: Float) = v * resources.displayMetrics.density

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f

            val eyeRadius = dp(7.5f)
            val eyeSpacing = dp(26f)
            val eyeY = cy - dp(13f)
            strokePaint.strokeWidth = dp(5.5f)

            // Right eye – always open solid circle
            canvas.drawCircle(cx + eyeSpacing, eyeY, eyeRadius, fillPaint)

            // Left eye – winks
            drawWinkingEye(canvas, cx - eyeSpacing, eyeY, eyeRadius)

            // Smile – quadratic bezier using pre-allocated Path
            val smHalf = dp(30f)
            val smBaseY = cy + dp(11f)
            val smDepth = dp(18f)
            smilePath.reset()
            smilePath.moveTo(cx - smHalf, smBaseY)
            smilePath.quadTo(cx, smBaseY + smDepth, cx + smHalf, smBaseY)
            canvas.drawPath(smilePath, strokePaint)
        }

        private fun drawWinkingEye(canvas: Canvas, ex: Float, ey: Float, r: Float) {
            if (winkProgress < 0.48f) {
                val squashY = (1f - winkProgress / 0.48f).coerceAtLeast(0.01f)
                canvas.save()
                canvas.scale(1f, squashY, ex, ey)
                canvas.drawCircle(ex, ey, r, fillPaint)
                canvas.restore()
            } else {
                val t = ((winkProgress - 0.48f) / 0.52f).coerceIn(0f, 1f)
                val hw = r * (0.48f + t * 0.68f)
                val depth = dp(3.5f)
                archPath.reset()
                archPath.moveTo(ex - hw, ey)
                archPath.quadTo(ex, ey - depth, ex + hw, ey)
                canvas.drawPath(archPath, strokePaint)
            }
        }
    }

    private val faceView: WinkFaceView
    private var winkAnimator: ValueAnimator? = null
    private var exitRunnable: Runnable? = null
    private var cancelled = false

    private fun px(dp: Float) = (dp * resources.displayMetrics.density).toInt()

    init {
        setBackgroundColor(Color.argb(255, 5, 5, 8))

        faceView = WinkFaceView(context).apply {
            alpha = 0f
            // setShadowLayer is hardware-accelerated on API 28+; only use software layer on API 26-27.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                setLayerType(LAYER_TYPE_SOFTWARE, null)
            }
        }
        addView(faceView, LayoutParams(px(168f), px(130f), Gravity.CENTER))

        alpha = 0f
        visibility = GONE
    }

    fun play(onEnd: () -> Unit) {
        cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            onEnd()
            return
        }
        cancelled = false
        setLayerType(LAYER_TYPE_HARDWARE, null)
        visibility = VISIBLE
        alpha = 1f

        faceView.apply {
            alpha = 0f
            translationY = px(24f).toFloat()
            winkProgress = 0f
        }

        faceView.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(140)
            .setStartDelay(20)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .withEndAction {
                if (!cancelled) animateWink(onEnd)
            }
            .start()
    }

    fun cancel() {
        cancelled = true
        winkAnimator?.cancel()
        winkAnimator = null
        exitRunnable?.let { removeCallbacks(it) }
        exitRunnable = null
        faceView.animate().cancel()
        animate().cancel()
        setLayerType(LAYER_TYPE_NONE, null)
        visibility = GONE
    }

    private fun animateWink(onEnd: () -> Unit) {
        winkAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200
            startDelay = 40
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { faceView.winkProgress = animatedValue as Float }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (cancelled) return
                        val runnable = Runnable { if (!cancelled) exitAndFinish(onEnd) }
                        exitRunnable = runnable
                        postDelayed(runnable, 130)
                    }
                },
            )
        }
        winkAnimator?.start()
    }

    private fun exitAndFinish(onEnd: () -> Unit) {
        if (cancelled) return
        animate()
            .alpha(0f)
            .setDuration(150)
            .setInterpolator(AccelerateInterpolator(1.7f))
            .withEndAction {
                setLayerType(LAYER_TYPE_NONE, null)
                visibility = GONE
                if (!cancelled) onEnd()
            }
            .start()
    }
}
