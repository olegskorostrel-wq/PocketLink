package com.pocketlink.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** One bounded decoder per visible session. Neither the socket reader nor the UI waits on MediaCodec. */
internal class TabletDecoder(
    id: Long,
    private val surface: Surface,
    private val fps: Int,
    private val rendered: ((Int)->Unit)?,
    private val jpeg: (Int, Bitmap) -> Unit,
    private val fail: (String) -> Unit,
    private val resizableAvc: Boolean = false
) : AutoCloseable {
    private val parts = TabletFrames(id)
    private val pending = ArrayBlockingQueue<TabletFrames.Frame>(7)
    private val queuedBytes = AtomicInteger()
    private val stopped = AtomicBoolean()
    private val info = MediaCodec.BufferInfo()
    private var video: MediaCodec? = null
    @Volatile var released = 0
        private set
    @Volatile var decoderName = ""
        private set
    @Volatile var bytes = 0L
        private set
    private val worker = thread(name="pl-tablet-decode", isDaemon=true) {
        try {
            var initial: Triple<Int,Int,Int>? = null
            while (!stopped.get()) {
                val frame = pending.poll(if (video == null) 250L else 4L,TimeUnit.MILLISECONDS)
                if (frame == null) {
                    video?.let(::drain)
                    continue
                }
                queuedBytes.addAndGet(-frame.data.size)
                val format = Triple(frame.codec,frame.w,frame.h)
                if (initial != null && initial != format) {
                    require(resizableAvc && initial.first == TabletFrames.AVC && frame.codec == TabletFrames.AVC)
                    // The Windows encoder starts a new chain with SPS, PPS and an
                    // independent frame. Keep the existing TextureView and gesture state.
                    releaseVideo()
                }
                initial = format
                if (frame.codec == TabletFrames.AVC) decodeAvc(frame)
                else {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(frame.data,0,frame.data.size,opts)
                    require(opts.outWidth == frame.w && opts.outHeight == frame.h && opts.outMimeType == "image/jpeg")
                    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(frame.data,0,frame.data.size))
                    decoderName = "JPEG"
                    if (!stopped.get()) jpeg(frame.sequence,bitmap)
                }
            }
        } catch (_: InterruptedException) {
            // Closing a page unblocks an idle worker.
        } catch (_: Exception) {
            reject("Не удалось декодировать изображение. Выберите совместимость JPEG или уменьшите разрешение.")
        } finally {
            releaseVideo()
            // The SurfaceView owns its surface. Only release the wrapper we
            // created ourselves for the TextureView compatibility path.
            if (rendered == null) surface.release()
            pending.clear()
        }
    }

    private fun releaseVideo() {
        runCatching { video?.stop() }
        runCatching { video?.release() }
        video = null
    }

    /** Called serially by the TLS reader. No reference frames may be skipped. */
    fun accept(packet: ByteArray) {
        if (stopped.get()) return
        try {
            offer(parts.accept(packet) ?: return)
        } catch (_: IllegalArgumentException) {
            reject("Нарушена последовательность кадров. Подключите экран повторно.")
        }
    }

    internal fun offer(frame: TabletFrames.Frame) {
        if (stopped.get()) return
        bytes += frame.data.size
        if (queuedBytes.addAndGet(frame.data.size) > 16 * 1024 * 1024 || !pending.offer(frame))
            reject("Устройство не успевает выводить изображение. Уменьшите разрешение или частоту кадров.")
    }

    private fun reject(message: String) {
        if (stopped.compareAndSet(false,true)) fail(message)
    }

    private fun configure(frame: TabletFrames.Frame): MediaCodec {
        val (sps,pps) = TabletFrames.config(frame.data)
        val type = MediaFormat.MIMETYPE_VIDEO_AVC
        val available = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(type,true) } }
            .sortedByDescending { it.isHardwareAccelerated }
        for (c in available) {
            if (stopped.get()) break
            val caps = runCatching { c.getCapabilitiesForType(type) }.getOrNull() ?: continue
            if (caps.videoCapabilities?.isSizeSupported(frame.w,frame.h) == false) continue
            val media = MediaFormat.createVideoFormat(type,frame.w,frame.h).apply {
                setByteBuffer("csd-0",ByteBuffer.wrap(sps))
                setByteBuffer("csd-1",ByteBuffer.wrap(pps))
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(1024*1024, frame.data.size, frame.w*frame.h))
                setInteger(MediaFormat.KEY_FRAME_RATE,fps)
                setInteger(MediaFormat.KEY_PRIORITY,0)
                if (Build.VERSION.SDK_INT >= 30 && caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency))
                    setInteger(MediaFormat.KEY_LOW_LATENCY,1)
            }
            val codec = runCatching { MediaCodec.createByCodecName(c.name) }.getOrNull() ?: continue
            try {
                codec.configure(media,surface,null,0)
                rendered?.let { onFrame ->
                    codec.setOnFrameRenderedListener({ _, pts, _ ->
                        if (!stopped.get() && pts in 1 until Long.MAX_VALUE)
                            onFrame(TabletFrames.presented(pts * 1000L, fps, released))
                    }, Hub.main)
                }
                codec.start()
                decoderName = c.name
                return codec
            } catch (_: Exception) { runCatching { codec.release() } }
        }
        error("Нет декодера H.264 для этого разрешения")
    }

    private fun decodeAvc(frame: TabletFrames.Frame) {
        val codec = video ?: configure(frame).also { video = it }
        val deadline = SystemClock.elapsedRealtime() + 1200
        while (!stopped.get()) {
            drain(codec)
            val index = codec.dequeueInputBuffer(6_000)
            if (index >= 0) {
                val buffer = requireNotNull(codec.getInputBuffer(index))
                buffer.clear()
                require(frame.data.size <= buffer.remaining())
                buffer.put(frame.data)
                codec.queueInputBuffer(index,0,frame.data.size, frame.sequence * 1_000_000L / fps,0)
                drain(codec)
                return
            }
            check(SystemClock.elapsedRealtime() < deadline)
        }
    }

    private fun drain(codec: MediaCodec) {
        while (!stopped.get()) {
            val index = codec.dequeueOutputBuffer(info,0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (index < 0) return
            val visible = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0
            if (visible) released = ((info.presentationTimeUs * fps + 500_000L) / 1_000_000L).toInt()
            codec.releaseOutputBuffer(index,visible)
        }
    }

    override fun close() {
        stopped.set(true)
        pending.clear()
        worker.interrupt()
    }
}
