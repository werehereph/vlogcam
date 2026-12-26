package com.vlogcam.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.display.DisplayManager
import android.opengl.*
import android.os.*
import android.util.Size
import android.view.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WideFreeCameraActivity : FreeCameraActivity()

private val autoChoices = listOf(0, 2, 3, 4, 6, 8)   // seconds, 0 is off

private const val VS = "attribute vec2 p; uniform mat4 m; uniform vec2 s; uniform float rot; varying vec2 v; void main(){ gl_Position=vec4(p,0.,1.); vec2 t=p*.5*s+.5; vec2 c=t-.5; if(rot>.5&&rot<1.5) t=vec2(c.y,-c.x)+.5; else if(rot>1.5) t=vec2(-c.y,c.x)+.5; v=(m*vec4(t,0.,1.)).xy; }"
private const val FS = "#extension GL_OES_EGL_image_external : require\nprecision mediump float; uniform samplerExternalOES x; uniform float k; varying vec2 v; void main(){ vec4 c=texture2D(x,v); gl_FragColor=vec4(clamp((c.rgb-.5)*k+.5,0.,1.),1.); }"

/**
 * Free filming. The camera is drawn into one encoder that never stops, and only the file changes
 * every three minutes, so nothing is lost. Each finished part becomes its own video by itself.
 */
open class FreeCameraActivity : Screen() {
    private val prefs by lazy { getSharedPreferences("vlog", MODE_PRIVATE) }
    private val layout by lazy { prefs.getInt("layout", 0) }
    private val wide by lazy { layout > 0 }
    private val mirror by lazy { prefs.getInt("mirror", 0) == 0 }
    private val outW by lazy { if (wide) 1920 else 1080 }
    private val outH by lazy { if (wide) 1080 else 1920 }
    private val words by lazy { if (intent.getBooleanExtra("quick", false)) prefs.getString("vlog-title", "") else null }
    private val limit by lazy { if (intent.getBooleanExtra("quick", false)) 0L else listOf(0, 15, 30, 60, 180)[prefs.getInt("length", 0)] * 1000L }

    private val ui = Handler(Looper.getMainLooper())
    private val glThread = HandlerThread("free-gl")
    private lateinit var gl: Handler
    // drawing thread only
    private var display = EGL14.EGL_NO_DISPLAY
    private var egl = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var pbuffer = EGL14.EGL_NO_SURFACE
    private var screen = EGL14.EGL_NO_SURFACE
    private var encoder = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var texture = 0
    private var camera: SurfaceTexture? = null
    private var cameraSize = Size(1920, 1080)
    private var screenW = 0
    private var screenH = 0
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    @Volatile private var recorder: VlogRecorder? = null
    @Volatile private var front = true
    @Volatile private var turn = 0f
    @Volatile private var level = 0
    private var cameraFront = true      // the camera whose frames are arriving
    private var provider: ProcessCameraProvider? = null
    private var control: Camera? = null
    private var ready = false
    private var stopping = false
    private var countdown = 0
    private var startedAt = 0L
    private var pausedAt = 0L
    private var pausedFor = 0L
    private var lastBytes = 0L
    private var stalled = 0
    private var warned = false
    private var speed = 1

    private lateinit var status: TextView
    private lateinit var big: TextView
    private lateinit var mic: ProgressBar
    private lateinit var record: Button
    private lateinit var pause: Button
    private lateinit var prompter: ScrollView
    private lateinit var banner: LinearLayout
    private lateinit var auto: Button
    private var guarded = false
    private var before = 0L             // time already kept when this recording began

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) startCamera() else finish()
    }
    private val displays = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { readTurn() }
    }

    @Suppress("DEPRECATION")
    private fun readTurn() {
        turn = if (!wide) 0f else when (windowManager.defaultDisplay.rotation) { Surface.ROTATION_90 -> 1f; Surface.ROTATION_270 -> 2f; else -> 0f }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        readTurn()
        getSystemService(DisplayManager::class.java).registerDisplayListener(displays, ui)
        glThread.start(); gl = Handler(glThread.looper)
        gl.post { setupGl() }

        val white = Color.WHITE; val glass = 0xD92D3238.toInt()
        val view = SurfaceView(this)
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {}
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {
                gl.post {
                    if (screen == EGL14.EGL_NO_SURFACE) screen = window(h.surface)
                    screenW = w; screenH = ht
                }
            }
            override fun surfaceDestroyed(h: SurfaceHolder) {
                val done = java.util.concurrent.CountDownLatch(1)
                gl.post {
                    EGL14.eglMakeCurrent(display, pbuffer, pbuffer, egl)
                    EGL14.eglDestroySurface(display, screen); screen = EGL14.EGL_NO_SURFACE; done.countDown()
                }
                done.await()
            }
        })
        val words = ImageView(this).apply { setImageBitmap(overlay(prefs, outW, outH, this@FreeCameraActivity.words, footer = false)) }
        val grid = ThirdsView(this).apply { visibility = if (prefs.getInt("showGrid", 1) == 0) View.VISIBLE else View.GONE }
        status = label("", 13f, white).apply {
            gravity = Gravity.CENTER; setPadding(dp(18), dp(8), dp(18), dp(8)); setLineSpacing(dp(2).toFloat(), 1f)
            background = rounded(0x99000000.toInt(), 14)
        }
        big = label("", 56f, white, true).apply { setShadowLayer(24f, 0f, 4f, Color.BLACK) }
        val script = intent.getStringExtra("script").orEmpty()
        speed = prefs.getInt("speed", 0) + 1
        prompter = ScrollView(this).apply {
            setBackgroundColor(glass); visibility = if (script.isNotBlank() && prefs.getInt("showScript", 0) == 0) View.VISIBLE else View.GONE
            addView(label(script, 22f, white).apply { setPadding(dp(16), dp(8), dp(16), dp(80)) })
        }
        mic = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        fun btn(s: String, f: () -> Unit) = pill(s, glass, white, f)
        record = pill("Record", white, Color.BLACK) { tapRecord() }
        pause = btn("Pause") { togglePause() }
        auto = btn("") { chooseAutoPause() }
        banner = pausedCard()
        val flip = btn("Flip") { flipCamera() }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(prompter, -1, dp(if (wide) 70 else 130))
            addView(auto, LinearLayout.LayoutParams(-2, dp(40)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(4) })
            addView(mic, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(80), 0, dp(80), 0) })
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(24))
                for (b in listOf(pause, record, flip))
                    addView(b, LinearLayout.LayoutParams(dp(92), dp(52)).apply { setMargins(dp(4), 0, dp(4), 0) })
            })
        }
        // the camera area has exactly the shape of the saved picture
        val picture = object : FrameLayout(this) {
            override fun onMeasure(w: Int, h: Int) {
                val maxW = MeasureSpec.getSize(w); val maxH = MeasureSpec.getSize(h)
                val pw = minOf(maxW, maxH * outW / outH)
                super.onMeasure(MeasureSpec.makeMeasureSpec(pw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(pw * outH / outW, MeasureSpec.EXACTLY))
            }
        }.apply { addView(view, -1, -1); addView(grid, -1, -1); addView(words, -1, -1) }
        val root = FrameLayout(this).apply {
            setBackgroundColor(0xFF1C1F22.toInt())
            addView(picture, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(if (wide) 12 else 40) })
            addView(big, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(banner, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        setContentView(root)
        for (area in listOf(picture, view)) area.onTaps({ _, _ -> togglePause() }) { flipCamera() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (countdown > 0) cancelCountdown()
                stopRecording(false)      // kept as a paused recording
                finish()
            }
        })
        if (Build.VERSION.SDK_INT >= 29) getSystemService(PowerManager::class.java).addThermalStatusListener(mainExecutor, heat)
        refresh()
        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (need.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) startCamera() else ask.launch(need)
    }

    private val heat = PowerManager.OnThermalStatusChangedListener { s ->
        if (s >= PowerManager.THERMAL_STATUS_SEVERE) toast("Your phone is very hot. Take a break soon.")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun rounded(color: Int, corner: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = dp(corner).toFloat() }

    /** The card in the middle of the screen while paused. Taps go through it to the picture. */
    private fun pausedCard() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE
        setPadding(dp(32), dp(20), dp(32), dp(18))
        val icon = LinearLayout(context).apply {
            gravity = Gravity.CENTER; background = rounded(Color.WHITE, 26)
            repeat(2) { addView(View(context).apply { background = rounded(0xFF151719.toInt(), 2) },
                LinearLayout.LayoutParams(dp(6), dp(20)).apply { setMargins(dp(3), 0, dp(3), 0) }) }
        }
        addView(icon, LinearLayout.LayoutParams(dp(52), dp(52)).apply { bottomMargin = dp(8) })
        addView(label("Recording Paused", 18f, Color.WHITE, true).apply { setPadding(0, dp(4), 0, 0); setShadowLayer(12f, 0f, 2f, Color.BLACK); gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
        addView(label("Tap anywhere to continue", 13f, Color.WHITE).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8)); background = rounded(0x99000000.toInt(), 18); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8); gravity = Gravity.CENTER_HORIZONTAL })
    }

    /* ---- drawing ---- */

    private fun window(s: Surface) = EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0)

    private fun setupGl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
        val found = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            0x3142 /* recordable */, 1, EGL14.EGL_NONE), 0, found, 0, 1, IntArray(1), 0)
        config = found[0]
        egl = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        pbuffer = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, egl)
        program = GLES20.glCreateProgram()
        for ((type, src) in listOf(GLES20.GL_VERTEX_SHADER to VS, GLES20.GL_FRAGMENT_SHADER to FS)) {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src); GLES20.glCompileShader(s); GLES20.glAttachShader(program, s)
        }
        GLES20.glLinkProgram(program)
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0); texture = id[0]
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, texture)
        for (k in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(target, k, GLES20.GL_LINEAR)
        for (k in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(target, k, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun draw(st: SurfaceTexture) {
        if (st !== camera) return
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, egl)
        try { st.updateTexImage() } catch (e: Exception) { return }
        val matrix = FloatArray(16)
        st.getTransformMatrix(matrix)
        val upright = cameraSize.height.toFloat() / cameraSize.width
        val source = if (wide) 1f / upright else upright
        val dst = outW.toFloat() / outH
        var sx = if (source > dst) dst / source else 1f
        val sy = if (source > dst) 1f else source / dst
        if (cameraFront && !mirror) sx = -sx
        for (target in listOf(screen, encoder)) {
            if (target == EGL14.EGL_NO_SURFACE) continue
            val onScreen = target == screen
            val at = if (onScreen) 0L else recorder?.let { if (it.paused) null else it.timeInVideo(System.nanoTime()) } ?: continue
            EGL14.eglMakeCurrent(display, target, target, egl)
            GLES20.glViewport(0, 0, if (onScreen) screenW else outW, if (onScreen) screenH else outH)
            GLES20.glUseProgram(program)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            val a = GLES20.glGetAttribLocation(program, "p")
            GLES20.glEnableVertexAttribArray(a)
            GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "m"), 1, false, matrix, 0)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "s"), sx, sy)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "rot"), turn)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "k"), if (cameraFront) 1.25f else 1.12f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            if (!onScreen) EGLExt.eglPresentationTimeANDROID(display, target, at)
            EGL14.eglSwapBuffers(display, target)
        }
    }

    /* ---- camera ---- */

    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ provider = f.get(); bind() }, ContextCompat.getMainExecutor(this))
    }

    private fun flipCamera() { front = !front; bind() }

    @Suppress("DEPRECATION")
    private fun bind() {
        val p = provider ?: return
        p.unbindAll()
        val useFront = front
        val preview = Preview.Builder().setTargetResolution(if (wide) Size(1920, 1080) else Size(1080, 1920)).build()
        preview.setSurfaceProvider(ContextCompat.getMainExecutor(this)) { request ->
            gl.post {
                val size = request.resolution
                val st = SurfaceTexture(texture)
                st.setDefaultBufferSize(size.width, size.height)
                cameraSize = size
                cameraFront = useFront
                camera = st
                st.setOnFrameAvailableListener({ draw(it) }, gl)
                val surface = Surface(st)
                request.provideSurface(surface, ContextCompat.getMainExecutor(this)) { surface.release(); st.release() }
            }
        }
        try {
            control = p.bindToLifecycle(this, if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, preview)
            val e = control!!.cameraInfo.exposureState.exposureCompensationRange
            val light = prefs.getInt("exposure", 50) - 50
            control!!.cameraControl.setExposureCompensationIndex(if (light < 0) -light * e.lower / 50 else light * e.upper / 50)
            control!!.cameraControl.setLinearZoom(prefs.getInt("zoom", 0) / 100f)
            ready = true
        } catch (e: Exception) { toast("This camera could not start. Tap Flip.") }
        refresh()
    }

    /* ---- recording ---- */

    private val count = object : Runnable {
        override fun run() {
            if (--countdown > 0) { refresh(); ui.postDelayed(this, 1000) } else startRecording()
        }
    }

    private fun cancelCountdown() { ui.removeCallbacks(count); countdown = 0; refresh() }

    /** Pieces are filmed but not yet a video, and nothing is recording: shown as paused. */
    private val held get() = recorder == null && Session.pieces(this).isNotEmpty()

    /** The big button: Record, Stop (makes the video) or Make (makes the paused recording). */
    private fun tapRecord() {
        if (countdown > 0) return cancelCountdown()
        if (stopping) return
        if (recorder != null) return stopRecording(true)
        if (held) return makeNow()
        if (!ready || !enoughRoom()) return
        countdown = listOf(0, 3, 5, 10)[prefs.getInt("countdown", 1)]
        if (countdown == 0) startRecording() else { refresh(); ui.postDelayed(count, 1000) }
    }

    private fun enoughRoom() = (freeBytes() >= 1_000_000_000L).also { if (!it) toast("Not enough storage. Free at least 1 GB first.") }

    private fun makeNow() {
        val app = applicationContext
        Clips.work.execute { Session.make(app); ui.post { toast("Making your video"); refresh() } }
    }

    private fun startRecording() {
        val app = applicationContext
        val carried = Session.ms(app)
        Session.begin(app, layout, intent.getBooleanExtra("quick", false))
        // each finished piece is kept; three minutes of them become a video
        val part = { uri: android.net.Uri, name: String, ms: Long, full: Boolean ->
            Clips.work.execute { Session.add(app, Session.Piece(uri, name, ms), full) }
        }
        val r = try {
            VlogRecorder(app, outW, outH, "VlogCam-Free", VlogRecorder.VIDEO_BPS,
                { pcm, n, _ ->
                    var peak = 0
                    for (i in 0 until n - 1 step 32) peak = maxOf(peak, kotlin.math.abs((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 255)))
                    level = peak * 100 / 32768
                }, Clips.RAW, part, maxOf(Session.PART_MS - carried, 1000L) * 1000) { }
        } catch (e: Exception) { return toast("Recording could not start") }
        recorder = r
        Saver.cameraBusy = true
        before = carried
        startedAt = SystemClock.elapsedRealtime(); pausedFor = 0L; lastBytes = 0L; stalled = 0; warned = false
        gl.post { encoder = window(r.input) }
        ui.post(tick); ui.post(scroll); ui.post(armFirst)
        refresh()
    }

    /** The auto pause time starts with the first saved picture. */
    private val armFirst: Runnable = object : Runnable {
        override fun run() {
            val r = recorder ?: return
            if (!r.writing) ui.postDelayed(this, 30) else if (!r.paused) arm()
        }
    }

    private val autoPause = Runnable { recorder?.let { if (!it.paused) pauseNow() } }

    private fun arm() {
        ui.removeCallbacks(autoPause)
        val seconds = prefs.getInt("autoSeconds", 0)
        if (seconds > 0) ui.postDelayed(autoPause, seconds * 1000L)
    }

    private fun pauseNow() {
        val r = recorder ?: return
        if (stopping || !r.writing || r.paused) return
        r.pause(); pausedAt = SystemClock.elapsedRealtime()
        ui.removeCallbacks(scroll); ui.removeCallbacks(autoPause)
        refresh()
    }

    private fun resume() {
        if (stopping || !ready) return
        val r = recorder
        if (r == null) { if (held && enoughRoom()) startRecording(); return }
        if (!r.paused) return
        r.resume(); pausedFor += SystemClock.elapsedRealtime() - pausedAt
        ui.post(scroll); arm()
        refresh()
    }

    private fun togglePause() {
        if (countdown > 0) return cancelCountdown()
        val r = recorder
        if (r != null && !r.paused) pauseNow() else resume()
    }

    private fun chooseAutoPause() {
        val names = autoChoices.map { if (it == 0) "Off: real free filming" else "Pause every $it seconds" }.toTypedArray()
        android.app.AlertDialog.Builder(this).setTitle("Auto pause")
            .setSingleChoiceItems(names, maxOf(autoChoices.indexOf(prefs.getInt("autoSeconds", 0)), 0)) { dialog, i ->
                prefs.edit().putInt("autoSeconds", autoChoices[i]).apply()
                if (recorder?.paused == false) arm()
                dialog.dismiss(); refresh()
            }.show()
    }

    /** Closes the file being written. A video is made only when [make] is true or three minutes are reached. */
    private fun stopRecording(make: Boolean) {
        val r = recorder ?: return
        if (stopping) return
        stopping = true
        ui.removeCallbacks(tick); ui.removeCallbacks(scroll); ui.removeCallbacks(autoPause); ui.removeCallbacks(armFirst)
        level = 0; mic.progress = 0
        refresh()
        val app = applicationContext
        gl.post {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, egl)
            EGL14.eglDestroySurface(display, encoder); encoder = EGL14.EGL_NO_SURFACE
            Thread {
                r.stop()
                Saver.cameraBusy = false      // here, so it is cleared even if the screen is already closed
                Clips.work.execute {          // runs after the last piece has been added
                    if (make) Session.make(app)
                    ui.post { recorder = null; stopping = false; if (!isDestroyed) refresh() }
                }
            }.start()
        }
    }

    private val scroll: Runnable = object : Runnable {
        override fun run() { prompter.scrollBy(0, speed); ui.postDelayed(this, 40) }
    }

    private fun elapsed(): Long {
        val r = recorder ?: return 0L
        return (if (r.paused) pausedAt else SystemClock.elapsedRealtime()) - startedAt - pausedFor
    }

    private val tick: Runnable = object : Runnable {
        private var beats = 0
        override fun run() {
            val r = recorder ?: return
            mic.progress = level
            refresh()
            if (limit > 0 && before + elapsed() >= limit) return stopRecording(true)
            if (++beats % 4 == 0) {     // once a second
                val free = freeBytes()
                if (free < 500_000_000L) { toast("Storage is almost full. Recording stopped."); return stopRecording(true) }
                if (free < 2_000_000_000L && !warned) { warned = true; toast("Storage is getting low") }
                stalled = if (!r.paused && r.bytes == lastBytes) stalled + 1 else 0
                lastBytes = r.bytes
                if (stalled >= 8) { toast("The camera stopped saving. Recording stopped."); return stopRecording(false) }
            }
            ui.postDelayed(this, 250)
        }
    }

    private fun freeBytes() = filesDir.usableSpace

    private fun refresh() {
        val r = recorder
        val kept = held
        val paused = !stopping && (r?.paused == true || kept)
        // time left until the next video is made
        val filmed = if (r != null) before + elapsed() else Session.ms(this)
        var left = Session.PART_MS - filmed % Session.PART_MS
        if (limit > 0) left = minOf(left, maxOf(limit - filmed, 0L))
        val secs = (left + 999) / 1000
        status.text = if (stopping) "Saving your recording…"
            else "Free Film  |  Per 3 Minutes Saved\n%d:%02d left  |  %.1f GB free".format(secs / 60, secs % 60, freeBytes() / 1e9)
        big.text = if (countdown > 0) countdown.toString() else ""
        banner.visibility = if (paused && countdown == 0) View.VISIBLE else View.GONE
        record.text = if (countdown > 0) "Cancel" else if (r != null) "Stop" else if (kept) "Make" else "Record"
        record.isEnabled = !stopping && (ready || kept)
        pause.text = if (paused) "Resume" else "Pause"
        pause.alpha = if (r != null || kept) 1f else .45f
        val every = prefs.getInt("autoSeconds", 0)
        auto.text = if (every == 0) "Auto pause: Off" else "Auto pause: $every s"
        if (guarded != (r != null && !stopping)) { guarded = !guarded; guardSwipe(guarded) }
    }

    override fun onStop() {
        super.onStop()
        if (countdown > 0) cancelCountdown()
        stopRecording(false)          // minimized: keep it paused, make nothing
    }

    override fun onResume() {
        super.onResume()
        val app = applicationContext
        Session.prefs(this).registerOnSharedPreferenceChangeListener(changed)
        Clips.work.execute { Session.prune(app); ui.post { if (!isDestroyed) refresh() } }
    }

    override fun onPause() {
        super.onPause()
        Session.prefs(this).unregisterOnSharedPreferenceChangeListener(changed)
    }

    // the bar comes back after a dialog or a return to the app: hide it again
    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused && guarded) guardSwipe(true)
    }

    private val changed = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> ui.post { refresh() } }

    override fun onDestroy() {
        super.onDestroy()
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displays)
        if (Build.VERSION.SDK_INT >= 29) getSystemService(PowerManager::class.java).removeThermalStatusListener(heat)
        ui.removeCallbacksAndMessages(null)
        provider?.unbindAll()
        gl.post {
            camera = null
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, pbuffer)
            EGL14.eglDestroyContext(display, egl)
        }
        // the stop above is already queued, so it runs before the thread ends
        glThread.quitSafely()
    }
}
