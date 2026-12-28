/*
 * Vani (forked from ALWAYSWISPR by Deepu Gupta)
 * Copyright 2026 Deepu Gupta
 * Licensed under the Apache License, Version 2.0 (see LICENSE).
 * SPDX-License-Identifier: Apache-2.0

 */
package com.deepugupta.wispr

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Vani v1.9.12 Best-of-Both 3D Orb:
 *  - Restores Vani's beloved original v1.4 PBR Normal-Lit Fibonacci orb
 *    (radial #141824 obsidian core, Blinn-Phong specular, Fresnel rim sheen, 1600 micro-dots).
 *  - WORK state (right after tapping ✓): smooth hypnotic oblique Gaussian scanning wave ridge
 *    from qqin3/ripple-orb (MIT) rendered in Vani's exact PBR lighting.
 *  - Preserves Vani visualMode tints: 0=Monochrome Pearl, 1=Crimson Aggressive, 2=Ice Cyan Translate.
 */
class BubbleView(ctx: Context) : View(ctx) {

    enum class Mode { IDLE, REC, WORK, RETRY, PASTE }
    enum class Zone { ORB, CANCEL, WAVE, DONE }

    private val dp = resources.displayMetrics.density
    private fun d(v: Float) = v * dp

    var mode: Mode = Mode.IDLE
        private set
    private var expanded = false
    private var reveal = 1f
    private var revealAnim: ValueAnimator? = null
    private var timeSec = 0f
    private var rotY = 0f
    private var lastT = 0L
    private var donePulse = 0f

    // Live smoothed microphone amplitude for REC 3D Ripple Orb
    private var targetAmp = 0f
    private var smoothAmp = 0f

    // 68dp side orb, 172x80dp transparent center stage for REC
    private val orbBox get() = d(68f)
    private val recW get() = d(172f)
    private val recH get() = d(80f)

    // Precomputed 1600-particle Fibonacci sphere (original v1.4 silky micro-dot density)
    private val baseX = FloatArray(PARTICLES)
    private val baseY = FloatArray(PARTICLES)
    private val baseZ = FloatArray(PARTICLES)
    private val diagCoord = FloatArray(PARTICLES)

    // Smooth state weights: 0=IDLE, 1=WORK(scan ridge), 2=REC, 3=PASTE, 4=RETRY
    private val weights = floatArrayOf(1f, 0f, 0f, 0f, 0f)
    private var curR = 242f
    private var curG = 245f
    private var curB = 252f

    // Up to 3 concurrent 3D geodesic tap ripples
    private val ripX = FloatArray(MAX_RIPPLES)
    private val ripY = FloatArray(MAX_RIPPLES)
    private val ripZ = FloatArray(MAX_RIPPLES)
    private val ripAge = FloatArray(MAX_RIPPLES) { -1f }
    private var ripHead = 0

    // Pre-allocated offscreen mipmap buffers (256 -> 128 -> target; zero-GC in onDraw)
    private val mip0Bitmap = Bitmap.createBitmap(MIP0, MIP0, Bitmap.Config.ARGB_8888)
    private val mip0Canvas = Canvas(mip0Bitmap)
    private val mip1Bitmap = Bitmap.createBitmap(MIP1, MIP1, Bitmap.Config.ARGB_8888)
    private val mip1Canvas = Canvas(mip1Bitmap)
    private val mip0Rect = Rect(0, 0, MIP0, MIP0)
    private val mip1Rect = Rect(0, 0, MIP1, MIP1)
    private val dstRect = RectF()

    // Preallocated Paints (zero allocation in onDraw)
    private val blitPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private var visualMode = 0 // 0=Monochrome Pearl, 1=Crimson Aggressive, 2=Ice Cyan Translate

    private val pasteIcon = ctx.getDrawable(R.drawable.ic_b_paste)?.mutate()?.apply { setTint(Color.parseColor("#0B0B0E")) }

    init {
        contentDescription = "Start Vani dictation"
        val golden = (PI * (3.0 - sqrt(5.0))).toFloat()
        for (i in 0 until PARTICLES) {
            val y = 1f - (i.toFloat() / (PARTICLES - 1)) * 2f
            val r = sqrt(max(0f, 1f - y * y))
            val theta = golden * i
            val x = cos(theta) * r
            val z = sin(theta) * r
            baseX[i] = x
            baseY[i] = y
            baseZ[i] = z
            diagCoord[i] = x * 0.78f + y * 0.62f
        }
        val coreR = MIP0_ORB_R * 0.91f
        corePaint.shader = RadialGradient(
            MIP0 / 2f - coreR * 0.30f, MIP0 / 2f - coreR * 0.32f, coreR,
            intArrayOf(Color.parseColor("#141824"), Color.parseColor("#06080D"), Color.parseColor("#010103")),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    fun setVisualMode(vMode: Int) {
        if (visualMode == vMode) return
        visualMode = vMode
        invalidate()
    }

    /** Launches a real 3D geodesic water ripple from the tapped point on the orb surface. */
    fun triggerRipple(touchX: Float, touchY: Float) {
        if (width <= 0 || height <= 0) return
        val cx = width / 2f
        val cy = height / 2f
        val orbR = if (expanded) d(34f) else min(width, height) * 0.41f
        if (orbR <= 1f) return
        val nx = (touchX - cx) / orbR
        val ny = (touchY - cy) / orbR
        val r2 = nx * nx + ny * ny
        if (expanded && r2 > 1.45f) return
        val len = if (r2 > 1f) sqrt(r2) else 1f
        val hx = nx / len
        val hy = ny / len
        val hz = sqrt(max(0f, 1f - hx * hx - hy * hy))

        val rx = 0.20f
        val cX = cos(-rx)
        val sX = sin(-rx)
        val y1 = hy * cX - hz * sX
        val z1 = hy * sX + hz * cX

        val cY = cos(-rotY)
        val sY = sin(-rotY)
        val lx = hx * cY + z1 * sY
        val lz = -hx * sY + z1 * cY

        val slot = ripHead % MAX_RIPPLES
        ripHead++
        ripX[slot] = lx
        ripY[slot] = y1
        ripZ[slot] = lz
        ripAge[slot] = 0f
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastT = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    fun setMode(m: Mode) {
        if (mode == m) return
        val wasExp = expanded
        mode = m
        expanded = m == Mode.REC
        if (expanded) {
            targetAmp = 0f
            smoothAmp = 0f
        } else if (m == Mode.PASTE) {
            donePulse = 1f
        }
        contentDescription = when (m) {
            Mode.IDLE -> "Start Vani dictation"
            Mode.REC -> "Recording: tap X to cancel or checkmark to finish"
            Mode.WORK -> "Writing down your speech"
            Mode.RETRY -> "Tap to retry failed dictation"
            Mode.PASTE -> "Tap to paste into text box"
        }
        if (wasExp != expanded) {
            requestLayout()
            revealAnim?.cancel()
            reveal = 1f
            if (isAttachedToWindow) {
                revealAnim = ValueAnimator.ofFloat(if (expanded) 0.40f else 0.65f, 1f).apply {
                    duration = 260
                    interpolator = OvershootInterpolator(1.2f)
                    addUpdateListener { reveal = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
        }
        invalidate()
    }

    fun pushLevel(amplitude: Float) {
        val norm = ((amplitude - 0.005f) / 0.14f).coerceIn(0f, 1f)
        targetAmp = max(norm, targetAmp * 0.65f)
        invalidate()
    }

    fun zoneAt(x: Float): Zone {
        if (!expanded) return Zone.ORB
        val w = width.toFloat()
        val end = d(44f)
        return when {
            x <= end -> Zone.CANCEL
            x >= w - end -> Zone.DONE
            else -> Zone.WAVE
        }
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = if (expanded) recW.toInt() else orbBox.toInt()
        val h = if (expanded) recH.toInt() else orbBox.toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastT == 0L) 0.016f else min(0.05f, max(0.001f, (now - lastT) / 1000f))
        lastT = now
        timeSec += dt

        val ampEase = 1f - exp(-dt * 12f)
        smoothAmp += (targetAmp - smoothAmp) * ampEase
        targetAmp *= exp(-dt * 4.5f)

        val cx = width / 2f
        val cy = height / 2f

        if (expanded) {
            drawRecSideButtons(c, cx, cy)
        }

        renderPbrOrbToMip0(dt)
        mip1Bitmap.eraseColor(Color.TRANSPARENT)
        mip1Canvas.drawBitmap(mip0Bitmap, mip0Rect, mip1Rect, blitPaint)

        val drawSize = if (expanded) {
            d(76f) * (0.86f + 0.14f * reveal.coerceIn(0f, 1.10f)) * (1f + smoothAmp * 0.045f)
        } else {
            min(width, height).toFloat() * reveal.coerceIn(0.2f, 1.0f)
        }
        val half = drawSize / 2f
        dstRect.set(cx - half, cy - half, cx + half, cy + half)
        c.drawBitmap(mip1Bitmap, mip1Rect, dstRect, blitPaint)

        if (mode == Mode.PASTE) {
            val iconOrbR = drawSize * 0.40f
            fill.color = when (visualMode) {
                1 -> Color.argb(220, 255, 86, 96)
                2 -> Color.argb(220, 96, 230, 255)
                else -> Color.argb(225, 246, 248, 252)
            }
            c.drawCircle(cx, cy, iconOrbR * 0.50f, fill)
            pasteIcon?.setTint(if (visualMode == 1) Color.WHITE else Color.parseColor("#0B0B0E"))
            val s = (iconOrbR * 0.70f).toInt()
            pasteIcon?.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt())
            pasteIcon?.draw(c)
        }

        if (isAttachedToWindow) postInvalidateOnAnimation()
    }

    private fun drawRecSideButtons(c: Canvas, cx: Float, cy: Float) {
        val open = reveal.coerceIn(0f, 1.15f)
        val br = d(15.5f) * min(1f, 0.45f + 0.55f * open)
        val spread = (width / 2f - d(20f)) * min(1f, open)
        val lx = cx - spread
        val rx = cx + spread

        fill.color = Color.argb(232, 16, 17, 22)
        c.drawCircle(lx, cy, br, fill)
        rim.color = Color.argb(95, 255, 255, 255)
        rim.strokeWidth = d(1.1f)
        c.drawCircle(lx, cy, br - d(0.55f), rim)

        fill.color = when (visualMode) {
            1 -> Color.parseColor("#FF5E57")
            2 -> Color.parseColor("#38BDF8")
            else -> Color.parseColor("#EDEDEF")
        }
        c.drawCircle(rx, cy, br, fill)

        stroke.color = Color.argb(235, 238, 240, 246)
        stroke.strokeWidth = d(2.0f)
        val xs = d(4.5f) * min(1f, open)
        c.drawLine(lx - xs, cy - xs, lx + xs, cy + xs, stroke)
        c.drawLine(lx + xs, cy - xs, lx - xs, cy + xs, stroke)

        stroke.color = if (visualMode == 0) Color.parseColor("#0B0B0E") else Color.WHITE
        stroke.strokeWidth = d(2.2f)
        path.reset()
        path.moveTo(rx - d(5.4f), cy + d(0.3f))
        path.lineTo(rx - d(1.5f), cy + d(4.1f))
        path.lineTo(rx + d(5.7f), cy - d(3.9f))
        c.drawPath(path, stroke)
    }

    private fun renderPbrOrbToMip0(dt: Float) {
        mip0Bitmap.eraseColor(Color.TRANSPARENT)
        val c = mip0Canvas

        val activeIdx = when (mode) {
            Mode.IDLE -> 0
            Mode.WORK -> 1
            Mode.REC -> 2
            Mode.PASTE -> 3
            Mode.RETRY -> 0
        }
        val ease = 1f - exp(-dt * if (mode == Mode.PASTE) 10f else 7.5f)
        for (i in 0..4) {
            val target = if (i == activeIdx) 1f else 0f
            weights[i] += (target - weights[i]) * ease
        }
        if (donePulse > 0f) donePulse = max(0f, donePulse - dt * 1.8f)

        val tr: Float
        val tg: Float
        val tb: Float
        when {
            visualMode == 1 -> { tr = 255f; tg = 86f; tb = 96f }
            visualMode == 2 -> { tr = 96f; tg = 230f; tb = 255f }
            mode == Mode.WORK -> { tr = 255f; tg = 255f; tb = 255f }
            mode == Mode.PASTE -> { tr = 250f; tg = 252f; tb = 255f }
            mode == Mode.REC -> { tr = 238f; tg = 246f; tb = 255f }
            else -> { tr = 242f; tg = 245f; tb = 252f }
        }
        val cEase = 1f - exp(-dt * 8.5f)
        curR += (tr - curR) * cEase
        curG += (tg - curG) * cEase
        curB += (tb - curB) * cEase

        var hasRipples = false
        for (k in 0 until MAX_RIPPLES) {
            if (ripAge[k] >= 0f) {
                ripAge[k] += dt
                if (ripAge[k] > 2.0f) ripAge[k] = -1f else hasRipples = true
            }
        }

        val wThink = weights[0]
        val wSearch = weights[1]
        val wRec = weights[2]
        val wDone = weights[3]

        val spinSpeed = wThink * 0.25f + wSearch * 0.42f + wRec * (0.36f + smoothAmp * 0.26f) + wDone * 0.16f
        rotY += dt * spinSpeed
        val rotX = 0.20f + sin(timeSec * 0.48f) * 0.08f
        val cY = cos(rotY)
        val sY = sin(rotY)
        val cX = cos(rotX)
        val sX = sin(rotX)

        val cx = MIP0 / 2f
        val cy = MIP0 / 2f
        val orbR = MIP0_ORB_R
        val fov = orbR * 3.55f

        // 1. Original v1.4 deep obsidian inner-core occlusion sphere
        c.drawCircle(cx, cy, orbR * 0.91f, corePaint)

        val ir = curR.toInt().coerceIn(0, 255)
        val ig = curG.toInt().coerceIn(0, 255)
        val ib = curB.toInt().coerceIn(0, 255)
        val liveEnergy = 0.50f + smoothAmp * 0.85f

        for (i in 0 until PARTICLES) {
            val ux = baseX[i]
            val uy = baseY[i]
            val uz = baseZ[i]

            val rx1 = ux * cY - uz * sY
            val rz1 = ux * sY + uz * cY
            val ry2 = uy * cX - rz1 * sX
            val rz2 = uy * sX + rz1 * cX

            var disp = 0f
            var slope = 0f
            if (wThink > 0.005f) {
                val ph = diagCoord[i] * 3.8f - timeSec * 1.45f
                disp += wThink * (0.036f * sin(ph))
                slope += wThink * (0.30f * cos(ph))
            }
            if (wSearch > 0.005f) {
                val ph = diagCoord[i] * 9.0f - timeSec * 2.55f
                disp += wSearch * (0.068f * sin(ph))
                slope += wSearch * (0.62f * cos(ph))
            }
            if (wRec > 0.005f) {
                val frontAngle = acos(rz2.coerceIn(-1f, 1f))
                val ph = frontAngle * 10.5f - timeSec * 5.0f
                val env = 0.45f + 0.55f * max(0f, rz2)
                val speak = sin(uy * 7.2f + timeSec * 6.0f) * cos(rx1 * 6.2f - timeSec * 3.4f) * smoothAmp
                disp += wRec * (0.056f * sin(ph) * env * liveEnergy + 0.030f * speak)
                slope += wRec * (0.52f * cos(ph) * env * liveEnergy + 0.25f * speak)
            }
            if (wDone > 0.005f) {
                val ph = (ux + uy + uz) * 2.6f - timeSec * 1.1f
                disp += wDone * (0.012f * sin(ph) + donePulse * 0.035f)
                slope += wDone * (0.14f * cos(ph))
            }

            if (hasRipples) {
                for (k in 0 until MAX_RIPPLES) {
                    val age = ripAge[k]
                    if (age >= 0f) {
                        val dot = (ux * ripX[k] + uy * ripY[k] + uz * ripZ[k]).coerceIn(-1f, 1f)
                        val geo = acos(dot)
                        val delta = geo - age * 2.4f
                        val env = exp(-age * 1.8f) * exp(-(delta * delta) * 22f)
                        disp += env * sin(delta * 18f) * 0.095f
                        slope += env * cos(delta * 18f) * 0.72f
                    }
                }
            }

            val rad = 1f + disp
            val x3 = rx1 * rad
            val y3 = ry2 * rad
            val z3 = rz2 * rad

            if (z3 < -0.04f && (x3 * x3 + y3 * y3) < 0.96f) continue

            val scale = fov / (fov - z3 * orbR)
            val sx = cx + x3 * orbR * scale
            val sy = cy + y3 * orbR * scale

            var nx = rx1 + slope * 0.34f
            var ny = ry2 + slope * 0.28f
            var nz = rz2
            val nLen = sqrt(nx * nx + ny * ny + nz * nz)
            if (nLen > 0.0001f) { nx /= nLen; ny /= nLen; nz /= nLen }

            val ndotl = max(0f, nx * LX + ny * LY + nz * LZ)
            val ndoth = max(0f, nx * HX + ny * HY + nz * HZ)
            val spec = ndoth.pow(9f) * 1.10f
            val ndote = max(0f, nz)
            val fresnel = (1f - ndote).pow(2.4f) * 0.82f
            val ao = (0.88f + disp * 7.8f).coerceIn(0.24f, 1.42f)

            val frontFade = ((z3 + 0.24f) / 1.08f).coerceIn(0f, 1f)
            val lum = ((0.20f + ndotl * 0.78f + spec + fresnel) * ao * (0.18f + 0.82f * frontFade)).coerceIn(0.05f, 1f)

            val alpha = (23 + (lum.pow(1.02f) * 232f).toInt()).coerceIn(23, 255)
            dotPaint.color = Color.argb(alpha, ir, ig, ib)
            val dotR = MIP0_BASE_DOT * (0.64f + frontFade * 0.76f + max(0f, disp) * 3.4f + spec * 0.42f) * scale
            c.drawCircle(sx, sy, dotR, dotPaint)
        }

        // 3. Original v1.4 optical Fresnel rim sheen
        rim.color = Color.argb(56, ir, ig, ib)
        rim.strokeWidth = 1.6f
        c.drawCircle(cx, cy, orbR * 0.99f, rim)
    }

    private companion object {
        const val PARTICLES = 1600
        const val MAX_RIPPLES = 3
        const val MIP0 = 256
        const val MIP1 = 128
        const val MIP0_ORB_R = 104f
        const val MIP0_BASE_DOT = 1.30f

        const val LX = -0.42f
        const val LY = -0.52f
        const val LZ = 0.74f
        const val HX = -0.2255f
        const val HY = -0.2792f
        const val HZ = 0.9334f
    }
}
