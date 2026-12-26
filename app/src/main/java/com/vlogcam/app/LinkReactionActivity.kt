package com.vlogcam.app

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File

/** The linked video plays in its own web player while the front camera records your reaction. Only you are saved. */
class LinkReactionActivity : Screen() {
    companion object {
        fun youtubeId(url: String) = Regex("^https://(?:www\\.|m\\.)?(?:youtu\\.be/|youtube\\.com/(?:watch\\?(?:.*&)?v=|shorts/|live/|embed/))([A-Za-z0-9_-]{11})")
            .find(url)?.groupValues?.get(1)
    }
    private lateinit var web: WebView
    private lateinit var view: PreviewView
    private lateinit var button: Button
    private var capture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) startCamera() else finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cfg = JSONObject(intent.getStringExtra("cfg") ?: "{}")
        val url = intent.getStringExtra("url") ?: return finish()
        val wide = cfg.optString("layout", "p") != "p"
        if (wide) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = r.url.scheme != "https"
            }
            webChromeClient = WebChromeClient()
        }
        val id = youtubeId(url)
        if (id == null) web.loadUrl(url)
        else web.loadDataWithBaseURL("https://$packageName",
            "<body style='margin:0;background:#000'><iframe width='100%' height='100%' frameborder='0' referrerpolicy='strict-origin-when-cross-origin' allow='encrypted-media' src='https://www.youtube.com/embed/$id?playsinline=1'></iframe></body>",
            "text/html", "utf-8", null)
        view = PreviewView(this)
        button = Button(this).apply { text = "Record my reaction"; isEnabled = false }
        val me = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(TextView(context).apply { text = "Tap play on the video. Only your camera is saved."; gravity = Gravity.CENTER })
            addView(button)
        }
        setContentView(LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(web, LinearLayout.LayoutParams(if (wide) 0 else -1, if (wide) -1 else 0, if (wide) 2f else 1f))
            addView(me, LinearLayout.LayoutParams(if (wide) 0 else -1, if (wide) -1 else 0, 1f))
        })
        button.setOnClickListener { if (recording == null) record(cfg) else recording?.stop() }
        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) startCamera() else permissions.launch(needed)
    }

    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            val mirror = getSharedPreferences("vlog", MODE_PRIVATE).getInt("mirror", 0) == 0
            val vc = VideoCapture.Builder(Recorder.Builder().setQualitySelector(
                QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD))).build())
                .setMirrorMode(if (mirror) androidx.camera.core.MirrorMode.MIRROR_MODE_ON_FRONT_ONLY else androidx.camera.core.MirrorMode.MIRROR_MODE_OFF).build()
            view.implementationMode = androidx.camera.view.PreviewView.ImplementationMode.COMPATIBLE
            view.scaleX = if (mirror) 1f else -1f
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
            try {
                f.get().bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, vc)
                capture = vc; button.isEnabled = true
            } catch (e: Exception) { Toast.makeText(this, "This camera is not available", Toast.LENGTH_LONG).show() }
        }, ContextCompat.getMainExecutor(this))
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun record(cfg: JSONObject) {
        val vc = capture ?: return
        val app = applicationContext
        val file = File(cacheDir, "link-take.mp4").apply { delete() }
        view.display?.let { vc.targetRotation = it.rotation }
        recording = vc.output.prepareRecording(this, FileOutputOptions.Builder(file).build()).withAudioEnabled()
            .start(ContextCompat.getMainExecutor(this)) { ev ->
                if (ev is VideoRecordEvent.Finalize) {
                    recording = null
                    button.text = "Record my reaction"
                    if (file.length() > 0 && ev.recordingStats.recordedDurationNanos > 500_000_000L) {
                        // the saver adds your text and handle in the background
                        val ms = ev.recordingStats.recordedDurationNanos / 1_000_000 - 100
                        Toast.makeText(app, "Saving your reaction. Keep the app open.", Toast.LENGTH_LONG).show()
                        StoryJoiner(app, JSONObject(cfg.toString()).put("out", "link.mp4")).join(listOf(Clip(android.net.Uri.fromFile(file), ms, true, 0L, ms))) { out ->
                            Toast.makeText(app, if (out != null) "Reaction saved" else "Could not save the reaction", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        button.text = "Stop"
    }

    override fun onStart() { super.onStart(); Saver.cameraBusy = true; if (::web.isInitialized) web.onResume() }
    override fun onStop() {
        super.onStop()
        recording?.stop()
        Saver.cameraBusy = false
        if (::web.isInitialized) web.onPause()
    }
    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }
}
