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

class ThirdsView(c: Context) : View(c) {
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
    private var camera: Camera? = null
    private var recording: Recording? = null
    private var front = true
    private var busy = false
    private var speed = 1
    private var discard = false       // Retake or Cancel recording: throw the running take away
    private var saveAfter = false     // Save was chosen: join as soon as the running take is closed
    private var wipe = false          // Cancel recording: throw away every clip
    private var count = 0
    private lateinit var big: TextView
    private lateinit var next: Button
    private lateinit var progress: ProgressBar
    private lateinit var micName: TextView
    private var current = ""
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("vlog", MODE_PRIVATE) }
    private val layout by lazy { prefs.getInt("layout", 0) }
    private val wide by lazy { layout > 0 }
    private var interrupted = false
    private var paused = false
    private lateinit var guide: MoveGuide
    private var limit = 0L   // milliseconds for this take, 0 = no limit
    private lateinit var pause: Button
    private val quick by lazy { intent.getBooleanExtra("quick", false) }   // opened by the Vlog Cam button
    private val words by lazy { if (quick) prefs.getString("vlog-title", "") else null }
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
        val white = Color.WHITE; val glass = 0xD92D3238.toInt(); val yellow = 0xFFFFC83D.toInt()
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        val grid = ThirdsView(this).apply { visibility = View.GONE }
        guide = MoveGuide(this)
        status = label("", 13f, white).apply { gravity = Gravity.CENTER; setBackgroundColor(glass) }
        val script = intent.getStringExtra("script").orEmpty()
        prompter = ScrollView(this).apply {
            setBackgroundColor(glass); visibility = if (script.isBlank()) View.GONE else View.VISIBLE
            addView(label(script, 22f, white).apply { setPadding(dp(16), dp(8), dp(16), dp(80)); setOnClickListener { screenTap() } })
        }
        mic = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        fun btn(s: String, f: () -> Unit) = pill(s, glass, white, f)
        val flip = btn("Flip") { flipCamera() }
        val undo = btn("Retake") { retake() }
        val save = btn("Save") { askSave() }
        record = pill("Record", white, Color.BLACK) { tapRecord() }.apply { isEnabled = false }
        pause = btn("Pause") { if (recording != null) togglePause() else toast("Tap Record first") }
        speed = prefs.getInt("speed", 0) + 1
        prompter.visibility = if (script.isNotBlank() && prefs.getInt("showScript", 0) == 0) View.VISIBLE else View.GONE
        guide.visibility = if (prefs.getInt("showGuide", 0) == 0) View.VISIBLE else View.GONE
        grid.visibility = if (prefs.getInt("showGrid", 1) == 0) View.VISIBLE else View.GONE
        status.maxLines = 2; status.setPadding(dp(14), dp(6), dp(14), dp(6))
        
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(yellow) }
        micName = label("Mic level", 10f, white).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, 0); visibility = View.INVISIBLE }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(prompter, -1, dp(if (wide) 70 else 130))
            addView(micName); addView(mic, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(80), 0, dp(80), 0) })
            // five buttons of one size, centred; none is ever hidden, so none ever stretches
            val size = minOf(dp(68), resources.displayMetrics.widthPixels / 5 - dp(6))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(24)); clipToPadding = false
                for (b in listOf(undo, pause, record, flip, save))
                    addView(b.apply { elevation = dp(8).toFloat(); setPadding(0, 0, 0, 0); textSize = 12f; maxLines = 1 },
                        LinearLayout.LayoutParams(size, dp(52)).apply { setMargins(dp(3), 0, dp(3), 0) })
            })
        }
        next = pill("", glass, white) { tapRecord() }.apply { visibility = View.GONE; setPadding(dp(20), dp(10), dp(20), dp(10)) }
        big = label("", 56f, white, true).apply { setShadowLayer(24f, 0f, 4f, Color.BLACK) }
        val top = dp(if (wide) 70 else 96)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; setPadding(dp(14), 0, dp(14), dp(4))
            addView(status, -1, -2)
        }
        val view = FrameLayout(this).apply {
            addView(preview, -1, -1); addView(grid, -1, -1)
            addView(ImageView(context).apply { setImageBitmap(overlay(prefs, if (wide) 1920 else 1080, if (wide) 1080 else 1920, words, footer = false)) }, -1, -1)
            addView(guide, FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(20); bottomMargin = dp(20) })
            addView(big, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(next, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(progress, FrameLayout.LayoutParams(-1, dp(6), Gravity.TOP))
        }
        val screen = FrameLayout(this).apply {
            setBackgroundColor(0xFF1C1F22.toInt())
            addView(view, FrameLayout.LayoutParams(-1, -1).apply { topMargin = top })
            addView(head, FrameLayout.LayoutParams(-1, top, Gravity.TOP))
            addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        setContentView(screen)
        progress.progressDrawable = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.ColorDrawable(0x55FFFFFF),
            android.graphics.drawable.ClipDrawable(android.graphics.drawable.ColorDrawable(yellow), Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)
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
        // one tap pauses, resumes or starts the next shot; two taps flip the camera. The first shot needs Record.
        for (area in listOf(preview, screen)) area.onTaps({ _, _ -> screenTap() }) { flipCamera() }
        if (!quick) prefs.edit().putBoolean("open", true).apply()
        refresh()
        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (need.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) start() else ask.launch(need)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun screenTap() {
        if (count > 0) cancelCount()
        else if (recording != null) togglePause()
        else if (record.isEnabled && nextShotReady()) tapRecord()
    }

    /** True between guided shots: something is filmed and there are shots still to do. */
    private fun nextShotReady() = shots.isNotEmpty() && clips().isNotEmpty() && shot() < shots.size

    /** Blinks a message in the middle of the screen for a moment. */
    private fun flash(message: String) {
        next.visibility = View.GONE
        big.textSize = 34f; big.gravity = Gravity.CENTER; big.text = message
        big.startAnimation(android.view.animation.AlphaAnimation(.15f, 1f).apply {
            duration = 250; repeatMode = android.view.animation.Animation.REVERSE; repeatCount = 4
        })
        ui.postDelayed(endFlash, 1600)
    }

    private val endFlash = Runnable { if (recording == null && count == 0) refresh() }

    private fun stopFlash() {
        ui.removeCallbacks(endFlash); big.clearAnimation(); big.textSize = 56f
        if (count == 0) big.text = ""
    }

    private fun flipCamera() { if (::video.isInitialized) { front = !front; bind() } }

    /** Retake: during a countdown it cancels, while filming it drops this take, otherwise it removes the last clip. */
    private fun retake() {
        if (count > 0) { cancelCount(); return }
        recording?.let { discard = true; it.stop(); return }
        val last = clips().lastOrNull() ?: return toast("Nothing to retake yet")
        Clips.forget(applicationContext, last.name); last.delete(); refresh(); toast("Last clip removed")
    }

    /** Record, Stop, Pause and Resume text. Pause is dimmed until something is recording. */
    private fun buttons() {
        record.text = if (count > 0) "Cancel" else if (recording != null) "Stop" else "Record"
        pause.text = if (recording != null && paused) "Resume" else "Pause"
        pause.alpha = if (recording != null) 1f else .45f
        guardSwipe(recording != null)
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused && recording != null) guardSwipe(true)
    }

    private fun move(line: String) = Move.values().firstOrNull { it.name.equals(field(line, 1), true) } ?: Move.HOLD

    private fun field(line: String, i: Int) = line.split('|').getOrElse(i) { "" }.trim()

    private fun length(f: File) = android.media.MediaMetadataRetriever().let { r ->
        try { r.setDataSource(f.path); r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L }
        catch (e: Exception) { 0L } finally { r.release() }
    }

    private val total by lazy { if (quick) 0L else listOf(0, 15, 30, 60, 180)[prefs.getInt("length", 0)] * 1000L }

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
        stopFlash()
        val n = shot()
        guide.move = shots.getOrNull(n)?.let { move(it) }
        status.text = info(head(), timing(n, timeLeft(), 0L))
        next.text = "Tap anywhere to record shot ${n + 1}"
        next.visibility = if (recording == null && count == 0 && nextShotReady()) View.VISIBLE else View.GONE
        buttons()
    }

    /** A clip cut off by leaving the app ends in "p", so filming carries on with the same shot. */
    private fun shot(): Int {
        val last = clips().lastOrNull()?.name ?: return 0
        val n = last.substringBefore('-').toInt()
        return if (last.endsWith("p.mp4")) n else n + 1
    }

    /** Line one: which shot. */
    private fun head(): String {
        val n = shot()
        if (shots.isEmpty()) return "Free filming, clips: ${clips().size}"
        if (n >= shots.size) return "All shots done"
        val what = field(shots[n], 0).let { if (it.length > 22) it.take(21) + "\u2026" else it }
        return "${n + 1}/${shots.size} $what" + field(shots[n], 2).let { if (it.isEmpty()) "" else " | $it" }
    }

    /** Never more than two lines: the shot, then time and free storage. */
    private fun info(first: String, time: String) = "$first\n$time | %.1f GB free".format(filesDir.usableSpace / 1e9)

    private fun togglePause() {
        val r = recording ?: return
        paused = !paused
        if (paused) { r.pause(); ui.removeCallbacks(scroll) } else { r.resume(); ui.post(scroll) }
        buttons()
        next.text = "Tap to resume"; next.visibility = if (paused) View.VISIBLE else View.GONE
    }

    override fun onStop() {
        super.onStop()
        if (count > 0) cancelCount()
        recording?.let { interrupted = true; it.stop() }
    }

    private fun start() {
        val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.higherQualityOrLowerThan(Quality.FHD))).build()
        video = VideoCapture.Builder(recorder).setMirrorMode(if (prefs.getInt("mirror", 0) == 0) MirrorMode.MIRROR_MODE_ON_FRONT_ONLY else MirrorMode.MIRROR_MODE_OFF).build()
        preview.post { bind() }
    }

    private fun bind() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val p = future.get(); p.unbindAll()
            val view = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            video.targetRotation = preview.display.rotation
            preview.scaleX = if (front && prefs.getInt("mirror", 0) == 1) -1f else 1f
            try {
                camera = p.bindToLifecycle(this, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, view, video)
                val e = camera!!.cameraInfo.exposureState.exposureCompensationRange
                val light = prefs.getInt("exposure", 50) - 50   // 50 is normal
                camera!!.cameraControl.setExposureCompensationIndex(if (light < 0) -light * e.lower / 50 else light * e.upper / 50)
                camera!!.cameraControl.setLinearZoom(prefs.getInt("zoom", 0) / 100f)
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
        stopFlash(); next.visibility = View.GONE
        val wait = listOf(0, 3, 5, 10)[prefs.getInt("countdown", 1)]
        if (recording != null || wait == 0) { toggleRecord(); return }
        count = wait; big.text = count.toString(); buttons()
        ui.postDelayed(countdown, 1000)
    }

    private fun cancelCount() {
        ui.removeCallbacks(countdown); count = 0; big.text = ""; refresh()
    }

    @androidx.annotation.OptIn(markerClass = [androidx.camera.video.ExperimentalPersistentRecording::class])
    private fun toggleRecord() {
        recording?.let { it.stop(); return }
        video.targetRotation = preview.display.rotation
        val file = File(dir, "%03d-%d-%s.mp4".format(java.util.Locale.US, shot(), System.currentTimeMillis(), if (front) "f" else "b"))
        next.visibility = View.GONE
        interrupted = false; paused = false; discard = false; saveAfter = false; wipe = false
        val title = head()
        current = title
        val n = shot()
        micName.visibility = View.VISIBLE
        limit = timeLeft()
        prompter.scrollTo(0, 0)
        if (!quick) prefs.edit().putBoolean("open", true).apply()
        // persistent: the recording carries on while the camera is flipped
        recording = video.output.prepareRecording(this, FileOutputOptions.Builder(file).build()).withAudioEnabled().asPersistentRecording()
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
                    var kept: File? = null
                    if (file.length() == 0L || discard) file.delete()
                    else if (interrupted) File(dir, file.name.replace(".mp4", "p.mp4")).let { kept = if (file.renameTo(it)) it else file }
                    else kept = file
                    // every kept clip shows in the gallery straight away
                    kept?.let { k -> val app = applicationContext; Clips.work.execute { if (k.exists()) Clips.export(app, k) } }
                    // last shot (or a timed free take) finished: save by itself and go back
                    val complete = !interrupted && file.exists() && (if (shots.isEmpty()) total > 0 && clips().sumOf { length(it) } >= total - 500 else shot() >= shots.size)
                    if (wipe) deleteAll()
                    else if (saveAfter) { join(); finish() }
                    else if (complete && !discard) {
                        // show the message before going back
                        join(); record.isEnabled = false; flash("\u2713 All shots done")
                        ui.removeCallbacks(endFlash); ui.postDelayed({ finish() }, 1600)
                    } else {
                        refresh()
                        if (!discard && !interrupted && file.exists() && shots.isNotEmpty()) flash("\u2713 Shot ${n + 1} done")
                    }
                }
            }
        buttons()
    }

    /** Save button: save the recording or cancel it. Back or a tap outside returns to the camera. */
    private fun askSave() {
        if (count > 0) cancelCount()
        if (recording == null && clips().isEmpty()) return toast("Record a clip first")
        if (recording != null && !paused) togglePause()
        android.app.AlertDialog.Builder(this).setTitle("Save this recording?")
            .setPositiveButton("Save") { _, _ -> recording?.let { saveAfter = true; it.stop() } ?: run { join(); finish() } }
            .setNegativeButton("Cancel recording") { _, _ -> confirmCancel() }
            .show()
    }

    private fun confirmCancel() {
        android.app.AlertDialog.Builder(this).setMessage("Delete this recording and all its clips?")
            .setPositiveButton("Delete") { _, _ -> recording?.let { discard = true; wipe = true; it.stop() } ?: deleteAll() }
            .setNegativeButton("Keep", null)
            .show()
    }

    private fun deleteAll() { clips().forEach { Clips.forget(applicationContext, it.name); it.delete() }; prompter.scrollTo(0, 0); refresh() }

    private fun join() {
        val list = clips()
        if (list.isEmpty()) { Toast.makeText(this, "Record a clip first", Toast.LENGTH_SHORT).show(); return }
        val app = applicationContext
        val job = Clips.newJob(this).apply { mkdirs() }
        val art = overlay(prefs, if (layout == 1) 1920 else 1080, if (layout == 1) 1080 else 1920, words)
        val beauty = prefs.getInt("beauty", 0)
        val shape = layout
        val moved = list.map { f -> File(job, f.name).also { f.renameTo(it) } }
        Clips.work.execute {
            val copies = moved.map { it to Clips.export(app, it) }
            if (copies.all { it.second != null }) {
                Clips.queue(app, job, shape, beauty, art, copies.map { Clips.Input(it.second!!, "VlogCam-Shot-${it.first.name}") })
                moved.forEach { it.delete() }
                Clips.start(app)
            } else {
                // no room for the gallery copy: put the clips back so Save can be tried again
                moved.forEach { it.renameTo(File(dir, it.name)) }
                job.deleteRecursively()
                ui.post { Toast.makeText(app, "Not enough storage to save. Your clips are kept.", Toast.LENGTH_LONG).show() }
            }
        }
        prefs.edit().putBoolean("open", false).apply()
        Toast.makeText(this, "Processing your vlog. You can keep using the app.", Toast.LENGTH_LONG).show()
        refresh()
    }
}
