package com.guardianlock.app.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/**
 * iOS 26–inspired Liquid Glass navigation bar.
 *
 * A pill-shaped outer track contains a sliding, brighter glass indicator.
 * The indicator features:
 *   • Semi-transparent frosted fill
 *   • Top-edge specular highlight (overhead light simulation)
 *   • Radial caustic blob with parallax offset
 *   • Periodic shimmer sweep
 *   • Liquid stretch when moving between tabs
 *
 * Supports both click-to-select and horizontal drag (exposed via callbacks
 * so the hosting Activity can forward drags to ViewPager2.fakeDrag).
 */
class LiquidGlassTabBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    // ── Tabs ─────────────────────────────────────────────────────────────

    private val tabs = listOf("Apps", "Perms", "Auth")

    /** Continuous indicator position: 0 f = first tab … (tabs.size-1) = last. */
    var indicatorPosition: Float = 0f
        set(value) {
            field = value.coerceIn(0f, (tabs.size - 1).toFloat())
            invalidate()
        }

    // ── Public callbacks ─────────────────────────────────────────────────

    var onTabSelected: ((Int) -> Unit)? = null
    var onDragStart: (() -> Unit)? = null
    var onDragBy: ((Float) -> Unit)? = null
    var onDragEnd: (() -> Unit)? = null

    /** Width (px) of one tab slot inside the bar – used by the host to scale fake-drag. */
    val tabSlotWidth: Float
        get() {
            val pad = dp(4f)
            return (width - pad * 2) / tabs.size
        }

    // ── Touch ────────────────────────────────────────────────────────────

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var touchStartX = 0f
    private var lastTouchX = 0f
    private var isDragging = false

    // ── Shimmer animation ────────────────────────────────────────────────

    // shimmerPhase: 0 = band fully off left edge, 1 = band fully off right edge.
    // Constant-velocity linear sweep so the loop restart is physically invisible.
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

    // ── Paints ───────────────────────────────────────────────────────────

    // Outer bar
    private val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(14, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val barBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(22, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
    }

    // Indicator base
    private val indFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(30, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val indBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(44, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
    }

    // Gradient / specular / shimmer (shaders assigned per-frame)
    private val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    // Text
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    // ── Reusable geometry ────────────────────────────────────────────────

    private val barRect = RectF()
    private val indRect = RectF()
    private val barPath = Path()
    private val indPath = Path()

    // ── Helpers ──────────────────────────────────────────────────────────

    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun sp(v: Float) = v * resources.displayMetrics.scaledDensity
    private val textYOff: Float by lazy {
        val fm = textPaint.fontMetrics
        -(fm.ascent + fm.descent) / 2f
    }

    // ── Lifecycle ────────────────────────────────────────────────────────

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        shimmerAnimator.start()
    }

    override fun onDetachedFromWindow() {
        shimmerAnimator.cancel()
        super.onDetachedFromWindow()
    }

    // ── Drawing ──────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(4f)
        val barR = h / 2f

        // ─ 1  Outer bar ──────────────────────────────────────────────────
        barRect.set(0f, 0f, w, h)
        barPath.reset()
        barPath.addRoundRect(barRect, barR, barR, Path.Direction.CW)
        canvas.drawPath(barPath, barFillPaint)
        canvas.drawPath(barPath, barBorderPaint)

        // ─ 2  Indicator bounds ───────────────────────────────────────────
        val tabW = (w - pad * 2) / tabs.size
        val baseL = pad + indicatorPosition * tabW
        val baseR = baseL + tabW

        // Liquid stretch: expand when between tabs
        val frac = indicatorPosition - floor(indicatorPosition)
        val stretch = sin(frac * PI.toFloat()) * dp(4f)
        val iL = baseL - stretch
        val iR = baseR + stretch
        val iT = pad
        val iB = h - pad
        val iRad = (iB - iT) / 2f

        indRect.set(iL, iT, iR, iB)
        indPath.reset()
        indPath.addRoundRect(indRect, iRad, iRad, Path.Direction.CW)

        // ─ 3  Draw indicator layers (clipped) ────────────────────────────
        canvas.save()
        canvas.clipPath(indPath)

        // 3a  Base fill
        canvas.drawRect(indRect, indFillPaint)

        // 3b  Top-down gradient (overhead light)
        gradPaint.shader = LinearGradient(
            0f, iT, 0f, iB,
            intArrayOf(
                Color.argb(48, 255, 255, 255),
                Color.argb(10, 255, 255, 255),
                Color.argb(0, 0, 0, 0)
            ),
            floatArrayOf(0f, 0.35f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(indRect, gradPaint)

        // 3c  Top edge specular line (glass catching overhead light)
        val edgeW = indRect.width()
        edgePaint.shader = LinearGradient(
            iL + edgeW * 0.15f, iT,
            iL + edgeW * 0.85f, iT,
            intArrayOf(
                Color.argb(0, 255, 255, 255),
                Color.argb(55, 255, 255, 255),
                Color.argb(0, 255, 255, 255)
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(iL, iT, iR, iT + dp(2.5f), edgePaint)

        // 3d  Specular caustic blob (parallax: fixed overhead light source)
        val specOff = -(indicatorPosition - 1f) * dp(10f)
        val specCx = indRect.centerX() + specOff
        val specCy = iT + dp(10f)
        val specR = edgeW * 0.32f
        specPaint.shader = RadialGradient(
            specCx, specCy, specR,
            intArrayOf(
                Color.argb(50, 255, 255, 255),
                Color.argb(16, 255, 255, 255),
                Color.argb(0, 255, 255, 255)
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(indRect, specPaint)

        // 3e  Shimmer sweep — constant-velocity seamless loop.
        // Band travels from fully off the left edge (phase=0) to fully off
        // the right edge (phase=1), so the RESTART loop point is invisible.
        run {
            val band = dp(56f)         // wide soft band = premium glow feel
            val travel = indRect.width() + band * 2f
            val sx = indRect.left - band + shimmerPhase * travel
            shimPaint.shader = LinearGradient(
                sx - band, iT, sx + band, iB,
                intArrayOf(
                    Color.argb(0,  255, 255, 255),
                    Color.argb(6,  255, 255, 255),
                    Color.argb(20, 255, 255, 255),
                    Color.argb(6,  255, 255, 255),
                    Color.argb(0,  255, 255, 255)
                ),
                floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(indRect, shimPaint)
        }

        // 3f  Bottom edge shadow (depth cue)
        shadowPaint.shader = LinearGradient(
            0f, iB - dp(10f), 0f, iB,
            intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(14, 0, 0, 0)),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(indRect, shadowPaint)

        canvas.restore()

        // ─ 4  Indicator border ───────────────────────────────────────────
        canvas.drawPath(indPath, indBorderPaint)

        // ─ 5  Tab labels ─────────────────────────────────────────────────
        for (i in tabs.indices) {
            val cx = pad + tabW * i + tabW / 2f
            val cy = h / 2f + textYOff
            val dist = abs(indicatorPosition - i).coerceIn(0f, 1f)
            val alpha = (240 - (240 - 80) * dist).toInt()
            textPaint.color = Color.argb(alpha, 255, 255, 255)
            canvas.drawText(tabs[i], cx, cy, textPaint)
        }
    }

    // ── Touch handling ───────────────────────────────────────────────────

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
                    // Click → determine which tab was hit
                    val pad = dp(4f)
                    val tabW = (width - pad * 2) / tabs.size
                    val idx = ((event.x - pad) / tabW).toInt().coerceIn(0, tabs.size - 1)
                    onTabSelected?.invoke(idx)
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
}
