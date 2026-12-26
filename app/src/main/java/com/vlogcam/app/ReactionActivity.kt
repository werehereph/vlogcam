package com.vlogcam.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.*
import android.media.*
import android.net.Uri
import android.opengl.*
import android.opengl.Matrix
import android.os.*
import android.util.Size
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val RVS = "attribute vec2 p; uniform mat4 m; uniform vec2 s; uniform float flip; uniform float rot; varying vec2 v; varying vec2 q; void main(){ gl_Position=vec4(p,0.,1.); q=p; vec2 t=p*.5*s+.5; vec2 c=t-.5; if(rot>.5&&rot<1.5) t=vec2(c.y,-c.x)+.5; else if(rot>1.5) t=vec2(-c.y,c.x)+.5; if(flip>.5) t.y=1.-t.y; v=(m*vec4(t,0.,1.)).xy; }"
// round > 0 cuts the picture into a circle with a white rim (round is the size of one pixel)
private const val RFS_CAM = "#extension GL_OES_EGL_image_external : require\nprecision mediump float; uniform samplerExternalOES x; uniform float k; uniform float round; varying vec2 v; varying vec2 q; void main(){ vec4 c=texture2D(x,v); if(round>0.){ float d=length(q); c.rgb=mix(c.rgb,vec3(1.),smoothstep(.93-round,.93+round,d)); c*=1.-smoothstep(1.-2.*round,1.,d); } gl_FragColor=c;  gl_FragColor.rgb = clamp((gl_FragColor.rgb - 0.5) * k + 0.5, 0.0, 1.0); }"
private const val RFS_TXT = "precision mediump float; uniform sampler2D x; varying vec2 v; void main(){ gl_FragColor=texture2D(x,v); }"

/** Rectangle in the saved frame, measured from the bottom left corner as OpenGL does. */
private class Box(val x: Int, val y: Int, val w: Int, val h: Int)

/**
 * Reaction video: the picked video plays while the front camera records you, and both are saved as one file.
 * Upright: stacked (video on top) or your face in a circle. Sideways: side by side or the circle.
 */
open class ReactionActivity : ComponentActivity() {
    private val gl = HandlerThread("react-gl").apply { start() }
    private val glHandler by lazy { Handler(gl.looper) }
    private val ui = Handler(Looper.getMainLooper())
    private var display = EGL14.EGL_NO_DISPLAY
    private var egl = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var pbuffer = EGL14.EGL_NO_SURFACE
    private var screen = EGL14.EGL_NO_SURFACE
    private var encoder = EGL14.EGL_NO_SURFACE
    private var screenW = 0
    private var screenH = 0
    private var camProg = 0
    private var txtProg = 0
    private var camTex = 0
    private var videoTex = 0
    private var txtTex = 0
    private var liveTex = 0
    private var camera: SurfaceTexture? = null
    private var cameraSize = Size(1920, 1080)
    private var video: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    private var videoFrame = false              // a new video frame is waiting (drawing thread only)
    private var videoShown = false
    private val videoMatrix = FloatArray(16)
    @Volatile private var videoAspect = 16f / 9f
    @Volatile private var faceOnly = false

    private var player: MediaPlayer? = null
    private var prepared = false
    private var ended = false
    private var pausedByUser = false
    private var speed = 1f
    @Volatile private var clock: VideoClock? = null
    @Volatile private var sound: VideoSound? = null
    private var soundReady = false
    @Volatile private var headphones = false
    @Volatile private var destroyed = false

    @Volatile private var recorder: VlogRecorder? = null
    private var pausedMs = 0L
    private var pausedAt = 0L
    private var provider: ProcessCameraProvider? = null
    private var cameraReady = false
    private var useFront = true
    private var countdown = 0
    private var startMs = 0L
    private var saved = 0
    private var stopping = false
    private var landscape = false
    private var pip = false
    private var outW = 1080
    private var outH = 1920
    @Volatile private var disp = 0              // 0 upright, 1 phone turned left, 2 phone turned right

    private val displayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { disp = readDisp() }
    }
    private val deviceListener = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { findHeadphones() }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { findHeadphones() }
    }

    @Suppress("DEPRECATION")
    private fun readDisp(): Int = when (windowManager.defaultDisplay.rotation) {
        Surface.ROTATION_90 -> 1
        Surface.ROTATION_270 -> 2
        else -> 0
    }

    private lateinit var cfg: JSONObject
    private lateinit var status: TextView
    private lateinit var big: TextView          // the 3, 2, 1 and the "paused" note, on screen only
    private lateinit var recordBtn: Button
    private lateinit var faceBtn: Button
    private lateinit var speedBtn: Button
    private lateinit var pauseBtn: Button
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) startCamera() else finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (uri == null) { finish(); return }
        Saver.cameraBusy = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_MUSIC
        cfg = JSONObject(intent.getStringExtra("cfg") ?: "{}")
        landscape = cfg.optString("layout", "p") != "p"
        pip = cfg.optString("react") == "pip"
        outW = if (!landscape) 1080 else if (pip) 1920 else 3840
        outH = if (!landscape) 1920 else 1080
        disp = readDisp()
        (getSystemService(DISPLAY_SERVICE) as android.hardware.display.DisplayManager).registerDisplayListener(displayListener, ui)
        (getSystemService(AUDIO_SERVICE) as AudioManager).registerAudioDeviceCallback(deviceListener, ui)
        findHeadphones()

        val view = SurfaceView(this)
        // one tap pauses or resumes, two taps flip the camera, also while recording
        view.onTaps({ _, _ -> if (recorder != null) toggleRecordingPause() else togglePause() }) { useFront = !useFront; bind() }
        status = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f; gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#99000000")); setPadding(24, 12, 24, 12)
        }
        big = TextView(this).apply {
            setTextColor(Color.WHITE); gravity = Gravity.CENTER; setShadowLayer(16f, 0f, 4f, Color.BLACK)
        }
        fun button(label: String) = Button(this).apply { text = label; minWidth = 0; minimumWidth = 0 }
        val close = button(cfg.optString("close", "Close"))
        faceBtn = button("Face only")
        speedBtn = button("Speed 1x")
        recordBtn = button(cfg.optString("record", "Record")).apply { isEnabled = false }
        pauseBtn = button("Pause").apply { visibility = View.GONE }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            if (landscape) orientation = LinearLayout.VERTICAL
            // every button the same size
            for (b in if (landscape) listOf(recordBtn, pauseBtn, faceBtn, speedBtn, close) else listOf(close, faceBtn, speedBtn, pauseBtn, recordBtn)) {
                b.isAllCaps = false; b.textSize = 12f; b.setPadding(0, 0, 0, 0)
                addView(b, LinearLayout.LayoutParams(dp(if (landscape) 96 else 76), dp(if (landscape) 48 else 52)).apply { setMargins(dp(3), dp(2), dp(3), dp(2)) })
            }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            if (!landscape) { addView(status, LinearLayout.LayoutParams(-2, -2)); addView(row) } else addView(row)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view, FrameLayout.LayoutParams(-1, -1))
            addView(big, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            if (landscape) {
                addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = 16 })
                addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = 48 })
            } else addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = 80 })
        })

        glHandler.post {
            setupGl()
            val s = videoSurface!!
            ui.post { if (!destroyed) openPlayer(uri, s) }
        }
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {}
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {
                glHandler.post {
                    if (screen == EGL14.EGL_NO_SURFACE) screen = window(h.surface)
                    screenW = w; screenH = ht
                }
            }
            override fun surfaceDestroyed(h: SurfaceHolder) {
                val done = java.util.concurrent.CountDownLatch(1)
                glHandler.post {
                    EGL14.eglMakeCurrent(display, pbuffer, pbuffer, egl)
                    EGL14.eglDestroySurface(display, screen); screen = EGL14.EGL_NO_SURFACE; done.countDown()
                }
                done.await()
            }
        })

        Thread {
            val s = VideoSound.load(applicationContext, uri) { destroyed }
            ui.post { sound = s; soundReady = true; refresh() }
        }.start()

        recordBtn.setOnClickListener {
            when {
                countdown > 0 -> cancelCountdown()
                recorder == null -> startCountdown()
                else -> stopRecording(false)
            }
        }
        pauseBtn.setOnClickListener { toggleRecordingPause() }
        faceBtn.setOnClickListener { faceOnly = !faceOnly; refresh() }
        speedBtn.setOnClickListener { speed = if (speed == 1f) 0.5f else 1f; applySpeed(); refresh() }
        close.setOnClickListener { if (recorder == null) finish() else stopRecording(true) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (recorder == null) finish() else Toast.makeText(this@ReactionActivity, "Tap Stop first", Toast.LENGTH_SHORT).show()
            }
        })
        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) startCamera() else permissions.launch(needed)
        ui.post(ticker)
    }

    /* ---- the picked video ---- */

    private fun openPlayer(uri: Uri, surface: Surface) {
        val p = MediaPlayer()
        player = p
        try {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            p.setDataSource(this, uri)
            p.setSurface(surface)
            p.setOnPreparedListener {
                prepared = true
                if (p.videoWidth > 0 && p.videoHeight > 0) videoAspect = p.videoWidth.toFloat() / p.videoHeight
                p.seekTo(1L, MediaPlayer.SEEK_CLOSEST)      // shows the first frame before starting
                refresh()
            }
            p.setOnCompletionListener { ended = true; clock = null; refresh() }
            p.setOnErrorListener { _, _, _ -> cannotPlay(); true }
            p.prepareAsync()
        } catch (e: Exception) { cannotPlay() }
    }

    private fun cannotPlay() {
        Toast.makeText(this, "This video cannot be played. Please choose another one.", Toast.LENGTH_LONG).show()
        if (recorder == null) finish() else stopRecording(true)
    }

    private fun playVideo() {
        val p = player ?: return
        pausedByUser = false; ended = false
        p.start()
        applySpeed()
        refresh()
    }

    private fun pauseVideo() {
        clock = null
        try { if (player?.isPlaying == true) player?.pause() } catch (e: Exception) { }
    }

    private fun applySpeed() {
        val p = player ?: return
        // setting a speed on a paused player would start it, so only do it while playing
        try { if (p.isPlaying) p.playbackParams = p.playbackParams.setSpeed(speed).setPitch(1f) } catch (e: Exception) { }
    }

    private fun togglePause() {
        if (recorder == null || recorder?.paused == true || stopping || !prepared || player == null) return
        if (ended || recorder?.writing != true) return
        if (pausedByUser) playVideo() else { pausedByUser = true; pauseVideo(); refresh() }
    }

    /** Keeps track of where the video is, so its sound can be mixed in at the right place. */
    private val follow = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && recorder != null) {
                clock = try {
                    val t = p.timestamp
                    if (p.isPlaying && t != null) VideoClock(t.anchorMediaTimeUs, t.anchorSystemNanoTime, t.mediaClockRate) else null
                } catch (e: Exception) { null }
                ui.postDelayed(this, 40)
            }
        }
    }

    private fun findHeadphones() {
        val types = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 /* Bluetooth LE headset */)
        headphones = (getSystemService(AUDIO_SERVICE) as AudioManager).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in types }
    }

    /* ---- drawing ---- */

    private fun window(s: Surface) = EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0)

    private fun program(fs: String): Int {
        val p = GLES20.glCreateProgram()
        for ((type, src) in listOf(GLES20.GL_VERTEX_SHADER to RVS, GLES20.GL_FRAGMENT_SHADER to fs)) {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src); GLES20.glCompileShader(s); GLES20.glAttachShader(p, s)
        }
        GLES20.glLinkProgram(p)
        return p
    }

    private fun newTexture(target: Int): Int {
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0); GLES20.glBindTexture(target, id[0])
        for (k in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(target, k, GLES20.GL_LINEAR)
        for (k in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(target, k, GLES20.GL_CLAMP_TO_EDGE)
        return id[0]
    }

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
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        camProg = program(RFS_CAM); txtProg = program(RFS_TXT)
        camTex = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        videoTex = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        val st = SurfaceTexture(videoTex)
        st.setOnFrameAvailableListener({ videoFrame = true }, glHandler)
        video = st; videoSurface = Surface(st)
        val art = OverlayArt(cfg, Typeface.createFromAsset(assets, "fonts/Poppins-SemiBold.ttf"))
        val text = cfg.optString("text").trim()
        val style = if (landscape) "w" else "p"
        txtTex = newTexture(GLES20.GL_TEXTURE_2D)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, art.frame(outW, outH, text, true, style), 0)
        liveTex = newTexture(GLES20.GL_TEXTURE_2D)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, art.frame(outW, outH, text, false, style), 0)
    }

    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({ provider = f.get(); bind() }, ContextCompat.getMainExecutor(this))
    }

    @Suppress("DEPRECATION")
    private fun bind() {
        val p = provider ?: return
        p.unbindAll()
        val preview = Preview.Builder().setTargetResolution(if (landscape) Size(1920, 1080) else Size(1080, 1920)).build()
        preview.setSurfaceProvider(ContextCompat.getMainExecutor(this)) { request ->
            glHandler.post {
                val size = request.resolution
                val st = SurfaceTexture(camTex)
                st.setDefaultBufferSize(size.width, size.height)
                cameraSize = Size(size.width, size.height)
                camera = st
                st.setOnFrameAvailableListener({ draw(it) }, glHandler)
                val surface = Surface(st)
                request.provideSurface(surface, ContextCompat.getMainExecutor(this)) { surface.release(); st.release() }
            }
        }
        try {
            val wanted = if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            val front = if (p.hasCamera(wanted)) wanted else if (useFront) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            p.bindToLifecycle(this, front, preview)
            cameraReady = true; refresh()
        } catch (e: Exception) { finish() }
    }

    private fun pass(prog: Int, target: Int, tex: Int, m: FloatArray, sx: Float, sy: Float, flip: Float, turn: Float = 0f, round: Float = 0f) {
        GLES20.glUseProgram(prog)
        GLES20.glBindTexture(target, tex)
        val a = GLES20.glGetAttribLocation(prog, "p")
        GLES20.glEnableVertexAttribArray(a)
        GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "m"), 1, false, m, 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "s"), sx, sy)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "flip"), flip)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "rot"), turn)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "round"), round)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "k"), if (tex == camTex) 1.25f else 1.06f)   // contrast: more for your face
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** The whole picture inside the area, nothing cut off. */
    private fun fit(aspect: Float, area: Box): Box {
        val w = minOf(area.w, (area.h * aspect).toInt())
        val h = minOf(area.h, (area.w / aspect).toInt())
        return Box(area.x + (area.w - w) / 2, area.y + (area.h - h) / 2, w, h)
    }

    private fun videoArea() = when {
        pip -> Box(0, 0, outW, outH)
        landscape -> Box(0, 0, outW / 2, outH)
        else -> Box(0, outH / 2, outW, outH / 2)        // top half
    }

    private fun faceArea(): Box {
        if (!pip) return if (landscape) Box(outW / 2, 0, outW / 2, outH) else Box(0, 0, outW, outH / 2)
        val unit = minOf(outW, outH)
        val d = (unit * 0.32f).toInt()
        val margin = (unit * 0.04f).toInt()
        // sideways: top right, clear of the text at the bottom. Upright: bottom left, above the handle.
        return if (landscape) Box(outW - d - margin, outH - d - margin, d, d) else Box(margin, (outH * 0.1f).toInt(), d, d)
    }

    private fun draw(st: SurfaceTexture) {
        if (st !== camera) return
        val matrix = FloatArray(16)
        val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, egl)
        try { st.updateTexImage() } catch (e: Exception) { return }
        st.getTransformMatrix(matrix)
        if (videoFrame) {
            videoFrame = false
            try { video?.updateTexImage(); video?.getTransformMatrix(videoMatrix); videoShown = true } catch (e: Exception) { }
        }
        val turn = if (landscape) when (disp) { 1 -> 1f; 2 -> 2f; else -> 0f } else 0f
        val upright = cameraSize.height.toFloat() / cameraSize.width
        val source = if (landscape) 1f / upright else upright

        // the camera fills its area, cutting the edges that do not fit
        fun face(area: Box, round: Float) {
            val dst = area.w.toFloat() / area.h
            var sx = if (source > dst) dst / source else 1f
            val sy = if (source > dst) 1f else source / dst
            if (useFront && getSharedPreferences("vlog", MODE_PRIVATE).getInt("mirror", 0) == 1) sx = -sx
            GLES20.glViewport(area.x, area.y, area.w, area.h)
            pass(camProg, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex, matrix, sx, sy, 0f, turn, round)
        }

        for (target in listOf(screen, encoder)) {
            if (target == EGL14.EGL_NO_SURFACE) continue
            val onScreen = target == screen
            // while paused nothing is sent to the encoder
            val at = if (onScreen) 0L else recorder?.let { if (it.paused) null else it.timeInVideo(System.nanoTime()) } ?: continue
            EGL14.eglMakeCurrent(display, target, target, egl)
            val preview = onScreen && faceOnly && encoder == EGL14.EGL_NO_SURFACE
            var scale = 1f
            var left = 0
            var bottom = 0
            if (onScreen) {
                scale = minOf(screenW.toFloat() / outW, screenH.toFloat() / outH)
                left = (screenW - (outW * scale).toInt()) / 2
                bottom = (screenH - (outH * scale).toInt()) / 2
            }
            fun place(b: Box) = Box(left + (b.x * scale).toInt(), bottom + (b.y * scale).toInt(), (b.w * scale).toInt(), (b.h * scale).toInt())
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glViewport(0, 0, if (onScreen) screenW else outW, if (onScreen) screenH else outH)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            if (preview) face(Box(0, 0, screenW, screenH), 0f)
            else {
                if (videoShown) {
                    val v = place(fit(videoAspect, videoArea()))
                    GLES20.glViewport(v.x, v.y, v.w, v.h)
                    pass(camProg, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex, videoMatrix, 1f, 1f, 0f)
                }
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                val f = place(faceArea())
                face(f, if (pip) 2f / maxOf(f.w, 1) else 0f)
                val all = place(Box(0, 0, outW, outH))
                GLES20.glViewport(all.x, all.y, all.w, all.h)
                pass(txtProg, GLES20.GL_TEXTURE_2D, if (onScreen) liveTex else txtTex, identity, 1f, 1f, 1f)
            }
            if (!onScreen) EGLExt.eglPresentationTimeANDROID(display, target, at)
            EGL14.eglSwapBuffers(display, target)
        }
    }

    /* ---- recording ---- */

    private val count = object : Runnable {
        override fun run() {
            countdown--
            if (countdown > 0) { refresh(); ui.postDelayed(this, 1000) } else startRecording()
        }
    }

    private fun startCountdown() {
        if (freeBytes() <= 0) { Toast.makeText(this, cfg.optString("full", "Not enough storage"), Toast.LENGTH_LONG).show(); return }
        faceOnly = false
        ended = false; pausedByUser = false
        player?.seekTo(0L, MediaPlayer.SEEK_CLOSEST)
        countdown = 3
        refresh()
        ui.postDelayed(count, 1000)
    }

    private fun cancelCountdown() { ui.removeCallbacks(count); countdown = 0; refresh() }

    private fun newRecorder(w: Int, h: Int) = VlogRecorder(
        applicationContext, w, h, "VlogCam-Reaction",
        if (w > 1920) 20_000_000 else VlogRecorder.VIDEO_BPS,
        // without headphones the microphone already hears the video, adding it again would echo
        { pcm, n, ns -> val c = clock; if (c != null && headphones) sound?.mixInto(pcm, n, ns, VlogRecorder.RATE, c) },
    ) { number -> ui.post { saved = number } }

    private fun startRecording() {
        val r = try { newRecorder(outW, outH) } catch (e: Exception) {
            // some phones cannot encode the very wide side by side picture, so save it a size smaller
            if (outW <= 1920) null else try {
                newRecorder(2560, 720).also { glHandler.post { shrink() } }
            } catch (e2: Exception) { null }
        }
        if (r == null) { Toast.makeText(this, "Recording could not start", Toast.LENGTH_LONG).show(); refresh(); return }
        recorder = r; saved = 0; startMs = SystemClock.elapsedRealtime(); pausedMs = 0L
        glHandler.post { encoder = window(r.input) }
        refresh()
        ui.post(follow)
        // start the video once the file is really being written, so its first second is not lost
        val asked = SystemClock.elapsedRealtime()
        ui.post(object : Runnable {
            override fun run() {
                if (recorder !== r || stopping) return
                if (r.writing || SystemClock.elapsedRealtime() - asked > 2000) playVideo() else ui.postDelayed(this, 30)
            }
        })
    }

    /** Pauses or resumes the recording, and the picked video with it. */
    private fun toggleRecordingPause() {
        val r = recorder ?: return
        if (stopping || !r.writing) return
        if (r.paused) {
            pausedMs += SystemClock.elapsedRealtime() - pausedAt
            r.resume()
            if (!ended && !pausedByUser) playVideo()     // a video you paused yourself stays paused
        } else {
            pausedAt = SystemClock.elapsedRealtime()
            r.pause()
            pauseVideo()
        }
        refresh()
    }

    /** Drawing thread: switches to the smaller side by side size. */
    private fun shrink() {
        outW = 2560; outH = 720
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, egl)
        val art = OverlayArt(cfg, Typeface.createFromAsset(assets, "fonts/Poppins-SemiBold.ttf"))
        for ((tex, footer) in listOf(txtTex to true, liveTex to false)) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, art.frame(outW, outH, cfg.optString("text").trim(), footer, "w"), 0)
        }
    }

    private fun stopRecording(thenClose: Boolean) {
        val r = recorder ?: return
        if (stopping) return
        stopping = true
        pauseVideo()
        refresh()
        glHandler.post {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, egl)
            EGL14.eglDestroySurface(display, encoder); encoder = EGL14.EGL_NO_SURFACE
            Thread {
                r.stop()
                ui.post {
                    recorder = null; stopping = false; ended = false; pausedByUser = false
                    if (thenClose) finish()
                    else if (!destroyed) { try { player?.seekTo(0L, MediaPlayer.SEEK_CLOSEST) } catch (e: Exception) { }; refresh() }
                }
            }.start()
        }
    }

    /* ---- what the screen says ---- */

    private fun freeBytes() = StatFs(Environment.getExternalStorageDirectory().path).availableBytes - 500_000_000L

    private fun refresh() {
        if (destroyed) return
        recordBtn.isEnabled = !stopping && cameraReady && prepared && soundReady
        recordBtn.text = when {
            countdown > 0 -> "Cancel"
            recorder != null -> cfg.optString("stop", "Stop")
            else -> cfg.optString("record", "Record")
        }
        faceBtn.text = if (faceOnly) "Show video" else "Face only"
        faceBtn.visibility = if (recorder == null) View.VISIBLE else View.GONE     // makes room for Pause
        faceBtn.isEnabled = countdown == 0
        pauseBtn.visibility = if (recorder == null) View.GONE else View.VISIBLE
        pauseBtn.isEnabled = !stopping && recorder?.writing == true
        pauseBtn.text = if (recorder?.paused == true) "Resume" else "Pause"
        speedBtn.text = if (speed == 1f) "Speed 1x" else "Speed 0.5x"
        big.textSize = if (countdown > 0) 110f else 20f
        big.text = when {
            countdown > 0 -> countdown.toString()
            recorder?.paused == true && !stopping -> "Recording paused"
            recorder != null && !stopping && pausedByUser -> "Video paused\nTap to play"
            else -> ""
        }
        val tip = if (headphones) "Headphones on" else "Use headphones to avoid echo"
        val r = recorder
        status.text = when {
            !prepared || !soundReady -> "Getting your video ready..."
            r == null -> tip
            else -> {
                val now = SystemClock.elapsedRealtime()
                val secs = (now - startMs - pausedMs - (if (r.paused) now - pausedAt else 0L)) / 1000
                val note = if (ended) "Video finished. Tap Stop when you are done." else "Tap the screen to pause the video"
                String.format("%s %d:%02d  |  %s %d\n%s", if (r.paused) "PAUSED" else "REC", secs / 60, secs % 60, cfg.optString("parts", "Saved parts:"), saved, note)
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            if (recorder != null && freeBytes() <= 0) stopRecording(false)
            ui.postDelayed(this, 500)
        }
    }

    // leaving the app ends the recording, and what was captured is saved
    override fun onStop() {
        super.onStop()
        Saver.cameraBusy = false
        if (countdown > 0) cancelCountdown()
        pauseVideo()
        stopRecording(false)
    }
    override fun onStart() { super.onStart(); if (!isFinishing) Saver.cameraBusy = true }

    override fun onDestroy() {
        destroyed = true
        ui.removeCallbacksAndMessages(null)
        try { (getSystemService(DISPLAY_SERVICE) as android.hardware.display.DisplayManager).unregisterDisplayListener(displayListener) } catch (e: Exception) { }
        try { (getSystemService(AUDIO_SERVICE) as AudioManager).unregisterAudioDeviceCallback(deviceListener) } catch (e: Exception) { }
        try { player?.release() } catch (e: Exception) { }
        player = null
        glHandler.post { videoSurface?.release(); video?.release() }
        gl.quitSafely()
        super.onDestroy()
    }
}
