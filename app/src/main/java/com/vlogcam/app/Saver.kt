package com.vlogcam.app

import android.content.*
import android.net.Uri
import android.provider.MediaStore

class ReactionLandscapeActivity : ReactionActivity()

object Saver {
    @Volatile var cameraBusy = false
    fun newVideo(c: Context, name: String, folder: String = Clips.DONE): Uri? = c.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    })
    fun publish(c: Context, u: Uri) {
        c.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }
}
