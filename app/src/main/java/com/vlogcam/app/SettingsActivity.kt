package com.vlogcam.app

import android.content.Intent
import android.os.Bundle
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts

class SettingsActivity : Screen() {
    private val pickLogo = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) try {
            val bmp = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                val scale = minOf(1f, 600f / maxOf(info.size.width, info.size.height))
                d.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
            java.io.File(filesDir, "logo.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            Toast.makeText(this, "Logo added", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) { Toast.makeText(this, "Could not open that image", Toast.LENGTH_SHORT).show() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val prefs = getSharedPreferences("vlog", MODE_PRIVATE)
        val ink = getColor(R.color.ink); val card = getColor(R.color.card)
        page("Settings", "These apply to the whole app.") {
            fun choose(key: String, title: String, names: List<String>, def: Int = 0, after: () -> Unit = {}) =
                put(drop(title, names, prefs.getInt(key, def)) { if (it != prefs.getInt(key, def)) { prefs.edit().putInt(key, it).apply(); after() } })
            fun slide(key: String, title: String, def: Int) {
                put(label(title, 13f, ink))
                put(SeekBar(context).apply {
                    max = 100; progress = prefs.getInt(key, def)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { prefs.edit().putInt(key, v).apply() }
                        override fun onStartTrackingTouch(s: SeekBar) {}
                        override fun onStopTrackingTouch(s: SeekBar) {}
                    })
                }, 0)
            }
            heading("Look")
            choose("theme", "App theme", listOf("Light", "Charcoal")) { recreate() }
            heading("Camera")
            choose("mirror", "Mirror selfie", listOf("On", "Off"))
            slide("zoom", "Zoom", 0)
            slide("exposure", "Exposure (middle is normal)", 50)
            choose("showScript", "Script on screen", listOf("On", "Off"))
            choose("showGuide", "Guide marks", listOf("On", "Off"))
            choose("showGrid", "Grid", listOf("On", "Off"), 1)
            choose("speed", "Teleprompter speed", listOf("Slow", "Medium", "Fast"))
            heading("Text on videos")
            choose("ink", "Text color", inks.map { it.first })
            choose("bar", "Bar color", inks.map { it.first }, 1)
            slide("opacity", "Bar opacity", 40)
            heading("Logo")
            put(pill("Upload logo", card, ink) { pickLogo.launch("image/*") })
            put(pill("Remove logo", card, ink) { java.io.File(filesDir, "logo.png").delete(); Toast.makeText(context, "Logo removed", Toast.LENGTH_SHORT).show() })
            choose("logoAt", "Logo position", listOf("Top left", "Top right", "Bottom left", "Bottom right"), 1)
            slide("logoOpacity", "Logo opacity", 90)
        }
    }
}
