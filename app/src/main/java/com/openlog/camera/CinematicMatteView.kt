package com.openlog.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Draws cinematic letterbox masks (mattes) and crosshairs on the viewfinder.
 * Supports industry standard cinema ratios: 1.85, 2.0, 2.35, 2.37, 2.40, 2.44, 2.76, 3.20.
 */
class CinematicMatteView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : View(context, attrs, defStyle) {

    var isMatted: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var targetRatio: Float = 16f / 9f
        set(value) {
            field = value
            invalidate()
        }

    var isPortrait: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var isCrosshairEnabled: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val mattePaint = Paint().apply {
        color = Color.parseColor("#E6000000") // 90% black letterbox
        style = Paint.Style.FILL
    }

    private val guideLinePaint = Paint().apply {
        color = Color.parseColor("#66FFB300") // Subtle gold guide line
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }

    private val crosshairPaint = Paint().apply {
        color = Color.parseColor("#4DFFFFFF") // Subtle center crosshair
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isMatted) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val viewRatio = w / h

        if (targetRatio > viewRatio) {
            // Letterbox (top & bottom bars)
            val activeHeight = w / targetRatio
            val barHeight = (h - activeHeight) / 2f

            mattePaint.color = if (isPortrait) Color.parseColor("#99000000") else Color.parseColor("#E6000000")

            // Top bar
            canvas.drawRect(0f, 0f, w, barHeight, mattePaint)
            // Bottom bar
            canvas.drawRect(0f, h - barHeight, w, h, mattePaint)

            // Guide lines
            canvas.drawLine(0f, barHeight, w, barHeight, guideLinePaint)
            canvas.drawLine(0f, h - barHeight, w, h - barHeight, guideLinePaint)
        } else if (targetRatio < viewRatio) {
            // Pillarbox (left & right bars)
            val activeWidth = h * targetRatio
            val barWidth = (w - activeWidth) / 2f

            mattePaint.color = Color.parseColor("#E6000000")

            // Left bar
            canvas.drawRect(0f, 0f, barWidth, h, mattePaint)
            // Right bar
            canvas.drawRect(w - barWidth, 0f, w, h, mattePaint)

            // Guide lines
            canvas.drawLine(barWidth, 0f, barWidth, h, guideLinePaint)
            canvas.drawLine(w - barWidth, 0f, w - barWidth, h, guideLinePaint)
        }

        // Center reticle
        if (isCrosshairEnabled) {
            val cx = w / 2f
            val cy = h / 2f
            val crossSize = 24f
            canvas.drawLine(cx - crossSize, cy, cx + crossSize, cy, crosshairPaint)
            canvas.drawLine(cx, cy - crossSize, cx, cy + crossSize, crosshairPaint)
        }
    }
}
