package com.deepugupta.wispr

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator

/**
 * Pure OLED #000000 Apple-level Dynamic Island pill centered on the front punch-hole camera cutout.
 * - Hardware-accelerated pill shadow via ViewOutlineProvider + elevation.
 * - Sub-pixel hairline rim + top-edge specular sheen.
 * - Left: Vani's REAL 5-bar white waveform logo (exact ratios from ic_launcher_fg.xml).
 * - Center: subtle camera lens core with faint specular glint.
 * - Right: crisp tabular-nums English status label (HI / EN / HG -> ON).
 * - Smooth Apple-style spring press feedback (0.94f -> 1.0f).
 */
class CameraPillView(ctx: Context) : View(ctx) {

    enum class State { IDLE, WORKING, ON }

    private var state = State.IDLE
    private var langLabel = "HI"
    private var wavePhase = 0f
    private var animator: ValueAnimator? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density
    private val hairline = maxOf(1f, dp(0.55f))

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val innerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = hairline
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = maxOf(1f, dp(0.8f))
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val dotGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x5534D399
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF34D399.toInt()
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        textSize = dp(11.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        fontFeatureSettings = "tnum"
        letterSpacing = 0.07f
        textAlign = Paint.Align.RIGHT
    }
    private val lensRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x2EFFFFFF
        style = Paint.Style.STROKE
        strokeWidth = hairline
    }
    private val lensCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val lensGlintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x448AB4FF
        style = Paint.Style.FILL
    }
    private val pillRect = RectF()
    private val barRect = RectF()

    // Exact symmetric 5-bar relative heights from ic_launcher_fg.xml: 8.4, 20.4, 32.4, 20.4, 8.4
    private val baseRatios = floatArrayOf(0.26f, 0.63f, 1.00f, 0.63f, 0.26f)

    init {
        elevation = dp(10f)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = view.height / 2f
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        clipToOutline = true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().scaleX(0.94f).scaleY(0.94f)
                    .setDuration(90)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                animate().scaleX(1.0f).scaleY(1.0f)
                    .setDuration(220)
                    .setInterpolator(OvershootInterpolator(1.6f))
                    .start()
            }
        }
        return super.onTouchEvent(event)
    }

    fun setPillState(s: State, langCode: String) {
        langLabel = when (langCode) {
            "en" -> "EN"
            "hinglish" -> "HG"
            else -> "HI"
        }
        val changed = (state != s)
        state = s
        if (changed) {
            if (s == State.WORKING || s == State.ON) startAnim() else stopAnim()
        }
        invalidate()
    }

    private fun startAnim() {
        stopAnim()
        animator = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
            duration = if (state == State.WORKING) 850L else 1700L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                wavePhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnim() {
        animator?.cancel()
        animator = null
        wavePhase = 0f
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(dp(152f).toInt(), dp(33f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        val inset = hairline / 2f
        pillRect.set(inset, inset, w - inset, h - inset)

        // 1. Pure OLED #000000 capsule base
        canvas.drawRoundRect(pillRect, r, r, bgPaint)

        // 2. Ultra-subtle top inner depth sheen
        innerGlowPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.55f,
            intArrayOf(0x16FFFFFF, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(pillRect, r, r, innerGlowPaint)

        // 3. Gradient hairline rim (crisper at top, subtle at bottom like Apple anodized glass)
        borderPaint.shader = LinearGradient(
            0f, inset, 0f, h - inset,
            intArrayOf(0x4DFFFFFF, 0x1FFFFFFF, 0x14FFFFFF),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(pillRect, r, r, borderPaint)

        // 4. Crisp top-center specular glint line
        sheenPaint.shader = LinearGradient(
            w * 0.16f, inset, w * 0.84f, inset,
            intArrayOf(Color.TRANSPARENT, 0x66FFFFFF, Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawLine(w * 0.20f, inset + dp(0.35f), w * 0.80f, inset + dp(0.35f), sheenPaint)

        // 5. Left: Vani's real 5-bar white waveform logo
        val maxBarH = dp(15.5f)
        val barW = dp(2.35f)
        val barGap = dp(2.3f)
        val startX = dp(15f)
        val cy = h / 2f
        for (i in baseRatios.indices) {
            val scale = when (state) {
                State.WORKING -> 0.52f + 0.48f * (0.5f + 0.5f * kotlin.math.sin(wavePhase + i * 0.85f))
                State.ON -> 0.82f + 0.18f * (0.5f + 0.5f * kotlin.math.sin(wavePhase + i * 0.7f))
                State.IDLE -> 1.0f
            }
            val bh = (maxBarH * baseRatios[i] * scale).coerceAtLeast(dp(3f))
            val left = startX + i * (barW + barGap)
            barRect.set(left, cy - bh / 2f, left + barW, cy + bh / 2f)
            canvas.drawRoundRect(barRect, barW / 2f, barW / 2f, barPaint)
        }

        // 6. Center: punch-hole camera core with subtle radial glint
        val camX = w / 2f
        lensCorePaint.shader = RadialGradient(
            camX - dp(1.5f), cy - dp(1.5f), dp(7f),
            intArrayOf(0xFF1A2238.toInt(), 0xFF04060C.toInt()),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(camX, cy, dp(6.2f), lensCorePaint)
        canvas.drawCircle(camX, cy, dp(6.2f), lensRingPaint)
        canvas.drawCircle(camX - dp(2f), cy - dp(2f), dp(1.3f), lensGlintPaint)

        // 7. Right: crisp English status label + soft glowing green dot when ON
        val rightEdge = w - dp(15f)
        val label = when (state) {
            State.ON -> "ON"
            State.WORKING -> "···"
            State.IDLE -> langLabel
        }
        val textBoundsOffset = (textPaint.descent() + textPaint.ascent()) / 2f
        textPaint.color = if (state == State.ON) 0xFF34D399.toInt() else Color.WHITE
        canvas.drawText(label, rightEdge, cy - textBoundsOffset, textPaint)

        if (state == State.ON) {
            val tw = textPaint.measureText(label)
            val dx = rightEdge - tw - dp(6.5f)
            canvas.drawCircle(dx, cy, dp(4.8f), dotGlowPaint)
            canvas.drawCircle(dx, cy, dp(2.5f), dotPaint)
        }
    }
}
