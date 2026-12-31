// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Peter Adel / AirPilot Contributors
// https://github.com/0PeterAdel/airpilot

package io.airpilot.android.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

/**
 * AirPilot's signature focal element: an original luminous OLED orb with a gentle
 * breathing halo, subtle orbital arc, and crisp geometric glider mark.
 */
internal class AirPilotOrbView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arcRect = RectF()
    private val gliderPath = Path()
    private var phase = 0f
    private var live = false
    private var showGlider = true
    private var gliderOffsetY = -0.10f

    private val animator = ValueAnimator.ofFloat(0f, (Math.PI * 2.0).toFloat()).apply {
        duration = 6200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    fun setLive(active: Boolean) {
        if (live == active) return
        live = active
        invalidate()
    }

    fun configureGlider(visible: Boolean, offsetYFraction: Float = -0.10f) {
        showGlider = visible
        gliderOffsetY = offsetYFraction
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && ValueAnimator.areAnimatorsEnabled()) {
            if (!animator.isRunning) animator.start()
        } else {
            animator.cancel()
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val minDim = minOf(w, h)
        val breath = 0.5f + 0.5f * sin(phase.toDouble()).toFloat()

        // Outer ambient radial halo (Rafeeq Emerald-Teal palette)
        val haloRadius = minDim * (0.48f + breath * 0.025f)
        val haloCore = if (live) 0x552dd4bf else 0x4410b981
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx,
            cy,
            haloRadius,
            intArrayOf(haloCore, 0x180f766e, Color.TRANSPARENT),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, haloRadius, paint)
        paint.shader = null

        // Main luminous emerald-teal sphere
        val r = minDim * 0.36f
        paint.shader = RadialGradient(
            cx - r * 0.24f,
            cy - r * 0.30f,
            r * 1.45f,
            if (live) {
                intArrayOf(0xff5eead4.toInt(), 0xff14b8a6.toInt(), 0xff115e59.toInt())
            } else {
                intArrayOf(0xff34d399.toInt(), 0xff059669.toInt(), 0xff064e3b.toInt())
            },
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, r, paint)
        paint.shader = null

        // Specular rim hairline
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.25f * density
        paint.color = if (live) 0x9999f6e4.toInt() else 0x66d1fae5
        canvas.drawCircle(cx, cy, r, paint)

        // Subtle sweeping orbital arc
        val orbitR = r * 1.15f
        arcRect.set(cx - orbitR, cy - orbitR, cx + orbitR, cy + orbitR)
        paint.strokeWidth = 1.5f * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = if (live) 0xcc2dd4bf.toInt() else 0x6634d399
        val startDeg = Math.toDegrees(phase.toDouble()).toFloat()
        canvas.drawArc(arcRect, startDeg, 68f, false, paint)

        if (showGlider) {
            // Distinct Rafeeq geometric 5-bar voiceprint wave emblem
            val baseCy = cy + r * gliderOffsetY
            val barSpacing = r * 0.19f
            val heights = floatArrayOf(0.24f, 0.44f, 0.62f, 0.44f, 0.24f)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = (3.4f * density).coerceAtLeast(2.5f)
            paint.color = Color.WHITE
            for (i in heights.indices) {
                val offset = (i - 2) * barSpacing
                val anim = 1f + 0.16f * sin((phase * 2.0 + i * 0.9)).toFloat()
                val halfH = r * heights[i] * 0.48f * anim
                canvas.drawLine(cx + offset, baseCy - halfH, cx + offset, baseCy + halfH, paint)
            }
        }
    }
}
