package com.vlogcam.app

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.*

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.font(bold: Boolean = false): Typeface = Typeface.createFromAsset(assets, "fonts/Poppins-${if (bold) "Bold" else "SemiBold"}.ttf")
fun Context.label(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
    text = s; textSize = size; setTextColor(color); typeface = font(bold); setPadding(0, dp(8), 0, dp(6))
}
fun Context.pill(s: String, fill: Int, ink: Int, click: () -> Unit) = Button(this).apply {
    text = s; isAllCaps = false; typeface = font(); textSize = 13f; setTextColor(ink); stateListAnimator = null
    background = GradientDrawable().apply { setColor(fill); cornerRadius = dp(14).toFloat() }
    minWidth = 0; minimumWidth = 0; setPadding(dp(14), 0, dp(14), 0); setOnClickListener { click() }
}
