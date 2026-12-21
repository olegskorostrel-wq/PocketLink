package com.pocketlink.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.View
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A local view of the JPEG already sent to Windows. No second camera session,
 * extra network traffic or frame history. One decode at most, including delivery.
 */
internal class CameraPreview @JvmOverloads constructor(context: Context, private val shareWithDisplay: Boolean = false) : View(context) {
    private class Feed(val id: String) {
        val thread = HandlerThread("PocketLink-self-view", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        val decode = Handler(thread.looper)
        val busy = AtomicBoolean()
        @Volatile var next = 0L
    }

    @Volatile private var feed: Feed? = null
    private var frame: Bitmap? = null
    private var rotation = 0
    private var mirror = false
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = context.dp(12).toFloat()
    }
    private val forget = Runnable { frame = null; invalidate() }
    internal val hasFrame get() = frame != null
    internal var aspect = 16f / 9f
        private set

    init {
        background = roundBg(0xff171822.toInt(), 16, context)
        clipToOutline = true
        contentDescription = "Видео с камеры"
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) refresh() else release()
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    fun refresh() {
        if (!isAttachedToWindow || !isShown || windowVisibility != VISIBLE) {
            release()
            return
        }
        val nextId = PhoneCameraService.previewId
        if (feed?.id == nextId) return
        release()
        if (nextId != null) {
            feed = Feed(nextId)
            PhoneCameraService.watch(this, nextId)
        }
    }

    fun release() {
        val old = feed ?: return
        feed = null
        PhoneCameraService.unwatch(this)
        old.thread.quitSafely()
        removeCallbacks(forget)
        forget.run()
    }

    // Called after writeFrame, never on a camera or UI queue that could wait for decoding.
    fun offer(id: String, jpeg: ByteArray, angle: Int, front: Boolean, longestSide: Int) {
        val current = feed ?: return
        val now = SystemClock.elapsedRealtime()
        if (id != current.id || now < current.next || !current.busy.compareAndSet(false,true)) return
        // Standalone sends are already paced by CameraCadence. Preview each
        // completed send when the decoder is free, never delaying the next one.
        // Only the small tablet tile shares its budget with the second display.
        if (shareWithDisplay) current.next = now + 60
        current.decode.post {
            if (feed !== current) return@post
            val bitmap = try {
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply {
                    inSampleSize = Integer.highestOneBit((longestSide / 336).coerceAtLeast(1))
                })
            } catch (_: RuntimeException) { null } catch (_: OutOfMemoryError) { null }
            Hub.main.post deliver@{
                current.busy.set(false)
                if (bitmap == null) return@deliver
                if (feed !== current || PhoneCameraService.previewId != id || !isShown ||
                    SystemClock.elapsedRealtime() - now > 750L) {
                    bitmap.recycle() // Never submitted for rendering.
                    return@deliver
                }
                frame = bitmap
                rotation = angle
                mirror = front
                val ratio = if (angle % 180 == 0) bitmap.width.toFloat() / bitmap.height
                    else bitmap.height.toFloat() / bitmap.width
                if (aspect != ratio) { aspect = ratio; requestLayout() }
                removeCallbacks(forget)
                postDelayed(forget, 2500)
                invalidate()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = (resources.displayMetrics.heightPixels * .43f).roundToInt()
        val w = resolveSize(min(context.dp(540), (limit * aspect).roundToInt()), widthMeasureSpec)
        setMeasuredDimension(w, resolveSize((w / aspect).roundToInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val bitmap = frame
        if (bitmap == null) {
            canvas.drawText("Ждём видео…", width / 2f, height / 2f - (label.ascent() + label.descent()) / 2, label)
            return
        }
        val sideways = rotation % 180 != 0
        val scale = min(width.toFloat() / (if (sideways) bitmap.height else bitmap.width),
            height.toFloat() / (if (sideways) bitmap.width else bitmap.height))
        val mark = canvas.save()
        canvas.translate(width / 2f, height / 2f)
        // Same order as the virtual camera's PhoneFrameReader: turn upright, then mirror.
        canvas.scale(if (mirror) -scale else scale, scale)
        canvas.rotate(rotation.toFloat())
        canvas.drawBitmap(bitmap, -bitmap.width / 2f, -bitmap.height / 2f, paint)
        canvas.restoreToCount(mark)
    }
}
