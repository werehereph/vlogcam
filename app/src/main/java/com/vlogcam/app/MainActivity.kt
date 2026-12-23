package com.vlogcam.app

import android.content.Intent
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity

val templates = linkedMapOf(
    "Daily life" to "Say hello|hold\nWhere you are|pan\nToday's plan|hold\nA small detail|closer\nBest moment|wide\nWrap up|hold",
    "Travel" to "Where you are|wide\nLandmark or sign|tilt\nThe scenery|pan\nA local detail|closer\nYour reaction|hold\nLast look|wide",
    "Food" to "The place|wide\nThe sign|tilt\nThe table|pan\nClose-up of the food|closer\nFirst bite|hold\nVerdict|hold",
    "Tutorial" to "What you will make|hold\nWhat you need|pan\nThe key step|closer\nThe result|tilt\nGoodbye|hold",
    "Free" to "")

class MainActivity : ComponentActivity() {
    private var name = "Daily life"
    private var layout = 0
    private val formats = listOf("vertical 9:16", "landscape 16:9", "sideways in 9:16")
    private lateinit var shots: EditText
    private lateinit var script: EditText
    private val prefs by lazy { getSharedPreferences("vlog", MODE_PRIVATE) }

    private var refreshGuides: (String) -> Unit = {}
    private val studio = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringExtra("name")?.let { refreshGuides(it) }
    }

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
        name = prefs.getString("name", name)!!; layout = prefs.getInt("layout", 0)
        val ink = getColor(R.color.ink); val card = getColor(R.color.card); val bg = getColor(R.color.bg)
        fun box(tip: String, lines: Int) = EditText(this).apply {
            hint = tip; minLines = lines; textSize = 15f; typeface = font(); setTextColor(ink); setHintTextColor(ink and 0x80ffffff.toInt())
            gravity = android.view.Gravity.TOP; setBackgroundColor(card); setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        shots = box("One shot per line, then | wide, pan, tilt, closer or hold", 4); script = box("Type what you want to say (optional)", 4)
        val chips = LinearLayout(this)
        shots.visibility = android.view.View.GONE
        fun load() {
            shots.setText(prefs.getString("guide-$name", templates[name])); script.setText(prefs.getString("script-$name", ""))
            for (i in 0 until chips.childCount) (chips.getChildAt(i) as Button).alpha = if ((chips.getChildAt(i) as Button).text == name) 1f else .45f
        }
        fun fill() {
            chips.removeAllViews()
            for (t in templates.keys + prefs.getStringSet("mine", emptySet())!!.sorted())
                chips.addView(pill(t, card, ink) { save(); name = t; load() }, LinearLayout.LayoutParams(-2, dp(44)).apply { marginEnd = dp(8) })
        }
        fill()
        refreshGuides = { n -> name = n; fill(); load(); save() }
        lateinit var format: Button
        fun formatText() = "Format: ${formats[layout]}"
        format = pill(formatText(), card, ink) { layout = (layout + 1) % 3; format.text = formatText() }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(24))
            addView(label("Vlog Cam", 30f, ink, true))
            fun section(title: String) = addView(label(title, 18f, ink, true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
            fun add(v: android.view.View) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            fun field(key: String, tip: String) = box(tip, 1).apply {
                setText(prefs.getString(key, "")); addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable) { prefs.edit().putString(key, s.toString()).apply() }
                    override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                })
            }
            fun cycle(key: String, title: String, names: List<String>, def: Int): Button {
                lateinit var b: Button
                fun t() = "$title: ${names[prefs.getInt(key, def)]}"
                b = pill(t(), card, ink) { prefs.edit().putInt(key, (prefs.getInt(key, def) + 1) % names.size).apply(); b.text = t() }
                return b
            }
            section("Theme")
            addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
            add(pill("Open Shot Studio", card, ink) { save(); studio.launch(Intent(context, ShotStudioActivity::class.java).putExtra("name", name)) })
            section("Script"); add(script)
            section("Text on video")
            add(field("title", "Title at the top (optional)")); add(field("handle", "Handle (start with @ to add Follow)"))
            add(cycle("ink", "Text color", inks.map { it.first }, 0)); add(cycle("bar", "Bar color", inks.map { it.first }, 1))
            add(label("Bar opacity", 13f, ink))
            add(SeekBar(context).apply {
                max = 100; progress = prefs.getInt("opacity", 40)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { prefs.edit().putInt("opacity", v).apply() }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            })
            section("Logo")
            add(pill("Upload logo", card, ink) { pickLogo.launch("image/*") })
            add(pill("Remove logo", card, ink) { java.io.File(filesDir, "logo.png").delete(); Toast.makeText(context, "Logo removed", Toast.LENGTH_SHORT).show() })
            add(cycle("logoAt", "Position", listOf("Top left", "Top right", "Bottom left", "Bottom right"), 1))
            add(label("Logo opacity", 13f, ink))
            add(SeekBar(context).apply {
                max = 100; progress = prefs.getInt("logoOpacity", 90)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { prefs.edit().putInt("logoOpacity", v).apply() }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            })
            section("Video"); add(format)
            add(cycle("length", "Video length", listOf("No limit", "15 s", "30 s", "1 min", "3 min"), 0))
            add(cycle("beauty", "Beauty", listOf("Off", "Light", "Medium", "Strong"), 0))
            addView(pill("Start filming", ink, bg) { save(); film() }, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(12) })
        }
        setContentView(ScrollView(this).apply { addView(page) })
        load()
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        if (java.io.File(filesDir, "jobs").listFiles().orEmpty().isNotEmpty()) startForegroundService(Intent(this, SaveService::class.java))   // finish unsaved vlogs
        if (state == null && prefs.getBoolean("open", false)) film()   // back to the unfinished vlog
    }

    private fun film() = startActivity(Intent(this, if (layout > 0) WideCameraActivity::class.java else CameraActivity::class.java)
        .putExtra("name", name).putExtra("shots", shots.text.toString()).putExtra("script", script.text.toString()))

    private fun save() = prefs.edit().putString("name", name).putInt("layout", layout)
        .putString("guide-$name", shots.text.toString()).putString("script-$name", script.text.toString()).apply()

    override fun onPause() { super.onPause(); save() }
}
