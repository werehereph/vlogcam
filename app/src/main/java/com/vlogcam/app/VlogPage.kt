package com.vlogcam.app

import android.content.Intent
import android.os.Bundle
import android.widget.*

val templates = linkedMapOf(
    "Daily life" to "Say hello|hold\nWhere you are|pan\nToday's plan|hold\nA small detail|closer\nBest moment|wide\nWrap up|hold",
    "Travel" to "Where you are|wide\nLandmark or sign|tilt\nThe scenery|pan\nA local detail|closer\nYour reaction|hold\nLast look|wide",
    "Food" to "The place|wide\nThe sign|tilt\nThe table|pan\nClose-up of the food|closer\nFirst bite|hold\nVerdict|hold",
    "Tutorial" to "What you will make|hold\nWhat you need|pan\nThe key step|closer\nThe result|tilt\nGoodbye|hold",
    "Park" to "The park entrance|wide\nTrees and paths|pan\nFlowers or a detail|closer\nSomething tall|tilt\nPeople having fun|hold\nLast look|wide",
    "Restaurant" to "Outside the place|wide\nThe sign or name|tilt\nInside the room|pan\nYour food|closer\nFirst bite|hold\nYour verdict|hold",
    "Hotel" to "Hotel from outside|wide\nThe lobby|pan\nOpening your door|hold\nThe whole room|pan\nBathroom details|closer\nView from the window|wide",
    "House tour" to "Front of the house|wide\nFront door|closer\nLiving room|pan\nKitchen|pan\nBedroom|pan\nFavorite corner|closer\nSay goodbye|hold",
    "Beach" to "First view of the sea|wide\nWaves|hold\nAlong the shore|pan\nSand or shells|closer\nYou enjoying it|hold\nSunset or goodbye|wide",
    "Shopping" to "The store or market|wide\nAisles and stalls|pan\nSomething you like|closer\nTrying it on|hold\nWhat you bought|closer",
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
        page("Highlight Cam", "Follow the steps, then tap Start filming.") {
            fun choose(key: String, title: String, names: List<String>, def: Int = 0) =
                put(drop(title, names, prefs.getInt(key, def)) { prefs.edit().putInt(key, it).apply() })
            heading("1. Pick what you are filming")
            put(drop("Theme or your own guide", all, all.indexOf(name())) { if (all[it] != name()) { prefs.edit().putString("name", all[it]).apply(); build() } })
            put(pill("Make or change a shot list", card, ink) { startActivity(Intent(context, ShotStudioActivity::class.java).putExtra("name", name())) })
            heading("2. Add words")
            put(field("title", "Text shown on the video").clearable())
            put(field("script-" + name(), "Script to read while filming", 3).clearable())
            heading("3. Choose the video")
            choose("layout", "Shape", formats)
            choose("length", "Video length", listOf("No limit", "15 s", "30 s", "1 min", "3 min"))
            choose("countdown", "Countdown before each shot", listOf("Off", "3 s", "5 s", "10 s"), 1)
            choose("beauty", "Beauty", listOf("Off", "Light", "Medium", "Strong"))
            put(pill("Start filming", getColor(R.color.accent), getColor(R.color.on)) { film() }, 24)
        }
    }

    // a new theme or a saved shot list shows its own script
    override fun onResume() {
        super.onResume()
        if (made != name() + (templates.keys.toList() + prefs.getStringSet("mine", emptySet())!!.sorted())) build()
    }

    private fun film() {
        val n = name()
        val wide = prefs.getInt("layout", 0) > 0
        val shots = prefs.getString("guide-$n", templates[n]).orEmpty()
        val script = prefs.getString("script-$n", "")
        if (shots.isBlank()) {   // free filming
            prefs.edit().putBoolean("open", false).apply()
            startActivity(Intent(this, if (wide) WideFreeCameraActivity::class.java else FreeCameraActivity::class.java).putExtra("script", script))
        } else startActivity(Intent(this, if (wide) WideCameraActivity::class.java else CameraActivity::class.java)
            .putExtra("name", n).putExtra("shots", shots).putExtra("script", script))
    }
}
