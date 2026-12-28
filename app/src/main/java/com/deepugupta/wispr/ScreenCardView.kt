package com.deepugupta.wispr

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.TextView

/**
 * High-DPI pure OLED #000000 / #0b0b0e Apple-level inline translation card.
 * - Sub-pixel (~0.55dp) gradient hairline border + top specular rim highlight (never chunky 1dp).
 * - Proper maxWidth wrapping so long translations never overflow the screen.
 * - Tiny crisp 5-bar Vani waveform logo (ic_launcher_fg.xml proportions).
 * - Minimal glowing green dot + "LOCKED" label (no Copy button).
 * - Smooth spring press animation routing straight into BubbleService's mic deliver() pipeline.
 */
class ScreenCardView(
    ctx: Context,
    translatedText: String,
    private val onTap: () -> Unit
) : LinearLayout(ctx) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()
    private fun dpf(v: Float): Float = v * density
    private val hairline = maxOf(1f, dpf(0.55f))

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = hairline
    }
    private val topSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = maxOf(1f, dpf(0.85f))
    }
    private val rect = RectF()
    private val radius = dpf(14f)

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        isClickable = true
        isFocusable = false
        elevation = dpf(12f)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        clipToOutline = true

        val maxCardW = (resources.displayMetrics.widthPixels * 0.78f).toInt()
        val body = TextView(ctx).apply {
            text = translatedText
            setTextColor(0xF5FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setLineSpacing(dpf(2.2f), 1f)
            maxWidth = maxCardW - dp(24f)
            maxLines = 5
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(body, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        // Compact footer: real 5-bar Vani mark + glowing green dot + LOCKED (no Copy button)
        val meta = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4.5f), 0, 0)
        }
        meta.addView(MiniWaveView(ctx), LayoutParams(dp(16f), dp(9f)))
        meta.addView(
            TextView(ctx).apply {
                text = " Vani"
                setTextColor(0x99FFFFFF.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                letterSpacing = 0.02f
            }
        )
        meta.addView(
            View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFF34D399.toInt())
                }
            },
            LayoutParams(dp(4.5f), dp(4.5f)).apply {
                leftMargin = dp(8f)
                rightMargin = dp(3.5f)
            }
        )
        meta.addView(
            TextView(ctx).apply {
                text = "LOCKED"
                setTextColor(0xD934D399.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                letterSpacing = 0.09f
            }
        )
        addView(meta, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        setOnClickListener { onTap() }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().scaleX(0.965f).scaleY(0.965f)
                    .setDuration(85)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                animate().scaleX(1.0f).scaleY(1.0f)
                    .setDuration(200)
                    .setInterpolator(OvershootInterpolator(1.3f))
                    .start()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = hairline / 2f
        rect.set(inset, inset, w - inset, h - inset)

        // Deep OLED obsidian gradient
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(0xF7111115.toInt(), 0xFC000000.toInt()),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        // Sub-pixel gradient hairline border
        rimPaint.shader = LinearGradient(
            0f, inset, 0f, h - inset,
            intArrayOf(0x47FFFFFF, 0x1DFFFFFF, 0x12FFFFFF),
            floatArrayOf(0f, 0.35f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, rimPaint)

        // Crisp top specular rim sheen
        topSheenPaint.shader = LinearGradient(
            w * 0.08f, inset, w * 0.92f, inset,
            intArrayOf(Color.TRANSPARENT, 0x5CFFFFFF, Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawLine(w * 0.10f, inset + dpf(0.35f), w * 0.90f, inset + dpf(0.35f), topSheenPaint)

        super.onDraw(canvas)
    }

    private class MiniWaveView(ctx: Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9FFFFFF.toInt() }
        private val r = RectF()
        private val ratios = floatArrayOf(0.26f, 0.63f, 1.0f, 0.63f, 0.26f)
        override fun onDraw(canvas: Canvas) {
            val h = height.toFloat()
            val bw = width / 8.5f
            val gap = bw * 0.7f
            var x = 0f
            for (rt in ratios) {
                val bh = (h * rt).coerceAtLeast(1.5f)
                r.set(x, (h - bh) / 2f, x + bw, (h + bh) / 2f)
                canvas.drawRoundRect(r, bw / 2f, bw / 2f, p)
                x += bw + gap
            }
        }
    }
}
