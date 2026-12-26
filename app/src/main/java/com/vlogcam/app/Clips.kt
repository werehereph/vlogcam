package com.vlogcam.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.util.concurrent.Executors

/** Raw clips live in the gallery (Movies/VlogCam/Clips) until a video is made from them. */
object Clips {
    const val RAW = "Movies/VlogCam/Clips"
    const val DONE = "Movies/VlogCam"
    /** One thread, so a copy, a removal and a save always happen in the order they were asked for. */
    val work = Executors.newSingleThreadExecutor()

    class Item(val uri: Uri, val name: String, val ms: Long, val width: Int, val height: Int, val added: Long)
    class Input(val uri: Uri, val name: String, val startMs: Long = 0L, val endMs: Long = 0L)

    fun list(c: Context, folder: String): List<Item> {
        val out = ArrayList<Item>()
        val cols = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH, MediaStore.Video.Media.HEIGHT, MediaStore.Video.Media.DATE_ADDED)
        c.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cols,
            "${MediaStore.Video.Media.RELATIVE_PATH}=?", arrayOf("$folder/"), "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use {
            while (it.moveToNext()) out.add(Item(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it.getLong(0)),
                it.getString(1) ?: "", it.getLong(2), it.getInt(3), it.getInt(4), it.getLong(5)))
        }
        return out
    }

    private fun map(c: Context) = c.getSharedPreferences("gallery", Context.MODE_PRIVATE)

    /** Puts a copy of a privately recorded clip in the gallery. Call on [work]. Null if it could not be copied. */
    fun export(c: Context, f: File): Uri? {
        map(c).getString(f.name, null)?.let { return Uri.parse(it) }
        var uri: Uri? = null
        return try {
            uri = c.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "VlogCam-Shot-${f.name}")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, RAW)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            })!!
            c.contentResolver.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
            Saver.publish(c, uri)
            map(c).edit().putString(f.name, uri.toString()).commit()
            uri
        } catch (e: Exception) { uri?.let { c.contentResolver.delete(it, null, null) }; null }
    }

    /** Retake or cancel: the gallery copy of a private clip goes too. */
    fun forget(c: Context, name: String) = work.execute {
        val uri = map(c).getString(name, null) ?: return@execute
        try { c.contentResolver.delete(Uri.parse(uri), null, null) } catch (e: Exception) { }
        map(c).edit().remove(name).commit()
    }

    /** Deletes a gallery clip, and the private original if the camera still holds one. */
    fun delete(c: Context, uri: Uri) {
        try { c.contentResolver.delete(uri, null, null) } catch (e: Exception) { }
        for ((name, value) in map(c).all) if (value == uri.toString()) {
            c.filesDir.listFiles().orEmpty().filter { it.isDirectory && it.name != "jobs" }.forEach { File(it, name).delete() }
            map(c).edit().remove(name).commit()
        }
    }

    /** Queues one video to be made. job.txt is written last, so a half written job is never picked up. */
    fun queue(c: Context, dir: File, layout: Int, beauty: Int, art: Bitmap, inputs: List<Input>) {
        dir.mkdirs()
        File(dir, "overlay.png").outputStream().use { art.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val text = "$layout,$beauty\n" + inputs.joinToString("\n") { "${it.uri}\t${it.name}\t${it.startMs}\t${it.endMs}" }
        File(dir, "job.tmp").writeText(text)
        File(dir, "job.tmp").renameTo(File(dir, "job.txt"))
    }

    fun newJob(c: Context) = File(c.filesDir, "jobs/${System.currentTimeMillis()}")

    /** Starts making queued videos. If Android refuses (app in the background) it starts when the app is reopened. */
    fun start(c: Context) { try { c.startForegroundService(Intent(c, SaveService::class.java)) } catch (e: Exception) { } }

    /** Gallery clips that are waiting to become a video. */
    fun queued(c: Context): Set<String> = File(c.filesDir, "jobs").listFiles().orEmpty().flatMap { job ->
        try { File(job, "job.txt").readLines().drop(1).map { it.substringBefore('\t') } } catch (e: Exception) { emptyList() }
    }.toSet()
}
