package com.vlogcam.app

import android.content.Intent
import android.os.Bundle
import android.widget.*

class MainActivity : Screen() {
    private val prefs by lazy { getSharedPreferences("vlog", MODE_PRIVATE) }
    private fun past() = prefs.getString("handles", "")!!.lines().filter { it.isNotBlank() }

    // keeps the last five handles for the dropdown
    private fun remember() {
        val now = prefs.getString("handle", "")!!.trim()
        if (now.isNotEmpty()) prefs.edit().putString("handles", (listOf(now) + past()).distinct().take(5).joinToString("\n")).apply()
    }

    override fun onPause() { super.onPause(); remember() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val ink = getColor(R.color.ink); val card = getColor(R.color.card)
        page("Vlog Cam Studio", "What would you like to do?", back = false) {
            // Vlog Cam: type the words if you like, then go straight to the camera
            heading("Vlog Cam")
            put(field("vlog-title", "Text shown on the video").clearable(), 0)
            put(pill("\u25CF  Record", getColor(R.color.accent), getColor(R.color.on)) {
                startActivity(Session.camera(context).putExtra("quick", true))
            }.apply { textSize = 17f; minHeight = dp(64) })
            heading("Your handle")
            remember()
            put(field("handle", "@yourname").apply { isSingleLine = true }.clearable { past() }, 0)
            heading("Start here")
            fun menu(title: String, help: String, to: Class<*>, key: String = "") = put(pill("$title\n$help", card, ink) {
                startActivity(Intent(context, to).putExtra("page", key).putExtra("name", getSharedPreferences("vlog", MODE_PRIVATE).getString("name", "Daily life")))
            }.apply { gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL; textSize = 15f; setPadding(dp(16), dp(10), dp(16), dp(10)); minHeight = dp(72)
                text = android.text.SpannableString("$title\n$help").apply {
                    setSpan(android.text.style.TypefaceSpan(font(true)), 0, title.length, 0)
                    setSpan(android.text.style.AbsoluteSizeSpan(17, true), 0, title.length, 0)
                    setSpan(android.text.style.AbsoluteSizeSpan(13, true), title.length, length, 0)
                    setSpan(android.text.style.TypefaceSpan(android.graphics.Typeface.DEFAULT), title.length, length, 0)
                }
            })
            heading("My videos")
            put(pill("Unprocessed clips", card, ink) { startActivity(Intent(context, ClipsActivity::class.java)) })
            put(pill("Finished videos", card, ink) { startActivity(Intent(context, ClipsActivity::class.java).putExtra("done", true)) })
            heading("More")
            menu("Highlight Cam", "Film a video step by step, with a guide", VlogPage::class.java)
            menu("Edit one video", "Add your words to a video", EditActivity::class.java, "one")
            menu("Edit multiple clips", "Join 4 to 10 videos", EditActivity::class.java, "many")
            menu("Reaction video", "Record yourself watching a video", EditActivity::class.java, "react")
            menu("Shot Studio", "Make your own shot list", ShotStudioActivity::class.java)
            menu("Settings", "Look, camera, text and logo", SettingsActivity::class.java)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        if (java.io.File(filesDir, "jobs").listFiles().orEmpty().isNotEmpty()) startForegroundService(Intent(this, SaveService::class.java))
        // a paused free recording opens again, still paused
        if (state == null && Session.pieces(this).isNotEmpty())
            startActivity(Session.camera(this).putExtra("quick", Session.prefs(this).getBoolean("quick", false)))
        else if (state == null && getSharedPreferences("vlog", MODE_PRIVATE).getBoolean("open", false)) startActivity(Intent(this, VlogPage::class.java))
    }
}
