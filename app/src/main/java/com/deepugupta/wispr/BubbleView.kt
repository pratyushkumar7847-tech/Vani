/*
 * Vani (forked from ALWAYSWISPR by Deepu Gupta)
 * Copyright 2026 Deepu Gupta
 * Licensed under the Apache License, Version 2.0 (see LICENSE).
 * SPDX-License-Identifier: Apache-2.0
 *
 * 3D Fibonacci Ripple Orb physics, wave presets, depth occlusion, and shading
 * ported from qqin3/ripple-orb (https://github.com/qqin3/ripple-orb)
 * Copyright (c) 2026 qqin3 — Licensed under the MIT License.
 */
package com.deepugupta.wispr

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Vani v1.9.7 Ripple Orb (powered by qqin3/ripple-orb MIT):
 *  - Offscreen 256x256 -> 128x128 -> target filtered mipmap downscaling for silky
 *    micro-dot fidelity at 68dp/76dp floating overlay and keyboard sizes.
 *  - Exact 6-state physics presets (thinking/IDLE, searching/WORK, listening+speaking/REC,
 *    done/PASTE, error/RETRY) with smooth exponential interpolation and auto pulse ripples.
 *  - Real back/front depth split with solid #000000 occlusion core (baseRadius * 0.93).
 *  - Up to 4 concurrent 3D geodesic tap ripples.
 *  - Preserves Vani visualMode tints: 0=Monochrome Pearl, 1=Crimson Aggressive, 2=Ice Cyan Translate.
 */
class BubbleView(ctx: Context) : View(ctx) {

    enum class Mode { IDLE, REC, WORK, RETRY, PASTE }
    enum class Zone { ORB, CANCEL, WAVE, DONE }

    private data class Preset(
        val rotY: Float,
        val rotX: Float,
        val amp: Float,
        val freq: Float,
        val speed: Float,
        val scan: Float,
        val audio: Float,
        val voice: Float,
        val jitter: Float,
        val r: Float,
        val g: Float,
        val b: Float,
        val contrast: Float
    )

    private val dp = resources.displayMetrics.density
    private fun d(v: Float) = v * dp

    var mode: Mode = Mode.IDLE
        private set
    private var expanded = false
    private var reveal = 1f
    private var revealAnim: ValueAnimator? = null
    private var simTime = 4.2f
    private var rotY = 0.65f
    private var rotX = 0.24f
    private var lastT = 0L
    private var pulse = 0f

    // Live smoothed microphone amplitude for REC (blends listening <-> speaking)
    private var targetAmp = 0f
    private var smoothAmp = 0f

    // 68dp side orb, 172x80dp transparent center stage for REC (NO pill bar / NO waveform layer)
    private val orbBox get() = d(74f)
    private val recW get() = d(180f)
    private val recH get() = d(86f)

    // Precomputed Fibonacci sphere points (x, y, z) + deterministic per-point hash rnd
    private val baseX = FloatArray(PARTICLES)
    private val baseY = FloatArray(PARTICLES)
    private val baseZ = FloatArray(PARTICLES)
    private val baseRnd = FloatArray(PARTICLES)

    // Zero-GC preallocated projection buffers for back/front depth split
    private val backSx = FloatArray(PARTICLES)
    private val backSy = FloatArray(PARTICLES)
    private val backSize = FloatArray(PARTICLES)
    private val backAlpha = FloatArray(PARTICLES)
    private val frontSx = FloatArray(PARTICLES)
    private val frontSy = FloatArray(PARTICLES)
    private val frontSize = FloatArray(PARTICLES)
    private val frontAlpha = FloatArray(PARTICLES)

    // Smoothly interpolated preset values (initialized from thinking)
    private var curRotY = P_THINKING.rotY
    private var curRotX = P_THINKING.rotX
    private var curAmp = P_THINKING.amp
    private var curFreq = P_THINKING.freq
    private var curSpeed = P_THINKING.speed
    private var curScan = P_THINKING.scan
    private var curAudio = P_THINKING.audio
    private var curVoice = P_THINKING.voice
    private var curJitter = P_THINKING.jitter
    private var curR = P_THINKING.r
    private var curG = P_THINKING.g
    private var curB = P_THINKING.b
    private var curContrast = P_THINKING.contrast

    // Up to 4 concurrent 3D geodesic tap ripples
    private val ripX = FloatArray(MAX_RIPPLES)
    private val ripY = FloatArray(MAX_RIPPLES)
    private val ripZ = FloatArray(MAX_RIPPLES)
    private val ripAge = FloatArray(MAX_RIPPLES) { -1f }
    private val ripStrength = FloatArray(MAX_RIPPLES)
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
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.BLACK
    }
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

    private val pasteIcon = ctx.getDrawable(R.drawable.ic_b_paste)?.mutate()?.apply {
        setTint(Color.parseColor("#0B0B0E"))
    }

    init {
        contentDescription = "Start Vani dictation"
        val golden = (PI * (3.0 - sqrt(5.0))).toFloat()
        for (i in 0 until PARTICLES) {
            val y = 1f - (i.toFloat() / (PARTICLES - 1)) * 2f
            val r = sqrt(max(0f, 1f - y * y))
            val theta = golden * i
            baseX[i] = cos(theta) * r
            baseY[i] = y
            baseZ[i] = sin(theta) * r
            baseRnd[i] = (((i.toLong() * 2654435761L) and 0xFFFFFFFFL).toFloat() / 4294967296f)
        }
    }

    fun setVisualMode(vMode: Int) {
        if (visualMode == vMode) return
        visualMode = vMode
        spawnRipple(0.35f, -0.45f, 0.82f, 0.11f)
        invalidate()
    }

    private fun spawnRipple(nx: Float, ny: Float, nz: Float, strength: Float = 0.12f) {
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        val inv = if (len > 0.0001f) 1f / len else 1f
        val slot = ripHead % MAX_RIPPLES
        ripHead++
        ripX[slot] = nx * inv
        ripY[slot] = ny * inv
        ripZ[slot] = nz * inv
        ripAge[slot] = 0f
        ripStrength[slot] = strength
    }

    /** Launches a real 3D geodesic ripple from the tapped point on the orb surface. */
    fun triggerRipple(touchX: Float, touchY: Float) {
        if (width <= 0 || height <= 0) return
        val cx = width / 2f
        val cy = height / 2f
        val orbR = if (expanded) d(30f) else min(width, height) * 0.365f
        if (orbR <= 1f) return
        val dx = (touchX - cx) / orbR
        val dy = (touchY - cy) / orbR
        val d2 = dx * dx + dy * dy
        if (d2 <= 1.25f) {
            val dz = sqrt(max(0.05f, 1f - min(1f, d2)))
            spawnRipple(dx, dy, dz, 0.13f)
            invalidate()
        }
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
        pulse = 1f
        spawnRipple(0.35f, -0.45f, 0.82f, if (m == Mode.PASTE) 0.09f else 0.12f)
        if (expanded) {
            targetAmp = 0f
            smoothAmp = 0f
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
        simTime += dt

        // Smooth voice amplitude envelope for REC mode (listening <-> speaking blend)
        val ampEase = 1f - exp(-dt * if (targetAmp > smoothAmp) 18f else 9f)
        smoothAmp += (targetAmp - smoothAmp) * ampEase
        targetAmp *= exp(-dt * 7.5f)

        val cx = width / 2f
        val cy = height / 2f

        // 1. Floating minimal [X] and [✓] circles in REC mode
        if (expanded) {
            drawRecSideButtons(c, cx, cy)
        }

        // 2. Render qqin3/ripple-orb 3D sphere into 256x256 mip0 -> 128x128 mip1 -> screen
        renderRippleOrbToMip0(dt)
        mip1Bitmap.eraseColor(Color.TRANSPARENT)
        mip1Canvas.drawBitmap(mip0Bitmap, mip0Rect, mip1Rect, blitPaint)

        val drawSize = if (expanded) {
            d(84f) * (0.88f + 0.12f * reveal.coerceIn(0f, 1.10f)) * (1f + smoothAmp * 0.03f)
        } else {
            min(width, height).toFloat() * reveal.coerceIn(0.2f, 1.0f)
        }
        val half = drawSize / 2f
        dstRect.set(cx - half, cy - half, cx + half, cy + half)
        c.drawBitmap(mip1Bitmap, mip1Rect, dstRect, blitPaint)

        // 3. Action icon for PASTE over subtle mode-matched center backing
        if (mode == Mode.PASTE) {
            val iconOrbR = drawSize * 0.36f
            fill.color = when (visualMode) {
                1 -> Color.argb(220, 255, 86, 96)
                2 -> Color.argb(220, 96, 230, 255)
                else -> Color.argb(225, 222, 242, 228)
            }
            c.drawCircle(cx, cy, iconOrbR * 0.52f, fill)
            pasteIcon?.setTint(if (visualMode == 1) Color.WHITE else Color.parseColor("#0B0B0E"))
            val s = (iconOrbR * 0.72f).toInt()
            pasteIcon?.setBounds(
                (cx - s / 2).toInt(),
                (cy - s / 2).toInt(),
                (cx + s / 2).toInt(),
                (cy + s / 2).toInt()
            )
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

        // Left floating obsidian glass [X] cancel button
        fill.color = Color.argb(232, 16, 17, 22)
        c.drawCircle(lx, cy, br, fill)
        rim.color = Color.argb(95, 255, 255, 255)
        rim.strokeWidth = d(1.1f)
        c.drawCircle(lx, cy, br - d(0.55f), rim)

        // Right floating off-white (or mode-accent) [✓] commit button
        fill.color = when (visualMode) {
            1 -> Color.parseColor("#FF5E57")
            2 -> Color.parseColor("#38BDF8")
            else -> Color.parseColor("#EDEDEF")
        }
        c.drawCircle(rx, cy, br, fill)

        // X glyph
        stroke.color = Color.argb(235, 238, 240, 246)
        stroke.strokeWidth = d(2.0f)
        val xs = d(4.5f) * min(1f, open)
        c.drawLine(lx - xs, cy - xs, lx + xs, cy + xs, stroke)
        c.drawLine(lx + xs, cy - xs, lx - xs, cy + xs, stroke)

        // Checkmark glyph
        stroke.color = if (visualMode == 0) Color.parseColor("#0B0B0E") else Color.WHITE
        stroke.strokeWidth = d(2.2f)
        path.reset()
        path.moveTo(rx - d(5.4f), cy + d(0.3f))
        path.lineTo(rx - d(1.5f), cy + d(4.1f))
        path.lineTo(rx + d(5.7f), cy - d(3.9f))
        c.drawPath(path, stroke)
    }

    private fun renderRippleOrbToMip0(dt: Float) {
        mip0Bitmap.eraseColor(Color.TRANSPARENT)
        val c = mip0Canvas

        // Resolve target preset from Vani mode (+ real voice blend in REC)
        val basePreset: Preset
        val spMix: Float
        when (mode) {
            Mode.IDLE -> { basePreset = P_THINKING; spMix = 0f }
            Mode.WORK -> { basePreset = P_SEARCHING; spMix = 0f }
            Mode.REC -> { basePreset = P_LISTENING; spMix = ((smoothAmp - 0.14f) / 0.55f).coerceIn(0f, 1f) }
            Mode.PASTE -> { basePreset = P_DONE; spMix = 0f }
            Mode.RETRY -> { basePreset = P_ERROR; spMix = 0f }
        }

        val tRotY = basePreset.rotY + (P_SPEAKING.rotY - basePreset.rotY) * spMix
        val tRotX = basePreset.rotX + (P_SPEAKING.rotX - basePreset.rotX) * spMix
        val tAmp = basePreset.amp + (P_SPEAKING.amp - basePreset.amp) * spMix + (if (mode == Mode.REC) smoothAmp * 0.022f else 0f)
        val tFreq = basePreset.freq + (P_SPEAKING.freq - basePreset.freq) * spMix
        val tSpeed = basePreset.speed + (P_SPEAKING.speed - basePreset.speed) * spMix
        val tScan = basePreset.scan + (P_SPEAKING.scan - basePreset.scan) * spMix
        val tAudio = basePreset.audio + (P_SPEAKING.audio - basePreset.audio) * spMix
        val tVoice = basePreset.voice + (P_SPEAKING.voice - basePreset.voice) * spMix
        val tJitter = basePreset.jitter + (P_SPEAKING.jitter - basePreset.jitter) * spMix
        val tContrast = basePreset.contrast + (P_SPEAKING.contrast - basePreset.contrast) * spMix

        // Preserve Vani's active visualMode color tints (unless RETRY error coral override)
        val tR: Float
        val tG: Float
        val tB: Float
        when {
            mode == Mode.RETRY -> { tR = P_ERROR.r; tG = P_ERROR.g; tB = P_ERROR.b }
            visualMode == 1 -> { tR = 255f; tG = 86f; tB = 96f }
            visualMode == 2 -> { tR = 96f; tG = 230f; tB = 255f }
            else -> {
                tR = basePreset.r + (P_SPEAKING.r - basePreset.r) * spMix
                tG = basePreset.g + (P_SPEAKING.g - basePreset.g) * spMix
                tB = basePreset.b + (P_SPEAKING.b - basePreset.b) * spMix
            }
        }

        val lerp = 1f - exp(-dt * 9.0f)
        curRotY += (tRotY - curRotY) * lerp
        curRotX += (tRotX - curRotX) * lerp
        curAmp += (tAmp - curAmp) * lerp
        curFreq += (tFreq - curFreq) * lerp
        curSpeed += (tSpeed - curSpeed) * lerp
        curScan += (tScan - curScan) * lerp
        curAudio += (tAudio - curAudio) * lerp
        curVoice += (tVoice - curVoice) * lerp
        curJitter += (tJitter - curJitter) * lerp
        curR += (tR - curR) * lerp
        curG += (tG - curG) * lerp
        curB += (tB - curB) * lerp
        curContrast += (tContrast - curContrast) * lerp

        pulse = max(0f, pulse - dt * 1.4f)

        // Advance active 3D geodesic ripples
        var activeRipples = 0
        for (k in 0 until MAX_RIPPLES) {
            if (ripAge[k] >= 0f) {
                ripAge[k] += dt * 1.55f
                if (ripAge[k] > 1.8f) {
                    ripAge[k] = -1f
                } else {
                    activeRipples++
                }
            }
        }

        rotY += curRotY * dt
        rotX = 0.22f + sin(simTime * 0.45f) * 0.16f + curRotX * 0.4f

        val cosY = cos(rotY)
        val sinY = sin(rotY)
        val cosX = cos(rotX)
        val sinX = sin(rotX)

        val cx = MIP0 * 0.5f
        val cy = MIP0 * 0.5f
        val baseRadius = MIP0_ORB_R
        val fov = baseRadius * FOV_RATIO
        val shakeX = if (curJitter > 0.05f) {
            sin(simTime * 42f) * curJitter * (1.2f + pulse * 2.2f) * (MIP0 / 240f)
        } else {
            0f
        }
        val scanPos = sin(simTime * 1.75f) * 0.92f
        val voiceEnv = if (mode == Mode.REC) (0.28f + smoothAmp * 0.95f) else (0.55f + 0.45f * sin(simTime * 2.4f) * cos(simTime * 4.9f))
        val audioEnv = 0.65f + 0.35f * sin(simTime * 2.1f)
        val sizeScale = MIP0 / 240f

        var backCount = 0
        var frontCount = 0

        for (i in 0 until PARTICLES) {
            val ox = baseX[i]
            val oy = baseY[i]
            val oz = baseZ[i]
            val rnd = baseRnd[i]

            val x1 = ox * cosY - oz * sinY
            val z1 = ox * sinY + oz * cosY
            val y2 = oy * cosX - z1 * sinX
            val z2 = oy * sinX + z1 * cosX
            val x2 = x1

            val diag = x2 * 0.64f + y2 * 0.58f + z2 * 0.50f
            var disp = sin(diag * curFreq - simTime * curSpeed) * curAmp

            if (curScan > 0.01f) {
                val band = x2 * 0.68f - y2 * 0.54f + z2 * 0.49f
                val delta = band - scanPos
                disp += curScan * exp(-(delta * delta) / 0.095f) * cos(delta * 11.5f) * 0.115f
            }
            if (curAudio > 0.01f) {
                val polar = acos(z2.coerceIn(-1f, 1f))
                disp += curAudio * sin(polar * 9.5f - simTime * 4.8f) * audioEnv * 0.068f
            }
            if (curVoice > 0.01f) {
                disp += curVoice * sin(y2 * 6.8f + simTime * 5.6f) * cos(x2 * 4.8f - simTime * 3.9f) * voiceEnv * 0.092f
            }
            if (curJitter > 0.01f) {
                disp += curJitter * sin((x2 * 12.0f - y2 * 9.0f) + simTime * 8.5f) * cos(z2 * 10.0f - simTime * 6.0f) * 0.064f
            }
            if (activeRipples > 0) {
                for (r in 0 until MAX_RIPPLES) {
                    val age = ripAge[r]
                    if (age >= 0f) {
                        val dot = (x2 * ripX[r] + y2 * ripY[r] + z2 * ripZ[r]).coerceIn(-1f, 1f)
                        val arc = acos(dot)
                        val diff = arc - age * 2.4f
                        val env = exp(-(diff * diff) / 0.11f) * max(0f, 1f - age / 1.8f)
                        disp += cos(diff * 10.0f) * env * ripStrength[r]
                    }
                }
            }

            val radius = baseRadius * (1f + disp)
            val pz = z2 * radius
            val ndotl = max(0f, x2 * LX + y2 * LY + z2 * LZ)
            val crest = max(0f, disp * 7.8f)
            val rimLight = (1f - abs(z2)).pow(2.4f) * max(0f, z2 + 0.35f)
            val frontFade = ((z2 + 0.34f) / 0.85f).coerceIn(0f, 1f)
            val lum = ((ndotl.pow(1.28f) * 0.72f + crest * 0.44f + rimLight * 0.16f) * curContrast)
                .coerceIn(0f, 1f) * frontFade

            val alpha = if (lum < 0.06f) 0f else min(0.98f, 0.08f + lum * 0.92f)
            if (alpha <= 0.02f) continue

            val sc = fov / (fov - pz)
            val sx = cx + shakeX + x2 * radius * sc
            val sy = cy + y2 * radius * sc
            val dotSize = (0.72f + lum * 0.72f + (rnd - 0.5f) * 0.16f) * sc * sizeScale * DOT_BOOST

            if (z2 < 0f) {
                backSx[backCount] = sx
                backSy[backCount] = sy
                backSize[backCount] = dotSize
                backAlpha[backCount] = alpha * 0.55f
                backCount++
            } else {
                frontSx[frontCount] = sx
                frontSy[frontCount] = sy
                frontSize[frontCount] = dotSize
                frontAlpha[frontCount] = alpha
                frontCount++
            }
        }

        val ir = curR.toInt().coerceIn(0, 255)
        val ig = curG.toInt().coerceIn(0, 255)
        val ib = curB.toInt().coerceIn(0, 255)

        // Pass 1: Back hemisphere particles (dimmed for depth)
        for (i in 0 until backCount) {
            val a = (backAlpha[i] * 255f).toInt().coerceIn(0, 255)
            dotPaint.color = Color.argb(a, ir, ig, ib)
            val hs = backSize[i] * 0.5f
            c.drawRect(backSx[i] - hs, backSy[i] - hs, backSx[i] + hs, backSy[i] + hs, dotPaint)
        }

        // Pass 2: Pure black occlusion core (exact qqin3/ripple-orb 0.93x trick!)
        c.drawCircle(cx + shakeX, cy, baseRadius * 0.93f, corePaint)

        // Pass 3: Front hemisphere particles (full crisp contrast)
        for (i in 0 until frontCount) {
            val a = (frontAlpha[i] * 255f).toInt().coerceIn(0, 255)
            dotPaint.color = Color.argb(a, ir, ig, ib)
            val hs = frontSize[i] * 0.5f
            c.drawRect(frontSx[i] - hs, frontSy[i] - hs, frontSx[i] + hs, frontSy[i] + hs, dotPaint)
        }
    }

    private companion object {
        const val PARTICLES = 2850
        const val MAX_RIPPLES = 4
        const val MIP0 = 256
        const val MIP1 = 128
        const val MIP0_ORB_R = 104f
        const val FOV_RATIO = 5.266667f // exact 1.58 / 0.30 from qqin3/ripple-orb
        const val DOT_BOOST = 1.05f     // delicate crisp micro-dots matching qqin3/ripple-orb

        const val LX = -0.52f
        const val LY = -0.56f
        const val LZ = 0.645f

        val P_THINKING = Preset(0.18f, 0.10f, 0.056f, 5.0f, 1.45f, 0.0f, 0.00f, 0.0f, 0.0f, 236f, 236f, 238f, 1.15f)
        val P_SEARCHING = Preset(0.26f, -0.14f, 0.082f, 4.4f, 2.10f, 1.0f, 0.00f, 0.0f, 0.0f, 244f, 244f, 246f, 1.25f)
        val P_LISTENING = Preset(0.16f, 0.06f, 0.062f, 8.6f, 2.25f, 0.0f, 1.00f, 0.0f, 0.0f, 238f, 240f, 244f, 1.18f)
        val P_SPEAKING = Preset(0.20f, 0.08f, 0.088f, 6.4f, 2.65f, 0.0f, 0.30f, 0.85f, 0.0f, 248f, 248f, 250f, 1.28f)
        val P_DONE = Preset(0.10f, 0.04f, 0.020f, 4.0f, 1.10f, 0.0f, 0.00f, 0.0f, 0.0f, 222f, 242f, 228f, 1.08f)
        val P_ERROR = Preset(0.18f, -0.12f, 0.072f, 10.0f, 3.60f, 0.0f, 0.00f, 0.0f, 0.8f, 224f, 108f, 108f, 1.26f)
    }
}
