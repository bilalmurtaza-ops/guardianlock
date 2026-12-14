package com.guardianlock.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.dynamicanimation.animation.FloatPropertyCompat
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs

/**
 * Bespoke precision switch inspired by anodized hardware and ceramic surfaces,
 * featuring velocity-coupled spring physics and full Android `Switch` accessibility semantics.
 */
class PremiumToggle @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var _isChecked = false
    private var handlingTouchUp = false

    var isHapticEnabled: Boolean = true

    var isChecked: Boolean
        get() = _isChecked
        set(value) = setChecked(value, animate = isAttachedToWindow)

    fun setChecked(checked: Boolean, animate: Boolean) {
        if (_isChecked == checked) return
        _isChecked = checked
        if (animate) {
            springToState(checked, startVelocity = 0f)
        } else {
            positionSpring.cancel()
            thumbPosition = if (checked) 1f else 0f
            thumbVelocity = 0f
            invalidate()
        }
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        onCheckedChangeListener?.invoke(checked)
    }

    var onCheckedChangeListener: ((Boolean) -> Unit)? = null

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private val trackWidth = dp(52f)
    private val trackHeight = dp(30f)
    private val trackInset = dp(3f)
    private val thumbRadius = (trackHeight - trackInset * 2f) / 2f
    private val thumbTravel = trackWidth - trackInset * 2f - thumbRadius * 2f
    private val maxStretch = dp(3.5f)

    private var thumbPosition = 0f
    private var thumbVelocity = 0f
    private var pressScale = 1f

    init {
        isFocusable = true
        isClickable = true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Switch"

    @Suppress("DEPRECATION")
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = _isChecked
        info.isClickable = isEnabled
    }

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
            stiffness = 520f
            dampingRatio = 0.78f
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

    private fun springToState(checked: Boolean, startVelocity: Float) {
        positionSpring.spring.stiffness = 520f
        positionSpring.spring.dampingRatio = 0.78f
        if (startVelocity != 0f) {
            positionSpring.setStartVelocity(startVelocity)
        }
        positionSpring.animateToFinalPosition(if (checked) 1f else 0f)
    }

    override fun onDetachedFromWindow() {
        positionSpring.cancel()
        pressSpring.cancel()
        recycleTracker()
        super.onDetachedFromWindow()
    }

    private var velocityTracker: VelocityTracker? = null
    private var isDragging = false
    private var downX = 0f
    private var startPosition = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val flingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) {
            recycleTracker()
            return false
        }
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
                pressSpring.animateToFinalPosition(0.94f)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                if (!isDragging && abs(dx) > touchSlop) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (isDragging && thumbTravel > 0f) {
                    thumbPosition = (startPosition + dx / thumbTravel).coerceIn(0f, 1f)
                    thumbVelocity = 0f
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                releasePress()
                tracker.computeCurrentVelocity(1000)
                val target = when {
                    !isDragging -> !_isChecked
                    abs(tracker.xVelocity) > flingVelocity -> tracker.xVelocity > 0f
                    else -> thumbPosition > 0.5f
                }
                val handoffVelocity = if (isDragging && thumbTravel > 0f) {
                    (tracker.xVelocity / thumbTravel).coerceIn(-6f, 6f)
                } else {
                    0f
                }
                commit(target, handoffVelocity)
                if (!isDragging) {
                    handlingTouchUp = true
                    performClick()
                    handlingTouchUp = false
                }
                recycleTracker()
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                releasePress()
                springToState(_isChecked, startVelocity = 0f)
                recycleTracker()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        val handled = super.performClick()
        if (!handlingTouchUp && isEnabled) {
            commit(!_isChecked, startVelocity = 0f)
        }
        return handled || true
    }

    private fun releasePress() {
        pressSpring.spring.stiffness = 560f
        pressSpring.spring.dampingRatio = 0.55f
        pressSpring.animateToFinalPosition(1f)
    }

    private fun recycleTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun commit(target: Boolean, startVelocity: Float) {
        val changed = target != _isChecked
        _isChecked = target
        springToState(target, startVelocity)
        if (changed) {
            if (isHapticEnabled) {
                HapticEngine.keyTap(context)
            }
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            onCheckedChangeListener?.invoke(target)
        }
    }

    // ── Pre-allocated paints, geometries & shaders (zero draw allocations) ──
    private val trackBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val trackDepthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val trackRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.85f)
    }
    private val indicatorOnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dp(1.6f)
        strokeCap = Paint.Cap.ROUND
    }
    private val indicatorOffPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        setShadowLayer(dp(2.5f), 0f, dp(1.2f), 0x52000000)
    }
    private val thumbDomePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val thumbRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.6f)
    }

    private val trackRect = RectF()
    private val thumbRect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val top = h / 2f - trackHeight / 2f
        val bottom = top + trackHeight
        trackDepthPaint.shader = LinearGradient(
            0f,
            top,
            0f,
            bottom,
            intArrayOf(0x18000000, 0x00000000, 0x18FFFFFF),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        thumbDomePaint.shader = RadialGradient(
            0f,
            0f,
            thumbRadius * 0.9f,
            intArrayOf(0x4DFFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = (trackWidth + dp(8f)).toInt()
        val height = (trackHeight + dp(8f)).toInt()
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val cx = width / 2f
        val cy = height / 2f
        val tL = cx - trackWidth / 2f
        val tT = cy - trackHeight / 2f
        val tR = cx + trackWidth / 2f
        val tB = cy + trackHeight / 2f
        val tCorner = trackHeight / 2f
        val pos = thumbPosition.coerceIn(0f, 1f)

        trackRect.set(tL, tT, tR, tB)

        // 1. Track fill + subtle recessed lighting + rim
        trackBasePaint.color = lerpColor(0xFF18181E.toInt(), 0xFF22A06F.toInt(), pos)
        canvas.drawRoundRect(trackRect, tCorner, tCorner, trackBasePaint)
        canvas.drawRoundRect(trackRect, tCorner, tCorner, trackDepthPaint)

        trackRimPaint.color = lerpColor(0x22FFFFFF, 0x487CE8BA, pos)
        canvas.drawRoundRect(trackRect, tCorner, tCorner, trackRimPaint)

        // 2. Braun-inspired `I` / `○` micro-indicators inside the track
        val onAlpha = (((pos - 0.35f) / 0.65f).coerceIn(0f, 1f) * 205f).toInt()
        if (onAlpha > 0) {
            indicatorOnPaint.alpha = onAlpha
            val ix = tL + dp(11.5f)
            val halfH = dp(4.25f)
            canvas.drawLine(ix, cy - halfH, ix, cy + halfH, indicatorOnPaint)
        }

        val offAlpha = (((0.65f - pos) / 0.65f).coerceIn(0f, 1f) * 64f).toInt()
        if (offAlpha > 0) {
            indicatorOffPaint.alpha = offAlpha
            val ox = tR - dp(11.5f)
            canvas.drawCircle(ox, cy, dp(3.3f), indicatorOffPaint)
        }

        // 3. Sculpted ceramic thumb with subtle velocity stretch
        val thumbCenterX = tL + trackInset + thumbRadius + thumbTravel * thumbPosition
        val pixelVelocity = thumbVelocity * thumbTravel
        val stretch = (abs(pixelVelocity) * 0.018f).coerceIn(0f, maxStretch)
        val stretchRight = if (pixelVelocity > 0f) stretch else 0f
        val stretchLeft = if (pixelVelocity < 0f) stretch else 0f
        val halfHeight = thumbRadius - stretch * 0.25f

        thumbRect.set(
            thumbCenterX - thumbRadius - stretchLeft,
            cy - halfHeight,
            thumbCenterX + thumbRadius + stretchRight,
            cy + halfHeight,
        )

        canvas.save()
        canvas.scale(pressScale, pressScale, thumbCenterX, cy)

        thumbPaint.color = lerpColor(0xFF90909A.toInt(), 0xFFFFFFFF.toInt(), pos)
        canvas.drawRoundRect(thumbRect, halfHeight, halfHeight, thumbPaint)

        canvas.save()
        canvas.translate(thumbCenterX, cy - thumbRadius * 0.25f)
        canvas.drawCircle(0f, 0f, thumbRadius * 0.9f, thumbDomePaint)
        canvas.restore()

        thumbRimPaint.color = lerpColor(0x38FFFFFF, 0x66FFFFFF, pos)
        canvas.drawRoundRect(thumbRect, halfHeight, halfHeight, thumbRimPaint)

        canvas.restore()
    }

    private fun lerpColor(startColor: Int, endColor: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val aA = Color.alpha(startColor)
        val rA = Color.red(startColor)
        val gA = Color.green(startColor)
        val bA = Color.blue(startColor)

        val aB = Color.alpha(endColor)
        val rB = Color.red(endColor)
        val gB = Color.green(endColor)
        val bB = Color.blue(endColor)

        return Color.argb(
            (aA + (aB - aA) * t).toInt(),
            (rA + (rB - rA) * t).toInt(),
            (gA + (gB - gA) * t).toInt(),
            (bA + (bB - bA) * t).toInt(),
        )
    }
}
