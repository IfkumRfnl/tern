package dev.terncode.feature.devices

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Shows H.264 on a surface as fast as it comes: what was decoded late is not shown. Packets come from any thread.
 * [lost]: it fell behind or broke, and needs a key frame.
 */
internal class Decoder(private val surface: Surface, private val sized: (Int, Int) -> Unit, private val lost: () -> Unit, private val broken: (String) -> Unit) {
    private val queue = LinkedBlockingQueue<Packet>()

    @Volatile
    private var isOver = false

    @Volatile
    private var setup: Setup? = null

    @Volatile
    private var isNew = false

    @Volatile
    private var waitsForKey = true
    private val thread = Thread(::run, "tern-video").apply { isDaemon = true }

    val isReady: Boolean get() = setup != null

    fun start(with: Setup) {
        queue.clear()
        waitsForKey = true
        val first = setup == null
        setup = with
        isNew = true
        if (first) thread.start()
    }

    /** Another picture size is on its way. */
    fun reset() {
        queue.clear()
        waitsForKey = true
    }

    fun put(p: Packet) {
        if (setup == null) return
        if (waitsForKey) {
            if (!p.isKey) return
            waitsForKey = false
        }
        if (queue.size > MOST) {
            queue.clear()
            waitsForKey = true
            lost()
            return
        }
        queue.put(p)
    }

    private fun make(s: Setup): MediaCodec {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1080, 1920).apply {
            setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(s.sps))
            setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(s.pps))
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 shl 20)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(format, surface, null, 0)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
        return codec
    }

    private fun run() {
        var codec: MediaCodec? = null
        var failures = 0
        var clock = 0L
        val info = MediaCodec.BufferInfo()
        try {
            while (!isOver) {
                if (isNew || codec == null) {
                    isNew = false
                    codec?.release()
                    codec = null
                    codec = make(setup ?: return)
                }
                try {
                    val p = queue.poll(8, TimeUnit.MILLISECONDS)
                    if (p != null) {
                        var i = -1
                        while (!isOver && !isNew && i < 0) {
                            i = codec.dequeueInputBuffer(10_000)
                            if (i < 0) drain(codec, info)
                        }
                        if (i >= 0) {
                            val into = codec.getInputBuffer(i)
                            clock = if (p.pts > clock) p.pts else clock + 16_667
                            if (into == null || into.capacity() < p.bytes.size) codec.queueInputBuffer(i, 0, 0, clock, 0)
                            else {
                                into.clear()
                                into.put(p.bytes)
                                codec.queueInputBuffer(i, 0, p.bytes.size, clock, 0)
                            }
                        }
                    }
                    drain(codec, info)
                } catch (e: IllegalStateException) {
                    if (++failures > 3) throw e
                    codec.release()
                    codec = null
                    reset()
                    lost()
                }
            }
        } catch (_: Exception) {
            if (!isOver) broken("This phone cannot show the device's picture.")
        } finally {
            try {
                codec?.release()
            } catch (_: Exception) {
                // It is gone already.
            }
        }
    }

    /** Only the last picture that is there. */
    private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo) {
        var last = -1
        while (true) {
            val o = codec.dequeueOutputBuffer(info, 0)
            if (o >= 0) {
                if (last >= 0) codec.releaseOutputBuffer(last, false)
                last = o
            } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = codec.outputFormat
                val w = if (f.containsKey("crop-right")) f.getInteger("crop-right") - f.getInteger("crop-left") + 1 else f.getInteger(MediaFormat.KEY_WIDTH)
                val h = if (f.containsKey("crop-bottom")) f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1 else f.getInteger(MediaFormat.KEY_HEIGHT)
                sized(w, h)
            } else break
        }
        if (last >= 0) codec.releaseOutputBuffer(last, true)
    }

    fun close() {
        isOver = true
        queue.clear()
    }

    private companion object {
        const val MOST = 24
    }
}
