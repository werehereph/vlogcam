package com.vlogcam.app

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View

/** Thin see-through marks over the preview that show how to move the camera. Never part of the video. */
class MoveGuide(context: Context) : View(context) {
    var move: Move? = null
        set(value) { field = value; invalidate() }
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val type = context.font()

    private fun stroke(width: Float, alpha: Int) = paint.apply {
        style = Paint.Style.STROKE; strokeWidth = width * d; color = Color.argb(alpha, 255, 255, 255)
        setShadowLayer(3 * d, 0f, d, 0x80000000.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val m = move ?: return
        val cx = width / 2f; val cy = height / 2f
        val s = minOf(width, height).toFloat()
        val t = (SystemClock.uptimeMillis() % 1800) / 1800f

        // framing brackets; they close in for "move closer"
        val half = s * if (m == Move.CLOSER) 0.42f - 0.14f * (t * t * (3 - 2 * t)) else 0.42f
        val a = s * 0.06f
        stroke(2f, 220)
        for (x in intArrayOf(-1, 1)) for (y in intArrayOf(-1, 1)) {
            val px = cx + x * half; val py = cy + y * half
            canvas.drawPath(Path().apply { moveTo(px - x * a, py); lineTo(px, py); lineTo(px, py - y * a) }, paint)
        }
        // small centre mark
        stroke(1.5f, 170)
        canvas.drawCircle(cx, cy, 5 * d, paint)
        if (m == Move.HOLD) canvas.drawCircle(cx, cy, 22 * d, stroke(1f, 110))

        // three chevrons that light up one after another in the direction to move
        val dx = when (m) { Move.PAN -> 1f; Move.PAN_BACK -> -1f; else -> 0f }
        val dy = when (m) { Move.TILT -> 1f; Move.TILT_UP -> -1f; else -> 0f }
        if (dx != 0f || dy != 0f) for (i in 0..2) {
            val lit = 1f - minOf(1f, Math.abs(t * 3 - i))
            stroke(3f, (80 + 175 * lit).toInt())
            val step = (i - 1) * 22 * d
            val x = cx + dx * step; val y = cy + s * 0.28f + dy * step
            val n = 9 * d
            canvas.drawPath(Path().apply {
                moveTo(x - dx * n - dy * n, y - dy * n - dx * n); lineTo(x, y); lineTo(x - dx * n + dy * n, y - dy * n + dx * n)
            }, paint)
        }

        // caption chip
        paint.style = Paint.Style.FILL; paint.clearShadowLayer()
        paint.typeface = type; paint.textSize = 13 * d; paint.textAlign = Paint.Align.CENTER
        val w = paint.measureText(m.label) / 2 + 16 * d
        val top = maxOf(cy - half - 40 * d, 4 * d)
        paint.color = 0x99000000.toInt()
        canvas.drawRoundRect(cx - w, top, cx + w, top + 30 * d, 15 * d, 15 * d, paint)
        paint.color = Color.WHITE
        canvas.drawText(m.label, cx, top + 20 * d, paint)
        if (m != Move.WIDE && m != Move.HOLD) postInvalidateDelayed(33)
    }
}

enum class Move(val label: String) {
    WIDE("Capture a wide view"), PAN("Slowly pan left to right"), PAN_BACK("Slowly pan right to left"),
    TILT("Tilt from top to bottom"), TILT_UP("Tilt from bottom to top"),
    CLOSER("Move closer to the subject"), HOLD("Hold the camera still")
}
