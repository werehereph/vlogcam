package com.vlogcam.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity

val Context.dark get() = getSharedPreferences("vlog", Context.MODE_PRIVATE).getInt("theme", 0) == 1

/** Base of every page: follows the Light or Dark choice (Light unless changed). */
abstract class Screen : ComponentActivity() {
    private var shownDark = false
    override fun attachBaseContext(base: Context) {
        shownDark = base.dark
        val c = Configuration(base.resources.configuration)
        c.uiMode = (c.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or (if (shownDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        super.attachBaseContext(base.createConfigurationContext(c))
    }
    override fun onResume() { super.onResume(); if (shownDark != dark) recreate() }

    /** A scrolling page with a title, one line of help and the floating Back button. */
    fun page(title: String, help: String, back: Boolean = true, build: LinearLayout.() -> Unit) {
        val ink = getColor(R.color.ink)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(100))
            addView(label(title, 28f, ink, true)); addView(label(help, 14f, ink))
            build()
        }
        setContentView(ScrollView(this).apply { addView(col) })
        if (back) floatBack()
    }
}

fun LinearLayout.put(v: android.view.View, top: Int = 10) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(top) })
fun LinearLayout.heading(s: String) = put(context.label(s, 18f, context.getColor(R.color.ink), true), 24)

/** A text box that remembers what was typed. */
fun Context.field(key: String, tip: String, lines: Int = 1) = EditText(this).apply {
    val ink = getColor(R.color.ink)
    val prefs = getSharedPreferences("vlog", Context.MODE_PRIVATE)
    hint = tip; minLines = lines; textSize = 15f; typeface = font(); setTextColor(ink); setHintTextColor((ink and 0xFFFFFF) or 0x80000000.toInt())
    gravity = Gravity.TOP; setPadding(dp(14), dp(12), dp(14), dp(12))
    background = GradientDrawable().apply { setColor(getColor(R.color.card)); cornerRadius = dp(12).toFloat() }
    setText(prefs.getString(key, ""))
    addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(s: android.text.Editable) { prefs.edit().putString(key, s.toString()).apply() }
        override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
    })
}

fun Activity.floatBack(top: Boolean = false) {
    val b = TextView(this).apply {
        text = "\u2039  Back"; textSize = 15f; typeface = font(); gravity = Gravity.CENTER
        setTextColor(android.graphics.Color.WHITE); setPadding(dp(20), 0, dp(22), 0); elevation = dp(8).toFloat()
        background = GradientDrawable().apply { setColor(0xE6202224.toInt()); cornerRadius = dp(28).toFloat() }
        setOnClickListener { (this@floatBack as ComponentActivity).onBackPressedDispatcher.onBackPressed() }
    }
    addContentView(b, FrameLayout.LayoutParams(-2, dp(48), Gravity.START or (if (top) Gravity.TOP else Gravity.BOTTOM)).apply {
        setMargins(dp(16), dp(36), dp(16), dp(24))
    })
}
