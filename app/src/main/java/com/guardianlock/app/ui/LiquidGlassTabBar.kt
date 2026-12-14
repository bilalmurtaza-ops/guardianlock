package com.guardianlock.app.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.animation.LinearInterpolator
import androidx.core.graphics.withClip
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.guardianlock.app.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Liquid Glass navigation bar with pre-allocated shaders, zero per-frame allocations
 * inside [onDraw], and [ExploreByTouchHelper] virtual tab nodes for full TalkBack support.
 */
class LiquidGlassTabBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val tabs = listOf(
        context.getString(R.string.tab_apps),
        context.getString(R.string.tab_perms),
        context.getString(R.string.tab_auth),
    )

    private var lastSelectedIndex = 0

    var indicatorPosition: Float = 0f
        set(value) {
            field = value.coerceIn(0f, (tabs.size - 1).toFloat())
            val rounded = field.roundToInt()
            if (rounded != lastSelectedIndex) {
                lastSelectedIndex = rounded
                accessibilityHelper.invalidateRoot()
            }
            invalidate()
        }

    var onTabSelected: ((Int) -> Unit)? = null
    var onDragStart: (() -> Unit)? = null
    var onDragBy: ((Float) -> Unit)? = null
    var onDragEnd: (() -> Unit)? = null

    val tabSlotWidth: Float
        get() {
            val pad = dp(4f)
            return (width - pad * 2) / tabs.size
        }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var touchStartX = 0f
    private var lastTouchX = 0f
    private var isDragging = false

    private var shimmerPhase = 0f
    private val shimmerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 3200
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener {
            shimmerPhase = it.animatedValue as Float
            invalidate()
        }
    }

    private val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(14, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val barBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(22, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
    }

    private val indFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(30, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val indBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(44, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
    }

    private val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    private val barRect = RectF()
    private val indRect = RectF()
    private val barPath = Path()
    private val indPath = Path()
    private val shaderMatrix = Matrix()

    private val padPx = dp(4f)
    private val stretchAmpPx = dp(4f)
    private val edgeHeightPx = dp(2.5f)
    private val specOffsetStepPx = dp(10f)
    private val specCyOffsetPx = dp(10f)
    private val shimmerBandWidth = dp(56f)

    private var edgeShader: LinearGradient? = null
    private var specShader: RadialGradient? = null
    private var shimShader: LinearGradient? = null
    private var baseTabWidth = 1f
    private var cachedTabWidth = 1f
    private var lastIndPathPosition = Float.NaN

    private val accessibilityHelper = TabAccessibilityHelper()

    init {
        isFocusable = true
        ViewCompat.setAccessibilityDelegate(this, accessibilityHelper)
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    private fun sp(v: Float) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        v,
        resources.displayMetrics,
    )

    private val textYOff: Float by lazy {
        val fm = textPaint.fontMetrics
        -(fm.ascent + fm.descent) / 2f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateShimmerState()
    }

    override fun onDetachedFromWindow() {
        shimmerAnimator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateShimmerState(visibility == VISIBLE)
    }

    private fun updateShimmerState(visible: Boolean = windowVisibility == VISIBLE) {
        if (visible && isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
            if (!shimmerAnimator.isStarted) shimmerAnimator.start()
        } else {
            shimmerAnimator.cancel()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val pad = padPx
        val iT = pad
        val iB = h - pad
        baseTabWidth = ((w - pad * 2f) / tabs.size).coerceAtLeast(1f)
        cachedTabWidth = baseTabWidth
        lastIndPathPosition = Float.NaN

        val barR = h / 2f
        barRect.set(0f, 0f, w.toFloat(), h.toFloat())
        barPath.reset()
        barPath.addRoundRect(barRect, barR, barR, Path.Direction.CW)

        gradPaint.shader = LinearGradient(
            0f,
            iT,
            0f,
            iB,
            intArrayOf(
                Color.argb(48, 255, 255, 255),
                Color.argb(10, 255, 255, 255),
                Color.argb(0, 0, 0, 0),
            ),
            floatArrayOf(0f, 0.35f, 1f),
            Shader.TileMode.CLAMP,
        )

        edgeShader = LinearGradient(
            0f,
            0f,
            baseTabWidth * 0.7f,
            0f,
            intArrayOf(
                Color.argb(0, 255, 255, 255),
                Color.argb(55, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
            ),
            null,
            Shader.TileMode.CLAMP,
        )
        edgePaint.shader = edgeShader

        specShader = RadialGradient(
            0f,
            0f,
            (baseTabWidth * 0.32f).coerceAtLeast(1f),
            intArrayOf(
                Color.argb(50, 255, 255, 255),
                Color.argb(16, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        specPaint.shader = specShader

        shimShader = LinearGradient(
            -shimmerBandWidth,
            0f,
            shimmerBandWidth,
            iB - iT,
            intArrayOf(
                Color.argb(0, 255, 255, 255),
                Color.argb(6, 255, 255, 255),
                Color.argb(20, 255, 255, 255),
                Color.argb(6, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
            ),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
            Shader.TileMode.CLAMP,
        )
        shimPaint.shader = shimShader

        shadowPaint.shader = LinearGradient(
            0f,
            iB - dp(10f),
            0f,
            iB,
            intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(14, 0, 0, 0)),
            null,
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = padPx

        // 1. Outer bar (pre-tessellated in onSizeChanged)
        canvas.drawPath(barPath, barFillPaint)
        canvas.drawPath(barPath, barBorderPaint)

        // 2. Indicator bounds (rebuild path only when indicatorPosition changes)
        val tabW = cachedTabWidth
        if (indicatorPosition != lastIndPathPosition) {
            val baseL = pad + indicatorPosition * tabW
            val baseR = baseL + tabW
            val frac = indicatorPosition - floor(indicatorPosition)
            val stretch = sin(frac * PI.toFloat()) * stretchAmpPx
            val iL = baseL - stretch
            val iR = baseR + stretch
            val iT = pad
            val iB = h - pad
            val iRad = (iB - iT) / 2f

            indRect.set(iL, iT, iR, iB)
            indPath.reset()
            indPath.addRoundRect(indRect, iRad, iRad, Path.Direction.CW)
            lastIndPathPosition = indicatorPosition
        }
        val iL = indRect.left
        val iT = indRect.top
        val iR = indRect.right

        // 3. Draw indicator layers (clipped)
        canvas.withClip(indPath) {
            drawRect(indRect, indFillPaint)
            drawRect(indRect, gradPaint)

            val edgeW = indRect.width()
            edgeShader?.let { shader ->
                shaderMatrix.reset()
                shaderMatrix.setScale(edgeW / baseTabWidth, 1f)
                shaderMatrix.postTranslate(iL + edgeW * 0.15f, iT)
                shader.setLocalMatrix(shaderMatrix)
                drawRect(iL, iT, iR, iT + edgeHeightPx, edgePaint)
            }

            val specOff = -(indicatorPosition - 1f) * specOffsetStepPx
            val specCx = indRect.centerX() + specOff
            val specCy = iT + specCyOffsetPx
            specShader?.let { shader ->
                shaderMatrix.setTranslate(specCx, specCy)
                shader.setLocalMatrix(shaderMatrix)
                drawRect(indRect, specPaint)
            }

            shimShader?.let { shader ->
                val travel = edgeW + shimmerBandWidth * 2f
                val sx = iL - shimmerBandWidth + shimmerPhase * travel
                shaderMatrix.setTranslate(sx, iT)
                shader.setLocalMatrix(shaderMatrix)
                drawRect(indRect, shimPaint)
            }

            drawRect(indRect, shadowPaint)
        }

        // 4. Indicator border
        canvas.drawPath(indPath, indBorderPaint)

        // 5. Tab labels
        for (i in tabs.indices) {
            val cx = pad + tabW * i + tabW / 2f
            val cy = h / 2f + textYOff
            val dist = abs(indicatorPosition - i).coerceIn(0f, 1f)
            val alpha = (240 - (240 - 80) * dist).toInt()
            textPaint.color = Color.argb(alpha, 255, 255, 255)
            canvas.drawText(tabs[i], cx, cy, textPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = event.x
                lastTouchX = event.x
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDragging && abs(event.x - touchStartX) > touchSlop) {
                    isDragging = true
                    onDragStart?.invoke()
                }
                if (isDragging) {
                    val dx = event.x - lastTouchX
                    lastTouchX = event.x
                    onDragBy?.invoke(dx)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (isDragging) {
                    onDragEnd?.invoke()
                } else {
                    val pad = dp(4f)
                    val tabW = ((width - pad * 2) / tabs.size).coerceAtLeast(1f)
                    val idx = ((event.x - pad) / tabW).toInt().coerceIn(0, tabs.size - 1)
                    onTabSelected?.invoke(idx)
                    accessibilityHelper.sendEventForVirtualView(idx, AccessibilityEvent.TYPE_VIEW_CLICKED)
                    performClick()
                }
                isDragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (isDragging) onDragEnd?.invoke()
                isDragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        accessibilityHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        accessibilityHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        accessibilityHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    private inner class TabAccessibilityHelper : ExploreByTouchHelper(this) {

        override fun getVirtualViewAt(x: Float, y: Float): Int {
            if (x < 0f || x > width.toFloat() || y < 0f || y > height.toFloat()) {
                return INVALID_ID
            }
            val pad = dp(4f)
            val tabW = ((width - pad * 2f) / tabs.size).coerceAtLeast(1f)
            return ((x - pad) / tabW).toInt().coerceIn(0, tabs.size - 1)
        }

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            for (i in tabs.indices) {
                virtualViewIds.add(i)
            }
        }

        @Suppress("DEPRECATION")
        override fun onPopulateNodeForVirtualView(
            virtualViewId: Int,
            node: AccessibilityNodeInfoCompat,
        ) {
            val label = tabs.getOrElse(virtualViewId) { "" }
            node.text = label
            node.contentDescription = label
            node.className = "android.widget.Button"
            node.isSelected = indicatorPosition.roundToInt() == virtualViewId
            node.isClickable = true
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)

            val pad = dp(4f)
            val tabW = ((width - pad * 2f) / tabs.size).coerceAtLeast(1f)
            val left = (pad + virtualViewId * tabW).toInt()
            val right = (left + tabW.toInt()).coerceAtLeast(left + 1)
            node.setBoundsInParent(Rect(left, 0, right, height.coerceAtLeast(1)))
        }

        override fun onPerformActionForVirtualView(
            virtualViewId: Int,
            action: Int,
            arguments: Bundle?,
        ): Boolean {
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK && virtualViewId in tabs.indices) {
                onTabSelected?.invoke(virtualViewId)
                invalidateVirtualView(virtualViewId)
                sendEventForVirtualView(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                return true
            }
            return false
        }
    }
}
