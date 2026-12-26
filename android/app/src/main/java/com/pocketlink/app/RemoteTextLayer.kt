package com.pocketlink.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.nio.ByteBuffer
import java.util.concurrent.Executor

/** Full-colour strips of a stationary desktop over the live video surface.
 * The sender returns to normal AVC on motion. Never show an old decode over it. */
internal class RemoteTextLayer(private val view: View, private val decoder: Executor) {
    private val strips = ArrayList<Bitmap>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private var epoch = 0L
    private var width = 0
    private var height = 0
    private var received = 0
    private var stripCount = 0
    private var decoded = 0
    private var finalSeq = 0
    private var drawn = 0
    private var pending = 0
    private var afterDraw: (() -> Unit)? = null
    val size: String? get() = if (finalSeq > 0 && drawn >= finalSeq) "$width × $height" else null
    val refining: Boolean get() = height > 0 && size == null

    fun clear() {
        if (height == 0) return
        epoch++
        received = 0
        stripCount = 0
        decoded = 0
        drawn = 0
        finalSeq = 0
        height = 0
        width = 0
        afterDraw = null
        strips.clear()
        view.invalidate()
    }

    fun receive(frame: TabletFrames.Frame, ack: (Int) -> Unit, failed: () -> Unit) {
        val bytes = frame.data
        val seq = frame.sequence
        if (frame.codec == TabletFrames.UNCHANGED) {
            require(finalSeq > 0 && width == frame.w && height == frame.h && bytes.size == 4 &&
                ByteBuffer.wrap(bytes).int == finalSeq)
            // Do not refresh stale input until every strip has actually been drawn.
            if (drawn >= finalSeq && pending == 0 && afterDraw == null) ack(seq)
            return
        }
        val patch = frame.codec == TabletFrames.PATCH
        val header = if (patch) 8 else 4
        require((patch || frame.codec == TabletFrames.STRIP) && bytes.size > header && pending < 5)
        val data = ByteBuffer.wrap(bytes)
        val left = if (patch) data.short.toInt() else 0
        val top = data.short.toInt()
        val cols = if (patch) data.short.toInt() else frame.w
        val rows = data.short.toInt()
        if (patch) {
            require(left >= 0 && top >= 0 && cols > 0 && rows > 0 && left+cols <= width &&
                top+rows <= received && cols*rows <= 32768)
        } else {
            require(top == received && rows >= 2 && top + rows <= frame.h && stripCount < 16)
            if (top == 0) {
                width = frame.w
                height = frame.h
            }
            stripCount++
            received += rows
            if (received == height) finalSeq = seq
        }
        require(frame.w == width && frame.h == height)
        val ticket = epoch
        pending++
        decoder.execute {
            val strip = runCatching {
                val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes,header,bytes.size - header,info)
                require(info.outWidth == cols && info.outHeight == rows &&
                    (info.outMimeType == "image/png" || info.outMimeType == "image/jpeg"))
                info.inJustDecodeBounds = false
                info.inMutable = !patch
                BitmapFactory.decodeByteArray(bytes,header,bytes.size - header,info)
            }.getOrNull()
            Hub.main.post {
                pending--
                if (ticket != epoch || !view.isAttachedToWindow) {
                    strip?.recycle()
                } else if (strip == null || (if (patch) top+rows > decoded else top != decoded)) {
                    strip?.recycle()
                    failed()
                } else {
                    if (patch) {
                        var y = 0
                        for (band in strips) {
                            if (top < y+band.height && top+rows > y)
                                Canvas(band).drawBitmap(strip,left.toFloat(),(top-y).toFloat(),null)
                            y += band.height
                        }
                        strip.recycle()
                    } else {
                        decoded += rows
                        strips.add(strip)
                    }
                    afterDraw = {
                        if (ticket == epoch && view.isAttachedToWindow && seq > drawn) {
                            drawn = seq
                            ack(seq)
                        }
                    }
                    view.invalidate()
                }
            }
        }
    }

    fun draw(canvas: Canvas, target: RectF) {
        if (strips.isEmpty() || target.isEmpty) return
        var y = 0
        for (strip in strips) {
            val top = target.top + target.height() * y / height
            y += strip.height
            rect.set(target.left,top,target.right,target.top + target.height() * y / height)
            canvas.drawBitmap(strip,null,rect,paint)
        }
        afterDraw?.let {
            afterDraw = null
            Hub.main.post(it)
        }
    }
}
