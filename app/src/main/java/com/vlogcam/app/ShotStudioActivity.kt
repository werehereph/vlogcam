package com.vlogcam.app

import android.content.Intent
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity

val shotTypes = listOf("Wide shot", "Medium shot", "Close-up", "Detail", "Selfie")
val shotSeconds = listOf(0, 3, 5, 10, 15, 30, 60)

/** Build your own guide. Each shot is saved as one line: description|MOVE|shot type|seconds */
class ShotStudioActivity : ComponentActivity() {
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
                fun pick(items: List<String>, at: Int) = Spinner(this).apply {
                    adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, items); setSelection(at.coerceAtLeast(0))
                }
                val row = Row(
                    pick(shotTypes, shotTypes.indexOf(p.getOrElse(2) { "" })),
                    pick(Move.values().map { it.label }, Move.values().indexOfFirst { it.name.equals(p.getOrElse(1) { "" }, true) }),
                    pick(shotSeconds.map { if (it == 0) "Auto time" else "$it seconds" }, shotSeconds.indexOf(p.getOrElse(3) { "0" }.toIntOrNull() ?: 0)),
                    EditText(this).apply { hint = "Describe what to film or say"; typeface = font(); setText(p[0]) })
                rows += row
                list.addView(label("Shot ${i + 1}", 16f, ink, true))
                listOf(row.type, row.move, row.time, row.text).forEach { list.addView(it, -1, dp(52)) }
                list.addView(LinearLayout(this).apply {
                    addView(pill("Move up", card, ink) { if (i > 0) show(lines().toMutableList().also { l -> l.add(i - 1, l.removeAt(i)) }) })
                    addView(pill("Remove", card, ink) { show(lines().toMutableList().also { l -> l.removeAt(i) }) })
                })
            }
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(24))
            addView(label("Shot Studio", 26f, ink, true)); addView(name); addView(list)
            addView(pill("Add shot", card, ink) { show(lines() + "|HOLD|Wide shot|0") }, -1, dp(48))
            addView(pill("Save and use", ink, bg) {
                val n = name.text.toString().replace('/', ' ').trim().let { if (it.isEmpty() || it in templates) "My guide $it".trim() else it }
                if (rows.isEmpty()) Toast.makeText(context, "Add a shot first", Toast.LENGTH_SHORT).show()
                else {
                    prefs.edit().putStringSet("mine", mine + n).putString("guide-$n", lines().joinToString("\n")).apply()
                    setResult(RESULT_OK, Intent().putExtra("name", n)); finish()
                }
            }, -1, dp(56))
            if (from in mine) addView(pill("Delete this guide", bg, ink) {
                android.app.AlertDialog.Builder(context).setMessage("Delete $from?").setNegativeButton("Keep", null)
                    .setPositiveButton("Delete") { _, _ ->
                        prefs.edit().putStringSet("mine", mine - from).remove("guide-$from").apply()
                        setResult(RESULT_OK, Intent().putExtra("name", "Daily life")); finish()
                    }.show()
            }, -1, dp(48))
        }
        setContentView(ScrollView(this).apply { addView(page) })
        show((prefs.getString("guide-$from", templates[from]).orEmpty()).lines().filter { it.isNotBlank() })
    }
}
