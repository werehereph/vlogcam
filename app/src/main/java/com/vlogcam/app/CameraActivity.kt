package com.vlogcam.app

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.*
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.Camera
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Effect
import androidx.media3.effect.*
import com.google.common.collect.ImmutableList
import androidx.media3.transformer.*
import java.io.File

class WideCameraActivity : CameraActivity()

private class ThirdsView(c: Context) : View(c) {
    private val p = Paint().apply { color = 0x88FFFFFF.toInt(); strokeWidth = 2f }
    override fun onDraw(c: Canvas) {
        // thirds of the 16:9 picture, not of the whole screen
        val ratio = if (width > height) 16f / 9 else 9f / 16
        val w = minOf(width.toFloat(), height * ratio); val h = w / ratio
        val x = (width - w) / 2; val y = (height - h) / 2
        for (i in 1..2) { c.drawLine(x + w * i / 3, y, x + w * i / 3, y + h, p); c.drawLine(x, y + h * i / 3, x + w, y + h * i / 3, p) }
    }
}

open class CameraActivity : Screen() {
    private lateinit var preview: PreviewView
    private lateinit var video: VideoCapture<Recorder>
    private lateinit var status: TextView
    private lateinit var prompter: ScrollView
    private lateinit var record: Button
    private lateinit var mic: ProgressBar
    private lateinit var zoom: SeekBar
    private lateinit var light: SeekBar
    private var camera: Camera? = null
    private var recording: Recording? = null
    private var front = true
    private var busy = false
    private var speed = 1
    private var count = 0
    private lateinit var big: TextView
    private lateinit var next: Button
    private lateinit var progress: ProgressBar
    private lateinit var micName: TextView
    private var current = ""
    private val idle = mutableListOf<Button>()
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("vlog", MODE_PRIVATE) }
    private val layout by lazy { prefs.getInt("layout", 0) }
    private val wide by lazy { layout > 0 }
    private var interrupted = false
    private var paused = false
    private lateinit var guide: MoveGuide
    private var limit = 0L   // milliseconds for this take, 0 = no limit
    private lateinit var ring: View
    private lateinit var pause: Button
    private var adjustPanel: View? = null
    private val shots by lazy { intent.getStringExtra("shots").orEmpty().lines().filter { it.isNotBlank() } }
    private val dir by lazy { File(filesDir, "${intent.getStringExtra("name")}-$layout").apply { mkdirs() } }
    private fun clips() = dir.listFiles().orEmpty().sortedBy { it.name }
    private val scroll = object : Runnable {
        override fun run() { prompter.scrollBy(0, speed); ui.postDelayed(this, 40) }
    }
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) start() else finish()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val white = Color.WHITE; val glass = 0xC00B2E2C.toInt(); val teal = 0xFF2DD4BF.toInt(); val deep = 0xFF0A1718.toInt()
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        val grid = ThirdsView(this).apply { visibility = View.GONE }
        guide = MoveGuide(this)
        ring = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setStroke(dp(2), white) }
            visibility = View.GONE
        }
        status = label("", 13f, white).apply { gravity = Gravity.CENTER; setBackgroundColor(glass) }
        val script = intent.getStringExtra("script").orEmpty()
        prompter = ScrollView(this).apply {
            setBackgroundColor(glass); visibility = if (script.isBlank()) View.GONE else View.VISIBLE
            addView(label(script, 22f, white).apply { setPadding(dp(16), dp(8), dp(16), dp(80)) })
        }
        mic = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        fun slider(change: (Int) -> Unit) = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { if (user) change(v) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        zoom = slider { camera?.cameraControl?.setLinearZoom(it / 100f) }
        light = slider { v -> camera?.let { it.cameraControl.setExposureCompensationIndex(v + it.cameraInfo.exposureState.exposureCompensationRange.lower) } }
        val adjust = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(glass); visibility = View.GONE
            addView(label("Zoom", 12f, white)); addView(zoom); addView(label("Exposure", 12f, white)); addView(light)
        }
        fun btn(s: String, f: () -> Unit) = pill(s, glass, white, f)
        fun toggle(v: View) { v.visibility = if (v.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        fun row(vararg b: View) = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            b.forEach { addView(it, LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }) }
        }
        val flip = btn("Flip") { front = !front; bind() }
        val undo = btn("Retake") { clips().lastOrNull()?.delete(); refresh() }
        val save = btn("Save") { askSave() }
        record = pill("Record", teal, deep) { tapRecord() }.apply { isEnabled = false }
        idle += listOf(undo, flip, save)
        status.maxLines = 2; status.setPadding(dp(14), dp(6), dp(14), dp(6))
        
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(teal) }
        micName = label("Mic level", 10f, white).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, 0); visibility = View.INVISIBLE }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(prompter, -1, dp(if (wide) 70 else 130))
            addView(adjust)
            addView(micName); addView(mic, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(80), 0, dp(80), 0) })
            adjustPanel = adjust
            fun onOff(title: String, v: View) = drop(title, listOf("On", "Off"), if (v.visibility == View.VISIBLE) 0 else 1, white, glass) { v.visibility = if (it == 0) View.VISIBLE else View.GONE }
            adjust.addView(row(onOff("Script", prompter), onOff("Guide", guide), onOff("Grid", grid)).apply { getChildAt(0).layoutParams.height = -2; getChildAt(1).layoutParams.height = -2; getChildAt(2).layoutParams.height = -2 })
            adjust.addView(drop("Teleprompter speed", listOf("Slow", "Medium", "Fast"), 0, white, glass) { speed = it + 1 })
            pause = btn("Pause") { togglePause() }.apply { visibility = View.GONE }
            val more = btn("More") { toggle(adjust); if (wide && adjust.visibility == View.VISIBLE) prompter.visibility = View.GONE }
            idle += more
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(24)); clipToPadding = false
                for (b in listOf(undo, pause, record, save, flip, more))
                    addView(b.apply { elevation = dp(8).toFloat(); setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(0, dp(if (b === record) 56 else 44), if (b === record) 1.4f else 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
            })
        }
        next = pill("", glass, white) { tapRecord() }.apply { visibility = View.GONE; setPadding(dp(26), dp(16), dp(26), dp(16)); elevation = dp(10).toFloat(); background = android.graphics.drawable.GradientDrawable().apply { setColor(0xE60A2624.toInt()); cornerRadius = dp(22).toFloat(); setStroke(dp(1), teal) } }
        big = label("", 56f, white, true).apply { setShadowLayer(24f, 0f, 4f, Color.BLACK) }
        val top = dp(if (wide) 70 else 96)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; setPadding(dp(14), 0, dp(14), dp(4))
            addView(status, -1, -2)
        }
        val view = FrameLayout(this).apply {
            addView(preview, -1, -1); addView(grid, -1, -1)
            addView(ImageView(context).apply { setImageBitmap(overlay(prefs, if (wide) 1920 else 1080, if (wide) 1080 else 1920)) }, -1, -1)
            addView(guide, FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(20); bottomMargin = dp(if (wide) 100 else 170) })
            addView(ring, dp(64), dp(64))
            addView(big, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(next, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(progress, FrameLayout.LayoutParams(-1, dp(6), Gravity.TOP))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(deep)
            addView(view, FrameLayout.LayoutParams(-1, -1).apply { topMargin = top })
            addView(head, FrameLayout.LayoutParams(-1, top, Gravity.TOP))
            addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
        progress.progressDrawable = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.ColorDrawable(0x55FFFFFF),
            android.graphics.drawable.ClipDrawable(android.graphics.drawable.ColorDrawable(teal), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)
        )).apply { setId(1, android.R.id.progress) }
        // make the camera area exactly the picture's shape, so its top edge is where the bar is
        view.post {
            val area = view.parent as View
            val ratio = if (wide) 16f / 9 else 9f / 16
            val h = minOf((area.height - top).toFloat(), area.width / ratio).toInt()
            view.layoutParams = FrameLayout.LayoutParams((h * ratio).toInt(), h, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = top }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (count > 0) cancelCount() else if (recording == null && !busy) { prefs.edit().putBoolean("open", false).apply(); finish() } else Toast.makeText(this@CameraActivity, "Please wait or stop recording first", Toast.LENGTH_SHORT).show()
            }
        })
        next.isClickable = false; next.isFocusable = false
        preview.onTaps({ x, y ->
            focus(x, y)
            if (adjust.visibility == View.VISIBLE) adjust.visibility = View.GONE
            else if (recording != null) togglePause()
            else if (!busy && record.isEnabled && (shots.isEmpty() || shot() < shots.size)) tapRecord()
        }) { if (recording == null && !busy && count == 0) { front = !front; bind() } }
        prefs.edit().putBoolean("open", true).apply()
        refresh()
        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (need.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) start() else ask.launch(need)
    }

    private fun focus(x: Float, y: Float) {
        val cam = camera ?: return
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(preview.meteringPointFactory.createPoint(x, y)).build())
        ring.x = x - dp(32); ring.y = y - dp(32); ring.visibility = View.VISIBLE
        ui.postDelayed({ ring.visibility = View.GONE }, 900)
    }

    private fun move(line: String) = Move.values().firstOrNull { it.name.equals(field(line, 1), true) } ?: Move.HOLD

    private fun field(line: String, i: Int) = line.split('|').getOrElse(i) { "" }.trim()

    private fun length(f: File) = android.media.MediaMetadataRetriever().let { r ->
        try { r.setDataSource(f.path); r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L }
        catch (e: Exception) { 0L } finally { r.release() }
    }

    private val total by lazy { listOf(0, 15, 30, 60, 180)[prefs.getInt("length", 0)] * 1000L }

    /** Milliseconds for each shot: its own seconds or a usual time for the camera move, stretched to the video length. */
    private val plan by lazy {
        val weights = shots.map { line ->
            (field(line, 3).toLongOrNull()?.takeIf { it > 0 } ?: when (move(line)) {
                Move.PAN, Move.PAN_BACK -> 6L; Move.TILT, Move.TILT_UP, Move.HOLD -> 5L; else -> 4L
            }) * 1000
        }
        if (total > 0) weights.map { maxOf(it * total / weights.sum(), 2000L) } else weights
    }

    private fun timeLeft(): Long {
        val n = shot()
        if (shots.isNotEmpty() && n >= shots.size) return 0L
        val target = if (shots.isEmpty()) total else plan[n]
        if (target == 0L) return 0L
        val used = clips().filter { shots.isEmpty() || it.name.substringBefore('-').toInt() == n }.sumOf { length(it) }
        return maxOf(target - used, 1000L)
    }

    private fun clock(ms: Long) = "%d:%02d".format((ms + 999) / 60000, (ms + 999) / 1000 % 60)

    /** Moves the bar along the whole video and returns the time text. */
    private fun timing(n: Int, left: Long, ms: Long): String {
        val all = if (shots.isEmpty()) total else plan.sum()
        if (all == 0L) { progress.progress = (ms % 60000 * 1000 / 60000).toInt(); return "Time ${clock(ms)}" }
        val end = if (shots.isEmpty()) total else plan.take(n + 1).sum()
        val done = if (n >= shots.size && shots.isNotEmpty()) all else (end - left + ms).coerceIn(0L, all)
        progress.progress = (done * 1000 / all).toInt()
        return if (shots.isEmpty()) "Time left ${clock(all - done)}" else "Shot ${clock(maxOf(left - ms, 0L))}, Total ${clock(all - done)}"
    }

    private fun refresh() {
        val n = shot()
        guide.move = shots.getOrNull(n)?.let { move(it) }
        status.text = info(head(), timing(n, timeLeft(), 0L))
        next.text = card(head(), "Tap to record")
        next.visibility = if (recording == null && count == 0 && (shots.isEmpty() || n < shots.size)) View.VISIBLE else View.GONE
    }

    /** A clip cut off by leaving the app ends in "p", so filming carries on with the same shot. */
    private fun shot(): Int {
        val last = clips().lastOrNull()?.name ?: return 0
        val n = last.substringBefore('-').toInt()
        return if (last.endsWith("p.mp4")) n else n + 1
    }

    /** The center card: which shot, then what to do, larger and in the theme color. */
    private fun card(shot: String, action: String) = android.text.SpannableString("$shot\n$action").apply {
        setSpan(android.text.style.AbsoluteSizeSpan(19, true), shot.length, length, 0)
        setSpan(android.text.style.ForegroundColorSpan(0xFF2DD4BF.toInt()), shot.length, length, 0)
    }

    /** Line one: which shot. */
    private fun head(): String {
        val n = shot()
        if (shots.isEmpty()) return "Free filming"
        if (n >= shots.size) return "All shots done"
        val what = field(shots[n], 0).let { if (it.length > 22) it.take(21) + "\u2026" else it }
        return "${n + 1}/${shots.size} $what | ${field(shots[n], 2).ifEmpty { move(shots[n]).label }}"
    }

    /** Never more than two lines: the shot, then time and free storage. */
    private fun info(first: String, time: String) = "$first\n$time | %.1f GB free".format(filesDir.usableSpace / 1e9)

    private fun togglePause() {
        val r = recording ?: return
        paused = !paused
        if (paused) { r.pause(); ui.removeCallbacks(scroll) } else { r.resume(); ui.post(scroll) }
        pause.text = if (paused) "Resume" else "Pause"
        next.text = card(current, "Tap to resume"); next.visibility = if (paused) View.VISIBLE else View.GONE
    }

    override fun onStop() {
        super.onStop()
        if (count > 0) cancelCount()
        recording?.let { interrupted = true; it.stop() }
    }

    private fun start() {
        val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.higherQualityOrLowerThan(Quality.FHD))).build()
        video = VideoCapture.Builder(recorder).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
        preview.post { bind() }
    }

    private fun bind() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val p = future.get(); p.unbindAll()
            val view = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            video.targetRotation = preview.display.rotation
            try {
                camera = p.bindToLifecycle(this, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, view, video)
                val e = camera!!.cameraInfo.exposureState.exposureCompensationRange
                light.max = e.upper - e.lower; light.progress = -e.lower; zoom.progress = 0
                record.isEnabled = true
            } catch (ex: Exception) { status.text = "This camera could not start. Tap Flip." }
        }, ContextCompat.getMainExecutor(this))
    }

    private val countdown = object : Runnable {
        override fun run() {
            if (--count > 0) { big.text = count.toString(); ui.postDelayed(this, 1000) } else { big.text = ""; toggleRecord() }
        }
    }

    /** Every shot starts after the chosen countdown. Tapping again cancels it. */
    private fun tapRecord() {
        if (count > 0) { cancelCount(); return }
        next.visibility = View.GONE
        val wait = listOf(0, 3, 5, 10)[prefs.getInt("countdown", 1)]
        if (recording != null || wait == 0) { toggleRecord(); return }
        count = wait; big.text = count.toString(); record.text = "Cancel"
        idle.forEach { it.visibility = View.GONE }; adjustPanel?.visibility = View.GONE
        ui.postDelayed(countdown, 1000)
    }

    private fun cancelCount() {
        ui.removeCallbacks(countdown); count = 0; big.text = ""; record.text = "Record"
        idle.forEach { it.visibility = View.VISIBLE }; refresh()
    }

    private fun toggleRecord() {
        recording?.let { it.stop(); return }
        video.targetRotation = preview.display.rotation
        val file = File(dir, "%03d-%d-%s.mp4".format(java.util.Locale.US, shot(), System.currentTimeMillis(), if (front) "f" else "b"))
        next.visibility = View.GONE
        interrupted = false; paused = false; pause.text = "Pause"; pause.visibility = View.VISIBLE
        val title = head()
        current = title
        val n = shot()
        micName.visibility = View.VISIBLE
        limit = timeLeft()
        idle.forEach { it.visibility = View.GONE }
        adjustPanel?.visibility = View.GONE
        record.text = "Stop"; prompter.scrollTo(0, 0)
        prefs.edit().putBoolean("open", true).apply()
        recording = video.output.prepareRecording(this, FileOutputOptions.Builder(file).build()).withAudioEnabled()
            .start(ContextCompat.getMainExecutor(this)) { e ->
                if (e is VideoRecordEvent.Start) ui.post(scroll)
                if (e is VideoRecordEvent.Status) {
                    mic.progress = (e.recordingStats.audioStats.audioAmplitude * 100).toInt()
                    val ms = e.recordingStats.recordedDurationNanos / 1_000_000
                    val s = if (limit > 0) maxOf(limit - ms + 999, 0L) / 1000 else ms / 1000
                    if (limit > 0 && ms >= limit) recording?.stop()
                    val time = timing(n, limit, ms)
                    status.text = info(title, if (paused) "Paused, $time" else time)
                }
                if (e is VideoRecordEvent.Finalize) {
                    ui.removeCallbacks(scroll); recording = null; mic.progress = 0; micName.visibility = View.INVISIBLE
                    pause.visibility = View.GONE
                    if (file.length() == 0L) file.delete()
                    else if (interrupted) file.renameTo(File(dir, file.name.replace(".mp4", "p.mp4")))
                    record.text = "Record"; idle.forEach { it.visibility = View.VISIBLE }
                    // last shot (or a free take) finished: save by itself and go back
                    if (!interrupted && file.exists() && (shots.isEmpty() || shot() >= shots.size)) { recording = null; join(); finish() } else refresh()
                }
            }
    }

    /** Save button: keep what is filmed, or throw it away and start over. */
    private fun askSave() {
        val n = clips().size
        if (n == 0) { Toast.makeText(this, "Record a clip first", Toast.LENGTH_SHORT).show(); return }
        android.app.AlertDialog.Builder(this).setTitle("Finish this video?").setMessage("Clips recorded: $n")
            .setPositiveButton("Save video") { _, _ -> join(); finish() }
            .setNegativeButton("Delete clips") { _, _ -> clips().forEach { it.delete() }; prompter.scrollTo(0, 0); refresh() }
            .setNeutralButton("Keep filming", null)
            .show()
    }

    private fun join() {
        val list = clips()
        if (list.isEmpty()) { Toast.makeText(this, "Record a clip first", Toast.LENGTH_SHORT).show(); return }
        val job = File(filesDir, "jobs/${System.currentTimeMillis()}").apply { mkdirs() }
        File(job, "overlay.png").outputStream().use { overlay(prefs, if (layout == 1) 1920 else 1080, if (layout == 1) 1080 else 1920).compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(job, "job.txt").writeText("$layout,${prefs.getInt("beauty", 0)}")
        list.forEach { it.renameTo(File(job, it.name)) }
        prefs.edit().putBoolean("open", false).apply()
        startForegroundService(android.content.Intent(this, SaveService::class.java))
        Toast.makeText(this, "Processing your vlog. You can keep using the app.", Toast.LENGTH_LONG).show()
        refresh()
    }
}
