package com.example.pococam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

/** Garis bantu 3x3 (rule of thirds). */
class GridOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 255, 255, 255)
        strokeWidth = 2f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        for (i in 1..2) {
            canvas.drawLine(w * i / 3f, 0f, w * i / 3f, h, paint)
            canvas.drawLine(0f, h * i / 3f, w, h * i / 3f, paint)
        }
    }
}

/** Indikator level / garis horizon. Berubah kuning saat ponsel lurus. */
class LevelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var angle = 0f
    private var active = true

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
    }

    /** angle dalam derajat, positif = ponsel miring searah jarum jam. */
    fun setAngle(degrees: Float, isActive: Boolean) {
        angle = degrees
        active = isActive
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active) return
        val cx = width / 2f
        val cy = height / 2f
        val half = width * 0.18f
        val level = abs(angle) < 1f

        paint.color = if (level) Color.YELLOW else Color.WHITE
        // garis tetap: penanda tengah
        canvas.drawLine(cx - half * 1.6f, cy, cx - half * 1.3f, cy, paint)
        canvas.drawLine(cx + half * 1.3f, cy, cx + half * 1.6f, cy, paint)

        canvas.save()
        canvas.rotate(-angle, cx, cy)
        canvas.drawLine(cx - half, cy, cx + half, cy, paint)
        canvas.restore()
    }
}
