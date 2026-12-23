package com.vlogcam.app

import android.content.Intent
import android.os.Bundle
import android.widget.*

val templates = linkedMapOf(
    "Daily life" to "Say hello|hold\nWhere you are|pan\nToday's plan|hold\nA small detail|closer\nBest moment|wide\nWrap up|hold",
    "Travel" to "Where you are|wide\nLandmark or sign|tilt\nThe scenery|pan\nA local detail|closer\nYour reaction|hold\nLast look|wide",
    "Food" to "The place|wide\nThe sign|tilt\nThe table|pan\nClose-up of the food|closer\nFirst bite|hold\nVerdict|hold",
    "Tutorial" to "What you will make|hold\nWhat you need|pan\nThe key step|closer\nThe result|tilt\nGoodbye|hold",
    "Free" to "")

class VlogPage : Screen() {
    private val formats = listOf("Upright 9:16", "Wide 16:9", "Sideways in 9:16")
    private val prefs by lazy { getSharedPreferences("vlog", MODE_PRIVATE) }
    private var made = ""

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        build()
        if (state == null && prefs.getBoolean("open", false)) film()   // back to the unfinished vlog
    }

    private fun name() = prefs.getString("name", "Daily life")!!

    private fun build() {
        val ink = getColor(R.color.ink); val card = getColor(R.color.card); val bg = getColor(R.color.bg)
        val all = templates.keys.toList() + prefs.getStringSet("mine", emptySet())!!.sorted()
        made = name() + all
        page("Vlog Cam", "Follow the steps, then tap Start filming.") {
            fun choose(key: String, title: String, names: List<String>, def: Int = 0) =
                put(drop(title, names, prefs.getInt(key, def)) { prefs.edit().putInt(key, it).apply() })
            heading("1. Pick what you are filming")
            put(drop("Theme or your own guide", all, all.indexOf(name())) { if (all[it] != name()) { prefs.edit().putString("name", all[it]).apply(); build() } })
            put(pill("Make or change a shot list", card, ink) { startActivity(Intent(context, ShotStudioActivity::class.java).putExtra("name", name())) })
            heading("2. Add words (optional)")
            put(field("title", "Text shown on the video"))
            put(field("script-" + name(), "Script to read while filming", 3))
            heading("3. Choose the video")
            choose("layout", "Shape", formats)
            choose("length", "Video length", listOf("No limit", "15 s", "30 s", "1 min", "3 min"))
            choose("countdown", "Countdown before each shot", listOf("Off", "3 s", "5 s", "10 s"), 1)
            choose("beauty", "Beauty", listOf("Off", "Light", "Medium", "Strong"))
            put(pill("Start filming", ink, bg) { film() }, 24)
        }
    }

    // a new theme or a saved shot list shows its own script
    override fun onResume() {
        super.onResume()
        if (made != name() + (templates.keys.toList() + prefs.getStringSet("mine", emptySet())!!.sorted())) build()
    }

    private fun film() {
        val n = name()
        startActivity(Intent(this, if (prefs.getInt("layout", 0) > 0) WideCameraActivity::class.java else CameraActivity::class.java)
            .putExtra("name", n).putExtra("shots", prefs.getString("guide-$n", templates[n])).putExtra("script", prefs.getString("script-$n", "")))
    }
}
