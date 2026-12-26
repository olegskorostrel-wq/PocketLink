package com.pocketlink.app

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/** Local navigation while zoomed. Never forwards its gestures as mouse input. */
internal class ScreenViewport(private val screen: PcScreenView) : View(screen.context) {
    private val map = RectF()
    private val visible = RectF()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val inset = context.dp(6).toFloat()

    init {
        contentDescription = "Переместить видимую область экрана"
        visibility = GONE
        background = roundBg(T.panel2,14,context)
        setOnClickListener { screen.moveTo(.5f,.5f) }
    }

    override fun onDraw(canvas: Canvas) {
        val dst = screen.picture
        if (dst.isEmpty || width <= inset * 2 || height <= inset * 2) return
        val scale = minOf((width - inset * 2) / dst.width(),(height - inset * 2) / dst.height())
        val x = dst.width() * scale
        val y = dst.height() * scale
        map.set((width-x)/2,(height-y)/2,(width+x)/2,(height+y)/2)
        ink.style = Paint.Style.FILL
        ink.color = T.line
        canvas.drawRoundRect(map,4f,4f,ink)
        visible.set(map.left - dst.left*scale,map.top - dst.top*scale,
            map.right + (screen.width - dst.right)*scale,map.bottom + (screen.height - dst.bottom)*scale)
        if (!visible.intersect(map)) return
        ink.color = T.accent
        ink.alpha = 85
        canvas.drawRoundRect(visible,3f,3f,ink)
        ink.style = Paint.Style.STROKE
        ink.color = T.accent
        ink.strokeWidth = context.dp(2).toFloat()
        canvas.drawRoundRect(visible,3f,3f,ink)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!map.isEmpty && event.pointerCount == 1 &&
            (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE)) {
            screen.moveTo(((event.x - map.left)/map.width()).coerceIn(0f,1f),
                ((event.y - map.top)/map.height()).coerceIn(0f,1f))
        }
        return true
    }
}
