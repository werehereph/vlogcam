package com.vlogcam.app

import android.content.Context
import android.net.Uri

/**
 * Free filming that is not a video yet: the pieces filmed since the last video was made.
 * Kept on the phone, so it is still there after minimizing or closing the app.
 * Change it only on Clips.work.
 */
object Session {
    const val PART_MS = 180_000L
    class Piece(val uri: Uri, val name: String, val ms: Long)

    fun prefs(c: Context) = c.getSharedPreferences("session", Context.MODE_PRIVATE)

    fun pieces(c: Context): List<Piece> = prefs(c).getString("pieces", "")!!.lines().filter { it.isNotBlank() }
        .map { it.split('\t') }.map { Piece(Uri.parse(it[0]), it[1], it[2].toLong()) }

    fun ms(c: Context) = pieces(c).sumOf { it.ms }

    private fun save(c: Context, list: List<Piece>) =
        prefs(c).edit().putString("pieces", list.joinToString("\n") { "${it.uri}\t${it.name}\t${it.ms}" }).commit()

    /** The shape and title choice the recording started with. */
    fun begin(c: Context, layout: Int, quick: Boolean) {
        if (pieces(c).isEmpty()) prefs(c).edit().putInt("layout", layout).putBoolean("quick", quick).commit()
    }

    /** A finished piece. A video is made only once three minutes are reached. */
    fun add(c: Context, piece: Piece, full: Boolean) {
        save(c, pieces(c) + piece)
        if (full || ms(c) >= PART_MS) make(c)
    }

    /** Joins the pieces into one video. */
    fun make(c: Context) {
        val list = pieces(c)
        if (list.isEmpty()) return
        val settings = c.getSharedPreferences("vlog", Context.MODE_PRIVATE)
        val layout = prefs(c).getInt("layout", 0)
        val words = if (prefs(c).getBoolean("quick", false)) settings.getString("vlog-title", "") else null
        val art = c.overlay(settings, if (layout == 1) 1920 else 1080, if (layout == 1) 1080 else 1920, words)
        Clips.queue(c, Clips.newJob(c), layout, settings.getInt("beauty", 0), art, list.map { Clips.Input(it.uri, it.name) })
        save(c, emptyList())
        Clips.start(c)
    }

    /** Forgets pieces that were deleted from the gallery or already used. */
    fun prune(c: Context) {
        val queued = Clips.queued(c)
        save(c, pieces(c).filter {
            it.uri.toString() !in queued &&
                try { c.contentResolver.openFileDescriptor(it.uri, "r")!!.close(); true } catch (e: Exception) { false }
        })
    }

    /** Opens free filming, in the shape of the paused recording if there is one. */
    fun camera(c: Context): android.content.Intent {
        val layout = if (pieces(c).isEmpty()) c.getSharedPreferences("vlog", Context.MODE_PRIVATE).getInt("layout", 0) else prefs(c).getInt("layout", 0)
        return android.content.Intent(c, if (layout > 0) WideFreeCameraActivity::class.java else FreeCameraActivity::class.java)
    }
}
