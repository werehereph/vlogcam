package com.vlogcam.app

import android.graphics.*
import android.text.*
import org.json.JSONObject

/**
 * The text drawn on videos. Three layouts:
 *  "p" portrait: full-width box at the very top, handle line at the bottom.
 *  "w" landscape 16:9: question like a subtitle (box only as wide as the text) at the bottom centre, handle line right under it.
 *  "b" landscape video inside a tall 9:16 frame: white text on black above the video, handle line on black just below it.
 */
class OverlayArt(private val cfg: JSONObject, private val font: Typeface) {
    private fun color(key: String, def: Int) = try { Color.parseColor(cfg.optString(key)) } catch (e: Exception) { def }
    private fun layout(t: String, size: Float, c: Int, width: Int, shadow: Boolean): StaticLayout {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = c; textSize = size; typeface = font }
        if (shadow) p.setShadowLayer(size * 0.25f, 0f, 2f, Color.BLACK)
        return StaticLayout.Builder.obtain(t, 0, t.length, p, width).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
    }
    /** Handle text size: 100% is the default (smaller than before), Settings can make it 50% to 200%. */
    private fun footerPx(unit: Int): Float = unit * 0.026f * cfg.optInt("footerSize", 100).coerceIn(40, 250) / 100f

    fun frame(w: Int, h: Int, text: String, showFooter: Boolean = true, mode: String = "p", srcAspect: Float = 16f / 9f): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val unit = minOf(w, h)
        val footer = cfg.optString("footer").trim()
        val hasFooter = showFooter && footer.isNotEmpty()
        val bg = color("bgColor", Color.BLACK)
        val a = cfg.optInt("bgOpacity", 40).coerceIn(0, 100) * 255 / 100
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(a, Color.red(bg), Color.green(bg), Color.blue(bg)) }
        when (mode) {
            "w" -> {
                var bottom = h * 0.94f
                if (hasFooter) {
                    val f = layout(footer, footerPx(unit), Color.WHITE, (w * 0.9f).toInt(), true)
                    val top = bottom - f.height
                    c.save(); c.translate(w * 0.05f, top); f.draw(c); c.restore()
                    bottom = top - unit * 0.012f
                }
                if (text.isNotEmpty()) {
                    val inner = (w * 0.7f).toInt()
                    val pad = unit * 0.022f
                    val l = layout(text, unit * 0.05f, color("textColor", Color.WHITE), inner, a == 0)
                    var tw = 0f
                    for (i in 0 until l.lineCount) tw = maxOf(tw, l.getLineWidth(i))
                    val boxW = tw + pad * 2
                    val boxH = l.height + pad
                    val left = (w - boxW) / 2f
                    val top = bottom - boxH
                    c.drawRoundRect(RectF(left, top, left + boxW, top + boxH), pad * 0.6f, pad * 0.6f, boxPaint)
                    c.save(); c.translate((w - inner) / 2f, top + pad / 2f); l.draw(c); c.restore()
                }
            }
            "b" -> {
                val inner = (w * 0.9f).toInt()
                val vh = w / srcAspect
                val vTop = (h - vh) / 2f
                val gap = unit * 0.03f
                if (text.isNotEmpty()) {
                    val l = layout(text, w * 0.052f, Color.WHITE, inner, false)
                    c.save(); c.translate((w - inner) / 2f, maxOf(vTop - gap - l.height, 0f)); l.draw(c); c.restore()
                }
                if (hasFooter) {
                    val f = layout(footer, footerPx(unit), Color.WHITE, inner, false)
                    c.save(); c.translate((w - inner) / 2f, vTop + vh + gap); f.draw(c); c.restore()
                }
            }
            else -> {
                val inner = (w * 0.9f).toInt()
                if (text.isNotEmpty()) {
                    val l = layout(text, w * 0.052f, color("textColor", Color.WHITE), inner, a == 0)
                    // one and a half blank lines above the text, so app menus do not cover it
                    val skip = if (h > w) 1.5f * l.height / l.lineCount else 0f
                    // full width strip, always at least two lines tall; one line sits in the middle
                    val lineH = l.height.toFloat() / l.lineCount
                    val boxH = maxOf(l.height.toFloat(), lineH * 2f) + w * 0.03f
                    c.drawRect(0f, skip, w.toFloat(), skip + boxH, boxPaint)
                    c.save(); c.translate(w * 0.05f, skip + (boxH - l.height) / 2f); l.draw(c); c.restore()
                }
                if (hasFooter) {
                    val l = layout(footer, footerPx(w), Color.WHITE, inner, true)
                    c.translate(w * 0.05f, h * 0.96f - l.height); l.draw(c)
                }
            }
        }
        return bmp
    }
}

