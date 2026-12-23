package com.vlogcam.app

import android.content.Intent
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity

val shotTypes = listOf("Wide shot", "Medium shot", "Close-up", "Detail", "Selfie")
val shotSeconds = listOf(0, 3, 5, 10, 15, 30, 60)

/** Build your own guide. Each shot is saved as one line: description|MOVE|shot type|seconds */
class ShotStudioActivity : Screen() {
    private class Row(val type: Spinner, val move: Spinner, val time: Spinner, val text: EditText)
    private val rows = mutableListOf<Row>()
    private lateinit var list: LinearLayout

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val prefs = getSharedPreferences("vlog", MODE_PRIVATE)
        val ink = getColor(R.color.ink); val card = getColor(R.color.card); val bg = getColor(R.color.bg)
        val from = intent.getStringExtra("name").orEmpty()
        val mine = prefs.getStringSet("mine", emptySet())!!
        val name = EditText(this).apply { hint = "Name your guide"; typeface = font(); setText(if (from in mine) from else "My $from"); isSingleLine = true }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun lines() = rows.map {
            "${it.text.text.toString().replace('|', ' ').replace('\n', ' ')}|${Move.values()[it.move.selectedItemPosition].name}|${shotTypes[it.type.selectedItemPosition]}|${shotSeconds[it.time.selectedItemPosition]}"
        }
        fun show(all: List<String>) {
            list.removeAllViews(); rows.clear()
            all.forEachIndexed { i, line ->
                val p = line.split('|')
                val moves = Move.values()
                lateinit var type: Spinner; lateinit var way: Spinner; lateinit var time: Spinner
                fun pick(title: String, items: List<String>, at: Int, got: (Spinner) -> Unit) = drop(title, items, at.coerceAtLeast(0), ink, bg) {}.also {
                    got((it.getChildAt(1) as LinearLayout).getChildAt(0) as Spinner)
                }
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14))
                    background = android.graphics.drawable.GradientDrawable().apply { setColor(card); cornerRadius = dp(18).toFloat() }
                }
                fun put(v: android.view.View) = box.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
                box.addView(label("Shot ${i + 1}", 16f, ink, true))
                put(pick("Shot type", shotTypes, shotTypes.indexOf(p.getOrElse(2) { "" })) { type = it })
                put(pick("Camera move", moves.map { it.label }, moves.indexOfFirst { it.name.equals(p.getOrElse(1) { "" }, true) }) { way = it })
                put(pick("Length", shotSeconds.map { if (it == 0) "Auto time" else "$it seconds" }, shotSeconds.indexOf(p.getOrElse(3) { "0" }.toIntOrNull() ?: 0)) { time = it })
                val text = EditText(this).apply { hint = "Describe what to film or say"; typeface = font(); textSize = 15f; setText(p[0]) }
                put(text.clearable())
                rows += Row(type, way, time, text)
                list.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
                put(LinearLayout(this).apply {
                    addView(pill("Move up", card, ink) { if (i > 0) show(lines().toMutableList().also { l -> l.add(i - 1, l.removeAt(i)) }) }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) })
                    addView(pill("Remove", bg, ink) { show(lines().toMutableList().also { l -> l.removeAt(i) }) }, LinearLayout.LayoutParams(0, dp(44), 1f))
                })
            }
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(52), dp(20), dp(32))
            addView(label("Shot Studio", 26f, ink, true)); addView(name.clearable()); addView(list)
            addView(pill("Add shot", card, ink) { show(lines() + "|HOLD|Wide shot|0") }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(20); bottomMargin = dp(10) })
            addView(pill("Save and use", getColor(R.color.accent), getColor(R.color.on)) {
                val n = name.text.toString().replace('/', ' ').trim().let { if (it.isEmpty() || it in templates) "My guide $it".trim() else it }
                if (rows.isEmpty()) Toast.makeText(context, "Add a shot first", Toast.LENGTH_SHORT).show()
                else {
                    prefs.edit().putStringSet("mine", mine + n).putString("name", n).putString("guide-$n", lines().joinToString("\n")).apply()
                    setResult(RESULT_OK, Intent().putExtra("name", n)); finish()
                }
            }, -1, dp(56))
            if (from in mine) addView(pill("Delete this guide", bg, ink) {
                android.app.AlertDialog.Builder(context).setMessage("Delete $from?").setNegativeButton("Keep", null)
                    .setPositiveButton("Delete") { _, _ ->
                        prefs.edit().putStringSet("mine", mine - from).remove("guide-$from").putString("name", "Daily life").apply()
                        setResult(RESULT_OK, Intent().putExtra("name", "Daily life")); finish()
                    }.show()
            }, -1, dp(48))
        }
        setContentView(ScrollView(this).apply { addView(page) })
        floatBack()
        show((prefs.getString("guide-$from", templates[from]).orEmpty()).lines().filter { it.isNotBlank() })
    }
}
