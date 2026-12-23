package com.vlogcam.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.text.*

val inks = listOf("White" to Color.WHITE, "Black" to Color.BLACK, "Sand" to 0xFFE8DCC4.toInt(), "Grey" to 0xFFB8B8B8.toInt())

/** Title bar at the top and "Follow @handle" at the bottom, on a see-through picture. The camera screen leaves the bottom line out. */
fun Context.overlay(p: SharedPreferences, w: Int, h: Int, words: String? = null, footer: Boolean = true): Bitmap {
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(bmp); val unit = minOf(w, h)
    fun text(s: String, size: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).let {
        it.textSize = size; it.color = color; it.typeface = font(); it.setShadowLayer(size * .15f, 0f, 2f, 0x66000000)
        StaticLayout.Builder.obtain(s, 0, s.length, it, (w * .9f).toInt()).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
    }
    fun draw(l: StaticLayout, y: Float) { c.save(); c.translate(w * .05f, y); l.draw(c); c.restore() }
    val title = (words ?: p.getString("title", "")!!).trim()
    if (title.isNotEmpty()) {
        val l = text(title, unit * .048f, inks[p.getInt("ink", 0)].second)
        val bar = inks[p.getInt("bar", 1)].second
        val top = h * .05f; val pad = unit * .025f
        c.drawRect(0f, top, w.toFloat(), top + l.height + pad * 2, Paint().apply { color = (bar and 0xFFFFFF) or (p.getInt("opacity", 40) * 255 / 100 shl 24) })
        draw(l, top + pad)
    }
    val handle = p.getString("handle", "")!!.trim()
    if (footer && handle.isNotEmpty()) text(if (handle.startsWith("@")) "Follow $handle" else handle, unit * .028f, Color.WHITE).let { draw(it, h * .95f - it.height) }
    val file = java.io.File(filesDir, "logo.png")
    val logo = if (file.exists()) BitmapFactory.decodeFile(file.path) else null
    if (logo != null) {
        val size = unit * .18f; val scale = size / maxOf(logo.width, logo.height)
        val lw = logo.width * scale; val lh = logo.height * scale; val at = p.getInt("logoAt", 1); val m = unit * .04f
        val x = if (at % 2 == 0) m else w - m - lw
        val y = if (at < 2) h * .17f else h * .89f - lh
        c.drawBitmap(logo, null, RectF(x, y, x + lw, y + lh), Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = p.getInt("logoOpacity", 90) * 255 / 100 })
    }
    return bmp
}
