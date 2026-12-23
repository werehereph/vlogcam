package com.vlogcam.app

import android.content.Context
import android.media.*
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Where the picked video was at one moment, on the System.nanoTime clock. rate 0 means paused. */
class VideoClock(val mediaUs: Long, val systemNs: Long, val rate: Float)

/** The picked video's sound as mono 16-bit samples, kept in a file so long videos do not fill the memory. */
class VideoSound(private val samples: ByteBuffer, private val rate: Int) {
    private val count = samples.limit() / 2

    private fun at(seconds: Double): Float {
        val x = seconds * rate
        val i = x.toInt()
        if (x < 0 || i + 1 >= count) return 0f
        val f = (x - i).toFloat()
        return samples.getShort(i * 2) * (1 - f) + samples.getShort(i * 2 + 2) * f
    }

    /**
     * Adds the video's sound to n bytes of microphone audio whose first sample was captured at startNs.
     * At half speed it is stretched with short overlapping pieces, so voices keep their pitch.
     */
    fun mixInto(mic: ByteArray, n: Int, startNs: Long, micRate: Int, clock: VideoClock) {
        val speed = clock.rate.toDouble()
        if (speed <= 0.0) return
        val hop = 0.02
        for (s in 0 until n / 2) {
            val ns = startNs + s * 1_000_000_000L / micRate
            val video = clock.mediaUs / 1e6 + (ns - clock.systemNs) / 1e9 * speed
            if (video < 0) continue
            val heard = video / speed          // seconds as the listener hears them
            val k = (heard / hop).toLong()
            val into = heard - k * hop         // time inside the newest piece
            val w = (into / hop).toFloat()
            val value = at(k * hop * speed + into) * w + at((k - 1) * hop * speed + into + hop) * (1 - w)
            val old = ((mic[s * 2].toInt() and 255) or (mic[s * 2 + 1].toInt() shl 8)).toShort()
            val sum = (old + value * GAIN).toInt().coerceIn(-32768, 32767)
            mic[s * 2] = sum.toByte(); mic[s * 2 + 1] = (sum shr 8).toByte()
        }
    }

    companion object {
        private const val GAIN = 0.7f

        /** Decodes the whole sound track. Returns null if the video is silent or it cannot be read. Call off the main thread. */
        fun load(context: Context, uri: Uri, cancelled: () -> Boolean): VideoSound? {
            val ex = MediaExtractor()
            var codec: MediaCodec? = null
            val file = File.createTempFile("react", ".pcm", context.cacheDir)
            try {
                ex.setDataSource(context, uri, null)
                val track = (0 until ex.trackCount).firstOrNull {
                    ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: return null
                val format = ex.getTrackFormat(track)
                ex.selectTrack(track)
                var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var floats = false
                val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
                codec = c
                c.configure(format, null, null, 0)
                c.start()
                val info = MediaCodec.BufferInfo()
                RandomAccessFile(file, "rw").use { out ->
                    var fed = false
                    while (!cancelled()) {
                        if (!fed) {
                            val i = c.dequeueInputBuffer(10_000)
                            if (i >= 0) {
                                val n = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                                if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                                else { c.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                            }
                        }
                        val o = c.dequeueOutputBuffer(info, 10_000)
                        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val f = c.outputFormat
                            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            floats = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        } else if (o >= 0) {
                            if (info.size > 0) {
                                val b = c.getOutputBuffer(o)!!
                                b.position(info.offset); b.limit(info.offset + info.size)
                                val src = b.slice().order(ByteOrder.nativeOrder())
                                val width = if (floats) 4 else 2
                                val frames = info.size / (width * channels)
                                val mono = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
                                for (frame in 0 until frames) {
                                    var sum = 0f
                                    for (ch in 0 until channels) {
                                        val p = (frame * channels + ch) * width
                                        sum += if (floats) src.getFloat(p) * 32767f else src.getShort(p).toFloat()
                                    }
                                    mono.putShort((sum / channels).toInt().coerceIn(-32768, 32767).toShort())
                                }
                                // placed by its time stamp, so sound that starts late in the video stays in step
                                out.seek(maxOf(info.presentationTimeUs, 0L) * rate / 1_000_000L * 2)
                                out.write(mono.array())
                            }
                            c.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                    }
                    if (cancelled() || out.length() < 4) return null
                    val map = out.channel.map(FileChannel.MapMode.READ_ONLY, 0, out.length()).order(ByteOrder.LITTLE_ENDIAN)
                    return VideoSound(map, rate)
                }
            } catch (e: Exception) {
                return null
            } finally {
                try { codec?.release() } catch (e: Exception) { }
                ex.release()
                file.delete()                  // the mapping stays readable after the file is removed
            }
        }
    }
}
