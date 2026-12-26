package com.vlogcam.app

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.*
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
        // a very hot phone films first and makes videos later
        if (getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            startForeground(1, note("Phone is hot. Waiting to make your video…", true), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            ui.postDelayed({ next() }, 60_000); return
        }
        try {
            val lines = File(job, "job.txt").readLines()
            val (layout, beautyLevel) = lines[0].split(',').map { it.toInt() }
            val inputs = lines.drop(1).map { it.split('\t') }.map { Clips.Input(Uri.parse(it[0]), it[1], it[2].toLong(), it[3].toLong()) }
                .filter { readable(it.uri) }
            // the clips were deleted from the phone's gallery: nothing left to make
            if (inputs.isEmpty()) { job.deleteRecursively(); next(); return }
            val w = if (layout == 1) 1920 else 1080; val h = if (layout == 1) 1080 else 1920
            val size = Presentation.createForWidthAndHeight(w, h, if (layout == 2) Presentation.LAYOUT_SCALE_TO_FIT else Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
            val art = OverlayEffect(ImmutableList.of<TextureOverlay>(BitmapOverlay.createStaticBitmapOverlay(BitmapFactory.decodeFile(File(job, "overlay.png").path))))
            val beauty = listOf(0f, .4f, .7f, 1f)[beautyLevel]
            val items = inputs.map {
                val effects = mutableListOf<Effect>()
                // free filming clips already had their contrast added while recording
                if (!it.name.startsWith("VlogCam-Free")) effects.add(Contrast(if (Regex("-fp?\\.mp4$").containsMatchIn(it.name)) .12f else .06f))
                if (beauty > 0f) effects.add(BeautyEffect(beauty))
                effects.add(size); effects.add(art)
                val media = MediaItem.Builder().setUri(it.uri)
                if (it.endMs > it.startMs) media.setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(it.startMs).setEndPositionMs(it.endMs).build())
                EditedMediaItem.Builder(media.build()).setEffects(Effects(emptyList(), effects)).build()
            }
            val out = File(job, "out.mp4").apply { delete() }
            val encoders = DefaultEncoderFactory.Builder(this).setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(16_000_000).build()).build()
            Transformer.Builder(this).setEncoderFactory(encoders).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { store(job, out, inputs) }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { done(job, false, exportException.errorCodeName) }
            }).build().start(Composition.Builder(listOf(EditedMediaItemSequence(items))).build(), out.path)
        } catch (e: Exception) { done(job, false, e.javaClass.simpleName) }
    }

    private fun readable(uri: Uri) = try { contentResolver.openFileDescriptor(uri, "r")!!.close(); true } catch (e: Exception) { false }

    private fun store(job: File, file: File, inputs: List<Clips.Input>) = Thread {
        var uri: Uri? = null
        val ok = try {
            check(file.length() > 0)
            uri = Saver.newVideo(this, "VlogCam-${job.name}.mp4")!!
            contentResolver.openOutputStream(uri!!)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
            Saver.publish(this, uri!!)
            true
        } catch (e: Exception) { uri?.let { contentResolver.delete(it, null, null) }; false }
        // the finished video is safely in the gallery: only now remove the clips it was made from
        if (ok) Clips.work.execute { inputs.forEach { Clips.delete(this, it.uri) } }
        ui.post { done(job, ok, "could not write the file") }
    }.start()

    private fun done(job: File, ok: Boolean, why: String) {
        // filming and encoding at once can be too much for a phone: try again when filming ends
        if (!ok && Saver.cameraBusy) { ui.postDelayed({ next() }, 20_000); return }
        val message = if (ok) "Your vlog is saved in Movies/VlogCam" else "Could not make a video ($why). The clips are kept in Unprocessed clips."
        if (ok) job.deleteRecursively() else { failed.add(job.name); job.deleteRecursively() }
        if (!Saver.cameraBusy) toast(message)
        getSystemService(NotificationManager::class.java).notify(2, note(message, false))
        next()
    }
}
