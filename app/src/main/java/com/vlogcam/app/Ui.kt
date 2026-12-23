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
    background = GradientDrawable().apply { setColor(fill); cornerRadius = dp(14).toFloat(); if (fill == getColor(R.color.card)) setStroke(dp(1), (getColor(R.color.accent) and 0xFFFFFF) or 0x55000000) }
    minWidth = 0; minimumWidth = 0; setPadding(dp(14), 0, dp(14), 0); setOnClickListener { click() }
}

/** A labelled dropdown. Pick from the list; nothing cycles on tap. */
fun Context.drop(title: String, names: List<String>, at: Int, ink: Int = getColor(R.color.ink), card: Int = getColor(R.color.card), pick: (Int) -> Unit) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    addView(label(title, 12f, ink).apply { setPadding(dp(2), 0, 0, dp(4)) })
    val spin = Spinner(context)
    spin.adapter = object : ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, names) {
        override fun getView(p: Int, v: android.view.View?, g: android.view.ViewGroup) = (super.getView(p, v, g) as TextView).apply {
            setTextColor(ink); typeface = font(); textSize = 14f
        }
    }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
    spin.setSelection(at.coerceIn(0, maxOf(names.size - 1, 0)))
    spin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(a: AdapterView<*>?, v: android.view.View?, p: Int, id: Long) = pick(p)
        override fun onNothingSelected(a: AdapterView<*>?) {}
    }
    addView(LinearLayout(context).apply {
        gravity = android.view.Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply { setColor(card); cornerRadius = dp(12).toFloat() }
        addView(spin, LinearLayout.LayoutParams(0, dp(48), 1f))
    }, LinearLayout.LayoutParams(-1, -2))
    (spin.layoutParams as LinearLayout.LayoutParams).marginStart = dp(4)
}
