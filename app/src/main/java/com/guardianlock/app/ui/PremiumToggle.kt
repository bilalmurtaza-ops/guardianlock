package com.guardianlock.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs

/**
 * Bespoke "liquid" toggle switch — replaces the old fixed-duration
 * tween-based switch with one driven entirely by spring physics.
 *
 * Three things set this apart from a stock Switch:
 *  - Squash & stretch: the thumb morphs into a soft pill in the direction
 *    of travel, proportional to the spring's *live velocity* at that exact
 *    frame — a real liquid-droplet effect, not a canned animation curve.
 *  - Liquid fill wipe: the track's ON color isn't a hard swap, it's wiped
 *    in behind the thumb as it travels, like the thumb is pushing color
 *    across the track.
 *  - Full drag support: press and drag the thumb like a real switch —
 *    release past the midpoint, or flick it, to commit; drag back to
 *    cancel. Whatever the finger was doing, the settle spring picks up
 *    from exactly that position and velocity, so motion never jumps.
 */
class PremiumToggle(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var _isChecked = false

    var isChecked: Boolean
        get() = _isChecked
        set(value) = setChecked(value, animate = isAttachedToWindow)

    /** Programmatic set — RecyclerView bind (animate = false) or a row-tap proxy. */
    fun setChecked(checked: Boolean, animate: Boolean) {
        if (_isChecked == checked) return
        _isChecked = checked
        if (animate) {
            springToState(checked)
        } else {
            positionSpring.cancel()
            thumbPosition = if (checked) 1f else 0f
            thumbVelocity = 0f
            invalidate()
        }
        onCheckedChangeListener?.invoke(checked)
    }

    var onCheckedChangeListener: ((Boolean) -> Unit)? = null

    private fun dp(v: Float) = v * resources.displayMetrics.density

    // ── Dimensions — deliberately larger and a snugger thumb-to-track fit
    // than a stock switch, closer to a hand-tuned premium component. ──
    private val trackHeight = dp(36f)
    private val trackWidth = dp(64f)
    private val thumbRadius = dp(16f)
    private val statusDotRadius = dp(5f)
    private val thumbTravel get() = trackWidth - thumbRadius * 2f - 4f

    // ── Live motion state ──
    private var thumbPosition = 0f   // 0 = OFF … 1 = ON, driven by positionSpring
    private var thumbVelocity = 0f   // px/sec, sampled live off the spring each frame
    private var pressScale = 1f
    private var glowOpacity = 0f     // one-shot "commit" bloom flash

    init {
        // setShadowLayer only reliably renders through the software pipeline
        // pre-API 28; this view is tiny so the software-render cost is negligible.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    // ── Springs ──
    private val thumbPositionProperty = object : FloatPropertyCompat<PremiumToggle>("thumbPosition") {
        override fun getValue(obj: PremiumToggle) = obj.thumbPosition
        override fun setValue(obj: PremiumToggle, value: Float) {
            obj.thumbPosition = value
            obj.invalidate()
        }
    }

    private val pressScaleProperty = object : FloatPropertyCompat<PremiumToggle>("pressScale") {
        override fun getValue(obj: PremiumToggle) = obj.pressScale
        override fun setValue(obj: PremiumToggle, value: Float) {
            obj.pressScale = value
            obj.invalidate()
        }
    }

    private val positionSpring = SpringAnimation(this, thumbPositionProperty).apply {
        spring = SpringForce(0f).apply {
            stiffness = 380f
            dampingRatio = 0.62f // slightly underdamped: one soft overshoot, never floppy
        }
        addUpdateListener { _, _, velocity -> thumbVelocity = velocity }
        addEndListener { _, canceled, _, _ -> if (!canceled) thumbVelocity = 0f }
    }

    private val pressSpring = SpringAnimation(this, pressScaleProperty).apply {
        spring = SpringForce(1f).apply {
            stiffness = 900f
            dampingRatio = 1f
        }
    }

    private fun springToState(checked: Boolean) {
        positionSpring.spring.stiffness = 380f
        positionSpring.spring.dampingRatio = 0.62f
        positionSpring.animateToFinalPosition(if (checked) 1f else 0f)
        if (checked) startGlowPulse()
    }

    private var glowAnimator: ValueAnimator? = null

    private fun startGlowPulse() {
        glowAnimator?.cancel()
        glowAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 550
            addUpdateListener {
                glowOpacity = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    // ── Touch: tap to flip, drag the thumb like a real switch, or flick it ──
    private var velocityTracker: VelocityTracker? = null
    private var isDragging = false
    private var downX = 0f
    private var startPosition = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val tracker = velocityTracker ?: VelocityTracker.obtain().also { velocityTracker = it }
        tracker.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                startPosition = thumbPosition
                isDragging = false
                positionSpring.cancel()
                pressSpring.spring.stiffness = 900f
                pressSpring.spring.dampingRatio = 1f
                pressSpring.animateToFinalPosition(0.9f)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                if (!isDragging && abs(dx) > touchSlop) isDragging = true
                if (isDragging && thumbTravel > 0f) {
                    thumbPosition = (startPosition + dx / thumbTravel).coerceIn(0f, 1f)
                    thumbVelocity = 0f
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                releasePress()
                tracker.computeCurrentVelocity(1000)
                val target = when {
                    !isDragging -> !_isChecked
                    abs(tracker.xVelocity) > flingVelocity -> tracker.xVelocity > 0f
                    else -> thumbPosition > 0.5f
                }
                commit(target)
                if (!isDragging) performClick()
                recycleTracker()
            }
            MotionEvent.ACTION_CANCEL -> {
                releasePress()
                springToState(_isChecked) // finger let go mid-drag → spring back, no commit
                recycleTracker()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun releasePress() {
        pressSpring.spring.stiffness = 500f
        pressSpring.spring.dampingRatio = 0.4f
        pressSpring.animateToFinalPosition(1f)
    }

    private fun recycleTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun commit(target: Boolean) {
        val changed = target != _isChecked
        _isChecked = target
        springToState(target)
        if (changed) onCheckedChangeListener?.invoke(target)
    }

    // ── Paint ──
    private val trackPaintOff = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2C2C2E.toInt() }
    private val trackPaintOn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF0F0F0.toInt() }
    private val trackStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3A3A3C.toInt()
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        setShadowLayer(dp(4f), 0f, dp(1.5f), 0x4D000000)
    }
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val statusDotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Glass-bead specular highlight — a small radial falloff drawn near
        // the thumb's top-left each frame, giving it a glossy, dimensional look
        // instead of a flat painted circle.
        glossPaint.shader = RadialGradient(
            0f, 0f, thumbRadius * 0.85f,
            intArrayOf(0x59FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Generous padding so glow, shadow and squash/stretch overflow never clip.
        val width = (trackWidth + dp(28f)).toInt()
        val height = (trackHeight + dp(28f)).toInt()
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val centerX = width / 2f
        val centerY = height / 2f
        val trackLeft = centerX - trackWidth / 2f
        val trackTop = centerY - trackHeight / 2f
        val trackRight = centerX + trackWidth / 2f
        val trackBottom = centerY + trackHeight / 2f
        val trackCorner = trackHeight / 2f
        val posClamped = thumbPosition.coerceIn(0f, 1f)

        val thumbCenterX = trackLeft + thumbRadius + 2f + thumbTravel * thumbPosition
        val thumbCenterY = centerY

        // ── Ambient halo — intensity tied directly to how "ON" the track is ──
        if (posClamped > 0.01f) {
            glowPaint.color = 0xFFFFFFFF.toInt()
            glowPaint.alpha = (posClamped * 26).toInt()
            canvas.drawCircle(centerX, centerY, trackWidth / 2f + dp(10f), glowPaint)
        }
        // Commit "bloom" flash, layered on top, fired once per completed toggle
        if (glowOpacity > 0.01f) {
            glowPaint.alpha = (glowOpacity * 70).toInt()
            canvas.drawCircle(thumbCenterX, thumbCenterY, trackHeight / 2f + dp(14f), glowPaint)
        }

        // ── Track: base OFF fill, then ON color wiped in as the thumb travels ──
        canvas.drawRoundRect(trackLeft, trackTop, trackRight, trackBottom, trackCorner, trackCorner, trackPaintOff)
        val revealRight = (trackLeft + trackWidth * thumbPosition).coerceIn(trackLeft, trackRight)
        if (revealRight > trackLeft) {
            canvas.save()
            canvas.clipRect(trackLeft, trackTop, revealRight, trackBottom)
            canvas.drawRoundRect(trackLeft, trackTop, trackRight, trackBottom, trackCorner, trackCorner, trackPaintOn)
            canvas.restore()
        }
        canvas.drawRoundRect(trackLeft, trackTop, trackRight, trackBottom, trackCorner, trackCorner, trackStrokePaint)

        // ── Thumb: squash & stretch derived from the spring's live velocity ──
        val pixelVelocity = thumbVelocity * thumbTravel
        val stretch = (abs(pixelVelocity) * 0.045f).coerceIn(0f, dp(10f))
        val stretchRight = if (pixelVelocity > 0f) stretch else 0f
        val stretchLeft = if (pixelVelocity < 0f) stretch else 0f
        val squashedHalfHeight = thumbRadius - stretch * 0.3f

        val thumbLeft = thumbCenterX - thumbRadius - stretchLeft
        val thumbRight = thumbCenterX + thumbRadius + stretchRight
        val thumbTop = thumbCenterY - squashedHalfHeight
        val thumbBottom = thumbCenterY + squashedHalfHeight

        canvas.save()
        canvas.scale(pressScale, pressScale, thumbCenterX, thumbCenterY)
        canvas.drawRoundRect(
            thumbLeft, thumbTop, thumbRight, thumbBottom,
            squashedHalfHeight, squashedHalfHeight, thumbPaint
        )

        // Glossy highlight, offset toward the thumb's top-left like a glass bead
        canvas.save()
        canvas.translate(thumbCenterX - thumbRadius * 0.32f, thumbCenterY - thumbRadius * 0.38f)
        canvas.drawCircle(0f, 0f, thumbRadius * 0.85f, glossPaint)
        canvas.restore()

        // Status dot
        statusDotPaint.color = if (_isChecked) 0xFF0C0C10.toInt() else 0xFF8A8A8E.toInt()
        val dotRadius = statusDotRadius * (0.75f + 0.25f * posClamped)
        canvas.drawCircle(thumbCenterX, thumbCenterY, dotRadius, statusDotPaint)
        canvas.restore()
    }
}
