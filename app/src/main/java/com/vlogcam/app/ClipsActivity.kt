package com.vlogcam.app

import android.content.Intent
import android.net.Uri
import android.os.*
import android.util.Size
import android.view.Gravity
import android.widget.*
import androidx.activity.OnBackPressedCallback

/** The two galleries: clips still waiting to be made into a video, and finished videos. */
class ClipsActivity : Screen() {
    private val done by lazy { intent.getBooleanExtra("done", false) }
    private val prefs by lazy { getSharedPreferences("vlog", MODE_PRIVATE) }
    private val picked = LinkedHashMap<Uri, Clips.Item>()        // kept in the order they were tapped
    private val trims = HashMap<Uri, Pair<Long, Long>>()
    private val ui = Handler(Looper.getMainLooper())
    private var waiting = emptySet<String>()
    private val again = Runnable { build() }

    override fun onResume() { super.onResume(); build() }
    override fun onPause() { super.onPause(); ui.removeCallbacks(again) }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun clock(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

    private fun build() {
        ui.removeCallbacks(again)
        val ink = getColor(R.color.ink); val card = getColor(R.color.card)
        val accent = getColor(R.color.accent); val on = getColor(R.color.on)
        val items = Clips.list(this, if (done) Clips.DONE else Clips.RAW)
        waiting = if (done) emptySet() else Clips.queued(this)
        picked.keys.retainAll(items.map { it.uri }.toSet())
        picked.keys.removeAll { it.toString() in waiting }
        val scrolled = (findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as? ScrollView)?.scrollY ?: 0

        page(if (done) "Finished videos" else "Unprocessed clips",
            if (done) "Tick videos to share or delete them." else "Tick clips in the order you want them joined.") {
            if (items.isEmpty()) put(label(if (done) "No finished videos yet." else "No clips waiting.", 15f, ink), 24)
            fun action(text: String, main: Boolean = false, run: () -> Unit) =
                put(pill(text, if (main) accent else card, if (main) on else ink) {
                    if (picked.isEmpty()) toast("Tick at least one first") else run()
                })
            if (items.isNotEmpty()) {
                if (done) action("Share", true) { share() }
                else {
                    action("Make video", true) { makeDialog() }
                    action("Trim") { if (picked.size == 1) trimDialog(picked.values.first()) else toast("Tick just one clip to trim") }
                }
                action("Delete") { deleteDialog() }
            }
            for (item in items) row(this, item, ink, card)
        }
        (findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as? ScrollView)?.let { it.post { it.scrollTo(0, scrolled) } }
        if (waiting.isNotEmpty()) ui.postDelayed(again, 4000)
    }

    private fun row(into: LinearLayout, item: Clips.Item, ink: Int, card: Int) {
        val busy = item.uri.toString() in waiting
        val kept = !done && Session.pieces(this).any { it.uri == item.uri }
        val box = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(card); setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val thumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setOnClickListener { play(item.uri) } }
        box.addView(thumb, LinearLayout.LayoutParams(dp(72), dp(96)))
        Thread {
            val picture = try { contentResolver.loadThumbnail(item.uri, Size(256, 256), null) } catch (e: Exception) { null }
            ui.post { thumb.setImageBitmap(picture) }
        }.start()
        val date = android.text.format.DateFormat.format("MMM d, h:mm a", item.added * 1000)
        val trim = trims[item.uri]?.let { "\nTrimmed ${clock(it.first)} to ${clock(it.second)}" } ?: ""
        val order = picked.keys.indexOf(item.uri).let { if (it < 0 || done) "" else "\nNumber ${it + 1}" }
        box.addView(label("$date\n${clock(item.ms)}$trim$order" + if (busy) "\nMaking video…" else if (kept) "\nIn your paused recording" else "", 13f, ink).apply {
            setPadding(dp(12), 0, dp(8), 0); setOnClickListener { play(item.uri) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(CheckBox(this).apply {
            isChecked = item.uri in picked; isEnabled = !busy
            setOnClickListener { if (isChecked) picked[item.uri] = item else picked.remove(item.uri); build() }
        })
        into.put(box)
    }

    private fun play(uri: Uri) = try {
        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    } catch (e: Exception) { toast("No video player found") }

    private fun share() {
        val uris = ArrayList(picked.keys)
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        send.type = "video/mp4"
        send.clipData = android.content.ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Share"))
    }

    private fun deleteDialog() {
        android.app.AlertDialog.Builder(this).setMessage("Delete ${picked.size} for good?")
            .setPositiveButton("Delete") { _, _ ->
                val gone = picked.keys.toList()
                Clips.work.execute { gone.forEach { Clips.delete(applicationContext, it) }; ui.post { build() } }
                picked.clear()
            }
            .setNegativeButton("Keep", null).show()
    }

    private fun trimDialog(item: Clips.Item) {
        val steps = (item.ms / 100).toInt()        // tenths of a second
        if (steps < 10) return toast("This clip is too short to trim")
        val now = trims[item.uri] ?: (0L to item.ms)
        val info = label("", 14f, getColor(R.color.ink))
        val from = SeekBar(this).apply { max = steps; progress = (now.first / 100).toInt() }
        val to = SeekBar(this).apply { max = steps; progress = (now.second / 100).toInt() }
        fun show() { info.text = "Start ${from.progress / 10.0} s, end ${to.progress / 10.0} s" }
        val listen = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { show() }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        }
        from.setOnSeekBarChangeListener(listen); to.setOnSeekBarChangeListener(listen); show()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); put(info); put(from); put(to) }
        android.app.AlertDialog.Builder(this).setTitle("Trim clip").setView(box)
            .setPositiveButton("OK") { _, _ ->
                if (to.progress - from.progress < 5) toast("Keep at least half a second")
                else {
                    if (from.progress == 0 && to.progress == steps) trims.remove(item.uri)
                    else trims[item.uri] = from.progress * 100L to minOf(to.progress * 100L, item.ms)
                    build()
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun makeDialog() {
        var beauty = prefs.getInt("beauty", 0)
        val first = picked.values.first()
        var shape = if (first.width > first.height) 1 else 0
        val text = EditText(this).apply { hint = "Text shown on the video"; setText(prefs.getString("vlog-title", "")) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            put(text)
            put(drop("Beauty", listOf("Off", "Light", "Medium", "Strong"), beauty) { beauty = it })
            put(drop("Shape", listOf("Upright 9:16", "Wide 16:9", "Sideways in 9:16"), shape) { shape = it })
        }
        android.app.AlertDialog.Builder(this).setTitle("Make video from ${picked.size}").setView(box)
            .setPositiveButton("Make") { _, _ ->
                val inputs = picked.values.map { Clips.Input(it.uri, it.name, trims[it.uri]?.first ?: 0L, trims[it.uri]?.second ?: 0L) }
                val art = overlay(prefs, if (shape == 1) 1920 else 1080, if (shape == 1) 1080 else 1920, text.text.toString())
                Clips.queue(this, Clips.newJob(this), shape, beauty, art, inputs)
                Clips.start(this)
                picked.clear()
                toast("Making your video. The clips are removed when it is saved.")
                build()
            }
            .setNegativeButton("Cancel", null).show()
    }
}
