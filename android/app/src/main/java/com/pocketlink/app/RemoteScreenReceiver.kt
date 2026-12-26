package com.pocketlink.app

import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import org.json.JSONObject
import java.util.ArrayDeque

/** A separate stream per monitor selection. Never send tablet commands or accept an old frame. */
internal class RemoteScreenReceiver(
    val id: Long,
    private val fps: Int,
    textWidth: Int,
    private val view: PcScreenView,
    private val send: (JSONObject) -> Unit,
    private val retryJpeg: () -> Unit
) : TextureView.SurfaceTextureListener, AutoCloseable {
    private val frames = TabletFrames(id, remoteScreen = true, textWidth = textWidth)
    private val waiting = ArrayDeque<TabletFrames.Frame>()
    private var decoder: TabletDecoder? = null
    private var ready = false
    private var closed = false
    private var retrying = false
    private var confirmed = 0
    private var codec = 0
    private var infoAt = 0L
    private var transferMs = 0L
    private var legacyAt = 0L
    private var previousBytes = 0
    private var tunedLegacy = false

    fun receivedInfo(legacy: Boolean) {
        infoAt = SystemClock.elapsedRealtime()
        legacyAt = if (legacy && !tunedLegacy) infoAt else 0
    }

    // Older PCs cannot wait for presented frames. If full JPEGs are filling the
    // link, request a lighter stream once, keeping the picture and stored preset.
    fun legacyFrame(bytes: Int) {
        if (closed || legacyAt == 0L || tunedLegacy) return
        val now = SystemClock.elapsedRealtime()
        val interval = (now-legacyAt).coerceAtLeast(1)
        val net = InternetPolicy.current
        val available = (net.screenKiB * 1024L)
        val heavy = bytes > available/5 && previousBytes > available/5 && interval < 850
        val slowStart = previousBytes == 0 && interval > 700 && bytes > 32*1024
        legacyAt = now
        previousBytes = bytes
        if (!heavy && !slowStart) return
        val limit = if (slowStart) (bytes*850L/interval/1024L).toInt().coerceIn(128,net.screenKiB) else net.screenKiB
        val maxWidth = minOf(net.width,Prefs.screenWidth)
        val width = minOf(maxWidth, if (limit < 300) 720 else 960)
        val quality = minOf(net.quality,Prefs.screenQuality,if (limit < 300) 44 else 55)
        tunedLegacy = true
        if (Prefs.screenFps >= 24 && limit == net.screenKiB && width >= 960 && quality >= 55) return
        send(JSONObject().put("t","screen.start").put("mon",Prefs.screenMonitor)
            .put("w",width).put("q",quality).put("fps",minOf(net.fps,Prefs.screenFps))
            .put("budgetKiB",limit))
    }

    val usingVideo get() = codec == TabletFrames.AVC

    fun accept(packet: ByteArray) {
        if (closed || retrying) return
        try {
            val frame = frames.accept(packet) ?: return
            if (frame.codec in TabletFrames.STRIP..TabletFrames.PATCH) {
                require(usingVideo)
                view.textLayer.receive(frame, { confirm(it, text = true) }, ::fallback)
                return
            }
            if (frame.sequence == 1 && infoAt > 0) transferMs = SystemClock.elapsedRealtime() - infoAt
            // Only the first JPEG may be a quick preview before a new AVC chain.
            if (codec == 0 || (frame.sequence == 2 && codec == TabletFrames.JPEG && frame.codec == TabletFrames.AVC)) {
                codec = frame.codec
                if (usingVideo) {
                    require(view.isHardwareAccelerated)
                    view.attachVideo(frame.w,frame.h,this)
                }
            }
            require(codec == frame.codec)
            if (!usingVideo) {
                val sequence = frame.sequence
                view.push(frame.data) { confirm(sequence) }
            } else {
                view.textLayer.clear()
                view.videoSize(frame.w,frame.h)
                val output = decoder
                if (output != null) output.offer(frame)
                else {
                    require(waiting.size < 5)
                    waiting.addLast(frame)
                }
            }
        } catch (_: IllegalArgumentException) { fallback() }
    }

    private fun confirm(sequence: Int, text: Boolean = false) {
        if (closed || retrying || sequence <= confirmed) return
        confirmed = sequence
        if (text) view.onTextReady?.invoke(SystemClock.elapsedRealtime())
        else if (usingVideo) view.onFrameReady?.invoke(SystemClock.elapsedRealtime())
        val ack = JSONObject().put("t","screen.presented").put("streamId",id).put("seq",sequence)
        if (sequence == 1) ack.put("transferMs",transferMs)
        send(ack)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (closed || ready || retrying) return
        ready = true
        val output = TabletDecoder(id,Surface(surface),fps,null,
            { _, bitmap -> bitmap.recycle() }, { Hub.main.post { fallback() } }, resizableAvc = true)
        decoder = output
        while (waiting.isNotEmpty()) output.offer(waiting.removeFirst())
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        val output = decoder ?: return
        val presented = TabletFrames.presented(surface.timestamp,fps,output.released)
        Hub.main.post { confirm(presented) }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        fallback()
        return true
    }

    private fun fallback() {
        if (closed || retrying) return
        retrying = true
        Hub.main.post { if (!closed) retryJpeg() }
    }

    override fun close() {
        closed = true
        decoder?.close()
        decoder = null
        waiting.clear()
    }
}
