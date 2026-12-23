package com.vlogcam.app

import android.content.Intent
import android.os.Bundle
import android.widget.*

class MainActivity : Screen() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val ink = getColor(R.color.ink); val card = getColor(R.color.card)
        page("Vlog Cam Studio", "What would you like to do?", back = false) {
            heading("Your handle")
            put(field("handle", "@yourname (shown on every video)"), 0)
            heading("Start here")
            fun menu(title: String, help: String, to: Class<*>, key: String = "") = put(pill("$title\n$help", card, ink) {
                startActivity(Intent(context, to).putExtra("page", key).putExtra("name", getSharedPreferences("vlog", MODE_PRIVATE).getString("name", "Daily life")))
            }.apply { gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL; textSize = 15f; minHeight = dp(72) })
            menu("Vlog Cam", "Film a video step by step", VlogPage::class.java)
            menu("Edit one video", "Add your words to a video", EditActivity::class.java, "one")
            menu("Edit multiple clips", "Join 4 to 10 videos", EditActivity::class.java, "many")
            menu("Reaction video", "Record yourself watching a video", EditActivity::class.java, "react")
            menu("Shot Studio", "Make your own shot list", ShotStudioActivity::class.java)
            menu("Settings", "Light or dark, colors and logo", SettingsActivity::class.java)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        if (java.io.File(filesDir, "jobs").listFiles().orEmpty().isNotEmpty()) startForegroundService(Intent(this, SaveService::class.java))
        if (state == null && getSharedPreferences("vlog", MODE_PRIVATE).getBoolean("open", false)) startActivity(Intent(this, VlogPage::class.java))
    }
}
