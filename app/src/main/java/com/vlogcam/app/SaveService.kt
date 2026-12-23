package com.vlogcam.app

import android.app.*
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.widget.Toast
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.effect.*
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import com.google.common.collect.ImmutableList
import java.io.File

/** Joins saved jobs one at a time while the person keeps using the phone. A job is a folder of clips. */
class SaveService : Service() {
    private var busy = false
    private val failed = mutableSetOf<String>()
    private val ui = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    private fun note(text: String, ongoing: Boolean): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("save", "Saving videos", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, "save").setSmallIcon(R.drawable.icon).setContentTitle("Vlog Cam").setContentText(text).setOngoing(ongoing).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, note("Processing your vlog…", true), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (!busy) next()
        return START_STICKY
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun next() {
        val job = File(filesDir, "jobs").listFiles().orEmpty().sortedBy { it.name }
            .firstOrNull { File(it, "job.txt").exists() && it.name !in failed }
        if (job == null) { busy = false; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        busy = true
        try {
            val (layout, beautyLevel) = File(job, "job.txt").readText().split(',').map { it.toInt() }
            val w = if (layout == 1) 1920 else 1080; val h = if (layout == 1) 1080 else 1920
            val size = Presentation.createForWidthAndHeight(w, h, if (layout == 2) Presentation.LAYOUT_SCALE_TO_FIT else Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
            val art = OverlayEffect(ImmutableList.of<TextureOverlay>(BitmapOverlay.createStaticBitmapOverlay(BitmapFactory.decodeFile(File(job, "overlay.png").path))))
            val beauty = listOf(0f, .4f, .7f, 1f)[beautyLevel]
            val items = job.listFiles().orEmpty().filter { it.name.endsWith(".mp4") && it.name != "out.mp4" }.sortedBy { it.name }.map {
                val effects = mutableListOf<Effect>(Contrast(if (it.name.substringAfterLast('-').startsWith("f")) .12f else .06f))
                if (beauty > 0f) effects.add(BeautyEffect(beauty))
                effects.add(size); effects.add(art)
                EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(it))).setEffects(Effects(emptyList(), effects)).build()
            }
            val out = File(job, "out.mp4").apply { delete() }
            val encoders = DefaultEncoderFactory.Builder(this).setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(16_000_000).build()).build()
            Transformer.Builder(this).setEncoderFactory(encoders).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { store(job, out) }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { done(job, false) }
            }).build().start(Composition.Builder(listOf(EditedMediaItemSequence(items))).build(), out.path)
        } catch (e: Exception) { done(job, false) }
    }

    private fun store(job: File, file: File) = Thread {
        var uri: Uri? = null
        val ok = try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "VlogCam-${job.name}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/VlogCam")
            }
            uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
            contentResolver.openOutputStream(uri!!)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
            true
        } catch (e: Exception) { uri?.let { contentResolver.delete(it, null, null) }; false }
        ui.post { done(job, ok) }
    }.start()

    private fun done(job: File, ok: Boolean) {
        val message = if (ok) "Your vlog is saved in Movies/VlogCam" else "Could not save the vlog. Clips are kept and it retries when you reopen the app."
        if (ok) job.deleteRecursively() else failed.add(job.name)
        toast(message)
        getSystemService(NotificationManager::class.java).notify(2, note(message, false))
        next()
    }
}
