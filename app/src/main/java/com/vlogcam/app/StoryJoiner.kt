package com.vlogcam.app

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.*
import com.google.common.collect.ImmutableList
import org.json.JSONObject
import java.io.File

/** One filmed shot: recorded a little longer than needed, so the start and end can be trimmed off. */
class Clip(val uri: Uri, val recordedMs: Long, val front: Boolean, var startMs: Long, var cutMs: Long)

/** Trims each clip to its planned length and joins them into one video with the text and handle. */
@OptIn(UnstableApi::class)
class StoryJoiner(private val context: Context, private val cfg: JSONObject) {
    private var transformer: Transformer? = null

    /** Call on the main thread. done(null) means it failed; otherwise the new video is in the gallery. */
    fun join(clips: List<Clip>, done: (Uri?) -> Unit) {
        val out = File(context.cacheDir, cfg.optString("out", "story.mp4")).apply { delete() }
        try {
            val layout = cfg.optString("layout", "p")
            val w = if (layout == "w") 1920 else 1080
            val h = if (layout == "w") 1080 else 1920
            val overlay = BitmapOverlay.createStaticBitmapOverlay(context.overlay(context.getSharedPreferences("vlog", Context.MODE_PRIVATE), w, h, cfg.optString("text")))
            val items = clips.map { clip ->
                val length = clip.cutMs
                val start = clip.startMs
                val media = MediaItem.Builder().setUri(clip.uri).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(start).setEndPositionMs(start + length).build()
                ).build()
                val effects = ArrayList<Effect>()
                if (clip.front) effects.add(ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build())
                // "b" keeps the whole sideways picture in a tall frame, the others fill the frame
                effects.add(Presentation.createForWidthAndHeight(w, h,
                    if (layout == "b") Presentation.LAYOUT_SCALE_TO_FIT else Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))
                effects.add(androidx.media3.effect.Contrast(if (clip.front) 0.12f else 0.06f))   // less faded, more for the front camera; text is added after, so it is unchanged
                effects.add(OverlayEffect(ImmutableList.of<TextureOverlay>(overlay)))
                EditedMediaItem.Builder(media).setEffects(Effects(emptyList(), effects)).build()
            }
            val encoders = DefaultEncoderFactory.Builder(context)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(16_000_000).build())
                .build()
            val t = Transformer.Builder(context).setEncoderFactory(encoders).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { store(out, done) }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { done(null) }
            }).build()
            transformer = t
            t.start(Composition.Builder(listOf(EditedMediaItemSequence(items))).build(), out.path)
        } catch (e: Exception) { done(null) }
    }

    private fun store(file: File, done: (Uri?) -> Unit) {
        val main = android.os.Handler(context.mainLooper)
        Thread {
            var uri: Uri? = null
            try {
                uri = Saver.newVideo(context, "VlogCam-Story-${System.currentTimeMillis()}")!!
                context.contentResolver.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
                Saver.publish(context, uri)
            } catch (e: Exception) {
                uri?.let { context.contentResolver.delete(it, null, null) }
                uri = null
            }
            file.delete()
            main.post { done(uri) }
        }.start()
    }

    fun cancel() { try { transformer?.cancel() } catch (e: Exception) { } }
}
