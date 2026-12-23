package com.vlogcam.app

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject

/** Edit one video, edit 4 to 10 clips, or record a reaction. */
class EditActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("vlog", MODE_PRIVATE) }
    private val styles = listOf("classic", "alternate", "buildup", "burst", "full")
    private var working = false

    private val one = registerForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) make(listOf(it), false) }
    private val many = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) {
        if (it.size in 4..10) make(it, true) else if (it.isNotEmpty()) say("Pick 4 to 10 videos.")
    }
    private val react = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val screen = if (wide()) ReactionLandscapeActivity::class.java else ReactionActivity::class.java
            startActivity(Intent(this, screen).setData(uri).putExtra("cfg", reactCfg()))
        }
    }

    private fun say(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
    private fun wide() = prefs.getInt("reactShape", 0) == 1

    private fun reactCfg(): String {
        fun hex(i: Int) = "#%06X".format(inks[i].second and 0xFFFFFF)
        val handle = prefs.getString("handle", "")!!.trim()
        return JSONObject().put("text", prefs.getString("title", ""))
            .put("footer", if (handle.startsWith("@")) "Follow $handle" else handle)
            .put("textColor", hex(prefs.getInt("ink", 0))).put("bgColor", hex(prefs.getInt("bar", 1)))
            .put("bgOpacity", prefs.getInt("opacity", 40))
            .put("layout", if (wide()) "w" else "p").put("react", if (prefs.getInt("reactLook", 0) == 1) "pip" else "split").toString()
    }

    private fun info(u: Uri, key: Int): Long {
        val r = MediaMetadataRetriever()
        return try { r.setDataSource(this, u); r.extractMetadata(key)?.toLong() ?: 0L } catch (e: Exception) { 0L } finally { r.release() }
    }

    private fun make(uris: List<Uri>, cut: Boolean) {
        if (working) return say("Still making the last video")
        val lengths = uris.map { info(it, MediaMetadataRetriever.METADATA_KEY_DURATION) }
        if (lengths.any { it < 500L }) return say("One of those videos can't be read. Pick another.")
        var sideways = info(uris[0], MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) > info(uris[0], MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        if (info(uris[0], MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L) sideways = !sideways
        val shape = if (cut) prefs.getInt("editShape", 0) else if (sideways) 1 else 0
        val style = styles[prefs.getInt("style", 0)]
        val target = listOf(15, 30, 60)[prefs.getInt("editLength", 1)] * 1000L
        val n = uris.size
        val clips = ArrayList<Clip>()
        if (!cut || style == "full") uris.forEachIndexed { i, u -> clips.add(Clip(u, lengths[i], false, 0L, lengths[i])) }
        else {
            val count = when (style) {
                "alternate" -> maxOf(n, (target / 2500L).toInt())
                "buildup" -> maxOf(n * 2, (target / 2500L).toInt())
                "burst" -> maxOf(n, (target / 800L).toInt())
                else -> n
            }
            val rounds = (count + n - 1) / n
            for (k in 0 until count) {
                val i = k % n
                val weight = if (style == "buildup") 1.5 - k.toDouble() / (count - 1) else 1.0
                val len = minOf((target * weight / count).toLong(), lengths[i])
                clips.add(Clip(uris[i], lengths[i], false, (lengths[i] - len) * (k / n + 1) / (rounds + 1), len))
            }
        }
        working = true
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        say("Making your video. Keep the app open.")
        val cfg = JSONObject().put("layout", if (shape == 1) "w" else "p").put("out", "edit.mp4")
        StoryJoiner(applicationContext, cfg).join(clips) { out ->
            working = false
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            say(if (out != null) "Saved in Movies/VlogCam" else "The video could not be made. Try other videos.")
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val ink = getColor(R.color.ink); val card = getColor(R.color.card); val bg = getColor(R.color.bg)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(24)) }
        fun add(v: android.view.View, top: Int = 12) = page.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
        fun choose(key: String, title: String, names: List<String>, def: Int = 0) =
            add(drop(title, names, prefs.getInt(key, def)) { prefs.edit().putInt(key, it).apply() })
        add(label("Edit one video", 18f, ink, true), 0)
        add(label("Adds your title, handle and logo.", 13f, ink), 0)
        add(pill("Pick a video", card, ink) { one.launch("video/*") })
        add(label("Edit multiple clips", 18f, ink, true), 32)
        choose("style", "Clip style", listOf("Classic", "Alternate", "Build up", "Burst", "Full"))
        choose("editLength", "Length (Full keeps everything)", listOf("15 seconds", "30 seconds", "60 seconds"), 1)
        choose("editShape", "Video shape", listOf("Portrait", "Landscape"))
        add(pill("Pick 4 to 10 videos", card, ink) { many.launch("video/*") })
        add(label("Reaction video", 18f, ink, true), 32)
        choose("reactShape", "Phone position", listOf("Upright", "Sideways"))
        choose("reactLook", "Layout", listOf("Stacked or side by side", "Face in a circle"))
        add(pill("Pick a video to react to", card, ink) { react.launch("video/*") })
        val link = EditText(this).apply { hint = "Or paste a YouTube or web link"; isSingleLine = true; typeface = font(); textSize = 14f }
        add(link)
        add(pill("React to this link", ink, bg) {
            val url = link.text.toString().trim()
            if (url.startsWith("https://")) startActivity(Intent(this, LinkReactionActivity::class.java).putExtra("url", url).putExtra("cfg", reactCfg()))
            else say("Paste a link that starts with https://")
        })
        setContentView(ScrollView(this).apply { addView(page) })
    }
}
