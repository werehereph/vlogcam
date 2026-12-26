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
        status = label("", 13f, white).apply { gravity = Gravity.CENTER; setBackgroundColor(glass); setPadding(dp(14), dp(6), dp(14), dp(6)) }
        big = label("", 56f, white, true).apply { setShadowLayer(24f, 0f, 4f, Color.BLACK) }
        val script = intent.getStringExtra("script").orEmpty()
        speed = prefs.getInt("speed", 0) + 1
        prompter = ScrollView(this).apply {
            setBackgroundColor(glass); visibility = if (script.isNotBlank() && prefs.getInt("showScript", 0) == 0) View.VISIBLE else View.GONE
            addView(label(script, 22f, white).apply { setPadding(dp(16), dp(8), dp(16), dp(80)) })
        }
        mic = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        fun btn(s: String, f: () -> Unit) = pill(s, glass, white, f)
        pause = btn("Pause") { togglePause() }
        record = pill("Record", white, Color.BLACK) { tapRecord() }
        val flip = btn("Flip") { flipCamera() }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(prompter, -1, dp(if (wide) 70 else 130))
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
            addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(if (wide) 46 else 56) })
            addView(big, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        setContentView(root)
        floatBack()
        for (area in listOf(picture, view)) area.onTaps({ _, _ -> if (countdown > 0) cancelCountdown() else togglePause() }) { flipCamera() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (countdown > 0) cancelCountdown()
                if (recorder != null) stopRecording()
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
        if (cameraFront) sx = -sx       // the front camera is saved like a mirror, as before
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

    private fun tapRecord() {
        if (countdown > 0) return cancelCountdown()
        if (recorder != null) return stopRecording()
        if (!ready || stopping) return
        if (freeBytes() < 1_000_000_000L) return toast("Not enough storage. Free at least 1 GB first.")
        countdown = listOf(0, 3, 5, 10)[prefs.getInt("countdown", 1)]
        if (countdown == 0) startRecording() else { refresh(); ui.postDelayed(count, 1000) }
    }

    private fun startRecording() {
        val app = applicationContext
        val art = overlay(prefs, outW, outH, words)
        val shape = layout
        val beauty = prefs.getInt("beauty", 0)
        // each finished part is queued at once and made into a video in the background
        val part = { uri: android.net.Uri, name: String ->
            Clips.work.execute {
                Clips.queue(app, Clips.newJob(app), shape, beauty, art, listOf(Clips.Input(uri, name)))
                Clips.start(app)
            }
        }
        val r = try {
            VlogRecorder(app, outW, outH, "VlogCam-Free", VlogRecorder.VIDEO_BPS,
                { pcm, n, _ ->
                    var peak = 0
                    for (i in 0 until n - 1 step 32) peak = maxOf(peak, kotlin.math.abs((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 255)))
                    level = peak * 100 / 32768
                }, Clips.RAW, part) { }
        } catch (e: Exception) { return toast("Recording could not start") }
        recorder = r
        Saver.cameraBusy = true
        startedAt = SystemClock.elapsedRealtime(); pausedFor = 0L; lastBytes = 0L; stalled = 0; warned = false
        gl.post { encoder = window(r.input) }
        prompter.scrollTo(0, 0)
        ui.post(tick); ui.post(scroll)
        refresh()
    }

    private fun togglePause() {
        val r = recorder ?: return
        if (stopping || !r.writing) return
        if (r.paused) { r.resume(); pausedFor += SystemClock.elapsedRealtime() - pausedAt; ui.post(scroll) }
        else { r.pause(); pausedAt = SystemClock.elapsedRealtime(); ui.removeCallbacks(scroll) }
        refresh()
    }

    private fun stopRecording() {
        val r = recorder ?: return
        if (stopping) return
        stopping = true
        ui.removeCallbacks(tick); ui.removeCallbacks(scroll)
        level = 0; mic.progress = 0
        refresh()
        gl.post {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, egl)
            EGL14.eglDestroySurface(display, encoder); encoder = EGL14.EGL_NO_SURFACE
            Thread {
                r.stop()
                Saver.cameraBusy = false      // here, so it is cleared even if the screen is already closed
                ui.post { recorder = null; stopping = false; if (!isDestroyed) refresh() }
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
            if (limit > 0 && elapsed() >= limit) return stopRecording()
            if (++beats % 4 == 0) {     // once a second
                val free = freeBytes()
                if (free < 500_000_000L) { toast("Storage is almost full. Recording stopped."); return stopRecording() }
                if (free < 2_000_000_000L && !warned) { warned = true; toast("Storage is getting low") }
                stalled = if (!r.paused && r.bytes == lastBytes) stalled + 1 else 0
                lastBytes = r.bytes
                if (stalled >= 8) { toast("The camera stopped saving. Recording stopped."); return stopRecording() }
            }
            ui.postDelayed(this, 250)
        }
    }

    private fun freeBytes() = filesDir.usableSpace

    private fun refresh() {
        val r = recorder
        val s = elapsed() / 1000
        val time = "%d:%02d".format(s / 60, s % 60)
        val line = when {
            stopping -> "Saving the last part…"
            r == null -> "Free filming: a video is saved every 3 minutes"
            r.paused -> "Paused, $time"
            else -> "Recording $time, part ${s / 180 + 1}"
        }
        status.text = "$line\n%.1f GB free".format(freeBytes() / 1e9)
        big.text = if (countdown > 0) countdown.toString() else ""
        record.text = if (countdown > 0) "Cancel" else if (r != null) "Stop" else "Record"
        record.isEnabled = ready && !stopping
        pause.text = if (r?.paused == true) "Resume" else "Pause"
        pause.alpha = if (r != null) 1f else .45f
    }

    override fun onStop() {
        super.onStop()
        if (countdown > 0) cancelCountdown()
        stopRecording()
    }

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
