package com.guardianlock.app.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout

/**
 * Full-screen overlay that plays a wink-only success animation.
 *
 * Trigger via [play]; safely cancel via [cancel].
 */
class WelcomeAnimationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private inner class WinkFaceView(ctx: Context) : View(ctx) {

        /** 0 → both eyes open · 1 → left eye fully winked */
        var winkProgress: Float = 0f
            set(v) { field = v.coerceIn(0f, 1f); invalidate() }

        // Filled white with a soft luminous halo (requires LAYER_TYPE_SOFTWARE)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
            setShadowLayer(20f, 0f, 0f, 0x70FFFFFF)
        }

        // Thick rounded stroke for smile + wink arc
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            setShadowLayer(20f, 0f, 0f, 0x70FFFFFF)
        }

        private fun dp(v: Float) = v * resources.displayMetrics.density

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f

            val eyeRadius  = dp(7.5f)
            val eyeSpacing = dp(26f)
            val eyeY       = cy - dp(13f)
            strokePaint.strokeWidth = dp(5.5f)

            // ── Right eye – always open solid circle ──────────────────
            canvas.drawCircle(cx + eyeSpacing, eyeY, eyeRadius, fillPaint)

            // ── Left eye – winks ──────────────────────────────────────
            drawWinkingEye(canvas, cx - eyeSpacing, eyeY, eyeRadius)

            // ── Smile – elegant quadratic bezier ─────────────────────
            val smHalf  = dp(30f)
            val smBaseY = cy + dp(11f)
            val smDepth = dp(18f)
            val smile = Path().apply {
                moveTo(cx - smHalf, smBaseY)
                quadTo(cx, smBaseY + smDepth, cx + smHalf, smBaseY)
            }
            canvas.drawPath(smile, strokePaint)
        }

        private fun drawWinkingEye(canvas: Canvas, ex: Float, ey: Float, r: Float) {
            when {
                // 0.0 → 0.48 : squash circle vertically until it disappears
                winkProgress < 0.48f -> {
                    val squashY = (1f - winkProgress / 0.48f).coerceAtLeast(0.01f)
                    canvas.save()
                    canvas.scale(1f, squashY, ex, ey)
                    canvas.drawCircle(ex, ey, r, fillPaint)
                    canvas.restore()
                }
                // 0.48 → 1.0 : draw closed-eye arch that expands as eye "settles shut"
                else -> {
                    val t = ((winkProgress - 0.48f) / 0.52f).coerceIn(0f, 1f)
                    // arch widens: starts narrow then reaches full eye width
                    val hw = r * (0.48f + t * 0.68f)
                    val depth = dp(3.5f)
                    val arch = Path().apply {
                        moveTo(ex - hw, ey)
                        quadTo(ex, ey - depth, ex + hw, ey)
                    }
                    canvas.drawPath(arch, strokePaint)
                }
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    //  Child views
    // ─────────────────────────────────────────────────────────────────────

    private val faceView: WinkFaceView
    private var winkAnimator: ValueAnimator? = null
    private var cancelled = false

    private fun px(dp: Float) = (dp * resources.displayMetrics.density).toInt()

    init {
        // Fully opaque — covers all app content the instant it's shown; no bleed-through
        setBackgroundColor(Color.argb(255, 5, 5, 8))
        setLayerType(LAYER_TYPE_HARDWARE, null)

        // ── Wink face ──────────────────────────────────────────────────
        faceView = WinkFaceView(context).apply {
            alpha = 0f
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }
        addView(faceView, LayoutParams(px(168f), px(130f), Gravity.CENTER))

        alpha      = 0f
        visibility = GONE
    }

    // ─────────────────────────────────────────────────────────────────────
    //  Public API
    // ─────────────────────────────────────────────────────────────────────

    /** Start the animation. [onEnd] is called once the overlay has faded out. */
    fun play(onEnd: () -> Unit) {
        cancelled = false
        visibility = VISIBLE
        alpha      = 1f   // instant full coverage — background opaque from frame 1

        // Reset all child state
        faceView.apply {
            alpha        = 0f
            translationY = px(32f).toFloat()
            winkProgress = 0f
        }

        // Face slides in, then winks
        faceView.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(420)
            .setStartDelay(80)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .withEndAction {
                animateWink(onEnd)
            }
            .start()
    }

    /** Cancel all pending animations and hide immediately (call from onDestroy). */
    fun cancel() {
        cancelled = true
        winkAnimator?.cancel()
        winkAnimator = null
        handler?.removeCallbacksAndMessages(null)
        faceView.animate().cancel()
        animate().cancel()
        visibility = GONE
    }

    // ─────────────────────────────────────────────────────────────────────
    //  Private animation stages
    // ─────────────────────────────────────────────────────────────────────

    private fun animateWink(onEnd: () -> Unit) {
        // Brief pause, then the eye closes with a smooth decelerate curve
        winkAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration     = 580
            startDelay   = 175
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { faceView.winkProgress = animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    // Hold the wink, then fade out
                    postDelayed({ if (!cancelled) exitAndFinish(onEnd) }, 640)
                }
            })
        }
        winkAnimator?.start()
    }

    private fun exitAndFinish(onEnd: () -> Unit) {
        if (cancelled) return
        animate()
            .alpha(0f)
            .setDuration(370)
            .setInterpolator(AccelerateInterpolator(1.7f))
            .withEndAction {
                if (!cancelled) onEnd()
                visibility = GONE
            }
            .start()
    }
}
