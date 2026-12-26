package com.vlogcam.app

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.net.Uri
import android.os.*
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Encodes continuously and only swaps the output file, so no frames are lost between parts. */
class VlogRecorder(
    private val context: Context, private val w: Int, private val h: Int,
    private val prefix: String = "VlogCam-Vlog",
    bitrate: Int = VIDEO_BPS,
    private val mix: ((ByteArray, Int, Long) -> Unit)? = null,   // may add sound to the microphone audio before it is encoded
    private val folder: String = Clips.DONE,
    private val onPart: ((Uri, String, Long, Boolean) -> Unit)? = null,   // uri, name, length in ms, true if the part reached its full time
    private val firstPartUs: Long = PART_US,   // shorter when carrying on a part that was begun earlier
    private val onSaved: (Int) -> Unit,
) {
    companion object {
        const val VIDEO_BPS = 14_000_000; const val AUDIO_BPS = 128_000
        const val PART_US = 180_000_000L
        const val RATE = 44100
    }
    private class Part(val uri: Uri, val fd: ParcelFileDescriptor, val mux: MediaMuxer, val v: Int, val a: Int, val startUs: Long,
        val limitUs: Long, var endUs: Long = startUs, var full: Boolean = false)

    private val video = MediaCodec.createEncoderByType("video/avc")
    private val thread = HandlerThread("vlog-video").apply { start() }
    private val closer = Executors.newSingleThreadExecutor()
    private val videoDone = CountDownLatch(1)
    private var vFormat: MediaFormat? = null
    private var aFormat: MediaFormat? = null
    private var current: Part? = null
    private var previous: Part? = null
    private var count = 0
    private val stamp = System.currentTimeMillis()
    @Volatile private var running = true
    @Volatile var bytes = 0L
        private set
    val input: Surface
    private val pauses = ArrayList<LongArray>()     // start and end of each pause on the System.nanoTime clock
    private val audioThread: Thread

    init {
        val f = MediaFormat.createVideoFormat("video/avc", w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        video.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {}
            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                val b = codec.getOutputBuffer(index)
                if (b != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) write(true, b, info)
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) videoDone.countDown()
            }
            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) { videoDone.countDown() }
            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) { synchronized(this@VlogRecorder) { vFormat = format } }
        }, Handler(thread.looper))
        try { video.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }
        catch (e: Exception) { video.release(); thread.quitSafely(); closer.shutdown(); throw e }   // size not supported
        input = video.createInputSurface()
        video.start()
        audioThread = Thread { recordAudio() }.apply { start() }
    }

    val paused: Boolean get() = synchronized(pauses) { pauses.lastOrNull()?.get(1) == Long.MAX_VALUE }

    fun pause() = synchronized(pauses) { if (!paused) pauses.add(longArrayOf(System.nanoTime(), Long.MAX_VALUE)); Unit }

    fun resume() = synchronized(pauses) { if (paused) pauses.last()[1] = System.nanoTime() }

    /** Moves a capture time back by the pauses before it, so the saved video has no gap. Null if it fell inside a pause. */
    fun timeInVideo(ns: Long): Long? = synchronized(pauses) {
        var skipped = 0L
        for ((start, end) in pauses) {
            if (ns < start) break
            if (ns < end) return null
            skipped += end - start
        }
        ns - skipped
    }

    @SuppressLint("MissingPermission")
    private fun recordAudio() {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 4, 16384))
        val enc = MediaCodec.createEncoderByType("audio/mp4a-latm")
        enc.configure(MediaFormat.createAudioFormat("audio/mp4a-latm", RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BPS)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start(); mic.startRecording()
        val pcm = ByteArray(4096)
        val info = MediaCodec.BufferInfo()
        val ts = AudioTimestamp()
        var frames = 0L
        var last = 0L
        var ended = false
        while (true) {
            if (!ended && paused && running) {
                frames += maxOf(mic.read(pcm, 0, pcm.size), 0) / 2     // keep the microphone drained, record nothing
            } else if (!ended) {
                val i = enc.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val stop = !running
                    val n = if (stop) 0 else maxOf(mic.read(pcm, 0, pcm.size), 0)
                    val ns = if (mic.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS)
                        ts.nanoTime + (frames - ts.framePosition) * 1_000_000_000L / RATE
                    else System.nanoTime() - n / 2 * 1_000_000_000L / RATE
                    frames += n / 2
                    val at = timeInVideo(ns)                       // null while paused: that sound is left out
                    val size = if (at == null) 0 else n
                    if (at != null) last = maxOf(last + 1, at / 1000)
                    if (size > 0) mix?.invoke(pcm, size, ns)
                    enc.getInputBuffer(i)!!.put(pcm, 0, size)
                    enc.queueInputBuffer(i, 0, size, last, if (stop) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    ended = stop
                }
            }
            val o = enc.dequeueOutputBuffer(info, 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) synchronized(this) { aFormat = enc.outputFormat }
            else if (o >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) write(false, enc.getOutputBuffer(o)!!, info)
                enc.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        mic.stop(); mic.release(); enc.stop(); enc.release()
    }

    /** True once the first frame is in the file. */
    val writing: Boolean @Synchronized get() = current != null

    private fun open(startUs: Long): Part? = try {
        val uri = Saver.newVideo(context, "$prefix-$stamp-part${++count}", folder)!!
        val fd = context.contentResolver.openFileDescriptor(uri, "rw")!!
        val mux = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val v = mux.addTrack(vFormat!!)
        val a = mux.addTrack(aFormat!!)
        mux.start()
        Part(uri, fd, mux, v, a, startUs, if (count == 1) firstPartUs else PART_US)
    } catch (e: Exception) { null }

    private fun close(p: Part) {
        val number = count
        val name = "$prefix-$stamp"
        closer.execute {
            try {
                p.mux.stop(); p.mux.release(); p.fd.close()
                Saver.publish(context, p.uri)
                onPart?.invoke(p.uri, name, (p.endUs - p.startUs) / 1000, p.full)
                onSaved(number)
            } catch (e: Exception) { context.contentResolver.delete(p.uri, null, null) }
        }
    }

    @Synchronized
    private fun write(isVideo: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (vFormat == null || aFormat == null) return
        val t = info.presentationTimeUs
        val key = isVideo && info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        var cur = current
        if (key && (cur == null || t - cur.startUs >= cur.limitUs)) {
            val next = open(t) ?: return
            previous?.let { close(it) }
            cur?.full = true
            previous = cur
            current = next
            cur = next
        }
        if (cur == null) return
        // late audio still belongs to the part before the switch
        val target = if (!isVideo && t < cur.startUs) previous ?: return else cur
        if (!isVideo && t >= cur.startUs) previous?.let { close(it); previous = null }
        val copy = MediaCodec.BufferInfo()
        copy.set(info.offset, info.size, t - target.startUs, info.flags)
        try { target.mux.writeSampleData(if (isVideo) target.v else target.a, data, copy); bytes += info.size; if (isVideo) target.endUs = maxOf(target.endUs, t) } catch (e: Exception) { }
        // ask early for a key frame so the switch lands close to three minutes
        if (isVideo && t - cur.startUs >= cur.limitUs) video.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
    }

    /** Call after the last frame has been drawn. Blocks briefly, so call off the main thread. */
    fun stop() {
        running = false
        try { video.signalEndOfInputStream() } catch (e: Exception) { }
        videoDone.await(3, TimeUnit.SECONDS)
        audioThread.join(3000)
        synchronized(this) {
            previous?.let { close(it) }; current?.let { close(it) }
            previous = null; current = null
        }
        closer.shutdown(); closer.awaitTermination(15, TimeUnit.SECONDS)
        try { video.stop(); video.release() } catch (e: Exception) { }
        thread.quitSafely()
    }
}
