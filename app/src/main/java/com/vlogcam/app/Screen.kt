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
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(52), dp(20), dp(32))
            addView(label(title, 28f, getColor(R.color.accent), true)); addView(label(help, 14f, ink))
            build()
        }
        setContentView(ScrollView(this).apply { addView(col) })
        if (back) floatBack()
    }
}

fun LinearLayout.put(v: android.view.View, top: Int = 10) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(top) })
fun LinearLayout.heading(s: String) = put(context.label(s, 18f, context.getColor(R.color.accent), true), 24)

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

fun Activity.floatBack() {
    val b = TextView(this).apply {
        text = "\u2039  Back"; textSize = 12f; typeface = font(); gravity = Gravity.CENTER
        setTextColor(android.graphics.Color.WHITE); setPadding(dp(12), 0, dp(14), 0); elevation = dp(8).toFloat()
        background = GradientDrawable().apply { setColor(0xE60F766E.toInt()); cornerRadius = dp(16).toFloat() }
        setOnClickListener { (this@floatBack as ComponentActivity).onBackPressedDispatcher.onBackPressed() }
    }
    addContentView(b, FrameLayout.LayoutParams(-2, dp(32), Gravity.END or Gravity.TOP).apply {
        setMargins(0, dp(10), dp(12), 0)
    })
}

/** A text box with an X at its top right to empty it, and a list of past entries if given. */
fun EditText.clearable(past: (() -> List<String>)? = null): FrameLayout {
    val edit = this
    val box = FrameLayout(context)
    setPadding(context.dp(14), context.dp(12), context.dp(if (past == null) 48 else 90), context.dp(12))
    box.addView(edit, FrameLayout.LayoutParams(-1, -2))
    fun icon(sign: String, help: String, right: Int, tap: () -> Unit) = box.addView(TextView(context).apply {
        text = sign; textSize = 16f; gravity = Gravity.CENTER; contentDescription = help
        setTextColor(context.getColor(R.color.ink)); setOnClickListener { tap() }
    }, FrameLayout.LayoutParams(context.dp(42), context.dp(46), Gravity.TOP or Gravity.END).apply { marginEnd = context.dp(right) })
    icon("\u2715", "Delete text", 0) { edit.setText(""); edit.requestFocus() }
    if (past != null) icon("\u25BE", "Past handles", 42) {
        val list = past()
        if (list.isEmpty()) Toast.makeText(context, "No past handles yet", Toast.LENGTH_SHORT).show()
        else PopupMenu(context, box).apply {
            list.forEach { menu.add(it) }
            setOnMenuItemClickListener { edit.setText(it.title); true }
        }.show()
    }
    return box
}
