package com.pococam

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

/** Ikon vektor bergaya SF Symbols (garis tipis, ujung bulat), digambar di kanvas 24x24. */
class IconView(c: Context) : View(c) {
    enum class Icon { FLASH_OFF, FLASH_AUTO, FLASH_ON, TIMER, GEAR, FLIP }

    private var icon = Icon.GEAR
    private var tint = Color.WHITE
    private var badge: String? = null
    private val d = c.resources.displayMetrics.density

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.7f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); textSize = 9f
    }
    private val bolt = Path().apply {
        moveTo(13.5f, 2.5f); lineTo(5.5f, 13.5f); lineTo(11f, 13.5f); lineTo(10.5f, 21.5f)
        lineTo(18.5f, 10.5f); lineTo(13f, 10.5f); close()
    }

    fun show(icon: Icon, tint: Int = Color.WHITE, badge: String? = null) {
        this.icon = icon; this.tint = tint; this.badge = badge; invalidate()
    }

    override fun onDraw(c: Canvas) {
        stroke.color = tint; fill.color = tint; text.color = tint
        c.save()
        c.translate((width - 24 * d) / 2f, (height - 24 * d) / 2f)
        c.scale(d, d)
        when (icon) {
            Icon.FLASH_ON -> { c.drawPath(bolt, fill); c.drawPath(bolt, stroke) }
            Icon.FLASH_AUTO -> { c.drawPath(bolt, stroke); text.textSize = 8f; c.drawText("A", 19.5f, 21.5f, text) }
            Icon.FLASH_OFF -> { c.drawPath(bolt, stroke); c.drawLine(4f, 3.5f, 20f, 20.5f, stroke) }
            Icon.TIMER -> {
                c.drawCircle(12f, 13.5f, 8f, stroke)
                c.drawLine(9.5f, 2.5f, 14.5f, 2.5f, stroke)
                val b = badge
                if (b != null) { text.textSize = 9f; c.drawText(b, 12f, 16.7f, text) }
                else { c.drawLine(12f, 13.5f, 12f, 8.5f, stroke); c.drawLine(12f, 13.5f, 15.5f, 15.5f, stroke) }
            }
            Icon.GEAR -> {
                stroke.strokeWidth = 3f; stroke.strokeCap = Paint.Cap.BUTT
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
                    c.drawLine(12f + ca * 7.3f, 12f + sa * 7.3f, 12f + ca * 10.2f, 12f + sa * 10.2f, stroke)
                }
                stroke.strokeWidth = 1.7f; stroke.strokeCap = Paint.Cap.ROUND
                c.drawCircle(12f, 12f, 7.2f, stroke); c.drawCircle(12f, 12f, 2.8f, stroke)
            }
            Icon.FLIP -> { arc(c, 12f, 12f, 7.5f, 200f, 130f); arc(c, 12f, 12f, 7.5f, 20f, 130f) }
        }
        c.restore()
    }

    private fun arc(c: Canvas, cx: Float, cy: Float, r: Float, start: Float, sweep: Float) {
        c.drawArc(cx - r, cy - r, cx + r, cy + r, start, sweep, false, stroke)
        val e = Math.toRadians((start + sweep).toDouble())
        val px = cx + r * cos(e).toFloat(); val py = cy + r * sin(e).toFloat()
        val tx = -sin(e).toFloat(); val ty = cos(e).toFloat()
        for (deg in floatArrayOf(28f, -28f)) {
            val ra = Math.toRadians(deg.toDouble()); val ca = cos(ra).toFloat(); val sa = sin(ra).toFloat()
            val bx = tx * ca - ty * sa; val by = tx * sa + ty * ca
            c.drawLine(px, py, px - bx * 4.2f, py - by * 4.2f, stroke)
        }
    }
}

/** Histogram luminansi (64 bin) di pojok layar. */
class HistogramView(c: Context) : View(c) {
    private val d = c.resources.displayMetrics.density
    private val data = FloatArray(64)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#55000000") }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(210, 255, 255, 255) }

    fun setBins(src: IntArray) {
        var mx = 1
        for (i in 1 until src.size - 1) if (src[i] > mx) mx = src[i]
        for (i in src.indices) data[i] = sqrt(min(1f, src[i] / mx.toFloat()))
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 8 * d, 8 * d, bg)
        val pad = 6 * d
        val w = (width - 2 * pad) / data.size
        val h = height - 2 * pad
        for (i in data.indices) {
            val bh = max(1f, data[i] * h)
            c.drawRect(pad + i * w, height - pad - bh, pad + (i + 1) * w, height - pad, bar)
        }
    }
}

/** Indikator level: garis horizon (ponsel tegak) atau crosshair (ponsel mendatar), memakai akselerometer. */
class LevelView(c: Context) : View(c) {
    private val d = c.resources.displayMetrics.density
    private val yellow = Color.parseColor("#FFD60A")
    private val white = Color.argb(210, 255, 255, 255)
    private var ax = 0f; private var ay = 9.81f; private var az = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * d; strokeCap = Paint.Cap.ROUND
    }

    fun update(x: Float, y: Float, z: Float) {
        ax += (x - ax) * 0.2f; ay += (y - ay) * 0.2f; az += (z - az) * 0.2f
        invalidate()
    }

    private fun cross(c: Canvas, x: Float, y: Float, s: Float) {
        c.drawLine(x - s, y, x + s, y, p); c.drawLine(x, y - s, x, y + s, p)
    }

    override fun onDraw(c: Canvas) {
        val norm = sqrt(ax * ax + ay * ay + az * az).coerceAtLeast(0.1f)
        val cx = width / 2f; val cy = height / 2f
        val flatness = abs(az) / norm
        if (flatness > 0.93f) {
            val k = 10f * d; val lim = 70f * d
            val ox = (-ax * k).coerceIn(-lim, lim); val oy = (ay * k).coerceIn(-lim, lim)
            val aligned = hypot(ox, oy) < 5f * d
            p.color = if (aligned) yellow else white
            cross(c, cx, cy, 14f * d)
            cross(c, cx + ox, cy + oy, 14f * d)
        } else if (flatness < 0.4f && ay > 0f) {
            val roll = Math.toDegrees(atan2(ax, ay).toDouble()).toFloat()
            if (abs(roll) > 20f) return
            if (abs(roll) < 1f) {
                p.color = yellow
                c.drawLine(cx - 100f * d, cy, cx + 100f * d, cy, p)
            } else {
                p.color = white
                c.drawLine(cx - 110f * d, cy, cx - 84f * d, cy, p)
                c.drawLine(cx + 84f * d, cy, cx + 110f * d, cy, p)
                c.save(); c.rotate(roll, cx, cy)
                c.drawLine(cx - 62f * d, cy, cx + 62f * d, cy, p)
                c.restore()
            }
        }
    }
}
