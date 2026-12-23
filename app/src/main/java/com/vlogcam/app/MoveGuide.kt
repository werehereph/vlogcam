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
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255); style = Paint.Style.STROKE; strokeWidth = 4 * d; strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val m = move ?: return
        val cx = width / 2f
        val cy = height / 2f
        val s = minOf(width, height).toFloat()
        val phase = (SystemClock.uptimeMillis() % 2200) / 2200f
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) = canvas.drawLine(x1, y1, x2, y2, paint)
        fun corners(half: Float) {
            val a = s * 0.07f
            for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
                val x = cx + sx * half
                val y = cy + sy * half
                line(x, y, x - sx * a, y); line(x, y, x, y - sy * a)
            }
        }
        when (m) {
            Move.PAN, Move.PAN_BACK -> {
                val dir = if (m == Move.PAN) 1 else -1
                val y = height * 0.82f
                val x = width * (0.5f + dir * (0.6f * phase - 0.3f))
                line(width * 0.2f, y, width * 0.8f, y)
                line(x, y, x - dir * 14 * d, y - 10 * d); line(x, y, x - dir * 14 * d, y + 10 * d)
            }
            Move.TILT, Move.TILT_UP -> {
                val dir = if (m == Move.TILT) 1 else -1
                val x = width * 0.88f
                val y = height * (0.5f + dir * (0.6f * phase - 0.3f))
                line(x, height * 0.2f, x, height * 0.8f)
                line(x, y, x - 10 * d, y - dir * 14 * d); line(x, y, x + 10 * d, y - dir * 14 * d)
            }
            Move.CLOSER -> corners(s * (0.4f - 0.18f * phase))
            Move.WIDE -> corners(s * 0.42f)
            Move.HOLD -> { line(cx - 14 * d, cy, cx + 14 * d, cy); line(cx, cy - 14 * d, cx, cy + 14 * d); canvas.drawCircle(cx, cy, 30 * d, paint) }
        }
        if (m != Move.WIDE && m != Move.HOLD) postInvalidateDelayed(33)
    }
}

enum class Move(val label: String) {
    WIDE("Capture a wide view"), PAN("Slowly pan left to right"), PAN_BACK("Slowly pan right to left"),
    TILT("Tilt from top to bottom"), TILT_UP("Tilt from bottom to top"),
    CLOSER("Move closer to the subject"), HOLD("Hold the camera still")
}
